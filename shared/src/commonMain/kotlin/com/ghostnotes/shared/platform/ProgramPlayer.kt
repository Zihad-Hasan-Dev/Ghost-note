package com.ghostnotes.shared.platform

import co.touchlab.kermit.Logger
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.creative.AudioPrograms
import com.ghostnotes.shared.domain.creative.AudioSegment
import com.ghostnotes.shared.domain.model.Audio
import com.ghostnotes.shared.domain.model.AudioClip
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Plays an audio ghost's edited timeline (Phase 8): its clips one after another, each limited to its kept parts
 * (trim minus cuts), with clip gain and fades, at a playback speed, optionally looping. It drives one native
 * [AudioPlayer], switching files and windows between segments. Positions in [state] are program time (after
 * edits), so the waveform, markers and the time display all use the same clock.
 *
 * Switching to another file between segments takes the native player a moment, so a short gap can be heard at a
 * boundary between clips or around a cut (the edits are never baked into a new file).
 */
class ProgramPlayer(
    factory: AudioPlayerFactory,
    private val scope: CoroutineScope,
    /** A path the native player can open for a media asset (decrypted copy for unlocked protected ghosts). */
    private val resolvePath: suspend (assetId: String) -> String?,
) {
    private val log = Logger.withTag("ProgramPlayer")
    private val player = factory.create()
    private val _state = MutableStateFlow(PlayerState())
    val state: StateFlow<PlayerState> = _state.asStateFlow()

    private var clips: List<AudioClip> = emptyList()
    private var segments: List<AudioSegment> = emptyList()
    private var current = -1
    private var loadedAsset: String? = null
    private var speed = 1f
    private var loop = false
    private var watcher: Job? = null
    private var wantPlaying = false
    var loadedKey: String? = null
        private set

    val totalMs: Long get() = segments.lastOrNull()?.programEndMs ?: 0L

    /** Loads [audio]'s timeline. [key] identifies what is loaded (callers reload when it changes). */
    suspend fun load(audio: Audio, key: String = audio.hashCode().toString()): AppResult<Long> = load(audio.allClips, audio.speed, audio.loop, key)

    suspend fun load(clips: List<AudioClip>, speed: Float, loop: Boolean, key: String): AppResult<Long> {
        stopWatching()
        player.pause()
        this.clips = clips
        segments = AudioPrograms.segments(clips)
        this.speed = speed.coerceIn(Audio.MIN_SPEED, Audio.MAX_SPEED)
        this.loop = loop
        current = -1
        loadedKey = key
        wantPlaying = false
        if (segments.isEmpty()) {
            _state.value = PlayerState(PlayerStatus.ERROR, error = "Nothing to play")
            return AppResult.Err(com.ghostnotes.shared.core.AppError.Validation("Nothing to play"))
        }
        val r = enter(0, 0)
        if (r is AppResult.Err) return r
        _state.value = PlayerState(PlayerStatus.READY, 0, totalMs)
        return AppResult.Ok(totalMs)
    }

    /** Opens segment [index] at [offsetMs] into it. */
    private suspend fun enter(index: Int, offsetMs: Long): AppResult<Unit> {
        val s = segments[index]
        if (loadedAsset != s.assetId) {
            val path = resolvePath(s.assetId) ?: run {
                _state.update { it.copy(status = PlayerStatus.ERROR, error = "A recording could not be opened") }
                return AppResult.Err(com.ghostnotes.shared.core.AppError.NotFound("Recording ${s.assetId}"))
            }
            when (val r = player.load(path)) {
                is AppResult.Err -> { _state.update { it.copy(status = PlayerStatus.ERROR, error = r.error.message) }; return AppResult.Err(r.error) }
                is AppResult.Ok -> Unit
            }
            loadedAsset = s.assetId
        }
        current = index
        player.setWindow(s.fromMs, s.toMs)
        player.seekTo(s.fromMs + offsetMs.coerceIn(0, s.lengthMs))
        player.setSpeed(speed)
        player.setVolume(AudioPrograms.volumeAt(clips, s.clipIndex, s.programStartMs + offsetMs))
        return AppResult.Ok(Unit)
    }

    fun play() {
        if (segments.isEmpty()) return
        wantPlaying = true
        if (_state.value.status == PlayerStatus.COMPLETED) scope.launch { enter(0, 0); start() } else start()
    }

    private fun start() {
        player.setSpeed(speed)
        player.play()
        _state.update { it.copy(status = PlayerStatus.PLAYING, error = null) }
        watch()
    }

    /** Follows the native player: program position, fades, moving to the next segment, looping. */
    private fun watch() {
        stopWatching()
        watcher = scope.launch {
            var lastStatus = player.state.value.status
            while (isActive) {
                val ps = player.state.value
                val s = segments.getOrNull(current) ?: break
                val programPos = s.programStartMs + (ps.positionMs - s.fromMs).coerceIn(0, s.lengthMs)
                player.setVolume(AudioPrograms.volumeAt(clips, s.clipIndex, programPos))
                _state.update { it.copy(positionMs = programPos) }
                val ended = ps.status == PlayerStatus.COMPLETED && lastStatus != PlayerStatus.COMPLETED || (ps.status == PlayerStatus.PLAYING && ps.positionMs >= s.toMs)
                lastStatus = ps.status
                if (ps.status == PlayerStatus.ERROR) { _state.update { it.copy(status = PlayerStatus.ERROR, error = ps.error) }; break }
                if (ended && wantPlaying) {
                    val next = current + 1
                    when {
                        next < segments.size -> { enter(next, 0); player.play(); lastStatus = PlayerStatus.PLAYING }
                        loop -> { enter(0, 0); player.play(); lastStatus = PlayerStatus.PLAYING }
                        else -> {
                            wantPlaying = false
                            enter(0, 0)
                            _state.update { it.copy(status = PlayerStatus.COMPLETED, positionMs = 0) }
                            break
                        }
                    }
                }
                delay(TICK_MS)
            }
        }
    }

    private fun stopWatching() { watcher?.cancel(); watcher = null }

    fun pause() {
        wantPlaying = false
        stopWatching()
        player.pause()
        if (_state.value.status == PlayerStatus.PLAYING) _state.update { it.copy(status = PlayerStatus.PAUSED) }
    }

    fun toggle() { if (_state.value.status == PlayerStatus.PLAYING) pause() else play() }

    /** Jumps to program time [programMs]. */
    fun seekTo(programMs: Long) {
        if (segments.isEmpty()) return
        val t = programMs.coerceIn(0, totalMs)
        val i = AudioPrograms.locate(segments, t)
        val playing = _state.value.status == PlayerStatus.PLAYING
        scope.launch {
            enter(i, t - segments[i].programStartMs)
            _state.update { it.copy(positionMs = t, status = if (it.status == PlayerStatus.COMPLETED) PlayerStatus.PAUSED else it.status) }
            if (playing) player.play()
        }
    }

    fun setSpeed(value: Float) {
        speed = value.coerceIn(Audio.MIN_SPEED, Audio.MAX_SPEED)
        if (_state.value.status == PlayerStatus.PLAYING) player.setSpeed(speed)
    }

    fun setLoop(value: Boolean) { loop = value }

    fun release() {
        stopWatching()
        player.release()
        loadedAsset = null
        loadedKey = null
        segments = emptyList()
        _state.value = PlayerState()
        log.d { "Released" }
    }

    companion object {
        const val TICK_MS = 30L
    }
}
