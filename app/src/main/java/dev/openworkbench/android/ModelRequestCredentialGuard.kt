package dev.openworkbench.android

import dev.openworkbench.core.agent.*

/** Scans model request data, never the provider authentication header which intentionally uses its key. */
object ModelRequestCredentialGuard {
    fun wrap(delegate: ChatClient, secrets: () -> List<String>): ChatClient = ChatClient { request ->
        require(!contains(request, secrets())) { "请求内容含本机凭据或超出安全检查预算，已停止发送。" }
        delegate.complete(request)
    }
    fun contains(messages: List<ChatMessage>, secrets: List<String>): Boolean = messages.any { message ->
        CredentialTextPolicy.contains(message.content.orEmpty(), secrets) ||
            CredentialTextPolicy.contains(message.toolCallId.orEmpty(), secrets) ||
            message.toolCalls.any { call -> CredentialTextPolicy.contains(call.approvalPayload(), secrets) }
    }
    fun contains(request: CompletionRequest, secrets: List<String>): Boolean =
        contains(request.messages, secrets) || request.tools.any { tool ->
            CredentialTextPolicy.contains(tool.name, secrets) || CredentialTextPolicy.contains(tool.description, secrets) ||
                CredentialTextPolicy.contains(tool.parameters.toString(), secrets)
        }
}
