// OnlineSearchViewModel.kt

package com.mochyy.mochymusic.viewmodels

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.music.innertube.YouTube
import com.music.innertube.YouTube.SearchFilter.Companion.FILTER_ALBUM
import com.music.innertube.YouTube.SearchFilter.Companion.FILTER_ARTIST
import com.music.innertube.YouTube.SearchFilter.Companion.FILTER_COMMUNITY_PLAYLIST
import com.music.innertube.YouTube.SearchFilter.Companion.FILTER_FEATURED_PLAYLIST
import com.music.innertube.YouTube.SearchFilter.Companion.FILTER_SONG
import com.music.innertube.YouTube.SearchFilter.Companion.FILTER_VIDEO
import com.music.innertube.models.SongItem
import com.music.innertube.models.YTItem
import com.music.innertube.models.filterExplicit
import com.music.innertube.models.filterVideoSongs
import com.music.innertube.models.filterYoutubeShorts
import com.music.innertube.pages.SearchResult
import com.music.innertube.pages.SearchSummary
import com.music.innertube.pages.SearchSummaryPage
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.api.youtube.YouTubeDataApiRepository
import com.mochyy.mochymusic.api.youtube.YouTubeDataApiResult
import com.mochyy.mochymusic.api.ytmusic.DiscoveryResult
import com.mochyy.mochymusic.api.ytmusic.YtMusicBackendClient
import com.mochyy.mochymusic.api.ytmusic.raceBackendWithFallback
import com.mochyy.mochymusic.constants.HideExplicitKey
import com.mochyy.mochymusic.constants.HideVideoSongsKey
import com.mochyy.mochymusic.constants.HideYoutubeShortsKey
import com.mochyy.mochymusic.constants.PreferYouTubeDataApiSearchKey
import com.mochyy.mochymusic.constants.UseYouTubeDataApiFallbackKey
import com.mochyy.mochymusic.models.ItemsPage
import com.mochyy.mochymusic.utils.dataStore
import com.mochyy.mochymusic.utils.get
import com.mochyy.mochymusic.utils.reportException
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.net.URLDecoder
import javax.inject.Inject

private const val DATA_API_CONTINUATION_PREFIX = "dataapi:"
private const val FAST_API_CONTINUATION_PREFIX = "fastapi:"

internal data class SearchFilterPrefs(
    val hideExplicit: Boolean,
    val hideVideoSongs: Boolean,
    val hideYoutubeShorts: Boolean,
    val useFallback: Boolean,
    val preferDataApi: Boolean,
)

