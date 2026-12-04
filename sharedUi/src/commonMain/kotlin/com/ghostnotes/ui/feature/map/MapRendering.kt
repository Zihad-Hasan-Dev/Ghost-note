package com.ghostnotes.ui.feature.map

import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.sp
import com.ghostnotes.shared.domain.map.LabelKind
import com.ghostnotes.shared.domain.map.MapCamera
import com.ghostnotes.shared.domain.map.MapLabel
import com.ghostnotes.shared.domain.map.MapStyle
import com.ghostnotes.shared.domain.map.MapTileService
import com.ghostnotes.shared.domain.map.StyleRule
import com.ghostnotes.shared.domain.map.StyledTile
import com.ghostnotes.shared.domain.map.TileKey
import com.ghostnotes.shared.domain.map.TileOutcome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** What the map knows about one tile right now. */
sealed interface TileState {
    data object Loading : TileState
    data class Ready(val tile: StyledTile) : TileState
    data class Unavailable(val reason: TileOutcome.Unavailable.Reason) : TileState
}

/**
 * Main-thread cache of styled tiles and their drawing paths. Tiles are loaded through
 * [MapTileService] (disk first, then network if allowed) on background threads; the result is handed
 * back here, and [version] changes so the map redraws. Only geometry is cached (Compose [Path]s, one
 * per style rule per tile); no bitmaps, so memory stays small and rendering stays sharp at any zoom.
 */
@Stable
class TileRenderCache(private val service: MapTileService, private val scope: CoroutineScope, private val maxTiles: Int = 96) {
    /** Insertion order is recency: tiles that are wanted again are moved to the end in [request]. */
    private val states = LinkedHashMap<TileKey, TileState>()
    private val paths = HashMap<TileKey, List<Pair<StyleRule, Path>>>()
    private val loads = Semaphore(6)
    private var wanted: Set<TileKey> = emptySet()
    private var generation = 0
    val version = mutableIntStateOf(0)

    fun state(key: TileKey): TileState? = states[key]

    fun ready(key: TileKey): StyledTile? = (states[key] as? TileState.Ready)?.tile

    /** The nearest loaded ancestor of [key], to draw (scaled up) while [key] loads. */
    fun ancestor(key: TileKey): StyledTile? {
        var k: TileKey? = key.parent
        while (k != null) {
            ready(k)?.let { return it }
            k = k.parent
        }
        return null
    }

    /** Starts loading [keys] that are not known yet. Tiles that scroll away before their turn are skipped. */
    fun request(keys: List<TileKey>) {
        wanted = keys.toSet()
        for (k in keys) {
            val s = states[k]
            if (s != null) { states.remove(k); states[k] = s }
            // Known tiles are not asked for again; missing ones come back through retryUnavailable().
            if (s != null) continue
            states[k] = TileState.Loading
            val gen = generation
            scope.launch {
                val outcome = loads.withPermit {
                    if (k !in wanted) null else service.styled(k)
                }
                if (outcome == null) { states.remove(k); return@launch }
                // Started before the street map was switched on (or the network came back): a
                // "missing" answer from then is out of date, so ask again.
                if (outcome is TileOutcome.Unavailable && gen != generation) {
                    states.remove(k)
                    if (k in wanted) request(listOf(k) + wanted.filter { it != k })
                    return@launch
                }
                states[k] = when (outcome) {
                    is TileOutcome.Ready -> TileState.Ready(outcome.tile)
                    is TileOutcome.Unavailable -> TileState.Unavailable(outcome.reason)
                }
                trim()
                version.intValue++
            }
        }
    }

    /** Forgets tiles that could not be loaded, so they are tried again (after the street map is turned on). */
    fun retryUnavailable() {
        generation++
        states.entries.removeAll { it.value is TileState.Unavailable }
        version.intValue++
        request(wanted.toList())
    }

    private fun trim() {
        while (states.size > maxTiles) {
            val eldest = states.keys.firstOrNull { it !in wanted } ?: break
            states.remove(eldest)
            paths.remove(eldest)
        }
    }

    /** Phase 10 memory pressure (main thread): keep only the tiles on screen; drawing paths are rebuilt when needed. */
    fun trimForMemory() {
        states.keys.filter { it !in wanted && states[it] !is TileState.Loading }.forEach { states.remove(it); paths.remove(it) }
        paths.keys.retainAll(states.keys)
    }

