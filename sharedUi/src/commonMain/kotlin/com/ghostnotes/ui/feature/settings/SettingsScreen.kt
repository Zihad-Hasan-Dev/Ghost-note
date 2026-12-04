package com.ghostnotes.ui.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.repository.SettingsRepository
import com.ghostnotes.shared.domain.settings.AppSettings
import com.ghostnotes.shared.domain.settings.DistanceFormatter
import com.ghostnotes.shared.domain.settings.DistanceUnit
import com.ghostnotes.ui.designsystem.GhostCard
import com.ghostnotes.ui.designsystem.GhostDivider
import com.ghostnotes.ui.designsystem.GhostIcons
import com.ghostnotes.ui.designsystem.GhostTextButton
import com.ghostnotes.ui.designsystem.GhostTheme
import com.ghostnotes.ui.designsystem.NavigationRow
import com.ghostnotes.ui.designsystem.SectionLabel
import com.ghostnotes.ui.designsystem.SegmentedChoice
import com.ghostnotes.ui.designsystem.ToggleRow
import com.ghostnotes.ui.designsystem.TopLevelScreen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel

class SettingsViewModel(private val repo: SettingsRepository) : ViewModel() {
    val settings: StateFlow<AppSettings> = repo.settings
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    fun update(transform: (AppSettings) -> AppSettings) = viewModelScope.launch {
        val r = repo.update(transform)
        _error.value = (r as? AppResult.Err)?.error?.message
    }

