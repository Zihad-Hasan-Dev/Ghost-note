package com.ghostnotes.shared.domain

import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.repository.PlacementRepository
import com.ghostnotes.shared.domain.spatial.AnchorPersistence
import com.ghostnotes.shared.domain.spatial.DiscoveryEngine
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.domain.spatial.GeoFix
import com.ghostnotes.shared.domain.spatial.GeoMath
import com.ghostnotes.shared.domain.spatial.Geohash
import com.ghostnotes.shared.domain.spatial.Placement
import com.ghostnotes.shared.domain.spatial.PlacementConfidence
import com.ghostnotes.shared.domain.spatial.PlacementResolution
import com.ghostnotes.shared.domain.spatial.PlacementResolver
import com.ghostnotes.shared.domain.spatial.PlacementStatus
import com.ghostnotes.shared.domain.spatial.Pose
import com.ghostnotes.shared.domain.spatial.RelocalizationData
import com.ghostnotes.shared.domain.spatial.SpatialAnchorRef
import com.ghostnotes.shared.domain.spatial.SpatialCapability
import com.ghostnotes.shared.domain.spatial.SpatialPlatform
import com.ghostnotes.shared.domain.spatial.SpatialSessionState
import com.ghostnotes.shared.domain.spatial.SpatialTrackingEngine
import com.ghostnotes.shared.domain.spatial.SpatialTransform
import com.ghostnotes.shared.domain.spatial.SurfaceKind
import com.ghostnotes.shared.domain.spatial.TrackingQuality
import com.ghostnotes.shared.domain.spatial.UnavailableSpatialEngine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Instant

private val centre = GeoCoordinate(23.7808, 90.2792)
private val t0 = Instant.fromEpochMilliseconds(1_700_000_000_000)

internal fun fixAt(c: GeoCoordinate, accuracy: Double = 5.0) = GeoFix(c, accuracy, timestampMillis = 0)

internal fun placementAt(
    id: String,
    c: GeoCoordinate,
    anchor: SpatialAnchorRef? = null,
    relocalization: RelocalizationData = RelocalizationData(),
    accuracy: Double = 5.0,
) = Placement(
    id = id,
    objectId = GhostId("obj-$id"),
    geo = fixAt(c, accuracy),
    geohash = Geohash.encode(c),
    anchor = anchor,
    localTransform = anchor?.let { SpatialTransform() },
    surface = SurfaceKind.UNKNOWN,
    trackingAtPlacement = TrackingQuality.NONE,
    relocalization = relocalization,
    confidence = PlacementConfidence.fromGeoAccuracy(accuracy),
    status = if (anchor == null) PlacementStatus.GEO_ONLY else PlacementStatus.RELOCALIZABLE,
    createdAt = t0,
    updatedAt = t0,
)

private class InMemoryPlacements(private val all: List<Placement>) : PlacementRepository {
    var lastCells: Set<String> = emptySet()
    override fun observeAll(): Flow<List<Placement>> = emptyFlow()
    override fun observeForObject(objectId: GhostId): Flow<List<Placement>> = emptyFlow()
    override suspend fun upsert(placement: Placement) = AppResult.Ok(Unit)
    override suspend fun delete(id: String) = AppResult.Ok(Unit)
    override suspend fun get(id: String): Placement? = all.firstOrNull { it.id == id }
    override suspend fun findInCells(cellPrefixes: Set<String>): List<Placement> {
        lastCells = cellPrefixes
        return all.filter { p -> cellPrefixes.any { p.geohash.startsWith(it) } }
    }
}

private class FakeEngine(private val result: PlacementResolution, override val activeSessionId: String? = "session-now") : SpatialTrackingEngine {
    var calls = 0
    override val platform = SpatialPlatform.ARCORE
    override val sessionState: StateFlow<SpatialSessionState> = MutableStateFlow(SpatialSessionState.Running("session-now", TrackingQuality.NORMAL))
    override suspend fun tryRelocalize(placement: Placement): PlacementResolution { calls++; return result }
}

private val supported = SpatialCapability(SpatialPlatform.ARCORE, SpatialCapability.Availability.SUPPORTED)

class DiscoveryEngineTest {
    @Test
    fun returnsOnlyPlacementsInsideRadiusSortedByDistance() = runTest {
        val near = placementAt("near", GeoMath.destination(centre, 10.0, 40.0))
        val mid = placementAt("mid", GeoMath.destination(centre, 200.0, 180.0))
        val far = placementAt("far", GeoMath.destination(centre, 90.0, 2_000.0))
        val repo = InMemoryPlacements(listOf(far, mid, near))
        val result = DiscoveryEngine(repo).nearby(centre, 250.0)
        assertEquals(listOf("near", "mid"), result.map { it.placement.id })
        assertTrue(result[0].distanceM in 39.0..41.0)
        assertTrue(repo.lastCells.isNotEmpty() && repo.lastCells.size <= 9)
    }

    @Test
    fun emptyRepositoryGivesEmptyResult() = runTest {
        assertTrue(DiscoveryEngine(InMemoryPlacements(emptyList())).nearby(centre, 100.0).isEmpty())
    }
}

