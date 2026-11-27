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
        val activity = controller.create().start().resume().visible().get()
        assertNotNull(activity)
    }

    @Test
    fun musicService_createsWithoutCrashing() {
        val service = Robolectric.buildService(MusicService::class.java).create().get()
        assertNotNull(service)
    }
}
