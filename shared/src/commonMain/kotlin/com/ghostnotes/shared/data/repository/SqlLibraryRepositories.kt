package com.ghostnotes.shared.data.repository

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import app.cash.sqldelight.coroutines.mapToOneOrNull
import co.touchlab.kermit.Logger
import com.ghostnotes.shared.core.AppClock
import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppException
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.core.DispatcherProvider
import com.ghostnotes.shared.core.IdGenerator
import com.ghostnotes.shared.data.media.MediaFileStore
import com.ghostnotes.shared.data.toDomain
import com.ghostnotes.shared.db.GhostDatabase
import com.ghostnotes.shared.db.Ghost_folder
import com.ghostnotes.shared.domain.library.FolderRepository
import com.ghostnotes.shared.domain.library.FolderTree
import com.ghostnotes.shared.domain.library.GhostFolder
import com.ghostnotes.shared.domain.library.GhostLabel
import com.ghostnotes.shared.domain.library.LabelColor
import com.ghostnotes.shared.domain.library.LabelRepository
import com.ghostnotes.shared.domain.library.LibraryRepository
import com.ghostnotes.shared.domain.library.MediaFact
import com.ghostnotes.shared.domain.library.TagInfo
import com.ghostnotes.shared.domain.library.TagRepository
import com.ghostnotes.shared.domain.library.Tags
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.model.MediaKind
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlin.time.Instant

private fun Ghost_folder.toDomain() = GhostFolder(id, name, parent_id, Instant.fromEpochMilliseconds(created_at), Instant.fromEpochMilliseconds(updated_at))

private fun cleanName(name: String, max: Int, what: String): String {
    val t = name.trim().replace(Regex("\\s+"), " ")
    if (t.isEmpty()) throw AppException(AppError.Validation("Give the $what a name"))
    if (t.length > max) throw AppException(AppError.Validation("Names are at most $max characters"))
    return t
}

private fun GhostDatabase.requireObject(id: GhostId) {
    ghostObjectQueries.selectById(id.value).executeAsOneOrNull() ?: throw AppException(AppError.NotFound("Object ${id.value}"))
}

