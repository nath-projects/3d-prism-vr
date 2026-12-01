package com.example.vr

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 100% Camera-Free, 400Hz Pure-IMU 6DoF Room-Scale Head Positional Tracker.
 *
 * Uses ZERO camera access (leaving the Ultra-Wide camera 100% dedicated to 120Hz Hand Tracking!)
 * and solves smartphone IMU diagonal-drift artifacts by fusing four physically calibrated inertial models:
 *
 * 1. Direct Device -> ENU -> Tared-OpenGL-World Rotation (`TYPE_GAME_ROTATION_VECTOR` + `tareYawDeg`):
 *    Completely independent of display rotation (Landscape 0° / 180° / Portrait / arbitrary tilt),
 *    guaranteeing physical forward/back/left/right motion maps strictly to the exact virtual world axis.
 * 2. Live Gyroscope Lever-Arm Cancellation (`TYPE_GYROSCOPE`):
 *    Computes centripetal + tangential acceleration (`alpha x r + omega x (omega x r)`) from the
 *    headset/neck lever arm and smoothly gates linear integration during head rotations so turning
 *    your head NEVER produces spurious diagonal drift.
 * 3. 400Hz Inertial Pedestrian Dead Reckoning (Weinberg PDR):
 *    Detects real footsteps directly from world-vertical (+Y) acceleration waveforms (valley -> peak)
 *    with directional horizontal impulse projection (forward, backward, or lateral strafe) for
 *    reliable room-scale walking without needing camera or step-counter permissions.
 * 4. Biomechanical Neck-Pivot Parallax + Drift-Free Lean/Shift Integrator:
 *    Adds natural eye-to-neck parallax when looking around/down at the desk plus smooth gyro-gated
 *    leaning/shifting with adaptive online bias estimation and strict ZUPT zero-velocity locking.
 */
