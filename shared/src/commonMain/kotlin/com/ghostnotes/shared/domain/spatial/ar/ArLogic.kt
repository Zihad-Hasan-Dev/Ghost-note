package com.ghostnotes.shared.domain.spatial.ar

import com.ghostnotes.shared.domain.creative.Mesh
import com.ghostnotes.shared.domain.creative.PrimitiveMeshes
import com.ghostnotes.shared.domain.model.Model3D
import com.ghostnotes.shared.domain.spatial.Axes
import com.ghostnotes.shared.domain.spatial.CameraView
import com.ghostnotes.shared.domain.spatial.HitKind
import com.ghostnotes.shared.domain.spatial.Mat4
import com.ghostnotes.shared.domain.spatial.MountStyle
import com.ghostnotes.shared.domain.spatial.PlacementConfidence
import com.ghostnotes.shared.domain.spatial.Pose
import com.ghostnotes.shared.domain.spatial.Quaternions
import com.ghostnotes.shared.domain.spatial.RayMath
import com.ghostnotes.shared.domain.spatial.ScreenPoint
import com.ghostnotes.shared.domain.spatial.SpatialTransform
import com.ghostnotes.shared.domain.spatial.SurfaceKind
import com.ghostnotes.shared.domain.spatial.TrackingQuality
import com.ghostnotes.shared.domain.spatial.Vector3
import com.ghostnotes.shared.domain.spatial.compose
import com.ghostnotes.shared.domain.spatial.cross
import com.ghostnotes.shared.domain.spatial.dot
import com.ghostnotes.shared.domain.spatial.horizontal
import com.ghostnotes.shared.domain.spatial.normalized
import com.ghostnotes.shared.domain.spatial.relative
import com.ghostnotes.shared.domain.spatial.rotate
import com.ghostnotes.shared.domain.spatial.rotatedAboutOwnPosition
import com.ghostnotes.shared.domain.spatial.times
import com.ghostnotes.shared.domain.spatial.translated
import com.ghostnotes.shared.domain.spatial.unaryMinus
import com.ghostnotes.shared.domain.spatial.xAxis
import com.ghostnotes.shared.domain.spatial.yAxis
import com.ghostnotes.shared.domain.spatial.zAxis
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sqrt

// ───────────────────────────── Surfaces and initial orientation ─────────────────────────────

object PlacementGeometry {
    /** Classifies a surface from its normal (used for depth and feature-point hits, which have no plane type). */
    fun classifyNormal(normal: Vector3): SurfaceKind {
        val n = normal.normalized()
        val up = n dot Axes.UP
        return when {
            up > 0.8f -> SurfaceKind.HORIZONTAL_UPWARD
            up < -0.8f -> SurfaceKind.HORIZONTAL_DOWNWARD
            abs(up) < 0.35f -> SurfaceKind.VERTICAL
            else -> SurfaceKind.UNKNOWN
        }
    }

    fun defaultMount(surface: SurfaceKind, solid: Boolean): MountStyle = when (surface) {
        SurfaceKind.HORIZONTAL_UPWARD -> MountStyle.UPRIGHT
        SurfaceKind.VERTICAL -> if (solid) MountStyle.FLOATING else MountStyle.FLUSH
        else -> MountStyle.FLOATING
    }

    /** Horizontal direction from [from] towards the camera, with a sensible fallback when directly above. */
    fun towardCamera(from: Vector3, camera: Pose): Vector3 {
        val h = (camera.position - from).horizontal().normalized()
        if (h != Vector3.ZERO) return h
        val back = camera.zAxis.horizontal().normalized()
        return if (back != Vector3.ZERO) back else Axes.Z
    }

    /**
     * The world pose of an object's pivot when it is placed at [surfacePose] (whose Y axis is the
     * surface normal) seen from [camera].
     *  - UPRIGHT: stands on the surface, facing the viewer.
     *  - FLUSH on a wall: flat against it, upright. FLUSH on a table: lying flat, its top away from the viewer.
     *  - FLOATING: faces the viewer, [standOffM] in front of the surface.
     */
    fun pivotPose(surfacePose: Pose, surface: SurfaceKind, mount: MountStyle, camera: Pose, standOffM: Float = 0.02f): Pose {
        val p = surfacePose.position
        val n = surfacePose.yAxis.normalized()
        val toCam = towardCamera(p, camera)
        return when (mount) {
            MountStyle.UPRIGHT -> {
                val base = if (surface == SurfaceKind.HORIZONTAL_UPWARD) p else p + n * standOffM
                Pose(base, Quaternions.fromBasis(Axes.UP cross toCam, Axes.UP, toCam))
            }
            MountStyle.FLUSH -> {
                val isWall = abs(n dot Axes.UP) < 0.7f
                val y = if (isWall) (Axes.UP - n * (Axes.UP dot n)).normalized() else -toCam
                val z = n
                val x = (y cross z).normalized()
                Pose(p + n * 0.004f, Quaternions.fromBasis(x, (z cross x).normalized(), z))
            }
            MountStyle.FLOATING -> Pose(p + n * standOffM, Quaternions.fromBasis(Axes.UP cross toCam, Axes.UP, toCam))
        }
    }

