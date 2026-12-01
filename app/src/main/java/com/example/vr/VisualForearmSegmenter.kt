package com.example.vr

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure image-space visual forearm detection result derived directly from the 0.6× camera pixels
 * (adaptive beige/skin segmentation + straight-tube corridor scan + weighted PCA axis fitting).
 *
 * ZERO torso-center assumption: the forearm can enter from ANY angle/edge of the 0.6× frame!
 */
data class VisualForearmObservation(
    val baseU: Float,
    val baseV: Float,
    // Unit 2D vector in normalized image space pointing from Elbow/Base -> Wrist
    val axisU: Float,
    val axisV: Float,
    val lengthNorm: Float,
    val widthNorm: Float,
    val linearity: Float,
    val confidence: Float
)

/**
 * Adaptive YCbCr skin/beige color statistics learned live from the user's own detected palm
 * blended with a warm beige/skin prior so it stays rock-solid across indoor lighting & shadows.
 */
data class AdaptiveBeigeSkinProfile(
    val meanY: Float,
    val meanCb: Float,
    val meanCr: Float,
    val invVarY: Float,
    val invVarCb: Float,
    val invVarCr: Float
)

/**
 * Pure-image visual forearm shape & direction tracker:
 *
 * 1. Learns the user's exact live skin/beige color directly from the detected palm interior in YCbCr
 *    (fused with a natural beige/skin prior).
 * 2. Searches a wide 230° radial fan outward from the 2D wrist across the actual camera pixels
 *    (NO torso-center prior!) looking for a continuous, mostly-straight beige/skin elongated limb
 *    with flanking background contrast and tolerance for organic imperfections/shadows/watch straps.
 * 3. Refines the exact arm direction & base endpoint via Weighted 2D PCA along the traced arm spine.
 */
object VisualForearmSegmenter {

    /**
     * Converts packed 0xAARRGGBB pixel into BT.601 Y, Cb, Cr in `[0..255]` written to `out[0..2]`.
     */
    fun argbToYCbCr(argb: Int, out: FloatArray) {
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        out[0] = (0.299f * r + 0.587f * g + 0.114f * b).coerceIn(0f, 255f)
        out[1] = (128f - 0.168736f * r - 0.331264f * g + 0.5f * b).coerceIn(0f, 255f)
        out[2] = (128f + 0.5f * r - 0.418688f * g - 0.081312f * b).coerceIn(0f, 255f)
    }

    /**
     * Learns an adaptive YCbCr beige/skin profile from sample pixels inside the user's detected palm,
     * blended smoothly with a universal warm beige/skin prior (`Cb ≈ 106`, `Cr ≈ 148`).
     */
    fun buildPalmBeigeProfile(
        argbPixels: IntArray,
        width: Int,
        height: Int,
        palmCenterU: Float,
        palmCenterV: Float,
        wristU: Float,
        wristV: Float,
        palmRadiusNorm: Float
    ): AdaptiveBeigeSkinProfile {
        val ycc = FloatArray(3)
        var sumY = 0f; var sumCb = 0f; var sumCr = 0f
        var sumY2 = 0f; var sumCb2 = 0f; var sumCr2 = 0f
        var count = 0

        val rNorm = palmRadiusNorm.coerceIn(0.018f, 0.09f)
        val cx = (palmCenterU * 0.65f + wristU * 0.35f) * width
        val cy = (palmCenterV * 0.65f + wristV * 0.35f) * height
        val radPx = (rNorm * width * 0.55f).toInt().coerceIn(4, 24)
        val step = (radPx / 3).coerceAtLeast(1)

        var dy = -radPx
        while (dy <= radPx) {
            val py = (cy + dy).toInt()
            if (py in 0 until height) {
                val rowOff = py * width
                var dx = -radPx
                while (dx <= radPx) {
                    if (dx * dx + dy * dy <= radPx * radPx) {
                        val px = (cx + dx).toInt()
                        if (px in 0 until width) {
                            argbToYCbCr(argbPixels[rowOff + px], ycc)
                            // Reject extreme dark shadow or blown-out white glare inside palm sample
                            if (ycc[0] in 32f..242f) {
                                sumY += ycc[0]; sumCb += ycc[1]; sumCr += ycc[2]
                                sumY2 += ycc[0] * ycc[0]
                                sumCb2 += ycc[1] * ycc[1]
                                sumCr2 += ycc[2] * ycc[2]
                                count++
                            }
                        }
                    }
                    dx += step
                }
            }
            dy += step
        }

        // Warm beige / skin tone prior (robust across fair, beige, tan, olive & warm-lit skin)
        val priorY = 148f
        val priorCb = 108f
        val priorCr = 148f

        if (count < 5) {
            return AdaptiveBeigeSkinProfile(
                meanY = priorY, meanCb = priorCb, meanCr = priorCr,
                invVarY = 1f / (62f * 62f),
                invVarCb = 1f / (22f * 22f),
                invVarCr = 1f / (22f * 22f)
            )
        }

        val obsY = sumY / count
        val obsCb = sumCb / count
        val obsCr = sumCr / count

        // Check if observed palm looks plausibly beige/skin-like; if yes give it 80% weight!
        val plausibleSkin = obsCb in 74f..136f && obsCr in 126f..182f
        val obsW = if (plausibleSkin) 0.82f else 0.55f
        val meanY = obsY * obsW + priorY * (1f - obsW)
        val meanCb = obsCb * obsW + priorCb * (1f - obsW)
        val meanCr = obsCr * obsW + priorCr * (1f - obsW)

        val stdY = sqrt((sumY2 / count - obsY * obsY).coerceAtLeast(0f)).coerceIn(32f, 68f)
        val stdCb = sqrt((sumCb2 / count - obsCb * obsCb).coerceAtLeast(0f)).coerceIn(13f, 24f)
        val stdCr = sqrt((sumCr2 / count - obsCr * obsCr).coerceAtLeast(0f)).coerceIn(13f, 24f)

        return AdaptiveBeigeSkinProfile(
            meanY = meanY,
            meanCb = meanCb,
            meanCr = meanCr,
            invVarY = 1f / (stdY * stdY * 1.65f),
            invVarCb = 1f / (stdCb * stdCb * 1.45f),
            invVarCr = 1f / (stdCr * stdCr * 1.45f)
        )
    }

