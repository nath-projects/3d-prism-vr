package com.example.vr

import com.example.data.HandControlMode
import com.example.data.ScreenLayoutMode
import com.example.data.VrSettings
import com.example.data.WorkspaceFoldState
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class ScreenSpatialTransform(
    var yawDeg: Float = 0f,
    var yOffset: Float = 0.14f,
    var distance: Float = 2.25f,
    var bankPitchDeg: Float = 0f,
    var bankRollDeg: Float = 0f,
    var unfoldScale: Float = 1f,
    var unfoldAlpha: Float = 1f,
    var isCustomPositioned: Boolean = false
)

data class HandRayHit(
    val monitorIndex: Int = -1,
    val worldHitX: Float = 0f,
    val worldHitY: Float = 0f,
    val worldHitZ: Float = -2f,
    val isOnBorder: Boolean = false,
    val distanceToOrigin: Float = 2.25f,
    val hitContentU: Float = -1f,
    val hitContentV: Float = -1f
)

/**
 * Manages per-monitor 3D transforms with **2nd-order Spring Physics**, **Origami Unfold ("Dépli")**,
 * **Dynamic Velocity Banking Tilt**, **Inertial Release Glide**, and full 3-axis manipulation:
 * - Left / Right (yaw) + Up / Down (elevation)
 * - Forward / Backward (Z-depth: 0.72 m – 4.40 m) via 1-hand push/pull, 2-hand spread, or Joy-Con stick
 * - Smart border-vs-content hit detection so pinching inside any local VR app clicks/draws cleanly,
 *   while pinching the border or closing a FIST grabs & floats the screen effortlessly in 3D!
 */
class SpatialScreenInteraction {

    companion object {
        const val MIN_SCREEN_DIST = 0.72f
        const val MAX_SCREEN_DIST = 4.40f
        const val ONE_HAND_DEPTH_GAIN = 7.5f
        const val TWO_HAND_SPREAD_GAIN = 4.2f

        fun computeTargetScreenDistance(
            grabStartScreenDist: Float,
            handDepthDelta: Float,
            twoHandSpreadDelta: Float = 0f,
            stickDepthOffset: Float = 0f
        ): Float {
            val oneHandShift = handDepthDelta * ONE_HAND_DEPTH_GAIN
            val twoHandShift = -twoHandSpreadDelta * TWO_HAND_SPREAD_GAIN
            return (grabStartScreenDist + oneHandShift + twoHandShift + stickDepthOffset)
                .coerceIn(MIN_SCREEN_DIST, MAX_SCREEN_DIST)
        }
    }

    val transforms = Array(3) { ScreenSpatialTransform() }
    val hoverAmounts = FloatArray(3)
    val grabAmounts = FloatArray(3)

    // Smooth per-screen 2nd-order spring animators (zero jitter + natural organic unfold bounce!)
    private val yawSprings = Array(3) { SpringScalar(0f) }
    private val ySprings = Array(3) { SpringScalar(-0.35f) }
    private val distSprings = Array(3) { SpringScalar(1.65f) }
    private val scaleSprings = Array(3) { SpringScalar(0.06f) }
    private val pitchBankSprings = Array(3) { SpringScalar(20f) }
    private val rollBankSprings = Array(3) { SpringScalar(0f) }

    // Custom target positions when user moves screens freely
    private val targetYaw = FloatArray(3)
    private val targetY = FloatArray(3) { 0.14f }
    private val targetDist = FloatArray(3) { 2.25f }

    @Volatile
    var foldState: WorkspaceFoldState = WorkspaceFoldState.UNFOLDED
        private set
    private var foldToggleTimeSec = 0f
    private var elapsedSec = 0f

    @Volatile
    var grabbedMonitorIndex: Int = -1
        private set

    @Volatile
    var activeGrabHandIsRight: Boolean = true
        private set

    @Volatile
    var latestHit: HandRayHit = HandRayHit()
        private set

    @Volatile
    var activeHudLabel: String = ""
        private set

    @Volatile
    var onHandsFreeRecenter: (() -> Unit)? = null

    private var grabStartHandYawDeg = 0f
    private var grabStartHandPitchDeg = 0f
    private var grabStartHandDepth = 0.46f
    private var grabStartScreenYawDeg = 0f
    private var grabStartScreenY = 0.14f
    private var grabStartScreenDist = 2.25f

    private var twoHandAnchorActive = false
    private var twoHandStartSpread = 0.30f
    private var stickDepthOffset = 0f

