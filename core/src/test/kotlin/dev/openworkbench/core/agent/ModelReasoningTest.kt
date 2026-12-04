package dev.openworkbench.core.agent

import kotlinx.serialization.json.*
import org.junit.Test
import kotlin.test.*

/** Pure fixture tests: no Android state, user keys, vault or external model service. */
class ModelReasoningTest {
    private val limits = ProtocolLimits()
    private val request = CompletionRequest(listOf(ChatMessage.user("fixture question")))

    @Test fun nullOmitsOptionsEvenForModelNamesSuggestingReasoning() {
        val legacy = ChatJson.encodeRequest("fixture-reasoner-thinking", request, limits, true)
        val explicitNull = ChatJson.encodeRequest("fixture-reasoner-thinking", request, limits, true, null)
        assertEquals(legacy, explicitNull)
        val root = Json.parseToJsonElement(legacy).jsonObject
        assertEquals(setOf("model", "stream", "messages"), root.keys)
        assertTrue(root.getValue("stream").jsonPrimitive.boolean)
        assertFalse(root.containsKey("reasoning_effort"))
        assertFalse(root.containsKey("thinking"))
        assertFalse(root.containsKey("temperature"))
        // Old positional constructor arguments keep their meaning; reasoning is appended last.
        val config = OpenAiConfig("https://fixture.example/v1", "fixture-only-key", "fixture-model", limits, false)
        assertNull(config.reasoning)
        assertEquals("https://fixture.example/v1/chat/completions", config.endpoint.toString())
    }

    @Test fun effortAcceptsOnlyExactWhitelistedWireValues() {
        for (value in listOf("none", "minimal", "low", "medium", "high", "xhigh")) {
            val reasoning = ModelReasoning.Effort(value)
            val root = Json.parseToJsonElement(ChatJson.encodeRequest("fixture-model", request, limits, reasoning = reasoning)).jsonObject
            assertEquals(setOf("model", "stream", "messages", "reasoning_effort"), root.keys)
            assertEquals(JsonPrimitive(value), root.getValue("reasoning_effort"))
            assertFalse(root.containsKey("thinking"))
            assertFalse(root.containsKey("temperature"))
        }
    }

    @Test fun invalidEffortAndInvalidCopyFailWithoutEchoingUntrustedValue() {
        for (value in listOf("", "HIGH", " high", "high ", "max", "auto", "high\n", "{\"temperature\":0}", "fixture-untrusted-private-value")) {
            val error = assertFailsWith<IllegalArgumentException> { ModelReasoning.Effort(value) }
            assertEquals("Unsupported reasoning effort", error.message)
        }
        assertFailsWith<IllegalArgumentException> { ModelReasoning.Effort("low").copy(value = "not-allowed") }
    }

    @Test fun thinkingEmitsOnlyAnExplicitEnabledOrDisabledType() {
        for (enabled in listOf(true, false)) {
            val root = Json.parseToJsonElement(ChatJson.encodeRequest("fixture-model", request, limits, reasoning = ModelReasoning.Thinking(enabled))).jsonObject
            assertEquals(setOf("model", "stream", "messages", "thinking"), root.keys)
            assertEquals(buildJsonObject { put("type", if (enabled) "enabled" else "disabled") }, root.getValue("thinking"))
            assertFalse(root.containsKey("reasoning_effort"))
            assertFalse(root.containsKey("temperature"))
        }
    }

    @Test fun reasoningFieldsRemainInsideExistingRequestByteBudget() {
        val baseline = ChatJson.encodeRequest("fixture-model", request, limits)
        val bounded = limits.copy(maxRequestBytes = baseline.toByteArray(Charsets.UTF_8).size)
        assertEquals(baseline, ChatJson.encodeRequest("fixture-model", request, bounded))
        for (reasoning in listOf(ModelReasoning.Effort("high"), ModelReasoning.Thinking(true))) {
            val error = assertFailsWith<ChatClientException> {
                ChatJson.encodeRequest("fixture-model", request, bounded, reasoning = reasoning)
            }
            assertEquals(ChatErrorKind.REQUEST_TOO_LARGE, error.kind)
        }
    }

    @Test fun providerReasoningAndEncryptedStateAreNotParsedOrReplayed() {
        val turn = ChatJson.decodeTurn("""{"choices":[{"message":{"role":"assistant","content":"fixture answer","reasoning_content":"fixture hidden text","reasoning":{"encrypted_content":"fixture opaque state"}},"finish_reason":"stop"}]}""", limits)
        assertEquals("fixture answer", turn.text)
        val accumulator = ChatJson.StreamAccumulator(limits)
        accumulator.accept("""{"choices":[{"delta":{"content":"fixture streamed answer","reasoning_content":"fixture hidden text","reasoning":{"encrypted_content":"fixture opaque state"}},"finish_reason":"stop"}]}""")
        val streamed = accumulator.build()
        assertEquals("fixture streamed answer", streamed.text)
        for (answer in listOf(turn, streamed)) {
            val encoded = ChatJson.encodeRequest("fixture-model", CompletionRequest(listOf(ChatMessage.assistant(answer.text))), limits)
            assertFalse(encoded.contains("fixture hidden text"))
            assertFalse(encoded.contains("fixture opaque state"))
            assertFalse(encoded.contains("encrypted_content"))
            assertFalse(encoded.contains("reasoning_content"))
        }
    }
}
