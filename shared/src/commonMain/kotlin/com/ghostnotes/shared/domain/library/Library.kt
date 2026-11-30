package com.ghostnotes.shared.domain.library

import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.model.MediaKind
import kotlinx.coroutines.flow.Flow
import kotlin.time.Instant

/**
 * Where a ghost lives in the library. A ghost is in at most one folder (or none: "unfiled"), and
 * folders nest. Collections, labels and tags are the many-to-many ways of grouping; a folder is the
 * one home.
 */
data class GhostFolder(
    val id: String,
    val name: String,
    val parentId: String?,
    val createdAt: Instant,
    val updatedAt: Instant,
) {
    companion object {
        const val NAME_MAX = 60
        /** Folders can be nested this deep (a top-level folder has depth 1). */
        const val MAX_DEPTH = 6
    }
}

/** The colours a label can have. Stored by [storageKey]; unknown keys read as [MOSS]. */
enum class LabelColor(val storageKey: String, val argb: Long) {
    MOSS("moss", 0xFF8EB89D),
    SKY("sky", 0xFF8FB3C9),
    AMBER("amber", 0xFFD8B46C),
    ROSE("rose", 0xFFE0877C),
    VIOLET("violet", 0xFFB39DDB),
    TEAL("teal", 0xFF6FC2B8),
    SAND("sand", 0xFFCDB89A),
    SLATE("slate", 0xFF8C9FA8);

    companion object {
        fun fromStorageKey(key: String?): LabelColor = entries.firstOrNull { it.storageKey == key } ?: MOSS
    }
}

/** A coloured marker the user defines ("Important", "To revisit") and puts on ghosts. */
data class GhostLabel(
    val id: String,
    val name: String,
    val color: LabelColor,
    val createdAt: Instant,
    val memberCount: Long = 0,
) {
    companion object { const val NAME_MAX = 40 }
}

/** A tag in use, with how many ghosts outside the trash carry it. [key] is the case-insensitive identity. */
data class TagInfo(val key: String, val tag: String, val count: Long)

/** Rules for tags: trimmed, single spaces, no leading '#', no commas, 1–[MAX_LENGTH] characters. */
object Tags {
    const val MAX_LENGTH = 40
    const val MAX_PER_OBJECT = 30

    /** The canonical display form, or null if nothing is left. */
    fun normalize(raw: String): String? {
        val t = raw.trim().trimStart('#').trim().replace(Regex("\\s+"), " ").replace(",", "")
        if (t.isEmpty()) return null
        return t.take(MAX_LENGTH).trim()
    }

    fun key(tag: String): String = tag.lowercase()

    /** "poem, #rooftop  night" → ["poem", "rooftop night"]: commas separate tags. */
    fun parse(input: String): List<String> =
        input.split(',').mapNotNull { normalize(it) }.distinctBy { key(it) }
}

/** Pure folder-tree helpers, shared by the repository (validation) and the UI (paths, pickers). */
object FolderTree {
    /** From the top-level folder down to [id]. Stops safely if the data contains a cycle. */
    fun path(id: String?, byId: Map<String, GhostFolder>): List<GhostFolder> {
        val out = ArrayList<GhostFolder>()
        val seen = HashSet<String>()
        var cur = id?.let(byId::get)
        while (cur != null && seen.add(cur.id)) {
            out += cur
            cur = cur.parentId?.let(byId::get)
        }
        return out.asReversed()
    }

    fun pathLabel(id: String?, byId: Map<String, GhostFolder>, separator: String = " / "): String =
        path(id, byId).joinToString(separator) { it.name }

    fun depth(id: String?, byId: Map<String, GhostFolder>): Int = path(id, byId).size

    /** [id] and every folder below it. */
    fun subtree(id: String, folders: Collection<GhostFolder>): Set<String> {
        val children = folders.groupBy { it.parentId }
        val out = LinkedHashSet<String>()
        val stack = ArrayDeque(listOf(id))
        while (stack.isNotEmpty()) {
            val f = stack.removeLast()
            if (!out.add(f)) continue
            children[f]?.forEach { stack.addLast(it.id) }
        }
        return out
    }

    /** How many levels the subtree under [id] (inclusive) spans: 1 for a folder without subfolders. */
    fun height(id: String, folders: Collection<GhostFolder>): Int {
        val children = folders.groupBy { it.parentId }
        fun h(f: String, guard: Int): Int = if (guard > 64) 1 else 1 + (children[f]?.maxOfOrNull { h(it.id, guard + 1) } ?: 0)
        return h(id, 0)
    }

    /** Null if [folderId] may move under [newParentId]; otherwise why not. */
    fun moveProblem(folderId: String, newParentId: String?, folders: Collection<GhostFolder>): String? {
        if (newParentId == null) return null
        if (newParentId == folderId || newParentId in subtree(folderId, folders)) return "A folder cannot go inside itself"
        val byId = folders.associateBy { it.id }
        if (depth(newParentId, byId) + height(folderId, folders) > GhostFolder.MAX_DEPTH) {
            return "Folders can be nested at most ${GhostFolder.MAX_DEPTH} levels deep"
        }
        return null
    }

