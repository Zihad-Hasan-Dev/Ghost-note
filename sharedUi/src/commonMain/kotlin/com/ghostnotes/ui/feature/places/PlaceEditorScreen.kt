package com.ghostnotes.ui.feature.places

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.places.LocationCategory
import com.ghostnotes.shared.domain.places.LocationGroup
import com.ghostnotes.shared.domain.places.NewSavedLocation
import com.ghostnotes.shared.domain.places.SavedLocation
import com.ghostnotes.shared.domain.places.SavedLocationRepository
import com.ghostnotes.shared.domain.repository.SettingsRepository
import com.ghostnotes.shared.domain.settings.AppSettings
import com.ghostnotes.shared.domain.settings.DistanceFormatter
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.platform.LocationProvider
import com.ghostnotes.ui.common.Presentation
import com.ghostnotes.ui.designsystem.DetailScreen
import com.ghostnotes.ui.designsystem.GhostIcons
import com.ghostnotes.ui.designsystem.GhostTextButton
import com.ghostnotes.ui.designsystem.GhostTheme
import com.ghostnotes.ui.designsystem.LoadingState
import com.ghostnotes.ui.designsystem.PrimaryButton
import com.ghostnotes.ui.designsystem.SecondaryButton
import com.ghostnotes.ui.designsystem.SectionLabel
import com.ghostnotes.ui.feature.map.Chip
import com.ghostnotes.ui.feature.map.ChipRow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.seconds

/** The fields being edited. */
data class PlaceDraft(
    val id: String?,
    val label: String,
    val description: String,
    val category: LocationCategory,
    val groupId: String?,
    val coordinate: GeoCoordinate,
    val radiusM: Double,
)

class PlaceEditorViewModel(
    private val placeId: String,
    latitude: Double,
    longitude: Double,
    private val places: SavedLocationRepository,
    private val location: LocationProvider,
    settingsRepository: SettingsRepository,
) : ViewModel() {
    val settings: StateFlow<AppSettings> = settingsRepository.settings
    val groups: StateFlow<List<LocationGroup>> = places.observeGroups().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _draft = MutableStateFlow<PlaceDraft?>(null)
    val draft: StateFlow<PlaceDraft?> = _draft.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()
    private val _done = MutableStateFlow(false)
    val done: StateFlow<Boolean> = _done.asStateFlow()
    private var original: SavedLocation? = null

    init {
        viewModelScope.launch {
            if (placeId.isNotBlank()) {
                when (val r = places.get(placeId)) {
                    is AppResult.Ok -> {
                        original = r.value
                        val p = r.value
                        _draft.value = PlaceDraft(p.id, p.label, p.description, p.category, p.groupId, p.coordinate, p.radiusM)
                    }
                    is AppResult.Err -> { _error.value = r.error.message; _done.value = true }
                }
            } else {
                _draft.value = PlaceDraft(null, "", "", LocationCategory.OTHER, null, GeoCoordinate(latitude, longitude), SavedLocation.DEFAULT_RADIUS_M)
            }
        }
    }

    fun update(transform: (PlaceDraft) -> PlaceDraft) { _draft.value = _draft.value?.let(transform) }

    fun useMyLocation() = viewModelScope.launch {
        when (val r = location.currentFix(10.seconds)) {
            is AppResult.Ok -> update { it.copy(coordinate = r.value.coordinate) }
            is AppResult.Err -> _error.value = r.error.message
        }
    }

    fun createGroup(name: String) = viewModelScope.launch {
        when (val r = places.createGroup(name)) {
            is AppResult.Ok -> update { it.copy(groupId = r.value.id) }
            is AppResult.Err -> _error.value = r.error.message
        }
    }

    fun save() = viewModelScope.launch {
        val d = _draft.value ?: return@launch
        val r = original?.let { places.update(it.copy(label = d.label, description = d.description, category = d.category, groupId = d.groupId, coordinate = d.coordinate, radiusM = d.radiusM)) }
            ?: places.create(NewSavedLocation(d.label, d.description, d.category, d.groupId, d.coordinate, d.radiusM))
        when (r) {
            is AppResult.Ok -> _done.value = true
            is AppResult.Err -> _error.value = r.error.message
        }
    }

    fun delete() = viewModelScope.launch {
        val id = original?.id ?: return@launch
        when (val r = places.delete(id)) {
            is AppResult.Ok -> _done.value = true
            is AppResult.Err -> _error.value = r.error.message
        }
    }
}

