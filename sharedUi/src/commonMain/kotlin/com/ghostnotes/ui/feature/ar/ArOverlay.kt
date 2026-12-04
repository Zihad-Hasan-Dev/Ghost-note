package com.ghostnotes.ui.feature.ar

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.settings.AppSettings
import com.ghostnotes.shared.domain.settings.DistanceFormatter
import com.ghostnotes.shared.domain.settings.DistanceUnit
import com.ghostnotes.shared.domain.spatial.DeviceHeading
import com.ghostnotes.shared.domain.spatial.ar.ArCameraCapabilities
import com.ghostnotes.shared.domain.spatial.ar.ArCameraControls
import com.ghostnotes.shared.domain.spatial.ar.ArEngine
import com.ghostnotes.shared.domain.spatial.ar.EdgeIndicator
import com.ghostnotes.shared.domain.spatial.ar.ExploreGhost
import com.ghostnotes.shared.domain.spatial.ar.ExploreOverlay
import com.ghostnotes.shared.domain.spatial.ar.ExplorePrefs
import com.ghostnotes.shared.domain.spatial.ar.ExplorationModel
import com.ghostnotes.shared.domain.spatial.ar.HorizonMarker
import com.ghostnotes.shared.domain.spatial.ar.LockMethod
import com.ghostnotes.shared.domain.spatial.ar.Presence
import com.ghostnotes.shared.domain.spatial.ar.SpatialLabel
import com.ghostnotes.ui.common.Presentation
import com.ghostnotes.ui.designsystem.GhostIcons
import com.ghostnotes.ui.designsystem.GhostPalette
import com.ghostnotes.ui.designsystem.GhostTheme
import com.ghostnotes.ui.designsystem.SecondaryButton
import com.ghostnotes.ui.designsystem.ToggleRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.PI
import kotlin.math.roundToInt

/**
 * Recomputes the exploration overlay every frame from the latest AR camera. On a device this follows
 * the display's frame clock; where infinite frame loops are not allowed (UI tests), it falls back to
 * ~30 updates a second so the screen can still go idle.
 */
@Composable
fun rememberExploreOverlay(engine: ArEngine, ghosts: List<ExploreGhost>, heading: DeviceHeading?, prefs: ExplorePrefs): ExploreOverlay {
    var overlay by remember { mutableStateOf(ExploreOverlay()) }
    val ghostsNow by rememberUpdatedState(ghosts)
    val headingNow by rememberUpdatedState(heading)
    val prefsNow by rememberUpdatedState(prefs)
    fun compute() {
        val snap = engine.snapshot()
        overlay = ExplorationModel.overlay(snap?.camera, snap?.anchors ?: emptyMap(), ghostsNow, headingNow, prefsNow)
    }
    LaunchedEffect(engine) {
        try {
            while (isActive) withInfiniteAnimationFrameNanos { compute() }
        } catch (e: CancellationException) {
            if (!isActive) throw e
            // Infinite frame loops were refused (test policy): poll instead.
            while (isActive) { compute(); delay(33) }
        }
    }
    return overlay
}

/**
 * Where the overlay's tappable chips are on screen. The chips take no pointer input themselves, so a
 * drag or pinch that starts on a label still moves the ghost under it; a plain tap on the camera view
 * is checked against these rectangles first (labels, then arrows, then horizon markers).
 */
class OverlayHits {
    private val targets = HashMap<String, Pair<Rect, () -> Unit>>()

    fun put(key: String, bounds: Rect, action: () -> Unit) { targets[key] = bounds to action }
    fun remove(key: String) { targets.remove(key) }

    /** The action of the chip under a point (root coordinates), or null. */
    fun at(x: Float, y: Float): (() -> Unit)? = targets.entries
        .filter { it.value.first.contains(Offset(x, y)) }
        .minByOrNull { order(it.key) }?.value?.second

    private fun order(key: String) = when (key.firstOrNull()) { 'l' -> 0; 'e' -> 1; else -> 2 }
}

/** Registers a chip with [OverlayHits] and gives it a click action for screen readers (no pointer input). */
@Composable
private fun Modifier.tapTarget(hits: OverlayHits, key: String, label: String, onClick: () -> Unit): Modifier {
    val action by rememberUpdatedState(onClick)
    androidx.compose.runtime.DisposableEffect(key) { onDispose { hits.remove(key) } }
    return this
        .onGloballyPositioned { hits.put(key, it.boundsInRoot()) { action() } }
        .semantics(mergeDescendants = true) { role = Role.Button; onClick(label) { action(); true } }
}

