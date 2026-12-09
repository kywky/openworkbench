package dev.openworkbench.android

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.ui.Modifier
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * UI-only regression coverage: snapshots and recording callbacks, no controller or network client.
 * Run with WorkbenchTestRunner so target-application startup also stays free of vault/API access.
 * createComposeRule hosts these composables in its test activity, not the production activity.
 */
@RunWith(AndroidJUnit4::class)
class WorkbenchUiTest {
    @get:Rule
    val compose = createComposeRule()

    @Before
    fun requiresIsolatedTestApplication() {
        val application = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        assertEquals("UI regression tests require WorkbenchTestRunner", Application::class.java, application.javaClass)
    }

    @Test
    fun discoveryRendersWithoutCallbacksAndDeepSearchClickDispatchesExactlyOnce() {
        val calls = RecordedCallbacks()
        compose.setContent {
            OpenWorkbenchTheme(dynamicColor = false) {
                DiscoveryScreen(DiscoveryUiState(), discoveryCallbacks(calls))
            }
        }

        compose.onNodeWithText("发现好项目").assertIsDisplayed()
        assertEvents(calls)
        scrollContentTo("Agent 深搜")
        compose.onNodeWithText("Agent 深搜").assertIsDisplayed().assertIsEnabled().performClick()
        assertEvents(calls, "deep-search")
    }

    @Test
    fun compactDiscoverySearchFiltersAndChannelOnlyDispatchExplicitIntents() {
        val calls = RecordedCallbacks()
        compose.setContent {
            OpenWorkbenchTheme(dynamicColor = false) {
                Box(Modifier.requiredWidth(320.dp).fillMaxHeight()) {
                    DiscoveryScreen(DiscoveryUiState(), discoveryCallbacks(calls))
                }
            }
        }
        assertEvents(calls)
        compose.onNodeWithContentDescription("按当前关键词搜索").assertIsDisplayed().performClick()
        assertEvents(calls, "search")
        compose.onNodeWithText("值得开发的项目").assertIsDisplayed().performClick()
        assertEvents(calls, "search", "channel")
        compose.onNodeWithContentDescription(DiscoveryFilterSummary.label(dev.openworkbench.core.discovery.SearchFilters()))
            .assertIsDisplayed().performClick()
        assertEvents(calls, "search", "channel", "filters")
    }

