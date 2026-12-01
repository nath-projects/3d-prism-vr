package com.example.vr

import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.sqrt

/**
 * Pure-math camera intrinsics & multi-sensor selection descriptor so 0.6× ultra-wide selection
 * (including Samsung Galaxy S23 Ultra / Pixel / Xiaomi logical multi-cameras) is 100% deterministic
 * and unit-testable.
 */
data class PhysicalLensInfo(
    val id: String,
    val baseTanHalfH: Float,
    val baseTanHalfV: Float,
    val focalLengthMm: Float,
    val radialK1: Float
)

data class RearCameraCandidate(
    val cameraId: String,
    val isLogicalMultiCamera: Boolean,
    val focalLengthsMm: List<Float>,
    val defaultTanHalfH: Float,
    val defaultTanHalfV: Float,
    val radialK1: Float,
    val minZoomRatio: Float,
    val sensorOrientation: Int,
    val captureWidth: Int,
    val captureHeight: Int,
    val physicalSubCameras: List<PhysicalLensInfo> = emptyList()
)

data class SelectedUltraWideConfig(
    val cameraId: String,
    val targetZoomRatio: Float,
    val tanHalfH: Float,
    val tanHalfV: Float,
    val hFovRad: Float,
    val vFovRad: Float,
    val radialK1: Float,
    val sensorOrientation: Int,
    val captureWidth: Int,
    val captureHeight: Int,
    val isDedicatedPhysicalUltraWide: Boolean,
    val label: String
)

/**
 * Visually detected arm chain from MediaPipe PoseLandmarker (33-point full-body skeleton)
 * in normalized 0.6× camera coordinates + OpenGL metric world direction.
 */
data class ObservedPoseArm(
    val shoulderU: Float,
    val shoulderV: Float,
    val shoulderVis: Float,
    val elbowU: Float,
    val elbowV: Float,
    val elbowVis: Float,
    val wristU: Float,
    val wristV: Float,
    val wristVis: Float,
    // Unit forearm vector (Elbow -> Wrist) in OpenGL Head-Local orientation (+X right, +Y up, -Z forward)
    val worldForearmDx: Float,
    val worldForearmDy: Float,
    val worldForearmDz: Float,
    val timestampNs: Long
)

data class ForearmDepthEstimate(
    val wristX: Float,
    val wristY: Float,
    val wristDepthM: Float,
    val elbowX: Float,
    val elbowY: Float,
    val elbowDepthM: Float,
    val confidence: Float
)

/**
 * Dual-Pipeline 0.6× Ultra-Wide Optical Calibration + Pose/Hand 3D Arm & Metric Space Solver:
 *
 * 1. Properly activates the true **0.6× Ultra-Wide lens** on Samsung / Android logical multi-cameras
 *    (`CONTROL_ZOOM_RATIO = 0.6f`) and calibrates exact physical-sensor FOV/intrinsics (preventing the
 *    1.0× crop + 1.7× FOV mismatch bug!).
 * 2. Matches MediaPipe `PoseLandmarker` visual arms to ego-centric Left/Right hands without getting
 *    fooled by 3rd-person anatomical mirroring.
 * 3. Solves **exact 3D ray-sphere intersection** placing the virtual elbow directly onto the real
 *    camera ray passing through the user's visually observed elbow at exact forearm length (0.268 m).
 * 4. Computes **26.8 cm forearm perspective depth** to fuse with the 9.4 cm rigid-palm PnP solver
 *    for rock-solid distance & 3D spatial tracking — AND keeps tracking your real arm even when
 *    fingers are hidden or holding a Joy-Con!
 */
object SpatialArmHandFusionSolver {

    const val FOREARM_LEN_M = UltraWideHandTracker.FOREARM_LEN // 0.268 m
    const val UPPER_ARM_LEN_M = UltraWideHandTracker.UPPER_ARM_LEN // 0.305 m

