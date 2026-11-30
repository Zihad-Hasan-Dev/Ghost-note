package com.ghostnotes.shared.domain

import com.ghostnotes.shared.domain.library.LibraryCatalog
import com.ghostnotes.shared.domain.library.LibraryEngine
import com.ghostnotes.shared.domain.library.LibraryEntry
import com.ghostnotes.shared.domain.library.LibraryFilter
import com.ghostnotes.shared.domain.library.LibrarySection
import com.ghostnotes.shared.domain.library.LibrarySort
import com.ghostnotes.shared.domain.model.GhostContent
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.model.RichText
import com.ghostnotes.shared.domain.special.CapsuleState
import com.ghostnotes.shared.domain.special.Capsules
import com.ghostnotes.shared.domain.special.Concealment
import com.ghostnotes.shared.domain.special.Concealments
import com.ghostnotes.shared.domain.special.DateCondition
import com.ghostnotes.shared.domain.special.GhostMoment
import com.ghostnotes.shared.domain.special.GhostSpecial
import com.ghostnotes.shared.domain.special.MemoryItemKind
import com.ghostnotes.shared.domain.special.Memories
import com.ghostnotes.shared.domain.special.MomentInput
import com.ghostnotes.shared.domain.special.MomentKind
import com.ghostnotes.shared.domain.special.MomentTime
import com.ghostnotes.shared.domain.special.ReminderPlanner
import com.ghostnotes.shared.domain.special.SecretSettings
import com.ghostnotes.shared.domain.special.TimeCapsule
import com.ghostnotes.shared.domain.special.TimeMath
import com.ghostnotes.shared.domain.special.TimeWindow
import com.ghostnotes.shared.domain.special.VisibilityBlock
import com.ghostnotes.shared.domain.special.VisibilityConditions
import com.ghostnotes.shared.domain.special.VisibilityEngine
import com.ghostnotes.shared.domain.special.VisibilityMode
import com.ghostnotes.shared.domain.special.VisibilityPolicy
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.domain.spatial.GeoFix
import com.ghostnotes.shared.domain.spatial.Placement
import com.ghostnotes.shared.domain.spatial.PlacementConfidence
import com.ghostnotes.shared.domain.spatial.PlacementStatus
import com.ghostnotes.shared.domain.spatial.RelocalizationData
import com.ghostnotes.shared.domain.spatial.SurfaceKind
import com.ghostnotes.shared.domain.spatial.TrackingQuality
import com.ghostnotes.shared.domain.spatial.ar.ExplorePrefs
import com.ghostnotes.shared.domain.spatial.ar.HiddenReason
import com.ghostnotes.shared.domain.spatial.ar.VisibilityRules
import com.ghostnotes.shared.domain.spatial.ar.removesFromWorld
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/** Phase 7 rules: visibility, time capsules, concealment, memories, notifications, library sections. */
class SpecialTest {
    private val utc = TimeZone.UTC
    private val H = 3_600_000L
    private val D = 24 * H

    /** Milliseconds of a UTC date and time. */
    private fun at(y: Int, m: Int, d: Int, h: Int = 0, min: Int = 0) = TimeMath.at(LocalDate(y, m, d), h * 60 + min, utc)

    private fun ghost(
        id: String = "g",
        special: GhostSpecial = GhostSpecial(),
        created: Long = at(2020, 6, 1),
        content: GhostContent = RichText("secret words inside"),
        title: String = "Bench note",
        trashed: Boolean = false,
    ) = GhostObject(
        GhostId(id), GhostObjectType.TEXT, title, "a description", content,
        Instant.fromEpochMilliseconds(created), Instant.fromEpochMilliseconds(created),
        special = special, trashedAt = if (trashed) Instant.fromEpochMilliseconds(created) else null,
    )

    private fun policy(mode: VisibilityMode = VisibilityMode.PERMANENT, c: VisibilityConditions = VisibilityConditions(), from: Long? = null, until: Long? = null, manualOn: Boolean = true) =
        GhostSpecial(VisibilityPolicy(mode, from, until, manualOn, c))

    private fun blocks(s: GhostSpecial, now: Long, distance: Double? = null, unc: Double = 0.0) = VisibilityEngine.evaluate(s, now, utc, distance, unc).blocks

