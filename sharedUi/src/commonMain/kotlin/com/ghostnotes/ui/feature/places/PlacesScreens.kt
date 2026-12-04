package com.ghostnotes.ui.feature.places

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.map.MapGhost
import com.ghostnotes.shared.domain.map.MapQuery
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.places.CollectionRepository
import com.ghostnotes.shared.domain.places.GhostCollection
import com.ghostnotes.shared.domain.places.LocationGroup
import com.ghostnotes.shared.domain.places.LocationVisit
import com.ghostnotes.shared.domain.places.SavedLocation
import com.ghostnotes.shared.domain.places.SavedLocationRepository
import com.ghostnotes.shared.domain.places.VisitRepository
import com.ghostnotes.shared.domain.places.VisitSummary
import com.ghostnotes.shared.domain.repository.GhostObjectRepository
import com.ghostnotes.shared.domain.repository.PlacementRepository
import com.ghostnotes.shared.domain.repository.SettingsRepository
import com.ghostnotes.shared.domain.settings.AppSettings
import com.ghostnotes.shared.domain.settings.DistanceFormatter
import com.ghostnotes.ui.common.Presentation
import com.ghostnotes.ui.designsystem.CardTitle
import com.ghostnotes.ui.designsystem.DetailScreen
import com.ghostnotes.ui.designsystem.EmptyState
import com.ghostnotes.ui.designsystem.GhostCard
import com.ghostnotes.ui.designsystem.GhostIcons
import com.ghostnotes.ui.designsystem.GhostTextButton
import com.ghostnotes.ui.designsystem.GhostTheme
import com.ghostnotes.ui.designsystem.InfoRow
import com.ghostnotes.ui.designsystem.LoadingState
import com.ghostnotes.ui.designsystem.NavigationRow
import com.ghostnotes.ui.designsystem.SectionLabel
import com.ghostnotes.ui.designsystem.StatusPill
import com.ghostnotes.ui.designsystem.ToggleRow
import com.ghostnotes.ui.designsystem.Tone
import com.ghostnotes.ui.feature.map.MapAction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf
import kotlin.time.Instant

/** The user's geotagged ghosts as map items (shared by the place screens). */
internal fun mapGhosts(
    placements: PlacementRepository,
    objects: GhostObjectRepository,
    /** Phase 7: members of closed locked collections are left out. */
    locks: com.ghostnotes.shared.domain.special.CollectionLockService? = null,
): Flow<List<MapGhost>> =
    combine(placements.observeAll(), objects.observeActive(), locks?.hiddenMembers ?: kotlinx.coroutines.flow.flowOf(emptySet())) { ps, objs, hidden ->
        val byId = objs.associateBy { it.id }
        val nowMs = kotlin.time.Clock.System.now().toEpochMilliseconds()
        ps.groupBy { it.objectId }.mapNotNull { (id, list) ->
            val p = list.minBy { it.createdAt }
            val o = byId[id] ?: return@mapNotNull null
            // Hidden ghosts are never shown at a place; secret ones show only what they allow.
            if (id in hidden || o.special.visibility.mode == com.ghostnotes.shared.domain.special.VisibilityMode.HIDDEN) return@mapNotNull null
            MapGhost(
                id, p.id, com.ghostnotes.shared.domain.special.Concealments.displayTitle(o),
                if (com.ghostnotes.shared.domain.special.Concealments.hidesText(o, nowMs)) "" else o.description,
                o.type, p.geo.coordinate, p.geo.horizontalAccuracyM, p.hasSpatialData, o.isFavorite, o.isArchived, emptySet(), o.createdAt.toEpochMilliseconds(),
            )
        }
    }

/* ------------------------------------------------------------------------------------------------
 * Place details
 * --------------------------------------------------------------------------------------------- */

