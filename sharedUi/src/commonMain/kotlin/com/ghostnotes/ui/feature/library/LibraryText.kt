package com.ghostnotes.ui.feature.library

import androidx.compose.ui.graphics.vector.ImageVector
import com.ghostnotes.shared.domain.library.DateField
import com.ghostnotes.shared.domain.library.DateWindow
import com.ghostnotes.shared.domain.library.DuplicateKind
import com.ghostnotes.shared.domain.library.LabelColor
import com.ghostnotes.shared.domain.library.LibrarySection
import com.ghostnotes.shared.domain.library.LibrarySort
import com.ghostnotes.shared.domain.library.LocationState
import com.ghostnotes.shared.domain.library.SearchField
import com.ghostnotes.shared.domain.library.SearchMatch
import com.ghostnotes.ui.common.Presentation
import com.ghostnotes.ui.designsystem.GhostIcons

/** Labels for the library. Pure functions, so they are easy to test. */
object LibraryText {
    fun section(s: LibrarySection): String = when (s) {
        LibrarySection.ALL -> "All"
        LibrarySection.TEXT -> "Text notes"
        LibrarySection.HANDWRITING -> "Handwriting"
        LibrarySection.DRAWINGS -> "Drawings"
        LibrarySection.PHOTOS -> "Photos"
        LibrarySection.AUDIO -> "Audio"
        LibrarySection.STICKERS -> "Stickers"
        LibrarySection.MODELS -> "3D objects"
        LibrarySection.FAVORITES -> "Favourites"
        LibrarySection.RECENT -> "Recent"
        LibrarySection.CAPSULES -> "Time capsules"
        LibrarySection.HIDDEN -> "Hidden"
        LibrarySection.PRIVATE -> "Private"
        LibrarySection.ARCHIVED -> "Archived"
        LibrarySection.TRASH -> "Trash"
    }

    fun sectionIcon(s: LibrarySection): ImageVector = when (s) {
        LibrarySection.ALL -> GhostIcons.Library
        LibrarySection.FAVORITES -> GhostIcons.Star
        LibrarySection.RECENT -> GhostIcons.History
        LibrarySection.CAPSULES -> GhostIcons.Hourglass
        LibrarySection.HIDDEN -> GhostIcons.EyeOff
        LibrarySection.PRIVATE -> GhostIcons.Lock
        LibrarySection.ARCHIVED -> GhostIcons.Archive
        LibrarySection.TRASH -> GhostIcons.Trash
        else -> Presentation.typeIcon(s.type!!)
    }

    fun sectionEmpty(s: LibrarySection): Pair<String, String> = when (s) {
        LibrarySection.ALL -> "Nothing here yet" to "Ghosts you create are saved on this device and listed here."
        LibrarySection.FAVORITES -> "No favourites" to "Tap the star on a ghost, or select ghosts and choose Favourite."
        LibrarySection.RECENT -> "Nothing recent" to "Ghosts you opened or changed in the last 30 days appear here."
        LibrarySection.CAPSULES -> "No time capsules" to "Create → Time capsule, or open a ghost → Time & visibility, to seal one until a date."
        LibrarySection.HIDDEN -> "Nothing hidden" to "Ghosts set to “Hidden” are never on the Map or in AR, and are listed only here."
        LibrarySection.PRIVATE -> "Nothing private" to "Secret and password-protected ghosts are listed here."
        LibrarySection.ARCHIVED -> "Archive is empty" to "Archived ghosts are kept but hidden from All, the Map and AR."
        LibrarySection.TRASH -> "Trash is empty" to "Ghosts you delete wait here until you restore them or delete them for good."
        else -> "No ${section(s).lowercase()} yet" to "Make one in the Create tab."
    }

    fun sort(s: LibrarySort): String = when (s) {
        LibrarySort.MODIFIED_NEWEST -> "Last modified"
        LibrarySort.MODIFIED_OLDEST -> "Least recently modified"
        LibrarySort.CREATED_NEWEST -> "Newest first"
        LibrarySort.CREATED_OLDEST -> "Oldest first"
        LibrarySort.TITLE_AZ -> "Title A–Z"
        LibrarySort.TITLE_ZA -> "Title Z–A"
        LibrarySort.TYPE -> "Type"
        LibrarySort.LARGEST -> "Largest first"
        LibrarySort.RECENT_ACTIVITY -> "Recently opened or changed"
        LibrarySort.NEAREST -> "Nearest first"
    }

