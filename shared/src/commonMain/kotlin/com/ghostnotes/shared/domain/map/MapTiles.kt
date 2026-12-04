package com.ghostnotes.shared.domain.map

import co.touchlab.kermit.Logger
import com.ghostnotes.shared.core.AppClock
import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppInfo
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.core.DispatcherProvider
import com.ghostnotes.shared.core.IdGenerator
import com.ghostnotes.shared.core.appCatching
import com.ghostnotes.shared.domain.repository.SettingsRepository
import com.ghostnotes.shared.platform.Gzip
import com.ghostnotes.shared.platform.HttpClient
import com.ghostnotes.shared.platform.isGzip
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/* ------------------------------------------------------------------------------------------------
 * Storage
 * --------------------------------------------------------------------------------------------- */

class StoredTile(val bytes: ByteArray, val fetchedAtMillis: Long)

data class TileStorageUsage(val tiles: Long, val bytes: Long, val pinnedTiles: Long, val pinnedBytes: Long)

enum class RegionStatus { DOWNLOADING, COMPLETE, PAUSED, FAILED }

/** A map area the user downloaded for offline use. Its tiles are pinned: the cache never evicts them. */
data class OfflineRegion(
    val id: String,
    val name: String,
    val bounds: GeoBounds,
    val minZoom: Int,
    val maxZoom: Int,
    val tileCount: Int,
    val downloadedCount: Int,
    val bytes: Long,
    val status: RegionStatus,
    val message: String?,
    val createdAt: Instant,
    val completedAt: Instant?,
) {
    val isComplete: Boolean get() = status == RegionStatus.COMPLETE && downloadedCount >= tileCount

    companion object { const val NAME_MAX = 60 }
}

data class SourceTemplate(val template: String, val fetchedAtMillis: Long)

/** Tile files and their index. Implemented by `SqlMapTileStore` (files under the app's private folder). */
interface MapTileStore {
    suspend fun read(source: String, key: TileKey): StoredTile?
    suspend fun write(source: String, key: TileKey, bytes: ByteArray)
    suspend fun delete(source: String, key: TileKey)
    /** Sizes of those of [keys] that are stored. */
    suspend fun storedSizes(source: String, keys: Collection<TileKey>): Map<TileKey, Long>
    suspend fun usage(): TileStorageUsage
    /** Evicts least-recently used tiles that no offline area needs until the rest fits in [maxUnpinnedBytes]. */
    suspend fun trim(maxUnpinnedBytes: Long): Int
    suspend fun clearUnpinned(): Int

    fun observeRegions(): Flow<List<OfflineRegion>>
    suspend fun region(id: String): OfflineRegion?
    suspend fun createRegion(region: OfflineRegion, tiles: Collection<TileKey>)
    suspend fun updateRegion(id: String, downloaded: Int, bytes: Long, status: RegionStatus, message: String?, completedAt: Instant?)
    suspend fun regionTiles(id: String): List<TileKey>
    /** Deletes the area. Its tiles stay as ordinary cache (evicted later) unless another area needs them. */
    suspend fun deleteRegion(id: String)

    suspend fun sourceTemplate(source: String): SourceTemplate?
    suspend fun saveSourceTemplate(source: String, template: SourceTemplate)
}

/** Names from stored tiles, for offline place search. */
interface PlaceNameIndex {
    suspend fun add(names: List<PlaceName>)
    suspend fun search(query: String, limit: Int = 30): List<PlaceName>
    suspend fun count(): Long
    suspend fun clear()
}

/* ------------------------------------------------------------------------------------------------
 * Loading
 * --------------------------------------------------------------------------------------------- */

enum class NetworkHealth {
    /** The user has the street map off: no request is ever made. */
    DISABLED,
    UNKNOWN,
    ONLINE,
    /** The last request could not reach the server. Retried after a short pause. */
    OFFLINE,
}

