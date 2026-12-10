package dev.openworkbench.android

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Stable day/night fallback for devices without Material You dynamic colors.
internal val WorkbenchLightColors = lightColorScheme(
    primary = Color(0xFF52624E), onPrimary = Color.White,
    primaryContainer = Color(0xFFE0E8D9), onPrimaryContainer = Color(0xFF34432F),
    secondary = Color(0xFF62645C), onSecondary = Color.White,
    secondaryContainer = Color(0xFFEEE8DD), onSecondaryContainer = Color(0xFF2E302B),
    tertiary = Color(0xFF805B3C), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFF2E3D2), onTertiaryContainer = Color(0xFF624328),
    background = Color(0xFFF5F1E8), onBackground = Color(0xFF2E302B),
    surface = Color(0xFFFAF7F0), onSurface = Color(0xFF2E302B),
    surfaceContainerLowest = Color(0xFFFCF9F3), surfaceContainerLow = Color(0xFFF0EBE1),
    surfaceContainer = Color(0xFFEEE8DD), surfaceContainerHigh = Color(0xFFE7E1D5),
    surfaceContainerHighest = Color(0xFFE0D9CC), surfaceVariant = Color(0xFFEEE8DD),
    onSurfaceVariant = Color(0xFF62645C), outline = Color(0xFF7B7D72), outlineVariant = Color(0xFFD5CEC1),
    error = Color(0xFFAD3D40), onError = Color.White,
    errorContainer = Color(0xFFFFEEEE), onErrorContainer = Color(0xFF8C2D32),
    inverseSurface = Color(0xFF2E302B), inverseOnSurface = Color(0xFFF5F1E8), inversePrimary = Color(0xFFB8CAB0),
    surfaceTint = Color(0xFF52624E), surfaceDim = Color(0xFFE0D9CC), surfaceBright = Color(0xFFFCF9F3),
)
internal val WorkbenchDarkColors = darkColorScheme(
    primary = Color(0xFFB8CAB0), onPrimary = Color(0xFF253020),
    primaryContainer = Color(0xFF394734), onPrimaryContainer = Color(0xFFD9E8D0),
    secondary = Color(0xFFB7B9AD), onSecondary = Color(0xFF253020),
    secondaryContainer = Color(0xFF30362F), onSecondaryContainer = Color(0xFFE8E5DD),
    tertiary = Color(0xFFDFC0A1), onTertiary = Color(0xFF392A1B),
    tertiaryContainer = Color(0xFF4B3623), onTertiaryContainer = Color(0xFFF2DBC4),
    background = Color(0xFF1D211E), onBackground = Color(0xFFE8E5DD),
    surface = Color(0xFF262B26), onSurface = Color(0xFFE8E5DD),
    surfaceContainerLowest = Color(0xFF202520), surfaceContainerLow = Color(0xFF2B312B),
    surfaceContainer = Color(0xFF30362F), surfaceContainerHigh = Color(0xFF363D35),
    surfaceContainerHighest = Color(0xFF3D443B), surfaceVariant = Color(0xFF30362F),
    onSurfaceVariant = Color(0xFFB7B9AD), outline = Color(0xFF93988A), outlineVariant = Color(0xFF464C43),
    error = Color(0xFFFFB5B7), onError = Color(0xFF401A1D),
    errorContainer = Color(0xFF3D252A), onErrorContainer = Color(0xFFFFB5B7),
    inverseSurface = Color(0xFFE8E5DD), inverseOnSurface = Color(0xFF2E302B), inversePrimary = Color(0xFF52624E),
    surfaceTint = Color(0xFFB8CAB0), surfaceDim = Color(0xFF1D211E), surfaceBright = Color(0xFF363D35),
)

/** Wallpaper accents retain their paired content colors; paper and ink stay stable. */
internal fun paperColorScheme(accents: ColorScheme, dark: Boolean): ColorScheme {
    val paper = if (dark) WorkbenchDarkColors else WorkbenchLightColors
    return accents.copy(
        background = paper.background, onBackground = paper.onBackground,
        secondaryContainer = paper.secondaryContainer, onSecondaryContainer = paper.onSecondaryContainer,
        surface = paper.surface, onSurface = paper.onSurface,
        surfaceVariant = paper.surfaceVariant, onSurfaceVariant = paper.onSurfaceVariant,
        surfaceContainerLowest = paper.surfaceContainerLowest, surfaceContainerLow = paper.surfaceContainerLow,
        surfaceContainer = paper.surfaceContainer, surfaceContainerHigh = paper.surfaceContainerHigh,
        surfaceContainerHighest = paper.surfaceContainerHighest,
        surfaceDim = paper.surfaceDim, surfaceBright = paper.surfaceBright,
        outline = paper.outline, outlineVariant = paper.outlineVariant,
        inverseSurface = paper.inverseSurface, inverseOnSurface = paper.inverseOnSurface,
    )
}

private fun style(size: Float, weight: FontWeight = FontWeight.Normal, line: Float = size * 1.5f) = TextStyle(
    fontFamily = FontFamily.SansSerif, fontWeight = weight, fontSize = size.sp, lineHeight = line.sp,
)
internal val WorkbenchTypography = Typography(
    headlineLarge = style(30f, FontWeight.SemiBold, 40f), headlineMedium = style(28f, FontWeight.SemiBold, 38f), headlineSmall = style(24f, FontWeight.SemiBold, 34f),
    titleLarge = style(21f, FontWeight.SemiBold, 30f), titleMedium = style(17f, FontWeight.SemiBold, 26f), titleSmall = style(16f, FontWeight.Medium, 24f),
    bodyLarge = style(17f, line = 28f), bodyMedium = style(16f, line = 26f), bodySmall = style(13f, line = 20f),
    labelLarge = style(14f, FontWeight.Medium, 22f), labelMedium = style(13f, FontWeight.Medium, 20f), labelSmall = style(13f, line = 20f),
)

@Composable
fun OpenWorkbenchTheme(darkTheme: Boolean = isSystemInDarkTheme(), dynamicColor: Boolean = true,
    mode: AppThemeMode = AppThemeMode.SYSTEM, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val useDarkTheme = mode.isDark(darkTheme)
    val colors = remember(context, useDarkTheme, dynamicColor) {
        if (dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            paperColorScheme(if (useDarkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context), useDarkTheme)
        } else if (useDarkTheme) WorkbenchDarkColors else WorkbenchLightColors
    }
    MaterialTheme(colorScheme = colors,
        typography = WorkbenchTypography,
        shapes = Shapes(extraSmall = RoundedCornerShape(8.dp), small = RoundedCornerShape(10.dp),
            medium = RoundedCornerShape(12.dp), large = RoundedCornerShape(16.dp), extraLarge = RoundedCornerShape(20.dp)), content = content)
}
