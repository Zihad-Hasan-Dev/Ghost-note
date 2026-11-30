package com.ghostnotes.ui.feature.studio.audio

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.creative.AudioPrograms
import com.ghostnotes.shared.domain.creative.Waveform
import com.ghostnotes.shared.domain.model.Audio
import com.ghostnotes.shared.domain.model.AudioClip
import com.ghostnotes.shared.domain.model.AudioMarker
import com.ghostnotes.shared.domain.model.ClipKind
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.model.MediaKind
import com.ghostnotes.shared.domain.model.ObjectStyle
import com.ghostnotes.shared.domain.model.TimeRange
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
import com.ghostnotes.shared.platform.ProgramPlayer
import com.ghostnotes.shared.platform.RecorderState
import com.ghostnotes.shared.platform.RecorderStatus
import com.ghostnotes.shared.platform.RecordingMode
import com.ghostnotes.ui.designsystem.GhostIcons
import com.ghostnotes.ui.designsystem.GhostTextButton
import com.ghostnotes.ui.designsystem.GhostTheme
import com.ghostnotes.ui.designsystem.SecondaryButton
import com.ghostnotes.ui.designsystem.SectionLabel
import com.ghostnotes.ui.designsystem.ToggleRow
import com.ghostnotes.ui.feature.studio.ChoiceChips
import com.ghostnotes.ui.feature.studio.DetailsPanel
import com.ghostnotes.ui.feature.studio.LabeledSlider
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
import kotlin.math.roundToInt
import kotlin.uuid.Uuid

data class AudioUi(
    val clips: List<AudioClip> = emptyList(),
    val selectedId: String? = null,
    val markers: List<AudioMarker> = emptyList(),
    val speed: Float = 1f,
    val loop: Boolean = false,
    /** Rolling input levels shown while recording. */
    val liveLevels: List<Float> = emptyList(),
    val micBlocked: Boolean = false,
    val mode: RecordingMode = RecordingMode.VOICE,
    /** The range chosen for "Cut", in the selected clip's recording time. */
    val cutRange: TimeRange? = null,
) {
    val hasAudio: Boolean get() = clips.isNotEmpty()
    val selected: AudioClip? get() = clips.firstOrNull { it.id == selectedId } ?: clips.firstOrNull()
    val selectedIndex: Int get() = clips.indexOfFirst { it.id == selected?.id }
    val totalMs: Long get() = clips.sumOf { AudioPrograms.clipLengthMs(it) }
    val asAudio: Audio? get() = if (clips.isEmpty()) null else AudioPrograms.compose(clips, markers, speed, loop)
}

/**
 * The audio studio. Phase 2: record (pause/resume), trim, play. Phase 8: several recordings in one ghost (voice or
 * ambient), each split, cut, trimmed, turned up or down and faded; reordered, renamed and duplicated; markers;
 * playback speed and looping. Every edit is non-destructive: the recordings themselves are never changed.
 */
