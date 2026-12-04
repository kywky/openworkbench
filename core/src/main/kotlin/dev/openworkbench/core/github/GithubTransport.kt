package dev.openworkbench.core.github

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.EventListener
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer

internal val githubJson = Json { ignoreUnknownKeys = true; explicitNulls = false }
internal data class GithubRawResponse(val body: String, val metadata: GithubMetadata, val link: String?)
private class GithubRequestState { @Volatile var blockedZeroRetryAfter503: Boolean = false }

/** No logging, redirects, authenticators, external interceptors or automatic write retries. */
internal class GithubTransport(baseUrl: String, http: OkHttpClient, private val token: (() -> String)?, private val limits: GithubLimits, private val apiHeaders: Boolean = true) {
    val base: HttpUrl = trustedBase(baseUrl)
    private val client = http.newBuilder()
        .retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false)
        .authenticator(Authenticator.NONE).proxyAuthenticator(Authenticator.NONE)
        .apply { interceptors().clear(); networkInterceptors().clear() }
        // OkHttp can retry a 503 with Retry-After: 0 even when connection retries are off.
        .addNetworkInterceptor { chain ->
            val response = chain.proceed(chain.request())
            if (response.code == 503 && response.header("Retry-After") == "0") {
                chain.request().tag(GithubRequestState::class.java)?.blockedZeroRetryAfter503 = true
                response.newBuilder().header("Retry-After", "1").build()
            } else response
        }.build()

    // API log response headers contain the signed Location: disable caller listeners/cache here
    // too, before that header can be observed or persisted by caller-owned HTTP hooks.
    private val logApiClient = client.newBuilder()
        .cookieJar(CookieJar.NO_COOKIES).eventListener(EventListener.NONE).cache(null).build()
    // The download client has no credential source, cookie jar, listener or interceptors at all.
    private val downloadClient = logApiClient.newBuilder()
        .cookieJar(CookieJar.NO_COOKIES).eventListener(EventListener.NONE).cache(null)
        .apply { interceptors().clear(); networkInterceptors().clear() }.build()

    fun url(segments: List<String>, query: Map<String, String?> = emptyMap()): HttpUrl = base.newBuilder().apply {
        segments.forEach { addPathSegment(it) }
        query.forEach { (key, value) -> if (value != null) addQueryParameter(key, value) }
    }.build()

    suspend fun execute(method: String, url: HttpUrl, body: JsonElement? = null): GithubRawResponse {
        require(sameOrigin(url, base) && url.encodedPath.startsWith(base.encodedPath)) { "Untrusted API URL" }
        val credential = try { token?.invoke().orEmpty() } catch (e: CancellationException) { throw e } catch (_: Exception) {
            throw GithubApiException(GithubErrorInfo(GithubErrorKind.AUTHENTICATION))
        }
        if (credential.any { it.code < 33 || it.code > 126 }) throw GithubApiException(GithubErrorInfo(GithubErrorKind.AUTHENTICATION))
        val state = GithubRequestState()
        val request = Request.Builder().url(url).tag(GithubRequestState::class.java, state).header("Accept", if (apiHeaders) "application/vnd.github+json" else "application/json")
            .header("User-Agent", "OpenWorkbench-Github/1.0")
            .apply {
                if (apiHeaders) header("X-GitHub-Api-Version", "2022-11-28")
                if (credential.isNotEmpty()) header("Authorization", "Bearer $credential")
            }
            .method(method, if (method in setOf("GET", "HEAD")) null else (body?.toString() ?: "").toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        val call = client.newCall(request)
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(GithubApiException(GithubErrorInfo(GithubErrorKind.TRANSPORT)))
                }
                override fun onResponse(call: Call, response: Response) {
                    response.use {
                        val metadata = metadata(response, credential, state.blockedZeroRetryAfter503)
                        try {
                            val responseBody = response.body
                            if ((responseBody?.contentLength() ?: 0) > limits.maxResponseBytes) throw GithubApiException(GithubErrorInfo(GithubErrorKind.RESPONSE_TOO_LARGE, metadata))
                            val buffer = Buffer()
                            val source = responseBody?.source()
                            var count = 0L
                            if (source != null) while (true) {
                                val read = source.read(buffer, minOf(8192L, limits.maxResponseBytes + 1 - count))
                                if (read == -1L) break
                                count += read
                                if (count > limits.maxResponseBytes) throw GithubApiException(GithubErrorInfo(GithubErrorKind.RESPONSE_TOO_LARGE, metadata))
                            }
                            val raw = GithubRawResponse(buffer.readUtf8(), metadata, response.header("Link"))
                            if (continuation.isActive) continuation.resume(raw)
                        } catch (e: Exception) {
                            if (continuation.isActive) continuation.resumeWithException(if (e is GithubApiException) e else GithubApiException(GithubErrorInfo(GithubErrorKind.TRANSPORT, metadata)))
                        }
                    }
                }
            })
        }
    }

    /** The Location exists only inside this private transport flow, never in a public value. */
    suspend fun jobLogs(url: HttpUrl): GithubResponse<GithubLogText> {
        require(sameOrigin(url, base) && url.encodedPath.startsWith(base.encodedPath)) { "Untrusted API URL" }
        val credential = try { token?.invoke().orEmpty() } catch (e: CancellationException) { throw e } catch (_: Exception) {
            throw GithubApiException(GithubErrorInfo(GithubErrorKind.AUTHENTICATION))
        }
        if (credential.any { it.code < 33 || it.code > 126 }) throw GithubApiException(GithubErrorInfo(GithubErrorKind.AUTHENTICATION))
        val state = GithubRequestState()
        val request = Request.Builder().url(url).tag(GithubRequestState::class.java, state)
            .header("Accept", "application/vnd.github+json").header("User-Agent", "OpenWorkbench-Github/1.0")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .apply { if (credential.isNotEmpty()) header("Authorization", "Bearer $credential") }.get().build()
        // A HttpUrl must not escape this method through a model, error message or toString.
        val first = receive(logApiClient, request) { response ->
            val meta = metadata(response, credential, state.blockedZeroRetryAfter503).copy(requestId = null)
            when (response.code) {
                200 -> Triple(readLogText(response, meta), meta, null)
                302 -> {
                    val location = response.header("Location")?.takeIf { it.length <= 16384 }?.toHttpUrlOrNull()
                    if (location == null || !allowedLogLocation(location)) throw GithubApiException(GithubErrorInfo(GithubErrorKind.INVALID_RESPONSE, meta))
                    Triple(null, meta, location)
                }
                else -> throw GithubApiException(logError(response, meta))
            }
        }
        first.first?.let { return GithubResponse(it, first.second) }
        val signedLocation = first.third ?: throw GithubApiException(GithubErrorInfo(GithubErrorKind.INVALID_RESPONSE, first.second))
        val download = Request.Builder().url(signedLocation).header("Accept", "text/plain")
            .header("User-Agent", "OpenWorkbench-Github/1.0").get().build()
        return receive(downloadClient, download) { response ->
            // Do not trust download-host headers, including request IDs containing URL secrets.
            val meta = GithubMetadata(response.code)
            if (response.code != 200) throw GithubApiException(logError(response, meta))
            GithubResponse(readLogText(response, meta), first.second)
        }
    }

    private fun allowedLogLocation(url: HttpUrl): Boolean {
        if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.fragment != null) return false
        val loopback = setOf("localhost", "127.0.0.1", "::1")
        // Narrow exception: an explicitly configured HTTP test API may use HTTP test downloads.
        if (base.scheme == "http" && base.host in loopback && url.scheme == "http" && url.host in loopback) return true
        if (!url.isHttps || url.port != 443 || url.host in loopback) return false
        val official = url.host.endsWith(".actions.githubusercontent.com") || url.host.endsWith(".blob.core.windows.net")
        if (!official) return false
        // This is origin/provenance validation, not cryptographic signature verification.
        return listOf("sig", "signature", "token", "X-Amz-Signature").any { !url.queryParameter(it).isNullOrBlank() }
    }

    private suspend fun <T> receive(http: OkHttpClient, request: Request, read: (Response) -> T): T = suspendCancellableCoroutine { continuation ->
        val call = http.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(GithubApiException(GithubErrorInfo(GithubErrorKind.TRANSPORT)))
            }
            override fun onResponse(call: Call, response: Response) {
                response.use {
                    try {
                        val result = read(response)
                        if (continuation.isActive) continuation.resume(result)
                    } catch (e: Exception) {
                        if (continuation.isActive) continuation.resumeWithException(if (e is GithubApiException) e else GithubApiException(GithubErrorInfo(GithubErrorKind.TRANSPORT, GithubMetadata(response.code))))
                    }
                }
            }
        })
    }

    private fun logError(response: Response, meta: GithubMetadata): GithubErrorInfo {
        // Read only a small prefix for rate-limit classification; never retain or expose it.
        val buffer = Buffer()
        response.body?.source()?.let { source ->
            var count = 0L
            while (count < 4096) {
                val read = source.read(buffer, minOf(1024L, 4096 - count))
                if (read == -1L) break
                count += read
            }
        }
        return GithubRawResponse(buffer.readUtf8(), meta, null).error()
    }

    private fun readLogText(response: Response, meta: GithubMetadata): GithubLogText {
        val body = response.body ?: throw GithubApiException(GithubErrorInfo(GithubErrorKind.INVALID_RESPONSE, meta))
        val buffer = Buffer()
        val source = body.source()
        val max = limits.maxJobLogBytes.toLong()
        var count = 0L
        while (count <= max) {
            val read = source.read(buffer, minOf(8192L, max + 1 - count))
            if (read == -1L) break
            count += read
        }
        val truncated = count > max
        val bytes = buffer.readByteArray(minOf(count, max))
        // The endpoint is plain job text. Never extract archives or render binary responses.
        if (bytes.size >= 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4b.toByte() && bytes[2] in listOf(3.toByte(), 5.toByte(), 7.toByte()) && bytes[3] in listOf(4.toByte(), 6.toByte(), 8.toByte())) {
            throw GithubApiException(GithubErrorInfo(GithubErrorKind.INVALID_RESPONSE, meta))
        }
        val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        val input = ByteBuffer.wrap(bytes)
        val output = CharBuffer.allocate(bytes.size)
        val result = decoder.decode(input, output, !truncated)
        if (result.isError) throw GithubApiException(GithubErrorInfo(GithubErrorKind.INVALID_RESPONSE, meta))
        // An incomplete final codepoint caused by the byte cap is omitted, not replaced.
        if (!truncated && decoder.flush(output).isError) throw GithubApiException(GithubErrorInfo(GithubErrorKind.INVALID_RESPONSE, meta))
        output.flip()
        return GithubLogText(output.toString(), truncated)
    }

    private fun metadata(response: Response, credential: String, originalZeroRetryAfter503: Boolean): GithubMetadata {
        val resource = response.header("X-RateLimit-Resource")?.takeIf { it in setOf("core", "search", "code_search", "graphql", "integration_manifest", "source_import", "actions_runner_registration", "scim") }
        val rate = GithubRateLimit(response.header("X-RateLimit-Limit")?.toLongOrNull(), response.header("X-RateLimit-Remaining")?.toLongOrNull(), response.header("X-RateLimit-Used")?.toLongOrNull(), response.header("X-RateLimit-Reset")?.toLongOrNull(), resource, if (originalZeroRetryAfter503) 0L else response.header("Retry-After")?.toLongOrNull())
        val id = response.header("X-GitHub-Request-Id")?.takeIf { it.length <= 128 && it.matches(Regex("[a-zA-Z0-9:-]+")) && (credential.isEmpty() || !it.contains(credential)) }
        return GithubMetadata(response.code, id, rate.takeIf { listOf(it.limit, it.remaining, it.used, it.resetEpochSeconds, it.retryAfterSeconds).any { v -> v != null } || resource != null })
    }
}

