package com.mochyy.mochymusic

import android.content.Intent
import com.mochyy.mochymusic.playback.MusicService
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MainActivityLaunchTest {

    @Test
    fun mainActivity_launchesWithoutCrashing() {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val controller = Robolectric.buildActivity(MainActivity::class.java, intent)
        try {
            val activity = controller.create().start().resume().get()
            assertNotNull(activity)
        } finally {
            runCatching { controller.pause().stop().destroy() }
        }
    }

    @Test
    fun musicService_createsWithoutCrashing() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        org.robolectric.Shadows.shadowOf(app).setComponentNameAndServiceForBindService(
            android.content.ComponentName(app, MusicService::class.java),
            android.os.Binder(),
        )
        val controller = Robolectric.buildService(MusicService::class.java)
        try {
            val service = controller.create().get()
            assertNotNull(service)
        } finally {
            runCatching { controller.destroy() }
        }
    }

    @Test
    fun musicService_startingPlaybackDoesNotAutoPauseFromDoubleAudioFocus() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        org.robolectric.Shadows.shadowOf(app).setComponentNameAndServiceForBindService(
            android.content.ComponentName(app, MusicService::class.java),
            android.os.Binder(),
        )
        val audioManager = app.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
        val shadowAudioManager = org.robolectric.Shadows.shadowOf(audioManager)
        shadowAudioManager.setNextFocusRequestResponse(android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED)

        val controller = Robolectric.buildService(MusicService::class.java)
        try {
            val service = controller.create().get()
            val testItem = androidx.media3.common.MediaItem.Builder()
                .setMediaId("test_song_focus_1")
                .setUri("https://example.invalid/test.mp4")
                .build()

            service.player.setMediaItem(testItem)
            service.player.prepare()
            service.player.playWhenReady = true
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

            // Verify MusicService owns audio focus alone and ExoPlayer did NOT auto-pause.
            org.junit.Assert.assertTrue(
                "player.playWhenReady should remain true after starting playback",
                service.player.playWhenReady,
            )
            org.junit.Assert.assertTrue(
                "MusicService should hold audio focus for playback",
                service.hasAudioFocusForPlayback(),
            )
        } finally {
            runCatching { controller.destroy() }
        }
    }

    @Test
    fun licensedAudioProvider_skipsExcludedFailedUriOnRetry() {
        val provider = com.mochyy.mochymusic.playback.audio.LicensedAudioProvider()
        val tracks = listOf(
            com.mochyy.mochymusic.playback.audio.AudiusTrackDto(
                id = "track_primary",
                title = "Midnight City",
                duration = 240,
                isStreamable = true,
                user = com.mochyy.mochymusic.playback.audio.AudiusUserDto(name = "M83"),
            ),
            com.mochyy.mochymusic.playback.audio.AudiusTrackDto(
                id = "track_backup",
                title = "Midnight City",
                duration = 242,
                isStreamable = true,
                user = com.mochyy.mochymusic.playback.audio.AudiusUserDto(name = "M83"),
            ),
        )
        val first = provider.findBestAuthorizedTrack(
            tracks = tracks,
            targetTitle = "midnight city",
            targetArtists = listOf("m83"),
            targetDurationSec = 240,
            baseUrl = "https://api.audius.co",
            excludedUris = emptySet(),
        )
        assertNotNull(first)
        val retry = provider.findBestAuthorizedTrack(
            tracks = tracks,
            targetTitle = "midnight city",
            targetArtists = listOf("m83"),
            targetDurationSec = 240,
            baseUrl = "https://api.audius.co",
            excludedUris = setOf(first!!.uri),
        )
        assertNotNull(retry)
        org.junit.Assert.assertNotEquals(
            "Retry must pick an alternate stream URI instead of the failed one",
            first.uri,
            retry!!.uri,
        )
    }
}
