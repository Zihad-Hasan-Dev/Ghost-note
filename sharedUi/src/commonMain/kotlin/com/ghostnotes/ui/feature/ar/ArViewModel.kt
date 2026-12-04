package com.ghostnotes.ui.feature.ar

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import com.ghostnotes.shared.core.AppClock
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.core.IdGenerator
import com.ghostnotes.shared.domain.model.Audio
import com.ghostnotes.shared.domain.model.Drawing
import com.ghostnotes.shared.domain.model.GhostContent
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.model.Handwriting
import com.ghostnotes.shared.domain.model.Photo
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.model.Model3D
import com.ghostnotes.shared.domain.repository.ArPlacementDraft
import com.ghostnotes.shared.domain.repository.GhostObjectRepository
import com.ghostnotes.shared.domain.repository.MediaRepository
import com.ghostnotes.shared.domain.repository.PlacementRepository
import com.ghostnotes.shared.domain.repository.PoseUpdate
import com.ghostnotes.shared.domain.repository.ReferenceDraft
import com.ghostnotes.shared.domain.repository.SettingsRepository
import com.ghostnotes.shared.domain.repository.SpatialPlacementService
import com.ghostnotes.shared.domain.settings.AppSettings
import com.ghostnotes.shared.domain.spatial.AnchorPersistence
import com.ghostnotes.shared.domain.spatial.DeviceHeading
import com.ghostnotes.shared.domain.spatial.DiscoveryEngine
import com.ghostnotes.shared.domain.spatial.GeoFix
import com.ghostnotes.shared.domain.spatial.GeoMath
import com.ghostnotes.shared.domain.spatial.HitKind
import com.ghostnotes.shared.domain.spatial.MountStyle
import com.ghostnotes.shared.domain.spatial.Placement
import com.ghostnotes.shared.domain.spatial.PlacementConfidence
import com.ghostnotes.shared.domain.spatial.Pose
import com.ghostnotes.shared.domain.spatial.Quaternions
import com.ghostnotes.shared.domain.spatial.SpatialAnchorRef
import com.ghostnotes.shared.domain.spatial.SpatialCapability
import com.ghostnotes.shared.domain.spatial.SpatialCapabilityChecker
import com.ghostnotes.shared.domain.spatial.SpatialTransform
import com.ghostnotes.shared.domain.spatial.SurfaceKind
import com.ghostnotes.shared.domain.spatial.TrackingQuality
import com.ghostnotes.shared.domain.spatial.TrackingSnapshot
import com.ghostnotes.shared.domain.spatial.VisualReference
import com.ghostnotes.shared.domain.spatial.ar.ArCameraCapabilities
import com.ghostnotes.shared.domain.spatial.ar.ArCameraControls
import com.ghostnotes.shared.domain.spatial.ar.ArDisplayOptions
import com.ghostnotes.shared.domain.spatial.ar.AudioVisual
import com.ghostnotes.shared.domain.spatial.ar.CardBacking
import com.ghostnotes.shared.domain.spatial.ar.ExploreGhost
import com.ghostnotes.shared.domain.spatial.ar.ExplorePrefs
import com.ghostnotes.shared.domain.spatial.ar.HiddenReason
import com.ghostnotes.shared.domain.spatial.ar.LockMethod
import com.ghostnotes.shared.domain.spatial.ar.NodeMotion
import com.ghostnotes.shared.domain.spatial.ar.Presence
import com.ghostnotes.shared.domain.spatial.ar.PresenceRules
import com.ghostnotes.shared.domain.spatial.ar.VisibilityRules
import com.ghostnotes.shared.domain.spatial.ar.removesFromWorld
import com.ghostnotes.shared.domain.spatial.ar.ArEngine
import com.ghostnotes.shared.domain.spatial.ar.ArFrameInfo
import com.ghostnotes.shared.domain.spatial.ar.ArHit
import com.ghostnotes.shared.domain.spatial.ar.ArNode
import com.ghostnotes.shared.domain.spatial.ar.ArSessionCoordinator
import com.ghostnotes.shared.domain.spatial.ar.ArSessionStatus
import com.ghostnotes.shared.domain.spatial.ar.ArTexture
import com.ghostnotes.shared.domain.spatial.ar.ArVisual
import com.ghostnotes.shared.domain.spatial.ar.ConfidenceModel
import com.ghostnotes.shared.domain.spatial.ar.LiveStatus
import com.ghostnotes.shared.domain.spatial.ar.PlacementGeometry
import com.ghostnotes.shared.domain.spatial.ar.ReferencePatch
import com.ghostnotes.shared.domain.spatial.ar.RenderMeshes
import com.ghostnotes.shared.domain.spatial.ar.ScenePicker
import com.ghostnotes.shared.domain.spatial.ar.SpatialEdit
import com.ghostnotes.shared.domain.spatial.ar.WorldMappingStatus
import com.ghostnotes.shared.domain.spatial.compose
import com.ghostnotes.shared.domain.spatial.distanceTo
import com.ghostnotes.shared.domain.spatial.inverse
import com.ghostnotes.shared.domain.spatial.relative
import com.ghostnotes.shared.domain.spatial.yAxis
import com.ghostnotes.shared.platform.AppPermission
import com.ghostnotes.shared.platform.AudioPlayerFactory
import com.ghostnotes.shared.platform.FileExporter
import com.ghostnotes.shared.platform.HeadingProvider
import com.ghostnotes.shared.platform.PlayerStatus
import com.ghostnotes.shared.domain.creative.Waveform
import com.ghostnotes.shared.platform.LocationAvailability
import com.ghostnotes.shared.platform.LocationProvider
import com.ghostnotes.shared.platform.PermissionController
import com.ghostnotes.shared.platform.PermissionStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.seconds

/** A saved placement near the user, with what the live session knows about it. */
data class NearbyGhost(
    val placement: Placement,
    val obj: GhostObject,
    /** Null when the current GPS position is unknown. */
    val distanceM: Double?,
    val bearingDeg: Double?,
    val status: LiveStatus,
    /** How it can be shown right now (step 4 of discovery). */
    val presence: Presence = Presence.NOT_PLACED,
    /** Why it is not shown in the camera view, or null when it is visible (step 2). */
    val hidden: HiddenReason? = null,
    /** Combined GPS uncertainty (stored fix + current fix), in metres. */
    val uncertaintyM: Double = 0.0,
) {
    val visible: Boolean get() = hidden == null
}

/** A ghost the session has just found again ("Found “Bench note”"). */
data class FoundEvent(val placementId: String, val title: String, val method: LockMethod, val atMillis: Long)

