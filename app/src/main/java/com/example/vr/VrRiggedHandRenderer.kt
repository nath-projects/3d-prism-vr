package com.example.vr

import android.opengl.GLES30
import android.opengl.Matrix
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Real-Time 3D Rigged Anatomical Hand Renderer in OpenGL ES 3.0.
 *
 * Skins and animates full 3D solid shaded hands directly from MediaPipe's 21 live 3D landmarks:
 * - Sculpted deformable 3D anatomical palm & thenar muscle shell + sleek wrist cuff (with live normals)
 * - 20 articulated 3D tapered phalanx bone capsules (Thumb, Index, Middle, Ring, Pinky + Metacarpals)
 * - 21 smooth 3D anatomical joint spheres & rounded fingertips
 * - Luminous 3D pinch energy orb + tapered spatial laser pointer & 3D screen-border cursor sphere
 */
class VrRiggedHandRenderer {

    private data class IndexedNormalMesh(
        val vertexBuffer: FloatBuffer, // stride 6 floats: pos(3) + normal(3)
        val indexBuffer: ShortBuffer,
        val indexCount: Int
    )

    private lateinit var unitSphereMesh: IndexedNormalMesh
    private lateinit var unitCapsuleMesh: IndexedNormalMesh
    private lateinit var unitLaserCylinderMesh: IndexedNormalMesh
    private lateinit var unitReticleRingMesh: IndexedNormalMesh

    // Dynamic skinned 3D palm + wrist shell buffer (up to 72 triangles = 216 vertices * 6 floats)
    private val palmVertexBuffer: FloatBuffer = ByteBuffer.allocateDirect(256 * 6 * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val palmVertScratch = FloatArray(256 * 6)
    private var palmVertCount = 0

    // Reusable per-frame scratch arrays (zero GC pressure at 120Hz!)
    private val worldJoints = Array(21) { FloatArray(3) }
    private val modelMatrix = FloatArray(16)
    private val mvpMatrix = FloatArray(16)
    private val scratchMid = FloatArray(3)
    private val scratchRayOrigin = FloatArray(3)
    private val scratchRayEnd = FloatArray(3)
    private val scratchRayDirWorld = FloatArray(3)
    private val scratchDir = FloatArray(3)
    private val scratchSide = FloatArray(3)
    private val scratchFwd = FloatArray(3)
    private val scratchPalmN = FloatArray(3)
    private val scratchWristBack = FloatArray(3)
    private val scratchJcCenter = FloatArray(3)
    private val scratchJcLocalX = FloatArray(3)
    private val scratchJcLocalY = FloatArray(3)
    private val scratchJcLocalZ = FloatArray(3)
    private val scratchJcWorldX = FloatArray(3)
    private val scratchJcWorldY = FloatArray(3)
    private val scratchJcWorldZ = FloatArray(3)
    private val scratchJcPtA = FloatArray(3)
    private val scratchJcPtB = FloatArray(3)

    private var program = 0
    private var locMvp = -1
    private var locModel = -1
    private var locCameraPos = -1
    private var locBaseColor = -1
    private var locRimColor = -1
    private var locEmissive = -1
    private var locAlpha = -1

    fun init(shaderProgram: Int) {
        program = shaderProgram
        locMvp = GLES30.glGetUniformLocation(program, "uMvpMatrix")
        locModel = GLES30.glGetUniformLocation(program, "uModelMatrix")
        locCameraPos = GLES30.glGetUniformLocation(program, "uCameraPos")
        locBaseColor = GLES30.glGetUniformLocation(program, "uBaseColor")
        locRimColor = GLES30.glGetUniformLocation(program, "uRimColor")
        locEmissive = GLES30.glGetUniformLocation(program, "uEmissive")
        locAlpha = GLES30.glGetUniformLocation(program, "uAlpha")

        unitSphereMesh = createUnitSphereMesh(stacks = 8, slices = 12)
        unitCapsuleMesh = createTaperedBoneCylinderMesh(slices = 12, topScale = 0.84f)
        unitLaserCylinderMesh = createTaperedBoneCylinderMesh(slices = 16, topScale = 1.0f)
        unitReticleRingMesh = createReticleTorusMesh(majorSegs = 24, minorSegs = 8, tubeRatio = 0.16f)
    }

    fun render(
        handFrame: HandTrackingFrame,
        headTracker: VrHeadTracker,
        screenInteraction: SpatialScreenInteraction,
        widgetsEngine: SpatialWidgetsEngine,
        roomPhysics: InteractiveRoomPhysics,
        vpMatrix: FloatArray,
        cameraWorldX: Float,
        cameraWorldY: Float,
        cameraWorldZ: Float
    ) {
        val left = handFrame.leftHand
        val right = handFrame.rightHand
        if (!left.isDetected && !right.isDetected) return

        GLES30.glUseProgram(program)
        GLES30.glUniform3f(locCameraPos, cameraWorldX, cameraWorldY, cameraWorldZ)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)

        if (left.isDetected) drawRiggedHand(left, headTracker, vpMatrix)
        if (right.isDetected) drawRiggedHand(right, headTracker, vpMatrix)

        var drewActiveBeamForRight = false
        var drewActiveBeamForLeft = false

        // 1. Spatial 3D telekinesis laser beam for interactive room objects
        val objHit = roomPhysics.latestHit
        if (objHit.propIndex >= 0 && !objHit.isDirectGrab) {
            val objHand = if (objHit.handIsRight) right else left
            if (objHand.isDetected) {
                drawObjectPointer(objHand, objHit, headTracker, vpMatrix)
                if (objHit.handIsRight) drewActiveBeamForRight = true else drewActiveBeamForLeft = true
            }
        }

        // 2. Spatial 3D laser beam + reticle ring when pointing at or moving a floating 3D Widget
        val widgetHit = widgetsEngine.latestHit
        if (widgetHit.widgetIndex >= 0) {
            val widgetHand = when {
                widgetsEngine.grabbedWidgetIndex >= 0 && widgetsEngine.activeGrabHandIsRight && right.isDetected -> right
                widgetsEngine.grabbedWidgetIndex >= 0 && !widgetsEngine.activeGrabHandIsRight && left.isDetected -> left
                right.isDetected -> right
                left.isDetected -> left
                else -> null
            }
            if (widgetHand != null) {
                drawWidgetPointer(widgetHand, widgetHit, headTracker, widgetsEngine.grabbedWidgetIndex >= 0, vpMatrix)
                if (widgetHand.isRightHand) drewActiveBeamForRight = true else drewActiveBeamForLeft = true
            }
        }

        // 3. Spatial 3D laser beam + reticle ring when pointing at or moving a floating PC screen
        val hit = screenInteraction.latestHit
        val dominantHand = when {
            screenInteraction.grabbedMonitorIndex >= 0 && screenInteraction.activeGrabHandIsRight && right.isDetected -> right
            screenInteraction.grabbedMonitorIndex >= 0 && !screenInteraction.activeGrabHandIsRight && left.isDetected -> left
            right.isDetected -> right
            left.isDetected -> left
            else -> null
        }

        if (dominantHand != null && hit.monitorIndex >= 0 && widgetHit.widgetIndex < 0) {
            drawSpatialPointer(dominantHand, hit, headTracker, screenInteraction.grabbedMonitorIndex >= 0, vpMatrix)
            if (dominantHand.isRightHand) drewActiveBeamForRight = true else drewActiveBeamForLeft = true
        }

        // 4. Subtle straight aiming guide beam when dominant hand is raised in free space (no awkward pop-in/out!)
        if (dominantHand != null) {
            val alreadyDrew = if (dominantHand.isRightHand) drewActiveBeamForRight else drewActiveBeamForLeft
            if (!alreadyDrew && dominantHand.visibilityAlpha > 0.35f) {
                drawIdleGuideRay(dominantHand, headTracker, vpMatrix)
            }
        }
    }

