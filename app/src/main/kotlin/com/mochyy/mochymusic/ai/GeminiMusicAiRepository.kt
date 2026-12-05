package com.mochyy.mochymusic.ai

import android.graphics.Bitmap
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeout
import org.json.JSONException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.SSLException

private const val TAG = "GeminiMusicAiRepo"
private const val AI_TIMEOUT_MS = 60_000L

class GeminiAiException(
    val friendlyMessage: String,
    cause: Throwable? = null,
) : Exception(friendlyMessage, cause)

object AiErrorMapper {

    const val MSG_KEY_REQUIRED =
        "You can't use AI features unless you enter your own API key in Settings → AI & API Keys."
    const val MSG_INVALID_KEY =
        "Your AI API key was rejected (401/403). Check your key in Settings → AI & API Keys."
    const val MSG_OFFLINE = "No internet connection. Check your network and tap Retry."
    const val MSG_TIMEOUT = "The AI request timed out. Check your connection and tap Retry."
    const val MSG_QUOTA = "AI service limit reached right now. Please wait a moment and tap Retry."
    const val MSG_BAD_RESPONSE = "Received an unexpected AI response. Please tap Retry."
    const val MSG_VERIFICATION = "AI service verification is temporarily unavailable. Please try again."
    const val MSG_GENERIC = "Something went wrong with the AI request. Please tap Retry."

    fun toFriendlyMessage(error: Throwable): String {
        if (error is GeminiAiException) return error.friendlyMessage
        if (error is AiKeyMissingException) return MSG_KEY_REQUIRED

        val chain = generateSequence(error) { it.cause }.toList()
        val combinedMessage = chain.mapNotNull { it.message }.joinToString(" ").lowercase()
        val classNames = chain.map { it::class.java.simpleName.lowercase() }.joinToString(" ")

        if (chain.any { it is AiKeyMissingException }) {
            return MSG_KEY_REQUIRED
        }

        if (chain.any { it is TimeoutCancellationException || it is SocketTimeoutException || it is InterruptedIOException } ||
            combinedMessage.contains("timed out") ||
            combinedMessage.contains("timeout")
        ) {
            return MSG_TIMEOUT
        }

        if (classNames.contains("quota") ||
            combinedMessage.contains("quota") ||
            combinedMessage.contains("resource_exhausted") ||
            combinedMessage.contains("resource exhausted") ||
            combinedMessage.contains("rate limit") ||
            combinedMessage.contains("too many requests") ||
            combinedMessage.contains("429")
        ) {
            return MSG_QUOTA
        }

        if (combinedMessage.contains("401") ||
            combinedMessage.contains("unauthorized") ||
            combinedMessage.contains("invalid api key") ||
            combinedMessage.contains("incorrect api key") ||
            combinedMessage.contains("authentication_error")
        ) {
            return MSG_INVALID_KEY
        }

        if (chain.any {
                it is UnknownHostException ||
                    it is ConnectException ||
                    it is NoRouteToHostException ||
                    it is SSLException
            } ||
            combinedMessage.contains("unable to resolve host") ||
            combinedMessage.contains("failed to connect") ||
            combinedMessage.contains("network is unreachable") ||
            combinedMessage.contains("no address associated") ||
            combinedMessage.contains("no internet") ||
            combinedMessage.contains("offline") ||
            combinedMessage.contains("network error") ||
            combinedMessage.contains("enetunreach") ||
            combinedMessage.contains("econnrefused") ||
            chain.any { it is IOException }
        ) {
            return MSG_OFFLINE
        }

        if (chain.any { it is JSONException } ||
            combinedMessage.contains("json") ||
            combinedMessage.contains("empty response") ||
            combinedMessage.contains("empty playlist") ||
            combinedMessage.contains("empty explanation") ||
            combinedMessage.contains("empty mastering") ||
            combinedMessage.contains("empty sonic dna") ||
            combinedMessage.contains("empty set") ||
            combinedMessage.contains("no tracks were returned") ||
            combinedMessage.contains("no eq bands") ||
            combinedMessage.contains("could not assemble tracks") ||
            combinedMessage.contains("unexpected token") ||
            combinedMessage.contains("end of input") ||
            combinedMessage.contains("value ") && combinedMessage.contains("cannot be converted")
        ) {
            return MSG_BAD_RESPONSE
        }

        if (combinedMessage.contains("app check") ||
            combinedMessage.contains("appcheck") ||
            combinedMessage.contains("permission_denied") ||
            combinedMessage.contains("unauthenticated") ||
            combinedMessage.contains("api key")
        ) {
            return MSG_VERIFICATION
        }

        return MSG_GENERIC
    }

