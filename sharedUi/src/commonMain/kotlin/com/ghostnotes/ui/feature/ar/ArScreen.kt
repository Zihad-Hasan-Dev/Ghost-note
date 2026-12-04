package com.ghostnotes.ui.feature.ar

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.model.Model3D
import com.ghostnotes.shared.domain.settings.DistanceFormatter
import com.ghostnotes.shared.domain.settings.DistanceUnit
import com.ghostnotes.shared.domain.spatial.MountStyle
import com.ghostnotes.shared.domain.spatial.PlacementResolution
import com.ghostnotes.shared.domain.spatial.SurfaceKind
import com.ghostnotes.shared.domain.spatial.TrackingQuality
import com.ghostnotes.shared.domain.spatial.ar.ArFrameInfo
import com.ghostnotes.shared.domain.spatial.ar.ArSessionStatus
import com.ghostnotes.shared.domain.spatial.ar.HiddenReason
import com.ghostnotes.shared.domain.spatial.ar.LiveStatus
import com.ghostnotes.shared.domain.spatial.ar.Presence
import com.ghostnotes.shared.domain.model.Audio
import com.ghostnotes.shared.platform.PlayerStatus
import com.ghostnotes.shared.domain.spatial.ar.LockMethod
import com.ghostnotes.shared.domain.spatial.ar.TrackingFailure
import com.ghostnotes.shared.platform.PermissionStatus
import com.ghostnotes.ui.common.Presentation
import com.ghostnotes.ui.designsystem.GhostIcons
import com.ghostnotes.ui.designsystem.GhostTextButton
import com.ghostnotes.ui.designsystem.GhostTheme
import com.ghostnotes.ui.designsystem.PrimaryButton
import com.ghostnotes.ui.designsystem.SecondaryButton
import com.ghostnotes.ui.designsystem.SegmentedChoice
import com.ghostnotes.ui.designsystem.StatusPill
import com.ghostnotes.ui.designsystem.Tone
import com.ghostnotes.ui.media.rememberAssetImage
import com.ghostnotes.ui.render.GhostThumbnail
import com.ghostnotes.ui.render.GhostObjectView
import com.ghostnotes.ui.common.GhostRadar
import com.ghostnotes.ui.designsystem.GhostPalette
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The AR camera: place ghosts on real surfaces, move/rotate/resize them, and find saved ones again.
 * Camera-first: the camera fills the screen and every control floats over it.
 */
