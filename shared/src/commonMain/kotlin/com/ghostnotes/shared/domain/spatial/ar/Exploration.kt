package com.ghostnotes.shared.domain.spatial.ar

import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.settings.AppSettings
import com.ghostnotes.shared.domain.special.VisibilityBlock
import com.ghostnotes.shared.domain.spatial.CameraView
import com.ghostnotes.shared.domain.spatial.CompassMath
import com.ghostnotes.shared.domain.spatial.DeviceHeading
import com.ghostnotes.shared.domain.spatial.Placement
import com.ghostnotes.shared.domain.spatial.Pose
import com.ghostnotes.shared.domain.spatial.TrackingQuality
import com.ghostnotes.shared.domain.spatial.Vector3
import com.ghostnotes.shared.domain.spatial.rotate
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * AR EXPLORATION. What the camera view shows about each nearby ghost, decided in shared code:
 *
 *   1. geographic index (DiscoveryEngine)  →  2. VisibilityRules  →  3. relocalization (coordinator)
 *   →  4. Presence.EXACT: drawn in 3D with a label   |   5. APPROXIMATE / NEEDS_HELP: radar blip and
 *      direction indicator from GPS + compass, always marked "approx."   →   6. manual recovery
 *
 * A ghost is drawn at a spot in the room only when that spot is known exactly (a tracked lock). The
 * compass and GPS are never turned into a 3D position: they only give a direction on the radar and
 * on the screen edge/horizon, with their uncertainty.
 */

/** User choices that change what the AR view shows. From [com.ghostnotes.shared.domain.settings.AppSettings]. */
data class ExplorePrefs(
    val showLabels: Boolean = true,
    val showRadar: Boolean = true,
    val showApproximate: Boolean = true,
    val animate: Boolean = true,
    val hiddenTypes: Set<GhostObjectType> = emptySet(),
    /** How far away ghosts are listed and shown on the radar. */
    val discoveryRadiusM: Double = 250.0,
    /** Labels farther than this are not drawn (the ghost still is). */
    val labelMaxDistanceM: Float = 25f,
) {
    companion object {
        fun from(s: AppSettings) = ExplorePrefs(
            showLabels = s.arShowLabels,
            showRadar = s.arShowRadar,
            showApproximate = s.arShowApproximate,
            animate = s.arAnimations && !s.reduceMotion,
            hiddenTypes = s.arHiddenTypes,
            discoveryRadiusM = s.discoveryRadiusM.toDouble(),
        )
    }
}

/** Why a nearby ghost is not shown in the camera view. */
enum class HiddenReason {
    TRASHED,
    ARCHIVED,
    /** The user hid it at this spot ("Hide"). It can be shown again from the list. */
    HIDDEN_HERE,
    /** Its type is turned off in the AR settings. */
    TYPE_FILTERED,
    /** Farther than the discovery radius. */
    OUT_OF_RANGE,
    /** Phase 7: visibility mode "Hidden". */
    HIDDEN_MODE,
    /** Phase 7: a time rule says no right now (schedule, hours, dates, weekdays, manual switch). */
    NOT_NOW,
    /** Phase 7: only visible closer than its distance condition. */
    TOO_FAR,
    /** Phase 7: in a locked collection that is not unlocked. */
    LOCKED_COLLECTION,
    /** Phase 7: an expired time capsule. */
    CAPSULE_EXPIRED,
}

/** Reasons that take a ghost out of the world entirely (it is not listed, not drawn, not on the radar). */
val HiddenReason.removesFromWorld: Boolean
    get() = this == HiddenReason.OUT_OF_RANGE || this == HiddenReason.TRASHED || this == HiddenReason.HIDDEN_MODE ||
        this == HiddenReason.NOT_NOW || this == HiddenReason.TOO_FAR || this == HiddenReason.LOCKED_COLLECTION || this == HiddenReason.CAPSULE_EXPIRED

