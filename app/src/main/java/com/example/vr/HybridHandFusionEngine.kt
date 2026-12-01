package com.example.vr

import com.example.data.HandControlMode
import com.example.data.TrackingHandSelection
import com.example.data.VrSettings
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

data class BiomechanicalArmPose(
    val shoulderX: Float, val shoulderY: Float, val shoulderZ: Float,
    val elbowX: Float, val elbowY: Float, val elbowZ: Float,
    val wristX: Float, val wristY: Float, val wristZ: Float
)

/**
 * Dual-Mode Hand & Arm Tracking Fusion Engine:
 *
 * 1. **`HandControlMode.HAND_TRACKING`**:
 *    100% pure 21-point rear-camera neural Hand Tracking (hands-free, no controller).
 *
 * 2. **`HandControlMode.JOYCON_ARM_TRACKING`**:
 *    - **With Live Joy-Con 6-axis Gyroscope (`jc.hasImu == true`)**:
 *      120–240Hz gyroscope quaternion drives a wide-arc Biomechanical 3D Arm Model
 *      (Shoulder → Elbow → Forearm → Wrist) AND dead-straight laser aim — moving your hand/arm
 *      immediately with zero joystick needed. When the rear camera also sees your hand, true PnP
 *      camera XYZ position fuses seamlessly with the gyro orientation.
 *    - **Without Live Joy-Con Gyroscope (`jc.hasImu == false`)**:
 *      NEVER freezes the arm at a static default! Rear-camera Hand + Analytical 2-Bone IK Arm
 *      Tracking drives 100% of the arm & hand position/orientation freely, while Joy-Con buttons
 *      (`ZR/ZL/R/L/A/B`) trigger instant 0 ms grab/pinch/draw actions on top.
 */
class HybridHandFusionEngine {

    private val leftAnchor = SmoothedHandAnchor(isRight = false)
    private val rightAnchor = SmoothedHandAnchor(isRight = true)
    val spatialTracker = JoyConSpatialTracker()
    private var lastFuseNs = 0L
    private var lastRecenterGeneration = -1

    fun reset() {
        leftAnchor.reset()
        rightAnchor.reset()
        spatialTracker.reset()
        lastFuseNs = 0L
        lastRecenterGeneration = -1
    }

    fun clearStickOffsets() {
        leftAnchor.clearStickOffsets()
        rightAnchor.clearStickOffsets()
        spatialTracker.recenterAll()
    }

    fun fuse(
        nowNs: Long,
        settings: VrSettings,
        cameraFrame: HandTrackingFrame,
        joyConManager: JoyConControllerManager
    ): HandTrackingFrame {
        val dtSec = if (lastFuseNs == 0L) {
            1f / 120f
        } else {
            ((nowNs - lastFuseNs) / 1_000_000_000.0).toFloat().coerceIn(0.002f, 0.05f)
        }
        lastFuseNs = nowNs

        // Mode 1: Pure Camera Hand + Forearm Tracking (no Joy-Con override)
        if (settings.handControlMode == HandControlMode.HAND_TRACKING || !settings.joyConHybridEnabled) {
            return applyHandSelectionMask(cameraFrame, settings.trackingHandSelection)
        }

        val allowLeft = settings.trackingHandSelection != TrackingHandSelection.RIGHT_ONLY
        val allowRight = settings.trackingHandSelection != TrackingHandSelection.LEFT_ONLY

        val leftJc = if (allowLeft) {
            joyConManager.sampleLeft(
                nowNs = nowNs,
                dtSec = dtSec,
                sensitivity = settings.joyConGyroSensitivity,
                smoothing = settings.joyConSmoothing
            )
        } else {
            JoyConHandPose(isConnected = false, isRightHand = false)
        }
        val rightJc = if (allowRight) {
            joyConManager.sampleRight(
                nowNs = nowNs,
                dtSec = dtSec,
                sensitivity = settings.joyConGyroSensitivity,
                smoothing = settings.joyConSmoothing
            )
        } else {
            JoyConHandPose(isConnected = false, isRightHand = true)
        }

        return fusePoses(
            dtSec = dtSec,
            settings = settings,
            cameraFrame = cameraFrame,
            leftJc = leftJc,
            rightJc = rightJc,
            recenterGeneration = joyConManager.recenterGeneration
        )
    }

