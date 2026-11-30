package com.ghostnotes.shared.domain.creative

import com.ghostnotes.shared.domain.model.BrushKind
import com.ghostnotes.shared.domain.model.BrushTip
import com.ghostnotes.shared.domain.model.CustomBrush
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/** One dab of paint: where, how big, turned how far, how opaque, and its hue shift (−0.5..0.5 of the wheel). */
data class Stamp(val x: Float, val y: Float, val size: Float, val angleDeg: Float, val alpha: Float, val hueShift: Float)

/**
 * The stamp engine behind the Phase 8 brushes and the user's own brushes. Deterministic: the same stroke (same
 * seed) always produces the same stamps, so a saved drawing looks the same every time and on every device.
 */
object BrushEngine {
    /** Stamp-engine parameters of the built-in Phase 8 brushes. */
    fun preset(kind: BrushKind): CustomBrush? = when (kind) {
        BrushKind.WATERCOLOR -> CustomBrush(tip = BrushTip.SOFT, spacing = 0.12f, sizeJitter = 0.25f, opacityJitter = 0.4f, scatter = 0.08f, pressureSize = 0.6f, flow = 0.09f, hueJitter = 0.02f)
        BrushKind.CHARCOAL -> CustomBrush(tip = BrushTip.SQUARE, spacing = 0.08f, sizeJitter = 0.5f, opacityJitter = 0.6f, scatter = 0.35f, angleJitter = 1f, pressureSize = 0.7f, flow = 0.35f, roundness = 0.5f)
        BrushKind.CRAYON -> CustomBrush(tip = BrushTip.ROUND, spacing = 0.06f, sizeJitter = 0.6f, opacityJitter = 0.7f, scatter = 0.45f, pressureSize = 0.3f, flow = 0.45f, roundness = 0.6f, angleJitter = 1f)
        BrushKind.DOTTED -> CustomBrush(tip = BrushTip.ROUND, spacing = 2.2f, pressureSize = 0.2f, flow = 1f)
        BrushKind.RIBBON -> CustomBrush(tip = BrushTip.FLAT, spacing = 0.05f, angleDeg = 90f, followStroke = true, taper = 0.25f, pressureSize = 0.4f, flow = 0.9f, roundness = 0.18f)
        BrushKind.SPARKLE -> CustomBrush(tip = BrushTip.SPARK, spacing = 0.9f, sizeJitter = 0.7f, opacityJitter = 0.5f, scatter = 1.6f, angleJitter = 1f, pressureSize = 0.2f, flow = 0.95f, hueJitter = 0.08f, glow = true)
        else -> null
    }

    fun isStampBrush(kind: BrushKind) = kind == BrushKind.CUSTOM || preset(kind) != null

    /**
     * Stamps along a stroke. [points] are `x, y, pressure` triples, [width] the brush size in pixels. At most
     * [maxStamps] are produced (very long strokes space their stamps out instead of growing without bound).
     */
    fun stamps(points: List<Float>, brush: CustomBrush, width: Float, seed: Int, maxStamps: Int = 6_000): List<Stamp> {
        val b = brush.sanitized()
        val n = points.size / 3
        if (n == 0 || width <= 0f) return emptyList()
        val rnd = Random(seed)
        // Cumulative length, to place stamps evenly and know where the ends (taper) are.
        val cum = FloatArray(n)
        for (i in 1 until n) cum[i] = cum[i - 1] + hypot(points[i * 3] - points[(i - 1) * 3], points[i * 3 + 1] - points[(i - 1) * 3 + 1])
        val total = cum[n - 1]
        var step = max(0.5f, b.spacing * width)
        if (total / step > maxStamps) step = total / maxStamps
        val out = ArrayList<Stamp>(min(maxStamps, (total / step).toInt() + 2))
        var d = 0f
        var seg = 0
        while (true) {
            while (seg < n - 2 && cum[seg + 1] < d) seg++
            val (x, y, p, dir) = if (n == 1) listOf(points[0], points[1], points[2], 0f) else {
                val a = seg; val c = seg + 1
                val len = (cum[c] - cum[a]).takeIf { it > 0f } ?: 1f
                val t = ((d - cum[a]) / len).coerceIn(0f, 1f)
                listOf(
                    points[a * 3] + (points[c * 3] - points[a * 3]) * t,
                    points[a * 3 + 1] + (points[c * 3 + 1] - points[a * 3 + 1]) * t,
                    points[a * 3 + 2] + (points[c * 3 + 2] - points[a * 3 + 2]) * t,
                    atan2(points[c * 3 + 1] - points[a * 3 + 1], points[c * 3] - points[a * 3]),
                )
            }
            val pressure = (if (p.isNaN()) 1f else p).coerceIn(0.05f, 1f)
            val along = if (total > 0f) d / total else 0.5f
            val taper = if (b.taper > 0f) min(1f, min(along, 1f - along) / b.taper).coerceAtLeast(0.08f) else 1f
            val size = width * (1f - b.pressureSize + b.pressureSize * pressure) * taper * (1f - b.sizeJitter * rnd.nextFloat())
            val sideways = (rnd.nextFloat() * 2f - 1f) * b.scatter * width
            val sx = x - sin(dir) * sideways
            val sy = y + cos(dir) * sideways
            val angle = b.angleDeg + (if (b.followStroke) dir * 180f / PI.toFloat() else 0f) + (rnd.nextFloat() * 2f - 1f) * 180f * b.angleJitter
            val alpha = (b.flow * (1f - b.opacityJitter * rnd.nextFloat())).coerceIn(0f, 1f)
            val hue = (rnd.nextFloat() - 0.5f) * b.hueJitter
            if (size > 0.2f) out += Stamp(sx, sy, size, angle, alpha, hue)
            d += step
            if (d > total || out.size >= maxStamps) break
        }
        return out
    }

