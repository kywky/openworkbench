package dev.openworkbench.android

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.testTag
import dev.openworkbench.core.github.GithubRepository
import dev.openworkbench.core.runtime.RuntimeLanguage
import dev.openworkbench.core.runtime.RuntimeResult
import java.net.URI

/** Read-only snapshots: publish copied lists/new states, never mutate collections in place. */
data class AgentUiState(
    val messages: List<ChatLine> = emptyList(),
    val contextRepository: GithubRepository? = null,
    val pendingActions: List<PendingActionRecord> = emptyList(),
    val drafts: List<DraftBundle> = emptyList(),
    val tasks: List<TaskRecord> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
    val modelConfigured: Boolean = false,
    /** Approval/background work NEVER changes this automatically; only explicit app policy. */
    val sendAllowed: Boolean = true,
    val sendPolicyMessage: String? = null,
    /** Partial in-memory assistant text while the model is still streaming. */
    val streamingText: String? = null,
    val conversationId: String = "legacy-conversation",
    val conversationTitle: String = "新对话",
    val channels: List<ModelChannel> = emptyList(),
    val selection: ModelSelection? = null,
    val keyChannelIds: Set<String> = emptySet(),
    val conversations: List<ConversationRecord> = emptyList(),
    val running: Boolean = false,
)

enum class DraftDelivery(val label: String) { LOCAL("仅本地"), PUSH("推送分支"), PR("创建 PR") }

/** Every action is an intent. Host validates scope, exact payload, consent and real outcomes. */
data class AgentCallbacks(
    val onSend: (String) -> Unit,
    val onContextPicker: () -> Unit,
    val onClearContext: () -> Unit,
    val onOpenHttps: (String) -> Unit,
    val onOpenRepo: (Long) -> Unit,
    val onApprovePending: (PendingActionRecord) -> Unit,
    val onRejectPending: (PendingActionRecord) -> Unit,
    val onPublishDraft: (DraftBundle, DraftDelivery) -> Unit,
    val onCancelTask: (TaskRecord) -> Unit,
    val onOpenTasks: () -> Unit,
    val onOpenSettings: () -> Unit,
    val onSelectModel: (ModelSelection) -> Unit = {},
    val onNewConversation: () -> Unit = {},
    val onSwitchConversation: (String) -> Unit = {},
    val onRenameConversation: (String, String) -> Unit = { _, _ -> },
    val onDeleteConversation: (String) -> Unit = {},
    val onStopReply: () -> Unit = {},
)

data class TasksUiState(
    val tasks: List<TaskRecord> = emptyList(),
    val pendingActions: List<PendingActionRecord> = emptyList(),
    val drafts: List<DraftBundle> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
    val runtimeResults: List<RuntimeResult> = emptyList(),
)

data class TasksCallbacks(
    val onBack: () -> Unit,
    val onRefresh: () -> Unit,
    val onCancelTask: (TaskRecord) -> Unit,
    val onApprovePending: (PendingActionRecord) -> Unit,
    val onRejectPending: (PendingActionRecord) -> Unit,
    val onPublishDraft: (DraftBundle, DraftDelivery) -> Unit,
    val onOpenRepo: (Long) -> Unit,
    val onOpenHttps: (String) -> Unit,
    val onInspectTask: (TaskRecord) -> Unit = {},
    val onAbandonTask: (TaskRecord) -> Unit = {},
    val onInspectRuntime: () -> Unit = {},
    val onInstallPython: () -> Unit = {},
    val onRunLocal: (RuntimeLanguage, String, Map<String, String>, Long) -> Unit = { _, _, _, _ -> },
)

@Composable
fun AgentScreen(state: AgentUiState, callbacks: AgentCallbacks, modifier: Modifier = Modifier, showHeader: Boolean = true) {
    // Standalone UI tests/embedders can keep a header; the app Root now owns its single top bar.
    AssistantScreenContent(state, callbacks, modifier, showHeader)
}

