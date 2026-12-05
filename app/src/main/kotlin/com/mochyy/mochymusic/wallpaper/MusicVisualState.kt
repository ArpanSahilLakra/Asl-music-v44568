package com.mochyy.mochymusic.wallpaper

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.toArgb
import com.mochyy.mochymusic.ui.player.LivingArtworkPalette
import com.mochyy.mochymusic.vibe.VibeProfile
import com.mochyy.mochymusic.vibe.VibeProfileParser
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicInteger

/**
 * Shared visual-state snapshot consumed by both the existing player visualizer layer
 * and the Living Lock Screen WallpaperService without duplicating ExoPlayer or audio capture.
 */
@Immutable
data class MusicVisualState(
    val songId: String? = null,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val playlistTitle: String = "",
    val artworkUrl: String? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val bassEnergy: Float = 0f,
    val midEnergy: Float = 0f,
    val trebleEnergy: Float = 0f,
    val beatImpulse: Float = 0f,
    val spectrumSummary: List<Float> = emptyList(),
    val hasRealAudioSpectrum: Boolean = false,
    val palettePrimaryArgb: Int = LivingArtworkPalette.Default.primary.toArgb(),
    val paletteSecondaryArgb: Int = LivingArtworkPalette.Default.secondary.toArgb(),
    val paletteBassGlowArgb: Int = LivingArtworkPalette.Default.bassGlow.toArgb(),
    val paletteParticleArgb: Int = LivingArtworkPalette.Default.particleTint.toArgb(),
    val paletteSurfaceArgb: Int = LivingArtworkPalette.Default.deepOledSurface.toArgb(),
    val activeVibeProfile: VibeProfile? = null,
    val updatedAtMs: Long = 0L,
) {
    companion object {
        val Idle = MusicVisualState()
    }
}

/**
 * Lightweight, lifecycle-aware & process-safe communication hub between [MusicService],
 * Find This Vibe, existing visualizers, and [LivingWallpaperService].
 *
 * - In-process consumers collect [state] directly with zero serialization overhead.
 * - Cross-process / cold-start consumers receive throttled package-scoped broadcasts
 *   plus a persisted SharedPreferences snapshot of track metadata, palette, and active VibeProfile.
 * - Tracks visible wallpaper consumers via [registerVisualConsumer] / [unregisterVisualConsumer]
 *   so [MusicService] never runs unnecessary background spectrum loops when nothing is visible.
 */
object MusicVisualStateBus {
    const val ACTION_VISUAL_STATE_UPDATED = "com.mochyy.mochymusic.ACTION_MUSIC_VISUAL_STATE"
    private const val PREFS_NAME = "asl_music_visual_state_snapshot"

    private val _state = MutableStateFlow(MusicVisualState.Idle)
    val state: StateFlow<MusicVisualState> = _state.asStateFlow()

    private val visibleConsumers = AtomicInteger(0)
    @Volatile
    private var lastBroadcastMs: Long = 0L
    @Volatile
    private var lastPersistedSongKey: String? = null

    fun hasActiveConsumers(): Boolean = visibleConsumers.get() > 0

    fun registerVisualConsumer(): Int = visibleConsumers.incrementAndGet()

    fun unregisterVisualConsumer(): Int {
        while (true) {
            val current = visibleConsumers.get()
            if (current <= 0) return 0
            if (visibleConsumers.compareAndSet(current, current - 1)) {
                return current - 1
            }
        }
    }

    fun resetConsumersForTest() {
        visibleConsumers.set(0)
        _state.value = MusicVisualState.Idle
        lastBroadcastMs = 0L
        lastPersistedSongKey = null
    }

