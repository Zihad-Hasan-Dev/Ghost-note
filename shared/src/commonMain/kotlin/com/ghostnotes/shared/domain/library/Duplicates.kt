package com.ghostnotes.shared.domain.library

import com.ghostnotes.shared.domain.model.GhostContent
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.spatial.GeoMath

enum class DuplicateKind {
    /** Same type, same content (files compared by checksum), same title and the same spot (or both without one). */
    EXACT,
    /** Same content or an identical file, but a different title or place: maybe intentional. */
    SAME_CONTENT,
    /** Same type and title, different content. */
    SAME_TITLE,
}

data class DuplicateGroup(val kind: DuplicateKind, val members: List<LibraryEntry>) {
    /** Sorted member ids: dismissing a group hides exactly this set (a new member brings it back). */
    val signature: String = kind.name + ":" + members.map { it.id.value }.sorted().joinToString(",")
}

/**
 * Finds likely duplicates among ghosts outside the trash. Files are compared by their SHA-256
 * checksum, so a duplicated or re-imported photo is found even though it has its own file.
 */
object DuplicateFinder {
    const val SAME_SPOT_M = 50.0

    /** Lowercase, single spaces, without the " (copy)" endings that Duplicate adds. */
    fun normalizedTitle(title: String): String {
        var t = title.lowercase().replace(Regex("\\s+"), " ").trim()
        while (t.endsWith("(copy)")) t = t.removeSuffix("(copy)").trim()
        return t
    }

    /** The content with every file id replaced by its checksum: equal keys mean equal content. */
    fun contentKey(e: LibraryEntry, shaByAsset: Map<String, String>): String? {
        val c = e.obj.content
        if (c is GhostContent.Unsupported) return null
        val ids = c.mediaIds
        if (ids.any { it !in shaByAsset }) return null // a file is missing: integrity, not duplication
        return e.obj.type.storageKey + "|" + c.remapMedia(ids.associateWith { "sha:" + shaByAsset.getValue(it) }).toString()
    }

    private fun sameSpot(a: LibraryEntry, b: LibraryEntry): Boolean = when {
        a.coordinate == null && b.coordinate == null -> true
        a.coordinate == null || b.coordinate == null -> false
        else -> GeoMath.distanceMeters(a.coordinate, b.coordinate) <= SAME_SPOT_M
    }

    fun find(entries: List<LibraryEntry>, facts: List<MediaFact>, dismissed: Set<String> = emptySet()): List<DuplicateGroup> {
        val live = entries.filter { !it.obj.isTrashed }
        val sha = facts.associate { it.assetId to it.sha256 }
        val groups = ArrayList<DuplicateGroup>()
        val reported = HashSet<Set<GhostId>>()
        fun report(kind: DuplicateKind, members: List<LibraryEntry>) {
            if (members.size < 2) return
            val set = members.mapTo(HashSet()) { it.id }
            if (!reported.add(set)) return
            groups += DuplicateGroup(kind, members.sortedBy { it.obj.createdAt })
        }

        // 1. Exact: same content key, then same title and spot.
        val byContent = live.mapNotNull { e -> contentKey(e, sha)?.let { it to e } }.groupBy({ it.first }, { it.second })
        for (same in byContent.values) {
            if (same.size < 2) continue
            for (byTitle in same.groupBy { normalizedTitle(it.obj.title) }.values) {
                clusters(byTitle, ::sameSpot).forEach { report(DuplicateKind.EXACT, it) }
            }
        }

        // 2. Same content: same content key, or any identical file among the content's files.
        val uf = UnionFind(live.map { it.id })
        byContent.values.forEach { same -> same.zipWithNext { a, b -> uf.union(a.id, b.id) } }
        val ownerOfSha = HashMap<String, GhostId>()
        for (e in live) {
            for (asset in e.obj.content.mediaIds) {
                val s = sha[asset] ?: continue
                val first = ownerOfSha.getOrPut(s) { e.id }
                if (first != e.id) uf.union(first, e.id)
            }
        }
        live.groupBy { uf.find(it.id) }.values.forEach { report(DuplicateKind.SAME_CONTENT, it) }

        // 3. Same type and title.
        live.groupBy { it.obj.type to normalizedTitle(it.obj.title) }.values.forEach { report(DuplicateKind.SAME_TITLE, it) }

        return groups.filter { it.signature !in dismissed }
            .sortedWith(compareBy<DuplicateGroup> { it.kind.ordinal }.thenByDescending { g -> g.members.maxOf { it.obj.createdAt } })
    }

