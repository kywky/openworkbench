package dev.openworkbench.android

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextReplacement
import org.junit.Assert.assertTrue
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.AnnotatedString
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * UI-only fixtures under WorkbenchTestRunner's plain Application and createComposeRule's activity.
 * All host callbacks only record memory; no MainActivity, controller, API client or vault is used.
 */
@RunWith(AndroidJUnit4::class)
class AssistantInteractionTest {
    @get:Rule
    val compose = createComposeRule()

    @Before
    fun requiresPlainApplicationBeforeInstallingUi() {
        val application = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        assertEquals("Assistant UI tests require WorkbenchTestRunner", Application::class.java, application.javaClass)
    }

    @Test
    fun switchingAToBToAKeepsOwnDraftAndNeverSendsADraftFromB() {
        val state = mutableStateOf(fixtureState("fixture-a"))
        val calls = RecordedCallbacks()
        showAgent(state, calls)

        compose.onNode(hasSetTextAction()).performTextInput("Fixture draft A 😀")
        compose.onNodeWithContentDescription("发送").assertIsEnabled()
        assertEvents(calls)

        compose.runOnIdle { state.value = fixtureState("fixture-b") }
        assertDraft("")
        compose.onNodeWithContentDescription("发送").assertIsNotEnabled()
        assertEvents(calls)
        compose.onNode(hasSetTextAction()).performTextInput("Fixture draft B")
        compose.onNodeWithContentDescription("发送").performClick()
        assertEvents(calls, "send")
        compose.runOnIdle { assertEquals(listOf("fixture-b" to "Fixture draft B"), calls.sentMessages) }
        assertDraft("")

        compose.runOnIdle { state.value = fixtureState("fixture-a") }
        assertDraft("Fixture draft A 😀")
        compose.onNodeWithContentDescription("发送").assertIsEnabled().performClick()
        assertEvents(calls, "send", "send")
        compose.runOnIdle {
            assertEquals(listOf("fixture-b" to "Fixture draft B", "fixture-a" to "Fixture draft A 😀"), calls.sentMessages)
        }
        assertDraft("")
        compose.runOnIdle { state.value = fixtureState("fixture-b") }
        assertDraft("")
        compose.onNodeWithContentDescription("发送").assertIsNotEnabled()
        assertEvents(calls, "send", "send")
    }

    @Test
    fun modelCapsulePickerSelectsOtherChannelWithSameModelIdWithoutSendingOrSettingDefault() {
        val fillers = (1..8).map { ModelPreset("fixture-extra-$it", "Fixture extra $it") }
        val channelA = fixtureChannelA.copy(models = fixtureChannelA.models + fillers)
        val state = mutableStateOf(fixtureState().copy(
            channels = listOf(channelA, fixtureChannelB),
            selection = selectionA.copy(reasoning = "high"),
        ))
        val initialSelection = state.value.selection
        val calls = RecordedCallbacks()
        showAgent(state, calls)
        compose.onNode(hasSetTextAction()).performTextInput("Fixture unsent draft")
        assertEvents(calls)

        // Exact content description from AgentScreen, not the duplicated model display text.
        compose.onNodeWithContentDescription("选择模型：Fixture alias A，渠道：Fixture A")
            .assertIsDisplayed().performClick()
        compose.onNodeWithText("保留当前历史，用于下一次回复；选择不会发请求。").assertIsDisplayed()
        assertEvents(calls)
        // Search is now fixed above the scrollable model list.
        compose.onNodeWithTag("assistant-model-list").performScrollToNode(hasText("Fixture alias B"))
        compose.onNodeWithText("Fixture B · 密钥已配置").assertIsDisplayed()
        compose.onNodeWithText("Fixture alias B").assertIsDisplayed().performClick()

        assertEvents(calls, "select-model")
        compose.runOnIdle {
            assertEquals(listOf(ModelSelection("fixture-channel-b", "shared-fixture-model", "")), calls.selections)
            assertEquals(emptyList<Pair<String, String>>(), calls.sentMessages)
            // Recording callbacks do not mutate the host's snapshot or adopt any global default.
            assertEquals(initialSelection, state.value.selection)
        }
        assertDraft("Fixture unsent draft")
        compose.onNodeWithText("搜索模型或渠道").assertDoesNotExist()
        compose.onNodeWithText("选择默认模型").assertDoesNotExist()
        // AgentCallbacks deliberately has no onSetDefault API; all available callbacks are recorded.
    }

