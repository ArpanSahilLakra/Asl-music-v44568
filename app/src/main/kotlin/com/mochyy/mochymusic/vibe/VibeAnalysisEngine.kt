package com.mochyy.mochymusic.vibe

import android.content.Context
import com.mochyy.mochymusic.ai.AiKeyStore
import com.mochyy.mochymusic.ai.UnifiedAiClient
import com.mochyy.mochymusic.api.ytmusic.YtMusicBackendClient
import com.mochyy.mochymusic.db.MusicDatabase
import com.mochyy.mochymusic.wallpaper.MusicVisualStateBus
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "VibeAnalysisEngine"
private const val AI_ANALYZE_TIMEOUT_MS = 22_000L

data class VibeAnalysisResult(
    val profile: VibeProfile,
    val fallbackReason: String? = null,
)

/**
 * Reusable Vibe Analysis Engine for ASL Beats.
 *
 * Analyses only genuinely available metadata, legally available cached lyrics, and live PCM
 * spectrum telemetry from the existing MusicService/AudioSpectrum pipeline (zero extra ExoPlayer
 * instances and zero main-thread audio processing).
 *
 * When AI is unavailable or fails, transparently falls back to deterministic metadata + spectrum
 * analysis and explicitly marks [VibeAnalysisSource.METADATA_FALLBACK].
 */
