package com.ghostnotes.shared.data

import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.core.getOrThrow
import com.ghostnotes.shared.data.db.DatabaseProvider
import com.ghostnotes.shared.data.media.MediaFileStore
import com.ghostnotes.shared.data.media.MediaMaintenance
import com.ghostnotes.shared.data.repository.FileMediaRepository
import com.ghostnotes.shared.data.repository.SqlGhostComposer
import com.ghostnotes.shared.data.repository.SqlGhostObjectRepository
import com.ghostnotes.shared.data.repository.SqlPlacementRepository
import com.ghostnotes.shared.data.repository.SqlStylePresetRepository
import com.ghostnotes.shared.db.GhostDatabase
import com.ghostnotes.shared.domain.model.Audio
import com.ghostnotes.shared.domain.model.Drawing
import com.ghostnotes.shared.domain.model.GhostContent
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.model.MediaIntegrity
import com.ghostnotes.shared.domain.model.MediaKind
import com.ghostnotes.shared.domain.model.ObjectStyle
import com.ghostnotes.shared.domain.model.Photo
import com.ghostnotes.shared.domain.model.RichText
import com.ghostnotes.shared.domain.model.ShadowStyle
import com.ghostnotes.shared.domain.model.Sticker
import com.ghostnotes.shared.domain.repository.DraftMedia
import com.ghostnotes.shared.domain.repository.GhostDraft
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.domain.spatial.GeoFix
import com.ghostnotes.shared.domain.spatial.PlacementStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import java.io.File
import java.sql.DriverManager
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours

class ComposerTest {
    private lateinit var dirs: TempDirectories
    private lateinit var provider: DatabaseProvider
    private lateinit var db: GhostDatabase
    private lateinit var clock: TestClock
    private lateinit var files: MediaFileStore
    private lateinit var media: FileMediaRepository
    private lateinit var objects: SqlGhostObjectRepository
    private lateinit var composer: SqlGhostComposer

    private val fix = GeoFix(GeoCoordinate(23.7808, 90.2792), 5.0, timestampMillis = 1)

    @BeforeTest
    fun setUp() {
        dirs = TempDirectories()
        clock = TestClock()
        provider = newProvider(dirs, clock)
        db = provider.database
        files = MediaFileStore(dirs.media)
        val placements = SqlPlacementRepository(db, ImmediateDispatchers)
        media = FileMediaRepository(db, files, dirs, ImmediateDispatchers, clock, SequentialIds("m"))
        objects = SqlGhostObjectRepository(db, placements, files, ImmediateDispatchers, clock, SequentialIds("o"))
        composer = SqlGhostComposer(db, media, files, placements, ImmediateDispatchers, clock, SequentialIds("c"))
    }

    @AfterTest
    fun tearDown() {
        provider.close()
        dirs.delete()
    }

    private fun drawingDraft(title: String = "Wall art", image: Boolean = true): GhostDraft {
        val m = mutableListOf(
            DraftMedia("new:doc", MediaKind.DOCUMENT, "{\"doc\":1}".encodeToByteArray(), "application/json", "json"),
            DraftMedia("new:render", MediaKind.RENDER, byteArrayOf(1, 2, 3, 4), "image/png", "png"),
        )
        if (image) m += DraftMedia("new:img-k", MediaKind.IMAGE, byteArrayOf(9, 9, 9), "image/jpeg", "jpg")
        val content = Drawing("new:doc", "new:render", 800, 600, 2, if (image) mapOf("k" to "new:img-k") else emptyMap())
        return GhostDraft(GhostObjectType.DRAWING, title, "desc", content, ObjectStyle(shadow = ShadowStyle.STRONG), m)
    }

    private fun fileCount() = File(dirs.media.toString()).walkTopDown().count { it.isFile && !it.path.contains(".tmp") }

