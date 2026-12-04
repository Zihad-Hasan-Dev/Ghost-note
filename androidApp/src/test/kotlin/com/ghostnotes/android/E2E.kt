package com.ghostnotes.android

import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.printToString
import androidx.test.ext.junit.rules.ActivityScenarioRule
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.repository.GhostObjectRepository
import com.ghostnotes.shared.domain.repository.MediaRepository
import com.ghostnotes.shared.domain.repository.SettingsRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.koin.core.context.GlobalContext

/** Small helpers shared by the end-to-end tests. */
class E2E(private val compose: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>) {
    val objects: GhostObjectRepository get() = GlobalContext.get().get()
    val media: MediaRepository get() = GlobalContext.get().get()

    fun waitForText(text: String, timeoutMs: Long = 20_000, substring: Boolean = true) {
        try {
            compose.waitUntil(timeoutMs) { compose.onAllNodes(hasText(text, substring = substring)).fetchSemanticsNodes().isNotEmpty() }
        } catch (e: Throwable) {
            println("DEBUG TREE (waiting for '$text'):\n" + compose.onRoot().printToString(maxDepth = 40))
            throw e
        }
    }

    fun waitForDescription(desc: String, timeoutMs: Long = 20_000, substring: Boolean = false) =
        compose.waitUntil(timeoutMs) { compose.onAllNodes(hasContentDescription(desc, substring = substring)).fetchSemanticsNodes().isNotEmpty() }

    fun node(text: String): SemanticsNodeInteraction = compose.onNode(hasText(text, substring = true))

    /** Clicks the clickable element whose text is exactly [text]. */
    fun tap(text: String) {
        compose.onNode(hasText(text, substring = false) and hasClickAction(), useUnmergedTree = false).let {
            runCatching { it.performScrollTo() }
            it.performClick()
        }
        compose.waitForIdle()
    }

    fun tapDescription(desc: String) {
        compose.onNode(hasContentDescription(desc) and hasClickAction()).performClick()
        compose.waitForIdle()
    }

    fun goTo(destination: String, expected: String) {
        compose.onNode(hasText(destination, substring = false) and hasClickAction()).performClick()
        waitForText(expected)
    }

    /** New objects are saved without asking for GPS (the JVM has no location provider). */
    fun disableLocationTagging() = runBlocking {
        GlobalContext.get().get<SettingsRepository>().update { it.copy(attachLocationByDefault = false) }
    }

    fun all(): List<GhostObject> = runBlocking { objects.observeActive().first() }

    /** Polls the database at most every 250 ms (a tight polling loop would starve the app's own work). */
    fun waitForObjects(n: Int, timeoutMs: Long = 20_000) {
        var last = 0L
        var ok = false
        waitFor("$n objects", timeoutMs) {
            // Lets the ViewModel finish its save on the main thread (it only runs when the UI is idled).
            compose.waitForIdle()
            val now = System.currentTimeMillis()
            if (now - last >= 250) { last = now; ok = all().size == n }
            ok
        }
    }

    /** Waits for [condition]; on timeout prints the screen so the failure explains itself. */
    fun waitFor(what: String, timeoutMs: Long = 20_000, condition: () -> Boolean) {
        try {
            compose.waitUntil(timeoutMs, condition)
        } catch (e: Throwable) {
            println("DEBUG TREE (waiting for $what): " + compose.onRoot().printToString(maxDepth = 40))
            Thread.getAllStackTraces().forEach { (t, st) ->
                if (st.any { it.className.startsWith("com.ghostnotes") || it.className.contains("sqlite", ignoreCase = true) }) {
                    println("THREAD ${t.name} (${t.state}): " + st.take(40).joinToString(" | ") { "at $it" })
                }
            }
            throw e
        }
    }

    fun mediaBytes(assetId: String): ByteArray = runBlocking {
        val a = media.get(assetId).let { (it as com.ghostnotes.shared.core.AppResult.Ok).value }
        (media.read(a) as com.ghostnotes.shared.core.AppResult.Ok).value
    }
}
