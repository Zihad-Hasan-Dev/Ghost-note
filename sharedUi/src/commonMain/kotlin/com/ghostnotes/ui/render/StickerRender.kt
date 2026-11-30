package com.ghostnotes.ui.render

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

class StickerPaint(val tint: Color, val label: String, val measurer: TextMeasurer)

enum class StickerCategory(val label: String) { SYMBOLS("Symbols"), NATURE("Nature"), WAYFINDING("Wayfinding"), DECOR("Decor"), EMOJI("Emoji") }

/** A built-in sticker. [draw] paints it into a square of side `s` starting at the origin. */
class StickerDef(
    val id: String,
    val name: String,
    val category: StickerCategory,
    val hasLabel: Boolean = false,
    val tintable: Boolean = true,
    val draw: DrawScope.(s: Float, p: StickerPaint) -> Unit,
)

private fun star(cx: Float, cy: Float, r: Float, inner: Float, points: Int = 5): Path = Path().apply {
    for (i in 0 until points * 2) {
        val a = -PI / 2 + i * PI / points
        val rr = if (i % 2 == 0) r else r * inner
        val x = cx + (rr * cos(a)).toFloat(); val y = cy + (rr * sin(a)).toFloat()
        if (i == 0) moveTo(x, y) else lineTo(x, y)
    }
    close()
}

private fun DrawScope.label(p: StickerPaint, text: String, center: Offset, maxWidth: Float, sizeSp: Float, color: Color) {
    if (text.isBlank()) return
    val layout = p.measurer.measure(
        text,
        TextStyle(color = color, fontSize = sizeSp.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center),
        constraints = Constraints(maxWidth = maxWidth.toInt().coerceAtLeast(1)),
        maxLines = 1,
    )
    drawText(layout, topLeft = Offset(center.x - layout.size.width / 2f, center.y - layout.size.height / 2f))
}

private fun DrawScope.emoji(s: Float, p: StickerPaint, glyph: String) {
    val layout = p.measurer.measure(glyph, TextStyle(fontSize = (s * 0.62f / density).sp, textAlign = TextAlign.Center))
    drawText(layout, topLeft = Offset((s - layout.size.width) / 2f, (s - layout.size.height) / 2f))
}