    /**
     * Selects the rear camera configuration that achieves the widest true 0.6× ultra-wide FOV
     * with exact matching optical intrinsics.
     *
     * Key fix for Samsung Galaxy S23 Ultra & Android 11+ logical multi-cameras:
     * A logical camera `"0"` reports `focalLengths = [2.2, 6.3, 7.9]` AND `minZoomRatio = 0.6f`,
     * where `1.0f` is the narrow 1× main lens and `0.6f` switches to the 2.2mm 0.6× ultra-wide lens!
     * We MUST request `targetZoomRatio = minZoomRatio` (0.6f!) and pull intrinsics from the widest
     * physical sub-sensor (NOT leave zoom at 1.0f!).
     */
    fun selectBestUltraWideCamera(candidates: List<RearCameraCandidate>): SelectedUltraWideConfig? {
        var bestConfig: SelectedUltraWideConfig? = null
        var bestScore = -1f

        for (c in candidates) {
            val isMultiCam = c.isLogicalMultiCamera ||
                c.physicalSubCameras.size >= 2 ||
                c.focalLengthsMm.size >= 2 ||
                c.minZoomRatio < 0.92f

            val targetZoom: Float
            val effTanH: Float
            val effTanV: Float
            val effK1: Float
            val isStandalonePhysicalUw: Boolean

            if (!isMultiCam) {
                // Single physical lens directly exposed in cameraIdList
                targetZoom = 1.0f
                effTanH = c.defaultTanHalfH.coerceIn(0.45f, 2.05f)
                effTanV = c.defaultTanHalfV.coerceIn(0.32f, 1.65f)
                effK1 = c.radialK1
                val baseHFov = (2.0 * atan(effTanH.toDouble())).toFloat()
                isStandalonePhysicalUw = (c.focalLengthsMm.minOrNull() ?: 4.0f) < 2.8f || baseHFov > 1.55f
            } else {
                // Logical multi-camera (e.g. Samsung S23 Ultra camera "0"):
                // Explicitly unlock true 0.5x-0.6x ultra-wide via CONTROL_ZOOM_RATIO!
                targetZoom = if (c.minZoomRatio < 0.95f) {
                    c.minZoomRatio.coerceIn(0.50f, 0.95f)
                } else {
                    1.0f
                }
                isStandalonePhysicalUw = false

                // Prefer exact factory intrinsics from the widest physical sub-sensor backing 0.6x
                val widestPhys = c.physicalSubCameras.maxByOrNull { it.baseTanHalfH }
                if (widestPhys != null && widestPhys.baseTanHalfH > 0.95f && targetZoom < 0.95f) {
                    effTanH = widestPhys.baseTanHalfH.coerceIn(0.55f, 2.05f)
                    effTanV = widestPhys.baseTanHalfV.coerceIn(0.38f, 1.65f)
                    effK1 = if (abs(widestPhys.radialK1) > 1e-4f) widestPhys.radialK1 else -0.055f
                } else {
                    // Scale 1.0x base lens tangent by 1 / targetZoomRatio (exact pinhole zoom formula)
                    effTanH = (c.defaultTanHalfH / targetZoom).coerceIn(0.55f, 2.05f)
                    effTanV = (c.defaultTanHalfV / targetZoom).coerceIn(0.38f, 1.65f)
                    effK1 = if (targetZoom < 0.85f && abs(c.radialK1) < 1e-4f) -0.055f else c.radialK1
                }
            }

            val hFovRad = (2.0 * atan(effTanH.toDouble())).toFloat()
            val vFovRad = (2.0 * atan(effTanV.toDouble())).toFloat()
            val hFovDeg = Math.toDegrees(hFovRad.toDouble()).toInt()

            val label = when {
                isStandalonePhysicalUw -> "Ultra 0.6× (${hFovDeg}°)"
                targetZoom < 0.90f -> "Ultra ${"%.1f".format(targetZoom)}× (${hFovDeg}°)"
                else -> "Grand-Angle (${hFovDeg}°)"
            }

            // Always pick the widest true FOV (small 0.08 rad tie-breaker for standalone physical UW
            // only when both achieve the same ~115-120° FOV, so a 1× 70° lens NEVER beats a 0.6× 115° logical lens!)
            val score = hFovRad + (if (isStandalonePhysicalUw) 0.08f else 0f)
            if (score > bestScore) {
                bestScore = score
                bestConfig = SelectedUltraWideConfig(
                    cameraId = c.cameraId,
                    targetZoomRatio = targetZoom,
                    tanHalfH = effTanH,
                    tanHalfV = effTanV,
                    hFovRad = hFovRad,
                    vFovRad = vFovRad,
                    radialK1 = effK1,
                    sensorOrientation = c.sensorOrientation,
                    captureWidth = c.captureWidth,
                    captureHeight = c.captureHeight,
                    isDedicatedPhysicalUltraWide = isStandalonePhysicalUw,
                    label = label
                )
            }
        }
        return bestConfig
    }

    /**
     * Undistorts a normalized image coordinate `(uNorm, vNorm)` in `[0..1]` into a Head-Local
     * camera tangent plane `(tx, ty)` where the 3D camera ray is `normalize(tx, ty, -1)`.
     */
    fun pixelToUndistortedTangent(
        uNorm: Float,
        vNorm: Float,
        tanHalfH: Float,
        tanHalfV: Float,
        radialK1: Float,
        outTan: FloatArray
    ) {
        var u = (uNorm - 0.5f) * 2f * tanHalfH
        var v = (0.5f - vNorm) * 2f * tanHalfV
        if (abs(radialK1) > 1e-5f) {
            val r2 = (u * u + v * v).coerceAtMost(1.50f)
            val denom = (1f + radialK1 * r2).coerceIn(0.80f, 1.25f)
            u /= denom
            v /= denom
        }
        outTan[0] = u
        outTan[1] = v
    }

    /**
     * Ego-centric 1st-person Pose-to-Hand arm matcher.
     * Never blindly trusts PoseLandmarker's 3rd-person Left/Right anatomical labels (which flip
     * when viewing your own arms from a forehead camera!). Matches by 2D wrist proximity to
     * HandLandmarker wrists first, then spatial continuity / image side.
     *
     * Returns `Pair(leftArm, rightArm)`.
     */
    fun matchPoseArmsEgoCentric(
        poseArms: List<ObservedPoseArm>,
        leftHandU: Float?,
        leftHandV: Float?,
        rightHandU: Float?,
        rightHandV: Float?
    ): Pair<ObservedPoseArm?, ObservedPoseArm?> {
        val valid = poseArms.filter { arm ->
            arm.elbowVis >= 0.35f &&
                arm.wristVis >= 0.35f &&
                arm.wristU in 0.01f..0.99f &&
                arm.wristV in 0.01f..0.99f &&
                arm.elbowU in -0.08f..1.08f &&
                arm.elbowV in -0.08f..1.12f &&
                hypot2(arm.elbowU - arm.wristU, arm.elbowV - arm.wristV) in 0.045f..0.72f
        }
        if (valid.isEmpty()) return Pair(null, null)

        var matchedLeft: ObservedPoseArm? = null
        var matchedRight: ObservedPoseArm? = null
        val used = BooleanArray(valid.size)

        // 1. Direct proximity lock against live HandLandmarker wrists (strictly < 0.16 normalized dist)
        if (rightHandU != null && rightHandV != null) {
            var bestIdx = -1
            var bestD = 0.16f
            for (i in valid.indices) {
                val d = hypot2(valid[i].wristU - rightHandU, valid[i].wristV - rightHandV)
                if (d < bestD) {
                    bestD = d
                    bestIdx = i
                }
            }
            if (bestIdx >= 0) {
                matchedRight = valid[bestIdx]
                used[bestIdx] = true
            }
        }
        if (leftHandU != null && leftHandV != null) {
            var bestIdx = -1
            var bestD = 0.16f
            for (i in valid.indices) {
                if (used[i]) continue
                val d = hypot2(valid[i].wristU - leftHandU, valid[i].wristV - leftHandV)
                if (d < bestD) {
                    bestD = d
                    bestIdx = i
                }
            }
            if (bestIdx >= 0) {
                matchedLeft = valid[bestIdx]
                used[bestIdx] = true
            }
        }

        // 2. Remaining unmatched pose arms (e.g. when holding a Joy-Con or fingers hidden):
        //    assign cleanly by elbow origin side in 1st-person image (left half -> Left, right half -> Right)
        val remaining = valid.indices.filter { !used[it] }.map { valid[it] }
        if (remaining.size == 2 && matchedLeft == null && matchedRight == null) {
            val a = remaining[0]; val b = remaining[1]
            // Use elbow X (more stable than crossed wrists!) to separate left vs right arm
            if (a.elbowU <= b.elbowU) {
                matchedLeft = a; matchedRight = b
            } else {
                matchedLeft = b; matchedRight = a
            }
        } else {
            for (arm in remaining) {
                val anchorU = arm.elbowU * 0.65f + arm.wristU * 0.35f
                if (anchorU >= 0.50f && matchedRight == null) {
                    matchedRight = arm
                } else if (anchorU < 0.50f && matchedLeft == null) {
                    matchedLeft = arm
                } else if (matchedRight == null) {
                    matchedRight = arm
                } else if (matchedLeft == null) {
                    matchedLeft = arm
                }
            }
        }

        return Pair(matchedLeft, matchedRight)
    }

