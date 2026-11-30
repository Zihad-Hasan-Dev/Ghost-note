package com.ghostnotes.ui.render

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import com.ghostnotes.shared.domain.creative.BrushEngine
import com.ghostnotes.shared.domain.creative.FloodFill
import com.ghostnotes.shared.domain.creative.PixelEffects
import com.ghostnotes.shared.domain.creative.SelectionGeometry
import com.ghostnotes.shared.domain.model.BrushKind
import com.ghostnotes.shared.domain.model.BrushTip
import com.ghostnotes.shared.domain.model.DrawOp
import com.ghostnotes.shared.domain.model.DrawingDocument
import com.ghostnotes.shared.domain.model.DrawingLayer
import com.ghostnotes.shared.domain.model.ImageFilter
import com.ghostnotes.shared.domain.model.LayerBlend
import com.ghostnotes.shared.domain.model.LayerEffect
import com.ghostnotes.shared.domain.model.PaperStyle
import com.ghostnotes.shared.domain.model.PhotoEdit
import com.ghostnotes.shared.domain.model.ShapeKind
import com.ghostnotes.ui.platform.ImageCodec
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** Looks up decoded images by their document key. */
fun interface ImageLookup {
    operator fun get(key: String): ImageBitmap?
}

object Brushes {
    fun label(b: BrushKind): String = when (b) {
        BrushKind.PEN -> "Pen"
        BrushKind.PENCIL -> "Pencil"
        BrushKind.MARKER -> "Marker"
        BrushKind.HIGHLIGHTER -> "Highlighter"
        BrushKind.FOUNTAIN -> "Fountain pen"
        BrushKind.BRUSH -> "Brush"
        BrushKind.AIRBRUSH -> "Airbrush"
        BrushKind.NEON -> "Neon"
        BrushKind.CALLIGRAPHY -> "Calligraphy"
        BrushKind.ERASER -> "Eraser"
        BrushKind.WATERCOLOR -> "Watercolour"
        BrushKind.CHARCOAL -> "Charcoal"
        BrushKind.CRAYON -> "Crayon"
        BrushKind.DOTTED -> "Dotted"
        BrushKind.RIBBON -> "Ribbon"
        BrushKind.SPARKLE -> "Sparkle"
        BrushKind.CUSTOM -> "Custom"
    }

    val handwriting = listOf(BrushKind.PEN, BrushKind.PENCIL, BrushKind.FOUNTAIN, BrushKind.MARKER, BrushKind.HIGHLIGHTER, BrushKind.CALLIGRAPHY)
    val drawing = listOf(
        BrushKind.PEN, BrushKind.PENCIL, BrushKind.MARKER, BrushKind.BRUSH, BrushKind.AIRBRUSH, BrushKind.NEON, BrushKind.CALLIGRAPHY, BrushKind.HIGHLIGHTER, BrushKind.FOUNTAIN,
        BrushKind.WATERCOLOR, BrushKind.CHARCOAL, BrushKind.CRAYON, BrushKind.DOTTED, BrushKind.RIBBON, BrushKind.SPARKLE,
    )

    fun tipLabel(t: BrushTip) = when (t) {
        BrushTip.ROUND -> "Round"
        BrushTip.SOFT -> "Soft"
        BrushTip.SQUARE -> "Square"
        BrushTip.FLAT -> "Flat"
        BrushTip.STAR -> "Star"
        BrushTip.SPARK -> "Spark"
        BrushTip.LEAF -> "Leaf"
    }

    fun blendLabel(b: LayerBlend) = when (b) {
        LayerBlend.NORMAL -> "Normal"
        LayerBlend.MULTIPLY -> "Multiply"
        LayerBlend.SCREEN -> "Screen"
        LayerBlend.OVERLAY -> "Overlay"
        LayerBlend.DARKEN -> "Darken"
        LayerBlend.LIGHTEN -> "Lighten"
        LayerBlend.ADD -> "Add"
        LayerBlend.DIFFERENCE -> "Difference"
        LayerBlend.COLOR_DODGE -> "Dodge"
        LayerBlend.COLOR_BURN -> "Burn"
        LayerBlend.SOFT_LIGHT -> "Soft light"
        LayerBlend.HARD_LIGHT -> "Hard light"
    }

    fun filterLabel(f: ImageFilter) = when (f) {
        ImageFilter.NONE -> "None"
        ImageFilter.GRAYSCALE -> "Mono"
        ImageFilter.SEPIA -> "Sepia"
        ImageFilter.INVERT -> "Invert"
        ImageFilter.VINTAGE -> "Vintage"
        ImageFilter.COOL -> "Cool"
        ImageFilter.WARM -> "Warm"
        ImageFilter.NOIR -> "Noir"
    }
}

