package com.ghostnotes.shared.domain.special

import com.ghostnotes.shared.domain.model.GhostContent
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.GhostObject
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.number
import kotlinx.datetime.plus

/** When a memory happens. */
object MomentTime {
    /** The minute of the day it is shown / notified at. */
    fun minute(m: GhostMoment): Int = m.timeMinute ?: GhostMoment.DEFAULT_NOTIFY_MINUTE

    /**
     * The next time the memory happens at or after [fromMs], or null if it is over. Yearly memories
     * happen every year on their month and day; others once.
     */
    fun next(m: GhostMoment, fromMs: Long, tz: TimeZone): Long? {
        val date = TimeMath.parseDate(m.date) ?: return null
        if (m.kind == MomentKind.PLACE) return null
        if (!m.yearly) return TimeMath.at(date, minute(m), tz).takeIf { it >= fromMs }
        val year = TimeMath.localDate(fromMs, tz).year
        for (y in year..year + 1) {
            if (y < date.year) continue
            val at = TimeMath.at(TimeMath.inYear(date, y), minute(m), tz)
            if (at >= fromMs) return at
        }
        return TimeMath.at(TimeMath.inYear(date, maxOf(year + 2, date.year)), minute(m), tz)
    }

    /** The calendar date of the occurrence at [ms]. */
    fun dateOf(ms: Long, tz: TimeZone): LocalDate = TimeMath.localDate(ms, tz)

    /** Whether the memory falls on [day] (any year for yearly ones, from their first year on). */
    fun fallsOn(m: GhostMoment, day: LocalDate): Boolean {
        val date = TimeMath.parseDate(m.date) ?: return false
        if (m.kind == MomentKind.PLACE) return false
        return if (m.yearly) day.year >= date.year && TimeMath.inYear(date, day.year) == day else date == day
    }

    /** Null if the input can be saved, otherwise why not. */
    fun validate(i: MomentInput): String? {
        if (i.title.isBlank()) return "Give it a name"
        if (i.title.length > GhostMoment.TITLE_MAX) return "The name is longer than ${GhostMoment.TITLE_MAX} characters"
        if (i.note.length > GhostMoment.NOTE_MAX) return "The note is longer than ${GhostMoment.NOTE_MAX} characters"
        if (TimeMath.parseDate(i.date) == null) return "Choose a date"
        if (i.timeMinute != null && i.timeMinute !in 0..1439) return "The time is not valid"
        if (i.kind == MomentKind.PLACE && i.placeId == null) return "Choose a saved place"
        return null
    }
}

enum class MemoryItemKind { MOMENT, CAPSULE_OPENS, CAPSULE_READY, CAPSULE_EXPIRES, APPEARS, ON_THIS_DAY }

/** One line of the Memories timeline. */
data class MemoryItem(
    val key: String,
    val kind: MemoryItemKind,
    val objectId: GhostId,
    val title: String,
    val atMs: Long,
    val moment: GhostMoment? = null,
    /** For "on this day": how many years ago the ghost was made. */
    val yearsAgo: Int = 0,
)

data class MemoryTimeline(
    val today: List<MemoryItem> = emptyList(),
    val upcoming: List<MemoryItem> = emptyList(),
    val milestones: List<MemoryItem> = emptyList(),
    val places: List<MemoryItem> = emptyList(),
    val past: List<MemoryItem> = emptyList(),
) {
    val isEmpty: Boolean get() = today.isEmpty() && upcoming.isEmpty() && milestones.isEmpty() && places.isEmpty() && past.isEmpty()
}

