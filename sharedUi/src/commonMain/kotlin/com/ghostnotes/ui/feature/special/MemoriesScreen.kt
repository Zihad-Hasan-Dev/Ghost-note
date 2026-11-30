package com.ghostnotes.ui.feature.special

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.library.LibraryRepository
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.places.SavedLocation
import com.ghostnotes.shared.domain.places.SavedLocationRepository
import com.ghostnotes.shared.domain.special.CollectionLockService
import com.ghostnotes.shared.domain.special.Concealments
import com.ghostnotes.shared.domain.special.GhostMoment
import com.ghostnotes.shared.domain.special.Memories
import com.ghostnotes.shared.domain.special.MemoryItem
import com.ghostnotes.shared.domain.special.MemoryItemKind
import com.ghostnotes.shared.domain.special.MemoryTimeline
import com.ghostnotes.shared.domain.special.MomentInput
import com.ghostnotes.shared.domain.special.MomentKind
import com.ghostnotes.shared.domain.special.MomentRepository
import com.ghostnotes.shared.domain.special.MomentTime
import com.ghostnotes.shared.domain.special.TimeMath
import com.ghostnotes.shared.platform.AppPermission
import com.ghostnotes.shared.platform.LocalNotifier
import com.ghostnotes.shared.platform.NotifierStatus
import com.ghostnotes.shared.platform.PermissionController
import com.ghostnotes.ui.designsystem.CardTitle
import com.ghostnotes.ui.designsystem.DetailScreen
import com.ghostnotes.ui.designsystem.EmptyState
import com.ghostnotes.ui.designsystem.GhostCard
import com.ghostnotes.ui.designsystem.GhostIcons
import com.ghostnotes.ui.designsystem.GhostTextButton
import com.ghostnotes.ui.designsystem.GhostTheme
import com.ghostnotes.ui.designsystem.LoadingState
import com.ghostnotes.ui.designsystem.PrimaryButton
import com.ghostnotes.ui.designsystem.SectionLabel
import com.ghostnotes.ui.designsystem.ToggleRow
import com.ghostnotes.ui.feature.map.Chip
import com.ghostnotes.ui.feature.map.ChipRow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf
import kotlin.time.Clock