    // ───────────────────────────── Visibility modes ─────────────────────────────

    @Test
    fun visibilityModes() {
        val now = at(2026, 12, 1, 12)
        assertTrue(blocks(GhostSpecial(), now).isEmpty(), "permanent by default")
        assertEquals(listOf(VisibilityBlock.HIDDEN), blocks(policy(VisibilityMode.HIDDEN), now))
        assertEquals(listOf(VisibilityBlock.MANUAL_OFF), blocks(policy(VisibilityMode.MANUAL, manualOn = false), now))
        assertTrue(blocks(policy(VisibilityMode.MANUAL, manualOn = true), now).isEmpty())
        // Temporary: visible until the end, then gone.
        assertTrue(blocks(policy(VisibilityMode.TEMPORARY, until = now + H), now).isEmpty())
        assertEquals(listOf(VisibilityBlock.ENDED), blocks(policy(VisibilityMode.TEMPORARY, until = now + H), now + H))
        // Scheduled: not before the start, visible in the window, gone after the end; no end = stays.
        val sched = policy(VisibilityMode.SCHEDULED, from = now + D, until = now + 2 * D)
        assertEquals(listOf(VisibilityBlock.NOT_STARTED), blocks(sched, now))
        assertTrue(blocks(sched, now + D).isEmpty())
        assertEquals(listOf(VisibilityBlock.ENDED), blocks(sched, now + 2 * D))
        assertTrue(blocks(policy(VisibilityMode.SCHEDULED, from = now - D), now + 1000 * D).isEmpty())
    }

    @Test
    fun timeDateWeekdayAndDistanceConditions() {
        // 1 Dec 2026 is a Tuesday.
        val tue = at(2026, 12, 1, 19)
        val evening = policy(c = VisibilityConditions(timeWindow = TimeWindow(18 * 60, 22 * 60)))
        assertTrue(blocks(evening, tue).isEmpty())
        assertEquals(listOf(VisibilityBlock.WRONG_TIME), blocks(evening, at(2026, 12, 1, 22)))
        assertEquals(listOf(VisibilityBlock.WRONG_TIME), blocks(evening, at(2026, 12, 1, 9)))

        val weekend = policy(c = VisibilityConditions(daysOfWeek = setOf(6, 7)))
        assertEquals(listOf(VisibilityBlock.WRONG_DAY), blocks(weekend, tue))
        assertTrue(blocks(weekend, at(2026, 12, 5, 10)).isEmpty())

        val dates = policy(c = VisibilityConditions(dates = listOf(DateCondition("2026-12-24"), DateCondition("2027-01-01", "2027-01-03"))))
        assertEquals(listOf(VisibilityBlock.WRONG_DATE), blocks(dates, tue))
        assertTrue(blocks(dates, at(2026, 12, 24, 23, 59)).isEmpty())
        assertTrue(blocks(dates, at(2027, 1, 2)).isEmpty())
        assertEquals(listOf(VisibilityBlock.WRONG_DATE), blocks(dates, at(2027, 1, 4)))

        // All conditions must hold.
        val both = policy(c = VisibilityConditions(timeWindow = TimeWindow(18 * 60, 22 * 60), daysOfWeek = setOf(2)))
        assertTrue(blocks(both, tue).isEmpty())
        assertEquals(setOf(VisibilityBlock.WRONG_TIME), blocks(both, at(2026, 12, 1, 8)).toSet())

        val near = policy(c = VisibilityConditions(maxDistanceM = 50))
        assertTrue(blocks(near, tue, distance = 40.0).isEmpty())
        assertTrue(blocks(near, tue, distance = 60.0, unc = 15.0).isEmpty(), "GPS error counts in the ghost's favour")
        assertEquals(listOf(VisibilityBlock.TOO_FAR), blocks(near, tue, distance = 120.0, unc = 10.0))
        assertEquals(listOf(VisibilityBlock.DISTANCE_UNKNOWN), blocks(near, tue, distance = null))
        assertTrue(VisibilityEngine.evaluate(near, tue, utc, null, 0.0, lockedHere = true).visible, "found in AR here: within any distance")
    }