object Memories {
    /**
     * Builds the timeline. [hidden] are ghosts the user cannot see right now (members of a locked
     * collection); they are left out. Trashed ghosts are left out too.
     */
    fun timeline(
        objects: List<GhostObject>,
        moments: List<GhostMoment>,
        nowMs: Long,
        tz: TimeZone,
        hidden: Set<GhostId> = emptySet(),
        horizonDays: Int = 120,
    ): MemoryTimeline {
        val live = objects.filter { !it.isTrashed && it.id !in hidden }.associateBy { it.id }
        val today = TimeMath.localDate(nowMs, tz)
        val startToday = TimeMath.startOfDay(today, tz)
        val endToday = TimeMath.startOfDay(today.plus(1, DateTimeUnit.DAY), tz)
        val horizon = nowMs + horizonDays * 86_400_000L
        val todayItems = ArrayList<MemoryItem>()
        val upcoming = ArrayList<MemoryItem>()
        val milestones = ArrayList<MemoryItem>()
        val placeItems = ArrayList<MemoryItem>()
        val past = ArrayList<MemoryItem>()

        for (m in moments) {
            val o = live[m.objectId] ?: continue
            val title = m.title
            if (m.kind == MomentKind.PLACE) {
                placeItems += MemoryItem("m:${m.id}", MemoryItemKind.MOMENT, o.id, title, m.createdAt.toEpochMilliseconds(), m)
                continue
            }
            val date = TimeMath.parseDate(m.date) ?: continue
            if (m.kind == MomentKind.MILESTONE) {
                milestones += MemoryItem("ms:${m.id}", MemoryItemKind.MOMENT, o.id, title, TimeMath.at(date, MomentTime.minute(m), tz), m)
            }
            if (m.doneAt != null) {
                past += MemoryItem("m:${m.id}", MemoryItemKind.MOMENT, o.id, title, m.doneAt.toEpochMilliseconds(), m)
                continue
            }
            if (MomentTime.fallsOn(m, today)) {
                todayItems += MemoryItem("m:${m.id}", MemoryItemKind.MOMENT, o.id, title, TimeMath.at(today, MomentTime.minute(m), tz), m)
                continue
            }
            val next = MomentTime.next(m, startToday, tz)
            when {
                next != null && next in endToday..horizon -> upcoming += MemoryItem("m:${m.id}", MemoryItemKind.MOMENT, o.id, title, next, m)
                next == null && m.kind != MomentKind.MILESTONE -> past += MemoryItem("m:${m.id}", MemoryItemKind.MOMENT, o.id, title, TimeMath.at(date, MomentTime.minute(m), tz), m)
                else -> Unit
            }
        }

        for (o in live.values) {
            val capsule = o.special.capsule
            if (capsule != null && capsule.sealedAtMs != null) {
                val title = Concealments.displayTitle(o)
                when (Capsules.state(capsule, nowMs)) {
                    CapsuleState.SEALED -> {
                        val item = MemoryItem("c:${o.id.value}", MemoryItemKind.CAPSULE_OPENS, o.id, title, capsule.unlockAtMs)
                        if (capsule.unlockAtMs < endToday) todayItems += item else if (capsule.unlockAtMs <= horizon) upcoming += item
                    }
                    CapsuleState.READY -> {
                        todayItems += MemoryItem("c:${o.id.value}", MemoryItemKind.CAPSULE_READY, o.id, title, capsule.unlockAtMs)
                        capsule.expiresAtMs?.let { upcoming += MemoryItem("x:${o.id.value}", MemoryItemKind.CAPSULE_EXPIRES, o.id, title, it) }
                    }
                    CapsuleState.OPENED -> {
                        capsule.openedAtMs?.let { past += MemoryItem("c:${o.id.value}", MemoryItemKind.CAPSULE_READY, o.id, title, it) }
                        capsule.expiresAtMs?.let { if (it <= horizon) upcoming += MemoryItem("x:${o.id.value}", MemoryItemKind.CAPSULE_EXPIRES, o.id, title, it) }
                    }
                    else -> Unit
                }
            }
            val p = o.special.visibility
            if (p.mode == VisibilityMode.SCHEDULED && p.fromMs != null && p.fromMs > nowMs && p.fromMs <= horizon) {
                upcoming += MemoryItem("a:${o.id.value}", MemoryItemKind.APPEARS, o.id, Concealments.displayTitle(o), p.fromMs)
            }
            // On this day: made on today's date in an earlier year. Sealed or locked ghosts still count; their content stays covered.
            val made = TimeMath.localDate(o.createdAt.toEpochMilliseconds(), tz)
            if (made.year < today.year && made.month.number == today.month.number && made.day == today.day && o.content !is GhostContent.Unsupported) {
                todayItems += MemoryItem("d:${o.id.value}", MemoryItemKind.ON_THIS_DAY, o.id, Concealments.displayTitle(o), o.createdAt.toEpochMilliseconds(), yearsAgo = today.year - made.year)
            }
        }

        return MemoryTimeline(
            today = todayItems.sortedBy { it.atMs },
            upcoming = upcoming.sortedBy { it.atMs },
            milestones = milestones.sortedBy { it.atMs },
            places = placeItems.sortedBy { it.title.lowercase() },
            past = past.sortedByDescending { it.atMs },
        )
    }
}

