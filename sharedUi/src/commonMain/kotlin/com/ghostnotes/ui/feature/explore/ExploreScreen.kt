package com.ghostnotes.ui.feature.explore

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.settings.DistanceFormatter
import com.ghostnotes.shared.domain.settings.DistanceUnit
import com.ghostnotes.shared.domain.spatial.SpatialCapability
import com.ghostnotes.shared.platform.PermissionStatus
import com.ghostnotes.ui.common.LocationCard
import com.ghostnotes.ui.common.Presentation
import com.ghostnotes.ui.designsystem.CardTitle
import com.ghostnotes.ui.designsystem.GhostCard
import com.ghostnotes.ui.designsystem.GhostDivider
import com.ghostnotes.ui.designsystem.GhostIcons
import com.ghostnotes.ui.designsystem.GhostTextButton
import com.ghostnotes.ui.designsystem.GhostTheme
import com.ghostnotes.ui.designsystem.InfoRow
import com.ghostnotes.ui.common.GhostRadar
import com.ghostnotes.shared.domain.spatial.DeviceHeading
import com.ghostnotes.shared.domain.spatial.ar.RadarBlip
import androidx.compose.foundation.layout.padding
import kotlin.math.roundToInt
import com.ghostnotes.ui.designsystem.PrimaryButton
import com.ghostnotes.ui.designsystem.SecondaryButton
import com.ghostnotes.ui.designsystem.SectionLabel
import com.ghostnotes.ui.designsystem.StatusPill
import com.ghostnotes.ui.designsystem.TopLevelScreen
import org.koin.compose.viewmodel.koinViewModel

