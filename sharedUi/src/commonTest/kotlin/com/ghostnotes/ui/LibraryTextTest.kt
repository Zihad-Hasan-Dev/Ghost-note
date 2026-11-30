package com.ghostnotes.ui

import com.ghostnotes.shared.domain.library.DuplicateKind
import com.ghostnotes.shared.domain.library.LibrarySection
import com.ghostnotes.shared.domain.library.LibrarySort
import com.ghostnotes.shared.domain.library.SearchField
import com.ghostnotes.shared.domain.library.SearchMatch
import com.ghostnotes.ui.feature.library.LibraryScopeKind
import com.ghostnotes.ui.feature.library.LibraryText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LibraryTextTest {
    @Test
    fun everySectionSortAndDuplicateKindHasAName() {
        assertEquals(LibrarySection.entries.size, LibrarySection.entries.map(LibraryText::section).toSet().size, "section names are distinct")
        assertEquals(LibrarySort.entries.size, LibrarySort.entries.map(LibraryText::sort).toSet().size)
        DuplicateKind.entries.forEach { assertTrue(LibraryText.duplicateExplanation(it).isNotBlank()) }
        LibrarySection.entries.forEach { assertTrue(LibraryText.sectionEmpty(it).second.isNotBlank()) }
    }

    @Test
    fun matchReasonsLeaveOutTheVisibleTitle() {
        assertNull(LibraryText.matches(listOf(SearchMatch(SearchField.TITLE, "Bench"))))
        assertEquals(
            "Tag: #poem · Place: Tea stall",
            LibraryText.matches(listOf(SearchMatch(SearchField.TITLE, "x"), SearchMatch(SearchField.TAG, "poem"), SearchMatch(SearchField.LOCATION, "Tea stall"))),
        )
        assertEquals("1 ghost", LibraryText.ghosts(1))
        assertEquals("3 ghosts", LibraryText.ghosts(3))
    }

    @Test
    fun scopeKeysRoundTrip() {
        LibraryScopeKind.entries.forEach { assertEquals(it, LibraryScopeKind.fromKey(it.key)) }
        assertEquals(LibraryScopeKind.ALL, LibraryScopeKind.fromKey("nonsense"))
    }
}
