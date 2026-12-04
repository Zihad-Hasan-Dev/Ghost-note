package com.ghostnotes.shared.platform.ar

import android.app.Activity
import android.content.Context
import android.hardware.display.DisplayManager
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import co.touchlab.kermit.Logger
import com.ghostnotes.shared.domain.model.MaterialKind
import com.ghostnotes.shared.domain.spatial.Axes
import com.ghostnotes.shared.domain.spatial.CameraView
import com.ghostnotes.shared.domain.spatial.Mat4
import com.ghostnotes.shared.domain.spatial.MountStyle
import com.ghostnotes.shared.domain.spatial.Pose
import com.ghostnotes.shared.domain.spatial.Quaternions
import com.ghostnotes.shared.domain.spatial.TrackingQuality
import com.ghostnotes.shared.domain.spatial.Vector3
import com.ghostnotes.shared.domain.spatial.ar.ArNode
import com.ghostnotes.shared.domain.spatial.ar.ArNodeGeometry
import com.ghostnotes.shared.domain.spatial.ar.ArTexture
import com.ghostnotes.shared.domain.spatial.ar.ArVisual
import com.ghostnotes.shared.domain.spatial.ar.ArMotion
import com.ghostnotes.shared.domain.spatial.ar.CardBacking
import com.ghostnotes.shared.domain.spatial.ar.RenderMeshes
import com.ghostnotes.shared.domain.spatial.ar.ShadowGeometry
import com.ghostnotes.shared.domain.spatial.ar.LightEstimate
import com.ghostnotes.shared.domain.spatial.ar.RenderMesh
import com.ghostnotes.shared.domain.spatial.ar.ScenePicker
import com.ghostnotes.shared.domain.spatial.distanceTo
import com.ghostnotes.shared.domain.spatial.normalized
import com.ghostnotes.shared.domain.spatial.rotate
import com.ghostnotes.shared.domain.spatial.toMatrix
import com.ghostnotes.shared.domain.spatial.yawRadians
import com.google.ar.core.Config
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame
import com.google.ar.core.Plane
import com.google.ar.core.Session
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.CameraNotAvailableException
import com.google.ar.core.exceptions.SessionPausedException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * OpenGL ES 3 renderer for the ARCore session: camera image, detected surfaces, feature points,
 * the ghosts (textured cards and lit 3D meshes), soft contact shadows, selection halos and the
 * placement reticle. Everything uses premultiplied alpha.
 */
internal class ArCoreRenderer(private val engine: ArCoreEngine, private val activity: Activity) : GLSurfaceView.Renderer {
    private val log = Logger.withTag("ArCoreRenderer")

    @Volatile var currentLight: LightEstimate = LightEstimate.DEFAULT
        private set
    private var lastLightAt = 0L

    /** Phase 10: true while this frame hides ghosts behind real surfaces (a recent depth image is bound). */
    @Volatile var occlusionActive: Boolean = false
        private set
    private var depthTexture = 0
    private var depthTimestamp = 0L
    private var depthUploadedAt = 0L
    private val depthUv = FloatArray(8)
    private var lastDepthError = 0L
    private var maxAnisotropy = 0f

    private var width = 1
    private var height = 1
    @Volatile private var displayChanged = true
    private var cameraTexture = 0
    private var boundSession: Session? = null

    private lateinit var background: Program
    private lateinit var planeProgram: Program
    private lateinit var pointProgram: Program
    private lateinit var cardProgram: Program
    private lateinit var haloProgram: Program
    private lateinit var radialProgram: Program
    private lateinit var solidProgram: Program

