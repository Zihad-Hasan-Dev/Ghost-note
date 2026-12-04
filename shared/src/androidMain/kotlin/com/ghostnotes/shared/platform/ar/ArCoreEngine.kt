package com.ghostnotes.shared.platform.ar

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.opengl.GLSurfaceView
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import co.touchlab.kermit.Logger
import com.ghostnotes.shared.core.AppClock
import com.ghostnotes.shared.domain.spatial.CameraView
import com.ghostnotes.shared.domain.spatial.HitKind
import com.ghostnotes.shared.domain.spatial.Pose
import com.ghostnotes.shared.domain.spatial.Quaternion
import com.ghostnotes.shared.domain.spatial.SpatialPlatform
import com.ghostnotes.shared.domain.spatial.SurfaceKind
import com.ghostnotes.shared.domain.spatial.TrackingQuality
import com.ghostnotes.shared.domain.spatial.Vector3
import com.ghostnotes.shared.domain.spatial.ar.AnchorState
import com.ghostnotes.shared.domain.spatial.ar.ArCameraCapabilities
import com.ghostnotes.shared.domain.spatial.ar.ArCameraControls
import com.ghostnotes.shared.domain.spatial.ar.ArDisplayOptions
import com.ghostnotes.shared.domain.spatial.ar.ArEngine
import com.ghostnotes.shared.domain.spatial.ar.ArFrameInfo
import com.ghostnotes.shared.domain.spatial.ar.ArHit
import com.ghostnotes.shared.domain.spatial.ar.ArNode
import com.ghostnotes.shared.domain.spatial.ar.ArSessionStatus
import com.ghostnotes.shared.domain.spatial.ar.ArSnapshot
import com.ghostnotes.shared.domain.spatial.ar.CapturedFrame
import com.ghostnotes.shared.domain.spatial.ar.PlacementGeometry
import com.ghostnotes.shared.domain.spatial.ar.ReferenceSighting
import com.ghostnotes.shared.domain.spatial.ar.ReferenceTarget
import com.ghostnotes.shared.domain.spatial.ar.ReferenceValidation
import com.ghostnotes.shared.domain.spatial.ar.TrackingFailure
import com.ghostnotes.shared.domain.spatial.yAxis
import com.google.ar.core.Anchor
import com.google.ar.core.ArCoreApk
import com.google.ar.core.AugmentedImageDatabase
import com.google.ar.core.Camera
import com.google.ar.core.Config
import com.google.ar.core.DepthPoint
import com.google.ar.core.Frame
import com.google.ar.core.HitResult
import com.google.ar.core.Plane
import com.google.ar.core.Point
import com.google.ar.core.Session
import com.google.ar.core.TrackingFailureReason
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.CameraNotAvailableException
import com.google.ar.core.exceptions.ImageInsufficientQualityException
import com.google.ar.core.exceptions.UnavailableApkTooOldException
import com.google.ar.core.exceptions.UnavailableArcoreNotInstalledException
import com.google.ar.core.exceptions.UnavailableDeviceNotCompatibleException
import com.google.ar.core.exceptions.UnavailableSdkTooOldException
import com.google.ar.core.exceptions.UnavailableUserDeclinedInstallationException
import com.google.ar.core.exceptions.UnsupportedConfigurationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.uuid.Uuid

/**
 * ARCore implementation of [ArEngine].
 *
 * Threads:
 *  - main thread: view creation, resume/pause (ARCore requires this), scene and option updates;
 *  - GL thread ([ArCoreRenderer]): `Session.update()`, hit tests, anchors, read-backs and drawing.
 * Suspending calls post a command to the GL thread and wait for the next frame to run it. When no
 * frame comes (the view is paused) they time out and return null rather than hang.
 *
 * The session lives while the AR screen is shown and for [CLOSE_DELAY_MS] after it is left, so a
 * quick trip to another screen (edit a note, come back) keeps every native anchor: ARCore re-tracks
 * the same session after `resume()`. When the session is closed, its anchors are gone for good, and
 * the shared coordinator relocalizes from saved reference images instead.
 */