object VisibilityRules {
    /**
     * Step 2 of discovery. Null means visible. A ghost locked in this session is always within range
     * (it is right here, whatever GPS says).
     */
    fun check(
        obj: GhostObject,
        placement: Placement,
        distanceM: Double?,
        uncertaintyM: Double,
        lockedHere: Boolean,
        prefs: ExplorePrefs,
        /** Phase 7 rules are applied when the time is given. */
        nowMs: Long? = null,
        zone: kotlinx.datetime.TimeZone = kotlinx.datetime.TimeZone.UTC,
        inLockedCollection: Boolean = false,
    ): HiddenReason? = when {
        obj.isTrashed -> HiddenReason.TRASHED
        inLockedCollection -> HiddenReason.LOCKED_COLLECTION
        obj.isArchived -> HiddenReason.ARCHIVED
        nowMs != null && worldBlock(obj, nowMs, zone, distanceM, uncertaintyM, lockedHere) != null -> worldBlock(obj, nowMs, zone, distanceM, uncertaintyM, lockedHere)
        placement.hiddenInAr -> HiddenReason.HIDDEN_HERE
        obj.type in prefs.hiddenTypes -> HiddenReason.TYPE_FILTERED
        !lockedHere && (distanceM == null || distanceM - uncertaintyM > prefs.discoveryRadiusM) -> HiddenReason.OUT_OF_RANGE
        else -> null
    }

    /**
     * The Phase 7 part, shared by the Map, Explore and AR: the ghost's visibility mode, time conditions,
     * distance condition and capsule expiry ([com.ghostnotes.shared.domain.special.VisibilityEngine]).
     */
    fun worldBlock(obj: GhostObject, nowMs: Long, zone: kotlinx.datetime.TimeZone, distanceM: Double?, uncertaintyM: Double, lockedHere: Boolean = false): HiddenReason? {
        val v = com.ghostnotes.shared.domain.special.VisibilityEngine.evaluate(obj.special, nowMs, zone, distanceM, uncertaintyM, lockedHere)
        if (v.visible) return null
        return when {
            VisibilityBlock.CAPSULE_EXPIRED in v.blocks -> HiddenReason.CAPSULE_EXPIRED
            VisibilityBlock.HIDDEN in v.blocks -> HiddenReason.HIDDEN_MODE
            v.blocks.all { it == VisibilityBlock.TOO_FAR || it == VisibilityBlock.DISTANCE_UNKNOWN } -> HiddenReason.TOO_FAR
            else -> HiddenReason.NOT_NOW
        }
    }
}

/** How a visible ghost can be shown right now. */
enum class Presence {
    /** Known exactly in this session with reliable tracking: drawn in 3D at its spot. */
    EXACT,
    /** Being looked for, or tracking is not reliable at the moment: direction and distance only. */
    APPROXIMATE,
    /** Could not be found automatically: the user can put it back. Direction and distance only. */
    NEEDS_HELP,
    /** Only a GPS position exists; it was never placed in AR. */
    NOT_PLACED,
}

object PresenceRules {
    /** Step 4: exact only with a lock, normal camera and anchor tracking, and enough confidence. */
    fun presence(status: LiveStatus, cameraTracking: TrackingQuality, anchorTracking: TrackingQuality?): Presence = when (status) {
        is LiveStatus.Locked ->
            if (cameraTracking == TrackingQuality.NORMAL && anchorTracking == TrackingQuality.NORMAL &&
                status.lock.confidence.score >= ConfidenceModel.EXACT_THRESHOLD
            ) Presence.EXACT else Presence.APPROXIMATE
        is LiveStatus.Searching -> if (status.needsHelp) Presence.NEEDS_HELP else Presence.APPROXIMATE
        is LiveStatus.NeedsHelp -> Presence.NEEDS_HELP
        LiveStatus.GeoOnly -> Presence.NOT_PLACED
    }
}

/** One visible nearby ghost, as the overlay needs it. */
class ExploreGhost(
    val id: String,
    val title: String,
    val type: GhostObjectType,
    val presence: Presence,
    /** The drawn node, for [Presence.EXACT] ghosts. */
    val node: ArNode?,
    val gpsDistanceM: Double?,
    val gpsBearingDeg: Double?,
    /** Combined GPS uncertainty of the stored and the current fix, in metres. */
    val gpsUncertaintyM: Double,
    val focused: Boolean = false,
    val selected: Boolean = false,
)

