package com.ghostnotes.shared.domain.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * Phase 2 content types. Colours are stored as ARGB longs (0xAARRGGBB), sizes in density-independent
 * points (dp/pt), so the same values render the same on Android and iOS, and later in AR (where the
 * renderer maps points to metres).
 *
 * The @SerialName values are the stored format. Never rename them.
 */

// ───────────────────────────── Object style (shared by every type) ─────────────────────────────

@Serializable
enum class ShadowStyle { NONE, SOFT, MEDIUM, STRONG }

/**
 * Appearance every object type supports. Saved in `ghost_object.style_json`, and as reusable named
 * presets in `style_preset`.
 */
@Serializable
data class ObjectStyle(
    /** 0.1 (almost invisible) .. 1.0 (opaque). Never 0, so an object can't become impossible to find. */
    val opacity: Float = 1f,
    val cornerRadius: Float = 16f,
    val shadow: ShadowStyle = ShadowStyle.SOFT,
    val shadowColor: Long = 0xFF000000,
    /** A soft coloured halo around the object, or null for none. */
    val glowColor: Long? = null,
    val glowIntensity: Float = 0.5f,
    val borderColor: Long? = null,
    val borderWidth: Float = 1f,
) {
    fun sanitized(): ObjectStyle = copy(
        opacity = opacity.coerceIn(MIN_OPACITY, 1f).finiteOr(1f),
        cornerRadius = cornerRadius.coerceIn(0f, MAX_CORNER).finiteOr(16f),
        glowIntensity = glowIntensity.coerceIn(0f, 1f).finiteOr(0.5f),
        borderWidth = borderWidth.coerceIn(0f, MAX_BORDER).finiteOr(1f),
    )

    companion object {
        const val MIN_OPACITY = 0.1f
        const val MAX_CORNER = 64f
        const val MAX_BORDER = 8f
    }
}

/** A named, reusable [ObjectStyle] the user saved. */
data class StylePreset(val id: String, val name: String, val style: ObjectStyle, val createdAtMillis: Long)

internal fun Float.finiteOr(fallback: Float): Float = if (isNaN() || isInfinite()) fallback else this

// ───────────────────────────── Text notes ─────────────────────────────

@Serializable
enum class NoteFont { SANS, SERIF, MONO, HANDWRITTEN, LIGHT, DISPLAY }

@Serializable
enum class NoteAlignment { START, CENTER, END, JUSTIFY }

/** One formatting attribute over `[start, end)` of the note text. */
@Serializable
enum class SpanType { BOLD, ITALIC, UNDERLINE, STRIKE, COLOR, HIGHLIGHT, SIZE }

@Serializable
data class TextSpan(
    val start: Int,
    val end: Int,
    val type: SpanType,
    /** ARGB colour for COLOR and HIGHLIGHT, percent of the base size for SIZE (e.g. 150). Unused otherwise. */
    val value: Long = 0,
)

@Serializable
data class TextNoteStyle(
    val font: NoteFont = NoteFont.SANS,
    val fontSize: Float = 18f,
    val textColor: Long = 0xFFEDF2F4,
    val backgroundColor: Long = 0xE61B242C,
    val alignment: NoteAlignment = NoteAlignment.START,
    val lineHeight: Float = 1.35f,
    val padding: Float = 20f,
    /** Card width in points. */
    val width: Float = 300f,
    /** Card height in points, or null to fit the text. */
    val height: Float? = null,
    val showTitle: Boolean = true,
    /** The theme this style started from, for display only. Changing any value keeps the id. */
    val themeId: String? = null,
) {
    fun sanitized(): TextNoteStyle = copy(
        fontSize = fontSize.coerceIn(MIN_FONT, MAX_FONT).finiteOr(18f),
        lineHeight = lineHeight.coerceIn(1f, 2.5f).finiteOr(1.35f),
        padding = padding.coerceIn(0f, 64f).finiteOr(20f),
        width = width.coerceIn(MIN_SIZE, MAX_SIZE).finiteOr(300f),
        height = height?.coerceIn(MIN_SIZE, MAX_SIZE)?.finiteOr(MIN_SIZE),
    )

    companion object {
        const val MIN_FONT = 10f
        const val MAX_FONT = 64f
        const val MIN_SIZE = 120f
        const val MAX_SIZE = 800f
    }
}

