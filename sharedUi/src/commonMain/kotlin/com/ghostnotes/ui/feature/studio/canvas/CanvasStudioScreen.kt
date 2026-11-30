package com.ghostnotes.ui.feature.studio.canvas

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ghostnotes.shared.domain.model.DrawingDocument
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.PaperStyle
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
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val viewport = remember { CanvasViewport() }
    val tabs = if (handwriting) listOf("Pen", "Page", "Style", "Details") else listOf("Brush", "Shapes", "Layers", "Canvas", "Style", "Details")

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
        panelMaxHeight = 280.dp,
        topActions = {
            IconButton(onClick = { vm.export() }, enabled = ui.doc.opCount > 0 && ui.busy == null) { Icon(GhostIcons.Export, contentDescription = "Export as PNG") }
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
            }
        },
    ) {
        val section = tabs[tab.coerceIn(0, tabs.lastIndex)]
        when (section) {
            "Pen", "Brush" -> BrushPanel(ui, vm, handwriting)
            "Shapes" -> ShapePanel(ui, vm)
            "Layers" -> LayersPanel(ui, vm)
            "Page", "Canvas" -> CanvasPanel(ui, vm, handwriting, viewport)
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
            ToolButton("Shape", ui.tool == CanvasTool.SHAPE, { vm.setTool(CanvasTool.SHAPE) }, GhostIcons.Shape)
            ToolButton("Fill", ui.tool == CanvasTool.FILL, { vm.setTool(CanvasTool.FILL) }, GhostIcons.Fill)
            ToolButton("Import image", false, { vm.importImage(fromCamera = false) }, GhostIcons.Image)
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

@Composable
private fun BrushPanel(ui: CanvasUi, vm: CanvasStudioViewModel, handwriting: Boolean) {
    val erasing = ui.tool == CanvasTool.ERASER || ui.tool == CanvasTool.STROKE_ERASER
    if (!erasing) {
        Text(if (handwriting) "Pen" else "Brush", style = MaterialTheme.typography.bodyMedium)
        ChoiceChips(if (handwriting) Brushes.handwriting else Brushes.drawing, ui.brush.takeIf { ui.tool == CanvasTool.BRUSH }, Brushes::label, vm::setBrush)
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

@Composable
private fun ShapePanel(ui: CanvasUi, vm: CanvasStudioViewModel) {
    Text("Drag on the canvas to draw the shape.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    ChoiceChips(ShapeKind.entries, ui.shape.takeIf { ui.tool == CanvasTool.SHAPE }, Shapes::label, vm::setShape)
    LabeledSlider("Outline width", ui.width, 0f..40f, "${ui.width.roundToInt()} px", vm::setWidth)
    ColorRow("Outline colour", ui.color.toColor(), { vm.setColor(it.toArgbLong()) })
    ColorRow("Fill", ui.shapeFill?.toColor(), { vm.setShapeFill(it.toArgbLong()) }, allowNone = true, onNone = { vm.setShapeFill(null) })
}

@Composable
private fun LayersPanel(ui: CanvasUi, vm: CanvasStudioViewModel) {
    var renaming by remember { mutableStateOf<String?>(null) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SecondaryButton("Add layer", vm::addLayer, Modifier.weight(1f))
        SecondaryButton("Duplicate", { vm.duplicateLayer(ui.activeLayerId) }, Modifier.weight(1f))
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
                    Text(layer.name, style = MaterialTheme.typography.bodyMedium, color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                    Text("${layer.ops.size} item${if (layer.ops.size == 1) "" else "s"} · ${(layer.opacity * 100).roundToInt()}%", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                GhostTextButton("▲", { vm.moveLayer(layer.id, up = true) })
                GhostTextButton("▼", { vm.moveLayer(layer.id, up = false) })
                IconButton(onClick = { renaming = layer.id }) { Icon(GhostIcons.Edit, contentDescription = "Rename ${layer.name}") }
                IconButton(onClick = { vm.deleteLayer(layer.id) }) { Icon(GhostIcons.Trash, contentDescription = "Delete ${layer.name}") }
            }
            if (active) LabeledSlider("Layer opacity", layer.opacity, 0f..1f, "${(layer.opacity * 100).roundToInt()}%", { vm.setLayerOpacity(layer.id, it) })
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
                    ChoiceChips(presets, presets.firstOrNull { it.w.toString() == w && it.h.toString() == h }, { "${it.label}" }, { p -> w = p.w.toString(); h = p.h.toString() })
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
