package com.ghostnotes.shared.data

import com.ghostnotes.shared.app.AppInitializer
import com.ghostnotes.shared.app.StartupState
import com.ghostnotes.shared.core.AppInfo
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.core.CrashRecorder
import com.ghostnotes.shared.core.Platform
import com.ghostnotes.shared.core.getOrThrow
import com.ghostnotes.shared.data.backup.ArchiveManifest
import com.ghostnotes.shared.data.backup.ArchiveWriter
import com.ghostnotes.shared.data.backup.ArchiveEntry
import com.ghostnotes.shared.data.backup.BackupKind
import com.ghostnotes.shared.data.backup.BackupManifest
import com.ghostnotes.shared.data.backup.BackupService
import com.ghostnotes.shared.data.backup.DataOperationGate
import com.ghostnotes.shared.data.backup.MergePlan
import com.ghostnotes.shared.data.backup.RestoreMode
import com.ghostnotes.shared.data.backup.Sha256
import com.ghostnotes.shared.data.backup.SqlTables
import com.ghostnotes.shared.data.db.DatabaseProvider
import com.ghostnotes.shared.data.drafts.DraftRecoveryStore
import com.ghostnotes.shared.data.maintenance.DataEraser
import com.ghostnotes.shared.data.maintenance.DatabaseRecovery
import com.ghostnotes.shared.data.maintenance.Housekeeping
import com.ghostnotes.shared.data.maintenance.IntegrityService
import com.ghostnotes.shared.data.maintenance.StorageDashboard
import com.ghostnotes.shared.data.media.MediaFileStore
import com.ghostnotes.shared.data.repository.FileMediaRepository
import com.ghostnotes.shared.data.repository.SqlGhostComposer
import com.ghostnotes.shared.data.repository.SqlGhostObjectRepository
import com.ghostnotes.shared.data.repository.SqlLibraryRepository
import com.ghostnotes.shared.data.repository.SqlModelAssetRepository
import com.ghostnotes.shared.data.repository.SqlPlacementRepository
import com.ghostnotes.shared.data.repository.SqlSavedLocationRepository
import com.ghostnotes.shared.data.repository.SqlSettingsRepository
import com.ghostnotes.shared.data.repository.SqlTrailRepository
import com.ghostnotes.shared.db.GhostDatabase
import com.ghostnotes.shared.domain.TestModels
import com.ghostnotes.shared.domain.model.GhostContent
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.model.MediaIntegrity
import com.ghostnotes.shared.domain.model.MediaKind
import com.ghostnotes.shared.domain.model.Photo
import com.ghostnotes.shared.domain.model.RichText
import com.ghostnotes.shared.domain.places.NewSavedLocation
import com.ghostnotes.shared.domain.repository.DraftMedia
import com.ghostnotes.shared.domain.repository.GhostDraft
import com.ghostnotes.shared.domain.security.SecurePreferences
import com.ghostnotes.shared.domain.settings.DistanceUnit
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.domain.spatial.GeoFix
import com.ghostnotes.shared.domain.spatial.SpatialCapability
import com.ghostnotes.shared.domain.spatial.SpatialCapabilityChecker
import com.ghostnotes.shared.domain.special.ProtectionService
import com.ghostnotes.shared.domain.special.VaultSession
import com.ghostnotes.shared.domain.trails.TrailCover
import com.ghostnotes.shared.domain.trails.TrailInput
import com.ghostnotes.shared.domain.trails.TrailKind
import com.ghostnotes.shared.platform.NoBiometrics
import com.ghostnotes.shared.platform.SecureStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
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

/** Phase 9 on real SQLite (JDBC) and real files: one "device" per [Device]. */
class Phase9DataTest {
    private val info = AppInfo("Ghost Notes", "0.9.0", 9, true, Platform.ANDROID, "JVM", "host")
    private val devices = mutableListOf<Device>()

    class MemoryStore : SecureStore {
        val values = HashMap<String, String>()
        override fun putString(key: String, value: String): AppResult<Unit> { values[key] = value; return AppResult.Ok(Unit) }
        override fun getString(key: String): AppResult<String?> = AppResult.Ok(values[key])
        override fun remove(key: String): AppResult<Unit> { values.remove(key); return AppResult.Ok(Unit) }
        override val backendDescription = "memory"
    }

