package com.ghostnotes.ui.feature.data

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.data.drafts.DraftRecoveryStore
import com.ghostnotes.shared.data.drafts.RecoveredDraft
import com.ghostnotes.shared.data.maintenance.CheckProgress
import com.ghostnotes.shared.data.maintenance.DataEraser
import com.ghostnotes.shared.data.maintenance.Housekeeping
import com.ghostnotes.shared.data.maintenance.IntegrityReport
import com.ghostnotes.shared.data.maintenance.IntegrityService
import com.ghostnotes.shared.data.maintenance.NetworkLog
import com.ghostnotes.shared.data.maintenance.StorageBreakdown
import com.ghostnotes.shared.data.maintenance.StorageDashboard
import com.ghostnotes.shared.domain.library.DuplicateCleanup
import com.ghostnotes.shared.domain.library.DuplicateFinder
import com.ghostnotes.shared.domain.library.DuplicateKind
import com.ghostnotes.shared.domain.library.KeepRule
import com.ghostnotes.shared.domain.library.LibraryIndex
import com.ghostnotes.shared.domain.library.LibraryRepository
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.MediaIntegrity
import com.ghostnotes.shared.domain.model.MediaKind
import com.ghostnotes.shared.domain.repository.DatabaseInfo
import com.ghostnotes.shared.domain.repository.GhostComposer
import com.ghostnotes.shared.domain.repository.SettingsRepository
import com.ghostnotes.shared.domain.settings.AppSettings
import com.ghostnotes.shared.domain.special.ProtectionService
import com.ghostnotes.shared.domain.special.VaultSession
import com.ghostnotes.ui.common.Presentation
import com.ghostnotes.ui.designsystem.CardTitle
import com.ghostnotes.ui.designsystem.DetailScreen
import com.ghostnotes.ui.designsystem.EmptyState
import com.ghostnotes.ui.designsystem.GhostCard
import com.ghostnotes.ui.designsystem.GhostDivider
import com.ghostnotes.ui.designsystem.GhostIcons
import com.ghostnotes.ui.designsystem.GhostTextButton
import com.ghostnotes.ui.designsystem.GhostTheme
import com.ghostnotes.ui.designsystem.InfoRow
import com.ghostnotes.ui.designsystem.LoadingState
import com.ghostnotes.ui.designsystem.NavigationRow
import com.ghostnotes.ui.designsystem.PrimaryButton
import com.ghostnotes.ui.designsystem.SecondaryButton
import com.ghostnotes.ui.designsystem.SectionLabel
import com.ghostnotes.ui.designsystem.StatusPill
import com.ghostnotes.ui.designsystem.ToggleRow
import com.ghostnotes.ui.designsystem.Tone
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel
import kotlin.time.Instant

private fun AppResult<*>.line(ok: String): Pair<String, Boolean> = when (this) { is AppResult.Ok -> ok to false; is AppResult.Err -> error.message to true }

@Composable
private fun MessageText(message: Pair<String, Boolean>?) {
    message?.let { (t, err) -> Text(t, color = if (err) GhostTheme.colors.danger else GhostTheme.colors.info, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("data_message")) }
}

/* ------------------------------------------------------------------------------------------------
 * Storage dashboard
 * --------------------------------------------------------------------------------------------- */

