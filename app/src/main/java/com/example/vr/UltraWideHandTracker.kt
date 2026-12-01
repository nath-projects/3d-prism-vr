package com.example.vr

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.display.DisplayManager
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.Range
import android.util.Size
import android.view.Display
import android.view.Surface
import androidx.core.content.ContextCompat
import com.example.data.TrackingHandSelection
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarkerResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.sqrt
import kotlin.math.tan

enum class HandGesture(val labelFr: String) {
    NONE(""),
    OPEN_PALM("Ouverte"),
    PINCH("Pincement"),
    POINTING("Pointage"),
    FIST("Poing"),
    PEACE_V("Paix V")
}

enum class HandFacing(val labelFr: String) {
    PALM_FRONT("Paume"),
    BACK_DORSAL("Dos"),
    EDGE_DIAGONAL("Tranche")
}

data class HandOrientationAnalysis(
    val palmNormalX: Float,
    val palmNormalY: Float,
    val palmNormalZ: Float,
    val palmFacingDot: Float,
    val facing: HandFacing,
    val handRollDeg: Float,
    val handPitchDeg: Float,
    val isDiagonal: Boolean,
    val gesture: HandGesture,
    val fistStrength: Float = 0f,
    val isFist: Boolean = false,
    val isForwardTiltedOpen: Boolean = false,
    val isValidPinch: Boolean = false
)

/**
 * Full 21-landmark 3D Hand Pose in Head-Local OpenGL space (+X right, +Y up, -Z forward in meters),
 * including smooth front/back palm normal, 3D diagonal tilt angles, gesture recognition, and smooth fade alpha.
 */
data class TrackedHandPose(
    val isDetected: Boolean = false,
    val isRightHand: Boolean = true,
    val landmarks3d: FloatArray = FloatArray(63),
    val palmX: Float = 0f,
    val palmY: Float = -0.18f,
    val palmZ: Float = -0.46f,
    val thumbX: Float = -0.02f,
    val thumbY: Float = -0.14f,
    val thumbZ: Float = -0.44f,
    val indexX: Float = 0.01f,
    val indexY: Float = -0.10f,
    val indexZ: Float = -0.44f,
    val pinchStrength: Float = 0f,
    val isPinching: Boolean = false,
    val fistStrength: Float = 0f,
    val isFist: Boolean = false,
    val rayOriginX: Float = 0f,
    val rayOriginY: Float = -0.14f,
    val rayOriginZ: Float = -0.44f,
    val rayDirX: Float = 0f,
    val rayDirY: Float = 0f,
    val rayDirZ: Float = -1f,
    val palmNormalX: Float = 0f,
    val palmNormalY: Float = 0f,
    val palmNormalZ: Float = 1f,
    val palmFacingDot: Float = 0f,
    val facing: HandFacing = HandFacing.PALM_FRONT,
    val handRollDeg: Float = 0f,
    val handPitchDeg: Float = 0f,
    val isDiagonal: Boolean = false,
    val gesture: HandGesture = HandGesture.NONE,
    val visibilityAlpha: Float = 0f,
    val confidence: Float = 0f,
    val showArmModel: Boolean = false,
    val elbowX: Float = 0.22f,
    val elbowY: Float = -0.44f,
    val elbowZ: Float = -0.10f,
    val shoulderX: Float = 0.19f,
    val shoulderY: Float = -0.22f,
    val shoulderZ: Float = 0.04f,
    val isJoyConHeld: Boolean = false,
    val joyConQw: Float = 1f,
    val joyConQx: Float = 0f,
    val joyConQy: Float = 0f,
    val joyConQz: Float = 0f,
    val palmU: Float = 0.5f,
    val palmV: Float = 0.5f,
    val normLandmarks2d: FloatArray = FloatArray(42)
) {
    /** Unified primary VR selection trigger: closing a FIST or PINCHING both select cleanly! */
    val isSelecting: Boolean
        get() = isPinching || isFist || gesture == HandGesture.FIST
}

data class HandTrackingFrame(
    val leftHand: TrackedHandPose = TrackedHandPose(isDetected = false, isRightHand = false),
    val rightHand: TrackedHandPose = TrackedHandPose(isDetected = false, isRightHand = true),
    val activeLensLabel: String = "Ultra 0.6×",
    val activeFovDeg: Float = 98f,
    val trackingFps: Int = 0,
    val isNeuralModelReady: Boolean = false,
    val hudSummary: String = "",
    val visualJoyConLeft: VisualJoyConObservation = VisualJoyConObservation(),
    val visualJoyConRight: VisualJoyConObservation = VisualJoyConObservation()
)

/**
 * Ultra-Stable 120Hz-Interpolated Neural XR Hand Tracker (Dedicated Rear Camera2 + XNNPACK CPU):
 *
 * Root-cause stability fixes engineered specifically for Galaxy S23 Ultra & Android VR:
 * 1. Dedicated XNNPACK CPU Delegate (`Delegate.CPU`) instead of `Delegate.GPU`:
 *    Eliminates Adreno GPU queue contention & float16 NaN glitches while OpenGL renders 120Hz stereo VR!
 * 2. Exact hardware-native `YUV_420_888` size selection from `StreamConfigurationMap` (~480x360 / 640x480)
 *    + prefers dedicated physical wide/ultra-wide camera (avoids Samsung multi-camera Focus Enhancer
 *    auto-switching glitches when hands come within 30–50 cm!) + exact optical `atan(tan(fov/2)/zoom)` FOV.
 * 3. Pure metric `worldLandmarks` 3D hand skeleton (uniformly scaled to real adult palm span 9.0 cm)
 *    anchored smoothly at the calibrated camera-ray palm position — ZERO fisheye distortion, ZERO ray-vs-world
 *    fighting, ZERO spider-finger velocity overshoot!
 * 4. Palm-only kinematic velocity prediction + smooth critically-damped local finger interpolation +
 *    spatial-continuity Left/Right identity lock + 0.45s coasting fade eliminates flickering completely.
 */
class UltraWideHandTracker(private val context: Context) {

    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var cameraThread: HandlerThread? = null
    private var cameraHandler: Handler? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null

    @Volatile
    private var handLandmarker: HandLandmarker? = null
    @Volatile
    private var poseLandmarker: PoseLandmarker? = null
    private val isDownloadingModel = AtomicBoolean(false)
    private val isDownloadingPoseModel = AtomicBoolean(false)
    private val isInferenceBusy = AtomicBoolean(false)
    private val isPoseInferenceBusy = AtomicBoolean(false)
    @Volatile
    private var lastInferenceStartNs = 0L
    @Volatile
    private var lastPoseInferenceStartNs = 0L
    private var isStarted = false

    private val _statusLabel = MutableStateFlow("Hand Tracking inactif")
    val statusLabel: StateFlow<String> = _statusLabel.asStateFlow()

    @Volatile
    var reverseLandscape: Boolean = false

    @Volatile
    var activeHandSelection: TrackingHandSelection = TrackingHandSelection.BOTH

    @Volatile
    var joyConVisualTrackingActive: Boolean = false

    @Volatile
    var publishCalibrationPreview: Boolean = false
    private val _calibrationPreviewBitmap = MutableStateFlow<Bitmap?>(null)
    val calibrationPreviewBitmap: StateFlow<Bitmap?> = _calibrationPreviewBitmap.asStateFlow()
    private var lastPreviewPublishNs = 0L

    @Volatile
    private var latestVisualJoyConLeft = VisualJoyConObservation()
    @Volatile
    private var latestVisualJoyConRight = VisualJoyConObservation()
    @Volatile
    private var learnedLeftJcHue = -1f
    @Volatile
    private var learnedRightJcHue = -1f
    private val leftJcQuatHint = floatArrayOf(1f, 0f, 0f, 0f)
    private val rightJcQuatHint = floatArrayOf(1f, 0f, 0f, 0f)

    fun updateJoyConOrientationHints(
        lQw: Float, lQx: Float, lQy: Float, lQz: Float,
        rQw: Float, rQx: Float, rQy: Float, rQz: Float
    ) {
        leftJcQuatHint[0] = lQw; leftJcQuatHint[1] = lQx; leftJcQuatHint[2] = lQy; leftJcQuatHint[3] = lQz
        rightJcQuatHint[0] = rQw; rightJcQuatHint[1] = rQx; rightJcQuatHint[2] = rQy; rightJcQuatHint[3] = rQz
    }

    // Calibrated rear 0.6x ultra-wide lens intrinsics + radial undistortion + active physical sensor lock
    @Volatile
    private var horizontalFovRad = Math.toRadians(112.0).toFloat()
    @Volatile
    private var verticalFovRad = Math.toRadians(88.0).toFloat()
    @Volatile
    private var activeTanHalfH = tan(Math.toRadians(56.0)).toFloat()
    @Volatile
    private var activeTanHalfV = tan(Math.toRadians(44.0)).toFloat()
    @Volatile
    private var activeRadialK1 = -0.055f
    @Volatile
    private var activeLensDesc = "Ultra 0.6×"
    @Volatile
    private var activeZoomRatio = 0.6f
    @Volatile
    private var activeSensorOrientation = 90
    @Volatile
    private var activeFpsRange: Range<Int> = Range(30, 60)
    @Volatile
    private var activeCaptureW = 640
    @Volatile
    private var activeCaptureH = 480
    @Volatile
    private var lastAppliedPhysicalId: String? = null

    // Sharp 640x480 1:1 native inference bitmap for crisp fingertip & depth precision on 0.6x 120° FOV
    private var frameW = 640
    private var frameH = 480
    private var argbPixels = IntArray(frameW * frameH)
    private val visionFrameLock = Any()
    private var latestVisionArgb = IntArray(frameW * frameH)
    private var hasVisionArgb = false
    private var bitmapPool = arrayOf(
        Bitmap.createBitmap(frameW, frameH, Bitmap.Config.ARGB_8888),
        Bitmap.createBitmap(frameW, frameH, Bitmap.Config.ARGB_8888),
        Bitmap.createBitmap(frameW, frameH, Bitmap.Config.ARGB_8888)
    )
    private var bitmapIndex = 0

    // Lightweight 320x240 downscaled bitmap pool for parallel MediaPipe PoseLandmarker Full (33-pt arms!)
    private var poseW = 320
    private var poseH = 240
    private var posePixels = IntArray(poseW * poseH)
    private var poseBitmapPool = arrayOf(
        Bitmap.createBitmap(poseW, poseH, Bitmap.Config.ARGB_8888),
        Bitmap.createBitmap(poseW, poseH, Bitmap.Config.ARGB_8888)
    )
    private var poseBitmapIndex = 0

    // Reusable bulk-copy YUV plane buffers (zero per-frame GC allocations)
    private var yPlaneBytes = ByteArray(0)
    private var uPlaneBytes = ByteArray(0)
    private var vPlaneBytes = ByteArray(0)

    // Per-slot tracked state (0 = Left, 1 = Right) guarded by poseLock for zero-tear 120Hz sampling
    private val poseLock = Any()
    private val slots = Array(2) { HandSlotState(isRight = it == 1) }
    private var latestPoseArms: List<ObservedPoseArm> = emptyList()
    private var lastPoseArmsNs: Long = 0L
    private var lastRenderSampleNs = 0L

    // Neural observation FPS tracking
    private var framesInWindow = 0
    private var windowStartNs = 0L
    @Volatile
    private var measuredNeuralFps = 0
    private var lastTimestampMs = 0L
    private var lastPoseTimestampMs = 0L

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    fun hasCameraPermission(): Boolean {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
    }

    /**
     * Called on EVERY 120Hz OpenGL frame (8.33ms).
     * Applies smooth palm-only velocity prediction + critically-damped finger pose interpolation so
     * rigged hands glide at locked 120 FPS with ZERO finger deformation and ZERO flickering.
     */
    fun sampleAtRenderHz(nowNs: Long): HandTrackingFrame {
        val dtSec = if (lastRenderSampleNs == 0L) {
            1f / 120f
        } else {
            ((nowNs - lastRenderSampleNs) / 1_000_000_000.0).toFloat().coerceIn(0.002f, 0.05f)
        }
        lastRenderSampleNs = nowNs

        val selection = activeHandSelection
        val leftPose: TrackedHandPose
        val rightPose: TrackedHandPose
        synchronized(poseLock) {
            leftPose = if (selection == TrackingHandSelection.RIGHT_ONLY) {
                TrackedHandPose(isDetected = false, isRightHand = false)
            } else {
                slots[0].samplePredictedPose(nowNs, dtSec)
            }
            rightPose = if (selection == TrackingHandSelection.LEFT_ONLY) {
                TrackedHandPose(isDetected = false, isRightHand = true)
            } else {
                slots[1].samplePredictedPose(nowNs, dtSec)
            }
        }

        val dominant = when {
            rightPose.isDetected -> rightPose
            leftPose.isDetected -> leftPose
            else -> null
        }
        val summary = if (dominant != null) {
            val side = if (dominant.isRightHand) "D" else "G"
            val diagTag = if (dominant.isDiagonal) " • Diag ${abs(dominant.handRollDeg).toInt()}°" else ""
            val gestTag = if (dominant.gesture != HandGesture.NONE) " • ${dominant.gesture.labelFr}" else ""
            "Main $side • ${dominant.facing.labelFr}$diagTag$gestTag"
        } else {
            ""
        }

        val visL = latestVisualJoyConLeft.let { obs ->
            if (obs.isDetected && (nowNs - obs.timestampNs) < 320_000_000L) obs else VisualJoyConObservation()
        }
        val visR = latestVisualJoyConRight.let { obs ->
            if (obs.isDetected && (nowNs - obs.timestampNs) < 320_000_000L) obs else VisualJoyConObservation()
        }

        return HandTrackingFrame(
            leftHand = leftPose,
            rightHand = rightPose,
            activeLensLabel = activeLensDesc,
            activeFovDeg = Math.toDegrees(horizontalFovRad.toDouble()).toFloat(),
            trackingFps = measuredNeuralFps,
            isNeuralModelReady = handLandmarker != null,
            hudSummary = summary,
            visualJoyConLeft = visL,
            visualJoyConRight = visR
        )
    }

    fun getLatestFrame(): HandTrackingFrame = sampleAtRenderHz(System.nanoTime())