class SqlFolderRepository(
    private val database: GhostDatabase,
    private val dispatchers: DispatcherProvider,
    private val clock: AppClock = AppClock.System,
    private val ids: IdGenerator = IdGenerator.Uuid,
) : FolderRepository {
    private val log = Logger.withTag("Folders")
    private val q get() = database.libraryQueries

    override fun observeAll(): Flow<List<GhostFolder>> = q.selectFolders().asFlow().mapToList(dispatchers.io).map { r -> r.map { it.toDomain() } }

    override fun observeMemberships(): Flow<Map<GhostId, String>> =
        q.selectFolderMemberships().asFlow().mapToList(dispatchers.io).map { r -> r.associate { GhostId(it.object_id) to it.folder_id } }

    override fun observeFolderOf(objectId: GhostId): Flow<String?> = q.selectFolderOfObject(objectId.value).asFlow().mapToOneOrNull(dispatchers.io)

    private fun all(): List<GhostFolder> = q.selectFolders().executeAsList().map { it.toDomain() }

    private fun requireUniqueName(name: String, parentId: String?, exceptId: String) {
        if (q.countSiblingsNamed(name, exceptId, parentId ?: "").executeAsOne() > 0) {
            throw AppException(AppError.Validation("There is already a folder called “$name” here"))
        }
    }

    override suspend fun create(name: String, parentId: String?): AppResult<GhostFolder> = dispatchers.db("create folder") {
        database.transactionWithResult {
            val n = cleanName(name, GhostFolder.NAME_MAX, "folder")
            val folders = all()
            if (parentId != null) {
                val byId = folders.associateBy { it.id }
                if (parentId !in byId) throw AppException(AppError.NotFound("Folder"))
                if (FolderTree.depth(parentId, byId) + 1 > GhostFolder.MAX_DEPTH) {
                    throw AppException(AppError.Validation("Folders can be nested at most ${GhostFolder.MAX_DEPTH} levels deep"))
                }
            }
            requireUniqueName(n, parentId, "")
            val now = clock.now()
            val f = GhostFolder(ids.newId(), n, parentId, now, now)
            q.insertFolder(f.id, f.name, f.parentId, now.toEpochMilliseconds(), now.toEpochMilliseconds())
            log.i { "Created folder ${f.id}" }
            f
        }
    }

    override suspend fun rename(id: String, name: String): AppResult<Unit> = dispatchers.db("rename folder") {
        database.transaction {
            val f = q.selectFolderById(id).executeAsOneOrNull() ?: throw AppException(AppError.NotFound("Folder"))
            val n = cleanName(name, GhostFolder.NAME_MAX, "folder")
            requireUniqueName(n, f.parent_id, id)
            q.renameFolder(n, clock.now().toEpochMilliseconds(), id)
        }
    }

    override suspend fun move(id: String, newParentId: String?): AppResult<Unit> = dispatchers.db("move folder") {
        database.transaction {
            val f = q.selectFolderById(id).executeAsOneOrNull() ?: throw AppException(AppError.NotFound("Folder"))
            val folders = all()
            if (newParentId != null && folders.none { it.id == newParentId }) throw AppException(AppError.NotFound("Folder"))
            FolderTree.moveProblem(id, newParentId, folders)?.let { throw AppException(AppError.Validation(it)) }
            requireUniqueName(f.name, newParentId, id)
            q.moveFolder(newParentId, clock.now().toEpochMilliseconds(), id)
        }
    }

    override suspend fun delete(id: String): AppResult<Unit> = dispatchers.db("delete folder") {
        database.transaction {
            val f = q.selectFolderById(id).executeAsOneOrNull() ?: throw AppException(AppError.NotFound("Folder"))
            val now = clock.now().toEpochMilliseconds()
            // Subfolders move up one level; a name already used there gets a number.
            val siblings = all().filter { it.parentId == f.parent_id && it.id != id }.mapTo(HashSet()) { it.name.lowercase() }
            all().filter { it.parentId == id }.forEach { child ->
                var name = child.name
                var n = 2
                while (name.lowercase() in siblings) name = "${child.name.take(GhostFolder.NAME_MAX - 4)} ($n)".also { n++ }
                siblings += name.lowercase()
                if (name != child.name) q.renameFolder(name, now, child.id)
            }
            q.reparentChildren(f.parent_id, now, id)
            // Ghosts move up too; at the top level they become unfiled. Nothing is deleted.
            if (f.parent_id != null) q.moveFolderContents(f.parent_id, id) else q.deleteFolderContentsRows(id)
            q.deleteFolder(id)
            log.i { "Deleted folder $id (contents moved up)" }
        }
    }

    override suspend fun setFolder(objectIds: Collection<GhostId>, folderId: String?): AppResult<Unit> = dispatchers.db("move to folder") {
        database.transaction {
            if (folderId != null) q.selectFolderById(folderId).executeAsOneOrNull() ?: throw AppException(AppError.NotFound("Folder"))
            val now = clock.now().toEpochMilliseconds()
            objectIds.forEach { id ->
                database.requireObject(id)
                if (folderId == null) q.clearFolderOfObject(id.value) else q.setFolderOfObject(id.value, folderId, now)
            }
        }
    }
}