    @Test
    fun overnightWindowBelongsToTheEvening() {
        // Fridays 22:00–02:00: Saturday 01:00 is still Friday night; Friday 01:00 is Thursday night.
        val fridayNights = policy(c = VisibilityConditions(timeWindow = TimeWindow(22 * 60, 2 * 60), daysOfWeek = setOf(5)))
        assertTrue(blocks(fridayNights, at(2026, 12, 4, 23)).isEmpty())
        assertTrue(blocks(fridayNights, at(2026, 12, 5, 1)).isEmpty())
        assertEquals(listOf(VisibilityBlock.WRONG_DAY), blocks(fridayNights, at(2026, 12, 4, 1)))
        assertEquals(listOf(VisibilityBlock.WRONG_TIME), blocks(fridayNights, at(2026, 12, 4, 3)), "Friday 03:00: right day, wrong hour")
    }

    @Test
    fun yearlyDatesWrapAndLeapDays() {
        val christmasToNewYear = DateCondition("2025-12-20", "2026-01-05", yearly = true)
        assertTrue(TimeMath.matches(christmasToNewYear, LocalDate(2031, 12, 31)))
        assertTrue(TimeMath.matches(christmasToNewYear, LocalDate(2032, 1, 3)))
        assertFalse(TimeMath.matches(christmasToNewYear, LocalDate(2032, 1, 6)))
        val leap = DateCondition("2024-02-29", yearly = true)
        assertTrue(TimeMath.matches(leap, LocalDate(2027, 2, 28)), "29 February counts as 28 February in other years")
        assertTrue(TimeMath.matches(leap, LocalDate(2028, 2, 29)))
        assertFalse(TimeMath.matches(leap, LocalDate(2028, 2, 28)))
        assertFalse(TimeMath.matches(DateCondition("2026-05-01"), LocalDate(2027, 5, 1)), "not yearly: once")
    }

    @Test
    fun nextChangeFindsTheNextBoundary() {
        val now = at(2026, 12, 1, 12)
        val evening = policy(c = VisibilityConditions(timeWindow = TimeWindow(18 * 60, 22 * 60)))
        assertEquals(at(2026, 12, 1, 18), VisibilityEngine.nextChange(evening, now, utc))
        assertEquals(at(2026, 12, 1, 22), VisibilityEngine.nextChange(evening, at(2026, 12, 1, 19), utc))
        val weekend = policy(c = VisibilityConditions(daysOfWeek = setOf(6, 7)))
        assertEquals(at(2026, 12, 5), VisibilityEngine.nextChange(weekend, now, utc))
        assertEquals(now + D, VisibilityEngine.nextChange(policy(VisibilityMode.SCHEDULED, from = now + D), now, utc))
        assertNull(VisibilityEngine.nextChange(GhostSpecial(), now, utc), "permanent never changes")
        assertNull(VisibilityEngine.nextChange(policy(VisibilityMode.HIDDEN), now, utc))
        // Time zones: a 09:00–10:00 window in Dhaka (UTC+6) opens at 03:00 UTC.
        val dhaka = TimeZone.of("Asia/Dhaka")
        val morning = policy(c = VisibilityConditions(timeWindow = TimeWindow(9 * 60, 10 * 60)))
        assertEquals(at(2026, 12, 2, 3), VisibilityEngine.nextChange(morning, at(2026, 12, 1, 12), dhaka))
    }