/** A label floating over an exact ghost. [scale] shrinks far labels; [alpha] fades them near the limit. */
data class SpatialLabel(val id: String, val x: Float, val y: Float, val distanceM: Float, val scale: Float, val alpha: Float, val focused: Boolean, val selected: Boolean)

/**
 * An arrow at the screen edge towards a ghost outside the view. [angleRad] is the arrow direction on
 * screen (0 = right, π/2 = down). For approximate ones it comes from the compass.
 */
data class EdgeIndicator(val id: String, val x: Float, val y: Float, val angleRad: Float, val distanceM: Double, val exact: Boolean, val uncertaintyDeg: Double, val presence: Presence, val focused: Boolean)

/**
 * An approximate ghost that lies within the camera's field of view, by compass: a marker on the
 * horizon in its direction, [spreadPx] wide (the direction uncertainty). Never a 3D position.
 */
data class HorizonMarker(val id: String, val x: Float, val y: Float, val spreadPx: Float, val distanceM: Double, val uncertaintyDeg: Double, val presence: Presence, val focused: Boolean)

/**
 * A radar blip. [relativeDeg] 0 = ahead, +90 = right; null when the direction is unknown, and then
 * the ghost is somewhere on a ring of [ringM] (its distance, or the GPS error when it is closer than that).
 */
data class RadarBlip(val id: String, val relativeDeg: Double?, val distanceM: Double, val uncertaintyDeg: Double, val presence: Presence, val focused: Boolean, val ringM: Double = distanceM)

data class ExploreOverlay(
    val labels: List<SpatialLabel> = emptyList(),
    val edges: List<EdgeIndicator> = emptyList(),
    val horizon: List<HorizonMarker> = emptyList(),
    val radar: List<RadarBlip> = emptyList(),
    /** Approximate ghosts so close that GPS cannot tell their direction (they are "around here"). */
    val closeBy: List<String> = emptyList(),
    val headingKnown: Boolean = false,
)

object ExplorationModel {
    /** Edge indicators keep this far from the screen border, in px. */
    const val EDGE_INSET_PX = 56f
    /** Approximate horizon markers are drawn this far along their direction, at eye height. */
    private const val HORIZON_DISTANCE_M = 10f

