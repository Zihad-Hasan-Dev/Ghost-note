package com.ghostnotes.ui.feature.library

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ghostnotes.shared.domain.creative.Waveform
import com.ghostnotes.shared.domain.library.FolderTree
import com.ghostnotes.shared.domain.library.GhostFolder
import com.ghostnotes.shared.domain.library.LibraryHit
import com.ghostnotes.shared.domain.library.LibrarySection
import com.ghostnotes.shared.domain.model.Audio
import com.ghostnotes.shared.domain.model.GhostContent
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.model.Photo
import com.ghostnotes.shared.domain.model.RichText
import com.ghostnotes.shared.domain.model.Sticker
import com.ghostnotes.shared.domain.settings.DistanceFormatter
import com.ghostnotes.ui.common.Presentation
import com.ghostnotes.ui.designsystem.EmptyState
import com.ghostnotes.ui.designsystem.ErrorState
import com.ghostnotes.ui.designsystem.GhostCard
import com.ghostnotes.ui.designsystem.GhostIcons
import com.ghostnotes.ui.designsystem.GhostTextButton
import com.ghostnotes.ui.designsystem.GhostTheme
import com.ghostnotes.ui.designsystem.LoadingState
import com.ghostnotes.ui.designsystem.PrimaryButton
import com.ghostnotes.ui.designsystem.SecondaryButton
import com.ghostnotes.ui.feature.map.Chip
import com.ghostnotes.ui.render.GhostThumbnail
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf

/** Where library screens can go. */
data class LibraryNav(
    val onOpenObject: (GhostId) -> Unit,
    val onCreate: () -> Unit = {},
    val onOpenScope: (LibraryScopeKind, String) -> Unit = { _, _ -> },
    val onFolders: () -> Unit = {},
    val onCollections: () -> Unit = {},
    val onTags: () -> Unit = {},
    val onLabels: () -> Unit = {},
    val onDuplicates: () -> Unit = {},
    /** Phase 7: the Memories timeline. */
    val onMemories: () -> Unit = {},
    /** Phase 8: every recording; trails and treasure hunts; the 3D model library. */
    val onSounds: () -> Unit = {},
    val onTrails: () -> Unit = {},
    val onModels: () -> Unit = {},
)

/** The Library tab. */
@Composable
fun LibraryScreen(nav: LibraryNav, vm: LibraryViewModel = koinViewModel(key = "library:all") { parametersOf("all", "") }) {
    LibraryLayout(vm, nav, onBack = null)
}

/** One folder, collection, tag or label, with the same list, search, sort, filters and bulk actions. */
@Composable
fun LibraryScopeScreen(kind: String, id: String, onBack: () -> Unit, nav: LibraryNav, vm: LibraryViewModel = koinViewModel(key = "library:$kind:$id") { parametersOf(kind, id) }) {
    LibraryLayout(vm, nav, onBack = onBack)
}

private enum class Panel { SORT, FILTER }

