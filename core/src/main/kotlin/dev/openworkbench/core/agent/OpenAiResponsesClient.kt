package dev.openworkbench.core.agent

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import okio.BufferedSource
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Stateless text/function Responses transport. Never requests/replays opaque reasoning, stores a
 * response ID, or executes a tool. Host/AgentLoop owns consent and execution. Some reasoning models
 * require opaque reasoning in tool continuations and are intentionally not fully supported here.
 * Injected clients must not contain logging/replaying interceptors.
 * Protocol: https://developers.openai.com/api/docs/guides/function-calling
 */
class OpenAiResponsesClient(
    private val config: OpenAiConfig,
    httpClient: OkHttpClient = OkHttpClient(),
) : StreamingChatClient {
    private val endpoint = config.endpoint.newBuilder().encodedPath(
        config.endpoint.encodedPath.removeSuffix("/chat/completions").trimEnd('/').let {
            if (it.endsWith("/responses")) it else "$it/responses"
        }
    ).build()
    private val client = httpClient.newBuilder()
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .authenticator(Authenticator.NONE).proxyAuthenticator(Authenticator.NONE)
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).callTimeout(90, TimeUnit.SECONDS)
        // OkHttp otherwise follows up a 503 Retry-After: 0 even with connection retries disabled.
        .addNetworkInterceptor { chain ->
            val response = chain.proceed(chain.request())
            if (response.code == 503 && response.header("Retry-After") == "0")
                response.newBuilder().header("Retry-After", "1").build() else response
        }.build()

    override suspend fun complete(request: CompletionRequest): AssistantTurn = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        execute(buildRequest(request, false)) { response ->
            checkHttp(response)
            ResponsesJson.decode(readBody(response), config.limits)
        }
    }

    override suspend fun completeStreaming(request: CompletionRequest, onText: (String) -> Unit): AssistantTurn = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        try {
            execute(buildRequest(request, true)) { response ->
                if (!response.isSuccessful) {
                    // Only an explicit structured rejection of the stream parameter may fall back.
                    // Never replay 401/403/429/5xx, network failures, or any started SSE response.
                    if (response.code == 400 && explicitlyRejectsStream(response)) throw StreamRefused()
                    checkHttp(response)
                }
                if (!response.header("Content-Type").orEmpty().substringBefore(';').trim().equals("text/event-stream", true)) {
                    ResponsesJson.decode(readBody(response), config.limits)
                } else readEvents(response, onText)
            }
        } catch (_: StreamRefused) {
            currentCoroutineContext().ensureActive()
            complete(request)
        }
    }

    private class StreamRefused : Exception()
    private fun checkHttp(response: Response) {
        if (!response.isSuccessful) throw ChatClientException(ChatErrorKind.HTTP, response.code)
    }

    private fun explicitlyRejectsStream(response: Response): Boolean = try {
        val root = ResponsesJson.parse(readBody(response), config.limits)
        val error = root["error"] as? JsonObject
        ResponsesJson.optionalString(error?.get("param")) == "stream" &&
            ResponsesJson.optionalString(error?.get("code")) in setOf("unsupported_parameter", "unsupported_value")
    } catch (_: Exception) { false }

    private fun buildRequest(request: CompletionRequest, stream: Boolean): Request = Request.Builder()
        .url(endpoint).header("Authorization", "Bearer ${config.secret}")
        .header("Accept", if (stream) "text/event-stream" else "application/json")
        .post(ResponsesJson.encode(config, request, stream).toRequestBody("application/json; charset=utf-8".toMediaType()))
        .build()

    private suspend fun execute(request: Request, read: (Response) -> AssistantTurn): AssistantTurn = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(ChatClientException(ChatErrorKind.NETWORK, networkIssue = chatNetworkIssue(e)))
            }
            override fun onResponse(call: Call, response: Response) {
                try {
                    val result = response.use { read(it) }
                    if (continuation.isActive) continuation.resume(result)
                } catch (error: StreamRefused) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                } catch (error: ChatClientException) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                } catch (error: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(ChatClientException(ChatErrorKind.NETWORK, networkIssue = chatNetworkIssue(error)))
                } catch (_: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(ChatClientException(ChatErrorKind.PROTOCOL))
                }
            }
        })
    }

    private fun readBody(response: Response): String {
        val body = response.body ?: throw ChatClientException(ChatErrorKind.PROTOCOL)
        val maximum = config.limits.maxResponseBytes
        if (body.contentLength() > maximum) throw ChatClientException(ChatErrorKind.RESPONSE_TOO_LARGE)
        val buffer = Buffer()
        while (true) {
            val remaining = maximum.toLong() + 1 - buffer.size
            if (remaining <= 0) throw ChatClientException(ChatErrorKind.RESPONSE_TOO_LARGE)
            val count = body.source().read(buffer, minOf(8192L, remaining))
            if (count == -1L) break
            if (buffer.size > maximum) throw ChatClientException(ChatErrorKind.RESPONSE_TOO_LARGE)
        }
        return decodeUtf8(buffer.readByteArray())
    }

    private fun decodeUtf8(bytes: ByteArray): String = try {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: Exception) { throw ChatClientException(ChatErrorKind.PROTOCOL) }

    /** Read bounded bytes BEFORE decoding a line, including comments and event headers in quota. */
    private class EventLines(private val source: BufferedSource, private val maximum: Int) {
        private var count = 0
        fun next(): ByteArray? {
            val line = Buffer()
            while (!source.exhausted()) {
                val byte = source.readByte()
                if (++count > maximum) throw ChatClientException(ChatErrorKind.RESPONSE_TOO_LARGE)
                if (byte == 10.toByte()) return line.readByteArray()
                line.writeByte(byte.toInt())
            }
            return if (line.size == 0L) null else line.readByteArray()
        }
    }

    private fun readEvents(response: Response, onText: (String) -> Unit): AssistantTurn {
        val body = response.body ?: throw ChatClientException(ChatErrorKind.PROTOCOL)
        if (body.contentLength() > config.limits.maxResponseBytes) throw ChatClientException(ChatErrorKind.RESPONSE_TOO_LARGE)
        val lines = EventLines(body.source(), config.limits.maxResponseBytes)
        val accumulator = ResponsesJson.Events(config.limits, onText)
        val data = StringBuilder()
        var eventName: String? = null
        while (true) {
            val bytes = lines.next()
            val line = bytes?.let(::decodeUtf8)?.removeSuffix("\r")
            if (line == null || line.isEmpty()) {
                if (data.isNotEmpty()) {
                    val result = accumulator.accept(data.toString().removeSuffix("\n"), eventName)
                    if (result != null) return result
                    data.setLength(0)
                }
                eventName = null
                if (line == null) break
            } else if (line.startsWith("data:")) {
                data.append(line.removePrefix("data:").removePrefix(" ")).append('\n')
            } else if (line.startsWith("event:")) {
                eventName = line.removePrefix("event:").trim().also { if (it.length > 128) throw ChatClientException(ChatErrorKind.PROTOCOL) }
            }
        }
        // EOF, [DONE], or arbitrary deltas cannot substitute for a completed full response.
        throw ChatClientException(if (accumulator.hasOutput) ChatErrorKind.INCOMPLETE_RESPONSE else ChatErrorKind.PROTOCOL)
    }
}

