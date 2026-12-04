package com.ghostnotes.ui.feature.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.library.DuplicateFinder
import com.ghostnotes.shared.domain.library.FolderRepository
import com.ghostnotes.shared.domain.library.GhostFolder
import com.ghostnotes.shared.domain.library.GhostLabel
import com.ghostnotes.shared.domain.library.LabelColor
import com.ghostnotes.shared.domain.library.LabelRepository
import com.ghostnotes.shared.domain.library.LibraryCatalog
import com.ghostnotes.shared.domain.library.LibraryEngine
import com.ghostnotes.shared.domain.library.LibraryEntry
import com.ghostnotes.shared.domain.library.LibraryFilter
import com.ghostnotes.shared.domain.library.LibraryHit
import com.ghostnotes.shared.domain.library.LibraryIndex
import com.ghostnotes.shared.domain.library.LibraryRepository
import com.ghostnotes.shared.domain.library.LibrarySection
import com.ghostnotes.shared.domain.library.LibrarySort
import com.ghostnotes.shared.domain.library.MediaFact
import com.ghostnotes.shared.domain.library.TagInfo
import com.ghostnotes.shared.domain.library.TagRepository
import com.ghostnotes.shared.domain.library.Tags
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.places.CollectionRepository
import com.ghostnotes.shared.domain.places.GhostCollection
import com.ghostnotes.shared.domain.places.SavedLocation
import com.ghostnotes.shared.domain.places.SavedLocationRepository
import com.ghostnotes.shared.domain.repository.PlacementRepository
import com.ghostnotes.shared.domain.repository.SettingsRepository
import com.ghostnotes.shared.domain.spatial.GeoFix
import com.ghostnotes.shared.domain.spatial.Placement
import com.ghostnotes.shared.platform.AppPermission
import com.ghostnotes.shared.platform.LocationProvider
import com.ghostnotes.shared.platform.PermissionController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.time.Clock

/** What a library screen shows: the whole library, or one folder, collection, tag or label. */
enum class LibraryScopeKind(val key: String) {
    ALL("all"), FOLDER("folder"), COLLECTION("collection"), TAG("tag"), LABEL("label");

    companion object { fun fromKey(k: String): LibraryScopeKind = entries.firstOrNull { it.key == k } ?: ALL }
}

data class LibraryControls(
    val section: LibrarySection = LibrarySection.ALL,
    val query: String = "",
    val filter: LibraryFilter = LibraryFilter(),
)

/** Everything a library screen draws. */
data class LibraryUi(
    val loading: Boolean = true,
    val error: String? = null,
    val controls: LibraryControls = LibraryControls(),
    val sort: LibrarySort = LibrarySort.DEFAULT,
    val grid: Boolean = false,
    val hits: List<LibraryHit> = emptyList(),
    val counts: Map<LibrarySection, Int> = emptyMap(),
    val catalog: LibraryCatalog = LibraryCatalog(),
    val tags: List<TagInfo> = emptyList(),
    val selection: Set<GhostId> = emptySet(),
    val here: GeoFix? = null,
    /** Ghosts in this scope, in any section (for the scope header). */
    val scopeTotal: Int = 0,
    /** For a folder: its direct subfolders and the path down to it. */
    val subfolders: List<Pair<GhostFolder, Int>> = emptyList(),
    val folderPath: List<GhostFolder> = emptyList(),
    val scopeMissing: Boolean = false,
    val entries: List<LibraryEntry> = emptyList(),
    /** Phase 7: this collection is locked and has not been unlocked in this session. */
    val scopeLocked: Boolean = false,
    val scopeLockHint: String = "",
) {
    val selecting: Boolean get() = selection.isNotEmpty()
}

data class LibraryNotice(val text: String, val isError: Boolean = false, val undo: (suspend () -> Unit)? = null)

private data class LibraryData(val entries: List<LibraryEntry>, val facts: List<MediaFact>, val places: List<SavedLocation>)