@Composable
private fun LibraryLayout(vm: LibraryViewModel, nav: LibraryNav, onBack: (() -> Unit)?) {
    val computed by vm.ui.collectAsStateWithLifecycle()
    val selectedIds by vm.selectedIds.collectAsStateWithLifecycle()
    val state = computed.copy(selection = selectedIds)
    val notice by vm.notice.collectAsStateWithLifecycle()
    val duplicates by vm.duplicateGroups.collectAsStateWithLifecycle()
    var panel by remember { mutableStateOf<Panel?>(null) }
    var organize by remember { mutableStateOf<OrganizeMode?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmEmpty by remember { mutableStateOf(false) }
    val topLevel = vm.scope == LibraryScopeKind.ALL
    val section = state.controls.section

    LaunchedEffect(notice) {
        if (notice != null && notice?.undo == null) { kotlinx.coroutines.delay(4_000); vm.clearNotice() }
        else if (notice != null) { kotlinx.coroutines.delay(8_000); vm.clearNotice() }
    }
    // An emptied selection closes the organise picker.
    LaunchedEffect(state.selecting) { if (!state.selecting) organize = null }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
            if (state.selecting) {
                SelectionHeader(state.selection.size, onClear = vm::clearSelection, onAll = vm::selectAll)
            } else {
                LibraryHeader(vm, state, topLevel, onBack)
            }
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                when {
                    state.loading -> LoadingState("Loading your library…")
                    state.error != null -> ErrorState("Library unavailable", state.error!!)
                    state.scopeMissing -> EmptyState(GhostIcons.Library, "This no longer exists", "It may have been deleted or renamed.")
                    state.scopeLocked -> LockedScope(vm, state)
                    else -> LibraryList(vm, state, nav, topLevel, duplicates, onPanel = { panel = it }, onEmptyTrash = { confirmEmpty = true })
                }
            }
            if (state.selecting) {
                BulkBar(
                    vm, state, section,
                    onOrganize = { organize = it },
                    onDelete = { confirmDelete = true },
                )
            }
        }

        notice?.let { n -> NoticeBar(n, onUndo = vm::undo, onDismiss = vm::clearNotice, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = if (state.selecting) 140.dp else 16.dp)) }

        when (panel) {
            Panel.SORT -> SortPanel(state, onSort = { vm.setSort(it); panel = null }, onDismiss = { panel = null })
            Panel.FILTER -> FilterPanel(state, vm.scope, onChange = vm::setFilter, onClear = vm::clearFilters, onDismiss = { panel = null })
            null -> Unit
        }
        organize?.let { mode -> OrganizePicker(mode, vm.organizeData(state), vm, onDismiss = { organize = null }) }
    }

    if (confirmDelete) {
        val n = state.selection.size
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete ${LibraryText.ghosts(n)} permanently?") },
            text = { Text("Their locations, AR placements and media files are removed from this device. This cannot be undone.") },
            confirmButton = { GhostTextButton("Delete permanently", { confirmDelete = false; vm.deletePermanently() }, color = GhostTheme.colors.danger) },
            dismissButton = { GhostTextButton("Cancel", { confirmDelete = false }) },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    }
    if (confirmEmpty) {
        val n = state.counts[LibrarySection.TRASH] ?: 0
        AlertDialog(
            onDismissRequest = { confirmEmpty = false },
            title = { Text("Empty the trash?") },
            text = { Text("${LibraryText.ghosts(n)} and their media files will be deleted from this device. This cannot be undone.") },
            confirmButton = { GhostTextButton("Empty trash", { confirmEmpty = false; vm.emptyTrash() }, color = GhostTheme.colors.danger) },
            dismissButton = { GhostTextButton("Cancel", { confirmEmpty = false }) },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    }
}

@Composable
private fun LibraryHeader(vm: LibraryViewModel, state: LibraryUi, topLevel: Boolean, onBack: (() -> Unit)?) {
    Row(
        // Phase 10: on tablets the header lines up with the list's readable column instead of the screen edges.
        Modifier.fillMaxWidth().wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = GhostTheme.spacing.maxContentWidth).fillMaxWidth()
            .padding(start = if (onBack != null) 4.dp else GhostTheme.spacing.page, end = 8.dp, top = if (onBack != null) 4.dp else GhostTheme.spacing.xl, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) IconButton(onClick = onBack) { Icon(GhostIcons.Back, contentDescription = "Back") }
        Column(Modifier.weight(1f)) {
            val title = vm.scopeTitle(state)
            Text(
                title, style = if (topLevel) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.titleLarge,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() },
            )
            val subtitle = when (vm.scope) {
                LibraryScopeKind.ALL -> {
                    val n = state.entries.count { !it.obj.isTrashed }
                    if (n == 0) "Everything you have created" else "${LibraryText.ghosts(n)}, saved on this device"
                }
                LibraryScopeKind.FOLDER -> "Folder · " + LibraryText.ghosts(state.scopeTotal) + if (state.folderPath.size > 1) " · in " + state.folderPath.dropLast(1).joinToString(" / ") { it.name } else ""
                LibraryScopeKind.COLLECTION -> "Collection · " + LibraryText.ghosts(state.scopeTotal)
                LibraryScopeKind.TAG -> "Tag · " + LibraryText.ghosts(state.scopeTotal)
                LibraryScopeKind.LABEL -> "Label · " + LibraryText.ghosts(state.scopeTotal)
            }
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (vm.scope == LibraryScopeKind.COLLECTION) {
                state.catalog.collectionById[vm.scopeId]?.description?.takeIf { it.isNotBlank() }?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        IconButton(onClick = { vm.setGrid(!state.grid) }) {
            Icon(if (state.grid) GhostIcons.Rows else GhostIcons.Grid, contentDescription = if (state.grid) "Show as list" else "Show as grid")
        }
        if (state.hits.isNotEmpty()) IconButton(onClick = vm::selectAll) { Icon(GhostIcons.Select, contentDescription = "Select") }
    }
}

