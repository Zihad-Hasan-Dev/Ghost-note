package com.ghostnotes.ui.feature.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.ghostnotes.shared.platform.AppPermission
import com.ghostnotes.shared.platform.PermissionController
import com.ghostnotes.shared.platform.PermissionStatus
import com.ghostnotes.ui.common.Presentation
import com.ghostnotes.ui.designsystem.CardTitle
import com.ghostnotes.ui.designsystem.DetailScreen
import com.ghostnotes.ui.designsystem.GhostCard
import com.ghostnotes.ui.designsystem.GhostIcons
import com.ghostnotes.ui.designsystem.SecondaryButton
import com.ghostnotes.ui.designsystem.StatusPill
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel

class PermissionsViewModel(private val permissions: PermissionController) : ViewModel() {
    private fun snapshot() = AppPermission.entries.associateWith { permissions.status(it) }

    val statuses: StateFlow<Map<AppPermission, PermissionStatus>> = permissions.changes
        .onStart { emit(Unit) }
        .map { snapshot() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), snapshot())

    fun request(p: AppPermission) = viewModelScope.launch { permissions.request(p) }
    fun openSettings() = permissions.openAppSettings()
}

private data class PermissionInfo(val permission: AppPermission, val icon: ImageVector, val title: String, val why: String)

private val permissionInfo = listOf(
    PermissionInfo(AppPermission.LOCATION, GhostIcons.Location, "Location", "Tags ghosts with a place, finds the ones near you, shows you on the map, records visits to your places and unlocks trail stops. Only while the app is open; processed on this device only."),
    PermissionInfo(AppPermission.CAMERA, GhostIcons.Camera, "Camera", "The AR view (placing and finding ghosts) and taking photos for photo ghosts. Images stay on this device."),
    PermissionInfo(AppPermission.MICROPHONE, GhostIcons.Microphone, "Microphone", "Recording audio ghosts and ambient sounds, only while you press record. Recordings stay on this device."),
    PermissionInfo(AppPermission.NOTIFICATIONS, GhostIcons.Bell, "Notifications", "Tells you when a time capsule can be opened and reminds you of the dates and visits you set. Scheduled on this device; nothing is sent."),
)

@Composable
fun PermissionsScreen(onBack: () -> Unit, vm: PermissionsViewModel = koinViewModel()) {
    val statuses by vm.statuses.collectAsStateWithLifecycle()
    DetailScreen(title = "Permissions", onBack = onBack) {
        Text(
            "Ghost Notes asks for a permission only when a feature needs it. Nothing collected here leaves your device.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        permissionInfo.forEach { info ->
            val status = statuses[info.permission] ?: PermissionStatus.NOT_DETERMINED
            val (label, tone) = Presentation.permission(status)
            GhostCard {
                CardTitle(info.icon, info.title) { StatusPill(label, tone) }
                Text(info.why, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                when (status) {
                    PermissionStatus.NOT_DETERMINED, PermissionStatus.DENIED -> SecondaryButton("Allow", onClick = { vm.request(info.permission) })
                    PermissionStatus.GRANTED_APPROXIMATE -> SecondaryButton("Allow precise location", onClick = { vm.openSettings() })
                    PermissionStatus.DENIED_PERMANENTLY, PermissionStatus.RESTRICTED -> SecondaryButton("Open system settings", onClick = vm::openSettings)
                    PermissionStatus.GRANTED -> SecondaryButton("Manage in system settings", onClick = vm::openSettings)
                }
            }
        }
    }
}
