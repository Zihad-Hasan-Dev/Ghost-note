package com.ghostnotes.android

import android.graphics.Bitmap
import android.view.WindowManager
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ghostnotes.shared.core.AppLifecycleTracker
import com.ghostnotes.shared.core.getOrThrow
import com.ghostnotes.shared.data.backup.BackupService
import com.ghostnotes.shared.data.drafts.DraftRecoveryStore
import com.ghostnotes.shared.domain.library.LibraryRepository
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.model.RichText
import com.ghostnotes.shared.domain.repository.GhostComposer
import com.ghostnotes.shared.domain.repository.GhostDraft
import com.ghostnotes.shared.domain.security.AppLockService
import com.ghostnotes.shared.domain.security.LockState
import com.ghostnotes.shared.platform.AppDirectories
import com.ghostnotes.shared.platform.BiometricOutcome
import com.ghostnotes.shared.platform.PickedFile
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Phase 9 end to end on the real app: the app lock (PIN, wrong PIN, biometrics, relock after the background, the
 * privacy screen's FLAG_SECURE), backups (back up, restore, export encrypted, import and merge), automatic saving
 * (a draft left behind is offered and saved), and the storage, data-health and privacy screens.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TestGhostNotesApplication::class, qualifiers = "w393dp-h852dp-xxhdpi")
class Phase9FlowTest {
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

    private fun seed(title: String, text: String): GhostObject = runBlocking {
        koin.get<GhostComposer>().create(GhostDraft(GhostObjectType.TEXT, title, "", content = RichText(text))).getOrThrow()
    }

    private fun titles(): Set<String> = runBlocking { library.observeAllObjects().first().map { it.title }.toSet() }

