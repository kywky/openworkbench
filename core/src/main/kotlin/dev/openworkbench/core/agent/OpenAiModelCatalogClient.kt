package dev.openworkbench.core.agent

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okio.Buffer
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Collections
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class ModelCatalogSnapshot(ids: List<String>, val incomplete: Boolean = false) {
    val ids: List<String> = Collections.unmodifiableList(ids.toList())
    override fun toString(): String = "ModelCatalogSnapshot(count=${ids.size}, incomplete=$incomplete)"
}

/** Explicit read-only discovery. No model capability inference, pagination, redirect or replay. */
class OpenAiModelCatalogClient(
    baseUrl: String,
    private val apiKey: String,
    httpClient: OkHttpClient = OkHttpClient(),
    allowHttpForTests: Boolean = false,
) {
    private val endpoint: HttpUrl
    private val client = httpClient.newBuilder()
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .authenticator(Authenticator.NONE).proxyAuthenticator(Authenticator.NONE).cookieJar(CookieJar.NO_COOKIES).cache(null)
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).callTimeout(60, TimeUnit.SECONDS)
        .addNetworkInterceptor { chain ->
            val response = chain.proceed(chain.request())
            if (response.code == 503 && response.header("Retry-After") == "0")
                response.newBuilder().header("Retry-After", "1").build() else response
        }.build()

    init {
        require(baseUrl.length <= 2048 && baseUrl.none(Char::isISOControl)) { "Invalid catalog endpoint" }
        val url = baseUrl.trim().toHttpUrlOrNull() ?: throw IllegalArgumentException("Invalid catalog endpoint")
        require(url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null) { "Invalid catalog endpoint" }
        require(url.scheme == "https" || (allowHttpForTests && url.scheme == "http" && url.host in setOf("localhost", "127.0.0.1", "::1"))) { "HTTPS required" }
        require(apiKey.isNotBlank() && apiKey.length <= 8192 && apiKey.all { it.code in 33..126 }) { "Invalid catalog credential" }
        val path = url.encodedPath.trimEnd('/')
        val suffix = listOf("/chat/completions", "/responses", "/models").firstOrNull { path.endsWith(it) }
        val base = if (suffix == null) path else path.removeSuffix(suffix)
        endpoint = url.newBuilder().encodedPath("$base/models").build()
    }

    suspend fun listModels(): ModelCatalogSnapshot = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        val request = Request.Builder().url(endpoint).header("Authorization", "Bearer $apiKey")
            .header("Accept", "application/json").get().build()
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(ChatClientException(ChatErrorKind.NETWORK, networkIssue = chatNetworkIssue(e)))
                }
                override fun onResponse(call: Call, response: Response) {
                    try {
                        val value = response.use {
                            if (!it.isSuccessful) throw ChatClientException(ChatErrorKind.HTTP, it.code)
                            parse(readBody(it))
                        }
                        if (continuation.isActive) continuation.resume(value)
                    } catch (e: ChatClientException) {
                        if (continuation.isActive) continuation.resumeWithException(e)
                    } catch (e: IOException) {
                        if (continuation.isActive) continuation.resumeWithException(ChatClientException(ChatErrorKind.NETWORK, networkIssue = chatNetworkIssue(e)))
                    } catch (_: Exception) {
                        if (continuation.isActive) continuation.resumeWithException(ChatClientException(ChatErrorKind.PROTOCOL))
                    }
                }
            })
        }
    }

    private fun readBody(response: Response): String {
        val body = response.body ?: throw ChatClientException(ChatErrorKind.PROTOCOL)
        if (body.contentLength() > MAX_BYTES) throw ChatClientException(ChatErrorKind.RESPONSE_TOO_LARGE)
        val buffer = Buffer()
        while (true) {
            val remaining = MAX_BYTES.toLong() + 1 - buffer.size
            if (remaining <= 0) throw ChatClientException(ChatErrorKind.RESPONSE_TOO_LARGE)
            val count = body.source().read(buffer, minOf(8192L, remaining))
            if (count == -1L) break
            if (buffer.size > MAX_BYTES) throw ChatClientException(ChatErrorKind.RESPONSE_TOO_LARGE)
        }
        return try { Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(buffer.readByteArray())).toString() }
        catch (_: Exception) { throw ChatClientException(ChatErrorKind.PROTOCOL) }
    }

    private fun parse(text: String): ModelCatalogSnapshot {
        fun invalid(): Nothing = throw ChatClientException(ChatErrorKind.PROTOCOL)
        checkJsonDepth(text, 32)
        val root = try { Json.parseToJsonElement(text) as? JsonObject ?: invalid() }
        catch (e: ChatClientException) { throw e } catch (_: Exception) { invalid() }
        root["object"]?.let { if (it !is JsonPrimitive || !it.isString || it.content != "list") invalid() }
        if (root["error"] != null && root["error"] != JsonNull) invalid()
        val data = root["data"] as? JsonArray ?: invalid()
        if (data.size > 10000) throw ChatClientException(ChatErrorKind.RESPONSE_TOO_LARGE)
        val hasMore = when (val flag = root["has_more"]) {
            null, JsonNull -> false
            is JsonPrimitive -> if (flag.isString) invalid() else flag.booleanOrNull ?: invalid()
            else -> invalid()
        }
        val ids = linkedSetOf<String>()
        data.forEach { item ->
            val id = ((item as? JsonObject)?.get("id") as? JsonPrimitive)?.takeIf { it.isString }?.content ?: invalid()
            if (id.isBlank() || id.length > 256 || id.any { it.isWhitespace() || it.isISOControl() } || id.contains(apiKey)) invalid()
            var index = 0
            while (index < id.length) {
                val c = id[index++]
                if (Character.isHighSurrogate(c)) {
                    if (index >= id.length || !Character.isLowSurrogate(id[index++])) invalid()
                } else if (Character.isLowSurrogate(c)) invalid()
            }
            ids += id
        }
        return ModelCatalogSnapshot(ids.take(MAX_IDS), hasMore || ids.size > MAX_IDS)
    }

    companion object { const val MAX_BYTES = 512 * 1024; const val MAX_IDS = 500 }
}
