package com.ghostnotes.ui.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import co.touchlab.kermit.Severity
import com.ghostnotes.shared.core.AppInfo
import com.ghostnotes.shared.core.AppLifecycleTracker
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.core.CrashRecorder
import com.ghostnotes.shared.core.DiagnosticsLogBuffer
import com.ghostnotes.shared.core.IdGenerator
import com.ghostnotes.shared.core.LogEntry
import com.ghostnotes.shared.domain.model.StorageUsage
import com.ghostnotes.shared.domain.repository.DatabaseInfo
import com.ghostnotes.shared.domain.repository.MediaRepository
import com.ghostnotes.shared.domain.repository.SettingsRepository
import com.ghostnotes.shared.domain.settings.AppSettings
import com.ghostnotes.shared.domain.spatial.SpatialCapability
import com.ghostnotes.shared.domain.spatial.SpatialCapabilityChecker
import com.ghostnotes.shared.platform.SecureStore
import com.ghostnotes.ui.common.Presentation
import com.ghostnotes.ui.designsystem.CardTitle
import com.ghostnotes.ui.designsystem.DetailScreen
import com.ghostnotes.ui.designsystem.GhostCard
import com.ghostnotes.ui.designsystem.GhostIcons
import com.ghostnotes.ui.designsystem.GhostTextButton
import com.ghostnotes.ui.designsystem.GhostTheme
import com.ghostnotes.ui.designsystem.InfoRow
import com.ghostnotes.ui.designsystem.SecondaryButton
import com.ghostnotes.ui.designsystem.SectionLabel
import com.ghostnotes.ui.designsystem.StatusPill
import com.ghostnotes.ui.designsystem.ToggleRow
import com.ghostnotes.ui.designsystem.Tone
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel

data class DiagnosticsSnapshot(
    val schemaVersion: Long,
    val integrity: String,
    val integrityOk: Boolean,
    val tableCounts: Map<String, Long>,
    val storage: StorageUsage,
)

class DiagnosticsViewModel(
    val appInfo: AppInfo,
    private val databaseInfo: DatabaseInfo,
    private val media: MediaRepository,
    capabilityChecker: SpatialCapabilityChecker,
    private val lifecycle: AppLifecycleTracker,
    private val secureStore: SecureStore,
    private val crashRecorder: CrashRecorder,
    private val logBuffer: DiagnosticsLogBuffer,
    private val settingsRepository: SettingsRepository,
    private val ids: IdGenerator,
) : ViewModel() {
    private val log = Logger.withTag("Diagnostics")
    val capability: StateFlow<SpatialCapability> = capabilityChecker.capability
    val logs: StateFlow<List<LogEntry>> = logBuffer.entries
    val settings: StateFlow<AppSettings> = settingsRepository.settings
    val secureBackend: String get() = secureStore.backendDescription
    val foregroundSessions: Int get() = lifecycle.foregroundSessions

    private val _snapshot = MutableStateFlow<DiagnosticsSnapshot?>(null)
    val snapshot: StateFlow<DiagnosticsSnapshot?> = _snapshot.asStateFlow()

    private val _secureTest = MutableStateFlow<String?>(null)
    val secureTest: StateFlow<String?> = _secureTest.asStateFlow()

    private val _lastCrash = MutableStateFlow(crashRecorder.readLastCrash())
    val lastCrash: StateFlow<String?> = _lastCrash.asStateFlow()

    fun refresh() = viewModelScope.launch {
        val integrity = databaseInfo.integrityCheck()
        _snapshot.value = DiagnosticsSnapshot(
            schemaVersion = databaseInfo.schemaVersion,
            integrity = when (integrity) { is AppResult.Ok -> integrity.value; is AppResult.Err -> integrity.error.message },
            integrityOk = integrity is AppResult.Ok && integrity.value == "ok",
            tableCounts = databaseInfo.tableCounts(),
            storage = media.storageUsage(),
        )
    }

    /** Writes, reads back and deletes a random value, which proves the Keystore/Keychain works on this device. */
    fun runSecureStoreTest() = viewModelScope.launch {
        val key = "diagnostics.selftest"
        val value = ids.newId()
        val ok = secureStore.putString(key, value) is AppResult.Ok &&
            (secureStore.getString(key) as? AppResult.Ok)?.value == value &&
            secureStore.remove(key) is AppResult.Ok
        _secureTest.value = if (ok) "Passed" else "Failed"
        log.i { "Secure store self-test: ${_secureTest.value}" }
    }

    fun clearCrash() { crashRecorder.clear(); _lastCrash.update { null } }
    fun clearLogs() = logBuffer.clear()
    fun setVerbose(v: Boolean) = viewModelScope.launch { settingsRepository.update { it.copy(verboseLogging = v) } }
}

