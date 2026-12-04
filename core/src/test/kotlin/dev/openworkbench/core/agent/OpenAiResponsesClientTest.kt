package dev.openworkbench.core.agent

import kotlinx.coroutines.*
import dev.openworkbench.core.safety.ActionClass
import dev.openworkbench.core.safety.ApprovalScope
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit
import kotlin.test.*

/** Only local MockWebServer, fake key/domain/model. No build execution or live service required. */
class OpenAiResponsesClientTest {
    private val server = MockWebServer()
    @Before fun start() { server.start() }
    @After fun stop() { server.shutdown() }
    private val key = "fixture-responses-not-a-user-key"
    private fun config(path: String = "/v1", limits: ProtocolLimits = ProtocolLimits(), reasoning: ModelReasoning? = null) =
        OpenAiConfig(server.url(path).toString(), key, "fixture-model", limits, allowHttpForTests = true, reasoning = reasoning)
    private fun request(text: String = "Fixture question") = CompletionRequest(listOf(ChatMessage.user(text)))
    private fun message(text: String) = buildJsonObject {
        put("id", "msg_fixture"); put("type", "message"); put("role", "assistant"); put("status", "completed")
        put("content", buildJsonArray { add(buildJsonObject { put("type", "output_text"); put("text", text) }) })
    }
    private fun function(id: String = "call_exact", args: String = "{\"path\":\"README.md\"}", itemId: String = "fc_fixture") = buildJsonObject {
        put("id", itemId); put("type", "function_call"); put("status", "completed")
        put("call_id", id); put("name", "read_file"); put("arguments", args)
    }
    private fun response(vararg output: JsonObject, status: String = "completed") = buildJsonObject {
        put("id", "resp_fixture"); put("object", "response"); put("status", status); put("error", JsonNull)
        put("output", JsonArray(output.toList()))
    }
    private fun json(root: JsonObject) = MockResponse().setHeader("Content-Type", "application/json").setBody(root.toString())
    private fun body() = Json.parseToJsonElement(assertNotNull(server.takeRequest(5, TimeUnit.SECONDS)).body.readUtf8()).jsonObject
    private fun safe(error: ChatClientException) {
        assertFalse(error.message.orEmpty().contains(key)); assertFalse(error.message.orEmpty().contains("fixture-private-body"))
        assertNull(error.cause)
    }

    @Test fun rootV1AndAlreadyResponsesPathsUseCorrectEndpointAndHeaders(): Unit = runBlocking {
        for (path in listOf("/v1", "/v1/", "/v1/responses", "/v1/responses/")) {
            server.enqueue(json(response(message("Fixture reply"))))
            val result = OpenAiResponsesClient(config(path)).complete(request())
            assertEquals("Fixture reply", result.text)
            val sent = assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            assertEquals("POST", sent.method); assertEquals("/v1/responses", sent.path)
            assertEquals("Bearer $key", sent.getHeader("Authorization")); assertEquals("application/json", sent.getHeader("Accept"))
            assertTrue(sent.getHeader("Content-Type").orEmpty().startsWith("application/json"))
            val encoded = Json.parseToJsonElement(sent.body.readUtf8()).jsonObject
            assertEquals(JsonPrimitive(false), encoded["store"]); assertEquals(JsonPrimitive(false), encoded["stream"])
            assertEquals("fixture-model", encoded["model"]?.jsonPrimitive?.content)
            assertFalse(encoded.containsKey("previous_response_id")); assertFalse(encoded.containsKey("conversation")); assertFalse(encoded.containsKey("include"))
        }
    }

