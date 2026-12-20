package com.mochyy.mochymusic

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mochyy.mochymusic.ai.AiKeyStore
import com.mochyy.mochymusic.ai.UnifiedAiClient
import com.mochyy.mochymusic.api.youtube.YouTubeDataApiClient
import com.mochyy.mochymusic.api.youtube.YouTubeDataApiRepository
import com.mochyy.mochymusic.api.ytmusic.DiscoveryResult
import com.mochyy.mochymusic.api.ytmusic.YtMusicBackendClient
import com.mochyy.mochymusic.api.ytmusic.YtSearchResponseDto
import com.mochyy.mochymusic.api.ytmusic.raceBackendWithFallback
import com.mochyy.mochymusic.constants.DefaultFastApiBackendUrl
import com.mochyy.mochymusic.db.InternalDatabase
import com.mochyy.mochymusic.db.MusicDatabase
import com.mochyy.mochymusic.di.NetworkModule
import com.mochyy.mochymusic.viewmodels.OnlineSearchSuggestionViewModel
import com.mochyy.mochymusic.viewmodels.OnlineSearchViewModel
import com.mochyy.mochymusic.viewmodels.RankedSuggestion
import com.mochyy.mochymusic.viewmodels.RankedSuggestionKind
import com.mochyy.mochymusic.viewmodels.SearchCache
import com.mochyy.mochymusic.viewmodels.SearchFilterPrefs
import com.music.innertube.YouTube
import com.music.innertube.models.SearchSuggestions
import com.music.innertube.pages.SearchSummaryPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SearchPerformanceRegressionTest {

    private lateinit var context: Context
    private lateinit var internalDb: InternalDatabase
    private lateinit var database: MusicDatabase
    private lateinit var searchCache: SearchCache
    private lateinit var aiKeyStore: AiKeyStore
    private lateinit var unifiedAiClient: UnifiedAiClient
    private lateinit var dataApiRepo: YouTubeDataApiRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        internalDb = Room.inMemoryDatabaseBuilder(context, InternalDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        database = MusicDatabase(internalDb)
        searchCache = SearchCache()
        aiKeyStore = AiKeyStore(context)
        unifiedAiClient = UnifiedAiClient(aiKeyStore)
        dataApiRepo = YouTubeDataApiRepository(YouTubeDataApiClient(context))
    }

    @After
    fun tearDown() {
        internalDb.close()
        searchCache.clearAll()
    }

    private fun createBackendClient(
        networkInterceptor: Interceptor,
        isEmulator: Boolean = false,
        clockMs: () -> Long = { 1_000_000L },
    ): YtMusicBackendClient {
        val shared = NetworkModule.provideSharedOkHttpClient(context)
            .newBuilder()
            .addInterceptor(networkInterceptor)
            .build()
        return YtMusicBackendClient(context, shared).apply {
            isEmulatorOverrideForTesting = isEmulator
            clockMsForTesting = clockMs
            resetCircuitBreaker()
        }
    }

    @Test
    fun defaultEmulatorAndLocalhostUrls_skipFastApiOnPhysicalDevice() = runBlocking {
        val hits = AtomicInteger(0)
        val client = createBackendClient(
            networkInterceptor = Interceptor { chain ->
                hits.incrementAndGet()
                throw IOException("Should never be reached on physical device")
            },
            isEmulator = false,
        )

        client.setOverrideBaseUrlForTesting(DefaultFastApiBackendUrl)
        assertFalse(client.isBackendAvailable())
        val res1 = client.search("midnight city")
        assertTrue(res1 is DiscoveryResult.Error && res1.isNetworkError)

        client.setOverrideBaseUrlForTesting("http://localhost:8000")
        assertFalse(client.isBackendAvailable())
        val res2 = client.search("midnight city")
        assertTrue(res2 is DiscoveryResult.Error && res2.isNetworkError)

        client.setOverrideBaseUrlForTesting("http://127.0.0.1:8000")
        assertFalse(client.isBackendAvailable())
        val res3 = client.search("midnight city")
        assertTrue(res3 is DiscoveryResult.Error && res3.isNetworkError)

        assertEquals("No HTTP call should fire for default loopback URLs on a physical device", 0, hits.get())
    }

    @Test
    fun circuitBreaker_opensOnIoFailure_doesNotRetry_andRecoversAfterCooldown() = runBlocking {
        val now = AtomicLong(10_000L)
        val hits = AtomicInteger(0)
        val failNext = java.util.concurrent.atomic.AtomicBoolean(true)

        val client = createBackendClient(
            networkInterceptor = Interceptor { chain ->
                hits.incrementAndGet()
                if (failNext.get()) {
                    throw IOException("Connection refused")
                }
                val jsonBody = """{"query":"test","items":[],"suggestions":["test song"]}"""
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(jsonBody.toResponseBody("application/json".toMediaType()))
                    .build()
            },
            isEmulator = false,
            clockMs = { now.get() },
        )
        client.setOverrideBaseUrlForTesting("https://api.example-backend.invalid")

        // First call fails once — SkipTransientRetry prevents SingleTransientRetryInterceptor retry
        assertTrue(client.isBackendAvailable())
        val first = client.search("test")
        assertTrue(first is DiscoveryResult.Error && first.isNetworkError)
        assertEquals("Unreachable backend GET must NOT be retried", 1, hits.get())

        // During 10-minute cooldown, backend is skipped without touching the network
        assertFalse(client.isBackendAvailable())
        val second = client.search("test again")
        assertTrue(second is DiscoveryResult.Error && second.isNetworkError)
        assertEquals("Circuit breaker must skip network during cooldown", 1, hits.get())

        // Just before cooldown expires, still skipped
        now.addAndGet(YtMusicBackendClient.CIRCUIT_OPEN_COOLDOWN_MS - 1L)
        assertFalse(client.isBackendAvailable())

        // Once cooldown expires, circuit half-opens and recovers on success
        now.addAndGet(2L)
        assertTrue(client.isBackendAvailable())
        failNext.set(false)
        val recovered = client.search("test")
        assertTrue(recovered is DiscoveryResult.Success)
        assertEquals(2, hits.get())
        assertTrue(client.isBackendAvailable())
    }

    @Test
    fun raceBackendWithFallback_timeoutFallsThrough_fastBackendWins_unavailableSkips() = runBlocking {
        // 1. Slow backend exceeds deadline -> falls through to already-started fallback
        val fallbackCalls = AtomicInteger(0)
        val (b1, f1) = raceBackendWithFallback(
            backendAvailable = true,
            deadlineMs = 100L,
            fetchBackend = {
                delay(2_000L)
                "backend-late"
            },
            fetchFallback = {
                fallbackCalls.incrementAndGet()
                delay(40L)
                "innertube-ok"
            },
        )
        assertNull(b1)
        assertEquals("innertube-ok", f1)
        assertEquals(1, fallbackCalls.get())

        // 2. Fast backend answering within deadline wins
        val (b2, f2) = raceBackendWithFallback(
            backendAvailable = true,
            deadlineMs = 500L,
            fetchBackend = {
                delay(20L)
                "backend-fast"
            },
            fetchFallback = {
                delay(1_000L)
                "innertube-slow"
            },
        )
        assertEquals("backend-fast", b2)
        assertNull(f2)

        // 3. Unavailable backend skips backend call completely
        val backendCalls = AtomicInteger(0)
        val (b3, f3) = raceBackendWithFallback(
            backendAvailable = false,
            deadlineMs = 500L,
            fetchBackend = {
                backendCalls.incrementAndGet()
                "should-not-run"
            },
            fetchFallback = { "innertube-direct" },
        )
        assertNull(b3)
        assertEquals("innertube-direct", f3)
        assertEquals(0, backendCalls.get())
    }

    @Test
    fun suggestionsCacheHit_skipsRoomAndNetwork_andEmptyResultNotCached() = runBlocking {
        val backend = createBackendClient(
            networkInterceptor = Interceptor { throw IOException("unused") },
            isEmulator = false,
        )
        backend.setOverrideBaseUrlForTesting(DefaultFastApiBackendUrl)

        val vm = OnlineSearchSuggestionViewModel(
            context = context,
            database = database,
            ytMusicBackendClient = backend,
            searchCache = searchCache,
            aiKeyStore = aiKeyStore,
            unifiedAiClient = unifiedAiClient,
        )

        val roomCalls = AtomicInteger(0)
        val networkCalls = AtomicInteger(0)
        vm.historyLookup = {
            roomCalls.incrementAndGet()
            emptyList()
        }
        vm.affinitiesLoader = {
            roomCalls.incrementAndGet()
            emptyList()
        }
        vm.backendAvailableProvider = { false }
        vm.innerTubeSuggestionsFetcher = {
            networkCalls.incrementAndGet()
            Result.success(SearchSuggestions(queries = listOf("lofi beats"), recommendedItems = emptyList()))
        }

        // Seed cache directly
        val cacheKey = "lofi|false|false"
        searchCache.putSuggestions(
            cacheKey,
            SearchCache.SuggestionEntry(
                suggestions = listOf("lofi beats"),
                items = emptyList(),
                isFromLink = false,
                rankedSuggestions = listOf(RankedSuggestion("lofi beats", RankedSuggestionKind.SUGGESTED)),
            ),
        )

        val cachedEmissions = vm.onlineSuggestionsFlow(
            trimmedQuery = "lofi",
            bypassCache = false,
            smartSuggestionsEnabled = true,
        ).toList()

        assertEquals(1, cachedEmissions.size)
        assertFalse(cachedEmissions.first().isLoading)
        assertEquals(listOf("lofi beats"), cachedEmissions.first().suggestions)
        assertEquals("Cache hit must avoid Room queries", 0, roomCalls.get())
        assertEquals("Cache hit must avoid network calls", 0, networkCalls.get())

        // Empty remote response must NOT be cached
        vm.innerTubeSuggestionsFetcher = {
            Result.success(SearchSuggestions(queries = emptyList(), recommendedItems = emptyList()))
        }
        vm.onlineSuggestionsFlow(
            trimmedQuery = "emptyquery",
            bypassCache = true,
            smartSuggestionsEnabled = false,
        ).toList()
        assertNull("Empty result must not be cached", searchCache.getSuggestions("emptyquery|false|false"))
    }

    @Test
    fun suggestionsFlow_doesNotEmitLoadingBeforeDebounce_andRecoversFromException() = runBlocking {
        val backend = createBackendClient(
            networkInterceptor = Interceptor { throw IOException("unused") },
            isEmulator = false,
        )
        val vm = OnlineSearchSuggestionViewModel(
            context = context,
            database = database,
            ytMusicBackendClient = backend,
            searchCache = searchCache,
            aiKeyStore = aiKeyStore,
            unifiedAiClient = unifiedAiClient,
        )
        vm.backendAvailableProvider = { false }
        vm.historyLookup = { emptyList() }
        vm.affinitiesLoader = { emptyList() }

        // Check debounce: no isLoading = true before 300ms
        val timedEmissions = mutableListOf<Pair<Long, Boolean>>()
        val startMs = System.currentTimeMillis()
        vm.innerTubeSuggestionsFetcher = {
            Result.success(SearchSuggestions(queries = listOf("hello"), recommendedItems = emptyList()))
        }
        vm.onlineSuggestionsFlow("hello", bypassCache = false, smartSuggestionsEnabled = false)
            .collect { state ->
                timedEmissions.add((System.currentTimeMillis() - startMs) to state.isLoading)
            }
        val firstLoading = timedEmissions.firstOrNull { it.second }
        assertNotNull("Expected isLoading=true emission after debounce", firstLoading)
        assertTrue(
            "isLoading=true must wait for ~300ms debounce, was ${firstLoading!!.first}ms",
            firstLoading.first >= 250L,
        )
        assertFalse("Final emission must clear isLoading", timedEmissions.last().second)

        // Exception clears isLoading and sets error state
        vm.innerTubeSuggestionsFetcher = { throw IllegalStateException("boom") }
        val errorEmissions = vm.onlineSuggestionsFlow(
            trimmedQuery = "boom",
            bypassCache = true,
            smartSuggestionsEnabled = false,
        ).toList()
        assertFalse(errorEmissions.last().isLoading)
        assertNotNull(errorEmissions.last().error)

        // CancellationException must propagate (never swallowed)
        vm.innerTubeSuggestionsFetcher = { throw CancellationException("cancelled") }
        try {
            vm.onlineSuggestionsFlow(
                trimmedQuery = "cancel",
                bypassCache = true,
                smartSuggestionsEnabled = false,
            ).toList()
            fail("Expected CancellationException to propagate")
        } catch (_: CancellationException) {
            // expected
        }
    }

    @Test
    fun onlineSearchViewModel_exceptionSetsError_andCancellationPropagates() = runBlocking {
        val backend = createBackendClient(
            networkInterceptor = Interceptor { throw IOException("unused") },
            isEmulator = false,
        )
        val vm = OnlineSearchViewModel(
            context = context,
            savedStateHandle = SavedStateHandle(mapOf("query" to "test")),
            dataApiRepository = dataApiRepo,
            ytMusicBackendClient = backend,
            searchCache = searchCache,
        )
        val prefs = SearchFilterPrefs(
            hideExplicit = false,
            hideVideoSongs = false,
            hideYoutubeShorts = true,
            useFallback = false,
            preferDataApi = false,
        )

        vm.backendAvailableProvider = { false }
        vm.innerTubeSummaryFetcher = { throw RuntimeException("unexpected summary crash") }
        vm.loadSummary(prefs, bypassCache = true)
        assertNull(vm.summaryPage)
        assertNotNull("loadSummary must set summaryError so shimmer stops", vm.summaryError)

        vm.innerTubeFilterFetcher = { _, _ -> throw RuntimeException("unexpected filter crash") }
        vm.loadFilter(YouTube.SearchFilter.FILTER_SONG, prefs, bypassCache = true)
        assertNull(vm.viewStateMap[YouTube.SearchFilter.FILTER_SONG.value])
        assertNotNull("loadFilter must set filterErrors so shimmer stops", vm.filterErrors[YouTube.SearchFilter.FILTER_SONG.value])

        // CancellationException must propagate
        vm.innerTubeSummaryFetcher = { throw CancellationException("cancel summary") }
        try {
            vm.loadSummary(prefs, bypassCache = true)
            fail("Expected CancellationException to propagate from loadSummary")
        } catch (_: CancellationException) {
            // expected
        }

        vm.innerTubeFilterFetcher = { _, _ -> throw CancellationException("cancel filter") }
        try {
            vm.loadFilter(YouTube.SearchFilter.FILTER_SONG, prefs, bypassCache = true)
            fail("Expected CancellationException to propagate from loadFilter")
        } catch (_: CancellationException) {
            // expected
        }

        // Empty summary page must not be cached
        vm.innerTubeSummaryFetcher = { Result.success(SearchSummaryPage(emptyList())) }
        vm.loadSummary(prefs, bypassCache = true)
        assertNull(
            "Empty summary must not be cached",
            searchCache.getSummary("summary|test|false|false|true"),
        )
    }
}
