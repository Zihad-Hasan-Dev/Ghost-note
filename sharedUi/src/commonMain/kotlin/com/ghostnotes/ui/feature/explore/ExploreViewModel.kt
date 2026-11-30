package com.ghostnotes.ui.feature.explore

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.spatial.DeviceHeading
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.domain.spatial.ar.ExploreGhost
import com.ghostnotes.shared.domain.spatial.ar.ExplorePrefs
import com.ghostnotes.shared.domain.spatial.ar.ExplorationModel
import com.ghostnotes.shared.domain.spatial.ar.Presence
import com.ghostnotes.shared.domain.spatial.ar.RadarBlip
import com.ghostnotes.shared.platform.HeadingProvider
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.MutableStateFlow
import com.ghostnotes.shared.domain.spatial.GeoMath
import kotlin.math.roundToInt
import com.ghostnotes.shared.domain.repository.GhostObjectRepository
import com.ghostnotes.shared.domain.repository.PlacementRepository
import com.ghostnotes.shared.domain.repository.SettingsRepository
import com.ghostnotes.shared.domain.settings.AppSettings
import com.ghostnotes.shared.domain.spatial.DiscoveryEngine
import com.ghostnotes.shared.domain.spatial.PlacementResolution
import com.ghostnotes.shared.domain.spatial.PlacementResolver
import com.ghostnotes.shared.domain.spatial.SpatialCapability
import com.ghostnotes.shared.domain.spatial.SpatialCapabilityChecker
import com.ghostnotes.shared.domain.spatial.SpatialTrackingEngine
import com.ghostnotes.shared.platform.AppPermission
import com.ghostnotes.shared.platform.LocationProvider
import com.ghostnotes.shared.platform.PermissionController
import com.ghostnotes.shared.platform.PermissionStatus
import com.ghostnotes.ui.common.LocationUiState
import com.ghostnotes.ui.common.observeLocation
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class NearbyGhost(
    val objectId: GhostId,
    val title: String,
    val distanceM: Double,
    val bearingDeg: Double,
    val resolution: PlacementResolution,
    val type: GhostObjectType = GhostObjectType.UNKNOWN,
    /** Combined GPS uncertainty of the stored and the current fix, in metres. */
    val uncertaintyM: Double = 0.0,
    /** True when it was placed in AR (it can be looked for in the camera view). */
    val placedInAr: Boolean = false,
)

sealed interface NearbyState {
    data object WaitingForLocation : NearbyState
    data class Ready(val radiusM: Int, val items: List<NearbyGhost>) : NearbyState
}

