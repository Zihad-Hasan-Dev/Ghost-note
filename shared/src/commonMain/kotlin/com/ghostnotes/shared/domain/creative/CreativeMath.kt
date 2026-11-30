package com.ghostnotes.shared.domain.creative

import com.ghostnotes.shared.domain.model.PrimitiveShape
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * Scanline flood fill over ARGB pixels. Returns the filled region as horizontal runs, flattened as
 * `y, xStart, xEndInclusive` triples, so the caller can draw it with any graphics API.
 *
 * A pixel joins the region when every channel (A, R, G, B) is within [tolerance] of the seed pixel.
 */
object FloodFill {
    fun spans(pixels: IntArray, width: Int, height: Int, seedX: Int, seedY: Int, tolerance: Int): IntArray {
        require(pixels.size >= width * height) { "pixel buffer too small" }
        if (seedX !in 0 until width || seedY !in 0 until height) return IntArray(0)
        val target = pixels[seedY * width + seedX]
        val tol = tolerance.coerceIn(0, 255)
        val visited = BooleanArray(width * height)
        val out = ArrayList<Int>()

        fun matches(i: Int): Boolean {
            if (visited[i]) return false
            val p = pixels[i]
            return abs(((p ushr 24) and 0xFF) - ((target ushr 24) and 0xFF)) <= tol &&
                abs(((p ushr 16) and 0xFF) - ((target ushr 16) and 0xFF)) <= tol &&
                abs(((p ushr 8) and 0xFF) - ((target ushr 8) and 0xFF)) <= tol &&
                abs((p and 0xFF) - (target and 0xFF)) <= tol
        }

        val stack = ArrayDeque<Long>()
        stack.addLast(pack(seedX, seedY))
        while (stack.isNotEmpty()) {
            val packed = stack.removeLast()
            val x0 = (packed shr 32).toInt()
            val y = packed.toInt()
            val row = y * width
            if (!matches(row + x0)) continue
            var left = x0
            while (left > 0 && matches(row + left - 1)) left--
            var right = x0
            while (right < width - 1 && matches(row + right + 1)) right++
            for (x in left..right) visited[row + x] = true
            out += y; out += left; out += right
            for (ny in intArrayOf(y - 1, y + 1)) {
                if (ny !in 0 until height) continue
                val nrow = ny * width
                var x = left
                while (x <= right) {
                    if (matches(nrow + x)) {
                        stack.addLast(pack(x, ny))
                        // Skip the rest of this run; it will be expanded from the seed just pushed.
                        while (x <= right && !visited[nrow + x] && matches(nrow + x)) x++
                    } else {
                        x++
                    }
                }
            }
        }
        return out.toIntArray()
    }

    private fun pack(x: Int, y: Int): Long = (x.toLong() shl 32) or (y.toLong() and 0xFFFFFFFFL)
}

/** Waveform helpers for audio objects. */
object Waveform {
    /** Reduces level samples (0..1) to [bars] peaks and scales so the loudest peak is 1. */
    fun downsample(samples: List<Float>, bars: Int): List<Float> {
        if (samples.isEmpty() || bars <= 0) return emptyList()
        val n = minOf(bars, samples.size)
        val out = FloatArray(n)
        for (i in 0 until n) {
            val from = (i.toLong() * samples.size / n).toInt()
            val to = max(from + 1, ((i + 1).toLong() * samples.size / n).toInt())
            var peak = 0f
            for (j in from until to) peak = max(peak, samples[j].coerceIn(0f, 1f))
            out[i] = peak
        }
        val maxPeak = out.max()
        return if (maxPeak <= 0f) out.toList() else out.map { (it / maxPeak).coerceIn(0f, 1f) }
    }

    /** The part of [waveform] (covering [durationMs]) between [startMs] and [endMs]. */
    fun slice(waveform: List<Float>, durationMs: Long, startMs: Long, endMs: Long): List<Float> {
        if (waveform.isEmpty() || durationMs <= 0) return emptyList()
        val from = ((startMs.coerceIn(0, durationMs).toDouble() / durationMs) * waveform.size).toInt()
        val to = ((endMs.coerceIn(0, durationMs).toDouble() / durationMs) * waveform.size).toInt().coerceAtLeast(from + 1)
        return waveform.subList(from.coerceAtMost(waveform.size - 1), to.coerceAtMost(waveform.size))
    }

