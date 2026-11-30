package com.ghostnotes.ui.feature.studio.canvas

import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.viewModelScope
import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.data.GhostJson
import com.ghostnotes.shared.domain.model.BrushKind
import com.ghostnotes.shared.domain.model.DrawOp
import com.ghostnotes.shared.domain.model.Drawing
import com.ghostnotes.shared.domain.model.DrawingDocument
import com.ghostnotes.shared.domain.model.DrawingLayer
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.model.Handwriting
import com.ghostnotes.shared.domain.model.MediaKind
import com.ghostnotes.shared.domain.model.ObjectStyle
import com.ghostnotes.shared.domain.model.PaperStyle
import com.ghostnotes.shared.domain.model.ShadowStyle
import com.ghostnotes.shared.domain.model.ShapeKind
import com.ghostnotes.shared.domain.repository.DraftMedia
import com.ghostnotes.shared.domain.repository.GhostDraft
import com.ghostnotes.shared.platform.AppPermission
import com.ghostnotes.shared.platform.FileExporter
import com.ghostnotes.shared.platform.MediaPicker
import com.ghostnotes.shared.platform.PermissionController
import com.ghostnotes.ui.feature.studio.StudioSaver
import com.ghostnotes.ui.feature.studio.StudioViewModel
import com.ghostnotes.ui.media.MediaLoader
import com.ghostnotes.ui.platform.ImageCodec
import com.ghostnotes.ui.render.FillCache
import com.ghostnotes.ui.render.ImageLookup
import com.ghostnotes.ui.render.computeFillRegion
import com.ghostnotes.ui.render.ensureAll
import com.ghostnotes.ui.render.renderDocument
import com.ghostnotes.ui.render.resized
import com.ghostnotes.ui.render.strokeHit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.min
import kotlin.uuid.Uuid

enum class CanvasTool { BRUSH, ERASER, STROKE_ERASER, SHAPE, FILL, PAN, IMAGE }

data class CanvasUi(
    val doc: DrawingDocument,
    val activeLayerId: String,
    val tool: CanvasTool = CanvasTool.BRUSH,
    val brush: BrushKind = BrushKind.PEN,
    val color: Long = 0xFFEDF2F4,
    val width: Float = 8f,
    val opacity: Float = 1f,
    val eraserWidth: Float = 24f,
    val shape: ShapeKind = ShapeKind.RECTANGLE,
    val shapeFill: Long? = null,
    val fillTolerance: Int = 32,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    /** An imported image being positioned before it is placed on the active layer. */
    val pendingImage: DrawOp.Image? = null,
    val recentColors: List<Long> = emptyList(),
    /** Bumped when fill regions or images finish loading, so the canvas redraws. */
    val renderVersion: Int = 0,
    val busy: String? = null,
) {
    val activeLayer: DrawingLayer get() = doc.layers.firstOrNull { it.id == activeLayerId } ?: doc.layers.last()
}

/**
 * The editing engine behind the Handwriting and Drawing studios. The document is immutable; every
 * change produces a new document and pushes the old one on the undo stack (capped at [HISTORY]).
 */
