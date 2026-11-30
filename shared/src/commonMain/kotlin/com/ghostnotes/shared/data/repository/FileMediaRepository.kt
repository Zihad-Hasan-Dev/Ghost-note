package com.ghostnotes.shared.data.repository

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import co.touchlab.kermit.Logger
import com.ghostnotes.shared.core.AppClock
import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppException
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.core.DispatcherProvider
import com.ghostnotes.shared.core.IdGenerator
import com.ghostnotes.shared.core.appCatching
import com.ghostnotes.shared.data.media.MediaFileStore
import com.ghostnotes.shared.data.media.directorySize
import com.ghostnotes.shared.data.toDomain
import com.ghostnotes.shared.db.GhostDatabase
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.MediaAsset
import com.ghostnotes.shared.domain.model.MediaIntegrity
import com.ghostnotes.shared.domain.model.MediaKind
import com.ghostnotes.shared.domain.model.StorageUsage
import com.ghostnotes.shared.domain.repository.MediaRepository
import com.ghostnotes.shared.platform.AppDirectories
import com.ghostnotes.shared.platform.Hashing
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.io.buffered
import kotlinx.io.files.SystemFileSystem

class FileMediaRepository(
    private val database: GhostDatabase,
    private val files: MediaFileStore,
    private val directories: AppDirectories,
    private val dispatchers: DispatcherProvider,
    private val clock: AppClock = AppClock.System,
    private val ids: IdGenerator = IdGenerator.Uuid,
    /** Keys of unlocked password-protected ghosts (Phase 7). Null in tests that do not need it. */
    private val vault: com.ghostnotes.shared.domain.special.VaultKeys? = null,
) : MediaRepository {
    private val log = Logger.withTag("Media")
    private val q get() = database.mediaAssetQueries

    override fun observeForObject(objectId: GhostId): Flow<List<MediaAsset>> =
        q.selectForObject(objectId.value).asFlow().mapToList(dispatchers.io).map { rows -> rows.map { it.toDomain() } }

    override suspend fun get(assetId: String): AppResult<MediaAsset> = dispatchers.db("load media") {
        q.selectById(assetId).executeAsOneOrNull()?.toDomain() ?: throw AppException(AppError.NotFound("Media $assetId"))
    }

    override suspend fun store(
        kind: MediaKind,
        bytes: ByteArray,
        mimeType: String,
        extension: String,
        objectId: GhostId?,
    ): AppResult<MediaAsset> = withContext(dispatchers.io) {
        appCatching(mapError = { AppError.Storage("Could not save media file", it) }) {
            if (bytes.isEmpty()) throw AppException(AppError.Validation("Media file is empty"))
            val safeExt = extension.lowercase().filter { it.isLetterOrDigit() }.take(8).ifEmpty { "bin" }
            val id = ids.newId()
            val relative = "${kind.directoryName}/$id.$safeExt"
            val asset = MediaAsset(
                id = id,
                objectId = objectId,
                kind = kind,
                relativePath = relative,
                mimeType = mimeType,
                sizeBytes = bytes.size.toLong(),
                sha256 = Hashing.sha256Hex(bytes),
                createdAt = clock.now(),
            )
            files.writeAtomically(relative, bytes)
            try {
                q.insert(
                    asset.id, asset.objectId?.value, asset.kind.storageKey, asset.relativePath,
                    asset.mimeType, asset.sizeBytes, asset.sha256, asset.createdAt.toEpochMilliseconds(),
                )
            } catch (t: Throwable) {
                files.delete(relative) // roll back the file so no orphan is left
                throw AppException(AppError.Database("Could not record media file", t))
            }
            log.i { "Stored ${kind.storageKey} media $id (${bytes.size} bytes)" }
            asset
        }
    }

    override suspend fun read(asset: MediaAsset): AppResult<ByteArray> = withContext(dispatchers.io) {
        appCatching(mapError = { AppError.Storage("Could not read media file ${asset.relativePath}", it) }) {
            decrypt(asset, rawBytes(asset))
        }
    }

    override suspend fun readRaw(asset: MediaAsset): AppResult<ByteArray> = withContext(dispatchers.io) {
        appCatching(mapError = { AppError.Storage("Could not read media file ${asset.relativePath}", it) }) { rawBytes(asset) }
    }

    private fun rawBytes(asset: MediaAsset): ByteArray {
        if (!files.exists(asset.relativePath)) throw AppException(AppError.NotFound("Media file ${asset.relativePath}"))
        return files.read(asset.relativePath)
    }

    /** Encrypted files (a password-protected ghost) are decrypted with the session key, or refused while locked. */
    private fun decrypt(asset: MediaAsset, bytes: ByteArray): ByteArray {
        if (!com.ghostnotes.shared.domain.special.VaultCrypto.isSealed(bytes)) return bytes
        val key = asset.objectId?.let { vault?.keyFor(it) } ?: throw AppException(AppError.Validation("This ghost is locked"))
        return com.ghostnotes.shared.domain.special.VaultCrypto.open(key, bytes) ?: throw AppException(AppError.Storage("This file is damaged or was changed"))
    }

    override suspend fun delete(assetId: String): AppResult<Unit> = dispatchers.db("delete media") {
        val row = q.selectById(assetId).executeAsOneOrNull() ?: throw AppException(AppError.NotFound("Media $assetId"))
        q.deleteById(assetId)
        if (!files.delete(row.relative_path)) log.w { "Media row $assetId removed but file could not be deleted" }
    }

    override suspend fun verify(asset: MediaAsset): MediaIntegrity = withContext(dispatchers.io) {
        val size = files.size(asset.relativePath) ?: return@withContext MediaIntegrity.MISSING
        if (size != asset.sizeBytes) return@withContext MediaIntegrity.SIZE_MISMATCH
        val actual = runCatching { Hashing.sha256Hex(files.read(asset.relativePath)) }.getOrNull()
        if (actual != asset.sha256) MediaIntegrity.CHECKSUM_MISMATCH else MediaIntegrity.OK
    }

    override suspend fun absolutePath(asset: MediaAsset): String = withContext(dispatchers.io) {
        val path = files.resolve(asset.relativePath)
        val v = vault ?: return@withContext path.toString()
        val head = runCatching { files.read(asset.relativePath) }.getOrNull() ?: return@withContext path.toString()
        if (!com.ghostnotes.shared.domain.special.VaultCrypto.isSealed(head)) return@withContext path.toString()
        // A platform player needs a file: write a decrypted copy to the private cache, deleted when the app locks.
        val plain = decrypt(asset, head)
        if (!SystemFileSystem.exists(v.plainCache)) SystemFileSystem.createDirectories(v.plainCache)
        val out = kotlinx.io.files.Path(v.plainCache, "${asset.id}.${asset.relativePath.substringAfterLast('.', "bin")}")
        SystemFileSystem.sink(out).buffered().use { it.write(plain) }
        out.toString()
    }

    override suspend fun storageUsage(): StorageUsage = withContext(dispatchers.io) {
        val totals = runCatching { q.totals().executeAsOne() }.getOrNull()
        val dbFile = directories.databaseFile
        val dbBytes = listOf(dbFile.toString(), "$dbFile-wal", "$dbFile-shm").sumOf {
            SystemFileSystem.metadataOrNull(kotlinx.io.files.Path(it))?.size ?: 0L
        }
        StorageUsage(
            mediaBytes = directorySize(directories.media),
            mediaFileCount = totals?.files?.toInt() ?: 0,
            databaseBytes = dbBytes,
            logBytes = directorySize(directories.logs),
            freeBytes = directories.freeSpaceBytes(),
        )
    }
}
