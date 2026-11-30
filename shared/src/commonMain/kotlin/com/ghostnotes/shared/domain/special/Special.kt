package com.ghostnotes.shared.domain.special

import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.model.GhostContent
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.GhostObject
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.time.Instant

/*
 * PHASE 7: time, visibility and special experiences. Everything here is stored on the device only and
 * evaluated with the device clock and time zone. The @SerialName values are the stored format.
 */

/** How a ghost is shown in the world (Map and AR). The Library always lists it, with the reason. */
@Serializable
enum class VisibilityMode {
    /** Always (subject to the conditions). The default. */
    @SerialName("permanent") PERMANENT,
    /** Until [VisibilityPolicy.untilMs], then it disappears from the world. */
    @SerialName("temporary") TEMPORARY,
    /** Between [VisibilityPolicy.fromMs] and [VisibilityPolicy.untilMs] (no end when null). */
    @SerialName("scheduled") SCHEDULED,
    /** Shown only while the user's own switch ([VisibilityPolicy.manualOn]) is on. */
    @SerialName("manual") MANUAL,
    /** Never shown in the world; listed only in Library → Hidden. */
    @SerialName("hidden") HIDDEN,
}

/**
 * A calendar date or range, as ISO local dates ("2026-12-24"). [yearly] repeats it every year (month and
 * day only; 29 February counts as 28 February in other years). A yearly range may wrap the new year.
 */
@Serializable
data class DateCondition(val start: String, val end: String? = null, val yearly: Boolean = false)

/**
 * A daily time window in minutes after local midnight, start inclusive, end exclusive. An end before the
 * start runs overnight (22:00–02:00); the part after midnight belongs to the evening's date and weekday.
 */
@Serializable
data class TimeWindow(val startMinute: Int, val endMinute: Int) {
    val overnight: Boolean get() = endMinute <= startMinute
}

/** Extra conditions, all of which must hold. Empty lists / nulls mean "no condition". */
@Serializable
data class VisibilityConditions(
    /** Date-based: visible on any of these dates or ranges. */
    val dates: List<DateCondition> = emptyList(),
    /** Time-based: visible during this time of day. */
    val timeWindow: TimeWindow? = null,
    /** Day-of-week: ISO numbers 1 = Monday … 7 = Sunday. */
    val daysOfWeek: Set<Int> = emptySet(),
    /** Distance-based: visible only within this many metres of you. */
    val maxDistanceM: Int? = null,
) {
    val isEmpty: Boolean get() = dates.isEmpty() && timeWindow == null && daysOfWeek.isEmpty() && maxDistanceM == null
    val hasTimeConditions: Boolean get() = dates.isNotEmpty() || timeWindow != null || daysOfWeek.isNotEmpty()

    companion object {
        val DISTANCE_OPTIONS = listOf(10, 25, 50, 100, 250, 1_000)
        const val MAX_DATES = 20
    }
}

@Serializable
data class VisibilityPolicy(
    val mode: VisibilityMode = VisibilityMode.PERMANENT,
    val fromMs: Long? = null,
    val untilMs: Long? = null,
    val manualOn: Boolean = true,
    val conditions: VisibilityConditions = VisibilityConditions(),
) {
    val isDefault: Boolean get() = mode == VisibilityMode.PERMANENT && conditions.isEmpty
}

/**
 * A time capsule. A draft ([sealedAtMs] null) is a normal ghost the user may still edit. Once sealed it
 * cannot be opened, edited, duplicated or exported until [unlockAtMs]; then the user opens it. With
 * [expiresAtMs] it is gone (concealed for good, out of the world) from that moment, opened or not.
 */
@Serializable
data class TimeCapsule(
    val unlockAtMs: Long,
    val sealedAtMs: Long? = null,
    val openedAtMs: Long? = null,
    val expiresAtMs: Long? = null,
    /** Show a notification when it can be opened (and a day before it expires). */
    val notify: Boolean = true,
    /** A line shown on the sealed capsule ("For the day you finish the thesis"). */
    val message: String = "",
) {
    companion object { const val MESSAGE_MAX = 140 }
}

enum class CapsuleState { DRAFT, SEALED, READY, OPENED, EXPIRED }

/** A secret ghost is veiled everywhere until revealed on its page. */
@Serializable
data class SecretSettings(
    /** Also show "Secret ghost" instead of its title in lists, on the Map and in AR. */
    val hideTitle: Boolean = false,
)

/** Everything Phase 7 adds to one ghost. Stored as JSON in `ghost_object.special_json`. */
@Serializable
data class GhostSpecial(
    val visibility: VisibilityPolicy = VisibilityPolicy(),
    val capsule: TimeCapsule? = null,
    val secret: SecretSettings? = null,
) {
    val isDefault: Boolean get() = visibility.isDefault && capsule == null && secret == null
}

/** Why a ghost's look is covered instead of shown. */
enum class Concealment {
    NONE,
    /** A sealed time capsule (not yet openable). */
    SEALED_CAPSULE,
    /** A capsule whose time has come but which has not been opened yet. */
    READY_CAPSULE,
    /** A capsule that expired: its content is no longer available. */
    EXPIRED_CAPSULE,
    /** Password-protected and not unlocked in this session. */
    LOCKED,
    /** A secret ghost that has not been revealed. */
    SECRET,
}

