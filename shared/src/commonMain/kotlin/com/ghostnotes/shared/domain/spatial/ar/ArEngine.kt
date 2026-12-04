package com.ghostnotes.shared.domain.spatial.ar

import com.ghostnotes.shared.domain.model.MaterialKind
import com.ghostnotes.shared.domain.spatial.CameraView
import com.ghostnotes.shared.domain.spatial.HitKind
import com.ghostnotes.shared.domain.spatial.MountStyle
import com.ghostnotes.shared.domain.spatial.Pose
import com.ghostnotes.shared.domain.spatial.SpatialPlatform
import com.ghostnotes.shared.domain.spatial.SpatialTransform
import com.ghostnotes.shared.domain.spatial.SurfaceKind
import com.ghostnotes.shared.domain.spatial.TrackingQuality
import com.ghostnotes.shared.domain.spatial.Vector3
import kotlinx.coroutines.flow.StateFlow

/*
 * THE NATIVE AR CONTRACT
 *
 * ARCore (Android, `ArCoreEngine`) and ARKit (iOS, `ArKitEngine`) implement [ArEngine]. They are kept
 * deliberately thin: they run the camera session, report what the device sees, answer hit tests,
 * hold native anchors, draw the nodes they are given, and capture/recognise reference images.
 * Every decision (where to put an object, how confident we are, when to ask the user for help,
 * how a recognised image turns into an object pose) is made in shared code on top of this.
 */

enum class TrackingFailure {
    NONE,
    /** The session has just started and is still finding its bearings. */
    INITIALIZING,
    INSUFFICIENT_LIGHT,
    EXCESSIVE_MOTION,
    INSUFFICIENT_FEATURES,
    CAMERA_UNAVAILABLE,
    /** ARKit is matching the camera view against a restored world map. */
    RELOCALIZING,
    BAD_STATE,
}

/** Real-world lighting, as estimated from the camera image. Linear RGB, 0..1-ish. */
data class LightEstimate(
    val valid: Boolean,
    val ambientIntensity: Float,
    val ambientColor: Vector3,
    /** Direction **towards** the main light, in world space. */
    val mainLightDirection: Vector3,
    val mainLightIntensity: Vector3,
) {
    companion object {
        val DEFAULT = LightEstimate(
            valid = false,
            ambientIntensity = 0.6f,
            ambientColor = Vector3(0.6f, 0.6f, 0.6f),
            mainLightDirection = Vector3(0.3f, 0.9f, 0.3f),
            mainLightIntensity = Vector3(0.8f, 0.8f, 0.8f),
        )
    }
}

/** ARKit's world-map readiness. ARCore has no local maps and always reports [UNSUPPORTED]. */
enum class WorldMappingStatus { UNSUPPORTED, NOT_AVAILABLE, LIMITED, EXTENDING, MAPPED }

/** What the device sees right now. Published a few times per second, not every frame. */
data class ArFrameInfo(
    val tracking: TrackingQuality = TrackingQuality.NONE,
    val failure: TrackingFailure = TrackingFailure.INITIALIZING,
    val horizontalPlanes: Int = 0,
    val verticalPlanes: Int = 0,
    val featurePoints: Int = 0,
    val depthSupported: Boolean = false,
    val depthActive: Boolean = false,
    /** Phase 10: real objects (or, on iOS, people) are hiding ghosts behind them in this frame. */
    val occlusionActive: Boolean = false,
    val light: LightEstimate = LightEstimate.DEFAULT,
    val worldMapping: WorldMappingStatus = WorldMappingStatus.UNSUPPORTED,
    val framesPerSecond: Float = 0f,
    val timestampNanos: Long = 0,
) {
    val surfaces: Int get() = horizontalPlanes + verticalPlanes
}

sealed interface ArSessionStatus {
    data object NotStarted : ArSessionStatus
    /** The AR runtime (Google Play Services for AR) must be installed or updated first. */
    data class NeedsInstall(val message: String) : ArSessionStatus
    data object Starting : ArSessionStatus
    data class Running(val sessionId: String) : ArSessionStatus
    data class Paused(val sessionId: String) : ArSessionStatus
    data class Unsupported(val reason: String) : ArSessionStatus
    data class Failed(val reason: String) : ArSessionStatus
}

/** A point on a real surface where something can be placed. [token] identifies the native hit. */
data class ArHit(
    val pose: Pose,
    val surface: SurfaceKind,
    val kind: HitKind,
    val distanceM: Float,
    val token: Long,
)

