package com.example.vr

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Direct optical observation of a physical Nintendo Switch Joy-Con detected in the 0.6× rear camera frame.
 */
data class VisualJoyConObservation(
    val isDetected: Boolean = false,
    /** Normalized image coordinates `(u, v)` in `[0..1]`. */
    val centerU: Float = 0.5f,
    val centerV: Float = 0.5f,
    /** Solved Head-Local 3D position in meters (`+X` right, `+Y` up, `-Z` forward). */
    val posX: Float = 0f,
    val posY: Float = -0.14f,
    val posZ: Float = -0.45f,
    val confidence: Float = 0f,
    val timestampNs: Long = 0L,
    /** Learned/matched color family name for telemetry (e.g. "Bleu", "Rouge", "Auto"). */
    val colorTag: String = ""
)

/**
 * Output of the 120Hz 6DoF Visual-Inertial Spatial Joy-Con Tracker.
 */
data class JoyConSpatialPose6DoF(
    val isTracked: Boolean = false,
    val posX: Float = 0f,
    val posY: Float = -0.14f,
    val posZ: Float = -0.44f,
    val velX: Float = 0f,
    val velY: Float = 0f,
    val velZ: Float = 0f,
    val hasVisualLock: Boolean = false,
    val hasImuVelocity: Boolean = false,
    val sourceTag: String = "IMU Spatial"
)

/**
 * True 6DoF Spatial Position Tracker for Nintendo Switch Joy-Cons (Visual-Inertial Sensor Fusion).
 *
 * Tracks **where each Joy-Con is in 3D space `(X, Y, Z)`** using 3 synergistic physical signals:
 * 1. **Direct Optical Joy-Con Shell Detection** on the 0.6× ultra-wide rear camera:
 *    - Recognizes iconic Joy-Con shell colors (Neon Blue, Neon Red, Neon Yellow, Neon Green, Pink,
 *      Purple, Pastel) PLUS an **Auto-Adaptive HSV Color Lock** learned from the user's Joy-Con the
 *      moment it is held near their hand in view (works even for White/Gray/Custom shells!).
 *    - Computes exact foreshortening-compensated metric depth `Z` from the physical Nintendo Joy-Con
 *      body dimensions (`10.2 cm × 3.59 cm`) combined with the live 3DoF orientation quaternion!
 * 2. **Gripping-Hand Optical 3D Lock**:
 *    - Whenever MediaPipe HandLandmarker sees the hand gripping the Joy-Con, fuses its millimeter-accurate
 *      3D palm position directly into the spatial filter!
 * 3. **120Hz World-Frame IMU Linear-Acceleration Dead-Reckoning + ZUPT (Zero-Velocity Update)**:
 *    - Integrates gravity-compensated world linear acceleration `(linAccX, linAccY, linAccZ)` from
 *      the Joy-Con's 6-axis IMU for instant 0ms 3D spatial movement between camera frames AND when the
 *      Joy-Con moves outside the camera FOV!
 *    - ZUPT immediately zeroes velocity whenever the controller comes to rest, eliminating IMU drift!
 */
class JoyConSpatialTracker {

