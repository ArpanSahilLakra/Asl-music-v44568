package com.mochyy.mochymusic.viewmodels

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mochyy.mochymusic.wallpaper.LivingWallpaperMode
import com.mochyy.mochymusic.wallpaper.LivingWallpaperService
import com.mochyy.mochymusic.wallpaper.LivingWallpaperSettings
import com.mochyy.mochymusic.wallpaper.LivingWallpaperSettingsRepository
import com.mochyy.mochymusic.wallpaper.MusicVisualState
import com.mochyy.mochymusic.wallpaper.MusicVisualStateBus
import com.mochyy.mochymusic.wallpaper.WallpaperFollowSource
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class LivingWallpaperViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsRepository: LivingWallpaperSettingsRepository,
) : ViewModel() {

    val settings: StateFlow<LivingWallpaperSettings> = settingsRepository.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LivingWallpaperSettings.Default)

    val visualState: StateFlow<MusicVisualState> = MusicVisualStateBus.state

    private val _isWallpaperActive = MutableStateFlow(LivingWallpaperService.isCurrentlyActiveWallpaper(context))
    val isWallpaperActive: StateFlow<Boolean> = _isWallpaperActive.asStateFlow()

    fun refreshWallpaperActiveStatus() {
        _isWallpaperActive.value = LivingWallpaperService.isCurrentlyActiveWallpaper(context)
    }

    fun setEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.update { it.copy(enabled = enabled) } }
    }

    fun setMode(mode: LivingWallpaperMode) {
        viewModelScope.launch { settingsRepository.update { it.copy(mode = mode) } }
    }

    fun setFollowSource(source: WallpaperFollowSource) {
        viewModelScope.launch { settingsRepository.update { it.copy(followSource = source) } }
    }

    fun setFixedTheme(themeId: String) {
        viewModelScope.launch {
            settingsRepository.update {
                it.copy(
                    fixedThemeId = themeId,
                    followSource = WallpaperFollowSource.FIXED_THEME,
                )
            }
        }
    }

    fun setDynamicAlbumArtwork(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.update { it.copy(dynamicAlbumArtwork = enabled) } }
    }

    fun setBeatReaction(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.update { it.copy(beatReaction = enabled) } }
    }

    fun setParticleIntensity(value: Float) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(particleIntensity = value.coerceIn(0f, 1f)) }
        }
    }

    fun setAnimationSpeed(value: Float) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(animationSpeed = value.coerceIn(0.25f, 2.0f)) }
        }
    }

    fun setBrightness(value: Float) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(brightness = value.coerceIn(0.2f, 1.0f)) }
        }
    }

    fun setAmoledBlackMode(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.update { it.copy(amoledBlackMode = enabled) } }
    }

    fun setBatterySaverMode(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.update { it.copy(batterySaverMode = enabled) } }
    }

    fun setReducedMotion(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.update { it.copy(reducedMotion = enabled) } }
    }

    fun setFpsLimit(fps: Int) {
        val validFps = if (fps in LivingWallpaperSettings.AllowedFpsOptions) fps else 30
        viewModelScope.launch { settingsRepository.update { it.copy(fpsLimit = validFps) } }
    }

    fun setAutoThemeSelection(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.update { it.copy(autoThemeSelection = enabled) } }
    }

    fun resetSettings() {
        viewModelScope.launch { settingsRepository.resetToDefaults() }
    }
}