@Composable
private fun AssistantScreenContent(state: AgentUiState, callbacks: AgentCallbacks, modifier: Modifier, showHeader: Boolean) {
    // Drafts and scroll positions belong to a conversation, not the current model or global UI.
    // Keep these only in memory; sending always captures the visible conversation's own draft.
    val composers = remember { mutableStateMapOf<String, String>() }
    val conversationId = state.conversationId
    val composer = composers[conversationId].orEmpty()
    val listStates = remember { mutableMapOf<String, LazyListState>() }
    val listState = remember(conversationId) { listStates.getOrPut(conversationId) { LazyListState() } }
    val observedContent = remember { mutableMapOf<String, List<Any?>>() }
    val inlineFailures = state.tasks.filter(AssistantFailurePresentation::inlineTask)
    val inlinePending = state.messages.mapNotNull { it.pendingId }.toSet()
    var showHistory by remember { mutableStateOf(false) }
    var showModelPicker by remember(conversationId) { mutableStateOf(false) }
    var showPrompts by remember(conversationId) { mutableStateOf(false) }
    val selectedChannel = state.channels.firstOrNull { it.id == state.selection?.channelId }
    val selectedModel = selectedChannel?.models?.firstOrNull { it.id == state.selection?.modelId }
    LaunchedEffect(conversationId, state.messages.size, state.streamingText?.length, state.loading, inlineFailures) {
        val content = listOf<Any?>(state.messages.size, state.streamingText?.length, state.loading, inlineFailures)
        val previous = observedContent.put(conversationId, content)
        // Simply returning to an unchanged conversation must not overwrite its remembered position.
        if (previous == content) return@LaunchedEffect
        val last = listState.layoutInfo.totalItemsCount - 1
        if (last >= 0) listState.animateScrollToItem(last)
    }
    BoxWithConstraints(modifier.fillMaxSize()) {
    // Leave conversation space on compact/landscape screens. Excess input scrolls inside the field.
    val composerHeightLimit = (maxHeight * 0.35f).coerceIn(64.dp, 240.dp)
    val composerPanelHeightLimit = (maxHeight - (if (showHeader) 56.dp else 0.dp) -
        (if (state.contextRepository != null) 56.dp else 0.dp) - 16.dp).coerceAtLeast(0.dp)
    Column(Modifier.fillMaxSize()) {
        if (showHeader) Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { showHistory = true }) { Icon(Icons.Outlined.History, "对话历史") }
            Text(state.conversationTitle.ifBlank { "新对话" }, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            UiSecondaryButton(onClick = callbacks.onNewConversation, contentPadding = PaddingValues(horizontal = 8.dp)) {
                Icon(Icons.Outlined.Add, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("新对话")
            }
        }
        // Context stays optional and small: one chip, not a card that pushes the conversation down.
        state.contextRepository?.let { repo ->
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                AssistChip(
                    onClick = callbacks.onContextPicker,
                    modifier = Modifier.weight(1f),
                    leadingIcon = { Icon(if (repo.isPrivate) Icons.Outlined.Lock else Icons.Outlined.FolderOpen, null, Modifier.size(16.dp)) },
                    label = { Text(repo.fullName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                )
                IconButton({ callbacks.onClearContext() }) { Icon(Icons.Outlined.Close, "清除仓库上下文", Modifier.size(18.dp)) }
            }
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            if (state.loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            state.error?.takeIf(String::isNotBlank)?.let { error -> item { AgentNotice("读取失败", error, warning = true) } }
            if (state.messages.isEmpty() && !state.loading) item {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PaperEmblem()
                    Text("从一个问题开始", style = MaterialTheme.typography.headlineSmall)
                    Text("直接输入想法，或点输入区的「灵感」选择开场。",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }
            }
            items(state.messages.distinctBy { it.id }, key = { "message:${it.id}" }) { message ->
                ChatMessageCard(message, callbacks.onOpenHttps, callbacks.onOpenRepo)
                inlineFailures.firstOrNull { it.id == message.id }?.let { task -> CompactFailureCard(task) }
                message.pendingId?.let { id -> state.pendingActions.firstOrNull { it.id == id }?.let { record ->
                    PendingActionCard(record, callbacks.onApprovePending, callbacks.onRejectPending)
                } }
            }
            items(state.pendingActions.filterNot { it.id in inlinePending }.distinctBy { it.id }, key = { "pending:${it.id}" }) { record ->
                PendingActionCard(record, callbacks.onApprovePending, callbacks.onRejectPending)
            }
            state.streamingText?.let { partial -> item(key = "streaming") { StreamingAssistantCard(partial) } }
        }
        Surface(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).heightIn(max = composerPanelHeightLimit), shape = UiDesign.composerShape,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (!state.modelConfigured) Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("未配置模型", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                        UiSecondaryButton(callbacks.onOpenSettings) { Text("去设置") }
                    }
                    state.sendPolicyMessage?.takeIf(String::isNotBlank)?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error) }
                    if (state.running) {
                        val awaitingConfirmation = state.pendingActions.any { it.status.lowercase() in setOf("pending", "awaiting_approval") }
                        Text(if (awaitingConfirmation) "处理确认或停止本轮" else "本轮处理中 · 可停止后继续",
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AssistChip(
                            onClick = { showModelPicker = true },
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp).semantics {
                                contentDescription = selectedModel?.let { "选择模型：${it.name.ifBlank { it.id }}，渠道：${selectedChannel?.name.orEmpty()}" }
                                    ?: "选择模型"
                            },
                            leadingIcon = { Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary) },
                            trailingIcon = { Icon(Icons.Outlined.ExpandMore, null, Modifier.size(14.dp)) },
                            border = null,
                            colors = AssistChipDefaults.assistChipColors(containerColor = MaterialTheme.colorScheme.surface),
                            label = { Text(selectedModel?.let { "${it.name.ifBlank { it.id }} · ${selectedChannel?.name.orEmpty()}" }
                                ?: if (state.selection == null) "选择模型" else "原模型不可用，请重选",
                                maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium) },
                        )
                        val selection = state.selection
                        if (selection != null && selectedModel != null && selectedModel.reasoningMode != ReasoningMode.NONE) {
                            AgentReasoningControl(selection, selectedModel, callbacks.onSelectModel)
                        }
                    }
                    TextField(
                        composer, { composers[conversationId] = it },
                        Modifier.fillMaxWidth().heightIn(max = composerHeightLimit).testTag("assistant-composer"),
                        minLines = AssistantComposerPolicy.MIN_LINES, maxLines = AssistantComposerPolicy.MAX_LINES,
                        textStyle = MaterialTheme.typography.bodyMedium,
                        placeholder = { Text("描述想法，或问一个问题…", style = MaterialTheme.typography.bodyMedium) },
                        shape = UiDesign.shape,
                        colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                            disabledContainerColor = Color.Transparent, focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent, disabledIndicatorColor = Color.Transparent),
                    )
                    Text(if (state.running) "停止不撤回已发送内容或已发生的操作" else "消息将发送至所选渠道的模型服务",
                        Modifier.fillMaxWidth(), style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    UiSecondaryButton(onClick = { showPrompts = true }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                        Icon(Icons.Outlined.Lightbulb, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp))
                        Text("灵感", style = MaterialTheme.typography.labelMedium)
                    }
                    if (state.contextRepository == null) IconButton(callbacks.onContextPicker) {
                        Icon(Icons.Outlined.FolderOpen, "添加仓库", Modifier.size(20.dp))
                    }
                    IconButton(callbacks.onOpenTasks) { Icon(Icons.Outlined.TaskAlt, "任务与草稿", Modifier.size(20.dp)) }
                    Spacer(Modifier.weight(1f))
                    if (state.running) {
                        FilledTonalIconButton(onClick = callbacks.onStopReply, modifier = Modifier.size(48.dp), shape = UiDesign.buttonShape) { Icon(Icons.Outlined.Stop, "停止本轮回复") }
                    } else {
                        FilledIconButton(
                            onClick = {
                                val text = composers[conversationId].orEmpty()
                                if (text.isNotBlank() && state.sendAllowed && !state.running) {
                                    callbacks.onSend(text)
                                    if (state.modelConfigured) composers[conversationId] = ""
                                }
                            },
                            enabled = state.sendAllowed && !state.running && composer.isNotBlank(),
                            modifier = Modifier.size(48.dp), shape = UiDesign.buttonShape,
                        ) { Icon(Icons.Outlined.Send, "发送") }
                    }
                }

            }
        }
    }
    }
    if (showPrompts) {
        AssistantPromptSheet(
            onChoose = { prompt -> composers[conversationId] = AssistantComposerPolicy.addPrompt(composers[conversationId].orEmpty(), prompt) },
            onDismiss = { showPrompts = false },
        )
    }
    if (showModelPicker) {
        AssistantModelPicker(
            channels = state.channels,
            keyChannelIds = state.keyChannelIds,
            selection = state.selection,
            onSelect = callbacks.onSelectModel,
            onManage = callbacks.onOpenSettings,
            onDismiss = { showModelPicker = false },
        )
    }
    if (showHistory) {
        AssistantHistorySheet(
            conversations = state.conversations,
            currentId = conversationId,
            onSelect = callbacks.onSwitchConversation,
            onNew = callbacks.onNewConversation,
            onRename = callbacks.onRenameConversation,
            onDelete = callbacks.onDeleteConversation,
            onDismiss = { showHistory = false },
        )
    }
}

