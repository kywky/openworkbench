package dev.openworkbench.core.agent

import kotlinx.serialization.json.*

internal object ChatJson {
    private val json = Json { isLenient = false; ignoreUnknownKeys = true }

    fun encodeToolCall(call: ToolCall): JsonObject = buildJsonObject {
        put("id", call.id)
        put("type", "function")
        putJsonObject("function") {
            put("name", call.name)
            put("arguments", call.argumentsJson)
        }
    }

    fun encodeMessage(message: ChatMessage): JsonObject = buildJsonObject {
        put("role", message.role.name.lowercase())
        put("content", message.content?.let(::JsonPrimitive) ?: JsonNull)
        if (message.toolCalls.isNotEmpty()) put("tool_calls", JsonArray(message.toolCalls.map(::encodeToolCall)))
        message.toolCallId?.let { put("tool_call_id", it) }
    }

    fun encodeRequest(
        model: String,
        request: CompletionRequest,
        limits: ProtocolLimits,
        stream: Boolean = false,
        reasoning: ModelReasoning? = null,
    ): String {
        validateConversation(request.messages, limits)
        if (request.tools.size > limits.maxTools || request.tools.map { it.name }.distinct().size != request.tools.size) {
            throw ChatClientException(ChatErrorKind.CONTEXT_LIMIT)
        }
        request.tools.forEach {
            if (it.parametersJson.utf8Size() > limits.maxSchemaBytes || it.description.utf8Size() > limits.maxMessageBytes) {
                throw ChatClientException(ChatErrorKind.CONTEXT_LIMIT)
            }
            checkJsonDepth(it.parametersJson, limits.maxJsonDepth)
        }
        val encoded = buildJsonObject {
            put("model", model)
            put("stream", stream)
            when (reasoning) {
                null -> Unit
                is ModelReasoning.Effort -> put("reasoning_effort", reasoning.value)
                is ModelReasoning.Thinking -> putJsonObject("thinking") {
                    put("type", if (reasoning.enabled) "enabled" else "disabled")
                }
            }
            put("messages", JsonArray(request.messages.map(::encodeMessage)))
            if (request.tools.isNotEmpty()) {
                put("tools", JsonArray(request.tools.map { tool ->
                    buildJsonObject {
                        put("type", "function")
                        putJsonObject("function") {
                            put("name", tool.name)
                            put("description", tool.description)
                            put("parameters", tool.parameters)
                        }
                    }
                }))
            }
        }.toString()
        if (encoded.utf8Size() > limits.maxRequestBytes) throw ChatClientException(ChatErrorKind.REQUEST_TOO_LARGE)
        return encoded
    }

    /** No message may interrupt the complete response set for an assistant's tool_calls. */
    fun validateConversation(messages: List<ChatMessage>, limits: ProtocolLimits, allowPendingTools: Boolean = false) {
        if (messages.isEmpty() || messages.size > limits.maxMessages) throw ChatClientException(ChatErrorKind.CONTEXT_LIMIT)
        var bytes = 0L
        val outstanding = LinkedHashSet<String>()
        val seenIds = HashSet<String>()
        for (message in messages) {
            if ((message.content?.utf8Size() ?: 0) > limits.maxMessageBytes || message.toolCalls.size > limits.maxToolCalls) {
                throw ChatClientException(ChatErrorKind.CONTEXT_LIMIT)
            }
            bytes += encodeMessage(message).toString().utf8Size()
            if (bytes > limits.maxContextBytes) throw ChatClientException(ChatErrorKind.CONTEXT_LIMIT)
            if (message.role == ChatRole.TOOL) {
                if (!outstanding.remove(message.toolCallId)) throw ChatClientException(ChatErrorKind.PROTOCOL)
            } else {
                if (outstanding.isNotEmpty()) throw ChatClientException(ChatErrorKind.PROTOCOL)
                if (message.role == ChatRole.ASSISTANT) {
                    for (call in message.toolCalls) {
                        if (!seenIds.add(call.id)) throw ChatClientException(ChatErrorKind.PROTOCOL)
                        if (call.argumentsJson.utf8Size() > limits.maxArgumentsBytes) {
                            throw ChatClientException(ChatErrorKind.CONTEXT_LIMIT)
                        }
                        checkJsonDepth(call.argumentsJson, limits.maxJsonDepth)
                        outstanding.add(call.id)
                    }
                }
            }
        }
        if (!allowPendingTools && outstanding.isNotEmpty()) throw ChatClientException(ChatErrorKind.PROTOCOL)
    }

