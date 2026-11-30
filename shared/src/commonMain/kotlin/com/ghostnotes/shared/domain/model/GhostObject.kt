package com.ghostnotes.shared.domain.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.time.Instant

/**
 * Every kind of object a user can create. The database stores the [storageKey], so renaming an
 * enum constant never breaks existing data. Unknown keys from a newer schema map to [UNKNOWN].
 */
enum class GhostObjectType(val storageKey: String) {
    TEXT("text"),
    HANDWRITING("handwriting"),
    DRAWING("drawing"),
    PHOTO("photo"),
    AUDIO("audio"),
    STICKER("sticker"),
    MODEL_3D("model3d"),
    UNKNOWN("unknown");

    companion object {
        fun fromStorageKey(key: String): GhostObjectType = entries.firstOrNull { it.storageKey == key } ?: UNKNOWN
    }
}

/**
 * Type-specific content, stored as versioned JSON in `ghost_object.content_json`.
 * The `kind` discriminator is part of the stored format and must never change for an existing
 * subclass. Phase 2 subclasses live in `Content.kt`. Large payloads (stroke documents, images,
 * audio) are stored as media files and referenced here by asset id, so listing objects stays cheap.
 */
@Serializable
sealed interface GhostContent {
    /** Ids of the media assets this content references. Assets not listed here are cleaned up on save. */
    val mediaIds: Set<String> get() = emptySet()

    /** Returns a copy with media ids replaced through [map] (ids not in the map stay the same). */
    fun remapMedia(map: Map<String, String>): GhostContent = this

    /** Phase 1 quick notes. Still decoded and shown; editing one converts it to [RichText]. */
    @Serializable
    @SerialName("plain_text")
    data class PlainText(val text: String) : GhostContent

    /**
     * A password-protected ghost (Phase 7). The real description and content are encrypted in [payload]
     * (see `domain/special/Vault.kt`); every media file is encrypted too. Only the ids of those files are
     * in clear, by position ([assetIds]), so saving and cleanup work without the password.
     */
    @Serializable
    @SerialName("protected")
    data class Protected(
        /** The storage key of the hidden content's kind, for display ("photo"). */
        val originalKind: String,
        val assetIds: List<String> = emptyList(),
        val salt: String,
        val iterations: Int,
        val wrappedKey: String,
        val payload: String,
        val hint: String = "",
    ) : GhostContent {
        override val mediaIds: Set<String> get() = assetIds.toSet()
        override fun remapMedia(map: Map<String, String>): GhostContent = copy(assetIds = assetIds.map { map[it] ?: it })
    }

    /** Placeholder for content written by a newer app version that this version cannot read. */
    @Serializable
    @SerialName("unsupported")
    data class Unsupported(val originalType: String = "unknown") : GhostContent
}

@kotlin.jvm.JvmInline
value class GhostId(val value: String) {
    override fun toString(): String = value
}

data class GhostObject(
    val id: GhostId,
    val type: GhostObjectType,
    val title: String,
    val description: String,
    val content: GhostContent,
    val createdAt: Instant,
    val updatedAt: Instant,
    val isFavorite: Boolean = false,
    val isArchived: Boolean = false,
    /** Appearance shared by every object type: opacity, corners, shadow, glow and border. */
    val style: ObjectStyle = ObjectStyle(),
    /** Non-null means the object is in the trash. Permanent deletion is a separate, explicit action. */
    val trashedAt: Instant? = null,
    /** When the ghost was last opened (library "Recent"). Opening it never changes [updatedAt]. */
    val lastOpenedAt: Instant? = null,
    /** Phase 7: visibility rules, time capsule and secrecy. Changing it never changes [updatedAt]. */
    val special: com.ghostnotes.shared.domain.special.GhostSpecial = com.ghostnotes.shared.domain.special.GhostSpecial(),
) {
    val isProtected: Boolean get() = content is GhostContent.Protected

    val isTrashed: Boolean get() = trashedAt != null

    /** The later of last opened and last modified. */
    val lastActivityAt: Instant get() = lastOpenedAt?.takeIf { it > updatedAt } ?: updatedAt

    companion object {
        const val TITLE_MAX_LENGTH = 200
        const val DESCRIPTION_MAX_LENGTH = 4_000
    }
}

/** Fields the user supplies when creating an object. Ids and timestamps come from the repository. */
data class NewGhostObject(
    val type: GhostObjectType,
    val title: String,
    val description: String = "",
    val content: GhostContent,
    val style: ObjectStyle = ObjectStyle(),
)
