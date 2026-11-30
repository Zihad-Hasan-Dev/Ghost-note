package com.ghostnotes.android

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ghostnotes.shared.core.getOrThrow
import com.ghostnotes.shared.domain.model.Audio
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.model.MediaKind
import com.ghostnotes.shared.domain.model.Photo
import com.ghostnotes.shared.domain.model.RichText
import com.ghostnotes.shared.domain.repository.DraftMedia
import com.ghostnotes.shared.domain.repository.GhostComposer
import com.ghostnotes.shared.domain.repository.GhostDraft
import com.ghostnotes.shared.domain.repository.PlacementRepository
import com.ghostnotes.shared.domain.spatial.DeviceHeading
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.domain.spatial.GeoFix
import com.ghostnotes.shared.domain.spatial.Placement
import com.ghostnotes.shared.domain.spatial.Pose
import com.ghostnotes.shared.domain.spatial.Quaternions
import com.ghostnotes.shared.domain.spatial.Vector3
import com.ghostnotes.shared.domain.spatial.ar.ArVisual
import com.ghostnotes.shared.domain.spatial.ar.CardBacking
import com.ghostnotes.shared.domain.spatial.ar.NodeMotion
import com.ghostnotes.shared.domain.spatial.ar.ReferenceSighting
import com.ghostnotes.shared.domain.spatial.compose
import com.ghostnotes.shared.domain.spatial.inverse
import com.ghostnotes.shared.platform.LocationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Phase 4 end to end: the AR exploration experience through the real screen, view model, shared
 * exploration model, SQLite and files. Only the hardware is scripted: the AR device
 * ([FakeArEngine]), GPS ([FakeLocationProvider]) and compass ([FakeHeadingProvider]).
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TestGhostNotesApplication::class, qualifiers = "w393dp-h852dp-xxhdpi")
class ArExploreFlowTest {
    private val gps = FakeLocationProvider()
    val compose = createAndroidComposeRule<MainActivity>()

    /**
     * The fake GPS, the permissions and AR support must be in place before the activity starts, so
     * the first screens (Explore) are created with them too.
     */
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
    private val engine: FakeArEngine get() = koin.get()
    private val compass: FakeHeadingProvider get() = koin.get()
    private val picker: FakeMediaPicker get() = koin.get()
    private val outDir = File("build/screenshots").apply { mkdirs() }

    @After
    fun tearDown() = stopKoin()

    private fun start() {
        org.robolectric.shadows.ShadowLog.stream = System.out
        e2e.waitForText("Your personal layer on the physical world")
    }

    private fun create(draft: GhostDraft, at: GeoFix? = gps.fix): GhostObject = runBlocking { koin.get<GhostComposer>().create(draft, at).getOrThrow() }

    private fun text(title: String) = create(GhostDraft(GhostObjectType.TEXT, title, content = RichText("Meet me here at sunset")))

    private fun audio(title: String) = create(
        GhostDraft(
            GhostObjectType.AUDIO, title,
            content = Audio("new:audio", "audio/mp4", 3_200, waveform = List(64) { ((it * 37) % 100) / 100f }),
            media = listOf(DraftMedia("new:audio", MediaKind.AUDIO, ByteArray(4096) { (it % 251).toByte() }, "audio/mp4", "m4a")),
        ),
    )

    private fun photo(title: String): GhostObject {
        val img = picker.samplePhoto()
        return create(
            GhostDraft(
                GhostObjectType.PHOTO, title,
                content = Photo("new:orig", "new:render", img.width, img.height, caption = "The old wall"),
                media = listOf(
                    DraftMedia("new:orig", MediaKind.IMAGE, img.bytes, "image/jpeg", "jpg"),
                    DraftMedia("new:render", MediaKind.RENDER, img.bytes, "image/jpeg", "jpg"),
                ),
            ),
        )
    }

    /** A GPS position [meters] away from the fake fix, at [bearingDeg]. */
    private fun offset(meters: Double, bearingDeg: Double): GeoFix {
        val c = gps.fix.coordinate
        val b = bearingDeg * PI / 180
        val lat = c.latitude + meters * cos(b) / 111_320.0
        val lon = c.longitude + meters * sin(b) / (111_320.0 * cos(c.latitude * PI / 180))
        return GeoFix(GeoCoordinate(lat, lon), 4.0, timestampMillis = 2)
    }

