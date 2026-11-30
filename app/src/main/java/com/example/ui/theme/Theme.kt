package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val DarkStudioColorScheme = darkColorScheme(
    primary = StudioAccentDark,
    onPrimary = Color(0xFF0E0926),
    primaryContainer = Color(0xFF2B2259),
    onPrimaryContainer = Color(0xFFE6E0FF),
    secondary = StudioSuccess,
    onSecondary = StudioSuccessDarkText,
    secondaryContainer = Color(0xFF143829),
    onSecondaryContainer = Color(0xFFA7F5CB),
    tertiary = StudioWarning,
    onTertiary = StudioWarningDarkText,
    tertiaryContainer = Color(0xFF3E290A),
    onTertiaryContainer = Color(0xFFFFDFAA),
    background = StudioBgDark,
    onBackground = StudioTextDark,
    surface = StudioSurfaceDark,
    onSurface = StudioTextDark,
    surfaceVariant = StudioSurfaceRaisedDark,
    onSurfaceVariant = StudioTextMutedDark,
    outline = StudioBorderDark,
    outlineVariant = Color(0xFF232330),
    error = StudioDanger,
    onError = Color(0xFF2E050B)
)

private val LightStudioColorScheme = lightColorScheme(
    primary = StudioAccentLight,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE9E6FF),
    onPrimaryContainer = Color(0xFF1D1357),
    secondary = Color(0xFF138F57),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD5F7E5),
    onSecondaryContainer = Color(0xFF04301B),
    tertiary = Color(0xFFB36B00),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFE7C2),
    onTertiaryContainer = Color(0xFF331D00),
    background = StudioBgLight,
    onBackground = StudioTextLight,
    surface = StudioSurfaceLight,
    onSurface = StudioTextLight,
    surfaceVariant = StudioSurfaceRaisedLight,
    onSurfaceVariant = StudioTextMutedLight,
    outline = StudioBorderLight,
    outlineVariant = Color(0xFFE4E7F2),
    error = Color(0xFFD92B3E),
    onError = Color.White
)

val StudioShapes = Shapes(
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp)
)

enum class ThemePreference {
    SYSTEM,
    DARK,
    LIGHT
}

@Composable
fun SonicForgeTheme(
    preference: ThemePreference = ThemePreference.DARK,
    content: @Composable () -> Unit
) {
    val useDark = when (preference) {
        ThemePreference.SYSTEM -> isSystemInDarkTheme()
        ThemePreference.DARK -> true
        ThemePreference.LIGHT -> false
    }
    val colors = if (useDark) DarkStudioColorScheme else LightStudioColorScheme

    MaterialTheme(
        colorScheme = colors,
        typography = Typography,
        shapes = StudioShapes,
        content = content
    )
}
