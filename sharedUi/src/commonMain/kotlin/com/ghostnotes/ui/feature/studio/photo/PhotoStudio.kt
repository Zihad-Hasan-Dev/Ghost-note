package com.ghostnotes.ui.feature.studio.photo

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.model.CaptionPosition
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.model.MediaKind
import com.ghostnotes.shared.domain.model.ObjectStyle
import com.ghostnotes.shared.domain.model.Photo
import com.ghostnotes.shared.domain.model.PhotoEdit
import com.ghostnotes.shared.domain.model.PhotoFrame
import com.ghostnotes.shared.domain.model.ShadowStyle
import com.ghostnotes.shared.domain.repository.DraftMedia
import com.ghostnotes.shared.domain.repository.GhostDraft
import com.ghostnotes.shared.platform.AppPermission
import com.ghostnotes.shared.platform.FileExporter
import com.ghostnotes.shared.platform.MediaPicker
import com.ghostnotes.shared.platform.PermissionController
import com.ghostnotes.ui.designsystem.CardTitle
import com.ghostnotes.ui.designsystem.GhostCard
import com.ghostnotes.ui.designsystem.GhostIcons
import com.ghostnotes.ui.designsystem.SecondaryButton
import com.ghostnotes.ui.designsystem.ToggleRow
import com.ghostnotes.ui.feature.studio.ChoiceChips
import com.ghostnotes.ui.feature.studio.DetailsPanel
import com.ghostnotes.ui.feature.studio.LabeledSlider
import com.ghostnotes.ui.feature.studio.StudioSaver
import com.ghostnotes.ui.feature.studio.StudioScaffold
import com.ghostnotes.ui.feature.studio.StudioViewModel
import com.ghostnotes.ui.feature.studio.StylePanel
import com.ghostnotes.ui.media.MediaLoader
import com.ghostnotes.ui.platform.ImageCodec
import com.ghostnotes.ui.render.PhotoCard
import com.ghostnotes.ui.render.PhotoFrames
import com.ghostnotes.ui.render.PhotoMath
import com.ghostnotes.ui.render.drawEditedPhoto
import com.ghostnotes.ui.render.renderEditedPhoto
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class PhotoUi(
    val image: ImageBitmap? = null,
    val width: Int = 0,
    val height: Int = 0,
    val edit: PhotoEdit = PhotoEdit(),
    val caption: String = "",
    /** Width/height ratio the crop is locked to, or null for free cropping. */
    val cropAspect: Float? = null,
    val busy: String? = null,
)

