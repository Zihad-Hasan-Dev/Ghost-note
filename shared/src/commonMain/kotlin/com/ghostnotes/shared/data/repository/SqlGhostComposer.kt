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
import com.ghostnotes.shared.data.media.MediaFileStore
import com.ghostnotes.shared.data.toDomain
import com.ghostnotes.shared.db.GhostDatabase
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.model.MediaAsset
import com.ghostnotes.shared.domain.model.NewGhostObject
import com.ghostnotes.shared.domain.repository.DraftMedia
import com.ghostnotes.shared.domain.repository.GhostComposer
import com.ghostnotes.shared.domain.repository.GhostDraft
import com.ghostnotes.shared.domain.repository.MediaRepository
import com.ghostnotes.shared.domain.spatial.GeoFix
import com.ghostnotes.shared.domain.spatial.Geohash
import com.ghostnotes.shared.domain.spatial.Placement
import com.ghostnotes.shared.domain.spatial.PlacementConfidence
import com.ghostnotes.shared.domain.spatial.PlacementStatus
import com.ghostnotes.shared.domain.spatial.RelocalizationData
import com.ghostnotes.shared.domain.spatial.SurfaceKind
import com.ghostnotes.shared.domain.spatial.TrackingQuality
import kotlinx.coroutines.withContext

/**
 * The save path for every studio.
 *
 * Order of work, chosen so any failure can be rolled back completely:
 *  1. Store new files **unattached** (`object_id = NULL`). If one fails, delete the ones already stored.
 *  2. In one database transaction: write the object row, attach the new files, write the placement,
 *     and remove rows for files the content no longer uses. If it fails, delete the new files.
 *  3. After the commit, delete the files of the removed rows. A failure here can only leave an
 *     orphan file (cleaned up later), never a row that points at a missing file.
 */
