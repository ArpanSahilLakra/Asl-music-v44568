// YearRecapCardRenderer.kt
//
// Loads artwork (with graceful placeholders), extracts Palette accents, renders the
// vertical 1080x1920 "Mera ASL Beats Year" Story PNG off-screen on a Canvas, saves it
// under cacheDir/recap_share/, and launches Android Sharesheet via FileProvider.
// Zero storage permissions required.

package com.mochyy.mochymusic.ui.screens.recap

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.palette.graphics.Palette
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import com.mochyy.mochymusic.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.min

const val RecapCardWidth = 1080
const val RecapCardHeight = 1920
private const val RecapCacheSubdir = "recap_share"

/** Loaded bitmaps + derived palette used by both the static Story card and MP4 encoder. */
internal class RecapArtworkBundle(
    val songArt: Map<String, Bitmap>,
    val artistArt: Bitmap?,
    val playlistArt: Bitmap?,
    val logoBitmap: Bitmap?,
    val noteIconBitmap: Bitmap?,
    val extractedColors: List<Int>,
) {
    fun recycle() {
        songArt.values.distinct().forEach { if (!it.isRecycled) it.recycle() }
        artistArt?.takeIf { !it.isRecycled && it !in songArt.values }?.recycle()
        playlistArt?.takeIf { !it.isRecycled && it !in songArt.values && it != artistArt }?.recycle()
        logoBitmap?.takeIf { !it.isRecycled }?.recycle()
        noteIconBitmap?.takeIf { !it.isRecycled }?.recycle()
    }
}

internal object YearRecapCardRenderer {

    suspend fun loadArtworkBundle(
        context: Context,
        data: YearRecapCardData,
    ): RecapArtworkBundle = withContext(Dispatchers.IO) {
        val songMap = LinkedHashMap<String, Bitmap>()
        val extracted = mutableListOf<Int>()

        data.topSongs.forEach { song ->
            val bmp = loadSquareBitmap(context, song.thumbnailUrl, 360)
            if (bmp != null) {
                songMap[song.id] = bmp
                extractPaletteColors(bmp).forEach { color -> extracted += color }
            }
        }

        val artistBmp = loadSquareBitmap(context, data.topArtistThumbnailUrl, 420)
            ?.also { extractPaletteColors(it).forEach { color -> extracted += color } }

        val playlistBmp = loadSquareBitmap(context, data.mostPlayedPlaylistCoverUrl, 420)

        val logoBmp = renderVectorToBitmap(context, R.drawable.ic_mochy_mark, 128, Color.WHITE)
        val noteBmp = renderVectorToBitmap(context, R.drawable.music_note, 96, Color.argb(210, 255, 255, 255))

        RecapArtworkBundle(
            songArt = songMap,
            artistArt = artistBmp,
            playlistArt = playlistBmp,
            logoBitmap = logoBmp,
            noteIconBitmap = noteBmp,
            extractedColors = extracted,
        )
    }

