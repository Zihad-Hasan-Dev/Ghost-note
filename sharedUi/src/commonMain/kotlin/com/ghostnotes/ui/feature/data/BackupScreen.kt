package com.ghostnotes.ui.feature.data

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.data.backup.BackupKind
import com.ghostnotes.shared.data.backup.BackupManifest
import com.ghostnotes.shared.data.backup.BackupProgress
import com.ghostnotes.shared.data.backup.BackupScheduler
import com.ghostnotes.shared.data.backup.BackupService
import com.ghostnotes.shared.data.backup.BackupSummary
import com.ghostnotes.shared.data.backup.RestoreMode
import com.ghostnotes.shared.data.backup.RestoreSource
import com.ghostnotes.shared.domain.repository.SettingsRepository
import com.ghostnotes.shared.domain.settings.AppSettings
import com.ghostnotes.shared.domain.settings.AutoBackup
import com.ghostnotes.shared.platform.AppDirectories
import com.ghostnotes.shared.platform.FileExporter
import com.ghostnotes.shared.platform.FilePicker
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
import com.ghostnotes.ui.designsystem.PrimaryButton
import com.ghostnotes.ui.designsystem.SecondaryButton
import com.ghostnotes.ui.designsystem.SectionLabel
import com.ghostnotes.ui.designsystem.StatusPill
import com.ghostnotes.ui.designsystem.Tone
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import org.koin.compose.viewmodel.koinViewModel
import kotlin.time.Instant

sealed interface ImportState {
    data object None : ImportState
    data class NeedsPassword(val file: String, val wrong: Boolean) : ImportState
    data class Ready(val source: RestoreSource) : ImportState
}

