package com.mochyy.mochymusic.wallpaper

import android.app.WallpaperManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.service.wallpaper.WallpaperService
import android.util.LruCache
import android.view.SurfaceHolder
import androidx.core.content.ContextCompat
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.size.Size as CoilSize
import coil3.toBitmap
import com.mochyy.mochymusic.ui.player.LivingArtworkPaletteCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import timber.log.Timber

private const val TAG = "LivingWallpaperService"

/**
 * Official Android [WallpaperService] powering ASL Beats' Living Lock Screen.
 *
 * Performance & battery guarantees:
 * - Renders ONLY while [isVisible] is true and a valid surface exists.
 * - Immediately halts rendering and unregisters as an active audio-visual consumer
 *   when hidden or destroyed (no background loops, no wake locks).
 * - Respects configurable 15/24/30/60 FPS limits, Battery Saver mode, and Android system power save.
 * - Caches decoded album artwork in a bounded LRU cache and trims memory on low-memory callbacks.
 * - Receives playback state via both in-process [MusicVisualStateBus] StateFlow and process-safe
 *   broadcast/SharedPreferences snapshots.
 */
class LivingWallpaperService : WallpaperService() {

    private val artworkCache = object : LruCache<String, Bitmap>(MAX_CACHED_ARTWORKS) {
        override fun sizeOf(key: String, value: Bitmap): Int = 1
    }

