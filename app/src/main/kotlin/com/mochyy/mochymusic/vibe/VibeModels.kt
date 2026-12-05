package com.mochyy.mochymusic.vibe

import androidx.compose.runtime.Immutable
import com.music.innertube.models.SongItem
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class VibeConfidence(val label: String) {
    HIGH("High confidence"),
    MEDIUM("Medium confidence"),
    LOW("Reduced confidence (metadata-only)"),
}

enum class VibeAnalysisSource(val label: String, val isAiGenerated: Boolean) {
    AI_BACKEND("ASL Beats Vibe AI", true),
    BYOK_AI("Personal AI Provider", true),
    METADATA_FALLBACK("Deterministic Metadata Fallback", false),
}

enum class TempoPreference(val label: String, val bpmRange: IntRange) {
    SLOW("Slow & Spacious", 50..78),
    DOWNTEMPO("Downtempo", 75..98),
    MEDIUM("Mid-Tempo Flow", 95..118),
    UPBEAT("Upbeat Groove", 115..138),
    HIGH_ENERGY("High Tempo", 135..185);

    companion object {
        fun fromRaw(raw: String?): TempoPreference {
            val cleaned = raw?.trim()?.uppercase()?.replace('-', '_')?.replace(' ', '_').orEmpty()
            return entries.firstOrNull { it.name == cleaned } ?: when {
                cleaned.contains("SLOW") || cleaned.contains("BALLAD") -> SLOW
                cleaned.contains("DOWN") || cleaned.contains("CHILL") || cleaned.contains("LOFI") -> DOWNTEMPO
                cleaned.contains("HIGH") || cleaned.contains("FAST") || cleaned.contains("DRUM") -> HIGH_ENERGY
                cleaned.contains("UP") || cleaned.contains("DANCE") -> UPBEAT
                else -> MEDIUM
            }
        }
    }
}

enum class GenreFlexibility(val label: String) {
    STRICT("Close to genre"),
    BALANCED("Cross-genre blend"),
    OPEN("Pure emotion (any genre)");

    companion object {
        fun fromRaw(raw: String?): GenreFlexibility {
            val cleaned = raw?.trim()?.uppercase().orEmpty()
            return entries.firstOrNull { it.name == cleaned } ?: when {
                cleaned.contains("STRICT") || cleaned.contains("SAME") -> STRICT
                cleaned.contains("OPEN") || cleaned.contains("ANY") || cleaned.contains("HIGH") -> OPEN
                else -> BALANCED
            }
        }
    }
}

/**
 * Snapshot of live spectral characteristics captured from ASL Beats' existing AudioSpectrum
 * (non-blocking, without creating a second player or requesting RECORD_AUDIO).
 */
@Immutable
data class LiveAudioTelemetry(
    val bassEnergy: Float,
    val midEnergy: Float,
    val trebleEnergy: Float,
    val estimatedDynamicIntensity: Float,
    val hasRealSpectrum: Boolean,
)

/**
 * Metadata and any legally available audio/lyric signals for a song being analysed for its vibe.
 */