    fun publishPlaybackFrame(
        context: Context?,
        songId: String?,
        title: String,
        artist: String,
        album: String,
        playlistTitle: String = _state.value.playlistTitle,
        artworkUrl: String?,
        isPlaying: Boolean,
        positionMs: Long,
        durationMs: Long,
        bassEnergy: Float,
        midEnergy: Float,
        trebleEnergy: Float,
        beatImpulse: Float,
        spectrumBins: List<Float>,
        hasRealAudioSpectrum: Boolean,
        palette: LivingArtworkPalette,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val currentVibe = _state.value.activeVibeProfile
        val next = MusicVisualState(
            songId = songId,
            title = title,
            artist = artist,
            album = album,
            playlistTitle = playlistTitle,
            artworkUrl = artworkUrl,
            isPlaying = isPlaying,
            positionMs = positionMs.coerceAtLeast(0L),
            durationMs = durationMs.coerceAtLeast(0L),
            bassEnergy = bassEnergy.coerceIn(0f, 1f),
            midEnergy = midEnergy.coerceIn(0f, 1f),
            trebleEnergy = trebleEnergy.coerceIn(0f, 1f),
            beatImpulse = beatImpulse.coerceIn(0f, 1f),
            spectrumSummary = spectrumBins,
            hasRealAudioSpectrum = hasRealAudioSpectrum,
            palettePrimaryArgb = palette.primary.toArgb(),
            paletteSecondaryArgb = palette.secondary.toArgb(),
            paletteBassGlowArgb = palette.bassGlow.toArgb(),
            paletteParticleArgb = palette.particleTint.toArgb(),
            paletteSurfaceArgb = palette.deepOledSurface.toArgb(),
            activeVibeProfile = currentVibe,
            updatedAtMs = nowMs,
        )
        _state.value = next

        if (context == null) return

        val songKey = "$songId|$isPlaying|$artworkUrl|${next.palettePrimaryArgb}"
        val metadataChanged = songKey != lastPersistedSongKey
        if (metadataChanged) {
            lastPersistedSongKey = songKey
            persistSnapshot(context, next)
        }

        // Throttle IPC broadcasts so they never overwhelm Binder or wake idle processes
        if (metadataChanged || (hasActiveConsumers() && nowMs - lastBroadcastMs >= 80L)) {
            lastBroadcastMs = nowMs
            sendSnapshotBroadcast(context, next)
        }
    }

    fun publishActiveVibe(
        context: Context?,
        profile: VibeProfile?,
        playlistTitle: String? = null,
    ) {
        val current = _state.value
        val next = current.copy(
            activeVibeProfile = profile,
            playlistTitle = playlistTitle ?: profile?.vibeName ?: current.playlistTitle,
            updatedAtMs = System.currentTimeMillis(),
        )
        _state.value = next
        if (context != null) {
            persistSnapshot(context, next)
            sendSnapshotBroadcast(context, next)
        }
    }

    fun readPersistedSnapshot(context: Context): MusicVisualState {
        return runCatching {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val vibeJson = prefs.getString("activeVibeJson", "").orEmpty()
            val vibe = vibeJson.takeIf { it.isNotBlank() }?.let { VibeProfileParser.parseJson(it) }
            MusicVisualState(
                songId = prefs.getString("songId", null),
                title = prefs.getString("title", "").orEmpty(),
                artist = prefs.getString("artist", "").orEmpty(),
                album = prefs.getString("album", "").orEmpty(),
                playlistTitle = prefs.getString("playlistTitle", "").orEmpty(),
                artworkUrl = prefs.getString("artworkUrl", null),
                isPlaying = prefs.getBoolean("isPlaying", false),
                positionMs = prefs.getLong("positionMs", 0L),
                durationMs = prefs.getLong("durationMs", 0L),
                bassEnergy = prefs.getFloat("bassEnergy", 0f),
                midEnergy = prefs.getFloat("midEnergy", 0f),
                trebleEnergy = prefs.getFloat("trebleEnergy", 0f),
                beatImpulse = prefs.getFloat("beatImpulse", 0f),
                hasRealAudioSpectrum = prefs.getBoolean("hasRealAudioSpectrum", false),
                palettePrimaryArgb = prefs.getInt("palettePrimaryArgb", LivingArtworkPalette.Default.primary.toArgb()),
                paletteSecondaryArgb = prefs.getInt("paletteSecondaryArgb", LivingArtworkPalette.Default.secondary.toArgb()),
                paletteBassGlowArgb = prefs.getInt("paletteBassGlowArgb", LivingArtworkPalette.Default.bassGlow.toArgb()),
                paletteParticleArgb = prefs.getInt("paletteParticleArgb", LivingArtworkPalette.Default.particleTint.toArgb()),
                paletteSurfaceArgb = prefs.getInt("paletteSurfaceArgb", LivingArtworkPalette.Default.deepOledSurface.toArgb()),
                activeVibeProfile = vibe,
                updatedAtMs = prefs.getLong("updatedAtMs", 0L),
            )
        }.getOrDefault(MusicVisualState.Idle)
    }

