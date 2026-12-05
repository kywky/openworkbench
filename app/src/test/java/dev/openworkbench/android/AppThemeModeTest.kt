package dev.openworkbench.android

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
    @Test fun chosenDayAndNightPalettesStayNeutral() {
        assertEquals(Color(0xFFFAFAFA), WorkbenchLightColors.background)
        assertEquals(Color(0xFF171717), WorkbenchLightColors.primary)
        assertEquals(Color(0xFF101010), WorkbenchDarkColors.background)
        assertEquals(Color(0xFFF5F5F5), WorkbenchDarkColors.primary)
    }
}