    inner class Device(prefix: String) {
        val clock = TestClock()
        val dirs = TempDirectories()
        val provider = newProvider(dirs, clock)
        val db get() = provider.database
        val files = MediaFileStore(dirs.media)
        val vault = VaultSession(dirs, null, null)
        val placements = SqlPlacementRepository(db, ImmediateDispatchers)
        val media = FileMediaRepository(db, files, dirs, ImmediateDispatchers, clock, SequentialIds("$prefix-m"), vault)
        val objects = SqlGhostObjectRepository(db, placements, files, ImmediateDispatchers, clock, SequentialIds("$prefix-o"))
        val composer = SqlGhostComposer(db, media, files, placements, ImmediateDispatchers, clock, SequentialIds("$prefix-c"))
        val places = SqlSavedLocationRepository(db, ImmediateDispatchers, clock, SequentialIds("$prefix-p"))
        val trails = SqlTrailRepository(db, media, files, ImmediateDispatchers, clock, SequentialIds("$prefix-t"))
        val models = SqlModelAssetRepository(db, media, files, ImmediateDispatchers, clock, SequentialIds("$prefix-model"))
        val settings = SqlSettingsRepository(provider, ImmediateDispatchers, clock)
        val library = SqlLibraryRepository(db, files, ImmediateDispatchers, clock)
        val protection = ProtectionService(objects, composer, media, vault, ImmediateDispatchers, iterations = 1_000)
        val gate = DataOperationGate()
        val backups = BackupService(provider, jdbcFileOpener, files, dirs, info, ImmediateDispatchers, gate, clock, SequentialIds("$prefix-b"), afterRestore = { settings.load() })
        val integrity = IntegrityService(provider, files, backups, jdbcFileOpener, dirs, gate, ImmediateDispatchers, clock)
        val drafts = DraftRecoveryStore(Path(dirs.root, "drafts"), ImmediateDispatchers, clock, vault)
        val store = MemoryStore()
        val prefs = SecurePreferences(store)

        init { runBlocking { settings.load() } }

        fun photoDraft(title: String, seed: Int) = GhostDraft(
            GhostObjectType.PHOTO, title, "desc $title",
            Photo("new:orig", "new:render", 4, 4),
            media = listOf(
                DraftMedia("new:orig", MediaKind.IMAGE, ByteArray(2_000) { (it * seed).toByte() }, "image/jpeg", "jpg"),
                DraftMedia("new:render", MediaKind.RENDER, ByteArray(500) { (it + seed).toByte() }, "image/png", "png"),
            ),
        )
        fun textDraft(title: String, text: String) = GhostDraft(GhostObjectType.TEXT, title, "", RichText(text))
        fun fileOf(path: String) = File(dirs.media.toString(), path)
        fun close() { provider.close(); dirs.delete() }
    }

    private fun device(prefix: String) = Device(prefix).also { devices += it }

    @BeforeTest fun setUp() {}
    @AfterTest fun tearDown() { devices.forEach { runCatching { it.close() } } }

    private val home = GeoFix(GeoCoordinate(23.78, 90.27), 5.0, timestampMillis = 1)

    // ── Local backup and full restore ──────────────────────────────────────────────────────────────────────────

