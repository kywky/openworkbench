package dev.openworkbench.android

import dev.openworkbench.core.agent.*
import kotlinx.serialization.json.*
import org.junit.Test
import kotlin.test.*

class ModelRequestCredentialGuardTest {
    private val secret = "fixture-local-key-987"
    @Test fun checksEveryMessageRoleWithoutSerializingChatMessage() {
        for (message in listOf(ChatMessage.system(secret), ChatMessage.user(secret), ChatMessage.assistant(secret), ChatMessage.tool("call1", secret))) {
            assertTrue(ModelRequestCredentialGuard.contains(listOf(message), listOf(secret)))
        }
        assertFalse(ModelRequestCredentialGuard.contains(listOf(ChatMessage.user("ordinary")), listOf(secret)))
    }
    @Test fun decodedToolArgumentsAndToolResultHistoryCannotBeResent() {
        val escaped = secret.map { "\\u%04x".format(it.code) }.joinToString("")
        val call = ToolCall("call1", "read_file", Json.parseToJsonElement("{\"value\":\"$escaped\"}").jsonObject)
        assertTrue(ModelRequestCredentialGuard.contains(CompletionRequest(listOf(ChatMessage.assistant(null, listOf(call)))), listOf(secret)))
        assertTrue(ModelRequestCredentialGuard.contains(CompletionRequest(listOf(ChatMessage.tool("call1", "{\"value\":\"$escaped\"}"))), listOf(secret)))
    }
    @Test fun checksDefinitionsAndLeavesOrdinaryProtocolUnchanged() {
        val safe = ToolDefinition("read_file", "Read a file", buildJsonObject { put("type", "object") })
        val unsafe = ToolDefinition("read_file", secret, safe.parameters)
        val messages = listOf(ChatMessage.user("hello"))
        assertFalse(ModelRequestCredentialGuard.contains(CompletionRequest(messages, listOf(safe)), listOf(secret)))
        assertTrue(ModelRequestCredentialGuard.contains(CompletionRequest(messages, listOf(unsafe)), listOf(secret)))
        assertFalse(ModelRequestCredentialGuard.contains(CompletionRequest(messages, listOf(safe)), listOf("")))
        assertEquals("hello", messages.single().content)
    }
}
