package com.ghostnotes.ui.feature.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.ghostnotes.shared.core.AppInfo
import com.ghostnotes.shared.core.Platform
import com.ghostnotes.shared.domain.special.LocalAlert
import com.ghostnotes.shared.domain.special.ReminderScheduler
import com.ghostnotes.shared.platform.AppPermission
import com.ghostnotes.shared.platform.LocalNotifier
import com.ghostnotes.shared.platform.NotifierStatus
import com.ghostnotes.shared.platform.PermissionController
import com.ghostnotes.ui.designsystem.CardTitle
import com.ghostnotes.ui.designsystem.DetailScreen
import com.ghostnotes.ui.designsystem.GhostCard
import com.ghostnotes.ui.designsystem.GhostIcons
import com.ghostnotes.ui.designsystem.GhostTextButton
import com.ghostnotes.ui.designsystem.InfoRow
import com.ghostnotes.ui.designsystem.SectionLabel
import com.ghostnotes.ui.designsystem.StatusPill
import com.ghostnotes.ui.designsystem.Tone
import com.ghostnotes.ui.feature.special.SpecialText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class RemindersViewModel(
    private val notifier: LocalNotifier,
    private val permissions: PermissionController,
    scheduler: ReminderScheduler,
    val appInfo: AppInfo,
) : ViewModel() {
    private val _status = MutableStateFlow(notifier.status())
    val status: StateFlow<NotifierStatus> = _status.asStateFlow()
    val planned: StateFlow<List<LocalAlert>> = scheduler.planned
    fun refresh() { _status.value = notifier.status() }
    fun allow() = viewModelScope.launch {
        val s = permissions.request(AppPermission.NOTIFICATIONS)
        if (s == com.ghostnotes.shared.platform.PermissionStatus.DENIED_PERMANENTLY) permissions.openAppSettings()
        refresh()
    }
    fun exact() = notifier.openExactTimingSettings()
}

/** How time-based features work on this device, and what Android and iOS do not allow. */
@Composable
fun RemindersScreen(onBack: () -> Unit, vm: RemindersViewModel = org.koin.compose.viewmodel.koinViewModel()) {
    val status by vm.status.collectAsStateWithLifecycle()
    val planned by vm.planned.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.refresh() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refresh() }
    val android = vm.appInfo.platform == Platform.ANDROID
    DetailScreen(title = "Reminders & background", onBack = onBack) {
        GhostCard {
            CardTitle(GhostIcons.Bell, "On this device") {}
            Row("Notifications", if (status.permission.isGranted) "Allowed" else "Not allowed", status.permission.isGranted)
            status.exactTiming?.let { Row("Exact timing", if (it) "Allowed" else "Not allowed (may be late)", it) }
            InfoRow("Scheduled now", status.scheduled.toString())
            if (!status.permission.isGranted) GhostTextButton("Allow notifications", vm::allow)
            if (status.exactTiming == false) GhostTextButton("Allow exact timing (Alarms & reminders)", vm::exact)
        }

        SectionLabel("What runs when the app is closed")
        GhostCard {
            Text(
                "Only scheduled notifications. Ghost Notes does not run in the background: visibility rules (schedules, hours, dates, weekdays, distance) are checked while the app is open, the moment you look at the Map, AR or the Library. Nothing is sent anywhere; everything is decided on this device with its clock.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text("Time capsules open by the device clock. Setting the clock forward opens them early; there is no internet time check, by design (offline).", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Place memories and planned visits are noticed only while the app is open with location on. There is no background location tracking.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        SectionLabel(if (android) "Android limits" else "iOS limits")
        GhostCard {
            val lines = if (android) listOf(
                "Android 13 and later ask for permission before an app may show notifications.",
                "Android 12 and later fire a notification at the exact minute only if you allow “Alarms & reminders” for Ghost Notes. Without it, Android may delay it to save battery (usually minutes; longer when the phone has been idle — Doze).",
                "Some manufacturers stop alarms of apps they consider unused. If notifications are late or missing, turn off battery optimisation for Ghost Notes.",
                "A restart clears scheduled alarms; Ghost Notes schedules them again after the phone starts. After “Force stop” they return the next time you open the app.",
                "Ghost Notes schedules the next ${com.ghostnotes.shared.domain.special.ReminderPlanner.MAX_ALERTS} notifications and refreshes the list whenever you open it.",
            ) else listOf(
                "iOS asks once whether Ghost Notes may show notifications. You can change it later in Settings → Notifications.",
                "iOS keeps at most 64 scheduled notifications per app. Ghost Notes hands over the next ${com.ghostnotes.shared.domain.special.ReminderPlanner.MAX_ALERTS} and refreshes them each time you open the app.",
                "Focus modes and Scheduled Summary can hold notifications back. iOS shows them on time otherwise; the app itself is not woken.",
                "Background location is not used, so nothing can react to you arriving somewhere while the app is closed.",
            )
            lines.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
        }

        SectionLabel("Next notifications")
        GhostCard {
            if (planned.isEmpty()) Text("None scheduled.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            planned.take(10).forEach { a -> InfoRow(a.title, SpecialText.at(a.fireAtMs)) }
            if (planned.size > 10) Text("… and ${planned.size - 10} more", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun Row(label: String, value: String, ok: Boolean) {
    androidx.compose.foundation.layout.Row {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = androidx.compose.ui.Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
        StatusPill(value, if (ok) Tone.POSITIVE else Tone.WARNING)
    }
}
