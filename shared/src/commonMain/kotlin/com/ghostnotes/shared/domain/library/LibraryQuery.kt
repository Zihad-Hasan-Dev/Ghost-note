package com.ghostnotes.shared.domain.library

import com.ghostnotes.shared.domain.map.MapQuery
import com.ghostnotes.shared.domain.model.GhostContent
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.model.Photo
import com.ghostnotes.shared.domain.model.RichText
import com.ghostnotes.shared.domain.model.Sticker
import com.ghostnotes.shared.domain.places.GhostCollection
import com.ghostnotes.shared.domain.places.SavedLocation
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.domain.spatial.GeoMath
import com.ghostnotes.shared.domain.spatial.Placement
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/** The library's sections. Type sections, Favourites and Recent leave out archived ghosts unless asked. */
enum class LibrarySection(val type: GhostObjectType? = null) {
    ALL,
    TEXT(GhostObjectType.TEXT),
    HANDWRITING(GhostObjectType.HANDWRITING),
    DRAWINGS(GhostObjectType.DRAWING),
    PHOTOS(GhostObjectType.PHOTO),
    AUDIO(GhostObjectType.AUDIO),
    STICKERS(GhostObjectType.STICKER),
    MODELS(GhostObjectType.MODEL_3D),
    FAVORITES,
    RECENT,
    /** Phase 7: time capsules (drafts, sealed, opened, expired). */
    CAPSULES,
    /** Phase 7: ghosts with visibility mode "Hidden"; they appear in no other section. */
    HIDDEN,
    /** Phase 7: secret and password-protected ghosts. */
    PRIVATE,
    ARCHIVED,
    TRASH,
}

enum class LibrarySort(val storageKey: String) {
    MODIFIED_NEWEST("modified_desc"),
    MODIFIED_OLDEST("modified_asc"),
    CREATED_NEWEST("created_desc"),
    CREATED_OLDEST("created_asc"),
    TITLE_AZ("title_asc"),
    TITLE_ZA("title_desc"),
    TYPE("type"),
    LARGEST("size_desc"),
    RECENT_ACTIVITY("activity_desc"),
    /** From the last known location; ghosts without a location come last. */
    NEAREST("nearest");

    companion object {
        val DEFAULT = MODIFIED_NEWEST
        fun fromStorageKey(key: String?): LibrarySort = entries.firstOrNull { it.storageKey == key } ?: DEFAULT
    }
}

enum class LocationState { ANY, WITH_LOCATION, WITHOUT_LOCATION, PLACED_IN_AR, GPS_ONLY }

enum class DateWindow(val days: Int?) { ANY(null), DAY(1), WEEK(7), MONTH(30), YEAR(365) }

enum class DateField { CREATED, MODIFIED }

/** What the user narrowed the list to. Multi-choice fields match any of the chosen values; empty means "any". */
data class LibraryFilter(
    val types: Set<GhostObjectType> = emptySet(),
    val collections: Set<String> = emptySet(),
    val folderId: String? = null,
    val includeSubfolders: Boolean = true,
    /** Only ghosts that are in no folder. */
    val unfiledOnly: Boolean = false,
    /** Tag keys (lowercase). */
    val tags: Set<String> = emptySet(),
    val labels: Set<String> = emptySet(),
    val favoritesOnly: Boolean = false,
    val location: LocationState = LocationState.ANY,
    /** Ghosts inside any of these saved places. */
    val places: Set<String> = emptySet(),
    val window: DateWindow = DateWindow.ANY,
    val dateField: DateField = DateField.CREATED,
    /** Within this distance of the last known location. Ignored (and reported) when there is no location. */
    val maxDistanceM: Double? = null,
    /** Show archived ghosts too in All, the type sections, Favourites and Recent. */
    val includeArchived: Boolean = false,
) {
    val activeCount: Int
        get() = listOf(
            types.isNotEmpty(), collections.isNotEmpty(), folderId != null || unfiledOnly, tags.isNotEmpty(), labels.isNotEmpty(),
            favoritesOnly, location != LocationState.ANY, places.isNotEmpty(), window != DateWindow.ANY, maxDistanceM != null, includeArchived,
        ).count { it }

    val isEmpty: Boolean get() = activeCount == 0
}

