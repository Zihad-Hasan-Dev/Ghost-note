package com.ghostnotes.ui.render

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ghostnotes.shared.domain.model.CaptionPosition
import com.ghostnotes.shared.domain.model.ObjectStyle
import com.ghostnotes.shared.domain.model.PhotoEdit
import com.ghostnotes.shared.domain.model.PhotoFrame
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

object PhotoMath {
    /** Size of the image after the quarter turns. */
    fun rotatedSize(w: Int, h: Int, quarterTurns: Int): Size =
        if (quarterTurns % 2 == 1) Size(h.toFloat(), w.toFloat()) else Size(w.toFloat(), h.toFloat())

    /** Size of the crop rectangle, in rotated-image pixels. */
    fun cropSize(w: Int, h: Int, e: PhotoEdit): Size {
        val r = rotatedSize(w, h, e.quarterTurns)
        return Size(((e.cropRight - e.cropLeft) * r.width).coerceAtLeast(1f), ((e.cropBottom - e.cropTop) * r.height).coerceAtLeast(1f))
    }

    fun aspect(w: Int, h: Int, e: PhotoEdit): Float = cropSize(w, h, e).let { it.width / it.height }

    /** Extra scale so a box rotated by [deg] still covers a [w]×[h] frame with no empty corners. */
    fun coverScale(deg: Float, w: Float, h: Float): Float {
        val r = deg * PI.toFloat() / 180f
        val c = abs(cos(r)); val s = abs(sin(r))
        return max((w * c + h * s) / w, (w * s + h * c) / h)
    }

    /**
     * Brightness, contrast, saturation and warmth as one colour matrix (applied by the GPU, so the
     * original pixels are never modified).
     */
    fun colorMatrix(e: PhotoEdit): ColorMatrix {
        val sat = 1f + e.saturation
        val lr = 0.2126f; val lg = 0.7152f; val lb = 0.0722f
        val f = 1f + e.contrast * (if (e.contrast > 0) 1.2f else 0.8f)
        val offset = 128f * (1f - f) + e.brightness * 96f
        val warm = e.warmth * 28f
        fun row(r: Float, g: Float, b: Float) = floatArrayOf(r * f, g * f, b * f)
        val rr = row(lr * (1 - sat) + sat, lg * (1 - sat), lb * (1 - sat))
        val gg = row(lr * (1 - sat), lg * (1 - sat) + sat, lb * (1 - sat))
        val bb = row(lr * (1 - sat), lg * (1 - sat), lb * (1 - sat) + sat)
        return ColorMatrix(
            floatArrayOf(
                rr[0], rr[1], rr[2], 0f, offset + warm,
                gg[0], gg[1], gg[2], 0f, offset + warm * 0.3f,
                bb[0], bb[1], bb[2], 0f, offset - warm,
                0f, 0f, 0f, 1f, 0f,
            ),
        )
    }

    fun isNeutral(e: PhotoEdit) = e.brightness == 0f && e.contrast == 0f && e.saturation == 0f && e.warmth == 0f
}

/**
 * Draws [image] with every edit applied into a frame of [frame] size (whose aspect should match
 * the crop). Order: quarter turns, flip, crop + zoom + pan, straighten, colour.
 */
