package com.example.vr

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.BatteryManager
import com.example.data.CozySoundMode
import com.example.data.LocalVrApp
import com.example.data.VrLightingPreset
import com.example.data.VrSettings
import com.example.data.WorkspaceFoldState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

enum class SpatialWidgetId(
    val title: String,
    val widthMeters: Float,
    val heightMeters: Float,
    val texWidth: Int,
    val texHeight: Int,
    val homeYawDeg: Float,
    val homeY: Float,
    val homeDist: Float,
    val staggerIndex: Int,
    val staysVisibleWhenFolded: Boolean = false
) {
    APP_DOCK(
        title = "Dock Applis VR",
        widthMeters = 1.48f, heightMeters = 0.28f,
        texWidth = 960, texHeight = 180,
        homeYawDeg = 0f, homeY = -0.50f, homeDist = 1.72f,
        staggerIndex = 0,
        staysVisibleWhenFolded = true
    ),
    CLOCK_DATE(
        title = "Horloge & Date",
        widthMeters = 0.72f, heightMeters = 0.28f,
        texWidth = 512, texHeight = 200,
        homeYawDeg = 0f, homeY = 0.96f, homeDist = 2.02f,
        staggerIndex = 1
    ),
    MEDIA_AMBIANCE(
        title = "Ambiance & Audio",
        widthMeters = 0.78f, heightMeters = 0.34f,
        texWidth = 512, texHeight = 224,
        homeYawDeg = 27f, homeY = 0.92f, homeDist = 2.06f,
        staggerIndex = 2
    ),
    SYSTEM_PERF(
        title = "Système 120 Hz",
        widthMeters = 0.78f, heightMeters = 0.34f,
        texWidth = 512, texHeight = 224,
        homeYawDeg = -27f, homeY = 0.92f, homeDist = 2.06f,
        staggerIndex = 3
    ),
    LIGHTING_MOOD(
        title = "Studio Lumière",
        widthMeters = 0.78f, heightMeters = 0.34f,
        texWidth = 512, texHeight = 224,
        homeYawDeg = 32f, homeY = -0.44f, homeDist = 1.85f,
        staggerIndex = 4
    ),
    QUICK_TIMER(
        title = "Chrono & Pièce",
        widthMeters = 0.74f, heightMeters = 0.34f,
        texWidth = 512, texHeight = 224,
        homeYawDeg = -32f, homeY = -0.44f, homeDist = 1.85f,
        staggerIndex = 5
    )
}

class SpatialWidgetInstance(val id: SpatialWidgetId) {
    val yawSpring = SpringScalar(0f)
    val ySpring = SpringScalar(-0.35f)
    val distSpring = SpringScalar(1.55f)
    val scaleSpring = SpringScalar(0.05f)
    val bankPitchSpring = SpringScalar(0f)
    val bankRollSpring = SpringScalar(0f)

    var targetYawDeg: Float = id.homeYawDeg
    var targetY: Float = id.homeY
    var targetDist: Float = id.homeDist
    var isCustomPositioned: Boolean = false

    var hoverAmount: Float = 0f
    var grabAmount: Float = 0f
    var unfoldAlpha: Float = 1f

    val bitmap: Bitmap = Bitmap.createBitmap(id.texWidth, id.texHeight, Bitmap.Config.ARGB_8888)
    val canvas: Canvas = Canvas(bitmap)
    @Volatile
    var textureVersion: Long = 1L
    var uploadedTextureVersion: Long = -1L
    var glTexId: Int = 0
    var hasGlTexture: Boolean = false
}

data class WidgetRayHit(
    val widgetIndex: Int = -1,
    val worldHitX: Float = 0f,
    val worldHitY: Float = 0f,
    val worldHitZ: Float = -2f,
    val isOnBorder: Boolean = false,
    val contentU: Float = -1f,
    val contentV: Float = -1f,
    val rayDistance: Float = 99f
)

/**
 * Interactive 6-Widget Floating 3D Spatial Desktop Engine with:
 * - Choreographed staggered spring Unfold ("Dépli") / Compact / Fold animations
 * - Individual 3D grab, push/pull depth, release inertia, and dynamic velocity banking tilt
 * - Live clickable controls inside VR (App Dock, Lighting Studio, Audio Ambiance, Live Clock,
 *   120Hz Battery/FPS sparkline, and Stopwatch + Room Reset!)
 */
class SpatialWidgetsEngine(private val context: Context) {

    val widgets: List<SpatialWidgetInstance> = SpatialWidgetId.entries.map { SpatialWidgetInstance(it) }

    @Volatile
    var foldState: WorkspaceFoldState = WorkspaceFoldState.UNFOLDED
        private set
    private var foldToggleTimeSec: Float = 0f
    private var elapsedSec: Float = 0f

