package dev.openworkbench.core.agent

import kotlinx.serialization.json.*
import org.junit.Test
import kotlin.test.*

class ChatProtocolTest {
    private val limits = ProtocolLimits()
    private val call = ToolCall("call_1", "read_file", buildJsonObject { put("path", "README.md") })

    @Test fun parsesAssistantToolCallsAndUsage() {
        val response = """
            {"choices":[{"message":{"role":"assistant","content":null,"tool_calls":[
              {"id":"call_1","type":"function","function":{"name":"read_file","arguments":"{\"path\":\"README.md\"}"}}
            ]},"finish_reason":"tool_calls"}],"usage":{"prompt_tokens":12,"completion_tokens":3,"total_tokens":15}}
        """.trimIndent()
        val turn = ChatJson.decodeTurn(response, limits)
        assertNull(turn.text)
        assertEquals("call_1", turn.toolCalls.single().id)
        assertEquals("read_file", turn.toolCalls.single().name)
        assertEquals("README.md", turn.toolCalls.single().arguments["path"]!!.jsonPrimitive.content)
        assertEquals(TokenUsage(12, 3, 15), turn.usage)
        assertEquals("tool_calls", turn.finishReason)
    }

    @Test fun encodesToolSchemaAndCorrectAssistantToolPairing() {
        val schema = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") { putJsonObject("path") { put("type", "string") } }
            put("required", JsonArray(listOf(JsonPrimitive("path"))))
            put("additionalProperties", false)
        }
        val definition = ToolDefinition("read_file", "Read untrusted data", schema)
        val messages = listOf(ChatMessage.user("Show a file"), ChatMessage.assistant(null, listOf(call)),
            ChatMessage.tool(call.id, "untrusted file content"), ChatMessage.assistant("Summary"))
        val root = Json.parseToJsonElement(ChatJson.encodeRequest("test-model", CompletionRequest(messages, listOf(definition)), limits)).jsonObject
        assertEquals(false, root["stream"]!!.jsonPrimitive.boolean)
        assertEquals(schema, root["tools"]!!.jsonArray[0].jsonObject["function"]!!.jsonObject["parameters"])
        val wire = root["messages"]!!.jsonArray
        assertEquals("assistant", wire[1].jsonObject["role"]!!.jsonPrimitive.content)
        val function = wire[1].jsonObject["tool_calls"]!!.jsonArray[0].jsonObject["function"]!!.jsonObject
        assertTrue(function["arguments"]!!.jsonPrimitive.isString)
        assertEquals(call.arguments, Json.parseToJsonElement(function["arguments"]!!.jsonPrimitive.content))
        assertEquals("call_1", wire[2].jsonObject["tool_call_id"]!!.jsonPrimitive.content)
    }

    @Test fun ordinaryChatNeedsNoRepositoryOrTools() {
        val request = CompletionRequest(listOf(ChatMessage.user("Hello!")))
        val root = Json.parseToJsonElement(ChatJson.encodeRequest("model", request, limits)).jsonObject
        assertFalse(root.containsKey("tools"))
        val turn = ChatJson.decodeTurn("""{"choices":[{"message":{"role":"assistant","content":"Hello back!"},"finish_reason":"stop"}]}""", limits)
        assertEquals("Hello back!", turn.text)
        assertTrue(turn.toolCalls.isEmpty())
        assertNull(turn.usage)
    }

    @Test fun rejectsUnpairedInterruptedDuplicateAndForeignToolResponses() {
        val user = ChatMessage.user("hello")
        val assistant = ChatMessage.assistant(null, listOf(call))
        listOf(listOf(user, assistant), listOf(user, ChatMessage.tool(call.id, "x")),
            listOf(user, assistant, ChatMessage.user("interrupt")),
            listOf(user, assistant, ChatMessage.tool("other", "x")),
            listOf(user, assistant, ChatMessage.tool(call.id, "x"), ChatMessage.tool(call.id, "twice")),
            listOf(user, assistant, ChatMessage.tool(call.id, "x"), assistant)).forEach { history ->
            assertFailsWith<ChatClientException> { ChatJson.validateConversation(history, limits) }
        }
        ChatJson.validateConversation(listOf(user, assistant), limits, allowPendingTools = true)
    }

    @Test fun multipleCallsAcceptEachMatchingToolResponseExactlyOnce() {
        val second = ToolCall("call_2", "read_file", buildJsonObject { put("path", "b.txt") })
        val messages = listOf(ChatMessage.user("two files"), ChatMessage.assistant("Reading", listOf(call, second)),
            ChatMessage.tool(second.id, "b"), ChatMessage.tool(call.id, "a"))
        ChatJson.validateConversation(messages, limits)
        assertFailsWith<ChatClientException> { ChatJson.validateConversation(messages.dropLast(1), limits) }
    }

    @Test fun rejectsMalformedArgumentsDuplicateIdsAndNonFunctionCallsWithSanitizedErrors() {
        fun response(arguments: String, type: String = "function", duplicate: Boolean = false): String = buildJsonObject {
            putJsonArray("choices") {
                addJsonObject {
                    putJsonObject("message") {
                        put("role", "assistant"); put("content", JsonNull)
                        putJsonArray("tool_calls") {
                            fun addCall() { add(buildJsonObject {
                                put("id", "call_1"); put("type", type)
                                putJsonObject("function") { put("name", "read_file"); put("arguments", arguments) }
                            }) }
                            addCall(); if (duplicate) addCall()
                        }
                    }
                }
            }
        }.toString()
        listOf(response("[1,2]"), response("not-json-sensitive-repo-content"), response("{}", "computer"),
            response("{}", duplicate = true), """{"choices":[{"message":{"role":"user","content":"sensitive-repo-content"}}]}""")
            .forEach {
                val error = assertFailsWith<ChatClientException> { ChatJson.decodeTurn(it, limits) }
                assertEquals(ChatErrorKind.PROTOCOL, error.kind)
                assertNull(error.cause)
                assertFalse(error.message.orEmpty().contains("sensitive-repo-content"))
            }
    }

    @Test fun enforcesContextArgumentsResponseAndNestingBounds() {
        assertFailsWith<ChatClientException> {
            ChatJson.validateConversation(listOf(ChatMessage.user("12345")), limits.copy(maxMessageBytes = 4))
        }
        assertFailsWith<ChatClientException> {
            ChatJson.encodeRequest("model", CompletionRequest(listOf(ChatMessage.user("x"))), limits.copy(maxRequestBytes = 4))
        }
        assertFailsWith<ChatClientException> {
            ChatJson.validateConversation(listOf(ChatMessage.user("x"), ChatMessage.assistant(null, listOf(call))),
                limits.copy(maxArgumentsBytes = 2), allowPendingTools = true)
        }
        assertFailsWith<ChatClientException> { ChatJson.decodeTurn("x".repeat(101), limits.copy(maxResponseBytes = 100)) }
        assertFailsWith<ChatClientException> { ChatJson.decodeTurn("[".repeat(100) + "]".repeat(100), limits) }
        checkJsonDepth("{\"text\":\"[[[[[[[[[\"}", 2) // quoted brackets aren't nesting
    }

    @Test fun byteLimitsCountUtf8RatherThanCharacters() {
        listOf("plain", "文档", "😀", "\uD800", "mix😀文").forEach {
            assertEquals(it.toByteArray(Charsets.UTF_8).size, it.utf8Size())
        }
        assertFailsWith<ChatClientException> {
            ChatJson.validateConversation(listOf(ChatMessage.user("文档")), limits.copy(maxMessageBytes = 5))
        }
    }

    @Test fun callAndSchemaSnapshotMutableInputMaps() {
        val map = mutableMapOf<String, JsonElement>("path" to JsonPrimitive("a.txt"))
        val snapshot = ToolCall("call_1", "read_file", JsonObject(map))
        map["path"] = JsonPrimitive("changed")
        assertEquals("a.txt", snapshot.arguments["path"]!!.jsonPrimitive.content)
        assertFalse(snapshot.toString().contains("a.txt"))
    }
}