/** Radius choices along the slider, in metres. */
private val radiusSteps = listOf(10.0, 15.0, 20.0, 30.0, 40.0, 50.0, 75.0, 100.0, 150.0, 200.0, 300.0, 500.0, 750.0, 1_000.0, 1_500.0, 2_000.0)

@Composable
fun PlaceEditorScreen(
    placeId: String,
    latitude: Double,
    longitude: Double,
    onDone: () -> Unit,
    vm: PlaceEditorViewModel = koinViewModel(key = "place-edit-$placeId-$latitude-$longitude") { parametersOf(placeId, latitude, longitude) },
) {
    val draft by vm.draft.collectAsStateWithLifecycle()
    val groups by vm.groups.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val done by vm.done.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    var newGroup by remember { mutableStateOf("") }
    var confirmDelete by remember { mutableStateOf(false) }
    LaunchedEffect(done) { if (done) onDone() }

    DetailScreen(
        title = if (placeId.isBlank()) "New place" else "Edit place",
        onBack = onDone,
        actions = { if (placeId.isNotBlank()) IconButton(onClick = { confirmDelete = true }) { Icon(GhostIcons.Trash, contentDescription = "Delete place") } },
    ) {
        val d = draft ?: run { LoadingState("Loading…"); return@DetailScreen }
        OutlinedTextField(d.label, { v -> vm.update { it.copy(label = v.take(SavedLocation.LABEL_MAX)) } }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(d.description, { v -> vm.update { it.copy(description = v.take(SavedLocation.DESCRIPTION_MAX)) } }, label = { Text("Description (optional)") }, minLines = 2, modifier = Modifier.fillMaxWidth())

        SectionLabel("Category")
        ChipRow {
            LocationCategory.entries.forEach { c ->
                Chip(PlacePresentation.categoryLabel(c), d.category == c, PlacePresentation.categoryIcon(c)) { vm.update { it.copy(category = c) } }
            }
        }

        SectionLabel("Group")
        ChipRow {
            Chip("No group", d.groupId == null) { vm.update { it.copy(groupId = null) } }
            groups.forEach { g -> Chip(g.name, d.groupId == g.id) { vm.update { it.copy(groupId = g.id) } } }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(newGroup, { newGroup = it.take(LocationGroup.NAME_MAX) }, label = { Text("New group") }, singleLine = true, modifier = Modifier.weight(1f))
            GhostTextButton("Add group", { if (newGroup.isNotBlank()) { vm.createGroup(newGroup); newGroup = "" } })
        }

        SectionLabel("Size")
        val idx = radiusSteps.indexOfFirst { it >= d.radiusM }.let { if (it < 0) radiusSteps.lastIndex else it }
        Text("Radius: " + DistanceFormatter.format(d.radiusM, settings.distanceUnit) + ". Ghosts within it belong to this place, and arriving inside it counts as a visit.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Slider(
            value = idx.toFloat(),
            onValueChange = { v -> vm.update { it.copy(radiusM = radiusSteps[v.roundToInt().coerceIn(0, radiusSteps.lastIndex)]) } },
            valueRange = 0f..radiusSteps.lastIndex.toFloat(),
            steps = radiusSteps.size - 2,
        )

        SectionLabel("Position")
        Text(Presentation.coordinate(d.coordinate), style = GhostTheme.text.mono)
        SecondaryButton("Use my current location", { vm.useMyLocation() })

        error?.let { Text(it, color = GhostTheme.colors.danger, style = MaterialTheme.typography.bodyMedium) }
        PrimaryButton("Save place", { vm.save() }, enabled = d.label.isNotBlank())
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete this place?") },
            text = { Text("The place and its visit history are deleted. Ghosts here are not touched: they keep their own positions.") },
            confirmButton = { GhostTextButton("Delete", { confirmDelete = false; vm.delete() }, color = GhostTheme.colors.danger) },
            dismissButton = { GhostTextButton("Cancel", { confirmDelete = false }) },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    }
}