class SqlTagRepository(
    private val database: GhostDatabase,
    private val dispatchers: DispatcherProvider,
    private val clock: AppClock = AppClock.System,
) : TagRepository {
    private val q get() = database.libraryQueries

    override fun observeAll(): Flow<List<TagInfo>> = q.selectTagCounts().asFlow().mapToList(dispatchers.io).map { rows ->
        rows.map { TagInfo(it.tag_key, it.tag ?: it.tag_key, it.total ?: 0L) }.filter { it.count > 0 }.sortedBy { it.key }
    }

    override fun observeTags(): Flow<Map<GhostId, List<String>>> = q.selectAllTagRows().asFlow().mapToList(dispatchers.io).map { rows ->
        rows.groupBy({ GhostId(it.object_id) }, { it.tag })
    }

    override fun observeForObject(objectId: GhostId): Flow<List<String>> = q.selectTagsForObject(objectId.value).asFlow().mapToList(dispatchers.io)

    private fun valid(tag: String): String = Tags.normalize(tag) ?: throw AppException(AppError.Validation("A tag needs at least one letter or number"))

    override suspend fun add(objectIds: Collection<GhostId>, tags: List<String>): AppResult<Unit> = dispatchers.db("add tag") {
        val clean = tags.map(::valid).distinctBy(Tags::key)
        if (clean.isEmpty()) throw AppException(AppError.Validation("Type a tag"))
        database.transaction {
            val now = clock.now().toEpochMilliseconds()
            // The first spelling of a tag wins, so "Poem" and "poem" stay one tag with one look.
            val display = clean.associate { t -> Tags.key(t) to (q.displayForTagKey(Tags.key(t)).executeAsOneOrNull() ?: t) }
            objectIds.forEach { id ->
                database.requireObject(id)
                display.forEach { (key, shown) -> q.insertTag(id.value, key, shown, now) }
                if (q.countTagsOfObject(id.value).executeAsOne() > Tags.MAX_PER_OBJECT) {
                    throw AppException(AppError.Validation("A ghost can have at most ${Tags.MAX_PER_OBJECT} tags"))
                }
            }
        }
    }

    override suspend fun remove(objectIds: Collection<GhostId>, tag: String): AppResult<Unit> = dispatchers.db("remove tag") {
        val key = Tags.key(valid(tag))
        database.transaction { objectIds.forEach { q.removeTag(it.value, key) } }
    }

    override suspend fun rename(tag: String, newName: String): AppResult<Unit> = dispatchers.db("rename tag") {
        val oldKey = Tags.key(valid(tag))
        val renamed = valid(newName)
        val newKey = Tags.key(renamed)
        database.transaction {
            if (q.displayForTagKey(oldKey).executeAsOneOrNull() == null) throw AppException(AppError.NotFound("Tag"))
            if (oldKey != newKey) {
                // Renaming onto an existing tag merges them; that tag's spelling is kept.
                val shown = q.displayForTagKey(newKey).executeAsOneOrNull() ?: renamed
                q.copyTagRows(newKey, shown, oldKey)
                q.deleteTagKey(oldKey)
                q.setTagDisplay(shown, newKey)
            } else {
                q.setTagDisplay(renamed, newKey)
            }
        }
    }

    override suspend fun delete(tag: String): AppResult<Unit> = dispatchers.db("delete tag") { q.deleteTagKey(Tags.key(valid(tag))) }
}

class SqlLabelRepository(
    private val database: GhostDatabase,
    private val dispatchers: DispatcherProvider,
    private val clock: AppClock = AppClock.System,
    private val ids: IdGenerator = IdGenerator.Uuid,
) : LabelRepository {
    private val q get() = database.libraryQueries

    override fun observeAll(): Flow<List<GhostLabel>> = q.selectLabels().asFlow().mapToList(dispatchers.io).map { rows ->
        rows.map { GhostLabel(it.id, it.name, LabelColor.fromStorageKey(it.color), Instant.fromEpochMilliseconds(it.created_at), it.members) }
    }

    override fun observeMemberships(): Flow<Map<GhostId, Set<String>>> = q.selectLabelMemberships().asFlow().mapToList(dispatchers.io).map { rows ->
        rows.groupBy({ GhostId(it.object_id) }, { it.label_id }).mapValues { it.value.toSet() }
    }

    override fun observeForObject(objectId: GhostId): Flow<Set<String>> = q.selectLabelsForObject(objectId.value).asFlow().mapToList(dispatchers.io).map { it.toSet() }

    override suspend fun create(name: String, color: LabelColor): AppResult<GhostLabel> = dispatchers.db("create label") {
        database.transactionWithResult {
            val n = cleanName(name, GhostLabel.NAME_MAX, "label")
            if (q.countLabelsNamed(n, "").executeAsOne() > 0) throw AppException(AppError.Validation("You already have a label called “$n”"))
            val l = GhostLabel(ids.newId(), n, color, clock.now())
            q.insertLabel(l.id, l.name, l.color.storageKey, l.createdAt.toEpochMilliseconds())
            l
        }
    }

    override suspend fun update(id: String, name: String, color: LabelColor): AppResult<Unit> = dispatchers.db("update label") {
        database.transaction {
            q.selectLabelById(id).executeAsOneOrNull() ?: throw AppException(AppError.NotFound("Label"))
            val n = cleanName(name, GhostLabel.NAME_MAX, "label")
            if (q.countLabelsNamed(n, id).executeAsOne() > 0) throw AppException(AppError.Validation("You already have a label called “$n”"))
            q.updateLabel(n, color.storageKey, id)
        }
    }

    override suspend fun delete(id: String): AppResult<Unit> = dispatchers.db("delete label") { q.deleteLabel(id) }

    override suspend fun set(objectIds: Collection<GhostId>, labelId: String, on: Boolean): AppResult<Unit> = dispatchers.db("update label") {
        database.transaction {
            q.selectLabelById(labelId).executeAsOneOrNull() ?: throw AppException(AppError.NotFound("Label"))
            val now = clock.now().toEpochMilliseconds()
            objectIds.forEach { id ->
                if (on) { database.requireObject(id); q.addLabelMember(labelId, id.value, now) } else q.removeLabelMember(labelId, id.value)
            }
        }
    }
}

