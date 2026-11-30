package com.ghostnotes.ui.feature.studio.canvas

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.ghostnotes.shared.domain.creative.SelectionGeometry
import com.ghostnotes.shared.domain.model.BrushKind
import com.ghostnotes.shared.domain.model.DrawOp
import com.ghostnotes.ui.render.FillCache
import com.ghostnotes.ui.render.ImageLookup
import com.ghostnotes.ui.render.drawImageOp
import com.ghostnotes.ui.render.drawLayerOps
import com.ghostnotes.ui.render.drawPaper
import com.ghostnotes.ui.render.drawShapeOp
import com.ghostnotes.ui.render.drawStrokeOp
import com.ghostnotes.ui.render.polygonPath
import kotlin.math.min

/** View zoom and pan, kept outside the document so it is never saved or undone. */
class CanvasViewport {
    var zoom by mutableFloatStateOf(1f)
    var pan by mutableStateOf(Offset.Zero)
    fun reset() { zoom = 1f; pan = Offset.Zero }
}

/** Current view geometry, read by the long-lived gesture handler (which must not capture stale values). */
private class Geometry {
    var origin = Offset.Zero
    var scale = 1f
    var fit = 1f
    var viewW = 1f
    var viewH = 1f
    var docW = 1f
    var docH = 1f
    fun toCanvas(p: Offset) = Offset((p.x - origin.x) / scale, (p.y - origin.y) / scale)
}

private val selectionTools = setOf(CanvasTool.SELECT_RECT, CanvasTool.SELECT_LASSO)

/**
 * The drawing surface. One finger draws with the current tool; two fingers always zoom and pan the
 * view (and cancel a stroke that had just started). Every layer is a separate offscreen-composited
 * canvas, so the eraser only removes pixels from its own layer, and layers keep their opacity. A document
 * with blend modes, clipping or effects shows its finished render (made in the background) instead.
 */
