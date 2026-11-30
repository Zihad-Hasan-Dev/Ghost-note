package com.ghostnotes.shared.domain

import com.ghostnotes.shared.domain.library.DateField
import com.ghostnotes.shared.domain.library.DateWindow
import com.ghostnotes.shared.domain.library.DuplicateFinder
import com.ghostnotes.shared.domain.library.DuplicateKind
import com.ghostnotes.shared.domain.library.FolderTree
import com.ghostnotes.shared.domain.library.GhostFolder
import com.ghostnotes.shared.domain.library.GhostLabel
import com.ghostnotes.shared.domain.library.LabelColor
import com.ghostnotes.shared.domain.library.LibraryCatalog
import com.ghostnotes.shared.domain.library.LibraryEngine
import com.ghostnotes.shared.domain.library.LibraryEntry
import com.ghostnotes.shared.domain.library.LibraryFilter
import com.ghostnotes.shared.domain.library.LibraryIndex
import com.ghostnotes.shared.domain.library.LibrarySearch
import com.ghostnotes.shared.domain.library.LibrarySection
import com.ghostnotes.shared.domain.library.LibrarySort
import com.ghostnotes.shared.domain.library.LocationState
import com.ghostnotes.shared.domain.library.MediaFact
import com.ghostnotes.shared.domain.library.SearchField
import com.ghostnotes.shared.domain.library.Tags
import com.ghostnotes.shared.domain.model.GhostContent
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.model.MediaKind
import com.ghostnotes.shared.domain.model.Photo
import com.ghostnotes.shared.domain.model.RichText
import com.ghostnotes.shared.domain.model.Sticker
import com.ghostnotes.shared.domain.places.GhostCollection
import com.ghostnotes.shared.domain.places.LocationCategory
import com.ghostnotes.shared.domain.places.SavedLocation
import com.ghostnotes.shared.domain.settings.AppSettings
import com.ghostnotes.shared.domain.settings.AppSettingsCodec
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.domain.spatial.GeoFix
import com.ghostnotes.shared.domain.spatial.GeoMath
import com.ghostnotes.shared.domain.spatial.Geohash
import com.ghostnotes.shared.domain.spatial.Placement
import com.ghostnotes.shared.domain.spatial.PlacementConfidence
import com.ghostnotes.shared.domain.spatial.PlacementStatus
import com.ghostnotes.shared.domain.spatial.RelocalizationData
import com.ghostnotes.shared.domain.spatial.SurfaceKind
import com.ghostnotes.shared.domain.spatial.TrackingQuality
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/** Phase 6: library sections, filters, sorting, search, tags, folders and duplicate detection. */
class LibraryTest {
    private val now = Instant.fromEpochMilliseconds(1_800_000_000_000)
    private val here = GeoCoordinate(23.7808, 90.2792)

    private fun obj(
        id: String,
        title: String = id,
        type: GhostObjectType = GhostObjectType.TEXT,
        content: GhostContent = RichText("text of $id"),
        created: Instant = now - 10.days,
        updated: Instant = created,
        favorite: Boolean = false,
        archived: Boolean = false,
        trashed: Instant? = null,
        opened: Instant? = null,
        description: String = "",
    ) = GhostObject(GhostId(id), type, title, description, content, created, updated, favorite, archived, trashedAt = trashed, lastOpenedAt = opened)

    private fun e(o: GhostObject, at: GeoCoordinate? = null, ar: Boolean = false, folder: String? = null, collections: Set<String> = emptySet(),
                  tags: List<String> = emptyList(), labels: Set<String> = emptySet(), bytes: Long = 0, place: String? = null) =
        LibraryEntry(o, at, at?.let { 5.0 }, ar, folder, collections, tags, labels, if (bytes > 0) 1 else 0, bytes, place)

    private fun folder(id: String, parent: String? = null, name: String = id) = GhostFolder(id, name, parent, now, now)

