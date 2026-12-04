package com.ghostnotes.shared.data.maintenance

import co.touchlab.kermit.Logger
import com.ghostnotes.shared.core.AppClock
import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppException
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.core.CrashRecorder
import com.ghostnotes.shared.core.DispatcherProvider
import com.ghostnotes.shared.core.appCatching
import com.ghostnotes.shared.data.backup.BackupManifest
import com.ghostnotes.shared.data.backup.BackupMedia
import com.ghostnotes.shared.data.backup.BackupService
import com.ghostnotes.shared.data.backup.DataOperationGate
import com.ghostnotes.shared.data.backup.DatabaseFileOpener
import com.ghostnotes.shared.data.backup.RestoreMode
import com.ghostnotes.shared.data.backup.RestoreReport
import com.ghostnotes.shared.data.backup.RestoreSource
import com.ghostnotes.shared.data.backup.Sha256
import com.ghostnotes.shared.data.backup.SqlTables
import com.ghostnotes.shared.data.backup.TableCopier
import com.ghostnotes.shared.data.db.DatabaseProvider
import com.ghostnotes.shared.data.drafts.DraftRecoveryStore
import com.ghostnotes.shared.data.media.MediaFileStore
import com.ghostnotes.shared.data.media.directorySize
import com.ghostnotes.shared.db.GhostDatabase
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.model.MediaIntegrity
import com.ghostnotes.shared.domain.model.MediaKind
import com.ghostnotes.shared.domain.security.SecurePreferences
import com.ghostnotes.shared.domain.special.VaultSession
import com.ghostnotes.shared.platform.AppDirectories
import com.ghostnotes.shared.platform.HttpClient
import com.ghostnotes.shared.platform.HttpResponse
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readByteArray

// ── Media integrity and database health ────────────────────────────────────────────────────────────────────────────

data class MediaProblem(
    val assetId: String,
    val path: String,
    val kind: MediaKind,
    val objectId: String?,
    val ownerRef: String?,
    /** The ghost's title, or what owns the file ("Trail cover", "3D model file"). */
    val ownerLabel: String,
    val status: MediaIntegrity,
    val sha256: String,
    val size: Long,
    /** A backup kept an identical copy, so the file can be put back. */
    val repairable: Boolean,
)

data class IntegrityReport(
    val checkedFiles: Int,
    val problems: List<MediaProblem>,
    val orphanFiles: Int,
    val orphanBytes: Long,
    val databaseCheck: String,
    val foreignKeyProblems: List<String>,
    val checkedAtMs: Long,
) {
    val databaseOk: Boolean get() = databaseCheck == "ok" && foreignKeyProblems.isEmpty()
    val healthy: Boolean get() = databaseOk && problems.isEmpty()
}

data class CheckProgress(val done: Int, val total: Int)

/**
 * MEDIA INTEGRITY VERIFICATION AND DATABASE RECOVERY. Every file the database names is read and its size and SHA-256
 * compared with the stored ones; files nothing names are counted. Damaged or missing files are put back from a backup
 * that kept an identical copy. The database gets SQLite's full `integrity_check` and `foreign_key_check`; a damaged
 * database can be rebuilt from what is still readable ("salvage") or replaced from a backup.
 */