object Concealments {
    /**
     * What covers [obj] right now. [unlocked]: its password protection is unlocked in this session.
     * [revealed]: the user is holding "reveal" on a secret ghost.
     */
    fun of(obj: GhostObject, nowMs: Long, unlocked: Boolean = false, revealed: Boolean = false): Concealment {
        obj.special.capsule?.let { c ->
            when (Capsules.state(c, nowMs)) {
                CapsuleState.EXPIRED -> return Concealment.EXPIRED_CAPSULE
                CapsuleState.SEALED -> return Concealment.SEALED_CAPSULE
                CapsuleState.READY -> return Concealment.READY_CAPSULE
                else -> Unit
            }
        }
        if (obj.content is GhostContent.Protected && !unlocked) return Concealment.LOCKED
        if (obj.special.secret != null && !revealed) return Concealment.SECRET
        return Concealment.NONE
    }

    /** The title lists, the Map and AR may show. */
    fun displayTitle(obj: GhostObject): String = if (obj.special.secret?.hideTitle == true) SECRET_TITLE else obj.title

    /** True when the ghost's description and content must not be searched or previewed. */
    fun hidesText(obj: GhostObject, nowMs: Long): Boolean =
        of(obj, nowMs) != Concealment.NONE || obj.special.secret != null

    const val SECRET_TITLE = "Secret ghost"
}

// ───────────────────────────── Memories ─────────────────────────────

enum class MomentKind(val storageKey: String) {
    /** A date that matters (an anniversary, a birthday); usually yearly. */
    SPECIAL_DATE("special_date"),
    /** A personal milestone on a date (first day at a job, a move). */
    MILESTONE("milestone"),
    /** A day you plan to visit the ghost's place (or a saved place). */
    PLANNED_VISIT("planned_visit"),
    /** A reminder at a date and time. */
    REMINDER("reminder"),
    /** Bring the ghost to mind when you are at a saved place (while the app is open). */
    PLACE("place");

    companion object {
        fun fromStorageKey(k: String): MomentKind = entries.firstOrNull { it.storageKey == k } ?: REMINDER
    }
}

/**
 * A memory attached to a ghost. Date-based kinds use [date] (ISO local date) and optionally [timeMinute]
 * (minutes after midnight; 09:00 when null). [atMs] is not used for date kinds: a date stays the same
 * calendar day when the time zone changes.
 */
data class GhostMoment(
    val id: String,
    val objectId: GhostId,
    val kind: MomentKind,
    val title: String,
    val note: String = "",
    val date: String,
    val timeMinute: Int? = null,
    val yearly: Boolean = false,
    val notify: Boolean = true,
    val placeId: String? = null,
    val doneAt: Instant? = null,
    val createdAt: Instant,
    val updatedAt: Instant,
) {
    companion object {
        const val TITLE_MAX = 100
        const val NOTE_MAX = 1_000
        const val DEFAULT_NOTIFY_MINUTE = 9 * 60
    }
}

/** What the user enters for a new or changed memory. */
data class MomentInput(
    val objectId: GhostId,
    val kind: MomentKind,
    val title: String,
    val note: String = "",
    val date: String,
    val timeMinute: Int? = null,
    val yearly: Boolean = false,
    val notify: Boolean = true,
    val placeId: String? = null,
)

/** A password lock on a collection (a PBKDF2 verifier, never the password). */
@Serializable
data class CollectionLock(val salt: String, val iterations: Int, val verifier: String, val hint: String = "")

// ───────────────────────────── Repositories ─────────────────────────────

interface SpecialRepository {
    /** Replaces the ghost's visibility policy. Validated; refused while it is a sealed or expired capsule. */
    suspend fun setVisibility(id: GhostId, policy: VisibilityPolicy): AppResult<Unit>
    /** Creates or changes a draft capsule (not sealed). */
    suspend fun setCapsuleDraft(id: GhostId, capsule: TimeCapsule): AppResult<Unit>
    /** Removes a draft or opened capsule. A sealed capsule cannot be removed (it can be moved to the trash). */
    suspend fun removeCapsule(id: GhostId): AppResult<Unit>
    /** Seals the draft capsule: from now on it cannot be opened or changed before its date. */
    suspend fun sealCapsule(id: GhostId): AppResult<TimeCapsule>
    /** Opens a capsule whose date has come. */
    suspend fun openCapsule(id: GhostId): AppResult<TimeCapsule>
    /** Makes the ghost secret (or not). */
    suspend fun setSecret(id: GhostId, secret: SecretSettings?): AppResult<Unit>
}

interface MomentRepository {
    fun observeAll(): Flow<List<GhostMoment>>
    fun observeForObject(id: GhostId): Flow<List<GhostMoment>>
    suspend fun get(id: String): GhostMoment?
    suspend fun create(input: MomentInput): AppResult<GhostMoment>
    suspend fun update(id: String, input: MomentInput): AppResult<GhostMoment>
    suspend fun setDone(id: String, done: Boolean): AppResult<Unit>
    suspend fun delete(id: String): AppResult<Unit>
}