    private fun run(entries: List<LibraryEntry>, section: LibrarySection = LibrarySection.ALL, q: String = "", f: LibraryFilter = LibraryFilter(),
                    sort: LibrarySort = LibrarySort.DEFAULT, cat: LibraryCatalog = LibraryCatalog(), at: GeoCoordinate? = null) =
        LibraryEngine.query(entries, section, q, f, sort, cat, at, now).map { it.entry.id.value }

    // Tags ---------------------------------------------------------------------------------------------

    @Test
    fun tagsAreNormalisedAndParsed() {
        assertEquals("rooftop night", Tags.normalize("  #rooftop   night "))
        assertNull(Tags.normalize(" # "))
        assertEquals(Tags.MAX_LENGTH, Tags.normalize("x".repeat(100))!!.length)
        assertEquals(listOf("poem", "Rooftop", "tea stall"), Tags.parse("poem, Rooftop, ,#tea  stall, POEM"))
        assertEquals("poem", Tags.key("PoEm"))
    }

    // Folders ------------------------------------------------------------------------------------------

    @Test
    fun folderPathsSubtreesAndMoves() {
        val fs = listOf(folder("a"), folder("b", "a"), folder("c", "b"), folder("z"))
        val byId = fs.associateBy { it.id }
        assertEquals(listOf("a", "b", "c"), FolderTree.path("c", byId).map { it.id })
        assertEquals("a / b / c", FolderTree.pathLabel("c", byId))
        assertEquals(setOf("a", "b", "c"), FolderTree.subtree("a", fs))
        assertEquals(3, FolderTree.height("a", fs))
        assertNotNull(FolderTree.moveProblem("a", "c", fs), "into its own subfolder")
        assertNotNull(FolderTree.moveProblem("a", "a", fs), "into itself")
        assertNull(FolderTree.moveProblem("c", "z", fs))
        assertNull(FolderTree.moveProblem("b", null, fs))
        // Depth limit: a 6-deep chain cannot take another 2-level subtree.
        val chain = (1..GhostFolder.MAX_DEPTH).map { folder("d$it", if (it == 1) null else "d${it - 1}") }
        assertNotNull(FolderTree.moveProblem("a", "d${GhostFolder.MAX_DEPTH - 1}", chain + fs))
        assertNull(FolderTree.moveProblem("c", "d${GhostFolder.MAX_DEPTH - 1}", chain + fs))
        assertEquals(listOf("a" to 0, "b" to 1, "c" to 2, "z" to 0), FolderTree.flatten(fs).map { it.first.id to it.second })
    }

    @Test
    fun folderHelpersSurviveBrokenData() {
        val cycle = listOf(folder("x", "y"), folder("y", "x"))
        assertEquals(2, FolderTree.path("x", cycle.associateBy { it.id }).size)
        // An orphan (parent missing) still shows at the top level.
        assertEquals(listOf("o" to 0), FolderTree.flatten(listOf(folder("o", "gone"))).map { it.first.id to it.second })
    }

    // Sections -----------------------------------------------------------------------------------------

    @Test
    fun sectionsSortGhostsIntoTheirPlaces() {
        val entries = listOf(
            e(obj("t")),
            e(obj("p", type = GhostObjectType.PHOTO, content = Photo("o", "r", 10, 10))),
            e(obj("fav", favorite = true)),
            e(obj("arch", archived = true, favorite = true)),
            e(obj("bin", trashed = now - 1.days)),
            e(obj("old", created = now - 100.days)),
            e(obj("opened", created = now - 100.days, opened = now - 2.days)),
        )
        val c = LibraryEngine.counts(entries, now)
        assertEquals(5, c[LibrarySection.ALL])
        assertEquals(4, c[LibrarySection.TEXT])
        assertEquals(1, c[LibrarySection.PHOTOS])
        assertEquals(1, c[LibrarySection.FAVORITES], "archived favourites are not counted")
        assertEquals(1, c[LibrarySection.ARCHIVED])
        assertEquals(1, c[LibrarySection.TRASH])
        assertEquals(listOf("t", "p", "fav", "opened").sorted(), run(entries, LibrarySection.RECENT).sorted())
        assertEquals("opened", run(entries, LibrarySection.RECENT).first(), "Recent is ordered by last activity")
        assertEquals(listOf("bin"), run(entries, LibrarySection.TRASH))
        assertTrue("arch" in run(entries, LibrarySection.FAVORITES, f = LibraryFilter(includeArchived = true)))
        assertTrue("arch" !in run(entries))
        assertTrue("bin" !in run(entries, f = LibraryFilter(includeArchived = true)), "the trash never mixes in")
    }