class IntegrityService(
    private val provider: DatabaseProvider,
    private val files: MediaFileStore,
    private val backups: BackupService,
    private val opener: DatabaseFileOpener,
    private val directories: AppDirectories,
    private val gate: DataOperationGate,
    private val dispatchers: DispatcherProvider,
    private val clock: AppClock = AppClock.System,
) {
    private val log = Logger.withTag("Integrity")
    private val _progress = MutableStateFlow<CheckProgress?>(null)
    val progress: StateFlow<CheckProgress?> = _progress.asStateFlow()
    private val _last = MutableStateFlow<IntegrityReport?>(null)
    val lastReport: StateFlow<IntegrityReport?> = _last.asStateFlow()

    private data class AssetRow(val id: String, val path: String, val kind: String, val size: Long, val sha: String, val objectId: String?, val owner: String?, val title: String?)

    suspend fun verify(): AppResult<IntegrityReport> = withContext(dispatchers.io) {
        appCatching(mapError = { AppError.Database("The check could not finish", it) }) {
            val d = provider.driver
            val dbCheck = SqlTables.query(d, "PRAGMA integrity_check") { it.getString(0).orEmpty() }.take(5).joinToString("; ")
            val fk = SqlTables.foreignKeyProblems(d)
            val rows = SqlTables.query(d, "SELECT m.id, m.relative_path, m.kind, m.size_bytes, m.sha256, m.object_id, m.owner_ref, o.title FROM media_asset m LEFT JOIN ghost_object o ON o.id = m.object_id ORDER BY m.relative_path") {
                AssetRow(it.getString(0)!!, it.getString(1)!!, it.getString(2)!!, it.getLong(3) ?: 0, it.getString(4)!!, it.getString(5), it.getString(6), it.getString(7))
            }
            val problems = mutableListOf<MediaProblem>()
            rows.forEachIndexed { i, r ->
                _progress.value = CheckProgress(i, rows.size)
                val path = runCatching { files.resolve(r.path) }.getOrNull()
                val size = path?.let { SystemFileSystem.metadataOrNull(it)?.size }
                val status = when {
                    size == null -> MediaIntegrity.MISSING
                    size != r.size -> MediaIntegrity.SIZE_MISMATCH
                    Sha256.ofFile(path) != r.sha -> MediaIntegrity.CHECKSUM_MISMATCH
                    else -> MediaIntegrity.OK
                }
                if (status != MediaIntegrity.OK) {
                    problems += MediaProblem(
                        r.id, r.path, MediaKind.fromStorageKey(r.kind), r.objectId, r.owner, label(r), status, r.sha, r.size,
                        repairable = backups.findBlob(r.sha, r.size) != null,
                    )
                }
            }
            val (orphans, orphanBytes) = orphans(rows.mapTo(HashSet()) { it.path })
            IntegrityReport(rows.size, problems, orphans.size, orphanBytes, dbCheck, fk, clock.now().toEpochMilliseconds()).also {
                _last.value = it
                log.i { "Checked ${rows.size} files: ${problems.size} problem(s), ${orphans.size} unused file(s), database: $dbCheck" }
            }
        }.also { _progress.value = null }
    }

    private fun label(r: AssetRow): String = when {
        r.title != null -> r.title
        r.owner?.startsWith("trail:") == true -> "A trail's picture"
        r.owner?.startsWith("model:") == true -> "A 3D model file"
        else -> "An unfinished save"
    }

    private fun orphans(known: Set<String>): Pair<List<String>, Long> {
        val out = mutableListOf<String>()
        var bytes = 0L
        for (kind in MediaKind.entries) {
            val dir = Path(files.root, kind.directoryName)
            if (!SystemFileSystem.exists(dir)) continue
            SystemFileSystem.list(dir).forEach { f ->
                val rel = "${kind.directoryName}/${f.name}"
                val meta = SystemFileSystem.metadataOrNull(f)
                if (rel !in known && meta?.isRegularFile == true) { out += rel; bytes += meta.size }
            }
        }
        return out to bytes
    }

    /** Puts back damaged or missing files from backups. Returns how many were repaired. */
    suspend fun repair(problems: List<MediaProblem>): AppResult<Int> = withContext(dispatchers.io) {
        gate.run {
            appCatching(mapError = { AppError.Storage("Repair failed", it) }) {
                var fixed = 0
                for (p in problems) {
                    val blob = backups.findBlob(p.sha256, p.size) ?: continue
                    val temp = Path(files.root, ".tmp", "repair-${p.assetId}")
                    SystemFileSystem.createDirectories(temp.parent!!)
                    if (BackupService.copyHashing(blob, temp) != p.sha256) { runCatching { SystemFileSystem.delete(temp) }; continue }
                    val target = files.resolve(p.path)
                    target.parent?.let { SystemFileSystem.createDirectories(it) }
                    SystemFileSystem.atomicMove(temp, target)
                    fixed++
                }
                log.i { "Repaired $fixed of ${problems.size} file(s) from backups" }
                fixed
            }
        }
    }

    /** Deletes files that nothing in the database names (leftovers of interrupted saves). */
    suspend fun removeUnusedFiles(): AppResult<Int> = withContext(dispatchers.io) {
        gate.run {
            appCatching(mapError = { AppError.Storage("Cleanup failed", it) }) {
                val known = provider.database.mediaAssetQueries.selectAllPaths().executeAsList().toHashSet()
                orphans(known).first.count { files.delete(it) }
            }
        }
    }

    /** Rebuilds the database file (VACUUM): reclaims space freed by deletions and defragments. */
    suspend fun compactDatabase(): AppResult<Long> = withContext(dispatchers.io) {
        gate.run {
            appCatching(mapError = { AppError.Database("The database could not be compacted", it) }) {
                val before = dbBytes()
                provider.driver.execute(null, "VACUUM", 0)
                (before - dbBytes()).coerceAtLeast(0).also { log.i { "Compacted the database (saved $it bytes)" } }
            }
        }
    }

    private fun dbBytes(): Long = listOf("", "-wal", "-shm").sumOf { SystemFileSystem.metadataOrNull(Path(directories.databaseFile.toString() + it))?.size ?: 0 }

    /**
     * DATABASE SALVAGE for a database that fails its check: every table is copied, row by row, into a fresh database
     * (rows that cannot be read are skipped and counted), then the live database is replaced by it in one transaction,
     * after a safety backup. Media files stay where they are.
     */
    suspend fun salvage(): AppResult<Pair<RestoreReport, Int>> = withContext(dispatchers.io) {
        val work = Path(directories.cache, "salvage")
        val target = Path(work, "salvaged.db")
        val prepared = gate.run {
            appCatching(mapError = { AppError.Database("Salvage failed", it) }) {
                BackupService.deleteTree(work)
                SystemFileSystem.createDirectories(work)
                var lost = 0
                val out = opener.open(target, GhostDatabase.Schema)
                try {
                    val main = provider.driver
                    for (t in SqlTables.dependencyOrder(main, SqlTables.tables(main))) {
                        val before = runCatching { SqlTables.count(main, t) }.getOrDefault(0)
                        val copied = runCatching { TableCopier.copy(main, out, t, orIgnore = true) }.getOrElse { e -> log.w(e) { "Table $t could not be read completely" }; 0 }
                        lost += (before - copied).toInt().coerceAtLeast(0)
                    }
                } finally { out.close() }
                lost
            }
        }
        val lost = when (prepared) { is AppResult.Err -> return@withContext prepared; is AppResult.Ok -> prepared.value }
        val manifest = BackupManifest(
            id = "salvage", kind = "salvage", createdAt = clock.now().toEpochMilliseconds(), appVersion = "", platform = "",
            schemaVersion = GhostDatabase.Schema.version, databaseSha256 = "", databaseSize = 0, counts = emptyMap(), media = emptyList(),
        )
        val source = RestoreSource(manifest, target, { m: BackupMedia -> runCatching { files.resolve(m.path) }.getOrNull()?.takeIf { SystemFileSystem.exists(it) } }, { BackupService.deleteTree(work) })
        when (val r = backups.restore(source, RestoreMode.REPLACE)) {
            is AppResult.Ok -> AppResult.Ok(r.value to lost).also { log.i { "Salvaged the database ($lost row(s) could not be read)" } }
            is AppResult.Err -> r
        }
    }
}