    @Test
    fun validation() {
        val now = at(2026, 12, 1)
        assertNotNull(VisibilityEngine.validate(VisibilityPolicy(VisibilityMode.TEMPORARY), now))
        assertNotNull(VisibilityEngine.validate(VisibilityPolicy(VisibilityMode.TEMPORARY, untilMs = now - 1), now))
        assertNull(VisibilityEngine.validate(VisibilityPolicy(VisibilityMode.TEMPORARY, untilMs = now + H), now))
        assertNotNull(VisibilityEngine.validate(VisibilityPolicy(VisibilityMode.SCHEDULED), now))
        assertNotNull(VisibilityEngine.validate(VisibilityPolicy(VisibilityMode.SCHEDULED, fromMs = now + D, untilMs = now + H), now))
        assertNotNull(VisibilityEngine.validate(VisibilityPolicy(conditions = VisibilityConditions(timeWindow = TimeWindow(600, 600))), now))
        assertNotNull(VisibilityEngine.validate(VisibilityPolicy(conditions = VisibilityConditions(daysOfWeek = setOf(8))), now))
        assertNotNull(VisibilityEngine.validate(VisibilityPolicy(conditions = VisibilityConditions(dates = listOf(DateCondition("not a date")))), now))
        assertNotNull(VisibilityEngine.validate(VisibilityPolicy(conditions = VisibilityConditions(dates = listOf(DateCondition("2026-05-02", "2026-05-01")))), now))
        assertNotNull(VisibilityEngine.validate(VisibilityPolicy(conditions = VisibilityConditions(maxDistanceM = 1)), now))
        assertNull(VisibilityEngine.validate(VisibilityPolicy(conditions = VisibilityConditions(timeWindow = TimeWindow(22 * 60, 120), daysOfWeek = setOf(5), maxDistanceM = 50)), now))
    }

    // ───────────────────────────── Time capsules ─────────────────────────────

    @Test
    fun capsuleLifecycle() {
        val t0 = at(2026, 12, 1)
        val draft = TimeCapsule(unlockAtMs = t0 + 7 * D, expiresAtMs = t0 + 10 * D)
        assertEquals(CapsuleState.DRAFT, Capsules.state(draft, t0 + 100 * D), "a draft never opens or expires by itself")
        assertFalse(Capsules.locksContent(draft, t0))
        val sealed = draft.copy(sealedAtMs = t0)
        assertEquals(CapsuleState.SEALED, Capsules.state(sealed, t0 + 6 * D))
        assertTrue(Capsules.locksContent(sealed, t0 + 6 * D))
        assertEquals(CapsuleState.READY, Capsules.state(sealed, t0 + 7 * D))
        assertTrue(Capsules.locksContent(sealed, t0 + 7 * D), "still covered until opened")
        val opened = sealed.copy(openedAtMs = t0 + 8 * D)
        assertEquals(CapsuleState.OPENED, Capsules.state(opened, t0 + 9 * D))
        assertFalse(Capsules.locksContent(opened, t0 + 9 * D))
        assertEquals(CapsuleState.EXPIRED, Capsules.state(opened, t0 + 10 * D), "expiry applies, opened or not")
        assertEquals(CapsuleState.EXPIRED, Capsules.state(sealed, t0 + 10 * D))
        assertTrue(Capsules.locksContent(sealed, t0 + 10 * D))
        assertEquals(listOf(VisibilityBlock.CAPSULE_EXPIRED), VisibilityEngine.timeBlocks(GhostSpecial(capsule = sealed), t0 + 11 * D, utc))
    }

    @Test
    fun capsuleValidationAndCountdown() {
        val now = at(2026, 12, 1)
        assertNotNull(Capsules.validate(TimeCapsule(now + 10_000), now), "less than a minute")
        assertNull(Capsules.validate(TimeCapsule(now + 61_000), now))
        assertNotNull(Capsules.validate(TimeCapsule(now + D, expiresAtMs = now + D + 1_000), now), "must stay open an hour")
        assertNull(Capsules.validate(TimeCapsule(now + D, expiresAtMs = now + D + H), now))
        assertNotNull(Capsules.validate(TimeCapsule(now + D, message = "x".repeat(TimeCapsule.MESSAGE_MAX + 1)), now))
        assertEquals("3 d 4 h", Capsules.countdown(3 * D + 4 * H + 59_000))
        assertEquals("2 h 05 min", Capsules.countdown(2 * H + 5 * 60_000))
        assertEquals("4 min 07 s", Capsules.countdown(4 * 60_000 + 7_000))
        assertEquals("12 s", Capsules.countdown(12_400))
        assertEquals("0 s", Capsules.countdown(-5))
        assertEquals("2 y 5 d", Capsules.countdown((2 * 365 + 5) * D))
    }

    // ───────────────────────────── Concealment ─────────────────────────────