/** One ghost with everything the library shows, filters, sorts and searches by. */
data class LibraryEntry(
    val obj: GhostObject,
    val coordinate: GeoCoordinate? = null,
    val accuracyM: Double? = null,
    val placedInAr: Boolean = false,
    val folderId: String? = null,
    val collectionIds: Set<String> = emptySet(),
    val tags: List<String> = emptyList(),
    val labelIds: Set<String> = emptySet(),
    val fileCount: Int = 0,
    val storageBytes: Long = 0,
    /** The smallest saved place the ghost is inside, if any. */
    val placeId: String? = null,
) {
    val id: GhostId get() = obj.id
}

/** Names of the user's organisation, to show and search entries by. */
data class LibraryCatalog(
    val collections: List<GhostCollection> = emptyList(),
    val folders: List<GhostFolder> = emptyList(),
    val labels: List<GhostLabel> = emptyList(),
    val places: List<SavedLocation> = emptyList(),
) {
    val collectionById: Map<String, GhostCollection> = collections.associateBy { it.id }
    val folderById: Map<String, GhostFolder> = folders.associateBy { it.id }
    val labelById: Map<String, GhostLabel> = labels.associateBy { it.id }
    val placeById: Map<String, SavedLocation> = places.associateBy { it.id }
}

enum class SearchField(val weight: Int) {
    TITLE(10), TAG(8), COLLECTION(6), FOLDER(6), LABEL(6), LOCATION(6), TYPE(5), DESCRIPTION(4), CONTENT(3)
}

/** Why an entry matched a search: shown under it ("Tag: poem"). */
data class SearchMatch(val field: SearchField, val text: String)

data class LibraryHit(val entry: LibraryEntry, val matches: List<SearchMatch> = emptyList(), val score: Int = 0, val distanceM: Double? = null)

object LibraryIndex {
    /** Joins objects with their placements, organisation and stored files. */
    fun build(
        objects: List<GhostObject>,
        placements: List<Placement>,
        folderOf: Map<GhostId, String>,
        collectionsOf: Map<GhostId, Set<String>>,
        tagsOf: Map<GhostId, List<String>>,
        labelsOf: Map<GhostId, Set<String>>,
        facts: List<MediaFact>,
        places: List<SavedLocation>,
    ): List<LibraryEntry> {
        val placementOf = placements.groupBy { it.objectId }.mapValues { (_, v) -> v.first() }
        val filesOf = facts.groupBy { it.objectId }
        return objects.map { o ->
            val p = placementOf[o.id]
            val files = filesOf[o.id].orEmpty()
            LibraryEntry(
                obj = o,
                coordinate = p?.geo?.coordinate,
                accuracyM = p?.geo?.horizontalAccuracyM,
                placedInAr = p?.hasSpatialData == true,
                folderId = folderOf[o.id],
                collectionIds = collectionsOf[o.id].orEmpty(),
                tags = tagsOf[o.id].orEmpty(),
                labelIds = labelsOf[o.id].orEmpty(),
                fileCount = files.size,
                storageBytes = files.sumOf { it.sizeBytes },
                placeId = p?.geo?.coordinate?.let { c -> MapQuery.placeAt(c, places)?.id },
            )
        }
    }
}

object LibraryEngine {
    val RECENT_WINDOW = 30.days

