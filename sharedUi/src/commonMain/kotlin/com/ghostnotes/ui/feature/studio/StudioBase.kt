package com.ghostnotes.ui.feature.studio

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.core.DispatcherProvider
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.model.ObjectStyle
import com.ghostnotes.shared.domain.model.StylePreset
import com.ghostnotes.shared.domain.repository.GhostComposer
import com.ghostnotes.shared.domain.repository.GhostDraft
import com.ghostnotes.shared.domain.repository.GhostObjectRepository
import com.ghostnotes.shared.domain.repository.SettingsRepository
import com.ghostnotes.shared.domain.repository.StylePresetRepository
import com.ghostnotes.shared.domain.spatial.GeoFix
import com.ghostnotes.shared.platform.AppPermission
import com.ghostnotes.shared.platform.LocationAvailability
import com.ghostnotes.shared.platform.LocationProvider
import com.ghostnotes.shared.platform.PermissionController
import com.ghostnotes.ui.common.Presentation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds

/**
 * Everything a studio needs to save: the composer, plus GPS tagging for new objects (asks for the
 * permission if needed, waits for a fix, and lets the user save without a location if that fails).
 */
class StudioSaver(
    val composer: GhostComposer,
    val objects: GhostObjectRepository,
    val presets: StylePresetRepository,
    private val location: LocationProvider,
    private val permissions: PermissionController,
    private val settings: SettingsRepository,
    val dispatchers: DispatcherProvider,
    /** Phase 7: password-protected ghosts are edited decrypted in memory and saved encrypted again. */
    private val protection: com.ghostnotes.shared.domain.special.ProtectionService? = null,
    /** Phase 9: automatic saving of unsaved work (crash-safe drafts). */
    val drafts: com.ghostnotes.shared.data.drafts.DraftRecoveryStore? = null,
    val lifecycle: com.ghostnotes.shared.core.AppLifecycleTracker? = null,
) {
    val autoSave: Boolean get() = drafts != null && settings.settings.value.autoSaveDrafts

    /** Phase 9: whether the stored ghost is password-protected (its draft must then be encrypted). */
    suspend fun isProtected(id: GhostId): Boolean =
        (objects.get(id) as? AppResult.Ok)?.value?.content is com.ghostnotes.shared.domain.model.GhostContent.Protected

    /** The ghost to edit: decrypted if it is protected and unlocked. A locked one cannot be edited. */
    suspend fun load(id: GhostId): AppResult<GhostObject> = when (val r = objects.get(id)) {
        is AppResult.Err -> r
        is AppResult.Ok -> {
            val shown = protection?.reveal(r.value) ?: r.value
            when {
                shown.content is com.ghostnotes.shared.domain.model.GhostContent.Protected -> AppResult.Err(AppError.Validation("This ghost is locked. Unlock it with its password first."))
                com.ghostnotes.shared.domain.special.Capsules.locksContent(shown.special.capsule, Clock.System.now().toEpochMilliseconds()) ->
                    AppResult.Err(AppError.Validation("This time capsule is sealed. It cannot be edited until it is opened."))
                else -> AppResult.Ok(shown)
            }
        }
    }

    val attachLocationByDefault: Boolean get() = settings.settings.value.attachLocationByDefault

    suspend fun currentFix(onStatus: (String) -> Unit): AppResult<GeoFix> {
        if (location.availability() == LocationAvailability.PERMISSION_MISSING) {
            onStatus("Asking for location permission…")
            permissions.request(AppPermission.LOCATION)
        }
        onStatus("Getting a GPS fix…")
        return location.currentFix(20.seconds)
    }

    suspend fun save(existing: GhostId?, draft: GhostDraft, attachLocation: Boolean, onStatus: (String) -> Unit): AppResult<GhostObject> {
        if (existing != null) {
            val current = objects.get(existing)
            if (protection != null && current is AppResult.Ok && current.value.content is com.ghostnotes.shared.domain.model.GhostContent.Protected) {
                onStatus("Encrypting…")
                return protection.saveEdited(existing, draft)
            }
            return composer.update(existing, draft)
        }
        if (!attachLocation) return composer.create(draft, null)
        val fix = when (val r = currentFix(onStatus)) {
            is AppResult.Ok -> r.value
            is AppResult.Err -> return r
        }
        onStatus("Saving…")
        return composer.create(draft, fix)
    }
}

