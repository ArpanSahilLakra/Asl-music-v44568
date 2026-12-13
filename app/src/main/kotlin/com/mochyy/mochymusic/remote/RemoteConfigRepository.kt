package com.mochyy.mochymusic.remote

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.mochyy.mochymusic.BuildConfig
import com.mochyy.mochymusic.constants.CrossfadeEnabledKey
import com.mochyy.mochymusic.constants.CrossmixMode
import com.mochyy.mochymusic.constants.CrossmixModeKey
import com.mochyy.mochymusic.di.ApplicationScope
import com.mochyy.mochymusic.utils.dataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import timber.log.Timber
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

val LocalRemoteConfigRepository = staticCompositionLocalOf<RemoteConfigRepository?> { null }

@Serializable
private data class HeartbeatRpcPayload(
    @SerialName("p_user_id") val userId: String,
    @SerialName("p_device_model") val deviceModel: String,
    @SerialName("p_android_version") val androidVersion: String,
    @SerialName("p_version_code") val versionCode: Int,
    @SerialName("p_version_name") val versionName: String,
    @SerialName("p_is_playing") val isPlaying: Boolean,
    @SerialName("p_plays") val plays: Int,
    @SerialName("p_downloads") val downloads: Int,
    @SerialName("p_ai_dj") val aiDj: Int,
    @SerialName("p_hum_search") val humSearch: Int,
    @SerialName("p_rewarded_ads") val rewardedAds: Int,
)

@Serializable
private data class SendFeedbackRpcPayload(
    @SerialName("p_user_id") val userId: String,
    @SerialName("p_type") val type: String,
    @SerialName("p_message") val message: String,
    @SerialName("p_version_code") val versionCode: Int,
    @SerialName("p_device") val device: String,
)

@Serializable
private data class TrackAdRpcPayload(
    @SerialName("p_ad_id") val adId: String,
    @SerialName("p_event") val event: String,
)

