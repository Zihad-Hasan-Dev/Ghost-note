package com.ghostnotes.shared.data.repository

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import co.touchlab.kermit.Logger
import com.ghostnotes.shared.core.AppClock
import com.ghostnotes.shared.core.DispatcherProvider
import com.ghostnotes.shared.core.getOrThrow
import com.ghostnotes.shared.data.media.MediaFileStore
import com.ghostnotes.shared.db.GhostDatabase
import com.ghostnotes.shared.db.Offline_region
import com.ghostnotes.shared.domain.map.GeoBounds
import com.ghostnotes.shared.domain.map.LabelKind
import com.ghostnotes.shared.domain.map.MapTileStore
import com.ghostnotes.shared.domain.map.OfflineRegion
import com.ghostnotes.shared.domain.map.PlaceName
import com.ghostnotes.shared.domain.map.PlaceNameIndex
import com.ghostnotes.shared.domain.map.RegionStatus
import com.ghostnotes.shared.domain.map.SourceTemplate
import com.ghostnotes.shared.domain.map.StoredTile
import com.ghostnotes.shared.domain.map.TileKey
import com.ghostnotes.shared.domain.map.TileStorageUsage
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlin.math.roundToLong
import kotlin.time.Instant

private fun Offline_region.toDomain() = OfflineRegion(
    id = id,
    name = name,
    bounds = GeoBounds(south, west, north, east),
    minZoom = min_zoom.toInt(),
    maxZoom = max_zoom.toInt(),
    tileCount = tile_count.toInt(),
    downloadedCount = downloaded_count.toInt(),
    bytes = bytes,
    status = RegionStatus.entries.firstOrNull { it.name == status } ?: RegionStatus.PAUSED,
    message = message,
    createdAt = Instant.fromEpochMilliseconds(created_at),
    completedAt = completed_at?.let { Instant.fromEpochMilliseconds(it) },
)

/**
 * Map tiles as files under `maps/<source>/<z>/<x>/<y>.mvt` (in the app's private files folder, so
 * the system does not clear them like a cache), indexed in `map_tile` for least-recently-used
 * eviction. Tiles listed by an offline area are never evicted.
 */
