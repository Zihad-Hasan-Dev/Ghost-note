package com.ghostnotes.shared.data.repository

import co.touchlab.kermit.Logger
import com.ghostnotes.shared.core.AppClock
import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppException
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.core.DispatcherProvider
import com.ghostnotes.shared.core.IdGenerator
import com.ghostnotes.shared.core.appCatching
import com.ghostnotes.shared.core.getOrThrow
import com.ghostnotes.shared.data.toDomain
import com.ghostnotes.shared.db.GhostDatabase
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.MediaAsset
import com.ghostnotes.shared.domain.model.MediaKind
import com.ghostnotes.shared.domain.repository.ArPlacementDraft
import com.ghostnotes.shared.domain.repository.MediaRepository
import com.ghostnotes.shared.domain.repository.PoseUpdate
import com.ghostnotes.shared.domain.repository.ReferenceDraft
import com.ghostnotes.shared.domain.repository.SpatialPlacementService
import com.ghostnotes.shared.domain.spatial.AnchorPersistence
import com.ghostnotes.shared.domain.spatial.Geohash
import com.ghostnotes.shared.domain.spatial.Placement
import com.ghostnotes.shared.domain.spatial.PlacementConfidence
import com.ghostnotes.shared.domain.spatial.PlacementStatus
import com.ghostnotes.shared.domain.spatial.RelocalizationData
import com.ghostnotes.shared.domain.spatial.SurfaceKind
import com.ghostnotes.shared.domain.spatial.TrackingQuality
import com.ghostnotes.shared.domain.spatial.VisualReference
import kotlinx.coroutines.withContext