    /** Renders the crisp 1080x1920 PNG Story card off-screen. Caller owns recycling. */
    fun renderCardBitmap(
        data: YearRecapCardData,
        artwork: RecapArtworkBundle,
        palette: YearRecapSharePalette,
    ): Bitmap {
        val bitmap = Bitmap.createBitmap(RecapCardWidth, RecapCardHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawStoryCard(canvas, RecapCardWidth.toFloat(), RecapCardHeight.toFloat(), data, artwork, palette)
        return bitmap
    }

    suspend fun saveCardPngToCache(
        context: Context,
        bitmap: Bitmap,
        year: Int,
    ): Pair<File, Uri> = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, RecapCacheSubdir).apply { mkdirs() }
        val file = File(dir, "asl_beats_year_${year}.png")
        FileOutputStream(file).use { out ->
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 96, out)) {
                throw IllegalStateException("PNG compression failed")
            }
        }
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.FileProvider",
            file,
        )
        file to uri
    }

    fun cacheUriForFile(context: Context, file: File): Uri = FileProvider.getUriForFile(
        context,
        "${context.packageName}.FileProvider",
        file,
    )

    fun shareRecapFile(
        context: Context,
        uri: Uri,
        mimeType: String,
        chooserTitle: String,
        text: String? = null,
    ) {
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            if (!text.isNullOrBlank()) {
                putExtra(Intent.EXTRA_TEXT, text)
            }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(sendIntent, chooserTitle).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }

    private suspend fun loadSquareBitmap(context: Context, url: String?, sizePx: Int): Bitmap? {
        val cleanUrl = url?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching {
            val request = ImageRequest.Builder(context)
                .data(cleanUrl)
                .size(sizePx, sizePx)
                .allowHardware(false)
                .build()
            val result = context.imageLoader.execute(request)
            val raw = result.image?.toBitmap() ?: return@runCatching null
            centerCropSquare(raw, sizePx)
        }.getOrNull()
    }

    private fun centerCropSquare(src: Bitmap, sizePx: Int): Bitmap {
        val out = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val scale = maxOf(sizePx.toFloat() / src.width, sizePx.toFloat() / src.height)
        val dx = (sizePx - src.width * scale) / 2f
        val dy = (sizePx - src.height * scale) / 2f
        val matrix = Matrix().apply {
            setScale(scale, scale)
            postTranslate(dx, dy)
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(src, matrix, paint)
        return out
    }

    private fun renderVectorToBitmap(
        context: Context,
        resId: Int,
        sizePx: Int,
        tint: Int,
    ): Bitmap? = runCatching {
        val drawable = ContextCompat.getDrawable(context, resId)?.mutate() ?: return@runCatching null
        drawable.setTint(tint)
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val aspect = if (drawable.intrinsicWidth > 0 && drawable.intrinsicHeight > 0) {
            drawable.intrinsicWidth.toFloat() / drawable.intrinsicHeight.toFloat()
        } else {
            1f
        }
        val w = if (aspect >= 1f) sizePx else (sizePx * aspect).toInt()
        val h = if (aspect >= 1f) (sizePx / aspect).toInt() else sizePx
        val left = (sizePx - w) / 2
        val top = (sizePx - h) / 2
        drawable.setBounds(left, top, left + w, top + h)
        drawable.draw(canvas)
        bmp
    }.getOrNull()

    private fun extractPaletteColors(bitmap: Bitmap): List<Int> = runCatching {
        val palette = Palette.from(bitmap).maximumColorCount(8).generate()
        listOfNotNull(
            palette.vibrantSwatch?.rgb,
            palette.lightVibrantSwatch?.rgb,
            palette.dominantSwatch?.rgb,
        )
    }.getOrDefault(emptyList())
}

// ---------------------------------------------------------------------------------------------
// Shared high-craft Canvas drawing helpers for both static Story PNG and MP4 Video frames

internal object RecapCanvasDrawers {