    fun decodeBroadcastIntent(intent: Intent, fallback: MusicVisualState): MusicVisualState {
        val vibeJson = intent.getStringExtra("activeVibeJson").orEmpty()
        val parsedVibe = vibeJson.takeIf { it.isNotBlank() }?.let { VibeProfileParser.parseJson(it) }
            ?: fallback.activeVibeProfile
        val bins = intent.getFloatArrayExtra("spectrumBins")?.toList() ?: fallback.spectrumSummary
        return MusicVisualState(
            songId = intent.getStringExtra("songId"),
            title = intent.getStringExtra("title").orEmpty(),
            artist = intent.getStringExtra("artist").orEmpty(),
            album = intent.getStringExtra("album").orEmpty(),
            playlistTitle = intent.getStringExtra("playlistTitle").orEmpty(),
            artworkUrl = intent.getStringExtra("artworkUrl"),
            isPlaying = intent.getBooleanExtra("isPlaying", false),
            positionMs = intent.getLongExtra("positionMs", 0L),
            durationMs = intent.getLongExtra("durationMs", 0L),
            bassEnergy = intent.getFloatExtra("bassEnergy", 0f),
            midEnergy = intent.getFloatExtra("midEnergy", 0f),
            trebleEnergy = intent.getFloatExtra("trebleEnergy", 0f),
            beatImpulse = intent.getFloatExtra("beatImpulse", 0f),
            spectrumSummary = bins,
            hasRealAudioSpectrum = intent.getBooleanExtra("hasRealAudioSpectrum", false),
            palettePrimaryArgb = intent.getIntExtra("palettePrimaryArgb", fallback.palettePrimaryArgb),
            paletteSecondaryArgb = intent.getIntExtra("paletteSecondaryArgb", fallback.paletteSecondaryArgb),
            paletteBassGlowArgb = intent.getIntExtra("paletteBassGlowArgb", fallback.paletteBassGlowArgb),
            paletteParticleArgb = intent.getIntExtra("paletteParticleArgb", fallback.paletteParticleArgb),
            paletteSurfaceArgb = intent.getIntExtra("paletteSurfaceArgb", fallback.paletteSurfaceArgb),
            activeVibeProfile = parsedVibe,
            updatedAtMs = intent.getLongExtra("updatedAtMs", System.currentTimeMillis()),
        )
    }

    private fun persistSnapshot(context: Context, snapshot: MusicVisualState) {
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putString("songId", snapshot.songId)
                .putString("title", snapshot.title)
                .putString("artist", snapshot.artist)
                .putString("album", snapshot.album)
                .putString("playlistTitle", snapshot.playlistTitle)
                .putString("artworkUrl", snapshot.artworkUrl)
                .putBoolean("isPlaying", snapshot.isPlaying)
                .putLong("positionMs", snapshot.positionMs)
                .putLong("durationMs", snapshot.durationMs)
                .putFloat("bassEnergy", snapshot.bassEnergy)
                .putFloat("midEnergy", snapshot.midEnergy)
                .putFloat("trebleEnergy", snapshot.trebleEnergy)
                .putFloat("beatImpulse", snapshot.beatImpulse)
                .putBoolean("hasRealAudioSpectrum", snapshot.hasRealAudioSpectrum)
                .putInt("palettePrimaryArgb", snapshot.palettePrimaryArgb)
                .putInt("paletteSecondaryArgb", snapshot.paletteSecondaryArgb)
                .putInt("paletteBassGlowArgb", snapshot.paletteBassGlowArgb)
                .putInt("paletteParticleArgb", snapshot.paletteParticleArgb)
                .putInt("paletteSurfaceArgb", snapshot.paletteSurfaceArgb)
                .putString("activeVibeJson", snapshot.activeVibeProfile?.toJsonString().orEmpty())
                .putLong("updatedAtMs", snapshot.updatedAtMs)
                .apply()
        }
    }

    private fun sendSnapshotBroadcast(context: Context, snapshot: MusicVisualState) {
        runCatching {
            val intent = Intent(ACTION_VISUAL_STATE_UPDATED)
                .setPackage(context.packageName)
                .putExtra("songId", snapshot.songId)
                .putExtra("title", snapshot.title)
                .putExtra("artist", snapshot.artist)
                .putExtra("album", snapshot.album)
                .putExtra("playlistTitle", snapshot.playlistTitle)
                .putExtra("artworkUrl", snapshot.artworkUrl)
                .putExtra("isPlaying", snapshot.isPlaying)
                .putExtra("positionMs", snapshot.positionMs)
                .putExtra("durationMs", snapshot.durationMs)
                .putExtra("bassEnergy", snapshot.bassEnergy)
                .putExtra("midEnergy", snapshot.midEnergy)
                .putExtra("trebleEnergy", snapshot.trebleEnergy)
                .putExtra("beatImpulse", snapshot.beatImpulse)
                .putExtra("spectrumBins", snapshot.spectrumSummary.toFloatArray())
                .putExtra("hasRealAudioSpectrum", snapshot.hasRealAudioSpectrum)
                .putExtra("palettePrimaryArgb", snapshot.palettePrimaryArgb)
                .putExtra("paletteSecondaryArgb", snapshot.paletteSecondaryArgb)
                .putExtra("paletteBassGlowArgb", snapshot.paletteBassGlowArgb)
                .putExtra("paletteParticleArgb", snapshot.paletteParticleArgb)
                .putExtra("paletteSurfaceArgb", snapshot.paletteSurfaceArgb)
                .putExtra("activeVibeJson", snapshot.activeVibeProfile?.toJsonString().orEmpty())
                .putExtra("updatedAtMs", snapshot.updatedAtMs)
            context.sendBroadcast(intent)
        }
    }
}
