// YearRecapVideoEncoder.kt
//
// Pure on-device 1080x1920 MP4 recap video generator using Android MediaCodec (H.264)
// + Surface Canvas + MediaMuxer. Zero server calls, zero API keys, and zero copyrighted
// song audio (silent MP4 so users can safely share anywhere or add trending audio on Reels).

package com.mochyy.mochymusic.ui.screens.recap

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.StatFs
import android.text.TextPaint
import android.text.TextUtils
import android.view.Surface
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

private const val VideoWidth = 1080
private const val VideoHeight = 1920
private const val VideoFps = 24
private const val VideoBitRate = 4_200_000
private const val VideoIFrameInterval = 2
private const val MinFreeStorageBytes = 60L * 1024L * 1024L // 60 MB safety margin

sealed interface YearRecapVideoResult {
    data class Success(val file: File, val durationMs: Long) : YearRecapVideoResult
    data class Error(val userMessage: String, val isLowStorage: Boolean = false) : YearRecapVideoResult
}

internal object YearRecapVideoEncoder {

    suspend fun generateRecapVideo(
        context: Context,
        data: YearRecapCardData,
        plan: RecapVideoPlan,
        artwork: RecapArtworkBundle,
        onProgress: (Float) -> Unit,
    ): YearRecapVideoResult = withContext(Dispatchers.Default) {
        val cacheDir = File(context.cacheDir, "recap_share").apply { mkdirs() }
        if (!hasEnoughStorage(cacheDir)) {
            return@withContext YearRecapVideoResult.Error(
                userMessage = "Phone mein kam storage hai. Kam se kam 60 MB free karke dobara try karo, ya Image Card share karo.",
                isLowStorage = true,
            )
        }

        val tempFile = File(cacheDir, "asl_beats_recap_${data.year}_tmp.mp4")
        val finalFile = File(cacheDir, "asl_beats_year_${data.year}.mp4")
        if (tempFile.exists()) tempFile.delete()

        var codec: MediaCodec? = null
        var inputSurface: Surface? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var trackIndex = -1
        var outputFrameIndex = 0L

        val frameDurationUs = 1_000_000L / VideoFps
        val totalFrames = ((plan.totalDurationMs / 1000.0) * VideoFps).roundToInt().coerceAtLeast(VideoFps)

        try {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, VideoWidth, VideoHeight).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, VideoBitRate)
                setInteger(MediaFormat.KEY_FRAME_RATE, VideoFps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, VideoIFrameInterval)
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                    setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                }
            }

            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            inputSurface = codec.createInputSurface()
            codec.start()

            muxer = MediaMuxer(tempFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val bufferInfo = MediaCodec.BufferInfo()

            var frameIdx = 0
            for (scene in plan.scenes) {
                val sceneFrames = ((scene.durationMs / 1000.0) * VideoFps).roundToInt().coerceAtLeast(1)
                for (sf in 0 until sceneFrames) {
                    currentCoroutineContext().ensureActive()

                    val sceneProgress = if (sceneFrames > 1) sf.toFloat() / (sceneFrames - 1) else 1f
                    val globalTimeSec = frameIdx.toFloat() / VideoFps.toFloat()

                    val canvas = inputSurface.lockCanvas(null)
                    try {
                        drawVideoSceneFrame(
                            canvas = canvas,
                            w = VideoWidth.toFloat(),
                            h = VideoHeight.toFloat(),
                            scene = scene.type,
                            progress = sceneProgress,
                            globalTimeSec = globalTimeSec,
                            data = data,
                            plan = plan,
                            artwork = artwork,
                        )
                    } finally {
                        inputSurface.unlockCanvasAndPost(canvas)
                    }

                    val drain = drainEncoder(
                        codec = codec,
                        muxer = muxer,
                        bufferInfo = bufferInfo,
                        endOfStream = false,
                        currentTrackIndex = trackIndex,
                        currentMuxerStarted = muxerStarted,
                        outputFrameIndex = outputFrameIndex,
                        frameDurationUs = frameDurationUs,
                    )
                    trackIndex = drain.trackIndex
                    muxerStarted = drain.muxerStarted
                    outputFrameIndex = drain.outputFrameIndex

                    frameIdx++
                    if (frameIdx % 4 == 0 || frameIdx == totalFrames) {
                        onProgress((frameIdx.toFloat() / totalFrames.toFloat()).coerceIn(0f, 0.96f))
                    }
                }
            }

            // Flush encoder with EOS signal.
            codec.signalEndOfInputStream()
            val finalDrain = drainEncoder(
                codec = codec,
                muxer = muxer,
                bufferInfo = bufferInfo,
                endOfStream = true,
                currentTrackIndex = trackIndex,
                currentMuxerStarted = muxerStarted,
                outputFrameIndex = outputFrameIndex,
                frameDurationUs = frameDurationUs,
            )
            muxerStarted = finalDrain.muxerStarted

            if (!muxerStarted || finalDrain.outputFrameIndex <= 0L) {
                throw IllegalStateException("No video frames written")
            }

            onProgress(1f)
            runCatching { muxer.stop() }
            muxer.release()
            muxer = null
            muxerStarted = false

            if (finalFile.exists()) finalFile.delete()
            if (!tempFile.renameTo(finalFile)) {
                tempFile.copyTo(finalFile, overwrite = true)
                tempFile.delete()
            }

            YearRecapVideoResult.Success(finalFile, plan.totalDurationMs)
        } catch (ce: CancellationException) {
            tempFile.delete()
            throw ce
        } catch (t: Throwable) {
            tempFile.delete()
            val isSpace = t.message?.contains("ENOSPC", ignoreCase = true) == true || !hasEnoughStorage(cacheDir)
            YearRecapVideoResult.Error(
                userMessage = if (isSpace) {
                    "Storage full ho gaya. Space free karke retry karo ya Image Card share karo."
                } else {
                    "Video banane mein problem aayi (${t.javaClass.simpleName}). Image Card try karo!"
                },
                isLowStorage = isSpace,
            )
        } finally {
            runCatching { inputSurface?.release() }
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching {
                if (muxerStarted) muxer?.stop()
                muxer?.release()
            }
        }
    }

    private data class DrainResult(
        val trackIndex: Int,
        val muxerStarted: Boolean,
        val outputFrameIndex: Long,
    )

    private fun drainEncoder(
        codec: MediaCodec,
        muxer: MediaMuxer,
        bufferInfo: MediaCodec.BufferInfo,
        endOfStream: Boolean,
        currentTrackIndex: Int,
        currentMuxerStarted: Boolean,
        outputFrameIndex: Long,
        frameDurationUs: Long,
    ): DrainResult {
        var trackIdx = currentTrackIndex
        var started = currentMuxerStarted
        var writtenFrames = outputFrameIndex
        var idleAttempts = 0

        while (true) {
            val index = codec.dequeueOutputBuffer(bufferInfo, if (endOfStream) 10_000L else 0L)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!endOfStream) break
                    idleAttempts++
                    if (idleAttempts > 60) break
                }

                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    if (started) throw IllegalStateException("MediaCodec output format changed twice")
                    trackIdx = muxer.addTrack(codec.outputFormat)
                    muxer.start()
                    started = true
                }

                index >= 0 -> {
                    idleAttempts = 0
                    val encoded = codec.getOutputBuffer(index)
                    if (encoded != null && bufferInfo.size > 0 && started) {
                        val isCodecConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                        if (!isCodecConfig) {
                            encoded.position(bufferInfo.offset)
                            encoded.limit(bufferInfo.offset + bufferInfo.size)
                            val muxInfo = MediaCodec.BufferInfo().apply {
                                offset = bufferInfo.offset
                                size = bufferInfo.size
                                flags = bufferInfo.flags
                                // Deterministic monotonic timestamps guarantee exact FPS on every device.
                                presentationTimeUs = writtenFrames * frameDurationUs
                            }
                            muxer.writeSampleData(trackIdx, encoded, muxInfo)
                            writtenFrames++
                        }
                    }
                    codec.releaseOutputBuffer(index, false)
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                }
            }
        }

        return DrainResult(trackIdx, started, writtenFrames)
    }

    private fun hasEnoughStorage(dir: File): Boolean = runCatching {
        val stat = StatFs(dir.absolutePath)
        stat.availableBytes >= MinFreeStorageBytes
    }.getOrDefault(true)
}

