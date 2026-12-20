// OnlineSearchSuggestionViewModel.kt

package com.mochyy.mochymusic.viewmodels

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.music.innertube.YouTube
import com.music.innertube.models.SearchSuggestions
import com.music.innertube.models.YTItem
import com.music.innertube.models.filterExplicit
import com.music.innertube.models.filterVideoSongs
import com.music.innertube.utils.YouTubeUrlParser
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.ai.AiKeyStore
import com.mochyy.mochymusic.ai.UnifiedAiClient
import com.mochyy.mochymusic.api.ytmusic.DiscoveryResult
import com.mochyy.mochymusic.api.ytmusic.YtMusicBackendClient
import com.mochyy.mochymusic.api.ytmusic.YtSearchResponseDto
import com.mochyy.mochymusic.api.ytmusic.raceBackendWithFallback
import com.mochyy.mochymusic.constants.AiSmartPicksEnabledKey
import com.mochyy.mochymusic.constants.HideExplicitKey
import com.mochyy.mochymusic.constants.HideVideoSongsKey
import com.mochyy.mochymusic.constants.PauseListenHistoryKey
import com.mochyy.mochymusic.constants.SmartSuggestionsKey
import com.mochyy.mochymusic.db.MusicDatabase
import com.mochyy.mochymusic.db.entities.SearchHistory
import com.mochyy.mochymusic.utils.dataStore
import com.mochyy.mochymusic.utils.get
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.util.Locale
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class OnlineSearchSuggestionViewModel
@Inject
constructor(
    @ApplicationContext val context: Context,
    private val database: MusicDatabase,
    private val ytMusicBackendClient: YtMusicBackendClient,
    private val searchCache: SearchCache,
    private val aiKeyStore: AiKeyStore,
    private val unifiedAiClient: UnifiedAiClient,
) : ViewModel() {
    private val listeningSignals by lazy { ListeningSignals(context) }

    val query = MutableStateFlow("")
    private val retryTrigger = MutableStateFlow(0)
    private val _viewState = MutableStateFlow(SearchSuggestionViewState())
    val viewState = _viewState.asStateFlow()

    // Testable seams (unused in production)
    internal var innerTubeSuggestionsFetcher: suspend (String) -> Result<SearchSuggestions> =
        { YouTube.searchSuggestions(it) }
    internal var fastApiSearchFetcher: suspend (String) -> DiscoveryResult<YtSearchResponseDto> =
        { ytMusicBackendClient.search(it, limit = 6) }
    internal var backendAvailableProvider: () -> Boolean =
        { ytMusicBackendClient.isBackendAvailable() }
    internal var historyLookup: suspend (String) -> List<SearchHistory> =
        { q -> database.searchHistory(q).first().take(8) }
    internal var affinitiesLoader: suspend () -> List<ListeningAffinity> =
        { loadListeningAffinities() }

    fun retry() {
        retryTrigger.value += 1
    }

    fun deleteHistoryItem(entry: SearchHistory) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { database.query { delete(entry) } }
            retryTrigger.value += 1
        }
    }

    fun clearSearchHistory() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { database.query { clearSearchHistory() } }
            retryTrigger.value += 1
        }
    }

    init {
        viewModelScope.launch {
            val smartSuggestionsFlow = context.dataStore.data
                .map { it[SmartSuggestionsKey] ?: true }
                .distinctUntilChanged()

            combine(
                query.map { it.trim() }.distinctUntilChanged(),
                retryTrigger,
                smartSuggestionsFlow,
            ) { trimmedQuery, retryCount, smartSuggestionsEnabled ->
                Triple(trimmedQuery, retryCount, smartSuggestionsEnabled)
            }
                .flatMapLatest { (trimmedQuery, retryCount, smartSuggestionsEnabled) ->
                    when {
                        trimmedQuery.isEmpty() -> {
                            database.searchHistory().map { history ->
                                val affinities = if (smartSuggestionsEnabled) loadListeningAffinities() else emptyList()
                                val basedOnListening = if (smartSuggestionsEnabled) {
                                    withContext(Dispatchers.Default) {
                                        searchCache.buildEmptyStateTasteSuggestions(
                                            historyQueries = history.map { it.query },
                                            listeningAffinities = affinities,
                                            limit = 6,
                                        )
                                    }
                                } else {
                                    emptyList()
                                }
                                SearchSuggestionViewState(
                                    history = history,
                                    basedOnListening = basedOnListening,
                                    isLoading = false,
                                    error = null,
                                )
                            }.flowOn(Dispatchers.IO)
                        }

                        com.mochyy.mochymusic.utils.OfflineMode.isOn -> {
                            combine(
                                database.searchHistory(trimmedQuery).map { it.take(8) },
                                database.searchSongs(trimmedQuery, OfflinePreviewSize),
                                database.searchAlbums(trimmedQuery, OfflinePreviewSize),
                                database.searchArtists(trimmedQuery, OfflinePreviewSize),
                                database.searchPlaylists(trimmedQuery, OfflinePreviewSize),
                            ) { history, songs, albums, artists, playlists ->
                                val ranked = searchCache.mergeAndRankSuggestions(
                                    typedQuery = trimmedQuery,
                                    remoteSuggestions = emptyList(),
                                    historyEntries = history,
                                    listeningAffinities = emptyList(),
                                )
                                SearchSuggestionViewState(
                                    history = history,
                                    rankedSuggestions = ranked,
                                    items = com.mochyy.mochymusic.ui.screens.library.searchLibrary(
                                        trimmedQuery,
                                        songs,
                                        artists,
                                        albums,
                                        playlists,
                                    ),
                                    isLoading = false,
                                    error = null,
                                )
                            }.flowOn(Dispatchers.IO)
                        }

                        else -> onlineSuggestionsFlow(
                            trimmedQuery = trimmedQuery,
                            bypassCache = retryCount > 0,
                            smartSuggestionsEnabled = smartSuggestionsEnabled,
                        )
                    }
                }
                .collect { state ->
                    _viewState.value = state
                }
        }
    }

    internal fun onlineSuggestionsFlow(
        trimmedQuery: String,
        bypassCache: Boolean,
        smartSuggestionsEnabled: Boolean,
    ): Flow<SearchSuggestionViewState> = flow {
        var matchingHistory: List<SearchHistory> = emptyList()
        try {
            val parsedUrl = YouTubeUrlParser.parse(trimmedQuery)
            val hideExplicit = context.dataStore.get(HideExplicitKey, false)
            val hideVideoSongs = context.dataStore.get(HideVideoSongsKey, false)
            val cacheKey = "$trimmedQuery|$hideExplicit|$hideVideoSongs"

            // Serve from LRU cache immediately BEFORE any Room queries or debounce
            if (!bypassCache && (parsedUrl != null || trimmedQuery.length >= MIN_QUERY_LENGTH)) {
                searchCache.getSuggestions(cacheKey)?.let { cached ->
                    val ranked = cached.rankedSuggestions.ifEmpty {
                        withContext(Dispatchers.Default) {
                            searchCache.mergeAndRankSuggestions(
                                typedQuery = trimmedQuery,
                                remoteSuggestions = cached.suggestions,
                                historyEntries = emptyList(),
                                listeningAffinities = emptyList(),
                            )
                        }
                    }
                    emit(
                        SearchSuggestionViewState(
                            history = emptyList(),
                            rankedSuggestions = ranked,
                            suggestions = cached.suggestions,
                            items = cached.items,
                            isFromLink = cached.isFromLink,
                            isLoading = false,
                            error = null,
                        ),
                    )
                    return@flow
                }
            }

            // Ignore queries shorter than 2 characters for network requests (unless a valid URL)
            if (parsedUrl == null && trimmedQuery.length < MIN_QUERY_LENGTH) {
                matchingHistory = runCatching { historyLookup(trimmedQuery) }.getOrDefault(emptyList())
                val listeningAffinities = if (smartSuggestionsEnabled) {
                    runCatching { affinitiesLoader() }.getOrDefault(emptyList())
                } else {
                    emptyList()
                }
                val instantRanked = withContext(Dispatchers.Default) {
                    searchCache.mergeAndRankSuggestions(
                        typedQuery = trimmedQuery,
                        remoteSuggestions = emptyList(),
                        historyEntries = matchingHistory,
                        listeningAffinities = listeningAffinities,
                    )
                }
                emit(
                    SearchSuggestionViewState(
                        history = matchingHistory,
                        rankedSuggestions = instantRanked,
                        isLoading = false,
                        isQueryTooShort = true,
                        error = null,
                    ),
                )
                return@flow
            }

            // Single ~300 ms debounce BEFORE emitting isLoading, querying Room, or firing network calls;
            // cancelled automatically by flatMapLatest when the user keeps typing.
            if (parsedUrl == null && !bypassCache) {
                delay(SEARCH_DEBOUNCE_MS)
            }

            // Only show loading shimmer once the debounce has elapsed and a real fetch is starting.
            emit(
                SearchSuggestionViewState(
                    history = emptyList(),
                    rankedSuggestions = emptyList(),
                    isLoading = true,
                    error = null,
                ),
            )

            // Fetch local history/affinities concurrently with the FastAPI/InnerTube race.
            val (historyLoaded, affinitiesLoaded, parsedItem, fastApiSearch, innerTubeResult, hadNetworkError) =
                supervisorScope {
                    val historyDeferred = async(Dispatchers.IO) {
                        runCatching { historyLookup(trimmedQuery) }.getOrDefault(emptyList())
                    }
                    val affinitiesDeferred = async(Dispatchers.IO) {
                        if (parsedUrl == null && smartSuggestionsEnabled) {
                            runCatching { affinitiesLoader() }.getOrDefault(emptyList())
                        } else {
                            emptyList()
                        }
                    }

                    if (parsedUrl != null) {
                        val item = fetchParsedUrlItem(parsedUrl)
                        SuggestionFetchBundle(
                            history = historyDeferred.await(),
                            affinities = affinitiesDeferred.await(),
                            parsedItem = item,
                            fastApiSearch = null,
                            innerTubeResult = null,
                            hadNetworkError = false,
                        )
                    } else {
                        val (backendDto, ytResult) = raceBackendWithFallback(
                            backendAvailable = backendAvailableProvider(),
                            fetchBackend = {
                                (fastApiSearchFetcher(trimmedQuery) as? DiscoveryResult.Success)?.data
                            },
                            fetchFallback = {
                                innerTubeSuggestionsFetcher(trimmedQuery)
                            },
                        )
                        val ytData = ytResult?.getOrNull()
                        val netErr = backendDto == null && (ytResult?.isFailure == true)
                        SuggestionFetchBundle(
                            history = historyDeferred.await(),
                            affinities = affinitiesDeferred.await(),
                            parsedItem = null,
                            fastApiSearch = backendDto,
                            innerTubeResult = ytData,
                            hadNetworkError = netErr,
                        )
                    }
                }
            matchingHistory = historyLoaded

            // Optional BYOK AI autocomplete ONLY for vague mood/era queries when user enabled AI & has own key
            val aiCompletions = if (parsedUrl == null && smartSuggestionsEnabled && isVagueMoodQuery(trimmedQuery)) {
                maybeFetchByokQueryCompletions(trimmedQuery)
            } else {
                emptyList()
            }

            // Parse, filter, and locally rank merged results off the main thread
            val (filteredSuggestions, filteredItems, ranked) = withContext(Dispatchers.Default) {
                val suggestionQueries = (fastApiSearch?.suggestions?.takeIf { it.isNotEmpty() }
                    ?: innerTubeResult?.queries.orEmpty()).distinct()
                val recommendedItems: List<YTItem> = if (fastApiSearch != null) {
                    fastApiSearch.items.take(4).map { it.toSongItem() } +
                        fastApiSearch.albums.take(2).map { it.toAlbumItem() } +
                        fastApiSearch.artists.take(2).map { it.toArtistItem() }
                } else {
                    innerTubeResult?.recommendedItems.orEmpty()
                }

                val items = listOfNotNull(parsedItem) +
                    recommendedItems
                        .distinctBy { it.id }
                        .filter { it.id != parsedItem?.id }
                        .filterExplicit(hideExplicit)
                        .filterVideoSongs(hideVideoSongs)

                val merged = searchCache.mergeAndRankSuggestions(
                    typedQuery = trimmedQuery,
                    remoteSuggestions = suggestionQueries,
                    historyEntries = matchingHistory,
                    listeningAffinities = affinitiesLoaded,
                    aiCompletions = aiCompletions,
                )

                Triple(suggestionQueries, items, merged)
            }

            val noRemoteResults = filteredSuggestions.isEmpty() && filteredItems.isEmpty() && aiCompletions.isEmpty()
            if (!noRemoteResults) {
                searchCache.putSuggestions(
                    cacheKey,
                    SearchCache.SuggestionEntry(
                        suggestions = (filteredSuggestions + aiCompletions).distinct(),
                        items = filteredItems,
                        isFromLink = parsedUrl != null,
                        rankedSuggestions = ranked,
                    ),
                )
            }

            val errorText = if (noRemoteResults && (hadNetworkError || (parsedUrl != null && parsedItem == null))) {
                context.getString(R.string.search_network_error)
            } else {
                null
            }

            emit(
                SearchSuggestionViewState(
                    history = matchingHistory,
                    rankedSuggestions = ranked,
                    suggestions = filteredSuggestions,
                    items = filteredItems,
                    isFromLink = parsedUrl != null,
                    isLoading = false,
                    error = errorText,
                ),
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Timber.tag(TAG).w(t, "Unexpected error loading suggestions for '$trimmedQuery'")
            emit(
                SearchSuggestionViewState(
                    history = matchingHistory,
                    rankedSuggestions = emptyList(),
                    isLoading = false,
                    error = context.getString(R.string.search_network_error),
                ),
            )
        }
    }.flowOn(Dispatchers.IO)

    private data class SuggestionFetchBundle(
        val history: List<SearchHistory>,
        val affinities: List<ListeningAffinity>,
        val parsedItem: YTItem?,
        val fastApiSearch: YtSearchResponseDto?,
        val innerTubeResult: SearchSuggestions?,
        val hadNetworkError: Boolean,
    )

    /**
     * Collects on-device listening history affinities (play count, recency, and quick-skip penalty)
     * strictly locally. Never logs or uploads user history.
     */
    private suspend fun loadListeningAffinities(): List<ListeningAffinity> = withContext(Dispatchers.IO) {
        val pauseListening = runCatching { context.dataStore.get(PauseListenHistoryKey, false) }.getOrDefault(false)
        if (pauseListening) return@withContext emptyList()

        val recentSkips = runCatching { listeningSignals.recentSkips(14) }.getOrDefault(emptyList())
        val skippedSongIds = HashMap<String, Int>()
        val skippedArtists = HashMap<String, Int>()
        for (skip in recentSkips) {
            skippedSongIds[skip.songId] = (skippedSongIds[skip.songId] ?: 0) + 1
            for (artist in skip.artists) {
                val key = artist.trim().lowercase(Locale.ROOT)
                if (key.isNotEmpty()) skippedArtists[key] = (skippedArtists[key] ?: 0) + 1
            }
        }

        val recentEvents = runCatching { database.recentEvents(80).first() }.getOrDefault(emptyList())
        val counts = LinkedHashMap<String, ListeningAffinity>(96)

        fun accumulate(rawLabel: String, recency: Int, extraPlayCount: Int = 1, skipCount: Int = 0) {
            val label = rawLabel.trim()
            if (label.length < 2) return
            val key = label.lowercase(Locale.ROOT)
            val penalty = (skipCount * 18).coerceAtMost(50)
            val prev = counts[key]
            counts[key] = if (prev == null) {
                ListeningAffinity(
                    label = label,
                    playCount = extraPlayCount,
                    recencyScore = recency,
                    skipPenalty = penalty,
                )
            } else {
                prev.copy(
                    playCount = prev.playCount + extraPlayCount,
                    recencyScore = maxOf(prev.recencyScore, recency),
                    skipPenalty = maxOf(prev.skipPenalty, penalty),
                )
            }
        }

        recentEvents.forEachIndexed { idx, eventWithSong ->
            // Exponential-like recency boost so very recent plays weigh noticeably more
            val recency = when {
                idx < 10 -> 40 - idx * 2
                idx < 30 -> 20 - ((idx - 10) / 2)
                else -> 6
            }
            val songId = eventWithSong.song.song.id
            val songSkips = skippedSongIds[songId] ?: 0
            eventWithSong.song.artists.forEach { artist ->
                val aName = artist.name.trim()
                val aSkips = skippedArtists[aName.lowercase(Locale.ROOT)] ?: 0
                accumulate(aName, recency = recency + 6, skipCount = aSkips)
            }
            accumulate(eventWithSong.song.song.title, recency = recency, skipCount = songSkips)
            // Extract lightweight genre/mood keyword from album/title if present
            extractGenreOrMoodTag(eventWithSong.song.song.title, eventWithSong.song.song.albumName)?.let { tag ->
                accumulate(tag, recency = (recency / 2).coerceAtLeast(4))
            }
        }

        // SQL-limited to the 25 most recently liked songs instead of scanning the full table.
        val likedSongs = runCatching {
            database.recentLikedSongs(LIKED_SONGS_LIMIT).first()
        }.getOrDefault(emptyList())
        likedSongs.forEach { song ->
            song.artists.firstOrNull()?.name?.let { artist ->
                val aSkips = skippedArtists[artist.trim().lowercase(Locale.ROOT)] ?: 0
                accumulate(artist, recency = 18, extraPlayCount = 2, skipCount = aSkips)
            }
            val songSkips = skippedSongIds[song.song.id] ?: 0
            accumulate(song.song.title, recency = 12, extraPlayCount = 1, skipCount = songSkips)
        }

        counts.values.toList()
    }

    private fun extractGenreOrMoodTag(title: String, albumName: String?): String? {
        val haystack = "$title ${albumName.orEmpty()}".lowercase(Locale.ROOT)
        return GENRE_MOOD_KEYWORDS.firstOrNull { (keyword, _) -> haystack.contains(keyword) }?.second
    }

    private fun isVagueMoodQuery(query: String): Boolean {
        val words = query.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.size < 2 || query.length < 7) return false
        return words.any { it in VAGUE_QUERY_MARKERS }
    }

    /**
     * Optional BYOK AI completion for vague queries (e.g. "sad hindi 90s").
     * Sends ONLY the typed query string — never sends personal data, device info, or history.
     * Silently returns emptyList() when disabled, unconfigured, or on any error.
     */
    private suspend fun maybeFetchByokQueryCompletions(vagueQuery: String): List<String> {
        val aiEnabled = runCatching { context.dataStore.get(AiSmartPicksEnabledKey, false) }.getOrDefault(false)
        if (!aiEnabled || !aiKeyStore.hasConfiguredKey()) return emptyList()

        val reply = unifiedAiClient.generateWithByokOnly(
            prompt = "Suggest 3 short YouTube Music search queries matching this mood or era: \"$vagueQuery\". Return ONLY 3 plain lines, no numbering, no quotes.",
            systemInstruction = "You are a concise music search autocomplete helper. Output up to 3 short song/playlist search queries, one per line.",
            expectJson = false,
            temperature = 0.4f,
            timeoutMs = 2_800L,
        ) ?: return emptyList()

        return reply.lineSequence()
            .map { it.trim().trimStart('-', '*', '•', '1', '2', '3', '.', ')').trim().trim('"') }
            .filter { it.length in 3..64 }
            .distinct()
            .take(3)
            .toList()
    }

    private suspend fun fetchParsedUrlItem(parsedUrl: YouTubeUrlParser.ParsedUrl): YTItem? {
        return try {
            when (parsedUrl) {
                is YouTubeUrlParser.ParsedUrl.Video -> {
                    (ytMusicBackendClient.getSong(parsedUrl.id) as? DiscoveryResult.Success)?.data?.toSongItem()
                        ?: YouTube.queue(listOf(parsedUrl.id)).getOrNull()?.firstOrNull()
                }

                is YouTubeUrlParser.ParsedUrl.Artist -> {
                    (ytMusicBackendClient.getArtist(parsedUrl.id) as? DiscoveryResult.Success)?.data?.toArtistPage()?.artist
                        ?: YouTube.artist(parsedUrl.id).getOrNull()?.artist
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        private const val TAG = "OnlineSearchSuggestionVM"
        private const val SEARCH_DEBOUNCE_MS = 300L
        private const val MIN_QUERY_LENGTH = 2
        private const val LIKED_SONGS_LIMIT = 25

        private val VAGUE_QUERY_MARKERS = setOf(
            "sad", "happy", "chill", "lofi", "lo-fi", "90s", "80s", "2000s", "retro", "old",
            "romantic", "party", "workout", "gym", "study", "sleep", "rain", "night", "drive",
            "hindi", "punjabi", "bollywood", "indie", "acoustic", "unplugged", "instrumental",
            "vibes", "mood", "songs", "hits", "classics", "mix",
        )

        private val GENRE_MOOD_KEYWORDS = listOf(
            "lofi" to "Lofi chill",
            "lo-fi" to "Lofi chill",
            "acoustic" to "Acoustic",
            "unplugged" to "Unplugged",
            "bollywood" to "Bollywood",
            "punjabi" to "Punjabi",
            "indie" to "Indie",
            "instrumental" to "Instrumental",
            "jazz" to "Jazz",
            "classical" to "Classical",
            "workout" to "Workout",
            "chill" to "Chill vibes",
            "retro" to "Retro classics",
        )
    }
}

data class SearchSuggestionViewState(
    val history: List<SearchHistory> = emptyList(),
    val basedOnListening: List<String> = emptyList(),
    val rankedSuggestions: List<RankedSuggestion> = emptyList(),
    val suggestions: List<String> = emptyList(),
    val items: List<YTItem> = emptyList(),
    val isFromLink: Boolean = false,
    val isLoading: Boolean = false,
    val isQueryTooShort: Boolean = false,
    val error: String? = null,
)

/** how many of each kind offline search shows */
private const val OfflinePreviewSize = 8
