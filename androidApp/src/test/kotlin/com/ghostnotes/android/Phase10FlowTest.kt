package com.ghostnotes.android

import android.content.ComponentCallbacks2
import android.content.Intent
import android.graphics.Bitmap
import android.os.PowerManager
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ghostnotes.shared.core.MemoryPressure
import com.ghostnotes.shared.core.PowerMonitor
import com.ghostnotes.shared.core.TrimLevel
import com.ghostnotes.shared.core.getOrThrow
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.model.MediaKind
import com.ghostnotes.shared.domain.model.Photo
import com.ghostnotes.shared.domain.model.RichText
import com.ghostnotes.shared.domain.repository.DraftMedia
import com.ghostnotes.shared.domain.repository.GhostComposer
import com.ghostnotes.shared.domain.repository.GhostDraft
import com.ghostnotes.shared.domain.repository.MediaRepository
import com.ghostnotes.shared.platform.AppDirectories
import com.ghostnotes.ui.media.MediaLoader
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import org.koin.core.context.stopKoin
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Phase 10 quality checks on the real app: an accessibility audit of every main screen (every control is named and
 * at least 48 dp to touch), large fonts, a small phone and a tablet, background/foreground and recreation, memory
 * pressure, battery saver, a device without AR, missing permissions and a damaged photo file.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TestGhostNotesApplication::class, qualifiers = "w393dp-h852dp-xxhdpi")
class Phase10FlowTest {
    /** Puts the font scale back after a test that changed it. */
    private val fontScale = object : ExternalResource() {
        override fun after() { RuntimeEnvironment.setFontScale(1f) }
    }
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(fontScale).around(compose)

    private val e2e by lazy { E2E(compose) }
    private val koin get() = GlobalContext.get()
    private val outDir = File("build/screenshots").apply { mkdirs() }

    @After
    fun tearDown() = stopKoin()

    private fun start() {
        org.robolectric.shadows.ShadowLog.stream = System.out
        e2e.waitForText("Your personal layer on the physical world")
    }

