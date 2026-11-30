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
        StudioEntry(GhostObjectType.DRAWING, "Drawing", "Brushes, layers, shapes, fill, image import, canvas size and PNG export"),
        StudioEntry(GhostObjectType.PHOTO, "Photo", "Capture or import, then crop, rotate, adjust, frame, caption and position"),
        StudioEntry(GhostObjectType.AUDIO, "Audio", "Record with pause and resume, see the waveform, play back and trim"),
        StudioEntry(GhostObjectType.STICKER, "Sticker & decor", "Symbols, nature, wayfinding marks, decorative elements and emoji"),
        StudioEntry(GhostObjectType.MODEL_3D, "3D object", "Built-in 3D shapes with colour, material, proportions and size"),
    )

    fun canEdit(type: GhostObjectType): Boolean = entries.any { it.type == type }
}

/** Opens the studio for [type], editing [objectId] or creating a new object when it is empty. */
@Composable
fun StudioHost(type: GhostObjectType, objectId: String, onClose: () -> Unit, onSaved: (GhostId) -> Unit) {
    when (type) {
        GhostObjectType.TEXT -> TextStudioScreen(objectId, onClose, onSaved)
        GhostObjectType.HANDWRITING -> CanvasStudioScreen(objectId, handwriting = true, onClose = onClose, onSaved = onSaved)
        GhostObjectType.DRAWING -> CanvasStudioScreen(objectId, handwriting = false, onClose = onClose, onSaved = onSaved)
        GhostObjectType.PHOTO -> PhotoStudioScreen(objectId, onClose, onSaved)
        GhostObjectType.AUDIO -> AudioStudioScreen(objectId, onClose, onSaved)
        GhostObjectType.STICKER -> StickerStudioScreen(objectId, onClose, onSaved)
        GhostObjectType.MODEL_3D -> ModelStudioScreen(objectId, onClose, onSaved)
        GhostObjectType.UNKNOWN -> onClose()
    }
}
