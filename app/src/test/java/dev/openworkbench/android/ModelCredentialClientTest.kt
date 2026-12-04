package dev.openworkbench.android

import dev.openworkbench.core.agent.*
import kotlinx.coroutines.runBlocking
import org.junit.Test
import kotlin.test.*

class ModelCredentialClientTest {
    @Test fun safeRequestsReachDelegateButSecretFollowupNeverDoes(): Unit = runBlocking {
        var sent = 0
        val client = ModelRequestCredentialGuard.wrap(ChatClient { sent++; AssistantTurn("ordinary reply") }) { listOf("fixture-configured-key") }
        val safe = CompletionRequest(listOf(ChatMessage.user("hello")))
        assertEquals("ordinary reply", client.complete(safe).text)
        assertEquals(1, sent)
        val followup = CompletionRequest(listOf(ChatMessage.user("hello"), ChatMessage.assistant("ordinary reply"), ChatMessage.tool("call1", "fixture-configured-key")))
        try { client.complete(followup); fail("must withhold") } catch (error: IllegalArgumentException) { assertFalse(error.message.orEmpty().contains("fixture-configured-key")) }
        assertEquals(1, sent)
    }
    @Test fun actualAgentLoopWithholdsSecretToolFollowupBeforeDelegate(): Unit = runBlocking {
        val secret = "fixture-loop-credential"
        var sent = 0; var executed = 0
        val definition = ToolDefinition("inspect_test", "Read fixture data", kotlinx.serialization.json.buildJsonObject { put("type", kotlinx.serialization.json.JsonPrimitive("object")) })
        val call = ToolCall("fixture_call", definition.name, kotlinx.serialization.json.JsonObject(emptyMap()))
        val delegate = ChatClient { sent++; AssistantTurn(null, listOf(call)) }
        val executor = object : ToolExecutor {
            override suspend fun validate(call: ToolCall) = ToolValidation.Ready(dev.openworkbench.core.safety.ApprovalScope(dev.openworkbench.core.safety.ActionClass.READ, "fixture", "inspect_test"))
            override suspend fun execute(call: ValidatedToolCall): ToolExecutionResult { executed++; return ToolExecutionResult.Success(secret) }
        }
        val result = AgentLoop(ModelRequestCredentialGuard.wrap(delegate) { listOf(secret) }, executor).run(listOf(ChatMessage.user("inspect fixture")), listOf(definition))
        assertEquals(AgentStopReason.CLIENT_FAILED, assertIs<AgentResult.Stopped>(result).reason)
        assertEquals(1, sent); assertEquals(1, executed)
    }
    @Test fun actualAgentLoopPreservesSafeToolPairAndCompletes(): Unit = runBlocking {
        var sent = 0; var executed = 0
        val definition = ToolDefinition("inspect_test", "Read fixture data", kotlinx.serialization.json.buildJsonObject { put("type", kotlinx.serialization.json.JsonPrimitive("object")) })
        val call = ToolCall("fixture_call", definition.name, kotlinx.serialization.json.JsonObject(emptyMap()))
        val delegate = ChatClient { request ->
            sent++
            if (sent == 1) AssistantTurn(null, listOf(call)) else {
                assertEquals("fixture_call", request.messages.last().toolCallId)
                assertEquals("ordinary result", request.messages.last().content)
                AssistantTurn("fixture complete")
            }
        }
        val executor = object : ToolExecutor {
            override suspend fun validate(call: ToolCall) = ToolValidation.Ready(dev.openworkbench.core.safety.ApprovalScope(dev.openworkbench.core.safety.ActionClass.READ, "fixture", "inspect_test"))
            override suspend fun execute(call: ValidatedToolCall): ToolExecutionResult { executed++; return ToolExecutionResult.Success("ordinary result") }
        }
        val result = AgentLoop(ModelRequestCredentialGuard.wrap(delegate) { listOf("fixture-loop-credential") }, executor).run(listOf(ChatMessage.user("inspect fixture")), listOf(definition))
        assertEquals("fixture complete", assertIs<AgentResult.Completed>(result).turn.text)
        assertEquals(2, sent); assertEquals(1, executed)
    }
    @Test fun initialSensitiveRequestNeverInvokesDelegate(): Unit = runBlocking {
        var sent = 0
        val client = ModelRequestCredentialGuard.wrap(ChatClient { sent++; AssistantTurn("unexpected") }) { listOf("fixture-sensitive-key") }
        assertFailsWith<IllegalArgumentException> { client.complete(CompletionRequest(listOf(ChatMessage.user("fixture-sensitive-key")))) }
        assertEquals(0, sent)
    }
    @Test fun transportFailurePropagatesWithoutRetry(): Unit = runBlocking {
        var sent = 0
        val failure = java.io.IOException("fixture transport failure")
        val client = ModelRequestCredentialGuard.wrap(ChatClient { sent++; throw failure }) { listOf("fixture-private-key") }
        val observed = assertFailsWith<java.io.IOException> { client.complete(CompletionRequest(listOf(ChatMessage.user("ordinary")))) }
        assertSame(failure, observed); assertEquals(1, sent)
    }
    @Test fun cancellationPropagatesWithoutRetryOrFakeResponse(): Unit = runBlocking {
        var sent = 0
        val cancelled = kotlinx.coroutines.CancellationException("fixture cancelled")
        val client = ModelRequestCredentialGuard.wrap(ChatClient { sent++; throw cancelled }) { listOf("fixture-private-key") }
        val observed = assertFailsWith<kotlinx.coroutines.CancellationException> { client.complete(CompletionRequest(listOf(ChatMessage.user("ordinary")))) }
        assertSame(cancelled, observed); assertEquals(1, sent)
    }
    @Test fun currentSecretsAreReadAgainForEveryCompletion(): Unit = runBlocking {
        var key = "first-private-key"
        var sent = 0
        val client = ModelRequestCredentialGuard.wrap(ChatClient { sent++; AssistantTurn("ok") }) { listOf(key) }
        client.complete(CompletionRequest(listOf(ChatMessage.user("replacement-private-key"))))
        key = "replacement-private-key"
        assertFailsWith<IllegalArgumentException> { client.complete(CompletionRequest(listOf(ChatMessage.user("replacement-private-key")))) }
        assertEquals(1, sent)
    }
}