    /**
     * Solves exact 3D visual Elbow position by intersecting the calibrated 0.6× camera ray passing
     * through `(elbowU, elbowV)` with the exact forearm-length sphere `||E - W|| = forearmLen`
     * centered at the 3D wrist `W`!
     *
     * Guarantees:
     * - The 3D elbow lies directly on the user's REAL visually seen elbow line-of-sight
     * - Exact anatomical forearm length (`0.268 m`) is strictly preserved with zero rubber-arm stretch
     * - Disambiguates near/far sphere intersections cleanly using the biomechanical IK prior
     */
    fun solveVisualElbowOnRay(
        wristX: Float,
        wristY: Float,
        wristZ: Float,
        elbowU: Float,
        elbowV: Float,
        tanHalfH: Float,
        tanHalfV: Float,
        radialK1: Float,
        priorElbowX: Float,
        priorElbowY: Float,
        priorElbowZ: Float,
        forearmLen: Float = FOREARM_LEN_M
    ): FloatArray {
        val tan = FloatArray(2)
        pixelToUndistortedTangent(elbowU, elbowV, tanHalfH, tanHalfV, radialK1, tan)

        // Unit ray direction from camera/eye (0, 0, 0) through the visually observed elbow pixel
        val rLen = sqrt(tan[0] * tan[0] + tan[1] * tan[1] + 1f).coerceAtLeast(1e-4f)
        val dx = tan[0] / rLen
        val dy = tan[1] / rLen
        val dz = -1f / rLen

        // Quadratic for ||t * d - W||^2 = L^2  =>  t^2 - 2*(d·W)*t + (||W||^2 - L^2) = 0
        val b = dx * wristX + dy * wristY + dz * wristZ
        val w2 = wristX * wristX + wristY * wristY + wristZ * wristZ
        val c = w2 - forearmLen * forearmLen
        val disc = b * b - c

        var ex: Float
        var ey: Float
        var ez: Float

        if (disc >= 0f) {
            val sqrtDisc = sqrt(disc)
            val t1 = b - sqrtDisc
            val t2 = b + sqrtDisc

            val tChosen = when {
                t1 > 0.08f && t2 > 0.08f -> {
                    // Pick the intersection closest to the anatomically valid IK elbow prior
                    val e1x = dx * t1; val e1y = dy * t1; val e1z = dz * t1
                    val e2x = dx * t2; val e2y = dy * t2; val e2z = dz * t2
                    val d1 = dist3Sq(e1x, e1y, e1z, priorElbowX, priorElbowY, priorElbowZ)
                    val d2 = dist3Sq(e2x, e2y, e2z, priorElbowX, priorElbowY, priorElbowZ)
                    if (d1 <= d2) t1 else t2
                }
                t1 > 0.08f -> t1
                t2 > 0.08f -> t2
                else -> b.coerceAtLeast(0.10f)
            }
            ex = dx * tChosen
            ey = dy * tChosen
            ez = dz * tChosen
        } else {
            // Ray passed slightly outside the sphere: take closest point on ray and project onto sphere
            val tClosest = b.coerceAtLeast(0.10f)
            val cx = dx * tClosest
            val cy = dy * tClosest
            val cz = dz * tClosest
            val vx = cx - wristX
            val vy = cy - wristY
            val vz = cz - wristZ
            val vLen = sqrt(vx * vx + vy * vy + vz * vz).coerceAtLeast(1e-4f)
            ex = wristX + (vx / vLen) * forearmLen
            ey = wristY + (vy / vLen) * forearmLen
            ez = wristZ + (vz / vLen) * forearmLen
        }

        // Enforce exact forearm length cleanly
        val fx = ex - wristX
        val fy = ey - wristY
        val fz = ez - wristZ
        val fLen = sqrt(fx * fx + fy * fy + fz * fz).coerceAtLeast(1e-4f)
        return floatArrayOf(
            wristX + (fx / fLen) * forearmLen,
            wristY + (fy / fLen) * forearmLen,
            wristZ + (fz / fLen) * forearmLen
        )
    }

