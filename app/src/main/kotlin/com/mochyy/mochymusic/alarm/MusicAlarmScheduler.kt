package com.mochyy.mochymusic.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.mochyy.mochymusic.MainActivity
import com.mochyy.mochymusic.db.MusicDatabase
import com.mochyy.mochymusic.db.entities.MusicAlarmEntity
import timber.log.Timber
import java.util.Calendar

data class AlarmScheduleResult(
    val scheduled: Boolean,
    val isExact: Boolean,
)

object MusicAlarmScheduler {

    const val EXTRA_ALARM_ID = "asl_alarm_id"
    const val EXTRA_ALARM_LABEL = "asl_alarm_label"
    const val EXTRA_FADE_IN_SECONDS = "asl_alarm_fade_in"
    const val EXTRA_REPEAT_DAYS_MASK = "asl_alarm_repeat_mask"
    const val EXTRA_TARGET_SONG_ID = "asl_alarm_target_song_id"
    const val EXTRA_TARGET_PLAYLIST_ID = "asl_alarm_target_playlist_id"

    private const val SHOW_INTENT_REQUEST_OFFSET = 10_000

    fun canScheduleExactAlarms(context: Context): Boolean {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return false
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()
    }

    fun computeNextTriggerMillis(
        hour: Int,
        minute: Int,
        repeatDaysMask: Int,
        nowMillis: Long = System.currentTimeMillis(),
    ): Long {
        val cal = Calendar.getInstance().apply {
            timeInMillis = nowMillis
            set(Calendar.HOUR_OF_DAY, hour.coerceIn(0, 23))
            set(Calendar.MINUTE, minute.coerceIn(0, 59))
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }

        if (repeatDaysMask == 0) {
            if (cal.timeInMillis <= nowMillis) {
                cal.add(Calendar.DAY_OF_YEAR, 1)
            }
            return cal.timeInMillis
        }

        // Bit 0 = Monday .. Bit 6 = Sunday
        for (offset in 0..7) {
            val candidate = (cal.clone() as Calendar).apply {
                add(Calendar.DAY_OF_YEAR, offset)
            }
            if (candidate.timeInMillis <= nowMillis) continue
            val dayBit = calendarDayToBit(candidate.get(Calendar.DAY_OF_WEEK))
            if ((repeatDaysMask and dayBit) != 0) {
                return candidate.timeInMillis
            }
        }
        cal.add(Calendar.DAY_OF_YEAR, 1)
        return cal.timeInMillis
    }

    private fun calendarDayToBit(dayOfWeek: Int): Int = when (dayOfWeek) {
        Calendar.MONDAY -> 1 shl 0
        Calendar.TUESDAY -> 1 shl 1
        Calendar.WEDNESDAY -> 1 shl 2
        Calendar.THURSDAY -> 1 shl 3
        Calendar.FRIDAY -> 1 shl 4
        Calendar.SATURDAY -> 1 shl 5
        Calendar.SUNDAY -> 1 shl 6
        else -> 1 shl 0
    }

    fun schedule(context: Context, alarm: MusicAlarmEntity): AlarmScheduleResult {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            ?: return AlarmScheduleResult(scheduled = false, isExact = false)
        val pendingIntent = buildPendingIntent(context, alarm)
        if (!alarm.enabled) {
            alarmManager.cancel(pendingIntent)
            return AlarmScheduleResult(scheduled = false, isExact = true)
        }
        val triggerAt = computeNextTriggerMillis(alarm.hour, alarm.minute, alarm.repeatDaysMask)
        val exactAllowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()
        if (exactAllowed) {
            try {
                val showPendingIntent = buildShowPendingIntent(context, alarm.id)
                alarmManager.setAlarmClock(
                    AlarmManager.AlarmClockInfo(triggerAt, showPendingIntent),
                    pendingIntent,
                )
                return AlarmScheduleResult(scheduled = true, isExact = true)
            } catch (sec: SecurityException) {
                Timber.w(sec, "Exact alarm permission revoked before scheduling; falling back to inexact alarm")
            }
        }
        alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pendingIntent)
        return AlarmScheduleResult(scheduled = true, isExact = false)
    }

    suspend fun rescheduleAllEnabled(context: Context, database: MusicDatabase): Boolean {
        val enabledAlarms = database.aiStudioDao.getEnabledMusicAlarms()
        if (enabledAlarms.isEmpty()) return canScheduleExactAlarms(context)
        var allExact = true
        for (alarm in enabledAlarms) {
            val result = schedule(context, alarm)
            if (result.scheduled && !result.isExact) {
                allExact = false
            }
        }
        return allExact
    }

    fun cancel(context: Context, alarmId: Long) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val intent = Intent(context, MusicAlarmReceiver::class.java)
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            alarmId.toInt(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        alarmManager.cancel(pendingIntent)
    }

    private fun buildPendingIntent(context: Context, alarm: MusicAlarmEntity): PendingIntent {
        val intent = Intent(context, MusicAlarmReceiver::class.java).apply {
            putExtra(EXTRA_ALARM_ID, alarm.id)
            putExtra(EXTRA_ALARM_LABEL, alarm.label)
            putExtra(EXTRA_FADE_IN_SECONDS, alarm.fadeInSeconds)
            putExtra(EXTRA_REPEAT_DAYS_MASK, alarm.repeatDaysMask)
            putExtra(EXTRA_TARGET_SONG_ID, alarm.targetSongId)
            putExtra(EXTRA_TARGET_PLAYLIST_ID, alarm.targetPlaylistId)
        }
        return PendingIntent.getBroadcast(
            context,
            alarm.id.toInt(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun buildShowPendingIntent(context: Context, alarmId: Long): PendingIntent {
        val showIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_ALARM_ID, alarmId)
        }
        return PendingIntent.getActivity(
            context,
            SHOW_INTENT_REQUEST_OFFSET + alarmId.toInt(),
            showIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
