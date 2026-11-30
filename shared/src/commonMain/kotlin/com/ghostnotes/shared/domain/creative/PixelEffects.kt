package com.ghostnotes.shared.domain.creative

import com.ghostnotes.shared.domain.model.EffectType
import com.ghostnotes.shared.domain.model.LayerEffect
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Raster effects for drawings (Phase 8), in pure Kotlin on non-premultiplied ARGB pixels (`0xAARRGGBB`, row-major).
 * The same code runs on Android and iOS, so an effect looks the same everywhere and is unit-tested on the JVM.
 * [scale] converts the effect's canvas-pixel distances to the bitmap being processed (renders may be scaled down).
 */
object PixelEffects {
    fun apply(pixels: IntArray, w: Int, h: Int, effects: List<LayerEffect>, scale: Float = 1f, seed: Int = 1): IntArray {
        var px = pixels
        for (e in effects) if (e.enabled) px = apply(px, w, h, e.sanitized(), scale, seed)
        return px
    }

    fun apply(px: IntArray, w: Int, h: Int, e: LayerEffect, scale: Float, seed: Int): IntArray = when (e.type) {
        EffectType.BLUR -> blur(px, w, h, (e.radius * scale).roundToInt())
        EffectType.GLOW -> glow(px, w, h, (e.radius * scale).roundToInt(), e.color, e.amount)
        EffectType.SHADOW -> shadow(px, w, h, (e.radius * scale).roundToInt(), (e.dx * scale).roundToInt(), (e.dy * scale).roundToInt(), e.color, e.amount)
        EffectType.NOISE -> noise(px, e.amount, seed)
        EffectType.PIXELATE -> pixelate(px, w, h, max(2, (e.radius * scale).roundToInt()))
        EffectType.POSTERIZE -> posterize(px, (2 + ((1f - e.amount) * 10f).roundToInt()))
        EffectType.VIGNETTE -> vignette(px, w, h, e.amount)
        EffectType.TINT -> mapRgb(px) { r, g, b -> tint(r, g, b, e.color, e.amount) }
        EffectType.GRAYSCALE -> mapRgb(px) { r, g, b -> val l = luma(r, g, b); mix(r, g, b, l, l, l, e.amount) }
        EffectType.SEPIA -> mapRgb(px) { r, g, b ->
            val sr = (0.393f * r + 0.769f * g + 0.189f * b).coerceAtMost(255f)
            val sg = (0.349f * r + 0.686f * g + 0.168f * b).coerceAtMost(255f)
            val sb = (0.272f * r + 0.534f * g + 0.131f * b).coerceAtMost(255f)
            mix(r, g, b, sr, sg, sb, e.amount)
        }
        EffectType.INVERT -> mapRgb(px) { r, g, b -> mix(r, g, b, 255f - r, 255f - g, 255f - b, e.amount) }
    }

    // ───────────── helpers

