package dev.openworkbench.core.agent

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit
import kotlin.test.*

class OpenAiModelCatalogClientTest {
    private val server = MockWebServer()
    private val key = "fixture-catalog-key-not-real"
    @Before fun start() { server.start() }
    @After fun stop() { server.shutdown() }
    private fun client(path: String = "/v1") = OpenAiModelCatalogClient(server.url(path).toString(), key, allowHttpForTests = true)
    private fun response(ids: List<String>, more: JsonElement? = null) = buildJsonObject {
        put("object", "list")
        put("data", buildJsonArray { ids.forEach { id -> add(buildJsonObject { put("id", id); put("owned_by", "fixture-owner") }) } })
        more?.let { put("has_more", it) }
    }
    private fun enqueue(root: JsonObject) { server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(root.toString())) }
    private fun safe(error: Exception) {
        assertFalse(error.message.orEmpty().contains(key))
        assertFalse(error.message.orEmpty().contains("fixture-private-body"))
        assertNull(error.cause)
    }

    @Test fun endpointVariantsUseGetModelsAndOnlyAuthorizationHeader() = runBlocking {
        for (path in listOf("/v1", "/v1/", "/v1/models", "/v1/models/", "/v1/responses", "/v1/chat/completions/")) {
            enqueue(response(listOf("fixture-model")))
            assertEquals(listOf("fixture-model"), client(path).listModels().ids)
            val request = assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            assertEquals("GET", request.method); assertEquals("/v1/models", request.path)
            assertEquals("Bearer $key", request.getHeader("Authorization")); assertEquals("application/json", request.getHeader("Accept"))
            assertEquals(0L, request.bodySize)
        }
    }

    @Test fun customPrefixIsNotRepeatedlyStripped() = runBlocking {
        enqueue(response(listOf("fixture-model")))
        client("/v1/models/responses").listModels()
        assertEquals("/v1/models/models", assertNotNull(server.takeRequest(5, TimeUnit.SECONDS)).path)
    }

    @Test fun idsAreOrderedDeduplicatedImmutableAndEmptyListIsValid() = runBlocking {
        enqueue(response(listOf("model-a", "model-b", "model-a")))
        val snapshot = client().listModels()
        assertEquals(listOf("model-a", "model-b"), snapshot.ids); assertFalse(snapshot.incomplete)
        assertFailsWith<UnsupportedOperationException> { (snapshot.ids as MutableList<String>).add("mutated") }
        enqueue(response(emptyList()))
        assertTrue(client().listModels().ids.isEmpty())
    }

    @Test fun actualHasMoreAndUniqueLimitDoNotPretendCompleteDirectory() = runBlocking {
        enqueue(response(listOf("model-a"), JsonPrimitive(true)))
        assertTrue(client().listModels().incomplete)
        enqueue(response((1..501).map { "model-$it" }))
        val capped = client().listModels()
        assertEquals(500, capped.ids.size); assertTrue(capped.incomplete)
        assertEquals("model-500", capped.ids.last())
        enqueue(response(List(501) { "same-model" }, JsonPrimitive(false)))
        val deduplicated = client().listModels()
        assertEquals(listOf("same-model"), deduplicated.ids); assertFalse(deduplicated.incomplete)
    }

    @Test fun quotedFlagsInvalidIdsAndCredentialEchoAreRejectedWithoutBodyLeak() = runBlocking {
        val roots = listOf(response(listOf("model-a"), JsonPrimitive("true")), response(listOf("model-a"), JsonPrimitive(1)),
            response(listOf("")), response(listOf("bad id")), response(listOf("bad\nname")),
            response(listOf("x".repeat(257))), response(listOf(key)),
            buildJsonObject { put("data", buildJsonArray { add(buildJsonObject { put("id", 42) }) }) },
            buildJsonObject { put("data", buildJsonArray { add(buildJsonObject {}) }) })
        roots.forEach { root ->
            enqueue(root)
            val error = assertFailsWith<ChatClientException> { client().listModels() }
            assertEquals(ChatErrorKind.PROTOCOL, error.kind); safe(error)
        }
        assertEquals(roots.size, server.requestCount)
    }

    @Test fun escapedMalformedUtf16AndMalformedUtf8AreRejected() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"data":[{"id":"\ud800"}]}"""))
        assertEquals(ChatErrorKind.PROTOCOL, assertFailsWith<ChatClientException> { client().listModels() }.kind)
        server.enqueue(MockResponse().setBody(Buffer().write(byteArrayOf(0xC3.toByte(), 0x28))))
        assertEquals(ChatErrorKind.PROTOCOL, assertFailsWith<ChatClientException> { client().listModels() }.kind)
    }

    @Test fun htmlErrorsMissingDataAndExcessiveDepthNeverLookLikeEmptySuccess() = runBlocking {
        val bodies = listOf("<html>fixture-private-body</html>", "{}", """{"error":{"message":"fixture-private-body"}}""",
            "{\"data\":[],\"ignored\":" + "[".repeat(33) + "0" + "]".repeat(33) + "}")
        bodies.forEach { body ->
            server.enqueue(MockResponse().setBody(body))
            val error = assertFailsWith<ChatClientException> { client().listModels() }
            assertEquals(ChatErrorKind.PROTOCOL, error.kind); safe(error)
        }
    }

    @Test fun declaredAndChunkedBodiesRespect512KibBeforeParsing() = runBlocking {
        val body = "x".repeat(OpenAiModelCatalogClient.MAX_BYTES + 100)
        for (chunked in listOf(false, true)) {
            server.enqueue(if (chunked) MockResponse().setChunkedBody(body, 8192) else MockResponse().setBody(body))
            val error = assertFailsWith<ChatClientException> { client().listModels() }
            assertEquals(ChatErrorKind.RESPONSE_TOO_LARGE, error.kind); safe(error)
        }
    }

    @Test fun httpErrorsAndZeroRetry503AreNotRetriedOrEchoed() = runBlocking {
        for (code in listOf(401, 403, 404, 429, 500, 503)) {
            server.enqueue(MockResponse().setResponseCode(code).setHeader("Retry-After", "0").setBody("$key fixture-private-body"))
            val before = server.requestCount
            val error = assertFailsWith<ChatClientException> { client().listModels() }
            assertEquals(ChatErrorKind.HTTP, error.kind); assertEquals(code, error.statusCode); safe(error)
            assertEquals(before + 1, server.requestCount)
        }
    }

    @Test fun redirectNeverSendsKeyToSecondServer() = runBlocking {
        val destination = MockWebServer(); destination.start()
        try {
            server.enqueue(MockResponse().setResponseCode(307).setHeader("Location", destination.url("/models")).setBody(key))
            val error = assertFailsWith<ChatClientException> { client().listModels() }
            assertEquals(307, error.statusCode); safe(error); assertEquals(0, destination.requestCount)
        } finally { destination.shutdown() }
    }

    @Test fun unsafeUrlsAndKeysAreRejectedBeforeAnyRequest() {
        for (url in listOf(server.url("/v1?key=fixture-private-body").toString(), server.url("/v1#secret").toString(),
            server.url("/v1").newBuilder().username("fixture-user").password(key).build().toString(), "http://not-loopback.invalid/v1")) {
            safe(assertFailsWith<IllegalArgumentException> { OpenAiModelCatalogClient(url, key, allowHttpForTests = true) })
        }
        for (bad in listOf("", "space key", "line\nkey", "x".repeat(8193))) {
            safe(assertFailsWith<IllegalArgumentException> { OpenAiModelCatalogClient(server.url("/v1").toString(), bad, allowHttpForTests = true) })
        }
        assertFailsWith<IllegalArgumentException> { OpenAiModelCatalogClient(server.url("/v1").toString(), key) }
        assertEquals(0, server.requestCount)
    }

    @Test fun cancellationStopsPendingCatalogCallWithoutRetry() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val job = launch(Dispatchers.Default) { client().listModels() }
        assertNotNull(withContext(Dispatchers.IO) { server.takeRequest(5, TimeUnit.SECONDS) })
        withTimeout(5000) { job.cancelAndJoin() }
        assertTrue(job.isCancelled); assertEquals(1, server.requestCount)
    }
}
