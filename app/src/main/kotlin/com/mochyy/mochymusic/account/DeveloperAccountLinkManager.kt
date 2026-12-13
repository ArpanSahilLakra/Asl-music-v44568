package com.mochyy.mochymusic.account

import android.content.Context
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.google.firebase.auth.FirebaseAuth
import com.mochyy.mochymusic.di.ApplicationScope
import com.mochyy.mochymusic.remote.RemoteConfigRepository
import com.mochyy.mochymusic.remote.SupabaseConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import timber.log.Timber
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Dedicated DataStore exclusively for developer name/email sharing preferences.
 * Stored in `files/datastore/developer_account_link.preferences_pb` — completely separate from
 * `settings.preferences_pb` so these keys are NEVER included in local backups, Google Drive
 * backups, transfer archives, or Firestore cloud sync.
 */
private val Context.developerAccountLinkDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "developer_account_link",
)

val LocalDeveloperAccountLinkManager = staticCompositionLocalOf<DeveloperAccountLinkManager?> { null }

@Serializable
private data class LinkAccountRpcPayload(
    @SerialName("p_user_id") val userId: String,
    @SerialName("p_email") val email: String,
    @SerialName("p_name") val name: String,
)

@Serializable
private data class UnlinkAccountRpcPayload(
    @SerialName("p_user_id") val userId: String,
)

/**
 * Manages optional sharing of the signed-in Google user's display name and email with the
 * developer via Supabase RPCs (`link_account` / `unlink_account`).
 *
 * Security & privacy guarantees:
 * - Never sends Firebase ID tokens, Google/Firebase user IDs, photo URLs, or other account data.
 * - Uses `SupabaseConfig` with ONLY the `apikey` header (no `Authorization` header) and a 10s timeout.
 * - Never logs or writes email addresses or display names to logs or crash reports.
 * - Never blocks UI or playback.
 */
