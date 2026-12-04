package com.ghostnotes.shared.data.backup

import co.touchlab.kermit.Logger
import com.ghostnotes.shared.core.AppClock
import com.ghostnotes.shared.core.AppLifecycleState
import com.ghostnotes.shared.core.AppLifecycleTracker
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.data.drafts.DraftRecoveryStore
import com.ghostnotes.shared.data.maintenance.Housekeeping
import com.ghostnotes.shared.domain.repository.SettingsRepository
import com.ghostnotes.shared.domain.settings.AutoBackup
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** [startDelayMs] < 0 turns the automatic work off (JVM UI tests). */
data class SchedulerConfig(val startDelayMs: Long = 20_000)

/**
 * Phase 9: work that runs only while the app is open (there is no background job): an automatic local backup when one
 * is due (checked shortly after start and on each return to the foreground), trash and visit retention, and finding
 * unsaved work left by a crash. Everything runs in the application scope.
 */
class BackupScheduler(
    private val backups: BackupService,
    private val settings: SettingsRepository,
    private val housekeeping: Housekeeping,
    private val drafts: DraftRecoveryStore,
    private val lifecycle: AppLifecycleTracker,
    private val scope: CoroutineScope,
    private val gate: DataOperationGate,
    private val config: SchedulerConfig = SchedulerConfig(),
    private val clock: AppClock = AppClock.System,
) {
    private val log = Logger.withTag("BackupScheduler")
    private val _lastAuto = MutableStateFlow<String?>(null)
    /** The last automatic backup's outcome, shown in Backup & restore. */
    val lastAutomaticResult: StateFlow<String?> = _lastAuto.asStateFlow()
    private var job: Job? = null

    fun start() {
        scope.launch { runCatching { drafts.refresh(); backups.refresh() } }
        if (config.startDelayMs < 0 || job != null) return
        job = scope.launch {
            delay(config.startDelayMs)
            housekeepingNow()
            runIfDue()
            launch { lifecycle.state.collect { if (it == AppLifecycleState.FOREGROUND) runIfDue() } }
            settings.settings.map { it.trashAutoEmptyDays to it.visitRetentionDays }.distinctUntilChanged().drop(1).collect { housekeepingNow() }
        }
    }

    suspend fun housekeepingNow() {
        val s = settings.settings.value
        runCatching { housekeeping.emptyOldTrash(s.trashAutoEmptyDays) }
        runCatching { housekeeping.forgetVisits(s.visitRetentionDays) }
    }

    /** Makes an automatic backup if the chosen interval has passed since the newest backup. Returns true if it made one. */
    suspend fun runIfDue(): Boolean {
        val s = settings.settings.value
        if (s.autoBackup == AutoBackup.OFF || gate.isBusy) return false
        backups.keepAutomatic = s.backupKeep
        val newest = backups.summaries().firstOrNull { it.kind == BackupKind.AUTO || it.kind == BackupKind.MANUAL }?.manifest?.createdAt
        if (newest != null && clock.now().toEpochMilliseconds() - newest < s.autoBackup.intervalMs) return false
        return when (val r = backups.createBackup(BackupKind.AUTO)) {
            is AppResult.Ok -> { _lastAuto.value = null; true }
            is AppResult.Err -> { _lastAuto.value = r.error.message; log.w { "Automatic backup failed: ${r.error.message}" }; false }
        }
    }
}
