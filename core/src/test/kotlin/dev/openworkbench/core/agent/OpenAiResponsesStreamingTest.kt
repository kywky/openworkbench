package dev.openworkbench.core.agent

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit
import kotlin.test.*

class OpenAiResponsesStreamingTest {
    private val server = MockWebServer()
    @Before fun start() { server.start() }
    @After fun stop() { server.shutdown() }
    private fun config(limits: ProtocolLimits = ProtocolLimits(), effort: String? = null) = OpenAiConfig(
        server.url("/v1/responses").toString(), "fixture-sse-key", "fixture-model", limits, true,
        effort?.let { ModelReasoning.Effort(it) })
    private fun request() = CompletionRequest(listOf(ChatMessage.user("Fixture question")))
    private fun message(text: String, status: String = "completed") = buildJsonObject {
        put("id", "msg_fixture"); put("type", "message"); put("role", "assistant"); put("status", status)
        put("content", if (status == "in_progress") JsonArray(emptyList()) else buildJsonArray { add(buildJsonObject { put("type", "output_text"); put("text", text) }) })
    }
    private fun function(arguments: String = "", id: String = "call_exact", itemId: String = "fc_fixture", status: String = "in_progress") = buildJsonObject {
        put("id", itemId); put("type", "function_call"); put("call_id", id); put("name", "read_file"); put("arguments", arguments); put("status", status)
    }
    private fun response(vararg output: JsonObject) = buildJsonObject {
        put("object", "response"); put("id", "resp_fixture"); put("status", "completed"); put("output", JsonArray(output.toList()))
    }
    private fun added(item: JsonObject, index: Int = 0) = buildJsonObject { put("type", "response.output_item.added"); put("output_index", index); put("item", item) }
    private fun textDelta(text: String, itemId: String = "msg_fixture", index: Int = 0) = buildJsonObject {
        put("type", "response.output_text.delta"); put("item_id", itemId); put("output_index", index); put("content_index", 0); put("delta", text)
    }
    private fun argsEvent(arguments: String, done: Boolean = false, itemId: String = "fc_fixture", index: Int = 0) = buildJsonObject {
        put("type", if (done) "response.function_call_arguments.done" else "response.function_call_arguments.delta")
        put("item_id", itemId); put("output_index", index); put(if (done) "arguments" else "delta", arguments)
    }
    private fun completed(root: JsonObject) = buildJsonObject { put("type", "response.completed"); put("response", root) }
    private fun sse(vararg events: JsonObject): MockResponse = MockResponse().setHeader("Content-Type", "text/event-stream")
        .setBody(events.joinToString("") { "event: ${it["type"]!!.jsonPrimitive.content}\ndata: $it\n\n" })
    private fun safe(error: ChatClientException) {
        assertFalse(error.message.orEmpty().contains("fixture-private-body")); assertFalse(error.message.orEmpty().contains("fixture-sse-key")); assertNull(error.cause)
    }

    @Test fun textDeltasAreCumulativeAndCompletedFullResponseIsRequired(): Unit = runBlocking {
        server.enqueue(sse(added(message("", "in_progress")), textDelta("你好"), textDelta(" 😀"), completed(response(message("你好 😀")))))
        val seen = mutableListOf<String>()
        val turn = OpenAiResponsesClient(config()).completeStreaming(request()) { seen += it }
        assertEquals("你好 😀", turn.text); assertEquals(listOf("你好", "你好 😀"), seen)
        val sent = assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        assertEquals("/v1/responses", sent.path); assertEquals("text/event-stream", sent.getHeader("Accept"))
        val body = Json.parseToJsonElement(sent.body.readUtf8()).jsonObject
        assertEquals(JsonPrimitive(true), body["stream"]); assertEquals(JsonPrimitive(false), body["store"])
    }

    @Test fun functionDeltasDoneAndFinalPreserveCallIdNotOutputItemId(): Unit = runBlocking {
        val args = "{\"path\":\"README.md\"}"
        val final = function(args, status = "completed")
        server.enqueue(sse(added(function()), argsEvent("{\"path\":"), argsEvent("\"README.md\"}"), argsEvent(args, done = true),
            buildJsonObject { put("type", "response.output_item.done"); put("output_index", 0); put("item", final) }, completed(response(final))))
        val seen = mutableListOf<String>()
        val turn = OpenAiResponsesClient(config()).completeStreaming(request()) { seen += it }
        assertNull(turn.text); assertEquals("call_exact", turn.toolCalls.single().id)
        assertEquals("README.md", turn.toolCalls.single().arguments["path"]?.jsonPrimitive?.content)
        assertTrue(seen.isEmpty()); assertEquals(1, server.requestCount)
    }

