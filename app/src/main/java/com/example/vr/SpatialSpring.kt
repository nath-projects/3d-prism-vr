package com.example.vr

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Critically / lightly under-damped 2nd-order harmonic spring (Hooke's Law + velocity damping).
 * Runs smoothly at 60–240 Hz using sub-stepped semi-implicit Euler integration so screens and
 * floating spatial widgets unfold, glide, bounce slightly, and settle with natural physical inertia.
 */
class SpringScalar(
    initialValue: Float = 0f,
    initialVelocity: Float = 0f
) {
    var value: Float = initialValue
    var velocity: Float = initialVelocity

    fun snapTo(target: Float) {
        value = target
        velocity = 0f
    }

    /**
     * Advances spring toward [target].
     * @param stiffness Spring constant k (e.g. 160f = lush unfold, 260f = snappy hand drag)
     * @param dampingRatio zeta (1.0f = critically damped no overshoot, 0.78f = crisp organic unfold bounce)
     */
    fun step(
        target: Float,
        dtSec: Float,
        stiffness: Float = 210f,
        dampingRatio: Float = 0.84f
    ): Float {
        val dt = dtSec.coerceIn(0.001f, 0.033f)
        val c = 2f * dampingRatio * sqrt(stiffness)
        // Two sub-steps guarantee unconditional numerical stability even on frame-time spikes
        val halfDt = dt * 0.5f
        for (i in 0 until 2) {
            val disp = value - target
            val accel = -stiffness * disp - c * velocity
            velocity += accel * halfDt
            value += velocity * halfDt
        }
        if (abs(value - target) < 0.0004f && abs(velocity) < 0.0015f) {
            value = target
            velocity = 0f
        }
        return value
    }

    companion object {
        /**
         * Computes natural physical banking tilt (in degrees) from linear or angular motion velocity,
         * giving floating VR screens and glass widgets fluid VisionOS-like air-resistance tilt.
         */
        fun computeVelocityBankDeg(
            velocityUnitsPerSec: Float,
            gain: Float,
            maxTiltDeg: Float = 14f
        ): Float {
            return (velocityUnitsPerSec * gain).coerceIn(-maxTiltDeg, maxTiltDeg)
        }

        /**
         * Computes staggered per-item origami unfold progress [0..1] from an overall fold timer.
         * Allows center screen -> side screens -> top/bottom widgets to fan out in a rhythmic wave!
         */
        fun computeStaggeredWave(
            elapsedSinceToggleSec: Float,
            staggerIndex: Int,
            staggerDelaySec: Float = 0.065f,
            durationSec: Float = 0.32f,
            unfolding: Boolean
        ): Float {
            val delay = staggerIndex * staggerDelaySec
            val raw = ((elapsedSinceToggleSec - delay) / durationSec.coerceAtLeast(0.05f)).coerceIn(0f, 1f)
            // Smooth cubic ease-out
            val eased = 1f - (1f - raw) * (1f - raw) * (1f - raw)
            return if (unfolding) eased else (1f - eased)
        }
    }
}
