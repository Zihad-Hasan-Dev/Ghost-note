package com.ghostnotes.ui.feature.studio

import androidx.compose.runtime.Composable
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.ui.feature.studio.audio.AudioStudioScreen
import com.ghostnotes.ui.feature.studio.canvas.CanvasStudioScreen
import com.ghostnotes.ui.feature.studio.model.ModelStudioScreen
import com.ghostnotes.ui.feature.studio.photo.PhotoStudioScreen
import com.ghostnotes.ui.feature.studio.sticker.StickerStudioScreen
import com.ghostnotes.ui.feature.studio.text.TextStudioScreen

/** One entry per creatable object type. Adding a new type means adding its studio here and a renderer in GhostObjectView. */
data class StudioEntry(val type: GhostObjectType, val title: String, val description: String)

object StudioRegistry {
    val entries: List<StudioEntry> = listOf(
        StudioEntry(GhostObjectType.TEXT, "Text note", "Rich text with fonts, colours, themes, size, transparency, shadows and corners"),
        StudioEntry(GhostObjectType.HANDWRITING, "Handwriting", "Write with your finger: pens, sizes, colours, paper, eraser, undo"),
        StudioEntry(GhostObjectType.DRAWING, "Drawing", "Brushes and your own brushes, layers with blend modes, selections, image editing, effects, PNG/JPEG/WebP/SVG export"),
        StudioEntry(GhostObjectType.PHOTO, "Photo", "Capture or import, then crop, rotate, adjust, frame, caption and position"),
        StudioEntry(GhostObjectType.AUDIO, "Audio", "Voice or ambient recordings; split, cut, trim, fade, markers, speed and looping"),
        StudioEntry(GhostObjectType.STICKER, "Sticker & decor", "Symbols, nature, wayfinding marks, decorative elements and emoji"),
        StudioEntry(GhostObjectType.MODEL_3D, "3D object", "Built-in shapes or your own glTF/OBJ models: materials, lighting preview, positioning"),
    )

    fun canEdit(type: GhostObjectType): Boolean = entries.any { it.type == type }
}

/** Opens the studio for [type], editing [objectId] or creating a new object when it is empty. */
@Composable
fun StudioHost(type: GhostObjectType, objectId: String, onClose: () -> Unit, onSaved: (GhostId) -> Unit, modelId: String = "", onOpenModelLibrary: () -> Unit = {}) {
    when (type) {
        GhostObjectType.TEXT -> TextStudioScreen(objectId, onClose, onSaved)
        GhostObjectType.HANDWRITING -> CanvasStudioScreen(objectId, handwriting = true, onClose = onClose, onSaved = onSaved)
        GhostObjectType.DRAWING -> CanvasStudioScreen(objectId, handwriting = false, onClose = onClose, onSaved = onSaved)
        GhostObjectType.PHOTO -> PhotoStudioScreen(objectId, onClose, onSaved)
        GhostObjectType.AUDIO -> AudioStudioScreen(objectId, onClose, onSaved)
        GhostObjectType.STICKER -> StickerStudioScreen(objectId, onClose, onSaved)
        GhostObjectType.MODEL_3D -> ModelStudioScreen(objectId, onClose, onSaved, initialModelId = modelId, onOpenLibrary = onOpenModelLibrary)
        GhostObjectType.UNKNOWN -> onClose()
    }
}
