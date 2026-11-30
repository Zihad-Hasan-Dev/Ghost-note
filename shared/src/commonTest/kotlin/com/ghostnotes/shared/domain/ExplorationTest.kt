package com.ghostnotes.shared.domain

import com.ghostnotes.shared.domain.model.GhostContent
import com.ghostnotes.shared.domain.model.GhostId
import com.ghostnotes.shared.domain.model.GhostObject
import com.ghostnotes.shared.domain.model.GhostObjectType
import com.ghostnotes.shared.domain.settings.AppSettings
import com.ghostnotes.shared.domain.settings.AppSettingsCodec
import com.ghostnotes.shared.domain.settings.DistanceFormatter
import com.ghostnotes.shared.domain.settings.DistanceUnit
import com.ghostnotes.shared.domain.spatial.AnchorPersistence
import com.ghostnotes.shared.domain.spatial.CompassMath
import com.ghostnotes.shared.domain.spatial.DeviceHeading
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.domain.spatial.HeadingSmoother
import com.ghostnotes.shared.domain.spatial.MountStyle
import com.ghostnotes.shared.domain.spatial.PlacementConfidence
import com.ghostnotes.shared.domain.spatial.PlacementResolution
import com.ghostnotes.shared.domain.spatial.Pose
import com.ghostnotes.shared.domain.spatial.Quaternions
import com.ghostnotes.shared.domain.spatial.SpatialAnchorRef
import com.ghostnotes.shared.domain.spatial.SpatialPlatform
import com.ghostnotes.shared.domain.spatial.SpatialTransform
import com.ghostnotes.shared.domain.spatial.TrackingQuality
import com.ghostnotes.shared.domain.spatial.Vector3
import com.ghostnotes.shared.domain.spatial.ar.AnchorState
import com.ghostnotes.shared.domain.spatial.ar.ArMotion
import com.ghostnotes.shared.domain.spatial.ar.ArNode
import com.ghostnotes.shared.domain.spatial.ar.ArTexture
import com.ghostnotes.shared.domain.spatial.ar.ArVisual
import com.ghostnotes.shared.domain.spatial.ar.ExploreGhost
import com.ghostnotes.shared.domain.spatial.ar.ExplorePrefs
import com.ghostnotes.shared.domain.spatial.ar.ExplorationModel
import com.ghostnotes.shared.domain.spatial.ar.HiddenReason
import com.ghostnotes.shared.domain.spatial.ar.LiveStatus
import com.ghostnotes.shared.domain.spatial.ar.LockMethod
import com.ghostnotes.shared.domain.spatial.ar.NodeMotion
import com.ghostnotes.shared.domain.spatial.ar.Presence
import com.ghostnotes.shared.domain.spatial.ar.PresenceRules
import com.ghostnotes.shared.domain.spatial.ar.RadarMath
import com.ghostnotes.shared.domain.spatial.ar.ScenePicker
import com.ghostnotes.shared.domain.spatial.ar.ShadowGeometry
import com.ghostnotes.shared.domain.spatial.ar.SpatialLock
import com.ghostnotes.shared.domain.spatial.ar.VisibilityRules
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class CompassTest {
    /** Device → ENU rotation (row-major) for a phone held upright in portrait, its back camera facing [headingDeg]. */
    private fun uprightFacing(headingDeg: Double): FloatArray {
        val h = headingDeg * PI / 180.0
        // Device axes in East-North-Up: X (screen right), Y (screen top) = up, Z (out of the screen) = backwards.
        val fwdE = sin(h); val fwdN = cos(h)
        val xE = cos(h); val xN = -sin(h) // right of the facing direction
        val x = doubleArrayOf(xE, xN, 0.0)
        val y = doubleArrayOf(0.0, 0.0, 1.0)
        val z = doubleArrayOf(-fwdE, -fwdN, 0.0)
        return floatArrayOf(
            x[0].toFloat(), y[0].toFloat(), z[0].toFloat(),
            x[1].toFloat(), y[1].toFloat(), z[1].toFloat(),
            x[2].toFloat(), y[2].toFloat(), z[2].toFloat(),
        )
    }

    /** Lying flat, screen up, the top of the phone pointing at [headingDeg]. */
    private fun flatPointing(headingDeg: Double): FloatArray {
        val h = headingDeg * PI / 180.0
        val y = doubleArrayOf(sin(h), cos(h), 0.0)
        val x = doubleArrayOf(cos(h), -sin(h), 0.0)
        val z = doubleArrayOf(0.0, 0.0, 1.0)
        return floatArrayOf(
            x[0].toFloat(), y[0].toFloat(), z[0].toFloat(),
            x[1].toFloat(), y[1].toFloat(), z[1].toFloat(),
            x[2].toFloat(), y[2].toFloat(), z[2].toFloat(),
        )
    }

    @Test
    fun uprightPhoneReportsWhereTheCameraLooks() {
        for (h in listOf(0.0, 45.0, 90.0, 180.0, 271.0, 359.0)) {
            val got = CompassMath.cameraHeadingDeg(uprightFacing(h))!!
            assertTrue(abs(CompassMath.signedDeg(got - h)) < 0.01, "heading $h → $got")
        }
    }

    @Test
    fun flatPhoneUsesTheTopOfTheDeviceAndDeclinationIsAdded() {
        assertEquals(90.0, CompassMath.cameraHeadingDeg(flatPointing(90.0))!!, 0.01)
        // Magnetic 350°, declination +15° east → true 5°.
        assertEquals(5.0, CompassMath.cameraHeadingDeg(uprightFacing(350.0), declinationDeg = 15.0)!!, 0.01)
    }

    @Test
    fun anglesWrap() {
        assertEquals(350.0, CompassMath.normalizeDeg(-10.0), 1e-9)
        assertEquals(-170.0, CompassMath.relativeBearing(10.0, 180.0), 1e-9)
        assertEquals(20.0, CompassMath.relativeBearing(10.0, 350.0), 1e-9)
    }

    @Test
    fun smootherAveragesAcrossNorth() {
        val s = HeadingSmoother(alpha = 0.5)
        s.add(358.0)
        val v = s.add(4.0)
        assertTrue(HeadingSmoother.close(v, 1.0, 1.0), "the mean of 358° and 4° is 1°, not 181° (was $v)")
        assertTrue(s.steadiness > 0.99)
        val spin = HeadingSmoother(alpha = 1.0)
        spin.add(0.0)
        assertTrue(spin.steadiness > 0.99)
    }

    @Test
    fun directionUncertaintyGrowsNearTheGhostAndIsUnknownInsideTheGpsError() {
        assertEquals(180.0, CompassMath.angularUncertaintyDeg(4.0, 8.0, 10.0))
        val far = CompassMath.angularUncertaintyDeg(200.0, 8.0, 10.0)
        val near = CompassMath.angularUncertaintyDeg(20.0, 8.0, 10.0)
        assertTrue(far in 10.0..13.0, "far $far")
        assertTrue(near > far + 15, "near $near")
    }
}

