package com.ghostnotes.ui.common

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ghostnotes.shared.domain.settings.DistanceFormatter
import com.ghostnotes.shared.domain.settings.DistanceUnit
import com.ghostnotes.shared.domain.spatial.ar.Presence
import com.ghostnotes.shared.domain.spatial.ar.RadarBlip
import com.ghostnotes.shared.domain.spatial.ar.RadarMath
import com.ghostnotes.ui.designsystem.GhostPalette
import kotlin.math.min

/**
 * The radar of nearby ghosts, centred on the user, "ahead" at the top.
 *  - Filled dot: located exactly by AR (its direction comes from tracking, so it is precise).
 *  - Ring with a soft arc: approximate (GPS + compass); the arc is the direction uncertainty.
 *  - Amber: needs the user's help. Grey: only a GPS position, never placed in AR.
 *  - Dashed circle: the direction is unknown (no compass, or closer than the GPS error).
 */
@Composable
fun GhostRadar(
    blips: List<RadarBlip>,
    unit: DistanceUnit,
    headingKnown: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = 112.dp,
    /** Half the camera's horizontal field of view, drawn as the "you are looking here" wedge. Null hides it. */
    viewHalfAngleDeg: Float? = 30f,
    onClick: (() -> Unit)? = null,
) {
    val range = RadarMath.rangeFor(blips.map { maxOf(it.distanceM, if (it.relativeDeg == null) it.ringM else 0.0) })
    val exact = blips.count { it.presence == Presence.EXACT }
    val approx = blips.count { it.presence == Presence.APPROXIMATE }
    val help = blips.count { it.presence == Presence.NEEDS_HELP }
    val geo = blips.count { it.presence == Presence.NOT_PLACED }
    val description = buildString {
        append("Radar, ${DistanceFormatter.format(range, unit)} range: ")
        append(listOfNotNull(
            "$exact here".takeIf { exact > 0 }, "$approx approximate".takeIf { approx > 0 },
            "$help need help".takeIf { help > 0 }, "$geo GPS only".takeIf { geo > 0 },
        ).ifEmpty { listOf("no ghosts") }.joinToString(", "))
        if (!headingKnown && blips.any { it.presence != Presence.EXACT }) append(". No compass direction")
    }
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .semantics { contentDescription = description }
            .testTag("ar_radar"),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Canvas(Modifier.size(size)) {
            val r = min(this.size.width, this.size.height) / 2f
            val c = Offset(r, r)
            drawCircle(GhostPalette.Background.copy(alpha = 0.72f), r, c)
            drawCircle(GhostPalette.Accent.copy(alpha = 0.35f), r - 1f, c, style = Stroke(1.5f))
            drawCircle(GhostPalette.Accent.copy(alpha = 0.16f), r * kotlin.math.sqrt(0.5f), c, style = Stroke(1f))
            viewHalfAngleDeg?.let { h ->
                drawArc(GhostPalette.Accent.copy(alpha = 0.13f), -90f - h, 2 * h, useCenter = true, topLeft = Offset(c.x - r, c.y - r), size = Size(2 * r, 2 * r))
            }
            drawCircle(GhostPalette.TextPrimary, 3.dp.toPx(), c)
            val inner = r - 6.dp.toPx()
            for (b in blips.sortedBy { it.focused }) {
                val color = when (b.presence) {
                    Presence.EXACT -> GhostPalette.Accent
                    Presence.APPROXIMATE -> GhostPalette.Info
                    Presence.NEEDS_HELP -> GhostPalette.Warning
                    Presence.NOT_PLACED -> GhostPalette.TextSecondary
                }
                val dot = (if (b.focused) 5.5f else 4f).dp.toPx()
                val rel = b.relativeDeg
                if (rel == null) {
                    val rr = RadarMath.ring(b.ringM, range) * inner
                    drawCircle(color.copy(alpha = 0.5f), rr.coerceAtLeast(dot), c, style = Stroke(1.2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f))))
                    continue
                }
                val (x, y) = RadarMath.position(b.distanceM, rel, range)
                val p = Offset(c.x + x * inner, c.y + y * inner)
                if (b.presence != Presence.EXACT && b.uncertaintyDeg > 0.0) {
                    val rr = RadarMath.ring(b.distanceM, range) * inner
                    val sweep = (2 * b.uncertaintyDeg).toFloat().coerceAtMost(359f)
                    drawArc(
                        color.copy(alpha = 0.28f), (-90.0 + rel - b.uncertaintyDeg).toFloat(), sweep, useCenter = false,
                        topLeft = Offset(c.x - rr, c.y - rr), size = Size(2 * rr, 2 * rr), style = Stroke(dot * 1.4f),
                    )
                }
                if (b.presence == Presence.EXACT) drawCircle(color, dot, p) else drawCircle(color, dot, p, style = Stroke(2f))
                if (b.focused) drawCircle(GhostPalette.TextPrimary, dot + 3.dp.toPx(), p, style = Stroke(1.5f))
            }
        }
        Text(
            DistanceFormatter.format(range, unit),
            color = GhostPalette.TextSecondary,
            fontSize = 9.sp,
            modifier = Modifier.padding(bottom = 4.dp),
        )
    }
}