    fun reset() = viewModelScope.launch {
        val r = repo.resetToDefaults()
        _error.value = (r as? AppResult.Err)?.error?.message
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    onPermissions: () -> Unit,
    onDiagnostics: () -> Unit,
    onAbout: () -> Unit,
    onOfflineMaps: () -> Unit = {},
    onPlaces: () -> Unit = {},
    onHistory: () -> Unit = {},
    onReminders: () -> Unit = {},
    onMemories: () -> Unit = {},
    onSecurity: () -> Unit = {},
    onBackup: () -> Unit = {},
    onStorage: () -> Unit = {},
    onIntegrity: () -> Unit = {},
    onRecovery: () -> Unit = {},
    onPrivacy: () -> Unit = {},
    vm: SettingsViewModel = koinViewModel(),
) {
    val s by vm.settings.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    var confirmReset by remember { mutableStateOf(false) }

    TopLevelScreen(title = "Settings", subtitle = "Stored on this device only") {
        SectionLabel("Discovery")
        GhostCard {
            Text("Distance units", style = MaterialTheme.typography.bodyLarge)
            SegmentedChoice(
                options = DistanceUnit.entries,
                selected = s.distanceUnit,
                label = { if (it == DistanceUnit.METRIC) "Metric" else "Imperial" },
                onSelect = { unit -> vm.update { it.copy(distanceUnit = unit) } },
            )
            GhostDivider()
            Text("Nearby search radius", style = MaterialTheme.typography.bodyLarge)
            Text("How far Explore looks for your ghosts.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(GhostTheme.spacing.sm)) {
                AppSettings.DISCOVERY_RADIUS_OPTIONS.forEach { r ->
                    FilterChip(
                        selected = s.discoveryRadiusM == r,
                        onClick = { vm.update { it.copy(discoveryRadiusM = r) } },
                        label = { Text(DistanceFormatter.format(r.toDouble(), s.distanceUnit)) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f),
                            selectedLabelColor = MaterialTheme.colorScheme.primary,
                        ),
                    )
                }
            }
            GhostDivider()
            ToggleRow(
                "Tag new notes with location",
                "Turns on the location tag by default when you create a quick note",
                s.attachLocationByDefault,
            ) { v -> vm.update { it.copy(attachLocationByDefault = v) } }
        }

        SectionLabel("Experience")
        GhostCard {
            // Phase 10: say why motion stopped when the system's battery saver is on.
            val power = org.koin.compose.koinInject<com.ghostnotes.shared.core.PowerMonitor>()
            val saving by power.powerSaving.collectAsStateWithLifecycle()
            if (saving) com.ghostnotes.ui.designsystem.StatusPill("Battery saver on · motion paused", com.ghostnotes.ui.designsystem.Tone.INFO)
            ToggleRow("Reduce motion", "Stops the drifting background glow and other decorative animation. Battery saver does the same while it is on", s.reduceMotion) { v ->
                vm.update { it.copy(reduceMotion = v) }
            }
        }

        SectionLabel("Augmented reality")
        GhostCard {
            ToggleRow("Show detected surfaces", "Draws a faint grid on the floors, tables and walls AR has found", s.arShowPlanes) { v ->
                vm.update { it.copy(arShowPlanes = v) }
            }
            GhostDivider()
            ToggleRow("Floating labels", "Titles and distances over the ghosts in the AR view", s.arShowLabels) { v -> vm.update { it.copy(arShowLabels = v) } }
            ToggleRow("Radar", "Nearby ghosts around you in the AR view, ahead at the top", s.arShowRadar) { v -> vm.update { it.copy(arShowRadar = v) } }
            ToggleRow("Direction hints", "Approximate markers (GPS and compass) for ghosts whose exact spot is not known yet", s.arShowApproximate) { v -> vm.update { it.copy(arShowApproximate = v) } }
            ToggleRow("AR animations", "Gentle hover, entrances and moving audio waveforms. Also off with “Reduce motion” and in battery saver", s.arAnimations) { v -> vm.update { it.copy(arAnimations = v) } }
            ToggleRow("Hide behind real objects", com.ghostnotes.ui.feature.ar.OCCLUSION_HELP, s.arOcclusion) { v -> vm.update { it.copy(arOcclusion = v) } }
            ToggleRow("Show tracking points", "Draws the points AR is following. Few points means tracking is weak here", s.arShowFeaturePoints) { v ->
                vm.update { it.copy(arShowFeaturePoints = v) }
            }
        }

        SectionLabel("Map")
        GhostCard {
            ToggleRow(
                "Download street map tiles",
                "From OpenFreeMap, only while this is on. The tile server sees which map areas you look at, never your ghosts, places or visits",
                s.mapOnlineTiles,
            ) { v -> vm.update { it.copy(mapOnlineTiles = v, mapTilesDecided = true) } }
            GhostDivider()
            NavigationRow(GhostIcons.Download, "Offline maps", "Downloaded areas and map storage", onOfflineMaps)
            GhostDivider()
            NavigationRow(GhostIcons.Pin, "Places", "Your saved places and groups", onPlaces)
            GhostDivider()
            ToggleRow(
                "Remember visits to my places",
                "Only while Ghost Notes is open with location on. Never in the background, never uploaded",
                s.recordVisits,
            ) { v -> vm.update { it.copy(recordVisits = v) } }
            NavigationRow(GhostIcons.History, "Location history", "Visits and the ghosts you left, by day", onHistory)
        }

        SectionLabel("Time & memories")
        GhostCard {
            NavigationRow(GhostIcons.Sparkle, "Memories", "Time capsules, special dates, planned visits and reminders", onMemories)
            GhostDivider()
            NavigationRow(GhostIcons.Bell, "Reminders & background", "Notifications, and what Android and iOS allow when the app is closed", onReminders)
        }

        SectionLabel("Security & data")
        GhostCard {
            NavigationRow(GhostIcons.Lock, "Security", "App lock, biometrics, privacy screen, protected content", onSecurity)
            GhostDivider()
            NavigationRow(GhostIcons.Archive, "Backup & restore", "Local backups, export and import", onBackup)
            GhostDivider()
            NavigationRow(GhostIcons.Folder, "Storage", "What uses space; trash, duplicates, cache", onStorage)
            GhostDivider()
            NavigationRow(GhostIcons.Pulse, "Data health", "Check every file and the database; repair", onIntegrity)
            GhostDivider()
            NavigationRow(GhostIcons.Edit, "Unsaved work", "Automatic saving and work kept after a crash", onRecovery)
            GhostDivider()
            NavigationRow(GhostIcons.Shield, "Privacy & data", "What is kept, network use, history, delete everything", onPrivacy)
        }

        SectionLabel("Privacy & system")
        GhostCard {
            NavigationRow(GhostIcons.Shield, "Permissions", "Camera, location and microphone access", onPermissions)
            GhostDivider()
            NavigationRow(GhostIcons.Pulse, "Diagnostics", "Database, storage, AR support and logs", onDiagnostics)
            GhostDivider()
            NavigationRow(GhostIcons.Info, "About Ghost Notes", "Version, privacy and data", onAbout)
        }

        GhostTextButton("Reset settings to defaults", onClick = { confirmReset = true }, color = GhostTheme.colors.danger)
        error?.let { Text(it, color = GhostTheme.colors.danger, style = MaterialTheme.typography.bodySmall) }
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("Reset settings?") },
            text = { Text("Only preferences are reset. Your ghosts and media are not touched.") },
            confirmButton = { GhostTextButton("Reset", onClick = { confirmReset = false; vm.reset() }) },
            dismissButton = { GhostTextButton("Cancel", onClick = { confirmReset = false }) },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    }
}