    private inline fun a(p: Int) = (p ushr 24) and 0xFF
    private inline fun r(p: Int) = (p ushr 16) and 0xFF
    private inline fun g(p: Int) = (p ushr 8) and 0xFF
    private inline fun b(p: Int) = p and 0xFF
    private fun argb(a: Int, r: Int, g: Int, b: Int) = (a.coerceIn(0, 255) shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
    private fun luma(r: Float, g: Float, b: Float) = 0.299f * r + 0.587f * g + 0.114f * b

    private fun mix(r: Float, g: Float, b: Float, tr: Float, tg: Float, tb: Float, t: Float) =
        floatArrayOf(r + (tr - r) * t, g + (tg - g) * t, b + (tb - b) * t)

    private fun tint(r: Float, g: Float, b: Float, color: Long, amount: Float): FloatArray {
        val l = luma(r, g, b) / 255f
        val cr = ((color ushr 16) and 0xFF).toFloat(); val cg = ((color ushr 8) and 0xFF).toFloat(); val cb = (color and 0xFF).toFloat()
        return mix(r, g, b, cr * l * 1.2f, cg * l * 1.2f, cb * l * 1.2f, amount)
    }

    /** Applies [f] to the colour of every visible pixel; alpha is kept. */
    inline fun mapRgb(px: IntArray, f: (Float, Float, Float) -> FloatArray): IntArray {
        val out = IntArray(px.size)
        for (i in px.indices) {
            val p = px[i]
            val al = (p ushr 24) and 0xFF
            if (al == 0) { out[i] = 0; continue }
            val c = f(((p ushr 16) and 0xFF).toFloat(), ((p ushr 8) and 0xFF).toFloat(), (p and 0xFF).toFloat())
            out[i] = (al shl 24) or (c[0].roundToInt().coerceIn(0, 255) shl 16) or (c[1].roundToInt().coerceIn(0, 255) shl 8) or c[2].roundToInt().coerceIn(0, 255)
        }
        return out
    }

    /**
     * Gaussian-like blur: three box-blur passes in each direction on premultiplied channels, so transparent
     * pixels do not darken the edges.
     */
    fun blur(px: IntArray, w: Int, h: Int, radius: Int): IntArray {
        if (radius <= 0 || w == 0 || h == 0) return px.copyOf()
        val n = w * h
        val ca = FloatArray(n); val cr = FloatArray(n); val cg = FloatArray(n); val cb = FloatArray(n)
        for (i in 0 until n) {
            val p = px[i]; val al = a(p) / 255f
            ca[i] = al * 255f; cr[i] = r(p) * al; cg[i] = g(p) * al; cb[i] = b(p) * al
        }
        val box = max(1, (radius / 1.7f).roundToInt())
        repeat(3) { for (ch in arrayOf(ca, cr, cg, cb)) { boxH(ch, w, h, box); boxV(ch, w, h, box) } }
        val out = IntArray(n)
        for (i in 0 until n) {
            val al = ca[i]
            if (al < 0.5f) { out[i] = 0; continue }
            // Un-premultiply: channel × 255 / alpha.
            out[i] = argb(al.roundToInt(), (cr[i] / al * 255f).roundToInt(), (cg[i] / al * 255f).roundToInt(), (cb[i] / al * 255f).roundToInt())
        }
        return out
    }

    private fun boxH(c: FloatArray, w: Int, h: Int, r: Int) {
        val row = FloatArray(w)
        val win = 2 * r + 1
        for (y in 0 until h) {
            val o = y * w
            var sum = 0f
            for (k in -r..r) sum += c[o + k.coerceIn(0, w - 1)]
            for (x in 0 until w) {
                row[x] = sum / win
                sum += c[o + (x + r + 1).coerceAtMost(w - 1)] - c[o + (x - r).coerceAtLeast(0)]
            }
            row.copyInto(c, o)
        }
    }

    private fun boxV(c: FloatArray, w: Int, h: Int, r: Int) {
        val col = FloatArray(h)
        val win = 2 * r + 1
        for (x in 0 until w) {
            var sum = 0f
            for (k in -r..r) sum += c[k.coerceIn(0, h - 1) * w + x]
            for (y in 0 until h) {
                col[y] = sum / win
                sum += c[(y + r + 1).coerceAtMost(h - 1) * w + x] - c[(y - r).coerceAtLeast(0) * w + x]
            }
            for (y in 0 until h) c[y * w + x] = col[y]
        }
    }

    /** The layer's shape (alpha), blurred, shifted and tinted: used by glow and shadow. */
    private fun halo(px: IntArray, w: Int, h: Int, radius: Int, dx: Int, dy: Int, color: Long, amount: Float): IntArray {
        val rgb = (color and 0xFFFFFF).toInt()
        val mask = IntArray(px.size)
        for (y in 0 until h) for (x in 0 until w) {
            val sx = x - dx; val sy = y - dy
            if (sx !in 0 until w || sy !in 0 until h) continue
            mask[y * w + x] = (a(px[sy * w + sx]) shl 24) or rgb
        }
        val blurred = blur(mask, w, h, radius)
        for (i in blurred.indices) blurred[i] = ((a(blurred[i]) * amount).roundToInt().coerceIn(0, 255) shl 24) or rgb
        return blurred
    }

    fun glow(px: IntArray, w: Int, h: Int, radius: Int, color: Long, amount: Float): IntArray =
        over(px, halo(px, w, h, max(1, radius), 0, 0, color, (amount * 1.6f).coerceAtMost(1f)))

    fun shadow(px: IntArray, w: Int, h: Int, radius: Int, dx: Int, dy: Int, color: Long, amount: Float): IntArray =
        over(px, halo(px, w, h, radius, dx, dy, color, amount))

    /** Source-over: [top] over [bottom], non-premultiplied. */
    fun over(top: IntArray, bottom: IntArray): IntArray {
        val out = IntArray(top.size)
        for (i in top.indices) {
            val t = top[i]; val b0 = bottom[i]
            val ta = a(t) / 255f; val ba = a(b0) / 255f
            val oa = ta + ba * (1f - ta)
            if (oa <= 0f) { out[i] = 0; continue }
            fun ch(tc: Int, bc: Int) = ((tc * ta + bc * ba * (1f - ta)) / oa).roundToInt()
            out[i] = argb((oa * 255f).roundToInt(), ch(r(t), r(b0)), ch(g(t), g(b0)), ch(b(t), b(b0)))
        }
        return out
    }

    /** Grain: a deterministic random brightness change of up to ±64 × [amount] on visible pixels. */
    fun noise(px: IntArray, amount: Float, seed: Int): IntArray {
        val rnd = Random(seed)
        val out = IntArray(px.size)
        for (i in px.indices) {
            val p = px[i]
            if (a(p) == 0) { rnd.nextFloat(); continue }
            val d = ((rnd.nextFloat() * 2f - 1f) * 64f * amount).roundToInt()
            out[i] = argb(a(p), r(p) + d, g(p) + d, b(p) + d)
        }
        return out
    }

    fun pixelate(px: IntArray, w: Int, h: Int, block: Int): IntArray {
        val out = IntArray(px.size)
        var by = 0
        while (by < h) {
            var bx = 0
            while (bx < w) {
                var sa = 0L; var sr = 0L; var sg = 0L; var sb = 0L; var count = 0
                val ey = min(h, by + block); val ex = min(w, bx + block)
                for (y in by until ey) for (x in bx until ex) {
                    val p = px[y * w + x]; val al = a(p)
                    sa += al; sr += r(p).toLong() * al; sg += g(p).toLong() * al; sb += b(p).toLong() * al; count++
                }
                val avgA = (sa / count).toInt()
                val c = if (sa == 0L) 0 else argb(avgA, (sr / sa).toInt(), (sg / sa).toInt(), (sb / sa).toInt())
                for (y in by until ey) for (x in bx until ex) out[y * w + x] = c
                bx += block
            }
            by += block
        }
        return out
    }

    fun posterize(px: IntArray, levels: Int): IntArray {
        val l = levels.coerceIn(2, 32) - 1
        return mapRgb(px) { r, g, b -> floatArrayOf((r / 255f * l).roundToInt() * 255f / l, (g / 255f * l).roundToInt() * 255f / l, (b / 255f * l).roundToInt() * 255f / l) }
    }

    fun vignette(px: IntArray, w: Int, h: Int, amount: Float): IntArray {
        val out = IntArray(px.size)
        val cx = (w - 1) / 2f; val cy = (h - 1) / 2f
        val maxD = sqrt(cx * cx + cy * cy).coerceAtLeast(1f)
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            val p = px[i]
            if (a(p) == 0) continue
            val d = sqrt((x - cx) * (x - cx) + (y - cy) * (y - cy)) / maxD
            val k = 1f - amount * (d * d).coerceIn(0f, 1f)
            out[i] = argb(a(p), (r(p) * k).roundToInt(), (g(p) * k).roundToInt(), (b(p) * k).roundToInt())
        }
        return out
    }
}
