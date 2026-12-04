package dev.openworkbench.android

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.openworkbench.core.runtime.*
import kotlinx.serialization.json.*

internal object RuntimeFormPolicy {
    fun files(raw: String): Map<String, String> {
        require(raw.length <= RuntimeLimits.MAX_MESSAGE_BYTES)
        require(RuntimeValidation.utf8Bytes(raw) <= RuntimeLimits.MAX_MESSAGE_BYTES)
        var depth = 0; var quoted = false; var escape = false
        raw.forEach { c ->
            if (quoted) { if (escape) escape = false else if (c == '\\') escape = true else if (c == '"') quoted = false }
            else when (c) { '"' -> quoted = true; '{', '[' -> require(++depth <= 32); '}', ']' -> depth-- }
        }
        val root = Json.parseToJsonElement(raw) as? JsonObject ?: throw IllegalArgumentException()
        require(root.values.all { it is JsonPrimitive && it.isString })
        return root.mapValues { it.value.jsonPrimitive.content }
    }
    fun preview(language: RuntimeLanguage, code: String, rawFiles: String, timeout: Long): RuntimeRequest {
        require(code.isNotBlank() && code.length <= RuntimeLimits.MAX_CODE_BYTES)
        return RuntimeValidation.snapshot(RuntimeRequest("ui_preview", language, code, files(rawFiles), RuntimeTimeoutChoice.validate(timeout)))
    }
}

/** Reuses the existing native RUN confirmation; browsing this panel never runs code. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RuntimeWorkbenchPanel(state: TasksUiState, callbacks: TasksCallbacks) {
    var language by remember { mutableStateOf(RuntimeLanguage.JAVASCRIPT) }
    var code by remember { mutableStateOf("") }
    var files by remember { mutableStateOf("{}") }
    var timeout by remember { mutableStateOf(RuntimeTimeoutChoice.DEFAULT_MS) }
    var error by remember { mutableStateOf<String?>(null) }
    var viewing by remember { mutableStateOf<Pair<String, String>?>(null) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), shape = RoundedCornerShape(16.dp),
            border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant)) {
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("离线解释器", style = MaterialTheme.typography.titleMedium)
                Text("仅浏览器 JavaScript / Python-WASM，非 Node、Shell 或 Android SDK。必须先核对设备能力，运行前另有确认。", style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(callbacks.onInspectRuntime, enabled = !state.loading) { Text("检查本机能力") }
                    OutlinedButton(callbacks.onInstallPython, enabled = !state.loading) { Text("安装 Python 核心") }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RuntimeLanguage.entries.forEach { value -> FilterChip(language == value, { language = value },
                        label = { Text(if (value == RuntimeLanguage.JAVASCRIPT) "JavaScript（非 Node）" else "Python / WASM") }) }
                }
                OutlinedTextField(code, { code = it; error = null }, Modifier.fillMaxWidth().heightIn(max = 240.dp),
                    minLines = 4, maxLines = 10, label = { Text("脚本代码") }, textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace))
                OutlinedTextField(files, { files = it; error = null }, Modifier.fillMaxWidth(), minLines = 1, maxLines = 4,
                    label = { Text("虚拟文件 JSON（可保留 {}）") }, textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RuntimeTimeoutChoice.choices.forEach { value -> FilterChip(timeout == value, { timeout = value }, label = { Text("${value / 1000} 秒") }) }
                }
                error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                Button(onClick = {
                    try {
                        val request = RuntimeFormPolicy.preview(language, code, files, timeout)
                        callbacks.onRunLocal(request.language, request.code, request.files, request.timeoutMs)
                    } catch (_: Exception) { error = "代码、虚拟文件或时限不符合要求；未请求运行。路径/大小限制仍由核心校验。" }
                }, enabled = !state.loading && code.isNotBlank(), modifier = Modifier.fillMaxWidth()) { Text("请求运行 · 需确认") }
                Text("代码和文件是当前虚拟输入，不读取手机目录，不使用 App 密钥；结果不自动应用或写回 GitHub。", style = MaterialTheme.typography.bodySmall)
            }
        }
        Text("已保存的本机结果", style = MaterialTheme.typography.titleSmall)
        if (state.runtimeResults.isEmpty()) Text("暂无已保存结果，进入页面不会自动执行示例。", style = MaterialTheme.typography.bodySmall)
        state.runtimeResults.forEach { result ->
            OutlinedCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("${result.id.takeLast(12)} · ${result.status}", style = MaterialTheme.typography.titleSmall)
                    Text("解释器返回不等于测试通过；没有 OS 退出码，虚拟变更未自动发布。", style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = {
                        val text = buildString {
                            append("状态：${result.status}\n${result.message.orEmpty()}\n\nstdout:\n${result.stdout}\n\nstderr:\n${result.stderr}\n\n返回值:\n${result.result.orEmpty()}\n")
                            result.changedFiles.forEach { file -> append("\n${file.operation} ${file.path}\n${file.content.orEmpty()}\n") }
                        }
                        viewing = "本机结果 · ${result.status}" to text
                    }) { Text("查看完整有界结果") }
                }
            }
        }
    }
    viewing?.let { (title, text) -> RuntimeArtifactViewer(title, text) { viewing = null } }
}