    private fun placement(obj: GhostObject): Placement? = runBlocking { koin.get<PlacementRepository>().observeForObject(obj.id).first().firstOrNull() }

    private fun shot(name: String) {
        compose.waitForIdle()
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        File(outDir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Lets the texture baker draw (Robolectric only draws on capture), then waits for the place button. */
    private fun waitPlaceEnabled() = e2e.waitFor("Place here enabled", 30_000) {
        compose.onRoot().captureToImage()
        compose.onAllNodes(hasTestTag("ar_place") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitForEngine(what: String, condition: () -> Boolean) = e2e.waitFor(what, 30_000) { compose.waitForIdle(); compose.onRoot().captureToImage(); condition() }

    private fun openAr() {
        e2e.goTo("Explore", "Explore in AR")
        e2e.tap("Open AR camera")
        e2e.waitForText("Place a ghost here")
    }

    /** Places [obj] from the AR view's own picker, on the floor at [at]. */
    private fun placeFromPicker(obj: GhostObject, at: Vector3) {
        engine.nextHit = engine.floorHit(at)
        compose.onNodeWithTag("ar_open_picker").performClick()
        compose.onNodeWithTag("ar_pick_${obj.id.value}").performClick()
        waitPlaceEnabled()
        compose.onNodeWithTag("ar_place").performClick()
        e2e.waitForText("Placed in this session", 30_000)
    }

    private fun description(tag: String): String =
        compose.onNodeWithTag(tag).fetchSemanticsNode().config[SemanticsProperties.ContentDescription].joinToString()

    @Test
    fun labelsRadarPreviewAudioFiltersAndCameraControls() {
        start()
        val note = text("Bench note")
        val sound = audio("Tea stall sound")
        val pic = photo("Old wall")
        openAr()

        // ── Place three ghosts: each is drawn exactly, with its presentation. ──
        placeFromPicker(note, Vector3(0f, 0f, -1.5f))
        val pNote = placement(note)!!
        e2e.tapDescription("Close")
        placeFromPicker(sound, Vector3(0.35f, 0f, -1.7f))
        val pSound = placement(sound)!!
        e2e.tapDescription("Close")
        placeFromPicker(pic, Vector3(-0.4f, 0f, -1.8f))
        val pPic = placement(pic)!!
        e2e.tapDescription("Close")
        waitForEngine("three ghosts drawn") { engine.drawn.count { !it.ghosted && !it.id.startsWith("preview:") } == 3 }
        val noteNode = engine.drawn.first { it.id == pNote.id }
        assertEquals("notes standing on the floor hover gently", NodeMotion.HOVER, noteNode.motion)
        assertEquals(CardBacking.PHOTO_FRAME, (engine.drawn.first { it.id == pPic.id }.visual as ArVisual.Card).backing)
        val soundCard = engine.drawn.first { it.id == pSound.id }.visual as ArVisual.Card
        assertTrue("audio cards carry their waveform", soundCard.audio!!.levels.isNotEmpty() && !soundCard.audio!!.playing)
        assertTrue("animations on by default", engine.lastDisplayOptions.animate)

        // ── Spatial labels with distances, and the radar. ──
        e2e.waitFor("labels") { compose.onAllNodes(hasTestTag("ar_label_${pNote.id}")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("ar_label_${pNote.id}").assertExists()
        e2e.waitForText("Tea stall sound")
        // Title and distance from the camera ("1.9 m").
        assertTrue(compose.onAllNodes(hasTestTag("ar_label_${pNote.id}") and hasText("Bench note") and hasText(" m", substring = true)).fetchSemanticsNodes().isNotEmpty())
        e2e.waitFor("radar") { runCatching { description("ar_radar") }.getOrNull()?.contains("3 here") == true }
        e2e.waitForText("3 here")
        shot("31_ar_explore_labels")

        // ── Tap a label: the ghost opens with a preview. Audio plays, and its 3D waveform moves. ──
        compose.onNodeWithTag("ar_label_${pSound.id}").performClick()
        e2e.waitForText("Placed in this session")
        compose.onNodeWithTag("ar_preview").assertExists()
        assertTrue(engine.drawn.first { it.id == pSound.id }.selected)
        compose.onNodeWithTag("ar_play").performClick()
        val player = koin.get<com.ghostnotes.shared.platform.AudioPlayerFactory>()
        assertTrue(player.create() is FakeAudioPlayer)
        waitForEngine("waveform playing") { ((engine.drawn.firstOrNull { it.id == pSound.id }?.visual as? ArVisual.Card)?.audio?.playing) == true }
        e2e.waitForText("Pause")
        shot("32_ar_preview_audio")
        e2e.tap("Pause")
        waitForEngine("waveform paused") { ((engine.drawn.first { it.id == pSound.id }.visual as ArVisual.Card).audio?.playing) == false }
        e2e.tapDescription("Close")

        // ── AR settings: type filters, labels, animations. ──
        e2e.tapDescription("AR settings")
        e2e.waitForText("Show these kinds")
        shot("33_ar_settings")
        compose.onNodeWithTag("ar_type_audio").performScrollTo().performClick()
        waitForEngine("audio filtered out") { engine.drawn.none { it.id == pSound.id } }
        e2e.waitForText("1 filtered")
        e2e.node("Floating labels").performClick()
        e2e.waitFor("labels off") { compose.onAllNodes(hasTestTag("ar_label_${pNote.id}")).fetchSemanticsNodes().isEmpty() }
        e2e.node("Animations").performScrollTo().performClick()
        waitForEngine("animations off") { !engine.lastDisplayOptions.animate }
        e2e.tap("Show all kinds")
        waitForEngine("audio back") { engine.drawn.any { it.id == pSound.id } }
        compose.onNodeWithTag("ar_settings").performTouchInput { swipeDown() }
        compose.waitForIdle()

        // ── Camera controls: torch and snapshot. ──
        e2e.waitFor("settings closed") { compose.onAllNodes(hasTestTag("ar_settings")).fetchSemanticsNodes().isEmpty() }
        e2e.tapDescription("Turn the torch on")
        waitForEngine("torch on") { engine.lastCameraControls.torch }
        e2e.tapDescription("Turn the torch off")
        waitForEngine("torch off") { !engine.lastCameraControls.torch }
        e2e.tapDescription("Save a snapshot of this view")
        e2e.waitForText("Snapshot saved")
        val (name, bytes) = picker.exported.last()
        assertTrue(name.startsWith("ghost-notes-ar-") && name.endsWith(".jpg"))
        assertTrue("a real JPEG", bytes.size > 1_000 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte())
    }

    @Test
    fun approximateDirectionsManualRecoveryFoundToastAndRestart() {
        start()
        // A ghost 40 m to the north-east that was only tagged by GPS.
        val far = text("Tea stall")
        runBlocking { koin.get<GhostComposer>().moveTo(far.id, offset(40.0, 45.0)).getOrThrow() }
        val pFar = placement(far)!!
        val bench = text("Bench note")

        // Explore: the compass radar and "Find in AR".
        e2e.goTo("Explore", "Explore in AR")
        e2e.waitFor("explore radar") { runCatching { description("ar_radar") }.getOrNull()?.contains("2 GPS only") == true }
        shot("36_explore_radar")
        e2e.tap("Open AR camera")
        e2e.waitForText("Place a ghost here")

        // Facing north, the ghost is 45° to the right: outside the narrow camera view → an edge arrow on the right.
        compass.heading.value = DeviceHeading(0.0, 10.0, 3)
        e2e.waitFor("edge arrow") { compose.onAllNodes(hasTestTag("ar_edge_${pFar.id}")).fetchSemanticsNodes().isNotEmpty() }
        val edge = compose.onNodeWithTag("ar_edge_${pFar.id}").fetchSemanticsNode().boundsInRoot
        assertTrue("arrow on the right edge", edge.center.x > compose.onRoot().fetchSemanticsNode().boundsInRoot.width / 2f)
        // The fake camera looks down at the floor, so the horizon is above the view: the arrow points up.
        // Hold the phone level and turn towards it: it moves onto the horizon, as an approximate marker (never a label).
        val lookingDown = engine.camera
        engine.camera = FakeArEngine.cameraLookingAt(Vector3(0f, 1.4f, 0f), Vector3(0f, 1.4f, -3f), lookingDown.viewportWidth, lookingDown.viewportHeight)
        compass.heading.value = DeviceHeading(40.0, 10.0, 4)
        e2e.waitFor("horizon marker") { compose.onAllNodes(hasTestTag("ar_horizon_${pFar.id}")).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(compose.onAllNodes(hasTestTag("ar_label_${pFar.id}")).fetchSemanticsNodes().isEmpty())
        assertTrue(engine.drawn.none { it.id == pFar.id })
        assertTrue(description("ar_radar").contains("GPS only"))
        e2e.waitForText("GPS only")
        shot("34_ar_approximate")

        // Manual recovery from the marker.
        compose.onNodeWithTag("ar_horizon_${pFar.id}").performClick()
        e2e.waitForText("Place “Tea stall”")
        e2e.tap("Cancel")

        // Place the bench note on a textured floor, then come back in a new session: it is found again.
        engine.camera = lookingDown
        engine.nextHit = engine.floorHit(Vector3(0f, 0f, -1.5f))
        compose.onNodeWithTag("ar_open_picker").performClick()
        compose.onNodeWithTag("ar_pick_${bench.id.value}").performClick()
        waitPlaceEnabled()
        compose.onNodeWithTag("ar_place").performClick()
        e2e.waitForText("The surface was remembered", 30_000)
        e2e.tapDescription("Close")
        val saved = placement(bench)!!
        val ref = saved.relocalization.references.single()

        engine.newSession("fake-session-2")
        waitForEngine("reference installed") { engine.targets.isNotEmpty() }
        e2e.waitForText("1 searching")
        val key = "${saved.id}|${ref.assetId}"
        val wanted = Pose(Vector3(0.1f, 0f, -1.8f), Quaternions.axisAngle(Vector3(0f, 1f, 0f), 0.4f))
        engine.sightings.value = mapOf(key to ReferenceSighting(key, wanted.compose(ref.objectInReference.inverse()), fullTracking = true))
        e2e.waitForText("Found “Bench note”")
        compose.onNodeWithTag("ar_found").assertExists()
        waitForEngine("drawn after recognition") { engine.drawn.any { it.id == saved.id } }
        shot("35_ar_found")

        // Restart tracking: a new session; the ghost is looked for again rather than kept at a stale spot.
        e2e.tapDescription("AR settings")
        e2e.waitForText("Camera and tracking")
        compose.onNodeWithText("Restart tracking").performScrollTo().performClick()
        e2e.waitForText("Tracking restarted")
        assertEquals(1, engine.resets)
        waitForEngine("not drawn after restart") { engine.drawn.none { it.id == saved.id } }
        e2e.waitForText("1 searching")
        assertFalse(engine.drawn.any { it.id == pFar.id })
    }

    @Test
    @Config(qualifiers = "w852dp-h393dp-land-xxhdpi")
    fun landscapeKeepsTheMiddleOfTheViewClear() {
        start()
        val note = text("Bench note")
        // The GL view would be landscape too.
        engine.camera = FakeArEngine.cameraLookingAt(Vector3(0f, 1.4f, 0f), Vector3(0f, 0f, -1.5f), 2556, 1179)
        openAr()
        placeFromPicker(note, Vector3(0f, 0f, -1.5f))
        e2e.tapDescription("Close")
        val pid = placement(note)!!.id
        e2e.waitFor("label in landscape") { compose.onAllNodes(hasTestTag("ar_label_$pid")).fetchSemanticsNodes().isNotEmpty() }
        val radar = compose.onNodeWithTag("ar_radar").fetchSemanticsNode().boundsInRoot
        val panel = compose.onNodeWithTag("ar_browse").fetchSemanticsNode().boundsInRoot
        val label = compose.onNodeWithTag("ar_label_$pid").fetchSemanticsNode().boundsInRoot
        val width = compose.onRoot().fetchSemanticsNode().boundsInRoot.width
        assertTrue("radar on the left, panel on the right", radar.right < panel.left && radar.left < width / 3f && panel.right > width * 2f / 3f)
        assertTrue("the panel leaves the middle free", panel.width < width * 0.6f)
        assertTrue("the label is not under the panel", label.bottom <= panel.top || label.right <= panel.left)
        shot("37_ar_landscape")
    }

    @Test
    fun findInArHighlightsTheGhostBeingLookedFor() {
        start()
        val bench = text("Bench note")
        openAr()
        placeFromPicker(bench, Vector3(0f, 0f, -1.5f))
        e2e.tapDescription("Close")
        e2e.tapDescription("Back")
        // From Explore's nearby list (the session still knows it exactly).
        e2e.waitForText("Find in AR")
        e2e.tap("Find in AR")
        e2e.waitForText("Place a ghost here")
        waitForEngine("focused node") { engine.drawn.any { it.id == placement(bench)!!.id && it.focused } }
    }

    /** Phase 7: the camera view follows visibility rules and covers secret titles, live. */
    @Test
    fun visibilityRulesAndSecretsInTheCameraView() {
        start()
        val note = text("Bench note")
        val other = text("Kettle")
        openAr()
        placeFromPicker(note, Vector3(0f, 0f, -1.5f))
        e2e.tapDescription("Close")
        placeFromPicker(other, Vector3(0.4f, 0f, -1.7f))
        e2e.tapDescription("Close")
        val pNote = placement(note)!!.id
        val pOther = placement(other)!!.id
        waitForEngine("both drawn") { engine.drawn.count { !it.ghosted && !it.id.startsWith("preview:") } == 2 }
        val special = koin.get<com.ghostnotes.shared.domain.special.SpecialRepository>()

        // Hidden: out of the world at once, the other stays.
        runBlocking { special.setVisibility(note.id, com.ghostnotes.shared.domain.special.VisibilityPolicy(com.ghostnotes.shared.domain.special.VisibilityMode.HIDDEN)).getOrThrow() }
        waitForEngine("hidden ghost removed") { engine.drawn.none { it.id == pNote } && engine.drawn.any { it.id == pOther } }

        // Only on other weekdays: not now either.
        val today = java.time.LocalDate.now().dayOfWeek.value
        val otherDays = (1..7).filter { it != today }.toSet()
        runBlocking {
            special.setVisibility(note.id, com.ghostnotes.shared.domain.special.VisibilityPolicy(conditions = com.ghostnotes.shared.domain.special.VisibilityConditions(daysOfWeek = otherDays))).getOrThrow()
        }
        waitForEngine("still out (not today)") { engine.drawn.none { it.id == pNote } }

        // Every day again, plus a distance condition: found here in AR, so it is within any distance.
        runBlocking {
            special.setVisibility(note.id, com.ghostnotes.shared.domain.special.VisibilityPolicy(conditions = com.ghostnotes.shared.domain.special.VisibilityConditions(maxDistanceM = 5))).getOrThrow()
        }
        waitForEngine("back in the world") { engine.drawn.any { it.id == pNote } }

        // A secret with a hidden title: its label says "Secret ghost".
        runBlocking { special.setSecret(other.id, com.ghostnotes.shared.domain.special.SecretSettings(hideTitle = true)).getOrThrow() }
        // The covered card is baked into a new texture on the next draw, so wait with draws.
        waitForEngine("secret label") { compose.onAllNodes(hasTestTag("ar_label_$pOther") and hasText("Secret ghost", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(compose.onAllNodes(hasTestTag("ar_label_$pOther") and hasText("Kettle", substring = true)).fetchSemanticsNodes().isEmpty())
        shot("67_ar_phase7_rules")
    }
}

private fun androidx.compose.ui.test.SemanticsNodeInteractionsProvider.onNodeWithText(text: String) =
    onNode(androidx.compose.ui.test.hasText(text) and androidx.compose.ui.test.hasClickAction())

private fun androidx.compose.ui.test.TouchInjectionScope.swipeDown() = swipe(Offset(centerX, top + 20f), Offset(centerX, bottom), 300)
