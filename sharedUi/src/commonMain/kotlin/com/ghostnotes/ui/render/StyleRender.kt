package com.ghostnotes.ui.render

import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import com.ghostnotes.shared.domain.model.ObjectStyle
import com.ghostnotes.shared.domain.model.ShadowStyle

/** ARGB long (0xAARRGGBB, as stored) to a Compose colour. */
fun Long.toColor(): Color = Color(this and 0xFFFFFFFFL)

/** Compose colour to an ARGB long for storage. */
fun Color.toArgbLong(): Long = toArgb().toLong() and 0xFFFFFFFFL

fun Color.hex(withAlpha: Boolean = false): String {
    val argb = toArgbLong()
    val s = argb.toString(16).padStart(8, '0').uppercase()
    return "#" + if (withAlpha) s else s.substring(2)
}

/** Parses #RGB, #RRGGBB or #AARRGGBB. Returns null when invalid. */
fun parseHexColor(text: String): Color? {
    val t = text.trim().removePrefix("#")
    val full = when (t.length) {
        3 -> "FF" + t.map { "$it$it" }.joinToString("")
        6 -> "FF$t"
        8 -> t
        else -> return null
    }
    return full.toLongOrNull(16)?.toColor()
}

/** The colour palette offered everywhere a colour is chosen, tuned to the app's identity. */
object GhostSwatches {
    val all: List<Color> = listOf(
        0xFFEDF2F4, 0xFFFFFFFF, 0xFF8C9FA8, 0xFF5E707A, 0xFF1B242C, 0xFF0D1216, 0xFF000000,
        0xFF8EB89D, 0xFF4A6354, 0xFF284635, 0xFFB9E4C9, 0xFF6FCF97,
        0xFF8FB3C9, 0xFF344552, 0xFF5B8DEF, 0xFFA8C7FA, 0xFF7C6FE0, 0xFFC3B5FF,
        0xFFD8B46C, 0xFFF2C94C, 0xFFF2994A, 0xFFE0877C, 0xFFEB5757, 0xFFF48FB1,
    ).map { it.toColor() }
}

private fun ShadowStyle.elevation() = when (this) {
    ShadowStyle.NONE -> 0.dp
    ShadowStyle.SOFT -> 6.dp
    ShadowStyle.MEDIUM -> 14.dp
    ShadowStyle.STRONG -> 26.dp
}

/**
 * Applies an [ObjectStyle] to a rectangular object (text note, canvas, photo, audio card):
 * glow halo, drop shadow, rounded corners, border and opacity. [scale] converts the style's
 * point sizes when the object is shown smaller than life (thumbnails).
 */
fun Modifier.ghostObjectStyle(style: ObjectStyle, scale: Float = 1f): Modifier {
    val s = style.sanitized()
    val radius = (s.cornerRadius * scale).dp
    val shape = RoundedCornerShape(radius)
    var m = this.graphicsLayer { alpha = s.opacity }
    val glow = s.glowColor?.toColor()
    if (glow != null && s.glowIntensity > 0f) {
        m = m.drawBehind {
            // A halo of expanding rounded rectangles; portable and cheap (no blur filters needed).
            val rings = 10
            val spread = (6f + 22f * s.glowIntensity) * scale * density
            for (i in rings downTo 1) {
                val t = i / rings.toFloat()
                val grow = spread * t
                drawRoundRect(
                    color = glow.copy(alpha = (0.10f * s.glowIntensity) * (1f - t) + 0.015f),
                    topLeft = Offset(-grow, -grow),
                    size = Size(size.width + grow * 2, size.height + grow * 2),
                    cornerRadius = CornerRadius(radius.toPx() + grow),
                )
            }
        }
    }
    if (s.shadow != ShadowStyle.NONE) {
        val c = s.shadowColor.toColor()
        m = m.shadow((s.shadow.elevation().value * scale).dp, shape, clip = false, ambientColor = c, spotColor = c)
    }
    m = m.clip(shape)
    val border = s.borderColor?.toColor()
    if (border != null && s.borderWidth > 0f) m = m.border((s.borderWidth * scale).dp, border, shape)
    return m
}

/** Opacity and glow only, for free-form objects (stickers, 3D) that have no rectangle to frame. */
fun Modifier.ghostFreeformStyle(style: ObjectStyle): Modifier = graphicsLayer { alpha = style.sanitized().opacity }

/** A thin outline used to show the editable area of an object in a studio. */
fun Modifier.studioOutline(color: Color): Modifier = drawBehind {
    drawRect(color, style = Stroke(width = 1.dp.toPx(), pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(10f, 8f))))
}
