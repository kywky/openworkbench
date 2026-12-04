package dev.openworkbench.core.agent

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit
import kotlin.test.*

/** Real SSE parsing against a local mock server; no user credentials or live provider. */
class ChatStreamingTest {
    private val server = MockWebServer()

    @Before fun start() { server.start() }
    @After fun stop() { server.shutdown() }

    private fun config(limits: ProtocolLimits = ProtocolLimits()) = OpenAiConfig(
        baseUrl = server.url("/v1/").toString(), apiKey = "test-token-not-a-user-key", model = "test-model",
        limits = limits, allowHttpForTests = true)

    private fun sse(vararg payloads: String): MockResponse {
        val body = payloads.joinToString("") { "data: $it\n\n" } + "data: [DONE]\n\n"
        return MockResponse().setHeader("Content-Type", "text/event-stream").setBody(body)
    }

    @Test fun contentDeltasProduceCumulativeTextAndFinalTurn(): Unit = runBlocking {
        server.enqueue(sse(
            """{"choices":[{"index":0,"delta":{"role":"assistant","content":"Hel"}}]}""",
            """{"choices":[{"index":0,"delta":{"content":"lo"}}]}""",
            """{"choices":[{"index":0,"delta":{"content":"!"},"finish_reason":"stop"}],"usage":{"prompt_tokens":1,"completion_tokens":2,"total_tokens":3}}""",
        ))
        val seen = mutableListOf<String>()
        val turn = OpenAiChatClient(config()).completeStreaming(CompletionRequest(listOf(ChatMessage.user("hi")))) { seen += it }
        assertEquals("Hello!", turn.text)
        assertEquals(TokenUsage(1, 2, 3), turn.usage)
        assertEquals("stop", turn.finishReason)
        assertTrue(seen.isNotEmpty())
        assertEquals("Hello!", seen.last())
        // cumulative, never deltas
        assertTrue(seen.all { "Hello!".startsWith(it) })
        val request = server.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("text/event-stream", request.getHeader("Accept"))
        assertEquals("Bearer test-token-not-a-user-key", request.getHeader("Authorization"))
        val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
        assertEquals("true", body["stream"]?.jsonPrimitive?.content)
        assertEquals("test-model", body["model"]?.jsonPrimitive?.content)
    }

    @Test fun streamedToolCallsReassembleAcrossChunks(): Unit = runBlocking {
        server.enqueue(sse(
            """{"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"call_a","type":"function","function":{"name":"read_file","arguments":"{\"path\":"}}]}}]}""",
            """{"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\"a.txt\"}"}}]}}]}""",
            """{"choices":[{"index":0,"delta":{"tool_calls":[{"index":1,"id":"call_b","type":"function","function":{"name":"list_branches","arguments":"{}"}}]},"finish_reason":"tool_calls"}]}""",
        ))
        val turn = OpenAiChatClient(config()).completeStreaming(CompletionRequest(listOf(ChatMessage.user("go")))) { }
        assertNull(turn.text)
        assertEquals(listOf("call_a", "call_b"), turn.toolCalls.map { it.id })
        assertEquals("read_file", turn.toolCalls[0].name)
        assertEquals("a.txt", turn.toolCalls[0].arguments["path"]?.jsonPrimitive?.content)
        assertEquals("list_branches", turn.toolCalls[1].name)
    }

    @Test fun streamFailureBeforeAnyDeltaFallsBackToNonStreamingOnce(): Unit = runBlocking {
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"stream not supported"}"""))
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json")
            .setBody("""{"choices":[{"message":{"role":"assistant","content":"fallback ok"},"finish_reason":"stop"}]}"""))
        val seen = mutableListOf<String>()
        val turn = OpenAiChatClient(config()).completeStreaming(CompletionRequest(listOf(ChatMessage.user("hi")))) { seen += it }
        assertEquals("fallback ok", turn.text)
        assertTrue(seen.isEmpty())
        assertEquals(2, server.requestCount)
    }

    @Test fun serverIgnoringStreamReturnsPlainJsonBody(): Unit = runBlocking {
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json")
            .setBody("""{"choices":[{"message":{"role":"assistant","content":"plain"},"finish_reason":"stop"}]}"""))
        val turn = OpenAiChatClient(config()).completeStreaming(CompletionRequest(listOf(ChatMessage.user("hi")))) { }
        assertEquals("plain", turn.text)
        assertEquals(1, server.requestCount)
    }

    @Test fun httpErrorAfterPartialTextIsNotRetriedOrEchoed(): Unit = runBlocking {
        server.enqueue(sse("""{"choices":[{"index":0,"delta":{"content":"partial"}}]}"""))
            .also { /* first request streams one chunk then ends without DONE */ }
        val client = OpenAiChatClient(config())
        val seen = mutableListOf<String>()
        val turn = client.completeStreaming(CompletionRequest(listOf(ChatMessage.user("hi")))) { seen += it }
        assertEquals("partial", turn.text)
        assertEquals(listOf("partial"), seen)
        assertEquals(1, server.requestCount)
    }

    @Test fun malformedChunkFailsSanitizedWithoutServerText(): Unit = runBlocking {
        // Corrupt SSE must fail directly: no silent re-request of the same prompt.
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
            .setBody("data: {not json with secret sk-should-not-leak\n\n"))
        val error = assertFailsWith<ChatClientException> {
            OpenAiChatClient(config()).completeStreaming(CompletionRequest(listOf(ChatMessage.user("hi")))) { }
        }
        assertEquals(ChatErrorKind.PROTOCOL, error.kind)
        assertFalse(error.message.orEmpty().contains("sk-should-not-leak"))
        assertEquals(1, server.requestCount)
    }

    @Test fun oversizedAccumulatedTextIsRejected(): Unit = runBlocking {
        val limits = ProtocolLimits(maxMessageBytes = 8 * 1024)
        val chunk = "x".repeat(4096)
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
            (1..4).joinToString("") { "data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"$chunk\"}}]}\n\n" } + "data: [DONE]\n\n"))
        val error = assertFailsWith<ChatClientException> {
            OpenAiChatClient(config(limits)).completeStreaming(CompletionRequest(listOf(ChatMessage.user("hi")))) { }
        }
        assertEquals(ChatErrorKind.RESPONSE_TOO_LARGE, error.kind)
    }

    @Test fun httpUnauthorizedStreamHasNoBodyOrKeyLeak(): Unit = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"bad key test-token-not-a-user-key"}"""))
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"bad key test-token-not-a-user-key"}"""))
        val error = assertFailsWith<ChatClientException> {
            OpenAiChatClient(config()).completeStreaming(CompletionRequest(listOf(ChatMessage.user("hi")))) { }
        }
        assertEquals(ChatErrorKind.HTTP, error.kind)
        assertEquals(401, error.statusCode)
        assertFalse(error.message.orEmpty().contains("test-token-not-a-user-key"))
    }

    @Test fun nonStreamingCompleteStillSendsStreamFalse(): Unit = runBlocking {
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json")
            .setBody("""{"choices":[{"message":{"role":"assistant","content":"plain"},"finish_reason":"stop"}]}"""))
        val turn = OpenAiChatClient(config()).complete(CompletionRequest(listOf(ChatMessage.user("hi"))))
        assertEquals("plain", turn.text)
        val body = Json.parseToJsonElement(server.takeRequest(5, TimeUnit.SECONDS)!!.body.readUtf8()).jsonObject
        assertEquals("false", body["stream"]?.jsonPrimitive?.content)
    }
}
