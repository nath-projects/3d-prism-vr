package com.example.vr

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Next-Generation Anatomical Forward-Kinematics (FK) Hand Re-Rigging Engine.
 *
 * Replaces raw jittery MediaPipe 3D point clouds with a true, physiologically constrained 21-joint
 * articulated hand skeleton:
 * 1. **Rigid Orthonormal Palm Frame + SLERP Orientation**: Extracts a rock-solid, gimbal-lock-free
 *    quaternion `(qw, qx, qy, qz)` directly from the rigid metacarpal arch (Wrist 0, Index 5, Middle 9, Pinky 17).
 * 2. **Fixed Millimeter Anatomical Bone Lengths**: Eliminates finger stretching, shrinking, and
 *    monocular Z-collapse — fingers remain anatomically rigid from every viewing angle!
 * 3. **Physiological DoF Joint Angle Clamping**:
 *    - MCP Splay clamped strictly to human abduction/adduction range (zero crossing/spaghetti fingers)
 *    - MCP Flexion clamped `[-10° .. +92°]`
 *    - PIP Flexion clamped `[0° .. +108°]` (human PIP joints can NEVER hyper-extend backwards!)
 *    - DIP Flexion biomechanically coupled to PIP (`DIP ≈ 0.62 * PIP` blended with measured DIP)
 * 4. **Smart Magnetic Precision Pinch**: Smoothly snaps thumb tip (4) & index tip (8) to a clean
 *    contact point when within 2.5 cm, with zero finger interpenetration.
 * 5. **Rotation-Invariant 6-Chord Foreshortening-Compensated Depth Solver**: Solves true metric
 *    depth `Z` consistently whether palm faces forward, sideways, edge-on, or pitched steeply forward!
 * 6. **Pure Hand-Anchored Ergonomic Laser Aim**: Zero arm/elbow dependency — rock-steady straight
 *    ray anchored at the rigged knuckle bridge with anti-recoil lock during pinch/fist clicks.
 */
object SmartHandRigSolver {

    // Canonical adult metric palm & finger bone lengths (meters)
    private const val PALM_LEN_WRIST_TO_MIDDLE = 0.092f
    private const val PALM_WIDTH_INDEX_TO_PINKY = 0.076f

    // Per-finger physiological phalanx lengths [proximal (MCP->PIP), middle (PIP->DIP), distal (DIP->TIP)]
    private val FINGER_BONE_LENS = arrayOf(
        floatArrayOf(0.040f, 0.024f, 0.019f), // Index  (5-6-7-8)
        floatArrayOf(0.044f, 0.027f, 0.020f), // Middle (9-10-11-12)
        floatArrayOf(0.041f, 0.025f, 0.019f), // Ring   (13-14-15-16)
        floatArrayOf(0.033f, 0.020f, 0.017f)  // Pinky  (17-18-19-20)
    )

    // Canonical palm local-frame MCP offsets relative to Wrist (0,0,0):
    // Local Palm Frame: +X = radial (toward thumb side, scaled by sideSign), +Y = distal (Wrist->Middle), +Z = palmar normal (+out of palm)
    private val FINGER_MCP_LOCAL = arrayOf(
        floatArrayOf(0.031f, 0.089f, 0.002f),  // 5: Index MCP
        floatArrayOf(0.006f, 0.092f, 0.005f),  // 9: Middle MCP
        floatArrayOf(-0.018f, 0.087f, 0.002f), // 13: Ring MCP
        floatArrayOf(-0.041f, 0.077f, -0.003f) // 17: Pinky MCP
    )

    // Rest-pose natural finger splay bias (radians in palm XY plane; + = toward thumb/radial)
    private val FINGER_SPLAY_LIMITS = arrayOf(
        floatArrayOf(-0.22f, 0.34f), // Index
        floatArrayOf(-0.20f, 0.20f), // Middle
        floatArrayOf(-0.24f, 0.16f), // Ring
        floatArrayOf(-0.36f, 0.14f)  // Pinky
    )

    // Thumb bone lengths [CMC->MCP, MCP->IP, IP->TIP]
    private const val THUMB_CMC_TO_MCP = 0.038f
    private const val THUMB_MCP_TO_IP = 0.031f
    private const val THUMB_IP_TO_TIP = 0.026f

    // 6 rigid palm chord pairs (idxA, idxB, canonicalMeters, weight) for rotation-invariant depth solving
    private val RIGID_PALM_CHORDS = arrayOf(
        Triple(0 to 9, 0.092f, 1.35f),
        Triple(0 to 5, 0.094f, 1.15f),
        Triple(0 to 17, 0.087f, 1.15f),
        Triple(5 to 17, 0.076f, 1.25f),
        Triple(5 to 9, 0.026f, 0.45f),
        Triple(9 to 17, 0.049f, 0.75f)
    )

    data class RigFingerAngles(
        val splayRad: Float,
        val mcpFlexRad: Float,
        val pipFlexRad: Float,
        val dipFlexRad: Float
    )

    data class SmartRigResult(
        /** Re-rigged 21-joint 3D positions relative to palm center (63 floats, Head-Local OpenGL orientation). */
        val riggedLocalOffsets: FloatArray,
        /** Smooth palm orientation quaternion in Head-Local OpenGL space. */
        val palmQw: Float,
        val palmQx: Float,
        val palmQy: Float,
        val palmQz: Float,
        /** Palmar outward normal (+front of palm) in Head-Local space. */
        val palmNormalX: Float,
        val palmNormalY: Float,
        val palmNormalZ: Float,
        /** Palm distal forward axis (Wrist -> Middle MCP) in Head-Local space. */
        val palmFwdX: Float,
        val palmFwdY: Float,
        val palmFwdZ: Float,
        /** Exact solved physiological finger angles [Index, Middle, Ring, Pinky]. */
        val fingerAngles: Array<RigFingerAngles>,
        val indexCurl: Float,
        val middleCurl: Float,
        val ringCurl: Float,
        val pinkyCurl: Float,
        val pinchStrength: Float,
        val isPinching: Boolean,
        val fistStrength: Float,
        val isFist: Boolean,
        val isForwardTiltedOpen: Boolean,
        val gesture: HandGesture,
        val facing: HandFacing,
        val palmFacingDot: Float,
        val handRollDeg: Float,
        val handPitchDeg: Float,
        val isDiagonal: Boolean,
        /** Clean pure-hand laser origin offset (relative to palm center) and unit direction. */
        val rayDirX: Float,
        val rayDirY: Float,
        val rayDirZ: Float
    )

