package com.ghostnotes.shared.domain.model3d

import com.ghostnotes.shared.domain.creative.Mesh
import com.ghostnotes.shared.domain.creative.PrimitiveMeshes
import com.ghostnotes.shared.domain.model.Model3D
import com.ghostnotes.shared.domain.model.ModelPivot
import com.ghostnotes.shared.domain.spatial.ar.RenderMesh
import com.ghostnotes.shared.domain.spatial.ar.RenderMeshes
import kotlin.math.max
import kotlin.math.min

/** Reads a decoded texture: `u, v` in 0..1 (glTF convention: v grows downwards). Returns `r g b` 0..1, or null. */
fun interface TextureSampler {
    fun sample(image: Int, u: Float, v: Float): FloatArray?
}

/**
 * A model ready to draw: one triangle mesh centred on the origin with its largest side 1 (like the built-in
 * shapes), and one colour per triangle corner (`r g b` per corner, triangle-major) from the material colour, the
 * vertex colours and the base-colour texture sampled at that corner.
 */
class BakedModel(val mesh: Mesh, val cornerColors: FloatArray) {
    val triangleCount: Int get() = mesh.triangleCount
}

object ModelBaker {
    fun bake(model: ImportedModel, sampler: TextureSampler? = null): BakedModel {
        val tris = model.triangleCount
        val vertices = FloatArray(tris * 9)
        val colors = FloatArray(tris * 9)
        var t = 0
        for (m in model.meshes) {
            val mat = model.materials.getOrNull(m.material)
            val base = mat?.baseColor ?: floatArrayOf(0.8f, 0.8f, 0.8f, 1f)
            for (k in 0 until m.triangleCount) {
                for (c in 0 until 3) {
                    val vi = m.indices[k * 3 + c]
                    val o = (t * 3 + c) * 3
                    vertices[o] = m.positions[vi * 3]; vertices[o + 1] = m.positions[vi * 3 + 1]; vertices[o + 2] = m.positions[vi * 3 + 2]
                    var r = base[0]; var g = base[1]; var b = base[2]
                    m.colors?.let { vc -> r *= vc[vi * 3]; g *= vc[vi * 3 + 1]; b *= vc[vi * 3 + 2] }
                    val tex = mat?.texture
                    if (tex != null && sampler != null && m.uvs != null) {
                        sampler.sample(tex, m.uvs[vi * 2], m.uvs[vi * 2 + 1])?.let { s -> r *= s[0]; g *= s[1]; b *= s[2] }
                    }
                    colors[o] = r.coerceIn(0f, 1f); colors[o + 1] = g.coerceIn(0f, 1f); colors[o + 2] = b.coerceIn(0f, 1f)
                }
                t++
            }
        }
        normalize(vertices)
        return BakedModel(Mesh(vertices, IntArray(tris * 3) { it }), colors)
    }

    /** Centres the points on the origin and scales them so the largest side is 1. */
    fun normalize(v: FloatArray) {
        if (v.isEmpty()) return
        val b = bounds(v)
        val cx = (b[0] + b[3]) / 2f; val cy = (b[1] + b[4]) / 2f; val cz = (b[2] + b[5]) / 2f
        val size = max(b[3] - b[0], max(b[4] - b[1], b[5] - b[2])).takeIf { it > 1e-9f } ?: 1f
        for (i in v.indices step 3) { v[i] = (v[i] - cx) / size; v[i + 1] = (v[i + 1] - cy) / size; v[i + 2] = (v[i + 2] - cz) / size }
    }

    /** minX, minY, minZ, maxX, maxY, maxZ. */
    fun bounds(v: FloatArray): FloatArray {
        var a = Float.MAX_VALUE; var b = Float.MAX_VALUE; var c = Float.MAX_VALUE
        var d = -Float.MAX_VALUE; var e = -Float.MAX_VALUE; var f = -Float.MAX_VALUE
        for (i in v.indices step 3) { a = min(a, v[i]); b = min(b, v[i + 1]); c = min(c, v[i + 2]); d = max(d, v[i]); e = max(e, v[i + 1]); f = max(f, v[i + 2]) }
        return floatArrayOf(a, b, c, d, e, f)
    }
}

/**
 * How a 3D object stands: the orientation fix (quarter turns about x and z), then the pivot and lift. The result is
 * in the same unit space as the built-in shapes, where the AR renderer puts y = −0.5 on the surface: with
 * [ModelPivot.BASE] the lowest point is at −0.5 (it rests on the surface), with [ModelPivot.CENTER] the middle is
 * (half sunk in). [Model3D.liftCm] moves it up or down by real centimetres.
 */
