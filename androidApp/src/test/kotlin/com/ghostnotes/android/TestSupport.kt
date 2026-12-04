package com.ghostnotes.android

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.domain.spatial.SpatialCapability
import com.ghostnotes.shared.domain.spatial.SpatialCapabilityChecker
import com.ghostnotes.shared.domain.spatial.SpatialPlatform
import com.ghostnotes.shared.platform.AudioPlayer
import com.ghostnotes.shared.platform.AudioPlayerFactory
import com.ghostnotes.shared.platform.AudioRecorder
import com.ghostnotes.shared.platform.FileExporter
import com.ghostnotes.shared.platform.MediaPicker
import com.ghostnotes.shared.platform.PickedImage
import com.ghostnotes.shared.platform.PlayerState
import com.ghostnotes.shared.platform.PlayerStatus
import com.ghostnotes.shared.platform.RecorderState
import com.ghostnotes.shared.platform.RecorderStatus
import com.ghostnotes.shared.platform.Recording
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import com.ghostnotes.shared.domain.spatial.CameraView
import com.ghostnotes.shared.domain.spatial.GeoCoordinate
import com.ghostnotes.shared.domain.spatial.GeoFix
import com.ghostnotes.shared.domain.spatial.HitKind
import com.ghostnotes.shared.domain.spatial.Mat4
import com.ghostnotes.shared.domain.spatial.Pose
import com.ghostnotes.shared.domain.spatial.Quaternions
import com.ghostnotes.shared.domain.spatial.RayMath
import com.ghostnotes.shared.domain.spatial.SurfaceKind
import com.ghostnotes.shared.domain.spatial.TrackingQuality
import com.ghostnotes.shared.domain.spatial.Vector3
import com.ghostnotes.shared.domain.spatial.cross
import com.ghostnotes.shared.domain.spatial.inverse
import com.ghostnotes.shared.domain.spatial.normalized
import com.ghostnotes.shared.domain.spatial.toMatrix
import com.ghostnotes.shared.domain.spatial.ar.AnchorState
import com.ghostnotes.shared.domain.spatial.ar.ArCameraCapabilities
import com.ghostnotes.shared.domain.spatial.ar.ArCameraControls
import com.ghostnotes.shared.domain.spatial.ar.ArDisplayOptions
import com.ghostnotes.shared.domain.spatial.DeviceHeading
import com.ghostnotes.shared.platform.HeadingProvider
import com.ghostnotes.shared.domain.spatial.ar.ArEngine
import com.ghostnotes.shared.domain.spatial.ar.ArFrameInfo
import com.ghostnotes.shared.domain.spatial.ar.ArHit
import com.ghostnotes.shared.domain.spatial.ar.ArNode
import com.ghostnotes.shared.domain.spatial.ar.ArSessionStatus
import com.ghostnotes.shared.domain.spatial.ar.ArSnapshot
import com.ghostnotes.shared.domain.spatial.ar.CapturedFrame
import com.ghostnotes.shared.domain.spatial.ar.ReferenceSighting
import com.ghostnotes.shared.domain.spatial.ar.ReferenceTarget
import com.ghostnotes.shared.domain.spatial.ar.ReferenceValidation
import com.ghostnotes.shared.domain.spatial.ar.TrackingFailure
import com.ghostnotes.shared.platform.LocationAvailability
import com.ghostnotes.shared.platform.LocationProvider
import org.koin.core.module.Module
import org.koin.dsl.module
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * The production app, with only the services that need real hardware replaced:
 *  - ARCore's availability check (Robolectric gives its service binding a null binder);
 *  - the camera / photo picker / "Save as" (they hand off to other apps, which a JVM test has none of);
 *  - the microphone recorder and player (Robolectric has no audio hardware).
 * The fakes return real data (a real JPEG, a real file), so everything after them is production code.
 */