internal object ResponsesJson {
    private val json = Json { isLenient = false; ignoreUnknownKeys = true }
    private fun protocol(): Nothing = throw ChatClientException(ChatErrorKind.PROTOCOL)
    fun optionalString(value: JsonElement?): String? = if (value == null || value == JsonNull) null else string(value)
    private fun string(value: JsonElement?): String = (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: protocol()
    private fun unicode(value: String) {
        var index = 0
        while (index < value.length) {
            val c = value[index++]
            if (Character.isHighSurrogate(c)) {
                if (index >= value.length || !Character.isLowSurrogate(value[index++])) protocol()
            } else if (Character.isLowSurrogate(c)) protocol()
        }
    }
    private fun strings(value: JsonElement) {
        when (value) {
            is JsonObject -> value.forEach { (key, v) -> unicode(key); strings(v) }
            is JsonArray -> value.forEach(::strings)
            is JsonPrimitive -> if (value.isString) unicode(value.content)
        }
    }
    fun parse(value: String, limits: ProtocolLimits): JsonObject {
        if (value.utf8Size() > limits.maxResponseBytes) throw ChatClientException(ChatErrorKind.RESPONSE_TOO_LARGE)
        return try { checkJsonDepth(value, limits.maxJsonDepth); json.parseToJsonElement(value) as? JsonObject ?: protocol() }
        catch (e: ChatClientException) { throw e } catch (_: Exception) { protocol() }
    }
    fun encode(config: OpenAiConfig, request: CompletionRequest, stream: Boolean): String {
        if (config.reasoning is ModelReasoning.Thinking) protocol()
        unicode(config.model)
        // Existing canonical pairing/count/schema/context validation remains the authority.
        ChatJson.encodeRequest(config.model, request, config.limits)
        request.messages.forEach { message ->
            message.content?.let(::unicode)
            message.toolCalls.forEach { strings(it.arguments) }
        }
        request.tools.forEach { unicode(it.description); strings(it.parameters) }
        val input = buildJsonArray {
            request.messages.forEach { message ->
                if (message.role == ChatRole.TOOL) add(buildJsonObject {
                    put("type", "function_call_output"); put("call_id", message.toolCallId!!); put("output", message.content.orEmpty())
                }) else {
                    message.content?.let { text -> add(buildJsonObject { put("role", message.role.name.lowercase()); put("content", text) }) }
                    message.toolCalls.forEach { call -> add(buildJsonObject {
                        put("type", "function_call"); put("call_id", call.id); put("name", call.name); put("arguments", call.argumentsJson)
                    }) }
                }
            }
        }
        if (input.toString().utf8Size() > config.limits.maxContextBytes) throw ChatClientException(ChatErrorKind.CONTEXT_LIMIT)
        val encoded = buildJsonObject {
            put("model", config.model); put("store", false); put("stream", stream); put("input", input)
            (config.reasoning as? ModelReasoning.Effort)?.let { effort -> putJsonObject("reasoning") { put("effort", effort.value) } }
            if (request.tools.isNotEmpty()) put("tools", buildJsonArray { request.tools.forEach { tool -> add(buildJsonObject {
                put("type", "function"); put("name", tool.name); put("description", tool.description); put("parameters", tool.parameters)
                // Do not silently impose strict schema requirements on the host's existing tools.
                put("strict", false)
            }) } })
        }.toString()
        if (encoded.utf8Size() > config.limits.maxRequestBytes) throw ChatClientException(ChatErrorKind.REQUEST_TOO_LARGE)
        return encoded
    }

    fun decode(value: String, limits: ProtocolLimits): AssistantTurn = decode(parse(value, limits), limits)
    private fun decode(root: JsonObject, limits: ProtocolLimits): AssistantTurn = try {
        if (string(root["object"]) != "response") protocol()
        when (string(root["status"])) {
            "completed" -> Unit
            "failed" -> throw ChatClientException(ChatErrorKind.PROVIDER_FAILED)
            "incomplete", "in_progress", "queued" -> throw ChatClientException(ChatErrorKind.INCOMPLETE_RESPONSE)
            else -> protocol()
        }
        if (root["error"] != null && root["error"] != JsonNull) protocol()
        if (root["incomplete_details"] != null && root["incomplete_details"] != JsonNull) protocol()
        val output = root["output"] as? JsonArray ?: protocol()
        if (output.size > limits.maxMessages + limits.maxToolCalls) protocol()
        val ids = mutableSetOf<String>()
        val calls = mutableListOf<JsonObject>()
        val text = StringBuilder()
        var hasText = false
        for (element in output) {
            val item = element as? JsonObject ?: protocol()
            optionalString(item["id"])?.let { if (it.length > 256 || !ids.add(it)) protocol() }
            when (string(item["type"])) {
                "reasoning" -> Unit // Do not inspect, persist or forward opaque contents/summary.
                "message" -> {
                    if (string(item["role"]) != "assistant" || string(item["status"]) != "completed") protocol()
                    val content = item["content"] as? JsonArray ?: protocol()
                    for (part in content) {
                        val obj = part as? JsonObject ?: protocol()
                        val chunk = when (string(obj["type"])) {
                            "output_text" -> string(obj["text"])
                            "refusal" -> string(obj["refusal"])
                            else -> protocol()
                        }
                        unicode(chunk); text.append(chunk); hasText = true
                        if (text.toString().utf8Size() > limits.maxMessageBytes) throw ChatClientException(ChatErrorKind.RESPONSE_TOO_LARGE)
                    }
                }
                "function_call" -> {
                    optionalString(item["status"])?.let { if (it != "completed") protocol() }
                    val arguments = string(item["arguments"]); unicode(arguments)
                    if (arguments.utf8Size() > limits.maxArgumentsBytes) throw ChatClientException(ChatErrorKind.RESPONSE_TOO_LARGE)
                    checkJsonDepth(arguments, limits.maxJsonDepth)
                    val parsed = json.parseToJsonElement(arguments) as? JsonObject ?: protocol()
                    strings(parsed)
                    calls += buildJsonObject {
                        put("id", string(item["call_id"])); put("type", "function")
                        putJsonObject("function") { put("name", string(item["name"])); put("arguments", arguments) }
                    }
                    if (calls.size > limits.maxToolCalls) protocol()
                }
                else -> protocol() // Never pretend unknown hosted/tool output was executed locally.
            }
        }
        val normalized = buildJsonObject {
            put("choices", buildJsonArray { add(buildJsonObject {
                putJsonObject("message") { put("role", "assistant"); put("content", if (hasText) JsonPrimitive(text.toString()) else JsonNull); put("tool_calls", JsonArray(calls)) }
                put("finish_reason", if (calls.isEmpty()) "stop" else "tool_calls")
            }) })
            root["usage"]?.takeUnless { it == JsonNull }?.let { usage ->
                val obj = usage as? JsonObject ?: protocol()
                fun count(key: String): Int {
                    val p = obj[key] as? JsonPrimitive ?: protocol()
                    if (p.isString || !p.content.matches(Regex("[0-9]+"))) protocol()
                    return p.intOrNull?.takeIf { it >= 0 } ?: protocol()
                }
                putJsonObject("usage") { put("prompt_tokens", count("input_tokens")); put("completion_tokens", count("output_tokens")); put("total_tokens", count("total_tokens")) }
            }
        }
        ChatJson.decodeTurn(normalized.toString(), limits)
    } catch (e: ChatClientException) { throw e } catch (_: Exception) { protocol() }

    internal class Events(private val limits: ProtocolLimits, private val onText: (String) -> Unit) {
        private class Item(val id: String, val type: String, val callId: String?, val name: String?, initialArguments: String) {
            val arguments = StringBuilder(initialArguments)
            var hadArguments = initialArguments.isNotEmpty()
            var argumentsDone = false
            var itemDone = false
        }
        private val items = linkedMapOf<Int, Item>()
        private val textParts = linkedMapOf<Pair<Int, Int>, StringBuilder>()
        private val doneText = mutableSetOf<Pair<Int, Int>>()
        private val text = StringBuilder()
        private var events = 0
        val hasOutput: Boolean get() = items.isNotEmpty()
        private fun index(value: JsonElement?): Int {
            val p = value as? JsonPrimitive ?: protocol()
            if (p.isString || !p.content.matches(Regex("[0-9]+"))) protocol()
            return p.intOrNull?.takeIf { it in 0 until limits.maxMessages + limits.maxToolCalls } ?: protocol()
        }
        private fun selected(root: JsonObject, type: String): Pair<Int, Item> {
            val i = index(root["output_index"])
            val item = items[i] ?: protocol()
            if (item.type != type || string(root["item_id"]) != item.id || item.itemDone) protocol()
            return i to item
        }
        fun accept(payload: String, eventName: String?): AssistantTurn? {
            return try {
            if (++events > 10000 || payload.trim() == "[DONE]") protocol()
            val root = parse(payload, limits)
            val type = string(root["type"])
            if (eventName != null && eventName != type) protocol()
            when (type) {
                "response.failed", "error", "response.error" -> throw ChatClientException(ChatErrorKind.PROVIDER_FAILED)
                "response.incomplete" -> throw ChatClientException(ChatErrorKind.INCOMPLETE_RESPONSE)
                "response.output_item.added" -> {
                    val i = index(root["output_index"])
                    val item = root["item"] as? JsonObject ?: protocol()
                    val id = string(item["id"]); if (id.isEmpty() || id.length > 256 || items.values.any { it.id == id } || i in items) protocol()
                    val kind = string(item["type"])
                    if (kind !in setOf("message", "function_call", "reasoning")) protocol()
                    val arguments = if (kind == "function_call") string(item["arguments"]) else ""
                    unicode(arguments)
                    if (arguments.utf8Size() > limits.maxArgumentsBytes) throw ChatClientException(ChatErrorKind.RESPONSE_TOO_LARGE)
                    items[i] = Item(id, kind, if (kind == "function_call") string(item["call_id"]) else null,
                        if (kind == "function_call") string(item["name"]) else null, arguments)
                    if (items.values.count { it.type == "function_call" } > limits.maxToolCalls) protocol()
                }
                "response.output_text.delta" -> {
                    val (i, item) = selected(root, "message")
                    val key = i to index(root["content_index"])
                    if (key in doneText || item.itemDone) protocol()
                    val delta = string(root["delta"]); unicode(delta)
                    textParts.getOrPut(key) { StringBuilder() }.append(delta); text.append(delta)
                    if (text.toString().utf8Size() > limits.maxMessageBytes) throw ChatClientException(ChatErrorKind.RESPONSE_TOO_LARGE)
                    onText(text.toString())
                }
                "response.output_text.done" -> {
                    val (i, _) = selected(root, "message")
                    val key = i to index(root["content_index"])
                    if (!doneText.add(key)) protocol()
                    val full = string(root["text"]); unicode(full)
                    if (textParts[key]?.toString() != full) protocol()
                }
                "response.function_call_arguments.delta" -> {
                    val (_, item) = selected(root, "function_call")
                    if (item.argumentsDone) protocol()
                    val delta = string(root["delta"]); unicode(delta)
                    item.arguments.append(delta); item.hadArguments = true
                    if (item.arguments.toString().utf8Size() > limits.maxArgumentsBytes) throw ChatClientException(ChatErrorKind.RESPONSE_TOO_LARGE)
                }
                "response.function_call_arguments.done" -> {
                    val (_, item) = selected(root, "function_call")
                    if (item.argumentsDone) protocol()
                    val full = string(root["arguments"]); unicode(full)
                    if (full.utf8Size() > limits.maxArgumentsBytes) throw ChatClientException(ChatErrorKind.RESPONSE_TOO_LARGE)
                    if (item.hadArguments && item.arguments.toString() != full) protocol()
                    if (!item.hadArguments) item.arguments.append(full)
                    item.hadArguments = true; item.argumentsDone = true
                }
                "response.output_item.done" -> {
                    val i = index(root["output_index"])
                    val item = items[i] ?: protocol()
                    if (item.itemDone) protocol()
                    verifyItem(item, root["item"] as? JsonObject ?: protocol())
                    item.itemDone = true
                }
                "response.completed" -> {
                    val response = root["response"] as? JsonObject ?: protocol()
                    val turn = decode(response, limits)
                    val output = response["output"] as? JsonArray ?: protocol()
                    items.forEach { (i, item) -> verifyItem(item, output.getOrNull(i) as? JsonObject ?: protocol()) }
                    textParts.forEach { (key, partial) ->
                        val message = output.getOrNull(key.first) as? JsonObject ?: protocol()
                        val part = (message["content"] as? JsonArray)?.getOrNull(key.second) as? JsonObject ?: protocol()
                        if (string(part["type"]) != "output_text" || string(part["text"]) != partial.toString()) protocol()
                    }
                    if (textParts.isNotEmpty() && turn.text != text.toString()) protocol()
                    return turn
                }
                else -> Unit // Bounded progress/content-part/reasoning events are not model output.
            }
            null
            } catch (e: ChatClientException) { throw e } catch (_: Exception) { protocol() }
        }

        private fun verifyItem(item: Item, final: JsonObject) {
            if (string(final["id"]) != item.id || string(final["type"]) != item.type) protocol()
            if (item.type == "function_call") {
                if (string(final["call_id"]) != item.callId || string(final["name"]) != item.name) protocol()
                if (item.hadArguments && string(final["arguments"]) != item.arguments.toString()) protocol()
            }
        }
    }
}