/** Only declared capabilities are exposed; raw supported values are preserved in the callback. */
@Composable
private fun AgentReasoningControl(selection: ModelSelection, model: ModelPreset, onSelect: (ModelSelection) -> Unit) {
    if (model.reasoningMode == ReasoningMode.NONE) return
    var expanded by remember(selection.channelId, selection.modelId, model.reasoningMode) { mutableStateOf(false) }
    val values = when (model.reasoningMode) {
        ReasoningMode.NONE -> emptyList()
        ReasoningMode.EFFORT -> model.efforts.filter(String::isNotEmpty).distinct()
        ReasoningMode.THINKING -> listOf("enabled", "disabled")
    }
    val current = selection.reasoning
    val label = when {
        current.isEmpty() -> "默认"
        current !in values -> "请重选"
        else -> agentReasoningLabel(current)
    }
    Box {
        AssistChip(onClick = { expanded = true },
            label = { Text("思考 · $label", maxLines = 1) },
            trailingIcon = { Icon(Icons.Outlined.ExpandMore, null, Modifier.size(16.dp)) })
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = { Text("默认（不覆盖平台设置）") }, onClick = {
                expanded = false
                onSelect(selection.copy(reasoning = ""))
            })
            values.forEach { value ->
                DropdownMenuItem(text = { Text("${agentReasoningLabel(value)}（$value）") }, onClick = {
                    expanded = false
                    onSelect(selection.copy(reasoning = value))
                })
            }
        }
    }
}

