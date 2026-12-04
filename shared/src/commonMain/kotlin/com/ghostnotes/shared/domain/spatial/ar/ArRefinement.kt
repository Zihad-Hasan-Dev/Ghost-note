package com.ghostnotes.shared.domain.spatial.ar

import com.ghostnotes.shared.domain.spatial.Pose
import com.ghostnotes.shared.domain.spatial.Quaternion
import com.ghostnotes.shared.domain.spatial.Vector3
import com.ghostnotes.shared.domain.spatial.angleTo
import com.ghostnotes.shared.domain.spatial.distanceTo
import kotlin.math.exp
import kotlin.math.max

/**
 * Phase 10 AR refinements that do not depend on a platform. The ARCore GLSL in `ArCoreRenderer` mirrors
 * [DepthOcclusion] line for line; this copy is what the tests check.
 */

/** Depth-based occlusion: how much of a ghost's pixel is in front of the real surface the camera measured there. */
object DepthOcclusion {
    /** Below this, depth images are noise (ARCore: 0 means "no estimate"). */
    const val MIN_VALID_MM = 1

    /** ARCore DEPTH16: little-endian millimetres. */
    fun decodeMm(lo: Int, hi: Int): Int = (lo and 0xFF) or ((hi and 0xFF) shl 8)

    /**
     * Soft band around the real surface. Depth gets noisier with distance, so the band grows with it: 6 cm at
     * arm's length, 3 % of the distance further away.
     */
    fun toleranceM(virtualDepthM: Float): Float = max(0.06f, 0.03f * virtualDepthM)

    /** 1 = fully visible, 0 = hidden. Unknown depth never hides anything. */
    fun visibility(virtualDepthM: Float, realDepthMm: Int): Float {
        if (realDepthMm < MIN_VALID_MM) return 1f
        val real = realDepthMm / 1000f
        return ((real - virtualDepthM) / toleranceM(virtualDepthM) + 0.5f).coerceIn(0f, 1f)
    }

    /** View-space distance from the depth-buffer value (0..1) of a perspective projection with [near]/[far]. */
    fun linearDepth(windowZ: Float, near: Float, far: Float): Float {
        val ndc = windowZ * 2f - 1f
        return (2f * near * far) / (far + near - ndc * (far - near))
    }

    /**
     * The depth image covers the camera image; the screen shows a crop/rotation of it. [cornerUv] are the camera
     * texture coordinates of the screen corners in the order (−1,−1), (1,−1), (−1,1), (1,1) (what ARCore's
     * `transformCoordinates2d` returns for the background quad). [sx], [sy] are 0..1 from the bottom-left.
     */
    fun screenToDepthUv(cornerUv: FloatArray, sx: Float, sy: Float): Pair<Float, Float> {
        fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
        val bu = lerp(cornerUv[0], cornerUv[2], sx); val bv = lerp(cornerUv[1], cornerUv[3], sx)
        val tu = lerp(cornerUv[4], cornerUv[6], sx); val tv = lerp(cornerUv[5], cornerUv[7], sx)
        return lerp(bu, tu, sy) to lerp(bv, tv, sy)
    }
}

/**
 * Light estimates arrive every frame and jump with auto-exposure; applied raw, ghosts flicker. This follows them
 * with a short time constant, and takes the first valid estimate as it is.
 */
object LightSmoother {
    const val TIME_CONSTANT_MS = 300f

    fun step(previous: LightEstimate, next: LightEstimate, dtMs: Float): LightEstimate {
        if (!next.valid) return previous
        if (!previous.valid || dtMs <= 0f) return next
        val k = 1f - exp(-dtMs / TIME_CONSTANT_MS)
        fun mix(a: Float, b: Float) = a + (b - a) * k
        fun mix(a: Vector3, b: Vector3) = Vector3(mix(a.x, b.x), mix(a.y, b.y), mix(a.z, b.z))
        val dir = mix(previous.mainLightDirection, next.mainLightDirection)
        val len = kotlin.math.sqrt(dir.x * dir.x + dir.y * dir.y + dir.z * dir.z)
        return LightEstimate(
            valid = true,
            ambientIntensity = mix(previous.ambientIntensity, next.ambientIntensity),
            ambientColor = mix(previous.ambientColor, next.ambientColor),
            mainLightDirection = if (len > 1e-4f) Vector3(dir.x / len, dir.y / len, dir.z / len) else next.mainLightDirection,
            mainLightIntensity = mix(previous.mainLightIntensity, next.mainLightIntensity),
        )
    }
}

