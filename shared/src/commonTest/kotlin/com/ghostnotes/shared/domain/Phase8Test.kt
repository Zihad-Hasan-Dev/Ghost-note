package com.ghostnotes.shared.domain

import com.ghostnotes.shared.domain.creative.AudioPrograms
import com.ghostnotes.shared.domain.creative.BrushEngine
import com.ghostnotes.shared.domain.creative.PixelEffects
import com.ghostnotes.shared.domain.creative.SelectionGeometry
import com.ghostnotes.shared.domain.model.Audio
import com.ghostnotes.shared.domain.model.AudioClip
import com.ghostnotes.shared.domain.model.AudioMarker
import com.ghostnotes.shared.domain.model.BrushKind
import com.ghostnotes.shared.domain.model.BrushTip
import com.ghostnotes.shared.domain.model.CustomBrush
import com.ghostnotes.shared.domain.model.EffectType
import com.ghostnotes.shared.domain.model.LayerEffect
import com.ghostnotes.shared.domain.model.Model3D
import com.ghostnotes.shared.domain.model.ModelPivot
import com.ghostnotes.shared.domain.model.TimeRange
import com.ghostnotes.shared.domain.model3d.ModelBaker
import com.ghostnotes.shared.domain.model3d.ModelFormat
import com.ghostnotes.shared.domain.model3d.ModelImport
import com.ghostnotes.shared.domain.model3d.ModelImportException
import com.ghostnotes.shared.domain.model3d.ModelMeshes
import com.ghostnotes.shared.domain.model3d.ModelPose
import com.ghostnotes.shared.domain.model3d.TextureSampler
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.domain.spatial.GeoFix
import com.ghostnotes.shared.domain.spatial.GeoMath
import com.ghostnotes.shared.domain.trails.CheckinMethod
import com.ghostnotes.shared.domain.trails.GhostTrail
import com.ghostnotes.shared.domain.trails.StopChallenge
import com.ghostnotes.shared.domain.trails.StopDetails
import com.ghostnotes.shared.domain.trails.StopHint
import com.ghostnotes.shared.domain.trails.StopInput
import com.ghostnotes.shared.domain.trails.StopState
import com.ghostnotes.shared.domain.trails.TrailAnswers
import com.ghostnotes.shared.domain.trails.TrailBundle
import com.ghostnotes.shared.domain.trails.TrailCheckin
import com.ghostnotes.shared.domain.trails.TrailCover
import com.ghostnotes.shared.domain.trails.TrailEngine
import com.ghostnotes.shared.domain.trails.TrailInput
import com.ghostnotes.shared.domain.trails.TrailKind
import com.ghostnotes.shared.domain.trails.TrailRun
import com.ghostnotes.shared.domain.trails.TrailSettings
import com.ghostnotes.shared.domain.trails.TrailStop
import com.ghostnotes.shared.domain.trails.Warmth
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class Phase8Test {
    // ───────────────────────────── Trails ─────────────────────────────

    private val home = GeoCoordinate(23.7808, 90.2792)
    private fun at(m: Double, bearing: Double = 0.0) = GeoMath.destination(home, bearing, m)
    private fun fix(c: GeoCoordinate, acc: Double = 4.0) = GeoFix(c, acc, timestampMillis = 1)
    private val t0 = 1_700_000_000_000L

    private fun bundle(kind: TrailKind, settings: TrailSettings = TrailSettings.defaultsFor(kind), stops: List<TrailStop>) =
        TrailBundle(GhostTrail("t", kind, "Hunt", "", TrailCover.Generated(), settings, Instant.fromEpochMilliseconds(t0), Instant.fromEpochMilliseconds(t0)), stops)

    private fun stop(i: Int, c: GeoCoordinate?, details: StopDetails = StopDetails(clue = "clue $i"), radius: Double = 20.0) =
        TrailStop("s$i", "t", i, "Stop $i", null, null, c, radius, details)

    private fun run(started: Long = t0, finished: Long? = null) = TrailRun("r", "t", Instant.fromEpochMilliseconds(started), finished?.let { Instant.fromEpochMilliseconds(it) }, null, 0)
    private fun found(stopId: String, atMs: Long) = TrailCheckin("r", stopId, Instant.fromEpochMilliseconds(atMs), Instant.fromEpochMilliseconds(atMs), CheckinMethod.GPS, 3.0, 0, 0)

    @Test
    fun orderedHuntRevealsOneClueAtATimeAndHidesLocations() {
        val b = bundle(TrailKind.TREASURE_HUNT, stops = listOf(stop(0, at(100.0)), stop(1, at(200.0)), stop(2, at(300.0))))
        val p = TrailEngine.progress(b, run(), emptyList(), fix(home), t0 + 1_000)
        assertEquals(listOf(StopState.OPEN, StopState.LOCKED, StopState.LOCKED), p.stops.map { it.state })
        assertEquals(listOf(true, false, false), p.stops.map { it.clueVisible })
        assertTrue(p.stops.none { it.locationVisible }, "a hunt keeps locations secret")
        assertEquals("s0", p.current?.stop?.id)
        val p2 = TrailEngine.progress(b, run(), listOf(found("s0", t0 + 60_000)), fix(home), t0 + 61_000)
        assertEquals(listOf(StopState.FOUND, StopState.OPEN, StopState.LOCKED), p2.stops.map { it.state })
        assertEquals(listOf(true, true, false), p2.stops.map { it.clueVisible })
        assertTrue(p2.stops[0].locationVisible, "a found stop's location may be shown")
        assertEquals(1, p2.found)
        assertEquals(1f / 3, p2.fraction)
    }

    @Test
    fun trailsShowEverythingAndFreeOrderOpensAll() {
        val b = bundle(TrailKind.TRAIL, TrailSettings(ordered = false), listOf(stop(0, at(100.0)), stop(1, at(10.0))))
        val p = TrailEngine.progress(b, run(), emptyList(), fix(home), t0)
        assertTrue(p.stops.all { it.state == StopState.OPEN && it.clueVisible && it.locationVisible })
        assertEquals("s1", p.current?.stop?.id, "free order: the nearest open stop is current")
    }

    @Test
    fun unlockingUsesTheRadiusPlusHalfTheGpsErrorAndIgnoresBadFixes() {
        val s = stop(0, at(30.0))
        assertFalse(TrailEngine.isAt(s, s.coordinate, fix(home, 4.0)), "30 m away, radius 20 + 2")
        assertTrue(TrailEngine.isAt(s, s.coordinate, fix(home, 24.0)), "radius 20 + 12 covers 30 m")
        assertFalse(TrailEngine.isAt(s, s.coordinate, fix(home, 200.0)), "fixes worse than 100 m never unlock")
        assertEquals(20.0 + 25.0, TrailEngine.reachM(s, fix(home, 90.0)), "the bonus is capped at 25 m")
        assertFalse(TrailEngine.isAt(stop(1, null), null, fix(home)), "no location, no GPS unlock")
        val p = TrailEngine.progress(bundle(TrailKind.TRAIL, stops = listOf(stop(0, at(5.0)))), run(), emptyList(), fix(home), t0)
        assertTrue(p.stops[0].inRange)
        assertEquals(5.0, p.stops[0].distanceM!!, 0.1)
    }

    @Test
    fun hintsWaitAfterTheStopOpens() {
        val hinted = StopDetails(clue = "c", hint = StopHint(text = "under the bench", availableAfterMinutes = 5))
        val b = bundle(TrailKind.TREASURE_HUNT, stops = listOf(stop(0, at(10.0)), stop(1, at(20.0), hinted)))
        val p = TrailEngine.progress(b, run(), listOf(found("s0", t0 + 60_000)), null, t0 + 120_000)
        assertEquals(4 * 60_000L, p.stops[1].hintAvailableInMs, "five minutes from when stop 0 was found")
        val later = TrailEngine.progress(b, run(), listOf(found("s0", t0 + 60_000)), null, t0 + 600_000)
        assertEquals(0L, later.stops[1].hintAvailableInMs)
        assertNull(p.stops[0].hintAvailableInMs, "no hint, nothing to wait for")
    }

    @Test
    fun completionElapsedTimeAndStats() {
        val b = bundle(TrailKind.TRAIL, stops = listOf(stop(0, at(10.0)), stop(1, at(20.0))))
        val done = listOf(found("s0", t0 + 1_000), found("s1", t0 + 90_000))
        val p = TrailEngine.progress(b, run(finished = t0 + 90_000), done, null, t0 + 999_999)
        assertTrue(p.complete)
        assertNull(p.current)
        assertEquals(90_000L, p.elapsedMs, "a finished run's time is fixed")
        val runs = listOf(
            TrailRun("a", "t", Instant.fromEpochMilliseconds(t0), Instant.fromEpochMilliseconds(t0 + 90_000), null, 2),
            TrailRun("b", "t", Instant.fromEpochMilliseconds(t0 + 1_000_000), Instant.fromEpochMilliseconds(t0 + 1_060_000), null, 0),
            TrailRun("c", "t", Instant.fromEpochMilliseconds(t0 + 2_000_000), null, null, 0),
            TrailRun("x", "other", Instant.fromEpochMilliseconds(t0), Instant.fromEpochMilliseconds(t0 + 1), null, 0),
        )
        val stats = TrailEngine.stats("t", runs, emptyList())
        assertEquals(3, stats.runs)
        assertEquals(2, stats.completedRuns)
        assertEquals(60_000L, stats.bestTimeMs, "a replay can beat the first time")
        assertEquals("c", stats.activeRun?.id)
        assertEquals(0, stats.bestHints)
    }

    @Test
    fun warmthAndTrend() {
        assertEquals(Warmth.BURNING, TrailEngine.warmth(20.0, 22.0))
        assertEquals(Warmth.HOT, TrailEngine.warmth(45.0, 22.0))
        assertEquals(Warmth.WARM, TrailEngine.warmth(120.0, 22.0))
        assertEquals(Warmth.COOL, TrailEngine.warmth(300.0, 22.0))
        assertEquals(Warmth.COLD, TrailEngine.warmth(1_000.0, 22.0))
        assertEquals(Warmth.FREEZING, TrailEngine.warmth(5_000.0, 22.0))
        assertEquals(1, TrailEngine.trend(100.0, 80.0, 5.0))
        assertEquals(-1, TrailEngine.trend(80.0, 100.0, 5.0))
        assertEquals(0, TrailEngine.trend(100.0, 98.0, 5.0), "GPS jitter is not a trend")
        assertEquals(0, TrailEngine.trend(null, 50.0, 5.0))
    }

    @Test
    fun playIssuesAndValidation() {
        val riddle = TrailAnswers.riddle("What has keys but no locks?", listOf("A piano"), salt = "s")
        val b = bundle(
            TrailKind.TREASURE_HUNT,
            stops = listOf(
                stop(0, null),
                TrailStop("s1", "t", 1, "Find", "ghost-1", null, at(5.0), 20.0, StopDetails(challenge = StopChallenge.FindInAr())),
                stop(2, at(5.0), StopDetails(challenge = riddle)),
            ),
        )
        val issues = TrailEngine.playIssues(b) { false }
        assertEquals(2, issues.size)
        assertTrue(issues[0].message.contains("no location"))
        assertTrue(issues[1].message.contains("not placed in AR"))
        assertTrue(TrailEngine.playIssues(bundle(TrailKind.TRAIL, stops = emptyList())).single().message.contains("at least one stop"))
        assertEquals("Give it a title", TrailEngine.validateTrail(TrailInput(TrailKind.TRAIL, " ")))
        assertNull(TrailEngine.validateTrail(TrailInput(TrailKind.TRAIL, "Morning walk")))
        assertNotNull(TrailEngine.validateStop(StopInput("A", radiusM = 2.0)))
        assertNotNull(TrailEngine.validateStop(StopInput("A", details = StopDetails(challenge = StopChallenge.Riddle("?", "s", emptyList())))))
        assertNotNull(TrailEngine.validateStop(StopInput("A", details = StopDetails(challenge = StopChallenge.Task(" ")))))
        assertNull(TrailEngine.validateStop(StopInput("A", details = StopDetails(challenge = riddle))))
    }

    @Test
    fun riddleAnswersAreHashedAndForgiving() {
        val r = TrailAnswers.riddle("Name the tree", listOf("Banyan", "the banyan tree"), salt = "salt-1")
        assertEquals(2, r.answerHashes.size)
        assertTrue(r.answerHashes.none { it.contains("banyan", ignoreCase = true) }, "only fingerprints are stored")
        assertTrue(TrailAnswers.check(r, "banyan"))
        assertTrue(TrailAnswers.check(r, "  BANYAN!  "))
        assertTrue(TrailAnswers.check(r, "The   Banyan Tree."))
        assertFalse(TrailAnswers.check(r, "oak"))
        assertFalse(TrailAnswers.check(r, "   "))
        assertEquals("cafe creme", TrailAnswers.normalize("Café-Crème"))
        val other = TrailAnswers.riddle("Name the tree", listOf("Banyan"), salt = "salt-2")
        assertTrue(other.answerHashes.single() !in r.answerHashes, "a different salt gives a different fingerprint")
    }

    // ───────────────────────────── Drawing ─────────────────────────────

    private fun line(len: Float, steps: Int = 20) = (0..steps).flatMap { i -> listOf(i * len / steps, 50f, 1f) }

    @Test
    fun stampBrushesAreDeterministicAndSpacedBySize() {
        val b = CustomBrush(tip = BrushTip.ROUND, spacing = 0.5f, pressureSize = 0f)
        val s1 = BrushEngine.stamps(line(200f), b, 20f, seed = 7)
        val s2 = BrushEngine.stamps(line(200f), b, 20f, seed = 7)
        assertEquals(s1, s2, "the same stroke always gives the same stamps")
        assertEquals(21, s1.size, "200 px at a 10 px step: 21 stamps")
        assertTrue(s1.all { it.size == 20f && it.y == 50f })
        val scattered = BrushEngine.stamps(line(200f), b.copy(scatter = 1f, sizeJitter = 0.5f), 20f, seed = 7)
        assertTrue(scattered.any { abs(it.y - 50f) > 1f } && scattered.any { it.size < 20f })
        val tapered = BrushEngine.stamps(line(200f), b.copy(taper = 0.3f), 20f, seed = 1)
        assertTrue(tapered.first().size < tapered[tapered.size / 2].size && tapered.last().size < tapered[tapered.size / 2].size)
        val capped = BrushEngine.stamps(line(100_000f, 100), b.copy(spacing = 0.05f), 10f, seed = 1, maxStamps = 500)
        assertTrue(capped.size <= 500)
        assertEquals(1, BrushEngine.stamps(listOf(5f, 5f, 1f), b, 10f, 1).size, "a tap is one dab")
        assertNotNull(BrushEngine.preset(BrushKind.WATERCOLOR))
        assertNull(BrushEngine.preset(BrushKind.PEN))
        assertTrue(BrushEngine.isStampBrush(BrushKind.CUSTOM) && BrushEngine.isStampBrush(BrushKind.SPARKLE) && !BrushEngine.isStampBrush(BrushKind.MARKER))
    }

    @Test
    fun hueShiftKeepsAlphaAndWraps() {
        val red = 0x80FF0000
        assertEquals(red, BrushEngine.shiftHue(red, 0f))
        val green = BrushEngine.shiftHue(red, 1f / 3f)
        assertEquals(0x80L, green ushr 24)
        assertEquals(0x00FF00L, green and 0xFFFFFF, "a third of the wheel turns red into green")
        assertEquals(BrushEngine.shiftHue(red, 1f / 3f), BrushEngine.shiftHue(red, -2f / 3f))
    }

    @Test
    fun selectionGeometry() {
        val sq = SelectionGeometry.rect(10f, 10f, 0f, 0f)
        assertEquals(listOf(0f, 0f, 10f, 0f, 10f, 10f, 0f, 10f), sq)
        assertEquals(100f, SelectionGeometry.area(sq))
        assertTrue(SelectionGeometry.contains(sq, 5f, 5f))
        assertFalse(SelectionGeometry.contains(sq, 15f, 5f))
        val tri = listOf(0f, 0f, 10f, 0f, 0f, 10f)
        assertTrue(SelectionGeometry.contains(tri, 2f, 2f) && !SelectionGeometry.contains(tri, 8f, 8f))
        assertFalse(SelectionGeometry.isUsable(listOf(0f, 0f, 1f, 1f)))
        val moved = SelectionGeometry.transformed(sq, 5f, 0f, 2f, 0f, false)
        listOf(0f, -5f, 20f, -5f, 20f, 15f, 0f, 15f).zip(moved).forEach { (e, a) -> assertEquals(e, a, 1e-4f) }
        val rotated = SelectionGeometry.transformed(sq, 0f, 0f, 1f, 90f, false)
        assertEquals(10f, rotated[0], 0.001f)
        assertEquals(0f, rotated[1], 0.001f)
        val dense = (0 until 100).flatMap { listOf(it * 0.5f, 0f) }
        assertTrue(SelectionGeometry.simplify(dense, 2f).size < dense.size / 3)
    }

    private fun solid(w: Int, h: Int, argb: Int) = IntArray(w * h) { argb }

    @Test
    fun pixelEffects() {
        // A white square in the middle of a transparent 20×20 image.
        val w = 20; val h = 20
        val img = IntArray(w * h) { i -> val x = i % w; val y = i / w; if (x in 5..14 && y in 5..14) 0xFFFFFFFF.toInt() else 0 }
        val blurred = PixelEffects.blur(img, w, h, 4)
        assertTrue(((blurred[0 * w + 0] ushr 24) and 0xFF) < ((blurred[10 * w + 10] ushr 24) and 0xFF))
        assertTrue(((blurred[4 * w + 10] ushr 24) and 0xFF) in 1..254, "the edge is soft")
        assertEquals(0xFF, (blurred[4 * w + 10] ushr 16) and 0xFF, "transparent neighbours do not darken white")
        val shadow = PixelEffects.shadow(img, w, h, 0, 4, 4, 0xFF000000, 1f)
        assertEquals(0xFF000000.toInt(), shadow[17 * w + 17], "the shadow is offset by (4, 4)")
        assertEquals(0xFFFFFFFF.toInt(), shadow[10 * w + 10], "the layer stays on top")
        val inverted = PixelEffects.apply(solid(2, 2, 0xFF102030.toInt()), 2, 2, listOf(LayerEffect(EffectType.INVERT, amount = 1f)))
        assertEquals(0xFFEFDFCF.toInt(), inverted[0])
        val gray = PixelEffects.apply(solid(1, 1, 0xFFFF0000.toInt()), 1, 1, listOf(LayerEffect(EffectType.GRAYSCALE, amount = 1f)))
        assertEquals((gray[0] ushr 16) and 0xFF, gray[0] and 0xFF)
        val gradient = IntArray(16) { i -> (0xFF shl 24) or ((i * 16) shl 16) }
        val pix = PixelEffects.pixelate(gradient, 4, 4, 2)
        assertEquals(pix[0], pix[1]); assertEquals(pix[0], pix[4]); assertEquals(pix[0], pix[5])
        val post = PixelEffects.posterize(IntArray(256) { (0xFF shl 24) or (it shl 16) }, 2)
        assertEquals(setOf(0, 255), post.map { (it ushr 16) and 0xFF }.toSet())
        val n1 = PixelEffects.noise(solid(4, 4, 0xFF808080.toInt()), 0.5f, 3)
        assertContentEquals(n1, PixelEffects.noise(solid(4, 4, 0xFF808080.toInt()), 0.5f, 3), "grain is deterministic")
        assertTrue(n1.toSet().size > 1)
        val disabled = PixelEffects.apply(solid(1, 1, 0xFF102030.toInt()), 1, 1, listOf(LayerEffect(EffectType.INVERT, enabled = false)))
        assertEquals(0xFF102030.toInt(), disabled[0])
        val vig = PixelEffects.vignette(solid(9, 9, 0xFFFFFFFF.toInt()), 9, 9, 1f)
        assertTrue((vig[0] and 0xFF) < (vig[4 * 9 + 4] and 0xFF), "corners darker than the centre")
    }

    // ───────────────────────────── Audio ─────────────────────────────

    private fun clip(id: String, dur: Long, trim: Pair<Long, Long> = 0L to dur, cuts: List<TimeRange> = emptyList(), gain: Float = 1f, fin: Long = 0, fout: Long = 0) =
        AudioClip(id, "asset-$id", "audio/mp4", dur, "Clip $id", trim.first, trim.second, cuts, gain, fin, fout, waveform = List(100) { it / 100f })

    @Test
    fun editListsBecomeSegmentsInProgramTime() {
        val a = clip("a", 10_000, 1_000L to 9_000L, cuts = listOf(TimeRange(3_000, 4_000), TimeRange(3_500, 5_000)))
        assertEquals(listOf(TimeRange(1_000, 3_000), TimeRange(5_000, 9_000)), AudioPrograms.keptRanges(a), "overlapping cuts merge")
        assertEquals(6_000L, AudioPrograms.clipLengthMs(a))
        val b = clip("b", 2_000)
        val audio = AudioPrograms.compose(listOf(a, b), emptyList(), 1f, false)
        val segs = AudioPrograms.segments(audio)
        assertEquals(3, segs.size)
        assertEquals(listOf(0L, 2_000L, 6_000L), segs.map { it.programStartMs })
        assertEquals(8_000L, AudioPrograms.totalMs(audio))
        assertEquals(1, AudioPrograms.locate(segs, 2_500))
        assertEquals(2, AudioPrograms.locate(segs, 99_999))
        assertEquals(5_500L, AudioPrograms.programToClip(listOf(a, b), 0, 2_500))
        assertNull(AudioPrograms.programToClip(listOf(a, b), 0, 7_000), "that moment is in clip b")
        assertEquals(1_000L, AudioPrograms.programToClip(listOf(a, b), 1, 7_000))
        assertEquals(100, AudioPrograms.overview(audio, 100).size)
    }

    @Test
    fun fadesGainSplitAndCut() {
        val c = clip("a", 10_000, gain = 0.5f, fin = 2_000, fout = 1_000)
        val clips = listOf(c)
        assertEquals(0f, AudioPrograms.volumeAt(clips, 0, 0))
        assertEquals(0.25f, AudioPrograms.volumeAt(clips, 0, 1_000), 0.001f)
        assertEquals(0.5f, AudioPrograms.volumeAt(clips, 0, 5_000), 0.001f)
        assertEquals(0.25f, AudioPrograms.volumeAt(clips, 0, 9_500), 0.001f)
        val (first, second) = AudioPrograms.split(clip("a", 10_000, cuts = listOf(TimeRange(4_000, 6_000))), 5_000, "b")!!
        assertEquals(5_000L, first.trimEndMs); assertEquals(5_000L, second.trimStartMs)
        assertEquals(listOf(TimeRange(4_000, 5_000)), first.cuts); assertEquals(listOf(TimeRange(5_000, 6_000)), second.cuts)
        assertEquals("b", second.id)
        assertEquals(10_000L - 2_000L, AudioPrograms.clipLengthMs(first) + AudioPrograms.clipLengthMs(second), "split loses nothing")
        assertNull(AudioPrograms.split(c, 50, "x"), "too close to the start")
        val cut = AudioPrograms.cut(c, TimeRange(2_000, 3_000))!!
        assertEquals(9_000L, AudioPrograms.clipLengthMs(cut))
        assertNull(AudioPrograms.cut(clip("s", 500), TimeRange(0, 400)), "a cut may not leave less than the minimum")
    }

    @Test
    fun audioValidationAndCompatibility() {
        val good = AudioPrograms.compose(listOf(clip("a", 5_000), clip("b", 3_000)), listOf(AudioMarker("m", 6_000, "bird")), 1.5f, true)
        assertNull(AudioPrograms.validate(good))
        assertEquals("asset-a", good.audioAssetId, "the top-level recording is the first clip, for older views")
        assertEquals(setOf("asset-a", "asset-b"), good.mediaIds)
        assertEquals(setOf("x", "asset-b"), (good.remapMedia(mapOf("asset-a" to "x")) as Audio).mediaIds)
        assertNotNull(AudioPrograms.validate(good.copy(speed = 3f)))
        assertNotNull(AudioPrograms.validate(good.copy(markers = listOf(AudioMarker("m", 99_000, "late")))))
        assertNotNull(AudioPrograms.validate(good.copy(clips = good.clips.map { it.copy(gain = 2f) })))
        assertNotNull(AudioPrograms.validate(good.copy(clips = listOf(clip("a", 1_000, cuts = listOf(TimeRange(0, 900)))))))
        // A Phase 2 recording is one clip.
        val legacy = Audio("old", "audio/mp4", 4_000, 500, 3_500, List(10) { 0.5f })
        assertEquals(3_000L, AudioPrograms.totalMs(legacy))
        assertEquals(1, legacy.allClips.size)
        assertNull(AudioPrograms.validate(legacy))
    }

    // ───────────────────────────── 3D models ─────────────────────────────

    @Test
    fun importsAGlbWithNodesColoursAndTextures() {
        val m = ModelImport.parse("cube.glb", TestModels.cubeGlb())
        assertEquals(ModelFormat.GLB, m.format)
        assertEquals(12, m.triangleCount)
        assertEquals(8, m.vertexCount)
        val xs = (0 until 8).map { m.meshes[0].positions[it * 3] }
        assertEquals(4f, xs.min(), 1e-5f, "the node translation (5, 0, 0) is applied")
        val ys = (0 until 8).map { m.meshes[0].positions[it * 3 + 1] }
        assertEquals(4f, ys.max() - ys.min(), 1e-5f, "the node scale (1, 2, 1) is applied")
        assertEquals(1, m.materials.size)
        assertEquals(0, m.materials[0].texture)
        val sampler = TextureSampler { _, u, _ -> floatArrayOf(u, 1f, 1f) }
        val baked = ModelBaker.bake(m, sampler)
        val b = ModelBaker.bounds(baked.mesh.vertices)
        assertEquals(1f, b[4] - b[1], 1e-5f, "normalised: the largest side is 1")
        assertEquals(0.5f, b[3] - b[0], 1e-5f, "proportions are kept")
        assertEquals(0f, (b[0] + b[3]) / 2, 1e-5f, "centred")
        assertEquals(12 * 9, baked.cornerColors.size)
        // Material (0.5, 1, 1) × vertex colour (1, 0.5, 1) × texture (u, 1, 1).
        assertTrue(baked.cornerColors.withIndex().filter { it.index % 3 == 1 }.all { abs(it.value - 0.5f) < 1e-5f })
        assertTrue(baked.cornerColors.withIndex().filter { it.index % 3 == 0 }.all { it.value <= 0.5f })
    }

    @Test
    fun importsEmbeddedGltfAndObj() {
        val g = ModelImport.parse("tri.gltf", TestModels.triangleGltf().encodeToByteArray())
        assertEquals(ModelFormat.GLTF, g.format)
        assertEquals(1, g.triangleCount)
        val obj = """
            # a quad and a triangle, negative indices, vertex colours
            v 0 0 0 1 0 0
            v 1 0 0 0 1 0
            v 1 1 0 0 0 1
            v 0 1 0 1 1 1
            usemtl Stone
            f 1 2 3 4
            usemtl Moss
            f -4 -2 -1
        """.trimIndent()
        val o = ModelImport.parse("thing.obj", obj.encodeToByteArray())
        assertEquals(ModelFormat.OBJ, o.format)
        assertEquals(3, o.triangleCount, "a quad is two triangles")
        assertEquals(listOf("Stone", "Moss"), o.materials.map { it.name })
        assertNotNull(o.meshes[0].colors)
        assertTrue(o.warnings.any { it.contains(".mtl") })
    }

    @Test
    fun refusesWhatItCannotShow() {
        fun fails(name: String, bytes: ByteArray, expect: String) {
            val e = assertFailsWith<ModelImportException> { ModelImport.parse(name, bytes) }
            assertTrue(e.message!!.contains(expect, ignoreCase = true), "\"${e.message}\" should mention $expect")
        }
        fails("x.txt", "hello".encodeToByteArray(), "not a supported")
        fails("x.glb", ByteArray(0), "empty")
        fails("d.gltf", """{"asset":{"version":"2.0"},"extensionsRequired":["KHR_draco_mesh_compression"]}""".encodeToByteArray(), "compressed")
        fails("e.gltf", """{"asset":{"version":"2.0"},"buffers":[{"uri":"mesh.bin","byteLength":12}]}""".encodeToByteArray(), "separate file")
        fails("v1.gltf", """{"asset":{"version":"1.0"}}""".encodeToByteArray(), "2.0")
        fails("empty.obj", "v 0 0 0".encodeToByteArray(), "no triangles")
        fails("bad.obj", "v 0 0 0\nf 1 2 3".encodeToByteArray(), "missing vertex")
        val big = buildString { append("v 0 0 0\nv 1 0 0\nv 0 1 0\n"); repeat(ModelImport.MAX_TRIANGLES + 1) { append("f 1 2 3\n") } }
        fails("big.obj", big.encodeToByteArray(), "triangles")
    }

    @Test
    fun posingOrientsPivotsAndLifts() {
        val m = ModelImport.parse("cube.glb", TestModels.cubeGlb())
        val baked = ModelBaker.bake(m)
        val base = Model3D(modelId = "x", sizeCm = 40f)
        val rest = ModelBaker.bounds(ModelPose.apply(baked.mesh, base, primitive = false).vertices)
        assertEquals(-0.5f, rest[1], 1e-5f, "rests on its base: the lowest point is on the surface")
        val centred = ModelBaker.bounds(ModelPose.apply(baked.mesh, base.copy(pivot = ModelPivot.CENTER), primitive = false).vertices)
        assertEquals(-0.5f, (centred[1] + centred[4]) / 2f, 1e-5f, "centre on the surface")
        val lifted = ModelBaker.bounds(ModelPose.apply(baked.mesh, base.copy(liftCm = 10f), primitive = false).vertices)
        assertEquals(-0.5f + 0.25f, lifted[1], 1e-5f, "10 cm of a 40 cm unit")
        val tipped = ModelBaker.bounds(ModelPose.apply(baked.mesh, base.copy(quarterTurnsX = 1), primitive = false).vertices)
        assertEquals(1f, tipped[5] - tipped[2], 1e-5f, "tipped forward: the tall side now points along z")
        assertTrue(ModelPose.isIdentity(Model3D()))
        val prim = ModelMeshes.primitive(Model3D(liftCm = 6f, sizeCm = 30f))
        assertTrue(prim.key.startsWith("primitive:"))
        val plain = ModelMeshes.shade(Model3D(modelId = "x", useModelColors = false, color = 0xFF8EB89D), baked.cornerColors)
        assertEquals(0x8E / 255f, plain[0], 1e-5f)
        val tinted = ModelMeshes.shade(Model3D(modelId = "x", tintStrength = 1f, color = 0xFFFF0000), FloatArray(9) { 0.5f })
        assertEquals(0f, tinted[1], 1e-5f, "a full red tint removes green")
        val mesh = ModelMeshes.imported(base, baked)
        assertEquals(12 * 9, mesh.colors!!.size, "AR gets a colour per corner")
        assertEquals(36, mesh.vertexCount)
    }
}

