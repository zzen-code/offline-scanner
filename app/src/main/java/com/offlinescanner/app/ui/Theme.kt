package com.offlinescanner.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val LightColors = lightColorScheme(
    primary = Color(0xFF0E5B4A),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFC4EFE1),
    onPrimaryContainer = Color(0xFF002117),
    secondary = Color(0xFF7B5A13),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFE0A8),
    onSecondaryContainer = Color(0xFF281900),
    tertiary = Color(0xFF4D6045),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFCEEBC0),
    onTertiaryContainer = Color(0xFF0B2008),
    error = Color(0xFFBA1A1A),
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    background = Color(0xFFF7F4ED),
    onBackground = Color(0xFF1B1C19),
    surface = Color(0xFFFFFBF5),
    onSurface = Color(0xFF1B1C19),
    surfaceVariant = Color(0xFFDEE5DE),
    onSurfaceVariant = Color(0xFF424943),
    outline = Color(0xFF727971),
    outlineVariant = Color(0xFFC2C9C2),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF89D5BC),
    onPrimary = Color(0xFF00382C),
    primaryContainer = Color(0xFF00513F),
    onPrimaryContainer = Color(0xFFA9F2D8),
    secondary = Color(0xFFE9C06A),
    onSecondary = Color(0xFF412D00),
    secondaryContainer = Color(0xFF5C4300),
    onSecondaryContainer = Color(0xFFFFE0A8),
    tertiary = Color(0xFFB3CDA6),
    onTertiary = Color(0xFF1F361A),
    tertiaryContainer = Color(0xFF354E2E),
    onTertiaryContainer = Color(0xFFCEEBC0),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF111412),
    onBackground = Color(0xFFE2E3DD),
    surface = Color(0xFF171B18),
    onSurface = Color(0xFFE2E3DD),
    surfaceVariant = Color(0xFF424943),
    onSurfaceVariant = Color(0xFFC2C9C2),
    outline = Color(0xFF8C938B),
    outlineVariant = Color(0xFF424943),
)

private val AppShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(26.dp),
)

@Composable
fun OfflineScannerTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        shapes = AppShapes,
        content = content,
    )
}
