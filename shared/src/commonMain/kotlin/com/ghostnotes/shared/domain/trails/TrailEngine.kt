package com.ghostnotes.shared.domain.trails

import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.domain.spatial.GeoFix
import com.ghostnotes.shared.domain.spatial.GeoMath
import com.ghostnotes.shared.platform.Hashing
import kotlin.math.min

/** Where a stop stands in the current run. */
enum class StopState {
    /** Not reachable yet (an ordered trail's later stop). */
    LOCKED,
    /** Can be found now (the current stop of an ordered trail, or any unfound stop of a free-order trail). */
    OPEN,
    /** The player is (or was) at the spot; its challenge is still to be done. */
    ARRIVED,
    FOUND,
}

/** "Warmer / colder" for secret locations. */
enum class Warmth { FREEZING, COLD, COOL, WARM, HOT, BURNING }

data class StopProgress(
    val stop: TrailStop,
    val index: Int,
    val state: StopState,
    /** The stop's position now: its ghost's or place's live position, else the saved one. Null = no position. */
    val coordinate: GeoCoordinate?,
    val distanceM: Double?,
    /** Within unlocking range of the current fix. */
    val inRange: Boolean,
    val clueVisible: Boolean,
    /** The location may be shown (map, guide, distance number). */
    val locationVisible: Boolean,
    val hintAvailableInMs: Long?,
    val hintUsed: Boolean,
    val attempts: Int,
    val checkin: TrailCheckin?,
) {
    val isDone: Boolean get() = state == StopState.FOUND
}

data class TrailProgress(
    val bundle: TrailBundle,
    val run: TrailRun?,
    val stops: List<StopProgress>,
    val found: Int,
    val complete: Boolean,
    /** The stop to look for next (ordered: the first unfound; free order: the nearest open one). */
    val current: StopProgress?,
    val elapsedMs: Long,
) {
    val total: Int get() = stops.size
    val fraction: Float get() = if (stops.isEmpty()) 0f else found.toFloat() / stops.size
}

data class TrailStats(
    val runs: Int,
    val completedRuns: Int,
    val bestTimeMs: Long?,
    val lastPlayedMs: Long?,
    val activeRun: TrailRun?,
    val bestHints: Int?,
)

/** A problem that stops a trail from being played as designed. */
data class PlayIssue(val stopId: String?, val message: String)

/**
 * The pure rules of trails and treasure hunts. Every screen (list, editor, play, map) asks this, so they never
 * disagree. Unlocking uses the same rule as visits to saved places: within the stop's radius plus half the GPS
 * error (at most 25 m extra). Fixes worse than [MAX_ACCURACY_M] never unlock anything.
 */
object TrailEngine {
    const val MAX_ACCURACY_M = 100.0
    const val MAX_ERROR_BONUS_M = 25.0

    fun reachM(stop: TrailStop, fix: GeoFix): Double = stop.radiusM + min(fix.horizontalAccuracyM * 0.5, MAX_ERROR_BONUS_M)

    /** Whether [fix] puts the player at [stop] (at [coordinate]). */
    fun isAt(stop: TrailStop, coordinate: GeoCoordinate?, fix: GeoFix?): Boolean {
        if (coordinate == null || fix == null || fix.horizontalAccuracyM > MAX_ACCURACY_M) return false
        return GeoMath.distanceMeters(coordinate, fix.coordinate) <= reachM(stop, fix)
    }

