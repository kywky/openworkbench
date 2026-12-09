package dev.openworkbench.android

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.openworkbench.core.discovery.DiscoveryChannel
import dev.openworkbench.core.discovery.SearchFilters
import dev.openworkbench.core.discovery.SearchSort
import dev.openworkbench.core.github.*
import java.net.URI

/**
 * Read-only UI snapshot contracts: hosts publish snapshot lists and replace/copy state rather
 * than mutating collections in place. No screen fetches, caches, mutates, or claims success.
 */
data class RepositoryLoadUi(
    val loading: Boolean = false,
    val error: String? = null,
    val fromCache: Boolean = false,
    val fetchedAtLabel: String? = null,
    val hasMore: Boolean = false,
    val loadingMore: Boolean = false,
    val pageLabel: String? = null,
    val incompleteResults: Boolean = false,
)

data class RepositoryCardUi(
    val repository: GithubRepository,
    val reason: String = "",
    val starred: Boolean? = null,
    val decoration: RepoDecoration = RepoDecoration(),
    val channel: DiscoveryChannel? = null,
    val busy: Boolean = false,
)

/** Callbacks are intents, not completed effects; the host validates and confirms all writes. */
data class RepositoryCardCallbacks(
    val onOpen: (GithubRepository) -> Unit,
    val onStar: (GithubRepository) -> Unit,
    val onFork: (GithubRepository) -> Unit,
    val onAgent: (GithubRepository) -> Unit,
    val onDismiss: (GithubRepository) -> Unit,
)

data class DiscoveryUiState(
    val query: String = "",
    val filters: SearchFilters = SearchFilters(),
    val channel: DiscoveryChannel = DiscoveryChannel.TOOLS,
    val items: List<RepositoryCardUi> = emptyList(),
    val load: RepositoryLoadUi = RepositoryLoadUi(),
)

data class DiscoveryCallbacks(
    val onQueryChange: (String) -> Unit,
    val onFiltersChange: (SearchFilters) -> Unit,
    val onChannelChange: (DiscoveryChannel) -> Unit,
    val onSearch: () -> Unit,
    val onDeepSearch: () -> Unit,
    val onRefresh: () -> Unit,
    val onLoadMore: () -> Unit,
    val cards: RepositoryCardCallbacks,
    val onFilters: () -> Unit = {},
)

enum class RepositoryCollection(val label: String) { OWNED("我的仓库"), FORKS("Fork"), STARRED("Star") }

data class MyRepositoriesUiState(
    val collection: RepositoryCollection = RepositoryCollection.OWNED,
    /** Items for the selected collection, supplied by the host; not inferred from permissions. */
    val items: List<RepositoryCardUi> = emptyList(),
    val query: String = "",
    val selectedGroup: String? = null,
    val groups: List<String> = emptyList(),
    val pinnedOnly: Boolean = false,
    val notesOnly: Boolean = false,
    val load: RepositoryLoadUi = RepositoryLoadUi(),
    val selectionMode: Boolean = false,
    val selectedIds: Set<Long> = emptySet(),
)

data class MyRepositoriesCallbacks(
    val onCollectionChange: (RepositoryCollection) -> Unit,
    val onQueryChange: (String) -> Unit,
    val onGroupChange: (String?) -> Unit,
    val onPinnedOnlyChange: (Boolean) -> Unit,
    val onNotesOnlyChange: (Boolean) -> Unit,
    val onRefresh: () -> Unit,
    val onLoadMore: () -> Unit,
    val onOrganize: (RepositoryCardUi) -> Unit,
    val onPin: (GithubRepository, Boolean) -> Unit,
    val cards: RepositoryCardCallbacks,
    val onSelectionModeChange: (Boolean) -> Unit = {},
    val onSelectionChange: (Long, Boolean) -> Unit = { _, _ -> },
    val onBatchOrganize: (Set<Long>) -> Unit = {},
)

enum class RepositoryDetailTab(val label: String) {
    OVERVIEW("概览"), README("README"), CODE("代码"), HISTORY("分支 / 提交"), ACTIONS("Actions"),
}

/** Already decoded UTF-8 text. Binary and truncated content remain explicitly labelled. */
data class RepositoryTextUi(
    val path: String,
    val text: String = "",
    val sha: String? = null,
    val language: String? = null,
    val truncated: Boolean = false,
    val binary: Boolean = false,
)

data class RepositoryDetailUiState(
    val repository: GithubRepository? = null,
    val load: RepositoryLoadUi = RepositoryLoadUi(),
    val selectedTab: RepositoryDetailTab = RepositoryDetailTab.OVERVIEW,
    val starred: Boolean? = null,
    val busy: Boolean = false,
    val selectedBranch: String? = null,
    val readme: RepositoryTextUi? = null,
    val readmeLoad: RepositoryLoadUi = RepositoryLoadUi(),
    val directoryPath: String = "",
    val contents: List<GithubContent> = emptyList(),
    val file: RepositoryTextUi? = null,
    val codeLoad: RepositoryLoadUi = RepositoryLoadUi(),
    val branches: List<GithubBranch> = emptyList(),
    val branchLoad: RepositoryLoadUi = RepositoryLoadUi(),
    val commits: List<GithubCommit> = emptyList(),
    val commitLoad: RepositoryLoadUi = RepositoryLoadUi(),
    val workflows: List<GithubWorkflow> = emptyList(),
    val runs: List<GithubWorkflowRun> = emptyList(),
    val actionsLoad: RepositoryLoadUi = RepositoryLoadUi(),
    /** Sanitized, honest host operation status; UNKNOWN must not say rolled back or failed safely. */
    val operationMessage: String? = null,
    val operationUnknown: Boolean = false,
)

