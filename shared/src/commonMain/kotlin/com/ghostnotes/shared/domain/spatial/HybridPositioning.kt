package com.ghostnotes.shared.domain.spatial

import com.ghostnotes.shared.domain.repository.PlacementRepository
import kotlinx.coroutines.flow.StateFlow

/*
 * HYBRID POSITIONING
 *
 *   GPS fix ──► geohash cells ──► candidate placements ──► exact distance filter
 *                                                                │
 *                                       PlacementResolver ◄──────┘
 *                                             │
 *        ┌────────────────────┬───────────────┼──────────────────┬──────────────────┐
 *     Exact            Approximate      NeedsUserAssist      TooFar          Unavailable
 *   (AR lock found)  (show direction   (ask the user to      (outside         (no data,
 *                     and distance)     reposition it)        AR range)        no AR)
 *
 * GPS answers "which objects are near me?". The AR engine answers "where exactly is this one?".
 * If the AR engine cannot say exactly, the object is never drawn at a guessed spot in the camera
 * view. It is shown as approximate, or the user is asked for help.
 */

/** What the device's AR stack can do. Detected at runtime and shown in Explore and Diagnostics. */
data class SpatialCapability(
    val platform: SpatialPlatform,
    val availability: Availability,
    val supportsDepth: Boolean = false,
    val supportsLightEstimation: Boolean = false,
    val supportsVerticalPlanes: Boolean = false,
    val supportsLocalMapPersistence: Boolean = false,
    val detail: String? = null,
) {
    enum class Availability {
        /** The check has not finished yet. */
        CHECKING,
        /** AR is supported and ready to use. */
        SUPPORTED,
        /** AR is supported, but the AR runtime (Google Play Services for AR) must be installed or updated. */
        SUPPORTED_NEEDS_INSTALL,
        /** This device cannot run AR. */
        UNSUPPORTED,
        /** The check failed, for example the AR service could not be reached. */
        UNKNOWN,
    }

    val isUsable: Boolean get() = availability == Availability.SUPPORTED

    companion object {
        val Checking = SpatialCapability(SpatialPlatform.NONE, Availability.CHECKING)
    }
}

/** Detects AR support. Implemented natively with ARCore (Android) and ARKit (iOS). */
interface SpatialCapabilityChecker {
    val capability: StateFlow<SpatialCapability>
    suspend fun refresh(): SpatialCapability
}

/** State of the AR session, from the platform engine. */
sealed interface SpatialSessionState {
    data object Idle : SpatialSessionState
    data class Running(val sessionId: String, val tracking: TrackingQuality) : SpatialSessionState
    data class Paused(val sessionId: String) : SpatialSessionState
    data class Failed(val reason: String) : SpatialSessionState
}

/**
 * What the rest of the app (Explore, map, details) asks of the AR layer. Implemented by
 * [com.ghostnotes.shared.domain.spatial.ar.ArSessionCoordinator] on top of the native ARCore / ARKit
 * engines. [UnavailableSpatialEngine] is used where no AR stack exists (and in tests).
 */
interface SpatialTrackingEngine {
    val platform: SpatialPlatform
    val sessionState: StateFlow<SpatialSessionState>

    /** The session id that native anchors created right now belong to, or null if no session is running. */
    val activeSessionId: String?

    /**
     * Tries to find [placement] in the live session. Must return [PlacementResolution.Exact] only
     * when the engine has a tracked lock on the position.
     */
    suspend fun tryRelocalize(placement: Placement): PlacementResolution
}

sealed interface PlacementResolution {
    /** The AR engine has a lock. [worldPose] is in the current session's world frame. */
    data class Exact(val worldPose: Pose, val confidence: PlacementConfidence) : PlacementResolution

    /** Only geographic data is usable. Show direction and distance, never a camera-space position. */
    data class Approximate(
        val distanceM: Double,
        val bearingDeg: Double,
        /** Combined uncertainty of the stored fix and the current fix, in metres. */
        val uncertaintyM: Double,
    ) : PlacementResolution

    /** Spatial data exists but cannot be matched right now. The user can reposition the object. */
    data class NeedsUserAssist(val reason: Reason, val distanceM: Double, val bearingDeg: Double) : PlacementResolution {
        enum class Reason { SESSION_EXPIRED, RELOCALIZATION_FAILED, MISSING_REFERENCE_DATA, TRACKING_LIMITED }
    }

