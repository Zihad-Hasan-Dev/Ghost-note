package com.ghostnotes.android

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.stopKoin
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Renders the main screens to PNG files in build/screenshots for visual review. Robolectric's
 * native graphics mode draws them with the real Android renderer at a typical phone size.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TestGhostNotesApplication::class, qualifiers = "w393dp-h852dp-xxhdpi")
class ScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val outDir = File("build/screenshots").apply { mkdirs() }

    @After
    fun tearDown() = stopKoin()

    private fun waitForText(text: String) =
        compose.waitUntil(15_000) { compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }

    private fun shot(name: String) {
        compose.waitForIdle()
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        File(outDir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun tab(label: String, wait: String) {
        compose.onNode(hasText(label) and hasClickAction()).performClick()
        waitForText(wait)
    }

    @Test
    fun captureMainScreens() {
        waitForText("Your personal layer on the physical world")
        shot("01_explore")
        tab("Map", "Show a street map?"); shot("02_map")
        tab("Create", "Make something to leave in the world"); shot("03_create")
        compose.onNode(hasText("Text note", substring = false) and hasClickAction()).performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("Note text")).fetchSemanticsNodes().isNotEmpty() }
        shot("04_text_studio")
        compose.onNodeWithContentDescription("Close studio").performClick()
        tab("Library", "Nothing here yet"); shot("05_library")
        tab("Settings", "Stored on this device only"); shot("06_settings")
        compose.onNode(hasText("Diagnostics", substring = true) and hasClickAction()).performScrollTo().performClick()
        waitForText("schema v7"); shot("07_diagnostics")
    }

    /** Landscape is ≥ 600dp wide, so the shell must switch from the bottom bar to a navigation rail. */
    @Test
    @Config(qualifiers = "w852dp-h393dp-land-xxhdpi")
    fun captureLandscapeShell() {
        waitForText("Your personal layer on the physical world")
        shot("08_explore_landscape")
        tab("Settings", "Stored on this device only")
        shot("09_settings_landscape")
    }
}

/** Screenshots of every Phase 2 studio with real content, plus the library and a detail screen. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TestGhostNotesApplication::class, qualifiers = "w393dp-h852dp-xxhdpi")
class StudioScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()
    private val e2e by lazy { E2E(compose) }
    private val outDir = File("build/screenshots").apply { mkdirs() }

    @After
    fun tearDown() = stopKoin()

    private fun shot(name: String) {
        compose.waitForIdle()
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        File(outDir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun swipeCanvas(x0: Float, y0: Float, x1: Float, y1: Float) {
        compose.onNodeWithContentDescription("Drawing canvas").performTouchInput {
            swipe(androidx.compose.ui.geometry.Offset(width * x0, height * y0), androidx.compose.ui.geometry.Offset(width * x1, height * y1), 300)
        }
    }

    private fun create(label: String) {
        e2e.goTo("Create", "Make something to leave in the world")
        e2e.tap(label)
    }

    private fun saveAndReturn() {
        e2e.tap("Save")
        e2e.waitForText("This ghost has no location")
    }

    @Test
    fun captureStudios() {
        org.robolectric.Shadows.shadowOf(org.robolectric.RuntimeEnvironment.getApplication())
            .grantPermissions(android.Manifest.permission.RECORD_AUDIO, android.Manifest.permission.CAMERA)
        e2e.waitForText("Your personal layer on the physical world")
        e2e.disableLocationTagging()

        create("Text note")
        e2e.waitForDescription("Note text")
        compose.onNodeWithContentDescription("Note title").performTextInput("The bench by the lake")
        compose.onNodeWithContentDescription("Note text").performTextInput("We sat here the evening it snowed. ")
        compose.onNodeWithContentDescription("Bold").performClick()
        compose.onNodeWithContentDescription("Note text").performTextInput("Come back in spring.")
        e2e.tap("Theme"); e2e.tap("Moss")
        shot("10_text_studio")
        saveAndReturn()
        shot("11_text_detail")
        compose.onNodeWithContentDescription("Back").performClick()

        create("Drawing")
        e2e.waitForDescription("Drawing canvas")
        e2e.tap("Shapes"); e2e.tap("Star")
        swipeCanvas(0.25f, 0.2f, 0.75f, 0.6f)
        e2e.tap("Brush"); e2e.tap("Neon")
        swipeCanvas(0.1f, 0.75f, 0.9f, 0.7f)
        e2e.tapDescription("Import image")
        e2e.waitForText("Place image")
        shot("12_drawing_image_placement")
        e2e.tap("Place image")
        e2e.tap("Layers")
        shot("13_drawing_layers")
        saveAndReturn()
        e2e.waitForDescription("Drawing · ", 20_000, substring = true)
        shot("14_drawing_detail")
        compose.onNodeWithContentDescription("Back").performClick()

        create("Handwriting")
        e2e.waitForDescription("Drawing canvas")
        e2e.tap("Fountain pen")
        swipeCanvas(0.15f, 0.3f, 0.85f, 0.32f)
        swipeCanvas(0.15f, 0.4f, 0.6f, 0.42f)
        shot("15_handwriting_studio")
        saveAndReturn()
        compose.onNodeWithContentDescription("Back").performClick()

        create("Photo")
        shot("16_photo_choose")
        e2e.tap("Choose from library")
        e2e.waitForText("Rotate")
        shot("17_photo_crop")
        e2e.tap("Frame"); e2e.tap("Instant")
        e2e.tap("Caption")
        compose.onNode(androidx.compose.ui.test.hasSetTextAction() and hasText("Caption")).performTextInput("Tea stall, 6 am")
        shot("18_photo_frame_caption")
        saveAndReturn()
        compose.onNodeWithContentDescription("Back").performClick()

        create("Audio")
        shot("19_audio_ready")
        e2e.tapDescription("Start recording")
        shot("20_audio_recording")
        e2e.tapDescription("Stop recording")
        e2e.waitForText("Record another clip")
        shot("21_audio_trim")
        saveAndReturn()
        compose.onNodeWithContentDescription("Back").performClick()

        create("Sticker & decor")
        e2e.tap("Decor"); e2e.tapDescription("Ribbon")
        shot("22_sticker_studio")
        saveAndReturn()
        compose.onNodeWithContentDescription("Back").performClick()

        create("3D object")
        e2e.tap("Crystal"); e2e.tap("Material"); e2e.tap("Glossy")
        shot("23_model_studio")
        e2e.tap("Style")
        shot("24_style_panel")
        saveAndReturn()
        compose.onNodeWithContentDescription("Back").performClick()

        e2e.goTo("Library", "7 ghosts")
        shot("25_library")
    }
}