@Singleton
class VibeAnalysisEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: MusicDatabase,
    private val aiClient: UnifiedAiClient,
    private val keyStore: AiKeyStore,
    private val backendClient: YtMusicBackendClient,
) {
    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(2_000, TimeUnit.MILLISECONDS)
            .readTimeout(12_000, TimeUnit.MILLISECONDS)
            .build()
    }

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    /**
     * Enriches a basic seed song with any available Room metadata, cached lyrics excerpt,
     * and live PCM spectrum telemetry if that song is currently playing.
     */
    suspend fun enrichSeedSong(seed: VibeSeedSong): VibeSeedSong = withContext(Dispatchers.IO) {
        val dbSong = runCatching { database.song(seed.id).firstOrNull() }.getOrNull()
        val lyricsEntity = runCatching { database.lyrics(seed.id).firstOrNull() }.getOrNull()
        val cleanLyrics = lyricsEntity?.lyrics
            ?.takeIf { it.isNotBlank() && !it.equals("Lyrics not found", ignoreCase = true) }
            ?.replace(Regex("""\[\d{2}:\d{2}(?:\.\d{1,3})?\]"""), "")
            ?.replace(Regex("""\s+"""), " ")
            ?.trim()
            ?.take(420)

        val liveState = MusicVisualStateBus.state.value
        val telemetry = if (liveState.songId == seed.id && liveState.hasRealAudioSpectrum) {
            val dynamicIntensity = ((liveState.bassEnergy * 0.45f) + (liveState.midEnergy * 0.35f) + (liveState.trebleEnergy * 0.20f))
                .coerceIn(0f, 1f)
            LiveAudioTelemetry(
                bassEnergy = liveState.bassEnergy,
                midEnergy = liveState.midEnergy,
                trebleEnergy = liveState.trebleEnergy,
                estimatedDynamicIntensity = dynamicIntensity,
                hasRealSpectrum = true,
            )
        } else {
            seed.liveTelemetry
        }

        seed.copy(
            album = seed.album?.takeIf { it.isNotBlank() } ?: dbSong?.album?.title,
            durationSec = if (seed.durationSec > 0) seed.durationSec else (dbSong?.song?.duration ?: 0),
            thumbnailUrl = seed.thumbnailUrl ?: dbSong?.song?.thumbnailUrl,
            isLocal = seed.isLocal || (dbSong?.song?.isLocal == true),
            lyricsExcerpt = seed.lyricsExcerpt ?: cleanLyrics,
            liveTelemetry = telemetry,
        )
    }

    suspend fun analyzeSong(
        rawSeed: VibeSeedSong,
        languagePreference: String = "Any",
        genreFlexibility: GenreFlexibility = GenreFlexibility.OPEN,
    ): VibeAnalysisResult = withContext(Dispatchers.IO) {
        val seed = enrichSeedSong(rawSeed)
        val cfg = keyStore.currentConfig()

        // 1. Optional backend endpoint POST /api/v1/vibe/analyze when backend proxy is enabled
        if (cfg.useBackendProxy && cfg.backendProxyUrl.isNotBlank()) {
            val backendProfile = runCatching {
                callBackendAnalyze(
                    baseUrl = cfg.backendProxyUrl.trimEnd('/'),
                    seed = seed,
                    languagePreference = languagePreference,
                    genreFlexibility = genreFlexibility,
                    provider = cfg.provider.id,
                    apiKey = cfg.apiKey,
                    model = cfg.resolvedModel(),
                )
            }.onFailure { err ->
                Timber.tag(TAG).d(err, "Backend /api/v1/vibe/analyze unavailable, trying direct AI")
            }.getOrNull()

            if (backendProfile != null) {
                return@withContext VibeAnalysisResult(profile = backendProfile)
            }
        }

        // 2. Cloud AI via UnifiedAiClient (proxied through Supabase Edge Function)
        val aiAvailable = com.mochyy.mochymusic.remote.SupabaseConfig.isConfigured || cfg.hasKey
        if (aiAvailable) {
            try {
                val aiProfile = analyzeWithByokAi(seed, languagePreference, genreFlexibility)
                if (aiProfile != null) {
                    return@withContext VibeAnalysisResult(profile = aiProfile)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Timber.tag(TAG).w(e, "AI vibe analysis failed, using transparent deterministic fallback")
                val fallback = buildDeterministicFallback(seed, languagePreference, genreFlexibility)
                return@withContext VibeAnalysisResult(
                    profile = fallback,
                    fallbackReason = "${e.localizedMessage ?: "AI is temporarily unavailable"}. Showing deterministic metadata analysis.",
                )
            }
        }

        // 3. Transparent deterministic fallback (never disguised as AI)
        val fallback = buildDeterministicFallback(seed, languagePreference, genreFlexibility)
        val reason = if (!aiAvailable) {
            "AI service is currently unavailable. Showing transparent metadata-based analysis."
        } else {
            "AI returned an invalid profile format. Showing deterministic metadata analysis."
        }
        VibeAnalysisResult(profile = fallback, fallbackReason = reason)
    }

    private suspend fun analyzeWithByokAi(
        seed: VibeSeedSong,
        languagePreference: String,
        genreFlexibility: GenreFlexibility,
    ): VibeProfile? {
        val availableSignals = seed.availableSignalNames()
        val missingSignals = seed.unavailableSignalNames()

        val prompt = buildString {
            appendLine("Analyse the emotional atmosphere, energy, and sonic feeling of this song for cross-genre music discovery.")
            appendLine("Match feeling & atmosphere, NOT just same artist or genre.")
            appendLine("IMPORTANT: Only analyse signals explicitly provided below. If audio features or lyrics are marked unavailable, set lower confidenceScore and do not fabricate measured BPM or vocal measurements.")
            appendLine()
            appendLine("Song Title: ${seed.title}")
            appendLine("Artist: ${seed.artist}")
            seed.album?.takeIf { it.isNotBlank() }?.let { appendLine("Album: $it") }
            seed.genre?.takeIf { it.isNotBlank() }?.let { appendLine("Genre: $it") }
            seed.language?.takeIf { it.isNotBlank() }?.let { appendLine("Language: $it") }
            if (seed.durationSec > 0) appendLine("Duration: ${seed.durationSec}s")
            seed.bpm?.takeIf { it > 0 }?.let { appendLine("Measured BPM: $it") }
            seed.energy?.let { appendLine("Audio Energy (0-1): %.2f".format(it)) }
            seed.danceability?.let { appendLine("Danceability (0-1): %.2f".format(it)) }
            seed.acousticness?.let { appendLine("Acousticness (0-1): %.2f".format(it)) }
            seed.instrumentalness?.let { appendLine("Instrumentalness (0-1): %.2f".format(it)) }
            seed.liveTelemetry?.takeIf { it.hasRealSpectrum }?.let { t ->
                appendLine("Live PCM Spectrum Snapshot: bass=%.2f, mid=%.2f, treble=%.2f, dynamicIntensity=%.2f".format(
                    t.bassEnergy, t.midEnergy, t.trebleEnergy, t.estimatedDynamicIntensity,
                ))
            }
            seed.lyricsExcerpt?.takeIf { it.isNotBlank() }?.let {
                appendLine("Lyrical Themes Excerpt (brief): $it")
            }
            appendLine("Available signals: ${availableSignals.joinToString(", ")}")
            appendLine("Unavailable signals: ${missingSignals.joinToString(", ")}")
            appendLine("User language preference: $languagePreference")
            appendLine("User genre flexibility: ${genreFlexibility.name}")
            appendLine()
            appendLine("Return ONLY strict JSON with this exact schema:")
            appendLine(
                """
                {
                  "vibeName": "2-4 word poetic vibe name e.g. Midnight Emotions",
                  "primaryMood": "single primary mood word e.g. Melancholic",
                  "secondaryMood": "single secondary mood word e.g. Dreamy",
                  "energyScore": 0-100,
                  "emotionalIntensity": 0-100,
                  "tempoPreference": "SLOW|DOWNTEMPO|MEDIUM|UPBEAT|HIGH_ENERGY",
                  "atmosphereTags": ["tag1","tag2","tag3","tag4"],
                  "genreFlexibility": "${genreFlexibility.name}",
                  "languagePreference": "$languagePreference",
                  "confidenceScore": 25-95,
                  "atmosphereDescription": "1-2 concise sentences describing the emotional atmosphere",
                  "searchQueries": [
                    "4 diverse cross-genre atmosphere search queries (never just repeating the seed artist)"
                  ]
                }
                """.trimIndent(),
            )
        }

        val raw = withTimeout(AI_ANALYZE_TIMEOUT_MS) {
            aiClient.generateText(
                prompt = prompt,
                systemInstruction = "You are an expert music psychologist and sonic curator. Output valid JSON only. Never invent URLs or fabricate unavailable audio measurements.",
                expectJson = true,
                temperature = 0.35f,
            )
        }

        return VibeProfileParser.parseJson(
            rawJson = raw,
            fallbackSource = VibeAnalysisSource.BYOK_AI,
            seed = seed,
        )?.copy(
            analysedSignals = availableSignals,
            missingSignals = missingSignals,
            analysisSource = VibeAnalysisSource.BYOK_AI,
        )?.validated()
    }

    private fun callBackendAnalyze(
        baseUrl: String,
        seed: VibeSeedSong,
        languagePreference: String,
        genreFlexibility: GenreFlexibility,
        provider: String,
        apiKey: String,
        model: String,
    ): VibeProfile? {
        val payload = JSONObject().apply {
            put(
                "song",
                JSONObject().apply {
                    put("id", seed.id)
                    put("title", seed.title)
                    put("artist", seed.artist)
                    if (!seed.album.isNullOrBlank()) put("album", seed.album)
                    if (!seed.genre.isNullOrBlank()) put("genre", seed.genre)
                    if (!seed.language.isNullOrBlank()) put("language", seed.language)
                    if (seed.durationSec > 0) put("durationSec", seed.durationSec)
                },
            )
            put(
                "audioFeatures",
                JSONObject().apply {
                    seed.bpm?.let { put("bpm", it) }
                    seed.energy?.let { put("energy", it.toDouble()) }
                    seed.danceability?.let { put("danceability", it.toDouble()) }
                    seed.acousticness?.let { put("acousticness", it.toDouble()) }
                    seed.instrumentalness?.let { put("instrumentalness", it.toDouble()) }
                    seed.liveTelemetry?.takeIf { it.hasRealSpectrum }?.let {
                        put("liveBass", it.bassEnergy.toDouble())
                        put("liveMid", it.midEnergy.toDouble())
                        put("liveTreble", it.trebleEnergy.toDouble())
                    }
                },
            )
            if (!seed.lyricsExcerpt.isNullOrBlank()) {
                put("lyricsExcerpt", seed.lyricsExcerpt)
            }
            put(
                "userPreferences",
                JSONObject().apply {
                    put("languagePreference", languagePreference)
                    put("genreFlexibility", genreFlexibility.name)
                },
            )
        }

        val reqBuilder = Request.Builder()
            .url("$baseUrl/api/v1/vibe/analyze")
            .addHeader("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(jsonMediaType))

        if (apiKey.isNotBlank()) {
            reqBuilder
                .addHeader("X-AI-Provider", provider)
                .addHeader("X-AI-Api-Key", apiKey.trim())
                .addHeader("X-AI-Model", model)
        }

        httpClient.newCall(reqBuilder.build()).execute().use { response ->
            if (!response.isSuccessful) return null
            val body = response.body?.string().orEmpty()
            if (body.isBlank()) return null
            return VibeProfileParser.parseJson(
                rawJson = body,
                fallbackSource = VibeAnalysisSource.AI_BACKEND,
                seed = seed,
            )
        }
    }

    companion object {
        /**
         * Pure deterministic fallback analyser used when offline or when no AI provider is available.
         * Explicitly reports reduced confidence if audio features & lyrics are missing.
         */
        fun buildDeterministicFallback(
            seed: VibeSeedSong,
            languagePreference: String = "Any",
            genreFlexibility: GenreFlexibility = GenreFlexibility.OPEN,
        ): VibeProfile {
            val haystack = listOfNotNull(
                seed.title,
                seed.artist,
                seed.album,
                seed.genre,
                seed.lyricsExcerpt,
            ).joinToString(" ").lowercase()

            val available = seed.availableSignalNames()
            val missing = seed.unavailableSignalNames()

            // Infer energy from real telemetry or explicit feature first, else metadata keywords
            val measuredEnergy = when {
                seed.energy != null -> (seed.energy * 100f).toInt()
                seed.liveTelemetry?.hasRealSpectrum == true ->
                    ((seed.liveTelemetry.estimatedDynamicIntensity * 85f) + 12f).toInt()
                else -> null
            }

            data class MoodCue(
                val keywords: List<String>,
                val vibeName: String,
                val primary: String,
                val secondary: String,
                val defaultEnergy: Int,
                val emotionalIntensity: Int,
                val tempo: TempoPreference,
                val tags: List<String>,
                val description: String,
                val queries: List<String>,
            )

            val cues = listOf(
                MoodCue(
                    keywords = listOf("sad", "cry", "tears", "broken", "hurt", "lonely", "miss", "goodbye", "pain", "rain", "midnight", "alone", "blue", "sorry", "heartbreak", "tum hi", "channa", "dard", "bewafa"),
                    vibeName = "Midnight Emotions",
                    primary = "Melancholic",
                    secondary = "Dreamy",
                    defaultEnergy = 28,
                    emotionalIntensity = 86,
                    tempo = TempoPreference.SLOW,
                    tags = listOf("Rainy Night", "Emotional", "Cinematic", "Intimate"),
                    description = "Deep emotional resonance with slow atmospheric textures and heartfelt vocal space.",
                    queries = listOf(
                        "sad emotional slow cinematic ballad",
                        "melancholic late night acoustic indie",
                        "dreamy emotional deep vocal songs",
                        "rainy night nostalgic piano ballad",
                    ),
                ),
                MoodCue(
                    keywords = listOf("love", "heart", "kiss", "romance", "romantic", "baby", "forever", "darling", "moon", "ishq", "pyar", "mohabbat", "dil", "velvet", "slow"),
                    vibeName = "Romantic Nights",
                    primary = "Romantic",
                    secondary = "Warm",
                    defaultEnergy = 42,
                    emotionalIntensity = 82,
                    tempo = TempoPreference.SLOW,
                    tags = listOf("Warm Glow", "Romantic", "Velvet Vocals", "Intimate"),
                    description = "Warm candlelit harmonies and tender emotional pull suited for quiet late evenings.",
                    queries = listOf(
                        "slow romantic atmospheric ballad",
                        "warm dreamy r&b love songs",
                        "intimate acoustic romantic night music",
                        "cinematic heartfelt vocal love tracks",
                    ),
                ),
                MoodCue(
                    keywords = listOf("night", "drive", "neon", "city", "highway", "midnight", "synth", "lights", "speed", "after hours", "blinding"),
                    vibeName = "Late Night Drive",
                    primary = "Nocturnal",
                    secondary = "Energetic",
                    defaultEnergy = 72,
                    emotionalIntensity = 68,
                    tempo = TempoPreference.UPBEAT,
                    tags = listOf("Neon Highway", "Synth", "Nocturnal", "Hypnotic"),
                    description = "Gliding nocturnal pulse with glowing synths and steady late-night momentum.",
                    queries = listOf(
                        "late night drive synthwave atmospheric",
                        "nocturnal melodic electronic cruise",
                        "neon midnight alt r&b groove",
                        "hypnotic night city pop electronic",
                    ),
                ),
                MoodCue(
                    keywords = listOf("hype", "bass", "club", "party", "fire", "run", "gym", "workout", "beast", "energy", "drop", "phonk", "trap", "rock", "metal", "anthem"),
                    vibeName = "Cinematic Energy",
                    primary = "Energetic",
                    secondary = "Powerful",
                    defaultEnergy = 84,
                    emotionalIntensity = 78,
                    tempo = TempoPreference.HIGH_ENERGY,
                    tags = listOf("High Energy", "Deep Bass", "Driving", "Electric"),
                    description = "Punchy rhythmic drive and bold dynamic intensity built to lift momentum.",
                    queries = listOf(
                        "high energy cinematic bass electronic",
                        "driving uplifting dark synth anthem",
                        "energetic rhythmic modern alt pop",
                        "powerful bass pulse workout tracks",
                    ),
                ),
                MoodCue(
                    keywords = listOf("lofi", "lo-fi", "chill", "study", "focus", "sleep", "calm", "peace", "ambient", "piano", "acoustic", "soft", "morning", "breeze"),
                    vibeName = "Peaceful Drift",
                    primary = "Peaceful",
                    secondary = "Dreamy",
                    defaultEnergy = 30,
                    emotionalIntensity = 48,
                    tempo = TempoPreference.DOWNTEMPO,
                    tags = listOf("Peaceful", "Warm Ambient", "Acoustic", "Soft"),
                    description = "Gentle unhurried motion and soft organic textures for calm immersion.",
                    queries = listOf(
                        "peaceful ambient acoustic indie chill",
                        "soft dreamy piano atmospheric instrumental",
                        "warm lofi downtempo relaxing tracks",
                        "calm serene sunrise acoustic folk",
                    ),
                ),
                MoodCue(
                    keywords = listOf("dark", "shadow", "ghost", "black", "noir", "demon", "cold", "storm", "void", "space", "star", "galaxy", "cosmos"),
                    vibeName = "Dark Atmosphere",
                    primary = "Dark",
                    secondary = "Cosmic",
                    defaultEnergy = 58,
                    emotionalIntensity = 76,
                    tempo = TempoPreference.MEDIUM,
                    tags = listOf("Dark Atmosphere", "Cosmic", "Moody", "Deep Bass"),
                    description = "Shadowy cinematic space with deep sub-bass warmth and enigmatic nocturnal tension.",
                    queries = listOf(
                        "dark atmospheric alt electronic moody",
                        "cinematic cosmic dark wave synth",
                        "brooding bass nocturnal indie r&b",
                        "ethereal dark ambient vocal tracks",
                    ),
                ),
            )

            val matchedCue = cues.maxByOrNull { cue ->
                cue.keywords.count { kw -> haystack.contains(kw) }
            }?.takeIf { cue -> cue.keywords.any { kw -> haystack.contains(kw) } }

            val baseEnergy = measuredEnergy ?: matchedCue?.defaultEnergy ?: when {
                seed.bpm != null && seed.bpm >= 125 -> 78
                seed.bpm != null && seed.bpm <= 80 -> 30
                seed.durationSec in 250..600 -> 42
                else -> 52
            }

            val resolvedTempo = when {
                seed.bpm != null && seed.bpm > 0 -> when {
                    seed.bpm < 78 -> TempoPreference.SLOW
                    seed.bpm < 98 -> TempoPreference.DOWNTEMPO
                    seed.bpm < 118 -> TempoPreference.MEDIUM
                    seed.bpm < 138 -> TempoPreference.UPBEAT
                    else -> TempoPreference.HIGH_ENERGY
                }
                matchedCue != null -> matchedCue.tempo
                baseEnergy >= 75 -> TempoPreference.UPBEAT
                baseEnergy <= 35 -> TempoPreference.SLOW
                else -> TempoPreference.MEDIUM
            }

            val rawConfidence = VibeProfileParser.inferConfidenceScore(seed)
            val hasRichSignals = seed.liveTelemetry?.hasRealSpectrum == true &&
                seed.bpm != null &&
                !seed.lyricsExcerpt.isNullOrBlank()
            val adjustedConfidence = when {
                hasRichSignals -> rawConfidence.coerceIn(80, 85)
                seed.liveTelemetry?.hasRealSpectrum == true || seed.bpm != null || !seed.lyricsExcerpt.isNullOrBlank() ->
                    rawConfidence.coerceAtMost(74)
                else -> rawConfidence.coerceAtMost(46)
            }
            val confidenceLevel = when {
                adjustedConfidence >= 80 -> VibeConfidence.HIGH
                adjustedConfidence >= 65 -> VibeConfidence.MEDIUM
                else -> VibeConfidence.LOW
            }

            val langSuffix = if (!languagePreference.equals("Any", ignoreCase = true) && languagePreference.isNotBlank()) {
                " $languagePreference"
            } else {
                ""
            }
            val baseQueries = (matchedCue?.queries ?: listOf(
                "${seed.genre ?: "atmospheric"} emotional dreamy songs",
                "cinematic slow ambient indie vocal",
                "deep atmospheric late night music",
                "moody acoustic expressive songs",
            )).map { "$it$langSuffix".trim() }

            return VibeProfile(
                vibeName = matchedCue?.vibeName ?: "Dreamy Escape",
                primaryMood = matchedCue?.primary ?: if (baseEnergy >= 68) "Energetic" else "Dreamy",
                secondaryMood = matchedCue?.secondary ?: if (baseEnergy >= 68) "Cinematic" else "Reflective",
                energyScore = baseEnergy.coerceIn(0, 100),
                emotionalIntensity = matchedCue?.emotionalIntensity ?: if (baseEnergy <= 45) 74 else 66,
                tempoPreference = resolvedTempo,
                atmosphereTags = matchedCue?.tags ?: listOf("Atmospheric", "Cinematic", "Dreamy", "Expressive"),
                genreFlexibility = genreFlexibility,
                languagePreference = languagePreference,
                analysisConfidence = confidenceLevel,
                confidenceScore = adjustedConfidence,
                analysisSource = VibeAnalysisSource.METADATA_FALLBACK,
                analysedSignals = available,
                missingSignals = missing,
                atmosphereDescription = matchedCue?.description
                    ?: "Estimated from available song metadata${if (seed.liveTelemetry?.hasRealSpectrum == true) " and live audio spectrum" else ""}. Edit tags or energy below to fine-tune the vibe.",
                searchQueries = baseQueries,
                seedSongId = seed.id,
                seedSongTitle = seed.title,
                seedSongArtist = seed.artist,
            ).validated()
        }
    }
}
