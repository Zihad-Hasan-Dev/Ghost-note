package com.ghostnotes.ui.render

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.VertexMode
import androidx.compose.ui.graphics.Vertices
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.ghostnotes.shared.domain.creative.Mesh
import com.ghostnotes.shared.domain.creative.PrimitiveMeshes
import com.ghostnotes.shared.domain.model.LightPreset
import com.ghostnotes.shared.domain.model.MaterialKind
import com.ghostnotes.shared.domain.model.Model3D
import com.ghostnotes.shared.domain.model.ModelPivot
import com.ghostnotes.shared.domain.model.PrimitiveShape
import com.ghostnotes.shared.domain.model3d.ModelMeshes
import com.ghostnotes.shared.domain.model3d.ModelPose
import com.ghostnotes.ui.designsystem.LocalReduceMotion
import com.ghostnotes.ui.media.rememberBakedModel
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

object Models {
    fun shapeLabel(s: PrimitiveShape) = when (s) {
        PrimitiveShape.CUBE -> "Cube"
        PrimitiveShape.SPHERE -> "Sphere"
        PrimitiveShape.PYRAMID -> "Pyramid"
        PrimitiveShape.CYLINDER -> "Cylinder"
        PrimitiveShape.CONE -> "Cone"
        PrimitiveShape.TORUS -> "Torus"
        PrimitiveShape.CRYSTAL -> "Crystal"
        PrimitiveShape.CAPSULE -> "Capsule"
    }

    fun materialLabel(m: MaterialKind) = when (m) {
        MaterialKind.MATTE -> "Matte"
        MaterialKind.GLOSSY -> "Glossy"
        MaterialKind.METALLIC -> "Metallic"
        MaterialKind.GLASS -> "Glass"
        MaterialKind.EMISSIVE -> "Glowing"
    }

    fun lightLabel(l: LightPreset) = when (l) {
        LightPreset.STUDIO -> "Studio"
        LightPreset.DAYLIGHT -> "Daylight"
        LightPreset.SUNSET -> "Sunset"
        LightPreset.NIGHT -> "Night"
        LightPreset.NEON -> "Neon"
    }

    fun pivotLabel(p: ModelPivot) = when (p) {
        ModelPivot.BASE -> "Rests on its base"
        ModelPivot.CENTER -> "Centre on the surface"
    }
}

/** A preview light set-up: key light colour and strength, ambient colour, and a rim light colour. */
class PreviewLight(val key: FloatArray, val ambient: FloatArray, val rim: FloatArray, val backdrop: Color)

fun previewLight(p: LightPreset): PreviewLight = when (p) {
    LightPreset.STUDIO -> PreviewLight(floatArrayOf(1f, 1f, 1f), floatArrayOf(0.32f, 0.34f, 0.36f), floatArrayOf(0.25f, 0.3f, 0.35f), Color(0xFF344552))
    LightPreset.DAYLIGHT -> PreviewLight(floatArrayOf(1.08f, 1.02f, 0.92f), floatArrayOf(0.36f, 0.42f, 0.52f), floatArrayOf(0.2f, 0.25f, 0.3f), Color(0xFF4A6A84))
    LightPreset.SUNSET -> PreviewLight(floatArrayOf(1.05f, 0.62f, 0.34f), floatArrayOf(0.26f, 0.18f, 0.3f), floatArrayOf(0.6f, 0.3f, 0.45f), Color(0xFF5A3A3A))
    LightPreset.NIGHT -> PreviewLight(floatArrayOf(0.5f, 0.62f, 0.95f), floatArrayOf(0.07f, 0.09f, 0.16f), floatArrayOf(0.25f, 0.35f, 0.6f), Color(0xFF141B30))
    LightPreset.NEON -> PreviewLight(floatArrayOf(1f, 0.3f, 0.85f), floatArrayOf(0.08f, 0.22f, 0.3f), floatArrayOf(0.2f, 0.95f, 0.95f), Color(0xFF2A1438))
}

private class Projected(val path: Path, val depth: Float, val color: Color, val alpha: Float)

/**
 * A small software renderer for the studio preview, thumbnails and the detail page: rotate, perspective-project,
 * light with the chosen preset's key light (Lambert + Blinn-Phong), ambient and rim light, and paint triangles back
 * to front. Built-in shapes use one colour; imported models ([cornerColors], `r g b` per corner) are drawn as
 * coloured vertices with their colours interpolated across each triangle. Shared by Android and iOS.
 */
