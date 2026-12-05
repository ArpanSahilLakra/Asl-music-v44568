package com.mochyy.mochymusic.wallpaper

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import com.mochyy.mochymusic.vibe.VibeParticleStyle
import com.mochyy.mochymusic.vibe.VibeVisualMapper
import com.mochyy.mochymusic.vibe.VibeVisualTheme
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Pure native Android [Canvas] rendering engine for Living Lock Screen.
 *
 * Designed for AMOLED power efficiency and Mali/Adreno GPU stability:
 * - Zero per-frame object/array allocations in the particle/wave loops.
 * - No expensive per-frame RenderScript/BlurMaskFilter passes.
 * - Gracefully animates even when live PCM audio spectrum is unavailable.
 * - Reusable both inside [LivingWallpaperService.Engine] and in the Compose Studio preview.
 */
class LivingWallpaperRenderer(maxParticles: Int = MAX_PARTICLES) {

    val particleCapacity: Int = maxParticles.coerceIn(16, MAX_PARTICLES)

    private val pX = FloatArray(particleCapacity)
    private val pY = FloatArray(particleCapacity)
    private val pVx = FloatArray(particleCapacity)
    private val pVy = FloatArray(particleCapacity)
    private val pSize = FloatArray(particleCapacity)
    private val pAlpha = FloatArray(particleCapacity)
    private val pPhase = FloatArray(particleCapacity)

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val particlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val rainPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val artworkPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dimPaint = Paint()
    private val wavePath = Path()
    private val clipPath = Path()
    private val artRect = RectF()
    private val drawMatrix = Matrix()

    private var elapsedSec = 0f
    private var smoothBass = 0f
    private var smoothMid = 0f
    private var smoothTreble = 0f
    private var smoothBeat = 0f
    private var parallaxOffsetX = 0f

    // Cached gradient metadata so we avoid unnecessary Shader allocations unless dimensions/colors change
    private var cachedBgW = -1
    private var cachedBgH = -1
    private var cachedBgTop = 0
    private var cachedBgBottom = 0
    private var cachedBgShader: LinearGradient? = null

    init {
        seedParticles()
    }

    fun setParallaxOffset(xOffset: Float) {
        parallaxOffsetX = xOffset.coerceIn(-1f, 1f)
    }

    fun reset() {
        elapsedSec = 0f
        smoothBass = 0f
        smoothMid = 0f
        smoothTreble = 0f
        smoothBeat = 0f
        cachedBgShader = null
        cachedBgW = -1
        seedParticles()
    }

    private fun seedParticles() {
        for (i in 0 until particleCapacity) {
            val phi = (i + 1) * 0.6180339887f
            pX[i] = phi % 1f
            pY[i] = ((i * 0.381966f) + 0.09f) % 1f
            val angle = i * 2.3999632f
            pVx[i] = cos(angle) * (0.015f + (i % 5) * 0.006f)
            pVy[i] = -0.022f - (i % 7) * 0.008f
            pSize[i] = 1.8f + (i % 5) * 1.1f
            pAlpha[i] = 0.20f + (i % 5) * 0.13f
            pPhase[i] = (i * 0.85f) % (2f * PI.toFloat())
        }
    }

