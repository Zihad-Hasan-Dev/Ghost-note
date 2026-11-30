package com.ghostnotes.ui.feature.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.library.FolderRepository
import com.ghostnotes.shared.domain.library.FolderTree
import com.ghostnotes.shared.domain.library.GhostFolder
import com.ghostnotes.shared.domain.library.GhostLabel
import com.ghostnotes.shared.domain.library.LabelColor
import com.ghostnotes.shared.domain.library.LabelRepository
import com.ghostnotes.shared.domain.library.LibraryRepository
import com.ghostnotes.shared.domain.library.TagInfo
import com.ghostnotes.shared.domain.library.TagRepository
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.ui.designsystem.DetailScreen
import com.ghostnotes.ui.designsystem.EmptyState
import com.ghostnotes.ui.designsystem.GhostCard
import com.ghostnotes.ui.designsystem.GhostIcons
import com.ghostnotes.ui.designsystem.GhostTextButton
import com.ghostnotes.ui.designsystem.GhostTheme
import com.ghostnotes.ui.designsystem.LoadingState
import com.ghostnotes.ui.feature.map.Chip
import com.ghostnotes.ui.feature.map.ChipRow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel

/** Shared message handling for the organise screens. */
abstract class MessageViewModel : ViewModel() {
    private val _message = MutableStateFlow<Pair<String, Boolean>?>(null)
    val message: StateFlow<Pair<String, Boolean>?> = _message.asStateFlow()
    protected fun report(r: AppResult<*>, ok: String) {
        _message.value = when (r) { is AppResult.Ok -> ok to false; is AppResult.Err -> r.error.message to true }
    }
}

@Composable
private fun MessageLine(m: Pair<String, Boolean>?) {
    m?.let { (text, error) -> Text(text, style = MaterialTheme.typography.bodySmall, color = if (error) GhostTheme.colors.danger else GhostTheme.colors.info) }
}

@Composable
private fun NameRow(label: String, max: Int, initial: String = "", action: String = "Create", onDone: (String) -> Unit) {
    var name by remember(initial) { mutableStateOf(initial) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(name, { name = it.take(max) }, label = { Text(label) }, singleLine = true, modifier = Modifier.weight(1f))
        GhostTextButton(action, { if (name.isNotBlank()) { onDone(name); if (initial.isEmpty()) name = "" } })
    }
}

/* ------------------------------------------------------------------------------------------------
 * Folders
 * --------------------------------------------------------------------------------------------- */

