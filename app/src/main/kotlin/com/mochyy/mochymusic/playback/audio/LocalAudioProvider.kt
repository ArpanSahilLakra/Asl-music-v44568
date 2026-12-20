package com.mochyy.mochymusic.playback.audio

import android.content.ContentUris
import android.content.Context
import android.provider.MediaStore
import com.mochyy.mochymusic.db.MusicDatabase
import com.mochyy.mochymusic.domain.audio.LocalAudioProviderContract
import com.mochyy.mochymusic.models.MediaMetadata
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

@Singleton
class LocalAudioProvider @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: MusicDatabase,
) : LocalAudioProviderContract {
    override val providerId: String = "local_audio"
    override val providerName: String = "Local Device Music"

    override suspend fun resolve(metadata: MediaMetadata): AudioSourceResult.AuthorizedStream? =
        withContext(Dispatchers.IO) {
            // 1. Direct local URI already attached to the track
            val directUri = metadata.localUri?.takeIf { it.isNotBlank() }
            if (directUri != null && isUriReadable(directUri)) {
                return@withContext AudioSourceResult.AuthorizedStream(
                    uri = directUri,
                    title = metadata.title,
                    artist = metadata.artists.joinToString(", ") { it.name }.ifBlank { "Local Artist" },
                    sourceType = AuthorizedSourceType.LOCAL_DEVICE,
                    providerLabel = providerName,
                    licenseLabel = "User Device Local Audio",
                    durationSeconds = metadata.duration.takeIf { it > 0 },
                )
            }

            // 2. Match against local songs stored in Room database by ID or normalized Title + Artist
            val localSongs = runCatching {
                database.localSongsByRowIdAsc().firstOrNull().orEmpty()
            }.getOrDefault(emptyList())

            val exactIdMatch = localSongs.firstOrNull {
                it.song.id == metadata.id && !it.song.localUri.isNullOrBlank()
            }
            if (exactIdMatch != null && isUriReadable(exactIdMatch.song.localUri!!)) {
                return@withContext AudioSourceResult.AuthorizedStream(
                    uri = exactIdMatch.song.localUri,
                    title = exactIdMatch.song.title,
                    artist = exactIdMatch.artists.joinToString(", ") { it.name }.ifBlank { "Local Artist" },
                    sourceType = AuthorizedSourceType.LOCAL_DEVICE,
                    providerLabel = providerName,
                    licenseLabel = "User Device Local Audio",
                    durationSeconds = exactIdMatch.song.duration.takeIf { it > 0 },
                )
            }

            val targetTitle = normalizeToken(metadata.title)
            val targetArtists = metadata.artists.map { normalizeToken(it.name) }.filter { it.isNotEmpty() }
            if (targetTitle.isEmpty()) return@withContext null

            val bestRoomMatch = localSongs
                .filter { !it.song.localUri.isNullOrBlank() && isUriReadable(it.song.localUri!!) }
                .mapNotNull { candidate ->
                    val candTitle = normalizeToken(candidate.song.title)
                    val candArtists = candidate.artists.map { normalizeToken(it.name) }.filter { it.isNotEmpty() }
                    val score = scoreCandidate(
                        targetTitle = targetTitle,
                        targetArtists = targetArtists,
                        targetDurationSec = metadata.duration.takeIf { it > 0 },
                        candidateTitle = candTitle,
                        candidateArtists = candArtists,
                        candidateDurationSec = candidate.song.duration.takeIf { it > 0 },
                        rawTargetTitle = metadata.title,
                        rawCandidateTitle = candidate.song.title,
                    )
                    // Require strong artist + title + duration + version match for local files
                    if (score >= 75) candidate to score else null
                }
                .maxByOrNull { it.second }
                ?.first

            if (bestRoomMatch != null) {
                return@withContext AudioSourceResult.AuthorizedStream(
                    uri = bestRoomMatch.song.localUri!!,
                    title = bestRoomMatch.song.title,
                    artist = bestRoomMatch.artists.joinToString(", ") { it.name }.ifBlank { "Local Artist" },
                    sourceType = AuthorizedSourceType.LOCAL_DEVICE,
                    providerLabel = providerName,
                    licenseLabel = "User Device Local Audio",
                    durationSeconds = bestRoomMatch.song.duration.takeIf { it > 0 },
                )
            }

            // 3. Query Android MediaStore if READ_MEDIA_AUDIO / READ_EXTERNAL_STORAGE is already granted
            resolveFromMediaStore(
                targetTitle = targetTitle,
                targetArtists = targetArtists,
                targetDurationSec = metadata.duration.takeIf { it > 0 },
                rawTargetTitle = metadata.title,
            )
        }

    override suspend fun getAvailableLocalSuggestions(limit: Int): List<LocalAudioSuggestion> =
        withContext(Dispatchers.IO) {
            val localSongs = runCatching {
                database.localSongsByRowIdAsc().firstOrNull().orEmpty()
            }.getOrDefault(emptyList())

            localSongs
                .filter { !it.song.localUri.isNullOrBlank() }
                .take(limit)
                .map {
                    LocalAudioSuggestion(
                        songId = it.song.id,
                        title = it.song.title,
                        artist = it.artists.joinToString(", ") { a -> a.name }.ifBlank { "Local Artist" },
                        localUri = it.song.localUri!!,
                    )
                }
        }

    private fun resolveFromMediaStore(
        targetTitle: String,
        targetArtists: List<String>,
        targetDurationSec: Int?,
        rawTargetTitle: String? = null,
    ): AudioSourceResult.AuthorizedStream? {
        return runCatching {
            val projection = arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.DURATION,
                MediaStore.Audio.Media.MIME_TYPE,
            )
            val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0"
            var bestMatch: AudioSourceResult.AuthorizedStream? = null
            var bestScore = 0

            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                null,
                null,
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val durationCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE)

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val title = cursor.getString(titleCol).orEmpty()
                    val artist = cursor.getString(artistCol).orEmpty()
                    val durationMs = cursor.getLong(durationCol)
                    val mime = cursor.getString(mimeCol)

                    val candTitle = normalizeToken(title)
                    val candArtists = listOf(normalizeToken(artist)).filter { it.isNotEmpty() }
                    val durationSec = (durationMs / 1000L).toInt().takeIf { it > 0 }

                    val score = scoreCandidate(
                        targetTitle = targetTitle,
                        targetArtists = targetArtists,
                        targetDurationSec = targetDurationSec,
                        candidateTitle = candTitle,
                        candidateArtists = candArtists,
                        candidateDurationSec = durationSec,
                        rawTargetTitle = rawTargetTitle,
                        rawCandidateTitle = title,
                    )
                    if (score >= 75 && score > bestScore) {
                        bestScore = score
                        val contentUri = ContentUris.withAppendedId(
                            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                            id,
                        ).toString()
                        bestMatch = AudioSourceResult.AuthorizedStream(
                            uri = contentUri,
                            title = title,
                            artist = artist.ifBlank { "Local Artist" },
                            sourceType = AuthorizedSourceType.LOCAL_DEVICE,
                            providerLabel = providerName,
                            licenseLabel = "User Device Local Audio",
                            mimeType = mime,
                            durationSeconds = durationSec,
                        )
                    }
                }
            }
            bestMatch
        }.getOrNull()
    }

    private fun isUriReadable(uriString: String): Boolean {
        if (uriString.startsWith("file://")) {
            val path = uriString.removePrefix("file://")
            return File(path).exists()
        }
        return uriString.startsWith("content://") || uriString.startsWith("file:")
    }

    internal companion object {
        private val TOPIC_SUFFIX_REGEX = Regex("""(?i)\s*-\s*topic$""")
        private val TRAILING_ELLIPSIS_REGEX = Regex("""(?:\.\.\.|…)+$""")
        private val SOUNDTRACK_PARENS_REGEX = Regex(
            """(?i)[\(\[\{]\s*(?:from|original\s+motion\s+picture|full\s+(?:song|video|audio)|feat\.?|ft\.?)[^\)\]\}]*[\)\]\}]"""
        )
        private val NOISE_PARENS_REGEX = Regex(
            """(?i)[\(\[\{][^\)\]\}]*\b(official\s*(music\s*)?(video|audio|lyric\s*video)?|lyrics?|lyrical|hd|4k|8k|remastered|visualizer|audio|video\s*song|full\s*video|full\s*song|nagpuri|sadri|bhojpuri|hindi|punjabi|new|hit|latest)\b[^\)\]\}]*[\)\]\}]"""
        )
        private val INLINE_NOISE_REGEX = Regex(
            """(?i)\b(?:official\s*(?:music|lyric(?:s|al)?|hd|4k)?\s*(?:video|audio|song)?|full\s*(?:hd\s*)?(?:video|audio|song)|video\s*song|audio\s*song|lyrical\s*video|lyric\s*video|music\s*video|(?:new|latest|super\s*hit|hit)\s*(?:nagpuri|sadri|hindi|bhojpuri|punjabi|haryanvi)?\s*(?:video|song)(?:\s*\d{4})?|ultra\s*hd|4k\s*(?:video|song)?|hd\s*(?:video|song)?|out\s*now)\b"""
        )
        private val NON_ALNUM_REGEX = Regex("""[^\p{L}\p{N}\s]+""")
        private val MULTI_SPACE_REGEX = Regex("""\s+""")
        private val VERSION_QUALIFIERS = listOf(
            "remix", "live", "acoustic", "instrumental", "karaoke", "sped up", "slowed", "nightcore",
            "demo", "cover", "edit", "mix", "unplugged", "orchestral", "piano",
            "reprise", "lofi", "lo-fi", "lo fi", "8d", "reverb", "mashup", "tribute",
            "acapella", "a cappella", "extended", "dub", "parody", "inst",
        )
        private val VERSION_PATTERNS = VERSION_QUALIFIERS.map { Regex("""\b${Regex.escape(it)}\b""") }
        private val ARTIST_STOP_WORDS = setOf("the", "and", "feat", "ft", "featuring", "with", "x", "of")

        fun hasVersionMismatch(
            targetTitle: String,
            candidateTitle: String,
            allowRenditionFallback: Boolean = false,
        ): Boolean {
            val q = targetTitle.lowercase().replace('-', ' ')
            val c = candidateTitle.lowercase().replace('-', ' ')
            // Karaoke/instrumental/cover catalogue rows may fall back to the
            // original recording; the reverse stays a mismatch.
            val fallback = setOf("karaoke", "instrumental", "cover", "tribute", "inst", "version")
            return VERSION_QUALIFIERS.any { word ->
                val pattern = Regex("""\b${Regex.escape(word)}\b""")
                val inTarget = pattern.containsMatchIn(q)
                val inCandidate = pattern.containsMatchIn(c)
                when {
                    inTarget == inCandidate -> false
                    inTarget && !inCandidate && allowRenditionFallback && word in fallback -> false
                    else -> true
                }
            }
        }

        fun cleanCoreTitle(raw: String): String {
            val beforePipe = raw
                .substringBefore(" | ")
                .substringBefore("｜")
                .substringBefore(" // ")
                .substringBefore(" - Full ")
                .replace(TRAILING_ELLIPSIS_REGEX, "")
            return beforePipe
                .replace(SOUNDTRACK_PARENS_REGEX, " ")
                .replace(NOISE_PARENS_REGEX, " ")
                .replace(INLINE_NOISE_REGEX, " ")
                .replace(MULTI_SPACE_REGEX, " ")
                .trim()
                .ifBlank { raw.trim() }
        }

        fun normalizeToken(raw: String): String {
            return cleanCoreTitle(raw)
                .replace(TOPIC_SUFFIX_REGEX, " ")
                .replace(NOISE_PARENS_REGEX, " ")
                .replace(INLINE_NOISE_REGEX, " ")
                .replace(NON_ALNUM_REGEX, " ")
                .replace(MULTI_SPACE_REGEX, " ")
                .trim()
                .lowercase()
        }

        fun scoreCandidate(
            targetTitle: String,
            targetArtists: List<String>,
            targetDurationSec: Int?,
            candidateTitle: String,
            candidateArtists: List<String>,
            candidateDurationSec: Int?,
            rawTargetTitle: String? = null,
            rawCandidateTitle: String? = null,
        ): Int {
            if (targetTitle.isEmpty() || candidateTitle.isEmpty()) return 0

            val versionTarget = rawTargetTitle?.takeIf { it.isNotBlank() } ?: targetTitle
            val versionCandidate = rawCandidateTitle?.takeIf { it.isNotBlank() } ?: candidateTitle
            val renditionFallback = targetArtists.any {
                com.mochyy.mochymusic.module.TrackMatcher.isRenditionProviderArtist(it)
            } || Regex("""\b(karaoke|instrumental|cover|tribute)\b""")
                .containsMatchIn(versionTarget.lowercase())
            if (hasVersionMismatch(versionTarget, versionCandidate, renditionFallback)) return 0

            // Try TrackMatcher first (handles channel/label artists, truncation, transliteration,
            // and relaxed duration for channel/label tracks with strong title match).
            val matcherQuery = com.mochyy.mochymusic.module.TrackQuery(
                title = versionTarget,
                artists = targetArtists,
                durationMs = targetDurationSec?.toLong()?.times(1000L),
            )
            val matcherCandidate = com.mochyy.mochymusic.module.CatalogTrack(
                id = "local_eval",
                title = versionCandidate,
                artist = candidateArtists.joinToString(", "),
                durationMs = candidateDurationSec?.toLong()?.times(1000L),
            )
            val matcherScore = com.mochyy.mochymusic.module.TrackMatcher.score(matcherQuery, matcherCandidate)
            if (matcherScore >= 0.75f) {
                return (matcherScore * 100f).toInt().coerceIn(75, 100)
            }

            if (targetDurationSec != null && candidateDurationSec != null && targetDurationSec > 0 && candidateDurationSec > 0) {
                if (abs(targetDurationSec - candidateDurationSec) > 12) return 0
            }

            val targetWords = targetTitle.split(" ").filter { it.isNotEmpty() }.let { words ->
                words.filter { it.length >= 2 }.ifEmpty { words }
            }.toSet()
            val candWords = candidateTitle.split(" ").filter { it.isNotEmpty() }.let { words ->
                words.filter { it.length >= 2 }.ifEmpty { words }
            }.toSet()
            val unionSize = (targetWords union candWords).size
            val jaccard = if (unionSize > 0) {
                (targetWords intersect candWords).size.toFloat() / unionSize.toFloat()
            } else {
                0f
            }

            val titleScore = when {
                candidateTitle == targetTitle -> 60
                jaccard >= 0.85f -> 52
                jaccard >= 0.72f -> 45
                else -> 0
            }
            if (titleScore == 0) return 0

            val cleanTargetArtists = targetArtists.filter {
                it.isNotEmpty() && it != "unknown artist" && it != "various artists"
            }
            val cleanCandArtists = candidateArtists.filter {
                it.isNotEmpty() && it != "unknown artist" && it != "various artists"
            }
            val skipArtistForChannel = cleanTargetArtists.isEmpty() ||
                com.mochyy.mochymusic.module.TrackMatcher.isChannelOrLabelArtist(cleanTargetArtists)

            val artistScore = if (skipArtistForChannel) {
                15
            } else {
                if (cleanCandArtists.isEmpty()) return 0
                val matched = cleanTargetArtists.any { t ->
                    val tTokens = t.split(" ").filter { it.isNotEmpty() && it !in ARTIST_STOP_WORDS }.toSet()
                    cleanCandArtists.any { c ->
                        if (c == t) return@any true
                        val cTokens = c.split(" ").filter { it.isNotEmpty() && it !in ARTIST_STOP_WORDS }.toSet()
                        if (tTokens.isEmpty() || cTokens.isEmpty()) return@any false
                        val shared = (tTokens intersect cTokens).size
                        shared.toFloat() / tTokens.size.toFloat() >= 0.67f &&
                            shared.toFloat() / cTokens.size.toFloat() >= 0.5f
                    }
                }
                if (matched) 25 else return 0
            }

            val durationScore = if (
                targetDurationSec != null &&
                candidateDurationSec != null &&
                targetDurationSec > 0 &&
                candidateDurationSec > 0
            ) {
                val diff = abs(targetDurationSec - candidateDurationSec)
                when {
                    diff > 12 -> return 0
                    diff <= 4 -> 15
                    diff <= 8 -> 10
                    else -> 5
                }
            } else {
                5
            }

            return titleScore + artistScore + durationScore
        }
    }
}
