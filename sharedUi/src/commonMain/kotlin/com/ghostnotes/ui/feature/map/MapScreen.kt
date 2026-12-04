package com.ghostnotes.ui.feature.map

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ghostnotes.shared.domain.map.GeoBounds
import com.ghostnotes.shared.domain.map.MapLayer
import com.ghostnotes.shared.domain.map.MapTileService
import com.ghostnotes.shared.domain.map.NetworkHealth
import com.ghostnotes.shared.domain.map.RegionEstimate
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.places.SavedLocation
import com.ghostnotes.shared.domain.settings.DistanceFormatter
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.domain.spatial.GeoMath
import com.ghostnotes.shared.platform.LocationAvailability
import com.ghostnotes.ui.common.Presentation
import com.ghostnotes.ui.designsystem.GhostIcons
import com.ghostnotes.ui.designsystem.GhostPalette
import com.ghostnotes.ui.designsystem.GhostTextButton
import com.ghostnotes.ui.designsystem.GhostTheme
import com.ghostnotes.ui.designsystem.LocalReduceMotion
import com.ghostnotes.ui.designsystem.PrimaryButton
import com.ghostnotes.ui.designsystem.SecondaryButton
import com.ghostnotes.ui.designsystem.Tone
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel
import kotlin.math.roundToInt

/** Where the guide screen should lead. */
data class GuideTarget(val objectId: String = "", val placeId: String = "", val coordinate: GeoCoordinate? = null, val label: String = "")

private enum class MapMode { BROWSE, FIX_POSITION, DOWNLOAD }

private val PANEL_WIDTH = 360.dp

