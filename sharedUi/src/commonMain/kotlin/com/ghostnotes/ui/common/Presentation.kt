package com.ghostnotes.ui.common

import androidx.compose.ui.graphics.vector.ImageVector
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.domain.spatial.PlacementConfidence
import com.ghostnotes.shared.domain.spatial.PlacementResolution
import com.ghostnotes.shared.domain.spatial.PlacementStatus
import com.ghostnotes.shared.domain.spatial.SpatialCapability
import com.ghostnotes.shared.platform.LocationAvailability
import com.ghostnotes.shared.platform.PermissionStatus
import com.ghostnotes.ui.designsystem.GhostIcons
import com.ghostnotes.ui.designsystem.Tone
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.time.Clock
import kotlin.time.Instant

/** Turns domain values into labels and tones for display. Pure functions, so they are easy to test. */
object Presentation {

    fun typeLabel(type: GhostObjectType): String = when (type) {
        GhostObjectType.TEXT -> "Text note"
        GhostObjectType.HANDWRITING -> "Handwriting"
        GhostObjectType.DRAWING -> "Drawing"
        GhostObjectType.PHOTO -> "Photo"
        GhostObjectType.AUDIO -> "Audio"
        GhostObjectType.STICKER -> "Sticker"
        GhostObjectType.MODEL_3D -> "3D object"
        GhostObjectType.UNKNOWN -> "Unknown type"
    }

    fun typeIcon(type: GhostObjectType): ImageVector = when (type) {
        GhostObjectType.TEXT -> GhostIcons.Text
        GhostObjectType.HANDWRITING -> GhostIcons.Handwriting
        GhostObjectType.DRAWING -> GhostIcons.Drawing
        GhostObjectType.PHOTO -> GhostIcons.Photo
        GhostObjectType.AUDIO -> GhostIcons.Audio
        GhostObjectType.STICKER -> GhostIcons.Sticker
        GhostObjectType.MODEL_3D -> GhostIcons.Cube
        GhostObjectType.UNKNOWN -> GhostIcons.Ghost
    }

    fun permission(status: PermissionStatus): Pair<String, Tone> = when (status) {
        PermissionStatus.GRANTED -> "Allowed" to Tone.POSITIVE
        PermissionStatus.GRANTED_APPROXIMATE -> "Approximate only" to Tone.WARNING
        PermissionStatus.NOT_DETERMINED -> "Not asked yet" to Tone.NEUTRAL
        PermissionStatus.DENIED -> "Denied" to Tone.NEGATIVE
        PermissionStatus.DENIED_PERMANENTLY -> "Blocked in Settings" to Tone.NEGATIVE
        PermissionStatus.RESTRICTED -> "Restricted by device" to Tone.NEGATIVE
    }

    fun capability(c: SpatialCapability): Pair<String, Tone> = when (c.availability) {
        SpatialCapability.Availability.CHECKING -> "Checking…" to Tone.NEUTRAL
        SpatialCapability.Availability.SUPPORTED -> "AR supported" to Tone.POSITIVE
        SpatialCapability.Availability.SUPPORTED_NEEDS_INSTALL -> "Needs AR services" to Tone.WARNING
        SpatialCapability.Availability.UNSUPPORTED -> "AR not supported" to Tone.NEGATIVE
        SpatialCapability.Availability.UNKNOWN -> "Unknown" to Tone.WARNING
    }

    fun platform(p: com.ghostnotes.shared.domain.spatial.SpatialPlatform): String = when (p) {
        com.ghostnotes.shared.domain.spatial.SpatialPlatform.ARCORE -> "ARCore"
        com.ghostnotes.shared.domain.spatial.SpatialPlatform.ARKIT -> "ARKit"
        com.ghostnotes.shared.domain.spatial.SpatialPlatform.NONE -> "—"
    }

    fun location(a: LocationAvailability): Pair<String, Tone> = when (a) {
        LocationAvailability.AVAILABLE -> "Available" to Tone.POSITIVE
        LocationAvailability.PERMISSION_MISSING -> "Permission needed" to Tone.WARNING
        LocationAvailability.SERVICES_DISABLED -> "Location is off" to Tone.WARNING
        LocationAvailability.UNSUPPORTED -> "Unsupported" to Tone.NEGATIVE
    }

    fun placementStatus(s: PlacementStatus): Pair<String, Tone> = when (s) {
        PlacementStatus.GEO_ONLY -> "Geo only" to Tone.INFO
        PlacementStatus.SPATIAL_SESSION -> "Placed (this session)" to Tone.POSITIVE
        PlacementStatus.RELOCALIZABLE -> "Relocalizable" to Tone.POSITIVE
        PlacementStatus.NEEDS_REPOSITION -> "Needs repositioning" to Tone.WARNING
    }

    fun confidence(c: PlacementConfidence): String = when (c.level) {
        PlacementConfidence.Level.HIGH -> "High"
        PlacementConfidence.Level.MEDIUM -> "Medium"
        PlacementConfidence.Level.LOW -> "Low"
        PlacementConfidence.Level.NONE -> "None"
    } + " (${(c.score * 100).roundToLong()}%)"

