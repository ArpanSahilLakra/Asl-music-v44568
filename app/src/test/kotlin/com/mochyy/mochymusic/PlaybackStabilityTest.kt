package com.mochyy.mochymusic

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessingPipeline
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import com.google.common.collect.ImmutableList
import com.mochyy.mochymusic.eq.AudioFxService
import com.mochyy.mochymusic.eq.audio.CustomEqualizerAudioProcessor
import com.mochyy.mochymusic.eq.audio.LoudnessAudioProcessor
import com.mochyy.mochymusic.eq.audio.ReverbAudioProcessor
import com.mochyy.mochymusic.eq.audio.SpatialAudioProcessor
import com.mochyy.mochymusic.playback.audio.AudiusTrackDto
import com.mochyy.mochymusic.playback.audio.AudiusUserDto
import com.mochyy.mochymusic.playback.audio.CrossmixTransitionAudioProcessor
import com.mochyy.mochymusic.playback.audio.HapticAudioProcessor
import com.mochyy.mochymusic.playback.audio.LicensedAudioProvider
import com.mochyy.mochymusic.playback.audio.SilenceDetectorAudioProcessor
import com.mochyy.mochymusic.utils.NetworkConnectivityObserver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@UnstableApi
class PlaybackStabilityTest {

    @Test
    fun networkConnectivityObserver_treatsEmulatorUnvalidatedInternetAsConnected() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val activeNetwork = cm.activeNetwork
        val capabilities = ShadowNetworkCapabilities.newInstance()
        shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        // Intentionally do NOT add NET_CAPABILITY_VALIDATED (common on cloud/Android emulators)
        shadowOf(cm).setNetworkCapabilities(activeNetwork, capabilities)

        val observer = NetworkConnectivityObserver(context)
        try {
            assertTrue(
                "Emulator with NET_CAPABILITY_INTERNET (without VALIDATED) must be considered online",
                observer.isCurrentlyConnected(),
            )

            // Captive portal should still be treated as offline
            shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
            shadowOf(cm).setNetworkCapabilities(activeNetwork, capabilities)
            assertFalse(
                "Captive portal network must not be considered connected",
                observer.isCurrentlyConnected(),
            )
        } finally {
            observer.unregister()
        }
    }

    @Test
    fun audioProcessingPipeline_passesStereoPcmThroughAllProcessorsWithoutDropping() {
        val audioFx = AudioFxService()
        val processors = ImmutableList.of<AudioProcessor>(
            CustomEqualizerAudioProcessor(),
            SpatialAudioProcessor(audioFx),
            ReverbAudioProcessor(audioFx),
            LoudnessAudioProcessor(audioFx),
            SilenceDetectorAudioProcessor(onLongSilence = {}),
            HapticAudioProcessor(onHapticUpdate = { _, _ -> }),
            CrossmixTransitionAudioProcessor(),
        )

        val pipeline = AudioProcessingPipeline(processors)
        val inputFormat = AudioProcessor.AudioFormat(44_100, 2, C.ENCODING_PCM_16BIT)
        val configured = pipeline.configure(inputFormat)
        assertEquals(44_100, configured.sampleRate)
        assertEquals(2, configured.channelCount)
        assertEquals(C.ENCODING_PCM_16BIT, configured.encoding)

        pipeline.flush()
        assertTrue("AudioProcessingPipeline should be operational", pipeline.isOperational)

        // Feed multiple frames of non-silent stereo 16-bit PCM (512 frames = 2048 bytes per chunk)
        var totalOutputBytes = 0
        var nonZeroSamples = 0
        repeat(4) { chunk ->
            val input = ByteBuffer.allocateDirect(2048).order(ByteOrder.nativeOrder())
            for (frame in 0 until 512) {
                val sample = (((frame + chunk * 512) % 64) * 300).toShort()
                input.putShort(sample)
                input.putShort(sample)
            }
            input.flip()

            pipeline.queueInput(input)
            var out = pipeline.getOutput()
            while (out.hasRemaining()) {
                totalOutputBytes += out.remaining()
                while (out.remaining() >= 2) {
                    if (out.short.toInt() != 0) nonZeroSamples++
                }
                out = pipeline.getOutput()
            }
        }

        assertTrue(
            "Expected PCM audio bytes to flow through full processor chain, got $totalOutputBytes bytes",
            totalOutputBytes > 0,
        )
        assertTrue(
            "Expected non-zero audio samples after processing, got $nonZeroSamples",
            nonZeroSamples > 0,
        )
        pipeline.reset()
    }

    @Test
    fun licensedAudioProvider_ranksMultipleCandidatesAndExcludesFailedUris() {
        val provider = LicensedAudioProvider()
        val tracks = listOf(
            AudiusTrackDto(
                id = "track_1",
                title = "Blinding Lights",
                duration = 200,
                isStreamable = true,
                user = AudiusUserDto(name = "The Weeknd"),
            ),
            AudiusTrackDto(
                id = "track_2",
                title = "Blinding Lights (Official Audio)",
                duration = 202,
                isStreamable = true,
                user = AudiusUserDto(name = "The Weeknd"),
            ),
            AudiusTrackDto(
                id = "track_remix",
                title = "Blinding Lights Remix",
                duration = 205,
                isStreamable = true,
                user = AudiusUserDto(name = "The Weeknd"),
            ),
            AudiusTrackDto(
                id = "track_wrong_artist",
                title = "Blinding Lights",
                duration = 200,
                isStreamable = true,
                user = AudiusUserDto(name = "Cover Collective"),
            ),
            AudiusTrackDto(
                id = "track_3",
                title = "Unrelated Classical Piece",
                duration = 400,
                isStreamable = true,
                user = AudiusUserDto(name = "Beethoven"),
            ),
        )

        val ranked = provider.rankAuthorizedTracks(
            tracks = tracks,
            targetTitle = "blinding lights",
            targetArtists = listOf("the weeknd"),
            targetDurationSec = 200,
            baseUrl = "https://api.audius.co",
            excludedUris = emptySet(),
        )
        assertEquals(2, ranked.size)
        assertEquals("track_1", ranked[0].matchedTrackId)
        assertEquals("track_2", ranked[1].matchedTrackId)

        val afterExclusion = provider.rankAuthorizedTracks(
            tracks = tracks,
            targetTitle = "blinding lights",
            targetArtists = listOf("the weeknd"),
            targetDurationSec = 200,
            baseUrl = "https://api.audius.co",
            excludedUris = setOf(ranked[0].uri),
        )
        assertEquals(1, afterExclusion.size)
        assertEquals("track_2", afterExclusion[0].matchedTrackId)
    }
}