class LibraryViewModel(
    scopeKey: String,
    val scopeId: String,
    private val library: LibraryRepository,
    placements: PlacementRepository,
    private val collections: CollectionRepository,
    private val folders: FolderRepository,
    private val tags: TagRepository,
    private val labels: LabelRepository,
    places: SavedLocationRepository,
    private val settings: SettingsRepository,
    private val location: LocationProvider,
    private val permissions: PermissionController,
    /** Phase 7: locked collections. */
    private val locks: com.ghostnotes.shared.domain.special.CollectionLockService? = null,
    /** Phase 9: opening locked collections with biometrics. */
    val biometrics: com.ghostnotes.shared.domain.security.ProtectedBiometrics? = null,
) : ViewModel(), OrganizeActions {
    fun scopeBiometricLabel(): String? = biometrics?.takeIf { it.available && it.collectionEnabled(scopeId) }?.label

    fun unlockScopeWithBiometrics() = viewModelScope.launch {
        val r = biometrics?.openCollection(scopeId) ?: return@launch
        _lockError.value = (r as? AppResult.Err)?.error?.message?.takeIf { it != "Cancelled" }
    }

    private val _scopeBio = MutableStateFlow(false)
    val scopeBiometricOn: StateFlow<Boolean> = _scopeBio.asStateFlow()
    fun refreshScopeBiometric() { _scopeBio.value = biometrics?.collectionEnabled(scopeId) == true }
    fun setScopeBiometric(on: Boolean) = viewModelScope.launch {
        val b = biometrics ?: return@launch
        val r = if (on) b.enableForCollection(scopeId) else b.disableForCollection(scopeId)
        refreshScopeBiometric()
        _lockError.value = (r as? AppResult.Err)?.error?.message?.takeIf { it != "Cancelled" }
    }

    val scope: LibraryScopeKind = LibraryScopeKind.fromKey(scopeKey)
    private val organizer = Organizer(collections, folders, tags, labels)

    private val controls = MutableStateFlow(LibraryControls())
    private val selection = MutableStateFlow<Set<GhostId>>(emptySet())
    /** The selection itself, shown at once (the list in [ui] is recomputed off the main thread and may lag). */
    val selectedIds: StateFlow<Set<GhostId>> = selection.asStateFlow()
    private val here = MutableStateFlow<GeoFix?>(null)
    private val _notice = MutableStateFlow<LibraryNotice?>(null)
    val notice: StateFlow<LibraryNotice?> = _notice.asStateFlow()

    @Suppress("UNCHECKED_CAST")
    private val data: Flow<LibraryData> = combine(
        listOf(
            library.observeAllObjects(), placements.observeAll(), folders.observeMemberships(), collections.observeMemberships(),
            tags.observeTags(), labels.observeMemberships(), library.observeMediaFacts(), places.observeAll(),
        ),
    ) { a ->
        val facts = a[6] as List<MediaFact>
        val placeList = a[7] as List<SavedLocation>
        LibraryData(
            LibraryIndex.build(
                objects = a[0] as List<GhostObject>,
                placements = a[1] as List<Placement>,
                folderOf = a[2] as Map<GhostId, String>,
                collectionsOf = a[3] as Map<GhostId, Set<String>>,
                tagsOf = a[4] as Map<GhostId, List<String>>,
                labelsOf = a[5] as Map<GhostId, Set<String>>,
                facts = facts,
                places = placeList,
            ),
            facts,
            placeList,
        )
    }.flowOn(Dispatchers.Default)

    private val catalog: Flow<LibraryCatalog> = combine(collections.observeAll(), folders.observeAll(), labels.observeAll(), places.observeAll()) { c, f, l, p ->
        LibraryCatalog(c, f, l, p)
    }

    /** The scope as a filter that the user's own filter is added to. */
    private fun scoped(f: LibraryFilter, query: String): LibraryFilter = when (scope) {
        LibraryScopeKind.ALL -> f
        // Browsing a folder shows what is directly in it (subfolders are listed above); a search looks inside them too.
        LibraryScopeKind.FOLDER -> f.copy(folderId = scopeId, includeSubfolders = query.isNotBlank(), unfiledOnly = false)
        LibraryScopeKind.COLLECTION -> f.copy(collections = setOf(scopeId))
        LibraryScopeKind.TAG -> f.copy(tags = setOf(scopeId))
        LibraryScopeKind.LABEL -> f.copy(labels = setOf(scopeId))
    }

    private val privacy = combine(
        locks?.hiddenMembers ?: kotlinx.coroutines.flow.flowOf(emptySet()),
        locks?.closedCollections ?: kotlinx.coroutines.flow.flowOf(emptySet()),
        // Capsules open and rules change with time: re-sort into sections every half minute.
        kotlinx.coroutines.flow.flow { while (true) { emit(Unit); kotlinx.coroutines.delay(30_000) } },
    ) { hidden, closed, _ -> hidden to closed }

    val ui: StateFlow<LibraryUi> = combine(
        combine(data, catalog, tags.observeAll(), privacy) { d, c, t, p -> listOf(d, c, t, p) },
        controls, settings.settings, here,
    ) { quad, ctl, s, fix ->
        val d = quad[0] as LibraryData
        val cat = quad[1] as LibraryCatalog
        @Suppress("UNCHECKED_CAST") val tagList = quad[2] as List<TagInfo>
        @Suppress("UNCHECKED_CAST") val (hiddenMembers, closed) = quad[3] as Pair<Set<GhostId>, Set<String>>
        val now = Clock.System.now()
        val scopeLocked = scope == LibraryScopeKind.COLLECTION && scopeId in closed
        // In an unlocked collection its own members are shown; everywhere else members of closed locked collections are left out.
        val excluded = when {
            scopeLocked -> d.entries.mapTo(HashSet()) { it.id }
            else -> hiddenMembers
        }
        val filter = scoped(ctl.filter, ctl.query)
        val section = if (scope == LibraryScopeKind.ALL) ctl.section else LibrarySection.ALL
        val hits = LibraryEngine.query(d.entries, section, ctl.query, filter, s.librarySort, cat, fix?.coordinate, now, excluded)
        val inScope = if (scope == LibraryScopeKind.ALL) d.entries.filter { it.id !in excluded } else d.entries.filter {
            !it.obj.isTrashed && LibraryEngine.matchesFilter(it, scoped(LibraryFilter(includeArchived = true), "x"), cat, null, now)
        }
        val folderPath = if (scope == LibraryScopeKind.FOLDER) com.ghostnotes.shared.domain.library.FolderTree.path(scopeId, cat.folderById) else emptyList()
        LibraryUi(
            loading = false,
            controls = ctl.copy(section = section),
            sort = s.librarySort,
            grid = s.libraryGrid,
            hits = hits,
            counts = if (scope == LibraryScopeKind.ALL) LibraryEngine.counts(d.entries, now, excluded) else emptyMap(),
            catalog = cat,
            tags = tagList,
            // The selection is not part of this (slow) state: the screen combines it from [selectedIds].
            here = fix,
            scopeTotal = if (scopeLocked) 0 else inScope.count { it.id !in excluded },
            scopeLocked = scopeLocked,
            scopeLockHint = if (scopeLocked) cat.collectionById[scopeId]?.lock?.hint.orEmpty() else "",
            subfolders = if (scope == LibraryScopeKind.FOLDER) cat.folders.filter { it.parentId == scopeId }.sortedBy { it.name.lowercase() }.map { f ->
                f to inScopeCount(d.entries, f.id, cat)
            } else emptyList(),
            folderPath = folderPath,
            scopeMissing = when (scope) {
                LibraryScopeKind.ALL -> false
                LibraryScopeKind.FOLDER -> scopeId !in cat.folderById
                LibraryScopeKind.COLLECTION -> scopeId !in cat.collectionById
                LibraryScopeKind.LABEL -> scopeId !in cat.labelById
                LibraryScopeKind.TAG -> tagList.none { it.key == scopeId }
            },
            entries = d.entries,
        )
    }
        .flowOn(Dispatchers.Default)
        .catch { emit(LibraryUi(loading = false, error = it.message ?: "Could not load your library")) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LibraryUi())

    private val _lockError = MutableStateFlow<String?>(null)
    val lockError: StateFlow<String?> = _lockError.asStateFlow()

    /** Opens this locked collection for the session (Phase 7). */
    fun unlockScope(password: String) = viewModelScope.launch {
        val r = locks?.unlock(scopeId, password) ?: return@launch
        _lockError.value = (r as? AppResult.Err)?.error?.message
    }

    fun lockScope() { locks?.close(scopeId) }

    /** How many duplicate groups the Duplicates screen would show. */
    val duplicateGroups: StateFlow<Int> = combine(data, library.observeDismissedDuplicates()) { d, dismissed ->
        DuplicateFinder.find(d.entries, d.facts, dismissed).size
    }.flowOn(Dispatchers.Default).catch { emit(0) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    private fun inScopeCount(entries: List<LibraryEntry>, folderId: String, cat: LibraryCatalog): Int {
        val sub = com.ghostnotes.shared.domain.library.FolderTree.subtree(folderId, cat.folders)
        return entries.count { !it.obj.isTrashed && it.folderId in sub }
    }

    init {
        refreshLocation()
    }

    /** The last known location (no GPS is started), for "Nearest first" and the distance filter. */
    fun refreshLocation() = viewModelScope.launch {
        if (permissions.status(AppPermission.LOCATION).isGranted) here.value = runCatching { location.lastKnown() }.getOrNull()
    }

    // Controls ---------------------------------------------------------------------------------------

    fun setSection(s: LibrarySection) { controls.value = controls.value.copy(section = s); selection.value = emptySet() }
    fun setQuery(q: String) { controls.value = controls.value.copy(query = q.take(200)); selection.value = emptySet() }
    fun setFilter(f: LibraryFilter) {
        if (f.maxDistanceM != null && here.value == null) refreshLocation()
        controls.value = controls.value.copy(filter = f)
        selection.value = emptySet()
    }
    fun clearFilters() { controls.value = controls.value.copy(filter = LibraryFilter()); selection.value = emptySet() }
    fun setSort(s: LibrarySort) = viewModelScope.launch {
        if (s == LibrarySort.NEAREST) refreshLocation()
        settings.update { it.copy(librarySort = s) }
    }
    fun setGrid(grid: Boolean) = viewModelScope.launch { settings.update { it.copy(libraryGrid = grid) } }

    // Selection --------------------------------------------------------------------------------------

    fun toggleSelected(id: GhostId) { selection.value = selection.value.let { if (id in it) it - id else it + id } }
    fun selectAll() { selection.value = ui.value.hits.mapTo(LinkedHashSet()) { it.entry.id } }
    fun clearSelection() { selection.value = emptySet() }

    /**
     * Read straight from the selection, not from [ui] (which is computed off the main thread and can lag):
     * a quick tap right after a long-press must add to the selection, never open the ghost.
     */
    fun isSelecting(): Boolean = selection.value.isNotEmpty()
    /** Changing section, search or filters clears the selection, so it only ever holds ghosts on screen. */
    private fun selected(): Set<GhostId> = selection.value

    fun clearNotice() { _notice.value = null }

    fun undo() {
        val u = _notice.value?.undo ?: return
        _notice.value = null
        viewModelScope.launch { u() }
    }

    private fun count(n: Int) = LibraryText.ghosts(n)

    private fun bulk(action: suspend (Set<GhostId>) -> AppResult<*>, done: (Int) -> String, undo: (suspend (Set<GhostId>) -> Unit)? = null, keepSelection: Boolean = false) {
        val ids = selected()
        if (ids.isEmpty()) return
        viewModelScope.launch {
            _notice.value = when (val r = action(ids)) {
                is AppResult.Ok -> LibraryNotice(done(ids.size), undo = undo?.let { u -> { u(ids) } })
                is AppResult.Err -> LibraryNotice(r.error.message, isError = true)
            }
            if (!keepSelection) selection.value = emptySet()
        }
    }

    fun favorite(on: Boolean) = bulk({ library.setFavorite(it, on) }, { if (on) "Added ${count(it)} to favourites" else "Removed ${count(it)} from favourites" }, keepSelection = false)

    fun archive(on: Boolean) = bulk(
        { library.setArchived(it, on) },
        { if (on) "Archived ${count(it)}" else "Moved ${count(it)} out of the archive" },
        undo = { ids -> library.setArchived(ids, !on) },
    )

    fun trash() = bulk({ library.moveToTrash(it) }, { "Moved ${count(it)} to the trash" }, undo = { ids -> library.restore(ids) })

    fun restore() = bulk({ library.restore(it) }, { "Restored ${count(it)}" })

    fun deletePermanently() = bulk({ library.deletePermanently(it) }, { "Deleted ${count(it)} permanently" })

    fun emptyTrash() = viewModelScope.launch {
        _notice.value = when (val r = library.emptyTrash()) {
            is AppResult.Ok -> LibraryNotice(if (r.value == 0) "The trash is already empty" else "Deleted ${count(r.value)} permanently")
            is AppResult.Err -> LibraryNotice(r.error.message, isError = true)
        }
        selection.value = emptySet()
    }

    // Organise (the picker works on the selection) -----------------------------------------------------

    fun organizeData(state: LibraryUi): OrganizeData = OrganizeData(
        targets = state.entries.filter { it.id in state.selection },
        collections = state.catalog.collections,
        folders = state.catalog.folders,
        labels = state.catalog.labels,
        allTags = state.tags,
    )

    private fun organize(block: suspend (Set<GhostId>) -> Organizer.Outcome) {
        val ids = selected()
        if (ids.isEmpty()) return
        viewModelScope.launch { block(ids).let { _notice.value = LibraryNotice(it.text, it.isError) } }
    }

    override fun setCollection(c: GhostCollection, add: Boolean) = organize { organizer.setCollection(it, c, add) }
    override fun createCollection(name: String) = organize { organizer.createCollection(it, name) }
    override fun setFolder(folder: GhostFolder?) = organize { organizer.setFolder(it, folder) }
    override fun createFolder(name: String) = organize { organizer.createFolder(it, name, if (scope == LibraryScopeKind.FOLDER) scopeId else null) }
    override fun addTags(input: String) = organize { organizer.addTags(it, input) }
    override fun removeTag(tag: String) = organize { organizer.removeTag(it, tag) }
    override fun setLabel(label: GhostLabel, on: Boolean) = organize { organizer.setLabel(it, label, on) }
    override fun createLabel(name: String, color: LabelColor) = organize { organizer.createLabel(it, name, color) }

    // Scope management (folder screens) ----------------------------------------------------------------

    private fun say(r: AppResult<*>, ok: String) {
        _notice.value = when (r) {
            is AppResult.Ok -> LibraryNotice(ok)
            is AppResult.Err -> LibraryNotice(r.error.message, isError = true)
        }
    }

    fun createSubfolder(name: String) = viewModelScope.launch { say(folders.create(name, scopeId.takeIf { scope == LibraryScopeKind.FOLDER }), "Folder created") }

    /** Removes the scope's own grouping from the selected ghosts ("Remove from collection"). */
    fun removeFromScope() {
        when (scope) {
            LibraryScopeKind.COLLECTION -> bulk({ collections.setMembers(scopeId, it, false) }, { "Removed ${count(it)} from this collection" })
            LibraryScopeKind.FOLDER -> {
                val parent = ui.value.folderPath.dropLast(1).lastOrNull()?.id
                bulk({ folders.setFolder(it, parent) }, { "Moved ${count(it)} out of this folder" })
            }
            LibraryScopeKind.TAG -> {
                val tag = ui.value.tags.firstOrNull { it.key == scopeId }?.tag ?: scopeId
                bulk({ tags.remove(it, tag) }, { "Removed #$tag from ${count(it)}" })
            }
            LibraryScopeKind.LABEL -> bulk({ labels.set(it, scopeId, false) }, { "Removed the label from ${count(it)}" })
            LibraryScopeKind.ALL -> Unit
        }
    }

    /** The scope's display name. */
    fun scopeTitle(state: LibraryUi): String = when (scope) {
        LibraryScopeKind.ALL -> "Library"
        LibraryScopeKind.FOLDER -> state.catalog.folderById[scopeId]?.name ?: "Folder"
        LibraryScopeKind.COLLECTION -> state.catalog.collectionById[scopeId]?.name ?: "Collection"
        LibraryScopeKind.TAG -> "#" + (state.tags.firstOrNull { it.key == scopeId }?.tag ?: scopeId)
        LibraryScopeKind.LABEL -> state.catalog.labelById[scopeId]?.name ?: "Label"
    }

    companion object {
        fun tagScopeId(tag: String): String = Tags.key(tag)
    }
}
