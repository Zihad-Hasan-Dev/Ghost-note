package com.ghostnotes.shared.domain.trails

import co.touchlab.kermit.Logger
import com.ghostnotes.shared.core.AppClock
import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.places.SavedLocationRepository
import com.ghostnotes.shared.domain.repository.PlacementRepository
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.domain.spatial.GeoFix
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

sealed interface TrailEvent {
    val trailId: String

    /** The location unlocked a stop that still has a challenge. */
    data class Arrived(override val trailId: String, val stopId: String, val stopTitle: String) : TrailEvent

    data class Found(override val trailId: String, val stopId: String, val stopTitle: String, val message: String, val found: Int, val total: Int, val method: CheckinMethod) : TrailEvent

    data class Completed(override val trailId: String, val runId: String, val title: String, val reward: TrailReward?, val durationMs: Long?) : TrailEvent

    data class WrongAnswer(override val trailId: String, val stopId: String, val attempts: Int) : TrailEvent
}

/**
 * Plays trails while the app is open. It sees the GPS fixes that location screens already receive (Explore, Map,
 * AR, Guide and the trail's own play screen, through the visit tracker), ghosts found in the AR camera, and the
 * player's answers. It starts no location updates of its own and runs nothing in the background.
 *
 * Every decision comes from [TrailEngine]; this class only turns them into check-ins and events.
 */