    /**
     * Computes the overlay for one frame. Pure: the same inputs always give the same overlay.
     * [camera] null (no tracked frame yet) leaves only the compass-based parts.
     */
    fun overlay(
        camera: CameraView?,
        anchors: Map<String, AnchorState>,
        ghosts: List<ExploreGhost>,
        heading: DeviceHeading?,
        prefs: ExplorePrefs,
    ): ExploreOverlay {
        val labels = ArrayList<SpatialLabel>()
        val edges = ArrayList<EdgeIndicator>()
        val horizon = ArrayList<HorizonMarker>()
        val radar = ArrayList<RadarBlip>()
        val closeBy = ArrayList<String>()
        val view = camera?.let { CameraFrame.of(it) }

        for (g in ghosts) {
            val node = g.node
            if (g.presence == Presence.EXACT && node != null && camera != null && view != null) {
                val world = ScenePicker.worldPose(node, anchors) ?: continue
                val labelAt = ScenePicker.labelPoint(node, world)
                val distance = distance(labelAt, camera.cameraPose.position)
                val rel = view.relativeDeg(ScenePicker.center(node, world))
                radar += RadarBlip(g.id, rel, distance.toDouble(), 0.0, g.presence, g.focused)
                val p = camera.project(labelAt)
                if (p != null && p.x in 0f..camera.viewportWidth.toFloat() && p.y in 0f..camera.viewportHeight.toFloat()) {
                    if (prefs.showLabels && distance <= prefs.labelMaxDistanceM) {
                        val scale = (1.15f - distance / 12f).coerceIn(0.7f, 1f)
                        val fade = ((prefs.labelMaxDistanceM - distance) / (prefs.labelMaxDistanceM * 0.2f)).coerceIn(0f, 1f)
                        labels += SpatialLabel(g.id, p.x, p.y, distance, scale, fade, g.focused, g.selected)
                    }
                } else {
                    val e = view.edgeFor(ScenePicker.center(node, world), EDGE_INSET_PX) ?: continue
                    edges += EdgeIndicator(g.id, e.first, e.second, e.third, distance.toDouble(), exact = true, uncertaintyDeg = 0.0, presence = g.presence, focused = g.focused)
                }
                continue
            }
            // Approximate, needs help or GPS only: compass + GPS.
            val d = g.gpsDistanceM ?: continue
            val bearing = g.gpsBearingDeg
            if (heading == null || bearing == null) {
                radar += RadarBlip(g.id, null, d, 180.0, g.presence, g.focused)
                continue
            }
            val unc = CompassMath.angularUncertaintyDeg(d, g.gpsUncertaintyM, heading.accuracyDeg)
            if (unc >= 180.0) {
                radar += RadarBlip(g.id, null, d, 180.0, g.presence, g.focused, ringM = maxOf(d, g.gpsUncertaintyM))
                closeBy += g.id
                continue
            }
            val rel = CompassMath.relativeBearing(bearing, heading.trueHeadingDeg)
            radar += RadarBlip(g.id, rel, d, unc, g.presence, g.focused)
            if (!prefs.showApproximate || view == null || camera == null) continue
            val target = view.horizonPoint(rel, HORIZON_DISTANCE_M)
            val p = camera.project(target)
            if (p != null && p.x in 0f..camera.viewportWidth.toFloat() && p.y in 0f..camera.viewportHeight.toFloat()) {
                val a = camera.project(view.horizonPoint(rel - unc, HORIZON_DISTANCE_M))
                val b = camera.project(view.horizonPoint(rel + unc, HORIZON_DISTANCE_M))
                val spread = if (a != null && b != null) abs(b.x - a.x) else camera.viewportWidth.toFloat()
                horizon += HorizonMarker(g.id, p.x, p.y, min(spread, camera.viewportWidth.toFloat()), d, unc, g.presence, g.focused)
            } else {
                val e = view.edgeFor(target, EDGE_INSET_PX) ?: continue
                edges += EdgeIndicator(g.id, e.first, e.second, e.third, d, exact = false, uncertaintyDeg = unc, presence = g.presence, focused = g.focused)
            }
        }
        return ExploreOverlay(labels, edges, horizon, radar, closeBy, headingKnown = heading != null)
    }