    @Test
    fun concealmentCoversCapsulesLockedAndSecretGhosts() {
        val t0 = at(2026, 12, 1)
        val sealed = TimeCapsule(t0 + D, sealedAtMs = t0)
        assertEquals(Concealment.SEALED_CAPSULE, Concealments.of(ghost(special = GhostSpecial(capsule = sealed)), t0))
        assertEquals(Concealment.READY_CAPSULE, Concealments.of(ghost(special = GhostSpecial(capsule = sealed)), t0 + D))
        assertEquals(Concealment.NONE, Concealments.of(ghost(special = GhostSpecial(capsule = sealed.copy(openedAtMs = t0 + D))), t0 + D))
        val protected = GhostContent.Protected("text", emptyList(), "s", 1, "w", "p")
        assertEquals(Concealment.LOCKED, Concealments.of(ghost(content = protected), t0))
        assertEquals(Concealment.NONE, Concealments.of(ghost(content = protected), t0, unlocked = true))
        val secret = ghost(special = GhostSpecial(secret = SecretSettings(hideTitle = true)))
        assertEquals(Concealment.SECRET, Concealments.of(secret, t0))
        assertEquals(Concealment.NONE, Concealments.of(secret, t0, revealed = true))
        assertEquals(Concealments.SECRET_TITLE, Concealments.displayTitle(secret))
        assertEquals("Bench note", Concealments.displayTitle(ghost(special = GhostSpecial(secret = SecretSettings()))))
        assertTrue(Concealments.hidesText(secret, t0))
        assertFalse(Concealments.hidesText(ghost(), t0))
    }

    @Test
    fun worldRulesForMapAndAr() {
        val now = at(2026, 12, 1, 12)
        val p = Placement(
            "p", GhostId("g"), GeoFix(GeoCoordinate(23.78, 90.27), 5.0, timestampMillis = 0), "wh0", null, null, SurfaceKind.UNKNOWN, TrackingQuality.NONE,
            RelocalizationData(), PlacementConfidence.fromGeoAccuracy(5.0), PlacementStatus.GEO_ONLY, Instant.fromEpochMilliseconds(0), Instant.fromEpochMilliseconds(0),
        )
        val prefs = ExplorePrefs()
        assertNull(VisibilityRules.check(ghost(), p, 30.0, 5.0, false, prefs, now, utc))
        assertEquals(HiddenReason.HIDDEN_MODE, VisibilityRules.check(ghost(special = policy(VisibilityMode.HIDDEN)), p, 30.0, 5.0, false, prefs, now, utc))
        assertEquals(HiddenReason.NOT_NOW, VisibilityRules.check(ghost(special = policy(c = VisibilityConditions(daysOfWeek = setOf(6)))), p, 30.0, 5.0, false, prefs, now, utc))
        assertEquals(HiddenReason.TOO_FAR, VisibilityRules.check(ghost(special = policy(c = VisibilityConditions(maxDistanceM = 10))), p, 30.0, 5.0, false, prefs, now, utc))
        assertEquals(HiddenReason.LOCKED_COLLECTION, VisibilityRules.check(ghost(), p, 30.0, 5.0, false, prefs, now, utc, inLockedCollection = true))
        assertEquals(HiddenReason.CAPSULE_EXPIRED, VisibilityRules.check(ghost(special = GhostSpecial(capsule = TimeCapsule(now - 2 * D, now - 3 * D, expiresAtMs = now - D))), p, 30.0, 5.0, false, prefs, now, utc))
        // A sealed capsule is in the world (covered), so it can be found and waited for.
        assertNull(VisibilityRules.check(ghost(special = GhostSpecial(capsule = TimeCapsule(now + D, now - D))), p, 30.0, 5.0, false, prefs, now, utc))
        listOf(HiddenReason.HIDDEN_MODE, HiddenReason.NOT_NOW, HiddenReason.TOO_FAR, HiddenReason.LOCKED_COLLECTION, HiddenReason.CAPSULE_EXPIRED, HiddenReason.OUT_OF_RANGE)
            .forEach { assertTrue(it.removesFromWorld, "$it") }
        assertFalse(HiddenReason.HIDDEN_HERE.removesFromWorld, "hidden at its spot stays listed, so it can be shown again")
        // Without a time (Phase 4 callers) the old rules apply unchanged.
        assertNull(VisibilityRules.check(ghost(special = policy(VisibilityMode.HIDDEN)), p, 30.0, 5.0, false, prefs))
    }

