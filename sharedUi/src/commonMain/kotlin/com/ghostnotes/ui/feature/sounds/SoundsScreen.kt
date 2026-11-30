package com.ghostnotes.ui.feature.sounds

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.core.getOrThrow
import com.ghostnotes.shared.domain.creative.AudioPrograms
import com.ghostnotes.shared.domain.creative.Waveform
import com.ghostnotes.shared.domain.model.Audio
import com.ghostnotes.shared.domain.model.AudioClip
import com.ghostnotes.shared.domain.model.ClipKind
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.repository.GhostObjectRepository
import com.ghostnotes.shared.domain.repository.MediaRepository
import com.ghostnotes.shared.domain.special.Concealment
import com.ghostnotes.shared.domain.special.Concealments
import com.ghostnotes.shared.platform.AudioPlayerFactory
import com.ghostnotes.shared.platform.PlayerState
import com.ghostnotes.shared.platform.PlayerStatus
import com.ghostnotes.shared.platform.ProgramPlayer
import com.ghostnotes.ui.designsystem.DetailScreen
import com.ghostnotes.ui.designsystem.EmptyState
import com.ghostnotes.ui.designsystem.GhostCard
import com.ghostnotes.ui.designsystem.GhostIcons
import com.ghostnotes.ui.designsystem.GhostTextButton
import com.ghostnotes.ui.designsystem.GhostTheme
import com.ghostnotes.ui.feature.studio.ChoiceChips
import com.ghostnotes.ui.render.drawWaveform
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel

/** One recording, wherever it lives. */
data class SoundItem(val obj: GhostObject, val clip: AudioClip, val index: Int, val clipsInGhost: Int) {
    val key: String get() = "${obj.id.value}/${clip.id}"
    val lengthMs: Long get() = AudioPrograms.clipLengthMs(clip)
    val title: String get() = clip.name.ifBlank { if (clipsInGhost > 1) "Clip ${index + 1}" else obj.title }
}

enum class SoundKindFilter { ALL, VOICE, AMBIENT }
enum class SoundSort { NEWEST, LONGEST, NAME }

data class SoundsQuery(val text: String = "", val kind: SoundKindFilter = SoundKindFilter.ALL, val sort: SoundSort = SoundSort.NEWEST)

/**
 * Phase 8 audio organisation: every recording of every audio ghost in one list, to filter (voice / ambient), sort
 * (newest, longest, name), search and play. Sealed, secret and password-protected ghosts are left out.
 */
class SoundsViewModel(objects: GhostObjectRepository, private val media: MediaRepository, playerFactory: AudioPlayerFactory) : ViewModel() {
    private val _query = MutableStateFlow(SoundsQuery())
    val query: StateFlow<SoundsQuery> = _query.asStateFlow()
    private val player = ProgramPlayer(playerFactory, viewModelScope) { id -> runCatching { media.absolutePath(media.get(id).getOrThrow()) }.getOrNull() }
    val playerState: StateFlow<PlayerState> = player.state
    private val _playing = MutableStateFlow<String?>(null)
    val playing: StateFlow<String?> = _playing.asStateFlow()

