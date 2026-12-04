package com.ghostnotes.shared.domain.spatial.ar

import co.touchlab.kermit.Logger
import com.ghostnotes.shared.core.AppClock
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.repository.MediaRepository
import com.ghostnotes.shared.domain.spatial.AnchorPersistence
import com.ghostnotes.shared.domain.spatial.Placement
import com.ghostnotes.shared.domain.spatial.PlacementConfidence
import com.ghostnotes.shared.domain.spatial.PlacementResolution
import com.ghostnotes.shared.domain.spatial.Pose
import com.ghostnotes.shared.domain.spatial.SpatialPlatform
import com.ghostnotes.shared.domain.spatial.SpatialSessionState
import com.ghostnotes.shared.domain.spatial.SpatialTrackingEngine
import com.ghostnotes.shared.domain.spatial.SpatialTransform
import com.ghostnotes.shared.domain.spatial.TrackingQuality
import com.ghostnotes.shared.domain.spatial.VisualReference
import com.ghostnotes.shared.domain.spatial.compose
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** How a placement was found in the running session. */
enum class LockMethod {
    /** Placed (or moved) by the user in this session. */
    PLACED_THIS_SESSION,
    /** One of its saved reference images was recognised. */
    REFERENCE_IMAGE,
    /** Restored from a saved local spatial map (ARKit). */
    SPATIAL_MAP,
}

/** A placement that the running session knows exactly. [transform] is relative to [anchorKey]. */
data class SpatialLock(
    val placementId: String,
    val anchorKey: String,
    val transform: SpatialTransform,
    val method: LockMethod,
    val confidence: PlacementConfidence,
    val sessionId: String,
    /** Live anchors at the reference patches (asset id → anchor key), used to recompute references after a move. */
    val referenceAnchors: Map<String, String> = emptyMap(),
)

/** What the AR view should say about a nearby placement right now. */
sealed interface LiveStatus {
    data class Locked(val lock: SpatialLock, val tracking: TrackingQuality) : LiveStatus
    /** Looking for its reference images. [needsHelp] becomes true after a while without success. */
    data class Searching(val references: Int, val needsHelp: Boolean) : LiveStatus
    data class NeedsHelp(val reason: PlacementResolution.NeedsUserAssist.Reason) : LiveStatus
    /** Only a GPS position exists; it was never placed in AR. */
    data object GeoOnly : LiveStatus
}

/**
 * The shared brain of the AR session. It implements [SpatialTrackingEngine] for the rest of the app
 * (Explore, the map, object details) on top of a native [ArEngine].
 *
 * - Keeps the **locks** of this session: placements whose exact pose is known.
 * - Installs the saved reference images of nearby placements as recognition targets, and turns a
 *   sighting into an anchor at `sighting ∘ objectInReference`.
 * - On ARKit, restores a saved world map and adopts the anchors it brings back.
 * - Times out searches, so the UI can ask the user for help instead of waiting forever.
 * - Throws all locks away when the native session changes: native anchors never outlive their session.
 */
