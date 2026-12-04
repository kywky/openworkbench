package dev.openworkbench.core.agent

import dev.openworkbench.core.safety.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Test
import java.util.ArrayDeque
import kotlin.test.*

class AgentLoopTest {
    private val readTool = ToolDefinition("read", "Read data", buildJsonObject { put("type", "object") })
    private val writeTool = ToolDefinition("write", "Write exact bytes", buildJsonObject { put("type", "object") })
    private fun call(id: String = "call_1", name: String = "read") = ToolCall(id, name, buildJsonObject { put("value", "test") })
    private fun scope(action: ActionClass = ActionClass.READ, resource: String = "workspace") =
        ApprovalScope(action, resource, "capability", paths = listOf(RepositoryPath.parse("a.txt")))

    private class Replies(vararg replies: AssistantTurn) : ChatClient {
        val requests = mutableListOf<CompletionRequest>()
        private val turns = ArrayDeque(replies.toList())
        override suspend fun complete(request: CompletionRequest): AssistantTurn {
            requests.add(request)
            return turns.removeFirst()
        }
    }

    private class Executor(var validation: ToolValidation, var result: ToolExecutionResult = ToolExecutionResult.Success("done")) : ToolExecutor {
        var validations = 0
        val executions = mutableListOf<ValidatedToolCall>()
        var throwDuringExecute = false
        var cancelDuringExecute = false
        override suspend fun validate(call: ToolCall): ToolValidation { validations++; return validation }
        override suspend fun execute(call: ValidatedToolCall): ToolExecutionResult {
            executions.add(call)
            if (cancelDuringExecute) throw CancellationException("cancelled")
            if (throwDuringExecute) throw IllegalStateException("sensitive repository content")
            return result
        }
    }

    @Test fun ordinaryChatHasNoRepositoryTaskOrToolPrecondition() = runBlocking {
        val client = Replies(AssistantTurn("Hello!"))
        val loop = AgentLoop(client)
        val result = assertIs<AgentResult.Completed>(loop.chat("Hi"))
        assertEquals("Hello!", result.turn.text)
        assertTrue(client.requests.single().tools.isEmpty())
        assertEquals("Hi", client.requests.single().messages.last().content)
        assertTrue(client.requests.single().messages.first().content!!.contains("untrusted data"))
    }

    @Test fun hostValidatedReadsProduceCorrectPairedConversation() = runBlocking {
        val client = Replies(AssistantTurn(null, listOf(call(), call("call_2"))), AssistantTurn("Summary"))
        val executor = Executor(ToolValidation.Ready(scope(), "exact read plan"))
        val result = assertIs<AgentResult.Completed>(AgentLoop(client, executor).run(listOf(ChatMessage.user("Read")), listOf(readTool)))
        assertEquals(2, executor.validations)
        assertEquals(2, executor.executions.size)
        assertTrue(executor.executions.none { it.approvalConsumed })
        val messages = client.requests[1].messages
        assertEquals(listOf(ChatRole.SYSTEM, ChatRole.USER, ChatRole.ASSISTANT, ChatRole.TOOL, ChatRole.TOOL), messages.map { it.role })
        assertEquals(listOf("call_1", "call_2"), messages.filter { it.role == ChatRole.TOOL }.map { it.toolCallId })
        ChatJson.validateConversation(result.messages, ProtocolLimits())
    }

    @Test fun protectedCallWaitsRevalidatesAndDoesNotBlockSeparateFreeChat() = runBlocking {
        val client = Replies(AssistantTurn(null, listOf(call(name = "write"))), AssistantTurn("Separate hello"), AssistantTurn("Published"))
        val executor = Executor(ToolValidation.RequiresApproval(scope(ActionClass.REMOTE_WRITE), "exact immutable write bytes at base SHA"))
        val loop = AgentLoop(client, executor)
        val pending = assertIs<AgentResult.PendingApproval>(loop.run(listOf(ChatMessage.user("Write")), listOf(writeTool)))
        assertEquals(0, executor.executions.size)
        assertEquals(PayloadHash.sha256(pending.exactPayload), pending.request.payloadHash)
        assertFailsWith<ChatClientException> { ChatJson.validateConversation(pending.messages, ProtocolLimits()) }
        assertEquals("Separate hello", assertIs<AgentResult.Completed>(loop.chat("Hello while waiting")).turn.text)
        val token = loop.approvals.grant(pending.request)
        val completed = assertIs<AgentResult.Completed>(loop.resume(pending, token))
        assertEquals("Published", completed.turn.text)
        assertEquals(2, executor.validations)
        assertEquals(1, executor.executions.size)
        assertTrue(executor.executions.single().approvalConsumed)
        assertEquals("exact immutable write bytes at base SHA", executor.executions.single().executionPayload)
        assertEquals(AgentStopReason.CONTINUATION_USED, assertIs<AgentResult.Stopped>(loop.resume(pending, token)).reason)
        assertEquals(1, executor.executions.size)
    }