    fun resolution(r: PlacementResolution): Pair<String, Tone> = when (r) {
        is PlacementResolution.Exact -> "Locked in AR" to Tone.POSITIVE
        is PlacementResolution.Approximate -> "Approximate" to Tone.INFO
        is PlacementResolution.NeedsUserAssist -> "Needs your help" to Tone.WARNING
        is PlacementResolution.TooFarForAr -> "Too far for AR" to Tone.NEUTRAL
        is PlacementResolution.Unavailable -> "Unavailable" to Tone.NEUTRAL
    }

    fun surface(s: com.ghostnotes.shared.domain.spatial.SurfaceKind): String = when (s) {
        com.ghostnotes.shared.domain.spatial.SurfaceKind.HORIZONTAL_UPWARD -> "Floor or table"
        com.ghostnotes.shared.domain.spatial.SurfaceKind.HORIZONTAL_DOWNWARD -> "Ceiling"
        com.ghostnotes.shared.domain.spatial.SurfaceKind.VERTICAL -> "Wall"
        com.ghostnotes.shared.domain.spatial.SurfaceKind.FREE_SPACE -> "Free space"
        com.ghostnotes.shared.domain.spatial.SurfaceKind.UNKNOWN -> "Unknown"
    }

    fun mount(m: com.ghostnotes.shared.domain.spatial.MountStyle): String = when (m) {
        com.ghostnotes.shared.domain.spatial.MountStyle.UPRIGHT -> "Standing"
        com.ghostnotes.shared.domain.spatial.MountStyle.FLUSH -> "Flat against the surface"
        com.ghostnotes.shared.domain.spatial.MountStyle.FLOATING -> "Floating"
    }

    fun persistence(p: com.ghostnotes.shared.domain.spatial.AnchorPersistence): String = when (p) {
        com.ghostnotes.shared.domain.spatial.AnchorPersistence.SESSION_ONLY -> "Nothing saved (session only)"
        com.ghostnotes.shared.domain.spatial.AnchorPersistence.IMAGE_REFERENCE -> "Saved surface images"
        com.ghostnotes.shared.domain.spatial.AnchorPersistence.LOCAL_MAP -> "Saved room map"
    }

    fun tracking(t: com.ghostnotes.shared.domain.spatial.TrackingQuality): String = when (t) {
        com.ghostnotes.shared.domain.spatial.TrackingQuality.NORMAL -> "Good"
        com.ghostnotes.shared.domain.spatial.TrackingQuality.LIMITED -> "Limited"
        com.ghostnotes.shared.domain.spatial.TrackingQuality.NONE -> "None"
    }

    fun hitKind(h: com.ghostnotes.shared.domain.spatial.HitKind): String = when (h) {
        com.ghostnotes.shared.domain.spatial.HitKind.PLANE -> "detected plane"
        com.ghostnotes.shared.domain.spatial.HitKind.DEPTH -> "depth"
        com.ghostnotes.shared.domain.spatial.HitKind.FEATURE_POINT -> "feature point"
        com.ghostnotes.shared.domain.spatial.HitKind.NONE -> "unknown"
    }

    fun coordinate(c: GeoCoordinate): String {
        fun fmt(v: Double, pos: Char, neg: Char): String {
            val scaled = (abs(v) * 100_000).roundToLong()
            val whole = scaled / 100_000
            val frac = (scaled % 100_000).toString().padStart(5, '0')
            return "$whole.$frac°${if (v >= 0) pos else neg}"
        }
        return "${fmt(c.latitude, 'N', 'S')}  ${fmt(c.longitude, 'E', 'W')}"
    }

    /** "1 ghost", "3 ghosts" (Phase 9). */
    fun count(n: Long, noun: String): String = if (n == 1L) "1 $noun" else "$n ${noun}s"

    fun bytes(b: Long?): String {
        if (b == null) return "—"
        if (b < 1024) return "$b B"
        val units = listOf("KB", "MB", "GB", "TB")
        var v = b.toDouble()
        var i = -1
        while (v >= 1024 && i < units.lastIndex) { v /= 1024; i++ }
        val tenths = (v * 10).roundToLong()
        return "${tenths / 10}.${tenths % 10} ${units[i]}"
    }

    private fun two(n: Int) = n.toString().padStart(2, '0')

    fun dateTime(instant: Instant, zone: TimeZone = TimeZone.currentSystemDefault()): String {
        val t = instant.toLocalDateTime(zone)
        val month = t.month.name.lowercase().replaceFirstChar { it.uppercase() }.take(3)
        return "${t.date.day} $month ${t.year}, ${two(t.hour)}:${two(t.minute)}"
    }

    fun relative(instant: Instant, now: Instant = Clock.System.now(), zone: TimeZone = TimeZone.currentSystemDefault()): String {
        val seconds = (now - instant).inWholeSeconds
        return when {
            seconds < 0 -> dateTime(instant, zone)
            seconds < 60 -> "Just now"
            seconds < 3_600 -> "${seconds / 60} min ago"
            seconds < 86_400 && instant.toLocalDateTime(zone).date == now.toLocalDateTime(zone).date -> {
                val t = instant.toLocalDateTime(zone)
                "Today ${two(t.hour)}:${two(t.minute)}"
            }
            else -> dateTime(instant, zone)
        }
    }
}
