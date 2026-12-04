package com.ghostnotes.ui.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.core.DispatcherProvider
import com.ghostnotes.shared.domain.model3d.BakedModel
import com.ghostnotes.shared.domain.model3d.ModelAssetRepository
import com.ghostnotes.shared.domain.model3d.ModelBaker
import com.ghostnotes.shared.domain.model3d.ModelImport
import com.ghostnotes.shared.domain.model3d.TextureSampler
import com.ghostnotes.ui.platform.ImageCodec
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

/**
 * Loads models from the 3D model library ready to draw: parses the file, decodes its textures (the platform image
 * codec) and bakes colours per corner. Kept in a small cache, because parsing a large model takes a moment.
 */
class ModelLoader(
    private val models: ModelAssetRepository,
    private val dispatchers: DispatcherProvider,
    /** Phase 10: triangles and cache size for this device. */
    private val budget: com.ghostnotes.shared.core.PerformanceBudget = com.ghostnotes.shared.core.FixedDeviceProfile().budget,
    pressure: com.ghostnotes.shared.core.MemoryPressure? = null,
) {
    private val mutex = Mutex()
    private val cache = LinkedHashMap<String, BakedModel>()

    init {
        pressure?.register("models") { level ->
            if (level != com.ghostnotes.shared.core.TrimLevel.BACKGROUND && mutex.tryLock()) {
                try { cache.clear() } finally { mutex.unlock() }
            }
        }
    }

    suspend fun baked(modelId: String): AppResult<BakedModel> {
        mutex.withLock { cache.remove(modelId)?.let { cache[modelId] = it; return AppResult.Ok(it) } }
        val asset = when (val r = models.get(modelId)) { is AppResult.Ok -> r.value; is AppResult.Err -> return r }
        val bytes = when (val r = models.bytes(modelId)) { is AppResult.Ok -> r.value; is AppResult.Err -> return r }
        val baked = try {
            withContext(dispatchers.default) {
                val parsed = ModelImport.parse(asset.originalName.ifBlank { "model.${asset.format.extensions.first()}" }, bytes)
                val textures = parsed.images.map { img ->
                    if (img.isEmpty()) null else ImageCodec.decode(img, TEXTURE_MAX)?.let { bmp ->
                        val px = IntArray(bmp.width * bmp.height)
                        bmp.readPixels(px, 0, 0, bmp.width, bmp.height)
                        Triple(px, bmp.width, bmp.height)
                    }
                }
                val sampler = TextureSampler { image, u, v ->
                    val t = textures.getOrNull(image) ?: return@TextureSampler null
                    val (px, w, h) = t
                    // Repeat wrapping (glTF's default sampler).
                    val x = (((u % 1f) + 1f) % 1f * w).toInt().coerceIn(0, w - 1)
                    val y = (((v % 1f) + 1f) % 1f * h).toInt().coerceIn(0, h - 1)
                    val p = px[y * w + x]
                    floatArrayOf(((p ushr 16) and 0xFF) / 255f, ((p ushr 8) and 0xFF) / 255f, (p and 0xFF) / 255f)
                }
                // Phase 10: a level of detail the device can draw every frame (the file keeps every triangle).
                com.ghostnotes.shared.domain.model3d.MeshSimplifier.simplify(ModelBaker.bake(parsed, sampler), budget.modelTriangles)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            return AppResult.Err(AppError.Storage("The model could not be read: ${e.message}", e))
        }
        mutex.withLock {
            cache[modelId] = baked
            while (cache.size > budget.modelCacheEntries) cache.remove(cache.keys.first())
        }
        return AppResult.Ok(baked)
    }

    companion object {
        const val TEXTURE_MAX = 1024
    }
}

/** A library model ready to draw, or null while loading (or if it cannot be read). */
@Composable
fun rememberBakedModel(modelId: String?): BakedModel? {
    val loader = koinInject<ModelLoader>()
    val model by produceState<BakedModel?>(null, modelId) {
        value = modelId?.let { (loader.baked(it) as? AppResult.Ok)?.value }
    }
    return model
}