class SqlSpatialPlacementService(
    private val database: GhostDatabase,
    private val placements: SqlPlacementRepository,
    private val media: MediaRepository,
    private val dispatchers: DispatcherProvider,
    private val clock: AppClock = AppClock.System,
    private val ids: IdGenerator = IdGenerator.Uuid,
) : SpatialPlacementService {
    private val log = Logger.withTag("SpatialPlacements")

    /** A file to store, tagged so the mutation can find its id after storing. */
    private class NewFile(val tag: String, val kind: MediaKind, val bytes: ByteArray, val mime: String, val ext: String)

    override suspend fun save(draft: ArPlacementDraft): AppResult<Placement> {
        val files = buildList {
            draft.references.forEachIndexed { i, r -> add(NewFile("ref$i", MediaKind.REFERENCE_IMAGE, r.png, "image/png", "png")) }
            draft.hintPhotoJpeg?.let { add(NewFile("hint", MediaKind.REFERENCE_IMAGE, it, "image/jpeg", "jpg")) }
            draft.spatialMap?.let { add(NewFile("map", MediaKind.SPATIAL_MAP, it, "application/octet-stream", "worldmap")) }
        }
        return mutate(draft.objectId, draft.placementId, files, allowCreate = true) { old, stored ->
            val now = clock.now()
            val refs = draft.references.mapIndexed { i, r -> r.toReference(stored.getValue("ref$i").id) }
            val hint = draft.userHint?.trim()?.take(RelocalizationData.HINT_MAX_LENGTH)?.ifBlank { null }
            val map = stored["map"]?.id
            val anchor = draft.anchor.copy(
                persistence = when {
                    map != null -> AnchorPersistence.LOCAL_MAP
                    refs.isNotEmpty() -> AnchorPersistence.IMAGE_REFERENCE
                    else -> AnchorPersistence.SESSION_ONLY
                },
            )
            Placement(
                id = old?.id ?: draft.placementId ?: ids.newId(),
                objectId = draft.objectId,
                geo = draft.fix,
                geohash = Geohash.encode(draft.fix.coordinate),
                anchor = anchor,
                localTransform = draft.transform,
                surface = draft.surface,
                trackingAtPlacement = draft.tracking.quality,
                relocalization = RelocalizationData(
                    referenceImageAssetIds = refs.map { it.assetId },
                    spatialMapAssetId = map,
                    heightAboveFloorM = draft.heightAboveFloorM,
                    // A re-placed object keeps the hint the user wrote, unless they wrote a new one.
                    userHint = hint ?: old?.relocalization?.userHint,
                    references = refs,
                    hintPhotoAssetId = stored["hint"]?.id,
                    tracking = draft.tracking,
                ),
                confidence = draft.confidence,
                status = if (refs.isNotEmpty() || map != null) PlacementStatus.RELOCALIZABLE else PlacementStatus.SPATIAL_SESSION,
                createdAt = old?.createdAt ?: now,
                updatedAt = now,
                locked = old?.locked ?: false,
                hiddenInAr = old?.hiddenInAr ?: false,
            )
        }
    }

    override suspend fun updatePose(placementId: String, update: PoseUpdate): AppResult<Placement> {
        val files = update.newReferences.mapIndexed { i, r -> NewFile("ref$i", MediaKind.REFERENCE_IMAGE, r.png, "image/png", "png") }
        return mutateExisting(placementId, files) { old, stored ->
            val refs = update.keptReferences + update.newReferences.mapIndexed { i, r -> r.toReference(stored.getValue("ref$i").id) }
            old.copy(
                anchor = update.anchor.copy(
                    persistence = when {
                        // A world map describes where the anchor was; after a move only references stay valid.
                        refs.isNotEmpty() -> AnchorPersistence.IMAGE_REFERENCE
                        else -> AnchorPersistence.SESSION_ONLY
                    },
                ),
                localTransform = update.transform,
                surface = update.surface ?: old.surface,
                confidence = update.confidence ?: old.confidence,
                relocalization = old.relocalization.copy(
                    references = refs,
                    referenceImageAssetIds = refs.map { it.assetId },
                    spatialMapAssetId = null,
                ),
                status = if (refs.isNotEmpty()) PlacementStatus.RELOCALIZABLE else PlacementStatus.SPATIAL_SESSION,
                updatedAt = clock.now(),
            )
        }
    }

    override suspend fun addReference(placementId: String, reference: ReferenceDraft): AppResult<Placement> =
        mutateExisting(placementId, listOf(NewFile("ref", MediaKind.REFERENCE_IMAGE, reference.png, "image/png", "png"))) { old, stored ->
            if (!old.hasSpatialData) throw AppException(AppError.Validation("Place this ghost in AR first"))
            val refs = (old.relocalization.references + reference.toReference(stored.getValue("ref").id)).takeLast(MAX_REFERENCES)
            old.copy(
                anchor = old.anchor?.let { if (it.persistence == AnchorPersistence.SESSION_ONLY) it.copy(persistence = AnchorPersistence.IMAGE_REFERENCE) else it },
                relocalization = old.relocalization.copy(references = refs, referenceImageAssetIds = refs.map { it.assetId }),
                status = PlacementStatus.RELOCALIZABLE,
                updatedAt = clock.now(),
            )
        }

    override suspend fun setLocked(placementId: String, locked: Boolean) =
        mutateExisting(placementId, emptyList()) { old, _ -> old.copy(locked = locked, updatedAt = clock.now()) }

    override suspend fun setHiddenInAr(placementId: String, hidden: Boolean) =
        mutateExisting(placementId, emptyList()) { old, _ -> old.copy(hiddenInAr = hidden, updatedAt = clock.now()) }

    override suspend fun setHint(placementId: String, hint: String?) =
        mutateExisting(placementId, emptyList()) { old, _ ->
            old.copy(
                relocalization = old.relocalization.copy(userHint = hint?.trim()?.take(RelocalizationData.HINT_MAX_LENGTH)?.ifBlank { null }),
                updatedAt = clock.now(),
            )
        }

    override suspend fun saveSpatialMap(placementId: String, map: ByteArray) =
        mutateExisting(placementId, listOf(NewFile("map", MediaKind.SPATIAL_MAP, map, "application/octet-stream", "worldmap"))) { old, stored ->
            if (!old.hasSpatialData) throw AppException(AppError.Validation("Place this ghost in AR first"))
            old.copy(
                anchor = old.anchor?.copy(persistence = AnchorPersistence.LOCAL_MAP),
                relocalization = old.relocalization.copy(spatialMapAssetId = stored.getValue("map").id),
                status = PlacementStatus.RELOCALIZABLE,
                updatedAt = clock.now(),
            )
        }

    override suspend fun clearSpatial(placementId: String) =
        mutateExisting(placementId, emptyList()) { old, _ ->
            old.copy(
                anchor = null,
                localTransform = null,
                surface = SurfaceKind.UNKNOWN,
                trackingAtPlacement = TrackingQuality.NONE,
                relocalization = RelocalizationData(),
                confidence = PlacementConfidence.fromGeoAccuracy(old.geo.horizontalAccuracyM),
                status = PlacementStatus.GEO_ONLY,
                locked = false,
                hiddenInAr = false,
                updatedAt = clock.now(),
            )
        }

    private suspend fun mutateExisting(
        placementId: String,
        files: List<NewFile>,
        build: (old: Placement, stored: Map<String, MediaAsset>) -> Placement,
    ): AppResult<Placement> {
        val existing = placements.get(placementId) ?: return AppResult.Err(AppError.NotFound("Placement $placementId"))
        return mutate(existing.objectId, placementId, files, allowCreate = false) { old, stored -> build(old!!, stored) }
    }

    /**
     * 1. Stores the new files, attached to the object (so deleting the object removes them).
     * 2. In one transaction: re-reads the row, builds the new one, writes it.
     * 3. On failure deletes the new files; on success deletes files the new row no longer uses.
     */
    private suspend fun mutate(
        objectId: GhostId,
        placementId: String?,
        files: List<NewFile>,
        allowCreate: Boolean,
        build: (old: Placement?, stored: Map<String, MediaAsset>) -> Placement,
    ): AppResult<Placement> = withContext(dispatchers.io) {
        val stored = LinkedHashMap<String, MediaAsset>()
        var replaced: Set<String> = emptySet()
        val result = appCatching(mapError = { AppError.Database("Could not save the AR placement", it) }) {
            for (f in files) stored[f.tag] = media.store(f.kind, f.bytes, f.mime, f.ext, objectId).getOrThrow()
            database.transactionWithResult {
                database.ghostObjectQueries.selectById(objectId.value).executeAsOneOrNull()
                    ?: throw AppException(AppError.NotFound("Object ${objectId.value}"))
                val old = placementId?.let { placements.getBlocking(it) }
                    ?: if (allowCreate) {
                        // One placement per object: re-placing updates the object's existing row.
                        database.placementQueries.selectForObject(objectId.value).executeAsList().firstOrNull()?.toDomain()
                    } else throw AppException(AppError.NotFound("Placement $placementId"))
                if (old != null && old.objectId != objectId) throw AppException(AppError.Validation("Placement belongs to another object"))
                val next = build(old, stored)
                placements.upsertBlocking(next)
                replaced = (old?.relocalization?.mediaIds.orEmpty()) - next.relocalization.mediaIds
                next
            }
        }
        when (result) {
            is AppResult.Ok -> replaced.forEach { id ->
                if (media.delete(id) !is AppResult.Ok) log.w { "Could not delete replaced spatial file $id; startup cleanup will remove it" }
            }
            is AppResult.Err -> stored.values.forEach { media.delete(it.id) }
        }
        if (result is AppResult.Ok) log.i { "Saved AR placement ${result.value.id} (${result.value.status}, ${result.value.relocalization.references.size} references)" }
        result
    }

    private fun ReferenceDraft.toReference(assetId: String) = VisualReference(
        assetId = assetId,
        physicalWidthM = physicalWidthM,
        objectInReference = objectInReference,
        surface = surface,
        quality = quality,
        capturedAtMillis = clock.now().toEpochMilliseconds(),
    )

    companion object {
        const val MAX_REFERENCES = 4
    }
}
