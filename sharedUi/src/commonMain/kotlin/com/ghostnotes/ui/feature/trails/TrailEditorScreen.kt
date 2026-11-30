package com.ghostnotes.ui.feature.trails

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.model.MediaKind
import com.ghostnotes.shared.domain.repository.DraftMedia
import com.ghostnotes.shared.domain.repository.GhostObjectRepository
import com.ghostnotes.shared.domain.repository.PlacementRepository
import com.ghostnotes.shared.domain.trails.GhostTrail
import com.ghostnotes.shared.domain.trails.PlayIssue
import com.ghostnotes.shared.domain.trails.StopChallenge
import com.ghostnotes.shared.domain.trails.TrailCover
import com.ghostnotes.shared.domain.trails.TrailEngine
import com.ghostnotes.shared.domain.trails.TrailInput
import com.ghostnotes.shared.domain.trails.TrailKind
import com.ghostnotes.shared.domain.trails.TrailRepository
import com.ghostnotes.shared.domain.trails.TrailReward
import com.ghostnotes.shared.domain.trails.TrailRun
import com.ghostnotes.shared.domain.trails.TrailSettings
import com.ghostnotes.shared.domain.trails.TrailStop
import com.ghostnotes.shared.platform.AppPermission
import com.ghostnotes.shared.platform.MediaPicker
import com.ghostnotes.shared.platform.PermissionController
import com.ghostnotes.ui.common.Presentation
import com.ghostnotes.ui.designsystem.DetailScreen
import com.ghostnotes.ui.designsystem.GhostCard
import com.ghostnotes.ui.designsystem.GhostIcons
import com.ghostnotes.ui.designsystem.GhostTextButton
import com.ghostnotes.ui.designsystem.GhostTheme
import com.ghostnotes.ui.designsystem.InfoRow
import com.ghostnotes.ui.designsystem.PrimaryButton
import com.ghostnotes.ui.designsystem.SecondaryButton
import com.ghostnotes.ui.designsystem.SectionLabel
import com.ghostnotes.ui.designsystem.SegmentedChoice
import com.ghostnotes.ui.designsystem.ToggleRow
import com.ghostnotes.ui.feature.studio.ChoiceChips
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf
import kotlin.random.Random
import kotlin.time.Instant

data class TrailForm(
    val kind: TrailKind,
    val title: String = "",
    val description: String = "",
    val cover: TrailCover = TrailCover.Generated(seed = Random.nextInt(1, 1_000_000)),
    val settings: TrailSettings = TrailSettings.defaultsFor(kind),
)

/**
 * Creates or edits a trail. A new trail is saved the first time the user saves or adds a stop (stops belong to a
 * saved trail). The cover picture, if any, is kept in memory until then.
 */
