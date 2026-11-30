package com.ghostnotes.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.ghostnotes.shared.domain.settings.DistanceFormatter
import com.ghostnotes.shared.domain.settings.DistanceUnit
import com.ghostnotes.shared.platform.LocationAvailability
import com.ghostnotes.shared.platform.PermissionStatus
import com.ghostnotes.ui.designsystem.CardTitle
import com.ghostnotes.ui.designsystem.GhostCard
import com.ghostnotes.ui.designsystem.GhostIcons
import com.ghostnotes.ui.designsystem.GhostTheme
import com.ghostnotes.ui.designsystem.InfoRow
import com.ghostnotes.ui.designsystem.PrimaryButton
import com.ghostnotes.ui.designsystem.SecondaryButton
import com.ghostnotes.ui.designsystem.StatusPill

/** Current GPS state: the discovery layer of hybrid positioning. */
@Composable
fun LocationCard(
    state: LocationUiState,
    unit: DistanceUnit,
    onRequestPermission: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    GhostCard {
        val (label, tone) = Presentation.location(state.availability)
        CardTitle(GhostIcons.Location, "Your location") { StatusPill(label, tone) }
        when (state.availability) {
            LocationAvailability.PERMISSION_MISSING -> {
                Text(
                    "Ghost Notes uses your location only on this device, to find the ghosts you left nearby. It is never uploaded.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (state.permission == PermissionStatus.DENIED_PERMANENTLY) {
                    SecondaryButton("Open system settings", onOpenSettings)
                } else {
                    PrimaryButton("Allow location", onRequestPermission)
                }
            }
            LocationAvailability.SERVICES_DISABLED -> Text(
                "Location services are turned off on this device. Turn them on in system settings to discover nearby ghosts.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            LocationAvailability.UNSUPPORTED -> Text("This device has no location hardware.", style = MaterialTheme.typography.bodyMedium)
            LocationAvailability.AVAILABLE -> {
                val fix = state.fix
                if (fix == null) {
                    Text(
                        state.error ?: "Waiting for the first GPS fix… Fixes come faster outdoors.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text(Presentation.coordinate(fix.coordinate), style = GhostTheme.text.mono)
                    InfoRow("Accuracy", "± " + DistanceFormatter.format(fix.horizontalAccuracyM, unit))
                    InfoRow("Source", fix.source.name.lowercase().replaceFirstChar { it.uppercase() } + if (state.isStale) " (last known)" else "")
                    if (state.permission == PermissionStatus.GRANTED_APPROXIMATE) {
                        Row(horizontalArrangement = Arrangement.spacedBy(GhostTheme.spacing.sm)) {
                            Text(
                                "Only approximate location is allowed. Allow precise location for accurate discovery.",
                                style = MaterialTheme.typography.bodySmall,
                                color = GhostTheme.colors.warning,
                            )
                        }
                    }
                }
            }
        }
    }
}
