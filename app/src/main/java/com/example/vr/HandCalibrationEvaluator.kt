package com.example.vr

import com.example.data.TrackingHandSelection
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

enum class CalibrationTargetStatus {
    MISSING,
    TOO_CLOSE,
    TOO_FAR,
    OFF_CENTER,
    ALIGNED
}

data class HandTargetFeedback(
    val isRightHand: Boolean,
    val label: String,
    val isPresent: Boolean,
    val status: CalibrationTargetStatus,
    val targetU: Float,
    val targetV: Float,
    val targetRadius: Float,
    val currentU: Float,
    val currentV: Float,
    val deltaU: Float,
    val deltaV: Float,
    val distanceCm: Int
)

data class HandCalibrationSnapshot(
    val leftFeedback: HandTargetFeedback?,
    val rightFeedback: HandTargetFeedback?,
    val allTargetsAligned: Boolean,
    val holdProgress: Float,
    val isLocked: Boolean,
    val coachingPromptFr: String,
    val secondaryHintFr: String,
    val recommendedDepthScale: Float
)

/**
 * Pure Kotlin interactive hand-centering & alignment evaluator for the rear 0.6× ultra-wide camera.
 * Checks whether required hand(s) sit centered in the optimal optical sweet spot and accumulates
 * a smooth hold-to-lock alignment progress [0f..1f].
 */
object HandCalibrationEvaluator {

    const val TARGET_RADIUS_SINGLE = 0.115f
    const val TARGET_RADIUS_DUAL = 0.115f
    const val MIN_DEPTH_M = 0.25f
    const val MAX_DEPTH_M = 0.68f
    const val IDEAL_DEPTH_M = 0.45f
    const val HOLD_LOCK_DURATION_SEC = 1.15f

    fun targetCoords(selection: TrackingHandSelection, isRightHand: Boolean): Pair<Float, Float> {
        return when (selection) {
            TrackingHandSelection.LEFT_ONLY -> 0.50f to 0.52f
            TrackingHandSelection.RIGHT_ONLY -> 0.50f to 0.52f
            TrackingHandSelection.BOTH -> if (isRightHand) (0.65f to 0.52f) else (0.35f to 0.52f)
        }
    }

    fun evaluateSingleHand(
        pose: TrackedHandPose,
        isRightHand: Boolean,
        selection: TrackingHandSelection
    ): HandTargetFeedback {
        val (targetU, targetV) = targetCoords(selection, isRightHand)
        val radius = if (selection == TrackingHandSelection.BOTH) TARGET_RADIUS_DUAL else TARGET_RADIUS_SINGLE
        val label = if (isRightHand) "Main droite" else "Main gauche"

        val isPresent = pose.isDetected && pose.visibilityAlpha >= 0.40f
        if (!isPresent) {
            return HandTargetFeedback(
                isRightHand = isRightHand,
                label = label,
                isPresent = false,
                status = CalibrationTargetStatus.MISSING,
                targetU = targetU,
                targetV = targetV,
                targetRadius = radius,
                currentU = targetU,
                currentV = targetV,
                deltaU = 0f,
                deltaV = 0f,
                distanceCm = 0
            )
        }

        val u = pose.palmU.coerceIn(0f, 1f)
        val v = pose.palmV.coerceIn(0f, 1f)
        val deltaU = targetU - u
        val deltaV = targetV - v
        val distUv = hypot(deltaU, deltaV)
        val depthM = (-pose.palmZ).coerceIn(0.10f, 1.50f)
        val depthCm = (depthM * 100f).roundToInt()

        val status = when {
            depthM < MIN_DEPTH_M -> CalibrationTargetStatus.TOO_CLOSE
            depthM > MAX_DEPTH_M -> CalibrationTargetStatus.TOO_FAR
            distUv > radius -> CalibrationTargetStatus.OFF_CENTER
            else -> CalibrationTargetStatus.ALIGNED
        }

        return HandTargetFeedback(
            isRightHand = isRightHand,
            label = label,
            isPresent = true,
            status = status,
            targetU = targetU,
            targetV = targetV,
            targetRadius = radius,
            currentU = u,
            currentV = v,
            deltaU = deltaU,
            deltaV = deltaV,
            distanceCm = depthCm
        )
    }