    @Test fun argumentsDoneMaySupplyFullArgumentsWithoutDeltasButNeedsMatchingFinal(): Unit = runBlocking {
        val args = "{\"path\":\"README.md\"}"
        server.enqueue(sse(added(function()), argsEvent(args, done = true), completed(response(function(args, status = "completed")))))
        assertEquals("call_exact", OpenAiResponsesClient(config()).completeStreaming(request()) {}.toolCalls.single().id)
        server.enqueue(sse(added(function()), argsEvent(args, done = true), completed(response(function("{}", status = "completed")))))
        safe(assertFailsWith<ChatClientException> { OpenAiResponsesClient(config()).completeStreaming(request()) {} })
        assertEquals(2, server.requestCount)
    }

    @Test fun completedCannotReplaceChangedPartialArgumentsOrChangedIdentity(): Unit = runBlocking {
        val cases = listOf(
            arrayOf(added(function()), argsEvent("{\"path\":"), argsEvent("{}", done = true), completed(response(function("{}", status = "completed")))),
            arrayOf(added(function()), argsEvent("{}", done = true), completed(response(function("{}", id = "changed_call", status = "completed")))),
            arrayOf(added(function()), argsEvent("{}", done = true), completed(response(function("{}", itemId = "changed_item", status = "completed")))),
            arrayOf(added(function()), argsEvent("{}", done = true), completed(response(function("{\"path\":\"changed\"}", status = "completed")))),
            arrayOf(added(function()), argsEvent("{\"path\":"), completed(response(function("{\"path\":\"README.md\"}", status = "completed"))))
        )
        for (events in cases) {
            server.enqueue(sse(*events))
            assertEquals(ChatErrorKind.PROTOCOL, assertFailsWith<ChatClientException> { OpenAiResponsesClient(config()).completeStreaming(request()) {} }.kind)
        }
        assertEquals(cases.size, server.requestCount)
    }

    @Test fun foreignItemIndexDuplicateAddedAndMalformedArgumentsNeverYieldExecutableCalls(): Unit = runBlocking {
        val cases = listOf(
            arrayOf(added(function()), argsEvent("{}", itemId = "foreign")),
            arrayOf(added(function()), argsEvent("{}", index = 1)),
            arrayOf(added(function()), added(function())),
            arrayOf(added(function()), argsEvent("[1]", done = true), completed(response(function("[1]", status = "completed")))),
            arrayOf(added(function()), argsEvent("{}", done = true), argsEvent("more")),
            arrayOf(added(message("", "in_progress")), textDelta("leak", itemId = "foreign"))
        )
        for (events in cases) {
            server.enqueue(sse(*events))
            safe(assertFailsWith<ChatClientException> { OpenAiResponsesClient(config()).completeStreaming(request()) {} })
        }
        assertEquals(cases.size, server.requestCount)
    }

    @Test fun missingCompletedDoneSentinelAndFailureAfterPartialNeverRetry(): Unit = runBlocking {
        val beginnings = listOf(
            sse(added(message("", "in_progress")), textDelta("Partial")),
            sse(added(message("", "in_progress")), textDelta("Partial"), buildJsonObject { put("type", "response.failed"); put("message", "fixture-private-body") }),
            MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: [DONE]\n\n"),
            sse(buildJsonObject { put("type", "error"); put("message", "fixture-private-body") })
        )
        val expectedKinds = listOf(ChatErrorKind.INCOMPLETE_RESPONSE, ChatErrorKind.PROVIDER_FAILED, ChatErrorKind.PROTOCOL, ChatErrorKind.PROVIDER_FAILED)
        for ((index, mock) in beginnings.withIndex()) {
            server.enqueue(mock)
            val before = server.requestCount
            val seen = mutableListOf<String>()
            val error = assertFailsWith<ChatClientException> { OpenAiResponsesClient(config()).completeStreaming(request()) { seen += it } }
            assertEquals(expectedKinds[index], error.kind); safe(error)
            assertEquals(before + 1, server.requestCount)
            assertTrue(seen.isEmpty() || seen == listOf("Partial"))
        }
    }

