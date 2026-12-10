package dev.openworkbench.android

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.openworkbench.core.github.GithubUser
import java.net.URI
import kotlinx.coroutines.launch

/** Safe UI projection: NEVER pass GithubDeviceCode.deviceCode or any token to this screen. */
data class DeviceLoginUi(
    val userCode: String,
    val verificationUri: String,
    val status: String,
    val expiresAtLabel: String? = null,
)

/** Read-only host snapshot, existing credentials are represented only by presence booleans. */
data class SettingsUiState(
    val preferences: AppPreferences = AppPreferences(),
    val hasGithubToken: Boolean = false,
    val hasModelKey: Boolean = false,
    val account: GithubUser? = null,
    val deviceCode: DeviceLoginUi? = null,
    val saving: Boolean = false,
    val error: String? = null,
    val statusMessage: String? = null,
    val capabilityText: String? = null,
    val privateAuthorizations: List<PrivateAuthorization> = emptyList(),
    val repositoryNames: Map<Long, String> = emptyMap(),
    val channels: List<ModelChannel> = emptyList(),
    val keyChannelIds: Set<String> = emptySet(),
    val defaultModelSelection: ModelSelection? = null,
)

data class SettingsCallbacks(
    /** Null/blank new key means preserve the existing key, never delete it implicitly. */
    val onSavePreferences: (AppPreferences, String?) -> Unit,
    val onConnectToken: (String) -> Unit,
    val onDeviceLogin: (includePrivate: Boolean, includeWorkflow: Boolean) -> Unit,
    val onCancelDevice: () -> Unit,
    val onDisconnect: () -> Unit,
    val onClearModelKey: () -> Unit,
    val onTestModel: () -> Unit,
    val onRevokePrivate: (Long) -> Unit,
    val onBack: () -> Unit,
    val onOpenHttps: (String) -> Unit,
    val onSaveChannel: (ModelChannel, String?) -> Unit = { _, _ -> },
    val onDeleteChannel: (String) -> Unit = {},
    val onSetDefaultModel: (ModelSelection) -> Unit = {},
    val onClearChannelKey: (String) -> Unit = {},
    val onFetchModels: suspend (ModelCatalogRequest) -> ModelCatalogUiResult = { ModelCatalogUiResult(error = "当前宿主未提供模型列表读取，可继续手填。") },
)

