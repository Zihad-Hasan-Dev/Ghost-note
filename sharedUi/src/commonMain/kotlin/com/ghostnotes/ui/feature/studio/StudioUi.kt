package com.ghostnotes.ui.feature.studio

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.ghostnotes.shared.domain.model.ObjectStyle
import com.ghostnotes.shared.domain.model.ShadowStyle
import com.ghostnotes.shared.domain.model.StylePreset
import com.ghostnotes.ui.designsystem.GhostCard
import com.ghostnotes.ui.designsystem.GhostIcons
import com.ghostnotes.ui.designsystem.GhostTextButton
import com.ghostnotes.ui.designsystem.GhostTheme
import com.ghostnotes.ui.designsystem.LoadingState
import com.ghostnotes.ui.designsystem.ErrorState
import com.ghostnotes.ui.designsystem.PrimaryButton
import com.ghostnotes.ui.designsystem.SecondaryButton
import com.ghostnotes.ui.designsystem.SectionLabel
import com.ghostnotes.ui.designsystem.ToggleRow
import com.ghostnotes.ui.render.GhostSwatches
import com.ghostnotes.ui.render.hex
import com.ghostnotes.ui.render.parseHexColor
import com.ghostnotes.ui.render.toArgbLong
import com.ghostnotes.ui.render.toColor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// ───────────────────────────── Layout ─────────────────────────────

/**
 * The layout every studio shares: a top bar (close, title, Save), a preview/working area, and a
 * tabbed tool panel. Phones in portrait stack them; landscape and tablets put the panel on the right.
 * System Back asks before discarding unsaved changes.
 */
@Composable
fun StudioScaffold(
    title: String,
    save: SaveUi,
    tabs: List<String>,
    selectedTab: Int,
    onTab: (Int) -> Unit,
    onClose: () -> Unit,
    onSave: () -> Unit,
    onSaveWithoutLocation: () -> Unit,
    onSaved: (com.ghostnotes.shared.domain.model.GhostId) -> Unit,
    preview: @Composable BoxScope.() -> Unit,
    panelMaxHeight: Dp = 320.dp,
    topActions: @Composable () -> Unit = {},
    panel: @Composable ColumnScope.() -> Unit,
) {
    var confirmDiscard by remember { mutableStateOf(false) }
    val requestClose = { if (save.dirty && !save.saving) confirmDiscard = true else onClose() }
    BackHandler(enabled = save.dirty && !save.saving) { confirmDiscard = true }
    val haptics = com.ghostnotes.ui.designsystem.rememberGhostHaptics()
    LaunchedEffect(save.savedId) { save.savedId?.let { haptics.success(); onSaved(it) } }
    LaunchedEffect(save.error) { if (save.error != null) haptics.reject() }

    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)).imePadding()) {
        TopAppBar(
            title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { IconButton(onClick = requestClose) { Icon(GhostIcons.Close, contentDescription = "Close studio") } },
            actions = {
                topActions()
                PrimaryButton("Save", onClick = onSave, enabled = save.canSave, loading = save.saving, modifier = Modifier.padding(end = 8.dp))
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
        )
        val message = save.error ?: save.status
        if (message != null) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp)
                    .clip(MaterialTheme.shapes.small)
                    .background((if (save.error != null) GhostTheme.colors.danger else GhostTheme.colors.info).copy(alpha = 0.12f))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(message, style = MaterialTheme.typography.bodySmall, color = if (save.error != null) GhostTheme.colors.danger else GhostTheme.colors.info, modifier = Modifier.weight(1f))
                if (save.offerSaveWithoutLocation) GhostTextButton("Save without location", onSaveWithoutLocation)
            }
        }
        when {
            save.loading -> LoadingState("Opening…")
            save.loadError != null -> ErrorState("This ghost could not be opened", save.loadError, onRetry = null)
            else -> BoxWithConstraints(Modifier.fillMaxSize()) {
                val availableHeight = maxHeight
                val wide = maxWidth >= 640.dp && maxWidth > maxHeight
                if (wide) {
                    Row(Modifier.fillMaxSize()) {
                        Box(Modifier.weight(1.25f).fillMaxHeight().padding(12.dp), contentAlignment = Alignment.Center, content = preview)
                        ToolPanel(tabs, selectedTab, onTab, Modifier.weight(1f).fillMaxHeight(), panel)
                    }
                } else {
                    Column(Modifier.fillMaxSize()) {
                        Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), contentAlignment = Alignment.Center, content = preview)
                        ToolPanel(tabs, selectedTab, onTab, Modifier.fillMaxWidth().heightIn(max = min(panelMaxHeight.value, availableHeight.value * 0.5f).dp), panel)
                    }
                }
            }
        }
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("Discard changes?") },
            text = { Text("Your unsaved changes will be lost.") },
            confirmButton = { GhostTextButton("Discard", onClick = { confirmDiscard = false; onClose() }, color = GhostTheme.colors.danger) },
            dismissButton = { GhostTextButton("Keep editing", onClick = { confirmDiscard = false }) },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    }
}