    @Test
    fun compactLargeFontComposerKeepsSendAndStopActionsVisible() {
        val calls = RecordedCallbacks()
        val state = androidx.compose.runtime.mutableStateOf(AgentUiState(modelConfigured = true))
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale = 2f)) {
                OpenWorkbenchTheme(dynamicColor = false) {
                    Box(Modifier.requiredWidth(320.dp).height(280.dp)) {
                        AgentScreen(state.value, agentCallbacks(calls))
                    }
                }
            }
        }
        compose.onNodeWithContentDescription("发送").assertIsDisplayed().assertIsNotEnabled()
        compose.runOnIdle { state.value = state.value.copy(running = true) }
        compose.onNodeWithContentDescription("停止本轮回复").assertIsDisplayed().assertIsEnabled()
        assertEvents(calls)
    }

    @Test
    fun narrowSettingsExposesGithubCategoryAndDisablesDeviceFlowWithoutSavedClientId() {
        val calls = RecordedCallbacks()
        showNarrowSettings(calls)

        compose.onNodeWithTag(SETTINGS_VIEWPORT).assertWidthIsEqualTo(320.dp)
        assertEvents(calls)
        selectSettingsCategory("GitHub 登录")
        compose.onNodeWithText("尚未连接 GitHub").assertIsDisplayed()
        scrollContentTo("浏览器授权")
        compose.onNodeWithText("浏览器授权").performClick()
        scrollContentTo(DEVICE_LOGIN)
        compose.onNodeWithText(DEVICE_LOGIN).assertIsNotEnabled()
        assertEvents(calls)
    }

    @Test
    fun typingPublicClientIdAndSwitchingSettingsCategoriesNeverSavesOrLogsIn() {
        val calls = RecordedCallbacks()
        val unsavedPublicId = "ui_test_public_client_id"
        showNarrowSettings(calls)

        selectSettingsCategory("GitHub 登录")
        scrollContentTo("浏览器授权")
        compose.onNodeWithText("浏览器授权").performClick()
        scrollContentTo(CLIENT_ID_LABEL)
        compose.onNode(hasSetTextAction() and hasText(CLIENT_ID_LABEL))
            .performTextInput(unsavedPublicId)
        scrollContentTo(DEVICE_LOGIN)
        // Local input is not a saved host configuration and must not enable authorization.
        compose.onNodeWithText(DEVICE_LOGIN).assertIsNotEnabled()
        assertEvents(calls)

        listOf("模型配置", "发现与后台", "私有授权", "关于", "GitHub 登录").forEach { label ->
            selectSettingsCategory(label)
            assertEvents(calls)
        }
        compose.onNodeWithText("尚未连接 GitHub").assertIsDisplayed()
        scrollContentTo(CLIENT_ID_LABEL)
        compose.onNode(hasSetTextAction() and hasText(CLIENT_ID_LABEL))
            .assert(editableTextIs(unsavedPublicId))
        scrollContentTo(DEVICE_LOGIN)
        compose.onNodeWithText(DEVICE_LOGIN).assertIsNotEnabled()
        assertEvents(calls)
    }

    @Test
    fun agentSuggestionOnlyFillsDraftAndExplicitSendDispatchesExactMessageOnce() {
        val calls = RecordedCallbacks()
        val expectedPrompt = "我想找一个开源项目，请先帮我明确需求和搜索条件。"
        compose.setContent {
            OpenWorkbenchTheme(dynamicColor = false) {
                AgentScreen(AgentUiState(modelConfigured = true), agentCallbacks(calls))
            }
        }

        compose.onNodeWithContentDescription("发送").assertIsNotEnabled()
        assertEvents(calls)
        compose.onNodeWithText("发现开源项目").assertDoesNotExist()
        compose.onNodeWithText("读懂一个仓库").assertDoesNotExist()
        compose.onNodeWithText("一起推进开发").assertDoesNotExist()
        compose.onNodeWithText("灵感").performClick()
        assertEvents(calls)
        compose.onNodeWithTag("assistant-prompt-list").performScrollToNode(hasText("发现开源项目"))
        compose.onNodeWithText("发现开源项目").assertIsDisplayed().performClick()
        compose.onNodeWithText("选择灵感").assertDoesNotExist()
        compose.onNode(hasSetTextAction()).assert(editableTextIs(expectedPrompt))
        compose.onNodeWithContentDescription("发送").assertIsEnabled()
        assertEvents(calls)
        compose.runOnIdle { assertEquals(emptyList<String>(), calls.sentMessages) }

        compose.onNodeWithContentDescription("发送").performClick()
        assertEvents(calls, "send")
        compose.runOnIdle { assertEquals(listOf(expectedPrompt), calls.sentMessages) }
        compose.onNode(hasSetTextAction()).assert(editableTextIs(""))
        compose.onNodeWithContentDescription("发送").assertIsNotEnabled()
    }

    @Test
    fun channelProtocolSelectionOnlyChangesOnExplicitSaveAndKeepsCorrectPayload() {
        val channel = ModelChannel("fixture", "Fixture channel", "https://fixture.invalid/v1", listOf(ModelPreset("fixture-model")))
        val saved = mutableListOf<ModelChannel>()
        compose.setContent {
            OpenWorkbenchTheme(dynamicColor = false) {
                ModelsSettingsPanel(listOf(channel), emptySet(), null, false,
                    onSaveChannel = { value, _ -> saved += value }, onDeleteChannel = {}, onSetDefault = {}, onClearChannelKey = {})
            }
        }
        compose.onNode(verticalLazyList).performScrollToNode(hasText("编辑"))
        compose.onNodeWithText("编辑").performClick()
        compose.onNodeWithText("连接配置").performClick()
        compose.onNodeWithTag("channel-editor-list").performScrollToNode(hasText("Responses"))
        compose.onNodeWithText("Responses").performClick()
        compose.runOnIdle { assertEquals(emptyList<ModelChannel>(), saved) }
        compose.onNodeWithText("保存渠道").performClick()
        compose.runOnIdle { assertEquals(listOf(channel.copy(apiProtocol = ModelApiProtocol.RESPONSES)), saved) }
    }

    private fun showNarrowSettings(calls: RecordedCallbacks) {
        compose.setContent {
            OpenWorkbenchTheme(dynamicColor = false) {
                Box(Modifier.requiredWidth(320.dp).fillMaxHeight().testTag(SETTINGS_VIEWPORT)) {
                    SettingsScreen(
                        state = SettingsUiState(preferences = AppPreferences(githubOauthClientId = "")),
                        callbacks = settingsCallbacks(calls),
                    )
                }
            }
        }
    }

    private fun selectSettingsCategory(label: String) {
        val entry = SettingsSection.entries.single { it.label == label }
        compose.onNodeWithContentDescription("选择设置类别").performClick()
        compose.onNodeWithTag("settings-drawer:${entry.name}").assertIsDisplayed().performClick()
    }

    private fun scrollContentTo(text: String) {
        // Text fields can scroll too; ScrollToIndex + a vertical axis identifies the LazyColumn.
        compose.onNode(verticalLazyList).performScrollToNode(hasText(text))
    }

    private fun assertEvents(calls: RecordedCallbacks, vararg expected: String) {
        compose.runOnIdle { assertEquals(expected.toList(), calls.events.toList()) }
    }

    private fun editableTextIs(text: String) =
        SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(text))

    private fun discoveryCallbacks(calls: RecordedCallbacks) = DiscoveryCallbacks(
        onQueryChange = { calls.record("query") },
        onFiltersChange = { calls.record("filters-change") },
        onChannelChange = { calls.record("channel") },
        onSearch = { calls.record("search") },
        onDeepSearch = { calls.record("deep-search") },
        onRefresh = { calls.record("refresh") },
        onLoadMore = { calls.record("load-more") },
        cards = RepositoryCardCallbacks(
            onOpen = { calls.record("open-repository") },
            onStar = { calls.record("star") },
            onFork = { calls.record("fork") },
            onAgent = { calls.record("repository-agent") },
            onDismiss = { calls.record("dismiss") },
        ),
        onFilters = { calls.record("filters") },
    )

    private fun settingsCallbacks(calls: RecordedCallbacks) = SettingsCallbacks(
        onSavePreferences = { _, _ -> calls.record("save-preferences") },
        onConnectToken = { calls.record("connect-token") },
        onDeviceLogin = { _, _ -> calls.record("device-login") },
        onCancelDevice = { calls.record("cancel-device") },
        onDisconnect = { calls.record("disconnect") },
        onClearModelKey = { calls.record("clear-model-key") },
        onTestModel = { calls.record("test-model") },
        onRevokePrivate = { calls.record("revoke-private") },
        onBack = { calls.record("back") },
        onOpenHttps = { calls.record("open-https") },
    )

    private fun agentCallbacks(calls: RecordedCallbacks) = AgentCallbacks(
        onSend = { text -> calls.sentMessages += text; calls.record("send") },
        onContextPicker = { calls.record("context-picker") },
        onClearContext = { calls.record("clear-context") },
        onOpenHttps = { calls.record("open-https") },
        onOpenRepo = { calls.record("open-repository") },
        onApprovePending = { calls.record("approve") },
        onRejectPending = { calls.record("reject") },
        onPublishDraft = { _, _ -> calls.record("publish-draft") },
        onCancelTask = { calls.record("cancel-task") },
        onOpenTasks = { calls.record("open-tasks") },
        onOpenSettings = { calls.record("open-settings") },
    )

    private class RecordedCallbacks {
        val events = mutableListOf<String>()
        val sentMessages = mutableListOf<String>()
        fun record(name: String) { events += name }
    }

    private companion object {
        const val SETTINGS_VIEWPORT = "settings-320dp-viewport"
        const val DEVICE_LOGIN = "浏览器登录（Device Flow）"
        const val CLIENT_ID_LABEL = "OAuth Client ID（公开值）"
        val verticalLazyList = SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex) and
            SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
        val horizontalLazyList = SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex) and
            SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange)
    }
}
