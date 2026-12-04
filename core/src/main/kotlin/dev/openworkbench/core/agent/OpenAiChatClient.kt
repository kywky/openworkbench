package dev.openworkbench.core.agent

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Classify only trusted types; never inspect messages, causes, hosts or response bodies. */
internal fun chatNetworkIssue(error: IOException): ChatNetworkIssue = when (error) {
    is SocketTimeoutException, is InterruptedIOException -> ChatNetworkIssue.TIMEOUT
    is UnknownHostException -> ChatNetworkIssue.DNS
    is SSLException -> ChatNetworkIssue.TLS
    is ConnectException -> ChatNetworkIssue.CONNECTION
    else -> ChatNetworkIssue.OTHER
}

/** Do not persist or log this object. Only HTTPS is usable outside explicit loopback tests. */
class OpenAiConfig(
    baseUrl: String,
    apiKey: String,
    val model: String,
    val limits: ProtocolLimits = ProtocolLimits(),
    allowHttpForTests: Boolean = false,
    /** Explicitly supported service/model options only; null preserves the legacy request shape. */
    val reasoning: ModelReasoning? = null,
) {
    val endpoint: HttpUrl
    internal val secret: String = apiKey

    init {
        require(baseUrl.length <= 2048) { "Invalid chat endpoint" }
        val url = baseUrl.toHttpUrlOrNull() ?: throw IllegalArgumentException("Invalid chat endpoint")
        require(url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null) {
            "Chat endpoint cannot contain credentials, query or fragment"
        }
        require(url.scheme == "https" || (allowHttpForTests && url.scheme == "http" &&
            url.host in setOf("localhost", "127.0.0.1", "::1"))) { "HTTPS is required for chat endpoints" }
        require(apiKey.isNotBlank() && apiKey.length <= 8192 && apiKey.none { it.code < 33 || it.code > 126 }) {
            "Invalid API credential"
        }
        require(model.isNotBlank() && model.length <= 256 && model.none(Character::isISOControl)) {
            "Invalid model identifier"
        }
        val basePath = url.encodedPath.trimEnd('/')
        val endpointPath = if (basePath.endsWith("/chat/completions")) basePath else "$basePath/chat/completions"
        endpoint = url.newBuilder().encodedPath(endpointPath).build()
    }

    override fun toString(): String = "OpenAiConfig(endpoint=redacted, credential=redacted, model=redacted)"
}

/**
 * Real OpenAI-compatible chat completions transport. [complete] is non-streaming; [completeStreaming]
 * consumes server-sent events and reports cumulative text, falling back to one non-streaming request
 * when the provider ignores or rejects streaming before any content was delivered.
 * Redirects and automatic connection retries are disabled; cancellation cancels the OkHttp
 * call, including response-body reads. Errors never attach a server body or network cause.
 * If injecting an OkHttpClient, the host must NOT add credential/body logging interceptors.
 * The host also owns private-context consent before sending repository text to this client.
 */