    fun stepEvaluation(
        frame: HandTrackingFrame,
        selection: TrackingHandSelection,
        previousHoldProgress: Float,
        dtSec: Float
    ): HandCalibrationSnapshot {
        val leftFb = if (selection != TrackingHandSelection.RIGHT_ONLY) {
            evaluateSingleHand(frame.leftHand, isRightHand = false, selection = selection)
        } else {
            null
        }
        val rightFb = if (selection != TrackingHandSelection.LEFT_ONLY) {
            evaluateSingleHand(frame.rightHand, isRightHand = true, selection = selection)
        } else {
            null
        }

        val activeList = listOfNotNull(leftFb, rightFb)
        val allAligned = activeList.isNotEmpty() && activeList.all { it.status == CalibrationTargetStatus.ALIGNED }

        val clampedDt = dtSec.coerceIn(0.001f, 0.25f)
        val nextProgress = if (allAligned) {
            (previousHoldProgress + clampedDt / HOLD_LOCK_DURATION_SEC).coerceIn(0f, 1f)
        } else {
            (previousHoldProgress - clampedDt * 1.6f).coerceIn(0f, 1f)
        }
        val isLocked = nextProgress >= 0.999f

        val (primaryCue, secondaryCue) = buildCoachingMessages(
            selection = selection,
            leftFb = leftFb,
            rightFb = rightFb,
            allAligned = allAligned,
            isLocked = isLocked,
            holdProgress = nextProgress
        )

        var depthSum = 0f
        var depthCount = 0
        if (leftFb != null && leftFb.isPresent && frame.leftHand.palmZ < -0.10f) {
            depthSum += -frame.leftHand.palmZ
            depthCount++
        }
        if (rightFb != null && rightFb.isPresent && frame.rightHand.palmZ < -0.10f) {
            depthSum += -frame.rightHand.palmZ
            depthCount++
        }
        val avgDepthM = if (depthCount > 0) (depthSum / depthCount) else IDEAL_DEPTH_M
        val recScale = (IDEAL_DEPTH_M / avgDepthM.coerceIn(0.24f, 0.72f)).coerceIn(0.75f, 1.35f)

        return HandCalibrationSnapshot(
            leftFeedback = leftFb,
            rightFeedback = rightFb,
            allTargetsAligned = allAligned,
            holdProgress = nextProgress,
            isLocked = isLocked,
            coachingPromptFr = primaryCue,
            secondaryHintFr = secondaryCue,
            recommendedDepthScale = recScale
        )
    }

    private fun buildCoachingMessages(
        selection: TrackingHandSelection,
        leftFb: HandTargetFeedback?,
        rightFb: HandTargetFeedback?,
        allAligned: Boolean,
        isLocked: Boolean,
        holdProgress: Float
    ): Pair<String, String> {
        if (isLocked) {
            return "Alignement verrouillé à 100 % !" to
                "Vos mains sont parfaitement centrées pour le suivi 3D. Validez pour enregistrer."
        }
        if (allAligned) {
            val pct = (holdProgress * 100f).roundToInt().coerceIn(0, 99)
            return "Parfait ! Maintenez vos mains stables ($pct %)" to
                "Gardez la paume détendue face à la caméra ultra grand-angle 0,6×."
        }

        val activeList = listOfNotNull(leftFb, rightFb)
        val missingCount = activeList.count { !it.isPresent }
        if (missingCount > 0) {
            val missingMsg = when {
                selection == TrackingHandSelection.LEFT_ONLY ->
                    "Placez votre main gauche dans le cercle central"
                selection == TrackingHandSelection.RIGHT_ONLY ->
                    "Placez votre main droite dans le cercle central"
                missingCount == 2 ->
                    "Placez vos deux mains devant l'objectif 0,6×"
                leftFb?.isPresent == false ->
                    "Main droite OK • Placez votre main gauche à gauche"
                else ->
                    "Main gauche OK • Placez votre main droite à droite"
            }
            return missingMsg to "Tenez vos mains à ~35–55 cm derrière le téléphone dans une zone éclairée."
        }

        val problem = activeList.firstOrNull { it.status != CalibrationTargetStatus.ALIGNED }
            ?: activeList.first()

        return when (problem.status) {
            CalibrationTargetStatus.TOO_CLOSE ->
                "Reculez légèrement la ${problem.label.lowercase()} (${problem.distanceCm} cm)" to
                    "Distance idéale : 30 à 60 cm de la caméra arrière."
            CalibrationTargetStatus.TOO_FAR ->
                "Approchez la ${problem.label.lowercase()} (${problem.distanceCm} cm)" to
                    "Rapprochez-vous pour un suivi précis des 21 articulations."
            CalibrationTargetStatus.OFF_CENTER -> {
                val horiz = when {
                    problem.deltaU > 0.055f -> "la droite"
                    problem.deltaU < -0.055f -> "la gauche"
                    else -> null
                }
                val vert = when {
                    problem.deltaV > 0.055f -> "le bas"
                    problem.deltaV < -0.055f -> "le haut"
                    else -> null
                }
                val dirText = listOfNotNull(horiz, vert).joinToString(" et ")
                val mainCue = if (dirText.isNotEmpty()) {
                    "Déplacez la ${problem.label.lowercase()} vers $dirText"
                } else {
                    "Centrez la ${problem.label.lowercase()} dans la cible"
                }
                mainCue to "Suivez la flèche guide jusqu'à ce que le cercle devienne émeraude."
            }
            CalibrationTargetStatus.ALIGNED, CalibrationTargetStatus.MISSING ->
                "Ajustez votre position devant la caméra" to "Suivez les cibles affichées à l'écran."
        }
    }
}
