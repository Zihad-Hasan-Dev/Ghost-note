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
import com.ghostnotes.shared.data.GhostJson
import com.ghostnotes.shared.data.media.MediaFileStore
import com.ghostnotes.shared.db.Ghost_trail
import com.ghostnotes.shared.db.GhostDatabase
import com.ghostnotes.shared.db.Trail_checkin
import com.ghostnotes.shared.db.Trail_run
import com.ghostnotes.shared.db.Trail_stop
import com.ghostnotes.shared.domain.model.MediaAsset
import com.ghostnotes.shared.domain.repository.DraftMedia
import com.ghostnotes.shared.domain.repository.MediaRepository
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.domain.trails.CheckinMethod
import com.ghostnotes.shared.domain.trails.GhostTrail
import com.ghostnotes.shared.domain.trails.StopDetails
import com.ghostnotes.shared.domain.trails.StopInput
import com.ghostnotes.shared.domain.trails.TrailBundle
import com.ghostnotes.shared.domain.trails.TrailCheckin
import com.ghostnotes.shared.domain.trails.TrailCover
import com.ghostnotes.shared.domain.trails.TrailEngine
import com.ghostnotes.shared.domain.trails.TrailInput
import com.ghostnotes.shared.domain.trails.TrailKind
import com.ghostnotes.shared.domain.trails.TrailRepository
import com.ghostnotes.shared.domain.trails.TrailRun
import com.ghostnotes.shared.domain.trails.TrailSettings
import com.ghostnotes.shared.domain.trails.TrailStop
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlin.time.Instant

internal fun trailOwner(id: String) = "trail:$id"

internal fun decodeCover(json: String): TrailCover =
    runCatching { GhostJson.decodeFromString(TrailCover.serializer(), json) }.getOrDefault(TrailCover.Generated())

internal fun decodeTrailSettings(json: String): TrailSettings =
    runCatching { GhostJson.decodeFromString(TrailSettings.serializer(), json) }.getOrDefault(TrailSettings())

internal fun decodeStopDetails(json: String): StopDetails =
    runCatching { GhostJson.decodeFromString(StopDetails.serializer(), json) }.getOrDefault(StopDetails())

internal fun Ghost_trail.toDomain() = GhostTrail(
    id = id, kind = TrailKind.fromKey(kind), title = title, description = description,
    cover = decodeCover(cover_json), settings = decodeTrailSettings(settings_json),
    createdAt = Instant.fromEpochMilliseconds(created_at), updatedAt = Instant.fromEpochMilliseconds(updated_at),
)

internal fun Trail_stop.toDomain() = TrailStop(
    id = id, trailId = trail_id, position = position.toInt(), title = title, objectId = object_id, placeId = place_id,
    coordinate = latitude?.let { lat -> longitude?.let { lon -> runCatching { GeoCoordinate(lat, lon) }.getOrNull() } },
    radiusM = radius_m, details = decodeStopDetails(stop_json),
)

internal fun Trail_run.toDomain() = TrailRun(
    id = id, trailId = trail_id, startedAt = Instant.fromEpochMilliseconds(started_at),
    finishedAt = finished_at?.let(Instant::fromEpochMilliseconds), abandonedAt = abandoned_at?.let(Instant::fromEpochMilliseconds),
    hintsUsed = hints_used.toInt(),
)

internal fun Trail_checkin.toDomain() = TrailCheckin(
    runId = run_id, stopId = stop_id, arrivedAt = arrived_at?.let(Instant::fromEpochMilliseconds),
    completedAt = completed_at?.let(Instant::fromEpochMilliseconds), method = CheckinMethod.fromKey(method),
    distanceM = distance_m, hintsUsed = hints_used.toInt(), attempts = attempts.toInt(),
)

/**
 * Trails, stops and play history. Files (covers, hint pictures) are stored first, unattached, then given to the
 * trail ("trail:<id>") in the same transaction that writes the rows; files no longer referenced are deleted after
 * the commit. A failed save deletes the new files, so nothing half-written is left.
 */
