package com.mochyy.mochymusic.playback

import android.content.Context
import androidx.media3.exoplayer.offline.Download
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.util.concurrent.TimeUnit

/**
 * Resumes pending Media3 downloads via WorkManager after an Android 14/15 dataSync foreground
 * service timeout without starting a foreground service from boot.
 */
class DownloadResumeWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface DownloadResumeEntryPoint {
        fun downloadUtil(): DownloadUtil
    }

    override suspend fun doWork(): Result {
        return try {
            val entryPoint = EntryPointAccessors.fromApplication(
                applicationContext,
                DownloadResumeEntryPoint::class.java,
            )
            val downloadManager = entryPoint.downloadUtil().downloadManager
            val hasPending = withContext(Dispatchers.Main) {
                val downloads = downloadManager.currentDownloads
                val pending = downloads.any {
                    it.state == Download.STATE_QUEUED ||
                        it.state == Download.STATE_DOWNLOADING ||
                        it.state == Download.STATE_RESTARTING ||
                        it.state == Download.STATE_STOPPED
                }
                if (pending) {
                    downloadManager.resumeDownloads()
                }
                pending
            }
            if (hasPending) {
                Timber.tag(TAG).i("Resumed pending downloads via WorkManager")
            }
            Result.success()
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Failed to resume pending downloads in WorkManager")
            Result.retry()
        }
    }

    companion object {
        private const val TAG = "DownloadResumeWorker"
        private const val UNIQUE_WORK_NAME = "asl_beats_resume_downloads"

        fun enqueue(context: Context, delaySeconds: Long = 15L) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = OneTimeWorkRequestBuilder<DownloadResumeWorker>()
                .setConstraints(constraints)
                .setInitialDelay(delaySeconds, TimeUnit.SECONDS)
                .build()
            runCatching {
                WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                    UNIQUE_WORK_NAME,
                    ExistingWorkPolicy.REPLACE,
                    request,
                )
            }.onFailure {
                Timber.tag(TAG).w(it, "Could not enqueue DownloadResumeWorker")
            }
        }
    }
}