/** Labels, edge arrows, horizon markers and "close by" hints, drawn over the camera view. */
@Composable
fun ExploreOverlayLayer(
    overlay: ExploreOverlay,
    ghosts: List<ExploreGhost>,
    prefs: ExplorePrefs,
    unit: DistanceUnit,
    onSelect: (String) -> Unit,
    onApproximate: (String) -> Unit,
    /** The free band of the camera view between the top controls and the bottom panel, in px. */
    safeTop: Float,
    safeBottom: Float,
    hits: OverlayHits,
    modifier: Modifier = Modifier,
) {
    val byId = remember(ghosts) { ghosts.associateBy { it.id } }
    val density = LocalDensity.current
    val margin = with(density) { 28.dp.toPx() }
    val labelRoom = with(density) { 34.dp.toPx() }
    // Indicators stay inside the free band; labels whose spot is under a panel are not drawn at all.
    val top = safeTop + margin
    val bottom = (safeBottom - margin).coerceAtLeast(top)
    Box(modifier.fillMaxSize()) {
        if (prefs.showApproximate) {
            for (m in overlay.horizon) {
                val g = byId[m.id] ?: continue
                androidx.compose.runtime.key("h:${m.id}") { HorizonMarkerView(m.copy(y = m.y.coerceIn(top, bottom)), g, unit, prefs.animate, hits) { onApproximate(m.id) } }
            }
        }
        for (e in overlay.edges) {
            if (!e.exact && !prefs.showApproximate) continue
            val g = byId[e.id] ?: continue
            androidx.compose.runtime.key("e:${e.id}") { EdgeArrow(e.copy(y = e.y.coerceIn(top, bottom)), g, unit, hits) { if (e.exact) onSelect(e.id) else onApproximate(e.id) } }
        }
        for (l in overlay.labels) {
            if (l.y - labelRoom < safeTop || l.y > safeBottom) continue
            val g = byId[l.id] ?: continue
            androidx.compose.runtime.key("l:${l.id}") { FloatingLabel(l, g, unit, prefs.animate, hits) { onSelect(l.id) } }
        }
    }
}

/**
 * Places a child so that its bottom-centre (or centre) sits on a pixel of the camera view, shifted
 * sideways if needed so it is never cut off by the screen edge.
 */
private enum class Anchor { BOTTOM, CENTER, TOP }

private fun Modifier.anchoredAt(x: Float, y: Float, anchor: Anchor = Anchor.BOTTOM, clamp: Boolean = true) = layout { measurable, constraints ->
    val p = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0, maxWidth = androidx.compose.ui.unit.Constraints.Infinity))
    layout(constraints.maxWidth, constraints.maxHeight) {
        val edge = 8.dp.roundToPx()
        val centred = (x - p.width / 2f).roundToInt()
        val left = if (clamp) centred.coerceIn(edge, (constraints.maxWidth - p.width - edge).coerceAtLeast(edge)) else centred
        val top = when (anchor) { Anchor.BOTTOM -> y - p.height; Anchor.CENTER -> y - p.height / 2f; Anchor.TOP -> y }
        p.place(left, top.roundToInt())
    }
}

@Composable
private fun rememberEntrance(animate: Boolean): Float {
    val a = remember { Animatable(if (animate) 0f else 1f) }
    LaunchedEffect(Unit) { if (animate) a.animateTo(1f, tween(320)) }
    return a.value
}