object StickerCatalog {
    val all: List<StickerDef> = listOf(
        // ── Symbols
        StickerDef("star", "Star", StickerCategory.SYMBOLS) { s, p -> drawPath(star(s / 2, s * 0.53f, s * 0.46f, 0.45f), p.tint) },
        StickerDef("heart", "Heart", StickerCategory.SYMBOLS) { s, p ->
            val path = Path().apply {
                moveTo(s * 0.5f, s * 0.86f)
                cubicTo(s * 0.1f, s * 0.6f, s * 0.02f, s * 0.36f, s * 0.2f, s * 0.2f)
                cubicTo(s * 0.34f, s * 0.08f, s * 0.48f, s * 0.16f, s * 0.5f, s * 0.3f)
                cubicTo(s * 0.52f, s * 0.16f, s * 0.66f, s * 0.08f, s * 0.8f, s * 0.2f)
                cubicTo(s * 0.98f, s * 0.36f, s * 0.9f, s * 0.6f, s * 0.5f, s * 0.86f)
                close()
            }
            drawPath(path, p.tint)
        },
        StickerDef("sparkle", "Sparkle", StickerCategory.SYMBOLS) { s, p ->
            drawPath(star(s * 0.45f, s * 0.52f, s * 0.42f, 0.18f, 4), p.tint)
            drawPath(star(s * 0.8f, s * 0.2f, s * 0.14f, 0.2f, 4), p.tint.copy(alpha = 0.8f))
        },
        StickerDef("bolt", "Lightning", StickerCategory.SYMBOLS) { s, p ->
            drawPath(Path().apply { moveTo(s * 0.58f, s * 0.05f); lineTo(s * 0.2f, s * 0.56f); lineTo(s * 0.46f, s * 0.56f); lineTo(s * 0.38f, s * 0.95f); lineTo(s * 0.8f, s * 0.4f); lineTo(s * 0.53f, s * 0.4f); close() }, p.tint)
        },
        StickerDef("eye", "Eye", StickerCategory.SYMBOLS) { s, p ->
            val eye = Path().apply { moveTo(s * 0.05f, s * 0.5f); quadraticTo(s * 0.5f, s * 0.08f, s * 0.95f, s * 0.5f); quadraticTo(s * 0.5f, s * 0.92f, s * 0.05f, s * 0.5f); close() }
            drawPath(eye, p.tint, style = Stroke(s * 0.05f, join = StrokeJoin.Round))
            drawCircle(p.tint, s * 0.15f, Offset(s / 2, s / 2))
            drawCircle(Color.White.copy(alpha = 0.8f), s * 0.04f, Offset(s * 0.55f, s * 0.45f))
        },
        StickerDef("infinity", "Infinity", StickerCategory.SYMBOLS) { s, p ->
            val path = Path().apply {
                moveTo(s * 0.5f, s * 0.5f)
                cubicTo(s * 0.62f, s * 0.3f, s * 0.92f, s * 0.3f, s * 0.92f, s * 0.5f)
                cubicTo(s * 0.92f, s * 0.7f, s * 0.62f, s * 0.7f, s * 0.5f, s * 0.5f)
                cubicTo(s * 0.38f, s * 0.3f, s * 0.08f, s * 0.3f, s * 0.08f, s * 0.5f)
                cubicTo(s * 0.08f, s * 0.7f, s * 0.38f, s * 0.7f, s * 0.5f, s * 0.5f)
            }
            drawPath(path, p.tint, style = Stroke(s * 0.07f, cap = StrokeCap.Round))
        },
        // ── Nature
        StickerDef("moon", "Moon", StickerCategory.NATURE) { s, p ->
            val outer = Path().apply { addOval(Rect(s * 0.12f, s * 0.12f, s * 0.88f, s * 0.88f)) }
            val cut = Path().apply { addOval(Rect(s * 0.3f, s * 0.02f, s * 1.02f, s * 0.74f)) }
            drawPath(Path.combine(androidx.compose.ui.graphics.PathOperation.Difference, outer, cut), p.tint)
        },
        StickerDef("sun", "Sun", StickerCategory.NATURE) { s, p ->
            drawCircle(p.tint, s * 0.2f, Offset(s / 2, s / 2))
            for (i in 0 until 12) {
                val a = i * PI / 6
                drawLine(p.tint, Offset(s / 2 + (s * 0.29f * cos(a)).toFloat(), s / 2 + (s * 0.29f * sin(a)).toFloat()),
                    Offset(s / 2 + (s * 0.44f * cos(a)).toFloat(), s / 2 + (s * 0.44f * sin(a)).toFloat()), strokeWidth = s * 0.045f, cap = StrokeCap.Round)
            }
        },
        StickerDef("leaf", "Leaf", StickerCategory.NATURE) { s, p ->
            drawPath(Path().apply { moveTo(s * 0.15f, s * 0.85f); cubicTo(s * 0.1f, s * 0.3f, s * 0.5f, s * 0.1f, s * 0.9f, s * 0.1f); cubicTo(s * 0.9f, s * 0.5f, s * 0.7f, s * 0.9f, s * 0.15f, s * 0.85f); close() }, p.tint)
            drawLine(lerp(p.tint, Color.Black, 0.35f), Offset(s * 0.15f, s * 0.85f), Offset(s * 0.72f, s * 0.28f), strokeWidth = s * 0.025f, cap = StrokeCap.Round)
        },
        StickerDef("flower", "Flower", StickerCategory.NATURE) { s, p ->
            for (i in 0 until 6) {
                val a = i * PI / 3
                drawCircle(p.tint.copy(alpha = 0.9f), s * 0.16f, Offset(s / 2 + (s * 0.2f * cos(a)).toFloat(), s / 2 + (s * 0.2f * sin(a)).toFloat()))
            }
            drawCircle(lerp(p.tint, Color(0xFFF2C94C), 0.7f), s * 0.12f, Offset(s / 2, s / 2))
        },
        StickerDef("cloud", "Cloud", StickerCategory.NATURE) { s, p ->
            drawCircle(p.tint, s * 0.17f, Offset(s * 0.32f, s * 0.58f))
            drawCircle(p.tint, s * 0.22f, Offset(s * 0.52f, s * 0.46f))
            drawCircle(p.tint, s * 0.16f, Offset(s * 0.72f, s * 0.58f))
            drawRoundRect(p.tint, Offset(s * 0.18f, s * 0.56f), Size(s * 0.66f, s * 0.19f), CornerRadius(s * 0.1f))
        },
        StickerDef("mountain", "Mountain", StickerCategory.NATURE) { s, p ->
            drawPath(Path().apply { moveTo(s * 0.04f, s * 0.82f); lineTo(s * 0.38f, s * 0.24f); lineTo(s * 0.56f, s * 0.52f); lineTo(s * 0.68f, s * 0.36f); lineTo(s * 0.96f, s * 0.82f); close() }, p.tint)
            drawPath(Path().apply { moveTo(s * 0.38f, s * 0.24f); lineTo(s * 0.47f, s * 0.39f); lineTo(s * 0.4f, s * 0.36f); lineTo(s * 0.33f, s * 0.4f); close() }, Color.White.copy(alpha = 0.85f))
        },
        StickerDef("wave", "Wave", StickerCategory.NATURE) { s, p ->
            for (k in 0 until 3) {
                val y = s * (0.35f + k * 0.15f)
                val path = Path().apply {
                    moveTo(s * 0.06f, y)
                    for (i in 0 until 4) { val x = s * (0.06f + i * 0.22f); quadraticTo(x + s * 0.055f, y - s * 0.08f, x + s * 0.11f, y); quadraticTo(x + s * 0.165f, y + s * 0.08f, x + s * 0.22f, y) }
                }
                drawPath(path, p.tint.copy(alpha = 1f - k * 0.25f), style = Stroke(s * 0.045f, cap = StrokeCap.Round))
            }
        },
        // ── Wayfinding
        StickerDef("pin", "Pin", StickerCategory.WAYFINDING) { s, p ->
            drawPath(Path().apply { moveTo(s * 0.5f, s * 0.94f); cubicTo(s * 0.2f, s * 0.6f, s * 0.18f, s * 0.44f, s * 0.18f, s * 0.38f); cubicTo(s * 0.18f, s * 0.2f, s * 0.32f, s * 0.06f, s * 0.5f, s * 0.06f); cubicTo(s * 0.68f, s * 0.06f, s * 0.82f, s * 0.2f, s * 0.82f, s * 0.38f); cubicTo(s * 0.82f, s * 0.44f, s * 0.8f, s * 0.6f, s * 0.5f, s * 0.94f); close() }, p.tint)
            drawCircle(Color(0xFF0D1216).copy(alpha = 0.75f), s * 0.12f, Offset(s / 2, s * 0.38f))
        },
        StickerDef("arrow", "Arrow", StickerCategory.WAYFINDING) { s, p ->
            drawPath(Path().apply { moveTo(s * 0.08f, s * 0.42f); lineTo(s * 0.56f, s * 0.42f); lineTo(s * 0.56f, s * 0.22f); lineTo(s * 0.94f, s * 0.5f); lineTo(s * 0.56f, s * 0.78f); lineTo(s * 0.56f, s * 0.58f); lineTo(s * 0.08f, s * 0.58f); close() }, p.tint)
        },
        StickerDef("compass", "Compass", StickerCategory.WAYFINDING) { s, p ->
            drawCircle(p.tint, s * 0.42f, Offset(s / 2, s / 2), style = Stroke(s * 0.04f))
            drawPath(Path().apply { moveTo(s / 2, s * 0.14f); lineTo(s * 0.58f, s / 2); lineTo(s / 2, s * 0.86f); lineTo(s * 0.42f, s / 2); close() }, p.tint.copy(alpha = 0.45f))
            drawPath(Path().apply { moveTo(s / 2, s * 0.14f); lineTo(s * 0.58f, s / 2); lineTo(s * 0.42f, s / 2); close() }, p.tint)
        },
        StickerDef("flag", "Flag", StickerCategory.WAYFINDING) { s, p ->
            drawLine(p.tint, Offset(s * 0.22f, s * 0.08f), Offset(s * 0.22f, s * 0.94f), strokeWidth = s * 0.05f, cap = StrokeCap.Round)
            drawPath(Path().apply { moveTo(s * 0.24f, s * 0.1f); quadraticTo(s * 0.5f, s * 0.02f, s * 0.84f, s * 0.14f); lineTo(s * 0.72f, s * 0.32f); lineTo(s * 0.84f, s * 0.5f); quadraticTo(s * 0.5f, s * 0.4f, s * 0.24f, s * 0.5f); close() }, p.tint)
        },
        StickerDef("xmark", "X marks the spot", StickerCategory.WAYFINDING) { s, p ->
            drawLine(p.tint, Offset(s * 0.2f, s * 0.2f), Offset(s * 0.8f, s * 0.8f), strokeWidth = s * 0.12f, cap = StrokeCap.Round)
            drawLine(p.tint, Offset(s * 0.8f, s * 0.2f), Offset(s * 0.2f, s * 0.8f), strokeWidth = s * 0.12f, cap = StrokeCap.Round)
        },
        // ── Decor
        StickerDef("ring", "Ring", StickerCategory.DECOR) { s, p ->
            drawCircle(p.tint, s * 0.4f, Offset(s / 2, s / 2), style = Stroke(s * 0.035f))
            drawCircle(p.tint.copy(alpha = 0.5f), s * 0.32f, Offset(s / 2, s / 2), style = Stroke(s * 0.012f))
        },
        StickerDef("orbit", "Orbit", StickerCategory.DECOR) { s, p ->
            drawCircle(p.tint, s * 0.1f, Offset(s / 2, s / 2))
            rotate(-25f, Offset(s / 2, s / 2)) {
                drawOval(p.tint.copy(alpha = 0.8f), Offset(s * 0.08f, s * 0.34f), Size(s * 0.84f, s * 0.32f), style = Stroke(s * 0.02f))
            }
            drawCircle(p.tint, s * 0.04f, Offset(s * 0.86f, s * 0.36f))
        },
        StickerDef("halo", "Halo burst", StickerCategory.DECOR) { s, p ->
            for (i in 0 until 24) {
                val a = i * PI / 12
                val r0 = if (i % 2 == 0) 0.2f else 0.28f
                drawLine(p.tint.copy(alpha = if (i % 2 == 0) 1f else 0.5f), Offset(s / 2 + (s * r0 * cos(a)).toFloat(), s / 2 + (s * r0 * sin(a)).toFloat()),
                    Offset(s / 2 + (s * 0.45f * cos(a)).toFloat(), s / 2 + (s * 0.45f * sin(a)).toFloat()), strokeWidth = s * 0.015f, cap = StrokeCap.Round)
            }
        },
        StickerDef("constellation", "Constellation", StickerCategory.DECOR) { s, p ->
            val pts = listOf(0.12f to 0.7f, 0.3f to 0.42f, 0.5f to 0.5f, 0.66f to 0.24f, 0.88f to 0.32f, 0.76f to 0.72f)
            for (i in 0 until pts.size - 1) {
                drawLine(p.tint.copy(alpha = 0.5f), Offset(s * pts[i].first, s * pts[i].second), Offset(s * pts[i + 1].first, s * pts[i + 1].second), strokeWidth = s * 0.012f)
            }
            pts.forEachIndexed { i, (x, y) -> drawPath(star(s * x, s * y, s * (if (i % 2 == 0) 0.05f else 0.035f), 0.4f, 4), p.tint) }
        },
        StickerDef("corners", "Frame corners", StickerCategory.DECOR) { s, p ->
            val l = s * 0.25f; val w = s * 0.03f; val m = s * 0.08f
            listOf(Offset(m, m) to (1f to 1f), Offset(s - m, m) to (-1f to 1f), Offset(m, s - m) to (1f to -1f), Offset(s - m, s - m) to (-1f to -1f)).forEach { (o, d) ->
                drawLine(p.tint, o, Offset(o.x + l * d.first, o.y), strokeWidth = w, cap = StrokeCap.Round)
                drawLine(p.tint, o, Offset(o.x, o.y + l * d.second), strokeWidth = w, cap = StrokeCap.Round)
            }
        },
        StickerDef("divider", "Divider", StickerCategory.DECOR) { s, p ->
            drawLine(p.tint.copy(alpha = 0.7f), Offset(s * 0.04f, s / 2), Offset(s * 0.4f, s / 2), strokeWidth = s * 0.015f)
            drawLine(p.tint.copy(alpha = 0.7f), Offset(s * 0.6f, s / 2), Offset(s * 0.96f, s / 2), strokeWidth = s * 0.015f)
            drawPath(star(s / 2, s / 2, s * 0.07f, 0.35f, 4), p.tint)
        },
        StickerDef("ribbon", "Ribbon", StickerCategory.DECOR, hasLabel = true) { s, p ->
            val body = Rect(s * 0.1f, s * 0.36f, s * 0.9f, s * 0.64f)
            drawPath(Path().apply { moveTo(s * 0.0f, s * 0.42f); lineTo(s * 0.14f, s * 0.42f); lineTo(s * 0.14f, s * 0.7f); lineTo(s * 0.0f, s * 0.7f); lineTo(s * 0.05f, s * 0.56f); close() }, lerp(p.tint, Color.Black, 0.3f))
            drawPath(Path().apply { moveTo(s * 1f, s * 0.42f); lineTo(s * 0.86f, s * 0.42f); lineTo(s * 0.86f, s * 0.7f); lineTo(s * 1f, s * 0.7f); lineTo(s * 0.95f, s * 0.56f); close() }, lerp(p.tint, Color.Black, 0.3f))
            drawRect(p.tint, body.topLeft, body.size)
            label(p, p.label.ifBlank { "Ghost Notes" }, body.center, body.width * 0.92f, s * 0.075f / density, Color(0xFF0D1216))
        },
        StickerDef("tag", "Tag", StickerCategory.DECOR, hasLabel = true) { s, p ->
            val path = Path().apply { moveTo(s * 0.06f, s * 0.5f); lineTo(s * 0.24f, s * 0.3f); lineTo(s * 0.94f, s * 0.3f); lineTo(s * 0.94f, s * 0.7f); lineTo(s * 0.24f, s * 0.7f); close() }
            drawPath(path, p.tint)
            drawCircle(Color(0xFF0D1216).copy(alpha = 0.6f), s * 0.035f, Offset(s * 0.2f, s * 0.5f))
            label(p, p.label.ifBlank { "Here" }, Offset(s * 0.6f, s * 0.5f), s * 0.62f, s * 0.08f / density, Color(0xFF0D1216))
        },
        StickerDef("dashed", "Dashed circle", StickerCategory.DECOR) { s, p ->
            drawCircle(p.tint, s * 0.4f, Offset(s / 2, s / 2), style = Stroke(s * 0.03f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(s * 0.06f, s * 0.04f))))
        },
        // ── Emoji (system emoji font; colours come from the font, so they are not tintable)
        *listOf("smile" to "😊", "heart_e" to "❤️", "moon_e" to "🌙", "sparkles" to "✨", "herb" to "🌿", "music" to "🎵",
            "tea" to "☕", "pin_e" to "📍", "ghost" to "👻", "fire" to "🔥", "blossom" to "🌸", "camera" to "📷").map { (id, glyph) ->
            StickerDef(id, glyph, StickerCategory.EMOJI, tintable = false) { s, p -> emoji(s, p, glyph) }
        }.toTypedArray(),
    )

    private val byId = all.associateBy { it.id }
    fun get(id: String): StickerDef? = byId[id]
}

/** Draws a sticker at the canvas size, with its rotation, tint and optional glow. */
@Composable
fun StickerView(stickerId: String, tint: Color, rotationDeg: Float, label: String, glow: Boolean, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    val def = StickerCatalog.get(stickerId)
    Canvas(modifier) {
        val s = min(size.width, size.height)
        translate((size.width - s) / 2f, (size.height - s) / 2f) {
            rotate(rotationDeg, Offset(s / 2, s / 2)) {
                if (glow) {
                    for (i in 6 downTo 1) drawCircle(tint.copy(alpha = 0.05f), s * (0.3f + i * 0.04f), Offset(s / 2, s / 2), style = Fill)
                }
                if (def == null) {
                    drawCircle(tint.copy(alpha = 0.4f), s * 0.3f, Offset(s / 2, s / 2), style = Stroke(s * 0.03f))
                } else {
                    def.draw(this, s, StickerPaint(tint, label, measurer))
                }
            }
        }
    }
}
