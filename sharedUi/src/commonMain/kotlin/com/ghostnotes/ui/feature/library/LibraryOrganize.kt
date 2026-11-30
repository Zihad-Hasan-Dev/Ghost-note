package com.ghostnotes.ui.feature.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.library.FolderRepository
import com.ghostnotes.shared.domain.library.FolderTree
import com.ghostnotes.shared.domain.library.GhostFolder
import com.ghostnotes.shared.domain.library.GhostLabel
import com.ghostnotes.shared.domain.library.LabelColor
import com.ghostnotes.shared.domain.library.LabelRepository
import com.ghostnotes.shared.domain.library.LibraryEntry
import com.ghostnotes.shared.domain.library.TagInfo
import com.ghostnotes.shared.domain.library.TagRepository
import com.ghostnotes.shared.domain.library.Tags
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.places.CollectionRepository
import com.ghostnotes.shared.domain.places.GhostCollection
import com.ghostnotes.ui.designsystem.GhostIcons
import com.ghostnotes.ui.designsystem.GhostTextButton
import com.ghostnotes.ui.designsystem.GhostTheme
import com.ghostnotes.ui.designsystem.SectionLabel
import com.ghostnotes.ui.feature.map.Chip
import com.ghostnotes.ui.feature.map.ChipRow

/** The ways of organising one or many ghosts, shared by the library (bulk) and a ghost's details (one). */
class Organizer(
    private val collections: CollectionRepository,
    private val folders: FolderRepository,
    private val tags: TagRepository,
    private val labels: LabelRepository,
) {
    /** Each call returns a confirmation or an error, ready to show. */
    data class Outcome(val text: String, val isError: Boolean)

    private fun <T> AppResult<T>.say(ok: String): Outcome = when (this) {
        is AppResult.Ok -> Outcome(ok, false)
        is AppResult.Err -> Outcome(error.message, true)
    }

    private fun count(ids: Collection<GhostId>) = if (ids.size == 1) "1 ghost" else "${ids.size} ghosts"

    suspend fun setCollection(ids: Collection<GhostId>, c: GhostCollection, add: Boolean) =
        collections.setMembers(c.id, ids, add).say(if (add) "Added ${count(ids)} to “${c.name}”" else "Removed ${count(ids)} from “${c.name}”")

    suspend fun createCollection(ids: Collection<GhostId>, name: String): Outcome = when (val r = collections.create(name)) {
        is AppResult.Ok -> setCollection(ids, r.value, true)
        is AppResult.Err -> Outcome(r.error.message, true)
    }

    suspend fun setFolder(ids: Collection<GhostId>, folder: GhostFolder?) =
        folders.setFolder(ids, folder?.id).say(if (folder == null) "Took ${count(ids)} out of folders" else "Moved ${count(ids)} to “${folder.name}”")

    suspend fun createFolder(ids: Collection<GhostId>, name: String, parentId: String?): Outcome = when (val r = folders.create(name, parentId)) {
        is AppResult.Ok -> setFolder(ids, r.value)
        is AppResult.Err -> Outcome(r.error.message, true)
    }

    suspend fun addTags(ids: Collection<GhostId>, input: String): Outcome {
        val parsed = Tags.parse(input)
        if (parsed.isEmpty()) return Outcome("Type a tag", true)
        return tags.add(ids, parsed).say("Tagged ${count(ids)} " + parsed.joinToString(" ") { "#$it" })
    }

    suspend fun removeTag(ids: Collection<GhostId>, tag: String) = tags.remove(ids, tag).say("Removed #$tag")

    suspend fun setLabel(ids: Collection<GhostId>, label: GhostLabel, on: Boolean) =
        labels.set(ids, label.id, on).say(if (on) "Labelled ${count(ids)} “${label.name}”" else "Removed “${label.name}”")

    suspend fun createLabel(ids: Collection<GhostId>, name: String, color: LabelColor): Outcome = when (val r = labels.create(name, color)) {
        is AppResult.Ok -> setLabel(ids, r.value, true)
        is AppResult.Err -> Outcome(r.error.message, true)
    }
}

enum class OrganizeMode(val title: String) { COLLECTIONS("Collections"), FOLDER("Move to folder"), TAGS("Tags"), LABELS("Labels") }

/** What the picker shows: the user's organisation and the ghosts being organised. */
data class OrganizeData(
    val targets: List<LibraryEntry>,
    val collections: List<GhostCollection>,
    val folders: List<GhostFolder>,
    val labels: List<GhostLabel>,
    val allTags: List<TagInfo>,
)

/** What the picker asks for. */
interface OrganizeActions {
    fun setCollection(c: GhostCollection, add: Boolean)
    fun createCollection(name: String)
    fun setFolder(folder: GhostFolder?)
    fun createFolder(name: String)
    fun addTags(input: String)
    fun removeTag(tag: String)
    fun setLabel(label: GhostLabel, on: Boolean)
    fun createLabel(name: String, color: LabelColor)
}

/** All, some or none of the targets. */
private enum class Share { ALL, SOME, NONE }

private fun List<LibraryEntry>.share(has: (LibraryEntry) -> Boolean): Share {
    val n = count(has)
    return when { n == 0 -> Share.NONE; n == size -> Share.ALL; else -> Share.SOME }
}

/**
 * A panel over the current screen (not a dialog window), with a scrim that closes it. Used for the
 * organise pickers and the library's sort and filter panels.
 */