@Composable
private fun SelectionHeader(n: Int, onClear: () -> Unit, onAll: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onClear) { Icon(GhostIcons.Close, contentDescription = "Clear selection") }
        Text("$n selected", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        GhostTextButton("Select all", onAll)
    }
}

@Composable
private fun LibraryList(
    vm: LibraryViewModel,
    state: LibraryUi,
    nav: LibraryNav,
    topLevel: Boolean,
    duplicates: Int,
    onPanel: (Panel) -> Unit,
    onEmptyTrash: () -> Unit,
) {
    val section = state.controls.section
    val full: (androidx.compose.foundation.lazy.grid.LazyGridItemSpanScope.() -> GridItemSpan) = { GridItemSpan(maxLineSpan) }
    LazyVerticalGrid(
        columns = if (state.grid) GridCells.Adaptive(150.dp) else GridCells.Fixed(1),
        modifier = Modifier.widthIn(max = GhostTheme.spacing.maxContentWidth).fillMaxSize(),
        contentPadding = PaddingValues(start = GhostTheme.spacing.page, end = GhostTheme.spacing.page, top = 8.dp, bottom = 120.dp),
        horizontalArrangement = Arrangement.spacedBy(GhostTheme.spacing.sm),
        verticalArrangement = Arrangement.spacedBy(GhostTheme.spacing.sm),
    ) {
        item(key = "search", span = full) { SearchField(state.controls.query, vm::setQuery) }
        if (topLevel) {
            item(key = "sections", span = full) { SectionChips(state, vm::setSection) }
            if (section == LibrarySection.ALL) item(key = "organise", span = full) { OrganiseShortcuts(state, duplicates, nav) }
        }
        if (vm.scope == LibraryScopeKind.FOLDER) folderBlock(vm, state, nav, full)
        item(key = "controls", span = full) { ControlsRow(state, onPanel) }
        if (!state.controls.filter.isEmpty) item(key = "active", span = full) { ActiveFilters(state, vm) }
        if (section == LibrarySection.TRASH && state.hits.isNotEmpty() && !state.selecting) {
            item(key = "trash", span = full) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Ghosts stay in the trash until you restore them or delete them permanently. They are not shown on the Map or in AR.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f),
                    )
                    GhostTextButton("Empty trash", onEmptyTrash, color = GhostTheme.colors.danger)
                }
            }
        }
        if (state.hits.isEmpty()) {
            item(key = "empty", span = full) {
                val searching = state.controls.query.isNotBlank() || !state.controls.filter.isEmpty
                if (searching) {
                    EmptyState(GhostIcons.Search, "No matches", "Nothing in ${if (topLevel) LibraryText.section(section) else "here"} matches your search and filters.") {
                        SecondaryButton("Clear search and filters", { vm.setQuery(""); vm.clearFilters() })
                    }
                } else if (topLevel) {
                    val (t, m) = LibraryText.sectionEmpty(section)
                    EmptyState(LibraryText.sectionIcon(section), t, m) {
                        if (section == LibrarySection.ALL) PrimaryButton("Create your first ghost", nav.onCreate)
                    }
                } else if (vm.scope != LibraryScopeKind.FOLDER || state.subfolders.isEmpty()) {
                    EmptyState(GhostIcons.Library, "Nothing here yet", "Select ghosts in the Library and choose where they go.")
                }
            }
        }
        items(state.hits, key = { it.entry.id.value }) { hit ->
            val selected = hit.entry.id in state.selection
            val onClick = { if (vm.isSelecting()) vm.toggleSelected(hit.entry.id) else nav.onOpenObject(hit.entry.id) }
            if (state.grid) LibraryTile(hit, state, selected, onClick, onLongClick = { vm.toggleSelected(hit.entry.id) })
            else LibraryRow(hit, state, selected, onClick, onLongClick = { vm.toggleSelected(hit.entry.id) })
        }
    }
}