    fun inSection(e: LibraryEntry, section: LibrarySection, now: Instant, includeArchived: Boolean = false): Boolean {
        val o = e.obj
        val hiddenMode = o.special.visibility.mode == com.ghostnotes.shared.domain.special.VisibilityMode.HIDDEN
        return when (section) {
            LibrarySection.TRASH -> o.isTrashed
            LibrarySection.ARCHIVED -> !o.isTrashed && o.isArchived
            LibrarySection.HIDDEN -> !o.isTrashed && hiddenMode
            LibrarySection.CAPSULES -> !o.isTrashed && o.special.capsule != null
            LibrarySection.PRIVATE -> !o.isTrashed && (o.special.secret != null || o.isProtected)
            else -> !o.isTrashed && !hiddenMode && (includeArchived || !o.isArchived) && when (section) {
                LibrarySection.ALL -> true
                LibrarySection.FAVORITES -> o.isFavorite
                LibrarySection.RECENT -> o.lastActivityAt >= now - RECENT_WINDOW
                else -> o.type == section.type
            }
        }
    }

    fun counts(entries: List<LibraryEntry>, now: Instant, excluded: Set<GhostId> = emptySet()): Map<LibrarySection, Int> =
        LibrarySection.entries.associateWith { s -> entries.count { it.id !in excluded && inSection(it, s, now) } }

    /** Recent and Trash have their own natural order; elsewhere the user's choice applies. */
    fun effectiveSort(section: LibrarySection, chosen: LibrarySort): LibrarySort? = when (section) {
        LibrarySection.RECENT -> LibrarySort.RECENT_ACTIVITY
        LibrarySection.TRASH -> null // most recently deleted first
        else -> chosen
    }

    fun matchesFilter(e: LibraryEntry, f: LibraryFilter, catalog: LibraryCatalog, here: GeoCoordinate?, now: Instant): Boolean {
        val o = e.obj
        if (f.types.isNotEmpty() && o.type !in f.types) return false
        if (f.collections.isNotEmpty() && e.collectionIds.none { it in f.collections }) return false
        if (f.unfiledOnly && e.folderId != null) return false
        if (f.folderId != null) {
            val folder = e.folderId ?: return false
            if (f.includeSubfolders) {
                if (folder != f.folderId && FolderTree.path(folder, catalog.folderById).none { it.id == f.folderId }) return false
            } else if (folder != f.folderId) return false
        }
        if (f.tags.isNotEmpty() && e.tags.none { Tags.key(it) in f.tags }) return false
        if (f.labels.isNotEmpty() && e.labelIds.none { it in f.labels }) return false
        if (f.favoritesOnly && !o.isFavorite) return false
        when (f.location) {
            LocationState.ANY -> Unit
            LocationState.WITH_LOCATION -> if (e.coordinate == null) return false
            LocationState.WITHOUT_LOCATION -> if (e.coordinate != null) return false
            LocationState.PLACED_IN_AR -> if (!e.placedInAr) return false
            LocationState.GPS_ONLY -> if (e.coordinate == null || e.placedInAr) return false
        }
        if (f.places.isNotEmpty()) {
            val c = e.coordinate ?: return false
            if (f.places.mapNotNull(catalog.placeById::get).none { it.contains(c) }) return false
        }
        f.window.days?.let { d ->
            val t = if (f.dateField == DateField.CREATED) o.createdAt else o.updatedAt
            if (t < now - d.days) return false
        }
        if (f.maxDistanceM != null && here != null) {
            val c = e.coordinate ?: return false
            if (GeoMath.distanceMeters(here, c) > f.maxDistanceM) return false
        }
        return true
    }

    /**
     * The list a section shows: section → filter → search → order. With a search, the best matches
     * come first and [sort] orders equal matches.
     */
    fun query(
        entries: List<LibraryEntry>,
        section: LibrarySection,
        search: String,
        filter: LibraryFilter,
        sort: LibrarySort,
        catalog: LibraryCatalog,
        here: GeoCoordinate?,
        now: Instant,
        /** Phase 7: ghosts the user cannot see right now (members of locked collections). */
        excluded: Set<GhostId> = emptySet(),
    ): List<LibraryHit> {
        val tokens = LibrarySearch.tokens(search)
        val hits = ArrayList<LibraryHit>()
        for (e in entries) {
            if (e.id in excluded) continue
            if (!inSection(e, section, now, filter.includeArchived)) continue
            if (!matchesFilter(e, filter, catalog, here, now)) continue
            val distance = if (here != null && e.coordinate != null) GeoMath.distanceMeters(here, e.coordinate) else null
            if (tokens.isEmpty()) {
                hits += LibraryHit(e, distanceM = distance)
            } else {
                val m = LibrarySearch.match(e, tokens, catalog, now.toEpochMilliseconds()) ?: continue
                hits += LibraryHit(e, m.second, m.first, distance)
            }
        }
        val order = comparator(effectiveSort(section, sort), here != null)
        return if (tokens.isEmpty()) hits.sortedWith(order) else hits.sortedWith(compareByDescending<LibraryHit> { it.score }.then(order))
    }