// ---------------------------------------------------------------------------------------------
// Scene animations (pure Canvas draw calls driven by normalized progress 0f..1f)

private fun shareEaseOutCubic(t: Float): Float {
    val inv = (1f - t.coerceIn(0f, 1f))
    return 1f - inv * inv * inv
}

private fun fadeWindow(progress: Float): Float {
    val enter = (progress / 0.14f).coerceIn(0f, 1f)
    val exit = ((1f - progress) / 0.12f).coerceIn(0f, 1f)
    return min(enter, exit)
}

private fun drawVideoSceneFrame(
    canvas: Canvas,
    w: Float,
    h: Float,
    scene: RecapVideoSceneType,
    progress: Float,
    globalTimeSec: Float,
    data: YearRecapCardData,
    plan: RecapVideoPlan,
    artwork: RecapArtworkBundle,
) {
    val d = RecapCanvasDrawers
    d.drawAtmosphereBackground(canvas, w, h, plan.palette, phase = globalTimeSec * 0.65f)

    // Subtle animated equalizer bars at bottom edge for musical energy
    drawPulseBars(canvas, w, h, globalTimeSec, plan.palette)

    when (scene) {
        RecapVideoSceneType.INTRO_TIME -> drawIntroTimeScene(canvas, w, h, progress, globalTimeSec, data, plan, artwork)
        RecapVideoSceneType.TOP_SONGS -> drawTopSongsScene(canvas, w, h, progress, data, plan, artwork)
        RecapVideoSceneType.TOP_ARTIST -> drawTopArtistScene(canvas, w, h, progress, globalTimeSec, data, plan, artwork)
        RecapVideoSceneType.PLAYLIST_SPOTLIGHT -> drawPlaylistScene(canvas, w, h, progress, data, plan, artwork)
        RecapVideoSceneType.TIME_OF_DAY -> drawTimeOfDayScene(canvas, w, h, progress, globalTimeSec, data, plan)
        RecapVideoSceneType.OUTRO -> drawOutroScene(canvas, w, h, progress, data, plan, artwork)
    }

    // Minimal persistent corner watermark except on Outro (which shows full brand end card)
    if (scene != RecapVideoSceneType.OUTRO) {
        val markPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(170, 226, 232, 240)
            textSize = 24f
            typeface = d.bodyMedium
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText("ASL Beats · ${data.year}", w / 2f, 108f, markPaint)
    }
}

