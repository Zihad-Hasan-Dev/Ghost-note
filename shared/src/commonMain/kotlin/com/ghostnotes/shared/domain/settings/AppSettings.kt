package com.ghostnotes.shared.domain.settings

import com.ghostnotes.shared.domain.library.LibrarySort
import com.ghostnotes.shared.domain.map.MapLayer
import com.ghostnotes.shared.domain.model.GhostObjectType
import kotlin.math.roundToInt

enum class DistanceUnit(val storageKey: String) { METRIC("metric"), IMPERIAL("imperial") }

/** Phase 9: how often a local backup is made automatically (when the app is opened and one is due). */
enum class AutoBackup(val storageKey: String, val intervalMs: Long) {
    OFF("off", Long.MAX_VALUE), DAILY("daily", 24L * 3_600_000), WEEKLY("weekly", 7L * 24 * 3_600_000);
    companion object { fun of(key: String?) = entries.firstOrNull { it.storageKey == key } }
}

/**
 * User preferences. Every field here has a visible effect in the current build. There are no
 * settings for features that do not exist yet.
 */
data class AppSettings(
    val distanceUnit: DistanceUnit = DistanceUnit.METRIC,
    /** Radius Explore uses to look for nearby objects. */
    val discoveryRadiusM: Int = DEFAULT_DISCOVERY_RADIUS_M,
    /** Turns off ambient and decorative animation. */
    val reduceMotion: Boolean = false,
    /** Tags new quick notes with the current location by default. */
    val attachLocationByDefault: Boolean = true,
    /** Writes debug-level lines to the diagnostics log. */
    val verboseLogging: Boolean = false,
    /** True after the first-launch welcome has been dismissed. */
    val onboardingCompleted: Boolean = false,
    /** Draws the surfaces AR has detected (a faint grid). */
    val arShowPlanes: Boolean = true,
    /** Draws the feature points AR is tracking (useful to see why tracking is weak). */
    val arShowFeaturePoints: Boolean = false,
    /** Floating titles and distances over the ghosts in the AR view. */
    val arShowLabels: Boolean = true,
    /** The radar of nearby ghosts in the AR view. */
    val arShowRadar: Boolean = true,
    /** Direction markers (GPS + compass) for ghosts whose exact spot is not known yet. */
    val arShowApproximate: Boolean = true,
    /** Gentle hover, appear and waveform animations in AR (also off when [reduceMotion] is on). */
    val arAnimations: Boolean = true,
    /** Phase 10: real objects hide the ghosts behind them (devices that measure depth; people on iPhone/iPad). */
    val arOcclusion: Boolean = true,
    /** Object types the AR view does not show. */
    val arHiddenTypes: Set<GhostObjectType> = emptySet(),
    /**
     * Download street-map tiles from OpenFreeMap. Off until the user turns it on: the tile server
     * sees which map areas are viewed (never anything the user made). Tiles already on the device
     * are used either way.
     */
    val mapOnlineTiles: Boolean = false,
    /** True once the user has answered the street-map question on the Map tab. */
    val mapTilesDecided: Boolean = false,
    val mapLayers: Set<MapLayer> = MapLayer.DEFAULT,
    /** Where the map was last left, so it reopens there. */
    val mapLastLatitude: Double? = null,
    val mapLastLongitude: Double? = null,
    val mapLastZoom: Double? = null,
    /** Remember arrivals at saved places (only while the app is open with location on). */
    val recordVisits: Boolean = true,
    /** How the library lists ghosts (Phase 6). */
    val librarySort: LibrarySort = LibrarySort.DEFAULT,
    /** Library as a grid of thumbnails instead of a list. */
    val libraryGrid: Boolean = false,
    /** Phase 9: automatic local backups. */
    val autoBackup: AutoBackup = AutoBackup.WEEKLY,
    /** How many automatic backups are kept (older ones are removed; manual backups are never removed). */
    val backupKeep: Int = 3,
    /** Studios keep unsaved work safe on the device while you edit, so a crash or a closed app loses nothing. */
    val autoSaveDrafts: Boolean = true,
    /** Empty the trash automatically after this many days (0 = never). */
    val trashAutoEmptyDays: Int = 0,
    /** Forget visits to saved places older than this many days (0 = keep). */
    val visitRetentionDays: Int = 0,
) {
    companion object {
        const val DEFAULT_DISCOVERY_RADIUS_M = 250
        val DISCOVERY_RADIUS_OPTIONS = listOf(50, 100, 250, 500, 1_000, 5_000)
        val BACKUP_KEEP_OPTIONS = listOf(2, 3, 5, 10)
        val TRASH_DAYS_OPTIONS = listOf(0, 7, 30, 90)
        val VISIT_DAYS_OPTIONS = listOf(0, 30, 90, 365)
    }
}

/**
 * Converts [AppSettings] to and from key-value pairs for the `app_setting` table.
 * Unknown keys are ignored and invalid values fall back to defaults, so a corrupt row never
 * stops the app from starting.
 */