    /** The axis a "rotate" gesture turns around: the card's normal when flush, otherwise world up. */
    fun rotationAxis(world: Pose, mount: MountStyle): Vector3 = if (mount == MountStyle.FLUSH) world.zAxis else Axes.UP
}

/** Edits applied to an object's pivot in world space. The caller converts back to anchor-relative. */
object SpatialEdit {
    fun rotate(world: Pose, mount: MountStyle, radians: Float): Pose =
        world.rotatedAboutOwnPosition(PlacementGeometry.rotationAxis(world, mount), radians)

    /** Moves away from (positive) or along the surface normal. */
    fun lift(world: Pose, mount: MountStyle, deltaM: Float): Pose =
        world.translated(PlacementGeometry.rotationAxis(world, mount) * deltaM)

    /** Moves away from the camera (positive) or towards it, horizontally. */
    fun push(world: Pose, camera: Pose, deltaM: Float): Pose =
        world.translated(-PlacementGeometry.towardCamera(world.position, camera) * deltaM)

    /** Turns an upright or floating object to face the camera again. Flush objects stay flush. */
    fun faceCamera(world: Pose, mount: MountStyle, camera: Pose): Pose {
        if (mount == MountStyle.FLUSH) return world
        val toCam = PlacementGeometry.towardCamera(world.position, camera)
        return world.copy(rotation = Quaternions.fromBasis(Axes.UP cross toCam, Axes.UP, toCam))
    }

    fun scale(t: SpatialTransform, factor: Float): SpatialTransform {
        val s = (t.uniformScale * factor).coerceIn(SpatialTransform.MIN_SCALE, SpatialTransform.MAX_SCALE)
        return t.copy(scale = Vector3(s, s, s))
    }

    /** The anchor-relative transform for a world pivot pose. */
    fun toLocal(anchorWorld: Pose, world: Pose, t: SpatialTransform): SpatialTransform = t.copy(pose = anchorWorld.relative(world))
}

// ───────────────────────────── Visual reference patches ─────────────────────────────

class RectifiedPatch(
    val gray: ByteArray,
    val size: Int,
    /** Fraction of the patch that was inside the camera image. */
    val coverage: Float,
    /** Standard deviation of the grey levels, 0..1. */
    val contrast: Float,
    /** Mean gradient magnitude, 0..1: how much detail there is to recognise. */
    val texture: Float,
) {
    val quality: Float get() = ((contrast * 4f).coerceIn(0f, 1f) * 0.5f + (texture * 12f).coerceIn(0f, 1f) * 0.5f)
}

/**
 * Builds the visual references used for relocalization.
 *
 * A patch is a square on the real surface, centred where the object is placed. It is sampled from
 * the camera image by projecting every output pixel's world position through the camera, which
 * removes the perspective: the result is the surface as if photographed straight on, with a known
 * physical size. That is exactly what ARCore Augmented Images and ARKit reference images expect.
 */
object ReferencePatch {
    const val RESOLUTION = 360
    const val MIN_SIZE_M = 0.2f
    const val MAX_SIZE_M = 1.0f

    /** Patch frame at [point] on a surface with [normal], oriented so the image is upright for the viewer. */
    fun frameAt(point: Vector3, normal: Vector3, camera: Pose): Pose {
        val y = normal.normalized()
        var x = camera.xAxis - y * (camera.xAxis dot y)
        if (x.length() < 1e-3f) x = Axes.X - y * (Axes.X dot y)
        x = x.normalized()
        val z = (x cross y).normalized()
        return Pose(point, Quaternions.fromBasis(x, y, z))
    }

    /** A patch roughly half as wide as the distance to it, clamped to a sensible range. */
    fun sizeFor(distanceM: Float): Float = (distanceM * 0.5f).coerceIn(MIN_SIZE_M, MAX_SIZE_M)