    @Volatile
    var grabbedWidgetIndex: Int = -1
        private set
    @Volatile
    var activeGrabHandIsRight: Boolean = true
        private set
    @Volatile
    var latestHit: WidgetRayHit = WidgetRayHit()
        private set
    @Volatile
    var activeHudLabel: String = ""
        private set

    // Interactive callbacks wired to ViewModel / VR controls
    @Volatile var onSelectLocalApp: ((LocalVrApp) -> Unit)? = null
    @Volatile var onCycleFoldState: ((WorkspaceFoldState) -> Unit)? = null
    @Volatile var onSelectLightingPreset: ((VrLightingPreset) -> Unit)? = null
    @Volatile var onToggleRain: (() -> Unit)? = null
    @Volatile var onCycleCozySound: (() -> Unit)? = null
    @Volatile var onResetObjects: (() -> Unit)? = null

    // Live Stopwatch state (Widget #6)
    var stopwatchRunning: Boolean = false
        private set
    var stopwatchSec: Float = 0f
        private set

    // Live telemetry cache for System Perf widget
    private val fpsHistory = FloatArray(22) { 120f }
    private var fpsHistoryIdx = 0
    private var liveFps = 120f
    private var batteryPct = 100
    private var isCharging = false
    private var lastBatteryPollSec = -10f
    private var lastWidgetRedrawSec = -1f

    // Grab anchor state
    private var grabStartHandYawDeg = 0f
    private var grabStartHandPitchDeg = 0f
    private var grabStartHandDepth = 0.45f
    private var grabStartWidgetYaw = 0f
    private var grabStartWidgetY = 0f
    private var grabStartWidgetDist = 1.85f
    private var lastGrabHoldNs = 0L
    private var wasPinchingPrev = false