@OptIn(FlowPreview::class)
@Composable
fun MapScreen(
    onOpenObject: (GhostId) -> Unit,
    onGuide: (GuideTarget) -> Unit = {},
    onFindInAr: (GhostId) -> Unit = {},
    onPlaceInAr: (GhostId) -> Unit = {},
    onOpenAr: () -> Unit = {},
    onOpenPlace: (String) -> Unit = {},
    onNewPlace: (GeoCoordinate) -> Unit = {},
    onPlaces: () -> Unit = {},
    onOfflineMaps: () -> Unit = {},
    vm: MapViewModel = koinViewModel(),
) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val location by vm.location.collectAsStateWithLifecycle()
    val heading by vm.heading.collectAsStateWithLifecycle()
    val ghosts by vm.shownGhosts.collectAsStateWithLifecycle()
    val all by vm.allGhosts.collectAsStateWithLifecycle()
    val places by vm.shownPlaces.collectAsStateWithLifecycle()
    val groups by vm.groups.collectAsStateWithLifecycle()
    val collections by vm.collectionList.collectAsStateWithLifecycle()
    val visits by vm.visitSummaries.collectAsStateWithLifecycle()
    val filter by vm.filter.collectAsStateWithLifecycle()
    val selection by vm.selection.collectAsStateWithLifecycle()
    val ghostDetails by vm.ghostDetails.collectAsStateWithLifecycle()
    val selectedPlace by vm.selectedPlace.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    val results by vm.searchResults.collectAsStateWithLifecycle()
    val nearby by vm.nearby.collectAsStateWithLifecycle()
    val discoverCenter by vm.discoverCenter.collectAsStateWithLifecycle()
    val discoverRadius by vm.discoverRadius.collectAsStateWithLifecycle()
    val network by vm.network.collectAsStateWithLifecycle()
    val regions by vm.offlineRegions.collectAsStateWithLifecycle()
    val progress by vm.regionProgress.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val coverage by vm.coverage.collectAsStateWithLifecycle()
    val reduceMotion = LocalReduceMotion.current
    val anim = if (reduceMotion) 0 else 480
    val unit = settings.distanceUnit
    val scope = rememberCoroutineScope()

    val camera = remember {
        val lat = settings.mapLastLatitude; val lon = settings.mapLastLongitude
        if (lat != null && lon != null) MapCameraState(GeoCoordinate(lat, lon), settings.mapLastZoom ?: 15.0) else MapCameraState(GeoCoordinate(20.0, 0.0), 2.0)
    }
    var positioned by rememberSaveable { mutableStateOf(settings.mapLastLatitude != null) }
    val tiles = remember { TileRenderCache(vm.tileService, scope) }
    // Phase 10: while the map is shown, memory pressure drops the tiles that are off screen.
    val pressure = org.koin.compose.koinInject<com.ghostnotes.shared.core.MemoryPressure>()
    androidx.compose.runtime.DisposableEffect(tiles) {
        pressure.register("map-tiles") { level -> if (level != com.ghostnotes.shared.core.TrimLevel.BACKGROUND) tiles.trimForMemory() }
        onDispose { pressure.unregister("map-tiles") }
    }
    var mode by rememberSaveable { mutableStateOf(MapMode.BROWSE) }
    var fixTarget by rememberSaveable { mutableStateOf<String?>(null) }
    var showLayers by rememberSaveable { mutableStateOf(false) }
    var showFilters by rememberSaveable { mutableStateOf(false) }
    var showDiscover by rememberSaveable { mutableStateOf(false) }

    val layers = MapLayersShown(
        streets = MapLayer.STREETS in settings.mapLayers,
        buildings = MapLayer.BUILDINGS in settings.mapLayers,
        labels = MapLayer.LABELS in settings.mapLayers,
        ghosts = MapLayer.GHOSTS in settings.mapLayers,
        places = MapLayer.PLACES in settings.mapLayers,
        accuracy = MapLayer.ACCURACY in settings.mapLayers,
        offlineAreas = MapLayer.OFFLINE_AREAS in settings.mapLayers,
        visits = MapLayer.VISITS in settings.mapLayers,
    )

    // Turning the street map on, or the connection coming back, retries tiles that were missing.
    LaunchedEffect(settings.mapOnlineTiles, network == NetworkHealth.ONLINE) { tiles.retryUnavailable() }

    // First open with no saved view: go to the user's position, or to everything they saved.
    LaunchedEffect(location.fix, all, camera.isLaidOut) {
        if (positioned || !camera.isLaidOut) return@LaunchedEffect
        val fix = location.fix
        val list = all
        when {
            fix != null -> { camera.animateTo(fix.coordinate, 16.0, anim); positioned = true }
            list != null && list.isNotEmpty() -> { camera.animateToBounds(GeoBounds.around(list.map { it.coordinate })!!, durationMs = anim); positioned = true }
        }
    }

    LaunchedEffect(Unit) {
        vm.cameraRequests.collect { r ->
            if (!camera.isLaidOut) delay(50)
            positioned = true
            when {
                r.bounds != null -> camera.animateToBounds(r.bounds, durationMs = anim)
                r.center != null -> camera.animateTo(r.center, r.zoom ?: camera.zoom, anim)
            }
        }
    }

    // When the camera rests: remember it and check which visible tiles are stored on the device.
    LaunchedEffect(Unit) {
        snapshotFlow { camera.center to camera.zoom }.debounce(700).collect { (c, z) ->
            if (!camera.isLaidOut || !positioned) return@collect
            vm.onCameraSettled(c, z)
            vm.checkCoverage(camera.camera.visibleTiles(MapTileService.MAX_TILE_ZOOM))
        }
    }

    LaunchedEffect(message) { if (message != null) { delay(4_000); vm.clearMessage() } }

    val guideTarget: GeoCoordinate? = when (val s = selection) {
        is MapSelection.Ghost -> ghostDetails?.ghost?.coordinate
        is MapSelection.Place -> selectedPlace?.coordinate
        is MapSelection.Pin -> s.coordinate
        null -> null
    }

    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        val wide = maxWidth > maxHeight && maxWidth >= 600.dp
        // In landscape a selected item hidden behind the side panel slides into the free part of the map.
        LaunchedEffect(selection, wide, guideTarget != null) {
            val target = guideTarget ?: return@LaunchedEffect
            if (!wide || !camera.isLaidOut) return@LaunchedEffect
            val cam = camera.camera
            val (x, _) = cam.toScreen(target)
            val freeRight = cam.widthPx - PANEL_WIDTH.value - 68 - 16
            if (x > freeRight) camera.animateTo(cam.toGeo(cam.widthPx / 2 + (x - freeRight / 2), cam.heightPx / 2), camera.zoom, anim)
        }
        GhostMapView(
            state = camera,
            tiles = tiles,
            layers = layers,
            ghosts = ghosts,
            places = places,
            visitCounts = visits.mapValues { it.value.count },
            offlineAreas = regions.map { it.bounds },
            me = location.fix,
            meIsStale = location.isStale,
            heading = heading,
            selection = selection,
            guideTarget = if (mode == MapMode.BROWSE) guideTarget else null,
            unit = unit,
            showCrosshair = mode == MapMode.FIX_POSITION,
            reduceMotion = reduceMotion,
            onSelectGhost = { vm.select(MapSelection.Ghost(it.objectId.value)); showDiscover = false },
            onSelectPlace = { vm.select(MapSelection.Place(it.id)); showDiscover = false },
            onTapMap = { if (mode == MapMode.BROWSE) { vm.select(null); showLayers = false; showFilters = false } },
            onLongPress = { if (mode == MapMode.BROWSE) vm.select(MapSelection.Pin(it)) },
        )

        // Landscape: panels on the right. The plain summary sits low so the middle of the map stays free.
        val onlySummary = mode == MapMode.BROWSE && selection == null && !showDiscover
        val panelModifier = if (wide) {
            if (onlySummary) Modifier.align(Alignment.BottomEnd).padding(end = 68.dp, bottom = 30.dp).width(PANEL_WIDTH)
            else Modifier.align(Alignment.TopEnd).padding(top = 72.dp, end = 68.dp).width(PANEL_WIDTH)
        }
        // Leaves the scale bar and the map attribution (required by the tile licence) visible below.
        else Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(start = 10.dp, end = 10.dp, top = 10.dp, bottom = 30.dp)

        Column(
            Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = query,
                    onValueChange = vm::setQuery,
                    modifier = Modifier.weight(1f).widthIn(max = 520.dp),
                    placeholder = { Text("Search", maxLines = 1) },
                    leadingIcon = { Icon(GhostIcons.Search, contentDescription = null) },
                    trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { vm.setQuery("") }) { Icon(GhostIcons.Close, contentDescription = "Clear search") } },
                    singleLine = true,
                    shape = RoundedCornerShape(24.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = GhostPalette.BackgroundSecondary.copy(alpha = 0.96f),
                        unfocusedContainerColor = GhostPalette.BackgroundSecondary.copy(alpha = 0.92f),
                        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                    ),
                    label = null,
                )
                Spacer(Modifier.width(6.dp))
                RoundButton(GhostIcons.Layers, "Map layers") { showLayers = !showLayers; showFilters = false }
                Spacer(Modifier.width(6.dp))
                BadgedBox(badge = { if (!filter.isEmpty) Badge { Text(filter.activeCount.toString()) } }) {
                    RoundButton(GhostIcons.Filter, "Filters") { showFilters = !showFilters; showLayers = false }
                }
                Spacer(Modifier.width(6.dp))
                RoundButton(GhostIcons.Pin, "Places") { onPlaces() }
            }

            // Honest status: where the map comes from, and what is hidden.
            // Notices ("Arrived at …", "Position corrected") lead the status row, so they never cover the map's controls.
            AnimatedVisibility(message != null, enter = fadeIn(), exit = fadeOut()) {
                MapPill(message.orEmpty(), Tone.POSITIVE, GhostIcons.Check) { vm.clearMessage() }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (layers.streets) {
                    val cov = coverage
                    when {
                        network == NetworkHealth.DISABLED && cov != null && cov.first == cov.second ->
                            MapPill("Offline map: this view is stored on your device", Tone.POSITIVE, GhostIcons.Download)
                        network == NetworkHealth.DISABLED && cov != null && cov.first > 0 ->
                            MapPill("Street map off · ${cov.first} of ${cov.second} tiles here are stored", Tone.WARNING, GhostIcons.Map) { showLayers = true }
                        network == NetworkHealth.DISABLED -> MapPill("Street map off · no map stored here", Tone.WARNING, GhostIcons.Map) { showLayers = true }
                        network == NetworkHealth.OFFLINE && cov != null && cov.first < cov.second ->
                            MapPill("Offline · ${cov.first} of ${cov.second} tiles here are stored", Tone.WARNING, GhostIcons.Wifi)
                        network == NetworkHealth.OFFLINE -> MapPill("Offline · showing stored map", Tone.INFO, GhostIcons.Wifi)
                        cov != null && cov.second > 0 && cov.first == cov.second -> MapPill("This view is stored for offline use", Tone.POSITIVE, GhostIcons.Download)
                    }
                }
                if (!filter.isEmpty) MapPill("${filter.activeCount} filter${if (filter.activeCount > 1) "s" else ""} · ${ghosts.size} of ${all?.size ?: 0} ghosts", Tone.INFO, GhostIcons.Filter) { showFilters = true }
                progress.values.filter { it.running }.forEach { p -> MapPill("Downloading map ${p.done}/${p.total}", Tone.INFO, GhostIcons.Download) { onOfflineMaps() } }
                when (location.availability) {
                    LocationAvailability.PERMISSION_MISSING -> MapPill("Allow location to see where you are", Tone.WARNING, GhostIcons.Location) { vm.requestLocation() }
                    LocationAvailability.SERVICES_DISABLED -> MapPill("Location is off", Tone.WARNING, GhostIcons.Location)
                    else -> Unit
                }
            }

            if (query.isNotBlank()) {
                SearchResults(results, query, unit, location.fix?.coordinate, onPick = { vm.goTo(it) }, modifier = Modifier.fillMaxWidth().widthIn(max = 560.dp))
            } else if (showLayers) {
                LayersSheet(settings, network, vm::toggleLayer, { vm.setOnlineTiles(it) }, onOfflineMaps, { showLayers = false }, Modifier.widthIn(max = 460.dp))
            } else if (showFilters) {
                FiltersSheet(
                    filter, collections, groups, unit, hasFix = location.fix != null,
                    onChange = vm::setFilter,
                    onDistanceFromMe = { r -> vm.setFilter(filter.copy(center = if (r == null) null else location.fix?.coordinate, radiusM = r)) },
                    onClose = { showFilters = false },
                    modifier = Modifier.widthIn(max = 460.dp),
                )
            }
        }

        // Zoom and position controls (out of the way while a sheet is open in portrait).
        if (wide || !(showLayers || showFilters || query.isNotBlank())) Column(
            Modifier.align(if (wide) Alignment.CenterEnd else Alignment.CenterEnd).padding(end = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            RoundButton(GhostIcons.Plus, "Zoom in") { scope.launch { camera.animateTo(camera.center, camera.zoom + 1, if (reduceMotion) 0 else 220) } }
            RoundButton(GhostIcons.Minus, "Zoom out") { scope.launch { camera.animateTo(camera.center, camera.zoom - 1, if (reduceMotion) 0 else 220) } }
            RoundButton(GhostIcons.MyLocation, "Centre on my location") { vm.centerOnMe() }
            RoundButton(GhostIcons.Resize, "Show everything") { vm.showAll() }
        }

        // Bottom: what is selected, or the current mode, or the nearby list.
        // In portrait an open sheet or search list owns the screen: the bottom panel steps aside.
        val sheetOpen = query.isNotBlank() || showLayers || showFilters
        if (!(sheetOpen && !wide)) Box(panelModifier) {
            when (mode) {
                MapMode.FIX_POSITION -> FixPositionBar(
                    onCancel = { mode = MapMode.BROWSE; fixTarget = null },
                    onSave = {
                        val id = fixTarget
                        if (id != null) {
                            val accuracy = (camera.camera.metersPerPixel * 12).coerceIn(1.0, 50.0)
                            vm.correctPosition(id, camera.center, accuracy)
                        }
                        mode = MapMode.BROWSE; fixTarget = null
                    },
                )
                MapMode.DOWNLOAD -> DownloadPanel(
                    bounds = camera.camera.visibleBounds,
                    minZoom = (camera.camera.tileZoom() - 3).coerceAtLeast(0),
                    online = settings.mapOnlineTiles,
                    estimate = { b, z -> vm.estimate(b, z) },
                    onTurnOn = { vm.setOnlineTiles(true) },
                    onCancel = { mode = MapMode.BROWSE },
                    onDownload = { name, b, z -> vm.download(name, b, z) { mode = MapMode.BROWSE } },
                )
                MapMode.BROWSE -> {
                    val details = ghostDetails
                    val place = selectedPlace
                    // "Ghosts near here" on a selection: the nearby list replaces the selection panel.
                    if (selection != null && showDiscover) DiscoverPanel(
                        nearby, discoverCenter, discoverRadius, hasSelection = true, unit = unit,
                        onCenter = vm::setDiscoverCenter, onRadius = vm::setDiscoverRadius,
                        onPick = { item ->
                            vm.select(MapSelection.Ghost(item.ghost.objectId.value))
                            showDiscover = false
                            scope.launch { camera.animateTo(item.ghost.coordinate, camera.zoom.coerceAtLeast(16.5), anim) }
                        },
                        onClose = { showDiscover = false },
                    ) else when (val s = selection) {
                        is MapSelection.Ghost -> if (details != null) GhostPanel(
                            details, unit,
                            onClose = { vm.select(null) },
                            onDetails = { onOpenObject(details.ghost.objectId) },
                            onGuide = { onGuide(GuideTarget(objectId = details.ghost.objectId.value, label = details.ghost.title)) },
                            onFindInAr = { onFindInAr(details.ghost.objectId) },
                            onPlaceInAr = { onPlaceInAr(details.ghost.objectId) },
                            onFixPosition = {
                                fixTarget = details.ghost.objectId.value
                                mode = MapMode.FIX_POSITION
                                scope.launch { camera.animateTo(details.ghost.coordinate, camera.zoom.coerceAtLeast(18.0), anim) }
                            },
                            onSaveAsPlace = { onNewPlace(details.ghost.coordinate) },
                        )
                        is MapSelection.Place -> if (place != null) PlacePanel(
                            place, groups.firstOrNull { it.id == place.groupId },
                            ghostsInside = all.orEmpty().count { place.contains(it.coordinate) },
                            visits = visits[place.id],
                            distanceM = location.fix?.let { GeoMath.distanceMeters(it.coordinate, place.coordinate) },
                            unit = unit,
                            onClose = { vm.select(null) },
                            onDetails = { onOpenPlace(place.id) },
                            onGuide = { onGuide(GuideTarget(placeId = place.id, label = place.label)) },
                            onOpenAr = onOpenAr,
                        )
                        is MapSelection.Pin -> PinPanel(
                            s.coordinate,
                            distanceM = location.fix?.let { GeoMath.distanceMeters(it.coordinate, s.coordinate) },
                            unit = unit,
                            onClose = { vm.select(null) },
                            onSavePlace = { onNewPlace(s.coordinate) },
                            onGuide = { onGuide(GuideTarget(coordinate = s.coordinate, label = "Dropped pin")) },
                            onSearchHere = { vm.setDiscoverCenter(DiscoverCenter.SELECTION); showDiscover = true },
                            onDirections = { vm.openDirections(s.coordinate, "Dropped pin") },
                        )
                        null -> if (showDiscover) DiscoverPanel(
                            nearby, discoverCenter, discoverRadius, hasSelection = false, unit = unit,
                            onCenter = vm::setDiscoverCenter, onRadius = vm::setDiscoverRadius,
                            onPick = { item ->
                                vm.select(MapSelection.Ghost(item.ghost.objectId.value))
                                showDiscover = false
                                scope.launch { camera.animateTo(item.ghost.coordinate, camera.zoom.coerceAtLeast(16.5), anim) }
                            },
                            onClose = { showDiscover = false },
                        ) else SummaryBar(
                            ghosts = ghosts.size, places = places.size, filtered = !filter.isEmpty,
                            onNearby = { showDiscover = true },
                            onDownload = { mode = MapMode.DOWNLOAD; showLayers = false; showFilters = false },
                        )
                    }
                }
            }
        }

        // The street-map question, asked once.
        if (!settings.mapTilesDecided) {
            MapCard(Modifier.align(Alignment.Center).padding(20.dp).widthIn(max = 440.dp)) {
                Text("Show a street map?", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Ghost Notes can download street-map tiles from OpenFreeMap (free, no account). The tile server then sees which map areas you look at, " +
                        "and nothing else: your ghosts, places and visits never leave this device. Tiles you have seen are kept, so those areas work offline. " +
                        "You can change this any time in Map layers.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimaryButton("Turn on street map", { vm.setOnlineTiles(true) })
                    SecondaryButton("Keep it offline", { vm.setOnlineTiles(false) })
                }
            }
        }

    }
}