class StorageViewModel(
    private val dashboard: StorageDashboard,
    private val library: LibraryRepository,
    private val integrity: IntegrityService,
    private val vault: VaultSession,
    placements: com.ghostnotes.shared.domain.repository.PlacementRepository,
    places: com.ghostnotes.shared.domain.places.SavedLocationRepository,
) : ViewModel() {
    private val _data = MutableStateFlow<StorageBreakdown?>(null)
    val data: StateFlow<StorageBreakdown?> = _data.asStateFlow()
    private val _message = MutableStateFlow<Pair<String, Boolean>?>(null)
    val message: StateFlow<Pair<String, Boolean>?> = _message.asStateFlow()
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    /** Duplicate groups for the cleanup card (same data the Duplicates screen uses). */
    val duplicates = combine(library.observeAllObjects(), placements.observeAll(), library.observeMediaFacts(), library.observeDismissedDuplicates(), places.observeAll()) { objs, ps, facts, dismissed, pl ->
        DuplicateFinder.find(LibraryIndex.build(objs, ps, emptyMap(), emptyMap(), emptyMap(), emptyMap(), facts, pl), facts, dismissed)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun refresh() = viewModelScope.launch { when (val r = dashboard.measure()) { is AppResult.Ok -> _data.value = r.value; is AppResult.Err -> _message.value = r.error.message to true } }

    private fun act(block: suspend () -> Pair<String, Boolean>) = viewModelScope.launch {
        _busy.value = true
        _message.value = block()
        _busy.value = false
        refresh()
    }

    fun emptyTrash() = act { library.emptyTrash().let { r -> r.line("Deleted ${(r as? AppResult.Ok)?.value ?: 0} ghost(s) for good") } }
    fun clearCache() = act { dashboard.clearCache(vault).let { r -> r.line("Freed ${Presentation.bytes((r as? AppResult.Ok)?.value)}") } }
    fun compact() = act { integrity.compactDatabase().let { r -> r.line("Database compacted (${Presentation.bytes((r as? AppResult.Ok)?.value)} freed)") } }
    fun removeUnused() = act { integrity.removeUnusedFiles().let { r -> r.line("Removed ${(r as? AppResult.Ok)?.value ?: 0} unused file(s)") } }

    fun cleanDuplicates(rule: KeepRule, permanently: Boolean) = act {
        val plan = DuplicateCleanup.plan(duplicates.value, rule)
        if (plan.remove.isEmpty()) return@act "Nothing to clean up" to false
        val r = if (permanently) library.deletePermanently(plan.remove) else library.moveToTrash(plan.remove)
        r.line(
            if (permanently) "Deleted ${plan.remove.size} duplicate(s) for good, freeing about ${Presentation.bytes(plan.reclaimBytes)}"
            else "Moved ${plan.remove.size} duplicate(s) to the trash (${Presentation.bytes(plan.reclaimBytes)} once the trash is emptied)",
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StorageScreen(onBack: () -> Unit, onBackups: () -> Unit, onOfflineMaps: () -> Unit, onDuplicates: () -> Unit, onOpenObject: (GhostId) -> Unit, vm: StorageViewModel = koinViewModel()) {
    val data by vm.data.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val dups by vm.duplicates.collectAsStateWithLifecycle()
    var rule by remember { mutableStateOf(KeepRule.OLDEST) }
    var confirmEmpty by remember { mutableStateOf(false) }
    var confirmDupDelete by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { vm.refresh() }

    DetailScreen(title = "Storage", onBack = onBack, actions = { GhostTextButton("Refresh", { vm.refresh() }) }) {
        MessageText(message)
        val d = data ?: run { LoadingState("Measuring…"); return@DetailScreen }
        GhostCard {
            CardTitle(GhostIcons.Archive, "Ghost Notes uses ${Presentation.bytes(d.totalBytes)}") {}
            val parts = listOf(
                "Your files" to d.mediaBytes, "Backups" to d.backupBytes, "Map tiles" to d.mapBytes,
                "Database" to d.databaseBytes, "Unsaved work" to d.draftBytes, "Logs" to d.logBytes, "Temporary" to d.cacheBytes,
            )
            val colors = listOf(GhostTheme.colors.glowMoss, MaterialTheme.colorScheme.primary, GhostTheme.colors.glowSlate, GhostTheme.colors.info, GhostTheme.colors.warning, MaterialTheme.colorScheme.outline, MaterialTheme.colorScheme.outlineVariant)
            val total = d.totalBytes.coerceAtLeast(1)
            Row(Modifier.fillMaxWidth().height(10.dp).clip(MaterialTheme.shapes.small)) {
                parts.forEachIndexed { i, (_, b) -> if (b > 0) Box(Modifier.weight(b.toFloat() / total).fillMaxHeight().background(colors[i])) }
            }
            parts.forEachIndexed { i, (label, b) ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.height(10.dp).fillMaxWidth(0.03f).background(colors[i]))
                    Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Text(Presentation.bytes(b), style = GhostTheme.text.mono)
                }
            }
            InfoRow("Free on this device", Presentation.bytes(d.freeBytes))
        }

        SectionLabel("Your files")
        GhostCard {
            if (d.mediaByKind.isEmpty()) Text("No photos, recordings, drawings or models yet. Text notes live in the database.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            MediaKind.entries.forEach { k -> d.mediaByKind[k]?.let { (n, b) -> InfoRow(kindLabel(k) + " · $n", Presentation.bytes(b)) } }
            if (d.ownedBytes > 0) InfoRow("Owned by trails and the 3D library", Presentation.bytes(d.ownedBytes))
            if (d.mediaByType.isNotEmpty()) {
                GhostDivider()
                Text("By kind of ghost", style = MaterialTheme.typography.bodyMedium)
            }
            d.mediaByType.entries.sortedByDescending { it.value }.forEach { (t, b) -> InfoRow(Presentation.typeLabel(t), Presentation.bytes(b)) }
        }

        if (d.largest.isNotEmpty()) {
            SectionLabel("Largest ghosts")
            GhostCard {
                d.largest.forEach { g ->
                    NavigationRow(GhostIcons.Ghost, g.title, Presentation.typeLabel(g.type) + " · " + Presentation.bytes(g.bytes) + if (g.trashed) " · in the trash" else "") { onOpenObject(GhostId(g.id)) }
                }
            }
        }

        SectionLabel("Free up space")
        GhostCard {
            InfoRow("Trash", "${d.trashCount} · ${Presentation.bytes(d.trashBytes)}")
            SecondaryButton("Empty the trash", { confirmEmpty = true }, enabled = !busy && d.trashCount > 0)
            GhostDivider()
            val plan = DuplicateCleanup.plan(dups, rule)
            Text("Exact duplicates: ${plan.remove.size} extra cop${if (plan.remove.size == 1) "y" else "ies"} in ${plan.groups} group(s) · ${Presentation.bytes(plan.reclaimBytes)}", style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                KeepRule.entries.forEach { k -> FilterChip(selected = rule == k, onClick = { rule = k }, label = { Text(when (k) { KeepRule.OLDEST -> "Keep oldest"; KeepRule.NEWEST -> "Keep newest"; KeepRule.MOST_ORGANISED -> "Keep most organised" }) }) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryButton("Move extra copies to trash", { vm.cleanDuplicates(rule, false) }, enabled = !busy && plan.remove.isNotEmpty())
                GhostTextButton("Delete for good", { confirmDupDelete = true }, color = GhostTheme.colors.danger)
            }
            GhostTextButton("Review all duplicates", onDuplicates)
            GhostDivider()
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryButton("Clear temporary files", vm::clearCache, enabled = !busy)
                SecondaryButton("Compact database", vm::compact, enabled = !busy)
            }
            SecondaryButton("Remove unused files", vm::removeUnused, enabled = !busy)
            NavigationRow(GhostIcons.Archive, "Backups", "${d.backupCount} · ${Presentation.bytes(d.backupBytes)}", onBackups)
            NavigationRow(GhostIcons.Download, "Offline maps", Presentation.bytes(d.mapBytes), onOfflineMaps)
        }
    }

    if (confirmEmpty) ConfirmDialog("Empty the trash?", "${d0(data)} ghost(s) and their files are deleted for good. This cannot be undone (backups made earlier still contain them).", "Delete for good", { vm.emptyTrash() }) { confirmEmpty = false }
    if (confirmDupDelete) ConfirmDialog("Delete duplicates for good?", "The extra copies (not the ones kept) are deleted without going through the trash. This cannot be undone.", "Delete", { vm.cleanDuplicates(rule, true) }) { confirmDupDelete = false }
}

private fun d0(d: StorageBreakdown?) = d?.trashCount ?: 0

@Composable
fun ConfirmDialog(title: String, text: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = { GhostTextButton(confirm, { onConfirm(); onDismiss() }, color = GhostTheme.colors.danger) },
        dismissButton = { GhostTextButton("Cancel", onDismiss) },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    )
}

fun kindLabel(k: MediaKind): String = when (k) {
    MediaKind.IMAGE -> "Photos and images"
    MediaKind.AUDIO -> "Recordings"
    MediaKind.DRAWING -> "Drawings"
    MediaKind.MODEL_3D -> "3D models"
    MediaKind.THUMBNAIL -> "Thumbnails"
    MediaKind.DOCUMENT -> "Drawing documents"
    MediaKind.RENDER -> "Rendered previews"
    MediaKind.REFERENCE_IMAGE -> "AR reference images"
    MediaKind.SPATIAL_MAP -> "AR spatial maps"
    MediaKind.OTHER -> "Other"
}

/* ------------------------------------------------------------------------------------------------
 * Data health: media integrity and database recovery
 * --------------------------------------------------------------------------------------------- */

class IntegrityViewModel(private val service: IntegrityService) : ViewModel() {
    val report: StateFlow<IntegrityReport?> = service.lastReport
    val progress: StateFlow<CheckProgress?> = service.progress
    private val _message = MutableStateFlow<Pair<String, Boolean>?>(null)
    val message: StateFlow<Pair<String, Boolean>?> = _message.asStateFlow()
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private fun act(block: suspend () -> Pair<String, Boolean>?) = viewModelScope.launch {
        _busy.value = true
        block()?.let { _message.value = it }
        _busy.value = false
    }

    fun check() = act { (service.verify() as? AppResult.Err)?.let { it.error.message to true } }
    fun repair() = act {
        val problems = report.value?.problems?.filter { it.repairable }.orEmpty()
        val r = service.repair(problems)
        service.verify()
        r.line("Put back ${(r as? AppResult.Ok)?.value ?: 0} file(s) from backups")
    }
    fun removeUnused() = act { service.removeUnusedFiles().let { r -> service.verify(); r.line("Removed ${(r as? AppResult.Ok)?.value ?: 0} unused file(s)") } }
    fun salvage() = act {
        val r = service.salvage()
        service.verify()
        r.line("The database was rebuilt from what could be read (${(r as? AppResult.Ok)?.value?.second ?: 0} row(s) lost). A backup was made first.")
    }
}

@Composable
fun IntegrityScreen(onBack: () -> Unit, onBackups: () -> Unit, onOpenObject: (GhostId) -> Unit, vm: IntegrityViewModel = koinViewModel()) {
    val report by vm.report.collectAsStateWithLifecycle()
    val progress by vm.progress.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    var confirmSalvage by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (vm.report.value == null) vm.check() }

    DetailScreen(title = "Data health", onBack = onBack) {
        Text("Reads every file and compares it with the checksum saved when it was made, and runs SQLite's full integrity check on the database.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        MessageText(message)
        progress?.let { p -> Text("Checking files (${p.done} of ${p.total})", style = MaterialTheme.typography.bodySmall); LinearProgressIndicator(progress = { if (p.total == 0) 0f else p.done.toFloat() / p.total }, modifier = Modifier.fillMaxWidth()) }
        PrimaryButton("Check now", vm::check, Modifier.fillMaxWidth(), enabled = !busy, loading = busy && progress != null)
        val r = report ?: return@DetailScreen
        GhostCard {
            CardTitle(GhostIcons.Pulse, "Files") {
                StatusPill(
                    when { r.problems.isNotEmpty() -> "${r.problems.size} problem(s)"; r.checkedFiles == 0 -> "No files yet"; else -> "All ${r.checkedFiles} intact" },
                    if (r.problems.isEmpty()) Tone.POSITIVE else Tone.NEGATIVE,
                )
            }
            InfoRow("Checked", "${r.checkedFiles} · ${Presentation.dateTime(Instant.fromEpochMilliseconds(r.checkedAtMs))}")
            r.problems.forEach { p ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(p.ownerLabel, style = MaterialTheme.typography.bodyLarge)
                        Text(kindLabel(p.kind) + " · " + when (p.status) { MediaIntegrity.MISSING -> "missing"; MediaIntegrity.SIZE_MISMATCH -> "wrong size"; MediaIntegrity.CHECKSUM_MISMATCH -> "changed or damaged"; MediaIntegrity.OK -> "ok" } + if (p.repairable) " · a backup has it" else " · no backup has it", style = MaterialTheme.typography.labelSmall, color = GhostTheme.colors.textTertiary)
                    }
                    p.objectId?.let { id -> GhostTextButton("Open", { onOpenObject(GhostId(id)) }) }
                }
            }
            if (r.problems.any { it.repairable }) PrimaryButton("Put back ${r.problems.count { it.repairable }} file(s) from backups", vm::repair, Modifier.fillMaxWidth(), enabled = !busy)
            if (r.problems.any { !it.repairable }) Text("Files no backup kept cannot be repaired; their ghosts open with what is left. Back up regularly so this can be fixed next time.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (r.orphanFiles > 0) {
                GhostDivider()
                Text("${r.orphanFiles} file(s) (${Presentation.bytes(r.orphanBytes)}) belong to nothing, left by interrupted saves.", style = MaterialTheme.typography.bodySmall)
                SecondaryButton("Remove unused files", vm::removeUnused, enabled = !busy)
            }
        }
        GhostCard {
            CardTitle(GhostIcons.Library, "Database") { StatusPill(if (r.databaseOk) "Healthy" else "Damaged", if (r.databaseOk) Tone.POSITIVE else Tone.NEGATIVE) }
            InfoRow("Integrity check", r.databaseCheck, mono = true)
            InfoRow("Links between records", if (r.foreignKeyProblems.isEmpty()) "ok" else r.foreignKeyProblems.joinToString("; "), mono = true)
            if (!r.databaseOk) {
                Text("Restore a backup (best), or rebuild the database from what can still be read.", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SecondaryButton("Restore a backup", onBackups)
                    SecondaryButton("Rebuild", { confirmSalvage = true }, enabled = !busy)
                }
            } else {
                GhostTextButton("Rebuild anyway", { confirmSalvage = true })
            }
        }
    }
    if (confirmSalvage) ConfirmDialog("Rebuild the database?", "Every readable record is copied into a fresh database, which then replaces this one. A backup is made first. Records that cannot be read are lost.", "Rebuild", vm::salvage) { confirmSalvage = false }
}

