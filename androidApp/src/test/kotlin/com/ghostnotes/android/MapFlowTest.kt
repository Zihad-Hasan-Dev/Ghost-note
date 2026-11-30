package com.ghostnotes.android

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.longClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ghostnotes.shared.core.getOrThrow
import com.ghostnotes.shared.domain.map.MapTileStore
import com.ghostnotes.shared.domain.map.RegionStatus
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.model.RichText
import com.ghostnotes.shared.domain.places.CollectionRepository
import com.ghostnotes.shared.domain.places.LocationCategory
import com.ghostnotes.shared.domain.places.NewSavedLocation
import com.ghostnotes.shared.domain.places.SavedLocationRepository
import com.ghostnotes.shared.domain.places.VisitRepository
import com.ghostnotes.shared.domain.repository.ArPlacementDraft
import com.ghostnotes.shared.domain.repository.GhostComposer
import com.ghostnotes.shared.domain.repository.GhostDraft
import com.ghostnotes.shared.domain.repository.PlacementRepository
import com.ghostnotes.shared.domain.repository.ReferenceDraft
import com.ghostnotes.shared.domain.repository.SpatialPlacementService
import com.ghostnotes.shared.domain.spatial.AnchorPersistence
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.domain.spatial.GeoFix
import com.ghostnotes.shared.domain.spatial.GeoMath
import com.ghostnotes.shared.domain.spatial.HitKind
import com.ghostnotes.shared.domain.spatial.LocationSource
import com.ghostnotes.shared.domain.spatial.MountStyle
import com.ghostnotes.shared.domain.spatial.Placement
import com.ghostnotes.shared.domain.spatial.PlacementConfidence
import com.ghostnotes.shared.domain.spatial.Pose
import com.ghostnotes.shared.domain.spatial.SpatialAnchorRef
import com.ghostnotes.shared.domain.spatial.SpatialPlatform
import com.ghostnotes.shared.domain.spatial.SpatialTransform
import com.ghostnotes.shared.domain.spatial.SurfaceKind
import com.ghostnotes.shared.domain.spatial.TrackingQuality
import com.ghostnotes.shared.domain.spatial.TrackingSnapshot
import com.ghostnotes.shared.domain.spatial.Vector3
import com.ghostnotes.shared.domain.spatial.ar.ArSessionStatus
import com.ghostnotes.shared.platform.LocationProvider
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
import org.koin.dsl.module
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Phase 5 end to end: the personal map with real OpenFreeMap vector tiles (test resources, through
 * the production tile service, store and renderer), markers and clusters, selection → details /
 * guide / AR, filters, search (own data, coordinates, names from stored tiles), layers, saved places
 * with groups, visits and history, offline download and offline use, and correcting a position.
 * Only hardware and the network are scripted: GPS ([MovableGps]), AR device, compass, tile server.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TestGhostNotesApplication::class, qualifiers = "w393dp-h852dp-xxhdpi")
class MapFlowTest {
    private val gps = MovableGps()
    val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val chain: org.junit.rules.RuleChain = org.junit.rules.RuleChain.outerRule { base, _ ->
        object : org.junit.runners.model.Statement() {
            override fun evaluate() {
                org.robolectric.Shadows.shadowOf(org.robolectric.RuntimeEnvironment.getApplication())
                    .grantPermissions(android.Manifest.permission.CAMERA, android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION)
                GlobalContext.get().loadModules(listOf(module { single<LocationProvider> { gps } }), allowOverride = true)
                GlobalContext.get().get<FakeCapabilityChecker>().supported()
                base.evaluate()
            }
        }
    }.around(compose)
    private val e2e by lazy { E2E(compose) }
    private val koin get() = GlobalContext.get()
    private val server: FakeTileServer get() = koin.get()
    private val navigator: FakeExternalNavigator get() = koin.get()
    private val outDir = File("build/screenshots").apply { mkdirs() }
    private val home = gps.fix.value.coordinate