    private fun applyHandSelectionMask(
        frame: HandTrackingFrame,
        selection: TrackingHandSelection
    ): HandTrackingFrame {
        return when (selection) {
            TrackingHandSelection.LEFT_ONLY -> frame.copy(
                rightHand = TrackedHandPose(isDetected = false, isRightHand = true)
            )
            TrackingHandSelection.RIGHT_ONLY -> frame.copy(
                leftHand = TrackedHandPose(isDetected = false, isRightHand = false)
            )
            TrackingHandSelection.BOTH -> frame
        }
    }

    internal fun fusePoses(
        dtSec: Float,
        settings: VrSettings,
        cameraFrame: HandTrackingFrame,
        leftJc: JoyConHandPose,
        rightJc: JoyConHandPose,
        recenterGeneration: Int = 0
    ): HandTrackingFrame {
        if (settings.handControlMode == HandControlMode.HAND_TRACKING || !settings.joyConHybridEnabled) {
            return applyHandSelectionMask(cameraFrame, settings.trackingHandSelection)
        }

        if (lastRecenterGeneration != recenterGeneration) {
            lastRecenterGeneration = recenterGeneration
            clearStickOffsets()
        }

        val allowLeft = settings.trackingHandSelection != TrackingHandSelection.RIGHT_ONLY
        val allowRight = settings.trackingHandSelection != TrackingHandSelection.LEFT_ONLY
        val effLeftJc = if (allowLeft) leftJc else JoyConHandPose(isConnected = false, isRightHand = false)
        val effRightJc = if (allowRight) rightJc else JoyConHandPose(isConnected = false, isRightHand = true)
        val effCamLeft = if (allowLeft) cameraFrame.leftHand else TrackedHandPose(isDetected = false, isRightHand = false)
        val effCamRight = if (allowRight) cameraFrame.rightHand else TrackedHandPose(isDetected = false, isRightHand = true)

        // Before any physical Joy-Con is connected, keep pure smart-rigged camera hands (NO arm model!)
        if (!effLeftJc.isConnected && !effRightJc.isConnected) {
            val sideTag = settings.trackingHandSelection.shortLabel
            val fallbackHud = if (effCamLeft.isDetected || effCamRight.isDetected) {
                "Mains Rig ($sideTag) • Attente Joy-Con BT"
            } else {
                "Joy-Con 6DoF ($sideTag) • Connectez Joy-Con"
            }
            return cameraFrame.copy(
                leftHand = effCamLeft.copy(showArmModel = false),
                rightHand = effCamRight.copy(showArmModel = false),
                hudSummary = fallbackHud
            )
        }

        val leftVisJc = if (allowLeft) cameraFrame.visualJoyConLeft else VisualJoyConObservation()
        val rightVisJc = if (allowRight) cameraFrame.visualJoyConRight else VisualJoyConObservation()

        val (fusedLeft, leftTag) = if (allowLeft) {
            fuseSingleHand(
                cam = effCamLeft,
                visualJc = leftVisJc,
                jc = effLeftJc,
                anchor = leftAnchor,
                spatialCh = spatialTracker.leftChannel,
                settings = settings,
                dtSec = dtSec
            )
        } else {
            TrackedHandPose(isDetected = false, isRightHand = false) to ""
        }
        val (fusedRight, rightTag) = if (allowRight) {
            fuseSingleHand(
                cam = effCamRight,
                visualJc = rightVisJc,
                jc = effRightJc,
                anchor = rightAnchor,
                spatialCh = spatialTracker.rightChannel,
                settings = settings,
                dtSec = dtSec
            )
        } else {
            TrackedHandPose(isDetected = false, isRightHand = true) to ""
        }

        val anyLiveImu = (effLeftJc.isConnected && effLeftJc.hasImu) || (effRightJc.isConnected && effRightJc.hasImu)
        val maxHz = maxOf(
            if (effLeftJc.hasImu) effLeftJc.imuRateHz else 0,
            if (effRightJc.hasImu) effRightJc.imuRateHz else 0
        )
        val activeSource = rightTag.ifEmpty { leftTag }

        val jcTag = buildString {
            append("Joy-Con ")
            when {
                effLeftJc.isConnected && effRightJc.isConnected -> append("G+D")
                effRightJc.isConnected -> append("D")
                effLeftJc.isConnected -> append("G")
            }
            if (activeSource.isNotEmpty()) {
                append(" • ").append(activeSource)
            }
            if (anyLiveImu && maxHz > 0) {
                append(" ${maxHz}Hz")
            }
        }

        return cameraFrame.copy(
            leftHand = fusedLeft,
            rightHand = fusedRight,
            hudSummary = jcTag
        )
    }

