package com.ghostnotes.ui.feature.trails

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.places.SavedLocation
import com.ghostnotes.shared.domain.repository.GhostObjectRepository
import com.ghostnotes.shared.domain.repository.PlacementRepository
import com.ghostnotes.shared.domain.special.Concealments
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.ui.designsystem.GhostTextButton
import com.ghostnotes.ui.render.GhostThumbnail
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

/** A ghost that can be used in a trail, with where it is. */
data class GhostChoice(val obj: GhostObject, val coordinate: GeoCoordinate?, val placedInAr: Boolean) {
    val title: String get() = Concealments.displayTitle(obj)
}

fun ghostChoices(objects: GhostObjectRepository, placements: PlacementRepository): Flow<List<GhostChoice>> =
    combine(objects.observeActive(), placements.observeAll()) { objs, ps ->
        val byObject = ps.groupBy { it.objectId }
        // Hidden ghosts are offered too: a hidden ghost makes a good treasure-hunt reward.
        objs.map { o ->
            val mine = byObject[o.id].orEmpty()
            GhostChoice(o, mine.minByOrNull { it.createdAt }?.geo?.coordinate, mine.any { it.hasSpatialData })
        }
    }

/** Picks one of the user's ghosts. [requireLocation] lists only ghosts that have a position. */
@Composable
fun GhostPickerDialog(
    title: String,
    choices: List<GhostChoice>,
    requireLocation: Boolean,
    onDismiss: () -> Unit,
    onPick: (GhostChoice) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val shown = choices.filter { (!requireLocation || it.coordinate != null) && (query.isBlank() || it.title.contains(query.trim(), ignoreCase = true)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(query, { query = it }, singleLine = true, label = { Text("Search ghosts") }, modifier = Modifier.fillMaxWidth())
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (shown.isEmpty()) {
                        Text(
                            if (requireLocation) "No ghost with a location matches. Give a ghost a location from its page (Move), or use a place or a point." else "No ghost matches.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    shown.forEach { c ->
                        Row(
                            Modifier.fillMaxWidth().clickable(role = Role.Button) { onPick(c) }.padding(4.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            GhostThumbnail(c.obj, 44.dp)
                            Column(Modifier.weight(1f)) {
                                Text(c.title, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    listOfNotNull(if (c.coordinate != null) "Has a location" else "No location", if (c.placedInAr) "placed in AR" else null).joinToString(" · "),
                                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { GhostTextButton("Cancel", onDismiss) },
    )
}

@Composable
fun PlacePickerDialog(places: List<SavedLocation>, onDismiss: () -> Unit, onPick: (SavedLocation) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Choose a place") },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (places.isEmpty()) Text("You have no saved places yet. Save one from the Map (long-press) or Places.", style = MaterialTheme.typography.bodySmall)
                places.forEach { p ->
                    Text(p.label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) { onPick(p) }.padding(8.dp))
                }
            }
        },
        confirmButton = { GhostTextButton("Cancel", onDismiss) },
    )
}
