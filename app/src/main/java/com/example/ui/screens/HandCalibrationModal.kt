package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.TrackingHandSelection
import com.example.data.VrSettings
import com.example.ui.components.PrismGlassCard
import com.example.ui.components.PrismPrimaryButton
import com.example.ui.theme.InkMuted
import com.example.ui.theme.InkPrimary
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.ObsidianCard
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.ObsidianVoid
import com.example.ui.theme.PrismAmber
import com.example.ui.theme.PrismBlueBright
import com.example.ui.theme.PrismCrimson
import com.example.ui.theme.PrismEmerald
import com.example.ui.theme.PrismViolet
import com.example.ui.theme.PrismVioletBright
import com.example.vr.CalibrationTargetStatus
import com.example.vr.HandCalibrationEvaluator
import com.example.vr.HandCalibrationSnapshot
import com.example.vr.HandTargetFeedback
import com.example.vr.HandTrackingFrame
import com.example.vr.TrackedHandPose
import com.example.vr.UltraWideHandTracker
import kotlinx.coroutines.delay
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private val HAND_BONE_PAIRS = arrayOf(
    0 to 1, 1 to 2, 2 to 3, 3 to 4,
    0 to 5, 5 to 6, 6 to 7, 7 to 8,
    0 to 9, 9 to 10, 10 to 11, 11 to 12,
    0 to 13, 13 to 14, 14 to 15, 15 to 16,
    0 to 17, 17 to 18, 18 to 19, 19 to 20,
    5 to 9, 9 to 13, 13 to 17
)

