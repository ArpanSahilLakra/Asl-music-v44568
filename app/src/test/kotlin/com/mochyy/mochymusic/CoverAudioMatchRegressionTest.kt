package com.mochyy.mochymusic

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mochyy.mochymusic.canvas.CanvasArtwork
import com.mochyy.mochymusic.db.AuthorizedAudioCacheEntity
import com.mochyy.mochymusic.db.AuthorizedAudioDatabase
import com.mochyy.mochymusic.db.AuthorizedAudioRepository
import com.mochyy.mochymusic.models.MediaMetadata
import com.mochyy.mochymusic.module.CatalogTrack
import com.mochyy.mochymusic.module.TrackMatcher
import com.mochyy.mochymusic.module.TrackQuery
import com.mochyy.mochymusic.playback.audio.AudioSourceResult
import com.mochyy.mochymusic.playback.audio.AuthorizedSourceType
import com.mochyy.mochymusic.playback.audio.LicensedAudioProvider
import com.mochyy.mochymusic.playback.audio.LocalAudioProvider
import com.mochyy.mochymusic.ui.player.CanvasArtworkPlaybackCache
import com.mochyy.mochymusic.ui.player.SongCarousel
import com.mochyy.mochymusic.ui.player.models.QueueItemData
import com.mochyy.mochymusic.ui.player.models.QueueState
import com.mochyy.mochymusic.ui.player.models.TrackInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentLinkedQueue
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CoverAudioMatchRegressionTest {

    private lateinit var authDb: AuthorizedAudioDatabase
    private lateinit var authRepo: AuthorizedAudioRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        authDb = Room.inMemoryDatabaseBuilder(context, AuthorizedAudioDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        authRepo = AuthorizedAudioRepository(authDb.authorizedAudioDao())
        CanvasArtworkPlaybackCache.clear()
    }

    @After
    fun tearDown() {
        CanvasArtworkPlaybackCache.clear()
        authDb.close()
    }

    @Test
    fun trackMatcher_prioritizesExactSourceIdAndRejectsWeakMismatches() {
        val queryWithSourceId = TrackQuery(
            title = "Midnight City",
            artists = listOf("M83"),
            durationMs = 243_000L,
            sourceId = "mono_exact_42",
        )
        val candidates = listOf(
            CatalogTrack(id = "mono_wrong_1", title = "Midnight City", artist = "M83", durationMs = 243_000L),
            CatalogTrack(id = "mono_exact_42", title = "Midnight City", artist = "M83", durationMs = 243_000L),
        )
        val rankedById = TrackMatcher.ranked(queryWithSourceId, candidates)
        assertEquals("mono_exact_42", rankedById.firstOrNull()?.track?.id)

        val strictQuery = TrackQuery(
            title = "Blinding Lights",
            artists = listOf("The Weeknd"),
            durationMs = 200_000L,
        )
        val weakCandidates = listOf(
            CatalogTrack(id = "remix", title = "Blinding Lights Remix", artist = "The Weeknd", durationMs = 200_000L),
            CatalogTrack(id = "live", title = "Blinding Lights (Live)", artist = "The Weeknd", durationMs = 200_000L),
            CatalogTrack(id = "inst", title = "Blinding Lights (Instrumental)", artist = "The Weeknd", durationMs = 200_000L),
            CatalogTrack(id = "wrong_artist", title = "Blinding Lights", artist = "Tribute Ensemble", durationMs = 200_000L),
            CatalogTrack(id = "wrong_duration", title = "Blinding Lights", artist = "The Weeknd", durationMs = 260_000L),
            CatalogTrack(id = "different_title", title = "Blinding Lights Part II", artist = "The Weeknd", durationMs = 200_000L),
        )
        val matchedWeak = TrackMatcher.ranked(strictQuery, weakCandidates)
        assertTrue("Expected all mismatched variants/artists/durations to be rejected, got ${matchedWeak.map { it.track.id }}", matchedWeak.isEmpty())
    }

    @Test
    fun localScoreCandidate_rejectsArtistSubstringDurationAndParensVersionMismatches() {
        // Common stop-word/short-word overlap in artist name must not score as a match
        val shortWordArtistMismatch = LocalAudioProvider.scoreCandidate(
            targetTitle = LocalAudioProvider.normalizeToken("Starboy"),
            targetArtists = listOf(LocalAudioProvider.normalizeToken("The Weeknd")),
            targetDurationSec = 230,
            candidateTitle = LocalAudioProvider.normalizeToken("Starboy"),
            candidateArtists = listOf(LocalAudioProvider.normalizeToken("The Rolling Stones")),
            candidateDurationSec = 230,
        )
        assertEquals(0, shortWordArtistMismatch)

        // Version inside parens with "Audio" must still be caught via raw title
        val liveAudioMismatch = LocalAudioProvider.scoreCandidate(
            targetTitle = LocalAudioProvider.normalizeToken("Midnight City"),
            targetArtists = listOf(LocalAudioProvider.normalizeToken("M83")),
            targetDurationSec = 243,
            candidateTitle = LocalAudioProvider.normalizeToken("Midnight City (Live Audio)"),
            candidateArtists = listOf(LocalAudioProvider.normalizeToken("M83")),
            candidateDurationSec = 243,
            rawTargetTitle = "Midnight City",
            rawCandidateTitle = "Midnight City (Live Audio)",
        )
        assertEquals(0, liveAudioMismatch)

        // Duration mismatch > 12s must be rejected
        val durationMismatch = LocalAudioProvider.scoreCandidate(
            targetTitle = LocalAudioProvider.normalizeToken("Midnight City"),
            targetArtists = listOf(LocalAudioProvider.normalizeToken("M83")),
            targetDurationSec = 243,
            candidateTitle = LocalAudioProvider.normalizeToken("Midnight City"),
            candidateArtists = listOf(LocalAudioProvider.normalizeToken("M83")),
            candidateDurationSec = 180,
        )
        assertEquals(0, durationMismatch)
    }

    @Test
    fun licensedAudioProvider_doesNotSubstituteUnrelatedTrendingOrPublicDomainAudio() = runBlocking {
        val bodies = ConcurrentLinkedQueue(
            listOf(
                """{"data":[]}""",
                """{"data":[{"id":"trend_1","title":"Random Trending Song","duration":210,"is_streamable":true,"user":{"name":"Random DJ"}}]}"""
            )
        )
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val body = (bodies.poll() ?: """{"data":[]}""").toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val provider = LicensedAudioProvider()
            provider.setBaseUrlForTesting("http://127.0.0.1:${server.address.port}")
            val metadata = MediaMetadata(
                id = "yt_missing_123",
                title = "Very Obscure Nonexistent Track Xyzzy",
                artists = listOf(MediaMetadata.Artist(id = null, name = "Obscure Artist Qwerty")),
                duration = 215,
                thumbnailUrl = "https://img.example/cover.jpg",
            )
            val resolved = provider.resolve(metadata, emptySet())
            assertNull("Must return null instead of substituting unrelated trending/public-domain audio", resolved)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun authorizedAudioRepository_ignoresAndEvictsPollutedEntriesWithoutTouchingLocalFiles() = runBlocking {
        val dao = authDb.authorizedAudioDao()

        // 1. Polluted Beethoven fallback row saved under a pop song ID
        dao.upsertAuthorizedSource(
            AuthorizedAudioCacheEntity(
                songId = "pop_song_1",
                title = "Blinding Lights",
                artist = "The Weeknd",
                normalizedTitle = "blinding lights",
                normalizedArtist = "the weeknd",
                streamUri = "https://upload.wikimedia.org/wikipedia/commons/b/b2/Beethoven_Moonlight_Sonata_%281st_movement%29.ogg",
                sourceType = AuthorizedSourceType.LICENSED_CREATIVE_COMMONS.name,
                providerLabel = "Public Domain Stream",
                licenseLabel = "Creative Commons Public Domain",
                durationSeconds = 200,
            )
        )
        val pollutedResult = authRepo.getCachedStream(
            songId = "pop_song_1",
            normalizedTitle = "blinding lights",
            normalizedArtist = "the weeknd",
            expectedTitle = "Blinding Lights",
            expectedArtists = listOf("The Weeknd"),
            expectedDurationSec = 200,
        )
        assertNull("Polluted public domain stream must be rejected", pollutedResult)
        assertNull("Polluted remote cache entry must be evicted", dao.getBySongId("pop_song_1"))

        // 2. Empty-artist normalized row must NOT match arbitrary other songs
        dao.upsertAuthorizedSource(
            AuthorizedAudioCacheEntity(
                songId = "other_song_99",
                title = "Sunrise",
                artist = "Artist Alpha",
                normalizedTitle = "sunrise",
                normalizedArtist = "",
                streamUri = "https://cdn.example/sunrise_alpha.m4a",
                sourceType = AuthorizedSourceType.LICENSED_CREATIVE_COMMONS.name,
                providerLabel = "Audius Authorized Catalog",
                licenseLabel = "CC",
                durationSeconds = 190,
            )
        )
        val wildcardCollision = authRepo.getCachedStream(
            songId = "requested_song_100",
            normalizedTitle = "sunrise",
            normalizedArtist = "",
            expectedTitle = "Sunrise",
            expectedArtists = listOf("Artist Beta"),
            expectedDurationSec = 240,
        )
        assertNull("Empty normalizedArtist must never match another artist's song", wildcardCollision)

        // 3. Valid LOCAL_DEVICE user entry must remain intact and resolvable
        dao.upsertAuthorizedSource(
            AuthorizedAudioCacheEntity(
                songId = "local_song_1",
                title = "My Recording",
                artist = "Me",
                normalizedTitle = "my recording",
                normalizedArtist = "me",
                streamUri = "content://media/external/audio/media/55",
                sourceType = AuthorizedSourceType.LOCAL_DEVICE.name,
                providerLabel = "Local Device Music",
                licenseLabel = "User Device Local Audio",
                durationSeconds = 180,
            )
        )
        val localResult = authRepo.getCachedStream(
            songId = "local_song_1",
            normalizedTitle = "my recording",
            normalizedArtist = "me",
            expectedTitle = "My Recording",
            expectedArtists = listOf("Me"),
            expectedDurationSec = 180,
        )
        assertNotNull("LOCAL_DEVICE entry must remain preserved", localResult)
        assertEquals("content://media/external/audio/media/55", localResult?.uri)
    }

    @Test
    fun authorizedStream_customCacheKeyDistinguishesDifferentMatchedTracks() {
        val meta = MediaMetadata(
            id = "same_media_id",
            title = "Song A",
            artists = listOf(MediaMetadata.Artist(null, "Artist A")),
            duration = 200,
        )
        val item1 = AudioSourceResult.AuthorizedStream(
            uri = "https://cdn.example/track_one.mp3",
            title = "Song A",
            artist = "Artist A",
            sourceType = AuthorizedSourceType.LICENSED_CREATIVE_COMMONS,
            providerLabel = "Audius Authorized Catalog",
            licenseLabel = "CC",
            matchedTrackId = "audius_1",
        ).toMedia3MediaItem(mediaId = meta.id, fallbackMetadata = meta)

        val item2 = AudioSourceResult.AuthorizedStream(
            uri = "https://cdn.example/track_two.mp3",
            title = "Song A",
            artist = "Artist A",
            sourceType = AuthorizedSourceType.LICENSED_CREATIVE_COMMONS,
            providerLabel = "Audius Authorized Catalog",
            licenseLabel = "CC",
            matchedTrackId = "audius_2",
        ).toMedia3MediaItem(mediaId = meta.id, fallbackMetadata = meta)

        assertNotEquals(
            item1.localConfiguration?.customCacheKey,
            item2.localConfiguration?.customCacheKey,
        )
    }

    @Test
    fun canvasCache_invalidatesEntryWhenMetadataChangesForSameMediaId() {
        val canvas = CanvasArtwork(
            videoUrl = "https://cdn.example/canvas.m3u8",
            name = "Midnight City",
            artist = "M83",
        )
        CanvasArtworkPlaybackCache.put(
            mediaId = "vid_1",
            artwork = canvas,
            expectedTitle = "Midnight City",
            expectedArtist = "M83",
        )
        assertNotNull(
            CanvasArtworkPlaybackCache.get(
                mediaId = "vid_1",
                expectedTitle = "Midnight City",
                expectedArtist = "M83",
            )
        )
        // Different song title for same mediaId must invalidate and return null
        assertNull(
            CanvasArtworkPlaybackCache.get(
                mediaId = "vid_1",
                expectedTitle = "Completely Different Song",
                expectedArtist = "M83",
            )
        )
    }

    @Test
    fun songCarousel_placeholderToQueueTransitionPreservesStepAndDedupesSlots() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val carousel = SongCarousel(scope)
            val trackA = TrackInfo(
                mediaId = "song_a",
                title = "Song A",
                artist = "Artist A",
                thumbnailUrl = "https://img.example/a.jpg",
            )
            // Initial frame before queue windows arrive
            carousel.onQueue(QueueState(items = emptyList(), currentIndex = -1), trackA)
            assertEquals(0, carousel.step)
            assertEquals(1, carousel.slots.size)

            // Queue arrives with ExoPlayer window.uid != mediaId.hashCode()
            val queue = QueueState(
                items = listOf(
                    QueueItemData(uid = 9001, mediaId = "song_a", title = "Song A", artist = "Artist A", artworkUri = android.net.Uri.parse("https://img.example/a.jpg")),
                    QueueItemData(uid = 9002, mediaId = "song_b", title = "Song B", artist = "Artist B", artworkUri = android.net.Uri.parse("https://img.example/b.jpg")),
                ),
                currentIndex = 0,
            )
            carousel.onQueue(queue, trackA)
            assertEquals("Transitioning from placeholder to queue for same song must not advance step", 0, carousel.step)
            assertEquals(listOf(9001, 9002), carousel.slots.map { it.uid })
            assertEquals(1, carousel.slots.count { it.mediaId == "song_a" })
        } finally {
            scope.cancel()
        }
    }
}
