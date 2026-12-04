package com.ghostnotes.shared.data

import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.core.getOrThrow
import com.ghostnotes.shared.data.db.DatabaseProvider
import com.ghostnotes.shared.data.media.MediaFileStore
import com.ghostnotes.shared.data.media.MediaMaintenance
import com.ghostnotes.shared.data.repository.FileMediaRepository
import com.ghostnotes.shared.data.repository.SqlCustomBrushRepository
import com.ghostnotes.shared.data.repository.SqlGhostComposer
import com.ghostnotes.shared.data.repository.SqlGhostObjectRepository
import com.ghostnotes.shared.data.repository.SqlModelAssetRepository
import com.ghostnotes.shared.data.repository.SqlPlacementRepository
import com.ghostnotes.shared.data.repository.SqlSavedLocationRepository
import com.ghostnotes.shared.data.repository.SqlTrailRepository
import com.ghostnotes.shared.db.GhostDatabase
import com.ghostnotes.shared.domain.TestModels
import com.ghostnotes.shared.domain.creative.AudioPrograms
import com.ghostnotes.shared.domain.model.Audio
import com.ghostnotes.shared.domain.model.AudioClip
import com.ghostnotes.shared.domain.model.BrushTip
import com.ghostnotes.shared.domain.model.CustomBrush
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.model.MediaKind
import com.ghostnotes.shared.domain.model.Model3D
import com.ghostnotes.shared.domain.model.TimeRange
import com.ghostnotes.shared.domain.places.NewSavedLocation
import com.ghostnotes.shared.domain.repository.DraftMedia
import com.ghostnotes.shared.domain.repository.GhostDraft
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.domain.spatial.GeoFix
import com.ghostnotes.shared.domain.spatial.GeoMath
import com.ghostnotes.shared.domain.special.ProtectionService
import com.ghostnotes.shared.domain.special.VaultSession
import com.ghostnotes.shared.domain.trails.CheckinMethod
import com.ghostnotes.shared.domain.trails.StopChallenge
import com.ghostnotes.shared.domain.trails.StopDetails
import com.ghostnotes.shared.domain.trails.StopHint
import com.ghostnotes.shared.domain.trails.StopInput
import com.ghostnotes.shared.domain.trails.TrailAnswers
import com.ghostnotes.shared.domain.trails.TrailCover
import com.ghostnotes.shared.domain.trails.TrailEvent
import com.ghostnotes.shared.domain.trails.TrailInput
import com.ghostnotes.shared.domain.trails.TrailKind
import com.ghostnotes.shared.domain.trails.TrailPlayService
import com.ghostnotes.shared.domain.trails.TrailReward
import com.ghostnotes.shared.domain.trails.TrailSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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

/** Phase 8 data layer on real SQLite (JDBC) and real files. */
class Phase8DataTest {
    private lateinit var dirs: TempDirectories
    private lateinit var provider: DatabaseProvider
    private lateinit var db: GhostDatabase
    private lateinit var files: MediaFileStore
    private lateinit var media: FileMediaRepository
    private lateinit var objects: SqlGhostObjectRepository
    private lateinit var composer: SqlGhostComposer
    private lateinit var placements: SqlPlacementRepository
    private lateinit var places: SqlSavedLocationRepository
    private lateinit var trails: SqlTrailRepository
    private lateinit var models: SqlModelAssetRepository
    private val clock = TestClock()
    private val home = GeoCoordinate(23.7808, 90.2792)

    @BeforeTest
    fun setUp() {
        dirs = TempDirectories()
        provider = newProvider(dirs, clock)
        db = provider.database
        files = MediaFileStore(dirs.media)
        placements = SqlPlacementRepository(db, ImmediateDispatchers)
        media = FileMediaRepository(db, files, dirs, ImmediateDispatchers, clock, SequentialIds("m"), VaultSession(dirs, null, null))
        objects = SqlGhostObjectRepository(db, placements, files, ImmediateDispatchers, clock, SequentialIds("o"))
        composer = SqlGhostComposer(db, media, files, placements, ImmediateDispatchers, clock, SequentialIds("c"))
        places = SqlSavedLocationRepository(db, ImmediateDispatchers, clock, SequentialIds("p"))
        trails = SqlTrailRepository(db, media, files, ImmediateDispatchers, clock, SequentialIds("t"))
        models = SqlModelAssetRepository(db, media, files, ImmediateDispatchers, clock, SequentialIds("model"))
    }

