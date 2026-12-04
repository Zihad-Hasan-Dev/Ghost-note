package com.ghostnotes.ui.feature.library

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.core.getOrThrow
import com.ghostnotes.shared.domain.creative.Waveform
import com.ghostnotes.shared.domain.library.FolderRepository
import com.ghostnotes.shared.domain.library.FolderTree
import com.ghostnotes.shared.domain.library.GhostFolder
import com.ghostnotes.shared.domain.library.GhostLabel
import com.ghostnotes.shared.domain.library.LabelColor
import com.ghostnotes.shared.domain.library.LabelRepository
import com.ghostnotes.shared.domain.library.LibraryEntry
import com.ghostnotes.shared.domain.library.LibraryRepository
import com.ghostnotes.shared.domain.library.TagInfo
import com.ghostnotes.shared.domain.library.TagRepository
import com.ghostnotes.shared.domain.map.MapQuery
import com.ghostnotes.shared.domain.model.Audio
import com.ghostnotes.shared.domain.model.Drawing
import com.ghostnotes.shared.domain.model.GhostContent
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.model.Handwriting
import com.ghostnotes.shared.domain.model.MediaAsset
import com.ghostnotes.shared.domain.model.MediaIntegrity
import com.ghostnotes.shared.domain.model.Photo
import com.ghostnotes.shared.domain.places.CollectionRepository
import com.ghostnotes.shared.domain.places.GhostCollection
import com.ghostnotes.shared.domain.places.SavedLocation
import com.ghostnotes.shared.domain.places.SavedLocationRepository
import com.ghostnotes.shared.domain.repository.GhostComposer
import com.ghostnotes.shared.domain.repository.GhostObjectRepository
import com.ghostnotes.shared.domain.repository.MediaRepository
import com.ghostnotes.shared.domain.repository.PlacementRepository
import com.ghostnotes.shared.domain.repository.SettingsRepository
import com.ghostnotes.shared.domain.settings.AppSettings
import com.ghostnotes.shared.domain.settings.DistanceFormatter
import com.ghostnotes.shared.domain.spatial.Placement
import com.ghostnotes.shared.domain.spatial.SpatialTrackingEngine
import com.ghostnotes.shared.platform.AudioPlayerFactory
import com.ghostnotes.shared.platform.FileExporter
import com.ghostnotes.shared.platform.PlayerStatus
import com.ghostnotes.ui.common.Presentation
import com.ghostnotes.ui.designsystem.CardTitle
import com.ghostnotes.ui.designsystem.DetailScreen
import com.ghostnotes.ui.designsystem.EmptyState
import com.ghostnotes.ui.designsystem.GhostCard
import com.ghostnotes.ui.designsystem.GhostIcons
import com.ghostnotes.ui.designsystem.GhostTextButton
import com.ghostnotes.ui.designsystem.GhostTheme
import com.ghostnotes.ui.designsystem.InfoRow
import com.ghostnotes.ui.designsystem.LoadingState
import com.ghostnotes.ui.designsystem.SectionLabel
import com.ghostnotes.ui.designsystem.StatusPill
import com.ghostnotes.ui.designsystem.Tone
import com.ghostnotes.ui.feature.studio.StudioRegistry
import com.ghostnotes.ui.feature.studio.StudioSaver
import com.ghostnotes.ui.render.GhostObjectView
import com.ghostnotes.ui.render.OBJECT_BASE_WIDTH
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf
import kotlin.math.min

sealed interface DetailState {
    data object Loading : DetailState
    data object Missing : DetailState
    data class Ready(val obj: GhostObject, val placements: List<Placement>, val media: List<MediaAsset>) : DetailState
}

/** The ghost's organisation: folder, collections, tags and labels, with the names to show them by. */
data class DetailOrganisation(
    val entry: LibraryEntry?,
    val collections: List<GhostCollection> = emptyList(),
    val folders: List<GhostFolder> = emptyList(),
    val labels: List<GhostLabel> = emptyList(),
    val allTags: List<TagInfo> = emptyList(),
    val places: List<SavedLocation> = emptyList(),
)

