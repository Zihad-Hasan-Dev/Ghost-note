package com.ghostnotes.shared.domain.spatial

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * COMPASS. The geographic layer only knows "the ghost is 18 m to the north-east of me". To show
 * that in the camera view, the direction the camera is facing must be known in geographic terms,
 * which AR tracking cannot tell (its world frame has an arbitrary heading). The device compass can,
 * roughly (±10–40°). Everything shown from it is marked approximate and drawn with its uncertainty.
 */

/** Where the back camera is pointing, in degrees clockwise from true north. */
data class DeviceHeading(
    val trueHeadingDeg: Double,
    /** Estimated error, in degrees (one side). */
    val accuracyDeg: Double,
    val timestampMillis: Long,
)

object CompassMath {
    /** Wraps any angle into 0..360. */
    fun normalizeDeg(d: Double): Double = ((d % 360.0) + 360.0) % 360.0

    /** Wraps any angle into -180..180. */
    fun signedDeg(d: Double): Double {
        val n = normalizeDeg(d)
        return if (n > 180.0) n - 360.0 else n
    }

    /** Where a geographic bearing lies relative to the camera: 0 ahead, +90 to the right, ±180 behind. */
    fun relativeBearing(bearingDeg: Double, headingDeg: Double): Double = signedDeg(bearingDeg - headingDeg)

    /**
     * The heading of the back camera from a rotation matrix that maps device coordinates to the
     * East-North-Up world frame (row-major 3×3, Android's `getRotationMatrixFromVector` layout).
     * The camera looks along the device's −Z axis. When the phone lies almost flat, that axis points
     * at the ground and its direction is unstable, so the top of the device (+Y) is used instead.
     * [declinationDeg] turns magnetic north into true north (east positive).
     */
    fun cameraHeadingDeg(r: FloatArray, declinationDeg: Double = 0.0): Double? {
        require(r.size >= 9) { "3×3 matrix expected" }
        // Device axis k in world coordinates is column k: (r[k], r[3 + k], r[6 + k]).
        val camEast = -r[2].toDouble()
        val camNorth = -r[5].toDouble()
        val camHorizontal = sqrt(camEast * camEast + camNorth * camNorth)
        val (east, north) = if (camHorizontal >= FLAT_THRESHOLD) camEast to camNorth else r[1].toDouble() to r[4].toDouble()
        if (sqrt(east * east + north * north) < 1e-6) return null
        return normalizeDeg(atan2(east, north) * 180.0 / PI + declinationDeg)
    }

    /**
     * How sure a direction to a ghost is: the compass error plus the angle the combined GPS error
     * covers at that distance. 180 means "no idea": the ghost may be anywhere around the user.
     */
    fun angularUncertaintyDeg(distanceM: Double, positionUncertaintyM: Double, headingAccuracyDeg: Double): Double {
        if (distanceM <= positionUncertaintyM) return 180.0
        val gps = atan2(positionUncertaintyM, distanceM) * 180.0 / PI
        return (gps + headingAccuracyDeg).coerceIn(0.0, 180.0)
    }

    /** Below this horizontal length the camera axis is treated as pointing straight down/up. */
    const val FLAT_THRESHOLD = 0.35
}

/**
 * Low-pass filter for compass headings that handles the 359° → 0° wrap (it averages unit vectors,
 * not raw angles). [alpha] 1 = no smoothing.
 */
class HeadingSmoother(private val alpha: Double = 0.2) {
    private var x = 0.0
    private var y = 0.0
    private var initialized = false

    fun add(headingDeg: Double): Double {
        val r = headingDeg * PI / 180.0
        if (!initialized) {
            x = cos(r); y = sin(r); initialized = true
        } else {
            x += alpha * (cos(r) - x)
            y += alpha * (sin(r) - y)
        }
        return CompassMath.normalizeDeg(atan2(y, x) * 180.0 / PI)
    }

    fun reset() { initialized = false }

    /** How much the recent headings agree: 1 steady, near 0 spinning. */
    val steadiness: Double get() = if (!initialized) 0.0 else sqrt(x * x + y * y).coerceIn(0.0, 1.0)

    companion object {
        /** True when two headings differ by less than [tolerance] degrees. */
        fun close(a: Double, b: Double, tolerance: Double) = abs(CompassMath.signedDeg(a - b)) <= tolerance
    }
}