@Composable
fun HandCalibrationModal(
    settings: VrSettings,
    onUpdateSettings: (VrSettings) -> Unit,
    onDismiss: () -> Unit
) {
    BackHandler(onBack = onDismiss)

    val context = LocalContext.current
    var hasCameraPerm by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val permLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPerm = granted
        if (granted) {
            onUpdateSettings(settings.copy(handTrackingEnabled = true))
        }
    }

    val tracker = remember { UltraWideHandTracker(context.applicationContext) }
    val trackerStatus by tracker.statusLabel.collectAsStateWithLifecycle()
    val previewBitmap by tracker.calibrationPreviewBitmap.collectAsStateWithLifecycle()

    var trackingFrame by remember { mutableStateOf(HandTrackingFrame()) }
    var holdProgress by remember { mutableFloatStateOf(0f) }
    var snapshot by remember {
        mutableStateOf(
            HandCalibrationEvaluator.stepEvaluation(
                frame = HandTrackingFrame(),
                selection = settings.trackingHandSelection,
                previousHoldProgress = 0f,
                dtSec = 0.03f
            )
        )
    }

    LaunchedEffect(settings.trackingHandSelection, settings.reverseLandscape) {
        tracker.activeHandSelection = settings.trackingHandSelection
        tracker.reverseLandscape = settings.reverseLandscape
        holdProgress = 0f
    }

    DisposableEffect(hasCameraPerm) {
        if (hasCameraPerm) {
            tracker.activeHandSelection = settings.trackingHandSelection
            tracker.reverseLandscape = settings.reverseLandscape
            tracker.publishCalibrationPreview = true
            tracker.start()
        }
        onDispose {
            tracker.publishCalibrationPreview = false
            tracker.destroy()
        }
    }

    LaunchedEffect(hasCameraPerm, settings.trackingHandSelection) {
        if (!hasCameraPerm) return@LaunchedEffect
        var lastTickNs = System.nanoTime()
        while (true) {
            val nowNs = System.nanoTime()
            val dtSec = ((nowNs - lastTickNs) / 1_000_000_000.0).toFloat().coerceIn(0.01f, 0.1f)
            lastTickNs = nowNs

            val latest = tracker.sampleAtRenderHz(nowNs)
            trackingFrame = latest
            val nextEval = HandCalibrationEvaluator.stepEvaluation(
                frame = latest,
                selection = settings.trackingHandSelection,
                previousHoldProgress = holdProgress,
                dtSec = dtSec
            )
            holdProgress = nextEval.holdProgress
            snapshot = nextEval
            delay(33L)
        }
    }

    val accentColor by animateColorAsState(
        targetValue = when {
            snapshot.isLocked -> PrismEmerald
            snapshot.allTargetsAligned -> Color(0xFF38F2E6)
            else -> PrismVioletBright
        },
        label = "calibrationAccent"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianVoid.copy(alpha = 0.94f))
            .windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 680.dp)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(PrismViolet.copy(alpha = 0.25f))
                            .border(1.dp, Color(0xFF38F2E6).copy(alpha = 0.55f), RoundedCornerShape(12.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.CenterFocusStrong,
                            contentDescription = null,
                            tint = Color(0xFF38F2E6),
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    Column {
                        Text(
                            text = "Calibration & Centrage des Mains",
                            style = MaterialTheme.typography.titleMedium,
                            color = InkPrimary
                        )
                        Text(
                            text = "${trackingFrame.activeLensLabel} • ${trackingFrame.trackingFps} FPS • $trackerStatus",
                            style = MaterialTheme.typography.labelSmall,
                            color = InkSecondary
                        )
                    }
                }

                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("calibration_close_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Fermer la calibration",
                        tint = InkPrimary
                    )
                }
            }

            // Hand mode selector chips (Gauche / Droite / 2 Mains)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TrackingHandSelection.entries.forEach { sel ->
                    val active = settings.trackingHandSelection == sel
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(
                                if (active) Color(0xFF38F2E6).copy(alpha = 0.20f)
                                else ObsidianCard.copy(alpha = 0.72f)
                            )
                            .border(
                                width = if (active) 1.5.dp else 1.dp,
                                color = if (active) Color(0xFF38F2E6) else Color.White.copy(alpha = 0.14f),
                                shape = RoundedCornerShape(14.dp)
                            )
                            .clickable {
                                onUpdateSettings(settings.copy(trackingHandSelection = sel, handTrackingEnabled = true))
                            }
                            .testTag("calibration_hand_mode_${sel.name.lowercase()}"),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = sel.label,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (active) Color.White else InkSecondary
                        )
                    }
                }
            }

            // Live Camera 4:3 Viewfinder + Interactive Reticle & 21-Point Skeleton Overlay
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(4f / 3f)
                    .clip(RoundedCornerShape(22.dp))
                    .background(ObsidianSurface)
                    .border(
                        width = 1.6.dp,
                        brush = Brush.linearGradient(listOf(accentColor, PrismBlueBright)),
                        shape = RoundedCornerShape(22.dp)
                    )
                    .testTag("calibration_viewfinder")
            ) {
                if (!hasCameraPerm) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = Icons.Filled.CameraAlt,
                            contentDescription = null,
                            tint = Color(0xFF38F2E6),
                            modifier = Modifier.size(44.dp)
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = "Autorisez la caméra arrière pour centrer vos mains en direct",
                            style = MaterialTheme.typography.titleSmall,
                            color = InkPrimary
                        )
                        Spacer(modifier = Modifier.height(14.dp))
                        PrismPrimaryButton(
                            text = "Autoriser la caméra",
                            icon = Icons.Filled.CameraAlt,
                            onClick = { permLauncher.launch(Manifest.permission.CAMERA) },
                            testTag = "calibration_grant_camera_button"
                        )
                    }
                } else {
                    val bmp = previewBitmap
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "Flux caméra arrière grand-angle en direct",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(ObsidianVoid),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Initialisation de la caméra 0,6×...",
                                style = MaterialTheme.typography.bodyMedium,
                                color = InkSecondary
                            )
                        }
                    }

                    // Subtle dark vignette for crisp vector readability
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.22f))
                    )

                    Canvas(modifier = Modifier.fillMaxSize()) {
                        drawCalibrationOverlay(
                            snapshot = snapshot,
                            frame = trackingFrame,
                            accentColor = accentColor
                        )
                    }

                    // Top-left live status badge
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(12.dp)
                            .clip(RoundedCornerShape(50))
                            .background(ObsidianVoid.copy(alpha = 0.78f))
                            .border(1.dp, accentColor.copy(alpha = 0.6f), RoundedCornerShape(50))
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(accentColor)
                        )
                        Text(
                            text = if (snapshot.isLocked) "VERROUILLÉ 100%" else "${(snapshot.holdProgress * 100f).roundToInt()}%",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            // Coaching & Distance Feedback Card
            PrismGlassCard(highlighted = snapshot.allTargetsAligned || snapshot.isLocked) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = if (snapshot.isLocked) Icons.Filled.CheckCircle else Icons.Filled.CenterFocusStrong,
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(24.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = snapshot.coachingPromptFr,
                            style = MaterialTheme.typography.titleSmall,
                            color = InkPrimary
                        )
                        Text(
                            text = snapshot.secondaryHintFr,
                            style = MaterialTheme.typography.bodySmall,
                            color = InkSecondary
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                LinearProgressIndicator(
                    progress = { snapshot.holdProgress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(RoundedCornerShape(4.dp)),
                    color = accentColor,
                    trackColor = Color.White.copy(alpha = 0.12f)
                )

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    snapshot.leftFeedback?.let { fb ->
                        HandFeedbackChip(feedback = fb, modifier = Modifier.weight(1f))
                    }
                    snapshot.rightFeedback?.let { fb ->
                        HandFeedbackChip(feedback = fb, modifier = Modifier.weight(1f))
                    }
                }
            }

            // Action Buttons (Reset & Apply)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier
                        .weight(0.9f)
                        .heightIn(min = 52.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(ObsidianCard.copy(alpha = 0.85f))
                        .border(1.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(16.dp))
                        .clickable {
                            holdProgress = 0f
                            snapshot = HandCalibrationEvaluator.stepEvaluation(
                                frame = trackingFrame,
                                selection = settings.trackingHandSelection,
                                previousHoldProgress = 0f,
                                dtSec = 0.03f
                            )
                        }
                        .testTag("calibration_reset_button")
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = null,
                        tint = InkSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Réinitialiser",
                        style = MaterialTheme.typography.labelLarge,
                        color = InkPrimary
                    )
                }

                Box(modifier = Modifier.weight(1.4f)) {
                    PrismPrimaryButton(
                        text = if (snapshot.isLocked) "Valider l'alignement" else "Appliquer",
                        icon = Icons.Filled.CheckCircle,
                        onClick = {
                            onUpdateSettings(
                                settings.copy(
                                    handTrackingEnabled = true,
                                    joyConPositionDepthScale = snapshot.recommendedDepthScale
                                )
                            )
                            onDismiss()
                        },
                        testTag = "calibration_apply_button"
                    )
                }
            }
        }
    }
}

