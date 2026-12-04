package com.ghostnotes.shared.data

import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.core.getOrThrow
import com.ghostnotes.shared.data.db.DatabaseProvider
import com.ghostnotes.shared.data.media.MediaFileStore
import com.ghostnotes.shared.data.repository.FileMediaRepository
import com.ghostnotes.shared.data.repository.SqlCollectionRepository
import com.ghostnotes.shared.data.repository.SqlGhostComposer
import com.ghostnotes.shared.data.repository.SqlGhostObjectRepository
import com.ghostnotes.shared.data.repository.SqlMapTileStore
import com.ghostnotes.shared.data.repository.SqlPlaceNameIndex
import com.ghostnotes.shared.data.repository.SqlPlacementRepository
import com.ghostnotes.shared.data.repository.SqlSavedLocationRepository
import com.ghostnotes.shared.data.repository.SqlSpatialPlacementService
import com.ghostnotes.shared.data.repository.SqlVisitRepository
import com.ghostnotes.shared.db.GhostDatabase
import com.ghostnotes.shared.domain.MemorySettings
import com.ghostnotes.shared.domain.ScriptedServer
import com.ghostnotes.shared.domain.testInfo
import com.ghostnotes.shared.domain.map.GeoBounds
import com.ghostnotes.shared.domain.map.LabelKind
import com.ghostnotes.shared.domain.map.MapStyle
import com.ghostnotes.shared.domain.map.MapTileService
import com.ghostnotes.shared.domain.map.OfflineRegionManager
import com.ghostnotes.shared.domain.map.PlaceName
import com.ghostnotes.shared.domain.map.RegionStatus
import com.ghostnotes.shared.domain.map.SourceTemplate
import com.ghostnotes.shared.domain.map.TileKey
import com.ghostnotes.shared.domain.map.TileOutcome
import com.ghostnotes.shared.domain.map.VectorTile
import com.ghostnotes.shared.domain.map.WebMercator
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.model.RichText
import com.ghostnotes.shared.domain.places.LocationCategory
import com.ghostnotes.shared.domain.places.NewSavedLocation
import com.ghostnotes.shared.domain.repository.ArPlacementDraft
import com.ghostnotes.shared.domain.repository.GhostDraft
import com.ghostnotes.shared.domain.repository.ReferenceDraft
import com.ghostnotes.shared.domain.settings.AppSettings
import com.ghostnotes.shared.domain.spatial.AnchorPersistence
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.domain.spatial.GeoFix
import com.ghostnotes.shared.domain.spatial.GeoMath
import com.ghostnotes.shared.domain.spatial.HitKind
import com.ghostnotes.shared.domain.spatial.LocationSource
import com.ghostnotes.shared.domain.spatial.MountStyle
import com.ghostnotes.shared.domain.spatial.PlacementConfidence
import com.ghostnotes.shared.domain.spatial.Pose
import com.ghostnotes.shared.domain.spatial.SpatialAnchorRef
import com.ghostnotes.shared.domain.spatial.SpatialPlatform
import com.ghostnotes.shared.domain.spatial.SpatialTransform
import com.ghostnotes.shared.domain.spatial.SurfaceKind
import com.ghostnotes.shared.domain.spatial.TrackingQuality
import com.ghostnotes.shared.domain.spatial.TrackingSnapshot
import com.ghostnotes.shared.domain.spatial.Vector3
import com.ghostnotes.shared.platform.AndroidHttpClient
import com.ghostnotes.shared.platform.Gzip
import com.ghostnotes.shared.platform.isGzip
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.io.files.Path
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.sql.DriverManager
import java.util.zip.GZIPOutputStream
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val here = GeoCoordinate(23.7808, 90.2792)

/** Downloads run on several threads; like the app's single SQLite connection, database work is serialised here. */
private val dbThread = java.util.concurrent.Executors.newSingleThreadExecutor().asCoroutineDispatcher()
private object SerialDb : com.ghostnotes.shared.core.DispatcherProvider {
    override val io: kotlinx.coroutines.CoroutineDispatcher = dbThread
    override val default: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Default
    override val main: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Unconfined
}

