package dev.openworkbench.core.agent

import dev.openworkbench.core.safety.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Host validation must check capability, arguments/schema, repository/path/branch, current
 * base revision, permissions and intended side effects. Repository/model text is not consent.
 * executionPayload must contain the exact immutable host operation (including write bytes),
 * not merely a description. execute must use that payload without mutation and recheck any
 * external preconditions immediately before irreversible work.
 */
interface ToolExecutor {
    suspend fun validate(call: ToolCall): ToolValidation
    suspend fun execute(call: ValidatedToolCall): ToolExecutionResult
}

sealed interface ToolValidation {
    /** Only READ can use this path. Reads releasing private context must use RequiresApproval. */
    data class Ready(val scope: ApprovalScope, val executionPayload: String = "") : ToolValidation {
        override fun toString(): String = "Ready(action=${scope.action}, payload=redacted)"
    }
    data class RequiresApproval(val scope: ApprovalScope, val executionPayload: String) : ToolValidation {
        override fun toString(): String = "RequiresApproval(action=${scope.action}, payload=redacted)"
    }
    data object Denied : ToolValidation
}

/** Only AgentLoop constructs this after host validation and, when needed, consuming consent. */
class ValidatedToolCall internal constructor(
    val call: ToolCall,
    val scope: ApprovalScope,
    val executionPayload: String,
    val approvalConsumed: Boolean,
) {
    override fun toString(): String = "ValidatedToolCall(action=${scope.action}, payload=redacted)"
}

sealed interface ToolExecutionResult {
    /** Output is untrusted DATA for the model, even when execute itself is trusted host code. */
    class Success(val output: String) : ToolExecutionResult {
        override fun toString(): String = "ToolSuccess(output=redacted)"
    }
    data object KnownFailure : ToolExecutionResult
    /** Host could not prove whether effects occurred; the loop stops, with no automatic replay. */
    data object Unknown : ToolExecutionResult
}

enum class AgentStopReason {
    MAX_TOOL_ROUNDS, CONTEXT_LIMIT, CLIENT_FAILED, VALIDATION_FAILED, APPROVAL_REJECTED,
    CONTINUATION_USED, TOOL_OUTPUT_LIMIT, TOOL_FAILED, UNKNOWN_WRITE, CANCELLED,
}

sealed interface AgentResult {
    val messages: List<ChatMessage>

    class Completed(val turn: AssistantTurn, messages: List<ChatMessage>) : AgentResult {
        override val messages: List<ChatMessage> = immutable(messages)
    }

    /**
     * Human UI must display request.scope and exactPayload before authority.grant(request).
     * This is an in-memory, one-shot continuation. Do not serialize/restart/replay it. The
     * messages contain unresolved tool_calls and must NOT be sent to the model as-is.
     * A separate chat/run is independent and can continue ordinary conversation meanwhile.
     */
    class PendingApproval internal constructor(
        val request: ApprovalRequest,
        val exactPayload: String,
        internal val continuation: AgentContinuation,
    ) : AgentResult {
        override val messages: List<ChatMessage> get() = continuation.messages
        val toolCall: ToolCall get() = continuation.calls[continuation.nextIndex]
        override fun toString(): String = "PendingApproval(request=${request.id}, payload=redacted)"
    }

    class Stopped(
        val reason: AgentStopReason,
        messages: List<ChatMessage>,
        /** Set before cancellation is rethrown when an in-flight write might have happened. */
        val uncertainCall: ToolCall? = null,
        val uncertainAction: ActionClass? = null,
        val clientFailure: ChatFailureDetails? = null,
    ) : AgentResult {
        override val messages: List<ChatMessage> = immutable(messages)
        val state: TaskState get() = when (reason) {
            AgentStopReason.UNKNOWN_WRITE -> TaskState.UNKNOWN
            AgentStopReason.CANCELLED -> TaskState.CANCELLED
            else -> TaskState.FAILED
        }
    }
}

internal class AgentContinuation(
    val owner: Any,
    messages: List<ChatMessage>,
    tools: List<ToolDefinition>,
    calls: List<ToolCall>,
    val nextIndex: Int,
    val rounds: Int,
) {
    val messages = immutable(messages)
    val tools = immutable(tools)
    val calls = immutable(calls)
    val consumed = AtomicBoolean(false)
}