private fun drawPulseBars(
    canvas: Canvas,
    w: Float,
    h: Float,
    t: Float,
    palette: YearRecapSharePalette,
) {
    val barCount = 24
    val barW = 14f
    val gap = (w - 200f - barCount * barW) / (barCount - 1)
    val baseY = h - 56f
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = RecapCanvasDrawers.withAlpha(palette.primaryArgb, 58)
    }
    for (i in 0 until barCount) {
        val wave = 0.5f + 0.5f * sin(t * 4.2f + i * 0.55f).toFloat()
        val barH = 14f + wave * 54f
        val left = 100f + i * (barW + gap)
        canvas.drawRoundRect(RectF(left, baseY - barH, left + barW, baseY), 7f, 7f, paint)
    }
}

private fun drawIntroTimeScene(
    canvas: Canvas,
    w: Float,
    h: Float,
    progress: Float,
    t: Float,
    data: YearRecapCardData,
    plan: RecapVideoPlan,
    artwork: RecapArtworkBundle,
) {
    val d = RecapCanvasDrawers
    val alpha = (fadeWindow(progress) * 255).toInt().coerceIn(0, 255)
    val countP = shareEaseOutCubic((progress / 0.62f).coerceIn(0f, 1f))
    val currentHours = (data.totalHours * countP).roundToInt()
    val currentMins = (data.totalMinutesRemainder * countP).roundToInt()

    // Glowing spinning arc behind odometer
    val cx = w / 2f
    val cy = h * 0.51f
    val radius = 330f
    val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 18f
        color = Color.argb((alpha * 0.18f).toInt(), 255, 255, 255)
    }
    canvas.drawCircle(cx, cy, radius, trackPaint)

    val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 22f
        strokeCap = Paint.Cap.ROUND
        color = d.withAlpha(plan.palette.primaryArgb, alpha)
    }
    canvas.drawArc(
        RectF(cx - radius, cy - radius, cx + radius, cy + radius),
        -90f + t * 18f,
        290f * countP,
        false,
        arcPaint,
    )

    val headingPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = d.withAlpha(Color.WHITE, alpha)
        textSize = 72f
        typeface = d.titleBold
        textAlign = Paint.Align.CENTER
    }
    val slideY = (1f - shareEaseOutCubic((progress / 0.25f).coerceIn(0f, 1f))) * 48f
    canvas.drawText(data.heading, cx, 360f + slideY, headingPaint)

    val subPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb((alpha * 0.85f).toInt(), 203, 213, 225)
        textSize = 34f
        typeface = d.bodyMedium
        textAlign = Paint.Align.CENTER
    }
    canvas.drawText("Is saal tune suna...", cx, 434f + slideY, subPaint)

    val bigPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 132f
        typeface = d.titleBold
        textAlign = Paint.Align.CENTER
        this.alpha = alpha
        shader = LinearGradient(
            cx - 260f, cy - 80f, cx + 260f, cy + 80f,
            Color.WHITE,
            plan.palette.primaryArgb,
            Shader.TileMode.CLAMP,
        )
    }
    canvas.drawText("${currentHours}h ${currentMins.toString().padStart(2, '0')}m", cx, cy + 36f, bigPaint)

    val unitPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb((alpha * 0.9f).toInt(), 153, 246, 228)
        textSize = 34f
        typeface = d.titleBold
        textAlign = Paint.Align.CENTER
    }
    canvas.drawText("${data.totalSongsPlayed} songs · ${data.totalPlays} plays", cx, cy + 114f, unitPaint)

    d.drawPill(
        canvas = canvas,
        cx = cx,
        cy = 1480f,
        text = plan.archetype.badgeTitle.uppercase(),
        textSize = 28f,
        bgColor = Color.argb((alpha * 0.7f).toInt(), 18, 24, 38),
        borderColor = d.withAlpha(plan.palette.secondaryArgb, alpha),
        textColor = d.withAlpha(Color.WHITE, alpha),
    )

    if (artwork.logoBitmap != null && !artwork.logoBitmap.isRecycled) {
        val logoSize = 64f
        val dst = RectF(cx - logoSize / 2f, 200f, cx + logoSize / 2f, 200f + logoSize)
        val lp = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { this.alpha = alpha }
        canvas.drawBitmap(artwork.logoBitmap, null, dst, lp)
    }
}

