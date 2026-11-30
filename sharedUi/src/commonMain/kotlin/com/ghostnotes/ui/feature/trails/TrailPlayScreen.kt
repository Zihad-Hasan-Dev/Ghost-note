package com.ghostnotes.ui.feature.trails

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.ghostnotes.shared.core.AppClock
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.places.VisitTracker
import com.ghostnotes.shared.domain.repository.GhostObjectRepository
import com.ghostnotes.shared.domain.repository.PlacementRepository
import com.ghostnotes.shared.domain.repository.SettingsRepository
import com.ghostnotes.shared.domain.settings.AppSettings
import com.ghostnotes.shared.domain.settings.DistanceFormatter
import com.ghostnotes.shared.domain.spatial.CompassMath
import com.ghostnotes.shared.domain.spatial.DeviceHeading
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.domain.spatial.GeoMath
import com.ghostnotes.shared.domain.trails.StopChallenge
import com.ghostnotes.shared.domain.trails.StopProgress
import com.ghostnotes.shared.domain.trails.StopState
import com.ghostnotes.shared.domain.trails.TrailBundle
import com.ghostnotes.shared.domain.trails.TrailCheckin
import com.ghostnotes.shared.domain.trails.TrailEngine
import com.ghostnotes.shared.domain.trails.TrailEvent
import com.ghostnotes.shared.domain.trails.TrailKind
import com.ghostnotes.shared.domain.trails.TrailPlayService
import com.ghostnotes.shared.domain.trails.TrailProgress
import com.ghostnotes.shared.domain.trails.TrailRepository
import com.ghostnotes.shared.domain.trails.TrailRun
import com.ghostnotes.shared.platform.AppPermission
import com.ghostnotes.shared.platform.HeadingProvider
import com.ghostnotes.shared.platform.LocationAvailability
import com.ghostnotes.shared.platform.LocationProvider
import com.ghostnotes.shared.platform.PermissionController
import com.ghostnotes.ui.common.LocationUiState
import com.ghostnotes.ui.common.observeLocation
import com.ghostnotes.ui.designsystem.DetailScreen
import com.ghostnotes.ui.designsystem.GhostCard
import com.ghostnotes.ui.designsystem.GhostIcons
import com.ghostnotes.ui.designsystem.GhostTextButton
import com.ghostnotes.ui.designsystem.GhostTheme
import com.ghostnotes.ui.designsystem.PrimaryButton
import com.ghostnotes.ui.designsystem.SecondaryButton
import com.ghostnotes.ui.designsystem.SectionLabel
import com.ghostnotes.ui.designsystem.StatusPill
import com.ghostnotes.ui.designsystem.Tone
import com.ghostnotes.ui.media.rememberAssetImage
import com.ghostnotes.ui.render.GhostThumbnail
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A moment to celebrate on screen. */
sealed interface PlayMoment {
    val key: Long
    data class Found(override val key: Long, val title: String, val message: String, val found: Int, val total: Int) : PlayMoment
    data class Completed(override val key: Long, val durationMs: Long?) : PlayMoment
}

