package com.ghostnotes.shared.platform.ar

import co.touchlab.kermit.Logger
import com.ghostnotes.shared.core.AppClock
import com.ghostnotes.shared.domain.model.MaterialKind
import com.ghostnotes.shared.domain.spatial.Axes
import com.ghostnotes.shared.domain.spatial.CameraView
import com.ghostnotes.shared.domain.spatial.HitKind
import com.ghostnotes.shared.domain.spatial.Mat4
import com.ghostnotes.shared.domain.spatial.MountStyle
import com.ghostnotes.shared.domain.spatial.Pose
import com.ghostnotes.shared.domain.spatial.Poses
import com.ghostnotes.shared.domain.spatial.Quaternions
import com.ghostnotes.shared.domain.spatial.SpatialPlatform
import com.ghostnotes.shared.domain.spatial.SurfaceKind
import com.ghostnotes.shared.domain.spatial.TrackingQuality
import com.ghostnotes.shared.domain.spatial.Vector3
import com.ghostnotes.shared.domain.spatial.ar.AnchorState
import com.ghostnotes.shared.domain.spatial.ar.ArCameraCapabilities
import com.ghostnotes.shared.domain.spatial.ar.ArCameraControls
import com.ghostnotes.shared.domain.spatial.ar.ArMotion
import com.ghostnotes.shared.domain.spatial.ar.AudioVisual
import com.ghostnotes.shared.domain.spatial.ar.CardBacking
import com.ghostnotes.shared.domain.spatial.ar.ArDisplayOptions
import com.ghostnotes.shared.domain.spatial.ar.ArEngine
import com.ghostnotes.shared.domain.spatial.ar.ArFrameInfo
import com.ghostnotes.shared.domain.spatial.ar.ArHit
import com.ghostnotes.shared.domain.spatial.ar.ArNode
import com.ghostnotes.shared.domain.spatial.ar.ArNodeGeometry
import com.ghostnotes.shared.domain.spatial.ar.ArSessionStatus
import com.ghostnotes.shared.domain.spatial.ar.ArSnapshot
import com.ghostnotes.shared.domain.spatial.ar.ArTexture
import com.ghostnotes.shared.domain.spatial.ar.ArVisual
import com.ghostnotes.shared.domain.spatial.ar.CapturedFrame
import com.ghostnotes.shared.domain.spatial.ar.LightEstimate
import com.ghostnotes.shared.domain.spatial.ar.PlacementGeometry
import com.ghostnotes.shared.domain.spatial.ar.ReferenceSighting
import com.ghostnotes.shared.domain.spatial.ar.ReferenceTarget
import com.ghostnotes.shared.domain.spatial.ar.ReferenceValidation
import com.ghostnotes.shared.domain.spatial.ar.RenderMesh
import com.ghostnotes.shared.domain.spatial.ar.ScenePicker
import com.ghostnotes.shared.domain.spatial.ar.TrackingFailure
import com.ghostnotes.shared.domain.spatial.ar.WorldMappingStatus
import com.ghostnotes.shared.domain.spatial.normalized
import com.ghostnotes.shared.domain.spatial.relative
import com.ghostnotes.shared.domain.spatial.distanceTo
import com.ghostnotes.shared.domain.spatial.dot
import com.ghostnotes.shared.domain.spatial.cross
import com.ghostnotes.shared.domain.spatial.times
import com.ghostnotes.shared.domain.spatial.unaryMinus
import com.ghostnotes.shared.domain.spatial.toMatrix
import com.ghostnotes.shared.domain.spatial.yawRadians
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.useContents
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import platform.ARKit.ARAnchor
import platform.ARKit.ARCamera
import platform.ARKit.AREnvironmentTexturing
import platform.ARKit.ARFrameSemanticPersonSegmentationWithDepth
import platform.ARKit.ARFrameSemanticSceneDepth
import platform.ARKit.ARHitTestResult
import platform.ARKit.ARHitTestResultTypeEstimatedHorizontalPlane
import platform.ARKit.ARHitTestResultTypeEstimatedVerticalPlane
import platform.ARKit.ARHitTestResultTypeFeaturePoint
import platform.ARKit.ARImageAnchor
import platform.ARKit.ARPlaneAnchor
import platform.ARKit.ARPlaneAnchorAlignment
import platform.ARKit.ARPlaneDetectionHorizontal
import platform.ARKit.ARPlaneDetectionVertical
import platform.ARKit.ARReferenceImage
import platform.ARKit.ARSCNPlaneGeometry
import platform.ARKit.ARSCNView
import platform.ARKit.ARSCNDebugOptionShowFeaturePoints
import platform.ARKit.ARSCNViewDelegateProtocol
import platform.ARKit.ARSession
import platform.ARKit.ARSessionDelegateProtocol
import platform.ARKit.ARSessionRunOptionRemoveExistingAnchors
import platform.ARKit.ARSessionRunOptionResetTracking
import platform.ARKit.ARTrackingState
import platform.ARKit.ARTrackingStateReason
import platform.ARKit.ARWorldMap
import platform.ARKit.ARWorldMappingStatus
import platform.ARKit.ARWorldTrackingConfiguration
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGBitmapContextCreateImage
import platform.CoreGraphics.CGColorSpaceCreateDeviceGray
import platform.CoreGraphics.CGColorSpaceCreateDeviceRGB
import platform.CoreGraphics.CGContextDrawImage
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageGetHeight
import platform.CoreGraphics.CGImageGetWidth
import platform.CoreGraphics.CGImageRef
import platform.CoreGraphics.CGPointMake
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGRectZero
import platform.CoreGraphics.kCGBitmapByteOrder32Little
import platform.Foundation.NSData
import platform.Foundation.NSKeyedArchiver
import platform.Foundation.NSKeyedUnarchiver
import platform.Foundation.NSNumber
import platform.Foundation.NSSet
import platform.Foundation.create
import platform.Foundation.setWithArray
import platform.ImageIO.kCGImagePropertyOrientationUp
import platform.SceneKit.SCNBox
import platform.SceneKit.SCNGeometry
import platform.SceneKit.SCNGeometryElement
import platform.SceneKit.SCNGeometryPrimitiveTypeTriangles
import platform.SceneKit.SCNGeometrySource
import platform.SceneKit.SCNGeometrySourceSemanticColor
import platform.SceneKit.SCNGeometrySourceSemanticNormal
import platform.SceneKit.SCNGeometrySourceSemanticVertex
import platform.SceneKit.SCNHitTestIgnoreHiddenNodesKey
import platform.SceneKit.SCNHitTestOptionCategoryBitMask
import platform.SceneKit.SCNHitTestResult
import platform.SceneKit.SCNLightingModelConstant
import platform.SceneKit.SCNLightingModelPhysicallyBased
import platform.SceneKit.SCNMaterial
import platform.SceneKit.SCNMatrix4
import platform.SceneKit.SCNNode
import platform.SceneKit.SCNPlane
import platform.SceneKit.SCNSceneRendererProtocol
import platform.SceneKit.SCNTorus
import platform.SceneKit.SCNVector3Make
import platform.CoreGraphics.CGSizeMake
import platform.Foundation.NSError
import kotlinx.cinterop.readValue
import platform.AVFoundation.AVCaptureDevice
import platform.AVFoundation.AVCaptureTorchModeOff
import platform.AVFoundation.AVCaptureTorchModeOn
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.hasTorch
import platform.AVFoundation.torchMode
import platform.UIKit.UIColor
import platform.UIKit.UIImage
import platform.UIKit.UIImagePNGRepresentation
import platform.UIKit.UIImageJPEGRepresentation
import platform.UIKit.UIScreen
import platform.UIKit.UIGraphicsBeginImageContextWithOptions
import platform.UIKit.UIGraphicsEndImageContext
import platform.UIKit.UIGraphicsGetImageFromCurrentImageContext
import platform.darwin.NSObject
import platform.darwin.dispatch_after
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_time
import platform.darwin.DISPATCH_TIME_NOW
import platform.posix.memcpy
import kotlin.concurrent.AtomicReference
import kotlin.math.max
import kotlin.math.min
import kotlin.uuid.Uuid