/** A native anchor's current state. [tracking] is NORMAL while tracked, LIMITED while paused, NONE once stopped. */
data class AnchorState(val pose: Pose, val tracking: TrackingQuality)

/** The camera and anchors of the latest frame, read synchronously for picking and projection. */
class ArSnapshot(
    val camera: CameraView,
    val anchors: Map<String, AnchorState>,
    val tracking: TrackingQuality,
)

/** An RGBA texture for a card, as ARGB ints (row-major, top row first). */
class ArTexture(val key: String, val width: Int, val height: Int, val argb: IntArray)

/**
 * A triangle mesh ready for the GPU: per corner `x y z nx ny nz`, no index buffer. Phase 8: [colors] (`r g b` per
 * corner) is set for imported models, whose colours come from their materials and textures.
 */
class RenderMesh(val key: String, val interleaved: FloatArray, val colors: FloatArray? = null) {
    val vertexCount: Int get() = interleaved.size / 6
}

/** What sits behind a card in the world, so it reads as a physical object rather than a flat sticker. */
enum class CardBacking {
    NONE,
    /** Photos: a lit frame with real depth around and behind the picture (a spatial photo frame). */
    PHOTO_FRAME,
    /** Drawings and handwriting: a thin floating canvas board with a soft edge light. */
    CANVAS,
}

/** An audio card's waveform, drawn as 3D bars in front of the card. They move while the recording plays. */
data class AudioVisual(val levels: List<Float>, val playing: Boolean, val progress: Float)

sealed interface ArVisual {
    /** A flat card (note, drawing, photo, sticker, audio card), rendered from its 2D look. */
    data class Card(
        val texture: ArTexture,
        val widthM: Float,
        val heightM: Float,
        val backing: CardBacking = CardBacking.NONE,
        val audio: AudioVisual? = null,
    ) : ArVisual

    /** A lit 3D object. [extentM] is its size along x, y, z before the node scale. */
    data class Solid(val mesh: RenderMesh, val colorArgb: Long, val material: MaterialKind, val extentM: Vector3, val yawRad: Float) : ArVisual

    /** The placement preview ring. [valid] is false when the surface under it cannot be used. */
    data class Reticle(val valid: Boolean, val radiusM: Float = 0.08f) : ArVisual
}

/**
 * One thing to draw. With an [anchorKey] the node follows that native anchor and [transform] is
 * relative to it; without one, [transform].pose is a world pose for this frame (previews, drags).
 */
data class ArNode(
    val id: String,
    val visual: ArVisual,
    val anchorKey: String?,
    val transform: SpatialTransform,
    val selected: Boolean = false,
    val opacity: Float = 1f,
    val glowArgb: Long? = null,
    val castShadow: Boolean = true,
    /** A preview: drawn translucent. */
    val ghosted: Boolean = false,
    /** How the node moves on its own (see [ArMotion]). */
    val motion: NodeMotion = NodeMotion.STILL,
    /** The ghost the user is looking for ("Find in AR"): a slow, soft pulse around it. */
    val focused: Boolean = false,
)

/** Ambient movement of a placed ghost. Kept small: the room, not the ghosts, should hold the eye. */
enum class NodeMotion {
    STILL,
    /** A gentle hover of a few millimetres; its contact shadow stays on the surface. */
    HOVER,
}

/** [animate] false (reduce motion, or turned off in AR settings) freezes every ambient animation. */
data class ArDisplayOptions(
    val showPlanes: Boolean = true,
    val showFeaturePoints: Boolean = false,
    val animate: Boolean = true,
    /** Phase 10: hide the parts of ghosts that are behind real things, where the device measures depth. */
    val occlusion: Boolean = true,
)

/** Camera settings the user can change in the AR view. */
data class ArCameraControls(val torch: Boolean = false, val autoFocus: Boolean = true)

/** What the running camera supports. Unknown until a session runs. */
data class ArCameraCapabilities(val torch: Boolean = false, val focusControl: Boolean = false)

/**
 * The camera image of one frame, without any virtual content, plus the camera of that same frame.
 * [luma] is 8-bit grey, [width]×[height]; rows run bottom-up when [rowsBottomUp] (OpenGL read-back).
 */
class CapturedFrame(
    val luma: ByteArray,
    val width: Int,
    val height: Int,
    val rowsBottomUp: Boolean,
    val camera: CameraView,
    /** A colour JPEG of the same view, for the user's own hint photo. */
    val hintJpeg: ByteArray?,
)

class ReferenceTarget(val key: String, val png: ByteArray, val physicalWidthM: Float)

