package com.ghostnotes.shared.domain

import com.ghostnotes.shared.domain.creative.PrimitiveMeshes
import com.ghostnotes.shared.domain.model.MaterialKind
import com.ghostnotes.shared.domain.model.Model3D
import com.ghostnotes.shared.domain.model.PrimitiveShape
import com.ghostnotes.shared.domain.spatial.Axes
import com.ghostnotes.shared.domain.spatial.CameraView
import com.ghostnotes.shared.domain.spatial.HitKind
import com.ghostnotes.shared.domain.spatial.Mat4
import com.ghostnotes.shared.domain.spatial.MountStyle
import com.ghostnotes.shared.domain.spatial.PlacementConfidence
import com.ghostnotes.shared.domain.spatial.Pose
import com.ghostnotes.shared.domain.spatial.Poses
import com.ghostnotes.shared.domain.spatial.Quaternion
import com.ghostnotes.shared.domain.spatial.Quaternions
import com.ghostnotes.shared.domain.spatial.RayMath
import com.ghostnotes.shared.domain.spatial.SpatialTransform
import com.ghostnotes.shared.domain.spatial.SurfaceKind
import com.ghostnotes.shared.domain.spatial.TrackingQuality
import com.ghostnotes.shared.domain.spatial.Vector3
import com.ghostnotes.shared.domain.spatial.ar.ArNode
import com.ghostnotes.shared.domain.spatial.ar.ArTexture
import com.ghostnotes.shared.domain.spatial.ar.ArVisual
import com.ghostnotes.shared.domain.spatial.ar.AnchorState
import com.ghostnotes.shared.domain.spatial.ar.CapturedFrame
import com.ghostnotes.shared.domain.spatial.ar.ConfidenceModel
import com.ghostnotes.shared.domain.spatial.ar.PlacementGeometry
import com.ghostnotes.shared.domain.spatial.ar.ReferencePatch
import com.ghostnotes.shared.domain.spatial.ar.RenderMeshes
import com.ghostnotes.shared.domain.spatial.ar.ScenePicker
import com.ghostnotes.shared.domain.spatial.ar.SpatialEdit
import com.ghostnotes.shared.domain.spatial.compose
import com.ghostnotes.shared.domain.spatial.cross
import com.ghostnotes.shared.domain.spatial.distanceTo
import com.ghostnotes.shared.domain.spatial.dot
import com.ghostnotes.shared.domain.spatial.horizontal
import com.ghostnotes.shared.domain.spatial.inverse
import com.ghostnotes.shared.domain.spatial.normalized
import com.ghostnotes.shared.domain.spatial.relative
import com.ghostnotes.shared.domain.spatial.rotate
import com.ghostnotes.shared.domain.spatial.times
import com.ghostnotes.shared.domain.spatial.toMatrix
import com.ghostnotes.shared.domain.spatial.xAxis
import com.ghostnotes.shared.domain.spatial.yAxis
import com.ghostnotes.shared.domain.spatial.zAxis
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

/** A camera and a ray-traced textured plane, standing in for the real camera image. */
internal object SyntheticScene {
    fun camera(position: Vector3, lookAt: Vector3, w: Int = 480, h: Int = 640, fovYDeg: Float = 60f): CameraView {
        val z = (position - lookAt).normalized()
        val x = (Axes.UP cross z).normalized()
        val y = (z cross x).normalized()
        val pose = Pose(position, Quaternions.fromBasis(x, y, z))
        return CameraView(pose.inverse().toMatrix(), Mat4.perspective(Quaternions.degToRad(fovYDeg), w.toFloat() / h, 0.05f, 100f), w, h, pose)
    }

    /** A smooth pattern (no aliasing), in grey levels, over plane coordinates in metres. */
    fun pattern(u: Float, v: Float): Float = 128f + 90f * sin(u * 23f) * cos(v * 17f) + 20f * sin((u + v) * 41f)

    fun render(camera: CameraView, planePoint: Vector3, normal: Vector3, uAxis: Vector3, vAxis: Vector3, rowsBottomUp: Boolean): ByteArray {
        val out = ByteArray(camera.viewportWidth * camera.viewportHeight)
        for (py in 0 until camera.viewportHeight) for (px in 0 until camera.viewportWidth) {
            val ray = camera.rayThrough(px + 0.5f, py + 0.5f)!!
            val t = RayMath.intersectPlane(ray, planePoint, normal)
            val g = if (t == null) 0f else {
                val d = ray.at(t) - planePoint
                pattern(d dot uAxis, d dot vAxis)
            }
            val row = if (rowsBottomUp) camera.viewportHeight - 1 - py else py
            out[row * camera.viewportWidth + px] = g.toInt().coerceIn(0, 255).toByte()
        }
        return out
    }
}

