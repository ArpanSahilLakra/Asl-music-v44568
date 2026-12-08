package com.mochyy.mochymusic.alarm

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.mochyy.mochymusic.MainActivity
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.playback.MusicService
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import timber.log.Timber

class MusicAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val appContext = context.applicationContext
        val alarmId = intent.getLongExtra(MusicAlarmScheduler.EXTRA_ALARM_ID, 0L)
        val label = intent.getStringExtra(MusicAlarmScheduler.EXTRA_ALARM_LABEL)
            ?.takeIf { it.isNotBlank() } ?: "ASL Beats Wake-Up Mix"
        val fadeSeconds = intent.getIntExtra(MusicAlarmScheduler.EXTRA_FADE_IN_SECONDS, 20)
        val repeatDaysMask = intent.getIntExtra(MusicAlarmScheduler.EXTRA_REPEAT_DAYS_MASK, 0)
        val targetSongId = intent.getStringExtra(MusicAlarmScheduler.EXTRA_TARGET_SONG_ID)
        val targetPlaylistId = intent.getStringExtra(MusicAlarmScheduler.EXTRA_TARGET_PLAYLIST_ID)

        ensureChannel(appContext)

        val openAppIntent = Intent(appContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(MusicAlarmScheduler.EXTRA_ALARM_ID, alarmId)
            putExtra(MusicAlarmScheduler.EXTRA_FADE_IN_SECONDS, fadeSeconds)
            putExtra(MusicService.EXTRA_START_ALARM_PLAYBACK, true)
            putExtra(MusicService.EXTRA_ALARM_LABEL, label)
            putExtra(MusicService.EXTRA_ALARM_FADE_IN_SECONDS, fadeSeconds)
            if (!targetSongId.isNullOrBlank()) {
                putExtra(MusicService.EXTRA_ALARM_TARGET_SONG_ID, targetSongId)
            }
            if (!targetPlaylistId.isNullOrBlank()) {
                putExtra(MusicService.EXTRA_ALARM_TARGET_PLAYLIST_ID, targetPlaylistId)
            }
        }
        val contentIntent = PendingIntent.getActivity(
            appContext,
            alarmId.toInt(),
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        fun postAlarmNotification(contentText: String) {
            val canNotify = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
            if (!canNotify) return

            val notification = NotificationCompat.Builder(appContext, CHANNEL_ID)
                .setSmallIcon(R.drawable.music_note)
                .setContentTitle(label)
                .setContentText(contentText)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setAutoCancel(true)
                .setContentIntent(contentIntent)
                .addAction(
                    R.drawable.play,
                    appContext.getString(R.string.notification_alarm_play_action),
                    contentIntent,
                )
                .build()
            NotificationManagerCompat.from(appContext).notify(NOTIFICATION_BASE_ID + alarmId.toInt(), notification)
        }

        postAlarmNotification(
            appContext.getString(R.string.notification_alarm_playing_text, fadeSeconds),
        )

        if (!com.mochyy.mochymusic.remote.RemoteConfigRepository.isBannedFast(appContext)) {
            val serviceIntent = Intent(appContext, MusicService::class.java).apply {
                action = MusicService.ACTION_START_ALARM_PLAYBACK
                putExtra(MusicService.EXTRA_ALARM_LABEL, label)
                putExtra(MusicService.EXTRA_ALARM_FADE_IN_SECONDS, fadeSeconds)
                if (!targetSongId.isNullOrBlank()) {
                    putExtra(MusicService.EXTRA_ALARM_TARGET_SONG_ID, targetSongId)
                }
                if (!targetPlaylistId.isNullOrBlank()) {
                    putExtra(MusicService.EXTRA_ALARM_TARGET_PLAYLIST_ID, targetPlaylistId)
                }
            }
            try {
                ContextCompat.startForegroundService(appContext, serviceIntent)
            } catch (e: Exception) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    e is android.app.ForegroundServiceStartNotAllowedException
                ) {
                    Timber.w(
                        e,
                        "ForegroundServiceStartNotAllowedException for alarm %d; requiring user tap on alarm notification",
                        alarmId,
                    )
                    postAlarmNotification(appContext.getString(R.string.notification_alarm_tap_to_play))
                } else {
                    Timber.e(e, "Failed to start MusicService foreground service for alarm %d", alarmId)
                }
            }
        }

        if (alarmId > 0L) {
            val pendingResult = goAsync()
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                try {
                    val database = EntryPointAccessors.fromApplication(
                        appContext,
                        MusicAlarmBootEntryPoint::class.java,
                    ).musicDatabase()
                    val savedAlarm = database.aiStudioDao.getMusicAlarmById(alarmId)
                    if (savedAlarm != null) {
                        if (savedAlarm.repeatDaysMask != 0) {
                            MusicAlarmScheduler.schedule(appContext, savedAlarm)
                        } else {
                            database.aiStudioDao.setMusicAlarmEnabled(alarmId, false)
                        }
                    } else if (repeatDaysMask == 0) {
                        database.aiStudioDao.setMusicAlarmEnabled(alarmId, false)
                    }
                } catch (e: Exception) {
                    Timber.w(e, "Failed to update/reschedule alarm state after firing id=%d", alarmId)
                } finally {
                    pendingResult.finish()
                }
            }
        }
    }

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "ASL Beats Music Alarms",
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply {
                    description = "Scheduled musical wake-up notifications"
                }
                manager.createNotificationChannel(channel)
            }
        }
    }

    companion object {
        private const val CHANNEL_ID = "asl_beats_music_alarms"
        private const val NOTIFICATION_BASE_ID = 42_100
    }
}