// ───────────────────────────── Canvases (handwriting and drawing) ─────────────────────────────

/** Background pattern for handwriting pages. */
@Serializable
enum class PaperStyle { NONE, LINED, GRID, DOTS }

/**
 * The full vector document of a handwriting page or drawing. It can be large, so it is stored as a
 * JSON media file ([MediaKind.DOCUMENT]); the object's content keeps only the asset id.
 */
@Serializable
data class DrawingDocument(
    val formatVersion: Int = 1,
    val width: Int,
    val height: Int,
    /** ARGB, 0 = transparent (the canvas floats freely in AR). */
    val background: Long = 0,
    val paper: PaperStyle = PaperStyle.NONE,
    val layers: List<DrawingLayer>,
    /** Phase 8: effects applied to the whole canvas after the layers are composited. */
    val effects: List<LayerEffect> = emptyList(),
) {
    val opCount: Int get() = layers.sumOf { it.ops.size }

    /** Keys of every image used by image operations (see [Drawing.images]). */
    val imageKeys: Set<String> get() = layers.flatMapTo(LinkedHashSet()) { l -> l.ops.mapNotNull { (it as? DrawOp.Image)?.imageKey } }

    companion object {
        const val MIN_DIMENSION = 128
        const val MAX_DIMENSION = 2048
        const val MAX_LAYERS = 12
    }
}

@Serializable
data class DrawingLayer(
    val id: String,
    val name: String,
    val visible: Boolean = true,
    val opacity: Float = 1f,
    val ops: List<DrawOp> = emptyList(),
    /** Phase 8: how the layer mixes with the layers below it. */
    val blend: LayerBlend = LayerBlend.NORMAL,
    /** Phase 8: a locked layer cannot be drawn on, erased, filled or changed. */
    val locked: Boolean = false,
    /** Phase 8: a clipping layer shows only where the nearest non-clipping layer below it has pixels. */
    val clipToBelow: Boolean = false,
    /** Phase 8: non-destructive effects applied to this layer, in order. */
    val effects: List<LayerEffect> = emptyList(),
)

@Serializable
enum class LayerBlend { NORMAL, MULTIPLY, SCREEN, OVERLAY, DARKEN, LIGHTEN, ADD, DIFFERENCE, COLOR_DODGE, COLOR_BURN, SOFT_LIGHT, HARD_LIGHT }

/** Phase 8: raster effects. Distances ([radius], [dx], [dy]) are in canvas pixels; [amount] is 0..1. */
@Serializable
enum class EffectType { BLUR, GLOW, SHADOW, NOISE, PIXELATE, POSTERIZE, VIGNETTE, TINT, GRAYSCALE, SEPIA, INVERT }

@Serializable
data class LayerEffect(
    val type: EffectType,
    val amount: Float = 0.6f,
    val radius: Float = 12f,
    val color: Long = 0xFF8EB89D,
    val dx: Float = 8f,
    val dy: Float = 8f,
    val enabled: Boolean = true,
) {
    fun sanitized() = copy(
        amount = amount.coerceIn(0f, 1f).finiteOr(0.6f),
        radius = radius.coerceIn(0f, MAX_RADIUS).finiteOr(12f),
        dx = dx.coerceIn(-MAX_OFFSET, MAX_OFFSET).finiteOr(0f),
        dy = dy.coerceIn(-MAX_OFFSET, MAX_OFFSET).finiteOr(0f),
    )

    companion object {
        const val MAX_RADIUS = 64f
        const val MAX_OFFSET = 128f
        const val MAX_PER_LAYER = 6
    }
}

