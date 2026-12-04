package com.ghostnotes.shared.domain.model3d

import com.ghostnotes.shared.domain.creative.Mesh
import kotlin.math.max

/**
 * Phase 10: a level of detail for imported models. A phone can import up to [ModelImport.MAX_TRIANGLES] triangles,
 * but drawing all of them in every AR frame (and in every library preview) wastes battery and memory on detail a
 * ghost 30 cm wide cannot show. This is vertex clustering: the model's box is cut into a grid, every corner moves
 * to the average position of its cell, and triangles whose corners fall into fewer than three cells disappear.
 * The finest grid that fits the budget is found by bisection.
 *
 * Kept as-is: the model's outline (the grid is fine), the colour of every surviving corner (taken from the original
 * corner, not blurred), and the file on disk (this only changes what is drawn).
 */
object MeshSimplifier {
    const val MIN_GRID = 4
    const val MAX_GRID = 1_024

    fun simplify(model: BakedModel, maxTriangles: Int): BakedModel {
        if (maxTriangles <= 0 || model.triangleCount <= maxTriangles) return model
        val v = model.mesh.vertices
        val t = model.mesh.triangles
        val b = ModelBaker.bounds(v)
        var lo = MIN_GRID
        var hi = MAX_GRID
        var best: Pair<Int, Int>? = null // grid → triangle count
        while (lo <= hi) {
            val g = (lo + hi) / 2
            val n = survivors(v, t, b, g, collect = null)
            if (n <= maxTriangles) { best = g to n; lo = g + 1 } else hi = g - 1
        }
        val grid = best?.first ?: MIN_GRID
        return build(model, b, grid)
    }

    /** Which grid cell each corner falls into, as one Long. */
    private fun cell(v: FloatArray, i: Int, b: FloatArray, g: Int): Long {
        fun axis(x: Float, min: Float, max: Float): Long {
            val span = (max - min).takeIf { it > 1e-12f } ?: return 0
            return ((x - min) / span * g).toLong().coerceIn(0, g - 1L)
        }
        val gx = axis(v[i * 3], b[0], b[3])
        val gy = axis(v[i * 3 + 1], b[1], b[4])
        val gz = axis(v[i * 3 + 2], b[2], b[5])
        return (gx * g + gy) * g + gz
    }

    /** Counts (and with [collect], lists) the triangles that survive at grid [g]: three distinct cells, once per cell triple. */
    private fun survivors(v: FloatArray, t: IntArray, b: FloatArray, g: Int, collect: MutableList<Int>?): Int {
        val seen = HashSet<Triple<Long, Long, Long>>()
        var n = 0
        for (f in 0 until t.size / 3) {
            val a = cell(v, t[f * 3], b, g); val c1 = cell(v, t[f * 3 + 1], b, g); val c2 = cell(v, t[f * 3 + 2], b, g)
            if (a == c1 || c1 == c2 || a == c2) continue
            // The same three cells seen from either side are kept twice (thin walls), otherwise once.
            val (x, y, z) = listOf(a, c1, c2).sorted()
            val oriented = orientation(a, c1, c2)
            if (!seen.add(Triple(x, y, if (oriented) z else -z - 1))) continue
            n++
            collect?.add(f)
        }
        return n
    }

    /** True for an even permutation of the sorted cells (same winding), false for an odd one. */
    private fun orientation(a: Long, b: Long, c: Long): Boolean {
        var inversions = 0
        if (a > b) inversions++
        if (a > c) inversions++
        if (b > c) inversions++
        return inversions % 2 == 0
    }

    private fun build(model: BakedModel, b: FloatArray, g: Int): BakedModel {
        val v = model.mesh.vertices
        val t = model.mesh.triangles
        val kept = ArrayList<Int>()
        survivors(v, t, b, g, kept)
        // One output vertex per cell: the average of the original corners in it.
        val index = HashMap<Long, Int>()
        val sums = ArrayList<FloatArray>()
        for (i in 0 until v.size / 3) {
            val c = cell(v, i, b, g)
            val k = index.getOrPut(c) { sums.add(FloatArray(4)); sums.size - 1 }
            val s = sums[k]
            s[0] += v[i * 3]; s[1] += v[i * 3 + 1]; s[2] += v[i * 3 + 2]; s[3] += 1f
        }
        val outV = FloatArray(sums.size * 3)
        for ((k, s) in sums.withIndex()) {
            val n = max(1f, s[3])
            outV[k * 3] = s[0] / n; outV[k * 3 + 1] = s[1] / n; outV[k * 3 + 2] = s[2] / n
        }
        val outT = IntArray(kept.size * 3)
        val outC = FloatArray(kept.size * 9)
        for ((j, f) in kept.withIndex()) {
            for (corner in 0 until 3) {
                outT[j * 3 + corner] = index.getValue(cell(v, t[f * 3 + corner], b, g))
                val src = (f * 3 + corner) * 3
                val dst = (j * 3 + corner) * 3
                if (src + 2 < model.cornerColors.size) {
                    outC[dst] = model.cornerColors[src]; outC[dst + 1] = model.cornerColors[src + 1]; outC[dst + 2] = model.cornerColors[src + 2]
                }
            }
        }
        // Back in the unit box the rest of the pipeline expects (clustering can shrink the extent a little).
        ModelBaker.normalize(outV)
        return BakedModel(Mesh(outV, outT), outC)
    }
}