    @Test
    fun createStoresFilesAttachesThemAndSavesStyleAndLocation() = runTest {
        val obj = composer.create(drawingDraft(), fix).getOrThrow()
        val c = assertIs<Drawing>(obj.content)
        assertTrue(c.mediaIds.none { it.startsWith("new:") }, "placeholders replaced")
        val assets = media.observeForObject(obj.id).first()
        assertEquals(c.mediaIds, assets.map { it.id }.toSet())
        assets.forEach { assertEquals(MediaIntegrity.OK, media.verify(it)) }
        assertEquals(3, fileCount())

        val reloaded = objects.get(obj.id).getOrThrow()
        assertEquals(ShadowStyle.STRONG, reloaded.style.shadow)
        assertEquals(c, reloaded.content)
        val placement = db.placementQueries.selectForObject(obj.id.value).executeAsList().single()
        assertEquals(PlacementStatus.GEO_ONLY.name, placement.status)
    }

    @Test
    fun aFailedCreateLeavesNoFilesAndNoRows() = runTest {
        // Content does not match the type → validation fails after files were stored → full rollback.
        val bad = drawingDraft().copy(type = GhostObjectType.PHOTO)
        val r = composer.create(bad, null)
        assertIs<AppResult.Err>(r)
        assertEquals(0L, db.ghostObjectQueries.countAll().executeAsOne())
        assertEquals(0L, db.mediaAssetQueries.totals().executeAsOne().files)
        assertEquals(0, fileCount())
    }

    @Test
    fun missingDraftFilesAreRejectedBeforeAnythingIsWritten() = runTest {
        val draft = drawingDraft().let { it.copy(media = it.media.filterNot { m -> m.key == "new:render" }) }
        val err = assertIs<AppResult.Err>(composer.create(draft, null)).error
        assertIs<AppError.Validation>(err)
        assertEquals(0, fileCount())
    }

    @Test
    fun updateReplacesChangedFilesAndDeletesTheOldOnes() = runTest {
        val obj = composer.create(drawingDraft(), null).getOrThrow()
        val before = assertIs<Drawing>(obj.content)
        val oldRender = media.get(before.renderAssetId).getOrThrow()

        // New doc + render, keep the existing image by its real id.
        val draft = GhostDraft(
            GhostObjectType.DRAWING, "Wall art v2", "", Drawing("new:doc", "new:render", 800, 600, 3, before.images), ObjectStyle(),
            listOf(
                DraftMedia("new:doc", MediaKind.DOCUMENT, "{\"doc\":2}".encodeToByteArray(), "application/json", "json"),
                DraftMedia("new:render", MediaKind.RENDER, byteArrayOf(5, 6), "image/png", "png"),
            ),
        )
        clock.advance(1_000)
        val updated = composer.update(obj.id, draft).getOrThrow()
        val after = assertIs<Drawing>(updated.content)
        assertEquals(before.images, after.images)
        assertNotEquals(before.renderAssetId, after.renderAssetId)
        assertEquals(3, media.observeForObject(obj.id).first().size)
        assertEquals(3, fileCount())
        assertIs<AppResult.Err>(media.get(oldRender.id))
        assertTrue(!File(files.resolve(oldRender.relativePath).toString()).exists(), "replaced file deleted")
        assertEquals("Wall art v2", objects.get(obj.id).getOrThrow().title)
    }

    @Test
    fun updateCannotPointAtAnotherObjectsFiles() = runTest {
        val a = composer.create(drawingDraft("A"), null).getOrThrow()
        val b = composer.create(drawingDraft("B"), null).getOrThrow()
        val bRender = (b.content as Drawing).renderAssetId
        val steal = GhostDraft(GhostObjectType.DRAWING, "A", "", (a.content as Drawing).copy(renderAssetId = bRender))
        assertIs<AppError.Validation>(assertIs<AppResult.Err>(composer.update(a.id, steal)).error)
    }

    @Test
    fun updateCannotChangeTheType() = runTest {
        val note = composer.create(GhostDraft(GhostObjectType.TEXT, "n", content = RichText("hi")), null).getOrThrow()
        val r = composer.update(note.id, GhostDraft(GhostObjectType.STICKER, "n", content = Sticker("star")))
        assertIs<AppResult.Err>(r)
    }

