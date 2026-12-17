package com.mochyy.mochymusic

import android.app.Application
import android.content.ComponentName
import android.net.Uri
import android.os.Binder
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.PlaybackException
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.transformer.ExportException
import androidx.test.core.app.ApplicationProvider
import com.mochyy.mochymusic.extensions.findNextMediaItemById
import com.mochyy.mochymusic.extensions.getQueueWindows
import com.mochyy.mochymusic.extensions.toMediaItem
import com.mochyy.mochymusic.models.MediaMetadata
import com.mochyy.mochymusic.playback.MusicService
import com.mochyy.mochymusic.playback.StreamInspector
import com.mochyy.mochymusic.playback.custom.DynamicResolvingMediaSource
import com.mochyy.mochymusic.playback.custom.NoProviderException
import com.mochyy.mochymusic.ui.player.PlaybackClock
import com.mochyy.mochymusic.ui.player.canvasMimeType
import com.mochyy.mochymusic.ui.player.share.song.Fetched
import com.mochyy.mochymusic.ui.player.share.song.ShareMusicVideo
import com.mochyy.mochymusic.ui.player.share.song.SongShareSession
import com.mochyy.mochymusic.ui.player.share.song.clippedItem
import com.mochyy.mochymusic.ui.player.share.song.export.ShareAudioFade
import com.mochyy.mochymusic.ui.player.share.song.export.ShareMediaSources
import com.mochyy.mochymusic.ui.player.share.song.isShareConnectionProblem
import com.mochyy.mochymusic.ui.player.share.song.trackFor
import com.mochyy.mochymusic.utils.VideoStreams
import com.mochyy.mochymusic.utils.VideoTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.FileNotFoundException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@UnstableApi
class VideoShareAndPlayerFixTest {

    private fun sampleMetadata(id: String = "song_123"): MediaMetadata = MediaMetadata(
        id = id,
        title = "Midnight City",
        artists = listOf(MediaMetadata.Artist(id = "art_1", name = "M83")),
        duration = 240,
        thumbnailUrl = "https://example.invalid/cover.jpg",
    )

    @Test
    fun isShareConnectionProblem_doesNotBlameNoProviderOrLocalErrorsOnInternet() {
        val noProvider = NoProviderException("Audio source unavailable")
        assertFalse(noProvider.isShareConnectionProblem())

        val wrappedInPlayback = PlaybackException(
            "Audio error",
            noProvider,
            PlaybackException.ERROR_CODE_REMOTE_ERROR,
        )
        val wrappedInExportUnspecified = ExportException.createForAssetLoader(
            wrappedInPlayback,
            ExportException.ERROR_CODE_IO_UNSPECIFIED,
        )
        assertFalse(wrappedInExportUnspecified.isShareConnectionProblem())

        val fileMissingExport = ExportException.createForAssetLoader(
            FileNotFoundException("carrier.png"),
            ExportException.ERROR_CODE_IO_FILE_NOT_FOUND,
        )
        assertFalse(fileMissingExport.isShareConnectionProblem())

        val parserFailure = ExportException.createForAssetLoader(
            ParserException.createForMalformedContainer("Invalid MP4", null),
            ExportException.ERROR_CODE_IO_UNSPECIFIED,
        )
        assertFalse(parserFailure.isShareConnectionProblem())

        val encoderFailure = ExportException.createForAssetLoader(
            RuntimeException("Encoder init failed"),
            ExportException.ERROR_CODE_ENCODER_INIT_FAILED,
        )
        assertFalse(encoderFailure.isShareConnectionProblem())
    }

    @Test
    fun isShareConnectionProblem_identifiesActualNetworkAndHttpFailures() {
        val unknownHost = ExportException.createForAssetLoader(
            UnknownHostException("offline.example"),
            ExportException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        )
        assertTrue(unknownHost.isShareConnectionProblem())

        val connectTimeout = IOException(SocketTimeoutException("timed out"))
        assertTrue(connectTimeout.isShareConnectionProblem())

        val connectRefused = ConnectException("Connection refused")
        assertTrue(connectRefused.isShareConnectionProblem())

        val httpFailure = HttpDataSource.HttpDataSourceException(
            IOException("HTTP stream reset"),
            DataSpec(Uri.parse("https://example.invalid/stream.mp4")),
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            HttpDataSource.HttpDataSourceException.TYPE_OPEN,
        )
        assertTrue(httpFailure.isShareConnectionProblem())
    }