class TrailPlayViewModel(
    val trailId: String,
    private val trails: TrailRepository,
    private val play: TrailPlayService,
    private val permissions: PermissionController,
    locationProvider: LocationProvider,
    private val headingProvider: HeadingProvider,
    visitTracker: VisitTracker,
    private val objects: GhostObjectRepository,
    placements: PlacementRepository,
    settingsRepository: SettingsRepository,
    private val clock: AppClock,
) : ViewModel() {
    private val sharing = SharingStarted.WhileSubscribed(5_000)
    val settings: StateFlow<AppSettings> = settingsRepository.settings

    /** The visit tracker hands every fix to the play service too, so stops unlock while this screen is open. */
    val location: StateFlow<LocationUiState> =
        observeLocation(permissions, locationProvider, intervalMillis = 2_000, onFix = visitTracker::onFix).stateIn(viewModelScope, sharing, LocationUiState.Initial)

    val heading: StateFlow<DeviceHeading?> = location
        .map { l -> l.fix?.coordinate?.let { GeoCoordinate(it.latitude.roundToInt().toDouble(), it.longitude.roundToInt().toDouble()) } }
        .distinctUntilChanged()
        .flatMapLatest { near -> if (headingProvider.isAvailable()) headingProvider.headings(near).catch { } else flowOf(null) }
        .stateIn(viewModelScope, sharing, null)

    val bundle: StateFlow<TrailBundle?> = trails.observeBundle(trailId).stateIn(viewModelScope, sharing, null)
    private val runs: StateFlow<List<TrailRun>> = trails.observeAllRuns().map { r -> r.filter { it.trailId == trailId } }.stateIn(viewModelScope, sharing, emptyList())
    private val checkins: StateFlow<List<TrailCheckin>> = trails.observeAllCheckins().stateIn(viewModelScope, sharing, emptyList())
    private val ticker = flow { while (true) { emit(clock.now().toEpochMilliseconds()); delay(1_000) } }
    private val live: StateFlow<Map<String, GeoCoordinate>> = combine(bundle, placements.observeAll()) { b, _ -> b }
        .mapLatest { b -> if (b == null) emptyMap() else play.livePositions(b.stops) }
        .stateIn(viewModelScope, sharing, emptyMap())
    val placedInAr: StateFlow<Set<String>> = placements.observeAll().map { ps -> ps.filter { it.hasSpatialData }.map { it.objectId.value }.toSet() }.stateIn(viewModelScope, sharing, emptySet())

    /** The run shown: the active one, else the latest (to show its result). */
    val run: StateFlow<TrailRun?> = runs.map { r -> r.firstOrNull { it.isActive } ?: r.maxByOrNull { it.startedAt } }.stateIn(viewModelScope, sharing, null)

    val progress: StateFlow<TrailProgress?> = combine(bundle, run, checkins, location, live, ticker) { args ->
        val b = args[0] as TrailBundle? ?: return@combine null
        @Suppress("UNCHECKED_CAST")
        TrailEngine.progress(b, args[1] as TrailRun?, args[2] as List<TrailCheckin>, (args[3] as LocationUiState).fix, args[5] as Long) { (args[4] as Map<String, GeoCoordinate>)[it.id] }
    }.stateIn(viewModelScope, sharing, null)

    /** Distance to the current stop at the previous fix, for "warmer / colder". */
    private val _trend = MutableStateFlow(0)
    val trend: StateFlow<Int> = _trend.asStateFlow()
    private var lastStop: String? = null
    private var lastDistance: Double? = null

    private val _moment = MutableStateFlow<PlayMoment?>(null)
    val moment: StateFlow<PlayMoment?> = _moment.asStateFlow()
    private val _message = MutableStateFlow<Pair<String, Boolean>?>(null)
    val message: StateFlow<Pair<String, Boolean>?> = _message.asStateFlow()

    init {
        viewModelScope.launch {
            play.events.filter { it.trailId == trailId }.collect { e ->
                val now = clock.now().toEpochMilliseconds()
                when (e) {
                    is TrailEvent.Found -> _moment.value = PlayMoment.Found(now, e.stopTitle, e.message, e.found, e.total)
                    is TrailEvent.Completed -> _moment.value = PlayMoment.Completed(now, e.durationMs)
                    is TrailEvent.Arrived -> _message.value = "You reached ${e.stopTitle}. Complete its challenge." to false
                    is TrailEvent.WrongAnswer -> _message.value = "Not quite. Try again." to true
                }
            }
        }
        viewModelScope.launch {
            location.collect { l ->
                val p = progress.value ?: return@collect
                val cur = p.current ?: return@collect
                val fix = l.fix ?: return@collect
                val d = cur.coordinate?.let { GeoMath.distanceMeters(it, fix.coordinate) } ?: return@collect
                if (cur.stop.id != lastStop) { lastStop = cur.stop.id; lastDistance = null }
                _trend.value = TrailEngine.trend(lastDistance, d, fix.horizontalAccuracyM)
                lastDistance = d
            }
        }
    }

    fun requestLocation() = viewModelScope.launch { permissions.request(AppPermission.LOCATION) }

    fun start() = viewModelScope.launch {
        when (val r = trails.startRun(trailId)) {
            is AppResult.Ok -> {
                _moment.value = null
                _message.value = null
                // Check the current position straight away: the first stop may be right here.
                location.value.fix?.let { play.onFix(it) }
            }
            is AppResult.Err -> _message.value = r.error.message to true
        }
    }

    fun abandon() = viewModelScope.launch { run.value?.takeIf { it.isActive }?.let { trails.abandonRun(it.id) } }

    fun checkIn(stopId: String) = act { play.checkInManually(it, stopId) }
    fun answer(stopId: String, text: String) = viewModelScope.launch {
        val r = run.value?.takeIf { it.isActive } ?: return@launch
        when (val res = play.answer(r.id, stopId, text)) {
            is AppResult.Ok -> if (res.value) _message.value = null
            is AppResult.Err -> _message.value = res.error.message to true
        }
    }
    fun confirm(stopId: String) = act { play.confirm(it, stopId) }
    fun useHint(stopId: String) = act { play.useHint(it, stopId) }

    private fun act(block: suspend (runId: String) -> AppResult<*>) = viewModelScope.launch {
        val r = run.value?.takeIf { it.isActive } ?: return@launch
        (block(r.id) as? AppResult.Err)?.let { _message.value = it.error.message to true }
    }

    fun dismissMoment() { _moment.value = null }

    fun objectFlow(id: String) = objects.observe(GhostId(id))
}