    override fun onCreateEngine(): Engine = LivingWallpaperEngine()

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            artworkCache.evictAll()
            LivingArtworkPaletteCache.trimOnLowMemory()
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        artworkCache.evictAll()
        LivingArtworkPaletteCache.trimOnLowMemory()
    }

    inner class LivingWallpaperEngine : Engine() {

        private val renderer = LivingWallpaperRenderer()
        private var renderThread: HandlerThread? = null
        private var renderHandler: Handler? = null
        private var engineScope: CoroutineScope? = null

        @Volatile
        private var surfaceReady = false

        @Volatile
        private var isEngineVisible = false

        @Volatile
        private var surfaceWidth = 0

        @Volatile
        private var surfaceHeight = 0

        @Volatile
        private var currentSettings: LivingWallpaperSettings = LivingWallpaperSettings.Default

        @Volatile
        private var currentVisualState: MusicVisualState = MusicVisualState.Idle

        @Volatile
        private var currentArtworkUrl: String? = null

        @Volatile
        private var currentArtworkBitmap: Bitmap? = null

        private var artworkLoadJob: Job? = null
        private var lastFrameNanos: Long = 0L
        private var consumerRegistered = false
        private var receiversRegistered = false

        private val powerManager: PowerManager? by lazy {
            getSystemService(Context.POWER_SERVICE) as? PowerManager
        }

        private val stateReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent == null) return
                when (intent.action) {
                    MusicVisualStateBus.ACTION_VISUAL_STATE_UPDATED -> {
                        val decoded = MusicVisualStateBus.decodeBroadcastIntent(intent, currentVisualState)
                        onVisualStateUpdated(decoded)
                    }
                    LivingWallpaperSettingsRepository.ACTION_SETTINGS_UPDATED -> {
                        currentSettings = LivingWallpaperSettingsRepository.readMirroredSync(applicationContext)
                        if (isEngineVisible && surfaceReady) {
                            scheduleNextFrame(0L)
                        }
                    }
                }
            }
        }

        private val drawRunnable = Runnable { drawSingleFrame() }

        override fun onCreate(surfaceHolder: SurfaceHolder?) {
            super.onCreate(surfaceHolder)
            setOffsetNotificationsEnabled(true)

            currentSettings = LivingWallpaperSettingsRepository.readMirroredSync(applicationContext)
            val live = MusicVisualStateBus.state.value
            currentVisualState = if (live.songId != null || live.activeVibeProfile != null) {
                live
            } else {
                MusicVisualStateBus.readPersistedSnapshot(applicationContext)
            }

            val thread = HandlerThread("asl-living-wallpaper-render").apply { start() }
            renderThread = thread
            renderHandler = Handler(thread.looper)

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            engineScope = scope
            scope.launch {
                MusicVisualStateBus.state.collectLatest { state ->
                    if (state.updatedAtMs >= currentVisualState.updatedAtMs) {
                        onVisualStateUpdated(state)
                    }
                }
            }

            registerStateReceivers()
            maybeLoadArtwork(currentVisualState.artworkUrl)
        }

        override fun onSurfaceCreated(holder: SurfaceHolder?) {
            super.onSurfaceCreated(holder)
            surfaceReady = true
            if (isEngineVisible) {
                startRenderingLoop()
            }
        }

        override fun onSurfaceChanged(holder: SurfaceHolder?, format: Int, width: Int, height: Int) {
            super.onSurfaceChanged(holder, format, width, height)
            surfaceWidth = width
            surfaceHeight = height
            surfaceReady = width > 0 && height > 0
            if (isEngineVisible && surfaceReady) {
                startRenderingLoop()
            }
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder?) {
            surfaceReady = false
            stopRenderingLoop()
            super.onSurfaceDestroyed(holder)
        }

        override fun onVisibilityChanged(visible: Boolean) {
            super.onVisibilityChanged(visible)
            isEngineVisible = visible
            if (visible) {
                currentSettings = LivingWallpaperSettingsRepository.readMirroredSync(applicationContext)
                if (!consumerRegistered) {
                    MusicVisualStateBus.registerVisualConsumer()
                    consumerRegistered = true
                }
                startRenderingLoop()
            } else {
                stopRenderingLoop()
                if (consumerRegistered) {
                    MusicVisualStateBus.unregisterVisualConsumer()
                    consumerRegistered = false
                }
            }
        }

        override fun onOffsetsChanged(
            xOffset: Float,
            yOffset: Float,
            xOffsetStep: Float,
            yOffsetStep: Float,
            xPixelOffset: Int,
            yPixelOffset: Int,
        ) {
            super.onOffsetsChanged(xOffset, yOffset, xOffsetStep, yOffsetStep, xPixelOffset, yPixelOffset)
            renderer.setParallaxOffset((xOffset - 0.5f) * 2f)
        }

        override fun onDestroy() {
            isEngineVisible = false
            surfaceReady = false
            stopRenderingLoop()
            if (consumerRegistered) {
                MusicVisualStateBus.unregisterVisualConsumer()
                consumerRegistered = false
            }
            unregisterStateReceivers()
            artworkLoadJob?.cancel()
            artworkLoadJob = null
            engineScope?.cancel()
            engineScope = null
            renderHandler?.removeCallbacksAndMessages(null)
            renderHandler = null
            renderThread?.quitSafely()
            renderThread = null
            currentArtworkBitmap = null
            super.onDestroy()
        }

        private fun onVisualStateUpdated(state: MusicVisualState) {
            currentVisualState = state
            maybeLoadArtwork(state.artworkUrl)
        }

        private fun maybeLoadArtwork(url: String?) {
            if (url.isNullOrBlank()) {
                currentArtworkUrl = null
                currentArtworkBitmap = null
                return
            }
            if (url == currentArtworkUrl && currentArtworkBitmap != null && currentArtworkBitmap?.isRecycled == false) {
                return
            }
            currentArtworkUrl = url
            artworkCache.get(url)?.takeIf { !it.isRecycled }?.let { cached ->
                currentArtworkBitmap = cached
                return
            }
            artworkLoadJob?.cancel()
            artworkLoadJob = engineScope?.launch(Dispatchers.IO) {
                val bmp = runCatching {
                    val req = ImageRequest.Builder(applicationContext)
                        .data(url)
                        .size(CoilSize(ARTWORK_DECODE_PX, ARTWORK_DECODE_PX))
                        .allowHardware(false)
                        .build()
                    applicationContext.imageLoader.execute(req).image?.toBitmap()
                }.getOrNull()
                if (bmp != null && !bmp.isRecycled && currentArtworkUrl == url) {
                    artworkCache.put(url, bmp)
                    currentArtworkBitmap = bmp
                }
            }
        }

        private fun startRenderingLoop() {
            if (!isEngineVisible || !surfaceReady) return
            lastFrameNanos = 0L
            scheduleNextFrame(0L)
        }

        private fun stopRenderingLoop() {
            renderHandler?.removeCallbacks(drawRunnable)
            lastFrameNanos = 0L
        }

        private fun scheduleNextFrame(delayMs: Long) {
            val handler = renderHandler ?: return
            handler.removeCallbacks(drawRunnable)
            if (!isEngineVisible || !surfaceReady) return
            handler.postDelayed(drawRunnable, delayMs.coerceAtLeast(0L))
        }

        private fun drawSingleFrame() {
            if (!isEngineVisible || !surfaceReady) return
            val holder = surfaceHolder ?: return
            val w = surfaceWidth
            val h = surfaceHeight
            if (w <= 0 || h <= 0) return

            val settings = currentSettings
            val sysPowerSave = powerManager?.isPowerSaveMode == true
            val targetFps = settings.effectiveFps(systemPowerSaveMode = sysPowerSave).coerceIn(10, 60)
            val frameBudgetMs = (1000L / targetFps).coerceAtLeast(16L)

            val nowNanos = System.nanoTime()
            val dtSec = if (lastFrameNanos == 0L) {
                1f / targetFps
            } else {
                ((nowNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0.008f, 0.12f)
            }
            lastFrameNanos = nowNanos

            var canvas: android.graphics.Canvas? = null
            try {
                canvas = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    holder.lockHardwareCanvas()
                } else {
                    holder.lockCanvas()
                }
                if (canvas != null) {
                    if (!settings.enabled) {
                        canvas.drawColor(android.graphics.Color.BLACK)
                    } else {
                        renderer.renderFrame(
                            canvas = canvas,
                            width = w,
                            height = h,
                            dtSec = dtSec,
                            settings = settings,
                            visualState = currentVisualState,
                            artworkBitmap = if (settings.dynamicAlbumArtwork) currentArtworkBitmap else null,
                            systemPowerSaveMode = sysPowerSave,
                        )
                    }
                }
            } catch (e: Throwable) {
                Timber.tag(TAG).w(e, "Skipped wallpaper frame due to surface state")
            } finally {
                if (canvas != null) {
                    runCatching { holder.unlockCanvasAndPost(canvas) }
                }
            }

            if (isEngineVisible && surfaceReady) {
                val drawCostMs = ((System.nanoTime() - nowNanos) / 1_000_000L).coerceAtLeast(0L)
                // If disabled, render once and stop scheduling frames to save 100% battery
                if (settings.enabled) {
                    scheduleNextFrame((frameBudgetMs - drawCostMs).coerceAtLeast(8L))
                }
            }
        }

        private fun registerStateReceivers() {
            if (receiversRegistered) return
            val filter = IntentFilter().apply {
                addAction(MusicVisualStateBus.ACTION_VISUAL_STATE_UPDATED)
                addAction(LivingWallpaperSettingsRepository.ACTION_SETTINGS_UPDATED)
            }
            runCatching {
                ContextCompat.registerReceiver(
                    applicationContext,
                    stateReceiver,
                    filter,
                    ContextCompat.RECEIVER_NOT_EXPORTED,
                )
                receiversRegistered = true
            }
        }

        private fun unregisterStateReceivers() {
            if (!receiversRegistered) return
            runCatching { applicationContext.unregisterReceiver(stateReceiver) }
            receiversRegistered = false
        }
    }

    companion object {
        private const val MAX_CACHED_ARTWORKS = 6
        private const val ARTWORK_DECODE_PX = 512

        /**
         * Builds the official Android system Live Wallpaper Preview & Apply intent.
         * Never silently replaces the user's wallpaper.
         */
        fun buildPreviewAndApplyIntent(context: Context): Intent {
            val component = ComponentName(context.packageName, LivingWallpaperService::class.java.name)
            val direct = Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER).apply {
                putExtra(WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT, component)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return if (direct.resolveActivity(context.packageManager) != null) {
                direct
            } else {
                Intent(WallpaperManager.ACTION_LIVE_WALLPAPER_CHOOSER).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
        }

        fun isCurrentlyActiveWallpaper(context: Context): Boolean {
            return runCatching {
                val wm = WallpaperManager.getInstance(context)
                val info = wm.wallpaperInfo ?: return@runCatching false
                info.packageName == context.packageName &&
                    info.serviceName == LivingWallpaperService::class.java.name
            }.getOrDefault(false)
        }
    }
}