/* ------------------------------------------------------------------------------------------------
 * Unsaved work (automatic saving)
 * --------------------------------------------------------------------------------------------- */

class RecoveryViewModel(
    private val drafts: DraftRecoveryStore,
    private val composer: GhostComposer,
    private val protection: ProtectionService,
    private val settingsRepo: SettingsRepository,
) : ViewModel() {
    val items: StateFlow<List<RecoveredDraft>> = drafts.recoverable
    val settings: StateFlow<AppSettings> = settingsRepo.settings
    private val _message = MutableStateFlow<Pair<String, Boolean>?>(null)
    val message: StateFlow<Pair<String, Boolean>?> = _message.asStateFlow()
    private val _opened = MutableStateFlow<GhostId?>(null)
    /** The ghost a recovered draft was saved into, to open it. */
    val opened: StateFlow<GhostId?> = _opened.asStateFlow()

    init { refresh() }
    fun refresh() = viewModelScope.launch { drafts.refresh() }

    fun save(d: RecoveredDraft) = viewModelScope.launch {
        val loaded = drafts.load(d.sessionId)
        val (id, draft) = when (loaded) { is AppResult.Err -> { _message.value = loaded.error.message to true; return@launch }; is AppResult.Ok -> loaded.value }
        val r = when {
            id == null -> composer.create(draft, null)
            d.sealed -> protection.saveEdited(id, draft)
            else -> composer.update(id, draft)
        }
        when (r) {
            is AppResult.Ok -> { drafts.discard(d.sessionId); _message.value = "Saved “${r.value.title}”" + (if (id == null) " (without a location; add one from its page)" else "") to false; _opened.value = r.value.id }
            is AppResult.Err -> _message.value = r.error.message to true
        }
    }

    fun discard(d: RecoveredDraft) { drafts.discard(d.sessionId); _message.value = "Discarded" to false }
    fun consumeOpened() { _opened.value = null }
    fun setAutoSave(on: Boolean) = viewModelScope.launch { settingsRepo.update { it.copy(autoSaveDrafts = on) } }
}