class PhotoStudioViewModel(
    objectId: String,
    saver: StudioSaver,
    private val loader: MediaLoader,
    private val picker: MediaPicker,
    private val exporter: FileExporter,
    private val permissions: PermissionController,
) : StudioViewModel(objectId, saver, GhostObjectType.PHOTO) {
    private val _ui = MutableStateFlow(PhotoUi())
    val ui: StateFlow<PhotoUi> = _ui.asStateFlow()
    private var newOriginal: ByteArray? = null
    private var savedOriginalId: String? = null
    val hasCamera: Boolean get() = picker.hasCamera()

    init {
        setContentReady(false)
        start(ObjectStyle(cornerRadius = 6f, shadow = ShadowStyle.MEDIUM))
    }

    override suspend fun onLoad(obj: GhostObject): AppResult<Unit> {
        val c = obj.content as? Photo ?: return AppResult.Err(AppError.Validation("This is not a photo"))
        val image = loader.image(c.originalAssetId, 2048) ?: return AppResult.Err(AppError.Storage("The original photo file could not be read"))
        savedOriginalId = c.originalAssetId
        _ui.value = PhotoUi(image, image.width, image.height, c.edit, c.caption)
        setContentReady(true)
        return AppResult.Ok(Unit)
    }

    fun acquire(fromCamera: Boolean) = viewModelScope.launch {
        if (fromCamera && !permissions.status(AppPermission.CAMERA).isGranted && !permissions.request(AppPermission.CAMERA).isGranted) {
            _save.update { it.copy(error = "Camera permission is needed to take a photo. You can allow it in Settings, or choose a photo from your library.") }
            return@launch
        }
        _ui.update { it.copy(busy = if (fromCamera) "Opening the camera…" else "Opening your photos…") }
        val result = if (fromCamera) picker.capturePhoto() else picker.pickImage()
        _ui.update { it.copy(busy = null) }
        val picked = when (result) {
            is AppResult.Err -> { _save.update { it.copy(error = result.error.message) }; return@launch }
            is AppResult.Ok -> result.value ?: return@launch
        }
        val image = withContext(saver.dispatchers.default) { ImageCodec.decode(picked.bytes) }
            ?: run { _save.update { it.copy(error = "That image could not be read") }; return@launch }
        newOriginal = picked.bytes
        savedOriginalId = null
        _ui.update { PhotoUi(image, image.width, image.height, PhotoEdit(), it.caption) }
        setContentReady(true)
        markDirty()
    }

    fun edit(transform: (PhotoEdit) -> PhotoEdit) {
        _ui.update { it.copy(edit = transform(it.edit).sanitized()) }
        markDirty()
    }

    fun setCaption(text: String) {
        _ui.update { it.copy(caption = text.take(Photo.CAPTION_MAX_LENGTH)) }
        markDirty()
    }

    /** Rotating by a quarter turn rotates the crop rectangle with the image. */
    fun rotate(clockwise: Boolean) = edit { e ->
        val turned = if (clockwise) e.copy(cropLeft = 1 - e.cropBottom, cropTop = e.cropLeft, cropRight = 1 - e.cropTop, cropBottom = e.cropRight)
        else e.copy(cropLeft = e.cropTop, cropTop = 1 - e.cropRight, cropRight = e.cropBottom, cropBottom = 1 - e.cropLeft)
        turned.copy(quarterTurns = e.quarterTurns + if (clockwise) 1 else 3)
    }

    fun flip() = edit { e -> e.copy(flipHorizontal = !e.flipHorizontal, cropLeft = 1 - e.cropRight, cropRight = 1 - e.cropLeft) }

    /** Locks the crop to [aspect] (or frees it), centred and as large as possible. */
    fun setCropAspect(aspect: Float?) {
        val u = _ui.value
        _ui.update { it.copy(cropAspect = aspect) }
        if (aspect == null || u.image == null) return
        val rotated = PhotoMath.rotatedSize(u.width, u.height, u.edit.quarterTurns)
        val imgAspect = rotated.width / rotated.height
        val (w, h) = if (aspect > imgAspect) 1f to imgAspect / aspect else aspect / imgAspect to 1f
        edit { it.copy(cropLeft = (1 - w) / 2, cropRight = (1 + w) / 2, cropTop = (1 - h) / 2, cropBottom = (1 + h) / 2, zoom = 1f, offsetX = 0f, offsetY = 0f) }
    }

    fun resetCrop() { _ui.update { it.copy(cropAspect = null) }; edit { it.copy(cropLeft = 0f, cropTop = 0f, cropRight = 1f, cropBottom = 1f) } }
    fun resetAdjustments() = edit { it.copy(brightness = 0f, contrast = 0f, saturation = 0f, warmth = 0f) }

    fun export() = viewModelScope.launch {
        val u = _ui.value
        val image = u.image ?: return@launch
        val jpg = withContext(saver.dispatchers.default) { ImageCodec.encodeJpeg(renderEditedPhoto(image, u.edit, 4096), 92) }
        val name = _save.value.title.ifBlank { "photo" }.replace(Regex("[^A-Za-z0-9 _-]"), "").trim().ifEmpty { "photo" } + ".jpg"
        when (val r = exporter.export(name, "image/jpeg", jpg)) {
            is AppResult.Ok -> if (r.value) _save.update { it.copy(status = "Exported $name") }
            is AppResult.Err -> _save.update { it.copy(error = r.error.message) }
        }
    }

    override suspend fun buildDraft(title: String, description: String, style: ObjectStyle): AppResult<GhostDraft> {
        val u = _ui.value
        val image = u.image ?: return AppResult.Err(AppError.Validation("Take or choose a photo first"))
        val render = ImageCodec.encodeJpeg(renderEditedPhoto(image, u.edit, 1600), 88)
        val media = mutableListOf(DraftMedia("new:render", MediaKind.RENDER, render, "image/jpeg", "jpg"))
        val originalId = savedOriginalId ?: run {
            val bytes = newOriginal ?: return AppResult.Err(AppError.Storage("The photo is missing"))
            media += DraftMedia("new:original", MediaKind.IMAGE, bytes, "image/jpeg", "jpg")
            "new:original"
        }
        val content = Photo(originalId, "new:render", u.width, u.height, u.edit.sanitized(), u.caption.trim())
        return AppResult.Ok(GhostDraft(GhostObjectType.PHOTO, title, description, content, style, media))
    }
}

