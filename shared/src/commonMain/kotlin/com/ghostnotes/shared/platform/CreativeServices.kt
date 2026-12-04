package com.ghostnotes.shared.platform

import com.ghostnotes.shared.core.AppResult
import kotlinx.coroutines.flow.StateFlow

/*
 * Native media services used by the creation studio. Shared code depends only on these interfaces.
 * Android: Activity Result APIs, MediaRecorder, MediaPlayer. iOS: UIImagePickerController,
 * PHPickerViewController, AVAudioRecorder, AVAudioPlayer.
 */

/**
 * An image from the camera or the photo library, already normalised: decoded, rotated upright
 * (EXIF orientation applied), scaled so its longest side is at most [MediaPicker.MAX_IMAGE_DIMENSION],
 * and re-encoded as JPEG. Normalising here keeps storage small and makes every image look the same
 * on both platforms.
 */
class PickedImage(val bytes: ByteArray, val mimeType: String, val width: Int, val height: Int)

interface MediaPicker {
    /** Opens the camera. Returns null if the user cancelled. Needs the camera permission. */
    suspend fun capturePhoto(): AppResult<PickedImage?>

    /** Opens the system photo picker (no permission needed). Returns null if the user cancelled. */
    suspend fun pickImage(): AppResult<PickedImage?>

    /** Whether this device has a camera that can take photos. */
    fun hasCamera(): Boolean

    companion object {
        const val MAX_IMAGE_DIMENSION = 2048
    }
}

/** Phase 8: a file the user chose with the system file picker. */
class PickedFile(val name: String, val bytes: ByteArray)

/**
 * Phase 8: opens a file the user chooses (Android: the system "Open" document picker; iOS: the Files document
 * picker). Only the chosen file is shared with the app; no storage permission is needed.
 */
interface FilePicker {
    /** Returns null if the user cancelled. Files larger than [maxBytes] are refused before they are read. */
    suspend fun pickFile(mimeTypes: List<String>, maxBytes: Long): AppResult<PickedFile?>

    /**
     * Phase 9: copies the chosen file to [target] (a private cache path) without holding it in memory, for large
     * files such as backups. Returns the file's display name, or null if the user cancelled.
     */
    suspend fun pickFileTo(mimeTypes: List<String>, target: String): AppResult<String?> = when (val r = pickFile(mimeTypes, Long.MAX_VALUE)) {
        is AppResult.Err -> r
        is AppResult.Ok -> AppResult.Ok(r.value?.let { f -> LocalFiles.writeBytes(target, f.bytes); f.name })
    }
}

/** Saves a file somewhere the user chooses (Android: system "Save as" dialog; iOS: share sheet). */
interface FileExporter {
    /** Returns true if the file was saved, false if the user cancelled. */
    suspend fun export(suggestedName: String, mimeType: String, bytes: ByteArray): AppResult<Boolean>

    /** Phase 9: saves a (possibly large) file from a path, streamed where the platform allows. */
    suspend fun exportFile(suggestedName: String, mimeType: String, path: String): AppResult<Boolean> =
        export(suggestedName, mimeType, LocalFiles.readBytes(path))
}

enum class RecorderStatus { IDLE, RECORDING, PAUSED, STOPPED }

data class RecorderState(
    val status: RecorderStatus = RecorderStatus.IDLE,
    /** Recorded time, excluding pauses. */
    val elapsedMs: Long = 0,
    /** Current input level, 0..1, for the live meter. */
    val level: Float = 0f,
)

/**
 * Phase 8: what the microphone is set up for. VOICE uses the platform's voice processing (noise suppression,
 * gain control); AMBIENT records the surroundings as they are: unprocessed where the device offers it, stereo,
 * 48 kHz, and up to 30 minutes.
 */
enum class RecordingMode { VOICE, AMBIENT }

/** The result of a finished recording: the file, its length, and the levels sampled while recording. */
class Recording(val path: String, val mimeType: String, val extension: String, val durationMs: Long, val levels: List<Float>)

interface AudioRecorder {
    val state: StateFlow<RecorderState>

    /** Starts recording to a new file in the cache folder. Needs the microphone permission. */
    suspend fun start(mode: RecordingMode = RecordingMode.VOICE): AppResult<Unit>
    fun pause(): AppResult<Unit>
    fun resume(): AppResult<Unit>

    /** Stops and returns the recording. The file stays in the cache folder until [discard]. */
    suspend fun stop(): AppResult<Recording>

    /** Stops if recording and deletes the file. Safe to call at any time. */
    fun discard()

    /** Whether pausing a recording is supported on this device. */
    val canPause: Boolean
}

enum class PlayerStatus { IDLE, READY, PLAYING, PAUSED, COMPLETED, ERROR }

data class PlayerState(
    val status: PlayerStatus = PlayerStatus.IDLE,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val error: String? = null,
)

/**
 * Plays one audio file within a window `[startMs, endMs)`, which is how non-destructive trimming is
 * honoured. Position updates are emitted while playing.
 */
interface AudioPlayer {
    val state: StateFlow<PlayerState>
    suspend fun load(path: String): AppResult<Long>
    fun setWindow(startMs: Long, endMs: Long)
    fun play()
    fun pause()
    fun seekTo(positionMs: Long)
    /** Phase 8: playback speed (0.5..2), keeping the pitch where the platform can. */
    fun setSpeed(speed: Float)
    /** Phase 8: volume 0..1 (fades and clip gain). */
    fun setVolume(volume: Float)
    fun release()
}

/** Creates a new [AudioPlayer]. Each screen owns its player and releases it when it closes. */
fun interface AudioPlayerFactory {
    fun create(): AudioPlayer
}