@Composable
fun RecoveryScreen(onBack: () -> Unit, onOpenObject: (GhostId) -> Unit, vm: RecoveryViewModel = koinViewModel()) {
    val items by vm.items.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val opened by vm.opened.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    LaunchedEffect(opened) { opened?.let { vm.consumeOpened(); onOpenObject(it) } }
    DetailScreen(title = "Unsaved work", onBack = onBack) {
        GhostCard {
            ToggleRow("Keep unsaved work safe", "While you edit, studios save a private draft on this device every few seconds and when you leave the app. A crash or a closed app loses nothing.", settings.autoSaveDrafts, vm::setAutoSave)
        }
        MessageText(message)
        if (items.isEmpty()) EmptyState(GhostIcons.Check, "Nothing to recover", "Work left unsaved when Ghost Notes closed unexpectedly appears here.")
        items.forEach { d ->
            GhostCard(Modifier.testTag("draft_${d.sessionId}")) {
                CardTitle(GhostIcons.Edit, d.title.ifBlank { Presentation.typeLabel(d.type) }) { StatusPill(if (d.objectId == null) "New ghost" else "Changes", Tone.NEUTRAL) }
                Text(Presentation.typeLabel(d.type) + " · kept " + Presentation.dateTime(Instant.fromEpochMilliseconds(d.savedAtMs)) + " · " + Presentation.bytes(d.sizeBytes), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (d.needsUnlock) {
                    Text("These are changes to a password-protected ghost. Unlock it first (they are stored encrypted).", style = MaterialTheme.typography.bodySmall, color = GhostTheme.colors.warning)
                    d.objectId?.let { id -> GhostTextButton("Open the ghost to unlock it", { onOpenObject(id) }) }
                }
                Row {
                    GhostTextButton(if (d.objectId == null) "Save as a ghost" else "Save the changes", { vm.save(d) })
                    Spacer(Modifier.weight(1f))
                    GhostTextButton("Discard", { vm.discard(d) }, color = GhostTheme.colors.danger)
                }
            }
        }
    }
}

/* ------------------------------------------------------------------------------------------------
 * Privacy and data
 * --------------------------------------------------------------------------------------------- */

class PrivacyViewModel(
    private val settingsRepo: SettingsRepository,
    private val network: NetworkLog,
    private val info: DatabaseInfo,
    private val housekeeping: Housekeeping,
    private val eraser: DataEraser,
    private val logs: com.ghostnotes.shared.core.DiagnosticsLogBuffer,
    private val dirs: com.ghostnotes.shared.platform.AppDirectories,
) : ViewModel() {
    val settings: StateFlow<AppSettings> = settingsRepo.settings
    val networkStats: StateFlow<NetworkLog.Stats> = network.stats
    private val _counts = MutableStateFlow<Map<String, Long>?>(null)
    val counts: StateFlow<Map<String, Long>?> = _counts.asStateFlow()
    private val _message = MutableStateFlow<Pair<String, Boolean>?>(null)
    val message: StateFlow<Pair<String, Boolean>?> = _message.asStateFlow()
    private val _erased = MutableStateFlow(false)
    val erased: StateFlow<Boolean> = _erased.asStateFlow()

    fun refresh() = viewModelScope.launch { _counts.value = info.tableCounts() }
    fun update(t: (AppSettings) -> AppSettings) = viewModelScope.launch { settingsRepo.update(t) }
    fun clearHistory() = viewModelScope.launch { _message.value = housekeeping.forgetVisits(0, all = true).line("Location history cleared"); refresh() }
    fun clearLogs() {
        logs.clear()
        runCatching { if (kotlinx.io.files.SystemFileSystem.exists(dirs.logs)) kotlinx.io.files.SystemFileSystem.list(dirs.logs).forEach { kotlinx.io.files.SystemFileSystem.delete(it) } }
        _message.value = "Logs cleared" to false
    }
    fun eraseAll(keepBackups: Boolean) = viewModelScope.launch {
        val r = eraser.eraseEverything(keepBackups)
        _message.value = r.line("Everything was deleted" + if (keepBackups) " except your local backups" else "")
        if (r is AppResult.Ok) _erased.value = true
        refresh()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PrivacyScreen(onBack: () -> Unit, onPermissions: () -> Unit, onErased: () -> Unit, vm: PrivacyViewModel = koinViewModel()) {
    val s by vm.settings.collectAsStateWithLifecycle()
    val net by vm.networkStats.collectAsStateWithLifecycle()
    val counts by vm.counts.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val erased by vm.erased.collectAsStateWithLifecycle()
    var confirmHistory by remember { mutableStateOf(false) }
    var erase by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { vm.refresh() }
    LaunchedEffect(erased) { if (erased) onErased() }

    DetailScreen(title = "Privacy & data", onBack = onBack) {
        MessageText(message)
        GhostCard {
            CardTitle(GhostIcons.Shield, "What Ghost Notes keeps") { StatusPill("On this device only", Tone.POSITIVE) }
            InfoRow("Ghosts", counts?.let { (it["ghost_object"] ?: 0).toString() } ?: "…")
            InfoRow("Ghosts with a location", counts?.let { (it["placement"] ?: 0).toString() } ?: "…")
            InfoRow("Saved places", counts?.let { (it["saved_location"] ?: 0).toString() } ?: "…")
            InfoRow("Visits remembered", counts?.let { (it["location_visit"] ?: 0).toString() } ?: "…")
            InfoRow("Media files", counts?.let { (it["media_asset"] ?: 0).toString() } ?: "…")
            Text(
                "No account, no cloud, no analytics, no advertising or tracking SDKs, no crash reporting service. Nothing is uploaded automatically. Photos are re-encoded when imported, which removes their hidden location and camera data.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            NavigationRow(GhostIcons.Shield, "Permissions", "Camera, location, microphone, notifications: what each is for", onPermissions)
        }

        SectionLabel("Network")
        GhostCard {
            CardTitle(GhostIcons.Wifi, "Network use this session") { StatusPill(if (net.requests == 0) "None" else "${net.requests} request(s)", if (net.requests == 0) Tone.POSITIVE else Tone.NEUTRAL) }
            Text("The only network use is street-map tiles, and only while “Download street map tiles” is on. Nothing you make is ever sent.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (net.requests > 0) {
                InfoRow("Downloaded", Presentation.bytes(net.bytes))
                InfoRow("Servers", net.hosts.joinToString(", "))
                if (net.failures > 0) InfoRow("Failed (offline?)", net.failures.toString())
            }
            ToggleRow("Download street map tiles", "Off: the map uses only tiles already on this device", s.mapOnlineTiles) { v -> vm.update { it.copy(mapOnlineTiles = v, mapTilesDecided = true) } }
        }

        SectionLabel("Location history")
        GhostCard {
            ToggleRow("Remember visits to my places", "Only while the app is open with location on", s.recordVisits) { v -> vm.update { it.copy(recordVisits = v) } }
            Text("Forget visits older than", style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AppSettings.VISIT_DAYS_OPTIONS.forEach { d -> FilterChip(selected = s.visitRetentionDays == d, onClick = { vm.update { it.copy(visitRetentionDays = d) } }, label = { Text(if (d == 0) "Keep" else "$d days") }) }
            }
            SecondaryButton("Clear location history now", { confirmHistory = true })
        }

        SectionLabel("Trash")
        GhostCard {
            Text("Empty the trash automatically after", style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AppSettings.TRASH_DAYS_OPTIONS.forEach { d -> FilterChip(selected = s.trashAutoEmptyDays == d, onClick = { vm.update { it.copy(trashAutoEmptyDays = d) } }, label = { Text(if (d == 0) "Never" else "$d days") }) }
            }
            Text("Permanently deleted ghosts are overwritten in the database file (SQLite secure delete) and their files are removed. Backups made before keep them until those backups are deleted.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        SectionLabel("Logs")
        GhostCard {
            Text("Diagnostic logs stay on this device and are never sent. They record what the app did, not what you wrote.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SecondaryButton("Clear logs", vm::clearLogs)
        }

        SectionLabel("Delete everything")
        GhostCard {
            Text("Deletes every ghost, file, place, trail, collection, setting, the map cache, unsaved work, logs, the app lock and biometric keys. Exported backup files you saved elsewhere are not touched.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            GhostTextButton("Delete all my data…", { erase = true }, color = GhostTheme.colors.danger)
        }
    }

    if (confirmHistory) ConfirmDialog("Clear location history?", "Every remembered visit to your places is deleted. Your places and ghosts stay.", "Clear", vm::clearHistory) { confirmHistory = false }
    if (erase) {
        var typed by remember { mutableStateOf("") }
        var keepBackups by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { erase = false },
            title = { Text("Delete all your data?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("This cannot be undone. Type DELETE to confirm.")
                    OutlinedTextField(typed, { typed = it.take(10) }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("erase_confirm"))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(keepBackups, { keepBackups = it })
                        Text("Keep local backups", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            },
            confirmButton = { GhostTextButton("Delete everything", { if (typed.trim() == "DELETE") { vm.eraseAll(keepBackups); erase = false } }, color = GhostTheme.colors.danger) },
            dismissButton = { GhostTextButton("Cancel", { erase = false }) },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    }
}