fun LayerBlend.toBlendMode(): BlendMode = when (this) {
    LayerBlend.NORMAL -> BlendMode.SrcOver
    LayerBlend.MULTIPLY -> BlendMode.Multiply
    LayerBlend.SCREEN -> BlendMode.Screen
    LayerBlend.OVERLAY -> BlendMode.Overlay
    LayerBlend.DARKEN -> BlendMode.Darken
    LayerBlend.LIGHTEN -> BlendMode.Lighten
    LayerBlend.ADD -> BlendMode.Plus
    LayerBlend.DIFFERENCE -> BlendMode.Difference
    LayerBlend.COLOR_DODGE -> BlendMode.ColorDodge
    LayerBlend.COLOR_BURN -> BlendMode.ColorBurn
    LayerBlend.SOFT_LIGHT -> BlendMode.Softlight
    LayerBlend.HARD_LIGHT -> BlendMode.Hardlight
}

object Shapes {
    fun label(s: ShapeKind): String = when (s) {
        ShapeKind.LINE -> "Line"
        ShapeKind.ARROW -> "Arrow"
        ShapeKind.RECTANGLE -> "Rectangle"
        ShapeKind.ELLIPSE -> "Ellipse"
        ShapeKind.TRIANGLE -> "Triangle"
        ShapeKind.STAR -> "Star"
    }
}

/** A lifted selection: its pixels and where its bounding box's top-left was in the canvas. */
class Lifted(val image: ImageBitmap, val origin: Offset)

/**
 * Results that depend on the pixels of a layer, keyed by operation id: flood-fill regions and lifted
 * selections. Such a result depends only on the operations before it in its layer, which never change while it
 * exists (undo removes it first), so a computed result stays valid. Resizing the canvas clears the cache.
 */
class FillCache {
    private val regions = HashMap<String, Path>()
    private val lifts = HashMap<String, Lifted>()
    operator fun get(id: String): Path? = regions[id]
    operator fun set(id: String, path: Path) { regions[id] = path }
    fun lift(id: String): Lifted? = lifts[id]
    fun setLift(id: String, l: Lifted) { lifts[id] = l }
    fun contains(id: String) = id in regions || id in lifts
    fun clear() { regions.clear(); lifts.clear() }
}

// ───────────────────────────── Strokes ─────────────────────────────

private fun Float.finite(): Float = if (isNaN()) 0f else this

fun smoothPath(points: List<Float>): Path {
    val path = Path()
    val n = points.size / 3
    if (n == 0) return path
    path.moveTo(points[0], points[1])
    if (n == 1) {
        path.lineTo(points[0] + 0.01f, points[1])
        return path
    }
    for (i in 1 until n) {
        val px = points[(i - 1) * 3]; val py = points[(i - 1) * 3 + 1]
        val x = points[i * 3]; val y = points[i * 3 + 1]
        path.quadraticTo(px, py, (px + x) / 2f, (py + y) / 2f)
    }
    path.lineTo(points[(n - 1) * 3], points[(n - 1) * 3 + 1])
    return path
}

