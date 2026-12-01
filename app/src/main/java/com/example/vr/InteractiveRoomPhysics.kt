package com.example.vr

import com.example.data.HandControlMode
import com.example.data.VrSettings
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

enum class InteractivePropType(val labelFr: String) {
    BOUNCY_BALL("Balle Prisme"),
    PRISM_CUBE("Cube Prisme"),
    GLOW_ORB("Orbe Lumineux"),
    MUG("Mug Café"),
    DESK_CLOCK("Horloge"),
    GREEN_BOOK("Livre Vert"),
    MINI_PLANT("Mini Plante"),
    HEADPHONES("Casque Audio")
}

data class ObjectRayHit(
    val propIndex: Int = -1,
    val handIsRight: Boolean = true,
    val worldHitX: Float = 0f,
    val worldHitY: Float = 0f,
    val worldHitZ: Float = -1f,
    val isGrabbed: Boolean = false,
    val isDirectGrab: Boolean = false
)

/**
 * Dynamic rigid-body state for a single interactive, grabbable, throwable 3D room prop.
 */
class InteractivePropBody(
    val type: InteractivePropType,
    val homeX: Float,
    val homeY: Float,
    val homeZ: Float,
    val radius: Float,
    val halfHeight: Float,
    val mass: Float,
    val restitution: Float,
    val floorFriction: Float = 0.84f
) {
    var x: Float = homeX
    var y: Float = homeY
    var z: Float = homeZ

    var vx: Float = 0f
    var vy: Float = 0f
    var vz: Float = 0f

    // Unit orientation quaternion (w, x, y, z)
    var qw: Float = 1f
    var qx: Float = 0f
    var qy: Float = 0f
    var qz: Float = 0f

    // Angular velocity (rad/s)
    var wx: Float = 0f
    var wy: Float = 0f
    var wz: Float = 0f

    // Interaction state: -1 = free, 0 = left hand, 1 = right hand
    var grabbedByHand: Int = -1
    var isDirectGrab: Boolean = false
    var telekinesisDist: Float = 1.0f
    var grabStartHandDepth: Float = 0.45f
    var grabStartTeleDist: Float = 1.0f
    var lastGrabHoldNs: Long = 0L

    // Smooth visual highlight (0..1)
    var hoverAmount: Float = 0f
    var grabAmount: Float = 0f

    // Rolling velocity ring buffer (last ~70ms) for crisp, jitter-free throw launches!
    private val velBufSize = 6
    private val vBufX = FloatArray(velBufSize)
    private val vBufY = FloatArray(velBufSize)
    private val vBufZ = FloatArray(velBufSize)
    private var vBufHead = 0
    private var vBufCount = 0

    // Previous held position for instantaneous velocity estimation
    var prevHeldX: Float = homeX
    var prevHeldY: Float = homeY
    var prevHeldZ: Float = homeZ
    var prevHandRollDeg: Float = 0f
    var prevHandPitchDeg: Float = 0f

    fun resetToHome() {
        x = homeX; y = homeY; z = homeZ
        vx = 0f; vy = 0f; vz = 0f
        qw = 1f; qx = 0f; qy = 0f; qz = 0f
        wx = 0f; wy = 0f; wz = 0f
        grabbedByHand = -1
        isDirectGrab = false
        hoverAmount = 0f
        grabAmount = 0f
        clearVelocityHistory()
    }

    fun clearVelocityHistory() {
        vBufHead = 0
        vBufCount = 0
        prevHeldX = x
        prevHeldY = y
        prevHeldZ = z
    }

    fun recordHeldSample(newX: Float, newY: Float, newZ: Float, dt: Float) {
        if (dt > 1e-4f) {
            val instVx = ((newX - prevHeldX) / dt).coerceIn(-12f, 12f)
            val instVy = ((newY - prevHeldY) / dt).coerceIn(-12f, 12f)
            val instVz = ((newZ - prevHeldZ) / dt).coerceIn(-12f, 12f)
            vBufX[vBufHead] = instVx
            vBufY[vBufHead] = instVy
            vBufZ[vBufHead] = instVz
            vBufHead = (vBufHead + 1) % velBufSize
            if (vBufCount < velBufSize) vBufCount++
        }
        prevHeldX = newX
        prevHeldY = newY
        prevHeldZ = newZ
    }

    /**
     * Computes exponentially weighted release velocity from the last ~60-75 ms of hand motion,
     * applying a crisp VR throw boost so objects arc cleanly across the room!
     */
    fun applyThrowReleaseVelocity(throwBoost: Float = 1.48f) {
        if (vBufCount == 0) {
            vx = 0f; vy = 0f; vz = 0f
            return
        }
        var sumX = 0f
        var sumY = 0f
        var sumZ = 0f
        var wSum = 0f
        for (i in 0 until vBufCount) {
            // Most recent sample gets highest weight while still averaging out camera micro-jitter
            val idx = (vBufHead - 1 - i + velBufSize) % velBufSize
            val weight = 1f / (1f + i * 0.45f)
            sumX += vBufX[idx] * weight
            sumY += vBufY[idx] * weight
            sumZ += vBufZ[idx] * weight
            wSum += weight
        }
        val avgVx = sumX / wSum
        val avgVy = sumY / wSum
        val avgVz = sumZ / wSum
        val speed = sqrt(avgVx * avgVx + avgVy * avgVy + avgVz * avgVz)

        if (speed < 0.14f) {
            // Gentle drop onto desk/floor rather than accidental launch
            vx = avgVx * 0.5f
            vy = avgVy * 0.5f
            vz = avgVz * 0.5f
        } else {
            // Crisp athletic throw with slight natural upward loft if moving fast
            val loftBonus = (speed * 0.08f).coerceAtMost(0.55f)
            vx = (avgVx * throwBoost).coerceIn(-14f, 14f)
            vy = (avgVy * throwBoost + loftBonus).coerceIn(-12f, 12f)
            vz = (avgVz * throwBoost).coerceIn(-14f, 14f)

            // Add realistic tumbling spin proportional to throw velocity
            wx = (wx * 0.4f - vz * 2.2f).coerceIn(-16f, 16f)
            wy = (wy * 0.4f + vx * 1.4f).coerceIn(-16f, 16f)
            wz = (wz * 0.4f + vx * 1.8f).coerceIn(-16f, 16f)
        }
        clearVelocityHistory()
    }

    fun integrateQuaternion(dt: Float) {
        val omegaLen = sqrt(wx * wx + wy * wy + wz * wz)
        if (omegaLen < 1e-4f) return
        val halfAngle = 0.5f * omegaLen * dt
        val s = sin(halfAngle) / omegaLen
        val dw = cos(halfAngle)
        val dx = wx * s
        val dy = wy * s
        val dz = wz * s

        // q_new = dq * q
        val nw = dw * qw - dx * qx - dy * qy - dz * qz
        val nx = dw * qx + dx * qw + dy * qz - dz * qy
        val ny = dw * qy - dx * qz + dy * qw + dz * qx
        val nz = dw * qz + dx * qy - dy * qx + dz * qw

        val norm = sqrt(nw * nw + nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-6f)
        qw = nw / norm; qx = nx / norm; qy = ny / norm; qz = nz / norm
    }

    /**
     * Writes column-major OpenGL 4x4 Model Matrix = Translation(x,y,z) * Rotation(q).
     * Pure Kotlin math (zero Android Matrix dependency for full JVM unit-test compatibility).
     */
    fun buildModelMatrix(out: FloatArray) {
        val xx = qx * qx; val yy = qy * qy; val zz = qz * qz
        val xy = qx * qy; val xz = qx * qz; val yz = qy * qz
        val wxq = qw * qx; val wyq = qw * qy; val wzq = qw * qz

        // Column 0
        out[0] = 1f - 2f * (yy + zz)
        out[1] = 2f * (xy + wzq)
        out[2] = 2f * (xz - wyq)
        out[3] = 0f

        // Column 1
        out[4] = 2f * (xy - wzq)
        out[5] = 1f - 2f * (xx + zz)
        out[6] = 2f * (yz + wxq)
        out[7] = 0f

        // Column 2
        out[8] = 2f * (xz + wyq)
        out[9] = 2f * (yz - wxq)
        out[10] = 1f - 2f * (xx + yy)
        out[11] = 0f

        // Column 3 (translation)
        out[12] = x
        out[13] = y
        out[14] = z
        out[15] = 1f
    }
}