@Composable
private fun ToolPanel(tabs: List<String>, selected: Int, onTab: (Int) -> Unit, modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.background(MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.92f))) {
        if (tabs.size > 1) {
            PrimaryScrollableTabRow(
                selectedTabIndex = selected.coerceIn(0, tabs.lastIndex),
                containerColor = Color.Transparent,
                edgePadding = 8.dp,
                divider = {},
            ) {
                tabs.forEachIndexed { i, t ->
                    Tab(selected = i == selected, onClick = { onTab(i) }, text = { Text(t, maxLines = 1) },
                        selectedContentColor = MaterialTheme.colorScheme.primary, unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
    }
}

// ───────────────────────────── Controls ─────────────────────────────

@Composable
fun LabeledSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, valueText: String, onChange: (Float) -> Unit, steps: Int = 0) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text(valueText, style = GhostTheme.text.mono, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            valueRange = range,
            steps = steps,
            colors = SliderDefaults.colors(thumbColor = MaterialTheme.colorScheme.primary, activeTrackColor = MaterialTheme.colorScheme.primary, inactiveTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest),
            modifier = Modifier.semantics { contentDescription = label },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <T> ChoiceChips(options: List<T>, selected: T?, label: (T) -> String, onSelect: (T) -> Unit, icon: ((T) -> ImageVector?)? = null) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { o ->
            FilterChip(
                selected = o == selected,
                onClick = { onSelect(o) },
                label = { Text(label(o)) },
                leadingIcon = icon?.invoke(o)?.let { ic -> { Icon(ic, contentDescription = null, modifier = Modifier.size(16.dp)) } },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = GhostTheme.colors.glowDeep,
                    selectedLabelColor = MaterialTheme.colorScheme.primary,
                    selectedLeadingIconColor = MaterialTheme.colorScheme.primary,
                    labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            )
        }
    }
}

/** A row of colour swatches plus a "custom" swatch that opens the full picker. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ColorRow(label: String, selected: Color?, onSelect: (Color) -> Unit, allowNone: Boolean = false, onNone: () -> Unit = {}, allowAlpha: Boolean = true) {
    var picking by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text(selected?.hex(withAlpha = selected.alpha < 1f) ?: "None", style = GhostTheme.text.mono, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (allowNone) Swatch(null, selected == null, "No colour") { onNone() }
            GhostSwatches.all.forEach { c -> Swatch(c, selected?.copy(alpha = 1f) == c, "Colour ${c.hex()}") { onSelect(if (selected != null && allowAlpha) c.copy(alpha = selected.alpha.coerceAtLeast(0.05f)) else c) } }
            Box(
                Modifier.size(30.dp).clip(CircleShape)
                    .background(Brush.sweepGradient(listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red)))
                    .clickable(role = Role.Button) { picking = true }
                    .semantics { contentDescription = "Custom colour" },
            )
        }
    }
    if (picking) ColorPickerDialog(selected ?: Color(0xFF8EB89D), allowAlpha, onDismiss = { picking = false }) { onSelect(it); picking = false }
}

@Composable
private fun Swatch(color: Color?, selected: Boolean, description: String, onClick: () -> Unit) {
    Box(
        Modifier.size(30.dp).clip(CircleShape)
            .background(color ?: Color.Transparent)
            .border(if (selected) 2.5.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, CircleShape)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = description; this.selected = selected },
        contentAlignment = Alignment.Center,
    ) {
        if (color == null) Canvas(Modifier.size(18.dp)) { drawLine(Color(0xFFE0877C), Offset(0f, size.height), Offset(size.width, 0f), strokeWidth = 2.5f) }
    }
}

private fun Color.toHsv(): FloatArray {
    val r = red; val g = green; val b = blue
    val mx = max(r, max(g, b)); val mn = min(r, min(g, b)); val d = mx - mn
    val h = when {
        d == 0f -> 0f
        mx == r -> 60f * (((g - b) / d) % 6f)
        mx == g -> 60f * (((b - r) / d) + 2f)
        else -> 60f * (((r - g) / d) + 4f)
    }.let { if (it < 0) it + 360f else it }
    val s = if (mx == 0f) 0f else d / mx
    return floatArrayOf(h, s, mx)
}

/** Full colour picker: saturation/brightness square, hue bar, opacity bar and hex entry. */
@Composable
fun ColorPickerDialog(initial: Color, allowAlpha: Boolean, onDismiss: () -> Unit, onPick: (Color) -> Unit) {
    val hsv0 = remember { initial.toHsv() }
    var hue by remember { mutableFloatStateOf(hsv0[0]) }
    var sat by remember { mutableFloatStateOf(hsv0[1]) }
    var value by remember { mutableFloatStateOf(hsv0[2]) }
    var alpha by remember { mutableFloatStateOf(if (allowAlpha) initial.alpha else 1f) }
    val color = Color.hsv(hue.coerceIn(0f, 360f), sat.coerceIn(0f, 1f), value.coerceIn(0f, 1f), alpha.coerceIn(0f, 1f))
    var hexText by remember { mutableStateOf(color.hex(allowAlpha && alpha < 1f)) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Choose a colour") },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(
                    Modifier.fillMaxWidth().height(170.dp).clip(MaterialTheme.shapes.medium)
                        .pointerInput(Unit) {
                            fun set(o: Offset) { sat = (o.x / size.width).coerceIn(0f, 1f); value = 1f - (o.y / size.height).coerceIn(0f, 1f); hexText = Color.hsv(hue, sat, value, alpha).hex(allowAlpha && alpha < 1f) }
                            detectTapGestures { set(it) }
                        }
                        .pointerInput(Unit) {
                            detectDragGestures { change, _ ->
                                sat = (change.position.x / size.width).coerceIn(0f, 1f); value = 1f - (change.position.y / size.height).coerceIn(0f, 1f)
                                hexText = Color.hsv(hue, sat, value, alpha).hex(allowAlpha && alpha < 1f)
                            }
                        }
                        .semantics { contentDescription = "Saturation and brightness" },
                ) {
                    Canvas(Modifier.fillMaxSize()) {
                        drawRect(Brush.horizontalGradient(listOf(Color.White, Color.hsv(hue, 1f, 1f))))
                        drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black)))
                        drawCircle(Color.White, 9.dp.toPx(), Offset(sat * size.width, (1 - value) * size.height), style = Stroke(2.dp.toPx()))
                    }
                }
                GradientBar("Hue", hue / 360f, Brush.horizontalGradient((0..6).map { Color.hsv(it * 60f % 360f, 1f, 1f) })) {
                    hue = it * 360f; hexText = Color.hsv(hue, sat, value, alpha).hex(allowAlpha && alpha < 1f)
                }
                if (allowAlpha) {
                    GradientBar("Opacity", alpha, Brush.horizontalGradient(listOf(color.copy(alpha = 0f), color.copy(alpha = 1f)))) {
                        alpha = it; hexText = Color.hsv(hue, sat, value, alpha).hex(alpha < 1f)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(40.dp).clip(MaterialTheme.shapes.small).background(color).border(1.dp, MaterialTheme.colorScheme.outline, MaterialTheme.shapes.small))
                    Spacer(Modifier.width(12.dp))
                    OutlinedTextField(
                        value = hexText,
                        onValueChange = { t ->
                            hexText = t.take(9)
                            parseHexColor(t)?.let { c -> val h = c.toHsv(); hue = h[0]; sat = h[1]; value = h[2]; if (allowAlpha) alpha = c.alpha }
                        },
                        singleLine = true,
                        label = { Text("Hex") },
                        modifier = Modifier.weight(1f),
                        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = MaterialTheme.colorScheme.primary),
                    )
                }
            }
        },
        confirmButton = { GhostTextButton("Use colour", onClick = { onPick(color) }) },
        dismissButton = { GhostTextButton("Cancel", onClick = onDismiss) },
    )
}

