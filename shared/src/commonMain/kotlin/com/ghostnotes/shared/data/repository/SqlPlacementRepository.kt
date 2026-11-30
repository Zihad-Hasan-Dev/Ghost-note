package com.ghostnotes.shared.data.repository

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.core.DispatcherProvider
import com.ghostnotes.shared.core.getOrThrow
import com.ghostnotes.shared.data.GhostJson
import com.ghostnotes.shared.data.toDomain
import com.ghostnotes.shared.db.GhostDatabase
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.repository.PlacementRepository
import com.ghostnotes.shared.domain.spatial.GeoFix
import com.ghostnotes.shared.domain.spatial.Geohash
import com.ghostnotes.shared.domain.spatial.Placement
import com.ghostnotes.shared.domain.spatial.RelocalizationData
import com.ghostnotes.shared.domain.spatial.SpatialAnchorRef
import com.ghostnotes.shared.domain.spatial.SpatialTransform
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class SqlPlacementRepository(
    private val database: GhostDatabase,
    private val dispatchers: DispatcherProvider,
) : PlacementRepository {
    private val q get() = database.placementQueries

    override fun observeAll(): Flow<List<Placement>> =
        q.selectAll().asFlow().mapToList(dispatchers.io).map { rows -> rows.map { it.toDomain() } }

    override fun observeForObject(objectId: GhostId): Flow<List<Placement>> =
        q.selectForObject(objectId.value).asFlow().mapToList(dispatchers.io).map { rows -> rows.map { it.toDomain() } }

    override suspend fun upsert(placement: Placement): AppResult<Unit> = dispatchers.db("save placement") {
        upsertBlocking(placement)
    }

    override suspend fun delete(id: String): AppResult<Unit> = dispatchers.db("delete placement") { q.deleteById(id) }

    override suspend fun get(id: String): Placement? = dispatchers.db("read placement") {
        q.selectById(id).executeAsOneOrNull()?.toDomain()
    }.getOrThrow()

    /** Non-suspending read, for use inside another repository's transaction. */
    internal fun getBlocking(id: String): Placement? = q.selectById(id).executeAsOneOrNull()?.toDomain()

    override suspend fun findInCells(cellPrefixes: Set<String>): List<Placement> = dispatchers.db("search nearby placements") {
        database.transactionWithResult {
            // Several prefixes may overlap (e.g. "u4pru" and "u4pr"), so de-duplicate by id.
            val byId = LinkedHashMap<String, Placement>()
            for (prefix in cellPrefixes) {
                q.selectInGeohashRange(prefix, prefix + PREFIX_END).executeAsList().forEach { byId[it.id] = it.toDomain() }
            }
            byId.values.toList()
        }
    }.getOrThrow()

    /** Non-suspending upsert, so it can run inside another repository's transaction. */
    internal fun upsertBlocking(p: Placement) {
        require(p.geohash == Geohash.encode(p.geo.coordinate, p.geohash.length)) { "geohash does not match coordinate" }
        q.upsert(
            id = p.id,
            object_id = p.objectId.value,
            latitude = p.geo.coordinate.latitude,
            longitude = p.geo.coordinate.longitude,
            horizontal_accuracy_m = p.geo.horizontalAccuracyM,
            geohash = p.geohash,
            geo_fix_json = GhostJson.encodeToString(GeoFix.serializer(), p.geo),
            anchor_json = p.anchor?.let { GhostJson.encodeToString(SpatialAnchorRef.serializer(), it) },
            transform_json = p.localTransform?.let { GhostJson.encodeToString(SpatialTransform.serializer(), it) },
            surface = p.surface.name,
            tracking_at_placement = p.trackingAtPlacement.name,
            relocalization_json = GhostJson.encodeToString(RelocalizationData.serializer(), p.relocalization),
            confidence = p.confidence.score,
            status = p.status.name,
            created_at = p.createdAt.toEpochMilliseconds(),
            updated_at = p.updatedAt.toEpochMilliseconds(),
            locked = if (p.locked) 1L else 0L,
            ar_hidden = if (p.hiddenInAr) 1L else 0L,
        )
    }

    private companion object {
        /** Sorts after every base-32 geohash character, so [prefix, prefix+"~") covers all extensions. */
        const val PREFIX_END = "~"
    }
}
