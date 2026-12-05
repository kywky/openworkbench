package dev.openworkbench.android

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Public model IDs only; never pass a credential to this result panel. */
@Composable
internal fun ModelCatalogSelection(
    result: ModelCatalogUiResult,
    existing: List<ModelPreset>,
    selected: Set<String>,
    query: String,
    onQuery: (String) -> Unit,
    onSelected: (Set<String>) -> Unit,
    onImport: () -> Unit,
    enabled: Boolean = true,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val error = result.error
        if (error != null) {
            Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        } else {
            val oldIds = existing.map { it.id.trim() }.toSet()
            val available = (64 - existing.size).coerceAtLeast(0)
            val filtered = result.ids.filter { query.isBlank() || it.contains(query.trim(), ignoreCase = true) }
            Text("本次可选 ${result.ids.size} 个模型 · 已选 ${selected.size} 个", style = MaterialTheme.typography.labelMedium)
            if (result.incomplete) Text("列表可能还有后续页或超过本次上限；并非完整目录，可继续手填。", style = MaterialTheme.typography.bodySmall)
            Text("列表只提供模型 ID，不证明聊天、工具或思考能力。还可添加 $available 个模型。", style = MaterialTheme.typography.bodySmall)
            if (result.ids.isEmpty()) Text("服务返回空列表，可继续手填模型 ID。", style = MaterialTheme.typography.bodySmall)
            else {
                OutlinedTextField(query, onQuery, Modifier.fillMaxWidth(), singleLine = true, enabled = enabled, label = { Text("筛选返回的模型") })
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 240.dp).testTag("model-catalog-results")) {
                    if (filtered.isEmpty()) item { Text("没有匹配的模型", style = MaterialTheme.typography.bodySmall) }
                    items(filtered, key = { it }) { id ->
                        val already = id in oldIds
                        val checked = id in selected
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = already || checked,
                                onCheckedChange = { want ->
                                    if (!already && (!want || selected.size < available)) onSelected(if (want) selected + id else selected - id)
                                }, enabled = enabled && !already && (checked || selected.size < available),
                                modifier = Modifier.testTag("catalog-option:$id"))
                            Column(Modifier.weight(1f)) {
                                Text(id, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                if (already) Text("已添加", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
                UiPrimaryButton(onImport, enabled = enabled && selected.isNotEmpty(), modifier = Modifier.fillMaxWidth()) { Text("添加选中模型") }
            }
            Text("添加仅更新编辑草稿；需再点保存渠道，不会自动切换当前对话或发送消息。新导入模型默认关闭工具和思考参数。", style = MaterialTheme.typography.bodySmall)
        }
    }
}