    fun rectify(frame: CapturedFrame, patch: Pose, sizeM: Float, resolution: Int = RESOLUTION): RectifiedPatch =
        rectify(frame.luma, frame.width, frame.height, frame.rowsBottomUp, frame.camera.viewProjection, patch, sizeM, resolution)

    fun rectify(
        luma: ByteArray, width: Int, height: Int, rowsBottomUp: Boolean,
        viewProjection: FloatArray, patch: Pose, sizeM: Float, resolution: Int = RESOLUTION,
    ): RectifiedPatch {
        val out = ByteArray(resolution * resolution)
        val x = patch.xAxis; val z = patch.zAxis; val c = patch.position
        val clip = FloatArray(4)
        var inside = 0
        var sum = 0.0
        var sumSq = 0.0
        for (v in 0 until resolution) {
            val fz = ((v + 0.5f) / resolution - 0.5f) * sizeM
            for (u in 0 until resolution) {
                val fx = ((u + 0.5f) / resolution - 0.5f) * sizeM
                val px = c.x + x.x * fx + z.x * fz
                val py = c.y + x.y * fx + z.y * fz
                val pz = c.z + x.z * fx + z.z * fz
                Mat4.transform(viewProjection, px, py, pz, 1f, clip)
                var g = 128f
                if (clip[3] > 1e-6f) {
                    val nx = clip[0] / clip[3]
                    val ny = clip[1] / clip[3]
                    val col = (nx + 1f) / 2f * width - 0.5f
                    val row = if (rowsBottomUp) (ny + 1f) / 2f * height - 0.5f else (1f - ny) / 2f * height - 0.5f
                    if (col >= 0f && row >= 0f && col <= width - 1f && row <= height - 1f) {
                        g = bilinear(luma, width, height, col, row)
                        inside++
                    }
                }
                val gi = g.toInt().coerceIn(0, 255)
                out[v * resolution + u] = gi.toByte()
                sum += gi
                sumSq += gi.toDouble() * gi
            }
        }
        val n = (resolution * resolution).toDouble()
        val mean = sum / n
        val std = sqrt((sumSq / n - mean * mean).coerceAtLeast(0.0)) / 255.0
        return RectifiedPatch(out, resolution, inside / n.toFloat(), std.toFloat(), gradientEnergy(out, resolution))
    }

    private fun bilinear(luma: ByteArray, w: Int, h: Int, x: Float, y: Float): Float {
        val x0 = floor(x).toInt().coerceIn(0, w - 1); val y0 = floor(y).toInt().coerceIn(0, h - 1)
        val x1 = (x0 + 1).coerceAtMost(w - 1); val y1 = (y0 + 1).coerceAtMost(h - 1)
        val fx = x - x0; val fy = y - y0
        fun at(xx: Int, yy: Int) = (luma[yy * w + xx].toInt() and 0xFF).toFloat()
        val top = at(x0, y0) * (1 - fx) + at(x1, y0) * fx
        val bottom = at(x0, y1) * (1 - fx) + at(x1, y1) * fx
        return top * (1 - fy) + bottom * fy
    }

    private fun gradientEnergy(g: ByteArray, n: Int): Float {
        var total = 0.0
        var count = 0
        for (y in 1 until n - 1 step 2) for (x in 1 until n - 1 step 2) {
            val gx = (g[y * n + x + 1].toInt() and 0xFF) - (g[y * n + x - 1].toInt() and 0xFF)
            val gy = (g[(y + 1) * n + x].toInt() and 0xFF) - (g[(y - 1) * n + x].toInt() and 0xFF)
            total += sqrt((gx * gx + gy * gy).toDouble())
            count++
        }
        return if (count == 0) 0f else (total / count / 255.0).toFloat()
    }

    /** Shared code rejects plain or partly visible patches before asking the platform. */
    fun isUsable(p: RectifiedPatch): Boolean = p.coverage >= 0.97f && p.contrast >= 0.05f && p.texture >= 0.02f

    /** The object's pivot relative to the patch, stored with the reference. */
    fun objectInReference(patchWorld: Pose, objectWorld: Pose): Pose = patchWorld.relative(objectWorld)

    /** Recognising the patch at [sightingWorld] puts the object at this world pose. */
    fun objectFromSighting(sightingWorld: Pose, objectInReference: Pose): Pose = sightingWorld.compose(objectInReference)
}

// ───────────────────────────── Confidence ─────────────────────────────

object ConfidenceModel {
    /** Below this, a spatial lock is not trusted enough to draw the object at an exact spot. */
    const val EXACT_THRESHOLD = 0.5