class FoldersViewModel(private val folders: FolderRepository, library: LibraryRepository) : MessageViewModel() {
    /** Each folder with how many ghosts (outside the trash) are in it and below it. */
    val tree: StateFlow<List<Triple<GhostFolder, Int, Int>>?> = combine(folders.observeAll(), folders.observeMemberships(), library.observeAllObjects()) { fs, member, objs ->
        val live = objs.filter { !it.isTrashed }.mapTo(HashSet()) { it.id }
        val direct = member.filterKeys { it in live }.values.groupingBy { it }.eachCount()
        FolderTree.flatten(fs).map { (f, level) ->
            val total = FolderTree.subtree(f.id, fs).sumOf { direct[it] ?: 0 }
            Triple(f, level, total)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun create(name: String, parent: String?) = viewModelScope.launch { report(folders.create(name, parent), "Folder created") }
    fun rename(id: String, name: String) = viewModelScope.launch { report(folders.rename(id, name), "Renamed") }
    fun move(id: String, parent: String?) = viewModelScope.launch { report(folders.move(id, parent), "Moved") }
    fun delete(id: String) = viewModelScope.launch { report(folders.delete(id), "Folder deleted. Its ghosts and subfolders moved up one level.") }
}

@Composable
fun FoldersScreen(onBack: () -> Unit, onOpenFolder: (String) -> Unit, vm: FoldersViewModel = koinViewModel()) {
    val tree by vm.tree.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<String?>(null) }
    var moving by remember { mutableStateOf<GhostFolder?>(null) }
    var deleting by remember { mutableStateOf<GhostFolder?>(null) }

    DetailScreen(title = "Folders", onBack = onBack) {
        Text(
            "A ghost lives in one folder; folders can hold folders (up to ${GhostFolder.MAX_DEPTH} levels). Move ghosts into a folder from the Library (select, then Folder) or from a ghost's details.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        NameRow("New top-level folder", GhostFolder.NAME_MAX) { vm.create(it, null) }
        MessageLine(message)
        val t = tree ?: run { LoadingState("Loading…"); return@DetailScreen }
        if (t.isEmpty()) EmptyState(GhostIcons.Folder, "No folders yet", "Make one above.")
        t.forEach { (f, level, total) ->
            if (editing == f.id) {
                GhostCard(Modifier.padding(start = (level * 16).dp)) {
                    NameRow("Name", GhostFolder.NAME_MAX, initial = f.name, action = "Save") { vm.rename(f.id, it); editing = null }
                    if (level + 1 < GhostFolder.MAX_DEPTH) NameRow("New folder inside “${f.name}”", GhostFolder.NAME_MAX) { vm.create(it, f.id) }
                    Row {
                        GhostTextButton("Move…", { moving = f; editing = null })
                        GhostTextButton("Delete", { deleting = f; editing = null }, color = GhostTheme.colors.danger)
                        Spacer(Modifier.weight(1f))
                        GhostTextButton("Done", { editing = null })
                    }
                }
            } else {
                FolderLine(f, total, indent = level, trailing = {
                    IconButton(onClick = { editing = f.id }) { Icon(GhostIcons.Edit, contentDescription = "Edit ${f.name}") }
                }) { onOpenFolder(f.id) }
            }
        }
        moving?.let { f ->
            GhostCard(highlighted = true) {
                Text("Move “${f.name}” to…", style = MaterialTheme.typography.titleMedium)
                val all = t.map { it.first }
                ChipRow {
                    if (f.parentId != null) Chip("Top level", false, GhostIcons.Library) { vm.move(f.id, null); moving = null }
                    all.filter { it.id != f.parentId && FolderTree.moveProblem(f.id, it.id, all) == null }.forEach { target ->
                        Chip(FolderTree.pathLabel(target.id, all.associateBy { it.id }), false, GhostIcons.Folder) { vm.move(f.id, target.id); moving = null }
                    }
                }
                GhostTextButton("Cancel", { moving = null })
            }
        }
    }

    deleting?.let { f ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete “${f.name}”?") },
            text = { Text("Only the folder is deleted. Its ghosts and subfolders move up one level" + (if (f.parentId == null) " (ghosts become unfiled)" else "") + ".") },
            confirmButton = { GhostTextButton("Delete folder", { vm.delete(f.id); deleting = null }, color = GhostTheme.colors.danger) },
            dismissButton = { GhostTextButton("Cancel", { deleting = null }) },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    }
}

/* ------------------------------------------------------------------------------------------------
 * Tags
 * --------------------------------------------------------------------------------------------- */

class TagsViewModel(private val tags: TagRepository) : MessageViewModel() {
    val list: StateFlow<List<TagInfo>?> = tags.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    fun rename(tag: String, name: String) = viewModelScope.launch { report(tags.rename(tag, name), "Tag renamed") }
    fun delete(tag: String) = viewModelScope.launch { report(tags.delete(tag), "Tag removed from every ghost") }
}

@Composable
fun TagsScreen(onBack: () -> Unit, onOpenTag: (String) -> Unit, vm: TagsViewModel = koinViewModel()) {
    val list by vm.list.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<TagInfo?>(null) }
    DetailScreen(title = "Tags", onBack = onBack) {
        Text(
            "Tags are keywords you type on ghosts. Renaming a tag to one you already use merges them.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        MessageLine(message)
        val l = list ?: run { LoadingState("Loading…"); return@DetailScreen }
        if (l.isEmpty()) EmptyState(GhostIcons.Tag, "No tags yet", "Add tags from a ghost's details, or select ghosts in the Library and choose Tag.")
        l.forEach { t ->
            if (editing == t.key) {
                GhostCard {
                    NameRow("Tag", com.ghostnotes.shared.domain.library.Tags.MAX_LENGTH, initial = t.tag, action = "Save") { vm.rename(t.tag, it); editing = null }
                    Row {
                        GhostTextButton("Delete tag", { deleting = t; editing = null }, color = GhostTheme.colors.danger)
                        Spacer(Modifier.weight(1f))
                        GhostTextButton("Done", { editing = null })
                    }
                }
            } else {
                GhostCard(onClick = { onOpenTag(t.key) }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(GhostIcons.Tag, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("#${t.tag}", style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(LibraryText.ghosts(t.count.toInt()), style = MaterialTheme.typography.labelSmall, color = GhostTheme.colors.textTertiary)
                        }
                        IconButton(onClick = { editing = t.key }) { Icon(GhostIcons.Edit, contentDescription = "Edit #${t.tag}") }
                    }
                }
            }
        }
    }
    deleting?.let { t ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Remove #${t.tag}?") },
            text = { Text("The tag is taken off ${LibraryText.ghosts(t.count.toInt())}. The ghosts themselves stay.") },
            confirmButton = { GhostTextButton("Remove tag", { vm.delete(t.tag); deleting = null }, color = GhostTheme.colors.danger) },
            dismissButton = { GhostTextButton("Cancel", { deleting = null }) },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    }
}

/* ------------------------------------------------------------------------------------------------
 * Labels
 * --------------------------------------------------------------------------------------------- */

class LabelsViewModel(private val labels: LabelRepository) : MessageViewModel() {
    val list: StateFlow<List<GhostLabel>?> = labels.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    fun create(name: String, color: LabelColor) = viewModelScope.launch { report(labels.create(name, color), "Label created") }
    fun update(id: String, name: String, color: LabelColor) = viewModelScope.launch { report(labels.update(id, name, color), "Label saved") }
    fun delete(id: String) = viewModelScope.launch { report(labels.delete(id), "Label deleted") }
}

@Composable
fun LabelsScreen(onBack: () -> Unit, onOpenLabel: (String) -> Unit, vm: LabelsViewModel = koinViewModel()) {
    val list by vm.list.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    var newColor by remember { mutableStateOf(LabelColor.MOSS) }
    var editing by remember { mutableStateOf<String?>(null) }
    var editColor by remember { mutableStateOf(LabelColor.MOSS) }
    var deleting by remember { mutableStateOf<GhostLabel?>(null) }
    DetailScreen(title = "Labels", onBack = onBack) {
        Text(
            "Labels are coloured markers you define, such as “Important” or “To revisit”. They show on each ghost's card.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        GhostCard {
            NameRow("New label", GhostLabel.NAME_MAX) { vm.create(it, newColor) }
            LabelColorChoice(newColor) { newColor = it }
        }
        MessageLine(message)
        val l = list ?: run { LoadingState("Loading…"); return@DetailScreen }
        if (l.isEmpty()) EmptyState(GhostIcons.Label, "No labels yet", "Make one above.")
        l.forEach { label ->
            if (editing == label.id) {
                GhostCard {
                    NameRow("Name", GhostLabel.NAME_MAX, initial = label.name, action = "Save") { vm.update(label.id, it, editColor); editing = null }
                    LabelColorChoice(editColor) { editColor = it }
                    Row {
                        GhostTextButton("Delete label", { deleting = label; editing = null }, color = GhostTheme.colors.danger)
                        Spacer(Modifier.weight(1f))
                        GhostTextButton("Done", { editing = null })
                    }
                }
            } else {
                GhostCard(onClick = { onOpenLabel(label.id) }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        LabelDot(label.color, 16)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(label.name, style = MaterialTheme.typography.titleMedium)
                            Text(LibraryText.ghosts(label.memberCount.toInt()), style = MaterialTheme.typography.labelSmall, color = GhostTheme.colors.textTertiary)
                        }
                        IconButton(onClick = { editing = label.id; editColor = label.color }) { Icon(GhostIcons.Edit, contentDescription = "Edit ${label.name}") }
                    }
                }
            }
        }
    }
    deleting?.let { label ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete “${label.name}”?") },
            text = { Text("The label is removed from its ghosts. The ghosts stay.") },
            confirmButton = { GhostTextButton("Delete", { vm.delete(label.id); deleting = null }, color = GhostTheme.colors.danger) },
            dismissButton = { GhostTextButton("Cancel", { deleting = null }) },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    }
}