    // ───────────────────────────── Memories ─────────────────────────────

    private fun moment(id: String, kind: MomentKind, date: String, yearly: Boolean = false, minute: Int? = null, notify: Boolean = true, done: Boolean = false, obj: String = "g") =
        GhostMoment(id, GhostId(obj), kind, "M $id", "", date, minute, yearly, notify, null, if (done) Instant.fromEpochMilliseconds(1) else null, Instant.fromEpochMilliseconds(0), Instant.fromEpochMilliseconds(0))

    @Test
    fun momentOccurrences() {
        val now = at(2026, 12, 1, 12)
        val birthday = moment("b", MomentKind.SPECIAL_DATE, "1990-03-14", yearly = true)
        assertEquals(at(2027, 3, 14, 9), MomentTime.next(birthday, now, utc))
        val later = moment("r", MomentKind.REMINDER, "2026-12-01", minute = 18 * 60)
        assertEquals(at(2026, 12, 1, 18), MomentTime.next(later, now, utc))
        assertNull(MomentTime.next(moment("old", MomentKind.REMINDER, "2026-11-30"), now, utc), "a past one-off is over")
        assertEquals(at(2026, 12, 1, 9), MomentTime.next(moment("today", MomentKind.SPECIAL_DATE, "2025-12-01", yearly = true), at(2026, 12, 1), utc))
        assertTrue(MomentTime.fallsOn(birthday, LocalDate(2031, 3, 14)))
        assertFalse(MomentTime.fallsOn(birthday, LocalDate(1989, 3, 14)), "not before its first year")
        assertNotNull(MomentTime.validate(MomentInput(GhostId("g"), MomentKind.REMINDER, " ", date = "2026-12-01")))
        assertNotNull(MomentTime.validate(MomentInput(GhostId("g"), MomentKind.REMINDER, "x", date = "nope")))
        assertNotNull(MomentTime.validate(MomentInput(GhostId("g"), MomentKind.PLACE, "x", date = "2026-12-01")), "a place memory needs a place")
        assertNull(MomentTime.validate(MomentInput(GhostId("g"), MomentKind.MILESTONE, "x", date = "2019-09-01")))
    }

    @Test
    fun memoryTimeline() {
        val now = at(2026, 12, 1, 12)
        val objects = listOf(
            ghost("g"),
            ghost("made-today", created = at(2023, 12, 1, 8)),
            ghost("cap", special = GhostSpecial(capsule = TimeCapsule(now + 3 * D, now - D))),
            ghost("ready", special = GhostSpecial(capsule = TimeCapsule(now - H, now - D))),
            ghost("sched", special = policy(VisibilityMode.SCHEDULED, from = now + 5 * D)),
            ghost("locked-away"),
            ghost("binned", trashed = true),
        )
        val moments = listOf(
            moment("anniv", MomentKind.SPECIAL_DATE, "2019-12-01", yearly = true),
            moment("soon", MomentKind.REMINDER, "2026-12-10"),
            moment("ms", MomentKind.MILESTONE, "2018-06-01"),
            moment("done", MomentKind.PLANNED_VISIT, "2026-11-20", done = true),
            moment("hidden", MomentKind.REMINDER, "2026-12-01", obj = "locked-away"),
            moment("trash", MomentKind.REMINDER, "2026-12-01", obj = "binned"),
        )
        val t = Memories.timeline(objects, moments, now, utc, hidden = setOf(GhostId("locked-away")))
        assertEquals(setOf("m:anniv", "c:ready", "d:made-today"), t.today.map { it.key }.toSet())
        assertEquals(3, t.today.first { it.kind == MemoryItemKind.ON_THIS_DAY }.yearsAgo)
        assertEquals(listOf("c:cap", "a:sched", "m:soon"), t.upcoming.map { it.key })
        assertEquals(listOf("ms:ms"), t.milestones.map { it.key })
        assertEquals(listOf("m:done"), t.past.map { it.key })
        assertTrue(t.today.none { it.objectId.value == "locked-away" || it.objectId.value == "binned" })
    }

