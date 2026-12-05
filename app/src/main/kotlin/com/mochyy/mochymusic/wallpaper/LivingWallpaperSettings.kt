package com.mochyy.mochymusic.wallpaper

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Immutable
import androidx.datastore.preferences.core.edit
import com.mochyy.mochymusic.constants.LivingWallpaperActiveVibeJsonKey
import com.mochyy.mochymusic.constants.LivingWallpaperAmoledBlackKey
import com.mochyy.mochymusic.constants.LivingWallpaperAnimationSpeedKey
import com.mochyy.mochymusic.constants.LivingWallpaperAutoThemeKey
import com.mochyy.mochymusic.constants.LivingWallpaperBatterySaverKey
import com.mochyy.mochymusic.constants.LivingWallpaperBeatReactionKey
import com.mochyy.mochymusic.constants.LivingWallpaperBrightnessKey
import com.mochyy.mochymusic.constants.LivingWallpaperDynamicArtworkKey
import com.mochyy.mochymusic.constants.LivingWallpaperEnabledKey
import com.mochyy.mochymusic.constants.LivingWallpaperFixedThemeIdKey
import com.mochyy.mochymusic.constants.LivingWallpaperFollowSourceKey
import com.mochyy.mochymusic.constants.LivingWallpaperFpsLimitKey
import com.mochyy.mochymusic.constants.LivingWallpaperModeKey
import com.mochyy.mochymusic.constants.LivingWallpaperParticleIntensityKey
import com.mochyy.mochymusic.constants.LivingWallpaperReducedMotionKey
import com.mochyy.mochymusic.utils.dataStore
import com.mochyy.mochymusic.vibe.VibeProfile
import com.mochyy.mochymusic.vibe.VibeProfileParser
import com.mochyy.mochymusic.vibe.VibeVisualMapper
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

enum class LivingWallpaperMode(val title: String, val subtitle: String) {
    DREAM("Dream Mode", "Rain, clouds, slow gradients & atmospheric drift"),
    PULSE("Pulse Mode", "Reactive neon waves, bass pulses & spectrum arcs"),
    COSMOS("Cosmos Mode", "Stars, galaxy dust & floating cosmic motion"),
    AMBIENT("Ambient Mode", "Smooth minimal gradients with low battery draw"),
    ALBUM("Album Mode", "Live album artwork, dynamic palette & subtle parallax");

    companion object {
        fun fromRaw(raw: String?): LivingWallpaperMode =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: DREAM
    }
}

enum class WallpaperFollowSource(val title: String, val subtitle: String) {
    CURRENT_SONG("Current Song", "Adapts automatically whenever the playing track changes"),
    CURRENT_PLAYLIST("Current Playlist / Vibe", "Holds your active vibe or playlist visual theme"),
    FIXED_THEME("Fixed Theme", "Always uses your chosen theme regardless of playback");

    companion object {
        fun fromRaw(raw: String?): WallpaperFollowSource =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: CURRENT_SONG
    }
}

@Immutable
data class LivingWallpaperSettings(
    val enabled: Boolean = true,
    val mode: LivingWallpaperMode = LivingWallpaperMode.DREAM,
    val followSource: WallpaperFollowSource = WallpaperFollowSource.CURRENT_SONG,
    val fixedThemeId: String = "midnight_rain",
    val dynamicAlbumArtwork: Boolean = true,
    val beatReaction: Boolean = true,
    val particleIntensity: Float = 0.75f,
    val animationSpeed: Float = 1.0f,
    val brightness: Float = 0.85f,
    val amoledBlackMode: Boolean = true,
    val batterySaverMode: Boolean = false,
    val reducedMotion: Boolean = false,
    val fpsLimit: Int = 30,
    val autoThemeSelection: Boolean = true,
    val activeVibeJson: String = "",
) {
    val activeVibeProfile: VibeProfile?
        get() = activeVibeJson.takeIf { it.isNotBlank() }?.let { VibeProfileParser.parseJson(it) }

    fun effectiveFps(systemPowerSaveMode: Boolean = false): Int {
        val allowed = when (fpsLimit) {
            15, 24, 30, 60 -> fpsLimit
            else -> 30
        }
        val cappedByBattery = if (batterySaverMode || systemPowerSaveMode) minOf(allowed, 15) else allowed
        val cappedByMode = if (mode == LivingWallpaperMode.AMBIENT) minOf(cappedByBattery, 24) else cappedByBattery
        return if (reducedMotion) minOf(cappedByMode, 15) else cappedByMode
    }

    fun effectiveParticleMultiplier(systemPowerSaveMode: Boolean = false): Float {
        if (reducedMotion) return (particleIntensity * 0.25f).coerceIn(0f, 0.35f)
        if (batterySaverMode || systemPowerSaveMode) return (particleIntensity * 0.45f).coerceIn(0f, 0.55f)
        return particleIntensity.coerceIn(0f, 1f)
    }

    fun effectiveSpeedMultiplier(systemPowerSaveMode: Boolean = false): Float {
        if (reducedMotion) return (animationSpeed * 0.3f).coerceIn(0.15f, 0.45f)
        if (batterySaverMode || systemPowerSaveMode) return (animationSpeed * 0.6f).coerceIn(0.25f, 0.85f)
        return animationSpeed.coerceIn(0.25f, 2.0f)
    }

    companion object {
        val AllowedFpsOptions = listOf(15, 24, 30, 60)
        val Default = LivingWallpaperSettings()
    }
}

