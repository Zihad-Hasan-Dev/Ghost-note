package com.ghostnotes.ui.feature.special

import com.ghostnotes.shared.domain.special.CapsuleState
import com.ghostnotes.shared.domain.special.Capsules
import com.ghostnotes.shared.domain.special.DateCondition
import com.ghostnotes.shared.domain.special.GhostSpecial
import com.ghostnotes.shared.domain.special.MemoryItem
import com.ghostnotes.shared.domain.special.MemoryItemKind
import com.ghostnotes.shared.domain.special.MomentKind
import com.ghostnotes.shared.domain.special.TimeCapsule
import com.ghostnotes.shared.domain.special.TimeMath
import com.ghostnotes.shared.domain.special.TimeWindow
import com.ghostnotes.shared.domain.special.VisibilityBlock
import com.ghostnotes.shared.domain.special.VisibilityMode
import com.ghostnotes.shared.domain.special.VisibilityPolicy
import com.ghostnotes.ui.common.Presentation
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.number
import kotlin.time.Instant

/** Words for Phase 7's rules. Pure, so they are unit-tested. */
object SpecialText {
    private val months = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
    private val weekdays = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")

    fun weekday(iso: Int): String = weekdays[(iso - 1).coerceIn(0, 6)]
    fun minute(m: Int): String = "${(m / 60 % 24).toString().padStart(2, '0')}:${(m % 60).toString().padStart(2, '0')}"
    fun date(d: LocalDate): String = "${d.day} ${months[d.month.number - 1]} ${d.year}"
    fun dayMonth(d: LocalDate): String = "${d.day} ${months[d.month.number - 1]}"
    fun date(iso: String): String = TimeMath.parseDate(iso)?.let(::date) ?: iso
    fun at(ms: Long, tz: TimeZone = TimeZone.currentSystemDefault()): String = Presentation.dateTime(Instant.fromEpochMilliseconds(ms), tz)

    fun mode(m: VisibilityMode): String = when (m) {
        VisibilityMode.PERMANENT -> "Permanent"
        VisibilityMode.TEMPORARY -> "Temporary"
        VisibilityMode.SCHEDULED -> "Scheduled"
        VisibilityMode.MANUAL -> "Manual"
        VisibilityMode.HIDDEN -> "Hidden"
    }

    fun modeHelp(m: VisibilityMode): String = when (m) {
        VisibilityMode.PERMANENT -> "Always in the world (unless a condition below says otherwise)."
        VisibilityMode.TEMPORARY -> "Visible now, gone from the Map and AR after the end you choose."
        VisibilityMode.SCHEDULED -> "Appears at a moment you choose, and optionally disappears again."
        VisibilityMode.MANUAL -> "Shown only while you switch it on, here or from its page."
        VisibilityMode.HIDDEN -> "Never shown on the Map or in AR. Find it in Library → Hidden."
    }

    fun dateCondition(c: DateCondition): String {
        val s = TimeMath.parseDate(c.start) ?: return c.start
        val e = TimeMath.parseDate(c.end)
        return if (c.yearly) {
            (if (e == null || e == s) dayMonth(s) else "${dayMonth(s)} – ${dayMonth(e)}") + " every year"
        } else {
            if (e == null || e == s) date(s) else "${date(s)} – ${date(e)}"
        }
    }

    fun window(w: TimeWindow): String = "${minute(w.startMinute)}–${if (w.endMinute == 1440) "24:00" else minute(w.endMinute)}" + if (w.overnight) " (overnight)" else ""

    fun days(d: Set<Int>): String = when {
        d.isEmpty() || d.size == 7 -> "Every day"
        d == setOf(1, 2, 3, 4, 5) -> "Weekdays"
        d == setOf(6, 7) -> "Weekends"
        else -> d.sorted().joinToString(", ") { weekday(it) }
    }

    /** One line that says the whole policy, e.g. "Scheduled from 1 Dec 2026, 18:00 · 18:00–22:00 · Fri, Sat". */
    fun summary(p: VisibilityPolicy, tz: TimeZone = TimeZone.currentSystemDefault()): String {
        val parts = ArrayList<String>()
        parts += when (p.mode) {
            VisibilityMode.PERMANENT -> "Permanent"
            VisibilityMode.TEMPORARY -> "Temporary, until ${p.untilMs?.let { at(it, tz) } ?: "?"}"
            VisibilityMode.SCHEDULED -> "Scheduled from ${p.fromMs?.let { at(it, tz) } ?: "?"}" + (p.untilMs?.let { " to ${at(it, tz)}" } ?: "")
            VisibilityMode.MANUAL -> "Manual (switched ${if (p.manualOn) "on" else "off"})"
            VisibilityMode.HIDDEN -> "Hidden"
        }
        val c = p.conditions
        if (c.dates.isNotEmpty()) parts += c.dates.joinToString(", ") { dateCondition(it) }
        c.timeWindow?.let { parts += window(it) }
        if (c.daysOfWeek.isNotEmpty() && c.daysOfWeek.size < 7) parts += days(c.daysOfWeek)
        c.maxDistanceM?.let { parts += "within $it m" }
        return parts.joinToString(" · ")
    }

