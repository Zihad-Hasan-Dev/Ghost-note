package com.ghostnotes.shared.platform

import co.touchlab.sqliter.longForQuery
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import app.cash.sqldelight.driver.native.NativeSqliteDriver
import com.ghostnotes.shared.core.AppInfo
import com.ghostnotes.shared.core.Platform
import com.ghostnotes.shared.data.db.DatabaseProvider
import com.ghostnotes.shared.data.db.SqlDriverFactory
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kotlinx.io.files.Path
import platform.CoreCrypto.CC_SHA256
import platform.CoreCrypto.CC_SHA256_DIGEST_LENGTH
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSBundle
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileSystemFreeSize
import platform.Foundation.NSNumber
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSUserDomainMask
import platform.UIKit.UIDevice

actual object Hashing {
    actual fun sha256Hex(bytes: ByteArray): String {
        val digest = UByteArray(CC_SHA256_DIGEST_LENGTH)
        digest.usePinned { out ->
            if (bytes.isEmpty()) {
                CC_SHA256(null, 0u, out.addressOf(0))
            } else {
                bytes.usePinned { input -> CC_SHA256(input.addressOf(0), bytes.size.convert(), out.addressOf(0)) }
            }
        }
        return digest.joinToString("") { it.toString(16).padStart(2, '0') }
    }
}

/**
 * Data lives in Application Support/GhostNotes, which is private to the app. That folder is
 * flagged as excluded from iCloud backup, because Ghost Notes never uploads data automatically.
 * Phase 9 adds explicit, user-started local backups.
 */
class IosAppDirectories : AppDirectories {
    private val supportDir: String =
        (NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true).first() as String) + "/GhostNotes"
    private val cachesDir: String =
        (NSSearchPathForDirectoriesInDomains(NSCachesDirectory, NSUserDomainMask, true).first() as String) + "/GhostNotes"

    override val root: Path = Path(supportDir)
    override val media: Path = Path(supportDir, "media")
    override val logs: Path = Path(supportDir, "logs")
    override val cache: Path = Path(cachesDir)
    val databaseDirectory: String = "$supportDir/databases"
    override val databaseFile: Path = Path(databaseDirectory, DatabaseProvider.DATABASE_NAME)

    init {
        NSFileManager.defaultManager.createDirectoryAtPath(supportDir, true, null, null)
        NSFileManager.defaultManager.createDirectoryAtPath(databaseDirectory, true, null, null)
        NSURL.fileURLWithPath(supportDir).setResourceValue(true, NSURLIsExcludedFromBackupKey, null)
    }

    override fun freeSpaceBytes(): Long? = runCatching {
        val attrs = NSFileManager.defaultManager.attributesOfFileSystemForPath(supportDir, null)
        (attrs?.get(NSFileSystemFreeSize) as? NSNumber)?.longLongValue
    }.getOrNull()
}

class IosSqlDriverFactory(private val directories: IosAppDirectories) : SqlDriverFactory {
    override fun create(schema: SqlSchema<QueryResult.Value<Unit>>, name: String): SqlDriver =
        NativeSqliteDriver(
            schema = schema,
            name = name,
            onConfiguration = { config ->
                config.copy(
                    extendedConfig = config.extendedConfig.copy(
                        foreignKeyConstraints = true,
                        basePath = directories.databaseDirectory,
                    ),
                    // Phase 9: deleted rows are overwritten in the file (permanent deletion).
                    lifecycleConfig = config.lifecycleConfig.copy(
                        onCreateConnection = { conn ->
                            config.lifecycleConfig.onCreateConnection(conn)
                            conn.longForQuery("PRAGMA secure_delete = ON")
                        },
                    ),
                )
            },
        )
}

/** Phase 9: opens database files at a path (backup snapshots, staged imports). */
class IosDatabaseFileOpener : com.ghostnotes.shared.data.backup.DatabaseFileOpener {
    override fun open(file: kotlinx.io.files.Path, schema: SqlSchema<QueryResult.Value<Unit>>): SqlDriver {
        val dir = file.parent?.toString() ?: error("no folder")
        NSFileManager.defaultManager.createDirectoryAtPath(dir, true, null, null)
        return NativeSqliteDriver(
            schema = schema,
            name = file.name,
            onConfiguration = { config -> config.copy(extendedConfig = config.extendedConfig.copy(basePath = dir)) },
        )
    }
}

fun iosAppInfo(): AppInfo {
    val bundle = NSBundle.mainBundle
    val version = bundle.objectForInfoDictionaryKey("CFBundleShortVersionString") as? String ?: "unknown"
    val build = (bundle.objectForInfoDictionaryKey("CFBundleVersion") as? String)?.toIntOrNull() ?: 0
    val device = UIDevice.currentDevice
    return AppInfo(
        appName = "Ghost Notes",
        versionName = version,
        versionCode = build,
        isDebugBuild = isDebugBinary(),
        platform = Platform.IOS,
        osVersion = "${device.systemName} ${device.systemVersion}",
        deviceModel = device.model,
    )
}

@OptIn(kotlin.experimental.ExperimentalNativeApi::class)
private fun isDebugBinary(): Boolean = kotlin.native.Platform.isDebugBinary
