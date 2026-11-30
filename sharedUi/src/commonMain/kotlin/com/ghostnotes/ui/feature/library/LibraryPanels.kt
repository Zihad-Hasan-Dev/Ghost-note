package com.ghostnotes.ui.feature.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.ghostnotes.shared.domain.library.DateField
import com.ghostnotes.shared.domain.library.DateWindow
import com.ghostnotes.shared.domain.library.FolderTree
import com.ghostnotes.shared.domain.library.LibraryFilter
import com.ghostnotes.shared.domain.library.LibrarySection
import com.ghostnotes.shared.domain.library.LibrarySort
import com.ghostnotes.shared.domain.library.LocationState
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.ui.common.Presentation
import com.ghostnotes.ui.designsystem.GhostIcons
import com.ghostnotes.ui.designsystem.GhostTextButton
import com.ghostnotes.ui.designsystem.SectionLabel
import com.ghostnotes.ui.designsystem.SegmentedChoice
import com.ghostnotes.ui.designsystem.ToggleRow
import com.ghostnotes.ui.feature.map.Chip
import com.ghostnotes.ui.feature.map.ChipRow

@Composable
fun BoxScope.SortPanel(state: LibraryUi, onSort: (LibrarySort) -> Unit, onDismiss: () -> Unit) {
    OverlayPanel("Sort", onDismiss) {
        val section = state.controls.section
        if (section == LibrarySection.RECENT || section == LibrarySection.TRASH) {
            Text(
                if (section == LibrarySection.RECENT) "Recent is always ordered by when you last opened or changed each ghost. Your choice below applies to the other sections."
                else "The trash is always ordered by when each ghost was deleted. Your choice below applies to the other sections.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LibrarySort.entries.forEach { s ->
            Row(
                Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).clickable(role = Role.RadioButton) { onSort(s) }.padding(vertical = 10.dp, horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(LibraryText.sort(s), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                if (s == state.sort) Icon(GhostIcons.Check, contentDescription = "Selected", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
            }
        }
        Text(
            if (state.here != null) "“Nearest first” measures from your last known location (± ${state.here.horizontalAccuracyM.toInt()} m)."
            else "“Nearest first” needs a last known location; without one, ghosts are ordered by last modified. Open Explore or the Map with location on once.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
fun BoxScope.FilterPanel(state: LibraryUi, scope: LibraryScopeKind, onChange: (LibraryFilter) -> Unit, onClear: () -> Unit, onDismiss: () -> Unit) {
    val f = state.controls.filter
    val cat = state.catalog
    OverlayPanel(if (f.activeCount == 0) "Filter" else "Filter (${f.activeCount})", onDismiss) {
        Text("Each group matches any of the values you pick.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

        SectionLabel("Type")
        ChipRow {
            GhostObjectType.entries.filter { it != GhostObjectType.UNKNOWN }.forEach { t ->
                Chip(Presentation.typeLabel(t), t in f.types, Presentation.typeIcon(t)) { onChange(f.copy(types = if (t in f.types) f.types - t else f.types + t)) }
            }
        }

        ToggleRow("Favourites only", null, f.favoritesOnly) { onChange(f.copy(favoritesOnly = it)) }
        if (state.controls.section != LibrarySection.ARCHIVED && state.controls.section != LibrarySection.TRASH) {
            ToggleRow("Include archived", "Archived ghosts are hidden from the other sections unless this is on.", f.includeArchived) { onChange(f.copy(includeArchived = it)) }
        }

        SectionLabel("Location")
        ChipRow {
            LocationState.entries.forEach { l -> Chip(LibraryText.location(l), f.location == l) { onChange(f.copy(location = l)) } }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Distance from you", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        }
        ChipRow {
            Chip("Any", f.maxDistanceM == null) { onChange(f.copy(maxDistanceM = null)) }
            listOf(100.0, 1_000.0, 10_000.0, 100_000.0).forEach { d ->
                Chip(if (d < 1_000) "${d.toInt()} m" else "${(d / 1_000).toInt()} km", f.maxDistanceM == d) { onChange(f.copy(maxDistanceM = d)) }
            }
        }
        if (f.maxDistanceM != null && state.here == null) {
            Text("No last known location yet, so the distance filter is not applied.", style = MaterialTheme.typography.bodySmall, color = com.ghostnotes.ui.designsystem.GhostTheme.colors.warning)
        }
        if (cat.places.isNotEmpty()) {
            SectionLabel("In a saved place")
            ChipRow {
                cat.places.sortedBy { it.label.lowercase() }.forEach { p ->
                    Chip(p.label, p.id in f.places, GhostIcons.Pin) { onChange(f.copy(places = if (p.id in f.places) f.places - p.id else f.places + p.id)) }
                }
            }
        }

        SectionLabel("Date")
        SegmentedChoice(DateField.entries, f.dateField, LibraryText::dateField) { onChange(f.copy(dateField = it)) }
        ChipRow { DateWindow.entries.forEach { w -> Chip(LibraryText.window(w), f.window == w) { onChange(f.copy(window = w)) } } }

        if (scope != LibraryScopeKind.FOLDER) {
            SectionLabel("Folder")
            ChipRow {
                Chip("Any", f.folderId == null && !f.unfiledOnly) { onChange(f.copy(folderId = null, unfiledOnly = false)) }
                Chip("Not in a folder", f.unfiledOnly) { onChange(f.copy(unfiledOnly = !f.unfiledOnly, folderId = null)) }
                FolderTree.flatten(cat.folders).forEach { (folder, _) ->
                    Chip(FolderTree.pathLabel(folder.id, cat.folderById), f.folderId == folder.id, GhostIcons.Folder) {
                        onChange(f.copy(folderId = if (f.folderId == folder.id) null else folder.id, unfiledOnly = false))
                    }
                }
            }
            if (f.folderId != null) ToggleRow("Include subfolders", null, f.includeSubfolders) { onChange(f.copy(includeSubfolders = it)) }
        }
        if (scope != LibraryScopeKind.COLLECTION && cat.collections.isNotEmpty()) {
            SectionLabel("Collection")
            ChipRow {
                cat.collections.forEach { c -> Chip(c.name, c.id in f.collections, GhostIcons.Collection) { onChange(f.copy(collections = if (c.id in f.collections) f.collections - c.id else f.collections + c.id)) } }
            }
        }
        if (scope != LibraryScopeKind.TAG && state.tags.isNotEmpty()) {
            SectionLabel("Tag")
            ChipRow {
                state.tags.forEach { t -> Chip("#${t.tag}", t.key in f.tags) { onChange(f.copy(tags = if (t.key in f.tags) f.tags - t.key else f.tags + t.key)) } }
            }
        }
        if (scope != LibraryScopeKind.LABEL && cat.labels.isNotEmpty()) {
            SectionLabel("Label")
            ChipRow {
                cat.labels.forEach { l -> Chip(l.name, l.id in f.labels, GhostIcons.Label) { onChange(f.copy(labels = if (l.id in f.labels) f.labels - l.id else f.labels + l.id)) } }
            }
        }
        Spacer(Modifier.width(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(LibraryText.ghosts(state.hits.size) + " match", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
            GhostTextButton("Clear all filters", onClear)
        }
    }
}
