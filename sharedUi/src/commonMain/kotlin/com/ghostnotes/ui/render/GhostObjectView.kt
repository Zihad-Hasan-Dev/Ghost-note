package com.ghostnotes.ui.render

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ghostnotes.shared.domain.model.Audio
import com.ghostnotes.shared.domain.model.Drawing
import com.ghostnotes.shared.domain.model.GhostContent
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.model.Handwriting
import com.ghostnotes.shared.domain.model.Model3D
import com.ghostnotes.shared.domain.model.Photo
import com.ghostnotes.shared.domain.model.RichText
import com.ghostnotes.shared.domain.model.Sticker
import com.ghostnotes.ui.common.Presentation
import com.ghostnotes.ui.designsystem.GhostTheme
import com.ghostnotes.ui.media.rememberAssetImage

/** Width at which canvases and photos are shown at scale 1, in points. */
const val OBJECT_BASE_WIDTH = 300f

/**
 * Shows any ghost object as it looks when placed. Used by the detail screen; [scale] shrinks it.
 * Each content type has one renderer, so a new type only needs a branch here and a studio.
 */
@Composable
fun GhostObjectView(
    obj: GhostObject,
    modifier: Modifier = Modifier,
    scale: Float = 1f,
    audioProgress: Float = -1f,
    /**
     * Phase 7: what covers the ghost (sealed capsule, password, secret). Null works it out from the ghost
     * itself, so every caller that does not deliberately reveal it shows the cover.
     */
    concealment: com.ghostnotes.shared.domain.special.Concealment? = null,
) {
    val cover = concealment ?: com.ghostnotes.shared.domain.special.Concealments.of(obj, kotlin.time.Clock.System.now().toEpochMilliseconds())
    if (cover != com.ghostnotes.shared.domain.special.Concealment.NONE) {
        com.ghostnotes.ui.feature.special.ConcealedCard(obj, cover, modifier, scale)
        return
    }
    when (val c = obj.content) {
        is GhostContent.PlainText -> TextNoteCard(obj.title, plainToRich(c.text), obj.style, modifier, scale)
        is RichText -> TextNoteCard(obj.title, c, obj.style, modifier, scale)
        is Handwriting -> CanvasRender(c.renderAssetId, c.width, c.height, obj, modifier, scale)
        is Drawing -> CanvasRender(c.renderAssetId, c.width, c.height, obj, modifier, scale)
        is Photo -> {
            val loaded = com.ghostnotes.ui.media.rememberAssetImageState(c.renderAssetId, 1200)
            val image = loaded.image
            val aspect = image?.let { it.width.toFloat() / it.height } ?: PhotoMath.aspect(c.originalWidth, c.originalHeight, c.edit)
            Box(contentAlignment = Alignment.Center) {
                PhotoCard(image, c.edit, c.caption, obj.style, aspect, modifier, OBJECT_BASE_WIDTH, applyEdit = false, scale = scale)
                if (loaded.failed) DamagedMediaNote("This photo's file is missing or damaged", scale)
            }
        }
        is Audio -> AudioCard(obj.title, c, obj.style, modifier, scale, audioProgress)
        is Sticker -> StickerView(
            c.stickerId, c.tint.toColor(), c.rotationDeg, c.label, c.glow,
            modifier.size((c.size * scale).dp).ghostFreeformStyle(obj.style),
        )
        is Model3D -> ModelView(c, modifier.size((260 * scale).dp).ghostFreeformStyle(obj.style))
        is GhostContent.Protected -> com.ghostnotes.ui.feature.special.ConcealedCard(obj, com.ghostnotes.shared.domain.special.Concealment.LOCKED, modifier, scale)
        is GhostContent.Unsupported -> Text(
            "This content was made by a newer version of Ghost Notes and cannot be shown here. It is kept safely.",
            style = MaterialTheme.typography.bodyMedium,
            color = GhostTheme.colors.warning,
            modifier = modifier,
        )
    }
}

