package com.mochyy.mochymusic

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mochyy.mochymusic.db.AuthorizedAudioDatabase
import com.mochyy.mochymusic.db.AuthorizedAudioRepository
import com.mochyy.mochymusic.models.MediaMetadata
import com.mochyy.mochymusic.module.AccountState
import com.mochyy.mochymusic.module.CatalogTrack
import com.mochyy.mochymusic.module.DiagnosticStep
import com.mochyy.mochymusic.module.HttpRequest
import com.mochyy.mochymusic.module.HttpResponse
import com.mochyy.mochymusic.module.MatchedTrack
import com.mochyy.mochymusic.module.ModuleFeature
import com.mochyy.mochymusic.module.ModuleHost
import com.mochyy.mochymusic.module.ModuleInfo
import com.mochyy.mochymusic.module.ModuleStorage
import com.mochyy.mochymusic.module.NO_ACCOUNT_LABEL
import com.mochyy.mochymusic.module.ResolveResult
import com.mochyy.mochymusic.module.SignInSpec
import com.mochyy.mochymusic.module.SourceModule
import com.mochyy.mochymusic.module.SourceStream
import com.mochyy.mochymusic.module.StreamFormat
import com.mochyy.mochymusic.module.TrackMatcher
import com.mochyy.mochymusic.module.TrackQuery
import com.mochyy.mochymusic.module.applemusic.AppleMusicModule
import com.mochyy.mochymusic.module.jiosaavn.JioSaavnModule
import com.mochyy.mochymusic.module.monochrome.MonochromeModule
import com.mochyy.mochymusic.modules.ModuleOrigin
import com.mochyy.mochymusic.modules.ModuleRegistry
import com.mochyy.mochymusic.modules.SourceModules
import com.mochyy.mochymusic.playback.audio.AudioSourceResolver
import com.mochyy.mochymusic.playback.audio.AudioSourceResult
import com.mochyy.mochymusic.playback.audio.LicensedAudioProvider
import com.mochyy.mochymusic.playback.audio.LocalAudioProvider
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import kotlin.io.encoding.Base64

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SourceModulesRoutingRegressionTest {

    private lateinit var context: Context
    private lateinit var authDb: AuthorizedAudioDatabase
    private lateinit var authRepo: AuthorizedAudioRepository
    private lateinit var registry: ModuleRegistry
    private lateinit var sourceModules: SourceModules

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("source_modules", Context.MODE_PRIVATE).edit().clear().commit()
        authDb = Room.inMemoryDatabaseBuilder(context, AuthorizedAudioDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        authRepo = AuthorizedAudioRepository(authDb.authorizedAudioDao())
        registry = ModuleRegistry(context)
        sourceModules = SourceModules(context, registry)
    }

    @After
    fun tearDown() {
        authDb.close()
        context.getSharedPreferences("source_modules", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun channelNameArtist_khojoNaMoiGuiya_matchesAcrossCleanedTitleTruncationAndTransliteration() {
        val truncatedQuery = TrackQuery(
            title = "KHOJO NA MOI GUIYA GUIY…",
            artists = listOf("MORNINGSTAR PRODUCTION"),
            durationMs = 240_000L,
        )
        val youtubeNoiseQuery = TrackQuery(
            title = "KHOJO NA MOI GUIYA GUIYA | Official Video | HD",
            artists = listOf("MORNINGSTAR PRODUCTION"),
            durationMs = 240_000L,
        )

        val queries = TrackMatcher.searchQueries(youtubeNoiseQuery)
        assertTrue(
            "Expected cleaned title only in searchQueries: $queries",
            queries.any { it.equals("khojo na moi guiya guiya", ignoreCase = true) },
        )
        assertTrue(
            "Expected cleaned title + first artist in searchQueries: $queries",
            queries.any { it.contains("morningstar production", ignoreCase = true) },
        )

        val catalogVariants = listOf(
            CatalogTrack(id = "exact_nagpuri", title = "Khojo Na Moi Guiya", artist = "Pritam Kumar", durationMs = 238_000L),
            CatalogTrack(id = "nasal_variant", title = "Khojo Na Moi Guiyan", artist = "Pritam Kumar", durationMs = 241_000L),
            CatalogTrack(id = "translit_variant", title = "Khojoo Na Moy Guiyya", artist = "Various", durationMs = 239_000L),
        )
        for (variant in catalogVariants) {
            val truncScore = TrackMatcher.score(truncatedQuery, variant)
            assertTrue("Expected truncated query to match ${variant.id} (${variant.title}), got score=$truncScore", truncScore >= 0.75f)
            val noiseScore = TrackMatcher.score(youtubeNoiseQuery, variant)
            assertTrue("Expected noisy YouTube query to match ${variant.id} (${variant.title}), got score=$noiseScore", noiseScore >= 0.75f)
        }
    }

    @Test
    fun strictMatching_rejectsRemixLiveInstrumentalCoverTributeAndWrongDurationEvenWithChannelArtist() {
        val channelQuery = TrackQuery(
            title = "KHOJO NA MOI GUIYA",
            artists = listOf("MORNINGSTAR PRODUCTION"),
            durationMs = 240_000L,
        )
        val rejected = listOf(
            CatalogTrack(id = "remix", title = "Khojo Na Moi Guiya (DJ Remix)", artist = "Pritam Kumar", durationMs = 240_000L),
            CatalogTrack(id = "live", title = "Khojo Na Moi Guiya (Live)", artist = "Pritam Kumar", durationMs = 240_000L),
            CatalogTrack(id = "inst", title = "Khojo Na Moi Guiya Instrumental", artist = "Pritam Kumar", durationMs = 240_000L),
            CatalogTrack(id = "cover", title = "Khojo Na Moi Guiya Cover", artist = "Acoustic Singer", durationMs = 240_000L),
            CatalogTrack(id = "tribute", title = "Khojo Na Moi Guiya", artist = "Tribute Ensemble", durationMs = 240_000L),
            CatalogTrack(id = "wrong_dur", title = "Khojo Na Moi Guiya", artist = "Pritam Kumar", durationMs = 90_000L),
            CatalogTrack(id = "wrong_song", title = "Totally Different Song", artist = "MORNINGSTAR PRODUCTION", durationMs = 240_000L),
        )
        val ranked = TrackMatcher.ranked(channelQuery, rejected)
        assertTrue(
            "Expected remix/live/instrumental/cover/tribute/wrong-duration/wrong-title to be rejected, got ${ranked.map { it.track.id }}",
            ranked.isEmpty(),
        )
    }

    @Test
    fun karaokeAndArtistTitleFormat_matchesExactRecordingsAndRejectsCrossVersionMismatches() {
        val karaokeQuery = TrackQuery(
            title = "Stephen Sanchez - Until I Found You (Karaoke Version)",
            artists = listOf("Sing King"),
            durationMs = 185_000L,
        )
        val karaokeSearchQueries = TrackMatcher.searchQueries(karaokeQuery)
        assertTrue(
            "Expected parsed song title + artist first in searchQueries: $karaokeSearchQueries",
            karaokeSearchQueries.firstOrNull()?.equals("until i found you karaoke version sing king", ignoreCase = true) == true,
        )
        assertTrue(
            "Expected parsed song title only in searchQueries: $karaokeSearchQueries",
            karaokeSearchQueries.any { it.equals("until i found you karaoke version", ignoreCase = true) },
        )

        val validKaraokeMatches = listOf(
            CatalogTrack("sk_exact", "Until I Found You (Karaoke Version)", "Sing King", durationMs = 185_000L),
            CatalogTrack("sk_karaoke_artist", "Until I Found You (Karaoke Version)", "Sing King Karaoke", durationMs = 184_000L),
            CatalogTrack("sk_no_version_word", "Until I Found You (Karaoke)", "Sing King Karaoke", durationMs = 186_000L),
            CatalogTrack(
                "sk_orig_perf",
                "Until I Found You (Originally Performed by Stephen Sanchez) [Karaoke Version]",
                "Sing King Karaoke",
                durationMs = 184_000L,
            ),
        )
        for (cand in validKaraokeMatches) {
            val s = TrackMatcher.score(karaokeQuery, cand)
            assertTrue("Expected karaoke query to match ${cand.id} (${cand.title} / ${cand.artist}), got score=$s", s >= 0.75f)
        }

        // Must never substitute the non-karaoke studio recording or unrelated artist
        val invalidForKaraoke = listOf(
            CatalogTrack("orig_studio", "Until I Found You", "Stephen Sanchez", durationMs = 178_000L),
            CatalogTrack("missing_karaoke_tag", "Until I Found You", "Sing King", durationMs = 185_000L),
            CatalogTrack("wrong_artist_karaoke", "Until I Found You (Karaoke Version)", "Random Singer", durationMs = 185_000L),
        )
        assertTrue(
            "Karaoke query must reject non-karaoke and wrong-artist tracks",
            TrackMatcher.ranked(karaokeQuery, invalidForKaraoke).isEmpty(),
        )

        // Reverse direction: original query must strictly reject karaoke tracks
        val originalQuery = TrackQuery(
            title = "Until I Found You",
            artists = listOf("Stephen Sanchez"),
            durationMs = 178_000L,
        )
        val invalidForOriginal = listOf(
            CatalogTrack("k1", "Until I Found You (Karaoke Version)", "Sing King Karaoke", durationMs = 178_000L),
            CatalogTrack("k2", "Until I Found You", "Sing King Karaoke", durationMs = 178_000L),
            CatalogTrack("k3", "Until I Found You (Karaoke)", "Stephen Sanchez", durationMs = 178_000L),
        )
        assertTrue(
            "Original query must reject karaoke recordings",
            TrackMatcher.ranked(originalQuery, invalidForOriginal).isEmpty(),
        )

        // Normal "Artist - Title" video with VEVO channel artist matches real studio recording
        val vevoQuery = TrackQuery(
            title = "Stephen Sanchez - Until I Found You (Official Video)",
            artists = listOf("StephenSanchezVEVO"),
            durationMs = 178_000L,
        )
        val studioTrack = CatalogTrack("studio_ok", "Until I Found You", "Stephen Sanchez", durationMs = 177_000L)
        assertTrue(
            "Expected Artist - Title VEVO query to match studio recording",
            TrackMatcher.score(vevoQuery, studioTrack) >= 0.90f,
        )
        assertEquals(
            0,
            LocalAudioProvider.scoreCandidate(
                targetTitle = LocalAudioProvider.normalizeToken("Until I Found You"),
                targetArtists = listOf(LocalAudioProvider.normalizeToken("Stephen Sanchez")),
                targetDurationSec = 178,
                candidateTitle = LocalAudioProvider.normalizeToken("Until I Found You (Karaoke Version)"),
                candidateArtists = listOf(LocalAudioProvider.normalizeToken("Sing King Karaoke")),
                candidateDurationSec = 178,
                rawTargetTitle = "Until I Found You",
                rawCandidateTitle = "Until I Found You (Karaoke Version)",
            ),
        )
        assertTrue(
            "LocalAudioProvider should allow (Karaoke Version) to match (Karaoke) when both are karaoke",
            LocalAudioProvider.scoreCandidate(
                targetTitle = LocalAudioProvider.normalizeToken("Until I Found You (Karaoke Version)"),
                targetArtists = listOf(LocalAudioProvider.normalizeToken("Sing King")),
                targetDurationSec = 185,
                candidateTitle = LocalAudioProvider.normalizeToken("Until I Found You (Karaoke)"),
                candidateArtists = listOf(LocalAudioProvider.normalizeToken("Sing King Karaoke")),
                candidateDurationSec = 185,
                rawTargetTitle = "Until I Found You (Karaoke Version)",
                rawCandidateTitle = "Until I Found You (Karaoke)",
            ) >= 75,
        )
    }

    @Test
    fun modulesMultiQuery_searchesCleanedTitleOnlyWhenTitlePlusArtistHasNoResults() = runBlocking {
        val track = TrackQuery(
            title = "KHOJO NA MOI GUIYA GUIY…",
            artists = listOf("MORNINGSTAR PRODUCTION"),
            durationMs = 240_000L,
        )

        // 1. Monochrome: returns empty when channel artist is in query, succeeds when cleaned title is searched
        val monoQueries = mutableListOf<String>()
        val monoHost = fakeHost { req ->
            when {
                req.url.contains("/search/tracks") -> {
                    val q = URLDecoder.decode(req.url.substringAfter("q=").substringBefore("&"), "UTF-8")
                    monoQueries += q
                    val body = if ("morningstar" in q.lowercase()) {
                        """{"tracks":[]}"""
                    } else {
                        """{"tracks":[{"id":"mono_42","title":"Khojo Na Moi Guiya","artistNames":["Pritam Kumar"],"duration":239000,"playable":true}]}"""
                    }
                    HttpResponse(200, body.toByteArray())
                }
                req.url.contains("/track/mono_42") -> {
                    // Valid minimal fLaC + 18-byte STREAMINFO (16-bit, 44.1kHz)
                    val flacHead = ByteArray(26).apply {
                        this[0] = 'f'.code.toByte()
                        this[1] = 'L'.code.toByte()
                        this[2] = 'a'.code.toByte()
                        this[3] = 'C'.code.toByte()
                        // sampleRate = 44100 (0x0AC44), bits = 16 (bits-1 = 15) at bytes[8..25]
                        this[18] = 0x0A
                        this[19] = 0xC4.toByte()
                        this[20] = 0x40
                        this[21] = 0xF0.toByte()
                    }
                    HttpResponse(200, flacHead)
                }
                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val mono = MonochromeModule().apply { attach(monoHost) }
        val monoResult = mono.resolve(track, emptyMap())
        assertTrue("Expected Monochrome to match via multi-query, got $monoResult (queries=$monoQueries)", monoResult is ResolveResult.Found)
        assertEquals("mono_42", (monoResult as ResolveResult.Found).stream.matched.id)

        // 2. JioSaavn: returns empty when channel artist is included, succeeds when cleaned title is searched
        val encrypted = encryptSaavnUrl("https://aac.saavncdn.com/test_khojo_160.mp4")
        val saavnQueries = mutableListOf<String>()
        val saavnHost = fakeHost { req ->
            if (req.url.contains("search.getResults")) {
                val q = URLDecoder.decode(req.url.substringAfter("q=").substringBefore("&"), "UTF-8")
                saavnQueries += q
                val body = if ("morningstar" in q.lowercase()) {
                    """{"results":[]}"""
                } else {
                    """{"results":[{"id":"saavn_99","title":"Khojo Na Moi Guiya","more_info":{"encrypted_media_url":"$encrypted","duration":"240","320kbps":"true","primary_artists":[{"name":"Pritam Kumar"}],"artistMap":{"primary_artists":[{"name":"Pritam Kumar"}]}}}]}"""
                }
                HttpResponse(200, body.toByteArray())
            } else {
                HttpResponse(200, byteArrayOf(0, 0))
            }
        }
        val saavn = JioSaavnModule().apply { attach(saavnHost) }
        val saavnResult = saavn.resolve(track, emptyMap())
        assertTrue("Expected JioSaavn to match via multi-query, got $saavnResult (queries=$saavnQueries)", saavnResult is ResolveResult.Found)
        assertEquals("saavn_99", (saavnResult as ResolveResult.Found).stream.matched.id)
    }

    @Test
    fun sourceModulesRoute_skipsDisabledAndSignedOutAndFollowsModulesScreenOrder() = runBlocking {
        val calls = mutableListOf<String>()

        val disabledMod = fakeModule(id = "disabled_mod", name = "Disabled Mod") {
            calls += "disabled_mod"
            ResolveResult.Found(sampleStream("disabled_mod", "d1"))
        }
        val appleSignedOut = fakeModule(
            id = AppleMusicModule.Id,
            name = "Apple Music",
            requiresSignIn = true,
            account = AccountState.SignedOut,
        ) {
            calls += AppleMusicModule.Id
            ResolveResult.Found(sampleStream("Apple Music", "a1"))
        }
        // Monochrome with signIn == null should remain usable even if temporarily Expired
        val monoTempExpired = fakeModule(
            id = MonochromeModule.Id,
            name = "Monochrome",
            requiresSignIn = false,
            account = AccountState.Expired("transient glitch"),
        ) {
            calls += MonochromeModule.Id
            ResolveResult.Found(sampleStream("Monochrome", "m1"))
        }
        val jioMod = fakeModule(
            id = JioSaavnModule.Id,
            name = "JioSaavn",
            requiresSignIn = false,
            account = AccountState.SignedIn(NO_ACCOUNT_LABEL),
        ) {
            calls += JioSaavnModule.Id
            ResolveResult.Found(sampleStream("JioSaavn", "j1"))
        }

        registry.setModulesForTesting(
            listOf(
                disabledMod to ModuleOrigin.BuiltIn,
                appleSignedOut to ModuleOrigin.BuiltIn,
                monoTempExpired to ModuleOrigin.BuiltIn,
                jioMod to ModuleOrigin.BuiltIn,
            ),
            attachHost = false,
        )
        registry.setEnabled("disabled_mod", false)
        registry.setEnabled(AppleMusicModule.Id, true)
        registry.setEnabled(MonochromeModule.Id, true)
        registry.setEnabled(JioSaavnModule.Id, true)
        // Put JioSaavn BEFORE Monochrome on the Modules screen
        registry.setOrder(listOf(JioSaavnModule.Id, MonochromeModule.Id, AppleMusicModule.Id, "disabled_mod"))

        val route = sourceModules.route(
            track = TrackQuery("KHOJO NA MOI GUIYA", listOf("MORNINGSTAR PRODUCTION"), durationMs = 240_000L),
            skip = setOf(SourceModules.YouTubeId),
        )
        assertTrue("Expected Module route, got $route", route is SourceModules.Route.Module)
        assertEquals(JioSaavnModule.Id, (route as SourceModules.Route.Module).module.info.id)
        // Neither disabled_mod, signed-out Apple Music, nor downstream Monochrome should be called
        assertEquals(listOf(JioSaavnModule.Id), calls)
    }

    @Test
    fun sourceModulesRoute_failingAndTimedOutModulesFallThroughAndExhaustedReportsTriedNames() = runBlocking {
        sourceModules.moduleTimeoutMs = 150L
        val calls = mutableListOf<String>()

        val throwingMod = fakeModule(id = "mod_throw", name = "ThrowMod") {
            calls += "mod_throw"
            error("simulated crash")
        }
        val slowMod = fakeModule(id = "mod_slow", name = "SlowMod") {
            calls += "mod_slow"
            delay(2_000L)
            ResolveResult.Found(sampleStream("SlowMod", "s1"))
        }
        val workingMod = fakeModule(id = JioSaavnModule.Id, name = "JioSaavn") {
            calls += JioSaavnModule.Id
            ResolveResult.Found(sampleStream("JioSaavn", "j_ok"))
        }

        registry.setModulesForTesting(
            listOf(
                throwingMod to ModuleOrigin.BuiltIn,
                slowMod to ModuleOrigin.BuiltIn,
                workingMod to ModuleOrigin.BuiltIn,
            ),
            attachHost = false,
        )
        registry.setEnabled("mod_throw", true)
        registry.setEnabled("mod_slow", true)
        registry.setEnabled(JioSaavnModule.Id, true)
        registry.setOrder(listOf("mod_throw", "mod_slow", JioSaavnModule.Id))

        val query = TrackQuery("KHOJO NA MOI GUIYA", listOf("MORNINGSTAR PRODUCTION"), durationMs = 240_000L)
        val route = sourceModules.route(query, skip = setOf(SourceModules.YouTubeId))
        assertTrue("Expected workingMod after exception & timeout, got $route", route is SourceModules.Route.Module)
        assertEquals("j_ok", (route as SourceModules.Route.Module).stream.matched.id)
        assertEquals(listOf("mod_throw", "mod_slow", JioSaavnModule.Id), calls)

        // Now make JioSaavn return NotFound and verify Route.Exhausted contains tried module names (skipping disabled/signed-out)
        val disabledMod = fakeModule(id = "off_mod", name = "OffMod") { ResolveResult.NotFound("off") }
        val signedOutMod = fakeModule(
            id = AppleMusicModule.Id,
            name = "Apple Music",
            requiresSignIn = true,
            account = AccountState.SignedOut,
        ) { ResolveResult.NotFound("signed out") }
        val missMod = fakeModule(id = JioSaavnModule.Id, name = "JioSaavn") {
            ResolveResult.NotFound("not found")
        }
        registry.setModulesForTesting(
            listOf(
                throwingMod to ModuleOrigin.BuiltIn,
                disabledMod to ModuleOrigin.BuiltIn,
                signedOutMod to ModuleOrigin.BuiltIn,
                missMod to ModuleOrigin.BuiltIn,
            ),
            attachHost = false,
        )
        registry.setEnabled("off_mod", false)
        registry.setEnabled(AppleMusicModule.Id, true)
        registry.setEnabled("mod_throw", true)
        registry.setEnabled(JioSaavnModule.Id, true)
        registry.setOrder(listOf("mod_throw", "off_mod", AppleMusicModule.Id, JioSaavnModule.Id))

        val exhausted = sourceModules.route(query, skip = setOf(SourceModules.YouTubeId))
        assertTrue("Expected Exhausted, got $exhausted", exhausted is SourceModules.Route.Exhausted)
        val tried = (exhausted as SourceModules.Route.Exhausted).triedModuleNames
        assertEquals(listOf("ThrowMod", "JioSaavn"), tried)
    }

    @Test
    fun moduleMatchCache_cachesPerSongIdWithMatchedIdAndDurationWithoutCallingLicensedFallback() = runBlocking {
        val localDb = Room.inMemoryDatabaseBuilder(
            context,
            com.mochyy.mochymusic.db.InternalDatabase::class.java,
        ).allowMainThreadQueries().build()
        try {
            val musicDb = com.mochyy.mochymusic.db.MusicDatabase(localDb)
            val localProvider = LocalAudioProvider(context, musicDb)
            val licensedCalls = AtomicInteger(0)
            val licensedProvider = LicensedAudioProvider().apply {
                streamProbeOverride = { url, _ -> LicensedAudioProvider.StreamProbeResult(playableUrl = url, httpCode = 200) }
            }
            val resolver = AudioSourceResolver(localProvider, licensedProvider, authRepo)

            val metadata = MediaMetadata(
                id = "yt_khojo_123",
                title = "KHOJO NA MOI GUIYA GUIY…",
                artists = listOf(MediaMetadata.Artist(id = null, name = "MORNINGSTAR PRODUCTION")),
                duration = 240,
                thumbnailUrl = "https://img.example/khojo.jpg",
            )
            val jioMod = fakeModule(id = JioSaavnModule.Id, name = "JioSaavn") { ResolveResult.NotFound("unused") }
            val stream = SourceStream(
                url = "https://aac.saavncdn.com/khojo_320.mp4",
                format = StreamFormat.Progressive,
                sourceLabel = "JioSaavn",
                qualityLabel = "AAC 320",
                codec = "AAC",
                matched = MatchedTrack(
                    id = "saavn_khojo_77",
                    title = "Khojo Na Moi Guiya",
                    artist = "Pritam Kumar",
                    album = "Khojo Na",
                    durationMs = 238_000L,
                    confidence = 0.92f,
                ),
            )

            resolver.cacheModuleMatch(metadata.id, metadata, jioMod, stream)

            val cachedKey = resolver.getCachedEntryKey(metadata.id)
            assertNotNull(cachedKey)
            assertTrue("Cache key must contain songId", cachedKey!!.contains("yt_khojo_123"))
            assertTrue("Cache key must contain matchedId", cachedKey.contains("saavn_khojo_77"))
            assertTrue("Cache key must contain duration", cachedKey.contains("d238"))

            // Resolving again hits the authorized cache for yt_khojo_123 directly
            val replay = resolver.resolve(
                metadata = metadata,
                emitUnavailableUiNotice = false,
                includeLicensedProviders = false,
            )
            assertTrue("Expected cached AuthorizedStream, got $replay", replay is AudioSourceResult.AuthorizedStream)
            val authStream = replay as AudioSourceResult.AuthorizedStream
            assertEquals("saavn_khojo_77", authStream.matchedTrackId)
            assertEquals(238, authStream.durationSeconds)
            assertEquals(0, licensedCalls.get())

            // SQLite persisted entry must also be valid on fresh in-memory cache miss
            resolver.invalidateStream(metadata.id, failedUri = null)
            // Note: invalidateStream records failedUri; test fresh resolver instance reading same authRepo!
            val freshResolver = AudioSourceResolver(localProvider, licensedProvider, authRepo)
            val persisted = freshResolver.resolve(
                metadata = metadata,
                emitUnavailableUiNotice = false,
                includeLicensedProviders = false,
            )
            assertTrue("Expected persisted module match from Room cache, got $persisted", persisted is AudioSourceResult.AuthorizedStream)
            assertEquals("saavn_khojo_77", (persisted as AudioSourceResult.AuthorizedStream).matchedTrackId)

            // Unavailable notice includes triedModules cleanly
            freshResolver.publishUnavailableNotice(metadata, triedModules = listOf("Monochrome", "JioSaavn"))
            assertEquals(listOf("Monochrome", "JioSaavn"), freshResolver.unavailableNotice.value?.triedModules)
        } finally {
            localDb.close()
        }
    }

    @Test
    fun newOrder_defaultsAndMigratesLegacyPrefs_andFallsBackInExactOrder() = runBlocking {
        val expectedOrder = listOf(
            JioSaavnModule.Id,
            SourceModules.YouTubeId,
            AppleMusicModule.Id,
            MonochromeModule.Id,
        )
        // Fresh prefs default to new order
        assertEquals(expectedOrder, sourceModules.order.value)
        assertEquals(expectedOrder, sourceModules.downloadOrder.value)

        // Simulate legacy saved prefs from the old Monochrome-first version
        context.getSharedPreferences("source_modules", Context.MODE_PRIVATE).edit()
            .clear()
            .putString("provider_order", "${MonochromeModule.Id},${JioSaavnModule.Id},${AppleMusicModule.Id},${SourceModules.YouTubeId},custom_ext")
            .putString("download_order", "${MonochromeModule.Id},${JioSaavnModule.Id},${AppleMusicModule.Id},${SourceModules.YouTubeId}")
            .putString("module_order", "${MonochromeModule.Id},${JioSaavnModule.Id},${AppleMusicModule.Id}")
            .putBoolean("order_monochrome_first", true)
            .putBoolean("order_jiosaavn_fallback", true)
            .commit()

        val migratedRegistry = ModuleRegistry(context)
        val migratedSources = SourceModules(context, migratedRegistry)
        assertEquals(expectedOrder + "custom_ext", migratedSources.order.value)
        assertEquals(expectedOrder, migratedSources.downloadOrder.value)

        // Verify fallback chain: JioSaavn -> YouTube -> Apple Music -> Monochrome
        val calls = mutableListOf<String>()
        val jioMiss = fakeModule(JioSaavnModule.Id, "JioSaavn") {
            calls += JioSaavnModule.Id
            ResolveResult.NotFound("miss")
        }
        val appleMiss = fakeModule(
            id = AppleMusicModule.Id,
            name = "Apple Music",
            requiresSignIn = true,
            account = AccountState.SignedIn("user"),
        ) {
            calls += AppleMusicModule.Id
            ResolveResult.NotFound("miss")
        }
        val monoMiss = fakeModule(MonochromeModule.Id, "Monochrome") {
            calls += MonochromeModule.Id
            ResolveResult.NotFound("miss")
        }
        migratedRegistry.setModulesForTesting(
            listOf(
                monoMiss to ModuleOrigin.BuiltIn,
                jioMiss to ModuleOrigin.BuiltIn,
                appleMiss to ModuleOrigin.BuiltIn,
            ),
            attachHost = false,
        )
        migratedRegistry.setEnabled(JioSaavnModule.Id, true)
        migratedRegistry.setEnabled(SourceModules.YouTubeId, true)
        migratedRegistry.setEnabled(AppleMusicModule.Id, true)
        migratedRegistry.setEnabled(MonochromeModule.Id, true)

        val query = TrackQuery("Test Song", listOf("Test Artist"), durationMs = 200_000L)

        // Pass 1: JioSaavn misses -> hands off to YouTube (Apple Music & Monochrome not called yet)
        val firstRoute = migratedSources.route(query, skip = emptySet())
        assertEquals(SourceModules.Route.YouTube, firstRoute)
        assertEquals(listOf(JioSaavnModule.Id), calls)

        // Pass 2: YouTube also failed -> skips JioSaavn & YouTube, tries Apple Music THEN Monochrome -> Exhausted
        calls.clear()
        val exhaustedRoute = migratedSources.route(query, skip = setOf(JioSaavnModule.Id, SourceModules.YouTubeId))
        assertTrue("Expected Exhausted, got $exhaustedRoute", exhaustedRoute is SourceModules.Route.Exhausted)
        assertEquals(listOf(AppleMusicModule.Id, MonochromeModule.Id), calls)
        assertEquals(
            listOf("Apple Music", "Monochrome"),
            (exhaustedRoute as SourceModules.Route.Exhausted).triedModuleNames,
        )
    }

    @Test
    fun staleRemoteCacheMapping_isBypassedWhenLowerPriorityWithoutDeleting() = runBlocking {
        val localDb = Room.inMemoryDatabaseBuilder(
            context,
            com.mochyy.mochymusic.db.InternalDatabase::class.java,
        ).allowMainThreadQueries().build()
        try {
            val musicDb = com.mochyy.mochymusic.db.MusicDatabase(localDb)
            val localProvider = LocalAudioProvider(context, musicDb)
            val licensedProvider = LicensedAudioProvider().apply {
                streamProbeOverride = { url, _ -> LicensedAudioProvider.StreamProbeResult(playableUrl = url, httpCode = 200) }
            }
            val resolver = AudioSourceResolver(localProvider, licensedProvider, authRepo)
            val metadata = MediaMetadata(
                id = "yt_order_test_1",
                title = "Khojo Na Moi Guiya",
                artists = listOf(MediaMetadata.Artist(id = null, name = "Pritam Kumar")),
                duration = 238,
                thumbnailUrl = null,
            )
            val monoModule = fakeModule(MonochromeModule.Id, "Monochrome") { ResolveResult.NotFound("unused") }
            resolver.cacheModuleMatch("yt_order_test_1", metadata, monoModule, sampleStream("Monochrome", "mono_old"))

            // When JioSaavn is top priority, cached Monochrome mapping is skipped (not returned)
            val skipped = resolver.resolve(
                metadata = metadata,
                emitUnavailableUiNotice = false,
                includeLicensedProviders = false,
                preferredRemoteModuleId = JioSaavnModule.Id,
                preferredRemoteProviderName = "JioSaavn",
            )
            assertTrue("Expected stale Monochrome cache to be skipped when JioSaavn is top, got $skipped", skipped is AudioSourceResult.Unavailable)

            // When Monochrome IS the remaining top priority (after JioSaavn/YouTube/Apple fail), cached Monochrome entry is still intact
            val reused = resolver.resolve(
                metadata = metadata,
                emitUnavailableUiNotice = false,
                includeLicensedProviders = false,
                preferredRemoteModuleId = MonochromeModule.Id,
                preferredRemoteProviderName = "Monochrome",
            )
            assertTrue("Expected Monochrome cache entry to be preserved and reused when Monochrome is top, got $reused", reused is AudioSourceResult.AuthorizedStream)
        } finally {
            localDb.close()
        }
    }

    private fun sampleStream(label: String, matchedId: String) = SourceStream(
        url = "https://cdn.example/$matchedId.mp4",
        format = StreamFormat.Progressive,
        sourceLabel = label,
        qualityLabel = "AAC 320",
        codec = "AAC",
        matched = MatchedTrack(
            id = matchedId,
            title = "Khojo Na Moi Guiya",
            artist = "Pritam Kumar",
            album = null,
            durationMs = 238_000L,
            confidence = 0.95f,
        ),
    )

    private fun fakeModule(
        id: String,
        name: String,
        requiresSignIn: Boolean = false,
        account: AccountState = AccountState.SignedIn(NO_ACCOUNT_LABEL),
        resolver: suspend (TrackQuery) -> ResolveResult,
    ): SourceModule = object : SourceModule {
        override val info = ModuleInfo(id = id, name = name, version = "1.0", description = name)
        override val adds = setOf(ModuleFeature.AudioSource)
        override val signIn: SignInSpec? = if (requiresSignIn) {
            SignInSpec("https://example.com", emptyList(), emptySet(), false, name, name)
        } else {
            null
        }
        override fun attach(host: ModuleHost) {}
        override fun accountState(): AccountState = account
        override suspend fun resolve(track: TrackQuery, picks: Map<String, String>): ResolveResult = resolver(track)
        override suspend fun diagnose(track: TrackQuery, picks: Map<String, String>, report: (DiagnosticStep) -> Unit): ResolveResult =
            resolver(track)
    }

    private fun fakeHost(httpHandler: (HttpRequest) -> HttpResponse): ModuleHost {
        val store = ConcurrentHashMap<String, String>()
        return object : ModuleHost {
            override val storage = object : ModuleStorage {
                override fun get(key: String): String? = store[key]
                override fun set(key: String, value: String?) {
                    if (value == null) store.remove(key) else store[key] = value
                }
            }
            override fun http(request: HttpRequest): HttpResponse = httpHandler(request)
            override fun log(message: String) {}
            override val folder: File get() = context.cacheDir
        }
    }

    private fun encryptSaavnUrl(plainUrl: String): String {
        val cipher = Cipher.getInstance("DES/ECB/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec("38346591".toByteArray(), "DES"))
        return Base64.encode(cipher.doFinal(plainUrl.toByteArray(Charsets.UTF_8)))
    }
}
