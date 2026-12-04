package dev.openworkbench.core.agent

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit
import kotlin.test.*

/** Real request bytes against a loopback mock server only; never uses a live provider or user key. */
class ModelReasoningClientTest {
    private val server = MockWebServer()
    private val fixtureKey = "fixture-reasoning-key-not-a-user-key"
    private val request = CompletionRequest(listOf(ChatMessage.user("fixture question")))

    @Before fun start() { server.start() }
    @After fun stop() { server.shutdown() }

    private fun config(reasoning: ModelReasoning? = null) = OpenAiConfig(
        server.url("/v1/").toString(), fixtureKey, "fixture-model", ProtocolLimits(), true, reasoning,
    )

    private fun plain() = MockResponse().setHeader("Content-Type", "application/json")
        .setBody("""{"choices":[{"message":{"role":"assistant","content":"fixture answer"},"finish_reason":"stop"}]}""")

    private fun sse() = MockResponse().setHeader("Content-Type", "text/event-stream")
        .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"fixture answer\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n")

    private fun takeBody(stream: Boolean): JsonObject {
        val recorded = assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        assertEquals("POST", recorded.method)
        assertEquals("/v1/chat/completions", recorded.path)
        assertEquals("Bearer $fixtureKey", recorded.getHeader("Authorization"))
        assertEquals(if (stream) "text/event-stream" else "application/json", recorded.getHeader("Accept"))
        val bytes = recorded.body.readUtf8()
        assertFalse(bytes.contains(fixtureKey))
        val body = Json.parseToJsonElement(bytes).jsonObject
        assertEquals(JsonPrimitive(stream), body.getValue("stream"))
        assertEquals(JsonPrimitive("fixture-model"), body.getValue("model"))
        assertFalse(body.containsKey("temperature"))
        return body
    }

    private fun assertReasoning(body: JsonObject, reasoning: ModelReasoning?) {
        when (reasoning) {
            null -> {
                assertFalse(body.containsKey("reasoning_effort"))
                assertFalse(body.containsKey("thinking"))
            }
            is ModelReasoning.Effort -> {
                assertEquals(JsonPrimitive(reasoning.value), body.getValue("reasoning_effort"))
                assertFalse(body.containsKey("thinking"))
            }
            is ModelReasoning.Thinking -> {
                assertEquals(buildJsonObject { put("type", if (reasoning.enabled) "enabled" else "disabled") }, body.getValue("thinking"))
                assertFalse(body.containsKey("reasoning_effort"))
            }
        }
    }

    @Test fun defaultOptionIsOmittedFromJsonAndSseRequests(): Unit = runBlocking {
        server.enqueue(plain())
        assertEquals("fixture answer", OpenAiChatClient(config()).complete(request).text)
        assertReasoning(takeBody(false), null)
        server.enqueue(sse())
        val seen = mutableListOf<String>()
        assertEquals("fixture answer", OpenAiChatClient(config()).completeStreaming(request) { seen += it }.text)
        assertEquals(listOf("fixture answer"), seen)
        assertReasoning(takeBody(true), null)
        assertEquals(2, server.requestCount)
    }

    @Test fun everyWhitelistedEffortReachesJsonAndSseRequestBytes(): Unit = runBlocking {
        for (value in listOf("none", "minimal", "low", "medium", "high", "xhigh")) {
            val reasoning = ModelReasoning.Effort(value)
            server.enqueue(plain())
            assertEquals("fixture answer", OpenAiChatClient(config(reasoning)).complete(request).text)
            assertReasoning(takeBody(false), reasoning)
            server.enqueue(sse())
            assertEquals("fixture answer", OpenAiChatClient(config(reasoning)).completeStreaming(request) { }.text)
            assertReasoning(takeBody(true), reasoning)
        }
        assertEquals(12, server.requestCount)
    }

    @Test fun enabledAndDisabledThinkingReachJsonAndSseRequestBytes(): Unit = runBlocking {
        for (enabled in listOf(true, false)) {
            val reasoning = ModelReasoning.Thinking(enabled)
            server.enqueue(plain())
            assertEquals("fixture answer", OpenAiChatClient(config(reasoning)).complete(request).text)
            assertReasoning(takeBody(false), reasoning)
            server.enqueue(sse())
            assertEquals("fixture answer", OpenAiChatClient(config(reasoning)).completeStreaming(request) { }.text)
            assertReasoning(takeBody(true), reasoning)
        }
        assertEquals(4, server.requestCount)
    }

    @Test fun sseHttpFallbackPreservesExactlyTheSameReasoningAndContext(): Unit = runBlocking {
        for (reasoning in listOf(null, ModelReasoning.Effort("xhigh"), ModelReasoning.Thinking(true), ModelReasoning.Thinking(false))) {
            server.enqueue(MockResponse().setResponseCode(400).setBody("fixture stream unsupported"))
            server.enqueue(plain())
            val seen = mutableListOf<String>()
            assertEquals("fixture answer", OpenAiChatClient(config(reasoning)).completeStreaming(request) { seen += it }.text)
            assertTrue(seen.isEmpty())
            val streaming = takeBody(true)
            val fallback = takeBody(false)
            assertReasoning(streaming, reasoning)
            assertReasoning(fallback, reasoning)
            assertEquals(JsonObject(streaming - "stream"), JsonObject(fallback - "stream"))
        }
        assertEquals(8, server.requestCount)
    }

    @Test fun ignoredStreamJsonResponseStillUsesConfiguredReasoning(): Unit = runBlocking {
        val reasoning = ModelReasoning.Effort("medium")
        server.enqueue(plain())
        assertEquals("fixture answer", OpenAiChatClient(config(reasoning)).completeStreaming(request) { }.text)
        assertReasoning(takeBody(true), reasoning)
        assertEquals(1, server.requestCount)
    }

    @Test fun invalidEffortCannotDispatchAnyHttpRequest() {
        for (value in listOf("not-whitelisted", "HIGH", "high\n", "{\"extra\":true}")) {
            val error = assertFailsWith<IllegalArgumentException> { config(ModelReasoning.Effort(value)) }
            assertEquals("Unsupported reasoning effort", error.message)
        }
        assertEquals(0, server.requestCount)
    }
}