/**
 * 120Hz Interactive Room Physics & Dual-Hand Grab/Throw Engine for PrismVR.
 *
 * Lets the user reach out or point at any of the 8 tactile 3D room props (Prism Bouncy Ball,
 * Prism Cube, Warm Glow Orb, Coffee Mug, Digital Clock, Hardcover Book, Mini Plant, Studio Headphones),
 * grab them with pinch / fist / Joy-Con trigger, move them freely in 3D (including forward/back depth),
 * and throw them across the cozy architectural loft with realistic gravity, desk/floor/wall/credenza
 * bounce physics, spin, and object-to-object collisions!
 */
class InteractiveRoomPhysics {

    companion object {
        const val GRAVITY = -9.81f
        const val FLOOR_Y = -1.35f
        const val CEIL_Y = 2.20f
        const val WALL_HALF_X = 4.48f
        const val FRONT_WALL_Z = -4.22f
        const val BACK_WALL_Z = 3.16f

        // Exact Executive Walnut Desk collision volume matching VrEnvironmentGeometry.kt
        const val DESK_MIN_X = -1.42f
        const val DESK_MAX_X = 1.42f
        const val DESK_MIN_Z = -1.71f
        const val DESK_MAX_Z = -0.73f
        const val DESK_TOP_Y = -0.652f
        const val DESK_BOTTOM_Y = -0.730f

        // Front credenza collision shelf under the panoramic window
        const val CREDENZA_MAX_Z = -3.65f
        const val CREDENZA_TOP_Y = -0.85f
    }

