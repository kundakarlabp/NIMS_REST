package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp

private val HighDensityLightColorScheme = lightColorScheme(
    primary = HighDensityPrimary,
    onPrimary = HighDensitySurface,
    primaryContainer = HighDensityPrimaryContainer,
    onPrimaryContainer = HighDensityOnPrimaryContainer,
    secondary = HighDensityPrimaryContainer,
    onSecondary = HighDensityOnPrimaryContainer,
    secondaryContainer = HighDensitySurfaceMuted,
    onSecondaryContainer = HighDensityOnSurface,
    tertiary = HighDensitySecondaryInk,
    onTertiary = HighDensitySurface,
    background = HighDensityCanvas,
    onBackground = HighDensityOnSurface,
    surface = HighDensitySurface,
    onSurface = HighDensityOnSurface,
    surfaceVariant = HighDensitySurfaceMuted,
    onSurfaceVariant = HighDensityOnSurfaceVariant,
    outline = HighDensityBorder,
    error = HighDensityError,
    errorContainer = HighDensityErrorContainer,
    onError = HighDensitySurface
)

private val HighDensityShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun HighDensityTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = HighDensityLightColorScheme,
        typography = AppTypography,
        shapes = HighDensityShapes,
        content = content
    )
}

@Composable
fun MyApplicationTheme(
    darkTheme: Boolean = false,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    HighDensityTheme(content = content)
}