    @Test
    fun aBackupRestoresEverythingAndTheRestoreIsUndoable() = runBlocking<Unit> {
        val d = device("a")
        val photo = d.composer.create(d.photoDraft("Bench", 3), home).getOrThrow()
        val note = d.composer.create(d.textDraft("Tea stall", "Leave a note"), null).getOrThrow()
        val trail = d.trails.create(TrailInput(TrailKind.TRAIL, "River walk", cover = TrailCover.Image("new:cover")), listOf(DraftMedia("new:cover", MediaKind.IMAGE, ByteArray(300) { 7 }, "image/jpeg", "jpg"))).getOrThrow()
        val model = d.models.import("cube.glb", TestModels.cubeGlb()).getOrThrow()
        d.places.create(NewSavedLocation("Park", coordinate = GeoCoordinate(23.79, 90.28))).getOrThrow()
        d.settings.update { it.copy(distanceUnit = DistanceUnit.IMPERIAL) }
        d.protection.protect(note.id, "secret-pw").getOrThrow()
        val before = SqlTables.tables(d.provider.driver).associateWith { SqlTables.count(d.provider.driver, it) }

        val backup = d.backups.createBackup(BackupKind.MANUAL, "test").getOrThrow()
        assertEquals(2, backup.manifest.ghostCount)
        assertEquals(4, backup.manifest.media.size, "photo original + render, trail cover, model file")
        assertTrue(backup.manifest.missingMedia.isEmpty() && backup.manifest.damagedMedia.isEmpty())
        assertNull(backup.manifest.counts["map_tile"], "the map cache is not backed up")

        // Change everything: delete the photo for good, add a ghost, change a setting, delete the trail.
        val photoFiles = d.db.mediaAssetQueries.selectPathsForObject(photo.id.value).executeAsList()
        d.objects.deletePermanently(photo.id).getOrThrow()
        photoFiles.forEach { assertFalse(d.fileOf(it).exists()) }
        val extra = d.composer.create(d.textDraft("Later", "added after the backup"), null).getOrThrow()
        d.settings.update { it.copy(distanceUnit = DistanceUnit.METRIC) }
        d.trails.delete(trail.id).getOrThrow()

        val report = d.backups.restore(d.backups.localSource(backup.id).getOrThrow(), RestoreMode.REPLACE).getOrThrow()
        assertNotNull(report.safetyBackupId)
        val after = SqlTables.tables(d.provider.driver).associateWith { SqlTables.count(d.provider.driver, it) }
        assertEquals(before, after, "every table is back as it was")
        assertNull(d.db.ghostObjectQueries.selectById(extra.id.value).executeAsOneOrNull(), "added later: gone")
        photoFiles.forEach { assertTrue(d.fileOf(it).exists(), "deleted file restored: $it") }
        assertEquals(DistanceUnit.IMPERIAL, d.settings.settings.value.distanceUnit, "settings reloaded")
        assertEquals(1L, d.db.trailsQueries.countTrails().executeAsOne())
        assertIs<AppResult.Ok<*>>(d.models.get(model.id))
        // The protected ghost is still encrypted and still opens with its password.
        assertIs<GhostContent.Protected>(d.objects.get(note.id).getOrThrow().content)
        d.protection.unlock(note.id, "secret-pw").getOrThrow()
        // Files of the ghost added after the backup were removed with it; every remaining file is intact.
        val health = d.integrity.verify().getOrThrow()
        assertTrue(health.healthy, "after restore: $health")
        assertEquals(0, health.orphanFiles)

        // Undo: the safety backup brings back the state before the restore.
        d.backups.restore(d.backups.localSource(report.safetyBackupId!!).getOrThrow(), RestoreMode.REPLACE, safetyBackup = false).getOrThrow()
        assertNotNull(d.db.ghostObjectQueries.selectById(extra.id.value).executeAsOneOrNull())
        assertNull(d.db.ghostObjectQueries.selectById(photo.id.value).executeAsOneOrNull())
        assertTrue(d.integrity.verify().getOrThrow().healthy)
    }

    @Test
    fun backupsShareUnchangedFilesAndRetentionCleansUp() = runBlocking<Unit> {
        val d = device("b")
        d.composer.create(d.photoDraft("One", 5), null).getOrThrow()
        val first = d.backups.createBackup(BackupKind.AUTO).getOrThrow()
        val blobs = File(d.backups.root.toString(), "blobs")
        fun blobCount() = blobs.walkTopDown().count { it.isFile }
        val afterFirst = blobCount()
        assertEquals(first.manifest.media.size, afterFirst)
        d.clock.advance(1000)
        d.backups.createBackup(BackupKind.AUTO).getOrThrow()
        assertEquals(afterFirst, blobCount(), "an unchanged file is stored once")
        d.composer.create(d.photoDraft("Two", 9), null).getOrThrow()
        d.clock.advance(1000)
        d.backups.createBackup(BackupKind.AUTO).getOrThrow()
        assertEquals(afterFirst + 2, blobCount())
        // Keep 1 automatic backup: the older ones go, and files only they needed go too.
        d.backups.applyRetention(1).getOrThrow()
        assertEquals(1, d.backups.summaries().count { it.kind == BackupKind.AUTO })
        assertEquals(afterFirst + 2, blobCount(), "the newest backup still needs every file")
        d.backups.delete(d.backups.summaries().first().id).getOrThrow()
        assertEquals(0, blobCount())
    }

