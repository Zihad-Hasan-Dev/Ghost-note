package com.ghostnotes.shared.domain

import com.ghostnotes.shared.core.DevicePerformance
import com.ghostnotes.shared.core.DeviceTraits
import com.ghostnotes.shared.core.MemoryPressure
import com.ghostnotes.shared.core.MotionPolicy
import com.ghostnotes.shared.core.PerformanceTier
import com.ghostnotes.shared.core.SizedLruCache
import com.ghostnotes.shared.core.TrimLevel
import com.ghostnotes.shared.domain.creative.Mesh
import com.ghostnotes.shared.domain.model3d.BakedModel
import com.ghostnotes.shared.domain.model3d.MeshSimplifier
import com.ghostnotes.shared.domain.model3d.ModelBaker
import com.ghostnotes.shared.domain.model3d.ModelImport
import com.ghostnotes.shared.domain.model3d.ModelImportException
import com.ghostnotes.shared.domain.spatial.Axes
import com.ghostnotes.shared.domain.spatial.Mat4
import com.ghostnotes.shared.domain.spatial.Pose
import com.ghostnotes.shared.domain.spatial.Quaternions
import com.ghostnotes.shared.domain.spatial.Vector3
import com.ghostnotes.shared.domain.spatial.angleTo
import com.ghostnotes.shared.domain.spatial.distanceTo
import com.ghostnotes.shared.domain.spatial.ar.ArIdlePolicy
import com.ghostnotes.shared.domain.spatial.ar.CameraConfigChooser
import com.ghostnotes.shared.domain.spatial.ar.CameraOption
import com.ghostnotes.shared.domain.spatial.ar.DepthOcclusion
import com.ghostnotes.shared.domain.spatial.ar.LightEstimate
import com.ghostnotes.shared.domain.spatial.ar.LightSmoother
import com.ghostnotes.shared.domain.spatial.ar.SightingStabilizer
import kotlin.math.abs
import kotlin.math.max
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Phase 10: device tiers, caches and memory pressure, battery policy, media compression, 3D detail and AR refinements. */
class Phase10Test {

    // ───────────── Device tiers ─────────────

    @Test
    fun devicesAreTieredFromMemoryHeapAndCores() {
        assertEquals(PerformanceTier.LOW, DevicePerformance.tier(DeviceTraits(8_000, 512, 8, lowRamDevice = true)), "Android Go")
        assertEquals(PerformanceTier.LOW, DevicePerformance.tier(DeviceTraits(2_900, 256, 8)), "under 3.5 GB")
        assertEquals(PerformanceTier.LOW, DevicePerformance.tier(DeviceTraits(4_000, 128, 8)), "small heap")
        assertEquals(PerformanceTier.LOW, DevicePerformance.tier(DeviceTraits(4_000, 256, 4)), "four cores")
        assertEquals(PerformanceTier.STANDARD, DevicePerformance.tier(DeviceTraits(6_000, 256, 8)))
        assertEquals(PerformanceTier.HIGH, DevicePerformance.tier(DeviceTraits(12_000, 512, 8)))
        assertEquals(PerformanceTier.HIGH, DevicePerformance.tier(DeviceTraits(8_000, 0, 6).copy(cpuCores = 0)), "iOS-style: no heap class, unknown cores")
        assertEquals(PerformanceTier.STANDARD, DevicePerformance.tier(DeviceTraits()), "nothing known")
    }

    @Test
    fun budgetsShrinkOnWeakDevicesAndNeverExceedAnEighthOfTheHeap() {
        val low = DevicePerformance.budget(DeviceTraits(2_000, 128, 4))
        val std = DevicePerformance.budget(DeviceTraits(6_000, 256, 8))
        val high = DevicePerformance.budget(DeviceTraits(12_000, 512, 8))
        assertTrue(low.imageCacheBytes < std.imageCacheBytes && std.imageCacheBytes < high.imageCacheBytes)
        assertTrue(low.modelTriangles < std.modelTriangles && std.modelTriangles < high.modelTriangles)
        assertEquals(0, low.msaaSamples, "no MSAA on weak GPUs")
        assertEquals(512, low.arTextureMaxPx)
        assertTrue(std.imageCacheBytes <= 256L * 1_048_576 / 8)
        // A big phone with a small heap class keeps pictures under an eighth of it.
        val capped = DevicePerformance.budget(DeviceTraits(12_000, 256, 8))
        assertEquals(32L * 1_048_576, capped.imageCacheBytes)
    }

    // ───────────── Caches and memory pressure ─────────────

