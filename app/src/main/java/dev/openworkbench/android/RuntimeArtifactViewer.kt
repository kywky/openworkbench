package dev.openworkbench.android

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

/** Displays all bounded runtime data without HTML, execution, export or implicit publication. */
@Composable
fun RuntimeArtifactViewer(title: String, text: String, onDismiss: () -> Unit) {
    val pages = remember(text) { RuntimeTextPages.split(text) }
    var page by remember(text) { mutableStateOf(0) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("不可信的本地运行结果；查看不代表应用到仓库或批准后续操作。", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                UiSecondaryButton({ page-- }, enabled = page > 0) { Text("上一页") }
                Text("${page + 1}/${pages.size}", Modifier.padding(top = 16.dp))
                UiSecondaryButton({ page++ }, enabled = page + 1 < pages.size) { Text("下一页") }
            }
            SelectionContainer { Text(pages[page], Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()), fontFamily = FontFamily.Monospace) }
        }
    }, confirmButton = { UiSecondaryButton(onDismiss) { Text("关闭") } })
}

object RuntimeTextPages {
    fun split(text: String, pageCharacters: Int = 3000): List<String> {
        require(pageCharacters in 2..12000)
        if (text.isEmpty()) return listOf("")
        val result = mutableListOf<String>(); var start = 0
        while (start < text.length) {
            var end = minOf(start + pageCharacters, text.length)
            if (end < text.length && text[end - 1].isHighSurrogate() && text[end].isLowSurrogate()) end--
            result += text.substring(start, end); start = end
        }
        return result.toList()
    }
}