class AudioStudioViewModel(
    objectId: String,
    saver: StudioSaver,
    private val recorder: AudioRecorder,
    playerFactory: AudioPlayerFactory,
    private val loader: MediaLoader,
    private val permissions: PermissionController,
) : StudioViewModel(objectId, saver, GhostObjectType.AUDIO) {
    /** Recordings made in this session, by their draft key ("new:…"), until they are saved. */
    private val newFiles = HashMap<String, String>()
    private val program = ProgramPlayer(playerFactory, viewModelScope) { assetId ->
        newFiles[assetId] ?: (loader.absolutePath(assetId) as? AppResult.Ok)?.value
    }
    val recorderState: StateFlow<RecorderState> = recorder.state
    val playerState: StateFlow<PlayerState> = program.state
    val canPause: Boolean get() = recorder.canPause

    private val _ui = MutableStateFlow(AudioUi())
    val ui: StateFlow<AudioUi> = _ui.asStateFlow()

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
        _ui.value = AudioUi(clips = c.allClips, selectedId = c.allClips.first().id, markers = c.markers, speed = c.speed, loop = c.loop)
        when (val r = reload()) { is AppResult.Err -> return r; else -> Unit }
        setContentReady(true)
        return AppResult.Ok(Unit)
    }

    private fun newId() = Uuid.random().toString()

    /** Reloads the timeline into the player after an edit, keeping the position. */
    private suspend fun reload(): AppResult<Long> {
        val u = _ui.value
        if (u.clips.isEmpty()) { program.release(); return AppResult.Ok(0) }
        val pos = program.state.value.positionMs
        val r = program.load(u.clips, u.speed, u.loop, key = newId())
        if (r is AppResult.Ok && pos > 0) program.seekTo(pos.coerceAtMost(r.value))
        return r
    }

    private fun edit(transform: (AudioUi) -> AudioUi) {
        _ui.update(transform)
        markDirty()
        setContentReady(_ui.value.hasAudio)
        viewModelScope.launch { reload() }
    }

    private fun editClip(id: String? = _ui.value.selected?.id, f: (AudioClip) -> AudioClip) = edit { u -> u.copy(clips = u.clips.map { if (it.id == id) f(it) else it }) }

    // ───────────── recording

    fun setMode(m: RecordingMode) = _ui.update { it.copy(mode = m) }

    fun startRecording() = viewModelScope.launch {
        program.pause()
        if (_ui.value.clips.size >= Audio.MAX_CLIPS) { _save.update { it.copy(error = "An audio ghost can hold up to ${Audio.MAX_CLIPS} recordings") }; return@launch }
        val status = permissions.status(AppPermission.MICROPHONE).let { if (it.isGranted) it else permissions.request(AppPermission.MICROPHONE) }
        if (!status.isGranted) {
            _ui.update { it.copy(micBlocked = status == PermissionStatus.DENIED_PERMANENTLY || status == PermissionStatus.RESTRICTED) }
            _save.update { it.copy(error = "Microphone permission is needed to record. You can allow it in Settings.") }
            return@launch
        }
        _ui.update { it.copy(liveLevels = emptyList(), micBlocked = false) }
        when (val r = recorder.start(_ui.value.mode)) {
            is AppResult.Err -> _save.update { it.copy(error = r.error.message) }
            is AppResult.Ok -> markDirty()
        }
    }

    fun pauseRecording() { recorder.pause() }
    fun resumeRecording() { recorder.resume() }

    /** Stops and adds the recording as a new clip at the end. */
    fun stopRecording() = viewModelScope.launch {
        when (val r = recorder.stop()) {
            is AppResult.Err -> _save.update { it.copy(error = r.error.message) }
            is AppResult.Ok -> {
                val rec = r.value
                val id = newId()
                val key = "${DraftMedia.NEW_PREFIX}audio-$id"
                newFiles[key] = rec.path
                val ambient = _ui.value.mode == RecordingMode.AMBIENT
                val n = _ui.value.clips.count { (it.kind == ClipKind.AMBIENT) == ambient } + 1
                val clip = AudioClip(
                    id = id, assetId = key, mimeType = rec.mimeType, durationMs = rec.durationMs,
                    name = if (ambient) "Ambient $n" else "Recording $n",
                    waveform = Waveform.downsample(rec.levels, WAVEFORM_BARS), kind = if (ambient) ClipKind.AMBIENT else ClipKind.VOICE,
                    recordedAtMs = kotlin.time.Clock.System.now().toEpochMilliseconds(),
                )
                edit { it.copy(clips = it.clips + clip, selectedId = id, liveLevels = emptyList(), loop = if (ambient && it.clips.isEmpty()) true else it.loop) }
            }
        }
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
        if (program.state.value.status == PlayerStatus.PLAYING) program.pause()
    }

    // ───────────── playback

    fun togglePlay() = program.toggle()
    fun seekFraction(f: Float) = program.seekTo((f.coerceIn(0f, 1f) * _ui.value.totalMs).toLong())
    fun seekTo(ms: Long) = program.seekTo(ms)
    fun setSpeed(s: Float) { _ui.update { it.copy(speed = s) }; program.setSpeed(s); markDirty() }
    fun setLoop(l: Boolean) { _ui.update { it.copy(loop = l) }; program.setLoop(l); markDirty() }

    // ───────────── clips

    fun selectClip(id: String) = _ui.update { it.copy(selectedId = id, cutRange = null) }

    fun deleteClip(id: String) = edit { u ->
        u.clips.firstOrNull { it.id == id }?.assetId?.let { key -> if (key.startsWith(DraftMedia.NEW_PREFIX) && u.clips.count { it.assetId == key } == 1) newFiles.remove(key)?.let(LocalFiles::delete) }
        val rest = u.clips.filterNot { it.id == id }
        u.copy(clips = rest, selectedId = rest.firstOrNull()?.id, cutRange = null, markers = if (rest.isEmpty()) emptyList() else u.markers)
    }

    fun duplicateClip(id: String) = edit { u ->
        if (u.clips.size >= Audio.MAX_CLIPS) return@edit u
        val i = u.clips.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return@edit u
        val c = u.clips[i]
        val copy = c.copy(id = newId(), name = (c.name.ifBlank { "Clip" } + " copy").take(AudioPrograms.NAME_MAX))
        u.copy(clips = u.clips.toMutableList().also { it.add(i + 1, copy) }, selectedId = copy.id)
    }

    fun moveClip(id: String, up: Boolean) = edit { u ->
        val i = u.clips.indexOfFirst { it.id == id }
        val j = if (up) i - 1 else i + 1
        if (i < 0 || j !in u.clips.indices) u else u.copy(clips = u.clips.toMutableList().also { val t = it[i]; it[i] = it[j]; it[j] = t })
    }

    fun renameClip(id: String, name: String) = editClip(id) { it.copy(name = name.trim().take(AudioPrograms.NAME_MAX)) }
    fun setClipKind(id: String, kind: ClipKind) = editClip(id) { it.copy(kind = kind) }

    fun setTrim(startMs: Long, endMs: Long) = editClip { c ->
        val minLen = Audio.MIN_TRIMMED_MS.coerceAtMost(c.durationMs)
        val s = startMs.coerceIn(0, (c.durationMs - minLen).coerceAtLeast(0))
        val e = endMs.coerceIn(s + minLen, c.durationMs)
        c.copy(trimStartMs = s, trimEndMs = e, cuts = c.cuts.filter { it.endMs > s && it.startMs < e })
    }

    fun resetTrim() = editClip { it.copy(trimStartMs = 0, trimEndMs = it.durationMs, cuts = emptyList()) }

    /** Splits the selected clip at the playhead (it must be inside that clip). */
    fun splitAtPlayhead() {
        val u = _ui.value
        val i = u.selectedIndex.takeIf { it >= 0 } ?: return
        val at = AudioPrograms.programToClip(u.clips, i, program.state.value.positionMs)
            ?: run { _save.update { it.copy(error = "Move the playhead into “${u.clips[i].name}” first (tap the waveform)") }; return }
        val (a, b) = AudioPrograms.split(u.clips[i], at, newId()) ?: run { _save.update { it.copy(error = "Too close to the edge to split") }; return }
        edit { it.copy(clips = it.clips.toMutableList().also { l -> l[i] = a; l.add(i + 1, b) }, selectedId = b.id) }
    }

    fun setCutRange(r: TimeRange?) = _ui.update { it.copy(cutRange = r) }

    fun applyCut() {
        val r = _ui.value.cutRange ?: return
        val c = _ui.value.selected ?: return
        val next = AudioPrograms.cut(c, r) ?: run { _save.update { it.copy(error = "That cut would leave too little, or is too short") }; return }
        editClip(c.id) { next }
        _ui.update { it.copy(cutRange = null) }
    }

    fun restoreCut(index: Int) = editClip { it.copy(cuts = it.cuts.filterIndexed { i, _ -> i != index }) }
    fun setGain(g: Float) = editClip { it.copy(gain = g.coerceIn(0f, 1f)) }
    fun setFadeIn(ms: Long) = editClip { it.copy(fadeInMs = ms.coerceAtLeast(0)) }
    fun setFadeOut(ms: Long) = editClip { it.copy(fadeOutMs = ms.coerceAtLeast(0)) }

    // ───────────── markers

    fun addMarker(label: String) {
        val u = _ui.value
        if (u.markers.size >= Audio.MAX_MARKERS) return
        val at = program.state.value.positionMs.coerceIn(0, u.totalMs)
        edit { it.copy(markers = (it.markers + AudioMarker(newId(), at, label.trim().ifBlank { "Marker ${it.markers.size + 1}" }.take(AudioPrograms.NAME_MAX))).sortedBy { m -> m.atMs }) }
    }

    fun renameMarker(id: String, label: String) = edit { u -> u.copy(markers = u.markers.map { if (it.id == id) it.copy(label = label.trim().take(AudioPrograms.NAME_MAX).ifBlank { it.label }) else it }) }
    fun deleteMarker(id: String) = edit { u -> u.copy(markers = u.markers.filterNot { it.id == id }) }

    override suspend fun buildDraft(title: String, description: String, style: ObjectStyle): AppResult<GhostDraft> {
        val u = _ui.value
        if (!u.hasAudio) return AppResult.Err(AppError.Validation("Record something first"))
        val media = mutableListOf<DraftMedia>()
        for (key in u.clips.map { it.assetId }.distinct().filter { it.startsWith(DraftMedia.NEW_PREFIX) }) {
            val path = newFiles[key] ?: return AppResult.Err(AppError.Storage("A recording is missing"))
            val bytes = withContext(saver.dispatchers.io) { LocalFiles.readBytes(path) }
            val clip = u.clips.first { it.assetId == key }
            media += DraftMedia(key, MediaKind.AUDIO, bytes, clip.mimeType, "m4a")
        }
        // Markers beyond the (possibly shortened) end move to the end.
        val total = u.totalMs
        val content = AudioPrograms.compose(u.clips, u.markers.map { it.copy(atMs = it.atMs.coerceIn(0, total)) }, u.speed, u.loop)
        return AppResult.Ok(GhostDraft(GhostObjectType.AUDIO, title, description, content, style, media))
    }

    override fun onCleared() {
        if (recorder.state.value.status == RecorderStatus.RECORDING || recorder.state.value.status == RecorderStatus.PAUSED) recorder.discard()
        program.release()
        // Recordings that were never saved are deleted; saved ones now live in the media store.
        if (save.value.savedId == null) newFiles.values.forEach { LocalFiles.delete(it) }
        super.onCleared()
    }

    companion object {
        const val WAVEFORM_BARS = 120
        const val LIVE_BARS = 64
        val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)
    }
}

