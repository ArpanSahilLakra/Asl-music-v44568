// CoilBitmapLoader.kt

package com.mochyy.mochymusic.utils

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.core.graphics.createBitmap
import androidx.media3.common.util.BitmapLoader
import coil3.imageLoader
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.request.bitmapConfig
import coil3.toBitmap
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.guava.future
import timber.log.Timber

class CoilBitmapLoader(
    private val context: Context,
    private val scope: CoroutineScope,
) : BitmapLoader {

    override fun supportsMimeType(mimeType: String): Boolean = mimeType.startsWith("image/")

    private fun createFallbackBitmap(): Bitmap =
        createBitmap(64, 64)

    private fun maxArtworkPx(): Int =
        if (com.mochyy.mochymusic.core.device.LiteMode.isEnabled) 256 else 512

    private fun Bitmap.copyIfNeeded(): Bitmap {
        return if (isRecycled) {
            createFallbackBitmap()
        } else {
            try {
                val targetConfig = if (com.mochyy.mochymusic.core.device.LiteMode.isEnabled) {
                    Bitmap.Config.RGB_565
                } else {
                    Bitmap.Config.ARGB_8888
                }
                copy(targetConfig, false) ?: copy(Bitmap.Config.ARGB_8888, false) ?: createFallbackBitmap()
            } catch (e: Exception) {
                createFallbackBitmap()
            }
        }
    }

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> =
        scope.future(Dispatchers.IO) {
            try {
                val maxPx = maxArtworkPx()
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
                var sampleSize = 1
                while (bounds.outWidth / (sampleSize * 2) >= maxPx && bounds.outHeight / (sampleSize * 2) >= maxPx) {
                    sampleSize *= 2
                }
                val decodeOpts = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    if (com.mochyy.mochymusic.core.device.LiteMode.isEnabled) {
                        inPreferredConfig = Bitmap.Config.RGB_565
                    }
                }
                val bitmap = BitmapFactory.decodeByteArray(data, 0, data.size, decodeOpts)
                bitmap?.copyIfNeeded() ?: createFallbackBitmap()
            } catch (e: Exception) {
                Timber.tag("CoilBitmapLoader").w(e, "Failed to decode bitmap data")
                createFallbackBitmap()
            }
        }

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> =
        scope.future(Dispatchers.IO) {
            val maxPx = maxArtworkPx()
            val request = ImageRequest.Builder(context)
                .data(uri)
                .size(maxPx, maxPx)
                .allowHardware(false)
                .apply {
                    if (com.mochyy.mochymusic.core.device.LiteMode.isEnabled) {
                        bitmapConfig(Bitmap.Config.RGB_565)
                    }
                }
                .build()

            val result = context.imageLoader.execute(request)

            when (result) {
                is ErrorResult -> {
                    createFallbackBitmap()
                }
                is SuccessResult -> {
                    try {
                        val bitmap = result.image.toBitmap()
                        bitmap.copyIfNeeded()
                    } catch (e: Exception) {
                        Timber.tag("CoilBitmapLoader").w(e, "Failed to convert image to bitmap")
                        createFallbackBitmap()
                    }
                }
            }
        }
}