class VisibilityAndPresenceTest {
    private val now = Instant.fromEpochMilliseconds(0)
    private fun obj(type: GhostObjectType = GhostObjectType.TEXT, archived: Boolean = false, trashed: Boolean = false) =
        GhostObject(GhostId("o"), type, "t", "", GhostContent.PlainText("x"), now, now, isArchived = archived, trashedAt = if (trashed) now else null)

    private val here = GeoCoordinate(23.78, 90.27)
    private val p = placementAt("p", here)
    private val prefs = ExplorePrefs(discoveryRadiusM = 100.0)

    @Test
    fun visibilityConditions() {
        assertNull(VisibilityRules.check(obj(), p, 30.0, 8.0, false, prefs))
        assertEquals(HiddenReason.TRASHED, VisibilityRules.check(obj(trashed = true), p, 30.0, 8.0, false, prefs))
        assertEquals(HiddenReason.ARCHIVED, VisibilityRules.check(obj(archived = true), p, 30.0, 8.0, false, prefs))
        assertEquals(HiddenReason.HIDDEN_HERE, VisibilityRules.check(obj(), p.copy(hiddenInAr = true), 30.0, 8.0, false, prefs))
        assertEquals(HiddenReason.TYPE_FILTERED, VisibilityRules.check(obj(GhostObjectType.AUDIO), p, 30.0, 8.0, false, prefs.copy(hiddenTypes = setOf(GhostObjectType.AUDIO))))
        assertEquals(HiddenReason.OUT_OF_RANGE, VisibilityRules.check(obj(), p, 150.0, 8.0, false, prefs))
        // Inside the radius once GPS error is allowed for.
        assertNull(VisibilityRules.check(obj(), p, 105.0, 8.0, false, prefs))
        // Locked here: in range whatever GPS says (or without GPS).
        assertNull(VisibilityRules.check(obj(), p, null, 0.0, true, prefs))
        assertEquals(HiddenReason.OUT_OF_RANGE, VisibilityRules.check(obj(), p, null, 0.0, false, prefs))
    }

