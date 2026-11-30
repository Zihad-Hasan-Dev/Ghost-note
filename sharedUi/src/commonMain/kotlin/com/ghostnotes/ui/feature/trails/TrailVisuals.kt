package com.ghostnotes.ui.feature.trails

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.repository.GhostObjectRepository
import com.ghostnotes.shared.domain.trails.CoverMotif
import com.ghostnotes.shared.domain.trails.TrailCover
import com.ghostnotes.shared.domain.trails.TrailKind
import com.ghostnotes.shared.domain.trails.Warmth
import com.ghostnotes.ui.designsystem.LocalReduceMotion
import com.ghostnotes.ui.media.rememberAssetImage
import com.ghostnotes.ui.render.GhostThumbnail
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

object TrailText {
    fun kind(k: TrailKind) = when (k) {
        TrailKind.TRAIL -> "Ghost trail"
        TrailKind.TREASURE_HUNT -> "Treasure hunt"
    }

    fun duration(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return when {
            h > 0 -> "${h} h ${m} min"
            m > 0 -> "${m} min ${sec} s"
            else -> "${sec} s"
        }
    }

    fun warmth(w: Warmth) = when (w) {
        Warmth.FREEZING -> "Freezing: very far away"
        Warmth.COLD -> "Cold"
        Warmth.COOL -> "Cool"
        Warmth.WARM -> "Warm"
        Warmth.HOT -> "Hot: very close"
        Warmth.BURNING -> "Burning: you are right there"
    }

    fun trend(t: Int) = when {
        t > 0 -> "Warmer"
        t < 0 -> "Colder"
        else -> "About the same"
    }

    val motifs = CoverMotif.entries
    fun motif(m: CoverMotif) = when (m) {
        CoverMotif.CONTOURS -> "Contours"
        CoverMotif.CONSTELLATION -> "Stars"
        CoverMotif.COMPASS -> "Compass"
        CoverMotif.WAVES -> "Waves"
    }

    /** Cover palettes from the app's spatial glow colours (dark → light). */
    val palettes: List<List<Color>> = listOf(
        listOf(Color(0xFF0D1216), Color(0xFF284635), Color(0xFF4A6354), Color(0xFF8EB89D)),
        listOf(Color(0xFF0D1216), Color(0xFF344552), Color(0xFF5B7A8C), Color(0xFF9FC3D6)),
        listOf(Color(0xFF120F18), Color(0xFF3B2F4A), Color(0xFF6B5C80), Color(0xFFC6B3E0)),
        listOf(Color(0xFF16110B), Color(0xFF4A3A26), Color(0xFF8C6D45), Color(0xFFE0C08E)),
    )
}

/** A trail's cover: generated artwork, a stored picture, or a ghost. Generated covers are pure drawing (no files). */
@Composable
fun TrailCoverArt(cover: TrailCover, kind: TrailKind, modifier: Modifier = Modifier) {
    Box(modifier.clip(androidx.compose.material3.MaterialTheme.shapes.large).background(Color(0xFF141B20)).semantics { contentDescription = "Cover of the ${TrailText.kind(kind).lowercase()}" }) {
        when (cover) {
            is TrailCover.Generated -> Canvas(Modifier.fillMaxSize()) { drawGeneratedCover(cover, kind) }
            is TrailCover.Image -> {
                val img = rememberAssetImage(cover.assetId, 900)
                if (img != null) Image(img, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                else Canvas(Modifier.fillMaxSize()) { drawGeneratedCover(TrailCover.Generated(), kind) }
            }
            is TrailCover.Ghost -> {
                val repo = koinInject<GhostObjectRepository>()
                val obj by remember(cover.objectId) { repo.observe(GhostId(cover.objectId)) }.collectAsState(null)
                Canvas(Modifier.fillMaxSize()) { drawGeneratedCover(TrailCover.Generated(cover.objectId.hashCode(), 0, CoverMotif.CONTOURS), kind) }
                obj?.let { o ->
                    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        GhostThumbnail(o, size = min(maxWidth.value, maxHeight.value).let { androidx.compose.ui.unit.Dp(it * 0.86f) })
                    }
                }
            }
        }
    }
}