    @Test fun completeHistoryAndFlatFunctionsPreserveExactCallIdAcrossTwoRounds(): Unit = runBlocking {
        server.enqueue(json(response(function())))
        server.enqueue(json(response(message("Read verified file"))))
        val tool = ToolDefinition("read_file", "Fixture read only", buildJsonObject { put("type", "object"); put("properties", buildJsonObject {}) })
        val initial = listOf(ChatMessage.system("Fixture system"), ChatMessage.user("Read a file"))
        val client = OpenAiResponsesClient(config())
        val first = client.complete(CompletionRequest(initial, listOf(tool)))
        assertEquals("call_exact", first.toolCalls.single().id)
        assertNotEquals("fc_fixture", first.toolCalls.single().id)
        val firstWire = body()
        val definition = firstWire["tools"]!!.jsonArray.single().jsonObject
        assertEquals("read_file", definition["name"]?.jsonPrimitive?.content)
        assertEquals("function", definition["type"]?.jsonPrimitive?.content)
        assertEquals(tool.parameters, definition["parameters"]); assertFalse(definition.containsKey("function"))
        assertEquals(JsonPrimitive(false), definition["strict"])
        val history = initial + ChatMessage.assistant(first.text, first.toolCalls) + ChatMessage.tool("call_exact", "Fixture file contents")
        assertEquals("Read verified file", client.complete(CompletionRequest(history, listOf(tool))).text)
        val wire = body()
        val inputs = wire["input"]!!.jsonArray
        assertEquals(4, inputs.size)
        assertEquals("system", inputs[0].jsonObject["role"]?.jsonPrimitive?.content)
        assertEquals("Fixture system", inputs[0].jsonObject["content"]?.jsonPrimitive?.content)
        assertEquals("function_call", inputs[2].jsonObject["type"]?.jsonPrimitive?.content)
        assertEquals("call_exact", inputs[2].jsonObject["call_id"]?.jsonPrimitive?.content)
        assertEquals("{\"path\":\"README.md\"}", inputs[2].jsonObject["arguments"]?.jsonPrimitive?.content)
        assertEquals("function_call_output", inputs[3].jsonObject["type"]?.jsonPrimitive?.content)
        assertEquals("call_exact", inputs[3].jsonObject["call_id"]?.jsonPrimitive?.content)
        assertEquals("Fixture file contents", inputs[3].jsonObject["output"]?.jsonPrimitive?.content)
        assertEquals(JsonPrimitive(false), wire["store"]); assertFalse(wire.containsKey("previous_response_id"))
    }

    @Test fun actualAgentLoopPerformsOneValidatedReadAndSendsPairedResponsesFollowup(): Unit = runBlocking {
        server.enqueue(json(response(function())))
        server.enqueue(json(response(message("Fixture grounded answer"))))
        var executions = 0
        val executor = object : ToolExecutor {
            override suspend fun validate(call: ToolCall): ToolValidation {
                assertEquals("call_exact", call.id)
                assertEquals("README.md", call.arguments["path"]?.jsonPrimitive?.content)
                return ToolValidation.Ready(ApprovalScope(ActionClass.READ, "fixture-repository", "read_file"), "fixture-plan")
            }
            override suspend fun execute(call: ValidatedToolCall): ToolExecutionResult {
                executions++
                assertFalse(call.approvalConsumed)
                assertEquals("fixture-plan", call.executionPayload)
                return ToolExecutionResult.Success("Fixture actual read result")
            }
        }
        val definition = ToolDefinition("read_file", "Fixture tool", buildJsonObject { put("type", "object") })
        val completed = assertIs<AgentResult.Completed>(AgentLoop(OpenAiResponsesClient(config()), executor)
            .run(listOf(ChatMessage.user("Read fixture")), listOf(definition)))
        assertEquals("Fixture grounded answer", completed.turn.text)
        assertEquals(1, executions)
        ChatJson.validateConversation(completed.messages, ProtocolLimits())
        body()
        val followup = body()["input"]!!.jsonArray.map { it.jsonObject }
        val functionInput = followup.single { it["type"]?.jsonPrimitive?.content == "function_call" }
        val functionOutput = followup.single { it["type"]?.jsonPrimitive?.content == "function_call_output" }
        assertEquals(JsonPrimitive("call_exact"), functionInput["call_id"])
        assertEquals(functionInput["call_id"], functionOutput["call_id"])
        assertEquals(JsonPrimitive("Fixture actual read result"), functionOutput["output"])
        assertEquals(2, server.requestCount)
    }

    @Test fun effortMapsToReasoningObjectAndDefaultOmitsAllReasoning(): Unit = runBlocking {
        for (effort in listOf(null, "none", "minimal", "low", "medium", "high", "xhigh")) {
            server.enqueue(json(response(message("OK"))))
            OpenAiResponsesClient(config(reasoning = effort?.let { ModelReasoning.Effort(it) })).complete(request())
            val encoded = body()
            if (effort == null) assertFalse(encoded.containsKey("reasoning"))
            else assertEquals(buildJsonObject { put("effort", effort) }, encoded["reasoning"])
            assertFalse(encoded.containsKey("reasoning_effort")); assertFalse(encoded.containsKey("thinking"))
        }
    }

