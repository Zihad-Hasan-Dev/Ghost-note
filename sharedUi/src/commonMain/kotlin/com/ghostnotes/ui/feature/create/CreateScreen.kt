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
fun CreateScreen(onOpenStudio: (GhostObjectType) -> Unit, onTimeCapsule: () -> Unit = {}, onNewTrail: (com.ghostnotes.shared.domain.trails.TrailKind) -> Unit = {}, onTrails: () -> Unit = {}, onModels: () -> Unit = {}) {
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
        SectionLabel("Journeys")
        GhostCard(onClick = { onNewTrail(com.ghostnotes.shared.domain.trails.TrailKind.TRAIL) }) {
            CardTitle(com.ghostnotes.ui.designsystem.GhostIcons.Trail, "Ghost trail")
            Text("A journey through real places: ordered stops with clues, instructions, hints and challenges. Track your progress and replay it.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        GhostCard(onClick = { onNewTrail(com.ghostnotes.shared.domain.trails.TrailKind.TREASURE_HUNT) }) {
            CardTitle(com.ghostnotes.ui.designsystem.GhostIcons.Treasure, "Treasure hunt")
            Text("Hidden clues that unlock one by one when you reach each spot, visual hints, riddles and a final reward.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        GhostCard(onClick = onTrails) {
            CardTitle(com.ghostnotes.ui.designsystem.GhostIcons.Flag, "All trails & hunts")
            Text("Play, edit and replay the ones you made.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        GhostCard(onClick = onModels) {
            CardTitle(com.ghostnotes.ui.designsystem.GhostIcons.Import, "3D model library")
            Text("Import glTF / GLB / OBJ models and manage them; use them in 3D objects.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