private val tabs = listOf("Record", "Clips", "Edit", "Playback", "Style", "Details")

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
            Column(Modifier.fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                val audio = ui.asAudio
                when {
                    recording -> RecordingView(rec, ui, vm)
                    audio != null -> {
                        val total = ui.totalMs.coerceAtLeast(1)
                        val progress = if (play.status == PlayerStatus.PLAYING || play.status == PlayerStatus.PAUSED) (play.positionMs.toFloat() / total).coerceIn(0f, 1f) else -1f
                        AudioCard(save.title.ifBlank { "Recording" }, audio, style, progress = progress)
                        ProgramWaveform(ui, audio, progress, vm)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            BigButton(if (play.status == PlayerStatus.PLAYING) GhostIcons.Pause else GhostIcons.Play, if (play.status == PlayerStatus.PLAYING) "Pause" else "Play", vm::togglePlay)
                            Column {
                                Text("${Waveform.formatDuration(play.positionMs.coerceAtLeast(0))} / ${Waveform.formatDuration(ui.totalMs)}", style = GhostTheme.text.mono)
                                Text(listOfNotNull("${ui.clips.size} clip${if (ui.clips.size == 1) "" else "s"}", "${fmtSpeed(ui.speed)}×".takeIf { ui.speed != 1f }, "loop".takeIf { ui.loop }).joinToString(" · "),
                                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        play.error?.let { Text(it, color = GhostTheme.colors.danger, style = MaterialTheme.typography.bodySmall) }
                    }
                    else -> {
                        Text("Tap to start recording", style = MaterialTheme.typography.titleMedium)
                        BigButton(GhostIcons.Record, "Start recording", vm::startRecording, danger = true)
                        Text(
                            if (ui.mode == RecordingMode.AMBIENT) "Ambient: the sounds around you, stereo, up to ${Audio.MAX_AMBIENT_MS / 60_000} minutes."
                            else "Voice: up to ${Audio.MAX_RECORDING_MS / 60_000} minutes. Recordings stay on this device.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
    ) {
        when (tabs[tab]) {
            "Record" -> RecordPanel(ui, recording, rec, vm)
            "Clips" -> ClipsPanel(ui, vm)
            "Edit" -> EditPanel(ui, vm)
            "Playback" -> PlaybackPanel(ui, play, vm)
            "Style" -> StylePanel(style, vm::setStyle, presets, { vm.savePreset(it) }, { vm.deletePreset(it) })
            else -> DetailsPanel(save, vm::onTitle, vm::onDescription, vm::onAttachLocation)
        }
    }
}

private fun fmtSpeed(s: Float) = if (s == s.toInt().toFloat()) s.toInt().toString() else ((s * 100).roundToInt() / 100f).toString()

@Composable
private fun RecordPanel(ui: AudioUi, recording: Boolean, rec: RecorderState, vm: AudioStudioViewModel) {
    if (recording) {
        Text(if (rec.status == RecorderStatus.PAUSED) "Paused. Resume to continue the same recording." else "Recording…", style = MaterialTheme.typography.bodyMedium)
        return
    }
    Text("What to record", style = MaterialTheme.typography.bodyMedium)
    ChoiceChips(RecordingMode.entries, ui.mode, { if (it == RecordingMode.VOICE) "Voice" else "Ambient sound" }, vm::setMode, icon = { if (it == RecordingMode.VOICE) GhostIcons.Microphone else GhostIcons.Waves })
    Text(
        if (ui.mode == RecordingMode.AMBIENT) "Ambient sound records the place as it is: the microphone's voice processing is turned off where the device allows it, in stereo. Ambient clips loop by default."
        else "Voice uses the phone's noise suppression for clear speech.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (ui.hasAudio) {
        Text("${ui.clips.size} recording${if (ui.clips.size == 1) "" else "s"} · ${Waveform.formatDuration(ui.totalMs)} in total. A new recording is added at the end.", style = GhostTheme.text.mono)
        SecondaryButton("Record another clip", vm::startRecording, Modifier.fillMaxWidth())
    } else {
        Text("Press the red button to record with the microphone.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ClipsPanel(ui: AudioUi, vm: AudioStudioViewModel) {
    var renaming by remember { mutableStateOf<AudioClip?>(null) }
    if (ui.clips.isEmpty()) { Text("No recordings yet.", style = MaterialTheme.typography.bodyMedium); return }
    Text("Clips play in this order. Tap one to edit it.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    ui.clips.forEachIndexed { i, c ->
        val active = c.id == ui.selected?.id
        Column(
            Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
                .background(if (active) GhostTheme.colors.glowDeep.copy(alpha = 0.6f) else MaterialTheme.colorScheme.surfaceContainerHigh),
        ) {
            Row(
                Modifier.fillMaxWidth().clickable(role = Role.RadioButton) { vm.selectClip(c.id) }.padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(if (c.kind == ClipKind.AMBIENT) GhostIcons.Waves else GhostIcons.Microphone, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                Column(Modifier.weight(1f).padding(start = 8.dp)) {
                    Text(c.name.ifBlank { "Clip ${i + 1}" }, style = MaterialTheme.typography.bodyMedium, color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                    Text(
                        listOfNotNull(Waveform.formatDuration(AudioPrograms.clipLengthMs(c)), "${c.cuts.size} cut${if (c.cuts.size == 1) "" else "s"}".takeIf { c.cuts.isNotEmpty() }, "${(c.gain * 100).roundToInt()}% volume".takeIf { c.gain < 1f }).joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            // Actions for the selected clip, on their own line so the name keeps its room on a phone.
            if (active) Row(Modifier.padding(start = 4.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                GhostTextButton("▲", { vm.moveClip(c.id, up = true) })
                GhostTextButton("▼", { vm.moveClip(c.id, up = false) })
                IconButton(onClick = { renaming = c }) { Icon(GhostIcons.Edit, contentDescription = "Rename ${c.name}") }
                IconButton(onClick = { vm.duplicateClip(c.id) }) { Icon(GhostIcons.Copy, contentDescription = "Duplicate ${c.name}") }
                IconButton(onClick = { vm.deleteClip(c.id) }) { Icon(GhostIcons.Trash, contentDescription = "Delete ${c.name}") }
            }
        }
    }
    renaming?.let { c ->
        var name by remember(c.id) { mutableStateOf(c.name) }
        var kind by remember(c.id) { mutableStateOf(c.kind) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Clip") },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it.take(AudioPrograms.NAME_MAX) }, label = { Text("Name") }, singleLine = true)
                    ChoiceChips(ClipKind.entries, kind, { if (it == ClipKind.VOICE) "Voice" else "Ambient" }, { kind = it })
                }
            },
            confirmButton = { GhostTextButton("Save", { vm.renameClip(c.id, name); vm.setClipKind(c.id, kind); renaming = null }) },
            dismissButton = { GhostTextButton("Cancel", { renaming = null }) },
        )
    }
}

@Composable
private fun EditPanel(ui: AudioUi, vm: AudioStudioViewModel) {
    val c = ui.selected ?: run { Text("Record something first.", style = MaterialTheme.typography.bodyMedium); return }
    Text("Editing “${c.name.ifBlank { "clip" }}”", style = MaterialTheme.typography.titleSmall)
    Text("Drag the handles to trim. Edits never change the recording, so you can always undo them here.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    TrimEditor(c, ui.cutRange, vm)
    Text("Kept ${Waveform.formatDuration(c.trimStartMs)}–${Waveform.formatDuration(c.trimEndMs)} of ${Waveform.formatDuration(c.durationMs)} · plays ${Waveform.formatDuration(AudioPrograms.clipLengthMs(c))}", style = GhostTheme.text.mono)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SecondaryButton("Split at playhead", vm::splitAtPlayhead, Modifier.weight(1f))
        SecondaryButton("Reset edits", vm::resetTrim, Modifier.weight(1f))
    }
    SectionLabel("Cut out a part")
    val range = ui.cutRange ?: TimeRange(c.trimStartMs + (c.trimEndMs - c.trimStartMs) / 3, c.trimStartMs + (c.trimEndMs - c.trimStartMs) * 2 / 3)
    LabeledSlider("From", range.startMs.toFloat(), c.trimStartMs.toFloat()..c.trimEndMs.toFloat(), Waveform.formatDuration(range.startMs), { v -> vm.setCutRange(TimeRange(v.toLong(), maxOf(v.toLong() + 100, range.endMs))) })
    LabeledSlider("To", range.endMs.toFloat(), c.trimStartMs.toFloat()..c.trimEndMs.toFloat(), Waveform.formatDuration(range.endMs), { v -> vm.setCutRange(TimeRange(minOf(range.startMs, v.toLong() - 100), v.toLong())) })
    SecondaryButton("Cut ${Waveform.formatDuration(range.lengthMs)} out", { vm.setCutRange(range); vm.applyCut() }, Modifier.fillMaxWidth())
    c.cuts.forEachIndexed { i, cut ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Cut ${Waveform.formatDuration(cut.startMs)}–${Waveform.formatDuration(cut.endMs)}", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            GhostTextButton("Restore", { vm.restoreCut(i) })
        }
    }
    SectionLabel("Volume")
    LabeledSlider("Clip volume", c.gain, 0f..1f, "${(c.gain * 100).roundToInt()}%", vm::setGain)
    val len = AudioPrograms.clipLengthMs(c).coerceAtLeast(1)
    LabeledSlider("Fade in", c.fadeInMs.toFloat(), 0f..minOf(5_000f, len / 2f), "${(c.fadeInMs / 100) / 10f} s", { vm.setFadeIn(it.toLong()) })
    LabeledSlider("Fade out", c.fadeOutMs.toFloat(), 0f..minOf(5_000f, len / 2f), "${(c.fadeOutMs / 100) / 10f} s", { vm.setFadeOut(it.toLong()) })
}

@Composable
private fun PlaybackPanel(ui: AudioUi, play: PlayerState, vm: AudioStudioViewModel) {
    Text("Speed", style = MaterialTheme.typography.bodyMedium)
    ChoiceChips(AudioStudioViewModel.SPEEDS, AudioStudioViewModel.SPEEDS.firstOrNull { it == ui.speed }, { "${fmtSpeed(it)}×" }, vm::setSpeed, icon = { GhostIcons.Speed })
    Text("Saved with the ghost: it plays at this speed everywhere (pitch is kept where the device supports it).", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    ToggleRow("Loop", "Start again from the beginning when it ends", ui.loop, vm::setLoop)
    SectionLabel("Markers")
    var label by remember { mutableStateOf("") }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(label, { label = it.take(AudioPrograms.NAME_MAX) }, label = { Text("Marker name") }, singleLine = true, modifier = Modifier.weight(1f))
        SecondaryButton("Add at ${Waveform.formatDuration(play.positionMs)}", { vm.addMarker(label); label = "" }, enabled = ui.hasAudio)
    }
    if (ui.markers.isEmpty()) Text("Markers name moments in the recording (\"the bird\", \"chorus\"). Tap one to jump there.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    ui.markers.forEach { m ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${Waveform.formatDuration(m.atMs)}  ${m.label}", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).clickable(role = Role.Button) { vm.seekTo(m.atMs) })
            IconButton(onClick = { vm.deleteMarker(m.id) }) { Icon(GhostIcons.Trash, contentDescription = "Delete marker ${m.label}") }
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
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(14.dp).clip(CircleShape).background(if (paused) GhostTheme.colors.warning else GhostTheme.colors.danger.copy(alpha = 0.5f + 0.5f * level)))
        Text("  " + if (ui.mode == RecordingMode.AMBIENT) "Ambient" else "Voice", style = MaterialTheme.typography.labelMedium)
    }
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

/** The whole edited timeline: clip boundaries, markers and the playhead. Tap to seek. */
@Composable
private fun ProgramWaveform(ui: AudioUi, audio: Audio, progress: Float, vm: AudioStudioViewModel) {
    val accent = MaterialTheme.colorScheme.primary
    val bars = remember(audio) { AudioPrograms.overview(audio, 160) }
    val total = ui.totalMs.coerceAtLeast(1)
    Canvas(
        Modifier.fillMaxWidth().height(64.dp)
            .semantics { contentDescription = "Timeline of ${ui.clips.size} clips. Tap to move the playhead." }
            .pointerInput(Unit) { detectTapGestures { p -> vm.seekFraction(p.x / size.width) } },
    ) {
        drawWaveform(bars, accent, progress = progress)
        var t = 0L
        ui.clips.dropLast(1).forEach { c ->
            t += AudioPrograms.clipLengthMs(c)
            val x = t.toFloat() / total * size.width
            drawLine(Color.White.copy(alpha = 0.5f), Offset(x, 0f), Offset(x, size.height), strokeWidth = 2f)
        }
        ui.markers.forEach { m ->
            val x = m.atMs.toFloat() / total * size.width
            drawCircle(Color(0xFFE0C08E), 4.dp.toPx(), Offset(x, 4.dp.toPx()))
        }
        if (progress in 0f..1f) drawLine(Color(0xFFF2C94C), Offset(progress * size.width, 0f), Offset(progress * size.width, size.height), strokeWidth = 2.dp.toPx())
    }
}

private enum class TrimDrag { START, END, SEEK }

/** The selected clip's whole recording with two trim handles and its cuts. Drag a handle to trim. */
@Composable
private fun TrimEditor(c: AudioClip, cut: TimeRange?, vm: AudioStudioViewModel) {
    val current by rememberUpdatedState(c)
    var drag by remember { mutableStateOf<TrimDrag?>(null) }
    val accent = MaterialTheme.colorScheme.primary
    val danger = GhostTheme.colors.danger
    Canvas(
        Modifier.fillMaxWidth().height(96.dp)
            .semantics { contentDescription = "Waveform. Drag the handles to trim." }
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
                        else -> Unit
                    }
                }
            },
    ) {
        val d = c.durationMs.coerceAtLeast(1).toFloat()
        val ws = c.trimStartMs / d
        val we = c.trimEndMs / d
        drawWaveform(c.waveform, accent, windowStart = ws, windowEnd = we)
        c.cuts.forEach { r -> drawRect(danger.copy(alpha = 0.35f), Offset(r.startMs / d * size.width, 0f), androidx.compose.ui.geometry.Size(r.lengthMs / d * size.width, size.height)) }
        cut?.let { r -> drawRect(danger.copy(alpha = 0.18f), Offset(r.startMs / d * size.width, 0f), androidx.compose.ui.geometry.Size(r.lengthMs / d * size.width, size.height)) }
        listOf(ws, we).forEach { f ->
            val x = f * size.width
            drawLine(Color.White, Offset(x, 0f), Offset(x, size.height), strokeWidth = 3.dp.toPx())
            drawCircle(Color.White, 7.dp.toPx(), Offset(x, size.height - 7.dp.toPx()))
        }
    }
}