class TestGhostNotesApplication : GhostNotesApplication() {
    override fun overrideModules(): List<Module> = listOf(
        module {
            single { FakeCapabilityChecker() }
            single<SpatialCapabilityChecker> { get<FakeCapabilityChecker>() }
            single { FakeMediaPicker() }
            single<MediaPicker> { get<FakeMediaPicker>() }
            single<FileExporter> { get<FakeMediaPicker>() }
            single<com.ghostnotes.shared.platform.FilePicker> { get<FakeMediaPicker>() }
            single<AudioRecorder> { FakeAudioRecorder(cacheDir) }
            single { AudioPlayerFactory { FakeAudioPlayer() } }
            // ARCore needs a certified device with a camera; the JVM has neither.
            single { FakeArEngine() }
            single<ArEngine> { get<FakeArEngine>() }
            // The JVM has no compass sensor.
            single { FakeHeadingProvider() }
            single<HeadingProvider> { get<FakeHeadingProvider>() }
            // No test ever reaches the real network: the tile server serves real OpenFreeMap tiles from test resources.
            single { FakeTileServer() }
            single<com.ghostnotes.shared.platform.HttpClient> { get<FakeTileServer>() }
            single { FakeExternalNavigator() }
            single<com.ghostnotes.shared.platform.ExternalNavigator> { get<FakeExternalNavigator>() }
            // Phase 9: Robolectric has no AndroidKeyStore and no biometric hardware; the fakes keep the same contracts.
            single<com.ghostnotes.shared.platform.SecureStore> { MemorySecureStore() }
            single { FakeBiometrics() }
            single<com.ghostnotes.shared.platform.BiometricAuthenticator> { get<FakeBiometrics>() }
            single { com.ghostnotes.shared.platform.StaticConnectivity(true) }
            single<com.ghostnotes.shared.platform.ConnectivityMonitor> { get<com.ghostnotes.shared.platform.StaticConnectivity>() }
            // Automatic backups and housekeeping start 20 s after launch on a device; UI tests trigger them explicitly.
            single { com.ghostnotes.shared.data.backup.SchedulerConfig(startDelayMs = -1) }
        },
    )
}

/** An in-memory stand-in for the Keystore-backed store (same contract: strings in, strings out). */
class MemorySecureStore : com.ghostnotes.shared.platform.SecureStore {
    private val values = java.util.concurrent.ConcurrentHashMap<String, String>()
    override fun putString(key: String, value: String): AppResult<Unit> { values[key] = value; return AppResult.Ok(Unit) }
    override fun getString(key: String): AppResult<String?> = AppResult.Ok(values[key])
    override fun remove(key: String): AppResult<Unit> { values.remove(key); return AppResult.Ok(Unit) }
    override val backendDescription: String = "Test memory store"
}

/**
 * Scripted biometrics: [next] decides what the "prompt" answers. Sealed secrets are kept per alias and released only on
 * success; [invalidateAll] simulates new fingerprints being enrolled (every key becomes unusable).
 */
class FakeBiometrics : com.ghostnotes.shared.platform.BiometricAuthenticator {
    var status = com.ghostnotes.shared.platform.BiometricStatus.AVAILABLE
    var next: com.ghostnotes.shared.platform.BiometricOutcome<Unit> = com.ghostnotes.shared.platform.BiometricOutcome.Success(Unit)
    val secrets = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
    var prompts = 0
    override fun status() = status
    override val label = "Fingerprint or face"
    override suspend fun seal(alias: String, secret: ByteArray, reason: String): com.ghostnotes.shared.platform.BiometricOutcome<ByteArray> {
        prompts++
        return when (val n = next) {
            is com.ghostnotes.shared.platform.BiometricOutcome.Success -> { secrets[alias] = secret.copyOf(); com.ghostnotes.shared.platform.BiometricOutcome.Success(alias.encodeToByteArray()) }
            else -> @Suppress("UNCHECKED_CAST") (n as com.ghostnotes.shared.platform.BiometricOutcome<ByteArray>)
        }
    }
    override suspend fun open(alias: String, handle: ByteArray, reason: String): com.ghostnotes.shared.platform.BiometricOutcome<ByteArray> {
        prompts++
        val s = secrets[alias] ?: return com.ghostnotes.shared.platform.BiometricOutcome.KeyInvalidated
        return when (val n = next) {
            is com.ghostnotes.shared.platform.BiometricOutcome.Success -> com.ghostnotes.shared.platform.BiometricOutcome.Success(s.copyOf())
            else -> @Suppress("UNCHECKED_CAST") (n as com.ghostnotes.shared.platform.BiometricOutcome<ByteArray>)
        }
    }
    override fun forget(alias: String) { secrets.remove(alias) }
    fun invalidateAll() = secrets.clear()
}

