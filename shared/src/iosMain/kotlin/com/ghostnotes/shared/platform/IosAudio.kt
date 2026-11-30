package com.ghostnotes.shared.platform

import co.touchlab.kermit.Logger
import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppException
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.core.appCatching
import com.ghostnotes.shared.domain.model.Audio
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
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
import platform.AVFAudio.AVAudioPlayer
import platform.AVFAudio.AVAudioRecorder
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryPlayAndRecord
import platform.AVFAudio.AVEncoderBitRateKey
import platform.AVFAudio.AVFormatIDKey
import platform.AVFAudio.AVNumberOfChannelsKey
import platform.AVFAudio.AVSampleRateKey
import platform.AVFAudio.setActive
import platform.CoreAudioTypes.kAudioFormatMPEG4AAC
import platform.Foundation.NSError
import platform.Foundation.NSFileManager
import platform.Foundation.NSNumber
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import kotlin.math.pow

private fun nowMs(): Long = (NSProcessInfo.processInfo.systemUptime * 1000).toLong()

/**
 * Voice recording with AVAudioRecorder: AAC (.m4a), mono, 44.1 kHz, 128 kbps, with metering. Phase 8 ambient mode
 * uses the session's measurement mode (no voice processing), stereo, 48 kHz, 192 kbps, up to 30 minutes.
 */
class IosAudioRecorder : AudioRecorder {
    private val log = Logger.withTag("AudioRecorder")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val _state = MutableStateFlow(RecorderState())
    override val state: StateFlow<RecorderState> = _state.asStateFlow()
    override val canPause: Boolean = true

    private var recorder: AVAudioRecorder? = null
    private var path: String? = null
    private var meterJob: Job? = null
    private val levels = ArrayList<Float>()
    private var accumulatedMs = 0L
    private var segmentStartedAt = 0L
    private var maxMs = Audio.MAX_RECORDING_MS

    override suspend fun start(mode: RecordingMode): AppResult<Unit> = appCatching(mapError = { AppError.Storage("Could not start recording", it) }) {
        discard()
        val ambient = mode == RecordingMode.AMBIENT
        maxMs = if (ambient) Audio.MAX_AMBIENT_MS else Audio.MAX_RECORDING_MS
        val session = AVAudioSession.sharedInstance()
        session.setCategory(AVAudioSessionCategoryPlayAndRecord, error = null)
        session.setMode(if (ambient) platform.AVFAudio.AVAudioSessionModeMeasurement else platform.AVFAudio.AVAudioSessionModeDefault, error = null)
        session.setActive(true, error = null)
        val filePath = NSTemporaryDirectory() + "rec-${nowMs()}.m4a"
        val settings = mapOf<Any?, Any?>(
            AVFormatIDKey to NSNumber(unsignedInt = kAudioFormatMPEG4AAC),
            AVSampleRateKey to NSNumber(double = if (ambient) 48_000.0 else 44_100.0),
            AVNumberOfChannelsKey to NSNumber(int = if (ambient) 2 else 1),
            AVEncoderBitRateKey to NSNumber(int = if (ambient) 192_000 else 128_000),
        )
        val r = memScoped {
            val err = alloc<ObjCObjectVar<NSError?>>()
            val created = AVAudioRecorder(uRL = NSURL.fileURLWithPath(filePath), settings = settings, error = err.ptr)
            if (err.value != null) null else created
        } ?: throw AppException(AppError.Unsupported("The microphone could not be opened"))
        r.meteringEnabled = true
        if (!r.record()) throw AppException(AppError.Unsupported("The microphone could not be opened. Another app may be using it."))
        recorder = r
        path = filePath
        levels.clear()
        accumulatedMs = 0
        segmentStartedAt = nowMs()
        _state.value = RecorderState(RecorderStatus.RECORDING)
        startMeter()
        log.i { "Recording started" }
    }

