package com.ghostnotes.shared.data

import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.core.getOrThrow
import com.ghostnotes.shared.data.db.DatabaseProvider
import com.ghostnotes.shared.data.db.SqlDatabaseInfo
import com.ghostnotes.shared.data.media.MediaFileStore
import com.ghostnotes.shared.data.repository.FileMediaRepository
import com.ghostnotes.shared.data.repository.SqlGhostObjectRepository
import com.ghostnotes.shared.data.repository.SqlPlacementRepository
import com.ghostnotes.shared.data.repository.SqlSettingsRepository
import com.ghostnotes.shared.db.GhostDatabase
import com.ghostnotes.shared.domain.model.GhostContent
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.model.MediaIntegrity
import com.ghostnotes.shared.domain.model.MediaKind
import com.ghostnotes.shared.domain.model.NewGhostObject
import com.ghostnotes.shared.domain.settings.AppSettings
import com.ghostnotes.shared.domain.settings.DistanceUnit
import com.ghostnotes.shared.domain.spatial.DiscoveryEngine
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.domain.spatial.GeoFix
import com.ghostnotes.shared.domain.spatial.GeoMath
import com.ghostnotes.shared.domain.spatial.PlacementStatus
import com.ghostnotes.shared.platform.Hashing
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RepositoryTest {
    private lateinit var dirs: TempDirectories
    private lateinit var provider: DatabaseProvider
    private lateinit var db: GhostDatabase
    private lateinit var clock: TestClock
    private lateinit var files: MediaFileStore
    private lateinit var placements: SqlPlacementRepository
    private lateinit var objects: SqlGhostObjectRepository
    private lateinit var media: FileMediaRepository

    private val here = GeoCoordinate(23.7808, 90.2792)
    private fun fix(c: GeoCoordinate = here, acc: Double = 6.0) = GeoFix(c, acc, timestampMillis = 1)
    private fun note(title: String = "Bench note", body: String = "hello") =
        NewGhostObject(GhostObjectType.TEXT, title, content = GhostContent.PlainText(body))

    @BeforeTest
    fun setUp() {
        dirs = TempDirectories()
        clock = TestClock()
        provider = newProvider(dirs, clock)
        db = provider.database
        files = MediaFileStore(dirs.media)
        placements = SqlPlacementRepository(db, ImmediateDispatchers)
        objects = SqlGhostObjectRepository(db, placements, files, ImmediateDispatchers, clock, SequentialIds("obj"))
        media = FileMediaRepository(db, files, dirs, ImmediateDispatchers, clock, SequentialIds("media"))
    }

    @AfterTest
    fun tearDown() {
        provider.close()
        dirs.delete()
    }

    @Test
    fun schemaIsCreatedAtCurrentVersionAndHealthy() = runTest {
        val info = SqlDatabaseInfo(provider, ImmediateDispatchers)
        assertEquals("ok", info.integrityCheck().getOrThrow())
        assertEquals(GhostDatabase.Schema.version, DatabaseProvider.readUserVersion(dirs.databaseFile))
        assertEquals(
            mapOf(
                "ghost_object" to 0L, "placement" to 0L, "media_asset" to 0L, "app_setting" to 0L, "style_preset" to 0L,
                "saved_location" to 0L, "location_group" to 0L, "location_visit" to 0L, "ghost_collection" to 0L, "ghost_folder" to 0L, "ghost_label" to 0L, "tags in use" to 0L,
                "map_tile" to 0L, "offline_region" to 0L, "map_place_name" to 0L, "ghost_moment" to 0L,
                "ghost_trail" to 0L, "trail_run" to 0L, "custom_brush" to 0L, "model_asset" to 0L,
            ),
            info.tableCounts(),
        )
    }

    @Test
    fun createReadUpdateObject() = runTest {
        val created = objects.create(note("  Tea stall  ")).getOrThrow()
        assertEquals("Tea stall", created.title, "titles are trimmed")
        assertEquals(created, objects.get(created.id).getOrThrow())

        clock.advance(5_000)
        val updated = objects.update(created.copy(title = "Tea stall (evening)", content = GhostContent.PlainText("chai"))).getOrThrow()
        val reloaded = objects.get(created.id).getOrThrow()
        assertEquals("Tea stall (evening)", reloaded.title)
        assertEquals(GhostContent.PlainText("chai"), reloaded.content)
        assertEquals(created.createdAt, reloaded.createdAt)
        assertEquals(updated.updatedAt, reloaded.updatedAt)
        assertTrue(reloaded.updatedAt > created.updatedAt)
    }

    @Test
    fun validationRejectsBlankAndOverlongTitles() = runTest {
        assertIs<AppError.Validation>(objects.create(note("   ")).errorOrNull())
        assertIs<AppError.Validation>(objects.create(note("x".repeat(201))).errorOrNull())
        assertEquals(0, objects.observeActive().first().size)
    }

    @Test
    fun missingObjectIsNotFound() = runTest {
        assertIs<AppError.NotFound>(objects.get(GhostId("nope")).errorOrNull())
        assertIs<AppError.NotFound>(objects.deletePermanently(GhostId("nope")).errorOrNull())
    }

    @Test
    fun observeActiveEmitsNewestFirstAndExcludesTrash() = runTest {
        val a = objects.create(note("A")).getOrThrow()
        clock.advance(1_000)
        val b = objects.create(note("B")).getOrThrow()
        assertEquals(listOf("B", "A"), objects.observeActive().first().map { it.title })

        objects.moveToTrash(a.id).getOrThrow()
        assertEquals(listOf("B"), objects.observeActive().first().map { it.title })
        assertEquals(listOf("A"), objects.observeTrashed().first().map { it.title })

        objects.restoreFromTrash(a.id).getOrThrow()
        assertEquals(2, objects.observeActive().first().size)
        assertEquals(mapOf(GhostObjectType.TEXT to 2L), objects.observeCountsByType().first())
        assertNotNull(b)
    }

    @Test
    fun createWithGeoPlacementStoresBothLayersSeparately() = runTest {
        val (obj, placement) = objects.createWithGeoPlacement(note(), fix()).getOrThrow()
        val stored = placements.observeForObject(obj.id).first().single()
        assertEquals(placement, stored)
        assertEquals(PlacementStatus.GEO_ONLY, stored.status)
        assertNull(stored.anchor, "no spatial anchor may be invented for a GPS-only placement")
        assertNull(stored.localTransform)
        assertFalse(stored.hasSpatialData)
        assertEquals(9, stored.geohash.length)
    }

    @Test
    fun createWithGeoPlacementIsAtomic() = runTest {
        objects.create(note("existing")).getOrThrow()
        // Force the second statement of the transaction to fail: without the placement table,
        // the object insert succeeds and then the placement insert throws.
        provider.driver.execute(null, "DROP TABLE placement", 0)
        val before = objects.observeActive().first().size
        val failed = objects.createWithGeoPlacement(note("must roll back"), fix())
        assertIs<AppResult.Err>(failed)
        assertEquals(before, objects.observeActive().first().size, "object insert must be rolled back")
    }

    @Test
    fun discoveryFindsNearbyPlacementsThroughTheRealIndex() = runTest {
        val near = objects.createWithGeoPlacement(note("near"), fix(GeoMath.destination(here, 45.0, 60.0))).getOrThrow().first
        val mid = objects.createWithGeoPlacement(note("mid"), fix(GeoMath.destination(here, 200.0, 230.0))).getOrThrow().first
        objects.createWithGeoPlacement(note("far"), fix(GeoMath.destination(here, 90.0, 3_000.0))).getOrThrow()
        val trashed = objects.createWithGeoPlacement(note("trashed"), fix(GeoMath.destination(here, 0.0, 10.0))).getOrThrow().first
        objects.moveToTrash(trashed.id).getOrThrow()

        val found = DiscoveryEngine(placements).nearby(here, 250.0)
        assertEquals(listOf(near.id, mid.id), found.map { it.placement.objectId })
    }

    @Test
    fun deletePermanentlyCascadesToPlacementsMediaRowsAndFiles() = runTest {
        val (obj, _) = objects.createWithGeoPlacement(note(), fix()).getOrThrow()
        val asset = media.store(MediaKind.IMAGE, byteArrayOf(1, 2, 3), "image/png", "png", obj.id).getOrThrow()
        val file = File(files.resolve(asset.relativePath).toString())
        assertTrue(file.exists())

        objects.deletePermanently(obj.id).getOrThrow()

        assertNull(objects.observe(obj.id).first())
        assertTrue(placements.observeForObject(obj.id).first().isEmpty())
        assertTrue(media.observeForObject(obj.id).first().isEmpty())
        assertFalse(file.exists(), "media file must be removed with its object")
    }

    @Test
    fun mediaIsStoredAtomicallyWithChecksumAndVerified() = runTest {
        val bytes = "ghost".encodeToByteArray()
        val asset = media.store(MediaKind.AUDIO, bytes, "audio/mp4", "M4A!", null).getOrThrow()
        assertTrue(asset.relativePath.startsWith("audio/") && asset.relativePath.endsWith(".m4a"))
        assertEquals(Hashing.sha256Hex(bytes), asset.sha256)
        assertEquals("ghost", media.read(asset).getOrThrow().decodeToString())
        assertEquals(MediaIntegrity.OK, media.verify(asset))

        val f = File(files.resolve(asset.relativePath).toString())
        f.writeText("GHOST")
        assertEquals(MediaIntegrity.CHECKSUM_MISMATCH, media.verify(asset))
        f.writeText("gh")
        assertEquals(MediaIntegrity.SIZE_MISMATCH, media.verify(asset))
        f.delete()
        assertEquals(MediaIntegrity.MISSING, media.verify(asset))

        val usage = media.storageUsage()
        assertEquals(1, usage.mediaFileCount)
        assertTrue(usage.databaseBytes > 0)
    }

    @Test
    fun failedMediaRecordRollsBackTheFile() = runTest {
        // A foreign-key violation (no such object) makes the row insert fail after the file is written.
        val r = media.store(MediaKind.IMAGE, byteArrayOf(9), "image/png", "png", GhostId("missing-object"))
        assertIs<AppError.Database>(r.errorOrNull())
        val imagesDir = File(dirs.media.toString(), "images")
        assertTrue(imagesDir.listFiles().isNullOrEmpty(), "no orphan file may remain")
    }

    @Test
    fun mediaPathsCannotEscapeTheMediaRoot() {
        kotlin.test.assertFailsWith<IllegalArgumentException> { files.resolve("../ghostnotes.db") }
        kotlin.test.assertFailsWith<IllegalArgumentException> { files.resolve("/etc/passwd") }
    }

    @Test
    fun interruptedWritesAreCleanedUp() {
        val tmp = File(dirs.media.toString(), ".tmp").apply { mkdirs() }
        File(tmp, "x.part").writeText("partial")
        assertEquals(1, files.cleanTemp())
        assertTrue(tmp.listFiles().isNullOrEmpty())
    }

    @Test
    fun settingsPersistAcrossRepositoryInstances() = runTest {
        val repo = SqlSettingsRepository(provider, ImmediateDispatchers, clock)
        assertEquals(AppSettings(), repo.load().getOrThrow())
        repo.update { it.copy(distanceUnit = DistanceUnit.IMPERIAL, discoveryRadiusM = 500, onboardingCompleted = true) }.getOrThrow()

        val reopened = SqlSettingsRepository(provider, ImmediateDispatchers, clock)
        val loaded = reopened.load().getOrThrow()
        assertEquals(DistanceUnit.IMPERIAL, loaded.distanceUnit)
        assertEquals(500, loaded.discoveryRadiusM)

        val reset = reopened.resetToDefaults().getOrThrow()
        assertEquals(AppSettings(onboardingCompleted = true), reset, "reset keeps onboarding state")
    }

    @Test
    fun dataSurvivesClosingAndReopeningTheDatabase() = runTest {
        val created = objects.createWithGeoPlacement(note("persist me"), fix()).getOrThrow().first
        provider.close()

        val reopened = newProvider(dirs, clock)
        val repo2 = SqlGhostObjectRepository(reopened.database, SqlPlacementRepository(reopened.database, ImmediateDispatchers), files, ImmediateDispatchers, clock)
        assertEquals("persist me", repo2.get(created.id).getOrThrow().title)
        reopened.close()
        provider = newProvider(dirs, clock) // so tearDown has something open to close
    }
}
