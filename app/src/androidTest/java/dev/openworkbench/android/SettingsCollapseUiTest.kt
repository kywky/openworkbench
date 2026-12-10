package dev.openworkbench.android

import android.app.Application
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.openworkbench.core.github.GithubUser
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsCollapseUiTest {
    @get:Rule val compose = createComposeRule()
    @Before fun plainApp() { assertEquals(Application::class.java, InstrumentationRegistry.getInstrumentation().targetContext.applicationContext.javaClass) }
    private fun callbacks(cancel: () -> Unit = {}, connection: () -> Unit = {}) = SettingsCallbacks(
        onSavePreferences = { _, _ -> connection() }, onConnectToken = { connection() }, onDeviceLogin = { _, _ -> connection() },
        onCancelDevice = cancel, onDisconnect = { connection() }, onClearModelKey = {}, onTestModel = {},
        onRevokePrivate = {}, onBack = {}, onOpenHttps = {})
    private fun github() {
        compose.onNodeWithContentDescription("选择设置类别").performClick()
        compose.onNodeWithTag("settings-drawer:GITHUB").performClick()
    }

    @Test fun sidebarOnlyAndConnectedGithubRequiresExplicitEdit() {
        var changed = 0
        val state = SettingsUiState(account = GithubUser("fixture-user", 123), hasGithubToken = true)
        compose.setContent { OpenWorkbenchTheme(false) { SettingsScreen(state, callbacks(connection = { changed++ })) } }
        SettingsSection.entries.forEach { compose.onNodeWithTag("settings-category:${it.name}").assertDoesNotExist() }
        github()
        compose.onNodeWithText("已连接 GitHub").assertIsDisplayed()
        compose.onNodeWithText("Token 登录").assertDoesNotExist()
        compose.onNodeWithText("浏览器授权").assertDoesNotExist()
        compose.onNodeWithText("断开本机 GitHub 连接").assertDoesNotExist()
        compose.onNodeWithText("修改登录配置").performScrollTo().performClick()
        compose.onNodeWithText("Token 登录").assertIsDisplayed()
        compose.onNodeWithText("浏览器授权").assertIsDisplayed()
        compose.onNodeWithText("收起登录配置").performScrollTo().performClick()
        compose.onNodeWithText("Token 登录").assertDoesNotExist()
        compose.onNodeWithText("修改登录配置").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, changed) }
    }

    @Test fun labelledHeaderSelectorOpensDrawerWithoutChangingConfiguration() {
        compose.setContent { OpenWorkbenchTheme(false) { SettingsScreen(SettingsUiState(), callbacks()) } }
        val root = compose.onNodeWithTag("settings-left-drawer").fetchSemanticsNode().boundsInRoot
        val menu = compose.onNodeWithContentDescription("选择设置类别")
        compose.onNodeWithTag("settings-category-selector").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithText("设置").assertIsDisplayed()
        menu.performClick()
        val item = compose.onNodeWithTag("settings-drawer:GITHUB").fetchSemanticsNode().boundsInRoot
        org.junit.Assert.assertTrue(item.left < root.center.x)
        compose.onNodeWithTag("settings-drawer:GITHUB").performClick()
        compose.onNodeWithTag("settings-category-selector").assert(hasText(SettingsSection.GITHUB.label))
        compose.onNodeWithText("尚未连接 GitHub").assertIsDisplayed()
    }

    @Test fun activeDeviceAuthorizationIsVisibleAndCanStopWhileConfigurationCollapsed() {
        var stopped = 0
        val state = SettingsUiState(account = GithubUser("fixture-user", 123), hasGithubToken = true,
            deviceCode = DeviceLoginUi("FIXTURE-CODE", "https://github.com/login/device", "Fixture pending"))
        compose.setContent { OpenWorkbenchTheme(false) { SettingsScreen(state, callbacks(cancel = { stopped++ })) } }
        github()
        compose.onNodeWithText("浏览器授权配置").assertDoesNotExist()
        compose.onNodeWithText("停止本次设备登录").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, stopped) }
    }
}
