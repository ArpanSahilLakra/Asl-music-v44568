package com.mochyy.mochymusic.core.device

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * User-configurable Performance mode stored in DataStore (`PerformanceModeKey`).
 *
 * - [AUTO]: Enables lite mode automatically when [isLowEndDevice] returns true.
 * - [ON]: Forces lite mode on any device.
 * - [OFF]: Disables lite mode even on low-end hardware.
 */
enum class PerformanceMode {
    AUTO,
    ON,
    OFF,
}

private const val LOW_END_MAX_TOTAL_RAM_BYTES = 3L * 1024L * 1024L * 1024L
private const val LOW_END_MAX_MEMORY_CLASS_MB = 128
private const val LOW_END_MAX_LEGACY_CPU_CORES = 4

@Volatile
private var cachedIsLowEndDevice: Boolean? = null

/**
 * Detects constrained hardware (low-RAM / <= 3 GB total RAM / small heap / older Android 9-10
 * devices with <= 4 CPU cores). Result is computed once per process and cached with no Context leak.
 */
fun isLowEndDevice(context: Context): Boolean {
    cachedIsLowEndDevice?.let { return it }
    val appContext = context.applicationContext
    val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
    val lowRamFlag = am?.isLowRamDevice == true
    val lowMemoryClass = (am?.memoryClass ?: Int.MAX_VALUE) <= LOW_END_MAX_MEMORY_CLASS_MB

    val memInfo = ActivityManager.MemoryInfo()
    am?.getMemoryInfo(memInfo)
    val lowTotalRam = memInfo.totalMem in 1L..LOW_END_MAX_TOTAL_RAM_BYTES

    val legacyWeakCpu = Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q &&
        Runtime.getRuntime().availableProcessors() <= LOW_END_MAX_LEGACY_CPU_CORES

    val result = lowRamFlag || lowMemoryClass || lowTotalRam || legacyWeakCpu
    cachedIsLowEndDevice = result
    return result
}

/**
 * Central reactive controller for ASL Beats Lite Mode (low-end performance profile).
 *
 * Readable from both Compose (`LiteMode.isEnabled`) and non-UI components such as Coil,
 * ExoPlayer/MusicService, OkHttp, and RemoteConfigRepository (`LiteMode.isEnabledFlow` / `isEnabled`).
 */
object LiteMode {
    @Volatile
    var isLowEndHardware: Boolean = false
        private set

    @Volatile
    private var currentMode: PerformanceMode = PerformanceMode.AUTO

    private val _isEnabledFlow = MutableStateFlow(false)
    val isEnabledFlow: StateFlow<Boolean> = _isEnabledFlow.asStateFlow()

    /** Compose-observable lite mode state so UI reacts immediately to Settings changes. */
    var isEnabled by mutableStateOf(false)
        private set

    fun initialize(context: Context, mode: PerformanceMode = PerformanceMode.AUTO) {
        isLowEndHardware = isLowEndDevice(context)
        setMode(mode)
    }

    fun setMode(mode: PerformanceMode) {
        currentMode = mode
        val active = when (mode) {
            PerformanceMode.ON -> true
            PerformanceMode.OFF -> false
            PerformanceMode.AUTO -> isLowEndHardware
        }
        isEnabled = active
        _isEnabledFlow.value = active
    }

    fun currentMode(): PerformanceMode = currentMode

    fun isUnderMemoryPressure(context: Context): Boolean {
        val am = context.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return false
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        return info.lowMemory
    }
}