    private fun drawRiggedHand(
        hand: TrackedHandPose,
        headTracker: VrHeadTracker,
        vpMatrix: FloatArray
    ) {
        val alphaScale = hand.visibilityAlpha.coerceIn(0f, 1f)
        if (alphaScale <= 0.02f) return

        // 1. Transform all 21 Head-Local landmarks into OpenGL World coordinates
        val src = hand.landmarks3d
        for (i in 0 until 21) {
            headTracker.headLocalPointToWorld(
                src[i * 3], src[i * 3 + 1], src[i * 3 + 2],
                worldJoints[i]
            )
        }

        val pinching = hand.isSelecting
        val pinchGlow = maxOf(hand.pinchStrength, hand.fistStrength)
        val isPointing = hand.gesture == HandGesture.POINTING
        val isPeace = hand.gesture == HandGesture.PEACE_V
        val isFist = hand.isFist || hand.gesture == HandGesture.FIST

        // Color palette: Sleek frosted obsidian-silver cyber-skin with holographic Fresnel rim
        val baseR = when {
            pinching -> 0.16f
            isFist -> 0.28f
            else -> 0.22f
        }
        val baseG = when {
            pinching -> 0.34f
            isPointing -> 0.28f
            else -> 0.20f
        }
        val baseB = when {
            pinching -> 0.44f
            isPointing -> 0.42f
            else -> 0.34f
        }

        val rimR = when {
            pinching -> 0.32f
            isPeace -> 0.35f
            isFist -> 0.96f
            else -> 0.66f
        }
        val rimG = when {
            pinching -> 0.98f
            isPeace -> 0.96f
            isFist -> 0.56f
            else -> 0.44f
        }
        val rimB = if (isFist) 0.38f else 1.00f

        // 2. Render Sculpted 3D Skinned Anatomical Palm + Distinct Front (Palm) & Back (Dorsal) Detail
        buildAndDrawSkinnedPalm(
            hand = hand,
            vpMatrix = vpMatrix,
            baseR = baseR,
            baseG = baseG,
            baseB = baseB,
            rimR = rimR,
            rimG = rimG,
            rimB = rimB,
            pinching = pinching,
            alphaScale = alphaScale
        )

        // 2b. Pure Hand Holographic Wrist Cuff OR 6DoF 3D Joy-Con Controller Mesh (ZERO arm/forearm!)
        if (hand.isJoyConHeld) {
            draw3dJoyConController(
                hand = hand,
                headTracker = headTracker,
                vpMatrix = vpMatrix,
                alphaScale = alphaScale
            )
        } else {
            drawWristHologramRing(
                rimR = rimR,
                rimG = rimG,
                rimB = rimB,
                pinching = pinching,
                alphaScale = alphaScale,
                vpMatrix = vpMatrix
            )
        }

        // 3. Render 16 Articulated 3D Tapered Phalanx Bones (Thumb + 4 Fingers)
        GLES30.glUniform3f(locBaseColor, baseR, baseG, baseB)
        GLES30.glUniform3f(locRimColor, rimR, rimG, rimB)
        GLES30.glUniform1f(locAlpha, 0.88f * alphaScale)

        for (b in PHALANX_BONES) {
            val aIdx = b[0]
            val bIdx = b[1]
            val radius = BONE_RADII[b[2]]
            val isPinchFinger = (aIdx in 2..3 || bIdx == 4 || aIdx in 6..7 || bIdx == 8)
            val isIndexBone = (aIdx in 5..7 || bIdx == 8)
            val isMiddleBone = (aIdx in 9..11 || bIdx == 12)
            val emissive = when {
                isPointing && isIndexBone -> 0.55f
                isPeace && (isIndexBone || isMiddleBone) -> 0.50f
                isPinchFinger -> 0.15f + pinchGlow * 0.42f
                else -> 0.08f
            }
            GLES30.glUniform1f(locEmissive, emissive)
            drawBoneSegment(worldJoints[aIdx], worldJoints[bIdx], radius, vpMatrix)
        }

        // 4. Render 21 Smooth 3D Anatomical Joint Spheres & Rounded Fingertips
        for (i in 0 until 21) {
            val radius = JOINT_RADII[i]
            val isPinchTip = (i == 4 || i == 8)
            val isGestureHighlightTip = (isPointing && i == 8) || (isPeace && (i == 8 || i == 12))
            if (isGestureHighlightTip) {
                GLES30.glUniform3f(locBaseColor, 0.35f, 0.98f, 1.00f)
                GLES30.glUniform3f(locRimColor, 1.0f, 1.0f, 1.0f)
                GLES30.glUniform1f(locEmissive, 0.95f)
                GLES30.glUniform1f(locAlpha, 0.96f * alphaScale)
            } else if (isPinchTip) {
                GLES30.glUniform3f(
                    locBaseColor,
                    if (pinching) 0.38f else 0.72f,
                    if (pinching) 0.98f else 0.32f,
                    if (pinching) 1.00f else 0.66f
                )
                GLES30.glUniform3f(locRimColor, 0.95f, 0.98f, 1.0f)
                GLES30.glUniform1f(locEmissive, 0.45f + pinchGlow * 0.65f)
                GLES30.glUniform1f(locAlpha, 0.96f * alphaScale)
            } else {
                GLES30.glUniform3f(locBaseColor, baseR * 1.15f, baseG * 1.15f, baseB * 1.2f)
                GLES30.glUniform3f(locRimColor, rimR, rimG, rimB)
                GLES30.glUniform1f(locEmissive, 0.14f)
                GLES30.glUniform1f(locAlpha, 0.90f * alphaScale)
            }
            drawJointSphere(worldJoints[i], radius, vpMatrix)
        }

        // 5. Render Glowing 3D Volumetric Pinch Energy Orb between Thumb Tip (4) & Index Tip (8)
        if (pinchGlow > 0.35f) {
            val t = worldJoints[4]
            val idx = worldJoints[8]
            scratchMid[0] = (t[0] + idx[0]) * 0.5f
            scratchMid[1] = (t[1] + idx[1]) * 0.5f
            scratchMid[2] = (t[2] + idx[2]) * 0.5f

            val orbRadius = if (pinching) 0.0155f else 0.009f + pinchGlow * 0.005f
            GLES30.glUniform3f(locBaseColor, 0.35f, 0.98f, 1.0f)
            GLES30.glUniform3f(locRimColor, 1.0f, 1.0f, 1.0f)
            GLES30.glUniform1f(locEmissive, if (pinching) 1.15f else 0.55f)
            GLES30.glUniform1f(locAlpha, (if (pinching) 0.85f else 0.45f) * alphaScale)
            drawJointSphere(scratchMid, orbRadius, vpMatrix)
        }
    }

