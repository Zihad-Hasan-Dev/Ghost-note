package com.ghostnotes.android

import android.graphics.BitmapFactory
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.click
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ghostnotes.shared.data.GhostJson
import com.ghostnotes.shared.domain.model.Audio
import com.ghostnotes.shared.domain.model.BrushKind
import com.ghostnotes.shared.domain.model.CaptionPosition
import com.ghostnotes.shared.domain.model.DrawOp
import com.ghostnotes.shared.domain.model.Drawing
import com.ghostnotes.shared.domain.model.DrawingDocument
import com.ghostnotes.shared.domain.model.Handwriting
import com.ghostnotes.shared.domain.model.MaterialKind
import com.ghostnotes.shared.domain.model.MediaIntegrity
import com.ghostnotes.shared.domain.model.Model3D
import com.ghostnotes.shared.domain.model.Photo
import com.ghostnotes.shared.domain.model.PhotoFrame
import com.ghostnotes.shared.domain.model.PrimitiveShape
import com.ghostnotes.shared.domain.model.ShapeKind
import com.ghostnotes.shared.domain.model.Sticker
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

/**
 * Every Phase 2 studio, driven through the real UI on the JVM with Android's real renderer
 * (Robolectric native graphics), checking what ends up in SQLite and in the media files.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TestGhostNotesApplication::class, qualifiers = "w393dp-h852dp-xxhdpi")
class StudioFlowsTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()
    private val e2e by lazy { E2E(compose) }

    @After
    fun tearDown() = stopKoin()

    private fun start() {
        org.robolectric.shadows.ShadowLog.stream = System.out
        // The JVM has no permission dialogs; grant what the studios ask for, as a user would.
        org.robolectric.Shadows.shadowOf(org.robolectric.RuntimeEnvironment.getApplication())
            .grantPermissions(android.Manifest.permission.RECORD_AUDIO, android.Manifest.permission.CAMERA)
        e2e.waitForText("Your personal layer on the physical world")
        e2e.disableLocationTagging()
        e2e.goTo("Create", "Make something to leave in the world")
    }

    private fun backToCreate() {
        compose.onNodeWithContentDescription("Back").performClick()
        e2e.goTo("Create", "Make something to leave in the world")
    }

    private fun swipeCanvas(from: Offset, to: Offset) {
        compose.onNodeWithContentDescription("Drawing canvas").performTouchInput {
            swipe(Offset(width * from.x, height * from.y), Offset(width * to.x, height * to.y), 400)
        }
        compose.waitForIdle()
    }

    private fun document(assetId: String): DrawingDocument =
        GhostJson.decodeFromString(DrawingDocument.serializer(), e2e.mediaBytes(assetId).decodeToString())

    private fun assertFilesHealthy() = runBlocking {
        e2e.all().forEach { obj ->
            val assets = e2e.media.observeForObject(obj.id).first()
            assertEquals("files of ${obj.title}", obj.content.mediaIds, assets.map { it.id }.toSet())
            assets.forEach { assertEquals(MediaIntegrity.OK, e2e.media.verify(it)) }
        }
    }

    @Test
    fun handwritingIsWrittenUndoneRedoneSavedAndEdited() {
        start()
        e2e.tap("Handwriting")
        e2e.waitForDescription("Drawing canvas")
        swipeCanvas(Offset(0.2f, 0.3f), Offset(0.8f, 0.4f))
        e2e.tapDescription("Undo")
        e2e.tapDescription("Redo")
        e2e.tap("Fountain pen")
        swipeCanvas(Offset(0.2f, 0.6f), Offset(0.7f, 0.65f))
        e2e.tap("Save")
        e2e.waitForText("This ghost has no location")

        val hw = e2e.all().single().content as Handwriting
        assertEquals(2, hw.strokeCount)
        val doc = document(hw.documentAssetId)
        val strokes = doc.layers.single().ops.filterIsInstance<DrawOp.Stroke>()
        assertEquals(listOf(BrushKind.PEN, BrushKind.FOUNTAIN), strokes.map { it.brush })
        val png = e2e.mediaBytes(hw.renderAssetId)
        val bmp = BitmapFactory.decodeByteArray(png, 0, png.size)
        assertEquals(doc.width, bmp.width)
        assertEquals(doc.height, bmp.height)

        // Edit: add a stroke, then save again; the old document and render files are replaced.
        e2e.tap("Edit")
        e2e.waitForDescription("Drawing canvas")
        swipeCanvas(Offset(0.3f, 0.8f), Offset(0.6f, 0.85f))
        e2e.tap("Save")
        e2e.waitForText("This ghost has no location") // back on the detail screen once saved
        assertEquals(3, (e2e.all().single().content as Handwriting).strokeCount)
        assertFilesHealthy()
    }

    @Test
    fun drawingWithShapesFillLayersAndAnImportedImage() {
        start()
        e2e.tap("Drawing")
        e2e.waitForDescription("Drawing canvas")
        e2e.tap("Shapes")
        e2e.tap("Rectangle")
        swipeCanvas(Offset(0.2f, 0.2f), Offset(0.6f, 0.6f))
        e2e.tapDescription("Fill")
        compose.onNodeWithContentDescription("Drawing canvas").performTouchInput { click(Offset(width * 0.4f, height * 0.4f)) }
        compose.waitUntil(20_000) { runCatching { e2e.node("Filling").assertDoesNotExist(); true }.getOrDefault(false) }
        e2e.tap("Layers")
        e2e.tap("Add layer")
        e2e.tapDescription("Brush")
        swipeCanvas(Offset(0.1f, 0.8f), Offset(0.9f, 0.8f))
        e2e.tapDescription("Import image")
        e2e.waitForText("Place image")
        e2e.tap("Place image")
        e2e.tap("Save")
        e2e.waitForText("This ghost has no location")

        val d = e2e.all().single().content as Drawing
        assertEquals(2, d.layerCount)
        assertEquals(1, d.images.size)
        val doc = document(d.documentAssetId)
        val first = doc.layers[0].ops
        val second = doc.layers[1].ops
        assertEquals(ShapeKind.RECTANGLE, (first[0] as DrawOp.Shape).shape)
        assertTrue(first[1] is DrawOp.Fill)
        assertTrue(second[0] is DrawOp.Stroke)
        assertEquals(d.images.keys.single(), (second[1] as DrawOp.Image).imageKey)
        assertFilesHealthy()

        // Export the drawing as PNG and duplicate it.
        e2e.tap("Export")
        val fake = GlobalContext.get().get<FakeMediaPicker>()
        e2e.waitForText("Exported", substring = false)
        assertTrue(fake.exported.single().first.endsWith(".png"))
        e2e.tap("Duplicate")
        e2e.waitForObjects(2)
        assertFilesHealthy()

        // Edit the copy (its detail screen opened after duplicating): the imported image is kept, not re-stored.
        e2e.waitForText("(copy)")
        val copy = e2e.all().first { it.title.endsWith("(copy)") }
        val copyImages = (copy.content as Drawing).images
        e2e.tap("Edit")
        e2e.waitForDescription("Drawing canvas")
        swipeCanvas(Offset(0.2f, 0.1f), Offset(0.8f, 0.15f))
        e2e.tap("Save")
        e2e.waitForText("This ghost has no location")
        val edited = e2e.all().first { it.id == copy.id }.content as Drawing
        assertEquals(copyImages, edited.images)
        assertEquals(5, document(edited.documentAssetId).layers.sumOf { it.ops.size }) // shape, fill, stroke, image + the new stroke
        assertFilesHealthy()
    }

    @Test
    fun recordingPausesWhenTheAppLeavesTheScreen() {
        start()
        e2e.tap("Audio")
        e2e.tapDescription("Start recording")
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        e2e.waitForText("Recording paused because Ghost Notes left the screen")
        e2e.tapDescription("Resume recording")
        e2e.tapDescription("Stop recording")
        e2e.waitForText("Record another clip")
    }

    @Test
    fun photoAudioStickerAnd3DObjects() {
        start()
        // Photo: import, rotate, frame, caption.
        e2e.tap("Photo")
        e2e.tap("Choose from library")
        e2e.waitForText("Rotate")
        e2e.tap("Rotate")
        e2e.tap("Rotate right")
        e2e.tap("Frame")
        e2e.tap("Instant")
        e2e.tap("Caption")
        compose.onNode(androidx.compose.ui.test.hasSetTextAction() and androidx.compose.ui.test.hasText("Caption")).performTextInput("Tea stall")
        e2e.tap("On photo, bottom")
        e2e.tap("Save")
        e2e.waitForText("This ghost has no location")
        val photo = e2e.all().single().content as Photo
        assertEquals(1, photo.edit.quarterTurns)
        assertEquals(PhotoFrame.POLAROID, photo.edit.frame)
        assertEquals(CaptionPosition.OVERLAY_BOTTOM, photo.edit.captionPosition)
        assertEquals("Tea stall", photo.caption)
        val render = e2e.mediaBytes(photo.renderAssetId).let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        assertEquals(480, render.width) // 640×480 rotated a quarter turn
        assertEquals(640, render.height)
        backToCreate()

        // Audio: record, pause, resume, stop, save.
        e2e.tap("Audio")
        e2e.tapDescription("Start recording")
        e2e.tapDescription("Pause recording")
        e2e.tapDescription("Resume recording")
        e2e.tapDescription("Stop recording")
        e2e.waitForText("Record another clip")
        e2e.tap("Save")
        // Generous: a full parallel build (lint, iOS compilation) slows the JVM a lot. Alone this save takes about a second.
        e2e.waitForObjects(2, timeoutMs = 60_000)
        val audio = e2e.all().first { it.content is Audio }.content as Audio
        assertEquals(3_200, audio.durationMs)
        assertEquals(64, audio.waveform.size)
        assertEquals(4096, e2e.mediaBytes(audio.audioAssetId).size)
        e2e.waitForText("This ghost has no location")
        backToCreate()

        // Sticker.
        e2e.tap("Sticker & decor")
        e2e.tapDescription("Heart")
        e2e.tap("Save")
        e2e.waitForObjects(3)
        assertEquals("heart", (e2e.all().first { it.content is Sticker }.content as Sticker).stickerId)
        e2e.waitForText("This ghost has no location")
        backToCreate()

        // 3D object.
        e2e.tap("3D object")
        e2e.tap("Torus")
        e2e.tap("Material")
        e2e.tap("Glass")
        e2e.tap("Save")
        e2e.waitForObjects(4)
        val model = e2e.all().first { it.content is Model3D }.content as Model3D
        assertEquals(PrimitiveShape.TORUS, model.shape)
        assertEquals(MaterialKind.GLASS, model.material)
        assertFilesHealthy()

        // Library lists all four.
        e2e.waitForText("This ghost has no location")
        compose.onNodeWithContentDescription("Back").performClick()
        e2e.goTo("Library", "4 ghosts")
    }

    @Test
    fun unsavedChangesAskBeforeDiscarding() {
        start()
        e2e.tap("Sticker & decor")
        e2e.tapDescription("Heart")
        e2e.tapDescription("Close studio")
        e2e.waitForText("Discard changes?")
        e2e.tap("Keep editing")
        e2e.tapDescription("Close studio")
        e2e.tap("Discard")
        e2e.waitForText("Make something to leave in the world")
        assertTrue(e2e.all().isEmpty())
    }
}