    private fun lock(score: Double) = SpatialLock("p", "a", SpatialTransform(), LockMethod.REFERENCE_IMAGE, PlacementConfidence(score), "s")

    @Test
    fun exactOnlyWithReliableTrackingAndConfidence() {
        val locked = LiveStatus.Locked(lock(0.8), TrackingQuality.NORMAL)
        assertEquals(Presence.EXACT, PresenceRules.presence(locked, TrackingQuality.NORMAL, TrackingQuality.NORMAL))
        assertEquals(Presence.APPROXIMATE, PresenceRules.presence(locked, TrackingQuality.LIMITED, TrackingQuality.NORMAL))
        assertEquals(Presence.APPROXIMATE, PresenceRules.presence(locked, TrackingQuality.NORMAL, TrackingQuality.LIMITED))
        assertEquals(Presence.APPROXIMATE, PresenceRules.presence(locked, TrackingQuality.NORMAL, null))
        assertEquals(Presence.APPROXIMATE, PresenceRules.presence(LiveStatus.Locked(lock(0.3), TrackingQuality.NORMAL), TrackingQuality.NORMAL, TrackingQuality.NORMAL))
        assertEquals(Presence.APPROXIMATE, PresenceRules.presence(LiveStatus.Searching(1, false), TrackingQuality.NORMAL, null))
        assertEquals(Presence.NEEDS_HELP, PresenceRules.presence(LiveStatus.Searching(1, true), TrackingQuality.NORMAL, null))
        assertEquals(Presence.NEEDS_HELP, PresenceRules.presence(LiveStatus.NeedsHelp(PlacementResolution.NeedsUserAssist.Reason.SESSION_EXPIRED), TrackingQuality.NORMAL, null))
        assertEquals(Presence.NOT_PLACED, PresenceRules.presence(LiveStatus.GeoOnly, TrackingQuality.NORMAL, null))
    }

    @Test
    fun prefsFollowSettingsAndReduceMotion() {
        val s = AppSettings(arShowLabels = false, arHiddenTypes = setOf(GhostObjectType.PHOTO), discoveryRadiusM = 50)
        val p = ExplorePrefs.from(s)
        assertFalse(p.showLabels)
        assertEquals(setOf(GhostObjectType.PHOTO), p.hiddenTypes)
        assertEquals(50.0, p.discoveryRadiusM)
        assertTrue(p.animate)
        assertFalse(ExplorePrefs.from(s.copy(reduceMotion = true)).animate)
        assertFalse(ExplorePrefs.from(s.copy(arAnimations = false)).animate)
    }

    @Test
    fun settingsRoundTripIncludingHiddenTypes() {
        val s = AppSettings(arShowLabels = false, arShowRadar = false, arShowApproximate = false, arAnimations = false, arHiddenTypes = setOf(GhostObjectType.AUDIO, GhostObjectType.MODEL_3D))
        assertEquals(s, AppSettingsCodec.decode(AppSettingsCodec.encode(s)))
        assertEquals(emptySet(), AppSettingsCodec.decode(AppSettingsCodec.encode(AppSettings())).arHiddenTypes)
        // A type from a newer version is ignored, not turned into "hide unknown".
        assertEquals(setOf(GhostObjectType.PHOTO), AppSettingsCodec.decode(mapOf(AppSettingsCodec.KEY_AR_HIDDEN_TYPES to "photo,hologram")).arHiddenTypes)
    }

    @Test
    fun shortDistances() {
        assertEquals("1.4 m", DistanceFormatter.formatShort(1.43, DistanceUnit.METRIC))
        assertEquals("12 m", DistanceFormatter.formatShort(12.2, DistanceUnit.METRIC))
        assertEquals("5 ft", DistanceFormatter.formatShort(1.5, DistanceUnit.IMPERIAL))
    }
}

class ExplorationOverlayTest {
    private val camera = SyntheticScene.camera(Vector3(0f, 1.5f, 0f), Vector3(0f, 1.5f, -5f)) // looking along -Z, level
    private val texture = ArTexture("t", 2, 2, IntArray(4))

    private fun card(id: String, at: Vector3, anchor: String? = null) =
        ArNode(id, ArVisual.Card(texture, 0.3f, 0.2f), anchor, SpatialTransform(Pose(at), mount = MountStyle.UPRIGHT))