sealed interface TileOutcome {
    data class Ready(val tile: StyledTile, val fromNetwork: Boolean) : TileOutcome
    data class Unavailable(val reason: Reason) : TileOutcome {
        enum class Reason {
            /** Not on this device, and the street map (network) is off. */
            NOT_STORED_MAP_OFF,
            /** Not on this device, and the server cannot be reached. */
            NOT_STORED_OFFLINE,
            /** The server answered with an error. */
            SERVER_ERROR,
        }
    }
}

/**
 * Tiles from OpenFreeMap (OpenMapTiles schema, zoom 0–14), with this device first: memory → disk →
 * network. The network is used only when the user has turned the street map on, with at most
 * [MAX_PARALLEL] requests at a time across the whole app (OpenFreeMap's limit for apps) and a
 * User-Agent naming the app. Every tile fetched is kept on disk, so areas seen once work offline;
 * areas downloaded on purpose ([OfflineRegionManager]) are pinned and never evicted.
 */
class MapTileService(
    private val store: MapTileStore,
    private val http: HttpClient,
    private val settings: SettingsRepository,
    private val names: PlaceNameIndex,
    appInfo: AppInfo,
    private val dispatchers: DispatcherProvider,
    scope: CoroutineScope,
    /** Phase 9: when the system reports no network, no request is attempted (no timeouts, no battery spent). */
    private val connectivity: com.ghostnotes.shared.platform.ConnectivityMonitor? = null,
    private val clock: AppClock = AppClock.System,
) {
    private val log = Logger.withTag("MapTiles")
    private val semaphore = Semaphore(MAX_PARALLEL)
    private val templateMutex = Mutex()
    private var cachedTemplate: SourceTemplate? = null
    private var offlineUntil: Instant? = null
    private var writesSinceTrim = 0
    private val indexed = HashSet<TileKey>()
    private val indexedMutex = Mutex()

    val userAgent: String = "GhostNotes/${appInfo.versionName} (${appInfo.platform.displayName}; personal offline-first map)"

    private val _network = MutableStateFlow(if (settings.settings.value.mapOnlineTiles) NetworkHealth.UNKNOWN else NetworkHealth.DISABLED)
    val network: StateFlow<NetworkHealth> = _network.asStateFlow()

    private val networkAllowed: Boolean get() = settings.settings.value.mapOnlineTiles

    init {
        scope.launch { settings.settings.collect { onSettingsChanged() } }
        connectivity?.let { c ->
            scope.launch {
                c.online.collect { online ->
                    if (!networkAllowed) return@collect
                    if (online) { offlineUntil = null; if (_network.value == NetworkHealth.OFFLINE) _network.value = NetworkHealth.UNKNOWN }
                    else _network.value = NetworkHealth.OFFLINE
                }
            }
        }
    }

    private fun onSettingsChanged() {
        _network.update { if (!networkAllowed) NetworkHealth.DISABLED else if (it == NetworkHealth.DISABLED) NetworkHealth.UNKNOWN else it }
        if (networkAllowed) offlineUntil = null
    }

    /**
     * Loads, decodes and styles a tile. Never throws for ordinary failures. Runs entirely off the
     * caller's thread, so a busy UI thread never holds one of the shared network slots.
     */
    suspend fun styled(key: TileKey): TileOutcome = withContext(dispatchers.io) { loadStyled(key) }

    private suspend fun loadStyled(key: TileKey): TileOutcome {
        val stored = runCatching { store.read(SOURCE_ID, key) }.getOrNull()
        val stale = stored != null && clock.now().toEpochMilliseconds() - stored.fetchedAtMillis > REFRESH_AFTER.inWholeMilliseconds
        if (stored != null && !(stale && networkAllowed && !isBackingOff())) {
            return decode(key, stored.bytes, fromNetwork = false) ?: TileOutcome.Unavailable(TileOutcome.Unavailable.Reason.SERVER_ERROR)
        }
        if (!networkAllowed) {
            return TileOutcome.Unavailable(TileOutcome.Unavailable.Reason.NOT_STORED_MAP_OFF)
        }
        return when (val r = fetchAndStore(key)) {
            is AppResult.Ok -> decode(key, r.value, fromNetwork = true) ?: TileOutcome.Unavailable(TileOutcome.Unavailable.Reason.SERVER_ERROR)
            is AppResult.Err -> {
                // A stale copy is better than nothing.
                if (stored != null) decode(key, stored.bytes, fromNetwork = false)?.let { return it }
                TileOutcome.Unavailable(
                    if (r.error is AppError.Network) TileOutcome.Unavailable.Reason.NOT_STORED_OFFLINE else TileOutcome.Unavailable.Reason.SERVER_ERROR,
                )
            }
        }
    }

    private suspend fun decode(key: TileKey, bytes: ByteArray, fromNetwork: Boolean): TileOutcome.Ready? = withContext(dispatchers.default) {
        try {
            val raw = if (isGzip(bytes)) Gzip.gunzip(bytes) else bytes
            val styled = MapStyle.style(key, VectorTile.decode(raw))
            if (key.z >= NAME_INDEX_MIN_ZOOM && styled.labels.isNotEmpty()) indexNames(key, styled)
            TileOutcome.Ready(styled, fromNetwork)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // A damaged file: drop it so it is fetched again next time.
            log.w(e) { "Tile $key could not be decoded; removing it" }
            runCatching { store.delete(SOURCE_ID, key) }
            null
        }
    }

    private suspend fun indexNames(key: TileKey, tile: StyledTile) {
        if (!indexedMutex.withLock { indexed.add(key) }) return
        val list = tile.labels.filter { it.kind != LabelKind.COUNTRY && it.kind != LabelKind.STATE }
            .map { PlaceName(it.text, it.kind, WebMercator.toGeo(it.world)) }
        runCatching { names.add(list) }.onFailure { log.w(it) { "Could not index names of $key" } }
    }

    /** Fetches a tile for an offline area (even if stored, the size is returned). */
    suspend fun ensureStored(key: TileKey): AppResult<Long> {
        store.storedSizes(SOURCE_ID, listOf(key))[key]?.let { return AppResult.Ok(it) }
        if (!networkAllowed) return AppResult.Err(AppError.Validation("Turn on the street map to download map areas"))
        return when (val r = fetchAndStore(key)) {
            is AppResult.Ok -> AppResult.Ok(r.value.size.toLong())
            is AppResult.Err -> r
        }
    }

    suspend fun storedSizes(keys: Collection<TileKey>): Map<TileKey, Long> = store.storedSizes(SOURCE_ID, keys)

    private fun isBackingOff(): Boolean = offlineUntil?.let { clock.now() < it } == true

    private suspend fun fetchAndStore(key: TileKey): AppResult<ByteArray> {
        if (isBackingOff()) return AppResult.Err(AppError.Network("Offline"))
        if (connectivity?.online?.value == false) { _network.value = NetworkHealth.OFFLINE; return AppResult.Err(AppError.Network("Offline")) }
        val template = when (val t = template()) {
            is AppResult.Ok -> t.value
            is AppResult.Err -> return t
        }
        val url = template.replace("{z}", key.z.toString()).replace("{x}", key.x.toString()).replace("{y}", key.y.toString())
        val response = semaphore.withPermit { http.get(url, mapOf("User-Agent" to userAgent, "Accept" to "application/x-protobuf,*/*")) }
        return when (response) {
            is AppResult.Err -> {
                if (response.error is AppError.Network) markOffline()
                response
            }
            is AppResult.Ok -> {
                markOnline()
                val resp = response.value
                // 204 / 404 at high zoom mean "nothing here" (open sea): an empty tile is valid and worth keeping.
                val body = when {
                    resp.isSuccess -> resp.body
                    resp.status == 404 -> ByteArray(0)
                    else -> return AppResult.Err(AppError.Unexpected("Tile server answered ${resp.status}"))
                }
                appCatching(mapError = { AppError.Storage("Could not save a map tile", it) }) {
                    store.write(SOURCE_ID, key, body)
                    if (++writesSinceTrim >= TRIM_EVERY) {
                        writesSinceTrim = 0
                        store.trim(CACHE_LIMIT_BYTES)
                    }
                    body
                }
            }
        }
    }

    private fun markOffline() {
        offlineUntil = clock.now() + BACKOFF
        _network.value = NetworkHealth.OFFLINE
    }

    private fun markOnline() {
        offlineUntil = null
        _network.value = NetworkHealth.ONLINE
    }

    /** Resolves the current tile URL template from OpenFreeMap's TileJSON (versioned weekly), cached for a week. */
    private suspend fun template(): AppResult<String> = templateMutex.withLock {
        val now = clock.now().toEpochMilliseconds()
        val known = cachedTemplate ?: runCatching { store.sourceTemplate(SOURCE_ID) }.getOrNull()?.also { cachedTemplate = it }
        if (known != null && now - known.fetchedAtMillis < TEMPLATE_MAX_AGE.inWholeMilliseconds) return AppResult.Ok(known.template)
        val r = http.get(TILEJSON_URL, mapOf("User-Agent" to userAgent, "Accept" to "application/json"))
        val fresh = (r as? AppResult.Ok)?.value?.takeIf { it.isSuccess }?.let { parseTemplate(it.body.decodeToString()) }
        when {
            fresh != null -> {
                markOnline()
                val t = SourceTemplate(fresh, now)
                cachedTemplate = t
                runCatching { store.saveSourceTemplate(SOURCE_ID, t) }
                AppResult.Ok(fresh)
            }
            known != null -> AppResult.Ok(known.template) // stale but usable
            r is AppResult.Err -> { if (r.error is AppError.Network) markOffline(); r }
            else -> AppResult.Err(AppError.Unexpected("The map server's tile list could not be read"))
        }
    }

    companion object {
        const val SOURCE_ID = "openfreemap"
        const val TILEJSON_URL = "https://tiles.openfreemap.org/planet"
        const val MAX_TILE_ZOOM = 14
        const val MAX_PARALLEL = 4
        const val CACHE_LIMIT_BYTES = 150L * 1024 * 1024
        const val NAME_INDEX_MIN_ZOOM = 10
        /** Required attribution (OpenFreeMap terms, ODbL). */
        const val ATTRIBUTION = "OpenFreeMap · © OpenMapTiles · © OpenStreetMap contributors"
        private const val TRIM_EVERY = 64
        private val BACKOFF = 20.seconds
        private val TEMPLATE_MAX_AGE = 7.days
        private val REFRESH_AFTER = 90.days

        internal fun parseTemplate(json: String): String? = runCatching {
            Json.parseToJsonElement(json).jsonObject["tiles"]!!.jsonArray.first().jsonPrimitive.content
                .takeIf { it.startsWith("https://") && "{z}" in it && "{x}" in it && "{y}" in it }
        }.getOrNull()
    }
}