    @AfterTest
    fun tearDown() {
        provider.close()
        dirs.delete()
    }

    private fun near(m: Double, bearing: Double = 0.0) = GeoMath.destination(home, bearing, m)
    private fun fix(c: GeoCoordinate, acc: Double = 4.0) = GeoFix(c, acc, timestampMillis = 1)
    private fun jpeg() = DraftMedia("new:cover", MediaKind.IMAGE, ByteArray(300) { it.toByte() }, "image/jpeg", "jpg")
    private fun fileOf(assetId: String): File = File(dirs.media.toString(), db.mediaAssetQueries.selectById(assetId).executeAsOne().relative_path)

    // ───────────────────────────── Trails ─────────────────────────────

    @Test
    fun trailsOwnTheirFilesAndKeepThemConsistent() = runBlocking<Unit> {
        val t = trails.create(TrailInput(TrailKind.TRAIL, "River walk", cover = TrailCover.Image("new:cover")), listOf(jpeg())).getOrThrow()
        val coverId = (t.cover as TrailCover.Image).assetId
        assertFalse(coverId.startsWith("new:"))
        assertEquals("trail:${t.id}", db.mediaAssetQueries.selectById(coverId).executeAsOne().owner_ref)
        assertTrue(fileOf(coverId).exists())

        // The startup sweep never removes owned files, even when they are old and attached to no ghost.
        clock.advance(48 * 3_600_000L)
        MediaMaintenance(db, files, clock).sweep()
        assertTrue(fileOf(coverId).exists(), "owned files are kept by the sweep")

        // A stop with a hint picture.
        val s1 = trails.addStop(t.id, StopInput("Bridge", coordinate = near(50.0), details = StopDetails(clue = "Iron and water", hint = StopHint(imageAssetId = "new:hint"))),
            listOf(DraftMedia("new:hint", MediaKind.IMAGE, ByteArray(100) { 7 }, "image/jpeg", "jpg"))).getOrThrow()
        val hintId = s1.details.hint!!.imageAssetId!!
        val hintFile = fileOf(hintId)
        val s2 = trails.addStop(t.id, StopInput("Tea stall", coordinate = near(150.0))).getOrThrow()
        val s3 = trails.addStop(t.id, StopInput("Bench", coordinate = near(250.0))).getOrThrow()
        assertEquals(listOf(0, 1, 2), trails.bundle(t.id).getOrThrow().stops.map { it.position })

        // Reorder and delete renumber positions.
        trails.moveStop(s3.id, up = true).getOrThrow()
        assertEquals(listOf("Bridge", "Bench", "Tea stall"), trails.bundle(t.id).getOrThrow().stops.map { it.title })
        trails.deleteStop(s1.id).getOrThrow()
        assertEquals(listOf(0, 1), trails.bundle(t.id).getOrThrow().stops.map { it.position })
        assertFalse(hintFile.exists(), "the hint picture went with its stop")

        // Replacing the cover deletes the old picture after the save; a picture owned by something else is refused.
        val oldCoverFile = fileOf(coverId)
        val updated = trails.update(t.id, TrailInput(TrailKind.TREASURE_HUNT, "River hunt", cover = TrailCover.Image("new:cover")), listOf(jpeg())).getOrThrow()
        assertTrue((updated.cover as TrailCover.Image).assetId != coverId)
        assertTrue(fileOf((updated.cover as TrailCover.Image).assetId).exists())
        assertNull(db.mediaAssetQueries.selectById(coverId).executeAsOneOrNull(), "the old cover is gone")
        assertFalse(oldCoverFile.exists(), "and its file")
        val other = trails.create(TrailInput(TrailKind.TRAIL, "Other", cover = TrailCover.Image("new:cover")), listOf(jpeg())).getOrThrow()
        assertIs<AppResult.Err>(trails.update(t.id, TrailInput(TrailKind.TRAIL, "Steal", cover = other.cover)))

        // Duplicate copies stops and files (new ids).
        val copy = trails.duplicate(t.id).getOrThrow()
        assertEquals("River hunt (copy)", copy.title)
        assertEquals(2, trails.bundle(copy.id).getOrThrow().stops.size)
        assertTrue((copy.cover as TrailCover.Image).assetId != (updated.cover as TrailCover.Image).assetId)

        // Deleting removes stops, runs and owned files; ghosts and places are untouched.
        val coverFile = fileOf((updated.cover as TrailCover.Image).assetId)
        trails.startRun(t.id).getOrThrow()
        trails.delete(t.id).getOrThrow()
        assertFalse(coverFile.exists())
        assertEquals(0, db.trailsQueries.selectStops(t.id).executeAsList().size)
        assertEquals(0, db.mediaAssetQueries.selectForOwner("trail:${t.id}").executeAsList().size)
        assertEquals(2L, db.trailsQueries.countTrails().executeAsOne())
    }

