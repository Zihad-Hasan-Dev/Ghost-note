package com.ghostnotes.ui.render

import com.ghostnotes.shared.domain.creative.BrushEngine
import com.ghostnotes.shared.domain.model.BrushKind
import com.ghostnotes.shared.domain.model.DrawOp
import com.ghostnotes.shared.domain.model.DrawingDocument
import com.ghostnotes.shared.domain.model.DrawingLayer
import com.ghostnotes.shared.domain.model.LayerBlend
import com.ghostnotes.shared.domain.model.PaperStyle
import com.ghostnotes.shared.domain.model.ShapeKind
import com.ghostnotes.ui.platform.ImageCodec
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * SVG export (Phase 8). Layers made only of pen-like strokes and shapes are written as real vectors (paths you
 * can scale and edit in a vector program); a layer that needs pixels (fills, erasers, selections, images,
 * textured or stamp brushes, effects, clipping) is embedded as a PNG of that layer, so the file always looks like
 * the drawing. Blend modes become CSS `mix-blend-mode`.
 */
object DrawingSvg {
    private val vectorBrushes = setOf(BrushKind.PEN, BrushKind.MARKER, BrushKind.HIGHLIGHTER, BrushKind.NEON)

    /** Whether [layer] can be written as vectors. */
    fun isVector(layer: DrawingLayer): Boolean = layer.effects.none { it.enabled } && !layer.clipToBelow && layer.ops.all { op ->
        when (op) {
            is DrawOp.Stroke -> op.brush in vectorBrushes && !BrushEngine.isStampBrush(op.brush)
            is DrawOp.Shape -> true
            else -> false
        }
    }

    @OptIn(ExperimentalEncodingApi::class)
    fun export(doc: DrawingDocument, fills: FillCache, images: ImageLookup, transparent: Boolean, onlyLayerId: String?, scale: Float = 1f): String {
        val w = (doc.width * scale).roundToInt(); val h = (doc.height * scale).roundToInt()
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8"?>""").append('\n')
        sb.append("""<svg xmlns="http://www.w3.org/2000/svg" width="$w" height="$h" viewBox="0 0 ${doc.width} ${doc.height}">""").append('\n')
        sb.append("<title>Ghost Notes drawing</title>\n")
        if (!transparent && onlyLayerId == null) {
            val bgAlpha = ((doc.background ushr 24) and 0xFF) / 255f
            if (bgAlpha > 0f) sb.append("""<rect width="${doc.width}" height="${doc.height}" fill="${hex(doc.background)}" fill-opacity="${f(bgAlpha)}"/>""").append('\n')
            if (doc.paper != PaperStyle.NONE) sb.append(embedded(renderBitmap(doc.width, doc.height) { drawPaper(doc.copy(background = 0)) }, doc.width, doc.height)).append('\n')
        }
        for (layer in doc.layers) {
            if (onlyLayerId != null && layer.id != onlyLayerId) continue
            if (!layer.visible) continue
            val style = buildString {
                append("opacity:${f(layer.opacity)}")
                if (layer.blend != LayerBlend.NORMAL) append(";mix-blend-mode:${cssBlend(layer.blend)}")
            }
            sb.append("""<g id="${xml(layer.name)}" style="$style">""").append('\n')
            if (isVector(layer)) {
                for (op in layer.ops) when (op) {
                    is DrawOp.Stroke -> sb.append(stroke(op)).append('\n')
                    is DrawOp.Shape -> sb.append(shape(op)).append('\n')
                    else -> Unit
                }
            } else {
                // Exactly as rendered: this one layer, with its effects and clipping, at full size.
                val clipped = if (layer.clipToBelow && onlyLayerId == null) {
                    val i = doc.layers.indexOf(layer)
                    val baseIndex = (i - 1 downTo 0).firstOrNull { !doc.layers[it].clipToBelow }
                    if (baseIndex == null) null else doc.copy(layers = listOf(doc.layers[baseIndex].copy(opacity = 0.0001f, blend = LayerBlend.NORMAL), layer), effects = emptyList())
                } else null
                val bmp = if (clipped != null) renderDocument(clipped, fills, images, background = false)
                else renderDocument(doc.copy(effects = emptyList()), fills, images, onlyLayerId = layer.id, background = false)
                sb.append(embedded(bmp, doc.width, doc.height)).append('\n')
            }
            sb.append("</g>\n")
        }
        if (doc.effects.any { it.enabled } && onlyLayerId == null) {
            sb.append("<!-- Canvas effects are pixel effects: export as PNG, JPEG or WebP to include them. -->\n")
        }
        sb.append("</svg>\n")
        return sb.toString()
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun embedded(bmp: androidx.compose.ui.graphics.ImageBitmap, w: Int, h: Int): String =
        """<image width="$w" height="$h" href="data:image/png;base64,${Base64.encode(ImageCodec.encodePng(bmp))}"/>"""