    fun decodeTurn(response: String, limits: ProtocolLimits): AssistantTurn {
        if (response.utf8Size() > limits.maxResponseBytes) throw ChatClientException(ChatErrorKind.RESPONSE_TOO_LARGE)
        try {
            checkJsonDepth(response, limits.maxJsonDepth)
            val root = json.parseToJsonElement(response).jsonObject
            val choices = root["choices"]?.jsonArray ?: throw ChatClientException(ChatErrorKind.PROTOCOL)
            val choice = choices.firstOrNull()?.jsonObject ?: throw ChatClientException(ChatErrorKind.PROTOCOL)
            val message = choice["message"]?.jsonObject ?: throw ChatClientException(ChatErrorKind.PROTOCOL)
            require(message["role"]?.jsonPrimitive?.content == "assistant")
            val text = optionalString(message["content"])
            if ((text?.utf8Size() ?: 0) > limits.maxMessageBytes) throw ChatClientException(ChatErrorKind.RESPONSE_TOO_LARGE)
            val callElements = when (val value = message["tool_calls"]) {
                null, JsonNull -> emptyList()
                is JsonArray -> value
                else -> throw ChatClientException(ChatErrorKind.PROTOCOL)
            }
            if (callElements.size > limits.maxToolCalls) throw ChatClientException(ChatErrorKind.PROTOCOL)
            val calls = callElements.map { element ->
                val call = element.jsonObject
                require(call["type"]?.jsonPrimitive?.content == "function")
                val function = call["function"]!!.jsonObject
                val rawArguments = requiredString(function["arguments"])
                if (rawArguments.utf8Size() > limits.maxArgumentsBytes) throw ChatClientException(ChatErrorKind.RESPONSE_TOO_LARGE)
                checkJsonDepth(rawArguments, limits.maxJsonDepth)
                ToolCall(requiredString(call["id"]), requiredString(function["name"]),
                    json.parseToJsonElement(rawArguments).jsonObject)
            }
            require(calls.map { it.id }.distinct().size == calls.size)
            val usage = root["usage"]?.takeUnless { it == JsonNull }?.jsonObject?.let { obj ->
                fun count(key: String): Int = obj[key]?.jsonPrimitive?.intOrNull?.also { require(it >= 0) }
                    ?: throw ChatClientException(ChatErrorKind.PROTOCOL)
                TokenUsage(count("prompt_tokens"), count("completion_tokens"), count("total_tokens"))
            }
            val finishReason = optionalString(choice["finish_reason"])
            require(finishReason == null || finishReason.length <= 128)
            return AssistantTurn(text, calls, usage, finishReason)
        } catch (error: ChatClientException) {
            throw error
        } catch (_: Exception) {
            // JSON parser messages may echo repository text; never attach the original cause.
            throw ChatClientException(ChatErrorKind.PROTOCOL)
        }
    }

    /**
     * Incremental SSE accumulator. Any malformed or oversized chunk aborts with a sanitized error:
     * server text and parse causes are never attached.
     */
    internal class StreamAccumulator(private val limits: ProtocolLimits) {
        private val json = Json { isLenient = false; ignoreUnknownKeys = true }
        private val text = StringBuilder()
        private val calls = LinkedHashMap<Int, MutableCall>()
        private var usage: TokenUsage? = null
        private var finishReason: String? = null
        private var bytes = 0L
        private var chunks = 0
        var sawPayload = false
            private set

        class MutableCall { var id: String? = null; var name: String? = null; val arguments = StringBuilder() }

        fun countBytes(value: Int) {
            bytes += value
            if (bytes > limits.maxResponseBytes) throw ChatClientException(ChatErrorKind.RESPONSE_TOO_LARGE)
        }

        fun text(): String = text.toString()

