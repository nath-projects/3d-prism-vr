package com.example.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BackHand
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.HandControlMode
import com.example.data.StreamTelemetry
import com.example.data.TrackingPresetMode
import com.example.data.VrSettings
import com.example.ui.components.PrismGlassCard
import com.example.ui.components.PrismSliderRow
import com.example.ui.components.PrismToggleRow
import com.example.ui.theme.InkMuted
import com.example.ui.theme.InkPrimary
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.ObsidianVoid
import com.example.ui.theme.PrismAmber
import com.example.ui.theme.PrismBlueBright
import com.example.ui.theme.PrismCrimson
import com.example.ui.theme.PrismEmerald
import com.example.ui.theme.PrismViolet
import com.example.ui.theme.PrismVioletBright
import com.example.vr.JoyConStatusSnapshot

@Composable
fun OpticsScreen(
    settings: VrSettings,
    telemetry: StreamTelemetry,
    joyConStatus: JoyConStatusSnapshot,
    onRefreshJoyCons: () -> Unit,
    onRecenterJoyCons: () -> Unit,
    onOpenHandCalibration: () -> Unit,
    onUpdateSettings: (VrSettings) -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .widthIn(max = 680.dp)
                .fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                Column {
                    Text(
                        text = "Optique Cardboard & 120 Hz",
                        style = MaterialTheme.typography.headlineMedium,
                        color = InkPrimary
                    )
                    Text(
                        text = "Calibrez les lentilles stéréoscopiques et le pipeline haute fréquence de votre S23 Ultra.",
                        style = MaterialTheme.typography.bodySmall,
                        color = InkSecondary
                    )
                }
            }

            // Cardboard Dual-Lens Optical Calibration Card
            item {
                PrismGlassCard(highlighted = true) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ViewInAr,
                            contentDescription = null,
                            tint = PrismVioletBright,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = "Calibration Lentilles Cardboard",
                            style = MaterialTheme.typography.titleMedium,
                            color = InkPrimary
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))

                    // Interactive Dual-Lens IPD Visualizer
                    CardboardLensDiagram(
                        ipdMm = settings.ipdMm,
                        barrelDistortion = settings.barrelDistortion,
                        stereoEnabled = settings.stereoEnabled
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    PrismToggleRow(
                        title = "Mode Stéréoscopique Cardboard (SBS)",
                        subtitle = "Double rendu œil gauche / œil droit avec correction optique",
                        checked = settings.stereoEnabled,
                        onCheckedChange = { onUpdateSettings(settings.copy(stereoEnabled = it)) },
                        testTag = "toggle_stereo_mode"
                    )

                    Spacer(modifier = Modifier.height(6.dp))

                    PrismSliderRow(
                        title = "Écart interpupillaire (IPD)",
                        valueText = "${"%.1f".format(settings.ipdMm)} mm",
                        value = settings.ipdMm,
                        valueRange = 54f..74f,
                        onValueChange = { onUpdateSettings(settings.copy(ipdMm = it)) }
                    )

                    PrismSliderRow(
                        title = "Distorsion barillet (k1/k2)",
                        valueText = "${(settings.barrelDistortion * 100).toInt()}%",
                        value = settings.barrelDistortion,
                        valueRange = 0f..0.48f,
                        onValueChange = { onUpdateSettings(settings.copy(barrelDistortion = it)) }
                    )

                    PrismSliderRow(
                        title = "Champ de vision (FOV)",
                        valueText = "${settings.fovDegrees.toInt()}°",
                        value = settings.fovDegrees,
                        valueRange = 65f..106f,
                        onValueChange = { onUpdateSettings(settings.copy(fovDegrees = it)) }
                    )
                }
            }

            // 120Hz Refresh Rate Engine Card
            item {
                PrismGlassCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Speed,
                                contentDescription = null,
                                tint = PrismBlueBright,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = "Moteur 120 Hz & Fluidité",
                                style = MaterialTheme.typography.titleMedium,
                                color = InkPrimary
                            )
                        }
                        Text(
                            text = "Écran : ${telemetry.deviceMaxHz} Hz",
                            style = MaterialTheme.typography.labelSmall,
                            color = PrismEmerald
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        listOf(60 to "Standard", 90 to "Fluide", 120 to "S23 Ultra").forEach { (hz, tag) ->
                            val selected = settings.targetRefreshHz == hz
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(
                                        if (selected) PrismBlueBright.copy(alpha = 0.22f)
                                        else ObsidianVoid.copy(alpha = 0.55f)
                                    )
                                    .border(
                                        width = if (selected) 1.5.dp else 1.dp,
                                        color = if (selected) PrismBlueBright else Color.White.copy(alpha = 0.12f),
                                        shape = RoundedCornerShape(16.dp)
                                    )
                                    .clickable { onUpdateSettings(settings.copy(targetRefreshHz = hz)) }
                                    .testTag("refresh_${hz}hz")
                                    .padding(vertical = 12.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    text = "$hz Hz",
                                    style = MaterialTheme.typography.titleLarge,
                                    color = if (selected) Color.White else InkPrimary
                                )
                                Text(
                                    text = tag,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (selected) PrismBlueBright else InkMuted
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    PrismToggleRow(
                        title = "Télémétrie HUD en VR",
                        subtitle = "Affiche les FPS réels, la latence réseau et le mode actif",
                        checked = settings.showHudTelemetry,
                        onCheckedChange = { onUpdateSettings(settings.copy(showHudTelemetry = it)) },
                        testTag = "toggle_hud_telemetry"
                    )
                }
            }

            // 3DoF 400Hz Head Tracking Card
            item {
                PrismGlassCard {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Sensors,
                            contentDescription = null,
                            tint = PrismCrimson,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = "Suivi de tête 6DoF & Position (400 Hz)",
                            style = MaterialTheme.typography.titleMedium,
                            color = InkPrimary
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))

                    PrismToggleRow(
                        title = "Activer le gyroscope (rotation)",
                        subtitle = "Fusion capteurs haute fréquence pour tourner la tête vers chaque écran",
                        checked = settings.headTrackingEnabled,
                        onCheckedChange = { onUpdateSettings(settings.copy(headTrackingEnabled = it)) },
                        testTag = "toggle_head_tracking"
                    )

                    PrismToggleRow(
                        title = "Déplacement libre dans la pièce (6DoF)",
                        subtitle = "100 % capteurs inertiels 400 Hz (sans caméra) : pas détectés, parallaxe nuque et inclinaisons compensées par gyroscope sans dérive diagonale.",
                        checked = settings.positionalTracking6DoF,
                        onCheckedChange = { onUpdateSettings(settings.copy(positionalTracking6DoF = it)) },
                        testTag = "toggle_6dof_positional"
                    )

                    PrismSliderRow(
                        title = "Sensibilité rotation",
                        valueText = "${"%.2f".format(settings.headSensitivity)}×",
                        value = settings.headSensitivity,
                        valueRange = 0.5f..1.6f,
                        onValueChange = { onUpdateSettings(settings.copy(headSensitivity = it)) }
                    )

                    PrismToggleRow(
                        title = "Verrouiller en paysage inversé (180°)",
                        subtitle = "L'écran reste strictement verrouillé en VR (aucune rotation auto). Activez uniquement si votre Cardboard place le port USB à gauche.",
                        checked = settings.reverseLandscape,
                        onCheckedChange = { onUpdateSettings(settings.copy(reverseLandscape = it)) },
                        testTag = "toggle_reverse_landscape"
                    )

                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Astuce Cardboard : ${stringResource(R.string.vr_recenter_hint)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = PrismVioletBright
                    )
                }
            }

            // Explicit 6-Mode Tracking Selector: Hand & Forearm (L/R/Both) + Joy-Con & Forearm (L/R/Both)
            item {
                val activePreset = settings.activeTrackingPreset
                val handPresets = listOf(
                    TrackingPresetMode.HAND_LEFT,
                    TrackingPresetMode.HAND_RIGHT,
                    TrackingPresetMode.HAND_BOTH
                )
                val joyConPresets = listOf(
                    TrackingPresetMode.JOYCON_LEFT,
                    TrackingPresetMode.JOYCON_RIGHT,
                    TrackingPresetMode.JOYCON_BOTH
                )

                PrismGlassCard(highlighted = true) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.SportsEsports,
                            contentDescription = null,
                            tint = PrismAmber,
                            modifier = Modifier.size(22.dp)
                        )
                        Text(
                            text = "Modes de suivi (6 profils)",
                            style = MaterialTheme.typography.titleMedium,
                            color = InkPrimary
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Suivi mains pures avec rig anatomique intelligent (sans bras) ou positionnement 3D 6DoF des Joy-Con dans l'espace (caméra 0.6× + IMU).",
                        style = MaterialTheme.typography.bodySmall,
                        color = InkSecondary
                    )
                    Spacer(modifier = Modifier.height(12.dp))

                    // Group 1: Pure Smart-Rigged Hand Tracking (Camera)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.BackHand,
                            contentDescription = null,
                            tint = Color(0xFF38F2E6),
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "Hand Tracking 3D (Rig anatomique mains libres)",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color(0xFF38F2E6)
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        handPresets.forEach { preset ->
                            TrackingPresetTile(
                                title = preset.title,
                                subtitle = when (preset) {
                                    TrackingPresetMode.HAND_LEFT -> "Gauche seul"
                                    TrackingPresetMode.HAND_RIGHT -> "Droite seule"
                                    else -> "G + D actifs"
                                },
                                accentColor = Color(0xFF38F2E6),
                                selected = activePreset == preset,
                                onClick = { onUpdateSettings(settings.withTrackingPreset(preset)) },
                                testTag = "optics_preset_${preset.name.lowercase()}",
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    // Group 2: Joy-Con 6DoF Spatial Tracking (1 or 2 Joy-Cons)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.SportsEsports,
                            contentDescription = null,
                            tint = PrismAmber,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "Joy-Con 6DoF Spatial (Position 3D + Gyro)",
                            style = MaterialTheme.typography.labelMedium,
                            color = PrismAmber
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        joyConPresets.forEach { preset ->
                            TrackingPresetTile(
                                title = preset.title,
                                subtitle = when (preset) {
                                    TrackingPresetMode.JOYCON_LEFT -> "1 Joy-Con → G"
                                    TrackingPresetMode.JOYCON_RIGHT -> "1 Joy-Con → D"
                                    else -> "2 Joy-Con G+D"
                                },
                                accentColor = PrismAmber,
                                selected = activePreset == preset,
                                onClick = { onUpdateSettings(settings.withTrackingPreset(preset)) },
                                testTag = "optics_preset_${preset.name.lowercase()}",
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }

            // Ultra-Wide Rear Camera Neural 21-Point 3D Rigged Hand Tracking Card
            item {
                val context = LocalContext.current
                var hasCamPerm by remember {
                    mutableStateOf(
                        ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.CAMERA
                        ) == PackageManager.PERMISSION_GRANTED
                    )
                }
                val permLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission()
                ) { granted ->
                    hasCamPerm = granted
                    if (granted) {
                        onUpdateSettings(settings.copy(handTrackingEnabled = true))
                    }
                }

                PrismGlassCard(highlighted = settings.handControlMode == HandControlMode.HAND_TRACKING) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.BackHand,
                            contentDescription = null,
                            tint = Color(0xFF38F2E6),
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = "Hand Tracking IA 21 pts & Mains 3D",
                            style = MaterialTheme.typography.titleMedium,
                            color = InkPrimary
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))

                    PrismToggleRow(
                        title = "Mains 3D riggées & Pincement précis",
                        subtitle = "Réseau neuronal MediaPipe 21 articulations sur la caméra ultra grand-angle (0,6×) : anime vos mains 3D complètes et permet de déplacer les écrans en pinçant leur bord.",
                        checked = settings.handTrackingEnabled,
                        onCheckedChange = { enabled ->
                            if (enabled && !hasCamPerm) {
                                permLauncher.launch(Manifest.permission.CAMERA)
                            } else {
                                onUpdateSettings(settings.copy(handTrackingEnabled = enabled))
                            }
                        },
                        testTag = "toggle_hand_tracking_optics"
                    )

                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = if (hasCamPerm) {
                            "Caméra grand-angle autorisée • Fournit la position XYZ et la distance réelle des mains"
                        } else {
                            "Autorisation caméra requise à l'activation (dégagez l'objectif arrière sur votre Cardboard)"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (hasCamPerm) PrismEmerald else InkSecondary
                    )

                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xFF38F2E6).copy(alpha = 0.16f))
                            .border(1.2.dp, Color(0xFF38F2E6).copy(alpha = 0.65f), RoundedCornerShape(14.dp))
                            .clickable(onClick = onOpenHandCalibration)
                            .testTag("optics_hand_calibration_button")
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.CenterFocusStrong,
                            contentDescription = null,
                            tint = Color(0xFF38F2E6),
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Calibrer le centrage des mains",
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White
                        )
                    }
                }
            }

            // Hybrid Joy-Con (Gyroscope + Triggers) + Arm Tracking + Camera Position Card
            item {
                val isJoyConArmMode = settings.handControlMode == HandControlMode.JOYCON_ARM_TRACKING
                PrismGlassCard(highlighted = isJoyConArmMode) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.SportsEsports,
                                contentDescription = null,
                                tint = PrismAmber,
                                modifier = Modifier.size(22.dp)
                            )
                            Text(
                                text = "Réglages Joy-Con 6DoF",
                                style = MaterialTheme.typography.titleMedium,
                                color = InkPrimary
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Fusion ultra-fluide : le gyroscope des Joy-Con gère l'orientation 3D (devant/dos/diagonale) et les gâchettes, tandis que le hand tracking caméra calcule la position et la distance exactes.",
                        style = MaterialTheme.typography.bodySmall,
                        color = InkSecondary
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    // Live Left / Right Joy-Con status pills
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        JoyConStatusPill(
                            sideLabel = "Joy-Con Gauche",
                            connected = joyConStatus.leftConnected,
                            hasImu = joyConStatus.leftHasImu,
                            imuHz = joyConStatus.leftImuHz,
                            deviceName = joyConStatus.leftName,
                            modifier = Modifier.weight(1f)
                        )
                        JoyConStatusPill(
                            sideLabel = "Joy-Con Droit",
                            connected = joyConStatus.rightConnected,
                            hasImu = joyConStatus.rightHasImu,
                            imuHz = joyConStatus.rightImuHz,
                            deviceName = joyConStatus.rightName,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(ObsidianVoid.copy(alpha = 0.7f))
                                .border(1.dp, PrismBlueBright.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                                .clickable(onClick = onRefreshJoyCons)
                                .testTag("joycon_detect_button")
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Refresh,
                                contentDescription = null,
                                tint = PrismBlueBright,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Détecter BT",
                                style = MaterialTheme.typography.labelMedium,
                                color = InkPrimary
                            )
                        }

                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(PrismViolet.copy(alpha = 0.25f))
                                .border(1.dp, PrismVioletBright.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
                                .clickable(onClick = onRecenterJoyCons)
                                .testTag("joycon_recenter_button")
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                imageVector = Icons.Filled.CenterFocusStrong,
                                contentDescription = null,
                                tint = PrismVioletBright,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Calibrer Gyro",
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    PrismToggleRow(
                        title = "Activer le mode Joy-Con 6DoF",
                        subtitle = "Appairez vos Joy-Con en Bluetooth sur le S23 Ultra (ou via le Pont PC UDP 9878). Gâchettes ZL/ZR = peindre/saisir, L3/R3/+/- = recentrer.",
                        checked = isJoyConArmMode,
                        onCheckedChange = { enabled ->
                            onUpdateSettings(
                                settings.copy(
                                    handControlMode = if (enabled) HandControlMode.JOYCON_ARM_TRACKING else HandControlMode.HAND_TRACKING,
                                    joyConHybridEnabled = enabled,
                                    handTrackingEnabled = true
                                )
                            )
                        },
                        testTag = "toggle_joycon_hybrid"
                    )

                    if (isJoyConArmMode) {
                        Spacer(modifier = Modifier.height(6.dp))

                        PrismSliderRow(
                            title = "Mix Orientation (Caméra ↔ Gyro Joy-Con)",
                            valueText = "${(settings.joyConOrientationWeight * 100).toInt()}%",
                            value = settings.joyConOrientationWeight,
                            valueRange = 0f..1f,
                            onValueChange = { onUpdateSettings(settings.copy(joyConOrientationWeight = it)) }
                        )

                        PrismSliderRow(
                            title = "Sensibilité Gyroscope Joy-Con",
                            valueText = "${"%.2f".format(settings.joyConGyroSensitivity)}×",
                            value = settings.joyConGyroSensitivity,
                            valueRange = 0.5f..1.8f,
                            onValueChange = { onUpdateSettings(settings.copy(joyConGyroSensitivity = it)) }
                        )

                        PrismSliderRow(
                            title = "Fluidité / Lissage 120 Hz",
                            valueText = "${(settings.joyConSmoothing * 100).toInt()}%",
                            value = settings.joyConSmoothing,
                            valueRange = 0.05f..0.75f,
                            onValueChange = { onUpdateSettings(settings.copy(joyConSmoothing = it)) }
                        )

                        PrismSliderRow(
                            title = "Échelle Distance Caméra (Profondeur Z)",
                            valueText = "${"%.2f".format(settings.joyConPositionDepthScale)}×",
                            value = settings.joyConPositionDepthScale,
                            valueRange = 0.65f..1.50f,
                            onValueChange = { onUpdateSettings(settings.copy(joyConPositionDepthScale = it)) }
                        )

                        PrismToggleRow(
                            title = "Maintenir la main hors champ caméra",
                            subtitle = "Si vous baissez la main hors de la caméra, le Joy-Con continue de tourner et pointer sans disparaître (stick = ajuster la distance).",
                            checked = settings.joyConHoldWhenOutOfView,
                            onCheckedChange = { onUpdateSettings(settings.copy(joyConHoldWhenOutOfView = it)) },
                            testTag = "toggle_joycon_hold_oov"
                        )

                        PrismToggleRow(
                            title = "Inverser Joy-Con Gauche / Droit",
                            subtitle = "Utile si deux clones Bluetooth sont détectés dans l'ordre inverse.",
                            checked = settings.joyConSwapHands,
                            onCheckedChange = { onUpdateSettings(settings.copy(joyConSwapHands = it)) },
                            testTag = "toggle_joycon_swap"
                        )
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(12.dp)) }
        }
    }
}

