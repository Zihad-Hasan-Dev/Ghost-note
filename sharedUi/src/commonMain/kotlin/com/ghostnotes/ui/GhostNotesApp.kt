package com.ghostnotes.ui

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.ghostnotes.shared.app.AppInitializer
import com.ghostnotes.shared.app.StartupState
import com.ghostnotes.shared.domain.repository.SettingsRepository
import com.ghostnotes.shared.domain.settings.AppSettings
import com.ghostnotes.ui.designsystem.ErrorState
import com.ghostnotes.ui.designsystem.GhostBackground
import com.ghostnotes.ui.designsystem.GhostIcons
import com.ghostnotes.ui.designsystem.GhostTheme
import com.ghostnotes.ui.designsystem.LoadingState
import com.ghostnotes.ui.navigation.GhostAppShell
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel

/**
 * Runs [AppInitializer] once and exposes the result. It lives in a ViewModel, so a configuration
 * change (such as rotating the screen) does not run startup again.
 */
class StartupViewModel(
    private val initializer: AppInitializer,
    settings: SettingsRepository,
    /** Phase 9: database recovery when it cannot be opened or was found damaged. */
    private val recovery: com.ghostnotes.shared.data.maintenance.DatabaseRecovery,
    private val backups: com.ghostnotes.shared.data.backup.BackupService,
) : ViewModel() {
    private val _state = MutableStateFlow<StartupState>(StartupState.Starting)
    val state: StateFlow<StartupState> = _state.asStateFlow()
    val settings: StateFlow<AppSettings> = settings.settings
    private val _recoveryMessage = MutableStateFlow<String?>(null)
    val recoveryMessage: StateFlow<String?> = _recoveryMessage.asStateFlow()

    init { start() }

    fun start() {
        _state.value = StartupState.Starting
        viewModelScope.launch { _state.value = initializer.initialize() }
    }

    /** The newest local backup, if any (read from its folder; works while the database is closed). */
    fun latestBackup(): com.ghostnotes.shared.data.backup.BackupSummary? = backups.summaries().firstOrNull()

    fun restoreLatestWhileClosed() {
        val b = latestBackup() ?: return
        when (val r = recovery.restoreWhileClosed(b.id)) {
            is com.ghostnotes.shared.core.AppResult.Ok -> start()
            is com.ghostnotes.shared.core.AppResult.Err -> _recoveryMessage.value = r.error.message
        }
    }

    fun startFresh() {
        when (val r = recovery.startFresh()) {
            is com.ghostnotes.shared.core.AppResult.Ok -> start()
            is com.ghostnotes.shared.core.AppResult.Err -> _recoveryMessage.value = r.error.message
        }
    }

    /** After Android set a damaged database aside at open: put the newest backup in place of the empty one. */
    fun restoreLatestLive() = viewModelScope.launch {
        val b = latestBackup() ?: return@launch
        val src = backups.localSource(b.id)
        if (src is com.ghostnotes.shared.core.AppResult.Ok) {
            val r = backups.restore(src.value, com.ghostnotes.shared.data.backup.RestoreMode.REPLACE, safetyBackup = false)
            _recoveryMessage.value = if (r is com.ghostnotes.shared.core.AppResult.Err) r.error.message else null
        }
        dismissDamaged()
    }

    fun dismissDamaged() {
        recovery.dismissNotice()
        (_state.value as? StartupState.Ready)?.let { _state.value = it.copy(damagedDatabase = null) }
    }
}

/** The single root composable shared by Android (MainActivity) and iOS (MainViewController). */
@Composable
fun GhostNotesApp() {
    val vm: StartupViewModel = koinViewModel()
    val startup by vm.state.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    // Phase 10: battery saver / Low Power Mode stops decorative motion like the Reduce motion setting does.
    val power = org.koin.compose.koinInject<com.ghostnotes.shared.core.PowerMonitor>()
    val powerSaving by power.powerSaving.collectAsStateWithLifecycle()

    GhostTheme(reduceMotion = com.ghostnotes.shared.core.MotionPolicy.reduceMotion(settings.reduceMotion, powerSaving)) {
        GhostBackground {
            Crossfade(targetState = startup::class, label = "startup") { phase ->
                when (phase) {
                    StartupState.Starting::class -> Splash()
                    StartupState.Failed::class -> {
                        val failed = startup as? StartupState.Failed
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                ErrorState(
                                    title = "Ghost Notes couldn't start",
                                    message = (failed?.error?.message ?: "Unknown error") +
                                        ". Your data has not been changed. Try again, or restart the app if this keeps happening.",
                                    details = failed?.error?.cause?.message,
                                    onRetry = vm::start,
                                )
                                if (failed?.databaseProblem == true) DatabaseRecoveryChoices(vm)
                            }
                        }
                    }
                    else -> com.ghostnotes.ui.feature.security.AppLockGate {
                        GhostAppShell()
                        (startup as? StartupState.Ready)?.damagedDatabase?.let { DamagedDatabaseDialog(vm, it) }
                    }
                }
            }
        }
    }
}

/** Phase 9: the database could not be opened. Nothing is deleted; the damaged file is always kept in backups/. */
@Composable
private fun DatabaseRecoveryChoices(vm: StartupViewModel) {
    val latest = androidx.compose.runtime.remember { vm.latestBackup() }
    val message by vm.recoveryMessage.collectAsStateWithLifecycle()
    Column(Modifier.padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("If the database is damaged:", style = MaterialTheme.typography.titleSmall)
        if (latest != null) {
            com.ghostnotes.ui.designsystem.PrimaryButton(
                "Restore the backup from " + com.ghostnotes.ui.common.Presentation.dateTime(kotlin.time.Instant.fromEpochMilliseconds(latest.manifest.createdAt)),
                vm::restoreLatestWhileClosed,
            )
        } else {
            Text("There is no local backup to restore.", style = MaterialTheme.typography.bodySmall)
        }
        com.ghostnotes.ui.designsystem.GhostTextButton("Start with an empty database (keeps the damaged one)", vm::startFresh, color = com.ghostnotes.ui.designsystem.GhostTheme.colors.warning)
        message?.let { Text(it, color = com.ghostnotes.ui.designsystem.GhostTheme.colors.danger, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun DamagedDatabaseDialog(vm: StartupViewModel, keptAs: String) {
    val latest = androidx.compose.runtime.remember { vm.latestBackup() }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = vm::dismissDamaged,
        title = { Text("The database was damaged") },
        text = {
            Text(
                "The system reported the database as damaged, so Ghost Notes set it aside (kept as $keptAs in its backups folder) and started with an empty one. " +
                    (latest?.let { "Restore your newest backup (" + com.ghostnotes.ui.common.Presentation.dateTime(kotlin.time.Instant.fromEpochMilliseconds(it.manifest.createdAt)) + ")?" } ?: "There is no local backup; you can import an exported one in Settings → Backup & restore."),
            )
        },
        confirmButton = { if (latest != null) com.ghostnotes.ui.designsystem.GhostTextButton("Restore", vm::restoreLatestLive) },
        dismissButton = { com.ghostnotes.ui.designsystem.GhostTextButton("Not now", vm::dismissDamaged) },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    )
}

@Composable
private fun Splash() {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(GhostIcons.Ghost, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(56.dp))
        Text("Ghost Notes", style = MaterialTheme.typography.headlineMedium)
        LoadingState("Preparing your ghost layer…")
    }
}
