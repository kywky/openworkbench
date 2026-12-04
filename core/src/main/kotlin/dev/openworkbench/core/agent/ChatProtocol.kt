package dev.openworkbench.core.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.util.Collections

/** All byte bounds are UTF-8 bounds. Context is rejected, never silently truncated across tool pairs. */
data class ProtocolLimits(
    val maxResponseBytes: Int = 2 * 1024 * 1024,
    val maxRequestBytes: Int = 2 * 1024 * 1024,
    val maxMessageBytes: Int = 64 * 1024,
    val maxContextBytes: Int = 512 * 1024,
    val maxMessages: Int = 128,
    val maxTools: Int = 64,
    val maxToolCalls: Int = 16,
    val maxArgumentsBytes: Int = 64 * 1024,
    val maxSchemaBytes: Int = 64 * 1024,
    val maxJsonDepth: Int = 64,
) {
    init {
        require(listOf(maxResponseBytes, maxRequestBytes, maxMessageBytes, maxContextBytes,
            maxMessages, maxTools, maxToolCalls, maxArgumentsBytes, maxSchemaBytes, maxJsonDepth).all { it > 0 }) {
            "Protocol limits must be positive"
        }
        require(maxResponseBytes <= 16 * 1024 * 1024 && maxRequestBytes <= 16 * 1024 * 1024 && maxJsonDepth <= 128) {
            "Protocol limits exceed hard bounds"
        }
    }
}

enum class ChatRole { SYSTEM, USER, ASSISTANT, TOOL }

/** Arguments are snapshotted as JSON text so mutable caller maps cannot alter approved payloads. */
class ToolCall(val id: String, val name: String, arguments: JsonObject) {
    private val argumentJson = arguments.toString()
    val arguments: JsonObject get() = Json.parseToJsonElement(argumentJson).jsonObject
    internal val argumentsJson: String get() = argumentJson

    init {
        require(id.matches(Regex("[A-Za-z0-9_-]{1,128}"))) { "Invalid tool call identifier" }
        require(validToolName(name)) { "Invalid tool name" }
        require(argumentJson.utf8Size() <= 1024 * 1024) { "Tool arguments exceed hard bound" }
        checkJsonDepth(argumentJson, 128)
    }

    /** Exact canonical wire payload bound by host approvals; includes id, name AND arguments. */
    fun approvalPayload(): String = ChatJson.encodeToolCall(this).toString()
    override fun toString(): String = "ToolCall(details=redacted)"
}

class ToolDefinition(val name: String, val description: String, parameters: JsonObject) {
    private val schemaJson = parameters.toString()
    val parameters: JsonObject get() = Json.parseToJsonElement(schemaJson).jsonObject
    internal val parametersJson: String get() = schemaJson

    init {
        require(validToolName(name)) { "Invalid tool name" }
        require(description.utf8Size() <= 64 * 1024 && schemaJson.utf8Size() <= 1024 * 1024) {
            "Tool definition exceeds hard bound"
        }
        checkJsonDepth(schemaJson, 128)
        require(parameters["type"]?.toString() == "\"object\"") { "Tool parameters must be an object schema" }
    }

    override fun toString(): String = "ToolDefinition(name=$name, schema=redacted)"
}

class ChatMessage private constructor(
    val role: ChatRole,
    val content: String?,
    toolCalls: List<ToolCall> = emptyList(),
    val toolCallId: String? = null,
) {
    val toolCalls: List<ToolCall> = Collections.unmodifiableList(toolCalls.toList())
    override fun toString(): String = "ChatMessage(role=$role, content=redacted, toolCalls=${toolCalls.size})"

    companion object {
        fun system(text: String) = ChatMessage(ChatRole.SYSTEM, text)
        fun user(text: String) = ChatMessage(ChatRole.USER, text)
        fun assistant(text: String?, toolCalls: List<ToolCall> = emptyList()): ChatMessage {
            require(text != null || toolCalls.isNotEmpty()) { "Assistant message must contain text or tool calls" }
            return ChatMessage(ChatRole.ASSISTANT, text, toolCalls)
        }
        fun tool(callId: String, result: String): ChatMessage {
            require(callId.matches(Regex("[A-Za-z0-9_-]{1,128}"))) { "Invalid tool response identifier" }
            return ChatMessage(ChatRole.TOOL, result, toolCallId = callId)
        }
    }
}

