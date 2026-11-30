package com.ghostnotes.android

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipe
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ghostnotes.shared.core.getOrThrow
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.model.RichText
import com.ghostnotes.shared.domain.repository.GhostComposer
import com.ghostnotes.shared.domain.repository.GhostDraft
import com.ghostnotes.shared.domain.repository.PlacementRepository
import com.ghostnotes.shared.domain.spatial.AnchorPersistence
import com.ghostnotes.shared.domain.spatial.Placement
import com.ghostnotes.shared.domain.spatial.PlacementStatus
import com.ghostnotes.shared.domain.spatial.Pose
import com.ghostnotes.shared.domain.spatial.Poses
import com.ghostnotes.shared.domain.spatial.Quaternions
import com.ghostnotes.shared.domain.spatial.SurfaceKind
import com.ghostnotes.shared.domain.spatial.Vector3
import com.ghostnotes.shared.domain.spatial.angleTo
import com.ghostnotes.shared.domain.spatial.ar.ReferenceSighting
import com.ghostnotes.shared.domain.spatial.compose
import com.ghostnotes.shared.domain.spatial.distanceTo
import com.ghostnotes.shared.domain.spatial.inverse
import com.ghostnotes.shared.platform.LocationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
 * Phase 3 end to end: the real AR screen, view model, coordinator, reference capture, rectification,
 * PNG encoding, SQLite and media files, driven through the UI. Only the AR device itself is scripted
 * ([FakeArEngine]): it reports a tracked camera over a ray-traced textured floor.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TestGhostNotesApplication::class, qualifiers = "w393dp-h852dp-xxhdpi")
class ArFlowTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()
    private val e2e by lazy { E2E(compose) }
    private val koin get() = GlobalContext.get()
    private val engine: FakeArEngine get() = koin.get()
    private val outDir = File("build/screenshots").apply { mkdirs() }

    @After
    fun tearDown() = stopKoin()

    private fun start(): GhostObject {
        org.robolectric.shadows.ShadowLog.stream = System.out
        org.robolectric.Shadows.shadowOf(org.robolectric.RuntimeEnvironment.getApplication())
            .grantPermissions(android.Manifest.permission.CAMERA, android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION)
        e2e.waitForText("Your personal layer on the physical world")
        // The JVM has no GPS: give the app a fixed position.
        koin.loadModules(listOf(module { single<LocationProvider> { FakeLocationProvider() } }), allowOverride = true)
        return runBlocking {
            koin.get<GhostComposer>().create(GhostDraft(GhostObjectType.TEXT, "Bench note", content = RichText("Meet me here at sunset")), null).getOrThrow()
        }
    }

    private fun placement(obj: GhostObject): Placement? = runBlocking { koin.get<PlacementRepository>().observeForObject(obj.id).first().firstOrNull() }

    /** Waits on the scripted device. Idling first lets the app's main-thread work run (Robolectric only runs it when idle). */
    private fun waitForEngine(what: String, condition: () -> Boolean) = e2e.waitFor(what) { compose.waitForIdle(); condition() }

    /** Waits until the AR screen is not busy, then checks the database (polling it often starves the app's own saves). */
    private fun waitForPlacement(obj: GhostObject, what: String, condition: (Placement) -> Boolean): Placement {
        var last = 0L
        var found: Placement? = null
        e2e.waitFor(what, 90_000) {
            val busy = compose.onAllNodes(hasText("Saving…") or hasText("Remembering this spot…") or hasText("Placing…")).fetchSemanticsNodes().isNotEmpty()
            val now = System.currentTimeMillis()
            if (!busy && now - last >= 1_000) { last = now; found = placement(obj)?.takeIf(condition) }
            found != null
        }
        return found!!
    }

    private fun shot(name: String) {
        compose.waitForIdle()
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        File(outDir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** The nearby list is folded away by default (camera first); opens it if needed. */
    private fun openTray() {
        compose.waitForIdle()
        if (compose.onAllNodes(hasText("Hide list")).fetchSemanticsNodes().isEmpty()) {
            compose.onNodeWithTag("ar_tray_toggle").performClick()
        }
        e2e.waitForText("Hide list")
    }

    private fun openDetail(obj: GhostObject) {
        e2e.goTo("Library", obj.title)
        e2e.node(obj.title).performClick()
        e2e.waitForText("Place in AR")
    }

    /**
     * Robolectric only runs Compose's draw pass when something captures the screen, so the texture
     * baker (which records the 2D card while it is drawn) gets a frame here, as it would on a device.
     */
    private fun waitPlaceEnabled() {
        e2e.waitFor("Place here enabled", 30_000) {
            compose.onRoot().captureToImage()
            compose.onAllNodes(hasTestTag("ar_place") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun placeAdjustLockHideAndRelocalizeInANewSession() {
        val obj = start()
        openDetail(obj)
        e2e.tap("Place in AR")
        e2e.waitForText("Placing “Bench note”")
        waitPlaceEnabled()
        e2e.waitForText("Floor or table")
        shot("26_ar_placing")
        assertTrue("the preview shows the ghost and the reticle", engine.drawn.any { it.id == "preview:object" && it.ghosted } && engine.drawn.any { it.id == "preview:reticle" })
        val card = engine.drawn.first { it.id == "preview:object" }.visual as com.ghostnotes.shared.domain.spatial.ar.ArVisual.Card
        assertFalse("the card texture is the real 2D render, not the fallback", card.texture.key.endsWith("#plain"))
        // 1 pt = 1 mm: the default text card is a few tens of centimetres wide.
        assertTrue("card width ${card.widthM} m", card.widthM in 0.15f..0.9f)
        assertTrue("texture has visible pixels", card.texture.argb.any { (it ushr 24) > 0 })

        compose.onNodeWithTag("ar_place").performClick()
        e2e.waitForText("The surface was remembered", 30_000)
        val p = waitForPlacement(obj, "spatial placement saved") { it.hasSpatialData }

        // Both layers are stored, separately.
        assertEquals(23.7808, p.geo.coordinate.latitude, 1e-9)
        assertEquals(AnchorPersistence.IMAGE_REFERENCE, p.anchor!!.persistence)
        assertEquals("fake-session-1", p.anchor!!.sessionId)
        assertEquals(SurfaceKind.HORIZONTAL_UPWARD, p.surface)
        assertEquals(PlacementStatus.RELOCALIZABLE, p.status)
        assertTrue("placement confidence is high on a tracked plane with a reference", p.confidence.score >= 0.75)
        val ref = p.relocalization.references.single()
        assertTrue(ref.quality > 0f)
        val png = e2e.mediaBytes(ref.assetId)
        val decoded = BitmapFactory.decodeByteArray(png, 0, png.size)
        assertEquals(360, decoded.width)
        assertNotNull("hint photo saved", p.relocalization.hintPhotoAssetId)
        assertEquals(320, p.relocalization.tracking!!.featurePoints)
        // The object stands at the hit point: anchor ∘ local = floor point.
        val anchorPose = engine.anchors.values.first().pose
        val world = anchorPose.compose(p.localTransform!!.pose)
        assertTrue(world.position.distanceTo(Vector3(0f, 0f, -1.5f)) < 1e-3f)

        e2e.waitForText("Placed in this session")
        shot("27_ar_selected")

        // Rotate with a button.
        e2e.tap("Adjust")
        e2e.tap("Turn ⟳")
        val turned = waitForPlacement(obj, "rotation saved") { it.localTransform!!.pose.rotation.angleTo(p.localTransform!!.pose.rotation) > 0.2f }
        assertEquals(ref.assetId, turned.relocalization.references.single().assetId)
        assertFalse("its reference relation was updated", turned.relocalization.references.single().objectInReference == ref.objectInReference)

        // Pinch to resize.
        // Gestures go on the open camera view, above the adjust panel.
        compose.onNodeWithTag("ar_gestures").performTouchInput {
            val y = height * 0.3f
            pinch(Offset(centerX - 40f, y), Offset(centerX - 160f, y), Offset(centerX + 40f, y), Offset(centerX + 160f, y))
        }
        val scaled = waitForPlacement(obj, "scale saved") { it.localTransform!!.uniformScale > 1.2f }
        assertTrue(scaled.localTransform!!.uniformScale <= 5f)

        // Drag with one finger to a new spot on the floor.
        engine.nextHit = engine.floorHit(Vector3(0.3f, 0f, -1.7f))
        compose.onNodeWithTag("ar_gestures").performTouchInput { swipe(Offset(centerX, height * 0.3f), Offset(centerX + 120f, height * 0.25f), 500) }
        val moved = waitForPlacement(obj, "move saved") { m ->
            val a = engine.anchors.values.firstOrNull { it.pose.position.distanceTo(Vector3(0.3f, 0f, -1.7f)) < 1e-3f } ?: return@waitForPlacement false
            a.pose.compose(m.localTransform!!.pose).position.distanceTo(Vector3(0.3f, 0f, -1.7f)) < 1e-3f
        }
        assertEquals(1, moved.relocalization.references.size)
        e2e.tap("Done")

        // Lock, unlock, hide and show.
        e2e.tap("Lock")
        waitForPlacement(obj, "locked") { it.locked }
        // The view has the lock too (it reaches the AR state a moment after the database).
        e2e.waitForText("Unlock")
        compose.onNodeWithTag("ar_gestures").performTouchInput { swipe(Offset(centerX, height * 0.3f), Offset(centerX + 100f, height * 0.3f), 400) }
        e2e.waitForText("locked")
        e2e.tap("Unlock")
        waitForPlacement(obj, "unlocked") { !it.locked }
        e2e.tap("Hide")
        waitForPlacement(obj, "hidden") { it.hiddenInAr }
        e2e.waitForText("1 hidden")
        assertTrue("hidden ghosts are not drawn", engine.drawn.none { it.id == p.id })
        openTray()
        e2e.tap("Show")
        waitForPlacement(obj, "shown") { !it.hiddenInAr }
        waitForEngine("drawn again") { engine.drawn.any { it.id == p.id } }

        // ── A later session: the native anchor is gone; the saved reference must find it again. ──
        val saved = placement(obj)!!
        engine.newSession("fake-session-2")
        waitForEngine("reference installed") { engine.targets.isNotEmpty() }
        assertEquals(listOf("${saved.id}|${ref.assetId}"), engine.targets.map { it.key })
        assertTrue(engine.targets.single().png.contentEquals(png))
        e2e.waitForText("1 searching")
        shot("28_ar_searching")

        // In the new session the patch is seen somewhere else in a differently oriented world frame;
        // choose it so the ghost comes back in view (the coordinator tests cover arbitrary frames).
        val savedRef = saved.relocalization.references.single()
        val wanted = Pose(Vector3(0.2f, 0f, -2.0f), Quaternions.axisAngle(Vector3(0f, 1f, 0f), 0.6f))
        val newWorldPatch = wanted.compose(savedRef.objectInReference.inverse())
        val key = "${saved.id}|${ref.assetId}"
        engine.sightings.value = mapOf(key to ReferenceSighting(key, newWorldPatch, fullTracking = true))
        e2e.waitForText("1 here")
        val node = engine.drawn.first { it.id == saved.id }
        val nodeWorld = engine.anchors[node.anchorKey]!!.pose.compose(node.transform.pose)
        val expected = newWorldPatch.compose(saved.relocalization.references.single().objectInReference)
        assertTrue("relocalized exactly at sighting ∘ objectInReference", Poses.approxEqual(expected, nodeWorld, 1e-3f, 1e-3f))
        assertEquals(saved.localTransform!!.uniformScale, node.transform.uniformScale, 1e-4f)
        assertTrue(Poses.approxEqual(wanted, nodeWorld, 1e-3f, 1e-3f))
        // Tap the ghost where it is drawn on screen to select it.
        val onScreen = com.ghostnotes.shared.domain.spatial.ar.ScenePicker.screenPosition(engine.camera, node, engine.anchors)!!
        compose.onNodeWithTag("ar_gestures").performTouchInput { click(Offset(onScreen.x, onScreen.y)) }
        e2e.waitForText("Found again from its saved surface")
        shot("29_ar_relocalized")
    }

    @Test
    fun plainSurfaceNeedsHelpLaterAndTapToPlacePutsItBack() {
        val obj = start()
        engine.acceptReferences = false
        openDetail(obj)
        e2e.tap("Place in AR")
        waitPlaceEnabled()
        compose.onNodeWithTag("ar_place").performClick()
        e2e.waitForText("Placed for this session", 30_000)
        val p = waitForPlacement(obj, "session placement saved") { it.hasSpatialData }
        assertEquals(AnchorPersistence.SESSION_ONLY, p.anchor!!.persistence)
        assertTrue(p.relocalization.references.isEmpty())
        assertNotNull("a hint photo is kept for the user", p.relocalization.hintPhotoAssetId)

        e2e.tap("Hint")
        compose.onNodeWithTag("ar_hint_field").performTextReplacement("left of the blue door")
        e2e.tap("Save hint")
        waitForPlacement(obj, "hint saved") { it.relocalization.userHint == "left of the blue door" }

        // New session: nothing can be recognised, so the app asks for help instead of guessing.
        engine.newSession("fake-session-3")
        e2e.waitForText("1 need help")
        assertTrue("nothing is drawn at a guessed position", engine.drawn.none { it.id == p.id })
        openTray()
        e2e.tap("Help")
        e2e.waitForText("Its exact spot was only known in an earlier session")
        e2e.waitForText("left of the blue door")
        shot("30_ar_needs_help")
        e2e.tap("Put it back here")
        e2e.waitForText("Put “Bench note” back")

        // Tap-to-place on the camera view.
        engine.nextHit = engine.floorHit(Vector3(-0.2f, 0f, -1.2f))
        waitPlaceEnabled()
        compose.onNodeWithTag("ar_gestures").performTouchInput { click(center) }
        val again = waitForPlacement(obj, "re-placed") { it.anchor?.sessionId == "fake-session-3" }
        assertEquals(p.id, again.id)
        assertEquals("left of the blue door", again.relocalization.userHint)
        e2e.waitForText("Placed in this session")
        waitForEngine("drawn after re-placing") { engine.drawn.any { it.id == p.id && !it.ghosted } }
    }

    @Test
    fun removeFromSpotKeepsGpsAndDeleteRemovesEverything() {
        val obj = start()
        openDetail(obj)
        e2e.tap("Place in AR")
        waitPlaceEnabled()
        compose.onNodeWithTag("ar_place").performClick()
        val p = waitForPlacement(obj, "placed") { it.hasSpatialData }
        e2e.waitForText("Placed in this session")
        e2e.tap("Remove from spot")
        val cleared = waitForPlacement(obj, "cleared") { !it.hasSpatialData }
        assertEquals(p.geo.coordinate, cleared.geo.coordinate)
        p.relocalization.mediaIds.forEach { id -> assertTrue(runBlocking { e2e.media.get(id) } is com.ghostnotes.shared.core.AppResult.Err) }

        // The detail screen reflects it, then place again and delete from AR.
        e2e.tap("Place a ghost here")
        compose.onNodeWithTag("ar_pick_${obj.id.value}").performClick()
        waitPlaceEnabled()
        compose.onNodeWithTag("ar_place").performClick()
        e2e.waitForText("Placed in this session")
        e2e.tap("Delete")
        e2e.waitForText("Delete permanently?")
        // The dialog's button is the last "Delete" on screen (the panel's chip is behind it).
        val deletes = compose.onAllNodes(androidx.compose.ui.test.hasText("Delete", substring = false) and androidx.compose.ui.test.hasClickAction())
        deletes[deletes.fetchSemanticsNodes().size - 1].performClick()
        e2e.waitForObjects(0)
        assertNull(placement(obj))
    }
}
