package com.ghostnotes.ui.feature.map

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.map.ArStatusFilter
import com.ghostnotes.shared.domain.map.GeoBounds
import com.ghostnotes.shared.domain.map.MapFilter
import com.ghostnotes.shared.domain.map.MapGhost
import com.ghostnotes.shared.domain.map.MapLayer
import com.ghostnotes.shared.domain.map.MapQuery
import com.ghostnotes.shared.domain.map.MapSearch
import com.ghostnotes.shared.domain.map.MapSearchResult
import com.ghostnotes.shared.domain.map.MapTileService
import com.ghostnotes.shared.domain.map.NetworkHealth
import com.ghostnotes.shared.domain.map.OfflineRegion
import com.ghostnotes.shared.domain.map.OfflineRegionManager
import com.ghostnotes.shared.domain.map.PlaceNameIndex
import com.ghostnotes.shared.domain.map.RegionEstimate
import com.ghostnotes.shared.domain.map.RegionProgress
import com.ghostnotes.shared.domain.map.TileKey
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.places.CollectionRepository
import com.ghostnotes.shared.domain.places.GhostCollection
import com.ghostnotes.shared.domain.places.LocationGroup
import com.ghostnotes.shared.domain.places.SavedLocation
import com.ghostnotes.shared.domain.places.SavedLocationRepository
import com.ghostnotes.shared.domain.places.VisitEvent
import com.ghostnotes.shared.domain.places.VisitRepository
import com.ghostnotes.shared.domain.places.VisitSummary
import com.ghostnotes.shared.domain.places.VisitTracker
import com.ghostnotes.shared.domain.repository.GhostComposer
import com.ghostnotes.shared.domain.repository.GhostObjectRepository
import com.ghostnotes.shared.domain.repository.PlacementRepository
import com.ghostnotes.shared.domain.repository.SettingsRepository
import com.ghostnotes.shared.domain.settings.AppSettings
import com.ghostnotes.shared.domain.spatial.DeviceHeading
import com.ghostnotes.shared.domain.spatial.DiscoveryEngine
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.domain.spatial.GeoMath
import com.ghostnotes.shared.domain.spatial.Placement
import com.ghostnotes.shared.domain.spatial.PlacementResolution
import com.ghostnotes.shared.domain.spatial.PlacementResolver
import com.ghostnotes.shared.domain.spatial.SpatialCapabilityChecker
import com.ghostnotes.shared.domain.spatial.SpatialTrackingEngine
import com.ghostnotes.shared.platform.AppPermission
import com.ghostnotes.shared.platform.ExternalNavigator
import com.ghostnotes.shared.platform.HeadingProvider
import com.ghostnotes.shared.platform.LocationProvider
import com.ghostnotes.shared.platform.PermissionController
import com.ghostnotes.ui.common.LocationUiState
import com.ghostnotes.ui.common.observeLocation
import com.ghostnotes.ui.feature.places.MapFocus
import com.ghostnotes.ui.feature.places.MapFocusBus
import com.ghostnotes.ui.feature.places.PlacePresentation
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** What is selected on the map. */
sealed interface MapSelection {
    data class Ghost(val objectId: String) : MapSelection
    data class Place(val id: String) : MapSelection
    data class Pin(val coordinate: GeoCoordinate) : MapSelection
}

/** Where "nearby" is measured from. */
enum class DiscoverCenter { ME, MAP_CENTER, SELECTION }

data class NearbyItem(val ghost: MapGhost, val distanceM: Double, val bearingDeg: Double, val place: SavedLocation?)

data class GhostDetails(
    val ghost: MapGhost,
    val placement: Placement,
    val place: SavedLocation?,
    val distanceM: Double?,
    val bearingDeg: Double?,
    val resolution: PlacementResolution?,
)

data class CameraRequest(val center: GeoCoordinate? = null, val zoom: Double? = null, val bounds: GeoBounds? = null)

