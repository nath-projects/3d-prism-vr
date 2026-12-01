package com.example

import android.view.Surface
import com.example.vr.VrHeadTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class VrHeadTrackerTest {

    private fun mulMatVec(m: FloatArray, vx: Float, vy: Float, vz: Float): FloatArray {
        return floatArrayOf(
            m[0] * vx + m[4] * vy + m[8] * vz,
            m[1] * vx + m[5] * vy + m[9] * vz,
            m[2] * vx + m[6] * vy + m[10] * vz
        )
    }

    private fun buildRowMajorSensorR(
        xDevEnu: FloatArray,
        yDevEnu: FloatArray,
        zDevEnu: FloatArray
    ): FloatArray {
        return floatArrayOf(
            xDevEnu[0], yDevEnu[0], zDevEnu[0], 0f, // Row 0 = East
            xDevEnu[1], yDevEnu[1], zDevEnu[1], 0f, // Row 1 = North
            xDevEnu[2], yDevEnu[2], zDevEnu[2], 0f, // Row 2 = Up
            0f, 0f, 0f, 1f
        )
    }

    @Test
    fun landscapeRotation90_levelFacingNorth_producesIdentityView() {
        // Standard Cardboard Landscape (ROTATION_90, earpiece on LEFT, buttons on TOP, facing North):
        // +X_dev (buttons) = Up (0,0,1); +Y_dev (earpiece) = West (-1,0,0); +Z_dev (screen) = South (0,-1,0)
        val rawR = buildRowMajorSensorR(
            xDevEnu = floatArrayOf(0f, 0f, 1f),
            yDevEnu = floatArrayOf(-1f, 0f, 0f),
            zDevEnu = floatArrayOf(0f, -1f, 0f)
        )
        val view = FloatArray(16)
        VrHeadTracker.computeGlViewFromSensor(rawR, Surface.ROTATION_90, view)

        // Forward world point (0, 0, -1) must stay directly ahead (0, 0, -1)
        val fwd = mulMatVec(view, 0f, 0f, -1f)
        assertEquals(0f, fwd[0], 1e-4f)
        assertEquals(0f, fwd[1], 1e-4f)
        assertEquals(-1f, fwd[2], 1e-4f)

        // World Up (0, 1, 0) must stay Up (0, 1, 0)
        val up = mulMatVec(view, 0f, 1f, 0f)
        assertEquals(0f, up[0], 1e-4f)
        assertEquals(1f, up[1], 1e-4f)
        assertEquals(0f, up[2], 1e-4f)
    }

    @Test
    fun landscapeRotation90_turnHeadRight_movesFrontObjectLeft() {
        // User turns head 90° RIGHT (now facing East):
        // +X_dev (buttons) = Up (0,0,1); +Y_dev (earpiece) = North (0,1,0); +Z_dev (screen) = West (-1,0,0)
        val rawR = buildRowMajorSensorR(
            xDevEnu = floatArrayOf(0f, 0f, 1f),
            yDevEnu = floatArrayOf(0f, 1f, 0f),
            zDevEnu = floatArrayOf(-1f, 0f, 0f)
        )
        val view = FloatArray(16)
        VrHeadTracker.computeGlViewFromSensor(rawR, Surface.ROTATION_90, view)

        // Object originally in front (0, 0, -1) must now appear on the LEFT (-1, 0, 0)
        val frontObj = mulMatVec(view, 0f, 0f, -1f)
        assertEquals(-1f, frontObj[0], 1e-4f)
        assertEquals(0f, frontObj[1], 1e-4f)
        assertEquals(0f, frontObj[2], 1e-4f)
    }

    @Test
    fun landscapeRotation90_pitchHeadUp_movesHorizonDown() {
        val a = Math.toRadians(30.0)
        val c = cos(a).toFloat()
        val s = sin(a).toFloat()
        // Tilt head 30° UP while facing North
        val rawR = buildRowMajorSensorR(
            xDevEnu = floatArrayOf(0f, -s, c),
            yDevEnu = floatArrayOf(-1f, 0f, 0f),
            zDevEnu = floatArrayOf(0f, -c, -s)
        )
        val view = FloatArray(16)
        VrHeadTracker.computeGlViewFromSensor(rawR, Surface.ROTATION_90, view)

        val horizon = mulMatVec(view, 0f, 0f, -1f)
        assertTrue("Looking UP must move horizon DOWN (negative Y), got ${horizon[1]}", horizon[1] < -0.45f)
        assertTrue("Horizon stays in front (negative Z), got ${horizon[2]}", horizon[2] < -0.8f)
    }

    @Test
    fun landscapeRotation270_levelFacingNorth_producesIdentityView() {
        // Reverse Landscape (ROTATION_270, earpiece on RIGHT, buttons on BOTTOM, facing North):
        // +X_dev (buttons) = Down (0,0,-1); +Y_dev (earpiece) = East (1,0,0); +Z_dev (screen) = South (0,-1,0)
        val rawR = buildRowMajorSensorR(
            xDevEnu = floatArrayOf(0f, 0f, -1f),
            yDevEnu = floatArrayOf(1f, 0f, 0f),
            zDevEnu = floatArrayOf(0f, -1f, 0f)
        )
        val view = FloatArray(16)
        VrHeadTracker.computeGlViewFromSensor(rawR, Surface.ROTATION_270, view)

        val fwd = mulMatVec(view, 0f, 0f, -1f)
        assertEquals(0f, fwd[0], 1e-4f)
        assertEquals(0f, fwd[1], 1e-4f)
        assertEquals(-1f, fwd[2], 1e-4f)

        val up = mulMatVec(view, 0f, 1f, 0f)
        assertEquals(0f, up[0], 1e-4f)
        assertEquals(1f, up[1], 1e-4f)
        assertEquals(0f, up[2], 1e-4f)
    }
}