class SqlTrailRepository(
    private val database: GhostDatabase,
    private val media: MediaRepository,
    private val files: MediaFileStore,
    private val dispatchers: DispatcherProvider,
    private val clock: AppClock = AppClock.System,
    private val ids: IdGenerator = IdGenerator.Uuid,
) : TrailRepository {
    private val log = Logger.withTag("Trails")
    private val q get() = database.trailsQueries
    private val assets get() = database.mediaAssetQueries

    override fun observeTrails(): Flow<List<GhostTrail>> = q.selectTrails().asFlow().mapToList(dispatchers.io).map { r -> r.map { it.toDomain() } }
    override fun observeAllStops(): Flow<List<TrailStop>> = q.selectAllStops().asFlow().mapToList(dispatchers.io).map { r -> r.map { it.toDomain() } }
    override fun observeAllRuns(): Flow<List<TrailRun>> = q.selectAllRuns().asFlow().mapToList(dispatchers.io).map { r -> r.map { it.toDomain() } }
    override fun observeAllCheckins(): Flow<List<TrailCheckin>> = q.selectAllCheckins().asFlow().mapToList(dispatchers.io).map { r -> r.map { it.toDomain() } }

    override fun observeBundle(id: String): Flow<TrailBundle?> = combine(
        q.selectTrail(id).asFlow().mapToOneOrNull(dispatchers.io),
        q.selectStops(id).asFlow().mapToList(dispatchers.io),
    ) { t, s -> t?.let { TrailBundle(it.toDomain(), s.map { r -> r.toDomain() }) } }

    override suspend fun bundle(id: String): AppResult<TrailBundle> = dispatchers.db("load trail") { loadBundle(id) }

    private fun loadBundle(id: String): TrailBundle {
        val t = q.selectTrail(id).executeAsOneOrNull() ?: throw AppException(AppError.NotFound("Trail $id"))
        return TrailBundle(t.toDomain(), q.selectStops(id).executeAsList().map { it.toDomain() })
    }

    override suspend fun runs(trailId: String): List<TrailRun> = withContext(dispatchers.io) { q.selectRuns(trailId).executeAsList().map { it.toDomain() } }
    override suspend fun checkins(runId: String): List<TrailCheckin> = withContext(dispatchers.io) { q.selectCheckins(runId).executeAsList().map { it.toDomain() } }

    // ───────────── files

    /** Stores the draft files unattached. Any failure deletes what was stored. */
    private suspend fun storeDrafts(media: List<DraftMedia>): Map<String, MediaAsset> {
        val stored = LinkedHashMap<String, MediaAsset>()
        try {
            for (d in media) stored[d.key] = this.media.store(d.kind, d.bytes, d.mimeType, d.extension, objectId = null).getOrThrow()
        } catch (t: Throwable) {
            discard(stored.values)
            throw t
        }
        return stored
    }

    private fun discard(stored: Collection<MediaAsset>) {
        stored.forEach { a -> runCatching { assets.deleteById(a.id) }; files.delete(a.relativePath) }
    }

    private fun remapCover(cover: TrailCover, stored: Map<String, MediaAsset>): TrailCover =
        if (cover is TrailCover.Image && cover.assetId.startsWith(DraftMedia.NEW_PREFIX)) {
            TrailCover.Image(stored[cover.assetId]?.id ?: throw AppException(AppError.Validation("The cover picture is missing")))
        } else cover

    private fun remapDetails(details: StopDetails, stored: Map<String, MediaAsset>): StopDetails {
        val hint = details.hint ?: return details
        val img = hint.imageAssetId ?: return details
        if (!img.startsWith(DraftMedia.NEW_PREFIX)) return details
        return details.copy(hint = hint.copy(imageAssetId = stored[img]?.id ?: throw AppException(AppError.Validation("The hint picture is missing"))))
    }

    /** Owned files that the trail no longer references: their rows are removed now, their files after the commit. */
    private fun collectUnreferenced(trailId: String): List<String> {
        val referenced = HashSet<String>()
        (q.selectTrail(trailId).executeAsOneOrNull()?.let { decodeCover(it.cover_json) } as? TrailCover.Image)?.let { referenced += it.assetId }
        q.selectStops(trailId).executeAsList().forEach { s -> decodeStopDetails(s.stop_json).hint?.imageAssetId?.let { referenced += it } }
        val owned = assets.selectForOwner(trailOwner(trailId)).executeAsList()
        return owned.filter { it.id !in referenced }.map { row -> assets.deleteById(row.id); row.relative_path }
    }

    /** A referenced file must be new in this save, already owned by this trail, or an existing ghost's asset is refused. */
    private fun checkOwned(trailId: String, assetId: String?, stored: Map<String, MediaAsset>) {
        if (assetId == null || stored.values.any { it.id == assetId }) return
        val row = assets.selectById(assetId).executeAsOneOrNull() ?: throw AppException(AppError.NotFound("Picture $assetId"))
        if (row.owner_ref != trailOwner(trailId)) throw AppException(AppError.Validation("That picture belongs to something else"))
    }

    private suspend fun <T> withFiles(what: String, media: List<DraftMedia>, block: (Map<String, MediaAsset>) -> Pair<T, List<String>>): AppResult<T> {
        val stored = try { storeDrafts(media) } catch (t: Throwable) { return AppResult.Err(AppError.Storage("Could not save the pictures", t)) }
        val r = dispatchers.db(what) { block(stored) }
        return when (r) {
            is AppResult.Ok -> { r.value.second.forEach { files.delete(it) }; AppResult.Ok(r.value.first) }
            is AppResult.Err -> { discard(stored.values); r }
        }
    }

    // ───────────── trails

    override suspend fun create(input: TrailInput, media: List<DraftMedia>): AppResult<GhostTrail> {
        TrailEngine.validateTrail(input)?.let { return AppResult.Err(AppError.Validation(it)) }
        val id = ids.newId()
        return withFiles("create trail", media) { stored ->
            database.transactionWithResult {
                val now = clock.now().toEpochMilliseconds()
                val cover = remapCover(input.cover, stored)
                q.insertTrail(id, input.kind.key, input.title.trim(), input.description.trim(), GhostJson.encodeToString(TrailCover.serializer(), cover),
                    GhostJson.encodeToString(TrailSettings.serializer(), input.settings), now, now)
                stored.values.forEach { assets.setOwner(trailOwner(id), it.id) }
                val dropped = collectUnreferenced(id)
                log.i { "Created ${input.kind.key} '$id'" }
                q.selectTrail(id).executeAsOne().toDomain() to dropped
            }
        }
    }

    override suspend fun update(id: String, input: TrailInput, media: List<DraftMedia>): AppResult<GhostTrail> {
        TrailEngine.validateTrail(input)?.let { return AppResult.Err(AppError.Validation(it)) }
        return withFiles("save trail", media) { stored ->
            database.transactionWithResult {
                q.selectTrail(id).executeAsOneOrNull() ?: throw AppException(AppError.NotFound("Trail $id"))
                val cover = remapCover(input.cover, stored)
                (cover as? TrailCover.Image)?.let { checkOwned(id, it.assetId, stored) }
                stored.values.forEach { assets.setOwner(trailOwner(id), it.id) }
                q.updateTrail(input.kind.key, input.title.trim(), input.description.trim(), GhostJson.encodeToString(TrailCover.serializer(), cover),
                    GhostJson.encodeToString(TrailSettings.serializer(), input.settings), clock.now().toEpochMilliseconds(), id)
                val dropped = collectUnreferenced(id)
                q.selectTrail(id).executeAsOne().toDomain() to dropped
            }
        }
    }

    override suspend fun delete(id: String): AppResult<Unit> = dispatchers.db("delete trail") {
        val paths = database.transactionWithResult {
            q.selectTrail(id).executeAsOneOrNull() ?: throw AppException(AppError.NotFound("Trail $id"))
            val owned = assets.selectForOwner(trailOwner(id)).executeAsList().map { it.relative_path }
            assets.deleteForOwner(trailOwner(id))
            q.deleteTrail(id)
            owned
        }
        paths.forEach { files.delete(it) }
        log.i { "Deleted trail '$id' and ${paths.size} file(s)" }
    }

    override suspend fun duplicate(id: String): AppResult<GhostTrail> {
        val source = when (val r = bundle(id)) { is AppResult.Ok -> r.value; is AppResult.Err -> return r }
        // Copy every owned file as a new draft file, then reuse the normal create path.
        val owned = withContext(dispatchers.io) { assets.selectForOwner(trailOwner(id)).executeAsList() }
        val drafts = ArrayList<DraftMedia>()
        val keyOf = HashMap<String, String>()
        for (row in owned) {
            val asset = media.get(row.id).getOrNull() ?: continue
            val bytes = media.readRaw(asset).getOrNull() ?: continue
            val key = "${DraftMedia.NEW_PREFIX}copy-${row.id}"
            keyOf[row.id] = key
            drafts += DraftMedia(key, asset.kind, bytes, asset.mimeType, asset.relativePath.substringAfterLast('.', "bin"))
        }
        val t = source.trail
        val cover = (t.cover as? TrailCover.Image)?.let { TrailCover.Image(keyOf[it.assetId] ?: it.assetId) } ?: t.cover
        val copy = when (val r = create(TrailInput(t.kind, (t.title + " (copy)").take(GhostTrail.TITLE_MAX), t.description, cover, t.settings), drafts.filter { it.key == (cover as? TrailCover.Image)?.assetId })) {
            is AppResult.Ok -> r.value
            is AppResult.Err -> return r
        }
        for (s in source.stops.sortedBy { it.position }) {
            val img = s.details.hint?.imageAssetId
            val details = if (img != null && keyOf[img] != null) s.details.copy(hint = s.details.hint.copy(imageAssetId = keyOf[img])) else s.details
            val r = addStop(copy.id, StopInput(s.title, s.objectId, s.placeId, s.coordinate, s.radiusM, details), drafts.filter { it.key == keyOf[img] })
            if (r is AppResult.Err) { delete(copy.id); return r }
        }
        return AppResult.Ok(copy)
    }

    // ───────────── stops

    private fun stopJson(details: StopDetails) = GhostJson.encodeToString(StopDetails.serializer(), details)

    override suspend fun addStop(trailId: String, input: StopInput, media: List<DraftMedia>): AppResult<TrailStop> {
        TrailEngine.validateStop(input)?.let { return AppResult.Err(AppError.Validation(it)) }
        val id = ids.newId()
        return withFiles("add stop", media) { stored ->
            database.transactionWithResult {
                q.selectTrail(trailId).executeAsOneOrNull() ?: throw AppException(AppError.NotFound("Trail $trailId"))
                val existing = q.selectStops(trailId).executeAsList()
                if (existing.size >= GhostTrail.MAX_STOPS) throw AppException(AppError.Validation("A trail can have up to ${GhostTrail.MAX_STOPS} stops"))
                val details = remapDetails(input.details, stored)
                checkOwned(trailId, details.hint?.imageAssetId, stored)
                q.insertStop(id, trailId, (existing.maxOfOrNull { it.position } ?: -1L) + 1, input.title.trim(), input.objectId, input.placeId,
                    input.coordinate?.latitude, input.coordinate?.longitude, input.radiusM, stopJson(details))
                stored.values.forEach { assets.setOwner(trailOwner(trailId), it.id) }
                q.touchTrail(clock.now().toEpochMilliseconds(), trailId)
                val dropped = collectUnreferenced(trailId)
                q.selectStop(id).executeAsOne().toDomain() to dropped
            }
        }
    }

    override suspend fun updateStop(stopId: String, input: StopInput, media: List<DraftMedia>): AppResult<TrailStop> {
        TrailEngine.validateStop(input)?.let { return AppResult.Err(AppError.Validation(it)) }
        return withFiles("save stop", media) { stored ->
            database.transactionWithResult {
                val row = q.selectStop(stopId).executeAsOneOrNull() ?: throw AppException(AppError.NotFound("Stop $stopId"))
                val details = remapDetails(input.details, stored)
                checkOwned(row.trail_id, details.hint?.imageAssetId, stored)
                q.updateStop(input.title.trim(), input.objectId, input.placeId, input.coordinate?.latitude, input.coordinate?.longitude, input.radiusM, stopJson(details), stopId)
                stored.values.forEach { assets.setOwner(trailOwner(row.trail_id), it.id) }
                q.touchTrail(clock.now().toEpochMilliseconds(), row.trail_id)
                val dropped = collectUnreferenced(row.trail_id)
                q.selectStop(stopId).executeAsOne().toDomain() to dropped
            }
        }
    }

    override suspend fun deleteStop(stopId: String): AppResult<Unit> = dispatchers.db("delete stop") {
        val dropped = database.transactionWithResult {
            val row = q.selectStop(stopId).executeAsOneOrNull() ?: throw AppException(AppError.NotFound("Stop $stopId"))
            q.deleteStop(stopId)
            q.selectStops(row.trail_id).executeAsList().forEachIndexed { i, s -> if (s.position != i.toLong()) q.setStopPosition(i.toLong(), s.id) }
            q.touchTrail(clock.now().toEpochMilliseconds(), row.trail_id)
            collectUnreferenced(row.trail_id)
        }
        dropped.forEach { files.delete(it) }
    }

    override suspend fun moveStop(stopId: String, up: Boolean): AppResult<Unit> = dispatchers.db("reorder stops") {
        database.transaction {
            val row = q.selectStop(stopId).executeAsOneOrNull() ?: throw AppException(AppError.NotFound("Stop $stopId"))
            val stops = q.selectStops(row.trail_id).executeAsList()
            val i = stops.indexOfFirst { it.id == stopId }
            val j = if (up) i - 1 else i + 1
            if (j !in stops.indices) return@transaction
            val order = stops.toMutableList().also { val t = it[i]; it[i] = it[j]; it[j] = t }
            order.forEachIndexed { k, s -> q.setStopPosition(k.toLong(), s.id) }
            q.touchTrail(clock.now().toEpochMilliseconds(), row.trail_id)
        }
    }

    // ───────────── play

    override suspend fun startRun(trailId: String): AppResult<TrailRun> = dispatchers.db("start trail") {
        database.transactionWithResult {
            q.selectTrail(trailId).executeAsOneOrNull() ?: throw AppException(AppError.NotFound("Trail $trailId"))
            if (q.selectStops(trailId).executeAsList().isEmpty()) throw AppException(AppError.Validation("Add at least one stop first"))
            val now = clock.now().toEpochMilliseconds()
            q.selectRuns(trailId).executeAsList().filter { it.finished_at == null && it.abandoned_at == null }.forEach { q.abandonRun(now, it.id) }
            val id = ids.newId()
            q.insertRun(id, trailId, now)
            log.i { "Started run $id of trail $trailId" }
            q.selectRun(id).executeAsOne().toDomain()
        }
    }

    override suspend fun abandonRun(runId: String): AppResult<Unit> = dispatchers.db("stop trail") {
        q.abandonRun(clock.now().toEpochMilliseconds(), runId)
    }

    override suspend fun deleteRun(runId: String): AppResult<Unit> = dispatchers.db("delete run") { q.deleteRun(runId) }

    private fun activeRun(runId: String): Trail_run {
        val run = q.selectRun(runId).executeAsOneOrNull() ?: throw AppException(AppError.NotFound("Run $runId"))
        if (run.finished_at != null || run.abandoned_at != null) throw AppException(AppError.Validation("This run has ended. Start the trail again to replay it."))
        return run
    }

    private fun stopOfRun(run: Trail_run, stopId: String): Trail_stop {
        val stop = q.selectStop(stopId).executeAsOneOrNull() ?: throw AppException(AppError.NotFound("Stop $stopId"))
        if (stop.trail_id != run.trail_id) throw AppException(AppError.Validation("That stop is not part of this trail"))
        return stop
    }

    private fun upsert(runId: String, stopId: String, change: (Trail_checkin?) -> Trail_checkin) {
        val old = q.selectCheckin(runId, stopId).executeAsOneOrNull()
        val c = change(old)
        if (old == null) q.insertCheckin(c.run_id, c.stop_id, c.arrived_at, c.completed_at, c.method, c.distance_m, c.hints_used, c.attempts)
        else q.updateCheckin(c.arrived_at, c.completed_at, c.method, c.distance_m, c.hints_used, c.attempts, runId, stopId)
    }

    private fun blank(runId: String, stopId: String) = Trail_checkin(runId, stopId, null, null, "", null, 0, 0)

    override suspend fun arrive(runId: String, stopId: String, method: CheckinMethod, distanceM: Double?): AppResult<TrailCheckin> = dispatchers.db("check in") {
        database.transactionWithResult {
            val run = activeRun(runId)
            stopOfRun(run, stopId)
            val now = clock.now().toEpochMilliseconds()
            upsert(runId, stopId) { old ->
                val c = old ?: blank(runId, stopId)
                if (c.arrived_at != null) c else c.copy(arrived_at = now, method = method.key, distance_m = distanceM)
            }
            q.selectCheckin(runId, stopId).executeAsOne().toDomain()
        }
    }

    override suspend fun complete(runId: String, stopId: String, method: CheckinMethod, distanceM: Double?): AppResult<Boolean> = dispatchers.db("mark found") {
        database.transactionWithResult {
            val run = activeRun(runId)
            stopOfRun(run, stopId)
            val now = clock.now().toEpochMilliseconds()
            upsert(runId, stopId) { old ->
                val c = old ?: blank(runId, stopId)
                if (c.completed_at != null) c
                else c.copy(arrived_at = c.arrived_at ?: now, completed_at = now, method = method.key, distance_m = distanceM ?: c.distance_m)
            }
            val stops = q.selectStops(run.trail_id).executeAsList().map { it.id }.toSet()
            val done = q.selectCheckins(runId).executeAsList().filter { it.completed_at != null }.map { it.stop_id }.toSet()
            val finished = done.containsAll(stops)
            if (finished) {
                q.finishRun(now, runId)
                log.i { "Run $runId finished" }
            }
            finished
        }
    }

    override suspend fun recordAttempt(runId: String, stopId: String): AppResult<Unit> = dispatchers.db("record answer") {
        database.transaction {
            stopOfRun(activeRun(runId), stopId)
            upsert(runId, stopId) { (it ?: blank(runId, stopId)).let { c -> c.copy(attempts = c.attempts + 1) } }
        }
    }

    override suspend fun useHint(runId: String, stopId: String): AppResult<Unit> = dispatchers.db("use hint") {
        database.transaction {
            stopOfRun(activeRun(runId), stopId)
            val first = (q.selectCheckin(runId, stopId).executeAsOneOrNull()?.hints_used ?: 0L) == 0L
            upsert(runId, stopId) { (it ?: blank(runId, stopId)).let { c -> c.copy(hints_used = c.hints_used + 1) } }
            if (first) q.addRunHint(runId)
        }
    }
}
