package com.ghostnotes.shared.domain.special

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.minus
import kotlinx.datetime.number
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** Why a ghost is not shown in the world right now. */
enum class VisibilityBlock {
    /** Visibility mode "Hidden". */
    HIDDEN,
    /** Mode "Manual" with the switch off. */
    MANUAL_OFF,
    /** Scheduled, and the start has not come yet. */
    NOT_STARTED,
    /** Temporary or scheduled, and the end has passed. */
    ENDED,
    /** Not one of the chosen dates. */
    WRONG_DATE,
    /** Outside the chosen time of day. */
    WRONG_TIME,
    /** Not one of the chosen weekdays. */
    WRONG_DAY,
    /** Farther than the chosen distance. */
    TOO_FAR,
    /** A distance condition, and your position is not known. */
    DISTANCE_UNKNOWN,
    /** The time capsule expired. */
    CAPSULE_EXPIRED,
}

data class VisibilityVerdict(val blocks: List<VisibilityBlock>) {
    val visible: Boolean get() = blocks.isEmpty()
}

/** Small calendar helpers over kotlinx-datetime, in the user's time zone. */
object TimeMath {
    fun localDate(ms: Long, tz: TimeZone): LocalDate = Instant.fromEpochMilliseconds(ms).toLocalDateTime(tz).date
    fun localDateTime(ms: Long, tz: TimeZone): LocalDateTime = Instant.fromEpochMilliseconds(ms).toLocalDateTime(tz)
    fun minuteOfDay(t: LocalDateTime): Int = t.hour * 60 + t.minute

    /** The instant of [minute] after midnight on [date] (DST gaps move forward, as the platform does). */
    fun at(date: LocalDate, minute: Int, tz: TimeZone): Long =
        LocalDateTime(date, LocalTime((minute / 60).coerceIn(0, 23), (minute % 60).coerceIn(0, 59))).toInstant(tz).toEpochMilliseconds()

    fun startOfDay(date: LocalDate, tz: TimeZone): Long = date.atStartOfDayIn(tz).toEpochMilliseconds()

    fun parseDate(s: String?): LocalDate? = s?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

    /** [date]'s month and day in [year]; 29 February becomes 28 February in other years. */
    fun inYear(date: LocalDate, year: Int): LocalDate {
        val day = if (date.month.number == 2 && date.day == 29 && !isLeap(year)) 28 else date.day
        return LocalDate(year, date.month.number, day)
    }

    fun isLeap(y: Int) = (y % 4 == 0 && y % 100 != 0) || y % 400 == 0

    private fun md(d: LocalDate) = d.month.number * 100 + d.day

    /** Whether [date] satisfies [c]. */
    fun matches(c: DateCondition, date: LocalDate): Boolean {
        val start = parseDate(c.start) ?: return false
        val end = parseDate(c.end) ?: start
        if (!c.yearly) return date in start..end
        val s = md(inYear(start, date.year))
        val e = md(inYear(end, date.year))
        val d = md(date)
        return if (s <= e) d in s..e else d >= s || d <= e
    }
}

/**
 * Decides whether a ghost is shown in the world (Map and AR). Pure: the same inputs always give the same
 * answer, so the Library, the Map, AR and the detail page never disagree.
 *
 * The mode decides the base; every condition must also hold. Time conditions use the local date and time
 * in [TimeZone] at that instant. For an overnight time window, the hours after midnight count as the
 * evening's date and weekday ("Fridays 22:00–02:00" includes Saturday 01:00).
 */