/**
 * A scripted AR device: a camera 1.4 m above a textured floor, looking 1.5 m ahead. Hit tests,
 * anchors, recognised images and the captured camera image are all controlled by the test. The
 * captured image is a real ray-traced view of the floor, so reference capture, rectification,
 * PNG encoding and storage run the production code on real pixels.
 */
class FakeArEngine : ArEngine {
    override val platform = SpatialPlatform.ARCORE
    override val status = MutableStateFlow<ArSessionStatus>(ArSessionStatus.NotStarted)
    override val frame = MutableStateFlow(ArFrameInfo(tracking = TrackingQuality.NORMAL, failure = TrackingFailure.NONE, horizontalPlanes = 2, verticalPlanes = 1, featurePoints = 320))
    override val sightings = MutableStateFlow<Map<String, ReferenceSighting>>(emptyMap())
    override val restoredAnchors = MutableStateFlow<Map<String, String>>(emptyMap())
    override val supportsSpatialMaps = false
    @Volatile var sessionId = "fake-session-1"
    override val activeSessionId: String? get() = if (status.value is ArSessionStatus.Running || status.value is ArSessionStatus.Paused) sessionId else null

    val anchors = java.util.concurrent.ConcurrentHashMap<String, AnchorState>()
    @Volatile var drawn: List<ArNode> = emptyList()
    @Volatile var targets: List<ReferenceTarget> = emptyList()
    @Volatile var acceptReferences = true
    @Volatile var lastDisplayOptions = ArDisplayOptions()
    @Volatile var lastCameraControls = ArCameraControls()
    @Volatile var resets = 0
    override val cameraCapabilities = MutableStateFlow(ArCameraCapabilities(torch = true, focusControl = true))
    // The viewport matches the test screen (393×852 dp at xxhdpi), as the GL view would on a phone.
    @Volatile var camera: CameraView = cameraLookingAt(Vector3(0f, 1.4f, 0f), Vector3(0f, 0f, -1.5f), 1179, 2556)
    @Volatile var nextHit: ArHit = floorHit(Vector3(0f, 0f, -1.5f))
    private var n = 0

    fun floorHit(p: Vector3) = ArHit(Pose(p), SurfaceKind.HORIZONTAL_UPWARD, HitKind.PLANE, (p - camera.cameraPose.position).length(), 1)

    fun newSession(id: String) {
        anchors.clear()
        sightings.value = emptyMap()
        sessionId = id
        status.value = ArSessionStatus.Running(id)
    }

    override fun snapshot() = ArSnapshot(camera, HashMap(anchors), frame.value.tracking)
    override suspend fun hitTest(xPx: Float, yPx: Float): ArHit? = if (status.value is ArSessionStatus.Running) nextHit else null
    override suspend fun createAnchor(hit: ArHit, name: String): String = createAnchorAt(hit.pose, name)
    override suspend fun createAnchorAt(pose: Pose, name: String): String {
        val key = synchronized(this) { "anchor-${++n}" }
        anchors[key] = AnchorState(pose, TrackingQuality.NORMAL)
        return key
    }
    override fun releaseAnchor(key: String) { anchors.remove(key) }
    override fun setScene(nodes: List<ArNode>) { drawn = nodes }
    override fun setDisplayOptions(options: ArDisplayOptions) { lastDisplayOptions = options }
    override fun setCameraControls(controls: ArCameraControls) { lastCameraControls = controls }
    override suspend fun resetTracking(): Boolean {
        if (status.value !is ArSessionStatus.Running) return false
        resets++
        newSession("fake-session-reset-$resets")
        return true
    }