    /**
     * Evaluates smooth `[0..1]` probability that a pixel matches the learned live beige/skin arm tone
     * (combining adaptive palm match + universal beige/skin band so forearm lighting gradients never drop out).
     */
    fun skinBeigeScore(argb: Int, profile: AdaptiveBeigeSkinProfile, scratchYcc: FloatArray): Float {
        argbToYCbCr(argb, scratchYcc)
        val y = scratchYcc[0]
        val cb = scratchYcc[1]
        val cr = scratchYcc[2]
        if (y < 24f || y > 248f) return 0f

        val dy = y - profile.meanY
        val dcb = cb - profile.meanCb
        val dcr = cr - profile.meanCr
        // Chroma (Cb, Cr) carries far higher illumination-invariant weight than luminance Y
        val mahSq = dy * dy * profile.invVarY * 0.28f +
            dcb * dcb * profile.invVarCb * 1.15f +
            dcr * dcr * profile.invVarCr * 1.15f
        val adaptiveScore = exp(-0.5f * mahSq)

        // Broad beige/skin fallback gate (e.g. slightly shaded underside of forearm)
        val inBeigeBand = (cb in 75f..132f) && (cr in 130f..178f) && (cr - cb > 10f)
        return if (inBeigeBand) maxOf(adaptiveScore, 0.58f) else adaptiveScore
    }