object AppSettingsCodec {
    const val KEY_DISTANCE_UNIT = "distance_unit"
    const val KEY_DISCOVERY_RADIUS = "discovery_radius_m"
    const val KEY_REDUCE_MOTION = "reduce_motion"
    const val KEY_ATTACH_LOCATION = "attach_location_default"
    const val KEY_VERBOSE_LOGGING = "verbose_logging"
    const val KEY_ONBOARDING_DONE = "onboarding_completed"
    const val KEY_AR_PLANES = "ar_show_planes"
    const val KEY_AR_POINTS = "ar_show_feature_points"
    const val KEY_AR_LABELS = "ar_show_labels"
    const val KEY_AR_RADAR = "ar_show_radar"
    const val KEY_AR_APPROXIMATE = "ar_show_approximate"
    const val KEY_AR_ANIMATIONS = "ar_animations"
    const val KEY_AR_HIDDEN_TYPES = "ar_hidden_types"
    const val KEY_AR_OCCLUSION = "ar_occlusion"
    const val KEY_MAP_ONLINE = "map_online_tiles"
    const val KEY_MAP_DECIDED = "map_tiles_decided"
    const val KEY_MAP_LAYERS = "map_layers"
    const val KEY_MAP_LAST_LAT = "map_last_lat"
    const val KEY_MAP_LAST_LON = "map_last_lon"
    const val KEY_MAP_LAST_ZOOM = "map_last_zoom"
    const val KEY_RECORD_VISITS = "record_visits"
    const val KEY_LIBRARY_SORT = "library_sort"
    const val KEY_LIBRARY_GRID = "library_grid"
    const val KEY_AUTO_BACKUP = "auto_backup"
    const val KEY_BACKUP_KEEP = "backup_keep"
    const val KEY_AUTOSAVE = "autosave_drafts"
    const val KEY_TRASH_DAYS = "trash_auto_empty_days"
    const val KEY_VISIT_DAYS = "visit_retention_days"

    fun encode(s: AppSettings): Map<String, String> = mapOf(
        KEY_DISTANCE_UNIT to s.distanceUnit.storageKey,
        KEY_DISCOVERY_RADIUS to s.discoveryRadiusM.toString(),
        KEY_REDUCE_MOTION to s.reduceMotion.toString(),
        KEY_ATTACH_LOCATION to s.attachLocationByDefault.toString(),
        KEY_VERBOSE_LOGGING to s.verboseLogging.toString(),
        KEY_ONBOARDING_DONE to s.onboardingCompleted.toString(),
        KEY_AR_PLANES to s.arShowPlanes.toString(),
        KEY_AR_POINTS to s.arShowFeaturePoints.toString(),
        KEY_AR_LABELS to s.arShowLabels.toString(),
        KEY_AR_RADAR to s.arShowRadar.toString(),
        KEY_AR_APPROXIMATE to s.arShowApproximate.toString(),
        KEY_AR_ANIMATIONS to s.arAnimations.toString(),
        KEY_AR_OCCLUSION to s.arOcclusion.toString(),
        KEY_AR_HIDDEN_TYPES to s.arHiddenTypes.map { it.storageKey }.sorted().joinToString(","),
        KEY_MAP_ONLINE to s.mapOnlineTiles.toString(),
        KEY_MAP_DECIDED to s.mapTilesDecided.toString(),
        KEY_MAP_LAYERS to s.mapLayers.map { it.storageKey }.sorted().joinToString(","),
        KEY_MAP_LAST_LAT to (s.mapLastLatitude?.toString() ?: ""),
        KEY_MAP_LAST_LON to (s.mapLastLongitude?.toString() ?: ""),
        KEY_MAP_LAST_ZOOM to (s.mapLastZoom?.toString() ?: ""),
        KEY_RECORD_VISITS to s.recordVisits.toString(),
        KEY_LIBRARY_SORT to s.librarySort.storageKey,
        KEY_LIBRARY_GRID to s.libraryGrid.toString(),
        KEY_AUTO_BACKUP to s.autoBackup.storageKey,
        KEY_BACKUP_KEEP to s.backupKeep.toString(),
        KEY_AUTOSAVE to s.autoSaveDrafts.toString(),
        KEY_TRASH_DAYS to s.trashAutoEmptyDays.toString(),
        KEY_VISIT_DAYS to s.visitRetentionDays.toString(),
    )