    @Test
    fun aBackupIsConsistentWhileFilesAreDeleted() = runBlocking<Unit> {
        val d = device("h")
        val g = d.composer.create(d.photoDraft("Held", 2), null).getOrThrow()
        val paths = d.db.mediaAssetQueries.selectPathsForObject(g.id.value).executeAsList()
        d.files.holdDeletions {
            paths.forEach { assertTrue(d.files.delete(it)) }
            paths.forEach { assertTrue(d.fileOf(it).exists(), "deletion waits for the hold") }
        }
        paths.forEach { assertFalse(d.fileOf(it).exists(), "and runs when it ends") }
    }

    // ── Export, import and merge ───────────────────────────────────────────────────────────────────────────────

    @Test
    fun anEncryptedExportImportsOnAnotherDeviceByMergeOrReplace() = runBlocking<Unit> {
        val a = device("a")
        val photo = a.composer.create(a.photoDraft("Bench", 3), home).getOrThrow()
        a.trails.create(TrailInput(TrailKind.TREASURE_HUNT, "Hunt", cover = TrailCover.Image("new:c")), listOf(DraftMedia("new:c", MediaKind.IMAGE, ByteArray(64) { 1 }, "image/jpeg", "jpg"))).getOrThrow()
        a.settings.update { it.copy(distanceUnit = DistanceUnit.IMPERIAL) }
        val archive = a.backups.exportArchive(null, "archive-pw").getOrThrow()
        val bytes = File(archive.toString()).readBytes()
        assertFalse(bytes.decodeToString().contains("Bench"), "the title is not readable in an encrypted export")

        val b = device("z")
        val own = b.composer.create(b.textDraft("Mine", "on device b"), null).getOrThrow()
        val copy = Path(b.dirs.cache, "incoming.ghostnotes")
        SystemFileSystem.createDirectories(b.dirs.cache)
        File(copy.toString()).writeBytes(bytes)
        assertTrue(b.backups.peekArchive(copy, null) is AppResult.Err)
        assertTrue((b.backups.openArchive(copy, "wrong") as AppResult.Err).error.message.contains("Wrong backup password"))
        val src = b.backups.openArchive(copy, "archive-pw").getOrThrow()
        val merged = b.backups.restore(src, RestoreMode.MERGE).getOrThrow()
        assertEquals(1, merged.ghostsAdded)
        assertNotNull(b.db.ghostObjectQueries.selectById(own.id.value).executeAsOneOrNull(), "nothing here changes")
        assertNotNull(b.db.ghostObjectQueries.selectById(photo.id.value).executeAsOneOrNull())
        assertEquals(1L, b.db.trailsQueries.countTrails().executeAsOne())
        assertEquals(DistanceUnit.METRIC, b.settings.settings.value.distanceUnit, "a merge keeps this device's settings")
        assertTrue(b.integrity.verify().getOrThrow().healthy)
        // Merging the same file again adds nothing.
        val again = b.backups.restore(b.backups.openArchive(copy, "archive-pw").getOrThrow(), RestoreMode.MERGE).getOrThrow()
        assertEquals(0, again.ghostsAdded)
        assertEquals(2L, b.db.ghostObjectQueries.countAll().executeAsOne())
        // Replace: device b becomes device a.
        b.backups.restore(b.backups.openArchive(copy, "archive-pw").getOrThrow(), RestoreMode.REPLACE).getOrThrow()
        assertNull(b.db.ghostObjectQueries.selectById(own.id.value).executeAsOneOrNull())
        assertEquals(DistanceUnit.IMPERIAL, b.settings.settings.value.distanceUnit)
        assertTrue(b.integrity.verify().getOrThrow().healthy)
    }

