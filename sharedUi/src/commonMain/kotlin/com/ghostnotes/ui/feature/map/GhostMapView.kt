package com.ghostnotes.ui.feature.map

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.MutatorMutex
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ghostnotes.shared.domain.map.GeoBounds
import com.ghostnotes.shared.domain.map.MapCamera
import com.ghostnotes.shared.domain.map.MapCluster
import com.ghostnotes.shared.domain.map.MapGhost
import com.ghostnotes.shared.domain.map.MapPoint
import com.ghostnotes.shared.domain.map.MapTileService
import com.ghostnotes.shared.domain.map.MarkerClusterer
import com.ghostnotes.shared.domain.map.WebMercator
import com.ghostnotes.shared.domain.map.WorldPoint
import com.ghostnotes.shared.domain.places.SavedLocation
import com.ghostnotes.shared.domain.settings.DistanceFormatter
import com.ghostnotes.shared.domain.settings.DistanceUnit
import com.ghostnotes.shared.domain.spatial.DeviceHeading
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.domain.spatial.GeoFix
import com.ghostnotes.ui.common.Presentation
import com.ghostnotes.ui.designsystem.GhostIcons
import com.ghostnotes.ui.designsystem.GhostPalette
import com.ghostnotes.ui.designsystem.GhostTheme
import com.ghostnotes.ui.feature.places.PlacePresentation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * The map's camera as Compose state (centre, zoom, viewport in dp). Gestures and animations go
 * through one [MutatorMutex], so a touch always stops a running fly-to or fling.
 */
@Stable
class MapCameraState(center: GeoCoordinate, zoom: Double) {
    var center by mutableStateOf(center)
        private set
    var zoom by mutableDoubleStateOf(zoom)
        private set
    var viewport by mutableStateOf(Size.Zero)
        internal set
    private val mutex = MutatorMutex()

    val camera: MapCamera get() = MapCamera(center, zoom, viewport.width.toDouble().coerceAtLeast(1.0), viewport.height.toDouble().coerceAtLeast(1.0))
    val isLaidOut: Boolean get() = viewport.width > 0 && viewport.height > 0

    fun snapTo(c: GeoCoordinate, z: Double = zoom) {
        center = c
        zoom = z.coerceIn(MapCamera.MIN_ZOOM, MapCamera.MAX_ZOOM)
    }

    internal fun apply(c: MapCamera) { center = c.center; zoom = c.zoom }
    fun panBy(dxDp: Double, dyDp: Double) = apply(camera.panBy(dxDp, dyDp))
    fun zoomBy(factor: Double, focusXDp: Double = viewport.width / 2.0, focusYDp: Double = viewport.height / 2.0) =
        apply(camera.zoomAround(factor, focusXDp, focusYDp))

    suspend fun stop() = mutex.mutate(MutatePriority.UserInput) { }

    /** Flies to [target] at [targetZoom]: a straight move in world space with eased zoom. */
    suspend fun animateTo(target: GeoCoordinate, targetZoom: Double = zoom, durationMs: Int = 480) = mutex.mutate {
        val z1 = targetZoom.coerceIn(MapCamera.MIN_ZOOM, MapCamera.MAX_ZOOM)
        if (durationMs <= 0) { snapTo(target, z1); return@mutate }
        val s = WebMercator.toWorld(center)
        val t = WebMercator.toWorld(target)
        var dx = t.x - s.x
        if (dx > 0.5) dx -= 1.0
        if (dx < -0.5) dx += 1.0
        val z0 = zoom
        animate(0f, 1f, animationSpec = tween(durationMs, easing = FastOutSlowInEasing)) { f, _ ->
            val x = s.x + dx * f
            center = WebMercator.toGeo(WorldPoint(x - floor(x), s.y + (t.y - s.y) * f))
            zoom = z0 + (z1 - z0) * f
        }
    }

    suspend fun animateToBounds(bounds: GeoBounds, paddingDp: Double = 64.0, maxZoom: Double = 17.0, durationMs: Int = 480) {
        val target = camera.fitting(bounds, paddingDp, maxZoom)
        animateTo(target.center, target.zoom, durationMs)
    }