    // Filters ------------------------------------------------------------------------------------------

    @Test
    fun everyFilterDimension() {
        val tea = SavedLocation("tea", "Tea stall", "by the lake", LocationCategory.FOOD, null, here, 50.0, now, now)
        val far = GeoMath.destination(here, 90.0, 5_000.0)
        val fs = listOf(folder("f1"), folder("f2", "f1"))
        val cat = LibraryCatalog(folders = fs, places = listOf(tea))
        val entries = listOf(
            e(obj("a", favorite = true), at = here, ar = true, folder = "f1", collections = setOf("c1"), tags = listOf("Poem"), labels = setOf("l1"), place = "tea"),
            e(obj("b", type = GhostObjectType.STICKER, content = Sticker("star"), created = now - 3.hours), at = far, folder = "f2"),
            e(obj("c", created = now - 60.days, updated = now - 2.days)),
        )
        assertEquals(listOf("b"), run(entries, f = LibraryFilter(types = setOf(GhostObjectType.STICKER))))
        assertEquals(listOf("a"), run(entries, f = LibraryFilter(collections = setOf("c1"))))
        assertEquals(listOf("a"), run(entries, f = LibraryFilter(tags = setOf("poem"))))
        assertEquals(listOf("a"), run(entries, f = LibraryFilter(labels = setOf("l1"))))
        assertEquals(listOf("a"), run(entries, f = LibraryFilter(favoritesOnly = true)))
        assertEquals(setOf("a", "b"), run(entries, f = LibraryFilter(location = LocationState.WITH_LOCATION)).toSet())
        assertEquals(listOf("c"), run(entries, f = LibraryFilter(location = LocationState.WITHOUT_LOCATION)))
        assertEquals(listOf("a"), run(entries, f = LibraryFilter(location = LocationState.PLACED_IN_AR)))
        assertEquals(listOf("b"), run(entries, f = LibraryFilter(location = LocationState.GPS_ONLY)))
        assertEquals(listOf("a"), run(entries, f = LibraryFilter(places = setOf("tea")), cat = cat))
        assertEquals(setOf("a", "b"), run(entries, f = LibraryFilter(folderId = "f1"), cat = cat).toSet(), "subfolders included")
        assertEquals(listOf("a"), run(entries, f = LibraryFilter(folderId = "f1", includeSubfolders = false), cat = cat))
        assertEquals(listOf("c"), run(entries, f = LibraryFilter(unfiledOnly = true)))
        assertEquals(setOf("a", "b"), run(entries, f = LibraryFilter(window = DateWindow.MONTH)).toSet())
        assertEquals(listOf("b"), run(entries, f = LibraryFilter(window = DateWindow.DAY)))
        assertEquals(setOf("b", "c"), run(entries, f = LibraryFilter(window = DateWindow.WEEK, dateField = DateField.MODIFIED)).toSet(), "c is old but was modified")
        assertEquals(listOf("a"), run(entries, f = LibraryFilter(maxDistanceM = 1_000.0), at = here))
        assertEquals(3, run(entries, f = LibraryFilter(maxDistanceM = 1_000.0), at = null).size, "no location: distance is not applied")
        // Two dimensions together narrow further.
        assertEquals(emptyList(), run(entries, f = LibraryFilter(types = setOf(GhostObjectType.STICKER), favoritesOnly = true)))
        assertEquals(0, LibraryFilter().activeCount)
        assertEquals(3, LibraryFilter(types = setOf(GhostObjectType.TEXT), favoritesOnly = true, includeArchived = true).activeCount)
    }

