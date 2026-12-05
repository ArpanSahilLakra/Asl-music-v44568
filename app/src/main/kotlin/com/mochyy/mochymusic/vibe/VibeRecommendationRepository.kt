package com.mochyy.mochymusic.vibe

import android.content.Context
import androidx.datastore.preferences.core.edit
import com.mochyy.mochymusic.constants.SavedVibeProfilesJsonKey
import com.mochyy.mochymusic.db.MusicDatabase
import com.mochyy.mochymusic.db.entities.PlaylistEntity
import com.mochyy.mochymusic.db.entities.PlaylistSongMap
import com.mochyy.mochymusic.models.toMediaMetadata
import com.mochyy.mochymusic.utils.dataStore
import com.music.innertube.YouTube
import com.music.innertube.models.Album
import com.music.innertube.models.Artist
import com.music.innertube.models.SongItem
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.json.JSONArray
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

private const val TAG = "VibeRecommendationRepo"

data class VibeDiscoveryPage(
    val recommendations: List<VibeRecommendation>,
    val hasMore: Boolean,
    val page: Int,
    val usedOnlineCatalogue: Boolean,
    val warningMessage: String? = null,
)

/**
 * Multi-signal Vibe Recommendation Engine & Repository.
 *
 * - Ranks ONLY real catalogue tracks (Room local/saved library + real YouTube Music catalogue search).
 * - Never invents fake tracks or playable URLs.
 * - Uses configurable [VibeRankingWeights], prevents duplicates across pages, and enforces
 *   artist/album diversity so results capture emotional atmosphere across styles.
 */