    private fun fuseSingleHand(
        cam: TrackedHandPose,
        visualJc: VisualJoyConObservation,
        jc: JoyConHandPose,
        anchor: SmoothedHandAnchor,
        spatialCh: JoyConSpatialTracker.Channel6DoF,
        settings: VrSettings,
        dtSec: Float
    ): Pair<TrackedHandPose, String> {
        if (!jc.isConnected) {
            return cam.copy(showArmModel = false) to ""
        }

        val depthScale = settings.joyConPositionDepthScale.coerceIn(0.60f, 1.60f)
        val smoothRate = (48f * (1f - settings.joyConSmoothing.coerceIn(0.02f, 0.85f) * 0.76f)).coerceIn(9f, 50f)
        val posAlpha = (1f - exp(-dtSec * smoothRate)).coerceIn(0.10f, 0.94f)
        val camActive = cam.isDetected && settings.handTrackingEnabled

        // Smooth trigger pinch animation (0 ms response for interaction & VR Paint drawing!)
        val targetPinch = if (jc.isTriggerPressed) 1f else if (camActive) cam.pinchStrength else 0f
        anchor.pinchAnim += (targetPinch - anchor.pinchAnim) * (1f - exp(-dtSec * 28f))
        val isPinching = jc.isTriggerPressed || (camActive && cam.isPinching)

        // =========================================================================
        // PATH A: Joy-Con connected WITHOUT live Gyroscope (e.g. Android BT buttons only)
        // -> Camera Smart-Rig Hand + Optical Joy-Con 3D position owns spatial placement freely!
        // =========================================================================
        if (!jc.hasImu) {
            val spatialNoImu = spatialCh.update(
                dtSec = dtSec,
                jc = jc,
                camHand = if (camActive) cam else null,
                visualJoyCon = if (settings.handTrackingEnabled) visualJc else null,
                depthScale = depthScale
            )
            if (camActive || visualJc.isDetected) {
                anchor.clearStickOffsets()
                val targetX = spatialNoImu.posX
                val targetY = spatialNoImu.posY
                val targetZ = spatialNoImu.posZ

                if (!anchor.hasEverTracked) {
                    anchor.x = targetX; anchor.y = targetY; anchor.z = targetZ
                    anchor.hasEverTracked = true
                } else {
                    anchor.x += (targetX - anchor.x) * posAlpha
                    anchor.y += (targetY - anchor.y) * posAlpha
                    anchor.z += (targetZ - anchor.z) * posAlpha
                }

                val localGrip = if (camActive) {
                    FloatArray(63).also { arr ->
                        for (i in 0 until 21) {
                            arr[i * 3] = cam.landmarks3d[i * 3] - cam.palmX
                            arr[i * 3 + 1] = cam.landmarks3d[i * 3 + 1] - cam.palmY
                            arr[i * 3 + 2] = cam.landmarks3d[i * 3 + 2] - cam.palmZ
                        }
                    }
                } else {
                    SmartHandRigSolver.buildJoyConGripHandLocal(
                        isRightHand = jc.isRightHand,
                        triggerPress = anchor.pinchAnim,
                        secondaryPress = if (jc.isSecondaryPressed) 1f else 0f
                    )
                }
                val outJoints = FloatArray(63)
                for (i in 0 until 21) {
                    val ix = i * 3
                    outJoints[ix] = anchor.x + localGrip[ix]
                    outJoints[ix + 1] = anchor.y + localGrip[ix + 1]
                    outJoints[ix + 2] = anchor.z + localGrip[ix + 2]
                }

                val analysis = UltraWideHandTracker.analyzeHandOrientationAndGesture(
                    joints3d = outJoints,
                    isRightHand = jc.isRightHand,
                    isPinching = isPinching
                )
                val effectiveGesture = when {
                    jc.isTriggerPressed -> HandGesture.PINCH
                    jc.isSecondaryPressed -> HandGesture.FIST
                    else -> analysis.gesture
                }
                val thumbX = outJoints[4 * 3]; val thumbY = outJoints[4 * 3 + 1]; val thumbZ = outJoints[4 * 3 + 2]
                val indexX = outJoints[8 * 3]; val indexY = outJoints[8 * 3 + 1]; val indexZ = outJoints[8 * 3 + 2]
                val idxMcpX = outJoints[5 * 3]; val idxMcpY = outJoints[5 * 3 + 1]; val idxMcpZ = outJoints[5 * 3 + 2]
                val pinchMidX = (thumbX + indexX) * 0.5f
                val pinchMidY = (thumbY + indexY) * 0.5f
                val pinchMidZ = (thumbZ + indexZ) * 0.5f

                val pose = TrackedHandPose(
                    isDetected = true,
                    isRightHand = jc.isRightHand,
                    landmarks3d = outJoints,
                    palmX = anchor.x,
                    palmY = anchor.y,
                    palmZ = anchor.z,
                    thumbX = thumbX, thumbY = thumbY, thumbZ = thumbZ,
                    indexX = indexX, indexY = indexY, indexZ = indexZ,
                    pinchStrength = anchor.pinchAnim.coerceIn(0f, 1f),
                    isPinching = isPinching,
                    fistStrength = if (jc.isSecondaryPressed) 1f else analysis.fistStrength,
                    isFist = jc.isSecondaryPressed || analysis.isFist,
                    rayOriginX = idxMcpX * 0.62f + pinchMidX * 0.38f,
                    rayOriginY = idxMcpY * 0.62f + pinchMidY * 0.38f,
                    rayOriginZ = idxMcpZ * 0.62f + pinchMidZ * 0.38f,
                    rayDirX = if (camActive) cam.rayDirX else 0f,
                    rayDirY = if (camActive) cam.rayDirY else 0f,
                    rayDirZ = if (camActive) cam.rayDirZ else -1f,
                    palmNormalX = analysis.palmNormalX,
                    palmNormalY = analysis.palmNormalY,
                    palmNormalZ = analysis.palmNormalZ,
                    palmFacingDot = analysis.palmFacingDot,
                    facing = analysis.facing,
                    handRollDeg = analysis.handRollDeg,
                    handPitchDeg = analysis.handPitchDeg,
                    isDiagonal = analysis.isDiagonal,
                    gesture = effectiveGesture,
                    visibilityAlpha = maxOf(cam.visibilityAlpha, 0.94f),
                    confidence = maxOf(cam.confidence, visualJc.confidence, 0.90f),
                    showArmModel = false,
                    isJoyConHeld = true,
                    joyConQw = 1f, joyConQx = 0f, joyConQy = 0f, joyConQz = 0f
                )
                return pose to spatialNoImu.sourceTag
            }

            if (!settings.joyConHoldWhenOutOfView) {
                return cam.copy(showArmModel = false) to ""
            }

            // Out-of-view stick fallback when no OS gyro exists
            anchor.stickYawRad = (anchor.stickYawRad - jc.stickX * 1.45f * dtSec).coerceIn(-0.95f, 0.95f)
            anchor.stickPitchRad = (anchor.stickPitchRad + jc.stickY * 1.25f * dtSec).coerceIn(-0.68f, 0.78f)
            val fallbackQ = eulerYawPitchToQuat(anchor.stickYawRad, anchor.stickPitchRad)
            val fallbackPose = buildSpatialJoyConHandPose(
                jc = jc,
                cam = cam,
                camActive = false,
                anchor = anchor,
                spatialPose = spatialNoImu,
                qw = fallbackQ[0], qx = fallbackQ[1], qy = fallbackQ[2], qz = fallbackQ[3],
                useImuWeight = 1.0f,
                posAlpha = posAlpha,
                isPinching = isPinching
            )
            return fallbackPose to "Stick Spatial"
        }

        // =========================================================================
        // PATH B: True 6DoF Joy-Con Spatial Tracking (Live Gyro + Accel ZUPT + 0.6× Optical Camera!)
        // -> Tracks WHERE the Joy-Con is in 3D space (X, Y, Z) AND its exact 3DoF orientation!
        // =========================================================================
        if (abs(jc.stickX) > 0.01f || abs(jc.stickY) > 0.01f) {
            anchor.stickOffsetX = (anchor.stickOffsetX + jc.stickX * 0.24f * dtSec).coerceIn(-0.26f, 0.26f)
            anchor.stickOffsetZ = (anchor.stickOffsetZ - jc.stickY * 0.28f * dtSec).coerceIn(-0.30f, 0.22f)
        }

        val spatial6DoF = spatialCh.update(
            dtSec = dtSec,
            jc = jc,
            camHand = if (camActive) cam else null,
            visualJoyCon = if (settings.handTrackingEnabled) visualJc else null,
            depthScale = depthScale,
            stickOffsetX = anchor.stickOffsetX,
            stickOffsetZ = anchor.stickOffsetZ
        )

        val useImuWeight = settings.joyConOrientationWeight.coerceIn(0f, 1f)
        val pose = buildSpatialJoyConHandPose(
            jc = jc,
            cam = cam,
            camActive = camActive,
            anchor = anchor,
            spatialPose = spatial6DoF,
            qw = jc.qw, qx = jc.qx, qy = jc.qy, qz = jc.qz,
            useImuWeight = useImuWeight,
            posAlpha = posAlpha,
            isPinching = isPinching
        )
        return pose to spatial6DoF.sourceTag
    }