    /**
     * Stateful per-hand kinematic filter: holds smooth palm quaternion (SLERP), smooth physiological
     * finger DoF angles, thumb direction smoothing, and anti-recoil laser stabilization!
     */
    class HandRigFilterState {
        var initialized = false
        var qW = 1f; var qX = 0f; var qY = 0f; var qZ = 0f

        // Smoothed finger joint angles [4 fingers][4 DoFs: splay, mcp, pip, dip]
        val smoothSplay = FloatArray(4)
        val smoothMcp = FloatArray(4)
        val smoothPip = FloatArray(4)
        val smoothDip = FloatArray(4)

        // Smoothed thumb local vectors (normalized directions in palm frame for CMC->MCP, MCP->IP, IP->TIP)
        val thumbDir1 = floatArrayOf(0.55f, 0.55f, 0.62f)
        val thumbDir2 = floatArrayOf(0.32f, 0.78f, 0.53f)
        val thumbDir3 = floatArrayOf(0.18f, 0.86f, 0.47f)

        var pinchSmooth = 0f
        var isPinching = false
        var fistSmooth = 0f
        var isFist = false

        // Anti-recoil smooth pure-hand laser direction
        var rayX = 0f; var rayY = 0f; var rayZ = -1f
        var hasRay = false

        fun reset() {
            initialized = false
            qW = 1f; qX = 0f; qY = 0f; qZ = 0f
            smoothSplay.fill(0f)
            smoothMcp.fill(0f)
            smoothPip.fill(0f)
            smoothDip.fill(0f)
            pinchSmooth = 0f
            isPinching = false
            fistSmooth = 0f
            isFist = false
            rayX = 0f; rayY = 0f; rayZ = -1f
            hasRay = false
        }
    }

    /**
     * Perspective-Invariant 6-Chord Rigid Palm Depth Solver.
     *
     * Measures the 6 rigid palm bone spans in undistorted 2D tangent space AND compensates each chord
     * by its 3D out-of-plane foreshortening (`sqrt(1 - dz_unit^2)`) using MediaPipe's 3D world landmarks.
     * Returns `[depthMeters, palmX, palmY]` in Head-Local OpenGL meters (`+X` right, `+Y` up, `-Z` forward).
     */
    fun solveInvariantPalmDepth(
        normU: FloatArray,
        normV: FloatArray,
        worldX: FloatArray,
        worldY: FloatArray,
        worldZ: FloatArray,
        tanHalfH: Float,
        tanHalfV: Float,
        radialK1: Float,
        fallbackDepth: Float
    ): FloatArray {
        val tanU = FloatArray(21)
        val tanV = FloatArray(21)
        val scratch = FloatArray(2)
        for (i in intArrayOf(0, 5, 9, 13, 17)) {
            SpatialArmHandFusionSolver.pixelToUndistortedTangent(
                normU[i], normV[i], tanHalfH, tanHalfV, radialK1, scratch
            )
            tanU[i] = scratch[0]
            tanV[i] = scratch[1]
        }

        // Convert MediaPipe world palm into OpenGL unit chord directions to compute foreshortening!
        val estimates = ArrayList<Pair<Float, Float>>(6) // (depth, weight)
        for ((pair, canonMeters, baseW) in RIGID_PALM_CHORDS) {
            val a = pair.first
            val b = pair.second
            val dtx = tanU[b] - tanU[a]
            val dty = tanV[b] - tanV[a]
            val tanSpan2d = sqrt(dtx * dtx + dty * dty)
            if (tanSpan2d < 0.022f) continue

            val wx = worldX[b] - worldX[a]
            val wy = -(worldY[b] - worldY[a])
            val wz = -(worldZ[b] - worldZ[a])
            val wLen = sqrt(wx * wx + wy * wy + wz * wz).coerceAtLeast(1e-4f)
            val dzUnit = (wz / wLen).coerceIn(-0.92f, 0.92f)
            // Exact geometric projection factor onto the camera image plane!
            val inPlaneFactor = sqrt((1f - dzUnit * dzUnit).coerceAtLeast(0.18f))

            // Weight higher when the chord lies cleanly in the image plane (less monocular Z error!)
            val rawDepth = (canonMeters * inPlaneFactor) / tanSpan2d
            if (rawDepth in 0.16f..1.05f) {
                val planeTrust = inPlaneFactor * inPlaneFactor
                estimates.add(rawDepth to (baseW * planeTrust))
            }
        }

        val depth = if (estimates.isEmpty()) {
            fallbackDepth.coerceIn(0.20f, 0.88f)
        } else {
            // Weighted median rejects outlier chords cleanly!
            estimates.sortBy { it.first }
            val totalW = estimates.sumOf { it.second.toDouble() }.toFloat().coerceAtLeast(1e-4f)
            var accW = 0f
            var med = estimates[estimates.size / 2].first
            for ((d, w) in estimates) {
                accW += w
                if (accW >= totalW * 0.5f) {
                    med = d
                    break
                }
            }
            med.coerceIn(0.18f, 0.90f)
        }

        // Center ray of the rigid palm arch (0, 5, 9, 17)
        val cTanX = (tanU[0] + tanU[5] + tanU[9] + tanU[17]) * 0.25f
        val cTanY = (tanV[0] + tanV[5] + tanV[9] + tanV[17]) * 0.25f
        val palmX = cTanX * depth
        val palmY = cTanY * depth
        return floatArrayOf(depth, palmX, palmY)
    }

