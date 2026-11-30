package com.ghostnotes.shared.platform

import android.content.Context
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import co.touchlab.kermit.Logger
import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppException
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.core.appCatching
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.sqrt

/**
 * Voice recording with [MediaRecorder]: AAC in an MPEG-4 container (.m4a), mono, 44.1 kHz, 128 kbps.
 * Phase 8 ambient mode: the unprocessed microphone where the device supports it (otherwise the camcorder source,
 * tuned for surroundings rather than a voice), stereo, 48 kHz, 192 kbps, up to 30 minutes.
 * Levels are sampled every 50 ms from `maxAmplitude` for the live meter and the saved waveform.
 */
class AndroidAudioRecorder(private val context: Context) : AudioRecorder {
    private val log = Logger.withTag("AudioRecorder")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(RecorderState())
    override val state: StateFlow<RecorderState> = _state.asStateFlow()
    override val canPause: Boolean = true // MediaRecorder.pause() exists from API 24; minSdk is 26.

    private var recorder: MediaRecorder? = null
    private var file: File? = null
    private var meterJob: Job? = null
    private val levels = ArrayList<Float>()
    private var accumulatedMs = 0L
    private var segmentStartedAt = 0L
    private var maxMs = com.ghostnotes.shared.domain.model.Audio.MAX_RECORDING_MS

    /** Whether the device offers a microphone path without voice processing (Android 7+ declares it). */
    private fun supportsUnprocessed(): Boolean = runCatching {
        (context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager)
            .getProperty(android.media.AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
    }.getOrDefault(false)

    override suspend fun start(mode: RecordingMode): AppResult<Unit> = appCatching(mapError = { AppError.Storage("Could not start recording", it) }) {
        discard()
        val dir = File(context.cacheDir, "recordings").apply { mkdirs() }
        val out = File(dir, "rec-${System.currentTimeMillis()}.m4a")
        val r = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()
        val ambient = mode == RecordingMode.AMBIENT
        maxMs = if (ambient) com.ghostnotes.shared.domain.model.Audio.MAX_AMBIENT_MS else com.ghostnotes.shared.domain.model.Audio.MAX_RECORDING_MS
        try {
            r.setAudioSource(
                when {
                    !ambient -> MediaRecorder.AudioSource.MIC
                    supportsUnprocessed() -> MediaRecorder.AudioSource.UNPROCESSED
                    else -> MediaRecorder.AudioSource.CAMCORDER
                },
            )
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioChannels(if (ambient) 2 else 1)
            r.setAudioSamplingRate(if (ambient) 48_000 else 44_100)
            r.setAudioEncodingBitRate(if (ambient) 192_000 else 128_000)
            r.setMaxDuration(maxMs.toInt())
            r.setOutputFile(out.absolutePath)
            r.prepare()
            r.start()
        } catch (t: Throwable) {
            r.release()
            out.delete()
            throw AppException(AppError.Unsupported("The microphone could not be opened. Another app may be using it."))
        }
        recorder = r
        file = out
        levels.clear()
        accumulatedMs = 0
        segmentStartedAt = SystemClock.elapsedRealtime()
        _state.value = RecorderState(RecorderStatus.RECORDING)
        startMeter()
        log.i { "Recording started" }
    }

    private fun startMeter() {
        meterJob?.cancel()
        meterJob = scope.launch {
            while (isActive) {
                val r = recorder ?: break
                val amp = runCatching { r.maxAmplitude }.getOrDefault(0)
                // Square root gives a more natural-looking meter than raw amplitude.
                val level = sqrt((amp / 32_767f).coerceIn(0f, 1f))
                levels += level
                val elapsed = accumulatedMs + (SystemClock.elapsedRealtime() - segmentStartedAt)
                _state.update { it.copy(elapsedMs = elapsed, level = level) }
                if (elapsed >= maxMs) { pause(); break }
                delay(50)
            }
        }
    }

    override fun pause(): AppResult<Unit> = appCatching {
        val r = recorder ?: return@appCatching
        if (_state.value.status != RecorderStatus.RECORDING) return@appCatching
        r.pause()
        meterJob?.cancel()
        accumulatedMs += SystemClock.elapsedRealtime() - segmentStartedAt
        _state.update { it.copy(status = RecorderStatus.PAUSED, elapsedMs = accumulatedMs, level = 0f) }
    }

    override fun resume(): AppResult<Unit> = appCatching {
        val r = recorder ?: return@appCatching
        if (_state.value.status != RecorderStatus.PAUSED) return@appCatching
        r.resume()
        segmentStartedAt = SystemClock.elapsedRealtime()
        _state.update { it.copy(status = RecorderStatus.RECORDING) }
        startMeter()
    }

    override suspend fun stop(): AppResult<Recording> = appCatching(mapError = { AppError.Storage("Could not finish the recording", it) }) {
        val r = recorder ?: throw AppException(AppError.Validation("Nothing is being recorded"))
        val out = file ?: throw AppException(AppError.Validation("Nothing is being recorded"))
        meterJob?.cancel()
        if (_state.value.status == RecorderStatus.RECORDING) accumulatedMs += SystemClock.elapsedRealtime() - segmentStartedAt
        try {
            r.stop()
        } catch (e: RuntimeException) {
            // MediaRecorder throws when stopped before any audio was captured.
            r.release(); recorder = null; out.delete(); file = null
            _state.value = RecorderState()
            throw AppException(AppError.Validation("The recording was too short"))
        }
        r.release()
        recorder = null
        val duration = measureDuration(out) ?: accumulatedMs
        _state.value = RecorderState(RecorderStatus.STOPPED, elapsedMs = duration)
        log.i { "Recording stopped (${duration} ms, ${out.length()} bytes)" }
        Recording(out.absolutePath, "audio/mp4", "m4a", duration, levels.toList())
    }

    override fun discard() {
        meterJob?.cancel()
        recorder?.let { r -> runCatching { r.stop() }; r.release() }
        recorder = null
        file?.delete()
        file = null
        _state.value = RecorderState()
    }

    private fun measureDuration(f: File): Long? = runCatching {
        val p = MediaPlayer()
        try {
            p.setDataSource(f.absolutePath); p.prepare(); p.duration.toLong().takeIf { it > 0 }
        } finally { p.release() }
    }.getOrNull()
}

/** Playback with [MediaPlayer], limited to a window so non-destructive trims are honoured. */
class AndroidAudioPlayer : AudioPlayer {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(PlayerState())
    override val state: StateFlow<PlayerState> = _state.asStateFlow()
    private var player: MediaPlayer? = null
    private var ticker: Job? = null
    private var windowStart = 0L
    private var windowEnd = Long.MAX_VALUE
    private var speed = 1f
    private var volume = 1f