    @Test
    fun musicService_shareMediaSourceFactory_wrapsSongInDynamicResolvingMediaSource() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).setComponentNameAndServiceForBindService(
            ComponentName(app, MusicService::class.java),
            Binder(),
        )
        val controller = Robolectric.buildService(MusicService::class.java)
        try {
            val service = controller.create().get()
            val songItem = clippedItem(sampleMetadata("stream_song_1").toMediaItem().buildUpon(), 10_000L, 10_000L)
            val source = service.shareMediaSourceFactory().createMediaSource(songItem)
            assertTrue(
                "Video share must resolve audio via DynamicResolvingMediaSource rather than bypassing deviceStream/routeStream",
                source is DynamicResolvingMediaSource,
            )
        } finally {
            runCatching { controller.destroy() }
        }
    }

    @Test
    fun shareMediaSources_routesSongAndWebMediaCorrectlyEvenWhenSongIdEmpty() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val songDelegate = DefaultMediaSourceFactory(context)
        val webDelegate = DefaultMediaSourceFactory(context)

        val stubSongFactory = object : MediaSource.Factory by songDelegate {
            var createdFor: MediaItem? = null
            override fun createMediaSource(mediaItem: MediaItem): MediaSource {
                createdFor = mediaItem
                return songDelegate.createMediaSource(mediaItem)
            }
        }
        val stubWebFactory = object : MediaSource.Factory by webDelegate {
            var createdFor: MediaItem? = null
            override fun createMediaSource(mediaItem: MediaItem): MediaSource {
                createdFor = mediaItem
                return webDelegate.createMediaSource(mediaItem)
            }
        }

        val router = ShareMediaSources(songId = "track_42", song = stubSongFactory, web = stubWebFactory)
        val songItem = MediaItem.Builder().setMediaId("track_42").setUri("https://example.invalid/audio.m4a").build()
        val carrierItem = MediaItem.Builder().setUri("file:///cache/carrier.png").setMimeType(MimeTypes.IMAGE_PNG).build()

        router.createMediaSource(songItem)
        assertSame(songItem, stubSongFactory.createdFor)
        assertNull(stubWebFactory.createdFor)

        router.createMediaSource(carrierItem)
        assertSame(carrierItem, stubWebFactory.createdFor)

        // Ensure an empty carrier mediaId cannot collide if songId is blank.
        val emptySongRouter = ShareMediaSources(songId = "", song = stubSongFactory, web = stubWebFactory)
        stubSongFactory.createdFor = null
        emptySongRouter.createMediaSource(carrierItem)
        assertNull(stubSongFactory.createdFor)
    }

    @Test
    fun shareVideoSelection_picksH264WithinCapAndDetectsCanvasMimeTypes() {
        val tracks = listOf(
            VideoTrack(itag = 136, url = "https://example.invalid/720.mp4", mimeType = "video/mp4", codecs = "avc1.4d401f", width = 1280, height = 720, fps = 30, bitrate = 1_500_000, initRange = null, indexRange = null, contentLength = null),
            VideoTrack(itag = 248, url = "https://example.invalid/1080.webm", mimeType = "video/webm", codecs = "vp9", width = 1920, height = 1080, fps = 60, bitrate = 2_500_000, initRange = null, indexRange = null, contentLength = null),
            VideoTrack(itag = 137, url = "https://example.invalid/1080.mp4", mimeType = "video/mp4", codecs = "avc1.640028", width = 1920, height = 1080, fps = 30, bitrate = 3_000_000, initRange = null, indexRange = null, contentLength = null),
        )
        val streams = VideoStreams(videoId = "mv_1", tracks = tracks, headers = emptyMap(), expiresAtMs = Long.MAX_VALUE, durationMs = 240_000L)
        val mv = ShareMusicVideo("mv_1", streams) { it }

        assertEquals(137, mv.trackFor(1080)?.itag)
        assertEquals(136, mv.trackFor(720)?.itag)
        assertEquals(MimeTypes.APPLICATION_M3U8, canvasMimeType("https://cdn.example/canvas/master.m3u8?token=1"))
        assertEquals(MimeTypes.VIDEO_MP4, canvasMimeType("https://cdn.example/canvas/loop.mp4"))

        val webmOnly = ShareMusicVideo("mv_2", streams.copy(tracks = listOf(tracks[1]))) { it }
        assertEquals("video/webm", webmOnly.trackFor(1080)?.mimeType)
    }

    @Test
    fun shareAudioFade_andClippedItem_produceValidEnvelopeAndBounds() {
        val clipped = clippedItem(sampleMetadata().toMediaItem().buildUpon(), startMs = -500L, lengthMs = 10_000L)
        assertEquals(0L, clipped.clippingConfiguration.startPositionMs)
        assertEquals(10_000L, clipped.clippingConfiguration.endPositionMs)

        val session = SongShareSession(sampleMetadata()).apply {
            setWindow(startMs = 235_000L, lengthMs = 15_000L)
        }
        assertEquals(225_000L, session.windowStartMs)
        assertEquals(15_000L, session.windowLengthMs)

        val fade = ShareAudioFade(lengthMs = 5_000L)
        val format = fade.configure(androidx.media3.common.audio.AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT))
        fade.flush()
        val buf = ByteBuffer.allocateDirect(480 * 4).order(ByteOrder.nativeOrder())
        repeat(480 * 2) { buf.putShort(10_000) }
        buf.flip()
        fade.queueInput(buf)
        val out = fade.output
        assertEquals(480 * 4, out.remaining())
        assertEquals(0, out.short.toInt())
        assertEquals(C.ENCODING_PCM_16BIT, format.encoding)
    }

    @Test
    fun playbackClock_resetsPositionWhenMediaIdChanges() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val player = ExoPlayer.Builder(context).build()
        try {
            player.setMediaItems(
                listOf(
                    sampleMetadata("track_a").toMediaItem(),
                    sampleMetadata("track_b").toMediaItem(),
                ),
            )
            player.prepare()
            player.seekTo(0, 45_000L)
            val clock = PlaybackClock(player = { player })
            val posA = clock()
            assertTrue("Expected initial track A position near 45s, got $posA", posA >= 40_000L)

            SystemClock.sleep(10)
            player.seekTo(1, 0L)
            val posB = clock()
            assertTrue("Expected track B position reset near 0ms, got $posB", posB < 5_000L)
        } finally {
            player.release()
        }
    }

    @Test
    fun playerExtensionsAndStreamInspector_handleEmptyOrOutOfBoundsTimelinesSafely() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val player = ExoPlayer.Builder(context).build()
        try {
            assertTrue(player.getQueueWindows().isEmpty())
            assertNull(player.findNextMediaItemById("missing"))

            val inspector = StreamInspector()
            val invalidEvent = AnalyticsListener.EventTime(
                /* realtimeMs = */ 0L,
                Timeline.EMPTY,
                /* windowIndex = */ 2,
                /* mediaPeriodId = */ null,
                /* eventPlaybackPositionMs = */ 0L,
                Timeline.EMPTY,
                /* currentWindowIndex = */ 0,
                /* currentMediaPeriodId = */ null,
                /* currentPlaybackPositionMs = */ 0L,
                /* totalBufferedDurationMs = */ 0L,
            )
            // Must not throw IndexOutOfBoundsException when windowIndex is out of range of EMPTY timeline.
            inspector.onAudioInputFormatChanged(invalidEvent, Format.Builder().setSampleRate(48_000).build(), null)
        } finally {
            player.release()
        }
    }
}