    /**
     * Estimates metric 3D distance & position from the full **26.8 cm Forearm** `(Elbow -> Wrist)`
     * using exact perspective projection equations + 3D foreshortening from `poseWorldLandmarks`:
     *
     *   `W_x = u_w * D_w,  W_y = v_w * D_w,  W_z = -D_w`
     *   `E_x = u_e * D_e,  E_y = v_e * D_e,  E_z = -D_e`
     *   with `D_e = D_w + dZ_forearm` (where `dZ_forearm = -worldForearmDz * L2`, positive when wrist
     *   is further forward than elbow!).
     *
     * Solving `||W - E||^2 = L2^2` analytically gives the EXACT metric depth `D_w` with a 26.8 cm
     * baseline (nearly 3× longer than the palm!) — rock-solid at both close and extended arm reach!
     */
    fun solveForearmPerspectiveDepth(
        arm: ObservedPoseArm,
        tanHalfH: Float,
        tanHalfV: Float,
        radialK1: Float,
        forearmLen: Float = FOREARM_LEN_M
    ): ForearmDepthEstimate? {
        val tanW = FloatArray(2)
        val tanE = FloatArray(2)
        pixelToUndistortedTangent(arm.wristU, arm.wristV, tanHalfH, tanHalfV, radialK1, tanW)
        pixelToUndistortedTangent(arm.elbowU, arm.elbowV, tanHalfH, tanHalfV, radialK1, tanE)

        val uw = tanW[0]; val vw = tanW[1]
        val ue = tanE[0]; val ve = tanE[1]

        // Known world forearm Z delta in OpenGL (-Z forward):
        // wristZ - elbowZ = worldForearmDz * L  =>  (-D_w) - (-D_e) = fz * L  =>  D_e = D_w + fz * L
        val fLen = sqrt(
            arm.worldForearmDx * arm.worldForearmDx +
                arm.worldForearmDy * arm.worldForearmDy +
                arm.worldForearmDz * arm.worldForearmDz
        ).coerceAtLeast(1e-4f)
        val fzUnit = (arm.worldForearmDz / fLen).coerceIn(-0.88f, 0.88f)
        val deltaD = fzUnit * forearmLen // Typically negative (elbow closer to camera than wrist: D_e < D_w!)

        // Express (W - E) as A * D_w + B:
        //   W_x - E_x = (uw - ue) * D_w - ue * deltaD
        //   W_y - E_y = (vw - ve) * D_w - ve * deltaD
        //   W_z - E_z = deltaD
        val ax = uw - ue
        val ay = vw - ve
        val bx = -ue * deltaD
        val by = -ve * deltaD

        val aCoeff = ax * ax + ay * ay
        // Require clean angular separation (> ~6° apparent forearm span) for high-confidence metric depth
        if (aCoeff < 0.012f) return null

        val bCoeff = 2f * (ax * bx + ay * by)
        val cCoeff = bx * bx + by * by + deltaD * deltaD - forearmLen * forearmLen
        val disc = bCoeff * bCoeff - 4f * aCoeff * cCoeff
        if (disc < 0f) return null

        val sqrtDisc = sqrt(disc)
        val d1 = (-bCoeff + sqrtDisc) / (2f * aCoeff)
        val d2 = (-bCoeff - sqrtDisc) / (2f * aCoeff)
        val wristD = when {
            d1 in 0.18f..0.98f -> d1
            d2 in 0.18f..0.98f -> d2
            else -> return null
        }
        val elbowD = (wristD + deltaD).coerceIn(0.10f, 0.90f)

        // Confidence scales smoothly with angular span & landmark visibility (drops when strongly foreshortened)
        val spanScore = (sqrt(aCoeff) / 0.42f).coerceIn(0.25f, 1.0f)
        val foreshortenScore = (1f - abs(fzUnit) * 0.75f).coerceIn(0.25f, 1.0f)
        val visScore = minOf(arm.elbowVis, arm.wristVis).coerceIn(0f, 1f)
        val confidence = (spanScore * foreshortenScore * visScore).coerceIn(0.15f, 0.95f)

        return ForearmDepthEstimate(
            wristX = uw * wristD,
            wristY = vw * wristD,
            wristDepthM = wristD,
            elbowX = ue * elbowD,
            elbowY = ve * elbowD,
            elbowDepthM = elbowD,
            confidence = confidence
        )
    }

    /**
     * Fuses rigid-palm PnP depth (`D_palm`, 9.4cm baseline) with Pose forearm perspective depth
     * (`D_arm`, 26.8cm baseline) cleanly using inverse-variance / confidence weighting, while
     * guarding against outlier disagreements.
     */
    fun fusePalmAndForearmDepth(
        palmDepthM: Float,
        forearmEstimate: ForearmDepthEstimate?
    ): Float {
        if (forearmEstimate == null || forearmEstimate.confidence < 0.25f) return palmDepthM
        val armD = forearmEstimate.wristDepthM
        val diff = abs(armD - palmDepthM)
        // If both agree within 22cm, fuse smoothly (arm baseline stabilizes medium/far Z jitter!)
        val agreement = (1f - (diff / 0.28f)).coerceIn(0f, 1f)
        val armWeight = (forearmEstimate.confidence * 0.42f * agreement).coerceIn(0f, 0.38f)
        return (palmDepthM * (1f - armWeight) + armD * armWeight).coerceIn(0.18f, 0.92f)
    }

    /**
     * Foreshortening-invariant 3D finger articulation & gesture result.
     * Separates true inter-phalangeal curling (PIP + DIP bend + inward tip-to-palm fold) from
     * whole-hand forward pitch/tilt so tilting an open hand toward the VR screen NEVER triggers
     * false FIST or false PINCH detections!
     */
    data class GestureClassification3D(
        val indexCurl: Float,
        val middleCurl: Float,
        val ringCurl: Float,
        val pinkyCurl: Float,
        val fistStrength: Float,
        val isFist: Boolean,
        val isForwardTiltedOpen: Boolean,
        val isValidPinch: Boolean,
        val gesture: HandGesture,
        val forwardTilt: Float = 0f
    )

    /**
     * Anti-Teleport & Expanding Local Re-Acquisition Gate Decision.
     * Prevents false detections from teleporting the arm/hand across the view, and when tracking is
     * briefly lost, searches tightly around the exact last known `(anchorU, anchorV)` first before
     * smoothly expanding the search radius!
     */
    data class AntiTeleportDecision(
        val accepted: Boolean,
        val isLocalReacquisition: Boolean,
        val activeSearchRadius: Float,
        val distanceMoved: Float
    )