internal fun trustedBase(value: String): HttpUrl {
    val url = value.toHttpUrlOrNull() ?: throw IllegalArgumentException("Invalid API base URL")
    require(url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null) { "Invalid API base URL" }
    require(url.isHttps || (url.scheme == "http" && url.host in setOf("localhost", "127.0.0.1", "::1"))) { "API must use HTTPS (except loopback test servers)" }
    return url.newBuilder().apply { if (!url.encodedPath.endsWith('/')) addPathSegment("") }.build()
}
internal fun sameOrigin(a: HttpUrl, b: HttpUrl) = a.scheme == b.scheme && a.host == b.host && a.port == b.port
internal fun GithubRawResponse.error(): GithubErrorInfo {
    val status = metadata.status
    val kind = when {
        (status == 403 || status == 429) && (metadata.rateLimit?.remaining == 0L || metadata.rateLimit?.retryAfterSeconds != null || status == 429 || body.contains("rate limit", ignoreCase = true) || body.contains("secondary rate", ignoreCase = true)) -> GithubErrorKind.RATE_LIMIT
        status == 401 -> GithubErrorKind.AUTHENTICATION
        status == 404 -> GithubErrorKind.NOT_FOUND
        status == 409 -> GithubErrorKind.CONFLICT
        status == 422 -> GithubErrorKind.VALIDATION
        else -> GithubErrorKind.HTTP
    }
    return GithubErrorInfo(kind, metadata)
}
internal fun GithubRawResponse.element(): JsonElement = try { if (body.isBlank()) JsonNull else githubJson.parseToJsonElement(body) } catch (_: Exception) { throw GithubApiException(GithubErrorInfo(GithubErrorKind.INVALID_RESPONSE, metadata)) }
internal fun pathSegment(value: String): String {
    require(value.isNotBlank() && value.length <= 255 && value != "." && value != ".." && value.none { it == '/' || it == '\\' || it.code < 32 || it.code == 127 }) { "Invalid path segment" }
    return value
}
internal fun repositorySegment(value: String): String {
    pathSegment(value)
    require(value.matches(Regex("[A-Za-z0-9_.-]+"))) { "Invalid repository or owner" }
    return value
}
internal fun fileSegments(value: String, allowEmpty: Boolean = false): List<String> {
    if (allowEmpty && value.isEmpty()) return emptyList()
    require(value.length <= 4096 && !value.startsWith('/') && !value.endsWith('/')) { "Invalid relative path" }
    return value.split('/').map(::pathSegment)
}
internal fun branchSegments(value: String): List<String> {
    require(value.length <= 1024 && !value.contains("..") && !value.contains("@{") && value != "@" && value.none { it.code <= 32 || it.code == 127 || it in "~^:?*[\\" }) { "Invalid Git ref" }
    val segments = fileSegments(value)
    require(segments.none { it.startsWith('.') || it.endsWith('.') || it.endsWith(".lock") }) { "Invalid Git ref" }
    return segments
}
internal fun validSha(value: String): String { require(value.matches(Regex("[0-9a-fA-F]{40}"))) { "Expected full Git SHA" }; return value }
internal fun validId(value: Long): String { require(value > 0) { "Invalid GitHub ID" }; return value.toString() }
internal fun GithubRawResponse.pagination(url: HttpUrl, page: Int): Pair<Int?, Int?> {
    var next: Int? = null
    var previous: Int? = null
    link?.split(',')?.take(16)?.forEach { part ->
        val match = Regex("<([^>]+)>;\\s*rel=\"(next|prev)\"").find(part.trim()) ?: return@forEach
        val linked = match.groupValues[1].toHttpUrlOrNull() ?: return@forEach
        if (!sameOrigin(linked, url) || linked.encodedPath != url.encodedPath || linked.username.isNotEmpty() || linked.password.isNotEmpty() || linked.fragment != null) return@forEach
        val candidate = linked.queryParameter("page")?.toIntOrNull()?.takeIf { it > 0 } ?: return@forEach
        if (match.groupValues[2] == "next" && candidate > page) next = candidate
        if (match.groupValues[2] == "prev" && candidate < page) previous = candidate
    }
    return next to previous
}
