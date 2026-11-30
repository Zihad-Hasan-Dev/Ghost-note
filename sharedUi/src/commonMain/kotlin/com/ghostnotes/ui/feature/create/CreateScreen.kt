package com.ghostnotes.ui.feature.create

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.ui.common.Presentation
import com.ghostnotes.ui.designsystem.CardTitle
import com.ghostnotes.ui.designsystem.GhostCard
import com.ghostnotes.ui.designsystem.GhostTheme
import com.ghostnotes.ui.designsystem.SectionLabel
import com.ghostnotes.ui.designsystem.TopLevelScreen
import com.ghostnotes.ui.feature.studio.StudioRegistry

@Composable
fun CreateScreen(onOpenStudio: (GhostObjectType) -> Unit, onTimeCapsule: () -> Unit = {}) {
    TopLevelScreen(title = "Create", subtitle = "Make something to leave in the world") {
        SectionLabel("Creation studio")
        Column(verticalArrangement = Arrangement.spacedBy(GhostTheme.spacing.sm)) {
            StudioRegistry.entries.forEachIndexed { i, entry ->
                GhostCard(onClick = { onOpenStudio(entry.type) }, highlighted = i == 0) {
                    CardTitle(Presentation.typeIcon(entry.type), entry.title)
                    Text(entry.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        SectionLabel("Special")
        GhostCard(onClick = onTimeCapsule) {
            CardTitle(com.ghostnotes.ui.designsystem.GhostIcons.Hourglass, "Time capsule")
            Text("Write a note to your future self, then seal it until a date. Any ghost can also become a time capsule from its page → Time & visibility.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(
            "Everything you create is saved on this device and can be tagged with a GPS location. Open a ghost's details and choose “Place in AR” to put it on a real surface; organise it in the Library.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