    @Test fun thinkingAndMalformedUtf16AreRejectedBeforeAnyHttpRequest(): Unit = runBlocking {
        for (enabled in listOf(true, false)) {
            val client = OpenAiResponsesClient(config(reasoning = ModelReasoning.Thinking(enabled)))
            safe(assertFailsWith<ChatClientException> { client.complete(request()) })
            safe(assertFailsWith<ChatClientException> { client.completeStreaming(request()) {} })
        }
        safe(assertFailsWith<ChatClientException> { OpenAiResponsesClient(config()).complete(request("\uD800")) })
        assertEquals(0, server.requestCount)
    }

    @Test fun orphanOrChangedToolPairAndOversizedContextNeverDispatch(): Unit = runBlocking {
        val client = OpenAiResponsesClient(config())
        for (messages in listOf(listOf(ChatMessage.tool("foreign", "Result")),
            listOf(ChatMessage.user("go"), ChatMessage.assistant(null, listOf(ToolCall("call_a", "read_file", buildJsonObject {}))), ChatMessage.tool("call_b", "result")))) {
            safe(assertFailsWith<ChatClientException> { client.complete(CompletionRequest(messages)) })
        }
        val error = assertFailsWith<ChatClientException> { OpenAiResponsesClient(config(limits = ProtocolLimits(maxMessageBytes = 8))).complete(request("中".repeat(3))) }
        assertEquals(ChatErrorKind.CONTEXT_LIMIT, error.kind); assertEquals(0, server.requestCount)
    }

    @Test fun usageAndVisibleTextAreParsedWhileOpaqueReasoningIsNeverReplayed(): Unit = runBlocking {
        val opaque = buildJsonObject { put("type", "reasoning"); put("id", "rs_fixture"); put("encrypted_content", "fixture-private-body"); put("summary", buildJsonArray {}) }
        server.enqueue(json(JsonObject(response(opaque, message("Visible")) + ("usage" to buildJsonObject { put("input_tokens", 2); put("output_tokens", 3); put("total_tokens", 5) }))))
        val turn = OpenAiResponsesClient(config()).complete(request())
        assertEquals("Visible", turn.text); assertEquals(TokenUsage(2, 3, 5), turn.usage)
        assertFalse(turn.toString().contains("fixture-private-body"))
        server.enqueue(json(response(message("Next"))))
        body()
        OpenAiResponsesClient(config()).complete(CompletionRequest(listOf(ChatMessage.user("Q"), ChatMessage.assistant(turn.text), ChatMessage.user("Next"))))
        assertFalse(body().toString().contains("fixture-private-body"))
    }

