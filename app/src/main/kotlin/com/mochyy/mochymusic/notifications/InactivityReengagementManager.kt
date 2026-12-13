package com.mochyy.mochymusic.notifications

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.mochyy.mochymusic.MainActivity
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.ai.AiRepository
import com.mochyy.mochymusic.ai.UnifiedAiClient
import com.mochyy.mochymusic.db.MusicDatabase
import com.mochyy.mochymusic.remote.RemoteConfigRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import timber.log.Timber
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

data class AiNotificationCopy(
    val title: String,
    val body: String,
)

/**
 * Tracks when the user last opened ASL Beats or played music, and periodically checks
 * via WorkManager whether the user has been inactive for many hours or a day.
 *
 * When inactive past [INACTIVITY_THRESHOLD_MS] (and respecting a 24-hour cooldown and
 * daytime hours), uses ASL Beats' integrated AI ([AiRepository], with BYOK and offline
 * fallbacks) to craft a friendly, personalized notification in the Android notification panel.
 */
@Singleton
class InactivityReengagementManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: MusicDatabase,
    private val unifiedAiClient: UnifiedAiClient,
    private val remoteConfigRepository: RemoteConfigRepository,
) {
    private val prefs by lazy {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun ensureNotificationChannel() {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.ai_reengagement_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = context.getString(R.string.ai_reengagement_channel_desc)
            }
            manager.createNotificationChannel(channel)
        }
    }

    fun isEnabled(): Boolean = prefs.getBoolean(KEY_ENABLED, true)

    fun setEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ENABLED, enabled).apply()
        if (enabled) {
            ensureNotificationChannel()
            schedulePeriodicCheck()
        } else {
            cancelScheduledChecks()
            cancelActiveNotification()
        }
    }

    fun onAppActive(nowMs: Long = System.currentTimeMillis()) {
        prefs.edit().putLong(KEY_LAST_ACTIVE_MS, nowMs).apply()
        cancelActiveNotification()
        if (isEnabled()) {
            schedulePeriodicCheck()
        }
    }

    fun onPlaybackActive(nowMs: Long = System.currentTimeMillis()) {
        prefs.edit()
            .putLong(KEY_LAST_ACTIVE_MS, nowMs)
            .putLong(KEY_LAST_PLAYBACK_MS, nowMs)
            .apply()
        cancelActiveNotification()
    }

    fun schedulePeriodicCheck() {
        if (!isEnabled()) return
        ensureNotificationChannel()
        val request = PeriodicWorkRequestBuilder<InactivityReengagementWorker>(
            CHECK_INTERVAL_HOURS,
            TimeUnit.HOURS,
        )
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.NOT_REQUIRED)
                    .setRequiresBatteryNotLow(true)
                    .build(),
            )
            .build()

        runCatching {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }.onFailure { err ->
            Timber.tag(TAG).d(err, "Could not schedule inactivity re-engagement worker")
        }
    }

    fun cancelScheduledChecks() {
        runCatching {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
        }
    }

    fun cancelActiveNotification() {
        runCatching {
            NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
        }
    }

    /**
     * Executed by [InactivityReengagementWorker]. Checks inactivity duration, quiet hours,
     * cooldown, and notification permissions, then generates and posts a personalized AI reminder.
     */
    suspend fun checkAndNotifyIfInactive(nowMs: Long = System.currentTimeMillis()): Boolean =
        withContext(Dispatchers.IO) {
            val enabled = isEnabled()
            val lastActiveMs = maxOf(
                prefs.getLong(KEY_LAST_ACTIVE_MS, 0L),
                prefs.getLong(KEY_LAST_PLAYBACK_MS, 0L),
            )
            val lastNotifiedMs = prefs.getLong(KEY_LAST_NOTIFIED_MS, 0L)
            val localHour = Instant.ofEpochMilli(nowMs).atZone(ZoneId.systemDefault()).hour

            val shouldNotify = shouldSendReengagementNotification(
                lastActiveMs = lastActiveMs,
                lastNotifiedMs = lastNotifiedMs,
                nowMs = nowMs,
                localHour = localHour,
                isAppVisibleNow = remoteConfigRepository.isAppVisible.value,
                isPlayingNow = remoteConfigRepository.isPlaying.value,
                enabled = enabled,
            )
            if (!shouldNotify) return@withContext false
            if (!canPostNotification()) return@withContext false

            val hoursAway = ((nowMs - lastActiveMs) / HOUR_MS).coerceAtLeast(1L)
            val recentTracks = loadRecentTrackHints()
            val copy = generateAiNotificationCopy(
                hoursAway = hoursAway,
                localHour = localHour,
                recentTracks = recentTracks,
            )

            val posted = postNotification(copy)
            if (posted) {
                prefs.edit().putLong(KEY_LAST_NOTIFIED_MS, nowMs).apply()
            }
            posted
        }

    private suspend fun loadRecentTrackHints(): List<String> = runCatching {
        database.recentlyPlayedSongs(limit = 3)
            .first()
            .mapNotNull { song ->
                val title = song.song.title.trim()
                if (title.isEmpty()) return@mapNotNull null
                val artist = song.artists.firstOrNull()?.name?.trim().orEmpty()
                if (artist.isNotEmpty()) "$title by $artist" else title
            }
            .distinct()
            .take(3)
    }.getOrDefault(emptyList())

    private suspend fun generateAiNotificationCopy(
        hoursAway: Long,
        localHour: Int,
        recentTracks: List<String>,
    ): AiNotificationCopy {
        val timeOfDay = when (localHour) {
            in 5..11 -> "morning"
            in 12..16 -> "afternoon"
            in 17..20 -> "evening"
            else -> "night"
        }
        val awayText = if (hoursAway >= 24L) {
            val days = (hoursAway / 24L).coerceAtLeast(1L)
            if (days == 1L) "1 day" else "$days days"
        } else {
            "$hoursAway hours"
        }
        val tasteLine = if (recentTracks.isNotEmpty()) {
            "Recent tracks the listener enjoyed: ${recentTracks.joinToString("; ")}."
        } else {
            "No recent tracks available."
        }

        val systemInstruction =
            "You are the friendly music companion inside ASL Beats. Write one short, warm, catchy Android push notification inviting the listener back to play music. Never sound guilt-trippy or robotic. Reply ONLY with valid JSON: {\"title\":\"...\",\"body\":\"...\"} where title is <= 45 chars and body is 1 short sentence <= 120 chars."
        val userPrompt =
            "The listener hasn't played music on ASL Beats for $awayText. Local time of day: $timeOfDay. $tasteLine Generate a fresh, natural notification title and body."

        // 1. Try ASL Beats' integrated cloud AI (Supabase openrouter-proxy)
        val cloudReply = withTimeoutOrNull(AI_TIMEOUT_MS) {
            AiRepository.chat("$systemInstruction\n\n$userPrompt").getOrNull()
        }
        parseNotificationCopy(cloudReply)?.let { return it }

        // 2. Fall back to user's configured BYOK AI key if available
        val byokReply = unifiedAiClient.generateWithByokOnly(
            prompt = userPrompt,
            systemInstruction = systemInstruction,
            expectJson = true,
            temperature = 0.75f,
            timeoutMs = 8_000L,
        )
        parseNotificationCopy(byokReply)?.let { return it }

        // 3. Graceful offline/local personalized fallback
        return buildFallbackCopy(
            hoursAway = hoursAway,
            localHour = localHour,
            recentTracks = recentTracks,
        )
    }

    private fun canPostNotification(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    private fun postNotification(copy: AiNotificationCopy): Boolean {
        ensureNotificationChannel()
        if (!canPostNotification()) return false

        val intent = Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_MAIN
            addCategory(Intent.CATEGORY_LAUNCHER)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.mochy_notification)
            .setContentTitle(copy.title)
            .setContentText(copy.body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(copy.body))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .build()

        return runCatching {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
            true
        }.onFailure { err ->
            Timber.tag(TAG).d(err, "Failed to post AI re-engagement notification")
        }.getOrDefault(false)
    }

    companion object {
        private const val TAG = "AiReengagement"
        private const val PREFS_NAME = "asl_ai_reengagement_prefs"
        private const val KEY_LAST_ACTIVE_MS = "last_active_ms"
        private const val KEY_LAST_PLAYBACK_MS = "last_playback_ms"
        private const val KEY_LAST_NOTIFIED_MS = "last_notified_ms"
        private const val KEY_ENABLED = "reengagement_enabled"

        const val CHANNEL_ID = "ai_reengagement"
        const val NOTIFICATION_ID = 4201
        const val WORK_NAME = "asl_ai_inactivity_reengagement"

        private const val HOUR_MS = 60L * 60L * 1000L
        const val INACTIVITY_THRESHOLD_MS = 12L * HOUR_MS
        const val NOTIFICATION_COOLDOWN_MS = 24L * HOUR_MS
        const val QUIET_HOURS_END = 8
        const val QUIET_HOURS_START = 23
        private const val CHECK_INTERVAL_HOURS = 4L
        private const val AI_TIMEOUT_MS = 12_000L

        internal fun shouldSendReengagementNotification(
            lastActiveMs: Long,
            lastNotifiedMs: Long,
            nowMs: Long,
            localHour: Int,
            isAppVisibleNow: Boolean,
            isPlayingNow: Boolean,
            enabled: Boolean,
        ): Boolean {
            if (!enabled) return false
            if (isAppVisibleNow || isPlayingNow) return false
            if (lastActiveMs <= 0L) return false
            if (nowMs <= lastActiveMs) return false
            if ((nowMs - lastActiveMs) < INACTIVITY_THRESHOLD_MS) return false
            if (lastNotifiedMs > 0L && (nowMs - lastNotifiedMs) < NOTIFICATION_COOLDOWN_MS) return false
            if (localHour !in QUIET_HOURS_END until QUIET_HOURS_START) return false
            return true
        }

        internal fun parseNotificationCopy(raw: String?): AiNotificationCopy? {
            val cleaned = UnifiedAiClient.stripCodeFences(raw.orEmpty()).trim()
            if (cleaned.isEmpty()) return null

            // Prefer JSON object extraction (even if wrapped in minor surrounding text)
            val jsonStart = cleaned.indexOf('{')
            val jsonEnd = cleaned.lastIndexOf('}')
            if (jsonStart in 0 until jsonEnd) {
                val jsonSlice = cleaned.substring(jsonStart, jsonEnd + 1)
                val parsed = runCatching {
                    val obj = JSONObject(jsonSlice)
                    val title = sanitizeLine(obj.optString("title"), maxLength = 52)
                    val body = sanitizeLine(obj.optString("body"), maxLength = 150)
                    if (title.isNotEmpty() && body.isNotEmpty()) {
                        AiNotificationCopy(title = title, body = body)
                    } else {
                        null
                    }
                }.getOrNull()
                if (parsed != null) return parsed
            }

            // Fallback: 2-line plain text reply
            val lines = cleaned.lines()
                .map { it.trim().removePrefix("Title:").removePrefix("Body:").trim().trim('"') }
                .filter { it.isNotEmpty() }
            if (lines.size >= 2) {
                val title = sanitizeLine(lines[0], maxLength = 52)
                val body = sanitizeLine(lines[1], maxLength = 150)
                if (title.isNotEmpty() && body.isNotEmpty()) {
                    return AiNotificationCopy(title = title, body = body)
                }
            }
            return null
        }

        internal fun buildFallbackCopy(
            hoursAway: Long,
            localHour: Int,
            recentTracks: List<String>,
        ): AiNotificationCopy {
            val firstTrack = recentTracks.firstOrNull()
            val title = when {
                hoursAway >= 24L -> "Your music misses you"
                localHour in 8..11 -> "Start your morning with a vibe"
                localHour in 12..16 -> "Need an afternoon boost?"
                else -> "Ready to unwind with music?"
            }
            val body = if (firstTrack != null) {
                "Jump back into ASL Beats — queue up $firstTrack or let AI DJ pick what's next."
            } else if (hoursAway >= 24L) {
                "It's been a little while! Open ASL Beats and let AI DJ spin a fresh mix for you."
            } else {
                "Take a breather with your favorite tracks or try a fresh AI DJ mix on ASL Beats."
            }
            return AiNotificationCopy(title = title, body = body)
        }

        private fun sanitizeLine(raw: String, maxLength: Int): String {
            val singleLine = raw.replace('\n', ' ').replace('\r', ' ').replace(Regex("\\s+"), " ").trim()
            return if (singleLine.length <= maxLength) singleLine else singleLine.take(maxLength - 1).trimEnd() + "…"
        }
    }
}
