package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val PrismDarkColorScheme = darkColorScheme(
    primary = PrismVioletBright,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF3B1D6E),
    onPrimaryContainer = PrismVioletSoft,
    secondary = PrismCrimson,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFF5A1429),
    onSecondaryContainer = PrismCrimsonBright,
    tertiary = PrismBlueBright,
    onTertiary = Color(0xFF041326),
    tertiaryContainer = Color(0xFF132D5E),
    onTertiaryContainer = Color(0xFFBAE6FD),
    background = ObsidianVoid,
    onBackground = InkPrimary,
    surface = ObsidianSurface,
    onSurface = InkPrimary,
    surfaceVariant = ObsidianCard,
    onSurfaceVariant = InkSecondary,
    surfaceContainerLowest = ObsidianVoid,
    surfaceContainerLow = ObsidianSurface,
    surfaceContainer = ObsidianCard,
    surfaceContainerHigh = ObsidianCardElevated,
    outline = ObsidianBorder,
    outlineVariant = Color(0xFF231D3B),
    error = PrismCrimsonBright,
    onError = Color(0xFF3B0511)
)

val PrismShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(26.dp),
    extraLarge = RoundedCornerShape(32.dp)
)

@Composable
fun PrismVrTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = PrismDarkColorScheme,
        typography = PrismTypography,
        shapes = PrismShapes,
        content = content
    )
}
