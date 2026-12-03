// ExoDownloadService.kt

package com.mochyy.mochymusic.playback

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.androidx.media3.common.util.NotificationUtil
import android.androidx.media3.common.util.Util
import android.androidx.media3.exoplayer.offline.Download
import android.androidx.media3.exoplayer.offline.DownloadManager
import android.androidx.media3.exoplayer.offline.DownloadNotificationHelper
import android.androidx.media3.exoplayer.offline.DownloadService
import android.androidx.media3.exoplayer.scheduler.PlatformScheduler
import android.androidx.media3.exoplayer.scheduler.Scheduler
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.permissions.AppPermissionHelper
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import timber.log.Timber

@EntryPoint
@InstallIn(SingletonComponent::class)
interface ExoDownloadServiceEntryPoint {
    fun downloadUtil(): DownloadUtil
}

class ExoDownloadService : DownloadService(
    NOTIFICATION_ID,
    1000L,
    CHANNEL_ID,
    R.string.downloading,
    0
) {
    private val downloadUtil by lazy {
        EntryPointAccessors.fromApplication(applicationContext, ExoDownloadServiceEntryPoint::class.java).downloadUtil()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_ADD_DOWNLOAD) {
            AppPermissionHelper.notifyDownloadStarted()
        }
        if (intent?.action == REMOVE_ALL_PENDING_DOWNLOADS) {
            downloadManager.currentDownloads.forEach { download ->
                downloadManager.removeDownload(download.request.id)
            }
        }
        return super.onStartCommand(intent, flags, startId)
    }

    /**
     * Android 14+ foreground service timeout handler (shortService / dataSync).
     * Stops cleanly and schedules WorkManager to resume any remaining downloads.
     */
    override fun onTimeout(startId: Int) {
        Timber.tag(TAG).w("ExoDownloadService timed out (startId=$startId); pausing and scheduling WorkManager resume")
        handleForegroundTimeout(startId)
    }

    /**
     * Android 15+ (API 35) dataSync foreground service timeout handler.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Timber.tag(TAG).w("ExoDownloadService dataSync timed out (startId=$startId, fgsType=$fgsType); stopping cleanly")
        handleForegroundTimeout(startId)
    }

    private fun handleForegroundTimeout(startId: Int) {
        runCatching {
            val hasPending = downloadManager.currentDownloads.any {
                it.state == Download.STATE_QUEUED ||
                        it.state == Download.STATE_DOWNLOADING ||
                        it.state == Download.STATE_RESTARTING
            }
            if (hasPending) {
                DownloadResumeWorker.enqueue(applicationContext, delaySeconds = 30L)
            }
        }
        runCatching { stopForeground(STOP_FOREGROUND_DETACH) }
        stopSelf(startId)
    }

    override fun getDownloadManager() = downloadUtil.downloadManager

    override fun getScheduler(): Scheduler = PlatformScheduler(this, JOB_ID)

    override fun getForegroundNotification(
        downloads: MutableList<Download>,
        notMetRequirements: Int
    ): Notification =
        Notification.Builder.recoverBuilder(
            this, downloadUtil.downloadNotificationHelper.buildProgressNotification(
                this,
                R.drawable.download,
                null,
                if (downloads.size == 1) Util.fromUtf8Bytes(downloads[0].request.data)
                else resources.getQuantityString(R.string.n_song, downloads.size, downloads.size),
                downloads,
                notMetRequirements
            )
        ).addAction(
            Notification.Action.Builder(
                Icon.createWithResource(this, R.drawable.close),
                getString(android.R.string.cancel),
                PendingIntent.getService(
                    this,
                    0,
                    Intent(this, ExoDownloadService::class.java).setAction(
                        REMOVE_ALL_PENDING_DOWNLOADS
                    ),
                    PendingIntent.FLAG_IMMUTABLE
                )
            ).build()
        ).build()

    companion object {
        const val JOB_ID = 1
        const val NOTIFICATION_ID = 1
        const val CHANNEL_ID = "download_channel"
        const val ACTION_ADD_DOWNLOAD = "com.mochyy.mochymusic.action.ADD_DOWNLOAD"
        const val REMOVE_ALL_PENDING_DOWNLOADS = "com.mochyy.mochymusic.action.REMOVE_ALL_PENDING_DOWNLOADS"
    }
}
