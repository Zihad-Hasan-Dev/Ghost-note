package com.ghostnotes.shared.domain.spatial

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * Rigid-body maths for the AR layer. Conventions match ARCore and ARKit:
 *  - right-handed, metres, +Y is up (gravity-aligned world frames);
 *  - quaternions are (x, y, z, w) and rotate vectors as q·v·q⁻¹;
 *  - matrices are 4×4 column-major FloatArrays (OpenGL layout);
 *  - `a.compose(b)` is "b expressed in a's frame", i.e. the matrix product A·B, like ARCore's Pose.compose.
 * Everything here is pure and unit-tested, so the native engines only move data in and out.
 */

// ───────────────────────────── Vectors ─────────────────────────────

operator fun Vector3.times(s: Float) = Vector3(x * s, y * s, z * s)
operator fun Vector3.unaryMinus() = Vector3(-x, -y, -z)
infix fun Vector3.dot(o: Vector3): Float = x * o.x + y * o.y + z * o.z
infix fun Vector3.cross(o: Vector3) = Vector3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
fun Vector3.normalized(): Vector3 {
    val l = length()
    return if (l < 1e-9f) Vector3.ZERO else Vector3(x / l, y / l, z / l)
}
fun Vector3.distanceTo(o: Vector3): Float = (this - o).length()

/** This vector with its vertical (Y) component removed. */
fun Vector3.horizontal() = Vector3(x, 0f, z)

object Axes {
    val UP = Vector3(0f, 1f, 0f)
    val X = Vector3(1f, 0f, 0f)
    val Z = Vector3(0f, 0f, 1f)
}

// ───────────────────────────── Quaternions ─────────────────────────────

operator fun Quaternion.times(o: Quaternion) = Quaternion(
    x = w * o.x + x * o.w + y * o.z - z * o.y,
    y = w * o.y - x * o.z + y * o.w + z * o.x,
    z = w * o.z + x * o.y - y * o.x + z * o.w,
    w = w * o.w - x * o.x - y * o.y - z * o.z,
)

fun Quaternion.conjugate() = Quaternion(-x, -y, -z, w)

/** Rotates [v] by this (unit) quaternion. */
fun Quaternion.rotate(v: Vector3): Vector3 {
    val u = Vector3(x, y, z)
    val t = (u cross v) * 2f
    return v + t * w + (u cross t)
}

/** The angle between two orientations, in radians (0..π). */
fun Quaternion.angleTo(o: Quaternion): Float {
    val d = abs(x * o.x + y * o.y + z * o.z + w * o.w).coerceAtMost(1f)
    return (2.0 * acos(d.toDouble())).toFloat()
}

object Quaternions {
    fun axisAngle(axis: Vector3, radians: Float): Quaternion {
        val a = axis.normalized()
        val s = sin(radians / 2f)
        return Quaternion(a.x * s, a.y * s, a.z * s, cos(radians / 2f)).normalized()
    }

    /** The rotation whose columns are the orthonormal right-handed axes [xAxis], [yAxis], [zAxis]. */
    fun fromBasis(xAxis: Vector3, yAxis: Vector3, zAxis: Vector3): Quaternion {
        val m00 = xAxis.x; val m10 = xAxis.y; val m20 = xAxis.z
        val m01 = yAxis.x; val m11 = yAxis.y; val m21 = yAxis.z
        val m02 = zAxis.x; val m12 = zAxis.y; val m22 = zAxis.z
        val trace = m00 + m11 + m22
        val q = if (trace > 0f) {
            val s = sqrt(trace + 1f) * 2f
            Quaternion((m21 - m12) / s, (m02 - m20) / s, (m10 - m01) / s, 0.25f * s)
        } else if (m00 > m11 && m00 > m22) {
            val s = sqrt(1f + m00 - m11 - m22) * 2f
            Quaternion(0.25f * s, (m01 + m10) / s, (m02 + m20) / s, (m21 - m12) / s)
        } else if (m11 > m22) {
            val s = sqrt(1f + m11 - m00 - m22) * 2f
            Quaternion((m01 + m10) / s, 0.25f * s, (m12 + m21) / s, (m02 - m20) / s)
        } else {
            val s = sqrt(1f + m22 - m00 - m11) * 2f
            Quaternion((m02 + m20) / s, (m12 + m21) / s, 0.25f * s, (m10 - m01) / s)
        }
        return q.normalized()
    }

    fun degToRad(d: Float): Float = (d * PI / 180.0).toFloat()
}