    private fun shot(name: String) {
        compose.waitForIdle()
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        File(outDir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun shown(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun seedNote(title: String, text: String): GhostObject = runBlocking {
        koin.get<GhostComposer>().create(GhostDraft(GhostObjectType.TEXT, title, "", content = RichText(text))).getOrThrow()
    }

    private fun seedPhoto(title: String): GhostObject = runBlocking {
        val jpeg = FakeMediaPicker().samplePhoto().bytes
        koin.get<GhostComposer>().create(
            GhostDraft(
                GhostObjectType.PHOTO, title, "",
                content = Photo("new:original", "new:render", 640, 480),
                media = listOf(
                    DraftMedia("new:original", MediaKind.IMAGE, jpeg, "image/jpeg", "jpg"),
                    DraftMedia("new:render", MediaKind.RENDER, jpeg, "image/jpeg", "jpg"),
                ),
            ),
        ).getOrThrow()
    }

    private fun backToTop() {
        repeat(6) {
            compose.waitForIdle()
            if (compose.onAllNodes(hasText("Settings", substring = false) and hasClickAction()).fetchSemanticsNodes().isNotEmpty()) return
            compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        }
    }

    private fun openSettings(row: String, expected: String) {
        backToTop()
        e2e.goTo("Settings", "Stored on this device only")
        e2e.tap(row)
        e2e.waitForText(expected)
    }

    // ───────────── Accessibility audit ─────────────

    /**
     * Every control a finger or a screen reader can activate on the current screen: it must have a name (text or
     * content description) and a touch area of at least [MIN_TOUCH_DP] in both directions (Material and Apple
     * guidelines; Material components reach it with their own touch padding).
     */
    private fun audit(screen: String): List<String> {
        compose.waitForIdle()
        val density = compose.activity.resources.displayMetrics.density
        val rootBounds = compose.onRoot().fetchSemanticsNode().boundsInRoot
        val nodes = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes(atLeastOneRootRequired = false)
        val problems = ArrayList<String>()
        for (n in nodes) {
            val b = n.boundsInRoot
            // Off screen (scrolled away) or zero-sized: not something the user can touch now.
            if (b.width <= 0f || b.height <= 0f || !b.overlaps(rootBounds)) continue
            val label = label(n)
            if (label.isBlank()) problems += "$screen: a control without a name at ${b.topLeft} (${n.config})"
            val touch = n.touchBoundsInRoot
            val wDp = touch.width / density
            val hDp = touch.height / density
            if (wDp < MIN_TOUCH_DP - 0.5f || hDp < MIN_TOUCH_DP - 0.5f) problems += "$screen: “$label” is ${wDp.toInt()}×${hDp.toInt()} dp to touch"
        }
        return problems
    }

    private fun label(n: SemanticsNode): String {
        val c = n.config
        val parts = ArrayList<String>()
        c.getOrNull(SemanticsProperties.ContentDescription)?.let { parts += it }
        c.getOrNull(SemanticsProperties.Text)?.let { t -> parts += t.map { it.text } }
        c.getOrNull(SemanticsProperties.EditableText)?.let { parts += it.text }
        c.getOrNull(SemanticsProperties.StateDescription)?.let { parts += it }
        // A row whose text lives in children that were not merged (e.g. a custom row): look one level down.
        if (parts.isEmpty()) n.children.forEach { ch -> ch.config.getOrNull(SemanticsProperties.Text)?.let { t -> parts += t.map { it.text } } }
        return parts.joinToString(" ").trim()
    }

    @Test
    fun everyMainScreenPassesTheAccessibilityAudit() {
        start()
        seedNote("Bench letter", "Meet me here in spring")
        val photo = seedPhoto("Tea stall")
        val problems = ArrayList<String>()
        problems += audit("Explore")
        e2e.goTo("Map", "Map"); problems += audit("Map")
        e2e.goTo("Create", "Text note"); problems += audit("Create")
        e2e.goTo("Library", "Bench letter"); problems += audit("Library")
        e2e.tap("Tea stall")
        e2e.waitForText("Tea stall")
        problems += audit("Photo details")
        backToTop()
        e2e.goTo("Settings", "Stored on this device only"); problems += audit("Settings")
        for ((row, expected) in listOf("Security" to "App lock", "Backup & restore" to "Back up now", "Storage" to "Ghost Notes uses", "Privacy & data" to "What Ghost Notes keeps")) {
            openSettings(row, expected)
            problems += audit(row)
        }
        backToTop()
        e2e.goTo("Create", "Text note")
        e2e.tap("Text note")
        e2e.waitForDescription("Note text")
        problems += audit("Text studio")
        assertTrue(photo.title.isNotEmpty())
        assertTrue("Accessibility problems:\n" + problems.joinToString("\n"), problems.isEmpty())
    }

    @Test
    fun largeFontsKeepTheMainScreensUsable() {
        // Restarted with the font scale an older or low-vision user picks (Android's largest default step is 2.0).
        RuntimeEnvironment.setFontScale(1.6f)
        compose.activityRule.scenario.recreate()
        start()
        assertEquals(1.6f, compose.activity.resources.configuration.fontScale, 0.01f)
        seedNote("Bench letter", "Meet me here in spring")
        shot("100_large_font_explore")
        val problems = ArrayList<String>()
        problems += audit("Explore (large font)")
        e2e.goTo("Library", "Bench letter"); problems += audit("Library (large font)"); shot("101_large_font_library")
        e2e.goTo("Settings", "Stored on this device only"); problems += audit("Settings (large font)"); shot("102_large_font_settings")
        e2e.goTo("Create", "Text note"); shot("103_large_font_create")
        assertTrue(shown("Handwriting"))
        assertTrue("Accessibility problems:\n" + problems.joinToString("\n"), problems.isEmpty())
    }

    // ───────────── Screen sizes ─────────────

    private fun visitDestinations(prefix: String) {
        start()
        seedNote("Bench letter", "Meet me here in spring")
        shot("${prefix}_explore")
        e2e.goTo("Map", "Map"); shot("${prefix}_map")
        e2e.goTo("Create", "Text note"); shot("${prefix}_create")
        e2e.goTo("Library", "Bench letter"); shot("${prefix}_library")
        e2e.goTo("Settings", "Stored on this device only"); shot("${prefix}_settings")
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp-mdpi")
    fun smallPhoneShowsEveryDestination() {
        visitDestinations("104_small_phone")
        // Bottom navigation on a compact width.
        assertTrue(compose.onAllNodes(hasContentDescription("Ghost Notes")).fetchSemanticsNodes().isEmpty())
        assertTrue(audit("Settings (small phone)").isEmpty())
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-xhdpi")
    fun tabletUsesTheNavigationRailAndAReadableWidth() {
        visitDestinations("105_tablet")
        // A navigation rail (with the app mark at its top) instead of the bottom bar.
        assertTrue(compose.onAllNodes(hasContentDescription("Ghost Notes")).fetchSemanticsNodes().isNotEmpty())
        // Content is capped at a readable width instead of stretching across 1280 dp.
        val density = compose.activity.resources.displayMetrics.density
        val card = compose.onAllNodes(hasText("Stored on this device only", substring = true)).fetchSemanticsNodes().first()
        assertTrue("content width ≤ 720 dp", card.boundsInRoot.width / density <= 721f)
    }

    // ───────────── Lifecycle ─────────────

    @Test
    fun backgroundForegroundAndRecreationKeepUnsavedWork() {
        start()
        e2e.disableLocationTagging()
        e2e.goTo("Create", "Text note")
        e2e.tap("Text note")
        e2e.waitForDescription("Note text")
        compose.onNodeWithContentDescription("Note title").performTextInput("Half a thought")
        compose.onNodeWithContentDescription("Note text").performTextInput("Written before a phone call")
        compose.waitForIdle()

        // A phone call: the app goes to the background and comes back.
        val scenario = compose.activityRule.scenario
        scenario.moveToState(Lifecycle.State.CREATED)
        // Going to the background writes the crash-safe draft at once (no 2.5 s wait).
        val drafts = File(koin.get<AppDirectories>().root.toString(), "drafts")
        e2e.waitFor("draft written on background", 20_000) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper(200, java.util.concurrent.TimeUnit.MILLISECONDS)
            drafts.walkTopDown().any { it.name == "draft.json" && it.readText().contains("before a phone call") }
        }
        scenario.moveToState(Lifecycle.State.RESUMED)
        e2e.waitForText("Written before a phone call")

        // A configuration change (rotation, dark mode, split screen) rebuilds the activity; the studio survives.
        scenario.recreate()
        e2e.waitForText("Written before a phone call")
        e2e.waitForText("Half a thought")
        shot("106_after_recreate")
    }

    @Test
    fun memoryPressureEmptiesTheCachesAndTheAppCarriesOn() {
        start()
        repeat(3) { seedPhoto("Photo $it") }
        e2e.goTo("Library", "Photo 2")
        val loader = koin.get<MediaLoader>()
        e2e.waitFor("thumbnails decoded") { compose.waitForIdle(); loader.cachedCount > 0 }
        val pressure = koin.get<MemoryPressure>()
        // The picture cache and the posed-mesh cache are registered; the 3D model cache registers when first created.
        assertTrue(pressure.registered.toString(), "images" in pressure.registered && "posed-meshes" in pressure.registered)
        koin.get<com.ghostnotes.ui.media.ModelLoader>()
        assertTrue("models" in pressure.registered)

        // The system is about to kill background apps: Android calls onTrimMemory on the main thread.
        compose.runOnUiThread { RuntimeEnvironment.getApplication().onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE) }
        assertEquals(TrimLevel.CRITICAL, pressure.lastLevel.value)
        assertEquals(0L, loader.cachedBytes)

        // The app keeps working: the photos decode again when shown.
        e2e.tap("Photo 1")
        e2e.waitForText("Photo 1")
        e2e.waitFor("decoded again") { compose.waitForIdle(); loader.cachedCount > 0 }
    }

    // ───────────── Battery ─────────────

    @Test
    fun batterySaverStopsDecorativeMotionEverywhere() {
        start()
        val app = RuntimeEnvironment.getApplication()
        val power = app.getSystemService(PowerManager::class.java)
        Shadows.shadowOf(power).setIsPowerSaveMode(true)
        app.sendBroadcast(Intent(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED))
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        val monitor = koin.get<PowerMonitor>()
        e2e.waitFor("battery saver seen") { monitor.powerSaving.value }

        e2e.goTo("Settings", "Stored on this device only")
        e2e.waitForText("Battery saver on · motion paused")
        shot("107_battery_saver")

        // AR keeps tracking, without its animations.
        koin.get<FakeCapabilityChecker>().supported()
        Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.CAMERA)
        val engine = koin.get<FakeArEngine>()
        e2e.goTo("Explore", "Your personal layer on the physical world")
        e2e.tap("Open AR camera")
        e2e.waitFor("AR running with options") { compose.waitForIdle(); engine.status.value is com.ghostnotes.shared.domain.spatial.ar.ArSessionStatus.Running }
        e2e.waitFor("animations off") { compose.waitForIdle(); !engine.lastDisplayOptions.animate }

        Shadows.shadowOf(power).setIsPowerSaveMode(false)
        app.sendBroadcast(Intent(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED))
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        e2e.waitFor("animations back") { compose.waitForIdle(); engine.lastDisplayOptions.animate }
    }

    // ───────────── Devices and permissions ─────────────

    @Test
    fun deviceWithoutArAndWithoutPermissionsExplainsAndStillWorks() {
        // FakeCapabilityChecker reports "unsupported" by default, like a phone that is not ARCore certified.
        start()
        e2e.waitForText("AR not supported")
        // No permission was granted: location and camera explain themselves and offer to ask.
        e2e.waitForText("Allow location")
        e2e.waitForText("Allow camera")
        shot("108_no_ar_no_permissions")
        // Everything that does not need AR or GPS works.
        e2e.disableLocationTagging()
        seedNote("Indoor note", "Works without AR")
        e2e.goTo("Library", "Indoor note")
        e2e.goTo("Map", "Map")
        openSettings("Permissions", "Camera")
        assertTrue(shown("Location"))
        assertTrue(shown("Microphone"))
    }

    // ───────────── Media corruption ─────────────

    @Test
    fun aDamagedPhotoFileIsShownAsMissingNotACrash() {
        start()
        val photo = seedPhoto("Rainy window")
        val content = photo.content as Photo
        val media = koin.get<MediaRepository>()
        val path = runBlocking { media.absolutePath(media.get(content.renderAssetId).getOrThrow()) }
        // Half the file is lost (an interrupted copy, a failing card).
        File(path).let { f -> f.writeBytes(f.readBytes().copyOf(f.length().toInt() / 3)) }
        File(runBlocking { media.absolutePath(media.get(content.originalAssetId).getOrThrow()) }).writeBytes(ByteArray(64) { 7 })
        koin.get<MediaLoader>().trim(TrimLevel.CRITICAL)

        e2e.goTo("Library", "Rainy window")
        e2e.tap("Rainy window")
        e2e.waitForText("Rainy window")
        // Said plainly, instead of an empty frame or an endless spinner.
        e2e.waitForText("file is missing or damaged")
        shot("109_damaged_photo")
        // Data health finds and names it.
        openSettings("Data health", "Check now")
        e2e.tap("Check now")
        e2e.waitForText("wrong size", 30_000)
        assertTrue(shown("Rainy window"))
    }

    private companion object {
        const val MIN_TOUCH_DP = 48f
    }
}
