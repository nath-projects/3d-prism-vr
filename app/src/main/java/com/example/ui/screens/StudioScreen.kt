package com.example.ui.screens

import androidx.compose.foundation.Image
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.Fireplace
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.RoundedCorner
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.AuroraTheme
import com.example.data.CozySoundMode
import com.example.data.ScreenBorderStyle
import com.example.data.ScreenLayoutMode
import com.example.data.VrEnvironmentMode
import com.example.data.VrLightingPreset
import com.example.data.VrSettings
import com.example.ui.components.FloatingScreenLivePreview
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

@Composable
fun StudioScreen(
    settings: VrSettings,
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
                        text = "Espace VR Cosy & Design",
                        style = MaterialTheme.typography.headlineMedium,
                        color = InkPrimary
                    )
                    Text(
                        text = "Configurez votre bureau architectural chaleureux, vos écrans flottants et l'ambiance sonore.",
                        style = MaterialTheme.typography.bodySmall,
                        color = InkSecondary
                    )
                }
            }

            // Realistic Cozy Architectural Loft Showcase + 3D Environment Picker
            item {
                PrismGlassCard(highlighted = true) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Fireplace,
                            contentDescription = null,
                            tint = PrismAmber,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = "Environnement 3D Réaliste",
                            style = MaterialTheme.typography.titleMedium,
                            color = InkPrimary
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(150.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .border(1.dp, PrismAmber.copy(alpha = 0.35f), RoundedCornerShape(18.dp))
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.img_cozy_loft_1795617067657),
                            contentDescription = "Aperçu du loft cosy PrismVR avec bureau en noyer, cheminée, pluie et écrans flottants",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.verticalGradient(
                                        listOf(Color.Transparent, ObsidianVoid.copy(alpha = 0.78f))
                                    )
                                )
                        )
                        Column(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(12.dp)
                        ) {
                            Text(
                                text = settings.environmentMode.label,
                                style = MaterialTheme.typography.titleMedium,
                                color = Color.White
                            )
                            Text(
                                text = settings.environmentMode.subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White.copy(alpha = 0.82f)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        VrEnvironmentMode.entries.forEach { mode ->
                            val selected = settings.environmentMode == mode
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(
                                        if (selected) PrismAmber.copy(alpha = 0.22f)
                                        else ObsidianVoid.copy(alpha = 0.55f)
                                    )
                                    .border(
                                        width = if (selected) 1.5.dp else 1.dp,
                                        color = if (selected) PrismAmber else Color.White.copy(alpha = 0.12f),
                                        shape = RoundedCornerShape(14.dp)
                                    )
                                    .clickable { onUpdateSettings(settings.copy(environmentMode = mode)) }
                                    .testTag("env_${mode.name.lowercase()}")
                                    .padding(vertical = 10.dp, horizontal = 6.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    text = mode.label,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (selected) Color.White else InkSecondary
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    PrismSliderRow(
                        title = "Chaleur lampes 2700K & cheminée",
                        valueText = "${(settings.cozyWarmth * 100).toInt()}%",
                        value = settings.cozyWarmth,
                        valueRange = 0.15f..1.35f,
                        onValueChange = { onUpdateSettings(settings.copy(cozyWarmth = it)) }
                    )

                    PrismToggleRow(
                        title = "Pluie douce sur la baie vitrée",
                        subtitle = "Gouttelettes animées et reflets aurora sur la grande vitre panoramique",
                        checked = settings.windowRainEnabled,
                        onCheckedChange = { onUpdateSettings(settings.copy(windowRainEnabled = it)) },
                        testTag = "toggle_window_rain"
                    )
                }
            }

            // Studio Lighting Presets, Volumetric Rays & Floating 3D Widgets Card
            item {
                PrismGlassCard {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.WbSunny,
                            contentDescription = null,
                            tint = PrismAmber,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = "Studio Lumière & Widgets 3D",
                            style = MaterialTheme.typography.titleMedium,
                            color = InkPrimary
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Éclairage PBR ACES, rebond lumineux dynamique des écrans sur le bureau et faisceaux volumétriques.",
                        style = MaterialTheme.typography.bodySmall,
                        color = InkSecondary
                    )
                    Spacer(modifier = Modifier.height(12.dp))

                    val presetRows = VrLightingPreset.entries.chunked(2)
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        presetRows.forEach { rowPresets ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                rowPresets.forEach { preset ->
                                    val selected = settings.lightingPreset == preset
                                    val accent = when (preset) {
                                        VrLightingPreset.COZY_HEARTH -> PrismAmber
                                        VrLightingPreset.AURORA_CYBER -> PrismVioletBright
                                        VrLightingPreset.CINEMA_DARK -> PrismBlueBright
                                        VrLightingPreset.GOLDEN_HOUR -> Color(0xFFFF7A3D)
                                    }
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(
                                                if (selected) accent.copy(alpha = 0.22f)
                                                else ObsidianVoid.copy(alpha = 0.55f)
                                            )
                                            .border(
                                                width = if (selected) 1.5.dp else 1.dp,
                                                color = if (selected) accent else Color.White.copy(alpha = 0.12f),
                                                shape = RoundedCornerShape(14.dp)
                                            )
                                            .clickable { onUpdateSettings(settings.copy(lightingPreset = preset)) }
                                            .testTag("lighting_preset_${preset.name.lowercase()}")
                                            .padding(vertical = 10.dp, horizontal = 10.dp),
                                        verticalArrangement = Arrangement.spacedBy(3.dp)
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(10.dp)
                                                    .clip(CircleShape)
                                                    .background(accent)
                                            )
                                            Text(
                                                text = preset.label,
                                                style = MaterialTheme.typography.labelLarge,
                                                color = if (selected) Color.White else InkPrimary
                                            )
                                        }
                                        Text(
                                            text = preset.description,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = InkSecondary
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    PrismToggleRow(
                        title = "Rayons volumétriques & faisceaux",
                        subtitle = "Faisceaux lumineux doux à travers la baie vitrée et les lampes en laiton",
                        checked = settings.volumetricRaysEnabled,
                        onCheckedChange = { onUpdateSettings(settings.copy(volumetricRaysEnabled = it)) },
                        testTag = "toggle_volumetric_rays"
                    )

                    PrismToggleRow(
                        title = "Bureau de 6 Widgets Flottants 3D",
                        subtitle = "Dock applis, horloge, ambiance, Perf 120Hz, studio lumière et chrono dépliables",
                        checked = settings.widgetsVisible,
                        onCheckedChange = { onUpdateSettings(settings.copy(widgetsVisible = it)) },
                        testTag = "toggle_widgets_visible"
                    )
                }
            }

            // Cozy Procedural Audio Ambience Card
            item {
                PrismGlassCard {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.GraphicEq,
                            contentDescription = null,
                            tint = PrismEmerald,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = "Ambiance Sonore Cosy (en VR)",
                            style = MaterialTheme.typography.titleMedium,
                            color = InkPrimary
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        CozySoundMode.entries.forEach { sound ->
                            val selected = settings.cozySoundMode == sound
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(
                                        if (selected) PrismEmerald.copy(alpha = 0.22f)
                                        else ObsidianVoid.copy(alpha = 0.55f)
                                    )
                                    .border(
                                        1.dp,
                                        if (selected) PrismEmerald else Color.White.copy(alpha = 0.12f),
                                        RoundedCornerShape(12.dp)
                                    )
                                    .clickable { onUpdateSettings(settings.copy(cozySoundMode = sound)) }
                                    .testTag("sound_${sound.name.lowercase()}")
                                    .padding(vertical = 10.dp, horizontal = 4.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = sound.label,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (selected) Color.White else InkMuted
                                )
                            }
                        }
                    }

                    if (settings.cozySoundMode != CozySoundMode.OFF) {
                        Spacer(modifier = Modifier.height(10.dp))
                        PrismSliderRow(
                            title = "Volume ambiance sonore",
                            valueText = "${(settings.cozySoundVolume * 100).toInt()}%",
                            value = settings.cozySoundVolume,
                            valueRange = 0.05f..1.0f,
                            onValueChange = { onUpdateSettings(settings.copy(cozySoundVolume = it)) }
                        )
                    }
                }
            }

            // Real-time Animated Floating Screen Preview
            item {
                FloatingScreenLivePreview(settings = settings)
            }

            // Multi-Screen Layout Selector
            item {
                PrismGlassCard {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.DesktopWindows,
                            contentDescription = null,
                            tint = PrismBlueBright,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = "Disposition des écrans flottants",
                            style = MaterialTheme.typography.titleMedium,
                            color = InkPrimary
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        ScreenLayoutMode.entries.forEach { mode ->
                            val selected = settings.layoutMode == mode
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(
                                        if (selected) PrismViolet.copy(alpha = 0.28f)
                                        else ObsidianVoid.copy(alpha = 0.55f)
                                    )
                                    .border(
                                        width = if (selected) 1.5.dp else 1.dp,
                                        brush = if (selected) {
                                            Brush.linearGradient(listOf(PrismVioletBright, PrismCrimson, PrismBlueBright))
                                        } else {
                                            Brush.linearGradient(listOf(Color.White.copy(alpha = 0.12f), Color.White.copy(alpha = 0.12f)))
                                        },
                                        shape = RoundedCornerShape(16.dp)
                                    )
                                    .clickable { onUpdateSettings(settings.copy(layoutMode = mode)) }
                                    .testTag("layout_${mode.name.lowercase()}")
                                    .padding(vertical = 12.dp, horizontal = 8.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    text = "${mode.screenCount}×",
                                    style = MaterialTheme.typography.titleLarge,
                                    color = if (selected) Color.White else PrismBlueBright
                                )
                                Text(
                                    text = mode.label,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = InkPrimary
                                )
                            }
                        }
                    }
                }
            }

            // Rounded Borders & Floating Geometry Controls
            item {
                PrismGlassCard {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.RoundedCorner,
                            contentDescription = null,
                            tint = PrismCrimson,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = "Bordures spéciales & Géométrie",
                            style = MaterialTheme.typography.titleMedium,
                            color = InkPrimary
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))

                    Text(
                        text = "Style de contour d'écran",
                        style = MaterialTheme.typography.labelMedium,
                        color = InkSecondary
                    )
                    Spacer(modifier = Modifier.height(8.dp))

                    val borderRows = ScreenBorderStyle.entries.chunked(3)
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        borderRows.forEach { rowStyles ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                rowStyles.forEach { style ->
                                    val selected = settings.borderStyle == style
                                    val swatchColor = when (style) {
                                        ScreenBorderStyle.PRISM_AURORA -> PrismVioletBright
                                        ScreenBorderStyle.DARK_CHARCOAL -> Color(0xFF2B2E36)
                                        ScreenBorderStyle.BRUSHED_TITANIUM -> Color(0xFF9EA6B5)
                                        ScreenBorderStyle.COZY_AMBER -> PrismAmber
                                        ScreenBorderStyle.FRAMELESS_GLASS -> Color(0xFF6B7B94)
                                    }
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(
                                                if (selected) swatchColor.copy(alpha = 0.24f)
                                                else ObsidianVoid.copy(alpha = 0.55f)
                                            )
                                            .border(
                                                width = if (selected) 1.5.dp else 1.dp,
                                                color = if (selected) swatchColor else Color.White.copy(alpha = 0.12f),
                                                shape = RoundedCornerShape(14.dp)
                                            )
                                            .clickable { onUpdateSettings(settings.copy(borderStyle = style)) }
                                            .testTag("border_style_${style.name.lowercase()}")
                                            .padding(vertical = 10.dp, horizontal = 8.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(5.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(14.dp)
                                                .clip(CircleShape)
                                                .background(swatchColor)
                                                .border(1.dp, Color.White.copy(alpha = 0.35f), CircleShape)
                                        )
                                        Text(
                                            text = style.label,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (selected) Color.White else InkSecondary
                                        )
                                    }
                                }
                                if (rowStyles.size < 3) {
                                    repeat(3 - rowStyles.size) {
                                        Spacer(modifier = Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    PrismSliderRow(
                        title = "Courbure panoramique",
                        valueText = "${(settings.screenCurvature * 100).toInt()}%",
                        value = settings.screenCurvature,
                        valueRange = 0f..1f,
                        onValueChange = { onUpdateSettings(settings.copy(screenCurvature = it)) }
                    )
                    PrismSliderRow(
                        title = "Rayon des coins arrondis",
                        valueText = "${(settings.cornerRadius * 1000).toInt()} px",
                        value = settings.cornerRadius,
                        valueRange = 0.02f..0.18f,
                        onValueChange = { onUpdateSettings(settings.copy(cornerRadius = it)) }
                    )
                    PrismSliderRow(
                        title = "Épaisseur bordure prismatique",
                        valueText = "${"%.1f".format(settings.borderThickness * 1000f)} mm",
                        value = settings.borderThickness,
                        valueRange = 0.006f..0.042f,
                        onValueChange = { onUpdateSettings(settings.copy(borderThickness = it)) }
                    )
                    PrismSliderRow(
                        title = "Halo néon & brillance",
                        valueText = "${(settings.borderGlowIntensity * 100).toInt()}%",
                        value = settings.borderGlowIntensity,
                        valueRange = 0f..1.4f,
                        onValueChange = { onUpdateSettings(settings.copy(borderGlowIntensity = it)) }
                    )
                    PrismSliderRow(
                        title = "Taille des écrans",
                        valueText = "${(settings.screenScale * 100).toInt()}%",
                        value = settings.screenScale,
                        valueRange = 0.65f..1.50f,
                        onValueChange = { onUpdateSettings(settings.copy(screenScale = it)) }
                    )
                    PrismSliderRow(
                        title = "Distance virtuelle",
                        valueText = "${"%.2f".format(settings.screenDistance)} m",
                        value = settings.screenDistance,
                        valueRange = 1.45f..3.80f,
                        onValueChange = { onUpdateSettings(settings.copy(screenDistance = it)) }
                    )
                    PrismToggleRow(
                        title = "Lévitation spatiale douce",
                        subtitle = "Micro-flottement organique des écrans au-dessus du bureau",
                        checked = settings.floatingLevitation,
                        onCheckedChange = { onUpdateSettings(settings.copy(floatingLevitation = it)) },
                        testTag = "toggle_levitation"
                    )
                }
            }

            // Moving Violet / Crimson Red / Blue Aurora Background Controls
            item {
                PrismGlassCard {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.AutoAwesome,
                            contentDescription = null,
                            tint = PrismVioletBright,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = "Ciel Aurora (Violet • Rouge • Bleu)",
                            style = MaterialTheme.typography.titleMedium,
                            color = InkPrimary
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        AuroraTheme.entries.forEach { theme ->
                            val selected = settings.auroraTheme == theme
                            val c1 = Color(theme.primaryRgb[0], theme.primaryRgb[1], theme.primaryRgb[2])
                            val c2 = Color(theme.secondaryRgb[0], theme.secondaryRgb[1], theme.secondaryRgb[2])
                            val c3 = Color(theme.tertiaryRgb[0], theme.tertiaryRgb[1], theme.tertiaryRgb[2])

                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(
                                        if (selected) Color.White.copy(alpha = 0.10f)
                                        else ObsidianVoid.copy(alpha = 0.55f)
                                    )
                                    .border(
                                        width = if (selected) 1.5.dp else 1.dp,
                                        brush = Brush.horizontalGradient(listOf(c1, c2, c3)),
                                        shape = RoundedCornerShape(16.dp)
                                    )
                                    .clickable { onUpdateSettings(settings.copy(auroraTheme = theme)) }
                                    .testTag("aurora_theme_${theme.name.lowercase()}")
                                    .padding(vertical = 10.dp, horizontal = 8.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Box(Modifier.size(10.dp).clip(CircleShape).background(c1))
                                    Box(Modifier.size(10.dp).clip(CircleShape).background(c2))
                                    Box(Modifier.size(10.dp).clip(CircleShape).background(c3))
                                }
                                Text(
                                    text = theme.label,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = InkPrimary
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    PrismSliderRow(
                        title = "Vitesse du flux lumineux",
                        valueText = "${"%.1f".format(settings.auroraSpeed)}×",
                        value = settings.auroraSpeed,
                        valueRange = 0.25f..2.40f,
                        onValueChange = { onUpdateSettings(settings.copy(auroraSpeed = it)) }
                    )
                    PrismSliderRow(
                        title = "Intensité lumineuse",
                        valueText = "${(settings.auroraIntensity * 100).toInt()}%",
                        value = settings.auroraIntensity,
                        valueRange = 0.25f..1.45f,
                        onValueChange = { onUpdateSettings(settings.copy(auroraIntensity = it)) }
                    )
                }
            }

            item { Spacer(modifier = Modifier.height(12.dp)) }
        }
    }
}
