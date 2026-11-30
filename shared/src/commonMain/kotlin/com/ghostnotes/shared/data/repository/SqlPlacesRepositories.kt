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
import com.ghostnotes.shared.core.getOrThrow
import com.ghostnotes.shared.db.GhostDatabase
import com.ghostnotes.shared.db.Location_group
import com.ghostnotes.shared.db.Location_visit
import com.ghostnotes.shared.db.Saved_location
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.places.CollectionRepository
import com.ghostnotes.shared.domain.places.GhostCollection
import com.ghostnotes.shared.domain.places.LocationCategory
import com.ghostnotes.shared.domain.places.LocationGroup
import com.ghostnotes.shared.domain.places.LocationVisit
import com.ghostnotes.shared.domain.places.NewSavedLocation
import com.ghostnotes.shared.domain.places.SavedLocation
import com.ghostnotes.shared.domain.places.SavedLocationRepository
import com.ghostnotes.shared.domain.places.VisitRepository
import com.ghostnotes.shared.domain.places.VisitSummary
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.domain.spatial.Geohash
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlin.time.Instant

private fun Saved_location.toDomain() = SavedLocation(
    id = id,
    label = label,
    description = description,
    category = LocationCategory.fromStorageKey(category),
    groupId = group_id,
    coordinate = GeoCoordinate(latitude, longitude),
    radiusM = radius_m,
    createdAt = Instant.fromEpochMilliseconds(created_at),
    updatedAt = Instant.fromEpochMilliseconds(updated_at),
)

private fun Location_group.toDomain() = LocationGroup(id, name, Instant.fromEpochMilliseconds(created_at))

private fun Location_visit.toDomain() = LocationVisit(
    id = id,
    locationId = location_id,
    arrivedAt = Instant.fromEpochMilliseconds(arrived_at),
    lastSeenAt = Instant.fromEpochMilliseconds(last_seen_at),
    leftAt = left_at?.let { Instant.fromEpochMilliseconds(it) },
)

private fun validName(name: String, max: Int, what: String): String {
    val t = name.trim()
    if (t.isEmpty()) throw AppException(AppError.Validation("Give the $what a name"))
    if (t.length > max) throw AppException(AppError.Validation("Names are at most $max characters"))
    return t
}

class SqlSavedLocationRepository(
    private val database: GhostDatabase,
    private val dispatchers: DispatcherProvider,
    private val clock: AppClock = AppClock.System,
    private val ids: IdGenerator = IdGenerator.Uuid,
) : SavedLocationRepository {
    private val log = Logger.withTag("Places")
    private val q get() = database.placesQueries

    override fun observeAll(): Flow<List<SavedLocation>> = q.selectLocations().asFlow().mapToList(dispatchers.io).map { rows -> rows.map { it.toDomain() } }

    override fun observe(id: String): Flow<SavedLocation?> = q.selectLocationById(id).asFlow().mapToOneOrNull(dispatchers.io).map { it?.toDomain() }

    override suspend fun get(id: String): AppResult<SavedLocation> = dispatchers.db("read place") {
        q.selectLocationById(id).executeAsOneOrNull()?.toDomain() ?: throw AppException(AppError.NotFound("Place"))
    }

    private fun validate(label: String, description: String, radiusM: Double, groupId: String?): Pair<String, String> {
        val l = label.trim()
        if (l.isEmpty()) throw AppException(AppError.Validation("Give the place a name"))
        if (l.length > SavedLocation.LABEL_MAX) throw AppException(AppError.Validation("Place names are at most ${SavedLocation.LABEL_MAX} characters"))
        val d = description.trim()
        if (d.length > SavedLocation.DESCRIPTION_MAX) throw AppException(AppError.Validation("Descriptions are at most ${SavedLocation.DESCRIPTION_MAX} characters"))
        if (radiusM.isNaN() || radiusM < SavedLocation.MIN_RADIUS_M || radiusM > SavedLocation.MAX_RADIUS_M) {
            throw AppException(AppError.Validation("The radius must be between ${SavedLocation.MIN_RADIUS_M.toInt()} and ${SavedLocation.MAX_RADIUS_M.toInt()} m"))
        }
        if (groupId != null && q.selectGroupById(groupId).executeAsOneOrNull() == null) throw AppException(AppError.NotFound("Group"))
        return l to d
    }

    override suspend fun create(input: NewSavedLocation): AppResult<SavedLocation> = dispatchers.db("save place") {
        database.transactionWithResult {
            val (label, description) = validate(input.label, input.description, input.radiusM, input.groupId)
            val now = clock.now()
            val loc = SavedLocation(ids.newId(), label, description, input.category, input.groupId, input.coordinate, input.radiusM, now, now)
            q.insertLocation(
                loc.id, loc.label, loc.description, loc.category.storageKey, loc.groupId,
                loc.coordinate.latitude, loc.coordinate.longitude, Geohash.encode(loc.coordinate), loc.radiusM,
                now.toEpochMilliseconds(), now.toEpochMilliseconds(),
            )
            log.i { "Saved place '${loc.label}'" }
            loc
        }
    }

    override suspend fun update(location: SavedLocation): AppResult<SavedLocation> = dispatchers.db("save place") {
        database.transactionWithResult {
            q.selectLocationById(location.id).executeAsOneOrNull() ?: throw AppException(AppError.NotFound("Place"))
            val (label, description) = validate(location.label, location.description, location.radiusM, location.groupId)
            val now = clock.now()
            val updated = location.copy(label = label, description = description, updatedAt = now)
            q.updateLocation(
                label = updated.label, description = updated.description, category = updated.category.storageKey, groupId = updated.groupId,
                latitude = updated.coordinate.latitude, longitude = updated.coordinate.longitude, geohash = Geohash.encode(updated.coordinate),
                radiusM = updated.radiusM, updatedAt = now.toEpochMilliseconds(), id = updated.id,
            )
            updated
        }
    }

    override suspend fun delete(id: String): AppResult<Unit> = dispatchers.db("delete place") { q.deleteLocation(id) }

    override fun observeGroups(): Flow<List<LocationGroup>> = q.selectGroups().asFlow().mapToList(dispatchers.io).map { rows -> rows.map { it.toDomain() } }

    override suspend fun createGroup(name: String): AppResult<LocationGroup> = dispatchers.db("save group") {
        database.transactionWithResult {
            val n = validName(name, LocationGroup.NAME_MAX, "group")
            if (q.countGroupsNamed(n, "").executeAsOne() > 0) throw AppException(AppError.Validation("You already have a group called “$n”"))
            val g = LocationGroup(ids.newId(), n, clock.now())
            q.insertGroup(g.id, g.name, g.createdAt.toEpochMilliseconds())
            g
        }
    }

    override suspend fun renameGroup(id: String, name: String): AppResult<Unit> = dispatchers.db("rename group") {
        database.transaction {
            val n = validName(name, LocationGroup.NAME_MAX, "group")
            if (q.countGroupsNamed(n, id).executeAsOne() > 0) throw AppException(AppError.Validation("You already have a group called “$n”"))
            q.renameGroup(n, id)
        }
    }

    override suspend fun deleteGroup(id: String): AppResult<Unit> = dispatchers.db("delete group") { q.deleteGroup(id) }
}