private fun drawTopSongsScene(
    canvas: Canvas,
    w: Float,
    h: Float,
    progress: Float,
    data: YearRecapCardData,
    plan: RecapVideoPlan,
    artwork: RecapArtworkBundle,
) {
    val d = RecapCanvasDrawers
    val globalAlpha = (fadeWindow(progress) * 255).toInt().coerceIn(0, 255)

    val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = d.withAlpha(Color.WHITE, globalAlpha)
        textSize = 72f
        typeface = d.titleBold
        textAlign = Paint.Align.CENTER
    }
    canvas.drawText("Tere Top 3 Gaane", w / 2f, 310f, titlePaint)

    val subPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb((globalAlpha * 0.85f).toInt(), 203, 213, 225)
        textSize = 32f
        typeface = d.bodyMedium
        textAlign = Paint.Align.CENTER
    }
    canvas.drawText("Jinhe baar-baar replay kiya", w / 2f, 368f, subPaint)

    data.topSongs.take(3).forEachIndexed { idx, song ->
        val startAt = idx * 0.14f
        val localP = shareEaseOutCubic(((progress - startAt) / 0.28f).coerceIn(0f, 1f))
        if (localP <= 0.01f) return@forEachIndexed

        val fromSide = if (idx % 2 == 0) -1f else 1f
        val offsetX = (1f - localP) * 420f * fromSide
        val cardTop = 480f + idx * 340f
        val cardRect = RectF(72f + offsetX, cardTop, w - 72f + offsetX, cardTop + 286f)
        val alpha = (localP * globalAlpha).toInt().coerceIn(0, 255)

        canvas.saveLayerAlpha(null, alpha)
        d.drawGlassCard(
            canvas,
            cardRect,
            44f,
            fillAlpha = 205,
            strokeColor = d.withAlpha(if (idx == 0) plan.palette.primaryArgb else plan.palette.secondaryArgb, 160),
        )

        val artRect = RectF(cardRect.left + 32f, cardRect.top + 38f, cardRect.left + 242f, cardRect.top + 248f)
        d.drawRoundedArtwork(
            canvas = canvas,
            rect = artRect,
            radius = 30f,
            bitmap = artwork.songArt[song.id],
            fallbackStart = plan.palette.primaryArgb,
            fallbackEnd = plan.palette.secondaryArgb,
            noteIcon = artwork.noteIconBitmap,
        )

        val rankPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (idx == 0) plan.palette.primaryArgb else plan.palette.accentArgb
            textSize = 32f
            typeface = d.titleBold
            letterSpacing = 0.06f
        }
        canvas.drawText("NO. ${song.rank}", artRect.right + 36f, cardRect.top + 88f, rankPaint)

        val songTitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 46f
            typeface = d.titleBold
        }
        val textMaxW = cardRect.right - (artRect.right + 36f) - 36f
        d.drawEllipsizedText(canvas, song.title, artRect.right + 36f, cardRect.top + 150f, textMaxW, songTitlePaint)

        val artistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(215, 203, 213, 225)
            textSize = 31f
            typeface = d.bodyMedium
        }
        d.drawEllipsizedText(canvas, song.artistName, artRect.right + 36f, cardRect.top + 198f, textMaxW, artistPaint)

        val playsPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(225, 153, 246, 228)
            textSize = 27f
            typeface = d.titleBold
        }
        canvas.drawText("${song.plays} plays · ${formatYearListeningTime(song.playTimeMs)}", artRect.right + 36f, cardRect.top + 240f, playsPaint)
        canvas.restore()
    }
}

