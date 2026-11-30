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
import com.ghostnotes.shared.core.getOrThrow
import com.ghostnotes.shared.data.GhostJson
import com.ghostnotes.shared.data.decodeContent
import com.ghostnotes.shared.data.media.MediaFileStore
import com.ghostnotes.shared.db.GhostDatabase
import com.ghostnotes.shared.db.Model_asset
import com.ghostnotes.shared.domain.model.GhostContent
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.model.MediaKind
import com.ghostnotes.shared.domain.model.Model3D
import com.ghostnotes.shared.domain.model3d.ModelAsset
import com.ghostnotes.shared.domain.model3d.ModelAssetRepository
import com.ghostnotes.shared.domain.model3d.ModelBaker
import com.ghostnotes.shared.domain.model3d.ModelFormat
import com.ghostnotes.shared.domain.model3d.ModelImport
import com.ghostnotes.shared.domain.model3d.ModelImportException
import com.ghostnotes.shared.domain.model3d.ModelInfo
import com.ghostnotes.shared.domain.repository.MediaRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlin.time.Instant

internal fun modelOwner(id: String) = "model:$id"

/**
 * The local 3D model library (Phase 8). A file is parsed before it is accepted (so a broken file never enters the
 * library), stored as media owned by the model ("model:<id>"), and recorded with facts about it.
 */
