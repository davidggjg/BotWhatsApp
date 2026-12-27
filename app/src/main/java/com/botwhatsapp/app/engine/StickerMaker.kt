package com.botwhatsapp.app.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Turns a photo into a WhatsApp sticker.
 *
 * WhatsApp will only render a sticker that is WebP and exactly 512×512, so the
 * picture is fitted inside that square rather than stretched to it — a face
 * squashed to a square is not what anyone wanted.
 *
 * This uses Android's own WebP encoder rather than ffmpeg. The encoder is part
 * of the platform, so there is nothing to ship and nothing that can be missing
 * from a build; ffmpeg is still what handles audio and video elsewhere.
 */
object StickerMaker {

    private const val SIDE = 512

    /** WhatsApp rejects a sticker much over 100 KB on some clients. */
    private const val TARGET_BYTES = 90 * 1024

    suspend fun fromImage(source: File, destination: File): File =
        withContext(Dispatchers.IO) {
            val bitmap = decodeScaled(source)
                ?: throw IllegalStateException("לא הצלחתי לקרוא את התמונה")
            try {
                val square = fitIntoSquare(bitmap)
                try {
                    // Quality is stepped down only as far as the size needs,
                    // so a simple picture stays sharp.
                    for (quality in intArrayOf(90, 75, 60, 45, 30)) {
                        destination.outputStream().use { out ->
                            square.compress(webpFormat(), quality, out)
                        }
                        if (destination.length() in 1 until TARGET_BYTES.toLong()) {
                            return@withContext destination
                        }
                    }
                    if (destination.length() == 0L) {
                        throw IllegalStateException("יצירת הסטיקר נכשלה")
                    }
                    destination
                } finally {
                    if (square !== bitmap) square.recycle()
                }
            } finally {
                bitmap.recycle()
            }
        }

    /** Reads the image at roughly the size needed, so a 12 MP photo is not held whole. */
    private fun decodeScaled(source: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (bounds.outWidth / (sample * 2) >= SIDE && bounds.outHeight / (sample * 2) >= SIDE) {
            sample *= 2
        }
        return BitmapFactory.decodeFile(
            source.absolutePath,
            BitmapFactory.Options().apply { inSampleSize = sample },
        )
    }

    /** Centres the picture in a transparent 512×512 square, keeping its shape. */
    private fun fitIntoSquare(bitmap: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.TRANSPARENT)

        val scale = minOf(SIDE.toFloat() / bitmap.width, SIDE.toFloat() / bitmap.height)
        val width = bitmap.width * scale
        val height = bitmap.height * scale
        val left = (SIDE - width) / 2f
        val top = (SIDE - height) / 2f
        canvas.drawBitmap(
            bitmap,
            Rect(0, 0, bitmap.width, bitmap.height),
            RectF(left, top, left + width, top + height),
            null,
        )
        return out
    }

    @Suppress("DEPRECATION")
    private fun webpFormat(): Bitmap.CompressFormat =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            Bitmap.CompressFormat.WEBP
        }
}
