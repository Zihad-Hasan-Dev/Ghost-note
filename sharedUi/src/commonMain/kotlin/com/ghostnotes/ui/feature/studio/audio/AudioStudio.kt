package com.ghostnotes.ui.feature.studio.audio

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.creative.Waveform
import com.ghostnotes.shared.domain.model.Audio
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.model.MediaKind
import com.ghostnotes.shared.domain.model.ObjectStyle
import com.ghostnotes.shared.domain.repository.DraftMedia
import com.ghostnotes.shared.domain.repository.GhostDraft
import com.ghostnotes.shared.platform.AppPermission
import com.ghostnotes.shared.platform.AudioPlayerFactory
import com.ghostnotes.shared.platform.AudioRecorder
import com.ghostnotes.shared.platform.LocalFiles
import com.ghostnotes.shared.platform.PermissionController
import com.ghostnotes.shared.platform.PermissionStatus
import com.ghostnotes.shared.platform.PlayerState
import com.ghostnotes.shared.platform.PlayerStatus
import com.ghostnotes.shared.platform.RecorderState
import com.ghostnotes.shared.platform.RecorderStatus
import com.ghostnotes.shared.platform.Recording
import com.ghostnotes.ui.designsystem.GhostIcons
import com.ghostnotes.ui.designsystem.GhostTheme
import com.ghostnotes.ui.designsystem.SecondaryButton
import com.ghostnotes.ui.feature.studio.DetailsPanel
import com.ghostnotes.ui.feature.studio.StudioSaver
import com.ghostnotes.ui.feature.studio.StudioScaffold
import com.ghostnotes.ui.feature.studio.StudioViewModel
import com.ghostnotes.ui.feature.studio.StylePanel
import com.ghostnotes.ui.media.MediaLoader
import com.ghostnotes.ui.render.AudioCard
import com.ghostnotes.ui.render.drawWaveform
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf
import kotlin.math.abs

data class AudioUi(
    val durationMs: Long = 0,
    val trimStartMs: Long = 0,
    val trimEndMs: Long = 0,
    val waveform: List<Float> = emptyList(),
    /** Rolling input levels shown while recording. */
    val liveLevels: List<Float> = emptyList(),
    val hasAudio: Boolean = false,
    val micBlocked: Boolean = false,
) {
    val trimmed: Long get() = (trimEndMs - trimStartMs).coerceAtLeast(0)
}