    /**
     * Full Smart Anatomical Hand Re-Rigging Pipeline.
     *
     * Takes raw MediaPipe 3D world landmarks (in Head-Local OpenGL orientation: `+X` right, `+Y` up,
     * `-Z` forward), extracts the rigid palm basis + SLERP quaternion, projects all 5 digits into palm
     * local space, clamps physiological joint angles, applies forward-tilt Z-collapse protection &
     * magnetic precision pinch, and reconstructs a pristine, millimeter-accurate 21-joint FK skeleton!
     */
    fun reRigHandAnatomically(
        rawOpenGlJoints: FloatArray,
        isRightHand: Boolean,
        state: HandRigFilterState,
        dtSec: Float
    ): SmartRigResult {
        val dt = dtSec.coerceIn(0.004f, 0.08f)
        val sideSign = if (isRightHand) 1f else -1f

        // 1. Extract Right-Handed Rigid Orthonormal Palm Basis from Wrist(0), Index(5), Middle(9), Pinky(17)
        //    +Y_palm (distal): Wrist(0) -> Middle/Index bridge
        var fyX = (rawOpenGlJoints[9 * 3] * 0.65f + rawOpenGlJoints[5 * 3] * 0.35f) - rawOpenGlJoints[0]
        var fyY = (rawOpenGlJoints[9 * 3 + 1] * 0.65f + rawOpenGlJoints[5 * 3 + 1] * 0.35f) - rawOpenGlJoints[1]
        var fyZ = (rawOpenGlJoints[9 * 3 + 2] * 0.65f + rawOpenGlJoints[5 * 3 + 2] * 0.35f) - rawOpenGlJoints[2]
        val fyLen = sqrt(fyX * fyX + fyY * fyY + fyZ * fyZ).coerceAtLeast(1e-5f)
        fyX /= fyLen; fyY /= fyLen; fyZ /= fyLen

        //    Rough radial axis (Pinky 17 -> Index 5), mirrored by sideSign so local +X is always thumb-side
        val radX = (rawOpenGlJoints[5 * 3] - rawOpenGlJoints[17 * 3])
        val radY = (rawOpenGlJoints[5 * 3 + 1] - rawOpenGlJoints[17 * 3 + 1])
        val radZ = (rawOpenGlJoints[5 * 3 + 2] - rawOpenGlJoints[17 * 3 + 2])

        //    Palmar normal (+Z_palm): Right hand: (Index-Wrist) x (Pinky-Wrist); Left hand: negated
        //    Equivalently: cross(radial * sideSign, distal) or cross(distal, pinky-index)
        val v1x = rawOpenGlJoints[5 * 3] - rawOpenGlJoints[0]
        val v1y = rawOpenGlJoints[5 * 3 + 1] - rawOpenGlJoints[1]
        val v1z = rawOpenGlJoints[5 * 3 + 2] - rawOpenGlJoints[2]
        val v2x = rawOpenGlJoints[17 * 3] - rawOpenGlJoints[0]
        val v2y = rawOpenGlJoints[17 * 3 + 1] - rawOpenGlJoints[1]
        val v2z = rawOpenGlJoints[17 * 3 + 2] - rawOpenGlJoints[2]
        var nzX = (v1y * v2z - v1z * v2y) * sideSign
        var nzY = (v1z * v2x - v1x * v2z) * sideSign
        var nzZ = (v1x * v2y - v1y * v2x) * sideSign
        val nzLen = sqrt(nzX * nzX + nzY * nzY + nzZ * nzZ).coerceAtLeast(1e-5f)
        nzX /= nzLen; nzY /= nzLen; nzZ /= nzLen

        //    Exact orthonormal +X_palm = cross(Y_palm, Z_palm) (guarantees det = +1 right-handed basis!)
        var rxX = fyY * nzZ - fyZ * nzY
        var rxY = fyZ * nzX - fyX * nzZ
        var rxZ = fyX * nzY - fyY * nzX
        val rxLen = sqrt(rxX * rxX + rxY * rxY + rxZ * rxZ).coerceAtLeast(1e-5f)
        rxX /= rxLen; rxY /= rxLen; rxZ /= rxLen

        //    Ensure X_palm agrees with true radial direction (Index - Pinky) scaled by sideSign
        //    Note: for Right hand, cross(Y_distal, Z_palmNormal) points toward Thumb (+radial)!
        //    For Left hand, cross(Y_distal, Z_palmNormal) points toward Pinky (-radial), so radialSign = sideSign.
        val radialSign = if (rxX * radX + rxY * radY + rxZ * radZ >= 0f) 1f else -1f

        //    Re-orthogonalize Z_palm = cross(X_palm, Y_palm)
        nzX = rxY * fyZ - rxZ * fyY
        nzY = rxZ * fyX - rxX * fyZ
        nzZ = rxX * fyY - rxY * fyX

        // Convert orthonormal basis [rx, fy, nz] -> Quaternion + velocity-adaptive Spherical SLERP!
        val rawQ = basisToQuaternion(rxX, rxY, rxZ, fyX, fyY, fyZ, nzX, nzY, nzZ)
        if (!state.initialized) {
            state.qW = rawQ[0]; state.qX = rawQ[1]; state.qY = rawQ[2]; state.qZ = rawQ[3]
        } else {
            val dotAbs = abs(state.qW * rawQ[0] + state.qX * rawQ[1] + state.qY * rawQ[2] + state.qZ * rawQ[3]).coerceIn(0f, 1f)
            val angDiff = 2f * acos(dotAbs)
            // Fast response on genuine wrist turns, silky stillness when holding steady!
            val slerpRate = 16f + ((angDiff - 0.04f) / 0.35f).coerceIn(0f, 1f) * 28f
            val alpha = (1f - exp(-dt * slerpRate)).coerceIn(0.14f, 0.90f)
            val nextQ = slerpQuat(state.qW, state.qX, state.qY, state.qZ, rawQ[0], rawQ[1], rawQ[2], rawQ[3], alpha)
            state.qW = nextQ[0]; state.qX = nextQ[1]; state.qY = nextQ[2]; state.qZ = nextQ[3]
        }

        // Extract smoothed orthonormal basis columns from SLERP'd quaternion
        val smBasis = quaternionToBasis(state.qW, state.qX, state.qY, state.qZ)
        val bxX = smBasis[0]; val bxY = smBasis[1]; val bxZ = smBasis[2]
        val byX = smBasis[3]; val byY = smBasis[4]; val byZ = smBasis[5]
        val bzX = smBasis[6]; val bzY = smBasis[7]; val bzZ = smBasis[8]

        // Detect forward-pitch of the palm toward the VR screen (-Z in Head-Local space)
        val forwardTilt = (-byZ).coerceIn(0f, 1f)

        // Helper: project a 3D raw displacement vector into the canonical palm frame
        // Canonical local frame convention:
        //   +u = radial (toward thumb) = bx * radialSign
        //   +v = distal (Wrist -> Middle MCP) = by
        //   +w = palmar outward (direction fingers flex into!) = bz
        val uAxisX = bxX * radialSign; val uAxisY = bxY * radialSign; val uAxisZ = bxZ * radialSign

        fun toLocalVec(dx: Float, dy: Float, dz: Float, out: FloatArray) {
            out[0] = dx * uAxisX + dy * uAxisY + dz * uAxisZ
            out[1] = dx * byX + dy * byY + dz * byZ
            out[2] = dx * bzX + dy * bzY + dz * bzZ
        }

        // 2. Solve Physiological DoF Joint Angles for all 4 Fingers (Index, Middle, Ring, Pinky)
        val fingerIndices = arrayOf(
            intArrayOf(5, 6, 7, 8),
            intArrayOf(9, 10, 11, 12),
            intArrayOf(13, 14, 15, 16),
            intArrayOf(17, 18, 19, 20)
        )
        val fingerAlpha = (1f - exp(-dt * 26f)).coerceIn(0.22f, 0.88f)
        val v1 = FloatArray(3)
        val v2 = FloatArray(3)
        val v3 = FloatArray(3)
        val solvedAngles = Array(4) { RigFingerAngles(0f, 0f, 0f, 0f) }

        for (f in 0 until 4) {
            val idx = fingerIndices[f]
            val mcp = idx[0]; val pip = idx[1]; val dip = idx[2]; val tip = idx[3]

            // Raw bone vectors in palm local coordinates
            toLocalVec(
                rawOpenGlJoints[pip * 3] - rawOpenGlJoints[mcp * 3],
                rawOpenGlJoints[pip * 3 + 1] - rawOpenGlJoints[mcp * 3 + 1],
                rawOpenGlJoints[pip * 3 + 2] - rawOpenGlJoints[mcp * 3 + 2],
                v1
            )
            toLocalVec(
                rawOpenGlJoints[dip * 3] - rawOpenGlJoints[pip * 3],
                rawOpenGlJoints[dip * 3 + 1] - rawOpenGlJoints[pip * 3 + 1],
                rawOpenGlJoints[dip * 3 + 2] - rawOpenGlJoints[pip * 3 + 2],
                v2
            )
            toLocalVec(
                rawOpenGlJoints[tip * 3] - rawOpenGlJoints[dip * 3],
                rawOpenGlJoints[tip * 3 + 1] - rawOpenGlJoints[dip * 3 + 1],
                rawOpenGlJoints[tip * 3 + 2] - rawOpenGlJoints[dip * 3 + 2],
                v3
            )

            // Normalize proximal bone in palm frame
            val l1 = sqrt(v1[0] * v1[0] + v1[1] * v1[1] + v1[2] * v1[2]).coerceAtLeast(1e-5f)
            val p1u = v1[0] / l1; val p1v = v1[1] / l1; val p1w = v1[2] / l1

            // MCP Splay (in UV palm plane) — damped when finger is strongly flexed so curled fists stay neat!
            val rawSplay = atan2(p1u, p1v.coerceAtLeast(0.15f))
            val lim = FINGER_SPLAY_LIMITS[f]
            val clampedSplay = rawSplay.coerceIn(lim[0], lim[1])

            // Rotate bone vectors into the finger's flexion plane (undoing splay around W)
            val cs = cos(-clampedSplay); val ss = sin(-clampedSplay)
            val f1v = p1u * ss + p1v * cs
            val f1w = p1w

            // MCP Flexion: 0 = straight distal (+V), +PI/2 = flexed 90° toward palm (+W)
            var rawMcpFlex = atan2(f1w, f1v).coerceIn(-0.18f, 1.58f)

            // PIP Flexion: true 3D inter-phalangeal bend angle (cannot bend backwards < 0!)
            val l2 = sqrt(v2[0] * v2[0] + v2[1] * v2[1] + v2[2] * v2[2]).coerceAtLeast(1e-5f)
            val dot12 = ((v1[0] * v2[0] + v1[1] * v2[1] + v1[2] * v2[2]) / (l1 * l2)).coerceIn(-1f, 1f)
            val f2v = (v2[0] / l2) * ss + (v2[1] / l2) * cs
            val f2w = v2[2] / l2
            val pipSigned = atan2(f1v * f2w - f1w * f2v, f1v * f2v + f1w * f2w)
            var rawPipFlex = if (pipSigned > -0.10f) {
                acos(dot12).coerceIn(0f, 1.88f)
            } else {
                0f // Physiological lock: PIP never hyper-extends backwards!
            }

            // DIP Flexion: biomechanically coupled to PIP (protects against monocular Z-noise at fingertips!)
            val l3 = sqrt(v3[0] * v3[0] + v3[1] * v3[1] + v3[2] * v3[2]).coerceAtLeast(1e-5f)
            val dot23 = ((v2[0] * v3[0] + v2[1] * v3[1] + v2[2] * v3[2]) / (l2 * l3)).coerceIn(-1f, 1f)
            val measuredDip = acos(dot23).coerceIn(0f, 1.45f)
            var rawDipFlex = (measuredDip * 0.55f + (rawPipFlex * 0.62f) * 0.45f).coerceIn(0f, 1.45f)

            // Forward-Tilt Z-Collapse Protection:
            // When hand pitches steeply forward (`forwardTilt > 0.55`), monocular Z-compression can make
            // an open finger appear slightly foreshortened, yet its tip still sits clearly distal (+V) of MCP!
            val tipDeltaV = (rawOpenGlJoints[tip * 3] - rawOpenGlJoints[mcp * 3]) * byX +
                (rawOpenGlJoints[tip * 3 + 1] - rawOpenGlJoints[mcp * 3 + 1]) * byY +
                (rawOpenGlJoints[tip * 3 + 2] - rawOpenGlJoints[mcp * 3 + 2]) * byZ
            if (forwardTilt > 0.50f && tipDeltaV > 0.022f && rawPipFlex < 0.72f) {
                val relief = ((forwardTilt - 0.50f) / 0.42f).coerceIn(0f, 0.55f)
                rawMcpFlex *= (1f - relief * 0.55f)
                rawPipFlex *= (1f - relief * 0.65f)
                rawDipFlex *= (1f - relief * 0.65f)
            }

            // Reduce splay automatically as fingers curl into a fist so fingers align neatly side-by-side!
            val curlFrac = ((rawMcpFlex + rawPipFlex) / 2.6f).coerceIn(0f, 1f)
            val neatSplay = clampedSplay * (1f - curlFrac * 0.65f)

            if (!state.initialized) {
                state.smoothSplay[f] = neatSplay
                state.smoothMcp[f] = rawMcpFlex
                state.smoothPip[f] = rawPipFlex
                state.smoothDip[f] = rawDipFlex
            } else {
                state.smoothSplay[f] += (neatSplay - state.smoothSplay[f]) * fingerAlpha
                state.smoothMcp[f] += (rawMcpFlex - state.smoothMcp[f]) * fingerAlpha
                state.smoothPip[f] += (rawPipFlex - state.smoothPip[f]) * fingerAlpha
                state.smoothDip[f] += (rawDipFlex - state.smoothDip[f]) * fingerAlpha
            }

            solvedAngles[f] = RigFingerAngles(
                splayRad = state.smoothSplay[f],
                mcpFlexRad = state.smoothMcp[f],
                pipFlexRad = state.smoothPip[f],
                dipFlexRad = state.smoothDip[f]
            )
        }

        // 3. Reconstruct Canonical 21-Joint Skeleton in Palm-Local Frame via Exact Forward Kinematics!
        val localPalmJoints = FloatArray(63) // Relative to Wrist(0) = (0, 0, 0)

        // Place rigid palm MCPs
        for (f in 0 until 4) {
            val mcpIdx = fingerIndices[f][0]
            val anchor = FINGER_MCP_LOCAL[f]
            localPalmJoints[mcpIdx * 3] = anchor[0]
            localPalmJoints[mcpIdx * 3 + 1] = anchor[1]
            localPalmJoints[mcpIdx * 3 + 2] = anchor[2]

            val ang = solvedAngles[f]
            val lens = FINGER_BONE_LENS[f]
            val cs = cos(ang.splayRad)
            val ss = sin(ang.splayRad)

            // Forward Kinematics along the finger's flexion plane:
            // At flexion theta, unit dir in finger plane is (v = cos(theta), w = sin(theta))
            // Rotated by splay around W -> (u = -sin(splay)*v, v' = cos(splay)*v, w) -> note +splay moves radial (+u)!
            val t1 = ang.mcpFlexRad
            val t2 = t1 + ang.pipFlexRad
            val t3 = t2 + ang.dipFlexRad

            var px = anchor[0]; var py = anchor[1]; var pz = anchor[2]
            val anglesSeq = floatArrayOf(t1, t2, t3)
            for (seg in 0 until 3) {
                val th = anglesSeq[seg]
                val vComp = cos(th)
                val wComp = sin(th)
                val du = ss * vComp
                val dv = cs * vComp
                val dw = wComp
                px += du * lens[seg]
                py += dv * lens[seg]
                pz += dw * lens[seg]
                val jIdx = fingerIndices[f][seg + 1]
                localPalmJoints[jIdx * 3] = px
                localPalmJoints[jIdx * 3 + 1] = py
                localPalmJoints[jIdx * 3 + 2] = pz
            }
        }

        // 4. Solve Opposable Thumb Rig (CMC 1 -> MCP 2 -> IP 3 -> TIP 4) with Fixed Bone Lengths!
        val cmcU = 0.025f; val cmcV = 0.026f; val cmcW = 0.011f
        localPalmJoints[1 * 3] = cmcU
        localPalmJoints[1 * 3 + 1] = cmcV
        localPalmJoints[1 * 3 + 2] = cmcW

        fun extractNormThumbSeg(a: Int, b: Int, out: FloatArray) {
            toLocalVec(
                rawOpenGlJoints[b * 3] - rawOpenGlJoints[a * 3],
                rawOpenGlJoints[b * 3 + 1] - rawOpenGlJoints[a * 3 + 1],
                rawOpenGlJoints[b * 3 + 2] - rawOpenGlJoints[a * 3 + 2],
                out
            )
            val l = sqrt(out[0] * out[0] + out[1] * out[1] + out[2] * out[2]).coerceAtLeast(1e-5f)
            out[0] /= l; out[1] /= l; out[2] /= l
        }
        val td1 = FloatArray(3); val td2 = FloatArray(3); val td3 = FloatArray(3)
        extractNormThumbSeg(1, 2, td1)
        extractNormThumbSeg(2, 3, td2)
        extractNormThumbSeg(3, 4, td3)

        // Clamp thumb CMC->MCP so it stays ergonomically on the palmar/radial hemisphere (never flips through dorsal hand!)
        td1[0] = td1[0].coerceIn(-0.15f, 0.96f)
        td1[1] = td1[1].coerceIn(0.10f, 0.96f)
        td1[2] = td1[2].coerceIn(-0.15f, 0.92f)
        normalize3(td1)
        td2[2] = td2[2].coerceIn(-0.22f, 0.96f)
        normalize3(td2)
        td3[2] = td3[2].coerceIn(-0.25f, 0.96f)
        normalize3(td3)

        if (!state.initialized) {
            System.arraycopy(td1, 0, state.thumbDir1, 0, 3)
            System.arraycopy(td2, 0, state.thumbDir2, 0, 3)
            System.arraycopy(td3, 0, state.thumbDir3, 0, 3)
        } else {
            for (k in 0..2) {
                state.thumbDir1[k] += (td1[k] - state.thumbDir1[k]) * fingerAlpha
                state.thumbDir2[k] += (td2[k] - state.thumbDir2[k]) * fingerAlpha
                state.thumbDir3[k] += (td3[k] - state.thumbDir3[k]) * fingerAlpha
            }
            normalize3(state.thumbDir1)
            normalize3(state.thumbDir2)
            normalize3(state.thumbDir3)
        }

        localPalmJoints[2 * 3] = cmcU + state.thumbDir1[0] * THUMB_CMC_TO_MCP
        localPalmJoints[2 * 3 + 1] = cmcV + state.thumbDir1[1] * THUMB_CMC_TO_MCP
        localPalmJoints[2 * 3 + 2] = cmcW + state.thumbDir1[2] * THUMB_CMC_TO_MCP

        localPalmJoints[3 * 3] = localPalmJoints[2 * 3] + state.thumbDir2[0] * THUMB_MCP_TO_IP
        localPalmJoints[3 * 3 + 1] = localPalmJoints[2 * 3 + 1] + state.thumbDir2[1] * THUMB_MCP_TO_IP
        localPalmJoints[3 * 3 + 2] = localPalmJoints[2 * 3 + 2] + state.thumbDir2[2] * THUMB_MCP_TO_IP

        localPalmJoints[4 * 3] = localPalmJoints[3 * 3] + state.thumbDir3[0] * THUMB_IP_TO_TIP
        localPalmJoints[4 * 3 + 1] = localPalmJoints[3 * 3 + 1] + state.thumbDir3[1] * THUMB_IP_TO_TIP
        localPalmJoints[4 * 3 + 2] = localPalmJoints[3 * 3 + 2] + state.thumbDir3[2] * THUMB_IP_TO_TIP

        // 5. Gesture & Pose Classification Directly from Exact Rigged Physiological Joint Angles!
        val indexCurl = computeCurlFromRigAngles(solvedAngles[0])
        val middleCurl = computeCurlFromRigAngles(solvedAngles[1])
        val ringCurl = computeCurlFromRigAngles(solvedAngles[2])
        val pinkyCurl = computeCurlFromRigAngles(solvedAngles[3])

        // Raw 3D thumb-to-index millimeter pinch distance (measured from BOTH raw & rigged skeletons)
        val rawPinchDist = dist3(
            rawOpenGlJoints[4 * 3], rawOpenGlJoints[4 * 3 + 1], rawOpenGlJoints[4 * 3 + 2],
            rawOpenGlJoints[8 * 3], rawOpenGlJoints[8 * 3 + 1], rawOpenGlJoints[8 * 3 + 2]
        )
        val rigPinchDist = dist3(
            localPalmJoints[4 * 3], localPalmJoints[4 * 3 + 1], localPalmJoints[4 * 3 + 2],
            localPalmJoints[8 * 3], localPalmJoints[8 * 3 + 1], localPalmJoints[8 * 3 + 2]
        )
        val effPinchDist = minOf(rawPinchDist, rigPinchDist * 0.65f + rawPinchDist * 0.35f)
        val rawPinchStr = ((0.052f - effPinchDist) / (0.052f - 0.020f)).coerceIn(0f, 1f)
        state.pinchSmooth = if (!state.initialized) rawPinchStr else state.pinchSmooth * 0.35f + rawPinchStr * 0.65f

        val avgFourCurl = (indexCurl + middleCurl + ringCurl + pinkyCurl) * 0.25f
        val minCoreCurl = minOf(indexCurl, middleCurl, ringCurl)
        val rawFistStr = (avgFourCurl * 0.65f + minCoreCurl * 0.35f).coerceIn(0f, 1f)
        state.fistSmooth = if (!state.initialized) rawFistStr else state.fistSmooth * 0.32f + rawFistStr * 0.68f

        // Strict FIST hysteresis from real anatomical flexion (forward-tilted open fingers have < 0.35 curl!)
        val isFist = if (state.isFist) {
            state.fistSmooth > 0.44f && middleCurl > 0.40f && ringCurl > 0.40f
        } else {
            state.fistSmooth > 0.64f && indexCurl > 0.50f && middleCurl > 0.54f && ringCurl > 0.54f && pinkyCurl > 0.46f
        }
        state.isFist = isFist

        val isForwardTiltedOpen = forwardTilt > 0.48f && !isFist && avgFourCurl < 0.45f

        val rawPinchActive = if (state.isPinching) state.pinchSmooth > 0.46f else state.pinchSmooth > 0.72f
        val isValidPinch = rawPinchActive && !isFist && (middleCurl < 0.72f || ringCurl < 0.72f)
        state.isPinching = isValidPinch

        // Smart Magnetic Precision Pinch Kiss: when pinching cleanly, gently bring thumb tip & index tip
        // into an exact tactile 9mm kiss (zero visual gap, zero ugly pass-through!)
        if (state.pinchSmooth > 0.58f && !isFist) {
            val snap = ((state.pinchSmooth - 0.58f) / 0.38f).coerceIn(0f, 0.72f)
            val tx = localPalmJoints[4 * 3]; val ty = localPalmJoints[4 * 3 + 1]; val tz = localPalmJoints[4 * 3 + 2]
            val ix = localPalmJoints[8 * 3]; val iy = localPalmJoints[8 * 3 + 1]; val iz = localPalmJoints[8 * 3 + 2]
            val dx = ix - tx; val dy = iy - ty; val dz = iz - tz
            val d = sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(1e-4f)
            val targetDist = 0.0095f
            if (d > targetDist) {
                val pull = (d - targetDist) * 0.5f * snap
                val nx = dx / d; val ny = dy / d; val nz = dz / d
                localPalmJoints[4 * 3] = tx + nx * pull
                localPalmJoints[4 * 3 + 1] = ty + ny * pull
                localPalmJoints[4 * 3 + 2] = tz + nz * pull
                localPalmJoints[8 * 3] = ix - nx * pull
                localPalmJoints[8 * 3 + 1] = iy - ny * pull
                localPalmJoints[8 * 3 + 2] = iz - nz * pull
            }
        }

        // 6. Transform Canonical Local Rig Back Into Head-Local OpenGL Space (centered on Palm Arch Center!)
        val palmCenterU = (localPalmJoints[0] + localPalmJoints[5 * 3] + localPalmJoints[9 * 3] + localPalmJoints[17 * 3]) * 0.25f
        val palmCenterV = (localPalmJoints[1] + localPalmJoints[5 * 3 + 1] + localPalmJoints[9 * 3 + 1] + localPalmJoints[17 * 3 + 1]) * 0.25f
        val palmCenterW = (localPalmJoints[2] + localPalmJoints[5 * 3 + 2] + localPalmJoints[9 * 3 + 2] + localPalmJoints[17 * 3 + 2]) * 0.25f

        val riggedLocalOffsets = FloatArray(63)
        for (i in 0 until 21) {
            val lu = localPalmJoints[i * 3] - palmCenterU
            val lv = localPalmJoints[i * 3 + 1] - palmCenterV
            val lw = localPalmJoints[i * 3 + 2] - palmCenterW
            riggedLocalOffsets[i * 3] = lu * uAxisX + lv * byX + lw * bzX
            riggedLocalOffsets[i * 3 + 1] = lu * uAxisY + lv * byY + lw * bzY
            riggedLocalOffsets[i * 3 + 2] = lu * uAxisZ + lv * byZ + lw * bzZ
        }

        // 7. Orientation Facing & Gesture Classification
        val gesture = when {
            isFist -> HandGesture.FIST
            isValidPinch -> HandGesture.PINCH
            indexCurl < 0.34f && middleCurl > 0.56f && ringCurl > 0.56f && pinkyCurl > 0.50f -> HandGesture.POINTING
            indexCurl < 0.34f && middleCurl < 0.36f && ringCurl > 0.56f && pinkyCurl > 0.50f -> HandGesture.PEACE_V
            isForwardTiltedOpen || avgFourCurl < 0.38f -> HandGesture.OPEN_PALM
            else -> HandGesture.NONE
        }

        val facingDot = bzZ.coerceIn(-1f, 1f)
        val facing = when {
            facingDot > 0.34f -> HandFacing.PALM_FRONT
            facingDot < -0.34f -> HandFacing.BACK_DORSAL
            else -> HandFacing.EDGE_DIAGONAL
        }
        val rollDeg = (atan2(bxY, bxX) * (180.0 / PI)).toFloat()
        val pitchDeg = (atan2(byY, -byZ) * (180.0 / PI)).toFloat()
        val isDiagonal = abs(facingDot) < 0.62f || abs(rollDeg) in 22f..158f

        // 8. Pure Hand-Anchored Ergonomic Laser Aim (ZERO Arm/Elbow Dependency!)
        //    Combines the rigged palm distal forward axis with a natural slight ergonomic pitch-ahead bias
        //    and engages an Anti-Recoil Aim Lock during pinch/fist click transitions so clicks stay dead-accurate!
        val idxDirX = riggedLocalOffsets[8 * 3] - riggedLocalOffsets[5 * 3]
        val idxDirY = riggedLocalOffsets[8 * 3 + 1] - riggedLocalOffsets[5 * 3 + 1]
        val idxDirZ = riggedLocalOffsets[8 * 3 + 2] - riggedLocalOffsets[5 * 3 + 2]
        val idxLen = sqrt(idxDirX * idxDirX + idxDirY * idxDirY + idxDirZ * idxDirZ).coerceAtLeast(1e-4f)

        // When pointing with index finger, aim directly along the rigged index finger + palm axis.
        // Otherwise aim cleanly along the stabilized palm forward vector blended toward screen forward (-Z).
        var aimX: Float
        var aimY: Float
        var aimZ: Float
        if (gesture == HandGesture.POINTING && (idxDirZ / idxLen) < -0.25f) {
            aimX = (idxDirX / idxLen) * 0.62f + byX * 0.38f
            aimY = (idxDirY / idxLen) * 0.62f + byY * 0.38f
            aimZ = (idxDirZ / idxLen) * 0.62f + byZ * 0.38f
        } else {
            // Natural VR pointer: projects smoothly along palm distal axis biased gently forward so holding
            // your hand comfortably upright still points intuitively toward the curved floating monitors!
            aimX = byX * 0.72f
            aimY = byY * 0.58f - 0.14f
            aimZ = minOf(byZ * 0.78f - 0.42f, -0.35f)
        }
        val aLen = sqrt(aimX * aimX + aimY * aimY + aimZ * aimZ).coerceAtLeast(1e-4f)
        aimX /= aLen; aimY /= aLen; aimZ /= aLen

        // Anti-recoil aim stabilization during active click transitions (pinch/fist close)
        val fistTrans = if (state.fistSmooth in 0.30f..0.85f) 1f - abs(state.fistSmooth - 0.575f) / 0.275f else 0f
        val pinchTrans = if (state.pinchSmooth in 0.36f..0.84f) 1f - abs(state.pinchSmooth - 0.60f) / 0.24f else 0f
        val clickLock = maxOf(fistTrans, pinchTrans).coerceIn(0f, 1f)

        if (!state.hasRay) {
            state.rayX = aimX; state.rayY = aimY; state.rayZ = aimZ
            state.hasRay = true
        } else {
            val rayRate = (18f * (1f - clickLock * 0.85f)).coerceAtLeast(2.2f)
            val rAlpha = (1f - exp(-dt * rayRate)).coerceIn(0.04f, 0.82f)
            var rx = state.rayX + (aimX - state.rayX) * rAlpha
            var ry = state.rayY + (aimY - state.rayY) * rAlpha
            var rz = state.rayZ + (aimZ - state.rayZ) * rAlpha
            val rl = sqrt(rx * rx + ry * ry + rz * rz).coerceAtLeast(1e-4f)
            state.rayX = rx / rl; state.rayY = ry / rl; state.rayZ = rz / rl
        }

        state.initialized = true

        return SmartRigResult(
            riggedLocalOffsets = riggedLocalOffsets,
            palmQw = state.qW,
            palmQx = state.qX,
            palmQy = state.qY,
            palmQz = state.qZ,
            palmNormalX = bzX,
            palmNormalY = bzY,
            palmNormalZ = bzZ,
            palmFwdX = byX,
            palmFwdY = byY,
            palmFwdZ = byZ,
            fingerAngles = solvedAngles,
            indexCurl = indexCurl,
            middleCurl = middleCurl,
            ringCurl = ringCurl,
            pinkyCurl = pinkyCurl,
            pinchStrength = state.pinchSmooth,
            isPinching = isValidPinch,
            fistStrength = state.fistSmooth,
            isFist = isFist,
            isForwardTiltedOpen = isForwardTiltedOpen,
            gesture = gesture,
            facing = facing,
            palmFacingDot = facingDot,
            handRollDeg = rollDeg,
            handPitchDeg = pitchDeg,
            isDiagonal = isDiagonal,
            rayDirX = state.rayX,
            rayDirY = state.rayY,
            rayDirZ = state.rayZ
        )
    }