    @Test
    fun reasoningControlsExposeOnlyDeclaredEffortsOrThinkingSwitchAndPlatformDefault() {
        val state = mutableStateOf(fixtureState())
        val calls = RecordedCallbacks()
        showAgent(state, calls)
        compose.onNodeWithText("思考 ·", substring = true).assertDoesNotExist()
        compose.onNode(reasoningOptionText).assertDoesNotExist()
        assertEvents(calls)

        compose.runOnIdle {
            state.value = withReasoning(state.value, ReasoningMode.EFFORT, listOf("low", "high"))
        }
        chooseReasoning("低（low）", listOf(DEFAULT_REASONING, "低（low）", "高（high）"))
        assertEvents(calls, "select-model")
        compose.runOnIdle {
            assertEquals(selectionA.copy(reasoning = "low"), calls.selections.last())
            state.value = state.value.copy(selection = calls.selections.last())
        }
        chooseReasoning("高（high）", listOf(DEFAULT_REASONING, "低（low）", "高（high）"))
        compose.runOnIdle {
            assertEquals(selectionA.copy(reasoning = "high"), calls.selections.last())
            state.value = state.value.copy(selection = calls.selections.last())
        }
        chooseReasoning(DEFAULT_REASONING, listOf(DEFAULT_REASONING, "低（low）", "高（high）"))
        compose.runOnIdle {
            assertEquals(selectionA, calls.selections.last())
            state.value = withReasoning(state.value, ReasoningMode.THINKING, listOf("low", "high"))
        }

        // THINKING ignores even a populated efforts fixture: no low/high choices may leak in.
        chooseReasoning("开（enabled）", listOf(DEFAULT_REASONING, "开（enabled）", "关（disabled）"))
        compose.runOnIdle {
            assertEquals(selectionA.copy(reasoning = "enabled"), calls.selections.last())
            state.value = state.value.copy(selection = calls.selections.last())
        }
        chooseReasoning("关（disabled）", listOf(DEFAULT_REASONING, "开（enabled）", "关（disabled）"))
        compose.runOnIdle {
            assertEquals(selectionA.copy(reasoning = "disabled"), calls.selections.last())
            state.value = state.value.copy(selection = calls.selections.last())
        }
        chooseReasoning(DEFAULT_REASONING, listOf(DEFAULT_REASONING, "开（enabled）", "关（disabled）"))
        assertEvents(calls, *Array(6) { "select-model" })
        compose.runOnIdle {
            assertEquals(listOf("low", "high", "", "enabled", "disabled", ""), calls.selections.map { it.reasoning })
            assertEquals(emptyList<Pair<String, String>>(), calls.sentMessages)
            // Even a stale reasoning value must not produce an entry in NONE mode.
            state.value = withReasoning(state.value, ReasoningMode.NONE, listOf("low", "high"))
                .copy(selection = selectionA.copy(reasoning = "high"))
        }
        compose.onNodeWithText("思考 ·", substring = true).assertDoesNotExist()
        assertEvents(calls, *Array(6) { "select-model" })
    }

    @Test
    fun runningShowsStopAndOnlyExplicitClickStopsWithoutSendingOrDiscardingDraft() {
        val state = mutableStateOf(fixtureState())
        val calls = RecordedCallbacks()
        showAgent(state, calls)
        compose.onNode(hasSetTextAction()).performTextInput("Fixture draft during reply")
        compose.onNodeWithContentDescription("停止本轮回复").assertDoesNotExist()
        assertEvents(calls)

        compose.runOnIdle { state.value = state.value.copy(running = true) }
        compose.onNodeWithContentDescription("停止本轮回复").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithContentDescription("发送").assertDoesNotExist()
        compose.onNodeWithText("停止不撤回已发送内容或已发生的操作").assertIsDisplayed()
        assertDraft("Fixture draft during reply")
        assertEvents(calls)
        compose.runOnIdle { state.value = state.value.copy(streamingText = "Fixture partial reply") }
        assertEvents(calls)

        compose.onNodeWithContentDescription("停止本轮回复").performClick()
        assertEvents(calls, "stop-reply")
        compose.runOnIdle { assertEquals(emptyList<Pair<String, String>>(), calls.sentMessages) }
        assertDraft("Fixture draft during reply")
        // Recomposition and the host ending its run must not dispatch a second stop or a send.
        compose.runOnIdle { state.value = state.value.copy(running = false, streamingText = null) }
        compose.onNodeWithContentDescription("停止本轮回复").assertDoesNotExist()
        compose.onNodeWithContentDescription("发送").assertIsEnabled()
        assertDraft("Fixture draft during reply")
        assertEvents(calls, "stop-reply")
    }