private fun drawTopArtistScene(
    canvas: Canvas,
    w: Float,
    h: Float,
    progress: Float,
    t: Float,
    data: YearRecapCardData,
    plan: RecapVideoPlan,
    artwork: RecapArtworkBundle,
) {
    val d = RecapCanvasDrawers
    val alpha = (fadeWindow(progress) * 255).toInt().coerceIn(0, 255)
    val pop = shareEaseOutCubic((progress / 0.30f).coerceIn(0f, 1f))
    val cx = w / 2f
    val avatarCy = h * 0.43f

    val eyebrow = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = d.withAlpha(plan.palette.primaryArgb, alpha)
        textSize = 30f
        typeface = d.titleBold
        textAlign = Paint.Align.CENTER
        letterSpacing = 0.08f
    }
    canvas.drawText(
        if (plan.archetype == RecapListenerArchetype.SUPERFAN) "SUPERFAN SPOTLIGHT" else "YOUR TOP ARTIST",
        cx,
        320f,
        eyebrow,
    )

    // Pulsing halo ring around artist portrait
    val pulse = 1f + 0.05f * sin(t * 3.8f).toFloat()
    val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6f
        color = d.withAlpha(plan.palette.secondaryArgb, (alpha * 0.7f).toInt())
    }
    canvas.drawCircle(cx, avatarCy, (238f * pop + 34f) * pulse, haloPaint)

    val avatarSize = 440f * pop
    if (avatarSize > 8f) {
        canvas.saveLayerAlpha(null, alpha)
        val rect = RectF(cx - avatarSize / 2f, avatarCy - avatarSize / 2f, cx + avatarSize / 2f, avatarCy + avatarSize / 2f)
        d.drawRoundedArtwork(
            canvas = canvas,
            rect = rect,
            radius = avatarSize / 2f,
            bitmap = artwork.artistArt,
            fallbackStart = plan.palette.secondaryArgb,
            fallbackEnd = plan.palette.primaryArgb,
            noteIcon = artwork.noteIconBitmap,
        )
        canvas.restore()
    }

    val namePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = d.withAlpha(Color.WHITE, alpha)
        textSize = 74f
        typeface = d.titleBold
        textAlign = Paint.Align.CENTER
    }
    val clippedName = TextUtils.ellipsize(data.topArtistName, namePaint, w - 120f, TextUtils.TruncateAt.END)
    canvas.drawText(clippedName.toString(), cx, avatarCy + 340f, namePaint)

    val statPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb((alpha * 0.88f).toInt(), 203, 213, 225)
        textSize = 36f
        typeface = d.bodyMedium
        textAlign = Paint.Align.CENTER
    }
    canvas.drawText(
        "${formatYearListeningTime(data.topArtistPlayTimeMs)} · ${data.topArtistPlays} plays",
        cx,
        avatarCy + 412f,
        statPaint,
    )

    val sharePct = (data.topArtistShare * 100f).roundToInt()
    if (sharePct > 0) {
        d.drawPill(
            canvas = canvas,
            cx = cx,
            cy = avatarCy + 506f,
            text = "$sharePct% OF YOUR YEAR",
            textSize = 28f,
            bgColor = Color.argb((alpha * 0.72f).toInt(), 18, 22, 36),
            borderColor = d.withAlpha(plan.palette.accentArgb, alpha),
            textColor = d.withAlpha(Color.WHITE, alpha),
        )
    }
}