/**
 * ARKit implementation of [ArEngine], rendered with SceneKit (`ARSCNView`).
 *
 * Kotlin/Native cannot read ARKit's SIMD matrix types, so poses are taken from SceneKit nodes
 * (`SCNMatrix4`) instead: ARKit keeps a node for every ARAnchor in sync, the camera is
 * `pointOfView`, and hit tests use SceneKit against the detected plane geometry, with ARKit's
 * feature-point / estimated-plane hit test (distance along the camera ray) as a fallback.
 *
 * "Anchors" handed to shared code are SceneKit nodes attached to an ARKit anchor's node (a plane or a
 * recognised image), so they follow ARKit's corrections. Their stored id is the ARKit anchor's UUID
 * plus the local offset, which is what lets a saved ARWorldMap bring them back in a later session.
 *
 * ⚠ This file compiles on every build but has not been run: that needs a Mac and an iPhone.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
class ArKitEngine(private val clock: AppClock) : ArEngine {
    private val log = Logger.withTag("ArKitEngine")
    override val platform = SpatialPlatform.ARKIT

    private val _status = MutableStateFlow<ArSessionStatus>(ArSessionStatus.NotStarted)
    override val status: StateFlow<ArSessionStatus> = _status.asStateFlow()
    private val _frame = MutableStateFlow(ArFrameInfo(worldMapping = WorldMappingStatus.NOT_AVAILABLE))
    override val frame: StateFlow<ArFrameInfo> = _frame.asStateFlow()
    private val _sightings = MutableStateFlow<Map<String, ReferenceSighting>>(emptyMap())
    override val sightings: StateFlow<Map<String, ReferenceSighting>> = _sightings.asStateFlow()
    private val _restored = MutableStateFlow<Map<String, String>>(emptyMap())
    override val restoredAnchors: StateFlow<Map<String, String>> = _restored.asStateFlow()
    override val supportsSpatialMaps: Boolean = true

    private var sessionId: String? = null
    override val activeSessionId: String? get() = sessionId

    private var view: ARSCNView? = null
    private val delegate = Delegate()
    private val scene = AtomicReference<List<ArNode>>(emptyList())
    private val options = AtomicReference(ArDisplayOptions())
    private val latest = AtomicReference<ArSnapshot?>(null)

    /** Our anchor nodes (key → node attached under an ARKit anchor's node or the root). */
    private val anchorNodes = HashMap<String, SCNNode>()
    /** key → (ARKit anchor UUID or "root", local pose under it). */
    private val anchorOrigins = HashMap<String, Pair<String, Pose>>()
    private val arAnchorNodes = HashMap<String, SCNNode>() // ARKit anchor UUID → its node
    private val planeAlignment = HashMap<String, Boolean>() // UUID → vertical?
    private val imageAnchors = HashMap<String, ARImageAnchor>()
    private val renderNodes = HashMap<String, SCNNode>()
    private val textureImages = HashMap<String, UIImage>()
    private var shadowImage: UIImage? = null
    private var referenceImages: List<ARReferenceImage> = emptyList()
    private var pendingMap: ARWorldMap? = null
    private var pendingRestores: Map<String, String> = emptyMap()
    private var closeToken = 0
    private var lastInfoAt = 0L
    private var frames = 0
    private var controls = ArCameraControls()
    private val _cameraCapabilities = MutableStateFlow(ArCameraCapabilities(torch = primaryCameraHasTorch(), focusControl = true))
    override val cameraCapabilities: StateFlow<ArCameraCapabilities> = _cameraCapabilities.asStateFlow()
    // Animation bookkeeping (main thread).
    private val firstSeen = HashMap<String, Long>()
    private val lastSeen = HashMap<String, Long>()
    private val selectedSince = HashMap<String, Long>()

    // ───────────── Host lifecycle (main thread) ─────────────

    override fun createView(host: Any): Any {
        val v = ARSCNView(frame = CGRectZero.readValue())
        v.delegate = delegate
        v.session.delegate = delegate
        v.automaticallyUpdatesLighting = true
        v.autoenablesDefaultLighting = true
        view = v
        return v
    }

    override fun onHostResumed(host: Any) {
        closeToken++
        if (!ARWorldTrackingConfiguration.isSupported) {
            _status.value = ArSessionStatus.Unsupported("This device does not support ARKit world tracking.")
            return
        }
        val v = view ?: return
        val fresh = sessionId == null
        if (fresh) sessionId = Uuid.random().toString()
        run(v.session, reset = fresh || pendingMap != null)
        _status.value = ArSessionStatus.Running(sessionId!!)
    }

    override fun onHostPaused() {
        view?.session?.pause()
        sessionId?.let { _status.value = ArSessionStatus.Paused(it) }
        val token = ++closeToken
        dispatch_after(dispatch_time(DISPATCH_TIME_NOW, CLOSE_DELAY_NS), dispatch_get_main_queue()) {
            if (token == closeToken) closeSession()
        }
    }

    override fun requestInstall(host: Any) = Unit // ARKit is part of iOS.

    private fun run(session: ARSession, reset: Boolean) {
        val c = ARWorldTrackingConfiguration()
        c.planeDetection = ARPlaneDetectionHorizontal or ARPlaneDetectionVertical
        c.environmentTexturing = AREnvironmentTexturing.AREnvironmentTexturingAutomatic
        c.lightEstimationEnabled = true
        var semantics = c.frameSemantics
        if (ARWorldTrackingConfiguration.supportsFrameSemantics(ARFrameSemanticSceneDepth)) semantics = semantics or ARFrameSemanticSceneDepth
        // Phase 10 occlusion: ARSCNView hides virtual content behind people when the configuration segments them
        // (A12 chip or newer). Scene-mesh occlusion of walls and furniture is not implemented on iOS.
        if (options.value.occlusion && ARWorldTrackingConfiguration.supportsFrameSemantics(ARFrameSemanticPersonSegmentationWithDepth)) {
            semantics = semantics or ARFrameSemanticPersonSegmentationWithDepth
        }
        c.frameSemantics = semantics
        occlusionRunning = semantics and ARFrameSemanticPersonSegmentationWithDepth != 0uL
        c.detectionImages = NSSet.setWithArray(referenceImages) as Set<*>
        c.maximumNumberOfTrackedImages = 4
        c.autoFocusEnabled = controls.autoFocus
        pendingMap?.let { c.initialWorldMap = it }
        val opts = if (reset) ARSessionRunOptionResetTracking or ARSessionRunOptionRemoveExistingAnchors else 0u
        session.runWithConfiguration(c, opts)
        if (reset) clearNative()
        pendingMap = null
        applyTorch()
    }

    private fun primaryCameraHasTorch(): Boolean = AVCaptureDevice.defaultDeviceWithMediaType(AVMediaTypeVideo)?.hasTorch == true

    /**
     * The torch of the camera ARKit is using. ARKit exposes that device for configuration while the
     * session runs (iOS 16, the app's minimum).
     */
    private fun applyTorch() {
        val device = ARWorldTrackingConfiguration.configurableCaptureDeviceForPrimaryCamera ?: return
        if (!device.hasTorch) return
        if (!device.lockForConfiguration(null)) return
        device.torchMode = if (controls.torch) AVCaptureTorchModeOn else AVCaptureTorchModeOff
        device.unlockForConfiguration()
    }

    private fun clearNative() {
        anchorNodes.values.forEach { it.removeFromParentNode() }
        anchorNodes.clear()
        anchorOrigins.clear()
        arAnchorNodes.clear()
        planeAlignment.clear()
        imageAnchors.clear()
        renderNodes.values.forEach { it.removeFromParentNode() }
        renderNodes.clear()
        _sightings.value = emptyMap()
        _restored.value = emptyMap()
    }

    private fun closeSession() {
        if (sessionId == null) return
        log.i { "Closing ARKit session; its anchors are released" }
        view?.session?.pause()
        sessionId = null
        latest.value = null
        clearNative()
        _frame.value = ArFrameInfo(worldMapping = WorldMappingStatus.NOT_AVAILABLE)
        _status.value = ArSessionStatus.NotStarted
    }

    // ───────────── Public API ─────────────

    override fun snapshot(): ArSnapshot? = latest.value
    override fun setScene(nodes: List<ArNode>) { scene.value = nodes }
    override fun setDisplayOptions(options: ArDisplayOptions) {
        val occlusionChanged = options.occlusion != this.options.value.occlusion
        this.options.value = options
        // Phase 10: turning occlusion on or off changes the session configuration (no tracking reset).
        if (occlusionChanged) dispatch_after(dispatch_time(DISPATCH_TIME_NOW, 0), dispatch_get_main_queue()) {
            view?.session?.let { if (sessionId != null) run(it, reset = false) }
        }
    }

    /** Phase 10: the running configuration segments people for occlusion. */
    @kotlin.concurrent.Volatile private var occlusionRunning = false

    override fun setCameraControls(controls: ArCameraControls) {
        val focusChanged = controls.autoFocus != this.controls.autoFocus
        this.controls = controls
        dispatch_after(dispatch_time(DISPATCH_TIME_NOW, 0), dispatch_get_main_queue()) {
            val session = view?.session
            if (sessionId != null && session != null && focusChanged) run(session, reset = false) else applyTorch()
        }
    }

    override suspend fun resetTracking(): Boolean = withContext(Dispatchers.Main) {
        val v = view ?: return@withContext false
        if (sessionId == null) return@withContext false
        // A fresh world frame is a new session for shared code: all anchors are dropped and relocalized.
        sessionId = Uuid.random().toString()
        pendingMap = null
        run(v.session, reset = true)
        _status.value = ArSessionStatus.Running(sessionId!!)
        true
    }

    override suspend fun captureView(maxDimension: Int): ByteArray? = withContext(Dispatchers.Main) {
        val v = view ?: return@withContext null
        if (sessionId == null) return@withContext null
        val image = v.snapshot()
        val cg = image.CGImage ?: return@withContext null
        val w = CGImageGetWidth(cg).toDouble(); val h = CGImageGetHeight(cg).toDouble()
        val scale = min(1.0, maxDimension / max(w, h))
        val out = if (scale < 1.0) resize(image, w * scale, h * scale) else image
        UIImageJPEGRepresentation(out, 0.92)?.toByteArray()
    }

    override suspend fun hitTest(xPx: Float, yPx: Float): ArHit? = withContext(Dispatchers.Main) {
        val v = view ?: return@withContext null
        val snap = latest.value ?: return@withContext null
        // Shared code works in pixels (like Compose); SceneKit and ARKit hit tests take points.
        val point = CGPointMake(xPx / screenScale(), yPx / screenScale())
        // 1. Detected planes, through their SceneKit geometry: gives the exact point and normal.
        @Suppress("UNCHECKED_CAST")
        val hits = v.hitTest(point, mapOf<Any?, Any?>(SCNHitTestOptionCategoryBitMask to NSNumber(int = PLANE_CATEGORY), SCNHitTestIgnoreHiddenNodesKey to NSNumber(bool = false))) as List<SCNHitTestResult>
        hits.firstOrNull()?.let { h ->
            val p = h.worldCoordinates.useContents { Vector3(x, y, z) }
            val n = h.worldNormal.useContents { Vector3(x, y, z) }.normalized()
            val planeUuid = h.node.parentNode?.name
            val vertical = planeUuid?.let { planeAlignment[it] } ?: false
            val surface = if (vertical) SurfaceKind.VERTICAL else PlacementGeometry.classifyNormal(n)
            return@withContext ArHit(surfacePose(p, n), surface, HitKind.PLANE, (p - snap.camera.cameraPose.position).length(), tokenFor(planeUuid))
        }
        // 2. ARKit's estimated planes and feature points: only the distance is readable from Kotlin,
        //    so the point is placed that far along the camera ray.
        @Suppress("UNCHECKED_CAST")
        val ar = v.hitTest(point, ARHitTestResultTypeFeaturePoint or ARHitTestResultTypeEstimatedHorizontalPlane or ARHitTestResultTypeEstimatedVerticalPlane) as List<ARHitTestResult>
        val first = ar.firstOrNull() ?: return@withContext null
        val ray = snap.camera.rayThrough(xPx, yPx) ?: return@withContext null
        val p = ray.at(first.distance.toFloat())
        val (surface, normal) = when (first.type) {
            ARHitTestResultTypeEstimatedHorizontalPlane -> SurfaceKind.HORIZONTAL_UPWARD to Axes.UP
            ARHitTestResultTypeEstimatedVerticalPlane -> SurfaceKind.VERTICAL to (-ray.direction).let { Vector3(it.x, 0f, it.z).normalized() }
            else -> SurfaceKind.FREE_SPACE to Axes.UP
        }
        ArHit(surfacePose(p, normal), surface, if (surface == SurfaceKind.FREE_SPACE) HitKind.FEATURE_POINT else HitKind.DEPTH, first.distance.toFloat(), tokenFor(null))
    }

    private val hitParents = HashMap<Long, String?>()
    private var nextToken = 1L
    private fun tokenFor(parent: String?): Long { val t = nextToken++; hitParents[t] = parent; if (hitParents.size > 32) hitParents.remove(hitParents.keys.first()); return t }

    private fun surfacePose(p: Vector3, n: Vector3): Pose {
        val y = n.normalized()
        var x = Axes.X - y * (Axes.X dot y)
        if (x.length() < 1e-3f) x = Axes.Z - y * (Axes.Z dot y)
        x = x.normalized()
        return Pose(p, Quaternions.fromBasis(x, y, (x cross y).normalized()))
    }

    override suspend fun createAnchor(hit: ArHit, name: String): String? = withContext(Dispatchers.Main) {
        attach(hitParents[hit.token], hit.pose, name)
    }

    override suspend fun createAnchorAt(pose: Pose, name: String): String? = withContext(Dispatchers.Main) {
        // A recognised image is the most stable thing to hang a relocalized object on.
        val image = imageAnchors.entries.minByOrNull { (uuid, _) ->
            arAnchorNodes[uuid]?.let { nodePose(it).position.distanceTo(pose.position) } ?: Float.MAX_VALUE
        }?.key
        attach(image?.takeIf { arAnchorNodes[it]?.let { n -> nodePose(n).position.distanceTo(pose.position) < 3f } == true }, pose, name)
    }

    private fun attach(parentUuid: String?, world: Pose, name: String): String? {
        val v = view ?: return null
        val parent = parentUuid?.let { arAnchorNodes[it] } ?: v.scene?.rootNode ?: return null
        val parentWorld = nodePose(parent)
        val local = parentWorld.relative(world)
        val node = SCNNode()
        node.name = name
        node.transform = local.toScn()
        parent.addChildNode(node)
        val key = Uuid.random().toString()
        anchorNodes[key] = node
        anchorOrigins[key] = (parentUuid ?: ROOT) to local
        return key
    }

    override fun releaseAnchor(key: String) {
        dispatch_after(dispatch_time(DISPATCH_TIME_NOW, 0), dispatch_get_main_queue()) {
            anchorNodes.remove(key)?.removeFromParentNode()
            anchorOrigins.remove(key)
        }
    }

    override fun nativeAnchorId(key: String): String? {
        val (uuid, local) = anchorOrigins[key] ?: return null
        if (uuid == ROOT) return null // only ARKit anchors are saved in a world map
        val p = local.position; val q = local.rotation
        return "$uuid;${p.x},${p.y},${p.z},${q.x},${q.y},${q.z},${q.w}"
    }

    override suspend fun captureFrame(maxHintDimension: Int): CapturedFrame? = withContext(Dispatchers.Main) {
        val v = view ?: return@withContext null
        val snap = latest.value ?: return@withContext null
        // Hide virtual content for one synchronous snapshot, so only the camera image is captured.
        val hidden = (v.scene?.rootNode?.childNodes ?: emptyList<Any>()).filterIsInstance<SCNNode>().filter { !it.hidden }
        hidden.forEach { it.hidden = true }
        arAnchorNodes.values.forEach { n -> n.childNodes.filterIsInstance<SCNNode>().forEach { it.hidden = true } }
        val image = v.snapshot()
        hidden.forEach { it.hidden = false }
        arAnchorNodes.values.forEach { n -> n.childNodes.filterIsInstance<SCNNode>().forEach { it.hidden = false } }
        updatePlaneVisibility()
        val cg = image.CGImage ?: return@withContext null
        val w = CGImageGetWidth(cg).toInt(); val h = CGImageGetHeight(cg).toInt()
        val rgba = ByteArray(w * h * 4)
        rgba.usePinned { pinned ->
            val ctx = CGBitmapContextCreate(pinned.addressOf(0), w.convert(), h.convert(), 8u, (w * 4).convert(), CGColorSpaceCreateDeviceRGB(), CGImageAlphaInfo.kCGImageAlphaNoneSkipLast.value)
            CGContextDrawImage(ctx, CGRectMake(0.0, 0.0, w.toDouble(), h.toDouble()), cg)
        }
        val luma = ByteArray(w * h)
        var j = 0
        for (i in luma.indices) {
            val r = rgba[j].toInt() and 0xFF; val g = rgba[j + 1].toInt() and 0xFF; val b = rgba[j + 2].toInt() and 0xFF
            luma[i] = ((r * 77 + g * 150 + b * 29) shr 8).toByte()
            j += 4
        }
        val scale = min(1.0, maxHintDimension.toDouble() / max(w, h))
        val hint = if (scale < 1.0) resize(image, w * scale, h * scale) else image
        CapturedFrame(luma, w, h, rowsBottomUp = false, camera = snap.camera, hintJpeg = UIImageJPEGRepresentation(hint, 0.85)?.toByteArray())
    }

    private fun resize(image: UIImage, w: Double, h: Double): UIImage {
        UIGraphicsBeginImageContextWithOptions(CGSizeMake(w, h), true, 1.0)
        image.drawInRect(CGRectMake(0.0, 0.0, w, h))
        val out = UIGraphicsGetImageFromCurrentImageContext() ?: image
        UIGraphicsEndImageContext()
        return out
    }

    override fun encodeGrayPng(gray: ByteArray, size: Int): ByteArray {
        val cg = gray.usePinned { pinned ->
            val ctx = CGBitmapContextCreate(pinned.addressOf(0), size.convert(), size.convert(), 8u, size.convert(), CGColorSpaceCreateDeviceGray(), CGImageAlphaInfo.kCGImageAlphaNone.value)
            CGBitmapContextCreateImage(ctx)
        } ?: return ByteArray(0)
        return UIImagePNGRepresentation(UIImage.imageWithCGImage(cg))?.toByteArray() ?: ByteArray(0)
    }

    override suspend fun validateReference(png: ByteArray, physicalWidthM: Float): ReferenceValidation {
        val cg = withContext(Dispatchers.Main) { UIImage(data = png.toNSData())?.CGImage } ?: return ReferenceValidation(false, message = "Unreadable image")
        val ref = ARReferenceImage(cg, kCGImagePropertyOrientationUp, physicalWidthM.toDouble())
        val result = CompletableDeferred<ReferenceValidation>()
        // ARKit's own check: rejects images without enough distinct features to be detected.
        ref.validateWithCompletionHandler { error ->
            result.complete(if (error == null) ReferenceValidation(true) else ReferenceValidation(false, message = "This surface has too little detail to be recognised later"))
        }
        return withTimeoutOrNull(5_000) { result.await() } ?: ReferenceValidation(false, message = "Validation timed out")
    }

    override suspend fun setReferenceTargets(targets: List<ReferenceTarget>): Int = withContext(Dispatchers.Main) {
        referenceImages = targets.mapNotNull { t ->
            val cg: CGImageRef = UIImage(data = t.png.toNSData())?.CGImage ?: return@mapNotNull null
            ARReferenceImage(cg, kCGImagePropertyOrientationUp, t.physicalWidthM.toDouble()).also { it.name = t.key }
        }
        view?.session?.let { if (sessionId != null) run(it, reset = false) }
        referenceImages.size
    }

    override suspend fun saveSpatialMap(): ByteArray? = withContext(Dispatchers.Main) {
        val session = view?.session ?: return@withContext null
        val result = CompletableDeferred<ARWorldMap?>()
        session.getCurrentWorldMapWithCompletionHandler { map, _ -> result.complete(map) }
        val map = withTimeoutOrNull(10_000) { result.await() } ?: return@withContext null
        NSKeyedArchiver.archivedDataWithRootObject(map, requiringSecureCoding = true, error = null)?.toByteArray()
    }

    override suspend fun restoreSpatialMap(bytes: ByteArray, anchors: Map<String, String>): Boolean = withContext(Dispatchers.Main) {
        val map = NSKeyedUnarchiver.unarchivedObjectOfClass(ARWorldMap, bytes.toNSData(), null) as? ARWorldMap ?: return@withContext false
        pendingMap = map
        pendingRestores = anchors
        view?.session?.let { run(it, reset = true) }
        true
    }

    // ───────────── ARKit / SceneKit callbacks ─────────────

    private inner class Delegate : NSObject(), ARSCNViewDelegateProtocol, ARSessionDelegateProtocol {
        @ObjCSignatureOverride
        override fun renderer(renderer: SCNSceneRendererProtocol, didAddNode: SCNNode, forAnchor: ARAnchor) {
            dispatch_after(dispatch_time(DISPATCH_TIME_NOW, 0), dispatch_get_main_queue()) { onAnchorAdded(didAddNode, forAnchor) }
        }

        @ObjCSignatureOverride
        override fun renderer(renderer: SCNSceneRendererProtocol, didUpdateNode: SCNNode, forAnchor: ARAnchor) {
            val plane = forAnchor as? ARPlaneAnchor ?: return
            (didUpdateNode.childNodeWithName(PLANE_NODE, false)?.geometry as? ARSCNPlaneGeometry)?.updateFromPlaneGeometry(plane.geometry)
        }

        @ObjCSignatureOverride
        override fun renderer(renderer: SCNSceneRendererProtocol, didRemoveNode: SCNNode, forAnchor: ARAnchor) {
            val id = forAnchor.identifier.UUIDString
            dispatch_after(dispatch_time(DISPATCH_TIME_NOW, 0), dispatch_get_main_queue()) {
                arAnchorNodes.remove(id); planeAlignment.remove(id); imageAnchors.remove(id)
            }
        }

        override fun renderer(renderer: SCNSceneRendererProtocol, updateAtTime: Double) {
            dispatch_after(dispatch_time(DISPATCH_TIME_NOW, 0), dispatch_get_main_queue()) { onFrame() }
        }

        override fun session(session: ARSession, didFailWithError: NSError) {
            log.e { "ARKit session failed: ${didFailWithError.localizedDescription}" }
            _status.value = ArSessionStatus.Failed(didFailWithError.localizedDescription)
        }

        override fun sessionWasInterrupted(session: ARSession) {
            sessionId?.let { _status.value = ArSessionStatus.Paused(it) }
        }

        override fun sessionInterruptionEnded(session: ARSession) {
            sessionId?.let { _status.value = ArSessionStatus.Running(it) }
        }
    }

    private fun onAnchorAdded(node: SCNNode, anchor: ARAnchor) {
        val id = anchor.identifier.UUIDString
        arAnchorNodes[id] = node
        node.name = id
        when (anchor) {
            is ARPlaneAnchor -> {
                planeAlignment[id] = anchor.alignment == ARPlaneAnchorAlignment.ARPlaneAnchorAlignmentVertical
                val device = view?.device ?: return
                val geo = ARSCNPlaneGeometry.planeGeometryWithDevice(device) ?: return
                geo.updateFromPlaneGeometry(anchor.geometry)
                val m = SCNMaterial()
                m.diffuse.contents = UIColor(red = 0.557, green = 0.722, blue = 0.616, alpha = 0.28)
                m.lightingModelName = SCNLightingModelConstant
                geo.materials = listOf(m)
                val plane = SCNNode.nodeWithGeometry(geo)
                plane.name = PLANE_NODE
                plane.categoryBitMask = PLANE_CATEGORY.toULong()
                node.addChildNode(plane)
                updatePlaneVisibility()
            }
            is ARImageAnchor -> imageAnchors[id] = anchor
        }
        // A saved world map brings back its ARKit anchors; re-create ours under them.
        for ((name, nativeId) in pendingRestores) {
            val parts = nativeId.split(';')
            if (parts.size != 2 || parts[0] != id) continue
            val f = parts[1].split(',').mapNotNull { it.toFloatOrNull() }
            if (f.size != 7) continue
            val local = Pose(Vector3(f[0], f[1], f[2]), com.ghostnotes.shared.domain.spatial.Quaternion(f[3], f[4], f[5], f[6]))
            val child = SCNNode()
            child.name = name
            child.transform = local.toScn()
            node.addChildNode(child)
            val key = Uuid.random().toString()
            anchorNodes[key] = child
            anchorOrigins[key] = id to local
            _restored.value = _restored.value + (name to key)
        }
    }

    private fun updatePlaneVisibility() {
        val show = options.value.showPlanes
        arAnchorNodes.values.forEach { it.childNodeWithName(PLANE_NODE, false)?.opacity = if (show) 1.0 else 0.0 }
        // ARKit draws its tracked feature points itself.
        view?.debugOptions = if (options.value.showFeaturePoints) ARSCNDebugOptionShowFeaturePoints else 0uL
    }

    private fun onFrame() {
        val v = view ?: return
        val f = v.session.currentFrame ?: return
        val pov = v.pointOfView ?: return
        val projection = pov.camera?.projectionTransform?.toGl() ?: return
        val cameraWorld = pov.worldTransform.toGl()
        val viewMatrix = Mat4.invert(cameraWorld) ?: return
        val w = v.bounds.useContents { (size.width * screenScale()).toInt() }.coerceAtLeast(1)
        val h = v.bounds.useContents { (size.height * screenScale()).toInt() }.coerceAtLeast(1)
        val camera = CameraView(viewMatrix, projection, w, h, Poses.fromMatrix(cameraWorld))
        val tracking = when (f.camera.trackingState) {
            ARTrackingState.ARTrackingStateNormal -> TrackingQuality.NORMAL
            ARTrackingState.ARTrackingStateLimited -> TrackingQuality.LIMITED
            else -> TrackingQuality.NONE
        }
        val anchors = anchorNodes.mapValues { (_, n) -> AnchorState(nodePose(n), tracking) }
        latest.value = ArSnapshot(camera, anchors, tracking)

        // Recognised reference images.
        val seen = HashMap<String, ReferenceSighting>()
        for ((uuid, img) in imageAnchors) {
            val name = img.referenceImage.name ?: continue
            val node = arAnchorNodes[uuid] ?: continue
            seen[name] = ReferenceSighting(name, nodePose(node), img.isTracked)
        }
        if (seen != _sightings.value) _sightings.value = seen

        syncRenderNodes(v, anchors)

        frames++
        val now = clock.now().toEpochMilliseconds()
        if (now - lastInfoAt >= 200) {
            val fps = frames * 1000f / (now - lastInfoAt).coerceAtLeast(1)
            frames = 0; lastInfoAt = now
            val light = f.lightEstimate
            val ambient = ((light?.ambientIntensity ?: 1000.0) / 1000.0).toFloat().coerceIn(0f, 1.5f)
            _frame.value = ArFrameInfo(
                tracking = tracking,
                failure = if (tracking == TrackingQuality.NORMAL) TrackingFailure.NONE else when (f.camera.trackingStateReason) {
                    ARTrackingStateReason.ARTrackingStateReasonInitializing -> TrackingFailure.INITIALIZING
                    ARTrackingStateReason.ARTrackingStateReasonExcessiveMotion -> TrackingFailure.EXCESSIVE_MOTION
                    ARTrackingStateReason.ARTrackingStateReasonInsufficientFeatures -> TrackingFailure.INSUFFICIENT_FEATURES
                    ARTrackingStateReason.ARTrackingStateReasonRelocalizing -> TrackingFailure.RELOCALIZING
                    else -> TrackingFailure.BAD_STATE
                },
                horizontalPlanes = planeAlignment.values.count { !it },
                verticalPlanes = planeAlignment.values.count { it },
                featurePoints = f.rawFeaturePoints?.count?.toInt() ?: 0,
                depthSupported = ARWorldTrackingConfiguration.supportsFrameSemantics(ARFrameSemanticSceneDepth),
                depthActive = ARWorldTrackingConfiguration.supportsFrameSemantics(ARFrameSemanticSceneDepth),
                occlusionActive = occlusionRunning,
                light = LightEstimate(light != null, ambient, Vector3(ambient, ambient, ambient), LightEstimate.DEFAULT.mainLightDirection, Vector3(ambient, ambient, ambient)),
                worldMapping = when (f.worldMappingStatus) {
                    ARWorldMappingStatus.ARWorldMappingStatusMapped -> WorldMappingStatus.MAPPED
                    ARWorldMappingStatus.ARWorldMappingStatusExtending -> WorldMappingStatus.EXTENDING
                    ARWorldMappingStatus.ARWorldMappingStatusLimited -> WorldMappingStatus.LIMITED
                    else -> WorldMappingStatus.NOT_AVAILABLE
                },
                framesPerSecond = fps,
                timestampNanos = (f.timestamp * 1e9).toLong(),
            )
            updatePlaneVisibility()
        }
    }

    // ───────────── Scene → SceneKit nodes ─────────────

    private fun syncRenderNodes(v: ARSCNView, anchors: Map<String, AnchorState>) {
        val nodes = scene.value
        val ids = nodes.map { it.id }.toSet()
        (renderNodes.keys - ids).forEach { renderNodes.remove(it)?.removeFromParentNode() }
        val now = clock.now().toEpochMilliseconds()
        val animate = options.value.animate
        for (n in nodes) {
            val world = ScenePicker.worldPose(n, anchors) ?: continue
            val key = visualKey(n)
            var node = renderNodes[n.id]
            if (node == null || node.name != key) {
                node?.removeFromParentNode()
                node = buildNode(n, key)
                renderNodes[n.id] = node
                v.scene?.rootNode?.addChildNode(node)
            }
            // Same motion as the ARCore renderer (shared ArMotion): appear, hover, selection.
            val seen = lastSeen[n.id]
            if (seen == null || now - seen > REAPPEAR_AFTER_MS) firstSeen[n.id] = now
            lastSeen[n.id] = now
            if (n.selected) selectedSince.getOrPut(n.id) { now } else selectedSince.remove(n.id)
            val appear = if (n.ghosted || n.visual is ArVisual.Reticle) 1f else ArMotion.appear(now - (firstSeen[n.id] ?: now), animate)
            val hover = ArMotion.hoverOffsetM(n, now, animate)
            val s = n.transform.uniformScale * ArMotion.appearScale(appear) * ArMotion.selectionScale(selectedSince[n.id]?.let { now - it }, animate)
            node.transform = world.copy(position = Vector3(world.position.x, world.position.y + hover, world.position.z)).toScn(Vector3(s, s, s))
            node.opacity = (n.opacity * appear * if (n.ghosted) 0.55f else 1f).toDouble()
            // The contact shadow stays on the surface while the ghost hovers.
            node.childNodeWithName(SHADOW_NODE, false)?.let { it.position = SCNVector3Make(0f, 0.002f - hover / s.coerceAtLeast(0.01f), 0f) }
            node.childNodeWithName(HALO_NODE, false)?.opacity = when {
                n.selected -> ArMotion.selectionPulse(now, animate).toDouble()
                n.focused -> ArMotion.focusPulse(now, animate).toDouble() / 0.6
                else -> 1.0
            }
            ((n.visual as? ArVisual.Card)?.audio)?.let { updateWave(node, n.visual as ArVisual.Card, it, n, now, animate) }
        }
        if (lastSeen.size > nodes.size + 32) {
            val cutoff = now - 10_000
            lastSeen.entries.removeAll { it.value < cutoff }
            firstSeen.keys.retainAll(lastSeen.keys)
        }
    }

    /** Moves the 3D waveform bars of an audio card (built once by [buildNode]). */
    private fun updateWave(node: SCNNode, v: ArVisual.Card, audio: AudioVisual, n: ArNode, now: Long, animate: Boolean) {
        val bars = ArMotion.waveformBars(audio.levels, WAVE_BARS, now, audio.playing, audio.progress, animate)
        val top = ArNodeGeometry.cardYRange(n.transform.mount, v.heightM).second
        val span = v.widthM * 0.84f
        val slot = span / bars.size
        for ((i, b) in bars.withIndex()) {
            val bar = node.childNodeWithName("$WAVE_NODE$i", false) ?: continue
            val h = 0.006f + WAVE_HEIGHT_M * b.height
            bar.scale = SCNVector3Make(1f, h / WAVE_HEIGHT_M, 1f)
            bar.position = SCNVector3Make(-span / 2f + slot * (i + 0.5f), top + 0.012f + h / 2f, 0f)
            bar.opacity = if (b.played || !audio.playing) 1.0 else 0.6
        }
    }

    private fun visualKey(n: ArNode): String = when (val v = n.visual) {
        is ArVisual.Card -> "card:${v.texture.key}:${n.transform.mount}:${n.selected}:${n.focused}:${n.castShadow}:${v.backing}:${v.audio != null}"
        is ArVisual.Solid -> "solid:${v.mesh.key}:${v.colorArgb}:${v.material}:${v.extentM}:${v.yawRad}:${n.transform.mount}:${n.selected}:${n.focused}"
        is ArVisual.Reticle -> "reticle:${v.valid}"
    }

    private fun buildNode(n: ArNode, key: String): SCNNode {
        val root = SCNNode()
        root.name = key
        when (val v = n.visual) {
            is ArVisual.Card -> {
                val (y0, y1) = ArNodeGeometry.cardYRange(n.transform.mount, v.heightM)
                val front = SCNPlane.planeWithWidth(v.widthM.toDouble(), v.heightM.toDouble())
                val m = SCNMaterial()
                m.diffuse.contents = textureImage(v.texture)
                m.lightingModelName = SCNLightingModelConstant
                front.materials = listOf(m)
                val fn = SCNNode.nodeWithGeometry(front)
                fn.position = SCNVector3Make(0f, (y0 + y1) / 2f, 0f)
                root.addChildNode(fn)
                // The back of a card is a plain panel, never mirrored text.
                val back = SCNPlane.planeWithWidth(v.widthM.toDouble(), v.heightM.toDouble())
                val bm = SCNMaterial(); bm.diffuse.contents = UIColor(red = 0.106, green = 0.141, blue = 0.173, alpha = 0.92); bm.lightingModelName = SCNLightingModelConstant
                back.materials = listOf(bm)
                val bn = SCNNode.nodeWithGeometry(back)
                bn.position = SCNVector3Make(0f, (y0 + y1) / 2f, -0.001f)
                bn.eulerAngles = SCNVector3Make(0f, kotlin.math.PI.toFloat(), 0f)
                root.addChildNode(bn)
                // Spatial photo frames and floating canvases: a lit board with real depth behind the picture.
                when (v.backing) {
                    CardBacking.PHOTO_FRAME -> {
                        val border = 0.012f + 0.03f * min(v.widthM, v.heightM)
                        root.addChildNode(boxNode(v.widthM + 2 * border, v.heightM + 2 * border, FRAME_DEPTH, (y0 + y1) / 2f, -FRAME_DEPTH / 2f - 0.0015f, UIColor(red = 0.16, green = 0.18, blue = 0.19, alpha = 1.0), lit = true))
                    }
                    CardBacking.CANVAS -> root.addChildNode(boxNode(v.widthM + 0.012f, v.heightM + 0.012f, CANVAS_DEPTH, (y0 + y1) / 2f, -CANVAS_DEPTH / 2f - 0.0015f, UIColor(red = 0.08, green = 0.106, blue = 0.125, alpha = 1.0), lit = true))
                    CardBacking.NONE -> Unit
                }
                if (v.audio != null) {
                    for (i in 0 until WAVE_BARS) {
                        val bar = boxNode(v.widthM * 0.84f / WAVE_BARS * 0.55f, WAVE_HEIGHT_M, 0.006f, y1, 0f, UIColor(red = 0.557, green = 0.722, blue = 0.616, alpha = 1.0), lit = false)
                        bar.name = "$WAVE_NODE$i"
                        root.addChildNode(bar)
                    }
                }
                if (n.selected || n.focused || n.glowArgb != null || v.backing == CardBacking.CANVAS) {
                    val halo = SCNPlane.planeWithWidth(v.widthM + 0.05, v.heightM + 0.05)
                    val alpha = when { n.selected -> 0.6; n.focused -> 0.6; n.glowArgb != null -> 0.35; else -> 0.18 }
                    val hm = SCNMaterial(); hm.diffuse.contents = UIColor(red = 0.557, green = 0.722, blue = 0.616, alpha = alpha); hm.lightingModelName = SCNLightingModelConstant
                    halo.materials = listOf(hm)
                    val hn = SCNNode.nodeWithGeometry(halo)
                    hn.name = HALO_NODE
                    hn.position = SCNVector3Make(0f, (y0 + y1) / 2f, -0.003f)
                    root.addChildNode(hn)
                }
                if (n.castShadow && n.transform.mount == MountStyle.UPRIGHT) root.addChildNode(shadowNode(v.widthM * 1.15f, maxOf(0.1f, v.widthM * 0.4f)))
            }
            is ArVisual.Solid -> {
                val geo = solidGeometry(v.mesh)
                val m = SCNMaterial()
                m.lightingModelName = SCNLightingModelPhysicallyBased
                m.diffuse.contents = if (v.mesh.colors != null) UIColor.whiteColor
                    else UIColor(red = ((v.colorArgb shr 16) and 0xFF) / 255.0, green = ((v.colorArgb shr 8) and 0xFF) / 255.0, blue = (v.colorArgb and 0xFF) / 255.0, alpha = 1.0)
                val (metal, rough) = when (v.material) {
                    MaterialKind.MATTE -> 0.0 to 0.9
                    MaterialKind.GLOSSY -> 0.0 to 0.25
                    MaterialKind.METALLIC -> 1.0 to 0.3
                    MaterialKind.GLASS -> 0.0 to 0.05
                    MaterialKind.EMISSIVE -> 0.0 to 0.6
                }
                m.metalness.contents = NSNumber(double = metal)
                m.roughness.contents = NSNumber(double = rough)
                if (v.material == MaterialKind.EMISSIVE) m.emission.contents = m.diffuse.contents
                m.doubleSided = true
                geo.materials = listOf(m)
                val gn = SCNNode.nodeWithGeometry(geo)
                gn.position = SCNVector3Make(0f, ArNodeGeometry.solidOffsetY(n.transform.mount, v.extentM), 0f)
                gn.scale = SCNVector3Make(v.extentM.x, v.extentM.y, v.extentM.z)
                gn.eulerAngles = SCNVector3Make(0f, v.yawRad, 0f)
                if (v.material == MaterialKind.GLASS) gn.opacity = 0.4
                root.addChildNode(gn)
                if (n.castShadow && n.transform.mount == MountStyle.UPRIGHT) root.addChildNode(shadowNode(v.extentM.x * 1.3f, v.extentM.z * 1.3f))
                if (n.selected) root.addChildNode(ringNode(maxOf(v.extentM.x, v.extentM.z) * 0.7f, valid = true))
            }
            is ArVisual.Reticle -> root.addChildNode(ringNode(v.radiusM, v.valid))
        }
        return root
    }

    private fun boxNode(w: Float, h: Float, d: Float, y: Float, z: Float, color: UIColor, lit: Boolean): SCNNode {
        val box = SCNBox.boxWithWidth(w.toDouble(), h.toDouble(), d.toDouble(), 0.0)
        val m = SCNMaterial()
        m.diffuse.contents = color
        m.lightingModelName = if (lit) SCNLightingModelPhysicallyBased else SCNLightingModelConstant
        if (lit) { m.roughness.contents = NSNumber(double = 0.5); m.metalness.contents = NSNumber(double = 0.0) }
        box.materials = listOf(m)
        val node = SCNNode.nodeWithGeometry(box)
        node.position = SCNVector3Make(0f, y, z)
        return node
    }

    private fun ringNode(radius: Float, valid: Boolean): SCNNode {
        val t = SCNTorus.torusWithRingRadius(radius.toDouble(), 0.004)
        val m = SCNMaterial()
        m.diffuse.contents = if (valid) UIColor(red = 0.557, green = 0.722, blue = 0.616, alpha = 0.95) else UIColor(red = 0.85, green = 0.66, blue = 0.35, alpha = 0.95)
        m.lightingModelName = SCNLightingModelConstant
        t.materials = listOf(m)
        return SCNNode.nodeWithGeometry(t)
    }

    private fun shadowNode(w: Float, d: Float): SCNNode {
        val plane = SCNPlane.planeWithWidth(w.toDouble(), d.toDouble())
        val m = SCNMaterial()
        m.diffuse.contents = shadowImage ?: radialShadow().also { shadowImage = it }
        m.lightingModelName = SCNLightingModelConstant
        m.writesToDepthBuffer = false
        plane.materials = listOf(m)
        val node = SCNNode.nodeWithGeometry(plane)
        node.name = SHADOW_NODE
        node.eulerAngles = SCNVector3Make(-(kotlin.math.PI / 2).toFloat(), 0f, 0f)
        node.position = SCNVector3Make(0f, 0.002f, 0f)
        return node
    }

    private fun radialShadow(): UIImage {
        val size = 64
        val argb = IntArray(size * size) { i ->
            val x = (i % size + 0.5f) / size * 2f - 1f; val y = (i / size + 0.5f) / size * 2f - 1f
            val d = kotlin.math.sqrt(x * x + y * y)
            val a = ((1f - ((d - 0.15f) / 0.85f).coerceIn(0f, 1f)) * 0.35f * 255).toInt().coerceIn(0, 255)
            a shl 24
        }
        return textureImage(ArTexture("shadow", size, size, argb))
    }

    private fun textureImage(t: ArTexture): UIImage = textureImages.getOrPut(t.key) {
        // Premultiplied BGRA (little-endian ARGB), which is what Core Graphics expects.
        val bytes = ByteArray(t.width * t.height * 4)
        var o = 0
        for (c in t.argb) {
            val a = (c ushr 24) and 0xFF
            bytes[o++] = ((c and 0xFF) * a / 255).toByte()
            bytes[o++] = (((c shr 8) and 0xFF) * a / 255).toByte()
            bytes[o++] = (((c shr 16) and 0xFF) * a / 255).toByte()
            bytes[o++] = a.toByte()
        }
        val cg = bytes.usePinned { pinned ->
            val ctx = CGBitmapContextCreate(pinned.addressOf(0), t.width.convert(), t.height.convert(), 8u, (t.width * 4).convert(), CGColorSpaceCreateDeviceRGB(),
                CGImageAlphaInfo.kCGImageAlphaPremultipliedFirst.value or kCGBitmapByteOrder32Little)
            CGBitmapContextCreateImage(ctx)
        }
        if (textureImages.size > 64) textureImages.remove(textureImages.keys.first())
        cg?.let { UIImage.imageWithCGImage(it) } ?: UIImage()
    }

    private val geometries = HashMap<String, SCNGeometry>()

    private fun solidGeometry(mesh: RenderMesh): SCNGeometry = geometries.getOrPut(mesh.key) {
        val data = mesh.interleaved.toByteArrayNative().toNSData()
        val count = mesh.vertexCount.toLong()
        val vertices = SCNGeometrySource.geometrySourceWithData(data, SCNGeometrySourceSemanticVertex, count, true, 3, 4, 0, 24)
        val normals = SCNGeometrySource.geometrySourceWithData(data, SCNGeometrySourceSemanticNormal, count, true, 3, 4, 12, 24)
        val indices = IntArray(mesh.vertexCount) { it }
        val element = SCNGeometryElement.geometryElementWithData(indices.toByteArrayNative().toNSData(), SCNGeometryPrimitiveTypeTriangles, count / 3, 4)
        // Phase 8: imported models carry a colour per corner (SceneKit multiplies it with the material's white diffuse).
        val colors = mesh.colors?.let { c -> SCNGeometrySource.geometrySourceWithData(c.toByteArrayNative().toNSData(), SCNGeometrySourceSemanticColor, count, true, 3, 4, 0, 12) }
        SCNGeometry.geometryWithSources(listOfNotNull(vertices, normals, colors), listOf(element))
    }

    private fun screenScale(): Double = UIScreen.mainScreen.scale

    private fun nodePose(n: SCNNode): Pose = Poses.fromMatrix(n.worldTransform.toGl())

    companion object {
        private const val PLANE_CATEGORY = 2
        private const val PLANE_NODE = "ghostnotes.plane"
        private const val ROOT = "root"
        private const val CLOSE_DELAY_NS = 120_000_000_000L
        private const val REAPPEAR_AFTER_MS = 2_000L
        private const val SHADOW_NODE = "ghostnotes.shadow"
        private const val HALO_NODE = "ghostnotes.halo"
        private const val WAVE_NODE = "ghostnotes.wave"
        private const val WAVE_BARS = 24
        private const val WAVE_HEIGHT_M = 0.05f
        private const val FRAME_DEPTH = 0.018f
        private const val CANVAS_DEPTH = 0.006f
    }
}

