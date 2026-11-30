package com.ghostnotes.ui.feature.studio.canvas

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ghostnotes.shared.domain.model.BrushKind
import com.ghostnotes.shared.domain.model.BrushTip
import com.ghostnotes.shared.domain.model.CustomBrush
import com.ghostnotes.shared.domain.model.DrawOp
import com.ghostnotes.shared.domain.model.DrawingDocument
import com.ghostnotes.shared.domain.model.EffectType
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.ImageFilter
import com.ghostnotes.shared.domain.model.LayerBlend
import com.ghostnotes.shared.domain.model.LayerEffect
import com.ghostnotes.shared.domain.model.PaperStyle
import com.ghostnotes.shared.domain.model.SavedBrush
import com.ghostnotes.shared.domain.model.ShapeKind
import com.ghostnotes.ui.designsystem.GhostIcons
import com.ghostnotes.ui.designsystem.GhostTextButton
import com.ghostnotes.ui.designsystem.GhostTheme
import com.ghostnotes.ui.designsystem.PrimaryButton
import com.ghostnotes.ui.designsystem.SecondaryButton
import com.ghostnotes.ui.designsystem.SectionLabel
import com.ghostnotes.ui.designsystem.ToggleRow
import com.ghostnotes.ui.feature.studio.ChoiceChips
import com.ghostnotes.ui.feature.studio.ColorRow
import com.ghostnotes.ui.feature.studio.DetailsPanel
import com.ghostnotes.ui.feature.studio.LabeledSlider
import com.ghostnotes.ui.feature.studio.StudioScaffold
import com.ghostnotes.ui.feature.studio.StylePanel
import com.ghostnotes.ui.feature.studio.ToolButton
import com.ghostnotes.ui.render.Brushes
import com.ghostnotes.ui.render.Shapes
import com.ghostnotes.ui.render.drawStrokeOp
import com.ghostnotes.ui.render.toArgbLong
import com.ghostnotes.ui.render.toColor
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf
import kotlin.math.roundToInt

@Composable
fun CanvasStudioScreen(
    objectId: String,
    handwriting: Boolean,
    onClose: () -> Unit,
    onSaved: (GhostId) -> Unit,
    vm: CanvasStudioViewModel = koinViewModel(key = "canvas-$handwriting-$objectId") { parametersOf(objectId, handwriting) },
) {
    val save by vm.save.collectAsStateWithLifecycle()
    val ui by vm.ui.collectAsStateWithLifecycle()
    val style by vm.style.collectAsStateWithLifecycle()
    val presets by vm.presets.collectAsStateWithLifecycle()
    val brushes by vm.brushes.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val viewport = remember { CanvasViewport() }
    val tabs = if (handwriting) listOf("Pen", "Page", "Export", "Style", "Details")
    else listOf("Brush", "Select", "Shapes", "Image", "Layers", "Effects", "Canvas", "Export", "Style", "Details")

    StudioScaffold(
        title = when {
            handwriting && save.isEdit -> "Edit handwriting"
            handwriting -> "New handwriting"
            save.isEdit -> "Edit drawing"
            else -> "New drawing"
        },
        save = save,
        tabs = tabs,
        selectedTab = tab,
        onTab = { tab = it },
        onClose = onClose,
        onSave = { vm.save() },
        onSaveWithoutLocation = { vm.save(forceWithoutLocation = true) },
        onSaved = onSaved,
        panelMaxHeight = 300.dp,
        topActions = {
            IconButton(onClick = { tab = tabs.indexOf("Export") }, enabled = ui.doc.opCount > 0 && ui.busy == null) { Icon(GhostIcons.Export, contentDescription = "Export options") }
        },
        preview = {
            Column(Modifier.fillMaxSize()) {
                CanvasToolbar(ui, handwriting, vm, viewport)
                Box(Modifier.weight(1f).fillMaxWidth().clip(MaterialTheme.shapes.medium)) {
                    DrawingCanvas(ui, vm.fills, vm.images, viewport, vm)
                    ui.busy?.let {
                        Text(it, style = MaterialTheme.typography.labelMedium, color = GhostTheme.colors.info,
                            modifier = Modifier.align(Alignment.TopCenter).padding(8.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.shapes.small).padding(horizontal = 10.dp, vertical = 4.dp))
                    }
                }
                if (ui.pendingImage != null) PendingImageBar(vm, ui)
                if (ui.selection != null && !handwriting) SelectionBar(ui, vm)
            }
        },
    ) {
        val section = tabs[tab.coerceIn(0, tabs.lastIndex)]
        when (section) {
            "Pen", "Brush" -> BrushPanel(ui, vm, handwriting, brushes)
            "Select" -> SelectPanel(ui, vm)
            "Shapes" -> ShapePanel(ui, vm)
            "Image" -> ImagePanel(ui, vm)
            "Layers" -> LayersPanel(ui, vm)
            "Effects" -> EffectsPanel(ui, vm)
            "Page", "Canvas" -> CanvasPanel(ui, vm, handwriting, viewport)
            "Export" -> ExportPanel(ui, vm)
            "Style" -> StylePanel(style, vm::setStyle, presets, { vm.savePreset(it) }, { vm.deletePreset(it) })
            else -> DetailsPanel(save, vm::onTitle, vm::onDescription, vm::onAttachLocation)
        }
    }
}