    private fun comparator(sort: LibrarySort?, haveLocation: Boolean): Comparator<LibraryHit> {
        val byId = compareBy<LibraryHit> { it.entry.obj.id.value }
        val main: Comparator<LibraryHit> = when (sort) {
            null -> compareByDescending { it.entry.obj.trashedAt }
            LibrarySort.MODIFIED_NEWEST -> compareByDescending { it.entry.obj.updatedAt }
            LibrarySort.MODIFIED_OLDEST -> compareBy { it.entry.obj.updatedAt }
            LibrarySort.CREATED_NEWEST -> compareByDescending { it.entry.obj.createdAt }
            LibrarySort.CREATED_OLDEST -> compareBy { it.entry.obj.createdAt }
            LibrarySort.TITLE_AZ -> compareBy { it.entry.obj.title.lowercase() }
            LibrarySort.TITLE_ZA -> compareByDescending { it.entry.obj.title.lowercase() }
            LibrarySort.TYPE -> compareBy<LibraryHit> { it.entry.obj.type.ordinal }.thenBy { it.entry.obj.title.lowercase() }
            LibrarySort.LARGEST -> compareByDescending { it.entry.storageBytes }
            LibrarySort.RECENT_ACTIVITY -> compareByDescending { it.entry.obj.lastActivityAt }
            LibrarySort.NEAREST ->
                if (!haveLocation) compareByDescending { it.entry.obj.updatedAt }
                else compareBy<LibraryHit> { it.distanceM == null }.thenBy { it.distanceM ?: 0.0 }
        }
        return main.then(compareByDescending<LibraryHit> { it.entry.obj.updatedAt }).then(byId)
    }
}

/**
 * Search over titles, descriptions, note text, tags, collections, folders, labels, object types and
 * saved places. Every word of the query must match somewhere ("rooftop poem" finds a ghost titled
 * "Rooftop" tagged "poem"). `#word` matches tags only. Quotes keep a phrase together.
 */
object LibrarySearch {
    data class Token(val text: String, val tagOnly: Boolean)

    fun tokens(query: String): List<Token> {
        val out = ArrayList<Token>()
        Regex("\"([^\"]+)\"|(\\S+)").findAll(query.trim()).forEach { m ->
            val phrase = m.groupValues[1].ifEmpty { m.groupValues[2] }.lowercase().trim()
            if (phrase.isEmpty()) return@forEach
            if (phrase.startsWith("#")) {
                val t = phrase.trimStart('#')
                if (t.isNotEmpty()) out += Token(t, tagOnly = true)
            } else out += Token(phrase, tagOnly = false)
        }
        return out
    }

    /** Words that find ghosts by kind ("photo", "voice", "sketch"). */
    val typeWords: Map<GhostObjectType, List<String>> = mapOf(
        GhostObjectType.TEXT to listOf("text", "note", "text note"),
        GhostObjectType.HANDWRITING to listOf("handwriting", "handwritten", "writing", "ink"),
        GhostObjectType.DRAWING to listOf("drawing", "sketch", "painting", "art"),
        GhostObjectType.PHOTO to listOf("photo", "picture", "image", "camera"),
        GhostObjectType.AUDIO to listOf("audio", "voice", "recording", "sound"),
        GhostObjectType.STICKER to listOf("sticker", "decoration"),
        GhostObjectType.MODEL_3D to listOf("3d", "3d object", "model", "shape"),
    )

