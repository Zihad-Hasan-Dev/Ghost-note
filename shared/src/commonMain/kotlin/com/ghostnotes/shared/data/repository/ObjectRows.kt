package com.ghostnotes.shared.data.repository

import com.ghostnotes.shared.core.AppClock
import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppException
import com.ghostnotes.shared.core.IdGenerator
import com.ghostnotes.shared.data.CONTENT_FORMAT_VERSION
import com.ghostnotes.shared.data.encodeContent
import com.ghostnotes.shared.data.encodeStyle
import com.ghostnotes.shared.db.GhostDatabase
import com.ghostnotes.shared.domain.model.Audio
import com.ghostnotes.shared.domain.model.Drawing
import com.ghostnotes.shared.domain.model.GhostContent
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.model.Handwriting
import com.ghostnotes.shared.domain.model.Model3D
import com.ghostnotes.shared.domain.model.NewGhostObject
import com.ghostnotes.shared.domain.model.Photo
import com.ghostnotes.shared.domain.model.RichText
import com.ghostnotes.shared.domain.model.Sticker

/** Row-level helpers shared by the object repository and the composer, so both write rows identically. */

internal fun GhostDatabase.insertObjectRow(obj: GhostObject) {
    ghostObjectQueries.insert(
        id = obj.id.value,
        type = obj.type.storageKey,
        title = obj.title,
        description = obj.description,
        content_json = encodeContent(obj.content),
        content_version = CONTENT_FORMAT_VERSION,
        created_at = obj.createdAt.toEpochMilliseconds(),
        updated_at = obj.updatedAt.toEpochMilliseconds(),
        is_favorite = if (obj.isFavorite) 1L else 0L,
        is_archived = if (obj.isArchived) 1L else 0L,
        trashed_at = obj.trashedAt?.toEpochMilliseconds(),
        style_json = encodeStyle(obj.style),
    )
}

internal fun GhostDatabase.updateObjectRow(obj: GhostObject) {
    ghostObjectQueries.update(
        title = obj.title,
        description = obj.description,
        contentJson = encodeContent(obj.content),
        contentVersion = CONTENT_FORMAT_VERSION,
        updatedAt = obj.updatedAt.toEpochMilliseconds(),
        isFavorite = if (obj.isFavorite) 1L else 0L,
        isArchived = if (obj.isArchived) 1L else 0L,
        styleJson = encodeStyle(obj.style),
        id = obj.id.value,
    )
}

internal fun newObjectFrom(input: NewGhostObject, ids: IdGenerator, clock: AppClock): GhostObject {
    validateObjectText(input.title, input.description)
    validateContentType(input.type, input.content)
    val now = clock.now()
    return GhostObject(
        id = GhostId(ids.newId()),
        type = input.type,
        title = input.title.trim(),
        description = input.description,
        content = input.content,
        createdAt = now,
        updatedAt = now,
        style = input.style.sanitized(),
    )
}

internal fun validateObjectText(title: String, description: String) {
    if (title.isBlank()) throw AppException(AppError.Validation("Title cannot be empty"))
    if (title.length > GhostObject.TITLE_MAX_LENGTH) {
        throw AppException(AppError.Validation("Title is longer than ${GhostObject.TITLE_MAX_LENGTH} characters"))
    }
    if (description.length > GhostObject.DESCRIPTION_MAX_LENGTH) {
        throw AppException(AppError.Validation("Description is longer than ${GhostObject.DESCRIPTION_MAX_LENGTH} characters"))
    }
}

/** The object type and its content must agree, so a renderer never receives content it can't draw. */
internal fun validateContentType(type: GhostObjectType, content: GhostContent) {
    val ok = when (content) {
        is GhostContent.PlainText, is RichText -> type == GhostObjectType.TEXT
        is Handwriting -> type == GhostObjectType.HANDWRITING
        is Drawing -> type == GhostObjectType.DRAWING
        is Photo -> type == GhostObjectType.PHOTO
        is Audio -> type == GhostObjectType.AUDIO
        is Sticker -> type == GhostObjectType.STICKER
        is Model3D -> type == GhostObjectType.MODEL_3D
        is GhostContent.Unsupported -> true
        // The real content is encrypted inside; ProtectionService validated it before it was sealed.
        is GhostContent.Protected -> content.originalKind == type.storageKey
    }
    if (!ok) throw AppException(AppError.Validation("${content::class.simpleName} content cannot be saved as a ${type.storageKey} object"))
    when (content) {
        is RichText -> if (content.text.length > RichText.MAX_LENGTH) throw AppException(AppError.Validation("The note is longer than ${RichText.MAX_LENGTH} characters"))
        is Photo -> if (content.caption.length > Photo.CAPTION_MAX_LENGTH) throw AppException(AppError.Validation("The caption is longer than ${Photo.CAPTION_MAX_LENGTH} characters"))
        is Audio -> {
            if (content.trimStartMs < 0 || content.trimEndMs > content.durationMs || content.trimEndMs - content.trimStartMs < Audio.MIN_TRIMMED_MS.coerceAtMost(content.durationMs)) {
                throw AppException(AppError.Validation("The trim range is not valid for this recording"))
            }
            com.ghostnotes.shared.domain.creative.AudioPrograms.validate(content)?.let { throw AppException(AppError.Validation(it)) }
        }
        is Sticker -> if (content.label.length > Sticker.LABEL_MAX_LENGTH) throw AppException(AppError.Validation("The label is longer than ${Sticker.LABEL_MAX_LENGTH} characters"))
        else -> Unit
    }
}
