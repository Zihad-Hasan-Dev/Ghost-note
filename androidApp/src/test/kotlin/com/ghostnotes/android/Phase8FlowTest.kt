package com.ghostnotes.android

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ghostnotes.shared.core.getOrThrow
import com.ghostnotes.shared.data.GhostJson
import com.ghostnotes.shared.domain.creative.AudioPrograms
import com.ghostnotes.shared.domain.model.Audio
import com.ghostnotes.shared.domain.model.BrushKind
import com.ghostnotes.shared.domain.model.ClipKind
import com.ghostnotes.shared.domain.model.DrawOp
import com.ghostnotes.shared.domain.model.Drawing
import com.ghostnotes.shared.domain.model.DrawingDocument
import com.ghostnotes.shared.domain.model.EffectType
import com.ghostnotes.shared.domain.model.LightPreset
import com.ghostnotes.shared.domain.model.Model3D
import com.ghostnotes.shared.domain.model3d.ModelAssetRepository
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.domain.spatial.GeoMath
import com.ghostnotes.shared.domain.trails.CheckinMethod
import com.ghostnotes.shared.domain.trails.StopChallenge
import com.ghostnotes.shared.domain.trails.TrailKind
import com.ghostnotes.shared.domain.trails.TrailRepository
import com.ghostnotes.shared.platform.LocationProvider
import com.ghostnotes.shared.platform.PickedFile
import com.ghostnotes.shared.platform.RecordingMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
 * Phase 8 end to end, through the real app: a treasure hunt built in the UI and played with a moving GPS (warmer /
 * colder, arrival, riddle, hint, reward, replay); the advanced drawing tools (selection, effects, blend, lock,
 * custom brush, WebP and SVG export); multi-clip audio with ambient recording, cuts, speed and loop, played back
 * on the detail page; and the 3D model library (import a real GLB, make a ghost from it, light and position it,
 * export it, deletion refused while used). Only hardware is scripted.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TestGhostNotesApplication::class, qualifiers = "w393dp-h852dp-xxhdpi")
class Phase8FlowTest {
    private val gps = MovableGps()
    val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val chain: org.junit.rules.RuleChain = org.junit.rules.RuleChain.outerRule { base, _ ->
        object : org.junit.runners.model.Statement() {
            override fun evaluate() {
                org.robolectric.Shadows.shadowOf(org.robolectric.RuntimeEnvironment.getApplication()).grantPermissions(
                    android.Manifest.permission.CAMERA, android.Manifest.permission.RECORD_AUDIO,
                    android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION,
                )
                GlobalContext.get().loadModules(listOf(module { single<LocationProvider> { gps } }), allowOverride = true)
                base.evaluate()
            }
        }
    }.around(compose)
    private val e2e by lazy { E2E(compose) }
    private val koin get() = GlobalContext.get()
    private val outDir = File("build/screenshots").apply { mkdirs() }
    private val home = gps.fix.value.coordinate

    @After
    fun tearDown() = stopKoin()

    private fun start() {
        org.robolectric.shadows.ShadowLog.stream = System.out
        waitText("Your personal layer on the physical world")
        e2e.disableLocationTagging()
    }

    private fun near(m: Double, bearing: Double = 0.0): GeoCoordinate = GeoMath.destination(home, bearing, m)