    /** Connected groups where [linked] joins two members. */
    private fun clusters(items: List<LibraryEntry>, linked: (LibraryEntry, LibraryEntry) -> Boolean): List<List<LibraryEntry>> {
        val uf = UnionFind(items.map { it.id })
        for (i in items.indices) for (j in i + 1 until items.size) if (linked(items[i], items[j])) uf.union(items[i].id, items[j].id)
        return items.groupBy { uf.find(it.id) }.values.toList()
    }

    private class UnionFind(ids: List<GhostId>) {
        private val parent = HashMap<GhostId, GhostId>().apply { ids.forEach { put(it, it) } }
        fun find(x: GhostId): GhostId {
            var r = x
            while (parent[r] != r) r = parent.getValue(r)
            var c = x
            while (parent[c] != r) { val n = parent.getValue(c); parent[c] = r; c = n }
            return r
        }
        fun union(a: GhostId, b: GhostId) { val ra = find(a); val rb = find(b); if (ra != rb) parent[ra] = rb }
    }
}

/** Phase 9: which copy of each duplicate group to keep when cleaning up. */
enum class KeepRule { OLDEST, NEWEST, MOST_ORGANISED }

data class DuplicateCleanupPlan(
    val groups: Int,
    val keep: List<com.ghostnotes.shared.domain.model.GhostId>,
    val remove: List<com.ghostnotes.shared.domain.model.GhostId>,
    /** Bytes of the files the removed copies own (freed once they leave the trash). */
    val reclaimBytes: Long,
)

/**
 * Phase 9: DUPLICATE CLEANUP. For each group of the chosen kinds (exact duplicates by default) one ghost is kept by
 * [KeepRule] and the others are listed for removal. A ghost that is in several groups is kept if any group keeps it,
 * so a cleanup never removes every copy of something.
 */
object DuplicateCleanup {
    fun plan(groups: List<DuplicateGroup>, rule: KeepRule, kinds: Set<DuplicateKind> = setOf(DuplicateKind.EXACT)): DuplicateCleanupPlan {
        val chosen = groups.filter { it.kind in kinds && it.members.size > 1 }
        val keep = LinkedHashSet<com.ghostnotes.shared.domain.model.GhostId>()
        val candidates = LinkedHashMap<com.ghostnotes.shared.domain.model.GhostId, LibraryEntry>()
        for (g in chosen) {
            val kept = when (rule) {
                KeepRule.OLDEST -> g.members.minWith(compareBy<LibraryEntry> { it.obj.createdAt }.thenBy { it.id.value })
                KeepRule.NEWEST -> g.members.maxWith(compareBy<LibraryEntry> { it.obj.createdAt }.thenByDescending { it.id.value })
                KeepRule.MOST_ORGANISED -> g.members.maxWith(
                    compareBy<LibraryEntry> { organisation(it) }.thenByDescending { it.obj.createdAt }.thenByDescending { it.id.value },
                )
            }
            keep += kept.id
            g.members.filter { it.id != kept.id }.forEach { candidates[it.id] = it }
        }
        val remove = candidates.filterKeys { it !in keep }
        return DuplicateCleanupPlan(chosen.size, keep.toList(), remove.keys.toList(), remove.values.sumOf { it.storageBytes })
    }

    /** Favourite, folder, collections, labels and tags: how much the user has organised a ghost. */
    fun organisation(e: LibraryEntry): Int =
        (if (e.obj.isFavorite) 3 else 0) + (if (e.folderId != null) 1 else 0) + e.collectionIds.size + e.labelIds.size + e.tags.size
}