class ObjectDetailViewModel(
    private val id: GhostId,
    private val objects: GhostObjectRepository,
    placements: PlacementRepository,
    private val media: MediaRepository,
    settingsRepository: SettingsRepository,
    private val composer: GhostComposer,
    private val saver: StudioSaver,
    private val exporter: FileExporter,
    playerFactory: AudioPlayerFactory,
    collections: CollectionRepository,
    private val library: LibraryRepository,
    folders: FolderRepository,
    tags: TagRepository,
    labels: LabelRepository,
    places: SavedLocationRepository,
    private val special: com.ghostnotes.shared.domain.special.SpecialRepository,
    private val protection: com.ghostnotes.shared.domain.special.ProtectionService,
    moments: com.ghostnotes.shared.domain.special.MomentRepository,
    /** Phase 8: imported 3D models are exported as their original file. */
    private val models: com.ghostnotes.shared.domain.model3d.ModelAssetRepository? = null,
    /** Phase 9: biometric unlock of protected ghosts. */
    private val biometrics: com.ghostnotes.shared.domain.security.ProtectedBiometrics? = null,
) : ViewModel(), OrganizeActions {
    /** The label of the biometric button, when this ghost can be unlocked with biometrics. */
    fun biometricUnlockLabel(): String? = biometrics?.takeIf { it.available && it.ghostEnabled(id) }?.label

    fun unlockWithBiometrics() = viewModelScope.launch {
        val b = biometrics ?: return@launch
        _busy.value = "Unlocking…"
        val r = b.unlockGhost(id)
        _busy.value = null
        if (r is AppResult.Err && r.error.message == "Cancelled") return@launch
        report(r, "Unlocked until the app locks again")
    }

    private val organizer = Organizer(collections, folders, tags, labels)

    val settings: StateFlow<AppSettings> = settingsRepository.settings

    val state: StateFlow<DetailState> = combine(objects.observe(id), placements.observeForObject(id), media.observeForObject(id)) { obj, ps, ms ->
        if (obj == null) DetailState.Missing else DetailState.Ready(obj, ps, ms)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DetailState.Loading)

    private val catalog = combine(collections.observeAll(), folders.observeAll(), labels.observeAll(), tags.observeAll(), places.observeAll()) { c, f, l, t, p ->
        DetailOrganisation(null, c, f, l, t, p)
    }

    private val membership = combine(folders.observeFolderOf(id), collections.observeForObject(id), tags.observeForObject(id), labels.observeForObject(id)) { f, c, t, l ->
        listOf<Any?>(f, c, t, l)
    }

    @Suppress("UNCHECKED_CAST")
    val organisation: StateFlow<DetailOrganisation> = combine(state, catalog, membership) { s, cat, m ->
        val ready = s as? DetailState.Ready ?: return@combine cat
        val p = ready.placements.firstOrNull()
        val entry = LibraryEntry(
            obj = ready.obj,
            coordinate = p?.geo?.coordinate,
            accuracyM = p?.geo?.horizontalAccuracyM,
            placedInAr = p?.hasSpatialData == true,
            folderId = m[0] as String?,
            collectionIds = m[1] as Set<String>,
            tags = m[2] as List<String>,
            labelIds = m[3] as Set<String>,
            fileCount = ready.media.size,
            storageBytes = ready.media.sumOf { it.sizeBytes },
            placeId = p?.geo?.coordinate?.let { c -> MapQuery.placeAt(c, cat.places)?.id },
        )
        cat.copy(entry = entry)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DetailOrganisation(null))

    /** Password-protected ghosts unlocked in this session. */
    val unlockedIds: StateFlow<Set<GhostId>> = protection.session.unlockedIds
    val momentList: StateFlow<List<com.ghostnotes.shared.domain.special.GhostMoment>> =
        moments.observeForObject(id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** The ghost as it may be shown: decrypted when it is protected and unlocked. */
    fun reveal(obj: GhostObject): GhostObject = protection.reveal(obj)

    fun unlock(password: String) = viewModelScope.launch {
        _busy.value = "Unlocking…"
        val r = protection.unlock(id, password)
        _busy.value = null
        report(r, "Unlocked until the app locks again")
    }

    fun lockNow() { player.release(); loadedAudio = null; protection.lock(id); _message.value = "Locked" to false }

    fun openCapsule() = viewModelScope.launch { report(special.openCapsule(id), "The time capsule is open") }

    fun setManual(on: Boolean) = viewModelScope.launch {
        val s = state.value as? DetailState.Ready ?: return@launch
        report(special.setVisibility(id, s.obj.special.visibility.copy(manualOn = on)), if (on) "Switched on: shown on the Map and in AR" else "Switched off: hidden from the Map and AR")
    }

    /** Phase 8: plays the edited timeline (every clip, cuts, fades, speed, loop). */
    private val player = com.ghostnotes.shared.platform.ProgramPlayer(playerFactory, viewModelScope) { assetId ->
        runCatching { media.absolutePath(media.get(assetId).getOrThrow()) }.getOrNull()
    }
    val playerState = player.state
    private var loadedAudio: String? = null

    private val _deleted = MutableStateFlow(false)
    val deleted: StateFlow<Boolean> = _deleted.asStateFlow()
    private val _message = MutableStateFlow<Pair<String, Boolean>?>(null) // text, isError
    val message: StateFlow<Pair<String, Boolean>?> = _message.asStateFlow()
    private val _busy = MutableStateFlow<String?>(null)
    val busy: StateFlow<String?> = _busy.asStateFlow()
    private val _duplicated = MutableStateFlow<GhostId?>(null)
    val duplicated: StateFlow<GhostId?> = _duplicated.asStateFlow()
    private val _integrity = MutableStateFlow<Map<String, MediaIntegrity>?>(null)
    /** Result of "Check files", per asset id. */
    val integrity: StateFlow<Map<String, MediaIntegrity>?> = _integrity.asStateFlow()

    init {
        // Opening a ghost puts it in Recent. Its "modified" time is not changed.
        viewModelScope.launch { library.markOpened(id) }
    }

    private fun report(r: AppResult<*>, ok: String) {
        _message.value = when (r) {
            is AppResult.Ok -> ok to false
            is AppResult.Err -> r.error.message to true
        }
    }

    fun setFavorite(on: Boolean) = viewModelScope.launch { report(library.setFavorite(listOf(id), on), if (on) "Added to favourites" else "Removed from favourites") }
    fun setArchived(on: Boolean) = viewModelScope.launch { report(library.setArchived(listOf(id), on), if (on) "Archived: hidden from All, the Map and AR" else "Moved out of the archive") }
    fun moveToTrash() = viewModelScope.launch { player.release(); loadedAudio = null; report(library.moveToTrash(listOf(id)), "Moved to the trash") }
    fun restore() = viewModelScope.launch { report(library.restore(listOf(id)), "Restored from the trash") }

    fun deletePermanently() = viewModelScope.launch {
        player.release()
        when (val r = library.deletePermanently(listOf(id))) {
            is AppResult.Ok -> _deleted.value = true
            is AppResult.Err -> _message.value = r.error.message to true
        }
    }

    fun checkFiles() = viewModelScope.launch {
        val s = state.value as? DetailState.Ready ?: return@launch
        _busy.value = "Checking files…"
        _integrity.value = s.media.associate { it.id to media.verify(it) }
        _busy.value = null
        val bad = _integrity.value!!.values.count { it != MediaIntegrity.OK }
        _message.value = if (bad == 0) "All ${s.media.size} file(s) are intact" to false else "$bad file(s) are missing or damaged" to true
    }

    fun duplicate() = viewModelScope.launch {
        _busy.value = "Duplicating…"
        val r = composer.duplicate(id)
        _busy.value = null
        if (r is AppResult.Ok) _duplicated.value = r.value.id else report(r, "")
    }

    fun moveHere() = viewModelScope.launch {
        _busy.value = "Getting a GPS fix…"
        val r = when (val fix = saver.currentFix { _busy.value = it }) {
            is AppResult.Ok -> composer.moveTo(id, fix.value)
            is AppResult.Err -> fix
        }
        _busy.value = null
        report(r, "Moved to your current location")
    }

    fun removeLocation() = viewModelScope.launch { report(composer.removeLocation(id), "Location removed") }

    fun export() = viewModelScope.launch {
        val s = state.value as? DetailState.Ready ?: return@launch
        val shown = protection.reveal(s.obj)
        if (com.ghostnotes.shared.domain.special.Concealments.of(s.obj, kotlin.time.Clock.System.now().toEpochMilliseconds(), unlocked = protection.isUnlocked(id), revealed = true) != com.ghostnotes.shared.domain.special.Concealment.NONE) {
            _message.value = "It cannot be exported while it is sealed or locked" to true
            return@launch
        }
        val (assetId, ext) = when (val c = shown.content) {
            is Handwriting -> c.renderAssetId to "png"
            is Drawing -> c.renderAssetId to "png"
            is Photo -> c.renderAssetId to "jpg"
            is com.ghostnotes.shared.domain.model.Model3D -> {
                val modelId = c.modelId ?: return@launch
                val repo = models ?: return@launch
                val r = runCatching {
                    val asset = repo.get(modelId).getOrThrow()
                    val bytes = repo.bytes(modelId).getOrThrow()
                    val name = s.obj.title.replace(Regex("[^A-Za-z0-9 _-]"), "").trim().ifEmpty { "model" } + "." + asset.format.extensions.first()
                    exporter.export(name, if (asset.format.key == "obj") "model/obj" else "model/gltf-binary", bytes).getOrThrow()
                }
                _message.value = r.fold({ if (it) "Exported" to false else null }, { (it.message ?: "Export failed") to true })
                return@launch
            }
            is Audio -> {
                // Phase 8: every recording of the ghost (its original files; edits are applied when played here).
                val clips = c.allClips.distinctBy { it.assetId }
                var saved = 0
                for ((i, clip) in clips.withIndex()) {
                    val r = runCatching {
                        val asset = media.get(clip.assetId).getOrThrow()
                        val bytes = media.read(asset).getOrThrow()
                        val base = s.obj.title.replace(Regex("[^A-Za-z0-9 _-]"), "").trim().ifEmpty { "ghost" }
                        val suffix = if (clips.size > 1) " - " + clip.name.ifBlank { "clip ${i + 1}" }.replace(Regex("[^A-Za-z0-9 _-]"), "") else ""
                        exporter.export("$base$suffix.m4a", asset.mimeType, bytes).getOrThrow()
                    }
                    r.exceptionOrNull()?.let { _message.value = (it.message ?: "Export failed") to true; return@launch }
                    if (r.getOrNull() == true) saved++
                }
                _message.value = if (saved > 0) (if (clips.size > 1) "Exported $saved of ${clips.size} recordings" else "Exported") to false else null
                return@launch
            }
            else -> return@launch
        }
        val r = runCatching {
            val asset = media.get(assetId).getOrThrow()
            val bytes = media.read(asset).getOrThrow()
            val name = s.obj.title.replace(Regex("[^A-Za-z0-9 _-]"), "").trim().ifEmpty { "ghost" } + ".$ext"
            exporter.export(name, asset.mimeType, bytes).getOrThrow()
        }
        _message.value = r.fold({ if (it) "Exported" to false else null }, { (it.message ?: "Export failed") to true })
    }

    fun togglePlay(audio: Audio) = viewModelScope.launch {
        val key = audio.hashCode().toString()
        if (loadedAudio != key) {
            if (player.load(audio, key) !is AppResult.Ok) { _message.value = "This recording could not be played" to true; return@launch }
            loadedAudio = key
        }
        player.toggle()
    }

    fun seekAudio(fraction: Float, audio: Audio) = viewModelScope.launch {
        val key = audio.hashCode().toString()
        if (loadedAudio != key) {
            if (player.load(audio, key) !is AppResult.Ok) return@launch
            loadedAudio = key
        }
        player.seekTo((fraction.coerceIn(0f, 1f) * com.ghostnotes.shared.domain.creative.AudioPrograms.totalMs(audio)).toLong())
    }

    fun clearMessage() { _message.value = null }

    fun pausePlayback() { if (player.state.value.status == PlayerStatus.PLAYING) player.pause() }

    // Organise ---------------------------------------------------------------------------------------

    private fun organize(block: suspend (Set<GhostId>) -> Organizer.Outcome) =
        viewModelScope.launch { block(setOf(id)).let { _message.value = it.text to it.isError } }

    override fun setCollection(c: GhostCollection, add: Boolean) { organize { organizer.setCollection(it, c, add) } }
    override fun createCollection(name: String) { organize { organizer.createCollection(it, name) } }
    override fun setFolder(folder: GhostFolder?) { organize { organizer.setFolder(it, folder) } }
    override fun createFolder(name: String) { organize { organizer.createFolder(it, name, null) } }
    override fun addTags(input: String) { organize { organizer.addTags(it, input) } }
    override fun removeTag(tag: String) { organize { organizer.removeTag(it, tag) } }
    override fun setLabel(label: GhostLabel, on: Boolean) { organize { organizer.setLabel(it, label, on) } }
    override fun createLabel(name: String, color: LabelColor) { organize { organizer.createLabel(it, name, color) } }

    override fun onCleared() {
        player.release()
        super.onCleared()
    }
}

@Composable
fun ObjectDetailScreen(
    objectId: String,
    onBack: () -> Unit,
    onEdit: (GhostObject) -> Unit,
    onOpenObject: (GhostId) -> Unit,
    onPlaceInAr: (GhostObject) -> Unit = {},
    onFindInAr: (GhostObject) -> Unit = {},
    onShowOnMap: (GhostObject) -> Unit = {},
    onGuide: (GhostObject) -> Unit = {},
    onCollections: () -> Unit = {},
    onOpenScope: (LibraryScopeKind, String) -> Unit = { _, _ -> },
    /** Phase 7: the ghost's "Time & visibility" screen. */
    onSpecial: (String) -> Unit = {},
    vm: ObjectDetailViewModel = koinViewModel(key = objectId) { parametersOf(objectId) },
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val deleted by vm.deleted.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val duplicated by vm.duplicated.collectAsStateWithLifecycle()
    val play by vm.playerState.collectAsStateWithLifecycle()
    val org by vm.organisation.collectAsStateWithLifecycle()
    val integrity by vm.integrity.collectAsStateWithLifecycle()
    val unlockedIds by vm.unlockedIds.collectAsStateWithLifecycle()
    val moments by vm.momentList.collectAsStateWithLifecycle()
    var confirmDelete by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }
    var organize by remember { mutableStateOf<OrganizeMode?>(null) }
    val engine = koinInject<SpatialTrackingEngine>()

    LaunchedEffect(deleted) { if (deleted) onBack() }
    LaunchedEffect(duplicated) { duplicated?.let(onOpenObject) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { vm.pausePlayback() }

    val ready = state as? DetailState.Ready
    val title = ready?.obj?.let { Presentation.typeLabel(it.type) } ?: "Ghost"
    Box(Modifier.fillMaxSize()) {
        DetailScreen(
            title = title,
            onBack = onBack,
            actions = {
                if (ready != null && !ready.obj.isTrashed) {
                    IconButton(onClick = { vm.setFavorite(!ready.obj.isFavorite) }) {
                        Icon(
                            GhostIcons.Star, contentDescription = if (ready.obj.isFavorite) "Remove from favourites" else "Add to favourites",
                            tint = if (ready.obj.isFavorite) GhostTheme.colors.warning else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = { vm.setArchived(!ready.obj.isArchived) }) {
                        Icon(GhostIcons.Archive, contentDescription = if (ready.obj.isArchived) "Unarchive" else "Archive", tint = if (ready.obj.isArchived) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = vm::moveToTrash) { Icon(GhostIcons.Trash, contentDescription = "Move to trash") }
                }
            },
        ) {
            when (val s = state) {
                DetailState.Loading -> LoadingState("Loading…")
                DetailState.Missing -> EmptyState(GhostIcons.Ghost, "This ghost no longer exists", "It may have been deleted.")
                is DetailState.Ready -> DetailBody(vm, s, settings, org, integrity, busy, message, play, engine.activeSessionId, onEdit, onPlaceInAr, onFindInAr, onShowOnMap, onGuide, onCollections, onOpenScope, onMove = { moving = true }, onOrganize = { organize = it }, onDelete = { confirmDelete = true }, unlockedIds = unlockedIds, moments = moments, onSpecial = { onSpecial(objectId) })
            }
        }
        val entry = org.entry
        if (organize != null && entry != null) {
            OrganizePicker(organize!!, OrganizeData(listOf(entry), org.collections, org.folders, org.labels, org.allTags), vm, onDismiss = { organize = null })
        }
    }

    if (moving && ready != null) {
        AlertDialog(
            onDismissRequest = { moving = false },
            title = { Text("Move this ghost") },
            text = {
                Text(
                    if (ready.placements.isEmpty()) "Tag it with your current GPS location so it can be found here."
                    else "Move it to your current GPS location, or remove its location. Any AR placement is reset when it moves.",
                )
            },
            confirmButton = { GhostTextButton(if (ready.placements.isEmpty()) "Use my location" else "Move here", { moving = false; vm.moveHere() }) },
            dismissButton = {
                Row {
                    if (ready.placements.isNotEmpty()) GhostTextButton("Remove location", { moving = false; vm.removeLocation() }, color = GhostTheme.colors.warning)
                    GhostTextButton("Cancel", { moving = false })
                }
            },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete permanently?") },
            text = { Text("This deletes the ghost, its location, AR placement and media files from this device. It cannot be undone.") },
            confirmButton = { GhostTextButton("Delete permanently", onClick = { confirmDelete = false; vm.deletePermanently() }, color = GhostTheme.colors.danger) },
            dismissButton = { GhostTextButton("Cancel", onClick = { confirmDelete = false }) },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    }
}

@Composable
private fun DetailBody(
    vm: ObjectDetailViewModel,
    s: DetailState.Ready,
    settings: AppSettings,
    org: DetailOrganisation,
    integrity: Map<String, MediaIntegrity>?,
    busy: String?,
    message: Pair<String, Boolean>?,
    play: com.ghostnotes.shared.platform.PlayerState,
    activeSessionId: String?,
    onEdit: (GhostObject) -> Unit,
    onPlaceInAr: (GhostObject) -> Unit,
    onFindInAr: (GhostObject) -> Unit,
    onShowOnMap: (GhostObject) -> Unit,
    onGuide: (GhostObject) -> Unit,
    onCollections: () -> Unit,
    onOpenScope: (LibraryScopeKind, String) -> Unit,
    onMove: () -> Unit,
    onOrganize: (OrganizeMode) -> Unit,
    onDelete: () -> Unit,
    unlockedIds: Set<GhostId> = emptySet(),
    moments: List<com.ghostnotes.shared.domain.special.GhostMoment> = emptyList(),
    onSpecial: () -> Unit = {},
) {
    val raw = s.obj
    val entry = org.entry
    val trashed = raw.isTrashed
    // Phase 7: what covers the ghost right now (re-evaluated every second, for countdowns and capsules opening).
    val now = com.ghostnotes.ui.feature.special.rememberNowMs()
    val unlocked = raw.id in unlockedIds
    var holding by remember { mutableStateOf(false) }
    var revealUntil by remember { mutableStateOf(0L) }
    val cover = com.ghostnotes.shared.domain.special.Concealments.of(raw, now, unlocked, revealed = holding || now < revealUntil)
    val covered = cover != com.ghostnotes.shared.domain.special.Concealment.NONE
    // Decrypted only when nothing covers it (a protected ghost is decrypted in memory, never on disk).
    val obj = if (covered) raw else vm.reveal(raw)
    val capsule = raw.special.capsule
    val capsuleState = capsule?.let { com.ghostnotes.shared.domain.special.Capsules.state(it, now) }

    if (trashed) {
        GhostCard(highlighted = true) {
            CardTitle(GhostIcons.Trash, "In the trash") { StatusPill("Since " + Presentation.dateTime(obj.trashedAt!!), Tone.WARNING) }
            Text("It is not shown in the Library, on the Map or in AR. Restore it, or delete it permanently.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionButton("Restore", GhostIcons.Undo, onClick = vm::restore)
                ActionButton("Delete permanently", GhostIcons.Trash, onClick = onDelete)
            }
        }
    } else if (obj.isArchived) {
        GhostCard {
            CardTitle(GhostIcons.Archive, "Archived") { GhostTextButton("Unarchive", { vm.setArchived(false) }) }
            Text("Kept, but hidden from All, the Map and AR. Find it in Library → Archived.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    if (!trashed) SpecialBanners(vm, raw, cover, capsuleState, now, unlocked, onReveal = { revealUntil = now + 15_000 })

    Text(if (covered) com.ghostnotes.shared.domain.special.Concealments.displayTitle(raw) else obj.title, style = MaterialTheme.typography.headlineMedium)
    if (!covered && obj.description.isNotBlank()) Text(obj.description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
        val widest = (obj.content as? com.ghostnotes.shared.domain.model.RichText)?.style?.width ?: OBJECT_BASE_WIDTH
        val scale = min(1f, (maxWidth.value - 8f) / widest)
        val audio = obj.content as? Audio
        val progress = if (audio != null && (play.status == PlayerStatus.PLAYING || play.status == PlayerStatus.PAUSED))
            (play.positionMs.toFloat() / com.ghostnotes.shared.domain.creative.AudioPrograms.totalMs(audio).coerceAtLeast(1)).coerceIn(0f, 1f) else -1f
        val secretVeil = cover == com.ghostnotes.shared.domain.special.Concealment.SECRET || (raw.special.secret != null && holding)
        Box(
            if (secretVeil) Modifier.pointerInput(Unit) {
                // Press and hold to reveal a secret ghost; it is veiled again on release.
                detectTapGestures(onPress = { holding = true; tryAwaitRelease(); holding = false })
            } else Modifier,
        ) { GhostObjectView(obj, scale = scale, audioProgress = progress, concealment = cover) }
    }
    if (!covered) (obj.content as? Audio)?.let { audio ->
        if (!trashed) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ActionButton(if (play.status == PlayerStatus.PLAYING) "Pause" else "Play", if (play.status == PlayerStatus.PLAYING) GhostIcons.Pause else GhostIcons.Play) { vm.togglePlay(audio) }
            Text("${Waveform.formatDuration(play.positionMs.coerceAtLeast(0))} / ${Waveform.formatDuration(com.ghostnotes.shared.domain.creative.AudioPrograms.totalMs(audio))}", style = GhostTheme.text.mono)
        }
        if (!trashed && audio.markers.isNotEmpty()) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            audio.markers.take(6).forEach { m ->
                val total = com.ghostnotes.shared.domain.creative.AudioPrograms.totalMs(audio).coerceAtLeast(1)
                GhostTextButton(m.label, { vm.seekAudio(m.atMs.toFloat() / total, audio) })
            }
        }
    }

    if (!trashed) {
        ActionsRow(obj, onEdit = { onEdit(obj) }, onDuplicate = vm::duplicate, onMove = onMove, onExport = vm::export, busy = busy != null, covered = covered, protected = raw.isProtected)
        if (obj.content !is GhostContent.Unsupported && capsuleState != com.ghostnotes.shared.domain.special.CapsuleState.EXPIRED) {
            val placed = s.placements.any { it.hasSpatialData }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionButton(if (placed) "Place again in AR" else "Place in AR", GhostIcons.Cube, enabled = busy == null) { onPlaceInAr(obj) }
                if (placed) ActionButton("Find in AR", GhostIcons.Camera, enabled = busy == null) { onFindInAr(obj) }
            }
        }
        if (s.placements.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionButton("Show on map", GhostIcons.Map, enabled = busy == null) { onShowOnMap(obj) }
                ActionButton("Guide me", GhostIcons.Navigate, enabled = busy == null) { onGuide(obj) }
            }
        }
    }
    (busy ?: message?.first)?.let { text ->
        Text(text, style = MaterialTheme.typography.bodyMedium, color = if (message?.second == true && busy == null) GhostTheme.colors.danger else GhostTheme.colors.info)
    }

    // Organisation --------------------------------------------------------------------------------------
    SectionLabel("Organisation")
    GhostCard {
        val folderPath = FolderTree.path(entry?.folderId, org.folders.associateBy { it.id })
        OrgLine(GhostIcons.Folder, "Folder", if (folderPath.isEmpty()) "Not in a folder" else folderPath.joinToString(" / ") { it.name }, enabled = !trashed, onEdit = { onOrganize(OrganizeMode.FOLDER) }) {
            folderPath.lastOrNull()?.let { f -> onOpenScope(LibraryScopeKind.FOLDER, f.id) }
        }
        val inCollections = entry?.collectionIds.orEmpty().mapNotNull { id -> org.collections.firstOrNull { it.id == id } }
        OrgLine(GhostIcons.Collection, "Collections", if (inCollections.isEmpty()) "None" else inCollections.joinToString(", ") { it.name }, enabled = !trashed, onEdit = { onOrganize(OrganizeMode.COLLECTIONS) }) {
            inCollections.singleOrNull()?.let { onOpenScope(LibraryScopeKind.COLLECTION, it.id) } ?: onCollections()
        }
        val tagList = entry?.tags.orEmpty()
        OrgLine(GhostIcons.Tag, "Tags", if (tagList.isEmpty()) "None" else tagList.joinToString(" ") { "#$it" }, enabled = !trashed, onEdit = { onOrganize(OrganizeMode.TAGS) }) {
            tagList.singleOrNull()?.let { onOpenScope(LibraryScopeKind.TAG, LibraryViewModel.tagScopeId(it)) }
        }
        val labelList = entry?.labelIds.orEmpty().mapNotNull { id -> org.labels.firstOrNull { it.id == id } }
        OrgLine(GhostIcons.Label, "Labels", if (labelList.isEmpty()) "None" else labelList.joinToString(", ") { it.name }, enabled = !trashed, onEdit = { onOrganize(OrganizeMode.LABELS) }) {
            labelList.singleOrNull()?.let { onOpenScope(LibraryScopeKind.LABEL, it.id) }
        }
    }

    // Information panel ------------------------------------------------------------------------------
    SectionLabel("Information")
    GhostCard {
        InfoRow("Title", obj.title)
        InfoRow("Type", Presentation.typeLabel(obj.type))
        InfoRow("Created", Presentation.dateTime(obj.createdAt))
        InfoRow("Modified", Presentation.dateTime(obj.updatedAt))
        InfoRow("Last opened", obj.lastOpenedAt?.let { Presentation.dateTime(it) } ?: "Now (first time)")
        InfoRow("Favourite", if (obj.isFavorite) "Yes" else "No")
        if (!covered) contentFacts(obj.content).forEach { (k, v) -> InfoRow(k, v) }
        if (raw.isProtected) InfoRow("Encryption", "AES-256 · key from your password")
        InfoRow("ID", obj.id.value.take(8), mono = true)
    }

    SectionLabel("Physical location")
    GhostCard {
        val p = s.placements.firstOrNull()
        if (p == null) {
            Text("No location. It is in your library, but not placed in the world.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            val place = entry?.placeId?.let { id -> org.places.firstOrNull { it.id == id } }
            InfoRow("Saved place", place?.label ?: "Not inside a saved place")
            InfoRow("Coordinates", Presentation.coordinate(p.geo.coordinate), mono = true)
            InfoRow("GPS accuracy", "± " + DistanceFormatter.format(p.geo.horizontalAccuracyM, settings.distanceUnit))
        }
    }

    SectionLabel("Visibility")
    GhostCard {
        val p = s.placements.firstOrNull()
        val tz = remember { kotlinx.datetime.TimeZone.currentSystemDefault() }
        val timeBlocks = com.ghostnotes.shared.domain.special.VisibilityEngine.timeBlocks(raw.special, now, tz)
        val ruleText = timeBlocks.firstOrNull()?.let { com.ghostnotes.ui.feature.special.SpecialText.block(it) }
        val (libText, libTone) = when {
            trashed -> "In the trash" to Tone.WARNING
            obj.isArchived -> "Archived" to Tone.INFO
            raw.special.visibility.mode == com.ghostnotes.shared.domain.special.VisibilityMode.HIDDEN -> "Only in Library → Hidden" to Tone.INFO
            else -> "Shown" to Tone.POSITIVE
        }
        VisibilityRow("Library", libText, libTone)
        val distance = raw.special.visibility.conditions.maxDistanceM
        val (mapText, mapTone) = when {
            p == null -> "Not on the map (no location)" to Tone.NEUTRAL
            trashed -> "Hidden (in the trash)" to Tone.WARNING
            obj.isArchived -> "Hidden unless “Include archived” is on" to Tone.INFO
            ruleText != null -> "Hidden now: $ruleText" to Tone.INFO
            distance != null -> "Shown when you are within $distance m" to Tone.INFO
            else -> "Shown" to Tone.POSITIVE
        }
        VisibilityRow("Map", mapText, mapTone)
        val (arText, arTone) = when {
            p == null -> "Not placed (no location)" to Tone.NEUTRAL
            trashed -> "Hidden (in the trash)" to Tone.WARNING
            obj.isArchived -> "Hidden (archived)" to Tone.INFO
            ruleText != null -> "Hidden now: $ruleText" to Tone.INFO
            p.hiddenInAr -> "Hidden at its spot (show it again in AR)" to Tone.INFO
            obj.type in settings.arHiddenTypes -> "Hidden: ${Presentation.typeLabel(obj.type)} is turned off in AR settings" to Tone.INFO
            distance != null -> "Shown within $distance m" to Tone.INFO
            !p.hasSpatialData -> "Direction marker only (GPS position)" to Tone.NEUTRAL
            else -> "Shown at its exact spot once recognised" to Tone.POSITIVE
        }
        VisibilityRow("AR", arText, arTone)
        InfoRow("Rule", com.ghostnotes.ui.feature.special.SpecialText.summary(raw.special.visibility, tz))
        val minute = now - now % 60_000
        val next = remember(raw.special, minute) { com.ghostnotes.shared.domain.special.VisibilityEngine.nextChange(raw.special, minute, tz) }
        next?.let { InfoRow(if (timeBlocks.isEmpty()) "Disappears" else "Appears", com.ghostnotes.ui.feature.special.SpecialText.at(it, tz)) }
        if (!trashed && raw.special.visibility.mode == com.ghostnotes.shared.domain.special.VisibilityMode.MANUAL) {
            com.ghostnotes.ui.designsystem.ToggleRow("Shown now", "Your manual switch for the Map and AR", raw.special.visibility.manualOn) { vm.setManual(it) }
        }
    }

    SectionLabel("Time & visibility")
    GhostCard(onClick = if (trashed) null else onSpecial) {
        CardTitle(GhostIcons.Hourglass, "Time capsule, rules, privacy, memories") { if (!trashed) Icon(GhostIcons.ChevronRight, contentDescription = null) }
        InfoRow("Time capsule", capsuleState?.let { com.ghostnotes.ui.feature.special.SpecialText.capsuleState(it) } ?: "No")
        InfoRow("Visibility", com.ghostnotes.ui.feature.special.SpecialText.mode(raw.special.visibility.mode) + if (raw.special.visibility.conditions.isEmpty) "" else " + conditions")
        InfoRow("Secret", if (raw.special.secret != null) (if (raw.special.secret?.hideTitle == true) "Yes, title hidden too" else "Yes") else "No")
        InfoRow("Password", if (!raw.isProtected) "None" else if (unlocked) "Protected · unlocked" else "Protected · locked")
        InfoRow("Memories", if (moments.isEmpty()) "None" else moments.size.toString())
        moments.take(3).forEach { m ->
            Text(
                "• ${m.title} — ${com.ghostnotes.ui.feature.special.SpecialText.momentKind(m.kind)}" +
                    if (m.kind != com.ghostnotes.shared.domain.special.MomentKind.PLACE) ", " + com.ghostnotes.ui.feature.special.SpecialText.date(m.date) else "",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    SectionLabel("Storage")
    GhostCard {
        InfoRow("Stored", "On this device only (app-private storage)")
        InfoRow("Files", if (s.media.isEmpty()) "None (all in the database)" else "${s.media.size} · ${Presentation.bytes(s.media.sumOf { it.sizeBytes })}")
        s.media.sortedBy { it.kind.ordinal }.forEach { a ->
            val status = integrity?.get(a.id)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(LibraryText.mediaKind(a.kind), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(0.42f))
                Text(
                    "${a.mimeType} · ${Presentation.bytes(a.sizeBytes)} · ${a.sha256.take(8)}",
                    style = GhostTheme.text.mono, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(0.58f),
                )
            }
            if (status != null) StatusPill(LibraryText.integrity(status), if (status == MediaIntegrity.OK) Tone.POSITIVE else Tone.NEGATIVE)
        }
        if (s.media.isNotEmpty()) GhostTextButton("Check files", vm::checkFiles)
    }

    SectionLabel("Spatial placement")
    if (s.placements.isEmpty()) {
        GhostCard {
            Text("This ghost has no location. It is in your library, but not placed in the world.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    } else {
        s.placements.forEach { p ->
            GhostCard {
                // A session-only anchor is only valid in the session that made it, so the status is judged against the running one.
                val (label, tone) = Presentation.placementStatus(p.effectiveStatus(activeSessionId))
                CardTitle(GhostIcons.Location, "Geographic position") { StatusPill(label, tone) }
                Text(Presentation.coordinate(p.geo.coordinate), style = GhostTheme.text.mono)
                InfoRow("Recorded accuracy", "± " + DistanceFormatter.format(p.geo.horizontalAccuracyM, settings.distanceUnit))
                InfoRow("Confidence", Presentation.confidence(p.confidence))
                InfoRow("Geohash", p.geohash, mono = true)
            }
            GhostCard {
                CardTitle(GhostIcons.Cube, "AR placement") {
                    StatusPill(if (p.hasSpatialData) "Placed" else "Not placed", if (p.hasSpatialData) Tone.POSITIVE else Tone.NEUTRAL)
                }
                if (!p.hasSpatialData) {
                    Text("Only the GPS position is known. Use “Place in AR” to put it exactly on a real surface.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    val a = p.anchor!!
                    val t = p.localTransform!!
                    InfoRow("Engine", Presentation.platform(a.platform))
                    InfoRow("Surface", Presentation.surface(p.surface))
                    InfoRow("Mount", Presentation.mount(t.mount))
                    InfoRow("Scale", "×" + ((t.uniformScale * 100).toInt() / 100f).toString())
                    InfoRow("Recognised by", Presentation.persistence(a.persistence))
                    InfoRow("Reference images", p.relocalization.references.size.toString())
                    p.relocalization.tracking?.let { tr ->
                        InfoRow("Tracking when placed", Presentation.tracking(tr.quality) + " · " + Presentation.hitKind(tr.hitKind))
                        InfoRow("Surfaces seen", "${tr.horizontalPlanes} flat, ${tr.verticalPlanes} upright" + if (tr.depthActive) ", depth on" else "")
                    }
                    p.relocalization.userHint?.let { InfoRow("Your hint", it) }
                    InfoRow("Locked", if (p.locked) "Yes" else "No")
                    InfoRow("Shown in AR", if (p.hiddenInAr) "Hidden" else "Yes")
                    Text(
                        "AR anchors only last for one camera session. Next time, Ghost Notes finds this spot again by recognising the saved surface image" +
                            (if (p.relocalization.spatialMapAssetId != null) " or the saved room map" else "") +
                            ". If that fails it asks you to put it back, instead of guessing.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun OrgLine(icon: ImageVector, label: String, value: String, enabled: Boolean, onEdit: () -> Unit, onOpen: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 1.dp).let { m -> m })
        }
        if (value != "None" && value != "Not in a folder") IconButton(onClick = onOpen) { Icon(GhostIcons.ChevronRight, contentDescription = "Open $label") }
        if (enabled) GhostTextButton("Change", onEdit)
    }
}

@Composable
private fun VisibilityRow(label: String, value: String, tone: Tone) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(72.dp))
        StatusPill(value, tone)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActionsRow(obj: GhostObject, onEdit: () -> Unit, onDuplicate: () -> Unit, onMove: () -> Unit, onExport: () -> Unit, busy: Boolean, covered: Boolean = false, protected: Boolean = false) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // A covered ghost (sealed capsule, locked, unrevealed secret) cannot be edited, duplicated or exported.
        if (!covered && StudioRegistry.canEdit(obj.type) && obj.content !is GhostContent.Unsupported && obj.content !is GhostContent.Protected) ActionButton("Edit", GhostIcons.Edit, enabled = !busy, onClick = onEdit)
        if (!covered && !protected) ActionButton("Duplicate", GhostIcons.Copy, enabled = !busy, onClick = onDuplicate)
        ActionButton("Move", GhostIcons.Move, enabled = !busy, onClick = onMove)
        if (!covered && (obj.content is Handwriting || obj.content is Drawing || obj.content is Photo || obj.content is Audio || (obj.content as? com.ghostnotes.shared.domain.model.Model3D)?.modelId != null)) ActionButton("Export", GhostIcons.Export, enabled = !busy, onClick = onExport)
    }
}

/** Capsule countdown and opening, the password prompt, and the secret's hint, above the ghost. */
@Composable
private fun SpecialBanners(
    vm: ObjectDetailViewModel,
    raw: GhostObject,
    cover: com.ghostnotes.shared.domain.special.Concealment,
    capsuleState: com.ghostnotes.shared.domain.special.CapsuleState?,
    now: Long,
    unlocked: Boolean,
    onReveal: () -> Unit,
) {
    val c = raw.special.capsule
    if (c != null && capsuleState != null && capsuleState != com.ghostnotes.shared.domain.special.CapsuleState.DRAFT) {
        GhostCard(highlighted = capsuleState == com.ghostnotes.shared.domain.special.CapsuleState.READY) {
            CardTitle(GhostIcons.Hourglass, "Time capsule") {
                StatusPill(com.ghostnotes.ui.feature.special.SpecialText.capsuleState(capsuleState), if (capsuleState == com.ghostnotes.shared.domain.special.CapsuleState.EXPIRED) Tone.WARNING else Tone.INFO)
            }
            when (capsuleState) {
                com.ghostnotes.shared.domain.special.CapsuleState.SEALED -> {
                    Text("Opens in " + com.ghostnotes.shared.domain.special.Capsules.countdown(c.unlockAtMs - now), style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.primary)
                    Text("Sealed until " + com.ghostnotes.ui.feature.special.SpecialText.at(c.unlockAtMs) + ". It cannot be opened or changed before then.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                com.ghostnotes.shared.domain.special.CapsuleState.READY -> {
                    Text("Its time has come.", style = MaterialTheme.typography.bodyMedium)
                    com.ghostnotes.ui.designsystem.PrimaryButton("Open the capsule", { vm.openCapsule() }, Modifier.fillMaxWidth())
                }
                else -> Text(com.ghostnotes.ui.feature.special.SpecialText.capsuleLine(c, now), style = MaterialTheme.typography.bodyMedium)
            }
            if (c.message.isNotBlank()) Text("“${c.message}”", style = MaterialTheme.typography.bodyMedium)
        }
    }
    if (cover == com.ghostnotes.shared.domain.special.Concealment.LOCKED) {
        var pw by remember { mutableStateOf("") }
        GhostCard {
            CardTitle(GhostIcons.Lock, "Password protected") {}
            (raw.content as? GhostContent.Protected)?.hint?.takeIf { it.isNotBlank() }?.let { Text("Hint: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            androidx.compose.material3.OutlinedTextField(
                pw, { pw = it.take(200) }, label = { Text("Password") }, singleLine = true,
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Password),
                modifier = Modifier.fillMaxWidth().testTag("detail_pw"),
            )
            com.ghostnotes.ui.designsystem.PrimaryButton("Unlock", { vm.unlock(pw); pw = "" }, Modifier.fillMaxWidth(), enabled = pw.isNotEmpty())
            vm.biometricUnlockLabel()?.let { label -> com.ghostnotes.ui.designsystem.SecondaryButton("Use ${label.lowercase()}", { vm.unlockWithBiometrics() }, Modifier.fillMaxWidth()) }
        }
    } else if (raw.isProtected && unlocked) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusPill("Unlocked · encrypted on this device", Tone.POSITIVE)
            Spacer(Modifier.weight(1f))
            GhostTextButton("Lock now", { vm.lockNow() })
        }
    }
    if (cover == com.ghostnotes.shared.domain.special.Concealment.SECRET) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Secret: press and hold the veil to reveal it.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            GhostTextButton("Reveal for 15 s", onReveal)
        }
    }
}

@Composable
private fun ActionButton(label: String, icon: ImageVector, enabled: Boolean = true, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, enabled = enabled, shape = MaterialTheme.shapes.medium, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(8.dp))
        Text(label, color = MaterialTheme.colorScheme.onSurface)
    }
}

private fun contentFacts(c: GhostContent): List<Pair<String, String>> = when (c) {
    is com.ghostnotes.shared.domain.model.RichText -> listOf("Characters" to c.text.length.toString(), "Card" to "${c.style.width.toInt()} pt wide")
    is GhostContent.PlainText -> listOf("Characters" to c.text.length.toString())
    is Handwriting -> listOf("Page" to "${c.width} × ${c.height} px", "Strokes" to c.strokeCount.toString())
    is Drawing -> listOf("Canvas" to "${c.width} × ${c.height} px", "Layers" to c.layerCount.toString(), "Imported images" to c.images.size.toString())
    is Photo -> listOf("Original" to "${c.originalWidth} × ${c.originalHeight} px", "Frame" to com.ghostnotes.ui.render.PhotoFrames.label(c.edit.frame))
    is Audio -> listOfNotNull(
        "Length" to Waveform.formatDuration(com.ghostnotes.shared.domain.creative.AudioPrograms.totalMs(c)),
        "Recordings" to c.allClips.size.toString() + c.allClips.count { it.kind == com.ghostnotes.shared.domain.model.ClipKind.AMBIENT }.let { if (it > 0) " ($it ambient)" else "" },
        "Recorded" to Waveform.formatDuration(c.allClips.sumOf { it.durationMs }),
        ("Speed" to "${c.speed}×").takeIf { c.speed != 1f },
        ("Loop" to "On").takeIf { c.loop },
        ("Markers" to c.markers.size.toString()).takeIf { c.markers.isNotEmpty() },
    )
    is com.ghostnotes.shared.domain.model.Sticker -> listOf("Sticker" to (com.ghostnotes.ui.render.StickerCatalog.get(c.stickerId)?.name ?: c.stickerId))
    is com.ghostnotes.shared.domain.model.Model3D -> listOfNotNull(
        if (c.modelId != null) "Model" to "From the 3D model library" else "Shape" to com.ghostnotes.ui.render.Models.shapeLabel(c.shape),
        "Real-world size" to "${c.sizeCm.toInt()} cm",
        "Material" to com.ghostnotes.ui.render.Models.materialLabel(c.material),
        ("On a surface" to com.ghostnotes.ui.render.Models.pivotLabel(c.pivot) + if (c.liftCm != 0f) ", ${if (c.liftCm > 0) "+" else ""}${c.liftCm} cm" else "").takeIf { c.pivot != com.ghostnotes.shared.domain.model.ModelPivot.BASE || c.liftCm != 0f },
    )
    is GhostContent.Unsupported, is GhostContent.Protected -> emptyList()
}