    internal suspend fun fling(vxDp: Float, vyDp: Float) = mutex.mutate {
        var last = Offset.Zero
        AnimationState(Offset.VectorConverter, Offset.Zero, Offset(vxDp, vyDp)).animateDecay(exponentialDecay(frictionMultiplier = 2.2f)) {
            val d = value - last
            last = value
            panBy(d.x.toDouble(), d.y.toDouble())
        }
    }
}

/**
 * The interactive personal map: street tiles (or a plain base), labels, the user's position with
 * its GPS error and compass cone, saved places with their radius, ghost markers clustered by zoom,
 * offline-area outlines and a straight guide line. Gestures: drag (with fling), pinch, double-tap to
 * zoom in, long-press to drop a pin.
 */
@Composable
fun GhostMapView(
    state: MapCameraState,
    tiles: TileRenderCache,
    layers: MapLayersShown,
    ghosts: List<MapGhost>,
    places: List<SavedLocation>,
    visitCounts: Map<String, Long>,
    offlineAreas: List<GeoBounds>,
    me: GeoFix?,
    meIsStale: Boolean,
    heading: DeviceHeading?,
    selection: MapSelection?,
    guideTarget: GeoCoordinate?,
    unit: DistanceUnit,
    showCrosshair: Boolean,
    reduceMotion: Boolean,
    onSelectGhost: (MapGhost) -> Unit,
    onSelectPlace: (SavedLocation) -> Unit,
    onTapMap: () -> Unit,
    onLongPress: (GeoCoordinate) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current.density
    val scope = rememberCoroutineScope()
    val measurer = rememberTextMeasurer(cacheSize = 256)
    val colors = GhostTheme.colors
    val accent = MaterialTheme.colorScheme.primary

    // Tiles follow the camera; the cache skips tiles that have scrolled away before their turn.
    LaunchedEffect(layers.streets) {
        if (!layers.streets) return@LaunchedEffect
        snapshotFlow { if (state.isLaidOut) state.camera.visibleTiles(MapTileService.MAX_TILE_ZOOM, marginPx = 128.0) else emptyList() }
            .distinctUntilChanged()
            .collect { tiles.request(it) }
    }

    // Clusters are rebuilt at half-zoom steps, not every frame.
    val zoomStep by remember { derivedStateOf { floor(state.zoom * 2) / 2 } }
    val points = remember(ghosts) { ghosts.map { MapPoint(it.objectId.value, it.coordinate) } }
    val ghostById = remember(ghosts) { ghosts.associateBy { it.objectId.value } }
    val clusters = remember(points, zoomStep) { MarkerClusterer.cluster(points, zoomStep) }

    // For screen readers: whether the street map is actually there.
    val tileVersion = tiles.version.intValue
    val streetSummary = if (!layers.streets || !state.isLaidOut) "" else {
        val sum = tiles.summary(state.camera.visibleTiles(MapTileService.MAX_TILE_ZOOM))
        tileVersion.let { "" } + when {
            sum.ready == sum.total -> " Street map shown."
            sum.missing > 0 -> " Street map missing for part of this view."
            else -> " Street map loading (${sum.ready} of ${sum.total})."
        }
    }
    Box(
        modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged { state.viewport = Size(it.width / density, it.height / density) }
            .pointerInput(Unit) { mapTransformGestures(state, scope, density) }
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { onTapMap() },
                    onDoubleTap = { p -> scope.launch { val c = state.camera.zoomAround(2.0, p.x / density.toDouble(), p.y / density.toDouble()); state.animateTo(c.center, c.zoom, if (reduceMotion) 0 else 260) } },
                    onLongPress = { p -> onLongPress(state.camera.toGeo(p.x / density.toDouble(), p.y / density.toDouble())) },
                )
            }
            .semantics { contentDescription = "Map. ${ghosts.size} ghosts and ${places.size} places shown." + streetSummary }
            .testTag("ghost-map"),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            tiles.version.intValue // redraw when tiles arrive
            if (!state.isLaidOut) return@Canvas
            val cam = state.camera
            if (layers.streets) drawStreetTiles(cam, tiles, density, layers.buildings) else drawPlainBase(cam, density)
            val mpp = cam.metersPerPixel

            val screen = { c: GeoCoordinate -> screenOffset(cam, c, density) }
            val metersToPx = { m: Double -> (m / mpp * density).toFloat() }

            // Downloaded areas.
            if (layers.offlineAreas) for (b in offlineAreas) {
                val nw = screen(GeoCoordinate(b.north, b.west)); val se = screen(GeoCoordinate(b.south, b.east))
                drawRect(colors.info.copy(alpha = 0.55f), topLeft = nw, size = Size(se.x - nw.x, se.y - nw.y),
                    style = Stroke(1.5f * density, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6 * density, 4 * density))))
            }

            // Saved places: their radius.
            if (layers.places) for (p in places) {
                val c = screen(p.coordinate)
                val r = metersToPx(p.radiusM).coerceAtLeast(3 * density)
                val selected = selection is MapSelection.Place && selection.id == p.id
                val visits = visitCounts[p.id] ?: 0
                val fill = if (layers.visits && visits > 0) (0.08f + 0.05f * ln(visits.toFloat() + 1f)).coerceAtMost(0.35f) else 0.07f
                drawCircle(accent.copy(alpha = if (selected) fill + 0.08f else fill), r, c)
                drawCircle(accent.copy(alpha = if (selected) 0.9f else 0.45f), r, c, style = Stroke((if (selected) 2f else 1f) * density))
            }

            // Recorded GPS error of each ghost.
            if (layers.accuracy && layers.ghosts) for (g in ghosts) {
                val c = screen(g.coordinate)
                val r = metersToPx(g.accuracyM)
                if (r > 4 * density) {
                    drawCircle(colors.info.copy(alpha = 0.06f), r, c)
                    drawCircle(colors.info.copy(alpha = 0.35f), r, c, style = Stroke(1f * density))
                }
            }

            if (layers.streets && layers.labels) drawMapLabels(cam, tiles, measurer, density)

            // Straight line to where the user is heading.
            if (me != null && guideTarget != null) {
                drawLine(accent.copy(alpha = 0.8f), screen(me.coordinate), screen(guideTarget), 2.5f * density,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(8 * density, 6 * density)))
            }

            // The user: GPS error, compass cone, dot.
            if (me != null) {
                val c = screen(me.coordinate)
                val tone = if (meIsStale) GhostPalette.TextSecondary else colors.info
                val r = metersToPx(me.horizontalAccuracyM)
                if (r > 8 * density) {
                    drawCircle(tone.copy(alpha = 0.10f), r, c)
                    drawCircle(tone.copy(alpha = 0.40f), r, c, style = Stroke(1f * density))
                }
                if (heading != null && !meIsStale) {
                    val cone = Path().apply {
                        moveTo(c.x, c.y)
                        val len = 46 * density
                        val half = (heading.accuracyDeg.coerceIn(15.0, 60.0)).toFloat()
                        arcTo(androidx.compose.ui.geometry.Rect(c, len), -90f - half, half * 2, false)
                        close()
                    }
                    rotate(heading.trueHeadingDeg.toFloat(), c) {
                        drawPath(cone, Brush.radialGradient(listOf(tone.copy(alpha = 0.45f), Color.Transparent), c, 46 * density))
                    }
                }
                drawCircle(Color.White, 8 * density, c)
                drawCircle(tone, 6 * density, c)
            }
        }

        // Saved places: tappable chips.
        if (layers.places) for (p in places) key("place-" + p.id) {
            val selected = selection is MapSelection.Place && selection.id == p.id
            PlaceChip(p, selected, showLabel = selected || state.zoom >= 13.5, visits = visitCounts[p.id] ?: 0,
                modifier = Modifier.offset { centered(state, p.coordinate, density, 14.dp.toPx(), 14.dp.toPx()) },
                onClick = { onSelectPlace(p) })
        }

        // Ghosts and clusters.
        if (layers.ghosts) for (cl in clusters) key("cluster-" + cl.members.first().id + "-" + cl.size) {
            val single = if (cl.isSingle) ghostById[cl.members.first().id] else null
            if (single != null) {
                val g = single
                val selected = selection is MapSelection.Ghost && selection.objectId == g.objectId.value
                val size = if (selected) 46.dp else 38.dp
                GhostMarker(
                    g, selected, size,
                    distance = me?.let { DistanceFormatter.format(com.ghostnotes.shared.domain.spatial.GeoMath.distanceMeters(it.coordinate, g.coordinate), unit) },
                    modifier = Modifier.offset { centered(state, g.coordinate, density, size.toPx() / 2, size.toPx() / 2) },
                    onClick = { onSelectGhost(g) },
                )
            } else if (!cl.isSingle) {
                val size = (36 + 6 * ln(cl.size.toFloat())).dp
                ClusterMarker(cl, size, modifier = Modifier.offset { centered(state, cl.coordinate, density, size.toPx() / 2, size.toPx() / 2) }) {
                    scope.launch {
                        if (cl.inseparable() || state.zoom >= MapCamera.MAX_ZOOM - 0.5) {
                            ghostById[cl.members.first().id]?.let(onSelectGhost)
                        } else {
                            state.animateToBounds(cl.bounds, paddingDp = 72.0, maxZoom = MapCamera.MAX_ZOOM, durationMs = if (reduceMotion) 0 else 420)
                        }
                    }
                }
            }
        }

        // A dropped pin.
        (selection as? MapSelection.Pin)?.let { pin ->
            Icon(
                GhostIcons.Pin, contentDescription = "Dropped pin", tint = accent,
                modifier = Modifier.size(36.dp).offset { centered(state, pin.coordinate, density, 18.dp.toPx(), 33.dp.toPx()) },
            )
        }

        if (showCrosshair) {
            Box(Modifier.align(Alignment.Center).size(44.dp), contentAlignment = Alignment.Center) {
                Icon(GhostIcons.MyLocation, contentDescription = "Map centre", tint = colors.warning, modifier = Modifier.size(44.dp))
            }
        }

        ScaleBar(state, unit, Modifier.align(Alignment.BottomStart).padding(start = 12.dp, bottom = 10.dp))
        if (layers.streets) {
            Text(
                MapTileService.ATTRIBUTION,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                color = GhostPalette.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 8.dp, bottom = 6.dp)
                    .background(GhostPalette.Background.copy(alpha = 0.7f), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 1.dp),
            )
        }
    }
}