class TrailPlayService(
    private val trails: TrailRepository,
    private val placements: PlacementRepository,
    private val places: SavedLocationRepository,
    private val clock: AppClock = AppClock.System,
) {
    private val log = Logger.withTag("TrailPlay")
    private val mutex = Mutex()
    private val _events = MutableSharedFlow<TrailEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<TrailEvent> = _events.asSharedFlow()

    /** The ghosts' and places' current positions, for stops that follow them. */
    suspend fun livePositions(stops: List<TrailStop>): Map<String, GeoCoordinate> {
        val out = HashMap<String, GeoCoordinate>()
        if (stops.any { it.objectId != null }) {
            val byObject = placements.observeAll().first().groupBy { it.objectId.value }
            stops.forEach { s -> s.objectId?.let { id -> byObject[id]?.minByOrNull { it.createdAt }?.let { out[s.id] = it.geo.coordinate } } }
        }
        if (stops.any { it.placeId != null && it.id !in out }) {
            val byPlace = places.observeAll().first().associateBy { it.id }
            stops.forEach { s -> if (s.id !in out) s.placeId?.let { id -> byPlace[id]?.let { out[s.id] = it.coordinate } } }
        }
        return out
    }

    private suspend fun activeRuns(): List<TrailRun> = trails.observeAllRuns().first().filter { it.isActive }

    /** Never throws: a failed check-in must not disturb the screen that got the fix. */
    suspend fun onFix(fix: GeoFix) {
        if (fix.horizontalAccuracyM > TrailEngine.MAX_ACCURACY_M) return
        safely("location check-in") {
            mutex.withLock {
                for (run in activeRuns()) {
                    val bundle = (trails.bundle(run.trailId) as? AppResult.Ok)?.value ?: continue
                    val live = livePositions(bundle.stops)
                    val p = TrailEngine.progress(bundle, run, trails.checkins(run.id), fix, clock.now().toEpochMilliseconds()) { live[it.id] }
                    for (s in p.stops) {
                        if (!TrailEngine.canArrive(s) || !s.inRange) continue
                        arriveLocked(bundle, run, s, CheckinMethod.GPS, s.distanceM)
                        if (bundle.trail.settings.ordered) break
                    }
                }
            }
        }
    }

    /** A ghost was seen at its exact spot in the AR camera. Completes "find in AR" challenges and arrivals. */
    suspend fun onGhostFoundInAr(objectId: String) = safely("AR check-in") {
        mutex.withLock {
            for (run in activeRuns()) {
                val bundle = (trails.bundle(run.trailId) as? AppResult.Ok)?.value ?: continue
                val p = TrailEngine.progress(bundle, run, trails.checkins(run.id), null, clock.now().toEpochMilliseconds())
                val s = p.stops.firstOrNull { it.stop.objectId == objectId && (it.state == StopState.OPEN || it.state == StopState.ARRIVED) } ?: continue
                when (s.stop.details.challenge) {
                    null, is StopChallenge.FindInAr -> completeLocked(bundle, run, s.stop, CheckinMethod.AR, null)
                    else -> if (s.state == StopState.OPEN) arriveLocked(bundle, run, s, CheckinMethod.AR, null)
                }
            }
        }
    }

    /** "I'm here" without GPS confirmation, when the trail allows it. */
    suspend fun checkInManually(runId: String, stopId: String): AppResult<Unit> = guarded(runId, stopId) { bundle, run, s ->
        if (!bundle.trail.settings.allowManualCheckIn) return@guarded AppResult.Err(AppError.Validation("This hunt unlocks its stops by location only"))
        if (s.state != StopState.OPEN) return@guarded AppResult.Err(AppError.Validation("This stop is not the one to find now"))
        arriveLocked(bundle, run, s, CheckinMethod.MANUAL, s.distanceM)
        AppResult.Ok(Unit)
    }

    /** Checks a riddle answer at a stop the player has reached. */
    suspend fun answer(runId: String, stopId: String, text: String): AppResult<Boolean> = guarded(runId, stopId) { bundle, run, s ->
        val riddle = s.stop.details.challenge as? StopChallenge.Riddle ?: return@guarded AppResult.Err(AppError.Validation("This stop has no riddle"))
        if (s.state != StopState.ARRIVED) return@guarded AppResult.Err(AppError.Validation("Reach the stop first"))
        if (TrailAnswers.check(riddle, text)) {
            completeLocked(bundle, run, s.stop, CheckinMethod.ANSWER, s.checkin?.distanceM)
            AppResult.Ok(true)
        } else {
            trails.recordAttempt(runId, stopId)
            _events.tryEmit(TrailEvent.WrongAnswer(bundle.trail.id, stopId, s.attempts + 1))
            AppResult.Ok(false)
        }
    }

    /** Confirms a task, or "I found it" for a find-in-AR stop whose ghost cannot be seen (only where manual check-in is allowed). */
    suspend fun confirm(runId: String, stopId: String): AppResult<Unit> = guarded(runId, stopId) { bundle, run, s ->
        if (s.state != StopState.ARRIVED) return@guarded AppResult.Err(AppError.Validation("Reach the stop first"))
        when (s.stop.details.challenge) {
            is StopChallenge.Task -> completeLocked(bundle, run, s.stop, CheckinMethod.TASK, s.checkin?.distanceM)
            is StopChallenge.FindInAr -> {
                if (!bundle.trail.settings.allowManualCheckIn) return@guarded AppResult.Err(AppError.Validation("Find the ghost in the AR camera"))
                completeLocked(bundle, run, s.stop, CheckinMethod.MANUAL, s.checkin?.distanceM)
            }
            else -> return@guarded AppResult.Err(AppError.Validation("Answer the riddle"))
        }
        AppResult.Ok(Unit)
    }

    suspend fun useHint(runId: String, stopId: String): AppResult<Unit> = guarded(runId, stopId) { _, _, s ->
        val wait = s.hintAvailableInMs ?: return@guarded AppResult.Err(AppError.Validation("This stop has no hint"))
        if (wait > 0) return@guarded AppResult.Err(AppError.Validation("The hint is not available yet"))
        log.i { "Hint used at stop $stopId" }
        if (!s.hintUsed) trails.useHint(runId, stopId) else AppResult.Ok(Unit)
    }

    private suspend fun <T> guarded(runId: String, stopId: String, block: suspend (TrailBundle, TrailRun, StopProgress) -> AppResult<T>): AppResult<T> = mutex.withLock {
        val run = trails.observeAllRuns().first().firstOrNull { it.id == runId } ?: return AppResult.Err(AppError.NotFound("Run $runId"))
        if (!run.isActive) return AppResult.Err(AppError.Validation("This run has ended"))
        val bundle = when (val r = trails.bundle(run.trailId)) { is AppResult.Ok -> r.value; is AppResult.Err -> return r }
        val live = livePositions(bundle.stops)
        val p = TrailEngine.progress(bundle, run, trails.checkins(run.id), null, clock.now().toEpochMilliseconds()) { live[it.id] }
        val s = p.stops.firstOrNull { it.stop.id == stopId } ?: return AppResult.Err(AppError.NotFound("Stop $stopId"))
        block(bundle, run, s)
    }

    private suspend fun arriveLocked(bundle: TrailBundle, run: TrailRun, s: StopProgress, method: CheckinMethod, distance: Double?) {
        if (TrailEngine.completesOnArrival(s.stop)) {
            completeLocked(bundle, run, s.stop, method, distance)
        } else if (trails.arrive(run.id, s.stop.id, method, distance) is AppResult.Ok) {
            log.i { "Arrived at stop ${s.stop.id} (${method.key})" }
            _events.tryEmit(TrailEvent.Arrived(bundle.trail.id, s.stop.id, s.stop.title))
        }
    }

    private suspend fun completeLocked(bundle: TrailBundle, run: TrailRun, stop: TrailStop, method: CheckinMethod, distance: Double?) {
        val r = trails.complete(run.id, stop.id, method, distance)
        if (r !is AppResult.Ok) return
        val found = trails.checkins(run.id).count { it.completedAt != null }
        log.i { "Found stop ${stop.id} ($found/${bundle.stops.size}, ${method.key})" }
        _events.tryEmit(TrailEvent.Found(bundle.trail.id, stop.id, stop.title, stop.details.foundMessage, found, bundle.stops.size, method))
        if (r.value) {
            val finished = trails.runs(bundle.trail.id).firstOrNull { it.id == run.id }
            _events.tryEmit(TrailEvent.Completed(bundle.trail.id, run.id, bundle.trail.title, bundle.trail.settings.reward, finished?.durationMs))
        }
    }

    private suspend fun safely(what: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            log.w(e) { "Could not complete $what" }
        }
    }
}