@Composable
private fun CanvasToolbar(ui: CanvasUi, handwriting: Boolean, vm: CanvasStudioViewModel, viewport: CanvasViewport) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ToolButton("Undo", false, vm::undo, GhostIcons.Undo, enabled = ui.canUndo)
        ToolButton("Redo", false, vm::redo, GhostIcons.Redo, enabled = ui.canRedo)
        ToolButton(if (handwriting) "Pen" else "Brush", ui.tool == CanvasTool.BRUSH, { vm.setTool(CanvasTool.BRUSH) }, GhostIcons.Brush)
        ToolButton("Eraser", ui.tool == CanvasTool.ERASER, { vm.setTool(CanvasTool.ERASER) }, GhostIcons.Eraser)
        if (handwriting) ToolButton("Erase strokes", ui.tool == CanvasTool.STROKE_ERASER, { vm.setTool(CanvasTool.STROKE_ERASER) })
        if (!handwriting) {
            ToolButton("Select", ui.tool == CanvasTool.SELECT_RECT, { vm.setTool(CanvasTool.SELECT_RECT) }, GhostIcons.Marquee)
            ToolButton("Lasso", ui.tool == CanvasTool.SELECT_LASSO, { vm.setTool(CanvasTool.SELECT_LASSO) }, GhostIcons.Lasso)
            ToolButton("Shape", ui.tool == CanvasTool.SHAPE, { vm.setTool(CanvasTool.SHAPE) }, GhostIcons.Shape)
            ToolButton("Fill", ui.tool == CanvasTool.FILL, { vm.setTool(CanvasTool.FILL) }, GhostIcons.Fill)
            ToolButton("Import image", false, { vm.importImage(fromCamera = false) }, GhostIcons.Image)
            ToolButton("Edit image", ui.tool == CanvasTool.EDIT_IMAGE, { vm.setTool(CanvasTool.EDIT_IMAGE) }, GhostIcons.Crop)
        }
        ToolButton("Move view", ui.tool == CanvasTool.PAN, { vm.setTool(CanvasTool.PAN) }, GhostIcons.Hand)
        ToolButton("Fit", false, viewport::reset)
        Box(
            Modifier.size(30.dp).clip(CircleShape).background(ui.color.toColor()).border(2.dp, MaterialTheme.colorScheme.outline, CircleShape)
                .semantics { contentDescription = "Current colour" },
        )
    }
}

@Composable
private fun PendingImageBar(vm: CanvasStudioViewModel, ui: CanvasUi) {
    Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
        Text("Drag to move. Pinch to resize and rotate.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        LabeledSlider("Image opacity", ui.pendingImage?.opacity ?: 1f, 0.05f..1f, "${((ui.pendingImage?.opacity ?: 1f) * 100).roundToInt()}%", vm::setPendingOpacity)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton("Cancel", vm::cancelPendingImage, Modifier.weight(1f))
            PrimaryButton("Place image", vm::placePendingImage, Modifier.weight(1f))
        }
    }
}

/** Quick actions while something is selected. */
@Composable
private fun SelectionBar(ui: CanvasUi, vm: CanvasStudioViewModel) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        ToolButton(if (ui.tool == CanvasTool.TRANSFORM) "Moving: drag, pinch" else "Move / scale", ui.tool == CanvasTool.TRANSFORM, vm::startTransform, GhostIcons.Move)
        ToolButton("Duplicate selection", false, vm::duplicateSelection, GhostIcons.Copy)
        ToolButton("Flip selection", false, vm::flipSelection)
        ToolButton("Fill selection", false, vm::fillSelection, GhostIcons.Fill)
        ToolButton("Delete selection", false, vm::deleteSelection, GhostIcons.Trash)
        ToolButton("To new layer", false, vm::copySelectionToLayer, GhostIcons.Layers)
        ToolButton("Deselect", false, vm::clearSelection, GhostIcons.Close)
    }
}