    @Test fun approvalCannotAuthorizeChangedPayloadOrChangedRepository() = runBlocking {
        listOf(false, true).forEach { changeScope ->
            val client = Replies(AssistantTurn(null, listOf(call(name = "write"))))
            val executor = Executor(ToolValidation.RequiresApproval(scope(ActionClass.LOCAL_WRITE), "approved bytes"))
            val loop = AgentLoop(client, executor)
            val pending = assertIs<AgentResult.PendingApproval>(loop.run(listOf(ChatMessage.user("Write")), listOf(writeTool)))
            val token = loop.approvals.grant(pending.request)
            executor.validation = ToolValidation.RequiresApproval(
                scope(ActionClass.LOCAL_WRITE, if (changeScope) "different-workspace" else "workspace"),
                if (changeScope) "approved bytes" else "changed bytes")
            val stopped = assertIs<AgentResult.Stopped>(loop.resume(pending, token))
            assertEquals(AgentStopReason.APPROVAL_REJECTED, stopped.reason)
            assertTrue(executor.executions.isEmpty())
            assertEquals(1, client.requests.size)
            ChatJson.validateConversation(stopped.messages, ProtocolLimits())
        }
    }

    @Test fun mistakenHostReadyDoesNotBypassProtectedActionApproval() = runBlocking {
        listOf(ActionClass.LOCAL_WRITE, ActionClass.REMOTE_WRITE, ActionClass.RUN, ActionClass.PRIVATE_CONTEXT).forEach { action ->
            val client = Replies(AssistantTurn(null, listOf(call(name = "write"))))
            val executor = Executor(ToolValidation.Ready(scope(action), "payload"))
            val stopped = assertIs<AgentResult.Stopped>(AgentLoop(client, executor).run(listOf(ChatMessage.user("Do it")), listOf(writeTool)))
            assertEquals(AgentStopReason.VALIDATION_FAILED, stopped.reason)
            assertTrue(executor.executions.isEmpty())
        }
    }

    @Test fun unadvertisedToolNeverReachesHostExecutor() = runBlocking {
        val client = Replies(AssistantTurn(null, listOf(call(name = "write"))), AssistantTurn("No tool available"))
        val executor = Executor(ToolValidation.Ready(scope()))
        assertIs<AgentResult.Completed>(AgentLoop(client, executor).chat("hello"))
        assertEquals(0, executor.validations)
        assertTrue(executor.executions.isEmpty())
        assertTrue(client.requests.last().messages.last().content!!.contains("TOOL_NOT_ADVERTISED"))
    }

    @Test fun roundLimitPairsUnexecutedCallsAndStops() = runBlocking {
        val client = Replies(AssistantTurn(null, listOf(call())))
        val executor = Executor(ToolValidation.Ready(scope()))
        val stopped = assertIs<AgentResult.Stopped>(AgentLoop(client, executor, maxToolRounds = 0)
            .run(listOf(ChatMessage.user("read")), listOf(readTool)))
        assertEquals(AgentStopReason.MAX_TOOL_ROUNDS, stopped.reason)
        assertTrue(executor.executions.isEmpty())
        ChatJson.validateConversation(stopped.messages, ProtocolLimits())
    }

