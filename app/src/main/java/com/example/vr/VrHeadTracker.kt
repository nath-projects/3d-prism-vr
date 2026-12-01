package com.example.vr

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.opengl.Matrix
import android.view.Display
import android.view.Surface
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Production-grade 400Hz 3DoF Quaternion/Matrix VR Head Tracker.
 *
 * Uses direct, zero-ambiguity ENU -> OpenGL View Matrix basis extraction from the raw device
 * rotation matrix (no SensorManager.remapCoordinateSystem pitfalls!), smoothed with 4D Quaternion
 * SLERP and recentered strictly around the gravity-aligned world Y-axis.
 */
class VrHeadTracker(context: Context) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager

    private val rotationSensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

    private val lock = Any()

    // Scratch matrices on sensor thread
    private val rawSensorR = FloatArray(16)
    private val glViewFromSensor = FloatArray(16)
    private val sensorQuat = FloatArray(4)

    // Latest target & smoothed quaternion representing View Rotation (GL World -> Head Camera)
    private val targetQuat = floatArrayOf(0f, 0f, 0f, 1f)
    private val smoothQuat = floatArrayOf(0f, 0f, 0f, 1f)
    private var hasFirstSample = false

    // Gravity-aligned horizontal recenter yaw (degrees)
    @Volatile
    private var tareYawDeg = 0f

    // Optional manual touch-drag offset (for Mono 3D preview without Cardboard)
    @Volatile
    private var manualYawDeg = 0f
    @Volatile
    private var manualPitchDeg = 0f

    @Volatile
    var isEnabled: Boolean = true
    @Volatile
    var sensitivity: Float = 1.0f

    // Explicit locked orientation fallback matching VrViewportScreen's requestedOrientation
    @Volatile
    var reverseLandscape: Boolean = false

    // Reusable matrices on GL thread (zero per-frame allocations at 120Hz)
    private val headRotMatrix = FloatArray(16)
    private val tempMatrix = FloatArray(16)
    private val combinedHead = FloatArray(16)
    private val dragMatrix = FloatArray(16)
    private val headViewNoEye = FloatArray(16)
    private val headPosMat = FloatArray(16)
    private val headViewWithPos = FloatArray(16)
    private val eyeMat = FloatArray(16)
    private val worldFromHeadMatrix = FloatArray(16)

    // 6DoF room-scale head position in OpenGL World meters (updated from VrPositionalTracker)
    @Volatile
    private var headPosX = 0f
    @Volatile
    private var headPosY = 0f
    @Volatile
    private var headPosZ = 0f

    fun setHeadPosition(x: Float, y: Float, z: Float) {
        headPosX = x
        headPosY = y
        headPosZ = z
    }

    fun getHeadPosition(outPos: FloatArray) {
        outPos[0] = headPosX
        outPos[1] = headPosY
        outPos[2] = headPosZ
    }

    fun getTareYawDeg(): Float = tareYawDeg

    fun start() {
        synchronized(lock) {
            hasFirstSample = false
            targetQuat[0] = 0f; targetQuat[1] = 0f; targetQuat[2] = 0f; targetQuat[3] = 1f
            smoothQuat[0] = 0f; smoothQuat[1] = 0f; smoothQuat[2] = 0f; smoothQuat[3] = 1f
            tareYawDeg = 0f
        }
        rotationSensor?.let { sensor ->
            sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_FASTEST)
        }
    }

    fun stop() {
        sensorManager.unregisterListener(this)
    }

    fun recenter() {
        synchronized(lock) {
            if (hasFirstSample) {
                quatToMatrix(targetQuat, tempMatrix)
                // Camera forward vector in OpenGL world space is -Row2 of View matrix
                val fwdX = -tempMatrix[2]
                val fwdZ = -tempMatrix[10]
                tareYawDeg = Math.toDegrees(atan2(fwdX.toDouble(), (-fwdZ).toDouble())).toFloat()
            }
            manualYawDeg = 0f
            manualPitchDeg = 0f
        }
    }

    fun addManualDrag(deltaYawRad: Float, deltaPitchRad: Float) {
        val dYaw = Math.toDegrees(deltaYawRad.toDouble()).toFloat()
        val dPitch = Math.toDegrees(deltaPitchRad.toDouble()).toFloat()
        manualYawDeg = (manualYawDeg + dYaw).coerceIn(-160f, 160f)
        manualPitchDeg = (manualPitchDeg + dPitch).coerceIn(-75f, 75f)
    }

    override fun onSensorChanged(event: SensorEvent) {
        SensorManager.getRotationMatrixFromVector(rawSensorR, event.values)

        val actualDisplayRot = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation
        val displayRot = when (actualDisplayRot) {
            Surface.ROTATION_90, Surface.ROTATION_270, Surface.ROTATION_0, Surface.ROTATION_180 -> actualDisplayRot
            else -> if (reverseLandscape) Surface.ROTATION_270 else Surface.ROTATION_90
        }

        computeGlViewFromSensor(rawSensorR, displayRot, glViewFromSensor)
        matrixToQuat(glViewFromSensor, sensorQuat)

        synchronized(lock) {
            if (!hasFirstSample) {
                System.arraycopy(sensorQuat, 0, targetQuat, 0, 4)
                System.arraycopy(sensorQuat, 0, smoothQuat, 0, 4)
                val fwdX = -glViewFromSensor[2]
                val fwdZ = -glViewFromSensor[10]
                tareYawDeg = Math.toDegrees(atan2(fwdX.toDouble(), (-fwdZ).toDouble())).toFloat()
                hasFirstSample = true
            } else {
                System.arraycopy(sensorQuat, 0, targetQuat, 0, 4)
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    /**
     * Fills [outViewMatrix] with the exact stereo eye View Matrix (GL World -> Eye Camera).
     * Also updates internal [worldFromHeadMatrix] for 1:1 hand-tracking 3D projection.
     */
    fun getHeadViewMatrix(outViewMatrix: FloatArray, eyeOffsetMeters: Float) {
        val localTareYaw: Float
        synchronized(lock) {
            if (isEnabled && hasFirstSample) {
                slerpQuat(smoothQuat, targetQuat, 0.62f, smoothQuat)
                quatToMatrix(smoothQuat, headRotMatrix)
            } else {
                Matrix.setIdentityM(headRotMatrix, 0)
            }
            localTareYaw = tareYawDeg
        }

        // Compose: V = Translate(-eyeX) * ManualPitch * ManualYaw * HeadRot * RotateY(-tareYaw)
        Matrix.setIdentityM(tempMatrix, 0)
        Matrix.rotateM(tempMatrix, 0, -localTareYaw, 0f, 1f, 0f)
        Matrix.multiplyMM(combinedHead, 0, headRotMatrix, 0, tempMatrix, 0)

        // Apply optional touch drag in Mono preview mode
        Matrix.setIdentityM(dragMatrix, 0)
        if (manualPitchDeg != 0f) {
            Matrix.rotateM(dragMatrix, 0, -manualPitchDeg, 1f, 0f, 0f)
        }
        if (manualYawDeg != 0f) {
            Matrix.rotateM(dragMatrix, 0, -manualYawDeg, 0f, 1f, 0f)
        }

        Matrix.multiplyMM(headViewNoEye, 0, dragMatrix, 0, combinedHead, 0)

        // Store transpose (= inverse for pure rotation) as World-from-Head rotation matrix!
        Matrix.transposeM(worldFromHeadMatrix, 0, headViewNoEye, 0)

        // Apply 6DoF room-scale camera translation: V = Translate(-eyeX) * R_view * Translate(-headPos)
        val px = headPosX
        val py = headPosY
        val pz = headPosZ
        if (px != 0f || py != 0f || pz != 0f) {
            Matrix.setIdentityM(headPosMat, 0)
            Matrix.translateM(headPosMat, 0, -px, -py, -pz)
            Matrix.multiplyMM(headViewWithPos, 0, headViewNoEye, 0, headPosMat, 0)
        } else {
            System.arraycopy(headViewNoEye, 0, headViewWithPos, 0, 16)
        }

        // Apply IPD stereo horizontal offset in camera space
        Matrix.setIdentityM(eyeMat, 0)
        Matrix.translateM(eyeMat, 0, -eyeOffsetMeters, 0f, 0f)
        Matrix.multiplyMM(outViewMatrix, 0, eyeMat, 0, headViewWithPos, 0)
    }

    /**
     * Transforms a 3D point [camX, camY, camZ] in Head/Camera space (e.g., detected hand in front of camera)
     * into OpenGL World coordinates (including 6DoF room position) so virtual hands stay locked to your body!
     */
    fun headLocalPointToWorld(camX: Float, camY: Float, camZ: Float, outWorld: FloatArray) {
        val m = worldFromHeadMatrix
        outWorld[0] = m[0] * camX + m[4] * camY + m[8] * camZ + headPosX
        outWorld[1] = m[1] * camX + m[5] * camY + m[9] * camZ + headPosY
        outWorld[2] = m[2] * camX + m[6] * camY + m[10] * camZ + headPosZ
    }

    /**
     * Transforms a pure 3D direction vector (without translation) from Head/Camera space into OpenGL World space.
     */
    fun headLocalDirToWorld(dirX: Float, dirY: Float, dirZ: Float, outWorld: FloatArray) {
        val m = worldFromHeadMatrix
        outWorld[0] = m[0] * dirX + m[4] * dirY + m[8] * dirZ
        outWorld[1] = m[1] * dirX + m[5] * dirY + m[9] * dirZ
        outWorld[2] = m[2] * dirX + m[6] * dirY + m[10] * dirZ
    }

    fun getWorldFromHeadRotationMatrix(outMatrix: FloatArray) {
        System.arraycopy(worldFromHeadMatrix, 0, outMatrix, 0, 16)
    }

    fun getWorldFromHeadMatrix(outMatrix: FloatArray) {
        System.arraycopy(worldFromHeadMatrix, 0, outMatrix, 0, 16)
    }

    fun getCurrentAngles(): Triple<Float, Float, Float> {
        val m = worldFromHeadMatrix
        val fx = -m[8]
        val fy = -m[9]
        val fz = -m[10]
        val yaw = atan2(fx, -fz)
        val pitch = kotlin.math.asin(fy.coerceIn(-1f, 1f))
        val roll = atan2(m[1], m[5])
        return Triple(yaw, pitch, roll)
    }

    private fun matrixToQuat(m: FloatArray, q: FloatArray) {
        val m00 = m[0]; val m01 = m[4]; val m02 = m[8]
        val m10 = m[1]; val m11 = m[5]; val m12 = m[9]
        val m20 = m[2]; val m21 = m[6]; val m22 = m[10]
        val trace = m00 + m11 + m22

        val x: Float; val y: Float; val z: Float; val w: Float
        if (trace > 0f) {
            val s = sqrt(trace + 1.0f) * 2f
            w = 0.25f * s
            x = (m21 - m12) / s
            y = (m02 - m20) / s
            z = (m10 - m01) / s
        } else if (m00 > m11 && m00 > m22) {
            val s = sqrt(1.0f + m00 - m11 - m22) * 2f
            w = (m21 - m12) / s
            x = 0.25f * s
            y = (m01 + m10) / s
            z = (m02 + m20) / s
        } else if (m11 > m22) {
            val s = sqrt(1.0f + m11 - m00 - m22) * 2f
            w = (m02 - m20) / s
            x = (m01 + m10) / s
            y = 0.25f * s
            z = (m12 + m21) / s
        } else {
            val s = sqrt(1.0f + m22 - m00 - m11) * 2f
            w = (m10 - m01) / s
            x = (m02 + m20) / s
            y = (m12 + m21) / s
            z = 0.25f * s
        }
        val len = sqrt(x * x + y * y + z * z + w * w).coerceAtLeast(1e-6f)
        q[0] = x / len; q[1] = y / len; q[2] = z / len; q[3] = w / len
    }

    private fun quatToMatrix(q: FloatArray, m: FloatArray) {
        val x = q[0]; val y = q[1]; val z = q[2]; val w = q[3]
        val xx = x * x; val yy = y * y; val zz = z * z
        val xy = x * y; val xz = x * z; val yz = y * z
        val wx = w * x; val wy = w * y; val wz = w * z

        m[0] = 1f - 2f * (yy + zz)
        m[1] = 2f * (xy + wz)
        m[2] = 2f * (xz - wy)
        m[3] = 0f

        m[4] = 2f * (xy - wz)
        m[5] = 1f - 2f * (xx + zz)
        m[6] = 2f * (yz + wx)
        m[7] = 0f

        m[8] = 2f * (xz + wy)
        m[9] = 2f * (yz - wx)
        m[10] = 1f - 2f * (xx + yy)
        m[11] = 0f

        m[12] = 0f; m[13] = 0f; m[14] = 0f; m[15] = 1f
    }

    private fun slerpQuat(a: FloatArray, b: FloatArray, t: Float, out: FloatArray) {
        var bx = b[0]; var by = b[1]; var bz = b[2]; var bw = b[3]
        var dot = a[0] * bx + a[1] * by + a[2] * bz + a[3] * bw
        if (dot < 0f) {
            dot = -dot
            bx = -bx; by = -by; bz = -bz; bw = -bw
        }
        val k0: Float
        val k1: Float
        if (dot > 0.9995f) {
            k0 = 1f - t
            k1 = t
        } else {
            val omega = acos(dot.coerceIn(-1f, 1f))
            val sinOmega = sin(omega)
            k0 = sin((1f - t) * omega) / sinOmega
            k1 = sin(t * omega) / sinOmega
        }
        val rx = a[0] * k0 + bx * k1
        val ry = a[1] * k0 + by * k1
        val rz = a[2] * k0 + bz * k1
        val rw = a[3] * k0 + bw * k1
        val inv = 1f / sqrt(rx * rx + ry * ry + rz * rz + rw * rw).coerceAtLeast(1e-6f)
        out[0] = rx * inv; out[1] = ry * inv; out[2] = rz * inv; out[3] = rw * inv
    }

    companion object {
        /**
         * Directly converts SensorManager row-major 4x4 matrix R_{ENU <- Device} into
         * OpenGL column-major View Matrix V_{ScreenCamera <- GLWorld}.
         *
         * Device physical axes (portrait):
         *  - +X_dev (Col 0): Right edge of portrait phone (power/volume buttons on S23 Ultra)
         *  - +Y_dev (Col 1): Top edge of portrait phone (earpiece / selfie camera)
         *  - +Z_dev (Col 2): Out of screen toward user's face (-Z_dev looks through rear camera!)
         *
         * Screen physical axes per Android Display rotation:
         *  - ROTATION_0   (Portrait):          X_scr = +X_dev, Y_scr = +Y_dev, Z_scr = +Z_dev
         *  - ROTATION_90  (Standard Landscape, earpiece LEFT, buttons TOP):
         *                                      X_scr = -Y_dev, Y_scr = +X_dev, Z_scr = +Z_dev
         *  - ROTATION_270 (Reverse Landscape, earpiece RIGHT, buttons BOTTOM):
         *                                      X_scr = +Y_dev, Y_scr = -X_dev, Z_scr = +Z_dev
         *  - ROTATION_180 (Upside-down):       X_scr = -X_dev, Y_scr = -Y_dev, Z_scr = +Z_dev
         *
         * OpenGL World axes: X_gl = East, Y_gl = Up (+Z_enu), Z_gl = South (-Y_enu), so -Z_gl = North.
         * Since V_{Screen <- GLWorld} has rows = [X_scr, Y_scr, Z_scr] expressed in GLWorld:
         *   Row r = (vec_enu.E, vec_enu.U, -vec_enu.N)
         * Stored in OpenGL column-major order:
         *   outView[0, 4, 8]  = Row 0 = X_scr in GLWorld
         *   outView[1, 5, 9]  = Row 1 = Y_scr in GLWorld
         *   outView[2, 6, 10] = Row 2 = Z_scr in GLWorld
         */
        fun computeGlViewFromSensor(rawSensorR: FloatArray, displayRotation: Int, outView: FloatArray) {
            // Extract device basis vectors in ENU (East = row 0, North = row 1, Up = row 2)
            val dxE = rawSensorR[0]; val dxN = rawSensorR[4]; val dxU = rawSensorR[8]
            val dyE = rawSensorR[1]; val dyN = rawSensorR[5]; val dyU = rawSensorR[9]
            val dzE = rawSensorR[2]; val dzN = rawSensorR[6]; val dzU = rawSensorR[10]

            val sxE: Float; val sxN: Float; val sxU: Float
            val syE: Float; val syN: Float; val syU: Float

            when (displayRotation) {
                Surface.ROTATION_90 -> {
                    // Phone rotated 90° CCW: earpiece (+Y_dev) on LEFT (-X_scr), right edge (+X_dev) on TOP (+Y_scr)
                    sxE = -dyE; sxN = -dyN; sxU = -dyU
                    syE = dxE;  syN = dxN;  syU = dxU
                }
                Surface.ROTATION_270 -> {
                    // Phone rotated 90° CW: earpiece (+Y_dev) on RIGHT (+X_scr), right edge (+X_dev) on BOTTOM (-Y_scr)
                    sxE = dyE;  sxN = dyN;  sxU = dyU
                    syE = -dxE; syN = -dxN; syU = -dxU
                }
                Surface.ROTATION_180 -> {
                    sxE = -dxE; sxN = -dxN; sxU = -dxU
                    syE = -dyE; syN = -dyN; syU = -dyU
                }
                else -> {
                    sxE = dxE; sxN = dxN; sxU = dxU
                    syE = dyE; syN = dyN; syU = dyU
                }
            }

            // Column 0 (East -> X_gl)
            outView[0] = sxE
            outView[1] = syE
            outView[2] = dzE
            outView[3] = 0f

            // Column 1 (Up -> Y_gl)
            outView[4] = sxU
            outView[5] = syU
            outView[6] = dzU
            outView[7] = 0f

            // Column 2 (South = -North -> Z_gl)
            outView[8] = -sxN
            outView[9] = -syN
            outView[10] = -dzN
            outView[11] = 0f

            // Column 3 (Translation = 0)
            outView[12] = 0f
            outView[13] = 0f
            outView[14] = 0f
            outView[15] = 1f
        }
    }
}