    fun evaluateAntiTeleportGate(
        hasAnchor: Boolean,
        anchorU: Float,
        anchorV: Float,
        candU: Float,
        candV: Float,
        missingDurationSec: Float,
        pendingJumpHits: Int,
        confidence: Float
    ): AntiTeleportDecision {
        if (!hasAnchor) {
            return AntiTeleportDecision(
                accepted = true,
                isLocalReacquisition = false,
                activeSearchRadius = 1.0f,
                distanceMoved = 0f
            )
        }
        val dist = hypot2(candU - anchorU, candV - anchorV)

        // Actively locked: accept normal smooth motion immediately; reject sudden single-frame teleports
        // unless confirmed over >= 3 consecutive consistent frames!
        if (missingDurationSec <= 0.08f) {
            val maxNormalStep = 0.21f
            val accepted = dist <= maxNormalStep || pendingJumpHits >= 3
            return AntiTeleportDecision(
                accepted = accepted,
                isLocalReacquisition = false,
                activeSearchRadius = maxNormalStep,
                distanceMoved = dist
            )
        }

        // Recently lost: focus strictly on an expanding local circle centered where the arm disappeared!
        // 0.16 radius right after loss -> expands smoothly to 0.56 over ~1.4s -> opens fully after 2.0s.
        val localRadius = if (missingDurationSec >= 2.0f) {
            1.42f
        } else {
            (0.16f + missingDurationSec * 0.28f).coerceAtMost(0.58f)
        }

        if (dist <= localRadius) {
            return AntiTeleportDecision(
                accepted = true,
                isLocalReacquisition = true,
                activeSearchRadius = localRadius,
                distanceMoved = dist
            )
        }

        // Far-away candidate while still inside the local-search window: require sustained multi-frame proof
        // (prevents instant background-glitch teleports while still letting user move arm freely!)
        val requiredHits = if (confidence >= 0.85f) 3 else 4
        return AntiTeleportDecision(
            accepted = pendingJumpHits >= requiredHits,
            isLocalReacquisition = false,
            activeSearchRadius = localRadius,
            distanceMoved = dist
        )
    }

    /**
     * Classifies hand pose directly in 3D space using:
     * 1. True inter-phalangeal flexion angles (PIP + DIP)
     * 2. 3D tip-to-palm-center fold ratio
     * 3. **Forward-Reach Knuckle-Projection Ratio** along the palm's Wrist -> Middle MCP axis!
     *    Even when MediaPipe monocular Z collapses on a forward-tilted open hand (making tips appear
     *    closer in 2D/Z), open fingers STILL project *ahead* of the MCP knuckles rather than curling
     *    *behind/into* the palm interior like a genuine closed fist!
     */
    fun classifyHandGesture3D(
        joints3d: FloatArray,
        rawPinchSignal: Boolean,
        prevIsFist: Boolean = false
    ): GestureClassification3D {
        // Rigid palm center (average of Wrist 0 + MCPs 5, 9, 13, 17)
        val pcX = (joints3d[0] + joints3d[5 * 3] + joints3d[9 * 3] + joints3d[13 * 3] + joints3d[17 * 3]) * 0.20f
        val pcY = (joints3d[1] + joints3d[5 * 3 + 1] + joints3d[9 * 3 + 1] + joints3d[13 * 3 + 1] + joints3d[17 * 3 + 1]) * 0.20f
        val pcZ = (joints3d[2] + joints3d[5 * 3 + 2] + joints3d[9 * 3 + 2] + joints3d[13 * 3 + 2] + joints3d[17 * 3 + 2]) * 0.20f

        // Detect forward hand tilt (hand pointing away from camera along -Z):
        // Wrist (0) -> Middle MCP (9) pointing strongly along -Z causes severe 2D/Z fingertip compression!
        val ux = joints3d[9 * 3] - joints3d[0]
        val uy = joints3d[9 * 3 + 1] - joints3d[1]
        val uz = joints3d[9 * 3 + 2] - joints3d[2]
        val uLen = sqrt(ux * ux + uy * uy + uz * uz).coerceAtLeast(1e-4f)
        val palmAxisX = ux / uLen
        val palmAxisY = uy / uLen
        val palmAxisZ = uz / uLen
        val forwardTilt = (-palmAxisZ).coerceIn(0f, 1f) // 0 = upright, 1 = pointing dead forward away from camera

        val indexCurl = computeFingerCurl3D(joints3d, 5, 6, 7, 8, pcX, pcY, pcZ, palmAxisX, palmAxisY, palmAxisZ, forwardTilt)
        val middleCurl = computeFingerCurl3D(joints3d, 9, 10, 11, 12, pcX, pcY, pcZ, palmAxisX, palmAxisY, palmAxisZ, forwardTilt)
        val ringCurl = computeFingerCurl3D(joints3d, 13, 14, 15, 16, pcX, pcY, pcZ, palmAxisX, palmAxisY, palmAxisZ, forwardTilt)
        val pinkyCurl = computeFingerCurl3D(joints3d, 17, 18, 19, 20, pcX, pcY, pcZ, palmAxisX, palmAxisY, palmAxisZ, forwardTilt)

        // Check how far fingertips project AHEAD of their MCP knuckles along the wrist->knuckle axis:
        // Open hand (even Z-compressed forward-tilted!) has tips strictly ahead (+proj > 0.024m);
        // Closed fist folds fingertips BACK toward the wrist/palm (+proj <= 0.015m or negative!).
        val avgTipAhead = (
            tipForwardProj(joints3d, 5, 8, palmAxisX, palmAxisY, palmAxisZ) +
                tipForwardProj(joints3d, 9, 12, palmAxisX, palmAxisY, palmAxisZ) +
                tipForwardProj(joints3d, 13, 16, palmAxisX, palmAxisY, palmAxisZ) +
                tipForwardProj(joints3d, 17, 20, palmAxisX, palmAxisY, palmAxisZ)
            ) * 0.25f
        val palmLen = uLen.coerceIn(0.055f, 0.125f)
        val tipAheadRatio = avgTipAhead / palmLen // Open: ~0.40..1.05 (Z-compressed open: ~0.26..0.55); Fist: ~-0.30..+0.16!

        // Continuous fist strength: requires genuine 4-finger flexion AND inward fold (not just Z-shortening!)
        val avgFourCurl = (indexCurl + middleCurl + ringCurl + pinkyCurl) * 0.25f
        val minThreeCore = minOf(indexCurl, middleCurl, ringCurl)
        var fistStrength = (avgFourCurl * 0.68f + minThreeCore * 0.32f).coerceIn(0f, 1f)
        // If hand is pitched forward AND fingertips still sit clearly ahead of knuckles, dampen Z-collapse false fist!
        if (forwardTilt > 0.48f && tipAheadRatio > 0.26f) {
            val zCollapseDamp = ((tipAheadRatio - 0.26f) / 0.32f).coerceIn(0f, 0.58f)
            fistStrength *= (1f - zCollapseDamp)
        }

        // Strict hysteresis for FIST (guards against forward-tilt foreshortening)
        val forwardGuard = if (forwardTilt > 0.55f) 0.06f else 0f
        val engageThresh = 0.62f + forwardGuard
        val releaseThresh = 0.42f + forwardGuard * 0.5f
        val allFourCurledEnough = indexCurl > 0.46f && middleCurl > 0.50f && ringCurl > 0.50f && pinkyCurl > 0.44f
        val inwardThresh = if (forwardTilt > 0.52f) 0.22f else 0.34f
        val tipsTuckedInward = tipAheadRatio < inwardThresh
        val isFist = if (prevIsFist) {
            fistStrength > releaseThresh && middleCurl > 0.38f && ringCurl > 0.38f && tipAheadRatio < 0.38f
        } else {
            fistStrength > engageThresh && allFourCurledEnough && tipsTuckedInward
        }

        val isForwardTiltedOpen = forwardTilt > 0.48f &&
            !isFist &&
            tipAheadRatio > 0.24f &&
            avgFourCurl < 0.52f

        // Distinguish genuine PINCH from FIST & from foreshortened forward-tilted open hand
        val thumbTipDist = dist3(
            joints3d[4 * 3], joints3d[4 * 3 + 1], joints3d[4 * 3 + 2],
            joints3d[8 * 3], joints3d[8 * 3 + 1], joints3d[8 * 3 + 2]
        )
        val indexPipTipDist = dist3(
            joints3d[6 * 3], joints3d[6 * 3 + 1], joints3d[6 * 3 + 2],
            joints3d[8 * 3], joints3d[8 * 3 + 1], joints3d[8 * 3 + 2]
        )
        val true3dPinchClose = thumbTipDist < maxOf(0.036f, indexPipTipDist * 0.85f)
        val isValidPinch = rawPinchSignal && !isFist && (!isForwardTiltedOpen || true3dPinchClose)

        val gesture = when {
            isFist -> HandGesture.FIST
            isValidPinch -> HandGesture.PINCH
            indexCurl < 0.36f && middleCurl > 0.56f && ringCurl > 0.56f && pinkyCurl > 0.52f -> HandGesture.POINTING
            indexCurl < 0.36f && middleCurl < 0.38f && ringCurl > 0.56f && pinkyCurl > 0.52f -> HandGesture.PEACE_V
            isForwardTiltedOpen -> HandGesture.OPEN_PALM
            indexCurl < 0.38f && middleCurl < 0.38f && ringCurl < 0.40f && pinkyCurl < 0.44f -> HandGesture.OPEN_PALM
            else -> HandGesture.NONE
        }

        return GestureClassification3D(
            indexCurl = indexCurl,
            middleCurl = middleCurl,
            ringCurl = ringCurl,
            pinkyCurl = pinkyCurl,
            fistStrength = fistStrength,
            isFist = isFist,
            isForwardTiltedOpen = isForwardTiltedOpen,
            isValidPinch = isValidPinch,
            gesture = gesture,
            forwardTilt = forwardTilt
        )
    }