    @Test
    fun runsRecordArrivalsCompletionAndReplays() = runBlocking<Unit> {
        val t = trails.create(TrailInput(TrailKind.TRAIL, "Loop")).getOrThrow()
        val a = trails.addStop(t.id, StopInput("A", coordinate = near(20.0))).getOrThrow()
        val b = trails.addStop(t.id, StopInput("B", coordinate = near(80.0))).getOrThrow()
        val r1 = trails.startRun(t.id).getOrThrow()
        trails.arrive(r1.id, a.id, CheckinMethod.GPS, 3.0).getOrThrow()
        clock.advance(5_000)
        trails.arrive(r1.id, a.id, CheckinMethod.MANUAL, 1.0).getOrThrow()
        val c = trails.checkins(r1.id).single()
        assertEquals(CheckinMethod.GPS, c.method, "the first arrival is kept")
        assertFalse(trails.complete(r1.id, a.id, CheckinMethod.GPS, 3.0).getOrThrow())
        clock.advance(60_000)
        assertTrue(trails.complete(r1.id, b.id, CheckinMethod.GPS, 2.0).getOrThrow(), "the last stop finishes the run")
        val finished = trails.runs(t.id).single()
        assertNotNull(finished.finishedAt)
        assertEquals(65_000L, finished.durationMs)
        assertIs<AppResult.Err>(trails.arrive(r1.id, a.id, CheckinMethod.GPS, null), "a finished run takes no more check-ins")

        // Replay: a new run; starting again abandons an unfinished one.
        val r2 = trails.startRun(t.id).getOrThrow()
        trails.useHint(r2.id, a.id).getOrThrow(); trails.useHint(r2.id, a.id).getOrThrow()
        trails.recordAttempt(r2.id, a.id).getOrThrow()
        assertEquals(1, trails.runs(t.id).first { it.id == r2.id }.hintsUsed, "hints count once per stop")
        assertEquals(1, trails.checkins(r2.id).single().attempts)
        val r3 = trails.startRun(t.id).getOrThrow()
        assertNotNull(trails.runs(t.id).first { it.id == r2.id }.abandonedAt)
        assertTrue(trails.runs(t.id).first { it.id == r3.id }.isActive)
        trails.deleteRun(r1.id).getOrThrow()
        assertEquals(2, trails.runs(t.id).size)
        val empty = trails.create(TrailInput(TrailKind.TRAIL, "Empty")).getOrThrow()
        assertIs<AppResult.Err>(trails.startRun(empty.id), "a trail without stops cannot start")
    }