    private fun pathData(points: List<Float>): String {
        val n = points.size / 3
        if (n == 0) return ""
        val sb = StringBuilder("M${f(points[0])} ${f(points[1])}")
        if (n == 1) return sb.append(" l0.01 0").toString()
        for (i in 1 until n) {
            val px = points[(i - 1) * 3]; val py = points[(i - 1) * 3 + 1]
            val x = points[i * 3]; val y = points[i * 3 + 1]
            sb.append(" Q${f(px)} ${f(py)} ${f((px + x) / 2f)} ${f((py + y) / 2f)}")
        }
        sb.append(" L${f(points[(n - 1) * 3])} ${f(points[(n - 1) * 3 + 1])}")
        return sb.toString()
    }

    private fun stroke(op: DrawOp.Stroke): String {
        val d = pathData(op.points)
        val c = hex(op.color)
        val a = op.opacity.coerceIn(0f, 1f) * ((op.color ushr 24) and 0xFF) / 255f
        return when (op.brush) {
            BrushKind.MARKER -> """<path d="$d" fill="none" stroke="$c" stroke-opacity="${f(a * 0.85f)}" stroke-width="${f(op.width * 1.8f)}" stroke-linecap="square" stroke-linejoin="round"/>"""
            BrushKind.HIGHLIGHTER -> """<path d="$d" fill="none" stroke="$c" stroke-opacity="${f(a * 0.38f)}" stroke-width="${f(op.width * 3f)}" stroke-linecap="butt" stroke-linejoin="round"/>"""
            BrushKind.NEON -> """<path d="$d" fill="none" stroke="$c" stroke-opacity="${f(a * 0.12f)}" stroke-width="${f(op.width * 4f)}" stroke-linecap="round" stroke-linejoin="round"/>""" +
                """<path d="$d" fill="none" stroke="$c" stroke-opacity="${f(a * 0.28f)}" stroke-width="${f(op.width * 2.2f)}" stroke-linecap="round" stroke-linejoin="round"/>""" +
                """<path d="$d" fill="none" stroke="${hex(lighten(op.color))}" stroke-opacity="${f(a)}" stroke-width="${f(op.width * 0.7f)}" stroke-linecap="round" stroke-linejoin="round"/>"""
            else -> """<path d="$d" fill="none" stroke="$c" stroke-opacity="${f(a)}" stroke-width="${f(op.width)}" stroke-linecap="round" stroke-linejoin="round"/>"""
        }
    }