@Immutable
data class VibeSeedSong(
    val id: String,
    val title: String,
    val artist: String,
    val album: String? = null,
    val durationSec: Int = 0,
    val thumbnailUrl: String? = null,
    val genre: String? = null,
    val language: String? = null,
    val bpm: Int? = null,
    val energy: Float? = null,
    val danceability: Float? = null,
    val acousticness: Float? = null,
    val instrumentalness: Float? = null,
    val lyricsExcerpt: String? = null,
    val isLocal: Boolean = false,
    val liveTelemetry: LiveAudioTelemetry? = null,
) {
    fun availableSignalNames(): List<String> = buildList {
        if (title.isNotBlank()) add("Title")
        if (artist.isNotBlank()) add("Artist")
        if (!album.isNullOrBlank()) add("Album")
        if (!genre.isNullOrBlank()) add("Genre")
        if (!language.isNullOrBlank()) add("Language")
        if (durationSec > 0) add("Duration")
        if (bpm != null && bpm > 0) add("BPM")
        if (energy != null) add("Energy")
        if (danceability != null) add("Danceability")
        if (acousticness != null) add("Acousticness")
        if (instrumentalness != null) add("Instrumentalness")
        if (!lyricsExcerpt.isNullOrBlank()) add("Lyrical themes")
        if (liveTelemetry?.hasRealSpectrum == true) add("Live PCM spectrum")
    }

    fun unavailableSignalNames(): List<String> = buildList {
        if (bpm == null || bpm <= 0) add("BPM")
        if (energy == null && liveTelemetry?.hasRealSpectrum != true) add("Audio energy")
        if (danceability == null) add("Danceability")
        if (acousticness == null) add("Acousticness")
        if (instrumentalness == null) add("Instrumentalness")
        if (lyricsExcerpt.isNullOrBlank()) add("Lyrics")
        if (genre.isNullOrBlank()) add("Genre tag")
    }
}

/**
 * Structured emotional and atmospheric fingerprint of a song or curated mood.
 */
@Immutable
data class VibeProfile(
    val id: String = UUID.randomUUID().toString(),
    val vibeName: String,
    val primaryMood: String,
    val secondaryMood: String,
    val energyScore: Int,
    val emotionalIntensity: Int,
    val tempoPreference: TempoPreference,
    val atmosphereTags: List<String>,
    val genreFlexibility: GenreFlexibility,
    val languagePreference: String = "Any",
    val analysisConfidence: VibeConfidence = VibeConfidence.MEDIUM,
    val confidenceScore: Int = 65,
    val analysisSource: VibeAnalysisSource = VibeAnalysisSource.METADATA_FALLBACK,
    val analysedSignals: List<String> = emptyList(),
    val missingSignals: List<String> = emptyList(),
    val atmosphereDescription: String = "",
    val searchQueries: List<String> = emptyList(),
    val seedSongId: String? = null,
    val seedSongTitle: String? = null,
    val seedSongArtist: String? = null,
    val createdAtEpochMs: Long = System.currentTimeMillis(),
) {
    fun validated(): VibeProfile = copy(
        vibeName = vibeName.trim().ifBlank { "$primaryMood Atmosphere" }.take(48),
        primaryMood = primaryMood.trim().ifBlank { "Atmospheric" }.take(32),
        secondaryMood = secondaryMood.trim().ifBlank { "Dreamy" }.take(32),
        energyScore = energyScore.coerceIn(0, 100),
        emotionalIntensity = emotionalIntensity.coerceIn(0, 100),
        atmosphereTags = atmosphereTags
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinctBy { it.lowercase() }
            .take(6)
            .ifEmpty { listOf("Atmospheric", "Expressive") },
        languagePreference = languagePreference.trim().ifBlank { "Any" }.take(32),
        confidenceScore = confidenceScore.coerceIn(10, 100),
        searchQueries = searchQueries.map { it.trim() }.filter { it.isNotBlank() }.distinct().take(6),
    )

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("vibeName", vibeName)
        put("primaryMood", primaryMood)
        put("secondaryMood", secondaryMood)
        put("energyScore", energyScore)
        put("emotionalIntensity", emotionalIntensity)
        put("tempoPreference", tempoPreference.name)
        put("atmosphereTags", JSONArray(atmosphereTags))
        put("genreFlexibility", genreFlexibility.name)
        put("languagePreference", languagePreference)
        put("analysisConfidence", analysisConfidence.name)
        put("confidenceScore", confidenceScore)
        put("analysisSource", analysisSource.name)
        put("analysedSignals", JSONArray(analysedSignals))
        put("missingSignals", JSONArray(missingSignals))
        put("atmosphereDescription", atmosphereDescription)
        put("searchQueries", JSONArray(searchQueries))
        if (seedSongId != null) put("seedSongId", seedSongId)
        if (seedSongTitle != null) put("seedSongTitle", seedSongTitle)
        if (seedSongArtist != null) put("seedSongArtist", seedSongArtist)
        put("createdAtEpochMs", createdAtEpochMs)
    }

    fun toJsonString(): String = toJson().toString()
}

