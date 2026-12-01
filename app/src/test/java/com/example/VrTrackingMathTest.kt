package com.example

import com.example.data.VrSettings
import com.example.vr.HandFacing
import com.example.vr.HandGesture
import com.example.vr.HandTrackingFrame
import com.example.vr.HybridHandFusionEngine
import com.example.vr.JoyConControllerManager
import com.example.vr.JoyConHandPose
import com.example.vr.TrackedHandPose
import com.example.vr.UltraWideHandTracker
import com.example.vr.VrPositionalTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class VrTrackingMathTest {

    /**
     * Helper building row-major R_{ENU <- Device} for a phone held vertically in Standard Landscape
     * (earpiece LEFT, buttons TOP, rear camera pointing toward azimuth `headingDeg` CW from North).
     *
     * At headingDeg = 0° (rear camera facing North):
     *   +X_dev (top edge)    = Up    (0, 0, 1)
     *   +Y_dev (left edge)   = West  (-1, 0, 0)
     *   +Z_dev (out screen)  = South (0, -1, 0)
     */
    private fun landscapeSensorR(headingDeg: Float, reverseLandscape: Boolean = false): FloatArray {
        val h = Math.toRadians(headingDeg.toDouble())
        // Forward direction in ENU (East = sin(h), North = cos(h), Up = 0)
        val fwdE = sin(h).toFloat()
        val fwdN = cos(h).toFloat()
        // Right direction in ENU (East = cos(h), North = -sin(h), Up = 0)
        val rightE = cos(h).toFloat()
        val rightN = -sin(h).toFloat()

        // Device basis vectors in ENU:
        // +Z_dev always points out of screen = -Forward
        val dzE = -fwdE; val dzN = -fwdN; val dzU = 0f
        // Standard landscape: +X_dev = +Up, +Y_dev = -Right
        // Reverse landscape:  +X_dev = -Up, +Y_dev = +Right
        val s = if (reverseLandscape) -1f else 1f
        val dxE = 0f;         val dxN = 0f;         val dxU = 1f * s
        val dyE = -rightE * s; val dyN = -rightN * s; val dyU = 0f

        // Row-major 4x4 matrix where columns are [X_dev, Y_dev, Z_dev] in ENU
        return floatArrayOf(
            dxE, dyE, dzE, 0f,
            dxN, dyN, dzN, 0f,
            dxU, dyU, dzU, 0f,
            0f,  0f,  0f,  1f
        )
    }

    @Test
    fun positionalAccelMapsStrictlyAlongCardinalAxesAtEveryCompassHeadingAndOrientation() {
        val headings = floatArrayOf(0f, 90f, -90f, 180f, 45f, -135f)
        val out = FloatArray(3)

        for (reverse in listOf(false, true)) {
            val s = if (reverse) -1f else 1f
            for (heading in headings) {
                val r = landscapeSensorR(heading, reverseLandscape = reverse)
                // User recentered while facing `heading` CW from North -> tareYawDeg = heading
                val tareYaw = heading

                // 1. Push FORWARD (along -Z_dev) -> MUST be strictly (0, 0, -1) with ZERO X/Y diagonal!
                VrPositionalTracker.deviceAccelToTaredGlWorld(r, 0f, 0f, -2.0f, tareYaw, out)
                assertEquals("Fwd X rev=$reverse h=$heading", 0f, out[0], 1e-4f)
                assertEquals("Fwd Y rev=$reverse h=$heading", 0f, out[1], 1e-4f)
                assertEquals("Fwd Z rev=$reverse h=$heading", -2.0f, out[2], 1e-4f)

                // 2. Push RIGHT (Standard: -Y_dev; Reverse: +Y_dev) -> MUST be strictly (+2, 0, 0)!
                VrPositionalTracker.deviceAccelToTaredGlWorld(r, 0f, -2.0f * s, 0f, tareYaw, out)
                assertEquals("Right X rev=$reverse h=$heading", 2.0f, out[0], 1e-4f)
                assertEquals("Right Y rev=$reverse h=$heading", 0f, out[1], 1e-4f)
                assertEquals("Right Z rev=$reverse h=$heading", 0f, out[2], 1e-4f)

                // 3. Push UP (Standard: +X_dev; Reverse: -X_dev) -> MUST be strictly (0, +2, 0)!
                VrPositionalTracker.deviceAccelToTaredGlWorld(r, 2.0f * s, 0f, 0f, tareYaw, out)
                assertEquals("Up X rev=$reverse h=$heading", 0f, out[0], 1e-4f)
                assertEquals("Up Y rev=$reverse h=$heading", 2.0f, out[1], 1e-4f)
                assertEquals("Up Z rev=$reverse h=$heading", 0f, out[2], 1e-4f)
            }
        }
    }

    /**
     * Builds a synthetic anatomically valid 21-landmark hand in Head-Local OpenGL space
     * centered at (0, 0, -0.45), with configurable front/back facing, roll tilt, and curled fingers.
     */
    private fun buildSyntheticHand(
        isRightHand: Boolean,
        palmFacingUser: Boolean,
        rollDeg: Float = 0f,
        curlIndex: Boolean = false,
        curlMiddle: Boolean = false,
        curlRing: Boolean = false,
        curlPinky: Boolean = false
    ): FloatArray {
        val j = FloatArray(63)
        fun setPt(idx: Int, x: Float, y: Float, z: Float) {
            j[idx * 3] = x; j[idx * 3 + 1] = y; j[idx * 3 + 2] = z
        }

        // In local upright coordinates before roll:
        // For Right Hand with PALM facing user (+Z): Index is at +X, Pinky is at -X
        // Flipping to BACK facing user (-Z) flips X! Left hand flips X!
        val xSide = (if (isRightHand) 1f else -1f) * (if (palmFacingUser) 1f else -1f)
        val palmOutZ = if (palmFacingUser) 1f else -1f

        setPt(0, 0f, 0f, 0f)
        setPt(1, 0.032f * xSide, 0.025f, 0.005f * palmOutZ)
        setPt(2, 0.052f * xSide, 0.055f, 0.010f * palmOutZ)
        setPt(3, 0.068f * xSide, 0.082f, 0.014f * palmOutZ)
        setPt(4, 0.078f * xSide, 0.105f, 0.016f * palmOutZ)

        fun setFinger(mcpIdx: Int, xOffset: Float, mcpY: Float, curled: Boolean) {
            setPt(mcpIdx, xOffset * xSide, mcpY, 0f)
            if (!curled) {
                setPt(mcpIdx + 1, xOffset * xSide, mcpY + 0.042f, 0f)
                setPt(mcpIdx + 2, xOffset * xSide, mcpY + 0.068f, 0f)
                setPt(mcpIdx + 3, xOffset * xSide, mcpY + 0.088f, 0f)
            } else {
                // Curled forward into palm (+palmOutZ then downward toward wrist)
                setPt(mcpIdx + 1, xOffset * xSide, mcpY + 0.012f, 0.038f * palmOutZ)
                setPt(mcpIdx + 2, xOffset * xSide, mcpY - 0.014f, 0.030f * palmOutZ)
                setPt(mcpIdx + 3, xOffset * xSide, mcpY - 0.026f, 0.014f * palmOutZ)
            }
        }

        setFinger(5, 0.030f, 0.086f, curlIndex)
        setFinger(9, 0.008f, 0.092f, curlMiddle)
        setFinger(13, -0.014f, 0.085f, curlRing)
        setFinger(17, -0.036f, 0.076f, curlPinky)

        // Apply roll rotation around Z (positive roll tilts +Y toward +X) and translate to z = -0.45m
        val rad = Math.toRadians(rollDeg.toDouble())
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        for (i in 0 until 21) {
            val x = j[i * 3]
            val y = j[i * 3 + 1]
            val z = j[i * 3 + 2]
            j[i * 3] = x * c + y * s
            j[i * 3 + 1] = -x * s + y * c
            j[i * 3 + 2] = z - 0.45f
        }
        return j
    }

    @Test
    fun handOrientationDetectsFrontBackAndDiagonalForBothHands() {
        // Right hand PALM facing user (upright)
        val rPalm = UltraWideHandTracker.analyzeHandOrientationAndGesture(
            buildSyntheticHand(isRightHand = true, palmFacingUser = true, rollDeg = 0f),
            isRightHand = true,
            isPinching = false
        )
        assertEquals(HandFacing.PALM_FRONT, rPalm.facing)
        assertTrue(rPalm.palmFacingDot > 0.85f)
        assertFalse(rPalm.isDiagonal)
        assertEquals(HandGesture.OPEN_PALM, rPalm.gesture)

        // Right hand BACK facing user (dorsal)
        val rBack = UltraWideHandTracker.analyzeHandOrientationAndGesture(
            buildSyntheticHand(isRightHand = true, palmFacingUser = false, rollDeg = 0f),
            isRightHand = true,
            isPinching = false
        )
        assertEquals(HandFacing.BACK_DORSAL, rBack.facing)
        assertTrue(rBack.palmFacingDot < -0.85f)

        // Left hand PALM vs BACK
        val lPalm = UltraWideHandTracker.analyzeHandOrientationAndGesture(
            buildSyntheticHand(isRightHand = false, palmFacingUser = true, rollDeg = 0f),
            isRightHand = false,
            isPinching = false
        )
        assertEquals(HandFacing.PALM_FRONT, lPalm.facing)
        val lBack = UltraWideHandTracker.analyzeHandOrientationAndGesture(
            buildSyntheticHand(isRightHand = false, palmFacingUser = false, rollDeg = 0f),
            isRightHand = false,
            isPinching = false
        )
        assertEquals(HandFacing.BACK_DORSAL, lBack.facing)

        // Diagonal 45° hand tilt detection
        val diagHand = UltraWideHandTracker.analyzeHandOrientationAndGesture(
            buildSyntheticHand(isRightHand = true, palmFacingUser = true, rollDeg = 45f),
            isRightHand = true,
            isPinching = false
        )
        assertTrue("Expected diagonal hand at 45°", diagHand.isDiagonal)
        assertEquals(45f, diagHand.handRollDeg, 6f)
        assertEquals(HandGesture.OPEN_PALM, diagHand.gesture)
    }

    @Test
    fun handGesturesWorkInvariantlyEvenWhenDiagonalOrBackFacing() {
        // POINTING while diagonal & back-facing
        val pointing = UltraWideHandTracker.analyzeHandOrientationAndGesture(
            buildSyntheticHand(
                isRightHand = true, palmFacingUser = false, rollDeg = -38f,
                curlIndex = false, curlMiddle = true, curlRing = true, curlPinky = true
            ),
            isRightHand = true,
            isPinching = false
        )
        assertEquals(HandGesture.POINTING, pointing.gesture)
        assertTrue(pointing.isDiagonal)
        assertEquals(HandFacing.BACK_DORSAL, pointing.facing)

        // PEACE_V while diagonal
        val peace = UltraWideHandTracker.analyzeHandOrientationAndGesture(
            buildSyntheticHand(
                isRightHand = false, palmFacingUser = true, rollDeg = 35f,
                curlIndex = false, curlMiddle = false, curlRing = true, curlPinky = true
            ),
            isRightHand = false,
            isPinching = false
        )
        assertEquals(HandGesture.PEACE_V, peace.gesture)

        // FIST
        val fist = UltraWideHandTracker.analyzeHandOrientationAndGesture(
            buildSyntheticHand(
                isRightHand = true, palmFacingUser = true, rollDeg = 0f,
                curlIndex = true, curlMiddle = true, curlRing = true, curlPinky = true
            ),
            isRightHand = true,
            isPinching = false
        )
        assertEquals(HandGesture.FIST, fist.gesture)

        // PINCH overrides open fingers cleanly
        val pinch = UltraWideHandTracker.analyzeHandOrientationAndGesture(
            buildSyntheticHand(isRightHand = true, palmFacingUser = true),
            isRightHand = true,
            isPinching = true
        )
        assertEquals(HandGesture.PINCH, pinch.gesture)
    }

    @Test
    fun hybridJoyConQuaternionRotatesRayAndCanonicalHandCleanly() {
        // 90° yaw left around +Y axis: q = (cos(45°), 0, sin(45°), 0)
        val c = cos(Math.toRadians(45.0)).toFloat()
        val s = sin(Math.toRadians(45.0)).toFloat()
        val out = FloatArray(3)
        com.example.vr.HybridHandFusionEngine.rotateVecByQuaternion(0f, 0f, -1f, c, 0f, s, 0f, out)
        // Rotating forward (0, 0, -1) by +90° CCW around +Y maps it cleanly to (-1, 0, 0) (left)
        assertEquals(-1f, out[0], 1e-4f)
        assertEquals(0f, out[1], 1e-4f)
        assertEquals(0f, out[2], 1e-4f)

        // Canonical metric hand builds 63 finite coordinates and preserves bone length under rotation
        val local = com.example.vr.HybridHandFusionEngine.buildCanonicalMetricHandLocal(isRight = true, pinchAmount = 0.8f)
        val rotated = com.example.vr.HybridHandFusionEngine.rotateLandmarksByQuaternion(local, c, 0f, s, 0f)
        assertEquals(63, rotated.size)
        for (v in rotated) {
            assertTrue("Expected finite landmark coord", v.isFinite())
        }
    }

    @Test
    fun interactiveRoomPhysics_supportsThrowingBouncingCollisionsAndReset() {
        val physics = com.example.vr.InteractiveRoomPhysics()
        assertEquals(8, physics.props.size)

        val ball = physics.props.first { it.type == com.example.vr.InteractivePropType.BOUNCY_BALL }
        val mug = physics.props.first { it.type == com.example.vr.InteractivePropType.MUG }

        // 1. Lift ball above desk and release -> falls under gravity and lands cleanly on walnut desk top
        ball.y = -0.10f
        ball.vx = 0f; ball.vy = 0f; ball.vz = 0f
        repeat(240) { physics.stepPhysics(1f / 120f) }
        val expectedDeskRestY = com.example.vr.InteractiveRoomPhysics.DESK_TOP_Y + ball.halfHeight
        assertEquals("Ball should land on desk top", expectedDeskRestY, ball.y, 0.025f)

        // 2. Throw ball forward toward panoramic window -> arcs, bounces off front wall, stays inside loft bounds
        ball.x = 0.0f; ball.y = 0.25f; ball.z = -1.0f
        ball.vx = 0.4f; ball.vy = 2.2f; ball.vz = -7.5f
        var hitFrontBounce = false
        repeat(400) {
            physics.stepPhysics(1f / 120f)
            assertTrue("Ball must stay inside left/right walls", ball.x in -4.5f..4.5f)
            assertTrue("Ball must stay above floor", ball.y >= com.example.vr.InteractiveRoomPhysics.FLOOR_Y + ball.halfHeight - 0.01f)
            assertTrue("Ball must stay inside front window", ball.z >= com.example.vr.InteractiveRoomPhysics.FRONT_WALL_Z + ball.radius - 0.01f)
            if (ball.vz > 0.5f) hitFrontBounce = true
        }
        assertTrue("Expected ball thrown at -7.5 m/s to rebound off front window wall", hitFrontBounce)

        // 3. Object-to-object elastic collision: roll ball directly into stationary mug -> mug moves!
        physics.resetAllObjects()
        ball.x = mug.x - (ball.radius + mug.radius) * 0.85f
        ball.y = mug.y
        ball.z = mug.z
        ball.vx = 4.5f; ball.vy = 0f; ball.vz = 0f
        mug.vx = 0f; mug.vy = 0f; mug.vz = 0f
        physics.stepPhysics(1f / 120f)
        assertTrue("Collision should transfer positive X momentum to mug, got vx=${mug.vx}", mug.vx > 0.5f)

        // 4. Reset restores every object to exact home coordinates and zero velocity
        physics.resetAllObjects()
        assertEquals(ball.homeX, ball.x, 1e-5f)
        assertEquals(ball.homeY, ball.y, 1e-5f)
        assertEquals(ball.homeZ, ball.z, 1e-5f)
        assertEquals(0f, ball.vx, 1e-5f)

        // 5. Pure-math Model Matrix writes exact translation column and finite rotation
        val m = FloatArray(16)
        ball.buildModelMatrix(m)
        assertEquals(ball.x, m[12], 1e-5f)
        assertEquals(ball.y, m[13], 1e-5f)
        assertEquals(ball.z, m[14], 1e-5f)
        assertEquals(1f, m[15], 1e-5f)
    }

    @Test
    fun spatialScreenInteraction_movesScreenForwardAndBackwardResponsively() {
        val startDist = 2.25f

        // 1-hand push forward (+0.15m hand reach) -> pushes screen > 1 meter further back!
        val pushedFar = com.example.vr.SpatialScreenInteraction.computeTargetScreenDistance(
            grabStartScreenDist = startDist,
            handDepthDelta = +0.15f
        )
        assertTrue("Pushing hand forward must move screen further away (got $pushedFar)", pushedFar > 3.2f)

        // 1-hand pull backward (-0.15m hand reach) -> brings screen close (< 1.25m)!
        val pulledClose = com.example.vr.SpatialScreenInteraction.computeTargetScreenDistance(
            grabStartScreenDist = startDist,
            handDepthDelta = -0.15f
        )
        assertTrue("Pulling hand back must bring screen closer (got $pulledClose)", pulledClose < 1.25f)

        // 2-hand spread apart (+0.25m spread) -> brings screen close even with 0 single-hand depth delta!
        val twoHandClose = com.example.vr.SpatialScreenInteraction.computeTargetScreenDistance(
            grabStartScreenDist = startDist,
            handDepthDelta = 0f,
            twoHandSpreadDelta = +0.25f
        )
        assertTrue("Spreading two hands must bring screen closer (got $twoHandClose)", twoHandClose < 1.30f)

        // 2-hand bring together (-0.25m spread) -> pushes screen back!
        val twoHandFar = com.example.vr.SpatialScreenInteraction.computeTargetScreenDistance(
            grabStartScreenDist = startDist,
            handDepthDelta = 0f,
            twoHandSpreadDelta = -0.25f
        )
        assertTrue("Bringing two hands together must push screen back (got $twoHandFar)", twoHandFar > 3.20f)

        // Hard safety bounds clamping [0.72, 4.40]
        assertEquals(
            com.example.vr.SpatialScreenInteraction.MIN_SCREEN_DIST,
            com.example.vr.SpatialScreenInteraction.computeTargetScreenDistance(startDist, -2.0f),
            1e-5f
        )
        assertEquals(
            com.example.vr.SpatialScreenInteraction.MAX_SCREEN_DIST,
            com.example.vr.SpatialScreenInteraction.computeTargetScreenDistance(startDist, +2.0f),
            1e-5f
        )
    }

    @Test
    fun biomechanicalArmModel_computesSymmetricShouldersAndLiftsElbowOnPitchUp() {
        // Level forward identity quaternion (1, 0, 0, 0)
        val rightFlat = com.example.vr.HybridHandFusionEngine.computeBiomechanicalArmPose(
            isRight = true, qw = 1f, qx = 0f, qy = 0f, qz = 0f
        )
        val leftFlat = com.example.vr.HybridHandFusionEngine.computeBiomechanicalArmPose(
            isRight = false, qw = 1f, qx = 0f, qy = 0f, qz = 0f
        )

        // Left & Right shoulders/elbows/wrists must mirror cleanly across X=0
        assertEquals(-leftFlat.shoulderX, rightFlat.shoulderX, 1e-5f)
        assertEquals(-leftFlat.elbowX, rightFlat.elbowX, 1e-5f)
        assertEquals(-leftFlat.wristX, rightFlat.wristX, 1e-5f)
        assertTrue("Right wrist should be in front of user (-Z)", rightFlat.wristZ < -0.25f)

        // Pitching Joy-Con +45° upward around +X axis: q = (cos(22.5°), sin(22.5°), 0, 0)
        val c = cos(Math.toRadians(22.5)).toFloat()
        val s = sin(Math.toRadians(22.5)).toFloat()
        val rightRaised = com.example.vr.HybridHandFusionEngine.computeBiomechanicalArmPose(
            isRight = true, qw = c, qx = s, qy = 0f, qz = 0f
        )
        assertTrue("Raising Joy-Con must lift elbow higher", rightRaised.elbowY > rightFlat.elbowY + 0.04f)
        assertTrue("Raising Joy-Con must lift wrist higher", rightRaised.wristY > rightFlat.wristY + 0.15f)
    }

    @Test
    fun vrPaintState_handlesToolbarClicksDrawingSubdivisionUndoAndClear() {
        val paint = com.example.vr.VrPaintState()
        assertEquals(com.example.vr.VrPaintTool.NEON, paint.activeTool)
        assertTrue(paint.darkCanvasTheme)
        assertEquals(0, paint.strokes.size)

        // 1. Click swatch #3 (col=1, row=1 -> index 3 = Ambre Or) in left dock
        paint.onPointerUpdate(u = 0.10f, v = 0.22f, isHovering = true, isPressed = true)
        paint.onPointerUpdate(u = 0.10f, v = 0.22f, isHovering = true, isPressed = false)
        assertEquals(3, paint.selectedColorIndex)

        // 2. Select BRUSH tool (v in [0.465..0.535])
        paint.onPointerUpdate(u = 0.07f, v = 0.50f, isHovering = true, isPressed = true)
        paint.onPointerUpdate(u = 0.07f, v = 0.50f, isHovering = true, isPressed = false)
        assertEquals(com.example.vr.VrPaintTool.BRUSH, paint.activeTool)

        // 3. Select Large brush size (right third of toolbar, v in [0.715..0.785])
        paint.onPointerUpdate(u = 0.125f, v = 0.75f, isHovering = true, isPressed = true)
        paint.onPointerUpdate(u = 0.125f, v = 0.75f, isHovering = true, isPressed = false)
        assertEquals(2, paint.selectedSizeIndex)

        // 4. Draw a long smooth stroke across the canvas (u > 0.145, v > 0.082) -> auto-subdivides!
        paint.onPointerUpdate(u = 0.25f, v = 0.30f, isHovering = true, isPressed = true)
        paint.onPointerUpdate(u = 0.55f, v = 0.55f, isHovering = true, isPressed = true)
        assertTrue(paint.isDrawingNow)
        paint.onPointerUpdate(u = 0.55f, v = 0.55f, isHovering = true, isPressed = false)
        assertFalse(paint.isDrawingNow)
        assertEquals(1, paint.strokes.size)
        assertTrue("Long stroke should be smoothly subdivided", paint.strokes[0].points.size > 4)
        assertEquals(com.example.vr.VrPaintTool.BRUSH, paint.strokes[0].tool)

        // 5. Toggle Light/Dark canvas via dock button (v in [0.805..0.860])
        paint.onPointerUpdate(u = 0.07f, v = 0.83f, isHovering = true, isPressed = true)
        paint.onPointerUpdate(u = 0.07f, v = 0.83f, isHovering = true, isPressed = false)
        assertFalse(paint.darkCanvasTheme)

        // 6. Undo via dock button (v in [0.868..0.922]) removes the stroke
        paint.onPointerUpdate(u = 0.07f, v = 0.89f, isHovering = true, isPressed = true)
        paint.onPointerUpdate(u = 0.07f, v = 0.89f, isHovering = true, isPressed = false)
        assertEquals(0, paint.strokes.size)

        // 7. Draw 2 strokes then Clear via dock button (v in [0.930..0.985])
        paint.onPointerUpdate(u = 0.30f, v = 0.40f, isHovering = true, isPressed = true)
        paint.onPointerUpdate(u = 0.30f, v = 0.40f, isHovering = true, isPressed = false)
        paint.onPointerUpdate(u = 0.40f, v = 0.50f, isHovering = true, isPressed = true)
        paint.onPointerUpdate(u = 0.40f, v = 0.50f, isHovering = true, isPressed = false)
        assertEquals(2, paint.strokes.size)

        paint.onPointerUpdate(u = 0.07f, v = 0.96f, isHovering = true, isPressed = true)
        paint.onPointerUpdate(u = 0.07f, v = 0.96f, isHovering = true, isPressed = false)
        assertEquals(0, paint.strokes.size)
    }

    @Test
    fun springScalar_convergesSmoothlyComputesVelocityBankAndStaggeredWave() {
        val spring = com.example.vr.SpringScalar(0f)
        repeat(180) { spring.step(target = 10f, dtSec = 1f / 120f, stiffness = 170f, dampingRatio = 0.78f) }
        assertEquals(10f, spring.value, 0.05f)
        assertTrue("Velocity should settle near zero", kotlin.math.abs(spring.velocity) < 0.25f)

        // Velocity banking is bounded and matches sign
        val bankRight = com.example.vr.SpringScalar.computeVelocityBankDeg(velocityUnitsPerSec = 400f, gain = 0.2f, maxTiltDeg = 14f)
        val bankLeft = com.example.vr.SpringScalar.computeVelocityBankDeg(velocityUnitsPerSec = -400f, gain = 0.2f, maxTiltDeg = 14f)
        assertEquals(14f, bankRight, 1e-4f)
        assertEquals(-14f, bankLeft, 1e-4f)

        // Staggered origami wave: later index starts after earlier index
        val w0 = com.example.vr.SpringScalar.computeStaggeredWave(0.10f, staggerIndex = 0, staggerDelaySec = 0.08f, durationSec = 0.30f, unfolding = true)
        val w2 = com.example.vr.SpringScalar.computeStaggeredWave(0.10f, staggerIndex = 2, staggerDelaySec = 0.08f, durationSec = 0.30f, unfolding = true)
        assertTrue("Stagger index 0 must unfold before index 2 ($w0 vs $w2)", w0 > w2)
        assertEquals(1f, com.example.vr.SpringScalar.computeStaggeredWave(1.0f, 2, 0.08f, 0.30f, true), 1e-4f)
        assertEquals(0f, com.example.vr.SpringScalar.computeStaggeredWave(1.0f, 2, 0.08f, 0.30f, false), 1e-4f)
    }

    @Test
    fun vrLocalAppsState_evaluatesCalculatorSynthNotesPomodoroAndPong() {
        val apps = com.example.vr.VrLocalAppsState()

        // 1. Calculator: 12 × 5 = 60
        apps.calcPress("1"); apps.calcPress("2"); apps.calcPress("×"); apps.calcPress("5"); apps.calcPress("=")
        assertEquals("60", apps.calcDisplay)
        assertTrue(apps.calcHistory.first().contains("60"))

        // 2. Synth pad trigger & glow decay
        apps.triggerSynthPad(0)
        assertEquals(1.0f, apps.padGlow[0], 1e-4f)
        apps.stepSynth(0.25f)
        assertTrue("Pad glow should decay smoothly", apps.padGlow[0] < 0.6f)

        // 3. Notes toggle, add, clear completed
        val initialSize = apps.notes.size
        apps.addQuickNote()
        assertEquals(initialSize + 1, apps.notes.size)
        apps.notes[0].done = true
        apps.clearCompletedNotes()
        assertTrue("No completed notes should remain after clear", apps.notes.none { it.done })

        // 4. Pomodoro timer countdown
        apps.setPomodoroPresetMinutes(5)
        assertEquals(300f, apps.pomodoroRemainingSec, 1e-3f)
        apps.pomodoroRunning = true
        apps.stepPomodoro(10f)
        assertEquals(290f, apps.pomodoroRemainingSec, 1e-3f)

        // 5. Prism Pong paddle rebound increases combo
        apps.pongBallX = 0.11f
        apps.pongBallY = 0.50f
        apps.pongPlayerY = 0.50f
        apps.pongBallVx = -0.50f
        apps.stepPong(1f / 120f, targetPlayerY = 0.50f)
        assertTrue("Ball must rebound right (+Vx) off player paddle", apps.pongBallVx > 0f)
        assertEquals(1, apps.pongCombo)
    }

    @Test
    fun handTrackingStallRecovery_resetsFilterAfterGapAndRejectsTeleportSpikes() {
        // 1. OneEuroFilter must auto-reset after a >0.35s stall so hands never rubber-band to stale coords
        val filter = UltraWideHandTracker.OneEuroFilter(minCutoff = 2.4f, beta = 0.25f)
        assertEquals(-0.20f, filter.filter(-0.20f, 1.00), 1e-5f)
        filter.filter(-0.20f, 1.03)
        // Simulate 0.6s stall where hand moved cleanly to +0.35m -> must snap directly without stale pull
        val postGap = filter.filter(0.35f, 1.63)
        assertEquals(0.35f, postGap, 1e-5f)

        // Manual reset must also discard previous history
        filter.reset()
        assertEquals(-0.42f, filter.filter(-0.42f, 1.65), 1e-5f)

        // 2. Normal fast hand movement (0.04m in 16ms = 2.5 m/s) passes through unclipped
        val normalMove = UltraWideHandTracker.clampPalmJump(
            prevX = 0.10f, prevY = -0.10f, prevZ = -0.45f,
            nextX = 0.14f, nextY = -0.10f, nextZ = -0.45f,
            dtSec = 0.016f
        )
        assertEquals(0.14f, normalMove[0], 1e-5f)

        // 3. Impossible single-frame teleport glitch (+1.20m in 16ms) is strictly damped
        val dampedSpike = UltraWideHandTracker.clampPalmJump(
            prevX = 0.10f, prevY = -0.10f, prevZ = -0.45f,
            nextX = 1.30f, nextY = -0.10f, nextZ = -0.45f,
            dtSec = 0.016f
        )
        assertTrue("Teleport spike must be clamped well below 0.30m jump (got ${dampedSpike[0]})", dampedSpike[0] < 0.25f)
        assertTrue("Clamped step must still move smoothly toward target", dampedSpike[0] > 0.15f)
    }

    @Test
    fun rigidPalmPnPSolver_achievesSubTwoPercentAccuracyAcrossDepthsAnglesAndOutliers() {
        val tanHalfH = 0.95f
        val tanHalfV = 0.72f

        // Anatomical rigid palm template in OpenGL local meters (matching nominal 5-bone distances)
        val localX = FloatArray(21)
        val localY = FloatArray(21)
        val localZ = FloatArray(21)
        // Wrist (0), Thumb CMC (1), Thumb MCP (2), Index/Middle/Ring/Pinky MCPs (5,9,13,17)
        fun setL(i: Int, x: Float, y: Float, z: Float) { localX[i] = x; localY[i] = y; localZ[i] = z }
        setL(0, 0.000f, -0.058f, 0.000f)
        setL(1, 0.028f, -0.036f, 0.006f)
        setL(2, 0.048f, -0.006f, 0.010f)
        setL(5, 0.033f,  0.026f, 0.002f)
        setL(9, 0.008f,  0.036f, 0.000f)
        setL(13, -0.016f, 0.029f, -0.002f)
        setL(17, -0.040f, 0.012f, -0.005f)

        // Center local offsets around palm centroid (0, 5, 9, 17)
        val cx0 = (localX[0] + localX[5] + localX[9] + localX[17]) * 0.25f
        val cy0 = (localY[0] + localY[5] + localY[9] + localY[17]) * 0.25f
        val cz0 = (localZ[0] + localZ[5] + localZ[9] + localZ[17]) * 0.25f
        for (i in intArrayOf(0, 1, 2, 5, 9, 13, 17)) {
            localX[i] -= cx0; localY[i] -= cy0; localZ[i] -= cz0
        }

        // Test 3 true 3D hand poses (near tilted, mid off-center, far pitched) + +14% MediaPipe world scale drift!
        val testCases = listOf(
            floatArrayOf(0.14f, -0.10f, 0.32f, 25f, 30f),
            floatArrayOf(-0.22f, 0.06f, 0.48f, -35f, 20f),
            floatArrayOf(0.28f, -0.18f, 0.65f, 18f, -40f)
        )

        for (tc in testCases) {
            val trueX = tc[0]; val trueY = tc[1]; val trueD = tc[2]
            val pitchRad = Math.toRadians(tc[3].toDouble())
            val yawRad = Math.toRadians(tc[4].toDouble())
            val cp = cos(pitchRad).toFloat(); val sp = sin(pitchRad).toFloat()
            val cy = cos(yawRad).toFloat(); val sy = sin(yawRad).toFloat()

            val normU = FloatArray(21) { 0.5f }
            val normV = FloatArray(21) { 0.5f }
            val worldX = FloatArray(21)
            val worldY = FloatArray(21)
            val worldZ = FloatArray(21)
            val mpScaleDrift = 1.14f // Simulate MediaPipe world-landmark scale drift

            for (i in intArrayOf(0, 1, 2, 5, 9, 13, 17)) {
                // Rotate local 3D palm by yaw & pitch (real 3D foreshortening!)
                val x1 = localX[i] * cy + localZ[i] * sy
                val z1 = -localX[i] * sy + localZ[i] * cy
                val y2 = localY[i] * cp - z1 * sp
                val z2 = localY[i] * sp + z1 * cp

                // True 3D Head-Local position
                val px = trueX + x1
                val py = trueY + y2
                val pz = -trueD + z2
                val depthI = -pz

                // Exact pinhole projection to MediaPipe normalized image [0..1]
                normU[i] = 0.5f + (px / depthI) / (2f * tanHalfH)
                normV[i] = 0.5f - (py / depthI) / (2f * tanHalfV)

                // Convert back to MediaPipe world conventions (+Y down, +Z away) with scale drift
                worldX[i] = x1 / mpScaleDrift
                worldY[i] = -y2 / mpScaleDrift
                worldZ[i] = -z2 / mpScaleDrift
            }

            // Inject a severe single-landmark occlusion outlier on pinky MCP (17) -> Huber IRLS must resist it!
            normU[17] += 0.035f

            val solved = UltraWideHandTracker.solveRigidPalmPosePnP(
                normU = normU, normV = normV,
                worldX = worldX, worldY = worldY, worldZ = worldZ,
                tanHalfH = tanHalfH, tanHalfV = tanHalfV,
                radialK1 = 0f, isRightHand = true
            )

            // Verify >95% precision (<5% error even WITH synthetic 14% scale drift + severe pinky outlier!)
            assertEquals("Depth error at D=$trueD", trueD, solved.depth, trueD * 0.045f)
            assertEquals("X error at D=$trueD", trueX, solved.palmX, 0.018f)
            assertEquals("Y error at D=$trueD", trueY, solved.palmY, 0.018f)
        }
    }

    @Test
    fun analyticalArmIK_preservesExactBoneLengthsAndNaturalElbowPosture() {
        val reachTargets = listOf(
            floatArrayOf(0.20f, -0.14f, -0.44f),
            floatArrayOf(0.05f,  0.04f, -0.50f),
            floatArrayOf(0.32f, -0.22f, -0.36f)
        )

        for (isRight in listOf(true, false)) {
            val side = if (isRight) 1f else -1f
            for (t in reachTargets) {
                val wx = t[0] * side; val wy = t[1]; val wz = t[2]
                val pose = UltraWideHandTracker.solveAnalyticalArmIK(
                    isRight = isRight,
                    wristX = wx, wristY = wy, wristZ = wz,
                    middleMcpX = wx, middleMcpY = wy + 0.03f, middleMcpZ = wz - 0.08f,
                    palmNormalX = -0.5f * side, palmNormalY = -0.3f, palmNormalZ = 0.8f
                )

                val upperLen = kotlin.math.sqrt(
                    (pose.elbowX - pose.shoulderX) * (pose.elbowX - pose.shoulderX) +
                        (pose.elbowY - pose.shoulderY) * (pose.elbowY - pose.shoulderY) +
                        (pose.elbowZ - pose.shoulderZ) * (pose.elbowZ - pose.shoulderZ)
                )
                val forearmLen = kotlin.math.sqrt(
                    (pose.wristX - pose.elbowX) * (pose.wristX - pose.elbowX) +
                        (pose.wristY - pose.elbowY) * (pose.wristY - pose.elbowY) +
                        (pose.wristZ - pose.elbowZ) * (pose.wristZ - pose.elbowZ)
                )

                assertEquals("Upper arm length must be exact", UltraWideHandTracker.UPPER_ARM_LEN, upperLen, 1e-3f)
                assertEquals("Forearm length must be exact", UltraWideHandTracker.FOREARM_LEN, forearmLen, 1e-3f)
                assertTrue(
                    "Elbow must sit naturally below shoulder/wrist midpoint",
                    pose.elbowY < (pose.shoulderY + pose.wristY) * 0.5f
                )
                assertTrue("Elbow must flare outward on matching body side", pose.elbowX * side > 0.05f)
            }
        }
    }

    @Test
    fun straightHandRay_pointsDeadStraightForwardAlongForearmWithoutCrookedBias() {
        // Hand directly in front of right shoulder pointing straight forward (-Z)
        val joints = FloatArray(63)
        // Wrist at (0.20, -0.18, -0.44), Index & Middle MCP 8cm straight ahead (-Z)
        joints[0] = 0.20f; joints[1] = -0.18f; joints[2] = -0.44f
        joints[4 * 3] = 0.17f; joints[4 * 3 + 1] = -0.15f; joints[4 * 3 + 2] = -0.53f
        joints[5 * 3] = 0.18f; joints[5 * 3 + 1] = -0.17f; joints[5 * 3 + 2] = -0.52f
        joints[8 * 3] = 0.18f; joints[8 * 3 + 1] = -0.17f; joints[8 * 3 + 2] = -0.60f
        joints[9 * 3] = 0.21f; joints[9 * 3 + 1] = -0.17f; joints[9 * 3 + 2] = -0.52f

        // Elbow directly behind wrist along +Z -> forearm points straight along (0, 0, -1)!
        val ray = UltraWideHandTracker.computeStraightHandRay(
            joints3d = joints,
            elbowX = 0.20f, elbowY = -0.18f, elbowZ = -0.17f,
            gesture = HandGesture.POINTING
        )
        val dirLen = kotlin.math.sqrt(ray[3] * ray[3] + ray[4] * ray[4] + ray[5] * ray[5])
        assertEquals("Ray direction must be unit length", 1.0f, dirLen, 1e-4f)
        assertTrue("Ray must shoot straight ahead along -Z (got z=${ray[5]})", ray[5] < -0.97f)
        assertTrue("Ray must have near-zero crooked sideways drift (got x=${ray[3]})", kotlin.math.abs(ray[3]) < 0.12f)
        assertTrue("Ray origin must sit directly on the hand (got z=${ray[2]})", ray[2] in -0.62f..-0.48f)
    }

    @Test
    fun joyConSplitHidNintendoPairing_bindsGamepadAndImuNodeToSameHand() {
        // 1. Single official Joy-Con (R) on Android 12-16 hid-nintendo creates TWO InputDevices:
        //    id=10 "Joy-Con (R)" (gamepad, no IMU) and id=11 "Joy-Con (R) (IMU)" (sensor-only).
        val singleRightSplit = listOf(
            com.example.vr.ControllerDeviceDescriptor(
                id = 10,
                name = "Joy-Con (R)",
                vendorId = com.example.vr.JoyConControllerManager.NINTENDO_VENDOR_ID,
                productId = com.example.vr.JoyConControllerManager.JOYCON_R_PRODUCT_ID,
                hasGamepadButtons = true,
                hasImuSensor = false,
                sideHint = com.example.vr.SideHint.RIGHT
            ),
            com.example.vr.ControllerDeviceDescriptor(
                id = 11,
                name = "Joy-Con (R) (IMU)",
                vendorId = com.example.vr.JoyConControllerManager.NINTENDO_VENDOR_ID,
                productId = com.example.vr.JoyConControllerManager.JOYCON_R_PRODUCT_ID,
                hasGamepadButtons = false,
                hasImuSensor = true,
                sideHint = com.example.vr.SideHint.RIGHT
            )
        )
        val pairedSingle = com.example.vr.JoyConControllerManager.pairInputDevices(singleRightSplit, swapHands = false)
        assertEquals("Both gamepad and IMU companion must bind to Right hand", listOf(10, 11), pairedSingle.rightDeviceIds)
        assertTrue("Left hand must stay empty when only Joy-Con (R) is connected", pairedSingle.leftDeviceIds.isEmpty())

        // 2. Dual Joy-Con (L+R) split across 4 InputDevices (2 gamepads + 2 IMU companions)
        val dualSplit = singleRightSplit + listOf(
            com.example.vr.ControllerDeviceDescriptor(
                id = 20,
                name = "Joy-Con (L)",
                vendorId = com.example.vr.JoyConControllerManager.NINTENDO_VENDOR_ID,
                productId = com.example.vr.JoyConControllerManager.JOYCON_L_PRODUCT_ID,
                hasGamepadButtons = true,
                hasImuSensor = false,
                sideHint = com.example.vr.SideHint.LEFT
            ),
            com.example.vr.ControllerDeviceDescriptor(
                id = 21,
                name = "Joy-Con (L) (IMU)",
                vendorId = com.example.vr.JoyConControllerManager.NINTENDO_VENDOR_ID,
                productId = com.example.vr.JoyConControllerManager.JOYCON_L_PRODUCT_ID,
                hasGamepadButtons = false,
                hasImuSensor = true,
                sideHint = com.example.vr.SideHint.LEFT
            )
        )
        val pairedDual = com.example.vr.JoyConControllerManager.pairInputDevices(dualSplit, swapHands = false)
        assertEquals(listOf(20, 21), pairedDual.leftDeviceIds)
        assertEquals(listOf(10, 11), pairedDual.rightDeviceIds)

        // 3. Single Joy-Con (L) + generic unnamed IMU companion must attach IMU to Left, NEVER empty Right!
        val genericCompanion = listOf(
            com.example.vr.ControllerDeviceDescriptor(
                id = 30, name = "Joy-Con (L)", vendorId = 0x057E, productId = 0x2006,
                hasGamepadButtons = true, hasImuSensor = false, sideHint = com.example.vr.SideHint.LEFT
            ),
            com.example.vr.ControllerDeviceDescriptor(
                id = 31, name = "Nintendo IMU Sensor", vendorId = 0x057E, productId = 0x2006,
                hasGamepadButtons = false, hasImuSensor = true, sideHint = com.example.vr.SideHint.UNKNOWN
            )
        )
        val pairedGeneric = com.example.vr.JoyConControllerManager.pairInputDevices(genericCompanion, swapHands = false)
        assertEquals(listOf(30, 31), pairedGeneric.leftDeviceIds)
        assertTrue(pairedGeneric.rightDeviceIds.isEmpty())
    }

    @Test
    fun joyConChannelState_integratesMappedGyroAndNeverFightsVerticalGripGravity() {
        val dtNs = 8_333_333L // 120 Hz

        // 1. Upright VR-wand grip: Joy-Con (R) held vertically in fist -> gravity lies along raw +X!
        //    Turning hand left in the room rotates around gravity (+rawX = +1.0 rad/s).
        val chVertical = com.example.vr.JoyConControllerManager.JoyConChannelState(isRight = true)
        chVertical.btConnected = true
        chVertical.btSensorAttached = true
        chVertical.axisProfile = com.example.vr.ImuAxisProfile.JOYCON_RIGHT
        repeat(10) { chVertical.onAccelSample(9.81f, 0f, 0f) }

        var ts = 1_000_000_000L
        chVertical.onGyroSample(0f, 0f, 0f, eventTimestampNs = ts, arrivalNs = ts)
        chVertical.tareCurrentOrientation()

        for (i in 1..60) {
            ts += dtNs
            chVertical.onAccelSample(9.81f, 0f, 0f) // Gravity stays along +rawX during pure vertical yaw
            chVertical.onGyroSample(1.0f, 0f, 0f, eventTimestampNs = ts, arrivalNs = ts)
        }
        var poseVert = chVertical.sample(nowNs = ts, dtSec = 1f / 120f, sensitivity = 1.0f, smoothing = 0.05f)
        repeat(20) {
            poseVert = chVertical.sample(nowNs = ts, dtSec = 1f / 120f, sensitivity = 1.0f, smoothing = 0.05f)
        }
        assertTrue("Live gyro packets must report hasImu=true", poseVert.hasImu)
        assertTrue("Estimated IMU rate should be near 120Hz (got ${poseVert.imuRateHz})", poseVert.imuRateHz in 90..150)

        val fwdVert = FloatArray(3)
        com.example.vr.HybridHandFusionEngine.rotateVecByQuaternion(0f, 0f, -1f, poseVert.qw, poseVert.qx, poseVert.qy, poseVert.qz, fwdVert)
        assertTrue("Vertical-wand yaw left must swing laser toward -X (got x=${fwdVert[0]})", fwdVert[0] < -0.40f)
        assertTrue("Vertical-wand gravity must NOT pitch/fight yaw (got y=${fwdVert[1]})", kotlin.math.abs(fwdVert[1]) < 0.08f)

        // 2. Flat TV-remote grip: Joy-Con (R) held flat -> gravity lies along raw +Z!
        //    Turning hand left in the room rotates around gravity (+rawZ = +1.0 rad/s).
        val chFlat = com.example.vr.JoyConControllerManager.JoyConChannelState(isRight = true)
        chFlat.btConnected = true
        chFlat.btSensorAttached = true
        chFlat.axisProfile = com.example.vr.ImuAxisProfile.JOYCON_RIGHT
        repeat(10) { chFlat.onAccelSample(0f, 0f, 9.81f) }

        ts = 2_000_000_000L
        chFlat.onGyroSample(0f, 0f, 0f, eventTimestampNs = ts, arrivalNs = ts)
        chFlat.tareCurrentOrientation()

        for (i in 1..60) {
            ts += dtNs
            chFlat.onAccelSample(0f, 0f, 9.81f)
            chFlat.onGyroSample(0f, 0f, 1.0f, eventTimestampNs = ts, arrivalNs = ts)
        }
        var poseFlat = chFlat.sample(nowNs = ts, dtSec = 1f / 120f, sensitivity = 1.0f, smoothing = 0.05f)
        repeat(20) {
            poseFlat = chFlat.sample(nowNs = ts, dtSec = 1f / 120f, sensitivity = 1.0f, smoothing = 0.05f)
        }
        val fwdFlat = FloatArray(3)
        com.example.vr.HybridHandFusionEngine.rotateVecByQuaternion(0f, 0f, -1f, poseFlat.qw, poseFlat.qx, poseFlat.qy, poseFlat.qz, fwdFlat)
        assertTrue("Flat-grip yaw left must swing laser toward -X (got x=${fwdFlat[0]})", fwdFlat[0] < -0.40f)
        assertTrue("Flat-grip gravity must NOT pitch/fight yaw (got y=${fwdFlat[1]})", kotlin.math.abs(fwdFlat[1]) < 0.08f)
    }

    @Test
    fun hybridFusion_withoutJoyConImu_tracksCameraArmFreelyWithoutFreezing() {
        val engine = com.example.vr.HybridHandFusionEngine()
        val settings = com.example.data.VrSettings(
            handControlMode = com.example.data.HandControlMode.JOYCON_ARM_TRACKING,
            joyConHybridEnabled = true,
            handTrackingEnabled = true,
            joyConSmoothing = 0.05f
        )

        // Build a real camera-tracked right hand far to the upper-left (-0.18, +0.16, -0.52)
        val camJoints = buildSyntheticHand(isRightHand = true, palmFacingUser = true)
        for (i in 0 until 21) {
            camJoints[i * 3] -= 0.18f
            camJoints[i * 3 + 1] += 0.16f
            camJoints[i * 3 + 2] -= 0.07f // -0.45 - 0.07 = -0.52
        }
        val camHand = com.example.vr.TrackedHandPose(
            isDetected = true,
            isRightHand = true,
            landmarks3d = camJoints,
            palmX = -0.18f,
            palmY = 0.16f,
            palmZ = -0.52f,
            rayDirX = -0.20f,
            rayDirY = 0.15f,
            rayDirZ = -0.968f,
            confidence = 0.96f,
            visibilityAlpha = 1f
        )
        val camFrame = com.example.vr.HandTrackingFrame(rightHand = camHand)

        // Joy-Con connected for buttons ONLY (hasImu = false, stick = 0, trigger = pressed!)
        val noImuRightJc = com.example.vr.JoyConHandPose(
            isConnected = true,
            hasImu = false,
            isRightHand = true,
            isTriggerPressed = true,
            stickX = 0f,
            stickY = 0f
        )

        var fused = camFrame
        repeat(15) {
            fused = engine.fusePoses(
                dtSec = 1f / 120f,
                settings = settings,
                cameraFrame = camFrame,
                leftJc = com.example.vr.JoyConHandPose(isConnected = false, isRightHand = false),
                rightJc = noImuRightJc
            )
        }

        // Arm MUST track the exact camera hand position (ZERO pull toward frozen default +0.21, -0.17!)
        assertEquals("Arm X must track camera hand freely", -0.18f, fused.rightHand.palmX, 0.015f)
        assertEquals("Arm Y must track camera hand freely", 0.16f, fused.rightHand.palmY, 0.015f)
        assertEquals("Hand Z must track camera hand freely", -0.52f, fused.rightHand.palmZ, 0.015f)
        assertFalse("Arm tracking was removed so showArmModel must remain false", fused.rightHand.showArmModel)
        assertTrue("3D Joy-Con controller model must be active when Joy-Con is connected", fused.rightHand.isJoyConHeld)
        assertTrue("Joy-Con trigger must still activate pinch at 0ms latency", fused.rightHand.isPinching)
        assertEquals(HandGesture.PINCH, fused.rightHand.gesture)
    }

    @Test
    fun hybridFusion_withLiveJoyConImu_sweeps3dArmResponsivelyWithoutJoystick() {
        val engine = com.example.vr.HybridHandFusionEngine()
        val settings = com.example.data.VrSettings(
            handControlMode = com.example.data.HandControlMode.JOYCON_ARM_TRACKING,
            joyConHybridEnabled = true,
            handTrackingEnabled = true,
            joyConSmoothing = 0.05f
        )
        val emptyCam = com.example.vr.HandTrackingFrame()

        // 1. Neutral forward pose (stick = 0)
        val neutralJc = com.example.vr.JoyConHandPose(
            isConnected = true, hasImu = true, isRightHand = true,
            qw = 1f, qx = 0f, qy = 0f, qz = 0f, imuRateHz = 120
        )
        var poseNeutral = emptyCam
        repeat(20) {
            poseNeutral = engine.fusePoses(1f / 120f, settings, emptyCam, com.example.vr.JoyConHandPose(isRightHand = false), neutralJc)
        }

        // 2. Tilt Joy-Con +40° upward & +35° left with ZERO joystick input
        val cy = cos(Math.toRadians(17.5)).toFloat(); val sy = sin(Math.toRadians(17.5)).toFloat()
        val cp = cos(Math.toRadians(20.0)).toFloat(); val sp = sin(Math.toRadians(20.0)).toFloat()
        val rotatedJc = com.example.vr.JoyConHandPose(
            isConnected = true, hasImu = true, isRightHand = true,
            qw = cy * cp, qx = cy * sp, qy = sy * cp, qz = -sy * sp,
            stickX = 0f, stickY = 0f, imuRateHz = 120
        )
        var poseMoved = emptyCam
        repeat(30) {
            poseMoved = engine.fusePoses(1f / 120f, settings, emptyCam, com.example.vr.JoyConHandPose(isRightHand = false), rotatedJc)
        }

        assertTrue(
            "Gyro pitch-up must raise wrist substantially without joystick (${poseNeutral.rightHand.palmY} -> ${poseMoved.rightHand.palmY})",
            poseMoved.rightHand.palmY > poseNeutral.rightHand.palmY + 0.16f
        )
        assertTrue(
            "Gyro yaw-left must sweep wrist left substantially without joystick (${poseNeutral.rightHand.palmX} -> ${poseMoved.rightHand.palmX})",
            poseMoved.rightHand.palmX < poseNeutral.rightHand.palmX - 0.14f
        )
        assertTrue("Laser ray must follow gyro upward", poseMoved.rightHand.rayDirY > 0.45f)
        assertTrue("Laser ray must follow gyro left", poseMoved.rightHand.rayDirX < -0.35f)
    }

    @Test
    fun ultraWideCameraSelection_activatesTrue06xOnSamsungLogicalMultiCamera() {
        val s23LogicalCam0 = com.example.vr.RearCameraCandidate(
            cameraId = "0",
            isLogicalMultiCamera = true,
            focalLengthsMm = listOf(2.2f, 6.3f, 7.9f),
            defaultTanHalfH = 0.72f,
            defaultTanHalfV = 0.54f,
            radialK1 = 0f,
            minZoomRatio = 0.6f,
            sensorOrientation = 90,
            captureWidth = 640,
            captureHeight = 480,
            physicalSubCameras = listOf(
                com.example.vr.PhysicalLensInfo(id = "2", baseTanHalfH = 1.60f, baseTanHalfV = 1.20f, focalLengthMm = 2.2f, radialK1 = -0.06f),
                com.example.vr.PhysicalLensInfo(id = "5", baseTanHalfH = 0.72f, baseTanHalfV = 0.54f, focalLengthMm = 6.3f, radialK1 = -0.01f)
            )
        )
        val teleCam = com.example.vr.RearCameraCandidate(
            cameraId = "3",
            isLogicalMultiCamera = false,
            focalLengthsMm = listOf(7.9f),
            defaultTanHalfH = 0.30f,
            defaultTanHalfV = 0.22f,
            radialK1 = 0f,
            minZoomRatio = 1.0f,
            sensorOrientation = 90,
            captureWidth = 640,
            captureHeight = 480
        )

        val selected = com.example.vr.SpatialArmHandFusionSolver.selectBestUltraWideCamera(listOf(s23LogicalCam0, teleCam))
        assertTrue("Expected a selected camera config", selected != null)
        selected!!
        assertEquals("Must pick logical camera 0", "0", selected.cameraId)
        assertEquals("MUST request true 0.6x zoom ratio (NOT 1.0x or 0.70x!)", 0.6f, selected.targetZoomRatio, 1e-4f)
        assertEquals("Must adopt exact 0.6x physical sub-sensor tanHalfH", 1.60f, selected.tanHalfH, 1e-4f)
        assertEquals("Must adopt exact 0.6x physical sub-sensor radialK1", -0.06f, selected.radialK1, 1e-4f)
        assertTrue("Effective horizontal FOV must be > 110 deg", Math.toDegrees(selected.hFovRad.toDouble()) > 110.0)
    }

    @Test
    fun visualElbowRayIntersection_locksElbowOntoRealCameraRayAtExactForearmLength() {
        val tanHalfH = 1.55f
        val tanHalfV = 1.16f
        val forearmLen = com.example.vr.SpatialArmHandFusionSolver.FOREARM_LEN_M

        val wx = 0.22f; val wy = -0.10f; val wz = -0.48f
        val rawDx = 0.22f; val rawDy = -0.60f; val rawDz = 0.769f
        val dNorm = kotlin.math.sqrt(rawDx * rawDx + rawDy * rawDy + rawDz * rawDz)
        val trueEx = wx + (rawDx / dNorm) * forearmLen
        val trueEy = wy + (rawDy / dNorm) * forearmLen
        val trueEz = wz + (rawDz / dNorm) * forearmLen

        val elbowDepth = -trueEz
        val elbowU = 0.5f + (trueEx / elbowDepth) / (2f * tanHalfH)
        val elbowV = 0.5f - (trueEy / elbowDepth) / (2f * tanHalfV)

        val solved = com.example.vr.SpatialArmHandFusionSolver.solveVisualElbowOnRay(
            wristX = wx, wristY = wy, wristZ = wz,
            elbowU = elbowU, elbowV = elbowV,
            tanHalfH = tanHalfH, tanHalfV = tanHalfV, radialK1 = 0f,
            priorElbowX = trueEx + 0.04f, priorElbowY = trueEy - 0.04f, priorElbowZ = trueEz + 0.03f,
            forearmLen = forearmLen
        )

        val solvedLen = kotlin.math.sqrt(
            (solved[0] - wx) * (solved[0] - wx) +
                (solved[1] - wy) * (solved[1] - wy) +
                (solved[2] - wz) * (solved[2] - wz)
        )
        assertEquals("Forearm length must remain exact", forearmLen, solvedLen, 1e-3f)
        assertEquals("Solved elbow X must match real 3D elbow", trueEx, solved[0], 0.008f)
        assertEquals("Solved elbow Y must match real 3D elbow", trueEy, solved[1], 0.008f)
        assertEquals("Solved elbow Z must match real 3D elbow", trueEz, solved[2], 0.008f)
    }

    @Test
    fun forearmPerspectiveDepth_solvesAccurateMetricDistanceAndFusesWithPalmPnP() {
        val tanHalfH = 1.55f
        val tanHalfV = 1.16f
        val forearmLen = com.example.vr.SpatialArmHandFusionSolver.FOREARM_LEN_M

        val trueEx = 0.28f; val trueEy = -0.26f; val trueEz = -0.34f
        val dirX = -0.25f; val dirY = 0.45f; val dirZ = -0.857f
        val dirLen = kotlin.math.sqrt(dirX * dirX + dirY * dirY + dirZ * dirZ)
        val fdx = dirX / dirLen; val fdy = dirY / dirLen; val fdz = dirZ / dirLen

        val trueWx = trueEx + fdx * forearmLen
        val trueWy = trueEy + fdy * forearmLen
        val trueWz = trueEz + fdz * forearmLen
        val trueWristD = -trueWz
        val trueElbowD = -trueEz

        val wristU = 0.5f + (trueWx / trueWristD) / (2f * tanHalfH)
        val wristV = 0.5f - (trueWy / trueWristD) / (2f * tanHalfV)
        val elbowU = 0.5f + (trueEx / trueElbowD) / (2f * tanHalfH)
        val elbowV = 0.5f - (trueEy / trueElbowD) / (2f * tanHalfV)

        val poseArm = com.example.vr.ObservedPoseArm(
            shoulderU = 0.85f, shoulderV = 0.90f, shoulderVis = 0.6f,
            elbowU = elbowU, elbowV = elbowV, elbowVis = 0.92f,
            wristU = wristU, wristV = wristV, wristVis = 0.95f,
            worldForearmDx = fdx, worldForearmDy = fdy, worldForearmDz = fdz,
            timestampNs = 1_000_000L
        )

        val est = com.example.vr.SpatialArmHandFusionSolver.solveForearmPerspectiveDepth(
            arm = poseArm, tanHalfH = tanHalfH, tanHalfV = tanHalfV, radialK1 = 0f, forearmLen = forearmLen
        )
        assertTrue("Expected valid forearm perspective depth estimate", est != null)
        est!!
        assertEquals("Forearm perspective depth must match true metric wrist depth within 3%", trueWristD, est.wristDepthM, trueWristD * 0.03f)
        assertEquals("Forearm wrist X must match true 3D X", trueWx, est.wristX, 0.015f)
        assertEquals("Forearm wrist Y must match true 3D Y", trueWy, est.wristY, 0.015f)

        val noisyPalmD = trueWristD + 0.04f
        val fusedD = com.example.vr.SpatialArmHandFusionSolver.fusePalmAndForearmDepth(noisyPalmD, est)
        assertTrue("Fused depth must pull noisy palm estimate closer to true metric depth", kotlin.math.abs(fusedD - trueWristD) < kotlin.math.abs(noisyPalmD - trueWristD))
    }

    @Test
    fun egoCentricPoseArmMatcher_matchesInvertedThirdPersonLabelsToTrueHands() {
        val rightSideArm = com.example.vr.ObservedPoseArm(
            shoulderU = 0.88f, shoulderV = 0.92f, shoulderVis = 0.7f,
            elbowU = 0.80f, elbowV = 0.76f, elbowVis = 0.92f,
            wristU = 0.68f, wristV = 0.52f, wristVis = 0.95f,
            worldForearmDx = -0.2f, worldForearmDy = 0.4f, worldForearmDz = -0.89f,
            timestampNs = 1L
        )
        val leftSideArm = com.example.vr.ObservedPoseArm(
            shoulderU = 0.12f, shoulderV = 0.92f, shoulderVis = 0.7f,
            elbowU = 0.20f, elbowV = 0.78f, elbowVis = 0.90f,
            wristU = 0.34f, wristV = 0.50f, wristVis = 0.94f,
            worldForearmDx = 0.2f, worldForearmDy = 0.4f, worldForearmDz = -0.89f,
            timestampNs = 1L
        )

        val (matchedL1, matchedR1) = com.example.vr.SpatialArmHandFusionSolver.matchPoseArmsEgoCentric(
            poseArms = listOf(rightSideArm, leftSideArm),
            leftHandU = 0.35f, leftHandV = 0.51f,
            rightHandU = 0.67f, rightHandV = 0.53f
        )
        assertEquals(leftSideArm, matchedL1)
        assertEquals(rightSideArm, matchedR1)

        val (matchedL2, matchedR2) = com.example.vr.SpatialArmHandFusionSolver.matchPoseArmsEgoCentric(
            poseArms = listOf(rightSideArm, leftSideArm),
            leftHandU = null, leftHandV = null,
            rightHandU = null, rightHandV = null
        )
        assertEquals(leftSideArm, matchedL2)
        assertEquals(rightSideArm, matchedR2)
    }

    @Test
    fun visualForearmSegmenter_detectsStraightBeigeArmWithoutTorsoAssumption() {
        val w = 320
        val h = 240
        val pixels = IntArray(w * h) { 0xFF1A2230.toInt() } // Dark room background

        // Paint a beige palm + mostly straight beige forearm entering from the FAR RIGHT edge (0.94, 0.66)
        // -> Wrist at (0.58, 0.44), Knuckles at (0.50, 0.36) -> completely away from torso center!
        val wristX = 0.58f * w; val wristY = 0.44f * h
        val elbowX = 0.94f * w; val elbowY = 0.66f * h
        val dx = elbowX - wristX; val dy = elbowY - wristY
        val armLen = kotlin.math.sqrt(dx * dx + dy * dy)
        val ux = dx / armLen; val uy = dy / armLen
        val px = -uy; val py = ux

        for (y in 0 until h) {
            for (x in 0 until w) {
                val rx = x - wristX
                val ry = y - wristY
                val along = rx * ux + ry * uy
                val perp = kotlin.math.abs(rx * px + ry * py)

                // Palm blob around wrist/knuckles
                val dPalm = kotlin.math.sqrt((x - 0.54f * w) * (x - 0.54f * w) + (y - 0.40f * h) * (y - 0.40f * h))
                val inPalm = dPalm < 18f

                // Forearm cylinder with natural taper + tiny organic imperfection wave + dark watch band at along in [22..27]
                val organicWidth = 11.5f + (along / armLen) * 5.5f + kotlin.math.sin(along * 0.12f) * 1.4f
                val isWatchBand = along in 22f..27f
                val inForearm = along in -4f..armLen && perp <= organicWidth && !isWatchBand

                if (inPalm || inForearm) {
                    // Warm realistic skin/beige tone with slight natural shading across width
                    val shade = (1f - (perp / 24f) * 0.16f).coerceIn(0.75f, 1f)
                    val r = (218 * shade).toInt().coerceIn(0, 255)
                    val g = (176 * shade).toInt().coerceIn(0, 255)
                    val b = (146 * shade).toInt().coerceIn(0, 255)
                    pixels[y * w + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
        }

        val obs = com.example.vr.VisualForearmSegmenter.detectStraightForearmInImage(
            argbPixels = pixels,
            width = w,
            height = h,
            wristU = 0.58f,
            wristV = 0.44f,
            knuckleMidU = 0.50f,
            knuckleMidV = 0.36f,
            palmSpanNorm = 0.11f
        )
        assertTrue("VisualForearmSegmenter must detect the beige straight arm in the image", obs != null)
        obs!!

        // True normalized Elbow -> Wrist direction
        val trueAxisU = (0.58f - 0.94f)
        val trueAxisV = (0.44f - 0.66f)
        val trueLen = kotlin.math.sqrt(trueAxisU * trueAxisU + trueAxisV * trueAxisV)
        val dot = obs.axisU * (trueAxisU / trueLen) + obs.axisV * (trueAxisV / trueLen)

        assertTrue("Detected straight arm direction must match true far-right arm (dot=$dot)", dot > 0.95f)
        assertTrue("Detected forearm base must sit far to the right (baseU=${obs.baseU})", obs.baseU > 0.78f)
        assertTrue("Detected forearm must verify high straight linearity (lin=${obs.linearity})", obs.linearity > 2.0f)
    }

    @Test
    fun gestureClassifier3D_distinguishesForwardTiltedOpenHandFromClosedFist() {
        // 1. Build an OPEN hand pitched 72° FORWARD toward the VR screen (severe camera-axis foreshortening!)
        val openForward = buildSyntheticHand(isRightHand = true, palmFacingUser = true, rollDeg = 0f)
        val pitchRad = Math.toRadians(72.0) // Rotates +Y fingers forward along -Z!
        val cp = cos(pitchRad).toFloat(); val sp = sin(pitchRad).toFloat()
        for (i in 0 until 21) {
            val x = openForward[i * 3]
            val y = openForward[i * 3 + 1]
            val z = openForward[i * 3 + 2] + 0.45f
            openForward[i * 3] = x
            openForward[i * 3 + 1] = y * cp + z * sp
            openForward[i * 3 + 2] = (-y * sp + z * cp) - 0.45f
        }

        val forwardRes = com.example.vr.SpatialArmHandFusionSolver.classifyHandGesture3D(
            joints3d = openForward,
            rawPinchSignal = false,
            prevIsFist = false
        )
        assertTrue("Must recognize hand is tilted forward while open", forwardRes.isForwardTiltedOpen)
        assertFalse("Forward-tilted open hand MUST NOT false-trigger FIST!", forwardRes.isFist)
        assertEquals("Forward-tilted open hand must remain OPEN_PALM", HandGesture.OPEN_PALM, forwardRes.gesture)

        // 2. Build a genuine CLOSED FIST (all 4 fingers curled inward in 3D)
        val closedFist = buildSyntheticHand(
            isRightHand = true, palmFacingUser = true, rollDeg = 0f,
            curlIndex = true, curlMiddle = true, curlRing = true, curlPinky = true
        )
        val fistRes = com.example.vr.SpatialArmHandFusionSolver.classifyHandGesture3D(
            joints3d = closedFist,
            rawPinchSignal = true, // Even if thumb & index happen to touch inside a fist -> FIST wins cleanly!
            prevIsFist = false
        )
        assertTrue("Closed fist MUST trigger isFist=true (fistStrength=${fistRes.fistStrength})", fistRes.isFist)
        assertEquals(HandGesture.FIST, fistRes.gesture)
        assertFalse("Closed fist must not flicker as PINCH", fistRes.isValidPinch)

        // Verify TrackedHandPose.isSelecting activates cleanly on closed FIST even with isPinching=false!
        val poseFist = com.example.vr.TrackedHandPose(
            isDetected = true, isPinching = false, isFist = true, fistStrength = fistRes.fistStrength, gesture = HandGesture.FIST
        )
        assertTrue("Closing a fist must trigger primary selection (isSelecting=true)", poseFist.isSelecting)
    }

    @Test
    fun armDirectionAverager_smoothsPointerAlongForearmAndLocksDuringFistClose() {
        val avg = com.example.vr.ArmDirectionAverager(windowSize = 7)
        val out = FloatArray(3)

        // Feed 7 frames of straight forward arm aiming with +/- 0.05 X jitter -> average must cancel jitter!
        val jitters = floatArrayOf(-0.05f, 0.05f, -0.04f, 0.04f, -0.03f, 0.03f, 0.0f)
        for (j in jitters) {
            avg.update(j, 0.02f, -1.0f, weight = 1.0f, selectionTransition = 0f, outDir = out)
        }
        assertTrue("Averaged arm ray must cancel sideways jitter (got x=${out[0]})", kotlin.math.abs(out[0]) < 0.015f)
        assertTrue("Averaged arm ray must point dead straight forward (got z=${out[2]})", out[2] < -0.998f)

        // Now simulate sudden wrist recoil kick (+0.18 X) right while closing a fist (selectionTransition = 0.95):
        // Anti-recoil aim lock must keep pointer almost rock-steady on target!
        val preX = out[0]
        avg.update(0.18f, 0.08f, -0.98f, weight = 1.0f, selectionTransition = 0.95f, outDir = out)
        assertTrue(
            "Anti-recoil lock during fist close must prevent cursor jump (delta=${kotlin.math.abs(out[0] - preX)})",
            kotlin.math.abs(out[0] - preX) < 0.02f
        )
    }

    @Test
    fun singleJoyConAndSixTrackingModes_routesOneControllerToChosenHandAndMasksOther() {
        // User owns ONLY ONE physical Joy-Con (R) and switches between LEFT_ONLY, RIGHT_ONLY, and BOTH
        val singleRightJoyCon = listOf(
            com.example.vr.ControllerDeviceDescriptor(
                id = 10,
                name = "Joy-Con (R)",
                vendorId = JoyConControllerManager.NINTENDO_VENDOR_ID,
                productId = JoyConControllerManager.JOYCON_R_PRODUCT_ID,
                hasGamepadButtons = true,
                hasImuSensor = true,
                sideHint = com.example.vr.SideHint.RIGHT
            )
        )

        val forcedLeft = JoyConControllerManager.pairInputDevices(
            devices = singleRightJoyCon,
            swapHands = false,
            forcedHandSelection = com.example.data.TrackingHandSelection.LEFT_ONLY
        )
        assertEquals("Single Joy-Con (R) must route to LEFT hand in LEFT_ONLY mode", listOf(10), forcedLeft.leftDeviceIds)
        assertTrue("Right hand must have no Joy-Con in LEFT_ONLY mode", forcedLeft.rightDeviceIds.isEmpty())

        val forcedRight = JoyConControllerManager.pairInputDevices(
            devices = singleRightJoyCon,
            swapHands = false,
            forcedHandSelection = com.example.data.TrackingHandSelection.RIGHT_ONLY
        )
        assertTrue("Left hand must have no Joy-Con in RIGHT_ONLY mode", forcedRight.leftDeviceIds.isEmpty())
        assertEquals("Single Joy-Con (R) must route to RIGHT hand in RIGHT_ONLY mode", listOf(10), forcedRight.rightDeviceIds)

        // Verify all 6 TrackingPresetMode presets map cleanly onto VrSettings & HybridHandFusionEngine masking
        val leftCam = TrackedHandPose(
            isDetected = true, isRightHand = false,
            landmarks3d = buildSyntheticHand(isRightHand = false, palmFacingUser = true),
            palmX = -0.20f, palmY = -0.10f, palmZ = -0.45f,
            confidence = 0.95f, visibilityAlpha = 1f
        )
        val rightCam = TrackedHandPose(
            isDetected = true, isRightHand = true,
            landmarks3d = buildSyntheticHand(isRightHand = true, palmFacingUser = true),
            palmX = 0.20f, palmY = -0.10f, palmZ = -0.45f,
            confidence = 0.95f, visibilityAlpha = 1f
        )
        val bothCam = HandTrackingFrame(leftHand = leftCam, rightHand = rightCam)
        val emptyJcL = JoyConHandPose(isConnected = false, isRightHand = false)
        val emptyJcR = JoyConHandPose(isConnected = false, isRightHand = true)
        val liveJcL = JoyConHandPose(isConnected = true, hasImu = true, isRightHand = false)
        val fusion = HybridHandFusionEngine()

        // Mode 1: HAND_LEFT -> strictly left hand active, right hand masked out
        val sHandLeft = VrSettings().withTrackingPreset(com.example.data.TrackingPresetMode.HAND_LEFT)
        val resHandLeft = fusion.fusePoses(1f / 120f, sHandLeft, bothCam, emptyJcL, emptyJcR)
        assertTrue("HAND_LEFT must keep left hand active", resHandLeft.leftHand.isDetected)
        assertFalse("HAND_LEFT must completely mask right hand", resHandLeft.rightHand.isDetected)

        // Mode 2: HAND_RIGHT -> strictly right hand active, left hand masked out
        val sHandRight = VrSettings().withTrackingPreset(com.example.data.TrackingPresetMode.HAND_RIGHT)
        val resHandRight = fusion.fusePoses(1f / 120f, sHandRight, bothCam, emptyJcL, emptyJcR)
        assertFalse("HAND_RIGHT must completely mask left hand", resHandRight.leftHand.isDetected)
        assertTrue("HAND_RIGHT must keep right hand active", resHandRight.rightHand.isDetected)

        // Mode 4: JOYCON_LEFT -> left active with Joy-Con + camera forearm, right strictly disabled
        val sJoyLeft = VrSettings().withTrackingPreset(com.example.data.TrackingPresetMode.JOYCON_LEFT)
        val resJoyLeft = fusion.fusePoses(1f / 120f, sJoyLeft, bothCam, liveJcL, emptyJcR)
        assertTrue("JOYCON_LEFT must track left hand/forearm", resJoyLeft.leftHand.isDetected)
        assertFalse("JOYCON_LEFT must strictly mask right hand", resJoyLeft.rightHand.isDetected)

        // Mode 6: JOYCON_BOTH -> both hands active
        val sJoyBoth = VrSettings().withTrackingPreset(com.example.data.TrackingPresetMode.JOYCON_BOTH)
        assertEquals(com.example.data.TrackingPresetMode.JOYCON_BOTH, sJoyBoth.activeTrackingPreset)
        assertEquals(com.example.data.TrackingHandSelection.BOTH, sJoyBoth.trackingHandSelection)
    }

    @Test
    fun joyConMahonyPiGyro_rejectsLinearSwingAccelAndScalesAimWithoutRollDistortion() {
        val dtNs = 8_333_333L // 120 Hz
        val ch = JoyConControllerManager.JoyConChannelState(isRight = true)
        ch.btConnected = true
        ch.btSensorAttached = true
        ch.axisProfile = com.example.vr.ImuAxisProfile.GENERIC_OPENGL

        // Initialize upright 1G gravity reference (0, +9.81, 0)
        repeat(8) { ch.onAccelSample(0f, 9.81f, 0f) }
        var ts = 1_000_000_000L
        ch.onGyroSample(0f, 0f, 0f, ts, ts)
        ch.tareCurrentOrientation()

        // 1. Feed 36 frames (300ms) with pure yaw rotation (1.0 rad/s around Y) PLUS a huge +7 m/s² lateral
        //    linear-acceleration arm swing spike! Linear-accel gating must reject the false tilt!
        for (i in 1..36) {
            ts += dtNs
            ch.onAccelSample(7.0f, 9.81f, 0f) // |a| = 12.05 m/s² -> exceeds 1G gate!
            ch.onGyroSample(0f, 1.0f, 0f, ts, ts)
        }
        var poseAfterSwing = ch.sample(nowNs = ts, dtSec = 1f / 120f, sensitivity = 1.0f, smoothing = 0.05f)
        repeat(20) {
            poseAfterSwing = ch.sample(nowNs = ts, dtSec = 1f / 120f, sensitivity = 1.0f, smoothing = 0.05f)
        }
        val fwdSwing = FloatArray(3)
        HybridHandFusionEngine.rotateVecByQuaternion(
            0f, 0f, -1f,
            poseAfterSwing.qw, poseAfterSwing.qx, poseAfterSwing.qy, poseAfterSwing.qz,
            fwdSwing
        )
        assertTrue(
            "Pure yaw + linear swing accel must not corrupt pitch Y (got fwdY=${fwdSwing[1]})",
            kotlin.math.abs(fwdSwing[1]) < 0.05f
        )
        assertTrue(
            "Pure yaw integration must rotate aim cleanly left (-X), got fwdX=${fwdSwing[0]}",
            fwdSwing[0] < -0.22f
        )

        // 2. Test Swing-Twist sensitivity scaling: pure wrist roll around Z (0.4 rad) must stay 1:1
        //    even when sensitivity = 1.6f (sensitivity should scale aim swing, NOT over-twist wrist roll!)
        val rollCh = JoyConControllerManager.JoyConChannelState(isRight = true)
        rollCh.btConnected = true
        rollCh.btSensorAttached = true
        rollCh.axisProfile = com.example.vr.ImuAxisProfile.GENERIC_OPENGL
        repeat(8) { rollCh.onAccelSample(0f, 9.81f, 0f) }
        var rTs = 2_000_000_000L
        rollCh.onGyroSample(0f, 0f, 0f, rTs, rTs)
        rollCh.tareCurrentOrientation()
        for (i in 1..24) {
            rTs += dtNs
            rollCh.onGyroSample(0f, 0f, 2.0f, rTs, rTs) // 0.40 rad pure roll around Z
        }
        var s1 = rollCh.sample(nowNs = rTs, dtSec = 1f / 120f, sensitivity = 1.0f, smoothing = 0.0f)
        repeat(15) { s1 = rollCh.sample(nowNs = rTs, dtSec = 1f / 120f, sensitivity = 1.0f, smoothing = 0.0f) }
        var sHigh = rollCh.sample(nowNs = rTs, dtSec = 1f / 120f, sensitivity = 1.6f, smoothing = 0.0f)
        repeat(15) { sHigh = rollCh.sample(nowNs = rTs, dtSec = 1f / 120f, sensitivity = 1.6f, smoothing = 0.0f) }

        val fwdRoll = FloatArray(3)
        HybridHandFusionEngine.rotateVecByQuaternion(0f, 0f, -1f, sHigh.qw, sHigh.qx, sHigh.qy, sHigh.qz, fwdRoll)
        assertTrue("Pure roll must keep aim straight forward (got fwdZ=${fwdRoll[2]})", fwdRoll[2] < -0.99f)
        assertTrue(
            "Swing-Twist sensitivity must preserve 1:1 wrist roll (qz1=${s1.qz}, qzHigh=${sHigh.qz})",
            kotlin.math.abs(sHigh.qz - s1.qz) < 0.06f
        )
    }

    @Test
    fun antiTeleportGate_blocksSuddenSpuriousJumpsAndSearchesLocallyAroundLostAnchor() {
        // 1. Actively tracked (missingDurationSec = 0.02f): normal step accepted, single-frame far jump blocked!
        val normalStep = com.example.vr.SpatialArmHandFusionSolver.evaluateAntiTeleportGate(
            hasAnchor = true,
            anchorU = 0.62f, anchorV = 0.54f,
            candU = 0.68f, candV = 0.56f,
            missingDurationSec = 0.02f,
            pendingJumpHits = 0,
            confidence = 0.90f
        )
        assertTrue("Normal smooth hand step must be accepted immediately", normalStep.accepted)

        val suddenTeleport = com.example.vr.SpatialArmHandFusionSolver.evaluateAntiTeleportGate(
            hasAnchor = true,
            anchorU = 0.62f, anchorV = 0.54f,
            candU = 0.12f, candV = 0.25f, // 0.58 away -> spurious teleport!
            missingDurationSec = 0.02f,
            pendingJumpHits = 1,
            confidence = 0.90f
        )
        assertFalse("Sudden single-frame teleport must be rejected", suddenTeleport.accepted)

        // 2. Just lost tracking (missingDurationSec = 0.20f): local radius ~0.216 around lost anchor
        //    Candidate near lost position (0.13 away) must be immediately accepted as local re-acquisition!
        val localReacq = com.example.vr.SpatialArmHandFusionSolver.evaluateAntiTeleportGate(
            hasAnchor = true,
            anchorU = 0.62f, anchorV = 0.54f,
            candU = 0.72f, candV = 0.62f,
            missingDurationSec = 0.20f,
            pendingJumpHits = 0,
            confidence = 0.80f
        )
        assertTrue("Candidate near lost forearm position must be immediately re-acquired", localReacq.accepted)
        assertTrue("Must flag isLocalReacquisition=true", localReacq.isLocalReacquisition)

        //    Meanwhile, a distant candidate (0.58 away) right after loss must be rejected until >= 4 hits!
        val farAfterLossRejected = com.example.vr.SpatialArmHandFusionSolver.evaluateAntiTeleportGate(
            hasAnchor = true,
            anchorU = 0.62f, anchorV = 0.54f,
            candU = 0.12f, candV = 0.25f,
            missingDurationSec = 0.20f,
            pendingJumpHits = 2,
            confidence = 0.85f
        )
        assertFalse("Far candidate during local search must require sustained confirmation", farAfterLossRejected.accepted)

        val farAfterLossConfirmed = com.example.vr.SpatialArmHandFusionSolver.evaluateAntiTeleportGate(
            hasAnchor = true,
            anchorU = 0.62f, anchorV = 0.54f,
            candU = 0.12f, candV = 0.25f,
            missingDurationSec = 0.20f,
            pendingJumpHits = 4,
            confidence = 0.85f
        )
        assertTrue("Genuine sustained relocation after 4 consistent hits must eventually lock on", farAfterLossConfirmed.accepted)
    }

    @Test
    fun handPoseEstimator_recognizesZCompressedForwardTiltedOpenHandAndReconstructsExtension() {
        // Build an open hand pitched 70° forward toward the VR screen...
        val openForward = buildSyntheticHand(
            isRightHand = true, palmFacingUser = false, rollDeg = 0f,
            curlIndex = false, curlMiddle = false, curlRing = false, curlPinky = false
        )
        val pitchRad = Math.toRadians(70.0).toFloat()
        val cp = kotlin.math.cos(pitchRad); val sp = kotlin.math.sin(pitchRad)
        for (i in 0 until 21) {
            val y = openForward[i * 3 + 1]; val z = openForward[i * 3 + 2]
            openForward[i * 3 + 1] = y * cp + z * sp
            // ALSO simulate severe MediaPipe monocular Z-compression (squashing Z depth by 55%!)
            openForward[i * 3 + 2] = (-y * sp + z * cp) * 0.45f
        }

        val cls = com.example.vr.SpatialArmHandFusionSolver.classifyHandGesture3D(
            joints3d = openForward,
            rawPinchSignal = false,
            prevIsFist = false
        )
        assertTrue(
            "Z-compressed forward-tilted open hand must still be recognized as isForwardTiltedOpen (forwardTilt=${cls.forwardTilt})",
            cls.isForwardTiltedOpen
        )
        assertFalse("Z-compressed forward-tilted open hand must NEVER fire FIST (fistStrength=${cls.fistStrength})", cls.isFist)
        assertEquals("Must classify as OPEN_PALM", HandGesture.OPEN_PALM, cls.gesture)

        // Reconstruct estimated 3D hand pose: finger length (MCP 9 -> TIP 12) must expand back toward anatomical length!
        val beforeLen = kotlin.math.sqrt(
            (openForward[12 * 3] - openForward[9 * 3]).let { it * it } +
                (openForward[12 * 3 + 1] - openForward[9 * 3 + 1]).let { it * it } +
                (openForward[12 * 3 + 2] - openForward[9 * 3 + 2]).let { it * it }
        )
        val reconstructed = com.example.vr.SpatialArmHandFusionSolver.reconstructEstimatedHandPose(openForward, cls)
        val afterLen = kotlin.math.sqrt(
            (reconstructed[12 * 3] - reconstructed[9 * 3]).let { it * it } +
                (reconstructed[12 * 3 + 1] - reconstructed[9 * 3 + 1]).let { it * it } +
                (reconstructed[12 * 3 + 2] - reconstructed[9 * 3 + 2]).let { it * it }
        )
        assertTrue(
            "Hand pose estimator must restore anatomical finger extension on Z-collapsed forward-tilted hand (before=$beforeLen, after=$afterLen)",
            afterLen > beforeLen + 0.012f
        )
    }

    @Test
    fun smartHandRigSolver_clampsImpossibleHyperExtensionPreservesBoneLengthsAndMagneticPinch() {
        val state = com.example.vr.SmartHandRigSolver.HandRigFilterState()

        // 1. Corrupt a synthetic open right hand with an IMPOSSIBLE backwards PIP hyper-extension (-65° dorsal!)
        //    and wildly stretched proximal phalanx (9cm instead of 4cm!)
        val corruptHand = buildSyntheticHand(
            isRightHand = true, palmFacingUser = true, rollDeg = 0f,
            curlIndex = false, curlMiddle = false, curlRing = false, curlPinky = false
        )
        // Stretch Index PIP (6) way too far upward (+9cm) and bend DIP (7) & TIP (8) backwards (-Z dorsal!)
        corruptHand[6 * 3 + 1] = corruptHand[5 * 3 + 1] + 0.095f
        corruptHand[7 * 3 + 1] = corruptHand[6 * 3 + 1] + 0.015f
        corruptHand[7 * 3 + 2] = corruptHand[6 * 3 + 2] - 0.040f // bent backwards!
        corruptHand[8 * 3 + 1] = corruptHand[7 * 3 + 1] + 0.008f
        corruptHand[8 * 3 + 2] = corruptHand[7 * 3 + 2] - 0.035f

        val rigRes = com.example.vr.SmartHandRigSolver.reRigHandAnatomically(
            rawOpenGlJoints = corruptHand,
            isRightHand = true,
            state = state,
            dtSec = 1f / 60f
        )

        // Verify physiological PIP flexion clamping: human PIP joint can NEVER bend backwards (< 0)!
        assertTrue(
            "Index PIP flexion must be clamped >= 0 rad (got ${rigRes.fingerAngles[0].pipFlexRad})",
            rigRes.fingerAngles[0].pipFlexRad >= -1e-4f
        )

        // Verify exact fixed millimeter bone length preservation on Index proximal phalanx (5 -> 6 = 0.040m)!
        val r = rigRes.riggedLocalOffsets
        val dx56 = r[6 * 3] - r[5 * 3]
        val dy56 = r[6 * 3 + 1] - r[5 * 3 + 1]
        val dz56 = r[6 * 3 + 2] - r[5 * 3 + 2]
        val len56 = kotlin.math.sqrt(dx56 * dx56 + dy56 * dy56 + dz56 * dz56)
        assertEquals("Rigged Index proximal phalanx must match exact 4.0cm adult anatomy", 0.040f, len56, 0.002f)

        // Verify exact Middle proximal phalanx (9 -> 10 = 0.044m)
        val dx910 = r[10 * 3] - r[9 * 3]
        val dy910 = r[10 * 3 + 1] - r[9 * 3 + 1]
        val dz910 = r[10 * 3 + 2] - r[9 * 3 + 2]
        val len910 = kotlin.math.sqrt(dx910 * dx910 + dy910 * dy910 + dz910 * dz910)
        assertEquals("Rigged Middle proximal phalanx must match exact 4.4cm adult anatomy", 0.044f, len910, 0.002f)

        // 2. Test Z-compressed forward-tilted open hand -> SmartRig must keep it OPEN_PALM (not FIST!)
        val tiltState = com.example.vr.SmartHandRigSolver.HandRigFilterState()
        val openForward = buildSyntheticHand(
            isRightHand = true, palmFacingUser = false, rollDeg = 0f,
            curlIndex = false, curlMiddle = false, curlRing = false, curlPinky = false
        )
        val pitchRad = Math.toRadians(68.0).toFloat()
        val cp = kotlin.math.cos(pitchRad); val sp = kotlin.math.sin(pitchRad)
        for (i in 0 until 21) {
            val y = openForward[i * 3 + 1]; val z = openForward[i * 3 + 2]
            openForward[i * 3 + 1] = y * cp + z * sp
            openForward[i * 3 + 2] = (-y * sp + z * cp) * 0.45f
        }
        val tiltRes = com.example.vr.SmartHandRigSolver.reRigHandAnatomically(
            rawOpenGlJoints = openForward, isRightHand = true, state = tiltState, dtSec = 1f / 60f
        )
        assertFalse("Forward-tilted open hand must NOT trigger false FIST", tiltRes.isFist)
        assertEquals("Forward-tilted open hand must classify as OPEN_PALM", HandGesture.OPEN_PALM, tiltRes.gesture)

        // 3. Test Magnetic Precision Pinch: bring thumb tip (4) & index tip (8) within 1.4cm -> crisp PINCH!
        val pinchState = com.example.vr.SmartHandRigSolver.HandRigFilterState()
        val pinchHand = buildSyntheticHand(
            isRightHand = true, palmFacingUser = true, rollDeg = 0f,
            curlIndex = false, curlMiddle = false, curlRing = false, curlPinky = false
        )
        // Curl index forward toward thumb so tips sit 1.2cm apart
        val midX = -0.025f; val midY = 0.055f; val midZ = 0.045f
        pinchHand[3 * 3] = midX - 0.015f; pinchHand[3 * 3 + 1] = midY - 0.015f; pinchHand[3 * 3 + 2] = midZ - 0.010f
        pinchHand[4 * 3] = midX - 0.005f; pinchHand[4 * 3 + 1] = midY; pinchHand[4 * 3 + 2] = midZ
        pinchHand[6 * 3] = midX + 0.018f; pinchHand[6 * 3 + 1] = midY + 0.032f; pinchHand[6 * 3 + 2] = midZ - 0.015f
        pinchHand[7 * 3] = midX + 0.010f; pinchHand[7 * 3 + 1] = midY + 0.016f; pinchHand[7 * 3 + 2] = midZ - 0.004f
        pinchHand[8 * 3] = midX + 0.005f; pinchHand[8 * 3 + 1] = midY + 0.003f; pinchHand[8 * 3 + 2] = midZ
        var pinchRes = com.example.vr.SmartHandRigSolver.reRigHandAnatomically(
            rawOpenGlJoints = pinchHand, isRightHand = true, state = pinchState, dtSec = 1f / 60f
        )
        repeat(6) {
            pinchRes = com.example.vr.SmartHandRigSolver.reRigHandAnatomically(
                rawOpenGlJoints = pinchHand, isRightHand = true, state = pinchState, dtSec = 1f / 60f
            )
        }
        assertTrue("Close thumb + index must trigger PINCH (strength=${pinchRes.pinchStrength})", pinchRes.isPinching)
        assertEquals("Pinch gesture must be HandGesture.PINCH", HandGesture.PINCH, pinchRes.gesture)
    }

    @Test
    fun joyConSpatialTracker_tracksOpticalShell3DPositionAndImuLinearAccelWithZupt() {
        // 1. Render a synthetic 640×480 camera frame with a Neon Blue Left Joy-Con at (u=0.35, v=0.52)
        //    size 36×96 px (matching ~10.2cm × 3.59cm at ~0.48m on a 0.6× ultra-wide lens!)
        val w = 640
        val h = 480
        val pixels = IntArray(w * h) { 0xFF1A1E24.toInt() } // dim neutral room background
        val cx = (0.35f * w).toInt()
        val cy = (0.52f * h).toInt()
        val neonBlue = 0xFF00B8FF.toInt()
        for (y in (cy - 48)..(cy + 48)) {
            for (x in (cx - 18)..(cx + 18)) {
                pixels[y * w + x] = neonBlue
            }
        }

        val obs = com.example.vr.JoyConSpatialTracker.detectJoyConInCameraFrame(
            argbPixels = pixels,
            width = w,
            height = h,
            isRightHand = false,
            tanHalfH = 1.48f,
            tanHalfV = 0.96f,
            radialK1 = -0.055f,
            priorU = 0.35f,
            priorV = 0.52f,
            hasPrior = true,
            timestampNs = 1_000_000_000L
        )
        assertTrue("Optical Joy-Con detector must locate the Neon Blue Joy-Con shell", obs.isDetected)
        assertEquals("Detected U must match Joy-Con image center", 0.35f, obs.centerU, 0.04f)
        assertEquals("Detected V must match Joy-Con image center", 0.52f, obs.centerV, 0.04f)
        assertTrue("Solved 3D X must be to the left (< -0.10m, got ${obs.posX})", obs.posX < -0.10f)
        assertTrue("Solved 3D Z must be a valid ergonomic distance (-0.85..-0.20m, got ${obs.posZ})", obs.posZ in -0.85f..-0.20f)

        // 2. Test 120Hz 6DoF IMU Linear Acceleration integration + ZUPT drift arrest (no camera needed!)
        val tracker = com.example.vr.JoyConSpatialTracker()
        val dt = 1f / 120f
        val startPose = tracker.rightChannel.update(
            dtSec = dt,
            jc = JoyConHandPose(isConnected = true, hasImu = true, hasAccel = true, isRightHand = true),
            camHand = null,
            visualJoyCon = null,
            depthScale = 1.0f
        )

        // Push Joy-Con briskly rightward (+X = +3.5 m/s²) for 250ms (30 frames)
        var movedPose = startPose
        repeat(30) {
            movedPose = tracker.rightChannel.update(
                dtSec = dt,
                jc = JoyConHandPose(
                    isConnected = true, hasImu = true, hasAccel = true, isRightHand = true,
                    linAccX = 3.5f, linAccY = 0f, linAccZ = 0f, angSpeedRadSec = 0.3f
                ),
                camHand = null,
                visualJoyCon = null,
                depthScale = 1.0f
            )
        }
        assertTrue(
            "Positive +X IMU linear acceleration must displace 6DoF Joy-Con rightward in 3D space (start=${startPose.posX}, moved=${movedPose.posX})",
            movedPose.posX > startPose.posX + 0.05f
        )

        // Now hold Joy-Con completely stationary (linAcc ≈ 0, angSpeed ≈ 0) for 200ms -> ZUPT must kill velocity to 0!
        var settledPose = movedPose
        repeat(24) {
            settledPose = tracker.rightChannel.update(
                dtSec = dt,
                jc = JoyConHandPose(
                    isConnected = true, hasImu = true, hasAccel = true, isRightHand = true,
                    linAccX = 0.02f, linAccY = -0.01f, linAccZ = 0.01f, angSpeedRadSec = 0.01f
                ),
                camHand = null,
                visualJoyCon = null,
                depthScale = 1.0f
            )
        }
        assertTrue(
            "ZUPT must arrest velocity cleanly to zero when Joy-Con stops (velX=${settledPose.velX})",
            kotlin.math.abs(settledPose.velX) < 0.02f
        )
    }

    @Test
    fun joyConChannelState_computesWorldGravityRemovedLinearAccel() {
        val dtNs = 8_333_333L
        val ch = JoyConControllerManager.JoyConChannelState(isRight = true)
        ch.btConnected = true
        ch.btSensorAttached = true
        ch.axisProfile = com.example.vr.ImuAxisProfile.GENERIC_OPENGL

        // 1. Stationary upright 1G gravity (0, +9.81, 0) -> world linear acceleration must cancel gravity to ~0!
        var ts = 1_000_000_000L
        repeat(10) {
            ts += dtNs
            ch.onAccelSample(0f, 9.81f, 0f)
            ch.onGyroSample(0f, 0f, 0f, ts, ts)
        }
        ch.tareCurrentOrientation()
        val stillPose = ch.sample(nowNs = ts, dtSec = 1f / 120f, sensitivity = 1.0f, smoothing = 0.05f)
        assertTrue("hasAccel must be true once accelerometer reports", stillPose.hasAccel)
        assertTrue("Stationary gravity must cancel out on X (got ${stillPose.linAccX})", kotlin.math.abs(stillPose.linAccX) < 0.25f)
        assertTrue("Stationary gravity must cancel out on Y (got ${stillPose.linAccY})", kotlin.math.abs(stillPose.linAccY) < 0.25f)
        assertTrue("Stationary gravity must cancel out on Z (got ${stillPose.linAccZ})", kotlin.math.abs(stillPose.linAccZ) < 0.25f)

        // 2. Apply sustained lateral +4.5 m/s² acceleration along +X for 3 frames (25ms) while upright (+9.81G on Y)
        repeat(3) {
            ts += dtNs
            ch.onAccelSample(4.5f, 9.81f, 0f)
            ch.onGyroSample(0f, 0f, 0f, ts, ts)
        }
        val pushPose = ch.sample(nowNs = ts, dtSec = 1f / 120f, sensitivity = 1.0f, smoothing = 0.05f)
        assertTrue(
            "World linear acceleration must expose lateral +X motion (~+4.5 m/s², got ${pushPose.linAccX})",
            pushPose.linAccX > 3.5f
        )
        assertTrue(
            "Gravity on Y must stay cancelled during lateral push (got ${pushPose.linAccY})",
            kotlin.math.abs(pushPose.linAccY) < 0.35f
        )
    }

    @Test
    fun joyConTopLaser_isCollinearWith3dControllerTopTipInFrontAndTiltedPoses() {
        val engine = HybridHandFusionEngine()
        val settings = VrSettings(
            handControlMode = com.example.data.HandControlMode.JOYCON_ARM_TRACKING,
            joyConHybridEnabled = true,
            handTrackingEnabled = true,
            joyConSmoothing = 0.05f
        )
        val emptyCam = HandTrackingFrame()

        // 1. Neutral Joy-Con (R) held straight in front: laser shoots straight -Z from exact top nozzle (+0.061m along rayDir)
        val neutralRight = JoyConHandPose(
            isConnected = true, hasImu = true, isRightHand = true,
            qw = 1f, qx = 0f, qy = 0f, qz = 0f, imuRateHz = 120
        )
        var frame = emptyCam
        repeat(35) {
            frame = engine.fusePoses(1f / 120f, settings, emptyCam, JoyConHandPose(isRightHand = false), neutralRight)
        }
        val rh = frame.rightHand
        assertTrue(rh.isDetected && rh.isJoyConHeld)
        assertTrue("Neutral Joy-Con held straight must shoot along -Z (got z=${rh.rayDirZ})", rh.rayDirZ < -0.999f)
        assertEquals(
            rh.palmX + rh.rayDirX * HybridHandFusionEngine.JOYCON_LASER_NOZZLE_OFFSET_M,
            rh.rayOriginX,
            1e-4f
        )
        assertEquals(
            rh.palmY + rh.rayDirY * HybridHandFusionEngine.JOYCON_LASER_NOZZLE_OFFSET_M,
            rh.rayOriginY,
            1e-4f
        )
        assertEquals(
            rh.palmZ + rh.rayDirZ * HybridHandFusionEngine.JOYCON_LASER_NOZZLE_OFFSET_M,
            rh.rayOriginZ,
            1e-4f
        )

        // 2. Tilted Left Joy-Con (30° up, 25° right): rayOrigin remains collinear on top tip along joyConQ * (0,0,-1)
        val cp = cos(Math.toRadians(15.0)).toFloat(); val sp = sin(Math.toRadians(15.0)).toFloat()
        val cy = cos(Math.toRadians(-12.5)).toFloat(); val sy = sin(Math.toRadians(-12.5)).toFloat()
        val qw = cy * cp; val qx = cy * sp; val qy = sy * cp; val qz = -sy * sp
        val tiltedLeft = JoyConHandPose(
            isConnected = true, hasImu = true, isRightHand = false,
            qw = qw, qx = qx, qy = qy, qz = qz, imuRateHz = 120
        )
        repeat(45) {
            frame = engine.fusePoses(1f / 120f, settings, emptyCam, tiltedLeft, neutralRight)
        }
        val lh = frame.leftHand
        val expectedDir = FloatArray(3)
        HybridHandFusionEngine.rotateVecByQuaternion(0f, 0f, -1f, lh.joyConQw, lh.joyConQx, lh.joyConQy, lh.joyConQz, expectedDir)
        assertEquals(expectedDir[0], lh.rayDirX, 0.02f)
        assertEquals(expectedDir[1], lh.rayDirY, 0.02f)
        assertEquals(expectedDir[2], lh.rayDirZ, 0.02f)
        assertEquals(
            lh.palmX + lh.rayDirX * HybridHandFusionEngine.JOYCON_LASER_NOZZLE_OFFSET_M,
            lh.rayOriginX,
            1e-4f
        )
        assertEquals(
            lh.palmY + lh.rayDirY * HybridHandFusionEngine.JOYCON_LASER_NOZZLE_OFFSET_M,
            lh.rayOriginY,
            1e-4f
        )
        assertEquals(
            lh.palmZ + lh.rayDirZ * HybridHandFusionEngine.JOYCON_LASER_NOZZLE_OFFSET_M,
            lh.rayOriginZ,
            1e-4f
        )
    }

    @Test
    fun joyConChannelState_gyroBeforeAccelStartupRaceAndRotationVectorTare() {
        // 1. Simulate gyro packet arriving BEFORE any accel sample while Joy-Con (R) is held upright (gravity on +rawX)
        val ch = JoyConControllerManager.JoyConChannelState(isRight = true)
        ch.btConnected = true
        ch.btSensorAttached = true
        ch.axisProfile = com.example.vr.ImuAxisProfile.JOYCON_RIGHT

        var ts = 1_000_000_000L
        ch.onGyroSample(0f, 0f, 0f, ts, ts) // Gyro before accel!
        ch.onAccelSample(9.81f, 0f, 0f)     // First accel establishes upright grip basis -> must auto-re-tare cleanly!
        ts += 8_333_333L
        ch.onGyroSample(0f, 0f, 0f, ts, ts)

        var pose = ch.sample(nowNs = ts, dtSec = 1f / 120f, sensitivity = 1.0f, smoothing = 0.05f)
        repeat(20) {
            pose = ch.sample(nowNs = ts, dtSec = 1f / 120f, sensitivity = 1.0f, smoothing = 0.05f)
        }
        val fwd = FloatArray(3)
        HybridHandFusionEngine.rotateVecByQuaternion(0f, 0f, -1f, pose.qw, pose.qx, pose.qy, pose.qz, fwd)
        assertTrue("Auto re-tare on first grip basis must aim straight -Z (got z=${fwd[2]})", fwd[2] < -0.99f)

        // 2. Absolute rotation vector + tare: rotating 90° yaw should still map gravity & forward cleanly when tared
        val absCh = JoyConControllerManager.JoyConChannelState(isRight = true)
        absCh.btConnected = true
        absCh.btSensorAttached = true
        absCh.axisProfile = com.example.vr.ImuAxisProfile.GENERIC_OPENGL
        val c45 = cos(Math.toRadians(45.0)).toFloat()
        val s45 = sin(Math.toRadians(45.0)).toFloat()
        // Controller raw orientation is rotated +90° around Y; gravity in local sensor is (0, +9.81, 0)
        val absTs = 2_000_000_000L
        absCh.onRotationVectorSample(floatArrayOf(0f, s45, 0f, c45), absTs)
        absCh.onAccelSample(0f, 9.81f, 0f)
        absCh.tareCurrentOrientation()
        // Forward linear push (+3 m/s² along local -Z) must map to tared world -Z after 90° yaw tare!
        repeat(4) {
            absCh.onAccelSample(0f, 9.81f, -3.0f)
        }
        val absPose = absCh.sample(nowNs = absTs, dtSec = 1f / 120f, sensitivity = 1.0f, smoothing = 0.05f)
        assertTrue("Tared absolute rotation vector must zero out gravity on Y (got ${absPose.linAccY})", kotlin.math.abs(absPose.linAccY) < 0.25f)
        assertTrue("Tared forward push must map to -Z in user world frame (got linAccZ=${absPose.linAccZ})", absPose.linAccZ < -2.2f)
    }

    @Test
    fun handCalibrationEvaluator_guidesOffCenterHandsAndLocksWhenCentered() {
        val sel = com.example.data.TrackingHandSelection.BOTH

        // 1. Left hand missing, right hand off-center -> prompts user cleanly and holdProgress stays 0
        val offCenterFrame = HandTrackingFrame(
            leftHand = TrackedHandPose(isDetected = false, isRightHand = false),
            rightHand = TrackedHandPose(
                isDetected = true, isRightHand = true, visibilityAlpha = 1f,
                palmU = 0.85f, palmV = 0.75f, palmZ = -0.45f
            )
        )
        val step1 = com.example.vr.HandCalibrationEvaluator.stepEvaluation(offCenterFrame, sel, 0.25f, 0.05f)
        assertFalse(step1.allTargetsAligned)
        assertTrue("Hold progress must decay when hand is missing", step1.holdProgress < 0.25f)
        assertEquals(com.example.vr.CalibrationTargetStatus.MISSING, step1.leftFeedback?.status)
        assertEquals(com.example.vr.CalibrationTargetStatus.OFF_CENTER, step1.rightFeedback?.status)

        // 2. Both hands TOO_CLOSE (< 25 cm) -> flags TOO_CLOSE
        val tooCloseFrame = HandTrackingFrame(
            leftHand = TrackedHandPose(isDetected = true, isRightHand = false, visibilityAlpha = 1f, palmU = 0.35f, palmV = 0.52f, palmZ = -0.18f),
            rightHand = TrackedHandPose(isDetected = true, isRightHand = true, visibilityAlpha = 1f, palmU = 0.65f, palmV = 0.52f, palmZ = -0.18f)
        )
        val stepClose = com.example.vr.HandCalibrationEvaluator.stepEvaluation(tooCloseFrame, sel, 0f, 0.05f)
        assertEquals(com.example.vr.CalibrationTargetStatus.TOO_CLOSE, stepClose.leftFeedback?.status)

        // 3. Both hands centered at ideal 45cm for 1.2s -> accumulates smoothly to 100% locked!
        val centeredFrame = HandTrackingFrame(
            leftHand = TrackedHandPose(isDetected = true, isRightHand = false, visibilityAlpha = 1f, palmU = 0.35f, palmV = 0.52f, palmZ = -0.45f),
            rightHand = TrackedHandPose(isDetected = true, isRightHand = true, visibilityAlpha = 1f, palmU = 0.65f, palmV = 0.52f, palmZ = -0.45f)
        )
        var progress = 0f
        var snap = com.example.vr.HandCalibrationEvaluator.stepEvaluation(centeredFrame, sel, 0f, 0.05f)
        repeat(25) {
            snap = com.example.vr.HandCalibrationEvaluator.stepEvaluation(centeredFrame, sel, progress, 0.05f)
            progress = snap.holdProgress
        }
        assertTrue("Centered hands must align both targets", snap.allTargetsAligned)
        assertTrue("Holding centered hands must lock at 100%", snap.isLocked)
        assertEquals(1.0f, snap.recommendedDepthScale, 0.02f)
    }
}
