// MusicWidgetReceiver.kt

package com.mochyy.mochymusic.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.mochyy.mochymusic.playback.MusicService

class MusicWidgetReceiver : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        // Never call startForegroundService from background widget refreshes.
        MusicService.requestWidgetRefresh()
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
        MusicService.requestWidgetRefresh()
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)

        when (val action = intent.action) {
            ACTION_PLAY_PAUSE, ACTION_LIKE, ACTION_NEXT, ACTION_PREVIOUS -> {
                if (com.mochyy.mochymusic.remote.RemoteConfigRepository.isBannedFast(context)) {
                    return
                }
                val pendingResult = goAsync()
                WidgetPlaybackController.dispatch(context, pendingResult, action)
            }
            ACTION_UPDATE_WIDGET -> {
                MusicService.requestWidgetRefresh()
            }
        }
    }

    companion object {
        const val ACTION_PLAY_PAUSE = "com.mochyy.mochymusic.widget.PLAY_PAUSE"
        const val ACTION_LIKE = "com.mochyy.mochymusic.widget.LIKE"
        const val ACTION_NEXT = "com.mochyy.mochymusic.widget.NEXT"
        const val ACTION_PREVIOUS = "com.mochyy.mochymusic.widget.PREVIOUS"
        const val ACTION_UPDATE_WIDGET = "com.mochyy.mochymusic.widget.UPDATE_WIDGET"
    }
}
