package com.ghostnotes.ui.feature.trails

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.model.MediaKind
import com.ghostnotes.shared.domain.places.SavedLocation
import com.ghostnotes.shared.domain.places.SavedLocationRepository
import com.ghostnotes.shared.domain.repository.DraftMedia
import com.ghostnotes.shared.domain.repository.GhostObjectRepository
import com.ghostnotes.shared.domain.repository.PlacementRepository
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.domain.trails.StopChallenge
import com.ghostnotes.shared.domain.trails.StopDetails
import com.ghostnotes.shared.domain.trails.StopHint
import com.ghostnotes.shared.domain.trails.StopInput
import com.ghostnotes.shared.domain.trails.TrailAnswers
import com.ghostnotes.shared.domain.trails.TrailRepository
import com.ghostnotes.shared.domain.trails.TrailStop
import com.ghostnotes.shared.platform.AppPermission
import com.ghostnotes.shared.platform.LocationProvider
import com.ghostnotes.shared.platform.MediaPicker
import com.ghostnotes.shared.platform.PermissionController
import com.ghostnotes.ui.common.Presentation
import com.ghostnotes.ui.designsystem.DetailScreen
import com.ghostnotes.ui.designsystem.GhostTextButton
import com.ghostnotes.ui.designsystem.GhostTheme
import com.ghostnotes.ui.designsystem.PrimaryButton
import com.ghostnotes.ui.designsystem.SecondaryButton
import com.ghostnotes.ui.designsystem.SectionLabel
import com.ghostnotes.ui.designsystem.SegmentedChoice
import com.ghostnotes.ui.feature.studio.LabeledSlider
import com.ghostnotes.ui.media.rememberAssetImage
import com.ghostnotes.ui.platform.ImageCodec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf
import kotlin.math.roundToInt
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds

enum class StopWhere { GHOST, PLACE, POINT }
enum class ChallengeKind { NONE, RIDDLE, TASK, FIND_IN_AR }

data class StopForm(
    val title: String = "",
    val where: StopWhere = StopWhere.GHOST,
    val objectId: String? = null,
    val placeId: String? = null,
    val point: GeoCoordinate? = null,
    val radiusM: Double = TrailStop.DEFAULT_RADIUS_M,
    val clue: String = "",
    val instructions: String = "",
    val foundMessage: String = "",
    val hintText: String = "",
    val hintImageId: String? = null,
    val hintObjectId: String? = null,
    val hintAfterMinutes: Int = 0,
    val challenge: ChallengeKind = ChallengeKind.NONE,
    val question: String = "",
    /** New answers typed by the user, one per line. Empty while editing keeps the saved (hashed) answers. */
    val answers: String = "",
    val savedRiddle: StopChallenge.Riddle? = null,
    val answerHint: String = "",
    val task: String = "",
    val arNote: String = "",
)

