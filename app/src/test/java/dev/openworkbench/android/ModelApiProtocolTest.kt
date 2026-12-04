package dev.openworkbench.android

import dev.openworkbench.core.agent.OpenAiConfig
import dev.openworkbench.core.agent.OpenAiChatClient
import dev.openworkbench.core.agent.OpenAiResponsesClient
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Test
import kotlin.test.*

class ModelApiProtocolTest {
    private val channel = ModelChannel("fixture", "Fixture", "https://fixture.invalid/v1", listOf(ModelPreset("fixture-model")))

    @Test fun oldChannelJsonDefaultsToChatCompletionsAndNewProtocolRoundTrips() {
        val oldJson = """{"id":"fixture","name":"Fixture","baseUrl":"https://fixture.invalid/v1","models":[]}"""
        assertEquals(ModelApiProtocol.CHAT_COMPLETIONS, Json.decodeFromString<ModelChannel>(oldJson).apiProtocol)
        val responses = channel.copy(apiProtocol = ModelApiProtocol.RESPONSES)
        assertEquals(responses, Json.decodeFromString<ModelChannel>(Json.encodeToString(responses)))
        assertEquals(channel, Json.decodeFromString<ModelChannel>(Json.encodeToString(channel)))
    }

    @Test fun protocolSwitchIsAConnectionChangeButDisplayRenameIsNot() {
        assertTrue(AssistantStatePolicy.connectionChanged(channel, channel.copy(apiProtocol = ModelApiProtocol.RESPONSES), false))
        assertTrue(AssistantStatePolicy.connectionChanged(channel, channel, true))
        assertFalse(AssistantStatePolicy.connectionChanged(channel, channel.copy(name = "Renamed fixture"), false))
        assertFalse(AssistantStatePolicy.connectionChanged(channel, channel, false))
    }

    @Test fun responsesAcceptsExplicitEffortAndRejectsVendorThinkingBeforeNetwork() {
        val response = channel.copy(apiProtocol = ModelApiProtocol.RESPONSES, models = listOf(
            ModelPreset("fixture-model", reasoningMode = ReasoningMode.EFFORT, efforts = listOf("low", "high"))))
        assertEquals(response, AssistantStatePolicy.validateChannel(response))
        assertFailsWith<IllegalArgumentException> { AssistantStatePolicy.validateChannel(response.copy(models = listOf(
            ModelPreset("fixture-model", reasoningMode = ReasoningMode.THINKING)))) }
        assertNotNull(AssistantStatePolicy.validateChannel(channel.copy(models = listOf(
            ModelPreset("fixture-model", reasoningMode = ReasoningMode.THINKING)))))
    }

    @Test fun factoryUsesDeclaredProtocolWithoutDispatchingRequests() {
        val config = OpenAiConfig(channel.baseUrl, "fixture-only-key", "fixture-model")
        assertIs<OpenAiChatClient>(ModelClientFactory.create(config, ModelApiProtocol.CHAT_COMPLETIONS))
        assertIs<OpenAiResponsesClient>(ModelClientFactory.create(config, ModelApiProtocol.RESPONSES))
    }
}