class TrailEditorViewModel(
    trailId: String,
    kindKey: String,
    private val trails: TrailRepository,
    objects: GhostObjectRepository,
    placements: PlacementRepository,
    private val picker: MediaPicker,
    private val permissions: PermissionController,
) : ViewModel() {
    private val _id = MutableStateFlow(trailId.ifBlank { null })
    val id: StateFlow<String?> = _id.asStateFlow()
    private val _form = MutableStateFlow(TrailForm(TrailKind.fromKey(kindKey)))
    val form: StateFlow<TrailForm> = _form.asStateFlow()
    private val _dirty = MutableStateFlow(trailId.isBlank())
    val dirty: StateFlow<Boolean> = _dirty.asStateFlow()
    private val _message = MutableStateFlow<Pair<String, Boolean>?>(null)
    val message: StateFlow<Pair<String, Boolean>?> = _message.asStateFlow()
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()
    private var pendingCover: ByteArray? = null
    private val _deleted = MutableStateFlow(false)
    val deleted: StateFlow<Boolean> = _deleted.asStateFlow()

    val ghosts: StateFlow<List<GhostChoice>> = ghostChoices(objects, placements).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val stops: StateFlow<List<TrailStop>> = combine(_id, trails.observeAllStops()) { id, all -> all.filter { it.trailId == id }.sortedBy { it.position } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val runs: StateFlow<List<TrailRun>> = combine(_id, trails.observeAllRuns()) { id, all -> all.filter { it.trailId == id } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val issues: StateFlow<List<PlayIssue>> = combine(_form, stops, ghosts) { f, s, g ->
        val placed = g.filter { it.placedInAr }.map { it.obj.id.value }.toSet()
        TrailEngine.playIssues(com.ghostnotes.shared.domain.trails.TrailBundle(GhostTrail("", f.kind, f.title, f.description, f.cover, f.settings, Instant.DISTANT_PAST, Instant.DISTANT_PAST), s)) { it in placed }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        if (trailId.isNotBlank()) viewModelScope.launch {
            when (val r = trails.bundle(trailId)) {
                is AppResult.Ok -> { val t = r.value.trail; _form.value = TrailForm(t.kind, t.title, t.description, t.cover, t.settings); _dirty.value = false }
                is AppResult.Err -> _message.value = r.error.message to true
            }
        }
    }

    fun edit(f: (TrailForm) -> TrailForm) { _form.update(f); _dirty.value = true }

    fun setKind(k: TrailKind) = edit { old ->
        // Switching applies that kind's play settings; the reward stays.
        val defaults = TrailSettings.defaultsFor(k)
        old.copy(kind = k, settings = defaults.copy(reward = old.settings.reward ?: defaults.reward))
    }

    fun shuffleCover() = edit { f ->
        val g = f.cover as? TrailCover.Generated ?: TrailCover.Generated()
        pendingCover = null
        f.copy(cover = g.copy(seed = Random.nextInt(1, 1_000_000)))
    }

    fun setGenerated(motif: com.ghostnotes.shared.domain.trails.CoverMotif? = null, palette: Int? = null) = edit { f ->
        val g = f.cover as? TrailCover.Generated ?: TrailCover.Generated(seed = Random.nextInt(1, 1_000_000))
        pendingCover = null
        f.copy(cover = g.copy(motif = motif ?: g.motif, palette = palette ?: g.palette))
    }

    fun coverFromGhost(id: String) { pendingCover = null; edit { it.copy(cover = TrailCover.Ghost(id)) } }

    fun pickCoverPhoto(camera: Boolean) = viewModelScope.launch {
        if (camera && !permissions.status(AppPermission.CAMERA).isGranted && !permissions.request(AppPermission.CAMERA).isGranted) {
            _message.value = "Camera permission is needed to take a photo." to true; return@launch
        }
        when (val r = if (camera) picker.capturePhoto() else picker.pickImage()) {
            is AppResult.Ok -> r.value?.let { img -> pendingCover = img.bytes; edit { it.copy(cover = TrailCover.Image(COVER_KEY)) } }
            is AppResult.Err -> _message.value = r.error.message to true
        }
    }

    /** The picture to show while a new cover is not saved yet. */
    fun pendingCoverBytes(): ByteArray? = pendingCover

    fun setReward(reward: TrailReward?) = edit { it.copy(settings = it.settings.copy(reward = reward)) }

    /** Saves; returns the trail id (also for "Add stop" on a new trail). */
    suspend fun saveNow(): String? {
        val f = _form.value
        val input = TrailInput(f.kind, f.title, f.description, f.cover, f.settings)
        val media = if (f.cover is TrailCover.Image && (f.cover as TrailCover.Image).assetId == COVER_KEY) {
            val bytes = pendingCover ?: run { _message.value = "The cover picture is missing" to true; return null }
            listOf(DraftMedia(COVER_KEY, MediaKind.IMAGE, bytes, "image/jpeg", "jpg"))
        } else emptyList()
        _busy.value = true
        val id = _id.value
        val r = if (id == null) trails.create(input, media) else trails.update(id, input, media)
        _busy.value = false
        return when (r) {
            is AppResult.Ok -> {
                _id.value = r.value.id
                _form.update { it.copy(cover = r.value.cover) }
                pendingCover = null
                _dirty.value = false
                _message.value = "Saved" to false
                r.value.id
            }
            is AppResult.Err -> { _message.value = r.error.message to true; null }
        }
    }

    fun save() = viewModelScope.launch { saveNow() }

    fun moveStop(stopId: String, up: Boolean) = viewModelScope.launch { report(trails.moveStop(stopId, up), null) }
    fun deleteStop(stopId: String) = viewModelScope.launch { report(trails.deleteStop(stopId), "Stop removed") }
    fun deleteRun(runId: String) = viewModelScope.launch { report(trails.deleteRun(runId), "Removed from the history") }

    fun duplicate(onDone: (String) -> Unit) = viewModelScope.launch {
        val id = _id.value ?: return@launch
        when (val r = trails.duplicate(id)) {
            is AppResult.Ok -> onDone(r.value.id)
            is AppResult.Err -> _message.value = r.error.message to true
        }
    }

    fun delete() = viewModelScope.launch {
        val id = _id.value ?: run { _deleted.value = true; return@launch }
        when (val r = trails.delete(id)) {
            is AppResult.Ok -> _deleted.value = true
            is AppResult.Err -> _message.value = r.error.message to true
        }
    }

    private fun report(r: AppResult<*>, ok: String?) {
        _message.value = when (r) {
            is AppResult.Ok -> ok?.let { it to false }
            is AppResult.Err -> r.error.message to true
        }
    }

    companion object {
        const val COVER_KEY = "new:cover"
    }
}

@Composable
fun TrailEditorScreen(
    trailId: String,
    kind: String,
    onBack: () -> Unit,
    onEditStop: (trailId: String, stopId: String) -> Unit,
    onPlay: (String) -> Unit,
    onOpenTrail: (String) -> Unit,
    vm: TrailEditorViewModel = koinViewModel(key = "trail-editor-$trailId-$kind") { parametersOf(trailId, kind) },
) {
    val form by vm.form.collectAsStateWithLifecycle()
    val id by vm.id.collectAsStateWithLifecycle()
    val stops by vm.stops.collectAsStateWithLifecycle()
    val runs by vm.runs.collectAsStateWithLifecycle()
    val issues by vm.issues.collectAsStateWithLifecycle()
    val ghosts by vm.ghosts.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val dirty by vm.dirty.collectAsStateWithLifecycle()
    val deleted by vm.deleted.collectAsStateWithLifecycle()
    var pickCoverGhost by remember { mutableStateOf(false) }
    var pickReward by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    LaunchedEffect(deleted) { if (deleted) onBack() }
    val hunt = form.kind == TrailKind.TREASURE_HUNT

    DetailScreen(
        title = when {
            id == null && hunt -> "New treasure hunt"
            id == null -> "New trail"
            hunt -> "Edit treasure hunt"
            else -> "Edit trail"
        },
        onBack = onBack,
    ) {
        SegmentedChoice(TrailKind.entries, form.kind, TrailText::kind, vm::setKind)
        Text(
            if (hunt) "A treasure hunt keeps its stops secret: each clue appears only once the previous stop is found, and you are told only whether you are getting warmer. It ends with a reward."
            else "A trail is a journey through places in order, with a clue and instructions at each stop. Its stops can be shown on a map and guided to.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(form.title, { t -> vm.edit { it.copy(title = t.take(GhostTrail.TITLE_MAX)) } }, label = { Text("Title") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(form.description, { t -> vm.edit { it.copy(description = t.take(GhostTrail.DESCRIPTION_MAX)) } }, label = { Text("Description") }, minLines = 2, modifier = Modifier.fillMaxWidth())

        SectionLabel("Cover")
        val pendingImage = vm.pendingCoverBytes()
        if (form.cover is TrailCover.Image && (form.cover as TrailCover.Image).assetId == TrailEditorViewModel.COVER_KEY && pendingImage != null) {
            val bmp = remember(pendingImage) { com.ghostnotes.ui.platform.ImageCodec.decode(pendingImage, 900) }
            if (bmp != null) androidx.compose.foundation.Image(bmp, "New cover picture", contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.fillMaxWidth().height(150.dp).clip(MaterialTheme.shapes.large))
        } else {
            TrailCoverArt(form.cover, form.kind, Modifier.fillMaxWidth().height(150.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton("Shuffle artwork", vm::shuffleCover, Modifier.weight(1f))
            SecondaryButton("Photo", { vm.pickCoverPhoto(camera = false) }, Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton("Take photo", { vm.pickCoverPhoto(camera = true) }, Modifier.weight(1f))
            SecondaryButton("Use a ghost", { pickCoverGhost = true }, Modifier.weight(1f))
        }
        (form.cover as? TrailCover.Generated)?.let { g ->
            ChoiceChips(TrailText.motifs, g.motif, TrailText::motif, { vm.setGenerated(motif = it) })
            ChoiceChips(TrailText.palettes.indices.toList(), g.palette, { listOf("Moss", "Slate", "Dusk", "Amber")[it] }, { vm.setGenerated(palette = it) })
        }

        SectionLabel("How it plays")
        val s = form.settings
        ToggleRow("In order", "Stops must be found one after another", s.ordered) { v -> vm.edit { it.copy(settings = it.settings.copy(ordered = v)) } }
        ToggleRow("Show where stops are", "Distances, a schematic map and \"Guide me\". Off keeps them secret: only warmer / colder", s.revealLocations) { v -> vm.edit { it.copy(settings = it.settings.copy(revealLocations = v)) } }
        ToggleRow("Compass arrow", "Point towards the stop to find, even when its location is secret", s.showDirection) { v -> vm.edit { it.copy(settings = it.settings.copy(showDirection = v)) } }
        ToggleRow("Allow \"I'm here\"", "Check in without GPS confirmation (indoors, poor GPS). Off: stops unlock by location only", s.allowManualCheckIn) { v -> vm.edit { it.copy(settings = it.settings.copy(allowManualCheckIn = v)) } }
        ToggleRow("Hide upcoming clues", "A clue appears only when the stop before it is found", s.hideUpcomingClues) { v -> vm.edit { it.copy(settings = it.settings.copy(hideUpcomingClues = v)) } }

        SectionLabel(if (hunt) "Final reward" else "Reward at the end")
        val reward = s.reward ?: TrailReward()
        OutlinedTextField(reward.title, { t -> vm.setReward(reward.copy(title = t.take(80))) }, label = { Text("Reward title") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(reward.message, { t -> vm.setReward(reward.copy(message = t.take(TrailStop.TEXT_MAX))) }, label = { Text("Message revealed at the end") }, minLines = 2, modifier = Modifier.fillMaxWidth())
        val rewardGhost = reward.objectId?.let { rid -> ghosts.firstOrNull { it.obj.id.value == rid } }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(rewardGhost?.let { "Prize ghost: ${it.title}" } ?: "No prize ghost", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            GhostTextButton(if (rewardGhost == null) "Choose ghost" else "Change", { pickReward = true })
            if (rewardGhost != null) GhostTextButton("Remove", { vm.setReward(reward.copy(objectId = null)) })
        }
        Text("Tip: make the prize ghost Hidden (its page → Time & visibility), so it is seen only through the reward.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

        PrimaryButton(if (id == null) "Save" else if (dirty) "Save changes" else "Saved", vm::save, Modifier.fillMaxWidth(), enabled = !busy && dirty, loading = busy)
        message?.let { (text, error) -> Text(text, color = if (error) GhostTheme.colors.danger else GhostTheme.colors.positive, style = MaterialTheme.typography.bodyMedium) }

        SectionLabel("Stops")
        if (stops.isEmpty()) Text("No stops yet. Each stop is a ghost, a saved place or a point, with a clue and optional hint and challenge.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        stops.forEachIndexed { i, stop ->
            GhostCard(onClick = { id?.let { onEditStop(it, stop.id) } }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${i + 1}. ${stop.title}", style = MaterialTheme.typography.titleSmall)
                        Text(stopSummary(stop, ghosts), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = { vm.moveStop(stop.id, up = true) }, enabled = i > 0) { Icon(GhostIcons.ChevronUp, contentDescription = "Move ${stop.title} earlier") }
                    IconButton(onClick = { vm.moveStop(stop.id, up = false) }, enabled = i < stops.lastIndex) { Icon(GhostIcons.ChevronDown, contentDescription = "Move ${stop.title} later") }
                    IconButton(onClick = { vm.deleteStop(stop.id) }) { Icon(GhostIcons.Trash, contentDescription = "Remove ${stop.title}") }
                }
            }
        }
        SecondaryButton("Add stop", {
            scope.launch { (id ?: vm.saveNow())?.let { tid -> onEditStop(tid, "") } }
        }, Modifier.fillMaxWidth(), enabled = !busy && form.title.isNotBlank())
        if (issues.isNotEmpty() && stops.isNotEmpty()) {
            GhostCard {
                Text("Before you play", style = MaterialTheme.typography.titleSmall, color = GhostTheme.colors.warning)
                issues.forEach { Text("• ${it.message}", style = MaterialTheme.typography.bodySmall) }
            }
        }
        id?.let { tid ->
            PrimaryButton(if (runs.any { it.isActive }) "Continue playing" else "Play", { scope.launch { if (!dirty || vm.saveNow() != null) onPlay(tid) } }, Modifier.fillMaxWidth(), enabled = stops.isNotEmpty())
            if (runs.isNotEmpty()) {
                SectionLabel("Play history")
                runs.forEach { r ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(Presentation.dateTime(r.startedAt), style = MaterialTheme.typography.bodyMedium)
                            Text(
                                when {
                                    r.finishedAt != null -> "Completed in ${TrailText.duration(r.durationMs ?: 0)}" + if (r.hintsUsed > 0) " · ${r.hintsUsed} hint${if (r.hintsUsed == 1) "" else "s"}" else ""
                                    r.abandonedAt != null -> "Stopped"
                                    else -> "In progress"
                                },
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (!r.isActive) IconButton(onClick = { vm.deleteRun(r.id) }) { Icon(GhostIcons.Trash, contentDescription = "Remove this play from the history") }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryButton("Duplicate", { vm.duplicate(onOpenTrail) }, Modifier.weight(1f))
                SecondaryButton("Delete", { confirmDelete = true }, Modifier.weight(1f))
            }
        }
    }

    if (pickCoverGhost) GhostPickerDialog("Cover ghost", ghosts, requireLocation = false, onDismiss = { pickCoverGhost = false }) { vm.coverFromGhost(it.obj.id.value); pickCoverGhost = false }
    if (pickReward) GhostPickerDialog("Prize ghost", ghosts, requireLocation = false, onDismiss = { pickReward = false }) { c ->
        vm.setReward((form.settings.reward ?: TrailReward()).copy(objectId = c.obj.id.value)); pickReward = false
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete “${form.title}”?") },
            text = { Text("Its stops and play history are deleted. Your ghosts and places are not touched. This cannot be undone.") },
            confirmButton = { GhostTextButton("Delete", { confirmDelete = false; vm.delete() }, color = GhostTheme.colors.danger) },
            dismissButton = { GhostTextButton("Cancel", { confirmDelete = false }) },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    }
}

fun stopSummary(stop: TrailStop, ghosts: List<GhostChoice>): String {
    val where = when {
        stop.objectId != null -> "At ghost " + (ghosts.firstOrNull { it.obj.id.value == stop.objectId }?.title ?: "(deleted)")
        stop.placeId != null -> "At a saved place"
        stop.coordinate != null -> "At a point"
        else -> "No location"
    }
    val what = when (stop.details.challenge) {
        is StopChallenge.Riddle -> "riddle"
        is StopChallenge.Task -> "task"
        is StopChallenge.FindInAr -> "find in AR"
        null -> null
    }
    return listOfNotNull(where, "${stop.radiusM.toInt()} m", what, if (stop.details.hint?.isEmpty == false) "hint" else null).joinToString(" · ")
}