    /** The "finished frame": a real JPEG of the ray-traced floor (the fake draws no ghosts into it). */
    override suspend fun captureView(maxDimension: Int): ByteArray? = if (status.value is ArSessionStatus.Running) render().hintJpeg else null

    override suspend fun captureFrame(maxHintDimension: Int): CapturedFrame = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { render() }

    /**
     * Ray-traces the floor at a third of the screen resolution (a real read-back is full size, but
     * the maths is resolution-independent: rectification works in normalised device coordinates).
     */
    private fun render(): CapturedFrame {
        val k = 3
        val w = camera.viewportWidth / k
        val h = camera.viewportHeight / k
        val luma = ByteArray(w * h)
        // Plain JVM imaging (javax.imageio): Robolectric's Bitmap is not safe off the main thread.
        val hint = java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_RGB)
        for (py in 0 until h) for (px in 0 until w) {
            val ray = camera.rayThrough((px + 0.5f) * k, (py + 0.5f) * k)!!
            val t = RayMath.intersectPlane(ray, Vector3.ZERO, Vector3(0f, 1f, 0f))
            val g = if (t == null) 40 else ray.at(t).let { floorPattern(it.x, it.z) }
            luma[(h - 1 - py) * w + px] = g.toByte() // OpenGL read-back order: bottom row first
            hint.setRGB(px, py, (g shl 16) or (g shl 8) or g)
        }
        val jpeg = ByteArrayOutputStream().also { javax.imageio.ImageIO.write(hint, "jpg", it) }.toByteArray()
        return CapturedFrame(luma, w, h, rowsBottomUp = true, camera = camera, hintJpeg = jpeg)
    }

    override fun encodeGrayPng(gray: ByteArray, size: Int): ByteArray {
        val img = java.awt.image.BufferedImage(size, size, java.awt.image.BufferedImage.TYPE_BYTE_GRAY)
        img.raster.setDataElements(0, 0, size, size, gray)
        return ByteArrayOutputStream().also { javax.imageio.ImageIO.write(img, "png", it) }.toByteArray()
    }

    override suspend fun validateReference(png: ByteArray, physicalWidthM: Float) =
        if (acceptReferences) ReferenceValidation(true) else ReferenceValidation(false, message = "This surface has too little detail to be recognised later")

    override suspend fun setReferenceTargets(targets: List<ReferenceTarget>): Int { this.targets = targets; return targets.size }
    override suspend fun saveSpatialMap(): ByteArray? = null
    override suspend fun restoreSpatialMap(bytes: ByteArray, anchors: Map<String, String>) = false
    override fun nativeAnchorId(key: String): String? = null
    override fun createView(host: Any): Any = android.widget.FrameLayout(host as android.content.Context).apply { setBackgroundColor(Color.rgb(40, 46, 52)) }
    override fun onHostResumed(host: Any) { status.value = ArSessionStatus.Running(sessionId) }
    override fun onHostPaused() { status.value = ArSessionStatus.Paused(sessionId) }
    override fun requestInstall(host: Any) = Unit

    companion object {
        fun floorPattern(x: Float, z: Float): Int =
            (128 + 80 * kotlin.math.sin(x * 23f) * kotlin.math.cos(z * 17f) + 30 * kotlin.math.sin((x - z) * 47f)).toInt().coerceIn(0, 255)

        fun cameraLookingAt(position: Vector3, target: Vector3, w: Int, h: Int): CameraView {
            val z = (position - target).normalized()
            val x = (Vector3(0f, 1f, 0f) cross z).normalized()
            val y = (z cross x).normalized()
            val pose = Pose(position, Quaternions.fromBasis(x, y, z))
            return CameraView(pose.inverse().toMatrix(), Mat4.perspective(Quaternions.degToRad(60f), w.toFloat() / h, 0.05f, 100f), w, h, pose)
        }
    }
}