class CanvasStudioViewModel(
    objectId: String,
    private val handwriting: Boolean,
    saver: StudioSaver,
    private val loader: MediaLoader,
    private val picker: MediaPicker,
    private val exporter: FileExporter,
    private val permissions: PermissionController,
) : StudioViewModel(objectId, saver, if (handwriting) GhostObjectType.HANDWRITING else GhostObjectType.DRAWING) {

    private val _ui = MutableStateFlow(
        CanvasUi(newDocument(), activeLayerId = "layer-1", brush = BrushKind.PEN, width = if (handwriting) 8f else 10f, color = if (handwriting) 0xFF1B242C else 0xFFEDF2F4),
    )
    val ui: StateFlow<CanvasUi> = _ui.asStateFlow()

    val fills = FillCache()
    private val decoded = HashMap<String, ImageBitmap>()
    val images = ImageLookup { key -> decoded[key] }

    /** Image key → existing asset id, for images that were already saved with this drawing. */
    private var savedImages: Map<String, String> = emptyMap()
    /** Image key → encoded bytes, for images imported in this session. */
    private val newImages = HashMap<String, ByteArray>()

    private val past = ArrayDeque<DrawingDocument>()
    private val future = ArrayDeque<DrawingDocument>()
    private var lastMutationKey: String? = null
    private var strokeEraseKey: String = ""

    init {
        // Last in the property list, so loading an existing object finds every field initialised.
        setContentReady(false)
        start(if (handwriting) ObjectStyle(cornerRadius = 12f, shadow = ShadowStyle.NONE) else ObjectStyle(cornerRadius = 8f, shadow = ShadowStyle.SOFT))
    }

    private fun newDocument(): DrawingDocument = if (handwriting) {
        DrawingDocument(width = 1080, height = 1350, background = 0xFFEDE8DC, paper = PaperStyle.LINED, layers = listOf(DrawingLayer("layer-1", "Ink")))
    } else {
        DrawingDocument(width = 1080, height = 1080, background = 0, paper = PaperStyle.NONE, layers = listOf(DrawingLayer("layer-1", "Layer 1")))
    }

    override suspend fun onLoad(obj: GhostObject): AppResult<Unit> {
        val (docId, imageMap) = when (val c = obj.content) {
            is Handwriting -> c.documentAssetId to emptyMap()
            is Drawing -> c.documentAssetId to c.images
            else -> return AppResult.Err(AppError.Validation("This is not a ${if (handwriting) "handwriting page" else "drawing"}"))
        }
        val doc = when (val r = loader.document(docId)) {
            is AppResult.Ok -> r.value
            is AppResult.Err -> return r
        }
        savedImages = imageMap
        for ((key, assetId) in imageMap) loader.image(assetId, DrawingDocument.MAX_DIMENSION)?.let { decoded[key] = it }
        withContext(saver.dispatchers.default) { fills.ensureAll(doc, images) }
        _ui.update { it.copy(doc = doc, activeLayerId = doc.layers.last().id, color = if (handwriting) 0xFF1B242C else it.color, renderVersion = it.renderVersion + 1) }
        refreshReady()
        return AppResult.Ok(Unit)
    }

    // ───────────── history

    private fun commit(key: String? = null, transform: (DrawingDocument) -> DrawingDocument) {
        val before = _ui.value.doc
        val after = transform(before)
        if (after == before) return
        if (key == null || key != lastMutationKey) {
            past.addLast(before)
            while (past.size > HISTORY) past.removeFirst()
        }
        lastMutationKey = key
        future.clear()
        _ui.update { it.copy(doc = after, canUndo = past.isNotEmpty(), canRedo = false) }
        markDirty()
        refreshReady()
    }

    fun undo() {
        val prev = past.removeLastOrNull() ?: return
        future.addLast(_ui.value.doc)
        lastMutationKey = null
        _ui.update { it.copy(doc = prev, activeLayerId = validLayer(prev, it.activeLayerId), canUndo = past.isNotEmpty(), canRedo = true) }
        markDirty(); refreshReady()
    }

    fun redo() {
        val next = future.removeLastOrNull() ?: return
        past.addLast(_ui.value.doc)
        lastMutationKey = null
        _ui.update { it.copy(doc = next, activeLayerId = validLayer(next, it.activeLayerId), canUndo = true, canRedo = future.isNotEmpty()) }
        markDirty(); refreshReady()
    }

    private fun validLayer(doc: DrawingDocument, id: String) = if (doc.layers.any { it.id == id }) id else doc.layers.last().id

    private fun refreshReady() = setContentReady(_ui.value.doc.opCount > 0)

    private fun updateActiveLayer(key: String? = null, f: (DrawingLayer) -> DrawingLayer) {
        val id = _ui.value.activeLayerId
        commit(key) { d -> d.copy(layers = d.layers.map { if (it.id == id) f(it) else it }) }
    }

    private fun newId() = Uuid.random().toString()

    // ───────────── tools

    fun setTool(t: CanvasTool) = _ui.update { it.copy(tool = t) }
    fun setBrush(b: BrushKind) = _ui.update { it.copy(brush = b, tool = CanvasTool.BRUSH) }
    fun setWidth(w: Float) = _ui.update { if (it.tool == CanvasTool.ERASER) it.copy(eraserWidth = w) else it.copy(width = w) }
    fun setOpacity(a: Float) = _ui.update { it.copy(opacity = a.coerceIn(0.05f, 1f)) }
    fun setShape(s: ShapeKind) = _ui.update { it.copy(shape = s, tool = CanvasTool.SHAPE) }
    fun setShapeFill(c: Long?) = _ui.update { it.copy(shapeFill = c) }
    fun setTolerance(t: Int) = _ui.update { it.copy(fillTolerance = t.coerceIn(0, 255)) }
    fun setColor(c: Long) = _ui.update { it.copy(color = c, recentColors = (listOf(c) + it.recentColors.filter { r -> r != c }).take(8), tool = if (it.tool == CanvasTool.ERASER || it.tool == CanvasTool.STROKE_ERASER || it.tool == CanvasTool.PAN) CanvasTool.BRUSH else it.tool) }

    fun commitStroke(points: List<Float>) {
        if (points.size < 3) return
        val u = _ui.value
        val eraser = u.tool == CanvasTool.ERASER
        val op = DrawOp.Stroke(
            id = newId(),
            brush = if (eraser) BrushKind.ERASER else u.brush,
            color = if (eraser) 0xFF000000 else u.color,
            width = if (eraser) u.eraserWidth else u.width,
            opacity = if (eraser) 1f else u.opacity,
            points = points.map { (it * 10f).toInt() / 10f },
        )
        updateActiveLayer { it.copy(ops = it.ops + op) }
    }

    fun commitShape(x1: Float, y1: Float, x2: Float, y2: Float) {
        val u = _ui.value
        if (kotlin.math.abs(x2 - x1) < 2f && kotlin.math.abs(y2 - y1) < 2f) return
        val op = DrawOp.Shape(newId(), u.shape, x1, y1, x2, y2, u.color, u.width, u.shapeFill)
        updateActiveLayer { it.copy(ops = it.ops + op) }
    }

    fun fillAt(x: Float, y: Float) {
        val u = _ui.value
        if (x < 0 || y < 0 || x >= u.doc.width || y >= u.doc.height) return
        val op = DrawOp.Fill(newId(), x, y, u.color, u.fillTolerance)
        viewModelScope.launch {
            _ui.update { it.copy(busy = "Filling…") }
            val layer = u.activeLayer
            val withOp = layer.copy(ops = layer.ops + op)
            val region = withContext(saver.dispatchers.default) { computeFillRegion(u.doc, withOp, op, fills, images) }
            fills[op.id] = region
            _ui.update { it.copy(busy = null) }
            updateActiveLayer { it.copy(ops = it.ops + op) }
        }
    }

    /** Stroke eraser: removes whole strokes under the finger. One undo step per gesture. */
    fun beginStrokeErase() { lastMutationKey = null; strokeEraseKey = newId() }
    fun strokeEraseAt(x: Float, y: Float) {
        val radius = _ui.value.eraserWidth / 2f
        val layer = _ui.value.activeLayer
        if (layer.ops.none { it is DrawOp.Stroke && it.brush != BrushKind.ERASER && strokeHit(it, x, y, radius) }) return
        updateActiveLayer(key = "erase-$strokeEraseKey") { l -> l.copy(ops = l.ops.filterNot { it is DrawOp.Stroke && it.brush != BrushKind.ERASER && strokeHit(it, x, y, radius) }) }
    }

    /** Clears the active layer (handwriting: the page). Undoable. */
    fun clearCanvas() {
        if (handwriting) commit { d -> d.copy(layers = d.layers.map { it.copy(ops = emptyList()) }) }
        else updateActiveLayer { it.copy(ops = emptyList()) }
    }

    // ───────────── images

    fun importImage(fromCamera: Boolean) = viewModelScope.launch {
        if (fromCamera && !permissions.status(AppPermission.CAMERA).isGranted) {
            if (!permissions.request(AppPermission.CAMERA).isGranted) {
                _save.update { it.copy(error = "Camera permission is needed to take a photo. You can allow it in Settings.") }
                return@launch
            }
        }
        val result = if (fromCamera) picker.capturePhoto() else picker.pickImage()
        val picked = when (result) {
            is AppResult.Err -> { _save.update { it.copy(error = result.error.message) }; return@launch }
            is AppResult.Ok -> result.value ?: return@launch
        }
        val bitmap = withContext(saver.dispatchers.default) { ImageCodec.decode(picked.bytes, DrawingDocument.MAX_DIMENSION) }
            ?: run { _save.update { it.copy(error = "That image could not be read") }; return@launch }
        val key = newId()
        decoded[key] = bitmap
        newImages[key] = picked.bytes
        val doc = _ui.value.doc
        val fit = min(doc.width * 0.7f / bitmap.width, doc.height * 0.7f / bitmap.height)
        val op = DrawOp.Image(newId(), key, doc.width / 2f, doc.height / 2f, bitmap.width * fit, bitmap.height * fit)
        _ui.update { it.copy(pendingImage = op, tool = CanvasTool.IMAGE, renderVersion = it.renderVersion + 1) }
    }

    fun transformPendingImage(dx: Float, dy: Float, zoom: Float, rotation: Float) = _ui.update { u ->
        val p = u.pendingImage ?: return@update u
        val z = zoom.coerceIn(0.5f, 2f)
        u.copy(pendingImage = p.copy(cx = p.cx + dx, cy = p.cy + dy, width = (p.width * z).coerceIn(16f, 4096f), height = (p.height * z).coerceIn(16f, 4096f), rotationDeg = (p.rotationDeg + rotation) % 360f))
    }

    fun setPendingOpacity(a: Float) = _ui.update { u -> u.copy(pendingImage = u.pendingImage?.copy(opacity = a.coerceIn(0.05f, 1f))) }

    fun placePendingImage() {
        val p = _ui.value.pendingImage ?: return
        _ui.update { it.copy(pendingImage = null, tool = CanvasTool.BRUSH) }
        updateActiveLayer { it.copy(ops = it.ops + p) }
    }

    fun cancelPendingImage() = _ui.update { it.copy(pendingImage = null, tool = CanvasTool.BRUSH) }

    // ───────────── layers

    fun selectLayer(id: String) = _ui.update { it.copy(activeLayerId = id) }

    fun addLayer() {
        val d = _ui.value.doc
        if (d.layers.size >= DrawingDocument.MAX_LAYERS) { _save.update { it.copy(error = "A drawing can have up to ${DrawingDocument.MAX_LAYERS} layers") }; return }
        val id = newId()
        commit { it.copy(layers = it.layers + DrawingLayer(id, "Layer ${it.layers.size + 1}")) }
        _ui.update { it.copy(activeLayerId = id) }
    }

    fun duplicateLayer(id: String) {
        val d = _ui.value.doc
        if (d.layers.size >= DrawingDocument.MAX_LAYERS) { _save.update { it.copy(error = "A drawing can have up to ${DrawingDocument.MAX_LAYERS} layers") }; return }
        val src = d.layers.firstOrNull { it.id == id } ?: return
        val copyId = newId()
        // Fill operations keep their ids: their regions depend only on the operations before them, which are identical.
        val copy = src.copy(id = copyId, name = "${src.name} copy".take(40))
        commit { doc -> doc.copy(layers = doc.layers.flatMap { if (it.id == id) listOf(it, copy) else listOf(it) }) }
        _ui.update { it.copy(activeLayerId = copyId) }
    }

    fun deleteLayer(id: String) {
        if (_ui.value.doc.layers.size <= 1) { updateActiveLayer { it.copy(ops = emptyList()) }; return }
        commit { d -> d.copy(layers = d.layers.filterNot { it.id == id }) }
        _ui.update { it.copy(activeLayerId = validLayer(it.doc, it.activeLayerId)) }
    }

    fun toggleLayerVisible(id: String) = commit { d -> d.copy(layers = d.layers.map { if (it.id == id) it.copy(visible = !it.visible) else it }) }
    fun setLayerOpacity(id: String, a: Float) = commit(key = "opacity-$id") { d -> d.copy(layers = d.layers.map { if (it.id == id) it.copy(opacity = a.coerceIn(0f, 1f)) else it }) }
    fun renameLayer(id: String, name: String) = commit { d -> d.copy(layers = d.layers.map { if (it.id == id) it.copy(name = name.trim().take(40).ifEmpty { it.name }) else it }) }

    /** Moves a layer up (towards the front) or down. Layers are drawn first to last. */
    fun moveLayer(id: String, up: Boolean) = commit { d ->
        val i = d.layers.indexOfFirst { it.id == id }
        val j = if (up) i + 1 else i - 1
        if (i < 0 || j !in d.layers.indices) d
        else d.copy(layers = d.layers.toMutableList().also { val t = it[i]; it[i] = it[j]; it[j] = t })
    }

    // ───────────── canvas

    fun setBackground(c: Long) = commit(key = "bg") { it.copy(background = c) }
    fun setPaper(p: PaperStyle) = commit { it.copy(paper = p) }

    fun resizeCanvas(w: Int, h: Int, scaleContent: Boolean) {
        val before = _ui.value.doc
        val after = before.resized(w, h, scaleContent)
        if (after.width == before.width && after.height == before.height) return
        viewModelScope.launch {
            _ui.update { it.copy(busy = "Resizing…") }
            fills.clear()
            withContext(saver.dispatchers.default) { fills.ensureAll(after, images) }
            commit { after }
            _ui.update { it.copy(busy = null, renderVersion = it.renderVersion + 1) }
        }
    }

    fun export() = viewModelScope.launch {
        _ui.update { it.copy(busy = "Exporting…") }
        val png = withContext(saver.dispatchers.default) { ImageCodec.encodePng(renderDocument(_ui.value.doc, fills, images)) }
        _ui.update { it.copy(busy = null) }
        val name = (_save.value.title.ifBlank { if (handwriting) "handwriting" else "drawing" }).replace(Regex("[^A-Za-z0-9 _-]"), "").trim().ifEmpty { "ghost" } + ".png"
        when (val r = exporter.export(name, "image/png", png)) {
            is AppResult.Ok -> if (r.value) _save.update { it.copy(status = "Exported $name") }
            is AppResult.Err -> _save.update { it.copy(error = r.error.message) }
        }
    }

    // ───────────── save

    override suspend fun buildDraft(title: String, description: String, style: ObjectStyle): AppResult<GhostDraft> {
        val doc = _ui.value.doc
        if (doc.opCount == 0) return AppResult.Err(AppError.Validation("Draw something first"))
        val render = ImageCodec.encodePng(renderDocument(doc, fills, images, maxDimension = DrawingDocument.MAX_DIMENSION))
        val json = GhostJson.encodeToString(DrawingDocument.serializer(), doc).encodeToByteArray()
        val media = mutableListOf(
            DraftMedia("new:doc", MediaKind.DOCUMENT, json, "application/json", "json"),
            DraftMedia("new:render", MediaKind.RENDER, render, "image/png", "png"),
        )
        val content = if (handwriting) {
            Handwriting("new:doc", "new:render", doc.width, doc.height, doc.layers.sumOf { l -> l.ops.count { it is DrawOp.Stroke && it.brush != BrushKind.ERASER } })
        } else {
            val used = doc.imageKeys
            val imageMap = LinkedHashMap<String, String>()
            for (key in used) {
                val saved = savedImages[key]
                if (saved != null) imageMap[key] = saved
                else {
                    val bytes = newImages[key] ?: return AppResult.Err(AppError.Storage("An imported image is missing"))
                    media += DraftMedia("new:img-$key", MediaKind.IMAGE, bytes, "image/jpeg", "jpg")
                    imageMap[key] = "new:img-$key"
                }
            }
            Drawing("new:doc", "new:render", doc.width, doc.height, doc.layers.size, imageMap)
        }
        return AppResult.Ok(GhostDraft(type, title, description, content, style, media))
    }

    companion object {
        const val HISTORY = 60
    }
}
