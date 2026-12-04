package com.ghostnotes.ui.navigation

import androidx.compose.ui.graphics.vector.ImageVector
import com.ghostnotes.ui.designsystem.GhostIcons
import kotlinx.serialization.Serializable

/** Type-safe navigation routes. Arguments are serialized into the back stack, so they survive process death. */
@Serializable data object ExploreRoute
@Serializable data object MapRoute
@Serializable data object CreateRoute
@Serializable data object LibraryRoute
@Serializable data object SettingsRoute

/** A creation studio. [type] is a GhostObjectType storage key; an empty [objectId] creates a new object. */
@Serializable data class StudioRoute(val type: String, val objectId: String = "", val capsule: Boolean = false, val modelId: String = "")
@Serializable data class ObjectDetailRoute(val objectId: String)
/** The AR camera. [placeObjectId] starts placing that object; [focusObjectId] highlights one to find. */
@Serializable data class ArRoute(val placeObjectId: String = "", val focusObjectId: String = "")
/** Straight-line guidance to a ghost ([objectId]), a saved place ([placeId]) or a point ([hasPoint]). */
@Serializable data class GuideRoute(
    val objectId: String = "",
    val placeId: String = "",
    val latitude: Double = 0.0,
    val longitude: Double = 0.0,
    val hasPoint: Boolean = false,
    val label: String = "",
)
@Serializable data class LocationDetailRoute(val id: String)
/** A new place at ([latitude], [longitude]) when [placeId] is empty; otherwise edits that place. */
@Serializable data class PlaceEditorRoute(val placeId: String = "", val latitude: Double = 0.0, val longitude: Double = 0.0)
@Serializable data object PlacesRoute
@Serializable data object LocationHistoryRoute
@Serializable data object CollectionsRoute
@Serializable data object OfflineMapsRoute
/** The library narrowed to one folder, collection, tag (by key) or label. [kind] is a LibraryScopeKind key. */
@Serializable data class LibraryScopeRoute(val kind: String, val id: String)
@Serializable data object FoldersRoute
@Serializable data object TagsRoute
@Serializable data object LabelsRoute
@Serializable data object DuplicatesRoute
/** Phase 7: a ghost's time capsule, visibility rules, privacy and memories. */
@Serializable data class SpecialRoute(val objectId: String)
@Serializable data object MemoriesRoute
/** A new memory for [objectId] when [momentId] is empty; otherwise edits that memory. */
@Serializable data class MomentEditorRoute(val objectId: String, val momentId: String = "")
@Serializable data object RemindersRoute
/** Phase 8: trails and treasure hunts. */
@Serializable data object TrailsRoute
/** Edits [trailId], or creates a new trail of [kind] (a TrailKind key) when it is empty. */
@Serializable data class TrailEditorRoute(val trailId: String = "", val kind: String = "trail")
/** Edits [stopId] of [trailId], or adds a stop when it is empty. */
@Serializable data class StopEditorRoute(val trailId: String, val stopId: String = "")
@Serializable data class TrailPlayRoute(val trailId: String)
/** Phase 8: every audio clip in one place. */
@Serializable data object SoundsRoute
/** Phase 8: the local 3D model library. */
@Serializable data object ModelLibraryRoute
/** Phase 9: security, backup and offline reliability. */
@Serializable data object SecurityRoute
@Serializable data object BackupRoute
@Serializable data object StorageRoute
@Serializable data object IntegrityRoute
@Serializable data object RecoveryRoute
@Serializable data object PrivacyRoute
@Serializable data object PermissionsRoute
@Serializable data object DiagnosticsRoute
@Serializable data object AboutRoute

enum class TopLevelDestination(val route: Any, val label: String, val icon: ImageVector) {
    EXPLORE(ExploreRoute, "Explore", GhostIcons.Explore),
    MAP(MapRoute, "Map", GhostIcons.Map),
    CREATE(CreateRoute, "Create", GhostIcons.Create),
    LIBRARY(LibraryRoute, "Library", GhostIcons.Library),
    SETTINGS(SettingsRoute, "Settings", GhostIcons.Settings),
}
