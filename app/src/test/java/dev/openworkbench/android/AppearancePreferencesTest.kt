package dev.openworkbench.android

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** No Android context, vault, controller or external service is used. */
class AppearancePreferencesTest {
    @Test fun newConfigurationUsesTheWorkbenchPalette() {
        assertFalse(AppPreferences().dynamicColor)
    }

    @Test fun existingExplicitWallpaperPreferenceSurvivesDecode() {
        val preferences = Json.decodeFromString<AppPreferences>("""{"dynamicColor":true}""")
        assertTrue(preferences.dynamicColor)
    }

    @Test fun wallpaperChoiceSurvivesSerializationRoundTrip() {
        val preferences = AppPreferences(dynamicColor = true)
        assertEquals(preferences, Json.decodeFromString<AppPreferences>(Json.encodeToString(preferences)))
    }

    @Test fun changingAppearanceDoesNotChangeConnectionSettings() {
        val preferences = AppPreferences(model = "example-model", githubOauthClientId = "public-example-id", toolsEnabled = false)
        val updated = preferences.copy(dynamicColor = true)
        assertEquals(preferences.model, updated.model)
        assertEquals(preferences.modelBaseUrl, updated.modelBaseUrl)
        assertEquals(preferences.githubOauthClientId, updated.githubOauthClientId)
        assertEquals(preferences.toolsEnabled, updated.toolsEnabled)
        assertEquals(preferences.interests, updated.interests)
    }
}
