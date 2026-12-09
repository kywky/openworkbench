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
    primary = Color(0xFF315BE8), onPrimary = Color.White,
    primaryContainer = Color(0xFFECF1FF), onPrimaryContainer = Color(0xFF315BE8),
    secondary = Color(0xFF647184), onSecondary = Color.White,
    secondaryContainer = Color(0xFFF0F3F8), onSecondaryContainer = Color(0xFF182230),
    tertiary = Color(0xFF27815B), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFEBF6EF), onTertiaryContainer = Color(0xFF226E4D),
    background = Color(0xFFFAFBFD), onBackground = Color(0xFF182230),
    surface = Color.White, onSurface = Color(0xFF182230),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF0F3F8),
    surfaceContainer = Color(0xFFF0F3F8), surfaceContainerHigh = Color(0xFFE7ECF4),
    surfaceContainerHighest = Color(0xFFDFE5EF), surfaceVariant = Color(0xFFF0F3F8),
    onSurfaceVariant = Color(0xFF5D6A7D), outline = Color(0xFF647184), outlineVariant = Color(0xFFE7EBF1),
    error = Color(0xFFAD3D40), onError = Color.White,
    errorContainer = Color(0xFFFFEEEE), onErrorContainer = Color(0xFF8C2D32),
    inverseSurface = Color(0xFF182230), inverseOnSurface = Color(0xFFFAFBFD), inversePrimary = Color(0xFF8DA9FF),
    surfaceTint = Color(0xFF315BE8), surfaceDim = Color(0xFFE7EBF1), surfaceBright = Color.White,
)
internal val WorkbenchDarkColors = darkColorScheme(
    primary = Color(0xFF8DA9FF), onPrimary = Color(0xFF11141B),
    primaryContainer = Color(0xFF243250), onPrimaryContainer = Color(0xFF8DA9FF),
    secondary = Color(0xFFA4AFC0), onSecondary = Color(0xFF11141B),
    secondaryContainer = Color(0xFF202734), onSecondaryContainer = Color(0xFFEDF1F8),
    tertiary = Color(0xFF83D2AA), onTertiary = Color(0xFF11141B),
    tertiaryContainer = Color(0xFF203A30), onTertiaryContainer = Color(0xFF83D2AA),
    background = Color(0xFF11141B), onBackground = Color(0xFFEDF1F8),
    surface = Color(0xFF191E28), onSurface = Color(0xFFEDF1F8),
    surfaceContainerLowest = Color(0xFF191E28), surfaceContainerLow = Color(0xFF202734),
    surfaceContainer = Color(0xFF202734), surfaceContainerHigh = Color(0xFF283140),
    surfaceContainerHighest = Color(0xFF333D4F), surfaceVariant = Color(0xFF202734),
    onSurfaceVariant = Color(0xFFA4AFC0), outline = Color(0xFFA4AFC0), outlineVariant = Color(0xFF2B3341),
    error = Color(0xFFFFB5B7), onError = Color(0xFF401A1D),
    errorContainer = Color(0xFF3D252A), onErrorContainer = Color(0xFFFFB5B7),
    inverseSurface = Color(0xFFEDF1F8), inverseOnSurface = Color(0xFF182230), inversePrimary = Color(0xFF315BE8),
    surfaceTint = Color(0xFF8DA9FF), surfaceDim = Color(0xFF11141B), surfaceBright = Color(0xFF283140),
)

private fun style(size: Float, weight: FontWeight = FontWeight.Normal) = TextStyle(
    fontFamily = FontFamily.SansSerif, fontWeight = weight, fontSize = size.sp, lineHeight = (size * 1.5f).sp,
)
internal val WorkbenchTypography = Typography(
    headlineLarge = style(28f, FontWeight.Bold), headlineMedium = style(24f, FontWeight.Bold), headlineSmall = style(22f, FontWeight.SemiBold),
    titleLarge = style(20f, FontWeight.SemiBold), titleMedium = style(16f, FontWeight.SemiBold), titleSmall = style(15f, FontWeight.Medium),
    bodyLarge = style(15f), bodyMedium = style(15f), bodySmall = style(12f),
    labelLarge = style(14f, FontWeight.Medium), labelMedium = style(12f, FontWeight.Medium), labelSmall = style(12f),
)

@Composable
fun OpenWorkbenchTheme(darkTheme: Boolean = isSystemInDarkTheme(), dynamicColor: Boolean = true,
    mode: AppThemeMode = AppThemeMode.SYSTEM, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val useDarkTheme = mode.isDark(darkTheme)
    val colors = remember(context, useDarkTheme, dynamicColor) {
        if (dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (useDarkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        } else if (useDarkTheme) WorkbenchDarkColors else WorkbenchLightColors
    }
    MaterialTheme(colorScheme = colors,
        typography = WorkbenchTypography,
        shapes = Shapes(extraSmall = RoundedCornerShape(8.dp), small = RoundedCornerShape(10.dp),
            medium = RoundedCornerShape(12.dp), large = RoundedCornerShape(16.dp), extraLarge = RoundedCornerShape(20.dp)), content = content)
}
