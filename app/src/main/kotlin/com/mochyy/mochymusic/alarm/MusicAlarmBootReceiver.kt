package com.mochyy.mochymusic.alarm

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.mochyy.mochymusic.db.MusicDatabase
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import timber.log.Timber

@EntryPoint
@InstallIn(SingletonComponent::class)
interface MusicAlarmBootEntryPoint {
    fun musicDatabase(): MusicDatabase
}

/**
 * Reschedules all saved, enabled music alarms when the device boots, the package is replaced,
 * the system clock/timezone changes, or the exact-alarm permission state changes.
 *
 * IMPORTANT: Never starts playback or MusicService from boot (Android 15 restricts starting
 * mediaPlayback foreground services from BOOT_COMPLETED).
 */
class MusicAlarmBootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action !in HANDLED_ACTIONS) return

        val appContext = context.applicationContext
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val entryPoint = EntryPointAccessors.fromApplication(
                    appContext,
                    MusicAlarmBootEntryPoint::class.java,
                )
                MusicAlarmScheduler.rescheduleAllEnabled(appContext, entryPoint.musicDatabase())
            } catch (e: Exception) {
                Timber.w(e, "Failed to reschedule music alarms on action=%s", action)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private val HANDLED_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED,
        )
    }
}
