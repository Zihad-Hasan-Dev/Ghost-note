package com.ghostnotes.ui.platform

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

actual object ImageCodec {
    actual fun decode(bytes: ByteArray, maxDimension: Int): ImageBitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        if (maxDimension > 0) while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxDimension) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
        var bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        val longest = max(bmp.width, bmp.height)
        if (maxDimension in 1 until longest) {
            val s = maxDimension.toFloat() / longest
            val scaled = Bitmap.createScaledBitmap(bmp, (bmp.width * s).roundToInt().coerceAtLeast(1), (bmp.height * s).roundToInt().coerceAtLeast(1), true)
            if (scaled !== bmp) bmp.recycle()
            bmp = scaled
        }
        bmp.asImageBitmap()
    }.getOrNull()

    actual fun encodePng(image: ImageBitmap): ByteArray = encode(image, Bitmap.CompressFormat.PNG, 100)

    actual fun encodeJpeg(image: ImageBitmap, quality: Int): ByteArray = encode(image, Bitmap.CompressFormat.JPEG, quality)

    actual fun encodeWebp(image: ImageBitmap, quality: Int): ByteArray {
        val format = if (android.os.Build.VERSION.SDK_INT >= 30) {
            if (quality >= 100) Bitmap.CompressFormat.WEBP_LOSSLESS else Bitmap.CompressFormat.WEBP_LOSSY
        } else @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
        return encode(image, format, quality)
    }

    actual fun fromArgb(pixels: IntArray, width: Int, height: Int): ImageBitmap =
        Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888).copy(Bitmap.Config.ARGB_8888, true).asImageBitmap()

    private fun encode(image: ImageBitmap, format: Bitmap.CompressFormat, quality: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val bmp = image.asAndroidBitmap()
        // JPEG has no alpha: flatten onto black so transparent pixels do not turn into noise.
        val source = if (format == Bitmap.CompressFormat.JPEG && bmp.hasAlpha()) {
            Bitmap.createBitmap(bmp.width, bmp.height, Bitmap.Config.ARGB_8888).also {
                val c = android.graphics.Canvas(it)
                c.drawColor(android.graphics.Color.BLACK)
                c.drawBitmap(bmp, 0f, 0f, null)
            }
        } else bmp
        check(source.compress(format, quality.coerceIn(1, 100), out)) { "Bitmap could not be encoded" }
        return out.toByteArray()
    }
}