class AudioStudioViewModel(
    objectId: String,
    saver: StudioSaver,
    private val recorder: AudioRecorder,
    playerFactory: AudioPlayerFactory,
    private val loader: MediaLoader,
    private val permissions: PermissionController,
) : StudioViewModel(objectId, saver, GhostObjectType.AUDIO) {
    private val player = playerFactory.create()
    val recorderState: StateFlow<RecorderState> = recorder.state
    val playerState: StateFlow<PlayerState> = player.state
    val canPause: Boolean get() = recorder.canPause

    private val _ui = MutableStateFlow(AudioUi())
    val ui: StateFlow<AudioUi> = _ui.asStateFlow()

    private var recording: Recording? = null
    private var savedAudioId: String? = null
    private var savedMime = "audio/mp4"

    init {
        setContentReady(false)
        start(ObjectStyle(cornerRadius = 20f, glowColor = 0xFF8EB89D, glowIntensity = 0.35f))
        viewModelScope.launch {
            recorder.state.collect { s ->
                if (s.status == RecorderStatus.RECORDING) _ui.update { it.copy(liveLevels = (it.liveLevels + s.level).takeLast(LIVE_BARS)) }
            }
        }
    }

    override suspend fun onLoad(obj: GhostObject): AppResult<Unit> {
        val c = obj.content as? Audio ?: return AppResult.Err(AppError.Validation("This is not an audio recording"))
        val path = when (val r = loader.absolutePath(c.audioAssetId)) { is AppResult.Ok -> r.value; is AppResult.Err -> return r }
        when (val r = player.load(path)) { is AppResult.Err -> return r; else -> Unit }
        player.setWindow(c.trimStartMs, c.trimEndMs)
        savedAudioId = c.audioAssetId
        savedMime = c.mimeType
        _ui.value = AudioUi(c.durationMs, c.trimStartMs, c.trimEndMs, c.waveform, hasAudio = true)
        setContentReady(true)
        return AppResult.Ok(Unit)
    }

    fun startRecording() = viewModelScope.launch {
        player.pause()
        val status = permissions.status(AppPermission.MICROPHONE).let { if (it.isGranted) it else permissions.request(AppPermission.MICROPHONE) }
        if (!status.isGranted) {
            _ui.update { it.copy(micBlocked = status == PermissionStatus.DENIED_PERMANENTLY || status == PermissionStatus.RESTRICTED) }
            _save.update { it.copy(error = "Microphone permission is needed to record. You can allow it in Settings.") }
            return@launch
        }
        _ui.update { it.copy(liveLevels = emptyList(), micBlocked = false) }
        when (val r = recorder.start()) {
            is AppResult.Err -> _save.update { it.copy(error = r.error.message) }
            is AppResult.Ok -> markDirty()
        }
    }

    fun pauseRecording() { recorder.pause() }
    fun resumeRecording() { recorder.resume() }

    fun stopRecording() = viewModelScope.launch {
        when (val r = recorder.stop()) {
            is AppResult.Err -> _save.update { it.copy(error = r.error.message) }
            is AppResult.Ok -> {
                recording?.let { LocalFiles.delete(it.path) }
                val rec = r.value
                recording = rec
                savedAudioId = null
                when (val load = player.load(rec.path)) {
                    is AppResult.Err -> _save.update { it.copy(error = load.error.message) }
                    is AppResult.Ok -> Unit
                }
                val duration = (player.state.value.durationMs.takeIf { it > 0 } ?: rec.durationMs)
                _ui.update { it.copy(durationMs = duration, trimStartMs = 0, trimEndMs = duration, waveform = Waveform.downsample(rec.levels, WAVEFORM_BARS), hasAudio = true, liveLevels = emptyList()) }
                setContentReady(true)
                markDirty()
            }
        }
    }

    /** Throws away the current recording so a new one can be made. A saved recording stays until you save. */
    fun recordAgain() {
        player.release()
        recording?.let { LocalFiles.delete(it.path) }
        recording = null
        _ui.update { AudioUi() }
        setContentReady(false)
        markDirty()
    }

    /**
     * The app left the screen. Android stops microphone access for background apps (and iOS would
     * need a background audio mode), so a recording is paused rather than silently capturing nothing.
     * The user resumes it when they come back. Playback pauses too.
     */
    fun onBackground() {
        if (recorder.state.value.status == RecorderStatus.RECORDING) {
            recorder.pause()
            _save.update { it.copy(status = "Recording paused because Ghost Notes left the screen. Resume to continue.") }
        }
        if (player.state.value.status == PlayerStatus.PLAYING) player.pause()
    }

    fun togglePlay() {
        if (player.state.value.status == PlayerStatus.PLAYING) player.pause() else player.play()
    }

    fun seekFraction(f: Float) {
        val d = _ui.value.durationMs
        player.seekTo((f.coerceIn(0f, 1f) * d).toLong())
    }

    fun setTrim(startMs: Long, endMs: Long) {
        val d = _ui.value.durationMs
        val minLen = Audio.MIN_TRIMMED_MS.coerceAtMost(d)
        val s = startMs.coerceIn(0, (d - minLen).coerceAtLeast(0))
        val e = endMs.coerceIn(s + minLen, d)
        _ui.update { it.copy(trimStartMs = s, trimEndMs = e) }
        player.setWindow(s, e)
        markDirty()
    }

    fun resetTrim() = setTrim(0, _ui.value.durationMs)

    override suspend fun buildDraft(title: String, description: String, style: ObjectStyle): AppResult<GhostDraft> {
        val u = _ui.value
        if (!u.hasAudio) return AppResult.Err(AppError.Validation("Record something first"))
        val media = mutableListOf<DraftMedia>()
        val (assetId, mime) = savedAudioId?.let { it to savedMime } ?: run {
            val rec = recording ?: return AppResult.Err(AppError.Storage("The recording is missing"))
            val bytes = withContext(saver.dispatchers.io) { LocalFiles.readBytes(rec.path) }
            media += DraftMedia("new:audio", MediaKind.AUDIO, bytes, rec.mimeType, rec.extension)
            "new:audio" to rec.mimeType
        }
        val content = Audio(assetId, mime, u.durationMs, u.trimStartMs, u.trimEndMs, u.waveform)
        return AppResult.Ok(GhostDraft(GhostObjectType.AUDIO, title, description, content, style, media))
    }

    override fun onCleared() {
        if (recorder.state.value.status == RecorderStatus.RECORDING || recorder.state.value.status == RecorderStatus.PAUSED) recorder.discard()
        player.release()
        // A recording that was never saved is deleted; a saved one now lives in the media store.
        if (save.value.savedId == null) recording?.let { LocalFiles.delete(it.path) }
        super.onCleared()
    }

    companion object {
        const val WAVEFORM_BARS = 120
        const val LIVE_BARS = 64
    }
}

