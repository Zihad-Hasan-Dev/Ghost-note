package com.ghostnotes.shared.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.ghostnotes.shared.core.AppClock
import com.ghostnotes.shared.core.DispatcherProvider
import com.ghostnotes.shared.core.IdGenerator
import com.ghostnotes.shared.data.db.DatabaseProvider
import com.ghostnotes.shared.data.db.SqlDriverFactory
import com.ghostnotes.shared.platform.AppDirectories
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.io.files.Path
import java.io.File
import java.nio.file.Files
import java.util.Properties
import kotlin.time.Instant

/** Runs everything on the calling thread, so tests are deterministic. */
object ImmediateDispatchers : DispatcherProvider {
    override val io: CoroutineDispatcher = Dispatchers.Unconfined
    override val default: CoroutineDispatcher = Dispatchers.Unconfined
    override val main: CoroutineDispatcher = Dispatchers.Unconfined
}

class TestClock(var millis: Long = 1_700_000_000_000) : AppClock {
    override fun now(): Instant = Instant.fromEpochMilliseconds(millis)
    fun advance(ms: Long) { millis += ms }
}

class SequentialIds(private val prefix: String = "id") : IdGenerator {
    private var n = 0
    override fun newId(): String = "$prefix-${++n}"
}

/** App folders inside a temporary directory, mirroring the on-device layout. */
class TempDirectories : AppDirectories {
    val base: File = Files.createTempDirectory("ghostnotes-test").toFile()
    override val root: Path = Path(base.absolutePath, "ghostnotes")
    override val media: Path = Path(base.absolutePath, "ghostnotes", "media")
    override val logs: Path = Path(base.absolutePath, "ghostnotes", "logs")
    override val cache: Path = Path(base.absolutePath, "cache")
    override val databaseFile: Path = Path(base.absolutePath, "databases", DatabaseProvider.DATABASE_NAME)
    override fun freeSpaceBytes(): Long? = base.usableSpace
    fun delete() { base.deleteRecursively() }
}

/** The production schema on a file-backed JDBC SQLite database, with foreign keys enforced like on the device. */
fun jdbcDriverFactory(dbFile: File): SqlDriverFactory = SqlDriverFactory { schema, _ ->
    dbFile.parentFile?.mkdirs()
    JdbcSqliteDriver("jdbc:sqlite:${dbFile.absolutePath}", Properties().apply { put("foreign_keys", "true"); put("secure_delete", "true") }, schema)
}

/** Phase 9: database files at explicit paths (snapshots, staged imports), like the platform openers. */
val jdbcFileOpener = com.ghostnotes.shared.data.backup.DatabaseFileOpener { file, schema ->
    File(file.toString()).parentFile?.mkdirs()
    JdbcSqliteDriver("jdbc:sqlite:$file", Properties(), schema)
}

fun newProvider(dirs: TempDirectories, clock: AppClock = TestClock()): DatabaseProvider =
    DatabaseProvider(jdbcDriverFactory(File(dirs.databaseFile.toString())), dirs.databaseFile, Path(dirs.root, "backups"), clock)