    val props: List<InteractivePropBody> = listOf(
        // 3 tactile front-edge VR toys right in comfortable arm's reach!
        InteractivePropBody(
            type = InteractivePropType.BOUNCY_BALL,
            homeX = 0.45f, homeY = DESK_TOP_Y + 0.064f, homeZ = -0.86f,
            radius = 0.064f, halfHeight = 0.064f, mass = 0.35f, restitution = 0.86f, floorFriction = 0.94f
        ),
        InteractivePropBody(
            type = InteractivePropType.PRISM_CUBE,
            homeX = -0.44f, homeY = DESK_TOP_Y + 0.056f, homeZ = -0.88f,
            radius = 0.066f, halfHeight = 0.054f, mass = 0.55f, restitution = 0.60f, floorFriction = 0.84f
        ),
        InteractivePropBody(
            type = InteractivePropType.GLOW_ORB,
            homeX = 0.08f, homeY = DESK_TOP_Y + 0.068f, homeZ = -0.84f,
            radius = 0.068f, halfHeight = 0.068f, mass = 0.50f, restitution = 0.64f, floorFriction = 0.88f
        ),
        // 5 iconic cozy desk objects promoted from static geometry to full throwable physics!
        InteractivePropBody(
            type = InteractivePropType.MUG,
            homeX = 0.62f, homeY = DESK_TOP_Y + 0.060f, homeZ = -1.10f,
            radius = 0.065f, halfHeight = 0.053f, mass = 0.45f, restitution = 0.36f, floorFriction = 0.78f
        ),
        InteractivePropBody(
            type = InteractivePropType.DESK_CLOCK,
            homeX = -0.46f, homeY = DESK_TOP_Y + 0.044f, homeZ = -1.42f,
            radius = 0.076f, halfHeight = 0.043f, mass = 0.60f, restitution = 0.34f, floorFriction = 0.78f
        ),
        InteractivePropBody(
            type = InteractivePropType.GREEN_BOOK,
            homeX = -0.67f, homeY = DESK_TOP_Y + 0.032f, homeZ = -1.11f,
            radius = 0.088f, halfHeight = 0.016f, mass = 0.75f, restitution = 0.25f, floorFriction = 0.74f
        ),
        InteractivePropBody(
            type = InteractivePropType.MINI_PLANT,
            homeX = 0.92f, homeY = DESK_TOP_Y + 0.072f, homeZ = -1.30f,
            radius = 0.078f, halfHeight = 0.070f, mass = 0.80f, restitution = 0.30f, floorFriction = 0.76f
        ),
        InteractivePropBody(
            type = InteractivePropType.HEADPHONES,
            homeX = -0.96f, homeY = DESK_TOP_Y + 0.210f, homeZ = -1.14f,
            radius = 0.095f, halfHeight = 0.085f, mass = 0.42f, restitution = 0.42f, floorFriction = 0.80f
        )
    )