class StopEditorViewModel(
    private val trailId: String,
    private val stopId: String,
    private val trails: TrailRepository,
    objects: GhostObjectRepository,
    placements: PlacementRepository,
    places: SavedLocationRepository,
    private val location: LocationProvider,
    private val permissions: PermissionController,
    private val picker: MediaPicker,
) : ViewModel() {
    private val _form = MutableStateFlow(StopForm())
    val form: StateFlow<StopForm> = _form.asStateFlow()
    private val _message = MutableStateFlow<Pair<String, Boolean>?>(null)
    val message: StateFlow<Pair<String, Boolean>?> = _message.asStateFlow()
    private val _done = MutableStateFlow(false)
    val done: StateFlow<Boolean> = _done.asStateFlow()
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()
    private var hintBytes: ByteArray? = null

    val ghosts: StateFlow<List<GhostChoice>> = ghostChoices(objects, placements).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val places: StateFlow<List<SavedLocation>> = places.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        if (stopId.isNotBlank()) viewModelScope.launch {
            val b = (trails.bundle(trailId) as? AppResult.Ok)?.value
            val s = b?.stops?.firstOrNull { it.id == stopId } ?: run { _message.value = "This stop no longer exists" to true; return@launch }
            val d = s.details
            val c = d.challenge
            _form.value = StopForm(
                title = s.title,
                where = when { s.objectId != null -> StopWhere.GHOST; s.placeId != null -> StopWhere.PLACE; else -> StopWhere.POINT },
                objectId = s.objectId, placeId = s.placeId, point = s.coordinate, radiusM = s.radiusM,
                clue = d.clue, instructions = d.instructions, foundMessage = d.foundMessage,
                hintText = d.hint?.text.orEmpty(), hintImageId = d.hint?.imageAssetId, hintObjectId = d.hint?.hintObjectId, hintAfterMinutes = d.hint?.availableAfterMinutes ?: 0,
                challenge = when (c) { is StopChallenge.Riddle -> ChallengeKind.RIDDLE; is StopChallenge.Task -> ChallengeKind.TASK; is StopChallenge.FindInAr -> ChallengeKind.FIND_IN_AR; null -> ChallengeKind.NONE },
                question = (c as? StopChallenge.Riddle)?.question.orEmpty(), savedRiddle = c as? StopChallenge.Riddle, answerHint = (c as? StopChallenge.Riddle)?.answerHint.orEmpty(),
                task = (c as? StopChallenge.Task)?.instruction.orEmpty(), arNote = (c as? StopChallenge.FindInAr)?.note.orEmpty(),
            )
        }
    }

    fun edit(f: (StopForm) -> StopForm) = _form.update(f)

    fun useMyPosition() = viewModelScope.launch {
        if (!permissions.status(AppPermission.LOCATION).isGranted && !permissions.request(AppPermission.LOCATION).isGranted) {
            _message.value = "Allow location to use your current position." to true; return@launch
        }
        _message.value = "Getting your position…" to false
        when (val r = location.currentFix(20.seconds)) {
            is AppResult.Ok -> {
                edit { it.copy(where = StopWhere.POINT, point = r.value.coordinate) }
                _message.value = "Position set (± ${r.value.horizontalAccuracyM.roundToInt()} m)" to false
            }
            is AppResult.Err -> _message.value = r.error.message to true
        }
    }

    fun pickHintImage(camera: Boolean) = viewModelScope.launch {
        if (camera && !permissions.status(AppPermission.CAMERA).isGranted && !permissions.request(AppPermission.CAMERA).isGranted) {
            _message.value = "Camera permission is needed to take a photo." to true; return@launch
        }
        when (val r = if (camera) picker.capturePhoto() else picker.pickImage()) {
            is AppResult.Ok -> r.value?.let { img -> hintBytes = img.bytes; edit { it.copy(hintImageId = HINT_KEY) } }
            is AppResult.Err -> _message.value = r.error.message to true
        }
    }

    fun pendingHintBytes(): ByteArray? = hintBytes

    fun removeHintImage() { hintBytes = null; edit { it.copy(hintImageId = null) } }

    fun save() = viewModelScope.launch {
        val f = _form.value
        val coordinate: GeoCoordinate? = when (f.where) {
            StopWhere.GHOST -> ghosts.value.firstOrNull { it.obj.id.value == f.objectId }?.coordinate
            StopWhere.PLACE -> places.value.firstOrNull { it.id == f.placeId }?.coordinate
            StopWhere.POINT -> f.point
        }
        if (f.where == StopWhere.GHOST && f.objectId == null) { _message.value = "Choose the ghost at this stop" to true; return@launch }
        if (f.where == StopWhere.PLACE && f.placeId == null) { _message.value = "Choose a saved place" to true; return@launch }
        if (f.where == StopWhere.POINT && f.point == null) { _message.value = "Set the point: use your position or type coordinates" to true; return@launch }
        val challenge: StopChallenge? = when (f.challenge) {
            ChallengeKind.NONE -> null
            ChallengeKind.RIDDLE -> {
                val typed = f.answers.split('\n', ',', ';').map { it.trim() }.filter { it.isNotEmpty() }
                when {
                    typed.isNotEmpty() -> TrailAnswers.riddle(f.question, typed, salt = Random.nextLong().toULong().toString(16), answerHint = f.answerHint)
                    f.savedRiddle != null -> f.savedRiddle.copy(question = f.question.trim(), answerHint = f.answerHint.trim())
                    else -> { _message.value = "Give the riddle at least one answer" to true; return@launch }
                }
            }
            ChallengeKind.TASK -> StopChallenge.Task(f.task.trim())
            ChallengeKind.FIND_IN_AR -> {
                if (f.where != StopWhere.GHOST) { _message.value = "\"Find in AR\" needs the stop to be a ghost" to true; return@launch }
                StopChallenge.FindInAr(f.arNote.trim())
            }
        }
        val hint = StopHint(f.hintText.trim(), f.hintImageId, f.hintObjectId, f.hintAfterMinutes).takeIf { !it.isEmpty }
        val input = StopInput(
            title = f.title, objectId = f.objectId.takeIf { f.where == StopWhere.GHOST }, placeId = f.placeId.takeIf { f.where == StopWhere.PLACE },
            coordinate = coordinate, radiusM = f.radiusM,
            details = StopDetails(f.clue.trim(), f.instructions.trim(), hint, challenge, f.foundMessage.trim()),
        )
        val media = if (f.hintImageId == HINT_KEY) listOf(DraftMedia(HINT_KEY, MediaKind.IMAGE, hintBytes ?: run { _message.value = "The hint picture is missing" to true; return@launch }, "image/jpeg", "jpg")) else emptyList()
        _busy.value = true
        val r = if (stopId.isBlank()) trails.addStop(trailId, input, media) else trails.updateStop(stopId, input, media)
        _busy.value = false
        when (r) {
            is AppResult.Ok -> _done.value = true
            is AppResult.Err -> _message.value = r.error.message to true
        }
    }

    companion object {
        const val HINT_KEY = "new:hint"
    }
}