@Composable
fun TrailPlayScreen(
    trailId: String,
    onBack: () -> Unit,
    onEdit: (String) -> Unit,
    onOpenObject: (GhostId) -> Unit,
    onFindInAr: (GhostId) -> Unit,
    onGuide: (GeoCoordinate, String) -> Unit,
    vm: TrailPlayViewModel = koinViewModel(key = "trail-play-$trailId") { parametersOf(trailId) },
) {
    val p by vm.progress.collectAsStateWithLifecycle()
    val loc by vm.location.collectAsStateWithLifecycle()
    val heading by vm.heading.collectAsStateWithLifecycle()
    val trend by vm.trend.collectAsStateWithLifecycle()
    val moment by vm.moment.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val placed by vm.placedInAr.collectAsStateWithLifecycle()
    val unit = settings.distanceUnit

    Box(Modifier.fillMaxSize()) {
        DetailScreen(title = p?.bundle?.trail?.title ?: "Trail", onBack = onBack, actions = {
            GhostTextButton("Edit", { onEdit(trailId) })
        }) {
            val prog = p ?: return@DetailScreen
            val trail = prog.bundle.trail
            val hunt = trail.kind == TrailKind.TREASURE_HUNT
            TrailCoverArt(trail.cover, trail.kind, Modifier.fillMaxWidth().height(120.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusPill(TrailText.kind(trail.kind), if (hunt) Tone.WARNING else Tone.INFO)
                if (trail.description.isNotBlank()) Text(trail.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
            }
            val run = prog.run
            val playing = run?.isActive == true

            // Progress.
            if (run != null) {
                LinearProgressIndicator(progress = { prog.fraction }, modifier = Modifier.fillMaxWidth().semantics { contentDescription = "${prog.found} of ${prog.total} stops found" })
                Text(
                    "${prog.found} of ${prog.total} found · " + when {
                        run.finishedAt != null -> "completed in ${TrailText.duration(prog.elapsedMs)}"
                        run.abandonedAt != null -> "stopped"
                        else -> TrailText.duration(prog.elapsedMs)
                    } + if (run.hintsUsed > 0) " · ${run.hintsUsed} hint${if (run.hintsUsed == 1) "" else "s"}" else "",
                    style = GhostTheme.text.mono, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (!playing) {
                if (run?.finishedAt != null) RewardCard(prog, vm, onOpenObject)
                GhostCard {
                    Text(
                        if (hunt) "Clues appear one at a time. Walk to where you think the next stop is: the game says warmer or colder and unlocks each stop when you get there."
                        else "Walk to each stop in turn. A stop unlocks when GPS puts you within its radius; then do its challenge, if it has one.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text("Ghost Notes notices your position only while it is open on a location screen (this one, Explore, Map, AR or Guide). Nothing runs in the background.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    PrimaryButton(if (run == null) "Start" else "Play again", vm::start, Modifier.fillMaxWidth(), enabled = prog.total > 0)
                    if (prog.total == 0) Text("Add a stop first (Edit).", style = MaterialTheme.typography.bodySmall, color = GhostTheme.colors.warning)
                }
            }

            if (playing && loc.availability != LocationAvailability.AVAILABLE) {
                GhostCard {
                    Text(if (loc.availability == LocationAvailability.PERMISSION_MISSING) "Allow location so stops can unlock when you reach them." else "Location is off. Turn it on to unlock stops.", style = MaterialTheme.typography.bodyMedium)
                    if (loc.availability == LocationAvailability.PERMISSION_MISSING) PrimaryButton("Allow location", { vm.requestLocation() })
                }
            }

            if (playing) prog.current?.let { cur -> CurrentStop(prog, cur, trend, heading, loc, unit, placed, vm, onFindInAr, onGuide, onOpenObject) }
            message?.let { (text, error) -> Text(text, color = if (error) GhostTheme.colors.danger else GhostTheme.colors.info, style = MaterialTheme.typography.bodyMedium) }

            SectionLabel("Stops")
            prog.stops.forEach { s -> StopRow(prog, s, unit, playing) }

            if (trail.settings.revealLocations || prog.stops.any { it.isDone }) {
                SectionLabel("Map")
                TrailMapView(prog, loc.fix?.coordinate, loc.fix?.horizontalAccuracyM, Modifier.fillMaxWidth().height(220.dp))
                Text("Straight lines between stops, not streets. Secret stops appear once found.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (playing) SecondaryButton(if (hunt) "Give up this hunt" else "Stop this run", vm::abandon, Modifier.fillMaxWidth())
        }

        moment?.let { m -> MomentOverlay(m, p, vm, onOpenObject) }
    }
}

@Composable
private fun CurrentStop(
    prog: TrailProgress,
    cur: StopProgress,
    trend: Int,
    heading: DeviceHeading?,
    loc: LocationUiState,
    unit: com.ghostnotes.shared.domain.settings.DistanceUnit,
    placed: Set<String>,
    vm: TrailPlayViewModel,
    onFindInAr: (GhostId) -> Unit,
    onGuide: (GeoCoordinate, String) -> Unit,
    onOpenObject: (GhostId) -> Unit,
) {
    val trail = prog.bundle.trail
    val s = trail.settings
    val stop = cur.stop
    GhostCard(highlighted = true) {
        Text("Stop ${cur.index + 1} of ${prog.total}", style = GhostTheme.text.overline, color = GhostTheme.colors.textTertiary)
        Text(if (cur.locationVisible) stop.title else "Stop ${cur.index + 1}", style = MaterialTheme.typography.titleLarge)
        if (cur.clueVisible && stop.details.clue.isNotBlank()) Text("“${stop.details.clue}”", style = MaterialTheme.typography.bodyLarge)
        if (stop.details.instructions.isNotBlank()) Text(stop.details.instructions, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

        val fix = loc.fix
        val d = cur.distanceM
        if (cur.state == StopState.OPEN) {
            when {
                cur.coordinate == null -> Text("This stop has no location: check in when you are there.", style = MaterialTheme.typography.bodySmall, color = GhostTheme.colors.warning)
                fix == null -> Text("Waiting for a GPS fix…", style = MaterialTheme.typography.bodyMedium)
                d != null -> {
                    if (cur.locationVisible) {
                        Text(DistanceFormatter.format(d, unit) + " away", style = MaterialTheme.typography.headlineSmall)
                    } else {
                        val w = TrailEngine.warmth(d, TrailEngine.reachM(stop, fix))
                        Text(TrailText.warmth(w), style = MaterialTheme.typography.headlineSmall, color = if (w.ordinal >= 3) GhostTheme.colors.warning else GhostTheme.colors.info,
                            modifier = Modifier.semantics { contentDescription = "Warmth: ${TrailText.warmth(w)}" })
                        Text(TrailText.trend(trend), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (fix.horizontalAccuracyM > TrailEngine.MAX_ACCURACY_M) Text("GPS is too imprecise right now (± ${fix.horizontalAccuracyM.roundToInt()} m) to unlock stops.", style = MaterialTheme.typography.bodySmall, color = GhostTheme.colors.warning)
                    val target = cur.coordinate
                    if ((s.showDirection || cur.locationVisible) && target != null) {
                        val bearing = GeoMath.initialBearingDeg(fix.coordinate, target)
                        val rel = heading?.let { CompassMath.relativeBearing(bearing, it.trueHeadingDeg) }
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { DirectionArrow((rel ?: bearing).toFloat(), rel == null, Modifier.size(120.dp)) }
                        Text(if (rel == null) "Arrow from north (no compass reading)" else "Arrow follows your compass", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (s.allowManualCheckIn) SecondaryButton("I'm here", { vm.checkIn(stop.id) }, Modifier.weight(1f))
                val target = cur.coordinate
                if (cur.locationVisible && target != null) SecondaryButton("Guide me", { onGuide(target, stop.title) }, Modifier.weight(1f))
            }
        }

        if (cur.state == StopState.ARRIVED) {
            StatusPill("You are here", Tone.POSITIVE)
            when (val c = stop.details.challenge) {
                is StopChallenge.Riddle -> {
                    Text(c.question, style = MaterialTheme.typography.titleMedium)
                    var answer by remember(stop.id) { mutableStateOf("") }
                    OutlinedTextField(answer, { answer = it.take(200) }, label = { Text("Your answer") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    PrimaryButton("Answer", { vm.answer(stop.id, answer) }, Modifier.fillMaxWidth(), enabled = answer.isNotBlank())
                    if (cur.attempts >= 2 && c.answerHint.isNotBlank()) Text("Help: ${c.answerHint}", style = MaterialTheme.typography.bodyMedium, color = GhostTheme.colors.info)
                    if (cur.attempts > 0) Text("${cur.attempts} wrong answer${if (cur.attempts == 1) "" else "s"} so far", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                is StopChallenge.Task -> {
                    Text(c.instruction, style = MaterialTheme.typography.titleMedium)
                    PrimaryButton("Done", { vm.confirm(stop.id) }, Modifier.fillMaxWidth())
                }
                is StopChallenge.FindInAr -> {
                    Text("Find the ghost with the AR camera." + if (c.note.isNotBlank()) " ${c.note}" else "", style = MaterialTheme.typography.titleMedium)
                    val oid = stop.objectId
                    if (oid != null && oid in placed) PrimaryButton("Open the AR camera", { onFindInAr(GhostId(oid)) }, Modifier.fillMaxWidth())
                    else Text("Its ghost is not placed in AR, so the camera cannot find it.", style = MaterialTheme.typography.bodySmall, color = GhostTheme.colors.warning)
                    if (s.allowManualCheckIn) SecondaryButton("I found it", { vm.confirm(stop.id) }, Modifier.fillMaxWidth())
                }
                null -> Unit
            }
        }

        // Hint.
        val hint = stop.details.hint
        val wait = cur.hintAvailableInMs
        if (hint != null && !hint.isEmpty && wait != null) {
            if (cur.hintUsed) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(GhostIcons.Hint, contentDescription = null, tint = GhostTheme.colors.warning)
                    Text(" Hint", style = MaterialTheme.typography.titleSmall)
                }
                if (hint.text.isNotBlank()) Text(hint.text, style = MaterialTheme.typography.bodyMedium)
                hint.imageAssetId?.let { id -> rememberAssetImage(id, 800)?.let { Image(it, "Hint picture", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxWidth().height(160.dp).clip(MaterialTheme.shapes.medium)) } }
                hint.hintObjectId?.let { id ->
                    val obj by remember(id) { vm.objectFlow(id) }.collectAsStateWithLifecycle(null)
                    obj?.let { o -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { GhostThumbnail(o, 56.dp); GhostTextButton("Open hint ghost", { onOpenObject(o.id) }) } }
                }
            } else if (wait > 0) {
                Text("A hint is available in ${TrailText.duration(wait)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                SecondaryButton("Use a hint", { vm.useHint(stop.id) }, Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun StopRow(prog: TrailProgress, s: StopProgress, unit: com.ghostnotes.shared.domain.settings.DistanceUnit, playing: Boolean) {
    val (label, tone) = when (s.state) {
        StopState.FOUND -> "Found" to Tone.POSITIVE
        StopState.ARRIVED -> "Reached" to Tone.WARNING
        StopState.OPEN -> (if (playing) "To find" else "First") to Tone.INFO
        StopState.LOCKED -> "Locked" to Tone.NEUTRAL
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        Box(Modifier.size(28.dp).clip(CircleShape).background(if (s.isDone) GhostTheme.colors.glowMoss else GhostTheme.colors.glowDeep.copy(alpha = 0.6f)), contentAlignment = Alignment.Center) {
            if (s.isDone) Icon(GhostIcons.Check, contentDescription = null, tint = MaterialTheme.colorScheme.background, modifier = Modifier.size(16.dp))
            else Text("${s.index + 1}", style = MaterialTheme.typography.labelMedium)
        }
        Column(Modifier.weight(1f)) {
            Text(if (s.locationVisible || s.isDone) s.stop.title else "Stop ${s.index + 1}", style = MaterialTheme.typography.bodyMedium)
            val extra = when {
                s.isDone -> s.checkin?.completedAt?.let { "found after ${TrailText.duration((it - (prog.run?.startedAt ?: it)).inWholeMilliseconds)}" }
                s.locationVisible && s.distanceM != null -> DistanceFormatter.format(s.distanceM ?: 0.0, unit)
                s.state == StopState.LOCKED && !s.clueVisible -> "clue hidden"
                else -> null
            }
            extra?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        StatusPill(label, tone)
    }
}

@Composable
private fun RewardCard(prog: TrailProgress, vm: TrailPlayViewModel, onOpenObject: (GhostId) -> Unit) {
    val reward = prog.bundle.trail.settings.reward
    GhostCard(highlighted = true) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(if (prog.bundle.trail.kind == TrailKind.TREASURE_HUNT) GhostIcons.Treasure else GhostIcons.Flag, contentDescription = null, tint = Color(0xFFE0C08E))
            Text("  " + (reward?.title?.ifBlank { null } ?: "Completed"), style = MaterialTheme.typography.titleLarge)
        }
        reward?.message?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
        reward?.objectId?.let { id ->
            val obj by remember(id) { vm.objectFlow(id) }.collectAsStateWithLifecycle(null)
            obj?.let { o ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    GhostThumbnail(o, 64.dp)
                    PrimaryButton("Open your prize", { onOpenObject(o.id) })
                }
            }
        }
    }
}

@Composable
private fun MomentOverlay(m: PlayMoment, p: TrailProgress?, vm: TrailPlayViewModel, onOpenObject: (GhostId) -> Unit) {
    val big = m is PlayMoment.Completed
    LaunchedEffect(m.key) { if (!big) { delay(3_500); vm.dismissMoment() } }
    // Modal: a tap anywhere closes it, so a tap meant for it never reaches the screen underneath.
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = if (big) 0.88f else 0.7f))
            .pointerInput(m.key) { detectTapGestures { vm.dismissMoment() } },
        contentAlignment = Alignment.Center,
    ) {
        Celebration(big, m.key, Modifier.fillMaxSize())
        // The words sit on their own card, so the page underneath never shows through them.
        Column(
            Modifier.padding(28.dp).clip(MaterialTheme.shapes.extraLarge)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f))
                .padding(horizontal = 24.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (m) {
                is PlayMoment.Found -> {
                    Text("Found!", style = MaterialTheme.typography.displaySmall, color = Color(0xFF8EB89D))
                    Text(m.title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                    if (m.message.isNotBlank()) Text(m.message, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
                    Text("${m.found} of ${m.total}", style = GhostTheme.text.mono)
                    GhostTextButton("Continue", vm::dismissMoment)
                }
                is PlayMoment.Completed -> {
                    val trail = p?.bundle?.trail
                    val hunt = trail?.kind == TrailKind.TREASURE_HUNT
                    Icon(if (hunt) GhostIcons.Treasure else GhostIcons.Flag, contentDescription = null, tint = Color(0xFFE0C08E), modifier = Modifier.size(56.dp))
                    Text(if (hunt) "Treasure found!" else "Trail complete!", style = MaterialTheme.typography.displaySmall, color = Color(0xFFE0C08E), textAlign = TextAlign.Center)
                    m.durationMs?.let { Text("in ${TrailText.duration(it)}", style = GhostTheme.text.mono) }
                    trail?.settings?.reward?.let { r ->
                        if (r.title.isNotBlank()) Text(r.title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                        if (r.message.isNotBlank()) Text(r.message, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
                        r.objectId?.let { id -> PrimaryButton("Open your prize", { vm.dismissMoment(); onOpenObject(GhostId(id)) }) }
                    }
                    GhostTextButton("Close", vm::dismissMoment)
                }
            }
        }
    }
}

@Composable
private fun DirectionArrow(angleDeg: Float, northUp: Boolean, modifier: Modifier) {
    val accent = MaterialTheme.colorScheme.primary
    val ring = MaterialTheme.colorScheme.outlineVariant
    val north = GhostTheme.colors.warning
    Canvas(modifier.semantics { contentDescription = "Direction to the stop" }) {
        val c = Offset(size.width / 2, size.height / 2)
        val r = size.minDimension / 2 * 0.9f
        drawCircle(ring, r, c, style = Stroke(2f))
        if (northUp) drawCircle(north, 4f, Offset(c.x, c.y - r))
        rotate(angleDeg, c) {
            drawPath(Path().apply { moveTo(c.x, c.y - r * 0.8f); lineTo(c.x + r * 0.32f, c.y + r * 0.5f); lineTo(c.x, c.y + r * 0.28f); lineTo(c.x - r * 0.32f, c.y + r * 0.5f); close() }, accent)
        }
    }
}

/**
 * A schematic map of the trail: stops (found ones always, others only when locations are revealed), the straight
 * route between them, and you. It is drawn without map tiles, so it works offline and reveals nothing secret.
 */
@Composable
fun TrailMapView(prog: TrailProgress, me: GeoCoordinate?, accuracyM: Double?, modifier: Modifier) {
    val accent = MaterialTheme.colorScheme.primary
    val line = MaterialTheme.colorScheme.outline
    val gold = Color(0xFFE0C08E)
    val you = GhostTheme.colors.info
    val shown = prog.stops.filter { (it.locationVisible || it.isDone) && it.coordinate != null }
    Canvas(modifier.clip(MaterialTheme.shapes.medium).background(Color(0xFF141B20)).semantics { contentDescription = "Trail map: ${shown.size} stops shown" + if (me != null) ", and you" else "" }) {
        val pts = shown.map { it.coordinate!! } + listOfNotNull(me)
        if (pts.isEmpty()) return@Canvas
        val lat0 = pts.sumOf { it.latitude } / pts.size
        val k = cos(Math.toRadiansCompat(lat0))
        fun x(c: GeoCoordinate) = c.longitude * k * 111_320.0
        fun y(c: GeoCoordinate) = c.latitude * 110_540.0
        val minX = pts.minOf { x(it) }; val maxX = pts.maxOf { x(it) }
        val minY = pts.minOf { y(it) }; val maxY = pts.maxOf { y(it) }
        val spanM = max(max(maxX - minX, maxY - minY), 60.0)
        val pad = 28f
        val scale = min(size.width - pad * 2, size.height - pad * 2) / spanM
        val cx = (minX + maxX) / 2; val cy = (minY + maxY) / 2
        fun at(c: GeoCoordinate) = Offset((size.width / 2 + (x(c) - cx) * scale).toFloat(), (size.height / 2 - (y(c) - cy) * scale).toFloat())
        // A light grid every 50 m.
        val step = (50 * scale).toFloat()
        if (step > 12f) {
            var gx = size.width / 2 % step; while (gx < size.width) { drawLine(Color.White.copy(alpha = 0.04f), Offset(gx, 0f), Offset(gx, size.height)); gx += step }
            var gy = size.height / 2 % step; while (gy < size.height) { drawLine(Color.White.copy(alpha = 0.04f), Offset(0f, gy), Offset(size.width, gy)); gy += step }
        }
        val ordered = shown.sortedBy { it.index }
        for (i in 1 until ordered.size) {
            drawLine(line, at(ordered[i - 1].coordinate!!), at(ordered[i].coordinate!!), strokeWidth = 2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f)))
        }
        ordered.forEach { s ->
            val o = at(s.coordinate!!)
            drawCircle((if (s.isDone) accent else gold).copy(alpha = 0.18f), (s.stop.radiusM * scale).toFloat().coerceAtLeast(10f), o)
            if (s.isDone) drawCircle(accent, 9f, o) else drawCircle(if (s.state == StopState.ARRIVED) gold else accent, 9f, o, style = Stroke(3f))
        }
        me?.let { m ->
            val o = at(m)
            accuracyM?.let { a -> drawCircle(you.copy(alpha = 0.15f), (a * scale).toFloat().coerceAtLeast(6f), o) }
            drawCircle(Color.White, 7f, o)
            drawCircle(you, 5f, o)
        }
    }
}

private object Math {
    fun toRadiansCompat(deg: Double) = deg * kotlin.math.PI / 180.0
}