object VisibilityEngine {
    /** The time-based reasons (everything except distance) at [nowMs]. */
    fun timeBlocks(special: GhostSpecial, nowMs: Long, tz: TimeZone): List<VisibilityBlock> {
        val out = ArrayList<VisibilityBlock>(2)
        special.capsule?.let { if (Capsules.state(it, nowMs) == CapsuleState.EXPIRED) out += VisibilityBlock.CAPSULE_EXPIRED }
        val p = special.visibility
        when (p.mode) {
            VisibilityMode.PERMANENT -> Unit
            VisibilityMode.HIDDEN -> out += VisibilityBlock.HIDDEN
            VisibilityMode.MANUAL -> if (!p.manualOn) out += VisibilityBlock.MANUAL_OFF
            VisibilityMode.TEMPORARY -> if (p.untilMs != null && nowMs >= p.untilMs) out += VisibilityBlock.ENDED
            VisibilityMode.SCHEDULED -> {
                if (p.fromMs != null && nowMs < p.fromMs) out += VisibilityBlock.NOT_STARTED
                else if (p.untilMs != null && nowMs >= p.untilMs) out += VisibilityBlock.ENDED
            }
        }
        val c = p.conditions
        if (c.hasTimeConditions) {
            val t = TimeMath.localDateTime(nowMs, tz)
            val minute = TimeMath.minuteOfDay(t)
            var day = t.date
            c.timeWindow?.let { w ->
                val inside = if (!w.overnight) minute >= w.startMinute && minute < w.endMinute else minute >= w.startMinute || minute < w.endMinute
                if (!inside) out += VisibilityBlock.WRONG_TIME
                if (w.overnight && minute < w.endMinute) day = day.minus(1, DateTimeUnit.DAY)
            }
            if (c.dates.isNotEmpty() && c.dates.none { TimeMath.matches(it, day) }) out += VisibilityBlock.WRONG_DATE
            if (c.daysOfWeek.isNotEmpty() && day.dayOfWeek.isoDayNumber !in c.daysOfWeek) out += VisibilityBlock.WRONG_DAY
        }
        return out
    }

    /**
     * The full verdict. [distanceM] is the GPS distance to the ghost (null when unknown) and
     * [uncertaintyM] the combined GPS error, which is given in the ghost's favour. A ghost locked in
     * the current AR session ([lockedHere]) is within any distance.
     */
    fun evaluate(
        special: GhostSpecial,
        nowMs: Long,
        tz: TimeZone,
        distanceM: Double? = null,
        uncertaintyM: Double = 0.0,
        lockedHere: Boolean = false,
    ): VisibilityVerdict {
        val blocks = timeBlocks(special, nowMs, tz).toMutableList()
        special.visibility.conditions.maxDistanceM?.let { max ->
            when {
                lockedHere -> Unit
                distanceM == null -> blocks += VisibilityBlock.DISTANCE_UNKNOWN
                distanceM - uncertaintyM > max -> blocks += VisibilityBlock.TOO_FAR
            }
        }
        return VisibilityVerdict(blocks)
    }

    /**
     * The next instant after [nowMs] at which the time-based answer changes (to visible or to hidden),
     * within [horizonDays], or null if it never does. Checks every boundary a rule can change at: the
     * schedule's ends, capsule expiry, each local midnight and each window edge.
     */
    fun nextChange(special: GhostSpecial, nowMs: Long, tz: TimeZone, horizonDays: Int = 400): Long? {
        val current = timeBlocks(special, nowMs, tz).isEmpty()
        val p = special.visibility
        val candidates = ArrayList<Long>()
        p.fromMs?.let { candidates += it }
        p.untilMs?.let { candidates += it }
        special.capsule?.expiresAtMs?.let { candidates += it }
        if (p.conditions.hasTimeConditions) {
            val today = TimeMath.localDate(nowMs, tz)
            val w = p.conditions.timeWindow
            for (i in 0..horizonDays) {
                val d = today.plus(i, DateTimeUnit.DAY)
                candidates += TimeMath.startOfDay(d, tz)
                if (w != null) {
                    candidates += TimeMath.at(d, w.startMinute, tz)
                    if (w.endMinute in 1..1439) candidates += TimeMath.at(d, w.endMinute, tz)
                }
            }
        }
        val limit = nowMs + horizonDays * 86_400_000L
        candidates.sort()
        for (c in candidates) {
            if (c <= nowMs) continue
            if (c > limit) break
            if (timeBlocks(special, c, tz).isEmpty() != current) return c
        }
        return null
    }