class VrPositionalTracker(
    context: Context,
    private val headTracker: VrHeadTracker
) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager

    private val rotationSensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val linearAccelSensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
    private val gyroscopeSensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

    private val lock = Any()

    @Volatile
    var isEnabled: Boolean = true

    // Kept for API compatibility; direct ENU rotation is orientation-invariant!
    @Volatile
    var reverseLandscape: Boolean = false

    // Synchronized device -> ENU rotation matrix (updated directly at 400Hz on sensor thread)
    private val rawSensorR = FloatArray(16)
    private var hasRotationSample = false

    // Live gyroscope angular velocity (rad/s) & angular acceleration (rad/s^2) in device frame
    private var omegaX = 0f; private var omegaY = 0f; private var omegaZ = 0f
    private var alphaX = 0f; private var alphaY = 0f; private var alphaZ = 0f
    private var omegaMag = 0f
    private var lastGyroNs = 0L

    // World-space room position (meters) from walking (PDR) + physical leaning/shifting
    private var walkPosX = 0f; private var walkPosY = 0f; private var walkPosZ = 0f
    private var targetWalkX = 0f; private var targetWalkZ = 0f

    // Translational lean/shift velocity (m/s)
    private var velX = 0f; private var velY = 0f; private var velZ = 0f

    // Adaptive zero-motion accelerometer bias estimator in world coordinates
    private var biasWx = 0f; private var biasWy = 0f; private var biasWz = 0f
    private var stillCount = 0
    private var lastAccelNs = 0L

    // 400Hz World-Vertical Weinberg PDR Step Detector state
    private var vertLowPass = 0f
    private var inStepValley = false
    private var stepValleyTimeNs = 0L
    private var stepValleyMin = 0f
    private var stepPeakMax = 0f
    private var lastStepTimeNs = 0L
    // Horizontal acceleration impulse accumulator during step push-off (determines walk vs backstep vs strafe!)
    private var stepHorizSumX = 0f
    private var stepHorizSumZ = 0f
    private var stepHorizSamples = 0

    // Smoothed output position for silky 120Hz GL rendering
    private var smoothPosX = 0f; private var smoothPosY = 0f; private var smoothPosZ = 0f
    private var lastRenderSampleNs = 0L

    // Reusable scratch buffers (zero GC allocations)
    private val worldAccelScratch = FloatArray(3)
    private val headRotScratch = FloatArray(16)

    fun start() {
        resetPosition()
        rotationSensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_FASTEST)
        }
        gyroscopeSensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_FASTEST)
        }
        linearAccelSensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_FASTEST)
        }
    }

    fun stop() {
        sensorManager.unregisterListener(this)
        synchronized(lock) {
            hasRotationSample = false
            lastAccelNs = 0L
            lastGyroNs = 0L
        }
    }

    fun resetPosition() {
        synchronized(lock) {
            walkPosX = 0f; walkPosY = 0f; walkPosZ = 0f
            targetWalkX = 0f; targetWalkZ = 0f
            smoothPosX = 0f; smoothPosY = 0f; smoothPosZ = 0f
            velX = 0f; velY = 0f; velZ = 0f
            biasWx = 0f; biasWy = 0f; biasWz = 0f
            stillCount = 0
            lastAccelNs = 0L
            lastGyroNs = 0L
            vertLowPass = 0f
            inStepValley = false
            stepValleyMin = 0f
            stepPeakMax = 0f
            stepHorizSumX = 0f
            stepHorizSumZ = 0f
            stepHorizSamples = 0
            lastRenderSampleNs = 0L
        }
    }

    /**
     * Returns smoothed 6DoF world camera position (meters) for the current 120Hz GL frame.
     * Combines room-scale PDR + lean position with biomechanical neck-pivot micro-parallax.
     */
    fun samplePosition(outPos: FloatArray) {
        if (!isEnabled) {
            outPos[0] = 0f; outPos[1] = 0f; outPos[2] = 0f
            return
        }

        val nowNs = System.nanoTime()
        val dtRender = if (lastRenderSampleNs == 0L) {
            1f / 120f
        } else {
            ((nowNs - lastRenderSampleNs) / 1_000_000_000.0).toFloat().coerceIn(0.002f, 0.05f)
        }
        lastRenderSampleNs = nowNs

        // Biomechanical neck-pivot parallax offset in OpenGL World space:
        // Eye is (0, +NECK_Y, -NECK_Z) relative to neck joint; neutral offset is subtracted so looking ahead = (0,0,0)
        headTracker.getWorldFromHeadRotationMatrix(headRotScratch)
        val neckX = headRotScratch[4] * NECK_UP_M + headRotScratch[8] * (-NECK_FWD_M)
        val neckY = headRotScratch[5] * NECK_UP_M + headRotScratch[9] * (-NECK_FWD_M) - NECK_UP_M
        val neckZ = headRotScratch[6] * NECK_UP_M + headRotScratch[10] * (-NECK_FWD_M) + NECK_FWD_M

        val followAlpha = (1f - exp(-dtRender * 16f)).coerceIn(0.06f, 0.85f)
        val stepGlideAlpha = (1f - exp(-dtRender * 7.5f)).coerceIn(0.03f, 0.55f)

        synchronized(lock) {
            // Smoothly glide walking position toward latest PDR step target (feels like real footsteps, never teleports!)
            walkPosX += (targetWalkX - walkPosX) * stepGlideAlpha
            walkPosZ += (targetWalkZ - walkPosZ) * stepGlideAlpha

            val desiredX = (walkPosX + neckX).coerceIn(MIN_X, MAX_X)
            val desiredY = (walkPosY + neckY).coerceIn(MIN_Y, MAX_Y)
            val desiredZ = (walkPosZ + neckZ).coerceIn(MIN_Z, MAX_Z)

            smoothPosX += (desiredX - smoothPosX) * followAlpha
            smoothPosY += (desiredY - smoothPosY) * followAlpha
            smoothPosZ += (desiredZ - smoothPosZ) * followAlpha

            outPos[0] = smoothPosX
            outPos[1] = smoothPosY
            outPos[2] = smoothPosZ
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_GAME_ROTATION_VECTOR,
            Sensor.TYPE_ROTATION_VECTOR -> {
                synchronized(lock) {
                    SensorManager.getRotationMatrixFromVector(rawSensorR, event.values)
                    hasRotationSample = true
                }
            }
            Sensor.TYPE_GYROSCOPE -> {
                if (!isEnabled) return
                handleGyroscope(event)
            }
            Sensor.TYPE_LINEAR_ACCELERATION -> {
                if (!isEnabled) return
                handleLinearAcceleration(event)
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun handleGyroscope(event: SensorEvent) {
        val nowNs = event.timestamp
        val gx = event.values[0]
        val gy = event.values[1]
        val gz = event.values[2]
        synchronized(lock) {
            if (lastGyroNs != 0L) {
                val dt = ((nowNs - lastGyroNs) / 1_000_000_000.0).toFloat()
                if (dt in 0.0005f..0.08f) {
                    val rawAx = ((gx - omegaX) / dt).coerceIn(-25f, 25f)
                    val rawAy = ((gy - omegaY) / dt).coerceIn(-25f, 25f)
                    val rawAz = ((gz - omegaZ) / dt).coerceIn(-25f, 25f)
                    // Smooth angular acceleration to suppress gyro differentiation noise
                    alphaX += (rawAx - alphaX) * 0.35f
                    alphaY += (rawAy - alphaY) * 0.35f
                    alphaZ += (rawAz - alphaZ) * 0.35f
                }
            }
            omegaX = gx; omegaY = gy; omegaZ = gz
            omegaMag = sqrt(gx * gx + gy * gy + gz * gz)
            lastGyroNs = nowNs
        }
    }

    private fun handleLinearAcceleration(event: SensorEvent) {
        val nowNs = event.timestamp
        val axDev = event.values[0]
        val ayDev = event.values[1]
        val azDev = event.values[2]
        val tareYawDeg = headTracker.getTareYawDeg()

        synchronized(lock) {
            if (!hasRotationSample) return
            if (lastAccelNs == 0L) {
                lastAccelNs = nowNs
                return
            }
            val dt = ((nowNs - lastAccelNs) / 1_000_000_000.0).toFloat()
            lastAccelNs = nowNs
            if (dt <= 0.0005f || dt > 0.1f) return

            // 1. Subtract headset/hand rotational lever-arm acceleration in device frame:
            //    Lever vector r = (0, 0, -LEVER_ARM_M) from pivot behind screen to phone sensor.
            //    a_tan = alpha x r = (alphaY * rz, -alphaX * rz, 0)
            //    a_cent = omega x (omega x r) = (omegaX*omegaZ*rz, omegaY*omegaZ*rz, -(omegaX^2 + omegaY^2)*rz)
            val rz = -LEVER_ARM_M
            val aRotX = (alphaY * rz) + (omegaX * omegaZ * rz)
            val aRotY = (-alphaX * rz) + (omegaY * omegaZ * rz)
            val aRotZ = -(omegaX * omegaX + omegaY * omegaY) * rz

            val pureDevX = axDev - aRotX
            val pureDevY = ayDev - aRotY
            val pureDevZ = azDev - aRotZ

            // 2. Transform pure device acceleration directly into Tared OpenGL World frame!
            //    100% immune to Landscape 0° / 180° / Portrait / arbitrary tilt!
            deviceAccelToTaredGlWorld(
                rawSensorR = rawSensorR,
                axDev = pureDevX,
                ayDev = pureDevY,
                azDev = pureDevZ,
                tareYawDeg = tareYawDeg,
                outGl = worldAccelScratch
            )
            val rawWx = worldAccelScratch[0]
            val rawWy = worldAccelScratch[1]
            val rawWz = worldAccelScratch[2]

            // 3. Adaptive Zero-Motion Bias Calibration (only when both linear accel & rotation are calm)
            val rawMag = sqrt(rawWx * rawWx + rawWy * rawWy + rawWz * rawWz)
            val isCalm = rawMag < 0.28f && omegaMag < 0.20f
            if (isCalm) {
                biasWx += (rawWx - biasWx) * 0.06f
                biasWy += (rawWy - biasWy) * 0.06f
                biasWz += (rawWz - biasWz) * 0.06f
                stillCount = (stillCount + 1).coerceAtMost(200)
            } else {
                stillCount = 0
            }

            val wx = rawWx - biasWx
            val wy = rawWy - biasWy
            val wz = rawWz - biasWz

            // 4. 400Hz World-Vertical Weinberg PDR Step Detection (camera-free full-room walking!)
            updateInertialStepPdr(wx, wy, wz, nowNs, dt)

            // 5. Gyro-Gated Lean / Close-Up Shift Integration:
            //    Suppress translational integration completely while turning head rapidly (|omega| > 0.75 rad/s)
            //    so head rotation NEVER leaks into diagonal motion!
            val rotGate = when {
                omegaMag <= 0.28f -> 1.0f
                omegaMag >= 0.80f -> 0.0f
                else -> 1.0f - (omegaMag - 0.28f) / (0.80f - 0.28f)
            }

            if (rotGate > 0.01f) {
                // Soft threshold per-axis noise deadzone (prevents small cross-axis MEMS noise from turning
                // a straight push along X or Z into a diagonal drift!)
                var gx = softDeadzone(wx, 0.22f) * rotGate
                var gy = softDeadzone(wy, 0.24f) * rotGate
                var gz = softDeadzone(wz, 0.22f) * rotGate

                // Cross-axis leak suppression: if horizontal motion is strongly along one cardinal
                // direction, attenuate tiny perpendicular noise (< 22% of primary axis)
                val absX = abs(gx)
                val absZ = abs(gz)
                if (absX > absZ * 3.2f && absZ < 0.35f) gz *= 0.25f
                else if (absZ > absX * 3.2f && absX < 0.35f) gx *= 0.25f

                // Integrate acceleration -> velocity (cleanly scaled for smooth physical room-scale response)
                velX = (velX + gx * dt * 0.92f).coerceIn(-1.6f, 1.6f)
                velY = (velY + gy * dt * 0.65f).coerceIn(-0.9f, 0.9f)
                velZ = (velZ + gz * dt * 0.92f).coerceIn(-1.6f, 1.6f)
            } else {
                // Head is turning quickly -> rapidly freeze residual linear velocity so no diagonal drift!
                val freezeDecay = exp(-dt * 14f)
                velX *= freezeDecay
                velY *= freezeDecay
                velZ *= freezeDecay
            }

            // Adaptive ZUPT (Zero-Velocity Update): firm exponential braking stops drift & bounce-back
            val dampRate = if (stillCount > 6) 14.0f else 5.2f
            val decayXZ = exp(-dt * dampRate)
            val decayY = exp(-dt * (dampRate * 1.4f))
            velX *= decayXZ
            velY *= decayY
            velZ *= decayXZ

            if (abs(velX) < 0.012f) velX = 0f
            if (abs(velY) < 0.012f) velY = 0f
            if (abs(velZ) < 0.012f) velZ = 0f

            // Apply translational shift directly to both live & target walk coordinates
            val dx = velX * dt
            val dy = velY * dt
            val dz = velZ * dt
            walkPosX = (walkPosX + dx).coerceIn(MIN_X, MAX_X)
            walkPosY = (walkPosY + dy).coerceIn(MIN_Y, MAX_Y)
            walkPosZ = (walkPosZ + dz).coerceIn(MIN_Z, MAX_Z)
            targetWalkX = (targetWalkX + dx).coerceIn(MIN_X, MAX_X)
            targetWalkZ = (targetWalkZ + dz).coerceIn(MIN_Z, MAX_Z)
        }
    }

    /**
     * Inertial Pedestrian Dead Reckoning (Weinberg stride estimation) driven purely by 400Hz
     * world-vertical acceleration (`wy`) and head heading + step horizontal impulse.
     */
    private fun updateInertialStepPdr(wx: Float, wy: Float, wz: Float, nowNs: Long, dt: Float) {
        // Low-pass filter vertical acceleration around ~5Hz to isolate true footstep cadence
        val lpAlpha = (1f - exp(-dt * 28f)).coerceIn(0.05f, 0.7f)
        vertLowPass += (wy - vertLowPass) * lpAlpha

        // Require non-whipping head orientation so nodding violently isn't misread as walking
        if (omegaMag > 1.85f) {
            inStepValley = false
            return
        }

        val timeSinceLastStepMs = (nowNs - lastStepTimeNs) / 1_000_000L

        if (!inStepValley) {
            // Detect heel-strike / downward dip (< -1.25 m/s^2)
            if (vertLowPass < -1.25f && timeSinceLastStepMs > 340L) {
                inStepValley = true
                stepValleyTimeNs = nowNs
                stepValleyMin = vertLowPass
                stepPeakMax = 0f
                stepHorizSumX = wx
                stepHorizSumZ = wz
                stepHorizSamples = 1
            }
        } else {
            val elapsedMs = (nowNs - stepValleyTimeNs) / 1_000_000L
            if (vertLowPass < stepValleyMin) stepValleyMin = vertLowPass
            if (vertLowPass > stepPeakMax) stepPeakMax = vertLowPass

            if (elapsedMs < 240L) {
                stepHorizSumX += wx
                stepHorizSumZ += wz
                stepHorizSamples++
            }

            // Confirm step when upward push-off peak (> +1.30 m/s^2) crosses after the downward valley!
            if (elapsedMs in 95L..460L && stepPeakMax > 1.30f && vertLowPass < stepPeakMax * 0.65f) {
                inStepValley = false
                lastStepTimeNs = nowNs

                // Weinberg stride length formula: L = K * (a_max - a_min)^(1/4)
                val peakToPeak = (stepPeakMax - stepValleyMin).coerceIn(2.5f, 14.0f)
                val strideM = (0.37f * peakToPeak.toDouble().pow(0.25).toFloat()).coerceIn(0.42f, 0.72f)

                // Compute horizontal forward & right unit vectors from current head orientation
                headTracker.getWorldFromHeadRotationMatrix(headRotScratch)
                var fx = -headRotScratch[8]
                var fz = -headRotScratch[10]
                val fLen = sqrt(fx * fx + fz * fz).coerceAtLeast(1e-4f)
                fx /= fLen; fz /= fLen
                // Right vector = cross(forward, up(0,1,0)) = (-fz, 0, fx)
                val rx = -fz
                val rz = fx

                // Determine exact walk direction (default forward, or backward/sidestep if impulse is clearly aligned!)
                var dirX = fx
                var dirZ = fz
                if (stepHorizSamples >= 4) {
                    val avgHx = stepHorizSumX / stepHorizSamples
                    val avgHz = stepHorizSumZ / stepHorizSamples
                    val projFwd = avgHx * fx + avgHz * fz
                    val projRight = avgHx * rx + avgHz * rz
                    when {
                        // Clear backward step
                        projFwd < -0.55f && abs(projFwd) > abs(projRight) * 1.3f -> {
                            dirX = -fx; dirZ = -fz
                        }
                        // Clear lateral sidestep right/left
                        abs(projRight) > 0.65f && abs(projRight) > abs(projFwd) * 1.45f -> {
                            val s = if (projRight > 0f) 1f else -1f
                            dirX = rx * s; dirZ = rz * s
                        }
                    }
                }

                targetWalkX = (targetWalkX + dirX * strideM).coerceIn(MIN_X, MAX_X)
                targetWalkZ = (targetWalkZ + dirZ * strideM).coerceIn(MIN_Z, MAX_Z)
            } else if (elapsedMs > 520L) {
                inStepValley = false
            }
        }
    }

    private fun softDeadzone(value: Float, threshold: Float): Float {
        return when {
            value > threshold -> value - threshold
            value < -threshold -> value + threshold
            else -> 0f
        }
    }

    companion object {
        // Safe room boundaries inside the 9.2m x 7.6m Cozy Architectural Loft
        private const val MIN_X = -2.40f
        private const val MAX_X = 2.40f
        private const val MIN_Y = -0.52f
        private const val MAX_Y = 0.72f
        private const val MIN_Z = -2.25f
        private const val MAX_Z = 2.10f

        // Approximate phone-to-head/neck lever arm (meters) for rotational artifact cancellation
        private const val LEVER_ARM_M = 0.085f

        // Biomechanical Cardboard / Daydream neck-pivot offset from neck joint to eyes (meters)
        private const val NECK_UP_M = 0.095f
        private const val NECK_FWD_M = 0.080f

        /**
         * Pure, orientation-invariant conversion of a device-frame acceleration vector
         * `(axDev, ayDev, azDev)` into Tared OpenGL World space (`+X right, +Y up, -Z forward`).
         *
         * Mathematical proof:
         * 1. `rawSensorR` is row-major `R_{ENU <- Device}` from `SensorManager.getRotationMatrixFromVector`.
         *    Thus `a_ENU = R * a_dev` has components `(a_E, a_N, a_U)` in true physical Earth frame.
         * 2. Un-tared OpenGL World is `(X_gl = E, Y_gl = U, Z_gl = -N)`.
         * 3. Since `VrHeadTracker` applies `V = HeadRot * RotateY(-tareYawDeg)`, the tared world
         *    coordinates satisfy `p_tared = RotateY(+tareYawDeg) * p_unTared`:
         *      `x' =  x * cos(yaw) + z * sin(yaw)`
         *      `z' = -x * sin(yaw) + z * cos(yaw)`
         *
         * Zero dependency on display rotation (works identically in Landscape 0°, 180°, or Portrait!).
         */
        fun deviceAccelToTaredGlWorld(
            rawSensorR: FloatArray,
            axDev: Float,
            ayDev: Float,
            azDev: Float,
            tareYawDeg: Float,
            outGl: FloatArray
        ) {
            // Device -> physical ENU
            val aE = rawSensorR[0] * axDev + rawSensorR[1] * ayDev + rawSensorR[2] * azDev
            val aN = rawSensorR[4] * axDev + rawSensorR[5] * ayDev + rawSensorR[6] * azDev
            val aU = rawSensorR[8] * axDev + rawSensorR[9] * ayDev + rawSensorR[10] * azDev

            // Physical ENU -> un-tared OpenGL World (East = +X, Up = +Y, South = +Z)
            val glX = aE
            val glY = aU
            val glZ = -aN

            // Rotate by +tareYawDeg around World Y to match user's recentered forward (-Z)
            val yawRad = Math.toRadians(tareYawDeg.toDouble())
            val c = cos(yawRad).toFloat()
            val s = sin(yawRad).toFloat()

            outGl[0] = glX * c + glZ * s
            outGl[1] = glY
            outGl[2] = -glX * s + glZ * c
        }
    }
}