class SqlVisitRepository(
    private val database: GhostDatabase,
    private val dispatchers: DispatcherProvider,
    private val ids: IdGenerator = IdGenerator.Uuid,
) : VisitRepository {
    private val q get() = database.placesQueries

    override fun observeAll(limit: Long): Flow<List<LocationVisit>> = q.selectVisits(limit).asFlow().mapToList(dispatchers.io).map { r -> r.map { it.toDomain() } }

    override fun observeForLocation(locationId: String): Flow<List<LocationVisit>> =
        q.selectVisitsForLocation(locationId).asFlow().mapToList(dispatchers.io).map { r -> r.map { it.toDomain() } }

    override fun observeSummaries(): Flow<Map<String, VisitSummary>> = q.visitSummaries().asFlow().mapToList(dispatchers.io).map { rows ->
        rows.associate { it.location_id to VisitSummary(it.location_id, it.total, it.last_arrived?.let { t -> Instant.fromEpochMilliseconds(t) }) }
    }

    override suspend fun openVisits(): List<LocationVisit> = dispatchers.db("read visits") {
        q.selectOpenVisits().executeAsList().map { it.toDomain() }
    }.getOrThrow()

    override suspend fun open(locationId: String, at: Instant): AppResult<LocationVisit> = dispatchers.db("record a visit") {
        val v = LocationVisit(ids.newId(), locationId, at, at, null)
        q.insertVisit(v.id, v.locationId, at.toEpochMilliseconds(), at.toEpochMilliseconds())
        v
    }

    override suspend fun touch(visitId: String, at: Instant): AppResult<Unit> = dispatchers.db("record a visit") { q.touchVisit(at.toEpochMilliseconds(), visitId) }

    override suspend fun close(visitId: String, leftAt: Instant): AppResult<Unit> = dispatchers.db("record a visit") { q.closeVisit(leftAt.toEpochMilliseconds(), visitId) }

    override suspend fun clearAll(): AppResult<Unit> = dispatchers.db("clear visit history") { q.deleteAllVisits() }
}