@Composable
private fun TrackingPresetTile(
    title: String,
    subtitle: String,
    accentColor: Color,
    selected: Boolean,
    onClick: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .heightIn(min = 72.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(
                if (selected) accentColor.copy(alpha = 0.20f)
                else ObsidianVoid.copy(alpha = 0.62f)
            )
            .border(
                width = if (selected) 1.6.dp else 1.dp,
                color = if (selected) accentColor else Color.White.copy(alpha = 0.12f),
                shape = RoundedCornerShape(14.dp)
            )
            .clickable(onClick = onClick)
            .testTag(testTag)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = if (selected) Color.White else InkPrimary,
                maxLines = 1
            )
            if (selected) {
                Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = "Mode actif",
                    tint = accentColor,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
        Text(
            text = subtitle,
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) Color.White.copy(alpha = 0.85f) else InkMuted,
            maxLines = 1
        )
    }
}

@Composable
private fun JoyConStatusPill(
    sideLabel: String,
    connected: Boolean,
    hasImu: Boolean,
    imuHz: Int,
    deviceName: String,
    modifier: Modifier = Modifier
) {
    val accent = when {
        connected && hasImu -> PrismEmerald
        connected -> PrismAmber
        else -> InkMuted
    }
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(ObsidianVoid.copy(alpha = 0.65f))
            .border(
                width = 1.dp,
                color = if (connected) accent.copy(alpha = 0.55f) else Color.White.copy(alpha = 0.1f),
                shape = RoundedCornerShape(14.dp)
            )
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Text(
            text = sideLabel,
            style = MaterialTheme.typography.labelMedium,
            color = InkPrimary
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = when {
                connected && hasImu -> "Gyro actif • ${if (imuHz > 0) "${imuHz}Hz" else "120Hz"}"
                connected -> "Boutons BT • Suivi Optique"
                else -> "En attente Bluetooth"
            },
            style = MaterialTheme.typography.labelSmall,
            color = accent
        )
        if (deviceName.isNotBlank()) {
            Text(
                text = deviceName,
                style = MaterialTheme.typography.labelSmall,
                color = InkSecondary,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun CardboardLensDiagram(
    ipdMm: Float,
    barrelDistortion: Float,
    stereoEnabled: Boolean
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(94.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(ObsidianVoid.copy(alpha = 0.72f))
            .border(1.dp, Color.White.copy(alpha = 0.1f), RoundedCornerShape(16.dp))
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val centerY = h / 2f

            if (!stereoEnabled) {
                drawCircle(
                    brush = Brush.linearGradient(listOf(PrismVioletBright, PrismBlueBright)),
                    radius = h * 0.34f,
                    center = Offset(w / 2f, centerY),
                    style = Stroke(width = 2.5.dp.toPx())
                )
                return@Canvas
            }

            // Center divider
            drawLine(
                color = Color.White.copy(alpha = 0.18f),
                start = Offset(w / 2f, 12.dp.toPx()),
                end = Offset(w / 2f, h - 12.dp.toPx()),
                strokeWidth = 1.5.dp.toPx()
            )

            // Normalized IPD separation
            val normIpd = ((ipdMm - 54f) / 20f).coerceIn(0f, 1f)
            val halfSep = w * (0.19f + normIpd * 0.11f)
            val radius = h * (0.35f - barrelDistortion * 0.16f)

            val leftCenter = Offset(w / 2f - halfSep, centerY)
            val rightCenter = Offset(w / 2f + halfSep, centerY)

            listOf(leftCenter, rightCenter).forEach { c ->
                drawCircle(
                    brush = Brush.radialGradient(
                        listOf(PrismViolet.copy(alpha = 0.28f), Color.Transparent),
                        center = c,
                        radius = radius
                    ),
                    radius = radius,
                    center = c
                )
                drawCircle(
                    brush = Brush.linearGradient(listOf(PrismVioletBright, PrismCrimson, PrismBlueBright)),
                    radius = radius,
                    center = c,
                    style = Stroke(width = 2.dp.toPx())
                )
                drawCircle(
                    color = Color.White.copy(alpha = 0.85f),
                    radius = 3.dp.toPx(),
                    center = c
                )
            }
        }
    }
}