    private fun exact(id: String, node: ArNode, focused: Boolean = false) =
        ExploreGhost(id, "Ghost $id", GhostObjectType.TEXT, Presence.EXACT, node, 5.0, 0.0, 8.0, focused = focused)

    private fun approx(id: String, distance: Double, bearing: Double, presence: Presence = Presence.APPROXIMATE) =
        ExploreGhost(id, "Ghost $id", GhostObjectType.TEXT, presence, null, distance, bearing, 6.0)

    private val prefs = ExplorePrefs()

    @Test
    fun exactGhostInViewGetsALabelAboveItAndAPreciseRadarBlip() {
        val node = card("a", Vector3(0.5f, 1.0f, -3f))
        val o = ExplorationModel.overlay(camera, emptyMap(), listOf(exact("a", node)), null, prefs)
        val label = o.labels.single()
        val top = camera.project(ScenePicker.labelPoint(node, node.transform.pose))!!
        assertEquals(top.x, label.x, 0.5f)
        assertEquals(top.y, label.y, 0.5f)
        assertTrue(label.x > camera.viewportWidth / 2f, "right of centre")
        assertEquals(3.0f, label.distanceM, 0.2f)
        val blip = o.radar.single()
        assertEquals(Presence.EXACT, blip.presence)
        // atan(0.5 / 3) ≈ 9.5° to the right, from tracking (no compass needed).
        assertEquals(9.46, blip.relativeDeg!!, 0.3)
        assertTrue(o.edges.isEmpty())
    }

    @Test
    fun anchoredNodesFollowTheirAnchorAndLabelsCanBeTurnedOffOrCulledByDistance() {
        val node = card("a", Vector3(0f, 0f, 0f), anchor = "k")
        val anchors = mapOf("k" to AnchorState(Pose(Vector3(0f, 1f, -2f)), TrackingQuality.NORMAL))
        assertEquals(1, ExplorationModel.overlay(camera, anchors, listOf(exact("a", node)), null, prefs).labels.size)
        assertTrue(ExplorationModel.overlay(camera, anchors, listOf(exact("a", node)), null, prefs.copy(showLabels = false)).labels.isEmpty())
        assertTrue(ExplorationModel.overlay(camera, anchors, listOf(exact("a", node)), null, prefs.copy(labelMaxDistanceM = 1f)).labels.isEmpty())
        // Unknown anchor: nothing is shown for it at all (never at a guessed spot).
        val o = ExplorationModel.overlay(camera, emptyMap(), listOf(exact("a", node)), null, prefs)
        assertTrue(o.labels.isEmpty() && o.edges.isEmpty() && o.radar.isEmpty())
    }

    @Test
    fun offScreenAndBehindGhostsGetEdgeArrowsPointingTheRightWay() {
        val left = card("l", Vector3(-6f, 1.5f, -2f))
        val behindRight = card("b", Vector3(1f, 1.5f, 4f))
        val o = ExplorationModel.overlay(camera, emptyMap(), listOf(exact("l", left), exact("b", behindRight)), null, prefs)
        val l = o.edges.first { it.id == "l" }
        assertTrue(l.exact)
        assertEquals(ExplorationModel.EDGE_INSET_PX, l.x, 1f) // on the left border
        assertTrue(abs(abs(l.angleRad) - PI.toFloat()) < 0.3f, "points left (${l.angleRad})")
        val b = o.edges.first { it.id == "b" }
        assertTrue(b.x > camera.viewportWidth / 2f, "a ghost behind on the right: turn right (x=${b.x})")
        val rb = o.radar.first { it.id == "b" }.relativeDeg!!
        assertTrue(rb > 90.0, "behind and to the right on the radar ($rb)")
    }

    @Test
    fun approximateGhostsUseTheCompassAndNeverBecomeLabels() {
        val heading = DeviceHeading(trueHeadingDeg = 90.0, accuracyDeg = 10.0, timestampMillis = 0)
        // 40 m away, bearing 100° → 10° right of where the camera looks (east).
        val inView = approx("v", 40.0, 100.0)
        // Bearing 200° → 110° to the right: outside the view.
        val outside = approx("o", 40.0, 200.0, Presence.NEEDS_HELP)
        // Within GPS error: direction unknown.
        val close = approx("c", 3.0, 0.0)
        val o = ExplorationModel.overlay(camera, emptyMap(), listOf(inView, outside, close), heading, prefs)
        assertTrue(o.labels.isEmpty(), "approximate ghosts are never drawn as if their spot were known")
        val m = o.horizon.single()
        assertEquals("v", m.id)
        assertTrue(m.x > camera.viewportWidth / 2f)
        assertEquals(camera.viewportHeight / 2f, m.y, 2f) // level camera: the horizon is the middle row
        assertTrue(m.spreadPx > 0f)
        val e = o.edges.single()
        assertEquals("o", e.id)
        assertFalse(e.exact)
        assertTrue(e.x > camera.viewportWidth / 2f)
        assertEquals(listOf("c"), o.closeBy)
        val rv = o.radar.first { it.id == "v" }
        assertEquals(10.0, rv.relativeDeg!!, 1e-6)
        assertTrue(rv.uncertaintyDeg > 10.0)
        assertNull(o.radar.first { it.id == "c" }.relativeDeg)
        assertEquals(6.0, o.radar.first { it.id == "c" }.ringM, 1e-9) // somewhere within the GPS error
        assertTrue(o.headingKnown)
    }