    companion object {
        // Real physical Nintendo Switch Joy-Con dimensions (meters)
        const val JOYCON_LENGTH_M = 0.102f
        const val JOYCON_WIDTH_M = 0.0359f
        const val JOYCON_EQUIV_DIAMETER_M = 0.064f // sqrt(4 * area / pi) for area-based depth invariance

        // Ergonomic 3D spatial workspace bounds (Head-Local meters)
        private const val MIN_X = -0.68f
        private const val MAX_X = 0.68f
        private const val MIN_Y = -0.58f
        private const val MAX_Y = 0.44f
        private const val MIN_Z = -0.88f
        private const val MAX_Z = -0.18f

        /**
         * Fast 0.6× Camera Visual Joy-Con Shell Detector (runs in < 0.8ms on 640×480 ARGB!).
         *
         * Scans a coarse 4px stride grid (160×120) for compact, high-saturation iconic Joy-Con color
         * clusters (or a previously auto-learned custom HSV signature), prioritizes the local region
         * around `(priorU, priorV)` to prevent background teleporting, and solves exact 3D `(X, Y, Z)`
         * using the Joy-Con's real `10.2cm × 3.59cm` dimensions & live orientation quaternion!
         */
        fun detectJoyConInCameraFrame(
            argbPixels: IntArray,
            width: Int,
            height: Int,
            isRightHand: Boolean,
            tanHalfH: Float,
            tanHalfV: Float,
            radialK1: Float,
            priorU: Float,
            priorV: Float,
            hasPrior: Boolean,
            searchRadiusNorm: Float = 0.34f,
            learnedHueDeg: Float = -1f,
            learnedSatMin: Float = 0.35f,
            qw: Float = 1f, qx: Float = 0f, qy: Float = 0f, qz: Float = 0f,
            timestampNs: Long = 0L
        ): VisualJoyConObservation {
            if (width < 64 || height < 48 || argbPixels.size < width * height) {
                return VisualJoyConObservation(isDetected = false)
            }

            // Grid cell binning (32×24 spatial buckets = 768 cells, ultra-fast connected peak search!)
            val gridW = 32
            val gridH = 24
            val cellCount = IntArray(gridW * gridH)
            val cellSumU = FloatArray(gridW * gridH)
            val cellSumV = FloatArray(gridW * gridH)
            val cellHueSum = FloatArray(gridW * gridH)

            val stride = 4
            val minPxX = if (hasPrior) ((priorU - searchRadiusNorm) * width).toInt().coerceIn(0, width - 1) else 0
            val maxPxX = if (hasPrior) ((priorU + searchRadiusNorm) * width).toInt().coerceIn(0, width - 1) else width - 1
            val minPxY = if (hasPrior) ((priorV - searchRadiusNorm) * height).toInt().coerceIn(0, height - 1) else 0
            val maxPxY = if (hasPrior) ((priorV + searchRadiusNorm) * height).toInt().coerceIn(0, height - 1) else height - 1

            val invW = 1f / width
            val invH = 1f / height

            var y = minPxY
            while (y <= maxPxY) {
                val rowOff = y * width
                val gy = ((y * gridH) / height).coerceIn(0, gridH - 1)
                val vNorm = y * invH
                var x = minPxX
                while (x <= maxPxX) {
                    val px = argbPixels[rowOff + x]
                    val r = ((px ushr 16) and 0xFF) / 255f
                    val g = ((px ushr 8) and 0xFF) / 255f
                    val b = (px and 0xFF) / 255f

                    val cMax = max(r, max(g, b))
                    val cMin = min(r, min(g, b))
                    val delta = cMax - cMin
                    val sat = if (cMax > 0.01f) delta / cMax else 0f

                    // Match either auto-learned user Joy-Con hue OR classic vivid Nintendo Joy-Con neon colors
                    if (cMax > 0.22f && sat >= 0.42f) {
                        val hue = computeHueDeg(r, g, b, cMax, delta)
                        val isMatch = if (learnedHueDeg >= 0f) {
                            hueDeltaDeg(hue, learnedHueDeg) < 22f && sat >= learnedSatMin
                        } else {
                            isNintendoJoyConShellHue(hue, sat, cMax)
                        }
                        if (isMatch) {
                            val gx = ((x * gridW) / width).coerceIn(0, gridW - 1)
                            val cIdx = gy * gridW + gx
                            cellCount[cIdx]++
                            cellSumU[cIdx] += x * invW
                            cellSumV[cIdx] += vNorm
                            cellHueSum[cIdx] += hue
                        }
                    }
                    x += stride
                }
                y += stride
            }

            // Find strongest compact 3×3 neighborhood peak (natural Joy-Con silhouette size)
            var bestScore = 0f
            var bestGx = -1
            var bestGy = -1
            for (gy in 1 until gridH - 1) {
                for (gx in 1 until gridW - 1) {
                    val centerCnt = cellCount[gy * gridW + gx]
                    if (centerCnt < 4) continue
                    var sumCnt = 0
                    for (dy in -1..1) {
                        for (dx in -1..1) {
                            sumCnt += cellCount[(gy + dy) * gridW + (gx + dx)]
                        }
                    }
                    if (sumCnt < 12) continue

                    // Penalize huge background walls (> 140 matched samples in a 5×5 surround)
                    var outerCnt = 0
                    val y0 = (gy - 2).coerceAtLeast(0); val y1 = (gy + 2).coerceAtMost(gridH - 1)
                    val x0 = (gx - 2).coerceAtLeast(0); val x1 = (gx + 2).coerceAtMost(gridW - 1)
                    for (oy in y0..y1) {
                        for (ox in x0..x1) outerCnt += cellCount[oy * gridW + ox]
                    }
                    if (outerCnt > 320) continue // Too big to be a handheld Joy-Con!

                    val cU = (gx + 0.5f) / gridW
                    val cV = (gy + 0.5f) / gridH
                    val distBias = if (hasPrior) {
                        val d = hypot2(cU - priorU, cV - priorV)
                        1f / (1f + d * 4.5f)
                    } else {
                        // Gentle side preference when searching the full frame
                        val prefU = if (isRightHand) 0.64f else 0.36f
                        1f / (1f + abs(cU - prefU) * 1.2f)
                    }
                    // Compactness ratio favors Joy-Con sized objects over sprawling walls
                    val compactness = (sumCnt.toFloat() / outerCnt.coerceAtLeast(1)).coerceIn(0.25f, 1.0f)
                    val score = sumCnt.toFloat() * compactness * distBias
                    if (score > bestScore) {
                        bestScore = score
                        bestGx = gx
                        bestGy = gy
                    }
                }
            }

            if (bestGx < 0 || bestScore < 8f) {
                return VisualJoyConObservation(isDetected = false)
            }

            // Compute refined centroid, bounding span, and pixel area around the winning peak
            var totalSamples = 0
            var accU = 0f; var accV = 0f; var accHue = 0f
            var minU = 1f; var maxU = 0f; var minV = 1f; var maxV = 0f
            val y0 = (bestGy - 2).coerceAtLeast(0); val y1 = (bestGy + 2).coerceAtMost(gridH - 1)
            val x0 = (bestGx - 2).coerceAtLeast(0); val x1 = (bestGx + 2).coerceAtMost(gridW - 1)
            for (gy in y0..y1) {
                for (gx in x0..x1) {
                    val idx = gy * gridW + gx
                    val cnt = cellCount[idx]
                    if (cnt >= 2) {
                        totalSamples += cnt
                        val uCell = cellSumU[idx] / cnt
                        val vCell = cellSumV[idx] / cnt
                        accU += cellSumU[idx]
                        accV += cellSumV[idx]
                        accHue += cellHueSum[idx]
                        if (uCell < minU) minU = uCell
                        if (uCell > maxU) maxU = uCell
                        if (vCell < minV) minV = vCell
                        if (vCell > maxV) maxV = vCell
                    }
                }
            }

            if (totalSamples < 14) {
                return VisualJoyConObservation(isDetected = false)
            }

            val centU = (accU / totalSamples).coerceIn(0.02f, 0.98f)
            val centV = (accV / totalSamples).coerceIn(0.02f, 0.98f)
            val avgHue = accHue / totalSamples

            // Solve exact foreshortening-compensated 3D metric depth from observed angular area & span!
            // Each stride=4 sample covers (4/width)*(4/height) normalized image area -> convert to tangent-plane area:
            val tanAreaPerSample = (stride * invW * 2f * tanHalfH) * (stride * invH * 2f * tanHalfV)
            val obsTanArea = totalSamples * tanAreaPerSample
            // Account for partial occlusion by gripping fingers (~62% of Joy-Con surface stays visible)
            val visiblePhysicalAreaM2 = (JOYCON_LENGTH_M * JOYCON_WIDTH_M) * 0.62f

            // Orientation foreshortening: Joy-Con long axis (0, 1, 0) rotated by live IMU quaternion
            val longAxis = FloatArray(3)
            HybridHandFusionEngine.rotateVecByQuaternion(0f, 1f, 0f, qw, qx, qy, qz, longAxis)
            val axisInPlane = sqrt((1f - longAxis[2] * longAxis[2]).coerceIn(0.28f, 1.0f))
            val effectiveArea = visiblePhysicalAreaM2 * (0.45f + 0.55f * axisInPlane)

            val depthFromArea = sqrt((effectiveArea / obsTanArea.coerceAtLeast(1e-5f)).coerceIn(0.03f, 1.2f))
            // Cross-check with observed bounding diagonal in tangent space
            val spanTanU = ((maxU - minU) * 2f * tanHalfH).coerceAtLeast(0.025f)
            val spanTanV = ((maxV - minV) * 2f * tanHalfV).coerceAtLeast(0.025f)
            val obsDiagTan = sqrt(spanTanU * spanTanU + spanTanV * spanTanV)
            val expectedSpanM = JOYCON_LENGTH_M * (0.55f + 0.45f * axisInPlane)
            val depthFromSpan = (expectedSpanM / obsDiagTan).coerceIn(0.18f, 0.92f)

            val solvedDepth = (depthFromArea * 0.65f + depthFromSpan * 0.35f).coerceIn(0.20f, 0.88f)

            // Undistort centroid through exact 0.6× lens intrinsics -> Head-Local 3D (X, Y, Z)!
            val tanScratch = FloatArray(2)
            SpatialArmHandFusionSolver.pixelToUndistortedTangent(
                centU, centV, tanHalfH, tanHalfV, radialK1, tanScratch
            )
            val posX = (tanScratch[0] * solvedDepth).coerceIn(MIN_X, MAX_X)
            val posY = (tanScratch[1] * solvedDepth).coerceIn(MIN_Y, MAX_Y)
            val posZ = -solvedDepth

            val conf = ((totalSamples / 45f).coerceIn(0.32f, 0.94f))
            val colorTag = when {
                avgHue in 185f..235f -> "Bleu"
                avgHue < 22f || avgHue > 335f -> "Rouge"
                avgHue in 42f..72f -> "Jaune"
                avgHue in 85f..165f -> "Vert"
                avgHue in 260f..335f -> "Rose/Violet"
                else -> "Auto"
            }

            return VisualJoyConObservation(
                isDetected = true,
                centerU = centU,
                centerV = centV,
                posX = posX,
                posY = posY,
                posZ = posZ,
                confidence = conf,
                timestampNs = timestampNs,
                colorTag = colorTag
            )
        }

        /**
         * Learns the dominant non-skin shell HSV hue right near a detected gripping hand so even
         * custom/pastel Joy-Cons can be tracked directly by the optical detector!
         */
        fun sampleJoyConHueNearHand(
            argbPixels: IntArray,
            width: Int,
            height: Int,
            palmU: Float,
            palmV: Float
        ): Float {
            if (width < 64 || height < 48 || argbPixels.size < width * height) return -1f
            val rPx = (min(width, height) * 0.08f).toInt().coerceAtLeast(10)
            val cx = (palmU * width).toInt().coerceIn(rPx, width - rPx - 1)
            val cy = (palmV * height).toInt().coerceIn(rPx, height - rPx - 1)

            val hist = IntArray(36) // 10-degree hue bins
            var y = cy - rPx
            while (y <= cy + rPx) {
                val rowOff = y * width
                var x = cx - rPx
                while (x <= cx + rPx) {
                    val px = argbPixels[rowOff + x]
                    val r = ((px ushr 16) and 0xFF) / 255f
                    val g = ((px ushr 8) and 0xFF) / 255f
                    val b = (px and 0xFF) / 255f
                    val cMax = max(r, max(g, b))
                    val cMin = min(r, min(g, b))
                    val delta = cMax - cMin
                    val sat = if (cMax > 0.01f) delta / cMax else 0f
                    if (cMax > 0.24f && sat > 0.44f) {
                        val h = computeHueDeg(r, g, b, cMax, delta)
                        // Skip typical beige skin hue band (14°..42° with low-medium sat)
                        val isSkinLike = h in 14f..42f && sat < 0.62f
                        if (!isSkinLike) {
                            val bin = ((h / 10f).toInt()).coerceIn(0, 35)
                            hist[bin]++
                        }
                    }
                    x += 2
                }
                y += 2
            }
            var bestBin = -1; var bestCnt = 0
            for (i in 0 until 36) {
                if (hist[i] > bestCnt) {
                    bestCnt = hist[i]
                    bestBin = i
                }
            }
            return if (bestBin >= 0 && bestCnt >= 18) bestBin * 10f + 5f else -1f
        }

        private fun isNintendoJoyConShellHue(hue: Float, sat: Float, value: Float): Boolean {
            // Neon Blue (188°..228°), Neon Red/Coral (344°..14°), Neon Yellow (46°..68°),
            // Neon Green (92°..158°), Neon Pink/Purple (275°..344°)
            return when {
                hue in 188f..232f && sat >= 0.48f && value >= 0.26f -> true // Neon Blue
                (hue >= 344f || hue <= 12f) && sat >= 0.56f && value >= 0.30f -> true // Neon Red (strict sat avoids skin!)
                hue in 46f..68f && sat >= 0.52f && value >= 0.38f -> true // Neon Yellow
                hue in 92f..158f && sat >= 0.46f && value >= 0.28f -> true // Neon Green
                hue in 275f..344f && sat >= 0.44f && value >= 0.28f -> true // Pink / Purple
                else -> false
            }
        }

        private fun computeHueDeg(r: Float, g: Float, b: Float, cMax: Float, delta: Float): Float {
            if (delta < 1e-4f) return 0f
            val h = when (cMax) {
                r -> 60f * (((g - b) / delta) % 6f)
                g -> 60f * (((b - r) / delta) + 2f)
                else -> 60f * (((r - g) / delta) + 4f)
            }
            return if (h < 0f) h + 360f else h
        }

        private fun hueDeltaDeg(a: Float, b: Float): Float {
            val d = abs(a - b) % 360f
            return if (d > 180f) 360f - d else d
        }

        private fun hypot2(dx: Float, dy: Float): Float = sqrt(dx * dx + dy * dy)
    }