    @Test fun finalTextAndEventNameMismatchFailWithoutPretendingCompletion(): Unit = runBlocking {
        server.enqueue(sse(added(message("", "in_progress")), textDelta("Partial"), completed(response(message("Changed")))))
        safe(assertFailsWith<ChatClientException> { OpenAiResponsesClient(config()).completeStreaming(request()) {} })
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("event: response.failed\ndata: ${completed(response(message("OK")))}\n\n"))
        safe(assertFailsWith<ChatClientException> { OpenAiResponsesClient(config()).completeStreaming(request()) {} })
        assertEquals(2, server.requestCount)
    }

    @Test fun ignoredStreamingParsesOneOrdinaryResponseWithoutSecondRequest(): Unit = runBlocking {
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(response(message("Plain once")).toString()))
        val seen = mutableListOf<String>()
        assertEquals("Plain once", OpenAiResponsesClient(config()).completeStreaming(request()) { seen += it }.text)
        assertEquals(1, server.requestCount); assertTrue(seen.isEmpty())
    }

    @Test fun onlyStructuredStreamParameterRefusalFallsBackAndKeepsHistoryEffort(): Unit = runBlocking {
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"param":"stream","code":"unsupported_parameter","message":"fixture-private-body"}}"""))
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(response(message("Fallback")).toString()))
        assertEquals("Fallback", OpenAiResponsesClient(config(effort = "high")).completeStreaming(request()) {}.text)
        val first = Json.parseToJsonElement(assertNotNull(server.takeRequest(5, TimeUnit.SECONDS)).body.readUtf8()).jsonObject
        val second = Json.parseToJsonElement(assertNotNull(server.takeRequest(5, TimeUnit.SECONDS)).body.readUtf8()).jsonObject
        assertEquals(JsonPrimitive(true), first["stream"]); assertEquals(JsonPrimitive(false), second["stream"])
        assertEquals(JsonObject(first - "stream"), JsonObject(second - "stream"))
        assertEquals(buildJsonObject { put("effort", "high") }, second["reasoning"])
        assertEquals(2, server.requestCount)
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"param":"model","code":"unsupported_parameter"}}"""))
        safe(assertFailsWith<ChatClientException> { OpenAiResponsesClient(config()).completeStreaming(request()) {} })
        assertEquals(3, server.requestCount)
    }

    @Test fun oversizedSingleSseLineAndUnicodeCumulativeTextAreBounded(): Unit = runBlocking {
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setChunkedBody("data: " + "中".repeat(1000), 7))
        assertEquals(ChatErrorKind.RESPONSE_TOO_LARGE, assertFailsWith<ChatClientException> { OpenAiResponsesClient(config(limits = ProtocolLimits(maxResponseBytes = 512))).completeStreaming(request()) {} }.kind)
        server.enqueue(sse(added(message("", "in_progress")), textDelta("中".repeat(6)), completed(response(message("中".repeat(6))))))
        assertEquals(ChatErrorKind.RESPONSE_TOO_LARGE, assertFailsWith<ChatClientException> { OpenAiResponsesClient(config(limits = ProtocolLimits(maxMessageBytes = 16))).completeStreaming(request()) {} }.kind)
        assertEquals(2, server.requestCount)
    }

    @Test fun interruptedNetworkAfterTextNeverReposts(): Unit = runBlocking {
        server.enqueue(sse(added(message("", "in_progress")), textDelta("Partial"), completed(response(message("Partial")))).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
        val error = assertFailsWith<ChatClientException> { OpenAiResponsesClient(config()).completeStreaming(request()) {} }
        assertTrue(error.kind in setOf(ChatErrorKind.NETWORK, ChatErrorKind.PROTOCOL, ChatErrorKind.INCOMPLETE_RESPONSE)); safe(error)
        assertEquals(1, server.requestCount)
    }

    @Test fun cancellationWhileStreamingDoesNotDeliverFinalOrRetry(): Unit = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val job = launch(Dispatchers.Default) { OpenAiResponsesClient(config()).completeStreaming(request()) {} }
        assertNotNull(withContext(Dispatchers.IO) { server.takeRequest(5, TimeUnit.SECONDS) })
        withTimeout(5000) { job.cancelAndJoin() }
        assertTrue(job.isCancelled); assertEquals(1, server.requestCount)
    }
}