enum class SettingsSection(val label: String, val icon: ImageVector) {
    MODEL("模型配置", Icons.Outlined.AutoAwesome),
    GITHUB("GitHub 登录", Icons.Outlined.AccountCircle),
    DISCOVERY("发现与后台", Icons.Outlined.Tune),
    PRIVATE("私有授权", Icons.Outlined.Lock),
    ABOUT("关于", Icons.Outlined.Info),
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(state: SettingsUiState, callbacks: SettingsCallbacks, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val installedVersion = remember(context) {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "未知"
    }
    var preferences by remember(state.preferences) { mutableStateOf(state.preferences) }
    var interests by remember(state.preferences.interests) { mutableStateOf(state.preferences.interests.joinToString(", ")) }
    // Deliberately NOT rememberSaveable: secrets never enter saved-state bundles or UiState.
    // Channel key entry is owned by ModelsSettingsPanel and never echoes stored credentials.
    var newGithubToken by remember { mutableStateOf("") }
    var includePrivate by remember { mutableStateOf(false) }
    var includeWorkflow by remember { mutableStateOf(false) }
    var showToken by remember { mutableStateOf(false) }
    var showPrivateLoginConfirm by remember { mutableStateOf(false) }
    var showTestConfirm by remember { mutableStateOf(false) }
    var showDisconnectConfirm by remember { mutableStateOf(false) }
    var section by remember { mutableStateOf(SettingsSection.MODEL) }
    var githubLoginMethod by remember { mutableStateOf(if (state.deviceCode == null) "token" else "device") }
    var githubEditing by remember(state.account?.id, state.hasGithubToken) {
        mutableStateOf(state.account == null && !state.hasGithubToken)
    }
    fun closeGithubEditor() { githubEditing = false; showToken = false; newGithubToken = "" }
    LaunchedEffect(section) { if (section != SettingsSection.GITHUB && (state.account != null || state.hasGithubToken)) closeGithubEditor() }
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    // Build each save from the host snapshot, not unrelated unsaved form edits.
    fun saveGithubSettings() {
        val saved = state.preferences.copy(githubOauthClientId = preferences.githubOauthClientId.trim())
        callbacks.onSavePreferences(saved, null)
    }
    fun saveAppearanceSettings() {
        callbacks.onSavePreferences(state.preferences.copy(themeMode = preferences.themeMode), null)
    }
    fun saveDiscoverySettings() {
        val saved = state.preferences.copy(
            interests = interests.split(',', '，', ';', '\n').map(String::trim).filter(String::isNotBlank).distinct(),
            continueInBackground = preferences.continueInBackground,
            maxParallelReads = preferences.maxParallelReads,
            maxParallelBuilds = preferences.maxParallelBuilds,
        )
        callbacks.onSavePreferences(saved, null)
    }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
    ModalNavigationDrawer(
        modifier = modifier.testTag("settings-left-drawer"),
        drawerState = drawerState,
        gesturesEnabled = true,
        drawerContent = {
            ModalDrawerSheet {
                Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("设置类别", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    Text("每个分区单独保存", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.height(UiDesign.medium))
                SettingsSection.entries.forEach { entry ->
                    NavigationDrawerItem(
                        label = { Text(entry.label) },
                        icon = { Icon(entry.icon, null, Modifier.size(20.dp)) },
                        colors = NavigationDrawerItemDefaults.colors(selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedTextColor = MaterialTheme.colorScheme.primary, selectedIconColor = MaterialTheme.colorScheme.primary),
                        selected = section == entry,
                        onClick = {
                            section = entry
                            scope.launch { drawerState.close() }
                        },
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp).testTag("settings-drawer:${entry.name}"),
                    )
                }
            }
        },
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                Column(Modifier.fillMaxHeight().widthIn(max = 760.dp).fillMaxWidth()) {
                    // Category selection is a labelled header action; drawer state remains local.
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("设置", style = MaterialTheme.typography.headlineMedium)
                            Surface(onClick = { scope.launch { drawerState.open() } },
                                modifier = Modifier.heightIn(min = 48.dp).testTag("settings-category-selector")
                                    .semantics { contentDescription = "选择设置类别" },
                                shape = RoundedCornerShape(24.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                                Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Icon(section.icon, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(section.label, style = MaterialTheme.typography.labelLarge)
                                    Icon(Icons.Outlined.ExpandMore, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Text("连接、服务与隐私，按类别整理。", style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("分区单独保存", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    key(section) {
                        if (section == SettingsSection.MODEL) {
                            // The panel owns its LazyColumn: give it a bounded height, not a lazy item.
                            Column(Modifier.weight(1f).fillMaxWidth()) {
                                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    state.error?.takeIf(String::isNotBlank)?.let { SettingsNotice("需要处理", it, warning = true) }
                                    state.statusMessage?.takeIf(String::isNotBlank)?.let { SettingsNotice("处理状态", it) }
                                }
                                ModelsSettingsPanel(
                                    channels = state.channels,
                                    keyChannelIds = state.keyChannelIds,
                                    defaultSelection = state.defaultModelSelection,
                                    saving = state.saving,
                                    onSaveChannel = callbacks.onSaveChannel,
                                    onDeleteChannel = callbacks.onDeleteChannel,
                                    onSetDefault = callbacks.onSetDefaultModel,
                                    onClearChannelKey = callbacks.onClearChannelKey,
                                    onFetchModels = callbacks.onFetchModels,
                                    modifier = Modifier.weight(1f).fillMaxWidth(),
                                )
                                Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                                    shape = UiDesign.shape, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                                    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Text("当前对话模型", style = MaterialTheme.typography.labelMedium)
                                            Text(state.preferences.model.ifBlank { "尚未选择" }, style = MaterialTheme.typography.bodySmall,
                                                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                        }
                                        UiSecondaryButton(onClick = { showTestConfirm = true },
                                            modifier = Modifier.semantics { contentDescription = "测试当前对话模型" },
                                            enabled = state.hasModelKey && state.preferences.model.isNotBlank() && !state.saving) { Text("测试连接") }
                                    }
                                }
                            }
                        } else LazyColumn(
                            Modifier.weight(1f).fillMaxWidth(),
                            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 24.dp),
                            verticalArrangement = Arrangement.spacedBy(UiDesign.cardGap),
                        ) {
                            if (state.saving) item {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    LinearProgressIndicator(Modifier.fillMaxWidth())
                                    Text("正在处理设置请求…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            state.error?.takeIf(String::isNotBlank)?.let { error ->
                                item { SettingsNotice("需要处理", error, warning = true) }
                            }
                            state.statusMessage?.takeIf(String::isNotBlank)?.let { message ->
                                item { SettingsNotice("处理状态", message) }
                            }

                            when (section) {
                                SettingsSection.MODEL -> Unit // Rendered by the bounded ModelsSettingsPanel branch above.
                                SettingsSection.GITHUB -> {
                                    item {
                                        SettingsSection("连接状态", Icons.Outlined.AccountCircle) {
                                            Surface(
                                                Modifier.fillMaxWidth(),
                                                shape = UiDesign.shape,
                                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                            ) {
                                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    Text(
                                                        when {
                                                            state.account != null -> "已连接 GitHub"
                                                            state.hasGithubToken -> "本机凭据待验证"
                                                            else -> "尚未连接 GitHub"
                                                        },
                                                        style = MaterialTheme.typography.titleSmall,
                                                        fontWeight = FontWeight.SemiBold,
                                                    )
                                                    state.account?.let { account ->
                                                        Text(account.name?.takeIf(String::isNotBlank)?.let { "$it · @${account.login}" } ?: "@${account.login}", style = MaterialTheme.typography.bodyMedium)
                                                    }
                                                    Text(
                                                        when {
                                                            state.account != null -> "账号资料来自 GitHub；具体仓库和写入权限仍由接口校验。"
                                                            state.hasGithubToken -> "存在已保存凭据，但账号资料尚未确认。"
                                                            else -> "选择浏览器授权，或使用个人访问 Token。"
                                                        },
                                                        style = MaterialTheme.typography.bodySmall,
                                                    )
                                                }
                                            }
                                            if (!githubEditing) UiSecondaryButton({ githubEditing = true }, enabled = !state.saving) { Text("修改登录配置") }
                                            else {
                                                SettingsDescription("密码和验证码只在 GitHub 官方网页输入，不在 App 或聊天中填写。")
                                                if (state.account != null || state.hasGithubToken) {
                                                    UiSecondaryButton({ closeGithubEditor() }, enabled = !state.saving) { Text("收起登录配置") }
                                                    UiSecondaryButton({ showDisconnectConfirm = true }, enabled = state.hasGithubToken && !state.saving) { Text("断开本机 GitHub 连接") }
                                                }
                                            }
                                        }
                                    }
                                    if (githubEditing) item {
                                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            FilterChip(selected = githubLoginMethod == "token", onClick = { githubLoginMethod = "token" }, label = { Text("Token 登录") })
                                            FilterChip(selected = githubLoginMethod == "device", onClick = {
                                                githubLoginMethod = "device"; showToken = false; newGithubToken = ""
                                            }, label = { Text("浏览器授权") })
                                        }
                                        SettingsDescription("先选择连接方式。Token 不需要注册客户端；浏览器授权使用你自己的 OAuth App。")
                                    }
                                    if (githubEditing && githubLoginMethod == "device") item {
                                        SettingsSection("浏览器授权配置", Icons.Outlined.OpenInNew) {
                                            SettingsDescription("Device Flow 需要自行注册 GitHub OAuth App，并启用 Enable Device Flow。本开发版没有内置 Client ID，也不需要 Client Secret。")
                                            UiSecondaryButton({ callbacks.onOpenHttps("https://github.com/settings/developers") }) {
                                                Text("前往 GitHub OAuth App 设置（HTTPS）")
                                            }
                                            OutlinedTextField(
                                                preferences.githubOauthClientId,
                                                { preferences = preferences.copy(githubOauthClientId = it) },
                                                Modifier.fillMaxWidth(), singleLine = true,
                                                label = { Text("OAuth Client ID（公开值）") },
                                                supportingText = { Text("注册后复制公开 Client ID，先保存，再发起登录。") },
                                                shape = UiDesign.shape,
                                            )
                                            SettingsToggle(
                                                "允许私有仓库登录范围",
                                                "开启后请求 repo，覆盖公有和私有仓库读写，不是只读授权。",
                                                includePrivate,
                                            ) { includePrivate = it }
                                            SettingsToggle(
                                                "包含 workflow 范围",
                                                "用于修改工作流文件；Actions 的实际权限仍取决于账号和仓库策略。",
                                                includeWorkflow,
                                            ) { includeWorkflow = it }
                                            SettingsNotice(
                                                if (includePrivate) "宽权限提醒" else "默认范围也不是只读",
                                                buildString {
                                                    append("下一次发起将请求：read:user + ")
                                                    append(if (includePrivate) "repo" else "public_repo")
                                                    if (includeWorkflow) append(" + workflow")
                                                    append("。")
                                                    append(if (includePrivate) "repo 包含私有仓库访问和远端写入。" else "public_repo 包含公开仓库写入与 Star。")
                                                    append("私有代码发送到模型前，仍须按仓库 / 模型另行授权。")
                                                },
                                                warning = includePrivate,
                                            )
                                            UiSecondaryButton({ saveGithubSettings() }, Modifier.fillMaxWidth(), enabled = !state.saving) {
                                                Text("先保存 GitHub 配置")
                                            }
                                            UiPrimaryButton(
                                                {
                                                    if (includePrivate) showPrivateLoginConfirm = true else callbacks.onDeviceLogin(false, includeWorkflow)
                                                },
                                                Modifier.fillMaxWidth(),
                                                enabled = !state.saving && state.deviceCode == null && state.preferences.githubOauthClientId.isNotBlank(),
                                            ) {
                                                Icon(Icons.Outlined.Login, null, Modifier.size(18.dp))
                                                Spacer(Modifier.width(8.dp))
                                                Text("浏览器登录（Device Flow）")
                                            }
                                            if (state.preferences.githubOauthClientId.isBlank()) {
                                                SettingsDescription("保存 Client ID 后才可发起设备登录；不想注册 OAuth App，可以使用下方 Token 方式。")
                                            } else if (preferences.githubOauthClientId.trim() != state.preferences.githubOauthClientId) {
                                                SettingsDescription("Client ID 有未保存更改。登录使用已保存的值，请先保存。")
                                            }
                                            SettingsDescription("发起后，在官方验证页输入 App 显示的 User Code 并确认权限；回到 App 等待授权结果。")
                                        }
                                    }
                                    state.deviceCode?.let { device ->
                                        item { DeviceCodeCard(device, callbacks.onCancelDevice, callbacks.onOpenHttps) }
                                    }
                                    if (githubEditing && githubLoginMethod == "token") item {
                                        SettingsSection("个人访问 Token", Icons.Outlined.Key) {
                                            SettingsDescription("备用方式 · 不需要 OAuth Client ID。优先使用短期、限定仓库的细粒度 PAT。")
                                            UiSecondaryButton(
                                                { showToken = !showToken; if (!showToken) newGithubToken = "" },
                                                Modifier.fillMaxWidth(),
                                            ) {
                                                Icon(if (showToken) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null, Modifier.size(18.dp))
                                                Spacer(Modifier.width(6.dp))
                                                Text(if (showToken) "收起 Token 登录" else "使用个人访问 Token 登录")
                                            }
                                            if (showToken) {
                                                Spacer(Modifier.height(UiDesign.medium))
                                                SettingsDescription("细粒度与经典 PAT 均可输入，但各操作权限不同。只读代码从 Contents: Read 开始，写入或 Actions 权限按需添加；连接成功不代表拥有全部写权限。")
                                                UiSecondaryButton({ callbacks.onOpenHttps("https://github.com/settings/personal-access-tokens") }) {
                                                    Text("前往 GitHub 细粒度 Token 设置（HTTPS）")
                                                }
                                                OutlinedTextField(
                                                    newGithubToken, { newGithubToken = it },
                                                    Modifier.fillMaxWidth(), singleLine = true,
                                                    label = { Text("新的 GitHub Token") },
                                                    visualTransformation = PasswordVisualTransformation(),
                                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                                    shape = UiDesign.shape,
                                                )
                                                SettingsDescription("空白不替换已有凭据。Token 只进入宿主连接回调，不进入偏好或聊天；验证账号后安全保存。")
                                                UiSecondaryButton(
                                                    { val token = newGithubToken; newGithubToken = ""; callbacks.onConnectToken(token) },
                                                    Modifier.fillMaxWidth(),
                                                    enabled = newGithubToken.isNotBlank() && !state.saving,
                                                ) {
                                                    Text("连接此 Token")
                                                }
                                            }
                                        }
                                    }
                                    item { SettingsDescription("GitHub 区只影响 GitHub 连接，不会改动模型地址、模型 Key 或兴趣设置。") }
                                }
                                SettingsSection.DISCOVERY -> {
                                    item {
                                        SettingsSection("发现偏好", Icons.Outlined.Explore) {
                                            SettingsDescription("使用公开仓库元数据与兴趣推荐，不自动调用模型或分析私有代码。")
                                            OutlinedTextField(
                                                interests, { interests = it },
                                                Modifier.fillMaxWidth(), minLines = 2, maxLines = 4,
                                                label = { Text("兴趣 Topic（逗号或换行分隔）") },
                                                supportingText = { Text("例如 android、kotlin、python。") },
                                                shape = UiDesign.shape,
                                            )
                                        }
                                    }
                                    item {
                                        SettingsSection("后台与并行", Icons.Outlined.Tune) {
                                            SettingsToggle(
                                                "允许后台继续",
                                                "取决于宿主能力、通知权限和 Android 电池策略，不代表任务一定在后台执行。",
                                                preferences.continueInBackground,
                                            ) { preferences = preferences.copy(continueInBackground = it) }
                                            Text("并行读取上限", style = MaterialTheme.typography.labelMedium)
                                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                (1..4).forEach { count -> FilterChip(selected = preferences.maxParallelReads == count, enabled = !state.saving,
                                                    onClick = { preferences = preferences.copy(maxParallelReads = count) }, label = { Text("$count") }) }
                                            }
                                            Text("并行构建上限", style = MaterialTheme.typography.labelMedium)
                                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                (1..2).forEach { count -> FilterChip(selected = preferences.maxParallelBuilds == count, enabled = !state.saving,
                                                    onClick = { preferences = preferences.copy(maxParallelBuilds = count) }, label = { Text("$count") }) }
                                            }
                                            SettingsDescription("已保存：并行读取 ${state.preferences.maxParallelReads}，并行构建 ${state.preferences.maxParallelBuilds}。这是宿主上限，不代表提供完整构建环境或保证后台运行。")
                                            state.capabilityText?.takeIf(String::isNotBlank)?.let { SettingsDescription(it) }
                                            UiPrimaryButton({ saveDiscoverySettings() }, Modifier.fillMaxWidth(), enabled = !state.saving) {
                                                Text("保存发现与后台配置")
                                            }
                                        }
                                    }
                                }
                                SettingsSection.PRIVATE -> {
                                    item {
                                        SettingsNotice("私有模型上下文授权", "GitHub 登录不是模型读取许可。每个私有仓库须按当前模型范围单独授权；撤销不会撤回已经发送给模型的数据。")
                                    }
                                    if (state.privateAuthorizations.isEmpty()) item {
                                        SettingsSection("没有已记录的私有授权", Icons.Outlined.Lock) {
                                            SettingsDescription("需要读取私有仓库内容时，宿主会按仓库、账号与模型连接请求确认。")
                                        }
                                    }
                                    if (state.privateAuthorizations.isNotEmpty()) item {
                                        Text("本机授权记录", style = MaterialTheme.typography.titleSmall)
                                        SettingsDescription("按仓库与模型连接核对。撤销操作针对该仓库的后续模型访问，不撤回已发送的数据。")
                                    }
                                    items(state.privateAuthorizations.distinctBy { "${it.repoId}:${it.modelScope}" }, key = { "private:${it.repoId}:${it.modelScope}" }) { authorization ->
                                        Surface(Modifier.fillMaxWidth(), shape = UiDesign.shape, color = MaterialTheme.colorScheme.surfaceContainerLowest) {
                                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    Icon(Icons.Outlined.Lock, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                                                    Text(state.repositoryNames[authorization.repoId] ?: "仓库 ID ${authorization.repoId}（名称尚未加载）",
                                                        Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                                                }
                                                Surface(Modifier.fillMaxWidth(), shape = UiDesign.shape, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                                                    SelectionContainer { Text("模型范围：${authorization.modelScope}", Modifier.padding(8.dp),
                                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)) }
                                                }
                                                UiSecondaryButton({ callbacks.onRevokePrivate(authorization.repoId) }, enabled = !state.saving) { Text("撤销此仓库的模型上下文授权") }
                                            }
                                        }
                                    }
                                }
                                SettingsSection.ABOUT -> {
                                    item {
                                        SettingsSection("外观", Icons.Outlined.Palette) {
                                            SettingsDescription("暖纸与墨色保持稳定，Android 12 及以上的按钮和选中状态跟随系统壁纸配色。旧版本使用苔绿强调色，日夜模式仍可切换。")
                                            AppThemeMode.entries.forEach { mode ->
                                                Surface(onClick = { if (!state.saving) preferences = preferences.copy(themeMode = mode) },
                                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = !state.saving,
                                                    shape = UiDesign.shape,
                                                    color = if (preferences.themeMode == mode) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow) {
                                                    Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                                        RadioButton(selected = preferences.themeMode == mode,
                                                            onClick = { preferences = preferences.copy(themeMode = mode) }, enabled = !state.saving)
                                                        Text(mode.label, style = MaterialTheme.typography.bodyMedium)
                                                    }
                                                }
                                            }
                                            UiPrimaryButton({ saveAppearanceSettings() }, Modifier.fillMaxWidth(), enabled = !state.saving) {
                                                Text("保存外观设置")
                                            }
                                        }
                                    }
                                    item {
                                        SettingsSection("关于开发版", Icons.Outlined.Info) {
                                            Text("开源工作台 · $installedVersion", style = MaterialTheme.typography.titleSmall)
                                            SettingsDescription("安装包：${context.packageName}\n版本来自当前已安装应用信息，不靠文件名推断。")
                                            Spacer(Modifier.height(UiDesign.medium))
                                            SettingsDescription("系统 Keystore、后台执行、真实 GitHub 账号与真实模型服务仍需用户自行逐项验收。自动测试通过不等于线上服务已验证。")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    }
    if (showPrivateLoginConfirm) AlertDialog(onDismissRequest = { showPrivateLoginConfirm = false }, title = { Text("确认宽泛私有仓库权限") },
        text = { Text("repo OAuth 范围包含私有仓库与写入能力，不是只读授权。GitHub 将显示最终权限；这不授权模型读取私有代码。是否继续设备登录？") },
        confirmButton = { UiSecondaryButton({ showPrivateLoginConfirm = false; callbacks.onDeviceLogin(true, includeWorkflow) }) { Text("继续至 GitHub 确认") } },
        dismissButton = { UiSecondaryButton({ showPrivateLoginConfirm = false }) { Text("取消") } })
    if (showTestConfirm) AlertDialog(onDismissRequest = { showTestConfirm = false }, title = { Text("显式测试当前对话模型") },
        text = { Text("使用当前对话所选模型的已保存配置和密钥调用 API，可能消耗额度；不会测试或改动新对话默认模型。一次成功不证明思考或工具能力可用。打开设置或主页不会自动测试。是否发起？") },
        confirmButton = { UiSecondaryButton(onClick = { showTestConfirm = false; callbacks.onTestModel() },
            enabled = state.hasModelKey && state.preferences.model.isNotBlank() && !state.saving) { Text("调用 API 测试") } },
        dismissButton = { UiSecondaryButton({ showTestConfirm = false }) { Text("取消") } })
    if (showDisconnectConfirm) AlertDialog(onDismissRequest = { showDisconnectConfirm = false }, title = { Text("断开本机 GitHub 连接？") },
        text = { Text("只请求清除本机连接，不表示 GitHub 网站上的 OAuth 授权或 Token 已被撤销。可在 GitHub 设置中撤销远端授权。") },
        confirmButton = { UiSecondaryButton({ showDisconnectConfirm = false; newGithubToken = ""; callbacks.onDisconnect() }) { Text("断开本机连接") } },
        dismissButton = { UiSecondaryButton({ showDisconnectConfirm = false }) { Text("保留") } })
}

@Composable
private fun SettingsSection(title: String, icon: ImageVector, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(UiDesign.medium)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(icon, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
        }
        content()
    }
}

@Composable
private fun SettingsDescription(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun SettingsToggle(title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Switch(checked, onChange, modifier = Modifier.semantics { contentDescription = title })
        }
        SettingsDescription(detail)
    }
}

@Composable
private fun DeviceCodeCard(device: DeviceLoginUi, onCancel: () -> Unit, onOpenHttps: (String) -> Unit) {
    Surface(
        Modifier.fillMaxWidth(),
        shape = UiDesign.shape,
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("设备登录状态：${device.status}", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text("只显示需输入到 GitHub 的 User Code，不显示设备凭据或 Token。", style = MaterialTheme.typography.bodySmall)
            SelectionContainer {
                Text(device.userCode, style = MaterialTheme.typography.headlineSmall.copy(fontFamily = FontFamily.Monospace), fontWeight = FontWeight.Bold)
            }
            device.expiresAtLabel?.let { Text("截止：$it", style = MaterialTheme.typography.labelSmall) }
            if (settingsHttpsLink(device.verificationUri)) {
                SelectionContainer { Text(device.verificationUri, style = MaterialTheme.typography.bodySmall) }
                UiSecondaryButton({ onOpenHttps(device.verificationUri) }, Modifier.fillMaxWidth()) {
                    Text("打开 GitHub 验证页（HTTPS）")
                }
            } else Text("验证链接不符合 HTTPS 安全要求，未提供打开操作。", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            UiSecondaryButton(onCancel) { Text("停止本次设备登录") }
        }
    }
}

@Composable
private fun SettingsNotice(title: String, message: String, warning: Boolean = false) {
    Surface(
        Modifier.fillMaxWidth(),
        shape = UiDesign.shape,
        color = if (warning) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            Text(message, style = MaterialTheme.typography.bodySmall)
        }
    }
}

private fun settingsHttpsLink(value: String): Boolean = try {
    val uri = URI(value)
    value.length <= 4096 && value.none(Character::isISOControl) && uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() && uri.userInfo == null
} catch (_: Exception) { false }

