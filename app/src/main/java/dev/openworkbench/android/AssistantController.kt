package dev.openworkbench.android

import java.util.UUID

fun WorkbenchController.currentModelSelection(): ModelSelection? = state.value.stored.conversations
    .firstOrNull { it.id == state.value.stored.activeConversationId }?.selection

fun WorkbenchController.keyChannelIds(): Set<String> = credentials.channelCredentials.filterValues { it.apiKey.isNotBlank() }.keys

private fun WorkbenchController.assistantChange(block: suspend () -> Unit) {
    launch("assistant-settings", replace = false) {
        update { it.copy(settingsSaving = true, settingsStatus = null) }
        try { block() } finally { update { it.copy(settingsSaving = false) } }
    }
}

fun WorkbenchController.saveModelChannel(input: ModelChannel, newKey: String?): Unit = assistantChange {
    val channel = AssistantStatePolicy.validateChannel(input)
    val old = state.value.stored.channels.firstOrNull { it.id == channel.id }
    val existing = credentials.channelCredentials[channel.id]
    val key = newKey?.trim()?.takeIf(String::isNotBlank)
    if (key != null) require(key.length <= 8192 && key.all { it.code in 33..126 }) { "模型密钥格式无效。" }
    if (old == null) require(state.value.stored.channels.size < 32) { "最多配置 32 个渠道。" }
    if (old != null && key == null && !existing?.apiKey.isNullOrBlank() && existing?.profileId.isNullOrBlank()) {
        throw UserFacingException("旧版密钥尚未核对地址，请重新填写此渠道的 Key。")
    }
    if (old != null && existing != null && ModelConnectionPolicy.needsKeyReuseConfirmation(old.baseUrl, channel.baseUrl, existing.apiKey, key)) {
        val sourceRevision = existing.profileId
        val sourceUrl = old.baseUrl
        requestConfirmation("将本渠道密钥用于新地址？", "原地址：$sourceUrl\n新地址：${channel.baseUrl}\n只复用此渠道密钥，不借用其他渠道。仅在信任新服务且密钥适用时确认。") {
            val current = credentials.channelCredentials[channel.id]
            val currentUrl = state.value.stored.channels.firstOrNull { it.id == channel.id }?.baseUrl
            if (current?.profileId == sourceRevision && currentUrl == sourceUrl) saveModelChannel(channel, existing.apiKey)
            else notify("确认期间渠道已变化，请重新编辑；没有复用旧密钥。")
        }
        return@assistantChange
    }
    val changed = AssistantStatePolicy.connectionChanged(old, channel, key != null)
    if (changed && currentModelSelection()?.channelId == channel.id) invalidateSecurity()
    commitAssistant { saved, keys ->
        val prior = keys.channelCredentials[channel.id]
        val secret = if (!changed) prior ?: ChannelCredential() else ChannelCredential(
            key ?: prior?.apiKey.orEmpty(), if (key != null || !prior?.apiKey.isNullOrBlank()) UUID.randomUUID().toString() else "")
        val channels = saved.channels.filterNot { it.id == channel.id } + channel
        val firstChoice = channel.models.firstOrNull()?.let { ModelSelection(channel.id, it.id) }
        val firstConfiguration = saved.channels.isEmpty()
        val next = saved.copy(channels = channels,
            defaultModelSelection = if (firstConfiguration && saved.defaultModelSelection == null) firstChoice else saved.defaultModelSelection,
            conversations = saved.conversations.map { record ->
                val selection = if (firstConfiguration && record.id == saved.activeConversationId && record.selection == null) firstChoice else record.selection
                val normalized = selection?.let { if (AssistantStatePolicy.resolve(saved.copy(channels = channels), it) != null)
                    AssistantStatePolicy.normalizeSelection(saved.copy(channels = channels), it) else it }
                record.copy(selection = normalized, generation = if (changed && record.selection?.channelId == channel.id) AssistantStatePolicy.nextGeneration(record.generation) else record.generation)
            })
        AssistantSnapshot(next, keys.copy(channelCredentials = keys.channelCredentials + (channel.id to secret)))
    }
    update { it.copy(settingsStatus = "渠道与模型已加密保存，没有自动调用模型。") }
}

fun WorkbenchController.deleteModelChannel(id: String) = assistantChange {
    if (currentModelSelection()?.channelId == id) invalidateSecurity()
    commitAssistant { saved, keys -> AssistantSnapshot(saved.copy(channels = saved.channels.filterNot { it.id == id },
        defaultModelSelection = saved.defaultModelSelection?.takeUnless { it.channelId == id },
        privateAuthorizations = if (currentModelSelection()?.channelId == id) emptyList() else saved.privateAuthorizations),
        keys.copy(channelCredentials = keys.channelCredentials - id)) }
    update { it.copy(settingsStatus = "渠道与本机密钥已删除，对话和独立操作记录保留。") }
}

