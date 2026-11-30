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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import com.ghostnotes.shared.domain.creative.Mesh
import com.ghostnotes.shared.domain.creative.PrimitiveMeshes
import com.ghostnotes.shared.domain.model.MaterialKind
import com.ghostnotes.shared.domain.model.Model3D
import com.ghostnotes.shared.domain.model.PrimitiveShape
import com.ghostnotes.ui.designsystem.LocalReduceMotion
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
}

private class Projected(val path: Path, val depth: Float, val color: Color, val alpha: Float)

/**
 * A small software renderer for the studio preview: rotate, perspective-project, light with a key
 * light (Lambert + Blinn-Phong specular), and paint triangles back to front. Shared by Android and
 * iOS. The AR renderer in Phase 3 renders the same [PrimitiveMeshes] natively.
 */
fun DrawScope.drawModel(model: Model3D, mesh: Mesh, extraYawDeg: Float = 0f) {
    val base = model.color.toColor()
    val yaw = (model.yawDeg + extraYawDeg) * PI.toFloat() / 180f
    val pitch = model.pitchDeg * PI.toFloat() / 180f
    val cy = cos(yaw); val sy = sin(yaw); val cp = cos(pitch); val sp = sin(pitch)
    val sx = model.scaleX.coerceIn(0.2f, 3f); val syy = model.scaleY.coerceIn(0.2f, 3f); val sz = model.scaleZ.coerceIn(0.2f, 3f)
    val maxScale = max(sx, max(syy, sz))
    val fit = size.minDimension * 0.62f / maxScale
    val center = Offset(size.width / 2f, size.height * 0.47f)
    val camera = 3.2f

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

    // Ground shadow.
    drawOval(
        Brush.radialGradient(listOf(Color.Black.copy(alpha = 0.45f), Color.Transparent), center = Offset(center.x, center.y + fit * 0.62f), radius = fit * 0.55f),
        topLeft = Offset(center.x - fit * 0.55f, center.y + fit * 0.5f),
        size = Size(fit * 1.1f, fit * 0.24f),
    )

    val light = norm(-0.45f, 0.7f, 0.55f)
    val halfway = norm(light[0], light[1], light[2] + 1f)
    val (alpha, shininess, specStrength, ambient) = when (model.material) {
        MaterialKind.MATTE -> listOf(1f, 4f, 0.05f, 0.32f)
        MaterialKind.GLOSSY -> listOf(1f, 40f, 0.55f, 0.3f)
        MaterialKind.METALLIC -> listOf(1f, 80f, 0.9f, 0.18f)
        MaterialKind.GLASS -> listOf(0.38f, 60f, 0.8f, 0.4f)
        MaterialKind.EMISSIVE -> listOf(1f, 10f, 0.2f, 0.85f)
    }

    if (model.material == MaterialKind.EMISSIVE) {
        drawCircle(Brush.radialGradient(listOf(base.copy(alpha = 0.45f), Color.Transparent), center, fit * 0.95f), fit * 0.95f, center)
    }

    val tris = ArrayList<Projected>(mesh.triangleCount)
    val t = mesh.triangles
    for (k in 0 until mesh.triangleCount) {
        val a = t[k * 3]; val b = t[k * 3 + 1]; val c = t[k * 3 + 2]
        val ux = vx[b] - vx[a]; val uy = vy[b] - vy[a]; val uz = vz[b] - vz[a]
        val wx = vx[c] - vx[a]; val wy = vy[c] - vy[a]; val wz = vz[c] - vz[a]
        var nx = uy * wz - uz * wy; var ny = uz * wx - ux * wz; var nz = ux * wy - uy * wx
        val len = sqrt(nx * nx + ny * ny + nz * nz)
        if (len < 1e-9f) continue
        nx /= len; ny /= len; nz /= len
        // Two-sided lighting: face the normal towards the viewer, so winding order never matters.
        if (nz < 0) { nx = -nx; ny = -ny; nz = -nz }
        val diffuse = max(0f, nx * light[0] + ny * light[1] + nz * light[2])
        val spec = max(0f, nx * halfway[0] + ny * halfway[1] + nz * halfway[2]).pow(shininess) * specStrength
        val metalTint = if (model.material == MaterialKind.METALLIC) lerp(base, Color.White, 0.15f + 0.5f * diffuse) else base
        val lit = (ambient + (1f - ambient) * diffuse).coerceIn(0f, 1.2f)
        val shaded = Color(
            (metalTint.red * lit + spec).coerceIn(0f, 1f),
            (metalTint.green * lit + spec).coerceIn(0f, 1f),
            (metalTint.blue * lit + spec).coerceIn(0f, 1f),
        )
        val path = Path().apply { moveTo(px[a], py[a]); lineTo(px[b], py[b]); lineTo(px[c], py[c]); close() }
        tris += Projected(path, (vz[a] + vz[b] + vz[c]) / 3f, shaded, alpha)
    }
    tris.sortBy { it.depth } // far (most negative z) first
    for (tri in tris) {
        if (model.wireframe) {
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
    val l = sqrt(x * x + y * y + z * z)
    return floatArrayOf(x / l, y / l, z / l)
}

/** The 3D object preview. Spins slowly when [Model3D.autoRotate] is on (and Reduce motion is off). */
@Composable
fun ModelView(model: Model3D, modifier: Modifier = Modifier, extraYawDeg: Float = 0f, animate: Boolean = true) {
    val mesh = remember(model.shape) { PrimitiveMeshes.build(model.shape) }
    val spin = model.autoRotate && animate && !LocalReduceMotion.current
    val angle = if (spin) {
        val transition = rememberInfiniteTransition(label = "spin")
        val a by transition.animateFloat(0f, 360f, infiniteRepeatable(tween(12_000, easing = LinearEasing), RepeatMode.Restart), label = "spinAngle")
        a
    } else 0f
    Canvas(modifier) { drawModel(model, mesh, extraYawDeg + angle) }
}