/** ARCore's availability check. Unsupported by default (Robolectric has no AR); tests of the AR view set it supported. */
class FakeCapabilityChecker : SpatialCapabilityChecker {
    override val capability = MutableStateFlow(SpatialCapability(SpatialPlatform.ARCORE, SpatialCapability.Availability.UNSUPPORTED, detail = "Robolectric"))
    override suspend fun refresh() = capability.value
    fun supported() { capability.value = SpatialCapability(SpatialPlatform.ARCORE, SpatialCapability.Availability.SUPPORTED, supportsVerticalPlanes = true) }
}

/** A compass the test points: [heading] null means "no reading yet". */
class FakeHeadingProvider : HeadingProvider {
    val heading = MutableStateFlow<DeviceHeading?>(DeviceHeading(0.0, 15.0, 1))
    override fun isAvailable() = true
    override fun headings(near: GeoCoordinate?): kotlinx.coroutines.flow.Flow<DeviceHeading> =
        kotlinx.coroutines.flow.flow { heading.collect { if (it != null) emit(it) } }
}

/** A GPS that always reports the same fix. */
class FakeLocationProvider(val fix: GeoFix = GeoFix(GeoCoordinate(23.7808, 90.2792), 4.0, timestampMillis = 1)) : LocationProvider {
    override fun availability() = LocationAvailability.AVAILABLE
    override suspend fun lastKnown() = fix
    override suspend fun currentFix(timeout: kotlin.time.Duration): AppResult<GeoFix> = AppResult.Ok(fix)
    override fun updates(intervalMillis: Long): kotlinx.coroutines.flow.Flow<GeoFix> = kotlinx.coroutines.flow.flow {
        emit(fix)
        kotlinx.coroutines.awaitCancellation()
    }
}


class FakeMediaPicker : MediaPicker, FileExporter, com.ghostnotes.shared.platform.FilePicker {
    val exported = mutableListOf<Pair<String, ByteArray>>()
    var picks = 0
    /** What the system file picker returns next (null: the user cancelled). */
    @Volatile var nextFile: com.ghostnotes.shared.platform.PickedFile? = null

    override suspend fun pickFile(mimeTypes: List<String>, maxBytes: Long): AppResult<com.ghostnotes.shared.platform.PickedFile?> = AppResult.Ok(nextFile)

    /** A real 640×480 JPEG with a gradient and a circle, so crops, rotations and renders have content. */
    fun samplePhoto(): PickedImage {
        val bmp = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        for (y in 0 until 480 step 8) c.drawRect(0f, y.toFloat(), 640f, y + 8f, Paint().apply { color = Color.rgb(20 + y / 3, 90, 160 - y / 4) })
        c.drawCircle(320f, 240f, 120f, Paint().apply { color = Color.rgb(142, 184, 157) })
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 90, out)
        return PickedImage(out.toByteArray(), "image/jpeg", 640, 480)
    }

    override suspend fun capturePhoto(): AppResult<PickedImage?> = AppResult.Ok(samplePhoto().also { picks++ })
    override suspend fun pickImage(): AppResult<PickedImage?> = AppResult.Ok(samplePhoto().also { picks++ })
    override fun hasCamera(): Boolean = true
    override suspend fun export(suggestedName: String, mimeType: String, bytes: ByteArray): AppResult<Boolean> {
        exported += suggestedName to bytes
        return AppResult.Ok(true)
    }
}