class ExploreViewModel(
    private val capabilityChecker: SpatialCapabilityChecker,
    private val permissions: PermissionController,
    locationProvider: LocationProvider,
    private val discovery: DiscoveryEngine,
    private val resolver: PlacementResolver,
    private val engine: SpatialTrackingEngine,
    private val settingsRepository: SettingsRepository,
    placements: PlacementRepository,
    objects: GhostObjectRepository,
    private val headingProvider: HeadingProvider,
    /** Phase 7: memories, locked collections and visibility rules. */
    private val library: com.ghostnotes.shared.domain.library.LibraryRepository? = null,
    private val moments: com.ghostnotes.shared.domain.special.MomentRepository? = null,
    private val locks: com.ghostnotes.shared.domain.special.CollectionLockService? = null,
    private val savedPlaces: com.ghostnotes.shared.domain.places.SavedLocationRepository? = null,
) : ViewModel() {
    private val sharing = SharingStarted.WhileSubscribed(5_000)

    val capability: StateFlow<SpatialCapability> = capabilityChecker.capability

    val settings: StateFlow<AppSettings> = settingsRepository.settings

    val cameraPermission: StateFlow<PermissionStatus> = permissions.changes
        .onStart { emit(Unit) }
        .map { permissions.status(AppPermission.CAMERA) }
        .stateIn(viewModelScope, sharing, permissions.status(AppPermission.CAMERA))

    val location: StateFlow<LocationUiState> =
        observeLocation(permissions, locationProvider).stateIn(viewModelScope, sharing, LocationUiState.Initial)

    private val minute = kotlinx.coroutines.flow.flow { while (true) { emit(Unit); kotlinx.coroutines.delay(30_000) } }
    private val hiddenMembers = (locks?.hiddenMembers ?: flowOf(emptySet())).stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    val nearby: StateFlow<NearbyState> = combine(
        combine(location, minute) { l, _ -> l },
        settingsRepository.settings,
        placements.observeAll(), // re-run when placements change
        combine(objects.observeActive(), hiddenMembers) { o, h -> o.filter { it.id !in h } },
        capabilityChecker.capability,
    ) { loc, settings, _, activeObjects, capability ->
        val fix = loc.fix ?: return@combine NearbyState.WaitingForLocation
        val nowMs = kotlin.time.Clock.System.now().toEpochMilliseconds()
        val zone = kotlinx.datetime.TimeZone.currentSystemDefault()
        val byId = activeObjects.associateBy { it.id }
        val candidates = discovery.nearby(fix.coordinate, settings.discoveryRadiusM.toDouble())
        NearbyState.Ready(
            radiusM = settings.discoveryRadiusM,
            items = candidates.mapNotNull { c ->
                val obj = byId[c.placement.objectId] ?: return@mapNotNull null
                // Phase 7: hidden, not now, too far or expired ghosts are not "nearby".
                val unc = fix.horizontalAccuracyM + c.placement.geo.horizontalAccuracyM
                if (com.ghostnotes.shared.domain.spatial.ar.VisibilityRules.worldBlock(obj, nowMs, zone, c.distanceM, unc) != null) return@mapNotNull null
                NearbyGhost(
                    objectId = c.placement.objectId,
                    title = com.ghostnotes.shared.domain.special.Concealments.displayTitle(obj),
                    distanceM = c.distanceM,
                    bearingDeg = c.bearingDeg,
                    resolution = resolver.resolve(c.placement, fix, capability, engine),
                    type = obj.type,
                    uncertaintyM = fix.horizontalAccuracyM + c.placement.geo.horizontalAccuracyM,
                    placedInAr = c.placement.hasSpatialData,
                )
            },
        )
    }.stateIn(viewModelScope, sharing, NearbyState.WaitingForLocation)

    /** Today's memories (Phase 7): capsules opening, special dates, reminders, on this day. */
    val today: StateFlow<List<com.ghostnotes.shared.domain.special.MemoryItem>> =
        if (library == null || moments == null) MutableStateFlow(emptyList()) else combine(library.observeAllObjects(), moments.observeAll(), hiddenMembers, minute) { o, m, h, _ ->
            com.ghostnotes.shared.domain.special.Memories.timeline(o, m, kotlin.time.Clock.System.now().toEpochMilliseconds(), kotlinx.datetime.TimeZone.currentSystemDefault(), h).today
        }.stateIn(viewModelScope, sharing, emptyList())

    /**
     * Memories for where you are (Phase 7, only while the app is open): place memories of a saved place you
     * are inside, and visits planned for today whose spot is within [HERE_RADIUS_M].
     */
    val here: StateFlow<List<HereMemory>> =
        if (library == null || moments == null || savedPlaces == null) MutableStateFlow(emptyList()) else combine(
            location, moments.observeAll(), savedPlaces.observeAll(), placements.observeAll(), combine(library.observeAllObjects(), hiddenMembers) { o, h -> o.filter { !it.isTrashed && it.id !in h } },
        ) { loc, ms, ps, pls, os ->
            val fix = loc.fix ?: return@combine emptyList()
            val zone = kotlinx.datetime.TimeZone.currentSystemDefault()
            val today = com.ghostnotes.shared.domain.special.TimeMath.localDate(kotlin.time.Clock.System.now().toEpochMilliseconds(), zone)
            val byId = os.associateBy { it.id }
            val placeById = ps.associateBy { it.id }
            val spotOf = pls.groupBy { it.objectId }.mapValues { (_, v) -> v.minBy { it.createdAt }.geo.coordinate }
            ms.mapNotNull { m ->
                val o = byId[m.objectId] ?: return@mapNotNull null
                when (m.kind) {
                    com.ghostnotes.shared.domain.special.MomentKind.PLACE -> m.placeId?.let(placeById::get)?.takeIf { it.contains(fix.coordinate) }?.let { HereMemory(m, o.id, com.ghostnotes.shared.domain.special.Concealments.displayTitle(o), it.label) }
                    com.ghostnotes.shared.domain.special.MomentKind.PLANNED_VISIT -> {
                        if (m.doneAt != null || !com.ghostnotes.shared.domain.special.MomentTime.fallsOn(m, today)) return@mapNotNull null
                        val place = m.placeId?.let(placeById::get)
                        val target = place?.coordinate ?: spotOf[o.id] ?: return@mapNotNull null
                        val inside = place?.contains(fix.coordinate) == true || GeoMath.distanceMeters(fix.coordinate, target) <= HERE_RADIUS_M + fix.horizontalAccuracyM
                        if (inside) HereMemory(m, o.id, com.ghostnotes.shared.domain.special.Concealments.displayTitle(o), place?.label ?: "its spot") else null
                    }
                    else -> null
                }
            }
        }.stateIn(viewModelScope, sharing, emptyList())

    fun markVisited(m: com.ghostnotes.shared.domain.special.GhostMoment) = viewModelScope.launch { moments?.setDone(m.id, true) }

    /** The compass, so the radar can show which way each ghost is. */
    val heading: StateFlow<DeviceHeading?> = location
        .map { l -> l.fix?.coordinate?.let { GeoCoordinate(it.latitude.roundToInt().toDouble(), it.longitude.roundToInt().toDouble()) } }
        .distinctUntilChanged()
        .flatMapLatest { near -> if (headingProvider.isAvailable()) headingProvider.headings(near).catch { } else flowOf(null) }
        .stateIn(viewModelScope, sharing, null)
    val compassAvailable: Boolean get() = headingProvider.isAvailable()

    /**
     * Radar blips from GPS and the compass. Outside the AR view nothing is exact: every direction here
     * is approximate, and drawn with its uncertainty.
     */
    val radar: StateFlow<List<RadarBlip>> = combine(nearby, heading) { n, h ->
        if (n !is NearbyState.Ready) return@combine emptyList()
        val ghosts = n.items.map { g ->
            ExploreGhost(
                id = g.objectId.value,
                title = g.title,
                type = g.type,
                presence = when {
                    !g.placedInAr -> Presence.NOT_PLACED
                    g.resolution is PlacementResolution.NeedsUserAssist -> Presence.NEEDS_HELP
                    else -> Presence.APPROXIMATE
                },
                node = null,
                gpsDistanceM = g.distanceM,
                gpsBearingDeg = g.bearingDeg,
                gpsUncertaintyM = g.uncertaintyM,
            )
        }
        ExplorationModel.overlay(null, emptyMap(), ghosts, h, ExplorePrefs()).radar
    }.stateIn(viewModelScope, sharing, emptyList())

    fun requestCamera() = viewModelScope.launch { permissions.request(AppPermission.CAMERA) }
    fun requestLocation() = viewModelScope.launch { permissions.request(AppPermission.LOCATION) }
    fun openSettings() = permissions.openAppSettings()
    fun recheckAr() = viewModelScope.launch { capabilityChecker.refresh() }

    fun dismissWelcome() = viewModelScope.launch { settingsRepository.update { it.copy(onboardingCompleted = true) } }
}

/** A memory that belongs to where you are right now. */
data class HereMemory(val moment: com.ghostnotes.shared.domain.special.GhostMoment, val objectId: GhostId, val ghostTitle: String, val placeLabel: String)

const val HERE_RADIUS_M = 150.0
