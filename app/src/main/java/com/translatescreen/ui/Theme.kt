package com.translatescreen.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

internal enum class ThemeMode { SYSTEM, LIGHT, DARK }

internal object TysSpacing {
    val compact = 4.dp
    val standard = 8.dp
    val section = 16.dp
    val screen = 20.dp
    val wide = 24.dp
}

private val TysShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp), small = RoundedCornerShape(4.dp),
    medium = RoundedCornerShape(8.dp), large = RoundedCornerShape(8.dp), extraLarge = RoundedCornerShape(12.dp)
)
private val TysTypography = Typography()

private val LightColors = lightColorScheme(
    primary = Color(0xFF405F91), onPrimary = Color.White, primaryContainer = Color(0xFFD8E2F8), onPrimaryContainer = Color(0xFF001B3E),
    secondary = Color(0xFF565F71), onSecondary = Color.White, secondaryContainer = Color(0xFFDAE2F9), onSecondaryContainer = Color(0xFF131C2B),
    background = Color(0xFFF7F8FC), onBackground = Color(0xFF191C20), surface = Color(0xFFF7F8FC), onSurface = Color(0xFF191C20),
    surfaceVariant = Color(0xFFE1E2E8), onSurfaceVariant = Color(0xFF44474F), error = Color(0xFFBA1A1A)
)
private val DarkColors = darkColorScheme(
    primary = Color(0xFFADC7FF), onPrimary = Color(0xFF102F60), primaryContainer = Color(0xFF294777), onPrimaryContainer = Color(0xFFD8E2FF),
    secondary = Color(0xFFBEC6DC), onSecondary = Color(0xFF283041), secondaryContainer = Color(0xFF3E4759), onSecondaryContainer = Color(0xFFDAE2F9),
    background = Color(0xFF111318), onBackground = Color(0xFFE2E2E9), surface = Color(0xFF111318), onSurface = Color(0xFFE2E2E9),
    surfaceVariant = Color(0xFF44474F), onSurfaceVariant = Color(0xFFC4C6D0), error = Color(0xFFFFB4AB)
)

@Composable
internal fun TysTheme(mode: ThemeMode, content: @Composable () -> Unit) {
    val dark = when (mode) { ThemeMode.SYSTEM -> isSystemInDarkTheme(); ThemeMode.LIGHT -> false; ThemeMode.DARK -> true }
    MaterialTheme(colorScheme = if (dark) DarkColors else LightColors, typography = TysTypography, shapes = TysShapes, content = content)
}