@Composable
fun DrawingCanvas(
    ui: CanvasUi,
    fills: FillCache,
    images: ImageLookup,
    viewport: CanvasViewport,
    vm: CanvasStudioViewModel,
    modifier: Modifier = Modifier,
) {
    val live = remember { mutableStateListOf<Float>() }
    val lasso = remember { mutableStateListOf<Float>() }
    var shapeStart by remember { mutableStateOf<Offset?>(null) }
    var shapeEnd by remember { mutableStateOf<Offset?>(null) }
    val state by rememberUpdatedState(ui)

    BoxWithConstraints(modifier.fillMaxSize()) {
        val doc = ui.doc
        val vw = constraints.maxWidth.toFloat()
        val vh = constraints.maxHeight.toFloat()
        val fit = min(vw / doc.width, vh / doc.height) * 0.94f
        val scale = fit * viewport.zoom
        val origin = Offset((vw - doc.width * scale) / 2f, (vh - doc.height * scale) / 2f) + viewport.pan
        val geo = remember { Geometry() }
        geo.origin = origin; geo.scale = scale; geo.fit = fit; geo.viewW = vw; geo.viewH = vh
        geo.docW = doc.width.toFloat(); geo.docH = doc.height.toFloat()

        val transform: DrawScope.(DrawScope.() -> Unit) -> Unit = { block ->
            withTransform({ translate(origin.x, origin.y); scale(scale, scale, Offset.Zero) }) { block() }
        }
        val composite = ui.composite

        // Canvas area, paper and transparency hint.
        Canvas(Modifier.fillMaxSize()) {
            transform {
                val area = Size(doc.width.toFloat(), doc.height.toFloat())
                if (doc.background.toInt() ushr 24 == 0) {
                    val cell = 40f
                    var y = 0f
                    var row = 0
                    while (y < area.height) {
                        var x = if (row % 2 == 0) 0f else cell
                        while (x < area.width) { drawRect(Color.White.copy(alpha = 0.035f), Offset(x, y), Size(min(cell, area.width - x), min(cell, area.height - y))); x += cell * 2 }
                        y += cell; row++
                    }
                }
                if (composite == null) drawPaper(doc)
                drawRect(Color.White.copy(alpha = 0.18f), Offset.Zero, area, style = Stroke(1.5f / scale))
            }
        }

        val renderTick = ui.renderVersion
        if (composite != null) {
            // The finished look (blend modes, clipping, effects), plus the stroke being drawn.
            Canvas(Modifier.fillMaxSize().semantics { contentDescription = "Drawing with effects" }) {
                @Suppress("UNUSED_EXPRESSION") renderTick
                transform {
                    drawImage(composite, dstOffset = IntOffset.Zero, dstSize = IntSize(doc.width, doc.height))
                }
            }
            Canvas(Modifier.fillMaxSize().graphicsLayer { alpha = ui.activeLayer.opacity; compositingStrategy = CompositingStrategy.Offscreen }) {
                transform { clipRect(0f, 0f, doc.width.toFloat(), doc.height.toFloat()) { drawLive(state, live, shapeStart, shapeEnd) } }
            }
        } else {
            for (layer in doc.layers) {
                if (!layer.visible) continue
                val isActive = layer.id == ui.activeLayerId
                Canvas(
                    Modifier.fillMaxSize().graphicsLayer {
                        alpha = layer.opacity
                        compositingStrategy = CompositingStrategy.Offscreen
                    },
                ) {
                    @Suppress("UNUSED_EXPRESSION") renderTick
                    transform {
                        clipRect(0f, 0f, doc.width.toFloat(), doc.height.toFloat()) {
                            drawLayerOps(layer.ops, fills, images)
                            if (isActive) drawLive(state, live, shapeStart, shapeEnd)
                        }
                    }
                }
            }
        }

        // Pending image with its outline, the image being edited, and the selection, above everything.
        Canvas(Modifier.fillMaxSize()) {
            transform {
                ui.pendingImage?.let { p ->
                    drawImageOp(p, images)
                    outline(p, scale)
                }
                ui.selectedImage?.takeIf { ui.tool == CanvasTool.EDIT_IMAGE }?.let { outline(it, scale) }
                val sel = ui.shownSelection
                if (sel != null) {
                    val path = polygonPath(sel)
                    drawPath(path, Color.Black.copy(alpha = 0.7f), style = Stroke(2.5f / scale))
                    drawPath(path, Color.White, style = Stroke(1.5f / scale, pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f / scale, 6f / scale))))
                }
                if (lasso.size >= 4) {
                    val path = polygonPath(lasso.toList())
                    drawPath(path, Color(0xFF8EB89D), style = Stroke(1.5f / scale, pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f / scale, 6f / scale))))
                }
            }
        }

        // Input.
        Canvas(
            Modifier.fillMaxSize()
                .semantics { contentDescription = "Drawing canvas" }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val tool = state.tool
                        var multiTouch = false
                        val start = geo.toCanvas(down.position)
                        when (tool) {
                            CanvasTool.BRUSH, CanvasTool.ERASER -> { live.clear(); live.add(start.x); live.add(start.y); live.add(down.pressure) }
                            CanvasTool.STROKE_ERASER -> { vm.beginStrokeErase(); vm.strokeEraseAt(start.x, start.y) }
                            CanvasTool.SHAPE -> { shapeStart = start; shapeEnd = start }
                            CanvasTool.SELECT_RECT -> { shapeStart = start; shapeEnd = start; lasso.clear() }
                            CanvasTool.SELECT_LASSO -> { lasso.clear(); lasso.add(start.x); lasso.add(start.y) }
                            CanvasTool.TRANSFORM, CanvasTool.EDIT_IMAGE -> vm.beginGesture()
                            else -> Unit
                        }
                        down.consume()
                        var moved = false
                        while (true) {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.filter { it.pressed }
                            if (pressed.isEmpty()) break
                            val manipulates = tool == CanvasTool.IMAGE || tool == CanvasTool.TRANSFORM || (tool == CanvasTool.EDIT_IMAGE && state.selectedImageId != null)
                            if (pressed.size >= 2 || tool == CanvasTool.PAN || manipulates) {
                                if (!multiTouch && pressed.size >= 2) {
                                    multiTouch = true
                                    live.clear(); lasso.clear(); shapeStart = null; shapeEnd = null
                                }
                                val zoom = event.calculateZoom()
                                val pan = event.calculatePan()
                                if (pan != Offset.Zero || zoom != 1f) moved = true
                                when {
                                    tool == CanvasTool.IMAGE -> vm.transformPendingImage(pan.x / geo.scale, pan.y / geo.scale, zoom, event.calculateRotation())
                                    tool == CanvasTool.TRANSFORM -> vm.transformSelection(pan.x / geo.scale, pan.y / geo.scale, zoom, event.calculateRotation())
                                    tool == CanvasTool.EDIT_IMAGE && state.selectedImageId != null -> vm.transformSelectedImage(pan.x / geo.scale, pan.y / geo.scale, zoom, event.calculateRotation())
                                    else -> {
                                        // Zoom around the fingers' centroid: the canvas point under it stays under it.
                                        val centroid = event.calculateCentroid(useCurrent = true)
                                        val c = if (centroid == Offset.Unspecified) Offset(geo.viewW / 2, geo.viewH / 2) else centroid
                                        val q = (c - geo.origin) / geo.scale
                                        val newZoom = (viewport.zoom * zoom).coerceIn(0.5f, 8f)
                                        val newScale = geo.fit * newZoom
                                        val newCenter = Offset((geo.viewW - geo.docW * newScale) / 2f, (geo.viewH - geo.docH * newScale) / 2f)
                                        viewport.pan = c + pan - q * newScale - newCenter
                                        viewport.zoom = newZoom
                                    }
                                }
                            } else if (!multiTouch) {
                                val ch = pressed.first()
                                if (ch.positionChanged()) {
                                    moved = true
                                    val p = geo.toCanvas(ch.position)
                                    when (tool) {
                                        CanvasTool.BRUSH, CanvasTool.ERASER -> { live.add(p.x); live.add(p.y); live.add(ch.pressure) }
                                        CanvasTool.STROKE_ERASER -> vm.strokeEraseAt(p.x, p.y)
                                        CanvasTool.SHAPE, CanvasTool.SELECT_RECT -> shapeEnd = p
                                        CanvasTool.SELECT_LASSO -> { lasso.add(p.x); lasso.add(p.y) }
                                        else -> Unit
                                    }
                                }
                            }
                            event.changes.forEach { it.consume() }
                        }
                        if (!multiTouch) {
                            when (tool) {
                                CanvasTool.BRUSH, CanvasTool.ERASER -> vm.commitStroke(live.toList())
                                CanvasTool.SHAPE -> { val a = shapeStart; val b = shapeEnd; if (a != null && b != null) vm.commitShape(a.x, a.y, b.x, b.y) }
                                CanvasTool.FILL -> vm.fillAt(start.x, start.y)
                                CanvasTool.SELECT_RECT -> {
                                    val a = shapeStart; val b = shapeEnd
                                    if (a != null && b != null && moved) vm.setSelection(SelectionGeometry.rect(a.x, a.y, b.x, b.y)) else vm.clearSelection()
                                }
                                CanvasTool.SELECT_LASSO -> if (lasso.size >= 6) vm.setSelection(lasso.toList()) else vm.clearSelection()
                                CanvasTool.EDIT_IMAGE -> if (!moved) vm.selectImageAt(start.x, start.y)
                                else -> Unit
                            }
                        }
                        live.clear(); lasso.clear(); shapeStart = null; shapeEnd = null
                    }
                },
        ) {
            // The rectangle being dragged by the rectangle selection tool.
            val a = shapeStart; val b = shapeEnd
            if (state.tool == CanvasTool.SELECT_RECT && a != null && b != null) transform {
                drawPath(polygonPath(SelectionGeometry.rect(a.x, a.y, b.x, b.y)), Color(0xFF8EB89D), style = Stroke(1.5f / scale, pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f / scale, 6f / scale))))
            }
        }
    }
}