    // Sorting ------------------------------------------------------------------------------------------

    @Test
    fun everySortOrder() {
        val near = GeoMath.destination(here, 0.0, 100.0)
        val far = GeoMath.destination(here, 0.0, 900.0)
        val entries = listOf(
            e(obj("b", title = "banana", type = GhostObjectType.PHOTO, content = Photo("o", "r", 1, 1), created = now - 3.days, updated = now - 1.days), at = far, bytes = 500),
            e(obj("a", title = "Apple", created = now - 1.days, updated = now - 5.days, opened = now - 1.hours), bytes = 10),
            e(obj("c", title = "cherry", type = GhostObjectType.STICKER, content = Sticker("x"), created = now - 2.days, updated = now - 2.days), at = near, bytes = 90),
        )
        assertEquals(listOf("b", "c", "a"), run(entries, sort = LibrarySort.MODIFIED_NEWEST))
        assertEquals(listOf("a", "c", "b"), run(entries, sort = LibrarySort.MODIFIED_OLDEST))
        assertEquals(listOf("a", "c", "b"), run(entries, sort = LibrarySort.CREATED_NEWEST))
        assertEquals(listOf("b", "c", "a"), run(entries, sort = LibrarySort.CREATED_OLDEST))
        assertEquals(listOf("a", "b", "c"), run(entries, sort = LibrarySort.TITLE_AZ), "case-insensitive")
        assertEquals(listOf("c", "b", "a"), run(entries, sort = LibrarySort.TITLE_ZA))
        assertEquals(listOf("a", "b", "c"), run(entries, sort = LibrarySort.TYPE), "text, photo, sticker")
        assertEquals(listOf("b", "c", "a"), run(entries, sort = LibrarySort.LARGEST))
        assertEquals(listOf("a", "b", "c"), run(entries, sort = LibrarySort.RECENT_ACTIVITY))
        assertEquals(listOf("c", "b", "a"), run(entries, sort = LibrarySort.NEAREST, at = here), "without a location last")
        assertEquals(run(entries, sort = LibrarySort.MODIFIED_NEWEST), run(entries, sort = LibrarySort.NEAREST, at = null), "no location: falls back")
        val trash = listOf(e(obj("t1", trashed = now - 2.days)), e(obj("t2", trashed = now - 1.days)))
        assertEquals(listOf("t2", "t1"), run(trash, LibrarySection.TRASH, sort = LibrarySort.TITLE_AZ), "trash: most recently deleted first")
        assertEquals(LibrarySort.TITLE_ZA, LibrarySort.fromStorageKey(LibrarySort.TITLE_ZA.storageKey))
        assertEquals(LibrarySort.DEFAULT, LibrarySort.fromStorageKey("nonsense"))
    }

    // Search -------------------------------------------------------------------------------------------