class FakeAudioRecorder(private val dir: File) : AudioRecorder {
    private val _state = MutableStateFlow(RecorderState())
    override val state: StateFlow<RecorderState> = _state
    override val canPause = true
    private var file: File? = null
    @Volatile var lastMode: com.ghostnotes.shared.platform.RecordingMode? = null

    override suspend fun start(mode: com.ghostnotes.shared.platform.RecordingMode): AppResult<Unit> {
        lastMode = mode
        file = File(dir, "fake-rec-${System.nanoTime()}.m4a").apply { writeBytes(ByteArray(4096) { (it % 251).toByte() }) }
        _state.value = RecorderState(RecorderStatus.RECORDING, 0, 0.6f)
        return AppResult.Ok(Unit)
    }
    override fun pause(): AppResult<Unit> { _state.update { it.copy(status = RecorderStatus.PAUSED, elapsedMs = 1_500) }; return AppResult.Ok(Unit) }
    override fun resume(): AppResult<Unit> { _state.update { it.copy(status = RecorderStatus.RECORDING) }; return AppResult.Ok(Unit) }
    override suspend fun stop(): AppResult<Recording> {
        val f = file ?: return AppResult.Err(com.ghostnotes.shared.core.AppError.Validation("not recording"))
        _state.value = RecorderState(RecorderStatus.STOPPED, 3_200)
        return AppResult.Ok(Recording(f.absolutePath, "audio/mp4", "m4a", 3_200, List(64) { ((it * 37) % 100) / 100f }))
    }
    override fun discard() { file?.delete(); file = null; _state.value = RecorderState() }
}

/**
 * A player whose clock really runs: while playing, the position advances with the playback speed (in real time),
 * and it stops at the end of its window like the platform players, so multi-clip playback, looping and speed are
 * exercised for real by the shared [com.ghostnotes.shared.platform.ProgramPlayer].
 */
class FakeAudioPlayer : AudioPlayer {
    private val _state = MutableStateFlow(PlayerState())
    override val state: StateFlow<PlayerState> = _state
    private var windowStart = 0L
    private var windowEnd = DURATION
    @Volatile var currentSpeed = 1f
    @Volatile var currentVolume = 1f
    private var clock: java.util.Timer? = null
    val loadedPaths = java.util.concurrent.CopyOnWriteArrayList<String>()

    init { created += this }

    override suspend fun load(path: String): AppResult<Long> {
        if (!File(path).exists()) return AppResult.Err(com.ghostnotes.shared.core.AppError.NotFound(path))
        stopClock()
        loadedPaths += path
        windowStart = 0; windowEnd = DURATION
        _state.value = PlayerState(PlayerStatus.READY, 0, DURATION)
        return AppResult.Ok(DURATION)
    }
    override fun setWindow(startMs: Long, endMs: Long) {
        windowStart = startMs.coerceIn(0, DURATION); windowEnd = endMs.coerceIn(windowStart, DURATION)
        val p = _state.value.positionMs
        if (p < windowStart || p > windowEnd) _state.update { it.copy(positionMs = windowStart) }
    }
    override fun play() {
        if (_state.value.positionMs < windowStart || _state.value.positionMs >= windowEnd - 20) _state.update { it.copy(positionMs = windowStart) }
        _state.update { it.copy(status = PlayerStatus.PLAYING) }
        stopClock()
        clock = java.util.Timer(true).apply {
            scheduleAtFixedRate(object : java.util.TimerTask() {
                override fun run() {
                    val next = _state.value.positionMs + (TICK * currentSpeed).toLong()
                    if (next >= windowEnd) {
                        stopClock()
                        _state.update { it.copy(status = PlayerStatus.COMPLETED, positionMs = windowStart) }
                    } else _state.update { it.copy(positionMs = next) }
                }
            }, TICK, TICK)
        }
    }
    private fun stopClock() { clock?.cancel(); clock = null }
    override fun pause() { stopClock(); _state.update { it.copy(status = PlayerStatus.PAUSED) } }
    override fun seekTo(positionMs: Long) = _state.update { it.copy(positionMs = positionMs.coerceIn(windowStart, windowEnd)) }
    override fun setSpeed(speed: Float) { currentSpeed = speed }
    override fun setVolume(volume: Float) { currentVolume = volume }
    override fun release() { stopClock(); _state.value = PlayerState() }

