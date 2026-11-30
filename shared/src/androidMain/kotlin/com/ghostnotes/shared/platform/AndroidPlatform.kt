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

class AndroidSqlDriverFactory(private val context: Context) : SqlDriverFactory {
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
                }
            },
        )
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