/**
 * Startup recovery, while the database is closed (it could not be opened, or Android found it damaged and Ghost Notes
 * moved it aside instead of deleting it). The damaged file is always kept in `backups/`.
 */
class DatabaseRecovery(
    private val directories: AppDirectories,
    private val provider: DatabaseProvider,
    private val backups: BackupService,
    private val files: MediaFileStore,
    private val clock: AppClock = AppClock.System,
) {
    private val log = Logger.withTag("Recovery")
    private val backupDir = Path(directories.root, "backups")
    private val marker = Path(backupDir, "database-damaged.txt")

    /** Set when Android found the database damaged at open and it was moved aside (the app then started empty). */
    fun damagedNotice(): String? = runCatching {
        if (!SystemFileSystem.exists(marker)) null else SystemFileSystem.source(marker).buffered().use { it.readByteArray().decodeToString().trim() }
    }.getOrNull()

    fun dismissNotice() { runCatching { SystemFileSystem.delete(marker) } }

    /** Moves the current database file (and journals) to `backups/damaged-<time>.db`. */
    fun keepDamagedCopy(): String? {
        val db = directories.databaseFile
        if (!SystemFileSystem.exists(db)) return null
        SystemFileSystem.createDirectories(backupDir)
        val name = "damaged-${clock.now().toEpochMilliseconds()}.db"
        SystemFileSystem.atomicMove(db, Path(backupDir, name))
        for (suffix in listOf("-wal", "-shm", "-journal")) {
            val f = Path(db.toString() + suffix)
            if (SystemFileSystem.exists(f)) runCatching { SystemFileSystem.atomicMove(f, Path(backupDir, name + suffix)) }
        }
        log.w { "Kept the damaged database as $name" }
        return name
    }

    /** Replaces the closed database with backup [id]'s copy and puts back media files that are missing. */
    fun restoreWhileClosed(id: String): AppResult<Int> = appCatching(mapError = { AppError.Storage("The backup could not be put back", it) }) {
        if (provider.isOpen) throw AppException(AppError.Validation("The database is open; use Restore in Backup & restore"))
        val backup = backups.summaries().firstOrNull { it.id == id } ?: throw AppException(AppError.NotFound("Backup"))
        val db = directories.databaseFile
        val snapshot = Path(backups.root, "snapshots", id, "database.db")
        if (Sha256.ofFile(snapshot) != backup.manifest.databaseSha256) throw AppException(AppError.Storage("That backup's database copy is damaged"))
        keepDamagedCopy()
        db.parent?.let { SystemFileSystem.createDirectories(it) }
        BackupService.copyHashing(snapshot, Path(db.toString() + ".restore"))
        SystemFileSystem.atomicMove(Path(db.toString() + ".restore"), db)
        var restored = 0
        for (m in backup.manifest.media) {
            val target = files.resolve(m.path)
            if (SystemFileSystem.metadataOrNull(target)?.size == m.size) continue
            val blob = backups.findBlob(m.sha256, m.size) ?: continue
            target.parent?.let { SystemFileSystem.createDirectories(it) }
            BackupService.copyHashing(blob, target)
            restored++
        }
        dismissNotice()
        log.i { "Put back backup $id while the database was closed ($restored file(s) restored)" }
        restored
    }

    /** Starts with an empty database; the damaged one is kept. */
    fun startFresh(): AppResult<String?> = appCatching(mapError = { AppError.Storage("Could not set the damaged database aside", it) }) {
        if (provider.isOpen) throw AppException(AppError.Validation("The database is open"))
        keepDamagedCopy().also { dismissNotice() }
    }
}

