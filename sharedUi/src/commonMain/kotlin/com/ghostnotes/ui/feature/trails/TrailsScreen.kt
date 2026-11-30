package com.ghostnotes.ui.feature.trails

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.ghostnotes.shared.domain.trails.GhostTrail
import com.ghostnotes.shared.domain.trails.TrailEngine
import com.ghostnotes.shared.domain.trails.TrailKind
import com.ghostnotes.shared.domain.trails.TrailRepository
import com.ghostnotes.shared.domain.trails.TrailStats
import com.ghostnotes.ui.designsystem.CardTitle
import com.ghostnotes.ui.designsystem.DetailScreen
import com.ghostnotes.ui.designsystem.EmptyState
import com.ghostnotes.ui.designsystem.GhostCard
import com.ghostnotes.ui.designsystem.GhostIcons
import com.ghostnotes.ui.designsystem.GhostTheme
import com.ghostnotes.ui.designsystem.SecondaryButton
import com.ghostnotes.ui.designsystem.SectionLabel
import com.ghostnotes.ui.designsystem.StatusPill
import com.ghostnotes.ui.designsystem.Tone
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import org.koin.compose.viewmodel.koinViewModel

data class TrailCard(val trail: GhostTrail, val stopCount: Int, val stats: TrailStats, val activeFound: Int)

class TrailsViewModel(trails: TrailRepository) : ViewModel() {
    val cards: StateFlow<List<TrailCard>?> = combine(trails.observeTrails(), trails.observeAllStops(), trails.observeAllRuns(), trails.observeAllCheckins()) { ts, stops, runs, checkins ->
        ts.map { t ->
            val stats = TrailEngine.stats(t.id, runs, checkins)
            val active = stats.activeRun
            TrailCard(t, stops.count { it.trailId == t.id }, stats, if (active == null) 0 else checkins.count { it.runId == active.id && it.completedAt != null })
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
}

/** Every trail and treasure hunt, with progress, best times and replays. */
@Composable
fun TrailsScreen(
    onBack: () -> Unit,
    onNew: (TrailKind) -> Unit,
    onOpen: (String) -> Unit,
    onPlay: (String) -> Unit,
    vm: TrailsViewModel = koinViewModel(),
) {
    val cards by vm.cards.collectAsStateWithLifecycle()
    DetailScreen(title = "Trails & hunts", onBack = onBack) {
        Text(
            "Make your own journeys through real places: a trail of ordered stops with clues and instructions, or a treasure hunt whose next clue appears only when you reach the last stop.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton("New trail", { onNew(TrailKind.TRAIL) }, Modifier.weight(1f))
            SecondaryButton("New treasure hunt", { onNew(TrailKind.TREASURE_HUNT) }, Modifier.weight(1f))
        }
        val list = cards ?: return@DetailScreen
        if (list.isEmpty()) {
            EmptyState(GhostIcons.Trail, "No trails yet", "Create a trail through places you love, or hide a treasure hunt for your future self.")
            return@DetailScreen
        }
        val (playing, rest) = list.partition { it.stats.activeRun != null }
        if (playing.isNotEmpty()) {
            SectionLabel("In progress")
            playing.forEach { TrailRow(it, onOpen, onPlay) }
        }
        if (rest.isNotEmpty()) {
            SectionLabel("Your trails and hunts")
            rest.forEach { TrailRow(it, onOpen, onPlay) }
        }
    }
}

@Composable
private fun TrailRow(c: TrailCard, onOpen: (String) -> Unit, onPlay: (String) -> Unit) {
    GhostCard(onClick = { onOpen(c.trail.id) }) {
        TrailCoverArt(c.trail.cover, c.trail.kind, Modifier.fillMaxWidth().height(110.dp))
        CardTitle(if (c.trail.kind == TrailKind.TREASURE_HUNT) GhostIcons.Treasure else GhostIcons.Trail, c.trail.title)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusPill(TrailText.kind(c.trail.kind), if (c.trail.kind == TrailKind.TREASURE_HUNT) Tone.WARNING else Tone.INFO)
            Text("${c.stopCount} stop${if (c.stopCount == 1) "" else "s"}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val s = c.stats
        if (s.activeRun != null && c.stopCount > 0) {
            LinearProgressIndicator(progress = { c.activeFound.toFloat() / c.stopCount }, modifier = Modifier.fillMaxWidth())
            Text("${c.activeFound} of ${c.stopCount} found", style = MaterialTheme.typography.bodySmall, color = GhostTheme.colors.info)
            SecondaryButton("Continue", { onPlay(c.trail.id) }, Modifier.fillMaxWidth())
        } else {
            val line = buildList {
                if (s.completedRuns > 0) add("Completed ${s.completedRuns}×")
                s.bestTimeMs?.let { add("best ${TrailText.duration(it)}") }
                if (s.runs == 0) add("Not played yet")
            }.joinToString(" · ")
            Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
