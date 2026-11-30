package com.ghostnotes.ui.feature.studio.model

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.model.MaterialKind
import com.ghostnotes.shared.domain.model.Model3D
import com.ghostnotes.shared.domain.model.ObjectStyle
import com.ghostnotes.shared.domain.model.PrimitiveShape
import com.ghostnotes.shared.domain.model.ShadowStyle
import com.ghostnotes.shared.domain.repository.GhostDraft
import com.ghostnotes.ui.designsystem.PhaseNotice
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
import com.ghostnotes.ui.render.ModelView
import com.ghostnotes.ui.render.Models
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

class ModelStudioViewModel(objectId: String, saver: StudioSaver) : StudioViewModel(objectId, saver, GhostObjectType.MODEL_3D) {
    private val _model = MutableStateFlow(Model3D())
    val model: StateFlow<Model3D> = _model.asStateFlow()

    init { start(ObjectStyle(shadow = ShadowStyle.NONE)) }

    override suspend fun onLoad(obj: GhostObject): AppResult<Unit> {
        val c = obj.content as? Model3D ?: return AppResult.Err(AppError.Validation("This is not a 3D object"))
        _model.value = c
        return AppResult.Ok(Unit)
    }

    fun update(transform: (Model3D) -> Model3D) {
        _model.update { m ->
            transform(m).let {
                it.copy(
                    scaleX = it.scaleX.coerceIn(0.2f, 3f), scaleY = it.scaleY.coerceIn(0.2f, 3f), scaleZ = it.scaleZ.coerceIn(0.2f, 3f),
                    pitchDeg = it.pitchDeg.coerceIn(-89f, 89f), yawDeg = ((it.yawDeg % 360f) + 360f) % 360f, sizeCm = it.sizeCm.coerceIn(2f, 300f),
                )
            }
        }
        markDirty()
    }

    override suspend fun buildDraft(title: String, description: String, style: ObjectStyle): AppResult<GhostDraft> =
        AppResult.Ok(GhostDraft(GhostObjectType.MODEL_3D, title, description, _model.value, style))
}

private val tabs = listOf("Shape", "Material", "Transform", "Style", "Details")

@Composable
fun ModelStudioScreen(objectId: String, onClose: () -> Unit, onSaved: (GhostId) -> Unit, vm: ModelStudioViewModel = koinViewModel(key = "model-$objectId") { parametersOf(objectId) }) {
    val save by vm.save.collectAsStateWithLifecycle()
    val model by vm.model.collectAsStateWithLifecycle()
    val style by vm.style.collectAsStateWithLifecycle()
    val presets by vm.presets.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableIntStateOf(0) }

    StudioScaffold(
        title = if (save.isEdit) "Edit 3D object" else "New 3D object",
        save = save,
        tabs = tabs,
        selectedTab = tab,
        onTab = { tab = it },
        onClose = onClose,
        onSave = { vm.save() },
        onSaveWithoutLocation = { vm.save(forceWithoutLocation = true) },
        onSaved = onSaved,
        preview = {
            Box(
                Modifier.fillMaxSize()
                    .pointerInput(Unit) {
                        detectDragGestures { change, drag ->
                            change.consume()
                            vm.update { it.copy(yawDeg = it.yawDeg + drag.x * 0.4f, pitchDeg = it.pitchDeg + drag.y * 0.3f) }
                        }
                    }
                    .semantics { contentDescription = "3D preview. Drag to rotate." },
                contentAlignment = Alignment.Center,
            ) {
                ModelView(model, Modifier.size(280.dp).ghostFreeformStyle(style))
            }
        },
    ) {
        when (tabs[tab]) {
            "Shape" -> {
                ChoiceChips(PrimitiveShape.entries, model.shape, Models::shapeLabel, { s -> vm.update { it.copy(shape = s) } })
                PhaseNotice(8, "Importing your own 3D models (glTF/GLB) comes with the 3D object studio in Phase 8. These built-in shapes are real 3D meshes that will be placed in AR in Phase 3.")
            }
            "Material" -> {
                ColorRow("Colour", model.color.toColor(), { c -> vm.update { it.copy(color = c.copy(alpha = 1f).toArgbLong()) } }, allowAlpha = false)
                ChoiceChips(MaterialKind.entries, model.material, Models::materialLabel, { m -> vm.update { it.copy(material = m) } })
                ToggleRow("Wireframe", "Show only the edges", model.wireframe) { w -> vm.update { it.copy(wireframe = w) } }
            }
            "Transform" -> {
                Text("Drag the preview to rotate it.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                ToggleRow("Spin slowly", "Turns gently when shown", model.autoRotate) { a -> vm.update { it.copy(autoRotate = a) } }
                LabeledSlider("Width", model.scaleX, 0.2f..3f, "×${(model.scaleX * 10).roundToInt() / 10f}", { v -> vm.update { it.copy(scaleX = v) } })
                LabeledSlider("Height", model.scaleY, 0.2f..3f, "×${(model.scaleY * 10).roundToInt() / 10f}", { v -> vm.update { it.copy(scaleY = v) } })
                LabeledSlider("Depth", model.scaleZ, 0.2f..3f, "×${(model.scaleZ * 10).roundToInt() / 10f}", { v -> vm.update { it.copy(scaleZ = v) } })
                LabeledSlider("Real-world size", model.sizeCm, 2f..300f, "${model.sizeCm.roundToInt()} cm", { v -> vm.update { it.copy(sizeCm = v) } })
                LabeledSlider("Turn", model.yawDeg, 0f..359f, "${model.yawDeg.roundToInt()}°", { v -> vm.update { it.copy(yawDeg = v) } })
                LabeledSlider("Tilt", model.pitchDeg, -89f..89f, "${model.pitchDeg.roundToInt()}°", { v -> vm.update { it.copy(pitchDeg = v) } })
            }
            "Style" -> StylePanel(style, vm::setStyle, presets, { vm.savePreset(it) }, { vm.deletePreset(it) }, StyleCapabilities(frame = false))
            else -> DetailsPanel(save, vm::onTitle, vm::onDescription, vm::onAttachLocation)
        }
    }
}
