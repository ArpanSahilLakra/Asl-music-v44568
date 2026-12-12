package com.mochyy.mochymusic.backup

import android.app.Application
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.mochyy.mochymusic.MainActivity
import com.mochyy.mochymusic.constants.AccountModeKey
import com.mochyy.mochymusic.constants.AccountPhotoUrlKey
import com.mochyy.mochymusic.constants.AccountUserIdKey
import com.mochyy.mochymusic.constants.DriveBackupEnabledKey
import com.mochyy.mochymusic.constants.DriveBackupLastErrorKey
import com.mochyy.mochymusic.constants.DriveBackupLastSuccessKey
import com.mochyy.mochymusic.constants.DriveRestorePromptDismissedKey
import com.mochyy.mochymusic.constants.GoogleAccountEmailKey
import com.mochyy.mochymusic.constants.GoogleAccountNameKey
import com.mochyy.mochymusic.constants.GoogleSignInPromptHandledKey
import com.mochyy.mochymusic.constants.LauncherIconCleanupDoneKey
import com.mochyy.mochymusic.constants.SetupCompletedKey
import com.mochyy.mochymusic.db.InternalDatabase
import com.mochyy.mochymusic.db.MusicDatabase
import com.mochyy.mochymusic.db.MusicDatabaseVersion
import com.mochyy.mochymusic.extensions.div
import com.mochyy.mochymusic.importer.transfer.TransferImporter
import com.mochyy.mochymusic.markOnboardedOnThisInstall
import com.mochyy.mochymusic.playback.MusicService
import com.mochyy.mochymusic.playback.MusicService.Companion.PERSISTENT_QUEUE_FILE
import com.mochyy.mochymusic.utils.dataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import timber.log.Timber
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.system.exitProcess

/**
 * Shared local and Google Drive backup/restore engine using the existing ASL Beats backup ZIP format:
 *  - `settings.preferences_pb` (DataStore preferences; excludes `AiKeyStore` which lives in its own SharedPreferences)
 *  - `song.db` (`InternalDatabase.DB_NAME`: library, playlists, liked songs, play history, search history, lyrics)
 *
 * Never includes downloaded audio files, streaming cache, or AI API keys.
 * Never logs backup contents, email addresses, tokens, or file paths.
 */