    @Test
    fun withoutACompassOnlyDistancesAreShown() {
        val o = ExplorationModel.overlay(camera, emptyMap(), listOf(approx("v", 40.0, 100.0)), null, prefs)
        assertTrue(o.horizon.isEmpty() && o.edges.isEmpty())
        assertNull(o.radar.single().relativeDeg)
        assertFalse(o.headingKnown)
        // Direction hints off: still on the radar, no marker in the view.
        val off = ExplorationModel.overlay(camera, emptyMap(), listOf(approx("v", 40.0, 100.0)), DeviceHeading(90.0, 10.0, 0), prefs.copy(showApproximate = false))
        assertTrue(off.horizon.isEmpty() && off.edges.isEmpty() && off.radar.size == 1)
    }

    @Test
    fun lookingStraightDownTheTopOfTheScreenIsAhead() {
        val down = SyntheticScene.camera(Vector3(0f, 1.5f, 0f), Vector3(0f, 0f, -0.001f))
        val ahead = card("a", Vector3(0f, 0f, -3f))
        val blip = ExplorationModel.overlay(down, emptyMap(), listOf(exact("a", ahead)), null, prefs).radar.single()
        assertTrue(abs(blip.relativeDeg!!) < 2.0, "ahead (${blip.relativeDeg})")
    }

    @Test
    fun radarMapping() {
        val (x, y) = RadarMath.position(25.0, 90.0, 25.0)
        assertEquals(1f, x, 1e-4f); assertEquals(0f, y, 1e-4f)
        val (x2, y2) = RadarMath.position(100.0, 0.0, 25.0) // beyond range: on the rim, straight up
        assertEquals(0f, x2, 1e-4f); assertEquals(-1f, y2, 1e-4f)
        assertEquals(0.5f, RadarMath.ring(6.25, 25.0), 1e-4f) // square-root scale
        assertEquals(10.0, RadarMath.rangeFor(listOf(3.0, 5.0)))
        assertEquals(5.0, RadarMath.rangeFor(listOf(2.0, 2.1)))
        assertEquals(50.0, RadarMath.rangeFor(listOf(3.0, 40.0)))
        assertEquals(500.0, RadarMath.rangeFor(listOf(2_000.0)))
        assertEquals(25.0, RadarMath.rangeFor(emptyList()))
    }
}

class ArMotionTest {
    private val node = ArNode("n", ArVisual.Reticle(true), null, SpatialTransform(), motion = NodeMotion.HOVER)

    @Test
    fun hoverIsSmallSlowAndStopsWhenAnimationsAreOff() {
        val samples = (0 until 200).map { ArMotion.hoverOffsetM(node, it * 50L, animate = true) }
        assertTrue(samples.all { it in 0f..ArMotion.HOVER_AMPLITUDE_M * 1.0001f })
        assertTrue(samples.max() - samples.min() > ArMotion.HOVER_AMPLITUDE_M * 0.9f, "it does move")
        // Slow: at most ~1.5 mm per 50 ms frame step.
        assertTrue(samples.zipWithNext().all { (a, b) -> abs(a - b) < 0.0015f })
        assertEquals(0f, ArMotion.hoverOffsetM(node, 1234, animate = false))
        assertEquals(0f, ArMotion.hoverOffsetM(node.copy(motion = NodeMotion.STILL), 1234, animate = true))
        assertEquals(0f, ArMotion.hoverOffsetM(node.copy(ghosted = true), 1234, animate = true))
        assertTrue(ArMotion.phaseOf("a") != ArMotion.phaseOf("b"))
    }