    /**
     * Detects the user's real visually observed forearm directly from the 0.6× ARGB frame starting
     * from `(wristU, wristV)` — with ZERO torso-center prior!
     *
     * Recognizes the arm as an elongated, mostly-straight beige/skin shape with organic width
     * variations and slight bends, computes its exact straight PCA direction `(axisU, axisV)` from
     * Elbow/Base -> Wrist, and locates the visual forearm base `(baseU, baseV)`.
     */
    fun detectStraightForearmInImage(
        argbPixels: IntArray,
        width: Int,
        height: Int,
        wristU: Float,
        wristV: Float,
        knuckleMidU: Float,
        knuckleMidV: Float,
        palmSpanNorm: Float,
        prevAxisU: Float = 0f,
        prevAxisV: Float = 0f,
        hasPrevAxis: Boolean = false,
        searchHalfArcDeg: Float = 115f
    ): VisualForearmObservation? {
        if (width < 32 || height < 32 || argbPixels.size < width * height) return null
        if (wristU !in 0.02f..0.98f || wristV !in 0.02f..0.98f) return null

        val palmCenterU = (wristU + knuckleMidU) * 0.5f
        val palmCenterV = (wristV + knuckleMidV) * 0.5f
        val profile = buildPalmBeigeProfile(
            argbPixels = argbPixels,
            width = width,
            height = height,
            palmCenterU = palmCenterU,
            palmCenterV = palmCenterV,
            wristU = wristU,
            wristV = wristV,
            palmRadiusNorm = palmSpanNorm
        )

        // Direction pointing AWAY from fingers (from knuckles -> wrist) defines the nominal center
        var backU = wristU - knuckleMidU
        var backV = wristV - knuckleMidV
        val backLen = sqrt(backU * backU + backV * backV)
        if (backLen > 0.01f) {
            backU /= backLen; backV /= backLen
        } else {
            backU = 0f; backV = 1f
        }
        val baseAngle = kotlin.math.atan2(backV.toDouble(), backU.toDouble()).toFloat()
        // If we already have a locked forearm axis (Elbow -> Wrist), its opposite (-axisU, -axisV) points Wrist -> Elbow!
        val prevBackAngle = if (hasPrevAxis) {
            kotlin.math.atan2((-prevAxisV).toDouble(), (-prevAxisU).toDouble()).toFloat()
        } else {
            baseAngle
        }

        val aspect = width.toFloat() / height.toFloat().coerceAtLeast(1f)
        // Expected forearm half-width in normalized image coordinates scales proportionally with observed palm span
        val halfWidthU = (palmSpanNorm * 0.36f).coerceIn(0.022f, 0.075f)
        val halfWidthV = halfWidthU * aspect

        val scratchYcc = FloatArray(3)
        // Cap tracing strictly to anatomically realistic FOREARM length (~3.0x palm span) so it NEVER creeps into the upper arm!
        val stepLen = (palmSpanNorm * 0.145f).coerceIn(0.013f, 0.021f)
        val maxForearmLenNorm = (palmSpanNorm * 3.15f).coerceIn(0.18f, 0.42f)
        val maxRaySteps = ((maxForearmLenNorm - 0.022f) / stepLen).toInt().coerceIn(10, 20)

        fun scanFan(centerAngle: Float, halfArcDeg: Float, numAngles: Int): Triple<Float, Float, Int> {
            val fanHalfRad = Math.toRadians(halfArcDeg.toDouble()).toFloat()
            var localBestScore = 0f
            var localBestAngle = centerAngle
            var localBestSteps = 0

            for (ai in 0 until numAngles) {
                val frac = (ai.toFloat() / (numAngles - 1)) * 2f - 1f
                val theta = centerAngle + frac * fanHalfRad
                val dirU = cos(theta)
                val dirV = sin(theta)
                val perpU = -dirV
                val perpV = dirU

                var accumScore = 0f
                var consecutiveMiss = 0
                var reachedSteps = 0
                var totalSkinHits = 0

                for (s in 1..maxRaySteps) {
                    val r = 0.022f + s * stepLen
                    val cu = wristU + dirU * r
                    val cv = wristV + dirV * r * aspect * 0.78f
                    if (cu !in 0.01f..0.99f || cv !in 0.01f..0.99f) break

                    // Natural forearm taper from wrist toward elbow (wider near elbow, stops at forearm length)
                    val wScale = 1f + (s.toFloat() / maxRaySteps) * 0.34f
                    val offU = perpU * halfWidthU * wScale
                    val offV = perpV * halfWidthV * wScale * 0.78f

                    val sCenter = sampleScore(argbPixels, width, height, cu, cv, profile, scratchYcc)
                    val sLeft = sampleScore(argbPixels, width, height, cu + offU * 0.55f, cv + offV * 0.55f, profile, scratchYcc)
                    val sRight = sampleScore(argbPixels, width, height, cu - offU * 0.55f, cv - offV * 0.55f, profile, scratchYcc)
                    val interior = sCenter * 0.46f + sLeft * 0.27f + sRight * 0.27f

                    val sOutL = sampleScore(argbPixels, width, height, cu + offU * 1.65f, cv + offV * 1.65f, profile, scratchYcc)
                    val sOutR = sampleScore(argbPixels, width, height, cu - offU * 1.65f, cv - offV * 1.65f, profile, scratchYcc)
                    val exterior = (sOutL + sOutR) * 0.5f

                    val contrastBonus = (interior - exterior * 0.72f).coerceIn(0f, 1f)
                    val stepScore = interior * 0.62f + contrastBonus * 0.38f

                    if (interior >= 0.36f) {
                        accumScore += stepScore * (1f + s * 0.03f)
                        reachedSteps = s
                        totalSkinHits++
                        consecutiveMiss = 0
                    } else {
                        consecutiveMiss++
                        if (consecutiveMiss > 3) break
                    }
                }

                if (totalSkinHits >= 4) {
                    val wristAlign = 1f + 0.08f * cos((theta - baseAngle).toDouble()).toFloat()
                    // Continuity lock: smoothly prefer angles close to previous tracked forearm to prevent sudden jumps!
                    val contBonus = if (hasPrevAxis) {
                        1f + 0.22f * cos((theta - prevBackAngle).toDouble()).toFloat().coerceAtLeast(0f)
                    } else 1f
                    val finalScore = accumScore * wristAlign * contBonus
                    if (finalScore > localBestScore) {
                        localBestScore = finalScore
                        localBestAngle = theta
                        localBestSteps = reachedSteps
                    }
                }
            }
            return Triple(localBestScore, localBestAngle, localBestSteps)
        }

        // Phase 1: Focused local corridor around previous locked forearm first (prevents angular teleports!),
        // automatically expanding to wide 230° sweep if the forearm wasn't found locally!
        var (bestScore, bestAngle, bestReachedSteps) = if (hasPrevAxis) {
            val tightHalf = searchHalfArcDeg.coerceIn(36f, 68f)
            val localRes = scanFan(prevBackAngle, tightHalf, numAngles = 19)
            if (localRes.third >= 4 && localRes.first >= 2.6f) {
                localRes
            } else {
                scanFan(baseAngle, 115f, numAngles = 33)
            }
        } else {
            scanFan(baseAngle, searchHalfArcDeg.coerceIn(55f, 115f), numAngles = 33)
        }

        if (bestReachedSteps < 4 || bestScore < 2.2f) return null

        // Phase 2: Spine Tracking + Cross-Sectional Centroid Recentering + Weighted 2D PCA Straight-Line Fit!
        // Follows the actual forearm shape with organic imperfections, stopping strictly at forearm length!
        val coarseDirU = cos(bestAngle)
        val coarseDirV = sin(bestAngle)
        val perpU = -coarseDirV
        val perpV = coarseDirU

        val maxPts = maxRaySteps * 7
        val ptsU = FloatArray(maxPts)
        val ptsV = FloatArray(maxPts)
        val ptsW = FloatArray(maxPts)
        var nPts = 0

        var curCenterU = wristU
        var curCenterV = wristV
        var farthestDist = 0f
        var farthestU = wristU
        var farthestV = wristV
        var avgWidthSum = 0f
        var widthSamples = 0
        var consecutiveMiss = 0

        for (s in 1..maxRaySteps) {
            val stepDU = coarseDirU * stepLen
            val stepDV = coarseDirV * stepLen * aspect * 0.78f
            val predU = curCenterU + stepDU
            val predV = curCenterV + stepDV
            if (predU !in 0.01f..0.99f || predV !in 0.01f..0.99f) break

            val wScale = 1f + (s.toFloat() / maxRaySteps) * 0.40f
            var sliceSumU = 0f
            var sliceSumV = 0f
            var sliceSumW = 0f
            var minK = 99
            var maxK = -99

            // Scan 7 cross-sectional taps across the forearm width to find exact organic centerline
            for (k in -3..3) {
                val frac = k * 0.42f
                val su = predU + perpU * halfWidthU * wScale * frac
                val sv = predV + perpV * halfWidthV * wScale * 0.78f * frac
                if (su !in 0.005f..0.995f || sv !in 0.005f..0.995f) continue

                val sc = sampleScore(argbPixels, width, height, su, sv, profile, scratchYcc)
                if (sc >= 0.34f) {
                    val weight = sc * sc
                    sliceSumU += su * weight
                    sliceSumV += sv * weight
                    sliceSumW += weight
                    if (k < minK) minK = k
                    if (k > maxK) maxK = k
                    if (nPts < maxPts) {
                        ptsU[nPts] = su
                        ptsV[nPts] = sv
                        ptsW[nPts] = weight
                        nPts++
                    }
                }
            }

            if (sliceSumW > 0.25f) {
                val sliceU = sliceSumU / sliceSumW
                val sliceV = sliceSumV / sliceSumW
                // Smoothly recenter onto the real arm spine (tolerates organic shape variations without drifting off!)
                curCenterU = predU * 0.55f + sliceU * 0.45f
                curCenterV = predV * 0.55f + sliceV * 0.45f

                val dWrist = sqrt((curCenterU - wristU) * (curCenterU - wristU) + (curCenterV - wristV) * (curCenterV - wristV))
                if (dWrist > farthestDist) {
                    farthestDist = dWrist
                    farthestU = curCenterU
                    farthestV = curCenterV
                }
                if (maxK >= minK) {
                    avgWidthSum += ((maxK - minK + 1) * 0.42f * halfWidthU * wScale)
                    widthSamples++
                }
                consecutiveMiss = 0
            } else {
                curCenterU = predU
                curCenterV = predV
                consecutiveMiss++
                if (consecutiveMiss > 3) break
            }
        }

        if (nPts < 10 || farthestDist < 0.065f) return null

        // Weighted 2D PCA on all connected forearm pixels (anchored cleanly with the wrist)
        var meanU = 0f; var meanV = 0f; var totalW = 0f
        for (i in 0 until nPts) {
            meanU += ptsU[i] * ptsW[i]
            meanV += ptsV[i] * ptsW[i]
            totalW += ptsW[i]
        }
        if (totalW < 1e-4f) return null
        meanU /= totalW; meanV /= totalW

        var cxx = 0f; var cxy = 0f; var cyy = 0f
        for (i in 0 until nPts) {
            val du = ptsU[i] - meanU
            val dv = ptsV[i] - meanV
            val w = ptsW[i]
            cxx += w * du * du
            cxy += w * du * dv
            cyy += w * dv * dv
        }
        cxx /= totalW; cxy /= totalW; cyy /= totalW

        // Closed-form eigenvalues & principal eigenvector of 2x2 symmetric covariance matrix
        val trace = cxx + cyy
        val diff = cxx - cyy
        val disc = sqrt((diff * diff * 0.25f + cxy * cxy).coerceAtLeast(0f))
        val lambda1 = trace * 0.5f + disc
        val lambda2 = (trace * 0.5f - disc).coerceAtLeast(1e-6f)
        val linearity = sqrt(lambda1 / lambda2) // Straight elongated arm has aspect ratio >= 2.2!

        if (linearity < 1.65f) return null

        var eigU: Float
        var eigV: Float
        if (abs(cxy) > 1e-7f) {
            eigU = lambda1 - cyy
            eigV = cxy
        } else if (cxx >= cyy) {
            eigU = 1f; eigV = 0f
        } else {
            eigU = 0f; eigV = 1f
        }
        val eLen = sqrt(eigU * eigU + eigV * eigV).coerceAtLeast(1e-5f)
        eigU /= eLen; eigV /= eLen

        // Orient principal axis strictly from Elbow/Base -> Wrist!
        val toWristU = wristU - farthestU
        val toWristV = wristV - farthestV
        if (eigU * toWristU + eigV * toWristV < 0f) {
            eigU = -eigU
            eigV = -eigV
        }

        // Project clean straight forearm base directly back along the PCA axis from the wrist!
        val cleanBaseU = (wristU - eigU * farthestDist).coerceIn(-0.08f, 1.08f)
        val cleanBaseV = (wristV - eigV * farthestDist).coerceIn(-0.08f, 1.12f)
        val avgWidth = if (widthSamples > 0) avgWidthSum / widthSamples else halfWidthU * 2f

        val lenScore = ((farthestDist - 0.06f) / 0.20f).coerceIn(0.25f, 1f)
        val linScore = ((linearity - 1.65f) / 2.6f).coerceIn(0.25f, 1f)
        val densityScore = (bestScore / 10f).coerceIn(0.30f, 1f)
        val confidence = (lenScore * 0.40f + linScore * 0.35f + densityScore * 0.25f).coerceIn(0.20f, 0.96f)

        return VisualForearmObservation(
            baseU = cleanBaseU,
            baseV = cleanBaseV,
            axisU = eigU,
            axisV = eigV,
            lengthNorm = farthestDist,
            widthNorm = avgWidth,
            linearity = linearity,
            confidence = confidence
        )
    }