/** The stroke or shape being drawn right now. */
private fun DrawScope.drawLive(state: CanvasUi, live: List<Float>, shapeStart: Offset?, shapeEnd: Offset?) {
    if (live.size >= 3) {
        val eraser = state.tool == CanvasTool.ERASER
        drawStrokeOp(
            DrawOp.Stroke(
                "live", if (eraser) BrushKind.ERASER else state.brush, state.color,
                if (eraser) state.eraserWidth else state.width, if (eraser) 1f else state.opacity, live.toList(),
                custom = if (!eraser && state.brush == BrushKind.CUSTOM) state.custom else null,
            ),
        )
    }
    val a = shapeStart; val b = shapeEnd
    if (state.tool == CanvasTool.SHAPE && a != null && b != null) drawShapeOp(DrawOp.Shape("live", state.shape, a.x, a.y, b.x, b.y, state.color, state.width, state.shapeFill))
}

private fun DrawScope.outline(p: DrawOp.Image, scale: Float) {
    rotate(p.rotationDeg, Offset(p.cx, p.cy)) {
        drawRect(Color(0xFF8EB89D), Offset(p.cx - p.width / 2, p.cy - p.height / 2), Size(p.width, p.height),
            style = Stroke(2f / scale, pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f / scale, 8f / scale))))
    }
}