    @Test
    fun entranceAndSelectionEaseAndSettle() {
        assertEquals(0f, ArMotion.appear(0, true))
        assertEquals(1f, ArMotion.appear(ArMotion.APPEAR_MS, true))
        val curve = (0..10).map { ArMotion.appear(it * ArMotion.APPEAR_MS / 10, true) }
        assertTrue(curve.zipWithNext().all { (a, b) -> b >= a }, "monotonic")
        assertEquals(1f, ArMotion.appear(0, false))
        assertEquals(1f, ArMotion.selectionScale(null, true))
        assertEquals(1.04f, ArMotion.selectionScale(10_000, true), 1e-6f)
        assertTrue(ArMotion.selectionScale(50, true) in 1f..1.04f)
        assertTrue((0 until 100).map { ArMotion.selectionPulse(it * 37L, true) }.all { it in 0.7f..1f })
        assertEquals(1f, ArMotion.selectionPulse(500, false))
    }

    @Test
    fun waveformBarsFollowTheRecordingAndMoveOnlyWhilePlaying() {
        val levels = List(96) { i -> if (i < 48) 0.1f else 0.9f }
        val still = ArMotion.waveformBars(levels, 24, 0, playing = false, progress = 0f, animate = false)
        assertEquals(24, still.size)
        assertTrue(still.take(12).all { it.height < 0.2f } && still.drop(12).all { it.height > 0.8f })
        assertTrue(still.none { it.played })
        val playing = ArMotion.waveformBars(levels, 24, 1_000, playing = true, progress = 0.5f, animate = true)
        assertEquals(12, playing.count { it.played })
        assertTrue(playing.all { it.height in 0.08f..1f })
        val later = ArMotion.waveformBars(levels, 24, 1_120, playing = true, progress = 0.5f, animate = true)
        assertTrue(playing.zip(later).any { (a, b) -> abs(a.height - b.height) > 0.01f }, "bars move while playing")
        assertEquals(8, ArMotion.waveformBars(emptyList(), 8, 0, false, 0f, false).size)
    }

    @Test
    fun shadowsFallAwayFromTheLight() {
        val overhead = ShadowGeometry.forLight(Vector3(0f, 1f, 0f), 0.2f)
        assertEquals(0f, overhead.offsetX, 1e-6f); assertEquals(0f, overhead.offsetZ, 1e-6f)
        assertEquals(1f, overhead.stretch, 1e-6f)
        // Light from the +x side, 45° up: the shadow moves towards -x, stretched and lighter.
        val side = ShadowGeometry.forLight(Vector3(1f, 1f, 0f), 0.2f)
        assertTrue(side.offsetX < 0f && abs(side.offsetZ) < 1e-6f)
        assertTrue(side.stretch > 1f && side.strength < overhead.strength)
        // Grazing light: capped so the shadow stays under the object.
        val low = ShadowGeometry.forLight(Vector3(1f, 0.1f, 0f), 0.2f)
        assertTrue(abs(low.offsetX) <= 0.6f * 0.2f + 1e-6f)
        // No estimate, or light from below: centred.
        assertEquals(0f, ShadowGeometry.forLight(Vector3(1f, 1f, 0f), 0.2f, valid = false).offsetX)
        assertEquals(0f, ShadowGeometry.forLight(Vector3(1f, -1f, 0f), 0.2f).offsetX)
    }

    @Test
    fun labelsSitAboveTheTopOfCardsAndSolids() {
        val tex = ArTexture("t", 1, 1, IntArray(1))
        val upright = ArNode("u", ArVisual.Card(tex, 0.3f, 0.2f), null, SpatialTransform(Pose(Vector3(0f, 0f, 0f)), scale = Vector3(2f, 2f, 2f), mount = MountStyle.UPRIGHT))
        assertEquals(0.4f + ScenePicker.LABEL_GAP_M, ScenePicker.labelPoint(upright, upright.transform.pose).y, 1e-5f)
        // A card lying flat on a table (its normal up): the label floats above the table, not along it.
        val flat = Pose(Vector3(0f, 0.7f, 0f), Quaternions.axisAngle(Vector3(1f, 0f, 0f), (-PI / 2).toFloat()))
        val lying = ArNode("f", ArVisual.Card(tex, 0.3f, 0.2f), null, SpatialTransform(flat, mount = MountStyle.FLUSH))
        assertTrue(ScenePicker.labelPoint(lying, flat).y > 0.75f)
        assertNotNull(lying)
        val anchor = SpatialAnchorRef(SpatialPlatform.ARCORE, AnchorPersistence.SESSION_ONLY)
        assertNotNull(anchor)
    }
}