class MapViewModel(
    private val permissions: PermissionController,
    locationProvider: LocationProvider,
    placementRepository: PlacementRepository,
    objects: GhostObjectRepository,
    collections: CollectionRepository,
    private val places: SavedLocationRepository,
    visits: VisitRepository,
    private val settingsRepository: SettingsRepository,
    private val discovery: DiscoveryEngine,
    private val resolver: PlacementResolver,
    private val engine: SpatialTrackingEngine,
    private val capabilityChecker: SpatialCapabilityChecker,
    private val headingProvider: HeadingProvider,
    val tileService: MapTileService,
    private val regions: OfflineRegionManager,
    private val names: PlaceNameIndex,
    private val visitTracker: VisitTracker,
    private val composer: GhostComposer,
    private val navigator: ExternalNavigator,
    private val focusBus: MapFocusBus,
    /** Phase 7: locked collections hide their members from the Map. */
    private val locks: com.ghostnotes.shared.domain.special.CollectionLockService? = null,
) : ViewModel() {
    private val sharing = SharingStarted.WhileSubscribed(5_000)
    val settings: StateFlow<AppSettings> = settingsRepository.settings

    val location: StateFlow<LocationUiState> =
        observeLocation(permissions, locationProvider, intervalMillis = 5_000, onFix = visitTracker::onFix)
            .stateIn(viewModelScope, sharing, LocationUiState.Initial)

    val heading: StateFlow<DeviceHeading?> = location
        .map { l -> l.fix?.coordinate?.let { GeoCoordinate(it.latitude.roundToInt().toDouble(), it.longitude.roundToInt().toDouble()) } }
        .distinctUntilChanged()
        .flatMapLatest { near -> if (headingProvider.isAvailable()) headingProvider.headings(near).catch { } else flowOf(null) }
        .stateIn(viewModelScope, sharing, null)

    private data class GhostRow(val ghost: MapGhost, val placement: Placement)

    private val minuteTicks = kotlinx.coroutines.flow.flow { while (true) { emit(Unit); kotlinx.coroutines.delay(30_000) } }

    @Suppress("UNCHECKED_CAST")
    private val rows: StateFlow<List<GhostRow>?> = combine(
        listOf(
            placementRepository.observeAll(), objects.observeActive(), collections.observeMemberships(),
            locks?.hiddenMembers ?: flowOf(emptySet<GhostId>()), location.map { it.fix }.distinctUntilChanged(), minuteTicks,
        ),
    ) { a ->
        val ps = a[0] as List<Placement>
        val objs = a[1] as List<com.ghostnotes.shared.domain.model.GhostObject>
        val member = a[2] as Map<GhostId, Set<String>>
        val locked = a[3] as Set<GhostId>
        val here = a[4] as com.ghostnotes.shared.domain.spatial.GeoFix?
        val nowMs = kotlin.time.Clock.System.now().toEpochMilliseconds()
        val zone = kotlinx.datetime.TimeZone.currentSystemDefault()
        val byId = objs.associateBy { it.id }
        // One geographic position per ghost (the first one), as everywhere else in the app.
        ps.groupBy { it.objectId }.mapNotNull { (id, list) ->
            val p = list.minBy { it.createdAt }
            val o = byId[id] ?: return@mapNotNull null
            // Phase 7: hidden, not now, too far, expired, or in a locked collection: not on the map.
            if (id in locked) return@mapNotNull null
            val d = here?.let { GeoMath.distanceMeters(it.coordinate, p.geo.coordinate) }
            val unc = (here?.horizontalAccuracyM ?: 0.0) + p.geo.horizontalAccuracyM
            if (com.ghostnotes.shared.domain.spatial.ar.VisibilityRules.worldBlock(o, nowMs, zone, d, unc) != null) return@mapNotNull null
            GhostRow(
                MapGhost(
                    objectId = id, placementId = p.id, title = com.ghostnotes.shared.domain.special.Concealments.displayTitle(o),
                    description = if (com.ghostnotes.shared.domain.special.Concealments.hidesText(o, nowMs)) "" else o.description, type = o.type,
                    coordinate = p.geo.coordinate, accuracyM = p.geo.horizontalAccuracyM, placedInAr = p.hasSpatialData,
                    isFavorite = o.isFavorite, isArchived = o.isArchived, collectionIds = member[id] ?: emptySet(),
                    createdAtMillis = o.createdAt.toEpochMilliseconds(),
                ),
                p,
            )
        }
    }.stateIn(viewModelScope, sharing, null)

    val allGhosts: StateFlow<List<MapGhost>?> = rows.map { r -> r?.map { it.ghost } }.stateIn(viewModelScope, sharing, null)
    val savedPlaces: StateFlow<List<SavedLocation>> = places.observeAll().stateIn(viewModelScope, sharing, emptyList())
    val groups: StateFlow<List<LocationGroup>> = places.observeGroups().stateIn(viewModelScope, sharing, emptyList())
    val collectionList: StateFlow<List<GhostCollection>> = collections.observeAll().stateIn(viewModelScope, sharing, emptyList())
    val visitSummaries: StateFlow<Map<String, VisitSummary>> = visits.observeSummaries().stateIn(viewModelScope, sharing, emptyMap())

    private val _filter = MutableStateFlow(MapFilter())
    val filter: StateFlow<MapFilter> = _filter.asStateFlow()

    val shownGhosts: StateFlow<List<MapGhost>> = combine(allGhosts, savedPlaces, _filter) { g, p, f -> MapQuery.filterGhosts(g.orEmpty(), p, f) }
        .stateIn(viewModelScope, sharing, emptyList())
    val shownPlaces: StateFlow<List<SavedLocation>> = combine(savedPlaces, _filter) { p, f -> MapQuery.filterPlaces(p, f) }
        .stateIn(viewModelScope, sharing, emptyList())

    private val _selection = MutableStateFlow<MapSelection?>(null)
    val selection: StateFlow<MapSelection?> = _selection.asStateFlow()

    val ghostDetails: StateFlow<GhostDetails?> = combine(_selection, rows, savedPlaces, location, capabilityChecker.capability) { sel, r, ps, loc, cap ->
        val id = (sel as? MapSelection.Ghost)?.objectId ?: return@combine null
        val row = r?.firstOrNull { it.ghost.objectId.value == id } ?: return@combine null
        val fix = loc.fix
        GhostDetails(
            ghost = row.ghost,
            placement = row.placement,
            place = MapQuery.placeAt(row.ghost.coordinate, ps),
            distanceM = fix?.let { GeoMath.distanceMeters(it.coordinate, row.ghost.coordinate) },
            bearingDeg = fix?.let { GeoMath.initialBearingDeg(it.coordinate, row.ghost.coordinate) },
            resolution = fix?.let { resolver.resolve(row.placement, it, cap, engine) },
        )
    }.stateIn(viewModelScope, sharing, null)

    val selectedPlace: StateFlow<SavedLocation?> = combine(_selection, savedPlaces) { sel, ps ->
        (sel as? MapSelection.Place)?.let { s -> ps.firstOrNull { it.id == s.id } }
    }.stateIn(viewModelScope, sharing, null)

    private val _cameraCenter = MutableStateFlow<GeoCoordinate?>(null)

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    @OptIn(FlowPreview::class)
    val searchResults: StateFlow<List<MapSearchResult>> = _query.debounce(150).mapLatest { q ->
        if (q.isBlank()) return@mapLatest emptyList()
        val mapNames = runCatching { names.search(q, 30) }.getOrDefault(emptyList())
        MapSearch.search(
            q, allGhosts.value.orEmpty(), savedPlaces.value, groups.value, collectionList.value, mapNames,
            from = location.value.fix?.coordinate ?: _cameraCenter.value,
        )
    }.stateIn(viewModelScope, sharing, emptyList())

    private val _discoverCenter = MutableStateFlow(DiscoverCenter.ME)
    val discoverCenter: StateFlow<DiscoverCenter> = _discoverCenter.asStateFlow()
    /** Null = any distance. */
    private val _discoverRadius = MutableStateFlow<Double?>(500.0)
    val discoverRadius: StateFlow<Double?> = _discoverRadius.asStateFlow()

    private data class DiscoverInput(val center: GeoCoordinate?, val radius: Double?, val shown: List<MapGhost>, val places: List<SavedLocation>)

    /** Nearby ghosts through the geohash index (the same one Explore and AR use), within the map's filters. */
    val nearby: StateFlow<List<NearbyItem>?> = combine(_discoverCenter, _discoverRadius, location, _cameraCenter, _selection) { mode, radius, loc, cam, sel ->
        val center = when (mode) {
            DiscoverCenter.ME -> loc.fix?.coordinate
            DiscoverCenter.MAP_CENTER -> cam
            DiscoverCenter.SELECTION -> when (sel) {
                is MapSelection.Pin -> sel.coordinate
                is MapSelection.Place -> savedPlaces.value.firstOrNull { it.id == sel.id }?.coordinate
                is MapSelection.Ghost -> allGhosts.value?.firstOrNull { it.objectId.value == sel.objectId }?.coordinate
                null -> null
            }
        }
        center to radius
    }.distinctUntilChanged().let { centerFlow ->
        combine(centerFlow, shownGhosts, savedPlaces) { (center, radius), shown, ps -> DiscoverInput(center, radius, shown, ps) }
    }.mapLatest { input ->
        val center = input.center ?: return@mapLatest null
        val shownIds = input.shown.associateBy { it.objectId }
        val within: List<Pair<MapGhost, Double>> = if (input.radius == null) {
            input.shown.map { it to GeoMath.distanceMeters(center, it.coordinate) }
        } else {
            discovery.nearby(center, input.radius, limit = 500).mapNotNull { c -> shownIds[c.placement.objectId]?.let { it to c.distanceM } }
        }
        within.sortedBy { it.second }.map { (g, d) -> NearbyItem(g, d, GeoMath.initialBearingDeg(center, g.coordinate), MapQuery.placeAt(g.coordinate, input.places)) }
    }.stateIn(viewModelScope, sharing, null)

    val network: StateFlow<NetworkHealth> = tileService.network
    val offlineRegions: StateFlow<List<OfflineRegion>> = regions.observeRegions().stateIn(viewModelScope, sharing, emptyList())
    val regionProgress: StateFlow<Map<String, RegionProgress>> = regions.progress

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private val _cameraRequests = MutableSharedFlow<CameraRequest>(extraBufferCapacity = 4)
    val cameraRequests: SharedFlow<CameraRequest> = _cameraRequests.asSharedFlow()

    /** Visible tiles stored on this device / all visible tiles, for the honest "offline" chip. */
    private val _coverage = MutableStateFlow<Pair<Int, Int>?>(null)
    val coverage: StateFlow<Pair<Int, Int>?> = _coverage.asStateFlow()

    init {
        viewModelScope.launch {
            visitTracker.events.collect { e ->
                _message.value = when (e) {
                    is VisitEvent.Arrived -> if (e.visitNumber > 1) "Back at ${e.location.label}: your ${PlacePresentation.ordinal(e.visitNumber)} visit" else "Arrived at ${e.location.label}"
                    is VisitEvent.Left -> null
                }
            }
        }
        viewModelScope.launch {
            focusBus.pending.filterNotNull().collect { focus ->
                focusBus.pending.value = null
                when (focus) {
                    is MapFocus.Ghost -> {
                        _selection.value = MapSelection.Ghost(focus.objectId)
                        val g = allGhosts.filterNotNull().first().firstOrNull { it.objectId.value == focus.objectId }
                        if (g != null) _cameraRequests.emit(CameraRequest(g.coordinate, zoom = 17.5)) else _message.value = "This ghost has no place on the map"
                    }
                    is MapFocus.Place -> {
                        _selection.value = MapSelection.Place(focus.id)
                        val p = (places.get(focus.id) as? AppResult.Ok)?.value ?: return@collect
                        _cameraRequests.emit(CameraRequest(p.coordinate, zoom = 16.5))
                    }
                    is MapFocus.Area -> {
                        _selection.value = null
                        _cameraRequests.emit(CameraRequest(bounds = focus.bounds))
                    }
                    is MapFocus.Coordinate -> {
                        _selection.value = MapSelection.Pin(focus.coordinate)
                        _cameraRequests.emit(CameraRequest(focus.coordinate, zoom = 16.5))
                    }
                }
            }
        }
    }

    fun select(s: MapSelection?) { _selection.value = s }
    fun setFilter(f: MapFilter) { _filter.value = f }
    fun clearFilters() { _filter.value = MapFilter() }
    fun setQuery(q: String) { _query.value = q }
    fun setDiscoverCenter(c: DiscoverCenter) { _discoverCenter.value = c }
    fun setDiscoverRadius(r: Double?) { _discoverRadius.value = r }
    fun clearMessage() { _message.value = null }
    fun showMessage(text: String) { _message.value = text }

    fun toggleType(t: com.ghostnotes.shared.domain.model.GhostObjectType) = _filter.value.let { f -> setFilter(f.copy(types = f.types.toggle(t))) }
    fun toggleArStatus(s: ArStatusFilter) = _filter.value.let { f -> setFilter(f.copy(arStatus = f.arStatus.toggle(s))) }

    /** The camera stopped moving: remember it (the map reopens there) and use it for "near the map centre". */
    fun onCameraSettled(center: GeoCoordinate, zoom: Double) {
        _cameraCenter.value = center
        viewModelScope.launch {
            settingsRepository.update { it.copy(mapLastLatitude = center.latitude, mapLastLongitude = center.longitude, mapLastZoom = zoom) }
        }
    }

    fun checkCoverage(keys: List<TileKey>) = viewModelScope.launch {
        if (keys.isEmpty()) { _coverage.value = null; return@launch }
        val stored = runCatching { tileService.storedSizes(keys).size }.getOrNull() ?: return@launch
        _coverage.value = stored to keys.size
    }

    fun setOnlineTiles(on: Boolean) = viewModelScope.launch {
        settingsRepository.update { it.copy(mapOnlineTiles = on, mapTilesDecided = true) }
    }

    fun toggleLayer(layer: MapLayer) = viewModelScope.launch {
        settingsRepository.update { s -> s.copy(mapLayers = if (layer in s.mapLayers) s.mapLayers - layer else s.mapLayers + layer) }
    }

    fun requestLocation() = viewModelScope.launch { permissions.request(AppPermission.LOCATION) }
    fun openSettings() = permissions.openAppSettings()

    fun centerOnMe() = viewModelScope.launch {
        val fix = location.value.fix
        if (fix == null) {
            _message.value = if (location.value.availability == com.ghostnotes.shared.platform.LocationAvailability.AVAILABLE) "Waiting for a GPS fix…" else "Location is not available"
            if (location.value.availability == com.ghostnotes.shared.platform.LocationAvailability.PERMISSION_MISSING) permissions.request(AppPermission.LOCATION)
            return@launch
        }
        _cameraRequests.emit(CameraRequest(fix.coordinate, zoom = 16.5))
    }

    fun showAll() = viewModelScope.launch {
        val pts = shownGhosts.value.map { it.coordinate } + shownPlaces.value.map { it.coordinate }
        val b = GeoBounds.around(pts) ?: run { _message.value = "Nothing to show yet"; return@launch }
        _cameraRequests.emit(CameraRequest(bounds = b))
    }

    fun goTo(result: MapSearchResult) = viewModelScope.launch {
        when (result) {
            is MapSearchResult.Ghost -> _selection.value = MapSelection.Ghost(result.ghost.objectId.value)
            is MapSearchResult.Place -> _selection.value = MapSelection.Place(result.place.id)
            is MapSearchResult.MapName, is MapSearchResult.Coordinate -> _selection.value = result.coordinate?.let { MapSelection.Pin(it) }
            is MapSearchResult.Group -> { _filter.value = MapFilter(groups = setOf(result.group.id)); _selection.value = null }
            is MapSearchResult.Collection -> { _filter.value = MapFilter(collections = setOf(result.collection.id)); _selection.value = null }
        }
        _query.value = ""
        val bounds = when (result) {
            is MapSearchResult.Group -> GeoBounds.around(result.places.map { it.coordinate })
            is MapSearchResult.Collection -> GeoBounds.around(result.ghosts.map { it.coordinate })
            else -> null
        }
        when {
            bounds != null -> _cameraRequests.emit(CameraRequest(bounds = bounds))
            result.coordinate != null -> _cameraRequests.emit(CameraRequest(result.coordinate, zoom = 17.0))
            else -> _message.value = "Nothing in “${result.title}” has a place yet"
        }
    }

    /** Corrects a ghost's GPS position to where the user put it on the map. AR data is kept. */
    fun correctPosition(objectId: String, coordinate: GeoCoordinate, accuracyM: Double) = viewModelScope.launch {
        _message.value = when (val r = composer.adjustGeoPosition(GhostId(objectId), coordinate, accuracyM)) {
            is AppResult.Ok -> "Position corrected (± ${accuracyM.roundToInt()} m). Its AR placement was kept."
            is AppResult.Err -> r.error.message
        }
    }

    fun openDirections(coordinate: GeoCoordinate, label: String) {
        (navigator.openDirections(coordinate, label) as? AppResult.Err)?.let { _message.value = it.error.message }
    }

    suspend fun estimate(bounds: GeoBounds, minZoom: Int): RegionEstimate = regions.estimate(bounds, minZoom)

    fun download(name: String, bounds: GeoBounds, minZoom: Int, onStarted: () -> Unit) = viewModelScope.launch {
        when (val r = regions.start(name, bounds, minZoom)) {
            is AppResult.Ok -> { _message.value = "Downloading “${r.value.name}” (${r.value.tileCount} tiles)"; onStarted() }
            is AppResult.Err -> _message.value = r.error.message
        }
    }

    private fun <T> Set<T>.toggle(v: T): Set<T> = if (v in this) this - v else this + v
}