    /** Formats milliseconds as m:ss.t (e.g. 1:05.3). */
    fun formatDuration(ms: Long): String {
        val clamped = ms.coerceAtLeast(0)
        val totalTenths = clamped / 100
        val minutes = totalTenths / 600
        val seconds = (totalTenths / 10) % 60
        val tenths = totalTenths % 10
        return "$minutes:${seconds.toString().padStart(2, '0')}.$tenths"
    }
}

/** A triangle mesh. Vertices are `x, y, z` triples; triangles index into them, counter-clockwise. */
class Mesh(val vertices: FloatArray, val triangles: IntArray) {
    val vertexCount: Int get() = vertices.size / 3
    val triangleCount: Int get() = triangles.size / 3
}

/**
 * Procedural meshes for the built-in 3D objects, centred on the origin and fitting in a unit cube
 * (−0.5..0.5). The same meshes are used for the studio preview now and the AR renderer later.
 */
object PrimitiveMeshes {
    fun build(shape: PrimitiveShape, segments: Int = 24): Mesh {
        val seg = segments.coerceIn(6, 64)
        return when (shape) {
            PrimitiveShape.CUBE -> cube()
            PrimitiveShape.SPHERE -> sphere(seg, seg / 2)
            PrimitiveShape.PYRAMID -> cone(4, apexY = 0.5f, baseY = -0.5f, radius = 0.7071f) // square base reaching ±0.5
            PrimitiveShape.CYLINDER -> cylinder(seg)
            PrimitiveShape.CONE -> cone(seg, apexY = 0.5f, baseY = -0.5f, radius = 0.5f)
            PrimitiveShape.TORUS -> torus(seg, seg / 2)
            PrimitiveShape.CRYSTAL -> crystal()
            PrimitiveShape.CAPSULE -> capsule(seg)
        }
    }

    private class Builder {
        val v = ArrayList<Float>()
        val t = ArrayList<Int>()
        fun vertex(x: Float, y: Float, z: Float): Int { v += x; v += y; v += z; return v.size / 3 - 1 }
        fun tri(a: Int, b: Int, c: Int) { t += a; t += b; t += c }
        fun quad(a: Int, b: Int, c: Int, d: Int) { tri(a, b, c); tri(a, c, d) }
        fun build() = Mesh(v.toFloatArray(), t.toIntArray())
    }

    private fun cube(): Mesh = Builder().apply {
        val h = 0.5f
        // Each face has its own vertices so faces shade flat.
        val faces = listOf(
            listOf(floatArrayOf(-h, -h, h), floatArrayOf(h, -h, h), floatArrayOf(h, h, h), floatArrayOf(-h, h, h)),
            listOf(floatArrayOf(h, -h, -h), floatArrayOf(-h, -h, -h), floatArrayOf(-h, h, -h), floatArrayOf(h, h, -h)),
            listOf(floatArrayOf(-h, -h, -h), floatArrayOf(-h, -h, h), floatArrayOf(-h, h, h), floatArrayOf(-h, h, -h)),
            listOf(floatArrayOf(h, -h, h), floatArrayOf(h, -h, -h), floatArrayOf(h, h, -h), floatArrayOf(h, h, h)),
            listOf(floatArrayOf(-h, h, h), floatArrayOf(h, h, h), floatArrayOf(h, h, -h), floatArrayOf(-h, h, -h)),
            listOf(floatArrayOf(-h, -h, -h), floatArrayOf(h, -h, -h), floatArrayOf(h, -h, h), floatArrayOf(-h, -h, h)),
        )
        for (f in faces) {
            val ids = f.map { vertex(it[0], it[1], it[2]) }
            quad(ids[0], ids[1], ids[2], ids[3])
        }
    }.build()

    private fun sphere(lon: Int, lat: Int): Mesh = Builder().apply {
        val r = 0.5f
        val grid = Array(lat + 1) { i ->
            val phi = PI * i / lat
            IntArray(lon + 1) { j ->
                val theta = 2 * PI * j / lon
                vertex((r * sin(phi) * cos(theta)).toFloat(), (r * cos(phi)).toFloat(), (r * sin(phi) * sin(theta)).toFloat())
            }
        }
        for (i in 0 until lat) for (j in 0 until lon) {
            val a = grid[i][j]; val b = grid[i + 1][j]; val c = grid[i + 1][j + 1]; val d = grid[i][j + 1]
            if (i != 0) tri(a, b, d)
            if (i != lat - 1) tri(b, c, d)
        }
    }.build()