    @Test
    fun thePlayServiceUnlocksByLocationAndChecksChallenges() = runBlocking<Unit> {
        val bench = composer.create(GhostDraft(GhostObjectType.TEXT, "Bench note", content = com.ghostnotes.shared.domain.model.RichText("hi")), fix(near(300.0, 90.0))).getOrThrow()
        val place = places.create(NewSavedLocation("Tea stall", coordinate = near(200.0, 180.0))).getOrThrow()
        val riddle = TrailAnswers.riddle("What has keys but cannot open locks?", listOf("a piano"), salt = "x", answerHint = "music")
        val t = trails.create(TrailInput(TrailKind.TREASURE_HUNT, "Hunt", settings = TrailSettings.defaultsFor(TrailKind.TREASURE_HUNT).copy(reward = TrailReward("Treasure", "Well done")))).getOrThrow()
        val s1 = trails.addStop(t.id, StopInput("Gate", coordinate = near(100.0), details = StopDetails(challenge = riddle))).getOrThrow()
        val s2 = trails.addStop(t.id, StopInput("Stall", placeId = place.id, coordinate = null, details = StopDetails(challenge = StopChallenge.Task("Order a tea")))).getOrThrow()
        val s3 = trails.addStop(t.id, StopInput("Bench", objectId = bench.id.value, coordinate = near(1.0), details = StopDetails(challenge = StopChallenge.FindInAr()))).getOrThrow()
        val play = TrailPlayService(trails, placements, places, clock)
        val events = ArrayList<TrailEvent>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        scope.launch { play.events.collect { events += it } }
        try {
            val run = trails.startRun(t.id).getOrThrow()
            // Far away: nothing. Then at the gate, but with a hopeless fix: nothing either.
            play.onFix(fix(home))
            play.onFix(fix(near(100.0), acc = 150.0))
            assertTrue(trails.checkins(run.id).isEmpty())
            // At the gate: arrival, the riddle is pending.
            play.onFix(fix(near(95.0)))
            assertEquals(1, trails.checkins(run.id).size)
            assertNull(trails.checkins(run.id).single().completedAt)
            assertIs<TrailEvent.Arrived>(events.last())
            // The second stop cannot be reached before the first is found (ordered), even standing there.
            play.onFix(fix(near(200.0, 180.0)))
            assertEquals(1, trails.checkins(run.id).size)
            // Manual check-in is off for hunts by default.
            assertIs<AppResult.Err>(play.checkInManually(run.id, s2.id))
            // Wrong, then right.
            assertEquals(false, play.answer(run.id, s1.id, "a door").getOrThrow())
            assertIs<TrailEvent.WrongAnswer>(events.last())
            assertEquals(true, play.answer(run.id, s1.id, "A PIANO").getOrThrow())
            assertIs<TrailEvent.Found>(events.last())
            assertEquals(1, trails.checkins(run.id).single().attempts)
            // The stall follows its saved place's position.
            play.onFix(fix(near(198.0, 180.0)))
            assertIs<AppResult.Err>(play.answer(run.id, s2.id, "x"), "a task is not a riddle")
            play.confirm(run.id, s2.id).getOrThrow()
            // The bench: found in AR (the ghost is placed there); GPS alone only arrives.
            play.onGhostFoundInAr(bench.id.value)
            val done = trails.runs(t.id).single()
            assertNotNull(done.finishedAt, "the hunt is complete")
            val completed = events.filterIsInstance<TrailEvent.Completed>().single()
            assertEquals("Treasure", completed.reward?.title)
            assertEquals(CheckinMethod.AR, trails.checkins(run.id).first { it.stopId == s3.id }.method)
        } finally {
            scope.cancel()
        }
    }

    // ───────────────────────────── Brushes, audio ─────────────────────────────

