package dev.openworkbench.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.openworkbench.core.discovery.SearchFilters
import dev.openworkbench.core.discovery.SearchSort
import dev.openworkbench.core.github.GithubRepositoryUpdate
import kotlinx.serialization.json.*
import java.util.UUID

@Composable
fun WorkbenchDialogs(c: WorkbenchController, state: WorkbenchState, dialog: WorkbenchDialog) {
    fun checked(action: () -> Unit) { try { action() } catch (error: Exception) { c.notify(WorkbenchController.friendly(error)) } }
    when (dialog) {
        is WorkbenchDialog.Confirm -> AlertDialog(onDismissRequest = c::closeDialog, title = { Text(dialog.title) }, text = { SelectionContainer { Text(dialog.detail, Modifier.heightIn(max = 430.dp).verticalScroll(rememberScrollState())) } }, confirmButton = { UiPrimaryButton({ c.confirm(dialog) }) { Text("确认这次操作") } }, dismissButton = { UiSecondaryButton(c::closeDialog) { Text("取消") } })
        is WorkbenchDialog.LocalCleanup -> {
            var options by remember { mutableStateOf(LocalCleanupOptions()) }
            FormDialog(c, "清理本机已结束记录", {
                Text("只清理你勾选的已结束记录；运行中、未知、待授权内容保留。操作 ID 和远端结果证据不删除。", style = MaterialTheme.typography.bodySmall)
                Row { Checkbox(options.clearFinishedTasks, { options = options.copy(clearFinishedTasks = it) }); Text("已结束任务条目", Modifier.padding(top = 16.dp)) }
                Row { Checkbox(options.clearRuntimeResults, { options = options.copy(clearRuntimeResults = it) }); Text("已结束的本地运行结果", Modifier.padding(top = 16.dp)) }
                Row { Checkbox(options.clearDeliveredDrafts, { options = options.copy(clearDeliveredDrafts = it) }); Text("已推送 / PR 草稿", Modifier.padding(top = 16.dp)) }
                Row { Checkbox(options.archiveFinishedOperationPayloads, { options = options.copy(archiveFinishedOperationPayloads = it) }); Text("归档已结束操作的完整内容", Modifier.padding(top = 16.dp)) }
                Row { Checkbox(options.clearClosedApprovals, { options = options.copy(clearClosedApprovals = it) }); Text("已关闭的审批记录", Modifier.padding(top = 16.dp)) }
                Text("下一步显示准确数量、预览指纹和序列化大小估计；确认前不改数据。清理本机不撤销 GitHub 操作或模型已收到的数据。", style = MaterialTheme.typography.bodySmall)
            }) { c.requestLocalCleanup(options) }
        }
        is WorkbenchDialog.DeepSearchReview -> DeepSearchReview(c, dialog)
        is WorkbenchDialog.Context -> {
            var query by remember(dialog) { mutableStateOf("") }
            val repositories = state.stored.cachedRepositories.distinctBy { it.repository.id }.filter {
                query.isBlank() || it.repository.fullName.contains(query.trim(), ignoreCase = true)
            }
            AlertDialog(onDismissRequest = c::closeDialog, title = { Text("仓库上下文 · 可选") }, text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("不选仓库也可以聊天；以下仅为已加载缓存。选择私有仓库不等于授权把代码发给模型。", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("查找已加载仓库") })
                    LazyColumn(Modifier.heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(UiDesign.cardGap)) {
                        if (repositories.isEmpty()) item { Text("暂无匹配的已加载仓库", style = MaterialTheme.typography.bodySmall) }
                        items(repositories, key = { it.repository.id }) { cached ->
                            OutlinedCard(onClick = { c.setContext(cached.repository) }, modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(16.dp)) {
                                    Text(cached.repository.fullName, style = MaterialTheme.typography.titleSmall)
                                    Text(if (cached.repository.isPrivate) "私有 · 首次分析需授权" else "公开", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            }, confirmButton = { UiSecondaryButton({ c.setContext(null) }) { Text("不选仓库") } }, dismissButton = { UiSecondaryButton(c::closeDialog) { Text("取消") } })
        }
        is WorkbenchDialog.Fork -> {
            var name by remember(dialog) { mutableStateOf(dialog.repo.name) }
            var defaultOnly by remember(dialog) { mutableStateOf(true) }
            FormDialog(c, "Fork 到我的账号", {
                Text("来源：${dialog.repo.fullName}\n目标账号：${state.account?.login ?: "未连接"}")
                OutlinedTextField(name, { name = it }, label = { Text("仓库名称") }, singleLine = true)
                Row { Checkbox(defaultOnly, { defaultOnly = it }); Text("只复制默认分支", Modifier.padding(top = 16.dp)) }
                Text("创建是异步的，确认目标仓库可用才提示完成。完成后留在原页。", style = MaterialTheme.typography.bodySmall)
            }) { checked { require(name.matches(Regex("[A-Za-z0-9._-]{1,100}")) && name !in setOf(".", "..")); c.createFork(dialog.repo, name, defaultOnly, dialog.epoch) } }
        }
        is WorkbenchDialog.Organize -> {
            val initial = state.stored.decorations[dialog.repo.id.toString()] ?: RepoDecoration()
            var group by remember(dialog) { mutableStateOf(initial.group) }; var note by remember(dialog) { mutableStateOf(initial.note) }; var pinned by remember(dialog) { mutableStateOf(initial.pinned) }
            FormDialog(c, "本地整理", { Text(dialog.repo.fullName); OutlinedTextField(group, { group = it }, label = { Text("分组，可留空") }); OutlinedTextField(note, { note = it }, label = { Text("备注") }); Row { Checkbox(pinned, { pinned = it }); Text("置顶", Modifier.padding(top = 16.dp)) }; Text("不修改 GitHub 仓库数据。", style = MaterialTheme.typography.bodySmall) }) { c.organize(dialog.repo, group, note, pinned) }
        }
        is WorkbenchDialog.BatchOrganize -> {
            var group by remember(dialog) { mutableStateOf("") }; var note by remember(dialog) { mutableStateOf("") }
            var changeGroup by remember(dialog) { mutableStateOf(true) }; var changeNote by remember(dialog) { mutableStateOf(false) }
            var changePin by remember(dialog) { mutableStateOf(false) }; var pinned by remember(dialog) { mutableStateOf(false) }
            FormDialog(c, "整理 ${dialog.ids.size} 个已选仓库", {
                Text("只更改勾选属性；其他属性与未选仓库保持不变，不调用 GitHub 写接口。", style = MaterialTheme.typography.bodySmall)
                Row { Checkbox(changeGroup, { changeGroup = it }); Text("替换分组", Modifier.padding(top = 16.dp)) }
                if (changeGroup) OutlinedTextField(group, { group = it }, label = { Text("分组，留空清空") })
                Row { Checkbox(changeNote, { changeNote = it }); Text("替换备注", Modifier.padding(top = 16.dp)) }
                if (changeNote) OutlinedTextField(note, { note = it }, label = { Text("统一备注") })
                Row { Checkbox(changePin, { changePin = it }); Text("统一置顶设置", Modifier.padding(top = 16.dp)) }
                if (changePin) Row { Checkbox(pinned, { pinned = it }); Text("置顶所选条目", Modifier.padding(top = 16.dp)) }
            }) { checked { c.batchOrganize(dialog.ids, if (changeGroup) group else null, if (changeNote) note else null, if (changePin) pinned else null) } }
        }
        is WorkbenchDialog.RepositorySettings -> {
            var name by remember(dialog) { mutableStateOf(dialog.repo.name) }; var description by remember(dialog) { mutableStateOf(dialog.repo.description.orEmpty()) }; var homepage by remember(dialog) { mutableStateOf(dialog.repo.homepage.orEmpty()) }
            FormDialog(c, "仓库资料", { Text(dialog.repo.fullName); OutlinedTextField(name, { name = it }, label = { Text("名称") }); OutlinedTextField(description, { description = it }, label = { Text("简介") }); OutlinedTextField(homepage, { homepage = it }, label = { Text("主页") }) }) {
                if (name == dialog.repo.name && description == dialog.repo.description.orEmpty() && homepage == dialog.repo.homepage.orEmpty()) { c.closeDialog(); c.notify("没有资料改动，未发出写入。") }
                else c.updateRepo(dialog.repo, GithubRepositoryUpdate(name = name.takeIf { it != dialog.repo.name }, description = description.takeIf { it != dialog.repo.description.orEmpty() }, homepage = homepage.takeIf { it != dialog.repo.homepage.orEmpty() }), dialog.epoch)
            }
        }
        is WorkbenchDialog.Topics -> {
            var topics by remember(dialog) { mutableStateOf(dialog.repo.topics.joinToString(", ")) }
            FormDialog(c, "替换 Topics", { Text(dialog.repo.fullName); OutlinedTextField(topics, { topics = it }, label = { Text("英文标签，用逗号分隔") }) }) { checked {
                val names = topics.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
                require(names.size <= 20 && names.all { it.matches(Regex("[a-z0-9][a-z0-9-]{0,49}")) }); c.saveTopics(dialog.repo, names, dialog.epoch)
            } }
        }
        is WorkbenchDialog.NewBranch -> {
            var branch by remember(dialog) { mutableStateOf("work/${UUID.randomUUID().toString().take(8)}") }
            FormDialog(c, "创建工作分支", { Text("${dialog.repo.fullName}\n来源分支：${dialog.baseBranch}"); OutlinedTextField(branch, { branch = it }, label = { Text("新分支名称") }) }) { checked { c.newBranch(dialog.repo, dialog.baseBranch, branch, dialog.epoch) } }
        }
        is WorkbenchDialog.EditFile -> {
            var text by remember(dialog) { mutableStateOf(dialog.file.text) }; var title by remember(dialog) { mutableStateOf("Update ${dialog.file.path}") }
            var create by remember(dialog) { mutableStateOf(true) }; var branch by remember(dialog) { mutableStateOf("work/edit-${UUID.randomUUID().toString().take(8)}") }
            FormDialog(c, "编辑文件并保存草稿", {
                Text("${dialog.repo.fullName}\n${dialog.file.path}\n原始读取分支：${dialog.branch}")
                OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().height(230.dp), label = { Text("完整 UTF-8 内容") })
                OutlinedTextField(title, { title = it }, label = { Text("提交说明") })
                Row { Checkbox(create, { create = it; if (!it) branch = dialog.branch }); Text("交付时创建新分支", Modifier.padding(top = 16.dp)) }
                OutlinedTextField(branch, { branch = it }, label = { Text("工作分支") })
                Text("这里只保存实际草稿，不提交、不推送、不声称测试通过。发布前还会核对文件和分支。", style = MaterialTheme.typography.bodySmall)
            }) { checked { require(title.isNotBlank()); c.saveManualDraft(dialog.repo, dialog.file, dialog.branch, text, branch, create, title, dialog.epoch) } }
        }
        is WorkbenchDialog.Dispatch -> {
            var branch by remember(dialog) { mutableStateOf(dialog.ref) }; var inputs by remember(dialog) { mutableStateOf("{}") }
            FormDialog(c, "触发已有工作流", { Text("${dialog.repo.fullName}\n${dialog.workflow.name}\n工作流仍在其配置的 GitHub Runner 执行，可能使用运行额度。"); OutlinedTextField(branch, { branch = it }, label = { Text("分支") }); OutlinedTextField(inputs, { inputs = it }, label = { Text("输入 JSON，值为字符串") }) }) { checked {
                val objectValue = appJson.parseToJsonElement(inputs).jsonObject
                require(objectValue.values.all { it is JsonPrimitive && it.isString })
                c.dispatch(dialog.repo, dialog.workflow, branch, objectValue.mapValues { it.value.jsonPrimitive.content }, dialog.epoch)
            } }
        }
        is WorkbenchDialog.SearchFilters -> {
            val initial = state.discovery.filters
            var language by remember(dialog) { mutableStateOf(initial.language) }
            var stars by remember(dialog) { mutableStateOf(initial.minimumStars?.toString().orEmpty()) }
            var topic by remember(dialog) { mutableStateOf(initial.topic) }
            var license by remember(dialog) { mutableStateOf(initial.license) }
            var date by remember(dialog) { mutableStateOf(initial.pushedAfter) }
            var forks by remember(dialog) { mutableStateOf(initial.excludeForks) }
            var archived by remember(dialog) { mutableStateOf(initial.excludeArchived) }
            var sort by remember(dialog) { mutableStateOf(initial.sort) }
            val candidate = runCatching {
                SearchFilters(language = language.trim(), minimumStars = stars.trim().takeIf { it.isNotEmpty() }?.let { requireNotNull(it.toIntOrNull()) },
                    topic = topic.trim(), license = license.trim(), pushedAfter = date.trim(), excludeForks = forks, excludeArchived = archived, sort = sort)
            }.getOrNull()
            val preview = candidate?.let { runCatching { it.query(state.discovery.query.ifBlank { "开源工具" }) }.getOrNull() }
            FormDialog(c, "搜索筛选", {
                Text("条件会显示在发现页；实际发出的 GitHub 查询如下预览。", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(language, { language = it }, label = { Text("语言，如 Kotlin") }, singleLine = true)
                OutlinedTextField(stars, { stars = it }, label = { Text("最低 Star，留空不限") }, singleLine = true)
                OutlinedTextField(topic, { topic = it }, label = { Text("Topic，如 android") }, singleLine = true)
                OutlinedTextField(license, { license = it }, label = { Text("许可证，如 mit") }, singleLine = true)
                OutlinedTextField(date, { date = it }, label = { Text("最近推送不早于 YYYY-MM-DD") }, singleLine = true)
                Row { Checkbox(forks, { forks = it }); Text("排除 Fork", Modifier.padding(top = 16.dp)) }
                Row { Checkbox(archived, { archived = it }); Text("排除归档", Modifier.padding(top = 16.dp)) }
                Text("排序", style = MaterialTheme.typography.labelMedium)
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SearchSort.entries.forEach { value -> FilterChip(sort == value, { sort = value }, label = { Text(value.label) }) }
                }
                Text(preview?.let { "查询预览：$it" } ?: "条件无效，请检查 Star 数量或日期格式。", style = MaterialTheme.typography.bodySmall,
                    color = if (preview == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            }) {
                checked {
                    val next = if (candidate == null) initial else candidate
                    c.setFilters(next); c.closeDialog(); c.search()
                }
            }
        }
        is WorkbenchDialog.ActionJobs -> AlertDialog(onDismissRequest = c::closeDialog, title = { Text("实际步骤 / 日志") }, text = {
            Column(Modifier.heightIn(max = 470.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${dialog.repo.fullName}\n${dialog.run.name.orEmpty()} · ${dialog.run.id}")
                if (dialog.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                dialog.error?.let { Text(it) }
                dialog.jobs.forEach { job ->
                    Text("${job.name} · ${job.status} / ${job.conclusion.orEmpty()}")
                    job.steps.forEach { step -> Text("${step.number}. ${step.name} · ${step.status} / ${step.conclusion.orEmpty()}", style = MaterialTheme.typography.bodySmall) }
                    UiSecondaryButton({ c.showJobLog(dialog.repo, job) }) { Text("读取原始日志") }
                }
            }
        }, confirmButton = { UiSecondaryButton(c::closeDialog) { Text("关闭") } })
        is WorkbenchDialog.ActionLog -> AlertDialog(onDismissRequest = c::closeDialog, title = { Text("${dialog.jobName} · 原始日志") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (dialog.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                dialog.error?.let { Text(it) }
                if (dialog.truncated) Text("GitHub 日志超过有界读取上限，以下不是完整远端日志。", style = MaterialTheme.typography.bodySmall)
                dialog.text?.let { LogTextPager(it) }
            }
        }, confirmButton = { UiSecondaryButton(c::closeDialog) { Text("关闭") } })
        is WorkbenchDialog.CommitDetail -> AlertDialog(onDismissRequest = c::closeDialog, title = { Text("提交文件 Diff") }, text = { CommitDetailContent(dialog) }, confirmButton = { UiSecondaryButton(c::closeDialog) { Text("关闭") } })
        is WorkbenchDialog.Comparison -> AlertDialog(onDismissRequest = c::closeDialog, title = { Text("上游差异 · 实际 GitHub 数据") }, text = {
            var patch by remember(dialog) { mutableStateOf<Pair<String, String>?>(null) }
            patch?.let { (title, text) -> RuntimeArtifactViewer(title, text) { patch = null } }
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(dialog.repo.fullName)
                if (dialog.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                dialog.error?.let { Text(it) }
                dialog.value?.let { value ->
                    Text("状态：${value.status}\n领先：${value.aheadBy}\n落后：${value.behindBy}\n提交数量：${value.totalCommits}")
                    value.commits.take(8).forEach { Text("${it.sha.take(8)} ${it.commit.message.lineSequence().firstOrNull().orEmpty()}", style = MaterialTheme.typography.bodySmall) }
                    Text("GitHub 本次返回 ${value.files.size} 个文件差异；API可能省略补丁或截断列表，不保证完整。", style = MaterialTheme.typography.bodySmall)
                    value.files.forEach { file ->
                        Text("${file.status} ${file.filename} +${file.additions}/-${file.deletions}", style = MaterialTheme.typography.bodySmall)
                        val content = file.patch
                        if (content == null) Text("GitHub未提供此文件补丁。", style = MaterialTheme.typography.bodySmall)
                        else UiSecondaryButton({ patch = file.filename to content }) { Text("查看补丁") }
                    }
                }
            }
        }, confirmButton = { UiSecondaryButton(c::closeDialog) { Text("关闭") } }, dismissButton = { UiSecondaryButton({ c.closeDialog(); c.syncFork(dialog.repo) }) { Text("申请同步") } })
    }
}

@Composable
private fun LogTextPager(text: String) {
    val pages = remember(text) {
        val result = mutableListOf<String>(); var start = 0
        while (start < text.length) { var end = minOf(start + 3000, text.length); if (end < text.length && end > start && text[end - 1].isHighSurrogate()) end--; result += text.substring(start, end); start = end }
        if (result.isEmpty()) result += ""
        result.toList()
    }
    var page by remember(text) { mutableStateOf(0) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { UiSecondaryButton({ page-- }, enabled = page > 0) { Text("上一页") }; Text("${page + 1}/${pages.size}", Modifier.padding(top = 16.dp)); UiSecondaryButton({ page++ }, enabled = page + 1 < pages.size) { Text("下一页") } }
    SelectionContainer { Text(pages[page], Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()), fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace) }
}

@Composable
private fun FormDialog(
    c: WorkbenchController,
    title: String,
    content: @Composable ColumnScope.() -> Unit,
    dismissLabel: String = "取消",
    confirm: () -> Unit,
) {
    WorkbenchFormSheet(title = title, onDismiss = c::closeDialog, onConfirm = confirm, dismissLabel = dismissLabel, content = content)
}