    // Shared Canvas drawing tools (zero per-frame allocations)
    private val lock = Any()
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textAlign = Paint.Align.CENTER }
    private val leftTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textAlign = Paint.Align.LEFT }
    private val rightTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textAlign = Paint.Align.RIGHT }
    private val rect = RectF()
    private val sparkPath = Path()
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.FRANCE)
    private val dateFmt = SimpleDateFormat("EEE dd MMM", Locale.FRANCE)
    private val dateScratch = Date()

    init {
        triggerUnfoldEntrance()
    }

    fun triggerUnfoldEntrance() {
        foldState = WorkspaceFoldState.UNFOLDED
        foldToggleTimeSec = elapsedSec
        for (w in widgets) {
            w.yawSpring.snapTo(0f)
            w.ySpring.snapTo(-0.42f)
            w.distSpring.snapTo(1.45f)
            w.scaleSpring.snapTo(0.06f)
            w.bankPitchSpring.snapTo(22f)
            w.bankRollSpring.snapTo(0f)
        }
    }

    fun setFoldState(next: WorkspaceFoldState) {
        if (foldState == next) return
        foldState = next
        foldToggleTimeSec = elapsedSec
        grabbedWidgetIndex = -1
        onCycleFoldState?.invoke(next)
    }

    fun cycleFoldState(): WorkspaceFoldState {
        val next = when (foldState) {
            WorkspaceFoldState.UNFOLDED -> WorkspaceFoldState.COMPACT
            WorkspaceFoldState.COMPACT -> WorkspaceFoldState.FOLDED
            WorkspaceFoldState.FOLDED -> WorkspaceFoldState.UNFOLDED
        }
        setFoldState(next)
        return next
    }

    fun resetPositions() {
        grabbedWidgetIndex = -1
        for (w in widgets) {
            w.isCustomPositioned = false
            w.targetYawDeg = w.id.homeYawDeg
            w.targetY = w.id.homeY
            w.targetDist = w.id.homeDist
        }
    }

    fun pushRenderFps(fps: Float) {
        liveFps = fps.coerceIn(1f, 240f)
        fpsHistory[fpsHistoryIdx] = liveFps
        fpsHistoryIdx = (fpsHistoryIdx + 1) % fpsHistory.size
    }

    fun isHandBusyWithWidget(isRight: Boolean): Boolean {
        if (grabbedWidgetIndex >= 0 && activeGrabHandIsRight == isRight) return true
        return latestHit.widgetIndex >= 0
    }

    fun update(
        dtSec: Float,
        nowNs: Long,
        settings: VrSettings,
        handFrame: HandTrackingFrame,
        headTracker: VrHeadTracker,
        joyConManager: JoyConControllerManager?,
        leftBusyWithObject: Boolean,
        rightBusyWithObject: Boolean,
        screenGrabbed: Boolean
    ) {
        elapsedSec += dtSec
        if (stopwatchRunning) {
            stopwatchSec += dtSec
        }

        // Poll real Android battery level gently every 8 seconds (zero overhead!)
        if (elapsedSec - lastBatteryPollSec > 8f) {
            lastBatteryPollSec = elapsedSec
            pollBatteryStatus()
        }

        val sinceFold = (elapsedSec - foldToggleTimeSec).coerceAtLeast(0f)

        // 1. Update choreographed spring targets & step 2nd-order springs for every widget
        for (i in widgets.indices) {
            val w = widgets[i]
            val id = w.id
            val visibleInState = settings.widgetsVisible && when (foldState) {
                WorkspaceFoldState.UNFOLDED -> true
                WorkspaceFoldState.COMPACT -> id == SpatialWidgetId.APP_DOCK || id == SpatialWidgetId.CLOCK_DATE || id == SpatialWidgetId.SYSTEM_PERF
                WorkspaceFoldState.FOLDED -> id.staysVisibleWhenFolded
            }

            val wave = SpringScalar.computeStaggeredWave(
                elapsedSinceToggleSec = sinceFold,
                staggerIndex = id.staggerIndex,
                staggerDelaySec = 0.055f,
                durationSec = 0.30f,
                unfolding = visibleInState
            )

            val desiredYaw: Float
            val desiredY: Float
            val desiredDist: Float
            val desiredScale: Float

            if (visibleInState) {
                if (!w.isCustomPositioned) {
                    val compactScale = if (foldState == WorkspaceFoldState.COMPACT) 0.82f else 1.0f
                    w.targetYawDeg = id.homeYawDeg * compactScale
                    w.targetY = id.homeY + if (foldState == WorkspaceFoldState.FOLDED && id == SpatialWidgetId.APP_DOCK) -0.08f else 0f
                    w.targetDist = id.homeDist * if (foldState == WorkspaceFoldState.COMPACT) 0.92f else 1.0f
                }
                desiredYaw = w.targetYawDeg * (0.25f + 0.75f * wave)
                desiredY = -0.42f + (w.targetY + 0.42f) * wave
                desiredDist = 1.48f + (w.targetDist - 1.48f) * wave
                desiredScale = (0.08f + 0.92f * wave) * (if (grabbedWidgetIndex == i) 1.05f else 1.0f)
                w.unfoldAlpha = wave.coerceIn(0f, 1f)
            } else {
                desiredYaw = 0f
                desiredY = -0.45f
                desiredDist = 1.45f
                desiredScale = 0.02f
                w.unfoldAlpha = wave.coerceIn(0f, 1f)
            }

            val stiffness = if (grabbedWidgetIndex == i) 250f else 155f
            val damping = if (grabbedWidgetIndex == i) 0.88f else 0.76f // Crisp organic spring bounce on unfold!
            w.yawSpring.step(desiredYaw, dtSec, stiffness, damping)
            w.ySpring.step(desiredY, dtSec, stiffness, damping)
            w.distSpring.step(desiredDist, dtSec, stiffness, damping)
            w.scaleSpring.step(desiredScale, dtSec, 175f, 0.74f)

            // Dynamic VisionOS-style velocity banking tilt (panel leans subtly into motion!)
            val targetRoll = SpringScalar.computeVelocityBankDeg(-w.yawSpring.velocity, gain = 0.14f, maxTiltDeg = 13f)
            val targetPitch = SpringScalar.computeVelocityBankDeg(w.ySpring.velocity * 18f, gain = 0.55f, maxTiltDeg = 12f) +
                (1f - wave) * 18f
            w.bankRollSpring.step(targetRoll, dtSec, 140f, 0.80f)
            w.bankPitchSpring.step(targetPitch, dtSec, 140f, 0.80f)
        }

        // 2. Raycast & Hand Interaction (Click controls inside widget OR grab border/fist to move in 3D!)
        if (!settings.widgetsVisible || screenGrabbed) {
            grabbedWidgetIndex = -1
            latestHit = WidgetRayHit()
            activeHudLabel = ""
            wasPinchingPrev = false
            decayHighlights()
            redrawWidgetsIfDue(settings, force = false)
            return
        }

        val rightFree = handFrame.rightHand.isDetected && !rightBusyWithObject
        val leftFree = handFrame.leftHand.isDetected && !leftBusyWithObject
        val activeHand = when {
            grabbedWidgetIndex >= 0 && activeGrabHandIsRight && rightFree -> handFrame.rightHand
            grabbedWidgetIndex >= 0 && !activeGrabHandIsRight && leftFree -> handFrame.leftHand
            rightFree -> handFrame.rightHand
            leftFree -> handFrame.leftHand
            else -> null
        }

        if (activeHand == null) {
            grabbedWidgetIndex = -1
            latestHit = WidgetRayHit()
            activeHudLabel = ""
            wasPinchingPrev = false
            decayHighlights()
            redrawWidgetsIfDue(settings, force = false)
            return
        }

        // Cast straight from the EXACT world-space hand emitter origin (ZERO head-to-hand parallax!)
        val rayWorld = FloatArray(3)
        val rayOriginWorld = FloatArray(3)
        headTracker.headLocalPointToWorld(
            activeHand.rayOriginX, activeHand.rayOriginY, activeHand.rayOriginZ,
            rayOriginWorld
        )
        headTracker.headLocalDirToWorld(activeHand.rayDirX, activeHand.rayDirY, activeHand.rayDirZ, rayWorld)
        val rLen = sqrt(rayWorld[0] * rayWorld[0] + rayWorld[1] * rayWorld[1] + rayWorld[2] * rayWorld[2]).coerceAtLeast(1e-5f)
        val rdx = rayWorld[0] / rLen
        val rdy = rayWorld[1] / rLen
        val rdz = rayWorld[2] / rLen
        val ox = rayOriginWorld[0]; val oy = rayOriginWorld[1]; val oz = rayOriginWorld[2]

        val handYawDeg = Math.toDegrees(atan2((-rdx).toDouble(), (-rdz).toDouble())).toFloat()
        val handPitchDeg = Math.toDegrees(kotlin.math.asin(rdy.coerceIn(-1f, 1f).toDouble())).toFloat()
        val handDepth = sqrt(activeHand.palmX * activeHand.palmX * 0.25f + activeHand.palmZ * activeHand.palmZ).coerceIn(0.20f, 0.92f)
        val isSelect = activeHand.isSelecting
        val isGrabActive = isSelect
        val justSelected = isSelect && !wasPinchingPrev
        wasPinchingPrev = isSelect

        var forceRedraw = false

        if (grabbedWidgetIndex >= 0) {
            if (isGrabActive) lastGrabHoldNs = nowNs
            if (!isGrabActive && (nowNs - lastGrabHoldNs) > 150_000_000L) {
                grabbedWidgetIndex = -1
                activeHudLabel = ""
            } else {
                val w = widgets[grabbedWidgetIndex]
                val dYaw = normalizeDeg(handYawDeg - grabStartHandYawDeg)
                val dPitch = handPitchDeg - grabStartHandPitchDeg
                val dDepth = handDepth - grabStartHandDepth
                val stickY = joyConManager?.getStickY(isRight = activeGrabHandIsRight) ?: 0f

                w.targetYawDeg = (grabStartWidgetYaw + dYaw).coerceIn(-82f, 82f)
                w.targetY = (grabStartWidgetY + sin(Math.toRadians(dPitch.toDouble())).toFloat() * w.distSpring.value * 1.1f)
                    .coerceIn(-0.68f, 1.45f)
                w.targetDist = (grabStartWidgetDist + dDepth * 5.2f - stickY * dtSec * 1.5f)
                    .coerceIn(0.75f, 3.60f)
                w.isCustomPositioned = true

                activeHudLabel = "Widget ${w.id.title} • ${"%.2f".format(w.distSpring.value)} m"
                val yRad = Math.toRadians(w.yawSpring.value.toDouble())
                latestHit = WidgetRayHit(
                    widgetIndex = grabbedWidgetIndex,
                    worldHitX = (-sin(yRad) * w.distSpring.value).toFloat(),
                    worldHitY = w.ySpring.value,
                    worldHitZ = (-cos(yRad) * w.distSpring.value).toFloat(),
                    isOnBorder = true,
                    rayDistance = w.distSpring.value
                )
            }
        } else {
            activeHudLabel = ""
            var bestHit = WidgetRayHit()
            for (i in widgets.indices) {
                val w = widgets[i]
                if (w.unfoldAlpha < 0.25f || w.scaleSpring.value < 0.2f) continue

                val halfW = w.id.widthMeters * 0.5f * w.scaleSpring.value
                val halfH = w.id.heightMeters * 0.5f * w.scaleSpring.value
                val yawRad = Math.toRadians(w.yawSpring.value.toDouble())
                val cx = (-sin(yawRad) * w.distSpring.value).toFloat()
                val cy = w.ySpring.value
                val cz = (-cos(yawRad) * w.distSpring.value).toFloat()
                val nx = sin(yawRad).toFloat()
                val nz = cos(yawRad).toFloat()

                val denom = rdx * nx + rdz * nz
                if (denom >= -0.05f) continue
                val rayT = ((cx - ox) * nx + (cz - oz) * nz) / denom
                if (rayT <= 0.18f || rayT > 6.5f || rayT >= bestHit.rayDistance) continue

                val hx = ox + rdx * rayT
                val hy = oy + rdy * rayT
                val hz = oz + rdz * rayT
                val rightX = cos(yawRad).toFloat()
                val rightZ = -sin(yawRad).toFloat()
                val localX = (hx - cx) * rightX + (hz - cz) * rightZ
                val localY = hy - cy

                val normX = abs(localX) / halfW
                val normY = abs(localY) / halfH
                if (normX <= 1.12f && normY <= 1.12f) {
                    val u = ((localX / (2f * halfW)) + 0.5f).coerceIn(0f, 1f)
                    val v = (0.5f - (localY / (2f * halfH))).coerceIn(0f, 1f)
                    val onBorder = maxOf(normX, normY) >= 0.84f
                    bestHit = WidgetRayHit(
                        widgetIndex = i,
                        worldHitX = hx, worldHitY = hy, worldHitZ = hz,
                        isOnBorder = onBorder,
                        contentU = u, contentV = v,
                        rayDistance = rayT
                    )
                }
            }
            latestHit = bestHit

            if (bestHit.widgetIndex >= 0) {
                val w = widgets[bestHit.widgetIndex]
                if (isSelect && bestHit.isOnBorder) {
                    // Grab widget & move in 3D space from its border!
                    grabbedWidgetIndex = bestHit.widgetIndex
                    activeGrabHandIsRight = activeHand.isRightHand
                    lastGrabHoldNs = nowNs
                    grabStartHandYawDeg = handYawDeg
                    grabStartHandPitchDeg = handPitchDeg
                    grabStartHandDepth = handDepth
                    grabStartWidgetYaw = w.targetYawDeg
                    grabStartWidgetY = w.targetY
                    grabStartWidgetDist = w.targetDist
                } else if (justSelected && !bestHit.isOnBorder) {
                    // Click interactive button inside the widget (works with FIST OR PINCH!)
                    forceRedraw = handleWidgetClick(w.id, bestHit.contentU, bestHit.contentV, settings)
                }
            }
        }

        // Smooth glow highlights
        for (i in widgets.indices) {
            val w = widgets[i]
            val targetGrab = if (grabbedWidgetIndex == i) 1f else 0f
            val targetHover = if (latestHit.widgetIndex == i && grabbedWidgetIndex < 0) 1f else 0f
            w.grabAmount += (targetGrab - w.grabAmount) * 0.26f
            w.hoverAmount += (targetHover - w.hoverAmount) * 0.24f
        }

        redrawWidgetsIfDue(settings, force = forceRedraw)
    }

    private fun handleWidgetClick(id: SpatialWidgetId, u: Float, v: Float, settings: VrSettings): Boolean {
        return when (id) {
            SpatialWidgetId.APP_DOCK -> {
                // 7 equal dock slots: Paint, Synthé, Calc, Notes, Focus, Arcade, Déplier/Replier
                val slot = (u * 7f).toInt().coerceIn(0, 6)
                when (slot) {
                    0 -> onSelectLocalApp?.invoke(LocalVrApp.PAINT)
                    1 -> onSelectLocalApp?.invoke(LocalVrApp.SYNTH)
                    2 -> onSelectLocalApp?.invoke(LocalVrApp.CALCULATOR)
                    3 -> onSelectLocalApp?.invoke(LocalVrApp.NOTES)
                    4 -> onSelectLocalApp?.invoke(LocalVrApp.POMODORO)
                    5 -> onSelectLocalApp?.invoke(LocalVrApp.ARCADE)
                    6 -> cycleFoldState()
                }
                true
            }
            SpatialWidgetId.LIGHTING_MOOD -> {
                // 4 lighting mood buttons across bottom half, or rain toggle top-right
                if (v < 0.42f && u > 0.65f) {
                    onToggleRain?.invoke()
                } else {
                    val idx = (u * 4f).toInt().coerceIn(0, 3)
                    onSelectLightingPreset?.invoke(VrLightingPreset.entries[idx])
                }
                true
            }
            SpatialWidgetId.MEDIA_AMBIANCE -> {
                onCycleCozySound?.invoke()
                true
            }
            SpatialWidgetId.QUICK_TIMER -> {
                when {
                    u < 0.38f -> stopwatchRunning = !stopwatchRunning
                    u < 0.68f -> { stopwatchRunning = false; stopwatchSec = 0f }
                    else -> onResetObjects?.invoke()
                }
                true
            }
            SpatialWidgetId.CLOCK_DATE -> {
                cycleFoldState()
                true
            }
            SpatialWidgetId.SYSTEM_PERF -> {
                resetPositions()
                true
            }
        }
    }

    private fun decayHighlights() {
        for (w in widgets) {
            w.grabAmount *= 0.84f
            w.hoverAmount *= 0.84f
        }
    }

    private fun pollBatteryStatus() {
        runCatching {
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            if (intent != null) {
                val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
                if (level >= 0) batteryPct = ((level * 100f) / scale).toInt().coerceIn(0, 100)
                val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
            }
        }
    }

    private fun redrawWidgetsIfDue(settings: VrSettings, force: Boolean) {
        if (!force && (elapsedSec - lastWidgetRedrawSec) < 0.16f) return
        lastWidgetRedrawSec = elapsedSec

        synchronized(lock) {
            for (i in widgets.indices) {
                val w = widgets[i]
                if (w.unfoldAlpha < 0.05f && !force) continue
                drawWidgetCanvas(w, settings, isHovered = (latestHit.widgetIndex == i))
                w.textureVersion++
            }
        }
    }

    fun withLockedWidgetBitmap(index: Int, block: (Bitmap) -> Unit) {
        synchronized(lock) {
            val bmp = widgets[index].bitmap
            if (!bmp.isRecycled) block(bmp)
        }
    }

    fun release() {
        synchronized(lock) {
            for (w in widgets) {
                if (!w.bitmap.isRecycled) w.bitmap.recycle()
            }
        }
    }

    private fun drawWidgetCanvas(w: SpatialWidgetInstance, settings: VrSettings, isHovered: Boolean) {
        val c = w.canvas
        val width = w.id.texWidth.toFloat()
        val height = w.id.texHeight.toFloat()

        // Frosted obsidian glass card surface
        fillPaint.color = 0xEE0D1022.toInt()
        c.drawRect(0f, 0f, width, height, fillPaint)

        // Subtle luminous top sheen
        fillPaint.color = if (isHovered) 0x2638F2E6 else 0x169B5CFF
        c.drawRect(0f, 0f, width, height * 0.36f, fillPaint)

        when (w.id) {
            SpatialWidgetId.APP_DOCK -> drawAppDock(c, width, height, settings)
            SpatialWidgetId.CLOCK_DATE -> drawClockWidget(c, width, height)
            SpatialWidgetId.MEDIA_AMBIANCE -> drawMediaWidget(c, width, height, settings)
            SpatialWidgetId.SYSTEM_PERF -> drawSystemPerfWidget(c, width, height, settings)
            SpatialWidgetId.LIGHTING_MOOD -> drawLightingWidget(c, width, height, settings)
            SpatialWidgetId.QUICK_TIMER -> drawQuickTimerWidget(c, width, height)
        }
    }

    private fun drawAppDock(c: Canvas, w: Float, h: Float, settings: VrSettings) {
        val labels = arrayOf("Paint", "Synthé", "Calc", "Notes", "Focus", "Arcade", foldState.label)
        val icons = arrayOf("✦", "♫", "÷×", "✎", "◎", "◈", if (foldState == WorkspaceFoldState.FOLDED) "⤢" else "⤡")
        val accents = intArrayOf(
            0xFF38F2E6.toInt(), 0xFFFFB830.toInt(), 0xFF3A86FF.toInt(),
            0xFF9B5CFF.toInt(), 0xFF2BE89A.toInt(), 0xFFFF3B6B.toInt(), 0xFFFFFFFF.toInt()
        )
        val slotW = w / 7f
        for (i in 0 until 7) {
            val active = (i < 6 && settings.activeLocalApp.id == i) || (i == 6 && foldState == WorkspaceFoldState.FOLDED)
            rect.set(i * slotW + 10f, 16f, (i + 1) * slotW - 10f, h - 16f)
            fillPaint.color = if (active) (accents[i] and 0x00FFFFFF) or 0x44000000 else 0xFF181D38.toInt()
            c.drawRoundRect(rect, 24f, 24f, fillPaint)
            strokePaint.color = if (active) accents[i] else 0x33FFFFFF
            strokePaint.strokeWidth = if (active) 4f else 2f
            c.drawRoundRect(rect, 24f, 24f, strokePaint)

            textPaint.color = accents[i]
            textPaint.textSize = h * 0.34f
            textPaint.isFakeBoldText = true
            c.drawText(icons[i], rect.centerX(), rect.top + h * 0.44f, textPaint)

            textPaint.color = Color.WHITE
            textPaint.textSize = h * 0.18f
            c.drawText(labels[i], rect.centerX(), rect.bottom - h * 0.14f, textPaint)
        }
        textPaint.isFakeBoldText = false
    }

    private fun drawClockWidget(c: Canvas, w: Float, h: Float) {
        dateScratch.time = System.currentTimeMillis()
        val timeStr = timeFmt.format(dateScratch)
        val dateStr = dateFmt.format(dateScratch).uppercase(Locale.FRANCE)

        // Left pulsing seconds ring
        val sec = (System.currentTimeMillis() / 1000L % 60L).toFloat() / 60f
        val rx = w * 0.17f; val ry = h * 0.50f; val rad = h * 0.32f
        strokePaint.color = 0x33FFFFFF
        strokePaint.strokeWidth = 9f
        c.drawCircle(rx, ry, rad, strokePaint)
        strokePaint.color = 0xFF38F2E6.toInt()
        rect.set(rx - rad, ry - rad, rx + rad, ry + rad)
        c.drawArc(rect, -90f, 360f * sec, false, strokePaint)

        leftTextPaint.color = Color.WHITE
        leftTextPaint.textSize = h * 0.38f
        leftTextPaint.isFakeBoldText = true
        c.drawText(timeStr, w * 0.33f, h * 0.54f, leftTextPaint)

        leftTextPaint.isFakeBoldText = false
        leftTextPaint.color = 0xFF9B5CFF.toInt()
        leftTextPaint.textSize = h * 0.17f
        c.drawText("$dateStr • ${foldState.label}", w * 0.33f, h * 0.81f, leftTextPaint)
    }

    private fun drawMediaWidget(c: Canvas, w: Float, h: Float, settings: VrSettings) {
        leftTextPaint.color = 0xFF2BE89A.toInt()
        leftTextPaint.textSize = h * 0.14f
        leftTextPaint.isFakeBoldText = true
        c.drawText("AMBIANCE AUDIO VR", 28f, h * 0.22f, leftTextPaint)

        leftTextPaint.color = Color.WHITE
        leftTextPaint.textSize = h * 0.19f
        c.drawText(settings.cozySoundMode.label, 28f, h * 0.46f, leftTextPaint)
        leftTextPaint.isFakeBoldText = false

        // Live 10-bar Equalizer
        val playing = settings.cozySoundMode != CozySoundMode.OFF
        val barBaseY = h * 0.86f
        val barMaxH = h * 0.28f
        for (b in 0 until 10) {
            val amp = if (playing) {
                (0.25f + 0.75f * abs(sin(elapsedSec * (3.2f + b * 0.55f) + b * 1.1f))).coerceIn(0.15f, 1f)
            } else 0.14f
            val bx = 28f + b * ((w - 56f) / 10f)
            fillPaint.color = if (b % 2 == 0) 0xFF38F2E6.toInt() else 0xFF9B5CFF.toInt()
            c.drawRoundRect(RectF(bx, barBaseY - barMaxH * amp, bx + 26f, barBaseY), 8f, 8f, fillPaint)
        }
    }

    private fun drawSystemPerfWidget(c: Canvas, w: Float, h: Float, settings: VrSettings) {
        leftTextPaint.color = 0xFF38F2E6.toInt()
        leftTextPaint.textSize = h * 0.14f
        leftTextPaint.isFakeBoldText = true
        c.drawText("PERF 120 HZ & BATTERIE", 28f, h * 0.22f, leftTextPaint)

        leftTextPaint.color = Color.WHITE
        leftTextPaint.textSize = h * 0.24f
        c.drawText("${liveFps.toInt()} Hz", 28f, h * 0.52f, leftTextPaint)

        rightTextPaint.color = if (batteryPct > 25) 0xFF2BE89A.toInt() else 0xFFFF3B6B.toInt()
        rightTextPaint.textSize = h * 0.20f
        rightTextPaint.isFakeBoldText = true
        val bolt = if (isCharging) "⚡" else ""
        c.drawText("$bolt$batteryPct%", w - 28f, h * 0.50f, rightTextPaint)
        rightTextPaint.isFakeBoldText = false

        // Real-time FPS sparkline graph
        sparkPath.reset()
        val gx0 = 28f; val gx1 = w - 28f; val gy0 = h * 0.62f; val gy1 = h * 0.88f
        for (k in fpsHistory.indices) {
            val sample = fpsHistory[(fpsHistoryIdx + k) % fpsHistory.size]
            val px = gx0 + (k.toFloat() / (fpsHistory.size - 1)) * (gx1 - gx0)
            val norm = ((sample - 30f) / 100f).coerceIn(0f, 1f)
            val py = gy1 - norm * (gy1 - gy0)
            if (k == 0) sparkPath.moveTo(px, py) else sparkPath.lineTo(px, py)
        }
        strokePaint.color = 0xFF38F2E6.toInt()
        strokePaint.strokeWidth = 5f
        c.drawPath(sparkPath, strokePaint)

        leftTextPaint.isFakeBoldText = false
        leftTextPaint.color = 0xBBFFFFFF.toInt()
        leftTextPaint.textSize = h * 0.12f
        c.drawText(settings.handControlMode.shortLabel, 28f, h * 0.96f, leftTextPaint)
    }

    private fun drawLightingWidget(c: Canvas, w: Float, h: Float, settings: VrSettings) {
        leftTextPaint.color = 0xFFFFB830.toInt()
        leftTextPaint.textSize = h * 0.14f
        leftTextPaint.isFakeBoldText = true
        c.drawText("STUDIO LUMIÈRE VR", 24f, h * 0.22f, leftTextPaint)

        // Rain toggle pill top-right
        rect.set(w * 0.64f, h * 0.08f, w - 20f, h * 0.34f)
        fillPaint.color = if (settings.windowRainEnabled) 0xFF3A86FF.toInt() else 0xFF262B47.toInt()
        c.drawRoundRect(rect, 16f, 16f, fillPaint)
        textPaint.color = Color.WHITE
        textPaint.textSize = h * 0.13f
        textPaint.isFakeBoldText = true
        c.drawText(if (settings.windowRainEnabled) "Pluie ON" else "Pluie OFF", rect.centerX(), rect.centerY() + textPaint.textSize * 0.35f, textPaint)

        // 4 Lighting Mood pills
        val presets = VrLightingPreset.entries
        val moodColors = intArrayOf(0xFFFFB830.toInt(), 0xFF9B5CFF.toInt(), 0xFF3A86FF.toInt(), 0xFFFF7A3D.toInt())
        val slotW = (w - 36f) / 4f
        for (i in presets.indices) {
            val active = settings.lightingPreset == presets[i]
            rect.set(18f + i * slotW + 4f, h * 0.44f, 18f + (i + 1) * slotW - 4f, h * 0.88f)
            fillPaint.color = if (active) (moodColors[i] and 0x00FFFFFF) or 0x55000000 else 0xFF191E3A.toInt()
            c.drawRoundRect(rect, 18f, 18f, fillPaint)
            strokePaint.color = if (active) moodColors[i] else 0x33FFFFFF
            strokePaint.strokeWidth = if (active) 4f else 2f
            c.drawRoundRect(rect, 18f, 18f, strokePaint)

            fillPaint.color = moodColors[i]
            c.drawCircle(rect.centerX(), rect.top + h * 0.15f, h * 0.055f, fillPaint)
            textPaint.color = Color.WHITE
            textPaint.textSize = h * 0.115f
            c.drawText(presets[i].shortLabel.take(9), rect.centerX(), rect.bottom - h * 0.08f, textPaint)
        }
        textPaint.isFakeBoldText = false
    }

    private fun drawQuickTimerWidget(c: Canvas, w: Float, h: Float) {
        leftTextPaint.color = 0xFFFF3B6B.toInt()
        leftTextPaint.textSize = h * 0.14f
        leftTextPaint.isFakeBoldText = true
        c.drawText("CHRONO & PIÈCE 3D", 24f, h * 0.22f, leftTextPaint)

        val mins = (stopwatchSec / 60f).toInt()
        val secs = (stopwatchSec % 60f).toInt()
        val tenths = ((stopwatchSec * 10f).toInt() % 10)
        leftTextPaint.color = Color.WHITE
        leftTextPaint.textSize = h * 0.26f
        c.drawText("%02d:%02d.%d".format(mins, secs, tenths), 24f, h * 0.52f, leftTextPaint)

        // 3 action buttons: Start/Pause | Reset | Objets
        val btnLabels = arrayOf(if (stopwatchRunning) "⏸ Pause" else "▶ Start", "↺ 00:00", "↻ Objets")
        val btnCols = intArrayOf(
            if (stopwatchRunning) 0xFFFFB830.toInt() else 0xFF2BE89A.toInt(),
            0xFF262B47.toInt(), 0xFF5D3FD3.toInt()
        )
        val bw = (w - 40f) / 3f
        for (i in 0 until 3) {
            rect.set(20f + i * bw + 4f, h * 0.62f, 20f + (i + 1) * bw - 4f, h * 0.90f)
            fillPaint.color = btnCols[i]
            c.drawRoundRect(rect, 16f, 16f, fillPaint)
            textPaint.color = if (i == 0) 0xFF0A0D18.toInt() else Color.WHITE
            textPaint.textSize = h * 0.135f
            textPaint.isFakeBoldText = true
            c.drawText(btnLabels[i], rect.centerX(), rect.centerY() + textPaint.textSize * 0.35f, textPaint)
        }
        textPaint.isFakeBoldText = false
    }

    private fun normalizeDeg(angle: Float): Float {
        var a = angle
        while (a > 180f) a -= 360f
        while (a < -180f) a += 360f
        return a
    }
}