    fun forPlacement(tracking: TrackingQuality, hit: HitKind, referenceQuality: Float?): PlacementConfidence {
        val base = when (tracking) {
            TrackingQuality.NORMAL -> 0.78
            TrackingQuality.LIMITED -> 0.42
            TrackingQuality.NONE -> 0.1
        }
        val hitBonus = when (hit) {
            HitKind.PLANE -> 0.12
            HitKind.DEPTH -> 0.06
            HitKind.FEATURE_POINT -> -0.1
            HitKind.NONE -> -0.3
        }
        val ref = (referenceQuality ?: 0f) * 0.08
        return PlacementConfidence((base + hitBonus + ref).coerceIn(0.0, 0.98))
    }

    fun forSighting(referenceQuality: Float, fullTracking: Boolean): PlacementConfidence {
        val raw = 0.55 + 0.35 * referenceQuality.coerceIn(0f, 1f)
        return PlacementConfidence((if (fullTracking) raw else raw * 0.8).coerceIn(0.0, 0.95))
    }

    fun forSpatialMap(): PlacementConfidence = PlacementConfidence(0.9)
}

// ───────────────────────────── Picking and projection ─────────────────────────────

object ScenePicker {
    /** The node's pivot in world space for this frame, or null if its anchor is not known. */
    fun worldPose(node: ArNode, anchors: Map<String, AnchorState>): Pose? {
        val key = node.anchorKey ?: return node.transform.pose
        val a = anchors[key] ?: return null
        return a.pose.compose(node.transform.pose)
    }

    /** The visual centre of a node in world space. */
    fun center(node: ArNode, world: Pose): Vector3 {
        val s = node.transform.uniformScale
        val localY = when (val v = node.visual) {
            is ArVisual.Card -> ArNodeGeometry.cardYRange(node.transform.mount, v.heightM).let { (a, b) -> (a + b) / 2f }
            is ArVisual.Solid -> ArNodeGeometry.solidOffsetY(node.transform.mount, v.extentM)
            is ArVisual.Reticle -> 0f
        }
        return world.position + world.rotation.rotate(Vector3(0f, localY * s, 0f))
    }

    /** The id of the nearest node under a view pixel, ignoring previews and reticles. */
    fun pick(camera: CameraView, xPx: Float, yPx: Float, nodes: List<ArNode>, anchors: Map<String, AnchorState>): String? {
        val ray = camera.rayThrough(xPx, yPx) ?: return null
        var best: Pair<String, Float>? = null
        for (node in nodes) {
            if (node.ghosted || node.visual is ArVisual.Reticle) continue
            val world = worldPose(node, anchors) ?: continue
            val s = node.transform.uniformScale
            val t = when (val v = node.visual) {
                is ArVisual.Card -> {
                    val (y0, y1) = ArNodeGeometry.cardYRange(node.transform.mount, v.heightM)
                    // A small margin makes thin cards easier to hit with a finger.
                    RayMath.intersectRect(ray, world, s, v.widthM / 2f * 1.1f, y0 - 0.02f, y1 + 0.02f)
                }
                is ArVisual.Solid -> {
                    val r = 0.5f * v.extentM.length() * s
                    RayMath.intersectSphere(ray, center(node, world), r)
                }
                is ArVisual.Reticle -> null
            } ?: continue
            if (best == null || t < best.second) best = node.id to t
        }
        return best?.first
    }

    /** Where a floating label for the node belongs: just above its top, along its own up axis. */
    fun labelPoint(node: ArNode, world: Pose): Vector3 {
        val s = node.transform.uniformScale
        val top = when (val v = node.visual) {
            is ArVisual.Card -> ArNodeGeometry.cardYRange(node.transform.mount, v.heightM).second
            is ArVisual.Solid -> ArNodeGeometry.solidOffsetY(node.transform.mount, v.extentM) + v.extentM.y / 2f
            is ArVisual.Reticle -> 0f
        }
        val up = world.rotation.rotate(Vector3(0f, 1f, 0f))
        // A card lying flat has its "top" edge on the table: lift the label off the surface instead.
        val lift = if (node.transform.mount == MountStyle.FLUSH && abs(up.y) < 0.5f) {
            Vector3(0f, 0.06f, 0f)
        } else Vector3(0f, 0f, 0f)
        return world.position + world.rotation.rotate(Vector3(0f, top * s + LABEL_GAP_M, 0f)) + lift
    }

    const val LABEL_GAP_M = 0.03f

