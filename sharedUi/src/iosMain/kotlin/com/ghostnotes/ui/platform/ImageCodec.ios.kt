package com.ghostnotes.ui.platform

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Rect
import kotlin.math.max
import kotlin.math.roundToInt

actual object ImageCodec {
    actual fun decode(bytes: ByteArray, maxDimension: Int): ImageBitmap? = runCatching {
        val image = Image.makeFromEncoded(bytes)
        val longest = max(image.width, image.height)
        val s = if (maxDimension in 1 until longest) maxDimension.toFloat() / longest else 1f
        val w = (image.width * s).roundToInt().coerceAtLeast(1)
        val h = (image.height * s).roundToInt().coerceAtLeast(1)
        val bitmap = Bitmap()
        bitmap.allocN32Pixels(w, h)
        Canvas(bitmap).drawImageRect(image, Rect.makeWH(w.toFloat(), h.toFloat()))
        bitmap.setImmutable()
        bitmap.asComposeImageBitmap()
    }.getOrNull()

    actual fun encodePng(image: ImageBitmap): ByteArray = encode(image, EncodedImageFormat.PNG, 100)

    actual fun encodeJpeg(image: ImageBitmap, quality: Int): ByteArray = encode(image, EncodedImageFormat.JPEG, quality)

    actual fun encodeWebp(image: ImageBitmap, quality: Int): ByteArray = encode(image, EncodedImageFormat.WEBP, quality)

    actual fun fromArgb(pixels: IntArray, width: Int, height: Int): ImageBitmap {
        // Skia's N32 is BGRA in memory on Apple platforms: an ARGB int written little-endian is exactly B, G, R, A.
        val bytes = ByteArray(width * height * 4)
        for (i in pixels.indices) {
            val p = pixels[i]
            bytes[i * 4] = (p and 0xFF).toByte()
            bytes[i * 4 + 1] = ((p ushr 8) and 0xFF).toByte()
            bytes[i * 4 + 2] = ((p ushr 16) and 0xFF).toByte()
            bytes[i * 4 + 3] = ((p ushr 24) and 0xFF).toByte()
        }
        val bitmap = Bitmap()
        bitmap.allocPixels(org.jetbrains.skia.ImageInfo(width, height, org.jetbrains.skia.ColorType.BGRA_8888, org.jetbrains.skia.ColorAlphaType.UNPREMUL))
        bitmap.installPixels(bytes)
        bitmap.setImmutable()
        return bitmap.asComposeImageBitmap()
    }

    private fun encode(image: ImageBitmap, format: EncodedImageFormat, quality: Int): ByteArray {
        val data = Image.makeFromBitmap(image.asSkiaBitmap()).encodeToData(format, quality.coerceIn(1, 100))
            ?: error("Bitmap could not be encoded")
        return data.bytes
    }
}
