package com.ghostnotes.shared.domain.places

import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.domain.spatial.GeoMath
import kotlinx.coroutines.flow.Flow
import kotlin.time.Instant

/**
 * What kind of place a saved location is. Stored by [storageKey]; unknown keys from a newer version
 * read as [OTHER]. Categories drive the map's category filter and the place icons.
 */
enum class LocationCategory(val storageKey: String) {
    HOME("home"),
    WORK("work"),
    FOOD("food"),
    NATURE("nature"),
    CULTURE("culture"),
    SHOP("shop"),
    SPORT("sport"),
    TRANSPORT("transport"),
    TRAVEL("travel"),
    OTHER("other");

    companion object {
        fun fromStorageKey(key: String?): LocationCategory = entries.firstOrNull { it.storageKey == key } ?: OTHER
    }
}

/**
 * A place the user named on their map: "Tea stall by the lake", "Grandma's balcony". Ghosts within
 * [radiusM] of it belong to it (computed, never stored), and visits to it are remembered.
 */
data class SavedLocation(
    val id: String,
    val label: String,
    val description: String,
    val category: LocationCategory,
    val groupId: String?,
    val coordinate: GeoCoordinate,
    val radiusM: Double,
    val createdAt: Instant,
    val updatedAt: Instant,
) {
    fun contains(c: GeoCoordinate, extraM: Double = 0.0): Boolean = GeoMath.distanceMeters(coordinate, c) <= radiusM + extraM

    companion object {
        const val LABEL_MAX = 80
        const val DESCRIPTION_MAX = 1_000
        const val MIN_RADIUS_M = 10.0
        const val MAX_RADIUS_M = 2_000.0
        const val DEFAULT_RADIUS_M = 40.0
    }
}

data class NewSavedLocation(
    val label: String,
    val description: String = "",
    val category: LocationCategory = LocationCategory.OTHER,
    val groupId: String? = null,
    val coordinate: GeoCoordinate,
    val radiusM: Double = SavedLocation.DEFAULT_RADIUS_M,
)

/** A user-made group of places: "Dhaka walks", "Trip to Sylhet". */
data class LocationGroup(val id: String, val name: String, val createdAt: Instant) {
    companion object { const val NAME_MAX = 60 }
}

/**
 * One stay at a saved place, noticed while Ghost Notes was open with location on. [leftAt] is null
 * while the visit is still going on.
 */
data class LocationVisit(
    val id: String,
    val locationId: String,
    val arrivedAt: Instant,
    val lastSeenAt: Instant,
    val leftAt: Instant?,
) {
    val isOpen: Boolean get() = leftAt == null
    val durationMillis: Long get() = ((leftAt ?: lastSeenAt) - arrivedAt).inWholeMilliseconds.coerceAtLeast(0)
}

data class VisitSummary(val locationId: String, val count: Long, val lastArrivedAt: Instant?)

/** A user collection of ghosts ("Rooftop poems"). Phase 6 builds the library sections on top of it. */
data class GhostCollection(
    val id: String,
    val name: String,
    val createdAt: Instant,
    val updatedAt: Instant,
    val memberCount: Long = 0,
    val description: String = "",
    /** Phase 7: a password lock, or null. While locked, its members are hidden everywhere. */
    val lock: com.ghostnotes.shared.domain.special.CollectionLock? = null,
) {
    val isLocked: Boolean get() = lock != null

    companion object {
        const val NAME_MAX = 60
        const val DESCRIPTION_MAX = 500
    }
}

interface SavedLocationRepository {
    fun observeAll(): Flow<List<SavedLocation>>
    fun observe(id: String): Flow<SavedLocation?>
    suspend fun get(id: String): AppResult<SavedLocation>
    suspend fun create(input: NewSavedLocation): AppResult<SavedLocation>
    suspend fun update(location: SavedLocation): AppResult<SavedLocation>
    /** Deletes the place and its visit history. Ghosts are not touched (they keep their own positions). */
    suspend fun delete(id: String): AppResult<Unit>

    fun observeGroups(): Flow<List<LocationGroup>>
    suspend fun createGroup(name: String): AppResult<LocationGroup>
    suspend fun renameGroup(id: String, name: String): AppResult<Unit>
    /** Deletes the group. Its places stay, ungrouped. */
    suspend fun deleteGroup(id: String): AppResult<Unit>
}

interface VisitRepository {
    /** Every visit, newest first. */
    fun observeAll(limit: Long = 500): Flow<List<LocationVisit>>
    fun observeForLocation(locationId: String): Flow<List<LocationVisit>>
    fun observeSummaries(): Flow<Map<String, VisitSummary>>
    suspend fun openVisits(): List<LocationVisit>
    suspend fun open(locationId: String, at: Instant): AppResult<LocationVisit>
    suspend fun touch(visitId: String, at: Instant): AppResult<Unit>
    suspend fun close(visitId: String, leftAt: Instant): AppResult<Unit>
    suspend fun clearAll(): AppResult<Unit>
}

interface CollectionRepository {
    fun observeAll(): Flow<List<GhostCollection>>
    /** objectId → ids of the collections it is in. */
    fun observeMemberships(): Flow<Map<GhostId, Set<String>>>
    fun observeForObject(objectId: GhostId): Flow<Set<String>>
    suspend fun create(name: String): AppResult<GhostCollection>
    suspend fun rename(id: String, name: String): AppResult<Unit>
    /** Deletes the collection. Its ghosts stay in the library. */
    suspend fun delete(id: String): AppResult<Unit>
    suspend fun setMember(collectionId: String, objectId: GhostId, member: Boolean): AppResult<Unit>
    /** Adds or removes many ghosts in one transaction. */
    suspend fun setMembers(collectionId: String, objectIds: Collection<GhostId>, member: Boolean): AppResult<Unit>
    suspend fun setDescription(id: String, description: String): AppResult<Unit>
    suspend fun get(id: String): GhostCollection?
    /** Sets or removes the password lock (see CollectionLockService, which checks the password). */
    suspend fun setLock(id: String, lock: com.ghostnotes.shared.domain.special.CollectionLock?): AppResult<Unit>
}
