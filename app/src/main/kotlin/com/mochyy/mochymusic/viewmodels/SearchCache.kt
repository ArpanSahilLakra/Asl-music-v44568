package com.mochyy.mochymusic.viewmodels

import com.music.innertube.models.YTItem
import com.music.innertube.pages.SearchSummaryPage
import com.mochyy.mochymusic.db.entities.SearchHistory
import com.mochyy.mochymusic.models.ItemsPage
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

enum class RankedSuggestionKind {
    HISTORY,
    SUGGESTED,
}

data class RankedSuggestion(
    val query: String,
    val kind: RankedSuggestionKind,
    val historyEntry: SearchHistory? = null,
)

data class ListeningAffinity(
    val label: String,
    val playCount: Int = 1,
    val recencyScore: Int = 0,
    val skipPenalty: Int = 0,
)

/**
 * In-memory LRU + TTL cache (30 entries per bucket, 5-minute TTL) for search suggestions
 * and search result pages, plus on-device ranked suggestion merging and taste prediction.
 */
@Singleton
class SearchCache @Inject constructor() {

    data class SuggestionEntry(
        val suggestions: List<String>,
        val items: List<YTItem>,
        val isFromLink: Boolean,
        val rankedSuggestions: List<RankedSuggestion> = emptyList(),
    )

    private data class TimedValue<V>(
        val value: V,
        val expiresAtMs: Long,
    )

    private class LruTtlMap<V>(
        private val maxEntries: Int = MAX_ENTRIES,
        private val ttlMs: Long = TTL_MS,
    ) {
        private val map = object : LinkedHashMap<String, TimedValue<V>>(maxEntries + 2, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TimedValue<V>>?): Boolean {
                return size > maxEntries
            }
        }

        @Synchronized
        fun get(key: String): V? {
            val entry = map[key] ?: return null
            if (System.currentTimeMillis() > entry.expiresAtMs) {
                map.remove(key)
                return null
            }
            return entry.value
        }

        @Synchronized
        fun put(key: String, value: V) {
            map[key] = TimedValue(value, System.currentTimeMillis() + ttlMs)
        }