/**
 * Configurable weights for multi-signal vibe recommendation scoring.
 */
@Immutable
data class VibeRankingWeights(
    val moodSimilarity: Float = 0.24f,
    val energySimilarity: Float = 0.17f,
    val emotionalIntensity: Float = 0.15f,
    val tempoCompatibility: Float = 0.11f,
    val atmosphereSimilarity: Float = 0.15f,
    val genreCompatibility: Float = 0.06f,
    val languagePreference: Float = 0.05f,
    val userListeningPreference: Float = 0.07f,
) {
    fun normalized(): VibeRankingWeights {
        val sum = (
            moodSimilarity + energySimilarity + emotionalIntensity + tempoCompatibility +
                atmosphereSimilarity + genreCompatibility + languagePreference + userListeningPreference
            ).coerceAtLeast(0.001f)
        return VibeRankingWeights(
            moodSimilarity = moodSimilarity / sum,
            energySimilarity = energySimilarity / sum,
            emotionalIntensity = emotionalIntensity / sum,
            tempoCompatibility = tempoCompatibility / sum,
            atmosphereSimilarity = atmosphereSimilarity / sum,
            genreCompatibility = genreCompatibility / sum,
            languagePreference = languagePreference / sum,
            userListeningPreference = userListeningPreference / sum,
        )
    }

    companion object {
        val Default = VibeRankingWeights()
    }
}

@Immutable
data class VibeCandidateTrack(
    val songId: String,
    val title: String,
    val artist: String,
    val album: String? = null,
    val thumbnailUrl: String? = null,
    val durationSec: Int = 0,
    val genreHint: String? = null,
    val languageHint: String? = null,
    val estimatedEnergy: Int? = null,
    val estimatedEmotionalIntensity: Int? = null,
    val estimatedTempo: TempoPreference? = null,
    val moodKeywords: List<String> = emptyList(),
    val playCount: Int = 0,
    val isLiked: Boolean = false,
    val isFromLocalLibrary: Boolean = false,
    val sourceQuery: String = "",
    val songItem: SongItem? = null,
)

@Immutable
data class VibeRecommendation(
    val songId: String,
    val title: String,
    val artist: String,
    val album: String? = null,
    val thumbnailUrl: String? = null,
    val durationSec: Int = 0,
    val matchScore: Int,
    val matchExplanation: String,
    val matchedTraits: List<String>,
    val isFromLocalLibrary: Boolean = false,
    val isAiRanked: Boolean = false,
    val songItem: SongItem? = null,
)

@Immutable
data class VibeDiscoveryCategory(
    val id: String,
    val name: String,
    val subtitle: String,
    val primaryMood: String,
    val secondaryMood: String,
    val energyScore: Int,
    val emotionalIntensity: Int,
    val tempoPreference: TempoPreference,
    val atmosphereTags: List<String>,
    val defaultQueries: List<String>,
) {
    fun toEditableProfile(languagePreference: String = "Any"): VibeProfile = VibeProfile(
        id = "category_$id",
        vibeName = name,
        primaryMood = primaryMood,
        secondaryMood = secondaryMood,
        energyScore = energyScore,
        emotionalIntensity = emotionalIntensity,
        tempoPreference = tempoPreference,
        atmosphereTags = atmosphereTags,
        genreFlexibility = GenreFlexibility.OPEN,
        languagePreference = languagePreference,
        analysisConfidence = VibeConfidence.MEDIUM,
        confidenceScore = 76,
        analysisSource = VibeAnalysisSource.METADATA_FALLBACK,
        analysedSignals = listOf("Curated atmosphere template", "Adjustable mood parameters"),
        missingSignals = listOf("Seed song audio features"),
        atmosphereDescription = subtitle,
        searchQueries = defaultQueries,
    )

    fun toProfile(languagePreference: String = "Any"): VibeProfile = toEditableProfile(languagePreference)
}