    @Volatile
    var latestHit: ObjectRayHit = ObjectRayHit()
        private set

    @Volatile
    var activeHudLabel: String = ""
        private set

    private var hoveredPropLeft = -1
    private var hoveredPropRight = -1

    // Reusable scratch vectors (zero per-frame heap churn at 120Hz)
    private val headOrigin = FloatArray(3)
    private val handWorldPos = FloatArray(3)
    private val handRayDir = FloatArray(3)

    fun resetAllObjects() {
        for (p in props) p.resetToHome()
        hoveredPropLeft = -1
        hoveredPropRight = -1
        latestHit = ObjectRayHit()
        activeHudLabel = ""
    }

    fun isHandBusyWithObject(isRight: Boolean): Boolean {
        val handId = if (isRight) 1 else 0
        for (p in props) {
            if (p.grabbedByHand == handId) return true
        }
        return if (isRight) hoveredPropRight >= 0 else hoveredPropLeft >= 0
    }

    /**
     * Full 120Hz frame update: processes Left & Right hand grab/move/throw + steps rigid-body physics.
     */
    fun update(
        dtSec: Float,
        nowNs: Long,
        settings: VrSettings,
        handFrame: HandTrackingFrame,
        headTracker: VrHeadTracker,
        joyConManager: JoyConControllerManager? = null
    ) {
        val dt = dtSec.coerceIn(0.001f, 0.045f)
        val interactionActive = settings.handTrackingEnabled ||
            settings.joyConHybridEnabled ||
            settings.handControlMode == HandControlMode.JOYCON_ARM_TRACKING

        hoveredPropLeft = -1
        hoveredPropRight = -1
        var bestHit = ObjectRayHit()
        var hudText = ""

        if (interactionActive) {
            headTracker.getHeadPosition(headOrigin)

            // Process Right hand (id = 1) then Left hand (id = 0)
            val rightStickY = joyConManager?.getStickY(isRight = true) ?: 0f
            val leftStickY = joyConManager?.getStickY(isRight = false) ?: 0f

            val rightHit = updateSingleHand(
                hand = handFrame.rightHand,
                handId = 1,
                dt = dt,
                nowNs = nowNs,
                headTracker = headTracker,
                stickY = rightStickY
            )
            val leftHit = updateSingleHand(
                hand = handFrame.leftHand,
                handId = 0,
                dt = dt,
                nowNs = nowNs,
                headTracker = headTracker,
                stickY = leftStickY
            )

            bestHit = when {
                rightHit.isGrabbed -> rightHit
                leftHit.isGrabbed -> leftHit
                rightHit.propIndex >= 0 -> rightHit
                leftHit.propIndex >= 0 -> leftHit
                else -> ObjectRayHit()
            }

            if (bestHit.propIndex >= 0) {
                val propName = props[bestHit.propIndex].type.labelFr
                hudText = if (bestHit.isGrabbed) {
                    "Objet : $propName • Relâcher pour lancer"
                } else {
                    "Objet : $propName • Pincer pour saisir"
                }
            }
        } else {
            // Release any held props cleanly if tracking disabled
            for (p in props) {
                if (p.grabbedByHand >= 0) {
                    p.grabbedByHand = -1
                    p.applyThrowReleaseVelocity(throwBoost = 1.0f)
                }
            }
        }

        latestHit = bestHit
        activeHudLabel = hudText

        // Step 120Hz rigid-body physics simulation (sub-stepped twice for ultra-crisp bounces)
        val subDt = dt * 0.5f
        stepPhysics(subDt)
        stepPhysics(subDt)

        // Smooth hover/grab highlight animations
        for (i in props.indices) {
            val p = props[i]
            val targetGrab = if (p.grabbedByHand >= 0) 1f else 0f
            val targetHover = if (p.grabbedByHand < 0 && (hoveredPropLeft == i || hoveredPropRight == i)) 1f else 0f
            p.grabAmount += (targetGrab - p.grabAmount) * 0.28f
            p.hoverAmount += (targetHover - p.hoverAmount) * 0.24f
        }
    }