/* ------------------------------------------------------------------------------------------------
 * Offline areas
 * --------------------------------------------------------------------------------------------- */

data class RegionEstimate(val tiles: Int, val approxBytes: Long, val minZoom: Int, val maxZoom: Int, val problem: String?) {
    val ok: Boolean get() = problem == null
}

data class RegionProgress(val regionId: String, val done: Int, val total: Int, val bytes: Long, val running: Boolean)

/**
 * Downloads map areas the user picks, within OpenFreeMap's rules for apps: each download at most
 * [MAX_TILES] tiles and [MAX_BYTES], at most 4 requests at a time (shared with the live map), started
 * by the user. Larger areas are saved as several downloads. Downloads keep going when the screen is
 * left (application scope); an interrupted one is marked paused and can be resumed.
 */
class OfflineRegionManager(
    private val service: MapTileService,
    private val store: MapTileStore,
    private val settings: SettingsRepository,
    private val scope: CoroutineScope,
    private val clock: AppClock = AppClock.System,
    private val ids: IdGenerator = IdGenerator.Uuid,
) {
    private val log = Logger.withTag("OfflineMaps")
    private val jobs = HashMap<String, Job>()
    private val _progress = MutableStateFlow<Map<String, RegionProgress>>(emptyMap())
    val progress: StateFlow<Map<String, RegionProgress>> = _progress.asStateFlow()

    fun observeRegions(): Flow<List<OfflineRegion>> = store.observeRegions()

    suspend fun estimate(bounds: GeoBounds, minZoom: Int, maxZoom: Int = MapTileService.MAX_TILE_ZOOM): RegionEstimate {
        val lo = minZoom.coerceIn(0, MapTileService.MAX_TILE_ZOOM)
        val hi = maxZoom.coerceIn(lo, MapTileService.MAX_TILE_ZOOM)
        val tiles = WebMercator.countTiles(bounds, lo, hi)
        val usage = runCatching { store.usage() }.getOrNull()
        val avg = if (usage != null && usage.tiles >= 20) (usage.bytes / usage.tiles).coerceIn(5_000, 120_000) else DEFAULT_TILE_BYTES
        val bytes = tiles * avg
        val problem = when {
            tiles > MAX_TILES -> "This area needs $tiles map tiles. One download can have at most $MAX_TILES: zoom in, or save it as several smaller areas."
            bytes > MAX_BYTES -> "This area would be about ${bytes / (1024 * 1024)} MB. One download can be at most ${MAX_BYTES / (1024 * 1024)} MB: zoom in, or save it as several smaller areas."
            else -> null
        }
        return RegionEstimate(tiles, bytes, lo, hi, problem)
    }

    suspend fun start(name: String, bounds: GeoBounds, minZoom: Int, maxZoom: Int = MapTileService.MAX_TILE_ZOOM): AppResult<OfflineRegion> {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return AppResult.Err(AppError.Validation("Give the area a name"))
        if (trimmed.length > OfflineRegion.NAME_MAX) return AppResult.Err(AppError.Validation("Names are at most ${OfflineRegion.NAME_MAX} characters"))
        if (!settings.settings.value.mapOnlineTiles) return AppResult.Err(AppError.Validation("Turn on the street map first: downloading uses the network"))
        val est = estimate(bounds, minZoom, maxZoom)
        est.problem?.let { return AppResult.Err(AppError.Validation(it)) }
        val tiles = (est.minZoom..est.maxZoom).flatMap { WebMercator.tilesIn(bounds, it) }
        val region = OfflineRegion(
            id = ids.newId(), name = trimmed, bounds = bounds, minZoom = est.minZoom, maxZoom = est.maxZoom,
            tileCount = tiles.size, downloadedCount = 0, bytes = 0, status = RegionStatus.DOWNLOADING, message = null,
            createdAt = clock.now(), completedAt = null,
        )
        val created = appCatching(mapError = { AppError.Database("Could not save the area", it) }) { store.createRegion(region, tiles) }
        if (created is AppResult.Err) return created
        log.i { "Downloading '${region.name}': ${tiles.size} tiles, z${est.minZoom}–${est.maxZoom}" }
        launch(region, tiles)
        return AppResult.Ok(region)
    }

    suspend fun resume(id: String): AppResult<Unit> {
        val region = store.region(id) ?: return AppResult.Err(AppError.NotFound("Offline area"))
        if (jobs[id]?.isActive == true) return AppResult.Ok(Unit)
        if (!settings.settings.value.mapOnlineTiles) return AppResult.Err(AppError.Validation("Turn on the street map first: downloading uses the network"))
        store.updateRegion(id, region.downloadedCount, region.bytes, RegionStatus.DOWNLOADING, null, null)
        launch(region, store.regionTiles(id))
        return AppResult.Ok(Unit)
    }

    fun cancel(id: String) {
        jobs.remove(id)?.cancel()
    }

    suspend fun delete(id: String): AppResult<Unit> {
        jobs.remove(id)?.cancel()
        _progress.update { it - id }
        return appCatching(mapError = { AppError.Database("Could not delete the area", it) }) { store.deleteRegion(id) }
    }

    /** At startup: downloads that were running when the app was closed are marked paused, never left "downloading". */
    suspend fun markInterrupted() {
        val regions = runCatching { store.observeRegionsOnce() }.getOrDefault(emptyList())
        regions.filter { it.status == RegionStatus.DOWNLOADING && jobs[it.id]?.isActive != true }.forEach {
            store.updateRegion(it.id, it.downloadedCount, it.bytes, RegionStatus.PAUSED, "Interrupted. Resume to finish.", null)
        }
    }

    private fun launch(region: OfflineRegion, tiles: List<TileKey>) {
        val job = scope.launch { run(region, tiles) }
        // Finished jobs stay in the map; every reader checks isActive.
        jobs[region.id] = job
    }

    private suspend fun run(region: OfflineRegion, tiles: List<TileKey>) {
        var done = 0
        var bytes = 0L
        var failures = 0
        var networkDown = false
        var tooBig = false
        val sizes = service.storedSizes(tiles)
        done = sizes.size
        bytes = sizes.values.sum()
        val todo = tiles.filter { it !in sizes }
        val mutex = Mutex()
        fun publish(running: Boolean) = _progress.update { it + (region.id to RegionProgress(region.id, done, tiles.size, bytes, running)) }
        publish(true)
        try {
            coroutineScope {
                val queue = Channel<TileKey>(Channel.UNLIMITED)
                todo.forEach { queue.trySend(it) }
                queue.close()
                repeat(MapTileService.MAX_PARALLEL) {
                    launch {
                        for (key in queue) {
                            if (networkDown || tooBig) break
                            when (val r = service.ensureStored(key)) {
                                is AppResult.Ok -> mutex.withLock {
                                    done++; bytes += r.value
                                    if (bytes > MAX_BYTES) tooBig = true
                                    if (done % 16 == 0) store.updateRegion(region.id, done, bytes, RegionStatus.DOWNLOADING, null, null)
                                    publish(true)
                                }
                                is AppResult.Err -> mutex.withLock {
                                    failures++
                                    if (r.error is AppError.Network) networkDown = true
                                }
                            }
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            withContext(kotlinx.coroutines.NonCancellable) {
                store.updateRegion(region.id, done, bytes, RegionStatus.PAUSED, "Paused. Resume to finish.", null)
                publish(false)
            }
            throw e
        }
        val (status, message) = when {
            tooBig -> RegionStatus.FAILED to "Stopped: this area is larger than ${MAX_BYTES / (1024 * 1024)} MB. Delete it and save smaller areas."
            done >= tiles.size -> RegionStatus.COMPLETE to null
            networkDown -> RegionStatus.PAUSED to "The map server could not be reached. Resume when you are online."
            else -> RegionStatus.PAUSED to "$failures tiles could not be downloaded. Resume to try again."
        }
        store.updateRegion(region.id, done, bytes, status, message, if (status == RegionStatus.COMPLETE) clock.now() else null)
        publish(false)
        log.i { "Area '${region.name}': $status ($done/${tiles.size} tiles, $bytes bytes)" }
    }

    companion object {
        const val MAX_TILES = 3_000
        const val MAX_BYTES = 50L * 1024 * 1024
        const val DEFAULT_TILE_BYTES = 45_000L
    }
}

/** Reads the current list once (for maintenance). */
private suspend fun MapTileStore.observeRegionsOnce(): List<OfflineRegion> = observeRegions().first()