class ArCoreEngine(
    private val context: Context,
    private val clock: AppClock,
    /** Phase 10: camera resolution and anti-aliasing follow the device tier. */
    private val budget: com.ghostnotes.shared.core.PerformanceBudget = com.ghostnotes.shared.core.FixedDeviceProfile().budget,
) : ArEngine {
    private val log = Logger.withTag("ArCoreEngine")
    override val platform = SpatialPlatform.ARCORE

    private val _status = MutableStateFlow<ArSessionStatus>(ArSessionStatus.NotStarted)
    override val status: StateFlow<ArSessionStatus> = _status.asStateFlow()
    private val _frame = MutableStateFlow(ArFrameInfo())
    override val frame: StateFlow<ArFrameInfo> = _frame.asStateFlow()
    private val _sightings = MutableStateFlow<Map<String, ReferenceSighting>>(emptyMap())
    override val sightings: StateFlow<Map<String, ReferenceSighting>> = _sightings.asStateFlow()
    // ARCore has no local map persistence, so nothing is ever restored from one.
    override val restoredAnchors: StateFlow<Map<String, String>> = MutableStateFlow(emptyMap())
    override val supportsSpatialMaps: Boolean = false

    @Volatile internal var session: Session? = null
        private set
    @Volatile private var sessionId: String? = null
    override val activeSessionId: String? get() = if (session != null) sessionId else null

    @Volatile internal var config: Config? = null
        private set
    @Volatile internal var scene: List<ArNode> = emptyList()
        private set
    @Volatile internal var options: ArDisplayOptions = ArDisplayOptions()
        private set
    @Volatile private var latest: ArSnapshot? = null
    @Volatile internal var controls: ArCameraControls = ArCameraControls()
        private set
    private val _cameraCapabilities = MutableStateFlow(ArCameraCapabilities())
    override val cameraCapabilities: StateFlow<ArCameraCapabilities> = _cameraCapabilities.asStateFlow()
    private var lastHost: java.lang.ref.WeakReference<Activity>? = null

    private var view: GLSurfaceView? = null
    private var renderer: ArCoreRenderer? = null
    private var installRequested = false
    private val main = Handler(Looper.getMainLooper())
    private val closeLater = Runnable { closeSession() }

    /** Work for the GL thread. Each command runs with the frame that was just updated. */
    internal val commands = ConcurrentLinkedQueue<(Session, Frame) -> Unit>()

    // GL-thread state.
    internal val anchors = HashMap<String, Anchor>()
    private val recentHits = LinkedHashMap<Long, HitResult>()
    private var nextHitToken = 1L
    private val sightingState = HashMap<String, ReferenceSighting>()
    private var lastInfoAt = 0L
    private var framesSinceInfo = 0
    internal val pendingCapture = ArrayList<CompletableDeferred<RawCapture?>>()
    /** Read-backs of the finished frame (camera + ghosts), for "Save snapshot". */
    internal val pendingViewCapture = ArrayList<CompletableDeferred<RawCapture?>>()

    // ───────────── Host lifecycle (main thread) ─────────────

    override fun createView(host: Any): Any {
        val activity = host as Activity
        val r = ArCoreRenderer(this, activity)
        val v = GLSurfaceView(activity).apply {
            preserveEGLContextOnPause = true
            setEGLContextClientVersion(3)
            // Phase 10: 4× multisampling on devices that can afford it (smooth card and frame edges), with a fallback.
            setEGLConfigChooser(MsaaConfigChooser(budget.msaaSamples))
            setRenderer(r)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
            setWillNotDraw(false)
        }
        view = v
        renderer = r
        return v
    }

    override fun onHostResumed(host: Any) {
        val activity = host as Activity
        lastHost = java.lang.ref.WeakReference(activity)
        main.removeCallbacks(closeLater)
        if (ContextCompat.checkSelfPermission(activity, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            _status.value = ArSessionStatus.Failed("Camera access is off. Ghost Notes needs the camera to show AR.")
            return
        }
        if (session == null && !createSession(activity)) return
        val s = session ?: return
        try {
            _status.value = ArSessionStatus.Starting
            s.resume()
        } catch (e: CameraNotAvailableException) {
            log.w(e) { "Camera not available" }
            _status.value = ArSessionStatus.Failed("The camera is being used by another app. Close it and try again.")
            closeSession()
            return
        } catch (e: Exception) {
            log.e(e) { "Session resume failed" }
            _status.value = ArSessionStatus.Failed("AR could not start: ${e.message ?: e::class.simpleName}")
            closeSession()
            return
        }
        renderer?.onSessionResumed()
        view?.onResume()
        _status.value = ArSessionStatus.Running(sessionId!!)
        log.i { "AR session ${sessionId?.take(8)} running" }
    }

    override fun onHostPaused() {
        view?.onPause()
        val s = session ?: return
        runCatching { s.pause() }.onFailure { log.w(it) { "Session pause failed" } }
        sessionId?.let { _status.value = ArSessionStatus.Paused(it) }
        main.removeCallbacks(closeLater)
        main.postDelayed(closeLater, CLOSE_DELAY_MS)
    }

    override fun requestInstall(host: Any) {
        installRequested = false
        onHostResumed(host)
    }

    private fun createSession(activity: Activity): Boolean {
        try {
            when (ArCoreApk.getInstance().requestInstall(activity, !installRequested)) {
                ArCoreApk.InstallStatus.INSTALL_REQUESTED -> {
                    installRequested = true
                    _status.value = ArSessionStatus.NeedsInstall("Google Play Services for AR is being installed. Return here when it is done.")
                    return false
                }
                ArCoreApk.InstallStatus.INSTALLED -> Unit
                else -> Unit
            }
            val s = Session(activity)
            chooseCameraConfig(s)
            val c = buildConfig(s)
            session = s
            config = c
            sessionId = Uuid.random().toString()
            commands.clear()
            return true
        } catch (e: UnavailableUserDeclinedInstallationException) {
            _status.value = ArSessionStatus.NeedsInstall("AR needs Google Play Services for AR, which was not installed.")
        } catch (e: UnavailableArcoreNotInstalledException) {
            _status.value = ArSessionStatus.NeedsInstall("AR needs Google Play Services for AR.")
        } catch (e: UnavailableApkTooOldException) {
            _status.value = ArSessionStatus.NeedsInstall("Google Play Services for AR needs an update.")
        } catch (e: UnavailableSdkTooOldException) {
            _status.value = ArSessionStatus.Failed("This version of Ghost Notes is too old for the installed AR services.")
        } catch (e: UnavailableDeviceNotCompatibleException) {
            _status.value = ArSessionStatus.Unsupported("This device does not support ARCore.")
        } catch (e: Exception) {
            log.e(e) { "Could not create the AR session" }
            _status.value = ArSessionStatus.Failed("AR could not start: ${e.message ?: e::class.simpleName}")
        }
        return false
    }

    /**
     * Phase 10: the camera configuration (see [com.ghostnotes.shared.domain.spatial.ar.CameraConfigChooser]): the
     * depth sensor when there is one, 30 fps, an image size the device tier can process. Must run before the first
     * resume. If anything fails, ARCore's default stays.
     */
    private fun chooseCameraConfig(s: Session) {
        runCatching {
            val filter = com.google.ar.core.CameraConfigFilter(s).setFacingDirection(com.google.ar.core.CameraConfig.FacingDirection.BACK)
            val configs = s.getSupportedCameraConfigs(filter).ifEmpty { s.getSupportedCameraConfigs(com.google.ar.core.CameraConfigFilter(s)) }
            val options = configs.mapIndexed { i, c ->
                com.ghostnotes.shared.domain.spatial.ar.CameraOption(
                    id = i,
                    imageWidth = c.imageSize.width, imageHeight = c.imageSize.height,
                    textureWidth = c.textureSize.width, textureHeight = c.textureSize.height,
                    maxFps = c.fpsRange.upper,
                    usesDepthSensor = c.depthSensorUsage == com.google.ar.core.CameraConfig.DepthSensorUsage.REQUIRE_AND_USE,
                    backFacing = c.facingDirection == com.google.ar.core.CameraConfig.FacingDirection.BACK,
                )
            }
            val pick = com.ghostnotes.shared.domain.spatial.ar.CameraConfigChooser.choose(options, budget.arCameraMaxPx) ?: return
            s.cameraConfig = configs[pick.id]
            log.i { "Camera config: image ${pick.imageWidth}×${pick.imageHeight}, texture ${pick.textureWidth}×${pick.textureHeight}, ≤${pick.maxFps} fps${if (pick.usesDepthSensor) ", depth sensor" else ""} (of ${options.size})" }
        }.onFailure { log.w(it) { "Camera config could not be chosen; using ARCore's default" } }
    }

    private fun buildConfig(s: Session): Config {
        val c = Config(s).apply {
            planeFindingMode = Config.PlaneFindingMode.HORIZONTAL_AND_VERTICAL
            updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
            focusMode = Config.FocusMode.AUTO
            lightEstimationMode = Config.LightEstimationMode.ENVIRONMENTAL_HDR
            instantPlacementMode = Config.InstantPlacementMode.DISABLED
            // Depth gives hit tests on non-planar surfaces, on devices that support it.
            depthMode = if (s.isDepthModeSupported(Config.DepthMode.AUTOMATIC)) Config.DepthMode.AUTOMATIC else Config.DepthMode.DISABLED
            augmentedImageDatabase = AugmentedImageDatabase(s)
        }
        try {
            s.configure(c)
        } catch (e: UnsupportedConfigurationException) {
            log.w(e) { "Environmental HDR lighting not supported, using ambient intensity" }
            c.lightEstimationMode = Config.LightEstimationMode.AMBIENT_INTENSITY
            s.configure(c)
        }
        // The torch is optional hardware: ask ARCore whether this camera config can use it.
        val torch = runCatching { s.isSupported(Config(s).apply { flashMode = Config.FlashMode.TORCH }) }.getOrDefault(false)
        _cameraCapabilities.value = ArCameraCapabilities(torch = torch, focusControl = true)
        applyControls(s, c, controls)
        return c
    }

    /** Applies torch and focus to [c] and reconfigures the session if anything changed. */
    private fun applyControls(s: Session, c: Config, wanted: ArCameraControls): Boolean {
        val flash = if (wanted.torch && _cameraCapabilities.value.torch) Config.FlashMode.TORCH else Config.FlashMode.OFF
        val focus = if (wanted.autoFocus) Config.FocusMode.AUTO else Config.FocusMode.FIXED
        if (c.flashMode == flash && c.focusMode == focus) return false
        c.flashMode = flash
        c.focusMode = focus
        return runCatching { s.configure(c); true }.onFailure { log.w(it) { "Camera controls could not be applied" } }.getOrDefault(false)
    }

    private fun closeSession() {
        val s = session ?: return
        log.i { "Closing AR session ${sessionId?.take(8)}; its anchors are released" }
        session = null
        config = null
        sessionId = null
        latest = null
        commands.clear()
        synchronized(pendingCapture) { pendingCapture.forEach { it.complete(null) }; pendingCapture.clear() }
        synchronized(pendingViewCapture) { pendingViewCapture.forEach { it.complete(null) }; pendingViewCapture.clear() }
        runCatching { s.close() }
        renderer?.onSessionClosed()
        _sightings.value = emptyMap()
        _frame.value = ArFrameInfo()
        _status.value = ArSessionStatus.NotStarted
    }

    // ───────────── Public API ─────────────

    override fun snapshot(): ArSnapshot? = latest

    override fun setScene(nodes: List<ArNode>) { scene = nodes }

    override fun setDisplayOptions(options: ArDisplayOptions) { this.options = options }

    override fun setCameraControls(controls: ArCameraControls) {
        this.controls = controls
        // Session.configure must not race Session.update(): it runs on the GL thread.
        commands += { s, _ -> config?.let { applyControls(s, it, controls) } }
    }

    override suspend fun resetTracking(): Boolean = withContext(Dispatchers.Main) {
        val activity = lastHost?.get() ?: return@withContext false
        if (session == null) return@withContext false
        // ARCore cannot reset a session in place. A new session is a new world frame, which is what
        // "start tracking again" means; the old anchors go with the old session and the coordinator
        // relocalizes from the saved references.
        view?.onPause()
        session?.let { runCatching { it.pause() } }
        closeSession()
        onHostResumed(activity)
        session != null
    }

    override suspend fun captureView(maxDimension: Int): ByteArray? {
        if (session == null) return null
        val deferred = CompletableDeferred<RawCapture?>()
        synchronized(pendingViewCapture) { pendingViewCapture += deferred }
        val raw = withTimeoutOrNull(COMMAND_TIMEOUT_MS) { deferred.await() } ?: return null
        return withContext(Dispatchers.Default) { runCatching { hintJpeg(raw, maxDimension, quality = 92) }.getOrNull() }
    }

    private suspend fun <T> onGlThread(block: (Session, Frame) -> T): T? {
        if (session == null) return null
        val result = CompletableDeferred<T?>()
        commands += { s, f -> result.complete(runCatching { block(s, f) }.onFailure { log.w(it) { "AR command failed" } }.getOrNull()) }
        return withTimeoutOrNull(COMMAND_TIMEOUT_MS) { result.await() }
    }

    override suspend fun hitTest(xPx: Float, yPx: Float): ArHit? = onGlThread { _, frame ->
        if (frame.camera.trackingState != TrackingState.TRACKING) return@onGlThread null
        val cameraPose = frame.camera.pose
        for (hit in frame.hitTest(xPx, yPx)) {
            val pose = hit.hitPose.toDomain()
            val (kind, surface) = when (val t = hit.trackable) {
                is Plane -> {
                    if (!t.isPoseInPolygon(hit.hitPose) || t.trackingState != TrackingState.TRACKING) continue
                    // Ignore the back side of a plane (e.g. a table seen from below).
                    val toCam = floatArrayOf(cameraPose.tx() - hit.hitPose.tx(), cameraPose.ty() - hit.hitPose.ty(), cameraPose.tz() - hit.hitPose.tz())
                    val n = pose.yAxis
                    if (toCam[0] * n.x + toCam[1] * n.y + toCam[2] * n.z < 0f) continue
                    HitKind.PLANE to when (t.type) {
                        Plane.Type.HORIZONTAL_UPWARD_FACING -> SurfaceKind.HORIZONTAL_UPWARD
                        Plane.Type.HORIZONTAL_DOWNWARD_FACING -> SurfaceKind.HORIZONTAL_DOWNWARD
                        Plane.Type.VERTICAL -> SurfaceKind.VERTICAL
                        else -> SurfaceKind.UNKNOWN
                    }
                }
                is DepthPoint -> HitKind.DEPTH to PlacementGeometry.classifyNormal(pose.yAxis)
                is Point -> {
                    if (t.orientationMode != Point.OrientationMode.ESTIMATED_SURFACE_NORMAL) continue
                    HitKind.FEATURE_POINT to PlacementGeometry.classifyNormal(pose.yAxis)
                }
                else -> continue
            }
            val token = nextHitToken++
            recentHits[token] = hit
            while (recentHits.size > MAX_RECENT_HITS) recentHits.remove(recentHits.keys.first())
            return@onGlThread ArHit(pose, surface, kind, hit.distance, token)
        }
        null
    }

    override suspend fun createAnchor(hit: ArHit, name: String): String? = onGlThread { s, _ ->
        val native = recentHits[hit.token]?.let { runCatching { it.createAnchor() }.getOrNull() } ?: s.createAnchor(hit.pose.toArCore())
        UUID.randomUUID().toString().also { anchors[it] = native }
    }

    override suspend fun createAnchorAt(pose: Pose, name: String): String? = onGlThread { s, _ ->
        UUID.randomUUID().toString().also { anchors[it] = s.createAnchor(pose.toArCore()) }
    }

    override fun releaseAnchor(key: String) {
        commands += { _, _ -> anchors.remove(key)?.detach() }
    }

    override suspend fun captureFrame(maxHintDimension: Int): CapturedFrame? {
        if (session == null) return null
        val deferred = CompletableDeferred<RawCapture?>()
        synchronized(pendingCapture) { pendingCapture += deferred }
        val raw = withTimeoutOrNull(COMMAND_TIMEOUT_MS) { deferred.await() } ?: return null
        return withContext(Dispatchers.Default) {
            val luma = ByteArray(raw.width * raw.height)
            val rgba = raw.rgba
            var j = 0
            for (i in luma.indices) {
                val r = rgba[j].toInt() and 0xFF; val g = rgba[j + 1].toInt() and 0xFF; val b = rgba[j + 2].toInt() and 0xFF
                luma[i] = ((r * 77 + g * 150 + b * 29) shr 8).toByte()
                j += 4
            }
            CapturedFrame(luma, raw.width, raw.height, rowsBottomUp = true, camera = raw.camera, hintJpeg = runCatching { hintJpeg(raw, maxHintDimension) }.getOrNull())
        }
    }

    /** RGBA rows bottom-up (OpenGL read-back) → upright, downscaled JPEG. */
    private fun hintJpeg(raw: RawCapture, maxDim: Int, quality: Int = 85): ByteArray {
        val bmp = Bitmap.createBitmap(raw.width, raw.height, Bitmap.Config.ARGB_8888)
        bmp.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(raw.rgba))
        val scale = minOf(1f, maxDim.toFloat() / maxOf(raw.width, raw.height))
        val m = Matrix().apply { postScale(scale, -scale) }
        val upright = Bitmap.createBitmap(bmp, 0, 0, raw.width, raw.height, m, true)
        bmp.recycle()
        val out = ByteArrayOutputStream()
        upright.compress(Bitmap.CompressFormat.JPEG, quality, out)
        upright.recycle()
        return out.toByteArray()
    }

    override fun encodeGrayPng(gray: ByteArray, size: Int): ByteArray {
        val pixels = IntArray(size * size) { i -> val g = gray[i].toInt() and 0xFF; Color.argb(255, g, g, g) }
        val bmp = Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        bmp.recycle()
        return out.toByteArray()
    }

    override suspend fun validateReference(png: ByteArray, physicalWidthM: Float): ReferenceValidation = withContext(Dispatchers.Default) {
        val s = session ?: return@withContext ReferenceValidation(false, message = "No AR session")
        val bmp = BitmapFactory.decodeByteArray(png, 0, png.size) ?: return@withContext ReferenceValidation(false, message = "Unreadable image")
        try {
            // ARCore rejects images it could not track reliably; asking it is the real quality check.
            AugmentedImageDatabase(s).addImage("probe", bmp, physicalWidthM)
            ReferenceValidation(true)
        } catch (e: ImageInsufficientQualityException) {
            ReferenceValidation(false, message = "This surface has too little detail to be recognised later")
        } catch (e: Exception) {
            ReferenceValidation(false, message = e.message)
        } finally {
            bmp.recycle()
        }
    }

    override suspend fun setReferenceTargets(targets: List<ReferenceTarget>): Int {
        val s = session ?: return 0
        // Building the database is slow (ARCore extracts features per image), so it runs off the GL thread.
        val (db, accepted) = withContext(Dispatchers.Default) {
            val db = AugmentedImageDatabase(s)
            var ok = 0
            for (t in targets) {
                val bmp = BitmapFactory.decodeByteArray(t.png, 0, t.png.size) ?: continue
                try { db.addImage(t.key, bmp, t.physicalWidthM); ok++ } catch (e: Exception) { log.w { "Reference ${t.key} rejected: ${e.message}" } } finally { bmp.recycle() }
            }
            db to ok
        }
        onGlThread { session, _ ->
            val c = config ?: return@onGlThread
            c.augmentedImageDatabase = db
            session.configure(c)
            sightingState.clear()
            _sightings.value = emptyMap()
        }
        return accepted
    }

    // ARCore cannot save local maps.
    override suspend fun saveSpatialMap(): ByteArray? = null
    override suspend fun restoreSpatialMap(bytes: ByteArray, anchors: Map<String, String>): Boolean = false
    // ARCore anchors (without Cloud Anchors, which Ghost Notes never uses) end with their session.
    override fun nativeAnchorId(key: String): String? = null

    // ───────────── Called by the renderer on the GL thread ─────────────

    internal fun onFrame(s: Session, frame: Frame, camera: CameraView) {
        while (true) {
            val cmd = commands.poll() ?: break
            runCatching { cmd(s, frame) }.onFailure { log.w(it) { "AR command failed" } }
        }
        val cam = frame.camera
        val anchorStates = HashMap<String, AnchorState>(anchors.size)
        for ((k, a) in anchors) anchorStates[k] = AnchorState(a.pose.toDomain(), a.trackingState.toQuality())
        latest = ArSnapshot(camera, anchorStates, cam.trackingState.toQuality())

        var changed = false
        for (img in frame.getUpdatedTrackables(com.google.ar.core.AugmentedImage::class.java)) {
            when (img.trackingState) {
                TrackingState.TRACKING -> {
                    val full = img.trackingMethod == com.google.ar.core.AugmentedImage.TrackingMethod.FULL_TRACKING
                    sightingState[img.name] = ReferenceSighting(img.name, img.centerPose.toDomain(), full)
                    changed = true
                }
                TrackingState.STOPPED -> if (sightingState.remove(img.name) != null) changed = true
                else -> Unit
            }
        }
        if (changed) _sightings.value = HashMap(sightingState)

        framesSinceInfo++
        val now = clock.now().toEpochMilliseconds()
        if (now - lastInfoAt >= INFO_INTERVAL_MS) {
            val fps = framesSinceInfo * 1000f / (now - lastInfoAt).coerceAtLeast(1)
            framesSinceInfo = 0
            lastInfoAt = now
            publishInfo(s, frame, cam, fps)
        }
    }

    private fun publishInfo(s: Session, frame: Frame, cam: Camera, fps: Float) {
        var h = 0; var v = 0
        for (p in s.getAllTrackables(Plane::class.java)) {
            if (p.trackingState != TrackingState.TRACKING || p.subsumedBy != null) continue
            if (p.type == Plane.Type.VERTICAL) v++ else h++
        }
        val points = runCatching { frame.acquirePointCloud().use { it.points.remaining() / 4 } }.getOrDefault(0)
        _frame.value = ArFrameInfo(
            tracking = cam.trackingState.toQuality(),
            failure = when {
                cam.trackingState == TrackingState.TRACKING -> TrackingFailure.NONE
                else -> when (cam.trackingFailureReason) {
                    TrackingFailureReason.INSUFFICIENT_LIGHT -> TrackingFailure.INSUFFICIENT_LIGHT
                    TrackingFailureReason.EXCESSIVE_MOTION -> TrackingFailure.EXCESSIVE_MOTION
                    TrackingFailureReason.INSUFFICIENT_FEATURES -> TrackingFailure.INSUFFICIENT_FEATURES
                    TrackingFailureReason.CAMERA_UNAVAILABLE -> TrackingFailure.CAMERA_UNAVAILABLE
                    TrackingFailureReason.BAD_STATE -> TrackingFailure.BAD_STATE
                    else -> TrackingFailure.INITIALIZING
                }
            },
            horizontalPlanes = h,
            verticalPlanes = v,
            featurePoints = points,
            depthSupported = s.isDepthModeSupported(Config.DepthMode.AUTOMATIC),
            depthActive = config?.depthMode == Config.DepthMode.AUTOMATIC,
            occlusionActive = renderer?.occlusionActive == true,
            light = renderer?.currentLight ?: _frame.value.light,
            framesPerSecond = fps,
            timestampNanos = frame.timestamp,
        )
    }

    internal fun onCameraFailure(e: Throwable) {
        log.e(e) { "Camera failure during AR" }
        main.post {
            _status.value = ArSessionStatus.Failed("The camera stopped working. Leave this screen and try again.")
        }
    }

    internal fun completeCaptures(capture: RawCapture?) {
        synchronized(pendingCapture) {
            pendingCapture.forEach { it.complete(capture) }
            pendingCapture.clear()
        }
    }

    internal fun hasPendingCapture(): Boolean = synchronized(pendingCapture) { pendingCapture.isNotEmpty() }

    internal fun hasPendingViewCapture(): Boolean = synchronized(pendingViewCapture) { pendingViewCapture.isNotEmpty() }

    internal fun completeViewCaptures(capture: RawCapture?) {
        synchronized(pendingViewCapture) {
            pendingViewCapture.forEach { it.complete(capture) }
            pendingViewCapture.clear()
        }
    }

    internal class RawCapture(val rgba: ByteArray, val width: Int, val height: Int, val camera: CameraView)

    companion object {
        const val CLOSE_DELAY_MS = 120_000L
        private const val COMMAND_TIMEOUT_MS = 2_500L
        private const val INFO_INTERVAL_MS = 200L
        private const val MAX_RECENT_HITS = 32
    }
}