class BackupViewModel(
    private val service: BackupService,
    private val scheduler: BackupScheduler,
    private val settingsRepo: SettingsRepository,
    private val exporter: FileExporter,
    private val picker: FilePicker,
    private val dirs: AppDirectories,
) : ViewModel() {
    val backups: StateFlow<List<BackupSummary>> = service.backups
    val progress: StateFlow<BackupProgress?> = service.progress
    val settings: StateFlow<AppSettings> = settingsRepo.settings
    val lastAutomatic: StateFlow<String?> = scheduler.lastAutomaticResult
    private val _message = MutableStateFlow<Pair<String, Boolean>?>(null)
    val message: StateFlow<Pair<String, Boolean>?> = _message.asStateFlow()
    private val _import = MutableStateFlow<ImportState>(ImportState.None)
    val import: StateFlow<ImportState> = _import.asStateFlow()
    private val _working = MutableStateFlow(false)
    val working: StateFlow<Boolean> = _working.asStateFlow()

    init { viewModelScope.launch { service.refresh() } }

    private fun say(r: AppResult<*>, ok: String) {
        _message.value = when (r) { is AppResult.Ok -> ok to false; is AppResult.Err -> r.error.message to true }
    }

    private fun work(block: suspend () -> Unit) = viewModelScope.launch {
        if (_working.value) return@launch
        _working.value = true
        try { block() } finally { _working.value = false }
    }

    fun backUpNow() = work {
        val r = service.createBackup(BackupKind.MANUAL)
        say(r, (r as? AppResult.Ok)?.value?.let { "Backed up ${Presentation.count(it.manifest.ghostCount, "ghost")} and ${it.manifest.media.size} files" } ?: "")
    }

    fun delete(id: String) = work { say(service.delete(id), "Backup deleted") }

    fun restore(id: String) = work {
        when (val s = service.localSource(id)) {
            is AppResult.Err -> say(s, "")
            is AppResult.Ok -> say(service.restore(s.value, RestoreMode.REPLACE), "Restored. A backup of what was here before was made first (“Before a restore”).")
        }
    }

    fun export(id: String?, password: String?) = work {
        when (val r = service.exportArchive(id, password?.takeIf { it.isNotEmpty() })) {
            is AppResult.Err -> say(r, "")
            is AppResult.Ok -> {
                val path = r.value
                val saved = exporter.exportFile(path.name, BackupService.MIME, path.toString())
                runCatching { SystemFileSystem.delete(path) }
                say(saved, if ((saved as? AppResult.Ok)?.value == true) "Backup file saved" + if (password.isNullOrEmpty()) " (not encrypted: keep it somewhere private)" else " (encrypted with your password)" else "Export cancelled")
                service.refresh()
            }
        }
    }

    fun pickImport() = work {
        val target = Path(dirs.cache, "backup-work", "incoming.${BackupService.EXTENSION}").toString()
        when (val r = picker.pickFileTo(listOf("*/*"), target)) {
            is AppResult.Err -> say(r, "")
            is AppResult.Ok -> if (r.value != null) openImport(target, null)
        }
    }

    private suspend fun openImport(file: String, password: String?) {
        when (val peek = service.peekArchive(Path(file), password)) {
            is AppResult.Err -> {
                val msg = peek.error.message
                when {
                    msg.contains("protected with a password") -> _import.value = ImportState.NeedsPassword(file, false)
                    msg.contains("Wrong backup password") -> _import.value = ImportState.NeedsPassword(file, true)
                    else -> { _import.value = ImportState.None; say(peek, "") }
                }
            }
            is AppResult.Ok -> when (val opened = service.openArchive(Path(file), password)) {
                is AppResult.Err -> { _import.value = ImportState.None; say(opened, "") }
                is AppResult.Ok -> { _import.value = ImportState.Ready(opened.value); runCatching { SystemFileSystem.delete(Path(file)) } }
            }
        }
    }

    fun submitPassword(password: String) = work { (import.value as? ImportState.NeedsPassword)?.let { openImport(it.file, password) } }

    fun applyImport(mode: RestoreMode) = work {
        val ready = import.value as? ImportState.Ready ?: return@work
        _import.value = ImportState.None
        val r = service.restore(ready.source, mode)
        say(r, (r as? AppResult.Ok)?.value?.let { rep ->
            if (mode == RestoreMode.MERGE) "Imported: ${Presentation.count(rep.ghostsAdded.toLong(), "new ghost")}" + (if (rep.filesMissing > 0) ", ${rep.filesMissing} file(s) missing in the backup" else "") + ". Nothing already here was changed."
            else "Restored from the file. A backup of what was here before was made first."
        } ?: "")
    }

    fun cancelImport() { (import.value as? ImportState.Ready)?.source?.let { s -> viewModelScope.launch { service.discard(s) } }; _import.value = ImportState.None }

    fun setAuto(a: AutoBackup) = viewModelScope.launch { settingsRepo.update { it.copy(autoBackup = a) } }
    fun setKeep(n: Int) = viewModelScope.launch { settingsRepo.update { it.copy(backupKeep = n) }; service.applyRetention(n) }
    fun dismiss() { _message.value = null }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BackupScreen(onBack: () -> Unit, vm: BackupViewModel = koinViewModel()) {
    val backups by vm.backups.collectAsStateWithLifecycle()
    val progress by vm.progress.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val import by vm.import.collectAsStateWithLifecycle()
    val working by vm.working.collectAsStateWithLifecycle()
    val lastAuto by vm.lastAutomatic.collectAsStateWithLifecycle()
    var confirmRestore by remember { mutableStateOf<BackupSummary?>(null) }
    var confirmDelete by remember { mutableStateOf<BackupSummary?>(null) }
    var exporting by remember { mutableStateOf<String?>(null) } // "" = a new backup
    var exportPw by remember { mutableStateOf("") }

    DetailScreen(title = "Backup & restore", onBack = onBack) {
        Text(
            "Backups stay on this device unless you export one. They hold every ghost, file, place, trail, collection and setting; map tiles are left out (they can be downloaded again) and so are security settings. Password-protected ghosts stay encrypted inside.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        message?.let { (t, err) -> Text(t, color = if (err) GhostTheme.colors.danger else GhostTheme.colors.info, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("backup_message")) }
        progress?.let { p ->
            Text(p.step + if (p.total > 0) " (${p.done} of ${p.total})" else "…", style = MaterialTheme.typography.bodySmall)
            if (p.total > 0) LinearProgressIndicator(progress = { p.done.toFloat() / p.total }, modifier = Modifier.fillMaxWidth()) else LinearProgressIndicator(Modifier.fillMaxWidth())
        }

        exporting?.let { id ->
            GhostCard(highlighted = true) {
                CardTitle(GhostIcons.Export, "Export a backup file") {}
                Text(if (id.isEmpty()) "A new backup is made and saved as one file where you choose." else "This backup is saved as one file where you choose.", style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(
                    exportPw, { exportPw = it.take(200) }, label = { Text("Password (optional, recommended)") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth().testTag("export_pw"),
                )
                Text("With a password everything in the file is encrypted (AES-256). Without the password it cannot be restored.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row {
                    GhostTextButton("Save the file", { vm.export(id.ifEmpty { null }, exportPw); exporting = null })
                    GhostTextButton("Cancel", { exporting = null })
                }
            }
        }
        (import as? ImportState.NeedsPassword)?.let { st ->
            var pw by remember(st) { mutableStateOf("") }
            GhostCard(highlighted = true) {
                CardTitle(GhostIcons.Key, "Backup password") {}
                Text(if (st.wrong) "That password is wrong. Try again." else "This backup file is encrypted.", style = MaterialTheme.typography.bodyMedium, color = if (st.wrong) GhostTheme.colors.danger else MaterialTheme.colorScheme.onSurface)
                OutlinedTextField(pw, { pw = it.take(200) }, label = { Text("Password") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth().testTag("import_pw"))
                Row {
                    GhostTextButton("Open", { vm.submitPassword(pw) })
                    GhostTextButton("Cancel", vm::cancelImport)
                }
            }
        }
        GhostCard {
            CardTitle(GhostIcons.Archive, "Back up") {}
            PrimaryButton("Back up now", vm::backUpNow, Modifier.fillMaxWidth(), enabled = !working, loading = working && progress != null)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryButton("Export to a file", { exporting = ""; exportPw = "" }, enabled = !working)
                SecondaryButton("Import a file", vm::pickImport, enabled = !working)
            }
            Text(
                "Local backups disappear if the app is uninstalled. Export one now and then to keep a copy elsewhere (it is a single .ghostnotes file; add a password to encrypt it).",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        SectionLabel("Automatic backups")
        GhostCard {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AutoBackup.entries.forEach { a ->
                    FilterChip(selected = settings.autoBackup == a, onClick = { vm.setAuto(a) }, label = { Text(when (a) { AutoBackup.OFF -> "Off"; AutoBackup.DAILY -> "Daily"; AutoBackup.WEEKLY -> "Weekly" }) })
                }
            }
            Text("Keep", style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AppSettings.BACKUP_KEEP_OPTIONS.forEach { n -> FilterChip(selected = settings.backupKeep == n, onClick = { vm.setKeep(n) }, label = { Text("$n") }) }
            }
            Text(
                "Made when Ghost Notes is open and one is due (there is no background job). Files that did not change are stored once and shared by all backups, so each new backup only adds what changed.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            lastAuto?.let { Text("Last automatic backup failed: $it", color = GhostTheme.colors.warning, style = MaterialTheme.typography.bodySmall) }
        }

        SectionLabel("On this device")
        if (backups.isEmpty()) EmptyState(GhostIcons.Archive, "No backups yet", "Back up now, or wait for the first automatic backup.")
        backups.forEach { b ->
            GhostCard(Modifier.testTag("backup_${b.id}")) {
                CardTitle(GhostIcons.Archive, Presentation.dateTime(Instant.fromEpochMilliseconds(b.manifest.createdAt))) {
                    StatusPill(b.kind.label, if (b.kind == BackupKind.MANUAL) Tone.POSITIVE else Tone.NEUTRAL)
                }
                Text(summaryLine(b.manifest), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (b.manifest.missingMedia.isNotEmpty() || b.manifest.damagedMedia.isNotEmpty()) {
                    Text("${b.manifest.missingMedia.size + b.manifest.damagedMedia.size} file(s) were already missing or damaged when it was made.", color = GhostTheme.colors.warning, style = MaterialTheme.typography.bodySmall)
                }
                Row {
                    GhostTextButton("Restore", { confirmRestore = b })
                    GhostTextButton("Export", { exporting = b.id; exportPw = "" })
                    Spacer(Modifier.weight(1f))
                    GhostTextButton("Delete", { confirmDelete = b }, color = GhostTheme.colors.danger)
                }
            }
        }
    }

    confirmRestore?.let { b ->
        AlertDialog(
            onDismissRequest = { confirmRestore = null },
            title = { Text("Restore this backup?") },
            text = { Text("Everything on this device is replaced by the backup from ${Presentation.dateTime(Instant.fromEpochMilliseconds(b.manifest.createdAt))} (${summaryLine(b.manifest)}). A backup of the current state is made first, so you can go back.") },
            confirmButton = { GhostTextButton("Restore", { vm.restore(b.id); confirmRestore = null }, color = GhostTheme.colors.warning) },
            dismissButton = { GhostTextButton("Cancel", { confirmRestore = null }) },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    }
    confirmDelete?.let { b ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete this backup?") },
            text = { Text("It cannot be undone. Your ghosts are not affected.") },
            confirmButton = { GhostTextButton("Delete", { vm.delete(b.id); confirmDelete = null }, color = GhostTheme.colors.danger) },
            dismissButton = { GhostTextButton("Cancel", { confirmDelete = null }) },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    }
    when (val st = import) {
        is ImportState.Ready -> {
            val m = st.source.manifest
            AlertDialog(
                onDismissRequest = vm::cancelImport,
                title = { Text("Import this backup?") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Made ${Presentation.dateTime(Instant.fromEpochMilliseconds(m.createdAt))} on ${m.platform}, Ghost Notes ${m.appVersion}. ${summaryLine(m)}. Every file was checked.")
                        Text("Add what is missing: ghosts, trails, places and collections that are not on this device are added; nothing here changes.", style = MaterialTheme.typography.bodySmall)
                        Text("Replace everything: this device's data becomes the backup's.", style = MaterialTheme.typography.bodySmall)
                        Text("A backup of the current state is made first either way.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                confirmButton = {
                    Column {
                        GhostTextButton("Add what is missing", { vm.applyImport(RestoreMode.MERGE) })
                        GhostTextButton("Replace everything", { vm.applyImport(RestoreMode.REPLACE) }, color = GhostTheme.colors.warning)
                    }
                },
                dismissButton = { GhostTextButton("Cancel", vm::cancelImport) },
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            )
        }
        else -> Unit
    }
}

fun summaryLine(m: BackupManifest): String =
    Presentation.count(m.ghostCount, "ghost") + " · ${m.media.size} files · " + Presentation.bytes(m.mediaBytes + m.databaseSize) +
        ((m.counts["ghost_trail"] ?: 0).takeIf { it > 0 }?.let { " · " + Presentation.count(it, "trail") } ?: "")