@Singleton
class VibeRecommendationRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: MusicDatabase,
) {
    val savedVibes: Flow<List<VibeProfile>> = context.dataStore.data.map { prefs ->
        parseSavedVibesList(prefs[SavedVibeProfilesJsonKey].orEmpty())
    }

    suspend fun saveVibeProfile(profile: VibeProfile) {
        val clean = profile.validated()
        context.dataStore.edit { prefs ->
            val existing = parseSavedVibesList(prefs[SavedVibeProfilesJsonKey].orEmpty())
                .filterNot { it.id == clean.id }
            val updated = (listOf(clean) + existing).take(24)
            val arr = JSONArray()
            updated.forEach { arr.put(it.toJson()) }
            prefs[SavedVibeProfilesJsonKey] = arr.toString()
        }
    }

    suspend fun deleteSavedVibe(profileId: String) {
        context.dataStore.edit { prefs ->
            val updated = parseSavedVibesList(prefs[SavedVibeProfilesJsonKey].orEmpty())
                .filterNot { it.id == profileId }
            val arr = JSONArray()
            updated.forEach { arr.put(it.toJson()) }
            prefs[SavedVibeProfilesJsonKey] = arr.toString()
        }
    }

    /**
     * Discovers and ranks tracks matching [profile] using real local & online catalogue candidates.
     */
    suspend fun discoverTracks(
        profile: VibeProfile,
        weights: VibeRankingWeights = VibeRankingWeights.Default,
        excludeSongIds: Set<String> = emptySet(),
        page: Int = 0,
        pageSize: Int = 12,
    ): VibeDiscoveryPage = withContext(Dispatchers.IO) {
        val cleanProfile = profile.validated()
        val effectiveExcludes = buildSet {
            addAll(excludeSongIds)
            cleanProfile.seedSongId?.let { add(it) }
        }

        val candidates = mutableListOf<VibeCandidateTrack>()
        val seenCandidateIds = HashSet<String>()

        // 1. Gather real tracks from user's local Room library (works offline too)
        val localSongs = runCatching { database.allSongs().first() }.getOrDefault(emptyList())
        val preferredArtists = localSongs
            .filter { it.song.liked || it.song.totalPlayTime > 120_000L }
            .flatMap { song -> song.artists.map { it.name.lowercase() } }
            .toSet()

        for (song in localSongs) {
            if (song.id in effectiveExcludes || !seenCandidateIds.add(song.id)) continue
            val artistNames = song.artists.joinToString(", ") { it.name }.ifBlank { "Unknown Artist" }
            val songItem = SongItem(
                id = song.id,
                title = song.song.title,
                artists = song.artists.map { Artist(name = it.name, id = it.id) },
                album = song.album?.let { Album(name = it.title, id = it.id) },
                duration = song.song.duration,
                thumbnail = song.song.thumbnailUrl.orEmpty(),
                explicit = song.song.explicit,
            )
            candidates += VibeCandidateTrack(
                songId = song.id,
                title = song.song.title,
                artist = artistNames,
                album = song.album?.title,
                thumbnailUrl = song.song.thumbnailUrl,
                durationSec = song.song.duration,
                moodKeywords = extractKeywords("${song.song.title} ${song.album?.title.orEmpty()}"),
                playCount = (song.song.totalPlayTime / 60_000L).toInt().coerceAtLeast(0),
                isLiked = song.song.liked,
                isFromLocalLibrary = true,
                sourceQuery = "local_library",
                songItem = songItem,
            )
        }

        // 2. Query real online catalogue using vibe-derived atmospheric search queries
        val queries = buildDiscoveryQueries(cleanProfile, page)
        var onlineReachable = false
        var onlineError: String? = null

        for (query in queries) {
            try {
                val searchResult = YouTube.search(query, YouTube.SearchFilter.FILTER_SONG).getOrNull()
                val songs = searchResult?.items?.filterIsInstance<SongItem>().orEmpty()
                if (songs.isNotEmpty()) {
                    onlineReachable = true
                }
                for (item in songs.take(10)) {
                    if (item.id in effectiveExcludes || !seenCandidateIds.add(item.id)) continue
                    val artistText = item.artists.joinToString(", ") { it.name }.ifBlank { "Unknown Artist" }
                    candidates += VibeCandidateTrack(
                        songId = item.id,
                        title = item.title,
                        artist = artistText,
                        album = item.album?.name,
                        thumbnailUrl = item.thumbnail,
                        durationSec = item.duration ?: 0,
                        moodKeywords = extractKeywords("$query ${item.title} ${item.album?.name.orEmpty()}"),
                        isLiked = item.artists.any { it.name.lowercase() in preferredArtists },
                        isFromLocalLibrary = false,
                        sourceQuery = query,
                        songItem = item,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Timber.tag(TAG).d(e, "Online catalogue search failed for query='$query'")
                if (onlineError == null) {
                    onlineError = "Online catalogue unreachable; showing matches from your saved library."
                }
            }
        }

        val ranked = rankCandidates(
            profile = cleanProfile,
            candidates = candidates,
            weights = weights,
            excludeSongIds = effectiveExcludes,
            preferredArtists = preferredArtists,
            limit = pageSize,
            maxPerArtist = 2,
            maxPerAlbum = 1,
        )

        VibeDiscoveryPage(
            recommendations = ranked,
            hasMore = onlineReachable || candidates.size > ranked.size,
            page = page,
            usedOnlineCatalogue = onlineReachable,
            warningMessage = if (!onlineReachable && ranked.isNotEmpty()) {
                onlineError ?: "Showing offline matches from your library."
            } else if (!onlineReachable && ranked.isEmpty()) {
                "Connect to the internet or add songs to your library to discover tracks for this vibe."
            } else {
                null
            },
        )
    }

    /**
     * Saves the discovered Vibe tracks as a real playable Room playlist and returns the playlist ID.
     */
    suspend fun saveVibePlaylist(
        profile: VibeProfile,
        recommendations: List<VibeRecommendation>,
    ): String = withContext(Dispatchers.IO) {
        val playable = recommendations.mapNotNull { it.songItem }
        val playlistName = "${profile.vibeName} • Vibe Mix"
        val description = buildString {
            append("${profile.primaryMood} & ${profile.secondaryMood}")
            append(" • Energy ${profile.energyScore}/100")
            if (profile.atmosphereTags.isNotEmpty()) {
                append(" • ${profile.atmosphereTags.take(3).joinToString(", ")}")
            }
        }
        val playlistEntity = PlaylistEntity(
            name = playlistName,
            description = description,
            isEditable = true,
            isLocal = true,
            thumbnailUrl = playable.firstOrNull()?.thumbnail,
        )
        database.withTransaction {
            insert(playlistEntity)
            playable.forEachIndexed { index, songItem ->
                insert(songItem.toMediaMetadata())
                insert(
                    PlaylistSongMap(
                        songId = songItem.id,
                        playlistId = playlistEntity.id,
                        position = index,
                    ),
                )
            }
        }
        playlistEntity.id
    }

    companion object {
        /**
         * Pure, testable multi-signal ranking engine with configurable weights,
         * duplicate prevention, and cross-artist/album diversity enforcement.
         */
        fun rankCandidates(
            profile: VibeProfile,
            candidates: List<VibeCandidateTrack>,
            weights: VibeRankingWeights = VibeRankingWeights.Default,
            excludeSongIds: Set<String> = emptySet(),
            preferredArtists: Set<String> = emptySet(),
            limit: Int = 12,
            maxPerArtist: Int = 2,
            maxPerAlbum: Int = 1,
        ): List<VibeRecommendation> {
            val w = weights.normalized()
            val seedArtistNorm = profile.seedSongArtist?.trim()?.lowercase().orEmpty()
            val targetMoodTokens = buildSet {
                addAll(extractKeywords(profile.primaryMood))
                addAll(extractKeywords(profile.secondaryMood))
                addAll(extractKeywords(profile.vibeName))
            }
            val targetAtmosphereTokens = profile.atmosphereTags
                .flatMap { extractKeywords(it) }
                .toSet()

            val scored = candidates
                .asSequence()
                .filter { it.songId.isNotBlank() && it.songId !in excludeSongIds }
                .distinctBy { it.songId }
                .distinctBy { "${it.title.lowercase().trim()}|${it.artist.lowercase().trim()}" }
                .map { candidate ->
                    val candTokens = buildSet {
                        addAll(candidate.moodKeywords)
                        addAll(extractKeywords(candidate.title))
                        addAll(extractKeywords(candidate.sourceQuery))
                        candidate.genreHint?.let { addAll(extractKeywords(it)) }
                    }

                    // 1. Mood similarity
                    val moodSim = overlapScore(targetMoodTokens, candTokens, baseline = 0.42f)

                    // 2. Energy similarity
                    val candEnergy = candidate.estimatedEnergy ?: inferCandidateEnergy(candTokens, candidate.durationSec)
                    val energySim = (1f - abs(profile.energyScore - candEnergy) / 100f).coerceIn(0f, 1f)

                    // 3. Emotional intensity similarity
                    val candEmotion = candidate.estimatedEmotionalIntensity ?: inferCandidateEmotionalIntensity(candTokens)
                    val emotionSim = (1f - abs(profile.emotionalIntensity - candEmotion) / 100f).coerceIn(0f, 1f)

                    // 4. Tempo compatibility
                    val candTempo = candidate.estimatedTempo ?: inferCandidateTempo(candEnergy)
                    val tempoDist = abs(profile.tempoPreference.ordinal - candTempo.ordinal)
                    val tempoSim = (1f - tempoDist * 0.25f).coerceIn(0.1f, 1f)

                    // 5. Atmosphere similarity
                    val atmosphereSim = overlapScore(targetAtmosphereTokens, candTokens, baseline = 0.45f)

                    // 6. Genre compatibility (respecting genreFlexibility)
                    val genreSim = when (profile.genreFlexibility) {
                        GenreFlexibility.OPEN -> 0.85f
                        GenreFlexibility.BALANCED -> if (candidate.genreHint != null) 0.82f else 0.72f
                        GenreFlexibility.STRICT -> if (candidate.genreHint != null && candTokens.any { it in targetAtmosphereTokens || it in targetMoodTokens }) 0.95f else 0.55f
                    }

                    // 7. Language preference
                    val langSim = if (profile.languagePreference.equals("Any", ignoreCase = true) || profile.languagePreference.isBlank()) {
                        0.85f
                    } else {
                        val langLower = profile.languagePreference.lowercase()
                        val matchesLang = candidate.languageHint?.lowercase()?.contains(langLower) == true ||
                            candidate.sourceQuery.lowercase().contains(langLower)
                        if (matchesLang) 1.0f else 0.45f
                    }

                    // 8. User listening preference
                    val artistLower = candidate.artist.lowercase()
                    val userPrefSim = when {
                        candidate.isLiked -> 0.95f
                        candidate.playCount > 3 -> 0.85f
                        preferredArtists.any { artistLower.contains(it) } -> 0.80f
                        else -> 0.58f
                    }

                    // Penalize exact same seed artist slightly so discovery surfaces fresh voices
                    val sameArtistPenalty = if (seedArtistNorm.isNotBlank() && artistLower.contains(seedArtistNorm)) 0.14f else 0f

                    val totalScore = (
                        moodSim * w.moodSimilarity +
                            energySim * w.energySimilarity +
                            emotionSim * w.emotionalIntensity +
                            tempoSim * w.tempoCompatibility +
                            atmosphereSim * w.atmosphereSimilarity +
                            genreSim * w.genreCompatibility +
                            langSim * w.languagePreference +
                            userPrefSim * w.userListeningPreference -
                            sameArtistPenalty
                        ).coerceIn(0.15f, 0.99f)

                    val traits = buildMatchedTraits(
                        profile = profile,
                        moodSim = moodSim,
                        energySim = energySim,
                        emotionSim = emotionSim,
                        atmosphereSim = atmosphereSim,
                        tempoSim = tempoSim,
                    )
                    val explanation = buildExplanation(
                        profile = profile,
                        candidate = candidate,
                        traits = traits,
                    )

                    VibeRecommendation(
                        songId = candidate.songId,
                        title = candidate.title,
                        artist = candidate.artist,
                        album = candidate.album,
                        thumbnailUrl = candidate.thumbnailUrl,
                        durationSec = candidate.durationSec,
                        matchScore = (totalScore * 100f).toInt().coerceIn(20, 99),
                        matchExplanation = explanation,
                        matchedTraits = traits,
                        isFromLocalLibrary = candidate.isFromLocalLibrary,
                        isAiRanked = profile.analysisSource.isAiGenerated,
                        songItem = candidate.songItem,
                    )
                }
                .sortedByDescending { it.matchScore }
                .toList()

            // Diversity filter: cap songs per artist & per album
            val result = mutableListOf<VibeRecommendation>()
            val artistCounts = HashMap<String, Int>()
            val albumCounts = HashMap<String, Int>()
            val overflow = mutableListOf<VibeRecommendation>()

            for (rec in scored) {
                if (result.size >= limit) break
                val primaryArtist = rec.artist.substringBefore(",").trim().lowercase()
                val albumKey = rec.album?.trim()?.lowercase().orEmpty()
                val artistCount = artistCounts[primaryArtist] ?: 0
                val albumCount = if (albumKey.isNotBlank()) (albumCounts[albumKey] ?: 0) else 0

                if (artistCount < maxPerArtist && (albumKey.isBlank() || albumCount < maxPerAlbum)) {
                    result.add(rec)
                    artistCounts[primaryArtist] = artistCount + 1
                    if (albumKey.isNotBlank()) albumCounts[albumKey] = albumCount + 1
                } else {
                    overflow.add(rec)
                }
            }

            // Fill remaining slots from overflow only if strict diversity left too few items
            if (result.size < limit && overflow.isNotEmpty()) {
                for (rec in overflow) {
                    if (result.size >= limit) break
                    val primaryArtist = rec.artist.substringBefore(",").trim().lowercase()
                    val artistCount = artistCounts[primaryArtist] ?: 0
                    if (artistCount < maxPerArtist + 1) {
                        result.add(rec)
                        artistCounts[primaryArtist] = artistCount + 1
                    }
                }
            }

            return result
        }

        fun buildDiscoveryQueries(profile: VibeProfile, page: Int): List<String> {
            val langSuffix = if (!profile.languagePreference.equals("Any", ignoreCase = true) && profile.languagePreference.isNotBlank()) {
                " ${profile.languagePreference}"
            } else {
                ""
            }
            val tempoWord = when (profile.tempoPreference) {
                TempoPreference.SLOW -> "slow"
                TempoPreference.DOWNTEMPO -> "downtempo chill"
                TempoPreference.MEDIUM -> "atmospheric"
                TempoPreference.UPBEAT -> "upbeat"
                TempoPreference.HIGH_ENERGY -> "high energy"
            }
            val tags = profile.atmosphereTags.take(3).joinToString(" ")
            val generated = listOf(
                "${profile.primaryMood} ${profile.secondaryMood} $tempoWord songs$langSuffix",
                "$tags ${profile.primaryMood} music$langSuffix",
                "${profile.vibeName} cinematic atmospheric vocal$langSuffix",
                "${profile.secondaryMood} acoustic indie emotional$langSuffix",
                "${profile.primaryMood} late night deep mood$langSuffix",
            ).map { it.replace(Regex("""\s+"""), " ").trim() }

            val allQueries = (profile.searchQueries.map { "$it$langSuffix".trim() } + generated)
                .filter { it.isNotBlank() }
                .distinct()

            if (allQueries.isEmpty()) return listOf("atmospheric emotional songs")
            val start = (page * 2) % allQueries.size
            return (0 until minOf(3, allQueries.size)).map { offset ->
                allQueries[(start + offset) % allQueries.size]
            }
        }

        fun parseSavedVibesList(rawJson: String): List<VibeProfile> {
            if (rawJson.isBlank()) return emptyList()
            val arr = runCatching { JSONArray(rawJson) }.getOrNull() ?: return emptyList()
            return buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    VibeProfileParser.parseJson(obj.toString())?.let { add(it) }
                }
            }
        }

        private fun extractKeywords(text: String): List<String> =
            text.lowercase()
                .split(Regex("""[^a-z0-9]+"""))
                .filter { it.length >= 3 }
                .distinct()

        private fun overlapScore(target: Set<String>, candidate: Set<String>, baseline: Float): Float {
            if (target.isEmpty()) return baseline
            val hits = target.count { t -> candidate.any { c -> c == t || c.contains(t) || t.contains(c) } }
            return (baseline + (hits.toFloat() / target.size.coerceAtLeast(1)) * (1f - baseline)).coerceIn(0f, 1f)
        }

        private fun inferCandidateEnergy(tokens: Set<String>, durationSec: Int): Int = when {
            tokens.any { it in setOf("hype", "workout", "bass", "party", "electronic", "synthwave", "anthem", "club", "fast") } -> 78
            tokens.any { it in setOf("upbeat", "drive", "neon", "groove", "pop", "dance") } -> 68
            tokens.any { it in setOf("sad", "slow", "ballad", "rain", "sleep", "peaceful", "piano", "acoustic", "calm", "ambient") } -> 30
            durationSec >= 270 -> 40
            else -> 50
        }

        private fun inferCandidateEmotionalIntensity(tokens: Set<String>): Int = when {
            tokens.any { it in setOf("emotional", "heartfelt", "sad", "melancholic", "romantic", "cinematic", "soul", "ballad", "epic") } -> 82
            tokens.any { it in setOf("dreamy", "nostalgic", "intimate", "bittersweet", "dark", "moody") } -> 72
            tokens.any { it in setOf("focus", "study", "instrumental", "minimal", "calm") } -> 45
            else -> 62
        }

        private fun inferCandidateTempo(energy: Int): TempoPreference = when {
            energy < 32 -> TempoPreference.SLOW
            energy < 48 -> TempoPreference.DOWNTEMPO
            energy < 64 -> TempoPreference.MEDIUM
            energy < 80 -> TempoPreference.UPBEAT
            else -> TempoPreference.HIGH_ENERGY
        }

        private fun buildMatchedTraits(
            profile: VibeProfile,
            moodSim: Float,
            energySim: Float,
            emotionSim: Float,
            atmosphereSim: Float,
            tempoSim: Float,
        ): List<String> = buildList {
            if (moodSim >= 0.60f) add("${profile.primaryMood} mood")
            if (energySim >= 0.72f) add("Matching energy (${profile.energyScore}/100)")
            if (emotionSim >= 0.70f) add("Emotional depth")
            if (atmosphereSim >= 0.60f && profile.atmosphereTags.isNotEmpty()) add(profile.atmosphereTags.first())
            if (tempoSim >= 0.75f) add(profile.tempoPreference.label)
            if (isEmpty()) add("${profile.secondaryMood} atmosphere")
        }.take(3)

        private fun buildExplanation(
            profile: VibeProfile,
            candidate: VibeCandidateTrack,
            traits: List<String>,
        ): String {
            val tag = profile.atmosphereTags.firstOrNull()?.lowercase() ?: profile.secondaryMood.lowercase()
            val prefix = if (candidate.isFromLocalLibrary) "From your library — " else ""
            return "${prefix}Matches the ${profile.primaryMood.lowercase()}, $tag atmosphere with ${traits.joinToString(" & ").lowercase()}."
        }
    }
}