@Composable
private fun HandFeedbackChip(
    feedback: HandTargetFeedback,
    modifier: Modifier = Modifier
) {
    val color = when (feedback.status) {
        CalibrationTargetStatus.ALIGNED -> PrismEmerald
        CalibrationTargetStatus.OFF_CENTER -> Color(0xFF38F2E6)
        CalibrationTargetStatus.TOO_CLOSE, CalibrationTargetStatus.TOO_FAR -> PrismAmber
        CalibrationTargetStatus.MISSING -> InkMuted
    }
    val statusText = when (feedback.status) {
        CalibrationTargetStatus.ALIGNED -> "Centrée • ${feedback.distanceCm} cm"
        CalibrationTargetStatus.OFF_CENTER -> "À centrer • ${feedback.distanceCm} cm"
        CalibrationTargetStatus.TOO_CLOSE -> "Trop proche (${feedback.distanceCm} cm)"
        CalibrationTargetStatus.TOO_FAR -> "Trop loin (${feedback.distanceCm} cm)"
        CalibrationTargetStatus.MISSING -> "Non détectée"
    }

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(ObsidianVoid.copy(alpha = 0.72f))
            .border(1.dp, color.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        Text(
            text = feedback.label,
            style = MaterialTheme.typography.labelMedium,
            color = InkPrimary
        )
        Text(
            text = statusText,
            style = MaterialTheme.typography.labelSmall,
            color = color
        )
    }
}

