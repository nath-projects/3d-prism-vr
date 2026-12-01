package com.example.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.ScreenBorderStyle
import com.example.data.ScreenLayoutMode
import com.example.data.VrSettings
import com.example.ui.theme.InkPrimary
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.ObsidianCard
import com.example.ui.theme.ObsidianVoid
import com.example.ui.theme.PrismBlue
import com.example.ui.theme.PrismBlueBright
import com.example.ui.theme.PrismCrimson
import com.example.ui.theme.PrismViolet
import com.example.ui.theme.PrismVioletBright
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun PrismGlassCard(
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(24.dp)
    val borderBrush = if (highlighted) {
        Brush.linearGradient(
            listOf(
                PrismVioletBright.copy(alpha = 0.85f),
                PrismCrimson.copy(alpha = 0.75f),
                PrismBlueBright.copy(alpha = 0.85f)
            )
        )
    } else {
        Brush.linearGradient(
            listOf(
                Color.White.copy(alpha = 0.14f),
                PrismViolet.copy(alpha = 0.22f),
                PrismBlue.copy(alpha = 0.14f)
            )
        )
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(ObsidianCard.copy(alpha = 0.74f))
            .border(width = if (highlighted) 1.5.dp else 1.dp, brush = borderBrush, shape = shape)
            .padding(18.dp),
        content = content
    )
}

@Composable
fun PrismPrimaryButton(
    text: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    testTag: String = ""
) {
    val shape = RoundedCornerShape(18.dp)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(shape)
            .background(
                Brush.horizontalGradient(
                    colors = listOf(PrismViolet, PrismCrimson, PrismBlue)
                )
            )
            .border(1.dp, Color.White.copy(alpha = 0.28f), shape)
            .clickable(onClick = onClick)
            .then(if (testTag.isNotEmpty()) Modifier.testTag(testTag) else Modifier)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(22.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                color = Color.White
            )
        }
    }
}

@Composable
fun PrismSliderRow(
    title: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = InkPrimary
            )
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelMedium,
                color = PrismBlueBright
            )
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            colors = SliderDefaults.colors(
                thumbColor = Color.White,
                activeTrackColor = PrismVioletBright,
                inactiveTrackColor = Color.White.copy(alpha = 0.14f)
            )
        )
    }
}

@Composable
fun PrismToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    testTag: String = ""
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = InkPrimary
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = InkSecondary
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = if (testTag.isNotEmpty()) Modifier.testTag(testTag) else Modifier,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = PrismViolet,
                uncheckedThumbColor = InkSecondary,
                uncheckedTrackColor = ObsidianVoid
            )
        )
    }
}

/**
 * Interactive real-time Compose Canvas miniature preview of the user's VR floating screens,
 * rounded corners, prismatic neon border, and moving violet/red/blue aurora background.
 */