/** Yaw of [q] around world up, in radians: the heading of its local +Z axis. */
fun Quaternion.yawRadians(): Float {
    val f = rotate(Axes.Z)
    return atan2(f.x, f.z)
}

// ───────────────────────────── Poses ─────────────────────────────

val Pose.xAxis: Vector3 get() = rotation.rotate(Axes.X)
val Pose.yAxis: Vector3 get() = rotation.rotate(Axes.UP)
val Pose.zAxis: Vector3 get() = rotation.rotate(Axes.Z)

/** The pose [other] (given in this pose's frame) expressed in this pose's parent frame. */
fun Pose.compose(other: Pose) = Pose(position + rotation.rotate(other.position), (rotation * other.rotation).normalized())

fun Pose.inverse(): Pose {
    val inv = rotation.conjugate()
    return Pose(-inv.rotate(position), inv)
}

fun Pose.transformPoint(p: Vector3): Vector3 = position + rotation.rotate(p)

/** [world] expressed relative to this pose: `this⁻¹ ∘ world`. */
fun Pose.relative(world: Pose): Pose = inverse().compose(world)

fun Pose.translated(delta: Vector3) = copy(position = position + delta)

/** Rotates this pose by [rotation] about the world-space axis through its own position. */
fun Pose.rotatedAboutOwnPosition(axis: Vector3, radians: Float) =
    copy(rotation = (Quaternions.axisAngle(axis, radians) * rotation).normalized())

/** Column-major 4×4 matrix of this pose with an optional non-uniform scale. */
fun Pose.toMatrix(scale: Vector3 = Vector3.ONE, out: FloatArray = FloatArray(16)): FloatArray {
    val (qx, qy, qz, qw) = rotation
    val xx = qx * qx; val yy = qy * qy; val zz = qz * qz
    val xy = qx * qy; val xz = qx * qz; val yz = qy * qz
    val wx = qw * qx; val wy = qw * qy; val wz = qw * qz
    out[0] = (1 - 2 * (yy + zz)) * scale.x; out[1] = 2 * (xy + wz) * scale.x; out[2] = 2 * (xz - wy) * scale.x; out[3] = 0f
    out[4] = 2 * (xy - wz) * scale.y; out[5] = (1 - 2 * (xx + zz)) * scale.y; out[6] = 2 * (yz + wx) * scale.y; out[7] = 0f
    out[8] = 2 * (xz + wy) * scale.z; out[9] = 2 * (yz - wx) * scale.z; out[10] = (1 - 2 * (xx + yy)) * scale.z; out[11] = 0f
    out[12] = position.x; out[13] = position.y; out[14] = position.z; out[15] = 1f
    return out
}

object Poses {
    /** The pose of a rigid (unscaled) column-major matrix. */
    fun fromMatrix(m: FloatArray): Pose {
        val x = Vector3(m[0], m[1], m[2]).normalized()
        val y = Vector3(m[4], m[5], m[6]).normalized()
        val z = Vector3(m[8], m[9], m[10]).normalized()
        return Pose(Vector3(m[12], m[13], m[14]), Quaternions.fromBasis(x, y, z))
    }

    /** True when two poses are within [meters] and [radians] of each other. */
    fun approxEqual(a: Pose, b: Pose, meters: Float = 1e-3f, radians: Float = 1e-3f): Boolean =
        a.position.distanceTo(b.position) <= meters && a.rotation.angleTo(b.rotation) <= radians
}

// ───────────────────────────── 4×4 matrices ─────────────────────────────

object Mat4 {
    fun identity(out: FloatArray = FloatArray(16)): FloatArray {
        for (i in 0 until 16) out[i] = if (i % 5 == 0) 1f else 0f
        return out
    }

    /** out = a · b (column-major). [out] must not alias [a] or [b]. */
    fun multiply(a: FloatArray, b: FloatArray, out: FloatArray = FloatArray(16)): FloatArray {
        for (c in 0 until 4) for (r in 0 until 4) {
            var s = 0f
            for (k in 0 until 4) s += a[k * 4 + r] * b[c * 4 + k]
            out[c * 4 + r] = s
        }
        return out
    }

    /** a · (x, y, z, w) as a FloatArray of 4. */
    fun transform(a: FloatArray, x: Float, y: Float, z: Float, w: Float = 1f, out: FloatArray = FloatArray(4)): FloatArray {
        for (r in 0 until 4) out[r] = a[r] * x + a[4 + r] * y + a[8 + r] * z + a[12 + r] * w
        return out
    }

    fun scale(sx: Float, sy: Float, sz: Float): FloatArray = identity().also { it[0] = sx; it[5] = sy; it[10] = sz }