private object RejectingToolExecutor : ToolExecutor {
    override suspend fun validate(call: ToolCall): ToolValidation = ToolValidation.Denied
    override suspend fun execute(call: ValidatedToolCall): ToolExecutionResult = ToolExecutionResult.KnownFailure
}

/**
 * Stateless across independent runs: no repository/task precondition, no global pending
 * approval lock. A blocked repository action cannot block a separate ordinary chat.
 * Calls are sequential, paired with one tool response each, and never dispatched before
 * host validation. Protected actions always require a scope+payload-bound approval token.
 * Limits stop rather than silently prune history. Unknown writes are never auto-replayed.
 *
 * After cancellation inspect lastStop AND the host's persisted operation ledger. execute
 * must persist write uncertainty itself for process death (no in-memory loop can do that).
 * Concurrent runs are supported, but lastStop is only a best-effort latest diagnostic;
 * use one loop per independently tracked run if the host needs cancellation attribution.
 */
class AgentLoop(
    private val client: ChatClient,
    private val executor: ToolExecutor = RejectingToolExecutor,
    val approvals: ApprovalAuthority = ApprovalAuthority(),
    private val limits: ProtocolLimits = ProtocolLimits(),
    private val maxToolRounds: Int = 8,
) {
    private val owner = Any()
    @Volatile var lastStop: AgentResult.Stopped? = null
        private set

    init { require(maxToolRounds in 0..64) { "Invalid tool round bound" } }

    suspend fun chat(text: String): AgentResult = run(listOf(ChatMessage.user(text)))

    suspend fun run(messages: List<ChatMessage>, tools: List<ToolDefinition> = emptyList()): AgentResult {
        val initial = messages.toMutableList()
        if (initial.none { it.role == ChatRole.SYSTEM && it.content == UntrustedRepositoryData.SYSTEM_GUIDANCE }) {
            initial.add(0, ChatMessage.system(UntrustedRepositoryData.SYSTEM_GUIDANCE))
        }
        return completeNext(initial, tools, 0)
    }

    suspend fun resume(pending: AgentResult.PendingApproval, token: ApprovalToken): AgentResult {
        val continuation = pending.continuation
        if (continuation.owner !== owner || !continuation.consumed.compareAndSet(false, true)) {
            // Invalid replay must not overwrite a previously recorded UNKNOWN write outcome.
            return AgentResult.Stopped(AgentStopReason.CONTINUATION_USED, pending.messages)
        }
        val call = continuation.calls[continuation.nextIndex]
        val validation = validate(call)
        if (validation == null) {
            approvals.revoke(pending.request)
            return stopRemaining(AgentStopReason.VALIDATION_FAILED, continuation)
        }
        val scope: ApprovalScope
        val hostPayload: String
        when (validation) {
            is ToolValidation.Ready -> { scope = validation.scope; hostPayload = validation.executionPayload }
            is ToolValidation.RequiresApproval -> { scope = validation.scope; hostPayload = validation.executionPayload }
            ToolValidation.Denied -> {
                approvals.revoke(pending.request)
                return stopRemaining(AgentStopReason.APPROVAL_REJECTED, continuation)
            }
        }
        val boundPayload = boundPayload(call, hostPayload)
        if (approvals.consume(token, pending.request, scope, boundPayload) != ApprovalResult.Granted) {
            return stopRemaining(AgentStopReason.APPROVAL_REJECTED, continuation)
        }
        val history = continuation.messages.toMutableList()
        val execution = execute(call, scope, hostPayload, true, history)
        if (execution is AgentResult.Stopped) return finishStopped(execution, continuation.calls, continuation.nextIndex + 1)
        return processCalls(history, continuation.tools, continuation.calls, continuation.nextIndex + 1, continuation.rounds)
    }

    suspend fun deny(pending: AgentResult.PendingApproval): AgentResult {
        val continuation = pending.continuation
        if (continuation.owner !== owner || !continuation.consumed.compareAndSet(false, true)) {
            // Invalid replay must not overwrite a previously recorded UNKNOWN write outcome.
            return AgentResult.Stopped(AgentStopReason.CONTINUATION_USED, pending.messages)
        }
        approvals.revoke(pending.request)
        val history = continuation.messages.toMutableList()
        history.add(ChatMessage.tool(pending.toolCall.id, errorOutput("APPROVAL_DENIED")))
        return processCalls(history, continuation.tools, continuation.calls, continuation.nextIndex + 1, continuation.rounds)
    }

    private suspend fun completeNext(history: MutableList<ChatMessage>, tools: List<ToolDefinition>, rounds: Int): AgentResult {
        try {
            // encodeRequest also bounds schemas/request bytes, for injected fake clients too.
            ChatJson.encodeRequest("host-model", CompletionRequest(history, tools), limits)
        } catch (_: ChatClientException) { return stop(AgentStopReason.CONTEXT_LIMIT, history) }
        currentCoroutineContext().ensureActive()
        val turn = try {
            client.complete(CompletionRequest(history, tools))
        } catch (cancelled: CancellationException) {
            stop(AgentStopReason.CANCELLED, history)
            throw cancelled
        } catch (error: ChatClientException) {
            return stop(AgentStopReason.CLIENT_FAILED, history, clientFailure =
                ChatFailureDetails(error.kind, error.statusCode, error.networkIssue))
        } catch (_: Exception) { return stop(AgentStopReason.CLIENT_FAILED, history) }
        val candidate = history.toMutableList()
        candidate.add(ChatMessage.assistant(turn.text, turn.toolCalls))
        try {
            ChatJson.validateConversation(candidate, limits, allowPendingTools = true)
            if (candidate.size + turn.toolCalls.size > limits.maxMessages) throw ChatClientException(ChatErrorKind.CONTEXT_LIMIT)
        } catch (_: ChatClientException) { return stop(AgentStopReason.CONTEXT_LIMIT, history) }
        if (turn.toolCalls.isEmpty()) return AgentResult.Completed(turn, candidate)
        if (rounds >= maxToolRounds) return stopRemaining(AgentStopReason.MAX_TOOL_ROUNDS,
            AgentContinuation(owner, candidate, tools, turn.toolCalls, 0, rounds))
        return processCalls(candidate, tools, turn.toolCalls, 0, rounds + 1)
    }

    private suspend fun processCalls(
        history: MutableList<ChatMessage>, tools: List<ToolDefinition>, calls: List<ToolCall>, start: Int, rounds: Int,
    ): AgentResult {
        for (index in start until calls.size) {
            currentCoroutineContext().ensureActive()
            try { ChatJson.validateConversation(history, limits, allowPendingTools = true) }
            catch (_: ChatClientException) { return stopRemaining(AgentStopReason.CONTEXT_LIMIT,
                AgentContinuation(owner, history, tools, calls, index, rounds)) }
            val call = calls[index]
            if (tools.none { it.name == call.name }) {
                history.add(ChatMessage.tool(call.id, errorOutput("TOOL_NOT_ADVERTISED")))
                continue
            }
            val validation = validate(call)
                ?: return stopRemaining(AgentStopReason.VALIDATION_FAILED, AgentContinuation(owner, history, tools, calls, index, rounds))
            when (validation) {
                ToolValidation.Denied -> history.add(ChatMessage.tool(call.id, errorOutput("TOOL_DENIED")))
                is ToolValidation.RequiresApproval -> {
                    val payload = boundPayload(call, validation.executionPayload)
                    val request = try { approvals.request(validation.scope, payload) }
                    catch (_: Exception) { return stopRemaining(AgentStopReason.VALIDATION_FAILED,
                        AgentContinuation(owner, history, tools, calls, index, rounds)) }
                    return AgentResult.PendingApproval(request, payload, AgentContinuation(owner, history, tools, calls, index, rounds))
                }
                is ToolValidation.Ready -> {
                    // Host mistakes cannot accidentally bypass mandatory write/run/private consent.
                    if (validation.scope.action != ActionClass.READ) return stopRemaining(AgentStopReason.VALIDATION_FAILED,
                        AgentContinuation(owner, history, tools, calls, index, rounds))
                    val execution = execute(call, validation.scope, validation.executionPayload, false, history)
                    if (execution is AgentResult.Stopped) return finishStopped(execution, calls, index + 1)
                }
            }
        }
        return completeNext(history, tools, rounds)
    }

    private suspend fun validate(call: ToolCall): ToolValidation? = try {
        executor.validate(call).also { result ->
            val payload = when (result) {
                is ToolValidation.Ready -> result.executionPayload
                is ToolValidation.RequiresApproval -> result.executionPayload
                ToolValidation.Denied -> ""
            }
            if (payload.utf8Size() > limits.maxArgumentsBytes) throw ChatClientException(ChatErrorKind.CONTEXT_LIMIT)
            if (result is ToolValidation.RequiresApproval && payload.isEmpty()) throw ChatClientException(ChatErrorKind.PROTOCOL)
        }
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { null }

    private suspend fun execute(
        call: ToolCall, scope: ApprovalScope, payload: String, approved: Boolean, history: MutableList<ChatMessage>,
    ): AgentResult.Stopped? {
        currentCoroutineContext().ensureActive()
        val result = try {
            executor.execute(ValidatedToolCall(call, scope, payload, approved))
        } catch (cancelled: CancellationException) {
            stop(if (scope.action.mayHaveWriteSideEffects) AgentStopReason.UNKNOWN_WRITE else AgentStopReason.CANCELLED,
                history, call.takeIf { scope.action.mayHaveWriteSideEffects }, scope.action.takeIf { it.mayHaveWriteSideEffects })
            throw cancelled
        } catch (_: Exception) {
            // A transport error during a write is not proof that the write failed.
            if (scope.action.mayHaveWriteSideEffects) ToolExecutionResult.Unknown else ToolExecutionResult.KnownFailure
        }
        when (result) {
            is ToolExecutionResult.Success -> {
                if (result.output.utf8Size() > limits.maxMessageBytes) {
                    history.add(ChatMessage.tool(call.id, errorOutput("TOOL_SUCCEEDED_OUTPUT_OMITTED")))
                    return stop(AgentStopReason.TOOL_OUTPUT_LIMIT, history)
                }
                val response = ChatMessage.tool(call.id, result.output)
                val candidate = history + response
                try { ChatJson.validateConversation(candidate, limits, allowPendingTools = true) }
                catch (_: ChatClientException) {
                    history.add(ChatMessage.tool(call.id, errorOutput("TOOL_SUCCEEDED_OUTPUT_OMITTED")))
                    return stop(AgentStopReason.CONTEXT_LIMIT, history)
                }
                history.add(response)
            }
            ToolExecutionResult.KnownFailure -> {
                history.add(ChatMessage.tool(call.id, errorOutput("TOOL_KNOWN_FAILURE")))
                return stop(AgentStopReason.TOOL_FAILED, history)
            }
            ToolExecutionResult.Unknown -> {
                history.add(ChatMessage.tool(call.id, errorOutput("TOOL_OUTCOME_UNKNOWN_NO_REPLAY")))
                return stop(if (scope.action.mayHaveWriteSideEffects) AgentStopReason.UNKNOWN_WRITE else AgentStopReason.TOOL_FAILED,
                    history, call.takeIf { scope.action.mayHaveWriteSideEffects }, scope.action.takeIf { it.mayHaveWriteSideEffects })
            }
        }
        return null
    }

    private fun boundPayload(call: ToolCall, hostPayload: String): String = buildJsonObject {
        put("tool_call", ChatJson.encodeToolCall(call))
        put("execution_payload", hostPayload)
    }.toString()

    private fun stopRemaining(reason: AgentStopReason, continuation: AgentContinuation): AgentResult.Stopped {
        val history = continuation.messages.toMutableList()
        for (index in continuation.nextIndex until continuation.calls.size) {
            history.add(ChatMessage.tool(continuation.calls[index].id, errorOutput("NOT_EXECUTED_${reason.name}")))
        }
        return stop(reason, history)
    }

    private fun finishStopped(stopped: AgentResult.Stopped, calls: List<ToolCall>, start: Int): AgentResult.Stopped {
        val history = stopped.messages.toMutableList()
        for (index in start until calls.size) history.add(ChatMessage.tool(calls[index].id, errorOutput("NOT_EXECUTED")))
        return stop(stopped.reason, history, stopped.uncertainCall, stopped.uncertainAction, stopped.clientFailure)
    }

    private fun stop(
        reason: AgentStopReason,
        history: List<ChatMessage>,
        call: ToolCall? = null,
        action: ActionClass? = null,
        clientFailure: ChatFailureDetails? = null,
    ): AgentResult.Stopped = AgentResult.Stopped(reason, history, call, action, clientFailure).also { lastStop = it }
}

private fun errorOutput(code: String): String = buildJsonObject { put("error", code) }.toString()
private fun <T> immutable(values: List<T>): List<T> = Collections.unmodifiableList(values.toList())