private fun LazyGridScope.folderBlock(vm: LibraryViewModel, state: LibraryUi, nav: LibraryNav, full: androidx.compose.foundation.lazy.grid.LazyGridItemSpanScope.() -> GridItemSpan) {
    if (state.folderPath.size > 1) {
        item(key = "crumbs", span = full) {
            Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                state.folderPath.forEachIndexed { i, f ->
                    if (i > 0) Icon(GhostIcons.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(14.dp))
                    if (i < state.folderPath.lastIndex) TextButton(onClick = { nav.onOpenScope(LibraryScopeKind.FOLDER, f.id) }) { Text(f.name) }
                    else Text(f.name, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 8.dp))
                }
            }
        }
    }
    items(state.subfolders, key = { "sub:" + it.first.id }, span = { GridItemSpan(maxLineSpan) }) { (f, n) ->
        FolderLine(f, n) { nav.onOpenScope(LibraryScopeKind.FOLDER, f.id) }
    }
    item(key = "newsub", span = full) {
        var name by remember { mutableStateOf("") }
        val depth = state.folderPath.size
        if (depth < GhostFolder.MAX_DEPTH) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(name, { name = it.take(GhostFolder.NAME_MAX) }, label = { Text("New folder inside") }, singleLine = true, modifier = Modifier.weight(1f))
                GhostTextButton("Create", { if (name.isNotBlank()) { vm.createSubfolder(name); name = "" } })
            }
        }
    }
}

@Composable
fun FolderLine(f: GhostFolder, count: Int, indent: Int = 0, trailing: @Composable () -> Unit = {}, onClick: () -> Unit) {
    GhostCard(Modifier.padding(start = (indent * 16).dp), onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(GhostIcons.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(f.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(LibraryText.ghosts(count), style = MaterialTheme.typography.labelSmall, color = GhostTheme.colors.textTertiary)
            }
            trailing()
        }
    }
}

@Composable
private fun SearchField(query: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = query,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        placeholder = { Text("Search titles, text, tags, places…", maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = { Icon(GhostIcons.Search, contentDescription = null) },
        trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { onChange("") }) { Icon(GhostIcons.Close, contentDescription = "Clear search") } },
        shape = MaterialTheme.shapes.large,
    )
}

@Composable
private fun SectionChips(state: LibraryUi, onSelect: (LibrarySection) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        // Every section is always offered (an empty one explains how to fill it).
        LibrarySection.entries.forEach { s ->
            Chip("${LibraryText.section(s)} ${state.counts[s] ?: 0}", state.controls.section == s, LibraryText.sectionIcon(s)) { onSelect(s) }
        }
    }
}

@Composable
private fun OrganiseShortcuts(state: LibraryUi, duplicates: Int, nav: LibraryNav) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Shortcut(GhostIcons.Folder, "Folders", state.catalog.folders.size, nav.onFolders)
        Shortcut(GhostIcons.Collection, "Collections", state.catalog.collections.size, nav.onCollections)
        Shortcut(GhostIcons.Tag, "Tags", state.tags.size, nav.onTags)
        Shortcut(GhostIcons.Label, "Labels", state.catalog.labels.size, nav.onLabels)
        Shortcut(GhostIcons.Copy, "Duplicates", duplicates, nav.onDuplicates)
        Shortcut(GhostIcons.Sparkle, "Memories", state.counts[LibrarySection.CAPSULES] ?: 0, nav.onMemories)
        Shortcut(GhostIcons.Waves, "Sounds", state.counts[LibrarySection.AUDIO] ?: 0, nav.onSounds)
        Shortcut(GhostIcons.Trail, "Trails", -1, nav.onTrails)
        Shortcut(GhostIcons.Import, "3D models", -1, nav.onModels)
    }
}