/* ------------------------------------------------------------------------------------------------
 * Duplicates
 * --------------------------------------------------------------------------------------------- */

class DuplicatesViewModel(
    private val library: LibraryRepository,
    placements: com.ghostnotes.shared.domain.repository.PlacementRepository,
    places: com.ghostnotes.shared.domain.places.SavedLocationRepository,
) : MessageViewModel() {
    val groups: StateFlow<List<com.ghostnotes.shared.domain.library.DuplicateGroup>?> = combine(
        library.observeAllObjects(), placements.observeAll(), library.observeMediaFacts(), library.observeDismissedDuplicates(), places.observeAll(),
    ) { objs, ps, facts, dismissed, pl ->
        val entries = com.ghostnotes.shared.domain.library.LibraryIndex.build(objs, ps, emptyMap(), emptyMap(), emptyMap(), emptyMap(), facts, pl)
        com.ghostnotes.shared.domain.library.DuplicateFinder.find(entries, facts, dismissed)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun trash(ids: Collection<GhostId>) = viewModelScope.launch { report(library.moveToTrash(ids), "Moved ${LibraryText.ghosts(ids.size)} to the trash. Restore them from Library → Trash.") }
    fun dismiss(signature: String) = viewModelScope.launch { report(library.dismissDuplicates(signature), "Marked as not duplicates") }
}

@Composable
fun DuplicatesScreen(onBack: () -> Unit, onOpenObject: (GhostId) -> Unit, vm: DuplicatesViewModel = koinViewModel()) {
    val groups by vm.groups.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    DetailScreen(title = "Duplicates", onBack = onBack) {
        Text(
            "Possible duplicates among your ghosts (the trash is not included). Nothing is removed unless you choose to; trashed ghosts can be restored.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        MessageLine(message)
        val g = groups ?: run { LoadingState("Looking for duplicates…"); return@DetailScreen }
        if (g.isEmpty()) EmptyState(GhostIcons.Copy, "No duplicates found", "Ghosts with the same content, the same files or the same title would be listed here.")
        g.forEach { group ->
            var keep by remember(group.signature) { mutableStateOf(group.members.first().id) }
            GhostCard {
                Text(LibraryText.duplicateTitle(group.kind) + " · " + LibraryText.ghosts(group.members.size), style = MaterialTheme.typography.titleMedium)
                Text(LibraryText.duplicateExplanation(group.kind), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                group.members.forEach { e ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        com.ghostnotes.ui.render.GhostThumbnail(e.obj, 40.dp)
                        Column(Modifier.weight(1f)) {
                            Text(e.obj.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("Created " + com.ghostnotes.ui.common.Presentation.dateTime(e.obj.createdAt), style = MaterialTheme.typography.labelSmall, color = GhostTheme.colors.textTertiary, maxLines = 1)
                            Text(
                                (if (e.fileCount == 0) "No files" else com.ghostnotes.ui.common.Presentation.bytes(e.storageBytes)) + " · " +
                                    (e.coordinate?.let { com.ghostnotes.ui.common.Presentation.coordinate(it) } ?: "No location"),
                                style = MaterialTheme.typography.labelSmall, color = GhostTheme.colors.textTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Chip(if (keep == e.id) "Keep" else "Keep this", keep == e.id) { keep = e.id }
                        IconButton(onClick = { onOpenObject(e.id) }) { Icon(GhostIcons.ChevronRight, contentDescription = "Open ${e.obj.title}") }
                    }
                }
                Row {
                    GhostTextButton("Not duplicates", { vm.dismiss(group.signature) })
                    Spacer(Modifier.weight(1f))
                    GhostTextButton("Trash the others", { vm.trash(group.members.map { it.id }.filter { it != keep }) }, color = GhostTheme.colors.warning)
                }
            }
        }
    }
}