@Composable
fun ArScreen(
    placeObjectId: String,
    focusObjectId: String,
    onBack: () -> Unit,
    onEdit: (GhostObject) -> Unit,
    onOpenDetails: (GhostId) -> Unit,
    vm: ArViewModel = koinViewModel(key = "ar:$placeObjectId:$focusObjectId") { parametersOf(placeObjectId, focusObjectId) },
) {
    val status by vm.status.collectAsStateWithLifecycle()
    val frame by vm.frame.collectAsStateWithLifecycle()
    val camera by vm.cameraPermission.collectAsStateWithLifecycle()
    val locationPermission by vm.locationPermission.collectAsStateWithLifecycle()
    val mode by vm.mode.collectAsStateWithLifecycle()
    val preview by vm.preview.collectAsStateWithLifecycle()
    val selectedId by vm.selected.collectAsStateWithLifecycle()
    val adjusting by vm.adjusting.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val nearby by vm.nearby.collectAsStateWithLifecycle()
    val requests by vm.textureRequests.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val prefs by vm.prefs.collectAsStateWithLifecycle()
    val objects by vm.activeObjects.collectAsStateWithLifecycle()
    val placingReady by vm.placingReady.collectAsStateWithLifecycle()
    val ghosts by vm.exploreGhosts.collectAsStateWithLifecycle()
    val heading by vm.heading.collectAsStateWithLifecycle()
    val found by vm.found.collectAsStateWithLifecycle()
    val controls by vm.controls.collectAsStateWithLifecycle()
    val capabilities by vm.cameraCapabilities.collectAsStateWithLifecycle()
    val player by vm.playerState.collectAsStateWithLifecycle()
    val playingObject by vm.playingObject.collectAsStateWithLifecycle()
    val install = rememberArInstallAction(vm.engine)

    var picking by remember { mutableStateOf(false) }
    var assistFor by remember { mutableStateOf<String?>(null) }
    var hintFor by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var trayOpen by remember { mutableStateOf(false) }
    // The free band of the camera view, between the top controls and the bottom panel (px).
    var safeTop by remember { mutableStateOf(0f) }
    var safeBottom by remember { mutableStateOf(Float.MAX_VALUE) }
    val hits = remember { OverlayHits() }
    var gestureOrigin by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    // Phase 10: the camera, tracking and GPU are the biggest battery cost; after a few minutes without a touch the
    // AR view pauses itself (the session and its anchors are kept for two minutes, so resuming is instant).
    val idleClock = remember { kotlin.time.TimeSource.Monotonic }
    var lastTouch by remember { mutableStateOf(idleClock.markNow()) }
    var idlePaused by remember { mutableStateOf(false) }
    val placingNow = mode is ArMode.Placing
    LaunchedEffect(placingNow, idlePaused) {
        if (idlePaused) return@LaunchedEffect
        lastTouch = idleClock.markNow()
        while (true) {
            kotlinx.coroutines.delay(10_000)
            val idleMs = lastTouch.elapsedNow().inWholeMilliseconds
            if (com.ghostnotes.shared.domain.spatial.ar.ArIdlePolicy.shouldPause(0L, idleMs, placingNow)) { idlePaused = true; break }
        }
    }

    LaunchedEffect(Unit) {
        if (camera == PermissionStatus.NOT_DETERMINED) vm.requestCamera()
    }
    val haptics = com.ghostnotes.ui.designsystem.rememberGhostHaptics()
    LaunchedEffect(message) {
        // Phase 10: a confirmation (placed, saved, found) and a refusal feel different.
        message?.let { if (it.isError) haptics.reject() else haptics.success() }
        if (message != null && message?.isError == false) { kotlinx.coroutines.delay(5_000); vm.clearMessage() }
    }
    LaunchedEffect(selectedId) { if (selectedId != null) haptics.pickUp() }

    // Only a ghost the session knows exactly can be selected; if it is lost (new session, tracking), the panel closes.
    val selected = nearby.firstOrNull { it.placement.id == selectedId && it.status is LiveStatus.Locked && it.visible }
    val running = status is ArSessionStatus.Running
    val overlay = rememberExploreOverlay(vm.engine, ghosts, heading, prefs)
    val animate = prefs.animate

    Box(
        Modifier.fillMaxSize().background(Color.Black).testTag("ar_screen")
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) { awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial); lastTouch = idleClock.markNow() }
                }
            },
    ) {
        if (camera.isGranted && idlePaused) {
            // Leaving the viewport out of the composition pauses the AR session (see ArViewport).
            Box(Modifier.align(Alignment.Center).padding(24.dp).widthIn(max = 420.dp)) {
                GatePanel(
                    "AR paused to save battery",
                    "Nothing was touched for a few minutes, so the camera and tracking stopped. Your ghosts stay where they are.",
                    "Resume AR",
                ) { idlePaused = false }
            }
        } else if (camera.isGranted) {
            ArViewport(vm.engine, Modifier.fillMaxSize())
            GestureLayer(
                Modifier.fillMaxSize().onSizeChanged { vm.onViewportSize(it.width, it.height) }
                    .onGloballyPositioned { gestureOrigin = it.boundsInRoot().topLeft }.testTag("ar_gestures"),
                // A tap on a floating label or indicator opens it; anywhere else it picks or places in the room.
                onTap = { x, y -> hits.at(x + gestureOrigin.x, y + gestureOrigin.y)?.invoke() ?: vm.onTap(x, y) },
                onStart = vm::onGestureStart,
                onTransform = vm::onGesture,
                onEnd = { vm.onGestureEnd() },
            )
            // Floating labels, edge arrows and direction markers (not while choosing a spot).
            if (running && mode !is ArMode.Placing) {
                ExploreOverlayLayer(
                    overlay, ghosts, prefs, settings.distanceUnit,
                    onSelect = { vm.select(it) },
                    onApproximate = { assistFor = it },
                    safeTop = safeTop,
                    safeBottom = safeBottom,
                    hits = hits,
                )
            }
        }
        ArTextureBaker(requests, vm::textureKey, vm::onTextureBaked)

        Column(
            Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp).widthIn(max = 640.dp).fillMaxWidth()
                .onGloballyPositioned { safeTop = it.boundsInParent().bottom },
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            TopBar(
                frame = frame,
                running = running,
                torchSupported = capabilities.torch,
                torchOn = controls.torch,
                onBack = onBack,
                onTorch = vm::toggleTorch,
                onSnapshot = vm::saveSnapshot,
                onSettings = { showSettings = true },
            )
            FoundToast(found, animate, vm::dismissFound)
            if (running && mode !is ArMode.Placing && prefs.showApproximate && overlay.closeBy.isNotEmpty()) {
                CloseByHint(overlay.closeBy, ghosts, settings.distanceUnit) { assistFor = it }
            }
        }

        if (camera.isGranted && mode is ArMode.Placing && preview == null && running) {
            Text(
                "Move your phone slowly to find a surface",
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White,
                modifier = Modifier.align(Alignment.Center).clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.45f)).padding(horizontal = 14.dp, vertical = 8.dp),
            )
        }

        BoxWithConstraints(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .onGloballyPositioned { safeBottom = it.boundsInParent().top }
                .navigationBarsPadding().padding(12.dp),
        ) {
            // Landscape: the radar on the left, the panel on the right, so the middle of the view stays clear.
            val landscape = maxWidth > maxHeight * 1.2f && maxWidth >= 600.dp
            val showRadar = prefs.showRadar && camera.isGranted && running && mode is ArMode.Browse && selected == null
            val radar: @Composable () -> Unit = {
                GhostRadar(
                    overlay.radar, settings.distanceUnit, overlay.headingKnown,
                    size = if (landscape) 128.dp else 104.dp,
                    viewHalfAngleDeg = vm.engine.snapshot()?.camera?.let { (com.ghostnotes.shared.domain.spatial.ar.ExplorationModel.horizontalFovDeg(it) / 2).toFloat() } ?: 30f,
                    onClick = { trayOpen = !trayOpen },
                )
            }
            val panel: @Composable (Modifier) -> Unit = { m ->
                Column(m, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    (busy ?: message?.text)?.let { text ->
                        HudPanel {
                            Text(
                                text,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (busy == null && message?.isError == true) GhostTheme.colors.danger else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.testTag("ar_message"),
                            )
                        }
                    }
                    val kind = when {
                        !camera.isGranted || status is ArSessionStatus.NeedsInstall || status is ArSessionStatus.Unsupported ||
                            status is ArSessionStatus.Failed || status is ArSessionStatus.NotStarted || status is ArSessionStatus.Starting -> PanelKind.GATE
                        mode is ArMode.Placing -> PanelKind.PLACING
                        selected != null -> PanelKind.SELECTED
                        else -> PanelKind.BROWSE
                    }
                    AnimatedContent(
                        targetState = kind,
                        transitionSpec = { panelTransition(animate) },
                        label = "ar_panel",
                    ) { k ->
                        when (k) {
                            PanelKind.GATE -> when {
                                !camera.isGranted -> GatePanel(
                                    "The camera is needed for AR",
                                    "Ghost Notes shows your ghosts over the live camera image. Nothing is recorded or uploaded.",
                                    if (camera == PermissionStatus.DENIED_PERMANENTLY) "Open system settings" else "Allow camera",
                                ) { if (camera == PermissionStatus.DENIED_PERMANENTLY) vm.openSettings() else vm.requestCamera() }
                                status is ArSessionStatus.NeedsInstall -> GatePanel("Google Play Services for AR", (status as ArSessionStatus.NeedsInstall).message, "Install or update", install)
                                status is ArSessionStatus.Unsupported -> GatePanel(
                                    "AR is not available on this device",
                                    (status as ArSessionStatus.Unsupported).reason + " Your ghosts still work in Explore and on the map, located by GPS.",
                                    null, null,
                                )
                                status is ArSessionStatus.Failed -> GatePanel("AR stopped", (status as ArSessionStatus.Failed).reason, "Try again", install)
                                else -> HudPanel { Text("Starting the camera…", style = MaterialTheme.typography.bodyMedium) }
                            }
                            PanelKind.PLACING -> (mode as? ArMode.Placing)?.let { m ->
                                PlacingPanel(
                                    m,
                                    obj = objects.firstOrNull { it.id == m.objectId },
                                    replacing = nearby.firstOrNull { it.obj.id == m.objectId },
                                    preview = preview,
                                    unit = settings.distanceUnit,
                                    busy = busy != null,
                                    ready = placingReady,
                                    onMount = vm::setPlacingMount,
                                    onCancel = vm::cancelPlacing,
                                    onPlace = { vm.confirmPlacement() },
                                )
                            }
                            PanelKind.SELECTED -> selected?.let { sel ->
                                val audio = sel.obj.content as? Audio
                                val mine = playingObject == sel.obj.id
                                SelectedPanel(
                                    g = sel,
                                    adjusting = adjusting,
                                    unit = settings.distanceUnit,
                                    busy = busy != null,
                                    playing = mine && player.status == PlayerStatus.PLAYING,
                                    progress = if (audio != null && mine && com.ghostnotes.shared.domain.creative.AudioPrograms.totalMs(audio) > 0) (player.positionMs.toFloat() / com.ghostnotes.shared.domain.creative.AudioPrograms.totalMs(audio)).coerceIn(0f, 1f) else -1f,
                                    animate = animate,
                                    onPlay = { vm.togglePlay(sel.obj) },
                                    onClose = { vm.select(null) },
                                    onAdjust = vm::setAdjusting,
                                    onNudge = vm::nudge,
                                    onLock = vm::toggleLocked,
                                    onHide = vm::hideSelected,
                                    onEdit = { onEdit(sel.obj) },
                                    onDetails = { onOpenDetails(sel.obj.id) },
                                    onRemember = vm::rememberSpot,
                                    editingHint = hintFor == sel.placement.id,
                                    onHint = { hintFor = sel.placement.id },
                                    onHintDone = { text -> if (text != null) vm.setHint(sel.placement.id, text); hintFor = null },
                                    onRemove = vm::removeFromSpot,
                                    onDelete = { confirmDelete = true },
                                )
                            }
                            PanelKind.BROWSE -> BrowsePanel(
                                nearby = nearby,
                                focusObjectId = vm.focusObjectId,
                                unit = settings.distanceUnit,
                                expanded = trayOpen,
                                onToggle = { trayOpen = !trayOpen },
                                locationGranted = locationPermission.isGranted,
                                onLocation = vm::requestLocation,
                                onPlace = { picking = true },
                                onSelect = { vm.select(it) },
                                onHelp = { assistFor = it },
                                onShow = vm::show,
                                onSettings = { showSettings = true },
                            )
                        }
                    }
                }
            }
            if (landscape) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                    if (showRadar) radar()
                    Spacer(Modifier.weight(1f))
                    panel(Modifier.width(420.dp))
                }
            } else {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (showRadar) radar()
                    panel(Modifier.fillMaxWidth().widthIn(max = 640.dp).align(Alignment.CenterHorizontally))
                }
            }
        }
    }

    if (showSettings) {
        ArSettingsSheet(
            settings = settings,
            controls = controls,
            capabilities = capabilities,
            compassAvailable = vm.compassAvailable,
            heading = heading,
            onUpdate = { t -> vm.toggleSetting(t) },
            onTypeShown = vm::setTypeShown,
            onShowAllTypes = vm::showAllTypes,
            onToggleFocus = vm::toggleAutoFocus,
            onRestartTracking = { showSettings = false; vm.restartTracking() },
            onDismiss = { showSettings = false },
            frame = frame,
        )
    }

    if (picking) {
        ModalBottomSheet(onDismissRequest = { picking = false }, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Text("Place a ghost", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 20.dp))
            Text("Choose something from your library to put here.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
            if (objects.isEmpty()) {
                Text("Your library is empty. Create a ghost first.", modifier = Modifier.padding(20.dp))
            }
            LazyColumn(Modifier.heightIn(max = 460.dp)) {
                items(objects, key = { it.id.value }) { obj ->
                    Row(
                        Modifier.fillMaxWidth().clickable { picking = false; vm.startPlacing(obj.id) }.padding(horizontal = 20.dp, vertical = 8.dp).testTag("ar_pick_${obj.id.value}"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        GhostThumbnail(obj, 44.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(obj.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(Presentation.typeLabel(obj.type), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            Spacer(Modifier.navigationBarsPadding().padding(bottom = 12.dp))
        }
    }

    assistFor?.let { pid ->
        val g = nearby.firstOrNull { it.placement.id == pid }
        if (g == null) { assistFor = null } else AssistDialog(
            g = g,
            unit = settings.distanceUnit,
            onDismiss = { assistFor = null },
            onPlaceAgain = { assistFor = null; vm.startPlacing(g.obj.id, replacing = true) },
        )
    }

    if (confirmDelete && selected != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete permanently?") },
            text = { Text("This deletes “${selected.obj.title}”, its location and its files from this device. It cannot be undone. To only take it off this spot, use “Remove from spot”.") },
            confirmButton = { GhostTextButton("Delete", { confirmDelete = false; vm.deleteSelected() }, color = GhostTheme.colors.danger) },
            dismissButton = { GhostTextButton("Cancel", { confirmDelete = false }) },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    }
}

private enum class PanelKind { GATE, PLACING, SELECTED, BROWSE }

/** Panels cross-fade; a newly opened ghost rises and grows out of the bottom, like opening a card. */
private fun androidx.compose.animation.AnimatedContentTransitionScope<PanelKind>.panelTransition(animate: Boolean): ContentTransform {
    if (!animate) return fadeIn(tween(0)) togetherWith fadeOut(tween(0))
    val enter = if (targetState == PanelKind.SELECTED) {
        fadeIn(tween(220)) + scaleIn(tween(260), initialScale = 0.94f, transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 1f)) + slideInVertically(tween(260)) { it / 6 }
    } else fadeIn(tween(200))
    return enter togetherWith fadeOut(tween(120))
}

// ───────────── Gestures ─────────────

/** Tap, one-finger drag and two-finger twist/pinch, with explicit start and end. */
@Composable
private fun GestureLayer(
    modifier: Modifier,
    onTap: (Float, Float) -> Unit,
    onStart: () -> Boolean,
    onTransform: (Float, Float, Float, Float, Int) -> Unit,
    onEnd: () -> Unit,
) {
    Box(
        modifier.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                var started = false
                var active = false
                var travel = 0f
                var maxPointers = 1
                while (true) {
                    val event = awaitPointerEvent()
                    val pressed = event.changes.filter { it.pressed }
                    if (pressed.isEmpty()) break
                    maxPointers = maxOf(maxPointers, pressed.size)
                    val pan = event.calculatePan()
                    val zoom = event.calculateZoom()
                    val rotation = event.calculateRotation()
                    travel += abs(pan.x) + abs(pan.y) + abs(zoom - 1f) * 200f + abs(rotation) * 4f
                    if (!started && travel > viewConfiguration.touchSlop) {
                        started = true
                        active = onStart()
                    }
                    if (active) {
                        val c = event.calculateCentroid(useCurrent = true)
                        onTransform(c.x, c.y, zoom, rotation, pressed.size)
                        event.changes.forEach { if (it.positionChanged()) it.consume() }
                    }
                }
                if (active) onEnd() else if (!started && maxPointers == 1) onTap(down.position.x, down.position.y)
            }
        },
    )
}

// ───────────── Panels ─────────────

@Composable
private fun HudPanel(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.9f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }
}

@Composable
private fun GatePanel(title: String, text: String, action: String?, onAction: (() -> Unit)?) {
    HudPanel {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (action != null && onAction != null) PrimaryButton(action, onAction, Modifier.fillMaxWidth())
    }
}

@Composable
private fun TopBar(
    frame: ArFrameInfo,
    running: Boolean,
    torchSupported: Boolean,
    torchOn: Boolean,
    onBack: () -> Unit,
    onTorch: () -> Unit,
    onSnapshot: () -> Unit,
    onSettings: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        RoundIcon(GhostIcons.Back, "Back", onBack)
        Box(Modifier.weight(1f)) {
            if (running) {
                val (label, tone) = trackingLabel(frame)
                StatusPill(label, tone, Modifier.testTag("ar_tracking"))
            }
        }
        if (running && torchSupported) CameraControlButton(GhostIcons.Flash, if (torchOn) "Turn the torch off" else "Turn the torch on", active = torchOn, onClick = onTorch)
        if (running) CameraControlButton(GhostIcons.Shutter, "Save a snapshot of this view", onClick = onSnapshot)
        CameraControlButton(GhostIcons.Settings, "AR settings", onClick = onSettings)
    }
    if (running && frame.tracking == TrackingQuality.NORMAL) {
        Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Chip("${frame.horizontalPlanes} flat · ${frame.verticalPlanes} upright surfaces")
            if (frame.depthActive) Chip("Depth")
            if (frame.light.valid) Chip("Light ${(frame.light.ambientIntensity * 100).roundToInt().coerceIn(0, 150)}%")
        }
    }
}