    fun screenPosition(camera: CameraView, node: ArNode, anchors: Map<String, AnchorState>): ScreenPoint? {
        val world = worldPose(node, anchors) ?: return null
        return camera.project(center(node, world))
    }
}

// ───────────────────────────── GPU meshes ─────────────────────────────

object RenderMeshes {
    private val cache = HashMap<String, RenderMesh>()

    /** A unit cube (-0.5..0.5) with flat normals: photo frames, canvas boards and waveform bars. */
    val unitBox: RenderMesh by lazy { build("unit-box", PrimitiveMeshes.build(com.ghostnotes.shared.domain.model.PrimitiveShape.CUBE)) }

    fun forModel(model: Model3D): RenderMesh {
        val key = "primitive:${model.shape.name}"
        return cache.getOrPut(key) { build(key, PrimitiveMeshes.build(model.shape, 32)) }
    }

    /** Size of the model along x, y, z in metres: its largest side is [Model3D.sizeCm]. */
    fun extent(model: Model3D): Vector3 {
        val largest = max(model.scaleX, max(model.scaleY, model.scaleZ)).coerceAtLeast(0.01f)
        val k = model.sizeCm / 100f / largest
        return Vector3(model.scaleX * k, model.scaleY * k, model.scaleZ * k)
    }

    /**
     * Expands [mesh] to per-corner positions and normals. Corner normals average the normals of the
     * faces sharing that vertex within [creaseDeg], so curved shapes look smooth and edges stay sharp.
     * The shader turns normals towards the viewer, so the meshes' winding does not matter.
     */
    fun build(key: String, mesh: Mesh, creaseDeg: Float = 40f, cornerColors: FloatArray? = null): RenderMesh {
        val v = mesh.vertices
        val tris = mesh.triangles
        val faceCount = tris.size / 3
        val faceNormals = Array(faceCount) { f ->
            val a = vec(v, tris[f * 3]); val b = vec(v, tris[f * 3 + 1]); val c = vec(v, tris[f * 3 + 2])
            (b - a) cross (c - a) // length = 2 × area, so larger faces weigh more
        }
        val facesOfVertex = HashMap<Int, MutableList<Int>>()
        // Vertices at the same position (e.g. separate seam vertices) are treated as one for smoothing.
        val positionKey = IntArray(mesh.vertexCount)
        val byPosition = HashMap<Triple<Int, Int, Int>, Int>()
        for (i in 0 until mesh.vertexCount) {
            val k = Triple((v[i * 3] * 1e4f).toInt(), (v[i * 3 + 1] * 1e4f).toInt(), (v[i * 3 + 2] * 1e4f).toInt())
            positionKey[i] = byPosition.getOrPut(k) { i }
        }
        for (f in 0 until faceCount) for (k in 0 until 3) facesOfVertex.getOrPut(positionKey[tris[f * 3 + k]]) { ArrayList() } += f
        val cosCrease = cos(Quaternions.degToRad(creaseDeg))
        val out = FloatArray(faceCount * 3 * 6)
        var o = 0
        for (f in 0 until faceCount) {
            val fn = faceNormals[f].normalized()
            for (k in 0 until 3) {
                val vi = tris[f * 3 + k]
                var acc = Vector3.ZERO
                for (other in facesOfVertex[positionKey[vi]].orEmpty()) {
                    val on = faceNormals[other]
                    val onN = on.normalized()
                    // Faces wound the other way still count, with their normal flipped.
                    val d = onN dot fn
                    if (abs(d) >= cosCrease) acc += if (d >= 0) on else -on
                }
                // Degenerate triangles (e.g. at the poles of a capsule) have no normal of their own:
                // borrow the neighbours', or point away from the centre as a last resort.
                if (acc == Vector3.ZERO) for (other in facesOfVertex[positionKey[vi]].orEmpty()) acc += faceNormals[other]
                if (acc.normalized() == Vector3.ZERO) acc = vec(v, vi)
                val n = acc.normalized().takeIf { it != Vector3.ZERO } ?: Axes.UP
                out[o++] = v[vi * 3]; out[o++] = v[vi * 3 + 1]; out[o++] = v[vi * 3 + 2]
                out[o++] = n.x; out[o++] = n.y; out[o++] = n.z
            }
        }
        return RenderMesh(key, out, cornerColors?.takeIf { it.size == faceCount * 9 })
    }

    private fun vec(v: FloatArray, i: Int) = Vector3(v[i * 3], v[i * 3 + 1], v[i * 3 + 2])
}
