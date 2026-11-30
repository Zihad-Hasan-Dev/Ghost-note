package com.ghostnotes.shared.domain.trails

import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.repository.DraftMedia
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.time.Instant

/*
 * Phase 8: Ghost trails and personal treasure hunts.
 *
 * A trail is an ordered journey through real places; a treasure hunt is a trail whose next clue appears only
 * when the previous stop has been found, whose locations stay secret (only "warmer / colder"), and which ends
 * with a reward. Both are the same model with different settings, so a trail can be turned into a hunt.
 * Stops are geographic (GPS), never AR anchors; a stop that points at a ghost can also be found in AR.
 * The @SerialName values are the stored format. Never rename them.
 */

enum class TrailKind(val key: String) {
    TRAIL("trail"),
    TREASURE_HUNT("hunt");

    companion object {
        fun fromKey(key: String) = entries.firstOrNull { it.key == key } ?: TRAIL
    }
}

/** The pattern of a generated cover. */
@Serializable
enum class CoverMotif { CONTOURS, CONSTELLATION, COMPASS, WAVES }

/** A trail's cover artwork: generated from a seed, a picture, or a ghost's own look. */
@Serializable
sealed interface TrailCover {
    @Serializable
    @SerialName("generated")
    data class Generated(val seed: Int = 7, val palette: Int = 0, val motif: CoverMotif = CoverMotif.CONTOURS) : TrailCover

    /** A picture from the camera or the photo library, stored as media owned by the trail. */
    @Serializable
    @SerialName("image")
    data class Image(val assetId: String) : TrailCover

    /** Uses a ghost as the cover (it is drawn like a library thumbnail). */
    @Serializable
    @SerialName("ghost")
    data class Ghost(val objectId: String) : TrailCover
}

/** What the player receives at the end. */
@Serializable
data class TrailReward(
    val title: String = "",
    val message: String = "",
    /** A ghost revealed as the prize (for example a time capsule or a photo). */
    val objectId: String? = null,
) {
    val isEmpty: Boolean get() = title.isBlank() && message.isBlank() && objectId == null
}

@Serializable
data class TrailSettings(
    /** Stops must be found in order. Off: any visible stop can be found next. */
    val ordered: Boolean = true,
    /** Stop locations are shown (schematic map, "Guide me", distance and direction). Hunts keep them secret. */
    val revealLocations: Boolean = true,
    /** A compass arrow points at the current stop even when its location is secret. */
    val showDirection: Boolean = true,
    /** "I'm here" without GPS confirmation (useful indoors). Hunts unlock by location only, unless allowed. */
    val allowManualCheckIn: Boolean = true,
    /** A stop's clue is hidden until the stop before it has been found. */
    val hideUpcomingClues: Boolean = false,
    val reward: TrailReward? = null,
) {
    companion object {
        fun defaultsFor(kind: TrailKind) = when (kind) {
            TrailKind.TRAIL -> TrailSettings()
            TrailKind.TREASURE_HUNT -> TrailSettings(
                ordered = true, revealLocations = false, showDirection = false, allowManualCheckIn = false, hideUpcomingClues = true,
                reward = TrailReward(title = "You found the treasure"),
            )
        }
    }
}

/** A visual hint: words, a picture, and/or a ghost to look at. Optionally available only after some minutes. */
@Serializable
data class StopHint(
    val text: String = "",
    val imageAssetId: String? = null,
    val hintObjectId: String? = null,
    val availableAfterMinutes: Int = 0,
) {
    val isEmpty: Boolean get() = text.isBlank() && imageAssetId == null && hintObjectId == null
}

/** Something to do at a stop before it counts as found. */
@Serializable
sealed interface StopChallenge {
    /**
     * A question. The accepted answers are stored only as salted SHA-256 hashes of their normalised form, so
     * reading the database (or playing your own hunt months later) does not give the answer away.
     */
    @Serializable
    @SerialName("riddle")
    data class Riddle(val question: String, val salt: String, val answerHashes: List<String>, val answerHint: String = "") : StopChallenge

    /** A task the player confirms ("Count the windows, then tap Done"). */
    @Serializable
    @SerialName("task")
    data class Task(val instruction: String) : StopChallenge

    /** Find the stop's ghost in the AR camera (needs the ghost placed in AR). */
    @Serializable
    @SerialName("find_ar")
    data class FindInAr(val note: String = "") : StopChallenge
}

/** Everything about a stop except where it is. */
@Serializable
data class StopDetails(
    val clue: String = "",
    val instructions: String = "",
    val hint: StopHint? = null,
    val challenge: StopChallenge? = null,
    /** Shown when the stop is found. */
    val foundMessage: String = "",
)

data class GhostTrail(
    val id: String,
    val kind: TrailKind,
    val title: String,
    val description: String,
    val cover: TrailCover,
    val settings: TrailSettings,
    val createdAt: Instant,
    val updatedAt: Instant,
) {
    companion object {
        const val TITLE_MAX = 100
        const val DESCRIPTION_MAX = 2_000
        const val MAX_STOPS = 60
    }
}