data class TokenUsage(val promptTokens: Int, val completionTokens: Int, val totalTokens: Int) {
    init { require(promptTokens >= 0 && completionTokens >= 0 && totalTokens >= 0) { "Invalid token usage" } }
}

class AssistantTurn(
    val text: String?,
    toolCalls: List<ToolCall> = emptyList(),
    val usage: TokenUsage? = null,
    val finishReason: String? = null,
) {
    val toolCalls: List<ToolCall> = Collections.unmodifiableList(toolCalls.toList())
    init { require(text != null || toolCalls.isNotEmpty()) { "Assistant turn is empty" } }
    override fun toString(): String = "AssistantTurn(text=redacted, toolCalls=${toolCalls.size}, usage=$usage)"
}

class CompletionRequest(messages: List<ChatMessage>, tools: List<ToolDefinition> = emptyList()) {
    val messages: List<ChatMessage> = Collections.unmodifiableList(messages.toList())
    val tools: List<ToolDefinition> = Collections.unmodifiableList(tools.toList())
    override fun toString(): String = "CompletionRequest(messages=${messages.size}, tools=${tools.size})"
}

fun interface ChatClient {
    suspend fun complete(request: CompletionRequest): AssistantTurn
}

/**
 * Optional streaming capability. [onText] receives the CUMULATIVE assistant text so far and may be
 * called many times from a background thread; it must never be treated as a completed answer.
 * Implementations fall back to a single non-streaming request when a provider ignores streaming.
 */
interface StreamingChatClient : ChatClient {
    suspend fun completeStreaming(request: CompletionRequest, onText: (String) -> Unit): AssistantTurn
}

enum class ChatErrorKind { NETWORK, HTTP, RESPONSE_TOO_LARGE, REQUEST_TOO_LARGE, CONTEXT_LIMIT, PROTOCOL, PROVIDER_FAILED, INCOMPLETE_RESPONSE }
enum class ChatNetworkIssue { TIMEOUT, DNS, TLS, CONNECTION, OTHER }

/** Value-only diagnostics: no exception, URL, body or provider-controlled text survives. */
data class ChatFailureDetails(
    val kind: ChatErrorKind,
    val statusCode: Int? = null,
    val networkIssue: ChatNetworkIssue? = null,
)

/** Never includes endpoint, headers, server body, repository text, or the underlying exception. */
class ChatClientException(
    val kind: ChatErrorKind,
    val statusCode: Int? = null,
    val networkIssue: ChatNetworkIssue? = null,
) : Exception("Chat completion failed: ${kind.name}" + (statusCode?.let { " (HTTP $it)" } ?: ""))

internal fun validToolName(name: String): Boolean = name.matches(Regex("[A-Za-z0-9_-]{1,64}"))
internal fun String.utf8Size(): Int {
    // Count before encoding so rejecting a giant host message does not allocate a giant byte array.
    var bytes = 0L
    var index = 0
    while (index < length) {
        val char = this[index++]
        bytes += when {
            char.code <= 0x7f -> 1
            char.code <= 0x7ff -> 2
            Character.isHighSurrogate(char) && index < length && Character.isLowSurrogate(this[index]) -> {
                index++
                4
            }
            Character.isSurrogate(char) -> 1 // JVM UTF-8 encoder replaces unpaired surrogates with '?'.
            else -> 3
        }
        if (bytes >= Int.MAX_VALUE) return Int.MAX_VALUE
    }
    return bytes.toInt()
}

/** Prevents deeply nested untrusted JSON from exhausting parser stacks. Syntax is checked by Json. */
internal fun checkJsonDepth(text: String, maximum: Int) {
    var depth = 0
    var inString = false
    var escaped = false
    for (char in text) {
        if (inString) {
            if (escaped) escaped = false
            else if (char == '\\') escaped = true
            else if (char == '"') inString = false
        } else {
            when (char) {
                '"' -> inString = true
                '{', '[' -> {
                    depth++
                    if (depth > maximum) throw ChatClientException(ChatErrorKind.PROTOCOL)
                }
                '}', ']' -> {
                    depth--
                    if (depth < 0) throw ChatClientException(ChatErrorKind.PROTOCOL)
                }
            }
        }
    }
    if (inString || depth != 0) throw ChatClientException(ChatErrorKind.PROTOCOL)
}
