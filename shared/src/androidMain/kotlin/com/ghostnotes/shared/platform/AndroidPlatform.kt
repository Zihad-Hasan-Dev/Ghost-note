package com.ghostnotes.shared.platform

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import androidx.sqlite.db.SupportSQLiteDatabase
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import com.ghostnotes.shared.core.AppInfo
import com.ghostnotes.shared.core.Platform
import com.ghostnotes.shared.data.db.SqlDriverFactory
import kotlinx.io.files.Path
import java.io.File
import java.security.MessageDigest

actual object Hashing {
    actual fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

class AndroidAppDirectories(context: Context) : AppDirectories {
    private val filesRoot = File(context.filesDir, "ghostnotes")
    override val root: Path = Path(filesRoot.absolutePath)
    override val media: Path = Path(File(filesRoot, "media").absolutePath)
    override val logs: Path = Path(File(filesRoot, "logs").absolutePath)
    override val cache: Path = Path(File(context.cacheDir, "ghostnotes").absolutePath)
    override val databaseFile: Path = Path(context.getDatabasePath(com.ghostnotes.shared.data.db.DatabaseProvider.DATABASE_NAME).absolutePath)
    override fun freeSpaceBytes(): Long? = runCatching { filesRoot.apply { mkdirs() }.usableSpace }.getOrNull()
}

class AndroidSqlDriverFactory(private val context: Context, private val damagedDir: File? = null) : SqlDriverFactory {
    override fun create(schema: app.cash.sqldelight.db.SqlSchema<app.cash.sqldelight.db.QueryResult.Value<Unit>>, name: String) =
        AndroidSqliteDriver(
            schema = schema,
            context = context,
            name = name,
            callback = object : AndroidSqliteDriver.Callback(schema) {
                override fun onConfigure(db: SupportSQLiteDatabase) {
                    super.onConfigure(db)
                    // Required for ON DELETE CASCADE between objects, placements and media.
                    db.setForeignKeyConstraintsEnabled(true)
                    // Phase 9: deleted rows are overwritten with zeros in the file, so permanently deleted content
                    // does not linger in free pages.
                    db.query("PRAGMA secure_delete = ON").close()
                }

                /**
                 * Phase 9: Android's default reaction to a corrupt database is to delete the file. Ghost Notes moves it
                 * aside instead (backups/damaged-…) and leaves a note, so the app can offer a restore and nothing is
                 * thrown away.
                 */
                override fun onCorruption(db: SupportSQLiteDatabase) {
                    val path = db.path
                    runCatching { if (db.isOpen) db.close() }
                    if (path == null || path == ":memory:") return
                    val dir = damagedDir ?: File(File(path).parentFile, "damaged")
                    DatabaseDamage.keepAside(File(path), dir)
                }
            },
        )
}

/** Phase 9: moves a damaged database (and its journal files) aside and records it for the recovery screen. */
object DatabaseDamage {
    const val MARKER = "database-damaged.txt"

    fun keepAside(file: File, dir: File) {
        dir.mkdirs()
        val stamp = System.currentTimeMillis()
        val kept = File(dir, "damaged-$stamp.db")
        runCatching { if (file.exists() && !file.renameTo(kept)) { file.copyTo(kept, overwrite = true); file.delete() } }
        for (suffix in listOf("-wal", "-shm", "-journal")) {
            val f = File(file.path + suffix)
            runCatching { if (f.exists() && !f.renameTo(File(kept.path + suffix))) f.delete() }
        }
        runCatching { File(dir, MARKER).writeText(kept.name) }
    }
}

/** Phase 9: opens database files at a path (backup snapshots, staged imports). */
class AndroidDatabaseFileOpener(private val context: Context) : com.ghostnotes.shared.data.backup.DatabaseFileOpener {
    override fun open(file: Path, schema: app.cash.sqldelight.db.SqlSchema<app.cash.sqldelight.db.QueryResult.Value<Unit>>): app.cash.sqldelight.db.SqlDriver {
        File(file.toString()).parentFile?.mkdirs()
        // An absolute name is used as the path (Context.getDatabasePath accepts absolute paths).
        return AndroidSqliteDriver(schema = schema, context = context, name = file.toString())
    }
}

fun androidAppInfo(context: Context): AppInfo {
    val pm = context.packageManager
    @Suppress("DEPRECATION")
    val info = pm.getPackageInfo(context.packageName, 0)
    val versionCode = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode.toInt() else @Suppress("DEPRECATION") info.versionCode
    return AppInfo(
        appName = "Ghost Notes",
        versionName = info.versionName ?: "unknown",
        versionCode = versionCode,
        isDebugBuild = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0,
        platform = Platform.ANDROID,
        osVersion = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
        deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}",
    )
}
