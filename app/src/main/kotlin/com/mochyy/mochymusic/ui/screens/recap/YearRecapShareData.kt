// YearRecapShareData.kt
//
// Pure data mapping and personalized storyboard planning for the Year Recap Share Card
// and on-device MP4 Recap Video. Reuses ListeningStats from RecapRepository directly —
// zero duplicate stats storage and zero Android framework dependencies so unit tests stay fast.

package com.mochyy.mochymusic.ui.screens.recap

import kotlin.math.abs
import kotlin.math.roundToInt

const val YearRecapEmptyMessage = "Abhi stats ban rahe hain, kuch gaane suno pehle!"
const val YearRecapHeading = "Mera ASL Beats Year"
const val YearRecapFooterDomain = "arpansahillakra.github.io"
const val YearRecapBrandName = "ASL Beats"

data class YearRecapSongItem(
    val rank: Int,
    val id: String,
    val title: String,
    val artistName: String,
    val thumbnailUrl: String?,
    val plays: Int,
    val playTimeMs: Long,
)

enum class RecapListenerArchetype(
    val badgeTitle: String,
    val hinglishTagline: String,
) {
    NIGHT_OWL(
        badgeTitle = "Night Owl",
        hinglishTagline = "Raat ke sannate mein music tera saathi",
    ),
    MORNING_RISER(
        badgeTitle = "Morning Vibe",
        hinglishTagline = "Subah ki shuruaat teri beats ke saath",
    ),
    AFTERNOON_GROOVER(
        badgeTitle = "Daytime Groover",
        hinglishTagline = "Din bhar energy high rahi",
    ),
    EVENING_VIBER(
        badgeTitle = "Evening Chill",
        hinglishTagline = "Shaam ka sukoon, bas headphones on",
    ),
    SUPERFAN(
        badgeTitle = "True Superfan",
        hinglishTagline = "Ek artist ne tera poora saal rule kiya",
    ),
    EXPLORER(
        badgeTitle = "Music Explorer",
        hinglishTagline = "Har mood ke liye alag awaaz dhoondi",
    ),
}

enum class RecapVideoSceneType {
    INTRO_TIME,
    TOP_SONGS,
    TOP_ARTIST,
    PLAYLIST_SPOTLIGHT,
    TIME_OF_DAY,
    OUTRO,
}

data class RecapVideoScene(
    val type: RecapVideoSceneType,
    val durationMs: Long,
)

data class YearRecapSharePalette(
    val primaryArgb: Int,
    val secondaryArgb: Int,
    val accentArgb: Int,
    val backgroundTopArgb: Int,
    val backgroundBottomArgb: Int,
)

data class RecapVideoPlan(
    val scenes: List<RecapVideoScene>,
    val totalDurationMs: Long,
    val palette: YearRecapSharePalette,
    val archetype: RecapListenerArchetype,
    val highlightLabel: String,
)

data class YearRecapCardData(
    val year: Int,
    val heading: String,
    val totalMs: Long,
    val formattedListeningTime: String,
    val totalHours: Long,
    val totalMinutesRemainder: Long,
    val topSongs: List<YearRecapSongItem>,
    val topArtistName: String,
    val topArtistThumbnailUrl: String?,
    val topArtistPlays: Int,
    val topArtistPlayTimeMs: Long,
    val topArtistShare: Float,
    val totalSongsPlayed: Int,
    val totalPlays: Int,
    val artistCount: Int,
    val mostPlayedPlaylist: String?,
    val mostPlayedPlaylistCoverUrl: String?,
    val peakHour: Int,
    val peakHourLabel: String,
    val peakTimeOfDayHinglish: String,
    val archetype: RecapListenerArchetype,
    val footerDomain: String,
)

sealed interface YearRecapShareState {
    data object Loading : YearRecapShareState
    data class Empty(val message: String = YearRecapEmptyMessage) : YearRecapShareState
    data class Ready(val data: YearRecapCardData) : YearRecapShareState
}

/**
 * Formats listening duration for share cards in clean hours/minutes style.
 * Examples: "14h 05m", "0h 42m", "2h 00m".
 */