// ───────────── Small interop helpers ─────────────


/** SCNMatrix4's memory order (m11…m44, translation in m41…m43) is OpenGL's column-major layout. */
@OptIn(ExperimentalForeignApi::class)
private fun CValue<SCNMatrix4>.toGl(): FloatArray = useContents {
    floatArrayOf(m11, m12, m13, m14, m21, m22, m23, m24, m31, m32, m33, m34, m41, m42, m43, m44)
}

@OptIn(ExperimentalForeignApi::class)
private fun Pose.toScn(scale: Vector3 = Vector3.ONE): CValue<SCNMatrix4> {
    val m = toMatrix(scale)
    return kotlinx.cinterop.cValue {
        m11 = m[0]; m12 = m[1]; m13 = m[2]; m14 = m[3]
        m21 = m[4]; m22 = m[5]; m23 = m[6]; m24 = m[7]
        m31 = m[8]; m32 = m[9]; m33 = m[10]; m34 = m[11]
        m41 = m[12]; m42 = m[13]; m43 = m[14]; m44 = m[15]
    }
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
private fun ByteArray.toNSData(): NSData = usePinned { NSData.create(bytes = it.addressOf(0), length = size.convert()) }

@OptIn(ExperimentalForeignApi::class)
private fun NSData.toByteArray(): ByteArray {
    val out = ByteArray(length.toInt())
    if (out.isNotEmpty()) out.usePinned { memcpy(it.addressOf(0), bytes, length) }
    return out
}

private fun FloatArray.toByteArrayNative(): ByteArray {
    val out = ByteArray(size * 4)
    for (i in indices) {
        val b = this[i].toRawBits()
        out[i * 4] = b.toByte(); out[i * 4 + 1] = (b shr 8).toByte(); out[i * 4 + 2] = (b shr 16).toByte(); out[i * 4 + 3] = (b shr 24).toByte()
    }
    return out
}

private fun IntArray.toByteArrayNative(): ByteArray {
    val out = ByteArray(size * 4)
    for (i in indices) {
        val b = this[i]
        out[i * 4] = b.toByte(); out[i * 4 + 1] = (b shr 8).toByte(); out[i * 4 + 2] = (b shr 16).toByte(); out[i * 4 + 3] = (b shr 24).toByte()
    }
    return out
}
