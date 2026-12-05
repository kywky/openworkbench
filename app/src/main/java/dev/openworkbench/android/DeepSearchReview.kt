package dev.openworkbench.android

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.openworkbench.core.discovery.*

/** Explicit deep-search checkpoint only; ordinary free chat has no form requirement. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DeepSearchReview(c: WorkbenchController, dialog: WorkbenchDialog.DeepSearchReview) {
    var query by remember(dialog) { mutableStateOf(dialog.query) }
    var language by remember(dialog) { mutableStateOf(dialog.filters.language) }
    var stars by remember(dialog) { mutableStateOf(dialog.filters.minimumStars?.toString().orEmpty()) }
    var topic by remember(dialog) { mutableStateOf(dialog.filters.topic) }
    var license by remember(dialog) { mutableStateOf(dialog.filters.license) }
    var after by remember(dialog) { mutableStateOf(dialog.filters.pushedAfter) }
    var forks by remember(dialog) { mutableStateOf(dialog.filters.excludeForks) }
    var archived by remember(dialog) { mutableStateOf(dialog.filters.excludeArchived) }
    var sort by remember(dialog) { mutableStateOf(dialog.filters.sort) }
    val filters = runCatching { SearchFilters(language, stars.takeIf { it.isNotBlank() }?.let { requireNotNull(it.toIntOrNull()) }, topic, license, after, forks, archived, sort) }.getOrNull()
    val exact = filters?.let { runCatching { it.query(query.ifBlank { "开源工具" }) }.getOrNull() }
    WorkbenchFormSheet(title = "Agent 深搜 · 核对条件", onDismiss = c::closeDialog,
        confirmLabel = "确认条件并开始", confirmEnabled = exact != null, content = {
            Text("只在确认后调用已配置模型。以下条件是用户计划，不是已经验证的搜索结果；模型不得擅自放宽限制或编造仓库。", style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(query, { query = it }, label = { Text("自然语言需求 / 关键词") })
            OutlinedTextField(language, { language = it }, label = { Text("语言，可留空") })
            OutlinedTextField(stars, { stars = it }, label = { Text("最低 Star，可留空") })
            OutlinedTextField(topic, { topic = it }, label = { Text("Topic，可留空") })
            OutlinedTextField(license, { license = it }, label = { Text("License，可留空") })
            OutlinedTextField(after, { after = it }, label = { Text("最近推送晚于 YYYY-MM-DD") })
            Row { Checkbox(forks, { forks = it }); Text("排除 Fork", Modifier.padding(top = 16.dp)) }
            Row { Checkbox(archived, { archived = it }); Text("排除归档", Modifier.padding(top = 16.dp)) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { SearchSort.entries.forEach { value -> FilterChip(sort == value, { sort = value }, label = { Text(value.label) }) } }
            Text(exact?.let { "实际条件预览：$it\n排序：${sort.label}" } ?: "条件无效，请检查数量、日期、Topic或语言。", style = MaterialTheme.typography.bodySmall)
    }, onConfirm = confirm@ {
        if (dialog.epoch != c.securityEpoch) { c.closeDialog(); c.notify("配置已变化，请重新核对深搜条件。"); return@confirm }
        if (!c.state.value.hasModelKey || c.state.value.stored.preferences.model.isBlank()) { c.notify("请先在设置配置模型；条件尚未发送。"); return@confirm }
        val chosen = requireNotNull(filters); val condition = requireNotNull(exact)
        c.setQuery(query); c.setFilters(chosen); c.closeDialog(); c.navigate(AppPage.ASSISTANT)
        c.agent.send("请使用实际工具深搜并比较开源项目。用户需求：${query.ifBlank { "结合兴趣寻找开源工具" }}。已确认的GitHub检索条件：$condition；排序：${chosen.sort.wireValue ?: "相关性"}。先在回复中列出这些条件，再进行工具检索。需要改动限制时先说明并征求用户同意。结果必须附实际仓库来源、匹配依据和不确定项；不要声称已运行项目或测试。")
    })
}