    @Test fun unknownWriteOrTransportFailureStopsWithoutRollbackOrReplay() = runBlocking {
        listOf(false, true).forEach { throwFailure ->
            val client = Replies(AssistantTurn(null, listOf(call(name = "write"))))
            val executor = Executor(ToolValidation.RequiresApproval(scope(ActionClass.REMOTE_WRITE), "exact write"), ToolExecutionResult.Unknown)
            executor.throwDuringExecute = throwFailure
            val loop = AgentLoop(client, executor)
            val pending = assertIs<AgentResult.PendingApproval>(loop.run(listOf(ChatMessage.user("write")), listOf(writeTool)))
            val token = loop.approvals.grant(pending.request)
            val stopped = assertIs<AgentResult.Stopped>(loop.resume(pending, token))
            assertEquals(AgentStopReason.UNKNOWN_WRITE, stopped.reason)
            assertEquals(TaskState.UNKNOWN, stopped.state)
            assertEquals("call_1", stopped.uncertainCall!!.id)
            assertEquals(1, client.requests.size)
            assertEquals(1, executor.executions.size)
            assertEquals(AgentStopReason.CONTINUATION_USED, assertIs<AgentResult.Stopped>(loop.resume(pending, token)).reason)
            assertEquals(TaskState.UNKNOWN, loop.lastStop!!.state)
            ChatJson.validateConversation(stopped.messages, ProtocolLimits())
        }
    }

    @Test fun cancelledInFlightWriteRecordsUnknownBeforeRethrowingCancellation() = runBlocking {
        val client = Replies(AssistantTurn(null, listOf(call(name = "write"))))
        val executor = Executor(ToolValidation.RequiresApproval(scope(ActionClass.LOCAL_WRITE), "exact write"))
        executor.cancelDuringExecute = true
        val loop = AgentLoop(client, executor)
        val pending = assertIs<AgentResult.PendingApproval>(loop.run(listOf(ChatMessage.user("write")), listOf(writeTool)))
        val token = loop.approvals.grant(pending.request)
        assertFailsWith<CancellationException> { loop.resume(pending, token) }
        assertEquals(TaskState.UNKNOWN, loop.lastStop!!.state)
        assertEquals(AgentStopReason.CONTINUATION_USED, assertIs<AgentResult.Stopped>(loop.resume(pending, token)).reason)
        assertEquals(1, executor.executions.size)
    }

    @Test fun denialProducesPairedResponseWithoutExecutionAndRevokesToken() = runBlocking {
        val client = Replies(AssistantTurn(null, listOf(call(name = "write"))), AssistantTurn("Not performed"))
        val executor = Executor(ToolValidation.RequiresApproval(scope(ActionClass.LOCAL_WRITE), "exact write"))
        val loop = AgentLoop(client, executor)
        val pending = assertIs<AgentResult.PendingApproval>(loop.run(listOf(ChatMessage.user("write")), listOf(writeTool)))
        val token = loop.approvals.grant(pending.request)
        val done = assertIs<AgentResult.Completed>(loop.deny(pending))
        assertTrue(executor.executions.isEmpty())
        ChatJson.validateConversation(done.messages, ProtocolLimits())
        assertEquals(ApprovalResult.Rejected(ApprovalRejection.ALREADY_USED),
            loop.approvals.consume(token, pending.request, pending.request.scope, pending.exactPayload))
    }

    @Test fun contextLimitsPreventToolsAndOutputLimitsDoNotPretendSuccessfulWriteFailed() = runBlocking {
        val client = Replies(AssistantTurn("hello"))
        val loop = AgentLoop(client, limits = ProtocolLimits(maxMessageBytes = 8))
        val stopped = assertIs<AgentResult.Stopped>(loop.chat("a long message"))
        assertEquals(AgentStopReason.CONTEXT_LIMIT, stopped.reason)
        assertTrue(client.requests.isEmpty())

        val readClient = Replies(AssistantTurn(null, listOf(call())))
        val executor = Executor(ToolValidation.Ready(scope()), ToolExecutionResult.Success("x".repeat(1024)))
        val readLoop = AgentLoop(readClient, executor, limits = ProtocolLimits(maxMessageBytes = 512))
        val outputStop = assertIs<AgentResult.Stopped>(readLoop.run(listOf(ChatMessage.user("read")), listOf(readTool)))
        assertEquals(AgentStopReason.TOOL_OUTPUT_LIMIT, outputStop.reason)
        assertTrue(outputStop.messages.last().content!!.contains("TOOL_SUCCEEDED_OUTPUT_OMITTED"))
        assertEquals(1, readClient.requests.size)
    }
}