    private fun shot(name: String) {
        compose.waitForIdle()
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        File(outDir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Types into the text field labelled [label]. */
    private fun type(label: String, text: String, clear: Boolean = false) {
        val n = compose.onNode(hasSetTextAction() and hasText(label))
        runCatching { n.performScrollTo() }
        if (clear) n.performTextClearance()
        n.performTextInput(text)
        compose.waitForIdle()
    }

    private fun swipeCanvas(from: Offset, to: Offset) {
        compose.onNodeWithContentDescription("Drawing canvas").performTouchInput {
            swipe(Offset(width * from.x, height * from.y), Offset(width * to.x, height * to.y), 400)
        }
        compose.waitForIdle()
    }

    /** Polls the database at most every half second, idling the UI in between (saves run on the main thread). */
    private fun waitForDb(what: String, timeoutMs: Long = 30_000, condition: () -> Boolean) {
        var last = 0L
        var ok = false
        e2e.waitFor(what, timeoutMs) {
            compose.waitForIdle()
            val now = System.currentTimeMillis()
            if (now - last >= 500) { last = now; ok = runCatching(condition).getOrDefault(false) }
            ok
        }
    }

    /** Waits for [condition], idling the UI between checks so main-thread coroutines can run. */
    private fun waitIdle(what: String, timeoutMs: Long = 30_000, condition: () -> Boolean) =
        e2e.waitFor(what, timeoutMs) { compose.waitForIdle(); condition() }

    /** Waits for [text] on screen, idling the UI between checks. */
    private fun waitText(text: String, timeoutMs: Long = 30_000) =
        waitIdle("text '$text'", timeoutMs) { compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }

    /** Taps the tool panel tab [name] (a chip or button may have the same text). */
    private fun tab(name: String) {
        compose.onNode(hasText(name) and androidx.compose.ui.test.SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Tab))
            .let { runCatching { it.performScrollTo() }; it.performClick() }
        compose.waitForIdle()
    }

    private fun setPoint(c: GeoCoordinate) {
        e2e.tap("A point")
        type("Latitude", c.latitude.toString())
        type("Longitude", c.longitude.toString())
        e2e.tap("Set these coordinates")
    }

    // ───────────────────────────── Treasure hunt ─────────────────────────────

    @Test
    fun aTreasureHuntIsBuiltAndPlayedWithAMovingGps() {
        start()
        e2e.goTo("Create", "Make something to leave in the world")
        e2e.tap("Treasure hunt")
        waitText("New treasure hunt")
        type("Title", "Moonlit hunt")
        type("Message revealed at the end", "The tea is on me")
        e2e.tap("Save")
        waitText("Saved")

        // Stop 1: a point 100 m north, with a riddle.
        e2e.tap("Add stop")
        waitText("New stop")
        type("Stop name", "Old gate")
        setPoint(near(100.0))
        type("Clue (how to find this stop)", "Where iron meets moss")
        e2e.tap("Riddle")
        type("Question", "What has keys but opens no locks?")
        type("Accepted answers, one per line", "a piano\npiano")
        e2e.tap("Save stop")
        waitText("Edit treasure hunt")

        // Stop 2: 200 m east, a hint, found on arrival.
        e2e.tap("Add stop")
        waitText("New stop")
        type("Stop name", "Tea stall")
        setPoint(near(200.0, 90.0))
        type("Clue (how to find this stop)", "Follow the steam")
        type("Hint text", "Look for the red kettle")
        e2e.tap("Save stop")
        waitText("Edit treasure hunt")
        waitText("Tea stall")
        shot("80_hunt_editor")

        val repo: TrailRepository = koin.get()
        val trail = runBlocking { repo.observeTrails().first().single() }
        assertEquals(TrailKind.TREASURE_HUNT, trail.kind)
        val stops = runBlocking { repo.bundle(trail.id).getOrThrow().stops }
        assertEquals(listOf("Old gate", "Tea stall"), stops.map { it.title })
        val riddle = stops[0].details.challenge as StopChallenge.Riddle
        assertEquals(2, riddle.answerHashes.size)
        assertTrue("answers are not stored in clear", riddle.answerHashes.none { it.contains("piano") })

        // Play: warmer / colder, never the distance.
        e2e.tap("Play")
        e2e.tap("Start")
        waitText("Where iron meets moss")
        waitText("Warm")
        compose.onAllNodes(hasText("Follow the steam")).fetchSemanticsNodes().let { assertTrue("the next clue is hidden", it.isEmpty()) }
        shot("81_hunt_play")
        gps.moveTo(near(97.0))
        waitText("You are here")
        waitText("What has keys but opens no locks?")
        type("Your answer", "a door")
        e2e.tap("Answer")
        waitText("Not quite")
        type("Your answer", "PIANO", clear = true)
        e2e.tap("Answer")
        waitForDb("stop 1 found") { runBlocking { repo.checkins(repo.runs(trail.id).single().id).any { it.completedAt != null } } }
        // The celebration covers the screen until it is tapped away (or closes itself after a few seconds).
        if (compose.onAllNodes(hasText("Found!")).fetchSemanticsNodes().isNotEmpty()) {
            shot("81b_hunt_stop_found")
            e2e.tap("Continue")
        }
        waitText("Follow the steam")

        // A hint, then the last stop: found on arrival, the hunt is complete.
        waitText("Use a hint")
        e2e.tap("Use a hint")
        waitText("Look for the red kettle")
        gps.moveTo(near(199.0, 90.0))
        waitForDb("hunt finished") { runBlocking { repo.runs(trail.id).single().finishedAt != null } }
        waitText("Treasure found!")
        waitText("The tea is on me")
        shot("82_hunt_complete")
        e2e.tap("Close")

        val run = runBlocking { repo.runs(trail.id).single() }
        assertEquals(1, run.hintsUsed)
        val checkins = runBlocking { repo.checkins(run.id) }
        assertEquals(setOf(CheckinMethod.ANSWER, CheckinMethod.GPS), checkins.map { it.method }.toSet())
        assertEquals(1, checkins.first { it.method == CheckinMethod.ANSWER }.attempts)

        // Replay: a new run starts from the first clue.
        e2e.tap("Play again")
        waitForDb("second run") { runBlocking { repo.runs(trail.id).size == 2 } }
        waitText("Where iron meets moss")
    }

    // ───────────────────────────── Drawing ─────────────────────────────

    @Test
    fun advancedDrawingSelectionEffectsBrushesAndExports() {
        start()
        e2e.goTo("Create", "Make something to leave in the world")
        e2e.tap("Drawing")
        e2e.waitForDescription("Drawing canvas")
        swipeCanvas(Offset(0.2f, 0.3f), Offset(0.5f, 0.35f))

        // Select a rectangle and move it.
        e2e.tapDescription("Select")
        swipeCanvas(Offset(0.15f, 0.25f), Offset(0.55f, 0.45f))
        e2e.tapDescription("Move / scale")
        waitIdle("lifted") { compose.onAllNodes(hasContentDescription("Moving: drag, pinch")).fetchSemanticsNodes().isNotEmpty() }
        swipeCanvas(Offset(0.3f, 0.35f), Offset(0.35f, 0.6f))
        e2e.tapDescription("Duplicate selection")
        waitIdle("duplicated") { compose.onAllNodes(hasContentDescription("Moving: drag, pinch")).fetchSemanticsNodes().isNotEmpty() && compose.onAllNodes(hasText("Selecting", substring = true)).fetchSemanticsNodes().isEmpty() }
        e2e.tapDescription("Deselect")

        // A custom brush.
        tab("Brush")
        e2e.tap("Sparkle")
        swipeCanvas(Offset(0.1f, 0.8f), Offset(0.9f, 0.85f))
        e2e.tap("New brush…")
        waitText("New brush")
        e2e.tap("Star")
        e2e.tap("Save brush")
        waitText("My brush 1")
        swipeCanvas(Offset(0.1f, 0.9f), Offset(0.9f, 0.9f))

        // Layer blend, effects (the canvas then shows the finished render), lock.
        tab("Layers")
        e2e.tap("Multiply")
        tab("Effects")
        // The first "Glow" is the layer's effect list (the second, the whole canvas).
        compose.onAllNodes(hasText("Glow") and androidx.compose.ui.test.hasClickAction())[0].let { runCatching { it.performScrollTo() }; it.performClick() }
        compose.waitForIdle()
        waitText("Strength")
        waitIdle("composite") { compose.onAllNodes(hasContentDescription("Drawing with effects")).fetchSemanticsNodes().isNotEmpty() }
        shot("83_drawing_effects")
        tab("Layers")
        e2e.tapDescription("Lock Layer 1")
        waitText("locked")
        e2e.tapDescription("Brush")
        swipeCanvas(Offset(0.1f, 0.5f), Offset(0.9f, 0.5f))
        waitText("is locked")
        e2e.tapDescription("Unlock Layer 1")

        // Export: WebP and SVG, with options.
        val fake = koin.get<FakeMediaPicker>()
        tab("Export")
        e2e.tap("WebP")
        e2e.tap("Export WebP")
        waitIdle("webp export") { fake.exported.any { it.first.endsWith(".webp") } }
        e2e.tap("SVG (vector)")
        e2e.tap("Export SVG")
        waitIdle("svg export") { fake.exported.any { it.first.endsWith(".svg") } }
        val svg = fake.exported.first { it.first.endsWith(".svg") }.second.decodeToString()
        assertTrue(svg.startsWith("<?xml") && svg.contains("<svg") && svg.contains("mix-blend-mode:multiply"))
        assertTrue("non-vector layers are embedded as pictures", svg.contains("data:image/png;base64,"))
        val webp = fake.exported.first { it.first.endsWith(".webp") }.second
        assertEquals("RIFF", webp.copyOfRange(0, 4).decodeToString())

        e2e.tap("Save")
        waitText("This ghost has no location")
        val d = e2e.all().single().content as Drawing
        val doc = GhostJson.decodeFromString(DrawingDocument.serializer(), e2e.mediaBytes(d.documentAssetId).decodeToString())
        val ops = doc.layers.flatMap { it.ops }
        assertEquals(2, ops.filterIsInstance<DrawOp.Lift>().size)
        assertTrue(ops.filterIsInstance<DrawOp.Lift>().any { it.keepOriginal })
        assertTrue(ops.filterIsInstance<DrawOp.Stroke>().any { it.brush == BrushKind.SPARKLE })
        assertNotNull(ops.filterIsInstance<DrawOp.Stroke>().first { it.brush == BrushKind.CUSTOM }.custom)
        assertEquals(EffectType.GLOW, doc.layers.single().effects.single().type)
        assertEquals(com.ghostnotes.shared.domain.model.LayerBlend.MULTIPLY, doc.layers.single().blend)
        assertTrue(!doc.layers.single().locked)
    }

    // ───────────────────────────── Audio ─────────────────────────────

    @Test
    fun multiClipAudioWithAmbientRecordingCutsSpeedAndLoop() {
        start()
        e2e.goTo("Create", "Make something to leave in the world")
        e2e.tap("Audio")
        e2e.tapDescription("Start recording")
        e2e.tapDescription("Stop recording")
        waitText("Record another clip")
        e2e.tap("Ambient sound")
        e2e.tap("Record another clip")
        e2e.tapDescription("Stop recording")
        tab("Clips")
        waitText("Ambient 1")
        assertEquals(RecordingMode.AMBIENT, koin.get<com.ghostnotes.shared.platform.AudioRecorder>().let { (it as FakeAudioRecorder).lastMode })
        // Select the first clip by its name.
        compose.onNode(hasText("Recording 1"), useUnmergedTree = true).performClick()
        compose.waitForIdle()
        tab("Edit")
        waitText("Editing “Recording 1”")
        e2e.tap("Cut 0:01.0 out")
        tab("Playback")
        e2e.tap("1.5×")
        shot("84_audio_clips")
        e2e.tap("Save")
        waitText("This ghost has no location")

        val a = e2e.all().single().content as Audio
        assertEquals(2, a.clips.size)
        assertEquals(listOf(ClipKind.VOICE, ClipKind.AMBIENT), a.clips.map { it.kind })
        assertEquals(1, a.clips[0].cuts.size)
        assertEquals(1.5f, a.speed)
        assertEquals(3_200L * 2 - a.clips[0].cuts.single().lengthMs, AudioPrograms.totalMs(a))

        // Played on the detail page: the edited timeline at 1.5×, with the clock really running.
        e2e.tap("Play")
        waitIdle("playing at 1.5×") { FakeAudioPlayer.created.any { it.currentSpeed == 1.5f && it.state.value.positionMs > 200 } }

        // Organised in Sounds.
        compose.onNodeWithContentDescription("Back").performClick()
        e2e.goTo("Library", "Library")
        // Tap the Sounds shortcut (retried: the library may still be settling).
        waitIdle("Sounds screen") {
            if (compose.onAllNodes(hasText("Search sounds")).fetchSemanticsNodes().isEmpty()) {
                runCatching { compose.onNode(hasText("Sounds", substring = true) and androidx.compose.ui.test.hasClickAction()).let { runCatching { it.performScrollTo() }; it.performClick() } }
                false
            } else true
        }
        waitText("Ambient 1")
        waitText("2 recordings")
        e2e.tap("Ambient")
        waitText("1 recording ")
    }

    // ───────────────────────────── 3D ─────────────────────────────

    @Test
    fun aGlbIsImportedIntoTheLibraryAndUsedByA3dObject() {
        start()
        val fake = koin.get<FakeMediaPicker>()
        val glb = Glb.cube()
        fake.nextFile = PickedFile("paper_lantern.glb", glb)
        e2e.goTo("Create", "Make something to leave in the world")
        e2e.tap("3D model library")
        e2e.tap("Import 3D file")
        waitText("Imported “paper lantern”")
        waitText("12 triangles")
        e2e.tap("New 3D object")
        waitText("New 3D object")
        tab("Light")
        e2e.tap("Sunset")
        tab("Position")
        e2e.tap("Tip forward 90°")
        e2e.tap("Centre on the surface")
        waitIdle("model drawn") { compose.onAllNodes(hasContentDescription("3D object")).fetchSemanticsNodes().isNotEmpty() }
        shot("85_model_studio")
        e2e.tap("Save")
        waitText("This ghost has no location")
        val m = e2e.all().single().content as Model3D
        assertNotNull(m.modelId)
        assertEquals(LightPreset.SUNSET, m.lighting)
        assertEquals(1, m.quarterTurnsX)
        assertEquals(com.ghostnotes.shared.domain.model.ModelPivot.CENTER, m.pivot)
        waitText("From the 3D model library")

        // Export gives back the original file.
        e2e.tap("Export")
        waitIdle("glb export") { fake.exported.any { it.first.endsWith(".glb") } }
        assertTrue(fake.exported.first { it.first.endsWith(".glb") }.second.contentEquals(glb))

        // The library refuses to delete a model in use.
        val models: ModelAssetRepository = koin.get()
        val asset = runBlocking { models.observeAll().first().single() }
        assertEquals(1, runBlocking { models.observeUsage().first()[asset.id] })
        assertTrue(runBlocking { models.delete(asset.id) } is com.ghostnotes.shared.core.AppResult.Err)
    }
}

/** A tiny GLB (a cube with vertex colours) built byte by byte. */
object Glb {
    private fun le32(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
    private fun floats(vararg f: Float) = f.flatMap { le32(it.toRawBits()).toList() }.toByteArray()
    private fun shorts(vararg s: Int) = s.flatMap { listOf(it.toByte(), (it shr 8).toByte()) }.toByteArray()

    fun cube(): ByteArray {
        val p = floats(-1f, -1f, -1f, 1f, -1f, -1f, 1f, 1f, -1f, -1f, 1f, -1f, -1f, -1f, 1f, 1f, -1f, 1f, 1f, 1f, 1f, -1f, 1f, 1f)
        val c = floats(1f, 0.4f, 0.3f, 1f, 0.8f, 0.3f, 0.3f, 0.8f, 0.5f, 0.3f, 0.5f, 1f, 1f, 0.4f, 0.3f, 1f, 0.8f, 0.3f, 0.3f, 0.8f, 0.5f, 0.3f, 0.5f, 1f)
        val idx = shorts(0, 1, 2, 0, 2, 3, 4, 6, 5, 4, 7, 6, 0, 4, 5, 0, 5, 1, 1, 5, 6, 1, 6, 2, 2, 6, 7, 2, 7, 3, 3, 7, 4, 3, 4, 0)
        var bin = p + c + idx
        val json = """{"asset":{"version":"2.0"},"scene":0,"scenes":[{"nodes":[0]}],"nodes":[{"mesh":0,"scale":[1,1.6,1]}],
            "meshes":[{"primitives":[{"attributes":{"POSITION":0,"COLOR_0":1},"indices":2,"material":0}]}],
            "materials":[{"pbrMetallicRoughness":{"baseColorFactor":[1,1,1,1]}}],
            "buffers":[{"byteLength":${bin.size}}],
            "bufferViews":[{"buffer":0,"byteOffset":0,"byteLength":${p.size}},{"buffer":0,"byteOffset":${p.size},"byteLength":${c.size}},{"buffer":0,"byteOffset":${p.size + c.size},"byteLength":${idx.size}}],
            "accessors":[{"bufferView":0,"componentType":5126,"count":8,"type":"VEC3"},{"bufferView":1,"componentType":5126,"count":8,"type":"VEC3"},{"bufferView":2,"componentType":5123,"count":36,"type":"SCALAR"}]}"""
        var j = json.encodeToByteArray()
        while (j.size % 4 != 0) j += ' '.code.toByte()
        while (bin.size % 4 != 0) bin += 0
        val total = 12 + 8 + j.size + 8 + bin.size
        return "glTF".encodeToByteArray() + le32(2) + le32(total) + le32(j.size) + le32(0x4E4F534A) + j + le32(bin.size) + le32(0x004E4942) + bin
    }
}