private val tabs = listOf("Record", "Style", "Details")

@Composable
fun AudioStudioScreen(objectId: String, onClose: () -> Unit, onSaved: (GhostId) -> Unit, vm: AudioStudioViewModel = koinViewModel(key = "audio-$objectId") { parametersOf(objectId) }) {
    val save by vm.save.collectAsStateWithLifecycle()
    val ui by vm.ui.collectAsStateWithLifecycle()
    val rec by vm.recorderState.collectAsStateWithLifecycle()
    val play by vm.playerState.collectAsStateWithLifecycle()
    val style by vm.style.collectAsStateWithLifecycle()
    val presets by vm.presets.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val recording = rec.status == RecorderStatus.RECORDING || rec.status == RecorderStatus.PAUSED
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { vm.onBackground() }

    StudioScaffold(
        title = if (save.isEdit) "Edit audio" else "New audio",
        save = save.copy(contentReady = save.contentReady && !recording),
        tabs = tabs,
        selectedTab = tab,
        onTab = { tab = it },
        onClose = onClose,
        onSave = { vm.save() },
        onSaveWithoutLocation = { vm.save(forceWithoutLocation = true) },
        onSaved = onSaved,
        preview = {
            Column(Modifier.fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                when {
                    recording -> RecordingView(rec, ui, vm)
                    ui.hasAudio -> {
                        val progress = if (ui.durationMs > 0) play.positionMs.toFloat() / ui.durationMs else 0f
                        AudioCard(save.title.ifBlank { "Recording" }, Audio("", "", ui.durationMs, ui.trimStartMs, ui.trimEndMs, ui.waveform), style,
                            progress = if (play.status == PlayerStatus.PLAYING || play.status == PlayerStatus.PAUSED) ((play.positionMs - ui.trimStartMs).toFloat() / ui.trimmed.coerceAtLeast(1)).coerceIn(0f, 1f) else -1f)
                        TrimEditor(ui, progress, vm)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            BigButton(if (play.status == PlayerStatus.PLAYING) GhostIcons.Pause else GhostIcons.Play, if (play.status == PlayerStatus.PLAYING) "Pause" else "Play", vm::togglePlay)
                            Text("${Waveform.formatDuration((play.positionMs - ui.trimStartMs).coerceAtLeast(0))} / ${Waveform.formatDuration(ui.trimmed)}", style = GhostTheme.text.mono)
                        }
                        play.error?.let { Text(it, color = GhostTheme.colors.danger, style = MaterialTheme.typography.bodySmall) }
                    }
                    else -> {
                        Text("Tap to start recording", style = MaterialTheme.typography.titleMedium)
                        BigButton(GhostIcons.Record, "Start recording", vm::startRecording, danger = true)
                        Text("Up to ${Audio.MAX_RECORDING_MS / 60_000} minutes. Recordings stay on this device.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        },
    ) {
        when (tabs[tab]) {
            "Record" -> {
                if (ui.hasAudio && !recording) {
                    Text("Drag the handles under the waveform to trim. Trimming keeps the original, so you can change it later.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("Recording ${Waveform.formatDuration(ui.durationMs)} · kept ${Waveform.formatDuration(ui.trimStartMs)}–${Waveform.formatDuration(ui.trimEndMs)}", style = GhostTheme.text.mono)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SecondaryButton("Reset trim", vm::resetTrim, Modifier.weight(1f))
                        SecondaryButton("Record again", vm::recordAgain, Modifier.weight(1f))
                    }
                } else if (recording) {
                    Text(if (rec.status == RecorderStatus.PAUSED) "Paused. Resume to continue the same recording." else "Recording…", style = MaterialTheme.typography.bodyMedium)
                } else {
                    Text("Press the red button to record with the microphone.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            "Style" -> StylePanel(style, vm::setStyle, presets, { vm.savePreset(it) }, { vm.deletePreset(it) })
            else -> DetailsPanel(save, vm::onTitle, vm::onDescription, vm::onAttachLocation)
        }
    }
}

@Composable
private fun BigButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit, danger: Boolean = false) {
    FilledIconButton(
        onClick = onClick,
        modifier = Modifier.size(72.dp).semantics { contentDescription = label },
        colors = IconButtonDefaults.filledIconButtonColors(containerColor = if (danger) GhostTheme.colors.danger else MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.background),
    ) { Icon(icon, contentDescription = null, modifier = Modifier.size(32.dp)) }
}

@Composable
private fun RecordingView(rec: RecorderState, ui: AudioUi, vm: AudioStudioViewModel) {
    val paused = rec.status == RecorderStatus.PAUSED
    val level by animateFloatAsState(rec.level, label = "level")
    Box(Modifier.size(14.dp).clip(CircleShape).background(if (paused) GhostTheme.colors.warning else GhostTheme.colors.danger.copy(alpha = 0.5f + 0.5f * level)))
    Text(Waveform.formatDuration(rec.elapsedMs), style = MaterialTheme.typography.displaySmall)
    Canvas(Modifier.fillMaxWidth().height(72.dp).semantics { contentDescription = "Input level" }) {
        val bars = ui.liveLevels
        drawWaveform(bars + List((AudioStudioViewModel.LIVE_BARS - bars.size).coerceAtLeast(0)) { 0f }, Color(0xFFE0877C))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
        if (vm.canPause) BigButton(if (paused) GhostIcons.Record else GhostIcons.Pause, if (paused) "Resume recording" else "Pause recording", if (paused) vm::resumeRecording else vm::pauseRecording)
        BigButton(GhostIcons.Stop, "Stop recording", { vm.stopRecording() }, danger = true)
    }
}

private enum class TrimDrag { START, END, SEEK }

/** The full waveform with two trim handles and the playhead. Tap to seek; drag a handle to trim. */
@Composable
private fun TrimEditor(ui: AudioUi, progress: Float, vm: AudioStudioViewModel) {
    val current by rememberUpdatedState(ui)
    var drag by remember { mutableStateOf<TrimDrag?>(null) }
    val accent = MaterialTheme.colorScheme.primary
    Canvas(
        Modifier.fillMaxWidth().height(96.dp)
            .semantics { contentDescription = "Waveform. Drag the handles to trim." }
            .pointerInput(Unit) {
                detectTapGestures { p -> vm.seekFraction(p.x / size.width) }
            }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { p ->
                        val u = current
                        val d = u.durationMs.coerceAtLeast(1)
                        val sx = u.trimStartMs.toFloat() / d * size.width
                        val ex = u.trimEndMs.toFloat() / d * size.width
                        drag = when {
                            abs(p.x - sx) < 40.dp.toPx() && abs(p.x - sx) <= abs(p.x - ex) -> TrimDrag.START
                            abs(p.x - ex) < 40.dp.toPx() -> TrimDrag.END
                            else -> TrimDrag.SEEK
                        }
                    },
                    onDragEnd = { drag = null },
                ) { change, _ ->
                    change.consume()
                    val u = current
                    val ms = (change.position.x / size.width).coerceIn(0f, 1f) * u.durationMs
                    when (drag) {
                        TrimDrag.START -> vm.setTrim(ms.toLong(), u.trimEndMs)
                        TrimDrag.END -> vm.setTrim(u.trimStartMs, ms.toLong())
                        else -> vm.seekFraction(change.position.x / size.width)
                    }
                }
            },
    ) {
        val d = ui.durationMs.coerceAtLeast(1).toFloat()
        val ws = ui.trimStartMs / d
        val we = ui.trimEndMs / d
        drawWaveform(ui.waveform, accent, windowStart = ws, windowEnd = we, progress = progress)
        listOf(ws, we).forEach { f ->
            val x = f * size.width
            drawLine(Color.White, Offset(x, 0f), Offset(x, size.height), strokeWidth = 3.dp.toPx())
            drawCircle(Color.White, 7.dp.toPx(), Offset(x, size.height - 7.dp.toPx()))
        }
        if (progress in 0f..1f) drawLine(Color(0xFFF2C94C), Offset(progress * size.width, 0f), Offset(progress * size.width, size.height), strokeWidth = 2.dp.toPx())
    }
}