@Composable
private fun RoundButton(icon: ImageVector, description: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = GhostPalette.BackgroundSecondary.copy(alpha = 0.94f),
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 3.dp,
        modifier = Modifier.size(46.dp).semantics { contentDescription = description },
    ) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp)) }
    }
}

@Composable
private fun SummaryBar(ghosts: Int, places: Int, filtered: Boolean, onNearby: () -> Unit, onDownload: () -> Unit) {
    MapCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    (if (ghosts == 1) "1 ghost" else "$ghosts ghosts") + " · " + (if (places == 1) "1 place" else "$places places"),
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    if (filtered) "Filtered. Long-press the map to drop a pin." else "Tap a marker to open it. Long-press the map to drop a pin.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MapAction("Nearby", GhostIcons.Explore, onNearby)
            MapAction("Download this area", GhostIcons.Download, onDownload)
        }
    }
}

@Composable
private fun FixPositionBar(onCancel: () -> Unit, onSave: () -> Unit) {
    MapCard {
        Text("Fix the map position", style = MaterialTheme.typography.titleMedium)
        Text(
            "Move the map until the cross sits on the ghost's real spot. Only its GPS position changes: its AR placement and saved surface images are kept.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PrimaryButton("Save position here", onSave)
            SecondaryButton("Cancel", onCancel)
        }
    }
}

