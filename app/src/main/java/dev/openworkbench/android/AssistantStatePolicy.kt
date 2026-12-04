package dev.openworkbench.android

import dev.openworkbench.core.agent.ModelReasoning
import java.net.URI

/** Pure reducers; no network, Android context, vault or implicit credential copying. */
object AssistantStatePolicy {
    private val effortValues = setOf("none", "minimal", "low", "medium", "high", "xhigh")

    fun validateChannel(channel: ModelChannel): ModelChannel {
        require(channel.id.isNotBlank() && channel.id.length <= 128 && channel.id.none(Char::isISOControl)) { "渠道标识无效。" }
        val name = channel.name.trim()
        require(name.isNotBlank() && name.length <= 100 && name.none(Char::isISOControl)) { "渠道名称无效。" }
        val base = channel.baseUrl.trim()
        require(base.length <= 2048 && base.none(Char::isISOControl)) { "模型地址无效。" }
        val uri = runCatching { URI(base) }.getOrNull() ?: throw IllegalArgumentException("模型地址无效。")
        require(uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() && uri.userInfo == null && uri.rawQuery == null && uri.rawFragment == null && (uri.port == -1 || uri.port in 1..65535)) { "需要不含凭据或查询参数的有效 HTTPS 地址。" }
        require(channel.models.size <= 64) { "单渠道最多配置 64 个模型。" }
        val models = channel.models.map { model ->
            val id = model.id.trim()
            require(id.isNotBlank() && id.length <= 256 && id.none { it.isWhitespace() || it.isISOControl() }) { "模型 ID 无效。" }
            require(model.name.length <= 100 && model.name.none(Char::isISOControl)) { "模型显示名无效。" }
            require(model.efforts.size <= 6 && model.efforts.distinct().size == model.efforts.size && model.efforts.all { it in effortValues }) { "思考等级配置无效。" }
            require(model.reasoningMode != ReasoningMode.EFFORT || model.efforts.isNotEmpty()) { "请选择平台实际支持的思考等级。" }
            require(channel.apiProtocol != ModelApiProtocol.RESPONSES || model.reasoningMode != ReasoningMode.THINKING) {
                "Responses 使用 Effort 或平台默认，不支持 Chat Completions 的 thinking 开关。"
            }
            model.copy(id = id, name = model.name.trim())
        }
        require(models.map { it.id }.distinct().size == models.size) { "同渠道模型 ID 不能重复。" }
        return channel.copy(name = name, baseUrl = base, models = models)
    }

    fun connectionChanged(old: ModelChannel?, channel: ModelChannel, hasNewKey: Boolean): Boolean =
        old == null || old.baseUrl != channel.baseUrl || old.models != channel.models || old.apiProtocol != channel.apiProtocol || hasNewKey

    fun resolve(state: StoredState, selection: ModelSelection?): Pair<ModelChannel, ModelPreset>? {
        val choice = selection ?: return null
        val channel = state.channels.singleOrNull { it.id == choice.channelId } ?: return null
        val model = channel.models.singleOrNull { it.id == choice.modelId } ?: return null
        return channel to model
    }

    fun reasoning(model: ModelPreset, value: String): ModelReasoning? {
        if (value.isEmpty()) return null
        return when (model.reasoningMode) {
            ReasoningMode.NONE -> throw IllegalArgumentException("当前模型未配置思考能力。")
            ReasoningMode.EFFORT -> {
                require(value in model.efforts && value in effortValues) { "当前模型不支持该思考等级。" }
                ModelReasoning.Effort(value)
            }
            ReasoningMode.THINKING -> {
                require(value == "enabled" || value == "disabled") { "思考开关配置无效。" }
                ModelReasoning.Thinking(value == "enabled")
            }
        }
    }

    fun normalizeSelection(state: StoredState, selection: ModelSelection): ModelSelection {
        val model = resolve(state, selection)?.second ?: throw IllegalArgumentException("模型已移除，请重新选择。")
        return if (runCatching { reasoning(model, selection.reasoning) }.isSuccess) selection else selection.copy(reasoning = "")
    }

    fun project(state: StoredState, credentials: Credentials): AssistantSnapshot {
        val choice = state.conversations.firstOrNull { it.id == state.activeConversationId }?.selection
        val resolved = resolve(state, choice)
        val secret = resolved?.first?.id?.let { credentials.channelCredentials[it] }
        val prefs = if (resolved == null) state.preferences.copy(model = "") else state.preferences.copy(
            modelBaseUrl = resolved.first.baseUrl, model = resolved.second.id, toolsEnabled = resolved.second.toolsEnabled,
        )
        return AssistantSnapshot(state.copy(preferences = prefs), credentials.copy(
            modelApiKey = secret?.apiKey.orEmpty(), modelProfileId = secret?.profileId.orEmpty(),
        ))
    }

