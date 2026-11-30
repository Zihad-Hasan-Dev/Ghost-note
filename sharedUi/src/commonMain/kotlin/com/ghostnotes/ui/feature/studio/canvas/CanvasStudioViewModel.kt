package com.ghostnotes.ui.feature.studio.canvas

import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.viewModelScope
import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.data.GhostJson
import com.ghostnotes.shared.data.repository.CustomBrushRepository
import com.ghostnotes.shared.domain.creative.SelectionGeometry
import com.ghostnotes.shared.domain.model.BrushKind
import com.ghostnotes.shared.domain.model.CustomBrush
import com.ghostnotes.shared.domain.model.DrawOp
import com.ghostnotes.shared.domain.model.Drawing
import com.ghostnotes.shared.domain.model.DrawingDocument
import com.ghostnotes.shared.domain.model.DrawingLayer
import com.ghostnotes.shared.domain.model.EffectType
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.model.Handwriting
import com.ghostnotes.shared.domain.model.LayerBlend
import com.ghostnotes.shared.domain.model.LayerEffect
import com.ghostnotes.shared.domain.model.MediaKind
import com.ghostnotes.shared.domain.model.ObjectStyle
import com.ghostnotes.shared.domain.model.PaperStyle
import com.ghostnotes.shared.domain.model.SavedBrush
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
import com.ghostnotes.ui.render.DrawingSvg
import com.ghostnotes.ui.render.FillCache
import com.ghostnotes.ui.render.ImageLookup
import com.ghostnotes.ui.render.computeFillRegion
import com.ghostnotes.ui.render.computeLift
import com.ghostnotes.ui.render.ensureAll
import com.ghostnotes.ui.render.needsComposite
import com.ghostnotes.ui.render.renderDocument
import com.ghostnotes.ui.render.resized
import com.ghostnotes.ui.render.strokeHit
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.uuid.Uuid

enum class CanvasTool { BRUSH, ERASER, STROKE_ERASER, SHAPE, FILL, PAN, IMAGE, SELECT_RECT, SELECT_LASSO, TRANSFORM, EDIT_IMAGE }

enum class ExportFormat(val label: String, val mime: String, val ext: String) {
    PNG("PNG", "image/png", "png"), JPEG("JPEG", "image/jpeg", "jpg"), WEBP("WebP", "image/webp", "webp"), SVG("SVG (vector)", "image/svg+xml", "svg"),
}

