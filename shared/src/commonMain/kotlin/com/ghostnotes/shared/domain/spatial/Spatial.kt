package com.ghostnotes.shared.domain.spatial

import com.ghostnotes.shared.domain.model.GhostId
import kotlinx.serialization.Serializable
import kotlin.math.sqrt
import kotlin.time.Instant

/*
 * SPATIAL LAYER. These are metric coordinates in an AR session's world frame or in an anchor's
 * local frame, as reported by ARCore or ARKit. They are NOT geographic coordinates. A pose is only
 * meaningful relative to the anchor it was recorded against, and AR session world frames are
 * rebuilt every time a session starts.
 */

@Serializable
data class Vector3(val x: Float, val y: Float, val z: Float) {
    operator fun plus(o: Vector3) = Vector3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vector3) = Vector3(x - o.x, y - o.y, z - o.z)
    fun length(): Float = sqrt(x * x + y * y + z * z)

    companion object {
        val ZERO = Vector3(0f, 0f, 0f)
        val ONE = Vector3(1f, 1f, 1f)
    }
}

/** Unit quaternion (x, y, z, w). Both ARCore and ARKit use this convention. */
@Serializable
data class Quaternion(val x: Float, val y: Float, val z: Float, val w: Float) {
    fun normalized(): Quaternion {
        val n = sqrt(x * x + y * y + z * z + w * w)
        return if (n == 0f) IDENTITY else Quaternion(x / n, y / n, z / n, w / n)
    }

    companion object {
        val IDENTITY = Quaternion(0f, 0f, 0f, 1f)
    }
}

@Serializable
data class Pose(val position: Vector3 = Vector3.ZERO, val rotation: Quaternion = Quaternion.IDENTITY)

/**
 * How a flat object (a card) is attached to its surface. 3D objects always stand on their base,
 * or float in front of a wall.
 */
@Serializable
enum class MountStyle {
    /** Stands on a horizontal surface, facing the viewer. The pivot is the bottom edge. */
    UPRIGHT,
    /** Lies flat against the surface: a poster on a wall, or a card lying on a table. The pivot is the centre. */
    FLUSH,
    /** Hangs in free space, facing the viewer. The pivot is the centre. */
    FLOATING,
}

/**
 * Where an object sits relative to its anchor, plus a user-controlled scale.
 * [pose] is the object's pivot (see [MountStyle]) in the anchor's local frame.
 */
@Serializable
data class SpatialTransform(
    val pose: Pose = Pose(),
    val scale: Vector3 = Vector3.ONE,
    val mount: MountStyle = MountStyle.UPRIGHT,
) {
    val uniformScale: Float get() = scale.x

    companion object {
        const val MIN_SCALE = 0.2f
        const val MAX_SCALE = 5f
    }
}

@Serializable
enum class SpatialPlatform { ARCORE, ARKIT, NONE }

/**
 * How long an anchor id is valid. This is explicit because ordinary ARCore and ARKit anchors do
 * NOT survive the end of an AR session. Storing a [SESSION_ONLY] id and trying to use it again
 * after a restart would put content in the wrong place.
 */
@Serializable
enum class AnchorPersistence {
    /** Valid only inside the AR session that created it. Must be relocalized afterwards. */
    SESSION_ONLY,
    /** Restorable from a locally saved platform map (ARKit ARWorldMap). Still needs to relocalize. */
    LOCAL_MAP,
    /** No native anchor. The object is placed relative to a detected reference image. */
    IMAGE_REFERENCE,
}

@Serializable
data class SpatialAnchorRef(
    val platform: SpatialPlatform,
    val persistence: AnchorPersistence,
    /** The platform's anchor identifier, if any. Opaque, and meaningless outside [sessionId]. */
    val nativeAnchorId: String? = null,
    /** The AR session that created the anchor. Used to tell whether [nativeAnchorId] is still valid. */
    val sessionId: String? = null,
)

@Serializable
enum class SurfaceKind { HORIZONTAL_UPWARD, HORIZONTAL_DOWNWARD, VERTICAL, FREE_SPACE, UNKNOWN }

@Serializable
enum class TrackingQuality { NONE, LIMITED, NORMAL }

/**
 * A camera image of the real surface near an object, rectified to a flat, square patch of known
 * physical size, used as an ARCore Augmented Image / ARKit reference image in later sessions.
 *
 * The patch frame follows the platforms' image convention: X runs left→right across the image,
 * Z runs top→bottom, Y points out of the surface towards the viewer.
 */
@Serializable
data class VisualReference(
    /** Media id of the PNG ([com.ghostnotes.shared.domain.model.MediaKind.REFERENCE_IMAGE]). */
    val assetId: String,
    /** Physical width (and height) of the patch, in metres. */
    val physicalWidthM: Float,
    /** The object's pivot pose in the patch's frame. Recognising the patch gives the object exactly. */
    val objectInReference: Pose,
    val surface: SurfaceKind = SurfaceKind.UNKNOWN,
    /** 0..1: texture and contrast of the patch, as measured at capture time. */
    val quality: Float = 0f,
    val capturedAtMillis: Long = 0,
)

/** How the hit that placed the object was found. */
@Serializable
enum class HitKind { PLANE, DEPTH, FEATURE_POINT, NONE }

