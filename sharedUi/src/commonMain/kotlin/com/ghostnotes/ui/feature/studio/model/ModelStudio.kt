package com.ghostnotes.ui.feature.studio.model

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.model.LightPreset
import com.ghostnotes.shared.domain.model.MaterialKind
import com.ghostnotes.shared.domain.model.Model3D
import com.ghostnotes.shared.domain.model.ModelPivot
import com.ghostnotes.shared.domain.model.ObjectStyle
import com.ghostnotes.shared.domain.model.PrimitiveShape
import com.ghostnotes.shared.domain.model.ShadowStyle
import com.ghostnotes.shared.domain.model3d.ModelAsset
import com.ghostnotes.shared.domain.model3d.ModelAssetRepository
import com.ghostnotes.shared.domain.model3d.ModelImport
import com.ghostnotes.shared.domain.repository.GhostDraft
import com.ghostnotes.shared.platform.FilePicker
import com.ghostnotes.ui.designsystem.GhostTheme
import com.ghostnotes.ui.designsystem.SecondaryButton
import com.ghostnotes.ui.designsystem.SectionLabel
import com.ghostnotes.ui.designsystem.SegmentedChoice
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
import com.ghostnotes.ui.render.previewLight
import com.ghostnotes.ui.render.toArgbLong
import com.ghostnotes.ui.render.toColor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf
import kotlin.math.roundToInt

/**
 * The 3D object studio. Phase 2: built-in shapes. Phase 8: models from the local library (glTF/GLB/OBJ, imported
 * here or in the library), material and colour customisation, lighting previews and positioning on surfaces.
 */
class ModelStudioViewModel(
    objectId: String,
    initialModelId: String,
    saver: StudioSaver,
    private val models: ModelAssetRepository? = null,
    private val filePicker: FilePicker? = null,
) : StudioViewModel(objectId, saver, GhostObjectType.MODEL_3D) {
    private val _model = MutableStateFlow(Model3D(modelId = initialModelId.ifBlank { null }, autoRotate = true))
    val model: StateFlow<Model3D> = _model.asStateFlow()
    val library: StateFlow<List<ModelAsset>> = (models?.observeAll() ?: flowOf(emptyList())).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    private val _busy = MutableStateFlow<String?>(null)
    val busy: StateFlow<String?> = _busy.asStateFlow()

    init {
        start(ObjectStyle(shadow = ShadowStyle.NONE))
        if (initialModelId.isNotBlank()) markDirty()
    }

    override suspend fun onLoad(obj: GhostObject): AppResult<Unit> {
        val c = obj.content as? Model3D ?: return AppResult.Err(AppError.Validation("This is not a 3D object"))
        _model.value = c
        return AppResult.Ok(Unit)
    }

    fun update(transform: (Model3D) -> Model3D) {
        _model.update { m -> transform(m).sanitized() }
        markDirty()
    }

    fun useModel(id: String?) = update { it.copy(modelId = id) }

    /** Imports a 3D file into the library and uses it. */
    fun importModel() = viewModelScope.launch {
        val picker = filePicker ?: return@launch
        val repo = models ?: return@launch
        val picked = when (val r = picker.pickFile(listOf("model/gltf-binary", "model/gltf+json", "model/obj", "application/octet-stream", "*/*"), ModelImport.MAX_FILE_BYTES.toLong())) {
            is AppResult.Ok -> r.value ?: return@launch
            is AppResult.Err -> { _save.update { it.copy(error = r.error.message) }; return@launch }
        }
        _busy.value = "Importing ${picked.name}…"
        when (val r = repo.import(picked.name, picked.bytes)) {
            is AppResult.Ok -> {
                useModel(r.value.id)
                _save.update { it.copy(status = "Imported “${r.value.name}” (${r.value.info.triangles} triangles)" + if (r.value.info.warnings.isNotEmpty()) ". " + r.value.info.warnings.first() else "") }
            }
            is AppResult.Err -> _save.update { it.copy(error = r.error.message) }
        }
        _busy.value = null
    }

    override suspend fun buildDraft(title: String, description: String, style: ObjectStyle): AppResult<GhostDraft> {
        val m = _model.value
        val id = m.modelId
        if (id != null && models != null && models.get(id) !is AppResult.Ok) return AppResult.Err(AppError.Validation("That model is no longer in the library"))
        return AppResult.Ok(GhostDraft(GhostObjectType.MODEL_3D, title, description, m, style))
    }
}

private val tabs = listOf("Model", "Material", "Light", "Transform", "Position", "Style", "Details")