fun WorkbenchController.clearChannelKey(id: String) = assistantChange {
    if (currentModelSelection()?.channelId == id) invalidateSecurity()
    commitAssistant { saved, keys -> AssistantSnapshot(saved, keys.copy(channelCredentials = keys.channelCredentials +
        (id to ChannelCredential("", UUID.randomUUID().toString())))) }
    update { it.copy(settingsStatus = "已清除此渠道的本机密钥，不会替你撤销服务商密钥。") }
}

fun WorkbenchController.setDefaultModel(selection: ModelSelection) = assistantChange {
    commitAssistant { saved, keys -> AssistantSnapshot(saved.copy(defaultModelSelection = AssistantStatePolicy.normalizeSelection(saved, selection)), keys) }
    update { it.copy(settingsStatus = "已设置新对话默认模型，已有对话的模型没有变化。") }
}

fun WorkbenchController.selectConversationModel(selection: ModelSelection) = assistantChange {
    val current = currentModelSelection()
    val normalized = AssistantStatePolicy.normalizeSelection(state.value.stored, selection)
    if (current == normalized) return@assistantChange
    invalidateSecurity(clearGrants = current?.channelId != normalized.channelId || current.modelId != normalized.modelId)
    commitAssistant { saved, keys -> AssistantSnapshot(saved.copy(conversations = saved.conversations.map {
        if (it.id == saved.activeConversationId) it.copy(selection = normalized, generation = AssistantStatePolicy.nextGeneration(it.generation)) else it
    }), keys) }
    notify(if (selection.reasoning != normalized.reasoning) "该等级不适用于此模型，已回到平台默认。" else
        "已切换当前对话的下一次请求；记录保留，不自动转发其他模型的旧历史。")
}

fun WorkbenchController.newConversation() = assistantChange {
    require(state.value.stored.conversations.size < 100) { "本机已保留 100 段对话，请先明确删除不需要的记录。" }
    invalidateSecurity(clearGrants = false)
    commitAssistant { saved, keys ->
        val id = UUID.randomUUID().toString()
        val choice = saved.defaultModelSelection?.takeIf { AssistantStatePolicy.resolve(saved, it) != null }?.let { AssistantStatePolicy.normalizeSelection(saved, it) }
        val record = ConversationRecord(id, selection = choice)
        val next = saved.copy(conversations = saved.conversations.map {
            if (it.id == saved.activeConversationId) it.copy(generation = AssistantStatePolicy.nextGeneration(it.generation)) else it
        } + record, activeConversationId = id, selectedRepoId = null)
        AssistantSnapshot(next, keys)
    }
    navigate(AppPage.ASSISTANT)
}

fun WorkbenchController.switchConversation(id: String) = assistantChange {
    if (id == state.value.stored.activeConversationId) return@assistantChange
    require(state.value.stored.conversations.any { it.id == id }) { "找不到该对话。" }
    invalidateSecurity(clearGrants = false)
    commitAssistant { saved, keys -> AssistantSnapshot(AssistantStatePolicy.switchTo(saved, id), keys) }
    navigate(AppPage.ASSISTANT)
}

fun WorkbenchController.renameConversation(id: String, title: String) = assistantChange {
    val cleaned = redactKnownCredentials(title).trim()
    require(cleaned.isNotBlank() && cleaned.length <= 100 && cleaned.none(Char::isISOControl)) { "对话名称无效。" }
    changeStored { it.copy(conversations = it.conversations.map { record -> if (record.id == id) record.copy(title = cleaned) else record }) }
}

fun WorkbenchController.deleteConversation(id: String) = assistantChange {
    if (id == state.value.stored.activeConversationId) invalidateSecurity(clearGrants = false)
    commitAssistant { saved, keys ->
        val remaining = saved.conversations.filterNot { it.id == id }.ifEmpty { listOf(ConversationRecord(UUID.randomUUID().toString(), selection = saved.defaultModelSelection)) }
        val active = remaining.firstOrNull { it.id == saved.activeConversationId } ?: remaining.first()
        AssistantSnapshot(saved.copy(conversations = remaining, activeConversationId = active.id, selectedRepoId = active.selectedRepoId,
            messages = saved.messages.filterNot { it.conversationId == id },
            pendingActions = saved.pendingActions.map { if (it.conversationId == id && it.status == "pending") it.copy(status = "invalidated") else it }), keys)
    }
    notify("已删除本段对话记录；独立任务、草稿和远端操作不会因此撤回。")
}

fun WorkbenchController.stopCurrentReply() {
    val active = state.value.stored.activeConversationId
    val tasks = state.value.stored.tasks.filter { it.conversationId == active && it.operationName == "model_chat" && it.status in setOf("queued", "running", "awaiting_approval") }
    tasks.forEach { agent.cancel(it.id); jobs[it.id]?.cancel() }
    notify("已请求停止本轮；已发出的数据、服务计费或远端写入不能撤回。")
}