/** Deterministic artwork from the seed, palette and motif: the same cover on every device. */
fun DrawScope.drawGeneratedCover(c: TrailCover.Generated, kind: TrailKind) {
    val pal = TrailText.palettes[((c.palette % TrailText.palettes.size) + TrailText.palettes.size) % TrailText.palettes.size]
    val rnd = Random(c.seed)
    drawRect(Brush.linearGradient(listOf(pal[0], pal[1]), Offset.Zero, Offset(size.width, size.height)))
    val w = size.width; val h = size.height
    when (c.motif) {
        CoverMotif.CONTOURS -> {
            val cx = w * (0.3f + rnd.nextFloat() * 0.4f); val cy = h * (0.35f + rnd.nextFloat() * 0.3f)
            val phase = rnd.nextFloat() * 6f
            for (ring in 1..11) {
                val r = min(w, h) * 0.07f * ring
                val path = Path()
                for (k in 0..64) {
                    val a = k / 64f * 2f * PI.toFloat()
                    val wobble = 1f + 0.12f * sin(a * 3f + phase + ring * 0.4f) + 0.06f * cos(a * 5f - phase)
                    val x = cx + cos(a) * r * wobble * 1.3f; val y = cy + sin(a) * r * wobble
                    if (k == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(path, pal[if (ring % 3 == 0) 3 else 2].copy(alpha = 0.25f + 0.04f * (11 - ring)), style = Stroke(if (ring % 3 == 0) 2.2f else 1.2f))
            }
        }
        CoverMotif.CONSTELLATION -> {
            val stars = List(14) { Offset(w * (0.08f + rnd.nextFloat() * 0.84f), h * (0.1f + rnd.nextFloat() * 0.8f)) }
            val chain = stars.take(7).sortedBy { it.x }
            for (i in 1 until chain.size) drawLine(pal[2].copy(alpha = 0.7f), chain[i - 1], chain[i], strokeWidth = 1.5f)
            stars.forEachIndexed { i, s ->
                val r = if (i < 7) 3.5f else 1.8f
                drawCircle(Brush.radialGradient(listOf(pal[3].copy(alpha = 0.6f), Color.Transparent), s, r * 5), r * 5, s)
                drawCircle(pal[3], r, s)
            }
        }
        CoverMotif.COMPASS -> {
            val center = Offset(w * 0.5f, h * 0.5f)
            val r = min(w, h) * 0.38f
            drawCircle(pal[2].copy(alpha = 0.5f), r, center, style = Stroke(1.5f))
            drawCircle(pal[2].copy(alpha = 0.3f), r * 0.7f, center, style = Stroke(1f))
            rotate(rnd.nextFloat() * 40f - 20f, center) {
                for (k in 0 until 8) {
                    val a = k * PI.toFloat() / 4f
                    val long = k % 2 == 0
                    val tip = Offset(center.x + sin(a) * r * (if (long) 1f else 0.6f), center.y - cos(a) * r * (if (long) 1f else 0.6f))
                    val left = Offset(center.x + sin(a - 0.35f) * r * 0.16f, center.y - cos(a - 0.35f) * r * 0.16f)
                    val right = Offset(center.x + sin(a + 0.35f) * r * 0.16f, center.y - cos(a + 0.35f) * r * 0.16f)
                    drawPath(Path().apply { moveTo(tip.x, tip.y); lineTo(left.x, left.y); lineTo(center.x, center.y); lineTo(right.x, right.y); close() },
                        if (k == 0) pal[3] else pal[2].copy(alpha = if (long) 0.8f else 0.5f))
                }
            }
        }
        CoverMotif.WAVES -> {
            for (line in 0 until 9) {
                val y0 = h * (0.15f + line * 0.09f)
                val amp = h * (0.02f + rnd.nextFloat() * 0.04f)
                val freq = 1.5f + rnd.nextFloat() * 2f
                val path = Path()
                for (k in 0..48) {
                    val x = w * k / 48f
                    val y = y0 + sin(k / 48f * freq * 2f * PI.toFloat() + line) * amp
                    if (k == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(path, pal[if (line % 4 == 0) 3 else 2].copy(alpha = 0.6f), style = Stroke(1.6f, cap = StrokeCap.Round))
            }
        }
    }
    // A hunt has its X; a trail its dotted route.
    if (kind == TrailKind.TREASURE_HUNT) {
        val x = Offset(w * 0.78f, h * 0.72f); val s = min(w, h) * 0.06f
        drawLine(pal[3], Offset(x.x - s, x.y - s), Offset(x.x + s, x.y + s), strokeWidth = 4f, cap = StrokeCap.Round)
        drawLine(pal[3], Offset(x.x + s, x.y - s), Offset(x.x - s, x.y + s), strokeWidth = 4f, cap = StrokeCap.Round)
    } else {
        for (k in 0 until 9) {
            val t = k / 8f
            drawCircle(pal[3].copy(alpha = 0.8f), 2.6f, Offset(w * (0.12f + 0.76f * t), h * (0.82f - 0.25f * sin(t * PI.toFloat()))))
        }
    }
    drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.35f)), startY = h * 0.55f, endY = h))
}

