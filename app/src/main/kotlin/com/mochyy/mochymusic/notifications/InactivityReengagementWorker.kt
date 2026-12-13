package com.mochyy.mochymusic.notifications

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.mochyy.mochymusic.di.InactivityReengagementEntryPoint
import dagger.hilt.android.EntryPointAccessors

/**
 * Periodic WorkManager worker that checks whether the user has been inactive for many hours
 * or a day and triggers an AI-crafted re-engagement notification via [InactivityReengagementManager].
 */
class InactivityReengagementWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val manager = EntryPointAccessors.fromApplication(
            applicationContext,
            InactivityReengagementEntryPoint::class.java,
        ).inactivityReengagementManager()

        // Always return Result.success() so WorkManager never retries in a tight loop.
        runCatching { manager.checkAndNotifyIfInactive() }
        return Result.success()
    }
}