    @Test
    fun customBrushLibrary() = runBlocking<Unit> {
        val repo = SqlCustomBrushRepository(db, ImmediateDispatchers, clock, SequentialIds("b"))
        val b = repo.save("  Leafy ", CustomBrush(tip = BrushTip.LEAF, spacing = 99f, scatter = 1.2f)).getOrThrow()
        assertEquals("Leafy", b.name)
        assertEquals(3f, b.brush.spacing, "saved sanitised")
        repo.update(b.id, "Leaves", b.brush.copy(glow = true)).getOrThrow()
        val all = repo.observeAll().first()
        assertEquals("Leaves", all.single().name)
        assertTrue(all.single().brush.glow)
        assertIs<AppResult.Err>(repo.save(" ", CustomBrush()))
        repo.delete(b.id).getOrThrow()
        assertTrue(repo.observeAll().first().isEmpty())
    }

    @Test
    fun multiClipAudioIsSavedWithAllItsFiles() = runBlocking<Unit> {
        fun clip(key: String, dur: Long) = AudioClip(key.removePrefix("new:"), key, "audio/mp4", dur, "Clip $key")
        val clips = listOf(clip("new:a", 4_000), clip("new:b", 2_000).copy(cuts = listOf(TimeRange(500, 900)), gain = 0.6f, fadeInMs = 200))
        val content = AudioPrograms.compose(clips, listOf(com.ghostnotes.shared.domain.model.AudioMarker("m", 1_000, "bird")), 1.25f, true)
        val obj = composer.create(GhostDraft(GhostObjectType.AUDIO, "Dawn", content = content, media = listOf(
            DraftMedia("new:a", MediaKind.AUDIO, ByteArray(400) { 1 }, "audio/mp4", "m4a"),
            DraftMedia("new:b", MediaKind.AUDIO, ByteArray(200) { 2 }, "audio/mp4", "m4a"),
        ))).getOrThrow()
        val saved = obj.content as Audio
        assertEquals(2, saved.clips.size)
        assertTrue(saved.clips.none { it.assetId.startsWith("new:") })
        assertEquals(saved.clips[0].assetId, saved.audioAssetId)
        assertEquals(2, db.mediaAssetQueries.selectForObject(obj.id.value).executeAsList().size)
        assertEquals(1.25f, saved.speed); assertTrue(saved.loop)
        assertEquals(5_600L, AudioPrograms.totalMs(saved))
        // Duplicating copies both recordings.
        val dup = composer.duplicate(obj.id).getOrThrow().content as Audio
        assertEquals(2, dup.clips.map { it.assetId }.toSet().size)
        assertTrue(dup.clips.map { it.assetId }.toSet().intersect(saved.clips.map { it.assetId }.toSet()).isEmpty())
        // Invalid edits are refused by the data layer.
        val bad = saved.copy(clips = saved.clips.map { it.copy(cuts = listOf(TimeRange(0, it.durationMs))) })
        assertIs<AppResult.Err>(composer.update(obj.id, GhostDraft(GhostObjectType.AUDIO, "Dawn", content = bad)))
        assertIs<AppResult.Err>(composer.update(obj.id, GhostDraft(GhostObjectType.AUDIO, "Dawn", content = saved.copy(speed = 4f))))
    }

    // ───────────────────────────── 3D model library ─────────────────────────────

    @Test
    fun modelLibraryImportsUsageAndDeletion() = runBlocking<Unit> {
        val asset = models.import("Lantern_cube.glb", TestModels.cubeGlb()).getOrThrow()
        assertEquals("Lantern cube", asset.name)
        assertEquals(12, asset.info.triangles)
        assertEquals(1, asset.info.textures)
        assertEquals(1f, asset.info.extentY, 1e-4f)
        assertEquals("model:${asset.id}", db.mediaAssetQueries.selectById(asset.fileAssetId).executeAsOne().owner_ref)
        assertEquals(TestModels.cubeGlb().size, models.bytes(asset.id).getOrThrow().size)

        // A broken file never enters the library.
        val before = db.mediaAssetQueries.totals().executeAsOne().files
        assertIs<AppResult.Err>(models.import("broken.glb", "glTF-not-really".encodeToByteArray()))
        assertEquals(before, db.mediaAssetQueries.totals().executeAsOne().files)

        // In use: deletion is refused until the ghost is gone (the trash counts).
        val ghost = composer.create(GhostDraft(GhostObjectType.MODEL_3D, "Lantern", content = Model3D(modelId = asset.id))).getOrThrow()
        assertEquals(1, models.observeUsage().first()[asset.id])
        objects.moveToTrash(ghost.id).getOrThrow()
        assertIs<AppResult.Err>(models.delete(asset.id))
        objects.deletePermanently(ghost.id).getOrThrow()
        models.rename(asset.id, "Paper lantern").getOrThrow()
        assertEquals("Paper lantern", models.get(asset.id).getOrThrow().name)
        val file = fileOf(asset.fileAssetId)
        assertTrue(file.exists())
        models.delete(asset.id).getOrThrow()
        assertFalse(file.exists())
        assertTrue(models.observeAll().first().isEmpty())
    }