private fun agentReasoningLabel(value: String): String = when (value) {
    "none" -> "无"
    "minimal" -> "最少"
    "low" -> "低"
    "medium" -> "中"
    "high" -> "高"
    "xhigh" -> "极高"
    "enabled" -> "开"
    "disabled" -> "关"
    else -> value
}

private enum class TaskPageSection(val label: String) { TASKS("任务"), APPROVALS("审批"), DRAFTS("草稿"), LOCAL("本机") }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TasksScreen(state: TasksUiState, callbacks: TasksCallbacks, modifier: Modifier = Modifier) {
    var section by remember { mutableStateOf(TaskPageSection.TASKS) }
    val positions = remember { mutableMapOf<TaskPageSection, LazyListState>() }
    val listState = remember(section) { positions.getOrPut(section) { LazyListState() } }
    Column(modifier.fillMaxSize()) {
        Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), shape = UiDesign.shape,
            color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("工作记录", style = MaterialTheme.typography.titleMedium)
                    Text("${state.tasks.size} 个任务 · ${state.pendingActions.size} 项审批记录 · ${state.drafts.size} 份草稿",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(callbacks.onRefresh, enabled = !state.loading) { Icon(Icons.Outlined.Refresh, "刷新任务状态", Modifier.size(20.dp)) }
            }
        }
        ScrollableTabRow(selectedTabIndex = section.ordinal, edgePadding = 12.dp, containerColor = Color.Transparent, divider = {}) {
            TaskPageSection.entries.forEach { item -> Tab(section == item, { section = item }, text = { Text(item.label) }) }
        }
        LazyColumn(state = listState, modifier = Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(UiDesign.cardGap)) {
            if (state.loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            state.error?.let { error -> item { AgentNotice("状态读取失败", error, warning = true) } }
            when (section) {
                TaskPageSection.TASKS -> {
                    if (state.tasks.isEmpty() && !state.loading) item { AgentNotice("暂无已记录工作", "仅展示真实任务；普通聊天不需要先建任务。") }
                    items(TaskPresentationPolicy.displayOrder(state.tasks).distinctBy { it.id }, key = { "task:${it.id}" }) { task ->
                        Column {
                            TaskRecordCard(task, callbacks.onCancelTask, callbacks.onOpenHttps)
                            if (task.status in setOf("unknown", "accepted") && !task.remoteWriteInFlight) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                UiSecondaryButton({ callbacks.onInspectTask(task) }) { Text("只读核查") }
                                UiSecondaryButton({ callbacks.onAbandonTask(task) }) { Text("放弃跟踪（不撤销）") }
                            }
                        }
                    }
                }
                TaskPageSection.APPROVALS -> {
                    if (state.pendingActions.isEmpty()) item { AgentNotice("暂无工具审批", "权限和准确载荷仍需逐项核对，进入页面不会自动批准。") }
                    items(state.pendingActions.distinctBy { it.id }, key = { "pending:${it.id}" }) { PendingActionCard(it, callbacks.onApprovePending, callbacks.onRejectPending) }
                }
                TaskPageSection.DRAFTS -> {
                    if (state.drafts.isEmpty()) item { AgentNotice("暂无草稿", "这里展示实际本机草稿，交付前仍需完整差异与范围确认。") }
                    items(state.drafts.distinctBy { it.id }, key = { "draft:${it.id}" }) { DraftPreviewCard(it, callbacks.onPublishDraft, callbacks.onOpenRepo, callbacks.onOpenHttps) }
                }
                TaskPageSection.LOCAL -> item { RuntimeWorkbenchPanel(state, callbacks) }
            }
        }
    }
}