    private fun startMeter() {
        meterJob?.cancel()
        meterJob = scope.launch {
            while (isActive) {
                val r = recorder ?: break
                r.updateMeters()
                val db = r.averagePowerForChannel(0u)
                val level = 10.0.pow(db / 20.0).toFloat().coerceIn(0f, 1f)
                levels += level
                val elapsed = accumulatedMs + (nowMs() - segmentStartedAt)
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
        accumulatedMs += nowMs() - segmentStartedAt
        _state.update { it.copy(status = RecorderStatus.PAUSED, elapsedMs = accumulatedMs, level = 0f) }
    }

    override fun resume(): AppResult<Unit> = appCatching {
        val r = recorder ?: return@appCatching
        if (_state.value.status != RecorderStatus.PAUSED) return@appCatching
        r.record()
        segmentStartedAt = nowMs()
        _state.update { it.copy(status = RecorderStatus.RECORDING) }
        startMeter()
    }

    override suspend fun stop(): AppResult<Recording> = appCatching(mapError = { AppError.Storage("Could not finish the recording", it) }) {
        val r = recorder ?: throw AppException(AppError.Validation("Nothing is being recorded"))
        val p = path ?: throw AppException(AppError.Validation("Nothing is being recorded"))
        meterJob?.cancel()
        if (_state.value.status == RecorderStatus.RECORDING) accumulatedMs += nowMs() - segmentStartedAt
        r.stop()
        recorder = null
        val measured = memScoped {
            val err = alloc<ObjCObjectVar<NSError?>>()
            AVAudioPlayer(contentsOfURL = NSURL.fileURLWithPath(p), error = err.ptr).duration
        }
        val duration = if (measured > 0) (measured * 1000).toLong() else accumulatedMs
        if (duration < 100) {
            discard()
            throw AppException(AppError.Validation("The recording was too short"))
        }
        _state.value = RecorderState(RecorderStatus.STOPPED, elapsedMs = duration)
        Recording(p, "audio/mp4", "m4a", duration, levels.toList())
    }

    override fun discard() {
        meterJob?.cancel()
        recorder?.stop()
        recorder = null
        path?.let { NSFileManager.defaultManager.removeItemAtPath(it, error = null) }
        path = null
        _state.value = RecorderState()
    }
}

/** Playback with AVAudioPlayer, limited to a window so non-destructive trims are honoured. */
class IosAudioPlayer : AudioPlayer {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val _state = MutableStateFlow(PlayerState())
    override val state: StateFlow<PlayerState> = _state.asStateFlow()
    private var player: AVAudioPlayer? = null
    private var ticker: Job? = null
    private var windowStart = 0L
    private var windowEnd = Long.MAX_VALUE
    private var speed = 1f
    private var volume = 1f

    override suspend fun load(path: String): AppResult<Long> = appCatching(mapError = { AppError.Storage("This recording could not be opened", it) }) {
        release()
        val p = memScoped {
            val err = alloc<ObjCObjectVar<NSError?>>()
            val created = AVAudioPlayer(contentsOfURL = NSURL.fileURLWithPath(path), error = err.ptr)
            if (err.value != null) null else created
        } ?: throw AppException(AppError.Storage("This recording could not be opened"))
        // Playback speed needs rate support switched on before the player is prepared.
        p.enableRate = true
        p.prepareToPlay()
        p.rate = speed
        p.volume = volume
        player = p
        val duration = (p.duration * 1000).toLong()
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
        val pos = (p.currentTime * 1000).toLong()
        if (pos < windowStart || pos >= windowEnd - 20) p.currentTime = windowStart / 1000.0
        p.play()
        _state.update { it.copy(status = PlayerStatus.PLAYING) }
        ticker?.cancel()
        ticker = scope.launch {
            while (isActive) {
                val now = (p.currentTime * 1000).toLong()
                _state.update { it.copy(positionMs = now) }
                if (now >= windowEnd || !p.playing) { onWindowEnd(); break }
                delay(30)
            }
        }
    }

    private fun onWindowEnd() {
        ticker?.cancel()
        val p = player ?: return
        p.pause()
        p.currentTime = windowStart / 1000.0
        _state.update { it.copy(status = PlayerStatus.COMPLETED, positionMs = windowStart) }
    }

    override fun pause() {
        val p = player ?: return
        ticker?.cancel()
        p.pause()
        _state.update { it.copy(status = PlayerStatus.PAUSED, positionMs = (p.currentTime * 1000).toLong()) }
    }

    override fun seekTo(positionMs: Long) {
        val p = player ?: return
        val target = positionMs.coerceIn(windowStart, windowEnd)
        p.currentTime = target / 1000.0
        _state.update { it.copy(positionMs = target) }
    }

    override fun setSpeed(speed: Float) {
        this.speed = speed.coerceIn(0.5f, 2f)
        player?.rate = this.speed
    }

    override fun setVolume(volume: Float) {
        this.volume = volume.coerceIn(0f, 1f)
        player?.volume = this.volume
    }

    override fun release() {
        ticker?.cancel()
        player?.stop()
        player = null
        _state.value = PlayerState()
    }
}