    private fun updateSingleHand(
        hand: TrackedHandPose,
        handId: Int,
        dt: Float,
        nowNs: Long,
        headTracker: VrHeadTracker,
        stickY: Float
    ): ObjectRayHit {
        val isRight = (handId == 1)
        val heldIdx = props.indexOfFirst { it.grabbedByHand == handId }

        if (!hand.isDetected) {
            if (heldIdx >= 0) {
                // Lost hand briefly: wait 150ms grace before releasing
                val p = props[heldIdx]
                if (nowNs - p.lastGrabHoldNs > 150_000_000L) {
                    p.grabbedByHand = -1
                    p.applyThrowReleaseVelocity()
                }
            }
            return ObjectRayHit()
        }

        // Pinch midpoint in Head-Local space -> OpenGL World space
        val pinchLocalX = (hand.thumbX + hand.indexX) * 0.5f
        val pinchLocalY = (hand.thumbY + hand.indexY) * 0.5f
        val pinchLocalZ = (hand.thumbZ + hand.indexZ) * 0.5f
        headTracker.headLocalPointToWorld(pinchLocalX, pinchLocalY, pinchLocalZ, handWorldPos)

        // Hand ray origin & direction in OpenGL World space (ZERO head-to-hand parallax!)
        val rayOriginWorld = FloatArray(3)
        headTracker.headLocalPointToWorld(hand.rayOriginX, hand.rayOriginY, hand.rayOriginZ, rayOriginWorld)
        headTracker.headLocalDirToWorld(hand.rayDirX, hand.rayDirY, hand.rayDirZ, handRayDir)
        val rLen = sqrt(handRayDir[0] * handRayDir[0] + handRayDir[1] * handRayDir[1] + handRayDir[2] * handRayDir[2])
            .coerceAtLeast(1e-5f)
        val rdx = handRayDir[0] / rLen
        val rdy = handRayDir[1] / rLen
        val rdz = handRayDir[2] / rLen

        val handDepth = abs(hand.palmZ).coerceIn(0.22f, 0.90f)
        val isGrabbing = hand.isPinching || hand.gesture == HandGesture.FIST

        // Case 1: Hand is currently holding an object -> move & spin it, or launch on release!
        if (heldIdx >= 0) {
            val p = props[heldIdx]
            if (isGrabbing) {
                p.lastGrabHoldNs = nowNs
            }
            // Fast release (115ms grace) when open palm / unpinch so throws fire crisply!
            val releaseGraceNs = if (hand.gesture == HandGesture.OPEN_PALM) 65_000_000L else 125_000_000L
            if (!isGrabbing && (nowNs - p.lastGrabHoldNs) > releaseGraceNs) {
                p.grabbedByHand = -1
                p.applyThrowReleaseVelocity()
                return ObjectRayHit()
            }

            val targetX: Float
            val targetY: Float
            val targetZ: Float

            if (p.isDirectGrab) {
                // Direct physical hand carry: object tracks pinching fingers / palm 1:1
                targetX = handWorldPos[0]
                targetY = handWorldPos[1]
                targetZ = handWorldPos[2]
            } else {
                // Telekinesis / Ray carry: move freely in 3D + push/pull hand depth OR stickY adjusts distance!
                if (abs(stickY) > 0.12f) {
                    p.grabStartTeleDist = (p.grabStartTeleDist - stickY * 1.9f * dt).coerceIn(0.40f, 3.80f)
                }
                val depthDelta = (handDepth - p.grabStartHandDepth) * 4.8f
                val targetDist = (p.grabStartTeleDist + depthDelta).coerceIn(0.40f, 3.80f)
                p.telekinesisDist += (targetDist - p.telekinesisDist) * 0.30f

                targetX = rayOriginWorld[0] + rdx * p.telekinesisDist
                targetY = rayOriginWorld[1] + rdy * p.telekinesisDist
                targetZ = rayOriginWorld[2] + rdz * p.telekinesisDist
            }

            // Clamp inside room walls while holding so you can't shove an object outside the loft
            val clampedX = targetX.coerceIn(-WALL_HALF_X + p.radius, WALL_HALF_X - p.radius)
            val clampedY = targetY.coerceIn(FLOOR_Y + p.halfHeight, CEIL_Y - p.radius)
            val clampedZ = targetZ.coerceIn(FRONT_WALL_Z + p.radius, BACK_WALL_Z - p.radius)

            val followAlpha = if (p.isDirectGrab) 0.55f else 0.42f
            p.x += (clampedX - p.x) * followAlpha
            p.y += (clampedY - p.y) * followAlpha
            p.z += (clampedZ - p.z) * followAlpha

            // Track wrist rotation delta -> impart organic spin while inspecting/turning object in hand!
            val dRollRad = Math.toRadians((hand.handRollDeg - p.prevHandRollDeg).toDouble()).toFloat()
            val dPitchRad = Math.toRadians((hand.handPitchDeg - p.prevHandPitchDeg).toDouble()).toFloat()
            p.prevHandRollDeg = hand.handRollDeg
            p.prevHandPitchDeg = hand.handPitchDeg
            p.wx = (dPitchRad / dt).coerceIn(-10f, 10f)
            p.wy = 0f
            p.wz = (-dRollRad / dt).coerceIn(-10f, 10f)
            p.integrateQuaternion(dt)

            p.recordHeldSample(p.x, p.y, p.z, dt)
            p.vx = 0f; p.vy = 0f; p.vz = 0f

            return ObjectRayHit(
                propIndex = heldIdx,
                handIsRight = isRight,
                worldHitX = p.x,
                worldHitY = p.y,
                worldHitZ = p.z,
                isGrabbed = true,
                isDirectGrab = p.isDirectGrab
            )
        }

        // Case 2: Hand is free -> test Direct Proximity first, then generous Telekinesis Ray-Sphere hit!
        var bestIdx = -1
        var bestIsDirect = false
        var bestScore = Float.MAX_VALUE
        var bestRayDist = 1.0f

        for (i in props.indices) {
            val p = props[i]
            if (p.grabbedByHand >= 0) continue

            // A) Direct proximity check (hand near object -> grab directly with hand!)
            val dpx = p.x - handWorldPos[0]
            val dpy = p.y - handWorldPos[1]
            val dpz = p.z - handWorldPos[2]
            val proxDist = sqrt(dpx * dpx + dpy * dpy + dpz * dpz)
            if (proxDist <= p.radius + 0.17f) {
                val score = proxDist * 0.5f // Direct grab wins priority over distant ray hits
                if (score < bestScore) {
                    bestScore = score
                    bestIdx = i
                    bestIsDirect = true
                    bestRayDist = proxDist
                }
                continue
            }

            // B) Zero-parallax Ray-sphere intersection directly from hand emitter along hand ray!
            val ox = rayOriginWorld[0] - p.x
            val oy = rayOriginWorld[1] - p.y
            val oz = rayOriginWorld[2] - p.z
            val proj = -(ox * rdx + oy * rdy + oz * rdz)
            if (proj <= 0.12f || proj > 5.5f) continue

            val hitRadius = p.radius + 0.095f
            val closestX = rayOriginWorld[0] + rdx * proj - p.x
            val closestY = rayOriginWorld[1] + rdy * proj - p.y
            val closestZ = rayOriginWorld[2] + rdz * proj - p.z
            val perpDistSq = closestX * closestX + closestY * closestY + closestZ * closestZ

            if (perpDistSq <= hitRadius * hitRadius) {
                val score = 0.25f + sqrt(perpDistSq) + proj * 0.04f
                if (score < bestScore) {
                    bestScore = score
                    bestIdx = i
                    bestIsDirect = false
                    bestRayDist = proj
                }
            }
        }

        if (bestIdx >= 0) {
            if (isRight) hoveredPropRight = bestIdx else hoveredPropLeft = bestIdx
            val p = props[bestIdx]

            if (isGrabbing) {
                p.grabbedByHand = handId
                p.isDirectGrab = bestIsDirect
                p.telekinesisDist = bestRayDist.coerceIn(0.45f, 3.60f)
                p.grabStartTeleDist = p.telekinesisDist
                p.grabStartHandDepth = handDepth
                p.lastGrabHoldNs = nowNs
                p.prevHandRollDeg = hand.handRollDeg
                p.prevHandPitchDeg = hand.handPitchDeg
                p.clearVelocityHistory()
                return ObjectRayHit(
                    propIndex = bestIdx,
                    handIsRight = isRight,
                    worldHitX = p.x,
                    worldHitY = p.y,
                    worldHitZ = p.z,
                    isGrabbed = true,
                    isDirectGrab = bestIsDirect
                )
            }

            return ObjectRayHit(
                propIndex = bestIdx,
                handIsRight = isRight,
                worldHitX = p.x,
                worldHitY = p.y,
                worldHitZ = p.z,
                isGrabbed = false,
                isDirectGrab = bestIsDirect
            )
        }

        return ObjectRayHit()
    }

