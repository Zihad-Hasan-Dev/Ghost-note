package com.ghostnotes.shared.data.backup

import app.cash.sqldelight.db.SqlDriver
import co.touchlab.kermit.Logger
import com.ghostnotes.shared.core.AppClock
import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppException
import com.ghostnotes.shared.core.AppInfo
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.core.DispatcherProvider
import com.ghostnotes.shared.core.IdGenerator
import com.ghostnotes.shared.core.appCatching
import com.ghostnotes.shared.data.GhostJson
import com.ghostnotes.shared.data.db.DatabaseProvider
import com.ghostnotes.shared.data.media.MediaFileStore
import com.ghostnotes.shared.db.GhostDatabase
import com.ghostnotes.shared.domain.model.MediaKind
import com.ghostnotes.shared.platform.AppDirectories
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readByteArray
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable

/** Serialises everything that rewrites data in bulk: backup, restore, import, repair, cleanup and erase. */
class DataOperationGate {
    private val mutex = Mutex()
    val isBusy: Boolean get() = mutex.isLocked
    suspend fun <T> run(block: suspend () -> T): T = mutex.withLock { block() }
}

enum class BackupKind(val key: String, val label: String) {
    MANUAL("manual", "Backup"),
    AUTO("auto", "Automatic backup"),
    BEFORE_RESTORE("before_restore", "Before a restore"),
    BEFORE_IMPORT("before_import", "Before an import");
    companion object { fun of(key: String) = entries.firstOrNull { it.key == key } ?: MANUAL }
}

@Serializable
data class BackupMedia(val path: String, val sha256: String, val size: Long)

/** Written next to every snapshot and inside every exported archive. */
@Serializable
data class BackupManifest(
    val format: Int = 1,
    val id: String,
    val kind: String,
    val label: String = "",
    val createdAt: Long,
    val appVersion: String,
    val platform: String,
    val schemaVersion: Long,
    val databaseSha256: String,
    val databaseSize: Long,
    /** Rows per table. */
    val counts: Map<String, Long>,
    val media: List<BackupMedia>,
    /** Files the database names that were missing or did not match their checksum when the backup was made. */
    val missingMedia: List<String> = emptyList(),
    val damagedMedia: List<String> = emptyList(),
) {
    val ghostCount: Long get() = counts["ghost_object"] ?: 0
    val mediaBytes: Long get() = media.sumOf { it.size }
}

/** The archive's own table of contents: the backup manifest plus every entry's size and checksum. */
@Serializable
data class ArchiveManifest(val backup: BackupManifest, val entries: List<ArchiveEntry>)

@Serializable
data class ArchiveEntry(val name: String, val size: Long, val sha256: String)

data class BackupSummary(val manifest: BackupManifest, val diskBytes: Long) {
    val id: String get() = manifest.id
    val kind: BackupKind get() = BackupKind.of(manifest.kind)
}

/** A backup ready to restore: an unpacked database plus a way to find each media file. */
class RestoreSource internal constructor(
    val manifest: BackupManifest,
    internal val databaseFile: Path,
    internal val mediaFile: (BackupMedia) -> Path?,
    internal val cleanup: () -> Unit,
)

enum class RestoreMode { REPLACE, MERGE }

data class RestoreReport(
    val mode: RestoreMode,
    val ghostsAdded: Int,
    val rowsWritten: Int,
    val filesCopied: Int,
    val filesMissing: Int,
    val safetyBackupId: String?,
)

data class BackupProgress(val step: String, val done: Int = 0, val total: Int = 0)

/**
 * LOCAL BACKUPS, EXPORT, IMPORT AND RESTORE.
 *
 * A snapshot is `backups/snapshots/<id>/{database.db, manifest.json}`; media files go to a content-addressed store
 * `backups/blobs/<sha256>`, shared by all snapshots, so a new backup copies only files that changed. The database
 * snapshot is copied table by table inside one transaction while media deletions are held, so every file it names
 * still exists when it is copied. Exports are self-contained `.ghostnotes` archives (optionally password-encrypted).
 *
 * Restoring copies files first, then replaces (or merges) all rows in one transaction; if anything fails the
 * transaction rolls back and only the newly copied files are removed. A safety backup is made first.
 */