data class RepositoryDetailCallbacks(
    val onBack: () -> Unit,
    val onRefresh: () -> Unit,
    val onTabChange: (RepositoryDetailTab) -> Unit,
    val onRetryTab: () -> Unit,
    val onSelectBranch: (String) -> Unit,
    val onCreateBranch: () -> Unit,
    val onOpenContent: (GithubContent) -> Unit,
    val onNavigatePath: (String) -> Unit,
    val onEditFile: (RepositoryTextUi) -> Unit,
    val onLoadMoreCommits: () -> Unit,
    val onLoadMoreRuns: () -> Unit,
    val onStar: (GithubRepository) -> Unit,
    val onFork: (GithubRepository) -> Unit,
    val onAgent: (GithubRepository) -> Unit,
    val onSettings: (GithubRepository) -> Unit,
    val onArchive: (GithubRepository, Boolean) -> Unit,
    val onChangeVisibility: (GithubRepository) -> Unit,
    val onEditTopics: (GithubRepository) -> Unit,
    val onRerunRun: (GithubWorkflowRun) -> Unit,
    val onCancelRun: (GithubWorkflowRun) -> Unit,
    /** Host opens the exact ref/input form and obtains approval, not an automatic dispatch. */
    val onDispatchWorkflow: (GithubWorkflow, String) -> Unit,
    /** Only validated HTTPS links reach this callback. Host decides whether to open them. */
    val onOpenHttps: (String) -> Unit,
    val onOpenRun: (GithubWorkflowRun) -> Unit = {},
    val onLoadMoreBranches: () -> Unit = {},
    val onOpenCommit: (GithubCommit) -> Unit = {},
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiscoveryScreen(state: DiscoveryUiState, callbacks: DiscoveryCallbacks, modifier: Modifier = Modifier) {
    val visible = state.items.distinctBy { "${it.repository.id}:${it.repository.fullName}" }
        .filter { it.channel == null || it.channel == state.channel }
    val activeCount = DiscoveryFilterSummary.activeCount(state.filters)
    PullToRefreshBox(
        isRefreshing = state.load.loading,
        onRefresh = { callbacks.onRefresh() },
        modifier = modifier.fillMaxSize(),
    ) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(UiDesign.cardGap)) {
            item {
                Column(Modifier.padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("发现好项目", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                    Text("搜索工具、浏览项目，找到下一步要做的事。", style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(state.query, callbacks.onQueryChange, Modifier.fillMaxWidth(), singleLine = true,
                            placeholder = { Text("关键词、语言或 Topic") },
                            trailingIcon = {
                                FilledIconButton(onClick = callbacks.onSearch, enabled = !state.load.loading,
                                    modifier = Modifier.padding(end = 4.dp).size(48.dp), shape = UiDesign.buttonShape) {
                                    Icon(Icons.Outlined.Search, "按当前关键词搜索", Modifier.size(20.dp))
                                }
                            },
                            shape = UiDesign.shape, textStyle = MaterialTheme.typography.bodyMedium,
                            colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                                unfocusedBorderColor = MaterialTheme.colorScheme.surfaceContainerLow,
                                focusedBorderColor = MaterialTheme.colorScheme.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { if (!state.load.loading) callbacks.onSearch() }))
                    ChipRow {
                        UiSecondaryButton(callbacks.onFilters, modifier = Modifier.heightIn(min = 48.dp)) {
                            Icon(Icons.Outlined.Tune, DiscoveryFilterSummary.label(state.filters), Modifier.size(17.dp))
                            Spacer(Modifier.width(6.dp)); Text(if (activeCount == 0) "筛选条件" else "筛选 · $activeCount")
                        }
                        UiSecondaryButton(callbacks.onDeepSearch, enabled = !state.load.loading, modifier = Modifier.heightIn(min = 48.dp)) {
                            Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(17.dp)); Spacer(Modifier.width(5.dp)); Text("Agent 深搜")
                        }
                    }
                }
            }
            item {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    DiscoveryChannel.entries.forEachIndexed { index, channel ->
                        SegmentedButton(selected = state.channel == channel, onClick = { callbacks.onChannelChange(channel) },
                            shape = SegmentedButtonDefaults.itemShape(index, DiscoveryChannel.entries.size),
                            modifier = Modifier.heightIn(min = 48.dp), icon = {}, label = { Text(channel.label) })
                    }
                }
            }
            val activeFilters = DiscoveryFilterSummary.summary(state.filters)
            if (activeFilters.isNotBlank()) item {
                Text(activeFilters, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }
            item { LoadStatus(state.load, callbacks.onRefresh) }
            if (state.load.loading && visible.isEmpty()) items(3) { RepositorySkeletonCard() }
            if (visible.isEmpty() && !state.load.loading) item {
                EmptyRepositoryState("暂无已加载的推荐", "试试其他关键词、快捷筛选或另一个频道。缓存为空不表示 GitHub 上没有匹配项目。")
            }
            items(visible, key = { "${it.repository.id}:${it.repository.fullName}" }) { card ->
                RepositoryCard(card, callbacks.cards, showDismiss = true)
            }
            if (state.load.hasMore || state.load.loadingMore) item { PageFooter(state.load, callbacks.onLoadMore) }
        }
    }
}