    private fun sampleScore(
        argbPixels: IntArray,
        width: Int,
        height: Int,
        u: Float,
        v: Float,
        profile: AdaptiveBeigeSkinProfile,
        scratchYcc: FloatArray
    ): Float {
        val px = (u * width).toInt().coerceIn(0, width - 1)
        val py = (v * height).toInt().coerceIn(0, height - 1)
        return skinBeigeScore(argbPixels[py * width + px], profile, scratchYcc)
    }
}

/**
 * Sliding-window + angular-velocity-adaptive 3D arm direction averager with anti-recoil lock!
 *
 * Averages the real visually tracked 3D forearm direction over the recent frame window so the
 * pointer ray follows the user's arm smoothly and dead-straight — and automatically increases
 * damping during fist/pinch closing so selecting a button NEVER jerks the cursor off target!
 */
class ArmDirectionAverager(private val windowSize: Int = 7) {
    private val bufX = FloatArray(windowSize)
    private val bufY = FloatArray(windowSize)
    private val bufZ = FloatArray(windowSize)
    private val bufW = FloatArray(windowSize)
    private var head = 0
    private var count = 0

    var avgX = 0f; private set
    var avgY = 0f; private set
    var avgZ = -1f; private set

    fun reset() {
        head = 0
        count = 0
        avgX = 0f; avgY = 0f; avgZ = -1f
    }

