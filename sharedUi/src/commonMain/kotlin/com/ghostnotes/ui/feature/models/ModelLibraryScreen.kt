package com.ghostnotes.ui.feature.models

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.model.Model3D
import com.ghostnotes.shared.domain.model3d.ModelAsset
import com.ghostnotes.shared.domain.model3d.ModelAssetRepository
import com.ghostnotes.shared.domain.model3d.ModelImport
import com.ghostnotes.shared.platform.FileExporter
import com.ghostnotes.shared.platform.FilePicker
import com.ghostnotes.ui.common.Presentation
import com.ghostnotes.ui.designsystem.DetailScreen
import com.ghostnotes.ui.designsystem.EmptyState
import com.ghostnotes.ui.designsystem.GhostCard
import com.ghostnotes.ui.designsystem.GhostIcons
import com.ghostnotes.ui.designsystem.GhostTextButton
import com.ghostnotes.ui.designsystem.GhostTheme
import com.ghostnotes.ui.designsystem.PrimaryButton
import com.ghostnotes.ui.render.ModelView
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel

class ModelLibraryViewModel(
    private val models: ModelAssetRepository,
    private val picker: FilePicker,
    private val exporter: FileExporter,
) : ViewModel() {
    val all: StateFlow<List<ModelAsset>?> = models.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val usage: StateFlow<Map<String, Int>> = models.observeUsage().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())
    private val _message = MutableStateFlow<Pair<String, Boolean>?>(null)
    val message: StateFlow<Pair<String, Boolean>?> = _message.asStateFlow()
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    fun import() = viewModelScope.launch {
        val f = when (val r = picker.pickFile(listOf("model/gltf-binary", "model/gltf+json", "model/obj", "application/octet-stream", "*/*"), ModelImport.MAX_FILE_BYTES.toLong())) {
            is AppResult.Ok -> r.value ?: return@launch
            is AppResult.Err -> { _message.value = r.error.message to true; return@launch }
        }
        _busy.value = true
        _message.value = when (val r = models.import(f.name, f.bytes)) {
            is AppResult.Ok -> "Imported “${r.value.name}”: ${r.value.info.triangles} triangles" + (r.value.info.warnings.firstOrNull()?.let { ". $it" } ?: "") to false
            is AppResult.Err -> r.error.message to true
        }
        _busy.value = false
    }

    fun rename(id: String, name: String) = viewModelScope.launch { (models.rename(id, name) as? AppResult.Err)?.let { _message.value = it.error.message to true } }

    fun delete(id: String) = viewModelScope.launch {
        _message.value = when (val r = models.delete(id)) {
            is AppResult.Ok -> "Model deleted" to false
            is AppResult.Err -> r.error.message to true
        }
    }

    fun export(asset: ModelAsset) = viewModelScope.launch {
        val bytes = when (val r = models.bytes(asset.id)) { is AppResult.Ok -> r.value; is AppResult.Err -> { _message.value = r.error.message to true; return@launch } }
        val name = asset.name.replace(Regex("[^A-Za-z0-9 _-]"), "").trim().ifEmpty { "model" } + "." + asset.format.extensions.first()
        val mime = when (asset.format.key) { "glb" -> "model/gltf-binary"; "gltf" -> "model/gltf+json"; else -> "model/obj" }
        when (val r = exporter.export(name, mime, bytes)) {
            is AppResult.Ok -> if (r.value) _message.value = "Exported $name" to false
            is AppResult.Err -> _message.value = r.error.message to true
        }
    }
}

/** The local 3D model library: import, preview, rename, export, delete unused models, and make 3D ghosts from them. */
@Composable
fun ModelLibraryScreen(onBack: () -> Unit, onNewObject: (modelId: String) -> Unit, vm: ModelLibraryViewModel = koinViewModel()) {
    val all by vm.all.collectAsStateWithLifecycle()
    val usage by vm.usage.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    var renaming by remember { mutableStateOf<ModelAsset?>(null) }
    var deleting by remember { mutableStateOf<ModelAsset?>(null) }
    DetailScreen(title = "3D model library", onBack = onBack) {
        Text(
            "Models you imported, stored once on this device. Supported: glTF 2.0 (.glb, or .gltf with embedded data) and OBJ, up to ${ModelImport.MAX_TRIANGLES / 1000}k triangles and ${ModelImport.MAX_FILE_BYTES / (1024 * 1024)} MB.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        PrimaryButton(if (busy) "Importing…" else "Import 3D file", vm::import, Modifier.fillMaxWidth(), enabled = !busy, loading = busy)
        message?.let { (t, err) -> Text(t, color = if (err) GhostTheme.colors.danger else GhostTheme.colors.positive, style = MaterialTheme.typography.bodyMedium) }
        val list = all ?: return@DetailScreen
        if (list.isEmpty()) { EmptyState(GhostIcons.Cube, "No models yet", "Import a .glb, .gltf or .obj file. It stays on this device."); return@DetailScreen }
        val totalBytes = list.sumOf { it.info.sizeBytes }
        Text("${list.size} model${if (list.size == 1) "" else "s"} · ${Presentation.bytes(totalBytes)}", style = GhostTheme.text.mono, color = MaterialTheme.colorScheme.onSurfaceVariant)
        list.forEach { a ->
            val used = usage[a.id] ?: 0
            GhostCard {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ModelView(Model3D(modelId = a.id, sizeCm = 30f, yawDeg = 30f, pitchDeg = 15f), Modifier.size(84.dp), animate = false)
                    Column(Modifier.weight(1f)) {
                        Text(a.name, style = MaterialTheme.typography.titleSmall)
                        Text("${a.format.label} · ${a.info.triangles} triangles · ${Presentation.bytes(a.info.sizeBytes)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            listOfNotNull(
                                "${a.info.materials} material${if (a.info.materials == 1) "" else "s"}",
                                "${a.info.textures} texture${if (a.info.textures == 1) "" else "s"}".takeIf { a.info.textures > 0 },
                                if (used == 0) "not used" else "used by $used ghost${if (used == 1) "" else "s"}",
                            ).joinToString(" · "),
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        a.info.warnings.firstOrNull()?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = GhostTheme.colors.warning) }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    GhostTextButton("New 3D object", { onNewObject(a.id) })
                    GhostTextButton("Rename", { renaming = a })
                    GhostTextButton("Export", { vm.export(a) })
                    GhostTextButton("Delete", { deleting = a }, color = GhostTheme.colors.danger)
                }
            }
        }
    }
    renaming?.let { a ->
        var name by remember(a.id) { mutableStateOf(a.name) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Rename model") },
            text = { OutlinedTextField(name, { name = it.take(ModelAsset.NAME_MAX) }, singleLine = true) },
            confirmButton = { GhostTextButton("Rename", { vm.rename(a.id, name); renaming = null }) },
            dismissButton = { GhostTextButton("Cancel", { renaming = null }) },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    }
    deleting?.let { a ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete “${a.name}”?") },
            text = { Text("The model file is removed from this device. A model that a ghost still uses cannot be deleted.") },
            confirmButton = { GhostTextButton("Delete", { vm.delete(a.id); deleting = null }, color = GhostTheme.colors.danger) },
            dismissButton = { GhostTextButton("Cancel", { deleting = null }) },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    }
}