class SqlCollectionRepository(
    private val database: GhostDatabase,
    private val dispatchers: DispatcherProvider,
    private val clock: AppClock = AppClock.System,
    private val ids: IdGenerator = IdGenerator.Uuid,
) : CollectionRepository {
    private val q get() = database.collectionsQueries

    override fun observeAll(): Flow<List<GhostCollection>> = q.selectCollections().asFlow().mapToList(dispatchers.io).map { rows ->
        rows.map { GhostCollection(it.id, it.name, Instant.fromEpochMilliseconds(it.created_at), Instant.fromEpochMilliseconds(it.updated_at), it.members, it.description, decodeLock(it.lock_json)) }
    }

    private fun decodeLock(json: String?): com.ghostnotes.shared.domain.special.CollectionLock? = json?.let {
        runCatching { com.ghostnotes.shared.data.GhostJson.decodeFromString(com.ghostnotes.shared.domain.special.CollectionLock.serializer(), it) }.getOrNull()
    }

    override suspend fun get(id: String): GhostCollection? = dispatchers.db("read collection") {
        q.selectCollectionById(id).executeAsOneOrNull()?.let {
            GhostCollection(it.id, it.name, Instant.fromEpochMilliseconds(it.created_at), Instant.fromEpochMilliseconds(it.updated_at), 0, it.description, decodeLock(it.lock_json))
        }
    }.getOrNull()

    override suspend fun setLock(id: String, lock: com.ghostnotes.shared.domain.special.CollectionLock?): AppResult<Unit> = dispatchers.db("lock collection") {
        if (q.selectCollectionById(id).executeAsOneOrNull() == null) throw AppException(AppError.NotFound("Collection $id"))
        q.setCollectionLock(lock?.let { com.ghostnotes.shared.data.GhostJson.encodeToString(com.ghostnotes.shared.domain.special.CollectionLock.serializer(), it) }, id)
    }

    override fun observeMemberships(): Flow<Map<GhostId, Set<String>>> = q.selectMemberships().asFlow().mapToList(dispatchers.io).map { rows ->
        rows.groupBy({ GhostId(it.object_id) }, { it.collection_id }).mapValues { it.value.toSet() }
    }

    override fun observeForObject(objectId: GhostId): Flow<Set<String>> =
        q.selectForObject(objectId.value).asFlow().mapToList(dispatchers.io).map { it.toSet() }

    override suspend fun create(name: String): AppResult<GhostCollection> = dispatchers.db("save collection") {
        database.transactionWithResult {
            val n = validName(name, GhostCollection.NAME_MAX, "collection")
            if (q.countCollectionsNamed(n, "").executeAsOne() > 0) throw AppException(AppError.Validation("You already have a collection called “$n”"))
            val now = clock.now()
            val c = GhostCollection(ids.newId(), n, now, now)
            q.insertCollection(c.id, c.name, now.toEpochMilliseconds(), now.toEpochMilliseconds())
            c
        }
    }

    override suspend fun rename(id: String, name: String): AppResult<Unit> = dispatchers.db("rename collection") {
        database.transaction {
            val n = validName(name, GhostCollection.NAME_MAX, "collection")
            if (q.countCollectionsNamed(n, id).executeAsOne() > 0) throw AppException(AppError.Validation("You already have a collection called “$n”"))
            q.renameCollection(n, clock.now().toEpochMilliseconds(), id)
        }
    }

    override suspend fun delete(id: String): AppResult<Unit> = dispatchers.db("delete collection") { q.deleteCollection(id) }

    override suspend fun setMember(collectionId: String, objectId: GhostId, member: Boolean): AppResult<Unit> = dispatchers.db("update collection") {
        database.transaction {
            q.selectCollectionById(collectionId).executeAsOneOrNull() ?: throw AppException(AppError.NotFound("Collection"))
            val now = clock.now().toEpochMilliseconds()
            if (member) q.addMember(collectionId, objectId.value, now) else q.removeMember(collectionId, objectId.value)
            q.touchCollection(now, collectionId)
        }
    }

    override suspend fun setMembers(collectionId: String, objectIds: Collection<GhostId>, member: Boolean): AppResult<Unit> = dispatchers.db("update collection") {
        database.transaction {
            q.selectCollectionById(collectionId).executeAsOneOrNull() ?: throw AppException(AppError.NotFound("Collection"))
            val now = clock.now().toEpochMilliseconds()
            objectIds.forEach { id ->
                if (member) {
                    database.ghostObjectQueries.selectById(id.value).executeAsOneOrNull() ?: throw AppException(AppError.NotFound("Object ${id.value}"))
                    q.addMember(collectionId, id.value, now)
                } else q.removeMember(collectionId, id.value)
            }
            q.touchCollection(now, collectionId)
        }
    }

    override suspend fun setDescription(id: String, description: String): AppResult<Unit> = dispatchers.db("update collection") {
        val d = description.trim()
        if (d.length > GhostCollection.DESCRIPTION_MAX) throw AppException(AppError.Validation("Descriptions are at most ${GhostCollection.DESCRIPTION_MAX} characters"))
        database.transaction {
            q.selectCollectionById(id).executeAsOneOrNull() ?: throw AppException(AppError.NotFound("Collection"))
            q.updateCollectionDescription(d, clock.now().toEpochMilliseconds(), id)
        }
    }
}