private fun DrawScope.drawCalibrationOverlay(
    snapshot: HandCalibrationSnapshot,
    frame: HandTrackingFrame,
    accentColor: Color
) {
    val w = size.width
    val h = size.height

    // Subtle viewfinder corner brackets + center hairline
    val corner = 24.dp.toPx()
    val strokeW = 2.5.dp.toPx()
    val margin = 14.dp.toPx()
    val bracketColor = Color.White.copy(alpha = 0.45f)
    val corners = listOf(
        Offset(margin, margin) to Pair(Offset(corner, 0f), Offset(0f, corner)),
        Offset(w - margin, margin) to Pair(Offset(-corner, 0f), Offset(0f, corner)),
        Offset(margin, h - margin) to Pair(Offset(corner, 0f), Offset(0f, -corner)),
        Offset(w - margin, h - margin) to Pair(Offset(-corner, 0f), Offset(0f, -corner))
    )
    corners.forEach { (p, deltas) ->
        drawLine(bracketColor, p, p + deltas.first, strokeWidth = strokeW, cap = StrokeCap.Round)
        drawLine(bracketColor, p, p + deltas.second, strokeWidth = strokeW, cap = StrokeCap.Round)
    }

    // Render target reticles + directional guide arrows
    listOfNotNull(snapshot.leftFeedback, snapshot.rightFeedback).forEach { fb ->
        val tx = fb.targetU * w
        val ty = fb.targetV * h
        val rPx = fb.targetRadius * minOf(w, h)
        val targetColor = when (fb.status) {
            CalibrationTargetStatus.ALIGNED -> PrismEmerald
            CalibrationTargetStatus.TOO_CLOSE, CalibrationTargetStatus.TOO_FAR -> PrismAmber
            CalibrationTargetStatus.OFF_CENTER -> Color(0xFF38F2E6)
            CalibrationTargetStatus.MISSING -> Color.White.copy(alpha = 0.48f)
        }

        // Outer dashed reticle circle
        drawCircle(
            color = targetColor.copy(alpha = 0.85f),
            radius = rPx,
            center = Offset(tx, ty),
            style = Stroke(
                width = 2.2.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f), 0f)
            )
        )

        // Hold lock progress arc right around the target zone
        if (snapshot.holdProgress > 0.01f) {
            drawArc(
                color = accentColor,
                startAngle = -90f,
                sweepAngle = 360f * snapshot.holdProgress,
                useCenter = false,
                topLeft = Offset(tx - rPx - 6.dp.toPx(), ty - rPx - 6.dp.toPx()),
                size = Size((rPx + 6.dp.toPx()) * 2f, (rPx + 6.dp.toPx()) * 2f),
                style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round)
            )
        }

        // Center target crosshair
        drawLine(targetColor.copy(alpha = 0.65f), Offset(tx - 10f, ty), Offset(tx + 10f, ty), 2f)
        drawLine(targetColor.copy(alpha = 0.65f), Offset(tx, ty - 10f), Offset(tx, ty + 10f), 2f)

        // Directional coaching vector & chevron when detected off-center
        if (fb.isPresent && fb.status == CalibrationTargetStatus.OFF_CENTER) {
            val cx = fb.currentU * w
            val cy = fb.currentV * h
            drawLine(
                color = PrismAmber,
                start = Offset(cx, cy),
                end = Offset(tx, ty),
                strokeWidth = 3.dp.toPx(),
                cap = StrokeCap.Round
            )
            val ang = atan2((ty - cy).toDouble(), (tx - cx).toDouble())
            val headLen = 14.dp.toPx()
            val p1 = Offset(
                tx - (headLen * cos(ang - 0.55)).toFloat(),
                ty - (headLen * sin(ang - 0.55)).toFloat()
            )
            val p2 = Offset(
                tx - (headLen * cos(ang + 0.55)).toFloat(),
                ty - (headLen * sin(ang + 0.55)).toFloat()
            )
            val arrowPath = Path().apply {
                moveTo(tx, ty)
                lineTo(p1.x, p1.y)
                moveTo(tx, ty)
                lineTo(p2.x, p2.y)
            }
            drawPath(arrowPath, PrismAmber, style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round))
        }
    }

    // Draw live 21-point normalized skeleton overlay for tracked hands
    drawLiveHandSkeleton(frame.leftHand, Color(0xFF38F2E6))
    drawLiveHandSkeleton(frame.rightHand, PrismVioletBright)
}

private fun DrawScope.drawLiveHandSkeleton(
    pose: TrackedHandPose,
    skeletonColor: Color
) {
    if (!pose.isDetected || pose.visibilityAlpha < 0.35f) return
    val lms = pose.normLandmarks2d
    val w = size.width
    val h = size.height

    if (lms.size >= 42 && (lms[0] > 0.001f || lms[1] > 0.001f)) {
        for ((a, b) in HAND_BONE_PAIRS) {
            val ax = lms[a * 2] * w
            val ay = lms[a * 2 + 1] * h
            val bx = lms[b * 2] * w
            val by = lms[b * 2 + 1] * h
            drawLine(
                color = skeletonColor.copy(alpha = 0.88f),
                start = Offset(ax, ay),
                end = Offset(bx, by),
                strokeWidth = 2.4.dp.toPx(),
                cap = StrokeCap.Round
            )
        }
        for (i in 0 until 21) {
            val jx = lms[i * 2] * w
            val jy = lms[i * 2 + 1] * h
            val isTip = (i == 4 || i == 8 || i == 12 || i == 16 || i == 20)
            drawCircle(
                color = if (isTip) Color.White else skeletonColor,
                radius = if (isTip) 4.5.dp.toPx() else 3.dp.toPx(),
                center = Offset(jx, jy)
            )
        }
    }

    // Live palm centroid marker
    val px = pose.palmU * w
    val py = pose.palmV * h
    drawCircle(
        color = skeletonColor.copy(alpha = 0.35f),
        radius = 12.dp.toPx(),
        center = Offset(px, py)
    )
    drawCircle(
        color = Color.White,
        radius = 5.dp.toPx(),
        center = Offset(px, py)
    )
}