    val titleBold: Typeface = Typeface.create("sans-serif", Typeface.BOLD)
    val bodyMedium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    val bodyRegular: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)

    fun drawAtmosphereBackground(
        canvas: Canvas,
        w: Float,
        h: Float,
        palette: YearRecapSharePalette,
        phase: Float = 0f,
    ) {
        val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, 0f, h,
                palette.backgroundTopArgb,
                palette.backgroundBottomArgb,
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, w, h, basePaint)

        // Drifting teal glow orb (top-left)
        val orb1X = w * (0.22f + 0.08f * kotlin.math.sin(phase * 1.1f))
        val orb1Y = h * (0.18f + 0.05f * kotlin.math.cos(phase * 0.9f))
        val orb1 = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                orb1X, orb1Y, w * 0.78f,
                intArrayOf(
                    withAlpha(palette.primaryArgb, 130),
                    withAlpha(palette.primaryArgb, 38),
                    Color.TRANSPARENT,
                ),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, w, h, orb1)

        // Drifting purple glow orb (bottom-right)
        val orb2X = w * (0.82f - 0.07f * kotlin.math.cos(phase * 0.8f))
        val orb2Y = h * (0.72f + 0.06f * kotlin.math.sin(phase * 1.2f))
        val orb2 = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                orb2X, orb2Y, w * 0.82f,
                intArrayOf(
                    withAlpha(palette.secondaryArgb, 125),
                    withAlpha(palette.secondaryArgb, 30),
                    Color.TRANSPARENT,
                ),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, w, h, orb2)

        // Subtle decorative dot grid
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(24, 255, 255, 255)
        }
        val step = 64f
        var y = 40f
        while (y < h) {
            var x = 40f
            while (x < w) {
                canvas.drawCircle(x, y, 2.2f, dotPaint)
                x += step
            }
            y += step
        }

        // Subtle acoustic rings
        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = Color.argb(26, 255, 255, 255)
        }
        canvas.drawCircle(w * 0.5f, h * 0.5f, w * 0.44f, ringPaint)
        canvas.drawCircle(w * 0.5f, h * 0.5f, w * 0.62f, ringPaint)
    }

    fun drawRoundedArtwork(
        canvas: Canvas,
        rect: RectF,
        radius: Float,
        bitmap: Bitmap?,
        fallbackStart: Int,
        fallbackEnd: Int,
        noteIcon: Bitmap?,
    ) {
        if (bitmap != null && !bitmap.isRecycled) {
            val shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            val matrix = Matrix()
            val scale = maxOf(rect.width() / bitmap.width, rect.height() / bitmap.height)
            val dx = rect.left + (rect.width() - bitmap.width * scale) / 2f
            val dy = rect.top + (rect.height() - bitmap.height * scale) / 2f
            matrix.setScale(scale, scale)
            matrix.postTranslate(dx, dy)
            shader.setLocalMatrix(matrix)

            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                this.shader = shader
            }
            canvas.drawRoundRect(rect, radius, radius, paint)
        } else {
            val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    rect.left, rect.top, rect.right, rect.bottom,
                    fallbackStart, fallbackEnd, Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRoundRect(rect, radius, radius, bg)
            if (noteIcon != null && !noteIcon.isRecycled) {
                val iconSize = min(rect.width(), rect.height()) * 0.48f
                val dst = RectF(
                    rect.centerX() - iconSize / 2f,
                    rect.centerY() - iconSize / 2f,
                    rect.centerX() + iconSize / 2f,
                    rect.centerY() + iconSize / 2f,
                )
                canvas.drawBitmap(noteIcon, null, dst, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
            }
        }

        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = Color.argb(46, 255, 255, 255)
        }
        canvas.drawRoundRect(rect, radius, radius, border)
    }

    fun drawGlassCard(
        canvas: Canvas,
        rect: RectF,
        radius: Float,
        fillAlpha: Int = 185,
        strokeColor: Int = Color.argb(48, 255, 255, 255),
    ) {
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(fillAlpha, 14, 18, 28)
        }
        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.5f
            color = strokeColor
        }
        canvas.drawRoundRect(rect, radius, radius, fill)
        canvas.drawRoundRect(rect, radius, radius, border)
    }

    fun drawPill(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        text: String,
        textSize: Float,
        bgColor: Int,
        borderColor: Int,
        textColor: Int = Color.WHITE,
        horizontalPadding: Float = 30f,
        verticalPadding: Float = 14f,
    ) {
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = textColor
            this.textSize = textSize
            typeface = titleBold
            letterSpacing = 0.04f
        }
        val textW = tp.measureText(text)
        val fm = tp.fontMetrics
        val rect = RectF(
            cx - textW / 2f - horizontalPadding,
            cy - (fm.descent - fm.ascent) / 2f - verticalPadding,
            cx + textW / 2f + horizontalPadding,
            cy + (fm.descent - fm.ascent) / 2f + verticalPadding,
        )
        val radius = rect.height() / 2f
        canvas.drawRoundRect(rect, radius, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = bgColor })
        canvas.drawRoundRect(
            rect, radius, radius,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2f
                color = borderColor
            },
        )
        val baseline = rect.centerY() - (fm.ascent + fm.descent) / 2f
        canvas.drawText(text, cx - textW / 2f, baseline, tp)
    }

    fun drawEllipsizedText(
        canvas: Canvas,
        text: String,
        x: Float,
        baselineY: Float,
        maxWidth: Float,
        paint: TextPaint,
    ) {
        val clipped = TextUtils.ellipsize(text, paint, maxWidth.coerceAtLeast(10f), TextUtils.TruncateAt.END)
        canvas.drawText(clipped.toString(), x, baselineY, paint)
    }

    fun drawBrandFooter(
        canvas: Canvas,
        w: Float,
        bottomY: Float,
        logo: Bitmap?,
        domain: String,
        palette: YearRecapSharePalette,
    ) {
        val divider = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                100f, bottomY - 120f, w - 100f, bottomY - 120f,
                intArrayOf(Color.TRANSPARENT, withAlpha(palette.primaryArgb, 130), withAlpha(palette.secondaryArgb, 130), Color.TRANSPARENT),
                floatArrayOf(0f, 0.35f, 0.65f, 1f),
                Shader.TileMode.CLAMP,
            )
            strokeWidth = 2.5f
        }
        canvas.drawLine(90f, bottomY - 118f, w - 90f, bottomY - 118f, divider)

        val brandPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 36f
            typeface = titleBold
            letterSpacing = 0.02f
        }
        val logoSize = 46f
        val brandW = brandPaint.measureText(YearRecapBrandName)
        val totalW = (if (logo != null) logoSize + 16f else 0f) + brandW
        var startX = (w - totalW) / 2f
        val rowCenterY = bottomY - 62f

        if (logo != null && !logo.isRecycled) {
            val dst = RectF(startX, rowCenterY - logoSize / 2f, startX + logoSize, rowCenterY + logoSize / 2f)
            canvas.drawBitmap(logo, null, dst, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
            startX += logoSize + 16f
        }
        val fm = brandPaint.fontMetrics
        canvas.drawText(YearRecapBrandName, startX, rowCenterY - (fm.ascent + fm.descent) / 2f, brandPaint)

        val linkPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(215, 203, 213, 225)
            textSize = 27f
            typeface = bodyMedium
            textAlign = Paint.Align.CENTER
            letterSpacing = 0.03f
        }
        canvas.drawText("Download: $domain", w / 2f, bottomY - 4f, linkPaint)
    }

    fun withAlpha(color: Int, alpha: Int): Int {
        return Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
    }
}