@Composable
private fun ContextCard(repository: GithubRepository?, callbacks: AgentCallbacks) {
    Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp), shape = UiDesign.shape, color = MaterialTheme.colorScheme.secondaryContainer) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.FolderOpen, null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(repository?.fullName ?: "普通聊天 · 无仓库上下文", style = MaterialTheme.typography.titleSmall)
                    Text(if (repository == null) "无需选择仓库即可聊天" else if (repository.isPrivate) "私有仓库：模型读取须单独授权" else "可选上下文，不代表工具执行许可",
                        style = MaterialTheme.typography.bodySmall)
                }
                UiSecondaryButton(callbacks.onContextPicker) { Text(if (repository == null) "选择" else "更换") }
                if (repository != null) IconButton(callbacks.onClearContext) { Icon(Icons.Outlined.Close, "清除仓库上下文，继续普通聊天") }
            }
            repository?.let { repo -> UiSecondaryButton({ callbacks.onOpenRepo(repo.id) }) { Text("查看仓库") } }
        }
    }
}

@Composable
private fun StreamingAssistantCard(partial: String) {
    Card(Modifier.fillMaxWidth(), shape = UiDesign.shape,
        colors = CardDefaults.cardColors(containerColor = Color.Transparent)) {
        Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text("助手", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                Text("正在生成…", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }
            if (partial.isBlank()) LinearProgressIndicator(Modifier.fillMaxWidth())
            else MarkdownContent(partial, {})
            Text("流式预览：尚未完成，不是最终回复。", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ChatMessageCard(message: ChatLine, onOpenHttps: (String) -> Unit, onOpenRepo: (Long) -> Unit) {
    val role = message.role.lowercase()
    val body = message.text
    when (role) {
        "user" -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                contentColor = MaterialTheme.colorScheme.onSurface,
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.widthIn(max = 300.dp),
            ) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (body.isNotEmpty()) SelectionContainer { Text(body, style = MaterialTheme.typography.bodyMedium) }
                    if (message.status !in setOf("complete", "completed")) Text(
                        when (message.status) { "queued" -> "已发送，等待回复"; "not_sent" -> "未发出"; "interrupted" -> "已中断"; else -> message.status },
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        "assistant" -> Surface(Modifier.fillMaxWidth(), shape = UiDesign.shape,
            color = Color.Transparent) {
            Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                    Text("工作台助手", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (body.isNotEmpty()) MarkdownContent(body, onOpenHttps)
                else Text("（没有文本回复）", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                message.repoId?.let { id -> UiSecondaryButton({ onOpenRepo(id) }) { Text("打开关联仓库") } }
            }
        }
        "tool" -> {
            var expanded by remember(message.id) { mutableStateOf(false) }
            Surface(shape = UiDesign.shape, color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
                    Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }, verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Build, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(6.dp))
                        Text(message.toolName?.let { "工具结果 · $it" } ?: "工具结果", Modifier.weight(1f),
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, if (expanded) "收起" else "展开工具结果", Modifier.size(16.dp))
                    }
                    if (expanded) {
                        val preview = boundedNativeText(body)
                        SelectionContainer { Text(preview.text, maxLines = 200, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)) }
                        if (preview.truncated) Text("局部预览", style = MaterialTheme.typography.labelSmall)
                        message.payload?.let { payload -> ExactPayloadPager(payload.toString()) }
                    }
                }
            }
        }
        else -> {
            val label = if (message.kind == "approval") "需要你确认" else "记录"
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
                if (body.isNotEmpty()) Text(body, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp))
            }
        }
    }
}