    fun wrap(error: Throwable): GeminiAiException {
        return if (error is GeminiAiException) {
            error
        } else {
            GeminiAiException(toFriendlyMessage(error), error)
        }
    }
}

/**
 * Music AI repository powered exclusively by the user's own Bring-Your-Own-API-Key (BYOK)
 * configuration via [UnifiedAiClient] and [AiKeyStore].
 *
 * Supports Gemini, OpenAI, Anthropic Claude, Groq, OpenRouter, DeepSeek, Mistral,
 * Perplexity, and Custom OpenAI-compatible providers with zero hardcoded/shared AI keys.
 */
@Singleton
class GeminiMusicAiRepository @Inject constructor(
    private val aiClient: UnifiedAiClient,
    private val keyStore: AiKeyStore,
) {
    fun hasApiKey(): Boolean = com.mochyy.mochymusic.remote.SupabaseConfig.isConfigured || keyStore.hasConfiguredKey()

    private val assistantSystemPrompt = """
        You are ASL Beats AI, an expert music companion, audio engineer, and DJ built directly into the ASL Beats Android music player.
        Keep answers concise, warm, musically insightful, and directly helpful.
        When the user asks to play a song, adjust bass/EQ, toggle spatial audio, enable karaoke vocal cut, like a song, or create a playlist, acknowledge the action naturally because the app executes it alongside your reply.
        Copyright policy: NEVER reproduce full copyrighted song lyrics. You may discuss themes, meanings, short brief phrases for critique, musical structure, and cultural context.
    """.trimIndent()

    fun streamAssistantReply(
        userMessage: String,
        history: List<Pair<String, String>>,
        nowPlayingContext: String,
        topLibraryContext: String,
        executedActionSummary: String?,
    ): Flow<String> = flow {
        val contextualPrompt = buildString {
            appendLine("[Player Context]")
            appendLine("Now playing: $nowPlayingContext")
            if (topLibraryContext.isNotBlank()) {
                appendLine("User favorite/recent tracks: $topLibraryContext")
            }
            if (!executedActionSummary.isNullOrBlank()) {
                appendLine("App action just executed for this request: $executedActionSummary")
            }
            appendLine()
            append("User request: ")
            append(userMessage)
        }

        try {
            withTimeout(AI_TIMEOUT_MS) {
                var emittedAny = false
                aiClient.streamChat(
                    prompt = contextualPrompt,
                    systemInstruction = assistantSystemPrompt,
                    history = history,
                    temperature = 0.65f,
                ).collect { accumulated ->
                    if (accumulated.isNotBlank()) {
                        emittedAny = true
                        emit(accumulated)
                    }
                }
                if (!emittedAny) {
                    throw IllegalStateException("AI returned an empty response.")
                }
            }
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Assistant streaming timed out", e)
            throw AiErrorMapper.wrap(e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.e(TAG, "Assistant streaming failed", e)
            throw AiErrorMapper.wrap(e)
        }
    }

    suspend fun extractAssistantAction(
        userMessage: String,
        nowPlayingTitle: String?,
    ): AiAssistantAction {
        val validActions = AiActionType.entries.joinToString(", ") { it.name }
        val prompt = buildString {
            appendLine("Classify whether this music app command should execute an immediate in-app action.")
            appendLine("Return ONLY a valid JSON object matching this schema:")
            appendLine("""{"action":"ONE_OF($validActions)","query":"optional string","intensity":"subtle|medium|strong","note":"short 4-8 word label"}""")
            appendLine("Currently playing track: ${nowPlayingTitle ?: "Nothing playing"}")
            appendLine("Examples:")
            appendLine("- 'Play something relaxing for night driving' -> PLAY_QUERY, query='relaxing night drive music'")
            appendLine("- 'Increase bass' / 'boost bass' -> BOOST_BASS")
            appendLine("- 'Turn on 3D spatial audio' -> ENABLE_SPATIAL")
            appendLine("- 'Enable karaoke mode' / 'reduce vocals' -> ENABLE_KARAOKE")
            appendLine("- 'Like this song' / 'favorite this' -> TOGGLE_FAVORITE")
            appendLine("- 'Explain this song' / 'what does this track mean' -> EXPLAIN_CURRENT_SONG")
            appendLine("- 'Skip to next song' -> NEXT_TRACK")
            appendLine("- 'Make a workout playlist' -> OPEN_MOOD_PLAYLIST, query='workout'")
            appendLine("- General music questions -> NONE")
            append("User message: ")
            append(userMessage)
        }
        return try {
            val raw = withTimeout(AI_TIMEOUT_MS) {
                aiClient.generateText(
                    prompt = prompt,
                    systemInstruction = "Output strict JSON only. Never include markdown fences or extra text.",
                    expectJson = true,
                    temperature = 0.1f,
                )
            }
            AiJsonParsers.parseActionJson(raw)
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Action extraction timed out", e)
            throw AiErrorMapper.wrap(e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.e(TAG, "Action extraction failed", e)
            throw AiErrorMapper.wrap(e)
        }
    }

    suspend fun generateMoodPlaylist(
        moodLabel: String,
        customPrompt: String,
        listeningHistorySummary: String,
        trackCount: Int = 10,
    ): GeneratedPlaylistPlan {
        val prompt = buildString {
            appendLine("Create a curated music playlist for the ASL Beats player.")
            appendLine("Mood: $moodLabel")
            if (customPrompt.isNotBlank()) {
                appendLine("User specific vibe/request: $customPrompt")
            }
            if (listeningHistorySummary.isNotBlank()) {
                appendLine("User's recent & favorite tracks for taste alignment: $listeningHistorySummary")
            }
            appendLine("Return exactly $trackCount real, widely available songs with accurate artist names and crisp sonic flow.")
            appendLine("Return ONLY a valid JSON object with this exact structure:")
            appendLine("""{"title":"2-5 word title","description":"one sentence","moodLabel":"$moodLabel","targetBpmRange":"92-110 BPM","tracks":[{"title":"Song","artist":"Artist","reason":"short 5-10 word reason"}]}""")
        }
        return try {
            val raw = withTimeout(AI_TIMEOUT_MS) {
                aiClient.generateText(
                    prompt = prompt,
                    systemInstruction = "Output strict JSON only with real, well-known songs.",
                    expectJson = true,
                    temperature = 0.7f,
                )
            }
            val plan = AiJsonParsers.parsePlaylistPlanJson(raw, moodLabel)
            if (plan.tracks.isEmpty()) {
                throw IllegalStateException("No tracks were returned for this mood.")
            }
            plan
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Mood playlist generation timed out", e)
            throw AiErrorMapper.wrap(e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.e(TAG, "Mood playlist generation failed", e)
            throw AiErrorMapper.wrap(e)
        }
    }

    suspend fun explainSong(
        songTitle: String,
        artistName: String,
        albumName: String?,
        targetLanguage: String = "English",
        userSnippetContext: String? = null,
    ): SongExplanation {
        val prompt = buildString {
            appendLine("Analyze this song for a listener in the ASL Beats music app.")
            appendLine("Song: $songTitle")
            appendLine("Artist: $artistName")
            if (!albumName.isNullOrBlank()) {
                appendLine("Album: $albumName")
            }
            appendLine("Respond in language: $targetLanguage")
            if (!userSnippetContext.isNullOrBlank()) {
                appendLine("Listener highlighted short snippet for interpretation/translation: \"$userSnippetContext\"")
            }
            appendLine("IMPORTANT: Do NOT reproduce full copyrighted lyrics. Focus on original analysis: meaning, themes, mood, story interpretation, artist/era context, cultural/translation nuance, and an audio/listening tip.")
            appendLine("Return ONLY a valid JSON object matching:")
            appendLine("""{"summary":"2-3 sentences","moodAndVibe":"tone & energy","themes":["tag1","tag2","tag3"],"storyInterpretation":"interpretation","artistAndEraContext":"artist & era","languageNote":"nuance","listeningTip":"EQ or listening tip"}""")
        }
        return try {
            val raw = withTimeout(AI_TIMEOUT_MS) {
                aiClient.generateText(
                    prompt = prompt,
                    systemInstruction = "Output strict JSON only. Never reproduce copyrighted full lyrics.",
                    expectJson = true,
                    temperature = 0.45f,
                )
            }
            AiJsonParsers.parseSongExplanationJson(raw, songTitle, artistName)
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Song explanation timed out", e)
            throw AiErrorMapper.wrap(e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.e(TAG, "Song explanation failed", e)
            throw AiErrorMapper.wrap(e)
        }
    }

    suspend fun generateMasteringRecipe(
        songTitle: String?,
        artistName: String?,
        outputProfile: AudioOutputProfile,
        customGoal: String,
    ): AiMasteringRecipe {
        val prompt = buildString {
            appendLine("Design a studio-grade 6-band Parametric EQ + DSP mastering chain for ASL Beats.")
            appendLine("Target output hardware: ${outputProfile.label} (${outputProfile.subtitle})")
            if (!songTitle.isNullOrBlank()) {
                appendLine("Current song: \"$songTitle\" by ${artistName ?: "Unknown Artist"}")
            }
            if (customGoal.isNotBlank()) {
                appendLine("Listener custom sound goal: $customGoal")
            }
            appendLine("Keep preamp headroom safe (-5.0 to 0.0 dB) and return exactly 6 bands at 55, 160, 450, 1500, 4500, and 11000 Hz.")
            appendLine("Return ONLY a valid JSON object matching:")
            appendLine("""{"presetName":"2-4 words","summary":"1 sentence","preampDb":-1.5,"bands":[{"frequencyHz":55.0,"gainDb":2.0,"q":1.0,"label":"Sub Bass"}],"spatialEnabled":true,"spatialAmount":0.5,"reverbEnabled":false,"reverbMix":0.15,"loudnessBoostDb":1.5}""")
        }
        return try {
            val raw = withTimeout(AI_TIMEOUT_MS) {
                aiClient.generateText(
                    prompt = prompt,
                    systemInstruction = "Output strict JSON only.",
                    expectJson = true,
                    temperature = 0.4f,
                )
            }
            val recipe = AiPhase2JsonParsers.parseMasteringRecipeJson(raw)
            if (recipe.bands.isEmpty()) {
                throw IllegalStateException("No EQ bands were generated.")
            }
            recipe
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "AI mastering timed out", e)
            throw AiErrorMapper.wrap(e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.e(TAG, "AI mastering failed", e)
            throw AiErrorMapper.wrap(e)
        }
    }

    suspend fun generateListeningDna(
        topSongsSummary: String,
        topArtistsSummary: String,
        totalTracks: Int,
        likedTracks: Int,
        totalMinutes: Long,
    ): ListeningDnaReport {
        val prompt = buildString {
            appendLine("Create a personalized Sonic DNA & Listening Coach report for an ASL Beats listener.")
            appendLine("Library stats: $totalTracks songs, $likedTracks liked, $totalMinutes minutes listened.")
            appendLine("Top played tracks: ${topSongsSummary.ifBlank { "Fresh listener exploring new genres" }}")
            appendLine("Top artists: ${topArtistsSummary.ifBlank { "Open-minded multi-genre taste" }}")
            appendLine("Return ONLY a valid JSON object matching:")
            appendLine("""{"archetypeTitle":"2-4 words","sonicTagline":"one liner","vibeSummary":"2-3 sentences","topMoodTags":["tag1","tag2","tag3","tag4"],"audioCoachingTip":"actionable audio tip","recommendedMoodSeed":"keyword","discoveryPicks":[{"title":"Song","artist":"Artist","reason":"6-12 word reason"}]}""")
        }
        return try {
            val raw = withTimeout(AI_TIMEOUT_MS) {
                aiClient.generateText(
                    prompt = prompt,
                    systemInstruction = "Output strict JSON only.",
                    expectJson = true,
                    temperature = 0.65f,
                )
            }
            AiPhase2JsonParsers.parseListeningDnaJson(raw)
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Listening DNA timed out", e)
            throw AiErrorMapper.wrap(e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.e(TAG, "Listening DNA failed", e)
            throw AiErrorMapper.wrap(e)
        }
    }

    suspend fun generateDjSetPlan(
        persona: DjPersona,
        currentTrackTitle: String?,
        currentArtist: String?,
        libraryContext: String,
        customVibe: String,
    ): DjSetPlan {
        val prompt = buildString {
            appendLine("Build an 8-track harmonic, beat-matched DJ mix set for ASL Beats.")
            appendLine("DJ Persona: ${persona.title} — ${persona.subtitle}")
            appendLine("Target BPM window: ${persona.defaultBpmRange}; preferred CrossMix transition: ${persona.preferredCrossmixStyle}")
            if (!currentTrackTitle.isNullOrBlank()) {
                appendLine("Anchor / currently playing song to blend from: \"$currentTrackTitle\" by ${currentArtist ?: "Unknown"}")
            }
            if (libraryContext.isNotBlank()) {
                appendLine("Listener's taste cues: $libraryContext")
            }
            if (customVibe.isNotBlank()) {
                appendLine("Extra user request: $customVibe")
            }
            appendLine("Order the 8 tracks so BPM and Camelot keys flow smoothly with realistic energy progression.")
            appendLine("Return ONLY a valid JSON object matching:")
            appendLine("""{"setTitle":"2-5 words","bpmArcSummary":"118 -> 126 BPM","keyFlowSummary":"8A -> 9A","recommendedTransitionStyle":"Silk Blend","optionalHostIntro":"under 20 words","tracks":[{"title":"Song","artist":"Artist","estimatedBpm":122,"camelotKey":"8A","energyPercent":75,"transitionNote":"short cue"}]}""")
        }
        return try {
            val raw = withTimeout(AI_TIMEOUT_MS) {
                aiClient.generateText(
                    prompt = prompt,
                    systemInstruction = "Output strict JSON only with 8 real songs.",
                    expectJson = true,
                    temperature = 0.65f,
                )
            }
            val plan = AiPhase3JsonParsers.parseDjSetPlanJson(raw, persona)
            if (plan.tracks.isEmpty()) {
                throw IllegalStateException("AI DJ could not assemble tracks for this session.")
            }
            plan
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "AI DJ set generation timed out", e)
            throw AiErrorMapper.wrap(e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.e(TAG, "AI DJ set generation failed", e)
            throw AiErrorMapper.wrap(e)
        }
    }

    suspend fun identifyMusicFromScreenshot(bitmap: Bitmap): ScreenshotScanResult {
        val prompt = """
            Inspect this screenshot or photo for music information: song titles, artist names, album covers, playlist lists, music app now-playing screens, or lyric cards.
            Identify every real song you can recognize with high accuracy. Do NOT invent tracks if none are visible; return an empty tracks array if no music information is present.
            Copyright rule: never transcribe full copyrighted song lyrics in your output.
            Return ONLY a valid JSON object matching:
            {"sourceSummary":"4-10 word summary","tracks":[{"title":"Song","artist":"Artist","album":"","confidencePercent":90,"detectedCue":"Player UI title"}]}
        """.trimIndent()
        return try {
            val raw = withTimeout(AI_TIMEOUT_MS) {
                aiClient.generateText(
                    prompt = prompt,
                    systemInstruction = "Output strict JSON only.",
                    expectJson = true,
                    temperature = 0.25f,
                    imageBitmap = bitmap,
                )
            }
            AiPhase3JsonParsers.parseScreenshotScanJson(raw)
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Screenshot music scan timed out", e)
            throw AiErrorMapper.wrap(e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.e(TAG, "Screenshot music scan failed", e)
            throw AiErrorMapper.wrap(e)
        }
    }

    suspend fun identifySongFromHumming(
        wavBytes: ByteArray,
        melodyContourNotes: String,
        optionalHint: String,
    ): HumSearchResult {
        val prompt = buildString {
            appendLine("Listen carefully to this short hummed or sung audio clip from a listener in ASL Beats.")
            if (melodyContourNotes.isNotBlank()) {
                appendLine("Extracted pitch contour sequence: $melodyContourNotes")
            }
            if (optionalHint.isNotBlank()) {
                appendLine("Listener optional hint (genre/era/mood/language): $optionalHint")
            }
            appendLine("Identify the top 3 to 5 most likely matching real songs based on the melody intervals, cadence, and any audible sung words.")
            appendLine("Return ONLY a valid JSON object matching:")
            appendLine("""{"melodySummary":"6-14 words","estimatedTempoBpm":110,"candidates":[{"title":"Song","artist":"Artist","album":"","confidencePercent":75,"matchReason":"short reason"}]}""")
        }
        return try {
            val raw = withTimeout(AI_TIMEOUT_MS) {
                aiClient.generateText(
                    prompt = prompt,
                    systemInstruction = "Output strict JSON only.",
                    expectJson = true,
                    temperature = 0.35f,
                    audioWavBytes = wavBytes,
                )
            }
            AiPhase4JsonParsers.parseHumSearchJson(raw)
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Hum search timed out", e)
            throw AiErrorMapper.wrap(e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.e(TAG, "Hum search failed", e)
            throw AiErrorMapper.wrap(e)
        }
    }
}