    val items: StateFlow<List<SoundItem>?> = combine(objects.observeActive(), _query) { objs, q ->
        val now = kotlin.time.Clock.System.now().toEpochMilliseconds()
        val all = objs.filter { it.content is Audio && !it.isArchived && Concealments.of(it, now) == Concealment.NONE }.flatMap { o ->
            val clips = (o.content as Audio).allClips
            clips.mapIndexed { i, c -> SoundItem(o, c, i, clips.size) }
        }
        val words = q.text.trim().lowercase().split(' ').filter { it.isNotEmpty() }
        all.filter { s ->
            (q.kind == SoundKindFilter.ALL || (q.kind == SoundKindFilter.AMBIENT) == (s.clip.kind == ClipKind.AMBIENT)) &&
                words.all { w -> s.title.lowercase().contains(w) || s.obj.title.lowercase().contains(w) }
        }.let { list ->
            when (q.sort) {
                SoundSort.NEWEST -> list.sortedByDescending { maxOf(it.clip.recordedAtMs, it.obj.createdAt.toEpochMilliseconds()) }
                SoundSort.LONGEST -> list.sortedByDescending { it.lengthMs }
                SoundSort.NAME -> list.sortedBy { it.title.lowercase() }
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun setQuery(f: (SoundsQuery) -> SoundsQuery) = _query.update(f)

    fun toggle(item: SoundItem) = viewModelScope.launch {
        if (_playing.value != item.key) {
            player.pause()
            if (player.load(listOf(item.clip), 1f, false, item.key) !is AppResult.Ok) return@launch
            _playing.value = item.key
        }
        player.toggle()
    }

    override fun onCleared() { player.release(); super.onCleared() }
}

@Composable
fun SoundsScreen(onBack: () -> Unit, onOpenObject: (GhostId) -> Unit, vm: SoundsViewModel = koinViewModel()) {
    val items by vm.items.collectAsStateWithLifecycle()
    val q by vm.query.collectAsStateWithLifecycle()
    val play by vm.playerState.collectAsStateWithLifecycle()
    val playing by vm.playing.collectAsStateWithLifecycle()
    DetailScreen(title = "Sounds", onBack = onBack) {
        Text("Every recording in your audio ghosts. Ambient recordings capture places; voice recordings, words.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(q.text, { t -> vm.setQuery { it.copy(text = t.take(80)) } }, label = { Text("Search sounds") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        ChoiceChips(SoundKindFilter.entries, q.kind, { when (it) { SoundKindFilter.ALL -> "All"; SoundKindFilter.VOICE -> "Voice"; SoundKindFilter.AMBIENT -> "Ambient" } }, { k -> vm.setQuery { it.copy(kind = k) } })
        ChoiceChips(SoundSort.entries, q.sort, { when (it) { SoundSort.NEWEST -> "Newest"; SoundSort.LONGEST -> "Longest"; SoundSort.NAME -> "Name" } }, { s -> vm.setQuery { it.copy(sort = s) } })
        val list = items ?: return@DetailScreen
        if (list.isEmpty()) {
            EmptyState(GhostIcons.Audio, "No sounds", if (q.text.isNotBlank() || q.kind != SoundKindFilter.ALL) "Nothing matches." else "Record something in Create → Audio.")
            return@DetailScreen
        }
        Text("${list.size} recording${if (list.size == 1) "" else "s"} · ${Waveform.formatDuration(list.sumOf { it.lengthMs })}", style = GhostTheme.text.mono, color = MaterialTheme.colorScheme.onSurfaceVariant)
        list.forEach { s ->
            val mine = playing == s.key
            GhostCard {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(if (s.clip.kind == ClipKind.AMBIENT) GhostIcons.Waves else GhostIcons.Microphone, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                    Column(Modifier.weight(1f)) {
                        Text(s.title, style = MaterialTheme.typography.titleSmall)
                        Text("${Waveform.formatDuration(s.lengthMs)} · in “${s.obj.title}”", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = { vm.toggle(s) }) {
                        Icon(if (mine && play.status == PlayerStatus.PLAYING) GhostIcons.Pause else GhostIcons.Play, contentDescription = (if (mine && play.status == PlayerStatus.PLAYING) "Pause " else "Play ") + s.title)
                    }
                }
                val progress = if (mine && (play.status == PlayerStatus.PLAYING || play.status == PlayerStatus.PAUSED)) (play.positionMs.toFloat() / s.lengthMs.coerceAtLeast(1)).coerceIn(0f, 1f) else -1f
                val accent = MaterialTheme.colorScheme.primary
                Canvas(Modifier.fillMaxWidth().height(28.dp).semantics { contentDescription = "Waveform of ${s.title}" }) {
                    drawWaveform(Waveform.downsample(AudioPrograms.overview(Audio(s.clip.assetId, s.clip.mimeType, s.clip.durationMs, clips = listOf(s.clip)), 96), 48), accent, progress = progress)
                }
                GhostTextButton("Open ghost", { onOpenObject(s.obj.id) })
            }
        }
    }
}