    @Test
    fun damagedOrNewerArchivesAreRefusedWithoutTouchingData() = runBlocking<Unit> {
        val a = device("a")
        a.composer.create(a.photoDraft("Bench", 3), null).getOrThrow()
        val archive = File(a.backups.exportArchive(null, null).getOrThrow().toString())
        val bytes = archive.readBytes()
        // Flip a byte in the middle of the media: the entry checksum no longer matches.
        val bad = bytes.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 0x55).toByte() }
        val badFile = File(a.dirs.cache.toString(), "bad.ghostnotes").apply { writeBytes(bad) }
        val r = a.backups.openArchive(Path(badFile.path), null)
        assertIs<AppResult.Err>(r)
        assertTrue(r.error.message.contains("damaged"), r.error.message)
        // An archive from a newer schema.
        val newer = File(a.dirs.cache.toString(), "newer.ghostnotes")
        SystemFileSystem.sink(Path(newer.path)).buffered().use { sink ->
            val w = ArchiveWriter(sink, null)
            val m = BackupManifest(id = "x", kind = "manual", createdAt = 1, appVersion = "9.9", platform = "Android", schemaVersion = 99, databaseSha256 = Sha256.hex(byteArrayOf(1)), databaseSize = 1, counts = emptyMap(), media = emptyList())
            w.addBytes("backup.json", GhostJson.encodeToString(BackupManifest.serializer(), m).encodeToByteArray())
            w.addBytes("database.db", byteArrayOf(1))
            w.finish(GhostJson.encodeToString(ArchiveManifest.serializer(), ArchiveManifest(m, w.writtenEntries.map { ArchiveEntry(it.name, it.size, it.sha256) })))
        }
        val n = a.backups.openArchive(Path(newer.path), null)
        assertIs<AppResult.Err>(n)
        assertTrue(n.error.message.contains("newer version"), n.error.message)
        assertEquals(1L, a.db.ghostObjectQueries.countAll().executeAsOne())
        // Staging folders are cleaned up.
        assertTrue(File(a.dirs.cache.toString(), "backup-work").listFiles().orEmpty().none { it.name.startsWith("import-") })
    }

    @Test
    fun aBackupFromAnOlderSchemaIsMigratedOnRestore() = runBlocking<Unit> {
        val d = device("m")
        // A v6 database snapshot with one ghost, laid out like a local backup.
        val id = "20250101-000000-old"
        val dir = File(d.backups.root.toString(), "snapshots/$id").apply { mkdirs() }
        val dbFile = File(dir, "database.db")
        File("src/commonMain/sqldelight/databases/6.db").copyTo(dbFile)
        DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}").use { c ->
            c.createStatement().use { s ->
                s.execute("PRAGMA user_version = 6")
                s.execute("INSERT INTO ghost_object(id, type, title, description, content_json, content_version, created_at, updated_at, is_favorite, is_archived, trashed_at, style_json, last_opened_at, special_json) VALUES ('old', 'text', 'From Phase 7', '', '{\"kind\":\"plain_text\",\"text\":\"hi\"}', 1, 1, 1, 0, 0, NULL, '{}', NULL, '{}')")
            }
        }
        val m = BackupManifest(id = id, kind = "manual", createdAt = 1, appVersion = "0.7.0", platform = "Android", schemaVersion = 6, databaseSha256 = Sha256.ofFile(Path(dbFile.path))!!, databaseSize = dbFile.length(), counts = mapOf("ghost_object" to 1), media = emptyList())
        File(dir, "manifest.json").writeText(GhostJson.encodeToString(BackupManifest.serializer(), m))
        d.backups.restore(d.backups.localSource(id).getOrThrow(), RestoreMode.REPLACE).getOrThrow()
        assertEquals("From Phase 7", d.db.ghostObjectQueries.selectById("old").executeAsOne().title)
        assertEquals(6L, DatabaseProvider.readUserVersion(Path(dbFile.path)), "the stored backup itself is not modified")
    }

    @Test
    fun everyTableHasARestoreRule() {
        val d = device("t")
        val tables = SqlTables.tables(d.provider.driver).toSet()
        assertEquals(MergePlan.KNOWN_TABLES, tables, "add a merge rule for new tables in MergePlan")
    }

    // ── Integrity, repair, secure delete, recovery ─────────────────────────────────────────────────────────────

    @Test
    fun damagedAndMissingFilesAreFoundAndPutBackFromABackup() = runBlocking<Unit> {
        val d = device("i")
        val g = d.composer.create(d.photoDraft("Bench", 4), null).getOrThrow()
        assertTrue(d.integrity.verify().getOrThrow().healthy)
        d.backups.createBackup().getOrThrow()
        val paths = d.db.mediaAssetQueries.selectPathsForObject(g.id.value).executeAsList()
        d.fileOf(paths[0]).writeBytes(ByteArray(2_000) { 9 }) // same size, different content
        d.fileOf(paths[1]).delete()
        File(d.dirs.media.toString(), "images/stray.jpg").writeBytes(ByteArray(10))
        val report = d.integrity.verify().getOrThrow()
        assertEquals(setOf(MediaIntegrity.CHECKSUM_MISMATCH, MediaIntegrity.MISSING), report.problems.map { it.status }.toSet())
        assertTrue(report.problems.all { it.repairable && it.ownerLabel == "Bench" })
        assertEquals(1, report.orphanFiles)
        assertEquals(2, d.integrity.repair(report.problems).getOrThrow())
        assertEquals(1, d.integrity.removeUnusedFiles().getOrThrow())
        val fixed = d.integrity.verify().getOrThrow()
        assertTrue(fixed.healthy && fixed.orphanFiles == 0, "$fixed")
    }

    @Test
    fun permanentlyDeletedTextDoesNotLingerInTheDatabaseFile() = runBlocking<Unit> {
        val d = device("s")
        val marker = "UNIQUE-SECRET-MARKER-" + "x".repeat(40)
        val g = d.composer.create(d.textDraft("Diary", marker), null).getOrThrow()
        d.objects.deletePermanently(g.id).getOrThrow()
        d.provider.close()
        val raw = File(d.dirs.databaseFile.toString()).readBytes().decodeToString(throwOnInvalidSequence = false)
        assertFalse(marker in raw, "secure_delete overwrote the deleted row")
    }

    @Test
    fun aDatabaseThatCannotOpenIsReplacedFromTheNewestBackupKeepingTheDamagedFile() = runBlocking<Unit> {
        val d = device("r")
        d.composer.create(d.photoDraft("Keep me", 6), null).getOrThrow()
        val backup = d.backups.createBackup().getOrThrow()
        d.provider.close()
        File(d.dirs.databaseFile.toString()).writeBytes(ByteArray(4096) { 0x42 }) // not a database any more
        val provider = newProvider(d.dirs, d.clock)
        val scope = CoroutineScope(SupervisorJob())
        try {
            val init = AppInitializer(d.dirs, provider, SqlSettingsRepository(provider, ImmediateDispatchers), d.files, CrashRecorder(d.dirs.logs), NoCapability, info, ImmediateDispatchers, scope)
            val failed = init.initialize()
            assertIs<StartupState.Failed>(failed)
            assertTrue(failed.databaseProblem)
            val recovery = DatabaseRecovery(d.dirs, provider, d.backups, d.files, d.clock)
            recovery.restoreWhileClosed(backup.id).getOrThrow()
            assertTrue(File(d.backups.root.toString()).listFiles()!!.any { it.name.startsWith("damaged-") }, "the damaged file is kept")
            assertIs<StartupState.Ready>(init.initialize())
            assertEquals(1L, provider.database.ghostObjectQueries.countAll().executeAsOne())
        } finally {
            scope.cancel(); provider.close()
        }
    }

    private object NoCapability : SpatialCapabilityChecker {
        override val capability = MutableStateFlow(SpatialCapability.Checking)
        override suspend fun refresh() = SpatialCapability(com.ghostnotes.shared.domain.spatial.SpatialPlatform.NONE, SpatialCapability.Availability.UNSUPPORTED)
    }

    @Test
    fun salvageRebuildsTheDatabaseFromReadableRows() = runBlocking<Unit> {
        val d = device("v")
        d.composer.create(d.photoDraft("A", 1), null).getOrThrow()
        d.composer.create(d.textDraft("B", "b"), null).getOrThrow()
        val (report, lost) = d.integrity.salvage().getOrThrow()
        assertEquals(0, lost)
        assertNotNull(report.safetyBackupId)
        assertEquals(2L, d.db.ghostObjectQueries.countAll().executeAsOne())
        assertTrue(d.integrity.verify().getOrThrow().healthy)
    }

    // ── Automatic saving ───────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun draftsSurviveACrashAndProtectedDraftsAreEncrypted() = runBlocking<Unit> {
        val d = device("d")
        d.drafts.open("s1")
        d.drafts.save("s1", null, d.photoDraft("Half done", 3)).getOrThrow()
        assertTrue(d.drafts.refresh().isEmpty(), "an open studio's draft is not offered")
        // The process dies: a new store (next launch) sees it.
        val next = DraftRecoveryStore(Path(d.dirs.root, "drafts"), ImmediateDispatchers, d.clock, d.vault)
        val found = next.refresh().single()
        assertEquals("Half done", found.title)
        val (id, draft) = next.load("s1").getOrThrow()
        assertNull(id)
        val saved = d.composer.create(draft, null).getOrThrow()
        assertEquals("Half done", saved.title)
        assertEquals(2, d.db.mediaAssetQueries.selectForObject(saved.id.value).executeAsList().size)
        next.discard("s1")
        assertTrue(next.refresh().isEmpty())

        // A protected ghost's draft is sealed with its key.
        val g = d.composer.create(d.textDraft("Vault", "x"), null).getOrThrow()
        d.protection.protect(g.id, "pw-123").getOrThrow()
        val secretText = "SECRET-DRAFT-TEXT"
        d.drafts.save("s2", g.id, d.textDraft("Vault", secretText), sealFor = g.id).getOrThrow()
        val raw = File(d.dirs.root.toString(), "drafts/s2").walkTopDown().filter { it.isFile }.joinToString { it.readText() }
        assertFalse(secretText in raw)
        d.vault.lockAll()
        val locked = next.refresh().single { it.sessionId == "s2" }
        assertTrue(locked.needsUnlock && locked.sealed)
        assertIs<AppResult.Err>(next.load("s2"))
        d.protection.unlock(g.id, "pw-123").getOrThrow()
        val (pid, pdraft) = next.load("s2").getOrThrow()
        assertEquals(g.id, pid)
        d.protection.saveEdited(g.id, pdraft).getOrThrow()
        assertEquals(secretText, (d.protection.reveal(d.objects.get(g.id).getOrThrow()).content as RichText).text)
    }

    // ── Storage, housekeeping, erase ───────────────────────────────────────────────────────────────────────────

    @Test
    fun storageTrashRetentionAndEraseEverything() = runBlocking<Unit> {
        val d = device("e")
        val a = d.composer.create(d.photoDraft("Old", 1), null).getOrThrow()
        val b = d.composer.create(d.photoDraft("New", 2), null).getOrThrow()
        d.objects.moveToTrash(a.id).getOrThrow()
        d.clock.advance(31L * 86_400_000)
        d.objects.moveToTrash(b.id).getOrThrow()
        val dash = StorageDashboard(d.provider, d.dirs, d.backups, d.drafts, ImmediateDispatchers)
        val s = dash.measure().getOrThrow()
        assertEquals(2, s.trashCount)
        assertEquals(5_000, s.trashBytes)
        assertEquals(2_500, s.mediaByType[GhostObjectType.PHOTO]!! / 2)
        val house = Housekeeping(d.provider, d.library, ImmediateDispatchers, d.clock)
        assertEquals(1, house.emptyOldTrash(30).getOrThrow())
        assertNull(d.db.ghostObjectQueries.selectById(a.id.value).executeAsOneOrNull())
        assertNotNull(d.db.ghostObjectQueries.selectById(b.id.value).executeAsOneOrNull())

        d.backups.createBackup().getOrThrow()
        d.prefs.update { it.copy(privacyScreen = true) }
        val eraser = DataEraser(d.provider, d.files, d.dirs, d.backups, d.drafts, d.prefs, NoBiometrics, d.vault, CrashRecorder(d.dirs.logs), d.gate, ImmediateDispatchers)
        eraser.eraseEverything(keepBackups = true).getOrThrow()
        SqlTables.tables(d.provider.driver).forEach { assertEquals(0L, SqlTables.count(d.provider.driver, it), it) }
        assertTrue(File(d.dirs.media.toString()).walkTopDown().none { it.isFile })
        assertEquals(1, d.backups.summaries().size, "kept on request")
        assertFalse(d.prefs.settings.value.privacyScreen)
        assertTrue(d.store.values.isEmpty())
        eraser.eraseEverything(keepBackups = false).getOrThrow()
        assertTrue(d.backups.summaries().isEmpty())
    }
}