@Serializable
enum class BrushKind {
    PEN, PENCIL, MARKER, HIGHLIGHTER, FOUNTAIN, BRUSH, AIRBRUSH, NEON, CALLIGRAPHY,
    /** Removes pixels from its layer. */
    ERASER,
    // Phase 8: stamp-engine brushes (see CustomBrush).
    WATERCOLOR, CHARCOAL, CRAYON, DOTTED, RIBBON, SPARKLE,
    /** The user's own brush: the stroke carries its parameters in [DrawOp.Stroke.custom]. */
    CUSTOM,
}

/** The shape stamped along a stroke by the stamp engine. */
@Serializable
enum class BrushTip { ROUND, SOFT, SQUARE, FLAT, STAR, SPARK, LEAF }

/**
 * Phase 8: a stamp-engine brush. A stroke is drawn as stamps of [tip] placed every [spacing] × size along the
 * path, each varied by the jitters. Every value is 0..1 unless noted. Saved in the user's brush library and
 * copied into each stroke, so a drawing never depends on the library.
 */
@Serializable
data class CustomBrush(
    val tip: BrushTip = BrushTip.ROUND,
    /** Distance between stamps as a fraction of the stamp size (0.05..3). */
    val spacing: Float = 0.25f,
    val sizeJitter: Float = 0f,
    val opacityJitter: Float = 0f,
    /** Sideways scatter as a fraction of the size (0..3). */
    val scatter: Float = 0f,
    /** Tip angle in degrees. */
    val angleDeg: Float = 0f,
    val angleJitter: Float = 0f,
    /** Turn the tip with the stroke direction. */
    val followStroke: Boolean = false,
    /** Thin ends: the fraction of the stroke at each end that tapers. */
    val taper: Float = 0f,
    /** How much pen pressure changes the size. */
    val pressureSize: Float = 0.5f,
    /** Opacity of each stamp. */
    val flow: Float = 0.8f,
    /** Random hue variation per stamp. */
    val hueJitter: Float = 0f,
    /** Width/height of the tip (0.1..1). */
    val roundness: Float = 1f,
    val glow: Boolean = false,
) {
    fun sanitized() = copy(
        spacing = spacing.coerceIn(0.05f, 3f).finiteOr(0.25f),
        sizeJitter = sizeJitter.coerceIn(0f, 1f).finiteOr(0f),
        opacityJitter = opacityJitter.coerceIn(0f, 1f).finiteOr(0f),
        scatter = scatter.coerceIn(0f, 3f).finiteOr(0f),
        angleDeg = angleDeg.finiteOr(0f) % 360f,
        angleJitter = angleJitter.coerceIn(0f, 1f).finiteOr(0f),
        taper = taper.coerceIn(0f, 0.5f).finiteOr(0f),
        pressureSize = pressureSize.coerceIn(0f, 1f).finiteOr(0.5f),
        flow = flow.coerceIn(0.02f, 1f).finiteOr(0.8f),
        hueJitter = hueJitter.coerceIn(0f, 1f).finiteOr(0f),
        roundness = roundness.coerceIn(0.1f, 1f).finiteOr(1f),
    )
}

/** A brush in the user's library. */
data class SavedBrush(val id: String, val name: String, val brush: CustomBrush, val createdAtMillis: Long)

/** Phase 8: one-tap looks for imported images. */
@Serializable
enum class ImageFilter { NONE, GRAYSCALE, SEPIA, INVERT, VINTAGE, COOL, WARM, NOIR }

@Serializable
enum class ShapeKind { LINE, ARROW, RECTANGLE, ELLIPSE, TRIANGLE, STAR }

/** One drawing operation. Operations are applied in order within their layer. */
@Serializable
sealed interface DrawOp {
    val id: String

    /** Points are flattened triples `x, y, pressure` in canvas pixels; pressure is 0..1. */
    @Serializable
    @SerialName("stroke")
    data class Stroke(
        override val id: String,
        val brush: BrushKind,
        val color: Long,
        val width: Float,
        val opacity: Float = 1f,
        val points: List<Float>,
        /** Phase 8: the parameters of a [BrushKind.CUSTOM] stroke. */
        val custom: CustomBrush? = null,
    ) : DrawOp {
        val pointCount: Int get() = points.size / 3
    }