@Composable
private fun CanvasRender(assetId: String, w: Int, h: Int, obj: GhostObject, modifier: Modifier, scale: Float) {
    val loaded = com.ghostnotes.ui.media.rememberAssetImageState(assetId, 1400)
    val image = loaded.image
    Box(
        modifier.width((OBJECT_BASE_WIDTH * scale).dp).aspectRatio(w.toFloat() / h.coerceAtLeast(1)).ghostObjectStyle(obj.style, scale),
        contentAlignment = Alignment.Center,
    ) {
        if (image != null) Image(image, contentDescription = obj.title, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        when {
            loaded.failed -> DamagedMediaNote("This picture's file is missing or damaged", scale)
            image == null -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        }
    }
}

/** Phase 10: said instead of an endless spinner or an empty frame when a media file cannot be read. */
@Composable
private fun DamagedMediaNote(text: String, scale: Float) {
    androidx.compose.material3.Text(
        "$text. Settings → Data health can check it, and a backup can restore it.",
        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
        color = com.ghostnotes.ui.designsystem.GhostTheme.colors.warning,
        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        modifier = Modifier.padding((8 * scale.coerceIn(0.4f, 1.5f)).dp)
            .background(androidx.compose.material3.MaterialTheme.colorScheme.scrim, androidx.compose.material3.MaterialTheme.shapes.small)
            .padding((8 * scale.coerceIn(0.4f, 1.5f)).dp),
    )
}

/** A square thumbnail for lists. */
@Composable
fun GhostThumbnail(obj: GhostObject, size: Dp = 56.dp) {
    val shape = MaterialTheme.shapes.medium
    val cover = com.ghostnotes.shared.domain.special.Concealments.of(obj, kotlin.time.Clock.System.now().toEpochMilliseconds())
    Box(
        Modifier.size(size).clip(shape).background(GhostTheme.colors.glowDeep.copy(alpha = 0.45f)),
        contentAlignment = Alignment.Center,
    ) {
        if (cover != com.ghostnotes.shared.domain.special.Concealment.NONE) {
            com.ghostnotes.ui.feature.special.ConcealedThumbnail(obj, cover)
            return@Box
        }
        when (val c = obj.content) {
            is RichText, is GhostContent.PlainText -> {
                val rich = (c as? RichText) ?: plainToRich((c as GhostContent.PlainText).text)
                // A miniature of the note: its colours and font, the first lines of its text.
                Box(Modifier.fillMaxSize().background(rich.style.backgroundColor.toColor()).padding(5.dp)) {
                    Text(
                        richAnnotated(rich.text.ifBlank { obj.title }, rich.spans),
                        style = rich.style.bodyTextStyle().copy(fontSize = 7.sp, lineHeight = 8.5.sp),
                        maxLines = 5,
                        overflow = TextOverflow.Clip,
                    )
                }
            }
            is Handwriting, is Drawing, is Photo -> {
                val id = when (c) { is Handwriting -> c.renderAssetId; is Drawing -> c.renderAssetId; else -> (c as Photo).renderAssetId }
                val image = rememberAssetImage(id, 256)
                if (image != null) {
                    val bg = if (c is Handwriting || c is Drawing) Color(0xFF141B20) else Color.Transparent
                    Image(image, contentDescription = null, contentScale = if (c is Photo) ContentScale.Crop else ContentScale.Fit, modifier = Modifier.fillMaxSize().background(bg))
                }
            }
            is Audio -> AudioThumbnail(c, Modifier.fillMaxSize().padding(8.dp))
            is Sticker -> StickerView(c.stickerId, c.tint.toColor(), c.rotationDeg, c.label, false, Modifier.fillMaxSize().padding(6.dp))
            is Model3D -> ModelView(c, Modifier.fillMaxSize(), animate = false)
            is GhostContent.Unsupported, is GhostContent.Protected -> Icon(Presentation.typeIcon(obj.type), contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        }
    }
}