sealed interface ArMode {
    data object Browse : ArMode
    /** Choosing where to put [objectId]. [replacing] is true when re-placing one that needs help. */
    data class Placing(val objectId: GhostId, val replacing: Boolean, val mount: MountStyle? = null) : ArMode
}

/** A card texture rendered from the object's 2D look, with its size in points (1 pt = 1 mm in AR). */
class BakedTexture(val texture: ArTexture, val widthPt: Float, val heightPt: Float)

data class ArMessage(val text: String, val isError: Boolean = false)

/** An in-progress move/rotate/resize, applied to the drawn node before it is saved. */
private data class LiveEdit(val placementId: String, val world: Pose, val scale: Float, val hit: ArHit?, val moved: Boolean)

class ArViewModel(
    private val placeObjectId: String,
    val focusObjectId: String,
    val engine: ArEngine,
    private val coordinator: ArSessionCoordinator,
    private val service: SpatialPlacementService,
    private val placements: PlacementRepository,
    private val objects: GhostObjectRepository,
    private val location: LocationProvider,
    private val permissions: PermissionController,
    private val capabilityChecker: SpatialCapabilityChecker,
    private val settingsRepository: SettingsRepository,
    private val ids: IdGenerator,
    private val discovery: DiscoveryEngine,
    private val headingProvider: HeadingProvider,
    private val media: MediaRepository,
    playerFactory: AudioPlayerFactory,
    private val exporter: FileExporter,
    private val clock: AppClock,
    /** Phase 7: members of locked collections are not shown; unlocked protected ghosts are shown decrypted. */
    private val locks: com.ghostnotes.shared.domain.special.CollectionLockService? = null,
    private val protection: com.ghostnotes.shared.domain.special.ProtectionService? = null,
    /** Phase 8: a ghost found here completes "find it in AR" stops of a trail being played; fixes unlock stops. */
    private val trailPlay: com.ghostnotes.shared.domain.trails.TrailPlayService? = null,
    /** Phase 8: imported 3D models (parsed, textures baked to colours) for solid AR objects. */
    private val models: com.ghostnotes.ui.media.ModelLoader? = null,
    /** Phase 10: battery saver turns AR animations off (tracking and rendering continue). */
    private val power: com.ghostnotes.shared.core.PowerMonitor? = null,
) : ViewModel() {
    private val log = Logger.withTag("ArScreen")
    private val sharing = SharingStarted.WhileSubscribed(5_000)

    val status: StateFlow<ArSessionStatus> = engine.status
    val frame: StateFlow<ArFrameInfo> = engine.frame
    val capability: StateFlow<SpatialCapability> = capabilityChecker.capability
    val settings: StateFlow<AppSettings> = settingsRepository.settings
    val prefs: StateFlow<ExplorePrefs> = settings.map { ExplorePrefs.from(it) }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, ExplorePrefs.from(settings.value))
    val cameraCapabilities: StateFlow<ArCameraCapabilities> = engine.cameraCapabilities

    val cameraPermission: StateFlow<PermissionStatus> = permissions.changes
        .onStart { emit(Unit) }
        .map { permissions.status(AppPermission.CAMERA) }
        .stateIn(viewModelScope, sharing, permissions.status(AppPermission.CAMERA))

    val locationPermission: StateFlow<PermissionStatus> = permissions.changes
        .onStart { emit(Unit) }
        .map { permissions.status(AppPermission.LOCATION) }
        .stateIn(viewModelScope, sharing, permissions.status(AppPermission.LOCATION))

    /** The latest GPS fix: discovery of nearby placements, and the geographic half of a new placement. */
    val fix: StateFlow<GeoFix?> = locationPermission
        .map { it.isGranted && location.availability() == LocationAvailability.AVAILABLE }
        .distinctUntilChanged()
        .flatMapLatest { ok -> if (ok) location.updates(3_000).catch { log.w(it) { "Location updates failed" } } else flowOf(null) }
        .onEach { f -> if (f != null) trailPlay?.onFix(f) }
        .stateIn(viewModelScope, sharing, null)

    /**
     * The compass, for the direction of ghosts whose exact spot is not known. Restarted only when the
     * position moves by about a degree (the magnetic declination barely changes within that).
     */
    val heading: StateFlow<DeviceHeading?> = fix
        .map { f -> f?.coordinate?.let { com.ghostnotes.shared.domain.spatial.GeoCoordinate(it.latitude.roundToInt().toDouble(), it.longitude.roundToInt().toDouble()) } }
        .distinctUntilChanged()
        .flatMapLatest { near -> if (headingProvider.isAvailable()) headingProvider.headings(near).catch { log.w(it) { "Compass failed" } } else flowOf(null) }
        .stateIn(viewModelScope, sharing, null)
    val compassAvailable: Boolean get() = headingProvider.isAvailable()

    private val _mode = MutableStateFlow<ArMode>(ArMode.Browse)
    val mode: StateFlow<ArMode> = _mode.asStateFlow()
    private val _preview = MutableStateFlow<ArHit?>(null)
    val preview: StateFlow<ArHit?> = _preview.asStateFlow()
    private val _selected = MutableStateFlow<String?>(null)
    val selected: StateFlow<String?> = _selected.asStateFlow()
    private val _adjusting = MutableStateFlow(false)
    val adjusting: StateFlow<Boolean> = _adjusting.asStateFlow()
    private val _busy = MutableStateFlow<String?>(null)
    val busy: StateFlow<String?> = _busy.asStateFlow()
    private val _message = MutableStateFlow<ArMessage?>(null)
    val message: StateFlow<ArMessage?> = _message.asStateFlow()
    private val _textures = MutableStateFlow<Map<String, BakedTexture>>(emptyMap())
    /** Phase 8: GPU meshes of imported models, by [com.ghostnotes.shared.domain.model3d.ModelMeshes.key]. */
    private val _meshes = MutableStateFlow<Map<String, com.ghostnotes.shared.domain.spatial.ar.RenderMesh>>(emptyMap())
    private val meshRequests = HashSet<String>()
    private val live = MutableStateFlow<LiveEdit?>(null)
    private val _found = MutableStateFlow<FoundEvent?>(null)
    /** The latest ghost found again in this session; the screen shows it briefly. */
    val found: StateFlow<FoundEvent?> = _found.asStateFlow()
    private val announced = HashSet<String>()
    private val _controls = MutableStateFlow(ArCameraControls())
    val controls: StateFlow<ArCameraControls> = _controls.asStateFlow()
    private val _scene = MutableStateFlow<List<ArNode>>(emptyList())
    /** Phase 8: plays an audio ghost's edited timeline (clips, cuts, fades, speed, loop). */
    private val player = com.ghostnotes.shared.platform.ProgramPlayer(playerFactory, viewModelScope) { assetId ->
        (media.get(assetId) as? AppResult.Ok)?.value?.let { media.absolutePath(it) }
    }
    val playerState = player.state
    private val _playingObject = MutableStateFlow<GhostId?>(null)
    val playingObject: StateFlow<GhostId?> = _playingObject.asStateFlow()
    private var viewportW = 0
    private var viewportH = 0

    private val ticker = flow { while (true) { emit(Unit); delay(1_000) } }

    /**
     * The ghosts as AR may show them: unlocked protected ones decrypted (in memory), and a secret ghost's
     * title replaced when the user chose to hide it. Everything else is covered by the rendered card.
     */
    val activeObjects: StateFlow<List<GhostObject>> = combine(
        objects.observeActive(),
        protection?.session?.unlockedIds ?: kotlinx.coroutines.flow.flowOf(emptySet()),
    ) { os, _ ->
        os.map { o -> (protection?.reveal(o) ?: o).let { r -> r.copy(title = com.ghostnotes.shared.domain.special.Concealments.displayTitle(r)) } }
    }.stateIn(viewModelScope, sharing, emptyList())
    private val lockedMembers: StateFlow<Set<GhostId>> = (locks?.hiddenMembers ?: kotlinx.coroutines.flow.flowOf(emptySet()))
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    /** True once the object being placed can be drawn (its texture is rendered, or it is a 3D model). */
    val placingReady: StateFlow<Boolean> = combine(_mode, activeObjects, _textures) { m, all, _ ->
        val id = (m as? ArMode.Placing)?.objectId ?: return@combine false
        all.firstOrNull { it.id == id }?.let { visualFor(it) } != null
    }.stateIn(viewModelScope, sharing, false)

    /**
     * Step 1 of discovery: the geographic index. Placements in the geohash cells around the GPS fix
     * (re-queried when placements change), never a scan of everything.
     */
    private val indexed = combine(fix, placements.observeAll(), prefs.map { it.discoveryRadiusM }.distinctUntilChanged()) { f, all, r -> Triple(f, all, r) }
        .mapLatest { (f, all, r) ->
            val found = if (f == null) emptyList() else discovery.nearby(f.coordinate, max(r, AR_RANGE_M) + f.horizontalAccuracyM).map { it.placement }
            found to all
        }

    /**
     * Nearby ghosts with what the session knows about them: found through the index, plus any locked
     * in this session (they are right here even when GPS is unavailable). Each carries its visibility
     * (step 2) and presence (step 4).
     */
    val nearby: StateFlow<List<NearbyGhost>> = combine(
        combine(fix, indexed, activeObjects, prefs, lockedMembers) { f, idx, os, pr, lm -> listOf(f, idx, os, pr, lm) },
        coordinator.locks,
        coordinator.searchVersion,
        frame.map { it.tracking }.distinctUntilChanged(),
        ticker,
    ) { args, locks, _, tracking, _ ->
        val f = args[0] as GeoFix?
        @Suppress("UNCHECKED_CAST") val (found, all) = args[1] as Pair<List<Placement>, List<Placement>>
        @Suppress("UNCHECKED_CAST") val os = args[2] as List<GhostObject>
        val pr = args[3] as ExplorePrefs
        @Suppress("UNCHECKED_CAST") val inLocked = args[4] as Set<GhostId>
        val nowMs = clock.now().toEpochMilliseconds()
        val zone = kotlinx.datetime.TimeZone.currentSystemDefault()
        val byId = os.associateBy { it.id }
        val candidates = LinkedHashMap<String, Placement>()
        found.forEach { candidates[it.id] = it }
        all.filter { it.id in locks }.forEach { candidates[it.id] = it }
        val anchors = engine.snapshot()?.anchors
        candidates.values.mapNotNull { p ->
            val obj = byId[p.objectId] ?: return@mapNotNull null
            val d = f?.let { GeoMath.distanceMeters(it.coordinate, p.geo.coordinate) }
            val b = f?.let { GeoMath.initialBearingDeg(it.coordinate, p.geo.coordinate) }
            val unc = (f?.horizontalAccuracyM ?: 0.0) + p.geo.horizontalAccuracyM
            val hidden = VisibilityRules.check(obj, p, d, unc, p.id in locks, pr, nowMs, zone, obj.id in inLocked)
            // Out of range, in the trash, or not in the world right now (Phase 7 rules): not listed at all.
            if (hidden?.removesFromWorld == true) return@mapNotNull null
            val status = coordinator.liveStatus(p)
            val anchorTracking = (status as? LiveStatus.Locked)?.let { anchors?.get(it.lock.anchorKey)?.tracking }
            NearbyGhost(p, obj, d, b, status, PresenceRules.presence(status, tracking, anchorTracking), hidden, unc)
        }.sortedBy { it.distanceM ?: 0.0 }
    }.stateIn(viewModelScope, sharing, emptyList())

    /** What the per-frame overlay (labels, radar, direction markers) needs about each visible ghost. */
    val exploreGhosts: StateFlow<List<ExploreGhost>> = combine(nearby, _scene, _selected) { near, scene, sel ->
        val nodes = scene.associateBy { it.id }
        near.filter { it.visible }.map { g ->
            ExploreGhost(
                id = g.placement.id,
                title = g.obj.title,
                type = g.obj.type,
                presence = g.presence,
                node = if (g.presence == Presence.EXACT) nodes[g.placement.id] else null,
                gpsDistanceM = g.distanceM,
                gpsBearingDeg = g.bearingDeg,
                gpsUncertaintyM = g.uncertaintyM,
                focused = g.obj.id.value == focusObjectId,
                selected = g.placement.id == sel,
            )
        }
    }.stateIn(viewModelScope, sharing, emptyList())

    /** Objects whose 2D look still has to be rendered into a texture by the screen. */
    val textureRequests: StateFlow<List<GhostObject>> = combine(nearby, _mode, activeObjects, _textures) { near, mode, all, tex ->
        val wanted = LinkedHashMap<String, GhostObject>()
        (mode as? ArMode.Placing)?.let { m -> all.firstOrNull { it.id == m.objectId }?.let { wanted[textureKey(it)] = it } }
        near.filter { it.status is LiveStatus.Locked && it.visible }.forEach { wanted[textureKey(it.obj)] = it.obj }
        wanted.filterKeys { it !in tex }.values.filter { needsTexture(it) }
    }.stateIn(viewModelScope, sharing, emptyList())

    init {
        if (placeObjectId.isNotBlank()) _mode.value = ArMode.Placing(GhostId(placeObjectId), replacing = false)
        // Keep the native scene in sync with what is known.
        viewModelScope.launch {
            combine(listOf<kotlinx.coroutines.flow.Flow<Any?>>(nearby, _mode, _preview, _selected, _textures, live, player.state, _playingObject, _meshes)) { it.size }.collect { buildScene() }
        }
        viewModelScope.launch {
            combine(settings, power?.powerSaving ?: kotlinx.coroutines.flow.flowOf(false)) { it, saving ->
                ArDisplayOptions(
                    it.arShowPlanes, it.arShowFeaturePoints,
                    animate = it.arAnimations && !com.ghostnotes.shared.core.MotionPolicy.reduceMotion(it.reduceMotion, saving),
                    occlusion = it.arOcclusion,
                )
            }.distinctUntilChanged().collect(engine::setDisplayOptions)
        }
        // Step 3: relocalization of the visible ghosts within AR range, whenever that set changes.
        viewModelScope.launch {
            combine(
                nearby.map { list ->
                    list.filter { it.visible && (it.status is LiveStatus.Locked || (it.distanceM != null && it.distanceM - it.uncertaintyM <= AR_RANGE_M)) }.map { it.placement }
                }.distinctUntilChanged(),
                status,
            ) { ps, s -> ps to s }
                .collect { (ps, s) -> if (s is ArSessionStatus.Running) coordinator.prepare(ps) }
        }
        // "Found again": announce each ghost the first time this screen sees it located exactly.
        viewModelScope.launch {
            nearby.collect { list ->
                for (g in list) {
                    val lock = (g.status as? LiveStatus.Locked)?.lock ?: continue
                    if (g.presence != Presence.EXACT || !g.visible || g.placement.id in announced) continue
                    announced += g.placement.id
                    if (lock.method != LockMethod.PLACED_THIS_SESSION) {
                        _found.value = FoundEvent(g.placement.id, g.obj.title, lock.method, clock.now().toEpochMilliseconds())
                        trailPlay?.let { t -> launch { t.onGhostFoundInAr(g.obj.id.value) } }
                    }
                }
                // A ghost lost again (new session) may be announced again when it is found.
                announced.retainAll(list.filter { it.status is LiveStatus.Locked }.map { it.placement.id }.toSet())
            }
        }
        viewModelScope.launch { previewLoop() }
    }

    fun dismissFound() { _found.value = null }

    // ───────────── Permissions and lifecycle ─────────────

    fun requestCamera() = viewModelScope.launch { permissions.request(AppPermission.CAMERA) }
    fun requestLocation() = viewModelScope.launch { permissions.request(AppPermission.LOCATION) }
    fun openSettings() = permissions.openAppSettings()
    fun onViewportSize(w: Int, h: Int) { viewportW = w; viewportH = h }
    fun clearMessage() { _message.value = null }
    fun toggleSetting(transform: (AppSettings) -> AppSettings) = viewModelScope.launch { settingsRepository.update(transform) }

    // ───────────── Textures ─────────────

    /** Changes whenever the drawn look changes, including what covers it (a capsule opening, an unlock). */
    fun textureKey(obj: GhostObject) = "${obj.id.value}@${obj.updatedAt.toEpochMilliseconds()}@${cover(obj)}@${obj.special.hashCode()}"
    private fun cover(obj: GhostObject) = com.ghostnotes.shared.domain.special.Concealments.of(obj, clock.now().toEpochMilliseconds())
    private fun needsTexture(obj: GhostObject) = (obj.content !is Model3D && obj.content !is GhostContent.Unsupported) ||
        cover(obj) != com.ghostnotes.shared.domain.special.Concealment.NONE

    fun onTextureBaked(obj: GhostObject, texture: ArTexture, widthPt: Float, heightPt: Float) {
        _textures.update { it + (textureKey(obj) to BakedTexture(texture, widthPt, heightPt)) }
    }

    private fun visualFor(obj: GhostObject): ArVisual? {
        // A covered ghost (sealed capsule, locked, secret) is drawn as its covered card, never its content.
        if (cover(obj) != com.ghostnotes.shared.domain.special.Concealment.NONE) {
            return _textures.value[textureKey(obj)]?.let { ArVisual.Card(it.texture, it.widthPt * METERS_PER_POINT, it.heightPt * METERS_PER_POINT, backing = CardBacking.NONE, audio = null) }
        }
        return visualForCard(obj, obj.content)
    }

    private fun visualForCard(obj: GhostObject, c: GhostContent): ArVisual? = when (c) {
        is Model3D -> solidMesh(c)?.let { mesh -> ArVisual.Solid(mesh, c.color, c.material, RenderMeshes.extent(c), Quaternions.degToRad(c.yawDeg)) }
        is GhostContent.Unsupported -> null
        else -> _textures.value[textureKey(obj)]?.let {
            ArVisual.Card(
                it.texture, it.widthPt * METERS_PER_POINT, it.heightPt * METERS_PER_POINT,
                backing = when (c) {
                    is Photo -> CardBacking.PHOTO_FRAME
                    is Drawing, is Handwriting -> CardBacking.CANVAS
                    else -> CardBacking.NONE
                },
                audio = (c as? Audio)?.let { a -> audioVisual(obj, a) },
            )
        }
    }

    private fun audioVisual(obj: GhostObject, a: Audio): AudioVisual {
        val levels = com.ghostnotes.shared.domain.creative.AudioPrograms.overview(a, 96)
        val st = player.state.value
        val mine = _playingObject.value == obj.id
        val playing = mine && st.status == PlayerStatus.PLAYING
        val total = com.ghostnotes.shared.domain.creative.AudioPrograms.totalMs(a)
        val progress = if (mine && total > 0) (st.positionMs.toFloat() / total).coerceIn(0f, 1f) else 0f
        return AudioVisual(levels, playing, if (mine) progress else 0f)
    }

    private fun isSolid(obj: GhostObject?) = obj?.content is Model3D

    /**
     * The mesh of a 3D object: a built-in shape at once; an imported model once it has been loaded (it is requested
     * here and appears a moment later; nothing is drawn for it until then).
     */
    private fun solidMesh(c: Model3D): com.ghostnotes.shared.domain.spatial.ar.RenderMesh? {
        val id = c.modelId ?: return com.ghostnotes.shared.domain.model3d.ModelMeshes.primitive(c)
        val key = com.ghostnotes.shared.domain.model3d.ModelMeshes.key(c)
        _meshes.value[key]?.let { return it }
        val loader = models ?: return null
        if (meshRequests.add(key)) viewModelScope.launch {
            when (val r = loader.baked(id)) {
                is AppResult.Ok -> {
                    val mesh = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { com.ghostnotes.shared.domain.model3d.ModelMeshes.imported(c, r.value) }
                    _meshes.update { it + (key to mesh) }
                }
                is AppResult.Err -> { log.w { "3D model $id could not be loaded: ${r.error.message}" }; meshRequests.remove(key) }
            }
        }
        return null
    }

    // ───────────── Scene ─────────────

    private fun buildScene() {
        val nodes = ArrayList<ArNode>()
        val sel = _selected.value
        val edit = live.value
        for (g in nearby.value) {
            val lock = (g.status as? LiveStatus.Locked)?.lock ?: continue
            // Step 4: only ghosts known exactly, with reliable tracking, are drawn at a spot.
            if (!g.visible || g.presence != Presence.EXACT) continue
            val visual = visualFor(g.obj) ?: continue
            val editing = edit?.takeIf { it.placementId == g.placement.id }
            val transform = if (editing != null) lock.transform.copy(pose = editing.world, scale = uniform(editing.scale)) else lock.transform
            nodes += ArNode(
                id = g.placement.id,
                visual = visual,
                anchorKey = if (editing != null) null else lock.anchorKey,
                transform = transform,
                selected = g.placement.id == sel,
                opacity = g.obj.style.opacity,
                glowArgb = g.obj.style.glowColor,
                // Nothing moves on its own while the user is moving it.
                motion = if (editing == null) motionFor(g.obj, transform.mount) else NodeMotion.STILL,
                focused = g.obj.id.value == focusObjectId,
            )
        }
        val mode = _mode.value
        val hit = _preview.value
        if (mode is ArMode.Placing && hit != null) {
            nodes += ArNode("preview:reticle", ArVisual.Reticle(valid = true), null, SpatialTransform(Pose(hit.pose.position, hit.pose.rotation)), castShadow = false)
            val obj = activeObjects.value.firstOrNull { it.id == mode.objectId }
            val camera = engine.snapshot()?.camera?.cameraPose
            val visual = obj?.let { visualFor(it) }
            if (obj != null && visual != null && camera != null) {
                val mount = mode.mount ?: PlacementGeometry.defaultMount(hit.surface, isSolid(obj))
                nodes += ArNode("preview:object", visual, null, SpatialTransform(PlacementGeometry.pivotPose(hit.pose, hit.surface, mount, camera, standOff(visual)), mount = mount), opacity = obj.style.opacity, ghosted = true)
            }
        }
        engine.setScene(nodes)
        _scene.value = nodes
    }

    /** Notes, canvases and photos standing up or floating hover gently; things lying flat or hung on walls stay still. */
    private fun motionFor(obj: GhostObject, mount: MountStyle): NodeMotion = when {
        mount == MountStyle.FLUSH -> NodeMotion.STILL
        obj.content is Model3D -> if (mount == MountStyle.FLOATING) NodeMotion.HOVER else NodeMotion.STILL
        else -> NodeMotion.HOVER
    }

    private fun uniform(s: Float) = com.ghostnotes.shared.domain.spatial.Vector3(s, s, s)

    private fun standOff(visual: ArVisual): Float = when (visual) {
        is ArVisual.Solid -> visual.extentM.z / 2f + 0.01f
        else -> 0.02f
    }

    // ───────────── Placement ─────────────

    fun startPlacing(objectId: GhostId, replacing: Boolean = false) {
        _selected.value = null
        _adjusting.value = false
        _preview.value = null
        _mode.value = ArMode.Placing(objectId, replacing)
    }

    fun cancelPlacing() {
        _mode.value = ArMode.Browse
        _preview.value = null
    }

    fun setPlacingMount(mount: MountStyle) {
        _mode.update { (it as? ArMode.Placing)?.copy(mount = mount) ?: it }
    }

    /** Keeps the placement preview under the centre of the screen. */
    private suspend fun previewLoop() {
        while (viewModelScope.isActive) {
            val m = _mode.value
            if (m is ArMode.Placing && status.value is ArSessionStatus.Running && frame.value.tracking == TrackingQuality.NORMAL && viewportW > 0 && _busy.value == null) {
                _preview.value = engine.hitTest(viewportW / 2f, viewportH / 2f)
            }
            delay(PREVIEW_INTERVAL_MS)
        }
    }

    /** Places the object being placed at the preview, or at a tapped point. */
    fun confirmPlacement(at: ArHit? = null) = viewModelScope.launch {
        val mode = _mode.value as? ArMode.Placing ?: return@launch
        val hit = at ?: _preview.value ?: run { _message.value = ArMessage("Point at a surface first", true); return@launch }
        val obj = activeObjects.value.firstOrNull { it.id == mode.objectId } ?: run { _message.value = ArMessage("This ghost no longer exists", true); return@launch }
        val visual = visualFor(obj) ?: run { _message.value = ArMessage("Still preparing this ghost, try again in a moment", true); return@launch }
        _busy.value = "Placing…"
        try {
            val geo = currentFix() ?: run {
                _message.value = ArMessage("Ghost Notes needs your location to find this spot again later. Turn on location and try again.", true)
                return@launch
            }
            val snap = engine.snapshot() ?: run { _message.value = ArMessage("Tracking was lost. Move slowly and try again.", true); return@launch }
            val mount = mode.mount ?: PlacementGeometry.defaultMount(hit.surface, isSolid(obj))
            val world = PlacementGeometry.pivotPose(hit.pose, hit.surface, mount, snap.camera.cameraPose, standOff(visual))
            val existing = placements.observeForObject(obj.id).first().firstOrNull()
            val pid = existing?.id ?: ids.newId()
            val anchorKey = engine.createAnchor(hit, "ghost:$pid") ?: run { _message.value = ArMessage("AR could not anchor here. Try another spot.", true); return@launch }
            val anchorWorld = engine.snapshot()?.anchors?.get(anchorKey)?.pose ?: hit.pose
            val transform = SpatialTransform(anchorWorld.relative(world), uniform(1f), mount)

            _busy.value = "Remembering this spot…"
            val capture = captureReference(hit, world)
            val info = frame.value
            val tracking = TrackingSnapshot(
                quality = snap.tracking,
                hitKind = hit.kind,
                featurePoints = info.featurePoints,
                horizontalPlanes = info.horizontalPlanes,
                verticalPlanes = info.verticalPlanes,
                depthActive = info.depthActive,
                ambientIntensity = info.light.ambientIntensity.takeIf { info.light.valid },
                distanceToCameraM = hit.distanceM,
            )
            val confidence = ConfidenceModel.forPlacement(snap.tracking, hit.kind, capture.reference?.quality)
            val map = if (engine.supportsSpatialMaps && info.worldMapping in setOf(WorldMappingStatus.MAPPED, WorldMappingStatus.EXTENDING)) engine.saveSpatialMap() else null
            val draft = ArPlacementDraft(
                objectId = obj.id,
                placementId = pid,
                fix = geo,
                anchor = SpatialAnchorRef(engine.platform, AnchorPersistence.SESSION_ONLY, engine.nativeAnchorId(anchorKey), engine.activeSessionId),
                transform = transform,
                surface = hit.surface,
                tracking = tracking,
                confidence = confidence,
                references = listOfNotNull(capture.reference),
                hintPhotoJpeg = capture.hintJpeg,
                userHint = null,
                heightAboveFloorM = null,
                spatialMap = map,
            )
            when (val r = service.save(draft)) {
                is AppResult.Ok -> {
                    coordinator.unlock(pid)
                    coordinator.lockPlaced(pid, anchorKey, transform, confidence, emptyMap())
                    _mode.value = ArMode.Browse
                    _preview.value = null
                    _selected.value = pid
                    _message.value = ArMessage(
                        when {
                            r.value.relocalization.spatialMapAssetId != null -> "Placed. The room map was saved, so it can be found here again."
                            capture.reference != null -> "Placed. The surface was remembered, so it can be recognised here later."
                            else -> "Placed for this session. ${capture.problem ?: "This surface has too little detail to be recognised later."} Add a hint, or use “Remember this spot” on a detailed surface nearby."
                        },
                    )
                }
                is AppResult.Err -> {
                    engine.releaseAnchor(anchorKey)
                    _message.value = ArMessage(r.error.message, true)
                }
            }
        } finally {
            _busy.value = null
        }
    }

    private suspend fun currentFix(): GeoFix? {
        fix.value?.let { return it }
        if (!permissions.status(AppPermission.LOCATION).isGranted) permissions.request(AppPermission.LOCATION)
        return when (val r = location.currentFix(10.seconds)) {
            is AppResult.Ok -> r.value
            is AppResult.Err -> location.lastKnown()
        }
    }

    private class Capture(val reference: ReferenceDraft?, val hintJpeg: ByteArray?, val problem: String?)

    /**
     * Captures the camera image, rectifies the surface around [hit] into a reference patch, checks it
     * (shared heuristics, then the platform's own detector), and computes the object's pose in it.
     */
    private suspend fun captureReference(hit: ArHit, objectWorld: Pose): Capture {
        val frame = engine.captureFrame() ?: return Capture(null, null, "The camera image could not be read.")
        if (hit.kind == HitKind.FEATURE_POINT || hit.kind == HitKind.NONE || hit.surface == SurfaceKind.FREE_SPACE || hit.surface == SurfaceKind.UNKNOWN) {
            return Capture(null, frame.hintJpeg, "This spot is not on a flat surface.")
        }
        val patchPose = ReferencePatch.frameAt(hit.pose.position, hit.pose.yAxis, frame.camera.cameraPose)
        var problem: String? = null
        val base = ReferencePatch.sizeFor(hit.distanceM)
        for (size in listOf(base, base * 0.7f, base * 0.5f).filter { it >= ReferencePatch.MIN_SIZE_M * 0.99f }.ifEmpty { listOf(ReferencePatch.MIN_SIZE_M) }) {
            // ~130k projected samples: keep it off the UI thread.
            val patch = withContext(Dispatchers.Default) { ReferencePatch.rectify(frame, patchPose, size) }
            if (!ReferencePatch.isUsable(patch)) {
                problem = if (patch.coverage < 0.97f) "Part of the surface was outside the camera view." else "This surface is too plain to be recognised later."
                continue
            }
            val png = withContext(Dispatchers.Default) { engine.encodeGrayPng(patch.gray, patch.size) }
            val check = engine.validateReference(png, size)
            if (!check.accepted) { problem = check.message ?: "The surface was not distinctive enough."; continue }
            log.i { "Reference captured: ${size}m, quality ${patch.quality}" }
            return Capture(
                ReferenceDraft(png, size, ReferencePatch.objectInReference(patchPose, objectWorld), hit.surface, patch.quality),
                frame.hintJpeg,
                null,
            )
        }
        return Capture(null, frame.hintJpeg, problem)
    }

    // ───────────── Selection and editing ─────────────

    fun onTap(xPx: Float, yPx: Float) = viewModelScope.launch {
        if (_busy.value != null) return@launch
        if (_mode.value is ArMode.Placing) {
            // Tap-to-place: place exactly where the user tapped.
            val hit = engine.hitTest(xPx, yPx) ?: run { _message.value = ArMessage("No surface found there yet. Move your phone slowly to scan it.", true); return@launch }
            _preview.value = hit
            confirmPlacement(hit)
            return@launch
        }
        val snap = engine.snapshot() ?: return@launch
        val picked = ScenePicker.pick(snap.camera, xPx, yPx, currentNodes(), snap.anchors)
        _selected.value = picked
        if (picked == null) _adjusting.value = false
    }

    /** What can be tapped: exactly what is drawn (previews and reticles are ignored by the picker). */
    private fun currentNodes(): List<ArNode> = _scene.value

    fun select(placementId: String?) {
        if (placementId != _selected.value) stopPlayback()
        _selected.value = placementId
        if (placementId == null) _adjusting.value = false
    }
    fun setAdjusting(on: Boolean) { _adjusting.value = on }

    private fun selectedGhost(): NearbyGhost? =
        _selected.value?.let { id -> nearby.value.firstOrNull { it.placement.id == id && it.status is LiveStatus.Locked && it.visible } }

    private var gestureJob: Job? = null
    private var gestureBase: Pose? = null
    private var gestureBaseScale = 1f
    private var gestureRotation = 0f
    private var gestureZoom = 1f

    fun onGestureStart(): Boolean {
        val g = selectedGhost() ?: return false
        if (g.placement.locked) { _message.value = ArMessage("This ghost is locked. Unlock it to move it."); return false }
        val world = coordinator.worldPose(g.placement.id) ?: return false
        val lock = coordinator.locks.value[g.placement.id] ?: return false
        gestureBase = world
        gestureBaseScale = lock.transform.uniformScale
        gestureRotation = 0f
        gestureZoom = 1f
        live.value = LiveEdit(g.placement.id, world, gestureBaseScale, null, moved = false)
        return true
    }

    /** One-finger drags move the object across surfaces; two fingers twist (rotate) and pinch (resize). */
    fun onGesture(centroidX: Float, centroidY: Float, zoom: Float, rotationDeg: Float, pointers: Int) {
        val edit = live.value ?: return
        val base = gestureBase ?: return
        val g = selectedGhost() ?: return
        val mount = g.placement.localTransform?.mount ?: MountStyle.UPRIGHT
        if (pointers >= 2) {
            gestureZoom *= zoom
            gestureRotation += rotationDeg
            // A clockwise twist on screen turns the object clockwise as seen by the user.
            val rotated = SpatialEdit.rotate(edit.world.copy(rotation = base.rotation), mount, -Quaternions.degToRad(gestureRotation))
            val scale = (gestureBaseScale * gestureZoom).coerceIn(SpatialTransform.MIN_SCALE, SpatialTransform.MAX_SCALE)
            live.value = edit.copy(world = rotated, scale = scale)
        } else if (gestureJob?.isActive != true) {
            gestureJob = viewModelScope.launch {
                val hit = engine.hitTest(centroidX, centroidY) ?: return@launch
                val cur = live.value ?: return@launch
                val camera = engine.snapshot()?.camera?.cameraPose ?: return@launch
                val sameKind = hit.surface == g.placement.surface
                val newMount = if (sameKind) mount else PlacementGeometry.defaultMount(hit.surface, isSolid(g.obj))
                val target = PlacementGeometry.pivotPose(hit.pose, hit.surface, newMount, camera)
                live.value = cur.copy(world = if (sameKind) target.copy(rotation = cur.world.rotation) else target, hit = hit, moved = true)
            }
        }
    }

    fun onGestureEnd() = viewModelScope.launch {
        gestureJob?.join()
        val edit = live.value ?: return@launch
        commitEdit(edit)
        live.value = null
    }

    /** Applies a button edit (rotate, resize, lift, push, face me) to the selected object and saves it. */
    fun nudge(kind: Nudge) = viewModelScope.launch {
        val g = selectedGhost() ?: return@launch
        if (g.placement.locked) { _message.value = ArMessage("This ghost is locked. Unlock it to adjust it."); return@launch }
        val world = coordinator.worldPose(g.placement.id) ?: return@launch
        val lock = coordinator.locks.value[g.placement.id] ?: return@launch
        val camera = engine.snapshot()?.camera?.cameraPose ?: return@launch
        val mount = lock.transform.mount
        var scale = lock.transform.uniformScale
        var newMount = mount
        val next = when (kind) {
            Nudge.ROTATE_LEFT -> SpatialEdit.rotate(world, mount, (PI / 12).toFloat())
            Nudge.ROTATE_RIGHT -> SpatialEdit.rotate(world, mount, -(PI / 12).toFloat())
            Nudge.BIGGER -> { scale = SpatialEdit.scale(lock.transform, 1.15f).uniformScale; world }
            Nudge.SMALLER -> { scale = SpatialEdit.scale(lock.transform, 1 / 1.15f).uniformScale; world }
            Nudge.RAISE -> SpatialEdit.lift(world, mount, 0.02f)
            Nudge.LOWER -> SpatialEdit.lift(world, mount, -0.02f)
            Nudge.FARTHER -> SpatialEdit.push(world, camera, 0.1f)
            Nudge.CLOSER -> SpatialEdit.push(world, camera, -0.1f)
            Nudge.FACE_ME -> SpatialEdit.faceCamera(world, mount, camera)
            Nudge.TOGGLE_FLAT -> {
                if (g.placement.surface != SurfaceKind.HORIZONTAL_UPWARD || isSolid(g.obj)) { _message.value = ArMessage("Only cards on a table or floor can lie flat."); return@launch }
                newMount = if (mount == MountStyle.FLUSH) MountStyle.UPRIGHT else MountStyle.FLUSH
                val surface = Pose(world.position, Quaternions.fromBasis(
                    com.ghostnotes.shared.domain.spatial.Axes.X, com.ghostnotes.shared.domain.spatial.Axes.UP, com.ghostnotes.shared.domain.spatial.Axes.Z,
                ))
                PlacementGeometry.pivotPose(surface, SurfaceKind.HORIZONTAL_UPWARD, newMount, camera)
            }
        }
        commitEdit(LiveEdit(g.placement.id, next, scale, null, moved = false), newMount)
    }

    /**
     * Saves an edit made in this session. The object's references stay valid: each reference's pose
     * is recovered from the old object pose (`old ∘ objectInReference⁻¹`) and re-expressed against the new
     * pose. After a real move, a fresh reference is captured at the new spot too.
     */
    private suspend fun commitEdit(edit: LiveEdit, mountOverride: MountStyle? = null) {
        val g = nearby.value.firstOrNull { it.placement.id == edit.placementId } ?: return
        val lock = coordinator.locks.value[edit.placementId] ?: return
        val oldWorld = coordinator.worldPose(edit.placementId) ?: return
        _busy.value = "Saving…"
        try {
            var anchorKey = lock.anchorKey
            var anchorWorld = engine.snapshot()?.anchors?.get(anchorKey)?.pose ?: return
            var surface = g.placement.surface
            var newRefs = emptyList<ReferenceDraft>()
            if (edit.moved && edit.hit != null) {
                val newKey = engine.createAnchor(edit.hit, "ghost:${edit.placementId}") ?: return
                anchorKey = newKey
                anchorWorld = engine.snapshot()?.anchors?.get(newKey)?.pose ?: edit.hit.pose
                surface = edit.hit.surface
                if (edit.world.position.distanceTo(oldWorld.position) > NEW_REFERENCE_DISTANCE_M) {
                    newRefs = listOfNotNull(captureReference(edit.hit, edit.world).reference)
                }
            }
            val mount = mountOverride ?: if (edit.moved && surface != g.placement.surface) PlacementGeometry.defaultMount(surface, isSolid(g.obj)) else lock.transform.mount
            val transform = SpatialTransform(anchorWorld.relative(edit.world), uniform(edit.scale), mount)
            val kept = g.placement.relocalization.references.map { ref ->
                val refWorld = oldWorld.compose(ref.objectInReference.inverse())
                ref.copy(objectInReference = refWorld.relative(edit.world))
            }.takeLast(MAX_REFERENCES - newRefs.size)
            val update = PoseUpdate(
                anchor = SpatialAnchorRef(engine.platform, AnchorPersistence.SESSION_ONLY, engine.nativeAnchorId(anchorKey), engine.activeSessionId),
                transform = transform,
                keptReferences = kept,
                newReferences = newRefs,
                surface = surface,
            )
            when (val r = service.updatePose(edit.placementId, update)) {
                is AppResult.Ok -> coordinator.updateLock(edit.placementId, anchorKey, transform)
                is AppResult.Err -> {
                    if (anchorKey != lock.anchorKey) engine.releaseAnchor(anchorKey)
                    _message.value = ArMessage(r.error.message, true)
                }
            }
        } finally {
            _busy.value = null
        }
    }

    fun toggleLocked() = viewModelScope.launch {
        val g = selectedGhost() ?: return@launch
        report(service.setLocked(g.placement.id, !g.placement.locked), if (g.placement.locked) "Unlocked. You can move it again." else "Locked in place.")
        if (!g.placement.locked) _adjusting.value = false
    }

    fun hideSelected() = viewModelScope.launch {
        val g = selectedGhost() ?: return@launch
        report(service.setHiddenInAr(g.placement.id, true), "Hidden from the AR view. Show it again from “Hidden here”.")
        select(null)
    }

    fun show(placementId: String) = viewModelScope.launch { report(service.setHiddenInAr(placementId, false), "Shown again") }

    fun setHint(placementId: String, hint: String) = viewModelScope.launch { report(service.setHint(placementId, hint), "Hint saved") }

    /** Captures an extra reference at the centre of the screen, e.g. a poster near a ghost on a plain wall. */
    fun rememberSpot() = viewModelScope.launch {
        val g = selectedGhost() ?: return@launch
        val world = coordinator.worldPose(g.placement.id) ?: return@launch
        _busy.value = "Remembering this spot…"
        try {
            val hit = engine.hitTest(viewportW / 2f, viewportH / 2f) ?: run { _message.value = ArMessage("Point the centre of the screen at a detailed surface near the ghost.", true); return@launch }
            val capture = captureReference(hit, world)
            val ref = capture.reference ?: run { _message.value = ArMessage(capture.problem ?: "That surface could not be remembered.", true); return@launch }
            report(service.addReference(g.placement.id, ref), "Spot remembered. It will help find this ghost next time.")
        } finally {
            _busy.value = null
        }
    }

    fun removeFromSpot() = viewModelScope.launch {
        val g = selectedGhost() ?: return@launch
        coordinator.unlock(g.placement.id)
        report(service.clearSpatial(g.placement.id), "Removed from this spot. It keeps its GPS position.")
        select(null)
    }

    fun deleteSelected() = viewModelScope.launch {
        val g = selectedGhost() ?: return@launch
        coordinator.unlock(g.placement.id)
        report(objects.deletePermanently(g.obj.id), "Deleted")
        select(null)
    }

    // ───────────── Camera controls ─────────────

    fun toggleTorch() {
        _controls.update { it.copy(torch = !it.torch) }
        engine.setCameraControls(_controls.value)
    }

    fun toggleAutoFocus() {
        _controls.update { it.copy(autoFocus = !it.autoFocus) }
        engine.setCameraControls(_controls.value)
    }

    /** Starts tracking again from scratch: useful when the view has drifted. Every ghost is searched for again. */
    fun restartTracking() = viewModelScope.launch {
        select(null)
        _busy.value = "Restarting tracking…"
        try {
            _message.value = if (engine.resetTracking()) ArMessage("Tracking restarted. Move slowly: your ghosts are being looked for again.")
            else ArMessage("Tracking could not be restarted right now.", true)
        } finally {
            _busy.value = null
        }
    }

    /** Saves what the camera shows, ghosts included, as a JPEG wherever the user chooses. */
    fun saveSnapshot() = viewModelScope.launch {
        _busy.value = "Taking a snapshot…"
        val bytes = try { engine.captureView() } finally { _busy.value = null }
        if (bytes == null) { _message.value = ArMessage("The camera view could not be captured.", true); return@launch }
        val name = "ghost-notes-ar-${clock.now().toEpochMilliseconds()}.jpg"
        _message.value = when (val r = exporter.export(name, "image/jpeg", bytes)) {
            is AppResult.Ok -> if (r.value) ArMessage("Snapshot saved") else null
            is AppResult.Err -> ArMessage(r.error.message, true)
        }
    }

    // ───────────── AR settings ─────────────

    fun setTypeShown(type: GhostObjectType, shown: Boolean) = toggleSetting { s ->
        s.copy(arHiddenTypes = if (shown) s.arHiddenTypes - type else s.arHiddenTypes + type)
    }

    fun showAllTypes() = toggleSetting { it.copy(arHiddenTypes = emptySet()) }

    // ───────────── Audio ─────────────

    /** Plays or pauses an audio ghost. Its 3D waveform in the room moves while it plays. */
    fun togglePlay(obj: GhostObject) = viewModelScope.launch {
        val audio = obj.content as? Audio ?: return@launch
        if (cover(obj) != com.ghostnotes.shared.domain.special.Concealment.NONE) {
            _message.value = ArMessage("Open its page to play it (it is sealed, locked or secret)", false)
            return@launch
        }
        if (_playingObject.value != obj.id || player.loadedKey != audio.hashCode().toString()) {
            player.pause()
            if (player.load(audio, audio.hashCode().toString()) !is AppResult.Ok) { _message.value = ArMessage("This recording could not be played", true); return@launch }
            _playingObject.value = obj.id
        }
        player.toggle()
    }

    fun stopPlayback() { if (player.state.value.status == PlayerStatus.PLAYING) player.pause() }

    private fun report(r: AppResult<*>, ok: String) {
        _message.value = when (r) {
            is AppResult.Ok -> ArMessage(ok)
            is AppResult.Err -> ArMessage(r.error.message, true)
        }
    }

    override fun onCleared() {
        engine.setScene(emptyList())
        // The torch never stays on after leaving the AR view.
        if (_controls.value.torch) engine.setCameraControls(_controls.value.copy(torch = false))
        player.release()
        super.onCleared()
    }

    enum class Nudge { ROTATE_LEFT, ROTATE_RIGHT, BIGGER, SMALLER, RAISE, LOWER, CLOSER, FARTHER, FACE_ME, TOGGLE_FLAT }

    companion object {
        /** 1 point of the 2D design is 1 mm in the world: a 300 pt card is 30 cm wide. */
        const val METERS_PER_POINT = 0.001f
        const val AR_RANGE_M = 60.0
        const val PREVIEW_INTERVAL_MS = 100L
        const val NEW_REFERENCE_DISTANCE_M = 0.5f
        const val MAX_REFERENCES = 4
    }
}