    @Serializable
    @SerialName("shape")
    data class Shape(
        override val id: String,
        val shape: ShapeKind,
        val x1: Float,
        val y1: Float,
        val x2: Float,
        val y2: Float,
        val color: Long,
        val strokeWidth: Float,
        /** Fill colour, or null for an outline only. */
        val fillColor: Long? = null,
    ) : DrawOp

    /** Flood fill from a seed point, sampling the pixels of its own layer. */
    @Serializable
    @SerialName("fill")
    data class Fill(override val id: String, val x: Float, val y: Float, val color: Long, val tolerance: Int = 32) : DrawOp

    /**
     * An imported image, centred at (cx, cy), drawn at width × height and rotated. [imageKey] is
     * local to the document; [Drawing.images] maps it to a media asset. That way the document file
     * never has to be rewritten when files are copied or re-stored.
     */
    @Serializable
    @SerialName("image")
    data class Image(
        override val id: String,
        val imageKey: String,
        val cx: Float,
        val cy: Float,
        val width: Float,
        val height: Float,
        val rotationDeg: Float = 0f,
        val opacity: Float = 1f,
        // Phase 8: image manipulation. Crop is normalised (0..1) in the source image.
        val flipX: Boolean = false,
        val flipY: Boolean = false,
        val cropLeft: Float = 0f,
        val cropTop: Float = 0f,
        val cropRight: Float = 1f,
        val cropBottom: Float = 1f,
        /** −1..1 each; hue in degrees (−180..180). */
        val brightness: Float = 0f,
        val contrast: Float = 0f,
        val saturation: Float = 0f,
        val hueDeg: Float = 0f,
        val filter: ImageFilter = ImageFilter.NONE,
    ) : DrawOp

    /**
     * Phase 8: a selection lifted and moved, scaled, rotated or flipped ([keepOriginal]: duplicated). [region] is a
     * polygon (`x, y` pairs, canvas pixels) of the pixels taken from this layer as they were just before this op.
     */
    @Serializable
    @SerialName("lift")
    data class Lift(
        override val id: String,
        val region: List<Float>,
        val dx: Float = 0f,
        val dy: Float = 0f,
        val scale: Float = 1f,
        val rotationDeg: Float = 0f,
        val flipX: Boolean = false,
        val keepOriginal: Boolean = false,
    ) : DrawOp

    /** Phase 8: deletes the pixels inside a selection. */
    @Serializable
    @SerialName("clear_region")
    data class ClearRegion(override val id: String, val region: List<Float>) : DrawOp

    /** Phase 8: fills a selection with a colour. */
    @Serializable
    @SerialName("fill_region")
    data class FillRegion(override val id: String, val region: List<Float>, val color: Long) : DrawOp
}

// ───────────────────────────── Photos ─────────────────────────────

@Serializable
enum class PhotoFrame { NONE, THIN, POLAROID, FILM, GLOW, MAT }

@Serializable
enum class CaptionPosition { BELOW, OVERLAY_BOTTOM, OVERLAY_TOP }

/**
 * Non-destructive photo edits. The original file is never changed, so every edit can be undone or
 * adjusted later. The crop rectangle is normalised (0..1) in the rotated image's coordinates.
 */