@Composable
private fun PendingActionCard(record: PendingActionRecord, onApprove: (PendingActionRecord) -> Unit, onReject: (PendingActionRecord) -> Unit) {
    var expanded by remember(record.id, record.payloadHash, record.status) { mutableStateOf(false) }
    var reviewed by remember(record.id, record.payloadHash, record.status) { mutableStateOf(false) }
    val isPending = record.status.lowercase() in setOf("pending", "awaiting_approval")
    val hashValid = record.payloadHash.matches(Regex("[a-fA-F0-9]{64}"))
    val canApprove = isPending && hashValid
    Card(shape = UiDesign.shape, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("单项工具审批 · ${record.status}", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                IconButton({ expanded = !expanded }) { Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, if (expanded) "收起精确审批信息" else "展开精确审批信息") }
            }
            Text(record.summary.ifBlank { "宿主未提供操作说明，请先核对参数与范围。" }, style = MaterialTheme.typography.bodyMedium)
            Text("${record.toolName} · ${record.kind} · ${record.resource}", style = MaterialTheme.typography.bodySmall)
            if (!hashValid) Text("审批载荷哈希缺失或格式异常，不能批准。", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            if (expanded) {
                Text("审批 ID：${record.id}", style = MaterialTheme.typography.labelSmall)
                Text("精确模型 / 私有上下文范围：${record.modelScope.ifBlank { "未包含模型上下文授权" }}", style = MaterialTheme.typography.bodySmall)
                SelectionContainer { Text("载荷 SHA-256：${record.payloadHash}", style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)) }
                Text("精确参数（原始 JSON，不会执行）", style = MaterialTheme.typography.labelLarge)
                ExactPayloadPager(record.arguments.toString())
                Text("仓库或模型文字不能授予权限。本次审批只绑定当前范围与载荷，不授权后续工具。", style = MaterialTheme.typography.bodySmall)
                Row(Modifier.clickable(enabled = canApprove) { reviewed = !reviewed }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(reviewed, { reviewed = it }, enabled = canApprove,
                        modifier = Modifier.semantics { contentDescription = "我已核对本项范围、参数与载荷哈希" })
                    Text("我已核对本项范围、参数与载荷哈希", style = MaterialTheme.typography.bodySmall)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                UiPrimaryButton({ onApprove(record) }, enabled = canApprove && expanded && reviewed,
                    modifier = Modifier.semantics { contentDescription = "批准 ${record.toolName}，仅当前精确载荷" }) { Text("批准这一项") }
                UiSecondaryButton({ onReject(record) }, enabled = isPending,
                    modifier = Modifier.semantics { contentDescription = "拒绝 ${record.toolName} 本次请求" }) { Text("拒绝") }
            }
        }
    }
}