    /**
     * Hand Pose Estimator & Z-Collapse Reconstructor:
     * When the hand is pitched strongly forward (`isForwardTiltedOpen == true`), monocular depth
     * compression can make MediaPipe's raw finger bones look shortened/crumpled in 3D. This estimator
     * smoothly restores anatomical finger bone extension along each finger's MCP->PIP direction so the
     * rendered VR hand accurately looks open & forward-tilted!
     */
    fun reconstructEstimatedHandPose(
        localOffsets: FloatArray,
        cls: GestureClassification3D
    ): FloatArray {
        if (!cls.isForwardTiltedOpen || cls.isValidPinch || cls.isFist) return localOffsets
        val blend = ((cls.forwardTilt - 0.48f) / 0.40f).coerceIn(0f, 0.72f)
        if (blend < 0.05f) return localOffsets

        val out = localOffsets.copyOf()
        // Wrist -> Middle MCP defines the hand's clean forward plane axis
        var ax = out[9 * 3] - out[0]
        var ay = out[9 * 3 + 1] - out[1]
        var az = out[9 * 3 + 2] - out[2]
        val aLen = sqrt(ax * ax + ay * ay + az * az).coerceAtLeast(1e-4f)
        ax /= aLen; ay /= aLen; az /= aLen

        // Anatomical segment lengths (meters) for Index, Middle, Ring, Pinky
        val fingers = arrayOf(
            intArrayOf(5, 6, 7, 8),
            intArrayOf(9, 10, 11, 12),
            intArrayOf(13, 14, 15, 16),
            intArrayOf(17, 18, 19, 20)
        )
        val segLens = arrayOf(
            floatArrayOf(0.036f, 0.024f, 0.018f),
            floatArrayOf(0.040f, 0.026f, 0.019f),
            floatArrayOf(0.036f, 0.024f, 0.018f),
            floatArrayOf(0.028f, 0.019f, 0.015f)
        )

        for (f in fingers.indices) {
            val idx = fingers[f]
            val lens = segLens[f]
            val mcp = idx[0]; val pip = idx[1]; val dip = idx[2]; val tip = idx[3]
            val mx = out[mcp * 3]; val my = out[mcp * 3 + 1]; val mz = out[mcp * 3 + 2]
            // Blend finger axis with palm forward axis so Z-collapsed fingers extend cleanly straight forward
            var dx = (out[pip * 3] - mx) * 0.45f + ax * 0.036f * 0.55f
            var dy = (out[pip * 3 + 1] - my) * 0.45f + ay * 0.036f * 0.55f
            var dz = (out[pip * 3 + 2] - mz) * 0.45f + az * 0.036f * 0.55f
            val dLen = sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(1e-4f)
            dx /= dLen; dy /= dLen; dz /= dLen

            val ePipX = mx + dx * lens[0]; val ePipY = my + dy * lens[0]; val ePipZ = mz + dz * lens[0]
            val eDipX = ePipX + dx * lens[1]; val eDipY = ePipY + dy * lens[1]; val eDipZ = ePipZ + dz * lens[1]
            val eTipX = eDipX + dx * lens[2]; val eTipY = eDipY + dy * lens[2]; val eTipZ = eDipZ + dz * lens[2]

            out[pip * 3] += (ePipX - out[pip * 3]) * blend
            out[pip * 3 + 1] += (ePipY - out[pip * 3 + 1]) * blend
            out[pip * 3 + 2] += (ePipZ - out[pip * 3 + 2]) * blend

            out[dip * 3] += (eDipX - out[dip * 3]) * blend
            out[dip * 3 + 1] += (eDipY - out[dip * 3 + 1]) * blend
            out[dip * 3 + 2] += (eDipZ - out[dip * 3 + 2]) * blend

            out[tip * 3] += (eTipX - out[tip * 3]) * blend
            out[tip * 3 + 1] += (eTipY - out[tip * 3 + 1]) * blend
            out[tip * 3 + 2] += (eTipZ - out[tip * 3 + 2]) * blend
        }
        return out
    }