    /**
     * Resolves the effective visual theme & colors given the user's [LivingWallpaperSettings]
     * and the current [MusicVisualState].
     */
    fun resolveVisualTheme(
        settings: LivingWallpaperSettings,
        visualState: MusicVisualState,
    ): ResolvedWallpaperVisuals {
        val vibeProfile = visualState.activeVibeProfile ?: settings.activeVibeProfile
        val mappedVibe = vibeProfile?.let { VibeVisualMapper.mapToVisualTheme(it) }
        val fixedTheme = VibeVisualMapper.findFixedTheme(settings.fixedThemeId)

        val baseTheme: VibeVisualTheme = when (settings.followSource) {
            WallpaperFollowSource.FIXED_THEME -> fixedTheme
            WallpaperFollowSource.CURRENT_PLAYLIST -> mappedVibe ?: fixedTheme
            WallpaperFollowSource.CURRENT_SONG -> {
                if (settings.autoThemeSelection && mappedVibe != null) {
                    mappedVibe
                } else {
                    fixedTheme
                }
            }
        }

        val useArtworkColors = settings.dynamicAlbumArtwork &&
            settings.followSource != WallpaperFollowSource.FIXED_THEME &&
            visualState.songId != null

        val primary = if (useArtworkColors && settings.followSource == WallpaperFollowSource.CURRENT_SONG) {
            blendColors(visualState.palettePrimaryArgb, baseTheme.primaryColorArgb, 0.35f)
        } else {
            baseTheme.primaryColorArgb
        }
        val secondary = if (useArtworkColors && settings.followSource == WallpaperFollowSource.CURRENT_SONG) {
            blendColors(visualState.paletteSecondaryArgb, baseTheme.secondaryColorArgb, 0.35f)
        } else {
            baseTheme.secondaryColorArgb
        }
        val accent = if (useArtworkColors) {
            blendColors(visualState.paletteParticleArgb, baseTheme.accentColorArgb, 0.45f)
        } else {
            baseTheme.accentColorArgb
        }
        val background = if (settings.amoledBlackMode) {
            Color.BLACK
        } else if (useArtworkColors) {
            visualState.paletteSurfaceArgb
        } else {
            baseTheme.backgroundColorArgb
        }

        val resolvedMode = if (settings.autoThemeSelection && settings.followSource == WallpaperFollowSource.CURRENT_PLAYLIST && mappedVibe != null) {
            mappedVibe.recommendedMode
        } else {
            settings.mode
        }

        return ResolvedWallpaperVisuals(
            mode = resolvedMode,
            primaryArgb = primary,
            secondaryArgb = secondary,
            accentArgb = accent,
            backgroundArgb = background,
            particleStyle = baseTheme.particleStyle,
            themeMotionSpeed = baseTheme.motionSpeed,
            themeBeatSensitivity = baseTheme.beatSensitivity,
            themeParticleDensity = baseTheme.particleDensity,
        )
    }