class BackupService(
    private val provider: DatabaseProvider,
    private val opener: DatabaseFileOpener,
    private val files: MediaFileStore,
    private val directories: AppDirectories,
    private val appInfo: AppInfo,
    private val dispatchers: DispatcherProvider,
    private val gate: DataOperationGate,
    private val clock: AppClock = AppClock.System,
    private val ids: IdGenerator = IdGenerator.Uuid,
    /** Called after a restore changed the data (reload settings, lock the vault, ...). */
    private val afterRestore: suspend () -> Unit = {},
) {
    private val log = Logger.withTag("Backup")
    val root: Path = Path(directories.root, "backups")
    private val snapshots = Path(root, "snapshots")
    private val blobs = Path(root, "blobs")
    private val work = Path(directories.cache, "backup-work")

    private val _progress = MutableStateFlow<BackupProgress?>(null)
    val progress: StateFlow<BackupProgress?> = _progress.asStateFlow()
    private val _backups = MutableStateFlow<List<BackupSummary>>(emptyList())
    val backups: StateFlow<List<BackupSummary>> = _backups.asStateFlow()

    private fun step(s: String, done: Int = 0, total: Int = 0) { _progress.value = BackupProgress(s, done, total) }

    // ── Local backups ─────────────────────────────────────────────────────────────────────────────────────────

    suspend fun refresh(): List<BackupSummary> = withContext(dispatchers.io) { listNow().also { _backups.value = it } }

    private fun listNow(): List<BackupSummary> {
        if (!SystemFileSystem.exists(snapshots)) return emptyList()
        return SystemFileSystem.list(snapshots).mapNotNull { dir ->
            val m = readManifest(Path(dir, "manifest.json")) ?: return@mapNotNull null
            if (!SystemFileSystem.exists(Path(dir, "database.db"))) return@mapNotNull null
            BackupSummary(m, SystemFileSystem.metadataOrNull(Path(dir, "database.db"))?.size ?: 0)
        }.sortedByDescending { it.manifest.createdAt }
    }

    private fun readManifest(path: Path): BackupManifest? = runCatching {
        GhostJson.decodeFromString(BackupManifest.serializer(), SystemFileSystem.source(path).buffered().use { it.readByteArrayAll() }.decodeToString())
    }.getOrNull()

    /** Bytes used by snapshots plus the shared file store. */
    fun diskUsage(): Long = com.ghostnotes.shared.data.media.directorySize(snapshots) + com.ghostnotes.shared.data.media.directorySize(blobs)

    fun latest(): BackupSummary? = listNow().firstOrNull()

    /** Every local backup, newest first (reads the folder; works while the database is closed). */
    fun summaries(): List<BackupSummary> = listNow()

    suspend fun createBackup(kind: BackupKind = BackupKind.MANUAL, label: String = ""): AppResult<BackupSummary> = guarded("Could not back up") {
        createLocked(kind, label)
    }

    private fun createLocked(kind: BackupKind, label: String): BackupSummary {
        val id = timestampId()
        val dir = Path(snapshots, id)
        val partial = Path(snapshots, "$id.part")
        SystemFileSystem.createDirectories(partial)
        SystemFileSystem.createDirectories(blobs)
        try {
            val dbPart = Path(partial, "database.db")
            step("Copying the database")
            val counts = LinkedHashMap<String, Long>()
            val media = mutableListOf<BackupMedia>()
            val missing = mutableListOf<String>()
            val damaged = mutableListOf<String>()
            files.holdDeletions {
                val target = opener.open(dbPart, GhostDatabase.Schema)
                try {
                    val main = provider.driver
                    provider.database.transaction {
                        val tables = SqlTables.dependencyOrder(main, SqlTables.tables(main))
                        // Tables created by the schema in the new file start empty; fill them in dependency order.
                        tables.forEach { t -> counts[t] = TableCopier.copy(main, target, t).toLong() }
                    }
                } finally {
                    target.close()
                }
                // Media named by the snapshot, copied into the shared store unless an identical file is there already.
                val rows = openRead(dbPart) { d -> SqlTables.query(d, "SELECT relative_path, sha256, size_bytes FROM media_asset") { BackupMedia(it.getString(0)!!, it.getString(1)!!, it.getLong(2) ?: 0) } }
                val needed = rows.filter { !blobExists(it) }.sumOf { it.size }
                directories.freeSpaceBytes()?.let { free -> if (free < needed + FREE_SPACE_MARGIN) throw AppException(AppError.Storage("Not enough free space for a backup (needs about ${needed / (1024 * 1024) + 1} MB)")) }
                rows.forEachIndexed { i, m ->
                    step("Copying files", i, rows.size)
                    when (storeBlob(m)) {
                        BlobResult.OK -> media += m
                        BlobResult.MISSING -> missing += m.path
                        BlobResult.DAMAGED -> damaged += m.path
                    }
                }
            }
            val manifest = BackupManifest(
                id = id, kind = kind.key, label = label.take(80), createdAt = clock.now().toEpochMilliseconds(),
                appVersion = appInfo.versionName, platform = appInfo.platform.displayName, schemaVersion = GhostDatabase.Schema.version,
                databaseSha256 = Sha256.ofFile(dbPart) ?: throw AppException(AppError.Storage("The database copy could not be read")),
                databaseSize = SystemFileSystem.metadataOrNull(dbPart)?.size ?: 0, counts = counts, media = media,
                missingMedia = missing, damagedMedia = damaged,
            )
            writeText(Path(partial, "manifest.json"), GhostJson.encodeToString(BackupManifest.serializer(), manifest))
            SystemFileSystem.atomicMove(partial, dir)
            log.i { "Backup $id (${kind.key}): ${manifest.ghostCount} ghosts, ${media.size} files, ${missing.size} missing, ${damaged.size} damaged" }
            applyRetentionLocked()
            _backups.value = listNow()
            return BackupSummary(manifest, manifest.databaseSize)
        } catch (t: Throwable) {
            deleteTree(partial)
            throw t
        }
    }

    suspend fun delete(id: String): AppResult<Unit> = guarded("Could not delete the backup") {
        require(GhostArchive.safeName(id) && '/' !in id) { "bad id" }
        deleteTree(Path(snapshots, id))
        collectGarbageLocked()
        _backups.value = listNow()
    }

    /** Keeps the newest [keepAuto] automatic backups and the newest two safety backups. Manual backups are kept. */
    suspend fun applyRetention(keepAuto: Int = keepAutomatic): AppResult<Unit> = guarded("Could not tidy backups") {
        keepAutomatic = keepAuto
        applyRetentionLocked()
        _backups.value = listNow()
    }

    var keepAutomatic: Int = 3

    private fun applyRetentionLocked() {
        val all = listNow()
        val drop = all.filter { it.kind == BackupKind.AUTO }.drop(keepAutomatic.coerceAtLeast(1)) +
            all.filter { it.kind == BackupKind.BEFORE_RESTORE || it.kind == BackupKind.BEFORE_IMPORT }.drop(2)
        drop.forEach { deleteTree(Path(snapshots, it.id)) }
        if (drop.isNotEmpty()) log.i { "Removed ${drop.size} old backup(s)" }
        collectGarbageLocked()
    }

    /** Deletes stored files no snapshot needs any more, and leftovers of interrupted backups. */
    private fun collectGarbageLocked() {
        if (SystemFileSystem.exists(snapshots)) SystemFileSystem.list(snapshots).filter { it.name.endsWith(".part") }.forEach { deleteTree(it) }
        val wanted = listNow().flatMap { s -> s.manifest.media.map { it.sha256 } }.toHashSet()
        if (!SystemFileSystem.exists(blobs)) return
        var removed = 0
        SystemFileSystem.list(blobs).forEach { bucket ->
            if (SystemFileSystem.metadataOrNull(bucket)?.isDirectory != true) return@forEach
            SystemFileSystem.list(bucket).forEach { f -> if (f.name !in wanted && runCatching { SystemFileSystem.delete(f) }.isSuccess) removed++ }
        }
        if (removed > 0) log.i { "Removed $removed stored file(s) no backup uses" }
    }

    private fun blobPath(sha: String): Path = Path(blobs, sha.take(2), sha)
    private fun blobExists(m: BackupMedia): Boolean = SystemFileSystem.metadataOrNull(blobPath(m.sha256))?.size == m.size

    /** A stored copy of a file with this checksum, if any backup kept one (used to repair damaged media). */
    fun findBlob(sha256: String, size: Long): Path? = blobPath(sha256).takeIf { SystemFileSystem.metadataOrNull(it)?.size == size }

    private enum class BlobResult { OK, MISSING, DAMAGED }

    private fun storeBlob(m: BackupMedia): BlobResult {
        if (blobExists(m)) return BlobResult.OK
        val src = runCatching { files.resolve(m.path) }.getOrNull() ?: return BlobResult.MISSING
        if (!SystemFileSystem.exists(src)) return BlobResult.MISSING
        val target = blobPath(m.sha256)
        SystemFileSystem.createDirectories(target.parent!!)
        val temp = Path(target.parent!!, target.name + ".part")
        val sha = copyHashing(src, temp)
        return if (sha == m.sha256) { SystemFileSystem.atomicMove(temp, target); BlobResult.OK } else { runCatching { SystemFileSystem.delete(temp) }; BlobResult.DAMAGED }
    }

    // ── Export / import ───────────────────────────────────────────────────────────────────────────────────────

    /**
     * Writes backup [id] (or a new backup when null) as a `.ghostnotes` archive in the cache folder and returns its
     * path. With a [password] everything inside is encrypted. The caller hands the file to the system "Save as" and
     * deletes it afterwards.
     */
    suspend fun exportArchive(id: String?, password: String?): AppResult<Path> = guarded("Could not export") {
        password?.let { p -> com.ghostnotes.shared.domain.special.VaultCrypto.passwordProblem(p)?.let { throw AppException(AppError.Validation(it)) } }
        val summary = if (id == null) createLocked(BackupKind.MANUAL, "Exported") else listNow().firstOrNull { it.id == id } ?: throw AppException(AppError.NotFound("Backup"))
        val dir = Path(snapshots, summary.id)
        SystemFileSystem.createDirectories(work)
        val name = "GhostNotes-${summary.id.take(15)}.ghostnotes"
        val out = Path(work, name)
        step("Writing the backup file")
        try {
            SystemFileSystem.sink(out).buffered().use { sink ->
                val w = ArchiveWriter(sink, password)
                w.addBytes("backup.json", GhostJson.encodeToString(BackupManifest.serializer(), summary.manifest).encodeToByteArray())
                val dbSha = w.addFile("database.db", Path(dir, "database.db"))
                if (dbSha != summary.manifest.databaseSha256) throw AppException(AppError.Storage("The backup's database copy is damaged"))
                summary.manifest.media.forEachIndexed { i, m ->
                    step("Writing the backup file", i, summary.manifest.media.size)
                    val sha = w.addFile("media/${m.path}", blobPath(m.sha256))
                    if (sha != m.sha256) throw AppException(AppError.Storage("A stored copy of ${m.path} is damaged"))
                }
                w.finish(GhostJson.encodeToString(ArchiveManifest.serializer(), ArchiveManifest(summary.manifest, w.writtenEntries.map { ArchiveEntry(it.name, it.size, it.sha256) })))
            }
        } catch (t: Throwable) {
            runCatching { SystemFileSystem.delete(out) }
            throw t
        }
        log.i { "Exported backup ${summary.id} (${if (password != null) "encrypted" else "not encrypted"})" }
        out
    }

    /**
     * Unpacks an archive into a private staging folder, checking every entry against the archive's manifest and
     * every media file against the backup manifest. Nothing in the app's data is touched.
     */
    suspend fun openArchive(archive: Path, password: String?): AppResult<RestoreSource> = guarded("Could not open the backup file", mapArchive = true) {
        val stage = Path(work, "import-${ids.newId()}")
        SystemFileSystem.createDirectories(stage)
        try {
            step("Checking the backup file")
            val seen = LinkedHashMap<String, Pair<Long, String>>()
            var manifest: ArchiveManifest? = null
            SystemFileSystem.source(archive).buffered().use { src ->
                val r = ArchiveReader(src, password)
                while (true) {
                    val (name, size) = r.nextEntry() ?: break
                    if (name in seen) throw ArchiveException(ArchiveException.Kind.DAMAGED, "The backup file is damaged (repeated entry)")
                    val digest = Sha256()
                    var total = 0L
                    if (name == GhostArchive.MANIFEST) {
                        val bytes = kotlinx.io.Buffer()
                        while (true) { val c = r.readChunk() ?: break; digest.update(c); total += c.size; if (total > 64L * 1024 * 1024) throw ArchiveException(ArchiveException.Kind.DAMAGED, "The backup file is damaged"); bytes.write(c) }
                        manifest = runCatching { GhostJson.decodeFromString(ArchiveManifest.serializer(), bytes.readByteArrayAll().decodeToString()) }.getOrNull()
                            ?: throw ArchiveException(ArchiveException.Kind.DAMAGED, "The backup file's table of contents is damaged")
                    } else {
                        val target = Path(stage, *name.split('/').toTypedArray())
                        target.parent?.let { SystemFileSystem.createDirectories(it) }
                        SystemFileSystem.sink(target).buffered().use { out ->
                            while (true) { val c = r.readChunk() ?: break; digest.update(c); total += c.size; out.write(c) }
                        }
                    }
                    if (total != size) throw ArchiveException(ArchiveException.Kind.DAMAGED, "The backup file is damaged or incomplete")
                    seen[name] = size to digest.hex()
                }
            }
            val m = manifest ?: throw ArchiveException(ArchiveException.Kind.DAMAGED, "The backup file is incomplete")
            for (e in m.entries) {
                val got = seen[e.name] ?: throw ArchiveException(ArchiveException.Kind.DAMAGED, "The backup file is incomplete (${e.name})")
                if (got.first != e.size || got.second != e.sha256) throw ArchiveException(ArchiveException.Kind.DAMAGED, "The backup file is damaged (${e.name})")
            }
            val backup = m.backup
            if (backup.schemaVersion > GhostDatabase.Schema.version) throw AppException(AppError.Validation("This backup was made by a newer version of Ghost Notes. Update the app to restore it."))
            val db = Path(stage, "database.db")
            if (Sha256.ofFile(db) != backup.databaseSha256) throw ArchiveException(ArchiveException.Kind.DAMAGED, "The backup's database is damaged")
            RestoreSource(
                manifest = backup,
                databaseFile = db,
                mediaFile = { media -> Path(stage, "media", *media.path.split('/').toTypedArray()).takeIf { SystemFileSystem.exists(it) } },
                cleanup = { deleteTree(stage) },
            )
        } catch (t: Throwable) {
            deleteTree(stage)
            throw t
        }
    }

    /** A local backup as a restore source. */
    fun localSource(id: String): AppResult<RestoreSource> = appCatching(mapError = { AppError.Storage("Could not open the backup", it) }) {
        val s = listNow().firstOrNull { it.id == id } ?: throw AppException(AppError.NotFound("Backup"))
        RestoreSource(s.manifest, Path(snapshots, id, "database.db"), { m -> findBlob(m.sha256, m.size) }, cleanup = {})
    }

    /** Removes an opened archive's staging folder when the user cancels the import. */
    fun discard(source: RestoreSource) = source.cleanup()

    /** Reads only the summary of an archive (asks for the password if it is encrypted). */
    fun peekArchive(archive: Path, password: String?): AppResult<BackupManifest> = appCatching(mapError = ::archiveError) {
        SystemFileSystem.source(archive).buffered().use { src ->
            val r = ArchiveReader(src, password)
            val (name, _) = r.nextEntry() ?: throw ArchiveException(ArchiveException.Kind.DAMAGED, "The backup file is empty")
            if (name != "backup.json") throw ArchiveException(ArchiveException.Kind.DAMAGED, "The backup file is damaged")
            val b = kotlinx.io.Buffer()
            while (true) { val c = r.readChunk() ?: break; b.write(c) }
            GhostJson.decodeFromString(BackupManifest.serializer(), b.readByteArrayAll().decodeToString())
        }
    }

    // ── Restore ───────────────────────────────────────────────────────────────────────────────────────────────

    /**
     * REPLACE: this device's data becomes exactly the backup's (map tiles and security settings are kept).
     * MERGE: ghosts, trails, places, collections, ... that are not on this device are added; nothing here changes.
     * Either way a safety backup is made first, and a failure leaves everything as it was.
     */
    suspend fun restore(source: RestoreSource, mode: RestoreMode, safetyBackup: Boolean = true): AppResult<RestoreReport> = guarded("Could not restore") {
        val safety = if (safetyBackup) runCatching {
            createLocked(if (mode == RestoreMode.REPLACE) BackupKind.BEFORE_RESTORE else BackupKind.BEFORE_IMPORT, "Made automatically")
        }.getOrElse { e ->
            if (e is CancellationException) throw e
            throw AppException(AppError.Storage("A safety backup could not be made, so nothing was restored: ${e.message ?: "unknown error"}"))
        }.id else null
        SystemFileSystem.createDirectories(work)
        val workDb = Path(work, "restore-${ids.newId()}.db")
        copyHashing(source.databaseFile, workDb)
        val copied = mutableListOf<String>()
        try {
            step("Preparing the backup")
            val staged = opener.open(workDb, GhostDatabase.Schema) // migrates an older backup to this version's schema
            try {
                val check = SqlTables.query(staged, "PRAGMA integrity_check") { it.getString(0) }.joinToString("; ")
                if (check != "ok") throw AppException(AppError.Storage("The backup's database is damaged ($check)"))
                val main = provider.driver
                val plan = MergePlan.build(staged, main, mode)

                // 1. Files first. Paths are unique ids and never reused, so an existing identical file is kept.
                val mediaRows = SqlTables.query(staged, "SELECT relative_path, sha256, size_bytes, object_id, owner_ref FROM media_asset") { c ->
                    Triple(BackupMedia(c.getString(0)!!, c.getString(1)!!, c.getLong(2) ?: 0), c.getString(3), c.getString(4))
                }.filter { (_, obj, owner) -> plan.acceptsMedia(obj, owner) }
                var missingFiles = 0
                mediaRows.forEachIndexed { i, (m, _, _) ->
                    step("Restoring files", i, mediaRows.size)
                    val target = files.resolve(m.path)
                    if (SystemFileSystem.metadataOrNull(target)?.size == m.size && Sha256.ofFile(target) == m.sha256) return@forEachIndexed
                    val from = source.mediaFile(m)
                    if (from == null) { missingFiles++; return@forEachIndexed }
                    val existed = SystemFileSystem.exists(target)
                    target.parent?.let { SystemFileSystem.createDirectories(it) }
                    val temp = Path(target.parent!!, target.name + ".restore")
                    if (copyHashing(from, temp) != m.sha256) { runCatching { SystemFileSystem.delete(temp) }; missingFiles++; return@forEachIndexed }
                    SystemFileSystem.atomicMove(temp, target)
                    if (!existed) copied += m.path
                }

                // 2. Rows, in one transaction.
                step("Restoring your ghosts")
                var rows = 0
                val tables = SqlTables.dependencyOrder(staged, SqlTables.tables(staged).filter { it in SqlTables.tables(main) })
                provider.database.transaction {
                    main.execute(null, "PRAGMA defer_foreign_keys = ON", 0)
                    if (mode == RestoreMode.REPLACE) tables.asReversed().forEach { t -> main.execute(null, "DELETE FROM ${SqlTables.quote(t)}", 0) }
                    tables.forEach { t ->
                        if (!plan.copiesTable(t)) return@forEach
                        rows += TableCopier.copy(staged, main, t, orIgnore = mode == RestoreMode.MERGE, accept = plan.rowFilter(t))
                    }
                    val problems = SqlTables.foreignKeyProblems(main)
                    if (problems.isNotEmpty()) throw AppException(AppError.Database("The backup does not fit together (${problems.first()}); nothing was changed"))
                }
                main.notifyListeners(*SqlTables.tables(main).toTypedArray())
                copied.clear() // committed: the new files are now referenced

                // 3. After a full replace, files no row names any more are removed.
                if (mode == RestoreMode.REPLACE) removeUnreferencedMedia()
                log.i { "Restore ($mode) wrote $rows rows, ${mediaRows.size - missingFiles} files, $missingFiles missing" }
                RestoreReport(mode, plan.newGhosts.size, rows, mediaRows.size - missingFiles, missingFiles, safety)
            } finally {
                staged.close()
            }
        } finally {
            copied.forEach { files.delete(it) }
            runCatching { SystemFileSystem.delete(workDb) }
            source.cleanup()
            _backups.value = listNow()
        }
    }.also { if (it is AppResult.Ok) runCatching { afterRestore() }.onFailure { e -> log.w(e) { "After-restore step failed" } } }

    /** Files in the media folders that no media row names (after a restore replaced everything). */
    internal fun removeUnreferencedMedia(): Int {
        val known = provider.database.mediaAssetQueries.selectAllPaths().executeAsList().toHashSet()
        var removed = 0
        for (kind in MediaKind.entries) {
            val dir = Path(files.root, kind.directoryName)
            if (!SystemFileSystem.exists(dir)) continue
            SystemFileSystem.list(dir).forEach { f ->
                val rel = "${kind.directoryName}/${f.name}"
                if (rel !in known && SystemFileSystem.metadataOrNull(f)?.isRegularFile == true && files.delete(rel)) removed++
            }
        }
        return removed
    }

    // ── helpers ───────────────────────────────────────────────────────────────────────────────────────────────

    private fun <T> openRead(file: Path, block: (SqlDriver) -> T): T {
        val d = opener.open(file, GhostDatabase.Schema)
        try { return block(d) } finally { d.close() }
    }

    private fun timestampId(): String {
        val t = clock.now().toLocalDateTime(kotlinx.datetime.TimeZone.currentSystemDefault())
        fun two(n: Int) = n.toString().padStart(2, '0')
        val stamp = "${t.year}${two(t.month.ordinal + 1)}${two(t.day)}-${two(t.hour)}${two(t.minute)}${two(t.second)}"
        return "$stamp-${ids.newId().filter { it.isLetterOrDigit() }.take(6)}"
    }

    private suspend fun <T> guarded(message: String, mapArchive: Boolean = false, block: suspend () -> T): AppResult<T> = withContext(dispatchers.io) {
        gate.run {
            try {
                appCatching(mapError = { if (mapArchive || it is ArchiveException) archiveError(it) else AppError.Storage("$message: ${it.message ?: it::class.simpleName}", it) }) { block() }
            } finally {
                _progress.value = null
            }
        }
    }

    private fun archiveError(t: Throwable): AppError = when (t) {
        is ArchiveException -> AppError.Validation(t.message ?: "The backup file could not be read")
        else -> AppError.Storage("The backup file could not be read: ${t.message ?: t::class.simpleName}", t)
    }

    companion object {
        const val FREE_SPACE_MARGIN = 20L * 1024 * 1024
        const val MIME = "application/octet-stream"
        const val EXTENSION = "ghostnotes"

        /** Copies [from] to [to] while hashing; returns the SHA-256 of what was written. */
        fun copyHashing(from: Path, to: Path): String {
            val d = Sha256()
            val buf = ByteArray(64 * 1024)
            SystemFileSystem.source(from).buffered().use { src ->
                SystemFileSystem.sink(to).buffered().use { out ->
                    while (true) {
                        val n = src.readAtMostTo(buf, 0, buf.size)
                        if (n <= 0) break
                        d.update(buf, 0, n)
                        out.write(buf, 0, n)
                    }
                }
            }
            return d.hex()
        }

        fun deleteTree(path: Path) {
            val meta = SystemFileSystem.metadataOrNull(path) ?: return
            if (meta.isDirectory) SystemFileSystem.list(path).forEach { deleteTree(it) }
            runCatching { SystemFileSystem.delete(path) }
        }

        fun writeText(path: Path, text: String) {
            val temp = Path(path.parent!!, path.name + ".tmp")
            SystemFileSystem.sink(temp).buffered().use { it.write(text.encodeToByteArray()) }
            SystemFileSystem.atomicMove(temp, path)
        }
    }
}