@Composable
private fun BrushPanel(ui: CanvasUi, vm: CanvasStudioViewModel, handwriting: Boolean, brushes: List<SavedBrush>) {
    val erasing = ui.tool == CanvasTool.ERASER || ui.tool == CanvasTool.STROKE_ERASER
    var editing by remember { mutableStateOf<Pair<String?, Pair<String, CustomBrush>>?>(null) }
    editing?.let { (id, nb) ->
        // The brush designer replaces the panel while it is open (inline, so it scrolls with the panel on a phone).
        BrushEditor(nb.first, nb.second, ui.color, isNew = id == null,
            onDismiss = { editing = null },
            onSave = { name, b -> vm.saveBrush(name, b, id); editing = null },
            onDelete = if (id != null) ({ vm.deleteBrush(id); editing = null }) else null,
        )
        return
    }
    if (!erasing) {
        Text(if (handwriting) "Pen" else "Brush", style = MaterialTheme.typography.bodyMedium)
        ChoiceChips(if (handwriting) Brushes.handwriting else Brushes.drawing, ui.brush.takeIf { ui.tool == CanvasTool.BRUSH && it != BrushKind.CUSTOM }, Brushes::label, vm::setBrush)
        if (!handwriting) {
            SectionLabel("My brushes")
            if (brushes.isEmpty()) Text("Make your own brush: tip shape, spacing, scatter, jitter, taper, glow.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            else ChoiceChips(brushes, brushes.firstOrNull { ui.brush == BrushKind.CUSTOM && it.name == ui.customName }, { it.name }, vm::useCustomBrush)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryButton("New brush…", { editing = null to ("My brush ${brushes.size + 1}" to (ui.custom ?: CustomBrush())) }, Modifier.weight(1f))
                val current = brushes.firstOrNull { ui.brush == BrushKind.CUSTOM && it.name == ui.customName }
                if (current != null) SecondaryButton("Edit “${current.name}”", { editing = current.id to (current.name to current.brush) }, Modifier.weight(1f))
            }
        }
    }
    val width = if (erasing) ui.eraserWidth else ui.width
    LabeledSlider(if (erasing) "Eraser size" else "Size", width, 1f..80f, "${width.roundToInt()} px", vm::setWidth)
    if (!erasing) {
        LabeledSlider("Opacity", ui.opacity, 0.05f..1f, "${(ui.opacity * 100).roundToInt()}%", vm::setOpacity)
        if (ui.recentColors.isNotEmpty()) {
            Text("Recent", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ui.recentColors.forEach { c ->
                    Box(Modifier.size(28.dp).clip(CircleShape).background(c.toColor()).clickable(role = Role.Button) { vm.setColor(c) }.semantics { contentDescription = "Recent colour" })
                }
            }
        }
        ColorRow("Colour", ui.color.toColor(), { vm.setColor(it.toArgbLong()) })
    } else {
        Text(
            if (ui.tool == CanvasTool.STROKE_ERASER) "Touch a stroke to remove it completely." else "Rub out ink on the current layer.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (ui.tool == CanvasTool.FILL || !handwriting) {
        SectionLabel("Fill tool")
        LabeledSlider("Fill tolerance", ui.fillTolerance.toFloat(), 0f..128f, "${ui.fillTolerance}", { vm.setTolerance(it.roundToInt()) })
        Text("The fill tool floods the area you tap on the current layer with the current colour.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Designs a stamp-engine brush with a live preview stroke. */
@Composable
private fun BrushEditor(initialName: String, initial: CustomBrush, color: Long, isNew: Boolean, onDismiss: () -> Unit, onSave: (String, CustomBrush) -> Unit, onDelete: (() -> Unit)?) {
    var name by remember { mutableStateOf(initialName) }
    var b by remember { mutableStateOf(initial) }
    Text(if (isNew) "New brush" else "Edit brush", style = MaterialTheme.typography.titleMedium)
    run {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val previewColor = if (color ushr 24 == 0L) 0xFFEDF2F4 else color
                Canvas(Modifier.fillMaxWidth().height(90.dp).clip(MaterialTheme.shapes.medium).background(Color(0xFF0D1216)).semantics { contentDescription = "Brush preview" }) {
                    val pts = ArrayList<Float>()
                    for (i in 0..60) {
                        val t = i / 60f
                        pts += size.width * (0.06f + 0.88f * t); pts += size.height * (0.5f + 0.28f * kotlin.math.sin(t * 6.28f)); pts += 0.3f + 0.7f * kotlin.math.sin(t * 3.14f)
                    }
                    drawStrokeOp(DrawOp.Stroke("preview", BrushKind.CUSTOM, previewColor, 22f, 1f, pts, b))
                }
                OutlinedTextField(name, { name = it.take(40) }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Text("Tip", style = MaterialTheme.typography.bodyMedium)
                ChoiceChips(BrushTip.entries, b.tip, Brushes::tipLabel, { b = b.copy(tip = it) })
                LabeledSlider("Spacing", b.spacing, 0.05f..3f, "${(b.spacing * 100).roundToInt()}%", { b = b.copy(spacing = it) })
                LabeledSlider("Flow", b.flow, 0.02f..1f, "${(b.flow * 100).roundToInt()}%", { b = b.copy(flow = it) })
                LabeledSlider("Size jitter", b.sizeJitter, 0f..1f, "${(b.sizeJitter * 100).roundToInt()}%", { b = b.copy(sizeJitter = it) })
                LabeledSlider("Opacity jitter", b.opacityJitter, 0f..1f, "${(b.opacityJitter * 100).roundToInt()}%", { b = b.copy(opacityJitter = it) })
                LabeledSlider("Scatter", b.scatter, 0f..3f, "${(b.scatter * 100).roundToInt()}%", { b = b.copy(scatter = it) })
                LabeledSlider("Angle", b.angleDeg, 0f..180f, "${b.angleDeg.roundToInt()}°", { b = b.copy(angleDeg = it) })
                LabeledSlider("Angle jitter", b.angleJitter, 0f..1f, "${(b.angleJitter * 100).roundToInt()}%", { b = b.copy(angleJitter = it) })
                LabeledSlider("Roundness", b.roundness, 0.1f..1f, "${(b.roundness * 100).roundToInt()}%", { b = b.copy(roundness = it) })
                LabeledSlider("Taper", b.taper, 0f..0.5f, "${(b.taper * 100).roundToInt()}%", { b = b.copy(taper = it) })
                LabeledSlider("Pressure → size", b.pressureSize, 0f..1f, "${(b.pressureSize * 100).roundToInt()}%", { b = b.copy(pressureSize = it) })
                LabeledSlider("Colour variation", b.hueJitter, 0f..1f, "${(b.hueJitter * 100).roundToInt()}%", { b = b.copy(hueJitter = it) })
                ToggleRow("Follow the stroke", "The tip turns with the direction you draw", b.followStroke) { b = b.copy(followStroke = it) }
                ToggleRow("Glow", "A soft light around every dab", b.glow) { b = b.copy(glow = it) }
            }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        PrimaryButton("Save brush", { onSave(name, b.sanitized()) }, Modifier.weight(1f), enabled = name.isNotBlank())
        GhostTextButton("Cancel", onDismiss)
        onDelete?.let { GhostTextButton("Delete", it, color = GhostTheme.colors.danger) }
    }
}

@Composable
private fun SelectPanel(ui: CanvasUi, vm: CanvasStudioViewModel) {
    Text("Select part of the current layer, then move, scale, rotate (two fingers), flip, duplicate, fill, delete or copy it to a new layer.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SecondaryButton("Rectangle", { vm.setTool(CanvasTool.SELECT_RECT) }, Modifier.weight(1f))
        SecondaryButton("Lasso", { vm.setTool(CanvasTool.SELECT_LASSO) }, Modifier.weight(1f))
        SecondaryButton("Select all", vm::selectAll, Modifier.weight(1f))
    }
    val sel = ui.shownSelection
    if (sel == null) {
        Text(
            when (ui.tool) {
                CanvasTool.SELECT_RECT -> "Drag on the canvas to select a rectangle."
                CanvasTool.SELECT_LASSO -> "Draw around what you want to select."
                else -> "Choose Rectangle or Lasso."
            },
            style = MaterialTheme.typography.bodyMedium,
        )
    } else {
        val bb = com.ghostnotes.shared.domain.creative.SelectionGeometry.bounds(sel)
        bb?.let { Text("Selection ${(it[2] - it[0]).roundToInt()} × ${(it[3] - it[1]).roundToInt()} px on “${ui.activeLayer.name}”", style = MaterialTheme.typography.bodyMedium) }
        ui.activeLift?.let { l ->
            LabeledSlider("Scale", l.scale, 0.1f..4f, "${(l.scale * 100).roundToInt()}%", { v -> vm.beginGesture(); vm.transformSelection(0f, 0f, v / l.scale, 0f) })
            LabeledSlider("Rotate", ((l.rotationDeg % 360f) + 360f) % 360f, 0f..359f, "${l.rotationDeg.roundToInt()}°", { v -> vm.beginGesture(); vm.transformSelection(0f, 0f, 1f, v - l.rotationDeg) })
        }
        Text("Use the buttons under the canvas. Undo goes back one step at a time.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ShapePanel(ui: CanvasUi, vm: CanvasStudioViewModel) {
    Text("Drag on the canvas to draw the shape.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    ChoiceChips(ShapeKind.entries, ui.shape.takeIf { ui.tool == CanvasTool.SHAPE }, Shapes::label, vm::setShape)
    LabeledSlider("Outline width", ui.width, 0f..40f, "${ui.width.roundToInt()} px", vm::setWidth)
    ColorRow("Outline colour", ui.color.toColor(), { vm.setColor(it.toArgbLong()) })
    ColorRow("Fill", ui.shapeFill?.toColor(), { vm.setShapeFill(it.toArgbLong()) }, allowNone = true, onNone = { vm.setShapeFill(null) })
}

@Composable
private fun ImagePanel(ui: CanvasUi, vm: CanvasStudioViewModel) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SecondaryButton("Import from library", { vm.importImage(fromCamera = false) }, Modifier.weight(1f))
        SecondaryButton("Take a photo", { vm.importImage(fromCamera = true) }, Modifier.weight(1f))
    }
    val img = ui.selectedImage
    if (img == null) {
        SecondaryButton("Choose an image on the canvas", { vm.setTool(CanvasTool.EDIT_IMAGE) }, Modifier.fillMaxWidth())
        Text("Tap an imported image on the current layer to edit it: crop, flip, colour, filters; drag and pinch to move, resize and rotate it.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    Text("Editing the selected image", style = MaterialTheme.typography.titleSmall)
    Text("Filter", style = MaterialTheme.typography.bodyMedium)
    ChoiceChips(ImageFilter.entries, img.filter, Brushes::filterLabel, { f -> vm.updateSelectedImage { it.copy(filter = f) } })
    LabeledSlider("Brightness", img.brightness, -1f..1f, "${(img.brightness * 100).roundToInt()}", { v -> vm.updateSelectedImage("bright") { it.copy(brightness = v) } })
    LabeledSlider("Contrast", img.contrast, -1f..1f, "${(img.contrast * 100).roundToInt()}", { v -> vm.updateSelectedImage("contrast") { it.copy(contrast = v) } })
    LabeledSlider("Saturation", img.saturation, -1f..1f, "${(img.saturation * 100).roundToInt()}", { v -> vm.updateSelectedImage("sat") { it.copy(saturation = v) } })
    LabeledSlider("Hue", img.hueDeg, -180f..180f, "${img.hueDeg.roundToInt()}°", { v -> vm.updateSelectedImage("hue") { it.copy(hueDeg = v) } })
    LabeledSlider("Opacity", img.opacity, 0.05f..1f, "${(img.opacity * 100).roundToInt()}%", { v -> vm.updateSelectedImage("alpha") { it.copy(opacity = v) } })
    LabeledSlider("Rotation", ((img.rotationDeg % 360f) + 360f) % 360f, 0f..359f, "${img.rotationDeg.roundToInt()}°", { v -> vm.updateSelectedImage("rot") { it.copy(rotationDeg = v) } })
    SectionLabel("Crop")
    LabeledSlider("Left", img.cropLeft, 0f..0.9f, "${(img.cropLeft * 100).roundToInt()}%", { v -> vm.updateSelectedImage("crop-l") { recrop(it, l = v) } })
    LabeledSlider("Right", 1f - img.cropRight, 0f..0.9f, "${((1f - img.cropRight) * 100).roundToInt()}%", { v -> vm.updateSelectedImage("crop-r") { recrop(it, r = 1f - v) } })
    LabeledSlider("Top", img.cropTop, 0f..0.9f, "${(img.cropTop * 100).roundToInt()}%", { v -> vm.updateSelectedImage("crop-t") { recrop(it, t = v) } })
    LabeledSlider("Bottom", 1f - img.cropBottom, 0f..0.9f, "${((1f - img.cropBottom) * 100).roundToInt()}%", { v -> vm.updateSelectedImage("crop-b") { recrop(it, b = 1f - v) } })
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SecondaryButton("Flip ↔", { vm.updateSelectedImage { it.copy(flipX = !it.flipX) } }, Modifier.weight(1f))
        SecondaryButton("Flip ↕", { vm.updateSelectedImage { it.copy(flipY = !it.flipY) } }, Modifier.weight(1f))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SecondaryButton("Reset look", { vm.updateSelectedImage { it.copy(brightness = 0f, contrast = 0f, saturation = 0f, hueDeg = 0f, filter = ImageFilter.NONE) } }, Modifier.weight(1f))
        SecondaryButton("Remove image", vm::deleteSelectedImage, Modifier.weight(1f))
    }
}

/** Changes the crop and keeps the image's on-canvas scale: the drawn size follows the visible part. */
private fun recrop(op: DrawOp.Image, l: Float = op.cropLeft, t: Float = op.cropTop, r: Float = op.cropRight, b: Float = op.cropBottom): DrawOp.Image {
    val nl = l.coerceIn(0f, 0.9f); val nt = t.coerceIn(0f, 0.9f)
    val nr = r.coerceIn(nl + 0.1f, 1f); val nb = b.coerceIn(nt + 0.1f, 1f)
    val oldW = (op.cropRight - op.cropLeft).coerceAtLeast(0.01f); val oldH = (op.cropBottom - op.cropTop).coerceAtLeast(0.01f)
    return op.copy(cropLeft = nl, cropTop = nt, cropRight = nr, cropBottom = nb, width = op.width / oldW * (nr - nl), height = op.height / oldH * (nb - nt))
}

@Composable
private fun LayersPanel(ui: CanvasUi, vm: CanvasStudioViewModel) {
    var renaming by remember { mutableStateOf<String?>(null) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SecondaryButton("Add layer", vm::addLayer, Modifier.weight(1f))
        SecondaryButton("Duplicate", { vm.duplicateLayer(ui.activeLayerId) }, Modifier.weight(1f))
        SecondaryButton("Flatten", vm::flatten, Modifier.weight(1f), enabled = ui.doc.layers.size > 1)
    }
    Text("Top of the list is in front.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    ui.doc.layers.asReversed().forEach { layer ->
        val active = layer.id == ui.activeLayerId
        Column(
            Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
                .background(if (active) GhostTheme.colors.glowDeep.copy(alpha = 0.6f) else MaterialTheme.colorScheme.surfaceContainerHigh)
                .clickable(role = Role.RadioButton) { vm.selectLayer(layer.id) }
                .padding(horizontal = 8.dp, vertical = 4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { vm.toggleLayerVisible(layer.id) }) {
                    Icon(if (layer.visible) GhostIcons.Eye else GhostIcons.EyeOff, contentDescription = if (layer.visible) "Hide ${layer.name}" else "Show ${layer.name}")
                }
                Column(Modifier.weight(1f)) {
                    Text((if (layer.clipToBelow) "↳ " else "") + layer.name, style = MaterialTheme.typography.bodyMedium, color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                    Text(
                        listOfNotNull(
                            "${layer.ops.size} item${if (layer.ops.size == 1) "" else "s"}", "${(layer.opacity * 100).roundToInt()}%",
                            Brushes.blendLabel(layer.blend).takeIf { layer.blend != LayerBlend.NORMAL },
                            "locked".takeIf { layer.locked }, "clipped".takeIf { layer.clipToBelow },
                            "${layer.effects.size} effect${if (layer.effects.size == 1) "" else "s"}".takeIf { layer.effects.isNotEmpty() },
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = { vm.toggleLayerLock(layer.id) }) { Icon(GhostIcons.Lock, contentDescription = if (layer.locked) "Unlock ${layer.name}" else "Lock ${layer.name}", tint = if (layer.locked) GhostTheme.colors.warning else MaterialTheme.colorScheme.onSurfaceVariant) }
                GhostTextButton("▲", { vm.moveLayer(layer.id, up = true) })
                GhostTextButton("▼", { vm.moveLayer(layer.id, up = false) })
                IconButton(onClick = { renaming = layer.id }) { Icon(GhostIcons.Edit, contentDescription = "Rename ${layer.name}") }
                IconButton(onClick = { vm.deleteLayer(layer.id) }) { Icon(GhostIcons.Trash, contentDescription = "Delete ${layer.name}") }
            }
            if (active) {
                LabeledSlider("Layer opacity", layer.opacity, 0f..1f, "${(layer.opacity * 100).roundToInt()}%", { vm.setLayerOpacity(layer.id, it) })
                Text("Blend mode", style = MaterialTheme.typography.bodySmall)
                ChoiceChips(LayerBlend.entries, layer.blend, Brushes::blendLabel, { vm.setLayerBlend(layer.id, it) })
                ToggleRow("Clip to layer below", "Show this layer only where the layer below has paint", layer.clipToBelow) { vm.toggleLayerClip(layer.id) }
                SecondaryButton("Merge down", { vm.mergeDown(layer.id) }, Modifier.fillMaxWidth(), enabled = ui.doc.layers.firstOrNull()?.id != layer.id)
            }
        }
    }
    renaming?.let { id ->
        var name by remember(id) { mutableStateOf(ui.doc.layers.firstOrNull { it.id == id }?.name ?: "") }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Rename layer") },
            text = { OutlinedTextField(name, { name = it.take(40) }, singleLine = true) },
            confirmButton = { GhostTextButton("Rename", { vm.renameLayer(id, name); renaming = null }) },
            dismissButton = { GhostTextButton("Cancel", { renaming = null }) },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    }
}

private fun effectLabel(t: EffectType) = when (t) {
    EffectType.BLUR -> "Blur"
    EffectType.GLOW -> "Glow"
    EffectType.SHADOW -> "Shadow"
    EffectType.NOISE -> "Grain"
    EffectType.PIXELATE -> "Pixelate"
    EffectType.POSTERIZE -> "Posterize"
    EffectType.VIGNETTE -> "Vignette"
    EffectType.TINT -> "Tint"
    EffectType.GRAYSCALE -> "Mono"
    EffectType.SEPIA -> "Sepia"
    EffectType.INVERT -> "Invert"
}

@Composable
private fun EffectsPanel(ui: CanvasUi, vm: CanvasStudioViewModel) {
    val layer = ui.activeLayer
    Text("Effects never change your strokes: they can be adjusted or removed at any time. The canvas shows the finished look a moment after each change.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    SectionLabel("On “${layer.name}”")
    EffectList(layer.effects, onAdd = { vm.addLayerEffect(layer.id, it) }, onChange = { i, e -> vm.updateLayerEffect(layer.id, i, e) }, onRemove = { vm.removeLayerEffect(layer.id, it) })
    SectionLabel("On the whole canvas")
    EffectList(ui.doc.effects, onAdd = vm::addCanvasEffect, onChange = vm::updateCanvasEffect, onRemove = vm::removeCanvasEffect)
}

@Composable
private fun EffectList(effects: List<LayerEffect>, onAdd: (EffectType) -> Unit, onChange: (Int, LayerEffect) -> Unit, onRemove: (Int) -> Unit) {
    effects.forEachIndexed { i, e ->
        Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(effectLabel(e.type), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                GhostTextButton(if (e.enabled) "On" else "Off", { onChange(i, e.copy(enabled = !e.enabled)) })
                IconButton(onClick = { onRemove(i) }) { Icon(GhostIcons.Trash, contentDescription = "Remove ${effectLabel(e.type)}") }
            }
            when (e.type) {
                EffectType.BLUR -> LabeledSlider("Radius", e.radius, 0f..LayerEffect.MAX_RADIUS, "${e.radius.roundToInt()} px", { onChange(i, e.copy(radius = it)) })
                EffectType.GLOW -> {
                    LabeledSlider("Radius", e.radius, 1f..LayerEffect.MAX_RADIUS, "${e.radius.roundToInt()} px", { onChange(i, e.copy(radius = it)) })
                    LabeledSlider("Strength", e.amount, 0f..1f, "${(e.amount * 100).roundToInt()}%", { onChange(i, e.copy(amount = it)) })
                    ColorRow("Glow colour", e.color.toColor(), { c -> onChange(i, e.copy(color = c.toArgbLong())) }, allowAlpha = false)
                }
                EffectType.SHADOW -> {
                    LabeledSlider("Blur", e.radius, 0f..LayerEffect.MAX_RADIUS, "${e.radius.roundToInt()} px", { onChange(i, e.copy(radius = it)) })
                    LabeledSlider("Offset x", e.dx, -64f..64f, "${e.dx.roundToInt()} px", { onChange(i, e.copy(dx = it)) })
                    LabeledSlider("Offset y", e.dy, -64f..64f, "${e.dy.roundToInt()} px", { onChange(i, e.copy(dy = it)) })
                    LabeledSlider("Opacity", e.amount, 0f..1f, "${(e.amount * 100).roundToInt()}%", { onChange(i, e.copy(amount = it)) })
                    ColorRow("Shadow colour", e.color.toColor(), { c -> onChange(i, e.copy(color = c.toArgbLong())) }, allowAlpha = false)
                }
                EffectType.PIXELATE -> LabeledSlider("Block size", e.radius, 2f..LayerEffect.MAX_RADIUS, "${e.radius.roundToInt()} px", { onChange(i, e.copy(radius = it)) })
                EffectType.TINT -> {
                    LabeledSlider("Strength", e.amount, 0f..1f, "${(e.amount * 100).roundToInt()}%", { onChange(i, e.copy(amount = it)) })
                    ColorRow("Tint colour", e.color.toColor(), { c -> onChange(i, e.copy(color = c.toArgbLong())) }, allowAlpha = false)
                }
                else -> LabeledSlider("Strength", e.amount, 0f..1f, "${(e.amount * 100).roundToInt()}%", { onChange(i, e.copy(amount = it)) })
            }
        }
    }
    if (effects.size < LayerEffect.MAX_PER_LAYER) {
        Text("Add an effect", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        ChoiceChips(EffectType.entries, null, ::effectLabel, onAdd)
    }
}

private data class CanvasPreset(val label: String, val w: Int, val h: Int)

private val presets = listOf(
    CanvasPreset("Square", 1080, 1080), CanvasPreset("Portrait 4:5", 1080, 1350), CanvasPreset("Tall 9:16", 1080, 1920),
    CanvasPreset("Landscape 4:3", 1440, 1080), CanvasPreset("Wide 16:9", 1920, 1080), CanvasPreset("Small", 512, 512),
)

@Composable
private fun CanvasPanel(ui: CanvasUi, vm: CanvasStudioViewModel, handwriting: Boolean, viewport: CanvasViewport) {
    val doc = ui.doc
    var resizing by remember { mutableStateOf(false) }
    Text("Size: ${doc.width} × ${doc.height} px", style = MaterialTheme.typography.bodyMedium)
    SecondaryButton("Resize canvas…", { resizing = true }, Modifier.fillMaxWidth())
    ColorRow("Background", doc.background.toColor().takeIf { it.alpha > 0f }, { vm.setBackground(it.toArgbLong()) }, allowNone = true, onNone = { vm.setBackground(0) })
    Text(
        if (doc.background.toInt() ushr 24 == 0) "Transparent: the canvas floats freely when placed." else "Opaque background.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text("Paper", style = MaterialTheme.typography.bodyMedium)
    ChoiceChips(PaperStyle.entries, doc.paper, { it.name.lowercase().replaceFirstChar(Char::uppercase) }, vm::setPaper)
    if (!handwriting) {
        SectionLabel("Import an image")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton("From library", { vm.importImage(fromCamera = false) }, Modifier.weight(1f))
            SecondaryButton("Take a photo", { vm.importImage(fromCamera = true) }, Modifier.weight(1f))
        }
    }
    SecondaryButton(if (handwriting) "Clear page" else "Clear current layer", vm::clearCanvas, Modifier.fillMaxWidth())

    if (resizing) {
        var w by remember { mutableStateOf(doc.width.toString()) }
        var h by remember { mutableStateOf(doc.height.toString()) }
        var scaleContent by remember { mutableStateOf(true) }
        AlertDialog(
            onDismissRequest = { resizing = false },
            title = { Text("Resize canvas") },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    ChoiceChips(presets, presets.firstOrNull { it.w.toString() == w && it.h.toString() == h }, { it.label }, { p -> w = p.w.toString(); h = p.h.toString() })
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(w, { w = it.filter(Char::isDigit).take(4) }, label = { Text("Width") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f))
                        OutlinedTextField(h, { h = it.filter(Char::isDigit).take(4) }, label = { Text("Height") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f))
                    }
                    Text("${DrawingDocument.MIN_DIMENSION}–${DrawingDocument.MAX_DIMENSION} px", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    ToggleRow("Scale content to fit", "Off keeps the content's size, centred", scaleContent) { scaleContent = it }
                }
            },
            confirmButton = {
                GhostTextButton("Resize", {
                    val nw = w.toIntOrNull(); val nh = h.toIntOrNull()
                    if (nw != null && nh != null) { vm.resizeCanvas(nw, nh, scaleContent); viewport.reset() }
                    resizing = false
                })
            },
            dismissButton = { GhostTextButton("Cancel", { resizing = false }) },
        )
    }
}

@Composable
private fun ExportPanel(ui: CanvasUi, vm: CanvasStudioViewModel) {
    val o = ui.export
    Text("Format", style = MaterialTheme.typography.bodyMedium)
    ChoiceChips(ExportFormat.entries, o.format, { it.label }, { f -> vm.setExportOptions { it.copy(format = f) } })
    Text(
        when (o.format) {
            ExportFormat.PNG -> "Lossless, keeps transparency."
            ExportFormat.JPEG -> "Small files; no transparency (transparent areas become black)."
            ExportFormat.WEBP -> "Small files with transparency."
            ExportFormat.SVG -> "Vector: pen, marker, highlighter and neon strokes and shapes stay sharp at any size; other layers are embedded as pictures."
        },
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    val w = (ui.doc.width * o.scale).roundToInt(); val h = (ui.doc.height * o.scale).roundToInt()
    LabeledSlider("Size", o.scale, 0.25f..2f, "${(o.scale * 100).roundToInt()}% · $w × $h", { s -> vm.setExportOptions { it.copy(scale = (s * 20).roundToInt() / 20f) } })
    if (o.format == ExportFormat.JPEG || o.format == ExportFormat.WEBP) {
        LabeledSlider("Quality", o.quality.toFloat(), 40f..100f, "${o.quality}", { q -> vm.setExportOptions { it.copy(quality = q.roundToInt()) } })
    }
    ToggleRow("Transparent background", "Leave out the background colour and paper", o.transparent) { t -> vm.setExportOptions { it.copy(transparent = t) } }
    if (ui.doc.layers.size > 1) {
        ToggleRow("Only the current layer", "Export “${ui.activeLayer.name}” on its own", o.layerId != null) { only -> vm.setExportOptions { it.copy(layerId = if (only) ui.activeLayerId else null) } }
    }
    PrimaryButton("Export ${o.format.label.substringBefore(' ')}", vm::export, Modifier.fillMaxWidth(), enabled = ui.doc.opCount > 0 && ui.busy == null)
}
