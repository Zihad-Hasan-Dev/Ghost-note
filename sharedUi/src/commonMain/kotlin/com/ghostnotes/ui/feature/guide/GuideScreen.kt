package com.ghostnotes.ui.feature.guide

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.map.GuidePhase
import com.ghostnotes.shared.domain.map.Guidance
import com.ghostnotes.shared.domain.map.GuidanceModel
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.places.SavedLocationRepository
import com.ghostnotes.shared.domain.places.VisitTracker
import com.ghostnotes.shared.domain.repository.GhostObjectRepository
import com.ghostnotes.shared.domain.repository.PlacementRepository
import com.ghostnotes.shared.domain.repository.SettingsRepository
import com.ghostnotes.shared.domain.settings.AppSettings
import com.ghostnotes.shared.domain.settings.DistanceFormatter
import com.ghostnotes.shared.domain.spatial.DeviceHeading
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.platform.AppPermission
import com.ghostnotes.shared.platform.ExternalNavigator
import com.ghostnotes.shared.platform.HeadingProvider
import com.ghostnotes.shared.platform.LocationAvailability
import com.ghostnotes.shared.platform.LocationProvider
import com.ghostnotes.shared.platform.PermissionController
import com.ghostnotes.ui.common.LocationUiState
import com.ghostnotes.ui.common.Presentation
import com.ghostnotes.ui.common.observeLocation
import com.ghostnotes.ui.designsystem.DetailScreen
import com.ghostnotes.ui.designsystem.GhostCard
import com.ghostnotes.ui.designsystem.GhostIcons
import com.ghostnotes.ui.designsystem.GhostTheme
import com.ghostnotes.ui.designsystem.InfoRow
import com.ghostnotes.ui.designsystem.PrimaryButton
import com.ghostnotes.ui.designsystem.SecondaryButton
import com.ghostnotes.ui.designsystem.StatusPill
import com.ghostnotes.ui.designsystem.Tone
import com.ghostnotes.ui.feature.map.MapAction
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf
import kotlin.math.roundToInt

/** Where we are going: a ghost, a saved place, or a point. */
data class GuideDestination(
    val title: String,
    val coordinate: GeoCoordinate,
    val accuracyM: Double,
    val objectId: GhostId? = null,
    val placedInAr: Boolean = false,
    val placeId: String? = null,
)