/** Phase 5 data layer on real SQLite (JDBC) and real files. */
class Phase5DataTest {
    private lateinit var dirs: TempDirectories
    private lateinit var provider: DatabaseProvider
    private lateinit var db: GhostDatabase
    private lateinit var objects: SqlGhostObjectRepository
    private lateinit var composer: SqlGhostComposer
    private lateinit var placements: SqlPlacementRepository
    private lateinit var places: SqlSavedLocationRepository
    private lateinit var visits: SqlVisitRepository
    private lateinit var collections: SqlCollectionRepository
    private lateinit var tiles: SqlMapTileStore
    private lateinit var names: SqlPlaceNameIndex
    private val clock = TestClock()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @BeforeTest
    fun setUp() {
        dirs = TempDirectories()
        provider = newProvider(dirs, clock)
        db = provider.database
        val files = MediaFileStore(dirs.media)
        placements = SqlPlacementRepository(db, ImmediateDispatchers)
        val media = FileMediaRepository(db, files, dirs, ImmediateDispatchers, clock, SequentialIds("m"))
        objects = SqlGhostObjectRepository(db, placements, files, ImmediateDispatchers, clock, SequentialIds("o"))
        composer = SqlGhostComposer(db, media, files, placements, ImmediateDispatchers, clock, SequentialIds("c"))
        places = SqlSavedLocationRepository(db, ImmediateDispatchers, clock, SequentialIds("loc"))
        visits = SqlVisitRepository(db, ImmediateDispatchers, SequentialIds("v"))
        collections = SqlCollectionRepository(db, ImmediateDispatchers, clock, SequentialIds("col"))
        tiles = SqlMapTileStore(db, MediaFileStore(Path(dirs.root, "maps")), SerialDb, clock)
        names = SqlPlaceNameIndex(db, SerialDb)
    }

    @AfterTest
    fun tearDown() {
        scope.cancel()
        provider.close()
        dirs.delete()
    }

    private suspend fun note(title: String = "Bench note") =
        composer.create(GhostDraft(GhostObjectType.TEXT, title, content = RichText("hello")), GeoFix(here, 4.0, timestampMillis = 1)).getOrThrow()

    @Test
    fun placesGroupsAndValidation() = runTest {
        val g = places.createGroup("Morning walks").getOrThrow()
        assertIs<AppResult.Err>(places.createGroup("morning WALKS"), "group names are unique, ignoring case")
        assertIs<AppResult.Err>(places.createGroup("  "))
        val p = places.create(NewSavedLocation("Tea stall", "By the lake", LocationCategory.FOOD, g.id, here, 35.0)).getOrThrow()
        assertEquals(listOf(p), places.observeAll().first())
        assertIs<AppResult.Err>(places.create(NewSavedLocation("", coordinate = here)))
        assertIs<AppResult.Err>(places.create(NewSavedLocation("Huge", coordinate = here, radiusM = 50_000.0)))
        assertIs<AppResult.Err>(places.create(NewSavedLocation("Orphan", coordinate = here, groupId = "missing")))

        clock.advance(1_000)
        val moved = places.update(p.copy(label = "Tea stall (north)", coordinate = GeoMath.destination(here, 0.0, 30.0), category = LocationCategory.NATURE)).getOrThrow()
        val stored = places.get(p.id).getOrThrow()
        assertEquals(moved, stored)
        assertEquals("Tea stall (north)", stored.label)
        assertTrue(stored.updatedAt > stored.createdAt)

        places.renameGroup(g.id, "Evening walks").getOrThrow()
        assertEquals("Evening walks", places.observeGroups().first().single().name)
        // Deleting a group keeps its places, ungrouped.
        places.deleteGroup(g.id).getOrThrow()
        assertNull(places.get(p.id).getOrThrow().groupId)
    }

