package com.ghostnotes.ui.feature.map

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.map.MapTileService
import com.ghostnotes.shared.domain.map.MapTileStore
import com.ghostnotes.shared.domain.map.NetworkHealth
import com.ghostnotes.shared.domain.map.OfflineRegion
import com.ghostnotes.shared.domain.map.OfflineRegionManager
import com.ghostnotes.shared.domain.map.PlaceNameIndex
import com.ghostnotes.shared.domain.map.RegionProgress
import com.ghostnotes.shared.domain.map.RegionStatus
import com.ghostnotes.shared.domain.map.TileStorageUsage
import com.ghostnotes.shared.domain.repository.SettingsRepository
import com.ghostnotes.shared.domain.settings.AppSettings
import com.ghostnotes.ui.common.Presentation
import com.ghostnotes.ui.designsystem.CardTitle
import com.ghostnotes.ui.designsystem.DetailScreen
import com.ghostnotes.ui.designsystem.EmptyState
import com.ghostnotes.ui.designsystem.GhostCard
import com.ghostnotes.ui.designsystem.GhostIcons
import com.ghostnotes.ui.designsystem.GhostTextButton
import com.ghostnotes.ui.designsystem.GhostTheme
import com.ghostnotes.ui.designsystem.InfoRow
import com.ghostnotes.ui.designsystem.SectionLabel
import com.ghostnotes.ui.designsystem.StatusPill
import com.ghostnotes.ui.designsystem.ToggleRow
import com.ghostnotes.ui.designsystem.Tone
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel

class OfflineMapsViewModel(
    private val regions: OfflineRegionManager,
    private val store: MapTileStore,
    private val names: PlaceNameIndex,
    tiles: MapTileService,
    private val settingsRepository: SettingsRepository,
) : ViewModel() {
    val settings: StateFlow<AppSettings> = settingsRepository.settings
    val network: StateFlow<NetworkHealth> = tiles.network
    val list: StateFlow<List<OfflineRegion>?> = regions.observeRegions().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val progress: StateFlow<Map<String, RegionProgress>> = regions.progress
    private val _usage = MutableStateFlow<Pair<TileStorageUsage, Long>?>(null)
    val usage: StateFlow<Pair<TileStorageUsage, Long>?> = _usage.asStateFlow()
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    fun refreshUsage() = viewModelScope.launch {
        _usage.value = runCatching { store.usage() to names.count() }.getOrNull()
    }

    fun setOnline(on: Boolean) = viewModelScope.launch { settingsRepository.update { it.copy(mapOnlineTiles = on, mapTilesDecided = true) } }
    fun resume(id: String) = viewModelScope.launch { (regions.resume(id) as? AppResult.Err)?.let { _message.value = it.error.message } }
    fun pause(id: String) = regions.cancel(id)
    fun delete(id: String) = viewModelScope.launch {
        regions.delete(id)
        refreshUsage()
    }
    fun clearCache() = viewModelScope.launch {
        val n = runCatching { store.clearUnpinned() }.getOrDefault(0)
        _message.value = "Removed $n cached tiles. Downloaded areas were kept."
        refreshUsage()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OfflineMapsScreen(onBack: () -> Unit, onShowArea: (OfflineRegion) -> Unit, vm: OfflineMapsViewModel = koinViewModel()) {
    val list by vm.list.collectAsStateWithLifecycle()
    val progress by vm.progress.collectAsStateWithLifecycle()
    val usage by vm.usage.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val network by vm.network.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    var deleting by remember { mutableStateOf<OfflineRegion?>(null) }
    LaunchedEffect(list, progress.values.count { it.running }) { vm.refreshUsage() }

    DetailScreen(title = "Offline maps", onBack = onBack) {
        GhostCard {
            ToggleRow(
                "Download street map tiles",
                "From OpenFreeMap, only while this is on. Without it, only map tiles already on this device are shown." +
                    if (network == NetworkHealth.OFFLINE) " No connection right now." else "",
                settings.mapOnlineTiles, vm::setOnline,
            )
            Text(
                "To keep an area for offline use, open the Map, move to it and tap “Download this area”. OpenFreeMap allows each download up to 3,000 tiles and 50 MB; save a big region as several areas. " +
                    "Every tile you have looked at is also kept (up to ${MapTileService.CACHE_LIMIT_BYTES / (1024 * 1024)} MB), but the cache can be trimmed; downloaded areas never are.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        SectionLabel("Storage")
        GhostCard {
            val u = usage?.first
            InfoRow("Map tiles on this device", if (u == null) "—" else "${u.tiles} · ${Presentation.bytes(u.bytes)}")
            InfoRow("In downloaded areas", if (u == null) "—" else "${u.pinnedTiles} · ${Presentation.bytes(u.pinnedBytes)}")
            InfoRow("Names for offline search", usage?.second?.toString() ?: "—")
            GhostTextButton("Clear cached tiles (keep downloaded areas)", vm::clearCache, color = GhostTheme.colors.warning)
            message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = GhostTheme.colors.info) }
        }

        SectionLabel("Downloaded areas")
        val l = list
        if (l != null && l.isEmpty()) EmptyState(GhostIcons.Download, "No areas downloaded", "Areas you download appear here with their size and status.")
        l?.forEach { r ->
            val p = progress[r.id]
            val running = p?.running == true
            GhostCard {
                val (label, tone) = when {
                    running -> "Downloading" to Tone.INFO
                    r.status == RegionStatus.COMPLETE -> "Ready offline" to Tone.POSITIVE
                    r.status == RegionStatus.FAILED -> "Stopped" to Tone.NEGATIVE
                    else -> "Paused" to Tone.WARNING
                }
                CardTitle(GhostIcons.Map, r.name) { StatusPill(label, tone) }
                val done = p?.done ?: r.downloadedCount
                val bytes = p?.bytes ?: r.bytes
                if (running || r.status != RegionStatus.COMPLETE) {
                    LinearProgressIndicator(progress = { if (r.tileCount == 0) 0f else done.toFloat() / r.tileCount }, modifier = Modifier.fillMaxWidth())
                }
                InfoRow("Tiles", "$done of ${r.tileCount}")
                InfoRow("Size", Presentation.bytes(bytes))
                InfoRow("Zoom levels", "${r.minZoom}–${r.maxZoom}")
                InfoRow("Saved", Presentation.dateTime(r.createdAt))
                r.message?.takeIf { !running }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = GhostTheme.colors.warning) }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    MapAction("Show on map", GhostIcons.Pin, { onShowArea(r) })
                    if (running) MapAction("Pause", GhostIcons.Pause, { vm.pause(r.id) })
                    else if (r.status != RegionStatus.COMPLETE && r.status != RegionStatus.FAILED) MapAction("Resume", GhostIcons.Play, { vm.resume(r.id) })
                    MapAction("Delete", GhostIcons.Trash, { deleting = r })
                }
            }
        }
    }

    deleting?.let { r ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete “${r.name}”?") },
            text = { Text("The area is removed from your offline maps. Its tiles become ordinary cache and may be cleared later; nothing else is affected.") },
            confirmButton = { GhostTextButton("Delete", { vm.delete(r.id); deleting = null }, color = GhostTheme.colors.danger) },
            dismissButton = { GhostTextButton("Cancel", { deleting = null }) },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    }
}