object VibeDiscoveryCategories {
    val All: List<VibeDiscoveryCategory> = listOf(
        VibeDiscoveryCategory(
            id = "midnight_emotions",
            name = "Midnight Emotions",
            subtitle = "Slow cinematic longing, soft piano, and nocturnal vocals",
            primaryMood = "Melancholic",
            secondaryMood = "Dreamy",
            energyScore = 28,
            emotionalIntensity = 86,
            tempoPreference = TempoPreference.SLOW,
            atmosphereTags = listOf("Rainy Night", "Emotional", "Cinematic", "Intimate"),
            defaultQueries = listOf("melancholic slow cinematic ballad", "sad acoustic late night indie", "emotional dreamy vocal night songs"),
        ),
        VibeDiscoveryCategory(
            id = "rainy_day",
            name = "Rainy Day",
            subtitle = "Warm acoustic resonance and gentle contemplative textures",
            primaryMood = "Reflective",
            secondaryMood = "Cozy",
            energyScore = 32,
            emotionalIntensity = 72,
            tempoPreference = TempoPreference.DOWNTEMPO,
            atmosphereTags = listOf("Rainy Window", "Acoustic", "Soft", "Warm"),
            defaultQueries = listOf("rainy day acoustic indie chill", "soft piano melancholic folk", "cozy rainy afternoon songs"),
        ),
        VibeDiscoveryCategory(
            id = "deep_focus",
            name = "Deep Focus",
            subtitle = "Minimalist ambient pulse and spacious instrumental flow",
            primaryMood = "Focused",
            secondaryMood = "Calm",
            energyScore = 38,
            emotionalIntensity = 42,
            tempoPreference = TempoPreference.DOWNTEMPO,
            atmosphereTags = listOf("Instrumental", "Minimal", "Ambient", "Clean"),
            defaultQueries = listOf("deep focus ambient electronic instrumental", "minimal modern classical study", "chill lofi beats concentration"),
        ),
        VibeDiscoveryCategory(
            id = "romantic_nights",
            name = "Romantic Nights",
            subtitle = "Velvet vocals, warm harmonies, and slow glowing warmth",
            primaryMood = "Romantic",
            secondaryMood = "Tender",
            energyScore = 44,
            emotionalIntensity = 82,
            tempoPreference = TempoPreference.SLOW,
            atmosphereTags = listOf("Warm Glow", "Sensual", "Candlelight", "Heartfelt"),
            defaultQueries = listOf("romantic slow r&b soul night", "soft romantic acoustic love songs", "dreamy velvet vocal ballad"),
        ),
        VibeDiscoveryCategory(
            id = "dreamy_escape",
            name = "Dreamy Escape",
            subtitle = "Reverb-drenched synths, shoegaze shimmer, and weightless drift",
            primaryMood = "Dreamy",
            secondaryMood = "Ethereal",
            energyScore = 46,
            emotionalIntensity = 68,
            tempoPreference = TempoPreference.MEDIUM,
            atmosphereTags = listOf("Ethereal", "Floating", "Hazy", "Atmospheric"),
            defaultQueries = listOf("dream pop ethereal synth indie", "atmospheric floating chillwave", "reverb dreamy indie vocals"),
        ),
        VibeDiscoveryCategory(
            id = "cinematic_energy",
            name = "Cinematic Energy",
            subtitle = "Soaring crescendos, widescreen percussion, and heroic lift",
            primaryMood = "Cinematic",
            secondaryMood = "Uplifting",
            energyScore = 80,
            emotionalIntensity = 88,
            tempoPreference = TempoPreference.UPBEAT,
            atmosphereTags = listOf("Widescreen", "Epic", "Orchestral", "Driving"),
            defaultQueries = listOf("cinematic orchestral electronic anthem", "epic uplifting synthwave score", "powerful cinematic indie rock"),
        ),
        VibeDiscoveryCategory(
            id = "peaceful_morning",
            name = "Peaceful Morning",
            subtitle = "Sunlit acoustic strums and unhurried serene warmth",
            primaryMood = "Peaceful",
            secondaryMood = "Hopeful",
            energyScore = 36,
            emotionalIntensity = 48,
            tempoPreference = TempoPreference.DOWNTEMPO,
            atmosphereTags = listOf("Sunlit", "Peaceful", "Organic", "Airy"),
            defaultQueries = listOf("peaceful morning acoustic indie folk", "gentle sunrise piano guitar", "calm optimistic morning coffee music"),
        ),
        VibeDiscoveryCategory(
            id = "dark_atmosphere",
            name = "Dark Atmosphere",
            subtitle = "Deep sub-bass shadows, moody synths, and nocturnal tension",
            primaryMood = "Dark",
            secondaryMood = "Hypnotic",
            energyScore = 64,
            emotionalIntensity = 78,
            tempoPreference = TempoPreference.MEDIUM,
            atmosphereTags = listOf("Noir", "Deep Bass", "Moody", "Shadowy"),
            defaultQueries = listOf("dark moody synth alt r&b", "dark electronic atmospheric bass", "noir cinematic dark wave"),
        ),
        VibeDiscoveryCategory(
            id = "nostalgic_memories",
            name = "Nostalgic Memories",
            subtitle = "Bittersweet golden-hour melodies and warm vintage haze",
            primaryMood = "Nostalgic",
            secondaryMood = "Bittersweet",
            energyScore = 48,
            emotionalIntensity = 79,
            tempoPreference = TempoPreference.MEDIUM,
            atmosphereTags = listOf("Golden Hour", "Vintage", "Warm", "Bittersweet"),
            defaultQueries = listOf("nostalgic indie pop golden hour", "bittersweet retro dreamy ballad", "warm vintage emotional songs"),
        ),
        VibeDiscoveryCategory(
            id = "late_night_drive",
            name = "Late Night Drive",
            subtitle = "Neon highway pulses, gliding synth basslines, and hypnotic rhythm",
            primaryMood = "Energetic",
            secondaryMood = "Nocturnal",
            energyScore = 74,
            emotionalIntensity = 66,
            tempoPreference = TempoPreference.UPBEAT,
            atmosphereTags = listOf("Neon Highway", "Synth", "Hypnotic", "Smooth"),
            defaultQueries = listOf("late night drive synthwave electronic", "night drive melodic deep house", "neon city midnight cruise r&b"),
        ),
    )
}