    @Test
    fun duplicateCopiesFilesAndLocationAndIsIndependent() = runTest {
        val src = composer.create(drawingDraft(), fix).getOrThrow()
        val copy = composer.duplicate(src.id).getOrThrow()
        assertEquals("Wall art (copy)", copy.title)
        val a = src.content as Drawing
        val b = copy.content as Drawing
        assertTrue(a.mediaIds.intersect(b.mediaIds).isEmpty(), "copy has its own files")
        assertEquals(6, fileCount())
        assertEquals(1, db.placementQueries.selectForObject(copy.id.value).executeAsList().size)
        media.observeForObject(copy.id).first().forEach { assertEquals(MediaIntegrity.OK, media.verify(it)) }

        objects.deletePermanently(src.id).getOrThrow()
        assertEquals(3, fileCount())
        media.observeForObject(copy.id).first().forEach { assertEquals(MediaIntegrity.OK, media.verify(it)) }
    }

    @Test
    fun moveReplacesTheGeoPositionAndRemoveClearsIt() = runTest {
        val obj = composer.create(GhostDraft(GhostObjectType.STICKER, "Star", content = Sticker("star")), fix).getOrThrow()
        val there = GeoFix(GeoCoordinate(51.5, -0.12), 8.0, timestampMillis = 2)
        val moved = composer.moveTo(obj.id, there).getOrThrow()
        val rows = db.placementQueries.selectForObject(obj.id.value).executeAsList()
        assertEquals(1, rows.size)
        assertEquals(51.5, rows.single().latitude)
        assertEquals(PlacementStatus.GEO_ONLY, moved.status)
        assertNull(moved.anchor)
        composer.removeLocation(obj.id).getOrThrow()
        assertEquals(0, db.placementQueries.selectForObject(obj.id.value).executeAsList().size)
        // Moving an object without a location adds one.
        composer.moveTo(obj.id, fix).getOrThrow()
        assertEquals(1, db.placementQueries.selectForObject(obj.id.value).executeAsList().size)
    }

    @Test
    fun audioTrimIsValidated() = runTest {
        val draft = GhostDraft(
            GhostObjectType.AUDIO, "Clip", content = Audio("new:a", "audio/mp4", 5_000, trimStartMs = 4_900, trimEndMs = 5_000),
            media = listOf(DraftMedia("new:a", MediaKind.AUDIO, byteArrayOf(1), "audio/mp4", "m4a")),
        )
        assertIs<AppResult.Err>(composer.create(draft, null))
        assertEquals(0, fileCount())
        val ok = draft.copy(content = Audio("new:a", "audio/mp4", 5_000, 1_000, 4_000))
        assertIs<Audio>(composer.create(ok, null).getOrThrow().content)
    }

    @Test
    fun photoKeepsItsOriginalWhenOnlyEditsChange() = runTest {
        val created = composer.create(
            GhostDraft(GhostObjectType.PHOTO, "Bench", content = Photo("new:o", "new:r", 10, 10), media = listOf(
                DraftMedia("new:o", MediaKind.IMAGE, byteArrayOf(1, 1), "image/jpeg", "jpg"),
                DraftMedia("new:r", MediaKind.RENDER, byteArrayOf(2, 2), "image/jpeg", "jpg"),
            )), null,
        ).getOrThrow()
        val p = created.content as Photo
        val updated = composer.update(created.id, GhostDraft(GhostObjectType.PHOTO, "Bench", content = p.copy(renderAssetId = "new:r", caption = "Evening"),
            media = listOf(DraftMedia("new:r", MediaKind.RENDER, byteArrayOf(3), "image/jpeg", "jpg")))).getOrThrow()
        val q = updated.content as Photo
        assertEquals(p.originalAssetId, q.originalAssetId)
        assertEquals("Evening", q.caption)
        assertEquals(2, fileCount())
    }

    @Test
    fun stylePresetsSaveListAndDelete() = runTest {
        val presets = SqlStylePresetRepository(db, ImmediateDispatchers, clock, SequentialIds("p"))
        assertIs<AppResult.Err>(presets.save("   ", ObjectStyle()))
        val p = presets.save("Moss glow", ObjectStyle(glowColor = 0xFF8EB89D, opacity = 0.01f)).getOrThrow()
        assertEquals(ObjectStyle.MIN_OPACITY, p.style.opacity) // sanitised
        assertEquals(listOf("Moss glow"), presets.observeAll().first().map { it.name })
        presets.delete(p.id).getOrThrow()
        assertTrue(presets.observeAll().first().isEmpty())
    }

