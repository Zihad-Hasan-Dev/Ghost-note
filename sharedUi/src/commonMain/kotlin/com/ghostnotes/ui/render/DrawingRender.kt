package com.ghostnotes.ui.render

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import com.ghostnotes.shared.domain.creative.FloodFill
import com.ghostnotes.shared.domain.model.BrushKind
import com.ghostnotes.shared.domain.model.DrawOp
import com.ghostnotes.shared.domain.model.DrawingDocument
import com.ghostnotes.shared.domain.model.DrawingLayer
import com.ghostnotes.shared.domain.model.PaperStyle
import com.ghostnotes.shared.domain.model.ShapeKind
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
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
    }

    val handwriting = listOf(BrushKind.PEN, BrushKind.PENCIL, BrushKind.FOUNTAIN, BrushKind.MARKER, BrushKind.HIGHLIGHTER, BrushKind.CALLIGRAPHY)
    val drawing = listOf(BrushKind.PEN, BrushKind.PENCIL, BrushKind.MARKER, BrushKind.BRUSH, BrushKind.AIRBRUSH, BrushKind.NEON, BrushKind.CALLIGRAPHY, BrushKind.HIGHLIGHTER, BrushKind.FOUNTAIN)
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

/**
 * Flood-fill results, keyed by fill operation id. A fill's region depends only on the operations
 * before it in its layer, which never change while the fill exists (undo removes the fill first),
 * so a computed region stays valid. Resizing the canvas clears the cache.
 */
class FillCache {
    private val regions = HashMap<String, Path>()
    operator fun get(id: String): Path? = regions[id]
    operator fun set(id: String, path: Path) { regions[id] = path }
    fun contains(id: String) = id in regions
    fun clear() = regions.clear()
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
    }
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

// ───────────────────────────── Shapes, fills, images ─────────────────────────────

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

fun DrawScope.drawImageOp(op: DrawOp.Image, images: ImageLookup) {
    val img = images[op.imageKey] ?: return
    withTransform({ rotate(op.rotationDeg, Offset(op.cx, op.cy)) }) {
        drawImage(
            img,
            srcOffset = IntOffset.Zero,
            srcSize = IntSize(img.width, img.height),
            dstOffset = IntOffset((op.cx - op.width / 2f).roundToInt(), (op.cy - op.height / 2f).roundToInt()),
            dstSize = IntSize(op.width.roundToInt().coerceAtLeast(1), op.height.roundToInt().coerceAtLeast(1)),
            alpha = op.opacity.coerceIn(0f, 1f),
        )
    }
}

fun DrawScope.drawOp(op: DrawOp, fills: FillCache, images: ImageLookup) {
    when (op) {
        is DrawOp.Stroke -> drawStrokeOp(op)
        is DrawOp.Shape -> drawShapeOp(op)
        is DrawOp.Image -> drawImageOp(op, images)
        is DrawOp.Fill -> fills[op.id]?.let { drawPath(it, op.color.toColor(), style = Fill) }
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

/** Computes every fill region the cache is missing, in document order. */
fun FillCache.ensureAll(doc: DrawingDocument, images: ImageLookup) {
    for (layer in doc.layers) for (op in layer.ops) {
        if (op is DrawOp.Fill && !contains(op.id)) this[op.id] = computeFillRegion(doc, layer, op, this, images)
    }
}

/**
 * Renders the whole document (background, paper, visible layers with their opacity) to a bitmap,
 * optionally scaled down so its longest side is at most [maxDimension]. Each layer is rendered on
 * its own transparent bitmap first, so the eraser only removes pixels from its own layer.
 */
fun renderDocument(doc: DrawingDocument, fills: FillCache, images: ImageLookup, maxDimension: Int = 0): ImageBitmap {
    fills.ensureAll(doc, images)
    val longest = max(doc.width, doc.height)
    val s = if (maxDimension in 1 until longest) maxDimension.toFloat() / longest else 1f
    val outW = (doc.width * s).roundToInt().coerceAtLeast(1)
    val outH = (doc.height * s).roundToInt().coerceAtLeast(1)
    val layerBitmap = ImageBitmap(outW, outH)
    val layerCanvas = Canvas(layerBitmap)
    val clearPaint = Paint().apply { blendMode = BlendMode.Clear }
    return renderBitmap(outW, outH) {
        scale(s, s, pivot = Offset.Zero) { drawPaper(doc) }
        for (layer in doc.layers) {
            if (!layer.visible || layer.ops.isEmpty()) continue
            layerCanvas.drawRect(Rect(0f, 0f, outW.toFloat(), outH.toFloat()), clearPaint)
            CanvasDrawScope().draw(unitDensity, LayoutDirection.Ltr, layerCanvas, Size(outW.toFloat(), outH.toFloat())) {
                scale(s, s, pivot = Offset.Zero) { drawLayerOps(layer.ops, fills, images) }
            }
            drawImage(layerBitmap, alpha = layer.opacity.coerceIn(0f, 1f))
        }
    }
}

/** Moves and scales every operation, used when the canvas is resized. */
fun DrawOp.transformed(dx: Float, dy: Float, s: Float): DrawOp = when (this) {
    is DrawOp.Stroke -> copy(width = width * s, points = points.mapIndexed { i, v -> when (i % 3) { 0 -> v * s + dx; 1 -> v * s + dy; else -> v } })
    is DrawOp.Shape -> copy(x1 = x1 * s + dx, y1 = y1 * s + dy, x2 = x2 * s + dx, y2 = y2 * s + dy, strokeWidth = strokeWidth * s)
    is DrawOp.Fill -> copy(x = x * s + dx, y = y * s + dy)
    is DrawOp.Image -> copy(cx = cx * s + dx, cy = cy * s + dy, width = width * s, height = height * s)
}

fun DrawingDocument.resized(newWidth: Int, newHeight: Int, scaleContent: Boolean): DrawingDocument {
    val w = newWidth.coerceIn(DrawingDocument.MIN_DIMENSION, DrawingDocument.MAX_DIMENSION)
    val h = newHeight.coerceIn(DrawingDocument.MIN_DIMENSION, DrawingDocument.MAX_DIMENSION)
    val s = if (scaleContent) min(w / width.toFloat(), h / height.toFloat()) else 1f
    val dx = (w - width * s) / 2f
    val dy = (h - height * s) / 2f
    return copy(width = w, height = h, layers = layers.map { l -> l.copy(ops = l.ops.map { it.transformed(dx, dy, s) }) })
}
