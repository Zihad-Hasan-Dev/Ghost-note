package com.ghostnotes.shared.domain

import com.ghostnotes.shared.core.AppClock
import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.MediaAsset
import com.ghostnotes.shared.domain.model.MediaIntegrity
import com.ghostnotes.shared.domain.model.MediaKind
import com.ghostnotes.shared.domain.model.StorageUsage
import com.ghostnotes.shared.domain.repository.MediaRepository
import com.ghostnotes.shared.domain.spatial.AnchorPersistence
import com.ghostnotes.shared.domain.spatial.Axes
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.domain.spatial.PlacementConfidence
import com.ghostnotes.shared.domain.spatial.PlacementResolution
import com.ghostnotes.shared.domain.spatial.PlacementResolver
import com.ghostnotes.shared.domain.spatial.PlacementStatus
import com.ghostnotes.shared.domain.spatial.Pose
import com.ghostnotes.shared.domain.spatial.Poses
import com.ghostnotes.shared.domain.spatial.Quaternions
import com.ghostnotes.shared.domain.spatial.RelocalizationData
import com.ghostnotes.shared.domain.spatial.SpatialAnchorRef
import com.ghostnotes.shared.domain.spatial.SpatialCapability
import com.ghostnotes.shared.domain.spatial.SpatialPlatform
import com.ghostnotes.shared.domain.spatial.SpatialSessionState
import com.ghostnotes.shared.domain.spatial.SpatialTransform
import com.ghostnotes.shared.domain.spatial.TrackingQuality
import com.ghostnotes.shared.domain.spatial.Vector3
import com.ghostnotes.shared.domain.spatial.VisualReference
import com.ghostnotes.shared.domain.spatial.ar.AnchorState
import com.ghostnotes.shared.domain.spatial.ar.ArDisplayOptions
import com.ghostnotes.shared.domain.spatial.ar.ArEngine
import com.ghostnotes.shared.domain.spatial.ar.ArFrameInfo
import com.ghostnotes.shared.domain.spatial.ar.ArHit
import com.ghostnotes.shared.domain.spatial.ar.ArNode
import com.ghostnotes.shared.domain.spatial.ar.ArSessionCoordinator
import com.ghostnotes.shared.domain.spatial.ar.ArSessionStatus
import com.ghostnotes.shared.domain.spatial.ar.ArSnapshot
import com.ghostnotes.shared.domain.spatial.ar.CapturedFrame
import com.ghostnotes.shared.domain.spatial.ar.LiveStatus
import com.ghostnotes.shared.domain.spatial.ar.LockMethod
import com.ghostnotes.shared.domain.spatial.ar.ReferenceSighting
import com.ghostnotes.shared.domain.spatial.ar.ReferenceTarget
import com.ghostnotes.shared.domain.spatial.ar.ReferenceValidation
import com.ghostnotes.shared.domain.spatial.compose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/** A scriptable AR engine: tests decide what the "device" sees. */
internal class FakeArEngine : ArEngine {
    override val platform = SpatialPlatform.ARCORE
    override val status = MutableStateFlow<ArSessionStatus>(ArSessionStatus.Running("s1"))
    override val frame = MutableStateFlow(ArFrameInfo(tracking = TrackingQuality.NORMAL))
    override val sightings = MutableStateFlow<Map<String, ReferenceSighting>>(emptyMap())
    override val restoredAnchors = MutableStateFlow<Map<String, String>>(emptyMap())
    override var supportsSpatialMaps = false
    override val activeSessionId: String? get() = (status.value as? ArSessionStatus.Running)?.sessionId ?: (status.value as? ArSessionStatus.Paused)?.sessionId
    val anchors = LinkedHashMap<String, AnchorState>()
    var targets: List<ReferenceTarget> = emptyList()
    var restoredWith: Map<String, String>? = null
    private var n = 0
    private val camera = SyntheticScene.camera(Vector3(0f, 1.4f, 0f), Vector3(0f, 0f, -1.5f))