fun DrawScope.drawEditedPhoto(image: ImageBitmap, edit: PhotoEdit, frame: Size = size) {
    val e = edit.sanitized()
    val rotated = PhotoMath.rotatedSize(image.width, image.height, e.quarterTurns)
    val crop = PhotoMath.cropSize(image.width, image.height, e)
    val cropCx = (e.cropLeft + e.cropRight) / 2f * rotated.width
    val cropCy = (e.cropTop + e.cropBottom) / 2f * rotated.height
    val visW = crop.width / e.zoom
    val visH = crop.height / e.zoom
    val centerX = cropCx + e.offsetX * (crop.width - visW) / 2f
    val centerY = cropCy + e.offsetY * (crop.height - visH) / 2f
    val s = frame.width / visW * PhotoMath.coverScale(e.straightenDeg, frame.width, frame.height)
    val filter = if (PhotoMath.isNeutral(e)) null else ColorFilter.colorMatrix(PhotoMath.colorMatrix(e))

    clipRect(0f, 0f, frame.width, frame.height) {
        translate(frame.width / 2f, frame.height / 2f) {
            rotate(e.straightenDeg, pivot = Offset.Zero) {
                scale(s, s, pivot = Offset.Zero) {
                    translate(-(centerX - rotated.width / 2f), -(centerY - rotated.height / 2f)) {
                        // Flip after the quarter turns, so "flip" is always a horizontal mirror on screen.
                        scale(if (e.flipHorizontal) -1f else 1f, 1f, pivot = Offset.Zero) {
                            rotate(e.quarterTurns * 90f, pivot = Offset.Zero) {
                                drawImage(image, topLeft = Offset(-image.width / 2f, -image.height / 2f), colorFilter = filter)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Renders the edited photo (without frame) at the visible region's resolution, longest side at most [maxDimension]. */
fun renderEditedPhoto(image: ImageBitmap, edit: PhotoEdit, maxDimension: Int = 1600): ImageBitmap {
    val e = edit.sanitized()
    val crop = PhotoMath.cropSize(image.width, image.height, e)
    val visW = crop.width / e.zoom
    val visH = crop.height / e.zoom
    val scale = minOf(1f, maxDimension / max(visW, visH))
    val w = (visW * scale).roundToInt().coerceAtLeast(1)
    val h = (visH * scale).roundToInt().coerceAtLeast(1)
    return renderBitmap(w, h) { drawEditedPhoto(image, e) }
}

object PhotoFrames {
    fun label(f: PhotoFrame) = when (f) {
        PhotoFrame.NONE -> "None"
        PhotoFrame.THIN -> "Thin"
        PhotoFrame.POLAROID -> "Instant"
        PhotoFrame.FILM -> "Film"
        PhotoFrame.GLOW -> "Glow"
        PhotoFrame.MAT -> "Mat"
    }
}

/**
 * A photo as it appears when placed: the edited image inside its frame, with the caption.
 * [image] is either the original (live editing: edits applied while drawing) or a pre-rendered
 * copy with [applyEdit] = false.
 */
@Composable
fun PhotoCard(
    image: ImageBitmap?,
    edit: PhotoEdit,
    caption: String,
    objectStyle: ObjectStyle,
    aspect: Float,
    modifier: Modifier = Modifier,
    widthDp: Float = 300f,
    applyEdit: Boolean = true,
    scale: Float = 1f,
) {
    val e = edit.sanitized()
    val pad = when (e.frame) {
        PhotoFrame.NONE, PhotoFrame.GLOW -> 0f
        PhotoFrame.THIN -> 5f
        PhotoFrame.POLAROID -> 12f
        PhotoFrame.FILM -> 18f
        PhotoFrame.MAT -> 20f
    } * scale
    val frameColor = when (e.frame) {
        PhotoFrame.POLAROID -> Color(0xFFF4F1EA)
        PhotoFrame.FILM -> Color(0xFF0A0C0D)
        PhotoFrame.MAT -> Color(0xFF141B20)
        PhotoFrame.THIN -> Color(0xFFEDF2F4)
        else -> Color.Transparent
    }
    val captionColor = if (e.frame == PhotoFrame.POLAROID) Color(0xFF1B242C) else Color(0xFFEDF2F4)
    val style = if (e.frame == PhotoFrame.GLOW && objectStyle.glowColor == null) objectStyle.copy(glowColor = 0xFF8EB89D, glowIntensity = 0.7f) else objectStyle
    val showBelow = caption.isNotBlank() && e.captionPosition == CaptionPosition.BELOW

    Column(
        modifier
            .width((widthDp * scale).dp)
            .ghostObjectStyle(style, scale)
            .background(if (frameColor == Color.Transparent && showBelow) Color(0xE61B242C) else frameColor)
            .padding(start = pad.dp, end = pad.dp, top = pad.dp, bottom = if (e.frame == PhotoFrame.POLAROID && !showBelow) (pad * 3.2f).dp else pad.dp),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(aspect.coerceIn(0.2f, 5f))
                .clipToBounds()
                .let { if (e.frame == PhotoFrame.MAT) it.border((1 * scale).dp, Color(0x55EDF2F4)) else it },
        ) {
            Canvas(Modifier.matchParentSize().background(Color(0xFF0D1216))) {
                if (image != null) {
                    if (applyEdit) drawEditedPhoto(image, e)
                    else drawImage(
                        image,
                        dstSize = androidx.compose.ui.unit.IntSize(size.width.roundToInt(), size.height.roundToInt()),
                    )
                }
            }
            if (caption.isNotBlank() && e.captionPosition != CaptionPosition.BELOW) {
                val top = e.captionPosition == CaptionPosition.OVERLAY_TOP
                Box(
                    Modifier
                        .align(if (top) Alignment.TopCenter else Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(Brush.verticalGradient(if (top) listOf(Color(0xAA000000), Color.Transparent) else listOf(Color.Transparent, Color(0xAA000000))))
                        .padding(horizontal = (12 * scale).dp, vertical = (10 * scale).dp),
                ) {
                    Text(caption, color = Color.White, fontSize = (14 * scale).sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                }
            }
        }
        if (e.frame == PhotoFrame.FILM) {
            // Sprocket holes along the bottom edge of the film frame.
            Canvas(Modifier.fillMaxWidth().aspectRatio(18f).padding(top = (3 * scale).dp)) {
                val holes = 12
                val w = size.width / holes
                for (i in 0 until holes) drawRoundRect(Color(0xFF2A3036), Offset(i * w + w * 0.25f, 0f), Size(w * 0.5f, size.height), androidx.compose.ui.geometry.CornerRadius(2f))
            }
        }
        if (showBelow) {
            Text(
                caption,
                color = captionColor,
                fontSize = (14 * scale).sp,
                fontFamily = if (e.frame == PhotoFrame.POLAROID) FontFamily.Cursive else FontFamily.SansSerif,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = (10 * scale).dp, bottom = (if (e.frame == PhotoFrame.NONE || e.frame == PhotoFrame.GLOW) 10 * scale else 2 * scale).dp, start = (8 * scale).dp, end = (8 * scale).dp),
            )
        }
    }
}