internal fun com.google.ar.core.Pose.toDomain() = Pose(Vector3(tx(), ty(), tz()), Quaternion(qx(), qy(), qz(), qw()))

internal fun Pose.toArCore() = com.google.ar.core.Pose(
    floatArrayOf(position.x, position.y, position.z),
    floatArrayOf(rotation.x, rotation.y, rotation.z, rotation.w),
)

internal fun TrackingState.toQuality() = when (this) {
    TrackingState.TRACKING -> TrackingQuality.NORMAL
    TrackingState.PAUSED -> TrackingQuality.LIMITED
    TrackingState.STOPPED -> TrackingQuality.NONE
}

/**
 * Phase 10: an RGBA8888 + 16-bit depth OpenGL ES 3 surface with [samples]× multisampling when the GPU offers it,
 * and the same surface without multisampling otherwise.
 */
internal class MsaaConfigChooser(private val samples: Int) : GLSurfaceView.EGLConfigChooser {
    override fun chooseConfig(egl: javax.microedition.khronos.egl.EGL10, display: javax.microedition.khronos.egl.EGLDisplay): javax.microedition.khronos.egl.EGLConfig {
        if (samples > 1) find(egl, display, samples)?.let { return it }
        return find(egl, display, 0) ?: error("No OpenGL ES 3 RGBA8888 surface on this device")
    }