    /** Null if [p] can be saved, otherwise what is wrong with it. */
    fun validate(p: VisibilityPolicy, nowMs: Long): String? {
        when (p.mode) {
            VisibilityMode.TEMPORARY -> {
                val until = p.untilMs ?: return "Choose until when it is visible"
                if (until <= nowMs) return "The end has to be in the future"
            }
            VisibilityMode.SCHEDULED -> {
                if (p.fromMs == null) return "Choose when it appears"
                if (p.untilMs != null && p.untilMs <= p.fromMs) return "It has to disappear after it appears"
                if (p.untilMs != null && p.untilMs <= nowMs) return "That schedule has already ended"
            }
            else -> Unit
        }
        val c = p.conditions
        if (c.dates.size > VisibilityConditions.MAX_DATES) return "At most ${VisibilityConditions.MAX_DATES} dates"
        c.dates.forEach { d ->
            val s = TimeMath.parseDate(d.start) ?: return "A date is not valid"
            if (d.end != null) {
                val e = TimeMath.parseDate(d.end) ?: return "A date is not valid"
                if (!d.yearly && e < s) return "A date range ends before it starts"
            }
        }
        c.timeWindow?.let { w ->
            if (w.startMinute !in 0..1439 || w.endMinute !in 0..1440) return "The time of day is not valid"
            if (w.startMinute == w.endMinute) return "The time window has to be longer than zero"
        }
        if (c.daysOfWeek.any { it !in 1..7 }) return "A weekday is not valid"
        c.maxDistanceM?.let { if (it !in 5..50_000) return "The distance has to be between 5 m and 50 km" }
        return null
    }
}

/** Time capsule rules, shared by the repository (enforcement) and the UI (what to offer). */
object Capsules {
    /** The earliest a capsule may open, counted from sealing. */
    val MIN_SEAL: Duration = 1.minutes
    /** How long an opened capsule stays available at least before it may expire. */
    val MIN_OPEN_WINDOW: Duration = 1.hours

    fun state(c: TimeCapsule, nowMs: Long): CapsuleState = when {
        c.sealedAtMs == null -> CapsuleState.DRAFT
        c.expiresAtMs != null && nowMs >= c.expiresAtMs -> CapsuleState.EXPIRED
        nowMs < c.unlockAtMs -> CapsuleState.SEALED
        c.openedAtMs == null -> CapsuleState.READY
        else -> CapsuleState.OPENED
    }

    /** Null if the draft may be saved / sealed at [nowMs], otherwise why not. */
    fun validate(c: TimeCapsule, nowMs: Long): String? {
        if (c.message.length > TimeCapsule.MESSAGE_MAX) return "The message is longer than ${TimeCapsule.MESSAGE_MAX} characters"
        if (c.unlockAtMs < nowMs + MIN_SEAL.inWholeMilliseconds) return "The opening date has to be at least a minute from now"
        c.expiresAtMs?.let { if (it < c.unlockAtMs + MIN_OPEN_WINDOW.inWholeMilliseconds) return "It has to stay open at least an hour before it expires" }
        return null
    }

    /** True while the capsule's content must not be changed (sealed, waiting to be opened, or expired). */
    fun locksContent(c: TimeCapsule?, nowMs: Long): Boolean = c != null && state(c, nowMs).let {
        it == CapsuleState.SEALED || it == CapsuleState.READY || it == CapsuleState.EXPIRED
    }

    /** "3 d 4 h", "2 h 05 min", "4 min 10 s", "12 s". */
    fun countdown(remainingMs: Long): String {
        val s = (remainingMs / 1000).coerceAtLeast(0)
        val d = s / 86_400
        val h = (s % 86_400) / 3_600
        val m = (s % 3_600) / 60
        val sec = s % 60
        return when {
            d >= 365 -> "${d / 365} y ${d % 365} d"
            d > 0 -> "$d d $h h"
            h > 0 -> "$h h ${m.toString().padStart(2, '0')} min"
            m > 0 -> "$m min ${sec.toString().padStart(2, '0')} s"
            else -> "$sec s"
        }
    }
}