class SqlLibraryRepository(
    private val database: GhostDatabase,
    private val mediaFiles: MediaFileStore,
    private val dispatchers: DispatcherProvider,
    private val clock: AppClock = AppClock.System,
) : LibraryRepository {
    private val log = Logger.withTag("Library")
    private val q get() = database.ghostObjectQueries

    override fun observeAllObjects(): Flow<List<GhostObject>> = q.selectAll().asFlow().mapToList(dispatchers.io).map { r -> r.map { it.toDomain() } }

    override fun observeMediaFacts(): Flow<List<MediaFact>> = database.mediaAssetQueries.selectAttachedFacts().asFlow().mapToList(dispatchers.io).map { rows ->
        rows.mapNotNull { r -> r.object_id?.let { MediaFact(r.id, GhostId(it), MediaKind.fromStorageKey(r.kind), r.size_bytes, r.sha256) } }
    }

    private suspend fun each(operation: String, ids: Collection<GhostId>, block: (GhostId) -> Unit): AppResult<Unit> = dispatchers.db(operation) {
        database.transaction {
            ids.forEach { id ->
                database.requireObject(id)
                block(id)
            }
        }
    }

    override suspend fun setFavorite(ids: Collection<GhostId>, favorite: Boolean) =
        each("update favourites", ids) { q.setFavoriteFlag(if (favorite) 1L else 0L, it.value) }

    override suspend fun setArchived(ids: Collection<GhostId>, archived: Boolean) =
        each(if (archived) "archive" else "unarchive", ids) { q.setArchivedFlag(if (archived) 1L else 0L, it.value) }

    override suspend fun moveToTrash(ids: Collection<GhostId>): AppResult<Unit> {
        val now = clock.now().toEpochMilliseconds()
        return each("move to trash", ids) { q.setTrashedFlag(now, it.value) }.also { if (it is AppResult.Ok) log.i { "Moved ${ids.size} ghost(s) to the trash" } }
    }

    override suspend fun restore(ids: Collection<GhostId>) = each("restore", ids) { q.setTrashedFlag(null, it.value) }

    override suspend fun deletePermanently(ids: Collection<GhostId>): AppResult<Int> {
        val paths = dispatchers.db("delete permanently") {
            database.transactionWithResult {
                val files = ArrayList<String>()
                ids.forEach { id ->
                    database.requireObject(id)
                    files += database.mediaAssetQueries.selectPathsForObject(id.value).executeAsList()
                    // Placements, media rows, folder, tags, labels and collection rows go via ON DELETE CASCADE.
                    q.deleteById(id.value)
                }
                files
            }
        }
        if (paths !is AppResult.Ok) return paths as AppResult.Err
        // Files are deleted only after the rows are gone: a failure leaves an orphan file (cleaned up by
        // storage maintenance), never a ghost pointing at a missing file.
        withContext(dispatchers.io) {
            paths.value.forEach { if (!mediaFiles.delete(it)) log.w { "Could not delete media file $it" } }
        }
        log.i { "Permanently deleted ${ids.size} ghost(s) and ${paths.value.size} file(s)" }
        return AppResult.Ok(ids.size)
    }

    override suspend fun emptyTrash(): AppResult<Int> {
        val trashed = dispatchers.db("read the trash") { q.selectTrashedIds().executeAsList().map(::GhostId) }
        if (trashed !is AppResult.Ok) return trashed as AppResult.Err
        if (trashed.value.isEmpty()) return AppResult.Ok(0)
        return deletePermanently(trashed.value)
    }

    override suspend fun markOpened(id: GhostId): AppResult<Unit> = dispatchers.db("record opening") {
        q.markOpened(clock.now().toEpochMilliseconds(), id.value)
    }

    override fun observeDismissedDuplicates(): Flow<Set<String>> =
        database.libraryQueries.selectDismissals().asFlow().mapToList(dispatchers.io).map { it.toSet() }

    override suspend fun dismissDuplicates(signature: String): AppResult<Unit> = dispatchers.db("dismiss duplicates") {
        database.libraryQueries.insertDismissal(signature, clock.now().toEpochMilliseconds())
    }
}