@Composable
fun DiagnosticsScreen(onBack: () -> Unit, vm: DiagnosticsViewModel = koinViewModel()) {
    val snapshot by vm.snapshot.collectAsStateWithLifecycle()
    val capability by vm.capability.collectAsStateWithLifecycle()
    val logs by vm.logs.collectAsStateWithLifecycle()
    val secureTest by vm.secureTest.collectAsStateWithLifecycle()
    val crash by vm.lastCrash.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.refresh() }

    DetailScreen(
        title = "Diagnostics",
        onBack = onBack,
        actions = { GhostTextButton("Refresh", onClick = { vm.refresh() }) },
    ) {
        SectionLabel("App")
        GhostCard {
            val info = vm.appInfo
            InfoRow("Version", "${info.versionName} (${info.versionCode})")
            InfoRow("Build", if (info.isDebugBuild) "Debug" else "Release")
            InfoRow("Platform", info.osVersion)
            InfoRow("Device", info.deviceModel)
            InfoRow("Foreground sessions", vm.foregroundSessions.toString())
        }

        if (crash != null) {
            SectionLabel("Last crash")
            GhostCard {
                CardTitle(GhostIcons.Pulse, "The previous session crashed") { StatusPill("Recorded", Tone.WARNING) }
                Text(crash!!.lineSequence().take(12).joinToString("\n"), style = GhostTheme.text.mono, color = MaterialTheme.colorScheme.onSurfaceVariant)
                GhostTextButton("Clear", onClick = vm::clearCrash)
            }
        }

        SectionLabel("Database")
        GhostCard {
            val s = snapshot
            if (s == null) {
                Text("Checking…", style = MaterialTheme.typography.bodyMedium)
            } else {
                CardTitle(GhostIcons.Library, "SQLite · schema v${s.schemaVersion}") {
                    StatusPill(if (s.integrityOk) "Healthy" else "Check failed", if (s.integrityOk) Tone.POSITIVE else Tone.NEGATIVE)
                }
                InfoRow("Integrity check", s.integrity, mono = true)
                s.tableCounts.forEach { (table, count) -> InfoRow(table, count.toString(), mono = true) }
            }
        }

        SectionLabel("Storage")
        GhostCard {
            val st = snapshot?.storage
            InfoRow("Media files", st?.let { "${it.mediaFileCount} · ${Presentation.bytes(it.mediaBytes)}" } ?: "—")
            InfoRow("Database", Presentation.bytes(st?.databaseBytes))
            InfoRow("Logs", Presentation.bytes(st?.logBytes))
            InfoRow("Free space", Presentation.bytes(st?.freeBytes))
        }

        SectionLabel("Spatial")
        GhostCard {
            val (label, tone) = Presentation.capability(capability)
            CardTitle(GhostIcons.Cube, Presentation.platform(capability.platform)) { StatusPill(label, tone) }
            InfoRow("Depth", if (capability.supportsDepth) "Yes" else "Not detected")
            InfoRow("Light estimation", if (capability.supportsLightEstimation) "Yes" else "No")
            InfoRow("Vertical planes", if (capability.supportsVerticalPlanes) "Yes" else "No")
            InfoRow("Offline map persistence", if (capability.supportsLocalMapPersistence) "Yes" else "No")
            InfoRow("AR engine", when (capability.platform) { com.ghostnotes.shared.domain.spatial.SpatialPlatform.ARKIT -> "ARKit + SceneKit"; com.ghostnotes.shared.domain.spatial.SpatialPlatform.ARCORE -> "ARCore + OpenGL ES 3"; else -> "None on this device" })
        }

        SectionLabel("Security")
        GhostCard {
            InfoRow("Secure storage", vm.secureBackend)
            Row(horizontalArrangement = Arrangement.spacedBy(GhostTheme.spacing.md)) {
                SecondaryButton("Run self-test", onClick = { vm.runSecureStoreTest() })
                secureTest?.let { StatusPill(it, if (it == "Passed") Tone.POSITIVE else Tone.NEGATIVE) }
            }
        }

        SectionLabel("Logs")
        GhostCard {
            ToggleRow("Verbose logging", "Also records debug-level messages", settings.verboseLogging, vm::setVerbose)
            Text(
                "Logs are kept on this device only (memory and a rotating file in app storage). They are never sent anywhere.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                logs.asReversed().take(80).forEach { e ->
                    Text(e.format(), style = GhostTheme.text.mono, color = severityColor(e.severity))
                }
                if (logs.isEmpty()) Text("No log entries.", style = MaterialTheme.typography.bodySmall)
            }
            GhostTextButton("Clear in-memory log", onClick = vm::clearLogs)
        }
    }
}

@Composable
private fun severityColor(s: Severity): Color = when (s) {
    Severity.Error, Severity.Assert -> GhostTheme.colors.danger
    Severity.Warn -> GhostTheme.colors.warning
    Severity.Info -> MaterialTheme.colorScheme.onSurface
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}
