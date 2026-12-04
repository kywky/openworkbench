package dev.openworkbench.android

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// User-selected B warm-white/sage day and C deep-indigo night palettes, shared by every screen.
internal val WorkbenchLightColors = lightColorScheme(
    primary = Color(0xFF4D6752), onPrimary = Color.White,
    primaryContainer = Color(0xFFE8EFE2), onPrimaryContainer = Color(0xFF2E4532),
    secondary = Color(0xFF626E5F), onSecondary = Color.White,
    secondaryContainer = Color(0xFFEEF1E8), onSecondaryContainer = Color(0xFF394632),
    tertiary = Color(0xFF8A632A), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFF1D6), onTertiaryContainer = Color(0xFF64481C),
    background = Color(0xFFF7F5EF), onBackground = Color(0xFF2C342D),
    surface = Color(0xFFFFFDF8), onSurface = Color(0xFF2C342D),
    surfaceContainerLowest = Color(0xFFFFFDF8), surfaceContainerLow = Color(0xFFF1F3E9),
    surfaceContainer = Color(0xFFECEFE4), surfaceContainerHigh = Color(0xFFE5EADD),
    surfaceContainerHighest = Color(0xFFDDE4D5), surfaceVariant = Color(0xFFECEFE4),
    onSurfaceVariant = Color(0xFF626E5F), outline = Color(0xFF7B8578), outlineVariant = Color(0xFFDDE3D6),
    error = Color(0xFFA13939), onError = Color.White,
    errorContainer = Color(0xFFFCE9E6), onErrorContainer = Color(0xFF7B2926),
    inverseSurface = Color(0xFF28332D), inverseOnSurface = Color(0xFFF4F6EF), inversePrimary = Color(0xFFB9D2B6),
    surfaceTint = Color(0xFF4D6752), surfaceDim = Color(0xFFE3E7DC), surfaceBright = Color(0xFFFFFDF8),
)

internal val WorkbenchDarkColors = darkColorScheme(
    primary = Color(0xFFA5B4FC), onPrimary = Color(0xFF101C36),
    primaryContainer = Color(0xFF293754), onPrimaryContainer = Color(0xFFE0E7FF),
    secondary = Color(0xFFADBBD1), onSecondary = Color(0xFF1A263C),
    secondaryContainer = Color(0xFF26344D), onSecondaryContainer = Color(0xFFDDE6F5),
    tertiary = Color(0xFFE7C58E), onTertiary = Color(0xFF392D16),
    tertiaryContainer = Color(0xFF3F3425), onTertiaryContainer = Color(0xFFF8E4BA),
    background = Color(0xFF111827), onBackground = Color(0xFFE7EDF6),
    surface = Color(0xFF1C2637), onSurface = Color(0xFFE7EDF6),
    surfaceContainerLowest = Color(0xFF161E2D), surfaceContainerLow = Color(0xFF1C2637),
    surfaceContainer = Color(0xFF222D40), surfaceContainerHigh = Color(0xFF2A364B),
    surfaceContainerHighest = Color(0xFF344158), surfaceVariant = Color(0xFF2A364B),
    onSurfaceVariant = Color(0xFF9EADC1), outline = Color(0xFF7D8FA9), outlineVariant = Color(0xFF344154),
    error = Color(0xFFFFB4B4), onError = Color(0xFF5C1D26),
    errorContainer = Color(0xFF432E36), onErrorContainer = Color(0xFFFFD7D7),
    inverseSurface = Color(0xFFE6ECF5), inverseOnSurface = Color(0xFF202A3B), inversePrimary = Color(0xFF4D5B9A),
    surfaceTint = Color(0xFFA5B4FC), surfaceDim = Color(0xFF111827), surfaceBright = Color(0xFF344158),
)

internal val WorkbenchTypography = Typography(
    headlineLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold, fontSize = 20.sp, lineHeight = 28.sp),
    headlineMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold, fontSize = 18.sp, lineHeight = 26.sp),
    headlineSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, lineHeight = 24.sp),
    titleLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 23.sp),
    titleMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 21.sp),
    titleSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, lineHeight = 20.sp),
    bodyLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 13.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 13.sp, lineHeight = 22.sp),
    bodySmall = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 11.sp, lineHeight = 18.sp),
    labelLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 18.sp),
    labelMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 17.sp),
    labelSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 16.sp),
)

@Composable
@Suppress("UNUSED_PARAMETER")
fun OpenWorkbenchTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false, // Retained for old call sites; fixed B/C palettes are now authoritative.
    mode: AppThemeMode = AppThemeMode.SYSTEM,
    content: @Composable () -> Unit,
) {
    val scheme = if (mode.isDark(darkTheme)) WorkbenchDarkColors else WorkbenchLightColors
    MaterialTheme(
        colorScheme = scheme,
        typography = WorkbenchTypography,
        shapes = Shapes(extraSmall = RoundedCornerShape(8.dp), small = RoundedCornerShape(12.dp), medium = RoundedCornerShape(16.dp), large = RoundedCornerShape(20.dp), extraLarge = RoundedCornerShape(24.dp)),
        content = content,
    )
}