    private fun tipForwardProj(
        j: FloatArray,
        mcp: Int,
        tip: Int,
        ax: Float,
        ay: Float,
        az: Float
    ): Float {
        return (j[tip * 3] - j[mcp * 3]) * ax +
            (j[tip * 3 + 1] - j[mcp * 3 + 1]) * ay +
            (j[tip * 3 + 2] - j[mcp * 3 + 2]) * az
    }

    /**
     * Computes true 3D finger curl in `[0 = straight open .. 1 = tightly folded into palm]` using
     * inter-phalangeal 3D bone flexion angles (PIP + DIP), 3D tip-to-palm-center fold ratio, and
     * forward-reach knuckle projection (defeats monocular Z-compression when tilting hand forward!).
     */
    private fun computeFingerCurl3D(
        j: FloatArray,
        mcp: Int,
        pip: Int,
        dip: Int,
        tip: Int,
        palmCx: Float,
        palmCy: Float,
        palmCz: Float,
        palmAxisX: Float,
        palmAxisY: Float,
        palmAxisZ: Float,
        forwardTilt: Float
    ): Float {
        // 1. Inter-phalangeal 3D bend angles (PIP joint = angle(MCP->PIP, PIP->DIP), DIP joint = angle(PIP->DIP, DIP->TIP))
        val dotPip = unitDot3(j, mcp, pip, pip, dip)
        val dotDip = unitDot3(j, pip, dip, dip, tip)
        val pipFlexDeg = Math.toDegrees(kotlin.math.acos(dotPip.toDouble())).toFloat()
        val dipFlexDeg = Math.toDegrees(kotlin.math.acos(dotDip.toDouble())).toFloat()
        val angleCurl = (((pipFlexDeg * 0.62f + dipFlexDeg * 0.38f) - 18f) / 74f).coerceIn(0f, 1f)

        // 2. 3D Euclidean tip-to-palm-center ratio
        val dMcp = dist3(j[mcp * 3], j[mcp * 3 + 1], j[mcp * 3 + 2], palmCx, palmCy, palmCz).coerceAtLeast(0.025f)
        val dTip = dist3(j[tip * 3], j[tip * 3 + 1], j[tip * 3 + 2], palmCx, palmCy, palmCz)
        val reachRatio = dTip / dMcp
        val foldCurl = ((1.48f - reachRatio) / (1.48f - 0.88f)).coerceIn(0f, 1f)

        // 3. Chord-vs-arc straightness ratio: dist(MCP, TIP) / (L1 + L2 + L3)
        val l1 = dist3(j[mcp * 3], j[mcp * 3 + 1], j[mcp * 3 + 2], j[pip * 3], j[pip * 3 + 1], j[pip * 3 + 2])
        val l2 = dist3(j[pip * 3], j[pip * 3 + 1], j[pip * 3 + 2], j[dip * 3], j[dip * 3 + 1], j[dip * 3 + 2])
        val l3 = dist3(j[dip * 3], j[dip * 3 + 1], j[dip * 3 + 2], j[tip * 3], j[tip * 3 + 1], j[tip * 3 + 2])
        val arcLen = (l1 + l2 + l3).coerceAtLeast(0.02f)
        val chord = dist3(j[mcp * 3], j[mcp * 3 + 1], j[mcp * 3 + 2], j[tip * 3], j[tip * 3 + 1], j[tip * 3 + 2])
        val chordCurl = ((0.88f - (chord / arcLen)) / 0.44f).coerceIn(0f, 1f)

        // 4. Forward-reach projection ahead of MCP knuckle along palm axis:
        //    Even under severe monocular Z-compression, an open forward-tilted finger still projects > 0.30*arcLen ahead!
        val fwdProj = tipForwardProj(j, mcp, tip, palmAxisX, palmAxisY, palmAxisZ) / arcLen
        val projCurl = ((0.62f - fwdProj) / 0.85f).coerceIn(0f, 1f)

        val combined = if (forwardTilt > 0.48f) {
            angleCurl * 0.40f + chordCurl * 0.22f + projCurl * 0.24f + foldCurl * 0.14f
        } else {
            angleCurl * 0.42f + foldCurl * 0.30f + chordCurl * 0.16f + projCurl * 0.12f
        }
        return combined.coerceIn(0f, 1f)
    }