    fun translation(x: Float, y: Float, z: Float): FloatArray = identity().also { it[12] = x; it[13] = y; it[14] = z }

    /** General inverse, or null if the matrix is singular. */
    fun invert(m: FloatArray): FloatArray? {
        val inv = FloatArray(16)
        inv[0] = m[5] * m[10] * m[15] - m[5] * m[11] * m[14] - m[9] * m[6] * m[15] + m[9] * m[7] * m[14] + m[13] * m[6] * m[11] - m[13] * m[7] * m[10]
        inv[4] = -m[4] * m[10] * m[15] + m[4] * m[11] * m[14] + m[8] * m[6] * m[15] - m[8] * m[7] * m[14] - m[12] * m[6] * m[11] + m[12] * m[7] * m[10]
        inv[8] = m[4] * m[9] * m[15] - m[4] * m[11] * m[13] - m[8] * m[5] * m[15] + m[8] * m[7] * m[13] + m[12] * m[5] * m[11] - m[12] * m[7] * m[9]
        inv[12] = -m[4] * m[9] * m[14] + m[4] * m[10] * m[13] + m[8] * m[5] * m[14] - m[8] * m[6] * m[13] - m[12] * m[5] * m[10] + m[12] * m[6] * m[9]
        inv[1] = -m[1] * m[10] * m[15] + m[1] * m[11] * m[14] + m[9] * m[2] * m[15] - m[9] * m[3] * m[14] - m[13] * m[2] * m[11] + m[13] * m[3] * m[10]
        inv[5] = m[0] * m[10] * m[15] - m[0] * m[11] * m[14] - m[8] * m[2] * m[15] + m[8] * m[3] * m[14] + m[12] * m[2] * m[11] - m[12] * m[3] * m[10]
        inv[9] = -m[0] * m[9] * m[15] + m[0] * m[11] * m[13] + m[8] * m[1] * m[15] - m[8] * m[3] * m[13] - m[12] * m[1] * m[11] + m[12] * m[3] * m[9]
        inv[13] = m[0] * m[9] * m[14] - m[0] * m[10] * m[13] - m[8] * m[1] * m[14] + m[8] * m[2] * m[13] + m[12] * m[1] * m[10] - m[12] * m[2] * m[9]
        inv[2] = m[1] * m[6] * m[15] - m[1] * m[7] * m[14] - m[5] * m[2] * m[15] + m[5] * m[3] * m[14] + m[13] * m[2] * m[7] - m[13] * m[3] * m[6]
        inv[6] = -m[0] * m[6] * m[15] + m[0] * m[7] * m[14] + m[4] * m[2] * m[15] - m[4] * m[3] * m[14] - m[12] * m[2] * m[7] + m[12] * m[3] * m[6]
        inv[10] = m[0] * m[5] * m[15] - m[0] * m[7] * m[13] - m[4] * m[1] * m[15] + m[4] * m[3] * m[13] + m[12] * m[1] * m[7] - m[12] * m[3] * m[5]
        inv[14] = -m[0] * m[5] * m[14] + m[0] * m[6] * m[13] + m[4] * m[1] * m[14] - m[4] * m[2] * m[13] - m[12] * m[1] * m[6] + m[12] * m[2] * m[5]
        inv[3] = -m[1] * m[6] * m[11] + m[1] * m[7] * m[10] + m[5] * m[2] * m[11] - m[5] * m[3] * m[10] - m[9] * m[2] * m[7] + m[9] * m[3] * m[6]
        inv[7] = m[0] * m[6] * m[11] - m[0] * m[7] * m[10] - m[4] * m[2] * m[11] + m[4] * m[3] * m[10] + m[8] * m[2] * m[7] - m[8] * m[3] * m[6]
        inv[11] = -m[0] * m[5] * m[11] + m[0] * m[7] * m[9] + m[4] * m[1] * m[11] - m[4] * m[3] * m[9] - m[8] * m[1] * m[7] + m[8] * m[3] * m[5]
        inv[15] = m[0] * m[5] * m[10] - m[0] * m[6] * m[9] - m[4] * m[1] * m[10] + m[4] * m[2] * m[9] + m[8] * m[1] * m[6] - m[8] * m[2] * m[5]
        val det = m[0] * inv[0] + m[1] * inv[4] + m[2] * inv[8] + m[3] * inv[12]
        if (abs(det) < 1e-12f) return null
        val d = 1f / det
        for (i in 0 until 16) inv[i] *= d
        return inv
    }