// ── Storage dashboard ───────────────────────────────────────────────────────────────────────────────────────────────

data class LargeGhost(val id: String, val title: String, val type: GhostObjectType, val bytes: Long, val trashed: Boolean)

data class StorageBreakdown(
    val mediaByKind: Map<MediaKind, Pair<Long, Long>>,
    val mediaByType: Map<GhostObjectType, Long>,
    val ownedBytes: Long,
    val trashCount: Long,
    val trashBytes: Long,
    val databaseBytes: Long,
    val mapBytes: Long,
    val backupBytes: Long,
    val backupCount: Int,
    val draftBytes: Long,
    val logBytes: Long,
    val cacheBytes: Long,
    val freeBytes: Long?,
    val largest: List<LargeGhost>,
) {
    val mediaBytes: Long get() = mediaByKind.values.sumOf { it.second }
    val totalBytes: Long get() = mediaBytes + databaseBytes + mapBytes + backupBytes + draftBytes + logBytes + cacheBytes
}

class StorageDashboard(
    private val provider: DatabaseProvider,
    private val directories: AppDirectories,
    private val backups: BackupService,
    private val drafts: DraftRecoveryStore,
    private val dispatchers: DispatcherProvider,
) {
    suspend fun measure(): AppResult<StorageBreakdown> = withContext(dispatchers.io) {
        appCatching(mapError = { AppError.Storage("Storage could not be measured", it) }) {
            val d = provider.driver
            val byKind = SqlTables.query(d, "SELECT kind, COUNT(*), COALESCE(SUM(size_bytes), 0) FROM media_asset GROUP BY kind") {
                MediaKind.fromStorageKey(it.getString(0)!!) to ((it.getLong(1) ?: 0) to (it.getLong(2) ?: 0))
            }.groupBy({ it.first }, { it.second }).mapValues { (_, v) -> v.sumOf { it.first } to v.sumOf { it.second } }
            val byType = SqlTables.query(d, "SELECT o.type, COALESCE(SUM(m.size_bytes), 0) FROM media_asset m JOIN ghost_object o ON o.id = m.object_id GROUP BY o.type") {
                GhostObjectType.fromStorageKey(it.getString(0)!!) to (it.getLong(1) ?: 0)
            }.toMap()
            val owned = SqlTables.query(d, "SELECT COALESCE(SUM(size_bytes), 0) FROM media_asset WHERE owner_ref IS NOT NULL") { it.getLong(0) ?: 0 }.first()
            val trash = SqlTables.query(d, "SELECT COUNT(DISTINCT o.id), COALESCE(SUM(m.size_bytes), 0) FROM ghost_object o LEFT JOIN media_asset m ON m.object_id = o.id WHERE o.trashed_at IS NOT NULL") {
                (it.getLong(0) ?: 0) to (it.getLong(1) ?: 0)
            }.first()
            val largest = SqlTables.query(d, "SELECT o.id, o.title, o.type, SUM(m.size_bytes) s, o.trashed_at FROM ghost_object o JOIN media_asset m ON m.object_id = o.id GROUP BY o.id ORDER BY s DESC LIMIT 8") {
                LargeGhost(it.getString(0)!!, it.getString(1)!!, GhostObjectType.fromStorageKey(it.getString(2)!!), it.getLong(3) ?: 0, it.getLong(4) != null)
            }
            val db = directories.databaseFile
            StorageBreakdown(
                mediaByKind = byKind, mediaByType = byType, ownedBytes = owned, trashCount = trash.first, trashBytes = trash.second,
                databaseBytes = listOf("", "-wal", "-shm").sumOf { SystemFileSystem.metadataOrNull(Path("$db$it"))?.size ?: 0 },
                mapBytes = directorySize(Path(directories.root, "maps")),
                backupBytes = backups.diskUsage(), backupCount = backups.backups.value.size,
                draftBytes = drafts.diskUsage(), logBytes = directorySize(directories.logs), cacheBytes = directorySize(directories.cache),
                freeBytes = directories.freeSpaceBytes(), largest = largest,
            )
        }
    }

    /** Removes temporary files (decrypted audio copies are removed by the vault on lock; this clears the rest). */
    suspend fun clearCache(vault: VaultSession): AppResult<Long> = withContext(dispatchers.io) {
        appCatching(mapError = { AppError.Storage("The cache could not be cleared", it) }) {
            val before = directorySize(directories.cache)
            vault.lockAll("cache cleared")
            if (SystemFileSystem.exists(directories.cache)) SystemFileSystem.list(directories.cache).forEach { BackupService.deleteTree(it) }
            before - directorySize(directories.cache)
        }
    }
}

