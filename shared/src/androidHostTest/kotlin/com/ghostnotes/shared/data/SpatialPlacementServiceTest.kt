package com.ghostnotes.shared.data

import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.core.getOrThrow
import com.ghostnotes.shared.data.db.DatabaseProvider
import com.ghostnotes.shared.data.media.MediaFileStore
import com.ghostnotes.shared.data.repository.FileMediaRepository
import com.ghostnotes.shared.data.repository.SqlGhostComposer
import com.ghostnotes.shared.data.repository.SqlGhostObjectRepository
import com.ghostnotes.shared.data.repository.SqlPlacementRepository
import com.ghostnotes.shared.data.repository.SqlSpatialPlacementService
import com.ghostnotes.shared.db.GhostDatabase
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.model.RichText
import com.ghostnotes.shared.domain.repository.ArPlacementDraft
import com.ghostnotes.shared.domain.repository.GhostDraft
import com.ghostnotes.shared.domain.repository.PoseUpdate
import com.ghostnotes.shared.domain.repository.ReferenceDraft
import com.ghostnotes.shared.domain.spatial.AnchorPersistence
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.domain.spatial.GeoFix
import com.ghostnotes.shared.domain.spatial.HitKind
import com.ghostnotes.shared.domain.spatial.MountStyle
import com.ghostnotes.shared.domain.spatial.PlacementConfidence
import com.ghostnotes.shared.domain.spatial.PlacementStatus
import com.ghostnotes.shared.domain.spatial.Pose
import com.ghostnotes.shared.domain.spatial.SpatialAnchorRef
import com.ghostnotes.shared.domain.spatial.SpatialPlatform
import com.ghostnotes.shared.domain.spatial.SpatialTransform
import com.ghostnotes.shared.domain.spatial.SurfaceKind
import com.ghostnotes.shared.domain.spatial.TrackingQuality
import com.ghostnotes.shared.domain.spatial.TrackingSnapshot
import com.ghostnotes.shared.domain.spatial.Vector3
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import java.io.File
import java.sql.DriverManager
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SpatialPlacementServiceTest {
    private lateinit var dirs: TempDirectories
    private lateinit var provider: DatabaseProvider
    private lateinit var db: GhostDatabase
    private lateinit var media: FileMediaRepository
    private lateinit var placements: SqlPlacementRepository
    private lateinit var objects: SqlGhostObjectRepository
    private lateinit var composer: SqlGhostComposer
    private lateinit var service: SqlSpatialPlacementService
    private val clock = TestClock()
    private val fix = GeoFix(GeoCoordinate(23.7808, 90.2792), 4.0, timestampMillis = 1)

    @BeforeTest
    fun setUp() {
        dirs = TempDirectories()
        provider = newProvider(dirs, clock)
        db = provider.database
        val files = MediaFileStore(dirs.media)
        placements = SqlPlacementRepository(db, ImmediateDispatchers)
        media = FileMediaRepository(db, files, dirs, ImmediateDispatchers, clock, SequentialIds("m"))
        objects = SqlGhostObjectRepository(db, placements, files, ImmediateDispatchers, clock, SequentialIds("o"))
        composer = SqlGhostComposer(db, media, files, placements, ImmediateDispatchers, clock, SequentialIds("c"))
        service = SqlSpatialPlacementService(db, placements, media, ImmediateDispatchers, clock, SequentialIds("p"))
    }

    @AfterTest
    fun tearDown() {
        provider.close()
        dirs.delete()
    }

    private suspend fun note() = composer.create(GhostDraft(GhostObjectType.TEXT, "Bench note", content = RichText("hello")), fix).getOrThrow()

    private fun draft(objectId: com.ghostnotes.shared.domain.model.GhostId, placementId: String?, refs: Int = 1, hint: ByteArray? = byteArrayOf(9, 9)) = ArPlacementDraft(
        objectId = objectId,
        placementId = placementId,
        fix = fix,
        anchor = SpatialAnchorRef(SpatialPlatform.ARCORE, AnchorPersistence.SESSION_ONLY, null, "session-1"),
        transform = SpatialTransform(Pose(Vector3(0f, 0.01f, 0f)), Vector3(1.2f, 1.2f, 1.2f), MountStyle.UPRIGHT),
        surface = SurfaceKind.HORIZONTAL_UPWARD,
        tracking = TrackingSnapshot(TrackingQuality.NORMAL, HitKind.PLANE, featurePoints = 240, horizontalPlanes = 2, distanceToCameraM = 1.4f),
        confidence = PlacementConfidence(0.88),
        references = List(refs) { ReferenceDraft(ByteArray(32) { b -> (b + it).toByte() }, 0.4f, Pose(Vector3(0.01f, 0f, 0.02f)), SurfaceKind.HORIZONTAL_UPWARD, 0.6f) },
        hintPhotoJpeg = hint,
        userHint = "under the left armrest",
    )

    @Test
    fun savesBothLayersWithReferenceFiles() = runTest {
        val obj = note()
        val geoOnly = placements.observeForObject(obj.id).first().single()
        assertEquals(PlacementStatus.GEO_ONLY, geoOnly.status)

        val p = service.save(draft(obj.id, geoOnly.id)).getOrThrow()
        assertEquals(geoOnly.id, p.id, "re-uses the object's placement row")
        assertEquals(AnchorPersistence.IMAGE_REFERENCE, p.anchor?.persistence)
        assertEquals(PlacementStatus.RELOCALIZABLE, p.status)
        assertEquals(1, p.relocalization.references.size)
        assertEquals(p.relocalization.references.map { it.assetId }, p.relocalization.referenceImageAssetIds)
        assertEquals("under the left armrest", p.relocalization.userHint)
        assertEquals(HitKind.PLANE, p.relocalization.tracking?.hitKind)

        // Everything round-trips through SQLite.
        val stored = placements.get(p.id)!!
        assertEquals(p.localTransform, stored.localTransform)
        assertEquals(p.relocalization, stored.relocalization)
        assertEquals(SurfaceKind.HORIZONTAL_UPWARD, stored.surface)
        assertEquals(0.88, stored.confidence.score)
        // GPS and AR stay separate: the geographic fix is the one given, untouched by the spatial data.
        assertEquals(fix.coordinate, stored.geo.coordinate)

        val files = media.observeForObject(obj.id).first().filter { it.kind == com.ghostnotes.shared.domain.model.MediaKind.REFERENCE_IMAGE }
        assertEquals(2, files.size, "reference patch + hint photo")
        files.forEach { assertTrue(File(dirs.media.toString(), it.relativePath).exists()) }
    }

    @Test
    fun withoutReferencesTheAnchorIsSessionOnly() = runTest {
        val obj = note()
        val p = service.save(draft(obj.id, null, refs = 0, hint = null)).getOrThrow()
        assertEquals(AnchorPersistence.SESSION_ONLY, p.anchor?.persistence)
        assertEquals(PlacementStatus.SPATIAL_SESSION, p.status)
        assertEquals(PlacementStatus.SPATIAL_SESSION, p.effectiveStatus("session-1"))
        assertEquals(PlacementStatus.NEEDS_REPOSITION, p.effectiveStatus("session-2"), "never trusted after its session")
    }

    @Test
    fun replacingDeletesTheOldFilesAfterCommit() = runTest {
        val obj = note()
        val first = service.save(draft(obj.id, null)).getOrThrow()
        val oldIds = first.relocalization.mediaIds
        val second = service.save(draft(obj.id, first.id)).getOrThrow()
        assertEquals(first.id, second.id)
        oldIds.forEach { assertIs<AppResult.Err>(media.get(it), "old file $it removed") }
        second.relocalization.mediaIds.forEach { assertIs<AppResult.Ok<*>>(media.get(it)) }
    }

    @Test
    fun poseUpdatesLocksHidingHintsAndClearing() = runTest {
        val obj = note()
        val p = service.save(draft(obj.id, null, refs = 2)).getOrThrow()
        val kept = p.relocalization.references.take(1).map { it.copy(objectInReference = Pose(Vector3(0.5f, 0f, 0f))) }
        val dropped = p.relocalization.references[1].assetId
        val moved = service.updatePose(
            p.id,
            PoseUpdate(SpatialAnchorRef(SpatialPlatform.ARCORE, AnchorPersistence.SESSION_ONLY, null, "session-1"), SpatialTransform(Pose(Vector3(1f, 0f, 0f)), mount = MountStyle.FLUSH), kept),
        ).getOrThrow()
        assertEquals(MountStyle.FLUSH, moved.localTransform?.mount)
        assertEquals(kept, moved.relocalization.references)
        assertIs<AppResult.Err>(media.get(dropped), "a reference no longer used is deleted")
        assertNotNull(moved.relocalization.hintPhotoAssetId, "the hint photo stays")

        assertTrue(service.setLocked(p.id, true).getOrThrow().locked)
        assertTrue(placements.get(p.id)!!.locked)
        assertTrue(service.setHiddenInAr(p.id, true).getOrThrow().hiddenInAr)
        assertTrue(placements.get(p.id)!!.hiddenInAr)
        assertEquals("by the door", service.setHint(p.id, "  by the door ").getOrThrow().relocalization.userHint)

        val withExtra = service.addReference(p.id, ReferenceDraft(byteArrayOf(5), 0.3f, Pose(), SurfaceKind.VERTICAL, 0.5f)).getOrThrow()
        assertEquals(2, withExtra.relocalization.references.size)

        val spatialFiles = withExtra.relocalization.mediaIds
        val cleared = service.clearSpatial(p.id).getOrThrow()
        assertNull(cleared.anchor)
        assertNull(cleared.localTransform)
        assertEquals(PlacementStatus.GEO_ONLY, cleared.status)
        assertEquals(fix.coordinate, cleared.geo.coordinate, "the GPS position is kept")
        spatialFiles.forEach { assertIs<AppResult.Err>(media.get(it)) }
    }

    @Test
    fun movingByGpsOrDeletingRemovesSpatialFiles() = runTest {
        val obj = note()
        val p = service.save(draft(obj.id, null)).getOrThrow()
        val ids = p.relocalization.mediaIds
        val moved = composer.moveTo(obj.id, GeoFix(GeoCoordinate(23.79, 90.28), 6.0, timestampMillis = 2)).getOrThrow()
        assertFalse(moved.hasSpatialData, "AR placement is reset by a GPS move")
        ids.forEach { assertIs<AppResult.Err>(media.get(it), "reference $it deleted with the old spot") }

        val p2 = service.save(draft(obj.id, null)).getOrThrow()
        objects.deletePermanently(obj.id).getOrThrow()
        assertNull(placements.get(p2.id))
        p2.relocalization.mediaIds.forEach { assertIs<AppResult.Err>(media.get(it)) }
    }
}