    /** Too far away for AR to make sense. Navigate closer first. */
    data class TooFarForAr(val distanceM: Double, val bearingDeg: Double) : PlacementResolution

    data class Unavailable(val reason: String) : PlacementResolution
}

/**
 * Decides how a placement can be shown, given the current GPS fix and the AR engine.
 * This is pure logic so it can be unit-tested.
 */
class PlacementResolver(
    /** Beyond this distance AR placement is not attempted. */
    private val arRangeM: Double = 60.0,
) {
    suspend fun resolve(
        placement: Placement,
        currentFix: GeoFix?,
        capability: SpatialCapability,
        engine: SpatialTrackingEngine?,
    ): PlacementResolution {
        if (currentFix == null) return PlacementResolution.Unavailable("Current location unknown")

        val distance = GeoMath.distanceMeters(currentFix.coordinate, placement.geo.coordinate)
        val bearing = GeoMath.initialBearingDeg(currentFix.coordinate, placement.geo.coordinate)
        val uncertainty = currentFix.horizontalAccuracyM + placement.geo.horizontalAccuracyM

        // Farther away than the combined uncertainty plus AR range: AR cannot help yet.
        if (distance - uncertainty > arRangeM) return PlacementResolution.TooFarForAr(distance, bearing)

        if (!placement.hasSpatialData || !capability.isUsable || engine == null) {
            return PlacementResolution.Approximate(distance, bearing, uncertainty)
        }

        val anchor = placement.anchor!!
        // A session-only anchor from an earlier session is stale by definition. Do not reuse its id.
        if (anchor.persistence == AnchorPersistence.SESSION_ONLY && anchor.sessionId != engine.activeSessionId) {
            val hasReference = placement.relocalization.referenceImageAssetIds.isNotEmpty() ||
                placement.relocalization.spatialMapAssetId != null
            if (!hasReference) {
                return PlacementResolution.NeedsUserAssist(
                    PlacementResolution.NeedsUserAssist.Reason.SESSION_EXPIRED, distance, bearing,
                )
            }
        }

        return when (val result = engine.tryRelocalize(placement)) {
            is PlacementResolution.Exact -> result
            is PlacementResolution.Unavailable -> PlacementResolution.Approximate(distance, bearing, uncertainty)
            // The engine knows why it needs help; the geographic layer knows where the object is.
            is PlacementResolution.NeedsUserAssist -> result.copy(distanceM = distance, bearingDeg = bearing)
            else -> result
        }
    }
}

data class DiscoveryCandidate(
    val placement: Placement,
    val distanceM: Double,
    val bearingDeg: Double,
)

/**
 * The discovery stage of hybrid positioning: finds saved placements near a GPS fix.
 * It does a geohash prefix lookup, then an exact haversine filter, and sorts by distance.
 */
class DiscoveryEngine(private val placements: PlacementRepository) {
    suspend fun nearby(center: GeoCoordinate, radiusM: Double, limit: Int = 200): List<DiscoveryCandidate> {
        require(radiusM > 0) { "radius must be positive" }
        val cells = Geohash.coveringCells(center, radiusM)
        return placements.findInCells(cells)
            .asSequence()
            .map { p ->
                DiscoveryCandidate(
                    placement = p,
                    distanceM = GeoMath.distanceMeters(center, p.geo.coordinate),
                    bearingDeg = GeoMath.initialBearingDeg(center, p.geo.coordinate),
                )
            }
            .filter { it.distanceM <= radiusM }
            .sortedBy { it.distanceM }
            .take(limit)
            .toList()
    }
}

/** An engine for devices without an AR stack: it never claims to know an exact position. */
class UnavailableSpatialEngine(override val platform: SpatialPlatform) : SpatialTrackingEngine {
    override val sessionState: StateFlow<SpatialSessionState> =
        kotlinx.coroutines.flow.MutableStateFlow(SpatialSessionState.Idle)
    override val activeSessionId: String? = null
    override suspend fun tryRelocalize(placement: Placement): PlacementResolution =
        PlacementResolution.Unavailable("No AR session is running")
}