/** Full raw JSON is available in bounded selectable pages, not silently clipped approval text. */
@Composable
private fun ExactPayloadPager(text: String) {
    val pages = remember(text) { exactTextPages(text) }
    var page by remember(text) { mutableIntStateOf(0) }
    Surface(shape = UiDesign.shape, color = MaterialTheme.colorScheme.surfaceContainerHighest) {
        Column(Modifier.fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SelectionContainer { Text(pages[page], style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)) }
            if (pages.size > 1) {
                Text("参数分段展示；当前仅一段，请逐段核对完整载荷。", style = MaterialTheme.typography.labelSmall)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    UiSecondaryButton({ page-- }, enabled = page > 0) { Text("上一段") }
                    Text("${page + 1} / ${pages.size}", style = MaterialTheme.typography.labelSmall)
                    UiSecondaryButton({ page++ }, enabled = page < pages.lastIndex) { Text("下一段") }
                }
            }
        }
    }
}

private fun exactTextPages(text: String): List<String> {
    if (text.isEmpty()) return listOf("")
    val pages = mutableListOf<String>()
    var start = 0
    while (start < text.length) {
        var end = minOf(start + 3000, text.length)
        var lines = 1
        for (index in start until end) {
            if (text[index] in "\n\r\u2028\u2029" && ++lines > 200) { end = index; break }
        }
        if (end < text.length && Character.isHighSurrogate(text[end - 1]) && Character.isLowSurrogate(text[end])) end--
        pages.add(text.substring(start, end))
        start = end
    }
    return pages
}

@Composable
private fun DraftPreviewCard(draft: DraftBundle, onPublish: (DraftBundle, DraftDelivery) -> Unit, onOpenRepo: (Long) -> Unit, onOpenHttps: (String) -> Unit) {
    var expanded by remember(draft.id) { mutableStateOf(false) }
    var choice by remember(draft.id) { mutableStateOf(DraftDelivery.LOCAL) }
    val unknown = draft.state.lowercase() == "unknown"
    val blocked = unknown || draft.state.lowercase() in setOf("publishing", "pushing", "awaiting_approval", "published", "completed", "pr")
    Card(shape = UiDesign.shape, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(draft.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                IconButton({ expanded = !expanded }) { Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, "展开或收起草稿差异") }
            }
            Text("${draft.repository} · 分支 ${draft.branch} · ${draft.state}", style = MaterialTheme.typography.bodySmall)
            Text("基线 ${draft.baseBranch} @ ${draft.baseSha.take(12)}${if (draft.createBranch) " · 请求创建新分支" else ""}", style = MaterialTheme.typography.labelSmall)
            Text("${draft.changes.size} 个实际文件变更 · 预览不代表测试通过或远端写入完成", style = MaterialTheme.typography.bodySmall)
            if (unknown) AgentNotice("结果未知", "远端写入可能已发生。请读取核对，不要自动重放或声称已回滚。", warning = true)
            draft.lastError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            if (expanded) {
                DraftChangesPager(draft)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DraftDelivery.entries.forEach { delivery -> FilterChip(choice == delivery, { choice = delivery }, label = { Text(delivery.label) }) }
                }
                Text(when (choice) { DraftDelivery.LOCAL -> "保持本地草稿，不请求写入 GitHub。"; DraftDelivery.PUSH -> "请求推送当前草稿到显示的分支；宿主仍需最终远端确认。"; DraftDelivery.PR -> "请求发布分支并创建 PR；宿主仍需验证范围与最终确认。" },
                    style = MaterialTheme.typography.bodySmall)
                UiPrimaryButton({ onPublish(draft, choice) }, enabled = !blocked) { Text(if (choice == DraftDelivery.LOCAL) "保留 / 整理本地草稿" else "请求交付 · 需宿主确认") }
            }
            draft.commitSha?.let { SelectionContainer { Text("已记录提交 SHA：$it", style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace)) } }
            draft.pullRequestUrl?.takeIf(::agentHttpsLink)?.let { url -> UiSecondaryButton({ onOpenHttps(url) }) { Text("打开已记录的 PR 链接") } }
            UiSecondaryButton({ onOpenRepo(draft.repoId) }) { Text("查看仓库") }
        }
    }
}