    @Test
    fun sizedCacheIsBoundedByBytesAndEvictsTheLeastRecentlyUsed() {
        val c = SizedLruCache<String, ByteArray>(100) { it.size.toLong() }
        c.put("a", ByteArray(40)); c.put("b", ByteArray(40))
        assertNotNull(c["a"]) // a is now the most recent
        c.put("c", ByteArray(40)) // 120 > 100: b (least recent) goes
        assertNull(c["b"])
        assertNotNull(c["a"]); assertNotNull(c["c"])
        assertEquals(80, c.size)
        c.put("huge", ByteArray(101))
        assertNull(c["huge"], "a value larger than the budget is not kept")
        assertEquals(2, c.count)
        c.put("a", ByteArray(10))
        assertEquals(50, c.size, "replacing a value counts its new size only")
    }

    @Test
    fun trimLevelsHalveQuarterOrEmpty() {
        fun filled() = SizedLruCache<Int, ByteArray>(100) { it.size.toLong() }.apply { repeat(10) { put(it, ByteArray(10)) } }
        assertEquals(50, filled().apply { trim(TrimLevel.BACKGROUND) }.size)
        assertEquals(20, filled().apply { trim(TrimLevel.MODERATE) }.size)
        assertEquals(0, filled().apply { trim(TrimLevel.CRITICAL) }.size)
        // The newest entries survive a partial trim.
        assertNotNull(filled().apply { trim(TrimLevel.MODERATE) }[9])
    }

    @Test
    fun memoryPressureReachesEveryCacheEvenWhenOneFails() {
        val p = MemoryPressure()
        val seen = ArrayList<String>()
        p.register("a") { seen += "a:$it" }
        p.register("broken") { error("boom") }
        p.register("b") { seen += "b:$it" }
        p.trim(TrimLevel.CRITICAL)
        assertEquals(listOf("a:CRITICAL", "b:CRITICAL"), seen)
        assertEquals(TrimLevel.CRITICAL, p.lastLevel.value)
        p.unregister("a")
        p.trim(TrimLevel.BACKGROUND)
        assertEquals("b:BACKGROUND", seen.last())
        assertEquals(setOf("broken", "b"), p.registered)
    }

    @Test
    fun androidTrimLevelsMapToThreeSteps() {
        assertEquals(TrimLevel.CRITICAL, MemoryPressure.fromAndroidLevel(80)) // COMPLETE
        assertEquals(TrimLevel.MODERATE, MemoryPressure.fromAndroidLevel(60)) // MODERATE
        assertEquals(TrimLevel.BACKGROUND, MemoryPressure.fromAndroidLevel(40)) // BACKGROUND
        assertEquals(TrimLevel.BACKGROUND, MemoryPressure.fromAndroidLevel(20)) // UI_HIDDEN
        assertEquals(TrimLevel.CRITICAL, MemoryPressure.fromAndroidLevel(15)) // RUNNING_CRITICAL
        assertEquals(TrimLevel.MODERATE, MemoryPressure.fromAndroidLevel(10)) // RUNNING_LOW
        assertEquals(TrimLevel.BACKGROUND, MemoryPressure.fromAndroidLevel(5)) // RUNNING_MODERATE
        assertNull(MemoryPressure.fromAndroidLevel(0))
    }

    // ───────────── Battery ─────────────

    @Test
    fun batterySaverStopsMotionAndSoftensSlowGps() {
        assertTrue(MotionPolicy.reduceMotion(userSetting = false, powerSaving = true))
        assertTrue(MotionPolicy.reduceMotion(userSetting = true, powerSaving = false))
        assertFalse(MotionPolicy.reduceMotion(userSetting = false, powerSaving = false))
        assertNull(MotionPolicy.ambientFrameMs(reduceMotion = true), "no background redraws at all")
        val frame = assertNotNull(MotionPolicy.ambientFrameMs(reduceMotion = false))
        assertTrue(frame >= 100, "far fewer than 60 redraws a second")
        assertTrue(MotionPolicy.balancedLocation(5_000, powerSaving = true), "Map/Explore")
        assertFalse(MotionPolicy.balancedLocation(3_000, powerSaving = true), "AR and trails stay precise")
        assertFalse(MotionPolicy.balancedLocation(5_000, powerSaving = false))
    }

    @Test
    fun arPausesAfterMinutesWithoutATouchButNeverWhilePlacing() {
        val idle = ArIdlePolicy.IDLE_PAUSE_MS
        assertFalse(ArIdlePolicy.shouldPause(0, idle - 1, placing = false))
        assertTrue(ArIdlePolicy.shouldPause(0, idle, placing = false))
        assertFalse(ArIdlePolicy.shouldPause(0, idle * 10, placing = true))
    }

    // ───────────── 3D level of detail ─────────────