fun formatYearListeningTime(ms: Long): String {
    val safeMinutes = (ms / 60_000L).coerceAtLeast(0L)
    val hours = safeMinutes / 60L
    val mins = safeMinutes % 60L
    return "${hours}h ${mins.toString().padStart(2, '0')}m"
}

/** Converts 24-hour index (0..23) into readable 12-hour clock label like "11 PM". */
fun formatPeakHourLabel(hour: Int): String {
    val h = ((hour % 24) + 24) % 24
    return when (h) {
        0 -> "12 AM"
        in 1..11 -> "$h AM"
        12 -> "12 PM"
        else -> "${h - 12} PM"
    }
}

fun timeOfDayHinglishLabel(hour: Int): String = when (((hour % 24) + 24) % 24) {
    in 5..11 -> "Subah ka time"
    in 12..16 -> "Dopahar ka vibe"
    in 17..21 -> "Shaam ka sukoon"
    else -> "Late night vibes"
}

/**
 * Pure mapper from existing [ListeningStats] into share-card state.
 * Returns [YearRecapShareState.Empty] with the required Hinglish copy whenever stats have no plays.
 */
fun mapListeningStatsToShareData(
    stats: ListeningStats,
    mostPlayedPlaylist: String? = null,
    mostPlayedPlaylistCoverUrl: String? = null,
): YearRecapShareState {
    if (stats.isEmpty || stats.plays <= 0 || stats.topSongs.isEmpty()) {
        return YearRecapShareState.Empty(YearRecapEmptyMessage)
    }

    val top3 = stats.topSongs.take(3).mapIndexed { index, song ->
        YearRecapSongItem(
            rank = index + 1,
            id = song.id,
            title = song.title.ifBlank { "Untitled track" },
            artistName = song.artistName.ifBlank { "Unknown artist" },
            thumbnailUrl = song.thumbnailUrl?.takeIf { it.isNotBlank() },
            plays = song.plays.coerceAtLeast(0),
            playTimeMs = song.playTimeMs.coerceAtLeast(0L),
        )
    }

    val topArtist = stats.topArtists.firstOrNull()
    val topArtistName = topArtist?.name?.takeIf { it.isNotBlank() }
        ?: top3.first().artistName
    val topArtistPlayTime = topArtist?.playTimeMs?.coerceAtLeast(0L) ?: 0L
    val topArtistShare = if (stats.totalMs > 0L) {
        (topArtistPlayTime.toFloat() / stats.totalMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    val peakHour = stats.hourMs.indices
        .maxByOrNull { stats.hourMs[it] }
        ?.takeIf { stats.hourMs.getOrElse(it) { 0L } > 0L }
        ?: 21

    val archetype = classifyListenerArchetype(
        peakHour = peakHour,
        topArtistShare = topArtistShare,
        artistCount = stats.artistCount,
        songCount = stats.songCount,
    )

    val safeMinutes = (stats.totalMs / 60_000L).coerceAtLeast(0L)
    val cleanPlaylist = mostPlayedPlaylist?.trim()?.takeIf { it.isNotEmpty() }

    return YearRecapShareState.Ready(
        YearRecapCardData(
            year = stats.range.year,
            heading = YearRecapHeading,
            totalMs = stats.totalMs.coerceAtLeast(0L),
            formattedListeningTime = formatYearListeningTime(stats.totalMs),
            totalHours = safeMinutes / 60L,
            totalMinutesRemainder = safeMinutes % 60L,
            topSongs = top3,
            topArtistName = topArtistName,
            topArtistThumbnailUrl = topArtist?.thumbnailUrl?.takeIf { it.isNotBlank() },
            topArtistPlays = topArtist?.plays?.coerceAtLeast(0) ?: 0,
            topArtistPlayTimeMs = topArtistPlayTime,
            topArtistShare = topArtistShare,
            totalSongsPlayed = stats.songCount.coerceAtLeast(top3.size),
            totalPlays = stats.plays.coerceAtLeast(0),
            artistCount = stats.artistCount.coerceAtLeast(1),
            mostPlayedPlaylist = cleanPlaylist,
            mostPlayedPlaylistCoverUrl = mostPlayedPlaylistCoverUrl?.takeIf { it.isNotBlank() },
            peakHour = peakHour,
            peakHourLabel = formatPeakHourLabel(peakHour),
            peakTimeOfDayHinglish = timeOfDayHinglishLabel(peakHour),
            archetype = archetype,
            footerDomain = YearRecapFooterDomain,
        ),
    )
}

internal fun classifyListenerArchetype(
    peakHour: Int,
    topArtistShare: Float,
    artistCount: Int,
    songCount: Int,
): RecapListenerArchetype = when {
    topArtistShare >= 0.40f && artistCount >= 2 -> RecapListenerArchetype.SUPERFAN
    peakHour in 22..23 || peakHour in 0..4 -> RecapListenerArchetype.NIGHT_OWL
    peakHour in 5..11 -> RecapListenerArchetype.MORNING_RISER
    artistCount >= 12 && songCount >= 25 && topArtistShare < 0.18f -> RecapListenerArchetype.EXPLORER
    peakHour in 12..16 -> RecapListenerArchetype.AFTERNOON_GROOVER
    else -> RecapListenerArchetype.EVENING_VIBER
}

/**
 * Generates a data-driven storyboard (scene order, durations, colors, highlight copy)
 * tailored to the listener's real habits. Always lands between 15 and 22 seconds.
 */
fun buildPersonalizedVideoPlan(
    data: YearRecapCardData,
    extractedColors: List<Int> = emptyList(),
): RecapVideoPlan {
    val hasPlaylist = !data.mostPlayedPlaylist.isNullOrBlank()
    val scenes = mutableListOf<RecapVideoScene>()

    scenes += RecapVideoScene(RecapVideoSceneType.INTRO_TIME, 3_200L)

    when (data.archetype) {
        RecapListenerArchetype.SUPERFAN -> {
            // Superfans see their #1 artist first before the top 3 songs countdown.
            scenes += RecapVideoScene(RecapVideoSceneType.TOP_ARTIST, 3_400L)
            scenes += RecapVideoScene(RecapVideoSceneType.TOP_SONGS, 4_200L)
            if (hasPlaylist) {
                scenes += RecapVideoScene(RecapVideoSceneType.PLAYLIST_SPOTLIGHT, 2_600L)
            }
            scenes += RecapVideoScene(RecapVideoSceneType.TIME_OF_DAY, 2_600L)
        }

        RecapListenerArchetype.NIGHT_OWL,
        RecapListenerArchetype.MORNING_RISER,
        -> {
            // Time-of-day listeners get their listening mood spotlighted early.
            scenes += RecapVideoScene(RecapVideoSceneType.TIME_OF_DAY, 2_800L)
            scenes += RecapVideoScene(RecapVideoSceneType.TOP_SONGS, 4_400L)
            scenes += RecapVideoScene(RecapVideoSceneType.TOP_ARTIST, 3_000L)
            if (hasPlaylist) {
                scenes += RecapVideoScene(RecapVideoSceneType.PLAYLIST_SPOTLIGHT, 2_600L)
            }
        }

        RecapListenerArchetype.EXPLORER,
        RecapListenerArchetype.AFTERNOON_GROOVER,
        RecapListenerArchetype.EVENING_VIBER,
        -> {
            scenes += RecapVideoScene(RecapVideoSceneType.TOP_SONGS, 4_400L)
            scenes += RecapVideoScene(RecapVideoSceneType.TOP_ARTIST, 3_000L)
            if (hasPlaylist) {
                scenes += RecapVideoScene(RecapVideoSceneType.PLAYLIST_SPOTLIGHT, 2_800L)
            }
            scenes += RecapVideoScene(RecapVideoSceneType.TIME_OF_DAY, 2_800L)
        }
    }

    scenes += RecapVideoScene(RecapVideoSceneType.OUTRO, 2_800L)

    val palette = buildHarmonizedPalette(data.archetype, extractedColors)
    val highlightLabel = when (data.archetype) {
        RecapListenerArchetype.SUPERFAN ->
            "${(data.topArtistShare * 100f).roundToInt()}% listening ${data.topArtistName} ke naam"
        RecapListenerArchetype.NIGHT_OWL ->
            "Peak hour: ${data.peakHourLabel} · Late night session"
        RecapListenerArchetype.MORNING_RISER ->
            "Peak hour: ${data.peakHourLabel} · Fresh morning start"
        RecapListenerArchetype.EXPLORER ->
            "${data.artistCount} alag artists explore kiye"
        RecapListenerArchetype.AFTERNOON_GROOVER ->
            "Peak hour: ${data.peakHourLabel} · Daytime beats"
        RecapListenerArchetype.EVENING_VIBER ->
            "Peak hour: ${data.peakHourLabel} · Evening chill"
    }

    return RecapVideoPlan(
        scenes = scenes,
        totalDurationMs = scenes.sumOf { it.durationMs },
        palette = palette,
        archetype = data.archetype,
        highlightLabel = highlightLabel,
    )
}

/**
 * Pure ARGB palette builder matching ASL Beats' dark teal/purple identity,
 * subtly blended with extracted album-art colors when available.
 */
internal fun buildHarmonizedPalette(
    archetype: RecapListenerArchetype,
    extractedColors: List<Int>,
): YearRecapSharePalette {
    val (basePrimary, baseSecondary, baseAccent) = when (archetype) {
        RecapListenerArchetype.NIGHT_OWL -> Triple(
            0xFF14B8A6.toInt(), // Teal
            0xFF7C3AED.toInt(), // Deep violet
            0xFF38BDF8.toInt(), // Moonlight sky
        )
        RecapListenerArchetype.MORNING_RISER -> Triple(
            0xFF2DD4BF.toInt(), // Bright aqua teal
            0xFF8B5CF6.toInt(), // Soft purple
            0xFFFBBF24.toInt(), // Warm sunrise gold
        )
        RecapListenerArchetype.SUPERFAN -> Triple(
            0xFFA855F7.toInt(), // Spotlight purple
            0xFF14B8A6.toInt(), // Brand teal
            0xFFF472B6.toInt(), // Fan pink glow
        )
        RecapListenerArchetype.EXPLORER -> Triple(
            0xFF06B6D4.toInt(), // Cyan
            0xFF8B5CF6.toInt(), // Purple
            0xFF34D399.toInt(), // Mint
        )
        RecapListenerArchetype.AFTERNOON_GROOVER -> Triple(
            0xFF14B8A6.toInt(), // Teal
            0xFF6366F1.toInt(), // Indigo
            0xFF22D3EE.toInt(), // Electric cyan
        )
        RecapListenerArchetype.EVENING_VIBER -> Triple(
            0xFF0D9488.toInt(), // Deep teal
            0xFF7C3AED.toInt(), // Purple
            0xFFC084FC.toInt(), // Lavender
        )
    }

    val validArt = extractedColors.filter { isUsableAccentColor(it) }
    val primary = validArt.getOrNull(0)?.let { blendArgb(basePrimary, it, 0.32f) } ?: basePrimary
    val secondary = validArt.getOrNull(1)?.let { blendArgb(baseSecondary, it, 0.28f) } ?: baseSecondary
    val bgTop = blendArgb(0xFF070A12.toInt(), secondary, 0.20f)
    val bgBottom = blendArgb(0xFF04060A.toInt(), primary, 0.14f)

    return YearRecapSharePalette(
        primaryArgb = primary,
        secondaryArgb = secondary,
        accentArgb = baseAccent,
        backgroundTopArgb = bgTop,
        backgroundBottomArgb = bgBottom,
    )
}

private fun isUsableAccentColor(argb: Int): Boolean {
    val r = (argb ushr 16) and 0xFF
    val g = (argb ushr 8) and 0xFF
    val b = argb and 0xFF
    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    // Skip near-black, near-white, or flat muddy grays.
    return max in 65..245 && (max - min) >= 24 && abs(r + g + b) in 120..660
}

internal fun blendArgb(base: Int, overlay: Int, fraction: Float): Int {
    val t = fraction.coerceIn(0f, 1f)
    val r = (((base ushr 16) and 0xFF) * (1f - t) + ((overlay ushr 16) and 0xFF) * t).roundToInt().coerceIn(0, 255)
    val g = (((base ushr 8) and 0xFF) * (1f - t) + ((overlay ushr 8) and 0xFF) * t).roundToInt().coerceIn(0, 255)
    val b = ((base and 0xFF) * (1f - t) + (overlay and 0xFF) * t).roundToInt().coerceIn(0, 255)
    return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
}