private fun assertClose(expected: Float, actual: Float, eps: Float = 1e-4f, message: String? = null) =
    assertTrue(abs(expected - actual) <= eps, "${message ?: ""} expected $expected but was $actual")

private fun assertClose(expected: Vector3, actual: Vector3, eps: Float = 1e-4f, message: String? = null) =
    assertTrue(expected.distanceTo(actual) <= eps, "${message ?: ""} expected $expected but was $actual")

class SpatialMathTest {
    @Test
    fun quaternionRotatesLikeAxisAngle() {
        val q = Quaternions.axisAngle(Axes.UP, (PI / 2).toFloat())
        assertClose(Vector3(0f, 0f, -1f), q.rotate(Axes.X)) // +X turns to -Z about +Y
        val q2 = Quaternions.axisAngle(Axes.X, (PI / 2).toFloat())
        assertClose(Vector3(0f, -1f, 0f), q2.rotate(Axes.Z), message = "+Z about +X turns to -Y")
        // Composition order: (a·b) applies b first.
        val ab = q * q2
        assertClose(q.rotate(q2.rotate(Axes.Z)), ab.rotate(Axes.Z))
    }

    @Test
    fun poseComposeAndInverseRoundTrip() {
        val a = Pose(Vector3(1f, 2f, 3f), Quaternions.axisAngle(Vector3(0.3f, 1f, -0.2f), 0.9f))
        val b = Pose(Vector3(-0.5f, 0.1f, 2f), Quaternions.axisAngle(Vector3(1f, 0f, 0.4f), -1.3f))
        val ab = a.compose(b)
        assertTrue(Poses.approxEqual(b, a.relative(ab)), "a⁻¹ ∘ (a ∘ b) = b")
        assertTrue(Poses.approxEqual(Pose(), a.compose(a.inverse())), "a ∘ a⁻¹ = identity")
        // Composition matches matrix multiplication.
        val m = Mat4.multiply(a.toMatrix(), b.toMatrix())
        assertTrue(Poses.approxEqual(ab, Poses.fromMatrix(m)))
    }

    @Test
    fun matrixInverseAndBasis() {
        val p = Pose(Vector3(0.2f, -1f, 4f), Quaternions.axisAngle(Vector3(1f, 1f, 0f), 0.7f))
        val m = p.toMatrix(Vector3(2f, 0.5f, 1.5f))
        val prod = Mat4.multiply(m, Mat4.invert(m)!!)
        for (i in 0 until 16) assertClose(if (i % 5 == 0) 1f else 0f, prod[i], 1e-4f)
        val q = Quaternions.fromBasis(p.xAxis, p.yAxis, p.zAxis)
        assertTrue(q.rotate(Axes.Z).distanceTo(p.zAxis) < 1e-4f)
        assertNull(Mat4.invert(FloatArray(16)))
    }

    @Test
    fun rayThroughAndProjectAreInverse() {
        val cam = SyntheticScene.camera(Vector3(0f, 1.4f, 0f), Vector3(0.3f, 0f, -2f))
        val world = Vector3(0.4f, 0.1f, -1.7f)
        val s = cam.project(world)!!
        val ray = cam.rayThrough(s.x, s.y)!!
        val t = (world - ray.origin) dot ray.direction
        assertClose(world, ray.at(t), 1e-3f)
        assertNull(cam.project(Vector3(0f, 1.4f, 3f)), "points behind the camera are not projected")
    }
}

class PlacementGeometryTest {
    private val camera = Pose(Vector3(0f, 1.5f, 1f), Quaternion.IDENTITY)
    private val floor = Pose(Vector3(0f, 0f, -1f), Quaternion.IDENTITY) // Y = up
    private val wall = Pose(Vector3(0f, 1.2f, -2f), Quaternions.axisAngle(Axes.X, (PI / 2).toFloat())) // Y → +Z, facing the camera

    @Test
    fun uprightCardStandsOnTheFloorFacingTheViewer() {
        val p = PlacementGeometry.pivotPose(floor, SurfaceKind.HORIZONTAL_UPWARD, MountStyle.UPRIGHT, camera)
        assertClose(floor.position, p.position)
        assertClose(Axes.UP, p.yAxis)
        assertClose(Vector3(0f, 0f, 1f), p.zAxis, message = "front faces the camera")
    }

