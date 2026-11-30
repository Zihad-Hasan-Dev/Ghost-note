package com.ghostnotes.android

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ghostnotes.shared.core.getOrThrow
import com.ghostnotes.shared.domain.library.FolderRepository
import com.ghostnotes.shared.domain.library.LabelRepository
import com.ghostnotes.shared.domain.library.LibraryRepository
import com.ghostnotes.shared.domain.library.LibrarySort
import com.ghostnotes.shared.domain.library.TagRepository
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.model.Model3D
import com.ghostnotes.shared.domain.model.RichText
import com.ghostnotes.shared.domain.model.Sticker
import com.ghostnotes.shared.domain.places.CollectionRepository
import com.ghostnotes.shared.domain.repository.GhostComposer
import com.ghostnotes.shared.domain.repository.GhostDraft
import com.ghostnotes.shared.domain.repository.SettingsRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import org.koin.core.context.stopKoin
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Phase 6 end to end: the Library tab and its organisation screens on the real app (view models,
 * repositories, SQLite, files). Sections with counts, search with "matched in" reasons, sorting
 * (persisted), filters, list/grid, long-press selection and every bulk action (favourite, collection,
 * folder, tag, label, archive with undo, trash, restore, delete permanently), nested folders,
 * duplicate detection, and a ghost's information panel.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TestGhostNotesApplication::class, qualifiers = "w393dp-h852dp-xxhdpi")
class LibraryFlowTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()
    private val e2e by lazy { E2E(compose) }
    private val koin get() = GlobalContext.get()
    private val library: LibraryRepository get() = koin.get()
    private val outDir = File("build/screenshots").apply { mkdirs() }

    @After
    fun tearDown() = stopKoin()

    private fun start() {
        org.robolectric.shadows.ShadowLog.stream = System.out
        e2e.waitForText("Your personal layer on the physical world")
    }

    private fun seed(title: String, type: GhostObjectType = GhostObjectType.TEXT, text: String = "hello", description: String = ""): GhostObject = runBlocking {
        val content = when (type) {
            GhostObjectType.STICKER -> Sticker("star")
            GhostObjectType.MODEL_3D -> Model3D()
            else -> RichText(text)
        }
        koin.get<GhostComposer>().create(GhostDraft(type, title, description, content = content)).getOrThrow()
    }

    private fun shot(name: String) {
        compose.waitForIdle()
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        File(outDir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun obj(title: String): GhostObject = runBlocking { library.observeAllObjects().first().single { it.title == title } }

    /** Polls the database at most once a second, idling the UI in between (see the dev notes on Robolectric). */
    private fun waitDb(what: String, condition: () -> Boolean) {
        var last = 0L
        var ok = false
        e2e.waitFor(what) {
            compose.waitForIdle()
            val now = System.currentTimeMillis()
            if (now - last >= 1_000) { last = now; ok = condition() }
            ok
        }
    }

    private fun shown(title: String): Boolean = compose.onAllNodes(hasText(title, substring = true) and hasClickAction()).fetchSemanticsNodes().isNotEmpty()

    private fun top(title: String): Float = compose.onNode(hasText(title, substring = true) and hasClickAction()).fetchSemanticsNode().boundsInRoot.top

    private fun search(q: String) {
        val field = compose.onNode(hasSetTextAction())
        field.performTextClearance()
        if (q.isNotEmpty()) field.performTextInput(q)
        compose.waitForIdle()
    }

    /** Waits for the row first: lists are recomputed off the main thread, so after a section change it can take a moment. */
    private fun longPress(title: String) {
        e2e.waitFor("row $title") { compose.waitForIdle(); shown(title) }
        compose.onNode(hasText(title, substring = true) and hasClickAction()).performTouchInput { longClick() }
        compose.waitForIdle()
    }

    private fun type(label: String, text: String) {
        compose.onNode(hasSetTextAction() and hasText(label, substring = true)).let { it.performScrollTo(); it.performTextInput(text) }
        compose.waitForIdle()
    }

    private fun openLibrary(expect: String) = e2e.goTo("Library", expect)

    @Test
    fun sectionsSearchSortFiltersAndGrid() {
        start()
        seed("Sunset bench", text = "the light on the lake")
        seed("Kettle", text = "the kettle whistles at dawn")
        seed("Star", GhostObjectType.STICKER)
        openLibrary("3 ghosts, saved on this device")
        e2e.waitForText("All 3")
        e2e.waitForText("Stickers 1")
        e2e.waitForText("Trash 0")
        shot("47_library")

        // A type section.
        e2e.tap("Stickers 1")
        e2e.waitFor("only the sticker") { compose.waitForIdle(); shown("Star") && !shown("Kettle") }
        e2e.tap("All 3")

        // Search, with the reason it matched.
        search("whistles")
        e2e.waitFor("search result") { compose.waitForIdle(); shown("Kettle") && !shown("Sunset bench") }
        e2e.waitForText("Matched · Text:")
        search("sticker")
        e2e.waitFor("type word") { compose.waitForIdle(); shown("Star") && !shown("Kettle") }
        search("nothing like this")
        e2e.waitForText("No matches")
        e2e.tap("Clear search and filters")

        // Sorting: persisted in settings, applied to the list.
        e2e.tap("Last modified")
        e2e.waitForText("Title A–Z")
        shot("48_library_sort")
        e2e.tap("Title A–Z")
        waitDb("sort saved") { koin.get<SettingsRepository>().settings.value.librarySort == LibrarySort.TITLE_AZ }
        e2e.waitFor("A–Z order") { compose.waitForIdle(); shown("Kettle") && top("Kettle") < top("Star") && top("Star") < top("Sunset bench") }
        e2e.tap("Title A–Z")
        e2e.tap("Title Z–A")
        e2e.waitFor("Z–A order") { compose.waitForIdle(); top("Sunset bench") < top("Star") && top("Star") < top("Kettle") }

        // A filter, its chip, and clearing it.
        e2e.tap("Filter")
        e2e.waitForText("Favourites only")
        compose.onAllNodes(hasText("Sticker", substring = false) and hasClickAction())[0].performClick()
        compose.waitForIdle()
        shot("49_library_filter")
        e2e.tapDescription("Done")
        e2e.waitForText("Filter (1)")
        e2e.waitFor("filtered") { compose.waitForIdle(); shown("Star") && !shown("Kettle") }
        e2e.tap("Clear all")
        e2e.waitFor("unfiltered") { compose.waitForIdle(); shown("Kettle") }

        // Grid view, remembered.
        e2e.tapDescription("Show as grid")
        waitDb("grid saved") { koin.get<SettingsRepository>().settings.value.libraryGrid }
        shot("50_library_grid")
        e2e.tapDescription("Show as list")
        waitDb("list saved") { !koin.get<SettingsRepository>().settings.value.libraryGrid }
    }

    @Test
    fun bulkSelectionOrganisesArchivesAndTrashes() {
        start()
        seed("Alpha note")
        seed("Beta note")
        seed("Gamma note")
        openLibrary("3 ghosts, saved on this device")

        // Long-press starts selecting; taps add to it.
        longPress("Alpha note")
        e2e.waitForText("1 selected")
        compose.onNode(hasText("Beta note", substring = true) and hasClickAction()).performClick()
        e2e.waitForText("2 selected")
        shot("51_library_selection")

        e2e.tap("Favourite")
        e2e.waitForText("Added 2 ghosts to favourites")
        waitDb("favourites") { obj("Alpha note").isFavorite && obj("Beta note").isFavorite && !obj("Gamma note").isFavorite }
        e2e.waitForText("Favourites 2")

        // Organise both at once: new collection, new folder, tags, new label.
        longPress("Alpha note")
        e2e.waitForText("1 selected")
        compose.onNode(hasText("Beta note", substring = true) and hasClickAction()).performClick()
        compose.waitForIdle()
        e2e.waitForText("2 selected")
        e2e.tap("Collection")
        e2e.waitForText("Collections · 2 ghosts")
        type("New collection", "Rooftop poems")
        e2e.tap("Create and add")
        e2e.waitForText("Added 2 ghosts to “Rooftop poems”")
        e2e.tapDescription("Done")
        e2e.tap("Folder")
        type("New folder", "Walks")
        e2e.tap("Create and move")
        e2e.waitForText("Moved 2 ghosts to “Walks”")
        e2e.tapDescription("Done")
        e2e.tap("Tag")
        type("Add tags", "monsoon, #Rooftop")
        e2e.tap("Add")
        e2e.waitForText("#monsoon")
        shot("52_library_tag_picker")
        e2e.tapDescription("Done")
        e2e.tap("Label")
        type("New label", "Important")
        e2e.tapDescription("Colour Rose")
        e2e.tap("Create and apply")
        e2e.waitForText("Labelled 2 ghosts “Important”")
        e2e.tapDescription("Done")
        val a = obj("Alpha note")
        val b = obj("Beta note")
        waitDb("organised") {
            runBlocking {
                val col = koin.get<CollectionRepository>().observeMemberships().first()
                val fol = koin.get<FolderRepository>().observeMemberships().first()
                val tg = koin.get<TagRepository>().observeTags().first()
                val lb = koin.get<LabelRepository>().observeMemberships().first()
                col[a.id]?.size == 1 && col[b.id]?.size == 1 && fol[a.id] != null && fol[a.id] == fol[b.id] &&
                    tg[a.id] == listOf("monsoon", "Rooftop") && tg[b.id] == listOf("monsoon", "Rooftop") && lb[a.id]?.size == 1 && lb[b.id]?.size == 1
            }
        }
        e2e.tapDescription("Clear selection")
        e2e.waitForText("#monsoon #Rooftop")
        e2e.waitForText("Important")
        shot("53_library_organised")

        // Search by tag and by collection name.
        search("#monsoon")
        e2e.waitFor("tag search") { compose.waitForIdle(); shown("Alpha note") && shown("Beta note") && !shown("Gamma note") }
        search("rooftop poems")
        e2e.waitFor("collection search") { compose.waitForIdle(); shown("Alpha note") && !shown("Gamma note") }
        e2e.waitForText("Collection: Rooftop poems")
        search("")

        // Scoped screens: one tag, one collection, one label.
        e2e.tap("Tags 2")
        e2e.tap("#monsoon")
        e2e.waitForText("Tag · 2 ghosts")
        e2e.waitFor("tag scope") { compose.waitForIdle(); shown("Alpha note") && shown("Beta note") && !shown("Gamma note") }
        e2e.tapDescription("Back")
        e2e.tapDescription("Back")
        e2e.tap("Collections 1")
        e2e.tap("Rooftop poems")
        e2e.waitForText("Collection · 2 ghosts")
        // Remove one ghost from this collection, from inside it.
        longPress("Beta note")
        e2e.tap("Remove from here")
        e2e.waitForText("Removed 1 ghost from this collection")
        e2e.waitForText("Collection · 1 ghost")
        e2e.tapDescription("Back")
        e2e.tapDescription("Back")
        e2e.tap("Labels 1")
        e2e.tap("Important")
        e2e.waitForText("Label · 2 ghosts")
        e2e.tapDescription("Back")
        e2e.tapDescription("Back")
        e2e.waitForText("3 ghosts, saved on this device")

        // Archive with undo, then archive for real.
        longPress("Gamma note")
        e2e.tap("Archive")
        e2e.waitForText("Archived 1 ghost")
        e2e.tap("Undo")
        waitDb("undo archive") { !obj("Gamma note").isArchived }
        e2e.waitFor("back in All") { compose.waitForIdle(); shown("Gamma note") }
        longPress("Gamma note")
        e2e.tap("Archive")
        waitDb("archived") { obj("Gamma note").isArchived }
        e2e.waitFor("hidden from All") { compose.waitForIdle(); !shown("Gamma note") }
        e2e.tap("Archived 1")
        e2e.waitFor("in Archived") { compose.waitForIdle(); shown("Gamma note") }
        e2e.tap("All 2")

        // Trash, restore, and delete permanently.
        longPress("Alpha note")
        e2e.tap("Move to trash")
        e2e.waitForText("Moved 1 ghost to the trash")
        waitDb("trashed") { obj("Alpha note").isTrashed }
        e2e.tap("Trash 1")
        e2e.waitFor("in trash") { compose.waitForIdle(); shown("Alpha note") }
        e2e.waitForText("Deleted")
        shot("54_library_trash")
        longPress("Alpha note")
        e2e.tap("Restore")
        waitDb("restored") { !obj("Alpha note").isTrashed }
        e2e.waitForText("Trash 0")
        e2e.tap("Trash 0")
        e2e.tap("All 2")
        longPress("Beta note")
        e2e.tap("Move to trash")
        waitDb("trashed b") { obj("Beta note").isTrashed }
        e2e.waitForText("Trash 1")
        e2e.tap("Trash 1")
        e2e.waitFor("b in trash") { compose.waitForIdle(); shown("Beta note") }
        longPress("Beta note")
        e2e.tap("Delete permanently")
        e2e.waitForText("Delete 1 ghost permanently?")
        val buttons = compose.onAllNodes(hasText("Delete permanently", substring = false) and hasClickAction())
        buttons[buttons.fetchSemanticsNodes().size - 1].performClick()
        waitDb("deleted") { runBlocking { library.observeAllObjects().first().none { it.title == "Beta note" } } }
        assertEquals(setOf("Alpha note", "Gamma note"), runBlocking { library.observeAllObjects().first().map { it.title }.toSet() })
    }

    @Test
    fun foldersDuplicatesAndTheInformationPanel() {
        start()
        seed("Sunset", text = "the light on the lake", description = "Written at the jetty")
        openLibrary("1 ghost, saved on this device")

        // Nested folders from the Folders screen.
        e2e.tap("Folders 0")
        e2e.waitForText("No folders yet")
        type("New top-level folder", "Travel")
        e2e.tap("Create")
        e2e.waitForText("Folder created")
        e2e.tapDescription("Edit Travel")
        type("New folder inside", "Sylhet")
        compose.onAllNodes(hasText("Create", substring = false) and hasClickAction())[1].performClick()
        compose.waitForIdle()
        e2e.tap("Done")
        e2e.waitFor("nested") { compose.waitForIdle(); shown("Sylhet") }
        shot("55_folders")
        e2e.tapDescription("Back")

        // Details: organise, favourite, archive, information panel.
        compose.onNode(hasText("Sunset", substring = true) and hasClickAction()).performClick()
        e2e.waitForText("ORGANISATION")
        compose.onAllNodes(hasText("Change", substring = false) and hasClickAction())[0].performClick() // Folder
        compose.waitForIdle()
        e2e.tap("Sylhet")
        e2e.waitForText("Moved 1 ghost to “Sylhet”")
        e2e.tapDescription("Done")
        e2e.waitForText("Travel / Sylhet")
        e2e.tapDescription("Add to favourites")
        waitDb("favourite") { obj("Sunset").isFavorite }
        e2e.waitForText("Last opened")
        e2e.waitForText("On this device only")
        e2e.waitForText("Not on the map (no location)")
        e2e.waitForText("Time capsule, rules, privacy, memories")
        val s = obj("Sunset")
        assertTrue("opening records last opened without changing modified", s.lastOpenedAt != null && s.updatedAt < s.lastOpenedAt!!)
        e2e.tapDescription("Archive")
        e2e.waitForText("Kept, but hidden from All, the Map and AR")
        waitDb("archived") { obj("Sunset").isArchived }
        shot("56_details_info")
        e2e.tapDescription("Unarchive")
        waitDb("unarchived") { !obj("Sunset").isArchived }

        // The folder scope, with its breadcrumb.
        compose.onNode(hasContentDescription("Open Folder") and hasClickAction()).performClick()
        e2e.waitForText("Folder · 1 ghost · in Travel")
        e2e.waitFor("listed in folder") { compose.waitForIdle(); shown("Sunset") }
        e2e.tapDescription("Back")

        // Duplicate it, then find and resolve the duplicate.
        e2e.tap("Duplicate")
        e2e.waitForText("Sunset (copy)")
        waitDb("copy keeps folder") {
            runBlocking { koin.get<FolderRepository>().observeMemberships().first().size == 2 }
        }
        e2e.tapDescription("Back")
        e2e.waitForText("Duplicates 1")
        e2e.tap("Duplicates 1")
        e2e.waitForText("Exact duplicates · 2 ghosts")
        shot("57_duplicates")
        e2e.tap("Trash the others")
        waitDb("copy trashed") { obj("Sunset (copy)").isTrashed && !obj("Sunset").isTrashed }
        e2e.waitForText("No duplicates found")
    }
}