@Composable
fun ExploreScreen(onOpenObject: (GhostId) -> Unit, onCreate: () -> Unit, onOpenAr: () -> Unit, onFindInAr: (GhostId) -> Unit = {}, onMemories: () -> Unit = {}, onTrails: () -> Unit = {}, vm: ExploreViewModel = koinViewModel()) {
    val today by vm.today.collectAsStateWithLifecycle()
    val here by vm.here.collectAsStateWithLifecycle()
    val capability by vm.capability.collectAsStateWithLifecycle()
    val camera by vm.cameraPermission.collectAsStateWithLifecycle()
    val location by vm.location.collectAsStateWithLifecycle()
    val nearby by vm.nearby.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val radar by vm.radar.collectAsStateWithLifecycle()
    val heading by vm.heading.collectAsStateWithLifecycle()

    TopLevelScreen(title = "Explore", subtitle = "Your personal layer on the physical world") {
        if (!settings.onboardingCompleted) {
            WelcomeCard(onDismiss = vm::dismissWelcome)
        }

        ExploreHero(
            nearby = nearby,
            radar = radar,
            heading = heading,
            compassAvailable = vm.compassAvailable,
            unit = settings.distanceUnit,
            arSupported = capability.availability != SpatialCapability.Availability.UNSUPPORTED,
            onOpenAr = onOpenAr,
        )

        MemoriesCard(today, here, onOpenObject, onMemories, onVisited = vm::markVisited)

        com.ghostnotes.ui.designsystem.GhostCard(onClick = onTrails) {
            com.ghostnotes.ui.designsystem.CardTitle(com.ghostnotes.ui.designsystem.GhostIcons.Trail, "Trails & treasure hunts")
            androidx.compose.material3.Text(
                "Play your own journeys through real places, or continue one you started.",
                style = androidx.compose.material3.MaterialTheme.typography.bodySmall, color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        SectionLabel("Device readiness")
        ArReadinessCard(capability, camera, onRequestCamera = { vm.requestCamera() }, onOpenSettings = vm::openSettings, onRecheck = { vm.recheckAr() })
        LocationCard(location, settings.distanceUnit, onRequestPermission = { vm.requestLocation() }, onOpenSettings = vm::openSettings)

        SectionLabel("Nearby")
        NearbyCard(nearby, settings.distanceUnit, onOpenObject, onCreate, onFindInAr)
    }
}

/** The way into the camera view, with a live compass radar of what is around. */
@Composable
private fun ExploreHero(
    nearby: NearbyState,
    radar: List<RadarBlip>,
    heading: DeviceHeading?,
    compassAvailable: Boolean,
    unit: DistanceUnit,
    arSupported: Boolean,
    onOpenAr: () -> Unit,
) {
    GhostCard(highlighted = true) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(GhostTheme.spacing.md)) {
            GhostRadar(radar, unit, headingKnown = heading != null, size = 116.dp, viewHalfAngleDeg = null)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                CardTitle(GhostIcons.Camera, "Explore in AR")
                val count = (nearby as? NearbyState.Ready)?.items?.size
                Text(
                    when {
                        count == null -> "Waiting for your location to look for ghosts nearby."
                        count == 0 -> "Nothing nearby yet. Open the camera to place your first ghost here."
                        else -> "$count ${if (count == 1) "ghost is" else "ghosts are"} nearby. Open the camera to find them in the room."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    when {
                        !compassAvailable -> "No compass on this device: the radar shows distance only."
                        heading == null -> "Directions appear once the compass has a reading."
                        else -> "Ahead is up. Directions from GPS and the compass (±${heading.accuracyDeg.roundToInt()}°)."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        PrimaryButton(
            if (arSupported) "Open AR camera" else "AR is not supported on this device",
            onOpenAr,
            Modifier.fillMaxWidth(),
            enabled = arSupported,
        )
    }
}

@Composable
private fun WelcomeCard(onDismiss: () -> Unit) {
    GhostCard(highlighted = true) {
        CardTitle(GhostIcons.Ghost, "Welcome to Ghost Notes")
        Text(
            "Leave notes, drawings, photos and sounds in real places, then find them again when you return. " +
                "Everything stays on this device. There are no accounts, no cloud and no tracking.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { GhostTextButton("Got it", onDismiss) }
    }
}

@Composable
private fun ArReadinessCard(
    capability: SpatialCapability,
    camera: PermissionStatus,
    onRequestCamera: () -> Unit,
    onOpenSettings: () -> Unit,
    onRecheck: () -> Unit,
) {
    GhostCard {
        val (label, tone) = Presentation.capability(capability)
        CardTitle(GhostIcons.Cube, "Augmented reality") {
            StatusPill(label, tone)
            IconButton(onClick = onRecheck, modifier = Modifier.size(36.dp)) {
                Icon(GhostIcons.Refresh, contentDescription = "Check AR support again", modifier = Modifier.size(18.dp))
            }
        }
        InfoRow("Engine", Presentation.platform(capability.platform))
        if (capability.availability == SpatialCapability.Availability.SUPPORTED) {
            InfoRow("Vertical surfaces", if (capability.supportsVerticalPlanes) "Yes" else "No")
            InfoRow("Offline map saving", if (capability.supportsLocalMapPersistence) "Yes (and reference images)" else "No (uses reference images)")
        }
        capability.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        GhostDivider()
        val (camLabel, camTone) = Presentation.permission(camera)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(GhostIcons.Camera, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(GhostTheme.spacing.sm))
            Text("Camera", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            StatusPill(camLabel, camTone)
        }
        when (camera) {
            PermissionStatus.NOT_DETERMINED, PermissionStatus.DENIED -> SecondaryButton("Allow camera", onRequestCamera)
            PermissionStatus.DENIED_PERMANENTLY -> SecondaryButton("Open system settings", onOpenSettings)
            else -> Unit
        }
    }
}

@Composable
private fun NearbyCard(state: NearbyState, unit: DistanceUnit, onOpenObject: (GhostId) -> Unit, onCreate: () -> Unit, onFindInAr: (GhostId) -> Unit) {
    GhostCard {
        when (state) {
            NearbyState.WaitingForLocation -> {
                CardTitle(GhostIcons.Explore, "Nearby ghosts")
                Text(
                    "Once your location is known, ghosts you tagged nearby appear here with their distance and direction.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            is NearbyState.Ready -> {
                CardTitle(GhostIcons.Explore, "Within ${DistanceFormatter.format(state.radiusM.toDouble(), unit)}") {
                    StatusPill("${state.items.size} found")
                }
                if (state.items.isEmpty()) {
                    Text(
                        "No ghosts here yet. Create a quick note with a location tag, and it will show up here.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    PrimaryButton("Create a ghost", onCreate)
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(GhostTheme.spacing.xs)) {
                        state.items.take(20).forEach { item ->
                            NearbyRow(item, unit, onClick = { onOpenObject(item.objectId) }, onFind = { onFindInAr(item.objectId) })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NearbyRow(item: NearbyGhost, unit: DistanceUnit, onClick: () -> Unit, onFind: () -> Unit) {
    val (label, tone) = Presentation.resolution(item.resolution)
    GhostCard(onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(item.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
                Text(
                    "${DistanceFormatter.format(item.distanceM, unit)} · ${DistanceFormatter.compassDirection(item.bearingDeg)}",
                    style = GhostTheme.text.mono,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            StatusPill(label, tone)
            if (item.placedInAr) GhostTextButton("Find in AR", onFind)
        }
    }
}

/** Phase 7: what today holds, and memories of the place you are at. */
@Composable
private fun MemoriesCard(
    today: List<com.ghostnotes.shared.domain.special.MemoryItem>,
    here: List<HereMemory>,
    onOpenObject: (GhostId) -> Unit,
    onMemories: () -> Unit,
    onVisited: (com.ghostnotes.shared.domain.special.GhostMoment) -> Unit,
) {
    GhostCard(onClick = onMemories) {
        com.ghostnotes.ui.designsystem.CardTitle(com.ghostnotes.ui.designsystem.GhostIcons.Sparkle, "Memories") {
            if (today.isNotEmpty()) com.ghostnotes.ui.designsystem.StatusPill("${today.size} today", com.ghostnotes.ui.designsystem.Tone.INFO)
        }
        here.forEach { h ->
            Text("You are at ${h.placeLabel}: “${h.moment.title}” · ${h.ghostTitle}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            androidx.compose.foundation.layout.Row {
                com.ghostnotes.ui.designsystem.GhostTextButton("Open", { onOpenObject(h.objectId) })
                if (h.moment.kind == com.ghostnotes.shared.domain.special.MomentKind.PLANNED_VISIT) com.ghostnotes.ui.designsystem.GhostTextButton("Mark visited", { onVisited(h.moment) })
            }
        }
        if (today.isEmpty() && here.isEmpty()) {
            Text("Time capsules, special dates, planned visits and reminders. Nothing today.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        today.take(3).forEach { i ->
            Text("• ${i.title} — ${com.ghostnotes.ui.feature.special.SpecialText.memoryItem(i)}", style = MaterialTheme.typography.bodySmall)
        }
    }
}