/** A local notification to show at [fireAtMs]. [id] is stable, so re-planning replaces rather than duplicates. */
data class LocalAlert(val id: String, val fireAtMs: Long, val title: String, val body: String, val objectId: String?)

/**
 * Turns capsules and memories into the next local notifications. Pure. Ghosts that must stay private
 * ([private], plus secret and password-protected ones) never put their title in a notification.
 */
object ReminderPlanner {
    /** iOS keeps at most 64 pending local notifications per app; stay under it on both platforms. */
    const val MAX_ALERTS = 60
    const val HORIZON_DAYS = 400

    fun plan(
        objects: List<GhostObject>,
        moments: List<GhostMoment>,
        nowMs: Long,
        tz: TimeZone,
        private: Set<GhostId> = emptySet(),
        limit: Int = MAX_ALERTS,
    ): List<LocalAlert> {
        val live = objects.filter { !it.isTrashed }.associateBy { it.id }
        val horizon = nowMs + HORIZON_DAYS * 86_400_000L
        val out = ArrayList<LocalAlert>()
        fun name(o: GhostObject): String? =
            if (o.id in private || o.special.secret != null || o.content is GhostContent.Protected) null else o.title

        for (o in live.values) {
            val c = o.special.capsule ?: continue
            if (!c.notify || c.sealedAtMs == null) continue
            val state = Capsules.state(c, nowMs)
            if (state == CapsuleState.SEALED && c.unlockAtMs in (nowMs + 1)..horizon) {
                out += LocalAlert("capsule:${o.id.value}", c.unlockAtMs, "A time capsule is ready to open", name(o)?.let { "“$it” can be opened now." } ?: "One of your time capsules can be opened now.", o.id.value)
            }
            val exp = c.expiresAtMs
            if (exp != null && c.openedAtMs == null && (state == CapsuleState.SEALED || state == CapsuleState.READY)) {
                val warnAt = maxOf(exp - 86_400_000L, c.unlockAtMs)
                if (warnAt in (nowMs + 1)..horizon && warnAt < exp) {
                    out += LocalAlert("capsule-expiry:${o.id.value}", warnAt, "A time capsule expires soon", name(o)?.let { "Open “$it” before it is gone." } ?: "Open your time capsule before it is gone.", o.id.value)
                }
            }
        }
        for (m in moments) {
            if (!m.notify || m.doneAt != null || m.kind == MomentKind.PLACE) continue
            val o = live[m.objectId] ?: continue
            val at = MomentTime.next(m, nowMs + 1, tz) ?: continue
            if (at > horizon) continue
            val heading = when (m.kind) {
                MomentKind.SPECIAL_DATE -> "A special date"
                MomentKind.MILESTONE -> "A milestone"
                MomentKind.PLANNED_VISIT -> "A planned visit today"
                MomentKind.REMINDER -> "Reminder"
                MomentKind.PLACE -> ""
            }
            val ghost = name(o)
            val body = if (ghost == null) "${m.title} · open Ghost Notes to see it" else "${m.title} · “$ghost”"
            out += LocalAlert("moment:${m.id}", at, heading, if (o.id in private) "Open Ghost Notes to see it" else body, o.id.value)
        }
        return out.sortedBy { it.fireAtMs }.take(limit)
    }
}
