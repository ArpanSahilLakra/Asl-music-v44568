package com.mochyy.mochymusic.backup

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.datastore.preferences.core.edit
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.account.AccountManager
import com.mochyy.mochymusic.account.AccountState
import com.mochyy.mochymusic.constants.DriveBackupEnabledKey
import com.mochyy.mochymusic.constants.DriveBackupLastErrorKey
import com.mochyy.mochymusic.constants.DriveBackupLastSuccessKey
import com.mochyy.mochymusic.constants.DriveRestorePromptDismissedKey
import com.mochyy.mochymusic.db.MusicDatabase
import com.mochyy.mochymusic.di.ApplicationScope
import com.mochyy.mochymusic.utils.dataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

val LocalDriveBackupManager = staticCompositionLocalOf<DriveBackupManager?> { null }

data class DriveBackupFile(
    val id: String,
    val name: String,
    val sizeBytes: Long,
    val parsedTimestampMillis: Long,
)

sealed interface DriveAuthResult {
    data class Authorized(val accessToken: String) : DriveAuthResult
    data class NeedsConsent(val pendingIntent: PendingIntent) : DriveAuthResult
    data class Failed(val message: String) : DriveAuthResult
}

sealed interface DriveBackupOpResult {
    data object Success : DriveBackupOpResult
    data class NeedsConsent(val pendingIntent: PendingIntent) : DriveBackupOpResult
    data class Error(val message: String) : DriveBackupOpResult
}

sealed interface DriveListResult {
    data class Success(val files: List<DriveBackupFile>) : DriveListResult
    data class NeedsConsent(val pendingIntent: PendingIntent) : DriveListResult
    data class Error(val message: String) : DriveListResult
}

/**
 * Manages backups inside the user's private Google Drive `appDataFolder` using plain HTTPS
 * calls to the Drive v3 REST API and [BackupManager] for ZIP creation/restoration.
 *
 * Security & privacy invariants:
 * - Requests ONLY `https://www.googleapis.com/auth/drive.appdata`.
 * - Never persists access tokens to disk.
 * - Never logs tokens, email addresses, backup contents, or file paths.
 */