    /** Text the ghost itself carries, beyond its title and description. */
    fun contentText(c: GhostContent): String = when (c) {
        is RichText -> c.text
        is GhostContent.PlainText -> c.text
        is Photo -> c.caption
        is Sticker -> c.label
        else -> ""
    }

    /** 3 = the whole field, 2 = a word starts with it, 1 = inside a word, null = no match. */
    internal fun quality(text: String, q: String): Int? {
        if (text.isEmpty()) return null
        val t = text.lowercase()
        if (t == q) return 3
        var i = t.indexOf(q)
        if (i < 0) return null
        var best = 1
        while (i >= 0) {
            if (i == 0 || !t[i - 1].isLetterOrDigit()) { best = 2; break }
            i = t.indexOf(q, i + 1)
        }
        return best
    }

    /** Score and reasons, or null if some word of the query matches nothing. */
    fun match(e: LibraryEntry, tokens: List<Token>, catalog: LibraryCatalog, nowMs: Long = kotlin.time.Clock.System.now().toEpochMilliseconds()): Pair<Int, List<SearchMatch>>? {
        val o = e.obj
        // Phase 7: a sealed capsule, a locked or a secret ghost is found by its title and organisation only.
        val covered = com.ghostnotes.shared.domain.special.Concealments.hidesText(o, nowMs)
        val fields = buildList {
            add(SearchField.TITLE to com.ghostnotes.shared.domain.special.Concealments.displayTitle(o))
            e.tags.forEach { add(SearchField.TAG to it) }
            e.collectionIds.mapNotNull { catalog.collectionById[it]?.name }.forEach { add(SearchField.COLLECTION to it) }
            FolderTree.path(e.folderId, catalog.folderById).forEach { add(SearchField.FOLDER to it.name) }
            e.labelIds.mapNotNull { catalog.labelById[it]?.name }.forEach { add(SearchField.LABEL to it) }
            e.placeId?.let(catalog.placeById::get)?.let { p ->
                add(SearchField.LOCATION to p.label)
                if (p.description.isNotBlank()) add(SearchField.LOCATION to p.description)
            }
            typeWords[o.type]?.forEach { add(SearchField.TYPE to it) }
            if (!covered && o.description.isNotBlank()) add(SearchField.DESCRIPTION to o.description)
            if (!covered) contentText(o.content).takeIf { it.isNotBlank() }?.let { add(SearchField.CONTENT to it) }
        }
        var score = 0
        val reasons = LinkedHashSet<SearchMatch>()
        for (tok in tokens) {
            var best: Pair<Int, SearchMatch>? = null
            for ((field, text) in fields) {
                if (tok.tagOnly && field != SearchField.TAG) continue
                val q = quality(text, tok.text) ?: continue
                if (tok.tagOnly && q < 2) continue
                // Type words only count as whole words ("art" must not match "start").
                if (field == SearchField.TYPE && q < 2) continue
                val s = field.weight * q
                if (best == null || s > best.first) best = s to SearchMatch(field, if (field == SearchField.TYPE) typeLabelFor(o.type) else snippet(text, tok.text))
            }
            val b = best ?: return null
            score += b.first
            reasons += b.second
        }
        return score to reasons.toList()
    }

    private fun typeLabelFor(t: GhostObjectType) = typeWords[t]?.first() ?: t.storageKey

    /** The matching part of a long text, with a little context. */
    internal fun snippet(text: String, q: String, radius: Int = 24): String {
        if (text.length <= 60) return text.replace('\n', ' ')
        val i = text.lowercase().indexOf(q).coerceAtLeast(0)
        val start = (i - radius).coerceAtLeast(0)
        val end = (i + q.length + radius).coerceAtMost(text.length)
        return (if (start > 0) "…" else "") + text.substring(start, end).replace('\n', ' ').trim() + (if (end < text.length) "…" else "")
    }
}