    val cachedTiles: Int get() = states.size

    fun pathsFor(tile: StyledTile): List<Pair<StyleRule, Path>> = paths.getOrPut(tile.key) {
        tile.buckets.map { (rule, parts) ->
            val p = Path()
            val closed = rule is StyleRule.Fill
            for (part in parts) {
                if (part.size < 4) continue
                p.moveTo(part[0], part[1])
                var i = 2
                while (i + 1 < part.size) { p.lineTo(part[i], part[i + 1]); i += 2 }
                if (closed) p.close()
            }
            rule to p
        }
    }

    fun summary(keys: List<TileKey>): TileSummary {
        var ready = 0; var loading = 0; var off = 0; var offline = 0; var failed = 0
        for (k in keys) when (val s = states[k]) {
            is TileState.Ready -> ready++
            TileState.Loading, null -> loading++
            is TileState.Unavailable -> when (s.reason) {
                TileOutcome.Unavailable.Reason.NOT_STORED_MAP_OFF -> off++
                TileOutcome.Unavailable.Reason.NOT_STORED_OFFLINE -> offline++
                TileOutcome.Unavailable.Reason.SERVER_ERROR -> failed++
            }
        }
        return TileSummary(keys.size, ready, loading, off, offline, failed)
    }
}

data class TileSummary(val total: Int, val ready: Int, val loading: Int, val notStoredMapOff: Int, val notStoredOffline: Int, val failed: Int) {
    val missing: Int get() = notStoredMapOff + notStoredOffline + failed
}

private fun Long.argb() = Color(this.toInt())

/** Draws the street map for [camera] (in dp; [density] converts to pixels). */
fun DrawScope.drawStreetTiles(camera: MapCamera, cache: TileRenderCache, density: Float, buildings: Boolean) {
    drawRect(MapStyle.BACKGROUND.argb())
    val zoom = camera.zoom
    for (key in camera.visibleTiles(MapTileService.MAX_TILE_ZOOM)) {
        val (left, top, size) = camera.tileRect(key)
        val tile = cache.ready(key)
        val source = tile ?: cache.ancestor(key) ?: continue
        // An ancestor is drawn scaled up, clipped to the missing child's square.
        val (sl, st, ss) = if (tile != null) Triple(left, top, size) else {
            val d = key.z - source.key.z
            val n = 1 shl d
            val ox = key.x - (source.key.x shl d)
            val oy = key.y - (source.key.y shl d)
            Triple(left - ox * size, top - oy * size, size * n)
        }
        val scale = (ss * density / source.extent).toFloat()
        clipRect((left * density).toFloat(), (top * density).toFloat(), ((left + size) * density).toFloat(), ((top + size) * density).toFloat()) {
            withTransform({
                translate((sl * density).toFloat(), (st * density).toFloat())
                scale(scale, scale, Offset.Zero)
            }) {
                for ((rule, path) in cache.pathsFor(source)) {
                    if (zoom < rule.minZoom) continue
                    if (!buildings && rule.id.startsWith("building")) continue
                    when (rule) {
                        is StyleRule.Fill -> drawPath(path, rule.color.argb())
                        is StyleRule.Line -> {
                            val w = (rule.widthDp(zoom) * density / scale).toFloat()
                            val effect = rule.dashDp?.let { d -> PathEffect.dashPathEffect(FloatArray(d.size) { (d[it] * density / scale).toFloat() }) }
                            drawPath(path, rule.color.argb(), style = Stroke(width = w, cap = if (effect == null) StrokeCap.Round else StrokeCap.Butt, join = StrokeJoin.Round, pathEffect = effect))
                        }
                    }
                }
            }
        }
    }
}

/** The plain base used when there is no street map: the background and a faint grid that moves with the map. */
fun DrawScope.drawPlainBase(camera: MapCamera, density: Float) {
    drawRect(MapStyle.BACKGROUND.argb())
    val line = Color(0xFF18222AL.toInt())
    for (key in camera.visibleTiles(MapTileService.MAX_TILE_ZOOM)) {
        val (left, top, size) = camera.tileRect(key)
        val l = (left * density).toFloat(); val t = (top * density).toFloat(); val s = (size * density).toFloat()
        drawLine(line, Offset(l, t), Offset(l + s, t), 1f)
        drawLine(line, Offset(l, t), Offset(l, t + s), 1f)
    }
}