@Singleton
class DeveloperAccountLinkManager @Inject constructor(
    @ApplicationContext private val context: Context,
    @ApplicationScope private val scope: CoroutineScope,
    private val remoteConfigRepository: RemoteConfigRepository,
    private val firebaseAuth: FirebaseAuth,
) {
    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    private val _shareWithDeveloper = MutableStateFlow(true)
    val shareWithDeveloper: StateFlow<Boolean> = _shareWithDeveloper.asStateFlow()

    private val _pendingUnlink = MutableStateFlow(false)
    val pendingUnlink: StateFlow<Boolean> = _pendingUnlink.asStateFlow()

    private val stateMutex = Mutex()
    private val jobLock = Any()

    @Volatile
    private var lastSentHash: String = ""

    @Volatile
    private var isInitialized = false

    private var linkJob: Job? = null
    private var unlinkJob: Job? = null

    init {
        scope.launch(Dispatchers.IO) {
            loadPersistedState()

            // At app start: retry any pending unlink first; otherwise link signed-in accounts if sharing is enabled.
            if (_pendingUnlink.value) {
                launchUnlinkAttempt()
            } else if (_shareWithDeveloper.value && firebaseAuth.currentUser != null) {
                scheduleLinkIfNeeded(forceSend = false)
            }

            // On every successful heartbeat in this session, retry any pending unlink or link until synced.
            remoteConfigRepository.heartbeatSuccessCount
                .drop(1)
                .collect {
                    if (_pendingUnlink.value) {
                        launchUnlinkAttempt()
                    } else if (_shareWithDeveloper.value && firebaseAuth.currentUser != null) {
                        scheduleLinkIfNeeded(forceSend = false)
                    }
                }
        }
    }

    private suspend fun loadPersistedState() {
        val prefs = runCatching { context.developerAccountLinkDataStore.data.first() }.getOrNull()
        stateMutex.withLock {
            if (prefs != null) {
                _shareWithDeveloper.value = prefs[ShareWithDeveloperKey] ?: true
                lastSentHash = prefs[LastSentHashKey].orEmpty()
                _pendingUnlink.value = prefs[PendingUnlinkKey] ?: false
            }
            isInitialized = true
        }
    }

    /**
     * Called immediately after a user signs in with Google.
     * Enables sharing by default and triggers `link_account` once a heartbeat succeeds in this session.
     */
    fun onSignedInWithConsent() {
        scope.launch(Dispatchers.IO) {
            if (!isInitialized) loadPersistedState()
            cancelUnlinkJob()
            stateMutex.withLock {
                _shareWithDeveloper.value = true
                _pendingUnlink.value = false
                lastSentHash = ""
                runCatching {
                    context.developerAccountLinkDataStore.edit { prefs ->
                        prefs[ShareWithDeveloperKey] = true
                        prefs[PendingUnlinkKey] = false
                        prefs.remove(LastSentHashKey)
                    }
                }
            }
            scheduleLinkIfNeeded(forceSend = true)
        }
    }

    /**
     * Called after silent auto-sign-in on app startup; respects the user's persisted toggle state.
     */
    fun onSilentSignIn() {
        scope.launch(Dispatchers.IO) {
            if (!isInitialized) loadPersistedState()
            if (_shareWithDeveloper.value && !_pendingUnlink.value) {
                scheduleLinkIfNeeded(forceSend = false)
            }
        }
    }

    /**
     * Called from Settings > Account & Cloud Sync when the user toggles
     * "Share my name and email with the developer".
     */
    fun setShareWithDeveloper(enabled: Boolean) {
        scope.launch(Dispatchers.IO) {
            if (!isInitialized) loadPersistedState()
            if (enabled) {
                cancelUnlinkJob()
                stateMutex.withLock {
                    _shareWithDeveloper.value = true
                    _pendingUnlink.value = false
                    lastSentHash = ""
                    runCatching {
                        context.developerAccountLinkDataStore.edit { prefs ->
                            prefs[ShareWithDeveloperKey] = true
                            prefs[PendingUnlinkKey] = false
                            prefs.remove(LastSentHashKey)
                        }
                    }
                }
                if (firebaseAuth.currentUser != null) {
                    scheduleLinkIfNeeded(forceSend = true)
                }
            } else {
                cancelLinkJob()
                stateMutex.withLock {
                    _shareWithDeveloper.value = false
                    _pendingUnlink.value = true
                    lastSentHash = ""
                    runCatching {
                        context.developerAccountLinkDataStore.edit { prefs ->
                            prefs[ShareWithDeveloperKey] = false
                            prefs[PendingUnlinkKey] = true
                            prefs.remove(LastSentHashKey)
                        }
                    }
                }
                launchUnlinkAttempt()
            }
        }
    }

    /**
     * Called when the user signs out or deletes their account.
     * Cancels any in-flight `link_account` retries, marks pending unlink until the RPC succeeds,
     * and calls `unlink_account`.
     */
    suspend fun onSignedOutOrAccountDeleted() = withContext(NonCancellable + Dispatchers.IO) {
        if (!isInitialized) loadPersistedState()
        cancelLinkJob()
        stateMutex.withLock {
            _pendingUnlink.value = true
            lastSentHash = ""
            runCatching {
                context.developerAccountLinkDataStore.edit { prefs ->
                    prefs[PendingUnlinkKey] = true
                    prefs.remove(LastSentHashKey)
                }
            }
        }
        attemptUnlinkOnce()
    }

    private fun cancelLinkJob() {
        synchronized(jobLock) {
            linkJob?.cancel()
            linkJob = null
        }
    }

    private fun cancelUnlinkJob() {
        synchronized(jobLock) {
            unlinkJob?.cancel()
            unlinkJob = null
        }
    }

    private fun scheduleLinkIfNeeded(forceSend: Boolean) {
        // While pending-unlink is set, NEVER call link_account.
        if (_pendingUnlink.value || !_shareWithDeveloper.value) return
        val user = firebaseAuth.currentUser ?: return
        val email = user.email?.trim().orEmpty()
        if (email.isEmpty()) return
        val name = user.displayName?.trim().orEmpty()
        val currentHash = computeAccountHash(email = email, name = name)
        if (!forceSend && currentHash == lastSentHash) return

        synchronized(jobLock) {
            if (!forceSend && linkJob?.isActive == true) return
            linkJob?.cancel()
            linkJob = scope.launch(Dispatchers.IO) {
                runLinkWithRetries()
            }
        }
    }

    private suspend fun runLinkWithRetries() {
        try {
            // Wait until at least one heartbeat has succeeded in this app session so the user row exists.
            if (!remoteConfigRepository.heartbeatSucceededInSession.value) {
                remoteConfigRepository.heartbeatSucceededInSession.first { it }
            }

            for (attempt in 0..MAX_LINK_RETRIES) {
                if (_pendingUnlink.value || !_shareWithDeveloper.value) return
                val user = firebaseAuth.currentUser ?: return
                val email = user.email?.trim().orEmpty()
                if (email.isEmpty()) return
                val name = user.displayName?.trim().orEmpty()
                val hash = computeAccountHash(email = email, name = name)

                val succeeded = postLinkAccountRpc(email = email, name = name)
                if (succeeded) {
                    stateMutex.withLock {
                        // Re-check before saving in case user toggled off while request was in flight.
                        if (!_pendingUnlink.value && _shareWithDeveloper.value) {
                            lastSentHash = hash
                            runCatching {
                                context.developerAccountLinkDataStore.edit { prefs ->
                                    prefs[LastSentHashKey] = hash
                                }
                            }
                        }
                    }
                    return
                }

                if (attempt < MAX_LINK_RETRIES) {
                    delay(LINK_RETRY_DELAY_MS)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Never log email/name or crash on background link failure; next app start will retry.
            Timber.tag(TAG).d("Background account link did not complete")
        }
    }

    private fun launchUnlinkAttempt() {
        synchronized(jobLock) {
            if (unlinkJob?.isActive == true) return
            unlinkJob = scope.launch(Dispatchers.IO) {
                attemptUnlinkOnce()
            }
        }
    }

    private suspend fun attemptUnlinkOnce(): Boolean {
        if (!SupabaseConfig.isConfigured) return false
        val userId = runCatching { remoteConfigRepository.getHeartbeatUserId() }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: return false

        val payload = json.encodeToString(UnlinkAccountRpcPayload(userId = userId))
        val response = postSupabaseRpcApikeyOnly(
            rpcName = RPC_UNLINK_ACCOUNT,
            jsonBody = payload,
        )
        val ok = response != null &&
            response.code in 200..299 &&
            !response.body.trim().equals("false", ignoreCase = true)

        if (ok) {
            stateMutex.withLock {
                _pendingUnlink.value = false
                lastSentHash = ""
                runCatching {
                    context.developerAccountLinkDataStore.edit { prefs ->
                        prefs[PendingUnlinkKey] = false
                        prefs.remove(LastSentHashKey)
                    }
                }
            }
        }
        return ok
    }

    private suspend fun postLinkAccountRpc(email: String, name: String): Boolean {
        if (!SupabaseConfig.isConfigured) return false
        val userId = runCatching { remoteConfigRepository.getHeartbeatUserId() }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: return false

        val payload = json.encodeToString(
            LinkAccountRpcPayload(
                userId = userId,
                email = email,
                name = name,
            ),
        )
        val response = postSupabaseRpcApikeyOnly(
            rpcName = RPC_LINK_ACCOUNT,
            jsonBody = payload,
        ) ?: return false

        if (response.code !in 200..299) {
            Timber.tag(TAG).d("link_account RPC HTTP %d", response.code)
            return false
        }
        return response.body.trim().equals("true", ignoreCase = true)
    }

    private data class RpcResponse(val code: Int, val body: String)

    /**
     * Calls `POST {SUPABASE_URL}/rest/v1/rpc/{rpcName}` with ONLY the `apikey` header
     * (no `Authorization` header) and a 10-second timeout.
     */
    private fun postSupabaseRpcApikeyOnly(rpcName: String, jsonBody: String): RpcResponse? {
        return runCatching {
            val url = URL("${SupabaseConfig.SUPABASE_URL}/rest/v1/rpc/$rpcName")
            val connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                useCaches = false
                setRequestProperty("apikey", SupabaseConfig.SUPABASE_PUBLISHABLE_KEY)
                setRequestProperty("Content-Type", "application/json")
            }
            try {
                connection.outputStream.use { out ->
                    out.write(jsonBody.toByteArray(Charsets.UTF_8))
                }
                val code = connection.responseCode
                val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                RpcResponse(code = code, body = body)
            } finally {
                connection.disconnect()
            }
        }.onFailure {
            // Do not log exception message/payload to guarantee email/name never reach logs.
            Timber.tag(TAG).d("Supabase RPC %s failed due to network error", rpcName)
        }.getOrNull()
    }

    private fun computeAccountHash(email: String, name: String): String {
        val raw = "$email\u0000$name"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        val chars = CharArray(digest.size * 2)
        val hex = "0123456789abcdef"
        for (i in digest.indices) {
            val v = digest[i].toInt() and 0xFF
            chars[i * 2] = hex[v ushr 4]
            chars[i * 2 + 1] = hex[v and 0x0F]
        }
        return String(chars)
    }

    companion object {
        private const val TAG = "DevAccountLink"
        private const val RPC_LINK_ACCOUNT = "link_account"
        private const val RPC_UNLINK_ACCOUNT = "unlink_account"
        private const val TIMEOUT_MS = 10_000
        private const val MAX_LINK_RETRIES = 3
        private const val LINK_RETRY_DELAY_MS = 70_000L

        private val ShareWithDeveloperKey = booleanPreferencesKey("share_name_email_with_developer")
        private val LastSentHashKey = stringPreferencesKey("last_sent_account_hash")
        private val PendingUnlinkKey = booleanPreferencesKey("pending_unlink_account")
    }
}