@Composable
private fun DownloadPanel(
    bounds: GeoBounds,
    minZoom: Int,
    online: Boolean,
    estimate: suspend (GeoBounds, Int) -> RegionEstimate,
    onTurnOn: () -> Unit,
    onCancel: () -> Unit,
    onDownload: (String, GeoBounds, Int) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf("") }
    var est by remember { mutableStateOf<RegionEstimate?>(null) }
    LaunchedEffect(bounds, minZoom) { est = estimate(bounds, minZoom) }
    MapCard {
        Text("Download this area", style = MaterialTheme.typography.titleMedium)
        val e = est
        Text(
            when {
                e == null -> "Measuring…"
                e.problem != null -> e.problem!!
                else -> "The visible area at zoom levels ${e.minZoom}–${e.maxZoom}: ${e.tiles} tiles, about ${Presentation.bytes(e.approxBytes)}. " +
                    "It stays on this device and works without internet."
            },
            style = MaterialTheme.typography.bodySmall,
            color = if (e?.problem != null) GhostTheme.colors.warning else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!online) {
            Text("Downloading needs the street map turned on (it uses the network).", style = MaterialTheme.typography.bodySmall, color = GhostTheme.colors.warning)
            GhostTextButton("Turn on street map", onTurnOn)
        }
        OutlinedTextField(name, { name = it.take(60) }, label = { Text("Name of the area") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PrimaryButton("Download", { onDownload(name, bounds, minZoom) }, enabled = online && e?.ok == true && name.isNotBlank())
            SecondaryButton("Cancel", onCancel)
        }
    }
}