    @Test
    fun aPasswordProtected3dGhostKeepsItsModel() = runBlocking<Unit> {
        val asset = models.import("obj-model.obj", "v 0 0 0\nv 1 0 0\nv 0 1 0\nf 1 2 3\n".encodeToByteArray()).getOrThrow()
        val ghost = composer.create(GhostDraft(GhostObjectType.MODEL_3D, "Secret shape", content = Model3D(modelId = asset.id))).getOrThrow()
        val session = VaultSession(dirs, null, null)
        ProtectionService(objects, composer, media, session, ImmediateDispatchers, iterations = 1_000).protect(ghost.id, "pass-word").getOrThrow()
        val err = models.delete(asset.id)
        assertIs<AppResult.Err>(err)
        assertTrue(err.error.message.contains("password-protected"))
    }

    // ───────────────────────────── Migration ─────────────────────────────

    @Test
    fun migratesAVersion6DatabaseKeepingData() {
        provider.close()
        val dbFile = File(dirs.databaseFile.toString())
        dbFile.delete()
        File("src/commonMain/sqldelight/databases/6.db").copyTo(dbFile, overwrite = true)
        DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}").use { c ->
            c.createStatement().use { s ->
                s.execute("PRAGMA user_version = 6")
                s.execute("INSERT INTO ghost_object(id, type, title, description, content_json, content_version, created_at, updated_at, is_favorite, is_archived, trashed_at, style_json, last_opened_at, special_json) VALUES ('old', 'audio', 'From Phase 7', '', '{\"kind\":\"audio\",\"audioAssetId\":\"a1\",\"mimeType\":\"audio/mp4\",\"durationMs\":4000,\"trimStartMs\":0,\"trimEndMs\":4000}', 1, 1, 1, 0, 0, NULL, '{}', NULL, '{}')")
                s.execute("INSERT INTO media_asset(id, object_id, kind, relative_path, mime_type, size_bytes, sha256, created_at) VALUES ('a1', 'old', 'audio', 'audio/a1.m4a', 'audio/mp4', 10, 'x', 1)")
            }
        }
        val migrated = newProvider(dirs, clock)
        try {
            val d = migrated.database
            val row = d.ghostObjectQueries.selectById("old").executeAsOne()
            val audio = decodeContent(row.content_json) as Audio
            assertEquals(1, audio.allClips.size, "a Phase 7 recording reads as one clip")
            assertEquals(1f, audio.speed)
            assertNull(d.mediaAssetQueries.selectById("a1").executeAsOne().owner_ref)
            assertEquals(0L, d.trailsQueries.countTrails().executeAsOne())
            assertEquals(0L, d.customBrushQueries.countBrushes().executeAsOne())
            assertEquals(0L, d.modelAssetQueries.countModels().executeAsOne())
            assertEquals(8L, com.ghostnotes.shared.db.GhostDatabase.Schema.version)
            assertEquals(GhostDatabase.Schema.version, DatabaseProvider.readUserVersion(dirs.databaseFile))
            assertTrue(File(dirs.root.toString(), "backups").listFiles()!!.any { it.name.startsWith("ghostnotes-v6-") }, "backed up before migrating")
        } finally {
            migrated.close()
        }
    }
}