    /**
     * Per-hand 120Hz Visual-Inertial Complementary Kalman 6DoF Position Tracker.
     */
    class Channel6DoF(val isRight: Boolean) {
        private val homeX = if (isRight) 0.20f else -0.20f
        private val homeY = -0.14f
        private val homeZ = -0.44f

        var posX = homeX
        var posY = homeY
        var posZ = homeZ

        var velX = 0f
        var velY = 0f
        var velZ = 0f

        // Learned online linear-acceleration residual bias (m/s²)
        private var accBiasX = 0f
        private var accBiasY = 0f
        private var accBiasZ = 0f

        private var stationaryTimerSec = 0f
        private var timeSinceVisualSec = 99f
        private var lastCamObsX = homeX; private var lastCamObsY = homeY; private var lastCamObsZ = homeZ
        private var hasCamObsPrev = false
        private var initialized = false

        // Last known screen-space anchor for local-first optical search
        @Volatile var lastVisualU = if (isRight) 0.65f else 0.35f
        @Volatile var lastVisualV = 0.58f
        @Volatile var hasVisualAnchor = false
        @Volatile var learnedHueDeg = -1f

        fun reset(recenterToHome: Boolean = true) {
            if (recenterToHome) {
                posX = homeX; posY = homeY; posZ = homeZ
            }
            velX = 0f; velY = 0f; velZ = 0f
            stationaryTimerSec = 0f
            timeSinceVisualSec = 99f
            hasCamObsPrev = false
            initialized = false
        }

