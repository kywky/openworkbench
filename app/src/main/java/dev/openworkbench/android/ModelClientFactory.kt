package dev.openworkbench.android

import dev.openworkbench.core.agent.OpenAiConfig
import dev.openworkbench.core.agent.OpenAiChatClient
import dev.openworkbench.core.agent.OpenAiResponsesClient
import dev.openworkbench.core.agent.StreamingChatClient

/** The declared channel protocol, never URL guessing or automatic cross-protocol fallback. */
internal object ModelClientFactory {
    fun create(config: OpenAiConfig, protocol: ModelApiProtocol): StreamingChatClient = when (protocol) {
        ModelApiProtocol.CHAT_COMPLETIONS -> OpenAiChatClient(config)
        ModelApiProtocol.RESPONSES -> OpenAiResponsesClient(config)
    }
}