    override fun snapshot() = ArSnapshot(camera, anchors.toMap(), frame.value.tracking)
    override suspend fun hitTest(xPx: Float, yPx: Float): ArHit? = null
    override suspend fun createAnchor(hit: ArHit, name: String) = createAnchorAt(hit.pose, name)
    override suspend fun createAnchorAt(pose: Pose, name: String): String = "anchor-${++n}".also { anchors[it] = AnchorState(pose, TrackingQuality.NORMAL) }
    override fun releaseAnchor(key: String) { anchors.remove(key) }
    override fun setScene(nodes: List<ArNode>) = Unit
    override fun setDisplayOptions(options: ArDisplayOptions) = Unit
    override val cameraCapabilities = MutableStateFlow(com.ghostnotes.shared.domain.spatial.ar.ArCameraCapabilities())
    override fun setCameraControls(controls: com.ghostnotes.shared.domain.spatial.ar.ArCameraControls) = Unit
    override suspend fun resetTracking(): Boolean { newSession("reset"); return true }
    override suspend fun captureView(maxDimension: Int): ByteArray? = null
    override suspend fun captureFrame(maxHintDimension: Int): CapturedFrame? = null
    override fun encodeGrayPng(gray: ByteArray, size: Int) = gray
    override suspend fun validateReference(png: ByteArray, physicalWidthM: Float) = ReferenceValidation(true)
    override suspend fun setReferenceTargets(targets: List<ReferenceTarget>): Int { this.targets = targets; return targets.size }
    override suspend fun saveSpatialMap(): ByteArray? = null
    override suspend fun restoreSpatialMap(bytes: ByteArray, anchors: Map<String, String>): Boolean { restoredWith = anchors; return supportsSpatialMaps }
    override fun nativeAnchorId(key: String): String? = null
    override fun createView(host: Any): Any? = null
    override fun onHostResumed(host: Any) = Unit
    override fun onHostPaused() = Unit
    override fun requestInstall(host: Any) = Unit

    fun newSession(id: String) {
        anchors.clear()
        status.value = ArSessionStatus.Running(id)
    }
}

internal class FakeMedia : MediaRepository {
    val files = HashMap<String, ByteArray>()
    private fun asset(id: String) = MediaAsset(id, null, MediaKind.REFERENCE_IMAGE, "reference/$id.png", "image/png", files[id]?.size?.toLong() ?: 0, "", Instant.fromEpochMilliseconds(0))
    override fun observeForObject(objectId: GhostId): Flow<List<MediaAsset>> = emptyFlow()
    override suspend fun get(assetId: String): AppResult<MediaAsset> = if (assetId in files) AppResult.Ok(asset(assetId)) else AppResult.Err(AppError.NotFound(assetId))
    override suspend fun store(kind: MediaKind, bytes: ByteArray, mimeType: String, extension: String, objectId: GhostId?): AppResult<MediaAsset> {
        val id = "m${files.size + 1}"; files[id] = bytes; return AppResult.Ok(asset(id))
    }
    override suspend fun read(asset: MediaAsset): AppResult<ByteArray> = files[asset.id]?.let { AppResult.Ok(it) } ?: AppResult.Err(AppError.NotFound(asset.id))
    override suspend fun readRaw(asset: MediaAsset): AppResult<ByteArray> = read(asset)
    override suspend fun delete(assetId: String): AppResult<Unit> { files.remove(assetId); return AppResult.Ok(Unit) }
    override suspend fun verify(asset: MediaAsset) = MediaIntegrity.OK
    override suspend fun absolutePath(asset: MediaAsset) = asset.relativePath
    override suspend fun storageUsage() = StorageUsage(0, 0, 0, 0, null)
}

class ArCoordinatorTest {
    private val here = GeoCoordinate(23.7808, 90.2792)
    private val clock = object : AppClock { var ms = 1_000_000L; override fun now() = Instant.fromEpochMilliseconds(ms) }
    private val capability = SpatialCapability(SpatialPlatform.ARCORE, SpatialCapability.Availability.SUPPORTED)

    private val patch = Pose(Vector3(0f, 0f, -1.5f), Quaternions.axisAngle(Axes.UP, 0.3f))
    private val objectInRef = Pose(Vector3(0.05f, 0f, 0.02f), Quaternions.axisAngle(Axes.UP, -0.8f))

    private fun earlierSessionPlacement(id: String, refs: List<VisualReference>, map: String? = null, persistence: AnchorPersistence = AnchorPersistence.IMAGE_REFERENCE) =
        placementAt(
            id, here,
            anchor = SpatialAnchorRef(SpatialPlatform.ARCORE, persistence, "native", sessionId = "old-session"),
            relocalization = RelocalizationData(referenceImageAssetIds = refs.map { it.assetId }, references = refs, spatialMapAssetId = map),
        ).copy(localTransform = SpatialTransform(Pose(), Vector3(1.5f, 1.5f, 1.5f)), status = PlacementStatus.RELOCALIZABLE)