    override suspend fun load(path: String): AppResult<Long> = appCatching(mapError = { AppError.Storage("This recording could not be opened", it) }) {
        release()
        val p = MediaPlayer()
        try {
            p.setDataSource(path)
            p.prepare()
        } catch (t: Throwable) {
            p.release()
            throw t
        }
        p.setOnCompletionListener { onWindowEnd() }
        p.setOnErrorListener { _, what, extra ->
            _state.update { it.copy(status = PlayerStatus.ERROR, error = "Playback error ($what/$extra)") }
            true
        }
        player = p
        val duration = p.duration.toLong().coerceAtLeast(0)
        windowStart = 0; windowEnd = duration
        _state.value = PlayerState(PlayerStatus.READY, 0, duration)
        duration
    }

    override fun setWindow(startMs: Long, endMs: Long) {
        val d = _state.value.durationMs
        windowStart = startMs.coerceIn(0, d)
        windowEnd = endMs.coerceIn(windowStart, d)
        val pos = _state.value.positionMs
        if (pos < windowStart || pos > windowEnd) seekTo(windowStart)
    }

    override fun play() {
        val p = player ?: return
        val pos = p.currentPosition.toLong()
        if (pos < windowStart || pos >= windowEnd - 20) p.seekTo(windowStart.toInt())
        runCatching { p.setVolume(volume, volume) }
        // Setting playback parameters starts playback on some Android versions, so the speed is applied here.
        runCatching { p.playbackParams = p.playbackParams.setSpeed(speed) }
        p.start()
        _state.update { it.copy(status = PlayerStatus.PLAYING) }
        ticker?.cancel()
        ticker = scope.launch {
            while (isActive) {
                val now = runCatching { p.currentPosition.toLong() }.getOrDefault(0)
                _state.update { it.copy(positionMs = now) }
                if (now >= windowEnd) { onWindowEnd(); break }
                delay(30)
            }
        }
    }

    private fun onWindowEnd() {
        ticker?.cancel()
        val p = player ?: return
        runCatching { if (p.isPlaying) p.pause(); p.seekTo(windowStart.toInt()) }
        _state.update { it.copy(status = PlayerStatus.COMPLETED, positionMs = windowStart) }
    }

    override fun pause() {
        val p = player ?: return
        ticker?.cancel()
        runCatching { if (p.isPlaying) p.pause() }
        _state.update { it.copy(status = PlayerStatus.PAUSED, positionMs = p.currentPosition.toLong()) }
    }

    override fun seekTo(positionMs: Long) {
        val p = player ?: return
        val target = positionMs.coerceIn(windowStart, windowEnd)
        runCatching { p.seekTo(target.toInt()) }
        _state.update { it.copy(positionMs = target) }
    }

    override fun setSpeed(speed: Float) {
        this.speed = speed.coerceIn(0.5f, 2f)
        val p = player ?: return
        if (_state.value.status == PlayerStatus.PLAYING) runCatching { p.playbackParams = p.playbackParams.setSpeed(this.speed) }
    }

    override fun setVolume(volume: Float) {
        this.volume = volume.coerceIn(0f, 1f)
        runCatching { player?.setVolume(this.volume, this.volume) }
    }

    override fun release() {
        ticker?.cancel()
        player?.release()
        player = null
        _state.value = PlayerState()
    }
}
