package dev.openworkbench.android

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.net.URI
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private val assistantEffortValues = listOf("none", "minimal", "low", "medium", "high", "xhigh")

/** Presentation only: existing credentials are represented by channel IDs, never their values. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModelsSettingsPanel(
    channels: List<ModelChannel>,
    keyChannelIds: Set<String>,
    defaultSelection: ModelSelection?,
    saving: Boolean,
    onSaveChannel: (ModelChannel, String?) -> Unit,
    onDeleteChannel: (String) -> Unit,
    onSetDefault: (ModelSelection) -> Unit,
    onClearChannelKey: (String) -> Unit,
    modifier: Modifier = Modifier,
    onFetchModels: suspend (ModelCatalogRequest) -> ModelCatalogUiResult = { ModelCatalogUiResult(error = "当前宿主未提供模型列表读取，可继续手填。") },
) {
    var editing by remember { mutableStateOf<ModelChannel?>(null) }
    var editorVisible by remember { mutableStateOf(false) }
    var defaultPicker by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<ModelChannel?>(null) }
    var clearing by remember { mutableStateOf<ModelChannel?>(null) }
    val defaultChannel = channels.firstOrNull { it.id == defaultSelection?.channelId }
    val defaultModel = defaultChannel?.models?.firstOrNull { it.id == defaultSelection?.modelId }

    LazyColumn(
        modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text("服务渠道", style = MaterialTheme.typography.titleMedium)
            PanelHint("连接与模型分开管理 · 仅点拉取列表时联网，选择和保存不发聊天请求。")
        }
        if (saving) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        item {
            Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text("新对话默认模型", style = MaterialTheme.typography.labelMedium)
                            Text(defaultModel?.let { "${it.name.ifBlank { it.id }} · ${defaultChannel?.name.orEmpty()}" }
                                ?: if (defaultSelection == null) "尚未选择" else "原模型不可用，请重新选择",
                                style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        TextButton(onClick = { defaultPicker = true }, enabled = !saving && channels.any { it.models.isNotEmpty() }) { Text("选择默认模型") }
                    }
                    PanelHint("只用于新对话，不修改已有会话的模型或思考选择。")
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("已配置渠道", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = { editing = null; editorVisible = true }, enabled = !saving) { Text("新增渠道") }
            }
        }
        if (channels.isEmpty()) item { PanelHint("先添加一个渠道，再手填平台提供的模型 ID。密钥可以稍后配置。") }
        items(channels, key = { it.id }) { channel ->
            var showActions by remember(channel.id) { mutableStateOf(false) }
            Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest,
                border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant)) {
                Column(Modifier.padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(channel.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            PanelHint("${channel.apiProtocol.label} · ${channel.models.size} 个模型 · ${if (channel.id in keyChannelIds) "已配置密钥" else "未配置密钥"}")
                        }
                        TextButton(onClick = { editing = channel; editorVisible = true }, enabled = !saving) { Text("编辑") }
                        Box {
                            IconButton(onClick = { showActions = true }, enabled = !saving) { Icon(Icons.Outlined.MoreVert, "渠道操作 ${channel.name}", Modifier.size(20.dp)) }
                            DropdownMenu(showActions, { showActions = false }) {
                                DropdownMenuItem(text = { Text("删除") }, onClick = { showActions = false; deleting = channel })
                                if (channel.id in keyChannelIds) DropdownMenuItem(text = { Text("清除密钥") }, onClick = { showActions = false; clearing = channel })
                            }
                        }
                    }
                    // Endpoints and stored secret values never appear in this overview.
                    if (channel.models.isNotEmpty()) Text(channel.models.take(3).joinToString(" · ") { it.name.ifBlank { it.id } },
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    else PanelHint("尚未添加模型，编辑后可拉取目录或手填。")
                    if (channel.models.size > 3) PanelHint("另有 ${channel.models.size - 3} 个模型，编辑时查看")
                }
            }
        }
        item { PanelHint("历史保存在本机；发送时，参与请求的消息会交给所选渠道。不要把密钥放进聊天或截图。") }
    }

    if (editorVisible) {
        ChannelEditorSheet(
            channel = editing,
            hasKey = editing?.id?.let { it in keyChannelIds } ?: false,
            saving = saving,
            onFetchModels = onFetchModels,
            onDismiss = { editorVisible = false; editing = null },
            onSave = { channel, key ->
                onSaveChannel(channel, key)
                editorVisible = false
                editing = null
            },
        )
    }
    if (defaultPicker) {
        AssistantModelPicker(channels, keyChannelIds, defaultSelection,
            onSelect = { if (!saving) onSetDefault(it) },
            onManage = { defaultPicker = false },
            onDismiss = { defaultPicker = false }, selectingDefault = true)
    }
    deleting?.let { channel ->
        PanelConfirmation("删除渠道？", "删除“${channel.name}”的本机渠道配置。已有对话不会删除；已发送的数据不会撤回。使用它的会话需要重新选择模型。", "删除",
            enabled = !saving, onDismiss = { deleting = null }, onConfirm = { deleting = null; onDeleteChannel(channel.id) })
    }
    clearing?.let { channel ->
        PanelConfirmation("清除渠道密钥？", "仅清除“${channel.name}”在本机保存的密钥，不删除对话或模型，也不撤回已发送的数据。不会在服务商处撤销密钥。", "清除密钥",
            enabled = !saving, onDismiss = { clearing = null }, onConfirm = { clearing = null; onClearChannelKey(channel.id) })
    }
}

private data class PanelModelDraft(val rowId: String = UUID.randomUUID().toString(), val model: ModelPreset)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ChannelEditorSheet(
    channel: ModelChannel?,
    hasKey: Boolean,
    saving: Boolean,
    onSave: (ModelChannel, String?) -> Unit,
    onDismiss: () -> Unit,
    onFetchModels: suspend (ModelCatalogRequest) -> ModelCatalogUiResult,
) {
    val channelId = remember(channel?.id) { channel?.id ?: UUID.randomUUID().toString() }
    var name by remember(channelId) { mutableStateOf(channel?.name.orEmpty()) }
    var baseUrl by remember(channelId) { mutableStateOf(channel?.baseUrl.orEmpty()) }
    var apiProtocol by remember(channelId) { mutableStateOf(channel?.apiProtocol ?: ModelApiProtocol.CHAT_COMPLETIONS) }
    // Never use rememberSaveable for secrets, and never initialize from another channel's key.
    var newKey by remember(channelId) { mutableStateOf("") }
    var models by remember(channelId) {
        mutableStateOf(channel?.models?.map { PanelModelDraft(model = it) }.orEmpty())
    }
    var expanded by remember(channelId) { mutableStateOf<String?>(null) }
    var error by remember(channelId) { mutableStateOf<String?>(null) }
    var removeModel by remember(channelId) { mutableStateOf<PanelModelDraft?>(null) }
    var editorTab by remember(channelId) { mutableStateOf(if (channel == null) "connection" else "models") }
    val catalogGate = remember(channelId) { ModelCatalogRequestGate() }
    val catalogScope = rememberCoroutineScope()
    var catalogJob by remember(channelId) { mutableStateOf<Job?>(null) }
    var catalog by remember(channelId) { mutableStateOf<ModelCatalogUiResult?>(null) }
    var catalogLoading by remember(channelId) { mutableStateOf(false) }
    var catalogSelected by remember(channelId) { mutableStateOf<Set<String>>(emptySet()) }
    var catalogQuery by remember(channelId) { mutableStateOf("") }
    fun invalidateCatalog() {
        catalogGate.invalidate(); catalogJob?.cancel(); catalogJob = null
        catalog = null; catalogLoading = false; catalogSelected = emptySet(); catalogQuery = ""
    }
    DisposableEffect(channelId) { onDispose { catalogGate.invalidate(); catalogJob?.cancel() } }
    fun fetchCatalog() {
        if (catalogLoading || saving) return
        invalidateCatalog()
        val token = catalogGate.begin()
        val request = ModelCatalogRequest(channelId, baseUrl.trim(), newKey.trim().takeIf(String::isNotBlank))
        catalogLoading = true
        catalogJob = catalogScope.launch {
            try {
                val result = onFetchModels(request)
                if (catalogGate.accepts(token)) catalog = result.copy(ids = result.ids.distinct().toList())
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (catalogGate.accepts(token)) catalog = ModelCatalogUiResult(error = "列表读取失败，原有模型保留，可继续手填。") }
            finally { if (catalogGate.accepts(token)) catalogLoading = false }
        }
    }

    fun update(rowId: String, transform: (ModelPreset) -> ModelPreset) {
        models = models.map { if (it.rowId == rowId) it.copy(model = transform(it.model)) else it }
    }
    fun dismiss() { invalidateCatalog(); newKey = ""; onDismiss() }
    fun submit() {
        val normalized = models.map { it.model.copy(id = it.model.id.trim(), name = it.model.name.trim()) }
        val endpoint = runCatching { URI(baseUrl.trim()) }.getOrNull()
        error = when {
            name.isBlank() -> "请填写渠道名称。"
            endpoint == null || endpoint.scheme?.lowercase() != "https" || endpoint.host.isNullOrBlank() ||
                endpoint.rawUserInfo != null || endpoint.rawQuery != null || endpoint.rawFragment != null ->
                "请填写有效 HTTPS 地址，不包含 URL 凭据、查询参数或片段。"
            normalized.isEmpty() -> "请至少添加一个模型。"
            normalized.any { it.id.isBlank() || it.id.any(Char::isWhitespace) } -> "模型 ID 不能为空或含空白，请使用平台的准确 ID。"
            normalized.map { it.id }.distinct().size != normalized.size -> "同一渠道内不能重复添加模型 ID。"
            normalized.any { it.reasoningMode == ReasoningMode.EFFORT &&
                (it.efforts.isEmpty() || it.efforts.any { value -> value !in assistantEffortValues }) } ->
                "Effort 模型至少选择一个平台实际支持的等级。"
            apiProtocol == ModelApiProtocol.RESPONSES && normalized.any { it.reasoningMode == ReasoningMode.THINKING } ->
                "Responses 不使用 thinking 开关，请把该模型设为平台默认或 Effort 等级。"
            newKey.any { it == '\n' || it == '\r' } -> "密钥不能包含换行。"
            else -> null
        }
        if (error != null) {
            editorTab = if (name.isBlank() || endpoint == null || endpoint.scheme?.lowercase() != "https" ||
                endpoint.host.isNullOrBlank() || endpoint.rawUserInfo != null || endpoint.rawQuery != null || endpoint.rawFragment != null ||
                newKey.any { it == '\n' || it == '\r' }) "connection" else "models"
            return
        }
        val submittedKey = newKey.trim().takeIf { it.isNotEmpty() }
        newKey = ""
        onSave(ModelChannel(channelId, name.trim(), baseUrl.trim(), normalized, apiProtocol), submittedKey)
    }

    ModalBottomSheet(onDismissRequest = ::dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().imePadding()) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(if (channel == null) "新增渠道" else "编辑渠道", style = MaterialTheme.typography.titleMedium)
                        PanelHint("${apiProtocol.label} · ${models.size}/64 个模型")
                    }
                    IconButton(onClick = ::dismiss, enabled = !saving) { Icon(Icons.Outlined.Close, "关闭渠道编辑", Modifier.size(20.dp)) }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = editorTab == "connection", onClick = { editorTab = "connection" }, label = { Text("连接配置") })
                    FilterChip(selected = editorTab == "models", onClick = { editorTab = "models" }, label = { Text("模型与能力") })
                }
            }
            LazyColumn(
                Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 520.dp).testTag("channel-editor-list"),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
            if (editorTab == "connection") {
            item { PanelHint("连接信息仅属于本渠道。临时密钥不进入保存状态；改变地址后的复用由宿主确认。") }
            item { OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), enabled = !saving, singleLine = true, label = { Text("渠道名称") }) }
            item {
                Text("接口协议", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ModelApiProtocol.entries.forEach { protocol ->
                        FilterChip(selected = apiProtocol == protocol, enabled = !saving,
                            onClick = { invalidateCatalog(); apiProtocol = protocol }, label = { Text(protocol.label) })
                    }
                }
                PanelHint(if (apiProtocol == ModelApiProtocol.RESPONSES)
                    "使用 /responses，支持普通与流式文本及函数工具；请求 store=false，不回放内部思考状态，部分推理模型的工具续跑可能不兼容。"
                    else "使用 /chat/completions，支持普通 JSON 与流式 SSE。协议切换不会自动发送。")
            }
            item {
                OutlinedTextField(baseUrl, { invalidateCatalog(); baseUrl = it }, Modifier.fillMaxWidth(), enabled = !saving,
                    singleLine = true, label = { Text("HTTPS Base URL") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    supportingText = { Text("填写 API 基址，不要在地址中放密钥。") })
            }
            item {
                OutlinedTextField(newKey, { invalidateCatalog(); newKey = it }, Modifier.fillMaxWidth(), enabled = !saving,
                    singleLine = true, label = { Text(if (hasKey) "替换本渠道密钥（可留空）" else "本渠道密钥（可稍后填写）") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    supportingText = { Text(if (hasKey) "留空保留本渠道密钥；改变地址的复用规则由保存层校验。" else "留空保持未配置，不借用其他渠道密钥。") })
            }
            }
            if (editorTab == "models") {
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("模型与调用能力", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    TextButton(onClick = {
                        val draft = PanelModelDraft(model = ModelPreset(id = ""))
                        models = models + draft
                        expanded = draft.rowId
                    }, enabled = !saving && models.size < 64) { Text("添加模型") }
                }
                PanelHint("显示名只用于辨认，调用使用准确 ID。能力配置必须匹配平台实际支持。")
            }
            item {
                FilledTonalButton(onClick = ::fetchCatalog, enabled = !saving && !catalogLoading && baseUrl.isNotBlank() && (hasKey || newKey.isNotBlank()),
                    modifier = Modifier.fillMaxWidth()) { Text(if (catalogLoading) "正在拉取模型列表…" else "拉取模型列表") }
                PanelHint("仅点击拉取时请求此渠道的 /models，不自动使用其他渠道 Key。服务不提供列表时仍可手填。")
                if (catalogLoading) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    TextButton(onClick = { invalidateCatalog(); catalog = ModelCatalogUiResult(error = "已停止拉取，原有编辑保留，可继续手填。") }) { Text("停止拉取") }
                }
                catalog?.let { result -> ModelCatalogSelection(result, models.map { it.model }, catalogSelected, catalogQuery,
                    onQuery = { catalogQuery = it }, onSelected = { catalogSelected = it }, enabled = !saving && !catalogLoading,
                    onImport = {
                        if (!saving && !catalogLoading) {
                            try {
                                val merged = ModelCatalogPolicy.importModels(models.map { it.model }, catalogSelected, result.ids)
                                models = models + merged.drop(models.size).map { PanelModelDraft(model = it) }
                                catalogSelected = emptySet()
                            } catch (_: IllegalArgumentException) { error = "选择已变化或超过单渠道64模型上限，请重新核对。" }
                        }
                    }) }
            }
            items(models, key = { it.rowId }) { draft ->
                val model = draft.model
                OutlinedCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest)) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { expanded = if (expanded == draft.rowId) null else draft.rowId }, modifier = Modifier.fillMaxWidth()) {
                            Text(model.name.ifBlank { model.id.ifBlank { "未填写模型" } }, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(if (expanded == draft.rowId) "收起" else "编辑")
                        }
                        if (expanded != draft.rowId) PanelHint("${model.id.ifBlank { "待填写准确 ID" }} · 工具${if (model.toolsEnabled) "开启" else "关闭"} · ${when (model.reasoningMode) {
                            ReasoningMode.NONE -> "平台默认参数"; ReasoningMode.EFFORT -> "Effort 等级"; ReasoningMode.THINKING -> "思考开关"
                        }}")
                        if (expanded == draft.rowId) {
                            OutlinedTextField(model.id, { value -> update(draft.rowId) { it.copy(id = value) } }, Modifier.fillMaxWidth(), enabled = !saving,
                                singleLine = true, label = { Text("准确模型 ID") })
                            OutlinedTextField(model.name, { value -> update(draft.rowId) { it.copy(name = value) } }, Modifier.fillMaxWidth(), enabled = !saving,
                                singleLine = true, label = { Text("显示名（可选）") })
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("工具调用")
                                    PanelHint("只记录模型能力，不会自动调用工具。")
                                }
                                Switch(model.toolsEnabled, { value -> update(draft.rowId) { it.copy(toolsEnabled = value) } }, enabled = !saving)
                            }
                            Text("思考能力", style = MaterialTheme.typography.labelLarge)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                ReasoningMode.entries.forEach { mode ->
                                    FilterChip(selected = model.reasoningMode == mode, enabled = !saving && (apiProtocol != ModelApiProtocol.RESPONSES || mode != ReasoningMode.THINKING),
                                        onClick = { update(draft.rowId) { it.copy(reasoningMode = mode) } },
                                        label = { Text(when (mode) { ReasoningMode.NONE -> "不额外设置"; ReasoningMode.EFFORT -> "Effort 等级"; ReasoningMode.THINKING -> "思考开关" }) })
                                }
                            }
                            when (model.reasoningMode) {
                                ReasoningMode.NONE -> PanelHint("聊天中不显示思考控制，也不发送思考参数。")
                                ReasoningMode.THINKING -> PanelHint("聊天中提供默认 / 开 / 关，不伪造 Effort 等级。参数由连接层映射。")
                                ReasoningMode.EFFORT -> {
                                    PanelHint("仅勾选平台实际支持的等级；聊天默认不覆盖平台默认值。")
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        assistantEffortValues.forEach { value ->
                                            FilterChip(selected = value in model.efforts, enabled = !saving,
                                                onClick = { update(draft.rowId) {
                                                    val chosen = if (value in it.efforts) it.efforts - value else it.efforts + value
                                                    it.copy(efforts = assistantEffortValues.filter { level -> level in chosen })
                                                } }, label = { Text(value) })
                                        }
                                    }
                                }
                            }
                            TextButton(onClick = { removeModel = draft }, enabled = !saving) { Text("移除此模型") }
                        }
                    }
                }
            }
            }
            }
            error?.let { message -> Text(message, Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp)
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (catalogLoading && editorTab == "connection") TextButton(onClick = {
                    invalidateCatalog(); catalog = ModelCatalogUiResult(error = "已停止拉取，原有编辑保留，可继续手填。")
                }) { Text("停止拉取") }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = ::dismiss, enabled = !saving) { Text("取消") }
                Button(onClick = ::submit, enabled = !saving && !catalogLoading, shape = RoundedCornerShape(14.dp)) {
                    Text(if (saving) "正在保存…" else "保存渠道")
                }
            }
        }
    }
    removeModel?.let { draft ->
        PanelConfirmation("移除模型？", "从本次渠道编辑中移除此模型，保存后生效。不删除已有对话；原选择可能需要更换模型。", "移除",
            enabled = !saving, onDismiss = { removeModel = null }, onConfirm = {
                models = models.filterNot { it.rowId == draft.rowId }
                if (expanded == draft.rowId) expanded = null
                removeModel = null
            })
    }
}

/** Choosing a model changes only the caller's selection; it never sends a request or sets a global default. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AssistantModelPicker(
    channels: List<ModelChannel>,
    keyChannelIds: Set<String>,
    selection: ModelSelection?,
    onSelect: (ModelSelection) -> Unit,
    onManage: () -> Unit,
    onDismiss: () -> Unit,
    selectingDefault: Boolean = false,
) {
    var query by remember { mutableStateOf("") }
    val filtered = channels.map { channel ->
        channel to channel.models.filter { model ->
            query.isBlank() || model.id.contains(query.trim(), ignoreCase = true) ||
                model.name.contains(query.trim(), ignoreCase = true) || channel.name.contains(query.trim(), ignoreCase = true)
        }
    }.filter { it.second.isNotEmpty() }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().imePadding()) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (selectingDefault) "选择新对话默认模型" else "选择模型", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    TextButton(onClick = { onDismiss(); onManage() }, modifier = Modifier.testTag("model-picker-manage")) { Text("管理") }
                    IconButton(onClick = onDismiss) { Icon(Icons.Outlined.Close, "关闭模型选择", Modifier.size(20.dp)) }
                }
                PanelHint(if (selectingDefault) "只用于新对话，不改变当前对话的模型或思考选择；选择不会发请求。" else "保留当前历史，用于下一次回复；选择不会发请求。")
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("搜索模型或渠道") }, shape = RoundedCornerShape(14.dp))
            }
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 480.dp).testTag("assistant-model-list"),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (filtered.isEmpty()) item { PanelHint(if (channels.isEmpty()) "还没有渠道，请先配置。" else "没有匹配模型。") }
            filtered.forEach { (channel, models) ->
                item(key = "channel:${channel.id}") {
                    Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(channel.name, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(channel.apiProtocol.label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    }
                    PanelHint(if (channel.id in keyChannelIds) "已配置密钥 · 不代表连接已验证" else "未配置密钥 · 可先选择，配置后才能发送")
                }
                items(models, key = { "model:${channel.id}:${it.id}" }) { model ->
                    val selected = channel.id == selection?.channelId && model.id == selection?.modelId
                    Surface(onClick = {
                        onSelect(ModelSelection(channel.id, model.id, if (selected) selection?.reasoning.orEmpty() else ""))
                        onDismiss()
                    }, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp), shape = RoundedCornerShape(14.dp),
                        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLowest) {
                        Row(Modifier.padding(start = 4.dp, end = 12.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = selected, onClick = null)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(model.name.ifBlank { model.id }, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(model.id, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                PanelHint("${channel.name} · ${if (selected) "已选 · " else ""}${if (channel.id in keyChannelIds) "密钥已配置" else "需要配置密钥"}")
                                if (model.reasoningMode != ReasoningMode.NONE) PanelHint(
                                    if (model.reasoningMode == ReasoningMode.EFFORT) "思考等级：${model.efforts.joinToString(" / ")}" else "支持思考开关")
                            }
                        }
                    }
                }
            }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AssistantHistorySheet(
    conversations: List<ConversationRecord>,
    currentId: String,
    onSelect: (String) -> Unit,
    onNew: () -> Unit,
    onRename: (String, String) -> Unit,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var renaming by remember { mutableStateOf<ConversationRecord?>(null) }
    var deleting by remember { mutableStateOf<ConversationRecord?>(null) }
    val filtered = conversations.filter { query.isBlank() || it.title.contains(query.trim(), ignoreCase = true) }.sortedByDescending { it.updatedAt }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().imePadding()) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("对话历史", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = { onNew(); onDismiss() }) { Icon(Icons.Outlined.Add, null, Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text("新对话") }
                    IconButton(onClick = onDismiss) { Icon(Icons.Outlined.Close, "关闭对话历史", Modifier.size(20.dp)) }
                }
                PanelHint("按最近更新排序。新建保留原会话，不覆盖已有记录。")
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("搜索对话标题") }, shape = RoundedCornerShape(14.dp))
            }
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 480.dp).testTag("assistant-history-list"),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (filtered.isEmpty()) item { PanelHint(if (conversations.isEmpty()) "暂无对话记录。" else "没有匹配标题。") }
            items(filtered, key = { it.id }) { conversation ->
                val selected = conversation.id == currentId
                var showActions by remember(conversation.id) { mutableStateOf(false) }
                Surface(onClick = { onSelect(conversation.id); onDismiss() }, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp),
                    shape = RoundedCornerShape(14.dp), color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLowest) {
                    Row(Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(conversation.title.ifBlank { "新对话" }, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            PanelHint("${conversation.messages.size} 条消息${if (selected) " · 当前对话" else ""}")
                        }
                        Box {
                            IconButton(onClick = { showActions = true }) { Icon(Icons.Outlined.MoreVert, "对话操作 ${conversation.title}", Modifier.size(20.dp)) }
                            DropdownMenu(showActions, { showActions = false }) {
                                DropdownMenuItem(text = { Text("重命名") }, onClick = { showActions = false; renaming = conversation })
                                DropdownMenuItem(text = { Text("删除") }, onClick = { showActions = false; deleting = conversation })
                            }
                        }
                    }
                }
            }
            }
        }
    }
    renaming?.let { conversation ->
        key(conversation.id) {
            var title by remember { mutableStateOf(conversation.title) }
            AlertDialog(onDismissRequest = { renaming = null }, title = { Text("重命名对话") },
                text = { OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("对话标题") }) },
                confirmButton = { TextButton(enabled = title.isNotBlank(), onClick = { onRename(conversation.id, title.trim()); renaming = null }) { Text("保存") } },
                dismissButton = { TextButton(onClick = { renaming = null }) { Text("取消") } })
        }
    }
    deleting?.let { conversation ->
        PanelConfirmation("删除对话？", "删除“${conversation.title.ifBlank { "新对话" }}”的本机对话记录，无法从此面板恢复。不删除独立任务、草稿或远端数据，不撤回已发送的内容。", "删除",
            onDismiss = { deleting = null }, onConfirm = { deleting = null; onDelete(conversation.id) })
    }
}

@Composable
private fun PanelHint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun PanelConfirmation(
    title: String,
    message: String,
    action: String,
    enabled: Boolean = true,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) }, text = { Text(message) },
        confirmButton = { TextButton(onClick = onConfirm, enabled = enabled) { Text(action) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } })
}