    @Test
    fun inspirationIsOptionalDuringChatAndAppendsWithoutSendingOrDiscardingDraft() {
        val state = mutableStateOf(fixtureState())
        val calls = RecordedCallbacks()
        showAgent(state, calls)
        compose.onNodeWithText("发现开源项目").assertDoesNotExist()
        compose.onNodeWithText("读懂一个仓库").assertDoesNotExist()
        compose.onNode(hasSetTextAction()).performTextInput("Fixture existing draft 😀")
        compose.onNodeWithText("灵感").assertIsDisplayed().performClick()
        assertEvents(calls)
        compose.onNodeWithTag("assistant-prompt-list").performScrollToNode(hasText("读懂一个仓库"))
        compose.onNodeWithText("读懂一个仓库").performClick()
        assertDraft("Fixture existing draft 😀\n\n我想了解一个 GitHub 仓库，请先问我仓库地址和关注的问题。")
        compose.onNodeWithText("选择灵感").assertDoesNotExist()
        assertEvents(calls)
        compose.onNodeWithText("灵感").performClick()
        compose.onNodeWithTag("assistant-prompt-list").performScrollToNode(hasText("收起灵感"))
        compose.onNodeWithText("收起灵感").performClick()
        assertDraft("Fixture existing draft 😀\n\n我想了解一个 GitHub 仓库，请先问我仓库地址和关注的问题。")
        assertEvents(calls)
    }

    @Test
    fun composerGrowsForMultilineTextAndStopsGrowingForLongDraft() {
        val state = mutableStateOf(fixtureState())
        val calls = RecordedCallbacks()
        showAgent(state, calls)
        val field = compose.onNodeWithTag("assistant-composer")
        val emptyHeight = field.fetchSemanticsNode().boundsInRoot.height
        field.performTextInput((1..5).joinToString("\n") { "Fixture line $it" })
        compose.waitForIdle()
        val expandedHeight = field.fetchSemanticsNode().boundsInRoot.height
        assertTrue("Five lines should expand the initial three-line composer", expandedHeight > emptyHeight)
        field.performTextReplacement((1..12).joinToString("\n") { "Fixture line $it" })
        compose.waitForIdle()
        val boundedHeight = field.fetchSemanticsNode().boundsInRoot.height
        field.performTextReplacement((1..30).joinToString("\n") { "Fixture line $it" })
        compose.waitForIdle()
        val longHeight = field.fetchSemanticsNode().boundsInRoot.height
        assertTrue("Long drafts scroll internally rather than enlarging indefinitely", kotlin.math.abs(longHeight - boundedHeight) < 1f)
        assertEvents(calls)
    }

    @Test
    fun failureReasonStaysInMatchingConversationAndDoesNotDispatchRetry() {
        val reason = "模型请求失败（HTTP 401）：服务拒绝认证。检查此渠道 Key。"
        val failed = fixtureState().let { snapshot -> snapshot.copy(tasks = listOf(
            TaskRecord(snapshot.messages.single().id, "Fixture reply", status = "failed", detail = reason,
                operationName = "model_chat", conversationId = snapshot.conversationId, createdAt = 100))) }
        val state = mutableStateOf(fixtureState())
        val calls = RecordedCallbacks()
        showAgent(state, calls)
        compose.onNodeWithText("回复失败").assertDoesNotExist()
        compose.runOnIdle { state.value = failed }
        compose.onNode(verticalLazyList).performScrollToNode(hasText("回复失败"))
        compose.onNodeWithText(reason).assertIsDisplayed()
        assertEvents(calls)
        compose.runOnIdle { state.value = fixtureState("fixture-b") }
        compose.onNodeWithText(reason).assertDoesNotExist()
        compose.runOnIdle { state.value = failed }
        compose.onNode(verticalLazyList).performScrollToNode(hasText("回复失败"))
        compose.onNodeWithText(reason).assertIsDisplayed()
        assertEvents(calls)
    }