    /** Shifts the hue of an ARGB colour by [shift] of the colour wheel (−0.5..0.5). */
    fun shiftHue(argb: Long, shift: Float): Long {
        if (shift == 0f) return argb
        val a = (argb ushr 24) and 0xFF
        val r = ((argb ushr 16) and 0xFF) / 255f
        val g = ((argb ushr 8) and 0xFF) / 255f
        val bl = (argb and 0xFF) / 255f
        val mx = max(r, max(g, bl)); val mn = min(r, min(g, bl))
        val delta = mx - mn
        var h = when {
            delta == 0f -> 0f
            mx == r -> ((g - bl) / delta).mod(6f)
            mx == g -> (bl - r) / delta + 2f
            else -> (r - g) / delta + 4f
        } / 6f
        val s = if (mx == 0f) 0f else delta / mx
        h = (h + shift).mod(1f)
        val c = mx * s
        val hh = h * 6f
        val xx = c * (1f - kotlin.math.abs(hh.mod(2f) - 1f))
        val (r1, g1, b1) = when (hh.toInt()) {
            0 -> Triple(c, xx, 0f); 1 -> Triple(xx, c, 0f); 2 -> Triple(0f, c, xx)
            3 -> Triple(0f, xx, c); 4 -> Triple(xx, 0f, c); else -> Triple(c, 0f, xx)
        }
        val m = mx - c
        fun ch(v: Float) = ((v + m) * 255f + 0.5f).toInt().coerceIn(0, 255).toLong()
        return (a shl 24) or (ch(r1) shl 16) or (ch(g1) shl 8) or ch(b1)
    }
}

/** Polygons for selections: `x, y` pairs in canvas pixels. */
object SelectionGeometry {
    fun rect(x1: Float, y1: Float, x2: Float, y2: Float): List<Float> {
        val l = min(x1, x2); val r = max(x1, x2); val t = min(y1, y2); val b = max(y1, y2)
        return listOf(l, t, r, t, r, b, l, b)
    }

    /** Bounding box (left, top, right, bottom), or null for fewer than 3 points. */
    fun bounds(poly: List<Float>): FloatArray? {
        if (poly.size < 6) return null
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
        for (i in poly.indices step 2) { l = min(l, poly[i]); r = max(r, poly[i]); t = min(t, poly[i + 1]); b = max(b, poly[i + 1]) }
        return floatArrayOf(l, t, r, b)
    }

    fun area(poly: List<Float>): Float {
        var a = 0f
        val n = poly.size / 2
        for (i in 0 until n) { val j = (i + 1) % n; a += poly[i * 2] * poly[j * 2 + 1] - poly[j * 2] * poly[i * 2 + 1] }
        return kotlin.math.abs(a) / 2f
    }

    /** Even-odd point-in-polygon test. */
    fun contains(poly: List<Float>, x: Float, y: Float): Boolean {
        val n = poly.size / 2
        var inside = false
        var j = n - 1
        for (i in 0 until n) {
            val xi = poly[i * 2]; val yi = poly[i * 2 + 1]; val xj = poly[j * 2]; val yj = poly[j * 2 + 1]
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) inside = !inside
            j = i
        }
        return inside
    }

    /** Drops points closer than [minDistance] to the previous kept point (lasso input is dense). */
    fun simplify(poly: List<Float>, minDistance: Float): List<Float> {
        if (poly.size < 6) return poly
        val out = ArrayList<Float>(poly.size)
        out += poly[0]; out += poly[1]
        for (i in 2 until poly.size step 2) {
            if (hypot(poly[i] - out[out.size - 2], poly[i + 1] - out[out.size - 1]) >= minDistance) { out += poly[i]; out += poly[i + 1] }
        }
        return out
    }

    /** A usable selection has an area of at least [minArea] square pixels. */
    fun isUsable(poly: List<Float>, minArea: Float = 16f) = poly.size >= 6 && area(poly) >= minArea

    /** The polygon moved, scaled and rotated like a [com.ghostnotes.shared.domain.model.DrawOp.Lift] moves its pixels (around the bounds' centre). */
    fun transformed(poly: List<Float>, dx: Float, dy: Float, scale: Float, rotationDeg: Float, flipX: Boolean): List<Float> {
        val bb = bounds(poly) ?: return poly
        val cx = (bb[0] + bb[2]) / 2f; val cy = (bb[1] + bb[3]) / 2f
        val a = rotationDeg * PI.toFloat() / 180f
        val c = cos(a); val s = sin(a)
        val out = ArrayList<Float>(poly.size)
        for (i in poly.indices step 2) {
            var x = (poly[i] - cx) * scale * (if (flipX) -1f else 1f)
            val y = (poly[i + 1] - cy) * scale
            val rx = x * c - y * s; val ry = x * s + y * c
            x = rx
            out += x + cx + dx; out += ry + cy + dy
        }
        return out
    }
}