@Composable
fun ModelStudioScreen(
    objectId: String,
    onClose: () -> Unit,
    onSaved: (GhostId) -> Unit,
    initialModelId: String = "",
    onOpenLibrary: () -> Unit = {},
    vm: ModelStudioViewModel = koinViewModel(key = "model-$objectId-$initialModelId") { parametersOf(objectId, initialModelId) },
) {
    val save by vm.save.collectAsStateWithLifecycle()
    val model by vm.model.collectAsStateWithLifecycle()
    val style by vm.style.collectAsStateWithLifecycle()
    val presets by vm.presets.collectAsStateWithLifecycle()
    val library by vm.library.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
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
            val backdrop = previewLight(model.lighting).backdrop
            Box(
                Modifier.fillMaxSize()
                    .background(Brush.radialGradient(listOf(backdrop.copy(alpha = 0.55f), Color.Transparent)))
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
                busy?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = GhostTheme.colors.info, modifier = Modifier.align(Alignment.TopCenter).padding(8.dp)) }
            }
        },
    ) {
        when (tabs[tab]) {
            "Model" -> {
                SegmentedChoice(listOf(false, true), model.modelId != null, { if (it) "My models" else "Built-in shapes" }, { mine ->
                    if (!mine) vm.useModel(null) else library.firstOrNull()?.let { vm.useModel(it.id) }
                })
                if (model.modelId == null) {
                    ChoiceChips(PrimitiveShape.entries, model.shape, Models::shapeLabel, { s -> vm.update { it.copy(shape = s) } })
                    Text("Built-in shapes are real 3D meshes, placed in AR as solid objects.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                SectionLabel("3D model library")
                if (library.isEmpty()) {
                    Text("Import your own model: glTF (.glb, or .gltf with everything embedded) or OBJ. It is kept on this device and can be used by any number of ghosts.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                library.forEach { asset ->
                    val selected = asset.id == model.modelId
                    Row(
                        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
                            .background(if (selected) GhostTheme.colors.glowDeep.copy(alpha = 0.6f) else MaterialTheme.colorScheme.surfaceContainerHigh)
                            .clickable(role = Role.RadioButton) { vm.useModel(asset.id) }.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(asset.name, style = MaterialTheme.typography.bodyMedium, color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                            Text("${asset.format.label} · ${asset.info.triangles} triangles" + if (asset.info.textures > 0) " · textured" else "", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SecondaryButton("Import 3D file", vm::importModel, Modifier.weight(1f), enabled = busy == null)
                    SecondaryButton("Manage library", onOpenLibrary, Modifier.weight(1f))
                }
            }
            "Material" -> {
                if (model.modelId != null) {
                    ToggleRow("Model's own colours", "The colours and textures from the file", model.useModelColors) { v -> vm.update { it.copy(useModelColors = v) } }
                    if (model.useModelColors) LabeledSlider("Tint", model.tintStrength, 0f..1f, "${(model.tintStrength * 100).roundToInt()}%", { v -> vm.update { it.copy(tintStrength = v) } })
                }
                ColorRow(if (model.modelId != null && model.useModelColors) "Tint colour" else "Colour", model.color.toColor(), { c -> vm.update { it.copy(color = c.copy(alpha = 1f).toArgbLong()) } }, allowAlpha = false)
                ChoiceChips(MaterialKind.entries, model.material, Models::materialLabel, { m -> vm.update { it.copy(material = m) } })
                LabeledSlider("Opacity", model.opacity, 0.2f..1f, "${(model.opacity * 100).roundToInt()}%", { v -> vm.update { it.copy(opacity = v) } })
                ToggleRow("Wireframe", "Show only the edges", model.wireframe) { w -> vm.update { it.copy(wireframe = w) } }
                Text("Matte, glossy, metallic, glass and glowing materials are used in AR too (under the real light there).", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            "Light" -> {
                Text("Preview lighting", style = MaterialTheme.typography.bodyMedium)
                ChoiceChips(LightPreset.entries, model.lighting, Models::lightLabel, { l -> vm.update { it.copy(lighting = l) } })
                LabeledSlider("Light direction", model.lightAzimuthDeg, 0f..359f, "${model.lightAzimuthDeg.roundToInt()}°", { v -> vm.update { it.copy(lightAzimuthDeg = v) } })
                LabeledSlider("Light height", model.lightElevationDeg, 5f..89f, "${model.lightElevationDeg.roundToInt()}°", { v -> vm.update { it.copy(lightElevationDeg = v) } })
                Text("This light is for previewing here and in your library. In AR the object is lit by the real light around you, as the camera measures it.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
            "Position" -> {
                Text("Which way is up", style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SecondaryButton("Tip forward 90°", { vm.update { it.copy(quarterTurnsX = it.quarterTurnsX + 1) } }, Modifier.weight(1f))
                    SecondaryButton("Roll 90°", { vm.update { it.copy(quarterTurnsZ = it.quarterTurnsZ + 1) } }, Modifier.weight(1f))
                }
                Text("Models made \"Z up\" (many CAD and 3D-print files) lie on their side: tip them forward once.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("On a surface", style = MaterialTheme.typography.bodyMedium)
                ChoiceChips(ModelPivot.entries, model.pivot, Models::pivotLabel, { p -> vm.update { it.copy(pivot = p) } })
                LabeledSlider("Raise or lower", model.liftCm, -50f..100f, "${if (model.liftCm > 0) "+" else ""}${model.liftCm.roundToInt()} cm", { v -> vm.update { it.copy(liftCm = (v * 2).roundToInt() / 2f) } })
                Text("Where it stands when you place it in AR: resting on its base, or with its middle at the surface; raised to float, or lowered into the ground.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                SecondaryButton("Reset position", { vm.update { it.copy(quarterTurnsX = 0, quarterTurnsZ = 0, pivot = ModelPivot.BASE, liftCm = 0f) } }, Modifier.fillMaxWidth())
            }
            "Style" -> StylePanel(style, vm::setStyle, presets, { vm.savePreset(it) }, { vm.deletePreset(it) }, StyleCapabilities(frame = false))
            else -> DetailsPanel(save, vm::onTitle, vm::onDescription, vm::onAttachLocation)
        }
    }
}