@Singleton
class RemoteConfigRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    private val _snapshot = MutableStateFlow(RemoteConfigSnapshot())
    val snapshot: StateFlow<RemoteConfigSnapshot> = _snapshot.asStateFlow()

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    private val _isHeartbeatRefreshing = MutableStateFlow(false)
    val isHeartbeatRefreshing: StateFlow<Boolean> = _isHeartbeatRefreshing.asStateFlow()

    private val _dismissedOptionalUpdateVersion = MutableStateFlow(0)
    val dismissedOptionalUpdateVersion: StateFlow<Int> = _dismissedOptionalUpdateVersion.asStateFlow()

    private val _seenAnnouncementIds = MutableStateFlow<Set<String>>(emptySet())
    val seenAnnouncementIds: StateFlow<Set<String>> = _seenAnnouncementIds.asStateFlow()

    private val _privacyConsentLoaded = MutableStateFlow(false)
    val privacyConsentLoaded: StateFlow<Boolean> = _privacyConsentLoaded.asStateFlow()

    private val _privacyConsentAccepted = MutableStateFlow(true)
    val privacyConsentAccepted: StateFlow<Boolean> = _privacyConsentAccepted.asStateFlow()

    private val _userState = MutableStateFlow(RemoteUserState())
    val userState: StateFlow<RemoteUserState> = _userState.asStateFlow()

    private val _shortUserId = MutableStateFlow("")
    val shortUserId: StateFlow<String> = _shortUserId.asStateFlow()

    private val _heartbeatSucceededInSession = MutableStateFlow(false)
    val heartbeatSucceededInSession: StateFlow<Boolean> = _heartbeatSucceededInSession.asStateFlow()

    private val _heartbeatSuccessCount = MutableStateFlow(0)
    val heartbeatSuccessCount: StateFlow<Int> = _heartbeatSuccessCount.asStateFlow()

    private val _pendingDirectMessages = MutableStateFlow<List<RemoteDirectMessage>>(emptyList())
    val pendingDirectMessages: StateFlow<List<RemoteDirectMessage>> = _pendingDirectMessages.asStateFlow()

    private val _isAppVisible = MutableStateFlow(false)
    val isAppVisible: StateFlow<Boolean> = _isAppVisible.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _dailyAdCounts = MutableStateFlow<Map<String, Int>>(emptyMap())
    val dailyAdCounts: StateFlow<Map<String, Int>> = _dailyAdCounts.asStateFlow()

    private val _lastInterstitialShownMs = MutableStateFlow(0L)
    val lastInterstitialShownMs: StateFlow<Long> = _lastInterstitialShownMs.asStateFlow()

    private val _interstitialStateLoaded = MutableStateFlow(false)
    val interstitialStateLoaded: StateFlow<Boolean> = _interstitialStateLoaded.asStateFlow()

    private val fetchMutex = Mutex()
    private val heartbeatMutex = Mutex()
    private val countersMutex = Mutex()
    private val messageAckMutex = Mutex()
    private val userIdMutex = Mutex()
    private val crashUploadMutex = Mutex()
    private val adCapMutex = Mutex()
    private val loopControlLock = Any()

    private val lastConfigAttemptMs = AtomicLong(0L)
    private val lastPlayPauseHeartbeatElapsedMs = AtomicLong(0L)
    private val lastVisibilityHeartbeatElapsedMs = AtomicLong(0L)
    private val persistedLoaded = AtomicBoolean(false)
    private val interstitialShownThisSession = AtomicBoolean(false)

    @Volatile
    private var cachedFullUserId: String? = null

    @Volatile
    private var pendingGoogleIdToken: String? = null

    @Volatile
    private var lastLinkedGoogleTokenHash: String? = null

    @Volatile
    private var dailyAdCountsDate: String = LocalDate.now().toString()

    private var usageCounters = RemoteUsageCounters()
    private var dismissedDirectMessageIds: Set<String> = emptySet()
    private var pendingAckMessageIds: Set<String> = emptySet()
    private val recordedAdImpressionIds: MutableSet<String> = java.util.Collections.synchronizedSet(mutableSetOf())
    private var lastSeenConfigVersion: Long = 0L

    private var periodicHeartbeatJob: Job? = null
    private var deferredPlayPauseJob: Job? = null

    init {
        scope.launch(Dispatchers.IO) {
            _userState.value = readFastUserState(context)
            loadPersistedState()
            ensureUserIdComputed()
            com.mochyy.mochymusic.ui.launch.LaunchGate.awaitIntro()
            refreshIfNeeded(force = false)
            if (_isAppVisible.value || _isPlaying.value) {
                sendHeartbeatNow()
                updatePeriodicHeartbeatLoop()
            }
            if (_privacyConsentAccepted.value) {
                uploadPendingCrashIfNeeded()
                retryPendingMessageAcks()
            }
        }
    }

    private suspend fun loadPersistedState() {
        val prefs = runCatching { context.dataStore.data.first() }.onFailure { err ->
            Timber.tag(TAG).d(err, "Failed to read remote preferences; using defaults")
        }.getOrNull()

        if (prefs != null) {
            _dismissedOptionalUpdateVersion.value = prefs[DismissedOptionalUpdateVersionKey] ?: 0
            _seenAnnouncementIds.value = prefs[SeenAnnouncementIdsKey] ?: emptySet()
            _privacyConsentAccepted.value = prefs[RemotePrivacyAcceptedKey] ?: true
            lastSeenConfigVersion = prefs[RemoteConfigVersionKey] ?: 0L

            val loadedDismissedDm = prefs[DismissedDirectMessageIdsKey] ?: emptySet()
            val loadedPendingAck = prefs[PendingAckDirectMessageIdsKey] ?: emptySet()
            messageAckMutex.withLock {
                dismissedDirectMessageIds = dismissedDirectMessageIds + loadedDismissedDm
                pendingAckMessageIds = pendingAckMessageIds + loadedPendingAck

                val cachedPendingDmRaw = prefs[PendingDirectMessagesKey]
                if (!cachedPendingDmRaw.isNullOrBlank()) {
                    runCatching {
                        json.decodeFromString<List<RemoteDirectMessage>>(cachedPendingDmRaw)
                    }.getOrNull()?.let { restoredMessages ->
                        val existingIds = _pendingDirectMessages.value.map { it.id }.toSet()
                        val validRestored = restoredMessages.filter { msg ->
                            msg.id.isNotBlank() &&
                                msg.id !in dismissedDirectMessageIds &&
                                msg.id !in pendingAckMessageIds &&
                                msg.id !in existingIds &&
                                (msg.title.isNotBlank() || msg.body.isNotBlank())
                        }
                        if (validRestored.isNotEmpty()) {
                            _pendingDirectMessages.value = validRestored + _pendingDirectMessages.value
                        }
                    }
                }
            }

            countersMutex.withLock {
                val restoredPlays = (prefs[CounterPlaysKey] ?: 0).coerceAtLeast(0)
                val restoredDownloads = (prefs[CounterDownloadsKey] ?: 0).coerceAtLeast(0)
                val restoredAiDj = (prefs[CounterAiDjKey] ?: 0).coerceAtLeast(0)
                val restoredHumSearch = (prefs[CounterHumSearchKey] ?: 0).coerceAtLeast(0)
                val restoredRewarded = (prefs[CounterRewardedAdsKey] ?: 0).coerceAtLeast(0)
                val hadEarlyIncrements = usageCounters != RemoteUsageCounters()
                usageCounters = RemoteUsageCounters(
                    plays = usageCounters.plays + restoredPlays,
                    downloads = usageCounters.downloads + restoredDownloads,
                    aiDj = usageCounters.aiDj + restoredAiDj,
                    humSearch = usageCounters.humSearch + restoredHumSearch,
                    rewardedAds = usageCounters.rewardedAds + restoredRewarded,
                )
                if (hadEarlyIncrements) {
                    persistCountersLocked(usageCounters)
                }
            }

            val cachedUserRaw = prefs[RemoteUserStateKey]
            if (!cachedUserRaw.isNullOrBlank()) {
                runCatching { json.decodeFromString<RemoteUserState>(cachedUserRaw) }
                    .getOrNull()
                    ?.let { restoredUser ->
                        _userState.value = restoredUser
                        writeFastUserState(context, restoredUser)
                    }
            }

            val cachedConfigRaw = prefs[RemoteConfigCacheKey]
            if (!cachedConfigRaw.isNullOrBlank()) {
                runCatching { json.decodeFromString<RemoteConfigSnapshot>(cachedConfigRaw) }
                    .onFailure { err ->
                        Timber.tag(TAG).d(err, "Failed to decode cached remote config; keeping defaults")
                    }
                    .getOrNull()
                    ?.let { restored ->
                        _snapshot.value = restored
                        applyFeatureFlagSideEffects(restored)
                    }
            }

            val today = LocalDate.now().toString()
            val storedAdDate = prefs[CustomAdDailyDateKey]
            adCapMutex.withLock {
                if (storedAdDate == today) {
                    val rawCounts = prefs[CustomAdDailyCountsKey]
                    val restoredCounts = if (!rawCounts.isNullOrBlank()) {
                        runCatching { json.decodeFromString<Map<String, Int>>(rawCounts) }.getOrNull().orEmpty()
                    } else {
                        emptyMap()
                    }
                    val merged = restoredCounts.toMutableMap()
                    _dailyAdCounts.value.forEach { (id, count) ->
                        merged[id] = (merged[id] ?: 0) + count
                    }
                    dailyAdCountsDate = today
                    _dailyAdCounts.value = merged
                } else {
                    dailyAdCountsDate = today
                    if (_dailyAdCounts.value.isEmpty()) {
                        _dailyAdCounts.value = emptyMap()
                    }
                }
            }
            _lastInterstitialShownMs.value = prefs[CustomAdLastInterstitialMsKey] ?: 0L
        }
        persistedLoaded.set(true)
        _privacyConsentLoaded.value = true
        _interstitialStateLoaded.value = true
    }

    /**
     * Returns the exact same hashed `user_id` used by the heartbeat RPC.
     */
    suspend fun getHeartbeatUserId(): String = ensureUserIdComputed()

    /**
     * Computes `user_id` = lowercase hex SHA-256 of `"aslbeats:" + ANDROID_ID` (64 chars).
     * Falls back to hashing a DataStore-persisted random UUID if ANDROID_ID is empty.
     * NEVER logs raw ANDROID_ID or `user_id`.
     */
    private suspend fun ensureUserIdComputed(): String {
        cachedFullUserId?.let { return it }
        return userIdMutex.withLock {
            cachedFullUserId?.let { return@withLock it }
            @SuppressLint("HardwareIds")
            val androidId = runCatching {
                Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
            }.getOrNull()?.trim().orEmpty()

            val seed = if (androidId.isNotEmpty()) {
                "aslbeats:$androidId"
            } else {
                val existing = runCatching { context.dataStore.data.first()[FallbackUserUuidKey] }.getOrNull()
                val fallbackUuid = if (!existing.isNullOrBlank()) {
                    existing
                } else {
                    val created = UUID.randomUUID().toString()
                    runCatching {
                        context.dataStore.edit { prefs ->
                            if (prefs[FallbackUserUuidKey].isNullOrBlank()) {
                                prefs[FallbackUserUuidKey] = created
                            }
                        }
                    }
                    runCatching { context.dataStore.data.first()[FallbackUserUuidKey] }.getOrNull() ?: created
                }
                "aslbeats:$fallbackUuid"
            }

            val hashed = sha256Hex(seed)
            cachedFullUserId = hashed
            _shortUserId.value = hashed.take(12)
            hashed
        }
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        val chars = CharArray(digest.size * 2)
        val hexDigits = "0123456789abcdef"
        for (i in digest.indices) {
            val v = digest[i].toInt() and 0xFF
            chars[i * 2] = hexDigits[v ushr 4]
            chars[i * 2 + 1] = hexDigits[v and 0x0F]
        }
        return String(chars)
    }

    fun isCurrentlyBanned(now: Instant = Instant.now()): Boolean =
        _userState.value.isCurrentlyBanned(now)

    fun isVip(): Boolean = _userState.value.vip

    /**
     * Called when the user taps "Agree and continue" on the first-launch privacy notice.
     * Enables heartbeat, mark_message_read, and send_feedback RPCs.
     */
    fun acceptPrivacyNotice() {
        if (_privacyConsentAccepted.value) return
        _privacyConsentAccepted.value = true
        scope.launch(Dispatchers.IO) {
            runCatching {
                context.dataStore.edit { prefs ->
                    prefs[RemotePrivacyAcceptedKey] = true
                }
            }
            ensureUserIdComputed()
            uploadPendingCrashIfNeeded()
            retryPendingMessageAcks()
            sendHeartbeatNow()
            updatePeriodicHeartbeatLoop()
        }
    }

    /**
     * Called by MainActivity onStart/onResume (true) and onStop (false).
     * Drives remote config refresh (15-min throttle) and heartbeat lifecycle (2-min loop while visible or playing).
     */
    fun onAppVisibilityChanged(visible: Boolean) {
        val wasVisible = _isAppVisible.value
        _isAppVisible.value = visible
        if (visible) {
            val prevAttempt = lastConfigAttemptMs.get()
            val shouldForceForegroundRefresh = !wasVisible &&
                (prevAttempt == 0L || (System.currentTimeMillis() - prevAttempt) >= FOREGROUND_REFRESH_DEBOUNCE_MS)
            triggerRefresh(force = shouldForceForegroundRefresh)
            if (!wasVisible) {
                val nowElapsed = SystemClock.elapsedRealtime()
                val prevElapsed = lastVisibilityHeartbeatElapsedMs.get()
                if (prevElapsed == 0L || (nowElapsed - prevElapsed) >= VISIBILITY_HEARTBEAT_DEBOUNCE_MS) {
                    lastVisibilityHeartbeatElapsedMs.set(nowElapsed)
                    scope.launch(Dispatchers.IO) {
                        sendHeartbeatNow()
                        if (_privacyConsentAccepted.value) {
                            uploadPendingCrashIfNeeded()
                            retryPendingMessageAcks()
                        }
                    }
                }
            }
            updatePeriodicHeartbeatLoop()
        } else {
            updatePeriodicHeartbeatLoop()
        }
    }

    /**
     * Called by MusicService when playback starts or pauses.
     * Triggers a heartbeat at most once per 30 seconds; if held back, sends when the 30 seconds end.
     * Stops the 2-minute periodic loop when neither visible nor playing.
     */
    fun onPlaybackPlayingChanged(playing: Boolean) {
        val changed = _isPlaying.value != playing
        _isPlaying.value = playing
        updatePeriodicHeartbeatLoop()
        if (!changed) return

        val nowElapsed = SystemClock.elapsedRealtime()
        val lastElapsed = lastPlayPauseHeartbeatElapsedMs.get()
        val elapsedSince = nowElapsed - lastElapsed

        synchronized(loopControlLock) {
            if (lastElapsed == 0L || elapsedSince >= PLAY_PAUSE_MIN_INTERVAL_MS) {
                deferredPlayPauseJob?.cancel()
                deferredPlayPauseJob = null
                lastPlayPauseHeartbeatElapsedMs.set(nowElapsed)
                scope.launch(Dispatchers.IO) {
                    sendHeartbeatNow()
                }
            } else if (deferredPlayPauseJob?.isActive != true) {
                val remainingMs = (PLAY_PAUSE_MIN_INTERVAL_MS - elapsedSince).coerceAtLeast(100L)
                deferredPlayPauseJob = scope.launch(Dispatchers.IO) {
                    delay(remainingMs)
                    lastPlayPauseHeartbeatElapsedMs.set(SystemClock.elapsedRealtime())
                    sendHeartbeatNow()
                    synchronized(loopControlLock) {
                        deferredPlayPauseJob = null
                    }
                }
            }
        }
    }

    private fun updatePeriodicHeartbeatLoop() {
        val shouldRun = _isAppVisible.value || _isPlaying.value
        synchronized(loopControlLock) {
            if (shouldRun) {
                if (periodicHeartbeatJob?.isActive != true) {
                    periodicHeartbeatJob = scope.launch(Dispatchers.IO) {
                        while (isActive && (_isAppVisible.value || _isPlaying.value)) {
                            delay(HEARTBEAT_INTERVAL_MS)
                            if (!_isAppVisible.value && !_isPlaying.value) break
                            sendHeartbeatNow()
                        }
                    }
                }
            } else {
                periodicHeartbeatJob?.cancel()
                periodicHeartbeatJob = null
            }
        }
    }

    fun recordPlay() = incrementCounter { it.copy(plays = it.plays + 1) }

    fun recordDownloadCompleted() = incrementCounter { it.copy(downloads = it.downloads + 1) }

    fun recordAiDjUse() = incrementCounter { it.copy(aiDj = it.aiDj + 1) }

    fun recordHumSearchUse() = incrementCounter { it.copy(humSearch = it.humSearch + 1) }

    fun recordRewardedAdEarned() = incrementCounter { it.copy(rewardedAds = it.rewardedAds + 1) }

    private fun incrementCounter(transform: (RemoteUsageCounters) -> RemoteUsageCounters) {
        scope.launch(Dispatchers.IO) {
            countersMutex.withLock {
                usageCounters = transform(usageCounters)
                persistCountersLocked(usageCounters)
            }
        }
    }

    private suspend fun persistCountersLocked(counters: RemoteUsageCounters) {
        runCatching {
            context.dataStore.edit { prefs ->
                prefs[CounterPlaysKey] = counters.plays
                prefs[CounterDownloadsKey] = counters.downloads
                prefs[CounterAiDjKey] = counters.aiDj
                prefs[CounterHumSearchKey] = counters.humSearch
                prefs[CounterRewardedAdsKey] = counters.rewardedAds
            }
        }
    }

    /**
     * Called by Retry button on the Suspended screen to check ban status immediately.
     */
    fun retryHeartbeatNow() {
        scope.launch(Dispatchers.IO) {
            _isHeartbeatRefreshing.value = true
            try {
                sendHeartbeatNow()
            } finally {
                _isHeartbeatRefreshing.value = false
            }
        }
    }

    suspend fun sendHeartbeatNow(): Boolean = withContext(Dispatchers.IO) {
        if (!SupabaseConfig.isConfigured) {
            return@withContext false
        }

        heartbeatMutex.withLock {
            val userId = ensureUserIdComputed()
            val sentCounts = countersMutex.withLock { usageCounters }
            val deviceModel = Build.MODEL?.trim().orEmpty().ifBlank { "Android" }
            val androidVersion = Build.VERSION.RELEASE?.trim().orEmpty().ifBlank { Build.VERSION.SDK_INT.toString() }

            val payload = json.encodeToString(
                HeartbeatRpcPayload(
                    userId = userId,
                    deviceModel = deviceModel,
                    androidVersion = androidVersion,
                    versionCode = BuildConfig.VERSION_CODE,
                    versionName = BuildConfig.VERSION_NAME,
                    isPlaying = _isPlaying.value,
                    plays = sentCounts.plays,
                    downloads = sentCounts.downloads,
                    aiDj = sentCounts.aiDj,
                    humSearch = sentCounts.humSearch,
                    rewardedAds = sentCounts.rewardedAds,
                )
            )

            val response = httpPostRpc(
                urlString = "${SupabaseConfig.SUPABASE_URL}/rest/v1/rpc/heartbeat",
                apiKey = SupabaseConfig.SUPABASE_PUBLISHABLE_KEY,
                jsonBody = payload,
            ) ?: return@withLock false

            if (response.code !in 200..299) {
                Timber.tag(TAG).d("Heartbeat RPC HTTP %d", response.code)
                return@withLock false
            }

            // Subtract ONLY the exact amounts sent, preserving increments recorded while in flight.
            countersMutex.withLock {
                usageCounters = RemoteUsageCounters(
                    plays = (usageCounters.plays - sentCounts.plays).coerceAtLeast(0),
                    downloads = (usageCounters.downloads - sentCounts.downloads).coerceAtLeast(0),
                    aiDj = (usageCounters.aiDj - sentCounts.aiDj).coerceAtLeast(0),
                    humSearch = (usageCounters.humSearch - sentCounts.humSearch).coerceAtLeast(0),
                    rewardedAds = (usageCounters.rewardedAds - sentCounts.rewardedAds).coerceAtLeast(0),
                )
                persistCountersLocked(usageCounters)
            }

            val reply = parseHeartbeatReply(response.body)
            if (reply != null) {
                val updatedUserState = RemoteUserState(
                    banned = reply.banned,
                    banReason = reply.banReason?.trim()?.takeIf { it.isNotEmpty() },
                    bannedUntil = reply.bannedUntil?.trim()?.takeIf { it.isNotEmpty() },
                    vip = reply.vip,
                )
                _userState.value = updatedUserState
                persistUserState(updatedUserState)

                if (reply.messages.isNotEmpty()) {
                    mergeIncomingDirectMessages(reply.messages)
                }

                if (reply.configVersion > 0L && reply.configVersion != lastSeenConfigVersion) {
                    val refreshed = refreshIfNeeded(force = true)
                    if (refreshed) {
                        persistConfigVersion(reply.configVersion)
                        Timber.tag(TAG).d("Remote config updated to version %d", reply.configVersion)
                    } else {
                        Timber.tag(TAG).d("Remote config forced refresh failed; will retry version %d on next heartbeat", reply.configVersion)
                    }
                }
            }

            // If signed in with Google, send the in-memory ID token to the link-google-account Edge Function
            // so the server cryptographically verifies it and writes google_user_id/name/email safely.
            // Guests leave pendingGoogleIdToken == null and send nothing new.
            val tokenToLink = pendingGoogleIdToken
            if (_privacyConsentAccepted.value && !tokenToLink.isNullOrBlank()) {
                val tokenDigest = sha256Hex(tokenToLink)
                if (tokenDigest != lastLinkedGoogleTokenHash) {
                    val linked = linkGoogleAccountWithEdgeFunction(userId = userId, idToken = tokenToLink)
                    if (linked) {
                        lastLinkedGoogleTokenHash = tokenDigest
                    }
                }
            }

            _heartbeatSucceededInSession.value = true
            _heartbeatSuccessCount.value = _heartbeatSuccessCount.value + 1

            retryPendingMessageAcks()
            true
        }
    }

    /**
     * Holds the current Google ID token in memory only (never stored on disk, never logged)
     * so it is verified and linked on the next heartbeat.
     */
    fun setPendingGoogleIdToken(idToken: String?, triggerHeartbeat: Boolean = true) {
        val clean = idToken?.trim()?.takeIf { it.isNotEmpty() }
        pendingGoogleIdToken = clean
        if (clean == null) {
            lastLinkedGoogleTokenHash = null
            return
        }
        if (triggerHeartbeat) {
            scope.launch(Dispatchers.IO) {
                sendHeartbeatNow()
            }
        }
    }

    /**
     * Sends a request to the `link-google-account` Edge Function to clear linked Google name
     * and email on the server for this device when the user signs out.
     */
    fun unlinkGoogleAccount(expectedGoogleUserId: String?, idToken: String?) {
        pendingGoogleIdToken = null
        lastLinkedGoogleTokenHash = null
        scope.launch(Dispatchers.IO) {
            if (!SupabaseConfig.isConfigured) return@launch
            val userId = ensureUserIdComputed()
            val body = buildJsonObject {
                put("user_id", JsonPrimitive(userId))
                put("action", JsonPrimitive("unlink"))
                if (!expectedGoogleUserId.isNullOrBlank()) {
                    put("expected_google_user_id", JsonPrimitive(expectedGoogleUserId))
                }
                if (!idToken.isNullOrBlank()) {
                    put("google_id_token", JsonPrimitive(idToken))
                }
            }.toString()
            val response = httpPostRpc(
                urlString = "${SupabaseConfig.SUPABASE_URL}/functions/v1/link-google-account",
                apiKey = SupabaseConfig.SUPABASE_PUBLISHABLE_KEY,
                jsonBody = body,
            )
            if (response == null || response.code !in 200..299) {
                Timber.tag(TAG).d("Unlink Google account request did not succeed (HTTP %d)", response?.code ?: -1)
            }
        }
    }

    private fun linkGoogleAccountWithEdgeFunction(userId: String, idToken: String): Boolean {
        val body = buildJsonObject {
            put("user_id", JsonPrimitive(userId))
            put("google_id_token", JsonPrimitive(idToken))
        }.toString()
        val response = httpPostRpc(
            urlString = "${SupabaseConfig.SUPABASE_URL}/functions/v1/link-google-account",
            apiKey = SupabaseConfig.SUPABASE_PUBLISHABLE_KEY,
            jsonBody = body,
        )
        if (response == null || response.code !in 200..299) {
            Timber.tag(TAG).d("Link Google account Edge Function HTTP %d", response?.code ?: -1)
            return false
        }
        return true
    }

    private fun parseHeartbeatReply(rawBody: String): HeartbeatReply? {
        val trimmed = rawBody.trim()
        if (trimmed.isEmpty() || trimmed == "null") return null
        return runCatching {
            val element = json.parseToJsonElement(trimmed)
            when (element) {
                is JsonObject -> json.decodeFromJsonElement<HeartbeatReply>(element)
                is JsonArray -> element.firstOrNull()?.let { json.decodeFromJsonElement<HeartbeatReply>(it) }
                else -> null
            }
        }.onFailure { err ->
            Timber.tag(TAG).d(err, "Could not parse heartbeat reply")
        }.getOrNull()
    }

    private suspend fun persistUserState(state: RemoteUserState) {
        writeFastUserState(context, state)
        runCatching {
            val encoded = json.encodeToString(state)
            context.dataStore.edit { prefs ->
                prefs[RemoteUserStateKey] = encoded
            }
        }
    }

    private suspend fun persistConfigVersion(version: Long) {
        lastSeenConfigVersion = version
        runCatching {
            context.dataStore.edit { prefs ->
                prefs[RemoteConfigVersionKey] = version
            }
        }.onFailure { err ->
            Timber.tag(TAG).d(err, "Failed to persist remote_config_version")
        }
    }

    private suspend fun persistPendingDirectMessagesLocked(messages: List<RemoteDirectMessage>) {
        runCatching {
            val encoded = json.encodeToString(messages)
            context.dataStore.edit { prefs ->
                prefs[PendingDirectMessagesKey] = encoded
            }
        }
    }

    private suspend fun mergeIncomingDirectMessages(incoming: List<RemoteDirectMessage>) {
        messageAckMutex.withLock {
            val existingIds = _pendingDirectMessages.value.map { it.id }.toSet()
            val unseen = incoming.filter { msg ->
                msg.id.isNotBlank() &&
                    msg.id !in dismissedDirectMessageIds &&
                    msg.id !in pendingAckMessageIds &&
                    msg.id !in existingIds &&
                    (msg.title.isNotBlank() || msg.body.isNotBlank())
            }
            if (unseen.isNotEmpty()) {
                val updated = _pendingDirectMessages.value + unseen
                _pendingDirectMessages.value = updated
                persistPendingDirectMessagesLocked(updated)
            }
        }
    }

    /**
     * Marks a direct message as read on OK: immediately hides it and remembers its ID so it is never
     * shown again even if the network call fails, then calls `mark_message_read` (retrying later on failure).
     */
    fun acknowledgeDirectMessage(messageId: String) {
        if (messageId.isBlank()) return
        scope.launch(Dispatchers.IO) {
            messageAckMutex.withLock {
                val updated = _pendingDirectMessages.value.filterNot { it.id == messageId }
                _pendingDirectMessages.value = updated
                dismissedDirectMessageIds = dismissedDirectMessageIds + messageId
                pendingAckMessageIds = pendingAckMessageIds + messageId
                runCatching {
                    val encodedPending = json.encodeToString(updated)
                    context.dataStore.edit { prefs ->
                        prefs[DismissedDirectMessageIdsKey] = dismissedDirectMessageIds
                        prefs[PendingAckDirectMessageIdsKey] = pendingAckMessageIds
                        prefs[PendingDirectMessagesKey] = encodedPending
                    }
                }
            }
            if (_privacyConsentAccepted.value) {
                tryAckSingleMessage(messageId)
            }
        }
    }

    private suspend fun retryPendingMessageAcks() {
        if (!_privacyConsentAccepted.value || !SupabaseConfig.isConfigured) return
        val idsToRetry = messageAckMutex.withLock { pendingAckMessageIds.toList() }
        for (id in idsToRetry) {
            tryAckSingleMessage(id)
        }
    }

    private suspend fun tryAckSingleMessage(messageId: String) {
        if (!_privacyConsentAccepted.value || !SupabaseConfig.isConfigured) return
        val userId = ensureUserIdComputed()
        val payloadObj = buildJsonObject {
            put("p_user_id", JsonPrimitive(userId))
            val numericId = messageId.toLongOrNull()
            if (numericId != null) {
                put("p_message_id", JsonPrimitive(numericId))
            } else {
                put("p_message_id", JsonPrimitive(messageId))
            }
        }
        val response = httpPostRpc(
            urlString = "${SupabaseConfig.SUPABASE_URL}/rest/v1/rpc/mark_message_read",
            apiKey = SupabaseConfig.SUPABASE_PUBLISHABLE_KEY,
            jsonBody = payloadObj.toString(),
        )
        if (response != null && response.code in 200..299) {
            messageAckMutex.withLock {
                pendingAckMessageIds = pendingAckMessageIds - messageId
                runCatching {
                    context.dataStore.edit { prefs ->
                        prefs[PendingAckDirectMessageIdsKey] = pendingAckMessageIds
                    }
                }
            }
        }
    }

    /**
     * Triggers a background fetch of app settings on app start / resume, throttled to at most once
     * every 15 minutes unless [force] is true (e.g., Retry button on Maintenance screen).
     */
    fun triggerRefresh(force: Boolean = false) {
        scope.launch(Dispatchers.IO) {
            refreshIfNeeded(force = force)
        }
    }

    suspend fun refreshIfNeeded(force: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        if (!SupabaseConfig.isConfigured) return@withContext false

        val now = System.currentTimeMillis()
        if (!force) {
            val prev = lastConfigAttemptMs.get()
            if (prev > 0L && (now - prev) < MIN_REFRESH_INTERVAL_MS) {
                return@withContext false
            }
        }

        fetchMutex.withLock {
            val lockedNow = System.currentTimeMillis()
            if (!force) {
                val prev = lastConfigAttemptMs.get()
                if (prev > 0L && (lockedNow - prev) < MIN_REFRESH_INTERVAL_MS) {
                    return@withLock false
                }
            }
            lastConfigAttemptMs.set(lockedNow)
            _isRefreshing.value = true
            try {
                val fetched = fetchAllTables() ?: return@withLock false
                _snapshot.value = fetched
                persistSnapshot(fetched)
                applyFeatureFlagSideEffects(fetched)
                true
            } catch (e: Exception) {
                Timber.tag(TAG).d(e, "Remote config fetch skipped; keeping cached/default state")
                false
            } finally {
                _isRefreshing.value = false
            }
        }
    }

    private suspend fun fetchAllTables(): RemoteConfigSnapshot? = supervisorScope {
        val baseUrl = SupabaseConfig.SUPABASE_URL
        val apiKey = SupabaseConfig.SUPABASE_PUBLISHABLE_KEY

        val appConfigDeferred = async(Dispatchers.IO) {
            httpGetJson("$baseUrl/rest/v1/app_config?id=eq.1", apiKey)?.let { body ->
                json.decodeFromString<List<RemoteAppConfig>>(body).firstOrNull() ?: RemoteAppConfig()
            }
        }
        val adConfigDeferred = async(Dispatchers.IO) {
            httpGetJson("$baseUrl/rest/v1/ad_config?id=eq.1", apiKey)?.let { body ->
                json.decodeFromString<List<RemoteAdConfig>>(body).firstOrNull() ?: RemoteAdConfig()
            }
        }
        val flagsDeferred = async(Dispatchers.IO) {
            httpGetJson("$baseUrl/rest/v1/feature_flags?select=key,enabled,message", apiKey)?.let { body ->
                json.decodeFromString<List<RemoteFeatureFlag>>(body)
            }
        }
        val homeItemsDeferred = async(Dispatchers.IO) {
            val body = httpGetJson("$baseUrl/rest/v1/home_items?select=*&order=sort_order.asc", apiKey)
                ?: httpGetJson("$baseUrl/rest/v1/home_items?select=*", apiKey)
            body?.let { decodeListLeniently<RemoteHomeItem>(it, "home_items") }
        }
        val announcementsDeferred = async(Dispatchers.IO) {
            httpGetJson("$baseUrl/rest/v1/announcements?select=*&order=created_at.desc", apiKey)?.let { body ->
                decodeListLeniently<RemoteAnnouncement>(body, "announcements")
            }
        }
        val customAdsDeferred = async(Dispatchers.IO) {
            httpGetJson("$baseUrl/rest/v1/custom_ads?select=*&order=created_at.desc", apiKey)?.let { body ->
                decodeListLeniently<RemoteCustomAd>(body, "custom_ads")
            }
        }

        val appConfig = runCatching { appConfigDeferred.await() }.getOrNull()
        val adConfig = runCatching { adConfigDeferred.await() }.getOrNull()
        val flags = runCatching { flagsDeferred.await() }.getOrNull()
        val homeItems = runCatching { homeItemsDeferred.await() }.getOrNull()
        val announcements = runCatching { announcementsDeferred.await() }.getOrNull()
        val customAds = runCatching { customAdsDeferred.await() }.getOrNull()

        if (appConfig == null && adConfig == null && flags == null && homeItems == null && announcements == null && customAds == null) {
            return@supervisorScope null
        }

        val previous = _snapshot.value
        val fetchedAt = if (appConfig != null) System.currentTimeMillis() else previous.fetchedAtEpochMs
        RemoteConfigSnapshot(
            appConfig = appConfig ?: previous.appConfig,
            adConfig = adConfig ?: previous.adConfig,
            featureFlags = flags ?: previous.featureFlags,
            homeItems = homeItems ?: previous.homeItems,
            announcements = announcements ?: previous.announcements,
            customAds = customAds ?: previous.customAds,
            fetchedAtEpochMs = fetchedAt,
        )
    }

    private suspend fun persistSnapshot(snapshot: RemoteConfigSnapshot) {
        runCatching {
            val encoded = json.encodeToString(snapshot)
            context.dataStore.edit { prefs ->
                prefs[RemoteConfigCacheKey] = encoded
            }
        }.onFailure { err ->
            Timber.tag(TAG).d(err, "Failed to persist remote config snapshot")
        }
    }

    /**
     * Safely disables crossfade when the remote `crossfade` feature flag is turned off,
     * without altering core playback behavior.
     */
    private suspend fun applyFeatureFlagSideEffects(snapshot: RemoteConfigSnapshot) {
        if (!snapshot.isFeatureEnabled(RemoteConfigSnapshot.FLAG_CROSSFADE)) {
            runCatching {
                context.dataStore.edit { prefs ->
                    prefs[CrossfadeEnabledKey] = false
                    prefs[CrossmixModeKey] = CrossmixMode.OFF.name
                }
            }.onFailure { err ->
                Timber.tag(TAG).d(err, "Failed to switch crossfade off from feature flag")
            }
        }
    }

    fun dismissOptionalUpdate(versionCode: Int) {
        if (versionCode <= 0) return
        _dismissedOptionalUpdateVersion.value = maxOf(_dismissedOptionalUpdateVersion.value, versionCode)
        scope.launch(Dispatchers.IO) {
            runCatching {
                context.dataStore.edit { prefs ->
                    prefs[DismissedOptionalUpdateVersionKey] = _dismissedOptionalUpdateVersion.value
                }
            }
        }
    }

    fun markAnnouncementSeen(id: String) {
        if (id.isBlank()) return
        val updated = _seenAnnouncementIds.value + id
        _seenAnnouncementIds.value = updated
        scope.launch(Dispatchers.IO) {
            runCatching {
                context.dataStore.edit { prefs ->
                    prefs[SeenAnnouncementIdsKey] = updated
                }
            }
        }
    }

    /**
     * Uploads any sanitized crash report saved on a previous crash (type = `crash`),
     * then deletes the file. Never runs before privacy notice consent.
     */
    private suspend fun uploadPendingCrashIfNeeded() {
        if (!_privacyConsentAccepted.value || !SupabaseConfig.isConfigured) return
        crashUploadMutex.withLock {
            val crashBody = SanitizedCrashReporter.readPendingCrash(context) ?: return@withLock
            val userId = ensureUserIdComputed()
            val phoneModel = Build.MODEL?.trim().orEmpty().ifBlank { "Android" }
            val payload = json.encodeToString(
                SendFeedbackRpcPayload(
                    userId = userId,
                    type = "crash",
                    message = crashBody.take(SanitizedCrashReporter.MAX_CRASH_LENGTH),
                    versionCode = BuildConfig.VERSION_CODE,
                    device = phoneModel,
                )
            )
            val response = httpPostRpc(
                urlString = "${SupabaseConfig.SUPABASE_URL}/rest/v1/rpc/send_feedback",
                apiKey = SupabaseConfig.SUPABASE_PUBLISHABLE_KEY,
                jsonBody = payload,
            )
            if (response != null && response.code in 200..299) {
                SanitizedCrashReporter.deletePendingCrash(context)
            }
        }
    }

    /**
     * Sends POST /rest/v1/rpc/send_feedback with `p_user_id`, `p_type`, `p_message`,
     * `p_version_code`, and `p_device`. Never sends before privacy notice consent.
     */
    suspend fun sendFeedback(type: FeedbackType, rawMessage: String): FeedbackResult =
        withContext(Dispatchers.IO) {
            if (!_privacyConsentAccepted.value) {
                return@withContext FeedbackResult.Error("Please accept the privacy notice before sending feedback.")
            }
            val trimmed = rawMessage.trim()
            if (trimmed.isEmpty()) {
                return@withContext FeedbackResult.Error("Please enter a message before sending.")
            }
            if (trimmed.length > MAX_FEEDBACK_LENGTH) {
                return@withContext FeedbackResult.Error("Message must be $MAX_FEEDBACK_LENGTH characters or fewer.")
            }
            if (!SupabaseConfig.isConfigured) {
                return@withContext FeedbackResult.Error("Feedback service is not configured yet.")
            }

            val userId = ensureUserIdComputed()
            val phoneModel = Build.MODEL?.trim().orEmpty().ifBlank { "Android" }
            val payload = json.encodeToString(
                SendFeedbackRpcPayload(
                    userId = userId,
                    type = type.rpcValue,
                    message = trimmed,
                    versionCode = BuildConfig.VERSION_CODE,
                    device = phoneModel,
                )
            )
            val response = httpPostRpc(
                urlString = "${SupabaseConfig.SUPABASE_URL}/rest/v1/rpc/send_feedback",
                apiKey = SupabaseConfig.SUPABASE_PUBLISHABLE_KEY,
                jsonBody = payload,
            ) ?: return@withContext FeedbackResult.Error("Could not reach server. Please check your connection and try again.")

            if (response.code !in 200..299) {
                return@withContext FeedbackResult.Error("Could not send feedback right now. Please try again later.")
            }

            val bodyTrimmed = response.body.trim()
            if (bodyTrimmed.equals("false", ignoreCase = true)) {
                FeedbackResult.DailyLimitReached
            } else {
                FeedbackResult.Sent
            }
        }

    fun currentDailyAdCounts(): Map<String, Int> {
        val today = LocalDate.now().toString()
        if (dailyAdCountsDate != today) {
            dailyAdCountsDate = today
            _dailyAdCounts.value = emptyMap()
            scope.launch(Dispatchers.IO) {
                adCapMutex.withLock {
                    runCatching {
                        context.dataStore.edit { prefs ->
                            prefs[CustomAdDailyDateKey] = today
                            prefs[CustomAdDailyCountsKey] = "{}"
                        }
                    }
                }
            }
        }
        return _dailyAdCounts.value
    }

    fun filterEligibleCustomAds(ads: List<RemoteCustomAd>): List<RemoteCustomAd> {
        if (ads.isEmpty()) return emptyList()
        val counts = currentDailyAdCounts()
        return ads.filter { ad ->
            ad.maxPerDay <= 0 || (counts[ad.id] ?: 0) < ad.maxPerDay
        }
    }

    fun canShowInterstitial(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (!_interstitialStateLoaded.value) return false
        if (_isPlaying.value) return false
        if (interstitialShownThisSession.get()) return false
        val liteMode = com.mochyy.mochymusic.core.device.LiteMode.isEnabled
        if (liteMode && com.mochyy.mochymusic.core.device.LiteMode.isUnderMemoryPressure(context)) {
            return false
        }
        val baseGapMinutes = maxOf(
            DEFAULT_INTERSTITIAL_GAP_MINUTES,
            RemoteAdPolicy.effectiveAppOpenGapMinutes(
                _snapshot.value.adConfig,
                DEFAULT_INTERSTITIAL_GAP_MINUTES,
            ),
        )
        val gapMinutes = if (liteMode) maxOf(baseGapMinutes * 2, 60) else baseGapMinutes
        val lastShown = _lastInterstitialShownMs.value
        if (lastShown > 0L && (nowMs - lastShown) < gapMinutes * 60_000L) {
            return false
        }
        return true
    }

    fun markInterstitialShown(nowMs: Long = System.currentTimeMillis()) {
        interstitialShownThisSession.set(true)
        _lastInterstitialShownMs.value = nowMs
        scope.launch(Dispatchers.IO) {
            runCatching {
                context.dataStore.edit { prefs ->
                    prefs[CustomAdLastInterstitialMsKey] = nowMs
                }
            }
        }
    }

    private fun incrementDailyAdCount(adId: String) {
        val today = LocalDate.now().toString()
        scope.launch(Dispatchers.IO) {
            adCapMutex.withLock {
                val base = if (dailyAdCountsDate == today) {
                    _dailyAdCounts.value.toMutableMap()
                } else {
                    dailyAdCountsDate = today
                    mutableMapOf()
                }
                base[adId] = (base[adId] ?: 0) + 1
                val updated = base.toMap()
                _dailyAdCounts.value = updated
                runCatching {
                    val encoded = json.encodeToString(updated)
                    context.dataStore.edit { prefs ->
                        prefs[CustomAdDailyDateKey] = today
                        prefs[CustomAdDailyCountsKey] = encoded
                    }
                }
            }
        }
    }

    fun recordCustomAdImpression(id: String) {
        val trimmedId = id.trim()
        if (trimmedId.isEmpty()) return
        if (!recordedAdImpressionIds.add(trimmedId)) return
        incrementDailyAdCount(trimmedId)
        trackCustomAdEvent(adId = trimmedId, event = "impression")
    }

    fun recordCustomAdClick(id: String) {
        val trimmedId = id.trim()
        if (trimmedId.isEmpty()) return
        trackCustomAdEvent(adId = trimmedId, event = "click")
    }

    private fun trackCustomAdEvent(adId: String, event: String) {
        scope.launch(Dispatchers.IO) {
            if (!_privacyConsentAccepted.value || !SupabaseConfig.isConfigured) return@launch
            runCatching {
                val payload = json.encodeToString(TrackAdRpcPayload(adId = adId, event = event))
                httpPostRpc(
                    urlString = "${SupabaseConfig.SUPABASE_URL}/rest/v1/rpc/track_ad",
                    apiKey = SupabaseConfig.SUPABASE_PUBLISHABLE_KEY,
                    jsonBody = payload,
                )
            }
        }
    }

    private inline fun <reified T> decodeListLeniently(rawBody: String, tableName: String): List<T> {
        val element = runCatching { json.parseToJsonElement(rawBody) }.onFailure { err ->
            Timber.tag(TAG).w(err, "Failed to parse JSON array for %s", tableName)
        }.getOrNull() ?: return emptyList()
        val array = element as? JsonArray ?: return emptyList()
        return array.mapNotNull { item ->
            runCatching { json.decodeFromJsonElement<T>(item) }.onFailure { err ->
                Timber.tag(TAG).w(err, "Skipping malformed row in %s", tableName)
            }.getOrNull()
        }
    }

    /**
     * Sends `apikey` header with a 10-second timeout.
     * Omits `Authorization: Bearer` for Supabase `sb_publishable_*` keys (which are not JWTs),
     * while preserving `Authorization: Bearer` for legacy JWT `anon` keys.
     */
    private fun httpGetJson(urlString: String, apiKey: String): String? {
        return runCatching {
            val connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                useCaches = false
                setRequestProperty("apikey", apiKey)
                if (!apiKey.startsWith("sb_publishable_", ignoreCase = true)) {
                    setRequestProperty("Authorization", "Bearer $apiKey")
                }
            }
            try {
                if (connection.responseCode !in 200..299) {
                    Timber.tag(TAG).w("Remote GET HTTP %d for %s", connection.responseCode, URL(urlString).path)
                    return@runCatching null
                }
                connection.inputStream.bufferedReader().use { it.readText() }
            } finally {
                connection.disconnect()
            }
        }.onFailure { err ->
            Timber.tag(TAG).d(err, "Remote GET failed")
        }.getOrNull()
    }

    private data class HttpResponse(val code: Int, val body: String)

    /**
     * Sends `apikey` + `Content-Type: application/json` headers with a 10-second timeout.
     * Omits `Authorization: Bearer` for Supabase `sb_publishable_*` keys (not JWTs).
     */
    private fun httpPostRpc(urlString: String, apiKey: String, jsonBody: String): HttpResponse? {
        return runCatching {
            val connection = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                useCaches = false
                setRequestProperty("apikey", apiKey)
                if (!apiKey.startsWith("sb_publishable_", ignoreCase = true)) {
                    setRequestProperty("Authorization", "Bearer $apiKey")
                }
                setRequestProperty("Content-Type", "application/json")
            }
            try {
                connection.outputStream.use { out ->
                    out.write(jsonBody.toByteArray(Charsets.UTF_8))
                }
                val code = connection.responseCode
                val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                HttpResponse(code = code, body = body)
            } finally {
                connection.disconnect()
            }
        }.onFailure { err ->
            Timber.tag(TAG).d(err, "Remote POST RPC failed")
        }.getOrNull()
    }

    companion object {
        private const val TAG = "RemoteConfigRepo"
        private const val TIMEOUT_MS = 10_000
        private const val MIN_REFRESH_INTERVAL_MS = 60L * 1000L
        private const val FOREGROUND_REFRESH_DEBOUNCE_MS = 10L * 1000L
        private const val HEARTBEAT_INTERVAL_MS = 60L * 1000L
        private const val PLAY_PAUSE_MIN_INTERVAL_MS = 30L * 1000L
        private const val VISIBILITY_HEARTBEAT_DEBOUNCE_MS = 2_000L
        private const val DEFAULT_INTERSTITIAL_GAP_MINUTES = 20
        const val MAX_FEEDBACK_LENGTH = 1000

        private const val FAST_PREFS_NAME = "remote_user_state_fast"
        private const val FAST_KEY_BANNED = "banned"
        private const val FAST_KEY_BAN_REASON = "ban_reason"
        private const val FAST_KEY_BANNED_UNTIL = "banned_until"
        private const val FAST_KEY_VIP = "vip"

        fun readFastUserState(context: Context): RemoteUserState {
            return runCatching {
                val sp = context.applicationContext.getSharedPreferences(FAST_PREFS_NAME, Context.MODE_PRIVATE)
                RemoteUserState(
                    banned = sp.getBoolean(FAST_KEY_BANNED, false),
                    banReason = sp.getString(FAST_KEY_BAN_REASON, null)?.takeIf { it.isNotBlank() },
                    bannedUntil = sp.getString(FAST_KEY_BANNED_UNTIL, null)?.takeIf { it.isNotBlank() },
                    vip = sp.getBoolean(FAST_KEY_VIP, false),
                )
            }.getOrDefault(RemoteUserState())
        }

        fun writeFastUserState(context: Context, state: RemoteUserState) {
            runCatching {
                val sp = context.applicationContext.getSharedPreferences(FAST_PREFS_NAME, Context.MODE_PRIVATE)
                sp.edit()
                    .putBoolean(FAST_KEY_BANNED, state.banned)
                    .putString(FAST_KEY_BAN_REASON, state.banReason)
                    .putString(FAST_KEY_BANNED_UNTIL, state.bannedUntil)
                    .putBoolean(FAST_KEY_VIP, state.vip)
                    .apply()
            }
        }

        fun isBannedFast(context: Context, now: Instant = Instant.now()): Boolean =
            readFastUserState(context).isCurrentlyBanned(now)

        private val RemoteConfigCacheKey = stringPreferencesKey("remote_config_snapshot_json")
        private val RemoteUserStateKey = stringPreferencesKey("remote_user_state_json")
        private val RemoteConfigVersionKey = longPreferencesKey("remote_config_version")
        private val FallbackUserUuidKey = stringPreferencesKey("remote_fallback_user_uuid")
        private val RemotePrivacyAcceptedKey = booleanPreferencesKey("remote_privacy_notice_accepted")
        private val DismissedOptionalUpdateVersionKey = intPreferencesKey("remote_dismissed_optional_update_version")
        private val SeenAnnouncementIdsKey = stringSetPreferencesKey("remote_seen_announcement_ids")
        private val DismissedDirectMessageIdsKey = stringSetPreferencesKey("remote_dismissed_direct_message_ids")
        private val PendingAckDirectMessageIdsKey = stringSetPreferencesKey("remote_pending_ack_direct_message_ids")
        private val PendingDirectMessagesKey = stringPreferencesKey("remote_pending_direct_messages_json")
        private val CustomAdDailyDateKey = stringPreferencesKey("remote_custom_ad_daily_date")
        private val CustomAdDailyCountsKey = stringPreferencesKey("remote_custom_ad_daily_counts_json")
        private val CustomAdLastInterstitialMsKey = longPreferencesKey("remote_custom_ad_last_interstitial_ms")

        private val CounterPlaysKey = intPreferencesKey("remote_counter_plays")
        private val CounterDownloadsKey = intPreferencesKey("remote_counter_downloads")
        private val CounterAiDjKey = intPreferencesKey("remote_counter_ai_dj")
        private val CounterHumSearchKey = intPreferencesKey("remote_counter_hum_search")
        private val CounterRewardedAdsKey = intPreferencesKey("remote_counter_rewarded_ads")
    }
}