private fun drawPlaylistScene(
    canvas: Canvas,
    w: Float,
    h: Float,
    progress: Float,
    data: YearRecapCardData,
    plan: RecapVideoPlan,
    artwork: RecapArtworkBundle,
) {
    val d = RecapCanvasDrawers
    val alpha = (fadeWindow(progress) * 255).toInt().coerceIn(0, 255)
    val pop = shareEaseOutCubic((progress / 0.30f).coerceIn(0f, 1f))
    val cx = w / 2f

    val eyebrow = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = d.withAlpha(plan.palette.accentArgb, alpha)
        textSize = 30f
        typeface = d.titleBold
        textAlign = Paint.Align.CENTER
        letterSpacing = 0.08f
    }
    canvas.drawText("MOST-PLAYED PLAYLIST", cx, 360f, eyebrow)

    val boxSize = 460f * pop
    val artRect = RectF(cx - boxSize / 2f, h * 0.43f - boxSize / 2f, cx + boxSize / 2f, h * 0.43f + boxSize / 2f)
    canvas.saveLayerAlpha(null, alpha)
    d.drawRoundedArtwork(
        canvas = canvas,
        rect = artRect,
        radius = 48f,
        bitmap = artwork.playlistArt ?: artwork.songArt[data.topSongs.firstOrNull()?.id],
        fallbackStart = plan.palette.primaryArgb,
        fallbackEnd = plan.palette.secondaryArgb,
        noteIcon = artwork.noteIconBitmap,
    )
    canvas.restore()

    val namePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = d.withAlpha(Color.WHITE, alpha)
        textSize = 68f
        typeface = d.titleBold
        textAlign = Paint.Align.CENTER
    }
    val clipped = TextUtils.ellipsize(data.mostPlayedPlaylist.orEmpty(), namePaint, w - 120f, TextUtils.TruncateAt.END)
    canvas.drawText(clipped.toString(), cx, h * 0.43f + 350f, namePaint)

    val subPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb((alpha * 0.85f).toInt(), 203, 213, 225)
        textSize = 34f
        typeface = d.bodyMedium
        textAlign = Paint.Align.CENTER
    }
    canvas.drawText("Har mood mein yehi playlist ON rahi!", cx, h * 0.43f + 422f, subPaint)
}

private fun drawTimeOfDayScene(
    canvas: Canvas,
    w: Float,
    h: Float,
    progress: Float,
    t: Float,
    data: YearRecapCardData,
    plan: RecapVideoPlan,
) {
    val d = RecapCanvasDrawers
    val alpha = (fadeWindow(progress) * 255).toInt().coerceIn(0, 255)
    val pop = shareEaseOutCubic((progress / 0.35f).coerceIn(0f, 1f))
    val cx = w / 2f
    val cy = h * 0.44f
    val dialR = 260f

    val eyebrow = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = d.withAlpha(plan.palette.primaryArgb, alpha)
        textSize = 30f
        typeface = d.titleBold
        textAlign = Paint.Align.CENTER
        letterSpacing = 0.08f
    }
    canvas.drawText("TERA FAVOURITE TIME", cx, 320f, eyebrow)

    // Minimal geometric clock dial
    val dialPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb((alpha * 0.72f).toInt(), 14, 18, 30)
    }
    canvas.drawCircle(cx, cy, dialR, dialPaint)

    val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6f
        color = d.withAlpha(plan.palette.primaryArgb, (alpha * 0.75f).toInt())
    }
    canvas.drawCircle(cx, cy, dialR, ringPaint)

    val hourAngleDeg = ((data.peakHour % 12) * 30f) - 90f
    val handRad = (hourAngleDeg + (1f - pop) * -120f) * (PI / 180.0)
    val handPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = d.withAlpha(plan.palette.accentArgb, alpha)
        strokeWidth = 14f
        strokeCap = Paint.Cap.ROUND
    }
    canvas.drawLine(
        cx,
        cy,
        cx + cos(handRad).toFloat() * (dialR * 0.62f),
        cy + sin(handRad).toFloat() * (dialR * 0.62f),
        handPaint,
    )
    canvas.drawCircle(cx, cy, 18f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = d.withAlpha(Color.WHITE, alpha) })

    // Tick marks
    val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb((alpha * 0.55f).toInt(), 255, 255, 255)
        strokeWidth = 5f
    }
    for (i in 0 until 12) {
        val a = i * (PI / 6.0)
        canvas.drawLine(
            cx + cos(a).toFloat() * (dialR - 26f),
            cy + sin(a).toFloat() * (dialR - 26f),
            cx + cos(a).toFloat() * (dialR - 10f),
            cy + sin(a).toFloat() * (dialR - 10f),
            tickPaint,
        )
    }

    val hourText = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = d.withAlpha(Color.WHITE, alpha)
        textSize = 98f
        typeface = d.titleBold
        textAlign = Paint.Align.CENTER
    }
    canvas.drawText(data.peakHourLabel, cx, cy + dialR + 132f, hourText)

    val vibeText = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb((alpha * 0.9f).toInt(), 196, 181, 253)
        textSize = 40f
        typeface = d.titleBold
        textAlign = Paint.Align.CENTER
    }
    canvas.drawText(data.peakTimeOfDayHinglish, cx, cy + dialR + 206f, vibeText)

    val noteText = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb((alpha * 0.8f).toInt(), 203, 213, 225)
        textSize = 31f
        typeface = d.bodyMedium
        textAlign = Paint.Align.CENTER
    }
    canvas.drawText(plan.highlightLabel, cx, cy + dialR + 272f, noteText)
}

