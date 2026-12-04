package com.ghostnotes.ui.navigation

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.ghostnotes.ui.designsystem.GhostIcons
import com.ghostnotes.ui.designsystem.GhostTheme
import com.ghostnotes.ui.designsystem.LocalReduceMotion
import com.ghostnotes.ui.feature.create.CreateScreen
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.ui.feature.studio.StudioHost
import com.ghostnotes.ui.feature.explore.ExploreScreen
import com.ghostnotes.ui.feature.ar.ArScreen
import com.ghostnotes.ui.feature.library.DuplicatesScreen
import com.ghostnotes.ui.feature.library.FoldersScreen
import com.ghostnotes.ui.feature.library.LabelsScreen
import com.ghostnotes.ui.feature.library.LibraryNav
import com.ghostnotes.ui.feature.library.LibraryScopeKind
import com.ghostnotes.ui.feature.library.LibraryScopeScreen
import com.ghostnotes.ui.feature.library.LibraryScreen
import com.ghostnotes.ui.feature.library.TagsScreen
import com.ghostnotes.ui.feature.library.ObjectDetailScreen
import com.ghostnotes.ui.feature.map.MapScreen
import com.ghostnotes.ui.feature.map.GuideTarget
import com.ghostnotes.ui.feature.map.OfflineMapsScreen
import com.ghostnotes.ui.feature.guide.GuideScreen
import com.ghostnotes.ui.feature.places.CollectionsScreen
import com.ghostnotes.ui.feature.places.LocationDetailScreen
import com.ghostnotes.ui.feature.places.LocationHistoryScreen
import com.ghostnotes.ui.feature.places.MapFocus
import com.ghostnotes.ui.feature.places.MapFocusBus
import com.ghostnotes.ui.feature.places.PlaceEditorScreen
import com.ghostnotes.ui.feature.places.PlacesScreen
import com.ghostnotes.ui.feature.settings.AboutScreen
import com.ghostnotes.ui.feature.settings.DiagnosticsScreen
import com.ghostnotes.ui.feature.settings.PermissionsScreen
import com.ghostnotes.ui.feature.settings.SettingsScreen
import com.ghostnotes.ui.feature.settings.RemindersScreen
import com.ghostnotes.ui.feature.special.MemoriesScreen
import com.ghostnotes.ui.feature.special.MomentEditorScreen
import com.ghostnotes.ui.feature.special.SpecialScreen
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState

private fun NavDestination?.topLevel(): TopLevelDestination? =
    TopLevelDestination.entries.firstOrNull { tl -> this?.hierarchy?.any { it.hasRoute(tl.route::class) } == true }

