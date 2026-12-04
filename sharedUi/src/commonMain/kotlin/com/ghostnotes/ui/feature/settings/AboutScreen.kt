package com.ghostnotes.ui.feature.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.ghostnotes.shared.core.AppInfo
import com.ghostnotes.shared.domain.map.MapTileService
import com.ghostnotes.ui.designsystem.CardTitle
import com.ghostnotes.ui.designsystem.DetailScreen
import com.ghostnotes.ui.designsystem.GhostCard
import com.ghostnotes.ui.designsystem.GhostDivider
import com.ghostnotes.ui.designsystem.GhostIcons
import com.ghostnotes.ui.designsystem.GhostTheme
import com.ghostnotes.ui.designsystem.InfoRow
import com.ghostnotes.ui.designsystem.SectionLabel
import org.koin.compose.koinInject

/** Phase 10: the release About screen — version, what happens to your data, how placement works, and credits. */
@Composable
fun AboutScreen(onBack: () -> Unit, appInfo: AppInfo = koinInject()) {
    DetailScreen(title = "About", onBack = onBack) {
        GhostCard(highlighted = true) {
            CardTitle(GhostIcons.Ghost, "Ghost Notes")
            Text(
                "A personal digital layer on the physical world. Leave notes, drawings, photos, sounds and 3D objects in real places, and find them again when you return.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            InfoRow("Version", "${appInfo.versionName} (${appInfo.versionCode})")
            InfoRow("Build", if (appInfo.isDebugBuild) "Development" else "Release")
            InfoRow("Device", "${appInfo.platform.displayName} ${appInfo.osVersion} · ${appInfo.deviceModel}")
        }

        SectionLabel("Your data")
        GhostCard {
            Bullet("Everything you create is stored only on this device, in app-private storage.")
            Bullet("There are no accounts, no sign-in, no cloud sync and no social features.")
            Bullet("No analytics, advertising or tracking SDKs are included.")
            Bullet("Location, camera and microphone data are processed on the device and never uploaded.")
            Bullet("The only network use is optional street-map tiles; Settings → Privacy & data counts every request.")
            Bullet("System cloud backup is off for this app. Backups are local (Settings → Backup & restore) and leave the device only when you export one.")
        }

        SectionLabel("How placement works")
        GhostCard {
            Text(
                "GPS tells Ghost Notes roughly where you are (to within a few metres) and finds the ghosts near you. " +
                    "In the AR camera, a ghost is placed exactly on a real surface, and a picture of that surface is saved with it. " +
                    "AR anchors do not survive closing the app, so when you come back Ghost Notes looks for that picture to put the ghost " +
                    "back where it was. Until it is found, the ghost is shown as approximate (a direction and a distance), never at a guessed spot, " +
                    "and you can help by pointing the camera at the place or putting it back yourself.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        SectionLabel("Credits")
        GhostCard {
            Text("Map data: ${MapTileService.ATTRIBUTION}. Map data is available under the Open Database License (ODbL).", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            GhostDivider()
            Text("Open-source software (Apache License 2.0)", style = MaterialTheme.typography.labelLarge)
            for (lib in OPEN_SOURCE) Text("•  $lib", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                "AR uses Google Play Services for AR (ARCore) on Android, under the Google APIs Terms of Service, and ARKit on iOS.",
                style = MaterialTheme.typography.bodySmall,
                color = GhostTheme.colors.textTertiary,
            )
        }
    }
}

private val OPEN_SOURCE = listOf(
    "Kotlin, Kotlin Multiplatform, kotlinx.coroutines, kotlinx.serialization, kotlinx-datetime, kotlinx-io — JetBrains",
    "Compose Multiplatform, Jetpack Compose, AndroidX — JetBrains and Google",
    "SQLDelight — Cash App",
    "Koin — Kotzilla and contributors",
    "Kermit — Touchlab",
    "Google Play services location — Google",
)

@Composable
private fun Bullet(text: String) {
    Text("•  $text", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
