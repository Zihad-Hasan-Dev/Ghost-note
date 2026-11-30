package com.ghostnotes.shared.domain.map

import com.ghostnotes.shared.domain.spatial.CompassMath
import com.ghostnotes.shared.domain.spatial.DeviceHeading
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.domain.spatial.GeoFix
import com.ghostnotes.shared.domain.spatial.GeoMath
import kotlin.math.ceil

enum class GuidePhase {
    /** No GPS fix yet. */
    NO_FIX,
    /** Keep walking. */
    FAR,
    /** Within AR range: the camera can take over. */
    NEAR,
    /** As close as GPS can tell. */
    ARRIVED,
}

/**
 * Straight-line guidance to a saved position ("as the crow flies"; there is no offline routing).
 * [relativeDeg] is where to point the arrow: the target's bearing minus the way the phone faces,
 * so 0 = straight ahead, 90 = to the right. It is null without a compass reading.
 */
data class Guidance(
    val phase: GuidePhase,
    val distanceM: Double = 0.0,
    val bearingDeg: Double = 0.0,
    val relativeDeg: Double? = null,
    /** Combined GPS error of the saved position and the current fix. */
    val uncertaintyM: Double = 0.0,
    /** Uncertainty of the arrow direction in degrees, or null if unknown. */
    val directionUncertaintyDeg: Double? = null,
    val walkingMinutes: Int = 0,
)

object GuidanceModel {
    const val WALKING_SPEED_MPS = 1.35
    const val AR_RANGE_M = 60.0
    const val MIN_ARRIVAL_M = 12.0

    fun compute(fix: GeoFix?, target: GeoCoordinate, targetAccuracyM: Double, heading: DeviceHeading?): Guidance {
        if (fix == null) return Guidance(GuidePhase.NO_FIX)
        val d = GeoMath.distanceMeters(fix.coordinate, target)
        val bearing = GeoMath.initialBearingDeg(fix.coordinate, target)
        val uncertainty = fix.horizontalAccuracyM + targetAccuracyM
        val phase = when {
            d <= maxOf(MIN_ARRIVAL_M, uncertainty * 0.75) -> GuidePhase.ARRIVED
            d <= AR_RANGE_M -> GuidePhase.NEAR
            else -> GuidePhase.FAR
        }
        val relative = heading?.let { CompassMath.relativeBearing(bearing, it.trueHeadingDeg) }
        val dirUnc = heading?.let { CompassMath.angularUncertaintyDeg(d, uncertainty, it.accuracyDeg) }
        return Guidance(
            phase = phase,
            distanceM = d,
            bearingDeg = bearing,
            relativeDeg = relative,
            uncertaintyM = uncertainty,
            directionUncertaintyDeg = dirUnc,
            walkingMinutes = ceil(d / WALKING_SPEED_MPS / 60.0).toInt().coerceAtLeast(if (d > 1) 1 else 0),
        )
    }
}