class SqlMapTileStore(
    private val database: GhostDatabase,
    private val files: MediaFileStore,
    private val dispatchers: DispatcherProvider,
    private val clock: AppClock = AppClock.System,
) : MapTileStore {
    private val log = Logger.withTag("TileStore")
    private val q get() = database.mapTilesQueries

    private fun path(source: String, k: TileKey) = "$source/${k.z}/${k.x}/${k.y}.mvt"

    override suspend fun read(source: String, key: TileKey): StoredTile? = dispatchers.db("read a map tile") {
        val row = q.selectTile(source, key.z.toLong(), key.x.toLong(), key.y.toLong()).executeAsOneOrNull() ?: return@db null
        val p = path(source, key)
        val bytes = runCatching { files.read(p) }.getOrNull()
        if (bytes == null) {
            // The index says it is there but the file is gone (cleared storage): forget it.
            q.deleteTile(source, key.z.toLong(), key.x.toLong(), key.y.toLong())
            return@db null
        }
        val now = clock.now().toEpochMilliseconds()
        if (now - row.last_used_at > TOUCH_AFTER_MS) q.touchTile(now, source, key.z.toLong(), key.x.toLong(), key.y.toLong())
        StoredTile(bytes, row.fetched_at)
    }.getOrThrow()

    override suspend fun write(source: String, key: TileKey, bytes: ByteArray) {
        dispatchers.db("save a map tile") {
            files.writeAtomically(path(source, key), bytes)
            val now = clock.now().toEpochMilliseconds()
            q.upsertTile(source, key.z.toLong(), key.x.toLong(), key.y.toLong(), bytes.size.toLong(), now, now)
        }.getOrThrow()
    }

    override suspend fun delete(source: String, key: TileKey) {
        dispatchers.db("delete a map tile") {
            q.deleteTile(source, key.z.toLong(), key.x.toLong(), key.y.toLong())
            files.delete(path(source, key))
        }.getOrThrow()
    }

    override suspend fun storedSizes(source: String, keys: Collection<TileKey>): Map<TileKey, Long> = dispatchers.db("check map tiles") {
        database.transactionWithResult {
            val out = HashMap<TileKey, Long>()
            for (k in keys) q.selectTile(source, k.z.toLong(), k.x.toLong(), k.y.toLong()).executeAsOneOrNull()?.let { out[k] = it.size_bytes }
            out
        }
    }.getOrThrow()

    override suspend fun usage(): TileStorageUsage = dispatchers.db("measure map storage") {
        val all = q.tileUsage().executeAsOne()
        val pinned = q.pinnedUsage().executeAsOne()
        TileStorageUsage(all.tiles, all.bytes ?: 0L, pinned.tiles, pinned.bytes ?: 0L)
    }.getOrThrow()

    override suspend fun trim(maxUnpinnedBytes: Long): Int = dispatchers.db("trim the map cache") {
        val rows = q.unpinnedOldestFirst().executeAsList()
        var total = rows.sumOf { it.size_bytes }
        var removed = 0
        for (r in rows) {
            if (total <= maxUnpinnedBytes) break
            q.deleteTile(r.source, r.z, r.x, r.y)
            files.delete(path(r.source, TileKey(r.z.toInt(), r.x.toInt(), r.y.toInt())))
            total -= r.size_bytes
            removed++
        }
        if (removed > 0) log.i { "Evicted $removed map tiles from the cache" }
        removed
    }.getOrThrow()

    override suspend fun clearUnpinned(): Int = trim(0)

    override fun observeRegions(): Flow<List<OfflineRegion>> = q.selectRegions().asFlow().mapToList(dispatchers.io).map { rows -> rows.map { it.toDomain() } }

    override suspend fun region(id: String): OfflineRegion? = dispatchers.db("read an offline area") { q.selectRegion(id).executeAsOneOrNull()?.toDomain() }.getOrThrow()

    override suspend fun createRegion(region: OfflineRegion, tiles: Collection<TileKey>) {
        dispatchers.db("save an offline area") {
            database.transaction {
                val b = region.bounds
                q.insertRegion(
                    region.id, com.ghostnotes.shared.domain.map.MapTileService.SOURCE_ID, region.name, b.south, b.west, b.north, b.east,
                    region.minZoom.toLong(), region.maxZoom.toLong(), region.tileCount.toLong(), region.downloadedCount.toLong(), region.bytes,
                    region.status.name, region.message, region.createdAt.toEpochMilliseconds(), region.completedAt?.toEpochMilliseconds(),
                )
                tiles.forEach { q.insertRegionTile(region.id, it.z.toLong(), it.x.toLong(), it.y.toLong()) }
            }
        }.getOrThrow()
    }

    override suspend fun updateRegion(id: String, downloaded: Int, bytes: Long, status: RegionStatus, message: String?, completedAt: Instant?) {
        dispatchers.db("update an offline area") {
            q.updateRegion(downloaded.toLong(), bytes, status.name, message, completedAt?.toEpochMilliseconds(), id)
        }.getOrThrow()
    }

    override suspend fun regionTiles(id: String): List<TileKey> = dispatchers.db("read an offline area") {
        q.selectRegionTiles(id).executeAsList().map { TileKey(it.z.toInt(), it.x.toInt(), it.y.toInt()) }
    }.getOrThrow()

    override suspend fun deleteRegion(id: String) {
        dispatchers.db("delete an offline area") { q.deleteRegion(id) }.getOrThrow()
    }

    override suspend fun sourceTemplate(source: String): SourceTemplate? = dispatchers.db("read the map source") {
        q.selectSource(source).executeAsOneOrNull()?.let { SourceTemplate(it.template, it.fetched_at) }
    }.getOrThrow()

    override suspend fun saveSourceTemplate(source: String, template: SourceTemplate) {
        dispatchers.db("save the map source") { q.upsertSource(source, template.template, template.fetchedAtMillis) }.getOrThrow()
    }

    private companion object {
        const val TOUCH_AFTER_MS = 60L * 60 * 1000
    }
}

class SqlPlaceNameIndex(
    private val database: GhostDatabase,
    private val dispatchers: DispatcherProvider,
) : PlaceNameIndex {
    private val q get() = database.mapTilesQueries

    override suspend fun add(names: List<PlaceName>) {
        if (names.isEmpty()) return
        dispatchers.db("index map names") {
            if (q.countNames().executeAsOne() >= MAX_NAMES) return@db
            database.transaction {
                for (n in names) {
                    val lat = n.coordinate.latitude
                    val lon = n.coordinate.longitude
                    // Road names repeat along every segment: one entry per ~1 km cell is enough to find the street.
                    val grid = if (n.kind == LabelKind.ROAD) 100.0 else 10_000.0
                    q.insertName(n.name, n.name.lowercase(), n.kind.name, lat, lon, (lat * grid).roundToLong(), (lon * grid).roundToLong())
                }
            }
        }.getOrThrow()
    }

    override suspend fun search(query: String, limit: Int): List<PlaceName> {
        val t = query.trim().lowercase()
        if (t.isEmpty()) return emptyList()
        val escaped = t.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        return dispatchers.db("search map names") {
            q.searchNames("%$escaped%", limit.toLong()).executeAsList().map {
                PlaceName(it.name, LabelKind.entries.firstOrNull { k -> k.name == it.kind } ?: LabelKind.POI, GeoCoordinate(it.latitude, it.longitude))
            }
        }.getOrThrow()
    }

    override suspend fun count(): Long = dispatchers.db("count map names") { q.countNames().executeAsOne() }.getOrThrow()

    override suspend fun clear() {
        dispatchers.db("clear map names") { q.deleteNames() }.getOrThrow()
    }

    private companion object {
        const val MAX_NAMES = 200_000L
    }
}