private val tabs = listOf("Crop", "Rotate", "Adjust", "Frame", "Caption", "Position", "Style", "Details")

private data class AspectOption(val label: String, val ratio: Float?)
private val aspects = listOf(AspectOption("Free", null), AspectOption("1:1", 1f), AspectOption("4:3", 4f / 3f), AspectOption("3:4", 3f / 4f), AspectOption("16:9", 16f / 9f), AspectOption("9:16", 9f / 16f))

@Composable
fun PhotoStudioScreen(objectId: String, onClose: () -> Unit, onSaved: (GhostId) -> Unit, vm: PhotoStudioViewModel = koinViewModel(key = "photo-$objectId") { parametersOf(objectId) }) {
    val save by vm.save.collectAsStateWithLifecycle()
    val ui by vm.ui.collectAsStateWithLifecycle()
    val style by vm.style.collectAsStateWithLifecycle()
    val presets by vm.presets.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val image = ui.image

    StudioScaffold(
        title = if (save.isEdit) "Edit photo" else "New photo",
        save = save,
        tabs = if (image == null) emptyList() else tabs,
        selectedTab = tab,
        onTab = { tab = it },
        onClose = onClose,
        onSave = { vm.save() },
        onSaveWithoutLocation = { vm.save(forceWithoutLocation = true) },
        onSaved = onSaved,
        topActions = { if (image != null) com.ghostnotes.ui.designsystem.GhostTextButton("Export", { vm.export() }) },
        preview = {
            when {
                image == null -> AcquirePhoto(vm, ui.busy)
                tabs[tab] == "Crop" -> CropEditor(image, ui, vm)
                else -> BoxWithConstraints(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.Center) {
                    val aspect = PhotoMath.aspect(ui.width, ui.height, ui.edit)
                    val width = min(maxWidth.value - 24f, 340f)
                    val positioning = tabs[tab] == "Position"
                    val current by rememberUpdatedState(ui.edit)
                    Box(
                        Modifier.padding(12.dp).let { m ->
                            if (!positioning) m else m.pointerInput(Unit) {
                                detectTransformGestures { _, pan, zoom, _ ->
                                    val e = current
                                    val freeX = max(0.0001f, width * (1 - 1 / e.zoom) / 2f * density)
                                    val freeY = max(0.0001f, width / aspect * (1 - 1 / e.zoom) / 2f * density)
                                    vm.edit { it.copy(zoom = it.zoom * zoom, offsetX = it.offsetX - pan.x / freeX / e.zoom, offsetY = it.offsetY - pan.y / freeY / e.zoom) }
                                }
                            }.semantics { contentDescription = "Drag to position the photo, pinch to zoom" }
                        },
                    ) {
                        PhotoCard(image, ui.edit, ui.caption, style, aspect, widthDp = width)
                    }
                }
            }
        },
    ) {
        if (image == null) return@StudioScaffold
        when (tabs[tab]) {
            "Crop" -> {
                Text("Drag the corners or the middle of the frame.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                ChoiceChips(aspects, aspects.firstOrNull { it.ratio == ui.cropAspect } ?: aspects.first(), { it.label }, { vm.setCropAspect(it.ratio) })
                SecondaryButton("Reset crop", vm::resetCrop, Modifier.fillMaxWidth())
            }
            "Rotate" -> {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SecondaryButton("Rotate left", { vm.rotate(clockwise = false) }, Modifier.weight(1f))
                    SecondaryButton("Rotate right", { vm.rotate(clockwise = true) }, Modifier.weight(1f))
                }
                SecondaryButton(if (ui.edit.flipHorizontal) "Unflip" else "Flip horizontally", vm::flip, Modifier.fillMaxWidth())
                LabeledSlider("Straighten", ui.edit.straightenDeg, -45f..45f, "${(ui.edit.straightenDeg * 10).roundToInt() / 10f}°", { v -> vm.edit { it.copy(straightenDeg = v) } })
            }
            "Adjust" -> {
                fun pct(v: Float) = "${if (v > 0) "+" else ""}${(v * 100).roundToInt()}"
                LabeledSlider("Brightness", ui.edit.brightness, -1f..1f, pct(ui.edit.brightness), { v -> vm.edit { it.copy(brightness = v) } })
                LabeledSlider("Contrast", ui.edit.contrast, -1f..1f, pct(ui.edit.contrast), { v -> vm.edit { it.copy(contrast = v) } })
                LabeledSlider("Saturation", ui.edit.saturation, -1f..1f, pct(ui.edit.saturation), { v -> vm.edit { it.copy(saturation = v) } })
                LabeledSlider("Warmth", ui.edit.warmth, -1f..1f, pct(ui.edit.warmth), { v -> vm.edit { it.copy(warmth = v) } })
                SecondaryButton("Reset adjustments", vm::resetAdjustments, Modifier.fillMaxWidth())
            }
            "Frame" -> ChoiceChips(PhotoFrame.entries, ui.edit.frame, PhotoFrames::label, { f -> vm.edit { it.copy(frame = f) } })
            "Caption" -> {
                OutlinedTextField(ui.caption, vm::setCaption, label = { Text("Caption") }, modifier = Modifier.fillMaxWidth())
                Text("Position", style = MaterialTheme.typography.bodyMedium)
                ChoiceChips(CaptionPosition.entries, ui.edit.captionPosition, {
                    when (it) { CaptionPosition.BELOW -> "Below"; CaptionPosition.OVERLAY_BOTTOM -> "On photo, bottom"; CaptionPosition.OVERLAY_TOP -> "On photo, top" }
                }, { p -> vm.edit { it.copy(captionPosition = p) } })
            }
            "Position" -> {
                Text("Drag the photo to move it inside its frame; pinch to zoom.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                LabeledSlider("Zoom", ui.edit.zoom, 1f..4f, "×${(ui.edit.zoom * 10).roundToInt() / 10f}", { v -> vm.edit { it.copy(zoom = v) } })
                LabeledSlider("Horizontal", ui.edit.offsetX, -1f..1f, "${(ui.edit.offsetX * 100).roundToInt()}", { v -> vm.edit { it.copy(offsetX = v) } })
                LabeledSlider("Vertical", ui.edit.offsetY, -1f..1f, "${(ui.edit.offsetY * 100).roundToInt()}", { v -> vm.edit { it.copy(offsetY = v) } })
                SecondaryButton("Centre", { vm.edit { it.copy(zoom = 1f, offsetX = 0f, offsetY = 0f) } }, Modifier.fillMaxWidth())
            }
            "Style" -> StylePanel(style, vm::setStyle, presets, { vm.savePreset(it) }, { vm.deletePreset(it) })
            else -> {
                DetailsPanel(save, vm::onTitle, vm::onDescription, vm::onAttachLocation)
                SecondaryButton("Replace photo from library", { vm.acquire(fromCamera = false) }, Modifier.fillMaxWidth())
                if (vm.hasCamera) SecondaryButton("Replace with a new photo", { vm.acquire(fromCamera = true) }, Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun AcquirePhoto(vm: PhotoStudioViewModel, busy: String?) {
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        GhostCard(onClick = { vm.acquire(fromCamera = true) }, enabled = vm.hasCamera && busy == null, highlighted = true) {
            CardTitle(GhostIcons.Camera, "Take a photo")
            Text(if (vm.hasCamera) "Opens the camera. The photo is stored only on this device." else "This device has no camera.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        GhostCard(onClick = { vm.acquire(fromCamera = false) }, enabled = busy == null) {
            CardTitle(GhostIcons.Image, "Choose from library")
            Text("Uses the system photo picker. Ghost Notes only sees the photo you pick.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        busy?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

private enum class CropHandle { TL, TR, BL, BR, MOVE }

/** The whole (rotated, adjusted) image with a draggable crop rectangle. */
@Composable
private fun CropEditor(image: ImageBitmap, ui: PhotoUi, vm: PhotoStudioViewModel) {
    val rotated = PhotoMath.rotatedSize(ui.width, ui.height, ui.edit.quarterTurns)
    val full = ui.edit.copy(cropLeft = 0f, cropTop = 0f, cropRight = 1f, cropBottom = 1f, zoom = 1f, offsetX = 0f, offsetY = 0f, straightenDeg = 0f)
    val current by rememberUpdatedState(ui)
    var handle by remember { mutableStateOf<CropHandle?>(null) }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val aspect = rotated.width / rotated.height
        val boxW = min(maxWidth.value, maxHeight.value * aspect) * 0.94f
        Canvas(
            Modifier.width(boxW.dp).aspectRatio(aspect)
                .semantics { contentDescription = "Crop area" }
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = { p ->
                            val e = current.edit
                            val w = size.width.toFloat(); val h = size.height.toFloat()
                            val corners = mapOf(
                                CropHandle.TL to Offset(e.cropLeft * w, e.cropTop * h), CropHandle.TR to Offset(e.cropRight * w, e.cropTop * h),
                                CropHandle.BL to Offset(e.cropLeft * w, e.cropBottom * h), CropHandle.BR to Offset(e.cropRight * w, e.cropBottom * h),
                            )
                            val near = corners.minByOrNull { (it.value - p).getDistance() }
                            handle = if (near != null && (near.value - p).getDistance() < 36.dp.toPx()) near.key else CropHandle.MOVE
                        },
                        onDragEnd = { handle = null },
                        onDragCancel = { handle = null },
                    ) { change, drag ->
                        change.consume()
                        val dx = drag.x / size.width; val dy = drag.y / size.height
                        val lock = current.cropAspect?.let { it / aspect } // ratio in normalised units
                        vm.edit { e -> moveCrop(e, handle ?: CropHandle.MOVE, dx, dy, lock) }
                    }
                },
        ) {
            drawEditedPhoto(image, full)
            val e = ui.edit
            val l = e.cropLeft * size.width; val t = e.cropTop * size.height
            val r = e.cropRight * size.width; val b = e.cropBottom * size.height
            val shade = Color.Black.copy(alpha = 0.55f)
            drawRect(shade, Offset.Zero, Size(size.width, t))
            drawRect(shade, Offset(0f, b), Size(size.width, size.height - b))
            drawRect(shade, Offset(0f, t), Size(l, b - t))
            drawRect(shade, Offset(r, t), Size(size.width - r, b - t))
            drawRect(Color.White, Offset(l, t), Size(r - l, b - t), style = Stroke(2.dp.toPx()))
            for (i in 1..2) {
                drawLine(Color.White.copy(alpha = 0.35f), Offset(l + (r - l) * i / 3, t), Offset(l + (r - l) * i / 3, b))
                drawLine(Color.White.copy(alpha = 0.35f), Offset(l, t + (b - t) * i / 3), Offset(r, t + (b - t) * i / 3))
            }
            val hs = 9.dp.toPx()
            listOf(Offset(l, t), Offset(r, t), Offset(l, b), Offset(r, b)).forEach { drawCircle(Color(0xFF8EB89D), hs, it) }
        }
    }
}

private fun moveCrop(e: PhotoEdit, h: CropHandle, dx: Float, dy: Float, lock: Float?): PhotoEdit {
    val min = PhotoEdit.MIN_CROP
    var l = e.cropLeft; var t = e.cropTop; var r = e.cropRight; var b = e.cropBottom
    when (h) {
        CropHandle.MOVE -> {
            val w = r - l; val hh = b - t
            l = (l + dx).coerceIn(0f, 1f - w); t = (t + dy).coerceIn(0f, 1f - hh); r = l + w; b = t + hh
        }
        CropHandle.TL -> { l = (l + dx).coerceIn(0f, r - min); t = (t + dy).coerceIn(0f, b - min) }
        CropHandle.TR -> { r = (r + dx).coerceIn(l + min, 1f); t = (t + dy).coerceIn(0f, b - min) }
        CropHandle.BL -> { l = (l + dx).coerceIn(0f, r - min); b = (b + dy).coerceIn(t + min, 1f) }
        CropHandle.BR -> { r = (r + dx).coerceIn(l + min, 1f); b = (b + dy).coerceIn(t + min, 1f) }
    }
    if (lock != null && h != CropHandle.MOVE) {
        // Keep the locked aspect by adjusting the height around the dragged corner.
        val w = r - l
        val targetH = (w / lock).coerceAtMost(1f)
        if (h == CropHandle.TL || h == CropHandle.TR) t = (b - targetH).coerceAtLeast(0f) else b = (t + targetH).coerceAtMost(1f)
        if (abs((b - t) - targetH) > 0.001f) {
            val fixedW = (b - t) * lock
            if (h == CropHandle.TL || h == CropHandle.BL) l = r - fixedW else r = l + fixedW
        }
    }
    return e.copy(cropLeft = l, cropTop = t, cropRight = r, cropBottom = b)
}