// ── Privacy, housekeeping and erasing ───────────────────────────────────────────────────────────────────────────────

/** Counts every network request (only map tiles use the network), so Privacy can show exactly what left the device. */
class NetworkLog(private val clock: AppClock = AppClock.System) {
    data class Stats(val requests: Int = 0, val failures: Int = 0, val bytes: Long = 0, val hosts: Set<String> = emptySet(), val lastAtMs: Long? = null)
    private val _stats = MutableStateFlow(Stats())
    val stats: StateFlow<Stats> = _stats.asStateFlow()

    fun record(url: String, ok: Boolean, bytes: Long) {
        val host = url.substringAfter("://").substringBefore('/').substringBefore('?')
        _stats.update { it.copy(requests = it.requests + 1, failures = it.failures + if (ok) 0 else 1, bytes = it.bytes + bytes, hosts = it.hosts + host, lastAtMs = clock.now().toEpochMilliseconds()) }
    }
}

class LoggingHttpClient(private val inner: HttpClient, private val log: NetworkLog) : HttpClient {
    override suspend fun get(url: String, headers: Map<String, String>, timeoutMillis: Long): AppResult<HttpResponse> =
        inner.get(url, headers, timeoutMillis).also { r -> log.record(url, r is AppResult.Ok && r.value.isSuccess, (r as? AppResult.Ok)?.value?.body?.size?.toLong() ?: 0) }
}