    fun progress(
        bundle: TrailBundle,
        run: TrailRun?,
        checkins: List<TrailCheckin>,
        fix: GeoFix?,
        nowMs: Long,
        /** The live position of a stop (ghost or place); null falls back to the saved coordinate. */
        livePosition: (TrailStop) -> GeoCoordinate? = { null },
    ): TrailProgress {
        val settings = bundle.trail.settings
        val byStop = checkins.filter { run != null && it.runId == run.id }.associateBy { it.stopId }
        val stops = bundle.stops.sortedBy { it.position }
        val firstUnfound = stops.indexOfFirst { byStop[it.id]?.completedAt == null }
        val out = stops.mapIndexed { i, stop ->
            val c = byStop[stop.id]
            val coordinate = livePosition(stop) ?: stop.coordinate
            val distance = if (coordinate != null && fix != null) GeoMath.distanceMeters(coordinate, fix.coordinate) else null
            val state = when {
                c?.completedAt != null -> StopState.FOUND
                c?.arrivedAt != null -> StopState.ARRIVED
                run == null || !run.isActive -> if (run == null && (!settings.ordered || i == 0)) StopState.OPEN else if (run == null) StopState.LOCKED else StopState.LOCKED
                !settings.ordered -> StopState.OPEN
                i == firstUnfound -> StopState.OPEN
                else -> StopState.LOCKED
            }
            val previousFound = i == 0 || byStop[stops[i - 1].id]?.completedAt != null
            val clueVisible = when {
                state == StopState.FOUND || state == StopState.ARRIVED -> true
                !settings.hideUpcomingClues -> true
                settings.ordered -> previousFound && run != null
                else -> run != null
            }
            val locationVisible = settings.revealLocations || state == StopState.FOUND
            val hint = stop.details.hint
            val hintIn = if (hint == null || hint.isEmpty || run == null) null
            else {
                val openedAt = openedAtMs(stops, i, byStop, run, settings.ordered)
                (openedAt + hint.availableAfterMinutes * 60_000L - nowMs).coerceAtLeast(0)
            }
            StopProgress(
                stop = stop, index = i, state = state, coordinate = coordinate, distanceM = distance,
                inRange = isAt(stop, coordinate, fix),
                clueVisible = clueVisible, locationVisible = locationVisible,
                hintAvailableInMs = hintIn, hintUsed = (c?.hintsUsed ?: 0) > 0, attempts = c?.attempts ?: 0, checkin = c,
            )
        }
        val found = out.count { it.isDone }
        val complete = out.isNotEmpty() && found == out.size
        val current = when {
            complete -> null
            settings.ordered -> out.firstOrNull { !it.isDone }
            else -> out.filter { !it.isDone && it.state != StopState.LOCKED }
                .sortedWith(compareBy<StopProgress> { if (it.state == StopState.ARRIVED) 0 else 1 }.thenBy { it.distanceM ?: Double.MAX_VALUE })
                .firstOrNull()
        }
        val elapsed = when {
            run == null -> 0L
            run.finishedAt != null -> (run.finishedAt - run.startedAt).inWholeMilliseconds
            run.abandonedAt != null -> (run.abandonedAt - run.startedAt).inWholeMilliseconds
            else -> (nowMs - run.startedAt.toEpochMilliseconds()).coerceAtLeast(0)
        }
        return TrailProgress(bundle, run, out, found, complete, current, elapsed)
    }

    /** When stop [i] became the one to look for: the run's start, or when the previous stop was found. */
    private fun openedAtMs(stops: List<TrailStop>, i: Int, byStop: Map<String, TrailCheckin>, run: TrailRun, ordered: Boolean): Long {
        if (!ordered || i == 0) return run.startedAt.toEpochMilliseconds()
        return byStop[stops[i - 1].id]?.completedAt?.toEpochMilliseconds() ?: run.startedAt.toEpochMilliseconds()
    }

    /** Whether [stop] may be checked in now (arrival). */
    fun canArrive(p: StopProgress): Boolean = p.state == StopState.OPEN

    /** A stop with no challenge is found the moment the player arrives. */
    fun completesOnArrival(stop: TrailStop): Boolean = stop.details.challenge == null

    /**
     * Warmer / colder. With a previous distance it says whether the player got closer; the band itself
     * comes from the distance and the unlocking reach.
     */
    fun warmth(distanceM: Double, reachM: Double): Warmth = when {
        distanceM <= reachM * 1.5 -> Warmth.BURNING
        distanceM <= 50 -> Warmth.HOT
        distanceM <= 150 -> Warmth.WARM
        distanceM <= 400 -> Warmth.COOL
        distanceM <= 1_200 -> Warmth.COLD
        else -> Warmth.FREEZING
    }

    /** -1 colder, 0 about the same, 1 warmer, compared with the previous fix's distance (GPS jitter ignored). */
    fun trend(previousM: Double?, nowM: Double, accuracyM: Double): Int {
        if (previousM == null) return 0
        val jitter = maxOf(3.0, accuracyM * 0.3)
        return when {
            nowM < previousM - jitter -> 1
            nowM > previousM + jitter -> -1
            else -> 0
        }
    }

    fun stats(trailId: String, runs: List<TrailRun>, checkins: List<TrailCheckin>): TrailStats {
        val mine = runs.filter { it.trailId == trailId }
        val done = mine.filter { it.finishedAt != null }
        return TrailStats(
            runs = mine.size,
            completedRuns = done.size,
            bestTimeMs = done.mapNotNull { it.durationMs }.minOrNull(),
            lastPlayedMs = mine.maxOfOrNull { r -> maxOf(r.startedAt.toEpochMilliseconds(), checkins.filter { it.runId == r.id }.maxOfOrNull { c -> (c.completedAt ?: c.arrivedAt)?.toEpochMilliseconds() ?: 0L } ?: 0L) },
            activeRun = mine.filter { it.isActive }.maxByOrNull { it.startedAt },
            bestHints = done.minOfOrNull { it.hintsUsed },
        )
    }