    /**
     * Sleek holographic floating wrist cuff around landmark 0 (wrist) for pure hand tracking
     * (NO forearm, NO upper arm — clean Quest-style floating VR hand).
     */
    private fun drawWristHologramRing(
        rimR: Float,
        rimG: Float,
        rimB: Float,
        pinching: Boolean,
        alphaScale: Float,
        vpMatrix: FloatArray
    ) {
        val p0 = worldJoints[0]
        val p9 = worldJoints[9]
        val dx = p9[0] - p0[0]
        val dy = p9[1] - p0[1]
        val dz = p9[2] - p0[2]
        val len = sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(1e-4f)
        val nx = dx / len
        val ny = dy / len
        val nz = dz / len

        val refX: Float
        val refY: Float
        val refZ: Float
        if (kotlin.math.abs(ny) < 0.92f) {
            refX = 0f; refY = 1f; refZ = 0f
        } else {
            refX = 1f; refY = 0f; refZ = 0f
        }
        var sx = refY * nz - refZ * ny
        var sy = refZ * nx - refX * nz
        var sz = refX * ny - refY * nx
        val sLen = sqrt(sx * sx + sy * sy + sz * sz).coerceAtLeast(1e-5f)
        sx /= sLen; sy /= sLen; sz /= sLen

        val fx = ny * sz - nz * sy
        val fy = nz * sx - nx * sz
        val fz = nx * sy - ny * sx

        // Sit 1.8 cm behind wrist joint so it neatly caps the floating palm
        val cx = p0[0] - nx * 0.018f
        val cy = p0[1] - ny * 0.018f
        val cz = p0[2] - nz * 0.018f
        val ringR = 0.026f

        modelMatrix[0] = sx * ringR; modelMatrix[1] = sy * ringR; modelMatrix[2] = sz * ringR; modelMatrix[3] = 0f
        modelMatrix[4] = nx * ringR; modelMatrix[5] = ny * ringR; modelMatrix[6] = nz * ringR; modelMatrix[7] = 0f
        modelMatrix[8] = fx * ringR; modelMatrix[9] = fy * ringR; modelMatrix[10] = fz * ringR; modelMatrix[11] = 0f
        modelMatrix[12] = cx;        modelMatrix[13] = cy;        modelMatrix[14] = cz;        modelMatrix[15] = 1f

        GLES30.glUniform3f(locBaseColor, rimR * 0.8f, rimG * 0.85f, rimB)
        GLES30.glUniform3f(locRimColor, 1.0f, 1.0f, 1.0f)
        GLES30.glUniform1f(locEmissive, if (pinching) 1.05f else 0.65f)
        GLES30.glUniform1f(locAlpha, 0.58f * alphaScale)
        drawIndexedMesh(unitReticleRingMesh, vpMatrix)
    }

    /**
     * Renders a true-scale 3D Nintendo Joy-Con wand at its 6DoF spatial position & orientation
     * (Neon Blue for Left / Neon Red for Right, matte dark rail, analog thumbstick dome,
     * luminous front trigger emitter, and subtle 6DoF spatial anchor ring).
     */
    private fun draw3dJoyConController(
        hand: TrackedHandPose,
        headTracker: VrHeadTracker,
        vpMatrix: FloatArray,
        alphaScale: Float
    ) {
        headTracker.headLocalPointToWorld(hand.palmX, hand.palmY, hand.palmZ, scratchJcCenter)

        // Rotate local Joy-Con axes (+X right, +Y top face, -Z forward toward screen) by 6DoF quaternion
        HybridHandFusionEngine.rotateVecByQuaternion(
            1f, 0f, 0f,
            hand.joyConQw, hand.joyConQx, hand.joyConQy, hand.joyConQz,
            scratchJcLocalX
        )
        HybridHandFusionEngine.rotateVecByQuaternion(
            0f, 1f, 0f,
            hand.joyConQw, hand.joyConQx, hand.joyConQy, hand.joyConQz,
            scratchJcLocalY
        )
        HybridHandFusionEngine.rotateVecByQuaternion(
            0f, 0f, -1f,
            hand.joyConQw, hand.joyConQx, hand.joyConQy, hand.joyConQz,
            scratchJcLocalZ
        )

        headTracker.headLocalDirToWorld(scratchJcLocalX[0], scratchJcLocalX[1], scratchJcLocalX[2], scratchJcWorldX)
        headTracker.headLocalDirToWorld(scratchJcLocalY[0], scratchJcLocalY[1], scratchJcLocalY[2], scratchJcWorldY)
        headTracker.headLocalDirToWorld(scratchJcLocalZ[0], scratchJcLocalZ[1], scratchJcLocalZ[2], scratchJcWorldZ)

        val cx = scratchJcCenter[0]; val cy = scratchJcCenter[1]; val cz = scratchJcCenter[2]
        val rx = scratchJcWorldX[0]; val ry = scratchJcWorldX[1]; val rz = scratchJcWorldX[2]
        val ux = scratchJcWorldY[0]; val uy = scratchJcWorldY[1]; val uz = scratchJcWorldY[2]
        val fx = scratchJcWorldZ[0]; val fy = scratchJcWorldZ[1]; val fz = scratchJcWorldZ[2]

        // Iconic Neon Red (Right) vs Neon Blue (Left)
        val shellR = if (hand.isRightHand) 0.96f else 0.06f
        val shellG = if (hand.isRightHand) 0.22f else 0.68f
        val shellB = if (hand.isRightHand) 0.28f else 0.98f

        // 1. Main ergonomic 10.2 cm Joy-Con body cylinder + rounded endcaps
        val halfLen = 0.044f
        scratchJcPtA[0] = cx - fx * halfLen; scratchJcPtA[1] = cy - fy * halfLen; scratchJcPtA[2] = cz - fz * halfLen
        scratchJcPtB[0] = cx + fx * halfLen; scratchJcPtB[1] = cy + fy * halfLen; scratchJcPtB[2] = cz + fz * halfLen

        GLES30.glUniform3f(locBaseColor, shellR, shellG, shellB)
        GLES30.glUniform3f(locRimColor, 0.95f, 0.98f, 1.0f)
        GLES30.glUniform1f(locEmissive, if (hand.isSelecting) 0.42f else 0.22f)
        GLES30.glUniform1f(locAlpha, 0.94f * alphaScale)
        drawUniformLaserSegment(scratchJcPtA, scratchJcPtB, 0.0165f, vpMatrix)
        drawJointSphere(scratchJcPtA, 0.0165f, vpMatrix)
        drawJointSphere(scratchJcPtB, 0.0165f, vpMatrix)

        // 2. Matte black inner SL/SR locking rail on the medial side
        val railSide = if (hand.isRightHand) -0.0135f else 0.0135f
        scratchJcPtA[0] = cx - fx * (halfLen * 0.92f) + rx * railSide
        scratchJcPtA[1] = cy - fy * (halfLen * 0.92f) + ry * railSide
        scratchJcPtA[2] = cz - fz * (halfLen * 0.92f) + rz * railSide
        scratchJcPtB[0] = cx + fx * (halfLen * 0.92f) + rx * railSide
        scratchJcPtB[1] = cy + fy * (halfLen * 0.92f) + ry * railSide
        scratchJcPtB[2] = cz + fz * (halfLen * 0.92f) + rz * railSide
        GLES30.glUniform3f(locBaseColor, 0.08f, 0.09f, 0.12f)
        GLES30.glUniform3f(locRimColor, 0.45f, 0.50f, 0.62f)
        GLES30.glUniform1f(locEmissive, 0.08f)
        GLES30.glUniform1f(locAlpha, 0.96f * alphaScale)
        drawUniformLaserSegment(scratchJcPtA, scratchJcPtB, 0.0062f, vpMatrix)

        // 3. Sculpted dark thumbstick dome on top face (+Y)
        val stickFwd = if (hand.isRightHand) -0.006f else 0.018f
        scratchJcPtA[0] = cx + fx * stickFwd + ux * 0.0175f
        scratchJcPtA[1] = cy + fy * stickFwd + uy * 0.0175f
        scratchJcPtA[2] = cz + fz * stickFwd + uz * 0.0175f
        GLES30.glUniform3f(locBaseColor, 0.10f, 0.11f, 0.15f)
        GLES30.glUniform3f(locRimColor, 0.72f, 0.78f, 0.90f)
        GLES30.glUniform1f(locEmissive, 0.12f)
        GLES30.glUniform1f(locAlpha, 0.96f * alphaScale)
        drawJointSphere(scratchJcPtA, 0.0095f, vpMatrix)

        // 4. Top ZR/ZL shoulder laser nozzle tip (exact collinear origin with selection laser!)
        val nozzleDist = HybridHandFusionEngine.JOYCON_LASER_NOZZLE_OFFSET_M
        scratchJcPtB[0] = cx + fx * nozzleDist
        scratchJcPtB[1] = cy + fy * nozzleDist
        scratchJcPtB[2] = cz + fz * nozzleDist
        GLES30.glUniform3f(
            locBaseColor,
            if (hand.isSelecting) 0.35f else shellR * 0.6f + 0.4f,
            if (hand.isSelecting) 1.00f else shellG * 0.6f + 0.4f,
            if (hand.isSelecting) 0.98f else shellB * 0.6f + 0.4f
        )
        GLES30.glUniform3f(locRimColor, 1.0f, 1.0f, 1.0f)
        GLES30.glUniform1f(locEmissive, if (hand.isSelecting) 1.35f else 0.75f)
        GLES30.glUniform1f(locAlpha, 0.94f * alphaScale)
        drawJointSphere(scratchJcPtB, if (hand.isSelecting) 0.0085f else 0.0064f, vpMatrix)

        // 5. Sleek 6DoF spatial collar ring around the top shoulder edge of the Joy-Con
        val ringR = 0.023f
        val ringCx = cx + fx * 0.044f
        val ringCy = cy + fy * 0.044f
        val ringCz = cz + fz * 0.044f
        modelMatrix[0] = rx * ringR; modelMatrix[1] = ry * ringR; modelMatrix[2] = rz * ringR; modelMatrix[3] = 0f
        modelMatrix[4] = fx * ringR; modelMatrix[5] = fy * ringR; modelMatrix[6] = fz * ringR; modelMatrix[7] = 0f
        modelMatrix[8] = ux * ringR; modelMatrix[9] = uy * ringR; modelMatrix[10] = uz * ringR; modelMatrix[11] = 0f
        modelMatrix[12] = ringCx;    modelMatrix[13] = ringCy;    modelMatrix[14] = ringCz;    modelMatrix[15] = 1f
        GLES30.glUniform3f(locBaseColor, shellR, shellG, shellB)
        GLES30.glUniform3f(locRimColor, 1.0f, 1.0f, 1.0f)
        GLES30.glUniform1f(locEmissive, if (hand.isSelecting) 1.15f else 0.55f)
        GLES30.glUniform1f(locAlpha, 0.62f * alphaScale)
        drawIndexedMesh(unitReticleRingMesh, vpMatrix)
    }