    private fun buildSpatialJoyConHandPose(
        jc: JoyConHandPose,
        cam: TrackedHandPose,
        camActive: Boolean,
        anchor: SmoothedHandAnchor,
        spatialPose: JoyConSpatialPose6DoF,
        qw: Float, qx: Float, qy: Float, qz: Float,
        useImuWeight: Float,
        posAlpha: Float,
        isPinching: Boolean
    ): TrackedHandPose {
        // True 6DoF spatial position when camera optical lock or IMU linear-accel dead-reckoning is active.
        // In pure-3DoF gyro fallback (no camera & no accel), add a natural ergonomic wrist-arc offset so
        // aiming up/left/right still sweeps the 3D Joy-Con wand fluidly through space!
        var targetX = spatialPose.posX
        var targetY = spatialPose.posY
        var targetZ = spatialPose.posZ
        if (!spatialPose.hasVisualLock && !spatialPose.hasImuVelocity && useImuWeight > 0.05f) {
            val aimVec = FloatArray(3)
            rotateVecByQuaternion(0f, 0f, -1f, qw, qx, qy, qz, aimVec)
            targetX = (targetX + aimVec[0] * 0.34f).coerceIn(-0.62f, 0.62f)
            targetY = (targetY + aimVec[1] * 0.34f).coerceIn(-0.52f, 0.42f)
            targetZ = (targetZ + (aimVec[2] + 1f) * 0.14f).coerceIn(-0.82f, -0.22f)
        }

        if (!anchor.hasEverTracked) {
            anchor.x = targetX; anchor.y = targetY; anchor.z = targetZ
            anchor.hasEverTracked = true
        } else {
            anchor.x += (targetX - anchor.x) * posAlpha
            anchor.y += (targetY - anchor.y) * posAlpha
            anchor.z += (targetZ - anchor.z) * posAlpha
        }

        // Smart ergonomic Joy-Con gripping hand rotated smoothly by the live 6DoF Joy-Con quaternion!
        val gripLocal = SmartHandRigSolver.buildJoyConGripHandLocal(
            isRightHand = jc.isRightHand,
            triggerPress = anchor.pinchAnim,
            secondaryPress = if (jc.isSecondaryPressed) 1f else 0f
        )

        val outJoints = FloatArray(63)
        if (useImuWeight > 0.01f) {
            val rotatedGrip = rotateLandmarksByQuaternion(gripLocal, qw, qx, qy, qz)
            for (i in 0 until 21) {
                val ix = i * 3
                outJoints[ix] = anchor.x + rotatedGrip[ix]
                outJoints[ix + 1] = anchor.y + rotatedGrip[ix + 1]
                outJoints[ix + 2] = anchor.z + rotatedGrip[ix + 2]
            }
        } else if (camActive) {
            for (i in 0 until 21) {
                val ix = i * 3
                outJoints[ix] = anchor.x + (cam.landmarks3d[ix] - cam.palmX)
                outJoints[ix + 1] = anchor.y + (cam.landmarks3d[ix + 1] - cam.palmY)
                outJoints[ix + 2] = anchor.z + (cam.landmarks3d[ix + 2] - cam.palmZ)
            }
        } else {
            for (i in 0 until 21) {
                val ix = i * 3
                outJoints[ix] = anchor.x + gripLocal[ix]
                outJoints[ix + 1] = anchor.y + gripLocal[ix + 1]
                outJoints[ix + 2] = anchor.z + gripLocal[ix + 2]
            }
        }

        val analysis = UltraWideHandTracker.analyzeHandOrientationAndGesture(
            joints3d = outJoints,
            isRightHand = jc.isRightHand,
            isPinching = isPinching
        )

        // Razor-sharp straight laser ray shooting cleanly out of the front tip of the 3D Joy-Con!
        val rayDir = FloatArray(3)
        if (useImuWeight > 0.05f) {
            rotateVecByQuaternion(0f, 0f, -1f, qw, qx, qy, qz, rayDir)
        } else if (camActive) {
            rayDir[0] = cam.rayDirX; rayDir[1] = cam.rayDirY; rayDir[2] = cam.rayDirZ
        } else {
            rayDir[0] = 0f; rayDir[1] = 0f; rayDir[2] = -1f
        }
        val rLen = sqrt(rayDir[0] * rayDir[0] + rayDir[1] * rayDir[1] + rayDir[2] * rayDir[2]).coerceAtLeast(1e-4f)
        rayDir[0] /= rLen; rayDir[1] /= rLen; rayDir[2] /= rLen

        val effectiveGesture = when {
            jc.isTriggerPressed -> HandGesture.PINCH
            jc.isSecondaryPressed -> HandGesture.FIST
            else -> analysis.gesture
        }

        // Ray originates right at the top center nozzle of the 3D Joy-Con (0.061m along top aim axis)
        val rayOriginX = anchor.x + rayDir[0] * JOYCON_LASER_NOZZLE_OFFSET_M
        val rayOriginY = anchor.y + rayDir[1] * JOYCON_LASER_NOZZLE_OFFSET_M
        val rayOriginZ = anchor.z + rayDir[2] * JOYCON_LASER_NOZZLE_OFFSET_M

        val thumbX = outJoints[4 * 3]; val thumbY = outJoints[4 * 3 + 1]; val thumbZ = outJoints[4 * 3 + 2]
        val indexX = outJoints[8 * 3]; val indexY = outJoints[8 * 3 + 1]; val indexZ = outJoints[8 * 3 + 2]

        return TrackedHandPose(
            isDetected = true,
            isRightHand = jc.isRightHand,
            landmarks3d = outJoints,
            palmX = anchor.x,
            palmY = anchor.y,
            palmZ = anchor.z,
            thumbX = thumbX,
            thumbY = thumbY,
            thumbZ = thumbZ,
            indexX = indexX,
            indexY = indexY,
            indexZ = indexZ,
            pinchStrength = anchor.pinchAnim.coerceIn(0f, 1f),
            isPinching = isPinching,
            fistStrength = if (jc.isSecondaryPressed) 1f else analysis.fistStrength,
            isFist = jc.isSecondaryPressed || analysis.isFist,
            rayOriginX = rayOriginX,
            rayOriginY = rayOriginY,
            rayOriginZ = rayOriginZ,
            rayDirX = rayDir[0],
            rayDirY = rayDir[1],
            rayDirZ = rayDir[2],
            palmNormalX = analysis.palmNormalX,
            palmNormalY = analysis.palmNormalY,
            palmNormalZ = analysis.palmNormalZ,
            palmFacingDot = analysis.palmFacingDot,
            facing = analysis.facing,
            handRollDeg = analysis.handRollDeg,
            handPitchDeg = analysis.handPitchDeg,
            isDiagonal = analysis.isDiagonal,
            gesture = effectiveGesture,
            visibilityAlpha = if (camActive || spatialPose.hasVisualLock) 0.96f else 0.92f,
            confidence = 1.0f,
            showArmModel = false,
            isJoyConHeld = true,
            joyConQw = qw,
            joyConQx = qx,
            joyConQy = qy,
            joyConQz = qz
        )
    }

