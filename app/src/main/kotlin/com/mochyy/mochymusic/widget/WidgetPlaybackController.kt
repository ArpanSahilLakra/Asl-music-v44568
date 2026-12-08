package com.mochyy.mochymusic.widget

import android.app.ForegroundServiceStartNotAllowedException
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.Bundle
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.mochyy.mochymusic.constants.MediaSessionConstants
import com.mochyy.mochymusic.playback.MusicService
import timber.log.Timber

/**
 * Routes home-screen widget playback actions through Media3's [MediaController] so
 * [MusicService] follows Media3 foreground-service rules instead of calling
 * `startForegroundService()` directly from a background BroadcastReceiver.
 */
internal object WidgetPlaybackController {

    private const val TAG = "WidgetPlaybackCtrl"

    fun dispatch(
        context: Context,
        pendingResult: BroadcastReceiver.PendingResult,
        action: String,
    ) {
        val appContext = context.applicationContext
        val sessionToken = SessionToken(appContext, ComponentName(appContext, MusicService::class.java))
        val controllerFuture = MediaController.Builder(appContext, sessionToken).buildAsync()

        controllerFuture.addListener(
            {
                try {
                    val controller = controllerFuture.get()
                    when (action) {
                        MusicWidgetReceiver.ACTION_PLAY_PAUSE -> {
                            if (controller.isPlaying) {
                                controller.pause()
                            } else if (controller.mediaItemCount > 0) {
                                if (controller.playbackState == Player.STATE_IDLE) {
                                    controller.prepare()
                                }
                                controller.play()
                            } else {
                                MusicService.postTapToResumeNotification(appContext)
                            }
                        }
                        MusicWidgetReceiver.ACTION_NEXT -> {
                            if (controller.hasNextMediaItem()) {
                                controller.seekToNext()
                            }
                        }
                        MusicWidgetReceiver.ACTION_PREVIOUS -> {
                            if (controller.hasPreviousMediaItem()) {
                                controller.seekToPrevious()
                            }
                        }
                        MusicWidgetReceiver.ACTION_LIKE -> {
                            controller.sendCustomCommand(
                                MediaSessionConstants.CommandToggleLike,
                                Bundle.EMPTY,
                            )
                        }
                    }
                    MusicService.requestWidgetRefresh()
                } catch (e: Exception) {
                    val cause = e.cause ?: e
                    val isFgsBlocked = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        (e is ForegroundServiceStartNotAllowedException || cause is ForegroundServiceStartNotAllowedException)
                    if (isFgsBlocked) {
                        Timber.tag(TAG).w(cause, "ForegroundServiceStartNotAllowedException on widget action=%s", action)
                        MusicService.postTapToResumeNotification(appContext)
                    } else {
                        Timber.tag(TAG).w(e, "Failed to dispatch widget action=%s via MediaController", action)
                    }
                } finally {
                    MediaController.releaseFuture(controllerFuture)
                    runCatching { pendingResult.finish() }
                }
            },
            ContextCompat.getMainExecutor(appContext),
        )
    }
}