    @Test
    fun placedInThisSessionIsExactAndANewSessionForgetsIt() = runTest(UnconfinedTestDispatcher()) {
        val engine = FakeArEngine()
        val c = ArSessionCoordinator(engine, FakeMedia(), clock, backgroundScope)
        val anchor = engine.createAnchorAt(Pose(Vector3(1f, 0f, -2f)), "ghost:p1")
        val p = placementAt("p1", here, anchor = SpatialAnchorRef(SpatialPlatform.ARCORE, AnchorPersistence.SESSION_ONLY, null, "s1"))
        c.lockPlaced("p1", anchor, SpatialTransform(Pose(Vector3(0f, 0.1f, 0f))), PlacementConfidence(0.9), emptyMap())
        val r = PlacementResolver().resolve(p, fixAt(here), capability, c)
        assertIs<PlacementResolution.Exact>(r)
        assertTrue(Poses.approxEqual(Pose(Vector3(1f, 0.1f, -2f)), r.worldPose))
        assertEquals(PlacementStatus.SPATIAL_SESSION, p.effectiveStatus(c.activeSessionId))
        assertIs<SpatialSessionState.Running>(c.sessionState.value)

        // The native session ends (app restarted): its anchors are gone, and nothing pretends otherwise.
        engine.newSession("s2")
        assertTrue(c.locks.value.isEmpty())
        val after = PlacementResolver().resolve(p, fixAt(here), capability, c)
        assertIs<PlacementResolution.NeedsUserAssist>(after)
        assertEquals(PlacementResolution.NeedsUserAssist.Reason.SESSION_EXPIRED, after.reason)
        assertEquals(PlacementStatus.NEEDS_REPOSITION, p.effectiveStatus(c.activeSessionId))
    }

    @Test
    fun recognisedReferenceRelocalizesInANewSession() = runTest(UnconfinedTestDispatcher()) {
        val engine = FakeArEngine()
        val media = FakeMedia().apply { files["ref1"] = byteArrayOf(1, 2, 3) }
        val c = ArSessionCoordinator(engine, media, clock, backgroundScope)
        val p = earlierSessionPlacement("p2", listOf(VisualReference("ref1", 0.4f, objectInRef, quality = 0.7f)))

        c.prepare(listOf(p))
        assertEquals(listOf("p2|ref1"), engine.targets.map { it.key })
        assertEquals(0.4f, engine.targets.single().physicalWidthM)
        assertIs<LiveStatus.Searching>(c.liveStatus(p))
        // While searching, it is shown as approximate (direction + distance), never at a guessed spot.
        assertIs<PlacementResolution.Approximate>(PlacementResolver().resolve(p, fixAt(here), capability, c))

        // ARCore recognises the patch somewhere in this session's (different) world frame.
        val newWorld = Pose(Vector3(3f, 0f, 1f), Quaternions.axisAngle(Axes.UP, 1.9f))
        engine.sightings.value = mapOf("p2|ref1" to ReferenceSighting("p2|ref1", newWorld.compose(patch), fullTracking = true))
        // Phase 10: the first sighting is not trusted on its own; a steady one locks a moment later.
        assertTrue(c.locks.value.isEmpty(), "one sighting is not enough")
        advanceTimeBy(1_000)

        val lock = assertNotNull(c.locks.value["p2"])
        assertEquals(LockMethod.REFERENCE_IMAGE, lock.method)
        assertEquals(1.5f, lock.transform.uniformScale, "the user's scale is kept")
        val expected = newWorld.compose(patch).compose(objectInRef)
        assertTrue(Poses.approxEqual(expected, c.worldPose("p2")!!), "object at sighting ∘ objectInReference")
        val r = PlacementResolver().resolve(p, fixAt(here), capability, c)
        assertIs<PlacementResolution.Exact>(r)
        assertTrue(r.confidence.score >= 0.5)
        assertIs<LiveStatus.Locked>(c.liveStatus(p))
    }

