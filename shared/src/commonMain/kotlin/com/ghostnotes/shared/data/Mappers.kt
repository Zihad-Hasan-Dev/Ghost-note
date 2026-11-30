package com.ghostnotes.shared.data

import co.touchlab.kermit.Logger
import com.ghostnotes.shared.db.Ghost_object
import com.ghostnotes.shared.db.Media_asset
import com.ghostnotes.shared.domain.model.GhostContent
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.model.MediaAsset
import com.ghostnotes.shared.domain.model.MediaKind
import com.ghostnotes.shared.domain.model.ObjectStyle
import com.ghostnotes.shared.domain.spatial.GeoFix
import com.ghostnotes.shared.domain.spatial.Placement
import com.ghostnotes.shared.domain.spatial.PlacementConfidence
import com.ghostnotes.shared.domain.spatial.PlacementStatus
import com.ghostnotes.shared.domain.spatial.RelocalizationData
import com.ghostnotes.shared.domain.spatial.SpatialAnchorRef
import com.ghostnotes.shared.domain.spatial.SpatialTransform
import com.ghostnotes.shared.domain.spatial.SurfaceKind
import com.ghostnotes.shared.domain.spatial.TrackingQuality
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlin.time.Instant
import com.ghostnotes.shared.db.Placement as PlacementRow

/** The JSON format used for every JSON column. Lenient when reading, so older and newer rows still decode. */
val GhostJson: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
    classDiscriminator = "kind"
}

const val CONTENT_FORMAT_VERSION = 1L

private val log = Logger.withTag("Mappers")

fun encodeContent(content: GhostContent): String = GhostJson.encodeToString(GhostContent.serializer(), content)

fun decodeContent(json: String): GhostContent = try {
    GhostJson.decodeFromString(GhostContent.serializer(), json)
} catch (e: SerializationException) {
    log.w { "Unreadable content payload, keeping it as Unsupported: ${e.message}" }
    GhostContent.Unsupported()
} catch (e: IllegalArgumentException) {
    log.w { "Unreadable content payload, keeping it as Unsupported: ${e.message}" }
    GhostContent.Unsupported()
}

fun encodeStyle(style: ObjectStyle): String = GhostJson.encodeToString(ObjectStyle.serializer(), style.sanitized())

/** A missing or unreadable style falls back to the default instead of failing the whole row. */
fun decodeStyle(json: String?): ObjectStyle = if (json.isNullOrBlank()) ObjectStyle() else try {
    GhostJson.decodeFromString(ObjectStyle.serializer(), json).sanitized()
} catch (e: SerializationException) {
    log.w { "Unreadable style, using the default: ${e.message}" }
    ObjectStyle()
} catch (e: IllegalArgumentException) {
    log.w { "Unreadable style, using the default: ${e.message}" }
    ObjectStyle()
}

internal fun Ghost_object.toDomain(): GhostObject = GhostObject(
    id = GhostId(id),
    type = GhostObjectType.fromStorageKey(type),
    title = title,
    description = description,
    content = decodeContent(content_json),
    createdAt = Instant.fromEpochMilliseconds(created_at),
    updatedAt = Instant.fromEpochMilliseconds(updated_at),
    isFavorite = is_favorite != 0L,
    isArchived = is_archived != 0L,
    trashedAt = trashed_at?.let(Instant::fromEpochMilliseconds),
    style = decodeStyle(style_json),
    lastOpenedAt = last_opened_at?.let(Instant::fromEpochMilliseconds),
    special = decodeSpecial(special_json),
)

/** Phase 7 special settings. Unreadable JSON falls back to "no special rules" and is logged, never a crash. */
fun decodeSpecial(json: String): com.ghostnotes.shared.domain.special.GhostSpecial =
    if (json.isBlank() || json == "{}") com.ghostnotes.shared.domain.special.GhostSpecial()
    else try {
        GhostJson.decodeFromString(com.ghostnotes.shared.domain.special.GhostSpecial.serializer(), json)
    } catch (e: Exception) {
        log.w { "Unreadable special settings, ignoring them: ${e.message}" }
        com.ghostnotes.shared.domain.special.GhostSpecial()
    }

fun encodeSpecial(s: com.ghostnotes.shared.domain.special.GhostSpecial): String =
    if (s.isDefault) "{}" else GhostJson.encodeToString(com.ghostnotes.shared.domain.special.GhostSpecial.serializer(), s)

internal fun Media_asset.toDomain(): MediaAsset = MediaAsset(
    id = id,
    objectId = object_id?.let(::GhostId),
    kind = MediaKind.fromStorageKey(kind),
    relativePath = relative_path,
    mimeType = mime_type,
    sizeBytes = size_bytes,
    sha256 = sha256,
    createdAt = Instant.fromEpochMilliseconds(created_at),
)

private inline fun <reified T : Enum<T>> enumOrDefault(value: String, default: T): T =
    enumValues<T>().firstOrNull { it.name == value } ?: default

internal fun PlacementRow.toDomain(): Placement = Placement(
    id = id,
    objectId = GhostId(object_id),
    geo = GhostJson.decodeFromString(GeoFix.serializer(), geo_fix_json),
    geohash = geohash,
    anchor = anchor_json?.let { runCatching { GhostJson.decodeFromString(SpatialAnchorRef.serializer(), it) }.getOrNull() },
    localTransform = transform_json?.let { runCatching { GhostJson.decodeFromString(SpatialTransform.serializer(), it) }.getOrNull() },
    surface = enumOrDefault(surface, SurfaceKind.UNKNOWN),
    trackingAtPlacement = enumOrDefault(tracking_at_placement, TrackingQuality.NONE),
    relocalization = runCatching { GhostJson.decodeFromString(RelocalizationData.serializer(), relocalization_json) }
        .getOrDefault(RelocalizationData()),
    confidence = PlacementConfidence(confidence.coerceIn(0.0, 1.0)),
    status = enumOrDefault(status, PlacementStatus.NEEDS_REPOSITION),
    createdAt = Instant.fromEpochMilliseconds(created_at),
    updatedAt = Instant.fromEpochMilliseconds(updated_at),
    locked = locked != 0L,
    hiddenInAr = ar_hidden != 0L,
)