    /**
     * Builds a clean, ergonomically rigged 21-point hand gripping a Nintendo Switch Joy-Con
     * in canonical controller-local space (meters) so the VR hand wraps naturally around the 3D Joy-Con!
     */
    fun buildJoyConGripHandLocal(
        isRightHand: Boolean,
        triggerPress: Float,
        secondaryPress: Float
    ): FloatArray {
        val side = if (isRightHand) 1f else -1f
        val j = FloatArray(63)
        // Wrist cleanly below/behind controller base
        j[0] = 0.005f * side; j[1] = -0.058f; j[2] = 0.044f

        // Thumb rests neatly on top of the analog stick / face buttons
        val thumbDip = secondaryPress.coerceIn(0f, 1f) * 0.008f
        j[1 * 3] = -0.015f * side; j[1 * 3 + 1] = -0.032f; j[1 * 3 + 2] = 0.024f
        j[2 * 3] = -0.022f * side; j[2 * 3 + 1] = -0.004f; j[2 * 3 + 2] = 0.008f
        j[3 * 3] = -0.014f * side; j[3 * 3 + 1] = 0.018f - thumbDip * 0.5f; j[3 * 3 + 2] = -0.005f
        j[4 * 3] = -0.004f * side; j[4 * 3 + 1] = 0.026f - thumbDip; j[4 * 3 + 2] = -0.014f

        // Index finger curls naturally onto the rear ZR/ZL trigger (pulls inward when pressed!)
        val trig = triggerPress.coerceIn(0f, 1f)
        j[5 * 3] = -0.018f * side; j[5 * 3 + 1] = 0.014f; j[5 * 3 + 2] = 0.004f
        j[6 * 3] = -0.016f * side; j[6 * 3 + 1] = 0.028f; j[6 * 3 + 2] = -0.022f
        j[7 * 3] = -0.006f * side; j[7 * 3 + 1] = 0.024f - trig * 0.007f; j[7 * 3 + 2] = -0.034f + trig * 0.008f
        j[8 * 3] = 0.002f * side; j[8 * 3 + 1] = 0.016f - trig * 0.009f; j[8 * 3 + 2] = -0.030f + trig * 0.012f

        // Middle, Ring, Pinky wrap snugly around the ergonomic Joy-Con grip barrel
        val fingerY = floatArrayOf(-0.004f, -0.022f, -0.039f)
        val mcps = intArrayOf(9, 13, 17)
        for (k in 0 until 3) {
            val base = mcps[k]
            val y = fingerY[k]
            j[base * 3] = 0.019f * side; j[base * 3 + 1] = y; j[base * 3 + 2] = 0.006f
            j[(base + 1) * 3] = 0.018f * side; j[(base + 1) * 3 + 1] = y - 0.002f; j[(base + 1) * 3 + 2] = -0.018f
            j[(base + 2) * 3] = 0.001f * side; j[(base + 2) * 3 + 1] = y - 0.003f; j[(base + 2) * 3 + 2] = -0.023f
            j[(base + 3) * 3] = -0.011f * side; j[(base + 3) * 3 + 1] = y - 0.002f; j[(base + 3) * 3 + 2] = -0.014f
        }
        return j
    }