class SqlModelAssetRepository(
    private val database: GhostDatabase,
    private val media: MediaRepository,
    private val files: MediaFileStore,
    private val dispatchers: DispatcherProvider,
    private val clock: AppClock = AppClock.System,
    private val ids: IdGenerator = IdGenerator.Uuid,
) : ModelAssetRepository {
    private val log = Logger.withTag("Models")
    private val q get() = database.modelAssetQueries

    private fun Model_asset.toDomain() = ModelAsset(
        id = id, name = name, format = ModelFormat.fromKey(format) ?: ModelFormat.GLB, fileAssetId = file_asset_id, originalName = original_name,
        info = runCatching { GhostJson.decodeFromString(ModelInfo.serializer(), info_json) }.getOrDefault(ModelInfo()),
        createdAt = Instant.fromEpochMilliseconds(created_at), updatedAt = Instant.fromEpochMilliseconds(updated_at),
    )

    override fun observeAll(): Flow<List<ModelAsset>> = q.selectModels().asFlow().mapToList(dispatchers.io).map { r -> r.map { it.toDomain() } }

    override fun observeUsage(): Flow<Map<String, Int>> = database.ghostObjectQueries.selectAll().asFlow().mapToList(dispatchers.io).map { rows -> usage(rows.filter { it.type == GhostObjectType.MODEL_3D.storageKey }.map { it.content_json }) }

    private fun usage(contents: List<String>): Map<String, Int> {
        val out = HashMap<String, Int>()
        for (json in contents) {
            val c = runCatching { decodeContent(json) }.getOrNull()
            (c as? Model3D)?.modelId?.let { out[it] = (out[it] ?: 0) + 1 }
        }
        return out
    }

    /**
     * Password-protected 3D ghosts keep their content encrypted, so which model they use cannot be read without the
     * password. Deleting a model is refused while any exists, so a locked ghost never loses its model.
     */
    private fun protectedModelGhosts(contents: List<String>): Int =
        contents.count { (runCatching { decodeContent(it) }.getOrNull() as? GhostContent.Protected)?.originalKind == GhostObjectType.MODEL_3D.storageKey }

    override suspend fun get(id: String): AppResult<ModelAsset> = dispatchers.db("load model") {
        q.selectModel(id).executeAsOneOrNull()?.toDomain() ?: throw AppException(AppError.NotFound("Model $id"))
    }

    override suspend fun import(fileName: String, bytes: ByteArray): AppResult<ModelAsset> {
        val parsed = try {
            withContext(dispatchers.default) {
                val m = ModelImport.parse(fileName, bytes)
                val baked = ModelBaker.bake(m)
                val b = ModelBaker.bounds(baked.mesh.vertices)
                m to ModelInfo(m.triangleCount, m.vertexCount, m.meshes.size, m.materials.size, m.images.count { it.isNotEmpty() }, bytes.size.toLong(),
                    b[3] - b[0], b[4] - b[1], b[5] - b[2], m.warnings.distinct().take(8))
            }
        } catch (e: ModelImportException) {
            return AppResult.Err(AppError.Validation(e.message ?: "This 3D file could not be read"))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            log.w(e) { "Import failed" }
            return AppResult.Err(AppError.Validation("This 3D file could not be read (${e.message ?: e::class.simpleName})"))
        }
        val (model, info) = parsed
        val ext = model.format.extensions.first()
        val mime = when (model.format) { ModelFormat.GLB -> "model/gltf-binary"; ModelFormat.GLTF -> "model/gltf+json"; ModelFormat.OBJ -> "model/obj" }
        val stored = when (val r = media.store(MediaKind.MODEL_3D, bytes, mime, ext, objectId = null)) { is AppResult.Ok -> r.value; is AppResult.Err -> return r }
        val id = ids.newId()
        val name = fileName.substringBeforeLast('.').replace('_', ' ').trim().ifBlank { "Model" }.take(ModelAsset.NAME_MAX)
        val r = dispatchers.db("save model") {
            database.transactionWithResult {
                val now = clock.now().toEpochMilliseconds()
                q.insertModel(id, name, model.format.key, stored.id, fileName.take(200), GhostJson.encodeToString(ModelInfo.serializer(), info), now, now)
                database.mediaAssetQueries.setOwner(modelOwner(id), stored.id)
                q.selectModel(id).executeAsOne().toDomain()
            }
        }
        if (r is AppResult.Err) { runCatching { database.mediaAssetQueries.deleteById(stored.id) }; files.delete(stored.relativePath) }
        else log.i { "Imported ${model.format.label} '$name' (${info.triangles} triangles)" }
        return r
    }

    override suspend fun rename(id: String, name: String): AppResult<Unit> = dispatchers.db("rename model") {
        val n = name.trim()
        if (n.isEmpty()) throw AppException(AppError.Validation("Give the model a name"))
        q.renameModel(n.take(ModelAsset.NAME_MAX), clock.now().toEpochMilliseconds(), id)
    }

    override suspend fun delete(id: String): AppResult<Unit> = dispatchers.db("delete model") {
        val path = database.transactionWithResult {
            val row = q.selectModel(id).executeAsOneOrNull() ?: throw AppException(AppError.NotFound("Model $id"))
            val used = usage(database.ghostObjectQueries.selectAll().executeAsList().filter { it.type == GhostObjectType.MODEL_3D.storageKey }.map { it.content_json })[id] ?: 0
            if (used > 0) throw AppException(AppError.Validation("Used by $used ghost${if (used == 1) "" else "s"} (including the trash). Change or delete them first."))
            val locked = protectedModelGhosts(database.ghostObjectQueries.selectAll().executeAsList().filter { it.type == GhostObjectType.MODEL_3D.storageKey }.map { it.content_json })
            if (locked > 0) throw AppException(AppError.Validation("$locked password-protected 3D ghost${if (locked == 1) "" else "s"} might use it (their content is encrypted). Remove their password or delete them first."))
            val file = database.mediaAssetQueries.selectById(row.file_asset_id).executeAsOneOrNull()
            database.mediaAssetQueries.deleteForOwner(modelOwner(id))
            q.deleteModel(id)
            file?.relative_path
        }
        path?.let { files.delete(it) }
        log.i { "Deleted model $id" }
    }

    override suspend fun bytes(id: String): AppResult<ByteArray> = runCatching {
        val m = get(id).getOrThrow()
        media.read(media.get(m.fileAssetId).getOrThrow()).getOrThrow()
    }.fold({ AppResult.Ok(it) }, { AppResult.Err(AppError.Storage("The model file could not be read", it)) })
}