/**
 * Persists Living Lock Screen settings in DataStore and mirrors lightweight snapshots to
 * SharedPreferences + an app-scoped broadcast so [LivingWallpaperService] receives updates
 * immediately even if Android runs the wallpaper engine independently.
 */
@Singleton
class LivingWallpaperSettingsRepository @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    val settings: Flow<LivingWallpaperSettings> = context.dataStore.data.map { prefs ->
        LivingWallpaperSettings(
            enabled = prefs[LivingWallpaperEnabledKey] ?: true,
            mode = LivingWallpaperMode.fromRaw(prefs[LivingWallpaperModeKey]),
            followSource = WallpaperFollowSource.fromRaw(prefs[LivingWallpaperFollowSourceKey]),
            fixedThemeId = prefs[LivingWallpaperFixedThemeIdKey] ?: "midnight_rain",
            dynamicAlbumArtwork = prefs[LivingWallpaperDynamicArtworkKey] ?: true,
            beatReaction = prefs[LivingWallpaperBeatReactionKey] ?: true,
            particleIntensity = (prefs[LivingWallpaperParticleIntensityKey] ?: 0.75f).coerceIn(0f, 1f),
            animationSpeed = (prefs[LivingWallpaperAnimationSpeedKey] ?: 1.0f).coerceIn(0.25f, 2.0f),
            brightness = (prefs[LivingWallpaperBrightnessKey] ?: 0.85f).coerceIn(0.2f, 1.0f),
            amoledBlackMode = prefs[LivingWallpaperAmoledBlackKey] ?: true,
            batterySaverMode = prefs[LivingWallpaperBatterySaverKey] ?: false,
            reducedMotion = prefs[LivingWallpaperReducedMotionKey] ?: false,
            fpsLimit = prefs[LivingWallpaperFpsLimitKey] ?: 30,
            autoThemeSelection = prefs[LivingWallpaperAutoThemeKey] ?: true,
            activeVibeJson = prefs[LivingWallpaperActiveVibeJsonKey].orEmpty(),
        ).also { mirrorToPrefs(context, it) }
    }

    suspend fun update(transform: (LivingWallpaperSettings) -> LivingWallpaperSettings) {
        var latest = LivingWallpaperSettings.Default
        context.dataStore.edit { prefs ->
            val current = LivingWallpaperSettings(
                enabled = prefs[LivingWallpaperEnabledKey] ?: true,
                mode = LivingWallpaperMode.fromRaw(prefs[LivingWallpaperModeKey]),
                followSource = WallpaperFollowSource.fromRaw(prefs[LivingWallpaperFollowSourceKey]),
                fixedThemeId = prefs[LivingWallpaperFixedThemeIdKey] ?: "midnight_rain",
                dynamicAlbumArtwork = prefs[LivingWallpaperDynamicArtworkKey] ?: true,
                beatReaction = prefs[LivingWallpaperBeatReactionKey] ?: true,
                particleIntensity = (prefs[LivingWallpaperParticleIntensityKey] ?: 0.75f).coerceIn(0f, 1f),
                animationSpeed = (prefs[LivingWallpaperAnimationSpeedKey] ?: 1.0f).coerceIn(0.25f, 2.0f),
                brightness = (prefs[LivingWallpaperBrightnessKey] ?: 0.85f).coerceIn(0.2f, 1.0f),
                amoledBlackMode = prefs[LivingWallpaperAmoledBlackKey] ?: true,
                batterySaverMode = prefs[LivingWallpaperBatterySaverKey] ?: false,
                reducedMotion = prefs[LivingWallpaperReducedMotionKey] ?: false,
                fpsLimit = prefs[LivingWallpaperFpsLimitKey] ?: 30,
                autoThemeSelection = prefs[LivingWallpaperAutoThemeKey] ?: true,
                activeVibeJson = prefs[LivingWallpaperActiveVibeJsonKey].orEmpty(),
            )
            val next = transform(current)
            latest = next
            prefs[LivingWallpaperEnabledKey] = next.enabled
            prefs[LivingWallpaperModeKey] = next.mode.name
            prefs[LivingWallpaperFollowSourceKey] = next.followSource.name
            prefs[LivingWallpaperFixedThemeIdKey] = next.fixedThemeId
            prefs[LivingWallpaperDynamicArtworkKey] = next.dynamicAlbumArtwork
            prefs[LivingWallpaperBeatReactionKey] = next.beatReaction
            prefs[LivingWallpaperParticleIntensityKey] = next.particleIntensity.coerceIn(0f, 1f)
            prefs[LivingWallpaperAnimationSpeedKey] = next.animationSpeed.coerceIn(0.25f, 2.0f)
            prefs[LivingWallpaperBrightnessKey] = next.brightness.coerceIn(0.2f, 1.0f)
            prefs[LivingWallpaperAmoledBlackKey] = next.amoledBlackMode
            prefs[LivingWallpaperBatterySaverKey] = next.batterySaverMode
            prefs[LivingWallpaperReducedMotionKey] = next.reducedMotion
            prefs[LivingWallpaperFpsLimitKey] = next.fpsLimit
            prefs[LivingWallpaperAutoThemeKey] = next.autoThemeSelection
            prefs[LivingWallpaperActiveVibeJsonKey] = next.activeVibeJson
        }
        mirrorToPrefs(context, latest)
        notifyWallpaperSettingsChanged(context)
    }

    suspend fun applyVibeAsWallpaper(profile: VibeProfile) {
        val visual = VibeVisualMapper.mapToVisualTheme(profile)
        update { current ->
            current.copy(
                enabled = true,
                mode = visual.recommendedMode,
                followSource = WallpaperFollowSource.CURRENT_PLAYLIST,
                autoThemeSelection = true,
                activeVibeJson = profile.toJsonString(),
            )
        }
        MusicVisualStateBus.publishActiveVibe(context, profile)
    }

    suspend fun resetToDefaults() {
        update { LivingWallpaperSettings.Default }
    }

    companion object {
        private const val PREFS_NAME = "asl_living_wallpaper_mirror"
        const val ACTION_SETTINGS_UPDATED = "com.mochyy.mochymusic.ACTION_LIVING_WALLPAPER_SETTINGS"

        fun mirrorToPrefs(context: Context, s: LivingWallpaperSettings) {
            runCatching {
                context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                    .putBoolean("enabled", s.enabled)
                    .putString("mode", s.mode.name)
                    .putString("followSource", s.followSource.name)
                    .putString("fixedThemeId", s.fixedThemeId)
                    .putBoolean("dynamicAlbumArtwork", s.dynamicAlbumArtwork)
                    .putBoolean("beatReaction", s.beatReaction)
                    .putFloat("particleIntensity", s.particleIntensity)
                    .putFloat("animationSpeed", s.animationSpeed)
                    .putFloat("brightness", s.brightness)
                    .putBoolean("amoledBlackMode", s.amoledBlackMode)
                    .putBoolean("batterySaverMode", s.batterySaverMode)
                    .putBoolean("reducedMotion", s.reducedMotion)
                    .putInt("fpsLimit", s.fpsLimit)
                    .putBoolean("autoThemeSelection", s.autoThemeSelection)
                    .putString("activeVibeJson", s.activeVibeJson)
                    .apply()
            }
        }

        fun readMirroredSync(context: Context): LivingWallpaperSettings {
            return runCatching {
                val p = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                LivingWallpaperSettings(
                    enabled = p.getBoolean("enabled", true),
                    mode = LivingWallpaperMode.fromRaw(p.getString("mode", LivingWallpaperMode.DREAM.name)),
                    followSource = WallpaperFollowSource.fromRaw(p.getString("followSource", WallpaperFollowSource.CURRENT_SONG.name)),
                    fixedThemeId = p.getString("fixedThemeId", "midnight_rain") ?: "midnight_rain",
                    dynamicAlbumArtwork = p.getBoolean("dynamicAlbumArtwork", true),
                    beatReaction = p.getBoolean("beatReaction", true),
                    particleIntensity = p.getFloat("particleIntensity", 0.75f).coerceIn(0f, 1f),
                    animationSpeed = p.getFloat("animationSpeed", 1.0f).coerceIn(0.25f, 2.0f),
                    brightness = p.getFloat("brightness", 0.85f).coerceIn(0.2f, 1.0f),
                    amoledBlackMode = p.getBoolean("amoledBlackMode", true),
                    batterySaverMode = p.getBoolean("batterySaverMode", false),
                    reducedMotion = p.getBoolean("reducedMotion", false),
                    fpsLimit = p.getInt("fpsLimit", 30),
                    autoThemeSelection = p.getBoolean("autoThemeSelection", true),
                    activeVibeJson = p.getString("activeVibeJson", "").orEmpty(),
                )
            }.getOrDefault(LivingWallpaperSettings.Default)
        }

        private fun notifyWallpaperSettingsChanged(context: Context) {
            runCatching {
                val intent = Intent(ACTION_SETTINGS_UPDATED).setPackage(context.packageName)
                context.sendBroadcast(intent)
            }
        }
    }
}