/** One camera configuration the AR runtime offers (ARCore `CameraConfig`). */
data class CameraOption(
    val id: Int,
    val imageWidth: Int,
    val imageHeight: Int,
    val textureWidth: Int,
    val textureHeight: Int,
    val maxFps: Int,
    val usesDepthSensor: Boolean,
    val backFacing: Boolean = true,
)

/**
 * Picks the camera configuration: the back camera; a depth sensor (time-of-flight) when the phone has one, because
 * it makes depth, occlusion and placement on bare walls far better; 30 fps over 60 (half the camera and GPU work,
 * AR tracking does not need more); the largest CPU image up to [maxImagePx] (tracking and saved reference images)
 * and the largest preview texture up to 1920 px (sharper camera picture without wasting memory).
 */
object CameraConfigChooser {
    fun choose(options: List<CameraOption>, maxImagePx: Int): CameraOption? {
        val back = options.filter { it.backFacing }.ifEmpty { options }
        return back.maxWithOrNull(
            compareBy<CameraOption> { if (it.usesDepthSensor) 1 else 0 }
                .thenBy { if (it.maxFps in 1..30) 1 else 0 }
                .thenBy { val long = max(it.imageWidth, it.imageHeight); if (long <= maxImagePx) long else -long }
                .thenBy { val long = max(it.textureWidth, it.textureHeight); if (long <= 1920) long else -long }
                .thenBy { -it.id },
        )
    }
}

/**
 * Relocalising from a saved surface image used to trust the very first frame the image was recognised in, which is
 * the least accurate one (the image is small, at the edge, half in view). The ghost now waits until the sighting has
 * been seen [MIN_SAMPLES] times without moving more than [MAX_SPREAD_M] / [MAX_SPREAD_DEG], and is placed at the
 * average. A sighting that moves restarts the wait from there.
 */
class SightingStabilizer {
    private class Window(val samples: ArrayList<Pose> = ArrayList())
    private val windows = HashMap<String, Window>()

    /** Adds a sighting of [key]. Returns the averaged pose once it is steady, else null. */
    fun add(key: String, pose: Pose): Pose? {
        val w = windows.getOrPut(key) { Window() }
        val first = w.samples.firstOrNull()
        if (first != null && (first.position.distanceTo(pose.position) > MAX_SPREAD_M || first.rotation.angleTo(pose.rotation) > MAX_SPREAD_RAD)) {
            w.samples.clear()
        }
        w.samples += pose
        if (w.samples.size > MAX_SAMPLES) w.samples.removeAt(0)
        return if (w.samples.size >= MIN_SAMPLES) average(w.samples) else null
    }

    fun forget(key: String) { windows.remove(key) }
    fun clear() = windows.clear()
    val pending: Set<String> get() = windows.keys

    companion object {
        const val MIN_SAMPLES = 3
        const val MAX_SAMPLES = 8
        const val MAX_SPREAD_M = 0.03f
        const val MAX_SPREAD_DEG = 6f
        private const val MAX_SPREAD_RAD = MAX_SPREAD_DEG * kotlin.math.PI.toFloat() / 180f

        fun average(poses: List<Pose>): Pose {
            var x = 0f; var y = 0f; var z = 0f
            var qx = 0f; var qy = 0f; var qz = 0f; var qw = 0f
            val ref = poses.first().rotation
            for (p in poses) {
                x += p.position.x; y += p.position.y; z += p.position.z
                val q = p.rotation
                // q and −q are the same rotation: add them on the same side.
                val s = if (q.x * ref.x + q.y * ref.y + q.z * ref.z + q.w * ref.w < 0f) -1f else 1f
                qx += s * q.x; qy += s * q.y; qz += s * q.z; qw += s * q.w
            }
            val n = poses.size.toFloat()
            return Pose(Vector3(x / n, y / n, z / n), Quaternion(qx / n, qy / n, qz / n, qw / n).normalized())
        }
    }
}

/** Phase 10 battery: the AR view pauses itself after this long without a touch (not while placing a ghost). */
object ArIdlePolicy {
    /** No touch, no new ghost in view and no placement in progress for this long → the camera pauses. */
    const val IDLE_PAUSE_MS = 3L * 60_000

    fun shouldPause(lastInteractionMs: Long, nowMs: Long, placing: Boolean): Boolean =
        !placing && nowMs - lastInteractionMs >= IDLE_PAUSE_MS
}
