package dev.openworkbench.android

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// Neutral backgrounds/text and one neutral primary action. Semantic meaning is expressed in words,
// not red/green fills. Night-mode functionality remains unchanged.
internal val WorkbenchLightColors = lightColorScheme(
    primary = Color(0xFF171717), onPrimary = Color.White,
    primaryContainer = Color(0xFFF5F5F5), onPrimaryContainer = Color(0xFF171717),
    secondary = Color(0xFF525252), onSecondary = Color.White,
    secondaryContainer = Color(0xFFF5F5F5), onSecondaryContainer = Color(0xFF525252),
    tertiary = Color(0xFF525252), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFF5F5F5), onTertiaryContainer = Color(0xFF171717),
    background = Color(0xFFFAFAFA), onBackground = Color(0xFF171717),
    surface = Color.White, onSurface = Color(0xFF171717),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF5F5F5),
    surfaceContainer = Color(0xFFF5F5F5), surfaceContainerHigh = Color(0xFFEDEDED),
    surfaceContainerHighest = Color(0xFFE5E5E5), surfaceVariant = Color(0xFFF5F5F5),
    onSurfaceVariant = Color(0xFF666666), outline = Color(0xFF737373), outlineVariant = Color(0xFFE5E5E5),
    error = Color(0xFF404040), onError = Color.White,
    errorContainer = Color(0xFFF5F5F5), onErrorContainer = Color(0xFF171717),
    inverseSurface = Color(0xFF171717), inverseOnSurface = Color(0xFFFAFAFA), inversePrimary = Color(0xFFF5F5F5),
    surfaceTint = Color(0xFF171717), surfaceDim = Color(0xFFEDEDED), surfaceBright = Color.White,
)
internal val WorkbenchDarkColors = darkColorScheme(
    primary = Color(0xFFF5F5F5), onPrimary = Color(0xFF171717),
    primaryContainer = Color(0xFF262626), onPrimaryContainer = Color(0xFFF5F5F5),
    secondary = Color(0xFFD4D4D4), onSecondary = Color(0xFF171717),
    secondaryContainer = Color(0xFF262626), onSecondaryContainer = Color(0xFFD4D4D4),
    tertiary = Color(0xFFD4D4D4), onTertiary = Color(0xFF171717),
    tertiaryContainer = Color(0xFF262626), onTertiaryContainer = Color(0xFFF5F5F5),
    background = Color(0xFF101010), onBackground = Color(0xFFF5F5F5),
    surface = Color(0xFF181818), onSurface = Color(0xFFF5F5F5),
    surfaceContainerLowest = Color(0xFF181818), surfaceContainerLow = Color(0xFF202020),
    surfaceContainer = Color(0xFF262626), surfaceContainerHigh = Color(0xFF303030),
    surfaceContainerHighest = Color(0xFF383838), surfaceVariant = Color(0xFF262626),
    onSurfaceVariant = Color(0xFFA3A3A3), outline = Color(0xFFA3A3A3), outlineVariant = Color(0xFF383838),
    error = Color(0xFFD4D4D4), onError = Color(0xFF171717),
    errorContainer = Color(0xFF262626), onErrorContainer = Color(0xFFF5F5F5),
    inverseSurface = Color(0xFFF5F5F5), inverseOnSurface = Color(0xFF171717), inversePrimary = Color(0xFF171717),
    surfaceTint = Color(0xFFF5F5F5), surfaceDim = Color(0xFF101010), surfaceBright = Color(0xFF303030),
)

private fun style(size: Float, weight: FontWeight = FontWeight.Normal) = TextStyle(
    fontFamily = FontFamily.SansSerif, fontWeight = weight, fontSize = size.sp, lineHeight = (size * 1.5f).sp,
)
internal val WorkbenchTypography = Typography(
    headlineLarge = style(20f, FontWeight.Bold), headlineMedium = style(20f, FontWeight.Bold), headlineSmall = style(20f, FontWeight.Bold),
    titleLarge = style(20f, FontWeight.Bold), titleMedium = style(15f, FontWeight.Medium), titleSmall = style(15f, FontWeight.Medium),
    bodyLarge = style(15f), bodyMedium = style(15f), bodySmall = style(12f),
    labelLarge = style(15f, FontWeight.Medium), labelMedium = style(12f), labelSmall = style(12f),
)

@Composable
@Suppress("UNUSED_PARAMETER")
fun OpenWorkbenchTheme(darkTheme: Boolean = isSystemInDarkTheme(), dynamicColor: Boolean = false,
    mode: AppThemeMode = AppThemeMode.SYSTEM, content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (mode.isDark(darkTheme)) WorkbenchDarkColors else WorkbenchLightColors,
        typography = WorkbenchTypography,
        shapes = Shapes(UiDesign.shape, UiDesign.shape, UiDesign.shape, UiDesign.shape, UiDesign.shape), content = content)
}