    @Test
    fun partialTrackingSightingsAreNotTrusted() = runTest(UnconfinedTestDispatcher()) {
        val engine = FakeArEngine()
        val media = FakeMedia().apply { files["ref1"] = byteArrayOf(1) }
        val c = ArSessionCoordinator(engine, media, clock, backgroundScope)
        c.prepare(listOf(earlierSessionPlacement("p3", listOf(VisualReference("ref1", 0.3f, objectInRef)))))
        engine.sightings.value = mapOf("p3|ref1" to ReferenceSighting("p3|ref1", patch, fullTracking = false))
        assertTrue(c.locks.value.isEmpty(), "a remembered (not currently tracked) image does not lock")
    }

    @Test
    fun searchTimesOutIntoAskingForHelp() = runTest(UnconfinedTestDispatcher()) {
        val engine = FakeArEngine()
        val media = FakeMedia().apply { files["ref1"] = byteArrayOf(1) }
        val c = ArSessionCoordinator(engine, media, clock, backgroundScope)
        val p = earlierSessionPlacement("p4", listOf(VisualReference("ref1", 0.3f, objectInRef)))
        c.prepare(listOf(p))
        clock.ms += ArSessionCoordinator.SEARCH_TIMEOUT_MS + 1
        val s = c.liveStatus(p)
        assertIs<LiveStatus.Searching>(s)
        assertTrue(s.needsHelp)
        val r = PlacementResolver().resolve(p, fixAt(here), capability, c)
        assertIs<PlacementResolution.NeedsUserAssist>(r)
        assertEquals(PlacementResolution.NeedsUserAssist.Reason.RELOCALIZATION_FAILED, r.reason)
    }

    @Test
    fun missingReferenceFileIsReported() = runTest(UnconfinedTestDispatcher()) {
        val engine = FakeArEngine()
        val c = ArSessionCoordinator(engine, FakeMedia(), clock, backgroundScope)
        val p = earlierSessionPlacement("p5", listOf(VisualReference("gone", 0.3f, objectInRef)))
        c.prepare(listOf(p))
        val s = c.liveStatus(p)
        assertIs<LiveStatus.NeedsHelp>(s)
        assertEquals(PlacementResolution.NeedsUserAssist.Reason.MISSING_REFERENCE_DATA, s.reason)
    }

    @Test
    fun lostAnchorTrackingNeedsHelpInsteadOfAWrongPosition() = runTest(UnconfinedTestDispatcher()) {
        val engine = FakeArEngine()
        val c = ArSessionCoordinator(engine, FakeMedia(), clock, backgroundScope)
        val key = engine.createAnchorAt(Pose(), "ghost:p6")
        c.lockPlaced("p6", key, SpatialTransform(), PlacementConfidence(0.9), emptyMap())
        engine.anchors[key] = AnchorState(Pose(), TrackingQuality.NONE)
        val p = placementAt("p6", here, anchor = SpatialAnchorRef(SpatialPlatform.ARCORE, AnchorPersistence.SESSION_ONLY, null, "s1"))
        val r = PlacementResolver().resolve(p, fixAt(here), capability, c)
        assertIs<PlacementResolution.NeedsUserAssist>(r)
        assertEquals(PlacementResolution.NeedsUserAssist.Reason.TRACKING_LIMITED, r.reason)
    }

    @Test
    fun spatialMapRestoresAnchorsWhereSupported() = runTest(UnconfinedTestDispatcher()) {
        val engine = FakeArEngine().apply { supportsSpatialMaps = true }
        val media = FakeMedia().apply { files["map1"] = byteArrayOf(7, 7) }
        val c = ArSessionCoordinator(engine, media, clock, backgroundScope)
        val p = earlierSessionPlacement("p7", emptyList(), map = "map1", persistence = AnchorPersistence.LOCAL_MAP)
            .let { it.copy(anchor = it.anchor!!.copy(nativeAnchorId = "uuid;0,0,0,0,0,0,1")) }
        c.prepare(listOf(p))
        assertEquals(mapOf("ghost:p7" to "uuid;0,0,0,0,0,0,1"), engine.restoredWith)
        val key = engine.createAnchorAt(Pose(Vector3(2f, 0f, 0f)), "ghost:p7")
        engine.restoredAnchors.value = mapOf("ghost:p7" to key)
        assertEquals(LockMethod.SPATIAL_MAP, c.locks.value["p7"]?.method)
        assertIs<PlacementResolution.Exact>(PlacementResolver().resolve(p, fixAt(here), capability, c))
    }
}