@Singleton
class BackupManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: MusicDatabase,
) {
    private val ioMutex = Mutex()

    /**
     * Writes a validated backup ZIP containing DataStore settings and a consistent SQLite snapshot
     * of `song.db` to [out]. Does NOT change the existing ZIP format.
     */
    suspend fun writeBackup(out: OutputStream) = withContext(Dispatchers.IO) {
        ioMutex.withLock {
            val workDir = File(context.cacheDir, "asl_backup_work_${System.currentTimeMillis()}").apply {
                mkdirs()
            }
            try {
                val snapshotDb = File(workDir, InternalDatabase.DB_NAME)
                val writable = database.openHelper.writableDatabase
                val liveDbFile = File(requireNotNull(writable.path))

                database.checkpoint()
                writable.beginTransaction()
                try {
                    liveDbFile.copyTo(snapshotDb, overwrite = true)
                    val walFile = File(liveDbFile.path + "-wal")
                    if (walFile.exists()) {
                        walFile.copyTo(File(snapshotDb.path + "-wal"), overwrite = true)
                    }
                } finally {
                    writable.endTransaction()
                }

                // Fold WAL into the snapshot so the backup ZIP contains one clean self-contained SQLite DB.
                SQLiteDatabase.openDatabase(snapshotDb.path, null, SQLiteDatabase.OPEN_READWRITE).use { copy ->
                    copy.rawQuery("PRAGMA journal_mode=DELETE", null).use { it.moveToFirst() }
                    copy.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
                    copy.rawQuery("PRAGMA quick_check", null).use { cursor ->
                        check(cursor.moveToFirst() && cursor.getString(0).equals("ok", ignoreCase = true)) {
                            "Backup database snapshot failed integrity check"
                        }
                    }
                }
                listOf("-wal", "-shm", "-journal").forEach { File(snapshotDb.path + it).delete() }

                val settingsFile = context.filesDir / "datastore" / SETTINGS_FILENAME
                ZipOutputStream(out.buffered()).use { zip ->
                    if (settingsFile.isFile) {
                        settingsFile.inputStream().buffered().use { settingsIn ->
                            zip.putNextEntry(ZipEntry(SETTINGS_FILENAME))
                            settingsIn.copyTo(zip)
                            zip.closeEntry()
                        }
                    }
                    FileInputStream(snapshotDb).buffered().use { dbIn ->
                        zip.putNextEntry(ZipEntry(InternalDatabase.DB_NAME))
                        dbIn.copyTo(zip)
                        zip.closeEntry()
                    }
                }
            } finally {
                workDir.deleteRecursively()
            }
        }
    }

    /**
     * Safely restores from a backup ZIP stream:
     * 1. Copies stream to a temp file and validates the ZIP structure (Zip Slip guard, expected entries).
     * 2. Validates the extracted SQLite DB (`PRAGMA quick_check` and Room migration compatibility).
     * 3. Saves a pre-restore copy of the current DB and settings for atomic rollback on failure.
     * 4. Replaces DB and settings, schedules post-restore sanitization (removing ban/VIP/remote
     *    config/fallback UUID keys while preserving current Google account sign-in), and restarts the app.
     */
    suspend fun restoreFrom(input: InputStream, restartApp: Boolean = true) = withContext(Dispatchers.IO) {
        ioMutex.withLock {
            val stamp = System.currentTimeMillis()
            val stagingDir = File(context.cacheDir, "asl_restore_stage_$stamp").apply { mkdirs() }
            val rollbackDir = File(context.cacheDir, "asl_restore_rollback_$stamp").apply { mkdirs() }
            val tempZip = File(stagingDir, "incoming.zip")

            try {
                // Step 1: copy incoming stream with size guard
                var totalRead = 0L
                tempZip.outputStream().buffered().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        totalRead += n
                        if (totalRead > MAX_BACKUP_ZIP_BYTES) {
                            throw IllegalStateException("Backup file is too large")
                        }
                        out.write(buf, 0, n)
                    }
                }

                // Step 2: unpack only expected entries into staging (Zip Slip safe)
                val stagedSettings = File(stagingDir, SETTINGS_FILENAME)
                val stagedDb = File(stagingDir, InternalDatabase.DB_NAME)
                var foundSettings = false
                var foundDb = false

                ZipInputStream(tempZip.inputStream().buffered()).use { zip ->
                    var entry = zip.nextEntry
                    while (entry != null) {
                        if (!entry.isDirectory) {
                            val name = entry.name
                            if (name.contains("..") || name.startsWith("/") || name.startsWith("\\")) {
                                throw IllegalArgumentException("Invalid backup archive entry")
                            }
                            when (name) {
                                SETTINGS_FILENAME -> {
                                    copyBounded(zip, stagedSettings, MAX_SETTINGS_BYTES)
                                    foundSettings = true
                                }
                                InternalDatabase.DB_NAME -> {
                                    copyBounded(zip, stagedDb, MAX_DB_BYTES)
                                    foundDb = true
                                }
                            }
                        }
                        entry = zip.nextEntry
                    }
                }

                if (!foundSettings && !foundDb) {
                    throw IllegalArgumentException("Backup archive does not contain ASL Beats data")
                }

                // Step 3: validate extracted SQLite database before touching live files
                if (foundDb) {
                    SQLiteDatabase.openDatabase(stagedDb.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                        if (db.version <= 0 || db.version > MusicDatabaseVersion ||
                            !TransferImporter.hasMigrationPath(db.version, MusicDatabaseVersion)
                        ) {
                            throw IllegalStateException("Backup database version is not compatible with this app version")
                        }
                        db.rawQuery("PRAGMA quick_check", null).use { cursor ->
                            if (!cursor.moveToFirst() || !cursor.getString(0).equals("ok", ignoreCase = true)) {
                                throw IllegalStateException("Backup database is corrupted")
                            }
                        }
                    }
                }

                // Capture current Google account state so signing in on a fresh install and restoring
                // keeps the user signed in after the restart.
                val preservedAccountJson = capturePreservedAccountState()

                // Step 4: create pre-restore rollback copies of live DB & settings
                val liveDbPath = requireNotNull(database.openHelper.writableDatabase.path)
                val liveDbFile = File(liveDbPath)
                val liveSettingsFile = context.filesDir / "datastore" / SETTINGS_FILENAME
                val rollbackDb = File(rollbackDir, InternalDatabase.DB_NAME)
                val rollbackSettings = File(rollbackDir, SETTINGS_FILENAME)

                database.checkpoint()
                if (liveDbFile.isFile) liveDbFile.copyTo(rollbackDb, overwrite = true)
                if (liveSettingsFile.isFile) liveSettingsFile.copyTo(rollbackSettings, overwrite = true)

                // Step 5: swap files with rollback on any error
                try {
                    if (foundDb) {
                        database.close()
                        listOf("", "-wal", "-shm", "-journal").forEach { suffix ->
                            File(liveDbPath + suffix).delete()
                        }
                        FileOutputStream(liveDbFile).buffered().use { out ->
                            stagedDb.inputStream().buffered().use { it.copyTo(out) }
                        }
                    }
                    if (foundSettings) {
                        liveSettingsFile.parentFile?.mkdirs()
                        FileOutputStream(liveSettingsFile).buffered().use { out ->
                            stagedSettings.inputStream().buffered().use { it.copyTo(out) }
                        }
                    }
                    // Write post-restore sanitize marker so the fresh process strips ban/VIP/remote
                    // config/fallback UUID keys before RemoteConfigRepository reads DataStore.
                    val markerFile = File(context.noBackupFilesDir, POST_RESTORE_SANITIZE_MARKER)
                    markerFile.writeText(preservedAccountJson.toString())
                    markOnboardedOnThisInstall(context)
                } catch (swapError: Throwable) {
                    Timber.tag(TAG).e(swapError, "Restore swap failed; rolling back")
                    runCatching {
                        if (rollbackDb.isFile) {
                            listOf("", "-wal", "-shm", "-journal").forEach { suffix ->
                                File(liveDbPath + suffix).delete()
                            }
                            rollbackDb.copyTo(liveDbFile, overwrite = true)
                        }
                        if (rollbackSettings.isFile) {
                            liveSettingsFile.parentFile?.mkdirs()
                            rollbackSettings.copyTo(liveSettingsFile, overwrite = true)
                        }
                        File(context.noBackupFilesDir, POST_RESTORE_SANITIZE_MARKER).delete()
                    }
                    throw swapError
                }

                // Clean up temp files before process restart
                stagingDir.deleteRecursively()
                rollbackDir.deleteRecursively()

                if (restartApp) {
                    context.stopService(Intent(context, MusicService::class.java))
                    context.filesDir.resolve(PERSISTENT_QUEUE_FILE).delete()
                    val launchIntent = Intent(context, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    }
                    context.startActivity(launchIntent)
                    exitProcess(0)
                }
            } finally {
                stagingDir.deleteRecursively()
                rollbackDir.deleteRecursively()
            }
        }
    }

    private suspend fun capturePreservedAccountState(): JSONObject {
        val prefs = runCatching { context.dataStore.data.first() }.getOrNull()
        return JSONObject().apply {
            put("mode", prefs?.get(AccountModeKey).orEmpty())
            put("userId", prefs?.get(AccountUserIdKey).orEmpty())
            put("name", prefs?.get(GoogleAccountNameKey).orEmpty())
            put("email", prefs?.get(GoogleAccountEmailKey).orEmpty())
            put("photoUrl", prefs?.get(AccountPhotoUrlKey).orEmpty())
            put("driveEnabled", prefs?.get(DriveBackupEnabledKey) ?: false)
            put("promptHandled", prefs?.get(GoogleSignInPromptHandledKey) ?: true)
        }
    }

    private fun copyBounded(input: InputStream, target: File, maxBytes: Long) {
        var copied = 0L
        target.outputStream().buffered().use { out ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                copied += n
                if (copied > maxBytes) {
                    throw IllegalStateException("Backup entry exceeds maximum allowed size")
                }
                out.write(buf, 0, n)
            }
        }
    }

    companion object {
        private const val TAG = "BackupManager"
        const val SETTINGS_FILENAME = "settings.preferences_pb"
        private const val POST_RESTORE_SANITIZE_MARKER = "post_restore_sanitize.json"

        private const val MAX_BACKUP_ZIP_BYTES = 512L * 1024L * 1024L
        private const val MAX_DB_BYTES = 512L * 1024L * 1024L
        private const val MAX_SETTINGS_BYTES = 16L * 1024L * 1024L

        /**
         * Runs at the start of [Application.onCreate] after a backup restore restart.
         * Strips ban/VIP/remote config/fallback UUID keys from restored DataStore so a backup from
         * another phone cannot overwrite device identity, remote config, or ban/VIP status,
         * and preserves the active Google account session on this phone.
         */
        fun applyPendingPostRestoreSanitize(app: Application) {
            val processName = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                Application.getProcessName()
            } else {
                runCatching { File("/proc/self/cmdline").readText().trim('\u0000', ' ', '\n', '\r') }
                    .getOrNull()
                    ?.takeIf { it.isNotEmpty() }
                    ?: runCatching {
                        val pid = android.os.Process.myPid()
                        val am = app.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
                        am?.runningAppProcesses?.firstOrNull { it.pid == pid }?.processName
                    }.getOrNull()
            }
            if (!processName.isNullOrEmpty() && processName != app.packageName) return

            val marker = File(app.noBackupFilesDir, POST_RESTORE_SANITIZE_MARKER)
            if (!marker.exists()) return

            val preserved = runCatching { JSONObject(marker.readText()) }.getOrNull()
            marker.delete()

            runCatching {
                runBlocking(Dispatchers.IO) {
                    app.dataStore.edit { prefs ->
                        // Remove ban/VIP, remote config, fallback UUID, and per-device counters/state
                        prefs.remove(stringPreferencesKey("remote_user_state_json"))
                        prefs.remove(stringPreferencesKey("remote_config_snapshot_json"))
                        prefs.remove(longPreferencesKey("remote_config_version"))
                        prefs.remove(stringPreferencesKey("remote_fallback_user_uuid"))
                        prefs.remove(intPreferencesKey("remote_dismissed_optional_update_version"))
                        prefs.remove(stringSetPreferencesKey("remote_seen_announcement_ids"))
                        prefs.remove(stringSetPreferencesKey("remote_dismissed_direct_message_ids"))
                        prefs.remove(stringSetPreferencesKey("remote_pending_ack_direct_message_ids"))
                        prefs.remove(stringPreferencesKey("remote_pending_direct_messages_json"))
                        prefs.remove(stringPreferencesKey("remote_custom_ad_daily_date"))
                        prefs.remove(stringPreferencesKey("remote_custom_ad_daily_counts_json"))
                        prefs.remove(longPreferencesKey("remote_custom_ad_last_interstitial_ms"))
                        prefs.remove(intPreferencesKey("remote_counter_plays"))
                        prefs.remove(intPreferencesKey("remote_counter_downloads"))
                        prefs.remove(intPreferencesKey("remote_counter_ai_dj"))
                        prefs.remove(intPreferencesKey("remote_counter_hum_search"))
                        prefs.remove(intPreferencesKey("remote_counter_rewarded_ads"))
                        prefs.remove(DriveBackupLastSuccessKey)
                        prefs.remove(DriveBackupLastErrorKey)
                        prefs.remove(LauncherIconCleanupDoneKey)

                        // Mark onboarding & restore prompt done on this device
                        prefs[SetupCompletedKey] = true
                        prefs[DriveRestorePromptDismissedKey] = true
                        prefs[GoogleSignInPromptHandledKey] = preserved?.optBoolean("promptHandled", true) ?: true

                        // Keep the Google account that was active on this device when restore started
                        if (preserved != null) {
                            val mode = preserved.optString("mode")
                            val userId = preserved.optString("userId")
                            if (mode == "google" && userId.isNotBlank()) {
                                prefs[AccountModeKey] = mode
                                prefs[AccountUserIdKey] = userId
                                prefs[GoogleAccountNameKey] = preserved.optString("name")
                                prefs[GoogleAccountEmailKey] = preserved.optString("email")
                                val photo = preserved.optString("photoUrl")
                                if (photo.isNotBlank()) {
                                    prefs[AccountPhotoUrlKey] = photo
                                } else {
                                    prefs.remove(AccountPhotoUrlKey)
                                }
                                prefs[DriveBackupEnabledKey] = preserved.optBoolean("driveEnabled", false)
                            } else {
                                prefs[AccountModeKey] = "guest"
                                prefs.remove(AccountUserIdKey)
                                prefs.remove(GoogleAccountNameKey)
                                prefs.remove(GoogleAccountEmailKey)
                                prefs.remove(AccountPhotoUrlKey)
                                prefs[DriveBackupEnabledKey] = false
                            }
                        }
                    }
                }
            }.onFailure { err ->
                Timber.tag(TAG).e(err, "Post-restore DataStore sanitize failed")
            }
        }
    }
}