private fun drawStoryCard(
    canvas: Canvas,
    w: Float,
    h: Float,
    data: YearRecapCardData,
    artwork: RecapArtworkBundle,
    palette: YearRecapSharePalette,
) {
    val d = RecapCanvasDrawers
    d.drawAtmosphereBackground(canvas, w, h, palette, phase = 0.3f)

    // Outer subtle Story border accent
    val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        shader = LinearGradient(
            0f, 0f, w, h,
            d.withAlpha(palette.primaryArgb, 120),
            d.withAlpha(palette.secondaryArgb, 120),
            Shader.TileMode.CLAMP,
        )
    }
    canvas.drawRoundRect(RectF(28f, 28f, w - 28f, h - 28f), 48f, 48f, framePaint)

    // Top badge pill
    d.drawPill(
        canvas = canvas,
        cx = w / 2f,
        cy = 122f,
        text = "ASL BEATS · ${data.year} RECAP",
        textSize = 25f,
        bgColor = Color.argb(175, 16, 22, 34),
        borderColor = d.withAlpha(palette.primaryArgb, 160),
    )

    // Heading: "Mera ASL Beats Year"
    val headingPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 70f
        typeface = d.titleBold
        textAlign = Paint.Align.CENTER
        letterSpacing = -0.02f
    }
    canvas.drawText(data.heading, w / 2f, 232f, headingPaint)

    val subHeadingPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(215, 203, 213, 225)
        textSize = 31f
        typeface = d.bodyMedium
        textAlign = Paint.Align.CENTER
    }
    canvas.drawText(data.archetype.hinglishTagline, w / 2f, 286f, subHeadingPaint)

    // Hero Listening Time card
    val heroRect = RectF(68f, 344f, w - 68f, 616f)
    d.drawGlassCard(canvas, heroRect, 40f, fillAlpha = 195, strokeColor = d.withAlpha(palette.primaryArgb, 130))

    val heroLabel = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(210, 148, 226, 213)
        textSize = 28f
        typeface = d.titleBold
        textAlign = Paint.Align.CENTER
        letterSpacing = 0.06f
    }
    canvas.drawText("TOTAL LISTENING TIME", w / 2f, 412f, heroLabel)

    val timePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 112f
        typeface = d.titleBold
        textAlign = Paint.Align.CENTER
        shader = LinearGradient(
            240f, 440f, w - 240f, 550f,
            Color.WHITE,
            palette.primaryArgb,
            Shader.TileMode.CLAMP,
        )
    }
    canvas.drawText(data.formattedListeningTime, w / 2f, 534f, timePaint)

    val heroFoot = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 226, 232, 240)
        textSize = 27f
        typeface = d.bodyMedium
        textAlign = Paint.Align.CENTER
    }
    canvas.drawText(
        "${data.archetype.badgeTitle} · ${data.peakTimeOfDayHinglish} (${data.peakHourLabel})",
        w / 2f,
        584f,
        heroFoot,
    )

    // Top 3 Songs Card
    val songsHeaderY = 696f
    val sectionTitle = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 36f
        typeface = d.titleBold
    }
    canvas.drawText("Top 3 Gaane", 76f, songsHeaderY, sectionTitle)

    val songsContainer = RectF(68f, 720f, w - 68f, 1218f)
    d.drawGlassCard(canvas, songsContainer, 38f, fillAlpha = 180)

    val songTitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 34f
        typeface = d.titleBold
    }
    val songArtistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 203, 213, 225)
        textSize = 26f
        typeface = d.bodyRegular
    }
    val rankPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = palette.primaryArgb
        textSize = 40f
        typeface = d.titleBold
        textAlign = Paint.Align.CENTER
    }
    val playsPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(215, 226, 232, 240)
        textSize = 25f
        typeface = d.bodyMedium
        textAlign = Paint.Align.RIGHT
    }

    val rowHeight = 152f
    data.topSongs.take(3).forEachIndexed { idx, song ->
        val rowTop = 744f + idx * rowHeight
        val rowCenterY = rowTop + 62f

        if (idx > 0) {
            val sep = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(36, 255, 255, 255)
                strokeWidth = 2f
            }
            canvas.drawLine(104f, rowTop - 12f, w - 104f, rowTop - 12f, sep)
        }

        // Rank #1/#2/#3
        canvas.drawText("#${song.rank}", 122f, rowCenterY + 14f, rankPaint)

        // Album art thumbnail
        val artRect = RectF(168f, rowTop + 8f, 276f, rowTop + 116f)
        d.drawRoundedArtwork(
            canvas = canvas,
            rect = artRect,
            radius = 22f,
            bitmap = artwork.songArt[song.id],
            fallbackStart = palette.primaryArgb,
            fallbackEnd = palette.secondaryArgb,
            noteIcon = artwork.noteIconBitmap,
        )

        val playLabel = "${song.plays} plays"
        val playReserved = playsPaint.measureText(playLabel) + 28f
        val textLeft = 304f
        val maxTextW = (w - 104f) - textLeft - playReserved

        d.drawEllipsizedText(canvas, song.title, textLeft, rowCenterY - 6f, maxTextW, songTitlePaint)
        d.drawEllipsizedText(canvas, song.artistName, textLeft, rowCenterY + 34f, maxTextW, songArtistPaint)
        canvas.drawText(playLabel, w - 104f, rowCenterY + 10f, playsPaint)
    }

    // Two side-by-side stat cards: Top Artist & Total Songs Played
    val cardsTop = 1262f
    val cardsBottom = 1564f
    val gap = 28f
    val cardW = (w - 136f - gap) / 2f

    // Left: Top Artist
    val artistCard = RectF(68f, cardsTop, 68f + cardW, cardsBottom)
    d.drawGlassCard(canvas, artistCard, 36f, fillAlpha = 190, strokeColor = d.withAlpha(palette.secondaryArgb, 130))

    val cardEyebrow = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 196, 181, 253)
        textSize = 24f
        typeface = d.titleBold
        textAlign = Paint.Align.CENTER
        letterSpacing = 0.05f
    }
    canvas.drawText("TOP ARTIST", artistCard.centerX(), cardsTop + 48f, cardEyebrow)

    val avatarSize = 112f
    val avatarRect = RectF(
        artistCard.centerX() - avatarSize / 2f,
        cardsTop + 70f,
        artistCard.centerX() + avatarSize / 2f,
        cardsTop + 70f + avatarSize,
    )
    d.drawRoundedArtwork(
        canvas = canvas,
        rect = avatarRect,
        radius = avatarSize / 2f,
        bitmap = artwork.artistArt,
        fallbackStart = palette.secondaryArgb,
        fallbackEnd = palette.primaryArgb,
        noteIcon = artwork.noteIconBitmap,
    )

    val artistNamePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 33f
        typeface = d.titleBold
        textAlign = Paint.Align.CENTER
    }
    val clippedArtist = TextUtils.ellipsize(data.topArtistName, artistNamePaint, cardW - 44f, TextUtils.TruncateAt.END)
    canvas.drawText(clippedArtist.toString(), artistCard.centerX(), cardsTop + 234f, artistNamePaint)

    val artistSubPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(195, 203, 213, 225)
        textSize = 24f
        typeface = d.bodyMedium
        textAlign = Paint.Align.CENTER
    }
    canvas.drawText("${data.topArtistPlays} plays", artistCard.centerX(), cardsTop + 272f, artistSubPaint)

    // Right: Total Songs Played
    val songsCard = RectF(68f + cardW + gap, cardsTop, w - 68f, cardsBottom)
    d.drawGlassCard(canvas, songsCard, 36f, fillAlpha = 190, strokeColor = d.withAlpha(palette.primaryArgb, 130))

    val rightEyebrow = TextPaint(cardEyebrow).apply {
        color = Color.argb(200, 153, 246, 228)
    }
    canvas.drawText("TOTAL SONGS PLAYED", songsCard.centerX(), cardsTop + 48f, rightEyebrow)

    val bigCountPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 104f
        typeface = d.titleBold
        textAlign = Paint.Align.CENTER
        color = Color.WHITE
    }
    canvas.drawText("${data.totalSongsPlayed}", songsCard.centerX(), cardsTop + 178f, bigCountPaint)

    val subStatPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(205, 203, 213, 225)
        textSize = 26f
        typeface = d.bodyMedium
        textAlign = Paint.Align.CENTER
    }
    canvas.drawText("${data.totalPlays} total plays", songsCard.centerX(), cardsTop + 230f, subStatPaint)
    canvas.drawText("${data.artistCount} artists heard", songsCard.centerX(), cardsTop + 268f, subStatPaint)

    // Optional playlist badge if user has a real most-played playlist
    val playlistName = data.mostPlayedPlaylist
    if (!playlistName.isNullOrBlank()) {
        val label = "Top Playlist: ${playlistName.take(28)}${if (playlistName.length > 28) "…" else ""}"
        d.drawPill(
            canvas = canvas,
            cx = w / 2f,
            cy = 1632f,
            text = label,
            textSize = 26f,
            bgColor = Color.argb(175, 20, 26, 40),
            borderColor = d.withAlpha(palette.accentArgb, 155),
            horizontalPadding = 34f,
            verticalPadding = 16f,
        )
    }

    // Bottom brand footer with arpansahillakra.github.io
    d.drawBrandFooter(
        canvas = canvas,
        w = w,
        bottomY = h - 78f,
        logo = artwork.logoBitmap,
        domain = data.footerDomain,
        palette = palette,
    )
}
