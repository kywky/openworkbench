package dev.openworkbench.android

import dev.openworkbench.core.agent.*
import dev.openworkbench.core.safety.ActionClass
import dev.openworkbench.core.safety.ApprovalScope
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import org.junit.Test
import kotlin.test.*

/** Cross-module failure pipeline with fake clients; no network, Android controller or vault. */
class AssistantFailurePipelineTest {
    @Test fun failedModelRoundBecomesPersistentInlineTaskReasonWithoutAutomaticRetry() = runBlocking {
        for (failure in listOf(ChatClientException(ChatErrorKind.HTTP, 401), ChatClientException(ChatErrorKind.HTTP, 404),
            ChatClientException(ChatErrorKind.NETWORK, networkIssue = ChatNetworkIssue.TLS))) {
            var requests = 0
            val loop = AgentLoop(ChatClient { requests++; throw failure })
            val stopped = assertIs<AgentResult.Stopped>(loop.chat("Fixture question"))
            val reason = AssistantFailurePresentation.stopped(stopped)
            val user = ChatLine("run", "user", "Fixture question", conversationId = "a")
            val saved = StoredState(messages = listOf(user), tasks = listOf(TaskRecord("run", "Fixture", operationName = "model_chat", conversationId = "a")))
            val failed = AssistantRunLifecycle.fail(saved, "run", emptySet(), false, false, failureReason = reason)
            assertEquals(1, requests)
            assertEquals("failed", failed.tasks.single().status)
            assertTrue(AssistantFailurePresentation.inlineTask(failed.tasks.single()))
            assertTrue(failed.tasks.single().detail.contains(reason))
            assertEquals(saved.messages, failed.messages)
            assertEquals(ChatFailureDetails(failure.kind, failure.statusCode, failure.networkIssue), stopped.clientFailure)
        }
    }

    @Test fun followupModelFailureAfterReadRetainsExactSafeCauseAndDoesNotRepeatTool() = runBlocking {
        var requests = 0
        var executions = 0
        val call = ToolCall("fixture_call", "fixture_read", buildJsonObject {})
        val client = ChatClient { request ->
            requests++
            if (requests == 1) AssistantTurn(null, listOf(call)) else {
                assertEquals(call.id, request.messages.last().toolCallId)
                throw ChatClientException(ChatErrorKind.HTTP, 429)
            }
        }
        val tools = object : ToolExecutor {
            override suspend fun validate(call: ToolCall) = ToolValidation.Ready(
                ApprovalScope(ActionClass.READ, "fixture-resource", "fixture-read"))
            override suspend fun execute(call: ValidatedToolCall): ToolExecutionResult {
                executions++; return ToolExecutionResult.Success("Fixture bounded result")
            }
        }
        val result = AgentLoop(client, tools).run(listOf(ChatMessage.user("Fixture question")),
            listOf(ToolDefinition("fixture_read", "Fixture read", buildJsonObject { put("type", kotlinx.serialization.json.JsonPrimitive("object")) })))
        val stopped = assertIs<AgentResult.Stopped>(result)
        assertEquals(2, requests); assertEquals(1, executions)
        assertEquals(ChatFailureDetails(ChatErrorKind.HTTP, 429), stopped.clientFailure)
        assertTrue(AssistantFailurePresentation.stopped(stopped).contains("HTTP 429"))
    }

    @Test fun displayNameDsDoesNotReplaceActualProviderModelId() {
        val channel = ModelChannel("fixture-channel", "ds", "https://fixture.invalid/v1",
            listOf(ModelPreset("fixture-provider-model-id", "ds")))
        val saved = StoredState(channels = listOf(channel), conversations = listOf(
            ConversationRecord("a", selection = ModelSelection(channel.id, "fixture-provider-model-id"))), activeConversationId = "a")
        val projected = AssistantStatePolicy.project(saved, Credentials(channelCredentials = mapOf(
            channel.id to ChannelCredential("fixture-only-key", "fixture-only-profile"))))
        assertEquals("fixture-provider-model-id", projected.state.preferences.model)
        assertNotEquals("ds", projected.state.preferences.model)
        assertEquals("ds", projected.state.channels.single().models.single().name)
    }
}