    private var lastGrabHoldNs = 0L
    private var lastUpdateNs = 0L
    private var peaceHoldStartNs = 0L
    private var peaceRecenterFired = false

    private var lastLayoutMode: ScreenLayoutMode? = null
    private var lastBaseDistance: Float = -1f

    init {
        triggerUnfoldEntrance()
    }

    fun triggerUnfoldEntrance() {
        foldState = WorkspaceFoldState.UNFOLDED
        foldToggleTimeSec = elapsedSec
        for (i in 0..2) {
            yawSprings[i].snapTo(0f)
            ySprings[i].snapTo(-0.36f)
            distSprings[i].snapTo(1.60f)
            scaleSprings[i].snapTo(0.06f)
            pitchBankSprings[i].snapTo(24f)
            rollBankSprings[i].snapTo(if (i == 1) -18f else if (i == 2) 18f else 0f)
        }
    }

    fun setFoldState(next: WorkspaceFoldState) {
        if (foldState == next) return
        foldState = next
        foldToggleTimeSec = elapsedSec
        grabbedMonitorIndex = -1
        twoHandAnchorActive = false
        stickDepthOffset = 0f
    }

    fun resetPositions() {
        grabbedMonitorIndex = -1
        twoHandAnchorActive = false
        stickDepthOffset = 0f
        activeHudLabel = ""
        for (i in 0..2) {
            transforms[i].isCustomPositioned = false
        }
        // Trigger a fresh gratifying unfold flourish when resetting screens!
        foldToggleTimeSec = elapsedSec
    }