    fun block(b: VisibilityBlock): String = when (b) {
        VisibilityBlock.HIDDEN -> "Hidden"
        VisibilityBlock.MANUAL_OFF -> "Switched off"
        VisibilityBlock.NOT_STARTED -> "Not yet: it has not appeared"
        VisibilityBlock.ENDED -> "Its time is over"
        VisibilityBlock.WRONG_DATE -> "Not on today's date"
        VisibilityBlock.WRONG_TIME -> "Outside its hours"
        VisibilityBlock.WRONG_DAY -> "Not on this weekday"
        VisibilityBlock.TOO_FAR -> "You are too far away"
        VisibilityBlock.DISTANCE_UNKNOWN -> "Needs your location to decide"
        VisibilityBlock.CAPSULE_EXPIRED -> "The time capsule expired"
    }

    fun capsuleState(s: CapsuleState): String = when (s) {
        CapsuleState.DRAFT -> "Draft (not sealed)"
        CapsuleState.SEALED -> "Sealed"
        CapsuleState.READY -> "Ready to open"
        CapsuleState.OPENED -> "Opened"
        CapsuleState.EXPIRED -> "Expired"
    }

    /** The short line on a capsule card: "Opens in 3 d 4 h", "Ready to open", … */
    fun capsuleLine(c: TimeCapsule, nowMs: Long): String = when (Capsules.state(c, nowMs)) {
        CapsuleState.DRAFT -> "Draft capsule · opens ${at(c.unlockAtMs)} once sealed"
        CapsuleState.SEALED -> "Opens in ${Capsules.countdown(c.unlockAtMs - nowMs)}"
        CapsuleState.READY -> "Ready to open" + (c.expiresAtMs?.let { " · expires in ${Capsules.countdown(it - nowMs)}" } ?: "")
        CapsuleState.OPENED -> "Opened ${c.openedAtMs?.let { at(it) } ?: ""}" + (c.expiresAtMs?.let { " · expires in ${Capsules.countdown(it - nowMs)}" } ?: "")
        CapsuleState.EXPIRED -> "Expired ${c.expiresAtMs?.let { at(it) } ?: ""}"
    }

    fun momentKind(k: MomentKind): String = when (k) {
        MomentKind.SPECIAL_DATE -> "Special date"
        MomentKind.MILESTONE -> "Milestone"
        MomentKind.PLANNED_VISIT -> "Planned visit"
        MomentKind.REMINDER -> "Reminder"
        MomentKind.PLACE -> "Place memory"
    }

    fun momentHelp(k: MomentKind): String = when (k) {
        MomentKind.SPECIAL_DATE -> "A date that matters, usually every year (a birthday, an anniversary)."
        MomentKind.MILESTONE -> "A moment in your life this ghost belongs to. Shown on your milestone timeline."
        MomentKind.PLANNED_VISIT -> "A day you plan to come back to this ghost's place."
        MomentKind.REMINDER -> "A reminder at a date and time, shown as a notification."
        MomentKind.PLACE -> "Shown when you are at a saved place with the app open (no background location)."
    }

    fun memoryItem(i: MemoryItem, tz: TimeZone = TimeZone.currentSystemDefault()): String = when (i.kind) {
        MemoryItemKind.MOMENT -> i.moment?.let { momentKind(it.kind) + (if (it.yearly) " · every year" else "") } ?: ""
        MemoryItemKind.CAPSULE_OPENS -> "Time capsule opens ${at(i.atMs, tz)}"
        MemoryItemKind.CAPSULE_READY -> "Time capsule ready to open"
        MemoryItemKind.CAPSULE_EXPIRES -> "Time capsule expires ${at(i.atMs, tz)}"
        MemoryItemKind.APPEARS -> "Appears ${at(i.atMs, tz)}"
        MemoryItemKind.ON_THIS_DAY -> "On this day, ${i.yearsAgo} year${if (i.yearsAgo == 1) "" else "s"} ago"
    }

    fun hasRules(s: GhostSpecial): Boolean = !s.visibility.isDefault
}