    /** What would stop the trail from working as designed. Empty = ready to play. */
    fun playIssues(bundle: TrailBundle, hasArPlacement: (String) -> Boolean = { true }): List<PlayIssue> {
        val out = mutableListOf<PlayIssue>()
        if (bundle.stops.isEmpty()) out += PlayIssue(null, "Add at least one stop")
        val s = bundle.trail.settings
        bundle.stops.sortedBy { it.position }.forEachIndexed { i, stop ->
            val n = "Stop ${i + 1} (${stop.title.ifBlank { "untitled" }})"
            if (stop.coordinate == null && !s.allowManualCheckIn) out += PlayIssue(stop.id, "$n has no location, so it can never be unlocked. Give it one, or allow \"I'm here\".")
            when (val c = stop.details.challenge) {
                is StopChallenge.Riddle -> if (c.answerHashes.isEmpty()) out += PlayIssue(stop.id, "$n: the riddle has no answer")
                is StopChallenge.FindInAr -> when {
                    stop.objectId == null -> out += PlayIssue(stop.id, "$n asks to find its ghost in AR, but no ghost is chosen")
                    !hasArPlacement(stop.objectId) -> out += PlayIssue(stop.id, "$n asks to find its ghost in AR, but that ghost is not placed in AR yet")
                }
                else -> Unit
            }
        }
        return out
    }

    fun validateTrail(input: TrailInput): String? = when {
        input.title.isBlank() -> "Give it a title"
        input.title.length > GhostTrail.TITLE_MAX -> "The title is longer than ${GhostTrail.TITLE_MAX} characters"
        input.description.length > GhostTrail.DESCRIPTION_MAX -> "The description is longer than ${GhostTrail.DESCRIPTION_MAX} characters"
        (input.settings.reward?.message?.length ?: 0) > TrailStop.TEXT_MAX -> "The reward message is too long"
        else -> null
    }

    fun validateStop(input: StopInput): String? {
        val d = input.details
        return when {
            input.title.isBlank() -> "Give the stop a name"
            input.title.length > TrailStop.TITLE_MAX -> "The stop name is longer than ${TrailStop.TITLE_MAX} characters"
            input.radiusM.isNaN() || input.radiusM < TrailStop.MIN_RADIUS_M || input.radiusM > TrailStop.MAX_RADIUS_M ->
                "The unlocking radius must be ${TrailStop.MIN_RADIUS_M.toInt()}–${TrailStop.MAX_RADIUS_M.toInt()} m"
            listOf(d.clue, d.instructions, d.foundMessage, d.hint?.text.orEmpty()).any { it.length > TrailStop.TEXT_MAX } -> "A text is longer than ${TrailStop.TEXT_MAX} characters"
            d.challenge is StopChallenge.Riddle && d.challenge.question.isBlank() -> "Write the riddle's question"
            d.challenge is StopChallenge.Riddle && d.challenge.answerHashes.isEmpty() -> "Give the riddle at least one answer"
            d.challenge is StopChallenge.Task && d.challenge.instruction.isBlank() -> "Describe the task"
            (d.hint?.availableAfterMinutes ?: 0) !in 0..240 -> "Hints can wait at most 4 hours"
            else -> null
        }
    }
}

/** Riddle answers: normalised, salted, hashed. */
object TrailAnswers {
    /** Lower case, accents of common Latin letters removed, punctuation dropped, spaces collapsed. */
    fun normalize(answer: String): String {
        val folded = buildString {
            for (ch in answer.trim().lowercase()) {
                append(
                    when (ch) {
                        'à', 'á', 'â', 'ã', 'ä', 'å' -> 'a'
                        'è', 'é', 'ê', 'ë' -> 'e'
                        'ì', 'í', 'î', 'ï' -> 'i'
                        'ò', 'ó', 'ô', 'õ', 'ö' -> 'o'
                        'ù', 'ú', 'û', 'ü' -> 'u'
                        'ç' -> 'c'
                        'ñ' -> 'n'
                        else -> ch
                    },
                )
            }
        }
        return folded.map { if (it.isLetterOrDigit()) it else ' ' }.joinToString("").split(' ').filter { it.isNotEmpty() }.joinToString(" ")
    }

    fun hash(salt: String, answer: String): String = Hashing.sha256Hex("$salt:${normalize(answer)}".encodeToByteArray())

    fun riddle(question: String, answers: List<String>, salt: String, answerHint: String = ""): StopChallenge.Riddle =
        StopChallenge.Riddle(question.trim(), salt, answers.map { normalize(it) }.filter { it.isNotEmpty() }.distinct().map { hash(salt, it) }, answerHint.trim())

    fun check(riddle: StopChallenge.Riddle, answer: String): Boolean = normalize(answer).isNotEmpty() && hash(riddle.salt, answer) in riddle.answerHashes
}
