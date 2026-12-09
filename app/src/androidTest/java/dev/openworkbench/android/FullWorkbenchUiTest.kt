package dev.openworkbench.android

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Only stateless UI snapshots/callbacks under the plain Application test runner. */
@RunWith(AndroidJUnit4::class)
class FullWorkbenchUiTest {
    @get:Rule val compose = createComposeRule()
    @Before fun plainApp() { assertEquals(Application::class.java, InstrumentationRegistry.getInstrumentation().targetContext.applicationContext.javaClass) }

    @Test fun explicitNightAndDayChangeCompositionPaletteWithoutSystemSetting() {
        val mode = mutableStateOf(AppThemeMode.DARK)
        var background: Color? = null
        compose.setContent { OpenWorkbenchTheme(darkTheme = false, mode = mode.value) {
            val color = MaterialTheme.colorScheme.background
            SideEffect { background = color }
            Text("Fixture theme")
        } }
        compose.runOnIdle { assertEquals(WorkbenchDarkColors.background, background); mode.value = AppThemeMode.LIGHT }
        compose.runOnIdle { assertEquals(WorkbenchLightColors.background, background); mode.value = AppThemeMode.SYSTEM }
        compose.runOnIdle { assertEquals(WorkbenchLightColors.background, background) }
    }

    @Test fun appearanceSelectionOnlySavesChosenModeAndLeavesConnectionFieldsAlone() {
        val prefs = AppPreferences(modelBaseUrl = "https://fixture.invalid/v1", model = "fixture-model", githubOauthClientId = "fixture-id")
        val saved = mutableListOf<AppPreferences>()
        val callbacks = SettingsCallbacks(onSavePreferences = { value, key -> assertEquals(null, key); saved += value },
            onConnectToken = {}, onDeviceLogin = { _, _ -> }, onCancelDevice = {}, onDisconnect = {}, onClearModelKey = {},
            onTestModel = {}, onRevokePrivate = {}, onBack = {}, onOpenHttps = {})
        compose.setContent { OpenWorkbenchTheme(false) { SettingsScreen(SettingsUiState(preferences = prefs), callbacks) } }
        compose.onNodeWithContentDescription("选择设置类别").performClick()
        compose.onNodeWithTag("settings-drawer:ABOUT").performClick()
        compose.onNodeWithText(AppThemeMode.DARK.label).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(emptyList<AppPreferences>(), saved) }
        compose.onNodeWithText("保存外观设置").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf(prefs.copy(themeMode = AppThemeMode.DARK)), saved) }
    }

    @Test fun runtimeTabDoesNotRunUntilExplicitIntentAndUsesExistingConfirmationCallback() {
        var inspected = 0
        val runs = mutableListOf<String>()
        val callbacks = TasksCallbacks(onBack = {}, onRefresh = {}, onCancelTask = {}, onApprovePending = {}, onRejectPending = {},
            onPublishDraft = { _, _ -> }, onOpenRepo = {}, onOpenHttps = {}, onInspectRuntime = { inspected++ },
            onRunLocal = { _, code, files, timeout -> assertEquals(emptyMap<String, String>(), files); assertEquals(30000L, timeout); runs += code })
        compose.setContent { OpenWorkbenchTheme(false) { TasksScreen(TasksUiState(), callbacks) } }
        compose.onNodeWithText("本机").performClick()
        compose.runOnIdle { assertEquals(0, inspected); assertEquals(emptyList<String>(), runs) }
        compose.onNodeWithText("检查本机能力").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, inspected); assertEquals(emptyList<String>(), runs) }
        compose.onNode(hasSetTextAction() and hasText("脚本代码")).performScrollTo().performTextInput("console.log(42)")
        compose.onNodeWithText("请求运行 · 需确认").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(listOf("console.log(42)"), runs) }
    }

    @Test fun unknownFailureWarningsStayVisibleAndCannotBeCollapsed() {
        val task = TaskRecord("fixture", "Fixture", status = "unknown", detail = "Fixture unknown operation detail")
        compose.setContent { OpenWorkbenchTheme(false) { CompactFailureCard(task) } }
        compose.onNodeWithText("结果未知").assertIsDisplayed()
        compose.onNodeWithText("Fixture unknown operation detail").assertIsDisplayed()
        compose.onNodeWithText("失败详情").assertDoesNotExist()
    }
}
