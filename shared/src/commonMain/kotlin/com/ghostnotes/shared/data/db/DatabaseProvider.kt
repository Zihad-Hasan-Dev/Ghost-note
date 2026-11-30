package com.ghostnotes.shared.data.db

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import co.touchlab.kermit.Logger
import com.ghostnotes.shared.core.AppClock
import com.ghostnotes.shared.db.GhostDatabase
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readByteArray

/** Creates the native SQLite driver: AndroidSqliteDriver, NativeSqliteDriver, or JDBC in tests. */
fun interface SqlDriverFactory {
    fun create(schema: SqlSchema<QueryResult.Value<Unit>>, name: String): SqlDriver
}

/**
 * Opens the database lazily and safely.
 *
 * - Before the first open, reads `user_version` straight from the file header. If a migration is
 *   needed, copies the database file to `backups/` first, so a failed migration cannot lose data.
 * - The platform drivers enable foreign keys (the cascade deletes depend on them).
 * - If opening fails, the exception is not cached. The next access tries again, which is what the
 *   startup screen's "Retry" button does.
 */
class DatabaseProvider(
    private val driverFactory: SqlDriverFactory,
    private val databaseFile: Path?,
    private val backupDirectory: Path?,
    private val clock: AppClock = AppClock.System,
    val name: String = DATABASE_NAME,
) {
    private val log = Logger.withTag("Database")

    private val driverLazy = lazy {
        backupIfMigrationPending()
        log.i { "Opening database '$name' (schema v${GhostDatabase.Schema.version})" }
        driverFactory.create(GhostDatabase.Schema, name)
    }
    val driver: SqlDriver by driverLazy
    val database: GhostDatabase by lazy { GhostDatabase(driver) }

    val isOpen: Boolean get() = driverLazy.isInitialized()

    fun close() {
        if (driverLazy.isInitialized()) driver.close()
    }

    private fun backupIfMigrationPending() {
        val file = databaseFile ?: return
        val dir = backupDirectory ?: return
        val existing = readUserVersion(file) ?: return
        val target = GhostDatabase.Schema.version
        when {
            existing == 0L -> return // a new or empty file, nothing to protect
            existing < target -> {
                val stamp = clock.now().toEpochMilliseconds()
                runCatching {
                    SystemFileSystem.createDirectories(dir)
                    copy(file, Path(dir, "ghostnotes-v$existing-$stamp.db"))
                    val wal = Path(file.parent!!, file.name + "-wal")
                    if (SystemFileSystem.exists(wal)) copy(wal, Path(dir, "ghostnotes-v$existing-$stamp.db-wal"))
                    log.i { "Backed up database before migrating v$existing → v$target" }
                }.onFailure { log.e(it) { "Pre-migration backup failed; migration will still run" } }
            }
            existing > target -> log.w { "Database v$existing is newer than this build (v$target). Downgrade is not supported." }
        }
    }

    private fun copy(from: Path, to: Path) {
        SystemFileSystem.source(from).buffered().use { src ->
            SystemFileSystem.sink(to).buffered().use { dst -> dst.transferFrom(src) }
        }
    }

    companion object {
        const val DATABASE_NAME = "ghostnotes.db"

        /** SQLite stores `user_version` as a 4-byte big-endian int at offset 60 of the header. */
        fun readUserVersion(file: Path): Long? = runCatching {
            if (!SystemFileSystem.exists(file)) return null
            val header = SystemFileSystem.source(file).buffered().use { it.readByteArray(100) }
            if (header.size < 64) return null
            val magic = header.copyOfRange(0, 15).decodeToString()
            if (magic != "SQLite format 3") return null
            ((header[60].toLong() and 0xFF) shl 24) or ((header[61].toLong() and 0xFF) shl 16) or
                ((header[62].toLong() and 0xFF) shl 8) or (header[63].toLong() and 0xFF)
        }.getOrNull()
    }
}