/**
 * The celebration when a stop or a whole trail is found: rings of light spreading out and sparks drifting
 * upwards, then settling. With Reduce motion it is a single still glow.
 */
@Composable
fun Celebration(big: Boolean, key: Any, modifier: Modifier = Modifier) {
    val reduce = LocalReduceMotion.current
    val progress = remember(key) { Animatable(if (reduce) 1f else 0f) }
    LaunchedEffect(key) {
        if (!reduce) launch { progress.animateTo(1f, tween(if (big) 2_600 else 1_400, easing = if (big) LinearEasing else FastOutSlowInEasing)) }
    }
    val accent = Color(0xFF8EB89D)
    val gold = Color(0xFFE0C08E)
    val seeds = remember(key) { Random(key.hashCode()).let { r -> List(if (big) 48 else 18) { floatArrayOf(r.nextFloat(), r.nextFloat(), r.nextFloat()) } } }
    Canvas(modifier.semantics { contentDescription = if (big) "Celebration: trail complete" else "Stop found" }) {
        val t = progress.value
        val c = Offset(size.width / 2f, size.height * 0.45f)
        val maxR = min(size.width, size.height) * (if (big) 0.6f else 0.42f)
        drawCircle(Brush.radialGradient(listOf(accent.copy(alpha = 0.45f * (1f - t * 0.6f)), Color.Transparent), c, maxR), maxR, c)
        for (ring in 0 until (if (big) 3 else 2)) {
            val rt = ((t * 1.3f) - ring * 0.18f).coerceIn(0f, 1f)
            if (rt <= 0f) continue
            drawCircle((if (ring == 1) gold else accent).copy(alpha = (1f - rt) * 0.9f), maxR * rt, c, style = Stroke(3f + 5f * (1f - rt)))
        }
        for (s in seeds) {
            val a = s[0] * 2f * PI.toFloat()
            val speed = 0.35f + s[1] * 0.65f
            val d = maxR * speed * t
            val p = Offset(c.x + cos(a) * d, c.y + sin(a) * d - maxR * 0.35f * t * t * s[2])
            val alpha = (1f - t).coerceIn(0f, 1f) * (0.5f + 0.5f * s[2])
            drawCircle(if (s[2] > 0.5f) gold.copy(alpha = alpha) else accent.copy(alpha = alpha), 2f + 3f * s[1], p)
        }
    }
}
