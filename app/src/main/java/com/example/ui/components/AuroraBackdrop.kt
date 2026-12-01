package com.example.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import com.example.data.AuroraTheme
import com.example.ui.theme.ObsidianVoid
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun AuroraBackdrop(
    auroraTheme: AuroraTheme,
    speedMultiplier: Float = 1.0f,
    intensity: Float = 0.9f,
    modifier: Modifier = Modifier
) {
    val transition = rememberInfiniteTransition(label = "aurora_bg")
    val duration = (14000f / speedMultiplier.coerceIn(0.25f, 2.5f)).toInt().coerceIn(4000, 30000)
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = duration, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "aurora_phase"
    )

    val primaryCol = Color(auroraTheme.primaryRgb[0], auroraTheme.primaryRgb[1], auroraTheme.primaryRgb[2])
    val secondaryCol = Color(auroraTheme.secondaryRgb[0], auroraTheme.secondaryRgb[1], auroraTheme.secondaryRgb[2])
    val tertiaryCol = Color(auroraTheme.tertiaryRgb[0], auroraTheme.tertiaryRgb[1], auroraTheme.tertiaryRgb[2])
    val alphaScale = (0.34f * intensity).coerceIn(0.12f, 0.55f)

    Canvas(modifier = modifier.fillMaxSize()) {
        drawRect(color = ObsidianVoid)

        val w = size.width
        val h = size.height

        // Orbiting Violet Aura
        val c1 = Offset(
            x = w * (0.28f + 0.22f * cos(phase)),
            y = h * (0.22f + 0.14f * sin(phase * 1.1f))
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(primaryCol.copy(alpha = alphaScale), Color.Transparent),
                center = c1,
                radius = w * 0.85f
            ),
            radius = w * 0.85f,
            center = c1
        )

        // Orbiting Crimson Red Aura
        val c2 = Offset(
            x = w * (0.76f + 0.18f * sin(phase * 0.9f + 1.2f)),
            y = h * (0.44f + 0.16f * cos(phase * 0.8f))
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(secondaryCol.copy(alpha = alphaScale * 0.9f), Color.Transparent),
                center = c2,
                radius = w * 0.78f
            ),
            radius = w * 0.78f,
            center = c2
        )

        // Orbiting Electric Blue Aura
        val c3 = Offset(
            x = w * (0.45f + 0.28f * cos(phase * 0.7f + 2.6f)),
            y = h * (0.78f + 0.12f * sin(phase * 1.2f + 0.8f))
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(tertiaryCol.copy(alpha = alphaScale * 0.95f), Color.Transparent),
                center = c3,
                radius = w * 0.88f
            ),
            radius = w * 0.88f,
            center = c3
        )
    }
}