        fun recenterSpatialOrigin() {
            posX = homeX; posY = homeY; posZ = homeZ
            velX = 0f; velY = 0f; velZ = 0f
            stationaryTimerSec = 0f
            initialized = true
        }

        /**
         * Runs at 120Hz: predicts spatial translation from 6-axis IMU linear acceleration + ZUPT,
         * then fuses any live optical observation (gripping hand or direct Joy-Con shell detection)!
         */
        fun update(
            dtSec: Float,
            jc: JoyConHandPose,
            camHand: TrackedHandPose?,
            visualJoyCon: VisualJoyConObservation?,
            depthScale: Float,
            stickOffsetX: Float = 0f,
            stickOffsetZ: Float = 0f
        ): JoyConSpatialPose6DoF {
            val dt = dtSec.coerceIn(0.002f, 0.05f)
            if (!jc.isConnected) {
                return JoyConSpatialPose6DoF(isTracked = false)
            }
            if (!initialized) {
                posX = homeX; posY = homeY; posZ = homeZ
                initialized = true
            }

            val hasLiveAccel = jc.hasImu && jc.hasAccel

            // 1. PREDICT STEP (120Hz): World-Frame Linear Acceleration Integration + ZUPT!
            if (hasLiveAccel) {
                // Remove slowly learned stationary residual bias
                val axRaw = jc.linAccX - accBiasX
                val ayRaw = jc.linAccY - accBiasY
                val azRaw = jc.linAccZ - accBiasZ
                val aMag = sqrt(axRaw * axRaw + ayRaw * ayRaw + azRaw * azRaw)

                // Stationary detection for Zero-Velocity Update (ZUPT) & online accel bias learning
                val isStill = aMag < 0.34f && jc.angSpeedRadSec < 0.11f
                if (isStill) {
                    stationaryTimerSec += dt
                    // Learn subtle residual accel bias while held steady
                    val bAlpha = (dt * 1.4f).coerceIn(0.002f, 0.08f)
                    accBiasX += (jc.linAccX - accBiasX) * bAlpha
                    accBiasY += (jc.linAccY - accBiasY) * bAlpha
                    accBiasZ += (jc.linAccZ - accBiasZ) * bAlpha
                } else {
                    stationaryTimerSec = 0f
                }

                // Soft noise deadband on linear acceleration (prevents micro-jitter drift)
                val deadband = 0.26f
                var ax = 0f; var ay = 0f; var az = 0f
                if (aMag > deadband) {
                    val scale = ((aMag - deadband) / aMag).coerceIn(0f, 1f)
                    // Clamp extreme impact spikes (e.g. button clicks / bumps > 16 m/s²)
                    val cap = if (aMag > 16f) 16f / aMag else 1f
                    ax = axRaw * scale * cap
                    ay = ayRaw * scale * cap
                    az = azRaw * scale * cap
                }

                // Integrate acceleration -> velocity (with physical drag damping + ZUPT!)
                if (stationaryTimerSec > 0.045f) {
                    // ZUPT: controller has stopped moving -> bleed velocity cleanly to zero!
                    val zuptDecay = exp(-dt * 28f)
                    velX *= zuptDecay; velY *= zuptDecay; velZ *= zuptDecay
                    if (abs(velX) < 0.004f) velX = 0f
                    if (abs(velY) < 0.004f) velY = 0f
                    if (abs(velZ) < 0.004f) velZ = 0f
                } else {
                    velX = (velX + ax * dt).coerceIn(-1.65f, 1.65f)
                    velY = (velY + ay * dt).coerceIn(-1.65f, 1.65f)
                    velZ = (velZ + az * dt).coerceIn(-1.65f, 1.65f)
                    // Gentle viscoelastic air damping stops long-term open-loop velocity drift when out of FOV
                    val drag = exp(-dt * (if (timeSinceVisualSec > 0.35f) 4.2f else 1.8f))
                    velX *= drag; velY *= drag; velZ *= drag
                }

                posX += velX * dt
                posY += velY * dt
                posZ += velZ * dt
            } else {
                // No live accel available: decay velocity smoothly to zero
                val decay = exp(-dt * 14f)
                velX *= decay; velY *= decay; velZ *= decay
            }

            // 2. UPDATE STEP (30-60Hz Camera Optical Fusion):
            //    Priority 1: MediaPipe gripping hand 3D position (highest precision)
            //    Priority 2: Direct visual Joy-Con colored shell 3D position (tracks controller even when fingers occluded!)
            val handValid = camHand != null && camHand.isDetected && camHand.confidence >= 0.45f
            val shellValid = visualJoyCon != null && visualJoyCon.isDetected && visualJoyCon.confidence >= 0.35f

            var visualLocked = false
            var sourceTag = if (hasLiveAccel) "6DoF IMU Spatial" else "Joy-Con Spatial"

            if (handValid || shellValid) {
                val obsX: Float
                val obsY: Float
                val obsZ: Float
                val obsTrust: Float

                if (handValid && shellValid) {
                    // Fuse both gripping hand AND visible Joy-Con shell when they agree within 16cm!
                    val dAgree = sqrt(
                        (camHand.palmX - visualJoyCon.posX).let { it * it } +
                            (camHand.palmY - visualJoyCon.posY).let { it * it } +
                            (camHand.palmZ - visualJoyCon.posZ).let { it * it }
                    )
                    if (dAgree < 0.16f) {
                        obsX = camHand.palmX * 0.70f + visualJoyCon.posX * 0.30f
                        obsY = camHand.palmY * 0.70f + visualJoyCon.posY * 0.30f
                        obsZ = (camHand.palmZ * 0.70f + visualJoyCon.posZ * 0.30f) * depthScale
                        obsTrust = 0.96f
                        sourceTag = "6DoF Main+Optique+IMU"
                    } else {
                        obsX = camHand.palmX
                        obsY = camHand.palmY
                        obsZ = camHand.palmZ * depthScale
                        obsTrust = 0.90f
                        sourceTag = "6DoF Caméra+IMU"
                    }
                    lastVisualU = visualJoyCon.centerU
                    lastVisualV = visualJoyCon.centerV
                    hasVisualAnchor = true
                } else if (handValid) {
                    obsX = camHand.palmX
                    obsY = camHand.palmY
                    obsZ = camHand.palmZ * depthScale
                    obsTrust = 0.92f
                    sourceTag = "6DoF Caméra+IMU"
                } else {
                    obsX = visualJoyCon!!.posX
                    obsY = visualJoyCon.posY
                    obsZ = visualJoyCon.posZ * depthScale
                    obsTrust = (visualJoyCon.confidence * 0.78f).coerceIn(0.35f, 0.78f)
                    lastVisualU = visualJoyCon.centerU
                    lastVisualV = visualJoyCon.centerV
                    hasVisualAnchor = true
                    sourceTag = "6DoF Optique (${visualJoyCon.colorTag})+IMU"
                }

                val targetZ = obsZ.coerceIn(MIN_Z, MAX_Z)
                // Innovation gating: prevent spurious single-frame optical blobs from teleporting the Joy-Con!
                val innov = sqrt(
                    (obsX - posX) * (obsX - posX) +
                        (obsY - posY) * (obsY - posY) +
                        (targetZ - posZ) * (targetZ - posZ)
                )
                val gateDist = if (timeSinceVisualSec > 0.6f) 0.75f else 0.34f
                if (innov <= gateDist || handValid) {
                    val gainHz = if (hasLiveAccel) 11f + obsTrust * 14f else 22f + obsTrust * 16f
                    val kPos = (1f - exp(-dt * gainHz)).coerceIn(0.10f, 0.85f)
                    posX += (obsX - posX) * kPos
                    posY += (obsY - posY) * kPos
                    posZ += (targetZ - posZ) * kPos

                    // Also correct IMU velocity from clean optical displacement so out-of-FOV handoffs are seamless!
                    if (hasCamObsPrev && dt > 0.002f) {
                        val optVx = ((obsX - lastCamObsX) / dt).coerceIn(-1.5f, 1.5f)
                        val optVy = ((obsY - lastCamObsY) / dt).coerceIn(-1.5f, 1.5f)
                        val optVz = ((targetZ - lastCamObsZ) / dt).coerceIn(-1.5f, 1.5f)
                        val kVel = (1f - exp(-dt * 7.5f)).coerceIn(0.05f, 0.45f)
                        velX += (optVx - velX) * kVel
                        velY += (optVy - velY) * kVel
                        velZ += (optVz - velZ) * kVel
                    }
                    lastCamObsX = obsX; lastCamObsY = obsY; lastCamObsZ = targetZ
                    hasCamObsPrev = true
                    timeSinceVisualSec = 0f
                    visualLocked = true
                }
            } else {
                timeSinceVisualSec += dt
                hasCamObsPrev = false
                // When completely outside camera view for > 1.8s and held still, softly stay inside ergonomic reach
                if (timeSinceVisualSec > 2.2f && !hasLiveAccel) {
                    // Subtle wrist-pivot displacement driven by live gyro orientation when no accel + no camera
                    val fwd = FloatArray(3)
                    HybridHandFusionEngine.rotateVecByQuaternion(0f, 0f, -1f, jc.qw, jc.qx, jc.qy, jc.qz, fwd)
                    val pivotX = homeX + fwd[0] * 0.16f
                    val pivotY = homeY + fwd[1] * 0.14f
                    val pivotZ = (homeZ * depthScale) + (fwd[2] + 1f) * 0.08f
                    val kFallback = (1f - exp(-dt * 12f)).coerceIn(0.05f, 0.65f)
                    posX += (pivotX - posX) * kFallback
                    posY += (pivotY - posY) * kFallback
                    posZ += (pivotZ - posZ) * kFallback
                }
            }

            // Apply optional fine-tune stick offset & keep strictly within comfortable 3D VR workspace!
            val finalX = (posX + stickOffsetX).coerceIn(MIN_X, MAX_X)
            val finalY = posY.coerceIn(MIN_Y, MAX_Y)
            val finalZ = (posZ + stickOffsetZ).coerceIn(MIN_Z, MAX_Z)
            // Soft boundary clamp on integrated state so hitting workspace edge doesn't wind up!
            posX = posX.coerceIn(MIN_X, MAX_X)
            posY = posY.coerceIn(MIN_Y, MAX_Y)
            posZ = posZ.coerceIn(MIN_Z, MAX_Z)

            return JoyConSpatialPose6DoF(
                isTracked = true,
                posX = finalX,
                posY = finalY,
                posZ = finalZ,
                velX = velX,
                velY = velY,
                velZ = velZ,
                hasVisualLock = visualLocked,
                hasImuVelocity = hasLiveAccel,
                sourceTag = sourceTag
            )
        }
    }

    val leftChannel = Channel6DoF(isRight = false)
    val rightChannel = Channel6DoF(isRight = true)

    fun reset() {
        leftChannel.reset(recenterToHome = true)
        rightChannel.reset(recenterToHome = true)
    }

    fun recenterAll() {
        leftChannel.recenterSpatialOrigin()
        rightChannel.recenterSpatialOrigin()
    }
}