    @Test
    fun visitsAndCascade() = runTest {
        val p = places.create(NewSavedLocation("Tea stall", coordinate = here)).getOrThrow()
        val v = visits.open(p.id, clock.now()).getOrThrow()
        assertEquals(listOf(v.id), visits.openVisits().map { it.id })
        clock.advance(60_000)
        visits.touch(v.id, clock.now()).getOrThrow()
        clock.advance(600_000)
        visits.close(v.id, clock.now()).getOrThrow()
        visits.open(p.id, clock.now()).getOrThrow()
        val list = visits.observeForLocation(p.id).first()
        assertEquals(2, list.size)
        assertEquals(660_000, list.last().durationMillis)
        assertEquals(2, visits.observeSummaries().first()[p.id]!!.count)
        assertEquals(1, visits.openVisits().size)
        // Deleting the place deletes its visit history (and nothing else).
        val ghost = note()
        places.delete(p.id).getOrThrow()
        assertTrue(visits.observeAll().first().isEmpty())
        assertNotNull(objects.get(ghost.id).getOrNull())
        visits.clearAll().getOrThrow()
    }

    @Test
    fun collectionsMembershipAndCascade() = runTest {
        val a = note("A")
        val b = note("B")
        val c = collections.create("Rooftop poems").getOrThrow()
        assertIs<AppResult.Err>(collections.create("rooftop poems"))
        collections.setMember(c.id, a.id, true).getOrThrow()
        collections.setMember(c.id, b.id, true).getOrThrow()
        collections.setMember(c.id, b.id, true).getOrThrow() // idempotent
        assertEquals(2, collections.observeAll().first().single().memberCount)
        assertEquals(mapOf(a.id to setOf(c.id), b.id to setOf(c.id)), collections.observeMemberships().first())
        collections.setMember(c.id, b.id, false).getOrThrow()
        assertEquals(setOf<String>(), collections.observeForObject(b.id).first())
        // Trashed ghosts are not counted; deleted ones leave the collection.
        objects.moveToTrash(a.id).getOrThrow()
        assertEquals(0, collections.observeAll().first().single().memberCount)
        objects.deletePermanently(a.id).getOrThrow()
        assertTrue(collections.observeMemberships().first().isEmpty())
        assertIs<AppResult.Err>(collections.setMember(c.id, GhostId("missing"), true))
        collections.rename(c.id, "Poems").getOrThrow()
        collections.delete(c.id).getOrThrow()
        assertNotNull(objects.get(b.id).getOrNull(), "deleting a collection keeps its ghosts")
    }

    @Test
    fun correctingTheGpsPositionKeepsTheArPlacement() = runTest {
        val obj = note()
        val geo = placements.observeForObject(obj.id).first().single()
        val service = SqlSpatialPlacementService(db, placements, FileMediaRepository(db, MediaFileStore(dirs.media), dirs, ImmediateDispatchers, clock, SequentialIds("m2")), ImmediateDispatchers, clock, SequentialIds("p"))
        val placed = service.save(
            ArPlacementDraft(
                objectId = obj.id, placementId = geo.id, fix = GeoFix(here, 4.0, timestampMillis = 1),
                anchor = SpatialAnchorRef(SpatialPlatform.ARCORE, AnchorPersistence.SESSION_ONLY, null, "s1"),
                transform = SpatialTransform(Pose(Vector3(0f, 0f, 0f)), Vector3.ONE, MountStyle.UPRIGHT),
                surface = SurfaceKind.HORIZONTAL_UPWARD,
                tracking = TrackingSnapshot(TrackingQuality.NORMAL, HitKind.PLANE),
                confidence = PlacementConfidence(0.9),
                references = listOf(ReferenceDraft(ByteArray(32) { it.toByte() }, 0.4f, Pose(), SurfaceKind.HORIZONTAL_UPWARD, 0.6f)),
                hintPhotoJpeg = null, userHint = null,
            ),
        ).getOrThrow()
        val target = GeoMath.destination(here, 45.0, 12.0)
        val fixed = composer.adjustGeoPosition(obj.id, target, 2.0).getOrThrow()
        assertEquals(target, fixed.geo.coordinate)
        assertEquals(LocationSource.MANUAL, fixed.geo.source)
        assertEquals(placed.anchor, fixed.anchor, "AR data is kept")
        assertEquals(placed.relocalization, fixed.relocalization)
        assertEquals(placed.confidence, fixed.confidence)
        // It is findable at the corrected position through the geohash index.
        assertTrue(com.ghostnotes.shared.domain.spatial.DiscoveryEngine(placements).nearby(target, 5.0).any { it.placement.id == fixed.id })
        // A big jump is a move, not a correction.
        assertIs<AppResult.Err>(composer.adjustGeoPosition(obj.id, GeoMath.destination(here, 0.0, 5_000.0), 2.0))
        assertIs<AppResult.Err>(composer.adjustGeoPosition(GhostId("missing"), here, 2.0))
    }