@Composable
private fun RoundIcon(icon: ImageVector, description: String, onClick: () -> Unit, active: Boolean = false) {
    IconButton(
        onClick = onClick,
        modifier = Modifier.size(42.dp).clip(RoundedCornerShape(50)).background(if (active) GhostTheme.colors.glowDeep.copy(alpha = 0.85f) else Color.Black.copy(alpha = 0.45f)),
    ) {
        Icon(icon, contentDescription = description, tint = if (active) MaterialTheme.colorScheme.primary else Color.White, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun Chip(text: String) {
    Text(
        text,
        style = GhostTheme.text.mono,
        color = Color.White,
        modifier = Modifier.clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.45f)).padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

private fun trackingLabel(f: ArFrameInfo): Pair<String, Tone> = when (f.tracking) {
    TrackingQuality.NORMAL -> "Tracking well" to Tone.POSITIVE
    TrackingQuality.LIMITED -> when (f.failure) {
        TrackingFailure.INSUFFICIENT_LIGHT -> "Too dark: turn on a light" to Tone.WARNING
        TrackingFailure.EXCESSIVE_MOTION -> "Moving too fast: slow down" to Tone.WARNING
        TrackingFailure.INSUFFICIENT_FEATURES -> "Too little detail: aim at textured surfaces" to Tone.WARNING
        TrackingFailure.RELOCALIZING -> "Recognising this room…" to Tone.INFO
        TrackingFailure.CAMERA_UNAVAILABLE -> "Camera unavailable" to Tone.NEGATIVE
        TrackingFailure.BAD_STATE -> "Tracking problem: try again" to Tone.NEGATIVE
        else -> "Starting: move your phone slowly" to Tone.INFO
    }
    TrackingQuality.NONE -> "Not tracking" to Tone.NEGATIVE
}

private fun surfaceLabel(s: SurfaceKind) = when (s) {
    SurfaceKind.HORIZONTAL_UPWARD -> "Floor or table"
    SurfaceKind.HORIZONTAL_DOWNWARD -> "Ceiling"
    SurfaceKind.VERTICAL -> "Wall"
    SurfaceKind.FREE_SPACE -> "In the air"
    SurfaceKind.UNKNOWN -> "Surface"
}

@Composable
private fun PlacingPanel(
    mode: ArMode.Placing,
    obj: GhostObject?,
    replacing: NearbyGhost?,
    preview: com.ghostnotes.shared.domain.spatial.ar.ArHit?,
    unit: DistanceUnit,
    busy: Boolean,
    ready: Boolean,
    onMount: (MountStyle) -> Unit,
    onCancel: () -> Unit,
    onPlace: () -> Unit,
) {
    HudPanel(Modifier.testTag("ar_placing")) {
        Text(if (mode.replacing) "Put “${obj?.title ?: "ghost"}” back" else "Placing “${obj?.title ?: "ghost"}”", style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            if (!ready) "Preparing the ghost…"
            else if (preview == null) "Aim at a floor, table or wall. Planes appear as a faint grid."
            else "${surfaceLabel(preview.surface)} · ${DistanceFormatter.format(preview.distanceM.toDouble(), unit)} away. Tap the spot, or press Place here.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (mode.replacing && replacing != null) HintBlock(replacing)
        if (preview?.surface == SurfaceKind.HORIZONTAL_UPWARD && obj != null && obj.content !is Model3D) {
            SegmentedChoice(listOf(MountStyle.UPRIGHT, MountStyle.FLUSH), mode.mount ?: MountStyle.UPRIGHT, { if (it == MountStyle.UPRIGHT) "Stand up" else "Lie flat" }, onMount)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton("Cancel", onCancel, Modifier.weight(1f))
            PrimaryButton("Place here", onPlace, Modifier.weight(1f).testTag("ar_place"), enabled = preview != null && ready && !busy, loading = busy)
        }
    }
}

@Composable
private fun HintBlock(g: NearbyGhost) {
    val reloc = g.placement.relocalization
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        val photo = rememberAssetImage(reloc.hintPhotoAssetId, 480)
        if (photo != null) Image(photo, "How the spot looked when it was placed", Modifier.size(96.dp).clip(MaterialTheme.shapes.medium), contentScale = ContentScale.Crop)
        Text(
            reloc.userHint?.let { "Your hint: $it" } ?: if (photo != null) "This is how the spot looked when you placed it." else "No hint was saved for this ghost.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SelectedPanel(
    g: NearbyGhost,
    adjusting: Boolean,
    unit: DistanceUnit,
    busy: Boolean,
    playing: Boolean,
    progress: Float,
    animate: Boolean,
    onPlay: () -> Unit,
    onClose: () -> Unit,
    onAdjust: (Boolean) -> Unit,
    onNudge: (ArViewModel.Nudge) -> Unit,
    onLock: () -> Unit,
    onHide: () -> Unit,
    onEdit: () -> Unit,
    onDetails: () -> Unit,
    onRemember: () -> Unit,
    editingHint: Boolean,
    onHint: () -> Unit,
    onHintDone: (String?) -> Unit,
    onRemove: () -> Unit,
    onDelete: () -> Unit,
) {
    HudPanel(Modifier.testTag("ar_selected")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            GhostThumbnail(g.obj, 40.dp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(g.obj.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(statusText(g.status), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = onClose) { Icon(GhostIcons.Close, contentDescription = "Close") }
        }
        if (!adjusting && !editingHint) GhostPreview(g, playing, progress, onPlay)
        val p = g.placement
        Text(
            listOfNotNull(
                surfaceLabel(p.surface),
                (g.status as? LiveStatus.Locked)?.lock?.confidence?.let { "${(it.score * 100).roundToInt()}% sure" },
                "${p.relocalization.references.size} saved reference${if (p.relocalization.references.size == 1) "" else "s"}",
                if (p.locked) "Locked" else null,
                g.distanceM?.let { "GPS ±${DistanceFormatter.format(p.geo.horizontalAccuracyM, unit)}" },
            ).joinToString(" · "),
            style = GhostTheme.text.mono,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (editingHint) {
            // Inline, so the camera view stays visible while writing the hint.
            var text by remember(p.id) { mutableStateOf(p.relocalization.userHint.orEmpty()) }
            Text("A hint for later: if this ghost cannot be found automatically, it helps you put it back (“left of the blue door”).", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(text, { text = it.take(200) }, modifier = Modifier.fillMaxWidth().testTag("ar_hint_field"), placeholder = { Text("Where exactly is it?") })
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryButton("Cancel", { onHintDone(null) }, Modifier.weight(1f))
                PrimaryButton("Save hint", { onHintDone(text) }, Modifier.weight(1f))
            }
        } else if (adjusting) {
            Text(if (p.locked) "Unlock to adjust." else "Drag with one finger to move it. Twist or pinch with two to rotate or resize.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                NudgeButton("⟲ Turn", "Turn left") { onNudge(ArViewModel.Nudge.ROTATE_LEFT) }
                NudgeButton("Turn ⟳", "Turn right") { onNudge(ArViewModel.Nudge.ROTATE_RIGHT) }
                NudgeButton("Smaller", "Make smaller") { onNudge(ArViewModel.Nudge.SMALLER) }
                NudgeButton("Bigger", "Make bigger") { onNudge(ArViewModel.Nudge.BIGGER) }
                NudgeButton("Raise", "Raise") { onNudge(ArViewModel.Nudge.RAISE) }
                NudgeButton("Lower", "Lower") { onNudge(ArViewModel.Nudge.LOWER) }
                NudgeButton("Closer", "Bring closer") { onNudge(ArViewModel.Nudge.CLOSER) }
                NudgeButton("Farther", "Push farther") { onNudge(ArViewModel.Nudge.FARTHER) }
                NudgeButton("Face me", "Turn to face me") { onNudge(ArViewModel.Nudge.FACE_ME) }
                if (p.surface == SurfaceKind.HORIZONTAL_UPWARD && g.obj.content !is Model3D) {
                    NudgeButton(if (p.localTransform?.mount == MountStyle.FLUSH) "Stand up" else "Lie flat", "Stand up or lie flat") { onNudge(ArViewModel.Nudge.TOGGLE_FLAT) }
                }
            }
            PrimaryButton("Done", { onAdjust(false) }, Modifier.fillMaxWidth())
        } else {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ActionChip(GhostIcons.Move, "Adjust", enabled = !busy && !p.locked) { onAdjust(true) }
                ActionChip(GhostIcons.Lock, if (p.locked) "Unlock" else "Lock", enabled = !busy, onClick = onLock)
                ActionChip(GhostIcons.EyeOff, "Hide", enabled = !busy, onClick = onHide)
                ActionChip(GhostIcons.Edit, "Edit", enabled = !busy, onClick = onEdit)
                ActionChip(GhostIcons.Info, "Details", enabled = !busy, onClick = onDetails)
                ActionChip(GhostIcons.Camera, "Remember this spot", enabled = !busy, onClick = onRemember)
                ActionChip(GhostIcons.Text, "Hint", enabled = !busy, onClick = onHint)
                ActionChip(GhostIcons.Location, "Remove from spot", enabled = !busy, onClick = onRemove)
                ActionChip(GhostIcons.Trash, "Delete", enabled = !busy, danger = true, onClick = onDelete)
            }
        }
    }
}

@Composable
private fun NudgeButton(label: String, description: String, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, shape = MaterialTheme.shapes.medium, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline), modifier = Modifier.testTag("ar_nudge_$description")) {
        Text(label, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun ActionChip(icon: ImageVector, label: String, enabled: Boolean = true, danger: Boolean = false, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, enabled = enabled, shape = MaterialTheme.shapes.medium, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp), tint = if (danger) GhostTheme.colors.danger else MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(6.dp))
        Text(label, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.labelLarge)
    }
}

private fun statusText(s: LiveStatus): String = when (s) {
    is LiveStatus.Locked -> when (s.lock.method) {
        LockMethod.PLACED_THIS_SESSION -> "Placed in this session"
        LockMethod.REFERENCE_IMAGE -> "Found again from its saved surface"
        LockMethod.SPATIAL_MAP -> "Found again from the saved room map"
    } + if (s.tracking != TrackingQuality.NORMAL) " · tracking paused" else ""
    is LiveStatus.Searching -> if (s.needsHelp) "Not found yet. You can put it back by hand." else "Looking for its saved surface…"
    is LiveStatus.NeedsHelp -> when (s.reason) {
        PlacementResolution.NeedsUserAssist.Reason.SESSION_EXPIRED -> "Its exact spot was only known in an earlier session"
        PlacementResolution.NeedsUserAssist.Reason.MISSING_REFERENCE_DATA -> "Its saved surface image is missing"
        PlacementResolution.NeedsUserAssist.Reason.RELOCALIZATION_FAILED -> "Its saved surface was not recognised"
        PlacementResolution.NeedsUserAssist.Reason.TRACKING_LIMITED -> "Tracking was lost. Move slowly to recover"
    }
    LiveStatus.GeoOnly -> "Located by GPS only. Not placed in AR yet"
}

private fun statusTone(g: NearbyGhost): Pair<String, Tone> = when (g.presence) {
    Presence.EXACT -> "Here" to Tone.POSITIVE
    // Locked, but tracking is not reliable this moment.
    Presence.APPROXIMATE -> (if (g.status is LiveStatus.Locked) "Tracking paused" else "Searching") to Tone.INFO
    Presence.NEEDS_HELP -> "Needs help" to Tone.WARNING
    Presence.NOT_PLACED -> "GPS only" to Tone.NEUTRAL
}

private fun needsHelp(s: LiveStatus) = s is LiveStatus.NeedsHelp || (s is LiveStatus.Searching && s.needsHelp)

@Composable
private fun BrowsePanel(
    nearby: List<NearbyGhost>,
    focusObjectId: String,
    unit: DistanceUnit,
    expanded: Boolean,
    onToggle: () -> Unit,
    locationGranted: Boolean,
    onLocation: () -> Unit,
    onPlace: () -> Unit,
    onSelect: (String) -> Unit,
    onHelp: (String) -> Unit,
    onShow: (String) -> Unit,
    onSettings: () -> Unit,
) {
    HudPanel(Modifier.testTag("ar_browse")) {
        val visible = nearby.filter { it.visible }
        val here = visible.count { it.presence == Presence.EXACT }
        val searching = visible.count { it.presence == Presence.APPROXIMATE }
        val help = visible.count { it.presence == Presence.NEEDS_HELP }
        val gpsOnly = visible.count { it.presence == Presence.NOT_PLACED }
        val hidden = nearby.count { it.hidden == HiddenReason.HIDDEN_HERE }
        val filtered = nearby.count { it.hidden == HiddenReason.TYPE_FILTERED }
        // Placement status at a glance; tapping it opens the list.
        Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).clickable(onClick = onToggle).testTag("ar_tray_toggle"), verticalAlignment = Alignment.CenterVertically) {
            FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                StatusPill("$here here", Tone.POSITIVE)
                if (searching > 0) StatusPill("$searching searching", Tone.INFO)
                if (help > 0) StatusPill("$help need help", Tone.WARNING)
                if (gpsOnly > 0) StatusPill("$gpsOnly not placed", Tone.NEUTRAL)
                if (hidden > 0) StatusPill("$hidden hidden", Tone.NEUTRAL)
                if (filtered > 0) StatusPill("$filtered filtered", Tone.NEUTRAL)
            }
            Icon(if (expanded) GhostIcons.ChevronDown else GhostIcons.ChevronUp, contentDescription = if (expanded) "Hide the nearby list" else "Show the nearby list", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!locationGranted) {
            Text("Turn on location so saved ghosts near you can be found.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SecondaryButton("Allow location", onLocation, Modifier.fillMaxWidth())
        }
        val list = nearby.filter { it.hidden != HiddenReason.TYPE_FILTERED }.sortedByDescending { it.obj.id.value == focusObjectId }
        if (!expanded) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryButton(if (list.isEmpty()) "Nearby" else "Nearby (${list.size})", onToggle, Modifier.weight(1f))
                PrimaryButton("Place a ghost here", onPlace, Modifier.weight(1.4f).testTag("ar_open_picker"))
            }
            return@HudPanel
        }
        if (filtered > 0) {
            Text(
                "$filtered nearby ${if (filtered == 1) "ghost is" else "ghosts are"} of a kind turned off in AR settings.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.clickable(onClick = onSettings),
            )
        }
        if (list.isNotEmpty()) {
            Column(Modifier.heightIn(max = 190.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                list.forEach { g ->
                    val (label, tone) = if (g.placement.hiddenInAr) "Hidden" to Tone.NEUTRAL else statusTone(g)
                    Row(
                        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
                            .background(if (g.obj.id.value == focusObjectId) GhostTheme.colors.glowDeep.copy(alpha = 0.5f) else Color.Transparent)
                            .clickable { if (g.presence == Presence.EXACT && g.visible) onSelect(g.placement.id) }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(g.obj.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                listOfNotNull(
                                    g.distanceM?.let { DistanceFormatter.format(it, unit) },
                                    // A direction means nothing when GPS says it is right here.
                                    g.bearingDeg?.takeIf { (g.distanceM ?: 0.0) >= 2.0 }?.let { DistanceFormatter.compassDirection(it) },
                                    if (g.presence != Presence.EXACT) "approximate (GPS)" else null,
                                ).joinToString(" · ").ifEmpty { "Placed here in this session" },
                                style = GhostTheme.text.mono,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        when {
                            g.placement.hiddenInAr -> GhostTextButton("Show", { onShow(g.placement.id) })
                            needsHelp(g.status) || g.status is LiveStatus.GeoOnly -> GhostTextButton(if (g.status is LiveStatus.GeoOnly) "Place" else "Help", { onHelp(g.placement.id) })
                            else -> StatusPill(label, tone)
                        }
                    }
                }
            }
        } else {
            Text("No saved ghosts nearby yet. Place one here.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton("Hide list", onToggle, Modifier.weight(1f))
            PrimaryButton("Place a ghost here", onPlace, Modifier.weight(1.4f).testTag("ar_open_picker"))
        }
    }
}

@Composable
private fun AssistDialog(g: NearbyGhost, unit: DistanceUnit, onDismiss: () -> Unit, onPlaceAgain: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (g.status is LiveStatus.GeoOnly) "Place “${g.obj.title}”" else "Help find “${g.obj.title}”") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    if (g.status is LiveStatus.GeoOnly) "It has a GPS position nearby but has never been placed in AR. GPS is only accurate to a few metres, so put it exactly where you want it."
                    else statusText(g.status) + ". Ghost Notes will not guess its position. If you know where it was, put it back yourself.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                g.distanceM?.let { d ->
                    Text("GPS says about ${DistanceFormatter.format(d, unit)} ${g.bearingDeg?.takeIf { d >= 2.0 }?.let { DistanceFormatter.compassDirection(it) }.orEmpty()} (±${DistanceFormatter.format(g.placement.geo.horizontalAccuracyM, unit)}).", style = GhostTheme.text.mono)
                }
                HintBlock(g)
            }
        },
        confirmButton = { GhostTextButton(if (g.status is LiveStatus.GeoOnly) "Place it here" else "Put it back here", onPlaceAgain) },
        dismissButton = { GhostTextButton(if (g.status is LiveStatus.GeoOnly) "Cancel" else "Keep looking", onDismiss) },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    )
}

/**
 * The opened ghost: its content as it looks in the library, at a readable size, with playback for
 * audio. It opens with the panel's rise-and-grow transition.
 */
@Composable
private fun GhostPreview(g: NearbyGhost, playing: Boolean, progress: Float, onPlay: () -> Unit) {
    val audio = g.obj.content as? Audio
    Column(Modifier.fillMaxWidth().testTag("ar_preview"), verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.fillMaxWidth().heightIn(max = 180.dp).clip(MaterialTheme.shapes.medium).background(GhostPalette.Background.copy(alpha = 0.55f)).padding(10.dp),
            contentAlignment = Alignment.Center,
        ) {
            // The 2D look at 0.8 scale: a 300 pt card becomes 240 dp, readable on any phone.
            Box(Modifier.verticalScroll(rememberScrollState())) { GhostObjectView(g.obj, scale = 0.8f, audioProgress = progress) }
        }
        if (g.obj.description.isNotBlank()) {
            Text(g.obj.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        if (audio != null) {
            PrimaryButton(if (playing) "Pause" else "Play", onPlay, Modifier.fillMaxWidth().testTag("ar_play"))
        }
    }
}