@Composable
private fun GradientBar(label: String, position: Float, brush: Brush, onChange: (Float) -> Unit) {
    Box(
        Modifier.fillMaxWidth().height(26.dp).clip(RoundedCornerShape(13.dp)).background(brush)
            .pointerInput(Unit) { detectTapGestures { onChange((it.x / size.width).coerceIn(0f, 1f)) } }
            .pointerInput(Unit) { detectDragGestures { change, _ -> onChange((change.position.x / size.width).coerceIn(0f, 1f)) } }
            .semantics { contentDescription = label },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(Color.White, size.height / 2f - 3f, Offset(position.coerceIn(0f, 1f) * size.width, size.height / 2f), style = Stroke(3f))
        }
    }
}

// ───────────────────────────── Shared panels ─────────────────────────────

/** Title, description and (for new objects) the location tag. */
@Composable
fun DetailsPanel(save: SaveUi, onTitle: (String) -> Unit, onDescription: (String) -> Unit, onAttachLocation: (Boolean) -> Unit) {
    val colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = MaterialTheme.colorScheme.primary, unfocusedBorderColor = MaterialTheme.colorScheme.outline)
    OutlinedTextField(save.title, onTitle, label = { Text("Title") }, placeholder = { Text("Leave empty for an automatic name") }, singleLine = true, colors = colors, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(save.description, onDescription, label = { Text("Description") }, colors = colors, modifier = Modifier.fillMaxWidth().heightIn(min = 90.dp))
    if (!save.isEdit) {
        ToggleRow(
            title = "Tag with current location",
            description = "Saves a GPS position so this ghost can be found nearby. Place it exactly in AR afterwards (Place in AR on its details).",
            checked = save.attachLocation,
            onCheckedChange = onAttachLocation,
        )
    } else {
        Text("To change where this ghost is, use Move on its detail screen.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Which [ObjectStyle] properties make sense for an object type. */
data class StyleCapabilities(val frame: Boolean = true)

/**
 * The object style editor shared by every studio: transparency, corners, shadow, glow and border,
 * plus saving the current style as a named preset and applying saved presets.
 */
@Composable
fun StylePanel(
    style: ObjectStyle,
    onChange: (ObjectStyle) -> Unit,
    presets: List<StylePreset>,
    onSavePreset: (String) -> Unit,
    onDeletePreset: (String) -> Unit,
    capabilities: StyleCapabilities = StyleCapabilities(),
) {
    LabeledSlider("Transparency", 1f - style.opacity, 0f..(1f - ObjectStyle.MIN_OPACITY), "${((1f - style.opacity) * 100).roundToInt()}%", { onChange(style.copy(opacity = 1f - it)) })
    if (capabilities.frame) {
        LabeledSlider("Rounded corners", style.cornerRadius, 0f..ObjectStyle.MAX_CORNER, "${style.cornerRadius.roundToInt()} pt", { onChange(style.copy(cornerRadius = it)) })
        Text("Shadow", style = MaterialTheme.typography.bodyMedium)
        ChoiceChips(ShadowStyle.entries, style.shadow, { it.name.lowercase().replaceFirstChar(Char::uppercase) }, { onChange(style.copy(shadow = it)) })
        if (style.shadow != ShadowStyle.NONE) ColorRow("Shadow colour", style.shadowColor.toColor(), { onChange(style.copy(shadowColor = it.toArgbLong())) }, allowAlpha = false)
    }
    ColorRow("Glow", style.glowColor?.toColor(), { onChange(style.copy(glowColor = it.copy(alpha = 1f).toArgbLong())) }, allowNone = true, onNone = { onChange(style.copy(glowColor = null)) }, allowAlpha = false)
    if (style.glowColor != null) LabeledSlider("Glow strength", style.glowIntensity, 0f..1f, "${(style.glowIntensity * 100).roundToInt()}%", { onChange(style.copy(glowIntensity = it)) })
    if (capabilities.frame) {
        ColorRow("Border", style.borderColor?.toColor(), { onChange(style.copy(borderColor = it.toArgbLong())) }, allowNone = true, onNone = { onChange(style.copy(borderColor = null)) })
        if (style.borderColor != null) LabeledSlider("Border width", style.borderWidth, 0.5f..ObjectStyle.MAX_BORDER, "${(style.borderWidth * 10).roundToInt() / 10f} pt", { onChange(style.copy(borderWidth = it)) })
    }

    SectionLabel("Saved styles")
    var naming by rememberSaveable { mutableStateOf(false) }
    if (presets.isEmpty()) {
        Text("Save this look to reuse it on other ghosts.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    presets.forEach { p ->
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Box(
                Modifier.size(28.dp).clip(RoundedCornerShape((p.style.cornerRadius / 3).dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = p.style.opacity))
                    .border(1.dp, p.style.borderColor?.toColor() ?: p.style.glowColor?.toColor() ?: MaterialTheme.colorScheme.outline, RoundedCornerShape((p.style.cornerRadius / 3).dp)),
            )
            Text(p.name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).padding(start = 12.dp))
            TextButton(onClick = { onChange(p.style) }) { Text("Apply", color = MaterialTheme.colorScheme.primary) }
            IconButton(onClick = { onDeletePreset(p.id) }) { Icon(GhostIcons.Trash, contentDescription = "Delete style ${p.name}", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
    SecondaryButton("Save current style…", onClick = { naming = true }, modifier = Modifier.fillMaxWidth())
    if (naming) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { naming = false },
            title = { Text("Name this style") },
            text = { OutlinedTextField(name, { name = it.take(40) }, singleLine = true, label = { Text("Name") }) },
            confirmButton = { GhostTextButton("Save", onClick = { if (name.isNotBlank()) { onSavePreset(name); naming = false } }) },
            dismissButton = { GhostTextButton("Cancel", onClick = { naming = false }) },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    }
}

/** A square tool button with an icon or a short label, used in canvas toolbars. */
@Composable
fun ToolButton(label: String, selected: Boolean, onClick: () -> Unit, icon: ImageVector? = null, enabled: Boolean = true) {
    val shape = MaterialTheme.shapes.small
    Box(
        Modifier
            .height(40.dp)
            .clip(shape)
            .background(if (selected) GhostTheme.colors.glowDeep else Color.Transparent)
            .border(BorderStroke(1.dp, if (selected) GhostTheme.colors.glowMoss else MaterialTheme.colorScheme.outlineVariant), shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp)
            .semantics { contentDescription = label; this.selected = selected },
        contentAlignment = Alignment.Center,
    ) {
        val tint = when {
            !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
            selected -> MaterialTheme.colorScheme.primary
            else -> MaterialTheme.colorScheme.onSurface
        }
        if (icon != null) Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
        else Text(label, style = MaterialTheme.typography.labelLarge, color = tint, maxLines = 1)
    }
}

/** A card wrapper for groups of controls inside a tool panel. */
@Composable
fun PanelGroup(content: @Composable ColumnScope.() -> Unit) = GhostCard(content = content)