    private val ndcQuad = floatBuffer(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
    private val cameraUv = floatBuffer(FloatArray(8))
    /** Unit quad in XY (cards, halos): x, y, z, u, v. Triangle strip, counter-clockwise from +Z. */
    private val quadXY = floatBuffer(floatArrayOf(
        -0.5f, -0.5f, 0f, 0f, 1f,
        0.5f, -0.5f, 0f, 1f, 1f,
        -0.5f, 0.5f, 0f, 0f, 0f,
        0.5f, 0.5f, 0f, 1f, 0f,
    ))
    /** Unit quad in XZ (shadows, reticle), facing +Y. */
    private val quadXZ = floatBuffer(floatArrayOf(
        -0.5f, 0f, 0.5f, 0f, 1f,
        0.5f, 0f, 0.5f, 1f, 1f,
        -0.5f, 0f, -0.5f, 0f, 0f,
        0.5f, 0f, -0.5f, 1f, 0f,
    ))
    private var planeBuffer = floatBuffer(FloatArray(5 * 64))

    private val textures = HashMap<String, Int>()
    private val meshes = HashMap<String, Pair<Int, Int>>() // key → (vbo, vertexCount)
    private val colorBuffers = HashMap<String, Int>() // Phase 8: key → per-corner colour vbo

    private val proj = FloatArray(16)
    private val view = FloatArray(16)
    private val tmp = FloatArray(16)
    private val tmp2 = FloatArray(16)
    private val mvp = FloatArray(16)
    private var readBack: ByteBuffer? = null
    private var lastError = 0L

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) = Unit
        override fun onDisplayRemoved(id: Int) = Unit
        override fun onDisplayChanged(id: Int) { displayChanged = true }
    }

    init {
        (activity.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).registerDisplayListener(displayListener, Handler(Looper.getMainLooper()))
    }

    fun onSessionResumed() { displayChanged = true; boundSession = null }
    fun onSessionClosed() { boundSession = null }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        textures.clear()
        meshes.clear()
        colorBuffers.clear()
        boundSession = null
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        cameraTexture = ids[0]
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexture)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)

        // Phase 10: the depth image (two bytes per pixel → RG8, decoded in the shaders). Nearest filtering: blending
        // the two bytes of neighbouring pixels would produce nonsense distances at edges.
        val dIds = IntArray(1)
        GLES30.glGenTextures(1, dIds, 0)
        depthTexture = dIds[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, depthTexture)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RG8, 1, 1, 0, GLES30.GL_RG, GLES30.GL_UNSIGNED_BYTE, ByteBuffer.allocateDirect(2))
        depthTimestamp = 0L
        depthUploadedAt = 0L
        occlusionActive = false
        // Phase 10: anisotropic filtering keeps cards seen at a slant sharp, where the GPU supports it.
        maxAnisotropy = if (GLES30.glGetString(GLES30.GL_EXTENSIONS)?.contains("GL_EXT_texture_filter_anisotropic") == true) {
            FloatArray(1).also { GLES30.glGetFloatv(GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT, it, 0) }[0].coerceIn(0f, 8f)
        } else 0f

        background = Program(Shaders.BACKGROUND_VS, Shaders.BACKGROUND_FS)
        planeProgram = Program(Shaders.PLANE_VS, Shaders.PLANE_FS)
        pointProgram = Program(Shaders.POINT_VS, Shaders.POINT_FS)
        cardProgram = Program(Shaders.QUAD_VS, Shaders.CARD_FS)
        haloProgram = Program(Shaders.QUAD_VS, Shaders.HALO_FS)
        radialProgram = Program(Shaders.QUAD_VS, Shaders.RADIAL_FS)
        solidProgram = Program(Shaders.SOLID_VS, Shaders.SOLID_FS)
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        width = w.coerceAtLeast(1)
        height = h.coerceAtLeast(1)
        GLES30.glViewport(0, 0, width, height)
        displayChanged = true
        readBack = null
    }

    @Suppress("DEPRECATION")
    private fun displayRotation(): Int =
        if (Build.VERSION.SDK_INT >= 30) activity.display?.rotation ?: Surface.ROTATION_0 else activity.windowManager.defaultDisplay.rotation

    override fun onDrawFrame(gl: GL10?) {
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        val session = engine.session ?: run { engine.completeCaptures(null); return }
        try {
            if (boundSession !== session) {
                session.setCameraTextureName(cameraTexture)
                boundSession = session
                displayChanged = true
            }
            if (displayChanged) {
                session.setDisplayGeometry(displayRotation(), width, height)
                displayChanged = false
            }
            val frame = session.update()
            drawFrame(session, frame)
        } catch (e: SessionPausedException) {
            // The view is pausing; the next resume continues.
        } catch (e: CameraNotAvailableException) {
            engine.onCameraFailure(e)
        } catch (t: Throwable) {
            val now = System.currentTimeMillis()
            if (now - lastError > 5_000) { lastError = now; log.e(t) { "AR frame failed" } }
        }
    }

    private fun drawFrame(session: Session, frame: Frame) {
        if (frame.hasDisplayGeometryChanged()) {
            ndcQuad.position(0); cameraUv.position(0)
            frame.transformCoordinates2d(Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES, ndcQuad, Coordinates2d.TEXTURE_NORMALIZED, cameraUv)
        }
        if (frame.timestamp == 0L) return // the camera has not produced an image yet
        drawBackground()

        val camera = frame.camera
        camera.getProjectionMatrix(proj, 0, NEAR, FAR)
        camera.getViewMatrix(view, 0)
        val cameraView = CameraView(view.copyOf(), proj.copyOf(), width, height, camera.displayOrientedPose.toDomain())

        // Read the camera image back before any virtual content is drawn on top of it.
        if (engine.hasPendingCapture()) {
            engine.completeCaptures(if (camera.trackingState == TrackingState.TRACKING) readPixels(cameraView) else null)
        }

        engine.onFrame(session, frame, cameraView)
        if (camera.trackingState != TrackingState.TRACKING) return

        updateLight(frame)
        updateDepth(frame)
        val viewProj = cameraView.viewProjection
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        val opts = engine.options
        if (opts.showPlanes) drawPlanes(session, viewProj)
        if (opts.showFeaturePoints) drawPoints(frame, viewProj)
        drawScene(engine.scene, viewProj, cameraView)
        GLES30.glDisable(GLES30.GL_BLEND)
        // "Save snapshot": the finished frame, ghosts included.
        if (engine.hasPendingViewCapture()) engine.completeViewCaptures(readPixels(cameraView))
    }

    private fun drawBackground() {
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthMask(false)
        background.use()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexture)
        GLES30.glUniform1i(background.u("u_Texture"), 0)
        val aPos = background.a("a_Position"); val aUv = background.a("a_TexCoord")
        ndcQuad.position(0); cameraUv.position(0)
        GLES30.glVertexAttribPointer(aPos, 2, GLES30.GL_FLOAT, false, 0, ndcQuad)
        GLES30.glVertexAttribPointer(aUv, 2, GLES30.GL_FLOAT, false, 0, cameraUv)
        GLES30.glEnableVertexAttribArray(aPos); GLES30.glEnableVertexAttribArray(aUv)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glDisableVertexAttribArray(aPos); GLES30.glDisableVertexAttribArray(aUv)
        GLES30.glDepthMask(true)
    }

    private fun readPixels(camera: CameraView): ArCoreEngine.RawCapture {
        val size = width * height * 4
        val buf = readBack?.takeIf { it.capacity() == size } ?: ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder()).also { readBack = it }
        buf.position(0)
        GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
        GLES30.glReadPixels(0, 0, width, height, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
        val bytes = ByteArray(size)
        buf.position(0)
        buf.get(bytes)
        return ArCoreEngine.RawCapture(bytes, width, height, camera)
    }

    private fun updateLight(frame: Frame) {
        val le = frame.lightEstimate
        if (le.state != com.google.ar.core.LightEstimate.State.VALID) return
        val raw = if (engine.config?.lightEstimationMode == Config.LightEstimationMode.ENVIRONMENTAL_HDR) {
            val dir = le.environmentalHdrMainLightDirection
            val intensity = le.environmentalHdrMainLightIntensity
            val sh = le.environmentalHdrAmbientSphericalHarmonics
            // The first spherical-harmonics band is the average incoming light.
            val amb = Vector3(sh[0] * 0.886f, sh[1] * 0.886f, sh[2] * 0.886f)
            LightEstimate(
                valid = true,
                ambientIntensity = ((amb.x + amb.y + amb.z) / 3f).coerceIn(0f, 1.5f),
                ambientColor = Vector3(amb.x.coerceIn(0f, 1.5f), amb.y.coerceIn(0f, 1.5f), amb.z.coerceIn(0f, 1.5f)),
                mainLightDirection = Vector3(dir[0], dir[1], dir[2]).normalized(),
                mainLightIntensity = Vector3(intensity[0].coerceIn(0f, 2f), intensity[1].coerceIn(0f, 2f), intensity[2].coerceIn(0f, 2f)),
            )
        } else {
            val p = le.pixelIntensity.coerceIn(0f, 1f)
            val cc = FloatArray(4).also { le.getColorCorrection(it, 0) }
            LightEstimate(true, p, Vector3(cc[0] * p, cc[1] * p, cc[2] * p), LightEstimate.DEFAULT.mainLightDirection, Vector3(p, p, p))
        }
        // Phase 10: follow the estimate smoothly instead of flickering with auto-exposure.
        val t = SystemClock.uptimeMillis()
        currentLight = com.ghostnotes.shared.domain.spatial.ar.LightSmoother.step(currentLight, raw, if (lastLightAt == 0L) 0f else (t - lastLightAt).toFloat())
        lastLightAt = t
    }

    /**
     * Phase 10 occlusion: uploads the newest ARCore depth image (16-bit millimetres) when occlusion is on and depth
     * is running. A depth image older than [DEPTH_MAX_AGE_MS] is not used (ghosts are shown rather than wrongly hidden).
     */
    private fun updateDepth(frame: Frame) {
        val wanted = engine.options.occlusion && engine.config?.depthMode == Config.DepthMode.AUTOMATIC
        if (!wanted) { occlusionActive = false; return }
        try {
            frame.acquireDepthImage16Bits().use { img ->
                if (img.timestamp != depthTimestamp) {
                    val plane = img.planes[0]
                    val buf = plane.buffer
                    buf.position(0)
                    GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
                    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, depthTexture)
                    GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
                    GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, plane.rowStride / plane.pixelStride)
                    GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RG8, img.width, img.height, 0, GLES30.GL_RG, GLES30.GL_UNSIGNED_BYTE, buf)
                    GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, 0)
                    GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                    depthTimestamp = img.timestamp
                    depthUploadedAt = SystemClock.uptimeMillis()
                }
            }
        } catch (e: com.google.ar.core.exceptions.NotYetAvailableException) {
            // Depth needs a moment of movement after the session starts.
        } catch (t: Throwable) {
            val now = SystemClock.uptimeMillis()
            if (now - lastDepthError > 5_000) { lastDepthError = now; log.w(t) { "Depth image unavailable; occlusion paused" } }
        }
        occlusionActive = depthUploadedAt != 0L && SystemClock.uptimeMillis() - depthUploadedAt <= DEPTH_MAX_AGE_MS
        // The depth image covers the camera image, like the background texture: same corner coordinates.
        cameraUv.position(0)
        cameraUv.get(depthUv)
        cameraUv.position(0)
    }

    /** Binds the depth texture (unit 1) and the occlusion uniforms of [p], which must be in use. */
    private fun bindOcclusion(p: Program) {
        GLES30.glUniform1f(p.u("u_Occlusion"), if (occlusionActive) 1f else 0f)
        if (!occlusionActive) return
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, depthTexture)
        GLES30.glUniform1i(p.u("u_Depth"), 1)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glUniform2f(p.u("u_Viewport"), width.toFloat(), height.toFloat())
        GLES30.glUniform2fv(p.u("u_DepthUv"), 4, depthUv, 0)
        GLES30.glUniform2f(p.u("u_NearFar"), NEAR, FAR)
    }

    // ───────────── Surfaces and points ─────────────

    private fun drawPlanes(session: Session, viewProj: FloatArray) {
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthMask(false)
        planeProgram.use()
        GLES30.glUniformMatrix4fv(planeProgram.u("u_ViewProj"), 1, false, viewProj, 0)
        val aPos = planeProgram.a("a_Position"); val aLocal = planeProgram.a("a_Local")
        val point = FloatArray(3)
        val world = FloatArray(3)
        for (plane in session.getAllTrackables(Plane::class.java)) {
            if (plane.trackingState != TrackingState.TRACKING || plane.subsumedBy != null) continue
            val poly = plane.polygon ?: continue
            val n = poly.limit() / 2
            if (n < 3) continue
            if (planeBuffer.capacity() < n * 5) planeBuffer = floatBuffer(FloatArray(n * 5 * 2))
            planeBuffer.clear()
            val center = plane.centerPose
            for (i in 0 until n) {
                val x = poly.get(i * 2); val z = poly.get(i * 2 + 1)
                point[0] = x; point[1] = 0f; point[2] = z
                center.transformPoint(point, 0, world, 0)
                planeBuffer.put(world[0]).put(world[1]).put(world[2]).put(x + center.tx()).put(z + center.tz())
            }
            planeBuffer.flip()
            val c = if (plane.type == Plane.Type.VERTICAL) Shaders.PLANE_VERTICAL else Shaders.PLANE_HORIZONTAL
            GLES30.glUniform4f(planeProgram.u("u_Color"), c[0], c[1], c[2], c[3])
            planeBuffer.position(0)
            GLES30.glVertexAttribPointer(aPos, 3, GLES30.GL_FLOAT, false, 20, planeBuffer)
            planeBuffer.position(3)
            GLES30.glVertexAttribPointer(aLocal, 2, GLES30.GL_FLOAT, false, 20, planeBuffer)
            GLES30.glEnableVertexAttribArray(aPos); GLES30.glEnableVertexAttribArray(aLocal)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_FAN, 0, n)
        }
        GLES30.glDisableVertexAttribArray(aPos); GLES30.glDisableVertexAttribArray(aLocal)
        GLES30.glDepthMask(true)
    }

    private fun drawPoints(frame: Frame, viewProj: FloatArray) {
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        pointProgram.use()
        GLES30.glUniformMatrix4fv(pointProgram.u("u_ViewProj"), 1, false, viewProj, 0)
        GLES30.glUniform1f(pointProgram.u("u_PointSize"), 7f)
        GLES30.glUniform4f(pointProgram.u("u_Color"), 0.56f * 0.8f, 0.72f * 0.8f, 0.62f * 0.8f, 0.8f)
        frame.acquirePointCloud().use { cloud ->
            val pts = cloud.points
            val count = pts.remaining() / 4
            if (count == 0) return
            val aPos = pointProgram.a("a_Position")
            GLES30.glVertexAttribPointer(aPos, 4, GLES30.GL_FLOAT, false, 16, pts)
            GLES30.glEnableVertexAttribArray(aPos)
            GLES30.glDrawArrays(GLES30.GL_POINTS, 0, count)
            GLES30.glDisableVertexAttribArray(aPos)
        }
    }

    // ───────────── Ghosts ─────────────

    /**
     * One node to draw this frame. [base] is its resting pose (shadows stay there), [world] includes
     * the hover; [scale] includes the appear and selection animations; [alpha] fades it in.
     */
    private class Item(val node: ArNode, val base: Pose, val world: Pose, val distance: Float, val scale: Float, val alpha: Float, val hover: Float)

    // Animation bookkeeping (GL thread only).
    private val firstSeen = HashMap<String, Long>()
    private val lastSeen = HashMap<String, Long>()
    private val selectedSince = HashMap<String, Long>()
    private var now = 0L

    private fun drawScene(nodes: List<ArNode>, viewProj: FloatArray, camera: CameraView) {
        syncTextures(nodes)
        now = SystemClock.uptimeMillis()
        val animate = engine.options.animate
        val anchors = engine.snapshot()?.anchors ?: emptyMap()
        val items = nodes.mapNotNull { n ->
            if (n.anchorKey != null && anchors[n.anchorKey]?.tracking == TrackingQuality.NONE) return@mapNotNull null
            val base = ScenePicker.worldPose(n, anchors) ?: return@mapNotNull null
            // A ghost that was out of sight only for a moment (a tracking hiccup) does not replay its entrance.
            val seen = lastSeen[n.id]
            if (seen == null || now - seen > REAPPEAR_AFTER_MS) firstSeen[n.id] = now
            lastSeen[n.id] = now
            if (n.selected) selectedSince.getOrPut(n.id) { now } else selectedSince.remove(n.id)
            val appear = if (n.ghosted || n.visual is ArVisual.Reticle) 1f else ArMotion.appear(now - (firstSeen[n.id] ?: now), animate)
            val hover = ArMotion.hoverOffsetM(n, now, animate)
            val world = if (hover != 0f) base.copy(position = Vector3(base.position.x, base.position.y + hover, base.position.z)) else base
            val scale = n.transform.uniformScale * ArMotion.appearScale(appear) * ArMotion.selectionScale(selectedSince[n.id]?.let { now - it }, animate)
            Item(n, base, world, world.position.distanceTo(camera.cameraPose.position), scale, appear, hover)
        }
        if (lastSeen.size > items.size + 32) {
            val cutoff = now - 10_000
            lastSeen.entries.removeAll { it.value < cutoff }
            firstSeen.keys.retainAll(lastSeen.keys)
        }
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)

        // Contact shadows under objects standing on a surface, pushed away from the estimated light.
        GLES30.glDepthMask(false)
        for (it in items) if (it.node.castShadow && it.node.transform.mount == MountStyle.UPRIGHT) drawShadow(it, viewProj)

        // Opaque 3D objects write depth so cards behind them are hidden.
        GLES30.glDepthMask(true)
        for (it in items) if (it.node.visual is ArVisual.Solid) drawSolid(it, viewProj, camera)

        // Cards (with their frames, canvases and waveforms) and halos, far to near.
        for (it in items.filter { it.node.visual is ArVisual.Card }.sortedByDescending { it.distance }) drawCard(it, viewProj, camera)

        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        for (it in items) if (it.node.visual is ArVisual.Reticle) drawReticle(it, viewProj)
        GLES30.glDepthMask(true)
    }

    private fun nodeMatrix(item: Item, out: FloatArray = FloatArray(16)): FloatArray =
        item.world.toMatrix(Vector3(item.scale, item.scale, item.scale), out)

    private fun drawCard(item: Item, viewProj: FloatArray, camera: CameraView) {
        val v = item.node.visual as ArVisual.Card
        val tex = textures[v.texture.key] ?: return
        val base = nodeMatrix(item)
        val yCenter = ArNodeGeometry.cardYRange(item.node.transform.mount, v.heightM).let { (a, b) -> (a + b) / 2f }
        val animate = engine.options.animate

        // The physical backing first: it writes depth, so the picture sits in (not behind) its frame.
        GLES30.glDepthMask(true)
        when (v.backing) {
            CardBacking.PHOTO_FRAME -> {
                val border = 0.012f + 0.03f * minOf(v.widthM, v.heightM)
                drawBox(base, 0f, yCenter, -FRAME_DEPTH / 2f - 0.0015f, v.widthM + 2 * border, v.heightM + 2 * border, FRAME_DEPTH, FRAME_COLOR, 30f, 0.25f, 0f, item.alpha, viewProj, camera)
            }
            CardBacking.CANVAS -> drawBox(base, 0f, yCenter, -CANVAS_DEPTH / 2f - 0.0015f, v.widthM + 0.012f, v.heightM + 0.012f, CANVAS_DEPTH, CANVAS_COLOR, 8f, 0.08f, 0f, item.alpha, viewProj, camera)
            CardBacking.NONE -> Unit
        }
        v.audio?.let { drawWaveform(base, v, it, item, viewProj, camera) }
        GLES30.glDepthMask(false)

        val glow = when {
            item.node.selected -> Shaders.ACCENT_SELECTED.scaled(ArMotion.selectionPulse(now, animate))
            item.node.focused -> Shaders.ACCENT_SELECTED.scaled(ArMotion.focusPulse(now, animate))
            item.node.glowArgb != null -> argbToRgba(item.node.glowArgb, 0.55f)
            v.backing == CardBacking.CANVAS -> Shaders.ACCENT_SELECTED.scaled(0.22f)
            else -> null
        }?.scaled(item.alpha)
        if (glow != null) {
            val m = MARGIN
            Mat4.multiply(base, Mat4.multiply(Mat4.translation(0f, yCenter, -0.003f), Mat4.scale(v.widthM + 2 * m, v.heightM + 2 * m, 1f), tmp2), tmp)
            Mat4.multiply(viewProj, tmp, mvp)
            haloProgram.use()
            bindOcclusion(haloProgram)
            GLES30.glUniformMatrix4fv(haloProgram.u("u_Mvp"), 1, false, mvp, 0)
            GLES30.glUniform4f(haloProgram.u("u_Color"), glow[0], glow[1], glow[2], glow[3])
            GLES30.glUniform2f(haloProgram.u("u_Inner"), v.widthM / (v.widthM + 2 * m), v.heightM / (v.heightM + 2 * m))
            drawQuad(haloProgram, quadXY)
        }

        Mat4.multiply(base, Mat4.multiply(Mat4.translation(0f, yCenter, 0f), Mat4.scale(v.widthM, v.heightM, 1f), tmp2), tmp)
        Mat4.multiply(viewProj, tmp, mvp)
        cardProgram.use()
        bindOcclusion(cardProgram)
        GLES30.glUniformMatrix4fv(cardProgram.u("u_Mvp"), 1, false, mvp, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        GLES30.glUniform1i(cardProgram.u("u_Texture"), 0)
        GLES30.glUniform1f(cardProgram.u("u_Opacity"), item.node.opacity * item.alpha * if (item.node.ghosted) 0.55f else 1f)
        // Cards follow the room's brightness a little, but stay readable in the dark.
        GLES30.glUniform1f(cardProgram.u("u_Light"), (0.6f + 0.55f * currentLight.ambientIntensity).coerceIn(0.7f, 1.1f))
        drawQuad(cardProgram, quadXY)
    }

    /** The audio card's waveform as small lit bars floating just above its top edge. */
    private fun drawWaveform(base: FloatArray, v: ArVisual.Card, audio: com.ghostnotes.shared.domain.spatial.ar.AudioVisual, item: Item, viewProj: FloatArray, camera: CameraView) {
        val bars = ArMotion.waveformBars(audio.levels, WAVE_BARS, now, audio.playing, audio.progress, engine.options.animate)
        val top = ArNodeGeometry.cardYRange(item.node.transform.mount, v.heightM).second
        val span = v.widthM * 0.84f
        val slot = span / bars.size
        for ((i, b) in bars.withIndex()) {
            val h = 0.006f + WAVE_HEIGHT_M * b.height
            val x = -span / 2f + slot * (i + 0.5f)
            val color = if (b.played) WAVE_PLAYED else WAVE_COLOR
            drawBox(base, x, top + 0.012f + h / 2f, 0f, slot * 0.55f, h, 0.006f, color, 20f, 0.3f, if (audio.playing) 0.7f else 0.45f, item.alpha, viewProj, camera)
        }
    }

    /** A lit box in a node's local frame (centre [cx], [cy], [cz]; size [sx]×[sy]×[sz]). */
    private fun drawBox(
        base: FloatArray, cx: Float, cy: Float, cz: Float, sx: Float, sy: Float, sz: Float,
        rgb: FloatArray, shininess: Float, spec: Float, emissive: Float, alpha: Float,
        viewProj: FloatArray, camera: CameraView,
    ) {
        val model = Mat4.multiply(base, Mat4.multiply(Mat4.translation(cx, cy, cz), Mat4.scale(sx, sy, sz)))
        drawMesh(RenderMeshes.unitBox, model, rgb, shininess, spec, emissive, alpha, 0f, viewProj, camera)
    }

    private fun drawShadow(item: Item, viewProj: FloatArray) {
        val s = item.scale
        val (w, d, centreHeight) = when (val v = item.node.visual) {
            is ArVisual.Card -> Triple(v.widthM * 1.15f, maxOf(0.1f, v.widthM * 0.4f), v.heightM / 2f)
            is ArVisual.Solid -> Triple(v.extentM.x * 1.3f, v.extentM.z * 1.3f, ArNodeGeometry.solidOffsetY(item.node.transform.mount, v.extentM))
            else -> return
        }
        val light = currentLight
        val shape = ShadowGeometry.forLight(light.mainLightDirection, centreHeight * s + item.hover, light.valid)
        val p = item.base.position
        val yaw = item.base.rotation.yawRadians()
        // Hovering ghosts cast a slightly softer, larger shadow.
        val lift = 1f + item.hover * 12f
        val m = Pose(Vector3(p.x + shape.offsetX, p.y + 0.002f, p.z + shape.offsetZ), Quaternions.axisAngle(Axes.UP, yaw))
            .toMatrix(Vector3(w * s * shape.stretch * lift, 1f, d * s * shape.stretch * lift))
        Mat4.multiply(viewProj, m, mvp)
        radialProgram.use()
        GLES30.glUniformMatrix4fv(radialProgram.u("u_Mvp"), 1, false, mvp, 0)
        val strength = (if (light.valid) (0.25f + 0.25f * light.mainLightIntensity.y).coerceIn(0.2f, 0.5f) else 0.35f) * shape.strength / lift
        GLES30.glUniform4f(radialProgram.u("u_Color"), 0f, 0f, 0f, strength * item.node.opacity * item.alpha)
        GLES30.glUniform1f(radialProgram.u("u_Ring"), 0f)
        drawQuad(radialProgram, quadXZ)
    }

    private fun drawReticle(item: Item, viewProj: FloatArray) {
        val v = item.node.visual as ArVisual.Reticle
        val m = item.world.toMatrix(Vector3(v.radiusM * 2, 1f, v.radiusM * 2))
        Mat4.multiply(viewProj, m, mvp)
        radialProgram.use()
        GLES30.glUniformMatrix4fv(radialProgram.u("u_Mvp"), 1, false, mvp, 0)
        val c = if (v.valid) Shaders.ACCENT_SELECTED else Shaders.WARNING
        GLES30.glUniform4f(radialProgram.u("u_Color"), c[0], c[1], c[2], 0.95f)
        GLES30.glUniform1f(radialProgram.u("u_Ring"), 1f)
        drawQuad(radialProgram, quadXZ)
    }

    private fun drawSolid(item: Item, viewProj: FloatArray, camera: CameraView) {
        val v = item.node.visual as ArVisual.Solid
        val base = nodeMatrix(item)
        val offsetY = ArNodeGeometry.solidOffsetY(item.node.transform.mount, v.extentM)
        val local = Mat4.multiply(
            Mat4.translation(0f, offsetY, 0f),
            Mat4.multiply(Pose(rotation = Quaternions.axisAngle(Axes.UP, v.yawRad)).toMatrix(), Mat4.scale(v.extentM.x, v.extentM.y, v.extentM.z)),
        )
        val model = Mat4.multiply(base, local)
        val (alpha, shininess, spec, emissive) = when (v.material) {
            MaterialKind.MATTE -> listOf(1f, 4f, 0.05f, 0f)
            MaterialKind.GLOSSY -> listOf(1f, 40f, 0.55f, 0f)
            MaterialKind.METALLIC -> listOf(1f, 80f, 0.9f, 0f)
            MaterialKind.GLASS -> listOf(0.4f, 60f, 0.8f, 0f)
            MaterialKind.EMISSIVE -> listOf(1f, 10f, 0.2f, 0.85f)
        }
        val c = argbToRgba(v.colorArgb, 1f)
        val highlight = when {
            item.node.selected -> 0.25f * ArMotion.selectionPulse(now, engine.options.animate)
            item.node.focused -> 0.3f * ArMotion.focusPulse(now, engine.options.animate)
            else -> 0f
        }
        drawMesh(v.mesh, model, floatArrayOf(c[0], c[1], c[2]), shininess, spec, emissive,
            alpha * item.node.opacity * item.alpha * if (item.node.ghosted) 0.55f else 1f, highlight, viewProj, camera)
    }

    /** Draws a lit mesh under the estimated real-world light (Lambert + Blinn-Phong). */
    private fun drawMesh(
        mesh: RenderMesh, model: FloatArray, rgb: FloatArray, shininess: Float, spec: Float, emissive: Float,
        alpha: Float, highlight: Float, viewProj: FloatArray, camera: CameraView,
    ) {
        val (vbo, count) = meshVbo(mesh)
        val normal = normalMatrix(model)
        solidProgram.use()
        bindOcclusion(solidProgram)
        GLES30.glUniformMatrix4fv(solidProgram.u("u_Model"), 1, false, model, 0)
        GLES30.glUniformMatrix4fv(solidProgram.u("u_ViewProj"), 1, false, viewProj, 0)
        GLES30.glUniformMatrix3fv(solidProgram.u("u_NormalMat"), 1, false, normal, 0)
        GLES30.glUniform3f(solidProgram.u("u_Color"), rgb[0], rgb[1], rgb[2])
        val cp = camera.cameraPose.position
        GLES30.glUniform3f(solidProgram.u("u_CameraPos"), cp.x, cp.y, cp.z)
        val l = currentLight
        GLES30.glUniform3f(solidProgram.u("u_LightDir"), l.mainLightDirection.x, l.mainLightDirection.y, l.mainLightDirection.z)
        GLES30.glUniform3f(solidProgram.u("u_LightColor"), l.mainLightIntensity.x, l.mainLightIntensity.y, l.mainLightIntensity.z)
        GLES30.glUniform3f(solidProgram.u("u_Ambient"), maxOf(0.18f, l.ambientColor.x), maxOf(0.18f, l.ambientColor.y), maxOf(0.18f, l.ambientColor.z))
        GLES30.glUniform1f(solidProgram.u("u_Shininess"), shininess)
        GLES30.glUniform1f(solidProgram.u("u_Spec"), spec)
        GLES30.glUniform1f(solidProgram.u("u_Emissive"), emissive)
        GLES30.glUniform1f(solidProgram.u("u_Alpha"), alpha)
        GLES30.glUniform1f(solidProgram.u("u_Highlight"), highlight)
        // Phase 8: imported models carry their own colours per corner; built-in shapes use u_Color.
        val aColor = solidProgram.a("a_Color")
        val colorVbo = colorVbo(mesh)
        GLES30.glUniform1f(solidProgram.u("u_UseVertexColor"), if (colorVbo != null) 1f else 0f)
        if (colorVbo != null) {
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, colorVbo)
            GLES30.glVertexAttribPointer(aColor, 3, GLES30.GL_FLOAT, false, 12, 0)
            GLES30.glEnableVertexAttribArray(aColor)
        } else {
            GLES30.glDisableVertexAttribArray(aColor)
            GLES30.glVertexAttrib3f(aColor, 1f, 1f, 1f)
        }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        val aPos = solidProgram.a("a_Position"); val aNormal = solidProgram.a("a_Normal")
        GLES30.glVertexAttribPointer(aPos, 3, GLES30.GL_FLOAT, false, 24, 0)
        GLES30.glVertexAttribPointer(aNormal, 3, GLES30.GL_FLOAT, false, 24, 12)
        GLES30.glEnableVertexAttribArray(aPos); GLES30.glEnableVertexAttribArray(aNormal)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, count)
        GLES30.glDisableVertexAttribArray(aPos); GLES30.glDisableVertexAttribArray(aNormal)
        if (colorVbo != null) GLES30.glDisableVertexAttribArray(aColor)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    /** Upper-left 3×3 of the inverse transpose, column-major. */
    private fun normalMatrix(model: FloatArray): FloatArray {
        val inv = Mat4.invert(model) ?: Mat4.identity()
        // Transpose of the inverse: element (r, c) = inv(c, r).
        return floatArrayOf(inv[0], inv[4], inv[8], inv[1], inv[5], inv[9], inv[2], inv[6], inv[10])
    }

    private fun drawQuad(p: Program, quad: FloatBuffer) {
        val aPos = p.a("a_Position"); val aUv = p.a("a_TexCoord")
        quad.position(0)
        GLES30.glVertexAttribPointer(aPos, 3, GLES30.GL_FLOAT, false, 20, quad)
        quad.position(3)
        GLES30.glVertexAttribPointer(aUv, 2, GLES30.GL_FLOAT, false, 20, quad)
        GLES30.glEnableVertexAttribArray(aPos); GLES30.glEnableVertexAttribArray(aUv)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glDisableVertexAttribArray(aPos); GLES30.glDisableVertexAttribArray(aUv)
    }

    // ───────────── GPU resources ─────────────

    private fun syncTextures(nodes: List<ArNode>) {
        val wanted = HashMap<String, ArTexture>()
        for (n in nodes) (n.visual as? ArVisual.Card)?.let { wanted[it.texture.key] = it.texture }
        for ((k, t) in wanted) if (k !in textures) textures[k] = upload(t)
        val stale = textures.keys - wanted.keys
        if (stale.isNotEmpty()) {
            val ids = stale.mapNotNull { textures.remove(it) }.toIntArray()
            GLES30.glDeleteTextures(ids.size, ids, 0)
        }
    }

    private fun upload(t: ArTexture): Int {
        val buf = ByteBuffer.allocateDirect(t.width * t.height * 4).order(ByteOrder.nativeOrder())
        for (c in t.argb) {
            val a = (c ushr 24) and 0xFF
            // Premultiply, so mipmaps and blending have no dark fringes.
            buf.put((((c shr 16) and 0xFF) * a / 255).toByte())
            buf.put((((c shr 8) and 0xFF) * a / 255).toByte())
            buf.put(((c and 0xFF) * a / 255).toByte())
            buf.put(a.toByte())
        }
        buf.position(0)
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, ids[0])
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, t.width, t.height, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        if (maxAnisotropy > 1f) GLES30.glTexParameterf(GLES30.GL_TEXTURE_2D, GL_TEXTURE_MAX_ANISOTROPY_EXT, minOf(4f, maxAnisotropy))
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        return ids[0]
    }

    /** The per-corner colour buffer of an imported model, or null for a single-colour mesh. */
    private fun colorVbo(mesh: RenderMesh): Int? {
        val colors = mesh.colors ?: return null
        return colorBuffers.getOrPut(mesh.key) {
            val ids = IntArray(1)
            GLES30.glGenBuffers(1, ids, 0)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, ids[0])
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, colors.size * 4, floatBuffer(colors), GLES30.GL_STATIC_DRAW)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
            ids[0]
        }
    }

    private fun meshVbo(mesh: RenderMesh): Pair<Int, Int> = meshes.getOrPut(mesh.key) {
        val ids = IntArray(1)
        GLES30.glGenBuffers(1, ids, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, ids[0])
        val fb = floatBuffer(mesh.interleaved)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, mesh.interleaved.size * 4, fb, GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        ids[0] to mesh.vertexCount
    }

    private class Program(vs: String, fs: String) {
        val id: Int = link(compile(GLES30.GL_VERTEX_SHADER, vs), compile(GLES30.GL_FRAGMENT_SHADER, fs))
        private val uniforms = HashMap<String, Int>()
        private val attributes = HashMap<String, Int>()
        fun use() = GLES30.glUseProgram(id)
        fun u(name: String) = uniforms.getOrPut(name) { GLES30.glGetUniformLocation(id, name) }
        fun a(name: String) = attributes.getOrPut(name) { GLES30.glGetAttribLocation(id, name) }

        private companion object {
            fun compile(type: Int, src: String): Int {
                val s = GLES30.glCreateShader(type)
                GLES30.glShaderSource(s, src)
                GLES30.glCompileShader(s)
                val ok = IntArray(1)
                GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
                if (ok[0] == 0) {
                    val info = GLES30.glGetShaderInfoLog(s)
                    GLES30.glDeleteShader(s)
                    error("Shader compile failed: $info")
                }
                return s
            }

            fun link(vs: Int, fs: Int): Int {
                val p = GLES30.glCreateProgram()
                GLES30.glAttachShader(p, vs)
                GLES30.glAttachShader(p, fs)
                GLES30.glLinkProgram(p)
                val ok = IntArray(1)
                GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
                if (ok[0] == 0) error("Program link failed: ${GLES30.glGetProgramInfoLog(p)}")
                GLES30.glDeleteShader(vs)
                GLES30.glDeleteShader(fs)
                return p
            }
        }
    }

    private companion object {
        const val NEAR = 0.05f
        const val FAR = 100f
        const val DEPTH_MAX_AGE_MS = 500L
        const val GL_TEXTURE_MAX_ANISOTROPY_EXT = 0x84FE
        const val GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT = 0x84FF
        const val MARGIN = 0.025f
        const val REAPPEAR_AFTER_MS = 2_000L
        const val FRAME_DEPTH = 0.018f
        const val CANVAS_DEPTH = 0.006f
        const val WAVE_BARS = 24
        const val WAVE_HEIGHT_M = 0.05f
        /** Graphite frame, dark canvas board and the accent greens of the design system (linear-ish RGB). */
        val FRAME_COLOR = floatArrayOf(0.16f, 0.18f, 0.19f)
        val CANVAS_COLOR = floatArrayOf(0.08f, 0.106f, 0.125f)
        val WAVE_COLOR = floatArrayOf(0.557f, 0.722f, 0.616f)
        val WAVE_PLAYED = floatArrayOf(0.78f, 0.93f, 0.83f)

        /** A premultiplied colour with its alpha (and so its colour) multiplied by [k]. */
        fun FloatArray.scaled(k: Float) = floatArrayOf(this[0] * k, this[1] * k, this[2] * k, this[3] * k)

        fun floatBuffer(data: FloatArray): FloatBuffer =
            ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(data); position(0) }

        /** Premultiplied RGBA from 0xAARRGGBB, with [alpha] multiplied in. */
        fun argbToRgba(argb: Long, alpha: Float): FloatArray {
            val a = ((argb ushr 24) and 0xFF) / 255f * alpha
            return floatArrayOf(((argb shr 16) and 0xFF) / 255f * a, ((argb shr 8) and 0xFF) / 255f * a, (argb and 0xFF) / 255f * a, a)
        }
    }
}