    /**
     * Pure deterministic physics sub-step (also directly callable from unit tests!).
     */
    fun stepPhysics(dt: Float) {
        if (dt <= 0f) return

        // 1. Integrate free rigid bodies & resolve world surfaces (desk, credenza, floor, walls, ceiling)
        for (p in props) {
            if (p.grabbedByHand >= 0) continue

            // Apply gravity & slight air drag
            p.vy += GRAVITY * dt
            val airDrag = 1f - (0.08f * dt).coerceAtMost(0.2f)
            p.vx *= airDrag
            p.vy *= airDrag
            p.vz *= airDrag

            val prevY = p.y
            p.x += p.vx * dt
            p.y += p.vy * dt
            p.z += p.vz * dt

            // Integrate rotational tumble & mild angular air damping
            p.integrateQuaternion(dt)
            val angAir = 1f - (0.25f * dt).coerceAtMost(0.3f)
            p.wx *= angAir; p.wy *= angAir; p.wz *= angAir

            var onSurface = false

            // A) Executive Walnut Desk solid box collision (x in [-1.42, 1.42], z in [-1.71, -0.73])
            val inDeskX = p.x > (DESK_MIN_X - p.radius * 0.45f) && p.x < (DESK_MAX_X + p.radius * 0.45f)
            val inDeskZ = p.z > (DESK_MIN_Z - p.radius * 0.45f) && p.z < (DESK_MAX_Z + p.radius * 0.45f)
            if (inDeskX && inDeskZ) {
                val minDeskTopY = DESK_TOP_Y + p.halfHeight
                val maxDeskBotY = DESK_BOTTOM_Y - p.radius
                if (prevY >= minDeskTopY - 0.035f && p.y < minDeskTopY) {
                    // Landed / bounced on top of walnut desk!
                    p.y = minDeskTopY
                    if (p.vy < -0.24f) {
                        p.vy = -p.vy * p.restitution
                        p.wx += p.vz * 1.2f
                        p.wz -= p.vx * 1.2f
                    } else {
                        p.vy = 0f
                        onSurface = true
                    }
                    p.vx *= p.floorFriction
                    p.vz *= p.floorFriction
                } else if (prevY <= maxDeskBotY + 0.03f && p.y > maxDeskBotY && p.y < minDeskTopY) {
                    // Bounced off underside of desk
                    p.y = maxDeskBotY
                    if (p.vy > 0f) p.vy = -p.vy * p.restitution
                }
            }

            // B) Front Credenza shelf under panoramic window (z < -3.65, yTop = -0.85)
            if (p.z < CREDENZA_MAX_Z + p.radius * 0.4f) {
                val minCredY = CREDENZA_TOP_Y + p.halfHeight
                if (prevY >= minCredY - 0.04f && p.y < minCredY) {
                    p.y = minCredY
                    if (p.vy < -0.24f) {
                        p.vy = -p.vy * p.restitution
                    } else {
                        p.vy = 0f
                        onSurface = true
                    }
                    p.vx *= p.floorFriction
                    p.vz *= p.floorFriction
                } else if (p.y < minCredY - 0.04f && p.z < CREDENZA_MAX_Z + p.radius) {
                    // Bounced off front face of credenza
                    p.z = CREDENZA_MAX_Z + p.radius
                    if (p.vz < 0f) p.vz = -p.vz * p.restitution
                }
            }

            // C) Oak Hardwood Floor & Area Rug collision
            val minFloorY = FLOOR_Y + p.halfHeight
            if (p.y < minFloorY) {
                p.y = minFloorY
                if (p.vy < -0.22f) {
                    p.vy = -p.vy * p.restitution
                    p.wx += p.vz * 1.5f
                    p.wz -= p.vx * 1.5f
                } else {
                    p.vy = 0f
                    onSurface = true
                }
                p.vx *= p.floorFriction
                p.vz *= p.floorFriction
            }

            // D) Plaster Ceiling collision
            val maxCeilY = CEIL_Y - p.radius
            if (p.y > maxCeilY) {
                p.y = maxCeilY
                if (p.vy > 0f) p.vy = -p.vy * p.restitution
            }

            // E) Left & Right Slatted Walnut Walls collision
            val maxWallX = WALL_HALF_X - p.radius
            if (p.x < -maxWallX) {
                p.x = -maxWallX
                if (p.vx < 0f) p.vx = -p.vx * p.restitution
            } else if (p.x > maxWallX) {
                p.x = maxWallX
                if (p.vx > 0f) p.vx = -p.vx * p.restitution
            }

            // F) Front Panoramic Window & Back Wall collision
            val minFrontZ = FRONT_WALL_Z + p.radius
            val maxBackZ = BACK_WALL_Z - p.radius
            if (p.z < minFrontZ) {
                p.z = minFrontZ
                if (p.vz < 0f) p.vz = -p.vz * p.restitution
            } else if (p.z > maxBackZ) {
                p.z = maxBackZ
                if (p.vz > 0f) p.vz = -p.vz * p.restitution
            }

            // Rolling spin coupling & micro-jitter sleep on resting surfaces
            if (onSurface) {
                val horizSpeed = sqrt(p.vx * p.vx + p.vz * p.vz)
                if (horizSpeed < 0.025f) {
                    p.vx = 0f; p.vz = 0f
                    p.wx *= 0.80f; p.wy *= 0.80f; p.wz *= 0.80f
                } else if (p.type == InteractivePropType.BOUNCY_BALL || p.type == InteractivePropType.GLOW_ORB) {
                    // Spheres roll naturally across the desk/floor!
                    p.wx = p.vz / p.radius.coerceAtLeast(0.03f)
                    p.wz = -p.vx / p.radius.coerceAtLeast(0.03f)
                } else {
                    p.wx *= 0.86f; p.wy *= 0.86f; p.wz *= 0.86f
                }
            }
        }

        // 2. Pairwise object-to-object elastic collisions (throw ball to knock over mug/cube/plant!)
        for (i in props.indices) {
            val a = props[i]
            for (j in i + 1 until props.size) {
                val b = props[j]
                if (a.grabbedByHand >= 0 && b.grabbedByHand >= 0) continue

                val dx = b.x - a.x
                val dy = b.y - a.y
                val dz = b.z - a.z
                val minDist = (a.radius + b.radius) * 0.92f
                val distSq = dx * dx + dy * dy + dz * dz
                if (distSq >= minDist * minDist || distSq < 1e-8f) continue

                val dist = sqrt(distSq)
                val nx = dx / dist
                val ny = dy / dist
                val nz = dz / dist
                val overlap = minDist - dist

                val invMa = if (a.grabbedByHand >= 0) 0f else 1f / a.mass
                val invMb = if (b.grabbedByHand >= 0) 0f else 1f / b.mass
                val invSum = invMa + invMb
                if (invSum <= 0f) continue

                // Separate penetration
                a.x -= nx * overlap * (invMa / invSum)
                a.y -= ny * overlap * (invMa / invSum)
                a.z -= nz * overlap * (invMa / invSum)
                b.x += nx * overlap * (invMb / invSum)
                b.y += ny * overlap * (invMb / invSum)
                b.z += nz * overlap * (invMb / invSum)

                // Impulse resolution along collision normal
                val rvx = b.vx - a.vx
                val rvy = b.vy - a.vy
                val rvz = b.vz - a.vz
                val velAlongNormal = rvx * nx + rvy * ny + rvz * nz
                if (velAlongNormal > 0f) continue

                val e = minOf(a.restitution, b.restitution).coerceIn(0.2f, 0.9f)
                val impulse = -(1f + e) * velAlongNormal / invSum

                a.vx -= nx * impulse * invMa
                a.vy -= ny * impulse * invMa
                a.vz -= nz * impulse * invMa
                b.vx += nx * impulse * invMb
                b.vy += ny * impulse * invMb
                b.vz += nz * impulse * invMb

                // Impart crisp spin kick on impact
                if (invMa > 0f) { a.wx += nz * impulse * 2.5f; a.wz -= nx * impulse * 2.5f }
                if (invMb > 0f) { b.wx -= nz * impulse * 2.5f; b.wz += nx * impulse * 2.5f }
            }
        }
    }
}
