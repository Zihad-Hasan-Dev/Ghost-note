package com.ghostnotes.shared.domain.model3d

import com.ghostnotes.shared.core.AppResult
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import kotlin.time.Instant

/** Facts about an imported model, computed when it is imported. */
@Serializable
data class ModelInfo(
    val triangles: Int = 0,
    val vertices: Int = 0,
    val meshes: Int = 0,
    val materials: Int = 0,
    val textures: Int = 0,
    val sizeBytes: Long = 0,
    /** Proportions after normalising (largest side 1). */
    val extentX: Float = 1f,
    val extentY: Float = 1f,
    val extentZ: Float = 1f,
    val warnings: List<String> = emptyList(),
)

/** A model in the local 3D model library. Its file is stored once and used by any number of 3D ghosts. */
data class ModelAsset(
    val id: String,
    val name: String,
    val format: ModelFormat,
    val fileAssetId: String,
    val originalName: String,
    val info: ModelInfo,
    val createdAt: Instant,
    val updatedAt: Instant,
) {
    companion object {
        const val NAME_MAX = 80
    }
}

interface ModelAssetRepository {
    fun observeAll(): Flow<List<ModelAsset>>
    /** How many ghosts (including ones in the trash) use each model. */
    fun observeUsage(): Flow<Map<String, Int>>
    suspend fun get(id: String): AppResult<ModelAsset>

    /** Checks and stores a 3D file. Fails with a clear message if it cannot be read, has no triangles or is too big. */
    suspend fun import(fileName: String, bytes: ByteArray): AppResult<ModelAsset>
    suspend fun rename(id: String, name: String): AppResult<Unit>
    /** Deletes the model and its file. Refused while any ghost uses it (delete or change those first). */
    suspend fun delete(id: String): AppResult<Unit>
    /** The original file. */
    suspend fun bytes(id: String): AppResult<ByteArray>
}