    /**
     * Dynamically constructs a solid, sculpted 3D anatomical palm & wrist shell directly from the
     * live tracked palm landmarks (0, 1, 2, 5, 9, 13, 17) with clear visual distinction between
     * Front (Paume: glowing inner-palm energy pad) and Back (Dos: sculpted dark dorsal tendons).
     */
    private fun buildAndDrawSkinnedPalm(
        hand: TrackedHandPose,
        vpMatrix: FloatArray,
        baseR: Float,
        baseG: Float,
        baseB: Float,
        rimR: Float,
        rimG: Float,
        rimB: Float,
        pinching: Boolean,
        alphaScale: Float
    ) {
        val p0 = worldJoints[0]  // Wrist
        val p1 = worldJoints[1]  // Thumb CMC
        val p2 = worldJoints[2]  // Thumb MCP
        val p5 = worldJoints[5]  // Index MCP
        val p9 = worldJoints[9]  // Middle MCP
        val p13 = worldJoints[13] // Ring MCP
        val p17 = worldJoints[17] // Pinky MCP

        // Exact anatomical PALM outward normal = normalize((P5 - P0) x (P17 - P0)) * (+1 Right / -1 Left)
        val v1x = p5[0] - p0[0]; val v1y = p5[1] - p0[1]; val v1z = p5[2] - p0[2]
        val v2x = p17[0] - p0[0]; val v2y = p17[1] - p0[1]; val v2z = p17[2] - p0[2]
        var nx = v1y * v2z - v1z * v2y
        var ny = v1z * v2x - v1x * v2z
        var nz = v1x * v2y - v1y * v2x
        val nLen = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-5f)
        val sign = if (hand.isRightHand) 1f else -1f
        nx = (nx / nLen) * sign
        ny = (ny / nLen) * sign
        nz = (nz / nLen) * sign
        scratchPalmN[0] = nx; scratchPalmN[1] = ny; scratchPalmN[2] = nz

        // Extrusion half-thickness (~0.85 cm -> clean realistic 1.7 cm adult palm thickness)
        val halfT = 0.0085f
        val dNx = nx * halfT; val dNy = ny * halfT; val dNz = nz * halfT

        // Extend sleek sculpted wrist cuff 4.2cm behind wrist along (P0 - P9)
        var wx = p0[0] - p9[0]; var wy = p0[1] - p9[1]; var wz = p0[2] - p9[2]
        val wLen = sqrt(wx * wx + wy * wy + wz * wz).coerceAtLeast(1e-4f)
        val cuffLen = 0.042f
        wx = (wx / wLen) * cuffLen; wy = (wy / wLen) * cuffLen; wz = (wz / wLen) * cuffLen
        scratchWristBack[0] = p0[0] + wx
        scratchWristBack[1] = p0[1] + wy
        scratchWristBack[2] = p0[2] + wz

        val ring = arrayOf(p0, p1, p2, p5, p9, p13, p17)
        val ringCount = ring.size

        var cx = 0f; var cy = 0f; var cz = 0f
        for (p in ring) { cx += p[0]; cy += p[1]; cz += p[2] }
        cx /= ringCount; cy /= ringCount; cz /= ringCount

        // Slightly concave palm (+N_palm) and slightly domed back-of-hand (-N_palm) for true hand silhouette!
        val cPalm = floatArrayOf(cx + dNx * 0.92f, cy + dNy * 0.92f, cz + dNz * 0.92f)
        val cDorsal = floatArrayOf(cx - dNx * 1.28f, cy - dNy * 1.28f, cz - dNz * 1.28f)

        palmVertCount = 0

        for (i in 0 until ringCount) {
            val a = ring[i]
            val b = ring[(i + 1) % ringCount]

            val aPalmX = a[0] + dNx; val aPalmY = a[1] + dNy; val aPalmZ = a[2] + dNz
            val bPalmX = b[0] + dNx; val bPalmY = b[1] + dNy; val bPalmZ = b[2] + dNz
            val aDorsX = a[0] - dNx; val aDorsY = a[1] - dNy; val aDorsZ = a[2] - dNz
            val bDorsX = b[0] - dNx; val bDorsY = b[1] - dNy; val bDorsZ = b[2] - dNz

            // Palmar (front) triangle fan (+N_palm)
            pushTri(
                cPalm[0], cPalm[1], cPalm[2],
                aPalmX, aPalmY, aPalmZ,
                bPalmX, bPalmY, bPalmZ,
                nx, ny, nz
            )

            // Dorsal (back) triangle fan (-N_palm)
            pushTri(
                cDorsal[0], cDorsal[1], cDorsal[2],
                bDorsX, bDorsY, bDorsZ,
                aDorsX, aDorsY, aDorsZ,
                -nx, -ny, -nz
            )

            // Beveled side wall quad (2 triangles) with outward edge normal
            val ex = b[0] - a[0]; val ey = b[1] - a[1]; val ez = b[2] - a[2]
            var snx = ey * nz - ez * ny
            var sny = ez * nx - ex * nz
            var snz = ex * ny - ey * nx
            val sLen = sqrt(snx * snx + sny * sny + snz * snz).coerceAtLeast(1e-5f)
            val midX = (a[0] + b[0]) * 0.5f - cx
            val midY = (a[1] + b[1]) * 0.5f - cy
            val midZ = (a[2] + b[2]) * 0.5f - cz
            val outSign = if (snx * midX + sny * midY + snz * midZ >= 0f) 1f else -1f
            snx = (snx / sLen) * outSign
            sny = (sny / sLen) * outSign
            snz = (snz / sLen) * outSign

            pushTri(aPalmX, aPalmY, aPalmZ, aDorsX, aDorsY, aDorsZ, bDorsX, bDorsY, bDorsZ, snx, sny, snz)
            pushTri(aPalmX, aPalmY, aPalmZ, bDorsX, bDorsY, bDorsZ, bPalmX, bPalmY, bPalmZ, snx, sny, snz)
        }

        // Upload skinned palm vertices and draw with identity model matrix (already in World space!)
        palmVertexBuffer.clear()
        palmVertexBuffer.put(palmVertScratch, 0, palmVertCount * 6)
        palmVertexBuffer.position(0)

