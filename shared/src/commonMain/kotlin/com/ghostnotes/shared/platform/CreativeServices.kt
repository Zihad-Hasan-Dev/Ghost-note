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

/** Saves a file somewhere the user chooses (Android: system "Save as" dialog; iOS: share sheet). */
interface FileExporter {
    /** Returns true if the file was saved, false if the user cancelled. */
    suspend fun export(suggestedName: String, mimeType: String, bytes: ByteArray): AppResult<Boolean>
}

enum class RecorderStatus { IDLE, RECORDING, PAUSED, STOPPED }

data class RecorderState(
    val status: RecorderStatus = RecorderStatus.IDLE,
    /** Recorded time, excluding pauses. */
    val elapsedMs: Long = 0,
    /** Current input level, 0..1, for the live meter. */
    val level: Float = 0f,
)

/** The result of a finished recording: the file, its length, and the levels sampled while recording. */
class Recording(val path: String, val mimeType: String, val extension: String, val durationMs: Long, val levels: List<Float>)

interface AudioRecorder {
    val state: StateFlow<RecorderState>

    /** Starts recording to a new file in the cache folder. Needs the microphone permission. */
    suspend fun start(): AppResult<Unit>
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
    fun release()
}

/** Creates a new [AudioPlayer]. Each screen owns its player and releases it when it closes. */
fun interface AudioPlayerFactory {
    fun create(): AudioPlayer
}