    @Test
    fun searchCoversEveryField() {
        val tea = SavedLocation("tea", "Tea stall", "near the old banyan", LocationCategory.FOOD, null, here, 50.0, now, now)
        val cat = LibraryCatalog(
            collections = listOf(GhostCollection("c1", "Rooftop poems", now, now)),
            folders = listOf(folder("f1", name = "Travel"), folder("f2", "f1", "Sylhet")),
            labels = listOf(GhostLabel("l1", "Important", LabelColor.ROSE, now)),
            places = listOf(tea),
        )
        val entries = listOf(
            e(obj("title", title = "Sunset bench")),
            e(obj("desc", title = "x1", description = "Written on a rainy evening")),
            e(obj("body", title = "x2", content = RichText("the kettle whistles"))),
            e(obj("caption", title = "x3", type = GhostObjectType.PHOTO, content = Photo("o", "r", 1, 1, caption = "Lake reflections"))),
            e(obj("tag", title = "x4"), tags = listOf("monsoon")),
            e(obj("coll", title = "x5"), collections = setOf("c1")),
            e(obj("fold", title = "x6"), folder = "f2"),
            e(obj("label", title = "x7"), labels = setOf("l1")),
            e(obj("place", title = "x8"), at = here, place = "tea"),
            e(obj("type", title = "x9", type = GhostObjectType.AUDIO, content = GhostContent.Unsupported("audio"))),
        )
        fun find(q: String) = run(entries, q = q, cat = cat)
        assertEquals(listOf("title"), find("sunset"))
        assertEquals(listOf("desc"), find("rainy"))
        assertEquals(listOf("body"), find("kettle"))
        assertEquals(listOf("caption"), find("reflections"))
        assertEquals(listOf("tag"), find("monsoon"))
        assertEquals(listOf("coll"), find("rooftop"))
        assertEquals(listOf("fold"), find("travel"), "a parent folder's name finds ghosts in its subfolders")
        assertEquals(listOf("label"), find("important"))
        assertEquals(listOf("place"), find("tea stall"))
        assertEquals(listOf("place"), find("banyan"), "the saved place's description")
        assertEquals(listOf("type"), find("voice"))
        assertEquals(listOf("caption"), find("photo"), "type words")
        assertEquals(emptyList(), find("ote"), "type words only match at a word start (not inside \"note\")")
        assertEquals(listOf("tag"), find("#mon"), "#tag matches tags only")
        assertEquals(emptyList(), find("#sunset"))
        assertEquals(emptyList(), find("sunset kettle"), "every word must match")
        assertEquals(listOf("place"), find("\"tea stall\""))
        val hit = LibraryEngine.query(entries, LibrarySection.ALL, "monsoon", LibraryFilter(), LibrarySort.DEFAULT, cat, null, now).single()
        assertEquals(SearchField.TAG, hit.matches.single().field)
    }

    @Test
    fun searchRanksTitlesAboveText() {
        val entries = listOf(
            e(obj("inText", title = "Note", content = RichText("about the lake"), updated = now)),
            e(obj("inTitle", title = "Lake", updated = now - 5.days)),
            e(obj("inTitleWord", title = "The lake house", updated = now - 4.days)),
        )
        assertEquals(listOf("inTitle", "inTitleWord", "inText"), run(entries, q = "lake"))
        assertEquals(3, LibrarySearch.quality("lake", "lake"))
        assertEquals(2, LibrarySearch.quality("the lake", "lake"))
        assertEquals(1, LibrarySearch.quality("flake", "lake"))
        assertNull(LibrarySearch.quality("pond", "lake"))
        assertTrue(LibrarySearch.snippet("a".repeat(80) + " kettle " + "b".repeat(80), "kettle").let { it.startsWith("…") && "kettle" in it && it.endsWith("…") })
    }

    // Index --------------------------------------------------------------------------------------------

    @Test
    fun indexJoinsEverything() {
        val o = obj("a")
        val p = Placement(
            "p", o.id, GeoFix(here, 6.0, timestampMillis = 1), Geohash.encode(here), null, null, SurfaceKind.UNKNOWN, TrackingQuality.NONE,
            RelocalizationData(), PlacementConfidence.fromGeoAccuracy(6.0), PlacementStatus.GEO_ONLY, now, now,
        )
        val tea = SavedLocation("tea", "Tea stall", "", LocationCategory.FOOD, null, here, 50.0, now, now)
        val e = LibraryIndex.build(
            listOf(o), listOf(p), mapOf(o.id to "f"), mapOf(o.id to setOf("c")), mapOf(o.id to listOf("t")), mapOf(o.id to setOf("l")),
            listOf(MediaFact("m1", o.id, MediaKind.RENDER, 100, "x"), MediaFact("m2", o.id, MediaKind.DOCUMENT, 20, "y")), listOf(tea),
        ).single()
        assertEquals(here, e.coordinate)
        assertEquals("f", e.folderId)
        assertEquals(setOf("c"), e.collectionIds)
        assertEquals(listOf("t"), e.tags)
        assertEquals(setOf("l"), e.labelIds)
        assertEquals(2, e.fileCount)
        assertEquals(120, e.storageBytes)
        assertEquals("tea", e.placeId)
        assertEquals(false, e.placedInAr)
    }