    private fun distance(a: Vector3, b: Vector3): Float {
        val dx = a.x - b.x; val dy = a.y - b.y; val dz = a.z - b.z
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    /** The camera's axes for one frame, with helpers for directions and the screen edge. */
    internal class CameraFrame(val camera: CameraView, val position: Vector3, val right: Vector3, val up: Vector3, val forward: Vector3) {
        /** The camera's heading direction on the ground plane. Looking straight down, the screen's top is "ahead". */
        val groundForward: Vector3 = run {
            val f = Vector3(forward.x, 0f, forward.z)
            val fl = sqrt(f.x * f.x + f.z * f.z)
            if (fl >= CompassMath.FLAT_THRESHOLD.toFloat()) Vector3(f.x / fl, 0f, f.z / fl)
            else {
                val u = Vector3(up.x, 0f, up.z)
                val ul = sqrt(u.x * u.x + u.z * u.z).coerceAtLeast(1e-6f)
                // Looking down, the screen top is ahead; looking up, the screen bottom is.
                val s = if (forward.y < 0f) 1f else -1f
                Vector3(s * u.x / ul, 0f, s * u.z / ul)
            }
        }
        /** Right of [groundForward] on the ground plane (y up). */
        val groundRight: Vector3 = Vector3(-groundForward.z, 0f, groundForward.x)

        /** Signed horizontal angle from the camera's heading to [p]: + to the right. */
        fun relativeDeg(p: Vector3): Double {
            val dx = p.x - position.x; val dz = p.z - position.z
            val ahead = dx * groundForward.x + dz * groundForward.z
            val side = dx * groundRight.x + dz * groundRight.z
            return atan2(side.toDouble(), ahead.toDouble()) * 180.0 / PI
        }

        /** A point at eye height, [distanceM] away, [relDeg] to the right of the camera's heading. */
        fun horizonPoint(relDeg: Double, distanceM: Float): Vector3 {
            val r = relDeg * PI / 180.0
            val c = cos(r).toFloat(); val s = sin(r).toFloat()
            return Vector3(
                position.x + (groundForward.x * c + groundRight.x * s) * distanceM,
                position.y,
                position.z + (groundForward.z * c + groundRight.z * s) * distanceM,
            )
        }

        /**
         * Where on the inset screen border an arrow towards [p] goes, and its angle. Works for points
         * behind the camera too (the arrow says which way to turn).
         */
        fun edgeFor(p: Vector3, inset: Float): Triple<Float, Float, Float>? {
            val d = Vector3(p.x - position.x, p.y - position.y, p.z - position.z)
            var sx = d.x * right.x + d.y * right.y + d.z * right.z
            val sy = -(d.x * up.x + d.y * up.y + d.z * up.z) // screen y grows downwards
            val ahead = d.x * forward.x + d.y * forward.y + d.z * forward.z
            if (ahead < 0f) {
                // Behind: point to the side to turn towards, never to the middle of the screen.
                val side = if (abs(sx) < 1e-3f) 1f else sx
                sx = side / abs(side) * max(abs(sx), abs(sy) + abs(ahead))
            }
            val len = sqrt(sx * sx + sy * sy)
            if (len < 1e-6f) return null
            val dx = sx / len; val dy = sy / len
            val w = camera.viewportWidth.toFloat(); val h = camera.viewportHeight.toFloat()
            val cx = w / 2f; val cy = h / 2f
            val hw = (cx - inset).coerceAtLeast(1f); val hh = (cy - inset).coerceAtLeast(1f)
            val t = min(if (abs(dx) > 1e-6f) hw / abs(dx) else Float.MAX_VALUE, if (abs(dy) > 1e-6f) hh / abs(dy) else Float.MAX_VALUE)
            return Triple(cx + dx * t, cy + dy * t, atan2(dy, dx))
        }

        companion object {
            fun of(camera: CameraView): CameraFrame {
                val pose: Pose = camera.cameraPose
                // Camera convention (ARCore/ARKit/OpenGL): +X right, +Y up, looking along −Z.
                val right = pose.rotation.rotate(Vector3(1f, 0f, 0f))
                val up = pose.rotation.rotate(Vector3(0f, 1f, 0f))
                val fwd = pose.rotation.rotate(Vector3(0f, 0f, -1f))
                return CameraFrame(camera, pose.position, right, up, fwd)
            }
        }
    }

    /** Horizontal field of view of [camera], in degrees (from its projection matrix). */
    fun horizontalFovDeg(camera: CameraView): Double {
        val p00 = camera.projectionMatrix[0]
        if (p00 <= 0f) return 60.0
        return 2.0 * atan(1.0 / p00) * 180.0 / PI
    }
}

/** Positions on the round radar. */
object RadarMath {
    /**
     * Radar position in -1..1 (x right, y down) for a ghost [distanceM] away at [relativeDeg].
     * The radius grows with the square root of the distance, so near ghosts are not crowded into the
     * centre. Beyond [rangeM] blips sit on the rim.
     */
    fun position(distanceM: Double, relativeDeg: Double, rangeM: Double): Pair<Float, Float> {
        val r = sqrt((distanceM / rangeM).coerceIn(0.0, 1.0))
        val a = relativeDeg * PI / 180.0
        return (r * sin(a)).toFloat() to (-r * cos(a)).toFloat()
    }

    /** Ring radius 0..1 for a ghost whose direction is unknown. */
    fun ring(distanceM: Double, rangeM: Double): Float = sqrt((distanceM / rangeM).coerceIn(0.0, 1.0)).toFloat()

    /** A radar range that fits the nearest few ghosts: 5 m, 10 m, 25 m, 50 m, 100 m, 250 m or 500 m. */
    fun rangeFor(distances: List<Double>): Double {
        val far = distances.sorted().take(6).maxOrNull() ?: return 25.0
        return RANGES.firstOrNull { it >= far * 1.1 } ?: RANGES.last()
    }

    val RANGES = listOf(5.0, 10.0, 25.0, 50.0, 100.0, 250.0, 500.0)
}