@HiltViewModel
class OnlineSearchViewModel
@Inject
constructor(
    @ApplicationContext val context: Context,
    savedStateHandle: SavedStateHandle,
    private val dataApiRepository: YouTubeDataApiRepository,
    private val ytMusicBackendClient: YtMusicBackendClient,
    private val searchCache: SearchCache,
) : ViewModel() {
    val query = try {
        URLDecoder.decode(savedStateHandle.get<String>("query")!!, "UTF-8")
    } catch (e: IllegalArgumentException) {
        savedStateHandle.get<String>("query")!!
    }
    val filter = MutableStateFlow<YouTube.SearchFilter?>(null)
    private val retryTrigger = MutableStateFlow(0)

    var summaryPage by mutableStateOf<SearchSummaryPage?>(null)
    var summaryError by mutableStateOf<String?>(null)
    val viewStateMap = mutableStateMapOf<String, ItemsPage?>()
    val filterErrors = mutableStateMapOf<String, String?>()
    val loadingMoreMap = mutableStateMapOf<String, Boolean>()

    private var loadMoreJob: Job? = null

    // Testable seams (unused in production)
    internal var backendAvailableProvider: () -> Boolean =
        { ytMusicBackendClient.isBackendAvailable() }
    internal var fastApiSummaryFetcher: suspend (SearchFilterPrefs) -> SearchSummaryPage? =
        { prefs -> loadSummaryFromFastApi(prefs) }
    internal var fastApiFilterFetcher: suspend (YouTube.SearchFilter, SearchFilterPrefs) -> ItemsPage? =
        { activeFilter, prefs -> loadFilterFromFastApi(activeFilter, prefs) }
    internal var innerTubeSummaryFetcher: suspend (String) -> Result<SearchSummaryPage> =
        { q -> YouTube.searchSummary(q) }
    internal var innerTubeFilterFetcher: suspend (String, YouTube.SearchFilter) -> Result<SearchResult> =
        { q, f -> YouTube.search(q, f) }

    fun retry() {
        val activeFilter = filter.value
        if (activeFilter == null) {
            summaryPage = null
            summaryError = null
        } else {
            viewStateMap.remove(activeFilter.value)
            filterErrors.remove(activeFilter.value)
        }
        retryTrigger.value += 1
    }

    init {
        viewModelScope.launch {
            combine(filter, retryTrigger) { activeFilter, attempt ->
                activeFilter to attempt
            }.collectLatest { (activeFilter, attempt) ->
                val bypassCache = attempt > 0
                val prefs = withContext(Dispatchers.IO) { readFilterPrefs() }

                if (activeFilter == null) {
                    if (summaryPage == null) {
                        loadSummary(prefs, bypassCache)
                    }
                } else {
                    if (viewStateMap[activeFilter.value] == null) {
                        loadFilter(activeFilter, prefs, bypassCache)
                    }
                }
            }
        }
    }

    internal suspend fun loadSummary(prefs: SearchFilterPrefs, bypassCache: Boolean) {
        summaryError = null
        val cacheKey = "summary|$query|${prefs.hideExplicit}|${prefs.hideVideoSongs}|${prefs.hideYoutubeShorts}"
        try {
            if (!bypassCache) {
                searchCache.getSummary(cacheKey)?.let { cached ->
                    summaryPage = cached
                    return
                }
            }

            val (resultPage, hadError) = withContext(Dispatchers.IO) {
                var page: SearchSummaryPage? = null
                var networkFailed = false
                var dataApiAttempted = false

                if (prefs.preferDataApi && dataApiRepository.isKeyConfigured()) {
                    dataApiAttempted = true
                    page = loadSummaryFromDataApi(prefs)
                }

                if (page == null) {
                    val (fastApiPage, ytResult) = raceBackendWithFallback(
                        backendAvailable = backendAvailableProvider(),
                        fetchBackend = { fastApiSummaryFetcher(prefs) },
                        fetchFallback = { innerTubeSummaryFetcher(query) },
                    )
                    if (fastApiPage != null) {
                        page = fastApiPage
                    } else if (ytResult != null) {
                        ytResult.onSuccess { raw ->
                            val filtered = withContext(Dispatchers.Default) { applySummaryFilters(raw, prefs) }
                            if (filtered.summaries.any { it.items.isNotEmpty() }) {
                                page = filtered
                            }
                        }.onFailure { err ->
                            networkFailed = true
                            Timber.tag(TAG).w(err, "Search summary failed for '$query'")
                            reportException(err)
                        }
                    }
                }

                if (page == null && !dataApiAttempted && prefs.useFallback && dataApiRepository.isKeyConfigured()) {
                    page = loadSummaryFromDataApi(prefs)
                }
                page to networkFailed
            }

            if (resultPage != null) {
                if (resultPage.summaries.any { it.items.isNotEmpty() }) {
                    searchCache.putSummary(cacheKey, resultPage)
                }
                summaryPage = resultPage
                summaryError = null
            } else if (hadError) {
                summaryError = context.getString(R.string.search_network_error)
            } else {
                summaryPage = SearchSummaryPage(emptyList())
                summaryError = null
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Timber.tag(TAG).w(t, "Unexpected error loading summary for '$query'")
            reportException(t)
            summaryError = context.getString(R.string.search_network_error)
        }
    }

    internal suspend fun loadFilter(
        activeFilter: YouTube.SearchFilter,
        prefs: SearchFilterPrefs,
        bypassCache: Boolean,
    ) {
        val filterKey = activeFilter.value
        filterErrors.remove(filterKey)
        val cacheKey = "filter|$query|$filterKey|${prefs.hideExplicit}|${prefs.hideVideoSongs}|${prefs.hideYoutubeShorts}"
        try {
            if (!bypassCache) {
                searchCache.getFilterPage(cacheKey)?.let { cached ->
                    viewStateMap[filterKey] = cached
                    return
                }
            }

            val (resultPage, hadError) = withContext(Dispatchers.IO) {
                val supportsDataApi =
                    filterKey == FILTER_SONG.value || filterKey == FILTER_VIDEO.value

                var page: ItemsPage? = null
                var networkFailed = false
                var dataApiAttempted = false

                if (prefs.preferDataApi && supportsDataApi && dataApiRepository.isKeyConfigured()) {
                    dataApiAttempted = true
                    page = loadFilterFromDataApi(prefs)
                }

                if (page == null) {
                    val (fastApiPage, ytResult) = raceBackendWithFallback(
                        backendAvailable = backendAvailableProvider(),
                        fetchBackend = { fastApiFilterFetcher(activeFilter, prefs) },
                        fetchFallback = { innerTubeFilterFetcher(query, activeFilter) },
                    )
                    if (fastApiPage != null) {
                        page = fastApiPage
                    } else if (ytResult != null) {
                        ytResult.onSuccess { result ->
                            val filteredItems = withContext(Dispatchers.Default) {
                                applyItemFilters(result.items.distinctBy { it.id }, prefs)
                            }
                            if (filteredItems.isNotEmpty() || !supportsDataApi || !prefs.useFallback) {
                                page = ItemsPage(
                                    items = filteredItems,
                                    continuation = result.continuation,
                                )
                            }
                        }.onFailure { err ->
                            networkFailed = true
                            Timber.tag(TAG).w(err, "Filtered search failed for '$query' ($filterKey)")
                            reportException(err)
                        }
                    }
                }

                if (page == null && !dataApiAttempted && supportsDataApi && prefs.useFallback && dataApiRepository.isKeyConfigured()) {
                    page = loadFilterFromDataApi(prefs)
                }
                page to networkFailed
            }

            if (resultPage != null) {
                if (resultPage.items.isNotEmpty()) {
                    searchCache.putFilterPage(cacheKey, resultPage)
                }
                viewStateMap[filterKey] = resultPage
                filterErrors.remove(filterKey)
            } else if (hadError) {
                filterErrors[filterKey] = context.getString(R.string.search_network_error)
            } else {
                viewStateMap[filterKey] = ItemsPage(emptyList(), null)
                filterErrors.remove(filterKey)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Timber.tag(TAG).w(t, "Unexpected error loading filtered search for '$query' ($filterKey)")
            reportException(t)
            filterErrors[filterKey] = context.getString(R.string.search_network_error)
        }
    }

    fun loadMore() {
        val activeFilterObj = filter.value ?: return
        val activeFilter = activeFilterObj.value
        // Prevent duplicate concurrent continuation fetches
        if (loadingMoreMap[activeFilter] == true) return
        val currentPage = viewStateMap[activeFilter] ?: return
        val continuation = currentPage.continuation ?: return

        loadingMoreMap[activeFilter] = true
        loadMoreJob?.cancel()
        loadMoreJob = viewModelScope.launch {
            try {
                val prefs = withContext(Dispatchers.IO) { readFilterPrefs() }
                val updatedPage = withContext(Dispatchers.IO) {
                    when {
                        continuation.startsWith(FAST_API_CONTINUATION_PREFIX) -> {
                            val offset = continuation.removePrefix(FAST_API_CONTINUATION_PREFIX).toIntOrNull()
                                ?: return@withContext null
                            val backendFilter = mapFilterToFastApiName(activeFilterObj)
                            val result = ytMusicBackendClient.search(
                                query,
                                filter = backendFilter,
                                limit = 20,
                                offset = offset,
                            )
                            if (result is DiscoveryResult.Success) {
                                val newItems = withContext(Dispatchers.Default) {
                                    applyItemFilters(mapFastApiItems(result.data, backendFilter), prefs)
                                }
                                ItemsPage(
                                    items = (currentPage.items + newItems).distinctBy { it.id },
                                    continuation = result.data.continuation?.let { "$FAST_API_CONTINUATION_PREFIX$it" },
                                )
                            } else {
                                null
                            }
                        }

                        continuation.startsWith(DATA_API_CONTINUATION_PREFIX) -> {
                            val token = continuation.removePrefix(DATA_API_CONTINUATION_PREFIX)
                            val result = dataApiRepository.searchMusicVideos(query, pageToken = token)
                            if (result is YouTubeDataApiResult.Success) {
                                val newItems = withContext(Dispatchers.Default) {
                                    applyItemFilters(result.data.songs, prefs)
                                }
                                ItemsPage(
                                    items = (currentPage.items + newItems).distinctBy { it.id },
                                    continuation = result.data.nextPageToken?.let { "$DATA_API_CONTINUATION_PREFIX$it" },
                                )
                            } else {
                                null
                            }
                        }

                        else -> {
                            val searchResult = YouTube.searchContinuation(continuation).getOrNull()
                                ?: return@withContext null
                            val newItems = withContext(Dispatchers.Default) {
                                applyItemFilters(searchResult.items, prefs)
                            }
                            ItemsPage(
                                items = (currentPage.items + newItems).distinctBy { it.id },
                                continuation = searchResult.continuation,
                            )
                        }
                    }
                }
                if (updatedPage != null) {
                    viewStateMap[activeFilter] = updatedPage
                    val cacheKey = "filter|$query|$activeFilter|${prefs.hideExplicit}|${prefs.hideVideoSongs}|${prefs.hideYoutubeShorts}"
                    searchCache.putFilterPage(cacheKey, updatedPage)
                }
            } finally {
                loadingMoreMap[activeFilter] = false
            }
        }
    }

    private fun readFilterPrefs(): SearchFilterPrefs = SearchFilterPrefs(
        hideExplicit = context.dataStore.get(HideExplicitKey, false),
        hideVideoSongs = context.dataStore.get(HideVideoSongsKey, false),
        hideYoutubeShorts = context.dataStore.get(HideYoutubeShortsKey, true),
        useFallback = context.dataStore.get(UseYouTubeDataApiFallbackKey, true),
        preferDataApi = context.dataStore.get(PreferYouTubeDataApiSearchKey, false),
    )

    private suspend fun loadSummaryFromFastApi(prefs: SearchFilterPrefs): SearchSummaryPage? {
        return when (val res = ytMusicBackendClient.search(query, filter = null, limit = 25, offset = 0)) {
            is DiscoveryResult.Success -> withContext(Dispatchers.Default) {
                val data = res.data
                val sections = buildList {
                    val songs = applySongFilters(data.items.map { it.toSongItem() }, prefs)
                    if (songs.isNotEmpty()) {
                        add(SearchSummary("Songs", songs))
                    }
                    val albums = applyItemFilters(data.albums.map { it.toAlbumItem() }, prefs)
                    if (albums.isNotEmpty()) {
                        add(SearchSummary("Albums", albums))
                    }
                    val artists = data.artists.map { it.toArtistItem() }
                    if (artists.isNotEmpty()) {
                        add(SearchSummary("Artists", artists))
                    }
                    val playlists = data.playlists.map { it.toPlaylistItem() }
                    if (playlists.isNotEmpty()) {
                        add(SearchSummary("Playlists", playlists))
                    }
                }
                sections.takeIf { it.isNotEmpty() }?.let { SearchSummaryPage(it) }
            }

            is DiscoveryResult.Error -> null
        }
    }

    private suspend fun loadFilterFromFastApi(
        searchFilter: YouTube.SearchFilter,
        prefs: SearchFilterPrefs,
    ): ItemsPage? {
        val backendFilter = mapFilterToFastApiName(searchFilter)
        return when (val res = ytMusicBackendClient.search(query, filter = backendFilter, limit = 20, offset = 0)) {
            is DiscoveryResult.Success -> withContext(Dispatchers.Default) {
                val items = applyItemFilters(mapFastApiItems(res.data, backendFilter).distinctBy { it.id }, prefs)
                if (items.isNotEmpty()) {
                    ItemsPage(
                        items = items,
                        continuation = res.data.continuation?.let { "$FAST_API_CONTINUATION_PREFIX$it" },
                    )
                } else {
                    null
                }
            }

            is DiscoveryResult.Error -> null
        }
    }

    private fun mapFilterToFastApiName(searchFilter: YouTube.SearchFilter): String = when (searchFilter.value) {
        FILTER_SONG.value -> "songs"
        FILTER_VIDEO.value -> "videos"
        FILTER_ALBUM.value -> "albums"
        FILTER_ARTIST.value -> "artists"
        FILTER_COMMUNITY_PLAYLIST.value -> "community_playlists"
        FILTER_FEATURED_PLAYLIST.value -> "featured_playlists"
        else -> "songs"
    }

    private fun mapFastApiItems(
        data: com.mochyy.mochymusic.api.ytmusic.YtSearchResponseDto,
        backendFilter: String?,
    ): List<YTItem> = when (backendFilter) {
        "albums" -> data.albums.map { it.toAlbumItem() }
        "artists" -> data.artists.map { it.toArtistItem() }
        "community_playlists", "featured_playlists", "playlists" -> data.playlists.map { it.toPlaylistItem() }
        else -> data.items.map { it.toSongItem() }
    }

    private suspend fun loadSummaryFromDataApi(prefs: SearchFilterPrefs): SearchSummaryPage? {
        return when (val result = dataApiRepository.searchMusicVideos(query)) {
            is YouTubeDataApiResult.Success -> withContext(Dispatchers.Default) {
                val filteredSongs = applySongFilters(result.data.songs, prefs)
                if (filteredSongs.isNotEmpty()) {
                    SearchSummaryPage(listOf(SearchSummary("Music videos", filteredSongs)))
                } else {
                    null
                }
            }

            is YouTubeDataApiResult.Failure -> null
        }
    }

    private suspend fun loadFilterFromDataApi(prefs: SearchFilterPrefs): ItemsPage? {
        return when (val result = dataApiRepository.searchMusicVideos(query)) {
            is YouTubeDataApiResult.Success -> withContext(Dispatchers.Default) {
                val filteredSongs = applySongFilters(result.data.songs, prefs)
                if (filteredSongs.isNotEmpty()) {
                    ItemsPage(
                        items = filteredSongs,
                        continuation = result.data.nextPageToken?.let { "$DATA_API_CONTINUATION_PREFIX$it" },
                    )
                } else {
                    null
                }
            }

            is YouTubeDataApiResult.Failure -> null
        }
    }

    private fun applySummaryFilters(page: SearchSummaryPage, prefs: SearchFilterPrefs): SearchSummaryPage =
        page
            .filterExplicit(prefs.hideExplicit)
            .filterVideoSongs(prefs.hideVideoSongs)
            .filterYoutubeShorts(prefs.hideYoutubeShorts)

    private fun <T : YTItem> applyItemFilters(items: List<T>, prefs: SearchFilterPrefs): List<T> =
        items
            .filterExplicit(prefs.hideExplicit)
            .filterVideoSongs(prefs.hideVideoSongs)
            .filterYoutubeShorts(prefs.hideYoutubeShorts)

    private fun applySongFilters(songs: List<SongItem>, prefs: SearchFilterPrefs): List<SongItem> =
        applyItemFilters(songs.distinctBy { it.id }, prefs)

    companion object {
        private const val TAG = "OnlineSearchVM"
    }
}