    /** A UV sphere of radius 0.5 as a triangle soup with one colour per corner, like ModelBaker's output. */
    private fun dense(rings: Int): BakedModel {
        val sectors = rings * 2
        fun point(i: Int, j: Int): FloatArray {
            val theta = kotlin.math.PI * i / rings
            val phi = 2 * kotlin.math.PI * j / sectors
            return floatArrayOf(
                (0.5 * kotlin.math.sin(theta) * kotlin.math.cos(phi)).toFloat(),
                (0.5 * kotlin.math.cos(theta)).toFloat(),
                (0.5 * kotlin.math.sin(theta) * kotlin.math.sin(phi)).toFloat(),
            )
        }
        val out = ArrayList<Float>()
        for (i in 0 until rings) for (j in 0 until sectors) {
            val a = point(i, j); val b = point(i + 1, j); val c = point(i + 1, j + 1); val d = point(i, j + 1)
            if (i != 0) { out += a.toList(); out += b.toList(); out += d.toList() }
            if (i != rings - 1) { out += d.toList(); out += b.toList(); out += c.toList() }
        }
        val v = out.toFloatArray()
        ModelBaker.normalize(v)
        val colors = FloatArray(v.size) { i -> if (i % 3 == 0) 0.9f else 0.3f }
        return BakedModel(Mesh(v, IntArray(v.size / 3) { it }), colors)
    }

    @Test
    fun denseModelsAreSimplifiedToTheBudgetKeepingTheirShapeAndColours() {
        val model = dense(120)
        assertTrue(model.triangleCount > 20_000, "test model is dense (${model.triangleCount})")
        val lod = MeshSimplifier.simplify(model, 5_000)
        assertTrue(lod.triangleCount in 1_000..5_000, "within budget, still detailed (${lod.triangleCount})")
        assertEquals(lod.triangleCount * 9, lod.cornerColors.size)
        assertTrue(lod.cornerColors.withIndex().all { (i, c) -> if (i % 3 == 0) abs(c - 0.9f) < 1e-6 else abs(c - 0.3f) < 1e-6 }, "colours copied, not blurred")
        // Still a ball of the same size: every vertex about 0.5 from the centre, largest side 1.
        val b = ModelBaker.bounds(lod.mesh.vertices)
        assertEquals(1f, max(b[3] - b[0], max(b[4] - b[1], b[5] - b[2])), 1e-4f)
        for (i in lod.mesh.vertices.indices step 3) {
            val r = Vector3(lod.mesh.vertices[i], lod.mesh.vertices[i + 1], lod.mesh.vertices[i + 2]).distanceTo(Vector3(0f, 0f, 0f))
            assertTrue(r in 0.4f..0.52f, "vertex at radius $r")
        }
        assertTrue(lod.mesh.triangles.all { it in 0 until lod.mesh.vertexCount })
    }

    @Test
    fun modelsWithinTheBudgetAreUntouched() {
        val model = dense(16)
        assertSame(model, MeshSimplifier.simplify(model, 100_000))
        assertSame(model, MeshSimplifier.simplify(model, 0), "no budget means no simplification")
    }

    @Test
    fun damagedModelFilesAreRefusedWithAMessage() {
        assertFailsWith<ModelImportException> { ModelImport.parse("broken.glb", ByteArray(40) { 7 }) }
        assertFailsWith<ModelImportException> { ModelImport.parse("cut.glb", "glTF".encodeToByteArray() + ByteArray(8)) }
        assertFailsWith<ModelImportException> { ModelImport.parse("empty.obj", "# nothing here\n".encodeToByteArray()) }
    }

    // ───────────── AR refinements ─────────────

    @Test
    fun depthOcclusionHidesWhatIsBehindRealSurfaces() {
        assertEquals(0x1234, DepthOcclusion.decodeMm(0x34, 0x12))
        assertEquals(1f, DepthOcclusion.visibility(2f, 0), "no depth estimate never hides")
        assertEquals(1f, DepthOcclusion.visibility(1f, 2_000), "ghost well in front of the wall")
        assertEquals(0f, DepthOcclusion.visibility(3f, 2_000), "ghost behind the wall")
        assertEquals(0.5f, DepthOcclusion.visibility(2f, 2_000), 1e-4f, "at the surface: half, a soft edge")
        assertTrue(DepthOcclusion.toleranceM(10f) > DepthOcclusion.toleranceM(1f), "noisier far away, softer band")
    }

    @Test
    fun linearDepthUndoesThePerspectiveProjection() {
        val near = 0.05f; val far = 100f
        val proj = Mat4.perspective(Quaternions.degToRad(60f), 0.5f, near, far)
        for (d in listOf(0.3f, 1f, 2.5f, 8f)) {
            // A point d metres in front of the camera (−z), projected and mapped to window depth 0..1.
            val clipZ = proj[10] * -d + proj[14]
            val clipW = proj[11] * -d + proj[15]
            val windowZ = (clipZ / clipW) * 0.5f + 0.5f
            assertEquals(d, DepthOcclusion.linearDepth(windowZ, near, far), d * 1e-3f)
        }
    }