        @Synchronized
        fun clear() {
            map.clear()
        }
    }

    private val suggestionCache = LruTtlMap<SuggestionEntry>()
    private val summaryCache = LruTtlMap<SearchSummaryPage>()
    private val filterPageCache = LruTtlMap<ItemsPage>()

    fun getSuggestions(key: String): SuggestionEntry? = suggestionCache.get(normalizeKey(key))

    fun putSuggestions(key: String, entry: SuggestionEntry) {
        suggestionCache.put(normalizeKey(key), entry)
    }

    fun getSummary(key: String): SearchSummaryPage? = summaryCache.get(normalizeKey(key))

    fun putSummary(key: String, page: SearchSummaryPage) {
        summaryCache.put(normalizeKey(key), page)
    }

    fun getFilterPage(key: String): ItemsPage? = filterPageCache.get(normalizeKey(key))

    fun putFilterPage(key: String, page: ItemsPage) {
        filterPageCache.put(normalizeKey(key), page)
    }

    fun clearAll() {
        suggestionCache.clear()
        summaryCache.clear()
        filterPageCache.clear()
    }

    /**
     * Merges into one de-duplicated, locally ranked list (at most [maxResults] = 8):
     * a. YouTube Music suggestions,
     * b. the user's past searches starting with or containing [typedQuery],
     * c. artists/songs the user played often or recently,
     * d. optional BYOK AI completions for vague queries.
     *
     * Score = match quality + play count + recency - quick-skip penalty.
     */
    fun mergeAndRankSuggestions(
        typedQuery: String,
        remoteSuggestions: List<String>,
        historyEntries: List<SearchHistory>,
        listeningAffinities: List<ListeningAffinity>,
        aiCompletions: List<String> = emptyList(),
        maxResults: Int = MAX_RANKED_SUGGESTIONS,
    ): List<RankedSuggestion> {
        val needle = typedQuery.trim().lowercase(Locale.ROOT)
        if (needle.isEmpty()) return emptyList()

        data class ScoredCandidate(
            var query: String,
            var kind: RankedSuggestionKind,
            var historyEntry: SearchHistory?,
            var score: Int,
        )

        val merged = LinkedHashMap<String, ScoredCandidate>()

        fun matchQuality(candidateLower: String): Int = when {
            candidateLower == needle -> 130
            candidateLower.startsWith(needle) -> 115
            candidateLower.split(' ', '-', '(', ')', '/', '&').any { it.startsWith(needle) } -> 82
            candidateLower.contains(needle) -> 48
            else -> 0
        }

        // Index listening affinities by lowercase label so history & remote suggestions also benefit from play/skip signals
        val affinityByLower = HashMap<String, ListeningAffinity>(listeningAffinities.size)
        for (aff in listeningAffinities) {
            val key = aff.label.trim().lowercase(Locale.ROOT)
            if (key.length < 2) continue
            val prev = affinityByLower[key]
            affinityByLower[key] = if (prev == null) {
                aff
            } else {
                prev.copy(
                    playCount = prev.playCount + aff.playCount,
                    recencyScore = maxOf(prev.recencyScore, aff.recencyScore),
                    skipPenalty = maxOf(prev.skipPenalty, aff.skipPenalty),
                )
            }
        }

        fun upsert(
            rawQuery: String,
            kind: RankedSuggestionKind,
            historyEntry: SearchHistory?,
            score: Int,
        ) {
            val clean = rawQuery.trim()
            if (clean.length < 2) return
            val key = clean.lowercase(Locale.ROOT)
            val existing = merged[key]
            if (existing == null) {
                merged[key] = ScoredCandidate(clean, kind, historyEntry, score)
            } else {
                // Keep HISTORY marker when a query appears in both history and suggestions
                if (kind == RankedSuggestionKind.HISTORY && existing.kind != RankedSuggestionKind.HISTORY) {
                    existing.kind = RankedSuggestionKind.HISTORY
                    existing.historyEntry = historyEntry
                }
                existing.score = maxOf(existing.score, score) + 12
            }
        }

        // b. User's past searches starting with or containing the typed query
        historyEntries.forEachIndexed { idx, entry ->
            val lower = entry.query.trim().lowercase(Locale.ROOT)
            val mq = matchQuality(lower)
            if (mq > 0) {
                val recencyBoost = ((historyEntries.size - idx).coerceAtLeast(1) * 5).coerceAtMost(35)
                val aff = affinityByLower[lower]
                val playBoost = ((aff?.playCount ?: 0) * 4).coerceAtMost(24)
                val skipPenalty = aff?.skipPenalty ?: 0
                upsert(
                    rawQuery = entry.query,
                    kind = RankedSuggestionKind.HISTORY,
                    historyEntry = entry,
                    score = mq + recencyBoost + playBoost + 18 - skipPenalty,
                )
            }
        }

        // c. Artists / songs the user played often or recently
        for ((lower, aff) in affinityByLower) {
            val mq = matchQuality(lower)
            if (mq <= 0 || lower == needle) continue
            val playBoost = (aff.playCount * 6).coerceAtMost(42)
            val recencyBoost = aff.recencyScore.coerceAtMost(40)
            val total = mq + playBoost + recencyBoost - aff.skipPenalty
            if (total > 20) {
                upsert(
                    rawQuery = aff.label,
                    kind = RankedSuggestionKind.SUGGESTED,
                    historyEntry = null,
                    score = total,
                )
            }
        }

        // a. YouTube Music suggestions
        remoteSuggestions.forEachIndexed { idx, suggestion ->
            val lower = suggestion.trim().lowercase(Locale.ROOT)
            val mq = matchQuality(lower).coerceAtLeast(52)
            val positionBoost = ((remoteSuggestions.size - idx).coerceAtLeast(1) * 3).coerceAtMost(24)
            val aff = affinityByLower[lower]
            val affinityBoost = if (aff != null) {
                (aff.playCount * 4).coerceAtMost(25) + (aff.recencyScore / 2).coerceAtMost(20) - aff.skipPenalty
            } else {
                0
            }
            upsert(
                rawQuery = suggestion,
                kind = RankedSuggestionKind.SUGGESTED,
                historyEntry = null,
                score = mq + positionBoost + affinityBoost,
            )
        }

        // d. Optional BYOK AI completions for vague queries
        aiCompletions.forEachIndexed { idx, completion ->
            val posBoost = ((aiCompletions.size - idx).coerceAtLeast(1) * 3).coerceAtMost(15)
            upsert(
                rawQuery = completion,
                kind = RankedSuggestionKind.SUGGESTED,
                historyEntry = null,
                score = 68 + posBoost,
            )
        }

        return merged.values
            .sortedByDescending { it.score }
            .take(maxResults)
            .map { RankedSuggestion(query = it.query, kind = it.kind, historyEntry = it.historyEntry) }
    }

    /**
     * Builds "Based on what you listen to" entries (top artists/genres/tracks from local history)
     * for the empty search state, excluding items already shown in recent searches.
     */
    fun buildEmptyStateTasteSuggestions(
        historyQueries: List<String>,
        listeningAffinities: List<ListeningAffinity>,
        limit: Int = 6,
    ): List<String> {
        val historyLower = historyQueries.map { it.trim().lowercase(Locale.ROOT) }.toSet()
        val combined = LinkedHashMap<String, Pair<String, Int>>()
        for (aff in listeningAffinities) {
            val clean = aff.label.trim()
            if (clean.length < 2) continue
            val lower = clean.lowercase(Locale.ROOT)
            if (lower in historyLower) continue
            val score = (aff.playCount * 7).coerceAtMost(56) + aff.recencyScore.coerceAtMost(45) - aff.skipPenalty
            if (score <= 0) continue
            val prev = combined[lower]
            if (prev == null) {
                combined[lower] = clean to score
            } else {
                combined[lower] = prev.first to (prev.second + score)
            }
        }
        return combined.values
            .sortedByDescending { it.second }
            .take(limit)
            .map { it.first }
    }

    private fun normalizeKey(raw: String): String =
        raw.trim().lowercase(Locale.ROOT)

    companion object {
        const val MAX_ENTRIES = 30
        const val TTL_MS = 5L * 60L * 1000L
        const val MAX_RANKED_SUGGESTIONS = 8
    }
}
