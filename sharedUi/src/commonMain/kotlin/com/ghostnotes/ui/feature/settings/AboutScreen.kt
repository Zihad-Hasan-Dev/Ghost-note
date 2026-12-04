package com.ghostnotes.ui.feature.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.ghostnotes.shared.core.AppInfo
import com.ghostnotes.ui.designsystem.CardTitle
import com.ghostnotes.ui.designsystem.DetailScreen
import com.ghostnotes.ui.designsystem.GhostCard
import com.ghostnotes.ui.designsystem.GhostIcons
import com.ghostnotes.ui.designsystem.InfoRow
import com.ghostnotes.ui.designsystem.SectionLabel
import org.koin.compose.koinInject

@Composable
fun AboutScreen(onBack: () -> Unit, appInfo: AppInfo = koinInject()) {
    DetailScreen(title = "About", onBack = onBack) {
        GhostCard(highlighted = true) {
            CardTitle(GhostIcons.Ghost, "Ghost Notes")
            Text(
                "A personal digital layer on the physical world. Leave things in real places and find them again when you return.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            InfoRow("Version", "${appInfo.versionName} (${appInfo.versionCode})")
            InfoRow("Development stage", "Phase 1 · Foundation")
        }

        SectionLabel("Your data")
        GhostCard {
            Bullet("Everything you create is stored only on this device, in app-private storage.")
            Bullet("There are no accounts, no sign-in, no cloud sync and no social features.")
            Bullet("No analytics, advertising or tracking SDKs are included.")
            Bullet("Location, camera and microphone data are processed on the device and never uploaded.")
            Bullet("Automatic system cloud backup is turned off for this app. Backups are local (Settings → Backup & restore) and leave the device only when you export one.")
        }

        SectionLabel("How placement works")
        GhostCard {
            Text(
                "GPS tells Ghost Notes roughly where you are, to within a few metres, and is used to find ghosts near you. " +
                    "Precise placement in the camera view will come from AR tracking (ARCore or ARKit) in Phase 3. " +
                    "AR anchors do not last after the app closes, so when precise placement cannot be restored, Ghost Notes " +
                    "will say so and ask for your help instead of showing a ghost in the wrong place.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun Bullet(text: String) {
    Text("•  $text", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