class GuideViewModel(
    objectId: String,
    placeId: String,
    latitude: Double,
    longitude: Double,
    label: String,
    private val permissions: PermissionController,
    locationProvider: LocationProvider,
    objects: GhostObjectRepository,
    placements: PlacementRepository,
    places: SavedLocationRepository,
    settingsRepository: SettingsRepository,
    private val headingProvider: HeadingProvider,
    visitTracker: VisitTracker,
    private val navigator: ExternalNavigator,
) : ViewModel() {
    private val sharing = SharingStarted.WhileSubscribed(5_000)
    val settings: StateFlow<AppSettings> = settingsRepository.settings

    val location: StateFlow<LocationUiState> =
        observeLocation(permissions, locationProvider, intervalMillis = 2_000, onFix = visitTracker::onFix).stateIn(viewModelScope, sharing, LocationUiState.Initial)

    val heading: StateFlow<DeviceHeading?> = location
        .map { l -> l.fix?.coordinate?.let { GeoCoordinate(it.latitude.roundToInt().toDouble(), it.longitude.roundToInt().toDouble()) } }
        .distinctUntilChanged()
        .flatMapLatest { near -> if (headingProvider.isAvailable()) headingProvider.headings(near).catch { } else flowOf(null) }
        .stateIn(viewModelScope, sharing, null)
    val compassAvailable: Boolean get() = headingProvider.isAvailable()

    val destination: StateFlow<GuideDestination?> = when {
        objectId.isNotBlank() -> combine(objects.observe(GhostId(objectId)), placements.observeForObject(GhostId(objectId))) { o, ps ->
            val p = ps.minByOrNull { it.createdAt } ?: return@combine null
            GuideDestination(o?.let { com.ghostnotes.shared.domain.special.Concealments.displayTitle(it) } ?: label, p.geo.coordinate, p.geo.horizontalAccuracyM, GhostId(objectId), p.hasSpatialData)
        }
        placeId.isNotBlank() -> places.observe(placeId).map { p -> p?.let { GuideDestination(it.label, it.coordinate, 0.0, placeId = it.id) } }
        else -> flowOf(GuideDestination(label.ifBlank { "Destination" }, GeoCoordinate(latitude, longitude), 0.0))
    }.stateIn(viewModelScope, sharing, null)

    val guidance: StateFlow<Guidance> = combine(location, heading, destination) { loc, h, d ->
        if (d == null) Guidance(GuidePhase.NO_FIX) else GuidanceModel.compute(loc.fix, d.coordinate, d.accuracyM, h)
    }.stateIn(viewModelScope, sharing, Guidance(GuidePhase.NO_FIX))

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    fun requestLocation() = viewModelScope.launch { permissions.request(AppPermission.LOCATION) }

    fun openDirections() {
        val d = destination.value ?: return
        _message.value = (navigator.openDirections(d.coordinate, d.title) as? AppResult.Err)?.error?.message
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GuideScreen(
    objectId: String,
    placeId: String,
    latitude: Double,
    longitude: Double,
    label: String,
    onBack: () -> Unit,
    onFindInAr: (GhostId) -> Unit,
    onOpenAr: () -> Unit,
    onShowOnMap: (GuideDestination) -> Unit,
    vm: GuideViewModel = koinViewModel(key = "guide-$objectId-$placeId-$latitude-$longitude") { parametersOf(objectId, placeId, latitude, longitude, label) },
) {
    val g by vm.guidance.collectAsStateWithLifecycle()
    val dest by vm.destination.collectAsStateWithLifecycle()
    val loc by vm.location.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val unit = settings.distanceUnit

    DetailScreen(title = "Guide", onBack = onBack) {
        val d = dest
        if (d == null) {
            Text("This destination no longer has a place on the map.", style = MaterialTheme.typography.bodyMedium)
            return@DetailScreen
        }
        Text(d.title, style = MaterialTheme.typography.headlineMedium)
        Text(Presentation.coordinate(d.coordinate), style = GhostTheme.text.mono, color = MaterialTheme.colorScheme.onSurfaceVariant)

        Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
            GuideArrow(g, Modifier.size(220.dp))
        }

        when (g.phase) {
            GuidePhase.NO_FIX -> {
                Text(
                    if (loc.availability == LocationAvailability.PERMISSION_MISSING) "Allow location so Ghost Notes can point the way." else "Waiting for a GPS fix… Fixes come faster outdoors.",
                    style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
                )
                if (loc.availability == LocationAvailability.PERMISSION_MISSING) PrimaryButton("Allow location", { vm.requestLocation() })
            }
            else -> {
                Text(
                    DistanceFormatter.format(g.distanceM, unit),
                    style = MaterialTheme.typography.displaySmall, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()
                        .semantics { contentDescription = "Distance ${DistanceFormatter.format(g.distanceM, unit)}, ${DistanceFormatter.compassDirection(g.bearingDeg)}" },
                )
                Text(
                    DistanceFormatter.compassDirection(g.bearingDeg) + " · " + (g.bearingDeg.roundToInt() % 360) + "°" +
                        (if (g.walkingMinutes > 0) " · about ${g.walkingMinutes} min on foot in a straight line" else ""),
                    style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val (label, tone) = when (g.phase) {
                    GuidePhase.ARRIVED -> "You are there, as far as GPS can tell" to Tone.POSITIVE
                    GuidePhase.NEAR -> "Close: the AR camera can take over" to Tone.POSITIVE
                    else -> "Keep going" to Tone.INFO
                }
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { StatusPill(label, tone) }
            }
        }

        GhostCard {
            InfoRow("GPS uncertainty", if (g.phase == GuidePhase.NO_FIX) "—" else "± " + DistanceFormatter.format(g.uncertaintyM, unit))
            InfoRow("Arrow", when {
                (g.directionUncertaintyDeg ?: 0.0) >= 170.0 -> "You are within the GPS error of it: no reliable direction. Look around, or open AR"
                g.relativeDeg == null && !vm.compassAvailable -> "No compass on this device: the arrow shows the direction from north"
                g.relativeDeg == null -> "Waiting for the compass: showing the direction from north"
                else -> "Follows your compass" + (g.directionUncertaintyDeg?.let { " (± ${it.roundToInt()}°)" } ?: "")
            })
            Text(
                "This is a straight line, not a route: Ghost Notes has no offline street routing. For walking directions along streets, open your maps app (it receives only the destination).",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (d.objectId != null && d.placedInAr && g.phase != GuidePhase.FAR) MapAction("Find in AR", GhostIcons.Camera, { onFindInAr(d.objectId) })
            if (d.placeId != null && g.phase != GuidePhase.FAR) MapAction("Open AR", GhostIcons.Camera, onOpenAr)
            MapAction("Directions in maps app", GhostIcons.Map, vm::openDirections)
            MapAction("Show on map", GhostIcons.Pin, { onShowOnMap(d) })
        }
        message?.let { Text(it, color = GhostTheme.colors.danger, style = MaterialTheme.typography.bodyMedium) }
        if (g.phase == GuidePhase.FAR) SecondaryButton("Back", onBack)
    }
}

/** An arrow pointing at the destination: relative to the phone with a compass, from north without one. */
@Composable
private fun GuideArrow(g: Guidance, modifier: Modifier) {
    val accent = MaterialTheme.colorScheme.primary
    val ring = MaterialTheme.colorScheme.outlineVariant
    val unc = GhostTheme.colors.info
    val north = GhostTheme.colors.warning
    Canvas(modifier.semantics { contentDescription = "Direction arrow" }) {
        val c = Offset(size.width / 2, size.height / 2)
        val r = size.minDimension / 2 * 0.92f
        drawCircle(ring, r, c, style = Stroke(2.dp.toPx()))
        if (g.phase == GuidePhase.NO_FIX) return@Canvas
        val angle = (g.relativeDeg ?: g.bearingDeg).toFloat()
        // Without a compass the dial is north-up: mark north.
        if (g.relativeDeg == null) {
            drawCircle(north, 5.dp.toPx(), Offset(c.x, c.y - r))
        }
        g.directionUncertaintyDeg?.takeIf { it < 170 }?.let { u ->
            val sweep = (u * 2).toFloat().coerceAtMost(340f)
            drawArc(unc.copy(alpha = 0.25f), angle - 90f - sweep / 2, sweep, useCenter = true,
                topLeft = Offset(c.x - r, c.y - r), size = androidx.compose.ui.geometry.Size(r * 2, r * 2))
        }
        rotate(angle, c) {
            val p = Path().apply {
                moveTo(c.x, c.y - r * 0.82f)
                lineTo(c.x + r * 0.34f, c.y + r * 0.5f)
                lineTo(c.x, c.y + r * 0.28f)
                lineTo(c.x - r * 0.34f, c.y + r * 0.5f)
                close()
            }
            drawPath(p, if (g.phase == GuidePhase.ARRIVED) accent.copy(alpha = 0.5f) else accent)
        }
    }
}