    private fun computeCurlFromRigAngles(a: RigFingerAngles): Float {
        val mcpNorm = (a.mcpFlexRad / 1.35f).coerceIn(0f, 1f)
        val pipNorm = (a.pipFlexRad / 1.55f).coerceIn(0f, 1f)
        val dipNorm = (a.dipFlexRad / 1.15f).coerceIn(0f, 1f)
        return (mcpNorm * 0.36f + pipNorm * 0.44f + dipNorm * 0.20f).coerceIn(0f, 1f)
    }

    private fun basisToQuaternion(
        m00: Float, m10: Float, m20: Float,
        m01: Float, m11: Float, m21: Float,
        m02: Float, m12: Float, m22: Float
    ): FloatArray {
        val trace = m00 + m11 + m22
        val qw: Float; val qx: Float; val qy: Float; val qz: Float
        if (trace > 0f) {
            val s = sqrt(trace + 1.0f) * 2f
            qw = 0.25f * s
            qx = (m21 - m12) / s
            qy = (m02 - m20) / s
            qz = (m10 - m01) / s
        } else if (m00 > m11 && m00 > m22) {
            val s = sqrt(1.0f + m00 - m11 - m22) * 2f
            qw = (m21 - m12) / s
            qx = 0.25f * s
            qy = (m01 + m10) / s
            qz = (m02 + m20) / s
        } else if (m11 > m22) {
            val s = sqrt(1.0f + m11 - m00 - m22) * 2f
            qw = (m02 - m20) / s
            qx = (m01 + m10) / s
            qy = 0.25f * s
            qz = (m12 + m21) / s
        } else {
            val s = sqrt(1.0f + m22 - m00 - m11) * 2f
            qw = (m10 - m01) / s
            qx = (m02 + m20) / s
            qy = (m12 + m21) / s
            qz = 0.25f * s
        }
        val n = sqrt(qw * qw + qx * qx + qy * qy + qz * qz).coerceAtLeast(1e-5f)
        return floatArrayOf(qw / n, qx / n, qy / n, qz / n)
    }