    // Duplicates ---------------------------------------------------------------------------------------

    @Test
    fun duplicatesAreFoundByContentFilesAndTitle() {
        val photo = { id: String, title: String, orig: String, render: String, created: Instant ->
            obj(id, title = title, type = GhostObjectType.PHOTO, content = Photo(orig, render, 10, 10), created = created)
        }
        val facts = listOf(
            MediaFact("o1", GhostId("p1"), MediaKind.IMAGE, 10, "sha-orig"), MediaFact("r1", GhostId("p1"), MediaKind.RENDER, 10, "sha-render"),
            MediaFact("o2", GhostId("p2"), MediaKind.IMAGE, 10, "sha-orig"), MediaFact("r2", GhostId("p2"), MediaKind.RENDER, 10, "sha-render"),
            // Same original photo, different edit (render) and title: "same content".
            MediaFact("o3", GhostId("p3"), MediaKind.IMAGE, 10, "sha-orig"), MediaFact("r3", GhostId("p3"), MediaKind.RENDER, 10, "sha-other"),
        )
        val far = GeoMath.destination(here, 0.0, 500.0)
        val entries = listOf(
            e(photo("p1", "Lake", "o1", "r1", now - 3.days), at = here),
            e(photo("p2", "Lake (copy)", "o2", "r2", now - 2.days), at = GeoMath.destination(here, 0.0, 10.0)),
            e(photo("p3", "Another lake", "o3", "r3", now - 1.days), at = far),
            e(obj("n1", title = "Shopping list", content = RichText("milk"))),
            e(obj("n2", title = "shopping  list", content = RichText("eggs"))),
            e(obj("s1", title = "Star", type = GhostObjectType.STICKER, content = Sticker("star")), at = here),
            e(obj("s2", title = "Star", type = GhostObjectType.STICKER, content = Sticker("star")), at = far),
            e(obj("gone", title = "Lake", type = GhostObjectType.PHOTO, content = Photo("o9", "r9", 10, 10), trashed = now)),
        )
        val groups = DuplicateFinder.find(entries, facts)
        val byKind = groups.groupBy { it.kind }.mapValues { (_, g) -> g.map { gr -> gr.members.map { it.id.value }.toSet() } }
        assertEquals(listOf(setOf("p1", "p2")), byKind[DuplicateKind.EXACT], "same files (by checksum), title without (copy), within 50 m")
        assertTrue(setOf("p1", "p2", "p3") in byKind[DuplicateKind.SAME_CONTENT].orEmpty(), "shares the original photo")
        assertTrue(setOf("s1", "s2") in byKind[DuplicateKind.SAME_CONTENT].orEmpty(), "same sticker in two different places")
        assertTrue(setOf("n1", "n2") in byKind[DuplicateKind.SAME_TITLE].orEmpty())
        assertTrue(groups.none { g -> g.members.any { it.id.value == "gone" } }, "the trash is not searched")
        // A dismissed group stays hidden; a changed group comes back.
        val exact = groups.first { it.kind == DuplicateKind.EXACT }
        assertTrue(DuplicateFinder.find(entries, facts, setOf(exact.signature)).none { it.signature == exact.signature })
        assertEquals("lake", DuplicateFinder.normalizedTitle(" Lake (copy) (copy)"))
        // A missing file is an integrity problem, not a duplicate.
        assertNull(DuplicateFinder.contentKey(entries[0], emptyMap()))
    }

    @Test
    fun librarySettingsRoundTrip() {
        val s = AppSettings(librarySort = LibrarySort.NEAREST, libraryGrid = true)
        assertEquals(s, AppSettingsCodec.decode(AppSettingsCodec.encode(s)))
        assertEquals(LibrarySort.DEFAULT, AppSettingsCodec.decode(mapOf(AppSettingsCodec.KEY_LIBRARY_SORT to "bogus")).librarySort)
    }
}