@Serializable
data class PhotoEdit(
    val cropLeft: Float = 0f,
    val cropTop: Float = 0f,
    val cropRight: Float = 1f,
    val cropBottom: Float = 1f,
    /** Clockwise quarter turns, 0..3. */
    val quarterTurns: Int = 0,
    /** Fine rotation, −45..45 degrees. */
    val straightenDeg: Float = 0f,
    val flipHorizontal: Boolean = false,
    /** −1..1 each. 0 = unchanged. */
    val brightness: Float = 0f,
    val contrast: Float = 0f,
    val saturation: Float = 0f,
    val warmth: Float = 0f,
    val frame: PhotoFrame = PhotoFrame.NONE,
    val captionPosition: CaptionPosition = CaptionPosition.BELOW,
    /** Zoom (1..4) and pan (−1..1 of the free space) of the cropped image inside its frame. */
    val zoom: Float = 1f,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
) {
    fun sanitized(): PhotoEdit {
        val l = cropLeft.coerceIn(0f, 1f).finiteOr(0f)
        val t = cropTop.coerceIn(0f, 1f).finiteOr(0f)
        val r = cropRight.coerceIn(0f, 1f).finiteOr(1f)
        val b = cropBottom.coerceIn(0f, 1f).finiteOr(1f)
        val validCrop = r - l >= MIN_CROP && b - t >= MIN_CROP
        return copy(
            cropLeft = if (validCrop) l else 0f,
            cropTop = if (validCrop) t else 0f,
            cropRight = if (validCrop) r else 1f,
            cropBottom = if (validCrop) b else 1f,
            quarterTurns = ((quarterTurns % 4) + 4) % 4,
            straightenDeg = straightenDeg.coerceIn(-45f, 45f).finiteOr(0f),
            brightness = brightness.coerceIn(-1f, 1f).finiteOr(0f),
            contrast = contrast.coerceIn(-1f, 1f).finiteOr(0f),
            saturation = saturation.coerceIn(-1f, 1f).finiteOr(0f),
            warmth = warmth.coerceIn(-1f, 1f).finiteOr(0f),
            zoom = zoom.coerceIn(1f, 4f).finiteOr(1f),
            offsetX = offsetX.coerceIn(-1f, 1f).finiteOr(0f),
            offsetY = offsetY.coerceIn(-1f, 1f).finiteOr(0f),
        )
    }

    companion object {
        const val MIN_CROP = 0.05f
    }
}

// ───────────────────────────── 3D objects ─────────────────────────────

@Serializable
enum class PrimitiveShape { CUBE, SPHERE, PYRAMID, CYLINDER, CONE, TORUS, CRYSTAL, CAPSULE }

@Serializable
enum class MaterialKind { MATTE, GLOSSY, METALLIC, GLASS, EMISSIVE }

/** Phase 8: light set-ups for previewing a 3D object (in AR the real, estimated light is used). */
@Serializable
enum class LightPreset { STUDIO, DAYLIGHT, SUNSET, NIGHT, NEON }

/** Phase 8: which point of the object stands on the surface it is placed on. */
@Serializable
enum class ModelPivot {
    /** Its base rests on the surface. */
    BASE,
    /** Its centre is at the surface (half sunk in, like a stone in sand). */
    CENTER,
}

// ───────────────────────────── The content subclasses ─────────────────────────────

/** A formatted text note. */
@Serializable
@SerialName("rich_text")
data class RichText(
    val text: String,
    val spans: List<TextSpan> = emptyList(),
    val style: TextNoteStyle = TextNoteStyle(),
) : GhostContent {
    companion object {
        const val MAX_LENGTH = 20_000
    }
}

/** A handwritten page. The strokes live in the [documentAssetId] file; [renderAssetId] is a PNG of it. */
@Serializable
@SerialName("handwriting")
data class Handwriting(
    val documentAssetId: String,
    val renderAssetId: String,
    val width: Int,
    val height: Int,
    val strokeCount: Int,
) : GhostContent {
    override val mediaIds: Set<String> get() = setOf(documentAssetId, renderAssetId)
    override fun remapMedia(map: Map<String, String>) =
        copy(documentAssetId = map[documentAssetId] ?: documentAssetId, renderAssetId = map[renderAssetId] ?: renderAssetId)
}

/** A layered drawing. [images] maps the document's image keys to imported image assets. */
@Serializable
@SerialName("drawing")
data class Drawing(
    val documentAssetId: String,
    val renderAssetId: String,
    val width: Int,
    val height: Int,
    val layerCount: Int,
    val images: Map<String, String> = emptyMap(),
) : GhostContent {
    override val mediaIds: Set<String> get() = setOf(documentAssetId, renderAssetId) + images.values
    override fun remapMedia(map: Map<String, String>) = copy(
        documentAssetId = map[documentAssetId] ?: documentAssetId,
        renderAssetId = map[renderAssetId] ?: renderAssetId,
        images = images.mapValues { (_, id) -> map[id] ?: id },
    )
}