    private fun find(egl: javax.microedition.khronos.egl.EGL10, display: javax.microedition.khronos.egl.EGLDisplay, samples: Int): javax.microedition.khronos.egl.EGLConfig? {
        val base = intArrayOf(
            javax.microedition.khronos.egl.EGL10.EGL_RED_SIZE, 8, javax.microedition.khronos.egl.EGL10.EGL_GREEN_SIZE, 8,
            javax.microedition.khronos.egl.EGL10.EGL_BLUE_SIZE, 8, javax.microedition.khronos.egl.EGL10.EGL_ALPHA_SIZE, 8,
            javax.microedition.khronos.egl.EGL10.EGL_DEPTH_SIZE, 16, javax.microedition.khronos.egl.EGL10.EGL_STENCIL_SIZE, 0,
            javax.microedition.khronos.egl.EGL10.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
        )
        val attribs = if (samples > 1) base + intArrayOf(javax.microedition.khronos.egl.EGL10.EGL_SAMPLE_BUFFERS, 1, javax.microedition.khronos.egl.EGL10.EGL_SAMPLES, samples, javax.microedition.khronos.egl.EGL10.EGL_NONE)
        else base + intArrayOf(javax.microedition.khronos.egl.EGL10.EGL_NONE)
        val count = IntArray(1)
        if (!egl.eglChooseConfig(display, attribs, null, 0, count) || count[0] <= 0) return null
        val configs = arrayOfNulls<javax.microedition.khronos.egl.EGLConfig>(count[0])
        if (!egl.eglChooseConfig(display, attribs, configs, count[0], count)) return null
        // eglChooseConfig returns "at least" matches: take the first with exactly 8 bits per channel.
        val value = IntArray(1)
        fun attr(c: javax.microedition.khronos.egl.EGLConfig, a: Int) = if (egl.eglGetConfigAttrib(display, c, a, value)) value[0] else -1
        return configs.filterNotNull().firstOrNull { c ->
            attr(c, javax.microedition.khronos.egl.EGL10.EGL_RED_SIZE) == 8 && attr(c, javax.microedition.khronos.egl.EGL10.EGL_GREEN_SIZE) == 8 &&
                attr(c, javax.microedition.khronos.egl.EGL10.EGL_BLUE_SIZE) == 8 && attr(c, javax.microedition.khronos.egl.EGL10.EGL_ALPHA_SIZE) == 8
        }.also { if (it != null) Logger.withTag("ArCoreEngine").i { "GL surface: ${if (samples > 1) "${samples}× MSAA" else "no MSAA"}" } }
    }

    private companion object {
        const val EGL_OPENGL_ES3_BIT = 0x40
    }
}