class ArSessionCoordinator(
    private val engine: ArEngine,
    private val media: MediaRepository,
    private val clock: AppClock,
    private val scope: CoroutineScope,
) : SpatialTrackingEngine {
    private val log = Logger.withTag("ArCoordinator")
    private val mutex = Mutex()

    override val platform: SpatialPlatform get() = engine.platform
    override val activeSessionId: String? get() = engine.activeSessionId

    override val sessionState: StateFlow<SpatialSessionState> = combine(engine.status, engine.frame) { s, f ->
        when (s) {
            is ArSessionStatus.Running -> SpatialSessionState.Running(s.sessionId, f.tracking)
            is ArSessionStatus.Paused -> SpatialSessionState.Paused(s.sessionId)
            is ArSessionStatus.Failed -> SpatialSessionState.Failed(s.reason)
            is ArSessionStatus.Unsupported -> SpatialSessionState.Failed(s.reason)
            else -> SpatialSessionState.Idle
        }
    }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, SpatialSessionState.Idle)

    private val _locks = MutableStateFlow<Map<String, SpatialLock>>(emptyMap())
    val locks: StateFlow<Map<String, SpatialLock>> = _locks.asStateFlow()

    private class Target(val key: String, val placement: Placement, val reference: VisualReference)

    private class Search(val placementId: String, val references: Int, var startedAtMs: Long?, val missingData: Boolean)

    private val targets = LinkedHashMap<String, Target>()
    private val searches = LinkedHashMap<String, Search>()
    private val _searchVersion = MutableStateFlow(0)
    /** Changes whenever search state changes, so observers can re-read [liveStatus]. */
    val searchVersion: StateFlow<Int> = _searchVersion.asStateFlow()
    private var installedTargetKeys: Set<String> = emptySet()
    private var restoredMapAssetId: String? = null
    private var sessionId: String? = null
    private val pendingMapPlacements = HashMap<String, Placement>()
    /** Phase 10: a reference sighting must be steady before a ghost is locked to it. */
    private val stabilizer = SightingStabilizer()
    private var settleJob: kotlinx.coroutines.Job? = null

    init {
        scope.launch {
            engine.status.map { (it as? ArSessionStatus.Running)?.sessionId ?: (it as? ArSessionStatus.Paused)?.sessionId }
                .distinctUntilChanged()
                .collect { id -> onSessionChanged(id) }
        }
        scope.launch { engine.sightings.collect { onSightings(it) } }
        scope.launch { engine.restoredAnchors.collect { onRestoredAnchors(it) } }
        scope.launch {
            engine.frame.map { it.tracking == TrackingQuality.NORMAL }.distinctUntilChanged().collect { normal ->
                if (normal) mutex.withLock {
                    val now = clock.now().toEpochMilliseconds()
                    searches.values.forEach { if (it.startedAtMs == null) it.startedAtMs = now }
                }
            }
        }
    }

    private suspend fun onSessionChanged(id: String?) = mutex.withLock {
        if (id == sessionId) return@withLock
        if (sessionId != null) log.i { "AR session ended; ${_locks.value.size} session locks dropped" }
        sessionId = id
        // Native anchors belong to the session that made them. A new session starts with nothing known.
        _locks.value = emptyMap()
        targets.clear()
        searches.clear()
        installedTargetKeys = emptySet()
        restoredMapAssetId = null
        pendingMapPlacements.clear()
        stabilizer.clear()
        _searchVersion.update { it + 1 }
    }

    // ───────────── Locks made by the user ─────────────

    fun lockPlaced(placementId: String, anchorKey: String, transform: SpatialTransform, confidence: PlacementConfidence, referenceAnchors: Map<String, String>) {
        val sid = engine.activeSessionId ?: return
        _locks.update { it + (placementId to SpatialLock(placementId, anchorKey, transform, LockMethod.PLACED_THIS_SESSION, confidence, sid, referenceAnchors)) }
        clearSearch(placementId)
    }

    /** Replaces a lock after a move/rotate/resize. The old anchor is released if it changed. */
    fun updateLock(placementId: String, anchorKey: String, transform: SpatialTransform, referenceAnchors: Map<String, String>? = null) {
        val old = _locks.value[placementId] ?: return
        if (old.anchorKey != anchorKey) engine.releaseAnchor(old.anchorKey)
        (old.referenceAnchors - (referenceAnchors ?: old.referenceAnchors).keys).values.forEach(engine::releaseAnchor)
        _locks.update { it + (placementId to old.copy(anchorKey = anchorKey, transform = transform, referenceAnchors = referenceAnchors ?: old.referenceAnchors)) }
    }

    fun unlock(placementId: String) {
        val old = _locks.value[placementId] ?: return
        engine.releaseAnchor(old.anchorKey)
        old.referenceAnchors.values.forEach(engine::releaseAnchor)
        _locks.update { it - placementId }
    }

    private fun clearSearch(placementId: String) {
        if (searches.remove(placementId) != null) _searchVersion.update { it + 1 }
    }

    // ───────────── Relocalization ─────────────

    /**
     * Prepares relocalization for the placements near the user: installs the reference images of
     * those not yet locked (nearest first, at most [MAX_TARGETS]) and, where the platform supports it,
     * restores the nearest saved spatial map. Call it whenever the nearby set changes.
     */
    suspend fun prepare(nearby: List<Placement>) {
        val sid = engine.activeSessionId ?: return
        // The status collector may not have seen a new session yet; never install targets into stale state.
        if (sid != sessionId) onSessionChanged(sid)
        val toInstall = ArrayList<ReferenceTarget>()
        var changed = false
        var mapToRestore: Pair<Placement, String>? = null
        mutex.withLock {
            val now = clock.now().toEpochMilliseconds()
            val tracking = engine.frame.value.tracking == TrackingQuality.NORMAL
            val wanted = ArrayList<Target>()
            for (p in nearby) {
                if (!p.hasSpatialData || p.hiddenInAr || p.id in _locks.value) continue
                val anchor = p.anchor ?: continue
                // The same session still has the native anchor: nothing to search for (handled by the lock).
                if (anchor.sessionId != null && anchor.sessionId == engine.activeSessionId) continue
                val refs = p.relocalization.references
                if (refs.isEmpty() && p.relocalization.spatialMapAssetId == null) continue
                if (p.id !in searches) {
                    searches[p.id] = Search(p.id, refs.size, if (tracking) now else null, missingData = false)
                    changed = true
                }
                refs.forEach { r -> wanted += Target("${p.id}|${r.assetId}", p, r) }
                val map = p.relocalization.spatialMapAssetId
                if (engine.supportsSpatialMaps && map != null && anchor.persistence == AnchorPersistence.LOCAL_MAP &&
                    restoredMapAssetId == null && _locks.value.isEmpty() && mapToRestore == null
                ) mapToRestore = p to map
                if (map != null) pendingMapPlacements[p.id] = p
            }
            val chosen = wanted.take(MAX_TARGETS)
            val keys = chosen.map { it.key }.toSet()
            if (keys != installedTargetKeys) {
                targets.clear()
                chosen.forEach { targets[it.key] = it }
                for (t in chosen) {
                    val bytes = loadAsset(t.reference.assetId)
                    if (bytes == null) {
                        searches[t.placement.id] = Search(t.placement.id, 0, null, missingData = true)
                        targets.remove(t.key)
                        changed = true
                    } else toInstall += ReferenceTarget(t.key, bytes, t.reference.physicalWidthM)
                }
                installedTargetKeys = keys
                if (toInstall.isNotEmpty() || keys.isEmpty()) {
                    val accepted = engine.setReferenceTargets(toInstall)
                    log.i { "Looking for ${toInstall.size} reference images ($accepted accepted by the platform)" }
                }
            }
            if (changed) _searchVersion.update { it + 1 }
        }
        mapToRestore?.let { (p, assetId) ->
            val bytes = loadAsset(assetId)
            val wanted = pendingMapPlacements.values
                .filter { it.relocalization.spatialMapAssetId == assetId }
                .mapNotNull { pl -> pl.anchor?.nativeAnchorId?.let { "ghost:${pl.id}" to it } }
                .toMap()
            if (bytes != null && engine.restoreSpatialMap(bytes, wanted)) {
                restoredMapAssetId = assetId
                log.i { "Restoring the saved spatial map of ${p.id}" }
            }
        }
    }

    private suspend fun loadAsset(assetId: String): ByteArray? {
        val asset = (media.get(assetId) as? AppResult.Ok)?.value ?: return null
        return (media.read(asset) as? AppResult.Ok)?.value
    }

    private suspend fun onSightings(all: Map<String, ReferenceSighting>) {
        if (all.isEmpty()) return
        val newLocks = ArrayList<SpatialLock>()
        mutex.withLock {
            val sid = engine.activeSessionId ?: return
            for ((key, sighting) in all) {
                val t = targets[key] ?: continue
                val pid = t.placement.id
                val existing = _locks.value[pid]
                if (existing != null) {
                    // Already known: just remember where this reference is, for recomputing after a move.
                    if (t.reference.assetId !in existing.referenceAnchors && sighting.fullTracking) {
                        engine.createAnchorAt(sighting.pose, "ref:$key")?.let { refKey ->
                            _locks.update { it + (pid to existing.copy(referenceAnchors = existing.referenceAnchors + (t.reference.assetId to refKey))) }
                        }
                    }
                    continue
                }
                if (!sighting.fullTracking) { stabilizer.forget(key); continue }
                // Phase 10: lock to the average of a few steady sightings, not the first (least accurate) one.
                val steady = stabilizer.add(key, sighting.pose) ?: continue
                stabilizer.forget(key)
                val objectWorld = ReferencePatch.objectFromSighting(steady, t.reference.objectInReference)
                val anchorKey = engine.createAnchorAt(objectWorld, "ghost:$pid") ?: continue
                val refAnchor = engine.createAnchorAt(steady, "ref:$key")
                val transform = (t.placement.localTransform ?: SpatialTransform()).copy(pose = Pose())
                newLocks += SpatialLock(
                    placementId = pid,
                    anchorKey = anchorKey,
                    transform = transform,
                    method = LockMethod.REFERENCE_IMAGE,
                    confidence = ConfidenceModel.forSighting(t.reference.quality, sighting.fullTracking),
                    sessionId = sid,
                    referenceAnchors = refAnchor?.let { mapOf(t.reference.assetId to it) } ?: emptyMap(),
                )
                searches.remove(pid)
            }
            if (newLocks.isNotEmpty()) {
                _locks.update { it + newLocks.associateBy { l -> l.placementId } }
                _searchVersion.update { it + 1 }
            }
        }
        newLocks.forEach { log.i { "Relocalized ${it.placementId} from a reference image (confidence ${it.confidence.score})" } }
        scheduleSettle()
    }

    /**
     * Platforms report a sighting again only when it changes. While one is waiting to settle, it is offered again
     * every [SETTLE_TICK_MS], so a perfectly still image also gets locked. Stops when nothing is waiting.
     */
    private fun scheduleSettle() {
        if (stabilizer.pending.isEmpty() || settleJob?.isActive == true) return
        settleJob = scope.launch {
            while (true) {
                kotlinx.coroutines.delay(SETTLE_TICK_MS)
                val current = engine.sightings.value
                val waiting = mutex.withLock { stabilizer.pending.filter { k -> current[k]?.fullTracking == true && k in targets } }
                if (waiting.isEmpty()) { mutex.withLock { stabilizer.clear() }; break }
                onSightings(current.filterKeys { it in waiting })
                if (mutex.withLock { stabilizer.pending.isEmpty() }) break
            }
        }
    }

    private suspend fun onRestoredAnchors(restored: Map<String, String>) {
        if (restored.isEmpty()) return
        mutex.withLock {
            val sid = engine.activeSessionId ?: return
            for ((name, key) in restored) {
                val pid = name.removePrefix("ghost:").takeIf { name.startsWith("ghost:") } ?: continue
                if (pid in _locks.value) continue
                val p = pendingMapPlacements[pid] ?: continue
                val t = p.localTransform ?: continue
                _locks.update { it + (pid to SpatialLock(pid, key, t, LockMethod.SPATIAL_MAP, ConfidenceModel.forSpatialMap(), sid)) }
                searches.remove(pid)
                log.i { "Relocalized $pid from the saved spatial map" }
            }
            _searchVersion.update { it + 1 }
        }
    }

    // ───────────── Queries ─────────────

    fun worldPose(placementId: String): Pose? {
        val lock = _locks.value[placementId] ?: return null
        val anchor = engine.snapshot()?.anchors?.get(lock.anchorKey) ?: return null
        return anchor.pose.compose(lock.transform.pose)
    }

    /** Current world pose of a reference patch, if this session knows where it is. */
    fun referenceWorldPose(placementId: String, assetId: String): Pose? {
        val key = _locks.value[placementId]?.referenceAnchors?.get(assetId) ?: return null
        return engine.snapshot()?.anchors?.get(key)?.pose
    }

    fun liveStatus(p: Placement): LiveStatus {
        _locks.value[p.id]?.let { lock ->
            val tracking = engine.snapshot()?.anchors?.get(lock.anchorKey)?.tracking ?: TrackingQuality.LIMITED
            return LiveStatus.Locked(lock, tracking)
        }
        if (!p.hasSpatialData) return LiveStatus.GeoOnly
        val anchor = p.anchor!!
        if (anchor.sessionId != null && anchor.sessionId == engine.activeSessionId) {
            return LiveStatus.NeedsHelp(PlacementResolution.NeedsUserAssist.Reason.TRACKING_LIMITED)
        }
        val s = searches[p.id]
        if (s != null) {
            if (s.missingData) return LiveStatus.NeedsHelp(PlacementResolution.NeedsUserAssist.Reason.MISSING_REFERENCE_DATA)
            val started = s.startedAtMs
            val timedOut = started != null && clock.now().toEpochMilliseconds() - started > SEARCH_TIMEOUT_MS
            return LiveStatus.Searching(s.references, needsHelp = timedOut)
        }
        return if (p.relocalization.canRelocalizeAutomatically) LiveStatus.Searching(p.relocalization.references.size, needsHelp = false)
        else LiveStatus.NeedsHelp(PlacementResolution.NeedsUserAssist.Reason.SESSION_EXPIRED)
    }

    /**
     * Exact only with a tracked lock of sufficient confidence. While searching it answers Unavailable,
     * which the resolver shows as approximate. Distance and bearing are filled in by the resolver.
     */
    override suspend fun tryRelocalize(placement: Placement): PlacementResolution {
        val lock = _locks.value[placement.id]
        if (lock != null) {
            val anchor = engine.snapshot()?.anchors?.get(lock.anchorKey)
            return when {
                anchor == null || anchor.tracking == TrackingQuality.NONE ->
                    PlacementResolution.NeedsUserAssist(PlacementResolution.NeedsUserAssist.Reason.TRACKING_LIMITED, 0.0, 0.0)
                anchor.tracking == TrackingQuality.LIMITED || lock.confidence.score < ConfidenceModel.EXACT_THRESHOLD ->
                    PlacementResolution.NeedsUserAssist(PlacementResolution.NeedsUserAssist.Reason.TRACKING_LIMITED, 0.0, 0.0)
                else -> PlacementResolution.Exact(anchor.pose.compose(lock.transform.pose), lock.confidence)
            }
        }
        if (engine.activeSessionId == null) return PlacementResolution.Unavailable("No AR session is running")
        return when (val s = liveStatus(placement)) {
            is LiveStatus.NeedsHelp -> PlacementResolution.NeedsUserAssist(s.reason, 0.0, 0.0)
            is LiveStatus.Searching ->
                if (s.needsHelp) PlacementResolution.NeedsUserAssist(PlacementResolution.NeedsUserAssist.Reason.RELOCALIZATION_FAILED, 0.0, 0.0)
                else PlacementResolution.Unavailable("Looking for its reference images")
            else -> PlacementResolution.Unavailable("Not placed in AR")
        }
    }

    companion object {
        /** ARCore tracks at most 20 images at once; ARKit recommends a similar limit for detection images. */
        const val MAX_TARGETS = 20
        const val SEARCH_TIMEOUT_MS = 20_000L
        /** Phase 10: how often a waiting sighting is offered again to the stabilizer. */
        const val SETTLE_TICK_MS = 150L
    }
}