data class TrailStop(
    val id: String,
    val trailId: String,
    val position: Int,
    val title: String,
    /** The ghost at this stop (its GPS position is the stop's position while it has one). */
    val objectId: String?,
    /** The saved place at this stop. */
    val placeId: String?,
    /** The position saved with the stop (a dropped point, or a snapshot of the ghost's / place's position). */
    val coordinate: GeoCoordinate?,
    val radiusM: Double,
    val details: StopDetails,
) {
    companion object {
        const val TITLE_MAX = 80
        const val TEXT_MAX = 1_000
        const val MIN_RADIUS_M = 5.0
        const val MAX_RADIUS_M = 300.0
        const val DEFAULT_RADIUS_M = 20.0
    }
}

data class TrailBundle(val trail: GhostTrail, val stops: List<TrailStop>)

data class TrailRun(
    val id: String,
    val trailId: String,
    val startedAt: Instant,
    val finishedAt: Instant?,
    val abandonedAt: Instant?,
    val hintsUsed: Int,
) {
    val isActive: Boolean get() = finishedAt == null && abandonedAt == null
    val durationMs: Long? get() = finishedAt?.let { (it - startedAt).inWholeMilliseconds }
}

enum class CheckinMethod(val key: String) {
    GPS("gps"), AR("ar"), MANUAL("manual"), ANSWER("answer"), TASK("task");

    companion object {
        fun fromKey(key: String) = entries.firstOrNull { it.key == key } ?: MANUAL
    }
}

/** A stop reached in a run. [arrivedAt] = the location unlocked it; [completedAt] = it counts as found. */
data class TrailCheckin(
    val runId: String,
    val stopId: String,
    val arrivedAt: Instant?,
    val completedAt: Instant?,
    val method: CheckinMethod,
    val distanceM: Double?,
    val hintsUsed: Int,
    val attempts: Int,
)

data class TrailInput(
    val kind: TrailKind,
    val title: String,
    val description: String = "",
    val cover: TrailCover = TrailCover.Generated(),
    val settings: TrailSettings = TrailSettings.defaultsFor(kind),
)

data class StopInput(
    val title: String,
    val objectId: String? = null,
    val placeId: String? = null,
    val coordinate: GeoCoordinate? = null,
    val radiusM: Double = TrailStop.DEFAULT_RADIUS_M,
    val details: StopDetails = StopDetails(),
)

interface TrailRepository {
    fun observeTrails(): Flow<List<GhostTrail>>
    fun observeAllStops(): Flow<List<TrailStop>>
    fun observeAllRuns(): Flow<List<TrailRun>>
    fun observeAllCheckins(): Flow<List<TrailCheckin>>
    fun observeBundle(id: String): Flow<TrailBundle?>

    suspend fun bundle(id: String): AppResult<TrailBundle>
    suspend fun runs(trailId: String): List<TrailRun>
    suspend fun checkins(runId: String): List<TrailCheckin>

    /** [media] supplies new files referred to as "new:…" in the cover; they become owned by the trail. */
    suspend fun create(input: TrailInput, media: List<DraftMedia> = emptyList()): AppResult<GhostTrail>
    suspend fun update(id: String, input: TrailInput, media: List<DraftMedia> = emptyList()): AppResult<GhostTrail>
    /** Deletes the trail, its stops, runs and owned files. Ghosts and places are not touched. */
    suspend fun delete(id: String): AppResult<Unit>
    /** Copies the trail and its stops (and their files); play history is not copied. */
    suspend fun duplicate(id: String): AppResult<GhostTrail>

    suspend fun addStop(trailId: String, input: StopInput, media: List<DraftMedia> = emptyList()): AppResult<TrailStop>
    suspend fun updateStop(stopId: String, input: StopInput, media: List<DraftMedia> = emptyList()): AppResult<TrailStop>
    suspend fun deleteStop(stopId: String): AppResult<Unit>
    suspend fun moveStop(stopId: String, up: Boolean): AppResult<Unit>

    /** Starts a new run (a replay). Any other unfinished run of the same trail is abandoned. */
    suspend fun startRun(trailId: String): AppResult<TrailRun>
    suspend fun abandonRun(runId: String): AppResult<Unit>
    suspend fun deleteRun(runId: String): AppResult<Unit>
    /** Records arrival at a stop (idempotent: a later arrival keeps the first one). */
    suspend fun arrive(runId: String, stopId: String, method: CheckinMethod, distanceM: Double?): AppResult<TrailCheckin>
    /** Marks a stop found; finishes the run when it was the last one. Returns true when the run is now finished. */
    suspend fun complete(runId: String, stopId: String, method: CheckinMethod, distanceM: Double?): AppResult<Boolean>
    suspend fun recordAttempt(runId: String, stopId: String): AppResult<Unit>
    suspend fun useHint(runId: String, stopId: String): AppResult<Unit>
}