private fun NavHostController.navigateTopLevel(dest: TopLevelDestination) {
    navigate(dest.route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

/**
 * The adaptive app shell: a bottom navigation bar on compact widths (phones in portrait) and a
 * navigation rail on medium and expanded widths (landscape, tablets). The bars are hidden on
 * pushed detail screens.
 */
@Composable
fun GhostAppShell(nav: NavHostController = rememberNavController()) {
    val backStack by nav.currentBackStackEntryAsState()
    val current = backStack?.destination.topLevel()
    val isTopLevel = current != null && backStack?.destination?.let { d -> TopLevelDestination.entries.any { d.hasRoute(it.route::class) } } == true

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 600.dp
        if (wide) {
            Row(Modifier.fillMaxSize()) {
                if (isTopLevel) {
                    NavigationRail(containerColor = Color.Transparent, header = {
                        Icon(GhostIcons.Ghost, contentDescription = "Ghost Notes", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(vertical = 12.dp))
                    }) {
                        TopLevelDestination.entries.forEach { dest ->
                            NavigationRailItem(
                                selected = current == dest,
                                onClick = { nav.navigateTopLevel(dest) },
                                icon = { Icon(dest.icon, contentDescription = null) },
                                label = { Text(dest.label, maxLines = 1, autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = MaterialTheme.typography.labelMedium.fontSize)) },
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.primary,
                                    selectedTextColor = MaterialTheme.colorScheme.primary,
                                    indicatorColor = GhostTheme.colors.glowDeep,
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                ),
                            )
                        }
                    }
                }
                val navInsets = WindowInsets.navigationBars.only(WindowInsetsSides.Bottom + WindowInsetsSides.End)
                androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
                    UnsavedWorkBanner(nav, isTopLevel)
                    GhostNavHost(
                        nav,
                        if (isTopLevel) Modifier.weight(1f).windowInsetsPadding(navInsets).consumeWindowInsets(navInsets) else Modifier.weight(1f),
                    )
                }
            }
        } else {
            Scaffold(
                containerColor = Color.Transparent,
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                bottomBar = {
                    if (isTopLevel) {
                        NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.92f), tonalElevation = 0.dp) {
                            TopLevelDestination.entries.forEach { dest ->
                                NavigationBarItem(
                                    selected = current == dest,
                                    onClick = { nav.navigateTopLevel(dest) },
                                    icon = { Icon(dest.icon, contentDescription = null) },
                                    // Phase 10: with very large fonts the label shrinks to fit instead of being cut ("Setting").
                                    label = { Text(dest.label, maxLines = 1, autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = MaterialTheme.typography.labelMedium.fontSize)) },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = MaterialTheme.colorScheme.primary,
                                        selectedTextColor = MaterialTheme.colorScheme.primary,
                                        indicatorColor = GhostTheme.colors.glowDeep,
                                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    ),
                                )
                            }
                        }
                    }
                },
            ) { padding ->
                androidx.compose.foundation.layout.Column(Modifier.padding(padding).consumeWindowInsets(padding)) {
                    UnsavedWorkBanner(nav, isTopLevel)
                    GhostNavHost(nav, Modifier.weight(1f))
                }
            }
        }
    }
}

/** Phase 9: work a crash left unsaved is offered once, on the top-level screens. */
@Composable
private fun UnsavedWorkBanner(nav: NavHostController, visible: Boolean) {
    val drafts = org.koin.compose.koinInject<com.ghostnotes.shared.data.drafts.DraftRecoveryStore>()
    val items by drafts.recoverable.collectAsState()
    val dismissed = androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    if (!visible || dismissed.value || items.isEmpty()) return
    com.ghostnotes.ui.designsystem.GhostCard(Modifier.padding(horizontal = 16.dp, vertical = 8.dp).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)), highlighted = true) {
        Text("Unsaved work was kept safe", style = MaterialTheme.typography.titleSmall)
        Text(if (items.size == 1) "“${items.first().title}” was not saved when Ghost Notes closed." else "${items.size} studios were not saved when Ghost Notes closed.", style = MaterialTheme.typography.bodySmall)
        Row {
            com.ghostnotes.ui.designsystem.GhostTextButton("Review", { nav.navigate(RecoveryRoute) })
            com.ghostnotes.ui.designsystem.GhostTextButton("Later", { dismissed.value = true })
        }
    }
}