@Composable
private fun Shortcut(icon: ImageVector, label: String, count: Int, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.85f), border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(if (count >= 0) "$label $count" else label, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun ControlsRow(state: LibraryUi, onPanel: (Panel) -> Unit) {
    val section = state.controls.section
    Row(verticalAlignment = Alignment.CenterVertically) {
        val ownOrder = section == LibrarySection.RECENT || section == LibrarySection.TRASH
        TextButton(onClick = { onPanel(Panel.SORT) }) {
            Icon(GhostIcons.Sort, null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(
                when (section) {
                    LibrarySection.RECENT -> "Recently opened or changed"
                    LibrarySection.TRASH -> "Recently deleted"
                    else -> LibraryText.sort(state.sort)
                },
                maxLines = 1,
            )
        }
        val f = state.controls.filter.activeCount
        TextButton(onClick = { onPanel(Panel.FILTER) }) {
            Icon(GhostIcons.Filter, null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(if (f == 0) "Filter" else "Filter ($f)")
        }
        Spacer(Modifier.weight(1f))
        Text(LibraryText.ghosts(state.hits.size), style = MaterialTheme.typography.labelMedium, color = GhostTheme.colors.textTertiary, maxLines = 1, softWrap = false)
        if (ownOrder) Unit
    }
}

@Composable
private fun ActiveFilters(state: LibraryUi, vm: LibraryViewModel) {
    val f = state.controls.filter
    val cat = state.catalog
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        f.types.forEach { t -> Chip(Presentation.typeLabel(t), true, GhostIcons.Close) { vm.setFilter(f.copy(types = f.types - t)) } }
        if (f.favoritesOnly) Chip("Favourites", true, GhostIcons.Close) { vm.setFilter(f.copy(favoritesOnly = false)) }
        if (f.includeArchived) Chip("Including archived", true, GhostIcons.Close) { vm.setFilter(f.copy(includeArchived = false)) }
        if (f.location != com.ghostnotes.shared.domain.library.LocationState.ANY) Chip(LibraryText.location(f.location), true, GhostIcons.Close) { vm.setFilter(f.copy(location = com.ghostnotes.shared.domain.library.LocationState.ANY)) }
        f.maxDistanceM?.let { d -> Chip("Within " + DistanceFormatter.format(d, com.ghostnotes.shared.domain.settings.DistanceUnit.METRIC), true, GhostIcons.Close) { vm.setFilter(f.copy(maxDistanceM = null)) } }
        if (f.window != com.ghostnotes.shared.domain.library.DateWindow.ANY) Chip("${LibraryText.dateField(f.dateField)}: ${LibraryText.window(f.window)}", true, GhostIcons.Close) { vm.setFilter(f.copy(window = com.ghostnotes.shared.domain.library.DateWindow.ANY)) }
        if (f.unfiledOnly) Chip("Not in a folder", true, GhostIcons.Close) { vm.setFilter(f.copy(unfiledOnly = false)) }
        f.folderId?.let { id -> Chip(FolderTree.pathLabel(id, cat.folderById).ifEmpty { "Folder" }, true, GhostIcons.Close) { vm.setFilter(f.copy(folderId = null)) } }
        f.collections.forEach { id -> Chip(cat.collectionById[id]?.name ?: "Collection", true, GhostIcons.Close) { vm.setFilter(f.copy(collections = f.collections - id)) } }
        f.tags.forEach { k -> Chip("#" + (state.tags.firstOrNull { it.key == k }?.tag ?: k), true, GhostIcons.Close) { vm.setFilter(f.copy(tags = f.tags - k)) } }
        f.labels.forEach { id -> Chip(cat.labelById[id]?.name ?: "Label", true, GhostIcons.Close) { vm.setFilter(f.copy(labels = f.labels - id)) } }
        f.places.forEach { id -> Chip(cat.placeById[id]?.label ?: "Place", true, GhostIcons.Close) { vm.setFilter(f.copy(places = f.places - id)) } }
        GhostTextButton("Clear all", vm::clearFilters)
    }
}

/** One line of facts under a ghost: type, time, place, folder. */
private fun metaLine(hit: LibraryHit, state: LibraryUi): String {
    val e = hit.entry
    val o = e.obj
    val parts = ArrayList<String>()
    parts += Presentation.typeLabel(o.type)
    parts += when {
        o.trashedAt != null -> "Deleted " + Presentation.relative(o.trashedAt!!).replaceFirstChar { it.lowercase() }
        else -> Presentation.relative(o.updatedAt)
    }
    e.placeId?.let(state.catalog.placeById::get)?.let { parts += it.label }
    if (hit.distanceM != null) parts += DistanceFormatter.format(hit.distanceM!!, com.ghostnotes.shared.domain.settings.DistanceUnit.METRIC) + " away"
    e.folderId?.let(state.catalog.folderById::get)?.let { parts += it.name }
    if (o.isArchived && !o.isTrashed) parts += "Archived"
    return parts.joinToString(" · ")
}

/** Phase 7: the capsule countdown, or what makes the ghost private or conditional. */
private fun specialLine(obj: GhostObject): String? {
    val now = kotlin.time.Clock.System.now().toEpochMilliseconds()
    obj.special.capsule?.let { return com.ghostnotes.ui.feature.special.SpecialText.capsuleLine(it, now) }
    val parts = ArrayList<String>()
    if (obj.isProtected) parts += "Password protected"
    if (obj.special.secret != null) parts += "Secret"
    val v = obj.special.visibility
    if (!v.isDefault) parts += com.ghostnotes.ui.feature.special.SpecialText.mode(v.mode) + if (v.conditions.isEmpty) "" else " · conditional"
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

/** A locked collection: its ghosts stay out of sight until its password is entered. */
@Composable
private fun LockedScope(vm: LibraryViewModel, state: LibraryUi) {
    val error by vm.lockError.collectAsStateWithLifecycle()
    var pw by remember { mutableStateOf("") }
    Column(Modifier.fillMaxWidth().padding(GhostTheme.spacing.page), verticalArrangement = Arrangement.spacedBy(GhostTheme.spacing.md)) {
        EmptyState(GhostIcons.Lock, "Locked collection", "Its ghosts are hidden from the Library, the Map and AR until you unlock it. It locks again when you leave the app.")
        if (state.scopeLockHint.isNotBlank()) Text("Hint: ${state.scopeLockHint}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        androidx.compose.material3.OutlinedTextField(
            pw, { pw = it.take(200) }, label = { Text("Collection password") }, singleLine = true,
            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Password),
            modifier = Modifier.fillMaxWidth().testTag("collection_pw"),
        )
        error?.let { Text(it, color = GhostTheme.colors.danger, style = MaterialTheme.typography.bodyMedium) }
        PrimaryButton("Unlock collection", { vm.unlockScope(pw); pw = "" }, Modifier.fillMaxWidth(), enabled = pw.isNotEmpty())
        vm.scopeBiometricLabel()?.let { label -> com.ghostnotes.ui.designsystem.SecondaryButton("Use ${label.lowercase()}", { vm.unlockScopeWithBiometrics() }, Modifier.fillMaxWidth()) }
    }
}

private fun previewLine(obj: GhostObject): String? = if (com.ghostnotes.shared.domain.special.Concealments.hidesText(obj, kotlin.time.Clock.System.now().toEpochMilliseconds())) null else when (val c = obj.content) {
    is GhostContent.PlainText -> c.text.lineSequence().firstOrNull { it.isNotBlank() }
    is RichText -> c.text.lineSequence().firstOrNull { it.isNotBlank() }
    is Photo -> c.caption.ifBlank { null }
    is Audio -> Waveform.formatDuration(com.ghostnotes.shared.domain.creative.AudioPrograms.totalMs(c))
    is Sticker -> c.label.ifBlank { null }
    else -> obj.description.lineSequence().firstOrNull { it.isNotBlank() }
}

@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.selectable(selected: Boolean, selecting: Boolean, onClick: () -> Unit, onLongClick: () -> Unit): Modifier =
    this.combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = "Select")
        .semantics { if (selecting) this.selected = selected }

@Composable
private fun LibraryRow(hit: LibraryHit, state: LibraryUi, selected: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    val e = hit.entry
    val obj = e.obj
    Surface(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).selectable(selected, state.selecting, onClick, onLongClick),
        shape = MaterialTheme.shapes.large,
        color = if (selected) GhostTheme.colors.glowDeep.copy(alpha = 0.7f) else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.85f),
        border = androidx.compose.foundation.BorderStroke(1.dp, if (selected) GhostTheme.colors.glowMoss else MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(Modifier.padding(GhostTheme.spacing.md), verticalAlignment = Alignment.CenterVertically) {
            if (state.selecting) {
                Icon(if (selected) GhostIcons.Select else GhostIcons.Unselected, contentDescription = if (selected) "Selected" else "Not selected", tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(10.dp))
            }
            Box { GhostThumbnail(obj, 56.dp) }
            Spacer(Modifier.width(GhostTheme.spacing.md))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(com.ghostnotes.shared.domain.special.Concealments.displayTitle(obj), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    if (obj.isFavorite) {
                        Spacer(Modifier.width(4.dp))
                        Icon(GhostIcons.Star, contentDescription = "Favourite", tint = GhostTheme.colors.warning, modifier = Modifier.size(14.dp))
                    }
                }
                specialLine(obj)?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = GhostTheme.colors.info, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                previewLine(obj)?.takeIf { it.isNotBlank() }?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text(metaLine(hit, state), style = MaterialTheme.typography.labelSmall, color = GhostTheme.colors.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                OrganisationLine(e, state)
                LibraryText.matches(hit.matches)?.let {
                    Text("Matched · $it", style = MaterialTheme.typography.labelSmall, color = GhostTheme.colors.info, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (e.coordinate != null) {
                Icon(
                    if (e.placedInAr) GhostIcons.Cube else GhostIcons.Location,
                    contentDescription = if (e.placedInAr) "Placed in AR" else "Has a location",
                    tint = GhostTheme.colors.info, modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun OrganisationLine(e: com.ghostnotes.shared.domain.library.LibraryEntry, state: LibraryUi) {
    val labels = e.labelIds.mapNotNull(state.catalog.labelById::get)
    if (labels.isEmpty() && e.tags.isEmpty()) return
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        labels.take(3).forEach { l ->
            Row(
                Modifier.clip(CircleShape).background(Color(l.color.argb).copy(alpha = 0.16f)).padding(horizontal = 6.dp, vertical = 1.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LabelDot(l.color, 6)
                Spacer(Modifier.width(4.dp))
                Text(l.name, style = MaterialTheme.typography.labelSmall, color = Color(l.color.argb), maxLines = 1)
            }
        }
        if (e.tags.isNotEmpty()) {
            Text(e.tags.take(4).joinToString(" ") { "#$it" }, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun LibraryTile(hit: LibraryHit, state: LibraryUi, selected: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    val obj = hit.entry.obj
    Surface(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).selectable(selected, state.selecting, onClick, onLongClick),
        shape = MaterialTheme.shapes.large,
        color = if (selected) GhostTheme.colors.glowDeep.copy(alpha = 0.7f) else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.85f),
        border = androidx.compose.foundation.BorderStroke(1.dp, if (selected) GhostTheme.colors.glowMoss else MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(contentAlignment = Alignment.TopEnd) {
                GhostThumbnail(obj, 118.dp)
                if (state.selecting) {
                    Icon(
                        if (selected) GhostIcons.Select else GhostIcons.Unselected, contentDescription = if (selected) "Selected" else "Not selected",
                        tint = if (selected) MaterialTheme.colorScheme.primary else Color.White, modifier = Modifier.padding(4.dp).size(22.dp),
                    )
                } else if (obj.isFavorite) {
                    Icon(GhostIcons.Star, contentDescription = "Favourite", tint = GhostTheme.colors.warning, modifier = Modifier.padding(4.dp).size(16.dp))
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(com.ghostnotes.shared.domain.special.Concealments.displayTitle(obj), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            specialLine(obj)?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = GhostTheme.colors.info, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            Text(Presentation.typeLabel(obj.type) + " · " + Presentation.relative(obj.updatedAt), style = MaterialTheme.typography.labelSmall, color = GhostTheme.colors.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val labels = hit.entry.labelIds.mapNotNull(state.catalog.labelById::get)
            if (labels.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.padding(top = 3.dp)) { labels.take(5).forEach { LabelDot(it.color, 8) } }
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun BulkBar(vm: LibraryViewModel, state: LibraryUi, section: LibrarySection, onOrganize: (OrganizeMode) -> Unit, onDelete: () -> Unit) {
    val targets = state.entries.filter { it.id in state.selection }
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHighest, tonalElevation = 0.dp, modifier = Modifier.fillMaxWidth()) {
        // Wraps onto a second row on narrow screens, so every action stays visible.
        androidx.compose.foundation.layout.FlowRow(
            Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            if (section == LibrarySection.TRASH) {
                BulkButton(GhostIcons.Undo, "Restore") { vm.restore() }
                BulkButton(GhostIcons.Trash, "Delete permanently", GhostTheme.colors.danger, onDelete)
            } else {
                val allFav = targets.isNotEmpty() && targets.all { it.obj.isFavorite }
                BulkButton(GhostIcons.Star, if (allFav) "Unfavourite" else "Favourite") { vm.favorite(!allFav) }
                BulkButton(GhostIcons.Collection, "Collection") { onOrganize(OrganizeMode.COLLECTIONS) }
                BulkButton(GhostIcons.Folder, "Folder") { onOrganize(OrganizeMode.FOLDER) }
                BulkButton(GhostIcons.Tag, "Tag") { onOrganize(OrganizeMode.TAGS) }
                BulkButton(GhostIcons.Label, "Label") { onOrganize(OrganizeMode.LABELS) }
                if (vm.scope != LibraryScopeKind.ALL) BulkButton(GhostIcons.Minus, "Remove from here") { vm.removeFromScope() }
                val allArchived = targets.isNotEmpty() && targets.all { it.obj.isArchived }
                BulkButton(GhostIcons.Archive, if (allArchived) "Unarchive" else "Archive") { vm.archive(!allArchived) }
                BulkButton(GhostIcons.Trash, "Move to trash", GhostTheme.colors.danger) { vm.trash() }
            }
        }
    }
}

@Composable
private fun BulkButton(icon: ImageVector, label: String, tint: Color = MaterialTheme.colorScheme.primary, onClick: () -> Unit) {
    Column(
        Modifier.clip(MaterialTheme.shapes.small).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
    }
}

@Composable
private fun NoticeBar(n: LibraryNotice, onUndo: () -> Unit, onDismiss: () -> Unit, modifier: Modifier) {
    Surface(
        modifier.padding(horizontal = 16.dp).widthIn(max = 560.dp).fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        border = androidx.compose.foundation.BorderStroke(1.dp, if (n.isError) GhostTheme.colors.danger else GhostTheme.colors.glowMoss),
    ) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(n.text, style = MaterialTheme.typography.bodyMedium, color = if (n.isError) GhostTheme.colors.danger else MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f).padding(vertical = 10.dp))
            if (n.undo != null) GhostTextButton("Undo", onUndo)
            IconButton(onClick = onDismiss) { Icon(GhostIcons.Close, contentDescription = "Dismiss", modifier = Modifier.size(16.dp)) }
        }
    }
}
