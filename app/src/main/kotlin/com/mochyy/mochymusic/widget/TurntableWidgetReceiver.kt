// TurntableWidgetReceiver.kt

package com.mochyy.mochymusic.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import com.mochyy.mochymusic.playback.MusicService

class TurntableWidgetReceiver : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        // Never start MusicService from background widget refreshes.
        MusicService.requestWidgetRefresh()
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)

        when (intent.action) {
            ACTION_TURNTABLE_PLAY_PAUSE, ACTION_TURNTABLE_NEXT, ACTION_TURNTABLE_PREVIOUS -> {
                if (com.mochyy.mochymusic.remote.RemoteConfigRepository.isBannedFast(context)) {
                    return
                }
                val mappedAction = when (intent.action) {
                    ACTION_TURNTABLE_PLAY_PAUSE -> MusicWidgetReceiver.ACTION_PLAY_PAUSE
                    ACTION_TURNTABLE_NEXT -> MusicWidgetReceiver.ACTION_NEXT
                    ACTION_TURNTABLE_PREVIOUS -> MusicWidgetReceiver.ACTION_PREVIOUS
                    else -> return
                }
                val pendingResult = goAsync()
                WidgetPlaybackController.dispatch(context, pendingResult, mappedAction)
            }
            ACTION_UPDATE_TURNTABLE_WIDGET -> {
                MusicService.requestWidgetRefresh()
            }
        }
    }

    companion object {
        const val ACTION_TURNTABLE_PLAY_PAUSE = "com.mochyy.mochymusic.widget.TURNTABLE_PLAY_PAUSE"
        const val ACTION_TURNTABLE_NEXT = "com.mochyy.mochymusic.widget.TURNTABLE_NEXT"
        const val ACTION_TURNTABLE_PREVIOUS = "com.mochyy.mochymusic.widget.TURNTABLE_PREVIOUS"
        const val ACTION_UPDATE_TURNTABLE_WIDGET = "com.mochyy.mochymusic.widget.UPDATE_TURNTABLE_WIDGET"
    }
}