@Singleton
class DriveBackupManager @Inject constructor(
    @ApplicationContext private val context: Context,
    @ApplicationScope private val scope: CoroutineScope,
    private val accountManager: AccountManager,
    private val backupManager: BackupManager,
    private val database: MusicDatabase,
) {
    private val operationMutex = Mutex()

    private val _isBusy = MutableStateFlow(false)
    val isBusy: StateFlow<Boolean> = _isBusy.asStateFlow()

    private val _freshInstallBackupOffer = MutableStateFlow<DriveBackupFile?>(null)
    val freshInstallBackupOffer: StateFlow<DriveBackupFile?> = _freshInstallBackupOffer.asStateFlow()

    /**
     * Requests `drive.appdata` authorization via Google Identity [AuthorizationClient].
     * Access tokens are returned directly in memory and never stored on disk.
     */
    suspend fun authorizeDriveScope(callerContext: Context = context): DriveAuthResult = withContext(Dispatchers.IO) {
        if (accountManager.accountState.value !is AccountState.SignedIn) {
            return@withContext DriveAuthResult.Failed(context.getString(R.string.drive_backup_guest_hint))
        }
        val request = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(DRIVE_APPDATA_SCOPE)))
            .build()

        runCatching {
            val result = Identity.getAuthorizationClient(callerContext).authorize(request).awaitResult()
            extractAuthResult(result)
        }.getOrElse { err ->
            Timber.tag(TAG).d("Drive scope authorization failed: %s", err.javaClass.simpleName)
            DriveAuthResult.Failed(context.getString(R.string.drive_backup_please_sign_in_again))
        }
    }

    /** Extracts an access token from an interactive consent IntentSender result. */
    fun extractTokenFromConsentResult(callerContext: Context, data: Intent?): String? {
        if (data == null) return null
        return runCatching {
            Identity.getAuthorizationClient(callerContext)
                .getAuthorizationResultFromIntent(data)
                .accessToken
                ?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    private fun extractAuthResult(result: AuthorizationResult): DriveAuthResult {
        if (result.hasResolution()) {
            val pendingIntent = result.pendingIntent
            return if (pendingIntent != null) {
                DriveAuthResult.NeedsConsent(pendingIntent)
            } else {
                DriveAuthResult.Failed(context.getString(R.string.drive_backup_please_sign_in_again))
            }
        }
        val token = result.accessToken?.trim().orEmpty()
        return if (token.isNotEmpty()) {
            DriveAuthResult.Authorized(token)
        } else {
            DriveAuthResult.Failed(context.getString(R.string.drive_backup_please_sign_in_again))
        }
    }

    /**
     * Enables or disables automatic Google Drive backups, managing the unique periodic worker
     * and triggering an immediate one-time backup when switched on.
     */
    suspend fun setDriveBackupEnabled(enabled: Boolean) {
        withContext(Dispatchers.IO) {
            context.dataStore.edit { prefs ->
                prefs[DriveBackupEnabledKey] = enabled
                if (!enabled) {
                    prefs.remove(DriveBackupLastErrorKey)
                }
            }
        }
        if (enabled) {
            schedulePeriodicBackup()
            enqueueImmediateBackup()
        } else {
            cancelAllWork()
        }
    }

    fun schedulePeriodicBackup() {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .setRequiresBatteryNotLow(true)
            .build()
        val request = PeriodicWorkRequestBuilder<DriveBackupWorker>(24L, TimeUnit.HOURS)
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            AccountManager.DRIVE_PERIODIC_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }

    fun enqueueImmediateBackup() {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = OneTimeWorkRequestBuilder<DriveBackupWorker>()
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            AccountManager.DRIVE_IMMEDIATE_WORK_NAME,
            ExistingWorkPolicy.KEEP,
            request,
        )
    }

    /**
     * Called when the app moves to the background. If Drive backup is enabled, the user is signed
     * in, and the last successful Drive backup is older than 12 hours, enqueues one unique one-time
     * backup job.
     */
    fun enqueueBackgroundBackupIfDue() {
        scope.launch(Dispatchers.IO) {
            if (accountManager.accountState.value !is AccountState.SignedIn) return@launch
            val prefs = runCatching { context.dataStore.data.first() }.getOrNull() ?: return@launch
            val enabled = prefs[DriveBackupEnabledKey] ?: false
            if (!enabled) return@launch
            val lastSuccess = prefs[DriveBackupLastSuccessKey] ?: 0L
            val elapsedMs = System.currentTimeMillis() - lastSuccess
            if (lastSuccess == 0L || elapsedMs >= BACKGROUND_BACKUP_THRESHOLD_MS) {
                enqueueImmediateBackup()
            }
        }
    }

    fun cancelAllWork() {
        runCatching {
            val wm = WorkManager.getInstance(context)
            wm.cancelUniqueWork(AccountManager.DRIVE_PERIODIC_WORK_NAME)
            wm.cancelUniqueWork(AccountManager.DRIVE_IMMEDIATE_WORK_NAME)
        }
    }

    /**
     * Background entry point called by [DriveBackupWorker]. Never prompts interactively, never
     * retries in a loop, and never posts notifications.
     */
    suspend fun runScheduledBackup() {
        val prefs = runCatching { context.dataStore.data.first() }.getOrNull() ?: return
        val enabled = prefs[DriveBackupEnabledKey] ?: false
        if (!enabled) return
        if (accountManager.accountState.value !is AccountState.SignedIn) return

        when (val auth = authorizeDriveScope(context)) {
            is DriveAuthResult.Authorized -> {
                uploadBackupWithToken(auth.accessToken)
            }
            is DriveAuthResult.NeedsConsent -> {
                // Token expired or access revoked in background: record message and stop cleanly.
                setLastError(context.getString(R.string.drive_backup_please_sign_in_again))
            }
            is DriveAuthResult.Failed -> {
                setLastError(auth.message)
            }
        }
    }

    /**
     * Interactive "Back up to Drive now" entry point. If consent is needed, returns [DriveBackupOpResult.NeedsConsent]
     * so the screen can launch the system consent dialog once.
     */
    suspend fun backupNowInteractive(
        callerContext: Context,
        explicitAccessToken: String? = null,
    ): DriveBackupOpResult {
        if (accountManager.accountState.value !is AccountState.SignedIn) {
            return DriveBackupOpResult.Error(context.getString(R.string.drive_backup_guest_hint))
        }
        val token = explicitAccessToken?.takeIf { it.isNotBlank() } ?: when (val auth = authorizeDriveScope(callerContext)) {
            is DriveAuthResult.Authorized -> auth.accessToken
            is DriveAuthResult.NeedsConsent -> return DriveBackupOpResult.NeedsConsent(auth.pendingIntent)
            is DriveAuthResult.Failed -> {
                setLastError(auth.message)
                return DriveBackupOpResult.Error(auth.message)
            }
        }
        return uploadBackupWithToken(token)
    }

    private suspend fun uploadBackupWithToken(accessToken: String): DriveBackupOpResult = withContext(Dispatchers.IO) {
        if (!operationMutex.tryLock()) {
            return@withContext DriveBackupOpResult.Error("Backup is already running")
        }
        _isBusy.value = true
        val tempFile = File(context.cacheDir, "drive_upload_${UUID.randomUUID()}.zip")
        val fileName = formatBackupFileName(LocalDateTime.now())
        var createdFileId: String? = null

        try {
            // 1. Write backup to a temporary file in cacheDir first
            FileOutputStream(tempFile).use { out ->
                backupManager.writeBackup(out)
            }
            if (!tempFile.isFile || tempFile.length() <= 0L) {
                throw IllegalStateException("Could not create backup archive")
            }

            // 2. Stream multipart upload to Drive appDataFolder
            val uploadOutcome = multipartUploadToAppData(
                accessToken = accessToken,
                fileName = fileName,
                zipFile = tempFile,
            )
            when (uploadOutcome) {
                is UploadOutcome.AuthExpired -> {
                    val msg = context.getString(R.string.drive_backup_please_sign_in_again)
                    setLastError(msg)
                    return@withContext DriveBackupOpResult.Error(msg)
                }
                is UploadOutcome.Failed -> {
                    createdFileId = uploadOutcome.partialFileId
                    deletePartialFileSafely(accessToken, createdFileId, fileName)
                    setLastError(uploadOutcome.message)
                    return@withContext DriveBackupOpResult.Error(uploadOutcome.message)
                }
                is UploadOutcome.Succeeded -> {
                    createdFileId = uploadOutcome.fileId
                }
            }

            // 3. Record success and prune old backups beyond the newest 5
            context.dataStore.edit { prefs ->
                prefs[DriveBackupLastSuccessKey] = System.currentTimeMillis()
                prefs.remove(DriveBackupLastErrorKey)
            }
            pruneOldBackups(accessToken)
            DriveBackupOpResult.Success
        } catch (e: Exception) {
            Timber.tag(TAG).d("Drive backup failed: %s", e.javaClass.simpleName)
            deletePartialFileSafely(accessToken, createdFileId, fileName)
            val shortError = "Drive backup failed. Please try again later."
            setLastError(shortError)
            DriveBackupOpResult.Error(shortError)
        } finally {
            runCatching { tempFile.delete() }
            _isBusy.value = false
            operationMutex.unlock()
        }
    }

    suspend fun listBackupsInteractive(
        callerContext: Context,
        explicitAccessToken: String? = null,
    ): DriveListResult = withContext(Dispatchers.IO) {
        if (accountManager.accountState.value !is AccountState.SignedIn) {
            return@withContext DriveListResult.Error(context.getString(R.string.drive_backup_guest_hint))
        }
        val token = explicitAccessToken?.takeIf { it.isNotBlank() } ?: when (val auth = authorizeDriveScope(callerContext)) {
            is DriveAuthResult.Authorized -> auth.accessToken
            is DriveAuthResult.NeedsConsent -> return@withContext DriveListResult.NeedsConsent(auth.pendingIntent)
            is DriveAuthResult.Failed -> return@withContext DriveListResult.Error(auth.message)
        }

        when (val res = listAppDataBackups(token)) {
            is ApiListOutcome.AuthExpired -> {
                val msg = context.getString(R.string.drive_backup_please_sign_in_again)
                setLastError(msg)
                DriveListResult.Error(msg)
            }
            is ApiListOutcome.Failed -> DriveListResult.Error(res.message)
            is ApiListOutcome.Succeeded -> DriveListResult.Success(res.files)
        }
    }

    suspend fun restoreFromDrive(
        callerContext: Context,
        fileId: String,
        explicitAccessToken: String? = null,
    ): DriveBackupOpResult = withContext(Dispatchers.IO) {
        if (!operationMutex.tryLock()) {
            return@withContext DriveBackupOpResult.Error("Another backup or restore is already running")
        }
        _isBusy.value = true
        val tempFile = File(context.cacheDir, "drive_download_${UUID.randomUUID()}.zip")
        try {
            val token = explicitAccessToken?.takeIf { it.isNotBlank() } ?: when (val auth = authorizeDriveScope(callerContext)) {
                is DriveAuthResult.Authorized -> auth.accessToken
                is DriveAuthResult.NeedsConsent -> return@withContext DriveBackupOpResult.NeedsConsent(auth.pendingIntent)
                is DriveAuthResult.Failed -> {
                    setLastError(auth.message)
                    return@withContext DriveBackupOpResult.Error(auth.message)
                }
            }

            val downloadStatus = downloadDriveFile(token, fileId, tempFile)
            if (downloadStatus == HttpURLConnection.HTTP_UNAUTHORIZED || downloadStatus == HttpURLConnection.HTTP_FORBIDDEN) {
                val msg = context.getString(R.string.drive_backup_please_sign_in_again)
                setLastError(msg)
                return@withContext DriveBackupOpResult.Error(msg)
            }
            if (downloadStatus !in 200..299 || !tempFile.isFile || tempFile.length() <= 0L) {
                val msg = "Could not download backup from Google Drive."
                setLastError(msg)
                return@withContext DriveBackupOpResult.Error(msg)
            }

            _freshInstallBackupOffer.value = null
            FileInputStream(tempFile).use { input ->
                backupManager.restoreFrom(input, restartApp = true)
            }
            DriveBackupOpResult.Success
        } catch (e: Exception) {
            Timber.tag(TAG).d("Drive restore failed: %s", e.javaClass.simpleName)
            val msg = e.message?.takeIf { it.length in 1..120 } ?: "Could not restore backup from Google Drive."
            setLastError(msg)
            DriveBackupOpResult.Error(msg)
        } finally {
            runCatching { tempFile.delete() }
            _isBusy.value = false
            operationMutex.unlock()
        }
    }

    /**
     * Silently checks Google Drive right after sign-in on a fresh install (when the local library
     * is empty and the user has not dismissed the prompt). Never shows an interactive consent popup.
     */
    suspend fun checkFreshInstallBackupSilently() = withContext(Dispatchers.IO) {
        if (accountManager.accountState.value !is AccountState.SignedIn) return@withContext
        val prefs = runCatching { context.dataStore.data.first() }.getOrNull() ?: return@withContext
        if (prefs[DriveRestorePromptDismissedKey] == true) return@withContext
        if (!isLibraryEmpty()) return@withContext

        val auth = authorizeDriveScope(context)
        if (auth !is DriveAuthResult.Authorized) return@withContext

        val listed = listAppDataBackups(auth.accessToken)
        if (listed is ApiListOutcome.Succeeded && listed.files.isNotEmpty()) {
            _freshInstallBackupOffer.value = listed.files.first()
        }
    }

    fun dismissFreshInstallOfferPermanently() {
        _freshInstallBackupOffer.value = null
        scope.launch(Dispatchers.IO) {
            runCatching {
                context.dataStore.edit { prefs ->
                    prefs[DriveRestorePromptDismissedKey] = true
                }
            }
        }
    }

    private fun isLibraryEmpty(): Boolean = runCatching {
        val db = database.openHelper.readableDatabase
        fun count(sql: String): Int = db.query(sql).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
        val songs = count("SELECT COUNT(*) FROM song WHERE inLibrary IS NOT NULL OR liked = 1")
        val playlists = count("SELECT COUNT(*) FROM playlist")
        val events = count("SELECT COUNT(*) FROM event")
        songs == 0 && playlists == 0 && events == 0
    }.getOrDefault(false)

    private suspend fun setLastError(message: String) {
        runCatching {
            context.dataStore.edit { prefs ->
                prefs[DriveBackupLastErrorKey] = message.take(140)
            }
        }
    }

    // ---- Drive v3 REST API (plain HttpURLConnection, no Drive client SDK) ----

    private sealed interface UploadOutcome {
        data class Succeeded(val fileId: String) : UploadOutcome
        data object AuthExpired : UploadOutcome
        data class Failed(val message: String, val partialFileId: String? = null) : UploadOutcome
    }

    private sealed interface ApiListOutcome {
        data class Succeeded(val files: List<DriveBackupFile>) : ApiListOutcome
        data object AuthExpired : ApiListOutcome
        data class Failed(val message: String) : ApiListOutcome
    }

    private fun multipartUploadToAppData(
        accessToken: String,
        fileName: String,
        zipFile: File,
    ): UploadOutcome {
        val boundary = "asl_beats_boundary_${UUID.randomUUID().toString().replace("-", "")}"
        val metadataJson = JSONObject()
            .put("name", fileName)
            .put("parents", JSONArray().put("appDataFolder"))
            .toString()

        val prefixBytes = buildString {
            append("--").append(boundary).append("\r\n")
            append("Content-Type: application/json; charset=UTF-8\r\n\r\n")
            append(metadataJson).append("\r\n")
            append("--").append(boundary).append("\r\n")
            append("Content-Type: application/zip\r\n\r\n")
        }.toByteArray(Charsets.UTF_8)
        val suffixBytes = "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)

        val connection = (URL(DRIVE_UPLOAD_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = UPLOAD_READ_TIMEOUT_MS
            useCaches = false
            setRequestProperty("Authorization", "Bearer $accessToken")
            setRequestProperty("Content-Type", "multipart/related; boundary=$boundary")
            setChunkedStreamingMode(64 * 1024)
        }

        return try {
            BufferedOutputStream(connection.outputStream, 64 * 1024).use { out ->
                out.write(prefixBytes)
                FileInputStream(zipFile).buffered(64 * 1024).use { fileIn ->
                    fileIn.copyTo(out, 64 * 1024)
                }
                out.write(suffixBytes)
                out.flush()
            }

            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()

            when {
                code == HttpURLConnection.HTTP_UNAUTHORIZED || code == HttpURLConnection.HTTP_FORBIDDEN -> {
                    UploadOutcome.AuthExpired
                }
                code in 200..299 -> {
                    val fileId = runCatching { JSONObject(body).optString("id") }.getOrDefault("")
                    if (fileId.isNotBlank()) {
                        UploadOutcome.Succeeded(fileId)
                    } else {
                        UploadOutcome.Failed("Google Drive returned an incomplete response.")
                    }
                }
                else -> {
                    val maybeId = runCatching { JSONObject(body).optString("id").takeIf { it.isNotBlank() } }.getOrNull()
                    UploadOutcome.Failed("Drive upload failed (HTTP $code).", partialFileId = maybeId)
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun listAppDataBackups(accessToken: String): ApiListOutcome {
        val connection = (URL(DRIVE_LIST_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            useCaches = false
            setRequestProperty("Authorization", "Bearer $accessToken")
        }
        return try {
            val code = connection.responseCode
            if (code == HttpURLConnection.HTTP_UNAUTHORIZED || code == HttpURLConnection.HTTP_FORBIDDEN) {
                return ApiListOutcome.AuthExpired
            }
            if (code !in 200..299) {
                return ApiListOutcome.Failed("Could not read Google Drive backups (HTTP $code).")
            }
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val filesArray = JSONObject(body).optJSONArray("files") ?: JSONArray()
            val results = buildList {
                for (i in 0 until filesArray.length()) {
                    val obj = filesArray.optJSONObject(i) ?: continue
                    val id = obj.optString("id").trim()
                    val name = obj.optString("name").trim()
                    if (id.isEmpty() || !isAppBackupFileName(name)) continue
                    val parsedTime = parseBackupFileTimestamp(name) ?: continue
                    val size = obj.optString("size").toLongOrNull() ?: obj.optLong("size", 0L)
                    add(
                        DriveBackupFile(
                            id = id,
                            name = name,
                            sizeBytes = size.coerceAtLeast(0L),
                            parsedTimestampMillis = parsedTime,
                        )
                    )
                }
            }.sortedByDescending { it.parsedTimestampMillis }
            ApiListOutcome.Succeeded(results)
        } catch (e: Exception) {
            Timber.tag(TAG).d("Drive list failed: %s", e.javaClass.simpleName)
            ApiListOutcome.Failed("Could not reach Google Drive.")
        } finally {
            connection.disconnect()
        }
    }

    private fun downloadDriveFile(accessToken: String, fileId: String, target: File): Int {
        val encodedId = URLEncoder.encode(fileId, Charsets.UTF_8.name())
        val url = "https://www.googleapis.com/drive/v3/files/$encodedId?alt=media"
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = UPLOAD_READ_TIMEOUT_MS
            useCaches = false
            setRequestProperty("Authorization", "Bearer $accessToken")
        }
        return try {
            val code = connection.responseCode
            if (code in 200..299) {
                connection.inputStream.buffered(64 * 1024).use { input ->
                    FileOutputStream(target).buffered(64 * 1024).use { out ->
                        input.copyTo(out, 64 * 1024)
                    }
                }
            }
            code
        } finally {
            connection.disconnect()
        }
    }

    private fun deleteDriveFile(accessToken: String, fileId: String) {
        val encodedId = URLEncoder.encode(fileId, Charsets.UTF_8.name())
        val url = "https://www.googleapis.com/drive/v3/files/$encodedId"
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "DELETE"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            useCaches = false
            setRequestProperty("Authorization", "Bearer $accessToken")
        }
        try {
            connection.responseCode
        } catch (_: Exception) {
            // Best-effort cleanup
        } finally {
            connection.disconnect()
        }
    }

    private fun deletePartialFileSafely(accessToken: String, knownFileId: String?, uploadedFileName: String) {
        runCatching {
            if (!knownFileId.isNullOrBlank()) {
                deleteDriveFile(accessToken, knownFileId)
                return
            }
            // If an upload failed mid-flight, remove any 0-byte file with the exact same name if created
            val listed = listAppDataBackups(accessToken)
            if (listed is ApiListOutcome.Succeeded) {
                listed.files
                    .filter { it.name == uploadedFileName && it.sizeBytes <= 0L }
                    .forEach { deleteDriveFile(accessToken, it.id) }
            }
        }
    }

    /**
     * Keeps only the newest [MAX_BACKUPS_TO_KEEP] backups matching `ASL-Beats-backup-*.zip`,
     * sorted strictly by the timestamp in the file name (never by modifiedTime).
     */
    private fun pruneOldBackups(accessToken: String) {
        val listed = listAppDataBackups(accessToken)
        if (listed !is ApiListOutcome.Succeeded) return
        val toDelete = listed.files
            .filter { isAppBackupFileName(it.name) }
            .sortedByDescending { it.parsedTimestampMillis }
            .drop(MAX_BACKUPS_TO_KEEP)
        for (old in toDelete) {
            deleteDriveFile(accessToken, old.id)
        }
    }

    private suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { cont ->
        addOnSuccessListener { result ->
            if (cont.isActive) cont.resume(result)
        }
        addOnFailureListener { exception ->
            if (cont.isActive) cont.resumeWithException(exception)
        }
        addOnCanceledListener {
            cont.cancel()
        }
    }

    companion object {
        private const val TAG = "DriveBackupManager"

        const val DRIVE_APPDATA_SCOPE = "https://www.googleapis.com/auth/drive.appdata"
        const val BACKUP_PREFIX = "ASL-Beats-backup-"
        const val BACKUP_SUFFIX = ".zip"
        const val MAX_BACKUPS_TO_KEEP = 5

        private const val BACKGROUND_BACKUP_THRESHOLD_MS = 12L * 60L * 60L * 1000L
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 20_000
        private const val UPLOAD_READ_TIMEOUT_MS = 90_000

        private const val DRIVE_LIST_URL =
            "https://www.googleapis.com/drive/v3/files?spaces=appDataFolder&fields=files(id,name,size,createdTime)&pageSize=50"
        private const val DRIVE_UPLOAD_URL =
            "https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&fields=id,name,size"

        private val FILE_NAME_DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm")

        fun formatBackupFileName(dateTime: LocalDateTime): String =
            "$BACKUP_PREFIX${dateTime.format(FILE_NAME_DATE_FORMAT)}$BACKUP_SUFFIX"

        fun isAppBackupFileName(name: String): Boolean =
            name.startsWith(BACKUP_PREFIX) && name.endsWith(BACKUP_SUFFIX)

        fun parseBackupFileTimestamp(name: String): Long? {
            if (!isAppBackupFileName(name)) return null
            val raw = name.removePrefix(BACKUP_PREFIX).removeSuffix(BACKUP_SUFFIX)
            return runCatching {
                LocalDateTime.parse(raw, FILE_NAME_DATE_FORMAT)
                    .atZone(ZoneId.systemDefault())
                    .toInstant()
                    .toEpochMilli()
            }.getOrNull()
        }
    }
}