/** Which layers are on (a plain value so the map recomposes only when one changes). */
data class MapLayersShown(
    val streets: Boolean = true,
    val buildings: Boolean = true,
    val labels: Boolean = true,
    val ghosts: Boolean = true,
    val places: Boolean = true,
    val accuracy: Boolean = false,
    val offlineAreas: Boolean = true,
    val visits: Boolean = false,
)

private fun screenOffset(cam: MapCamera, c: GeoCoordinate, density: Float): Offset {
    val (x, y) = cam.toScreen(c)
    return Offset((x * density).toFloat(), (y * density).toFloat())
}

private fun centered(state: MapCameraState, c: GeoCoordinate, density: Float, ax: Float, ay: Float): IntOffset {
    val (x, y) = state.camera.toScreen(c)
    return IntOffset((x * density - ax).roundToInt(), (y * density - ay).roundToInt())
}

@Composable
private fun GhostMarker(g: MapGhost, selected: Boolean, size: androidx.compose.ui.unit.Dp, distance: String?, modifier: Modifier, onClick: () -> Unit) {
    val colors = GhostTheme.colors
    val ring = if (g.placedInAr) MaterialTheme.colorScheme.primary else colors.info
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .background(if (selected) colors.glowMoss else GhostPalette.SurfaceElevated.copy(alpha = 0.94f))
            .border(BorderStroke(if (selected) 2.5.dp else 1.5.dp, ring), CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = "Ghost: ${g.title}, ${Presentation.typeLabel(g.type)}" +
                    (if (g.placedInAr) ", placed in AR" else ", GPS position only") + (distance?.let { ", $it away" } ?: "")
            }
            .testTag("ghost-marker-${g.objectId.value}"),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Presentation.typeIcon(g.type), contentDescription = null, tint = if (selected) Color.White else ring, modifier = Modifier.size(size * 0.48f))
    }
}