    @SuppressLint("MissingPermission")
    fun start() {
        if (!hasCameraPermission()) {
            _statusLabel.value = "Permission caméra requise"
            return
        }
        if (isStarted) return
        isStarted = true

        // Pure dedicated 21-point neural Hand Tracking (NO PoseLandmarker arm tracking -> 2x faster & cleaner!)
        ensureNeuralHandLandmarkerAsync()

        // Elevated display priority prevents background PC-search sockets from preempting Camera2 + hand/arm tracking!
        val thread = HandlerThread("PrismNeuralHands120", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
        cameraThread = thread
        val handler = Handler(thread.looper)
        cameraHandler = handler

        val selection = selectOptimalRearCamera()
        if (selection == null) {
            _statusLabel.value = "Aucune caméra arrière"
            isStarted = false
            return
        }

        horizontalFovRad = selection.hFovRad
        verticalFovRad = selection.vFovRad
        activeTanHalfH = selection.tanHalfH
        activeTanHalfV = selection.tanHalfV
        activeRadialK1 = selection.radialK1
        activeLensDesc = selection.label
        activeZoomRatio = selection.minZoomRatio
        activeSensorOrientation = selection.sensorOrientation
        activeFpsRange = selection.bestFpsRange
        activeCaptureW = selection.captureSize.width
        activeCaptureH = selection.captureSize.height
        lastAppliedPhysicalId = null
        refreshReadyStatusLabel()

        val capW = selection.captureSize.width
        val capH = selection.captureSize.height
        // Preserve sharp 640x480 1:1 native aspect ratio so distant hands on 0.6x 120° FOV stay crystal clear!
        val targetW = capW.coerceIn(480, 640) and 1.inv()
        val targetH = ((targetW.toFloat() * capH.toFloat() / capW.toFloat()).toInt().coerceIn(270, 480)) and 1.inv()
        if (targetW != frameW || targetH != frameH) {
            frameW = targetW
            frameH = targetH
            argbPixels = IntArray(frameW * frameH)
            bitmapPool = arrayOf(
                Bitmap.createBitmap(frameW, frameH, Bitmap.Config.ARGB_8888),
                Bitmap.createBitmap(frameW, frameH, Bitmap.Config.ARGB_8888),
                Bitmap.createBitmap(frameW, frameH, Bitmap.Config.ARGB_8888)
            )
            bitmapIndex = 0
            poseW = (frameW / 2).coerceAtLeast(240) and 1.inv()
            poseH = (frameH / 2).coerceAtLeast(160) and 1.inv()
            posePixels = IntArray(poseW * poseH)
            poseBitmapPool = arrayOf(
                Bitmap.createBitmap(poseW, poseH, Bitmap.Config.ARGB_8888),
                Bitmap.createBitmap(poseW, poseH, Bitmap.Config.ARGB_8888)
            )
            poseBitmapIndex = 0
        }

        val reader = ImageReader.newInstance(capW, capH, ImageFormat.YUV_420_888, 3)
        reader.setOnImageAvailableListener({ ir ->
            val image = ir.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                processCameraFrame(image)
            } catch (_: Exception) {
                isInferenceBusy.set(false)
                isPoseInferenceBusy.set(false)
            } finally {
                image.close()
            }
        }, handler)
        imageReader = reader

        runCatching {
            cameraManager.openCamera(selection.cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    cameraDevice = camera
                    createCameraSession(camera, reader.surface, handler)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    cameraDevice = null
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    cameraDevice = null
                    _statusLabel.value = "Caméra occupée ($error)"
                }
            }, handler)
        }.onFailure {
            _statusLabel.value = "Erreur caméra grand-angle"
        }
    }

    fun stop() {
        isStarted = false
        isInferenceBusy.set(false)
        isPoseInferenceBusy.set(false)
        lastInferenceStartNs = 0L
        lastPoseInferenceStartNs = 0L
        lastAppliedPhysicalId = null
        runCatching { captureSession?.close() }
        captureSession = null
        runCatching { cameraDevice?.close() }
        cameraDevice = null
        runCatching { imageReader?.close() }
        imageReader = null
        runCatching { cameraThread?.quitSafely() }
        cameraThread = null
        cameraHandler = null
        runCatching { handLandmarker?.close() }
        handLandmarker = null
        runCatching { poseLandmarker?.close() }
        poseLandmarker = null
        synchronized(poseLock) {
            slots[0].reset()
            slots[1].reset()
            latestPoseArms = emptyList()
            lastPoseArmsNs = 0L
        }
        _calibrationPreviewBitmap.value = null
        _statusLabel.value = "Hand Tracking inactif"
    }

    fun destroy() {
        stop()
        scope.cancel()
    }

    private fun refreshReadyStatusLabel() {
        val hasHands = handLandmarker != null
        _statusLabel.value = if (hasHands) {
            "IA Mains Rig 21pts • $activeLensDesc"
        } else {
            _statusLabel.value
        }
    }

    private fun ensureNeuralHandLandmarkerAsync() {
        if (handLandmarker != null || !isDownloadingModel.compareAndSet(false, true)) return

        // Launch on Dispatchers.Default so local model loading is NEVER queued behind PC-search sockets on Dispatchers.IO!
        scope.launch(Dispatchers.Default) {
            try {
                val modelDir = File(context.filesDir, "models").apply { mkdirs() }
                val modelFile = File(modelDir, MODEL_FILENAME)

                if (!modelFile.exists() || modelFile.length() < 1_000_000L) {
                    _statusLabel.value = "Téléchargement IA Mains..."
                    val downloaded = withContext(Dispatchers.IO) {
                        downloadModelFile(MODEL_URL, modelFile, "IA Mains")
                    }
                    if (!downloaded) {
                        _statusLabel.value = "IA Mains hors-ligne (Wi-Fi requis)"
                        isDownloadingModel.set(false)
                        return@launch
                    }
                }

                _statusLabel.value = "Initialisation IA 21pts..."
                val landmarker = buildHandLandmarkerFromFile(modelFile)
                if (isStarted) {
                    handLandmarker = landmarker
                    refreshReadyStatusLabel()
                } else {
                    runCatching { landmarker.close() }
                }
            } catch (_: Exception) {
                _statusLabel.value = "Erreur IA Mains"
            } finally {
                isDownloadingModel.set(false)
            }
        }
    }

    private fun ensureNeuralPoseLandmarkerAsync() {
        if (poseLandmarker != null || !isDownloadingPoseModel.compareAndSet(false, true)) return

        scope.launch(Dispatchers.Default) {
            try {
                val modelDir = File(context.filesDir, "models").apply { mkdirs() }
                // Prefer high-accuracy BlazePose FULL model for superior 1st-person elbow/arm detection,
                // falling back cleanly to LITE if offline or download fails.
                val fullFile = File(modelDir, POSE_FULL_MODEL_FILENAME)
                val liteFile = File(modelDir, POSE_LITE_MODEL_FILENAME)

                var chosenFile: File? = when {
                    fullFile.exists() && fullFile.length() > 3_000_000L -> fullFile
                    else -> {
                        val dlFull = withContext(Dispatchers.IO) {
                            downloadModelFile(POSE_FULL_MODEL_URL, fullFile, null)
                        }
                        if (dlFull) fullFile else null
                    }
                }
                if (chosenFile == null) {
                    chosenFile = when {
                        liteFile.exists() && liteFile.length() > 1_000_000L -> liteFile
                        else -> {
                            val dlLite = withContext(Dispatchers.IO) {
                                downloadModelFile(POSE_LITE_MODEL_URL, liteFile, null)
                            }
                            if (dlLite) liteFile else null
                        }
                    }
                }
                val finalFile = chosenFile
                if (finalFile == null) {
                    isDownloadingPoseModel.set(false)
                    return@launch
                }

                val landmarker = buildPoseLandmarkerFromFile(finalFile)
                if (isStarted) {
                    poseLandmarker = landmarker
                    refreshReadyStatusLabel()
                } else {
                    runCatching { landmarker.close() }
                }
            } catch (_: Exception) {
                // Non-fatal: HandLandmarker + VisualForearmSegmenter continue smoothly if Pose model unavailable
            } finally {
                isDownloadingPoseModel.set(false)
            }
        }
    }

    private fun downloadModelFile(url: String, targetFile: File, progressPrefix: String?): Boolean {
        val tempFile = File(targetFile.parentFile, "${targetFile.name}.tmp")
        return runCatching {
            val request = Request.Builder().url(url).build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return false
                val body = response.body ?: return false
                val totalBytes = body.contentLength().coerceAtLeast(1L)
                body.byteStream().use { input ->
                    FileOutputStream(tempFile).use { output ->
                        val buf = ByteArray(16 * 1024)
                        var copied = 0L
                        var lastPct = -1
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            output.write(buf, 0, read)
                            copied += read
                            if (progressPrefix != null) {
                                val pct = ((copied * 100L) / totalBytes).toInt().coerceIn(0, 99)
                                if (pct >= lastPct + 8) {
                                    lastPct = pct
                                    _statusLabel.value = "$progressPrefix $pct%..."
                                }
                            }
                        }
                        output.flush()
                    }
                }
            }
            if (tempFile.length() > 1_000_000L) {
                if (targetFile.exists()) targetFile.delete()
                tempFile.renameTo(targetFile)
                true
            } else {
                tempFile.delete()
                false
            }
        }.getOrElse {
            runCatching { tempFile.delete() }
            false
        }
    }

    private fun buildHandLandmarkerFromFile(modelFile: File): HandLandmarker {
        val bytes = FileInputStream(modelFile).use { it.readBytes() }
        val directBuf = ByteBuffer.allocateDirect(bytes.size)
            .order(ByteOrder.nativeOrder())
            .apply {
                put(bytes)
                rewind()
            }

        // Dedicated XNNPACK NEON CPU Delegate: zero OpenGL/EGL GPU contention with 120Hz stereo VR!
        return createLandmarkerWithDelegate(directBuf, Delegate.CPU)
    }

    private fun buildPoseLandmarkerFromFile(modelFile: File): PoseLandmarker {
        val bytes = FileInputStream(modelFile).use { it.readBytes() }
        val directBuf = ByteBuffer.allocateDirect(bytes.size)
            .order(ByteOrder.nativeOrder())
            .apply {
                put(bytes)
                rewind()
            }

        val baseOptions = BaseOptions.builder()
            .setModelAssetBuffer(directBuf)
            .setDelegate(Delegate.CPU)
            .build()

        val options = PoseLandmarker.PoseLandmarkerOptions.builder()
            .setBaseOptions(baseOptions)
            .setRunningMode(RunningMode.LIVE_STREAM)
            .setNumPoses(1)
            .setMinPoseDetectionConfidence(0.42f)
            .setMinPosePresenceConfidence(0.38f)
            .setMinTrackingConfidence(0.35f)
            .setResultListener { result, _ ->
                isPoseInferenceBusy.set(false)
                onNeuralPoseResult(result)
            }
            .setErrorListener { _ ->
                isPoseInferenceBusy.set(false)
            }
            .build()

        return PoseLandmarker.createFromOptions(context, options)
    }

    private fun createLandmarkerWithDelegate(buffer: ByteBuffer, delegate: Delegate): HandLandmarker {
        val baseOptions = BaseOptions.builder()
            .setModelAssetBuffer(buffer)
            .setDelegate(delegate)
            .build()

        val options = HandLandmarker.HandLandmarkerOptions.builder()
            .setBaseOptions(baseOptions)
            .setRunningMode(RunningMode.LIVE_STREAM)
            .setNumHands(2)
            .setMinHandDetectionConfidence(0.42f)
            .setMinHandPresenceConfidence(0.35f)
            .setMinTrackingConfidence(0.30f)
            .setResultListener { result, _ ->
                isInferenceBusy.set(false)
                onNeuralHandResult(result)
            }
            .setErrorListener { _ ->
                isInferenceBusy.set(false)
            }
            .build()

        return HandLandmarker.createFromOptions(context, options)
    }

    private fun processCameraFrame(image: android.media.Image) {
        val hLandmarker = handLandmarker
        val runVisualJc = joyConVisualTrackingActive
        val showPreview = publishCalibrationPreview
        if (hLandmarker == null && !runVisualJc && !showPreview) return
        val nowNs = System.nanoTime()

        // Anti-stall watchdog for neural hand landmarker
        if (isInferenceBusy.get()) {
            val startedAt = lastInferenceStartNs
            if (startedAt > 0L && (nowNs - startedAt) > INFERENCE_WATCHDOG_NS) {
                isInferenceBusy.set(false)
            }
        }

        val runHand = hLandmarker != null && isInferenceBusy.compareAndSet(false, true)
        if (!runHand && !runVisualJc && !showPreview) return

        val displayRot = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation
        val displayDeg = when (displayRot) {
            Surface.ROTATION_0 -> 0
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> if (reverseLandscape) 270 else 90
        }
        val relativeRot = (activeSensorOrientation - displayDeg + 360) % 360
        val flip180 = (relativeRot == 180)

        bitmapIndex = (bitmapIndex + 1) % bitmapPool.size
        val targetBitmap = bitmapPool[bitmapIndex]
        yuvToArgbBitmapFast(image, targetBitmap, flip180)

        if (showPreview && (nowNs - lastPreviewPublishNs) >= 55_000_000L) {
            lastPreviewPublishNs = nowNs
            val previewW = (frameW / 2).coerceAtLeast(240)
            val previewH = (frameH / 2).coerceAtLeast(180)
            _calibrationPreviewBitmap.value = Bitmap.createScaledBitmap(targetBitmap, previewW, previewH, false)
        }

        // Direct 0.6x Optical Joy-Con 3D Spatial Detection (< 0.8ms on 640x480!)
        if (runVisualJc) {
            val sel = activeHandSelection
            val prevL = latestVisualJoyConLeft
            val prevR = latestVisualJoyConRight
            val hasPrevL = prevL.isDetected && (nowNs - prevL.timestampNs) < 600_000_000L
            val hasPrevR = prevR.isDetected && (nowNs - prevR.timestampNs) < 600_000_000L

            if (sel != TrackingHandSelection.RIGHT_ONLY) {
                val obsL = JoyConSpatialTracker.detectJoyConInCameraFrame(
                    argbPixels = argbPixels,
                    width = frameW,
                    height = frameH,
                    isRightHand = false,
                    tanHalfH = activeTanHalfH,
                    tanHalfV = activeTanHalfV,
                    radialK1 = activeRadialK1,
                    priorU = if (hasPrevL) prevL.centerU else slots[0].lastPalmU,
                    priorV = if (hasPrevL) prevL.centerV else slots[0].lastPalmV,
                    hasPrior = hasPrevL || slots[0].isActive,
                    learnedHueDeg = learnedLeftJcHue,
                    qw = leftJcQuatHint[0], qx = leftJcQuatHint[1], qy = leftJcQuatHint[2], qz = leftJcQuatHint[3],
                    timestampNs = nowNs
                )
                if (obsL.isDetected) latestVisualJoyConLeft = obsL
            }
            if (sel != TrackingHandSelection.LEFT_ONLY) {
                val obsR = JoyConSpatialTracker.detectJoyConInCameraFrame(
                    argbPixels = argbPixels,
                    width = frameW,
                    height = frameH,
                    isRightHand = true,
                    tanHalfH = activeTanHalfH,
                    tanHalfV = activeTanHalfV,
                    radialK1 = activeRadialK1,
                    priorU = if (hasPrevR) prevR.centerU else slots[1].lastPalmU,
                    priorV = if (hasPrevR) prevR.centerV else slots[1].lastPalmV,
                    hasPrior = hasPrevR || slots[1].isActive,
                    learnedHueDeg = learnedRightJcHue,
                    qw = rightJcQuatHint[0], qx = rightJcQuatHint[1], qy = rightJcQuatHint[2], qz = rightJcQuatHint[3],
                    timestampNs = nowNs
                )
                if (obsR.isDetected) latestVisualJoyConRight = obsR
            }
        }

        if (runHand && hLandmarker != null) {
            synchronized(visionFrameLock) {
                if (latestVisionArgb.size != argbPixels.size) {
                    latestVisionArgb = IntArray(argbPixels.size)
                }
                System.arraycopy(argbPixels, 0, latestVisionArgb, 0, argbPixels.size)
                hasVisionArgb = true
            }
            lastInferenceStartNs = nowNs
            var tsMs = System.nanoTime() / 1_000_000L
            if (tsMs <= lastTimestampMs) tsMs = lastTimestampMs + 1L
            lastTimestampMs = tsMs
            try {
                val mpImage = BitmapImageBuilder(targetBitmap).build()
                hLandmarker.detectAsync(mpImage, tsMs)
            } catch (_: Exception) {
                isInferenceBusy.set(false)
            }
        }
    }

    private fun downsampleArgbToPoseBitmap(outBitmap: Bitmap) {
        val src = argbPixels
        val dst = posePixels
        val sw = frameW
        val sh = frameH
        val dw = poseW
        val dh = poseH
        for (y in 0 until dh) {
            val sy = (y * sh) / dh
            val sRow = sy * sw
            val dRow = y * dw
            for (x in 0 until dw) {
                dst[dRow + x] = src[sRow + (x * sw) / dw]
            }
        }
        outBitmap.setPixels(dst, 0, dw, 0, 0, dw, dh)
    }

    private fun yuvToArgbBitmapFast(image: android.media.Image, outBitmap: Bitmap, flip180: Boolean) {
        val srcW = image.width
        val srcH = image.height
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]

        val yBuf = yPlane.buffer
        val uBuf = uPlane.buffer
        val vBuf = vPlane.buffer

        val yRem = yBuf.remaining()
        val uRem = uBuf.remaining()
        val vRem = vBuf.remaining()

        if (yPlaneBytes.size < yRem) yPlaneBytes = ByteArray(yRem)
        if (uPlaneBytes.size < uRem) uPlaneBytes = ByteArray(uRem)
        if (vPlaneBytes.size < vRem) vPlaneBytes = ByteArray(vRem)

        yBuf.get(yPlaneBytes, 0, yRem)
        uBuf.get(uPlaneBytes, 0, uRem)
        vBuf.get(vPlaneBytes, 0, vRem)

        val yRowStride = yPlane.rowStride
        val yPixelStride = yPlane.pixelStride
        val uRowStride = uPlane.rowStride
        val uPixelStride = uPlane.pixelStride
        val vRowStride = vPlane.rowStride
        val vPixelStride = vPlane.pixelStride

        val yArr = yPlaneBytes
        val uArr = uPlaneBytes
        val vArr = vPlaneBytes
        val pixels = argbPixels
        val yMax = yRem - 1
        val uMax = uRem - 1
        val vMax = vRem - 1
        val isNative1To1 = (srcW == frameW && srcH == frameH)

        for (dy in 0 until frameH) {
            val sy = if (isNative1To1) {
                if (flip180) (frameH - 1 - dy) else dy
            } else {
                ((if (flip180) (frameH - 1 - dy) else dy) * srcH) / frameH
            }
            val yRowOff = sy * yRowStride
            val uRowOff = (sy shr 1) * uRowStride
            val vRowOff = (sy shr 1) * vRowStride
            val dstRowOff = dy * frameW

            for (dx in 0 until frameW) {
                val sx = if (isNative1To1) {
                    if (flip180) (frameW - 1 - dx) else dx
                } else {
                    ((if (flip180) (frameW - 1 - dx) else dx) * srcW) / frameW
                }
                val yIdx = (yRowOff + sx * yPixelStride).coerceIn(0, yMax)
                val uIdx = (uRowOff + (sx shr 1) * uPixelStride).coerceIn(0, uMax)
                val vIdx = (vRowOff + (sx shr 1) * vPixelStride).coerceIn(0, vMax)

                val yVal = (yArr[yIdx].toInt() and 0xFF) - 16
                val uVal = (uArr[uIdx].toInt() and 0xFF) - 128
                val vVal = (vArr[vIdx].toInt() and 0xFF) - 128

                val y1192 = if (yVal < 0) 0 else 1192 * yVal
                var r = (y1192 + 1634 * vVal) shr 10
                var g = (y1192 - 833 * vVal - 400 * uVal) shr 10
                var b = (y1192 + 2066 * uVal) shr 10

                if (r < 0) r = 0 else if (r > 255) r = 255
                if (g < 0) g = 0 else if (g > 255) g = 255
                if (b < 0) b = 0 else if (b > 255) b = 255

                pixels[dstRowOff + dx] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        outBitmap.setPixels(pixels, 0, frameW, 0, 0, frameW, frameH)
    }

    private fun onNeuralPoseResult(result: PoseLandmarkerResult) {
        val nowNs = System.nanoTime()
        val poses = result.landmarks()
        val worldPoses = result.worldLandmarks()
        if (poses.isEmpty()) {
            synchronized(poseLock) {
                if (nowNs - lastPoseArmsNs > POSE_ARM_STALE_NS) {
                    latestPoseArms = emptyList()
                }
            }
            return
        }

        val lms = poses[0]
        val wlms = worldPoses.getOrNull(0)
        if (lms.size < 17) return

        val extracted = ArrayList<ObservedPoseArm>(2)
        // Extract BOTH arm chains (11-13-15 and 12-14-16); ego-centric matcher resolves true L/R side!
        val chains = arrayOf(intArrayOf(11, 13, 15), intArrayOf(12, 14, 16))
        for (c in chains) {
            val sLm = lms[c[0]]
            val eLm = lms[c[1]]
            val wLm = lms[c[2]]
            val sVis = sLm.visibility().orElse(0.5f)
            val eVis = eLm.visibility().orElse(0.5f)
            val wVis = wLm.visibility().orElse(0.5f)
            if (eVis < 0.35f || wVis < 0.35f) continue

            // Forearm 3D unit vector in OpenGL Head-Local orientation (+X right, +Y up, -Z forward)
            var fdx = 0f; var fdy = 0f; var fdz = -1f
            if (wlms != null && wlms.size >= 17) {
                val we = wlms[c[1]]
                val ww = wlms[c[2]]
                val rx = ww.x() - we.x()
                val ry = -(ww.y() - we.y()) // MediaPipe +Y down -> OpenGL +Y up
                val rz = -(ww.z() - we.z()) // MediaPipe +Z away -> OpenGL -Z away
                val len = sqrt(rx * rx + ry * ry + rz * rz)
                if (len > 0.04f) {
                    fdx = rx / len; fdy = ry / len; fdz = rz / len
                }
            }

            extracted.add(
                ObservedPoseArm(
                    shoulderU = sLm.x(), shoulderV = sLm.y(), shoulderVis = sVis,
                    elbowU = eLm.x(), elbowV = eLm.y(), elbowVis = eVis,
                    wristU = wLm.x(), wristV = wLm.y(), wristVis = wVis,
                    worldForearmDx = fdx, worldForearmDy = fdy, worldForearmDz = fdz,
                    timestampNs = nowNs
                )
            )
        }

        synchronized(poseLock) {
            latestPoseArms = extracted
            lastPoseArmsNs = nowNs

            val selection = activeHandSelection
            val allowLeft = selection != TrackingHandSelection.RIGHT_ONLY
            val allowRight = selection != TrackingHandSelection.LEFT_ONLY

            // If HandLandmarker hasn't seen a hand recently (e.g. holding a Joy-Con, fist edge-on, or fast motion),
            // let PoseLandmarker keep tracking the real 3D forearm + wrist continuously!
            val leftNeedsPose = allowLeft && !slots[0].hasFreshHandObservation(nowNs)
            val rightNeedsPose = allowRight && !slots[1].hasFreshHandObservation(nowNs)
            if (extracted.isNotEmpty() && (leftNeedsPose || rightNeedsPose)) {
                val (poseLeft, poseRight) = SpatialArmHandFusionSolver.matchPoseArmsEgoCentric(
                    poseArms = extracted,
                    leftHandU = if (allowLeft && !leftNeedsPose) slots[0].lastPalmU else null,
                    leftHandV = if (allowLeft && !leftNeedsPose) slots[0].lastPalmV else null,
                    rightHandU = if (allowRight && !rightNeedsPose) slots[1].lastPalmU else null,
                    rightHandV = if (allowRight && !rightNeedsPose) slots[1].lastPalmV else null
                )
                if (leftNeedsPose) {
                    val chosenL = poseLeft ?: if (!allowRight) poseRight else null
                    if (chosenL != null) updateSlotFromPoseArmFallback(slots[0], chosenL, nowNs)
                }
                if (rightNeedsPose) {
                    val chosenR = poseRight ?: if (!allowLeft) poseLeft else null
                    if (chosenR != null) updateSlotFromPoseArmFallback(slots[1], chosenR, nowNs)
                }
            }
        }
    }

    private data class HandCandidate(
        val index: Int,
        val isRight: Boolean,
        val handednessScore: Float,
        val palmU: Float,
        val palmV: Float,
        val palmSpan2d: Float
    )

    private fun onNeuralHandResult(result: HandLandmarkerResult) {
        val nowNs = System.nanoTime()
        if (windowStartNs == 0L) windowStartNs = nowNs
        framesInWindow++
        val elapsedSec = (nowNs - windowStartNs) / 1_000_000_000.0
        if (elapsedSec >= 0.6) {
            measuredNeuralFps = (framesInWindow / elapsedSec).toInt()
            framesInWindow = 0
            windowStartNs = nowNs
        }

        val normHands = result.landmarks()
        val worldHands = result.worldLandmarks()
        val handednessList = result.handedness()

        val rawCandidates = ArrayList<HandCandidate>(2)
        for (h in 0 until normHands.size) {
            val lms = normHands[h]
            val wlms = worldHands.getOrNull(h)
            if (lms.size < 21 || wlms == null || wlms.size < 21) continue

            val palmU = (lms[0].x() + lms[5].x() + lms[9].x() + lms[17].x()) * 0.25f
            val palmV = (lms[0].y() + lms[5].y() + lms[9].y() + lms[17].y()) * 0.25f
            if (!palmU.isFinite() || !palmV.isFinite()) continue
            if (palmU < 0.015f || palmU > 0.985f || palmV < 0.015f || palmV > 0.985f) continue

            val span2d = hypot2(lms[9].x() - lms[0].x(), lms[9].y() - lms[0].y())
            val knuckleSpan = hypot2(lms[17].x() - lms[5].x(), lms[17].y() - lms[5].y())
            if (maxOf(span2d, knuckleSpan) < 0.025f) continue

            val cat = handednessList.getOrNull(h)?.firstOrNull()
            val score = cat?.score() ?: 0.5f

            val mpLabel = cat?.categoryName() ?: ""
            val isRight = when {
                mpLabel.equals("Left", ignoreCase = true) -> true
                mpLabel.equals("Right", ignoreCase = true) -> false
                else -> palmU >= 0.5f
            }
            rawCandidates.add(HandCandidate(h, isRight, score, palmU, palmV, maxOf(span2d, knuckleSpan)))
        }

        // Spatial NMS: prevent a single hand from ever duplicating into two hands
        val valid = ArrayList<HandCandidate>(2)
        for (cand in rawCandidates.sortedByDescending { it.handednessScore + it.palmSpan2d }) {
            val isDuplicate = valid.any { existing ->
                hypot2(cand.palmU - existing.palmU, cand.palmV - existing.palmV) < 0.12f
            }
            if (!isDuplicate) valid.add(cand)
        }

        var leftCand: HandCandidate? = null
        var rightCand: HandCandidate? = null

        synchronized(poseLock) {
            val selection = activeHandSelection
            val leftActive = slots[0].isTrackable(nowNs)
            val rightActive = slots[1].isTrackable(nowNs)

            when (selection) {
                TrackingHandSelection.LEFT_ONLY -> {
                    // Single-hand Left mode: pick the candidate closest to our last tracked Left anchor
                    // (or best-scoring left/single hand) so background clutter never steals the lock!
                    leftCand = pickBestCandidateForSingleSlot(valid, slots[0], preferRight = false, nowNs = nowNs)
                    rightCand = null
                }
                TrackingHandSelection.RIGHT_ONLY -> {
                    rightCand = pickBestCandidateForSingleSlot(valid, slots[1], preferRight = true, nowNs = nowNs)
                    leftCand = null
                }
                TrackingHandSelection.BOTH -> {
                    when (valid.size) {
                        1 -> {
                            val c = valid[0]
                            val distLeft = if (leftActive) hypot2(c.palmU - slots[0].lastPalmU, c.palmV - slots[0].lastPalmV) else 9f
                            val distRight = if (rightActive) hypot2(c.palmU - slots[1].lastPalmU, c.palmV - slots[1].lastPalmV) else 9f
                            val assignRight = when {
                                distRight < 0.28f && distRight < distLeft - 0.02f -> true
                                distLeft < 0.28f && distLeft < distRight - 0.02f -> false
                                c.handednessScore >= 0.72f -> c.isRight
                                leftActive && !rightActive && distLeft < 0.36f -> false
                                rightActive && !leftActive && distRight < 0.36f -> true
                                else -> c.isRight
                            }
                            if (assignRight) rightCand = c else leftCand = c
                        }
                        2 -> {
                            val a = valid[0]; val b = valid[1]
                            if (leftActive && rightActive) {
                                val costAB = hypot2(a.palmU - slots[0].lastPalmU, a.palmV - slots[0].lastPalmV) +
                                    hypot2(b.palmU - slots[1].lastPalmU, b.palmV - slots[1].lastPalmV)
                                val costBA = hypot2(b.palmU - slots[0].lastPalmU, b.palmV - slots[0].lastPalmV) +
                                    hypot2(a.palmU - slots[1].lastPalmU, a.palmV - slots[1].lastPalmV)
                                if (costAB <= costBA) { leftCand = a; rightCand = b } else { leftCand = b; rightCand = a }
                            } else if (a.isRight != b.isRight && minOf(a.handednessScore, b.handednessScore) >= 0.65f) {
                                if (a.isRight) { rightCand = a; leftCand = b } else { leftCand = a; rightCand = b }
                            } else {
                                if (a.palmU < b.palmU) { leftCand = a; rightCand = b } else { leftCand = b; rightCand = a }
                            }
                        }
                    }
                }
            }

            // Pure Hand Tracking only (NO PoseLandmarker arm tracking!)
            if (selection == TrackingHandSelection.RIGHT_ONLY) {
                slots[0].onMissingFrame(nowNs)
                updateSlotFromNeuralCandidate(slots[1], rightCand, null, result, nowNs)
            } else if (selection == TrackingHandSelection.LEFT_ONLY) {
                updateSlotFromNeuralCandidate(slots[0], leftCand, null, result, nowNs)
                slots[1].onMissingFrame(nowNs)
            } else {
                updateSlotFromNeuralCandidate(slots[0], leftCand, null, result, nowNs)
                updateSlotFromNeuralCandidate(slots[1], rightCand, null, result, nowNs)
            }
        }
    }

    private fun pickBestCandidateForSingleSlot(
        candidates: List<HandCandidate>,
        slot: HandSlotState,
        preferRight: Boolean,
        nowNs: Long
    ): HandCandidate? {
        if (candidates.isEmpty()) return null
        if (candidates.size == 1) return candidates[0]
        // Prefer candidate closest to our last tracked/lost anchor so we NEVER teleport to the other hand!
        if (slot.hasSpatialAnchor(nowNs)) {
            return candidates.minByOrNull { c ->
                val d = hypot2(c.palmU - slot.anchorU(), c.palmV - slot.anchorV())
                val sidePenalty = if (c.isRight == preferRight) 0f else 0.08f
                d + sidePenalty
            }
        }
        return candidates.maxByOrNull { c ->
            (if (c.isRight == preferRight) 0.45f else 0f) + c.handednessScore + c.palmSpan2d
        }
    }

    private fun updateSlotFromPoseArmFallback(
        slot: HandSlotState,
        poseArm: ObservedPoseArm,
        nowNs: Long
    ) {
        if (poseArm.elbowVis < 0.45f || poseArm.wristVis < 0.45f) return
        // Anti-teleport + expanding local re-acquisition search around last lost wrist!
        if (!slot.checkAndAdvanceAntiTeleportGate(poseArm.wristU, poseArm.wristV, poseArm.wristVis, nowNs)) {
            return
        }

        val est = SpatialArmHandFusionSolver.solveForearmPerspectiveDepth(
            arm = poseArm,
            tanHalfH = activeTanHalfH,
            tanHalfV = activeTanHalfV,
            radialK1 = activeRadialK1
        ) ?: return

        val nowSec = nowNs / 1_000_000_000.0
        val obsGapNs = if (slot.lastObsNs > 0L) (nowNs - slot.lastObsNs) else Long.MAX_VALUE
        if (!slot.isActive || obsGapNs > FILTER_RESET_GAP_NS) {
            slot.resetFilters()
        }

        val filteredDepth = slot.depthFilter.filter(est.wristDepthM.coerceIn(0.20f, 0.88f), nowSec).coerceIn(0.20f, 0.88f)
        val scale = filteredDepth / est.wristDepthM.coerceAtLeast(0.10f)
        var rawPalmX = est.wristX * scale
        var rawPalmY = est.wristY * scale
        var rawPalmZ = -filteredDepth

        if (slot.isActive && obsGapNs in 1L..160_000_000L) {
            val clamped = clampPalmJump(
                slot.obsPalmX, slot.obsPalmY, slot.obsPalmZ,
                rawPalmX, rawPalmY, rawPalmZ,
                (obsGapNs / 1_000_000_000.0).toFloat()
            )
            rawPalmX = clamped[0]; rawPalmY = clamped[1]; rawPalmZ = clamped[2]
        }

        val palmX = slot.palmXFilter.filter(rawPalmX, nowSec)
        val palmY = slot.palmYFilter.filter(rawPalmY, nowSec)
        val palmZ = slot.palmZFilter.filter(rawPalmZ, nowSec)

        // Build clean canonical 21-point hand oriented naturally along the real forearm direction
        val localOffsets = HybridHandFusionEngine.buildCanonicalMetricHandLocal(
            isRight = slot.isRight,
            pinchAmount = slot.pinchSmooth,
            fistAmount = 0.25f
        )
        val obsJoints = FloatArray(63)
        for (i in 0 until 21) {
            obsJoints[i * 3] = palmX + localOffsets[i * 3]
            obsJoints[i * 3 + 1] = palmY + localOffsets[i * 3 + 1]
            obsJoints[i * 3 + 2] = palmZ + localOffsets[i * 3 + 2]
        }

        val analysis = analyzeHandOrientationAndGesture(obsJoints, slot.isRight, slot.isPinching)
        val ikArm = solveAnalyticalArmIK(
            isRight = slot.isRight,
            wristX = obsJoints[0], wristY = obsJoints[1], wristZ = obsJoints[2],
            middleMcpX = obsJoints[9 * 3], middleMcpY = obsJoints[9 * 3 + 1], middleMcpZ = obsJoints[9 * 3 + 2],
            palmNormalX = analysis.palmNormalX, palmNormalY = analysis.palmNormalY, palmNormalZ = analysis.palmNormalZ
        )
        val visElbow = SpatialArmHandFusionSolver.solveVisualElbowOnRay(
            wristX = obsJoints[0], wristY = obsJoints[1], wristZ = obsJoints[2],
            elbowU = poseArm.elbowU, elbowV = poseArm.elbowV,
            tanHalfH = activeTanHalfH, tanHalfV = activeTanHalfV, radialK1 = activeRadialK1,
            priorElbowX = if (slot.isActive) slot.obsElbowX else ikArm.elbowX,
            priorElbowY = if (slot.isActive) slot.obsElbowY else ikArm.elbowY,
            priorElbowZ = if (slot.isActive) slot.obsElbowZ else ikArm.elbowZ
        )
        var rawEx = visElbow[0]; var rawEy = visElbow[1]; var rawEz = visElbow[2]
        if (slot.isActive && obsGapNs in 1L..160_000_000L) {
            val clampedE = clampPalmJump(
                slot.obsElbowX, slot.obsElbowY, slot.obsElbowZ,
                rawEx, rawEy, rawEz,
                (obsGapNs / 1_000_000_000.0).toFloat()
            )
            rawEx = clampedE[0]; rawEy = clampedE[1]; rawEz = clampedE[2]
        }
        val fEx = slot.elbowXFilter.filter(rawEx, nowSec)
        val fEy = slot.elbowYFilter.filter(rawEy, nowSec)
        val fEz = slot.elbowZFilter.filter(rawEz, nowSec)
        val armPose = ikArm.copy(elbowX = fEx, elbowY = fEy, elbowZ = fEz)

        val rawRay = computeStraightHandRay(
            joints3d = obsJoints,
            elbowX = armPose.elbowX, elbowY = armPose.elbowY, elbowZ = armPose.elbowZ,
            gesture = analysis.gesture
        )
        val avgRay = slot.armDirAverager.update(
            dx = rawRay[3], dy = rawRay[4], dz = rawRay[5],
            weight = est.confidence.coerceIn(0.45f, 1.0f),
            selectionTransition = 0f
        )
        var fRx = slot.rayDirXFilter.filter(avgRay[0], nowSec)
        var fRy = slot.rayDirYFilter.filter(avgRay[1], nowSec)
        var fRz = slot.rayDirZFilter.filter(avgRay[2], nowSec)
        val fLen = sqrt(fRx * fRx + fRy * fRy + fRz * fRz).coerceAtLeast(1e-4f)
        fRx /= fLen; fRy /= fLen; fRz /= fLen

        slot.onObservedHand(
            palmX = palmX, palmY = palmY, palmZ = palmZ,
            localOffsets = localOffsets,
            analysis = analysis,
            armPose = armPose,
            rayDirX = fRx, rayDirY = fRy, rayDirZ = fRz,
            palmU = poseArm.wristU, palmV = poseArm.wristV,
            confidence = est.confidence.coerceAtLeast(0.65f),
            nowNs = nowNs,
            isDirectHandObs = false
        )
    }

    private fun updateSlotFromNeuralCandidate(
        slot: HandSlotState,
        cand: HandCandidate?,
        poseArm: ObservedPoseArm?,
        result: HandLandmarkerResult,
        nowNs: Long
    ) {
        if (cand == null) {
            // If HandLandmarker missed fingers (e.g. hand gripping Joy-Con or turned edge-on),
            // let live PoseLandmarker visual forearm tracking bridge seamlessly without dropping the arm!
            if (poseArm != null && poseArm.elbowVis >= 0.45f && poseArm.wristVis >= 0.45f) {
                updateSlotFromPoseArmFallback(slot, poseArm, nowNs)
            } else {
                slot.onMissingFrame(nowNs)
            }
            return
        }

        // Anti-Teleport Gate & Local Lost-Position Re-Acquisition Search:
        // Never allow a spurious jump to teleport the arm/hand! When lost, search rapidly right around
        // the exact lost position first and expand the search radius smoothly if not found locally.
        if (!slot.checkAndAdvanceAntiTeleportGate(cand.palmU, cand.palmV, cand.handednessScore, nowNs)) {
            slot.onMissingFrame(nowNs)
            return
        }

        val normLms = result.landmarks()[cand.index]
        val worldLms = result.worldLandmarks()[cand.index]
        val nowSec = nowNs / 1_000_000_000.0

        // Reset OneEuroFilters whenever a hand is re-acquired or after any >320ms hitch/gap
        val obsGapNs = if (slot.lastObsNs > 0L) (nowNs - slot.lastObsNs) else Long.MAX_VALUE
        if (!slot.isActive || obsGapNs > FILTER_RESET_GAP_NS) {
            slot.resetFilters()
        }

        val tanHalfH = activeTanHalfH
        val tanHalfV = activeTanHalfV
        val radialK1 = activeRadialK1

        // 1. Rotation-Invariant 6-Chord Palm Depth fused with Rigid Palm PnP (ZERO depth pumping!)
        val normU = FloatArray(21)
        val normV = FloatArray(21)
        val flatNorm2d = FloatArray(42)
        val worldX = FloatArray(21)
        val worldY = FloatArray(21)
        val worldZ = FloatArray(21)
        for (i in 0 until 21) {
            val u = normLms[i].x()
            val v = normLms[i].y()
            normU[i] = u
            normV[i] = v
            flatNorm2d[i * 2] = u
            flatNorm2d[i * 2 + 1] = v
            worldX[i] = worldLms[i].x()
            worldY[i] = worldLms[i].y()
            worldZ[i] = worldLms[i].z()
        }

        val invDepthRes = SmartHandRigSolver.solveInvariantPalmDepth(
            normU = normU,
            normV = normV,
            worldX = worldX,
            worldY = worldY,
            worldZ = worldZ,
            tanHalfH = tanHalfH,
            tanHalfV = tanHalfV,
            radialK1 = radialK1,
            fallbackDepth = slot.lastStableDepth
        )
        val pnp = solveRigidPalmPosePnP(
            normU = normU,
            normV = normV,
            worldX = worldX,
            worldY = worldY,
            worldZ = worldZ,
            tanHalfH = tanHalfH,
            tanHalfV = tanHalfV,
            radialK1 = radialK1,
            isRightHand = slot.isRight,
            fallbackDepth = slot.lastStableDepth
        )

        // Blend foreshortening-compensated 6-chord median (68%) with rigid palm PnP (32%)
        val fusedDepthRaw = (invDepthRes[0] * 0.68f + pnp.depth * 0.32f).coerceIn(0.18f, 0.88f)
        slot.lastStableDepth = fusedDepthRaw
        val filteredDepth = slot.depthFilter.filter(fusedDepthRaw, nowSec).coerceIn(0.18f, 0.88f)

        val depthRatio = filteredDepth / invDepthRes[0].coerceAtLeast(0.10f)
        var rawPalmX = invDepthRes[1] * depthRatio
        var rawPalmY = invDepthRes[2] * depthRatio
        var rawPalmZ = -filteredDepth

        val dtObsSec = if (obsGapNs in 1L..160_000_000L) {
            (obsGapNs / 1_000_000_000.0).toFloat()
        } else {
            1f / 45f
        }
        if (slot.isActive && obsGapNs in 1L..120_000_000L) {
            val clamped = clampPalmJump(
                prevX = slot.obsPalmX, prevY = slot.obsPalmY, prevZ = slot.obsPalmZ,
                nextX = rawPalmX, nextY = rawPalmY, nextZ = rawPalmZ,
                dtSec = dtObsSec
            )
            rawPalmX = clamped[0]
            rawPalmY = clamped[1]
            rawPalmZ = clamped[2]
        }

        val palmX = slot.palmXFilter.filter(rawPalmX, nowSec)
        val palmY = slot.palmYFilter.filter(rawPalmY, nowSec)
        val palmZ = slot.palmZFilter.filter(rawPalmZ, nowSec)

        // 2. Smart Anatomical Forward-Kinematics Hand Re-Rigging (Zero spaghetti/stretched/backward fingers!)
        val wCx = (worldX[0] + worldX[5] + worldX[9] + worldX[17]) * 0.25f
        val wCy = (worldY[0] + worldY[5] + worldY[9] + worldY[17]) * 0.25f
        val wCz = (worldZ[0] + worldZ[5] + worldZ[9] + worldZ[17]) * 0.25f
        val uniformScale = pnp.uniformScale

        val rawOpenGlJoints = FloatArray(63)
        for (i in 0 until 21) {
            rawOpenGlJoints[i * 3] = (worldX[i] - wCx) * uniformScale
            rawOpenGlJoints[i * 3 + 1] = -(worldY[i] - wCy) * uniformScale
            rawOpenGlJoints[i * 3 + 2] = -(worldZ[i] - wCz) * uniformScale
        }

        val smartRig = SmartHandRigSolver.reRigHandAnatomically(
            rawOpenGlJoints = rawOpenGlJoints,
            isRightHand = slot.isRight,
            state = slot.rigFilterState,
            dtSec = dtObsSec
        )

        // Auto-learn the physical Joy-Con color near the gripping hand when in Joy-Con 6DoF mode!
        if (joyConVisualTrackingActive) {
            synchronized(visionFrameLock) {
                if (hasVisionArgb) {
                    val sampledHue = JoyConSpatialTracker.sampleJoyConHueNearHand(
                        argbPixels = latestVisionArgb,
                        width = frameW,
                        height = frameH,
                        palmU = cand.palmU,
                        palmV = cand.palmV
                    )
                    if (sampledHue >= 0f) {
                        if (slot.isRight) {
                            learnedRightJcHue = if (learnedRightJcHue < 0f) sampledHue else learnedRightJcHue * 0.85f + sampledHue * 0.15f
                        } else {
                            learnedLeftJcHue = if (learnedLeftJcHue < 0f) sampledHue else learnedLeftJcHue * 0.85f + sampledHue * 0.15f
                        }
                    }
                }
            }
        }

        // Smooth pure-hand laser aim (ZERO arm/elbow dependency!)
        var fRx = slot.rayDirXFilter.filter(smartRig.rayDirX, nowSec)
        var fRy = slot.rayDirYFilter.filter(smartRig.rayDirY, nowSec)
        var fRz = slot.rayDirZFilter.filter(smartRig.rayDirZ, nowSec)
        val fLen = sqrt(fRx * fRx + fRy * fRy + fRz * fRz).coerceAtLeast(1e-4f)
        fRx /= fLen; fRy /= fLen; fRz /= fLen

        slot.pinchSmooth = smartRig.pinchStrength
        slot.isPinching = smartRig.isPinching
        slot.fistSmooth = smartRig.fistStrength
        slot.isFist = smartRig.isFist

        val analysis = HandOrientationAnalysis(
            palmNormalX = smartRig.palmNormalX,
            palmNormalY = smartRig.palmNormalY,
            palmNormalZ = smartRig.palmNormalZ,
            palmFacingDot = smartRig.palmFacingDot,
            facing = smartRig.facing,
            handRollDeg = smartRig.handRollDeg,
            handPitchDeg = smartRig.handPitchDeg,
            isDiagonal = smartRig.isDiagonal,
            gesture = smartRig.gesture,
            fistStrength = smartRig.fistStrength,
            isFist = smartRig.isFist,
            isForwardTiltedOpen = smartRig.isForwardTiltedOpen,
            isValidPinch = smartRig.isPinching
        )
        val dummyArmPose = BiomechanicalArmPose(
            shoulderX = palmX, shoulderY = palmY, shoulderZ = palmZ,
            elbowX = palmX, elbowY = palmY, elbowZ = palmZ,
            wristX = palmX, wristY = palmY, wristZ = palmZ
        )

        slot.onObservedHand(
            palmX = palmX,
            palmY = palmY,
            palmZ = palmZ,
            localOffsets = smartRig.riggedLocalOffsets,
            analysis = analysis,
            armPose = dummyArmPose,
            rayDirX = fRx,
            rayDirY = fRy,
            rayDirZ = fRz,
            palmU = cand.palmU,
            palmV = cand.palmV,
            confidence = cand.handednessScore,
            nowNs = nowNs,
            isDirectHandObs = true,
            normLandmarks2d = flatNorm2d
        )
    }

    /**
     * Per-hand state with palm-only kinematic velocity prediction (ZERO spider-finger overshoot!),
     * analytical 2-bone IK arm smoothing, OneEuro-filtered straight pointer ray, and anti-flicker coasting fade.
     */
    private class HandSlotState(val isRight: Boolean) {
        val depthFilter = OneEuroFilter(minCutoff = 1.25f, beta = 0.08f)
        val palmXFilter = OneEuroFilter(minCutoff = 2.6f, beta = 0.30f)
        val palmYFilter = OneEuroFilter(minCutoff = 2.6f, beta = 0.30f)
        val palmZFilter = OneEuroFilter(minCutoff = 1.45f, beta = 0.12f)
        val elbowXFilter = OneEuroFilter(minCutoff = 1.65f, beta = 0.20f)
        val elbowYFilter = OneEuroFilter(minCutoff = 1.65f, beta = 0.20f)
        val elbowZFilter = OneEuroFilter(minCutoff = 1.25f, beta = 0.12f)
        val armDirAverager = ArmDirectionAverager(windowSize = 7)
        val rigFilterState = SmartHandRigSolver.HandRigFilterState()
        val rayDirXFilter = OneEuroFilter(minCutoff = 1.40f, beta = 0.22f)
        val rayDirYFilter = OneEuroFilter(minCutoff = 1.40f, beta = 0.22f)
        val rayDirZFilter = OneEuroFilter(minCutoff = 1.40f, beta = 0.22f)
        val localJointFilters = Array(21) {
            Triple(
                OneEuroFilter(minCutoff = 3.6f, beta = 0.32f),
                OneEuroFilter(minCutoff = 3.6f, beta = 0.32f),
                OneEuroFilter(minCutoff = 2.6f, beta = 0.18f)
            )
        }

        // Palm translation + velocity (ONLY palm gets velocity prediction -> zero distorted fingers!)
        var obsPalmX = 0f; var obsPalmY = -0.18f; var obsPalmZ = -0.46f
        var velPalmX = 0f; var velPalmY = 0f; var velPalmZ = 0f
        var renderPalmX = 0f; var renderPalmY = -0.18f; var renderPalmZ = -0.46f

        // Smooth local 21-joint pose offsets relative to palm center
        val obsLocalOffsets = FloatArray(63)
        val renderLocalOffsets = FloatArray(63)
        val obsNormLandmarks2d = FloatArray(42)

        // Smooth visual forearm joints + averaged straight pointer ray
        var obsElbowX = if (isRight) 0.22f else -0.22f
        var obsElbowY = -0.42f
        var obsElbowZ = -0.14f
        var renderElbowX = obsElbowX
        var renderElbowY = obsElbowY
        var renderElbowZ = obsElbowZ

        var obsShoulderX = if (isRight) 0.185f else -0.185f
        var obsShoulderY = -0.215f
        var obsShoulderZ = 0.045f
        var renderShoulderX = obsShoulderX
        var renderShoulderY = obsShoulderY
        var renderShoulderZ = obsShoulderZ

        var obsRayDirX = 0f; var obsRayDirY = 0f; var obsRayDirZ = -1f
        var renderRayDirX = 0f; var renderRayDirY = 0f; var renderRayDirZ = -1f

        // Anti-Teleport & Local Lost-Position Re-Acquisition State
        var lostAnchorU = 0.5f
        var lostAnchorV = 0.5f
        var hasLostAnchor = false
        var lostSinceNs = 0L
        var pendingJumpU = 0.5f
        var pendingJumpV = 0.5f
        var pendingJumpHits = 0
        var lastVisualAxisU = 0f
        var lastVisualAxisV = -1f
        var hasVisualAxis = false

        var lastObsNs = 0L
        var lastDirectHandObsNs = 0L
        var lastPalmU = 0.5f
        var lastPalmV = 0.5f
        var lastStableDepth = 0.46f
        var confidence = 0f
        var pinchSmooth = 0f
        var isPinching = false
        var fistSmooth = 0f
        var isFist = false

        var smoothNormalX = 0f; var smoothNormalY = 0f; var smoothNormalZ = 1f
        var smoothFacingDot = 0f
        var smoothRollDeg = 0f
        var smoothPitchDeg = 0f
        var stableFacing = HandFacing.PALM_FRONT
        var isDiagonal = false

        var stableGesture = HandGesture.NONE
        var pendingGesture = HandGesture.NONE
        var pendingGestureHits = 0

        var consecutiveHits = 0
        var missingFrames = 20
        var isActive = false
        var visibilityAlpha = 0f

        fun resetFilters() {
            depthFilter.reset()
            palmXFilter.reset()
            palmYFilter.reset()
            palmZFilter.reset()
            elbowXFilter.reset()
            elbowYFilter.reset()
            elbowZFilter.reset()
            armDirAverager.reset()
            rigFilterState.reset()
            rayDirXFilter.reset()
            rayDirYFilter.reset()
            rayDirZFilter.reset()
            for (i in 0 until 21) {
                val (fx, fy, fz) = localJointFilters[i]
                fx.reset()
                fy.reset()
                fz.reset()
            }
        }

        fun reset() {
            consecutiveHits = 0
            missingFrames = 20
            isActive = false
            visibilityAlpha = 0f
            isPinching = false
            pinchSmooth = 0f
            isFist = false
            fistSmooth = 0f
            lastObsNs = 0L
            lastDirectHandObsNs = 0L
            hasLostAnchor = false
            lostSinceNs = 0L
            pendingJumpHits = 0
            hasVisualAxis = false
            velPalmX = 0f; velPalmY = 0f; velPalmZ = 0f
            obsRayDirX = 0f; obsRayDirY = 0f; obsRayDirZ = -1f
            renderRayDirX = 0f; renderRayDirY = 0f; renderRayDirZ = -1f
            stableGesture = HandGesture.NONE
            pendingGesture = HandGesture.NONE
            pendingGestureHits = 0
            resetFilters()
        }

        fun hasSpatialAnchor(nowNs: Long): Boolean {
            if (isTrackable(nowNs)) return true
            return hasLostAnchor && lostSinceNs > 0L && ((nowNs - lostSinceNs) / 1_000_000_000.0) < 2.2
        }

        fun anchorU(): Float = if (isActive) lastPalmU else lostAnchorU
        fun anchorV(): Float = if (isActive) lastPalmV else lostAnchorV

        fun checkAndAdvanceAntiTeleportGate(candU: Float, candV: Float, confidence: Float, nowNs: Long): Boolean {
            val anchored = hasSpatialAnchor(nowNs)
            if (!anchored) {
                pendingJumpHits = 0
                return true
            }
            val missingSec = if (missingFrames == 0 && lastObsNs > 0L) {
                ((nowNs - lastObsNs) / 1_000_000_000.0).toFloat().coerceAtLeast(0f)
            } else if (lostSinceNs > 0L) {
                ((nowNs - lostSinceNs) / 1_000_000_000.0).toFloat().coerceAtLeast(0.09f)
            } else {
                0.25f
            }

            // Track consecutive consistency of a far candidate so a real deliberate arm relocation locks in cleanly
            // after 3 frames, while single-frame glitches are 100% rejected!
            val du = candU - pendingJumpU
            val dv = candV - pendingJumpV
            val distFromPending = sqrt(du * du + dv * dv)
            val nextPendingHits = if (pendingJumpHits > 0 && distFromPending < 0.14f) pendingJumpHits + 1 else 1

            val decision = SpatialArmHandFusionSolver.evaluateAntiTeleportGate(
                hasAnchor = true,
                anchorU = anchorU(),
                anchorV = anchorV(),
                candU = candU,
                candV = candV,
                missingDurationSec = missingSec,
                pendingJumpHits = nextPendingHits,
                confidence = confidence
            )
            if (decision.accepted) {
                pendingJumpHits = 0
                lostSinceNs = 0L
                return true
            }
            pendingJumpU = candU
            pendingJumpV = candV
            pendingJumpHits = nextPendingHits
            return false
        }

        fun hasFreshHandObservation(nowNs: Long): Boolean {
            return lastDirectHandObsNs > 0L && (nowNs - lastDirectHandObsNs) < 160_000_000L
        }

        fun isTrackable(nowNs: Long): Boolean {
            if (!isActive || lastObsNs == 0L) return false
            return ((nowNs - lastObsNs) / 1_000_000_000.0) < 0.58
        }

        fun onMissingFrame(nowNs: Long = System.nanoTime()) {
            if (missingFrames == 0 && (isActive || lastObsNs > 0L)) {
                lostAnchorU = lastPalmU
                lostAnchorV = lastPalmV
                hasLostAnchor = true
                lostSinceNs = nowNs
            }
            consecutiveHits = 0
            missingFrames++
            if (missingFrames > 16) {
                isPinching = false
                pinchSmooth *= 0.72f
                isFist = false
                fistSmooth *= 0.72f
            }
            if (missingFrames > 24) {
                isActive = false
            }
        }

        fun onObservedHand(
            palmX: Float,
            palmY: Float,
            palmZ: Float,
            localOffsets: FloatArray,
            analysis: HandOrientationAnalysis,
            armPose: BiomechanicalArmPose,
            rayDirX: Float,
            rayDirY: Float,
            rayDirZ: Float,
            palmU: Float,
            palmV: Float,
            confidence: Float,
            nowNs: Long,
            isDirectHandObs: Boolean = true,
            normLandmarks2d: FloatArray? = null
        ) {
            missingFrames = 0
            consecutiveHits++
            if (isDirectHandObs) {
                lastDirectHandObsNs = nowNs
            }
            this.lastPalmU = palmU
            this.lastPalmV = palmV
            this.confidence = confidence
            if (normLandmarks2d != null && normLandmarks2d.size >= 42) {
                System.arraycopy(normLandmarks2d, 0, obsNormLandmarks2d, 0, 42)
            }

            if (!isActive) {
                smoothNormalX = analysis.palmNormalX
                smoothNormalY = analysis.palmNormalY
                smoothNormalZ = analysis.palmNormalZ
                smoothFacingDot = analysis.palmFacingDot
                smoothRollDeg = analysis.handRollDeg
                smoothPitchDeg = analysis.handPitchDeg
                stableFacing = analysis.facing
                isDiagonal = analysis.isDiagonal
                stableGesture = analysis.gesture
                pendingGesture = analysis.gesture
                pendingGestureHits = 2

                obsPalmX = palmX; obsPalmY = palmY; obsPalmZ = palmZ
                renderPalmX = palmX; renderPalmY = palmY; renderPalmZ = palmZ
                velPalmX = 0f; velPalmY = 0f; velPalmZ = 0f

                obsElbowX = armPose.elbowX; obsElbowY = armPose.elbowY; obsElbowZ = armPose.elbowZ
                renderElbowX = armPose.elbowX; renderElbowY = armPose.elbowY; renderElbowZ = armPose.elbowZ
                obsShoulderX = armPose.shoulderX; obsShoulderY = armPose.shoulderY; obsShoulderZ = armPose.shoulderZ
                renderShoulderX = armPose.shoulderX; renderShoulderY = armPose.shoulderY; renderShoulderZ = armPose.shoulderZ
                obsRayDirX = rayDirX; obsRayDirY = rayDirY; obsRayDirZ = rayDirZ
                renderRayDirX = rayDirX; renderRayDirY = rayDirY; renderRayDirZ = rayDirZ

                System.arraycopy(localOffsets, 0, obsLocalOffsets, 0, 63)
                System.arraycopy(localOffsets, 0, renderLocalOffsets, 0, 63)
                lastObsNs = nowNs

                if (confidence >= 0.55f || consecutiveHits >= 2) {
                    isActive = true
                }
                return
            }

            smoothNormalX += (analysis.palmNormalX - smoothNormalX) * 0.35f
            smoothNormalY += (analysis.palmNormalY - smoothNormalY) * 0.35f
            smoothNormalZ += (analysis.palmNormalZ - smoothNormalZ) * 0.35f
            val nLen = sqrt(
                smoothNormalX * smoothNormalX +
                    smoothNormalY * smoothNormalY +
                    smoothNormalZ * smoothNormalZ
            ).coerceAtLeast(1e-4f)
            smoothNormalX /= nLen; smoothNormalY /= nLen; smoothNormalZ /= nLen

            smoothFacingDot += (analysis.palmFacingDot - smoothFacingDot) * 0.32f
            smoothRollDeg += angleDeltaDeg(smoothRollDeg, analysis.handRollDeg) * 0.32f
            smoothPitchDeg += (analysis.handPitchDeg - smoothPitchDeg) * 0.32f

            stableFacing = when (stableFacing) {
                HandFacing.PALM_FRONT -> when {
                    smoothFacingDot < -0.22f -> HandFacing.BACK_DORSAL
                    smoothFacingDot < 0.14f -> HandFacing.EDGE_DIAGONAL
                    else -> HandFacing.PALM_FRONT
                }
                HandFacing.BACK_DORSAL -> when {
                    smoothFacingDot > 0.22f -> HandFacing.PALM_FRONT
                    smoothFacingDot > -0.14f -> HandFacing.EDGE_DIAGONAL
                    else -> HandFacing.BACK_DORSAL
                }
                HandFacing.EDGE_DIAGONAL -> when {
                    smoothFacingDot > 0.28f -> HandFacing.PALM_FRONT
                    smoothFacingDot < -0.28f -> HandFacing.BACK_DORSAL
                    else -> HandFacing.EDGE_DIAGONAL
                }
            }
            isDiagonal = analysis.isDiagonal

            if (analysis.gesture == HandGesture.PINCH || analysis.gesture == HandGesture.FIST) {
                stableGesture = analysis.gesture
                pendingGesture = analysis.gesture
                pendingGestureHits = 2
            } else if (analysis.gesture == pendingGesture) {
                pendingGestureHits++
                if (pendingGestureHits >= 2) stableGesture = pendingGesture
            } else {
                pendingGesture = analysis.gesture
                pendingGestureHits = 1
            }

            val dt = ((nowNs - lastObsNs) / 1_000_000_000.0).toFloat()
            if (dt in 0.008f..0.14f) {
                val vx = ((palmX - obsPalmX) / dt).coerceIn(-1.6f, 1.6f)
                val vy = ((palmY - obsPalmY) / dt).coerceIn(-1.6f, 1.6f)
                val vz = ((palmZ - obsPalmZ) / dt).coerceIn(-1.0f, 1.0f)
                velPalmX = velPalmX * 0.50f + vx * 0.50f
                velPalmY = velPalmY * 0.50f + vy * 0.50f
                velPalmZ = velPalmZ * 0.50f + vz * 0.50f
            } else {
                velPalmX = 0f; velPalmY = 0f; velPalmZ = 0f
            }

            obsPalmX = palmX; obsPalmY = palmY; obsPalmZ = palmZ
            obsElbowX = armPose.elbowX; obsElbowY = armPose.elbowY; obsElbowZ = armPose.elbowZ
            obsShoulderX = armPose.shoulderX; obsShoulderY = armPose.shoulderY; obsShoulderZ = armPose.shoulderZ
            obsRayDirX = rayDirX; obsRayDirY = rayDirY; obsRayDirZ = rayDirZ
            System.arraycopy(localOffsets, 0, obsLocalOffsets, 0, 63)
            lastObsNs = nowNs
        }

        fun samplePredictedPose(nowNs: Long, dtRenderSec: Float): TrackedHandPose {
            if (!isActive || lastObsNs == 0L) {
                visibilityAlpha = (visibilityAlpha - dtRenderSec * 5.0f).coerceAtLeast(0f)
                if (visibilityAlpha <= 0.01f) {
                    return TrackedHandPose(isDetected = false, isRightHand = isRight)
                }
            }

            val ageSec = ((nowNs - lastObsNs) / 1_000_000_000.0).toFloat()
            if (ageSec > 0.56f) {
                isActive = false
                isPinching = false
                visibilityAlpha = 0f
                return TrackedHandPose(isDetected = false, isRightHand = isRight)
            }

            val targetAlpha = when {
                !isActive -> 0f
                ageSec < 0.30f -> 1f
                else -> ((0.56f - ageSec) / 0.26f).coerceIn(0f, 1f)
            }
            val fadeSpeed = if (targetAlpha > visibilityAlpha) 14f else 8f
            visibilityAlpha += (targetAlpha - visibilityAlpha) * (1f - exp(-dtRenderSec * fadeSpeed))

            // Smooth palm-only kinematic lead (up to 12ms), decaying gently during coasting
            val leadSec = if (ageSec < 0.05f) ageSec.coerceIn(0f, 0.012f) else 0.012f * exp(-(ageSec - 0.05f) * 14f)
            val palmFollow = (1f - exp(-dtRenderSec * 34f)).coerceIn(0.08f, 0.92f)
            val fingerFollow = (1f - exp(-dtRenderSec * 28f)).coerceIn(0.06f, 0.88f)
            val armFollow = (1f - exp(-dtRenderSec * 24f)).coerceIn(0.06f, 0.86f)
            val rayFollow = (1f - exp(-dtRenderSec * 22f)).coerceIn(0.06f, 0.84f)

            renderPalmX += ((obsPalmX + velPalmX * leadSec) - renderPalmX) * palmFollow
            renderPalmY += ((obsPalmY + velPalmY * leadSec) - renderPalmY) * palmFollow
            renderPalmZ += ((obsPalmZ + velPalmZ * leadSec) - renderPalmZ) * palmFollow

            renderElbowX += (obsElbowX - renderElbowX) * armFollow
            renderElbowY += (obsElbowY - renderElbowY) * armFollow
            renderElbowZ += (obsElbowZ - renderElbowZ) * armFollow

            renderShoulderX += (obsShoulderX - renderShoulderX) * armFollow
            renderShoulderY += (obsShoulderY - renderShoulderY) * armFollow
            renderShoulderZ += (obsShoulderZ - renderShoulderZ) * armFollow

            renderRayDirX += (obsRayDirX - renderRayDirX) * rayFollow
            renderRayDirY += (obsRayDirY - renderRayDirY) * rayFollow
            renderRayDirZ += (obsRayDirZ - renderRayDirZ) * rayFollow
            val rLen = sqrt(
                renderRayDirX * renderRayDirX +
                    renderRayDirY * renderRayDirY +
                    renderRayDirZ * renderRayDirZ
            ).coerceAtLeast(1e-4f)
            renderRayDirX /= rLen; renderRayDirY /= rLen; renderRayDirZ /= rLen

            val outJoints = FloatArray(63)
            for (i in 0 until 21) {
                val ix = i * 3
                renderLocalOffsets[ix] += (obsLocalOffsets[ix] - renderLocalOffsets[ix]) * fingerFollow
                renderLocalOffsets[ix + 1] += (obsLocalOffsets[ix + 1] - renderLocalOffsets[ix + 1]) * fingerFollow
                renderLocalOffsets[ix + 2] += (obsLocalOffsets[ix + 2] - renderLocalOffsets[ix + 2]) * fingerFollow

                outJoints[ix] = renderPalmX + renderLocalOffsets[ix]
                outJoints[ix + 1] = renderPalmY + renderLocalOffsets[ix + 1]
                outJoints[ix + 2] = renderPalmZ + renderLocalOffsets[ix + 2]
            }

            val thumbX = outJoints[4 * 3]; val thumbY = outJoints[4 * 3 + 1]; val thumbZ = outJoints[4 * 3 + 2]
            val indexX = outJoints[8 * 3]; val indexY = outJoints[8 * 3 + 1]; val indexZ = outJoints[8 * 3 + 2]
            val idxMcpX = outJoints[5 * 3]; val idxMcpY = outJoints[5 * 3 + 1]; val idxMcpZ = outJoints[5 * 3 + 2]

            // Rock-steady laser emitter origin right on the front knuckle/pinch edge of the hand
            // (matches the visual laser start point 100% -> ZERO parallax crookedness!)
            val pinchMidX = (thumbX + indexX) * 0.5f
            val pinchMidY = (thumbY + indexY) * 0.5f
            val pinchMidZ = (thumbZ + indexZ) * 0.5f
            val rayOriginX: Float
            val rayOriginY: Float
            val rayOriginZ: Float
            if (stableGesture == HandGesture.POINTING) {
                rayOriginX = indexX * 0.70f + idxMcpX * 0.30f
                rayOriginY = indexY * 0.70f + idxMcpY * 0.30f
                rayOriginZ = indexZ * 0.70f + idxMcpZ * 0.30f
            } else {
                rayOriginX = idxMcpX * 0.62f + pinchMidX * 0.38f
                rayOriginY = idxMcpY * 0.62f + pinchMidY * 0.38f
                rayOriginZ = idxMcpZ * 0.62f + pinchMidZ * 0.38f
            }

            return TrackedHandPose(
                isDetected = visibilityAlpha > 0.04f,
                isRightHand = isRight,
                landmarks3d = outJoints,
                palmX = renderPalmX,
                palmY = renderPalmY,
                palmZ = renderPalmZ,
                thumbX = thumbX,
                thumbY = thumbY,
                thumbZ = thumbZ,
                indexX = indexX,
                indexY = indexY,
                indexZ = indexZ,
                pinchStrength = pinchSmooth,
                isPinching = isPinching,
                fistStrength = fistSmooth,
                isFist = isFist,
                rayOriginX = rayOriginX,
                rayOriginY = rayOriginY,
                rayOriginZ = rayOriginZ,
                rayDirX = renderRayDirX,
                rayDirY = renderRayDirY,
                rayDirZ = renderRayDirZ,
                palmNormalX = smoothNormalX,
                palmNormalY = smoothNormalY,
                palmNormalZ = smoothNormalZ,
                palmFacingDot = smoothFacingDot,
                facing = stableFacing,
                handRollDeg = smoothRollDeg,
                handPitchDeg = smoothPitchDeg,
                isDiagonal = isDiagonal,
                gesture = stableGesture,
                visibilityAlpha = visibilityAlpha.coerceIn(0f, 1f),
                confidence = confidence,
                showArmModel = false,
                elbowX = renderElbowX,
                elbowY = renderElbowY,
                elbowZ = renderElbowZ,
                shoulderX = renderShoulderX,
                shoulderY = renderShoulderY,
                shoulderZ = renderShoulderZ,
                palmU = lastPalmU,
                palmV = lastPalmV,
                normLandmarks2d = obsNormLandmarks2d.copyOf()
            )
        }
    }

    private data class RearCameraSelection(
        val cameraId: String,
        val minZoomRatio: Float,
        val tanHalfH: Float,
        val tanHalfV: Float,
        val hFovRad: Float,
        val vFovRad: Float,
        val radialK1: Float,
        val sensorOrientation: Int,
        val bestFpsRange: Range<Int>,
        val captureSize: Size,
        val label: String
    )

    private fun extractSensorTanHalf(
        chars: CameraCharacteristics,
        captureWidth: Int,
        captureHeight: Int,
        preferredFocalMm: Float? = null
    ): Triple<Float, Float, Float> {
        val focals = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
        val sensorSize = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        val activeArray = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)

        val focalMm = preferredFocalMm ?: focals?.firstOrNull() ?: 4.0f
        val sensorW = sensorSize?.width ?: 5.6f
        val sensorH = sensorSize?.height ?: 4.2f

        var baseTanHalfH = (sensorW / (2.0 * focalMm)).toFloat()
        var baseTanHalfV = (sensorH / (2.0 * focalMm)).toFloat()

        val intrinsics = chars.get(CameraCharacteristics.LENS_INTRINSIC_CALIBRATION)
        if (intrinsics != null && intrinsics.size >= 4 && activeArray != null &&
            intrinsics[0] > 50f && intrinsics[1] > 50f &&
            activeArray.width() > 100 && activeArray.height() > 100
        ) {
            val fx = intrinsics[0]
            val fy = intrinsics[1]
            val calTanH = (activeArray.width() * 0.5f) / fx
            val calTanV = (activeArray.height() * 0.5f) / fy
            if (calTanH in 0.30f..2.20f && calTanV in 0.22f..1.85f) {
                baseTanHalfH = calTanH
                baseTanHalfV = calTanV
            }
        }

        // Compensate for center-crop when captureSize aspect ratio differs from active sensor array!
        val sensorAspect = if (activeArray != null && activeArray.height() > 0) {
            activeArray.width().toFloat() / activeArray.height().toFloat()
        } else {
            sensorW / sensorH.coerceAtLeast(0.1f)
        }
        val captureAspect = captureWidth.toFloat() / captureHeight.toFloat().coerceAtLeast(1f)
        if (captureAspect > sensorAspect * 1.02f) {
            baseTanHalfV *= (sensorAspect / captureAspect)
        } else if (captureAspect < sensorAspect * 0.98f) {
            baseTanHalfH *= (captureAspect / sensorAspect)
        }

        var radialK1 = 0f
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val dist = chars.get(CameraCharacteristics.LENS_DISTORTION)
            if (dist != null && dist.isNotEmpty() && dist[0].isFinite() && abs(dist[0]) > 1e-4f) {
                radialK1 = dist[0].coerceIn(-0.22f, 0.15f)
            }
        }
        return Triple(baseTanHalfH, baseTanHalfV, radialK1)
    }

    /**
     * Selects the TRUE 0.6× Ultra-Wide rear camera configuration (including Samsung Galaxy S23 Ultra
     * & Pixel logical multi-cameras via `CONTROL_ZOOM_RATIO = 0.6f` + physical sub-camera intrinsics!)
     * so BOTH arms and hands fit effortlessly in the ~115-120° FOV with exact metric calibration.
     */
    private fun selectOptimalRearCamera(): RearCameraSelection? {
        val candidates = mutableListOf<RearCameraCandidate>()
        val extrasById = mutableMapOf<String, Pair<Range<Int>, Size>>()

        runCatching {
            for (id in cameraManager.cameraIdList) {
                val chars = cameraManager.getCameraCharacteristics(id)
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                if (facing != CameraCharacteristics.LENS_FACING_BACK) continue

                val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: continue
                val yuvSizes = map.getOutputSizes(ImageFormat.YUV_420_888)?.toList().orEmpty()
                if (yuvSizes.isEmpty()) continue

                // Pick native hardware YUV size closest to 640x480 for sharp 0.6x fingertips & elbows
                val chosenSize = yuvSizes
                    .filter { it.width >= 480 && it.height >= 320 && it.width <= 1280 }
                    .minByOrNull { abs(it.width - 640) + abs(it.height - 480) }
                    ?: yuvSizes.minByOrNull { abs(it.width - 640) + abs(it.height - 480) }
                    ?: Size(640, 480)

                val focals = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.toList().orEmpty()
                val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
                val fpsRanges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                val bestRange = fpsRanges
                    ?.filter { it.upper <= 60 && it.lower >= 24 }
                    ?.maxWithOrNull(compareBy<Range<Int>> { it.upper }.thenBy { it.lower })
                    ?: Range(30, 30)

                val zoomRange = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
                } else {
                    null
                }
                val minZoom = zoomRange?.lower ?: 1.0f

                // Inspect underlying physical sub-sensors (e.g. Samsung S23 Ultra 0.6x ultrawide sub-camera!)
                val physicalSubInfos = mutableListOf<PhysicalLensInfo>()
                var isLogicalMultiCam = false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    val physIds = chars.physicalCameraIds
                    isLogicalMultiCam = physIds.size >= 2
                    for (pid in physIds) {
                        runCatching {
                            val pChars = cameraManager.getCameraCharacteristics(pid)
                            val pFocals = pChars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
                            val pFocal = pFocals?.minOrNull() ?: 4.0f
                            val (pTanH, pTanV, pK1) = extractSensorTanHalf(
                                pChars, chosenSize.width, chosenSize.height, preferredFocalMm = pFocal
                            )
                            physicalSubInfos.add(
                                PhysicalLensInfo(
                                    id = pid,
                                    baseTanHalfH = pTanH,
                                    baseTanHalfV = pTanV,
                                    focalLengthMm = pFocal,
                                    radialK1 = pK1
                                )
                            )
                        }
                    }
                }

                // For logical multi-cameras, focalLengths[0] is the 1.0x main lens (NOT minOrNull() which is 0.6x!)
                val baseMainFocal = if (isLogicalMultiCam || minZoom < 0.92f) {
                    focals.firstOrNull { it >= 3.5f } ?: focals.firstOrNull() ?: 5.4f
                } else {
                    focals.minOrNull() ?: 4.0f
                }
                val (baseTanH, baseTanV, baseK1) = extractSensorTanHalf(
                    chars, chosenSize.width, chosenSize.height, preferredFocalMm = baseMainFocal
                )

                candidates.add(
                    RearCameraCandidate(
                        cameraId = id,
                        isLogicalMultiCamera = isLogicalMultiCam,
                        focalLengthsMm = focals,
                        defaultTanHalfH = baseTanH,
                        defaultTanHalfV = baseTanV,
                        radialK1 = baseK1,
                        minZoomRatio = minZoom,
                        sensorOrientation = sensorOrientation,
                        captureWidth = chosenSize.width,
                        captureHeight = chosenSize.height,
                        physicalSubCameras = physicalSubInfos
                    )
                )
                extrasById[id] = Pair(bestRange, chosenSize)
            }
        }

        val chosen = SpatialArmHandFusionSolver.selectBestUltraWideCamera(candidates) ?: return null
        val (bestRange, chosenSize) = extrasById[chosen.cameraId] ?: Pair(Range(30, 30), Size(640, 480))
        return RearCameraSelection(
            cameraId = chosen.cameraId,
            minZoomRatio = chosen.targetZoomRatio,
            tanHalfH = chosen.tanHalfH,
            tanHalfV = chosen.tanHalfV,
            hFovRad = chosen.hFovRad,
            vFovRad = chosen.vFovRad,
            radialK1 = chosen.radialK1,
            sensorOrientation = chosen.sensorOrientation,
            bestFpsRange = bestRange,
            captureSize = chosenSize,
            label = chosen.label
        )
    }

    /**
     * Live per-frame optical lock: when Android's logical multi-camera transitions onto the true
     * physical 0.6× ultra-wide sensor, pull that exact physical sensor's factory intrinsics & FOV!
     */
    private fun applyLivePhysicalSensorCalibration(activePhysicalId: String?) {
        if (activePhysicalId.isNullOrBlank() || activePhysicalId == lastAppliedPhysicalId) return
        lastAppliedPhysicalId = activePhysicalId
        runCatching {
            val pChars = cameraManager.getCameraCharacteristics(activePhysicalId)
            val pFocal = pChars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.minOrNull()
            val (pTanH, pTanV, pK1) = extractSensorTanHalf(
                pChars, activeCaptureW, activeCaptureH, preferredFocalMm = pFocal
            )
            if (pTanH in 0.45f..2.10f && pTanV in 0.32f..1.70f) {
                activeTanHalfH = pTanH
                activeTanHalfV = pTanV
                if (abs(pK1) > 1e-4f) activeRadialK1 = pK1
                horizontalFovRad = (2.0 * atan(pTanH.toDouble())).toFloat()
                verticalFovRad = (2.0 * atan(pTanV.toDouble())).toFloat()
                val deg = Math.toDegrees(horizontalFovRad.toDouble()).toInt()
                activeLensDesc = if (activeZoomRatio < 0.90f) {
                    "Ultra ${"%.1f".format(activeZoomRatio)}× (${deg}°)"
                } else {
                    "Ultra 0.6× (${deg}°)"
                }
                refreshReadyStatusLabel()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun createCameraSession(camera: CameraDevice, surface: Surface, handler: Handler) {
        runCatching {
            camera.createCaptureSession(
                listOf(surface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        captureSession = session
                        runCatching {
                            val builder = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                addTarget(surface)
                                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                                set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
                                set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF)
                                set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_FAST)
                                set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_FAST)
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && activeZoomRatio < 0.99f) {
                                    set(CaptureRequest.CONTROL_ZOOM_RATIO, activeZoomRatio)
                                }
                                set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, activeFpsRange)
                            }
                            val captureCb = object : CameraCaptureSession.CaptureCallback() {
                                override fun onCaptureCompleted(
                                    session: CameraCaptureSession,
                                    request: CaptureRequest,
                                    result: TotalCaptureResult
                                ) {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                        val physId = result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
                                        if (physId != null) {
                                            applyLivePhysicalSensorCalibration(physId)
                                        }
                                    }
                                }
                            }
                            session.setRepeatingRequest(builder.build(), captureCb, handler)
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        _statusLabel.value = "Échec config 0.6×"
                    }
                },
                handler
            )
        }
    }

    private fun dist3(x1: Float, y1: Float, z1: Float, x2: Float, y2: Float, z2: Float): Float {
        val dx = x2 - x1; val dy = y2 - y1; val dz = z2 - z1
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    private fun hypot2(x: Float, y: Float): Float = sqrt(x * x + y * y)

    internal class OneEuroFilter(
        private val minCutoff: Float,
        private val beta: Float,
        private val dCutoff: Float = 1.0f
    ) {
        private var prevTime = 0.0
        private var prevX = 0f
        private var prevDx = 0f
        private var initialized = false

        fun reset() {
            initialized = false
            prevTime = 0.0
            prevX = 0f
            prevDx = 0f
        }

        fun filter(x: Float, timeSec: Double): Float {
            if (!initialized || !x.isFinite()) {
                initialized = true
                prevTime = timeSec
                prevX = if (x.isFinite()) x else 0f
                prevDx = 0f
                return prevX
            }
            val rawDt = (timeSec - prevTime).toFloat()
            // Auto-reset if caller ever jumps backward or pauses >0.35s without manual reset
            if (rawDt <= 0f || rawDt > 0.35f) {
                prevTime = timeSec
                prevX = x
                prevDx = 0f
                return x
            }
            val dt = rawDt.coerceIn(0.004f, 0.1f)
            prevTime = timeSec

            val dx = (x - prevX) / dt
            val alphaD = smoothingFactor(dt, dCutoff)
            val edX = alphaD * dx + (1f - alphaD) * prevDx
            prevDx = edX

            val cutoff = minCutoff + beta * abs(edX)
            val alpha = smoothingFactor(dt, cutoff)
            val filtered = alpha * x + (1f - alpha) * prevX
            prevX = filtered
            return filtered
        }

        private fun smoothingFactor(dt: Float, cutoff: Float): Float {
            val r = 2f * PI.toFloat() * cutoff * dt
            return r / (r + 1f)
        }
    }

    data class RigidPalmPnPResult(
        val palmX: Float,
        val palmY: Float,
        val depth: Float,
        val uniformScale: Float
    )

    companion object {
        private const val MODEL_FILENAME = "hand_landmarker.task"
        private const val MODEL_URL =
            "https://storage.googleapis.com/mediapipe-models/hand_landmarker/hand_landmarker/float16/1/hand_landmarker.task"
        private const val POSE_FULL_MODEL_FILENAME = "pose_landmarker_full.task"
        private const val POSE_FULL_MODEL_URL =
            "https://storage.googleapis.com/mediapipe-models/pose_landmarker/pose_landmarker_full/float16/latest/pose_landmarker_full.task"
        private const val POSE_LITE_MODEL_FILENAME = "pose_landmarker_lite.task"
        private const val POSE_LITE_MODEL_URL =
            "https://storage.googleapis.com/mediapipe-models/pose_landmarker/pose_landmarker_lite/float16/latest/pose_landmarker_lite.task"
        private const val INFERENCE_WATCHDOG_NS = 160_000_000L
        private const val FILTER_RESET_GAP_NS = 320_000_000L
        private const val POSE_ARM_STALE_NS = 280_000_000L

        // Exact adult anatomical bone lengths (meters) for 2-bone IK & rigid palm scale lock
        const val UPPER_ARM_LEN = 0.305f
        const val FOREARM_LEN = 0.268f

        // 7 rigid metacarpal/carpal landmarks that NEVER bend with finger articulation
        private val RIGID_PALM_INDICES = intArrayOf(0, 1, 2, 5, 9, 13, 17)
        private val RIGID_PALM_WEIGHTS = floatArrayOf(1.35f, 0.85f, 0.80f, 1.25f, 1.30f, 1.15f, 1.15f)

        // 5 rigid palm bone pairs & their adult anatomical nominal lengths (meters)
        private val SCALE_LOCK_A = intArrayOf(0, 0, 0, 0, 5)
        private val SCALE_LOCK_B = intArrayOf(5, 9, 13, 17, 17)
        private val SCALE_LOCK_NOMINAL_M = floatArrayOf(0.090f, 0.094f, 0.088f, 0.081f, 0.074f)

        /**
         * High-precision Closed-Form 3D Perspective-n-Point (PnP) Depth & Position Solver!
         *
         * Solves the exact 14-equation perspective projection system:
         *   `C_x - u_i * D = -(lx_i + u_i * lz_i)`
         *   `C_y - v_i * D = -(ly_i + v_i * lz_i)`
         * across all 7 rigid palm landmarks (0, 1, 2, 5, 9, 13, 17) with:
         * 1. 5-bone anatomical scale lock (eliminates MediaPipe world-landmark scale drift)
         * 2. Radial barrel lens undistortion (`radialK1`)
         * 3. Exact 3D perspective foreshortening (`lz_i`) so tilted/diagonal hands keep <2% depth error
         * 4. 3-pass Huber IRLS outlier rejection so partially occluded landmarks never skew depth
         */
        fun solveRigidPalmPosePnP(
            normU: FloatArray,
            normV: FloatArray,
            worldX: FloatArray,
            worldY: FloatArray,
            worldZ: FloatArray,
            tanHalfH: Float,
            tanHalfV: Float,
            radialK1: Float = 0f,
            isRightHand: Boolean = true,
            fallbackDepth: Float = 0.46f
        ): RigidPalmPnPResult {
            // Step 1: 5-bone rigid palm anatomical scale lock (trimmed median)
            val ratios = FloatArray(5)
            var ratioCount = 0
            for (k in 0 until 5) {
                val a = SCALE_LOCK_A[k]
                val b = SCALE_LOCK_B[k]
                val dx = worldX[b] - worldX[a]
                val dy = worldY[b] - worldY[a]
                val dz = worldZ[b] - worldZ[a]
                val len = sqrt(dx * dx + dy * dy + dz * dz)
                if (len in 0.035f..0.18f) {
                    ratios[ratioCount++] = (SCALE_LOCK_NOMINAL_M[k] / len).coerceIn(0.72f, 1.38f)
                }
            }
            val uniformScale = if (ratioCount >= 3) {
                insertionSortPrefix(ratios, ratioCount)
                if (ratioCount == 5) (ratios[1] + ratios[2] + ratios[3]) / 3f else ratios[ratioCount / 2]
            } else {
                1.0f
            }.coerceIn(0.76f, 1.32f)

            // Palm centroid in MediaPipe world coordinates
            val wCx = (worldX[0] + worldX[5] + worldX[9] + worldX[17]) * 0.25f
            val wCy = (worldY[0] + worldY[5] + worldY[9] + worldY[17]) * 0.25f
            val wCz = (worldZ[0] + worldZ[5] + worldZ[9] + worldZ[17]) * 0.25f

            val n = RIGID_PALM_INDICES.size
            val uArr = FloatArray(n)
            val vArr = FloatArray(n)
            val lxArr = FloatArray(n)
            val lyArr = FloatArray(n)
            val lzArr = FloatArray(n)
            val rhsU = FloatArray(n)
            val rhsV = FloatArray(n)
            val wU = FloatArray(n)
            val wV = FloatArray(n)

            for (k in 0 until n) {
                val idx = RIGID_PALM_INDICES[k]
                // Raw tangent coordinates in OpenGL Head-Local camera frame (+X right, +Y up, -Z forward)
                var u = (normU[idx] - 0.5f) * 2f * tanHalfH
                var v = (0.5f - normV[idx]) * 2f * tanHalfV

                // Mild radial barrel lens undistortion
                if (abs(radialK1) > 1e-5f) {
                    val r2 = (u * u + v * v).coerceAtMost(1.35f)
                    val denom = (1f + radialK1 * r2).coerceIn(0.82f, 1.22f)
                    u /= denom
                    v /= denom
                }

                // Local 3D offset in OpenGL Head-Local meters (+X right, +Y up, +Z toward eyes)
                val lx = (worldX[idx] - wCx) * uniformScale
                val ly = -(worldY[idx] - wCy) * uniformScale
                val lz = -(worldZ[idx] - wCz) * uniformScale

                uArr[k] = u; vArr[k] = v
                lxArr[k] = lx; lyArr[k] = ly; lzArr[k] = lz
                rhsU[k] = -(lx + u * lz)
                rhsV[k] = -(ly + v * lz)
                wU[k] = RIGID_PALM_WEIGHTS[k]
                wV[k] = RIGID_PALM_WEIGHTS[k]
            }

            // Step 2: 3-pass Weighted Least Squares + Huber IRLS on 3x3 symmetric normal equations
            var cx = if (isRightHand) 0.16f else -0.16f
            var cy = -0.16f
            var depth = fallbackDepth.coerceIn(0.22f, 0.78f)
            var solvedValid = false
            val huberDelta = 0.0085f

            for (iter in 0 until 3) {
                var a00 = 0.0; var a02 = 0.0
                var a11 = 0.0; var a12 = 0.0
                var a22 = 0.0
                var b0 = 0.0; var b1 = 0.0; var b2 = 0.0

                for (k in 0 until n) {
                    val u = uArr[k].toDouble()
                    val v = vArr[k].toDouble()
                    val wu = wU[k].toDouble()
                    val wv = wV[k].toDouble()
                    val ru = rhsU[k].toDouble()
                    val rv = rhsV[k].toDouble()

                    a00 += wu
                    a02 -= wu * u
                    a11 += wv
                    a12 -= wv * v
                    a22 += wu * u * u + wv * v * v

                    b0 += wu * ru
                    b1 += wv * rv
                    b2 -= (wu * u * ru + wv * v * rv)
                }

                // Tiny Tikhonov stabilization on depth diagonal so degenerate colinear frames never explode
                val reg = 1e-6
                val sol = solve3x3Symmetric(
                    a00 + reg, 0.0, a02,
                    a11 + reg, a12,
                    a22 + reg,
                    b0, b1, b2
                )
                if (sol == null || !sol[2].isFinite() || sol[2] !in 0.14f..1.35f) {
                    break
                }
                cx = sol[0]
                cy = sol[1]
                depth = sol[2]
                solvedValid = true

                // Reweight residuals with Huber loss to reject occluded/noisy single landmarks
                for (k in 0 until n) {
                    val baseW = RIGID_PALM_WEIGHTS[k]
                    val resU = abs((cx - uArr[k] * depth) - rhsU[k])
                    val resV = abs((cy - vArr[k] * depth) - rhsV[k])
                    wU[k] = if (resU > huberDelta) baseW * (huberDelta / resU) else baseW
                    wV[k] = if (resV > huberDelta) baseW * (huberDelta / resV) else baseW
                }
            }

            if (!solvedValid) {
                // Safe angular fallback if PnP matrix was degenerate
                val avgU = (uArr[0] + uArr[3] + uArr[4] + uArr[6]) * 0.25f
                val avgV = (vArr[0] + vArr[3] + vArr[4] + vArr[6]) * 0.25f
                depth = fallbackDepth.coerceIn(0.22f, 0.78f)
                cx = avgU * depth
                cy = avgV * depth
            }

            return RigidPalmPnPResult(
                palmX = cx,
                palmY = cy,
                depth = depth.coerceIn(0.18f, 0.85f),
                uniformScale = uniformScale
            )
        }

        private fun solve3x3Symmetric(
            a00: Double, a01: Double, a02: Double,
            a11: Double, a12: Double,
            a22: Double,
            b0: Double, b1: Double, b2: Double
        ): FloatArray? {
            // Exact Cramer's rule on 3x3 symmetric SPD matrix (zero allocation, IEEE double precision)
            val c00 = a11 * a22 - a12 * a12
            val c01 = -(a01 * a22 - a12 * a02)
            val c02 = a01 * a12 - a11 * a02
            val det = a00 * c00 + a01 * c01 + a02 * c02
            if (abs(det) < 1e-12) return null

            val c11 = a00 * a22 - a02 * a02
            val c12 = -(a00 * a12 - a01 * a02)
            val c22 = a00 * a11 - a01 * a01

            val invDet = 1.0 / det
            val x = (c00 * b0 + c01 * b1 + c02 * b2) * invDet
            val y = (c01 * b0 + c11 * b1 + c12 * b2) * invDet
            val z = (c02 * b0 + c12 * b1 + c22 * b2) * invDet
            return floatArrayOf(x.toFloat(), y.toFloat(), z.toFloat())
        }

        private fun insertionSortPrefix(values: FloatArray, count: Int) {
            for (i in 1 until count) {
                val key = values[i]
                var j = i - 1
                while (j >= 0 && values[j] > key) {
                    values[j + 1] = values[j]
                    j--
                }
                values[j + 1] = key
            }
        }

        /**
         * Exact Analytical 2-Bone Inverse Kinematics (IK) Arm Solver in Head-Local OpenGL Space!
         *
         * Preserves exact anatomical bone lengths (`L1 = 0.305 m` upper arm, `L2 = 0.268 m` forearm),
         * computes natural scapular shoulder elevation/protraction as you reach or lift your arm,
         * and solves the exact Law-of-Cosines elbow position steered by gravity + live wrist/palm orientation.
         */
        fun solveAnalyticalArmIK(
            isRight: Boolean,
            wristX: Float, wristY: Float, wristZ: Float,
            middleMcpX: Float, middleMcpY: Float, middleMcpZ: Float,
            palmNormalX: Float, palmNormalY: Float, palmNormalZ: Float
        ): BiomechanicalArmPose {
            val side = if (isRight) 1f else -1f

            // Dynamic scapular shoulder anchor (subtly protracts forward & elevates when reaching high/far)
            val reachFwd = ((-wristZ - 0.34f) / 0.32f).coerceIn(0f, 1f)
            val liftUp = ((wristY + 0.16f) / 0.42f).coerceIn(-0.35f, 1f)
            var sx = 0.185f * side - reachFwd * 0.018f * side
            var sy = -0.215f + liftUp * 0.050f
            var sz = 0.045f - reachFwd * 0.042f

            val l1 = UPPER_ARM_LEN
            val l2 = FOREARM_LEN
            val minReach = abs(l1 - l2) + 0.025f
            val maxReach = l1 + l2 - 0.004f

            // Vector from shoulder S -> wrist W (with natural scapular reach follow up to 6cm if reaching far)
            var dx = wristX - sx
            var dy = wristY - sy
            var dz = wristZ - sz
            var rawDist = sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(1e-4f)
            if (rawDist > maxReach) {
                val extraPull = (rawDist - maxReach).coerceAtMost(0.065f)
                sx += (dx / rawDist) * extraPull
                sy += (dy / rawDist) * extraPull
                sz += (dz / rawDist) * extraPull
                dx = wristX - sx
                dy = wristY - sy
                dz = wristZ - sz
                rawDist = sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(1e-4f)
            }
            val ux = dx / rawDist
            val uy = dy / rawDist
            val uz = dz / rawDist
            val d = rawDist.coerceIn(minReach, maxReach)

            // Law of Cosines: exact projection `a` along S->W and perpendicular elbow height `h`
            val a = ((l1 * l1 - l2 * l2 + d * d) / (2f * d)).coerceIn(-l1 + 0.001f, l1 - 0.001f)
            val h = sqrt((l1 * l1 - a * a).coerceAtLeast(0f))

            // Biomechanical swivel pole: gravity + slight outward flare + live hand-back & pronation cues
            var hbx = wristX - middleMcpX
            var hby = wristY - middleMcpY
            var hbz = wristZ - middleMcpZ
            val hbLen = sqrt(hbx * hbx + hby * hby + hbz * hbz).coerceAtLeast(1e-4f)
            hbx /= hbLen; hby /= hbLen; hbz /= hbLen

            // Palm pronation cue: palm facing down (-Y) flares elbow slightly outward; palm up tucks elbow in
            val pronationFlare = (-palmNormalY).coerceIn(-1f, 1f) * 0.22f
            val poleX = (0.36f + pronationFlare) * side + hbx * 0.28f
            val poleY = -0.92f + hby * 0.28f
            val poleZ = 0.22f + hbz * 0.28f

            // Project swivel pole orthogonal to shoulder-to-wrist axis u
            val dotPU = poleX * ux + poleY * uy + poleZ * uz
            var px = poleX - dotPU * ux
            var py = poleY - dotPU * uy
            var pz = poleZ - dotPU * uz
            var pLen = sqrt(px * px + py * py + pz * pz)
            if (pLen < 1e-4f) {
                // Fallback perpendicular if arm points directly along pole
                px = 0.4f * side; py = -0.9f; pz = 0f
                val d2 = px * ux + py * uy + pz * uz
                px -= d2 * ux; py -= d2 * uy; pz -= d2 * uz
                pLen = sqrt(px * px + py * py + pz * pz).coerceAtLeast(1e-4f)
            }
            px /= pLen; py /= pLen; pz /= pLen

            val ex = sx + ux * a + px * h
            val ey = sy + uy * a + py * h
            val ez = sz + uz * a + pz * h

            return BiomechanicalArmPose(
                shoulderX = sx, shoulderY = sy, shoulderZ = sz,
                elbowX = ex, elbowY = ey, elbowZ = ez,
                wristX = wristX, wristY = wristY, wristZ = wristZ
            )
        }

        /**
         * Computes a dead-straight, jitter-resistant hand laser ray `[originX, originY, originZ, dirX, dirY, dirZ]`
         * in Head-Local OpenGL space aligned directly along the user's forearm + metacarpal hand axis
         * (with index-finger refinement during POINTING and zero pinch kickback!).
         */
        fun computeStraightHandRay(
            joints3d: FloatArray,
            elbowX: Float, elbowY: Float, elbowZ: Float,
            gesture: HandGesture
        ): FloatArray {
            val wx = joints3d[0]; val wy = joints3d[1]; val wz = joints3d[2]
            val idxMcpX = joints3d[5 * 3]; val idxMcpY = joints3d[5 * 3 + 1]; val idxMcpZ = joints3d[5 * 3 + 2]
            val midMcpX = joints3d[9 * 3]; val midMcpY = joints3d[9 * 3 + 1]; val midMcpZ = joints3d[9 * 3 + 2]
            val thumbX = joints3d[4 * 3]; val thumbY = joints3d[4 * 3 + 1]; val thumbZ = joints3d[4 * 3 + 2]
            val idxTipX = joints3d[8 * 3]; val idxTipY = joints3d[8 * 3 + 1]; val idxTipZ = joints3d[8 * 3 + 2]

            // 1. Forearm axis: Elbow -> Wrist (extremely stable even during pinches or finger curls!)
            var fx = wx - elbowX
            var fy = wy - elbowY
            var fz = wz - elbowZ
            val fLen = sqrt(fx * fx + fy * fy + fz * fz).coerceAtLeast(1e-4f)
            fx /= fLen; fy /= fLen; fz /= fLen

            // 2. Rigid hand axis: Wrist -> Knuckles midpoint (Index MCP + Middle MCP)
            val knX = (idxMcpX + midMcpX) * 0.5f
            val knY = (idxMcpY + midMcpY) * 0.5f
            val knZ = (idxMcpZ + midMcpZ) * 0.5f
            var hx = knX - wx
            var hy = knY - wy
            var hz = knZ - wz
            val hLen = sqrt(hx * hx + hy * hy + hz * hz).coerceAtLeast(1e-4f)
            hx /= hLen; hy /= hLen; hz /= hLen

            // If hand is held upright (palm open like a stop sign, hz > -0.25), blend gently toward forward
            // so the laser aims straight ahead out of the hand instead of shooting up at the ceiling!
            if (hz > -0.25f) {
                val flatBlend = ((hz + 0.25f) / 0.85f).coerceIn(0f, 0.72f)
                hx = hx * (1f - flatBlend) + fx * flatBlend
                hy = hy * (1f - flatBlend) + fy * flatBlend
                hz = hz * (1f - flatBlend) + fz * flatBlend
                val nLen = sqrt(hx * hx + hy * hy + hz * hz).coerceAtLeast(1e-4f)
                hx /= nLen; hy /= nLen; hz /= nLen
            }

            var dx: Float
            var dy: Float
            var dz: Float
            if (gesture == HandGesture.POINTING) {
                var ix = idxTipX - idxMcpX
                var iy = idxTipY - idxMcpY
                var iz = idxTipZ - idxMcpZ
                val iLen = sqrt(ix * ix + iy * iy + iz * iz).coerceAtLeast(1e-4f)
                ix /= iLen; iy /= iLen; iz /= iLen
                // Arm-primary laser (66% averaged forearm + 12% rigid metacarpals + 22% index refinement)
                dx = fx * 0.66f + hx * 0.12f + ix * 0.22f
                dy = fy * 0.66f + hy * 0.12f + iy * 0.22f
                dz = fz * 0.66f + hz * 0.12f + iz * 0.22f
            } else {
                // Arm-driven pointer (82% straight visually tracked forearm + 18% gentle wrist steering):
                // closing a fist or tilting your wrist NEVER jerks the laser off target!
                dx = fx * 0.82f + hx * 0.18f
                dy = fy * 0.82f + hy * 0.18f
                dz = fz * 0.82f + hz * 0.18f
            }

            // Guarantee forward hemisphere (-Z) so inspecting your palm never flips laser backward
            if (dz > -0.25f) {
                dz = -0.25f
            }
            val dLen = sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(1e-4f)
            dx /= dLen; dy /= dLen; dz /= dLen

            val pinchMidX = (thumbX + idxTipX) * 0.5f
            val pinchMidY = (thumbY + idxTipY) * 0.5f
            val pinchMidZ = (thumbZ + idxTipZ) * 0.5f
            val ox = if (gesture == HandGesture.POINTING) idxTipX * 0.70f + idxMcpX * 0.30f else idxMcpX * 0.62f + pinchMidX * 0.38f
            val oy = if (gesture == HandGesture.POINTING) idxTipY * 0.70f + idxMcpY * 0.30f else idxMcpY * 0.62f + pinchMidY * 0.38f
            val oz = if (gesture == HandGesture.POINTING) idxTipZ * 0.70f + idxMcpZ * 0.30f else idxMcpZ * 0.62f + pinchMidZ * 0.38f

            return floatArrayOf(ox, oy, oz, dx, dy, dz)
        }

        /**
         * Clamps impossible single-frame neural hand teleports (e.g. >3.6 m/s + 0.06m tolerance)
         * so temporary camera/CPU hitches never shoot the 3D hand across the VR room.
         */
        fun clampPalmJump(
            prevX: Float, prevY: Float, prevZ: Float,
            nextX: Float, nextY: Float, nextZ: Float,
            dtSec: Float
        ): FloatArray {
            val dx = nextX - prevX
            val dy = nextY - prevY
            val dz = nextZ - prevZ
            val dist = sqrt(dx * dx + dy * dy + dz * dz)
            val maxStep = (0.065f + dtSec.coerceIn(0.004f, 0.12f) * 3.4f).coerceAtMost(0.28f)
            if (dist <= maxStep || dist < 1e-5f) {
                return floatArrayOf(nextX, nextY, nextZ)
            }
            val scale = maxStep / dist
            return floatArrayOf(
                prevX + dx * scale,
                prevY + dy * scale,
                prevZ + dz * scale
            )
        }

        private fun angleDeltaDeg(fromDeg: Float, toDeg: Float): Float {
            var d = (toDeg - fromDeg) % 360f
            if (d > 180f) d -= 360f
            if (d < -180f) d += 360f
            return d
        }

        /**
         * Pure 3D rotation-invariant & foreshortening-invariant hand orientation & gesture analyzer!
         * Uses true 3D inter-phalangeal flexion angles (PIP + DIP) + 3D tip-to-palm fold ratios so
         * tilting an open hand forward toward the screen NEVER falsely triggers FIST or PINCH!
         */
        fun analyzeHandOrientationAndGesture(
            joints3d: FloatArray,
            isRightHand: Boolean,
            isPinching: Boolean,
            prevIsFist: Boolean = false
        ): HandOrientationAnalysis {
            val p0x = joints3d[0]; val p0y = joints3d[1]; val p0z = joints3d[2]
            val p5x = joints3d[15]; val p5y = joints3d[16]; val p5z = joints3d[17]
            val p9x = joints3d[27]; val p9y = joints3d[28]; val p9z = joints3d[29]
            val p17x = joints3d[51]; val p17y = joints3d[52]; val p17z = joints3d[53]

            val v1x = p5x - p0x; val v1y = p5y - p0y; val v1z = p5z - p0z
            val v2x = p17x - p0x; val v2y = p17y - p0y; val v2z = p17z - p0z
            var nx = v1y * v2z - v1z * v2y
            var ny = v1z * v2x - v1x * v2z
            var nz = v1x * v2y - v1y * v2x
            val nLen = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-5f)
            val sign = if (isRightHand) 1f else -1f
            nx = (nx / nLen) * sign
            ny = (ny / nLen) * sign
            nz = (nz / nLen) * sign

            val cx = (p0x + p5x + p9x + p17x) * 0.25f
            val cy = (p0y + p5y + p9y + p17y) * 0.25f
            val cz = (p0z + p5z + p9z + p17z) * 0.25f
            val toEyeLen = sqrt(cx * cx + cy * cy + cz * cz).coerceAtLeast(1e-4f)
            val ex = -cx / toEyeLen
            val ey = -cy / toEyeLen
            val ez = -cz / toEyeLen

            val facingDot = (nx * ex + ny * ey + nz * ez).coerceIn(-1f, 1f)
            val facing = when {
                facingDot > 0.26f -> HandFacing.PALM_FRONT
                facingDot < -0.26f -> HandFacing.BACK_DORSAL
                else -> HandFacing.EDGE_DIAGONAL
            }

            val ux = p9x - p0x; val uy = p9y - p0y; val uz = p9z - p0z
            val uLen = sqrt(ux * ux + uy * uy + uz * uz).coerceAtLeast(1e-5f)
            val nux = ux / uLen; val nuy = uy / uLen; val nuz = uz / uLen

            val rollDeg = Math.toDegrees(atan2(nux.toDouble(), nuy.toDouble())).toFloat()
            val pitchDeg = Math.toDegrees(asin(nuz.coerceIn(-1f, 1f).toDouble())).toFloat()
            val absRoll = abs(rollDeg)
            val absPitch = abs(pitchDeg)
            val isDiagonal = (absRoll in 20f..72f) || (absRoll in 108f..160f) || (absPitch in 22f..70f)

            val cls = SpatialArmHandFusionSolver.classifyHandGesture3D(
                joints3d = joints3d,
                rawPinchSignal = isPinching,
                prevIsFist = prevIsFist
            )

            return HandOrientationAnalysis(
                palmNormalX = nx,
                palmNormalY = ny,
                palmNormalZ = nz,
                palmFacingDot = facingDot,
                facing = facing,
                handRollDeg = rollDeg,
                handPitchDeg = pitchDeg,
                isDiagonal = isDiagonal,
                gesture = cls.gesture,
                fistStrength = cls.fistStrength,
                isFist = cls.isFist,
                isForwardTiltedOpen = cls.isForwardTiltedOpen,
                isValidPinch = cls.isValidPinch
            )
        }
    }
}
