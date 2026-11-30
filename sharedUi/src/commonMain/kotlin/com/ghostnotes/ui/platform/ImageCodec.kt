package com.ghostnotes.ui.platform

import androidx.compose.ui.graphics.ImageBitmap

/**
 * Decoding and encoding of bitmaps. Android uses BitmapFactory / Bitmap.compress; iOS uses Skia.
 * Everything else in the creation studio (drawing, photo edits, renders) is common Compose code.
 */
expect object ImageCodec {
    /** Decodes PNG/JPEG bytes. With [maxDimension] > 0 the result is scaled so its longest side fits. Null if undecodable. */
    fun decode(bytes: ByteArray, maxDimension: Int = 0): ImageBitmap?
    fun encodePng(image: ImageBitmap): ByteArray
    fun encodeJpeg(image: ImageBitmap, quality: Int = 90): ByteArray
}