        /** Returns true when [DONE] was seen. A full non-delta completion is folded into the state. */
        fun accept(payload: String): Boolean {
            val trimmed = payload.trim()
            if (trimmed == "[DONE]") return true
            countBytes(trimmed.length)
            val root = try {
                checkJsonDepth(trimmed, limits.maxJsonDepth)
                json.parseToJsonElement(trimmed).jsonObject
            } catch (error: ChatClientException) {
                throw error
            } catch (_: Exception) {
                throw ChatClientException(ChatErrorKind.PROTOCOL)
            }
            chunks++
            sawPayload = true
            root["usage"]?.takeUnless { it == JsonNull }?.let { element ->
                val obj = element as? JsonObject ?: throw ChatClientException(ChatErrorKind.PROTOCOL)
                fun count(key: String): Int = (obj[key] as? JsonPrimitive)?.intOrNull?.takeIf { it >= 0 }
                    ?: throw ChatClientException(ChatErrorKind.PROTOCOL)
                usage = TokenUsage(count("prompt_tokens"), count("completion_tokens"), count("total_tokens"))
            }
            val choice = (root["choices"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return false
            (choice["finish_reason"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { finishReason = it }
            val message = choice["message"] as? JsonObject
            if (message != null) {
                // A provider ignored stream:true and sent one complete message.
                appendContent(message["content"])
                appendCalls(message["tool_calls"])
                return false
            }
            val delta = choice["delta"] as? JsonObject ?: return false
            appendContent(delta["content"])
            appendCalls(delta["tool_calls"])
            return false
        }

        private fun appendContent(element: JsonElement?) {
            if (element == null || element == JsonNull) return
            val piece = (element as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?: throw ChatClientException(ChatErrorKind.PROTOCOL)
            text.append(piece)
            if (text.length > limits.maxMessageBytes || text.toString().utf8Size() > limits.maxMessageBytes) {
                throw ChatClientException(ChatErrorKind.RESPONSE_TOO_LARGE)
            }
        }

        private fun appendCalls(element: JsonElement?) {
            if (element == null || element == JsonNull) return
            val array = element as? JsonArray ?: throw ChatClientException(ChatErrorKind.PROTOCOL)
            for ((position, entry) in array.withIndex()) {
                val obj = entry as? JsonObject ?: throw ChatClientException(ChatErrorKind.PROTOCOL)
                val index = (obj["index"] as? JsonPrimitive)?.intOrNull ?: position
                if (index < 0 || index >= limits.maxToolCalls) throw ChatClientException(ChatErrorKind.PROTOCOL)
                val call = calls.getOrPut(index) { MutableCall() }
                (obj["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { if (call.id == null) call.id = it }
                val function = obj["function"] as? JsonObject
                (function?.get("name") as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { if (call.name == null) call.name = it }
                (function?.get("arguments") as? JsonPrimitive)?.takeIf { it.isString }?.content?.let {
                    call.arguments.append(it)
                    if (call.arguments.toString().utf8Size() > limits.maxArgumentsBytes) {
                        throw ChatClientException(ChatErrorKind.RESPONSE_TOO_LARGE)
                    }
                }
                if (calls.size > limits.maxToolCalls) throw ChatClientException(ChatErrorKind.PROTOCOL)
            }
        }

        fun build(): AssistantTurn {
            val parsed = calls.toSortedMap().values.map { call ->
                val id = call.id ?: throw ChatClientException(ChatErrorKind.PROTOCOL)
                val name = call.name ?: throw ChatClientException(ChatErrorKind.PROTOCOL)
                val arguments = call.arguments.toString()
                if (arguments.utf8Size() > limits.maxArgumentsBytes) throw ChatClientException(ChatErrorKind.RESPONSE_TOO_LARGE)
                checkJsonDepth(arguments, limits.maxJsonDepth)
                val objectArguments = try {
                    json.parseToJsonElement(arguments).jsonObject
                } catch (_: Exception) {
                    throw ChatClientException(ChatErrorKind.PROTOCOL)
                }
                ToolCall(id, name, objectArguments)
            }
            if (parsed.map { it.id }.distinct().size != parsed.size) throw ChatClientException(ChatErrorKind.PROTOCOL)
            val body = if (text.isEmpty()) null else text.toString()
            if ((body?.utf8Size() ?: 0) > limits.maxMessageBytes) throw ChatClientException(ChatErrorKind.RESPONSE_TOO_LARGE)
            finishReason?.let { if (it.length > 128) throw ChatClientException(ChatErrorKind.PROTOCOL) }
            if (body == null && parsed.isEmpty()) throw ChatClientException(ChatErrorKind.PROTOCOL)
            return AssistantTurn(body, parsed, usage, finishReason)
        }
    }

    private fun requiredString(value: JsonElement?): String =
        (value as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw ChatClientException(ChatErrorKind.PROTOCOL)

    private fun optionalString(value: JsonElement?): String? =
        if (value == null || value == JsonNull) null else requiredString(value)
}