    @Test fun malformedUnknownFailedAndIncompleteJsonCannotPretendSuccess(): Unit = runBlocking {
        val cases = listOf(buildJsonObject { put("output_text", "fixture-private-body") },
            response(message("partial"), status = "incomplete"), response(message("partial"), status = "failed"),
            response(buildJsonObject { put("type", "web_search_call"); put("id", "ws_fixture") }),
            response(function(args = "[1,2]")), response(function(args = "{\"path\":")),
            response(function(), function(itemId = "fc_other")),
            JsonObject(response(message("OK")) + ("error" to buildJsonObject { put("message", "fixture-private-body") })))
        for (root in cases) {
            server.enqueue(json(root))
            val error = assertFailsWith<ChatClientException> { OpenAiResponsesClient(config()).complete(request()) }
            val expected = when (root["status"]?.jsonPrimitive?.content) {
                "failed" -> ChatErrorKind.PROVIDER_FAILED
                "incomplete", "in_progress", "queued" -> ChatErrorKind.INCOMPLETE_RESPONSE
                else -> ChatErrorKind.PROTOCOL
            }
            assertEquals(expected, error.kind); safe(error)
        }
        assertEquals(cases.size, server.requestCount)
        // Send an actual JSON escape, rather than letting MockResponse repair raw UTF-16 to '?'.
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(response(message("PLACEHOLDER")).toString().replace("PLACEHOLDER", "\\ud800")))
        assertEquals(ChatErrorKind.PROTOCOL, assertFailsWith<ChatClientException> { OpenAiResponsesClient(config()).complete(request()) }.kind)
        assertEquals(cases.size + 1, server.requestCount)
    }

    @Test fun responseTextArgumentsDepthAndRequestWireAllKeepTheirBudgets(): Unit = runBlocking {
        server.enqueue(json(response(message("中".repeat(20)))))
        assertEquals(ChatErrorKind.RESPONSE_TOO_LARGE, assertFailsWith<ChatClientException> { OpenAiResponsesClient(config(limits = ProtocolLimits(maxMessageBytes = 16))).complete(request("hi")) }.kind)
        server.enqueue(json(response(function(args = "{\"x\":\"" + "x".repeat(100) + "\"}"))))
        assertEquals(ChatErrorKind.RESPONSE_TOO_LARGE, assertFailsWith<ChatClientException> { OpenAiResponsesClient(config(limits = ProtocolLimits(maxArgumentsBytes = 16))).complete(request()) }.kind)
        val nested = "{\"x\":".repeat(20) + "0" + "}".repeat(20)
        server.enqueue(json(response(function(args = nested))))
        assertEquals(ChatErrorKind.PROTOCOL, assertFailsWith<ChatClientException> { OpenAiResponsesClient(config(limits = ProtocolLimits(maxJsonDepth = 8))).complete(request()) }.kind)
        val before = server.requestCount
        assertEquals(ChatErrorKind.REQUEST_TOO_LARGE, assertFailsWith<ChatClientException> { OpenAiResponsesClient(config(limits = ProtocolLimits(maxRequestBytes = 32))).complete(request()) }.kind)
        assertEquals(before, server.requestCount)
    }

    @Test fun redirectsAndHttpErrorsNeverReplayOrLeakBodiesIncludingZeroRetryAfter503(): Unit = runBlocking {
        val destination = MockWebServer(); destination.start()
        try {
            server.enqueue(MockResponse().setResponseCode(307).setHeader("Location", destination.url("/stolen")).setBody(key))
            val redirect = assertFailsWith<ChatClientException> { OpenAiResponsesClient(config()).complete(request()) }
            assertEquals(307, redirect.statusCode); safe(redirect); assertEquals(0, destination.requestCount)
            for (status in listOf(401, 403, 429, 500, 503)) {
                server.enqueue(MockResponse().setResponseCode(status).setHeader("Retry-After", "0").setBody("$key fixture-private-body"))
                val before = server.requestCount
                val error = assertFailsWith<ChatClientException> { OpenAiResponsesClient(config()).completeStreaming(request()) {} }
                assertEquals(ChatErrorKind.HTTP, error.kind); assertEquals(status, error.statusCode); safe(error)
                assertEquals(before + 1, server.requestCount)
            }
        } finally { destination.shutdown() }
    }

    @Test fun cancellationCancelsUnderlyingCallWithoutReplay(): Unit = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val http = OkHttpClient()
        val job = launch(Dispatchers.Default) { OpenAiResponsesClient(config(), http).complete(request()) }
        assertNotNull(withContext(Dispatchers.IO) { server.takeRequest(5, TimeUnit.SECONDS) })
        withTimeout(5000) { job.cancelAndJoin() }
        assertEquals(1, server.requestCount); assertTrue(job.isCancelled)
    }

    @Test fun declaredAndChunkedBodiesAreBoundedBeforeParsingAndErrorsSanitized(): Unit = runBlocking {
        for (chunked in listOf(false, true)) {
            val text = "fixture-private-body".repeat(200)
            val mock = if (chunked) MockResponse().setChunkedBody(text, 17) else MockResponse().setBody(text)
            server.enqueue(mock.setHeader("Content-Type", "application/json"))
            val error = assertFailsWith<ChatClientException> { OpenAiResponsesClient(config(limits = ProtocolLimits(maxResponseBytes = 512))).complete(request()) }
            assertEquals(ChatErrorKind.RESPONSE_TOO_LARGE, error.kind); safe(error)
        }
    }
}