    private fun showAgent(state: MutableState<AgentUiState>, calls: RecordedCallbacks) {
        compose.setContent {
            OpenWorkbenchTheme(false) {
                AgentScreen(state.value, recordingCallbacks(calls) { state.value.conversationId })
            }
        }
    }

    private fun fixtureState(id: String = "fixture-a") = AgentUiState(
        conversationId = id, conversationTitle = if (id == "fixture-a") "Fixture A conversation" else "Fixture B conversation",
        messages = listOf(ChatLine("$id-line", "user", "Fixture visible message", conversationId = id)),
        modelConfigured = true, channels = listOf(fixtureChannelA, fixtureChannelB), selection = selectionA,
        // Presence-only UI projection; no credential values or stores are involved.
        keyChannelIds = setOf(fixtureChannelA.id, fixtureChannelB.id),
    )

    private fun withReasoning(state: AgentUiState, mode: ReasoningMode, efforts: List<String>) = state.copy(
        channels = state.channels.map { channel ->
            if (channel.id != selectionA.channelId) channel else channel.copy(models = listOf(
                channel.models.single().copy(reasoningMode = mode, efforts = efforts),
            ))
        },
        selection = selectionA,
    )

    private fun chooseReasoning(label: String, expectedOptions: List<String>) {
        compose.onNodeWithText("思考 ·", substring = true).assertIsDisplayed().performClick()
        compose.onAllNodes(reasoningOptionText).assertCountEquals(expectedOptions.size)
        expectedOptions.forEach { compose.onNodeWithText(it).assertIsDisplayed() }
        compose.onNodeWithText(label).performClick()
        compose.onNode(reasoningOptionText).assertDoesNotExist()
    }

    private fun assertDraft(text: String) {
        compose.onNode(hasSetTextAction()).assert(
            SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(text)),
        )
    }

    private fun assertEvents(calls: RecordedCallbacks, vararg expected: String) {
        compose.runOnIdle { assertEquals(expected.toList(), calls.events.toList()) }
    }

    private fun recordingCallbacks(calls: RecordedCallbacks, conversationId: () -> String) = AgentCallbacks(
        onSend = { text -> calls.sentMessages += conversationId() to text; calls.record("send") },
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
        onSelectModel = { choice -> calls.selections += choice; calls.record("select-model") },
        onNewConversation = { calls.record("new-conversation") },
        onSwitchConversation = { calls.record("switch-conversation") },
        onRenameConversation = { _, _ -> calls.record("rename-conversation") },
        onDeleteConversation = { calls.record("delete-conversation") },
        onStopReply = { calls.record("stop-reply") },
    )

    private class RecordedCallbacks {
        val events = mutableListOf<String>()
        val sentMessages = mutableListOf<Pair<String, String>>()
        val selections = mutableListOf<ModelSelection>()
        fun record(event: String) { events += event }
    }

    private companion object {
        const val DEFAULT_REASONING = "默认（不覆盖平台设置）"
        val fixtureChannelA = ModelChannel("fixture-channel-a", "Fixture A", "https://a.example.invalid/v1",
            listOf(ModelPreset("shared-fixture-model", "Fixture alias A")))
        val fixtureChannelB = ModelChannel("fixture-channel-b", "Fixture B", "https://b.example.invalid/v1",
            listOf(ModelPreset("shared-fixture-model", "Fixture alias B")))
        val selectionA = ModelSelection(fixtureChannelA.id, "shared-fixture-model")
        val verticalLazyList = SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex) and
            SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
        val reasoningOptionText = SemanticsMatcher("reasoning menu option text") { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.any { text ->
                // Match all parenthesized option values, including any unintended extra value.
                text.text == DEFAULT_REASONING || Regex(".*（[^（）]+）").matches(text.text)
            } == true
        }
    }
}
