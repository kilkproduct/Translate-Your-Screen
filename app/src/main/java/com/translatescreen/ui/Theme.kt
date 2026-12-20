package com.translatescreen.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal enum class ThemeMode { SYSTEM, LIGHT, DARK }

internal object TysSpacing {
    val compact = 4.dp
    val standard = 8.dp
    val section = 16.dp
    val screen = 20.dp
    val wide = 24.dp
}

/**
 * One documented corner-radius scale for the whole app: 6 / 10 / 16 / 20 / 28.
 * Controls stay compact, cards and large surfaces grow, nothing over-rounds.
 */
private val TysShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

/**
 * Type scale tuned for a utility app: confident semi-bold headings with tight
 * tracking, airy body leading for Chinese/English mixed text, and a wide
 * display step reserved for the language-pair hero on Home.
 */
private val TysTypography = Typography(
    displayMedium = TextStyle(fontSize = 52.sp, lineHeight = 56.sp, fontWeight = FontWeight.Light, letterSpacing = (-1).sp),
    displaySmall = TextStyle(fontSize = 42.sp, lineHeight = 48.sp, fontWeight = FontWeight.Normal, letterSpacing = (-0.5).sp),
    headlineLarge = TextStyle(fontSize = 36.sp, lineHeight = 42.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.5).sp),
    headlineMedium = TextStyle(fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp),
    headlineSmall = TextStyle(fontSize = 25.sp, lineHeight = 32.sp, fontWeight = FontWeight.SemiBold),
    titleLarge = TextStyle(fontSize = 21.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp),
    titleMedium = TextStyle(fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 25.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 22.sp),
    bodySmall = TextStyle(fontSize = 13.sp, lineHeight = 19.sp),
    labelLarge = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
    labelMedium = TextStyle(fontSize = 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.2.sp),
    labelSmall = TextStyle(fontSize = 11.sp, lineHeight = 14.sp, letterSpacing = 0.4.sp),
)

/**
 * "Screen glow" palette: deep teal as the brand color with aqua containers,
 * a warm amber tertiary for attention states, and teal-tinted neutrals so the
 * surface never reads as generic gray.
 */
private val LightColors = lightColorScheme(
    primary = Color(0xFF00696D), onPrimary = Color.White,
    primaryContainer = Color(0xFF9CF1F0), onPrimaryContainer = Color(0xFF002022),
    secondary = Color(0xFF4A6363), onSecondary = Color.White,
    secondaryContainer = Color(0xFFCCE8E7), onSecondaryContainer = Color(0xFF051F1F),
    tertiary = Color(0xFF8B5800), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFDF9A), onTertiaryContainer = Color(0xFF2B1900),
    error = Color(0xFFBA1A1A), onError = Color.White,
    errorContainer = Color(0xFFFFDAD6), onErrorContainer = Color(0xFF410002),
    background = Color(0xFFF4FBFA), onBackground = Color(0xFF191C1C),
    surface = Color(0xFFF4FBFA), onSurface = Color(0xFF191C1C),
    surfaceVariant = Color(0xFFDAE5E4), onSurfaceVariant = Color(0xFF3F4948),
    surfaceContainerLowest = Color(0xFFFFFFFF), surfaceContainerLow = Color(0xFFEEF8F7),
    surfaceContainer = Color(0xFFE6F2F1), surfaceContainerHigh = Color(0xFFDFECEB),
    surfaceContainerHighest = Color(0xFFD9E6E5),
    outline = Color(0xFF6F7978), outlineVariant = Color(0xFFC8D2D1),
    inverseSurface = Color(0xFF2E3131), inverseOnSurface = Color(0xFFEFF1F0),
    inversePrimary = Color(0xFF80D4D6),
)
private val DarkColors = darkColorScheme(
    primary = Color(0xFF80D4D6), onPrimary = Color(0xFF003739),
    primaryContainer = Color(0xFF004F52), onPrimaryContainer = Color(0xFF9CF1F0),
    secondary = Color(0xFFB0CCCB), onSecondary = Color(0xFF1A3534),
    secondaryContainer = Color(0xFF324B4B), onSecondaryContainer = Color(0xFFCCE8E7),
    tertiary = Color(0xFFFFB94F), onTertiary = Color(0xFF472B00),
    tertiaryContainer = Color(0xFF644100), onTertiaryContainer = Color(0xFFFFDF9A),
    error = Color(0xFFFFB4AB), onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A), onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF0F1515), onBackground = Color(0xFFE0EAE9),
    surface = Color(0xFF0F1515), onSurface = Color(0xFFE0EAE9),
    surfaceVariant = Color(0xFF3F4948), onSurfaceVariant = Color(0xFFBEC9C8),
    surfaceContainerLowest = Color(0xFF0A1010), surfaceContainerLow = Color(0xFF121919),
    surfaceContainer = Color(0xFF161E1E), surfaceContainerHigh = Color(0xFF1E2626),
    surfaceContainerHighest = Color(0xFF262E2E),
    outline = Color(0xFF899392), outlineVariant = Color(0xFF3F4948),
    inverseSurface = Color(0xFFE0EAE9), inverseOnSurface = Color(0xFF2E3131),
    inversePrimary = Color(0xFF00696D),
)

@Composable
internal fun TysTheme(mode: ThemeMode, content: @Composable () -> Unit) {
    val dark = when (mode) { ThemeMode.SYSTEM -> isSystemInDarkTheme(); ThemeMode.LIGHT -> false; ThemeMode.DARK -> true }
    MaterialExpressiveTheme(
        colorScheme = if (dark) DarkColors else LightColors,
        typography = TysTypography,
        shapes = TysShapes,
        motionScheme = MotionScheme.expressive(),
        content = content,
    )
}