    fun update(
        settings: VrSettings,
        isCozyRoom: Boolean,
        handFrame: HandTrackingFrame,
        headTracker: VrHeadTracker,
        joyConManager: JoyConControllerManager? = null,
        leftBusyWithObject: Boolean = false,
        rightBusyWithObject: Boolean = false,
        interactiveAppsActive: Boolean = false
    ) {
        val nowNs = System.nanoTime()
        val dtSec = if (lastUpdateNs == 0L) 1f / 120f else {
            ((nowNs - lastUpdateNs) / 1_000_000_000.0).toFloat().coerceIn(0.001f, 0.045f)
        }
        lastUpdateNs = nowNs
        elapsedSec += dtSec

        val baseY = if (isCozyRoom) 0.16f else 0.0f
        val baseDist = settings.screenDistance.coerceIn(1.35f, 3.8f)

        if (lastLayoutMode != settings.layoutMode || abs(lastBaseDistance - baseDist) > 0.02f) {
            lastLayoutMode = settings.layoutMode
            lastBaseDistance = baseDist
            foldToggleTimeSec = elapsedSec
        }

        // Compute resting default targets for non-custom-positioned screens
        for (i in 0..2) {
            if (!transforms[i].isCustomPositioned) {
                applyDefaultTargets(i, settings.layoutMode, baseDist, baseY)
            }
        }

        val rightFree = handFrame.rightHand.isDetected && !rightBusyWithObject
        val leftFree = handFrame.leftHand.isDetected && !leftBusyWithObject

        val activeHand: TrackedHandPose? = when {
            grabbedMonitorIndex >= 0 && activeGrabHandIsRight && rightFree -> handFrame.rightHand
            grabbedMonitorIndex >= 0 && !activeGrabHandIsRight && leftFree -> handFrame.leftHand
            rightFree -> handFrame.rightHand
            leftFree -> handFrame.leftHand
            else -> null
        }

        val controlsActive = settings.handTrackingEnabled ||
            settings.joyConHybridEnabled ||
            settings.handControlMode == HandControlMode.JOYCON_ARM_TRACKING

        if (activeHand != null && controlsActive && foldState != WorkspaceFoldState.FOLDED) {
            // Peace-V hold recenter
            if (activeHand.gesture == HandGesture.PEACE_V && grabbedMonitorIndex < 0) {
                if (peaceHoldStartNs == 0L) {
                    peaceHoldStartNs = nowNs
                    peaceRecenterFired = false
                } else if (!peaceRecenterFired && (nowNs - peaceHoldStartNs) > 850_000_000L) {
                    peaceRecenterFired = true
                    onHandsFreeRecenter?.invoke()
                }
            } else {
                peaceHoldStartNs = 0L
                peaceRecenterFired = false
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
            val isGrabActive = activeHand.isPinching || activeHand.gesture == HandGesture.FIST

            if (grabbedMonitorIndex >= 0) {
                if (isGrabActive) lastGrabHoldNs = nowNs
                val releasedLongEnough = !isGrabActive && (nowNs - lastGrabHoldNs) > 175_000_000L
                if (releasedLongEnough) {
                    // Release inertia glide: let spring carry slight velocity forward smoothly into rest!
                    val idx = grabbedMonitorIndex
                    targetYaw[idx] = (targetYaw[idx] + yawSprings[idx].velocity * 0.08f).coerceIn(-88f, 88f)
                    targetY[idx] = (targetY[idx] + ySprings[idx].velocity * 0.08f).coerceIn(-0.48f, 1.45f)
                    targetDist[idx] = (targetDist[idx] + distSprings[idx].velocity * 0.07f).coerceIn(MIN_SCREEN_DIST, MAX_SCREEN_DIST)
                    grabbedMonitorIndex = -1
                    twoHandAnchorActive = false
                    stickDepthOffset = 0f
                    activeHudLabel = ""
                } else {
                    val idx = grabbedMonitorIndex
                    val dYaw = normalizeDeg(handYawDeg - grabStartHandYawDeg)
                    val dPitch = handPitchDeg - grabStartHandPitchDeg
                    val handDepthDelta = handDepth - grabStartHandDepth

                    val stickY = joyConManager?.getStickY(isRight = activeGrabHandIsRight) ?: 0f
                    if (abs(stickY) > 0.12f) {
                        stickDepthOffset = (stickDepthOffset - stickY * 2.1f * dtSec).coerceIn(-2.5f, 2.5f)
                    }

                    val otherHand = if (activeGrabHandIsRight) handFrame.leftHand else handFrame.rightHand
                    val otherFree = if (activeGrabHandIsRight) leftFree else rightFree
                    val otherGrabbing = otherFree && (otherHand.isPinching || otherHand.gesture == HandGesture.FIST)
                    var twoHandSpreadDelta = 0f
                    if (otherGrabbing) {
                        val dx = handFrame.rightHand.palmX - handFrame.leftHand.palmX
                        val dy = handFrame.rightHand.palmY - handFrame.leftHand.palmY
                        val dz = handFrame.rightHand.palmZ - handFrame.leftHand.palmZ
                        val curSpread = sqrt(dx * dx + dy * dy + dz * dz)
                        if (!twoHandAnchorActive) {
                            twoHandAnchorActive = true
                            twoHandStartSpread = curSpread
                        }
                        twoHandSpreadDelta = curSpread - twoHandStartSpread
                    } else if (twoHandAnchorActive) {
                        grabStartScreenDist = transforms[idx].distance
                        grabStartHandDepth = handDepth
                        stickDepthOffset = 0f
                        twoHandAnchorActive = false
                    }

                    targetYaw[idx] = (grabStartScreenYawDeg + dYaw).coerceIn(-88f, 88f)
                    targetY[idx] = (grabStartScreenY + sin(Math.toRadians(dPitch.toDouble())).toFloat() * transforms[idx].distance * 1.15f)
                        .coerceIn(-0.48f, 1.45f)
                    targetDist[idx] = computeTargetScreenDistance(
                        grabStartScreenDist = grabStartScreenDist,
                        handDepthDelta = handDepthDelta,
                        twoHandSpreadDelta = twoHandSpreadDelta,
                        stickDepthOffset = stickDepthOffset
                    )
                    transforms[idx].isCustomPositioned = true

                    activeHudLabel = if (twoHandAnchorActive) {
                        "Écran • ${"%.2f".format(transforms[idx].distance)} m (2 mains Z)"
                    } else {
                        "Écran • ${"%.2f".format(transforms[idx].distance)} m (avancer/reculer)"
                    }

                    val yawRad = Math.toRadians(transforms[idx].yawDeg.toDouble())
                    latestHit = HandRayHit(
                        monitorIndex = idx,
                        worldHitX = (-sin(yawRad) * transforms[idx].distance).toFloat(),
                        worldHitY = transforms[idx].yOffset,
                        worldHitZ = (-cos(yawRad) * transforms[idx].distance).toFloat(),
                        isOnBorder = true,
                        distanceToOrigin = transforms[idx].distance
                    )
                }
            } else {
                activeHudLabel = ""
                val activeIndices = getActiveMonitorIndices(settings.layoutMode)
                var bestHit = HandRayHit()
                var bestScore = Float.MAX_VALUE

                for (idx in activeIndices) {
                    val t = transforms[idx]
                    if (t.unfoldAlpha < 0.25f) continue
                    val scale = getMonitorScale(idx, settings) * t.unfoldScale
                    val halfW = 1.04f * scale
                    val halfH = 0.62f * scale

                    val yawRad = Math.toRadians(t.yawDeg.toDouble())
                    val cx = (-sin(yawRad) * t.distance).toFloat()
                    val cy = t.yOffset
                    val cz = (-cos(yawRad) * t.distance).toFloat()

                    val nx = sin(yawRad).toFloat()
                    val nz = cos(yawRad).toFloat()
                    val denom = rdx * nx + rdz * nz
                    if (denom >= -0.05f) continue

                    val rayT = ((cx - ox) * nx + (cz - oz) * nz) / denom
                    if (rayT <= 0.20f || rayT > 7.5f) continue

                    val hx = ox + rdx * rayT
                    val hy = oy + rdy * rayT
                    val hz = oz + rdz * rayT

                    val rightX = cos(yawRad).toFloat()
                    val rightZ = -sin(yawRad).toFloat()
                    val localX = (hx - cx) * rightX + (hz - cz) * rightZ
                    val localY = hy - cy

                    val normX = abs(localX) / halfW
                    val normY = abs(localY) / halfH
                    if (normX <= 1.18f && normY <= 1.18f) {
                        val maxAxis = maxOf(normX, normY)
                        // When local interactive apps are active, inner 86% clicks/draws; outer rim grabs screen!
                        val borderThreshold = if (interactiveAppsActive) 0.86f else 0.62f
                        val isBorderZone = maxAxis >= borderThreshold

                        val meshU = (localX / (2f * halfW)) + 0.5f
                        val meshV = 0.5f - (localY / (2f * halfH))
                        val contentU = ((meshU - 0.075f) / 0.85f).coerceIn(-0.1f, 1.1f)
                        val contentV = ((meshV - 0.075f) / 0.85f).coerceIn(-0.1f, 1.1f)

                        val distScore = abs(maxAxis - 0.92f) + rayT * 0.05f
                        if (distScore < bestScore) {
                            bestScore = distScore
                            bestHit = HandRayHit(
                                monitorIndex = idx,
                                worldHitX = hx,
                                worldHitY = hy,
                                worldHitZ = hz,
                                isOnBorder = isBorderZone,
                                distanceToOrigin = rayT,
                                hitContentU = contentU,
                                hitContentV = contentV
                            )
                        }
                    }
                }

                latestHit = bestHit

                val isInteractingInsideApp = interactiveAppsActive &&
                    bestHit.monitorIndex >= 0 &&
                    !bestHit.isOnBorder

                if (bestHit.monitorIndex >= 0 && isGrabActive && !isInteractingInsideApp) {
                    grabbedMonitorIndex = bestHit.monitorIndex
                    activeGrabHandIsRight = activeHand.isRightHand
                    lastGrabHoldNs = nowNs
                    twoHandAnchorActive = false
                    stickDepthOffset = 0f
                    val t = transforms[grabbedMonitorIndex]
                    grabStartHandYawDeg = handYawDeg
                    grabStartHandPitchDeg = handPitchDeg
                    grabStartHandDepth = handDepth
                    grabStartScreenYawDeg = t.yawDeg
                    grabStartScreenY = t.yOffset
                    grabStartScreenDist = t.distance
                }
            }
        } else {
            grabbedMonitorIndex = -1
            twoHandAnchorActive = false
            stickDepthOffset = 0f
            peaceHoldStartNs = 0L
            peaceRecenterFired = false
            latestHit = HandRayHit()
            activeHudLabel = ""
        }

        // Step 2nd-order Spring Physics + Choreographed Origami Unfold ("Dépli") for all 3 screens!
        val sinceFold = (elapsedSec - foldToggleTimeSec).coerceAtLeast(0f)
        for (i in 0..2) {
            val isVisibleInFold = when (foldState) {
                WorkspaceFoldState.UNFOLDED -> true
                WorkspaceFoldState.COMPACT -> (i == 0)
                WorkspaceFoldState.FOLDED -> false
            }
            val stagger = if (i == 0) 0 else i // Center unfolds first, side wings fan out right after!
            val wave = SpringScalar.computeStaggeredWave(
                elapsedSinceToggleSec = sinceFold,
                staggerIndex = stagger,
                staggerDelaySec = 0.075f,
                durationSec = 0.34f,
                unfolding = isVisibleInFold
            )

            val desiredYaw: Float
            val desiredY: Float
            val desiredDist: Float
            val desiredScale: Float

            if (isVisibleInFold) {
                val compactDistMul = if (foldState == WorkspaceFoldState.COMPACT && !transforms[i].isCustomPositioned) 0.86f else 1.0f
                desiredYaw = targetYaw[i] * (0.15f + 0.85f * wave)
                desiredY = -0.34f + (targetY[i] + 0.34f) * wave
                desiredDist = 1.55f + (targetDist[i] * compactDistMul - 1.55f) * wave
                desiredScale = (0.08f + 0.92f * wave) * (if (grabbedMonitorIndex == i) 1.035f else 1.0f)
            } else {
                desiredYaw = 0f
                desiredY = -0.44f
                desiredDist = 1.48f
                desiredScale = 0.03f
            }

            val isGrabbed = (grabbedMonitorIndex == i)
            val stiff = if (isGrabbed) 265f else 145f
            val damp = if (isGrabbed) 0.88f else 0.76f // Lush spring bounce when unfolding/refolding!

            val t = transforms[i]
            t.yawDeg = yawSprings[i].step(desiredYaw, dtSec, stiff, damp)
            t.yOffset = ySprings[i].step(desiredY, dtSec, stiff, damp)
            t.distance = distSprings[i].step(desiredDist, dtSec, stiff, damp)
            t.unfoldScale = scaleSprings[i].step(desiredScale, dtSec, 165f, 0.74f).coerceAtLeast(0.01f)
            t.unfoldAlpha = wave.coerceIn(0f, 1f)

            // Dynamic VisionOS-like velocity banking tilt when dragging OR fanning out!
            val targetRoll = SpringScalar.computeVelocityBankDeg(-yawSprings[i].velocity, gain = 0.13f, maxTiltDeg = 12f) +
                (1f - wave) * (if (i == 1) -14f else if (i == 2) 14f else 0f)
            val targetPitch = SpringScalar.computeVelocityBankDeg(ySprings[i].velocity * 18f, gain = 0.50f, maxTiltDeg = 11f) +
                (1f - wave) * 18f
            t.bankRollDeg = rollBankSprings[i].step(targetRoll, dtSec, 130f, 0.78f)
            t.bankPitchDeg = pitchBankSprings[i].step(targetPitch, dtSec, 130f, 0.78f)

            // Smooth glow highlight values
            val targetGrab = if (isGrabbed) 1f else 0f
            val targetHover = if (latestHit.monitorIndex == i && grabbedMonitorIndex < 0) {
                if (latestHit.isOnBorder) 1f else 0.55f
            } else 0f
            grabAmounts[i] += (targetGrab - grabAmounts[i]) * 0.24f
            hoverAmounts[i] += (targetHover - hoverAmounts[i]) * 0.22f
        }
    }

    fun getMonitorScale(monitorIndex: Int, settings: VrSettings): Float {
        val base = settings.screenScale.coerceIn(0.6f, 1.55f)
        return when (settings.layoutMode) {
            ScreenLayoutMode.SINGLE_CINEMA -> base * 1.15f
            ScreenLayoutMode.DUAL_STUDIO -> base * 0.92f
            ScreenLayoutMode.TRIPLE_COCKPIT -> if (monitorIndex == 0) base else base * 0.86f
        }
    }

    fun getActiveMonitorIndices(layout: ScreenLayoutMode): List<Int> = when (layout) {
        ScreenLayoutMode.SINGLE_CINEMA -> listOf(0)
        ScreenLayoutMode.DUAL_STUDIO -> listOf(0, 1)
        ScreenLayoutMode.TRIPLE_COCKPIT -> listOf(1, 2, 0)
    }

    private fun applyDefaultTargets(idx: Int, layout: ScreenLayoutMode, dist: Float, baseY: Float) {
        when (layout) {
            ScreenLayoutMode.SINGLE_CINEMA -> {
                targetYaw[idx] = 0f; targetDist[idx] = dist; targetY[idx] = baseY
            }
            ScreenLayoutMode.DUAL_STUDIO -> {
                targetYaw[idx] = if (idx == 0) 25f else -25f
                targetDist[idx] = dist * 1.05f
                targetY[idx] = baseY
            }
            ScreenLayoutMode.TRIPLE_COCKPIT -> {
                when (idx) {
                    1 -> { targetYaw[idx] = 46.5f; targetDist[idx] = dist * 1.04f; targetY[idx] = baseY }
                    2 -> { targetYaw[idx] = -46.5f; targetDist[idx] = dist * 1.04f; targetY[idx] = baseY }
                    else -> { targetYaw[idx] = 0f; targetDist[idx] = dist; targetY[idx] = baseY }
                }
            }
        }
    }

    private fun normalizeDeg(angle: Float): Float {
        var a = angle
        while (a > 180f) a -= 360f
        while (a < -180f) a += 360f
        return a
    }
}