@Composable
private fun FloatingLabel(l: SpatialLabel, g: ExploreGhost, unit: DistanceUnit, animate: Boolean, hits: OverlayHits, onClick: () -> Unit) {
    val entrance = rememberEntrance(animate)
    val accent = GhostPalette.Accent
    Box(Modifier.fillMaxSize().anchoredAt(l.x, l.y)) {
        Row(
            Modifier
                .graphicsLayer {
                    alpha = l.alpha * entrance
                    val s = l.scale * (0.9f + 0.1f * entrance)
                    scaleX = s; scaleY = s
                    transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 1f)
                    translationY = (1f - entrance) * 12f
                }
                .clip(RoundedCornerShape(50))
                .background(if (l.selected) GhostPalette.GlowDeep.copy(alpha = 0.92f) else GhostPalette.Background.copy(alpha = 0.72f))
                .border(1.dp, if (l.focused || l.selected) accent else accent.copy(alpha = 0.3f), RoundedCornerShape(50))
                .tapTarget(hits, "l:${l.id}", "Open ${g.title}", onClick)
                .padding(horizontal = 10.dp, vertical = 5.dp)
                .widthIn(max = 200.dp)
                .testTag("ar_label_${l.id}"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(Presentation.typeIcon(g.type), contentDescription = null, tint = accent, modifier = Modifier.size(13.dp))
            Text(g.title, style = MaterialTheme.typography.labelMedium, color = GhostPalette.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            Text(DistanceFormatter.formatShort(l.distanceM.toDouble(), unit), style = GhostTheme.text.mono, color = GhostPalette.TextSecondary)
        }
    }
}

private fun presenceColor(p: Presence): Color = when (p) {
    Presence.EXACT -> GhostPalette.Accent
    Presence.APPROXIMATE -> GhostPalette.Info
    Presence.NEEDS_HELP -> GhostPalette.Warning
    Presence.NOT_PLACED -> GhostPalette.TextSecondary
}

private fun approxText(p: Presence): String = when (p) {
    Presence.NEEDS_HELP -> "needs help"
    Presence.NOT_PLACED -> "GPS only"
    else -> "approx."
}

@Composable
private fun EdgeArrow(e: EdgeIndicator, g: ExploreGhost, unit: DistanceUnit, hits: OverlayHits, onClick: () -> Unit) {
    val color = presenceColor(e.presence)
    val distance = if (e.exact) DistanceFormatter.formatShort(e.distanceM, unit) else "~" + DistanceFormatter.format(e.distanceM, unit)
    Box(Modifier.fillMaxSize().anchoredAt(e.x, e.y, Anchor.CENTER)) {
        Column(
            Modifier
                .clip(RoundedCornerShape(14.dp))
                .background(GhostPalette.Background.copy(alpha = 0.7f))
                .border(1.dp, color.copy(alpha = if (e.focused) 1f else 0.45f), RoundedCornerShape(14.dp))
                .tapTarget(hits, "e:${e.id}", if (e.exact) "Open ${g.title}" else "Help find ${g.title}", onClick)
                .padding(horizontal = 8.dp, vertical = 5.dp)
                .widthIn(max = 160.dp)
                .semantics { contentDescription = "${g.title}, $distance, ${if (e.exact) "off screen" else approxText(e.presence)}" }
                .testTag("ar_edge_${e.id}"),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // The chevron points right at angle 0.
            Icon(GhostIcons.ChevronRight, contentDescription = null, tint = color, modifier = Modifier.size(18.dp).rotate((e.angleRad * 180.0 / PI).toFloat()))
            Text(g.title, style = MaterialTheme.typography.labelSmall, color = GhostPalette.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (e.exact) distance else "$distance · ${approxText(e.presence)}", style = GhostTheme.text.mono, color = GhostPalette.TextSecondary, maxLines = 1)
        }
    }
}

@Composable
private fun HorizonMarkerView(m: HorizonMarker, g: ExploreGhost, unit: DistanceUnit, animate: Boolean, hits: OverlayHits, onClick: () -> Unit) {
    val color = presenceColor(m.presence)
    val entrance = rememberEntrance(animate)
    val density = LocalDensity.current
    val spreadDp = with(density) { m.spreadPx.coerceIn(24f, 4000f).toDp() }
    val gap = with(density) { 7.dp.toPx() }
    // The band is the direction uncertainty: the ghost is somewhere within it, not at its centre.
    // It is centred on the direction even when it runs off the screen; the chip stays on screen.
    Box(Modifier.fillMaxSize().anchoredAt(m.x, m.y, Anchor.CENTER, clamp = false).graphicsLayer { alpha = entrance }) {
        Box(Modifier.width(spreadDp).height(3.dp).clip(RoundedCornerShape(50)).background(color.copy(alpha = 0.35f)))
    }
    Box(Modifier.fillMaxSize().anchoredAt(m.x, m.y + gap, Anchor.TOP).graphicsLayer { alpha = entrance }) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Column(
                Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(GhostPalette.Background.copy(alpha = 0.68f))
                    .border(BorderStroke(1.dp, color.copy(alpha = if (m.focused) 1f else 0.4f)), RoundedCornerShape(12.dp))
                    .tapTarget(hits, "h:${m.id}", "Help find ${g.title}", onClick)
                    .padding(horizontal = 9.dp, vertical = 4.dp)
                    .widthIn(max = 180.dp)
                    .semantics { contentDescription = "${g.title}, about ${DistanceFormatter.format(m.distanceM, unit)} in this direction, ±${m.uncertaintyDeg.roundToInt()}°, ${approxText(m.presence)}" }
                    .testTag("ar_horizon_${m.id}"),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(g.title, style = MaterialTheme.typography.labelSmall, color = GhostPalette.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("~${DistanceFormatter.format(m.distanceM, unit)} · ${approxText(m.presence)}", style = GhostTheme.text.mono, color = color, maxLines = 1)
            }
        }
    }
}