/** Opening a real schema-v2 (Phase 2) database migrates it to v3 and keeps its placements. */
class MigrationV3Test {
    @Test
    fun v2DatabaseMigratesToV3() {
        val dirs = TempDirectories()
        try {
            val dbFile = File(dirs.databaseFile.toString())
            dbFile.parentFile.mkdirs()
            File("src/commonMain/sqldelight/databases/2.db").copyTo(dbFile)
            DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}").use { c ->
                c.createStatement().use { st ->
                    st.execute("PRAGMA user_version = 2")
                    st.execute(
                        "INSERT INTO ghost_object(id, type, title, description, content_json, content_version, created_at, updated_at, is_favorite, is_archived, trashed_at, style_json) " +
                            "VALUES ('o1', 'text', 'Phase 2 note', '', '{\"kind\":\"rich_text\",\"text\":\"hi\"}', 1, 1, 1, 0, 0, NULL, '{}')",
                    )
                    st.execute(
                        "INSERT INTO placement(id, object_id, latitude, longitude, horizontal_accuracy_m, geohash, geo_fix_json, anchor_json, transform_json, surface, " +
                            "tracking_at_placement, relocalization_json, confidence, status, created_at, updated_at) VALUES ('pl1', 'o1', 23.7808, 90.2792, 5.0, " +
                            "'${com.ghostnotes.shared.domain.spatial.Geohash.encode(GeoCoordinate(23.7808, 90.2792))}', " +
                            "'{\"coordinate\":{\"latitude\":23.7808,\"longitude\":90.2792},\"horizontalAccuracyM\":5.0,\"timestampMillis\":1}', NULL, NULL, 'UNKNOWN', 'NONE', '{}', 0.36, 'GEO_ONLY', 1, 1)",
                    )
                }
            }
            val provider = newProvider(dirs)
            val repo = SqlPlacementRepository(provider.database, ImmediateDispatchers)
            val p = kotlinx.coroutines.runBlocking { repo.get("pl1") }!!
            assertEquals(GeoCoordinate(23.7808, 90.2792), p.geo.coordinate)
            assertFalse(p.locked)
            assertFalse(p.hiddenInAr)
            assertEquals(PlacementStatus.GEO_ONLY, p.status)
            provider.close()
            // v2 goes through every migration to the current schema (v8 since Phase 10).
            assertEquals(8L, GhostDatabase.Schema.version)
            assertEquals(GhostDatabase.Schema.version, DatabaseProvider.readUserVersion(dirs.databaseFile))
            assertTrue(File(dirs.root.toString(), "backups").listFiles().orEmpty().any { it.name.startsWith("ghostnotes-v2-") })
        } finally {
            dirs.delete()
        }
    }
}
