package com.ghostnotes.android

import android.app.AlarmManager
import android.app.NotificationManager
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ghostnotes.shared.core.getOrThrow
import com.ghostnotes.shared.data.encodeSpecial
import com.ghostnotes.shared.db.GhostDatabase
import com.ghostnotes.shared.domain.library.LibraryRepository
import com.ghostnotes.shared.domain.model.GhostContent
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.model.RichText
import com.ghostnotes.shared.domain.places.CollectionRepository
import com.ghostnotes.shared.domain.repository.GhostComposer
import com.ghostnotes.shared.domain.repository.GhostDraft
import com.ghostnotes.shared.domain.special.CapsuleState
import com.ghostnotes.shared.domain.special.Capsules
import com.ghostnotes.shared.domain.special.GhostSpecial
import com.ghostnotes.shared.domain.special.MomentRepository
import com.ghostnotes.shared.domain.special.TimeCapsule
import com.ghostnotes.shared.domain.special.VisibilityMode
import com.ghostnotes.shared.platform.AndroidLocalNotifier
import com.ghostnotes.shared.platform.GhostAlarmReceiver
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Phase 7 end to end on the real app: a time capsule sealed from its page (countdown, no editing,
 * covered in the Library, scheduled notification that really posts), a capsule opening; Hidden mode and
 * the Library's Hidden section; a secret revealed by press-and-hold; password protection (encrypted in
 * the database, wrong and right password); a locked collection; a memory with its notification; the
 * Memories and Reminders screens.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TestGhostNotesApplication::class, qualifiers = "w393dp-h852dp-xxhdpi")
class SpecialFlowTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()
    private val e2e by lazy { E2E(compose) }
    private val koin get() = GlobalContext.get()
    private val library: LibraryRepository get() = koin.get()
    private val outDir = File("build/screenshots").apply { mkdirs() }
    private val app get() = RuntimeEnvironment.getApplication()

    @After
    fun tearDown() = stopKoin()

    private fun start() {
        org.robolectric.shadows.ShadowLog.stream = System.out
        // Granted up front: a permission prompt never answers in Robolectric.
        Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        e2e.waitForText("Your personal layer on the physical world")
    }

    private fun seed(title: String, text: String): GhostObject = runBlocking {
        koin.get<GhostComposer>().create(GhostDraft(GhostObjectType.TEXT, title, "", content = RichText(text))).getOrThrow()
    }

    private fun obj(title: String): GhostObject = runBlocking { library.observeAllObjects().first().single { it.title == title } }

    private fun shot(name: String) {
        compose.waitForIdle()
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        File(outDir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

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

    private fun shown(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
    private fun clickable(text: String) = compose.onAllNodes(hasText(text, substring = true) and hasClickAction()).fetchSemanticsNodes().isNotEmpty()

    private fun open(title: String) {
        e2e.waitFor("row $title") { compose.waitForIdle(); clickable(title) }
        compose.onNode(hasText(title, substring = true) and hasClickAction()).performClick()
        e2e.waitForText("ORGANISATION")
    }

    private fun typeTag(tag: String, text: String) {
        compose.onNodeWithTag(tag).let { runCatching { it.performScrollTo() }; it.performTextInput(text) }
        compose.waitForIdle()
    }

    private fun openSpecial() {
        e2e.tap("Time capsule, rules, privacy, memories")
        e2e.waitForText("Right now")
    }

    @Test
    fun timeCapsuleSealCountdownOpenAndNotification() {
        start()
        seed("Letter to me", "dear future me, the tea stall still opens at six")
        e2e.goTo("Library", "1 ghost, saved on this device")
        open("Letter to me")
        e2e.waitForText("the tea stall still opens")
        openSpecial()
        e2e.tap("Make it a time capsule")
        e2e.tap("In a week")
        e2e.tap("Seal capsule")
        e2e.waitForText("Seal the time capsule?")
        shot("58_capsule_seal")
        e2e.tap("Seal it")
        e2e.waitForText("Sealed. It opens")
        waitDb("sealed") { obj("Letter to me").special.capsule?.sealedAtMs != null }
        e2e.tapDescription("Back")

        // The page now shows the countdown and covers the content; Edit, Duplicate and Export are gone.
        e2e.waitForText("Opens in 6 d 23 h")
        e2e.waitForDescription("Sealed time capsule: Letter to me")
        assertFalse(shown("the tea stall still opens"))
        assertFalse(clickable("Edit"))
        assertFalse(clickable("Duplicate"))
        shot("59_capsule_sealed")

        // The opening is scheduled with the system, and the alarm really posts a notification.
        val alarms = Shadows.shadowOf(app.getSystemService(AlarmManager::class.java))
        waitDb("alarm scheduled") { alarms.scheduledAlarms.any { kotlin.math.abs(it.triggerAtTime - obj("Letter to me").special.capsule!!.unlockAtMs) < 1_000 } }
        val alarm = alarms.scheduledAlarms.first { kotlin.math.abs(it.triggerAtTime - obj("Letter to me").special.capsule!!.unlockAtMs) < 1_000 }
        val fired = Shadows.shadowOf(alarm.operation).savedIntent
        GhostAlarmReceiver().onReceive(app, fired)
        val posted = Shadows.shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications
        assertEquals(1, posted.size)
        assertEquals("A time capsule is ready to open", posted[0].extras.getString(android.app.Notification.EXTRA_TITLE))
        assertTrue(posted[0].extras.getCharSequence(android.app.Notification.EXTRA_TEXT).toString().contains("Letter to me"))
        assertEquals(obj("Letter to me").id.value, Shadows.shadowOf(posted[0].contentIntent).savedIntent.getStringExtra(AndroidLocalNotifier.EXTRA_OPEN_OBJECT))
        e2e.tapDescription("Back")

        // In the Library: covered, with its countdown, in the Time capsules section.
        e2e.waitForText("Time capsules 1")
        e2e.waitForText("Opens in")
        assertFalse(shown("the tea stall"))

        // A capsule whose time comes while you look: seeded sealed, opening in two seconds.
        val ready = seed("Two seconds", "now you can read me")
        val now = System.currentTimeMillis()
        runBlocking {
            koin.get<GhostDatabase>().ghostObjectQueries.setSpecial(encodeSpecial(GhostSpecial(capsule = TimeCapsule(now + 2_000, sealedAtMs = now - 60_000))), ready.id.value)
        }
        open("Two seconds")
        e2e.waitForText("Open the capsule", timeoutMs = 20_000)
        assertFalse(shown("now you can read me"))
        e2e.tap("Open the capsule")
        e2e.waitForText("now you can read me")
        assertEquals(CapsuleState.OPENED, Capsules.state(obj("Two seconds").special.capsule!!, System.currentTimeMillis()))
        shot("60_capsule_opened")
    }

    @Test
    fun hiddenModeSecretRevealAndPasswordProtection() {
        start()
        seed("Bench poem", "a hidden verse under the oak")
        seed("Vault note", "the code is in the blue book")
        e2e.goTo("Library", "2 ghosts, saved on this device")

        // Hidden mode: out of All, listed under Hidden.
        open("Bench poem")
        openSpecial()
        e2e.tap("Hidden")
        e2e.tap("Save visibility")
        e2e.waitForText("Visibility saved")
        waitDb("hidden") { obj("Bench poem").special.visibility.mode == VisibilityMode.HIDDEN }

        // Secret: veiled on its page until pressed and held.
        compose.onNode(hasText("Secret ghost", substring = false) and hasClickAction()).let { it.performScrollTo(); it.performClick() }
        e2e.waitForText("Secret: veiled until you reveal it on its page")
        shot("61_special_screen")
        e2e.tapDescription("Back")
        e2e.waitForText("Secret: press and hold the veil to reveal it.")
        assertFalse(shown("a hidden verse under the oak"))
        e2e.waitForText("Only in Library → Hidden")
        val veil = compose.onNode(hasContentDescription("Secret: Bench poem", substring = true))
        veil.performScrollTo()
        veil.performTouchInput { down(center) }
        e2e.waitForText("a hidden verse under the oak")
        shot("62_secret_revealed")
        compose.onRoot().performTouchInput { up() }
        e2e.waitFor("veiled again") { compose.waitForIdle(); !shown("a hidden verse under the oak") }
        e2e.tapDescription("Back")
        e2e.waitFor("not in All") { compose.waitForIdle(); !clickable("Bench poem") && clickable("Vault note") }
        e2e.tap("Hidden 1")
        e2e.waitFor("in Hidden") { compose.waitForIdle(); clickable("Bench poem") }
        e2e.tap("All 1")

        // Password protection: encrypted in the database, locked, wrong then right password.
        open("Vault note")
        openSpecial()
        typeTag("pw_new", "blue-book")
        typeTag("pw_repeat", "blue-book")
        typeTag("pw_hint", "where the code is")
        e2e.tap("Protect with password")
        e2e.waitForText("Protected. Its content and files are now encrypted on this device.", timeoutMs = 30_000)
        val row = runBlocking { koin.get<GhostDatabase>().ghostObjectQueries.selectById(obj("Vault note").id.value).executeAsOne() }
        assertFalse("the database holds no plain text", row.content_json.contains("blue book"))
        assertTrue(obj("Vault note").content is GhostContent.Protected)
        e2e.tapDescription("Back")
        e2e.waitForText("Unlocked · encrypted on this device")
        e2e.waitForText("the code is in the blue book")
        e2e.tap("Lock now")
        e2e.waitForText("Hint: where the code is")
        assertFalse(shown("the code is in the blue book"))
        assertFalse(clickable("Edit"))
        shot("63_password_locked")
        typeTag("detail_pw", "red-book")
        e2e.tap("Unlock")
        e2e.waitForText("Wrong password", timeoutMs = 30_000)
        typeTag("detail_pw", "blue-book")
        e2e.tap("Unlock")
        e2e.waitForText("the code is in the blue book", timeoutMs = 30_000)
        e2e.waitForText("Edit")
    }

    @Test
    fun lockedCollectionMemoriesAndReminders() {
        start()
        val diary = seed("Diary entry", "today the rain came early")
        seed("Grocery list", "milk, tea")
        runBlocking {
            val c = koin.get<CollectionRepository>().create("Diary").getOrThrow()
            koin.get<CollectionRepository>().setMember(c.id, diary.id, true).getOrThrow()
        }
        e2e.goTo("Library", "2 ghosts, saved on this device")
        e2e.tap("Collections 1")
        e2e.waitForText("A collection is a hand-picked set of ghosts")
        e2e.tapDescription("Lock Diary")
        typeTag("lock_pw", "rainy-days")
        typeTag("lock_pw2", "rainy-days")
        e2e.tap("Lock collection")
        e2e.waitForText("Locked. Its ghosts are hidden until you unlock it.", timeoutMs = 30_000)
        e2e.waitForText("Locked · its ghosts are hidden")
        shot("64_collection_locked")
        e2e.tapDescription("Back")
        e2e.waitFor("member hidden") { compose.waitForIdle(); clickable("Grocery list") && !clickable("Diary entry") }

        // Open the collection: password first.
        e2e.tap("Collections 1")
        e2e.tap("Diary")
        e2e.waitForText("Locked collection")
        typeTag("collection_pw", "rainy-days")
        e2e.tap("Unlock collection")
        e2e.waitFor("member shown", timeoutMs = 30_000) { compose.waitForIdle(); clickable("Diary entry") }

        // A memory with a notification.
        open("Diary entry")
        openSpecial()
        e2e.tap("Add memory")
        e2e.waitForText("New memory")
        e2e.tap("Reminder")
        typeTag("moment_title", "Read it again")
        e2e.tap("Tomorrow")
        e2e.tap("Save memory")
        e2e.waitForText("Read it again")
        val moment = runBlocking { koin.get<MomentRepository>().observeAll().first().single() }
        val alarms = Shadows.shadowOf(app.getSystemService(AlarmManager::class.java))
        waitDb("reminder scheduled") { alarms.scheduledAlarms.any { Shadows.shadowOf(it.operation).savedIntent.getStringExtra(AndroidLocalNotifier.EXTRA_ID) == "moment:${moment.id}" } }
        e2e.tapDescription("Back")
        e2e.tapDescription("Back")
        e2e.tapDescription("Back")
        e2e.tapDescription("Back")

        // Memories and the Reminders explanation, from Settings.
        e2e.goTo("Settings", "TIME & MEMORIES")
        e2e.tap("Memories")
        e2e.waitForText("COMING UP")
        e2e.waitForText("Read it again")
        shot("65_memories")
        e2e.tapDescription("Back")
        e2e.tap("Reminders & background")
        e2e.waitForText("ANDROID LIMITS")
        e2e.waitForText("Alarms & reminders")
        e2e.waitForText("Ghost Notes does not run in the background")
        shot("66_reminders")
    }
}
