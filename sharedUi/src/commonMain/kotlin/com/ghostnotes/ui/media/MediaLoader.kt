package com.ghostnotes.ui.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppException
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.core.DispatcherProvider
import com.ghostnotes.shared.core.MemoryPressure
import com.ghostnotes.shared.core.SizedLruCache
import com.ghostnotes.shared.core.TrimLevel
import com.ghostnotes.shared.core.appCatching
import com.ghostnotes.shared.core.getOrThrow
import com.ghostnotes.shared.data.GhostJson
import com.ghostnotes.shared.domain.model.DrawingDocument
import com.ghostnotes.shared.domain.repository.MediaRepository
import com.ghostnotes.ui.platform.ImageCodec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

/**
 * Loads media for display: decoded bitmaps (downsampled to the size they are shown at) and drawing documents for
 * editing. Files are only read from the app's private storage.
 *
 * Phase 10: the bitmap cache is bounded by memory (bytes, sized for the device), not by a count, so a library of
 * large photos cannot run the app out of memory; two screens asking for the same picture at once share one decode;
 * and the cache shrinks or empties when the system is short of memory.
 */
class MediaLoader(
    private val media: MediaRepository,
    private val dispatchers: DispatcherProvider,
    cacheBytes: Long = DEFAULT_CACHE_BYTES,
    pressure: MemoryPressure? = null,
) {
    private val mutex = Mutex()
    private val cache = SizedLruCache<String, ImageBitmap>(cacheBytes) { it.width.toLong() * it.height * 4 }
    private val inFlight = HashMap<String, CompletableDeferred<ImageBitmap?>>()
    /** Phase 10: files whose bytes no longer match the checksum saved when they were made (damaged, cut short). */
    private val damaged = HashSet<String>()

    /** A trim that arrived while a decode held the lock; applied when the lock is next taken. */
    @kotlin.concurrent.Volatile private var pendingTrim: TrimLevel? = null

    init {
        pressure?.register("images") { level -> trim(level) }
    }

    /** Bytes of decoded pixels held right now (diagnostics and tests). */
    val cachedBytes: Long get() = cache.size
    val cachedCount: Int get() = cache.count

    suspend fun image(assetId: String, maxDimension: Int): ImageBitmap? {
        val key = "$assetId@$maxDimension"
        val (owner, deferred) = mutex.withLock {
            cache[key]?.let { return it }
            inFlight[key]?.let { return@withLock false to it }
            true to CompletableDeferred<ImageBitmap?>().also { inFlight[key] = it }
        }
        if (!owner) return deferred.await()
        val decoded = try {
            val asset = media.get(assetId).getOrNull()
            val bytes = asset?.let { media.read(it).getOrNull() }
            bytes?.let {
                withContext(dispatchers.default) {
                    // Checked once per decode (cached afterwards): a damaged file may still decode partly.
                    val intact = asset.sha256.isBlank() || com.ghostnotes.shared.platform.Hashing.sha256Hex(it) == asset.sha256
                    mutex.withLock { if (intact) damaged.remove(assetId) else damaged.add(assetId) }
                    ImageCodec.decode(it, maxDimension)
                }
            }
        } catch (e: Throwable) {
            mutex.withLock { inFlight.remove(key) }
            deferred.completeExceptionally(e)
            throw e
        }
        mutex.withLock {
            inFlight.remove(key)
            if (decoded != null) cache.put(key, decoded)
            pendingTrim?.let { pendingTrim = null; cache.trim(it) }
        }
        deferred.complete(decoded)
        return decoded
    }

    /** True when the file is missing, unreadable or no longer matches its checksum (known after [image] ran). */
    suspend fun isDamaged(assetId: String): Boolean = mutex.withLock { assetId in damaged }

    suspend fun bytes(assetId: String): AppResult<ByteArray> = appCatching {
        val asset = media.get(assetId).getOrThrow()
        media.read(asset).getOrThrow()
    }

    suspend fun document(assetId: String): AppResult<DrawingDocument> = appCatching(mapError = { AppError.Storage("The drawing file could not be read", it) }) {
        val bytes = bytes(assetId).getOrThrow()
        withContext(dispatchers.default) {
            runCatching { GhostJson.decodeFromString(DrawingDocument.serializer(), bytes.decodeToString()) }
                .getOrElse { throw AppException(AppError.Storage("The drawing file is damaged", it)) }
        }
    }

    suspend fun absolutePath(assetId: String): AppResult<String> = appCatching {
        media.absolutePath(media.get(assetId).getOrThrow())
    }

    /** Called from the main thread by [MemoryPressure]; never waits for a decode. */
    fun trim(level: TrimLevel) {
        if (mutex.tryLock()) {
            try { cache.trim(level) } finally { mutex.unlock() }
        } else {
            pendingTrim = level
        }
    }

    companion object {
        const val DEFAULT_CACHE_BYTES = 64L * 1_048_576
    }
}

/** A bitmap from the media store, or null while loading / if it cannot be read. */
@Composable
fun rememberAssetImage(assetId: String?, maxDimension: Int): ImageBitmap? {
    val loader = koinInject<MediaLoader>()
    val image by produceState<ImageBitmap?>(null, assetId, maxDimension) {
        value = assetId?.let { loader.image(it, maxDimension) }
    }
    return image
}

/**
 * Phase 10: a picture being loaded, loaded, or one whose file is missing or damaged (so the UI can say so instead of
 * spinning or showing a half picture without explanation). A damaged file can still have a partial [image].
 */
class AssetImageState(val image: ImageBitmap?, val failed: Boolean)

@Composable
fun rememberAssetImageState(assetId: String?, maxDimension: Int): AssetImageState {
    val loader = koinInject<MediaLoader>()
    val state by produceState(AssetImageState(null, false), assetId, maxDimension) {
        val img = assetId?.let { loader.image(it, maxDimension) }
        value = AssetImageState(img, failed = assetId != null && (img == null || loader.isDamaged(assetId)))
    }
    return state
}