class MemoriesViewModel(
    library: LibraryRepository,
    moments: MomentRepository,
    locks: CollectionLockService,
    private val notifier: LocalNotifier,
    private val permissions: PermissionController,
) : ViewModel() {
    private val minute = flow { while (true) { emit(Unit); delay(60_000) } }
    val objects: StateFlow<Map<GhostId, GhostObject>> = combine(library.observeAllObjects(), minute) { o, _ -> o.associateBy { it.id } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())
    val timeline: StateFlow<MemoryTimeline?> = combine(library.observeAllObjects(), moments.observeAll(), locks.hiddenMembers, minute) { o, m, hidden, _ ->
        Memories.timeline(o, m, Clock.System.now().toEpochMilliseconds(), TimeZone.currentSystemDefault(), hidden)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _status = MutableStateFlow(notifier.status())
    val status: StateFlow<NotifierStatus> = _status.asStateFlow()
    fun refresh() { _status.value = notifier.status() }
    fun askNotifications() = viewModelScope.launch { permissions.request(AppPermission.NOTIFICATIONS); refresh() }
}

/** Today, on this day, what is coming, milestones and the past: everything time-related in one place. */
@Composable
fun MemoriesScreen(
    onBack: () -> Unit,
    onOpenObject: (GhostId) -> Unit,
    onReminders: () -> Unit,
    vm: MemoriesViewModel = koinViewModel(),
) {
    val t by vm.timeline.collectAsStateWithLifecycle()
    val objects by vm.objects.collectAsStateWithLifecycle()
    val status by vm.status.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.refresh() }
    DetailScreen(title = "Memories", onBack = onBack) {
        val timeline = t
        if (!status.permission.isGranted) {
            GhostCard {
                CardTitle(GhostIcons.Bell, "Notifications are off") {}
                Text("Time capsules, special dates and reminders still appear here, but cannot notify you.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row { GhostTextButton("Allow notifications", vm::askNotifications); GhostTextButton("How reminders work", onReminders) }
            }
        }
        if (timeline == null) { LoadingState("Loading…"); return@DetailScreen }
        if (timeline.isEmpty) {
            EmptyState(GhostIcons.Sparkle, "No memories yet", "Seal a time capsule, or open a ghost → Time & visibility → Add memory for a special date, a milestone, a planned visit or a reminder.")
            GhostTextButton("How reminders work", onReminders)
            return@DetailScreen
        }
        Group("Today", timeline.today, objects, onOpenObject, "Nothing today.")
        Group("Coming up", timeline.upcoming, objects, onOpenObject, "Nothing planned in the next months.")
        if (timeline.milestones.isNotEmpty()) Group("Milestones", timeline.milestones, objects, onOpenObject, "")
        if (timeline.places.isNotEmpty()) Group("At places", timeline.places, objects, onOpenObject, "")
        if (timeline.past.isNotEmpty()) Group("Past", timeline.past.take(30), objects, onOpenObject, "")
        GhostTextButton("How reminders work", onReminders)
    }
}

@Composable
private fun Group(title: String, items: List<MemoryItem>, objects: Map<GhostId, GhostObject>, onOpen: (GhostId) -> Unit, empty: String) {
    SectionLabel(title)
    if (items.isEmpty()) {
        Text(empty, style = MaterialTheme.typography.bodySmall, color = GhostTheme.colors.textTertiary)
        return
    }
    items.forEach { i ->
        val o = objects[i.objectId]
        GhostCard(onClick = { onOpen(i.objectId) }) {
            Row {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(i.title, style = MaterialTheme.typography.titleMedium)
                    Text(SpecialText.memoryItem(i), style = MaterialTheme.typography.bodySmall, color = GhostTheme.colors.info)
                    val whenText = when (i.kind) {
                        MemoryItemKind.MOMENT -> i.moment?.let { m -> if (m.kind == MomentKind.PLACE) "" else SpecialText.at(i.atMs) } ?: ""
                        MemoryItemKind.ON_THIS_DAY -> SpecialText.at(i.atMs)
                        else -> ""
                    }
                    if (whenText.isNotBlank()) Text(whenText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (o != null && i.kind == MemoryItemKind.MOMENT) Text("Ghost: " + Concealments.displayTitle(o), style = MaterialTheme.typography.labelSmall, color = GhostTheme.colors.textTertiary)
                }
            }
        }
    }
}

// ───────────────────────────── Memory editor ─────────────────────────────

data class MomentDraft(
    val kind: MomentKind = MomentKind.SPECIAL_DATE,
    val title: String = "",
    val note: String = "",
    val date: String? = null,
    val timeMinute: Int? = null,
    val yearly: Boolean = true,
    val notify: Boolean = true,
    val placeId: String? = null,
)

class MomentEditorViewModel(
    private val objectId: String,
    private val momentId: String,
    private val moments: MomentRepository,
    places: SavedLocationRepository,
    private val permissions: PermissionController,
) : ViewModel() {
    val places: StateFlow<List<SavedLocation>> = places.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    private val _draft = MutableStateFlow(MomentDraft(date = TimeMath.localDate(Clock.System.now().toEpochMilliseconds(), TimeZone.currentSystemDefault()).toString()))
    val draft: StateFlow<MomentDraft> = _draft.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()
    private val _done = MutableStateFlow(false)
    val done: StateFlow<Boolean> = _done.asStateFlow()
    val isEdit = momentId.isNotBlank()

    init {
        if (isEdit) viewModelScope.launch {
            moments.get(momentId)?.let { m -> _draft.value = MomentDraft(m.kind, m.title, m.note, m.date, m.timeMinute, m.yearly, m.notify, m.placeId) }
        }
    }

    fun edit(t: (MomentDraft) -> MomentDraft) { _draft.update(t); _error.value = null }

    /** Sensible defaults per kind: special dates repeat yearly, reminders get a time. */
    fun setKind(k: MomentKind) = edit {
        it.copy(
            kind = k,
            yearly = k == MomentKind.SPECIAL_DATE,
            timeMinute = if (k == MomentKind.REMINDER) it.timeMinute ?: (TimeMath.minuteOfDay(TimeMath.localDateTime(Clock.System.now().toEpochMilliseconds() + 3_600_000L, TimeZone.currentSystemDefault()))) else it.timeMinute,
            notify = k != MomentKind.MILESTONE && k != MomentKind.PLACE,
        )
    }

    fun save() = viewModelScope.launch {
        val d = _draft.value
        val input = MomentInput(GhostId(objectId), d.kind, d.title, d.note, d.date ?: "", d.timeMinute, d.yearly, d.notify && d.kind != MomentKind.PLACE, d.placeId)
        MomentTime.validate(input)?.let { _error.value = it; return@launch }
        val r = if (isEdit) moments.update(momentId, input) else moments.create(input)
        when (r) {
            is AppResult.Ok -> {
                if (input.notify && !permissions.status(AppPermission.NOTIFICATIONS).isGranted) permissions.request(AppPermission.NOTIFICATIONS)
                _done.value = true
            }
            is AppResult.Err -> _error.value = r.error.message
        }
    }

    fun delete() = viewModelScope.launch { if (isEdit) moments.delete(momentId); _done.value = true }
}

@Composable
fun MomentEditorScreen(
    objectId: String,
    momentId: String,
    onDone: () -> Unit,
    vm: MomentEditorViewModel = koinViewModel(key = "moment-$objectId-$momentId") { parametersOf(objectId, momentId) },
) {
    val d by vm.draft.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val done by vm.done.collectAsStateWithLifecycle()
    val places by vm.places.collectAsStateWithLifecycle()
    LaunchedEffect(done) { if (done) onDone() }
    DetailScreen(title = if (vm.isEdit) "Edit memory" else "New memory", onBack = onDone) {
        SectionLabel("Kind")
        ChipRow { MomentKind.entries.forEach { k -> Chip(SpecialText.momentKind(k), d.kind == k) { vm.setKind(k) } } }
        Text(SpecialText.momentHelp(d.kind), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(d.title, { v -> vm.edit { it.copy(title = v.take(GhostMoment.TITLE_MAX)) } }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("moment_title"))
        OutlinedTextField(d.note, { v -> vm.edit { it.copy(note = v.take(GhostMoment.NOTE_MAX)) } }, label = { Text("Note (optional)") }, minLines = 2, modifier = Modifier.fillMaxWidth())
        if (d.kind != MomentKind.PLACE) {
            DateChooser("Date", d.date) { v -> vm.edit { it.copy(date = v) } }
            TimeOfDayChooser("Time", d.timeMinute, { v -> vm.edit { it.copy(timeMinute = v) } }, allowClear = true, clearLabel = "09:00 (default)")
            ToggleRow("Every year", "Repeats on this day each year", d.yearly) { v -> vm.edit { it.copy(yearly = v) } }
            ToggleRow("Notify me", "A local notification at that time", d.notify) { v -> vm.edit { it.copy(notify = v) } }
        }
        if (d.kind == MomentKind.PLACE || d.kind == MomentKind.PLANNED_VISIT) {
            SectionLabel(if (d.kind == MomentKind.PLACE) "Saved place" else "Saved place (optional)")
            if (places.isEmpty()) Text("You have no saved places yet. Save one from the Map.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            ChipRow {
                if (d.kind == MomentKind.PLANNED_VISIT) Chip("The ghost's own spot", d.placeId == null) { vm.edit { it.copy(placeId = null) } }
                places.forEach { p -> Chip(p.label, d.placeId == p.id) { vm.edit { it.copy(placeId = p.id) } } }
            }
        }
        error?.let { Text(it, color = GhostTheme.colors.danger, style = MaterialTheme.typography.bodyMedium) }
        PrimaryButton("Save memory", vm::save, Modifier.fillMaxWidth())
        if (vm.isEdit) GhostTextButton("Delete memory", vm::delete, color = GhostTheme.colors.warning)
    }
}