/** Loading placeholder so switching collections does not flash an empty screen. */
@Composable
private fun RepositorySkeletonCard() {
    val bar = MaterialTheme.colorScheme.surfaceContainerHighest
    Surface(shape = UiDesign.shape, color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Box(Modifier.fillMaxWidth(0.55f).height(18.dp).background(bar, UiDesign.shape))
            Box(Modifier.fillMaxWidth(0.9f).height(13.dp).background(bar, UiDesign.shape))
            Box(Modifier.fillMaxWidth(0.7f).height(13.dp).background(bar, UiDesign.shape))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MyRepositoriesScreen(state: MyRepositoriesUiState, callbacks: MyRepositoriesCallbacks, modifier: Modifier = Modifier) {
    val visible = state.items.distinctBy { "${it.repository.id}:${it.repository.fullName}" }.filter { item ->
        val query = state.query.trim()
        (query.isEmpty() || item.repository.fullName.contains(query, true) ||
            item.repository.description.orEmpty().contains(query, true) || item.decoration.note.contains(query, true)) &&
            (state.selectedGroup == null || item.decoration.group == state.selectedGroup) &&
            (!state.pinnedOnly || item.decoration.pinned) && (!state.notesOnly || item.decoration.note.isNotBlank())
    }.sortedByDescending { it.decoration.pinned }
    val groups = state.groups.distinct().filter { it.isNotBlank() }
    val activeCount = (if (state.selectedGroup != null) 1 else 0) + (if (state.pinnedOnly) 1 else 0) + (if (state.notesOnly) 1 else 0)
    var filterMenu by remember { mutableStateOf(false) }
    PullToRefreshBox(
        isRefreshing = state.load.loading,
        onRefresh = { callbacks.onRefresh() },
        modifier = modifier.fillMaxSize(),
    ) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(UiDesign.cardGap)) {
            item {
                Column(Modifier.padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("我的仓库", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                    Text("查看并整理自有、Fork 和 Star 仓库。", style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item {
                OutlinedTextField(state.query, callbacks.onQueryChange, Modifier.fillMaxWidth(), singleLine = true,
                    placeholder = { Text("搜索仓库、描述或备注…") }, leadingIcon = { Icon(Icons.Outlined.Search, null, Modifier.size(20.dp)) },
                    shape = UiDesign.shape, textStyle = MaterialTheme.typography.bodyMedium,
                    colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        unfocusedBorderColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        focusedBorderColor = MaterialTheme.colorScheme.primary))
            }
            item {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) { RepositoryCollection.entries.forEachIndexed { index, collection ->
                    SegmentedButton(state.collection == collection, { callbacks.onCollectionChange(collection) },
                        shape = SegmentedButtonDefaults.itemShape(index, RepositoryCollection.entries.size),
                        modifier = Modifier.heightIn(min = 48.dp), icon = {}, label = { Text(collection.label) })
                } }
            }
            item {
                Column {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("${state.items.size} 个已加载 · 当前 ${visible.size} 个", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Box {
                        IconButton({ filterMenu = true }) {
                            Icon(Icons.Outlined.Tune, if (activeCount == 0) "筛选与分组" else "筛选与分组，已启用 $activeCount 项",
                                tint = if (activeCount == 0) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary)
                        }
                        DropdownMenu(filterMenu, { filterMenu = false }) {
                            DropdownMenuItem(text = { Text("所有分组") }, onClick = { filterMenu = false; callbacks.onGroupChange(null) },
                                trailingIcon = { if (state.selectedGroup == null) Icon(Icons.Outlined.Check, null) })
                            DropdownMenuItem(text = { Text("未分组") }, onClick = { filterMenu = false; callbacks.onGroupChange("") },
                                trailingIcon = { if (state.selectedGroup == "") Icon(Icons.Outlined.Check, null) })
                            groups.forEach { group ->
                                DropdownMenuItem(text = { Text(group) }, onClick = { filterMenu = false; callbacks.onGroupChange(group) },
                                    trailingIcon = { if (state.selectedGroup == group) Icon(Icons.Outlined.Check, null) })
                            }
                            Spacer(Modifier.height(UiDesign.medium))
                            DropdownMenuItem(text = { Text("仅置顶") }, onClick = { filterMenu = false; callbacks.onPinnedOnlyChange(!state.pinnedOnly) },
                                trailingIcon = { if (state.pinnedOnly) Icon(Icons.Outlined.Check, null) })
                            DropdownMenuItem(text = { Text("有备注") }, onClick = { filterMenu = false; callbacks.onNotesOnlyChange(!state.notesOnly) },
                                trailingIcon = { if (state.notesOnly) Icon(Icons.Outlined.Check, null) })
                            Spacer(Modifier.height(UiDesign.medium))
                            DropdownMenuItem(text = { Text(if (state.selectionMode) "退出批量选择" else "批量整理") },
                                onClick = { filterMenu = false; callbacks.onSelectionModeChange(!state.selectionMode) })
                            DropdownMenuItem(text = { Text("刷新列表") }, onClick = { filterMenu = false; callbacks.onRefresh() })
                        }
                    }
                }
                }
            }
            if (state.selectionMode) item {
                RepositorySection {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("已选 ${state.selectedIds.size} 项", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                        UiSecondaryButton({ callbacks.onSelectionModeChange(false) }) { Text("退出选择") }
                    }
                    Text("仅影响明确选中的已加载仓库，不修改 GitHub 数据。", style = MaterialTheme.typography.bodySmall)
                    ChipRow {
                        UiSecondaryButton({ visible.forEach { callbacks.onSelectionChange(it.repository.id, true) } }) { Text("全选当前") }
                        UiSecondaryButton({ visible.forEach { callbacks.onSelectionChange(it.repository.id, false) } }) { Text("清空") }
                        UiSecondaryButton({ callbacks.onBatchOrganize(state.selectedIds) }, enabled = state.selectedIds.isNotEmpty()) {
                            Text("整理 ${state.selectedIds.size} 项")
                        }
                    }
                }
            }
            item { LoadStatus(state.load, callbacks.onRefresh) }
            if (state.load.loading && visible.isEmpty()) items(3) { RepositorySkeletonCard() }
            if (visible.isEmpty() && !state.load.loading) item {
                EmptyRepositoryState(
                    when {
                        state.collection == RepositoryCollection.STARRED -> "还没有已加载的 Star"
                        state.collection == RepositoryCollection.FORKS -> "还没有已加载的 Fork"
                        else -> "当前筛选下暂无已加载仓库"
                    },
                    "切换分类、清除筛选或继续加载。页面不显示演示仓库。",
                )
            }
            items(visible, key = { "${it.repository.id}:${it.repository.fullName}" }) { card ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (state.selectionMode) Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(card.repository.id in state.selectedIds, { callbacks.onSelectionChange(card.repository.id, it) })
                        Text("选择 ${card.repository.fullName}", style = MaterialTheme.typography.bodySmall)
                    }
                    RepositoryCard(card, callbacks.cards, showDismiss = false)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                        IconButton({ callbacks.onOrganize(card) }) { Icon(Icons.Outlined.EditNote, "分组或备注 ${card.repository.fullName}") }
                        IconButton({ callbacks.onPin(card.repository, !card.decoration.pinned) }) {
                            Icon(Icons.Outlined.PushPin, if (card.decoration.pinned) "取消置顶" else "置顶",
                                tint = if (card.decoration.pinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            if (state.load.hasMore || state.load.loadingMore) item { PageFooter(state.load, callbacks.onLoadMore) }
        }
    }
}

@Composable
fun RepositoryDetailScreen(state: RepositoryDetailUiState, callbacks: RepositoryDetailCallbacks, modifier: Modifier = Modifier) {
    val repo = state.repository
    Column(modifier.fillMaxSize()) {
    if (repo != null) ScrollableTabRow(selectedTabIndex = RepositoryDetailTab.entries.indexOf(state.selectedTab),
        edgePadding = 12.dp, divider = {}, containerColor = MaterialTheme.colorScheme.background) {
        RepositoryDetailTab.entries.forEach { tab -> Tab(state.selectedTab == tab, { callbacks.onTabChange(tab) }, text = { Text(tab.label, maxLines = 1) }) }
    }
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(UiDesign.cardGap)) {
        item {
            repo?.let {
                Surface(shape = UiDesign.shape, color = MaterialTheme.colorScheme.surfaceContainerLowest) {
                    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(if (it.fork) Icons.Outlined.CallSplit else Icons.Outlined.FolderOpen, null, tint = MaterialTheme.colorScheme.primary)
                        Column(Modifier.weight(1f)) {
                            Text(it.name, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(it.fullName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("当前 ${state.selectedBranch ?: it.defaultBranch} · 默认 ${it.defaultBranch}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (it.isPrivate) Icon(Icons.Outlined.Lock, "私有仓库", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        item { LoadStatus(state.load, callbacks.onRefresh) }
        if (repo == null) {
            if (!state.load.loading) item { EmptyRepositoryState("尚未加载仓库", "登录或选择仓库后由宿主获取真实信息。") }
        } else {
            item {
                RepositoryActionRow(repo, state.starred, (state.busy || state.operationUnknown), callbacks.onStar, callbacks.onFork, callbacks.onAgent,
                    showProgress = state.busy)
            }
            state.operationMessage?.takeIf { it.isNotBlank() }?.let { message -> item {
                StatusCard(if (state.operationUnknown) "结果尚未确认" else "操作状态", message,
                    warning = state.operationUnknown)
            } }
            if (state.operationUnknown) item {
                Text("写入可能已经生效。请由宿主通过读取核对结果，不要自动重试，也不要假定已回滚。",
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            when (state.selectedTab) {
                RepositoryDetailTab.OVERVIEW -> item { RepositoryOverview(repo, state, callbacks) }
                RepositoryDetailTab.README -> {
                    item { LoadStatus(state.readmeLoad, callbacks.onRetryTab) }
                    val readme = state.readme
                    if (readme == null && !state.readmeLoad.loading) item { EmptyRepositoryState("没有已加载的 README", "仓库可能没有 README，或当前读取尚未完成。可刷新重试。") }
                    readme?.let { item { ReadmeContent(it, callbacks.onOpenHttps) } }
                }
                RepositoryDetailTab.CODE -> {
                    item { BranchSummary(repo, state.selectedBranch, { callbacks.onTabChange(RepositoryDetailTab.HISTORY) }) }
                    item { RepositoryBreadcrumb(state.directoryPath, callbacks.onNavigatePath) }
                    item { LoadStatus(state.codeLoad, callbacks.onRetryTab) }
                    state.file?.let { file -> item { RepositoryFileContent(file, repo, (state.busy || state.operationUnknown), callbacks.onEditFile) } }
                    if (state.file == null) {
                        val entries = state.contents.distinctBy { it.path }.sortedWith(compareBy<GithubContent> { it.type != "dir" }.thenBy { it.name.lowercase() })
                        if (entries.isEmpty() && !state.codeLoad.loading) item { EmptyRepositoryState("当前目录没有已加载内容", "刷新后查看当前分支中的文件。") }
                        items(entries, key = { it.path }) { entry -> ContentEntry(entry) { callbacks.onOpenContent(entry) } }
                    }
                    if (state.codeLoad.hasMore) item { Text("目录内容仍有未加载部分，请由宿主继续读取。", style = MaterialTheme.typography.bodySmall) }
                }
                RepositoryDetailTab.HISTORY -> {
                    item { BranchSummary(repo, state.selectedBranch, null) }
                    item {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("分支", style = MaterialTheme.typography.titleMedium)
                            UiSecondaryButton(callbacks.onCreateBranch, enabled = repo.permissions?.push == true && !(state.busy || state.operationUnknown) && !repo.archived) {
                                Icon(Icons.Outlined.Add, null, Modifier.size(18.dp)); Text(" 创建分支")
                            }
                        }
                        LoadStatus(state.branchLoad, callbacks.onRetryTab)
                    }
                    items(state.branches.distinctBy { it.name }, key = { it.name }) { branch -> BranchEntry(branch, state.selectedBranch ?: repo.defaultBranch) { callbacks.onSelectBranch(branch.name) } }
                    if (state.branchLoad.hasMore || state.branchLoad.loadingMore) item { PageFooter(state.branchLoad, callbacks.onLoadMoreBranches) }
                    if (state.branches.isEmpty() && !state.branchLoad.loading) item { Text("尚无已加载分支。", style = MaterialTheme.typography.bodyMedium) }
                    item { Text("提交历史", style = MaterialTheme.typography.titleMedium); LoadStatus(state.commitLoad, callbacks.onRetryTab) }
                    items(state.commits.distinctBy { it.sha }, key = { it.sha }) { commit -> CommitEntry(commit, callbacks.onOpenHttps, callbacks.onOpenCommit) }
                    if (state.commits.isEmpty() && !state.commitLoad.loading) item { Text("当前分支尚无已加载提交。", style = MaterialTheme.typography.bodyMedium) }
                    item { PageFooter(state.commitLoad, callbacks.onLoadMoreCommits) }
                }
                RepositoryDetailTab.ACTIONS -> {
                    item { BranchSummary(repo, state.selectedBranch, { callbacks.onTabChange(RepositoryDetailTab.HISTORY) }) }
                    item { LoadStatus(state.actionsLoad, callbacks.onRetryTab) }
                    item { Text("工作流", style = MaterialTheme.typography.titleMedium) }
                    items(state.workflows.distinctBy { it.id }, key = { "workflow:${it.id}" }) { workflow -> WorkflowEntry(workflow, repo, state, callbacks) }
                    if (state.workflows.isEmpty() && !state.actionsLoad.loading) item { Text("暂无已加载工作流。", style = MaterialTheme.typography.bodyMedium) }
                    item { Text("运行记录", style = MaterialTheme.typography.titleMedium) }
                    items(state.runs.distinctBy { it.id }, key = { "run:${it.id}" }) { run -> WorkflowRunEntry(run, repo, (state.busy || state.operationUnknown), callbacks) }
                    if (state.runs.isEmpty() && !state.actionsLoad.loading) item { Text("暂无已加载运行记录。", style = MaterialTheme.typography.bodyMedium) }
                    item { PageFooter(state.actionsLoad, callbacks.onLoadMoreRuns) }
                    item { Text("重跑、取消和手动触发均由宿主校验范围并确认；点击按钮不表示操作已完成。",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
        }
    }
    }
}

@Composable
private fun RepositorySection(content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = UiDesign.shape, color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

@Composable
private fun ChipRow(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

@Composable
private fun LoadStatus(load: RepositoryLoadUi, retry: () -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (load.loading) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(if (load.fromCache) "显示缓存，正在刷新…" else "正在获取真实数据…", style = MaterialTheme.typography.bodySmall)
        }
        if (load.fromCache || load.fetchedAtLabel != null || load.pageLabel != null) {
            Text(listOfNotNull(if (load.fromCache) "缓存快照" else null, load.fetchedAtLabel?.let { "获取时间：$it" }, load.pageLabel).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (load.incompleteResults) Text("GitHub 返回部分检索结果；当前列表不是完整匹配集。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
        load.error?.takeIf { it.isNotBlank() }?.let { error ->
            Surface(color = MaterialTheme.colorScheme.errorContainer, shape = UiDesign.shape) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(error, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
                    UiSecondaryButton(retry, enabled = !load.loading) { Text("重试") }
                }
            }
        }
    }
}

@Composable
private fun PageFooter(load: RepositoryLoadUi, onLoadMore: () -> Unit) {
    if (load.hasMore || load.loadingMore) {
        UiSecondaryButton(onLoadMore, Modifier.fillMaxWidth(), enabled = !load.loading && !load.loadingMore) {
            if (load.loadingMore) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)) }
            Text(if (load.loadingMore) "正在加载下一页…" else "加载更多")
        }
    }
}

@Composable
private fun EmptyRepositoryState(title: String, body: String) {
    Card(shape = UiDesign.shape, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun RepositoryCard(card: RepositoryCardUi, callbacks: RepositoryCardCallbacks, showDismiss: Boolean) {
    val repo = card.repository
    var showActions by remember(repo.id) { mutableStateOf(false) }
    val meta = listOfNotNull(
        "★ ${compactCount(repo.stargazersCount)}",
        "Fork ${compactCount(repo.forksCount)}",
        repo.language?.takeIf { it.isNotBlank() },
        repo.pushedAt?.takeIf { it.isNotBlank() }?.let { "更新 ${it.substringBefore('T')}" },
    ).joinToString(" · ")
    val extra = listOfNotNull(
        card.decoration.group.takeIf { it.isNotBlank() }?.let { "分组：$it" },
        card.decoration.pinned.takeIf { it }?.let { "已置顶" },
        card.decoration.note.takeIf { it.isNotBlank() }?.let { it },
    ).joinToString(" · ")
    Card(Modifier.fillMaxWidth(), shape = UiDesign.shape,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        colors = CardDefaults.cardColors(containerColor = if (showDismiss) MaterialTheme.colorScheme.surfaceContainerLow else MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).clickable { callbacks.onOpen(repo) }
                    .semantics { contentDescription = "打开仓库 ${repo.fullName}" }.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                        Icon(if (repo.fork) Icons.Outlined.CallSplit else Icons.Outlined.FolderOpen, null,
                            Modifier.padding(10.dp).size(20.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(repo.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(repo.owner.login, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (repo.isPrivate) Icon(Icons.Outlined.Lock, "私有仓库", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (repo.archived) Icon(Icons.Outlined.Archive, "已归档", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (card.busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Box {
                    IconButton({ showActions = true }, enabled = !card.busy) {
                        Icon(Icons.Outlined.MoreHoriz, "项目操作 ${repo.fullName}", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    DropdownMenu(showActions, { showActions = false }) {
                        DropdownMenuItem(text = { Text("查看项目") }, onClick = { showActions = false; callbacks.onOpen(repo) })
                        DropdownMenuItem(text = { Text(when(card.starred) { true -> "取消 Star"; false -> "Star"; null -> "Star（状态未确认）" }) },
                            enabled = !card.busy, onClick = { showActions = false; callbacks.onStar(repo) })
                        DropdownMenuItem(text = { Text("Fork") }, enabled = !card.busy, onClick = { showActions = false; callbacks.onFork(repo) })
                        DropdownMenuItem(text = { Text("交给助手") }, enabled = !card.busy, onClick = { showActions = false; callbacks.onAgent(repo) })
                        if (showDismiss) DropdownMenuItem(text = { Text("不再推荐") }, enabled = !card.busy,
                            onClick = { showActions = false; callbacks.onDismiss(repo) })
                    }
                }
            }
            Column(Modifier.fillMaxWidth().clickable { callbacks.onOpen(repo) }.padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                repo.description?.takeIf(String::isNotBlank)?.let { description ->
                    Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (repo.topics.isNotEmpty()) ChipRow {
                    repo.topics.take(3).forEach { topic ->
                        Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                            Text(topic, Modifier.padding(horizontal = 8.dp, vertical = 4.dp), style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                if (extra.isNotBlank()) Text(extra, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (card.reason.isNotBlank()) Text(card.reason, style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(meta, Modifier.weight(1f), style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Icon(Icons.AutoMirrored.Outlined.ArrowForward, null, Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** 1234 -> 1.2k; keeps long counters from pushing the metadata line off screen. */
internal fun compactCount(value: Int): String = when {
    value < 1_000 -> value.toString()
    value < 1_000_000 -> {
        val tenths = Math.round(value / 100.0).toLong()
        if (tenths % 10 == 0L) "${tenths / 10}k" else "${tenths / 10}.${tenths % 10}k"
    }
    else -> {
        val tenths = Math.round(value / 100_000.0).toLong()
        if (tenths % 10 == 0L) "${tenths / 10}m" else "${tenths / 10}.${tenths % 10}m"
    }
}

@Composable
private fun RepositoryMetadata(repo: GithubRepository) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ChipRow {
            MetadataPill("★ ${repo.stargazersCount}")
            MetadataPill("Fork ${repo.forksCount}")
            repo.language?.takeIf { it.isNotBlank() }?.let { MetadataPill(it) }
            if (repo.isPrivate) MetadataPill("私有")
            if (repo.fork) MetadataPill("Fork 仓库")
            if (repo.archived) MetadataPill("已归档")
        }
        val details = listOfNotNull(repo.pushedAt?.takeIf { it.isNotBlank() }?.let { "推送 ${it.substringBefore('T')}" },
            repo.license?.let { it.spdxId?.takeIf { id -> id.isNotBlank() && id != "NOASSERTION" } ?: it.name.takeIf(String::isNotBlank) })
        if (details.isNotEmpty()) Text(details.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (repo.topics.isNotEmpty()) ChipRow { repo.topics.forEach { MetadataPill(it) } }
    }
}

@Composable
private fun MetadataPill(text: String) {
    Surface(shape = UiDesign.shape, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Text(text, Modifier.padding(horizontal = 9.dp, vertical = 4.dp), style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun RepositoryActionRow(repo: GithubRepository, starred: Boolean?, busy: Boolean,
    onStar: (GithubRepository) -> Unit, onFork: (GithubRepository) -> Unit, onAgent: (GithubRepository) -> Unit,
    showProgress: Boolean = busy) {
    ChipRow {
        UiSecondaryButton({ onStar(repo) }, enabled = !busy) {
            Icon(if (starred == true) Icons.Outlined.Star else Icons.Outlined.StarBorder, null, Modifier.size(18.dp))
            Spacer(Modifier.width(5.dp)); Text(when (starred) { true -> "已 Star"; false -> "Star"; null -> "Star · 未确认" })
        }
        UiSecondaryButton({ onFork(repo) }, enabled = !busy) { Icon(Icons.Outlined.CallSplit, null, Modifier.size(18.dp)); Text(" Fork") }
        UiSecondaryButton({ onAgent(repo) }, enabled = !busy) { Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(18.dp)); Text(" Agent") }
        if (showProgress) CircularProgressIndicator(Modifier.size(20.dp).align(Alignment.CenterVertically), strokeWidth = 2.dp)
    }
}

@Composable
private fun StatusCard(title: String, message: String, warning: Boolean = false) {
    Surface(shape = UiDesign.shape, color = if (warning) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(message, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun RepositoryOverview(repo: GithubRepository, state: RepositoryDetailUiState, callbacks: RepositoryDetailCallbacks) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        RepositorySection {
            Text("项目资料", style = MaterialTheme.typography.titleMedium)
            Text(repo.description?.takeIf(String::isNotBlank) ?: "这个仓库没有提供描述。", style = MaterialTheme.typography.bodyMedium)
            RepositoryMetadata(repo)
            Text("默认分支：${repo.defaultBranch}", style = MaterialTheme.typography.bodySmall)
            repo.parent?.let { parent -> Text("Fork 来源：${parent.fullName}", style = MaterialTheme.typography.bodySmall) }
            repo.updatedAt?.let { Text("元数据更新：$it", style = MaterialTheme.typography.bodySmall) }
            ChipRow {
                repo.htmlUrl?.takeIf(::repositoryHttpsLink)?.let { url -> UiSecondaryButton({ callbacks.onOpenHttps(url) }) { Text("在 GitHub 打开"); Icon(Icons.AutoMirrored.Outlined.OpenInNew, null, Modifier.size(16.dp)) } }
                repo.homepage?.takeIf(::repositoryHttpsLink)?.let { url -> UiSecondaryButton({ callbacks.onOpenHttps(url) }) { Text("项目主页（HTTPS）") } }
            }
        }
        RepositorySection {
            Text("README", style = MaterialTheme.typography.titleMedium)
            val readme = state.readme
            if (readme != null && !readme.binary) {
                val preview = readme.text.take(4000)
                if (preview.isNotBlank()) MarkdownContent(preview, callbacks.onOpenHttps)
                if (readme.text.length > preview.length || readme.truncated) Text("以上为已加载 README 的局部预览。", style = MaterialTheme.typography.bodySmall)
            } else Text(if (state.readmeLoad.loading) "README 正在读取…" else "README 尚未加载。", style = MaterialTheme.typography.bodySmall)
            UiSecondaryButton({ callbacks.onTabChange(RepositoryDetailTab.README) }) { Text("打开 README") }
        }
        RepositorySection {
            Text("仓库管理", style = MaterialTheme.typography.titleMedium)
            if (repo.permissions == null) Text("写入 / 管理权限尚未加载，管理操作暂不可用。", style = MaterialTheme.typography.bodySmall)
            ChipRow {
                UiSecondaryButton({ callbacks.onSettings(repo) }, enabled = repo.permissions?.admin == true && !(state.busy || state.operationUnknown)) { Icon(Icons.Outlined.Settings, null, Modifier.size(18.dp)); Text(" 设置") }
                UiSecondaryButton({ callbacks.onEditTopics(repo) }, enabled = repo.permissions?.push == true && !(state.busy || state.operationUnknown) && !repo.archived) { Text("编辑 Topics") }
            }
            ChipRow {
                UiSecondaryButton({ callbacks.onChangeVisibility(repo) }, enabled = repo.permissions?.admin == true && !(state.busy || state.operationUnknown) && !repo.archived) { Text("更改可见性") }
                UiSecondaryButton({ callbacks.onArchive(repo, !repo.archived) }, enabled = repo.permissions?.admin == true && !(state.busy || state.operationUnknown)) { Text(if (repo.archived) "取消归档" else "归档仓库") }
            }
            Text("这些按钮只提交请求，修改范围与确认由宿主处理。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ReadmeContent(file: RepositoryTextUi, onOpenHttps: (String) -> Unit) {
    RepositorySection {
        Text(file.path, style = MaterialTheme.typography.titleSmall)
        if (file.truncated) StatusCard("部分内容", "README 已被宿主截断，当前不是完整文件。", warning = true)
        if (file.binary) StatusCard("非文本内容", "不将二进制文件当成 Markdown 渲染。")
        else if (file.text.isBlank()) Text("已加载的 README 内容为空。", style = MaterialTheme.typography.bodyMedium)
        else MarkdownContent(file.text, onOpenHttps)
    }
}

@Composable
private fun BranchSummary(repo: GithubRepository, selected: String?, onChoose: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.AccountTree, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
        Text(if (selected == null) "默认分支：${repo.defaultBranch}" else "分支：$selected", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        onChoose?.let { UiSecondaryButton(it) { Text("选择分支") } }
    }
}

@Composable
private fun RepositoryBreadcrumb(path: String, onNavigate: (String) -> Unit) {
    ChipRow {
        UiSecondaryButton({ onNavigate("") }) { Text("根目录") }
        val segments = path.split('/').filter { it.isNotBlank() }
        segments.forEachIndexed { index, segment ->
            Text("/", Modifier.align(Alignment.CenterVertically), color = MaterialTheme.colorScheme.onSurfaceVariant)
            UiSecondaryButton({ onNavigate(segments.take(index + 1).joinToString("/")) }) { Text(segment) }
        }
    }
}

@Composable
private fun ContentEntry(entry: GithubContent, onClick: () -> Unit) {
    Surface(Modifier.fillMaxWidth().clickable(onClick = onClick).semantics { contentDescription = "打开${if (entry.type == "dir") "目录" else "文件"} ${entry.path}" },
        shape = UiDesign.shape, color = MaterialTheme.colorScheme.surface) {
        Row(Modifier.heightIn(min = 56.dp).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (entry.type == "dir") Icons.Outlined.Folder else Icons.Outlined.Description, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) { Text(entry.name, style = MaterialTheme.typography.bodyLarge); Text(entry.type, style = MaterialTheme.typography.labelSmall) }
            if (entry.type != "dir") Text("${entry.size} B", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun RepositoryFileContent(file: RepositoryTextUi, repo: GithubRepository, busy: Boolean, onEdit: (RepositoryTextUi) -> Unit) {
    RepositorySection {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(file.path, style = MaterialTheme.typography.titleMedium)
                file.sha?.let { Text("SHA ${it.take(12)}", style = MaterialTheme.typography.labelSmall) }
            }
            UiSecondaryButton({ onEdit(file) }, enabled = repo.permissions?.push == true && !repo.archived && !busy &&
                !file.binary && !file.truncated && file.sha != null) { Icon(Icons.Outlined.Edit, null, Modifier.size(18.dp)); Text(" 编辑") }
        }
        if (file.binary) StatusCard("二进制文件", "当前内容不支持安全文本预览或编辑。")
        else {
            if (file.truncated) StatusCard("内容已截断", "编辑需要宿主重新获取完整文件及原始 SHA。", warning = true)
            val preview = boundedNativeText(file.text)
            if (preview.truncated) Text("预览限制为 30,000 字符 / 600 原始行；完整内容仍由宿主持有。", style = MaterialTheme.typography.bodySmall)
            Text("长行自动换行，超长视觉预览以省略号标记。", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Surface(shape = UiDesign.shape, color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                SelectionContainer {
                    Text(preview.text, Modifier.fillMaxWidth().padding(16.dp), maxLines = 600, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
                }
            }
        }
    }
}

@Composable
private fun BranchEntry(branch: GithubBranch, selected: String, onSelect: () -> Unit) {
    Surface(shape = UiDesign.shape, color = if (branch.name == selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(onClick = onSelect).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.AccountTree, null, Modifier.size(20.dp)); Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) { Text(branch.name, fontWeight = if (branch.name == selected) FontWeight.Bold else FontWeight.Normal); Text(branch.commit.sha.take(12), style = MaterialTheme.typography.labelSmall) }
            if (branch.protected) Icon(Icons.Outlined.Lock, "受保护分支")
            if (branch.name == selected) Icon(Icons.Outlined.Check, "当前分支")
        }
    }
}

@Composable
private fun CommitEntry(commit: GithubCommit, onOpenHttps: (String) -> Unit, onOpenCommit: (GithubCommit) -> Unit) {
    Card(shape = UiDesign.shape, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(commit.commit.message.lineSequence().firstOrNull()?.takeIf(String::isNotBlank) ?: "未提供提交说明", style = MaterialTheme.typography.titleSmall)
            Text(listOfNotNull(commit.sha.take(12), commit.commit.author?.name, commit.commit.author?.date).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            ChipRow {
                UiSecondaryButton({ onOpenCommit(commit) }) { Text("查看文件 Diff") }
                commit.htmlUrl?.takeIf(::repositoryHttpsLink)?.let { url -> UiSecondaryButton({ onOpenHttps(url) }) { Text("查看提交"); Icon(Icons.AutoMirrored.Outlined.OpenInNew, null, Modifier.size(16.dp)) } }
            }
        }
    }
}

@Composable
private fun WorkflowEntry(workflow: GithubWorkflow, repo: GithubRepository, state: RepositoryDetailUiState, callbacks: RepositoryDetailCallbacks) {
    Card(shape = UiDesign.shape, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(workflow.name.ifBlank { workflow.path }, style = MaterialTheme.typography.titleSmall)
            Text("${workflow.path} · ${workflow.state.ifBlank { "状态未提供" }}", style = MaterialTheme.typography.bodySmall)
            UiSecondaryButton({ callbacks.onDispatchWorkflow(workflow, state.selectedBranch ?: repo.defaultBranch) },
                enabled = repo.permissions?.push == true && !repo.archived && !(state.busy || state.operationUnknown) && workflow.state == "active") {
                Icon(Icons.Outlined.PlayArrow, null, Modifier.size(18.dp)); Text(" 手动触发 / 填写参数")
            }
        }
    }
}

@Composable
private fun WorkflowRunEntry(run: GithubWorkflowRun, repo: GithubRepository, busy: Boolean, callbacks: RepositoryDetailCallbacks) {
    val canWrite = repo.permissions?.push == true && !repo.archived && !busy
    val cancellable = run.status in setOf("queued", "in_progress", "waiting", "pending", "requested")
    Card(shape = UiDesign.shape, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(run.name?.takeIf(String::isNotBlank) ?: "运行 #${run.runNumber}", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                MetadataPill(run.conclusion ?: run.status.ifBlank { "状态未提供" })
            }
            Text(listOfNotNull(run.headBranch, run.headSha.take(12).takeIf(String::isNotBlank), run.event.takeIf(String::isNotBlank), run.createdAt).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            ChipRow {
                run.htmlUrl?.takeIf(::repositoryHttpsLink)?.let { url -> UiSecondaryButton({ callbacks.onOpenHttps(url) }) { Text("查看运行") } }
                UiSecondaryButton({ callbacks.onOpenRun(run) }) { Text("步骤 / 原始日志") }
            }
            ChipRow {
                UiSecondaryButton({ callbacks.onRerunRun(run) }, enabled = canWrite && run.status == "completed") { Icon(Icons.Outlined.Refresh, null, Modifier.size(18.dp)); Text(" 重跑") }
                UiSecondaryButton({ callbacks.onCancelRun(run) }, enabled = canWrite && cancellable) { Icon(Icons.Outlined.Stop, null, Modifier.size(18.dp)); Text(" 取消") }
            }
        }
    }
}

private fun repositoryHttpsLink(value: String): Boolean = try {
    val uri = URI(value)
    value.length <= 4096 && value.none { Character.isISOControl(it) } && uri.scheme.equals("https", true) &&
        !uri.host.isNullOrBlank() && uri.userInfo == null
} catch (_: Exception) { false }