    private fun shape(op: DrawOp.Shape): String {
        val l = min(op.x1, op.x2); val r = max(op.x1, op.x2); val t = min(op.y1, op.y2); val b = max(op.y1, op.y2)
        val fill = op.fillColor?.let { """fill="${hex(it)}" fill-opacity="${f(((it ushr 24) and 0xFF) / 255f)}"""" } ?: """fill="none""""
        val stroke = if (op.strokeWidth > 0f) """stroke="${hex(op.color)}" stroke-opacity="${f(((op.color ushr 24) and 0xFF) / 255f)}" stroke-width="${f(op.strokeWidth)}" stroke-linecap="round" stroke-linejoin="round"""" else """stroke="none""""
        return when (op.shape) {
            ShapeKind.LINE -> """<line x1="${f(op.x1)}" y1="${f(op.y1)}" x2="${f(op.x2)}" y2="${f(op.y2)}" $stroke/>"""
            ShapeKind.ARROW -> {
                val ang = atan2(op.y2 - op.y1, op.x2 - op.x1)
                val head = max(14f, op.strokeWidth * 4f)
                val h1x = op.x2 - head * cos(ang - 0.5f); val h1y = op.y2 - head * sin(ang - 0.5f)
                val h2x = op.x2 - head * cos(ang + 0.5f); val h2y = op.y2 - head * sin(ang + 0.5f)
                """<line x1="${f(op.x1)}" y1="${f(op.y1)}" x2="${f(op.x2)}" y2="${f(op.y2)}" $stroke/>""" +
                    """<path d="M${f(op.x2)} ${f(op.y2)} L${f(h1x)} ${f(h1y)} L${f(h2x)} ${f(h2y)} Z" fill="${hex(op.color)}"/>"""
            }
            ShapeKind.RECTANGLE -> """<rect x="${f(l)}" y="${f(t)}" width="${f(r - l)}" height="${f(b - t)}" $fill $stroke/>"""
            ShapeKind.ELLIPSE -> """<ellipse cx="${f((l + r) / 2)}" cy="${f((t + b) / 2)}" rx="${f((r - l) / 2)}" ry="${f((b - t) / 2)}" $fill $stroke/>"""
            ShapeKind.TRIANGLE -> """<path d="M${f((l + r) / 2)} ${f(t)} L${f(r)} ${f(b)} L${f(l)} ${f(b)} Z" $fill $stroke/>"""
            ShapeKind.STAR -> {
                val cx = (l + r) / 2f; val cy = (t + b) / 2f; val rx = (r - l) / 2f; val ry = (b - t) / 2f
                val pts = (0 until 10).map { i ->
                    val ang = -kotlin.math.PI / 2 + i * kotlin.math.PI / 5
                    val k = if (i % 2 == 0) 1f else 0.42f
                    "${f(cx + (rx * k * cos(ang)).toFloat())} ${f(cy + (ry * k * sin(ang)).toFloat())}"
                }
                val d = "M" + pts.joinToString(" L") + " Z"
                """<path d="$d" $fill $stroke/>"""
            }
        }
    }

    private fun cssBlend(b: LayerBlend) = when (b) {
        LayerBlend.NORMAL -> "normal"; LayerBlend.MULTIPLY -> "multiply"; LayerBlend.SCREEN -> "screen"; LayerBlend.OVERLAY -> "overlay"
        LayerBlend.DARKEN -> "darken"; LayerBlend.LIGHTEN -> "lighten"; LayerBlend.ADD -> "plus-lighter"; LayerBlend.DIFFERENCE -> "difference"
        LayerBlend.COLOR_DODGE -> "color-dodge"; LayerBlend.COLOR_BURN -> "color-burn"; LayerBlend.SOFT_LIGHT -> "soft-light"; LayerBlend.HARD_LIGHT -> "hard-light"
    }

    private fun lighten(argb: Long): Long {
        fun ch(v: Long) = (v + (255 - v) * 65 / 100)
        val r = ch((argb ushr 16) and 0xFF); val g = ch((argb ushr 8) and 0xFF); val b = ch(argb and 0xFF)
        return (0xFFL shl 24) or (r shl 16) or (g shl 8) or b
    }

    fun hex(argb: Long): String = "#" + (argb and 0xFFFFFF).toString(16).padStart(6, '0')
    private fun f(v: Float): String {
        val r = (v * 100f).roundToInt() / 100f
        return if (r == r.toInt().toFloat()) r.toInt().toString() else r.toString()
    }
    private fun xml(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}