fun DrawScope.drawModel(model: Model3D, mesh: Mesh, extraYawDeg: Float = 0f, cornerColors: FloatArray? = null) {
    val m = model.sanitized()
    val base = m.color.toColor()
    val yaw = (m.yawDeg + extraYawDeg) * PI.toFloat() / 180f
    val pitch = m.pitchDeg * PI.toFloat() / 180f
    val cy = cos(yaw); val sy = sin(yaw); val cp = cos(pitch); val sp = sin(pitch)
    val sx = m.scaleX; val syy = m.scaleY; val sz = m.scaleZ
    val maxScale = max(sx, max(syy, sz))
    val fit = size.minDimension * 0.62f / maxScale
    val center = Offset(size.width / 2f, size.height * 0.47f)
    val camera = 3.2f
    val light = previewLight(m.lighting)

    // Transform every vertex once: scale → yaw (around Y) → pitch (around X).
    val n = mesh.vertexCount
    val vx = FloatArray(n); val vy = FloatArray(n); val vz = FloatArray(n)
    val px = FloatArray(n); val py = FloatArray(n)
    for (i in 0 until n) {
        val x0 = mesh.vertices[i * 3] * sx; val y0 = mesh.vertices[i * 3 + 1] * syy; val z0 = mesh.vertices[i * 3 + 2] * sz
        val x1 = x0 * cy + z0 * sy; val z1 = -x0 * sy + z0 * cy
        val y2 = y0 * cp - z1 * sp; val z2 = y0 * sp + z1 * cp
        vx[i] = x1; vy[i] = y2; vz[i] = z2
        val persp = camera / (camera - z2 / maxScale)
        px[i] = center.x + x1 * fit * persp
        py[i] = center.y - y2 * fit * persp
    }

    // Ground shadow under the surface line (y = −0.5 is where the object meets the surface it is placed on), pushed
    // away from the light.
    val az = m.lightAzimuthDeg * PI.toFloat() / 180f
    val el = m.lightElevationDeg * PI.toFloat() / 180f
    val shadowShift = -sin(az) * fit * 0.25f * (1f - el / (PI.toFloat() / 2f))
    val groundY = center.y + 0.5f * syy * fit * cp
    drawOval(
        Brush.radialGradient(listOf(Color.Black.copy(alpha = 0.45f), Color.Transparent), center = Offset(center.x + shadowShift, groundY + fit * 0.04f), radius = fit * 0.55f),
        topLeft = Offset(center.x + shadowShift - fit * 0.55f, groundY - fit * 0.08f),
        size = Size(fit * 1.1f, fit * 0.24f),
    )

    val lightDir = norm(cos(el) * sin(az), sin(el), cos(el) * cos(az))
    val halfway = norm(lightDir[0], lightDir[1], lightDir[2] + 1f)
    val (alpha0, shininess, specStrength, ambientK) = when (m.material) {
        MaterialKind.MATTE -> listOf(1f, 4f, 0.05f, 1f)
        MaterialKind.GLOSSY -> listOf(1f, 40f, 0.55f, 0.95f)
        MaterialKind.METALLIC -> listOf(1f, 80f, 0.9f, 0.6f)
        MaterialKind.GLASS -> listOf(0.38f, 60f, 0.8f, 1.2f)
        MaterialKind.EMISSIVE -> listOf(1f, 10f, 0.2f, 2.6f)
    }
    val alpha = alpha0 * m.opacity

    if (m.material == MaterialKind.EMISSIVE) {
        drawCircle(Brush.radialGradient(listOf(base.copy(alpha = 0.45f), Color.Transparent), center, fit * 0.95f), fit * 0.95f, center)
    }

    /** Lit colour of a surface with normal (nx, ny, nz) facing the viewer and albedo (r, g, b). */
    fun shade(nx: Float, ny: Float, nz: Float, r: Float, g: Float, b: Float): Color {
        val diffuse = max(0f, nx * lightDir[0] + ny * lightDir[1] + nz * lightDir[2])
        val spec = max(0f, nx * halfway[0] + ny * halfway[1] + nz * halfway[2]).pow(shininess) * specStrength
        val rim = (1f - nz).pow(3f) * 0.6f
        val metal = if (m.material == MaterialKind.METALLIC) 0.15f + 0.5f * diffuse else 0f
        fun ch(albedo: Float, k: Int): Float {
            val a = albedo + (1f - albedo) * metal
            val lit = a * (light.ambient[k] * ambientK + light.key[k] * diffuse) + light.key[k] * spec + light.rim[k] * rim * 0.5f
            return if (m.material == MaterialKind.EMISSIVE) (a * 0.85f + lit * 0.4f).coerceIn(0f, 1f) else lit.coerceIn(0f, 1f)
        }
        return Color(ch(r, 0), ch(g, 1), ch(b, 2))
    }

    val t = mesh.triangles
    val count = mesh.triangleCount
    val faceNx = FloatArray(count); val faceNy = FloatArray(count); val faceNz = FloatArray(count)
    val depth = FloatArray(count)
    val valid = BooleanArray(count)
    for (k in 0 until count) {
        val a = t[k * 3]; val b = t[k * 3 + 1]; val c = t[k * 3 + 2]
        val ux = vx[b] - vx[a]; val uy = vy[b] - vy[a]; val uz = vz[b] - vz[a]
        val wx = vx[c] - vx[a]; val wy = vy[c] - vy[a]; val wz = vz[c] - vz[a]
        var nx = uy * wz - uz * wy; var ny = uz * wx - ux * wz; var nz = ux * wy - uy * wx
        val len = sqrt(nx * nx + ny * ny + nz * nz)
        if (len < 1e-12f) continue
        nx /= len; ny /= len; nz /= len
        // Two-sided lighting: face the normal towards the viewer, so winding order never matters.
        if (nz < 0) { nx = -nx; ny = -ny; nz = -nz }
        faceNx[k] = nx; faceNy[k] = ny; faceNz[k] = nz
        depth[k] = (vz[a] + vz[b] + vz[c]) / 3f
        valid[k] = true
    }
    val order = (0 until count).filter { valid[it] }.sortedBy { depth[it] } // far (most negative z) first

    if (cornerColors != null && !m.wireframe) {
        // Coloured vertices, one draw call: each corner lit with its own colour, back to front.
        val positions = ArrayList<Offset>(order.size * 3)
        val colors = ArrayList<Color>(order.size * 3)
        for (k in order) {
            for (j in 0 until 3) {
                val vi = t[k * 3 + j]
                positions += Offset(px[vi], py[vi])
                val o = (k * 3 + j) * 3
                val lit = shade(faceNx[k], faceNy[k], faceNz[k], cornerColors[o], cornerColors[o + 1], cornerColors[o + 2])
                colors += lit.copy(alpha = alpha)
            }
        }
        if (positions.isNotEmpty()) {
            drawContext.canvas.drawVertices(Vertices(VertexMode.Triangles, positions, positions, colors, List(positions.size) { it }), BlendMode.Dst, Paint())
        }
        return
    }

    val tris = ArrayList<Projected>(order.size)
    for (k in order) {
        val a = t[k * 3]; val b = t[k * 3 + 1]; val c = t[k * 3 + 2]
        val color = if (cornerColors != null) {
            val o = k * 9
            shade(faceNx[k], faceNy[k], faceNz[k], (cornerColors[o] + cornerColors[o + 3] + cornerColors[o + 6]) / 3f, (cornerColors[o + 1] + cornerColors[o + 4] + cornerColors[o + 7]) / 3f, (cornerColors[o + 2] + cornerColors[o + 5] + cornerColors[o + 8]) / 3f)
        } else shade(faceNx[k], faceNy[k], faceNz[k], base.red, base.green, base.blue)
        val path = Path().apply { moveTo(px[a], py[a]); lineTo(px[b], py[b]); lineTo(px[c], py[c]); close() }
        tris += Projected(path, depth[k], color, alpha)
    }
    for (tri in tris) {
        if (m.wireframe) {
            drawPath(tri.path, tri.color, style = Stroke(1.2f))
        } else {
            drawPath(tri.path, tri.color, alpha = tri.alpha)
            // A hairline of the same colour hides anti-aliasing seams between triangles.
            if (tri.alpha >= 1f) drawPath(tri.path, tri.color, style = Stroke(0.8f))
            else drawPath(tri.path, Color.White.copy(alpha = 0.08f), style = Stroke(0.8f))
        }
    }
}