    @Test
    fun flushCardHangsUprightOnTheWall() {
        assertClose(Vector3(0f, 0f, 1f), wall.yAxis, message = "test wall normal")
        val p = PlacementGeometry.pivotPose(wall, SurfaceKind.VERTICAL, MountStyle.FLUSH, camera)
        assertClose(Vector3(0f, 0f, 1f), p.zAxis, message = "card normal = wall normal")
        assertClose(Axes.UP, p.yAxis, message = "card top points up")
        assertTrue(p.position.z > wall.position.z, "slightly in front of the wall, no z-fighting")
    }

    @Test
    fun cardLyingFlatOnATableReadsFromTheViewer() {
        val p = PlacementGeometry.pivotPose(floor, SurfaceKind.HORIZONTAL_UPWARD, MountStyle.FLUSH, camera)
        assertClose(Axes.UP, p.zAxis)
        assertClose(Vector3(0f, 0f, -1f), p.yAxis, message = "top of the card is the far edge")
    }

    @Test
    fun classifiesNormals() {
        assertEquals(SurfaceKind.HORIZONTAL_UPWARD, PlacementGeometry.classifyNormal(Vector3(0.05f, 1f, 0f)))
        assertEquals(SurfaceKind.HORIZONTAL_DOWNWARD, PlacementGeometry.classifyNormal(Vector3(0f, -1f, 0.1f)))
        assertEquals(SurfaceKind.VERTICAL, PlacementGeometry.classifyNormal(Vector3(1f, 0.1f, 0f)))
        assertEquals(SurfaceKind.UNKNOWN, PlacementGeometry.classifyNormal(Vector3(1f, 1f, 0f)))
        assertEquals(MountStyle.FLOATING, PlacementGeometry.defaultMount(SurfaceKind.VERTICAL, solid = true))
        assertEquals(MountStyle.FLUSH, PlacementGeometry.defaultMount(SurfaceKind.VERTICAL, solid = false))
    }

    @Test
    fun editsRotateLiftPushAndFace() {
        val p = PlacementGeometry.pivotPose(floor, SurfaceKind.HORIZONTAL_UPWARD, MountStyle.UPRIGHT, camera)
        val turned = SpatialEdit.rotate(p, MountStyle.UPRIGHT, (PI / 2).toFloat())
        assertClose(p.position, turned.position)
        assertClose(Vector3(1f, 0f, 0f), turned.zAxis, message = "a quarter turn about up")
        assertClose(p.position + Axes.UP * 0.02f, SpatialEdit.lift(p, MountStyle.UPRIGHT, 0.02f).position)
        val pushed = SpatialEdit.push(p, camera, 0.5f)
        assertTrue(pushed.position.distanceTo(camera.position) > p.position.distanceTo(camera.position))
        val faced = SpatialEdit.faceCamera(turned, MountStyle.UPRIGHT, camera)
        assertClose(Vector3(0f, 0f, 1f), faced.zAxis)
        val t = SpatialEdit.scale(SpatialTransform(), 100f)
        assertEquals(SpatialTransform.MAX_SCALE, t.uniformScale)
        // A wall card rotates about the wall normal, so it stays flat on the wall.
        val w = PlacementGeometry.pivotPose(wall, SurfaceKind.VERTICAL, MountStyle.FLUSH, camera)
        assertClose(w.zAxis, SpatialEdit.rotate(w, MountStyle.FLUSH, 0.7f).zAxis)
    }

    @Test
    fun anchorRelativeTransformRoundTrips() {
        val anchor = Pose(Vector3(0.3f, 0f, -1.2f), Quaternions.axisAngle(Axes.UP, 1.1f))
        val world = PlacementGeometry.pivotPose(anchor, SurfaceKind.HORIZONTAL_UPWARD, MountStyle.UPRIGHT, camera)
        val local = SpatialEdit.toLocal(anchor, world, SpatialTransform())
        assertTrue(Poses.approxEqual(world, anchor.compose(local.pose)))
    }
}

class ReferencePatchTest {
    private val cameraPos = Vector3(0.1f, 1.4f, 0.2f)
    private val spot = Vector3(0f, 0f, -1.4f)

