package dev.openworkbench.android

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.NorthWest
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

internal object AssistantComposerPolicy {
    const val MIN_LINES = 3
    const val MAX_LINES = 8

    /** Choosing inspiration never discards an existing draft or submits it. */
    fun addPrompt(draft: String, prompt: String): String = when {
        prompt.isBlank() -> draft
        draft.isBlank() -> prompt
        else -> draft + "\n\n" + prompt
    }
}

/** Optional, local suggestions: no network and no host callbacks until explicit send. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AssistantPromptSheet(onChoose: (String) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        LazyColumn(Modifier.fillMaxWidth().imePadding().testTag("assistant-prompt-list"), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Text("选择灵感", style = MaterialTheme.typography.titleMedium)
                Text("只填入当前草稿，不自动发送。已有文字会保留，灵感追加在后面。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            listOf(
                Triple("发现开源项目", "按需求寻找值得探索的项目", "我想找一个开源项目，请先帮我明确需求和搜索条件。"),
                Triple("读懂一个仓库", "梳理用途、结构和入门路线", "我想了解一个 GitHub 仓库，请先问我仓库地址和关注的问题。"),
                Triple("一起推进开发", "分析问题，制定可执行的下一步", "我想推进一个开发任务，请先帮我澄清目标、现状和下一步。"),
            ).forEach { (title, detail, prompt) ->
                item {
                    OutlinedCard(onClick = { onChoose(prompt); onDismiss() }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
                        Row(Modifier.padding(14.dp)) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(title, style = MaterialTheme.typography.titleSmall)
                                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Icon(Icons.Outlined.NorthWest, "填入草稿，不发送", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
            item { TextButton(onDismiss, Modifier.fillMaxWidth()) { Text("收起灵感") } }
        }
    }
}