private fun labelStyle(kind: LabelKind): TextStyle = when (kind) {
    LabelKind.COUNTRY -> TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Medium, letterSpacing = 1.5.sp, color = Color(0xFFB7C5CC))
    LabelKind.STATE -> TextStyle(fontSize = 13.sp, letterSpacing = 1.sp, color = Color(0xFF8C9FA8))
    LabelKind.CITY -> TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Medium, color = Color(0xFFD5DFE3))
    LabelKind.TOWN -> TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium, color = Color(0xFFC3CFD5))
    LabelKind.VILLAGE, LabelKind.SUBURB -> TextStyle(fontSize = 12.sp, color = Color(0xFFA9B8BF))
    LabelKind.NEIGHBOURHOOD -> TextStyle(fontSize = 11.sp, letterSpacing = 0.6.sp, color = Color(0xFF8C9FA8))
    LabelKind.WATER -> TextStyle(fontSize = 11.sp, fontStyle = FontStyle.Italic, color = Color(0xFF5F87A0))
    LabelKind.ROAD -> TextStyle(fontSize = 10.sp, color = Color(0xFF8295A0))
    LabelKind.POI -> TextStyle(fontSize = 10.sp, color = Color(0xFF7F949E))
}

/**
 * Draws map labels: highest priority first, skipping any that would overlap one already drawn or
 * repeat the same text close by, and never more than [maxLabels]. Labels stay upright.
 */
fun DrawScope.drawMapLabels(
    camera: MapCamera,
    cache: TileRenderCache,
    measurer: TextMeasurer,
    density: Float,
    maxLabels: Int = 70,
    reserved: List<Rect> = emptyList(),
) {
    val zoom = camera.zoom
    val candidates = ArrayList<MapLabel>()
    val seen = HashSet<MapLabel>()
    for (key in camera.visibleTiles(MapTileService.MAX_TILE_ZOOM, marginPx = 64.0)) {
        val tile = cache.ready(key) ?: continue
        for (l in tile.labels) if (zoom >= l.minZoom && seen.add(l)) candidates += l
    }
    candidates.sortBy { it.priority }
    val placed = ArrayList<Rect>(reserved)
    val lastByText = HashMap<String, Offset>()
    val halo = Color(MapStyle.BACKGROUND.toInt()).copy(alpha = 0.9f)
    var drawn = 0
    val w = size.width; val h = size.height
    for (l in candidates) {
        if (drawn >= maxLabels) break
        val (sx, sy) = camera.toScreen(l.world)
        val x = (sx * density).toFloat(); val y = (sy * density).toFloat()
        if (x < -40 || y < -20 || x > w + 40 || y > h + 20) continue
        // The same road or place name from a neighbouring tile, close by: once is enough.
        val prev = lastByText[l.text]
        if (prev != null && (prev - Offset(x, y)).getDistance() < 140 * density) continue
        val layout: TextLayoutResult = measurer.measure(l.text, labelStyle(l.kind), maxLines = 1, constraints = Constraints(maxWidth = (220 * density).toInt()))
        val tw = layout.size.width.toFloat(); val th = layout.size.height.toFloat()
        val angle = l.angleDeg ?: 0.0
        // Axis-aligned box of the rotated text, with a little air.
        val rad = angle * kotlin.math.PI / 180.0
        val bw = (abs(cos(rad)) * tw + abs(sin(rad)) * th).toFloat() + 6 * density
        val bh = (abs(sin(rad)) * tw + abs(cos(rad)) * th).toFloat() + 4 * density
        val box = Rect(x - bw / 2, y - bh / 2, x + bw / 2, y + bh / 2)
        if (placed.any { it.overlaps(box) }) continue
        placed += box
        lastByText[l.text] = Offset(x, y)
        val topLeft = Offset(x - tw / 2, y - th / 2)
        if (l.angleDeg != null && abs(angle) > 1) {
            rotate(angle.toFloat(), Offset(x, y)) {
                drawText(layout, color = halo, topLeft = topLeft, drawStyle = Stroke(width = 2f * density))
                drawText(layout, topLeft = topLeft)
            }
        } else {
            drawText(layout, color = halo, topLeft = topLeft, drawStyle = Stroke(width = 2f * density))
            drawText(layout, topLeft = topLeft)
        }
        drawn++
    }
}