    /** Depth-first order with indentation levels (0 = top level), children sorted by name. */
    fun flatten(folders: Collection<GhostFolder>): List<Pair<GhostFolder, Int>> {
        val children = folders.groupBy { it.parentId }.mapValues { (_, v) -> v.sortedBy { it.name.lowercase() } }
        val ids = folders.mapTo(HashSet()) { it.id }
        val out = ArrayList<Pair<GhostFolder, Int>>()
        val seen = HashSet<String>()
        fun visit(f: GhostFolder, level: Int) {
            if (!seen.add(f.id)) return
            out += f to level
            children[f.id]?.forEach { visit(it, level + 1) }
        }
        // Roots, plus orphans whose parent no longer exists.
        folders.filter { it.parentId == null || it.parentId !in ids }.sortedBy { it.name.lowercase() }.forEach { visit(it, 0) }
        return out
    }
}

/** One stored file of an object: enough for storage figures and duplicate detection. */
data class MediaFact(val assetId: String, val objectId: GhostId, val kind: MediaKind, val sizeBytes: Long, val sha256: String)

interface FolderRepository {
    fun observeAll(): Flow<List<GhostFolder>>
    /** objectId → folder id. Ghosts without a folder are absent. */
    fun observeMemberships(): Flow<Map<GhostId, String>>
    fun observeFolderOf(objectId: GhostId): Flow<String?>
    suspend fun create(name: String, parentId: String?): AppResult<GhostFolder>
    suspend fun rename(id: String, name: String): AppResult<Unit>
    suspend fun move(id: String, newParentId: String?): AppResult<Unit>
    /** Deletes the folder. Its ghosts and subfolders move up to its parent (or to the top level). Nothing is deleted. */
    suspend fun delete(id: String): AppResult<Unit>
    /** Puts the ghosts in [folderId], or takes them out of any folder when it is null. */
    suspend fun setFolder(objectIds: Collection<GhostId>, folderId: String?): AppResult<Unit>
}

interface TagRepository {
    fun observeAll(): Flow<List<TagInfo>>
    /** objectId → its tags in the order they were added. */
    fun observeTags(): Flow<Map<GhostId, List<String>>>
    fun observeForObject(objectId: GhostId): Flow<List<String>>
    /** Adds [tags] to every ghost in [objectIds]. Existing spellings of a tag are reused ("Poem" = "poem"). */
    suspend fun add(objectIds: Collection<GhostId>, tags: List<String>): AppResult<Unit>
    suspend fun remove(objectIds: Collection<GhostId>, tag: String): AppResult<Unit>
    /** Renames a tag everywhere. Renaming to a tag that exists merges the two. */
    suspend fun rename(tag: String, newName: String): AppResult<Unit>
    /** Removes the tag from every ghost. The ghosts stay. */
    suspend fun delete(tag: String): AppResult<Unit>
}

interface LabelRepository {
    fun observeAll(): Flow<List<GhostLabel>>
    /** objectId → ids of its labels. */
    fun observeMemberships(): Flow<Map<GhostId, Set<String>>>
    fun observeForObject(objectId: GhostId): Flow<Set<String>>
    suspend fun create(name: String, color: LabelColor): AppResult<GhostLabel>
    suspend fun update(id: String, name: String, color: LabelColor): AppResult<Unit>
    /** Deletes the label. The ghosts that had it stay. */
    suspend fun delete(id: String): AppResult<Unit>
    suspend fun set(objectIds: Collection<GhostId>, labelId: String, on: Boolean): AppResult<Unit>
}

/**
 * Library-wide reads and actions on many ghosts at once. Every bulk action is one transaction: it
 * applies to all the ghosts or, on any failure, to none.
 */
interface LibraryRepository {
    /** Every object: active, archived and in the trash. */
    fun observeAllObjects(): Flow<List<GhostObject>>
    fun observeMediaFacts(): Flow<List<MediaFact>>
    suspend fun setFavorite(ids: Collection<GhostId>, favorite: Boolean): AppResult<Unit>
    suspend fun setArchived(ids: Collection<GhostId>, archived: Boolean): AppResult<Unit>
    suspend fun moveToTrash(ids: Collection<GhostId>): AppResult<Unit>
    suspend fun restore(ids: Collection<GhostId>): AppResult<Unit>
    /** Deletes the ghosts, their placements, organisation and files. Cannot be undone. Returns how many were deleted. */
    suspend fun deletePermanently(ids: Collection<GhostId>): AppResult<Int>
    /** Permanently deletes everything in the trash. Returns how many ghosts were deleted. */
    suspend fun emptyTrash(): AppResult<Int>
    /** Records that the ghost was opened now (for Recent). Does not change its modified time. */
    suspend fun markOpened(id: GhostId): AppResult<Unit>
    fun observeDismissedDuplicates(): Flow<Set<String>>
    suspend fun dismissDuplicates(signature: String): AppResult<Unit>
}
