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
)

@Serializable
enum class BrushKind {
    PEN, PENCIL, MARKER, HIGHLIGHTER, FOUNTAIN, BRUSH, AIRBRUSH, NEON, CALLIGRAPHY,
    /** Removes pixels from its layer. */
    ERASER,
}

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
    ) : DrawOp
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

/**
 * A voice recording. Trimming is non-destructive: playback and the waveform use
 * [trimStartMs]..[trimEndMs], and the original recording is kept so the trim can be changed later.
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
) : GhostContent {
    val trimmedDurationMs: Long get() = (trimEndMs - trimStartMs).coerceAtLeast(0)
    override val mediaIds: Set<String> get() = setOf(audioAssetId)
    override fun remapMedia(map: Map<String, String>) = copy(audioAssetId = map[audioAssetId] ?: audioAssetId)

    companion object {
        const val MIN_TRIMMED_MS = 300L
        const val MAX_RECORDING_MS = 10 * 60 * 1000L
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

/** A procedural 3D object. Imported 3D assets come in Phase 8. */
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
) : GhostContent