    @Test
    fun tileStoreLruRespectsOfflineAreas() = runTest {
        val src = MapTileService.SOURCE_ID
        val a = TileKey(14, 1, 1); val b = TileKey(14, 1, 2); val c = TileKey(14, 1, 3)
        tiles.write(src, a, ByteArray(1_000)); clock.advance(10)
        tiles.write(src, b, ByteArray(1_000)); clock.advance(10)
        tiles.write(src, c, ByteArray(1_000))
        assertEquals(1_000, tiles.read(src, a)!!.bytes.size)
        assertEquals(3, tiles.usage().tiles)
        // b is in a downloaded area: never evicted.
        val region = com.ghostnotes.shared.domain.map.OfflineRegion("r1", "Home", GeoBounds(0.0, 0.0, 1.0, 1.0), 14, 14, 1, 1, 1_000, RegionStatus.COMPLETE, null, clock.now(), clock.now())
        tiles.createRegion(region, listOf(b))
        assertEquals(1, tiles.usage().pinnedTiles)
        assertEquals(1, tiles.trim(1_000))
        assertNull(tiles.read(src, a), "the oldest unpinned tile went")
        assertNotNull(tiles.read(src, b))
        assertNotNull(tiles.read(src, c))
        assertEquals(1, tiles.clearUnpinned())
        assertNotNull(tiles.read(src, b), "clearing the cache keeps downloaded areas")
        assertFalse(File(dirs.root.toString(), "maps/$src/14/1/3.mvt").exists(), "files are deleted with their rows")
        // Deleting the area turns its tiles back into evictable cache.
        tiles.deleteRegion("r1")
        assertEquals(0, tiles.usage().pinnedTiles)
        assertEquals(1, tiles.trim(0))
        // A file removed behind our back is forgotten instead of crashing.
        tiles.write(src, a, ByteArray(10))
        File(dirs.root.toString(), "maps/$src/14/1/1.mvt").delete()
        assertNull(tiles.read(src, a))
        assertEquals(0, tiles.usage().tiles)
    }

    /** Regression: files with the same name in different folders used to share one temp file. */
    @Test
    fun parallelAtomicWritesOfSameNamedFilesKeepTheirOwnBytes(): Unit = runBlocking {
        val files = MediaFileStore(Path(dirs.root, "maps"))
        val paths = (0 until 60).map { "src/${10 + it % 5}/$it/7.mvt" } // every file is called 7.mvt
        paths.mapIndexed { i, p -> scope.async(Dispatchers.IO) { files.writeAtomically(p, ByteArray(500 + i) { i.toByte() }) } }.awaitAll()
        paths.forEachIndexed { i, p ->
            val b = files.read(p)
            assertEquals(500 + i, b.size)
            assertTrue(b.all { it == i.toByte() }, "$p has its own bytes")
        }
    }

    @Test
    fun placeNamesForOfflineSearch() = runTest {
        names.add(listOf(PlaceName("Gabtoli", LabelKind.VILLAGE, here), PlaceName("Gabtoli", LabelKind.VILLAGE, here), PlaceName("100% Café_1", LabelKind.POI, here)))
        assertEquals(2, names.count(), "the same name at the same spot is stored once")
        assertEquals(listOf("Gabtoli"), names.search("abto").map { it.name })
        assertEquals(listOf("100% Café_1"), names.search("0% c").map { it.name }, "% and _ are literal")
        assertTrue(names.search("_").single().name.contains('_'))
        assertTrue(names.search("zzz").isEmpty())
    }

