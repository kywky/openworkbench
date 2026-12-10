package dev.openworkbench.android

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.graphics.drawable.ColorDrawable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.graphicsLayer
import androidx.core.view.WindowInsetsControllerCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.openworkbench.core.github.*

class MainActivity : ComponentActivity() {
    private val controller get() = (application as WorkbenchApplication).controller
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (intent.getBooleanExtra("open_tasks", false)) controller.navigate(AppPage.TASKS)
        setContent {
            val dynamic by controller.state.collectAsStateWithLifecycle()
            OpenWorkbenchTheme(mode = dynamic.stored.preferences.themeMode) { WorkbenchRoot(controller, this) }
        }
    }
    override fun onStart() { super.onStart(); controller.setForeground(true) }
    override fun onStop() { controller.setForeground(false); super.onStop() }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); if (intent.getBooleanExtra("open_tasks", false)) controller.navigate(AppPage.TASKS) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WorkbenchRoot(c: WorkbenchController, activity: MainActivity) {
    val state by c.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var menu by remember { mutableStateOf(false) }
    var showConversationHistory by remember { mutableStateOf(false) }
    val effectiveDark = state.stored.preferences.themeMode.isDark(isSystemInDarkTheme())
    val windowColor = MaterialTheme.colorScheme.background.toArgb()
    val density = LocalDensity.current
    val keyboardVisible = WindowInsets.ime.getBottom(density) > 0
    val navigationHeight = (48f + 16f * density.fontScale.coerceAtLeast(1f)).dp
    LaunchedEffect(effectiveDark, windowColor) {
        activity.window.setBackgroundDrawable(ColorDrawable(windowColor))
        WindowInsetsControllerCompat(activity.window, activity.window.decorView).apply {
            isAppearanceLightStatusBars = !effectiveDark
            isAppearanceLightNavigationBars = !effectiveDark
        }
    }
    var notificationAsked by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed -> if (!allowed) c.notify("通知权限未授予，仍可在 App 任务页查看进度与待确认操作。") }
    LaunchedEffect(state.longKeys.isNotEmpty()) {
        if (state.longKeys.isNotEmpty() && Build.VERSION.SDK_INT >= 33 && !notificationAsked && ContextCompat.checkSelfPermission(activity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notificationAsked = true; permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    LaunchedEffect(state.notice) { state.notice?.let { snackbar.showSnackbar(it); c.clearNotice() } }
    LaunchedEffect(state.page) { if (state.page != AppPage.ASSISTANT) showConversationHistory = false; menu = false }
    DisposableEffect(state.page) {
        if (state.page == AppPage.SETTINGS) activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
    BackHandler(state.dialog != null || state.page != AppPage.DISCOVER) { if (state.dialog != null) c.closeDialog() else c.back() }
    val cards = RepositoryCardCallbacks(c::openRepository, c::toggleStar, c::openFork, { c.setContext(it) }, c::dismiss)
    val busy: (GithubRepository) -> Boolean = { repo -> state.activeKeys.any { it.contains("repo-${repo.id}") } }
    val conversationRecords = remember(state.stored.conversations, state.stored.messages) { AssistantStatePolicy.conversations(state.stored) }
    val conversationId = state.stored.activeConversationId
    val conversation = state.stored.conversations.firstOrNull { it.id == conversationId }
    Scaffold(
        topBar = {
            val pageTitle = when (state.page) {
                AppPage.DISCOVER -> "发现"
                AppPage.REPOSITORIES -> "仓库"
                AppPage.ASSISTANT -> conversation?.title?.ifBlank { "新对话" } ?: "新对话"
                AppPage.DETAIL -> state.detail.repository?.name ?: "仓库详情"
                AppPage.SETTINGS -> "设置"
                AppPage.TASKS -> "任务与草稿"
            }
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                navigationIcon = {
                    if (state.page == AppPage.ASSISTANT) {
                        IconButton({ showConversationHistory = true }) { Icon(Icons.Outlined.History, "对话历史", Modifier.size(22.dp)) }
                    } else if (state.page in setOf(AppPage.SETTINGS, AppPage.TASKS, AppPage.DETAIL)) {
                        IconButton(c::back) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回", Modifier.size(22.dp)) }
                    }
                },
                title = {
                    val brandHeader = state.page in setOf(AppPage.DISCOVER, AppPage.REPOSITORIES, AppPage.SETTINGS)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (brandHeader) Image(painterResource(R.drawable.ic_launcher), null, Modifier.size(28.dp))
                        Text(if (brandHeader) "开源工作台" else pageTitle,
                            style = if (brandHeader) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }, actions = {
                if (state.page == AppPage.ASSISTANT) IconButton(onClick = c::newConversation, enabled = state.ready && !state.settingsSaving) {
                    Icon(Icons.Outlined.Add, "新对话", Modifier.size(22.dp))
                }
                if (state.page == AppPage.DETAIL) {
                    IconButton({ when (state.page) {
                        AppPage.REPOSITORIES -> c.refreshLibrary()
                        AppPage.DETAIL -> c.loadDetailTab()
                        else -> c.refreshDiscovery(search = false)
                    } }) { Icon(Icons.Outlined.Refresh, "刷新当前页面") }
                }
                if (state.page != AppPage.SETTINGS) {
                    IconButton({ c.navigate(AppPage.SETTINGS) }) {
                        Icon(Icons.Outlined.AccountCircle, state.account?.login ?: "连接 GitHub 与模型", Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
                    }
                }
                Box { IconButton({ menu = true }) {
                    BadgedBox(badge = { if (state.longKeys.isNotEmpty()) Badge(containerColor = MaterialTheme.colorScheme.primary) }) { Icon(Icons.Outlined.MoreVert, "更多操作", Modifier.size(22.dp)) }
                }
                    DropdownMenu(menu, { menu = false }) {
                        if (state.page in setOf(AppPage.DISCOVER, AppPage.REPOSITORIES)) {
                            DropdownMenuItem(text = { Text("刷新当前页面") }, onClick = {
                                menu = false
                                if (state.page == AppPage.REPOSITORIES) c.refreshLibrary() else c.refreshDiscovery(search = false)
                            })
                        }
                        DropdownMenuItem(text = { Text("任务与草稿") }, onClick = { menu = false; c.navigate(AppPage.TASKS) })
                        DropdownMenuItem(text = { Text("清理已结束记录（本机）") }, onClick = { menu = false; c.showDialog(WorkbenchDialog.LocalCleanup) })
                        state.detail.repository?.takeIf { state.page == AppPage.DETAIL && it.fork }?.let { repo ->
                            DropdownMenuItem(text = { Text("与上游对比") }, onClick = { menu = false; c.compareUpstream(repo) })
                            DropdownMenuItem(text = { Text("同步上游") }, onClick = { menu = false; c.syncFork(repo) })
                        }
                        DropdownMenuItem(text = { Text("新建对话（保留历史）") }, onClick = { menu = false; c.newConversation() })
                        if (state.page == AppPage.ASSISTANT) DropdownMenuItem(text = { Text("清空当前对话") }, onClick = { menu = false; c.requestConfirmation("清空当前对话？", "仅移除此段对话的消息，停止未结束的回复和审批。其他对话、独立任务、草稿与操作账本保留；不会撤回已发出的数据或远端写入。") { c.agent.clearConversation() } })
                    }
                }
            })
        },
        bottomBar = {
            if (state.page !in setOf(AppPage.SETTINGS, AppPage.TASKS) && !keyboardVisible) Column(
                Modifier.background(MaterialTheme.colorScheme.surface).navigationBarsPadding()) {
                Spacer(Modifier.height(UiDesign.xSmall))
                NavigationBar(modifier = Modifier.height(navigationHeight), windowInsets = WindowInsets(0, 0, 0, 0),
                    containerColor = MaterialTheme.colorScheme.surface, tonalElevation = 0.dp) {
                    listOf(Triple(AppPage.DISCOVER, "发现", Icons.Outlined.Explore), Triple(AppPage.REPOSITORIES, "仓库", Icons.Outlined.Folder), Triple(AppPage.ASSISTANT, "助手", Icons.Outlined.AutoAwesome)).forEach { (page, title, icon) ->
                        val selected = state.page == page || (state.page == AppPage.DETAIL && state.backPage == page)
                        val iconScale by animateFloatAsState(if (selected) 1.1f else 1f,
                            animationSpec = tween(180), label = "Navigation icon scale")
                        NavigationBarItem(selected = selected, onClick = { c.navigate(page) },
                            icon = { Icon(icon, null, Modifier.size(23.dp).graphicsLayer {
                                scaleX = iconScale; scaleY = iconScale
                            }) },
                            label = { Text(title, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal) },
                            colors = NavigationBarItemDefaults.colors(indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer, selectedTextColor = MaterialTheme.colorScheme.primary))
                    }
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
            if (!state.ready) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(state.storageError ?: "正在读取本机加密数据…", Modifier.padding(16.dp))
                state.storageError?.let { Text("旧数据未被覆盖。请保留数据排查；安卓应用设置里的清除数据会丢失本机聊天、配置和草稿。", Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall) }
            }
            state.forkResultId?.let { id -> c.repository(id)?.let { repo ->
                Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
                    Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Fork 已就绪", Modifier.weight(1f).padding(8.dp), style = MaterialTheme.typography.labelLarge)
                        UiSecondaryButton({ c.openRepository(repo) }) { Text("打开") }
                        UiSecondaryButton({ c.setContext(repo) }) { Text("交给 Agent") }
                        IconButton({ c.update { it.copy(forkResultId = null) } }) { Icon(Icons.Outlined.Close, "收起结果") }
                    }
                }
            } }
            val content = Modifier.weight(1f).widthIn(max = UiDesign.contentMaxWidth).fillMaxWidth()
            when (state.page) {
                AppPage.DISCOVER -> DiscoveryScreen(state.discovery.copy(items = state.discovery.items.map { it.copy(busy = busy(it.repository)) }), DiscoveryCallbacks(c::setQuery, c::setFilters, c::setChannel, c::search, c::deepSearch, { c.refreshDiscovery(search = false) }, c::loadMoreDiscovery, cards, onFilters = { c.showDialog(WorkbenchDialog.SearchFilters) }), content)
                AppPage.REPOSITORIES -> MyRepositoriesScreen(state.library.copy(items = state.library.items.map { it.copy(busy = busy(it.repository)) }), MyRepositoriesCallbacks(c::setCollection, c::setLibraryQuery, c::setGroup, c::setPinnedOnly, c::setNotesOnly, { c.refreshLibrary() }, { c.refreshLibrary(more = true) }, { c.showDialog(WorkbenchDialog.Organize(it.repository)) }, c::pin, cards, onSelectionModeChange = c::selectionMode, onSelectionChange = c::selectForBatch, onBatchOrganize = { ids -> c.showDialog(WorkbenchDialog.BatchOrganize(ids.toSet())) }), content)
                AppPage.DETAIL -> {
                    val repo = state.detail.repository
                    val branch = state.detail.selectedBranch ?: repo?.defaultBranch ?: "main"
                    RepositoryDetailScreen(state.detail.copy(busy = repo?.let(busy) == true), RepositoryDetailCallbacks(
                        onBack = c::back, onRefresh = c::loadDetailTab, onTabChange = c::detailTab, onRetryTab = c::loadDetailTab,
                        onSelectBranch = c::selectBranch, onCreateBranch = { repo?.let { c.showDialog(WorkbenchDialog.NewBranch(it, branch, c.securityEpoch)) } },
                        onOpenContent = c::openContent, onNavigatePath = c::loadContents,
                        onEditFile = { file -> repo?.let { c.showDialog(WorkbenchDialog.EditFile(it, file, branch, c.securityEpoch)) } },
                        onLoadMoreCommits = { c.loadHistory(true) }, onLoadMoreRuns = { c.loadActions(true) },
                        onStar = c::toggleStar, onFork = c::openFork, onAgent = { c.setContext(it) },
                        onSettings = { c.showDialog(WorkbenchDialog.RepositorySettings(it, c.securityEpoch)) }, onArchive = c::archive,
                        onChangeVisibility = c::visibility, onEditTopics = { c.showDialog(WorkbenchDialog.Topics(it, c.securityEpoch)) },
                        onRerunRun = c::rerun, onCancelRun = c::cancelRun,
                        onDispatchWorkflow = { workflow, ref -> repo?.let { c.showDialog(WorkbenchDialog.Dispatch(it, workflow, ref, c.securityEpoch)) } },
                        onOpenHttps = c::openHttps, onOpenRun = c::showActionJobs,
                        onLoadMoreBranches = c::loadMoreBranches, onOpenCommit = { commit -> repo?.let { c.showCommitDetails(it, commit.sha) } },
                    ), content)
                }
                AppPage.ASSISTANT -> AgentScreen(AgentUiState(
                    messages = state.stored.messages.filter { it.conversationId == conversationId }, contextRepository = c.selectedRepository(),
                    pendingActions = state.stored.pendingActions.filter { it.conversationId == conversationId }, drafts = state.stored.drafts,
                    tasks = state.stored.tasks.filter { it.conversationId == conversationId }, loading = !state.ready, error = state.storageError,
                    modelConfigured = state.hasModelKey && state.stored.preferences.model.isNotBlank() && c.credentials.modelProfileId.isNotBlank(),
                    sendAllowed = state.ready && !state.settingsSaving,
                    streamingText = state.streamingText.takeIf { state.streamingConversationId == conversationId },
                    conversationId = conversationId, conversationTitle = conversation?.title ?: "新对话", channels = state.stored.channels,
                    selection = conversation?.selection, keyChannelIds = c.keyChannelIds(), conversations = conversationRecords,
                    running = state.ready && c.agent.isConversationBusy(conversationId),
                ), AgentCallbacks(c::sendMessage, { c.showDialog(WorkbenchDialog.Context) }, { c.setContext(null) }, c::openHttps,
                    { id -> c.repository(id)?.let(c::openRepository) }, c::approve, c::reject, c::publishDraft, c::cancelTask,
                    { c.navigate(AppPage.TASKS) }, { c.navigate(AppPage.SETTINGS) },
                    onSelectModel = c::selectConversationModel, onNewConversation = c::newConversation, onSwitchConversation = c::switchConversation,
                    onRenameConversation = c::renameConversation, onDeleteConversation = c::deleteConversation, onStopReply = c::stopCurrentReply), content, showHeader = false)
                AppPage.TASKS -> TasksScreen(TasksUiState(state.stored.tasks, state.stored.pendingActions, state.stored.drafts, loading = !state.ready, error = state.storageError,
                    runtimeResults = state.stored.runtimeResults), TasksCallbacks(c::back, c::refreshTasks, c::cancelTask, c::approve, c::reject, c::publishDraft, { id -> c.repository(id)?.let(c::openRepository) }, c::openHttps, onInspectTask = c::inspectTask, onAbandonTask = c::abandonTask,
                    onInspectRuntime = c::inspectRuntime, onInstallPython = c::requestPythonInstall, onRunLocal = c::requestLocalRun), content)
                AppPage.SETTINGS -> SettingsScreen(SettingsUiState(
                    preferences = state.stored.preferences, hasGithubToken = state.hasGithubToken, hasModelKey = state.hasModelKey, account = state.account,
                    deviceCode = state.deviceCode?.let { DeviceLoginUi(it.userCode, it.verificationUri, state.deviceStatus ?: "等待授权") },
                    saving = state.settingsSaving, error = state.storageError, statusMessage = state.settingsStatus ?: state.deviceStatus,
                    capabilityText = "发现使用 GitHub 公开元数据，不调用模型；聊天仅在你显式发送后请求已配置的模型服务。",
                    privateAuthorizations = state.stored.privateAuthorizations, repositoryNames = state.stored.cachedRepositories.associate { it.repository.id to it.repository.fullName },
                    channels = state.stored.channels, keyChannelIds = c.keyChannelIds(), defaultModelSelection = state.stored.defaultModelSelection,
                ), SettingsCallbacks({ prefs, key -> c.savePreferences(prefs, key) }, c::connectToken, c::deviceLogin, c::cancelDeviceLogin, c::disconnectGithub,
                    c::clearModelKey, c::testModel, c::revokePrivate, c::back, c::openHttps, onSaveChannel = c::saveModelChannel,
                    onDeleteChannel = c::deleteModelChannel, onSetDefaultModel = c::setDefaultModel, onClearChannelKey = c::clearChannelKey,
                    onFetchModels = c::fetchModelCatalog), content)
            }
        }
    }
    state.dialog?.let { WorkbenchDialogs(c, state, it) }
    if (showConversationHistory && state.page == AppPage.ASSISTANT) AssistantHistorySheet(
        conversations = conversationRecords, currentId = conversationId,
        onSelect = c::switchConversation, onNew = c::newConversation,
        onRename = c::renameConversation, onDelete = c::deleteConversation,
        onDismiss = { showConversationHistory = false })
}