@Composable
private fun DraftChangesPager(draft: DraftBundle) {
    var fileIndex by remember(draft.id, draft.changes) { mutableIntStateOf(0) }
    if (draft.changes.isEmpty()) {
        Text("当前草稿没有已记录文件变更。", style = MaterialTheme.typography.bodySmall)
        return
    }
    if (draft.changes.size > 1) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        UiSecondaryButton({ fileIndex-- }, enabled = fileIndex > 0) { Text("上一文件") }
        Text("文件 ${fileIndex + 1} / ${draft.changes.size}", style = MaterialTheme.typography.labelSmall)
        UiSecondaryButton({ fileIndex++ }, enabled = fileIndex < draft.changes.lastIndex) { Text("下一文件") }
    }
    DraftChangePreview(draft.changes[fileIndex])
}

@Composable
private fun DraftChangePreview(change: DraftChange) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(change.path, style = MaterialTheme.typography.titleSmall)
        change.beforeSha?.let { Text("原始 SHA：${it.take(12)}", style = MaterialTheme.typography.labelSmall) }
        Text("前后版本对比（非测试或冲突检查结果）", style = MaterialTheme.typography.labelSmall)
        VersionPreview("之前", change.before, deleted = true, missing = "原内容未提供；可能是新增文件，不能假定远端不存在。")
        VersionPreview("之后", change.after, deleted = false, missing = "删除请求：目标版本不包含此文件。")
    }
}

@Composable
private fun VersionPreview(label: String, content: String?, deleted: Boolean, missing: String) {
    Surface(shape = UiDesign.shape, color = if (deleted) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer) {
        Column(Modifier.fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, style = MaterialTheme.typography.labelLarge)
            if (content == null) Text(missing, style = MaterialTheme.typography.bodySmall)
            else {
                val preview = boundedNativeText(content, maxCharacters = 12_000, maxLines = 300)
                SelectionContainer { Text(preview.text.ifEmpty { "（内容为空）" }, maxLines = 300, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)) }
                if (preview.truncated) Text("当前为局部版本预览；最终确认必须使用完整变更载荷。", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
private fun TaskRecordCard(task: TaskRecord, onCancel: (TaskRecord) -> Unit, onOpenHttps: (String) -> Unit) {
    val status = task.status.lowercase()
    val unknown = status == "unknown" || (task.remoteWriteInFlight && status in setOf("failed", "error", "cancelled", "canceled"))
    Card(shape = UiDesign.shape, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(task.title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Text(task.status, style = MaterialTheme.typography.labelSmall, color = if (unknown) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (task.resource.isNotBlank()) Text(task.resource, style = MaterialTheme.typography.bodySmall)
            if (task.stage.isNotBlank()) Text("阶段：${task.stage}", style = MaterialTheme.typography.bodySmall)
            if (task.detail.isNotBlank()) Text(task.detail, style = MaterialTheme.typography.bodySmall)
            if (unknown) AgentNotice("结果未知 · 禁止自动重放", "操作可能已经生效。核对远端真实状态后再由宿主决定下一步；这里不声称已回滚。", warning = true)
            if (task.remoteWriteInFlight) Text("已记录远端写入进行中：取消不能保证撤销已经发生的副作用。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            Text(if (task.testsRan) "已记录测试执行；此标记本身不等于测试通过。" else "未记录测试执行，没有测试通过结论。", style = MaterialTheme.typography.labelSmall)
            task.exitCode?.let { Text("已记录退出码：$it", style = MaterialTheme.typography.labelSmall) }
            Row {
                if (TaskPresentationPolicy.canRequestCancel(task)) UiSecondaryButton({ onCancel(task) }) { Icon(Icons.Outlined.Stop, null, Modifier.size(18.dp)); Text(" 请求取消") }
                task.resultUrl?.takeIf(::agentHttpsLink)?.let { url -> UiSecondaryButton({ onOpenHttps(url) }) { Text("查看已记录结果") } }
            }
        }
    }
}

@Composable
private fun AgentNotice(title: String, text: String, warning: Boolean = false) {
    Surface(shape = UiDesign.shape, color = if (warning) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(text, style = MaterialTheme.typography.bodySmall)
        }
    }
}

private fun agentHttpsLink(value: String): Boolean = try {
    val uri = URI(value)
    value.length <= 4096 && value.none(Character::isISOControl) && uri.scheme.equals("https", true) &&
        !uri.host.isNullOrBlank() && uri.userInfo == null
} catch (_: Exception) { false }
