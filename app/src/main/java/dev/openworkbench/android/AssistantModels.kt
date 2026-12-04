package dev.openworkbench.android

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

@Serializable
enum class ReasoningMode { NONE, EFFORT, THINKING }

/** Capabilities are explicit user configuration, not a claim that a service has been verified. */
@Serializable
data class ModelPreset(
    val id: String,
    val name: String = "",
    val toolsEnabled: Boolean = true,
    val reasoningMode: ReasoningMode = ReasoningMode.NONE,
    val efforts: List<String> = listOf("low", "medium", "high"),
)

@Serializable
enum class ModelApiProtocol(val label: String) { CHAT_COMPLETIONS("Chat Completions"), RESPONSES("Responses") }

@Serializable
data class ModelChannel(val id: String, val name: String, val baseUrl: String, val models: List<ModelPreset> = emptyList(),
                        val apiProtocol: ModelApiProtocol = ModelApiProtocol.CHAT_COMPLETIONS)

@Serializable
data class ModelSelection(val channelId: String, val modelId: String, val reasoning: String = "")

/** This value lives only in the encrypted credential envelope; never pass it to a UI snapshot. */
@Serializable
data class ChannelCredential(val apiKey: String = "", val profileId: String = "") {
    override fun toString(): String = "ChannelCredential(redacted)"
}

@Serializable
data class ConversationRecord(
    val id: String,
    val title: String = "新对话",
    // Messages have ONE canonical store: StoredState.messages with conversationId.
    @Transient val messages: List<ChatLine> = emptyList(),
    val selectedRepoId: Long? = null,
    val selection: ModelSelection? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val generation: Long = 0,
)

data class AssistantSnapshot(val state: StoredState, val credentials: Credentials) {
    override fun toString(): String = "AssistantSnapshot(redacted)"
}