/** A photo: the untouched original, a rendered copy with the edits applied, and the edits. */
@Serializable
@SerialName("photo")
data class Photo(
    val originalAssetId: String,
    val renderAssetId: String,
    val originalWidth: Int,
    val originalHeight: Int,
    val edit: PhotoEdit = PhotoEdit(),
    val caption: String = "",
) : GhostContent {
    override val mediaIds: Set<String> get() = setOf(originalAssetId, renderAssetId)
    override fun remapMedia(map: Map<String, String>) =
        copy(originalAssetId = map[originalAssetId] ?: originalAssetId, renderAssetId = map[renderAssetId] ?: renderAssetId)

    companion object {
        const val CAPTION_MAX_LENGTH = 280
    }
}

/** Phase 8: what a recording captured. */
@Serializable
enum class ClipKind { VOICE, AMBIENT }

/** A span of time inside a recording, `[startMs, endMs)`. */
@Serializable
data class TimeRange(val startMs: Long, val endMs: Long) {
    val lengthMs: Long get() = (endMs - startMs).coerceAtLeast(0)
}

/**
 * Phase 8: one recording in an audio ghost, edited non-destructively: the kept part is [trimStartMs]..[trimEndMs]
 * minus [cuts]; [gain] and the fades shape its volume. The original file is never changed.
 */
@Serializable
data class AudioClip(
    val id: String,
    val assetId: String,
    val mimeType: String,
    val durationMs: Long,
    val name: String = "",
    val trimStartMs: Long = 0,
    val trimEndMs: Long = durationMs,
    val cuts: List<TimeRange> = emptyList(),
    /** Volume 0..1. */
    val gain: Float = 1f,
    val fadeInMs: Long = 0,
    val fadeOutMs: Long = 0,
    /** Peak levels 0..1, evenly spaced over the whole recording. */
    val waveform: List<Float> = emptyList(),
    val kind: ClipKind = ClipKind.VOICE,
    val recordedAtMs: Long = 0,
)

/** Phase 8: a named point in an audio ghost's timeline (program time, after edits). */
@Serializable
data class AudioMarker(val id: String, val atMs: Long, val label: String)

/**
 * A voice recording. Trimming is non-destructive: playback and the waveform use
 * [trimStartMs]..[trimEndMs], and the original recording is kept so the trim can be changed later.
 *
 * Phase 8: an audio ghost can hold several recordings ([clips], played one after another), each edited
 * non-destructively, plus markers, a playback speed and looping. When [clips] is not empty the top-level
 * recording fields describe its first clip (so older views still show something sensible).
 */
@Serializable
@SerialName("audio")
data class Audio(
    val audioAssetId: String,
    val mimeType: String,
    val durationMs: Long,
    val trimStartMs: Long = 0,
    val trimEndMs: Long = durationMs,
    /** Peak levels 0..1, evenly spaced over the whole recording. */
    val waveform: List<Float> = emptyList(),
    val clips: List<AudioClip> = emptyList(),
    val markers: List<AudioMarker> = emptyList(),
    /** Default playback speed, 0.5..2. */
    val speed: Float = 1f,
    val loop: Boolean = false,
) : GhostContent {
    val trimmedDurationMs: Long get() = (trimEndMs - trimStartMs).coerceAtLeast(0)

    /** Every recording: [clips], or the single Phase 2 recording as one clip. */
    val allClips: List<AudioClip> get() = clips.ifEmpty {
        listOf(AudioClip("main", audioAssetId, mimeType, durationMs, "", trimStartMs, trimEndMs, waveform = waveform))
    }

    override val mediaIds: Set<String> get() = setOf(audioAssetId) + clips.map { it.assetId }
    override fun remapMedia(map: Map<String, String>) = copy(
        audioAssetId = map[audioAssetId] ?: audioAssetId,
        clips = clips.map { it.copy(assetId = map[it.assetId] ?: it.assetId) },
    )

    companion object {
        const val MIN_TRIMMED_MS = 300L
        const val MAX_RECORDING_MS = 10 * 60 * 1000L
        /** Phase 8: ambient recordings can be longer. */
        const val MAX_AMBIENT_MS = 30 * 60 * 1000L
        const val MAX_CLIPS = 24
        const val MAX_MARKERS = 50
        const val MIN_SPEED = 0.5f
        const val MAX_SPEED = 2f
    }
}