    @Test
    fun reminderPlannerKeepsPrivateGhostsPrivate() {
        val now = at(2026, 12, 1, 12)
        val objects = listOf(
            ghost("cap", special = GhostSpecial(capsule = TimeCapsule(now + 3 * D, now - D, expiresAtMs = now + 10 * D))),
            ghost("quiet", special = GhostSpecial(capsule = TimeCapsule(now + 3 * D, now - D, notify = false))),
            ghost("draft", special = GhostSpecial(capsule = TimeCapsule(now + 3 * D))),
            ghost("secret", special = GhostSpecial(secret = SecretSettings())),
            ghost("g"),
            ghost("binned", trashed = true),
        )
        val moments = listOf(
            moment("r", MomentKind.REMINDER, "2026-12-02", minute = 8 * 60),
            moment("s", MomentKind.SPECIAL_DATE, "2001-12-05", yearly = true, obj = "secret"),
            moment("off", MomentKind.REMINDER, "2026-12-02", notify = false),
            moment("done", MomentKind.REMINDER, "2026-12-02", done = true),
            moment("trashed", MomentKind.REMINDER, "2026-12-02", obj = "binned"),
            moment("past", MomentKind.REMINDER, "2026-11-02"),
        )
        val alerts = ReminderPlanner.plan(objects, moments, now, utc)
        assertEquals(listOf("moment:r", "capsule:cap", "moment:s", "capsule-expiry:cap"), alerts.map { it.id })
        assertEquals(at(2026, 12, 2, 8), alerts[0].fireAtMs)
        assertTrue(alerts[0].body.contains("Bench note"))
        assertFalse(alerts.first { it.id == "moment:s" }.body.contains("Bench note"), "a secret ghost's title never goes into a notification")
        assertEquals(now + 9 * D, alerts.first { it.id == "capsule-expiry:cap" }.fireAtMs, "a day before it expires")
        val privateAlerts = ReminderPlanner.plan(objects, moments, now, utc, private = setOf(GhostId("g")))
        assertFalse(privateAlerts.first { it.id == "moment:r" }.body.contains("M r"), "members of a locked collection reveal nothing")
        val many = (1..100).map { moment("x$it", MomentKind.REMINDER, "2026-12-0${(it % 8) + 2}") }
        assertEquals(ReminderPlanner.MAX_ALERTS, ReminderPlanner.plan(objects, many, now, utc).size, "stays under iOS's 64")
    }

    // ───────────────────────────── Library ─────────────────────────────

    @Test
    fun librarySectionsAndCoveredSearch() {
        val now = Instant.fromEpochMilliseconds(at(2026, 12, 1, 12))
        val entries = listOf(
            ghost("plain"),
            ghost("hidden", special = policy(VisibilityMode.HIDDEN)),
            ghost("cap", special = GhostSpecial(capsule = TimeCapsule(now.toEpochMilliseconds() + D, now.toEpochMilliseconds() - D))),
            ghost("secret", special = GhostSpecial(secret = SecretSettings(hideTitle = true))),
            ghost("locked", content = GhostContent.Protected("text", emptyList(), "s", 1, "w", "p")),
            ghost("member"),
        ).map { LibraryEntry(it) }
        val counts = LibraryEngine.counts(entries, now, excluded = setOf(GhostId("member")))
        assertEquals(4, counts[LibrarySection.ALL], "Hidden ghosts and closed locked collections are not in All")
        assertEquals(1, counts[LibrarySection.HIDDEN])
        assertEquals(1, counts[LibrarySection.CAPSULES])
        assertEquals(2, counts[LibrarySection.PRIVATE])
        fun search(q: String) = LibraryEngine.query(entries, LibrarySection.ALL, q, LibraryFilter(), LibrarySort.DEFAULT, LibraryCatalog(), null, now, setOf(GhostId("member"))).map { it.entry.id.value }
        assertEquals(listOf("plain"), search("words"), "content of covered ghosts is not searched")
        assertEquals(listOf("plain"), search("description"))
        assertEquals(listOf("secret"), search("secret ghost"))
        assertTrue("member" !in search("bench"))
    }
}