    /**
     * Feeds a new 3D forearm/aim direction `(dx, dy, dz)` with observation confidence `weight`
     * and selection transition factor `selectionTransition` (`[0..1]`, peaks while closing fist/pinch).
     * Returns unit-length averaged direction `[x, y, z]`.
     */
    fun update(
        dx: Float,
        dy: Float,
        dz: Float,
        weight: Float = 1f,
        selectionTransition: Float = 0f,
        outDir: FloatArray = FloatArray(3)
    ): FloatArray {
        val len = sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(1e-5f)
        val nx = dx / len; val ny = dy / len; val nz = dz / len

        if (count == 0) {
            bufX[0] = nx; bufY[0] = ny; bufZ[0] = nz; bufW[0] = weight.coerceAtLeast(0.1f)
            head = 1 % windowSize
            count = 1
            avgX = nx; avgY = ny; avgZ = nz
            outDir[0] = avgX; outDir[1] = avgY; outDir[2] = avgZ
            return outDir
        }

        // Anti-recoil stability: while closing a fist/pinch (selectionTransition > 0), attenuate sudden small twists
        // so the muscular motion of closing your hand NEVER pulls the arm pointer off the target button!
        val effWeight = weight.coerceIn(0.15f, 1.5f) * (1f - selectionTransition.coerceIn(0f, 1f) * 0.72f)
        bufX[head] = nx
        bufY[head] = ny
        bufZ[head] = nz
        bufW[head] = effWeight
        head = (head + 1) % windowSize
        if (count < windowSize) count++

        // Recency-weighted circular sliding-window average (newer frames gently weighted higher, oldest smoothly decayed)
        var sx = 0f; var sy = 0f; var sz = 0f
        for (k in 0 until count) {
            // k = 0 is oldest in window, k = count - 1 is newest
            val idx = (head - count + k + windowSize * 2) % windowSize
            val recency = 0.45f + 0.55f * ((k + 1).toFloat() / count.toFloat())
            val w = bufW[idx] * recency
            sx += bufX[idx] * w
            sy += bufY[idx] * w
            sz += bufZ[idx] * w
        }

        val sLen = sqrt(sx * sx + sy * sy + sz * sz).coerceAtLeast(1e-5f)
        val candX = sx / sLen; val candY = sy / sLen; val candZ = sz / sLen

        // Velocity-adaptive exponential blend: steady when holding still (~1° micro-jitter eliminated),
        // fast follow when deliberately sweeping arm across VR screens!
        val dotPrev = (avgX * candX + avgY * candY + avgZ * candZ).coerceIn(-1f, 1f)
        val angleRad = kotlin.math.acos(dotPrev.toDouble()).toFloat()
        val fastFollow = ((angleRad - 0.015f) / 0.16f).coerceIn(0f, 1f)
        val baseAlpha = (0.28f + fastFollow * 0.56f) * (1f - selectionTransition.coerceIn(0f, 1f) * 0.65f)
        val alpha = baseAlpha.coerceIn(0.08f, 0.86f)

        avgX += (candX - avgX) * alpha
        avgY += (candY - avgY) * alpha
        avgZ += (candZ - avgZ) * alpha
        val aLen = sqrt(avgX * avgX + avgY * avgY + avgZ * avgZ).coerceAtLeast(1e-5f)
        avgX /= aLen; avgY /= aLen; avgZ /= aLen

        outDir[0] = avgX; outDir[1] = avgY; outDir[2] = avgZ
        return outDir
    }
}