/** A sticker or decorative element from the built-in catalogue. */
@Serializable
@SerialName("sticker")
data class Sticker(
    val stickerId: String,
    val tint: Long = 0xFF8EB89D,
    val size: Float = 160f,
    val rotationDeg: Float = 0f,
    /** Text shown on stickers that carry a label (ribbons, tags). */
    val label: String = "",
    val glow: Boolean = false,
) : GhostContent {
    companion object {
        const val LABEL_MAX_LENGTH = 40
    }
}

/** A 3D object: a built-in procedural shape, or (Phase 8) a model from the 3D model library. */
@Serializable
@SerialName("model3d")
data class Model3D(
    val shape: PrimitiveShape = PrimitiveShape.CUBE,
    val color: Long = 0xFF8EB89D,
    val material: MaterialKind = MaterialKind.MATTE,
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
    val scaleZ: Float = 1f,
    val yawDeg: Float = 30f,
    val pitchDeg: Float = 20f,
    val autoRotate: Boolean = true,
    val wireframe: Boolean = false,
    /** Real-world size of the object's largest side in centimetres, used when placed in AR. */
    val sizeCm: Float = 30f,
    // Phase 8: the 3D object studio.
    /** A model from the 3D model library (glTF/GLB/OBJ) instead of [shape]. The library owns the file. */
    val modelId: String? = null,
    /** Show the model's own colours and textures; off paints it with [color]. */
    val useModelColors: Boolean = true,
    /** How much [color] tints the model's own colours, 0..1. */
    val tintStrength: Float = 0f,
    val opacity: Float = 1f,
    val lighting: LightPreset = LightPreset.STUDIO,
    /** Direction of the preview's key light. */
    val lightAzimuthDeg: Float = -40f,
    val lightElevationDeg: Float = 40f,
    /** Orientation fix in quarter turns about x and z (models made "Z up", or lying on their side). */
    val quarterTurnsX: Int = 0,
    val quarterTurnsZ: Int = 0,
    val pivot: ModelPivot = ModelPivot.BASE,
    /** Raise (or with a negative value lower) the object above the surface it is placed on, in centimetres. */
    val liftCm: Float = 0f,
) : GhostContent {
    fun sanitized() = copy(
        scaleX = scaleX.coerceIn(0.2f, 3f).finiteOr(1f), scaleY = scaleY.coerceIn(0.2f, 3f).finiteOr(1f), scaleZ = scaleZ.coerceIn(0.2f, 3f).finiteOr(1f),
        pitchDeg = pitchDeg.coerceIn(-89f, 89f).finiteOr(20f), yawDeg = (((yawDeg.finiteOr(0f) % 360f) + 360f) % 360f),
        sizeCm = sizeCm.coerceIn(2f, 300f).finiteOr(30f), tintStrength = tintStrength.coerceIn(0f, 1f).finiteOr(0f),
        opacity = opacity.coerceIn(0.2f, 1f).finiteOr(1f), lightAzimuthDeg = (((lightAzimuthDeg.finiteOr(0f) % 360f) + 360f) % 360f),
        lightElevationDeg = lightElevationDeg.coerceIn(5f, 89f).finiteOr(40f),
        quarterTurnsX = ((quarterTurnsX % 4) + 4) % 4, quarterTurnsZ = ((quarterTurnsZ % 4) + 4) % 4,
        liftCm = liftCm.coerceIn(-100f, 200f).finiteOr(0f),
    )
}