class PlacementResolverTest {
    private val resolver = PlacementResolver(arRangeM = 60.0)

    @Test
    fun unknownCurrentLocationIsUnavailable() = runTest {
        val r = resolver.resolve(placementAt("a", centre), null, supported, null)
        assertIs<PlacementResolution.Unavailable>(r)
    }

    @Test
    fun farAwayPlacementIsTooFarForAr() = runTest {
        val p = placementAt("a", GeoMath.destination(centre, 0.0, 500.0))
        val r = resolver.resolve(p, fixAt(centre), supported, FakeEngine(PlacementResolution.Exact(Pose(), PlacementConfidence(0.9))))
        assertIs<PlacementResolution.TooFarForAr>(r)
    }

    @Test
    fun geoOnlyPlacementIsNeverShownAsExact() = runTest {
        val engine = FakeEngine(PlacementResolution.Exact(Pose(), PlacementConfidence(0.9)))
        val r = resolver.resolve(placementAt("a", GeoMath.destination(centre, 0.0, 10.0)), fixAt(centre), supported, engine)
        assertIs<PlacementResolution.Approximate>(r)
        assertEquals(0, engine.calls, "an engine must not be asked to relocalize data it never had")
    }

    @Test
    fun staleSessionAnchorWithoutReferenceDataNeedsUserAssist() = runTest {
        // A session-only anchor from an earlier session must never be reused.
        val anchor = SpatialAnchorRef(SpatialPlatform.ARCORE, AnchorPersistence.SESSION_ONLY, "native-1", sessionId = "old-session")
        val engine = FakeEngine(PlacementResolution.Exact(Pose(), PlacementConfidence(0.9)))
        val r = resolver.resolve(placementAt("a", GeoMath.destination(centre, 0.0, 5.0), anchor), fixAt(centre), supported, engine)
        assertIs<PlacementResolution.NeedsUserAssist>(r)
        assertEquals(PlacementResolution.NeedsUserAssist.Reason.SESSION_EXPIRED, r.reason)
        assertEquals(0, engine.calls)
    }

    @Test
    fun staleAnchorWithReferenceImagesAsksEngineToRelocalize() = runTest {
        val anchor = SpatialAnchorRef(SpatialPlatform.ARCORE, AnchorPersistence.SESSION_ONLY, "native-1", sessionId = "old-session")
        val p = placementAt("a", GeoMath.destination(centre, 0.0, 5.0), anchor, RelocalizationData(referenceImageAssetIds = listOf("img-1")))
        val engine = FakeEngine(PlacementResolution.Exact(Pose(), PlacementConfidence(0.8)))
        val r = resolver.resolve(p, fixAt(centre), supported, engine)
        assertIs<PlacementResolution.Exact>(r)
        assertEquals(1, engine.calls)
    }

    @Test
    fun unavailableEngineFallsBackToApproximate() = runTest {
        val anchor = SpatialAnchorRef(SpatialPlatform.ARCORE, AnchorPersistence.LOCAL_MAP, sessionId = "x")
        val r = resolver.resolve(
            placementAt("a", GeoMath.destination(centre, 0.0, 5.0), anchor),
            fixAt(centre),
            supported,
            UnavailableSpatialEngine(SpatialPlatform.ARCORE),
        )
        assertIs<PlacementResolution.Approximate>(r)
    }

    @Test
    fun unsupportedDeviceIsApproximateEvenWithSpatialData() = runTest {
        val anchor = SpatialAnchorRef(SpatialPlatform.ARCORE, AnchorPersistence.LOCAL_MAP)
        val unsupported = SpatialCapability(SpatialPlatform.ARCORE, SpatialCapability.Availability.UNSUPPORTED)
        val r = resolver.resolve(placementAt("a", centre, anchor), fixAt(centre), unsupported, FakeEngine(PlacementResolution.Exact(Pose(), PlacementConfidence(1.0))))
        assertIs<PlacementResolution.Approximate>(r)
    }

    @Test
    fun uncertaintyCombinesBothFixAccuracies() = runTest {
        val r = resolver.resolve(placementAt("a", GeoMath.destination(centre, 0.0, 20.0), accuracy = 8.0), fixAt(centre, 12.0), supported, null)
        assertIs<PlacementResolution.Approximate>(r)
        assertEquals(20.0, r.uncertaintyM, 1e-9)
    }
}

class PlacementConfidenceTest {
    @Test
    fun gpsAloneNeverReachesHighConfidence() {
        assertTrue(PlacementConfidence.fromGeoAccuracy(1.0).level != PlacementConfidence.Level.HIGH)
        assertEquals(PlacementConfidence.Level.MEDIUM, PlacementConfidence.fromGeoAccuracy(3.0).level)
        assertEquals(PlacementConfidence.Level.LOW, PlacementConfidence.fromGeoAccuracy(50.0).level)
        assertEquals(PlacementConfidence.Level.NONE, PlacementConfidence.fromGeoAccuracy(-1.0).level)
    }
}