    private fun cylinder(seg: Int): Mesh = Builder().apply {
        val r = 0.5f
        val top = vertex(0f, 0.5f, 0f)
        val bottom = vertex(0f, -0.5f, 0f)
        val ring = (0..seg).map { j ->
            val a = 2 * PI * j / seg
            val x = (r * cos(a)).toFloat(); val z = (r * sin(a)).toFloat()
            vertex(x, 0.5f, z) to vertex(x, -0.5f, z)
        }
        for (j in 0 until seg) {
            val (t0, b0) = ring[j]; val (t1, b1) = ring[j + 1]
            quad(t0, b0, b1, t1)
            tri(top, t0, t1)
            tri(bottom, b1, b0)
        }
    }.build()

    private fun cone(seg: Int, apexY: Float, baseY: Float, radius: Float): Mesh = Builder().apply {
        val apex = vertex(0f, apexY, 0f)
        val base = vertex(0f, baseY, 0f)
        val ring = (0..seg).map { j ->
            val a = 2 * PI * j / seg + PI / seg
            vertex((radius * cos(a)).toFloat(), baseY, (radius * sin(a)).toFloat())
        }
        for (j in 0 until seg) {
            tri(apex, ring[j], ring[j + 1])
            tri(base, ring[j + 1], ring[j])
        }
    }.build()

    private fun torus(major: Int, minor: Int): Mesh = Builder().apply {
        val rMajor = 0.35f
        val rMinor = 0.15f
        val grid = Array(major + 1) { i ->
            val u = 2 * PI * i / major
            IntArray(minor + 1) { j ->
                val v = 2 * PI * j / minor
                val x = (rMajor + rMinor * cos(v)) * cos(u)
                val z = (rMajor + rMinor * cos(v)) * sin(u)
                vertex(x.toFloat(), (rMinor * sin(v)).toFloat(), z.toFloat())
            }
        }
        for (i in 0 until major) for (j in 0 until minor) quad(grid[i][j], grid[i][j + 1], grid[i + 1][j + 1], grid[i + 1][j])
    }.build()

    private fun crystal(): Mesh = Builder().apply {
        // A double hexagonal pyramid with a taller upper point.
        val top = vertex(0f, 0.5f, 0f)
        val bottom = vertex(0f, -0.5f, 0f)
        val ring = (0..6).map { j ->
            val a = 2 * PI * j / 6
            vertex((0.3f * cos(a)).toFloat(), -0.05f, (0.3f * sin(a)).toFloat())
        }
        for (j in 0 until 6) {
            tri(top, ring[j + 1], ring[j])
            tri(bottom, ring[j], ring[j + 1])
        }
    }.build()

    private fun capsule(seg: Int): Mesh = Builder().apply {
        val r = 0.25f
        val half = 0.25f // half-length of the straight part
        val rings = seg / 2
        val grid = ArrayList<IntArray>()
        // Upper hemisphere, then lower hemisphere.
        for (i in 0..rings) {
            val phi = (PI / 2) * i / rings
            val y = half + r * cos(phi)
            grid += IntArray(seg + 1) { j ->
                val t = 2 * PI * j / seg
                vertex((r * sin(phi) * cos(t)).toFloat(), y.toFloat(), (r * sin(phi) * sin(t)).toFloat())
            }
        }
        for (i in 0..rings) {
            val phi = PI / 2 + (PI / 2) * i / rings
            val y = -half + r * cos(phi)
            grid += IntArray(seg + 1) { j ->
                val t = 2 * PI * j / seg
                vertex((r * sin(phi) * cos(t)).toFloat(), y.toFloat(), (r * sin(phi) * sin(t)).toFloat())
            }
        }
        for (i in 0 until grid.size - 1) for (j in 0 until seg) {
            quad(grid[i][j], grid[i + 1][j], grid[i + 1][j + 1], grid[i][j + 1])
        }
    }.build()
}