@Composable
fun StopEditorScreen(
    trailId: String,
    stopId: String,
    onDone: () -> Unit,
    vm: StopEditorViewModel = koinViewModel(key = "stop-editor-$trailId-$stopId") { parametersOf(trailId, stopId) },
) {
    val f by vm.form.collectAsStateWithLifecycle()
    val ghosts by vm.ghosts.collectAsStateWithLifecycle()
    val places by vm.places.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val done by vm.done.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    var pickGhost by remember { mutableStateOf(false) }
    var pickHintGhost by remember { mutableStateOf(false) }
    var pickPlace by remember { mutableStateOf(false) }
    LaunchedEffect(done) { if (done) onDone() }

    DetailScreen(title = if (stopId.isBlank()) "New stop" else "Edit stop", onBack = onDone) {
        OutlinedTextField(f.title, { t -> vm.edit { it.copy(title = t.take(TrailStop.TITLE_MAX)) } }, label = { Text("Stop name") }, singleLine = true, modifier = Modifier.fillMaxWidth())

        SectionLabel("Where")
        SegmentedChoice(StopWhere.entries, f.where, { when (it) { StopWhere.GHOST -> "A ghost"; StopWhere.PLACE -> "A place"; StopWhere.POINT -> "A point" } }, { w -> vm.edit { it.copy(where = w) } })
        when (f.where) {
            StopWhere.GHOST -> {
                val g = ghosts.firstOrNull { it.obj.id.value == f.objectId }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(g?.let { it.title + if (it.coordinate == null) " (no location yet)" else "" } ?: "No ghost chosen", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    GhostTextButton(if (g == null) "Choose ghost" else "Change", { pickGhost = true })
                }
                Text("The stop follows the ghost's GPS position. If the ghost is placed in AR, the player can also find it in the camera.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            StopWhere.PLACE -> {
                val p = places.firstOrNull { it.id == f.placeId }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(p?.label ?: "No place chosen", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    GhostTextButton(if (p == null) "Choose place" else "Change", { pickPlace = true })
                }
            }
            StopWhere.POINT -> {
                Text(f.point?.let { Presentation.coordinate(it) } ?: "No point yet", style = GhostTheme.text.mono)
                SecondaryButton("Use my current position", vm::useMyPosition, Modifier.fillMaxWidth())
                var lat by remember(f.point) { mutableStateOf(f.point?.latitude?.toString().orEmpty()) }
                var lon by remember(f.point) { mutableStateOf(f.point?.longitude?.toString().orEmpty()) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(lat, { lat = it.take(14) }, label = { Text("Latitude") }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(lon, { lon = it.take(14) }, label = { Text("Longitude") }, singleLine = true, modifier = Modifier.weight(1f))
                }
                GhostTextButton("Set these coordinates", {
                    val la = lat.trim().toDoubleOrNull(); val lo = lon.trim().toDoubleOrNull()
                    if (la != null && lo != null && la in -90.0..90.0 && lo in -180.0..180.0) vm.edit { it.copy(point = GeoCoordinate(la, lo)) }
                })
            }
        }
        LabeledSlider("Unlocks within", f.radiusM.toFloat(), TrailStop.MIN_RADIUS_M.toFloat()..TrailStop.MAX_RADIUS_M.toFloat(), "${f.radiusM.roundToInt()} m", { v -> vm.edit { it.copy(radiusM = v.roundToInt().toDouble()) } })
        Text("GPS is usually good to 5–20 m outdoors; a radius of 20 m or more avoids frustration. Part of the GPS error is added automatically.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

        SectionLabel("Clue and instructions")
        OutlinedTextField(f.clue, { t -> vm.edit { it.copy(clue = t.take(TrailStop.TEXT_MAX)) } }, label = { Text("Clue (how to find this stop)") }, minLines = 2, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(f.instructions, { t -> vm.edit { it.copy(instructions = t.take(TrailStop.TEXT_MAX)) } }, label = { Text("Instructions") }, minLines = 1, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(f.foundMessage, { t -> vm.edit { it.copy(foundMessage = t.take(TrailStop.TEXT_MAX)) } }, label = { Text("Message when found") }, minLines = 1, modifier = Modifier.fillMaxWidth())

        SectionLabel("Hint")
        OutlinedTextField(f.hintText, { t -> vm.edit { it.copy(hintText = t.take(TrailStop.TEXT_MAX)) } }, label = { Text("Hint text") }, minLines = 1, modifier = Modifier.fillMaxWidth())
        val pending = vm.pendingHintBytes()
        when {
            f.hintImageId == StopEditorViewModel.HINT_KEY && pending != null -> {
                val bmp = remember(pending) { ImageCodec.decode(pending, 600) }
                bmp?.let { Image(it, "Hint picture", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxWidth().height(140.dp).clip(MaterialTheme.shapes.medium)) }
            }
            f.hintImageId != null -> rememberAssetImage(f.hintImageId, 600)?.let { Image(it, "Hint picture", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxWidth().height(140.dp).clip(MaterialTheme.shapes.medium)) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton(if (f.hintImageId == null) "Hint picture" else "Replace picture", { vm.pickHintImage(camera = false) }, Modifier.weight(1f))
            if (f.hintImageId != null) SecondaryButton("Remove picture", vm::removeHintImage, Modifier.weight(1f))
            else SecondaryButton("Take photo", { vm.pickHintImage(camera = true) }, Modifier.weight(1f))
        }
        val hg = ghosts.firstOrNull { it.obj.id.value == f.hintObjectId }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(hg?.let { "Hint ghost: ${it.title}" } ?: "No hint ghost", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            GhostTextButton(if (hg == null) "Choose" else "Change", { pickHintGhost = true })
            if (hg != null) GhostTextButton("Remove", { vm.edit { it.copy(hintObjectId = null) } })
        }
        LabeledSlider("Hint available after", f.hintAfterMinutes.toFloat(), 0f..60f, if (f.hintAfterMinutes == 0) "at once" else "${f.hintAfterMinutes} min", { v -> vm.edit { it.copy(hintAfterMinutes = v.roundToInt()) } })

        SectionLabel("Challenge")
        SegmentedChoice(ChallengeKind.entries, f.challenge, { when (it) { ChallengeKind.NONE -> "None"; ChallengeKind.RIDDLE -> "Riddle"; ChallengeKind.TASK -> "Task"; ChallengeKind.FIND_IN_AR -> "Find in AR" } }, { c -> vm.edit { it.copy(challenge = c) } })
        when (f.challenge) {
            ChallengeKind.NONE -> Text("The stop counts as found as soon as the player arrives.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            ChallengeKind.RIDDLE -> {
                OutlinedTextField(f.question, { t -> vm.edit { it.copy(question = t.take(TrailStop.TEXT_MAX)) } }, label = { Text("Question") }, minLines = 2, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(f.answers, { t -> vm.edit { it.copy(answers = t.take(500)) } }, label = { Text(if (f.savedRiddle != null) "New answers (leave empty to keep the saved ones)" else "Accepted answers, one per line") }, minLines = 2, modifier = Modifier.fillMaxWidth())
                f.savedRiddle?.let { saved -> Text("${saved.answerHashes.size} answer(s) saved. They are stored only as fingerprints, so they cannot be shown here.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                OutlinedTextField(f.answerHint, { t -> vm.edit { it.copy(answerHint = t.take(200)) } }, label = { Text("Help after two wrong answers (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Text("Answers ignore capitals, accents, punctuation and extra spaces.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            ChallengeKind.TASK -> OutlinedTextField(f.task, { t -> vm.edit { it.copy(task = t.take(TrailStop.TEXT_MAX)) } }, label = { Text("Task (the player taps Done)") }, minLines = 2, modifier = Modifier.fillMaxWidth())
            ChallengeKind.FIND_IN_AR -> {
                OutlinedTextField(f.arNote, { t -> vm.edit { it.copy(arNote = t.take(200)) } }, label = { Text("Note (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                val g = ghosts.firstOrNull { it.obj.id.value == f.objectId }
                Text(
                    when {
                        f.where != StopWhere.GHOST -> "Choose a ghost as this stop's location first."
                        g == null -> "Choose the ghost to find."
                        !g.placedInAr -> "⚠ ${g.title} is not placed in AR yet. Place it from its page, or the player cannot find it in the camera."
                        else -> "The stop is found when the AR camera finds ${g.title} at its exact spot."
                    },
                    style = MaterialTheme.typography.bodySmall, color = if (g != null && !g.placedInAr) GhostTheme.colors.warning else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        PrimaryButton("Save stop", vm::save, Modifier.fillMaxWidth(), enabled = !busy && f.title.isNotBlank(), loading = busy)
        message?.let { (text, error) -> Text(text, color = if (error) GhostTheme.colors.danger else GhostTheme.colors.info, style = MaterialTheme.typography.bodyMedium) }
    }

    if (pickGhost) GhostPickerDialog("Ghost at this stop", ghosts, requireLocation = false, onDismiss = { pickGhost = false }) { c ->
        vm.edit { it.copy(objectId = c.obj.id.value, title = it.title.ifBlank { c.title.take(TrailStop.TITLE_MAX) }) }; pickGhost = false
    }
    if (pickHintGhost) GhostPickerDialog("Hint ghost", ghosts, requireLocation = false, onDismiss = { pickHintGhost = false }) { c -> vm.edit { it.copy(hintObjectId = c.obj.id.value) }; pickHintGhost = false }
    if (pickPlace) PlacePickerDialog(places, onDismiss = { pickPlace = false }) { p -> vm.edit { it.copy(placeId = p.id, title = it.title.ifBlank { p.label.take(TrailStop.TITLE_MAX) }) }; pickPlace = false }
}