class SqlGhostComposer(
    private val database: GhostDatabase,
    private val media: MediaRepository,
    private val mediaFiles: MediaFileStore,
    private val placements: SqlPlacementRepository,
    private val dispatchers: DispatcherProvider,
    private val clock: AppClock = AppClock.System,
    private val ids: IdGenerator = IdGenerator.Uuid,
) : GhostComposer {
    private val log = Logger.withTag("Composer")
    private val objects get() = database.ghostObjectQueries
    private val assets get() = database.mediaAssetQueries

    override suspend fun create(draft: GhostDraft, location: GeoFix?): AppResult<GhostObject> = withContext(dispatchers.io) {
        appCatching(mapError = { AppError.Database("Could not save", it) }) {
            // Validate before touching storage.
            validateObjectText(draft.title, draft.description)
            requireOnlyNewMedia(draft)
            val stored = storeAll(draft.media)
            try {
                val content = draft.content.remapMedia(stored.mapValues { it.value.id })
                val obj = newObjectFrom(NewGhostObject(draft.type, draft.title, draft.description, content, draft.style), ids, clock)
                database.transaction {
                    database.insertObjectRow(obj)
                    stored.values.forEach { assets.attachToObject(obj.id.value, it.id) }
                    if (location != null) placements.upsertBlocking(geoPlacement(obj.id, location))
                }
                log.i { "Created ${obj.type.storageKey} ${obj.id} with ${stored.size} file(s)${if (location != null) " and a location" else ""}" }
                obj
            } catch (t: Throwable) {
                rollback(stored.values)
                throw t
            }
        }
    }

    override suspend fun update(id: GhostId, draft: GhostDraft, touch: Boolean): AppResult<GhostObject> = withContext(dispatchers.io) {
        appCatching(mapError = { AppError.Database("Could not save changes", it) }) {
            validateObjectText(draft.title, draft.description)
            val existing = objects.selectById(id.value).executeAsOneOrNull()?.toDomain()
                ?: throw AppException(AppError.NotFound("Object ${id.value}"))
            if (existing.type != draft.type) throw AppException(AppError.Validation("An object's type cannot be changed"))
            requireContentChangeable(existing)
            val owned = assets.selectForObject(id.value).executeAsList().map { it.toDomain() }
            val ownedIds = owned.mapTo(HashSet()) { it.id }

            // Content may reference new files (by key) and files this object already owns, nothing else.
            val foreign = draft.content.mediaIds.filter { !it.startsWith(DraftMedia.NEW_PREFIX) && it !in ownedIds }
            if (foreign.isNotEmpty()) throw AppException(AppError.Validation("The content refers to files that don't belong to it"))
            requireKeysProvided(draft)

            val stored = storeAll(draft.media)
            val obsolete: List<MediaAsset>
            val updated: GhostObject
            try {
                val content = draft.content.remapMedia(stored.mapValues { it.value.id })
                updated = existing.copy(
                    title = draft.title.trim(),
                    description = draft.description,
                    content = content,
                    style = draft.style.sanitized(),
                    updatedAt = if (touch) clock.now() else existing.updatedAt,
                )
                validateContentType(updated.type, updated.content)
                val keep = content.mediaIds
                obsolete = owned.filter { it.id !in keep }
                database.transaction {
                    // Checked again inside the transaction: a capsule may have been sealed meanwhile.
                    requireContentChangeable(objects.selectById(id.value).executeAsOneOrNull()?.toDomain() ?: throw AppException(AppError.NotFound("Object ${id.value}")))
                    database.updateObjectRow(updated)
                    stored.values.forEach { assets.attachToObject(id.value, it.id) }
                    obsolete.forEach { assets.deleteById(it.id) }
                }
            } catch (t: Throwable) {
                rollback(stored.values)
                throw t
            }
            obsolete.forEach { if (!mediaFiles.delete(it.relativePath)) log.w { "Could not delete replaced file ${it.relativePath}" } }
            log.i { "Updated ${updated.type.storageKey} ${id}: +${stored.size} file(s), -${obsolete.size} file(s)" }
            updated
        }
    }

    override suspend fun duplicate(id: GhostId): AppResult<GhostObject> = withContext(dispatchers.io) {
        appCatching(mapError = { AppError.Database("Could not duplicate", it) }) {
            val source = objects.selectById(id.value).executeAsOneOrNull()?.toDomain()
                ?: throw AppException(AppError.NotFound("Object ${id.value}"))
            if (source.content is com.ghostnotes.shared.domain.model.GhostContent.Protected) {
                throw AppException(AppError.Validation("A password-protected ghost cannot be duplicated. Remove the password first."))
            }
            if (com.ghostnotes.shared.domain.special.Capsules.locksContent(source.special.capsule, clock.now().toEpochMilliseconds())) {
                throw AppException(AppError.Validation("A sealed time capsule cannot be duplicated before it is opened"))
            }
            val sourcePlacement = database.placementQueries.selectForObject(id.value).executeAsList().firstOrNull()?.toDomain()
            val referenced = source.content.mediaIds
            val sourceAssets = assets.selectForObject(id.value).executeAsList().map { it.toDomain() }.filter { it.id in referenced }

            // Copy each file. A missing source file fails the duplicate rather than producing a broken copy.
            val copies = LinkedHashMap<String, MediaAsset>()
            try {
                for (asset in sourceAssets) {
                    val bytes = media.read(asset).getOrThrow()
                    val ext = asset.relativePath.substringAfterLast('.', "bin")
                    copies[asset.id] = media.store(asset.kind, bytes, asset.mimeType, ext, objectId = null).getOrThrow()
                }
                val copy = source.copy(
                    id = GhostId(ids.newId()),
                    title = copyTitle(source.title),
                    content = source.content.remapMedia(copies.mapValues { it.value.id }),
                    createdAt = clock.now(),
                    updatedAt = clock.now(),
                    isFavorite = false,
                    trashedAt = null,
                    special = com.ghostnotes.shared.domain.special.GhostSpecial(visibility = source.special.visibility),
                )
                database.transaction {
                    database.insertObjectRow(copy)
                    // Visibility rules come along; a capsule (its own moment in time) and secrecy do not.
                    objects.setSpecial(com.ghostnotes.shared.data.encodeSpecial(copy.special), copy.id.value)
                    copies.values.forEach { assets.attachToObject(copy.id.value, it.id) }
                    sourcePlacement?.let { placements.upsertBlocking(geoPlacement(copy.id, it.geo)) }
                    // The copy keeps the original's organisation: folder, tags, labels and collections.
                    val now = clock.now().toEpochMilliseconds()
                    database.libraryQueries.copyFolderOf(copy.id.value, now, id.value)
                    database.libraryQueries.copyTagsOf(copy.id.value, now, id.value)
                    database.libraryQueries.copyLabelsOf(copy.id.value, now, id.value)
                    database.collectionsQueries.copyCollectionsOf(copy.id.value, now, id.value)
                }
                log.i { "Duplicated $id as ${copy.id} (${copies.size} file(s) copied)" }
                copy
            } catch (t: Throwable) {
                rollback(copies.values)
                throw t
            }
        }
    }

    override suspend fun moveTo(id: GhostId, fix: GeoFix): AppResult<Placement> = withContext(dispatchers.io) {
        var replaced: Set<String> = emptySet()
        val result = appCatching(mapError = { AppError.Database("Could not move", it) }) {
            database.transactionWithResult {
                objects.selectById(id.value).executeAsOneOrNull() ?: throw AppException(AppError.NotFound("Object ${id.value}"))
                val existing = database.placementQueries.selectForObject(id.value).executeAsList().map { it.toDomain() }
                // One geographic position per object for now; extra rows (none are created today) are removed.
                existing.drop(1).forEach { database.placementQueries.deleteById(it.id) }
                val placement = geoPlacement(id, fix, reuse = existing.firstOrNull())
                placements.upsertBlocking(placement)
                // AR reference images, hint photos and maps describe the old spot, so they go too.
                replaced = existing.flatMap { it.relocalization.mediaIds }.toSet()
                log.i { "Moved $id to a new location (±${fix.horizontalAccuracyM} m)" }
                placement
            }
        }
        if (result is AppResult.Ok) deleteSpatialMedia(replaced)
        result
    }

    override suspend fun removeLocation(id: GhostId): AppResult<Unit> = withContext(dispatchers.io) {
        var replaced: Set<String> = emptySet()
        val result = appCatching(mapError = { AppError.Database("Could not remove the location", it) }) {
            database.transaction {
                val existing = database.placementQueries.selectForObject(id.value).executeAsList().map { it.toDomain() }
                existing.forEach { database.placementQueries.deleteById(it.id) }
                replaced = existing.flatMap { it.relocalization.mediaIds }.toSet()
            }
        }
        if (result is AppResult.Ok) deleteSpatialMedia(replaced)
        result
    }

    override suspend fun adjustGeoPosition(id: GhostId, coordinate: com.ghostnotes.shared.domain.spatial.GeoCoordinate, accuracyM: Double): AppResult<Placement> =
        withContext(dispatchers.io) {
            appCatching(mapError = { AppError.Database("Could not correct the position", it) }) {
                if (accuracyM.isNaN() || accuracyM < 0.5 || accuracyM > 1_000) throw AppException(AppError.Validation("Accuracy must be between 0.5 and 1000 m"))
                database.transactionWithResult {
                    val existing = database.placementQueries.selectForObject(id.value).executeAsList().firstOrNull()?.toDomain()
                        ?: throw AppException(AppError.Validation("This ghost has no location to correct"))
                    val shift = com.ghostnotes.shared.domain.spatial.GeoMath.distanceMeters(existing.geo.coordinate, coordinate)
                    if (shift > GhostComposer.MAX_GEO_CORRECTION_M) {
                        throw AppException(AppError.Validation("That is ${shift.toInt()} m away. Corrections are for GPS errors (up to ${GhostComposer.MAX_GEO_CORRECTION_M.toInt()} m); use Move for a new place."))
                    }
                    val now = clock.now()
                    val fix = GeoFix(coordinate, accuracyM, timestampMillis = now.toEpochMilliseconds(), source = com.ghostnotes.shared.domain.spatial.LocationSource.MANUAL)
                    val updated = existing.copy(
                        geo = fix,
                        geohash = Geohash.encode(coordinate),
                        // A spatial placement's confidence is about the AR lock, which is unchanged.
                        confidence = if (existing.hasSpatialData) existing.confidence else PlacementConfidence.fromGeoAccuracy(accuracyM),
                        updatedAt = now,
                    )
                    placements.upsertBlocking(updated)
                    log.i { "Corrected the position of $id by ${shift.toInt()} m (AR data kept: ${existing.hasSpatialData})" }
                    updated
                }
            }
        }

    private fun requireContentChangeable(obj: GhostObject) {
        val c = obj.special.capsule
        if (com.ghostnotes.shared.domain.special.Capsules.locksContent(c, clock.now().toEpochMilliseconds())) {
            throw AppException(AppError.Validation("This time capsule is sealed. It cannot be changed until it is opened."))
        }
    }

    private suspend fun deleteSpatialMedia(ids: Set<String>) {
        ids.forEach { assetId ->
            if (media.delete(assetId) !is AppResult.Ok) log.w { "Could not delete spatial file $assetId; startup cleanup will remove it" }
        }
    }

    private suspend fun storeAll(drafts: List<DraftMedia>): Map<String, MediaAsset> {
        val stored = LinkedHashMap<String, MediaAsset>()
        try {
            for (d in drafts) {
                if (d.key in stored) throw AppException(AppError.Validation("Duplicate media key ${d.key}"))
                stored[d.key] = media.store(d.kind, d.bytes, d.mimeType, d.extension, objectId = null).getOrThrow()
            }
        } catch (t: Throwable) {
            rollback(stored.values)
            throw t
        }
        return stored
    }

    private suspend fun rollback(stored: Collection<MediaAsset>) {
        stored.forEach { asset ->
            if (media.delete(asset.id) !is AppResult.Ok) log.w { "Rollback could not delete ${asset.relativePath}; startup cleanup will remove it" }
        }
    }

    private fun requireOnlyNewMedia(draft: GhostDraft) {
        val notNew = draft.content.mediaIds.filterNot { it.startsWith(DraftMedia.NEW_PREFIX) }
        if (notNew.isNotEmpty()) throw AppException(AppError.Validation("A new object can only refer to its own new files"))
        requireKeysProvided(draft)
    }

    private fun requireKeysProvided(draft: GhostDraft) {
        val keys = draft.media.mapTo(HashSet()) { it.key }
        val missing = draft.content.mediaIds.filter { it.startsWith(DraftMedia.NEW_PREFIX) && it !in keys }
        if (missing.isNotEmpty()) throw AppException(AppError.Validation("Missing file for ${missing.first()}"))
    }

    private fun geoPlacement(objectId: GhostId, fix: GeoFix, reuse: Placement? = null): Placement {
        val now = clock.now()
        return Placement(
            id = reuse?.id ?: ids.newId(),
            objectId = objectId,
            geo = fix,
            geohash = Geohash.encode(fix.coordinate),
            anchor = null,
            localTransform = null,
            surface = SurfaceKind.UNKNOWN,
            trackingAtPlacement = TrackingQuality.NONE,
            relocalization = RelocalizationData(),
            confidence = PlacementConfidence.fromGeoAccuracy(fix.horizontalAccuracyM),
            status = PlacementStatus.GEO_ONLY,
            createdAt = reuse?.createdAt ?: now,
            updatedAt = now,
        )
    }

    private fun copyTitle(title: String): String {
        val suffix = " (copy)"
        return title.take(GhostObject.TITLE_MAX_LENGTH - suffix.length) + suffix
    }
}