class OpenAiChatClient(
    private val config: OpenAiConfig,
    httpClient: OkHttpClient = OkHttpClient(),
) : StreamingChatClient {
    private val client = httpClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(90, TimeUnit.SECONDS)
        .build()

    /**
     * Streams SSE deltas. Any content already reported makes the attempt non-retryable: a break after
     * partial text fails instead of silently re-requesting, so text is never duplicated or double-billed.
     */
    override suspend fun completeStreaming(request: CompletionRequest, onText: (String) -> Unit): AssistantTurn = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        val encoded = ChatJson.encodeRequest(config.model, request, config.limits, stream = true, reasoning = config.reasoning)
        val httpRequest = Request.Builder()
            .url(config.endpoint)
            .header("Authorization", "Bearer ${config.secret}")
            .header("Accept", "text/event-stream")
            .post(encoded.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        var delivered = false
        try {
            streamOnce(httpRequest) { cumulative -> delivered = true; onText(cumulative) }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: ChatClientException) {
            // Retry only when the provider clearly refused streaming (HTTP). A corrupt SSE stream or a
            // network failure is surfaced instead of silently re-requesting the same prompt.
            if (delivered || error.kind != ChatErrorKind.HTTP) throw error
            // Providers that do not implement SSE commonly reject stream:true. Retry exactly once as
            // a plain request; nothing was shown to the user yet, so no text can be duplicated.
            complete(request)
        }
    }

    private suspend fun streamOnce(httpRequest: Request, onText: (String) -> Unit): AssistantTurn = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(httpRequest)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(
                    ChatClientException(ChatErrorKind.NETWORK, networkIssue = chatNetworkIssue(e)))
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val turn = response.use { readStream(it, onText) }
                    if (continuation.isActive) continuation.resume(turn)
                } catch (error: ChatClientException) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                } catch (_: kotlinx.coroutines.CancellationException) {
                    if (continuation.isActive) continuation.resumeWithException(ChatClientException(ChatErrorKind.NETWORK))
                } catch (error: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(
                        ChatClientException(ChatErrorKind.NETWORK, networkIssue = chatNetworkIssue(error)))
                } catch (_: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(ChatClientException(ChatErrorKind.PROTOCOL))
                }
            }
        })
    }

    private fun readStream(response: Response, onText: (String) -> Unit): AssistantTurn {
        if (!response.isSuccessful) throw ChatClientException(ChatErrorKind.HTTP, response.code)
        val body = response.body ?: throw ChatClientException(ChatErrorKind.PROTOCOL)
        val type = response.header("Content-Type").orEmpty().lowercase()
        if (!type.contains("event-stream")) {
            // Server ignored streaming and returned one ordinary JSON body.
            return ChatJson.decodeTurn(readBounded(body.source()), config.limits)
        }
        val accumulator = ChatJson.StreamAccumulator(config.limits)
        val source = body.source()
        var finished = false
        while (!finished) {
            val line = source.readUtf8Line() ?: break
            accumulator.countBytes(line.length)
            if (line.isEmpty() || line.startsWith(":") || line.startsWith("event:") || line.startsWith("id:") || line.startsWith("retry:")) continue
            if (!line.startsWith("data:")) continue
            val payload = line.removePrefix("data:").removePrefix(" ")
            if (accumulator.accept(payload)) { finished = true; break }
            onText(accumulator.text())
        }
        if (!accumulator.sawPayload) throw ChatClientException(ChatErrorKind.PROTOCOL)
        return accumulator.build()
    }

    private fun readBounded(source: okio.BufferedSource): String {
        val limit = config.limits.maxResponseBytes
        val buffer = Buffer()
        while (true) {
            val remaining = limit.toLong() + 1 - buffer.size
            if (remaining <= 0) throw ChatClientException(ChatErrorKind.RESPONSE_TOO_LARGE)
            val read = source.read(buffer, minOf(8192L, remaining))
            if (read == -1L) break
            if (buffer.size > limit) throw ChatClientException(ChatErrorKind.RESPONSE_TOO_LARGE)
        }
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return decoder.decode(ByteBuffer.wrap(buffer.readByteArray())).toString()
    }

    override suspend fun complete(request: CompletionRequest): AssistantTurn = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        val encoded = ChatJson.encodeRequest(config.model, request, config.limits, reasoning = config.reasoning)
        val httpRequest = Request.Builder()
            .url(config.endpoint)
            .header("Authorization", "Bearer ${config.secret}")
            .header("Accept", "application/json")
            .post(encoded.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        val responseText = execute(client.newCall(httpRequest))
        currentCoroutineContext().ensureActive()
        ChatJson.decodeTurn(responseText, config.limits)
    }

    private suspend fun execute(call: Call): String = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(
                    ChatClientException(ChatErrorKind.NETWORK, networkIssue = chatNetworkIssue(e)))
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val text = response.use {
                        if (!it.isSuccessful) throw ChatClientException(ChatErrorKind.HTTP, it.code)
                        val body = it.body ?: throw ChatClientException(ChatErrorKind.PROTOCOL)
                        val limit = config.limits.maxResponseBytes
                        if (body.contentLength() > limit) throw ChatClientException(ChatErrorKind.RESPONSE_TOO_LARGE)
                        val source = body.source()
                        val buffer = Buffer()
                        while (true) {
                            val remaining = limit.toLong() + 1 - buffer.size
                            if (remaining <= 0) throw ChatClientException(ChatErrorKind.RESPONSE_TOO_LARGE)
                            val read = source.read(buffer, minOf(8192L, remaining))
                            if (read == -1L) break
                            if (buffer.size > limit) throw ChatClientException(ChatErrorKind.RESPONSE_TOO_LARGE)
                        }
                        val decoder = Charsets.UTF_8.newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                        decoder.decode(ByteBuffer.wrap(buffer.readByteArray())).toString()
                    }
                    if (continuation.isActive) continuation.resume(text)
                } catch (error: ChatClientException) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                } catch (error: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(
                        ChatClientException(ChatErrorKind.NETWORK, networkIssue = chatNetworkIssue(error)))
                } catch (_: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(ChatClientException(ChatErrorKind.PROTOCOL))
                }
            }
        })
    }
}