/** Trash and location-history retention, run at startup and when the settings change. */
class Housekeeping(
    private val provider: DatabaseProvider,
    private val library: com.ghostnotes.shared.domain.library.LibraryRepository,
    private val dispatchers: DispatcherProvider,
    private val clock: AppClock = AppClock.System,
) {
    private val log = Logger.withTag("Housekeeping")

    /** Permanently deletes ghosts that have been in the trash for more than [days] days. */
    suspend fun emptyOldTrash(days: Int): AppResult<Int> {
        if (days <= 0) return AppResult.Ok(0)
        val cutoff = clock.now().toEpochMilliseconds() - days * DAY
        val ids = withContext(dispatchers.io) {
            runCatching { SqlTables.query(provider.driver, "SELECT id FROM ghost_object WHERE trashed_at IS NOT NULL AND trashed_at < $cutoff") { it.getString(0)!! } }.getOrDefault(emptyList())
        }
        if (ids.isEmpty()) return AppResult.Ok(0)
        return library.deletePermanently(ids.map { com.ghostnotes.shared.domain.model.GhostId(it) }).also { if (it is AppResult.Ok) log.i { "Emptied ${it.value} ghost(s) from the trash after $days days" } }
    }

    /** Forgets visits older than [days] days ([days] = 0 keeps them); [all] forgets every visit. */
    suspend fun forgetVisits(days: Int, all: Boolean = false): AppResult<Long> = withContext(dispatchers.io) {
        appCatching(mapError = { AppError.Database("Location history could not be cleared", it) }) {
            if (!all && days <= 0) return@appCatching 0L
            val where = if (all) "" else " WHERE arrived_at < ${clock.now().toEpochMilliseconds() - days * DAY}"
            val n = provider.driver.execute(null, "DELETE FROM location_visit$where", 0).value
            provider.driver.notifyListeners("location_visit")
            if (n > 0) log.i { "Forgot $n visit(s)" }
            n
        }
    }

    companion object { const val DAY = 86_400_000L }
}

/**
 * "Delete all my data": every row (ghosts, places, trails, settings, map cache), every media file, drafts, logs, the
 * cache, security settings and biometric keys, and — unless the user keeps them — all backups. Exported backup files
 * the user saved elsewhere are outside the app and are not touched.
 */
class DataEraser(
    private val provider: DatabaseProvider,
    private val files: MediaFileStore,
    private val directories: AppDirectories,
    private val backups: BackupService,
    private val drafts: DraftRecoveryStore,
    private val prefs: SecurePreferences,
    private val biometrics: com.ghostnotes.shared.platform.BiometricAuthenticator,
    private val vault: VaultSession,
    private val crash: CrashRecorder,
    private val gate: DataOperationGate,
    private val dispatchers: DispatcherProvider,
    private val afterErase: suspend () -> Unit = {},
) {
    private val log = Logger.withTag("Erase")

    suspend fun eraseEverything(keepBackups: Boolean): AppResult<Unit> = withContext(dispatchers.io) {
        gate.run {
            appCatching(mapError = { AppError.Storage("Not everything could be deleted", it) }) {
                vault.lockAll("erase")
                val d = provider.driver
                val all = provider.database.let { _ -> SqlTables.query(d, "SELECT name FROM sqlite_master WHERE type = 'table'") { it.getString(0)!! } }
                    .filter { !it.startsWith("sqlite_") && it != "android_metadata" }
                provider.database.transaction {
                    d.execute(null, "PRAGMA defer_foreign_keys = ON", 0)
                    SqlTables.dependencyOrder(d, all).asReversed().forEach { t -> d.execute(null, "DELETE FROM ${SqlTables.quote(t)}", 0) }
                }
                d.notifyListeners(*all.toTypedArray())
                runCatching { d.execute(null, "VACUUM", 0) }
                if (SystemFileSystem.exists(files.root)) SystemFileSystem.list(files.root).forEach { BackupService.deleteTree(it) }
                BackupService.deleteTree(Path(directories.root, "maps"))
                drafts.clearAll()
                if (!keepBackups) BackupService.deleteTree(backups.root)
                val s = prefs.settings.value
                biometrics.forget(com.ghostnotes.shared.domain.security.AppLockService.APP_ALIAS)
                s.ghostBiometrics.keys.forEach { biometrics.forget("ghostnotes.vault.$it") }
                s.collectionBiometrics.keys.forEach { biometrics.forget("ghostnotes.collection.$it") }
                prefs.clear()
                if (SystemFileSystem.exists(directories.cache)) SystemFileSystem.list(directories.cache).forEach { BackupService.deleteTree(it) }
                crash.clear()
                if (SystemFileSystem.exists(directories.logs)) SystemFileSystem.list(directories.logs).forEach { runCatching { SystemFileSystem.delete(it) } }
                backups.refresh()
                log.i { "All data erased (backups ${if (keepBackups) "kept" else "deleted"})" }
            }
        }.also { if (it is AppResult.Ok) runCatching { afterErase() } }
    }
}