/** Tracking information recorded when the object was placed. */
@Serializable
data class TrackingSnapshot(
    val quality: TrackingQuality = TrackingQuality.NONE,
    val hitKind: HitKind = HitKind.NONE,
    val featurePoints: Int = 0,
    val horizontalPlanes: Int = 0,
    val verticalPlanes: Int = 0,
    val depthActive: Boolean = false,
    /** Ambient light estimate 0..1 at placement time, if the engine reported one. */
    val ambientIntensity: Float? = null,
    /** Distance from the camera to the placement point, in metres. */
    val distanceToCameraM: Float = 0f,
)

/**
 * Data saved when an object is placed, used to find the spot again in a later session.
 */
@Serializable
data class RelocalizationData(
    /** Media ids of camera frames ([com.ghostnotes.shared.domain.model.MediaKind.REFERENCE_IMAGE]). */
    val referenceImageAssetIds: List<String> = emptyList(),
    /** Media id of a saved platform map ([com.ghostnotes.shared.domain.model.MediaKind.SPATIAL_MAP]). */
    val spatialMapAssetId: String? = null,
    /** Compass heading of the device at placement time, in degrees from true north. */
    val compassHeadingDeg: Double? = null,
    /** The object's height above the detected floor plane, if known. */
    val heightAboveFloorM: Float? = null,
    /** A note the user wrote to help themselves find the spot again ("left of the blue door"). */
    val userHint: String? = null,
    /** Visual references for automatic relocalization. [referenceImageAssetIds] lists the same files. */
    val references: List<VisualReference> = emptyList(),
    /** A photo of the camera view at placement time, shown to the user when they need to re-place it by hand. */
    val hintPhotoAssetId: String? = null,
    val tracking: TrackingSnapshot? = null,
) {
    val mediaIds: Set<String>
        get() = buildSet {
            addAll(referenceImageAssetIds)
            references.forEach { add(it.assetId) }
            spatialMapAssetId?.let(::add)
            hintPhotoAssetId?.let(::add)
        }

    val canRelocalizeAutomatically: Boolean get() = references.isNotEmpty() || referenceImageAssetIds.isNotEmpty() || spatialMapAssetId != null

    companion object {
        const val HINT_MAX_LENGTH = 200
    }
}

/** A score in 0..1 for how much the stored position can be trusted. */
@Serializable
data class PlacementConfidence(val score: Double) {
    init { require(score in 0.0..1.0) { "confidence must be within 0..1, was $score" } }

    val level: Level get() = when {
        score >= 0.75 -> Level.HIGH
        score >= 0.4 -> Level.MEDIUM
        score > 0.0 -> Level.LOW
        else -> Level.NONE
    }

    enum class Level { NONE, LOW, MEDIUM, HIGH }

    companion object {
        val NONE = PlacementConfidence(0.0)

        /**
         * Confidence for a placement that only has a GPS fix. GPS alone can never give HIGH
         * confidence: it is about 1.0 at 3 m accuracy, falls off as accuracy gets worse, and is
         * capped so only a spatial lock can reach HIGH.
         */
        fun fromGeoAccuracy(horizontalAccuracyM: Double): PlacementConfidence {
            if (horizontalAccuracyM <= 0 || horizontalAccuracyM.isNaN()) return NONE
            val raw = (3.0 / horizontalAccuracyM).coerceIn(0.0, 1.0)
            return PlacementConfidence((raw * 0.6).coerceIn(0.0, 0.6))
        }
    }
}

@Serializable
enum class PlacementStatus {
    /** Only a geographic position is known. The object can be discovered but not shown in AR. */
    GEO_ONLY,
    /** Placed in the current AR session. Becomes [RELOCALIZABLE] or [NEEDS_REPOSITION] when the session ends. */
    SPATIAL_SESSION,
    /** Enough reference data was saved to try spatial relocalization in later sessions. */
    RELOCALIZABLE,
    /** Relocalization failed or the data is missing. The user needs to put the object back. */
    NEEDS_REPOSITION,
}

/**
 * Where a ghost object is in the world. Holds both layers:
 *  - [geo] and [geohash] for discovery ("is it near me?").
 *  - [anchor], [localTransform] and [relocalization] for precise AR placement ("exactly where?").
 */
data class Placement(
    val id: String,
    val objectId: GhostId,
    val geo: GeoFix,
    val geohash: String,
    val anchor: SpatialAnchorRef?,
    val localTransform: SpatialTransform?,
    val surface: SurfaceKind,
    val trackingAtPlacement: TrackingQuality,
    val relocalization: RelocalizationData,
    val confidence: PlacementConfidence,
    val status: PlacementStatus,
    val createdAt: Instant,
    val updatedAt: Instant,
    /** Locked objects ignore move, rotate and resize gestures. */
    val locked: Boolean = false,
    /** Hidden from the AR view (the object stays in the library and on the map). */
    val hiddenInAr: Boolean = false,
) {
    val hasSpatialData: Boolean get() = anchor != null && localTransform != null

    /**
     * The status as seen from the AR session that is running now ([activeSessionId], or null).
     * A session-only anchor is only valid inside the session that made it, so after that session
     * the placement is either relocalizable (it has reference data) or needs the user's help.
     */
    fun effectiveStatus(activeSessionId: String?): PlacementStatus {
        val a = anchor ?: return PlacementStatus.GEO_ONLY
        if (localTransform == null) return PlacementStatus.GEO_ONLY
        if (a.sessionId != null && a.sessionId == activeSessionId) return PlacementStatus.SPATIAL_SESSION
        return if (relocalization.canRelocalizeAutomatically) PlacementStatus.RELOCALIZABLE else PlacementStatus.NEEDS_REPOSITION
    }
}