@Composable
fun BoxScope.OverlayPanel(title: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Box(
        Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.5f))
            .clickable(role = Role.Button, onClickLabel = "Close") { onDismiss() }
            .semantics { contentDescription = "Close $title" },
    )
    Surface(
        Modifier.align(Alignment.BottomCenter).widthIn(max = 720.dp).fillMaxWidth().heightIn(max = 560.dp),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 0.dp,
    ) {
        Column(Modifier.padding(GhostTheme.spacing.lg)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                IconButton(onClick = onDismiss) { Icon(GhostIcons.Close, contentDescription = "Done") }
            }
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(GhostTheme.spacing.sm), content = content)
        }
    }
}

@Composable
fun LabelDot(color: LabelColor, size: Int = 10) {
    Box(Modifier.size(size.dp).clip(CircleShape).background(Color(color.argb)))
}

@Composable
private fun ShareRow(text: String, share: Share, leading: @Composable () -> Unit, onClick: () -> Unit) {
    val stateText = when (share) { Share.ALL -> "In"; Share.SOME -> "Some"; Share.NONE -> "" }
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).clickable(role = Role.Checkbox, onClick = onClick)
            .semantics(mergeDescendants = true) {}
            .padding(vertical = 10.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading()
        Spacer(Modifier.width(12.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        if (share != Share.NONE) Text(stateText, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(8.dp))
        Icon(
            if (share == Share.ALL) GhostIcons.Check else if (share == Share.SOME) GhostIcons.Minus else GhostIcons.Plus,
            contentDescription = null,
            tint = if (share == Share.NONE) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun NewNameField(label: String, max: Int, action: String, onCreate: (String) -> Unit, extra: @Composable () -> Unit = {}) {
    var text by remember { mutableStateOf("") }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(text, { text = it.take(max) }, label = { Text(label) }, singleLine = true, modifier = Modifier.weight(1f))
        GhostTextButton(action, { if (text.isNotBlank()) { onCreate(text); text = "" } })
    }
    extra()
}

@Composable
fun BoxScope.OrganizePicker(mode: OrganizeMode, data: OrganizeData, actions: OrganizeActions, onDismiss: () -> Unit) {
    val n = data.targets.size
    val title = mode.title + if (n > 1) " · $n ghosts" else ""
    OverlayPanel(title, onDismiss) {
        when (mode) {
            OrganizeMode.COLLECTIONS -> {
                Text("A ghost can be in many collections.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                data.collections.forEach { c ->
                    val share = data.targets.share { c.id in it.collectionIds }
                    ShareRow(c.name, share, { Icon(GhostIcons.Collection, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp)) }) {
                        actions.setCollection(c, share != Share.ALL)
                    }
                }
                NewNameField("New collection", GhostCollection.NAME_MAX, "Create and add", actions::createCollection)
            }
            OrganizeMode.FOLDER -> {
                Text("A ghost lives in one folder. Folders can hold folders.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val unfiled = data.targets.share { it.folderId == null }
                ShareRow("No folder", unfiled, { Icon(GhostIcons.Library, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp)) }) { actions.setFolder(null) }
                FolderTree.flatten(data.folders).forEach { (f, level) ->
                    val share = data.targets.share { it.folderId == f.id }
                    Row(Modifier.padding(start = (level * 18).dp)) {
                        ShareRow(f.name, share, { Icon(GhostIcons.Folder, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp)) }) { actions.setFolder(f) }
                    }
                }
                NewNameField("New folder", GhostFolder.NAME_MAX, "Create and move", actions::createFolder)
            }
            OrganizeMode.TAGS -> {
                var input by remember { mutableStateOf("") }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        input, { input = it.take(200) }, label = { Text("Add tags, separated by commas") }, singleLine = true, modifier = Modifier.weight(1f),
                    )
                    GhostTextButton("Add", { if (input.isNotBlank()) { actions.addTags(input); input = "" } })
                }
                val onTargets = data.targets.flatMap { it.tags }.distinctBy(Tags::key)
                if (onTargets.isNotEmpty()) {
                    SectionLabel(if (n > 1) "On these ghosts" else "On this ghost")
                    ChipRow {
                        onTargets.forEach { t ->
                            val all = data.targets.all { e -> e.tags.any { Tags.key(it) == Tags.key(t) } }
                            Chip("#$t" + if (all) "" else " (some)", true, GhostIcons.Close) { actions.removeTag(t) }
                        }
                    }
                }
                val suggestions = data.allTags.filter { info -> onTargets.none { Tags.key(it) == info.key } }
                if (suggestions.isNotEmpty()) {
                    SectionLabel("Your tags")
                    ChipRow { suggestions.forEach { t -> Chip("#${t.tag}", false, GhostIcons.Plus) { actions.addTags(t.tag) } } }
                }
            }
            OrganizeMode.LABELS -> {
                data.labels.forEach { l ->
                    val share = data.targets.share { l.id in it.labelIds }
                    ShareRow(l.name, share, { LabelDot(l.color, 14) }) { actions.setLabel(l, share != Share.ALL) }
                }
                var color by remember { mutableStateOf(LabelColor.MOSS) }
                NewNameField("New label", GhostLabel.NAME_MAX, "Create and apply", { actions.createLabel(it, color) }) {
                    LabelColorChoice(color) { color = it }
                }
            }
        }
    }
}

@Composable
fun LabelColorChoice(selected: LabelColor, onSelect: (LabelColor) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        LabelColor.entries.forEach { c ->
            Box(
                Modifier.size(28.dp).clip(CircleShape)
                    .background(if (c == selected) MaterialTheme.colorScheme.onSurface else Color.Transparent)
                    .padding(3.dp).clip(CircleShape).background(Color(c.argb))
                    .clickable(role = Role.RadioButton) { onSelect(c) }
                    .semantics { contentDescription = "Colour ${LibraryText.colorName(c)}" + if (c == selected) ", selected" else "" },
            )
        }
    }
}