    @Test
    fun startupCleanupRemovesInterruptedSavesButNothingElse() = runTest {
        val kept = composer.create(drawingDraft(), null).getOrThrow()
        // An interrupted save: a stored but never attached file, a day old.
        val stale = media.store(MediaKind.RENDER, byteArrayOf(7), "image/png", "png", null).getOrThrow()
        // A fresh unattached file (a save in progress) must survive.
        clock.advance(25.hours.inWholeMilliseconds)
        val fresh = media.store(MediaKind.RENDER, byteArrayOf(8), "image/png", "png", null).getOrThrow()
        // An orphan file with no row at all.
        files.writeAtomically("renders/orphan.png", byteArrayOf(1))

        val report = MediaMaintenance(db, files, clock).sweep()
        assertEquals(1, report.unattachedRowsRemoved)
        assertEquals(1, report.orphanFilesRemoved)
        assertIs<AppResult.Err>(media.get(stale.id))
        assertIs<AppResult.Ok<*>>(media.get(fresh.id))
        media.observeForObject(kept.id).first().forEach { assertEquals(MediaIntegrity.OK, media.verify(it)) }
    }

    @Test
    fun plainTextNotesFromPhase1StillLoad() = runTest {
        val old = objects.create(com.ghostnotes.shared.domain.model.NewGhostObject(GhostObjectType.TEXT, "Quick", content = GhostContent.PlainText("hi"))).getOrThrow()
        assertEquals(GhostContent.PlainText("hi"), objects.get(old.id).getOrThrow().content)
        // Editing it as rich text works through the composer.
        val edited = composer.update(old.id, GhostDraft(GhostObjectType.TEXT, "Quick", content = RichText("hi there"))).getOrThrow()
        assertIs<RichText>(edited.content)
    }
}

/** Opening a real schema-v1 database file migrates it to v2 without losing data, after backing it up. */
class MigrationTest {
    @Test
    fun v1DatabaseMigratesToV2() {
        val dirs = TempDirectories()
        try {
            val dbFile = File(dirs.databaseFile.toString())
            dbFile.parentFile.mkdirs()
            // The schema snapshot SQLDelight generated for v1 (exactly what Phase 1 shipped).
            File("src/commonMain/sqldelight/databases/1.db").copyTo(dbFile)
            DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}").use { c ->
                c.createStatement().use { st ->
                    st.execute("PRAGMA user_version = 1")
                    st.execute(
                        "INSERT INTO ghost_object(id, type, title, description, content_json, content_version, created_at, updated_at, is_favorite, is_archived, trashed_at) " +
                            "VALUES ('old', 'text', 'Phase 1 note', '', '{\"kind\":\"plain_text\",\"text\":\"still here\"}', 1, 1, 1, 0, 0, NULL)",
                    )
                }
            }
            assertEquals(1L, DatabaseProvider.readUserVersion(dirs.databaseFile))

            val provider = newProvider(dirs)
            val db = provider.database
            val objects = SqlGhostObjectRepository(db, SqlPlacementRepository(db, ImmediateDispatchers), MediaFileStore(dirs.media), ImmediateDispatchers)
            val row = kotlinx.coroutines.runBlocking { objects.get(com.ghostnotes.shared.domain.model.GhostId("old")).getOrThrow() }
            assertEquals("Phase 1 note", row.title)
            assertEquals(GhostContent.PlainText("still here"), row.content)
            assertEquals(ObjectStyle(), row.style)
            assertEquals(0L, db.stylePresetQueries.countAll().executeAsOne())
            provider.close()

            assertEquals(GhostDatabase.Schema.version, DatabaseProvider.readUserVersion(dirs.databaseFile))
            val backups = File(dirs.root.toString(), "backups").listFiles().orEmpty()
            assertTrue(backups.any { it.name.startsWith("ghostnotes-v1-") }, "pre-migration backup written")
        } finally {
            dirs.delete()
        }
    }
}
