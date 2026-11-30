package com.ghostnotes.ui.render

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ghostnotes.shared.domain.creative.Waveform
import com.ghostnotes.shared.domain.model.Audio
import com.ghostnotes.shared.domain.model.ObjectStyle
import com.ghostnotes.ui.designsystem.GhostIcons
import kotlin.math.max

/**
 * Draws waveform bars. [progress] (0..1) colours the played part. Bars outside
 * [windowStart]..[windowEnd] (fractions of the whole) are dimmed, which is how trims are shown.
 */
fun DrawScope.drawWaveform(
    levels: List<Float>,
    color: Color,
    dimColor: Color = color.copy(alpha = 0.25f),
    playedColor: Color = color,
    progress: Float = -1f,
    windowStart: Float = 0f,
    windowEnd: Float = 1f,
    minBar: Float = 0.06f,
) {
    if (levels.isEmpty()) {
        drawLine(dimColor, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), strokeWidth = 2f)
        return
    }
    val n = levels.size
    val slot = size.width / n
    val barW = max(1f, slot * 0.62f)
    val mid = size.height / 2f
    for (i in 0 until n) {
        val frac = (i + 0.5f) / n
        val inWindow = frac in windowStart..windowEnd
        val h = max(minBar, levels[i]) * size.height * 0.92f
        val c = when {
            !inWindow -> dimColor
            progress >= 0f && frac <= progress -> playedColor
            progress >= 0f -> color.copy(alpha = 0.55f)
            else -> color
        }
        drawRoundRect(c, Offset(i * slot + (slot - barW) / 2f, mid - h / 2f), Size(barW, h), CornerRadius(barW / 2f))
    }
}

/** The compact "audio thumbnail": the trimmed waveform and its length. */
@Composable
fun AudioThumbnail(audio: Audio, modifier: Modifier = Modifier, color: Color = Color(0xFF8EB89D)) {
    val bars = Waveform.downsample(com.ghostnotes.shared.domain.creative.AudioPrograms.overview(audio, 72), 24)
    Canvas(modifier) { drawWaveform(bars, color) }
}

/** An audio object as it appears when placed: a card with an icon, title, waveform and duration. */
@Composable
fun AudioCard(title: String, audio: Audio, objectStyle: ObjectStyle, modifier: Modifier = Modifier, scale: Float = 1f, progress: Float = -1f) {
    val accent = objectStyle.glowColor?.toColor() ?: Color(0xFF8EB89D)
    // The edited timeline (Phase 8: every clip, trims and cuts applied).
    val bars = Waveform.downsample(com.ghostnotes.shared.domain.creative.AudioPrograms.overview(audio, 144), 48)
    Column(
        modifier
            .width((300 * scale).dp)
            .ghostObjectStyle(objectStyle, scale)
            .background(Color(0xE61B242C))
            .padding((16 * scale).dp),
        verticalArrangement = Arrangement.spacedBy((10 * scale).dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size((36 * scale).dp).clip(CircleShape).background(accent.copy(alpha = 0.2f)), contentAlignment = Alignment.Center) {
                Icon(GhostIcons.Audio, contentDescription = null, tint = accent, modifier = Modifier.size((18 * scale).dp))
            }
            Column(Modifier.weight(1f).padding(start = (10 * scale).dp)) {
                Text(title, color = Color(0xFFEDF2F4), fontSize = (15 * scale).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(Waveform.formatDuration(com.ghostnotes.shared.domain.creative.AudioPrograms.totalMs(audio)) + (if (audio.clips.size > 1) " · ${audio.clips.size} clips" else "") + (if (audio.loop) " · loop" else "") + (if (audio.speed != 1f) " · ${audio.speed}×" else ""), color = Color(0xFF8C9FA8), fontSize = (12 * scale).sp)
            }
        }
        Canvas(Modifier.fillMaxWidth().height((44 * scale).dp)) { drawWaveform(bars, accent, progress = progress) }
    }
}