data class SaveUi(
    val isEdit: Boolean,
    val title: String = "",
    val description: String = "",
    val attachLocation: Boolean = true,
    val loading: Boolean = false,
    val loadError: String? = null,
    val saving: Boolean = false,
    val status: String? = null,
    val error: String? = null,
    val offerSaveWithoutLocation: Boolean = false,
    val savedId: GhostId? = null,
    /** False until the studio has something worth saving (e.g. a photo has been chosen). */
    val contentReady: Boolean = true,
    val dirty: Boolean = false,
) {
    val canSave: Boolean get() = !saving && !loading && loadError == null && contentReady
}

/**
 * Shared behaviour of every studio: title/description/location fields, the object style and saved
 * presets, loading an existing object for editing, and saving with clear progress and errors.
 */
abstract class StudioViewModel(
    objectIdArg: String,
    protected val saver: StudioSaver,
    val type: GhostObjectType,
) : ViewModel() {
    protected val log = Logger.withTag("Studio-${type.storageKey}")
    protected val objectId: GhostId? = objectIdArg.takeIf { it.isNotBlank() }?.let(::GhostId)

    protected val _save = MutableStateFlow(SaveUi(isEdit = objectId != null, attachLocation = saver.attachLocationByDefault, loading = objectId != null))
    val save: StateFlow<SaveUi> = _save.asStateFlow()

    private val _style = MutableStateFlow(ObjectStyle())
    val style: StateFlow<ObjectStyle> = _style.asStateFlow()

    val presets: StateFlow<List<StylePreset>> = saver.presets.observeAll()
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** The object being edited, once loaded. */
    protected var original: GhostObject? = null

    // ── Phase 9: automatic saving ──────────────────────────────────────────────────────────────────────────────
    /** This editing session; its draft is kept under this id until saved or discarded. */
    val draftSession: String = kotlin.uuid.Uuid.random().toString()
    private val revision = MutableStateFlow(0)
    private var protectedEdit = false
    private var lastDraftRevision = -1
    private val draftMutex = kotlinx.coroutines.sync.Mutex()
    /** When the unsaved work was last kept safe on the device (shown in the studio). */
    private val _draftSavedAt = MutableStateFlow<kotlin.time.Instant?>(null)
    val draftSavedAt: StateFlow<kotlin.time.Instant?> = _draftSavedAt.asStateFlow()

    @OptIn(kotlinx.coroutines.FlowPreview::class)
    private fun startAutoSave() {
        val store = saver.drafts ?: return
        store.open(draftSession)
        viewModelScope.launch {
            revision.debounce(AUTOSAVE_DEBOUNCE_MS).collect { autoSaveNow() }
        }
        saver.lifecycle?.let { lc ->
            viewModelScope.launch {
                lc.state.collect { if (it == com.ghostnotes.shared.core.AppLifecycleState.BACKGROUND) autoSaveNow() }
            }
        }
    }

    /** Writes the current draft if something changed since the last one. Safe to call at any time. */
    suspend fun autoSaveNow() {
        val store = saver.drafts ?: return
        if (!saver.autoSave) return
        draftMutex.withLock {
            val s = _save.value
            val rev = revision.value
            if (!s.dirty || s.saving || s.loading || s.loadError != null || !s.contentReady || rev == lastDraftRevision) return
            log.d { "Keeping unsaved work (change $rev)" }
            val title = s.title.trim().ifEmpty { defaultTitle() }
            val draft = withContext(saver.dispatchers.default) { runCatching { buildDraft(title, s.description, _style.value) }.getOrNull() } ?: return
            if (draft !is AppResult.Ok) return
            val r = store.save(draftSession, objectId, draft.value, sealFor = objectId?.takeIf { protectedEdit })
            if (r is AppResult.Ok) { lastDraftRevision = rev; _draftSavedAt.value = Clock.System.now(); log.i { "Unsaved work kept safe (change $rev)" } }
            else log.w { "Unsaved work could not be kept: ${(r as AppResult.Err).error.message}" }
        }
    }

    override fun onCleared() {
        // Leaving the studio normally (saved, nothing changed, or "Discard") removes the draft. A crash or a killed
        // process never gets here, so its draft stays for "Unsaved work".
        saver.drafts?.let { it.discard(draftSession); it.close(draftSession) }
        super.onCleared()
    }

    /** Subclasses call this from their `init`, after their own state exists. */
    protected fun start(defaultStyle: ObjectStyle = ObjectStyle()) {
        _style.value = defaultStyle
        startAutoSave()
        val id = objectId ?: return
        viewModelScope.launch { protectedEdit = saver.isProtected(id) }
        viewModelScope.launch {
            when (val r = saver.load(id)) {
                is AppResult.Err -> _save.update { it.copy(loading = false, loadError = r.error.message) }
                is AppResult.Ok -> {
                    val obj = r.value
                    original = obj
                    _style.value = obj.style
                    _save.update { it.copy(title = obj.title, description = obj.description) }
                    val loaded = runCatching { onLoad(obj) }.getOrElse { AppResult.Err(AppError.Unexpected(it.message ?: "Could not open", it)) }
                    _save.update {
                        if (loaded is AppResult.Err) it.copy(loading = false, loadError = loaded.error.message) else it.copy(loading = false, dirty = false)
                    }
                }
            }
        }
    }

    /** Fill the studio from an existing object. */
    protected abstract suspend fun onLoad(obj: GhostObject): AppResult<Unit>

    /** Build what to save. Runs on a background dispatcher (it may render bitmaps). */
    protected abstract suspend fun buildDraft(title: String, description: String, style: ObjectStyle): AppResult<GhostDraft>

    protected fun markDirty() { _save.update { it.copy(dirty = true, error = null) }; revision.update { it + 1 } }
    protected fun setContentReady(ready: Boolean) = _save.update { it.copy(contentReady = ready) }

    fun onTitle(v: String) { _save.update { it.copy(title = v.take(GhostObject.TITLE_MAX_LENGTH), error = null, dirty = true) }; revision.update { it + 1 } }
    fun onDescription(v: String) { _save.update { it.copy(description = v.take(GhostObject.DESCRIPTION_MAX_LENGTH), error = null, dirty = true) }; revision.update { it + 1 } }
    fun onAttachLocation(v: Boolean) { _save.update { it.copy(attachLocation = v, offerSaveWithoutLocation = false, error = null) } }

    fun setStyle(s: ObjectStyle) { _style.value = s.sanitized(); markDirty() }

    fun savePreset(name: String) = viewModelScope.launch {
        when (val r = saver.presets.save(name, _style.value)) {
            is AppResult.Ok -> _save.update { it.copy(status = "Saved style “${r.value.name}”", error = null) }
            is AppResult.Err -> _save.update { it.copy(error = r.error.message) }
        }
    }

    fun deletePreset(id: String) = viewModelScope.launch { saver.presets.delete(id) }

    fun clearMessage() = _save.update { it.copy(status = null, error = null) }

    fun save(forceWithoutLocation: Boolean = false) {
        val s = _save.value
        if (!s.canSave) return
        viewModelScope.launch {
            _save.update { it.copy(saving = true, error = null, offerSaveWithoutLocation = false, status = "Preparing…") }
            val title = s.title.trim().ifEmpty { defaultTitle() }
            val draft = withContext(saver.dispatchers.default) {
                runCatching { buildDraft(title, s.description, _style.value) }
                    .getOrElse { AppResult.Err(AppError.Unexpected(it.message ?: "Could not prepare the object", it)) }
            }
            val result = when (draft) {
                is AppResult.Err -> draft
                is AppResult.Ok -> saver.save(objectId, draft.value, s.attachLocation && !forceWithoutLocation) { msg -> _save.update { it.copy(status = msg) } }
            }
            when (result) {
                is AppResult.Ok -> {
                    log.i { "Saved ${result.value.id}" }
                    _save.update { it.copy(saving = false, status = null, dirty = false, savedId = result.value.id) }
                    saver.drafts?.discard(draftSession)
                }
                is AppResult.Err -> _save.update {
                    it.copy(
                        saving = false,
                        status = null,
                        error = result.error.message,
                        offerSaveWithoutLocation = objectId == null && (result.error is AppError.Location || result.error is AppError.Permission),
                    )
                }
            }
        }
    }

    companion object { const val AUTOSAVE_DEBOUNCE_MS = 2_500L }

    private fun defaultTitle(): String = "${Presentation.typeLabel(type)} · ${Presentation.dateTime(Clock.System.now())}"
}