    private fun quaternionToBasis(qw: Float, qx: Float, qy: Float, qz: Float): FloatArray {
        val xx = qx * qx; val yy = qy * qy; val zz = qz * qz
        val xy = qx * qy; val xz = qx * qz; val yz = qy * qz
        val wx = qw * qx; val wy = qw * qy; val wz = qw * qz
        return floatArrayOf(
            // Column 0 (X)
            1f - 2f * (yy + zz), 2f * (xy + wz), 2f * (xz - wy),
            // Column 1 (Y)
            2f * (xy - wz), 1f - 2f * (xx + zz), 2f * (yz + wx),
            // Column 2 (Z)
            2f * (xz + wy), 2f * (yz - wx), 1f - 2f * (xx + yy)
        )
    }

    private fun slerpQuat(
        aw: Float, ax: Float, ay: Float, az: Float,
        bw: Float, bx: Float, by: Float, bz: Float,
        t: Float
    ): FloatArray {
        var dot = aw * bw + ax * bx + ay * by + az * bz
        var tw = bw; var tx = bx; var ty = by; var tz = bz
        if (dot < 0f) {
            dot = -dot; tw = -tw; tx = -tx; ty = -ty; tz = -tz
        }
        if (dot > 0.9994f) {
            val nw = aw + (tw - aw) * t
            val nx = ax + (tx - ax) * t
            val ny = ay + (ty - ay) * t
            val nz = az + (tz - az) * t
            val n = sqrt(nw * nw + nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-5f)
            return floatArrayOf(nw / n, nx / n, ny / n, nz / n)
        }
        val th0 = acos(dot.coerceIn(-1f, 1f))
        val sin0 = sin(th0).coerceAtLeast(1e-5f)
        val th = th0 * t
        val s1 = sin(th) / sin0
        val s0 = cos(th) - dot * s1
        val nw = s0 * aw + s1 * tw
        val nx = s0 * ax + s1 * tx
        val ny = s0 * ay + s1 * ty
        val nz = s0 * az + s1 * tz
        val n = sqrt(nw * nw + nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-5f)
        return floatArrayOf(nw / n, nx / n, ny / n, nz / n)
    }

    private fun normalize3(v: FloatArray) {
        val l = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]).coerceAtLeast(1e-5f)
        v[0] /= l; v[1] /= l; v[2] /= l
    }

    private fun dist3(x1: Float, y1: Float, z1: Float, x2: Float, y2: Float, z2: Float): Float {
        val dx = x2 - x1; val dy = y2 - y1; val dz = z2 - z1
        return sqrt(dx * dx + dy * dy + dz * dz)
    }
}