    fun decode(values: Map<String, String>): AppSettings {
        val d = AppSettings()
        return AppSettings(
            distanceUnit = DistanceUnit.entries.firstOrNull { it.storageKey == values[KEY_DISTANCE_UNIT] } ?: d.distanceUnit,
            discoveryRadiusM = values[KEY_DISCOVERY_RADIUS]?.toIntOrNull()?.takeIf { it in 10..50_000 } ?: d.discoveryRadiusM,
            reduceMotion = values[KEY_REDUCE_MOTION]?.toBooleanStrictOrNull() ?: d.reduceMotion,
            attachLocationByDefault = values[KEY_ATTACH_LOCATION]?.toBooleanStrictOrNull() ?: d.attachLocationByDefault,
            verboseLogging = values[KEY_VERBOSE_LOGGING]?.toBooleanStrictOrNull() ?: d.verboseLogging,
            onboardingCompleted = values[KEY_ONBOARDING_DONE]?.toBooleanStrictOrNull() ?: d.onboardingCompleted,
            arShowPlanes = values[KEY_AR_PLANES]?.toBooleanStrictOrNull() ?: d.arShowPlanes,
            arShowFeaturePoints = values[KEY_AR_POINTS]?.toBooleanStrictOrNull() ?: d.arShowFeaturePoints,
            arShowLabels = values[KEY_AR_LABELS]?.toBooleanStrictOrNull() ?: d.arShowLabels,
            arShowRadar = values[KEY_AR_RADAR]?.toBooleanStrictOrNull() ?: d.arShowRadar,
            arShowApproximate = values[KEY_AR_APPROXIMATE]?.toBooleanStrictOrNull() ?: d.arShowApproximate,
            arAnimations = values[KEY_AR_ANIMATIONS]?.toBooleanStrictOrNull() ?: d.arAnimations,
            arOcclusion = values[KEY_AR_OCCLUSION]?.toBooleanStrictOrNull() ?: d.arOcclusion,
            // Unknown keys (a type from a newer version) are dropped rather than hiding everything.
            arHiddenTypes = values[KEY_AR_HIDDEN_TYPES]?.split(",")?.filter { it.isNotBlank() }
                ?.map { GhostObjectType.fromStorageKey(it) }?.filter { it != GhostObjectType.UNKNOWN }?.toSet() ?: d.arHiddenTypes,
            mapOnlineTiles = values[KEY_MAP_ONLINE]?.toBooleanStrictOrNull() ?: d.mapOnlineTiles,
            mapTilesDecided = values[KEY_MAP_DECIDED]?.toBooleanStrictOrNull() ?: d.mapTilesDecided,
            mapLayers = values[KEY_MAP_LAYERS]?.let { v -> v.split(",").filter { it.isNotBlank() }.mapNotNull { MapLayer.fromStorageKey(it) }.toSet() } ?: d.mapLayers,
            mapLastLatitude = values[KEY_MAP_LAST_LAT]?.toDoubleOrNull()?.takeIf { it in -85.0..85.0 },
            mapLastLongitude = values[KEY_MAP_LAST_LON]?.toDoubleOrNull()?.takeIf { it in -180.0..180.0 },
            mapLastZoom = values[KEY_MAP_LAST_ZOOM]?.toDoubleOrNull()?.takeIf { it in 2.0..20.0 },
            recordVisits = values[KEY_RECORD_VISITS]?.toBooleanStrictOrNull() ?: d.recordVisits,
            librarySort = LibrarySort.fromStorageKey(values[KEY_LIBRARY_SORT]),
            libraryGrid = values[KEY_LIBRARY_GRID]?.toBooleanStrictOrNull() ?: d.libraryGrid,
            autoBackup = AutoBackup.of(values[KEY_AUTO_BACKUP]) ?: d.autoBackup,
            backupKeep = values[KEY_BACKUP_KEEP]?.toIntOrNull()?.takeIf { it in 1..50 } ?: d.backupKeep,
            autoSaveDrafts = values[KEY_AUTOSAVE]?.toBooleanStrictOrNull() ?: d.autoSaveDrafts,
            trashAutoEmptyDays = values[KEY_TRASH_DAYS]?.toIntOrNull()?.takeIf { it in 0..3650 } ?: d.trashAutoEmptyDays,
            visitRetentionDays = values[KEY_VISIT_DAYS]?.toIntOrNull()?.takeIf { it in 0..36500 } ?: d.visitRetentionDays,
        )
    }
}

object DistanceFormatter {
    fun format(meters: Double, unit: DistanceUnit): String = when (unit) {
        DistanceUnit.METRIC -> when {
            meters < 1_000 -> "${meters.roundToInt()} m"
            else -> "${oneDecimal(meters / 1_000)} km"
        }
        DistanceUnit.IMPERIAL -> {
            val feet = meters * 3.28084
            if (feet < 1_000) "${feet.roundToInt()} ft" else "${oneDecimal(meters / 1_609.344)} mi"
        }
    }

    /** Like [format], with one decimal below 10 m (AR distances: "1.4 m", "4 ft"). */
    fun formatShort(meters: Double, unit: DistanceUnit): String = when {
        unit == DistanceUnit.METRIC && meters < 10.0 -> "${oneDecimal(meters)} m"
        else -> format(meters, unit)
    }

    private fun oneDecimal(v: Double): String {
        val tenths = (v * 10).roundToInt()
        return "${tenths / 10}.${tenths % 10}"
    }

    fun compassDirection(bearingDeg: Double): String {
        val dirs = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
        val idx = (((bearingDeg % 360 + 360) % 360 + 22.5) / 45.0).toInt() % 8
        return dirs[idx]
    }
}
