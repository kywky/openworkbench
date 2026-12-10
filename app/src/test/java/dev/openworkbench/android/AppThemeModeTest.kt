package dev.openworkbench.android

import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Color
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Test
import kotlin.test.*

class AppThemeModeTest {
    @Test fun systemFollowsDeviceAndExplicitModesOverrideIt() {
        assertFalse(AppThemeMode.SYSTEM.isDark(false)); assertTrue(AppThemeMode.SYSTEM.isDark(true))
        assertFalse(AppThemeMode.LIGHT.isDark(true)); assertFalse(AppThemeMode.LIGHT.isDark(false))
        assertTrue(AppThemeMode.DARK.isDark(false)); assertTrue(AppThemeMode.DARK.isDark(true))
    }
    @Test fun oldPreferencesDefaultToSystemAndAllModesPersist() {
        assertEquals(AppThemeMode.SYSTEM, Json.decodeFromString<AppPreferences>("{}").themeMode)
        for (mode in AppThemeMode.entries) {
            val prefs = AppPreferences(themeMode = mode)
            assertEquals(prefs, Json.decodeFromString<AppPreferences>(Json.encodeToString(prefs)))
        }
    }
    @Test fun appearanceDoesNotChangeModelKeyHistoryOrPrivateScopes() {
        val channel = ModelChannel("fixture", "Fixture", "https://fixture.invalid/v1", listOf(ModelPreset("model")))
        val saved = StoredState(channels = listOf(channel), activeConversationId = "a", conversations = listOf(
            ConversationRecord("a", selection = ModelSelection("fixture", "model"))),
            messages = listOf(ChatLine("m", "user", "Fixture", conversationId = "a")),
            privateAuthorizations = listOf(PrivateAuthorization(11, "fixture-scope", 7)))
        val keys = Credentials(channelCredentials = mapOf("fixture" to ChannelCredential("fixture-key", "fixture-profile")))
        val before = AssistantStatePolicy.project(saved, keys)
        val after = AssistantStatePolicy.project(saved.copy(preferences = saved.preferences.copy(themeMode = AppThemeMode.DARK)), keys)
        assertEquals(before.credentials, after.credentials)
        assertEquals(before.state.messages, after.state.messages)
        assertEquals(before.state.privateAuthorizations, after.state.privateAuthorizations)
        assertEquals(before.state.preferences.model, after.state.preferences.model)
        assertEquals(AppThemeMode.DARK, after.state.preferences.themeMode)
    }
    @Test fun fallbackThemesKeepTextReadableAcrossSurfaceRoles() {
        assertTrue(WorkbenchLightColors.background.luminance() > WorkbenchDarkColors.background.luminance())
        for (colors in listOf(WorkbenchLightColors, WorkbenchDarkColors)) {
            val pairs = listOf(
                colors.onBackground to colors.background,
                colors.onSurface to colors.surface,
                colors.onSurface to colors.surfaceContainer,
                colors.onSurface to colors.surfaceContainerHigh,
                colors.onSurfaceVariant to colors.background,
                colors.onSurfaceVariant to colors.surface,
                colors.onSurfaceVariant to colors.surfaceContainerLow,
                colors.onSurfaceVariant to colors.surfaceContainer,
                colors.onSecondaryContainer to colors.secondaryContainer,
                colors.onPrimary to colors.primary,
                colors.onPrimaryContainer to colors.primaryContainer,
                colors.onErrorContainer to colors.errorContainer,
            )
            for ((foreground, background) in pairs) {
                val first = foreground.luminance()
                val second = background.luminance()
                val contrast = (maxOf(first, second) + 0.05f) / (minOf(first, second) + 0.05f)
                assertTrue(contrast >= 4.5f, "Fallback text contrast is $contrast, expected at least 4.5")
            }
        }
    }
    @Test fun wallpaperAccentsDoNotReplacePaperOrInkAndKeepPairedContentColors() {
        val accents = WorkbenchLightColors.copy(primary = Color(0xFF5343B6), onPrimary = Color.White,
            primaryContainer = Color(0xFFE9DDFF), onPrimaryContainer = Color(0xFF28135E),
            background = Color.Magenta, surface = Color.Cyan, onSurface = Color.Red,
            secondaryContainer = Color.Yellow, onSecondaryContainer = Color.Blue)
        for (dark in listOf(false, true)) {
            val paper = if (dark) WorkbenchDarkColors else WorkbenchLightColors
            val actual = paperColorScheme(accents, dark)
            assertEquals(paper.background, actual.background)
            assertEquals(paper.surface, actual.surface)
            assertEquals(paper.onSurface, actual.onSurface)
            assertEquals(paper.onSurfaceVariant, actual.onSurfaceVariant)
            assertEquals(paper.surfaceContainer, actual.surfaceContainer)
            assertEquals(paper.secondaryContainer, actual.secondaryContainer)
            assertEquals(paper.onSecondaryContainer, actual.onSecondaryContainer)
            assertEquals(accents.primary, actual.primary)
            assertEquals(accents.onPrimary, actual.onPrimary)
            assertEquals(accents.primaryContainer, actual.primaryContainer)
            assertEquals(accents.onPrimaryContainer, actual.onPrimaryContainer)
        }
    }
}
