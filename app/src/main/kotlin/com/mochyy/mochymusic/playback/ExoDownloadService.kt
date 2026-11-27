// ExoDownloadService.kt

package com.mochyy.mochymusic.playback

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import androidx.media3.common.util.NotificationUtil
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadNotificationHelper
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.PlatformScheduler
import androidx.media3.exoplayer.scheduler.Scheduler
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.permissions.AppPermissionHelper
import dagger.hilt.android.AndroidEntryPoint
import timber.log.Timber
import javax.inject.Inject

@AndroidEntryPoint
class ExoDownloadService : DownloadService(
    NOTIFICATION_ID,
    1000L,
    CHANNEL_ID,
    R.string.downloading,
    0
) {
    @Inject
    lateinit var downloadUtil: DownloadUtil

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
                else resources.getQuantityString(R.plurals.n_song, downloads.size, downloads.size),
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

    class TerminalStateNotificationHelper(
        private val context: Context,
        private val notificationHelper: DownloadNotificationHelper,
        private var nextNotificationId: Int,
    ) : DownloadManager.Listener {
        override fun onDownloadChanged(
            downloadManager: DownloadManager,
            download: Download,
            finalException: Exception?,
        ) {
            if (download.state == Download.STATE_FAILED) {
                val notification = notificationHelper.buildDownloadFailedNotification(
                    context,
                    R.drawable.error,
                    null,
                    Util.fromUtf8Bytes(download.request.data)
                )
                NotificationUtil.setNotification(context, nextNotificationId++, notification)
            }
        }
    }

    companion object {
        private const val TAG = "ExoDownloadService"
        const val CHANNEL_ID = "download"
        const val NOTIFICATION_ID = 1
        const val JOB_ID = 1
        const val REMOVE_ALL_PENDING_DOWNLOADS = "REMOVE_ALL_PENDING_DOWNLOADS"
    }
}