/**
 * Strict, resilient JSON parser and validator for AI or persisted VibeProfiles.
 */
object VibeProfileParser {
    fun parseJson(
        rawJson: String,
        fallbackSource: VibeAnalysisSource = VibeAnalysisSource.BYOK_AI,
        seed: VibeSeedSong? = null,
    ): VibeProfile? {
        val cleaned = stripMarkdownFences(rawJson)
        val obj = runCatching { JSONObject(cleaned) }.getOrNull() ?: return null
        val root = obj.optJSONObject("vibeProfile") ?: obj.optJSONObject("profile") ?: obj

        val primaryMood = root.optString("primaryMood").ifBlank {
            root.optString("primary_mood")
        }.trim()
        val vibeName = root.optString("vibeName").ifBlank {
            root.optString("vibe_name")
        }.trim()
        if (primaryMood.isBlank() && vibeName.isBlank()) return null

        val secondaryMood = root.optString("secondaryMood").ifBlank {
            root.optString("secondary_mood").ifBlank { "Atmospheric" }
        }.trim()

        val energy = root.optInt("energyScore", root.optInt("energy_score", root.optInt("energy", 50)))
        val emotionalIntensity = root.optInt(
            "emotionalIntensity",
            root.optInt("emotional_intensity", 65),
        )
        val tempo = TempoPreference.fromRaw(
            root.optString("tempoPreference").ifBlank { root.optString("tempo_preference") },
        )
        val genreFlex = GenreFlexibility.fromRaw(
            root.optString("genreFlexibility").ifBlank { root.optString("genre_flexibility") },
        )
        val languagePref = root.optString("languagePreference")
            .ifBlank { root.optString("language_preference") }
            .ifBlank { seed?.language ?: "Any" }

        val tags = parseStringArray(root.optJSONArray("atmosphereTags") ?: root.optJSONArray("atmosphere_tags") ?: root.optJSONArray("moodTags"))
        val queries = parseStringArray(root.optJSONArray("searchQueries") ?: root.optJSONArray("search_queries"))
        val analysedSignals = parseStringArray(root.optJSONArray("analysedSignals")).ifEmpty {
            seed?.availableSignalNames().orEmpty()
        }
        val missingSignals = parseStringArray(root.optJSONArray("missingSignals")).ifEmpty {
            seed?.unavailableSignalNames().orEmpty()
        }

        val confidenceScore = root.optInt(
            "confidenceScore",
            root.optInt("confidence_score", inferConfidenceScore(seed)),
        ).coerceIn(10, 100)
        val rawConfidence = root.optString("analysisConfidence").ifBlank { root.optString("analysis_confidence") }
        val confidence = VibeConfidence.entries.firstOrNull {
            it.name.equals(rawConfidence.trim(), ignoreCase = true)
        } ?: when {
            confidenceScore >= 75 -> VibeConfidence.HIGH
            confidenceScore >= 48 -> VibeConfidence.MEDIUM
            else -> VibeConfidence.LOW
        }

        val rawSource = root.optString("analysisSource").trim()
        val source = VibeAnalysisSource.entries.firstOrNull {
            it.name.equals(rawSource, ignoreCase = true)
        } ?: fallbackSource

        return VibeProfile(
            id = root.optString("id").ifBlank { UUID.randomUUID().toString() },
            vibeName = vibeName.ifBlank { "$primaryMood Echoes" },
            primaryMood = primaryMood.ifBlank { "Atmospheric" },
            secondaryMood = secondaryMood,
            energyScore = energy,
            emotionalIntensity = emotionalIntensity,
            tempoPreference = tempo,
            atmosphereTags = tags,
            genreFlexibility = genreFlex,
            languagePreference = languagePref,
            analysisConfidence = confidence,
            confidenceScore = confidenceScore,
            analysisSource = source,
            analysedSignals = analysedSignals,
            missingSignals = missingSignals,
            atmosphereDescription = root.optString("atmosphereDescription")
                .ifBlank { root.optString("atmosphere_description") }
                .trim(),
            searchQueries = queries,
            seedSongId = root.optString("seedSongId").ifBlank { seed?.id },
            seedSongTitle = root.optString("seedSongTitle").ifBlank { seed?.title },
            seedSongArtist = root.optString("seedSongArtist").ifBlank { seed?.artist },
            createdAtEpochMs = root.optLong("createdAtEpochMs", System.currentTimeMillis()),
        ).validated()
    }

    fun inferConfidenceScore(seed: VibeSeedSong?): Int {
        if (seed == null) return 55
        var score = 32
        if (seed.title.isNotBlank() && seed.artist.isNotBlank()) score += 12
        if (!seed.album.isNullOrBlank()) score += 6
        if (!seed.genre.isNullOrBlank()) score += 10
        if (!seed.language.isNullOrBlank()) score += 5
        if (seed.bpm != null && seed.bpm > 0) score += 10
        if (seed.energy != null || seed.liveTelemetry?.hasRealSpectrum == true) score += 12
        if (!seed.lyricsExcerpt.isNullOrBlank()) score += 13
        return score.coerceIn(25, 96)
    }

    private fun parseStringArray(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        return buildList {
            for (i in 0 until array.length()) {
                val item = array.optString(i).trim()
                if (item.isNotBlank()) add(item)
            }
        }
    }

    private fun stripMarkdownFences(raw: String): String {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("```")) return trimmed
        return trimmed
            .removePrefix("```json")
            .removePrefix("```JSON")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
    }
}
