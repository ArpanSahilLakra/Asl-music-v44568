package com.mochyy.mochymusic.viewmodels

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mochyy.mochymusic.alarm.MusicAlarmScheduler
import com.mochyy.mochymusic.db.MusicDatabase
import com.mochyy.mochymusic.db.entities.MusicAlarmEntity
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class MusicAlarmViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val database: MusicDatabase,
) : ViewModel() {

    val alarms: StateFlow<List<MusicAlarmEntity>> = database.aiStudioDao
        .observeMusicAlarms()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    private val _canScheduleExactAlarms = MutableStateFlow(MusicAlarmScheduler.canScheduleExactAlarms(appContext))
    val canScheduleExactAlarms: StateFlow<Boolean> = _canScheduleExactAlarms.asStateFlow()

    private val _hasInexactScheduledAlarm = MutableStateFlow(false)
    val hasInexactScheduledAlarm: StateFlow<Boolean> = _hasInexactScheduledAlarm.asStateFlow()

    fun refreshExactAlarmPermission() {
        val exactAllowed = MusicAlarmScheduler.canScheduleExactAlarms(appContext)
        val wasDenied = !_canScheduleExactAlarms.value
        _canScheduleExactAlarms.value = exactAllowed
        if (exactAllowed) {
            _hasInexactScheduledAlarm.value = false
            if (wasDenied) {
                viewModelScope.launch(Dispatchers.IO) {
                    MusicAlarmScheduler.rescheduleAllEnabled(appContext, database)
                }
            }
        }
    }

    fun addAlarm(
        label: String,
        hour: Int,
        minute: Int,
        repeatDaysMask: Int,
        fadeInSeconds: Int,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val entity = MusicAlarmEntity(
                label = label.trim().ifBlank { "Morning Mix" },
                hour = hour.coerceIn(0, 23),
                minute = minute.coerceIn(0, 59),
                enabled = true,
                repeatDaysMask = repeatDaysMask,
                fadeInSeconds = fadeInSeconds.coerceIn(5, 60),
            )
            val insertedId = database.aiStudioDao.insertMusicAlarm(entity)
            val result = MusicAlarmScheduler.schedule(appContext, entity.copy(id = insertedId))
            _canScheduleExactAlarms.value = MusicAlarmScheduler.canScheduleExactAlarms(appContext)
            if (result.scheduled && !result.isExact) {
                _hasInexactScheduledAlarm.value = true
            } else if (result.isExact) {
                _hasInexactScheduledAlarm.value = false
            }
        }
    }

    fun toggleAlarm(alarm: MusicAlarmEntity, enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            val updated = alarm.copy(enabled = enabled)
            database.aiStudioDao.updateMusicAlarm(updated)
            if (enabled) {
                val result = MusicAlarmScheduler.schedule(appContext, updated)
                _canScheduleExactAlarms.value = MusicAlarmScheduler.canScheduleExactAlarms(appContext)
                if (result.scheduled && !result.isExact) {
                    _hasInexactScheduledAlarm.value = true
                }
            } else {
                MusicAlarmScheduler.cancel(appContext, updated.id)
            }
        }
    }

    fun deleteAlarm(alarm: MusicAlarmEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            MusicAlarmScheduler.cancel(appContext, alarm.id)
            database.aiStudioDao.deleteMusicAlarm(alarm.id)
        }
    }
}