    fun location(l: LocationState): String = when (l) {
        LocationState.ANY -> "Any"
        LocationState.WITH_LOCATION -> "Has a location"
        LocationState.WITHOUT_LOCATION -> "No location"
        LocationState.PLACED_IN_AR -> "Placed in AR"
        LocationState.GPS_ONLY -> "GPS only"
    }

    fun window(w: DateWindow): String = when (w) {
        DateWindow.ANY -> "Any time"
        DateWindow.DAY -> "Last 24 hours"
        DateWindow.WEEK -> "Last 7 days"
        DateWindow.MONTH -> "Last 30 days"
        DateWindow.YEAR -> "Last year"
    }

    fun dateField(f: DateField): String = when (f) { DateField.CREATED -> "Created"; DateField.MODIFIED -> "Modified" }

    fun field(f: SearchField): String = when (f) {
        SearchField.TITLE -> "Title"
        SearchField.TAG -> "Tag"
        SearchField.COLLECTION -> "Collection"
        SearchField.FOLDER -> "Folder"
        SearchField.LABEL -> "Label"
        SearchField.LOCATION -> "Place"
        SearchField.TYPE -> "Type"
        SearchField.DESCRIPTION -> "Description"
        SearchField.CONTENT -> "Text"
    }

    /** "Tag: poem · Place: Tea stall". The title is visible anyway, so it is left out. */
    fun matches(m: List<SearchMatch>): String? =
        m.filter { it.field != SearchField.TITLE }.joinToString(" · ") { "${field(it.field)}: ${if (it.field == SearchField.TAG) "#" + it.text else it.text}" }.ifBlank { null }

    fun duplicateTitle(k: DuplicateKind): String = when (k) {
        DuplicateKind.EXACT -> "Exact duplicates"
        DuplicateKind.SAME_CONTENT -> "Same content"
        DuplicateKind.SAME_TITLE -> "Same title"
    }

    fun duplicateExplanation(k: DuplicateKind): String = when (k) {
        DuplicateKind.EXACT -> "Same type, content, title and spot. Files are compared byte for byte (by checksum)."
        DuplicateKind.SAME_CONTENT -> "The same content or an identical file, but a different title or place. It may be on purpose."
        DuplicateKind.SAME_TITLE -> "Same type and title, but the content differs."
    }

    fun colorName(c: LabelColor): String = c.name.lowercase().replaceFirstChar { it.uppercase() }

    fun mediaKind(k: com.ghostnotes.shared.domain.model.MediaKind): String = when (k) {
        com.ghostnotes.shared.domain.model.MediaKind.IMAGE -> "Image"
        com.ghostnotes.shared.domain.model.MediaKind.AUDIO -> "Recording"
        com.ghostnotes.shared.domain.model.MediaKind.DRAWING -> "Drawing"
        com.ghostnotes.shared.domain.model.MediaKind.MODEL_3D -> "3D model"
        com.ghostnotes.shared.domain.model.MediaKind.THUMBNAIL -> "Thumbnail"
        com.ghostnotes.shared.domain.model.MediaKind.DOCUMENT -> "Editable document"
        com.ghostnotes.shared.domain.model.MediaKind.RENDER -> "Rendered image"
        com.ghostnotes.shared.domain.model.MediaKind.REFERENCE_IMAGE -> "AR surface image"
        com.ghostnotes.shared.domain.model.MediaKind.SPATIAL_MAP -> "AR room map"
        com.ghostnotes.shared.domain.model.MediaKind.OTHER -> "File"
    }

    fun integrity(i: com.ghostnotes.shared.domain.model.MediaIntegrity): String = when (i) {
        com.ghostnotes.shared.domain.model.MediaIntegrity.OK -> "Intact"
        com.ghostnotes.shared.domain.model.MediaIntegrity.MISSING -> "Missing"
        com.ghostnotes.shared.domain.model.MediaIntegrity.SIZE_MISMATCH -> "Damaged (size differs)"
        com.ghostnotes.shared.domain.model.MediaIntegrity.CHECKSUM_MISMATCH -> "Damaged (contents differ)"
    }

    fun ghosts(n: Int): String = if (n == 1) "1 ghost" else "$n ghosts"
}