@Composable
fun FloatingScreenLivePreview(
    settings: VrSettings,
    modifier: Modifier = Modifier
) {
    val transition = rememberInfiniteTransition(label = "mini_preview")
    val animPhase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = (6500f / settings.auroraSpeed.coerceIn(0.3f, 2.5f)).toInt(),
                easing = LinearEasing
            ),
            repeatMode = RepeatMode.Restart
        ),
        label = "mini_phase"
    )

    val theme = settings.auroraTheme
    val c1 = Color(theme.primaryRgb[0], theme.primaryRgb[1], theme.primaryRgb[2])
    val c2 = Color(theme.secondaryRgb[0], theme.secondaryRgb[1], theme.secondaryRgb[2])
    val c3 = Color(theme.tertiaryRgb[0], theme.tertiaryRgb[1], theme.tertiaryRgb[2])

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(176.dp)
            .clip(RoundedCornerShape(22.dp))
            .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(22.dp))
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawRect(ObsidianVoid)

            val w = size.width
            val h = size.height
            val glowAlpha = (0.48f * settings.auroraIntensity).coerceIn(0.15f, 0.7f)

            // Moving aurora glow orbs behind floating monitors
            val o1 = Offset(w * (0.25f + 0.18f * cos(animPhase)), h * (0.42f + 0.22f * sin(animPhase)))
            val o2 = Offset(w * (0.55f + 0.22f * sin(animPhase * 1.1f)), h * (0.55f + 0.20f * cos(animPhase)))
            val o3 = Offset(w * (0.78f + 0.16f * cos(animPhase + 2f)), h * (0.45f + 0.22f * sin(animPhase + 1f)))

            drawCircle(Brush.radialGradient(listOf(c1.copy(alpha = glowAlpha), Color.Transparent), o1, w * 0.45f), w * 0.45f, o1)
            drawCircle(Brush.radialGradient(listOf(c2.copy(alpha = glowAlpha * 0.9f), Color.Transparent), o2, w * 0.42f), w * 0.42f, o2)
            drawCircle(Brush.radialGradient(listOf(c3.copy(alpha = glowAlpha), Color.Transparent), o3, w * 0.46f), w * 0.46f, o3)

            val bob = if (settings.floatingLevitation) sin(animPhase * 2f) * 4.dp.toPx() else 0f
            val cornerPx = (settings.cornerRadius * 160f).dp.toPx().coerceIn(6f, 28f)
            val borderPx = (settings.borderThickness * 140f).dp.toPx().coerceIn(1.5f, 6f)

            val borderBrush = when (settings.borderStyle) {
                ScreenBorderStyle.PRISM_AURORA -> Brush.linearGradient(
                    colors = listOf(c1, c2, c3, c1),
                    start = Offset(w * (0.5f + 0.5f * cos(animPhase)), 0f),
                    end = Offset(w * (0.5f - 0.5f * cos(animPhase)), h)
                )
                ScreenBorderStyle.DARK_CHARCOAL -> Brush.linearGradient(
                    colors = listOf(Color(0xFF2B2E36), Color(0xFF3E424D), Color(0xFF23262D))
                )
                ScreenBorderStyle.BRUSHED_TITANIUM -> Brush.linearGradient(
                    colors = listOf(Color(0xFF7B8394), Color(0xFFD0D6E2), Color(0xFF6B7280))
                )
                ScreenBorderStyle.COZY_AMBER -> Brush.linearGradient(
                    colors = listOf(Color(0xFF9C6B30), Color(0xFFF3BA6B), Color(0xFF8C5A24))
                )
                ScreenBorderStyle.FRAMELESS_GLASS -> Brush.linearGradient(
                    colors = listOf(Color(0xFF566075), Color(0xFF8692AA))
                )
            }
            val effectiveBorderPx = if (settings.borderStyle == ScreenBorderStyle.FRAMELESS_GLASS) {
                (borderPx * 0.35f).coerceAtLeast(1f)
            } else {
                borderPx
            }
            val glowMult = when (settings.borderStyle) {
                ScreenBorderStyle.PRISM_AURORA -> 1.0f
                ScreenBorderStyle.COZY_AMBER -> 0.45f
                ScreenBorderStyle.BRUSHED_TITANIUM -> 0.22f
                ScreenBorderStyle.DARK_CHARCOAL -> 0.08f
                ScreenBorderStyle.FRAMELESS_GLASS -> 0.05f
            }

            fun drawMonitor(cx: Float, cy: Float, mw: Float, mh: Float, alpha: Float = 1f) {
                val topLeft = Offset(cx - mw / 2f, cy - mh / 2f)
                // Soft outer halo
                if (settings.borderGlowIntensity * glowMult > 0.04f) {
                    drawRoundRect(
                        brush = borderBrush,
                        topLeft = Offset(topLeft.x - 4f, topLeft.y - 4f),
                        size = Size(mw + 8f, mh + 8f),
                        cornerRadius = CornerRadius(cornerPx + 4f),
                        alpha = (0.35f * settings.borderGlowIntensity * glowMult * alpha).coerceIn(0f, 0.7f),
                        style = Stroke(width = effectiveBorderPx * 2.4f)
                    )
                }
                // Frosted glass monitor body
                drawRoundRect(
                    color = Color(0xFF100E20).copy(alpha = 0.88f * alpha),
                    topLeft = topLeft,
                    size = Size(mw, mh),
                    cornerRadius = CornerRadius(cornerPx)
                )
                // Inner mini UI lines representing PC desktop
                val padX = mw * 0.12f
                drawRoundRect(
                    color = Color.White.copy(alpha = 0.14f * alpha),
                    topLeft = Offset(topLeft.x + padX, topLeft.y + mh * 0.22f),
                    size = Size(mw * 0.34f, mh * 0.54f),
                    cornerRadius = CornerRadius(cornerPx * 0.45f)
                )
                drawRoundRect(
                    color = c3.copy(alpha = 0.22f * alpha),
                    topLeft = Offset(topLeft.x + mw * 0.52f, topLeft.y + mh * 0.22f),
                    size = Size(mw * 0.36f, mh * 0.54f),
                    cornerRadius = CornerRadius(cornerPx * 0.45f)
                )
                // Styled rounded screen border
                drawRoundRect(
                    brush = borderBrush,
                    topLeft = topLeft,
                    size = Size(mw, mh),
                    cornerRadius = CornerRadius(cornerPx),
                    alpha = alpha,
                    style = Stroke(width = effectiveBorderPx)
                )
            }

            val scaleFactor = (0.78f + settings.screenScale * 0.18f).coerceIn(0.8f, 1.12f)
            when (settings.layoutMode) {
                ScreenLayoutMode.SINGLE_CINEMA -> {
                    drawMonitor(w * 0.5f, h * 0.5f + bob, w * 0.58f * scaleFactor, h * 0.62f * scaleFactor)
                }
                ScreenLayoutMode.DUAL_STUDIO -> {
                    val mw = w * 0.38f * scaleFactor
                    val mh = h * 0.54f * scaleFactor
                    drawMonitor(w * 0.28f, h * 0.50f + bob, mw, mh, 0.94f)
                    drawMonitor(w * 0.72f, h * 0.50f - bob * 0.6f, mw, mh, 0.94f)
                }
                ScreenLayoutMode.TRIPLE_COCKPIT -> {
                    val wingW = w * 0.25f * scaleFactor
                    val wingH = h * 0.46f * scaleFactor
                    drawMonitor(w * 0.17f, h * 0.52f - bob * 0.7f, wingW, wingH, 0.85f)
                    drawMonitor(w * 0.83f, h * 0.52f - bob * 0.7f, wingW, wingH, 0.85f)
                    drawMonitor(w * 0.50f, h * 0.49f + bob, w * 0.40f * scaleFactor, h * 0.58f * scaleFactor, 1f)
                }
            }
        }
    }
}
