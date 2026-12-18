package com.mochyy.mochymusic.module

import kotlin.math.abs

/** A song in a service's catalog, as its search returns it. */
class CatalogTrack(
    val id: String,
    val title: String,
    /** every credited artist, as one line ("benny blanco, Halsey & Khalid") */
    val artist: String,
    val album: String? = null,
    val durationMs: Long? = null,
    val isrc: String? = null,
)

/**
 * Finds the catalog song that is the same recording as the one Mochy is playing, for any
 * module. Shared so every source matches alike. Titles are
 * compared without the decorations sources add ("feat.", "Remastered", "Official Video"), but the
 * words that make it a different recording (remix, live, acoustic, sped up...) count against it.
 */
object TrackMatcher {

    private val versionWords = listOf(
        "remix", "live", "acoustic", "instrumental", "karaoke", "sped up", "slowed", "nightcore",
        "demo", "cover", "edit", "mix", "version", "unplugged", "orchestral", "piano",
        "reprise", "lofi", "lo-fi", "8d", "reverb", "mashup", "tribute", "acapella",
        "a cappella", "extended", "dub", "parody", "inst",
    )
    private val versionPatterns = versionWords.map { Regex("""\b${Regex.escape(it)}\b""") }
    private val artistStopWords = setOf("the", "and", "feat", "ft", "featuring", "with", "x", "of")

    private fun exactSourceIdMatches(sourceId: String?, candidateId: String): Boolean {
        val raw = sourceId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val stripped = raw.substringAfter(':', raw)
        return candidateId == raw || candidateId == stripped
    }

    class Scored(val track: CatalogTrack, val score: Float)

    fun best(query: TrackQuery, candidates: List<CatalogTrack>): Scored? = ranked(query, candidates).firstOrNull()

    /**
     * Every acceptable match, best first. Exact source ID or ISRC matches take top priority;
     * otherwise title, artist, version qualifiers, and duration must all align strongly.
     */
    fun ranked(query: TrackQuery, candidates: List<CatalogTrack>): List<Scored> {
        val isrc = query.isrc?.takeIf { it.isNotBlank() }
        val sourceId = query.sourceId?.takeIf { it.isNotBlank() }
        val scored = candidates.map { song ->
            val matchScore = when {
                exactSourceIdMatches(sourceId, song.id) -> 1f
                isrc != null && song.isrc.equals(isrc, ignoreCase = true) -> 1f
                else -> score(query, song)
            }
            Scored(song, matchScore)
        }
        return scored
            .filter { it.score >= 0.75f }
            .sortedWith(
                compareByDescending<Scored> { exactSourceIdMatches(sourceId, it.track.id) }
                    .thenByDescending { isrc != null && it.track.isrc.equals(isrc, ignoreCase = true) }
                    .thenByDescending { it.score }
            )
    }

    fun score(query: TrackQuery, song: CatalogTrack): Float {
        if (exactSourceIdMatches(query.sourceId, song.id)) return 1f

        val qRaw = query.title.lowercase()
        val sRaw = song.title.lowercase()
        if (versionPatterns.any { it.containsMatchIn(qRaw) != it.containsMatchIn(sRaw) }) {
            return 0f
        }

        val qTitle = core(query.title)
        val sTitle = core(song.title)
        if (qTitle.isEmpty() || sTitle.isEmpty()) return 0f
        val title = similarity(qTitle, sTitle)
        if (title < 0.72f) return 0f

        val songArtists = words(song.artist).filterNot { it in artistStopWords }.toSet()
        val cleanQueryArtists = query.artists
            .map { a -> words(a).filterNot { it in artistStopWords } }
            .filter { it.isNotEmpty() }

        val artist = if (cleanQueryArtists.isEmpty()) {
            0.5f
        } else {
            if (songArtists.isEmpty()) return 0f
            val primaryWords = cleanQueryArtists.first()
            val primaryOverlap = primaryWords.count { it in songArtists }.toFloat() / primaryWords.size
            val bestOverlap = cleanQueryArtists.maxOf { w ->
                w.count { it in songArtists }.toFloat() / w.size
            }
            if (primaryOverlap < 0.5f && bestOverlap < 0.67f) return 0f
            maxOf(primaryOverlap, bestOverlap)
        }
        if (artist < 0.5f) return 0f

        val wantMs = query.durationMs
        val haveMs = song.durationMs
        val duration = if (wantMs != null && wantMs > 0L && haveMs != null && haveMs > 0L) {
            val diff = abs(wantMs - haveMs) / 1000f
            if (diff > 12f) return 0f
            when {
                diff <= 2f -> 1f
                else -> 1f - (diff - 2f) / 10f
            }
        } else {
            0.5f
        }

        return (0.5f * title + 0.35f * artist + 0.15f * duration).coerceIn(0f, 1f)
    }

    /** the title without what sources hang on it */
    fun core(title: String): String {
        var t = title.lowercase()
        t = t.replace(Regex("""[(\[](?:feat|ft|with|prod)\.?\s[^)\]]*[)\]]"""), " ")
        t = t.replace(Regex("""\s[-–]\s.*\b(?:remaster(?:ed)?|official|video|audio|lyrics?|visuali[sz]er|mv)\b.*$"""), " ")
        t = t.replace(Regex("""[(\[][^)\]]*\b(?:remaster(?:ed)?|official|video|audio|lyrics?|visuali[sz]er|mv|explicit|clean)\b[^)\]]*[)\]]"""), " ")
        t = t.replace(Regex("""\b(?:feat|ft)\.?\s.*$"""), " ")
        return words(t).joinToString(" ")
    }

    private fun words(text: String): List<String> =
        text.lowercase().split(Regex("""[^\p{L}\p{N}]+""")).filter { it.isNotEmpty() && it != "the" && it != "and" }

    private fun similarity(a: String, b: String): Float {
        if (a == b) return 1f
        val wa = a.split(' ').filter { it.isNotEmpty() }.toSet()
        val wb = b.split(' ').filter { it.isNotEmpty() }.toSet()
        if (wa.isEmpty() || wb.isEmpty()) return 0f
        return (wa intersect wb).size.toFloat() / (wa union wb).size
    }
}