    @After
    fun tearDown() = stopKoin()

    private fun start() {
        org.robolectric.shadows.ShadowLog.stream = System.out
        e2e.waitForText("Your personal layer on the physical world")
    }

    private fun near(meters: Double, bearing: Double) = GeoMath.destination(home, bearing, meters)

    private fun note(title: String, at: GeoCoordinate, type: GhostObjectType = GhostObjectType.TEXT): GhostObject = runBlocking {
        val content = when (type) {
            GhostObjectType.STICKER -> com.ghostnotes.shared.domain.model.Sticker("star")
            GhostObjectType.MODEL_3D -> com.ghostnotes.shared.domain.model.Model3D()
            else -> RichText("hello from the map")
        }
        koin.get<GhostComposer>().create(GhostDraft(type, title, content = content), GeoFix(at, 4.0, timestampMillis = 1)).getOrThrow()
    }

    private fun placement(obj: GhostObject): Placement = runBlocking { koin.get<PlacementRepository>().observeForObject(obj.id).first().single() }

    private fun shot(name: String) {
        compose.waitForIdle()
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        File(outDir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Robolectric draws only on capture; the map loads tiles from composition, so idle and draw. */
    private fun settle() { compose.waitForIdle(); compose.onRoot().captureToImage(); compose.waitForIdle() }

    private fun openMap(streets: Boolean) {
        e2e.goTo("Map", "Show a street map?")
        e2e.tap(if (streets) "Turn on street map" else "Keep it offline")
        compose.waitForIdle()
    }

    private fun waitForTiles() {
        e2e.waitFor("map tiles", 30_000) { settle(); server.requested.count { it.contains("/14/") } >= 4 }
        // The renderer reports when every visible tile is drawn.
        e2e.waitFor("street map shown", 30_000) {
            settle()
            compose.onAllNodes(hasContentDescription("Street map shown.", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun markers(): Int = compose.onAllNodes(hasContentDescription("Ghost: ", substring = true), useUnmergedTree = true).fetchSemanticsNodes().size

    private fun tapMarker(title: String) {
        compose.onNode(hasContentDescription("Ghost: $title", substring = true) and hasClickAction()).performClick()
        compose.waitForIdle()
    }

    private fun search(q: String) {
        val field = compose.onNode(hasSetTextAction())
        field.performTextClearance()
        field.performTextInput(q)
        compose.waitForIdle()
    }

    @Test
    fun streetMapMarkersClustersAndSelection() {
        start()
        val bench = note("Bench note", near(3.0, 0.0))
        note("Tree poem", near(8.0, 120.0))
        note("Tea cup", near(9.0, 240.0))
        note("Far star", near(400.0, 90.0), GhostObjectType.STICKER)
        openMap(streets = true)
        waitForTiles()
        assertTrue("TileJSON then tiles were requested", server.requested.first().endsWith("/planet"))
        assertTrue("at most four requests at once", server.maxInFlight <= 4)

        // Three ghosts a few metres apart are one cluster at street zoom; the far one is its own marker.
        e2e.waitFor("cluster") { settle(); compose.onAllNodes(hasContentDescription("3 ghosts close together", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1, markers())
        shot("38_map_streets")

        compose.onNode(hasContentDescription("3 ghosts close together", substring = true)).performClick()
        e2e.waitFor("cluster split") { settle(); markers() >= 3 }
        tapMarker("Bench note")
        e2e.waitForText("GPS position only")
        e2e.waitForText("from you")
        shot("39_map_selected")

        // Guide: straight-line direction, and the device's maps app on request.
        e2e.tap("Guide me")
        e2e.waitForText("Directions in maps app")
        e2e.waitForText("straight line")
        shot("42_guide")
        e2e.tap("Directions in maps app")
        assertEquals("Bench note", navigator.opened.single().second)
        e2e.tapDescription("Back")

        // Details, and back to the map from there with "Show on map".
        e2e.waitForText("GPS position only")
        e2e.tap("Details")
        e2e.waitForText("INFORMATION")
        e2e.tap("Show on map")
        e2e.waitForText("GPS position only")
        e2e.waitForText("Bench note")

        // AR from the map: placing opens the AR camera for that ghost.
        e2e.tap("Place in AR")
        val engine: FakeArEngine = koin.get()
        e2e.waitFor("AR opened") { settle(); engine.status.value !is ArSessionStatus.NotStarted }
        assertTrue(bench.title.isNotEmpty())
    }

    @Test
    fun filtersSearchAndLayers() {
        start()
        val bench = note("Bench note", near(5.0, 0.0))
        note("Sunset star", near(150.0, 0.0), GhostObjectType.STICKER)
        note("Old cube", near(300.0, 270.0), GhostObjectType.MODEL_3D)
        runBlocking {
            val col = koin.get<CollectionRepository>().create("Rooftop poems").getOrThrow()
            koin.get<CollectionRepository>().setMember(col.id, bench.id, true).getOrThrow()
            val places = koin.get<SavedLocationRepository>()
            val g = places.createGroup("Morning walks").getOrThrow()
            places.create(NewSavedLocation("Tea stall", "Best cha in Savar", LocationCategory.FOOD, g.id, home, 40.0)).getOrThrow()
        }
        openMap(streets = true)
        waitForTiles()
        e2e.waitFor("three markers") { settle(); markers() == 3 }

        compose.onNode(hasContentDescription("Filters") and hasClickAction()).performClick()
        e2e.waitForText("Showing everything")
        e2e.tap("Sticker")
        e2e.waitFor("stickers only") { settle(); markers() == 1 }
        e2e.waitForText("1 filter · 1 of 3 ghosts")
        shot("40_map_filters")
        e2e.tap("Clear all filters")
        e2e.tap("Rooftop poems")
        e2e.waitFor("collection") { settle(); markers() == 1 }
        e2e.tap("Clear all filters")
        e2e.tap("Food & drink")
        e2e.waitFor("category") { settle(); markers() == 1 }
        e2e.tap("Clear all filters")
        e2e.tap("Morning walks")
        e2e.waitFor("group") { settle(); markers() == 1 }
        e2e.tap("Clear all filters")
        e2e.tap("3D object")
        e2e.tap("Sticker")
        e2e.waitFor("two types") { settle(); markers() == 2 }
        e2e.tap("Clear all filters")
        e2e.waitFor("all back") { settle(); markers() == 3 }
        e2e.tapDescription("Close panel")

        // Nearby (through the geohash index), by distance from me.
        e2e.tap("Nearby")
        e2e.waitForText("Nearby ghosts")
        e2e.tap("100 m")
        e2e.waitFor("one within 100 m") { compose.onAllNodes(hasText("Bench note") and hasClickAction()).fetchSemanticsNodes().isNotEmpty() && compose.onAllNodes(hasText("Sunset star") and hasClickAction()).fetchSemanticsNodes().isEmpty() }
        e2e.tap("1.0 km")
        e2e.waitFor("all within 1 km") { compose.onAllNodes(hasText("Old cube") and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText("Sunset star") and hasClickAction()).performClick()
        e2e.waitForText("Sticker")
        e2e.waitForText("GPS position only")
        e2e.tapDescription("Close panel")

        // Search: own places, coordinates, and names from the map tiles stored on this device.
        search("tea")
        e2e.waitForText("Your place · Food & drink")
        compose.onNode(hasText("Your place · Food & drink", substring = true) and hasClickAction()).performClick()
        e2e.waitForText("1 ghost here")
        search("23.79, 90.28")
        e2e.waitForText("Go to coordinates")
        e2e.tap("Go to coordinates")
        e2e.waitForText("Dropped pin")
        search("হেমায়েত")
        e2e.waitForText("হেমায়েতপুর", 20_000)
        e2e.waitForText("Map · Suburb")
        search("")

        // Layers: ghosts off and on again.
        compose.onNode(hasContentDescription("Map layers") and hasClickAction()).performClick()
        e2e.waitForText("Your ghosts, grouped when they are close together")
        compose.onNode(hasText("Ghosts", substring = false) and hasClickAction()).performClick()
        e2e.waitFor("ghosts hidden") { settle(); markers() == 0 }
        compose.onNode(hasText("Ghosts", substring = false) and hasClickAction()).performClick()
        e2e.waitFor("ghosts back") { settle(); markers() == 3 }
    }

    @Test
    fun savedPlacesVisitsAndHistory() {
        start()
        note("Bench note", near(25.0, 90.0))
        openMap(streets = false)
        e2e.waitForText("Street map off")

        // Long-press the middle of the map (where the user is) and save it as a place.
        e2e.waitFor("map centred") { settle(); markers() == 1 }
        // Zoom in so the ghost's marker is clear of the middle of the map.
        compose.onNode(hasContentDescription("Zoom in") and hasClickAction()).performClick(); settle()
        compose.onNode(hasContentDescription("Zoom in") and hasClickAction()).performClick(); settle()
        compose.onNodeWithTag("ghost-map").performTouchInput { longClick(center) }
        e2e.waitForText("Dropped pin")
        e2e.tap("Save as place")
        e2e.waitForText("New place")
        compose.onNode(hasSetTextAction() and hasText("Name", substring = true)).performTextInput("Tea stall")
        e2e.tap("Food & drink")
        compose.onNode(hasSetTextAction() and hasText("New group", substring = true)).performTextInput("Morning walks")
        e2e.tap("Add group")
        e2e.waitFor("group made") { runBlocking { koin.get<SavedLocationRepository>().observeGroups().first().isNotEmpty() } }
        shot("41_place_editor")
        e2e.tap("Save place")
        e2e.waitFor("place chip") { settle(); compose.onAllNodes(hasContentDescription("Place: Tea stall", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        val place = runBlocking { koin.get<SavedLocationRepository>().observeAll().first().single() }
        assertEquals(LocationCategory.FOOD, place.category)
        assertTrue(GeoMath.distanceMeters(place.coordinate, home) < 25)

        // Walk away and come back: a visit is noticed from the map's own GPS updates.
        gps.moveTo(near(500.0, 0.0))
        compose.waitForIdle()
        gps.moveTo(home)
        e2e.waitForText("Arrived at Tea stall")
        val visits: VisitRepository = koin.get()
        assertEquals(1, runBlocking { visits.observeAll().first().size })

        compose.onNode(hasContentDescription("Places") and hasClickAction()).performClick()
        e2e.waitForText("Morning walks")
        e2e.waitForText("1 ghost · 1 visit")
        e2e.tap("Tea stall")
        e2e.waitForText("REVISIT HISTORY")
        e2e.waitForText("1 visit")
        e2e.waitForText("Here now")
        e2e.waitForText("Bench note")
        shot("44_place_detail")
        e2e.tapDescription("Back")
        e2e.tap("Location history")
        e2e.waitForText("Visited Tea stall")
        e2e.waitForText("Left “Bench note”")
        shot("46_location_history")
    }

    @Test
    fun offlineAreaDownloadThenOfflineUse() {
        start()
        note("Bench note", near(5.0, 0.0))
        openMap(streets = true)
        waitForTiles()
        e2e.tap("Download this area")
        e2e.waitForText("tiles, about")
        compose.onNode(hasSetTextAction() and hasText("Name of the area", substring = true)).performTextInput("Home")
        e2e.tap("Download")
        val store: MapTileStore = koin.get()
        var last = 0L
        var done = false
        e2e.waitFor("area downloaded", 60_000) {
            compose.waitForIdle()
            val now = System.currentTimeMillis()
            if (now - last > 1_000) {
                last = now
                val regions = runBlocking { store.observeRegions().first() }
                done = regions.singleOrNull()?.status == RegionStatus.COMPLETE
            }
            done
        }
        val region = runBlocking { store.observeRegions().first().single() }
        assertEquals(region.tileCount, region.downloadedCount)
        assertTrue("within OpenFreeMap's per-download limit", region.tileCount <= 3_000)

        compose.onNode(hasContentDescription("Map layers") and hasClickAction()).performClick()
        e2e.tap("Offline maps")
        e2e.waitForText("Ready offline")
        e2e.waitForText("In downloaded areas")
        shot("43_offline_maps")
        // Street map off, and no network at all: the map still shows this area from the device.
        compose.onNode(hasText("Download street map tiles", substring = false) and hasClickAction()).performClick()
        server.online = false
        val before = server.requested.size
        e2e.tapDescription("Back")
        e2e.waitFor("offline chip", 20_000) { settle(); compose.onAllNodes(hasText("Offline map: this view is stored on your device")).fetchSemanticsNodes().isNotEmpty() }
        assertEquals("no request while the street map is off", before, server.requested.size)
    }

    @Test
    fun fixMapPositionKeepsTheArPlacement() {
        start()
        val bench = note("Bench note", near(5.0, 0.0))
        val geo = placement(bench)
        val placed = runBlocking {
            koin.get<SpatialPlacementService>().save(
                ArPlacementDraft(
                    objectId = bench.id, placementId = geo.id, fix = geo.geo,
                    anchor = SpatialAnchorRef(SpatialPlatform.ARCORE, AnchorPersistence.SESSION_ONLY, null, "old-session"),
                    transform = SpatialTransform(Pose(Vector3(0f, 0f, 0f)), Vector3.ONE, MountStyle.UPRIGHT),
                    surface = SurfaceKind.HORIZONTAL_UPWARD,
                    tracking = TrackingSnapshot(TrackingQuality.NORMAL, HitKind.PLANE),
                    confidence = PlacementConfidence(0.9),
                    references = listOf(ReferenceDraft(ByteArray(64) { it.toByte() }, 0.4f, Pose(), SurfaceKind.HORIZONTAL_UPWARD, 0.6f)),
                    hintPhotoJpeg = null, userHint = "under the bench",
                ),
            ).getOrThrow()
        }
        openMap(streets = true)
        e2e.waitFor("marker") { settle(); markers() == 1 }
        tapMarker("Bench note")
        e2e.waitForText("Placed in AR")
        e2e.tap("Fix map position")
        e2e.waitForText("Move the map until the cross sits")
        compose.onNodeWithTag("ghost-map").performTouchInput { swipe(center, center + Offset(150f, 0f), 600) }
        settle()
        e2e.tap("Save position here")
        e2e.waitForText("Position corrected")
        val after = placement(bench)
        val moved = GeoMath.distanceMeters(after.geo.coordinate, placed.geo.coordinate)
        assertTrue("moved by the drag ($moved m)", moved in 1.0..60.0)
        assertEquals(LocationSource.MANUAL, after.geo.source)
        assertEquals("the AR anchor is kept", placed.anchor, after.anchor)
        assertEquals("the saved surface image is kept", placed.relocalization, after.relocalization)
    }

    @Test
    @Config(qualifiers = "w852dp-h393dp-land-xxhdpi")
    fun landscapeMapPanelOnTheSide() {
        start()
        note("Bench note", near(5.0, 0.0))
        openMap(streets = true)
        waitForTiles()
        e2e.waitFor("marker") { settle(); markers() == 1 }
        tapMarker("Bench note")
        e2e.waitForText("GPS position only")
        val panel = compose.onNode(hasText("GPS position only")).fetchSemanticsNode().boundsInRoot
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        assertTrue("the panel sits on the right in landscape", panel.left > root.width * 0.4f)
        shot("45_map_landscape")
    }
}
