package dev.openworkbench.core.agent

import kotlinx.coroutines.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.*

class OpenAiChatClientTest {
    private val server = MockWebServer()
    private val response = """{"choices":[{"message":{"role":"assistant","content":"Hello!"},"finish_reason":"stop"}],"usage":{"prompt_tokens":1,"completion_tokens":2,"total_tokens":3}}"""

    @Before fun start() { server.start() }
    @After fun stop() { server.shutdown() }

    private fun config(limits: ProtocolLimits = ProtocolLimits()) = OpenAiConfig(
        baseUrl = server.url("/v1/").toString(), apiKey = "test-token-not-a-user-key", model = "test-model",
        limits = limits, allowHttpForTests = true)

    @Test fun sendsRealNonStreamingCompletionAndParsesResponse() = runBlocking {
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(response))
        val turn = OpenAiChatClient(config()).complete(CompletionRequest(listOf(ChatMessage.user("Hello"))))
        assertEquals("Hello!", turn.text)
        assertEquals(TokenUsage(1, 2, 3), turn.usage)
        val request = server.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("POST", request.method)
        assertEquals("/v1/chat/completions", request.path)
        assertEquals("Bearer test-token-not-a-user-key", request.getHeader("Authorization"))
        val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
        assertEquals("test-model", body["model"]!!.jsonPrimitive.content)
        assertEquals("false", body["stream"]!!.jsonPrimitive.content)
    }

    @Test fun normalizesEndpointAndRejectsUnsafeConfiguration() {
        listOf("https://api.example.test/v1", "https://api.example.test/v1/",
            "https://api.example.test/v1/chat/completions", "https://api.example.test/v1/chat/completions/").forEach {
            assertEquals("https://api.example.test/v1/chat/completions", OpenAiConfig(it, "dummy", "model").endpoint.toString())
        }
        assertEquals("https://api.example.test/chat/completions", OpenAiConfig("https://api.example.test", "dummy", "model").endpoint.toString())
        assertFailsWith<IllegalArgumentException> { OpenAiConfig(server.url("/").toString(), "dummy", "model") }
        assertFailsWith<IllegalArgumentException> { OpenAiConfig("http://example.test", "dummy", "model", allowHttpForTests = true) }
        listOf("https://user:password@api.example.test", "https://api.example.test?key=bad", "https://api.example.test#bad",
            "ftp://api.example.test", "not a URL").forEach {
            assertFailsWith<IllegalArgumentException> { OpenAiConfig(it, "dummy", "model") }
        }
        assertFailsWith<IllegalArgumentException> { OpenAiConfig("https://api.example.test", "bad\ncredential", "model") }
        assertFalse(config().toString().contains("test-token"))
    }

    @Test fun httpErrorsNeverExposeCredentialServerBodyOrRepositoryContent() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401).setBody("test-token-not-a-user-key private-repo-file-content"))
        val error = assertFailsWith<ChatClientException> {
            OpenAiChatClient(config()).complete(CompletionRequest(listOf(ChatMessage.user("private-repo-file-content"))))
        }
        assertEquals(ChatErrorKind.HTTP, error.kind)
        assertEquals(401, error.statusCode)
        assertNull(error.cause)
        assertFalse(error.message.orEmpty().contains("test-token"))
        assertFalse(error.message.orEmpty().contains("private-repo-file-content"))
        assertFalse(error.message.orEmpty().contains(server.hostName))
    }

    @Test fun refusesRedirectInsteadOfForwardingCredential() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", server.url("/elsewhere")))
        val error = assertFailsWith<ChatClientException> {
            OpenAiChatClient(config()).complete(CompletionRequest(listOf(ChatMessage.user("hello"))))
        }
        assertEquals(302, error.statusCode)
        assertEquals(1, server.requestCount)
    }

    @Test fun boundsBothKnownLengthAndChunkedBodies() = runBlocking {
        val limits = ProtocolLimits(maxResponseBytes = 64)
        listOf(MockResponse().setBody("x".repeat(1024)), MockResponse().setChunkedBody("x".repeat(1024), 16)).forEach {
            server.enqueue(it)
            val error = assertFailsWith<ChatClientException> {
                OpenAiChatClient(config(limits)).complete(CompletionRequest(listOf(ChatMessage.user("hello"))))
            }
            assertEquals(ChatErrorKind.RESPONSE_TOO_LARGE, error.kind)
        }
    }

    @Test fun rejectsOversizedMessageBeforeNetworking() = runBlocking {
        val error = assertFailsWith<ChatClientException> {
            OpenAiChatClient(config(ProtocolLimits(maxMessageBytes = 4)))
                .complete(CompletionRequest(listOf(ChatMessage.user("too long"))))
        }
        assertEquals(ChatErrorKind.CONTEXT_LIMIT, error.kind)
        assertEquals(0, server.requestCount)
    }

    @Test fun cancellationCancelsUnderlyingOkHttpCall() = runBlocking {
        val observed = AtomicReference<Call>()
        val http = OkHttpClient.Builder().eventListener(object : EventListener() {
            override fun callStart(call: Call) { observed.set(call) }
        }).build()
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val deferred = async(Dispatchers.Default) {
            OpenAiChatClient(config(), http).complete(CompletionRequest(listOf(ChatMessage.user("hello"))))
        }
        assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        deferred.cancelAndJoin()
        assertTrue(deferred.isCancelled)
        assertTrue(observed.get().isCanceled())
    }
}
