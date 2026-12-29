package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val TuneLineLightColorScheme = lightColorScheme(
    primary = PopCoral,
    onPrimary = Color.White,
    primaryContainer = PopCoralContainer,
    onPrimaryContainer = PopCoralDark,
    secondary = PopBlue,
    onSecondary = Color.White,
    secondaryContainer = PopBlueContainer,
    onSecondaryContainer = PopBlueDark,
    tertiary = Era2020s,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFEDE9FE),
    onTertiaryContainer = Color(0xFF4C1D95),
    background = PopBackground,
    onBackground = PopInkPrimary,
    surface = PopSurface,
    onSurface = PopInkPrimary,
    surfaceVariant = PopSurfaceVariant,
    onSurfaceVariant = PopInkSecondary,
    outline = PopOutline,
    outlineVariant = Color(0xFFE9ECF5),
    error = Color(0xFFDC2626),
    onError = Color.White,
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF991B1B)
)

val TuneLineShapes = Shapes(
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(30.dp)
)

@Composable
fun TuneLineTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = TuneLineLightColorScheme,
        typography = Typography,
        shapes = TuneLineShapes,
        content = content
    )
}
