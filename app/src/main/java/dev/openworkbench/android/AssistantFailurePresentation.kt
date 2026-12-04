package dev.openworkbench.android

import dev.openworkbench.core.agent.*

/** Display diagnostics, never service bodies, network causes, endpoints or arbitrary exception text. */
internal object AssistantFailurePresentation {
    fun client(failure: ChatFailureDetails): String = when (failure.kind) {
        ChatErrorKind.HTTP -> {
            val code = failure.statusCode?.takeIf { it in 100..599 }
            val reason = when (code) {
                400, 422 -> "请求参数被服务拒绝。检查模型 ID、工具能力和思考参数是否与平台匹配。"
                401 -> "服务拒绝认证。检查此渠道 Key 是否有效、已过期或填错。"
                403 -> "服务拒绝访问。检查账号、模型权限及服务访问策略。"
                404 -> "API 路径或模型不存在。检查基址、模型 ID 和渠道协议选择，Chat Completions 与 Responses 的请求格式不同。"
                408, 504 -> "服务响应超时。检查服务状态或网络；不会自动重放本轮。"
                413 -> "服务认为请求过大。减少历史或仓库内容后再自行发起。"
                429 -> "服务限流或额度不足；仅凭状态码不能区分二者。检查平台额度与频率限制。"
                else -> if (code != null && code in 500..599) "服务端错误。检查服务状态；不会据此判断已发生操作被撤销。"
                    else "服务未接受请求。检查渠道选择的协议、接口、模型及权限。"
            }
            "模型请求失败${code?.let { "（HTTP $it）" }.orEmpty()}：$reason"
        }
        ChatErrorKind.NETWORK -> when (failure.networkIssue) {
            ChatNetworkIssue.TIMEOUT -> "模型请求超时：连接或读取超过时限。检查网络与服务状态；不会自动重放。"
            ChatNetworkIssue.DNS -> "模型地址解析失败：检查渠道域名、网络和 DNS 配置。"
            ChatNetworkIssue.TLS -> "模型 HTTPS 连接失败：证书或 TLS 校验未通过。检查服务证书，不要关闭验证。"
            ChatNetworkIssue.CONNECTION -> "无法连接模型服务：连接被拒绝或无法建立。检查服务地址和网络。"
            ChatNetworkIssue.OTHER, null -> "模型网络请求未完成：无法确认更具体原因。检查网络及服务状态。"
        }
        ChatErrorKind.PROTOCOL -> "模型返回格式不兼容或流式响应损坏：检查渠道选择的 Chat Completions / Responses 协议是否与服务匹配；不支持 Messages 或 Gemini 原生格式。"
        ChatErrorKind.RESPONSE_TOO_LARGE -> "模型响应超过本机安全读取上限，已停止处理；不是完整回复。"
        ChatErrorKind.REQUEST_TOO_LARGE -> "模型请求超过本机发送上限，请减少消息、工具或仓库内容。"
        ChatErrorKind.CONTEXT_LIMIT -> "本轮上下文超过消息或字节限制，请新建对话或减少内容。"
        ChatErrorKind.PROVIDER_FAILED -> "模型服务明确返回本轮失败，未取得可安全显示的更具体原因。检查平台状态、模型和协议配置；服务敏感原文不展示。"
        ChatErrorKind.INCOMPLETE_RESPONSE -> "模型服务返回未完成结果：可能达到生成限制，或仍在处理。此客户端不把它当作成功，不自动轮询或重放。"
    }

    fun exception(error: Exception, secrets: List<String>): String = when (error) {
        is ChatClientException -> client(ChatFailureDetails(error.kind, error.statusCode, error.networkIssue))
        is UserFacingException, is LocalStorageException -> CredentialTextPolicy.redact(
            error.message ?: "本机配置或保存失败。", secrets).take(2000)
        is IllegalArgumentException -> "本机配置或输入格式无效，请检查地址、模型 ID 和参数。"
        else -> "本轮在客户端处理时失败，未取得可安全显示的详细原因。请检查配置和网络；没有显示服务原文或密钥。"
    }

    fun stopped(result: AgentResult.Stopped, localFailure: String? = null): String = when (result.reason) {
        AgentStopReason.CLIENT_FAILED -> result.clientFailure?.let(::client) ?: localFailure ?: "模型请求失败，未取得更具体的安全错误分类。"
        AgentStopReason.CONTEXT_LIMIT -> "本轮消息、上下文或工具参数超过本机限制，请减少内容或新建对话。"
        AgentStopReason.MAX_TOOL_ROUNDS -> "达到本轮工具调用上限，流程已停止；未自动开始下一轮。"
        AgentStopReason.VALIDATION_FAILED -> "工具参数、权限或资源状态核对失败，未绕过执行前校验。"
        AgentStopReason.APPROVAL_REJECTED -> "工具审批被拒绝、过期或范围已变化，没有复用旧批准。"
        AgentStopReason.CONTINUATION_USED -> "该续跑已消费或不属于本轮，不能重复执行。"
        AgentStopReason.TOOL_OUTPUT_LIMIT -> "工具结果超过安全上限，未把不完整结果当作成功回复。"
        AgentStopReason.TOOL_FAILED -> "工具执行未成功，请查看对应工具卡和任务账本；不自动重发。"
        AgentStopReason.UNKNOWN_WRITE -> "工具执行中断，无法确认远端写入结果。只能只读核查，不自动重发。"
        AgentStopReason.CANCELLED -> "本轮已停止，已发出的请求或已发生的操作不能撤回。"
    }

    fun inlineTask(task: TaskRecord): Boolean = task.operationName == "model_chat" &&
        task.status in setOf("failed", "unknown", "interrupted", "cancelled")
}
