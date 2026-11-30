package com.ghostnotes.android

import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ghostnotes.shared.domain.repository.GhostObjectRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import org.koin.core.context.stopKoin
import org.junit.Assert.assertEquals
import org.robolectric.annotation.Config
import com.ghostnotes.shared.domain.model.RichText
import com.ghostnotes.shared.domain.model.SpanType
import com.ghostnotes.shared.domain.model.TextSpan

/**
 * End-to-end check of the real Android app on the JVM (Robolectric): Application start, DI,
 * database creation, the startup gate, every primary destination, and creating (in the Text
 * studio), persisting, viewing and deleting a formatted note through the UI.
 */
@RunWith(AndroidJUnit4::class)
@Config(application = TestGhostNotesApplication::class)
class AppSmokeTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @After
    fun tearDown() {
        stopKoin()
    }

    private fun waitForText(text: String, timeoutMs: Long = 15_000) {
        compose.waitUntil(timeoutMs) { compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun node(text: String): SemanticsNodeInteraction = compose.onNode(hasText(text, substring = true))

    private fun goTo(destination: String, expectedSubtitle: String) {
        compose.onNode(hasText(destination) and hasClickAction()).performClick()
        try {
            waitForText(expectedSubtitle)
        } catch (e: Throwable) {
            println("DEBUG TREE:" + compose.onRoot(useUnmergedTree = false).printToString(maxDepth = 30))
            throw e
        }
    }

    @Test
    fun appStartsShowsAllDestinationsAndPersistsANote() {
        // Startup gate → Explore
        waitForText("Your personal layer on the physical world")
        node("Welcome to Ghost Notes").assertExists()
        node("Augmented reality").performScrollTo().assertExists()

        goTo("Map", "Show a street map?")
        node("0 ghosts · 0 places").assertExists()

        goTo("Library", "Everything you have created")
        node("Nothing here yet").assertExists()

        goTo("Settings", "Stored on this device only")
        node("Diagnostics").performScrollTo().performClick()
        waitForText("schema v6")
        compose.onNodeWithContentDescription("Back").performClick()
        waitForText("Stored on this device only")

        // Create a formatted text note through the Text studio (location tagging off: no GPS on the JVM).
        val e2e = E2E(compose)
        e2e.disableLocationTagging()
        goTo("Create", "Make something to leave in the world")
        e2e.tap("Text note")
        e2e.waitForDescription("Note text")
        compose.onNodeWithContentDescription("Note title").performTextInput("Park bench")
        compose.onNodeWithContentDescription("Note text").performTextInput("Left at sunset")
        compose.onNodeWithContentDescription("Bold").performClick()
        compose.onNodeWithContentDescription("Note text").performTextInput(" remember")
        e2e.tap("Theme")
        e2e.tap("Moss")
        e2e.tap("Save")

        // Saving opens the detail screen.
        waitForText("This ghost has no location")
        node("Left at sunset").assertExists()

        // It is persisted in the real SQLite database, with its formatting and theme.
        val repo = GlobalContext.get().get<GhostObjectRepository>()
        val stored = runBlocking { repo.observeActive().first() }
        assertEquals(listOf("Park bench"), stored.map { it.title })
        val rich = stored.single().content as RichText
        assertEquals("Left at sunset remember", rich.text)
        assertEquals(listOf(TextSpan(14, 23, SpanType.BOLD)), rich.spans)
        assertEquals("moss", rich.style.themeId)
        assertEquals(0xFF8EB89D, stored.single().style.glowColor)

        // Delete it again through the UI: to the trash first, then permanently from there (Phase 6).
        compose.onNodeWithContentDescription("Move to trash").performClick()
        compose.waitUntil(10_000) { runBlocking { repo.observeActive().first().isEmpty() } }
        waitForText("In the trash")
        compose.onNode(hasText("Delete permanently") and hasClickAction()).performClick()
        waitForText("Delete permanently?")
        val buttons = compose.onAllNodes(hasText("Delete permanently", substring = false) and hasClickAction())
        buttons[buttons.fetchSemanticsNodes().size - 1].performClick()
        compose.waitUntil(10_000) { runBlocking { repo.observeTrashed().first().isEmpty() } }
    }
}