/** A recognised reference image. [fullTracking] is false when the platform only remembers its last pose. */
data class ReferenceSighting(val key: String, val pose: Pose, val fullTracking: Boolean)

data class ReferenceValidation(val accepted: Boolean, val platformScore: Float? = null, val message: String? = null)

interface ArEngine {
    val platform: SpatialPlatform
    val status: StateFlow<ArSessionStatus>
    val frame: StateFlow<ArFrameInfo>
    val sightings: StateFlow<Map<String, ReferenceSighting>>

    /** Anchors restored from a local spatial map (ARKit), by the name they were created with → anchor key. */
    val restoredAnchors: StateFlow<Map<String, String>>

    /** Id of the running native session. Native anchors are only valid inside it. */
    val activeSessionId: String?

    /** True when the platform can save and restore local spatial maps (ARKit ARWorldMap). */
    val supportsSpatialMaps: Boolean

    /** The latest frame's camera and anchors, or null before the first tracked frame. */
    fun snapshot(): ArSnapshot?

    /** Finds a real surface under a view pixel (origin top-left). */
    suspend fun hitTest(xPx: Float, yPx: Float): ArHit?

    /** Creates a native anchor at a hit, attached to the surface it hit. [name] is stored with it where the platform supports names. */
    suspend fun createAnchor(hit: ArHit, name: String): String?

    /** Creates a native anchor at a world pose. */
    suspend fun createAnchorAt(pose: Pose, name: String): String?

    fun releaseAnchor(key: String)

    fun setScene(nodes: List<ArNode>)

    fun setDisplayOptions(options: ArDisplayOptions)

    val cameraCapabilities: StateFlow<ArCameraCapabilities>

    /** Applies torch and focus settings to the running session (and to sessions started later). */
    fun setCameraControls(controls: ArCameraControls)

    /**
     * Starts motion tracking again from scratch, as a new session: every native anchor is dropped, so
     * every ghost is searched for again. Used when tracking has drifted. Returns false if no session runs.
     */
    suspend fun resetTracking(): Boolean

    /** The camera view as the user sees it, ghosts included, as an upright JPEG; null if unavailable. */
    suspend fun captureView(maxDimension: Int = 2048): ByteArray?

    /** Grabs the next camera frame without virtual content. */
    suspend fun captureFrame(maxHintDimension: Int = 1280): CapturedFrame?

    fun encodeGrayPng(gray: ByteArray, size: Int): ByteArray

    /** Asks the platform whether it could recognise this image later. */
    suspend fun validateReference(png: ByteArray, physicalWidthM: Float): ReferenceValidation

    /** Replaces the set of images the session looks for. Returns how many were accepted. */
    suspend fun setReferenceTargets(targets: List<ReferenceTarget>): Int

    /** Saves the platform's local spatial map, or null if unsupported or not mapped enough yet. */
    suspend fun saveSpatialMap(): ByteArray?

    /**
     * Restarts tracking from a saved spatial map, and re-creates the given anchors (name → the id
     * from [nativeAnchorId]) once the map is recognised; they then appear in [restoredAnchors].
     * Returns false if unsupported or the map is unreadable.
     */
    suspend fun restoreSpatialMap(bytes: ByteArray, anchors: Map<String, String>): Boolean

    /**
     * An id for [key] that can be stored and used with [restoreSpatialMap] in a later session,
     * or null when the platform's anchors cannot outlive the session (ARCore).
     */
    fun nativeAnchorId(key: String): String?

    // Host lifecycle, called by the platform viewport.
    /** Creates the native camera view (an Android `View` / iOS `UIView`). [host] is the Activity / view controller context. */
    fun createView(host: Any): Any?
    fun onHostResumed(host: Any)
    fun onHostPaused()
    /** Starts the AR runtime install / update flow (Android only). */
    fun requestInstall(host: Any)
}

/** Node geometry rules shared by both renderers, so picking and drawing always agree. */
object ArNodeGeometry {
    /** Vertical extent of a card in its local frame (before scale): (yMin, yMax). */
    fun cardYRange(mount: MountStyle, heightM: Float): Pair<Float, Float> =
        if (mount == MountStyle.UPRIGHT) 0f to heightM else -heightM / 2f to heightM / 2f

    /** How far a solid is lifted so it rests on its base when upright. */
    fun solidOffsetY(mount: MountStyle, extent: Vector3): Float = if (mount == MountStyle.UPRIGHT) extent.y / 2f else 0f
}