    private fun shot(name: String) {
        compose.waitForIdle()
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        File(outDir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun waitDb(what: String, condition: () -> Boolean) {
        var last = 0L
        var ok = false
        e2e.waitFor(what, 30_000) {
            compose.waitForIdle()
            val now = System.currentTimeMillis()
            if (now - last >= 1_000) { last = now; ok = condition() }
            ok
        }
    }

    private fun shown(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun typeTag(tag: String, text: String) {
        compose.onNodeWithTag(tag).let { runCatching { it.performScrollTo() }; it.performTextInput(text) }
        compose.waitForIdle()
    }

    /** Back until the bottom navigation is visible again. */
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

    private fun pin(digits: String) = digits.forEach { compose.onNodeWithTag("pin_$it").performClick(); compose.waitForIdle() }

    @Test
    fun appLockPinBiometricsRelockAndPrivacyScreen() {
        start()
        val lock = koin.get<AppLockService>()
        val bio = koin.get<FakeBiometrics>()
        openSettings("Security", "App lock")
        e2e.tap("Set a PIN")
        typeTag("pin_new", "2580")
        typeTag("pin_repeat", "2580")
        e2e.tap("Turn on app lock")
        e2e.waitForText("App lock is on")
        assertEquals(LockState.Unlocked, lock.state.value)

        // Biometric unlock is enrolled with a (scripted) biometric check.
        e2e.tap("Unlock with fingerprint or face")
        e2e.waitForText("can unlock the app")
        assertTrue(bio.secrets.containsKey(AppLockService.APP_ALIAS))

        // Privacy screen: the window becomes FLAG_SECURE.
        e2e.tap("Hide content in recent apps")
        e2e.waitFor("FLAG_SECURE") {
            compose.waitForIdle()
            var secure = false
            compose.activityRule.scenario.onActivity { secure = it.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0 }
            secure
        }

        // Lock now: the lock screen covers the app; the user cancels the biometric prompt and types a wrong PIN first.
        bio.next = BiometricOutcome.Cancelled
        e2e.tap("Lock now")
        e2e.waitForText("Ghost Notes is locked")
        assertFalse("nothing behind the lock is visible to accessibility", shown("App lock is on"))
        pin("0000")
        e2e.waitForText("Wrong PIN")
        pin("2580")
        e2e.waitFor("unlocked") { compose.waitForIdle(); lock.state.value == LockState.Unlocked }
        e2e.waitForText("Hide content in recent apps") // the same screen, where the user was
        shot("90_security")

        // Leaving the app locks it at once (default); biometrics unlock it.
        val tracker = koin.get<AppLifecycleTracker>()
        compose.runOnUiThread { tracker.onBackground() }
        e2e.waitFor("locked in background") { compose.waitForIdle(); lock.state.value is LockState.Locked }
        bio.next = BiometricOutcome.Success(Unit)
        compose.runOnUiThread { tracker.onForeground() }
        e2e.waitForText("Ghost Notes is locked")
        shot("91_lock_screen")
        compose.onNodeWithContentDescription("Unlock with Fingerprint or face").performClick()
        e2e.waitFor("biometric unlock") { compose.waitForIdle(); lock.state.value == LockState.Unlocked }
    }

    @Test
    fun backUpRestoreExportEncryptedAndImportByMerging() {
        start()
        seed("Bench note", "the bench by the river")
        openSettings("Backup & restore", "Back up now")
        e2e.tap("Back up now")
        e2e.waitForText("Backed up 1 ghost")
        val backups = koin.get<BackupService>()
        assertEquals(1, backups.summaries().size)

        // The ghost is deleted for good, then restored from the backup.
        val bench = runBlocking { library.observeAllObjects().first().single { it.title == "Bench note" } }
        runBlocking { library.deletePermanently(listOf(bench.id)).getOrThrow() }
        assertFalse("Bench note" in titles())
        e2e.tap("Restore")
        e2e.waitForText("Restore this backup?")
        // The dialog's confirm button is the last "Restore".
        compose.onAllNodes(hasText("Restore", substring = false) and hasClickAction()).let { it[it.fetchSemanticsNodes().size - 1].performClick() }
        e2e.waitForText("Restored.")
        waitDb("ghost restored") { "Bench note" in titles() }
        assertTrue(backups.summaries().any { it.manifest.kind == "before_restore" })
        shot("92_backups")

        // Export an encrypted file through the system "Save as" (scripted).
        val picker = koin.get<FakeMediaPicker>()
        e2e.tap("Export to a file")
        e2e.waitForText("Export a backup file")
        typeTag("export_pw", "file-pw-1")
        e2e.tap("Save the file")
        e2e.waitForText("Backup file saved")
        val (name, bytes) = picker.exported.last()
        assertTrue(name.endsWith(".ghostnotes"))
        assertFalse("encrypted: no title in the file", bytes.decodeToString().contains("Bench note"))

        // Import it after deleting the ghost again and adding another: merging brings Bench back and keeps the new one.
        runBlocking { library.deletePermanently(listOf(bench.id)).getOrThrow() }
        seed("Local only", "made after the export")
        picker.nextFile = PickedFile(name, bytes)
        e2e.tap("Import a file")
        e2e.waitForText("This backup file is encrypted.")
        typeTag("import_pw", "file-pw-1")
        e2e.tap("Open")
        e2e.waitForText("Import this backup?")
        e2e.tap("Add what is missing")
        e2e.waitForText("Imported: 1 new ghost")
        waitDb("merged") { titles() == setOf("Bench note", "Local only") }
    }

    @Test
    fun unsavedWorkIsOfferedAfterACrashAndDataScreensWork() {
        start()
        e2e.disableLocationTagging()
        e2e.goTo("Create", "Text note")
        e2e.tap("Text note")
        e2e.waitForDescription("Note text")
        compose.onNodeWithContentDescription("Note title").performTextInput("Unfinished letter")
        compose.onNodeWithContentDescription("Note text").performTextInput("Dear river, I will finish this later")
        // Automatic saving writes a private draft a moment after typing stops.
        val dirs = koin.get<AppDirectories>()
        val draftsDir = File(dirs.root.toString(), "drafts")
        // Robolectric's main clock only moves when told to: let the 2.5 s debounce pass.
        repeat(6) { org.robolectric.shadows.ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS); compose.waitForIdle() }
        waitDb("draft written") { draftsDir.walkTopDown().any { it.name == "draft.json" && it.readText().contains("I will finish this later") } }

        // Simulate the process dying: a copy of the draft is what a crash leaves behind (the live session's own draft
        // is removed when the studio is closed below).
        val live = draftsDir.listFiles()!!.single()
        live.copyRecursively(File(draftsDir, "crashed-session"))
        compose.onNodeWithContentDescription("Close studio").performClick()
        e2e.waitForText("Discard changes?")
        e2e.tap("Discard")
        waitDb("live draft discarded") { !live.exists() }
        runBlocking { koin.get<DraftRecoveryStore>().refresh() }

        e2e.goTo("Explore", "Your personal layer on the physical world")
        e2e.waitForText("Unsaved work was kept safe")
        shot("93_unsaved_banner")
        e2e.tap("Review")
        e2e.waitForText("Unfinished letter")
        e2e.tap("Save as a ghost")
        waitDb("recovered ghost saved") { "Unfinished letter" in titles() }
        val saved = runBlocking { library.observeAllObjects().first().single { it.title == "Unfinished letter" } }
        assertEquals("Dear river, I will finish this later", (saved.content as RichText).text)

        // Storage, data health and privacy screens read the real data.
        openSettings("Storage", "Ghost Notes uses")
        e2e.waitForText("Empty the trash")
        shot("94_storage")
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        e2e.tap("Data health")
        e2e.waitForText("No files yet")
        e2e.waitForText("Healthy")
        shot("95_data_health")
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        e2e.tap("Privacy & data")
        e2e.waitForText("Network use this session")
        e2e.waitForText("On this device only")
        shot("96_privacy")
    }

    /**
     * Offline reliability: with the device offline (and the street map turned on), the map says so and makes no
     * request, and creating, saving, the library, backing up, exporting and the data check all work.
     */
    @Test
    fun everythingWorksOfflineAndNothingIsSent() {
        start()
        val net = koin.get<com.ghostnotes.shared.platform.StaticConnectivity>()
        val tiles = koin.get<FakeTileServer>()
        net.online.value = false
        tiles.online = false
        e2e.disableLocationTagging()
        runBlocking { koin.get<com.ghostnotes.shared.domain.repository.SettingsRepository>().update { it.copy(mapOnlineTiles = true, mapTilesDecided = true) } }

        e2e.goTo("Map", "Offline")
        e2e.waitForText("Offline ·")
        shot("97_offline_map")
        assertTrue("no request is attempted while offline: ${tiles.requested}", tiles.requested.isEmpty())

        e2e.goTo("Create", "Text note")
        e2e.tap("Text note")
        e2e.waitForDescription("Note text")
        compose.onNodeWithContentDescription("Note title").performTextInput("Offline note")
        compose.onNodeWithContentDescription("Note text").performTextInput("written with no network")
        e2e.tap("Save")
        e2e.waitForText("This ghost has no location")
        waitDb("saved offline") { "Offline note" in titles() }

        openSettings("Backup & restore", "Back up now")
        e2e.tap("Back up now")
        e2e.waitForText("Backed up 1 ghost")
        e2e.tap("Export to a file")
        e2e.tap("Save the file")
        e2e.waitForText("Backup file saved")
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        e2e.tap("Data health")
        e2e.waitForText("Healthy")

        val log = koin.get<com.ghostnotes.shared.data.maintenance.NetworkLog>()
        assertEquals(0, log.stats.value.requests)
        assertTrue(tiles.requested.isEmpty())
        // Back online: the map may fetch tiles again, nothing was lost meanwhile.
        net.online.value = true
        tiles.online = true
        assertTrue("Offline note" in titles())
    }
}