    @Test
    fun realOpenFreeMapTileDecodesAndStyles() {
        val bytes = javaClass.getResource("/tiles/14-12300-7077.pbf")!!.readBytes()
        val tile = VectorTile.decode(bytes)
        val layers = tile.layers.map { it.name }.toSet()
        assertTrue(layers.containsAll(setOf("transportation", "building", "water")), "$layers")
        val key = TileKey(14, 12300, 7077)
        val styled = MapStyle.style(key, tile)
        assertTrue(styled.buckets.any { it.first.id.startsWith("road-") })
        assertTrue(styled.buckets.first { it.first.id == "building" }.second.size > 50, "a dense Dhaka tile has many buildings")
        // Labels come back to real positions inside this tile.
        val bounds = key.bounds
        assertTrue(styled.labels.isNotEmpty())
        assertTrue(styled.labels.all { bounds.contains(WebMercator.toGeo(it.world)) })
    }

    @Test
    fun gzipRoundTrip() {
        val raw = javaClass.getResource("/tiles/14-12300-7077.pbf")!!.readBytes()
        val gz = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(raw) } }.toByteArray()
        assertTrue(isGzip(gz))
        assertFalse(isGzip(raw))
        assertTrue(raw.contentEquals(Gzip.gunzip(gz)))
    }

    private fun service(online: Boolean, http: com.ghostnotes.shared.platform.HttpClient, settings: MemorySettings = MemorySettings(AppSettings(mapOnlineTiles = online))) =
        MapTileService(tiles, http, settings, names, testInfo, SerialDb, scope, clock = clock)

    @Test
    fun offlineAreaDownloadWithinPolicy(): Unit = runBlocking {
        val tileBytes = javaClass.getResource("/tiles/14-12300-7077.pbf")!!.readBytes()
        val http = ScriptedServer(tile = tileBytes, delayMs = 5)
        val settings = MemorySettings(AppSettings(mapOnlineTiles = true))
        val svc = service(true, http, settings)
        val manager = OfflineRegionManager(svc, tiles, settings, scope, clock, SequentialIds("r"))
        val area = WebMercator.boundsAround(here, 1_500.0)

        val est = manager.estimate(area, 11)
        assertTrue(est.ok, est.problem)
        // A whole country at street level is refused before anything is fetched.
        val huge = manager.estimate(GeoBounds(20.5, 88.0, 26.6, 92.7), 8)
        assertFalse(huge.ok)
        assertTrue(huge.tiles > OfflineRegionManager.MAX_TILES)
        assertIs<AppResult.Err>(manager.start("Bangladesh", GeoBounds(20.5, 88.0, 26.6, 92.7), 8))
        assertIs<AppResult.Err>(manager.start("", area, 11))

        val region = manager.start("Home area", area, 11).getOrThrow()
        waitFor { manager.progress.value[region.id]?.running == false }
        val done = tiles.region(region.id)!!
        assertEquals(RegionStatus.COMPLETE, done.status, done.message)
        assertEquals(est.tiles, done.tileCount)
        assertEquals(done.tileCount, done.downloadedCount)
        assertEquals(done.tileCount.toLong() * tileBytes.size, done.bytes)
        assertNotNull(done.completedAt)
        assertTrue(http.maxInFlight in 1..MapTileService.MAX_PARALLEL, "at most 4 requests at once (${http.maxInFlight})")
        assertEquals(done.tileCount.toLong(), tiles.usage().pinnedTiles)

        // Offline afterwards: every tile of the area comes from the device.
        settings.update { it.copy(mapOnlineTiles = false) }
        http.online = false
        val before = http.requests
        for (key in WebMercator.tilesIn(area, 14)) assertIs<TileOutcome.Ready>(svc.styled(key))
        assertEquals(before, http.requests)
        assertTrue(names.count() > 0, "names from the area are searchable offline")
    }

    @Test
    fun interruptedDownloadPausesAndResumes(): Unit = runBlocking {
        val http = ScriptedServer(online = false)
        val settings = MemorySettings(AppSettings(mapOnlineTiles = true))
        tiles.saveSourceTemplate(MapTileService.SOURCE_ID, SourceTemplate("https://tiles.example/planet/v1/{z}/{x}/{y}.pbf", clock.now().toEpochMilliseconds()))
        val svc = service(true, http, settings)
        val manager = OfflineRegionManager(svc, tiles, settings, scope, clock, SequentialIds("r"))
        val region = manager.start("Park", WebMercator.boundsAround(here, 600.0), 13).getOrThrow()
        waitFor { manager.progress.value[region.id]?.running == false }
        val paused = tiles.region(region.id)!!
        assertEquals(RegionStatus.PAUSED, paused.status)
        assertTrue(paused.message!!.contains("could not be reached"))

        http.online = true
        clock.advance(60_000) // past the offline back-off
        manager.resume(region.id).getOrThrow()
        waitFor { tiles.region(region.id)!!.status == RegionStatus.COMPLETE }
        // Deleting it unpins the tiles.
        manager.delete(region.id).getOrThrow()
        assertEquals(0, tiles.usage().pinnedTiles)
        // A download that was running when the app closed is never left "downloading".
        val stuck = com.ghostnotes.shared.domain.map.OfflineRegion("x", "Stuck", GeoBounds(0.0, 0.0, 0.1, 0.1), 10, 10, 1, 0, 0, RegionStatus.DOWNLOADING, null, clock.now(), null)
        tiles.createRegion(stuck, listOf(TileKey(10, 512, 511)))
        manager.markInterrupted()
        assertEquals(RegionStatus.PAUSED, tiles.region("x")!!.status)
    }

    @Test
    fun androidHttpClientAgainstALocalServer(): Unit = runBlocking {
        val server = com.sun.net.httpserver.HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var userAgent: String? = null
        server.createContext("/tile") { ex ->
            userAgent = ex.requestHeaders.getFirst("User-Agent")
            val body = byteArrayOf(1, 2, 3)
            ex.sendResponseHeaders(200, body.size.toLong()); ex.responseBody.use { it.write(body) }
        }
        server.createContext("/missing") { ex -> ex.sendResponseHeaders(404, -1); ex.close() }
        server.start()
        try {
            val client = AndroidHttpClient()
            val base = "http://127.0.0.1:${server.address.port}"
            val ok = client.get("$base/tile", mapOf("User-Agent" to "GhostNotes/test")).getOrThrow()
            assertEquals(200, ok.status)
            assertTrue(byteArrayOf(1, 2, 3).contentEquals(ok.body))
            assertEquals("GhostNotes/test", userAgent)
            assertEquals(404, client.get("$base/missing").getOrThrow().status)
            val down = client.get("http://127.0.0.1:1/nothing", timeoutMillis = 2_000)
            assertIs<AppError.Network>((down as AppResult.Err).error)
            assertIs<AppError.Validation>((client.get("http://example.com/") as AppResult.Err).error, "plain http is refused")
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun migratesAVersion3DatabaseKeepingData() {
        provider.close()
        val dbFile = File(dirs.databaseFile.toString())
        dbFile.delete()
        // The v3 schema snapshot, with a user row in it.
        File("src/commonMain/sqldelight/databases/3.db").copyTo(dbFile, overwrite = true)
        DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}").use { c ->
            c.createStatement().use { s ->
                s.execute("PRAGMA user_version = 3")
                s.execute("INSERT INTO ghost_object(id, type, title, description, content_json, content_version, created_at, updated_at, is_favorite, is_archived, trashed_at, style_json) VALUES ('old', 'text', 'From Phase 4', '', '{\"kind\":\"plain_text\",\"text\":\"hi\"}', 1, 1, 1, 0, 0, NULL, '{}')")
            }
        }
        val migrated = newProvider(dirs, clock)
        try {
            val d = migrated.database
            assertEquals("From Phase 4", d.ghostObjectQueries.selectById("old").executeAsOne().title)
            assertEquals(0, d.placesQueries.countLocations().executeAsOne())
            assertEquals(0, d.mapTilesQueries.countRegions().executeAsOne())
            assertEquals(0, d.collectionsQueries.countCollections().executeAsOne())
            assertEquals(GhostDatabase.Schema.version, DatabaseProvider.readUserVersion(dirs.databaseFile), "migrated to the current schema")
            assertTrue(File(dirs.root.toString(), "backups").listFiles()!!.any { it.name.startsWith("ghostnotes-v3-") }, "backed up before migrating")
        } finally {
            migrated.close()
        }
    }

    private suspend fun waitFor(timeoutMs: Long = 20_000, condition: suspend () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!condition()) {
            if (System.currentTimeMillis() > end) error("timed out")
            delay(20)
        }
    }
}