data class ExportOptions(
    val format: ExportFormat = ExportFormat.PNG,
    /** 0.25..2 of the canvas size. */
    val scale: Float = 1f,
    /** Leave out the background colour and paper. */
    val transparent: Boolean = false,
    /** Export only this layer. */
    val layerId: String? = null,
    val quality: Int = 90,
)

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
    // Phase 8
    /** The user's brush in use when [brush] is CUSTOM. */
    val custom: CustomBrush? = null,
    val customName: String? = null,
    /** The selection on the active layer: a polygon in canvas pixels. */
    val selection: List<Float>? = null,
    /** The lift that moving the selection edits (until the selection changes). */
    val activeLiftId: String? = null,
    /** The imported image being edited (EDIT_IMAGE). */
    val selectedImageId: String? = null,
    /** The finished look (blend modes, clipping, effects), rendered in the background when the document needs it. */
    val composite: ImageBitmap? = null,
    val export: ExportOptions = ExportOptions(),
) {
    val activeLayer: DrawingLayer get() = doc.layers.firstOrNull { it.id == activeLayerId } ?: doc.layers.last()
    val activeLift: DrawOp.Lift? get() = activeLiftId?.let { id -> activeLayer.ops.firstOrNull { it.id == id } as? DrawOp.Lift }
    val selectedImage: DrawOp.Image? get() = selectedImageId?.let { id -> activeLayer.ops.firstOrNull { it.id == id } as? DrawOp.Image }
    /** The selection where it is now (moved with its lift). */
    val shownSelection: List<Float>? get() {
        val sel = selection ?: return null
        val l = activeLift ?: return sel
        return SelectionGeometry.transformed(sel, l.dx, l.dy, l.scale, l.rotationDeg, l.flipX)
    }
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
    private val brushLibrary: CustomBrushRepository? = null,
) : StudioViewModel(objectId, saver, if (handwriting) GhostObjectType.HANDWRITING else GhostObjectType.DRAWING) {

    private val _ui = MutableStateFlow(
        CanvasUi(newDocument(), activeLayerId = "layer-1", brush = BrushKind.PEN, width = if (handwriting) 8f else 10f, color = if (handwriting) 0xFF1B242C else 0xFFEDF2F4),
    )
    val ui: StateFlow<CanvasUi> = _ui.asStateFlow()

    val brushes: StateFlow<List<SavedBrush>> = (brushLibrary?.observeAll() ?: kotlinx.coroutines.flow.flowOf(emptyList()))
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val fills = FillCache()
    private val decoded = HashMap<String, ImageBitmap>()
    val images = ImageLookup { key -> decoded[key] }

    /** Image key → existing asset id, for images that were already saved with this drawing. */
    private var savedImages: Map<String, String> = emptyMap()
    /** Image key → encoded bytes and MIME type, for images imported or created in this session. */
    private val newImages = HashMap<String, Pair<ByteArray, String>>()

    private val past = ArrayDeque<DrawingDocument>()
    private val future = ArrayDeque<DrawingDocument>()
    private var lastMutationKey: String? = null
    private var strokeEraseKey: String = ""
    private var gestureKey: String = ""
    private var compositeJob: Job? = null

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
        refreshComposite()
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
        refreshComposite()
    }

    fun undo() {
        val prev = past.removeLastOrNull() ?: return
        future.addLast(_ui.value.doc)
        lastMutationKey = null
        _ui.update { it.copy(doc = prev, activeLayerId = validLayer(prev, it.activeLayerId), canUndo = past.isNotEmpty(), canRedo = true) }
        markDirty(); refreshReady(); refreshComposite()
    }

    fun redo() {
        val next = future.removeLastOrNull() ?: return
        past.addLast(_ui.value.doc)
        lastMutationKey = null
        _ui.update { it.copy(doc = next, activeLayerId = validLayer(next, it.activeLayerId), canUndo = true, canRedo = future.isNotEmpty()) }
        markDirty(); refreshReady(); refreshComposite()
    }

    private fun validLayer(doc: DrawingDocument, id: String) = if (doc.layers.any { it.id == id }) id else doc.layers.last().id

    private fun refreshReady() = setContentReady(_ui.value.doc.opCount > 0)

    private fun error(text: String) = _save.update { it.copy(error = text) }

    /** Changes the active layer, unless it is locked. */
    private fun updateActiveLayer(key: String? = null, f: (DrawingLayer) -> DrawingLayer): Boolean {
        val layer = _ui.value.activeLayer
        if (layer.locked) { error("“${layer.name}” is locked. Unlock it in Layers to change it."); return false }
        val id = layer.id
        commit(key) { d -> d.copy(layers = d.layers.map { if (it.id == id) f(it) else it }) }
        return true
    }

    private fun updateLayer(id: String, key: String? = null, f: (DrawingLayer) -> DrawingLayer) =
        commit(key) { d -> d.copy(layers = d.layers.map { if (it.id == id) f(it) else it }) }

    private fun newId() = Uuid.random().toString()

    /**
     * Re-renders the finished look in the background when the document uses blend modes, clipping or effects
     * (the per-layer live view cannot show those), a moment after the last change.
     */
    private fun refreshComposite() {
        compositeJob?.cancel()
        val doc = _ui.value.doc
        if (!doc.needsComposite()) {
            if (_ui.value.composite != null) _ui.update { it.copy(composite = null) }
            return
        }
        compositeJob = viewModelScope.launch {
            delay(COMPOSITE_DELAY_MS)
            val img = withContext(saver.dispatchers.default) { renderDocument(doc, fills, images, maxDimension = COMPOSITE_MAX) }
            if (_ui.value.doc === doc) _ui.update { it.copy(composite = img) }
        }
    }

    // ───────────── tools

    fun setTool(t: CanvasTool) = _ui.update { it.copy(tool = t, selectedImageId = if (t == CanvasTool.EDIT_IMAGE) it.selectedImageId else null) }
    fun setBrush(b: BrushKind) = _ui.update { it.copy(brush = b, tool = CanvasTool.BRUSH, custom = null, customName = null) }
    fun useCustomBrush(saved: SavedBrush) = _ui.update { it.copy(brush = BrushKind.CUSTOM, custom = saved.brush, customName = saved.name, tool = CanvasTool.BRUSH) }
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
            custom = if (!eraser && u.brush == BrushKind.CUSTOM) (u.custom ?: CustomBrush()).sanitized() else null,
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
        if (u.activeLayer.locked) { error("“${u.activeLayer.name}” is locked. Unlock it in Layers to change it."); return }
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

    /** Starts a new undo step for the next continuous gesture (a drag of a selection or an image). */
    fun beginGesture() { gestureKey = newId(); lastMutationKey = null }

    // ───────────── custom brushes

    fun saveBrush(name: String, brush: CustomBrush, editingId: String?) = viewModelScope.launch {
        val lib = brushLibrary ?: return@launch
        if (editingId == null) {
            when (val r = lib.save(name, brush)) {
                is AppResult.Ok -> useCustomBrush(r.value)
                is AppResult.Err -> error(r.error.message)
            }
        } else {
            when (val r = lib.update(editingId, name, brush)) {
                is AppResult.Ok -> useCustomBrush(SavedBrush(editingId, name.trim(), brush.sanitized(), 0))
                is AppResult.Err -> error(r.error.message)
            }
        }
    }

    fun deleteBrush(id: String) = viewModelScope.launch {
        brushLibrary?.delete(id)
        if (_ui.value.brush == BrushKind.CUSTOM) setBrush(BrushKind.PEN)
    }

    // ───────────── images

    fun importImage(fromCamera: Boolean) = viewModelScope.launch {
        if (fromCamera && !permissions.status(AppPermission.CAMERA).isGranted) {
            if (!permissions.request(AppPermission.CAMERA).isGranted) {
                error("Camera permission is needed to take a photo. You can allow it in Settings.")
                return@launch
            }
        }
        val result = if (fromCamera) picker.capturePhoto() else picker.pickImage()
        val picked = when (result) {
            is AppResult.Err -> { error(result.error.message); return@launch }
            is AppResult.Ok -> result.value ?: return@launch
        }
        val bitmap = withContext(saver.dispatchers.default) { ImageCodec.decode(picked.bytes, DrawingDocument.MAX_DIMENSION) }
            ?: run { error("That image could not be read"); return@launch }
        val key = newId()
        decoded[key] = bitmap
        newImages[key] = picked.bytes to "image/jpeg"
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
        if (_ui.value.activeLayer.locked) { error("“${_ui.value.activeLayer.name}” is locked. Unlock it in Layers to place the image."); return }
        _ui.update { it.copy(pendingImage = null, tool = CanvasTool.EDIT_IMAGE, selectedImageId = p.id) }
        updateActiveLayer { it.copy(ops = it.ops + p) }
    }

    fun cancelPendingImage() = _ui.update { it.copy(pendingImage = null, tool = CanvasTool.BRUSH) }

    /** Picks the topmost image on the active layer under (x, y) for editing. */
    fun selectImageAt(x: Float, y: Float) {
        val hit = _ui.value.activeLayer.ops.filterIsInstance<DrawOp.Image>().lastOrNull { imageContains(it, x, y) }
        _ui.update { it.copy(selectedImageId = hit?.id) }
        if (hit == null) error("Tap an imported image on the current layer to edit it")
    }

    private fun imageContains(op: DrawOp.Image, x: Float, y: Float): Boolean {
        // Into the image's own frame: undo its rotation around the centre.
        val a = -op.rotationDeg * kotlin.math.PI.toFloat() / 180f
        val dx = x - op.cx; val dy = y - op.cy
        val lx = dx * cos(a) - dy * sin(a); val ly = dx * sin(a) + dy * cos(a)
        return kotlin.math.abs(lx) <= op.width / 2f && kotlin.math.abs(ly) <= op.height / 2f
    }

    /** Edits the selected image. Slider moves with the same [key] are one undo step. */
    fun updateSelectedImage(key: String? = null, f: (DrawOp.Image) -> DrawOp.Image) {
        val id = _ui.value.selectedImageId ?: return
        updateActiveLayer(key?.let { "$it-$id" }) { l -> l.copy(ops = l.ops.map { if (it.id == id && it is DrawOp.Image) f(it) else it }) }
    }

    fun transformSelectedImage(dx: Float, dy: Float, zoom: Float, rotation: Float) = updateSelectedImage("move-$gestureKey") { p ->
        val z = zoom.coerceIn(0.5f, 2f)
        p.copy(cx = p.cx + dx, cy = p.cy + dy, width = (p.width * z).coerceIn(16f, 4096f), height = (p.height * z).coerceIn(16f, 4096f), rotationDeg = (p.rotationDeg + rotation) % 360f)
    }

    fun deleteSelectedImage() {
        val id = _ui.value.selectedImageId ?: return
        if (updateActiveLayer { l -> l.copy(ops = l.ops.filterNot { it.id == id }) }) _ui.update { it.copy(selectedImageId = null) }
    }

    // ───────────── selections

    fun setSelection(poly: List<Float>?) {
        val usable = poly?.let { SelectionGeometry.simplify(it, 2f) }?.takeIf { SelectionGeometry.isUsable(it) }
        _ui.update { it.copy(selection = usable, activeLiftId = null) }
    }

    fun clearSelection() = _ui.update { it.copy(selection = null, activeLiftId = null, tool = if (it.tool == CanvasTool.TRANSFORM) CanvasTool.SELECT_RECT else it.tool) }

    fun selectAll() {
        val d = _ui.value.doc
        setSelection(SelectionGeometry.rect(0f, 0f, d.width.toFloat(), d.height.toFloat()))
    }

    /** Lifts the selected pixels so they can be moved, scaled, rotated or flipped. */
    private suspend fun ensureLift(keepOriginal: Boolean = false, dx: Float = 0f, dy: Float = 0f): DrawOp.Lift? {
        val u = _ui.value
        u.activeLift?.let { return it }
        val sel = u.selection ?: run { error("Select an area first"); return null }
        if (u.activeLayer.locked) { error("“${u.activeLayer.name}” is locked. Unlock it in Layers to change it."); return null }
        val op = DrawOp.Lift(newId(), sel, dx = dx, dy = dy, keepOriginal = keepOriginal)
        _ui.update { it.copy(busy = "Selecting…") }
        val layer = u.activeLayer
        val lifted = withContext(saver.dispatchers.default) { computeLift(u.doc, layer.copy(ops = layer.ops + op), op, fills, images) }
        fills.setLift(op.id, lifted)
        _ui.update { it.copy(busy = null) }
        // The user may have deselected, changed layer or edited while the pixels were being lifted: then nothing happens.
        val now = _ui.value
        if (now.selection != sel || now.activeLayerId != layer.id || now.doc !== u.doc) return null
        if (!updateActiveLayer { it.copy(ops = it.ops + op) }) return null
        _ui.update { it.copy(activeLiftId = op.id) }
        return op
    }

    private fun updateLift(key: String?, f: (DrawOp.Lift) -> DrawOp.Lift) {
        val id = _ui.value.activeLiftId ?: return
        updateActiveLayer(key) { l -> l.copy(ops = l.ops.map { if (it.id == id && it is DrawOp.Lift) f(it) else it }) }
    }

    fun startTransform() = viewModelScope.launch { if (ensureLift() != null) _ui.update { it.copy(tool = CanvasTool.TRANSFORM) } }

    fun transformSelection(dx: Float, dy: Float, zoom: Float, rotation: Float) {
        if (_ui.value.activeLift == null) return
        updateLift("lift-$gestureKey") { it.copy(dx = it.dx + dx, dy = it.dy + dy, scale = (it.scale * zoom).coerceIn(0.05f, 20f), rotationDeg = (it.rotationDeg + rotation) % 360f) }
    }

    fun flipSelection() = viewModelScope.launch { if (ensureLift() != null) updateLift(null) { it.copy(flipX = !it.flipX) } }

    fun duplicateSelection() = viewModelScope.launch {
        val sel = _ui.value.shownSelection ?: run { error("Select an area first"); return@launch }
        // A copy of the current pixels, offset so it can be seen; it then moves like any selection.
        _ui.update { it.copy(selection = sel, activeLiftId = null) }
        if (ensureLift(keepOriginal = true, dx = 24f, dy = 24f) != null) _ui.update { it.copy(tool = CanvasTool.TRANSFORM) }
    }

    fun deleteSelection() {
        val sel = _ui.value.shownSelection ?: return
        if (updateActiveLayer { it.copy(ops = it.ops + DrawOp.ClearRegion(newId(), sel)) }) _ui.update { it.copy(activeLiftId = null, selection = sel) }
    }

    fun fillSelection() {
        val sel = _ui.value.shownSelection ?: return
        updateActiveLayer { it.copy(ops = it.ops + DrawOp.FillRegion(newId(), sel, _ui.value.color)) }
        _ui.update { it.copy(activeLiftId = null, selection = sel) }
    }

    /** Copies the selected pixels to a new layer above (stored as an image of their own). */
    fun copySelectionToLayer() = viewModelScope.launch {
        val u = _ui.value
        val sel = u.shownSelection ?: run { error("Select an area first"); return@launch }
        if (u.doc.layers.size >= DrawingDocument.MAX_LAYERS) { error("A drawing can have up to ${DrawingDocument.MAX_LAYERS} layers"); return@launch }
        _ui.update { it.copy(busy = "Copying…") }
        val probe = DrawOp.Lift(newId(), sel, keepOriginal = true)
        val layer = u.activeLayer
        val (png, lifted) = withContext(saver.dispatchers.default) {
            val l = computeLift(u.doc, layer.copy(ops = layer.ops + probe), probe, fills, images)
            ImageCodec.encodePng(l.image) to l
        }
        _ui.update { it.copy(busy = null) }
        val key = newId()
        decoded[key] = lifted.image
        newImages[key] = png to "image/png"
        val op = DrawOp.Image(newId(), key, lifted.origin.x + lifted.image.width / 2f, lifted.origin.y + lifted.image.height / 2f, lifted.image.width.toFloat(), lifted.image.height.toFloat())
        val id = newId()
        commit { d ->
            val i = d.layers.indexOfFirst { it.id == layer.id }
            d.copy(layers = d.layers.toMutableList().also { it.add(i + 1, DrawingLayer(id, "${layer.name} selection".take(40), ops = listOf(op))) })
        }
        _ui.update { it.copy(activeLayerId = id, selection = null, activeLiftId = null, renderVersion = it.renderVersion + 1) }
    }

    // ───────────── layers

    fun selectLayer(id: String) = _ui.update { it.copy(activeLayerId = id, selection = null, activeLiftId = null, selectedImageId = null) }

    fun addLayer() {
        val d = _ui.value.doc
        if (d.layers.size >= DrawingDocument.MAX_LAYERS) { error("A drawing can have up to ${DrawingDocument.MAX_LAYERS} layers"); return }
        val id = newId()
        commit { it.copy(layers = it.layers + DrawingLayer(id, "Layer ${it.layers.size + 1}")) }
        _ui.update { it.copy(activeLayerId = id) }
    }

    fun duplicateLayer(id: String) {
        val d = _ui.value.doc
        if (d.layers.size >= DrawingDocument.MAX_LAYERS) { error("A drawing can have up to ${DrawingDocument.MAX_LAYERS} layers"); return }
        val src = d.layers.firstOrNull { it.id == id } ?: return
        val copyId = newId()
        // Fill and lift operations keep their ids: their results depend only on the operations before them, which are identical.
        val copy = src.copy(id = copyId, name = "${src.name} copy".take(40), locked = false)
        commit { doc -> doc.copy(layers = doc.layers.flatMap { if (it.id == id) listOf(it, copy) else listOf(it) }) }
        _ui.update { it.copy(activeLayerId = copyId) }
    }

    fun deleteLayer(id: String) {
        if (_ui.value.doc.layers.firstOrNull { it.id == id }?.locked == true) { error("Unlock the layer first"); return }
        if (_ui.value.doc.layers.size <= 1) { updateActiveLayer { it.copy(ops = emptyList()) }; return }
        commit { d -> d.copy(layers = d.layers.filterNot { it.id == id }) }
        _ui.update { it.copy(activeLayerId = validLayer(it.doc, it.activeLayerId)) }
    }

    fun toggleLayerVisible(id: String) = updateLayer(id) { it.copy(visible = !it.visible) }
    fun setLayerOpacity(id: String, a: Float) = updateLayer(id, key = "opacity-$id") { it.copy(opacity = a.coerceIn(0f, 1f)) }
    fun renameLayer(id: String, name: String) = updateLayer(id) { it.copy(name = name.trim().take(40).ifEmpty { it.name }) }
    fun setLayerBlend(id: String, blend: LayerBlend) = updateLayer(id) { it.copy(blend = blend) }
    fun toggleLayerLock(id: String) = updateLayer(id) { it.copy(locked = !it.locked) }
    fun toggleLayerClip(id: String) {
        if (_ui.value.doc.layers.firstOrNull()?.id == id) { error("The bottom layer has nothing below it to clip to"); return }
        updateLayer(id) { it.copy(clipToBelow = !it.clipToBelow) }
    }

    /** Moves a layer up (towards the front) or down. Layers are drawn first to last. */
    fun moveLayer(id: String, up: Boolean) = commit { d ->
        val i = d.layers.indexOfFirst { it.id == id }
        val j = if (up) i + 1 else i - 1
        if (i < 0 || j !in d.layers.indices) d
        else d.copy(layers = d.layers.toMutableList().also { val t = it[i]; it[i] = it[j]; it[j] = t })
    }

    /**
     * Merges a layer into the one below it. Because a layer's erasers, selections, blend mode and effects act on
     * that layer only, the two are composited into pixels (a new image), exactly as they look.
     */
    fun mergeDown(id: String) = viewModelScope.launch {
        val d = _ui.value.doc
        val i = d.layers.indexOfFirst { it.id == id }
        if (i <= 0) { error("There is no layer below to merge into"); return@launch }
        val upper = d.layers[i]; val lower = d.layers[i - 1]
        if (upper.locked || lower.locked) { error("Unlock both layers first"); return@launch }
        // The lower layer is rendered on its own here, so its own clipping is kept as a setting of the merged layer.
        val merged = rasterizeLayers(listOf(lower.copy(clipToBelow = false), upper), lower.name) ?: return@launch
        commit { doc -> doc.copy(layers = doc.layers.toMutableList().also { it.removeAt(i); it[i - 1] = merged.copy(id = lower.id, clipToBelow = lower.clipToBelow) }) }
        _ui.update { it.copy(activeLayerId = lower.id, selection = null, activeLiftId = null, renderVersion = it.renderVersion + 1) }
    }

    /** Flattens every visible layer into one (the background stays the canvas background). */
    fun flatten() = viewModelScope.launch {
        val d = _ui.value.doc
        if (d.layers.size < 2) return@launch
        val merged = rasterizeLayers(d.layers, "Flattened") ?: return@launch
        commit { doc -> doc.copy(layers = listOf(merged)) }
        _ui.update { it.copy(activeLayerId = merged.id, selection = null, activeLiftId = null, renderVersion = it.renderVersion + 1) }
    }

    private suspend fun rasterizeLayers(layers: List<DrawingLayer>, name: String): DrawingLayer? {
        val d = _ui.value.doc
        _ui.update { it.copy(busy = "Merging…") }
        val (bmp, png) = withContext(saver.dispatchers.default) {
            val b = renderDocument(d.copy(layers = layers, effects = emptyList()), fills, images, background = false)
            b to ImageCodec.encodePng(b)
        }
        _ui.update { it.copy(busy = null) }
        val key = newId()
        decoded[key] = bmp
        newImages[key] = png to "image/png"
        return DrawingLayer(newId(), name.take(40), ops = listOf(DrawOp.Image(newId(), key, d.width / 2f, d.height / 2f, d.width.toFloat(), d.height.toFloat())))
    }

    // ───────────── effects

    fun addLayerEffect(id: String, type: EffectType) = updateLayer(id) { l ->
        if (l.effects.size >= LayerEffect.MAX_PER_LAYER) l else l.copy(effects = l.effects + LayerEffect(type))
    }

    fun updateLayerEffect(id: String, index: Int, e: LayerEffect) = updateLayer(id, key = "fx-$id-$index") { l ->
        l.copy(effects = l.effects.mapIndexed { i, old -> if (i == index) e.sanitized() else old })
    }

    fun removeLayerEffect(id: String, index: Int) = updateLayer(id) { l -> l.copy(effects = l.effects.filterIndexed { i, _ -> i != index }) }

    fun addCanvasEffect(type: EffectType) = commit { d -> if (d.effects.size >= LayerEffect.MAX_PER_LAYER) d else d.copy(effects = d.effects + LayerEffect(type)) }
    fun updateCanvasEffect(index: Int, e: LayerEffect) = commit(key = "canvas-fx-$index") { d -> d.copy(effects = d.effects.mapIndexed { i, old -> if (i == index) e.sanitized() else old }) }
    fun removeCanvasEffect(index: Int) = commit { d -> d.copy(effects = d.effects.filterIndexed { i, _ -> i != index }) }

    // ───────────── canvas

    fun setBackground(c: Long) = commit(key = "bg") { it.copy(background = c) }
    fun setPaper(p: PaperStyle) = commit { it.copy(paper = p) }

    fun resizeCanvas(w: Int, h: Int, scaleContent: Boolean) {
        val before = _ui.value.doc
        val after = before.resized(w, h, scaleContent)
        if (after.width == before.width && after.height == before.height) return
        viewModelScope.launch {
            _ui.update { it.copy(busy = "Resizing…", selection = null, activeLiftId = null) }
            fills.clear()
            withContext(saver.dispatchers.default) { fills.ensureAll(after, images) }
            commit { after }
            _ui.update { it.copy(busy = null, renderVersion = it.renderVersion + 1) }
        }
    }

    fun setExportOptions(f: (ExportOptions) -> ExportOptions) = _ui.update { it.copy(export = f(it.export)) }

    /** Exports with the chosen format, size, background and layer. */
    fun export() = viewModelScope.launch {
        val u = _ui.value
        val o = u.export
        _ui.update { it.copy(busy = "Exporting…") }
        val base = (_save.value.title.ifBlank { if (handwriting) "handwriting" else "drawing" }).replace(Regex("[^A-Za-z0-9 _-]"), "").trim().ifEmpty { "ghost" }
        val layerName = o.layerId?.let { id -> u.doc.layers.firstOrNull { it.id == id }?.name }
        val name = base + (layerName?.let { " - " + it.replace(Regex("[^A-Za-z0-9 _-]"), "") } ?: "") + "." + o.format.ext
        val bytes = runCatching {
            withContext(saver.dispatchers.default) {
                val scale = o.scale.coerceIn(0.25f, 2f)
                when (o.format) {
                    ExportFormat.SVG -> DrawingSvg.export(u.doc, fills, images, transparent = o.transparent, onlyLayerId = o.layerId, scale = scale).encodeToByteArray()
                    else -> {
                        val bmp = renderDocument(u.doc, fills, images, scaleOverride = scale, onlyLayerId = o.layerId, background = !o.transparent)
                        when (o.format) {
                            ExportFormat.PNG -> ImageCodec.encodePng(bmp)
                            ExportFormat.JPEG -> ImageCodec.encodeJpeg(bmp, o.quality)
                            else -> ImageCodec.encodeWebp(bmp, o.quality)
                        }
                    }
                }
            }
        }
        _ui.update { it.copy(busy = null) }
        val data = bytes.getOrElse { error("Export failed: ${it.message}"); return@launch }
        when (val r = exporter.export(name, o.format.mime, data)) {
            is AppResult.Ok -> if (r.value) _save.update { it.copy(status = "Exported $name") }
            is AppResult.Err -> error(r.error.message)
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
                    val (bytes, mime) = newImages[key] ?: return AppResult.Err(AppError.Storage("An imported image is missing"))
                    val ext = if (mime == "image/png") "png" else "jpg"
                    media += DraftMedia("new:img-$key", MediaKind.IMAGE, bytes, mime, ext)
                    imageMap[key] = "new:img-$key"
                }
            }
            Drawing("new:doc", "new:render", doc.width, doc.height, doc.layers.size, imageMap)
        }
        return AppResult.Ok(GhostDraft(type, title, description, content, style, media))
    }

    companion object {
        const val HISTORY = 60
        const val COMPOSITE_DELAY_MS = 120L
        const val COMPOSITE_MAX = 1280
    }
}
