package com.ghostnotes.ui.feature.special

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.special.Concealment
import com.ghostnotes.shared.domain.special.Concealments
import com.ghostnotes.ui.common.Presentation
import com.ghostnotes.ui.designsystem.GhostIcons
import com.ghostnotes.ui.designsystem.GhostTheme
import com.ghostnotes.ui.render.OBJECT_BASE_WIDTH
import kotlin.time.Clock

fun concealmentIcon(c: Concealment): ImageVector = when (c) {
    Concealment.SEALED_CAPSULE, Concealment.READY_CAPSULE, Concealment.EXPIRED_CAPSULE -> GhostIcons.Hourglass
    Concealment.LOCKED -> GhostIcons.Lock
    Concealment.SECRET -> GhostIcons.EyeOff
    Concealment.NONE -> GhostIcons.Ghost
}

fun concealmentHeadline(c: Concealment): String = when (c) {
    Concealment.SEALED_CAPSULE -> "Sealed time capsule"
    Concealment.READY_CAPSULE -> "Time capsule · ready to open"
    Concealment.EXPIRED_CAPSULE -> "Expired time capsule"
    Concealment.LOCKED -> "Password protected"
    Concealment.SECRET -> "Secret"
    Concealment.NONE -> ""
}

/**
 * What a covered ghost looks like everywhere it is drawn: the Library, its page, the Map preview and the
 * AR card. Never any of its content: only its (displayable) title, its kind and the line that explains
 * the cover (a countdown for a capsule).
 */
@Composable
fun ConcealedCard(obj: GhostObject, concealment: Concealment, modifier: Modifier = Modifier, scale: Float = 1f) {
    val now = Clock.System.now().toEpochMilliseconds()
    val line = when (concealment) {
        Concealment.SEALED_CAPSULE, Concealment.READY_CAPSULE, Concealment.EXPIRED_CAPSULE ->
            obj.special.capsule?.let { c -> SpecialText.capsuleLine(c, now) + c.message.takeIf { it.isNotBlank() }?.let { "\n“$it”" }.orEmpty() } ?: ""
        Concealment.LOCKED -> "Unlock it with its password to see it." + ((obj.content as? com.ghostnotes.shared.domain.model.GhostContent.Protected)?.hint?.takeIf { it.isNotBlank() }?.let { "\nHint: $it" } ?: "")
        Concealment.SECRET -> "Press and hold on its page to reveal it."
        Concealment.NONE -> ""
    }
    val glow = if (concealment == Concealment.EXPIRED_CAPSULE) GhostTheme.colors.glowSlate else GhostTheme.colors.glowMoss
    val shape = RoundedCornerShape((18 * scale).dp)
    Box(
        modifier
            .width((OBJECT_BASE_WIDTH * scale).dp)
            .aspectRatio(1.35f)
            .clip(shape)
            .background(Brush.verticalGradient(listOf(Color(0xFF1B242C), Color(0xFF141B20))))
            .border(1.dp, glow.copy(alpha = 0.7f), shape)
            .semantics(mergeDescendants = true) { contentDescription = "${concealmentHeadline(concealment)}: ${Concealments.displayTitle(obj)}" },
        contentAlignment = Alignment.Center,
    ) {
        Column(Modifier.padding((18 * scale).dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy((6 * scale).dp)) {
            Box(Modifier.size((46 * scale).dp).clip(RoundedCornerShape(50)).background(glow.copy(alpha = 0.25f)), contentAlignment = Alignment.Center) {
                Icon(concealmentIcon(concealment), contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size((24 * scale).dp))
            }
            Text(concealmentHeadline(concealment).uppercase(), style = GhostTheme.text.overline.copy(fontSize = (11 * scale).sp), color = GhostTheme.colors.textTertiary)
            Text(
                Concealments.displayTitle(obj), style = MaterialTheme.typography.titleMedium.copy(fontSize = (17 * scale).sp),
                maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
            )
            if (line.isNotBlank()) Text(line, style = MaterialTheme.typography.bodySmall.copy(fontSize = (12 * scale).sp), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, maxLines = 4)
        }
    }
}

/** The small square version for lists. */
@Composable
fun ConcealedThumbnail(obj: GhostObject, concealment: Concealment) {
    Box(Modifier.fillMaxSize().background(GhostTheme.colors.glowDeep.copy(alpha = 0.7f)), contentAlignment = Alignment.Center) {
        Icon(concealmentIcon(concealment), contentDescription = concealmentHeadline(concealment), tint = MaterialTheme.colorScheme.primary)
    }
}

/** The type label, or what covers it ("Sealed time capsule · Photo"). */
fun coveredTypeLabel(obj: GhostObject, c: Concealment): String =
    if (c == Concealment.NONE) Presentation.typeLabel(obj.type) else concealmentHeadline(c) + " · " + Presentation.typeLabel(obj.type)