@Composable
private fun GhostNavHost(nav: NavHostController, modifier: Modifier) {
    val reduceMotion = LocalReduceMotion.current
    // A tapped notification asks to open a ghost (Phase 7).
    val opens = org.koin.compose.koinInject<com.ghostnotes.shared.platform.OpenRequestBus>()
    val pendingOpen by opens.pending.collectAsState()
    LaunchedEffect(pendingOpen) {
        pendingOpen?.let { id ->
            opens.consume()
            nav.navigate(ObjectDetailRoute(id)) { launchSingleTop = true }
        }
    }
    val duration = if (reduceMotion) 0 else 260
    val openObject: (com.ghostnotes.shared.domain.model.GhostId) -> Unit = { nav.navigate(ObjectDetailRoute(it.value)) }
    val focusBus = org.koin.compose.koinInject<MapFocusBus>()
    val openScope: (LibraryScopeKind, String) -> Unit = { kind, id -> nav.navigate(LibraryScopeRoute(kind.key, id)) }
    val libraryNav = LibraryNav(
        onOpenObject = openObject,
        onCreate = { nav.navigateTopLevel(TopLevelDestination.CREATE) },
        onOpenScope = openScope,
        onFolders = { nav.navigate(FoldersRoute) },
        onCollections = { nav.navigate(CollectionsRoute) },
        onTags = { nav.navigate(TagsRoute) },
        onLabels = { nav.navigate(LabelsRoute) },
        onDuplicates = { nav.navigate(DuplicatesRoute) },
        onMemories = { nav.navigate(MemoriesRoute) },
        onSounds = { nav.navigate(SoundsRoute) },
        onTrails = { nav.navigate(TrailsRoute) },
        onModels = { nav.navigate(ModelLibraryRoute) },
    )
    val showOnMap: (MapFocus) -> Unit = { focus ->
        focusBus.request(focus)
        // Back to the Map if it is under the current screen; otherwise switch to the Map tab.
        if (!nav.popBackStack<MapRoute>(inclusive = false)) nav.navigateTopLevel(TopLevelDestination.MAP)
    }
    val guide: (GuideTarget) -> Unit = { t ->
        nav.navigate(
            GuideRoute(
                objectId = t.objectId, placeId = t.placeId,
                latitude = t.coordinate?.latitude ?: 0.0, longitude = t.coordinate?.longitude ?: 0.0,
                hasPoint = t.coordinate != null, label = t.label,
            ),
        )
    }

    NavHost(
        navController = nav,
        startDestination = ExploreRoute,
        modifier = modifier,
        enterTransition = { if (reduceMotion) EnterTransition.None else fadeIn(tween(duration)) + slideInHorizontally(tween(duration)) { it / 12 } },
        exitTransition = { if (reduceMotion) ExitTransition.None else fadeOut(tween(duration / 2)) },
        popEnterTransition = { if (reduceMotion) EnterTransition.None else fadeIn(tween(duration)) },
        popExitTransition = { if (reduceMotion) ExitTransition.None else fadeOut(tween(duration / 2)) + slideOutHorizontally(tween(duration)) { it / 12 } },
    ) {
        composable<ExploreRoute> {
            ExploreScreen(
                onOpenObject = openObject,
                onCreate = { nav.navigateTopLevel(TopLevelDestination.CREATE) },
                onOpenAr = { nav.navigate(ArRoute()) },
                onFindInAr = { id -> nav.navigate(ArRoute(focusObjectId = id.value)) },
                onMemories = { nav.navigate(MemoriesRoute) },
                onTrails = { nav.navigate(TrailsRoute) },
            )
        }
        composable<MapRoute> {
            MapScreen(
                onOpenObject = openObject,
                onGuide = guide,
                onFindInAr = { id -> nav.navigate(ArRoute(focusObjectId = id.value)) },
                onPlaceInAr = { id -> nav.navigate(ArRoute(placeObjectId = id.value)) },
                onOpenAr = { nav.navigate(ArRoute()) },
                onOpenPlace = { id -> nav.navigate(LocationDetailRoute(id)) },
                onNewPlace = { c -> nav.navigate(PlaceEditorRoute(latitude = c.latitude, longitude = c.longitude)) },
                onPlaces = { nav.navigate(PlacesRoute) },
                onOfflineMaps = { nav.navigate(OfflineMapsRoute) },
            )
        }
        composable<GuideRoute> { entry ->
            val r = entry.toRoute<GuideRoute>()
            GuideScreen(
                objectId = r.objectId, placeId = r.placeId,
                latitude = if (r.hasPoint) r.latitude else 0.0, longitude = if (r.hasPoint) r.longitude else 0.0, label = r.label,
                onBack = { nav.popBackStack() },
                onFindInAr = { id -> nav.navigate(ArRoute(focusObjectId = id.value)) },
                onOpenAr = { nav.navigate(ArRoute()) },
                onShowOnMap = { d ->
                    showOnMap(
                        when {
                            d.objectId != null -> MapFocus.Ghost(d.objectId.value)
                            d.placeId != null -> MapFocus.Place(d.placeId)
                            else -> MapFocus.Coordinate(d.coordinate)
                        },
                    )
                },
            )
        }
        composable<LocationDetailRoute> { entry ->
            val id = entry.toRoute<LocationDetailRoute>().id
            LocationDetailScreen(
                id = id,
                onBack = { nav.popBackStack() },
                onEdit = { nav.navigate(PlaceEditorRoute(placeId = id)) },
                onOpenObject = openObject,
                onShowOnMap = { showOnMap(MapFocus.Place(id)) },
                onGuide = { p -> guide(GuideTarget(placeId = p.id, label = p.label)) },
                onOpenAr = { nav.navigate(ArRoute()) },
            )
        }
        composable<PlaceEditorRoute> { entry ->
            val r = entry.toRoute<PlaceEditorRoute>()
            PlaceEditorScreen(r.placeId, r.latitude, r.longitude, onDone = { nav.popBackStack() })
        }
        composable<PlacesRoute> {
            PlacesScreen(
                onBack = { nav.popBackStack() },
                onOpenPlace = { id -> nav.navigate(LocationDetailRoute(id)) },
                onHistory = { nav.navigate(LocationHistoryRoute) },
                onCollections = { nav.navigate(CollectionsRoute) },
                onOfflineMaps = { nav.navigate(OfflineMapsRoute) },
            )
        }
        composable<LocationHistoryRoute> {
            LocationHistoryScreen(onBack = { nav.popBackStack() }, onOpenPlace = { id -> nav.navigate(LocationDetailRoute(id)) }, onOpenObject = openObject)
        }
        composable<CollectionsRoute> { CollectionsScreen(onBack = { nav.popBackStack() }, onOpen = { id -> openScope(LibraryScopeKind.COLLECTION, id) }) }
        composable<LibraryScopeRoute> { entry ->
            val r = entry.toRoute<LibraryScopeRoute>()
            LibraryScopeScreen(r.kind, r.id, onBack = { nav.popBackStack() }, nav = libraryNav)
        }
        composable<FoldersRoute> { FoldersScreen(onBack = { nav.popBackStack() }, onOpenFolder = { openScope(LibraryScopeKind.FOLDER, it) }) }
        composable<TagsRoute> { TagsScreen(onBack = { nav.popBackStack() }, onOpenTag = { openScope(LibraryScopeKind.TAG, it) }) }
        composable<LabelsRoute> { LabelsScreen(onBack = { nav.popBackStack() }, onOpenLabel = { openScope(LibraryScopeKind.LABEL, it) }) }
        composable<DuplicatesRoute> { DuplicatesScreen(onBack = { nav.popBackStack() }, onOpenObject = openObject) }
        composable<OfflineMapsRoute> {
            OfflineMapsScreen(onBack = { nav.popBackStack() }, onShowArea = { r -> showOnMap(MapFocus.Area(r.bounds)) })
        }
        composable<CreateRoute> {
            CreateScreen(
                onOpenStudio = { type -> nav.navigate(StudioRoute(type.storageKey)) },
                onTimeCapsule = { nav.navigate(StudioRoute(GhostObjectType.TEXT.storageKey, capsule = true)) },
                onNewTrail = { kind -> nav.navigate(TrailEditorRoute(kind = kind.key)) },
                onTrails = { nav.navigate(TrailsRoute) },
                onModels = { nav.navigate(ModelLibraryRoute) },
            )
        }
        // Phase 8: trails and treasure hunts.
        composable<ModelLibraryRoute> {
            com.ghostnotes.ui.feature.models.ModelLibraryScreen(
                onBack = { nav.popBackStack() },
                onNewObject = { id -> nav.navigate(StudioRoute(GhostObjectType.MODEL_3D.storageKey, modelId = id)) },
            )
        }
        composable<SoundsRoute> { com.ghostnotes.ui.feature.sounds.SoundsScreen(onBack = { nav.popBackStack() }, onOpenObject = openObject) }
        composable<TrailsRoute> {
            com.ghostnotes.ui.feature.trails.TrailsScreen(
                onBack = { nav.popBackStack() },
                onNew = { kind -> nav.navigate(TrailEditorRoute(kind = kind.key)) },
                onOpen = { id -> nav.navigate(TrailEditorRoute(trailId = id)) },
                onPlay = { id -> nav.navigate(TrailPlayRoute(id)) },
            )
        }
        composable<TrailEditorRoute> { entry ->
            val r = entry.toRoute<TrailEditorRoute>()
            com.ghostnotes.ui.feature.trails.TrailEditorScreen(
                trailId = r.trailId, kind = r.kind,
                onBack = { nav.popBackStack() },
                onEditStop = { tid, sid -> nav.navigate(StopEditorRoute(tid, sid)) },
                onPlay = { id -> nav.navigate(TrailPlayRoute(id)) },
                onOpenTrail = { id -> nav.navigate(TrailEditorRoute(trailId = id)) { popUpTo<TrailEditorRoute> { inclusive = true } } },
            )
        }
        composable<StopEditorRoute> { entry ->
            val r = entry.toRoute<StopEditorRoute>()
            com.ghostnotes.ui.feature.trails.StopEditorScreen(r.trailId, r.stopId, onDone = { nav.popBackStack() })
        }
        composable<TrailPlayRoute> { entry ->
            val id = entry.toRoute<TrailPlayRoute>().trailId
            com.ghostnotes.ui.feature.trails.TrailPlayScreen(
                trailId = id,
                onBack = { nav.popBackStack() },
                onEdit = { tid -> nav.navigate(TrailEditorRoute(trailId = tid)) },
                onOpenObject = openObject,
                onFindInAr = { gid -> nav.navigate(ArRoute(focusObjectId = gid.value)) },
                onGuide = { c, label -> guide(GuideTarget(coordinate = c, label = label)) },
            )
        }
        composable<LibraryRoute> { LibraryScreen(nav = libraryNav) }
        composable<SettingsRoute> {
            SettingsScreen(
                onPermissions = { nav.navigate(PermissionsRoute) },
                onDiagnostics = { nav.navigate(DiagnosticsRoute) },
                onAbout = { nav.navigate(AboutRoute) },
                onOfflineMaps = { nav.navigate(OfflineMapsRoute) },
                onPlaces = { nav.navigate(PlacesRoute) },
                onHistory = { nav.navigate(LocationHistoryRoute) },
                onReminders = { nav.navigate(RemindersRoute) },
                onMemories = { nav.navigate(MemoriesRoute) },
                onSecurity = { nav.navigate(SecurityRoute) },
                onBackup = { nav.navigate(BackupRoute) },
                onStorage = { nav.navigate(StorageRoute) },
                onIntegrity = { nav.navigate(IntegrityRoute) },
                onRecovery = { nav.navigate(RecoveryRoute) },
                onPrivacy = { nav.navigate(PrivacyRoute) },
            )
        }
        composable<StudioRoute> { entry ->
            val route = entry.toRoute<StudioRoute>()
            StudioHost(
                type = GhostObjectType.fromStorageKey(route.type),
                objectId = route.objectId,
                modelId = route.modelId,
                onOpenModelLibrary = { nav.navigate(ModelLibraryRoute) },
                onClose = { nav.popBackStack() },
                onSaved = { id ->
                    if (route.objectId.isNotBlank()) nav.popBackStack()
                    else {
                        nav.navigate(ObjectDetailRoute(id.value)) { popUpTo<StudioRoute> { inclusive = true } }
                        // "Time capsule" from Create: write the note, then set the capsule up.
                        if (route.capsule) nav.navigate(SpecialRoute(id.value))
                    }
                },
            )
        }
        composable<ObjectDetailRoute> { entry ->
            ObjectDetailScreen(
                objectId = entry.toRoute<ObjectDetailRoute>().objectId,
                onBack = { nav.popBackStack() },
                onEdit = { obj -> nav.navigate(StudioRoute(obj.type.storageKey, obj.id.value)) },
                onOpenObject = { id -> nav.navigate(ObjectDetailRoute(id.value)) { popUpTo<ObjectDetailRoute> { inclusive = true } } },
                onPlaceInAr = { obj -> nav.navigate(ArRoute(placeObjectId = obj.id.value)) },
                onFindInAr = { obj -> nav.navigate(ArRoute(focusObjectId = obj.id.value)) },
                onShowOnMap = { obj -> showOnMap(MapFocus.Ghost(obj.id.value)) },
                onGuide = { obj -> guide(GuideTarget(objectId = obj.id.value, label = obj.title)) },
                onCollections = { nav.navigate(CollectionsRoute) },
                onOpenScope = openScope,
                onSpecial = { id -> nav.navigate(SpecialRoute(id)) },
            )
        }
        composable<SpecialRoute> { entry ->
            SpecialScreen(
                objectId = entry.toRoute<SpecialRoute>().objectId,
                onBack = { nav.popBackStack() },
                onAddMoment = { id -> nav.navigate(MomentEditorRoute(id)) },
                onEditMoment = { mid -> nav.navigate(MomentEditorRoute(entry.toRoute<SpecialRoute>().objectId, mid)) },
            )
        }
        composable<MemoriesRoute> { MemoriesScreen(onBack = { nav.popBackStack() }, onOpenObject = openObject, onReminders = { nav.navigate(RemindersRoute) }) }
        composable<MomentEditorRoute> { entry ->
            val r = entry.toRoute<MomentEditorRoute>()
            MomentEditorScreen(r.objectId, r.momentId, onDone = { nav.popBackStack() })
        }
        composable<RemindersRoute> { RemindersScreen(onBack = { nav.popBackStack() }) }
        composable<ArRoute> { entry ->
            val route = entry.toRoute<ArRoute>()
            ArScreen(
                placeObjectId = route.placeObjectId,
                focusObjectId = route.focusObjectId,
                onBack = { nav.popBackStack() },
                onEdit = { obj -> nav.navigate(StudioRoute(obj.type.storageKey, obj.id.value)) },
                onOpenDetails = { id -> nav.navigate(ObjectDetailRoute(id.value)) },
            )
        }
        // Phase 9.
        composable<SecurityRoute> { com.ghostnotes.ui.feature.security.SecurityScreen(onBack = { nav.popBackStack() }) }
        composable<BackupRoute> { com.ghostnotes.ui.feature.data.BackupScreen(onBack = { nav.popBackStack() }) }
        composable<StorageRoute> {
            com.ghostnotes.ui.feature.data.StorageScreen(
                onBack = { nav.popBackStack() }, onBackups = { nav.navigate(BackupRoute) }, onOfflineMaps = { nav.navigate(OfflineMapsRoute) },
                onDuplicates = { nav.navigate(DuplicatesRoute) }, onOpenObject = openObject,
            )
        }
        composable<IntegrityRoute> { com.ghostnotes.ui.feature.data.IntegrityScreen(onBack = { nav.popBackStack() }, onBackups = { nav.navigate(BackupRoute) }, onOpenObject = openObject) }
        composable<RecoveryRoute> { com.ghostnotes.ui.feature.data.RecoveryScreen(onBack = { nav.popBackStack() }, onOpenObject = { id -> nav.navigate(ObjectDetailRoute(id.value)) { popUpTo<RecoveryRoute> { inclusive = false } } }) }
        composable<PrivacyRoute> {
            com.ghostnotes.ui.feature.data.PrivacyScreen(
                onBack = { nav.popBackStack() }, onPermissions = { nav.navigate(PermissionsRoute) },
                onErased = { nav.navigateTopLevel(TopLevelDestination.EXPLORE) },
            )
        }
        composable<PermissionsRoute> { PermissionsScreen(onBack = { nav.popBackStack() }) }
        composable<DiagnosticsRoute> { DiagnosticsScreen(onBack = { nav.popBackStack() }) }
        composable<AboutRoute> { AboutScreen(onBack = { nav.popBackStack() }) }
    }
}
