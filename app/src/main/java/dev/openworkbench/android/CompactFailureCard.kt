package dev.openworkbench.android

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

internal object FailureCardPolicy {
    fun mustShowFullWarning(task: TaskRecord): Boolean = task.status.equals("unknown", true) || task.remoteWriteInFlight
    fun summary(task: TaskRecord): String = task.detail.substringBefore("\n\n").ifBlank { "此记录没有保存更具体的失败原因，请核对渠道配置和任务记录。" }
}

/** Compact ordinary errors; uncertainty/remote-write warnings are never folded away. */
@Composable
internal fun CompactFailureCard(task: TaskRecord) {
    val mandatory = FailureCardPolicy.mustShowFullWarning(task)
    var expanded by remember(task.id, task.detail, task.status) { mutableStateOf(mandatory) }
    val title = when (task.status.lowercase()) { "unknown" -> "结果未知"; "interrupted", "cancelled" -> "回复已停止"; else -> "回复失败" }
    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.errorContainer,
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth()) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                if (!mandatory) TextButton(onClick = { expanded = !expanded }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text(if (expanded) "收起详情" else "失败详情", style = MaterialTheme.typography.labelSmall)
                }
            }
            if (mandatory) Text("结果未知或远端写入尚未核实：只读核查，不自动重放，不宣称已回滚。", style = MaterialTheme.typography.bodySmall)
            if (expanded || mandatory) Text(task.detail.ifBlank { FailureCardPolicy.summary(task) }, style = MaterialTheme.typography.bodySmall)
            else Text(FailureCardPolicy.summary(task), style = MaterialTheme.typography.bodySmall, maxLines = 3,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
}
