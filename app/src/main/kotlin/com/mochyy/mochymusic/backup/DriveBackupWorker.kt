package com.mochyy.mochymusic.backup

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.mochyy.mochymusic.di.DriveBackupEntryPoint
import dagger.hilt.android.EntryPointAccessors

/**
 * Background worker that uploads a backup ZIP to the user's private Google Drive appDataFolder.
 * Never retries in a loop and never posts notifications.
 */
class DriveBackupWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val manager = EntryPointAccessors.fromApplication(
            applicationContext,
            DriveBackupEntryPoint::class.java,
        ).driveBackupManager()

        // Always return Result.success() so WorkManager never retries in a loop on revoked tokens or errors.
        runCatching { manager.runScheduledBackup() }
        return Result.success()
    }
}
