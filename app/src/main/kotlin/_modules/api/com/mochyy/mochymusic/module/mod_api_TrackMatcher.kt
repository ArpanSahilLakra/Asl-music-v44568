package com.mochyy.mochymusic.module

import java.text.Normalizer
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
        "demo", "cover", "edit", "mix", "unplugged", "orchestral", "piano",
        "reprise", "lofi", "lo-fi", "lo fi", "8d", "reverb", "mashup", "tribute", "acapella",
        "a cappella", "extended", "dub", "parody", "inst",
    )
    private val versionPatterns = versionWords.map { Regex("""\b${Regex.escape(it)}\b""") }
    private val artistStopWords = setOf("the", "and", "feat", "ft", "featuring", "with", "x", "of")

    private val channelOrLabelKeywords = setOf(
        "production", "productions", "music", "record", "records", "recording", "recordings",
        "official", "vevo", "topic", "film", "films", "entertainment", "studio", "studios",
        "present", "presents", "creation", "creations", "channel", "tv", "media", "digital",
        "worldwide", "company", "label", "labels", "series", "yrf", "beats", "sound", "sounds",
        "audio", "video", "videos", "vlogs", "hits", "jukebox", "nagpuri", "sadri", "bhojpuri",
        "santhali", "khortha", "unknown", "various",
    )
    private val tributeArtistMarkers = listOf("tribute", "karaoke", "made famous by", "cover band")

    // Karaoke/cover uploaders credited as the "artist" by catalogue metadata
    // (e.g. ytmusicapi: title "Stephen Sanchez - Until I Found You", artist "Sing King").
    // They are not the recording artist, so they must not gate artist matching.
    private val renditionProviderMarkers = listOf(
        "sing king", "karaoke", "tribute", "made famous by", "cover band",
        "backing track", "instrumental version", "piano karaoke",
    )

    fun isRenditionProviderArtist(artist: String): Boolean {
        val lower = artist.lowercase()
        return renditionProviderMarkers.any { it in lower }
    }

    /**
     * Catalogue rows often embed the real artist in the title ("Artist - Title")
     * while the artist field holds the uploader/channel. Split that out so search
     * and scoring use the real title/artist. Only splits on " - " when the left
     * side is a plausible artist (1-5 words, no version qualifier) and the right
     * side is non-empty; otherwise returns the query unchanged.
     */
    fun normalizeQuery(query: TrackQuery): TrackQuery {
        val dash = Regex("""\s+[-–—]\s+""").find(query.title) ?: return stripRenditionArtists(query)
        val left = query.title.substring(0, dash.range.first).trim()
        val right = query.title.substring(dash.range.last + 1).trim()
        val leftWords = words(left)
        val looksLikeArtist = leftWords.size in 1..5 && right.isNotEmpty() &&
            versionPatterns.none { it.containsMatchIn(left.lowercase()) }
        if (!looksLikeArtist) return stripRenditionArtists(query)
        val realArtists = query.artists.filterNot { isRenditionProviderArtist(it) }
        // Only trust the embedded artist when the credited artist is a rendition
        // provider / channel, or already overlaps the embedded name. Otherwise
        // "Title - Subtitle" style titles would lose their first half.
        val credited = realArtists.joinToString(" ").lowercase()
        val overlaps = leftWords.any { it.length > 2 && it in credited }
        if (realArtists.isNotEmpty() && !overlaps && !isChannelOrLabelArtist(query.artists)) {
            return stripRenditionArtists(query)
        }
        return query.copy(
            title = right,
            artists = (listOf(left) + realArtists).distinctBy { it.lowercase() },
        )
    }

    private fun stripRenditionArtists(query: TrackQuery): TrackQuery {
        val real = query.artists.filterNot { isRenditionProviderArtist(it) }
        return if (real.size == query.artists.size) query else query.copy(artists = real)
    }

    private val combiningMarksRegex = Regex("""\p{Mn}+""")
    private val pipeSplitRegex = Regex("""\s*(?:\||//|｜)\s*""")
    private val topicSuffixRegex = Regex("""(?i)\s*-\s*topic$""")
    private val trailingEllipsisRegex = Regex("""(?:\.\.\.|…)+$""")
    private val featBracketRegex = Regex("""(?i)[(\[](?:feat|ft|with|prod)\.?\s[^)\]]*[)\]]""")
    private val bracketGroupRegex = Regex("""[(\[][^)\]]*[)\]]""")
    private val bracketNoiseWordRegex = Regex(
        """(?i)\b(?:remaster(?:ed)?|official|video|audio|lyrics?|lyrical|visuali[sz]er|mv|explicit|clean|hd|4k|8k|uhd|hq|full\s*(?:song|video|audio)|music\s*video|video\s*song|audio\s*song|from|original\s*motion\s*picture|nagpuri|sadri|bhojpuri|hindi|punjabi|new|hit|latest)\b"""
    )
    private val trailingDashNoiseRegex = Regex(
        """(?i)\s[-–]\s.*\b(?:remaster(?:ed)?|official|video|audio|lyrics?|lyrical|visuali[sz]er|mv|full\s*(?:song|video|audio)|hd|4k)\b.*$"""
    )
    private val inlineNoisePhraseRegex = Regex(
        """(?i)\b(?:official\s*(?:music|lyric(?:s|al)?|hd|4k)?\s*(?:video|audio|song)?|full\s*(?:hd\s*)?(?:video|audio|song)|video\s*song|audio\s*song|lyrical\s*video|lyric\s*video|music\s*video|(?:new|latest|super\s*hit|hit)\s*(?:nagpuri|sadri|hindi|bhojpuri|punjabi|haryanvi)?\s*(?:video|song)(?:\s*\d{4})?|ultra\s*hd|4k\s*(?:video|song)?|hd\s*(?:video|song)?|out\s*now)\b"""
    )
    private val standaloneTagNoiseRegex = Regex("""(?i)\b(?:hd|hq|4k|8k|uhd|mv)\b""")
    private val artistTitleDashRegex = Regex("""\s[-–—]\s""")
    private val nonSongRightPrefixes = listOf(
        "from ", "feat ", "feat.", "ft ", "ft.", "with ", "prod ", "prod.", "official", "full ",
        "lyric", "video", "audio", "remaster", "remix", "live", "acoustic", "instrumental",
        "karaoke", "slowed", "sped up", "reverb", "version", "radio edit", "extended", "edit",
        "mix", "part ", "pt ", "pt.", "vol ", "vol.", "theme", "soundtrack", "ost",
    )

    private fun exactSourceIdMatches(sourceId: String?, candidateId: String): Boolean {
        val raw = sourceId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val stripped = raw.substringAfter(':', raw)
        return candidateId == raw || candidateId == stripped
    }

    class Scored(val track: CatalogTrack, val score: Float)

    fun best(query: TrackQuery, candidates: List<CatalogTrack>): Scored? = ranked(query, candidates).firstOrNull()

    /**
     * Every acceptable match, best first. Exact source ID or ISRC matches take top priority;
     * otherwise title, artist (unless channel/label), version qualifiers, and duration must align.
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

    fun isChannelOrLabelArtist(artists: List<String>): Boolean {
        val nonEmpty = artists
            .map { it.replace(topicSuffixRegex, "").trim() }
            .filter { it.isNotEmpty() }
        if (nonEmpty.isEmpty()) return false
        return nonEmpty.all { artist ->
            val lower = artist.lowercase()
            if (lower.endsWith("vevo") || lower.contains(" - topic")) return@all true
            val tokens = words(lower)
            tokens.isEmpty() || tokens.any { tok ->
                tok in channelOrLabelKeywords ||
                    tok.endsWith("production") ||
                    tok.endsWith("productions") ||
                    tok.endsWith("records") ||
                    tok.endsWith("music")
            }
        }
    }

    fun isTruncatedTitle(title: String): Boolean =
        trailingEllipsisRegex.containsMatchIn(title.trim())

    /**
     * Splits YouTube-style `"Artist - Song Title"` titles into `(artistPrefix, songPart)` while
     * leaving qualifier suffixes such as `"Song - Live"` or `"Song - From Movie"` intact.
     */
    internal fun splitArtistTitle(rawTitle: String): Pair<String, String>? {
        val base = foldUnicode(rawTitle)
            .split(pipeSplitRegex)
            .firstOrNull { it.isNotBlank() }
            ?.trim()
            ?: return null
        val match = artistTitleDashRegex.find(base) ?: return null
        val left = base.substring(0, match.range.first).trim()
        val right = base.substring(match.range.last + 1).trim()
        if (left.isEmpty() || right.isEmpty()) return null
        val leftWords = words(left)
        if (leftWords.isEmpty() || leftWords.size > 4) return null
        val leftLower = left.lowercase()
        if (versionPatterns.any { it.containsMatchIn(leftLower) } ||
            bracketNoiseWordRegex.containsMatchIn(leftLower)
        ) {
            return null
        }
        val rightLower = right.lowercase()
        if (rightLower.count { it.isLetter() } < 2) return null
        if (nonSongRightPrefixes.any { rightLower.startsWith(it) }) return null
        return left to right
    }

    /**
     * Builds deduplicated search queries to run against modules:
     * - `"Artist - Title"` YouTube titles: prioritizes the parsed song title (+ artist/prefix).
     * - Normal artists: `cleanedTitle + firstArtist`, then `cleanedTitle` only.
     * - Channel/label artists: `cleanedTitle` only first, then deduplicated/spelling variants, then `cleanedTitle + firstArtist`.
     * - Truncated titles (`…` / `...`): also tries dropping a potentially mid-cut trailing token.
     */
    fun searchQueries(rawTrack: TrackQuery): List<String> {
        val track = normalizeQuery(rawTrack)
        val cleanTitle = core(track.title)
        if (cleanTitle.isBlank()) return emptyList()
        val firstArtist = track.artists
            .firstOrNull()
            ?.replace(topicSuffixRegex, "")
            ?.trim()
            ?.takeIf { it.isNotEmpty() && !it.equals("Unknown Artist", ignoreCase = true) }
            .orEmpty()
        val channelArtist = isChannelOrLabelArtist(track.artists)
        val split = splitArtistTitle(track.title)
        val cleanSplitPrefix = split?.first?.let { words(it).joinToString(" ") }.orEmpty()
        val cleanSplitTitle = split?.second?.let { core(it) }.orEmpty()
        val titleWithArtist = "$cleanTitle $firstArtist".trim()
        val baseTitleForVariants = cleanSplitTitle.ifBlank { cleanTitle }
        val spellingVariants = spellingQueryVariants(baseTitleForVariants)
        val truncatedTrimmed = if (isTruncatedTitle(track.title)) {
            val parts = baseTitleForVariants.split(' ').filter { it.isNotEmpty() }
            if (parts.size >= 3) parts.dropLast(1).joinToString(" ") else null
        } else {
            null
        }
        val rawList = buildList {
            if (cleanSplitTitle.isNotBlank() && cleanSplitTitle != cleanTitle) {
                if (firstArtist.isNotBlank() && !channelArtist) {
                    add("$cleanSplitTitle $firstArtist".trim())
                } else if (cleanSplitPrefix.isNotBlank()) {
                    add("$cleanSplitTitle $cleanSplitPrefix".trim())
                }
                add(cleanSplitTitle)
            }
            if (channelArtist) {
                add(cleanTitle)
                spellingVariants.forEach(::add)
                truncatedTrimmed?.let(::add)
                if (titleWithArtist.isNotBlank() && titleWithArtist != cleanTitle) {
                    add(titleWithArtist)
                }
            } else {
                if (titleWithArtist.isNotBlank()) add(titleWithArtist)
                if (cleanTitle != titleWithArtist) add(cleanTitle)
                spellingVariants.forEach(::add)
                truncatedTrimmed?.let(::add)
            }
        }
        return rawList.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(4)
    }

    /** Collapses consecutive repeated words ("guiya guiya" -> "guiya") for cleaner catalog search. */
    internal fun collapseConsecutiveDuplicateWords(text: String): String {
        val tokens = text.trim().split(Regex("""\s+""")).filter { it.isNotEmpty() }
        if (tokens.size <= 1) return text.trim()
        val out = ArrayList<String>(tokens.size)
        for (tok in tokens) {
            if (out.isEmpty() || !out.last().equals(tok, ignoreCase = true)) {
                out.add(tok)
            }
        }
        return out.joinToString(" ")
    }

    /**
     * Generates up to 2 fuzzy spelling variants for regional/transliterated titles:
     * deduplicated consecutive repeats and common swaps (oi <-> oye, guiya <-> guiyan).
     */
    internal fun spellingQueryVariants(cleanTitle: String): List<String> {
        val normalized = cleanTitle.trim()
        if (normalized.isEmpty()) return emptyList()
        val variants = mutableListOf<String>()

        val deduped = collapseConsecutiveDuplicateWords(normalized)
        if (!deduped.equals(normalized, ignoreCase = true)) {
            variants.add(deduped)
        }

        val oiSwapped = deduped.split(' ').map { tok ->
            when {
                tok.equals("moi", ignoreCase = true) -> "moye"
                tok.equals("moye", ignoreCase = true) -> "moi"
                else -> tok
            }
        }.joinToString(" ")
        if (!oiSwapped.equals(deduped, ignoreCase = true) && !oiSwapped.equals(normalized, ignoreCase = true)) {
            variants.add(oiSwapped)
        }

        if (variants.size < 2) {
            val nasalSwapped = deduped.split(' ').map { tok ->
                when {
                    tok.equals("guiyan", ignoreCase = true) -> "guiya"
                    tok.equals("guiya", ignoreCase = true) -> "guiyan"
                    else -> tok
                }
            }.joinToString(" ")
            if (!nasalSwapped.equals(deduped, ignoreCase = true) && !nasalSwapped.equals(normalized, ignoreCase = true)) {
                variants.add(nasalSwapped)
            }
        }

        return variants.distinct().take(2)
    }

    fun score(rawQuery: TrackQuery, song: CatalogTrack): Float {
        val query = normalizeQuery(rawQuery)
        if (exactSourceIdMatches(query.sourceId, song.id)) return 1f
        val qIsrc = query.isrc?.takeIf { it.isNotBlank() }
        if (qIsrc != null && song.isrc.equals(qIsrc, ignoreCase = true)) return 1f

        val qRaw = query.title.lowercase().replace('-', ' ')
        val sRaw = song.title.lowercase().replace('-', ' ')
        // A rendition (karaoke/instrumental/cover) catalogue row may fall back to
        // the original recording — that is the song the user searched for — but an
        // original must never silently resolve to a rendition.
        val renditionFallbackWords = setOf("karaoke", "instrumental", "cover", "tribute", "inst")
        val queryIsRendition = renditionFallbackWords.any { w ->
            Regex("""\b${Regex.escape(w)}\b""").containsMatchIn(qRaw)
        } || rawQuery.artists.any { isRenditionProviderArtist(it) }
        val fallbackPatterns = (renditionFallbackWords + "version").map {
            Regex("""\b${Regex.escape(it)}\b""")
        }
        if (versionPatterns.any { pattern ->
                val inQuery = pattern.containsMatchIn(qRaw)
                val inSong = pattern.containsMatchIn(sRaw)
                when {
                    inQuery == inSong -> false
                    // rendition -> original fallback, only for rendition qualifiers
                    inQuery && !inSong && queryIsRendition &&
                        fallbackPatterns.any { it.pattern == pattern.pattern } -> false
                    else -> true
                }
            }
        ) {
            return 0f
        }

        val songArtistLower = song.artist.lowercase()
        val queryContextLower = "${query.title} ${query.artists.joinToString(" ")}".lowercase()
        if (tributeArtistMarkers.any { marker -> marker in songArtistLower && marker !in queryContextLower }) {
            return 0f
        }

        val truncated = isTruncatedTitle(query.title)
        val qTitle = core(query.title)
        val sTitle = core(song.title)
        if (qTitle.isEmpty() || sTitle.isEmpty()) return 0f

        val songArtists = words(song.artist).filterNot { it in artistStopWords }.toSet()
        val cleanQueryArtists = query.artists
            .map { a -> words(a).filterNot { it in artistStopWords } }
            .filter { it.isNotEmpty() }
        val split = splitArtistTitle(query.title)
        val splitPrefixWords = split?.first
            ?.let { words(it).filterNot { w -> w in artistStopWords } }
            ?.takeIf { it.isNotEmpty() }
        val splitRightTitle = split?.second?.let(::core)?.takeIf { it.isNotEmpty() }
        val sTitleWords = words(sTitle).toSet()

        val queryArtistOverlap = if (cleanQueryArtists.isEmpty() || songArtists.isEmpty()) {
            0f
        } else {
            val primaryOverlap = artistOverlap(cleanQueryArtists.first(), songArtists)
            val bestOverlap = cleanQueryArtists.maxOf { w -> artistOverlap(w, songArtists) }
            if (primaryOverlap >= 0.5f || bestOverlap >= 0.67f) maxOf(primaryOverlap, bestOverlap) else 0f
        }
        val prefixArtistOverlap = if (splitPrefixWords == null || songArtists.isEmpty()) {
            0f
        } else {
            artistOverlap(splitPrefixWords, songArtists)
        }
        val prefixInSongTitle = splitPrefixWords != null &&
            splitPrefixWords.all { pw -> pw in sTitleWords || sTitleWords.any { sw -> tokenSimilarity(pw, sw) >= 0.9f } }

        val fullTitleSim = titleSimilarity(qTitle, sTitle, queryTruncated = truncated)
        val useSplitRight = splitRightTitle != null &&
            splitRightTitle != qTitle &&
            (queryArtistOverlap >= 0.5f || prefixArtistOverlap >= 0.67f || prefixInSongTitle)
        val title = if (useSplitRight) {
            maxOf(fullTitleSim, titleSimilarity(splitRightTitle, sTitle, queryTruncated = truncated))
        } else {
            fullTitleSim
        }
        if (title < 0.72f) return 0f

        val skipArtistRequirement = cleanQueryArtists.isEmpty() || isChannelOrLabelArtist(query.artists)
        val artist = when {
            queryArtistOverlap >= 0.5f -> queryArtistOverlap
            skipArtistRequirement && prefixArtistOverlap >= 0.67f -> prefixArtistOverlap
            skipArtistRequirement -> 0.75f
            split != null && prefixArtistOverlap >= 0.67f && title >= 0.85f && query.title.contains(split.first, ignoreCase = true) -> prefixArtistOverlap
            else -> return 0f
        }

        val wantMs = query.durationMs
        val haveMs = song.durationMs
        val hasDuration = wantMs != null && wantMs > 0L && haveMs != null && haveMs > 0L
        val channelArtist = isChannelOrLabelArtist(query.artists)
        // Relax the strict 12s duration gate ONLY for channel/label/production artists with a very
        // strong title match (handles music-video intros/outros such as 4:06 audio vs 5:38 video).
        // Normal artist tracks always stay strictly within 12s to block live/remix/wrong cuts.
        val canRelaxDuration = channelArtist && title >= 0.90f
        val duration = if (hasDuration) {
            val diff = abs(wantMs - haveMs) / 1000f
            when {
                diff <= 2f -> 1f
                diff <= STRICT_DURATION_DIFF_SEC -> 1f - (diff - 2f) / 10f
                canRelaxDuration && diff <= RELAXED_DURATION_DIFF_SEC -> {
                    val ratio = (diff - STRICT_DURATION_DIFF_SEC) / (RELAXED_DURATION_DIFF_SEC - STRICT_DURATION_DIFF_SEC)
                    (0.35f - ratio * 0.15f).coerceIn(0.20f, 0.35f)
                }
                else -> return 0f
            }
        } else {
            0.5f
        }

        if (skipArtistRequirement && prefixArtistOverlap < 0.67f) {
            val minTitleForChannel = if (hasDuration) 0.78f else 0.85f
            if (title < minTitleForChannel) return 0f
            return (0.75f * title + 0.25f * duration).coerceIn(0f, 1f)
        }

        return (0.5f * title + 0.35f * artist + 0.15f * duration).coerceIn(0f, 1f)
    }

    /** the title without what sources hang on it */
    fun core(title: String): String {
        var t = foldUnicode(title).lowercase()
        t = t.replace(trailingEllipsisRegex, "")
        // Keep the primary segment before YouTube metadata pipes/slashes
        val segments = t.split(pipeSplitRegex)
        t = segments.firstOrNull { it.isNotBlank() } ?: t
        t = t.replace(featBracketRegex, " ")
        t = t.replace(trailingDashNoiseRegex, " ")
        // Strip bracketed noise only if it doesn't carry a version qualifier (remix/live/acoustic...)
        t = bracketGroupRegex.replace(t) { match ->
            val inside = match.value
            val hasVersion = versionPatterns.any { it.containsMatchIn(inside.replace('-', ' ')) }
            if (!hasVersion && bracketNoiseWordRegex.containsMatchIn(inside)) " " else inside
        }
        t = t.replace(Regex("""\b(?:feat|ft)\.?\s.*$"""), " ")
        t = t.replace(inlineNoisePhraseRegex, " ")
        t = t.replace(standaloneTagNoiseRegex, " ")
        return words(t).joinToString(" ")
    }

    private fun artistOverlap(queryWords: List<String>, songArtists: Set<String>): Float {
        if (queryWords.isEmpty() || songArtists.isEmpty()) return 0f
        var matched = 0f
        for (qw in queryWords) {
            when {
                qw in songArtists -> matched += 1f
                songArtists.any { sw -> tokenSimilarity(qw, sw) >= 0.9f } -> matched += 0.92f
            }
        }
        return (matched / queryWords.size).coerceIn(0f, 1f)
    }

    private fun titleSimilarity(a: String, b: String, queryTruncated: Boolean = false): Float {
        if (a == b) return 1f
        val wa = a.split(' ').filter { it.isNotEmpty() }
        val wb = b.split(' ').filter { it.isNotEmpty() }
        if (wa.isEmpty() || wb.isEmpty()) return 0f

        val setA = wa.distinct()
        val setB = wb.distinct()

        // Ordered prefix + truncated last-word match for truncated YouTube titles ("KHOJO NA MOI GUIYA GUIY...")
        if (queryTruncated) {
            val prefixScore = truncatedPrefixSimilarity(wa, wb)
            if (prefixScore >= 0.78f) return prefixScore
        }

        // Exact + transliteration-aware symmetric word coverage
        var scoreA = 0f
        for (tokA in setA) {
            val best = setB.maxOf { tokB -> tokenSimilarity(tokA, tokB) }
            scoreA += if (best >= 0.85f) best else 0f
        }
        var scoreB = 0f
        for (tokB in setB) {
            val best = setA.maxOf { tokA -> tokenSimilarity(tokA, tokB) }
            scoreB += if (best >= 0.85f) best else 0f
        }
        val symCoverage = (scoreA / setA.size + scoreB / setB.size) / 2f
        val unionApprox = (setA.size + setB.size - minOf(scoreA, scoreB)).coerceAtLeast(1f)
        val fuzzyJaccard = minOf(scoreA, scoreB) / unionApprox
        var bestScore = maxOf(fuzzyJaccard, symCoverage * 0.94f)

        // Compound split/joined match ("khojo na" vs "khojona")
        val joinedA = transliterationVariants(wa.joinToString(""))
        val joinedB = transliterationVariants(wb.joinToString(""))
        if (joinedA.any { it.length >= 6 && it in joinedB }) {
            bestScore = maxOf(bestScore, 0.95f)
        }
        return bestScore.coerceIn(0f, 1f)
    }

    private fun truncatedPrefixSimilarity(queryTokens: List<String>, candidateTokens: List<String>): Float {
        if (queryTokens.isEmpty() || candidateTokens.isEmpty()) return 0f
        val allExceptLast = queryTokens.dropLast(1)
        val lastQuery = queryTokens.last()

        // Case 1: query cut mid-word on a repeated/matching token ("khojo na moi guiya guiy..." vs "khojo na moi guiya")
        if (allExceptLast.isNotEmpty() && lastQuery.length >= 3) {
            val lastMatchesEarlierOrCand = candidateTokens.any { c -> tokenStartsWithPrefix(c, lastQuery) }
            if (lastMatchesEarlierOrCand && allExceptLast.size <= candidateTokens.size) {
                var prefixHits = 0f
                for (i in allExceptLast.indices) {
                    val sim = tokenSimilarity(allExceptLast[i], candidateTokens[i])
                    if (sim < 0.85f) return 0f
                    prefixHits += sim
                }
                val dedupCandCount = candidateTokens.distinct().size
                val dedupQueryPrefixCount = (allExceptLast + candidateTokens.firstOrNull { c ->
                    tokenStartsWithPrefix(c, lastQuery)
                }).filterNotNull().distinct().size
                if (dedupQueryPrefixCount >= dedupCandCount - 1) {
                    return (0.90f * (prefixHits / allExceptLast.size)).coerceIn(0f, 0.95f)
                }
            }
        }

        // Case 2: query tokens match leading prefix of candidate tokens in order
        if (queryTokens.size <= candidateTokens.size && queryTokens.size >= 2) {
            var hits = 0f
            for (i in queryTokens.indices) {
                val qt = queryTokens[i]
                val ct = candidateTokens[i]
                val sim = if (i == queryTokens.lastIndex && qt.length >= 3 && tokenStartsWithPrefix(ct, qt)) {
                    0.92f
                } else {
                    tokenSimilarity(qt, ct)
                }
                if (sim < 0.85f) return 0f
                hits += sim
            }
            val ratio = queryTokens.size.toFloat() / candidateTokens.size.toFloat()
            if (ratio >= 0.5f) {
                return ((hits / queryTokens.size) * (0.82f + 0.14f * ratio)).coerceIn(0f, 0.96f)
            }
        }
        return 0f
    }

    private fun tokenStartsWithPrefix(candidate: String, prefix: String): Boolean {
        if (candidate.startsWith(prefix)) return true
        val candVariants = transliterationVariants(candidate)
        val prefVariants = transliterationVariants(prefix)
        return candVariants.any { cv -> prefVariants.any { pv -> pv.isNotEmpty() && cv.startsWith(pv) } }
    }

    internal fun tokenSimilarity(a: String, b: String): Float {
        if (a == b) return 1f
        val va = transliterationVariants(a)
        val vb = transliterationVariants(b)
        if (va.any { it.isNotEmpty() && it in vb }) {
            return if (minOf(a.length, b.length) >= 3) 0.95f else 0.90f
        }
        // Trailing nasal 'n' variation common in Sadri/Nagpuri/Hindi ("guiyan" vs "guiya")
        if (a.length >= 4 && b.length >= 4) {
            val na = a.removeSuffix("n")
            val nb = b.removeSuffix("n")
            if (na == nb || transliterationVariants(na).any { it.isNotEmpty() && it in transliterationVariants(nb) }) {
                return 0.92f
            }
        }
        return 0f
    }

    private fun transliterationVariants(raw: String): Set<String> {
        val clean = foldUnicode(raw).lowercase().filter { it.isLetterOrDigit() }
        if (clean.isEmpty()) return emptySet()
        val variants = LinkedHashSet<String>(4)
        variants.add(transliterateNormalized(clean))
        variants.add(transliterateNormalized(collapseRepeats(clean)))
        // Alternate long-vowel variant so both "phool"/"phul" (oo->u) and "khojo"/"khojoo" (oo->o) match.
        if (clean.contains("oo")) {
            variants.add(transliterateNormalized(clean.replace("oo", "o")))
        }
        return variants
    }

    internal fun transliterationKey(raw: String): String {
        val clean = foldUnicode(raw).lowercase().filter { it.isLetterOrDigit() }
        if (clean.isEmpty()) return ""
        return transliterateNormalized(clean)
    }

    private fun transliterateNormalized(clean: String): String {
        var s = clean
        s = s.replace("chh", "ch")
        s = s.replace("ph", "f")
        s = s.replace("bh", "b")
        s = s.replace("gh", "g")
        s = s.replace("kh", "k")
        s = s.replace("dh", "d")
        s = s.replace("th", "t")
        s = s.replace("jh", "j")
        s = s.replace("sh", "s")
        s = s.replace("gw", "gu")
        s = s.replace('z', 'j')
        s = s.replace('v', 'w')
        s = s.replace("aa", "a")
        s = s.replace("ee", "i").replace("ii", "i")
        s = s.replace("oo", "u").replace("uu", "u")
        // Regional spelling swaps: "oye" <-> "oi" / "oy" (e.g., "moye" <-> "moi")
        s = s.replace("oye", "oi").replace("oy", "oi")
        s = s.replace("ae", "e").replace("ai", "e").replace("ay", "e").replace("ey", "e").replace("ei", "e")
        s = s.replace("au", "o").replace("aw", "o").replace("ow", "o")
        return collapseRepeats(s)
    }

    private fun collapseRepeats(s: String): String {
        val sb = StringBuilder(s.length)
        var prev: Char? = null
        for (ch in s) {
            if (ch != prev) {
                sb.append(ch)
                prev = ch
            }
        }
        return sb.toString()
    }

    private fun foldUnicode(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFKD).replace(combiningMarksRegex, "")

    private fun words(text: String): List<String> =
        text.lowercase().split(Regex("""[^\p{L}\p{N}]+""")).filter { it.isNotEmpty() && it != "the" && it != "and" }

    private fun similarity(a: String, b: String): Float = titleSimilarity(a, b, queryTruncated = false)

    private const val STRICT_DURATION_DIFF_SEC = 12f
    private const val RELAXED_DURATION_DIFF_SEC = 120f
}
