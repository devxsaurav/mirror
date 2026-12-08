package com.personal.mirror.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import coil.size.Precision
import coil.size.Scale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * Safely loads and downsamples artwork for [android.widget.RemoteViews] so IPC payloads stay
 * far below Android's 1 MB Binder limit and never crash on HARDWARE bitmaps or offline errors.
 */
object WidgetArtworkLoader {
    const val BACKDROP_WIDTH_PX = 440
    const val BACKDROP_HEIGHT_PX = 248
    const val THUMB_WIDTH_PX = 160
    const val THUMB_HEIGHT_PX = 96

    suspend fun loadRoundedBitmap(
        context: Context,
        localPath: String,
        remoteUrl: String,
        targetWidthPx: Int,
        targetHeightPx: Int,
        cornerRadiusPx: Float,
        timeoutMs: Long = 3_500L,
    ): Bitmap? = withContext(Dispatchers.IO) {
        val raw = decodeLocalBitmap(localPath, targetWidthPx, targetHeightPx)
            ?: loadRemoteBitmap(context, remoteUrl, targetWidthPx, targetHeightPx, timeoutMs)
            ?: return@withContext null

        runCatching {
            centerCropAndRound(
                source = raw,
                targetWidth = targetWidthPx,
                targetHeight = targetHeightPx,
                cornerRadius = cornerRadiusPx,
            )
        }.getOrNull()
    }

    private fun decodeLocalBitmap(
        localPath: String,
        reqWidth: Int,
        reqHeight: Int,
    ): Bitmap? {
        val path = localPath.trim()
        if (path.isEmpty()) return null
        val file = File(path)
        if (!file.isFile || !file.canRead()) return null
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            val opts = BitmapFactory.Options().apply {
                inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, reqWidth, reqHeight)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeFile(file.absolutePath, opts)
        }.getOrNull()
    }

    private suspend fun loadRemoteBitmap(
        context: Context,
        url: String,
        reqWidth: Int,
        reqHeight: Int,
        timeoutMs: Long,
    ): Bitmap? {
        val cleanUrl = url.trim()
        if (cleanUrl.isEmpty()) return null
        return withTimeoutOrNull(timeoutMs) {
            runCatching {
                val request = ImageRequest.Builder(context)
                    .data(cleanUrl)
                    .size(reqWidth, reqHeight)
                    .scale(Scale.FILL)
                    .precision(Precision.INEXACT)
                    .allowHardware(false)
                    .build()
                val result = context.imageLoader.execute(request) as? SuccessResult ?: return@runCatching null
                val drawable = result.drawable
                val bitmap = (drawable as? BitmapDrawable)?.bitmap
                if (bitmap != null && !bitmap.isRecycled) {
                    bitmap
                } else {
                    null
                }
            }.getOrNull()
        }
    }

    private fun calculateInSampleSize(srcW: Int, srcH: Int, reqW: Int, reqH: Int): Int {
        var inSampleSize = 1
        if (srcH > reqH || srcW > reqW) {
            val halfH = srcH / 2
            val halfW = srcW / 2
            while ((halfH / inSampleSize) >= reqH && (halfW / inSampleSize) >= reqW) {
                inSampleSize *= 2
            }
        }
        return inSampleSize.coerceAtLeast(1)
    }

    private fun centerCropAndRound(
        source: Bitmap,
        targetWidth: Int,
        targetHeight: Int,
        cornerRadius: Float,
    ): Bitmap {
        val out = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        val rect = RectF(0f, 0f, targetWidth.toFloat(), targetHeight.toFloat())
        if (cornerRadius > 0f) {
            canvas.drawRoundRect(rect, cornerRadius, cornerRadius, paint)
            paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        }

        val scale = maxOf(
            targetWidth.toFloat() / source.width.toFloat(),
            targetHeight.toFloat() / source.height.toFloat(),
        )
        val dx = (targetWidth - source.width * scale) * 0.5f
        val dy = (targetHeight - source.height * scale) * 0.5f
        val matrix = Matrix().apply {
            setScale(scale, scale)
            postTranslate(dx, dy)
        }
        canvas.drawBitmap(source, matrix, paint)
        return out
    }
}
