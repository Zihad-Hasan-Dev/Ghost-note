package com.ghostnotes.ui.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppException
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.core.DispatcherProvider
import com.ghostnotes.shared.core.appCatching
import com.ghostnotes.shared.core.getOrThrow
import com.ghostnotes.shared.data.GhostJson
import com.ghostnotes.shared.domain.model.DrawingDocument
import com.ghostnotes.shared.domain.repository.MediaRepository
import com.ghostnotes.ui.platform.ImageCodec
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

/**
 * Loads media for display: decoded bitmaps (downsampled to the size they are shown at, and kept in a
 * small in-memory LRU cache so scrolling the library does not decode the same files repeatedly) and
 * drawing documents for editing. Files are only read from the app's private storage.
 */
class MediaLoader(private val media: MediaRepository, private val dispatchers: DispatcherProvider) {
    private val mutex = Mutex()
    private val cache = LinkedHashMap<String, ImageBitmap>()

    suspend fun image(assetId: String, maxDimension: Int): ImageBitmap? {
        val key = "$assetId@$maxDimension"
        mutex.withLock { cache.remove(key)?.let { cache[key] = it; return it } }
        val bytes = bytes(assetId).getOrNull() ?: return null
        val decoded = withContext(dispatchers.default) { ImageCodec.decode(bytes, maxDimension) } ?: return null
        mutex.withLock {
            cache[key] = decoded
            while (cache.size > MAX_ENTRIES) cache.remove(cache.keys.first())
        }
        return decoded
    }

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

    companion object {
        const val MAX_ENTRIES = 48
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