/** "Bench note is within a few metres": ghosts too close for GPS to give a direction. */
@Composable
fun CloseByHint(ids: List<String>, ghosts: List<ExploreGhost>, unit: DistanceUnit, onClick: (String) -> Unit) {
    val first = ids.firstNotNullOfOrNull { id -> ghosts.firstOrNull { it.id == id } } ?: return
    val more = ids.size - 1
    Text(
        "“${first.title}”${if (more > 0) " and $more more" else ""} ${if (more > 0) "are" else "is"} within ~${DistanceFormatter.format(first.gpsUncertaintyM, unit)}. Look around.",
        style = MaterialTheme.typography.bodySmall,
        color = GhostPalette.TextPrimary,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(GhostPalette.Background.copy(alpha = 0.65f))
            .clickable { onClick(first.id) }
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .testTag("ar_close_by"),
    )
}

/** "Found “Bench note”": the moment a saved ghost is recognised again. */
@Composable
fun FoundToast(found: FoundEvent?, animate: Boolean, onDismiss: () -> Unit) {
    LaunchedEffect(found) { if (found != null) { delay(4_500); onDismiss() } }
    AnimatedVisibility(
        visible = found != null,
        enter = if (animate) fadeIn(tween(220)) + slideInVertically(tween(320)) { -it / 2 } else fadeIn(tween(0)),
        exit = if (animate) fadeOut(tween(300)) + slideOutVertically(tween(300)) { -it / 2 } else fadeOut(tween(0)),
    ) {
        val f = found ?: return@AnimatedVisibility
        Row(
            Modifier
                .clip(RoundedCornerShape(50))
                .background(GhostPalette.GlowDeep.copy(alpha = 0.94f))
                .border(1.dp, GhostPalette.Accent, RoundedCornerShape(50))
                .clickable(onClick = onDismiss)
                .padding(horizontal = 14.dp, vertical = 8.dp)
                .testTag("ar_found"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(GhostPalette.Accent))
            Column {
                Text("Found “${f.title}”", style = MaterialTheme.typography.labelLarge, color = GhostPalette.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    when (f.method) {
                        LockMethod.REFERENCE_IMAGE -> "Recognised from its saved surface"
                        LockMethod.SPATIAL_MAP -> "Recognised from the saved room map"
                        LockMethod.PLACED_THIS_SESSION -> "Placed here"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = GhostPalette.TextSecondary,
                )
            }
        }
    }
}

/** AR settings: what the camera view shows, which types, camera options and tracking. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ArSettingsSheet(
    settings: AppSettings,
    controls: ArCameraControls,
    capabilities: ArCameraCapabilities,
    compassAvailable: Boolean,
    heading: DeviceHeading?,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
    onTypeShown: (GhostObjectType, Boolean) -> Unit,
    onShowAllTypes: () -> Unit,
    onToggleFocus: () -> Unit,
    onRestartTracking: () -> Unit,
    onDismiss: () -> Unit,
    /** Phase 10: what the AR engine is doing now (frame rate, depth, occlusion). */
    frame: com.ghostnotes.shared.domain.spatial.ar.ArFrameInfo? = null,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).navigationBarsPadding().padding(bottom = 16.dp).testTag("ar_settings"),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text("AR view", style = MaterialTheme.typography.titleMedium)
            ToggleRow("Floating labels", "Titles and distances over the ghosts in view", settings.arShowLabels) { v -> onUpdate { it.copy(arShowLabels = v) } }
            ToggleRow("Radar", "Nearby ghosts around you, ahead at the top", settings.arShowRadar) { v -> onUpdate { it.copy(arShowRadar = v) } }
            ToggleRow(
                "Direction hints",
                "For ghosts whose exact spot is not known yet: a marker in their direction from GPS and the compass. Always approximate.",
                settings.arShowApproximate,
            ) { v -> onUpdate { it.copy(arShowApproximate = v) } }
            ToggleRow(
                "Animations",
                if (settings.reduceMotion) "Off while “Reduce motion” is on in Settings" else "Gentle hover, entrances and moving waveforms",
                settings.arAnimations,
            ) { v -> onUpdate { it.copy(arAnimations = v) } }
            ToggleRow("Hide behind real objects", OCCLUSION_HELP, settings.arOcclusion) { v -> onUpdate { it.copy(arOcclusion = v) } }
            ToggleRow("Show detected surfaces", "A faint grid on the floors, tables and walls AR has found", settings.arShowPlanes) { v -> onUpdate { it.copy(arShowPlanes = v) } }
            ToggleRow("Show tracking points", "The points AR is following. Few points means tracking is weak here", settings.arShowFeaturePoints) { v -> onUpdate { it.copy(arShowFeaturePoints = v) } }

            Spacer(Modifier.height(6.dp))
            Text("Show these kinds", style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (t in GhostObjectType.entries.filter { it != GhostObjectType.UNKNOWN }) {
                    val shown = t !in settings.arHiddenTypes
                    FilterChip(
                        selected = shown,
                        onClick = { onTypeShown(t, !shown) },
                        label = { Text(Presentation.typeLabel(t)) },
                        leadingIcon = { Icon(if (shown) GhostIcons.Check else Presentation.typeIcon(t), contentDescription = null, modifier = Modifier.size(16.dp)) },
                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = GhostPalette.GlowDeep),
                        modifier = Modifier.testTag("ar_type_${t.storageKey}"),
                    )
                }
            }
            if (settings.arHiddenTypes.isNotEmpty()) SecondaryButton("Show all kinds", onShowAllTypes)

            Spacer(Modifier.height(6.dp))
            Text("Camera and tracking", style = MaterialTheme.typography.titleSmall)
            if (capabilities.focusControl) {
                ToggleRow("Autofocus", "Off keeps the focus fixed, which can track better on some phones", controls.autoFocus) { onToggleFocus() }
            }
            Text(
                when {
                    !compassAvailable -> "This device has no compass, so directions to ghosts that are not found yet cannot be shown."
                    heading == null -> "Compass: waiting for a reading…"
                    else -> "Compass: ±${heading.accuracyDeg.roundToInt()}°. If directions look wrong, move the phone in a figure of eight to calibrate it."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (frame != null) Text(arStatusLine(frame, settings.arOcclusion), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SecondaryButton("Restart tracking", onRestartTracking, Modifier.fillMaxWidth())
            Text(
                "Starts motion tracking again from scratch. Use it if ghosts drift or the view seems off. Every ghost is then looked for again.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** A round, translucent camera-control button. */
@Composable
fun CameraControlButton(icon: androidx.compose.ui.graphics.vector.ImageVector, description: String, active: Boolean = false, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = if (active) GhostPalette.GlowDeep.copy(alpha = 0.9f) else Color.Black.copy(alpha = 0.45f),
        border = if (active) BorderStroke(1.dp, GhostPalette.Accent) else null,
        modifier = Modifier.size(42.dp).semantics { contentDescription = description },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = if (active) GhostPalette.Accent else Color.White, modifier = Modifier.size(20.dp))
        }
    }
}

/** Phase 10: what occlusion does, and where it works. */
internal const val OCCLUSION_HELP = "Parts of a ghost behind a real wall, chair or person are hidden, on devices that measure depth (people only on iPhone and iPad)"

/** Phase 10: frame rate, depth and occlusion in one line (also what the device checklist in docs/QA.md reads). */
internal fun arStatusLine(f: com.ghostnotes.shared.domain.spatial.ar.ArFrameInfo, occlusionOn: Boolean): String {
    val fps = "${f.framesPerSecond.roundToInt()} fps"
    val depth = when {
        f.depthActive -> "depth on"
        f.depthSupported -> "depth available"
        else -> "no depth on this device"
    }
    val occlusion = when {
        !occlusionOn -> "hiding behind real objects is off"
        f.occlusionActive -> "hiding behind real objects"
        f.depthActive -> "hiding behind real objects once depth is ready (move the phone a little)"
        else -> "cannot hide ghosts behind real objects here"
    }
    return "Now: $fps · $depth · $occlusion"
}