/** GLSL ES 3.00 sources. All fragment shaders output premultiplied alpha. */
internal object Shaders {
    // Accent #8EB89D and the spatial blues/greens of the design system, premultiplied.
    val ACCENT_SELECTED = floatArrayOf(0.557f * 0.85f, 0.722f * 0.85f, 0.616f * 0.85f, 0.85f)
    val WARNING = floatArrayOf(0.85f * 0.95f, 0.66f * 0.95f, 0.35f * 0.95f, 0.95f)
    val PLANE_HORIZONTAL = floatArrayOf(0.557f * 0.35f, 0.722f * 0.35f, 0.616f * 0.35f, 0.35f)
    val PLANE_VERTICAL = floatArrayOf(0.45f * 0.35f, 0.6f * 0.35f, 0.75f * 0.35f, 0.35f)

    const val BACKGROUND_VS = """#version 300 es
in vec4 a_Position;
in vec2 a_TexCoord;
out vec2 v_TexCoord;
void main() {
    gl_Position = a_Position;
    v_TexCoord = a_TexCoord;
}
"""

    const val BACKGROUND_FS = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float;
uniform samplerExternalOES u_Texture;
in vec2 v_TexCoord;
out vec4 o_Color;
void main() {
    o_Color = vec4(texture(u_Texture, v_TexCoord).rgb, 1.0);
}
"""

    const val PLANE_VS = """#version 300 es
uniform mat4 u_ViewProj;
in vec3 a_Position;
in vec2 a_Local;
out vec2 v_Local;
void main() {
    v_Local = a_Local;
    gl_Position = u_ViewProj * vec4(a_Position, 1.0);
}
"""

    const val PLANE_FS = """#version 300 es
precision mediump float;
uniform vec4 u_Color;
in vec2 v_Local;
out vec4 o_Color;
void main() {
    vec2 g = abs(fract(v_Local / 0.12) - 0.5);
    float line = smoothstep(0.42, 0.5, max(g.x, g.y));
    float a = 0.18 + 0.82 * line;
    o_Color = u_Color * a;
}
"""

    const val POINT_VS = """#version 300 es
uniform mat4 u_ViewProj;
uniform float u_PointSize;
in vec4 a_Position;
void main() {
    gl_Position = u_ViewProj * vec4(a_Position.xyz, 1.0);
    gl_PointSize = u_PointSize;
}
"""

    const val POINT_FS = """#version 300 es
precision mediump float;
uniform vec4 u_Color;
out vec4 o_Color;
void main() {
    vec2 c = gl_PointCoord - vec2(0.5);
    if (dot(c, c) > 0.25) discard;
    o_Color = u_Color;
}
"""

    const val QUAD_VS = """#version 300 es
uniform mat4 u_Mvp;
in vec3 a_Position;
in vec2 a_TexCoord;
out vec2 v_Uv;
void main() {
    v_Uv = a_TexCoord;
    gl_Position = u_Mvp * vec4(a_Position, 1.0);
}
"""

    /**
     * Phase 10 depth occlusion, shared by the ghost shaders. Mirrors `DepthOcclusion` in shared code (tested there):
     * the real distance from the depth image under this pixel, the ghost's distance from its depth-buffer value,
     * and a soft band (6 cm, or 3 % of the distance) between hidden and visible. No depth → visible.
     */
    private const val OCCLUSION_GLSL = """
uniform highp sampler2D u_Depth;
uniform float u_Occlusion;
uniform vec2 u_Viewport;
uniform vec2 u_DepthUv[4];
uniform vec2 u_NearFar;
float occlusionVisibility() {
    if (u_Occlusion < 0.5) return 1.0;
    vec2 s = gl_FragCoord.xy / u_Viewport;
    vec2 uv = mix(mix(u_DepthUv[0], u_DepthUv[1], s.x), mix(u_DepthUv[2], u_DepthUv[3], s.x), s.y);
    vec2 rg = texture(u_Depth, uv).rg;
    float realMm = rg.r * 255.0 + rg.g * 255.0 * 256.0;
    if (realMm < 1.0) return 1.0;
    float zNdc = gl_FragCoord.z * 2.0 - 1.0;
    float n = u_NearFar.x;
    float f = u_NearFar.y;
    float virtualM = (2.0 * n * f) / (f + n - zNdc * (f - n));
    float tolerance = max(0.06, 0.03 * virtualM);
    return clamp((realMm * 0.001 - virtualM) / tolerance + 0.5, 0.0, 1.0);
}
"""

    /** The texture is premultiplied. The back of a card is a plain dark panel, never mirrored text. */
    val CARD_FS = """#version 300 es
precision highp float;
uniform sampler2D u_Texture;
uniform float u_Opacity;
uniform float u_Light;
in vec2 v_Uv;
out vec4 o_Color;
$OCCLUSION_GLSL
void main() {
    vec4 c = texture(u_Texture, v_Uv);
    float vis = occlusionVisibility();
    if (gl_FrontFacing) {
        o_Color = vec4(c.rgb * u_Light, c.a) * u_Opacity * vis;
    } else {
        float a = c.a * 0.92 * u_Opacity * vis;
        o_Color = vec4(vec3(0.106, 0.141, 0.173) * a, a);
    }
}
"""

    val HALO_FS = """#version 300 es
precision highp float;
uniform vec4 u_Color;
uniform vec2 u_Inner;
in vec2 v_Uv;
out vec4 o_Color;
$OCCLUSION_GLSL
void main() {
    vec2 p = abs(v_Uv - vec2(0.5)) * 2.0;
    vec2 d = max(p - u_Inner, vec2(0.0)) / max(vec2(1.0) - u_Inner, vec2(0.0001));
    float e = length(d);
    o_Color = u_Color * (1.0 - smoothstep(0.0, 1.0, e)) * occlusionVisibility();
}
"""

    /** u_Ring = 0: soft round shadow. u_Ring = 1: the placement reticle (ring + centre dot). */
    const val RADIAL_FS = """#version 300 es
precision mediump float;
uniform vec4 u_Color;
uniform float u_Ring;
in vec2 v_Uv;
out vec4 o_Color;
void main() {
    float d = length(v_Uv * 2.0 - vec2(1.0));
    float shadow = 1.0 - smoothstep(0.15, 1.0, d);
    float ring = smoothstep(0.72, 0.78, d) * (1.0 - smoothstep(0.92, 0.98, d)) + (1.0 - smoothstep(0.1, 0.16, d));
    float a = mix(shadow, ring, u_Ring);
    o_Color = u_Color * a;
}
"""

    const val SOLID_VS = """#version 300 es
uniform mat4 u_Model;
uniform mat4 u_ViewProj;
uniform mat3 u_NormalMat;
in vec3 a_Position;
in vec3 a_Normal;
in vec3 a_Color;
out vec3 v_World;
out vec3 v_Normal;
out vec3 v_Color;
void main() {
    vec4 w = u_Model * vec4(a_Position, 1.0);
    v_World = w.xyz;
    v_Normal = u_NormalMat * a_Normal;
    v_Color = a_Color;
    gl_Position = u_ViewProj * w;
}
"""

    /** Lambert + Blinn-Phong under the estimated real-world light. Normals are turned towards the viewer. */
    val SOLID_FS = """#version 300 es
precision highp float;
uniform vec3 u_Color;
uniform vec3 u_CameraPos;
uniform vec3 u_LightDir;
uniform vec3 u_LightColor;
uniform vec3 u_Ambient;
uniform float u_Shininess;
uniform float u_Spec;
uniform float u_Emissive;
uniform float u_Alpha;
uniform float u_Highlight;
uniform float u_UseVertexColor;
in vec3 v_World;
in vec3 v_Normal;
in vec3 v_Color;
out vec4 o_Color;
$OCCLUSION_GLSL
void main() {
    vec3 base = mix(u_Color, v_Color, u_UseVertexColor);
    vec3 n = normalize(v_Normal);
    vec3 v = normalize(u_CameraPos - v_World);
    if (dot(n, v) < 0.0) n = -n;
    vec3 l = normalize(u_LightDir);
    float diff = max(dot(n, l), 0.0);
    vec3 h = normalize(l + v);
    float spec = pow(max(dot(n, h), 0.0), u_Shininess) * u_Spec;
    vec3 c = base * (u_Ambient + u_LightColor * diff) + u_LightColor * spec;
    c = mix(c, base, u_Emissive);
    float rim = pow(1.0 - max(dot(n, v), 0.0), 2.0) * u_Highlight;
    c += vec3(0.557, 0.722, 0.616) * rim * 2.0;
    float a = u_Alpha * occlusionVisibility();
    o_Color = vec4(c * a, a);
}
"""
}
