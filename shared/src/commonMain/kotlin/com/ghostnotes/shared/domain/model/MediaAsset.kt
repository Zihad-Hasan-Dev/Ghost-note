package com.ghostnotes.shared.domain.model

import kotlin.time.Instant

enum class MediaKind(val storageKey: String, val directoryName: String) {
    IMAGE("image", "images"),
    AUDIO("audio", "audio"),
    DRAWING("drawing", "drawings"),
    MODEL_3D("model3d", "models"),
    THUMBNAIL("thumbnail", "thumbnails"),
    /** A vector document (JSON), such as the strokes and layers of a drawing. */
    DOCUMENT("document", "documents"),
    /** A rendered bitmap of an object (PNG/JPEG): used for previews, export and as the AR texture. */
    RENDER("render", "renders"),
    /** Camera frames captured at placement time, used later for visual relocalization. */
    REFERENCE_IMAGE("reference_image", "reference"),
    /** Platform spatial maps, such as an ARKit ARWorldMap, saved locally. */
    SPATIAL_MAP("spatial_map", "spatial"),
    OTHER("other", "other");

    companion object {
        fun fromStorageKey(key: String): MediaKind = entries.firstOrNull { it.storageKey == key } ?: OTHER
    }
}

/**
 * A file in the app's private media folder. The database stores the path relative to the media
 * root, so moving the root (for example when restoring a backup) does not invalidate rows.
 */
data class MediaAsset(
    val id: String,
    val objectId: GhostId?,
    val kind: MediaKind,
    val relativePath: String,
    val mimeType: String,
    val sizeBytes: Long,
    /** Lowercase hex SHA-256 of the file contents, used for integrity checks and duplicate detection. */
    val sha256: String,
    val createdAt: Instant,
)

enum class MediaIntegrity { OK, MISSING, SIZE_MISMATCH, CHECKSUM_MISMATCH }

data class StorageUsage(
    val mediaBytes: Long,
    val mediaFileCount: Int,
    val databaseBytes: Long,
    val logBytes: Long,
    val freeBytes: Long?,
)