internal fun kotlinx.io.Source.readByteArrayAll(): ByteArray = readByteArray()

/**
 * Which rows a restore copies. REPLACE copies everything. MERGE adds what this device does not have: a ghost (with
 * its placements, files and memories) only if its id is new; a trail with its stops and runs only if the trail is
 * new; files owned by a trail or a 3D model only if that owner is new; links between things (collections, labels,
 * tags, folders, visits) are united; settings stay as they are.
 */
internal class MergePlan private constructor(
    private val mode: RestoreMode,
    val newGhosts: Set<String>,
    private val newTrails: Set<String>,
    private val newModels: Set<String>,
    private val newRuns: Set<String>,
) {
    fun copiesTable(table: String): Boolean = mode == RestoreMode.REPLACE || table !in MERGE_SKIPPED

    fun acceptsMedia(objectId: String?, owner: String?): Boolean = when {
        mode == RestoreMode.REPLACE -> true
        objectId != null -> objectId in newGhosts
        owner != null && owner.startsWith("trail:") -> owner.removePrefix("trail:") in newTrails
        owner != null && owner.startsWith("model:") -> owner.removePrefix("model:") in newModels
        else -> false // an unattached file of an interrupted save
    }

    fun rowFilter(table: String): ((Row) -> Boolean)? = if (mode == RestoreMode.REPLACE) null else when (table) {
        "placement", "ghost_moment" -> { r -> r.string("object_id") in newGhosts }
        "media_asset" -> { r -> acceptsMedia(r.string("object_id"), r.string("owner_ref")) }
        "trail_stop", "trail_run" -> { r -> r.string("trail_id") in newTrails }
        "trail_checkin" -> { r -> r.string("run_id") in newRuns }
        else -> null
    }

    companion object {
        /** Tables every restore needs a rule for. A test fails when a new table is added without one. */
        val KNOWN_TABLES = setOf(
            "app_setting", "ghost_object", "placement", "media_asset", "style_preset", "saved_location", "location_group",
            "location_visit", "ghost_collection", "collection_member", "ghost_folder", "folder_member", "object_tag",
            "ghost_label", "label_member", "duplicate_dismissal", "ghost_moment", "ghost_trail", "trail_stop", "trail_run",
            "trail_checkin", "custom_brush", "model_asset",
        )
        val MERGE_SKIPPED = setOf("app_setting")

        fun build(staged: SqlDriver, main: SqlDriver, mode: RestoreMode): MergePlan {
            if (mode == RestoreMode.REPLACE) return MergePlan(mode, TableCopier.ids(staged, "ghost_object"), emptySet(), emptySet(), emptySet())
            fun new(table: String) = TableCopier.ids(staged, table) - TableCopier.ids(main, table)
            val trails = new("ghost_trail")
            val runs = SqlTables.query(staged, "SELECT id, trail_id FROM trail_run") { it.getString(0)!! to it.getString(1)!! }
                .filter { it.second in trails }.mapTo(HashSet()) { it.first }
            return MergePlan(mode, new("ghost_object"), trails, new("model_asset"), runs)
        }
    }
}