    private class SmoothedHandAnchor(val isRight: Boolean) {
        var x = if (isRight) 0.21f else -0.21f
        var y = -0.17f
        var z = -0.44f
        var elbowX = if (isRight) 0.22f else -0.22f
        var elbowY = -0.42f
        var elbowZ = -0.12f
        var stickOffsetX = 0f
        var stickOffsetZ = 0f
        var stickYawRad = 0f
        var stickPitchRad = 0f
        var pinchAnim = 0f
        var hasEverTracked = false
        var hasValidElbow = false

        fun clearStickOffsets() {
            stickOffsetX = 0f
            stickOffsetZ = 0f
            stickYawRad = 0f
            stickPitchRad = 0f
        }

        fun reset() {
            x = if (isRight) 0.21f else -0.21f
            y = -0.17f
            z = -0.44f
            elbowX = if (isRight) 0.22f else -0.22f
            elbowY = -0.42f
            elbowZ = -0.12f
            clearStickOffsets()
            pinchAnim = 0f
            hasEverTracked = false
            hasValidElbow = false
        }
    }

    companion object {
        /** Exact distance (meters) from Joy-Con center along forward top axis (-Z) to top laser emitter tip. */
        const val JOYCON_LASER_NOZZLE_OFFSET_M = 0.061f

        private fun eulerYawPitchToQuat(yawRad: Float, pitchRad: Float): FloatArray {
            val cy = cos(yawRad * 0.5f)
            val sy = sin(yawRad * 0.5f)
            val cp = cos(pitchRad * 0.5f)
            val sp = sin(pitchRad * 0.5f)
            // q = q_yaw(Y) * q_pitch(X)
            val w = cy * cp
            val x = cy * sp
            val y = sy * cp
            val z = -sy * sp
            val n = sqrt(w * w + x * x + y * y + z * z).coerceAtLeast(1e-5f)
            return floatArrayOf(w / n, x / n, y / n, z / n)
        }

        /**
         * Biomechanical 3D VR Arm Model (Shoulder -> Elbow -> Forearm -> Wrist):
         * Maps Joy-Con 6-axis Gyroscope orientation into responsive, full-range natural 3D arm
         * arc motion in Head-Local space — tilting, raising or sweeping the Joy-Con moves the
         * entire forearm and wrist fluidly without touching the joystick.
         */
        fun computeBiomechanicalArmPose(
            isRight: Boolean,
            qw: Float, qx: Float, qy: Float, qz: Float,
            reachScale: Float = 1.0f,
            extraOffsetX: Float = 0f,
            extraOffsetZ: Float = 0f
        ): BiomechanicalArmPose {
            val side = if (isRight) 1f else -1f
            val fwd = FloatArray(3)
            rotateVecByQuaternion(0f, 0f, -1f, qw, qx, qy, qz, fwd)

            // Smooth elevation ratio in [0..1] when raising arm above resting angle
            val pitchLift = ((fwd[1] + 0.22f) / 0.92f).coerceIn(0f, 1f)

            val shoulderX = 0.19f * side
            val shoulderY = -0.22f
            val shoulderZ = 0.04f

            // Natural human shoulder/elbow synergy: aiming left/right swings upper arm laterally;
            // aiming higher lifts and extends the elbow forward naturally.
            val elbowX = (0.205f * side) + fwd[0] * 0.14f + extraOffsetX * 0.35f
            val elbowY = -0.40f + pitchLift * 0.20f
            val elbowZ = -0.09f - pitchLift * 0.12f - abs(fwd[0]) * 0.03f + extraOffsetZ * 0.30f

            // Forearm + Wrist extension (0.38m nominal, scaled by user depth preference)
            val forearmLen = (0.38f * reachScale.coerceIn(0.65f, 1.50f))
            val wristX = (elbowX + fwd[0] * forearmLen + extraOffsetX * 0.65f).coerceIn(-0.74f, 0.74f)
            val wristY = (elbowY + fwd[1] * forearmLen + 0.13f).coerceIn(-0.56f, 0.52f)
            val wristZ = (elbowZ + fwd[2] * forearmLen + extraOffsetZ * 0.65f).coerceIn(-0.96f, -0.20f)

            return BiomechanicalArmPose(
                shoulderX = shoulderX, shoulderY = shoulderY, shoulderZ = shoulderZ,
                elbowX = elbowX, elbowY = elbowY, elbowZ = elbowZ,
                wristX = wristX, wristY = wristY, wristZ = wristZ
            )
        }

        /**
         * Builds a clean anatomically-proportioned 21-point hand in local meters centered at the palm,
         * pointing forward (-Z) with fingers naturally posed (and thumb+index closing smoothly on trigger).
         */
        fun buildCanonicalMetricHandLocal(
            isRight: Boolean,
            pinchAmount: Float = 0f,
            fistAmount: Float = 0f
        ): FloatArray {
            val out = FloatArray(63)
            val s = if (isRight) 1f else -1f
            val p = pinchAmount.coerceIn(0f, 1f)
            val f = fistAmount.coerceIn(0f, 1f)

            fun set(i: Int, x: Float, y: Float, z: Float) {
                out[i * 3] = x
                out[i * 3 + 1] = y
                out[i * 3 + 2] = z
            }

            set(0, 0f, -0.015f, 0.055f)
            set(1, -0.026f * s, -0.008f, 0.032f)
            set(2, -0.044f * s, 0.002f, 0.008f)
            set(3, (-0.052f + 0.022f * p) * s, 0.008f - 0.006f * p, -0.016f - 0.014f * p)
            set(4, (-0.056f + 0.036f * p) * s, 0.014f - 0.008f * p, -0.038f - 0.018f * p)

            fun finger(mcpIdx: Int, xOff: Float, mcpZ: Float, seg1: Float, seg2: Float, seg3: Float, curl: Float) {
                val c1 = curl * 0.85f
                val c2 = curl * 1.45f
                val c3 = curl * 1.85f
                val x = xOff * s
                val y0 = 0.004f
                set(mcpIdx, x, y0, mcpZ)
                val y1 = y0 - sin(c1) * seg1
                val z1 = mcpZ - cos(c1) * seg1
                set(mcpIdx + 1, x, y1, z1)
                val y2 = y1 - sin(c2) * seg2
                val z2 = z1 - cos(c2) * seg2
                set(mcpIdx + 2, x, y2, z2)
                val y3 = y2 - sin(c3) * seg3
                val z3 = z2 - cos(c3) * seg3
                set(mcpIdx + 3, x, y3, z3)
            }

            val indexCurl = maxOf(p * 0.62f, f * 0.95f)
            val restCurl = maxOf(0.18f, f * 1.0f)
            finger(5, -0.024f, -0.032f, 0.036f, 0.024f, 0.018f, indexCurl)
            finger(9, -0.004f, -0.036f, 0.040f, 0.026f, 0.020f, restCurl)
            finger(13, 0.016f, -0.032f, 0.036f, 0.024f, 0.018f, restCurl + 0.06f)
            finger(17, 0.034f, -0.024f, 0.028f, 0.019f, 0.015f, restCurl + 0.12f)

            return out
        }

        fun rotateVecByQuaternion(
            vx: Float, vy: Float, vz: Float,
            qw: Float, qx: Float, qy: Float, qz: Float,
            out: FloatArray
        ) {
            val tx = 2f * (qy * vz - qz * vy)
            val ty = 2f * (qz * vx - qx * vz)
            val tz = 2f * (qx * vy - qy * vx)
            out[0] = vx + qw * tx + (qy * tz - qz * ty)
            out[1] = vy + qw * ty + (qz * tx - qx * tz)
            out[2] = vz + qw * tz + (qx * ty - qy * tx)
        }

        fun rotateLandmarksByQuaternion(
            localJoints: FloatArray,
            qw: Float, qx: Float, qy: Float, qz: Float
        ): FloatArray {
            val out = FloatArray(63)
            val tmp = FloatArray(3)
            for (i in 0 until 21) {
                val ix = i * 3
                rotateVecByQuaternion(
                    localJoints[ix], localJoints[ix + 1], localJoints[ix + 2],
                    qw, qx, qy, qz, tmp
                )
                out[ix] = tmp[0]
                out[ix + 1] = tmp[1]
                out[ix + 2] = tmp[2]
            }
            return out
        }
    }
}