    @Test
    fun screenCornersMapToTheDepthImageCorners() {
        // Portrait phone: the camera image is rotated 90° under the screen.
        val uv = floatArrayOf(1f, 1f, 1f, 0f, 0f, 1f, 0f, 0f)
        assertEquals(1f to 1f, DepthOcclusion.screenToDepthUv(uv, 0f, 0f))
        assertEquals(1f to 0f, DepthOcclusion.screenToDepthUv(uv, 1f, 0f))
        assertEquals(0f to 1f, DepthOcclusion.screenToDepthUv(uv, 0f, 1f))
        assertEquals(0.5f to 0.5f, DepthOcclusion.screenToDepthUv(uv, 0.5f, 0.5f))
    }

    @Test
    fun lightFollowsTheRoomSmoothly() {
        val dark = LightEstimate(true, 0.2f, Vector3(0.2f, 0.2f, 0.2f), Vector3(0f, 1f, 0f), Vector3(0.2f, 0.2f, 0.2f))
        val bright = dark.copy(ambientIntensity = 1f, ambientColor = Vector3(1f, 1f, 1f), mainLightIntensity = Vector3(1f, 1f, 1f))
        assertEquals(dark, LightSmoother.step(LightEstimate.DEFAULT, dark, 16f), "the first estimate is taken as it is")
        assertEquals(dark, LightSmoother.step(dark, LightEstimate.DEFAULT, 16f), "invalid estimates are ignored")
        val oneFrame = LightSmoother.step(dark, bright, 16f)
        assertTrue(oneFrame.ambientIntensity in 0.21f..0.3f, "one frame moves a little (${oneFrame.ambientIntensity})")
        var l = dark
        repeat(120) { l = LightSmoother.step(l, bright, 16f) } // two seconds
        assertEquals(1f, l.ambientIntensity, 0.01f)
        assertEquals(1f, l.mainLightDirection.distanceTo(Vector3(0f, 0f, 0f)), 1e-4f, "direction stays a unit vector")
    }

    @Test
    fun cameraConfigPrefersDepthSensorThirtyFpsAndASensibleSize() {
        val options = listOf(
            CameraOption(0, 640, 480, 1920, 1080, 30, usesDepthSensor = false),
            CameraOption(1, 1280, 720, 1920, 1080, 30, usesDepthSensor = false),
            CameraOption(2, 1920, 1080, 1920, 1080, 60, usesDepthSensor = false),
            CameraOption(3, 3840, 2160, 3840, 2160, 30, usesDepthSensor = false),
            CameraOption(4, 1280, 720, 1920, 1080, 30, usesDepthSensor = false, backFacing = false),
        )
        assertEquals(1, CameraConfigChooser.choose(options, maxImagePx = 1920)?.id, "30 fps, largest image within the limit")
        assertEquals(0, CameraConfigChooser.choose(options, maxImagePx = 1000)?.id, "weak device: smaller image")
        assertEquals(5, CameraConfigChooser.choose(options + CameraOption(5, 640, 480, 1920, 1080, 30, usesDepthSensor = true), 1920)?.id, "depth sensor wins")
        assertNull(CameraConfigChooser.choose(emptyList(), 1920))
    }

    @Test
    fun aSightingMustBeSteadyBeforeAGhostIsLockedToIt() {
        val s = SightingStabilizer()
        val p = Pose(Vector3(1f, 0f, -2f), Quaternions.axisAngle(Axes.UP, 0.5f))
        fun jitter(dx: Float, yaw: Float) = Pose(p.position + Vector3(dx, 0f, 0f), Quaternions.axisAngle(Axes.UP, 0.5f + yaw))
        assertNull(s.add("k", jitter(0.004f, 0.01f)))
        assertNull(s.add("k", jitter(-0.004f, -0.01f)))
        val steady = assertNotNull(s.add("k", jitter(0f, 0f)))
        assertTrue(steady.position.distanceTo(p.position) < 0.002f)
        assertTrue(steady.rotation.angleTo(p.rotation) < 0.01f)

        // A jump (the first recognition was off) restarts the wait from the new spot.
        val t = SightingStabilizer()
        t.add("k", p); t.add("k", p)
        val moved = Pose(p.position + Vector3(0.2f, 0f, 0f), p.rotation)
        assertNull(t.add("k", moved), "a sighting 20 cm away is not averaged in")
        assertNull(t.add("k", moved))
        assertTrue(assertNotNull(t.add("k", moved)).position.distanceTo(moved.position) < 1e-4f)
        assertTrue("k" in t.pending)
        t.forget("k")
        assertTrue(t.pending.isEmpty())
    }
}