    @Test
    fun patchFrameFollowsTheImageConvention() {
        val cam = SyntheticScene.camera(cameraPos, spot)
        val f = ReferencePatch.frameAt(spot, Axes.UP, cam.cameraPose)
        assertClose(Axes.UP, f.yAxis, message = "Y is the surface normal")
        assertClose(f.xAxis cross f.yAxis, f.zAxis, message = "Z = X × Y")
        assertTrue(f.xAxis dot cam.cameraPose.xAxis > 0.9f, "image X follows the screen's right")
        assertTrue(f.zAxis dot (cameraPos - spot).horizontal().normalized() > 0.9f, "image bottom is the near edge")
    }

    @Test
    fun rectificationRecoversTheSurfaceFromAnObliqueView() {
        for (bottomUp in listOf(true, false)) {
            val cam = SyntheticScene.camera(cameraPos, spot)
            val luma = SyntheticScene.render(cam, Vector3.ZERO, Axes.UP, Axes.X, Axes.Z, bottomUp)
            val frame = CapturedFrame(luma, cam.viewportWidth, cam.viewportHeight, bottomUp, cam, null)
            val patchPose = ReferencePatch.frameAt(spot, Axes.UP, cam.cameraPose)
            val size = 0.4f
            val patch = ReferencePatch.rectify(frame, patchPose, size, 96)
            assertTrue(patch.coverage > 0.99f, "patch fully visible (coverage ${patch.coverage})")
            var err = 0.0
            for (v in 0 until 96) for (u in 0 until 96) {
                val w = patchPose.position + patchPose.xAxis * (((u + 0.5f) / 96 - 0.5f) * size) + patchPose.zAxis * (((v + 0.5f) / 96 - 0.5f) * size)
                val expected = SyntheticScene.pattern(w.x, w.z).coerceIn(0f, 255f)
                err += abs(expected - (patch.gray[v * 96 + u].toInt() and 0xFF))
            }
            val mean = err / (96 * 96)
            assertTrue(mean < 8.0, "mean error ${mean} grey levels (bottomUp=$bottomUp)")
            assertTrue(ReferencePatch.isUsable(patch), "a textured surface is usable")
        }
    }

    @Test
    fun plainOrPartlyVisibleSurfacesAreRejected() {
        val cam = SyntheticScene.camera(cameraPos, spot)
        val flat = CapturedFrame(ByteArray(cam.viewportWidth * cam.viewportHeight) { 120 }, cam.viewportWidth, cam.viewportHeight, true, cam, null)
        val plain = ReferencePatch.rectify(flat, ReferencePatch.frameAt(spot, Axes.UP, cam.cameraPose), 0.4f, 64)
        assertFalse(ReferencePatch.isUsable(plain), "a blank wall cannot be recognised")
        val far = ReferencePatch.rectify(flat, ReferencePatch.frameAt(Vector3(3f, 0f, -1f), Axes.UP, cam.cameraPose), 0.6f, 64)
        assertTrue(far.coverage < 0.97f, "a patch outside the view is detected (coverage ${far.coverage})")
        assertEquals(ReferencePatch.MIN_SIZE_M, ReferencePatch.sizeFor(0.1f))
        assertEquals(ReferencePatch.MAX_SIZE_M, ReferencePatch.sizeFor(10f))
    }

    /**
     * The core of relocalization: in a later session the world frame is completely different. A
     * recognised patch gives the object's pose in that new frame exactly, with no GPS involved.
     */
    @Test
    fun recognisedPatchPutsTheObjectBackExactly() {
        val patch = Pose(Vector3(0.2f, 0f, -1.5f), Quaternions.axisAngle(Axes.UP, 0.4f))
        val objectWorld = Pose(Vector3(0.25f, 0f, -1.45f), Quaternions.axisAngle(Axes.UP, -1.2f))
        val objectInRef = ReferencePatch.objectInReference(patch, objectWorld)
        // The next session's world is shifted and turned arbitrarily.
        val newWorld = Pose(Vector3(5f, -0.3f, 2f), Quaternions.axisAngle(Vector3(0.1f, 1f, 0f), 2.3f))
        val sighting = newWorld.compose(patch)
        val recovered = ReferencePatch.objectFromSighting(sighting, objectInRef)
        assertTrue(Poses.approxEqual(newWorld.compose(objectWorld), recovered), "object at the same physical spot")
    }
}

class PickingAndMeshTest {
    private val cam = SyntheticScene.camera(Vector3(0f, 1.4f, 0f), Vector3(0f, 0.15f, -1.5f))
    private fun card(id: String, pose: Pose, mount: MountStyle = MountStyle.UPRIGHT) =
        ArNode(id, ArVisual.Card(ArTexture(id, 1, 1, IntArray(1)), 0.3f, 0.3f), "a-$id", SpatialTransform(Pose(), mount = mount))