class LocationDetailViewModel(
    private val id: String,
    private val places: SavedLocationRepository,
    visits: VisitRepository,
    placements: PlacementRepository,
    objects: GhostObjectRepository,
    settingsRepository: SettingsRepository,
    private val locks: com.ghostnotes.shared.domain.special.CollectionLockService? = null,
) : ViewModel() {
    private val sharing = SharingStarted.WhileSubscribed(5_000)
    val settings: StateFlow<AppSettings> = settingsRepository.settings
    val place: StateFlow<SavedLocation?> = places.observe(id).stateIn(viewModelScope, sharing, null)
    private val _loaded = MutableStateFlow(false)
    val groups: StateFlow<List<LocationGroup>> = places.observeGroups().stateIn(viewModelScope, sharing, emptyList())
    val visitList: StateFlow<List<LocationVisit>> = visits.observeForLocation(id).stateIn(viewModelScope, sharing, emptyList())
    val ghosts: StateFlow<List<MapGhost>> = combine(place, mapGhosts(placements, objects, locks)) { p, g -> if (p == null) emptyList() else MapQuery.ghostsIn(p, g).sortedBy { it.title.lowercase() } }
        .stateIn(viewModelScope, sharing, emptyList())
    val exists: StateFlow<Boolean?> = combine(place, _loaded) { p, _ -> p != null }.stateIn(viewModelScope, sharing, null)

    private val _deleted = MutableStateFlow(false)
    val deleted: StateFlow<Boolean> = _deleted.asStateFlow()

    fun delete() = viewModelScope.launch { if (places.delete(id) is AppResult.Ok) _deleted.value = true }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LocationDetailScreen(
    id: String,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onOpenObject: (GhostId) -> Unit,
    onShowOnMap: () -> Unit,
    onGuide: (SavedLocation) -> Unit,
    onOpenAr: () -> Unit,
    vm: LocationDetailViewModel = koinViewModel(key = "place-$id") { parametersOf(id) },
) {
    val place by vm.place.collectAsStateWithLifecycle()
    val groups by vm.groups.collectAsStateWithLifecycle()
    val visits by vm.visitList.collectAsStateWithLifecycle()
    val ghosts by vm.ghosts.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val deleted by vm.deleted.collectAsStateWithLifecycle()
    var confirmDelete by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(deleted) { if (deleted) onBack() }
    val unit = settings.distanceUnit

    DetailScreen(
        title = "Place",
        onBack = onBack,
        actions = {
            if (place != null) {
                IconButton(onClick = onEdit) { Icon(GhostIcons.Edit, contentDescription = "Edit place") }
                IconButton(onClick = { confirmDelete = true }) { Icon(GhostIcons.Trash, contentDescription = "Delete place") }
            }
        },
    ) {
        val p = place ?: run { LoadingState("Loading…"); return@DetailScreen }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(PlacePresentation.categoryIcon(p.category), contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
            Spacer(Modifier.width(12.dp))
            Column {
                Text(p.label, style = MaterialTheme.typography.headlineMedium)
                Text(PlacePresentation.categoryLabel(p.category) + (groups.firstOrNull { it.id == p.groupId }?.let { " · ${it.name}" } ?: ""),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (p.description.isNotBlank()) Text(p.description, style = MaterialTheme.typography.bodyLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            MapAction("Show on map", GhostIcons.Map, onShowOnMap)
            MapAction("Guide me", GhostIcons.Navigate, { onGuide(p) })
            MapAction("Open AR", GhostIcons.Camera, onOpenAr)
        }

        SectionLabel("Location")
        GhostCard {
            Text(Presentation.coordinate(p.coordinate), style = GhostTheme.text.mono)
            InfoRow("Radius", DistanceFormatter.format(p.radiusM, unit))
            InfoRow("Saved", Presentation.dateTime(p.createdAt))
            InfoRow("Changed", Presentation.dateTime(p.updatedAt))
        }

        SectionLabel("Ghosts here (${ghosts.size})")
        if (ghosts.isEmpty()) {
            GhostCard { Text("No ghosts within this place's radius yet.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        } else GhostCard {
            ghosts.forEach { g ->
                ListLine(Presentation.typeIcon(g.type), g.title, Presentation.typeLabel(g.type) + if (g.placedInAr) " · placed in AR" else " · GPS only") { onOpenObject(g.objectId) }
            }
        }

        SectionLabel("Revisit history")
        GhostCard {
            val n = visits.size
            CardTitle(GhostIcons.History, when (n) { 0 -> "No visits recorded yet"; 1 -> "1 visit"; else -> "$n visits" }) {
                visits.firstOrNull()?.let { StatusPill(if (it.isOpen) "Here now" else "Last " + Presentation.relative(it.arrivedAt), if (it.isOpen) Tone.POSITIVE else Tone.NEUTRAL) }
            }
            if (n == 0) Text(
                "Visits are noticed while Ghost Notes is open with location on (no background tracking).",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            visits.take(50).forEach { v -> VisitLine(v, null) }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete this place?") },
            text = { Text("The place and its visit history are deleted. Ghosts here are not touched.") },
            confirmButton = { GhostTextButton("Delete", { confirmDelete = false; vm.delete() }, color = GhostTheme.colors.danger) },
            dismissButton = { GhostTextButton("Cancel", { confirmDelete = false }) },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    }
}

@Composable
internal fun ListLine(icon: ImageVector, title: String, subtitle: String?, onClick: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().let { if (onClick != null) it.clickable(role = Role.Button, onClick = onClick) else it }.padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
        }
        if (onClick != null) Icon(GhostIcons.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
    }
}

private fun time(i: Instant): String = i.toLocalDateTime(TimeZone.currentSystemDefault()).let { "${it.hour.toString().padStart(2, '0')}:${it.minute.toString().padStart(2, '0')}" }

@Composable
private fun VisitLine(v: LocationVisit, placeLabel: String?, onClick: (() -> Unit)? = null) {
    val title = placeLabel ?: Presentation.dateTime(v.arrivedAt)
    val span = if (v.isOpen) "Arrived ${time(v.arrivedAt)} · here now" else "${time(v.arrivedAt)}–${time(v.leftAt!!)} · ${PlacePresentation.duration(v.durationMillis)}"
    ListLine(GhostIcons.History, title, span, onClick)
}

/* ------------------------------------------------------------------------------------------------
 * Places list with groups
 * --------------------------------------------------------------------------------------------- */

class PlacesViewModel(
    private val places: SavedLocationRepository,
    visits: VisitRepository,
    placements: PlacementRepository,
    objects: GhostObjectRepository,
    private val locks: com.ghostnotes.shared.domain.special.CollectionLockService? = null,
) : ViewModel() {
    private val sharing = SharingStarted.WhileSubscribed(5_000)
    val list: StateFlow<List<SavedLocation>?> = places.observeAll().stateIn(viewModelScope, sharing, null)
    val groups: StateFlow<List<LocationGroup>> = places.observeGroups().stateIn(viewModelScope, sharing, emptyList())
    val summaries: StateFlow<Map<String, VisitSummary>> = visits.observeSummaries().stateIn(viewModelScope, sharing, emptyMap())
    val ghostCounts: StateFlow<Map<String, Int>> = combine(places.observeAll(), mapGhosts(placements, objects, locks)) { ps, gs ->
        ps.associate { p -> p.id to gs.count { p.contains(it.coordinate) } }
    }.stateIn(viewModelScope, sharing, emptyMap())
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private fun report(r: AppResult<*>) { _error.value = (r as? AppResult.Err)?.error?.message }
    fun createGroup(name: String) = viewModelScope.launch { report(places.createGroup(name)) }
    fun renameGroup(id: String, name: String) = viewModelScope.launch { report(places.renameGroup(id, name)) }
    fun deleteGroup(id: String) = viewModelScope.launch { report(places.deleteGroup(id)) }
}

@Composable
fun PlacesScreen(
    onBack: () -> Unit,
    onOpenPlace: (String) -> Unit,
    onHistory: () -> Unit,
    onCollections: () -> Unit,
    onOfflineMaps: () -> Unit,
    vm: PlacesViewModel = koinViewModel(),
) {
    val list by vm.list.collectAsStateWithLifecycle()
    val groups by vm.groups.collectAsStateWithLifecycle()
    val summaries by vm.summaries.collectAsStateWithLifecycle()
    val counts by vm.ghostCounts.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    var newGroup by remember { mutableStateOf("") }
    var renaming by remember { mutableStateOf<String?>(null) }
    var renameText by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf<LocationGroup?>(null) }

    DetailScreen(title = "Places", onBack = onBack) {
        GhostCard {
            NavigationRow(GhostIcons.History, "Location history", "Your visits and the ghosts you left, day by day", onHistory)
            NavigationRow(GhostIcons.Collection, "Collections", "Groups of ghosts, for the map's collection filter", onCollections)
            NavigationRow(GhostIcons.Download, "Offline maps", "Map areas stored on this device", onOfflineMaps)
        }
        val all = list ?: run { LoadingState("Loading…"); return@DetailScreen }
        if (all.isEmpty()) {
            EmptyState(GhostIcons.Pin, "No places yet", "On the Map, long-press anywhere (or select a ghost) and choose “Save as place”. Name it, pick a category and a group.")
        }

        SectionLabel("Groups")
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(newGroup, { newGroup = it.take(LocationGroup.NAME_MAX) }, label = { Text("New group") }, singleLine = true, modifier = Modifier.weight(1f))
            GhostTextButton("Add", { if (newGroup.isNotBlank()) { vm.createGroup(newGroup); newGroup = "" } })
        }
        error?.let { Text(it, color = GhostTheme.colors.danger, style = MaterialTheme.typography.bodySmall) }

        (groups.map { it as LocationGroup? } + listOf(null)).forEach { g ->
            val inGroup = all.filter { it.groupId == g?.id }
            if (g == null && inGroup.isEmpty()) return@forEach
            GhostCard {
                if (g != null && renaming == g.id) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(renameText, { renameText = it.take(LocationGroup.NAME_MAX) }, singleLine = true, modifier = Modifier.weight(1f), label = { Text("Group name") })
                        GhostTextButton("Save", { vm.renameGroup(g.id, renameText); renaming = null })
                    }
                } else {
                    CardTitle(GhostIcons.Layers, g?.name ?: "Not in a group") {
                        if (g != null) {
                            IconButton(onClick = { renaming = g.id; renameText = g.name }) { Icon(GhostIcons.Edit, contentDescription = "Rename ${g.name}") }
                            IconButton(onClick = { deleting = g }) { Icon(GhostIcons.Trash, contentDescription = "Delete ${g.name}") }
                        }
                    }
                }
                if (inGroup.isEmpty()) Text("No places in this group yet.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                inGroup.forEach { p ->
                    val visits = summaries[p.id]?.count ?: 0
                    val ghostsHere = counts[p.id] ?: 0
                    ListLine(
                        PlacePresentation.categoryIcon(p.category), p.label,
                        PlacePresentation.categoryLabel(p.category) + " · " + (if (ghostsHere == 1) "1 ghost" else "$ghostsHere ghosts") +
                            " · " + (if (visits == 1L) "1 visit" else "$visits visits"),
                    ) { onOpenPlace(p.id) }
                }
            }
        }
    }

    deleting?.let { g ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete “${g.name}”?") },
            text = { Text("Only the group is deleted. Its places stay, without a group.") },
            confirmButton = { GhostTextButton("Delete", { vm.deleteGroup(g.id); deleting = null }, color = GhostTheme.colors.danger) },
            dismissButton = { GhostTextButton("Cancel", { deleting = null }) },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    }
}

/* ------------------------------------------------------------------------------------------------
 * Location history
 * --------------------------------------------------------------------------------------------- */

sealed interface HistoryEntry {
    val at: Instant
    data class Visit(val visit: LocationVisit, val place: SavedLocation) : HistoryEntry { override val at get() = visit.arrivedAt }
    data class GhostLeft(val ghost: MapGhost, val place: SavedLocation?) : HistoryEntry { override val at get() = Instant.fromEpochMilliseconds(ghost.createdAtMillis) }
}

class LocationHistoryViewModel(
    private val visits: VisitRepository,
    places: SavedLocationRepository,
    placements: PlacementRepository,
    objects: GhostObjectRepository,
    private val settingsRepository: SettingsRepository,
    private val locks: com.ghostnotes.shared.domain.special.CollectionLockService? = null,
) : ViewModel() {
    val settings: StateFlow<AppSettings> = settingsRepository.settings
    /** Newest day first; entries within a day newest first. */
    val days: StateFlow<List<Pair<LocalDate, List<HistoryEntry>>>?> = combine(visits.observeAll(1_000), places.observeAll(), mapGhosts(placements, objects, locks)) { vs, ps, gs ->
        val byId = ps.associateBy { it.id }
        val entries = vs.mapNotNull { v -> byId[v.locationId]?.let { HistoryEntry.Visit(v, it) } } +
            gs.map { g -> HistoryEntry.GhostLeft(g, MapQuery.placeAt(g.coordinate, ps)) }
        val zone = TimeZone.currentSystemDefault()
        entries.sortedByDescending { it.at }.groupBy { it.at.toLocalDateTime(zone).date }.toList()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun setRecordVisits(on: Boolean) = viewModelScope.launch { settingsRepository.update { it.copy(recordVisits = on) } }
    fun clearVisits() = viewModelScope.launch { visits.clearAll() }
}

@Composable
fun LocationHistoryScreen(
    onBack: () -> Unit,
    onOpenPlace: (String) -> Unit,
    onOpenObject: (GhostId) -> Unit,
    vm: LocationHistoryViewModel = koinViewModel(),
) {
    val days by vm.days.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    var confirmClear by remember { mutableStateOf(false) }

    DetailScreen(title = "Location history", onBack = onBack) {
        GhostCard {
            ToggleRow(
                "Remember visits to my places",
                "Noticed only while Ghost Notes is open with location on. Android and iOS stop location for apps in the background unless they hold a background-location permission, which Ghost Notes does not ask for. Stored on this device only.",
                settings.recordVisits, vm::setRecordVisits,
            )
            GhostTextButton("Clear visit history", { confirmClear = true }, color = GhostTheme.colors.warning)
        }
        val list = days ?: run { LoadingState("Loading…"); return@DetailScreen }
        if (list.isEmpty()) EmptyState(GhostIcons.History, "Nothing yet", "Ghosts you leave in the world and visits to your saved places will appear here, day by day.")
        list.forEach { (day, entries) ->
            SectionLabel("${day.day} ${day.month.name.lowercase().replaceFirstChar { it.uppercase() }.take(3)} ${day.year}")
            GhostCard {
                entries.forEach { e ->
                    when (e) {
                        is HistoryEntry.Visit -> VisitLine(e.visit, "Visited ${e.place.label}") { onOpenPlace(e.place.id) }
                        is HistoryEntry.GhostLeft -> ListLine(
                            Presentation.typeIcon(e.ghost.type), "Left “${e.ghost.title}”",
                            time(e.at) + " · " + (e.place?.label ?: Presentation.coordinate(e.ghost.coordinate)),
                        ) { onOpenObject(e.ghost.objectId) }
                    }
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear visit history?") },
            text = { Text("Every recorded visit is deleted from this device. Your places and ghosts stay. This cannot be undone.") },
            confirmButton = { GhostTextButton("Clear", { vm.clearVisits(); confirmClear = false }, color = GhostTheme.colors.danger) },
            dismissButton = { GhostTextButton("Cancel", { confirmClear = false }) },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    }
}

/* ------------------------------------------------------------------------------------------------
 * Collections
 * --------------------------------------------------------------------------------------------- */

class CollectionsViewModel(
    private val collections: CollectionRepository,
    /** Phase 7: password locks on collections. */
    private val locks: com.ghostnotes.shared.domain.special.CollectionLockService,
    /** Phase 9: opening locked collections with biometrics. */
    val biometrics: com.ghostnotes.shared.domain.security.ProtectedBiometrics? = null,
) : ViewModel() {
    private val _bio = MutableStateFlow<Set<String>>(emptySet())
    val biometricCollections: StateFlow<Set<String>> = _bio.asStateFlow()
    fun refreshBiometric(ids: Collection<String>) { _bio.value = ids.filterTo(HashSet()) { biometrics?.collectionEnabled(it) == true } }
    fun setBiometric(id: String, on: Boolean, all: Collection<String>) = viewModelScope.launch {
        val b = biometrics ?: return@launch
        val r = if (on) b.enableForCollection(id) else b.disableForCollection(id)
        refreshBiometric(all)
        if (r is AppResult.Err && r.error.message != "Cancelled") _error.value = r.error.message
        else if (r is AppResult.Ok) _notice.value = if (on) "${b.label} can open it too" else "${b.label} opening turned off"
    }
    val list: StateFlow<List<GhostCollection>?> = collections.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val open: StateFlow<Set<String>> = locks.session.openCollections
    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice.asStateFlow()
    fun lock(id: String, password: String, again: String, hint: String) = viewModelScope.launch {
        if (password != again) { _error.value = "The two passwords are not the same"; return@launch }
        val r = locks.lock(id, password, hint)
        report(r)
        if (r is AppResult.Ok) _notice.value = "Locked. Its ghosts are hidden until you unlock it."
    }
    fun closeNow(id: String) { locks.close(id); _notice.value = "Locked again" }
    fun removeLock(id: String, password: String) = viewModelScope.launch {
        val r = locks.removeLock(id, password)
        report(r)
        if (r is AppResult.Ok) _notice.value = "The lock was removed"
    }
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()
    private fun report(r: AppResult<*>) { _error.value = (r as? AppResult.Err)?.error?.message }
    fun create(name: String) = viewModelScope.launch { report(collections.create(name)) }
    fun rename(id: String, name: String) = viewModelScope.launch { report(collections.rename(id, name)) }
    fun describe(id: String, description: String) = viewModelScope.launch { report(collections.setDescription(id, description)) }
    fun delete(id: String) = viewModelScope.launch { report(collections.delete(id)) }
}

@Composable
fun CollectionsScreen(onBack: () -> Unit, onOpen: (String) -> Unit = {}, vm: CollectionsViewModel = koinViewModel()) {
    val list by vm.list.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    var name by remember { mutableStateOf("") }
    var renaming by remember { mutableStateOf<String?>(null) }
    var renameText by remember { mutableStateOf("") }
    var describeText by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf<GhostCollection?>(null) }
    val open by vm.open.collectAsStateWithLifecycle()
    val notice by vm.notice.collectAsStateWithLifecycle()
    var locking by remember { mutableStateOf<String?>(null) }
    var pw by remember { mutableStateOf("") }
    var pw2 by remember { mutableStateOf("") }
    var hint by remember { mutableStateOf("") }

    DetailScreen(title = "Collections", onBack = onBack) {
        Text(
            "A collection is a hand-picked set of ghosts; a ghost can be in many. Add ghosts from their details, or select several in the Library and choose Collection. The Map and the Library can filter by collection.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(name, { name = it.take(GhostCollection.NAME_MAX) }, label = { Text("New collection") }, singleLine = true, modifier = Modifier.weight(1f))
            GhostTextButton("Add", { if (name.isNotBlank()) { vm.create(name); name = "" } })
        }
        error?.let { Text(it, color = GhostTheme.colors.danger, style = MaterialTheme.typography.bodySmall) }
        notice?.let { Text(it, color = GhostTheme.colors.info, style = MaterialTheme.typography.bodySmall) }
        val l = list ?: run { LoadingState("Loading…"); return@DetailScreen }
        if (l.isEmpty()) EmptyState(GhostIcons.Collection, "No collections yet", "Make one above, then add ghosts to it from their details.")
        else GhostCard {
            l.forEach { c ->
                if (renaming == c.id) {
                    OutlinedTextField(renameText, { renameText = it.take(GhostCollection.NAME_MAX) }, singleLine = true, modifier = Modifier.fillMaxWidth(), label = { Text("Name") })
                    OutlinedTextField(describeText, { describeText = it.take(GhostCollection.DESCRIPTION_MAX) }, modifier = Modifier.fillMaxWidth(), label = { Text("Description") })
                    Row {
                        GhostTextButton("Cancel", { renaming = null })
                        GhostTextButton("Save", {
                            if (renameText != c.name) vm.rename(c.id, renameText)
                            if (describeText != c.description) vm.describe(c.id, describeText)
                            renaming = null
                        })
                    }
                } else {
                    val closed = c.isLocked && c.id !in open
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            ListLine(
                                if (c.isLocked) GhostIcons.Lock else GhostIcons.Collection, c.name,
                                if (closed) "Locked · its ghosts are hidden" else (if (c.memberCount == 1L) "1 ghost" else "${c.memberCount} ghosts") + (if (c.isLocked) " · unlocked" else "") + (if (c.description.isNotBlank()) " · " + c.description else ""),
                            ) { onOpen(c.id) }
                        }
                        // A closed locked collection is changed only after it is unlocked (open it to enter the password).
                        if (!closed) {
                            IconButton(onClick = { locking = if (locking == c.id) null else c.id; pw = ""; pw2 = ""; hint = "" }) { Icon(GhostIcons.Lock, contentDescription = if (c.isLocked) "Lock settings for ${c.name}" else "Lock ${c.name}") }
                            IconButton(onClick = { renaming = c.id; renameText = c.name; describeText = c.description }) { Icon(GhostIcons.Edit, contentDescription = "Rename ${c.name}") }
                            IconButton(onClick = { deleting = c }) { Icon(GhostIcons.Trash, contentDescription = "Delete ${c.name}") }
                        }
                    }
                    if (locking == c.id && !closed) {
                        val pwField: @Composable (String, (String) -> Unit, String, String) -> Unit = { v, set, label, tag ->
                            OutlinedTextField(
                                v, { set(it.take(200)) }, label = { Text(label) }, singleLine = true,
                                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth().then(Modifier.testTag(tag)),
                            )
                        }
                        if (!c.isLocked) {
                            Text("While locked, its ghosts are left out of the Library, search, the Map, AR and Memories, and the collection opens only with this password. It hides them; to encrypt a ghost's content, give that ghost its own password (Time & visibility).", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            pwField(pw, { pw = it }, "Collection password", "lock_pw")
                            pwField(pw2, { pw2 = it }, "Repeat the password", "lock_pw2")
                            OutlinedTextField(hint, { hint = it.take(80) }, label = { Text("Hint (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                            GhostTextButton("Lock collection", { vm.lock(c.id, pw, pw2, hint); locking = null })
                        } else {
                            Row {
                                GhostTextButton("Lock now", { vm.closeNow(c.id); locking = null })
                            }
                            vm.biometrics?.takeIf { it.available }?.let { b ->
                                val bio by vm.biometricCollections.collectAsStateWithLifecycle()
                                androidx.compose.runtime.LaunchedEffect(c.id) { vm.refreshBiometric(listOf(c.id)) }
                                com.ghostnotes.ui.designsystem.ToggleRow("Also open with ${b.label.lowercase()}", "The password still works", c.id in bio) { vm.setBiometric(c.id, it, listOf(c.id)) }
                            }
                            pwField(pw, { pw = it }, "Password to remove the lock", "lock_pw")
                            GhostTextButton("Remove lock", { vm.removeLock(c.id, pw); locking = null }, color = GhostTheme.colors.warning)
                        }
                    }
                }
            }
        }
    }

    deleting?.let { c ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete “${c.name}”?") },
            text = { Text("Only the collection is deleted. Its ghosts stay in your library.") },
            confirmButton = { GhostTextButton("Delete", { vm.delete(c.id); deleting = null }, color = GhostTheme.colors.danger) },
            dismissButton = { GhostTextButton("Cancel", { deleting = null }) },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    }
}