/** Small glTF files built byte by byte, so the parser is tested on real binary layouts. */
object TestModels {
    private fun le32(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
    private fun floats(vararg f: Float) = f.flatMap { le32(it.toRawBits()).toList() }.toByteArray()
    private fun shorts(vararg s: Int) = s.flatMap { listOf(it.toByte(), (it shr 8).toByte()) }.toByteArray()

    /** A 2 m cube under a node translated by (5, 0, 0) and scaled (1, 2, 1), with vertex colours, uvs and a texture. */
    fun cubeGlb(): ByteArray {
        val p = floats(-1f, -1f, -1f, 1f, -1f, -1f, 1f, 1f, -1f, -1f, 1f, -1f, -1f, -1f, 1f, 1f, -1f, 1f, 1f, 1f, 1f, -1f, 1f, 1f)
        val c = floats(*FloatArray(24) { if (it % 3 == 1) 0.5f else 1f })
        val uv = floats(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f, 0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f)
        val idx = shorts(0, 1, 2, 0, 2, 3, 4, 6, 5, 4, 7, 6, 0, 4, 5, 0, 5, 1, 1, 5, 6, 1, 6, 2, 2, 6, 7, 2, 7, 3, 3, 7, 4, 3, 4, 0)
        val image = byteArrayOf(1, 2, 3, 4)
        val bin = p + c + uv + idx + image
        val o1 = p.size; val o2 = o1 + c.size; val o3 = o2 + uv.size; val o4 = o3 + idx.size
        val json = """{"asset":{"version":"2.0"},"scene":0,"scenes":[{"nodes":[0]}],
            "nodes":[{"mesh":0,"translation":[5,0,0],"scale":[1,2,1]}],
            "meshes":[{"primitives":[{"attributes":{"POSITION":0,"COLOR_0":1,"TEXCOORD_0":2},"indices":3,"material":0}]}],
            "materials":[{"pbrMetallicRoughness":{"baseColorFactor":[0.5,1,1,1],"baseColorTexture":{"index":0}}}],
            "textures":[{"source":0}],"images":[{"bufferView":4,"mimeType":"image/png"}],
            "buffers":[{"byteLength":${bin.size}}],
            "bufferViews":[{"buffer":0,"byteOffset":0,"byteLength":${p.size}},{"buffer":0,"byteOffset":$o1,"byteLength":${c.size}},
              {"buffer":0,"byteOffset":$o2,"byteLength":${uv.size}},{"buffer":0,"byteOffset":$o3,"byteLength":${idx.size}},{"buffer":0,"byteOffset":$o4,"byteLength":${image.size}}],
            "accessors":[{"bufferView":0,"componentType":5126,"count":8,"type":"VEC3"},{"bufferView":1,"componentType":5126,"count":8,"type":"VEC3"},
              {"bufferView":2,"componentType":5126,"count":8,"type":"VEC2"},{"bufferView":3,"componentType":5123,"count":36,"type":"SCALAR"}]}"""
        return glb(json, bin)
    }

    fun glb(json: String, bin: ByteArray): ByteArray {
        var j = json.encodeToByteArray()
        while (j.size % 4 != 0) j += ' '.code.toByte()
        var b = bin
        while (b.size % 4 != 0) b += 0
        val total = 12 + 8 + j.size + 8 + b.size
        return "glTF".encodeToByteArray() + le32(2) + le32(total) + le32(j.size) + le32(0x4E4F534A) + j + le32(b.size) + le32(0x004E4942) + b
    }

    @OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
    fun triangleGltf(): String {
        val bin = floats(0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f)
        val uri = "data:application/octet-stream;base64," + kotlin.io.encoding.Base64.encode(bin)
        return """{"asset":{"version":"2.0"},"meshes":[{"primitives":[{"attributes":{"POSITION":0}}]}],"nodes":[{"mesh":0}],
            "buffers":[{"uri":"$uri","byteLength":36}],"bufferViews":[{"buffer":0,"byteLength":36}],
            "accessors":[{"bufferView":0,"componentType":5126,"count":3,"type":"VEC3"}]}"""
    }
}
