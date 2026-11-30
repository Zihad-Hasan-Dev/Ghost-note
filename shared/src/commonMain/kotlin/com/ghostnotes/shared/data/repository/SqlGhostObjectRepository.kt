package com.ghostnotes.shared.data.repository

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import app.cash.sqldelight.coroutines.mapToOneOrNull
import co.touchlab.kermit.Logger
import com.ghostnotes.shared.core.AppClock
import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppException
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.core.DispatcherProvider
import com.ghostnotes.shared.core.IdGenerator
import com.ghostnotes.shared.core.appCatching
import com.ghostnotes.shared.data.media.MediaFileStore
import com.ghostnotes.shared.data.toDomain
import com.ghostnotes.shared.db.GhostDatabase
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.model.NewGhostObject
import com.ghostnotes.shared.domain.repository.GhostObjectRepository
import com.ghostnotes.shared.domain.spatial.GeoFix
import com.ghostnotes.shared.domain.spatial.Geohash
import com.ghostnotes.shared.domain.spatial.Placement
import com.ghostnotes.shared.domain.spatial.PlacementConfidence
import com.ghostnotes.shared.domain.spatial.PlacementStatus
import com.ghostnotes.shared.domain.spatial.RelocalizationData
import com.ghostnotes.shared.domain.spatial.SurfaceKind
import com.ghostnotes.shared.domain.spatial.TrackingQuality
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** Runs a database operation on the IO dispatcher and turns failures into [AppError.Database]. */
internal suspend fun <T> DispatcherProvider.db(operation: String, block: () -> T): AppResult<T> = withContext(io) {
    appCatching(mapError = { AppError.Database("Could not $operation", it) }, block = block)
}

class SqlGhostObjectRepository(
    private val database: GhostDatabase,
    private val placements: SqlPlacementRepository,
    private val mediaFiles: MediaFileStore,
    private val dispatchers: DispatcherProvider,
    private val clock: AppClock = AppClock.System,
    private val ids: IdGenerator = IdGenerator.Uuid,
) : GhostObjectRepository {
    private val log = Logger.withTag("GhostObjects")
    private val q get() = database.ghostObjectQueries

    override fun observeActive(): Flow<List<GhostObject>> =
        q.selectActive().asFlow().mapToList(dispatchers.io).map { rows -> rows.map { it.toDomain() } }

    override fun observeTrashed(): Flow<List<GhostObject>> =
        q.selectTrashed().asFlow().mapToList(dispatchers.io).map { rows -> rows.map { it.toDomain() } }

    override fun observe(id: GhostId): Flow<GhostObject?> =
        q.selectById(id.value).asFlow().mapToOneOrNull(dispatchers.io).map { it?.toDomain() }

    override fun observeCountsByType(): Flow<Map<GhostObjectType, Long>> =
        q.countActiveByType().asFlow().mapToList(dispatchers.io).map { rows ->
            rows.associate { GhostObjectType.fromStorageKey(it.type) to it.total }
        }

    override suspend fun get(id: GhostId): AppResult<GhostObject> = dispatchers.db("load object") {
        q.selectById(id.value).executeAsOneOrNull()?.toDomain() ?: throw AppException(AppError.NotFound("Object ${id.value}"))
    }

    override suspend fun create(input: NewGhostObject): AppResult<GhostObject> = dispatchers.db("create object") {
        val obj = buildObject(input)
        insert(obj)
        log.i { "Created ${obj.type.storageKey} object ${obj.id}" }
        obj
    }

    override suspend fun createWithGeoPlacement(input: NewGhostObject, fix: GeoFix): AppResult<Pair<GhostObject, Placement>> =
        dispatchers.db("create object with location") {
            val obj = buildObject(input)
            val placement = Placement(
                id = ids.newId(),
                objectId = obj.id,
                geo = fix,
                geohash = Geohash.encode(fix.coordinate),
                anchor = null,
                localTransform = null,
                surface = SurfaceKind.UNKNOWN,
                trackingAtPlacement = TrackingQuality.NONE,
                relocalization = RelocalizationData(),
                confidence = PlacementConfidence.fromGeoAccuracy(fix.horizontalAccuracyM),
                status = PlacementStatus.GEO_ONLY,
                createdAt = obj.createdAt,
                updatedAt = obj.createdAt,
            )
            database.transaction {
                insert(obj)
                placements.upsertBlocking(placement)
            }
            log.i { "Created ${obj.type.storageKey} object ${obj.id} with geo placement (±${fix.horizontalAccuracyM} m)" }
            obj to placement
        }

    override suspend fun update(obj: GhostObject): AppResult<GhostObject> = dispatchers.db("save object") {
        validateObjectText(obj.title, obj.description)
        validateContentType(obj.type, obj.content)
        val updated = obj.copy(title = obj.title.trim(), style = obj.style.sanitized(), updatedAt = clock.now())
        database.transaction {
            q.selectById(obj.id.value).executeAsOneOrNull() ?: throw AppException(AppError.NotFound("Object ${obj.id.value}"))
            database.updateObjectRow(updated)
        }
        updated
    }

    override suspend fun setFavorite(id: GhostId, favorite: Boolean): AppResult<Unit> = dispatchers.db("update favorite") {
        q.setFavorite(if (favorite) 1L else 0L, clock.now().toEpochMilliseconds(), id.value)
    }

    override suspend fun moveToTrash(id: GhostId): AppResult<Unit> = dispatchers.db("move to trash") {
        val now = clock.now().toEpochMilliseconds()
        q.setTrashedAt(now, now, id.value)
    }

    override suspend fun restoreFromTrash(id: GhostId): AppResult<Unit> = dispatchers.db("restore object") {
        q.setTrashedAt(null, clock.now().toEpochMilliseconds(), id.value)
    }

    override suspend fun deletePermanently(id: GhostId): AppResult<Unit> {
        val paths = dispatchers.db("delete object") {
            database.transactionWithResult {
                val files = database.mediaAssetQueries.selectPathsForObject(id.value).executeAsList()
                q.selectById(id.value).executeAsOneOrNull() ?: throw AppException(AppError.NotFound("Object ${id.value}"))
                // Placements and media rows go too, via ON DELETE CASCADE.
                q.deleteById(id.value)
                files
            }
        }
        if (paths !is AppResult.Ok) return paths as AppResult.Err
        // Delete files only after the rows are gone. A failure here leaves an orphan file
        // (logged, cleaned up later by storage maintenance), never a row pointing at a missing file.
        withContext(dispatchers.io) {
            paths.value.forEach { path ->
                if (!mediaFiles.delete(path)) log.w { "Could not delete media file $path after removing object $id" }
            }
        }
        log.i { "Permanently deleted object $id and ${paths.value.size} media file(s)" }
        return AppResult.Ok(Unit)
    }

    private fun buildObject(input: NewGhostObject): GhostObject = newObjectFrom(input, ids, clock)

    private fun insert(obj: GhostObject) = database.insertObjectRow(obj)
}