    /**
     * Pure Image-Driven 3D Arm Solver (ZERO Torso-Center Assumption!):
     *
     * Fuses:
     *  - `visualForearm`: pixel-exact straight beige/skin forearm traced directly in the 0.6× image
     *  - `poseArm`: MediaPipe `PoseLandmarker Full` 33-point visual elbow observation
     *
     * Projects the visually observed arm direction directly into 3D space at exact anatomical forearm
     * length (`0.268 m`) behind the 3D wrist, and places the shoulder naturally behind the REAL
     * visual elbow (never pulling the elbow artificially toward the center of the chest!).
     */
    fun solveImageDrivenArmPose(
        isRight: Boolean,
        wristX: Float,
        wristY: Float,
        wristZ: Float,
        tanHalfH: Float,
        tanHalfV: Float,
        radialK1: Float,
        visualForearm: VisualForearmObservation?,
        poseArm: ObservedPoseArm?,
        prevElbowX: Float?,
        prevElbowY: Float?,
        prevElbowZ: Float?,
        fallbackIk: BiomechanicalArmPose
    ): BiomechanicalArmPose {
        val hasVisual = visualForearm != null && visualForearm.confidence >= 0.28f
        val hasPose = poseArm != null && poseArm.elbowVis >= 0.38f

        if (!hasVisual && !hasPose) {
            return fallbackIk
        }

        // Fuse image-space elbow/base coordinates purely from real visual evidence (NO torso center!)
        val targetU: Float
        val targetV: Float
        val visualWeight: Float
        if (hasVisual && hasPose) {
            val vW = visualForearm.confidence * 1.25f
            val pW = poseArm.elbowVis
            val sumW = (vW + pW).coerceAtLeast(1e-4f)
            targetU = (visualForearm.baseU * vW + poseArm.elbowU * pW) / sumW
            targetV = (visualForearm.baseV * vW + poseArm.elbowV * pW) / sumW
            visualWeight = 0.96f
        } else if (hasVisual) {
            targetU = visualForearm.baseU
            targetV = visualForearm.baseV
            visualWeight = (0.72f + visualForearm.confidence * 0.26f).coerceIn(0.72f, 0.96f)
        } else {
            val pArm = poseArm ?: return fallbackIk
            targetU = pArm.elbowU
            targetV = pArm.elbowV
            visualWeight = ((pArm.elbowVis - 0.25f) / 0.55f).coerceIn(0.45f, 0.92f)
        }

        // Use previous real visual elbow (if tracked) to disambiguate the near/far sphere root
        // so continuity follows the REAL arm rather than pulling toward a chest-centered prior!
        val disambigX = prevElbowX ?: fallbackIk.elbowX
        val disambigY = prevElbowY ?: fallbackIk.elbowY
        val disambigZ = prevElbowZ ?: fallbackIk.elbowZ

        val visElbow = solveVisualElbowOnRay(
            wristX = wristX, wristY = wristY, wristZ = wristZ,
            elbowU = targetU, elbowV = targetV,
            tanHalfH = tanHalfH, tanHalfV = tanHalfV, radialK1 = radialK1,
            priorElbowX = disambigX, priorElbowY = disambigY, priorElbowZ = disambigZ,
            forearmLen = FOREARM_LEN_M
        )

        // Blend predominantly with the pure visual 3D elbow (up to 96% pure image-driven!)
        var ex = disambigX * (1f - visualWeight) + visElbow[0] * visualWeight
        var ey = disambigY * (1f - visualWeight) + visElbow[1] * visualWeight
        var ez = disambigZ * (1f - visualWeight) + visElbow[2] * visualWeight

        // Enforce exact forearm length from wrist -> elbow
        val fx = ex - wristX; val fy = ey - wristY; val fz = ez - wristZ
        val fLen = sqrt(fx * fx + fy * fy + fz * fz).coerceAtLeast(1e-4f)
        ex = wristX + (fx / fLen) * FOREARM_LEN_M
        ey = wristY + (fy / fLen) * FOREARM_LEN_M
        ez = wristZ + (fz / fLen) * FOREARM_LEN_M

        // Place shoulder naturally behind the REAL visual elbow (following the observed arm trajectory,
        // NOT anchored to center-of-torso!).
        val side = if (isRight) 1f else -1f
        val backDirX = (fx / fLen) * 0.45f + 0.14f * side
        val backDirY = (fy / fLen) * 0.25f + 0.58f
        val backDirZ = (fz / fLen) * 0.55f + 0.65f
        val bLen = sqrt(backDirX * backDirX + backDirY * backDirY + backDirZ * backDirZ).coerceAtLeast(1e-4f)
        val sx = ex + (backDirX / bLen) * UPPER_ARM_LEN_M
        val sy = ey + (backDirY / bLen) * UPPER_ARM_LEN_M
        val sz = ez + (backDirZ / bLen) * UPPER_ARM_LEN_M

        return BiomechanicalArmPose(
            shoulderX = sx, shoulderY = sy, shoulderZ = sz,
            elbowX = ex, elbowY = ey, elbowZ = ez,
            wristX = wristX, wristY = wristY, wristZ = wristZ
        )
    }

    private fun unitDot3(j: FloatArray, a1: Int, b1: Int, a2: Int, b2: Int): Float {
        val x1 = j[b1 * 3] - j[a1 * 3]
        val y1 = j[b1 * 3 + 1] - j[a1 * 3 + 1]
        val z1 = j[b1 * 3 + 2] - j[a1 * 3 + 2]
        val x2 = j[b2 * 3] - j[a2 * 3]
        val y2 = j[b2 * 3 + 1] - j[a2 * 3 + 1]
        val z2 = j[b2 * 3 + 2] - j[a2 * 3 + 2]
        val l1 = sqrt(x1 * x1 + y1 * y1 + z1 * z1).coerceAtLeast(1e-5f)
        val l2 = sqrt(x2 * x2 + y2 * y2 + z2 * z2).coerceAtLeast(1e-5f)
        return ((x1 * x2 + y1 * y2 + z1 * z2) / (l1 * l2)).coerceIn(-1f, 1f)
    }

    private fun dist3(x1: Float, y1: Float, z1: Float, x2: Float, y2: Float, z2: Float): Float {
        val dx = x2 - x1; val dy = y2 - y1; val dz = z2 - z1
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    private fun hypot2(dx: Float, dy: Float): Float = sqrt(dx * dx + dy * dy)

    private fun dist3Sq(x1: Float, y1: Float, z1: Float, x2: Float, y2: Float, z2: Float): Float {
        val dx = x2 - x1; val dy = y2 - y1; val dz = z2 - z1
        return dx * dx + dy * dy + dz * dz
    }
}