object ModelPose {
    fun apply(mesh: Mesh, model: Model3D, primitive: Boolean): Mesh {
        val m = model.sanitized()
        val v = mesh.vertices.copyOf()
        repeat(m.quarterTurnsX) { for (i in v.indices step 3) { val y = v[i + 1]; val z = v[i + 2]; v[i + 1] = -z; v[i + 2] = y } }
        repeat(m.quarterTurnsZ) { for (i in v.indices step 3) { val x = v[i]; val y = v[i + 1]; v[i] = -y; v[i + 1] = x } }
        if (m.quarterTurnsX != 0 || m.quarterTurnsZ != 0) ModelBaker.normalize(v)
        val b = ModelBaker.bounds(v)
        // Built-in shapes stretch the unit cube; imported models keep their own proportions inside it.
        val baseY = if (primitive) -0.5f else b[1]
        val centreY = if (primitive) 0f else (b[1] + b[4]) / 2f
        var dy = when (m.pivot) {
            ModelPivot.BASE -> -0.5f - baseY
            ModelPivot.CENTER -> -0.5f - centreY
        }
        // Lift: real centimetres → units of the y axis (the AR scale of y is scaleY × k, k = sizeCm / largest scale).
        val largest = max(m.scaleX, max(m.scaleY, m.scaleZ))
        val unitCm = m.sizeCm * m.scaleY / largest
        if (unitCm > 0f) dy += m.liftCm / unitCm
        if (dy != 0f) for (i in v.indices step 3) v[i + 1] += dy
        return Mesh(v, mesh.triangles)
    }

    fun isIdentity(model: Model3D) = model.quarterTurnsX % 4 == 0 && model.quarterTurnsZ % 4 == 0 && model.pivot == ModelPivot.BASE && model.liftCm == 0f
}

/** The meshes the AR renderers draw for 3D objects, keyed so a change of shape, model, pose or colour makes a new one. */
object ModelMeshes {
    private val cache = LinkedHashMap<String, RenderMesh>()

    fun key(model: Model3D): String {
        val m = model.sanitized()
        val pose = "${m.quarterTurnsX}${m.quarterTurnsZ}${m.pivot.name}${m.liftCm}${m.sizeCm}${m.scaleX}${m.scaleY}${m.scaleZ}"
        return if (m.modelId == null) "primitive:${m.shape.name}:$pose" else "model:${m.modelId}:$pose:${m.useModelColors}:${m.tintStrength}:${m.color}"
    }

    /** A built-in shape. Called on the main thread only (scene building); the cache is not shared across threads. */
    fun primitive(model: Model3D): RenderMesh {
        if (ModelPose.isIdentity(model)) return RenderMeshes.forModel(model)
        val k = key(model)
        return cache.getOrPut(k) { RenderMeshes.build(k, ModelPose.apply(PrimitiveMeshes.build(model.shape, 32), model, primitive = true)) }.also { trim() }
    }

    /** An imported model: its baked mesh posed, with its corner colours (tinted, or plain [Model3D.color]). Not cached here (callers keep it). */
    fun imported(model: Model3D, baked: BakedModel): RenderMesh {
        val posed = ModelPose.apply(baked.mesh, model, primitive = false)
        return RenderMeshes.build(key(model), posed, creaseDeg = 35f, cornerColors = shade(model, baked.cornerColors))
    }

    /** Applies the colour settings: the model's own colours, tinted towards [Model3D.color], or the plain colour. */
    fun shade(model: Model3D, colors: FloatArray): FloatArray {
        val c = model.color
        val tr = ((c ushr 16) and 0xFF) / 255f; val tg = ((c ushr 8) and 0xFF) / 255f; val tb = (c and 0xFF) / 255f
        if (!model.useModelColors) return FloatArray(colors.size) { i -> when (i % 3) { 0 -> tr; 1 -> tg; else -> tb } }
        val k = model.tintStrength.coerceIn(0f, 1f)
        if (k == 0f) return colors
        // Tinting keeps the model's light and dark: each corner moves towards its brightness in the tint colour.
        val out = FloatArray(colors.size)
        for (i in colors.indices step 3) {
            val l = (0.299f * colors[i] + 0.587f * colors[i + 1] + 0.114f * colors[i + 2]) * 1.3f
            out[i] = colors[i] + ((l * tr).coerceIn(0f, 1f) - colors[i]) * k
            out[i + 1] = colors[i + 1] + ((l * tg).coerceIn(0f, 1f) - colors[i + 1]) * k
            out[i + 2] = colors[i + 2] + ((l * tb).coerceIn(0f, 1f) - colors[i + 2]) * k
        }
        return out
    }

    private fun trim() { while (cache.size > 24) cache.remove(cache.keys.first()) }

    /** Phase 10 memory pressure (main thread, like every other use of the cache). */
    fun trim(level: com.ghostnotes.shared.core.TrimLevel) {
        if (level == com.ghostnotes.shared.core.TrimLevel.BACKGROUND) return
        cache.clear()
    }
}
