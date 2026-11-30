package com.ghostnotes.shared.data

import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.core.getOrThrow
import com.ghostnotes.shared.data.db.DatabaseProvider
import com.ghostnotes.shared.data.media.MediaFileStore
import com.ghostnotes.shared.data.repository.FileMediaRepository
import com.ghostnotes.shared.data.repository.SqlCollectionRepository
import com.ghostnotes.shared.data.repository.SqlFolderRepository
import com.ghostnotes.shared.data.repository.SqlGhostComposer
import com.ghostnotes.shared.data.repository.SqlGhostObjectRepository
import com.ghostnotes.shared.data.repository.SqlLabelRepository
import com.ghostnotes.shared.data.repository.SqlLibraryRepository
import com.ghostnotes.shared.data.repository.SqlPlacementRepository
import com.ghostnotes.shared.data.repository.SqlTagRepository
import com.ghostnotes.shared.db.GhostDatabase
import com.ghostnotes.shared.domain.library.DuplicateFinder
import com.ghostnotes.shared.domain.library.DuplicateKind
import com.ghostnotes.shared.domain.library.GhostFolder
import com.ghostnotes.shared.domain.library.LabelColor
import com.ghostnotes.shared.domain.library.LibraryIndex
import com.ghostnotes.shared.domain.library.Tags
import com.ghostnotes.shared.domain.model.Drawing
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.model.MediaKind
import com.ghostnotes.shared.domain.model.RichText
import com.ghostnotes.shared.domain.repository.DraftMedia
import com.ghostnotes.shared.domain.repository.GhostDraft
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.domain.spatial.GeoFix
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
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Phase 6 data layer (library and organisation) on real SQLite (JDBC) and real files. */
class Phase6DataTest {
    private lateinit var dirs: TempDirectories
    private lateinit var provider: DatabaseProvider
    private lateinit var db: GhostDatabase
    private lateinit var objects: SqlGhostObjectRepository
    private lateinit var composer: SqlGhostComposer
    private lateinit var placements: SqlPlacementRepository
    private lateinit var collections: SqlCollectionRepository
    private lateinit var folders: SqlFolderRepository
    private lateinit var tags: SqlTagRepository
    private lateinit var labels: SqlLabelRepository
    private lateinit var library: SqlLibraryRepository
    private val clock = TestClock()
    private val here = GeoCoordinate(23.7808, 90.2792)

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
        collections = SqlCollectionRepository(db, ImmediateDispatchers, clock, SequentialIds("col"))
        folders = SqlFolderRepository(db, ImmediateDispatchers, clock, SequentialIds("f"))
        tags = SqlTagRepository(db, ImmediateDispatchers, clock)
        labels = SqlLabelRepository(db, ImmediateDispatchers, clock, SequentialIds("l"))
        library = SqlLibraryRepository(db, files, ImmediateDispatchers, clock)
    }

    @AfterTest
    fun tearDown() {
        provider.close()
        dirs.delete()
    }

    private suspend fun note(title: String = "Bench note", located: Boolean = false) =
        composer.create(GhostDraft(GhostObjectType.TEXT, title, content = RichText("hello")), if (located) GeoFix(here, 4.0, timestampMillis = 1) else null).getOrThrow()

    private suspend fun drawing(title: String) = composer.create(
        GhostDraft(
            GhostObjectType.DRAWING, title,
            content = Drawing("new:doc", "new:render", 100, 100, 1),
            media = listOf(
                DraftMedia("new:doc", MediaKind.DOCUMENT, "{\"doc\":1}".encodeToByteArray(), "application/json", "json"),
                DraftMedia("new:render", MediaKind.RENDER, byteArrayOf(1, 2, 3, 4), "image/png", "png"),
            ),
        ),
    ).getOrThrow()

    private fun mediaFiles() = File(dirs.media.toString()).walkTopDown().count { it.isFile && !it.path.contains(".tmp") }

    @Test
    fun foldersNestRenameMoveAndDeleteSafely() = runTest {
        val travel = folders.create("Travel", null).getOrThrow()
        val sylhet = folders.create("Sylhet", travel.id).getOrThrow()
        val tea = folders.create("Tea gardens", sylhet.id).getOrThrow()
        assertIs<AppResult.Err>(folders.create("sylhet", travel.id), "names are unique among siblings, ignoring case")
        folders.create("Sylhet", null).getOrThrow() // the same name elsewhere is fine
        assertIs<AppResult.Err>(folders.create("Orphan", "missing"))
        assertIs<AppResult.Err>(folders.create("  ", null))
        assertIs<AppResult.Err>(folders.move(travel.id, tea.id), "a folder cannot go inside its own subfolder")
        assertIs<AppResult.Err>(folders.move(travel.id, travel.id))
        assertIs<AppResult.Err>(folders.rename(tea.id, "x".repeat(GhostFolder.NAME_MAX + 1)))

        // Depth limit.
        var parent: String? = null
        val chain = (1..GhostFolder.MAX_DEPTH).map { i -> folders.create("Level $i", parent).getOrThrow().also { parent = it.id } }
        assertIs<AppResult.Err>(folders.create("Too deep", chain.last().id))
        assertIs<AppResult.Err>(folders.move(travel.id, chain[GhostFolder.MAX_DEPTH - 2].id), "the 3-level Travel tree would be too deep there")

        // Ghosts in folders; bulk is all-or-nothing.
        val a = note("A")
        val b = note("B")
        folders.setFolder(listOf(a.id, b.id), tea.id).getOrThrow()
        assertEquals(mapOf(a.id to tea.id, b.id to tea.id), folders.observeMemberships().first())
        assertIs<AppResult.Err>(folders.setFolder(listOf(a.id, GhostId("missing")), sylhet.id))
        assertEquals(tea.id, folders.observeFolderOf(a.id).first(), "the failed bulk move changed nothing")
        folders.setFolder(listOf(b.id), null).getOrThrow()
        assertNull(folders.observeFolderOf(b.id).first())

        // Deleting a folder moves its ghosts and subfolders up; a clashing name gets a number.
        folders.create("Tea gardens", travel.id).getOrThrow()
        folders.delete(sylhet.id).getOrThrow()
        val all = folders.observeAll().first()
        val movedTea = all.single { it.id == tea.id }
        assertEquals(travel.id, movedTea.parentId)
        assertEquals("Tea gardens (2)", movedTea.name)
        folders.delete(tea.id).getOrThrow()
        assertEquals(travel.id, folders.observeFolderOf(a.id).first(), "ghosts move up, never deleted")
        folders.delete(travel.id).getOrThrow()
        assertNull(folders.observeFolderOf(a.id).first(), "at the top level they become unfiled")
        assertTrue(objects.get(a.id) is AppResult.Ok)

        // Moving within limits works.
        val x = folders.create("X", null).getOrThrow()
        val y = folders.create("Y", null).getOrThrow()
        folders.move(y.id, x.id).getOrThrow()
        assertEquals(x.id, folders.observeAll().first().single { it.id == y.id }.parentId)
        // Permanently deleting a ghost removes its folder row (cascade).
        folders.setFolder(listOf(a.id), y.id).getOrThrow()
        objects.deletePermanently(a.id).getOrThrow()
        assertTrue(folders.observeMemberships().first().isEmpty())
    }

    @Test
    fun tagsAreCaseInsensitiveRenamableAndMergeable() = runTest {
        val a = note("A")
        val b = note("B")
        tags.add(listOf(a.id), listOf("Poem", "#rooftop")).getOrThrow()
        tags.add(listOf(b.id), listOf("poem")).getOrThrow()
        assertEquals(listOf("Poem"), tags.observeForObject(b.id).first(), "the first spelling is reused")
        assertEquals(listOf("Poem", "rooftop"), tags.observeForObject(a.id).first())
        assertEquals(listOf("poem" to 2L, "rooftop" to 1L), tags.observeAll().first().map { it.key to it.count })
        assertIs<AppResult.Err>(tags.add(listOf(a.id), listOf(" # ")))

        // Rename onto an existing tag merges them.
        tags.rename("rooftop", "POEM").getOrThrow()
        assertEquals(listOf("Poem"), tags.observeForObject(a.id).first())
        assertEquals(listOf("poem" to 2L), tags.observeAll().first().map { it.key to it.count })
        // Changing only the case renames the display.
        tags.rename("poem", "poetry").getOrThrow()
        tags.rename("poetry", "Poetry").getOrThrow()
        assertEquals(listOf("Poetry"), tags.observeForObject(b.id).first())
        assertIs<AppResult.Err>(tags.rename("nope", "x"))

        // Trashed ghosts are not counted; remove and delete.
        objects.moveToTrash(b.id).getOrThrow()
        assertEquals(1L, tags.observeAll().first().single().count)
        tags.remove(listOf(a.id), "poetry").getOrThrow()
        assertTrue(tags.observeForObject(a.id).first().isEmpty())
        tags.delete("Poetry").getOrThrow()
        assertTrue(tags.observeTags().first().isEmpty())

        // At most MAX_PER_OBJECT tags; a failing add adds none.
        tags.add(listOf(a.id), (1..Tags.MAX_PER_OBJECT).map { "t$it" }).getOrThrow()
        assertIs<AppResult.Err>(tags.add(listOf(a.id, b.id), listOf("one more")))
        assertTrue(tags.observeForObject(b.id).first().isEmpty(), "the whole bulk add was rolled back")
    }

    @Test
    fun labelsAndCollectionsInBulk() = runTest {
        val a = note("A")
        val b = note("B")
        val important = labels.create("Important", LabelColor.ROSE).getOrThrow()
        assertIs<AppResult.Err>(labels.create("important", LabelColor.SKY))
        labels.set(listOf(a.id, b.id), important.id, true).getOrThrow()
        assertEquals(2, labels.observeAll().first().single().memberCount)
        labels.update(important.id, "Urgent", LabelColor.AMBER).getOrThrow()
        assertEquals("Urgent" to LabelColor.AMBER, labels.observeAll().first().single().let { it.name to it.color })
        labels.set(listOf(b.id), important.id, false).getOrThrow()
        assertEquals(mapOf(a.id to setOf(important.id)), labels.observeMemberships().first())
        assertIs<AppResult.Err>(labels.set(listOf(a.id), "missing", true))
        labels.delete(important.id).getOrThrow()
        assertTrue(labels.observeForObject(a.id).first().isEmpty())
        assertTrue(objects.get(a.id) is AppResult.Ok, "deleting a label keeps its ghosts")

        val c = collections.create("Rooftop poems").getOrThrow()
        collections.setMembers(c.id, listOf(a.id, b.id), true).getOrThrow()
        assertEquals(2, collections.observeAll().first().single().memberCount)
        assertIs<AppResult.Err>(collections.setMembers(c.id, listOf(GhostId("missing")), true))
        collections.setMembers(c.id, listOf(a.id), false).getOrThrow()
        assertEquals(1, collections.observeAll().first().single().memberCount)
        collections.setDescription(c.id, "  Lines written up high  ").getOrThrow()
        assertEquals("Lines written up high", collections.observeAll().first().single().description)
        assertIs<AppResult.Err>(collections.setDescription(c.id, "x".repeat(1_000)))
    }

    @Test
    fun favouriteArchiveTrashRestoreAndPermanentDeletion() = runTest {
        val a = drawing("Wall art")
        val b = note("B", located = true)
        val created = a.updatedAt
        clock.advance(60_000)
        library.setFavorite(listOf(a.id, b.id), true).getOrThrow()
        library.setArchived(listOf(b.id), true).getOrThrow()
        library.markOpened(a.id).getOrThrow()
        val stored = objects.get(a.id).getOrThrow()
        assertTrue(stored.isFavorite)
        assertEquals(created, stored.updatedAt, "organising is not modifying")
        assertEquals(clock.now(), stored.lastOpenedAt)
        assertTrue(objects.get(b.id).getOrThrow().isArchived)
        assertIs<AppResult.Err>(library.setFavorite(listOf(a.id, GhostId("missing")), false))
        assertTrue(objects.get(a.id).getOrThrow().isFavorite, "the failed bulk change was rolled back")

        // Trash and restore.
        library.moveToTrash(listOf(a.id, b.id)).getOrThrow()
        assertEquals(setOf(a.id, b.id), objects.observeTrashed().first().map { it.id }.toSet())
        assertTrue(placements.observeAll().first().isEmpty(), "trashed ghosts leave discovery")
        library.restore(listOf(b.id)).getOrThrow()
        assertEquals(1, placements.observeAll().first().size)
        assertEquals(2, library.observeAllObjects().first().size, "all objects, including the trash")

        // Permanent deletion removes rows, organisation and files.
        tags.add(listOf(a.id), listOf("art")).getOrThrow()
        val facts = library.observeMediaFacts().first()
        assertEquals(2, facts.count { it.objectId == a.id })
        val before = mediaFiles()
        assertEquals(1, library.emptyTrash().getOrThrow())
        assertEquals(before - 2, mediaFiles())
        assertIs<AppResult.Err>(objects.get(a.id))
        assertTrue(tags.observeTags().first().isEmpty())
        assertEquals(0, library.emptyTrash().getOrThrow())
        assertEquals(1, library.deletePermanently(listOf(b.id)).getOrThrow())
        assertIs<AppResult.Err>(library.deletePermanently(listOf(GhostId("missing"))))
    }

    @Test
    fun duplicateKeepsOrganisationAndIsDetectedByChecksum() = runTest {
        val a = drawing("Wall art")
        val f = folders.create("Walls", null).getOrThrow()
        folders.setFolder(listOf(a.id), f.id).getOrThrow()
        tags.add(listOf(a.id), listOf("mural")).getOrThrow()
        val l = labels.create("Favourite wall", LabelColor.TEAL).getOrThrow()
        labels.set(listOf(a.id), l.id, true).getOrThrow()
        val c = collections.create("Street art").getOrThrow()
        collections.setMember(c.id, a.id, true).getOrThrow()

        val copy = composer.duplicate(a.id).getOrThrow()
        assertEquals(f.id, folders.observeFolderOf(copy.id).first())
        assertEquals(listOf("mural"), tags.observeForObject(copy.id).first())
        assertEquals(setOf(l.id), labels.observeForObject(copy.id).first())
        assertEquals(setOf(c.id), collections.observeForObject(copy.id).first())

        // The copy has its own files, with the same checksums: an exact duplicate.
        val facts = library.observeMediaFacts().first()
        val entries = LibraryIndex.build(library.observeAllObjects().first(), placements.observeAll().first(), emptyMap(), emptyMap(), emptyMap(), emptyMap(), facts, emptyList())
        val group = DuplicateFinder.find(entries, facts).first()
        assertEquals(DuplicateKind.EXACT, group.kind)
        assertEquals(setOf(a.id, copy.id), group.members.map { it.id }.toSet())
        library.dismissDuplicates(group.signature).getOrThrow()
        assertEquals(setOf(group.signature), library.observeDismissedDuplicates().first())
        assertTrue(DuplicateFinder.find(entries, facts, library.observeDismissedDuplicates().first()).none { it.kind == DuplicateKind.EXACT })
    }

    @Test
    fun migratesAVersion4DatabaseKeepingData() {
        provider.close()
        val dbFile = File(dirs.databaseFile.toString())
        dbFile.delete()
        File("src/commonMain/sqldelight/databases/4.db").copyTo(dbFile, overwrite = true)
        DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}").use { c ->
            c.createStatement().use { s ->
                s.execute("PRAGMA user_version = 4")
                s.execute("INSERT INTO ghost_object(id, type, title, description, content_json, content_version, created_at, updated_at, is_favorite, is_archived, trashed_at, style_json) VALUES ('old', 'text', 'From Phase 5', '', '{\"kind\":\"plain_text\",\"text\":\"hi\"}', 1, 1, 1, 1, 0, NULL, '{}')")
                s.execute("INSERT INTO ghost_collection(id, name, created_at, updated_at) VALUES ('c', 'Poems', 1, 1)")
                s.execute("INSERT INTO collection_member(collection_id, object_id, added_at) VALUES ('c', 'old', 1)")
            }
        }
        val migrated = newProvider(dirs, clock)
        try {
            val d = migrated.database
            val row = d.ghostObjectQueries.selectById("old").executeAsOne()
            assertEquals("From Phase 5", row.title)
            assertNull(row.last_opened_at)
            assertEquals(1L, row.is_favorite)
            assertEquals("", d.collectionsQueries.selectCollections().executeAsOne().description)
            assertEquals(1L, d.collectionsQueries.selectCollections().executeAsOne().members)
            assertEquals(0, d.libraryQueries.countFolders().executeAsOne())
            assertEquals(0, d.libraryQueries.countLabels().executeAsOne())
            assertEquals(GhostDatabase.Schema.version, DatabaseProvider.readUserVersion(dirs.databaseFile))
            assertTrue(File(dirs.root.toString(), "backups").listFiles()!!.any { it.name.startsWith("ghostnotes-v4-") }, "backed up before migrating")
            assertFalse(d.libraryQueries.selectDismissals().executeAsList().isNotEmpty())
        } finally {
            migrated.close()
        }
    }
}
