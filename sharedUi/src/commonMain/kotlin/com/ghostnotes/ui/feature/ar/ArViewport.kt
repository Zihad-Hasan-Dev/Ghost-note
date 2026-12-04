package com.ghostnotes.ui.feature.ar

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import co.touchlab.kermit.Logger
import com.ghostnotes.shared.domain.model.Drawing
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.model.Handwriting
import com.ghostnotes.shared.domain.model.Photo
import com.ghostnotes.shared.domain.spatial.ar.ArEngine
import com.ghostnotes.shared.domain.spatial.ar.ArTexture
import com.ghostnotes.ui.media.MediaLoader
import com.ghostnotes.ui.render.GhostObjectView
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import org.koin.compose.koinInject
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Hosts the native AR camera view (Android `GLSurfaceView`, iOS `ARSCNView`) and forwards the
 * screen's lifecycle to the engine: the session runs only while the screen is resumed.
 */
@Composable
expect fun ArViewport(engine: ArEngine, modifier: Modifier = Modifier)

/** Starts the platform's AR runtime install/update flow (Google Play Services for AR on Android). */
@Composable
expect fun rememberArInstallAction(engine: ArEngine): () -> Unit

/**
 * Renders ghosts' 2D look (the same renderers as the library and detail screens) into textures for
 * the AR cards. The content is recorded into a graphics layer that is never drawn on screen, then
 * read back as pixels and scaled to at most [MAX_TEXTURE] px.
 */
@Composable
fun ArTextureBaker(requests: List<GhostObject>, keyOf: (GhostObject) -> String, onBaked: (GhostObject, ArTexture, Float, Float) -> Unit) {
    // Invisible and silent: the rendered cards must not reach screen readers either.
    Box(Modifier.size(1.dp).wrapContentSize(Alignment.TopStart, unbounded = true).clearAndSetSemantics { }) {
        // A couple at a time keeps the UI thread responsive.
        requests.take(2).forEach { obj -> key(keyOf(obj)) { BakeOne(obj, keyOf(obj), onBaked) } }
    }
}

@Composable
private fun BakeOne(obj: GhostObject, textureKey: String, onBaked: (GhostObject, ArTexture, Float, Float) -> Unit) {
    val layer = rememberGraphicsLayer()
    val density = LocalDensity.current
    val loader = koinInject<MediaLoader>()
    // Phase 10: smaller card textures on low-memory devices.
    val maxTexture = koinInject<com.ghostnotes.shared.core.DeviceProfile>().budget.arTextureMaxPx
    var size by remember { mutableStateOf(IntSize.Zero) }
    var ready by remember { mutableStateOf(false) }
    val recorded = remember { MutableStateFlow(false) }

    LaunchedEffect(textureKey) {
        // Warm the image cache with the exact sizes GhostObjectView asks for, so the first frames already show the image.
        when (val c = obj.content) {
            is Handwriting -> loader.image(c.renderAssetId, 1400)
            is Drawing -> loader.image(c.renderAssetId, 1400)
            is Photo -> loader.image(c.renderAssetId, 1200)
            else -> Unit
        }
        ready = true
    }
    if (!ready) return
    Box(
        Modifier
            .onSizeChanged { size = it }
            .drawWithContent {
                // Record only: nothing reaches the screen.
                layer.record { this@drawWithContent.drawContent() }
                recorded.value = true
            },
    ) {
        GhostObjectView(obj, scale = 1f)
    }
    LaunchedEffect(textureKey, ready) {
        // Wait (without requesting frames) until the content has been drawn, and so recorded, then a
        // little longer for images that were still decoding.
        recorded.first { it }
        repeat(2) { withFrameNanos { } }
        delay(150)
        val texture = runCatching {
            val full = layer.toImageBitmap()
            val scaled = downscale(full, maxTexture)
            val px = IntArray(scaled.width * scaled.height)
            scaled.readPixels(px)
            ArTexture(textureKey, scaled.width, scaled.height, px)
        }.getOrElse {
            Logger.withTag("ArTextureBaker").w(it) { "Could not render ${obj.id} for AR; using a plain card" }
            plainCard(textureKey)
        }
        val wPt = if (size.width > 0) size.width / density.density else 300f
        val hPt = if (size.height > 0) size.height / density.density else wPt * texture.height / max(1, texture.width)
        onBaked(obj, texture, wPt, hPt)
    }
}

private fun downscale(image: ImageBitmap, maxDim: Int): ImageBitmap {
    val longest = max(image.width, image.height)
    if (longest <= maxDim) return image
    val k = maxDim.toFloat() / longest
    val w = (image.width * k).roundToInt().coerceAtLeast(1)
    val h = (image.height * k).roundToInt().coerceAtLeast(1)
    val out = ImageBitmap(w, h)
    Canvas(out).drawImageRect(image, IntOffset.Zero, IntSize(image.width, image.height), IntOffset.Zero, IntSize(w, h), Paint().apply { filterQuality = androidx.compose.ui.graphics.FilterQuality.High })
    return out
}

/** A fallback card (dark panel with an accent border) if the 2D renderer could not be read back. */
private fun plainCard(key: String): ArTexture {
    val w = 256; val h = 160
    val px = IntArray(w * h) { i ->
        val x = i % w; val y = i / w
        val border = x < 4 || y < 4 || x >= w - 4 || y >= h - 4
        if (border) 0xFF8EB89D.toInt() else 0xF21B242C.toInt()
    }
    return ArTexture("$key#plain", w, h, px)
}