private fun norm(x: Float, y: Float, z: Float): FloatArray {
    val l = sqrt(x * x + y * y + z * z).takeIf { it > 0f } ?: 1f
    return floatArrayOf(x / l, y / l, z / l)
}

/**
 * The 3D object preview: a built-in shape, or a model from the library (drawn once it has loaded). Spins slowly
 * when [Model3D.autoRotate] is on (and Reduce motion is off).
 */
@Composable
fun ModelView(model: Model3D, modifier: Modifier = Modifier, extraYawDeg: Float = 0f, animate: Boolean = true) {
    val baked = rememberBakedModel(model.modelId)
    val pose = remember(model.quarterTurnsX, model.quarterTurnsZ, model.pivot, model.liftCm, model.sizeCm, model.scaleX, model.scaleY, model.scaleZ) { model }
    val mesh = remember(model.shape, model.modelId, baked, pose) {
        when {
            model.modelId == null -> ModelPose.apply(PrimitiveMeshes.build(model.shape), model, primitive = true)
            baked != null -> ModelPose.apply(baked.mesh, model, primitive = false)
            else -> null
        }
    }
    val colors = remember(baked, model.useModelColors, model.tintStrength, model.color) { baked?.let { ModelMeshes.shade(model, it.cornerColors) } }
    val spin = model.autoRotate && animate && !LocalReduceMotion.current
    val angle = if (spin) {
        val transition = rememberInfiniteTransition(label = "spin")
        val a by transition.animateFloat(0f, 360f, infiniteRepeatable(tween(12_000, easing = LinearEasing), RepeatMode.Restart), label = "spinAngle")
        a
    } else 0f
    Canvas(modifier.semantics { contentDescription = if (model.modelId != null && mesh == null) "3D model loading" else "3D object" }) {
        if (mesh != null) drawModel(model, mesh, extraYawDeg + angle, colors)
        else drawCircle(lerp(Color(0xFF8EB89D), Color.Transparent, 0.7f), size.minDimension * 0.2f, Offset(size.width / 2, size.height / 2), style = Stroke(3f))
    }
}