        Matrix.setIdentityM(modelMatrix, 0)
        GLES30.glUniformMatrix4fv(locModel, 1, false, modelMatrix, 0)
        GLES30.glUniformMatrix4fv(locMvp, 1, false, vpMatrix, 0)
        // Subtle tint shift when palm faces user so front/back transitions feel crisp and intuitive
        val palmTint = if (hand.facing == HandFacing.PALM_FRONT) 1.18f else 0.92f
        GLES30.glUniform3f(locBaseColor, baseR * palmTint, baseG * palmTint, baseB * palmTint)
        GLES30.glUniform3f(locRimColor, rimR, rimG, rimB)
        GLES30.glUniform1f(locEmissive, if (pinching) 0.22f else 0.11f)
        GLES30.glUniform1f(locAlpha, 0.86f * alphaScale)

        val stride = 6 * 4
        palmVertexBuffer.position(0)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, stride, palmVertexBuffer)

        palmVertexBuffer.position(3)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, stride, palmVertexBuffer)

        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, palmVertCount)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)

        // Smooth rounded perimeter & metacarpal ridge capsules so side/diagonal views look organic!
        GLES30.glUniform3f(locBaseColor, baseR, baseG, baseB)
        GLES30.glUniform3f(locRimColor, rimR, rimG, rimB)
        GLES30.glUniform1f(locEmissive, if (pinching) 0.18f else 0.09f)
        GLES30.glUniform1f(locAlpha, 0.88f * alphaScale)
        drawBoneSegment(p0, p5, 0.0108f, vpMatrix)
        drawBoneSegment(p0, p17, 0.0102f, vpMatrix)
        drawBoneSegment(p5, p9, 0.0100f, vpMatrix)
        drawBoneSegment(p9, p13, 0.0096f, vpMatrix)
        drawBoneSegment(p13, p17, 0.0090f, vpMatrix)

        // FRONT (PAUME) SIGNATURE: Glowing tactile energy pad right on the palm face (+N_palm)!
        // Clearly shows when your palm is turned toward you vs away from you!
        val palmPadCenter = floatArrayOf(cx + nx * 0.0115f, cy + ny * 0.0115f, cz + nz * 0.0115f)
        val palmPadGlow = if (hand.facing == HandFacing.PALM_FRONT) 0.82f else 0.28f
        GLES30.glUniform3f(locBaseColor, 0.28f, 0.92f, 0.98f)
        GLES30.glUniform3f(locRimColor, 0.90f, 0.98f, 1.0f)
        GLES30.glUniform1f(locEmissive, palmPadGlow)
        GLES30.glUniform1f(locAlpha, 0.72f * alphaScale)
        drawJointSphere(palmPadCenter, 0.0125f, vpMatrix)

        // BACK (DOS) SIGNATURE: Sleek sculpted dark-titanium dorsal metacarpal tendon lines on -N_palm
        val dOffX = -nx * 0.0095f; val dOffY = -ny * 0.0095f; val dOffZ = -nz * 0.0095f
        val wDors = floatArrayOf(p0[0] + dOffX, p0[1] + dOffY, p0[2] + dOffZ)
        GLES30.glUniform3f(locBaseColor, 0.14f, 0.14f, 0.22f)
        GLES30.glUniform3f(locRimColor, 0.78f, 0.62f, 1.0f)
        GLES30.glUniform1f(locEmissive, 0.22f)
        GLES30.glUniform1f(locAlpha, 0.86f * alphaScale)
        drawBoneSegment(wDors, floatArrayOf(p5[0] + dOffX, p5[1] + dOffY, p5[2] + dOffZ), 0.0038f, vpMatrix)
        drawBoneSegment(wDors, floatArrayOf(p9[0] + dOffX, p9[1] + dOffY, p9[2] + dOffZ), 0.0040f, vpMatrix)
        drawBoneSegment(wDors, floatArrayOf(p13[0] + dOffX, p13[1] + dOffY, p13[2] + dOffZ), 0.0038f, vpMatrix)
        drawBoneSegment(wDors, floatArrayOf(p17[0] + dOffX, p17[1] + dOffY, p17[2] + dOffZ), 0.0035f, vpMatrix)

        // Draw sculpted holographic wrist cuff cylinder behind wrist (P0 -> wristBack)
        GLES30.glUniform3f(locBaseColor, 0.10f, 0.11f, 0.19f)
        GLES30.glUniform3f(locRimColor, rimR, rimG, rimB)
        GLES30.glUniform1f(locEmissive, 0.28f)
        GLES30.glUniform1f(locAlpha, 0.82f * alphaScale)
        drawBoneSegment(p0, scratchWristBack, 0.022f, vpMatrix)
    }

    private fun pushTri(
        x1: Float, y1: Float, z1: Float,
        x2: Float, y2: Float, z2: Float,
        x3: Float, y3: Float, z3: Float,
        nx: Float, ny: Float, nz: Float
    ) {
        if (palmVertCount + 3 > 256) return
        var o = palmVertCount * 6
        palmVertScratch[o++] = x1; palmVertScratch[o++] = y1; palmVertScratch[o++] = z1
        palmVertScratch[o++] = nx; palmVertScratch[o++] = ny; palmVertScratch[o++] = nz
        palmVertScratch[o++] = x2; palmVertScratch[o++] = y2; palmVertScratch[o++] = z2
        palmVertScratch[o++] = nx; palmVertScratch[o++] = ny; palmVertScratch[o++] = nz
        palmVertScratch[o++] = x3; palmVertScratch[o++] = y3; palmVertScratch[o++] = z3
        palmVertScratch[o++] = nx; palmVertScratch[o++] = ny; palmVertScratch[o] = nz
        palmVertCount += 3
    }

    private fun drawSpatialPointer(
        hand: TrackedHandPose,
        hit: HandRayHit,
        headTracker: VrHeadTracker,
        isGrabbing: Boolean,
        vpMatrix: FloatArray
    ) {
        // Exact same world-space origin used by SpatialScreenInteraction -> 100% straight, ZERO parallax!
        headTracker.headLocalPointToWorld(hand.rayOriginX, hand.rayOriginY, hand.rayOriginZ, scratchRayOrigin)
        scratchRayEnd[0] = hit.worldHitX
        scratchRayEnd[1] = hit.worldHitY
        scratchRayEnd[2] = hit.worldHitZ

        val alpha = hand.visibilityAlpha.coerceIn(0f, 1f)
        if (isGrabbing || hand.isSelecting) {
            drawDualLayerLaserBeam(
                origin = scratchRayOrigin, target = scratchRayEnd,
                coreRadius = 0.0017f, haloRadius = 0.0046f,
                haloR = 0.25f, haloG = 0.96f, haloB = 1.0f,
                haloAlpha = 0.44f * alpha, coreAlpha = 0.96f * alpha,
                vpMatrix = vpMatrix
            )
            drawReticleAtHit(
                origin = scratchRayOrigin, hitPos = scratchRayEnd,
                dotRadius = 0.014f, ringRadius = 0.032f,
                r = 0.35f, g = 1.0f, b = 0.98f,
                alpha = 0.95f * alpha, vpMatrix = vpMatrix
            )
        } else if (hit.isOnBorder) {
            drawDualLayerLaserBeam(
                origin = scratchRayOrigin, target = scratchRayEnd,
                coreRadius = 0.0013f, haloRadius = 0.0036f,
                haloR = 0.98f, haloG = 0.36f, haloB = 0.68f,
                haloAlpha = 0.34f * alpha, coreAlpha = 0.88f * alpha,
                vpMatrix = vpMatrix
            )
            drawReticleAtHit(
                origin = scratchRayOrigin, hitPos = scratchRayEnd,
                dotRadius = 0.011f, ringRadius = 0.026f,
                r = 1.0f, g = 0.38f, b = 0.64f,
                alpha = 0.92f * alpha, vpMatrix = vpMatrix
            )
        } else {
            drawDualLayerLaserBeam(
                origin = scratchRayOrigin, target = scratchRayEnd,
                coreRadius = 0.0011f, haloRadius = 0.0032f,
                haloR = 0.56f, haloG = 0.72f, haloB = 1.0f,
                haloAlpha = 0.28f * alpha, coreAlpha = 0.82f * alpha,
                vpMatrix = vpMatrix
            )
            drawReticleAtHit(
                origin = scratchRayOrigin, hitPos = scratchRayEnd,
                dotRadius = 0.009f, ringRadius = 0.020f,
                r = 0.55f, g = 0.82f, b = 1.0f,
                alpha = 0.85f * alpha, vpMatrix = vpMatrix
            )
        }
    }

    private fun drawObjectPointer(
        hand: TrackedHandPose,
        hit: ObjectRayHit,
        headTracker: VrHeadTracker,
        vpMatrix: FloatArray
    ) {
        headTracker.headLocalPointToWorld(hand.rayOriginX, hand.rayOriginY, hand.rayOriginZ, scratchRayOrigin)
        scratchRayEnd[0] = hit.worldHitX
        scratchRayEnd[1] = hit.worldHitY
        scratchRayEnd[2] = hit.worldHitZ

        val alpha = hand.visibilityAlpha.coerceIn(0f, 1f)
        if (hit.isGrabbed) {
            drawDualLayerLaserBeam(
                origin = scratchRayOrigin, target = scratchRayEnd,
                coreRadius = 0.0016f, haloRadius = 0.0044f,
                haloR = 0.28f, haloG = 0.98f, haloB = 0.90f,
                haloAlpha = 0.42f * alpha, coreAlpha = 0.94f * alpha,
                vpMatrix = vpMatrix
            )
            drawReticleAtHit(
                origin = scratchRayOrigin, hitPos = scratchRayEnd,
                dotRadius = 0.012f, ringRadius = 0.026f,
                r = 0.36f, g = 1.0f, b = 0.92f,
                alpha = 0.92f * alpha, vpMatrix = vpMatrix
            )
        } else {
            drawDualLayerLaserBeam(
                origin = scratchRayOrigin, target = scratchRayEnd,
                coreRadius = 0.0011f, haloRadius = 0.0032f,
                haloR = 1.0f, haloG = 0.74f, haloB = 0.30f,
                haloAlpha = 0.30f * alpha, coreAlpha = 0.84f * alpha,
                vpMatrix = vpMatrix
            )
            drawReticleAtHit(
                origin = scratchRayOrigin, hitPos = scratchRayEnd,
                dotRadius = 0.009f, ringRadius = 0.022f,
                r = 1.0f, g = 0.78f, b = 0.36f,
                alpha = 0.88f * alpha, vpMatrix = vpMatrix
            )
        }
    }

    private fun drawWidgetPointer(
        hand: TrackedHandPose,
        hit: WidgetRayHit,
        headTracker: VrHeadTracker,
        isGrabbing: Boolean,
        vpMatrix: FloatArray
    ) {
        headTracker.headLocalPointToWorld(hand.rayOriginX, hand.rayOriginY, hand.rayOriginZ, scratchRayOrigin)
        scratchRayEnd[0] = hit.worldHitX
        scratchRayEnd[1] = hit.worldHitY
        scratchRayEnd[2] = hit.worldHitZ

        val alpha = hand.visibilityAlpha.coerceIn(0f, 1f)
        if (isGrabbing || hand.isSelecting) {
            drawDualLayerLaserBeam(
                origin = scratchRayOrigin, target = scratchRayEnd,
                coreRadius = 0.0016f, haloRadius = 0.0044f,
                haloR = 0.28f, haloG = 0.98f, haloB = 0.95f,
                haloAlpha = 0.44f * alpha, coreAlpha = 0.95f * alpha,
                vpMatrix = vpMatrix
            )
            drawReticleAtHit(
                origin = scratchRayOrigin, hitPos = scratchRayEnd,
                dotRadius = 0.012f, ringRadius = 0.028f,
                r = 0.35f, g = 1.0f, b = 0.96f,
                alpha = 0.94f * alpha, vpMatrix = vpMatrix
            )
        } else {
            drawDualLayerLaserBeam(
                origin = scratchRayOrigin, target = scratchRayEnd,
                coreRadius = 0.0011f, haloRadius = 0.0032f,
                haloR = 0.38f, haloG = 0.88f, haloB = 1.0f,
                haloAlpha = 0.32f * alpha, coreAlpha = 0.86f * alpha,
                vpMatrix = vpMatrix
            )
            drawReticleAtHit(
                origin = scratchRayOrigin, hitPos = scratchRayEnd,
                dotRadius = 0.009f, ringRadius = 0.022f,
                r = if (hit.isOnBorder) 0.35f else 0.94f,
                g = if (hit.isOnBorder) 1.0f else 0.56f,
                b = 1.0f,
                alpha = 0.90f * alpha, vpMatrix = vpMatrix
            )
        }
    }

    /**
     * Subtle straight aiming guide ray when the hand is raised in empty space so you always
     * see exactly where your straight laser is pointing without abrupt blinking in/out!
     */
    private fun drawIdleGuideRay(
        hand: TrackedHandPose,
        headTracker: VrHeadTracker,
        vpMatrix: FloatArray
    ) {
        headTracker.headLocalPointToWorld(hand.rayOriginX, hand.rayOriginY, hand.rayOriginZ, scratchRayOrigin)
        headTracker.headLocalDirToWorld(hand.rayDirX, hand.rayDirY, hand.rayDirZ, scratchRayDirWorld)
        val rLen = sqrt(
            scratchRayDirWorld[0] * scratchRayDirWorld[0] +
                scratchRayDirWorld[1] * scratchRayDirWorld[1] +
                scratchRayDirWorld[2] * scratchRayDirWorld[2]
        ).coerceAtLeast(1e-5f)
        val guideLen = 0.58f
        scratchRayEnd[0] = scratchRayOrigin[0] + (scratchRayDirWorld[0] / rLen) * guideLen
        scratchRayEnd[1] = scratchRayOrigin[1] + (scratchRayDirWorld[1] / rLen) * guideLen
        scratchRayEnd[2] = scratchRayOrigin[2] + (scratchRayDirWorld[2] / rLen) * guideLen

        val alpha = hand.visibilityAlpha.coerceIn(0f, 1f)
        drawDualLayerLaserBeam(
            origin = scratchRayOrigin, target = scratchRayEnd,
            coreRadius = 0.00085f, haloRadius = 0.0024f,
            haloR = 0.52f, haloG = 0.78f, haloB = 1.0f,
            haloAlpha = 0.14f * alpha, coreAlpha = 0.42f * alpha,
            vpMatrix = vpMatrix
        )
    }

    /**
     * Renders a dead-straight, zero-taper dual-layer volumetric laser beam:
     * 1. Tiny glowing emitter spark right at the hand origin
     * 2. Razor-crisp bright white-tinted inner core cylinder
     * 3. Soft translucent neon outer halo sheath (depth-write off so core glows cleanly inside!)
     */
    private fun drawDualLayerLaserBeam(
        origin: FloatArray,
        target: FloatArray,
        coreRadius: Float,
        haloRadius: Float,
        haloR: Float,
        haloG: Float,
        haloB: Float,
        haloAlpha: Float,
        coreAlpha: Float,
        vpMatrix: FloatArray
    ) {
        // Emitter origin bead anchored cleanly to hand
        GLES30.glUniform3f(locBaseColor, 0.85f + haloR * 0.15f, 0.88f + haloG * 0.12f, 0.92f + haloB * 0.08f)
        GLES30.glUniform3f(locRimColor, 1.0f, 1.0f, 1.0f)
        GLES30.glUniform1f(locEmissive, 1.15f)
        GLES30.glUniform1f(locAlpha, coreAlpha)
        drawJointSphere(origin, coreRadius * 2.6f, vpMatrix)

        // Inner razor-sharp luminous laser core (uniform diameter end-to-end!)
        GLES30.glUniform3f(locBaseColor, 0.75f + haloR * 0.25f, 0.80f + haloG * 0.20f, 0.85f + haloB * 0.15f)
        GLES30.glUniform3f(locRimColor, 1.0f, 1.0f, 1.0f)
        GLES30.glUniform1f(locEmissive, 1.35f)
        GLES30.glUniform1f(locAlpha, coreAlpha)
        drawUniformLaserSegment(origin, target, coreRadius, vpMatrix)

        // Outer soft neon glow sheath
        GLES30.glDepthMask(false)
        GLES30.glUniform3f(locBaseColor, haloR, haloG, haloB)
        GLES30.glUniform3f(locRimColor, haloR * 0.85f + 0.15f, haloG * 0.85f + 0.15f, haloB * 0.85f + 0.15f)
        GLES30.glUniform1f(locEmissive, 0.95f)
        GLES30.glUniform1f(locAlpha, haloAlpha)
        drawUniformLaserSegment(origin, target, haloRadius, vpMatrix)
        GLES30.glDepthMask(true)
    }

    /**
     * Renders a crisp glowing dot + concentric 3D reticle ring aligned perpendicular to the incoming laser!
     */
    private fun drawReticleAtHit(
        origin: FloatArray,
        hitPos: FloatArray,
        dotRadius: Float,
        ringRadius: Float,
        r: Float,
        g: Float,
        b: Float,
        alpha: Float,
        vpMatrix: FloatArray
    ) {
        // Center precision impact dot
        GLES30.glUniform3f(locBaseColor, 0.85f + r * 0.15f, 0.85f + g * 0.15f, 0.85f + b * 0.15f)
        GLES30.glUniform3f(locRimColor, 1.0f, 1.0f, 1.0f)
        GLES30.glUniform1f(locEmissive, 1.35f)
        GLES30.glUniform1f(locAlpha, alpha)
        drawJointSphere(hitPos, dotRadius, vpMatrix)

        // Concentric 3D reticle ring facing directly back along the laser ray
        val dx = origin[0] - hitPos[0]
        val dy = origin[1] - hitPos[1]
        val dz = origin[2] - hitPos[2]
        val len = sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(1e-4f)
        val nx = dx / len; val ny = dy / len; val nz = dz / len

        val refX: Float; val refY: Float; val refZ: Float
        if (kotlin.math.abs(ny) < 0.92f) {
            refX = 0f; refY = 1f; refZ = 0f
        } else {
            refX = 1f; refY = 0f; refZ = 0f
        }
        var sx = refY * nz - refZ * ny
        var sy = refZ * nx - refX * nz
        var sz = refX * ny - refY * nx
        val sLen = sqrt(sx * sx + sy * sy + sz * sz).coerceAtLeast(1e-5f)
        sx /= sLen; sy /= sLen; sz /= sLen

        val fx = ny * sz - nz * sy
        val fy = nz * sx - nx * sz
        val fz = nx * sy - ny * sx

        // Slight 6mm pull toward user prevents z-fighting with screen/widget glass!
        val rx = hitPos[0] + nx * 0.006f
        val ry = hitPos[1] + ny * 0.006f
        val rz = hitPos[2] + nz * 0.006f

        modelMatrix[0] = sx * ringRadius; modelMatrix[1] = sy * ringRadius; modelMatrix[2] = sz * ringRadius; modelMatrix[3] = 0f
        modelMatrix[4] = nx * ringRadius; modelMatrix[5] = ny * ringRadius; modelMatrix[6] = nz * ringRadius; modelMatrix[7] = 0f
        modelMatrix[8] = fx * ringRadius; modelMatrix[9] = fy * ringRadius; modelMatrix[10] = fz * ringRadius; modelMatrix[11] = 0f
        modelMatrix[12] = rx;             modelMatrix[13] = ry;             modelMatrix[14] = rz;             modelMatrix[15] = 1f

        GLES30.glUniform3f(locBaseColor, r, g, b)
        GLES30.glUniform3f(locRimColor, 1.0f, 1.0f, 1.0f)
        GLES30.glUniform1f(locEmissive, 1.15f)
        GLES30.glUniform1f(locAlpha, alpha * 0.88f)
        drawIndexedMesh(unitReticleRingMesh, vpMatrix)
    }

    private fun drawUniformLaserSegment(pA: FloatArray, pB: FloatArray, radius: Float, vpMatrix: FloatArray) {
        val dx = pB[0] - pA[0]
        val dy = pB[1] - pA[1]
        val dz = pB[2] - pA[2]
        val len = sqrt(dx * dx + dy * dy + dz * dz)
        if (len < 0.004f) return

        val ux = dx / len; val uy = dy / len; val uz = dz / len
        val refX: Float; val refY: Float; val refZ: Float
        if (kotlin.math.abs(uy) < 0.92f) {
            refX = 0f; refY = 1f; refZ = 0f
        } else {
            refX = 1f; refY = 0f; refZ = 0f
        }
        var sx = refY * uz - refZ * uy
        var sy = refZ * ux - refX * uz
        var sz = refX * uy - refY * ux
        val sLen = sqrt(sx * sx + sy * sy + sz * sz).coerceAtLeast(1e-5f)
        sx /= sLen; sy /= sLen; sz /= sLen

        val fx = uy * sz - uz * sy
        val fy = uz * sx - ux * sz
        val fz = ux * sy - uy * sx

        modelMatrix[0] = sx * radius; modelMatrix[1] = sy * radius; modelMatrix[2] = sz * radius; modelMatrix[3] = 0f
        modelMatrix[4] = ux * len;    modelMatrix[5] = uy * len;    modelMatrix[6] = uz * len;    modelMatrix[7] = 0f
        modelMatrix[8] = fx * radius; modelMatrix[9] = fy * radius; modelMatrix[10] = fz * radius; modelMatrix[11] = 0f
        modelMatrix[12] = pA[0];      modelMatrix[13] = pA[1];      modelMatrix[14] = pA[2];      modelMatrix[15] = 1f

        drawIndexedMesh(unitLaserCylinderMesh, vpMatrix)
    }

    private fun drawJointSphere(pos: FloatArray, radius: Float, vpMatrix: FloatArray) {
        Matrix.setIdentityM(modelMatrix, 0)
        Matrix.translateM(modelMatrix, 0, pos[0], pos[1], pos[2])
        Matrix.scaleM(modelMatrix, 0, radius, radius, radius)
        drawIndexedMesh(unitSphereMesh, vpMatrix)
    }

    private fun drawBoneSegment(pA: FloatArray, pB: FloatArray, radius: Float, vpMatrix: FloatArray) {
        val dx = pB[0] - pA[0]
        val dy = pB[1] - pA[1]
        val dz = pB[2] - pA[2]
        val len = sqrt(dx * dx + dy * dy + dz * dz)
        if (len < 0.002f) return

        // Unit Y axis of bone points from pA -> pB
        val ux = dx / len; val uy = dy / len; val uz = dz / len
        scratchDir[0] = ux; scratchDir[1] = uy; scratchDir[2] = uz

        // Build stable orthonormal frame (side, dir, fwd)
        val refX: Float; val refY: Float; val refZ: Float
        if (kotlin.math.abs(uy) < 0.92f) {
            refX = 0f; refY = 1f; refZ = 0f
        } else {
            refX = 1f; refY = 0f; refZ = 0f
        }

        // side = normalize(ref x dir)
        var sx = refY * uz - refZ * uy
        var sy = refZ * ux - refX * uz
        var sz = refX * uy - refY * ux
        val sLen = sqrt(sx * sx + sy * sy + sz * sz).coerceAtLeast(1e-5f)
        sx /= sLen; sy /= sLen; sz /= sLen
        scratchSide[0] = sx; scratchSide[1] = sy; scratchSide[2] = sz

        // fwd = dir x side
        val fx = uy * sz - uz * sy
        val fy = uz * sx - ux * sz
        val fz = ux * sy - uy * sx
        scratchFwd[0] = fx; scratchFwd[1] = fy; scratchFwd[2] = fz

        // Column-major Model Matrix = Translate(pA) * Basis(side*r, dir*len, fwd*r)
        modelMatrix[0] = sx * radius; modelMatrix[1] = sy * radius; modelMatrix[2] = sz * radius; modelMatrix[3] = 0f
        modelMatrix[4] = ux * len;    modelMatrix[5] = uy * len;    modelMatrix[6] = uz * len;    modelMatrix[7] = 0f
        modelMatrix[8] = fx * radius; modelMatrix[9] = fy * radius; modelMatrix[10] = fz * radius; modelMatrix[11] = 0f
        modelMatrix[12] = pA[0];      modelMatrix[13] = pA[1];      modelMatrix[14] = pA[2];      modelMatrix[15] = 1f

        drawIndexedMesh(unitCapsuleMesh, vpMatrix)
    }

    private fun drawIndexedMesh(mesh: IndexedNormalMesh, vpMatrix: FloatArray) {
        Matrix.multiplyMM(mvpMatrix, 0, vpMatrix, 0, modelMatrix, 0)
        GLES30.glUniformMatrix4fv(locModel, 1, false, modelMatrix, 0)
        GLES30.glUniformMatrix4fv(locMvp, 1, false, mvpMatrix, 0)

        val stride = 6 * 4
        mesh.vertexBuffer.position(0)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, stride, mesh.vertexBuffer)

        mesh.vertexBuffer.position(3)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, stride, mesh.vertexBuffer)

        mesh.indexBuffer.position(0)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, mesh.indexCount, GLES30.GL_UNSIGNED_SHORT, mesh.indexBuffer)

        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
    }

    private fun createUnitSphereMesh(stacks: Int, slices: Int): IndexedNormalMesh {
        val verts = ArrayList<Float>()
        val inds = ArrayList<Short>()
        for (i in 0..stacks) {
            val phi = PI * i / stacks
            val sinPhi = sin(phi).toFloat()
            val cosPhi = cos(phi).toFloat()
            for (j in 0..slices) {
                val theta = 2.0 * PI * j / slices
                val x = sinPhi * cos(theta).toFloat()
                val y = cosPhi
                val z = sinPhi * sin(theta).toFloat()
                verts.add(x); verts.add(y); verts.add(z)
                verts.add(x); verts.add(y); verts.add(z)
            }
        }
        val ring = slices + 1
        for (i in 0 until stacks) {
            for (j in 0 until slices) {
                val a = (i * ring + j).toShort()
                val b = ((i + 1) * ring + j).toShort()
                val c = ((i + 1) * ring + j + 1).toShort()
                val d = (i * ring + j + 1).toShort()
                inds.add(a); inds.add(b); inds.add(c)
                inds.add(a); inds.add(c); inds.add(d)
            }
        }
        return toMesh(verts, inds)
    }

    private fun createTaperedBoneCylinderMesh(slices: Int, topScale: Float): IndexedNormalMesh {
        val verts = ArrayList<Float>()
        val inds = ArrayList<Short>()
        for (j in 0..slices) {
            val theta = 2.0 * PI * j / slices
            val cx = cos(theta).toFloat()
            val cz = sin(theta).toFloat()
            // Bottom ring (y = 0, r = 1.0)
            verts.add(cx); verts.add(0f); verts.add(cz)
            verts.add(cx); verts.add(0.08f); verts.add(cz)
            // Top ring (y = 1, r = topScale)
            verts.add(cx * topScale); verts.add(1f); verts.add(cz * topScale)
            verts.add(cx); verts.add(0.08f); verts.add(cz)
        }
        for (j in 0 until slices) {
            val b0 = (j * 2).toShort()
            val t0 = (j * 2 + 1).toShort()
            val b1 = ((j + 1) * 2).toShort()
            val t1 = ((j + 1) * 2 + 1).toShort()
            inds.add(b0); inds.add(b1); inds.add(t1)
            inds.add(b0); inds.add(t1); inds.add(t0)
        }
        return toMesh(verts, inds)
    }

    /**
     * Builds a smooth unit-radius 3D torus ring lying in the XZ plane (normal along +Y)
     * for the holographic laser impact reticle.
     */
    private fun createReticleTorusMesh(majorSegs: Int, minorSegs: Int, tubeRatio: Float): IndexedNormalMesh {
        val verts = ArrayList<Float>()
        val inds = ArrayList<Short>()
        val majorR = 1.0f
        val minorR = tubeRatio
        for (i in 0..majorSegs) {
            val u = 2.0 * PI * i / majorSegs
            val cosU = cos(u).toFloat()
            val sinU = sin(u).toFloat()
            for (j in 0..minorSegs) {
                val v = 2.0 * PI * j / minorSegs
                val cosV = cos(v).toFloat()
                val sinV = sin(v).toFloat()
                val r = majorR + minorR * cosV
                val x = r * cosU
                val y = minorR * sinV
                val z = r * sinU
                val nx = cosV * cosU
                val ny = sinV
                val nz = cosV * sinU
                verts.add(x); verts.add(y); verts.add(z)
                verts.add(nx); verts.add(ny); verts.add(nz)
            }
        }
        val ring = minorSegs + 1
        for (i in 0 until majorSegs) {
            for (j in 0 until minorSegs) {
                val a = (i * ring + j).toShort()
                val b = ((i + 1) * ring + j).toShort()
                val c = ((i + 1) * ring + j + 1).toShort()
                val d = (i * ring + j + 1).toShort()
                inds.add(a); inds.add(b); inds.add(c)
                inds.add(a); inds.add(c); inds.add(d)
            }
        }
        return toMesh(verts, inds)
    }

    private fun toMesh(verts: List<Float>, inds: List<Short>): IndexedNormalMesh {
        val vb = ByteBuffer.allocateDirect(verts.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        for (v in verts) vb.put(v)
        vb.position(0)
        val ib = ByteBuffer.allocateDirect(inds.size * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
        for (i in inds) ib.put(i)
        ib.position(0)
        return IndexedNormalMesh(vb, ib, inds.size)
    }

    companion object {
        // [startJoint, endJoint, radiusTier]
        private val PHALANX_BONES = arrayOf(
            // Thumb
            intArrayOf(0, 1, 0), intArrayOf(1, 2, 0), intArrayOf(2, 3, 1), intArrayOf(3, 4, 2),
            // Index
            intArrayOf(5, 6, 1), intArrayOf(6, 7, 2), intArrayOf(7, 8, 3),
            // Middle
            intArrayOf(9, 10, 1), intArrayOf(10, 11, 2), intArrayOf(11, 12, 3),
            // Ring
            intArrayOf(13, 14, 1), intArrayOf(14, 15, 2), intArrayOf(15, 16, 3),
            // Pinky
            intArrayOf(17, 18, 2), intArrayOf(18, 19, 3), intArrayOf(19, 20, 4)
        )

        // Anatomical phalanx radii (meters) — sleek realistic adult proportions
        private val BONE_RADII = floatArrayOf(
            0.0120f, // 0: Thumb metacarpal/base
            0.0090f, // 1: Proximal phalanx
            0.0076f, // 2: Middle phalanx / Thumb IP
            0.0066f, // 3: Distal phalanx
            0.0058f  // 4: Pinky distal
        )

        // Anatomical joint sphere radii for all 21 landmarks (meters)
        private val JOINT_RADII = floatArrayOf(
            0.0145f,                                     // 0: Wrist
            0.0118f, 0.0102f, 0.0086f, 0.0076f,          // 1-4: Thumb
            0.0100f, 0.0086f, 0.0074f, 0.0068f,          // 5-8: Index
            0.0102f, 0.0088f, 0.0076f, 0.0069f,          // 9-12: Middle
            0.0096f, 0.0082f, 0.0071f, 0.0065f,          // 13-16: Ring
            0.0088f, 0.0074f, 0.0064f, 0.0059f           // 17-20: Pinky
        )
    }
}