@Composable
private fun ClusterMarker(cluster: MapCluster, size: androidx.compose.ui.unit.Dp, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .background(GhostTheme.colors.glowDeep.copy(alpha = 0.95f))
            .border(BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary), CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "${cluster.size} ghosts close together. Tap to zoom in." }
            .testTag("ghost-cluster"),
        contentAlignment = Alignment.Center,
    ) {
        Text(cluster.size.toString(), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun PlaceChip(p: SavedLocation, selected: Boolean, showLabel: Boolean, visits: Long, modifier: Modifier, onClick: () -> Unit) {
    val accent = MaterialTheme.colorScheme.primary
    Row(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) GhostTheme.colors.glowDeep else GhostPalette.Background.copy(alpha = 0.86f))
            .border(BorderStroke(1.dp, accent.copy(alpha = if (selected) 1f else 0.6f)), RoundedCornerShape(14.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "Place: ${p.label}, ${PlacePresentation.categoryLabel(p.category)}" + if (visits > 0) ", visited $visits times" else "" }
            .padding(horizontal = 6.dp, vertical = 5.dp)
            .testTag("place-chip-${p.id}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(PlacePresentation.categoryIcon(p.category), contentDescription = null, tint = accent, modifier = Modifier.size(16.dp))
        if (showLabel) {
            Spacer(Modifier.width(4.dp))
            Text(p.label, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 140.dp))
        }
    }
}

/** A scale bar with a round length (1, 2 or 5 × 10ⁿ). */
@Composable
private fun ScaleBar(state: MapCameraState, unit: DistanceUnit, modifier: Modifier) {
    if (!state.isLaidOut) return
    val mpp = state.camera.metersPerPixel
    val maxDp = 96.0
    val maxM = mpp * maxDp
    val metres = if (unit == DistanceUnit.IMPERIAL) maxM * 3.28084 else maxM
    val exp = floor(kotlin.math.log10(metres))
    val base = 10.0.pow(exp)
    val nice = listOf(5.0, 2.0, 1.0).map { it * base }.first { it <= metres }
    val lengthM = if (unit == DistanceUnit.IMPERIAL) nice / 3.28084 else nice
    val widthDp = (lengthM / mpp).toFloat()
    val label = DistanceFormatter.format(lengthM, unit)
    Box(modifier.semantics { contentDescription = "Scale: $label" }) {
        androidx.compose.foundation.layout.Column {
            Text(label, style = MaterialTheme.typography.labelSmall, color = GhostPalette.TextSecondary)
            Box(Modifier.width(widthDp.dp).padding(top = 2.dp).size(width = widthDp.dp, height = 3.dp).background(GhostPalette.TextSecondary.copy(alpha = 0.8f), RoundedCornerShape(1.dp)))
        }
    }
}

/** Drag with fling and pinch-zoom around the fingers, in one gesture loop. */
private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.mapTransformGestures(state: MapCameraState, scope: CoroutineScope, density: Float) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        scope.launch { state.stop() }
        val tracker = VelocityTracker()
        tracker.addPosition(down.uptimeMillis, down.position)
        var pastSlop = false
        var zoomAcc = 1f
        var panAcc = Offset.Zero
        var multi = false
        while (true) {
            val event = awaitPointerEvent()
            if (event.changes.none { it.pressed }) break
            if (event.changes.size > 1) multi = true
            val zoomChange = event.calculateZoom()
            val panChange = event.calculatePan()
            if (!pastSlop) {
                zoomAcc *= zoomChange
                panAcc += panChange
                val centroidSize = event.calculateCentroidSize(useCurrent = false)
                if (abs(1 - zoomAcc) * centroidSize > viewConfiguration.touchSlop || panAcc.getDistance() > viewConfiguration.touchSlop) pastSlop = true
            }
            if (pastSlop) {
                val centroid = event.calculateCentroid(useCurrent = false)
                if (zoomChange != 1f && centroid != Offset.Unspecified) {
                    state.zoomBy(zoomChange.toDouble(), centroid.x / density.toDouble(), centroid.y / density.toDouble())
                }
                if (panChange != Offset.Zero) state.panBy(panChange.x / density.toDouble(), panChange.y / density.toDouble())
                event.changes.forEach { if (it.positionChanged()) it.consume() }
            }
            val first = event.changes.first()
            if (!multi) tracker.addPosition(first.uptimeMillis, first.position) else tracker.resetTracking()
        }
        if (pastSlop && !multi) {
            val v = tracker.calculateVelocity()
            val speed = kotlin.math.sqrt(v.x * v.x + v.y * v.y)
            if (speed > 400f) scope.launch { state.fling(v.x / density, v.y / density) }
        }
    }
}