    /**
     * Advances simulation state by [dtSec] and renders a single frame onto [canvas].
     */
    fun renderFrame(
        canvas: Canvas,
        width: Int,
        height: Int,
        dtSec: Float,
        settings: LivingWallpaperSettings,
        visualState: MusicVisualState,
        artworkBitmap: Bitmap? = null,
        systemPowerSaveMode: Boolean = false,
    ) {
        if (width <= 0 || height <= 0) return

        val clampedDt = dtSec.coerceIn(0.004f, 0.1f)
        val visuals = resolveVisualTheme(settings, visualState)
        val speedMult = settings.effectiveSpeedMultiplier(systemPowerSaveMode) * visuals.themeMotionSpeed
        val particleMult = settings.effectiveParticleMultiplier(systemPowerSaveMode) * visuals.themeParticleDensity
        val beatAllowed = settings.beatReaction && !settings.reducedMotion

        elapsedSec += clampedDt * speedMult

        // Smooth audio telemetry or gentle ambient harmonic curve when paused/unavailable
        val targetBass: Float
        val targetMid: Float
        val targetTreble: Float
        val targetBeat: Float

        if (visualState.isPlaying && visualState.hasRealAudioSpectrum && beatAllowed) {
            targetBass = (visualState.bassEnergy * visuals.themeBeatSensitivity).coerceIn(0f, 1f)
            targetMid = visualState.midEnergy.coerceIn(0f, 1f)
            targetTreble = visualState.trebleEnergy.coerceIn(0f, 1f)
            targetBeat = (visualState.beatImpulse * visuals.themeBeatSensitivity).coerceIn(0f, 1f)
        } else if (visualState.isPlaying && beatAllowed) {
            val t = elapsedSec
            targetBass = 0.24f + 0.16f * (0.5f + 0.5f * sin(t * 1.9f))
            targetMid = 0.18f + 0.12f * (0.5f + 0.5f * sin(t * 1.2f + 1.1f))
            targetTreble = 0.15f + 0.10f * (0.5f + 0.5f * cos(t * 0.9f + 2.1f))
            targetBeat = (0.5f + 0.5f * sin(t * 3.1f)).let { if (it > 0.85f) (it - 0.85f) * 3.5f else 0f }
        } else {
            // Calm idle breathing even when no song is playing
            targetBass = 0.08f + 0.04f * (0.5f + 0.5f * sin(elapsedSec * 0.55f))
            targetMid = 0.07f + 0.03f * (0.5f + 0.5f * cos(elapsedSec * 0.45f))
            targetTreble = 0.06f
            targetBeat = 0f
        }

        val attack = (clampedDt * 12f).coerceIn(0.05f, 1f)
        val release = (clampedDt * 4.5f).coerceIn(0.02f, 1f)
        smoothBass += (targetBass - smoothBass) * if (targetBass > smoothBass) attack else release
        smoothMid += (targetMid - smoothMid) * if (targetMid > smoothMid) attack else release
        smoothTreble += (targetTreble - smoothTreble) * if (targetTreble > smoothTreble) attack else release
        smoothBeat = maxOf(targetBeat, smoothBeat * (1f - clampedDt * 5.5f).coerceIn(0f, 1f))

        // Update particles
        val activeParticleCount = (particleCapacity * particleMult).toInt().coerceIn(0, particleCapacity)
        val isRain = visuals.mode == LivingWallpaperMode.DREAM && visuals.particleStyle == VibeParticleStyle.RAIN_DRIFT
        val motionBoost = 1f + smoothBass * 1.5f + smoothBeat * 1.2f
        for (i in 0 until activeParticleCount) {
            if (isRain) {
                pX[i] = (pX[i] + 0.015f * clampedDt * speedMult + 1f) % 1f
                pY[i] = (pY[i] + (0.28f + (i % 5) * 0.08f) * clampedDt * speedMult * (0.75f + smoothBass * 0.6f)) % 1f
            } else {
                var nx = pX[i] + pVx[i] * clampedDt * speedMult * motionBoost
                var ny = pY[i] + pVy[i] * clampedDt * speedMult * motionBoost
                if (nx < 0f) nx += 1f else if (nx > 1f) nx -= 1f
                if (ny < 0f) ny += 1f else if (ny > 1f) ny -= 1f
                pX[i] = nx
                pY[i] = ny
            }
            pPhase[i] = (pPhase[i] + clampedDt * (1.2f + smoothTreble * 2.2f)) % (2f * PI.toFloat())
        }

        // 1. Base background (AMOLED true black or subtle deep surface gradient)
        drawBaseBackground(canvas, width, height, visuals, settings.amoledBlackMode)

        // 2. Mode-specific composition
        when (visuals.mode) {
            LivingWallpaperMode.DREAM -> drawDreamMode(canvas, width, height, visuals, activeParticleCount, isRain)
            LivingWallpaperMode.PULSE -> drawPulseMode(canvas, width, height, visuals, visualState, activeParticleCount)
            LivingWallpaperMode.COSMOS -> drawCosmosMode(canvas, width, height, visuals, activeParticleCount)
            LivingWallpaperMode.AMBIENT -> drawAmbientMode(canvas, width, height, visuals)
            LivingWallpaperMode.ALBUM -> drawAlbumMode(canvas, width, height, visuals, artworkBitmap, activeParticleCount)
        }

        // 3. Brightness & AMOLED contrast control
        val dimAlpha = ((1f - settings.brightness.coerceIn(0.2f, 1f)) * 215f).toInt().coerceIn(0, 220)
        if (dimAlpha > 2) {
            dimPaint.color = Color.argb(dimAlpha, 0, 0, 0)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimPaint)
        }
    }

    private fun drawBaseBackground(
        canvas: Canvas,
        width: Int,
        height: Int,
        visuals: ResolvedWallpaperVisuals,
        amoledBlack: Boolean,
    ) {
        val topColor = if (amoledBlack) {
            Color.BLACK
        } else {
            visuals.backgroundArgb
        }
        val bottomColor = if (amoledBlack) {
            blendColors(Color.BLACK, visuals.primaryArgb, 0.14f)
        } else {
            blendColors(visuals.backgroundArgb, visuals.secondaryArgb, 0.24f)
        }

        if (cachedBgShader == null || cachedBgW != width || cachedBgH != height ||
            cachedBgTop != topColor || cachedBgBottom != bottomColor
        ) {
            cachedBgW = width
            cachedBgH = height
            cachedBgTop = topColor
            cachedBgBottom = bottomColor
            cachedBgShader = LinearGradient(
                0f,
                0f,
                0f,
                height.toFloat(),
                topColor,
                bottomColor,
                Shader.TileMode.CLAMP,
            )
        }
        bgPaint.shader = cachedBgShader
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)
    }

    private fun drawDreamMode(
        canvas: Canvas,
        width: Int,
        height: Int,
        visuals: ResolvedWallpaperVisuals,
        particleCount: Int,
        isRain: Boolean,
    ) {
        val w = width.toFloat()
        val h = height.toFloat()
        val parallaxPx = parallaxOffsetX * w * 0.08f

        // Two drifting cloud/aurora radial glows
        val cx1 = w * (0.35f + 0.14f * sin(elapsedSec * 0.32f)) + parallaxPx
        val cy1 = h * (0.28f + 0.08f * cos(elapsedSec * 0.25f))
        val r1 = min(w, h) * (0.72f + smoothBass * 0.18f)
        drawRadialOrb(canvas, cx1, cy1, r1, withAlpha(visuals.primaryArgb, 0.34f + smoothBass * 0.22f))

        val cx2 = w * (0.70f + 0.14f * cos(elapsedSec * 0.28f)) - parallaxPx * 0.6f
        val cy2 = h * (0.68f + 0.09f * sin(elapsedSec * 0.22f))
        val r2 = min(w, h) * (0.78f + smoothMid * 0.16f)
        drawRadialOrb(canvas, cx2, cy2, r2, withAlpha(visuals.secondaryArgb, 0.30f + smoothMid * 0.20f))

        // Soft drifting mist/cloud ribbons
        val ribbonAlpha = (0.12f + smoothMid * 0.12f).coerceIn(0.05f, 0.28f)
        wavePaint.color = withAlpha(visuals.accentArgb, ribbonAlpha)
        wavePaint.strokeWidth = min(w, h) * 0.045f
        for (layer in 0 until 2) {
            wavePath.reset()
            val baseY = h * (0.42f + layer * 0.18f)
            val amp = h * (0.025f + smoothBass * 0.02f)
            val steps = 16
            for (s in 0..steps) {
                val frac = s.toFloat() / steps
                val x = frac * w
                val y = baseY + sin(frac * 4.5f + elapsedSec * (0.55f + layer * 0.2f) + layer) * amp
                if (s == 0) wavePath.moveTo(x, y) else wavePath.lineTo(x, y)
            }
            canvas.drawPath(wavePath, wavePaint)
        }

        // Rain streaks or dreamy bokeh particles
        if (isRain) {
            rainPaint.strokeWidth = 2.2f
            for (i in 0 until particleCount) {
                val px = pX[i] * w
                val py = pY[i] * h
                val len = (18f + (i % 5) * 9f) * (0.85f + smoothBass * 0.5f)
                val alpha = (pAlpha[i] * (0.55f + smoothTreble * 0.45f)).coerceIn(0.08f, 0.65f)
                rainPaint.color = withAlpha(visuals.accentArgb, alpha)
                canvas.drawLine(px, py, px + len * 0.14f, py + len, rainPaint)
            }
        } else {
            drawFloatingParticles(canvas, w, h, visuals, particleCount, haloScale = 2.8f)
        }
    }

    private fun drawPulseMode(
        canvas: Canvas,
        width: Int,
        height: Int,
        visuals: ResolvedWallpaperVisuals,
        visualState: MusicVisualState,
        particleCount: Int,
    ) {
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w * 0.5f + parallaxOffsetX * w * 0.05f
        val cy = h * 0.48f

        // Central bass pulse core
        val coreRadius = min(w, h) * (0.34f + smoothBass * 0.24f + smoothBeat * 0.12f)
        drawRadialOrb(canvas, cx, cy, coreRadius * 1.6f, withAlpha(visuals.primaryArgb, 0.30f + smoothBass * 0.30f))
        drawRadialOrb(canvas, cx, cy, coreRadius, withAlpha(visuals.secondaryArgb, 0.28f + smoothBeat * 0.32f))

        // Concentric beat pulse rings
        for (ring in 0 until 3) {
            val ringPhase = (elapsedSec * 0.7f + ring * 0.33f) % 1f
            val r = min(w, h) * (0.14f + ringPhase * 0.44f + smoothBeat * 0.06f)
            val alpha = ((1f - ringPhase) * (0.35f + smoothBass * 0.45f)).coerceIn(0f, 0.8f)
            wavePaint.strokeWidth = 3f + smoothBeat * 4f
            wavePaint.color = withAlpha(if (ring % 2 == 0) visuals.primaryArgb else visuals.secondaryArgb, alpha)
            canvas.drawCircle(cx, cy, r, wavePaint)
        }

        // Reactive neon spectrum waves across the lower half
        val bins = visualState.spectrumSummary
        for (layer in 0 until 3) {
            wavePath.reset()
            val baseY = h * (0.58f + layer * 0.08f)
            val steps = 32
            for (s in 0..steps) {
                val frac = s.toFloat() / steps
                val x = frac * w
                val binEnergy = if (bins.isNotEmpty()) {
                    bins[(frac * (bins.size - 1)).toInt().coerceIn(0, bins.lastIndex)]
                } else {
                    (0.5f + 0.5f * sin(frac * 9f + elapsedSec * (2.1f + layer * 0.6f))) * (0.25f + smoothBass * 0.75f)
                }
                val envelope = sin(frac * PI.toFloat())
                val amp = h * (0.045f + smoothBass * 0.065f) * envelope * (0.4f + binEnergy * 0.9f)
                val y = baseY + sin(frac * (6f + layer * 2.5f) + elapsedSec * (2.0f + layer * 0.7f)) * amp
                if (s == 0) wavePath.moveTo(x, y) else wavePath.lineTo(x, y)
            }
            wavePaint.strokeWidth = (5.5f - layer * 1.2f) + smoothBeat * 2.5f
            val color = when (layer) {
                0 -> visuals.primaryArgb
                1 -> visuals.secondaryArgb
                else -> visuals.accentArgb
            }
            wavePaint.color = withAlpha(color, (0.65f - layer * 0.14f + smoothBeat * 0.2f).coerceIn(0.15f, 0.92f))
            canvas.drawPath(wavePath, wavePaint)
        }

        drawFloatingParticles(canvas, w, h, visuals, particleCount, haloScale = 2.0f)
    }

    private fun drawCosmosMode(
        canvas: Canvas,
        width: Int,
        height: Int,
        visuals: ResolvedWallpaperVisuals,
        particleCount: Int,
    ) {
        val w = width.toFloat()
        val h = height.toFloat()
        val parallaxPx = parallaxOffsetX * w * 0.09f

        // Deep nebula clouds
        drawRadialOrb(
            canvas,
            w * (0.25f + 0.08f * sin(elapsedSec * 0.18f)) + parallaxPx,
            h * 0.30f,
            min(w, h) * (0.78f + smoothBass * 0.14f),
            withAlpha(visuals.primaryArgb, 0.26f + smoothBass * 0.18f),
        )
        drawRadialOrb(
            canvas,
            w * (0.76f + 0.08f * cos(elapsedSec * 0.21f)) - parallaxPx,
            h * 0.72f,
            min(w, h) * (0.72f + smoothMid * 0.14f),
            withAlpha(visuals.secondaryArgb, 0.24f + smoothMid * 0.18f),
        )

        // Twinkling starfield + orbital galaxy particles
        val cx = w * 0.5f
        val cy = h * 0.45f
        for (i in 0 until particleCount) {
            val isOrbital = i % 3 == 0
            val px: Float
            val py: Float
            if (isOrbital) {
                val orbitRadius = min(w, h) * (0.12f + (i.toFloat() / particleCapacity) * 0.45f)
                val angle = pPhase[i] + elapsedSec * (0.18f + (i % 4) * 0.05f)
                px = cx + cos(angle) * orbitRadius + parallaxPx * 0.5f
                py = cy + sin(angle) * orbitRadius * 0.65f
            } else {
                px = (pX[i] * w + parallaxPx * (0.2f + (i % 3) * 0.15f) + w) % w
                py = pY[i] * h
            }
            val twinkle = 0.35f + 0.65f * (0.5f + 0.5f * sin(pPhase[i] * 2.2f + elapsedSec * 1.4f))
            val alpha = (pAlpha[i] * twinkle * (0.75f + smoothTreble * 0.6f)).coerceIn(0.06f, 0.95f)
            val radius = pSize[i] * (if (isOrbital) 1.3f else 0.95f) * (1f + smoothBass * 0.35f)
            val tint = if (i % 4 == 0) visuals.accentArgb else Color.WHITE

            particlePaint.color = withAlpha(tint, alpha * 0.28f)
            canvas.drawCircle(px, py, radius * 2.6f, particlePaint)
            particlePaint.color = withAlpha(tint, alpha)
            canvas.drawCircle(px, py, radius, particlePaint)
        }
    }

    private fun drawAmbientMode(
        canvas: Canvas,
        width: Int,
        height: Int,
        visuals: ResolvedWallpaperVisuals,
    ) {
        val w = width.toFloat()
        val h = height.toFloat()
        val breath = 0.5f + 0.5f * sin(elapsedSec * 0.42f)
        drawRadialOrb(
            canvas,
            w * (0.5f + 0.12f * sin(elapsedSec * 0.2f)),
            h * (0.36f + 0.06f * cos(elapsedSec * 0.18f)),
            min(w, h) * (0.85f + breath * 0.12f + smoothBass * 0.12f),
            withAlpha(visuals.primaryArgb, 0.28f + smoothBass * 0.16f),
        )
        drawRadialOrb(
            canvas,
            w * (0.5f - 0.12f * cos(elapsedSec * 0.19f)),
            h * (0.72f + 0.05f * sin(elapsedSec * 0.16f)),
            min(w, h) * (0.75f + smoothMid * 0.10f),
            withAlpha(visuals.secondaryArgb, 0.22f + smoothMid * 0.14f),
        )
    }

    private fun drawAlbumMode(
        canvas: Canvas,
        width: Int,
        height: Int,
        visuals: ResolvedWallpaperVisuals,
        artworkBitmap: Bitmap?,
        particleCount: Int,
    ) {
        val w = width.toFloat()
        val h = height.toFloat()

        // Dynamic palette halo behind the artwork
        drawRadialOrb(
            canvas,
            w * 0.5f,
            h * 0.44f,
            min(w, h) * (0.74f + smoothBass * 0.22f + smoothBeat * 0.10f),
            withAlpha(visuals.primaryArgb, 0.42f + smoothBass * 0.25f),
        )
        drawRadialOrb(
            canvas,
            w * 0.5f,
            h * 0.62f,
            min(w, h) * 0.62f,
            withAlpha(visuals.secondaryArgb, 0.26f + smoothMid * 0.18f),
        )

        if (artworkBitmap != null && !artworkBitmap.isRecycled) {
            val scalePulse = 1f + (smoothBass * 0.04f + smoothBeat * 0.025f).coerceIn(0f, 0.07f)
            val cardSize = min(w, h) * 0.66f * scalePulse
            val swayX = sin(elapsedSec * 0.5f) * w * 0.015f + parallaxOffsetX * w * 0.05f
            val swayY = cos(elapsedSec * 0.4f) * h * 0.010f
            val left = (w - cardSize) * 0.5f + swayX
            val top = h * 0.44f - cardSize * 0.5f + swayY
            val cornerRadius = cardSize * 0.10f

            artRect.set(left, top, left + cardSize, top + cardSize)
            clipPath.reset()
            clipPath.addRoundRect(artRect, cornerRadius, cornerRadius, Path.Direction.CW)

            canvas.save()
            canvas.clipPath(clipPath)
            drawMatrix.reset()
            val bw = artworkBitmap.width.coerceAtLeast(1).toFloat()
            val bh = artworkBitmap.height.coerceAtLeast(1).toFloat()
            val fillScale = maxOf(cardSize / bw, cardSize / bh)
            val dx = left + (cardSize - bw * fillScale) * 0.5f
            val dy = top + (cardSize - bh * fillScale) * 0.5f
            drawMatrix.setScale(fillScale, fillScale)
            drawMatrix.postTranslate(dx, dy)
            canvas.drawBitmap(artworkBitmap, drawMatrix, artworkPaint)
            canvas.restore()

            // Crisp luminous border synced to beat
            wavePaint.strokeWidth = 3f
            wavePaint.color = withAlpha(visuals.accentArgb, 0.28f + smoothBeat * 0.35f)
            canvas.drawRoundRect(artRect, cornerRadius, cornerRadius, wavePaint)
        }

        drawFloatingParticles(canvas, w, h, visuals, (particleCount * 0.65f).toInt(), haloScale = 2.4f)
    }

    private fun drawFloatingParticles(
        canvas: Canvas,
        w: Float,
        h: Float,
        visuals: ResolvedWallpaperVisuals,
        count: Int,
        haloScale: Float,
    ) {
        val boost = (0.55f + smoothBass * 0.55f + smoothBeat * 0.35f).coerceIn(0.3f, 1.3f)
        for (i in 0 until count) {
            val px = pX[i] * w
            val py = pY[i] * h
            val pulse = 0.6f + 0.4f * sin(pPhase[i])
            val alpha = (pAlpha[i] * pulse * boost).coerceIn(0.03f, 0.85f)
            val radius = pSize[i] * (1f + smoothBass * 0.45f)
            val color = when (i % 3) {
                0 -> visuals.primaryArgb
                1 -> visuals.secondaryArgb
                else -> visuals.accentArgb
            }
            particlePaint.color = withAlpha(color, alpha * 0.25f)
            canvas.drawCircle(px, py, radius * haloScale, particlePaint)
            particlePaint.color = withAlpha(color, alpha)
            canvas.drawCircle(px, py, radius, particlePaint)
        }
    }

    private fun drawRadialOrb(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        centerColor: Int,
    ) {
        if (radius <= 1f) return
        glowPaint.shader = RadialGradient(
            cx,
            cy,
            radius,
            intArrayOf(centerColor, withAlpha(centerColor, 0.35f * (Color.alpha(centerColor) / 255f)), Color.TRANSPARENT),
            floatArrayOf(0f, 0.48f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, radius, glowPaint)
    }

    private fun withAlpha(argb: Int, alphaFraction: Float): Int {
        val a = (alphaFraction.coerceIn(0f, 1f) * 255f).toInt()
        return Color.argb(a, Color.red(argb), Color.green(argb), Color.blue(argb))
    }

    private fun blendColors(c1: Int, c2: Int, ratio: Float): Int {
        val r = ratio.coerceIn(0f, 1f)
        val inv = 1f - r
        val red = (Color.red(c1) * inv + Color.red(c2) * r).toInt()
        val green = (Color.green(c1) * inv + Color.green(c2) * r).toInt()
        val blue = (Color.blue(c1) * inv + Color.blue(c2) * r).toInt()
        return Color.rgb(red, green, blue)
    }

    companion object {
        const val MAX_PARTICLES = 64
    }
}

data class ResolvedWallpaperVisuals(
    val mode: LivingWallpaperMode,
    val primaryArgb: Int,
    val secondaryArgb: Int,
    val accentArgb: Int,
    val backgroundArgb: Int,
    val particleStyle: VibeParticleStyle,
    val themeMotionSpeed: Float,
    val themeBeatSensitivity: Float,
    val themeParticleDensity: Float,
)
