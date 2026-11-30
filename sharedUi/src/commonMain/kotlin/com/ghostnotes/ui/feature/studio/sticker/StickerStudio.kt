package com.ghostnotes.ui.feature.studio.sticker

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.model.ObjectStyle
import com.ghostnotes.shared.domain.model.ShadowStyle
import com.ghostnotes.shared.domain.model.Sticker
import com.ghostnotes.shared.domain.repository.GhostDraft
import com.ghostnotes.ui.designsystem.GhostTheme
import com.ghostnotes.ui.designsystem.ToggleRow
import com.ghostnotes.ui.feature.studio.ChoiceChips
import com.ghostnotes.ui.feature.studio.ColorRow
import com.ghostnotes.ui.feature.studio.DetailsPanel
import com.ghostnotes.ui.feature.studio.LabeledSlider
import com.ghostnotes.ui.feature.studio.StudioSaver
import com.ghostnotes.ui.feature.studio.StudioScaffold
import com.ghostnotes.ui.feature.studio.StudioViewModel
import com.ghostnotes.ui.feature.studio.StyleCapabilities
import com.ghostnotes.ui.feature.studio.StylePanel
import com.ghostnotes.ui.render.StickerCatalog
import com.ghostnotes.ui.render.StickerCategory
import com.ghostnotes.ui.render.StickerView
import com.ghostnotes.ui.render.ghostFreeformStyle
import com.ghostnotes.ui.render.toArgbLong
import com.ghostnotes.ui.render.toColor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf
import kotlin.math.roundToInt

class StickerStudioViewModel(objectId: String, saver: StudioSaver) : StudioViewModel(objectId, saver, GhostObjectType.STICKER) {
    private val _sticker = MutableStateFlow(Sticker("star"))
    val sticker: StateFlow<Sticker> = _sticker.asStateFlow()

    init { start(ObjectStyle(shadow = ShadowStyle.NONE)) }

    override suspend fun onLoad(obj: GhostObject): AppResult<Unit> {
        val c = obj.content as? Sticker ?: return AppResult.Err(AppError.Validation("This is not a sticker"))
        _sticker.value = c
        return AppResult.Ok(Unit)
    }

    fun update(transform: (Sticker) -> Sticker) {
        _sticker.update { transform(it).let { s -> s.copy(label = s.label.take(Sticker.LABEL_MAX_LENGTH), size = s.size.coerceIn(48f, 480f)) } }
        markDirty()
    }

    override suspend fun buildDraft(title: String, description: String, style: ObjectStyle): AppResult<GhostDraft> {
        val s = _sticker.value
        if (StickerCatalog.get(s.stickerId) == null) return AppResult.Err(AppError.Validation("Choose a sticker"))
        return AppResult.Ok(GhostDraft(GhostObjectType.STICKER, title, description, s, style))
    }
}

private val tabs = listOf("Sticker", "Look", "Style", "Details")

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StickerStudioScreen(objectId: String, onClose: () -> Unit, onSaved: (GhostId) -> Unit, vm: StickerStudioViewModel = koinViewModel(key = "sticker-$objectId") { parametersOf(objectId) }) {
    val save by vm.save.collectAsStateWithLifecycle()
    val sticker by vm.sticker.collectAsStateWithLifecycle()
    val style by vm.style.collectAsStateWithLifecycle()
    val presets by vm.presets.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var category by rememberSaveable { mutableStateOf(StickerCatalog.get(sticker.stickerId)?.category ?: StickerCategory.SYMBOLS) }
    val def = StickerCatalog.get(sticker.stickerId)

    StudioScaffold(
        title = if (save.isEdit) "Edit sticker" else "New sticker",
        save = save,
        tabs = tabs,
        selectedTab = tab,
        onTab = { tab = it },
        onClose = onClose,
        onSave = { vm.save() },
        onSaveWithoutLocation = { vm.save(forceWithoutLocation = true) },
        onSaved = onSaved,
        preview = {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                StickerView(
                    sticker.stickerId, sticker.tint.toColor(), sticker.rotationDeg, sticker.label, sticker.glow,
                    Modifier.size(minOf(sticker.size, 260f).dp).ghostFreeformStyle(style).semantics { contentDescription = "Sticker preview: ${def?.name ?: ""}" },
                )
            }
        },
    ) {
        when (tabs[tab]) {
            "Sticker" -> {
                ChoiceChips(StickerCategory.entries, category, { it.label }, { category = it })
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    StickerCatalog.all.filter { it.category == category }.forEach { d ->
                        val selected = d.id == sticker.stickerId
                        Box(
                            Modifier.size(60.dp).clip(MaterialTheme.shapes.medium)
                                .background(if (selected) GhostTheme.colors.glowDeep else MaterialTheme.colorScheme.surfaceContainerHigh)
                                .border(1.dp, if (selected) GhostTheme.colors.glowMoss else MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.medium)
                                .clickable(role = Role.RadioButton) { vm.update { it.copy(stickerId = d.id) } }
                                .semantics { contentDescription = d.name; this.selected = selected }
                                .padding(8.dp),
                        ) { StickerView(d.id, sticker.tint.toColor(), 0f, sticker.label, false, Modifier.fillMaxSize()) }
                    }
                }
            }
            "Look" -> {
                if (def?.tintable != false) ColorRow("Colour", sticker.tint.toColor(), { c -> vm.update { it.copy(tint = c.copy(alpha = 1f).toArgbLong()) } }, allowAlpha = false)
                else Text("Emoji keep their own colours.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                LabeledSlider("Size", sticker.size, 48f..480f, "${sticker.size.roundToInt()} pt", { v -> vm.update { it.copy(size = v) } })
                LabeledSlider("Rotation", sticker.rotationDeg, -180f..180f, "${sticker.rotationDeg.roundToInt()}°", { v -> vm.update { it.copy(rotationDeg = v) } })
                ToggleRow("Glow", "A soft halo around the sticker", sticker.glow) { g -> vm.update { it.copy(glow = g) } }
                if (def?.hasLabel == true) {
                    OutlinedTextField(sticker.label, { t -> vm.update { it.copy(label = t) } }, label = { Text("Label") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            }
            "Style" -> StylePanel(style, vm::setStyle, presets, { vm.savePreset(it) }, { vm.deletePreset(it) }, StyleCapabilities(frame = false))
            else -> DetailsPanel(save, vm::onTitle, vm::onDescription, vm::onAttachLocation)
        }
    }
}