private fun drawOutroScene(
    canvas: Canvas,
    w: Float,
    h: Float,
    progress: Float,
    data: YearRecapCardData,
    plan: RecapVideoPlan,
    artwork: RecapArtworkBundle,
) {
    val d = RecapCanvasDrawers
    val enter = shareEaseOutCubic((progress / 0.25f).coerceIn(0f, 1f))
    val alpha = (enter * 255).toInt().coerceIn(0, 255)
    val cx = w / 2f

    if (artwork.logoBitmap != null && !artwork.logoBitmap.isRecycled) {
        val logoSize = 180f * (0.85f + 0.15f * enter)
        val dst = RectF(cx - logoSize / 2f, h * 0.28f, cx + logoSize / 2f, h * 0.28f + logoSize)
        val lp = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { this.alpha = alpha }
        canvas.drawBitmap(artwork.logoBitmap, null, dst, lp)
    }

    val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = d.withAlpha(Color.WHITE, alpha)
        textSize = 84f
        typeface = d.titleBold
        textAlign = Paint.Align.CENTER
    }
    canvas.drawText("ASL Beats", cx, h * 0.44f, titlePaint)

    val yearPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = d.withAlpha(plan.palette.primaryArgb, alpha)
        textSize = 40f
        typeface = d.titleBold
        textAlign = Paint.Align.CENTER
        letterSpacing = 0.08f
    }
    canvas.drawText("YEAR ${data.year} RECAP", cx, h * 0.49f, yearPaint)

    val recapCard = RectF(96f, h * 0.55f, w - 96f, h * 0.67f)
    canvas.saveLayerAlpha(null, alpha)
    d.drawGlassCard(canvas, recapCard, 36f, fillAlpha = 190, strokeColor = d.withAlpha(plan.palette.secondaryArgb, 130))
    val summaryPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 36f
        typeface = d.titleBold
        textAlign = Paint.Align.CENTER
    }
    canvas.drawText(
        "${data.formattedListeningTime}  ·  ${data.totalSongsPlayed} Songs",
        cx,
        recapCard.centerY() - 10f,
        summaryPaint,
    )
    val subPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(210, 203, 213, 225)
        textSize = 29f
        typeface = d.bodyMedium
        textAlign = Paint.Align.CENTER
    }
    canvas.drawText("Top: ${data.topArtistName}", cx, recapCard.centerY() + 42f, subPaint)
    canvas.restore()

    val thanksPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb((alpha * 0.9f).toInt(), 226, 232, 240)
        textSize = 34f
        typeface = d.bodyMedium
        textAlign = Paint.Align.CENTER
    }
    canvas.drawText("Thanks for listening with us!", cx, h * 0.74f, thanksPaint)

    d.drawPill(
        canvas = canvas,
        cx = cx,
        cy = h * 0.82f,
        text = data.footerDomain,
        textSize = 34f,
        bgColor = Color.argb((alpha * 0.85f).toInt(), 18, 24, 38),
        borderColor = d.withAlpha(plan.palette.primaryArgb, alpha),
        textColor = d.withAlpha(Color.WHITE, alpha),
        horizontalPadding = 44f,
        verticalPadding = 20f,
    )
}