fun DrawScope.drawStrokeOp(op: DrawOp.Stroke) {
    val color = op.color.toColor()
    val w = op.width.coerceAtLeast(0.5f)
    val a = op.opacity.coerceIn(0f, 1f)
    val p = op.points
    val n = p.size / 3
    if (n == 0) return
    val stamp = if (op.brush == BrushKind.CUSTOM) op.custom ?: com.ghostnotes.shared.domain.model.CustomBrush() else BrushEngine.preset(op.brush)
    if (stamp != null) {
        drawStamps(op, stamp, a)
        return
    }
    when (op.brush) {
        BrushKind.PEN -> drawPath(smoothPath(p), color, alpha = a, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
        BrushKind.MARKER -> drawPath(smoothPath(p), color, alpha = a * 0.85f, style = Stroke(w * 1.8f, cap = StrokeCap.Square, join = StrokeJoin.Round))
        BrushKind.HIGHLIGHTER -> drawPath(smoothPath(p), color, alpha = a * 0.38f, style = Stroke(w * 3f, cap = StrokeCap.Butt, join = StrokeJoin.Round))
        BrushKind.ERASER -> drawPath(smoothPath(p), Color.Black, style = Stroke(w * 2f, cap = StrokeCap.Round, join = StrokeJoin.Round), blendMode = BlendMode.Clear)
        BrushKind.NEON -> {
            val path = smoothPath(p)
            drawPath(path, color, alpha = a * 0.12f, style = Stroke(w * 4f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawPath(path, color, alpha = a * 0.28f, style = Stroke(w * 2.2f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawPath(path, lerp(color, Color.White, 0.65f), alpha = a, style = Stroke(w * 0.7f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        BrushKind.PENCIL -> {
            // A thin core plus two faint offset passes give a graphite grain.
            val rnd = Random(op.id.hashCode())
            drawPath(smoothPath(p), color, alpha = a * 0.8f, style = Stroke(w * 0.7f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            repeat(2) {
                val jitter = p.mapIndexed { i, v -> if (i % 3 == 2) v else v + (rnd.nextFloat() - 0.5f) * w * 0.6f }
                drawPath(smoothPath(jitter), color, alpha = a * 0.25f, style = Stroke(w * 0.45f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
        BrushKind.AIRBRUSH -> {
            val rnd = Random(op.id.hashCode())
            val radius = w * 1.6f
            for (i in 0 until n) {
                val x = p[i * 3]; val y = p[i * 3 + 1]
                val step = if (i == 0) radius else hypot(x - p[(i - 1) * 3], y - p[(i - 1) * 3 + 1])
                val dots = (6 + step / 2f).toInt().coerceAtMost(40)
                repeat(dots) {
                    val ang = rnd.nextFloat() * 2f * PI.toFloat()
                    val r = radius * sqrt(rnd.nextFloat())
                    drawCircle(color, radius = (w * 0.12f).coerceAtLeast(0.6f), center = Offset(x + cos(ang) * r, y + sin(ang) * r), alpha = a * 0.35f)
                }
            }
        }
        BrushKind.FOUNTAIN, BrushKind.BRUSH, BrushKind.CALLIGRAPHY -> variableWidth(op, color, w, a)
        else -> drawPath(smoothPath(p), color, alpha = a, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/** The stamp engine's brushes: every stamp is the brush tip, sized, turned, faded and tinted by [BrushEngine]. */
private fun DrawScope.drawStamps(op: DrawOp.Stroke, brush: com.ghostnotes.shared.domain.model.CustomBrush, opacity: Float) {
    val b = brush.sanitized()
    val stamps = BrushEngine.stamps(op.points, b, op.width.coerceAtLeast(0.5f), op.id.hashCode())
    for (s in stamps) {
        val c = (if (s.hueShift != 0f) BrushEngine.shiftHue(op.color, s.hueShift) else op.color).toColor()
        val alpha = (s.alpha * opacity).coerceIn(0f, 1f)
        val r = s.size / 2f
        val center = Offset(s.x, s.y)
        if (b.glow) drawCircle(Brush.radialGradient(listOf(c.copy(alpha = alpha * 0.35f), Color.Transparent), center, r * 2.6f), r * 2.6f, center)
        rotate(s.angleDeg, center) {
            when (b.tip) {
                BrushTip.ROUND -> if (b.roundness >= 0.99f) drawCircle(c, r, center, alpha = alpha)
                    else drawOval(c, Offset(s.x - r, s.y - r * b.roundness), Size(r * 2, r * 2 * b.roundness), alpha = alpha)
                BrushTip.SOFT -> drawCircle(Brush.radialGradient(listOf(c.copy(alpha = alpha), c.copy(alpha = alpha * 0.4f), Color.Transparent), center, r.coerceAtLeast(0.5f)), r, center)
                BrushTip.SQUARE -> drawRect(c, Offset(s.x - r, s.y - r * b.roundness), Size(r * 2, r * 2 * b.roundness), alpha = alpha)
                BrushTip.FLAT -> drawOval(c, Offset(s.x - r, s.y - r * b.roundness), Size(r * 2, max(0.6f, r * 2 * b.roundness)), alpha = alpha)
                BrushTip.STAR -> drawPath(starPath(center, r, r * 0.45f, 5), c, alpha = alpha)
                BrushTip.SPARK -> drawPath(starPath(center, r, r * 0.18f, 4), c, alpha = alpha)
                BrushTip.LEAF -> drawPath(Path().apply {
                    moveTo(s.x - r, s.y)
                    quadraticTo(s.x, s.y - r * b.roundness * 1.1f, s.x + r, s.y)
                    quadraticTo(s.x, s.y + r * b.roundness * 1.1f, s.x - r, s.y)
                    close()
                }, c, alpha = alpha)
            }
        }
    }
}

private fun starPath(c: Offset, outer: Float, inner: Float, points: Int): Path = Path().apply {
    for (i in 0 until points * 2) {
        val ang = -PI / 2 + i * PI / points
        val k = if (i % 2 == 0) outer else inner
        val x = c.x + (k * cos(ang)).toFloat(); val y = c.y + (k * sin(ang)).toFloat()
        if (i == 0) moveTo(x, y) else lineTo(x, y)
    }
    close()
}

/** Brushes whose width changes along the stroke (pressure, speed, taper, or nib angle). */
private fun DrawScope.variableWidth(op: DrawOp.Stroke, color: Color, w: Float, a: Float) {
    val p = op.points
    val n = p.size / 3
    if (n == 1) {
        drawCircle(color, w / 2f, Offset(p[0], p[1]), alpha = a)
        return
    }
    for (i in 1 until n) {
        val x0 = p[(i - 1) * 3]; val y0 = p[(i - 1) * 3 + 1]
        val x1 = p[i * 3]; val y1 = p[i * 3 + 1]
        val pressure = p[i * 3 + 2].finite().coerceIn(0.05f, 1f)
        val dist = hypot(x1 - x0, y1 - y0)
        val t = i / (n - 1f)
        val width = when (op.brush) {
            BrushKind.FOUNTAIN -> w * (0.55f + 0.45f * pressure) * (1f - min(0.45f, dist / (w * 6f)))
            BrushKind.BRUSH -> {
                val taper = min(1f, min(t, 1f - t) * 5f + 0.15f)
                w * 1.6f * taper * (0.6f + 0.4f * pressure)
            }
            else -> { // calligraphy: a flat nib held at 45°
                val angle = atan2(y1 - y0, x1 - x0)
                w * (0.2f + 1.3f * abs(sin(angle - PI.toFloat() / 4f)))
            }
        }.coerceAtLeast(0.6f)
        drawLine(color, Offset(x0, y0), Offset(x1, y1), strokeWidth = width, cap = StrokeCap.Round, alpha = a)
    }
}

/** Distance from (x, y) to the stroke's polyline, used by the stroke eraser. */
fun strokeHit(op: DrawOp.Stroke, x: Float, y: Float, radius: Float): Boolean {
    val p = op.points
    val n = p.size / 3
    val reach = radius + op.width
    for (i in 0 until n) {
        val ax = p[i * 3]; val ay = p[i * 3 + 1]
        if (i == n - 1) return hypot(x - ax, y - ay) <= reach
        val bx = p[(i + 1) * 3]; val by = p[(i + 1) * 3 + 1]
        val dx = bx - ax; val dy = by - ay
        val len2 = dx * dx + dy * dy
        val t = if (len2 == 0f) 0f else (((x - ax) * dx + (y - ay) * dy) / len2).coerceIn(0f, 1f)
        if (hypot(x - (ax + t * dx), y - (ay + t * dy)) <= reach) return true
    }
    return false
}

// ───────────────────────────── Shapes, fills, images, selections ─────────────────────────────

fun shapePath(kind: ShapeKind, x1: Float, y1: Float, x2: Float, y2: Float): Path {
    val l = min(x1, x2); val r = max(x1, x2); val t = min(y1, y2); val b = max(y1, y2)
    return Path().apply {
        when (kind) {
            ShapeKind.LINE, ShapeKind.ARROW -> { moveTo(x1, y1); lineTo(x2, y2) }
            ShapeKind.RECTANGLE -> addRect(Rect(l, t, r, b))
            ShapeKind.ELLIPSE -> addOval(Rect(l, t, r, b))
            ShapeKind.TRIANGLE -> { moveTo((l + r) / 2f, t); lineTo(r, b); lineTo(l, b); close() }
            ShapeKind.STAR -> {
                val cx = (l + r) / 2f; val cy = (t + b) / 2f
                val rx = (r - l) / 2f; val ry = (b - t) / 2f
                for (i in 0 until 10) {
                    val ang = -PI / 2 + i * PI / 5
                    val k = if (i % 2 == 0) 1f else 0.42f
                    val x = cx + (rx * k * cos(ang)).toFloat(); val y = cy + (ry * k * sin(ang)).toFloat()
                    if (i == 0) moveTo(x, y) else lineTo(x, y)
                }
                close()
            }
        }
    }
}

fun DrawScope.drawShapeOp(op: DrawOp.Shape) {
    val path = shapePath(op.shape, op.x1, op.y1, op.x2, op.y2)
    val closed = op.shape != ShapeKind.LINE && op.shape != ShapeKind.ARROW
    if (closed) op.fillColor?.let { drawPath(path, it.toColor(), style = Fill) }
    if (op.strokeWidth > 0f) drawPath(path, op.color.toColor(), style = Stroke(op.strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round))
    if (op.shape == ShapeKind.ARROW) {
        val ang = atan2(op.y2 - op.y1, op.x2 - op.x1)
        val head = max(14f, op.strokeWidth * 4f)
        val spread = 0.5f
        val head1 = Offset(op.x2 - head * cos(ang - spread), op.y2 - head * sin(ang - spread))
        val head2 = Offset(op.x2 - head * cos(ang + spread), op.y2 - head * sin(ang + spread))
        val c = op.color.toColor()
        drawPath(Path().apply { moveTo(op.x2, op.y2); lineTo(head1.x, head1.y); lineTo(head2.x, head2.y); close() }, c, style = Fill)
    }
}

/** Colour adjustments and filter of an imported image as one colour matrix (null when neutral). */
object ImageAdjust {
    fun isNeutral(op: DrawOp.Image) = op.brightness == 0f && op.contrast == 0f && op.saturation == 0f && op.hueDeg == 0f && op.filter == ImageFilter.NONE

    fun matrix(op: DrawOp.Image): ColorMatrix? {
        if (isNeutral(op)) return null
        var m = PhotoMath.colorMatrix(PhotoEdit(brightness = op.brightness.coerceIn(-1f, 1f), contrast = op.contrast.coerceIn(-1f, 1f), saturation = op.saturation.coerceIn(-1f, 1f))).values
        if (op.hueDeg != 0f) m = concat(hue(op.hueDeg), m)
        filter(op.filter)?.let { m = concat(it, m) }
        return ColorMatrix(m)
    }

    /** Hue rotation matrix (luminance-preserving). */
    fun hue(deg: Float): FloatArray {
        val a = deg * PI.toFloat() / 180f
        val c = cos(a); val s = sin(a)
        val lr = 0.213f; val lg = 0.715f; val lb = 0.072f
        return floatArrayOf(
            lr + c * (1 - lr) + s * (-lr), lg + c * (-lg) + s * (-lg), lb + c * (-lb) + s * (1 - lb), 0f, 0f,
            lr + c * (-lr) + s * 0.143f, lg + c * (1 - lg) + s * 0.140f, lb + c * (-lb) + s * (-0.283f), 0f, 0f,
            lr + c * (-lr) + s * (-(1 - lr)), lg + c * (-lg) + s * lg, lb + c * (1 - lb) + s * lb, 0f, 0f,
            0f, 0f, 0f, 1f, 0f,
        )
    }

    fun filter(f: ImageFilter): FloatArray? = when (f) {
        ImageFilter.NONE -> null
        ImageFilter.GRAYSCALE -> floatArrayOf(0.299f, 0.587f, 0.114f, 0f, 0f, 0.299f, 0.587f, 0.114f, 0f, 0f, 0.299f, 0.587f, 0.114f, 0f, 0f, 0f, 0f, 0f, 1f, 0f)
        ImageFilter.SEPIA -> floatArrayOf(0.393f, 0.769f, 0.189f, 0f, 0f, 0.349f, 0.686f, 0.168f, 0f, 0f, 0.272f, 0.534f, 0.131f, 0f, 0f, 0f, 0f, 0f, 1f, 0f)
        ImageFilter.INVERT -> floatArrayOf(-1f, 0f, 0f, 0f, 255f, 0f, -1f, 0f, 0f, 255f, 0f, 0f, -1f, 0f, 255f, 0f, 0f, 0f, 1f, 0f)
        ImageFilter.VINTAGE -> floatArrayOf(0.62f, 0.32f, 0.17f, 0f, 22f, 0.22f, 0.86f, 0.12f, 0f, 10f, 0.1f, 0.3f, 0.6f, 0f, -8f, 0f, 0f, 0f, 1f, 0f)
        ImageFilter.COOL -> floatArrayOf(0.9f, 0f, 0f, 0f, -6f, 0f, 1f, 0f, 0f, 4f, 0f, 0f, 1.12f, 0f, 18f, 0f, 0f, 0f, 1f, 0f)
        ImageFilter.WARM -> floatArrayOf(1.12f, 0f, 0f, 0f, 16f, 0f, 1.02f, 0f, 0f, 6f, 0f, 0f, 0.86f, 0f, -10f, 0f, 0f, 0f, 1f, 0f)
        ImageFilter.NOIR -> floatArrayOf(0.45f, 0.9f, 0.15f, 0f, -60f, 0.45f, 0.9f, 0.15f, 0f, -60f, 0.45f, 0.9f, 0.15f, 0f, -60f, 0f, 0f, 0f, 1f, 0f)
    }

    /** a ∘ b: applies [b] first, then [a] (4×5 colour matrices). */
    fun concat(a: FloatArray, b: FloatArray): FloatArray {
        val out = FloatArray(20)
        for (r in 0 until 4) {
            for (c in 0 until 4) {
                var s = 0f
                for (k in 0 until 4) s += a[r * 5 + k] * b[k * 5 + c]
                out[r * 5 + c] = s
            }
            var t = a[r * 5 + 4]
            for (k in 0 until 4) t += a[r * 5 + k] * b[k * 5 + 4]
            out[r * 5 + 4] = t
        }
        return out
    }
}

fun DrawScope.drawImageOp(op: DrawOp.Image, images: ImageLookup) {
    val img = images[op.imageKey] ?: return
    val cl = op.cropLeft.coerceIn(0f, 0.95f); val ct = op.cropTop.coerceIn(0f, 0.95f)
    val cr = op.cropRight.coerceIn(cl + 0.05f, 1f); val cb = op.cropBottom.coerceIn(ct + 0.05f, 1f)
    val srcOff = IntOffset((cl * img.width).roundToInt(), (ct * img.height).roundToInt())
    val srcSize = IntSize(((cr - cl) * img.width).roundToInt().coerceAtLeast(1), ((cb - ct) * img.height).roundToInt().coerceAtLeast(1))
    val filter = ImageAdjust.matrix(op)?.let { ColorFilter.colorMatrix(it) }
    val center = Offset(op.cx, op.cy)
    withTransform({
        rotate(op.rotationDeg, center)
        if (op.flipX || op.flipY) scale(if (op.flipX) -1f else 1f, if (op.flipY) -1f else 1f, center)
    }) {
        drawImage(
            img,
            srcOffset = srcOff,
            srcSize = srcSize,
            dstOffset = IntOffset((op.cx - op.width / 2f).roundToInt(), (op.cy - op.height / 2f).roundToInt()),
            dstSize = IntSize(op.width.roundToInt().coerceAtLeast(1), op.height.roundToInt().coerceAtLeast(1)),
            alpha = op.opacity.coerceIn(0f, 1f),
            colorFilter = filter,
        )
    }
}

/** A selection polygon as a closed path. */
fun polygonPath(poly: List<Float>): Path = Path().apply {
    if (poly.size < 6) return@apply
    moveTo(poly[0], poly[1])
    for (i in 2 until poly.size step 2) lineTo(poly[i], poly[i + 1])
    close()
}

private fun DrawScope.clearRegion(region: List<Float>) {
    val bb = SelectionGeometry.bounds(region) ?: return
    clipPath(polygonPath(region)) {
        drawRect(Color.Black, Offset(bb[0] - 2f, bb[1] - 2f), Size(bb[2] - bb[0] + 4f, bb[3] - bb[1] + 4f), blendMode = BlendMode.Clear)
    }
}

fun DrawScope.drawLiftOp(op: DrawOp.Lift, lifted: Lifted?) {
    if (!op.keepOriginal) clearRegion(op.region)
    val l = lifted ?: return
    val cx = l.origin.x + l.image.width / 2f; val cy = l.origin.y + l.image.height / 2f
    val center = Offset(cx, cy)
    withTransform({
        translate(op.dx, op.dy)
        rotate(op.rotationDeg, center)
        scale(op.scale * (if (op.flipX) -1f else 1f), op.scale, center)
    }) {
        drawImage(l.image, topLeft = l.origin)
    }
}

fun DrawScope.drawOp(op: DrawOp, fills: FillCache, images: ImageLookup) {
    when (op) {
        is DrawOp.Stroke -> drawStrokeOp(op)
        is DrawOp.Shape -> drawShapeOp(op)
        is DrawOp.Image -> drawImageOp(op, images)
        is DrawOp.Fill -> fills[op.id]?.let { drawPath(it, op.color.toColor(), style = Fill) }
        is DrawOp.Lift -> drawLiftOp(op, fills.lift(op.id))
        is DrawOp.ClearRegion -> clearRegion(op.region)
        is DrawOp.FillRegion -> drawPath(polygonPath(op.region), op.color.toColor(), style = Fill)
    }
}

fun DrawScope.drawLayerOps(ops: List<DrawOp>, fills: FillCache, images: ImageLookup) {
    for (op in ops) drawOp(op, fills, images)
}

/** Background colour and paper pattern, in canvas pixels. */
fun DrawScope.drawPaper(doc: DrawingDocument) {
    val bg = doc.background.toColor()
    if (bg.alpha > 0f) drawRect(bg, size = Size(doc.width.toFloat(), doc.height.toFloat()))
    if (doc.paper == PaperStyle.NONE) return
    val dark = bg.alpha < 0.5f || (bg.red * 0.3f + bg.green * 0.59f + bg.blue * 0.11f) < 0.5f
    val ink = if (dark) Color.White.copy(alpha = 0.13f) else Color(0xFF1B242C).copy(alpha = 0.16f)
    val w = doc.width.toFloat(); val h = doc.height.toFloat()
    val step = (min(w, h) / 22f).coerceAtLeast(24f)
    when (doc.paper) {
        PaperStyle.LINED -> {
            var y = step * 2
            while (y < h) { drawLine(ink, Offset(0f, y), Offset(w, y), strokeWidth = 1.5f); y += step }
            drawLine(Color(0xFFE0877C).copy(alpha = 0.35f), Offset(step * 1.6f, 0f), Offset(step * 1.6f, h), strokeWidth = 1.5f)
        }
        PaperStyle.GRID -> {
            var x = step; while (x < w) { drawLine(ink, Offset(x, 0f), Offset(x, h), strokeWidth = 1f); x += step }
            var y = step; while (y < h) { drawLine(ink, Offset(0f, y), Offset(w, y), strokeWidth = 1f); y += step }
        }
        PaperStyle.DOTS -> {
            var y = step
            while (y < h) {
                var x = step
                while (x < w) { drawCircle(ink.copy(alpha = ink.alpha * 1.8f), 2.2f, Offset(x, y)); x += step }
                y += step
            }
        }
        PaperStyle.NONE -> Unit
    }
}

// ───────────────────────────── Offscreen rendering ─────────────────────────────

private val unitDensity = Density(1f)

/** Draws into a new bitmap of the given size with a plain DrawScope (works the same on all platforms). */
fun renderBitmap(width: Int, height: Int, block: DrawScope.() -> Unit): ImageBitmap {
    val bitmap = ImageBitmap(width.coerceAtLeast(1), height.coerceAtLeast(1))
    CanvasDrawScope().draw(unitDensity, LayoutDirection.Ltr, Canvas(bitmap), Size(width.toFloat(), height.toFloat()), block)
    return bitmap
}

/**
 * Computes the region of a fill operation by rasterising the operations before it in its layer at
 * full canvas resolution and flood-filling from the seed. The region becomes a path of row spans.
 */
fun computeFillRegion(doc: DrawingDocument, layer: DrawingLayer, fill: DrawOp.Fill, fills: FillCache, images: ImageLookup): Path {
    val before = layer.ops.takeWhile { it.id != fill.id }
    val w = doc.width; val h = doc.height
    val raster = renderBitmap(w, h) { drawLayerOps(before, fills, images) }
    val pixels = IntArray(w * h)
    raster.readPixels(pixels, 0, 0, w, h)
    val spans = FloodFill.spans(pixels, w, h, fill.x.roundToInt(), fill.y.roundToInt(), fill.tolerance)
    return Path().apply {
        var i = 0
        while (i < spans.size) {
            val y = spans[i].toFloat(); val x0 = spans[i + 1].toFloat(); val x1 = spans[i + 2].toFloat() + 1f
            // Slight overlap between rows avoids hairline gaps when scaled on screen.
            addRect(Rect(x0, y - 0.05f, x1, y + 1.05f))
            i += 3
        }
    }
}

/** The pixels of [lift]'s region as they were just before it in its layer. */
fun computeLift(doc: DrawingDocument, layer: DrawingLayer, lift: DrawOp.Lift, fills: FillCache, images: ImageLookup): Lifted {
    val before = layer.ops.takeWhile { it.id != lift.id }
    val bb = SelectionGeometry.bounds(lift.region) ?: floatArrayOf(0f, 0f, 1f, 1f)
    val l = floor(bb[0]).coerceIn(0f, doc.width - 1f); val t = floor(bb[1]).coerceIn(0f, doc.height - 1f)
    val r = ceil(bb[2]).coerceIn(l + 1f, doc.width.toFloat()); val b = ceil(bb[3]).coerceIn(t + 1f, doc.height.toFloat())
    val w = (r - l).toInt(); val h = (b - t).toInt()
    val raster = renderBitmap(doc.width, doc.height) { drawLayerOps(before, fills, images) }
    val piece = renderBitmap(w, h) {
        translate(-l, -t) {
            clipPath(polygonPath(lift.region)) { drawImage(raster) }
        }
    }
    return Lifted(piece, Offset(l, t))
}

/** Computes every fill region and lifted selection the cache is missing, in document order. */
fun FillCache.ensureAll(doc: DrawingDocument, images: ImageLookup) {
    for (layer in doc.layers) for (op in layer.ops) {
        when (op) {
            is DrawOp.Fill -> if (!contains(op.id)) this[op.id] = computeFillRegion(doc, layer, op, this, images)
            is DrawOp.Lift -> if (!contains(op.id)) setLift(op.id, computeLift(doc, layer, op, this, images))
            else -> Unit
        }
    }
}

/** Whether the document needs the full compositing pipeline to look right (blend modes, clipping or effects). */
fun DrawingDocument.needsComposite(): Boolean =
    effects.any { it.enabled } || layers.any { it.visible && (it.blend != LayerBlend.NORMAL || it.clipToBelow || it.effects.any { e -> e.enabled }) }

/** Applies [effects] to [bmp] (pure Kotlin pixels). [scale] maps canvas distances to this bitmap. */
fun applyEffects(bmp: ImageBitmap, effects: List<LayerEffect>, scale: Float, seed: Int): ImageBitmap {
    if (effects.none { it.enabled }) return bmp
    val w = bmp.width; val h = bmp.height
    val px = IntArray(w * h)
    bmp.readPixels(px, 0, 0, w, h)
    return ImageCodec.fromArgb(PixelEffects.apply(px, w, h, effects, scale, seed), w, h)
}

/**
 * Renders the document: background and paper, then each visible layer on its own transparent bitmap (so the
 * eraser and selections only touch their layer), clipped to the layer below when it is a clipping layer, with
 * its effects, composited with its opacity and blend mode; then the canvas effects. Optionally scaled so its
 * longest side is at most [maxDimension], or by [scaleOverride]; [onlyLayerId] renders one layer alone;
 * [background] false leaves the background and paper out (a transparent export).
 */
fun renderDocument(
    doc: DrawingDocument,
    fills: FillCache,
    images: ImageLookup,
    maxDimension: Int = 0,
    scaleOverride: Float? = null,
    onlyLayerId: String? = null,
    background: Boolean = true,
): ImageBitmap {
    fills.ensureAll(doc, images)
    val longest = max(doc.width, doc.height)
    val s = scaleOverride ?: if (maxDimension in 1 until longest) maxDimension.toFloat() / longest else 1f
    val outW = (doc.width * s).roundToInt().coerceAtLeast(1)
    val outH = (doc.height * s).roundToInt().coerceAtLeast(1)
    val out = ImageBitmap(outW, outH)
    val outCanvas = Canvas(out)
    if (background) CanvasDrawScope().draw(unitDensity, LayoutDirection.Ltr, outCanvas, Size(outW.toFloat(), outH.toFloat())) { scale(s, s, pivot = Offset.Zero) { drawPaper(doc) } }
    var base: ImageBitmap? = null
    val dstIn = Paint().apply { blendMode = BlendMode.DstIn }
    for (layer in doc.layers) {
        if (onlyLayerId != null && layer.id != onlyLayerId) continue
        if (!layer.visible) { if (!layer.clipToBelow) base = null; continue }
        if (layer.clipToBelow && onlyLayerId == null && base == null) continue
        val lb = ImageBitmap(outW, outH)
        val lc = Canvas(lb)
        CanvasDrawScope().draw(unitDensity, LayoutDirection.Ltr, lc, Size(outW.toFloat(), outH.toFloat())) {
            scale(s, s, pivot = Offset.Zero) { drawLayerOps(layer.ops, fills, images) }
        }
        if (layer.clipToBelow && onlyLayerId == null) base?.let { lc.drawImage(it, Offset.Zero, dstIn) }
        val shown = applyEffects(lb, layer.effects, s, layer.id.hashCode())
        if (!layer.clipToBelow) base = shown
        outCanvas.drawImage(shown, Offset.Zero, Paint().apply { alpha = layer.opacity.coerceIn(0f, 1f); blendMode = layer.blend.toBlendMode() })
    }
    return if (onlyLayerId == null) applyEffects(out, doc.effects, s, 1) else out
}

/** Moves and scales every operation, used when the canvas is resized. */
fun DrawOp.transformed(dx: Float, dy: Float, s: Float): DrawOp {
    fun poly(p: List<Float>) = p.mapIndexed { i, v -> if (i % 2 == 0) v * s + dx else v * s + dy }
    return when (this) {
        is DrawOp.Stroke -> copy(width = width * s, points = points.mapIndexed { i, v -> when (i % 3) { 0 -> v * s + dx; 1 -> v * s + dy; else -> v } })
        is DrawOp.Shape -> copy(x1 = x1 * s + dx, y1 = y1 * s + dy, x2 = x2 * s + dx, y2 = y2 * s + dy, strokeWidth = strokeWidth * s)
        is DrawOp.Fill -> copy(x = x * s + dx, y = y * s + dy)
        is DrawOp.Image -> copy(cx = cx * s + dx, cy = cy * s + dy, width = width * s, height = height * s)
        is DrawOp.Lift -> copy(region = poly(region), dx = this.dx * s, dy = this.dy * s)
        is DrawOp.ClearRegion -> copy(region = poly(region))
        is DrawOp.FillRegion -> copy(region = poly(region))
    }
}

fun DrawingDocument.resized(newWidth: Int, newHeight: Int, scaleContent: Boolean): DrawingDocument {
    val w = newWidth.coerceIn(DrawingDocument.MIN_DIMENSION, DrawingDocument.MAX_DIMENSION)
    val h = newHeight.coerceIn(DrawingDocument.MIN_DIMENSION, DrawingDocument.MAX_DIMENSION)
    val s = if (scaleContent) min(w / width.toFloat(), h / height.toFloat()) else 1f
    val dx = (w - width * s) / 2f
    val dy = (h - height * s) / 2f
    return copy(width = w, height = h, layers = layers.map { l -> l.copy(ops = l.ops.map { it.transformed(dx, dy, s) }) })
}