    companion object {
        const val DURATION = 3_200L
        const val TICK = 20L
        val created = java.util.concurrent.CopyOnWriteArrayList<FakeAudioPlayer>()
    }
}


/**
 * OpenFreeMap as the app sees it: the TileJSON and real vector tiles of west Dhaka (fetched once from
 * tiles.openfreemap.org into test resources, ODbL © OpenStreetMap contributors). Tiles outside the
 * fixtures get the nearest fixture of the same zoom, so downloads of any area complete.
 */
class FakeTileServer : com.ghostnotes.shared.platform.HttpClient {
    @Volatile var online = true
    val requested = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val inFlight = java.util.concurrent.atomic.AtomicInteger()
    @Volatile var maxInFlight = 0

    private fun fixture(name: String): ByteArray? = javaClass.getResourceAsStream("/tiles/$name.pbf")?.use { it.readBytes() }

    override suspend fun get(url: String, headers: Map<String, String>, timeoutMillis: Long): AppResult<com.ghostnotes.shared.platform.HttpResponse> {
        requested += url
        if (!online) return AppResult.Err(com.ghostnotes.shared.core.AppError.Network("offline (test)"))
        val n = inFlight.incrementAndGet()
        synchronized(this) { maxInFlight = maxOf(maxInFlight, n) }
        try {
            kotlinx.coroutines.delay(5)
            if (url == com.ghostnotes.shared.domain.map.MapTileService.TILEJSON_URL) {
                return AppResult.Ok(com.ghostnotes.shared.platform.HttpResponse(200, """{"tilejson":"3.0.0","tiles":["https://tiles.test/planet/fixture/{z}/{x}/{y}.pbf"]}""".encodeToByteArray()))
            }
            val m = Regex("""/(\d+)/(\d+)/(\d+)\.pbf$""").find(url) ?: return AppResult.Ok(com.ghostnotes.shared.platform.HttpResponse(404, ByteArray(0)))
            val (z, x, y) = m.destructured
            val body = fixture("$z-$x-$y") ?: when (z.toInt()) {
                14 -> fixture("14-12300-7077")
                13 -> fixture("13-6150-3538")
                else -> fixture("12-3075-1769")
            }
            return AppResult.Ok(com.ghostnotes.shared.platform.HttpResponse(200, body ?: ByteArray(0)))
        } finally {
            inFlight.decrementAndGet()
        }
    }
}

class FakeExternalNavigator : com.ghostnotes.shared.platform.ExternalNavigator {
    val opened = java.util.concurrent.CopyOnWriteArrayList<Pair<GeoCoordinate, String>>()
    override fun openDirections(destination: GeoCoordinate, label: String): AppResult<Unit> { opened += destination to label; return AppResult.Ok(Unit) }
}

/** A GPS the test can move: every new position is a new live fix. */
class MovableGps(start: GeoCoordinate = GeoCoordinate(23.7808, 90.2792), accuracy: Double = 4.0) : LocationProvider {
    private var t = 1L
    val fix = MutableStateFlow(GeoFix(start, accuracy, timestampMillis = t))
    fun moveTo(c: GeoCoordinate, accuracy: Double = 4.0) { fix.value = GeoFix(c, accuracy, timestampMillis = ++t) }
    override fun availability() = LocationAvailability.AVAILABLE
    override suspend fun lastKnown() = fix.value
    override suspend fun currentFix(timeout: kotlin.time.Duration): AppResult<GeoFix> = AppResult.Ok(fix.value)
    override fun updates(intervalMillis: Long): kotlinx.coroutines.flow.Flow<GeoFix> = fix
}