    @Test
    fun picksTheNearestCardUnderTheFinger() {
        val near = Pose(Vector3(0f, 0f, -1.5f), Quaternions.fromBasis(Axes.X, Axes.UP, Axes.Z))
        val far = Pose(Vector3(0f, 0f, -2.5f), near.rotation)
        val anchors = mapOf("a-near" to AnchorState(near, TrackingQuality.NORMAL), "a-far" to AnchorState(far, TrackingQuality.NORMAL))
        val nodes = listOf(card("far", far), card("near", near))
        val s = cam.project(Vector3(0f, 0.15f, -1.5f))!!
        assertEquals("near", ScenePicker.pick(cam, s.x, s.y, nodes, anchors))
        assertNull(ScenePicker.pick(cam, 2f, 2f, nodes, anchors), "nothing in the corner")
        assertNull(ScenePicker.pick(cam, s.x, s.y, nodes, emptyMap()), "unknown anchors are not picked")
        assertNotNull(ScenePicker.screenPosition(cam, nodes[1], anchors))
    }

    @Test
    fun picksSolids() {
        val model = Model3D(PrimitiveShape.SPHERE, sizeCm = 30f)
        val node = ArNode("ball", ArVisual.Solid(RenderMeshes.forModel(model), 0xFF8EB89D, MaterialKind.GLOSSY, RenderMeshes.extent(model), 0f), null,
            SpatialTransform(Pose(Vector3(0f, 0f, -1.5f))))
        val s = cam.project(Vector3(0f, 0.15f, -1.5f))!!
        assertEquals("ball", ScenePicker.pick(cam, s.x, s.y, listOf(node), emptyMap()))
    }

    @Test
    fun meshesHaveUnitNormalsSmoothOnCurvesSharpOnEdges() {
        for (shape in PrimitiveShape.entries) {
            val src = PrimitiveMeshes.build(shape, 32)
            val m = RenderMeshes.build(shape.name, src)
            assertEquals(src.triangleCount * 3, m.vertexCount, "$shape")
            for (i in 0 until m.vertexCount) {
                val n = Vector3(m.interleaved[i * 6 + 3], m.interleaved[i * 6 + 4], m.interleaved[i * 6 + 5])
                assertClose(1f, n.length(), 1e-3f, "$shape normal length")
            }
        }
        val sphere = RenderMeshes.build("s", PrimitiveMeshes.build(PrimitiveShape.SPHERE, 32))
        var worst = 1f
        for (i in 0 until sphere.vertexCount) {
            val p = Vector3(sphere.interleaved[i * 6], sphere.interleaved[i * 6 + 1], sphere.interleaved[i * 6 + 2]).normalized()
            val n = Vector3(sphere.interleaved[i * 6 + 3], sphere.interleaved[i * 6 + 4], sphere.interleaved[i * 6 + 5])
            worst = minOf(worst, abs(p dot n))
        }
        assertTrue(worst > 0.97f, "sphere normals are radial (smooth), worst $worst")
        val cube = RenderMeshes.build("c", PrimitiveMeshes.build(PrimitiveShape.CUBE))
        for (i in 0 until cube.vertexCount) {
            val n = Vector3(cube.interleaved[i * 6 + 3], cube.interleaved[i * 6 + 4], cube.interleaved[i * 6 + 5])
            assertClose(1f, RayMath.maxComponent(n), 1e-4f, "cube faces stay flat")
        }
        val e = RenderMeshes.extent(Model3D(scaleX = 2f, scaleY = 1f, scaleZ = 1f, sizeCm = 40f))
        assertClose(0.4f, e.x); assertClose(0.2f, e.y)
    }

    @Test
    fun confidenceRewardsGoodTrackingAndReferences() {
        val good = ConfidenceModel.forPlacement(TrackingQuality.NORMAL, HitKind.PLANE, 0.8f)
        assertEquals(PlacementConfidence.Level.HIGH, good.level)
        val weak = ConfidenceModel.forPlacement(TrackingQuality.LIMITED, HitKind.FEATURE_POINT, null)
        assertTrue(weak.score < ConfidenceModel.EXACT_THRESHOLD)
        assertTrue(ConfidenceModel.forSighting(0.8f, true).score > ConfidenceModel.forSighting(0.8f, false).score)
        assertTrue(ConfidenceModel.forSighting(0f, true).score >= ConfidenceModel.EXACT_THRESHOLD)
    }
}