    /** A standard OpenGL perspective projection (used by tests and by the iOS snapshot maths). */
    fun perspective(fovYRadians: Float, aspect: Float, near: Float, far: Float): FloatArray {
        val f = 1f / kotlin.math.tan(fovYRadians / 2f)
        return FloatArray(16).also {
            it[0] = f / aspect; it[5] = f
            it[10] = (far + near) / (near - far); it[11] = -1f
            it[14] = 2f * far * near / (near - far)
        }
    }
}

// ───────────────────────────── Rays and screen projection ─────────────────────────────

data class Ray(val origin: Vector3, val direction: Vector3) {
    fun at(t: Float) = origin + direction * t
}

/** The camera of one AR frame, as the native engine reported it. */
data class CameraView(
    /** World → camera (column-major). */
    val viewMatrix: FloatArray,
    /** Camera → clip (column-major), for the current viewport. */
    val projectionMatrix: FloatArray,
    val viewportWidth: Int,
    val viewportHeight: Int,
    val cameraPose: Pose,
) {
    val viewProjection: FloatArray by lazy { Mat4.multiply(projectionMatrix, viewMatrix) }
    private val inverseViewProjection: FloatArray? by lazy { Mat4.invert(viewProjection) }

    /** The world-space ray through a view pixel (origin top-left). */
    fun rayThrough(xPx: Float, yPx: Float): Ray? {
        val inv = inverseViewProjection ?: return null
        val nx = 2f * xPx / viewportWidth - 1f
        val ny = 1f - 2f * yPx / viewportHeight
        val near = Mat4.transform(inv, nx, ny, -1f)
        val far = Mat4.transform(inv, nx, ny, 1f)
        if (near[3] == 0f || far[3] == 0f) return null
        val a = Vector3(near[0] / near[3], near[1] / near[3], near[2] / near[3])
        val b = Vector3(far[0] / far[3], far[1] / far[3], far[2] / far[3])
        return Ray(a, (b - a).normalized())
    }

    /** View pixel (origin top-left) of a world point, or null if it is behind the camera. */
    fun project(p: Vector3): ScreenPoint? {
        val c = Mat4.transform(viewProjection, p.x, p.y, p.z)
        if (c[3] <= 1e-6f) return null
        val nx = c[0] / c[3]; val ny = c[1] / c[3]
        return ScreenPoint((nx + 1f) / 2f * viewportWidth, (1f - ny) / 2f * viewportHeight, c[3])
    }

    override fun equals(other: Any?) = this === other
    override fun hashCode() = cameraPose.hashCode()
}

/** [depth] is the clip-space w, i.e. the distance along the view direction in metres. */
data class ScreenPoint(val x: Float, val y: Float, val depth: Float)

object RayMath {
    /** Distance along [ray] to the plane through [point] with [normal], or null if parallel or behind. */
    fun intersectPlane(ray: Ray, point: Vector3, normal: Vector3): Float? {
        val denom = normal dot ray.direction
        if (abs(denom) < 1e-6f) return null
        val t = ((point - ray.origin) dot normal) / denom
        return if (t >= 0f) t else null
    }

    fun intersectSphere(ray: Ray, center: Vector3, radius: Float): Float? {
        val oc = ray.origin - center
        val b = oc dot ray.direction
        val c = (oc dot oc) - radius * radius
        val disc = b * b - c
        if (disc < 0f) return null
        val s = sqrt(disc)
        val t0 = -b - s
        val t1 = -b + s
        return when {
            t0 >= 0f -> t0
            t1 >= 0f -> t1
            else -> null
        }
    }

    /**
     * Intersects [ray] with a rectangle lying in the local XY plane of [pose] (its normal is local +Z),
     * spanning x in ±[halfWidth] and y in [yMin]..[yMax] before [scale] is applied.
     */
    fun intersectRect(ray: Ray, pose: Pose, scale: Float, halfWidth: Float, yMin: Float, yMax: Float): Float? {
        val inv = pose.inverse()
        val o = inv.transformPoint(ray.origin) * (1f / scale)
        val d = inv.rotation.rotate(ray.direction) * (1f / scale)
        if (abs(d.z) < 1e-6f) return null
        val tLocal = -o.z / d.z
        if (tLocal < 0f) return null
        val hx = o.x + d.x * tLocal
        val hy = o.y + d.y * tLocal
        if (abs(hx) > halfWidth || hy < yMin || hy > yMax) return null
        // tLocal is in units of the scaled direction, which still has length 1 in world space.
        return tLocal
    }

    fun maxComponent(v: Vector3) = max(abs(v.x), max(abs(v.y), abs(v.z)))
}