    fun migrate(saved: StoredState, credentials: Credentials): AssistantSnapshot {
        require(saved.schemaVersion in 1..2) { "不支持此数据版本，旧数据未被覆盖。" }
        var state = saved
        var secrets = credentials
        if (saved.schemaVersion == 1) {
            require(saved.channels.isEmpty() && saved.conversations.isEmpty()) { "旧版目录结构冲突，数据未被覆盖。" }
            val legacySecret = ChannelCredential(credentials.modelApiKey, credentials.modelProfileId)
            require(credentials.channelCredentials["legacy-channel"] == null || credentials.channelCredentials["legacy-channel"] == legacySecret) { "旧版凭据归属冲突，数据未被覆盖。" }
            val models = saved.preferences.model.takeIf(String::isNotBlank)?.let {
                listOf(ModelPreset(it, toolsEnabled = saved.preferences.toolsEnabled))
            }.orEmpty()
            val channel = validateChannel(ModelChannel("legacy-channel", "原有模型渠道", saved.preferences.modelBaseUrl, models))
            val choice = channel.models.firstOrNull()?.let { ModelSelection(channel.id, it.id) }
            val conversation = ConversationRecord("legacy-conversation", if (saved.messages.isEmpty()) "新对话" else "历史对话",
                selectedRepoId = saved.selectedRepoId, selection = choice)
            state = saved.copy(schemaVersion = 2, channels = listOf(channel), conversations = listOf(conversation),
                activeConversationId = conversation.id, defaultModelSelection = choice, privateAuthorizations = emptyList(),
                // Preserve IDs, order, content and old scope. Unknown legacy provenance is NOT resent.
                messages = saved.messages.map { it.copy(conversationId = conversation.id, historyEligible = false) },
                tasks = saved.tasks.map { it.copy(conversationId = it.conversationId ?: conversation.id) },
                pendingActions = saved.pendingActions.map { it.copy(conversationId = it.conversationId ?: conversation.id) })
            secrets = credentials.copy(channelCredentials = credentials.channelCredentials +
                (channel.id to ChannelCredential(credentials.modelApiKey, credentials.modelProfileId)))
        }
        if (state.conversations.isEmpty()) {
            require(state.messages.isEmpty()) { "对话索引缺失，旧记录未被覆盖。" }
            val first = ConversationRecord("legacy-conversation", selection = state.defaultModelSelection)
            state = state.copy(conversations = listOf(first), activeConversationId = first.id)
        }
        require(state.channels.size <= 32 && state.channels.map { it.id }.distinct().size == state.channels.size) { "渠道目录无效。" }
        require(state.channels.all { validateChannel(it) == it }) { "渠道目录不是规范格式，数据未被覆盖。" }
        require(state.conversations.size <= 100 && state.conversations.map { it.id }.distinct().size == state.conversations.size) { "对话目录无效。" }
        require(state.conversations.any { it.id == state.activeConversationId }) { "当前对话索引无效。" }
        require(state.conversations.all { it.id.isNotBlank() && it.id.length <= 128 && it.generation >= 0 }) { "对话标识无效。" }
        val ids = state.conversations.map { it.id }.toSet()
        require(state.messages.all { it.conversationId in ids } && state.messages.map { it.id }.distinct().size == state.messages.size) { "消息归属无效，旧记录未被覆盖。" }
        return project(state, secrets)
    }

    fun conversations(state: StoredState): List<ConversationRecord> = state.conversations.map { record ->
        record.copy(messages = state.messages.filter { it.conversationId == record.id })
    }

    fun append(state: StoredState, conversationId: String, line: ChatLine): StoredState {
        require(state.conversations.any { it.id == conversationId }) { "对话已移除。" }
        require(line.conversationId.isEmpty() || line.conversationId == conversationId) { "消息不能写入另一段对话。" }
        require(state.messages.none { it.id == line.id }) { "消息标识已存在。" }
        val now = System.currentTimeMillis()
        val firstUser = line.role == "user" && state.messages.none { it.conversationId == conversationId && it.role == "user" }
        val cleanedTitle = line.text.replace('\n', ' ').replace('\r', ' ').trim()
        val titleEnd = cleanedTitle.offsetByCodePoints(0, minOf(32, cleanedTitle.codePointCount(0, cleanedTitle.length)))
        val title = cleanedTitle.substring(0, titleEnd).ifBlank { "新对话" }
        return state.copy(messages = state.messages + line.copy(conversationId = conversationId), conversations = state.conversations.map {
            if (it.id != conversationId) it else it.copy(updatedAt = now, title = if (it.title == "新对话" && firstUser) title else it.title)
        })
    }

    fun switchTo(state: StoredState, id: String): StoredState {
        require(state.conversations.any { it.id == id }) { "找不到这段对话。" }
        if (state.activeConversationId == id) return state
        val target = state.conversations.first { it.id == id }
        return state.copy(activeConversationId = id, selectedRepoId = target.selectedRepoId,
            conversations = state.conversations.map { if (it.id == id || it.id == state.activeConversationId) it.copy(generation = nextGeneration(it.generation)) else it })
    }

    fun nextGeneration(value: Long): Long {
        require(value >= 0 && value < Long.MAX_VALUE) { "对话状态无效，旧记录未被覆盖。" }
        return value + 1
    }

    fun isCurrent(state: StoredState, id: String, generation: Long): Boolean =
        generation >= 0 && state.activeConversationId == id && state.conversations.any { it.id == id && it.generation == generation }
}
