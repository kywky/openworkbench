package dev.openworkbench.android

import android.content.Intent
import androidx.core.content.ContextCompat
import dev.openworkbench.core.runtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import java.util.UUID

private val runtimeBudget = Semaphore(2)
private val pythonBudget = Semaphore(1)

fun WorkbenchController.inspectRuntime() = launch("runtime-inspect") {
    val status = runtime.inspect()
    notify(status.reason ?: "已检查本机解释器和 WebView 隔离能力；这不是执行了仓库代码。")
}
fun WorkbenchController.requestPythonInstall() {
    requestConfirmation("安装离线 Python/WASM 核心？", "将下载固定 Pyodide 0.27.7 文件，合计 ${PythonRuntimeManifestParser.TOTAL_BYTES} 字节，并核对 App 内固定 SHA-256。安装不授权脚本联网、访问手机文件或使用 App 密钥。") {
        val id = "python-install-${UUID.randomUUID()}"
        launch(id, long = true, replace = false) {
            changeStored { it.copy(tasks = it.tasks + TaskRecord(id = id, title = "安装 Python/WASM 核心", status = "running", operationName = "runtime_install")) }
            try {
                val status = runtime.installPython { progress -> update { it.copy(settingsStatus = "运行资源：${progress.downloadedBytes}/${progress.totalBytes} 字节") } }
                changeStored { it.copy(tasks = it.tasks.map { task -> if (task.id == id) task.copy(status = if (status.pythonInstalled) "completed" else "failed", detail = status.reason ?: "固定资源已核对；是否可执行以本机检查为准。") else task }) }
                notify(if (status.pythonAvailable) "Python/WASM 已安装并满足运行检查。" else status.reason ?: "资源已准备，但当前设备未满足执行条件。")
            } catch (error: Exception) {
                changeStored { it.copy(tasks = it.tasks.map { task -> if (task.id == id) task.copy(status = "failed", detail = "运行资源安装未完成，未替换已有有效版本。") else task }) }
                throw error
            }
        }
    }
}

/** Approval belongs to native UI or the RUN tool. This method never applies VFS files to GitHub. */
internal suspend fun WorkbenchController.executeLocal(request: RuntimeRequest): RuntimeResult {
    val snapshot = RuntimeValidation.snapshot(request)
    var acquired = 0
    var pythonAcquired = false
    var receivedResult: RuntimeResult? = null
    changeStored { it.copy(tasks = it.tasks.filterNot { task -> task.id == snapshot.id } + TaskRecord(id = snapshot.id, title = if (snapshot.language == RuntimeLanguage.PYTHON) "离线 Python/WASM" else "浏览器 JavaScript（非 Node）", resource = "虚拟工作区", status = "queued", operationName = "local_runtime", detail = "等待有界运行槽；没有系统文件或网络权限。")) }
    update { it.copy(runtimeKeys = it.runtimeKeys + snapshot.id) }
    try {
        if (snapshot.language == RuntimeLanguage.PYTHON) { pythonBudget.acquire(); pythonAcquired = true }
        val required = if (snapshot.language == RuntimeLanguage.PYTHON) 2 else 1
        repeat(required) { runtimeBudget.acquire(); acquired++ }
        awaitForeground()
        if (state.value.stored.preferences.continueInBackground) {
            try { ContextCompat.startForegroundService(app, Intent(app, RuntimeTaskService::class.java)) }
            catch (_: Exception) { state.first { it.foreground }; notify("系统未允许本地任务后台服务，这次在前台继续。") }
        }
        changeStored { it.copy(tasks = it.tasks.map { task -> if (task.id == snapshot.id) task.copy(status = "running", detail = "实际离线解释器执行中；输出是不可信数据，不代表测试通过。") else task }) }
        // Recheck current credentials after admission/foreground waits; never send App secrets to
        // the manager/worker, including short configured values ignored by generic output filters.
        val result = if (runtimeInputContainsCredential(snapshot)) runtimeFailure(
            snapshot.id, RuntimeResultStatus.REJECTED, "Runtime input contains a configured App credential; no user code was dispatched",
        ) else RuntimeValidation.validateResult(runtime.run(snapshot), snapshot.id)
        receivedResult = result
        saveRuntimeResult(result)
        return result
    } catch (cancelled: CancellationException) {
        withContext(NonCancellable) {
            // cancel() only requests stop. Persist actual ACK/gone/completion, not synthetic 已停止.
            // No manager reservation/cache means cancellation happened before runtime admission.
            val result = runtime.cancelAndWait(snapshot.id) ?: receivedResult ?: runtimeFailure(
                snapshot.id, RuntimeResultStatus.CANCELLED,
                "取消发生在解释器接收任务之前；没有运行代码、应用虚拟文件变化或发出 GitHub 写入。",
            )
            receivedResult = RuntimeValidation.validateResult(result, snapshot.id)
            saveRuntimeResult(receivedResult!!)
        }
        throw cancelled
    } finally {
        withContext(NonCancellable) {
            if (runtime.hasPendingTermination(snapshot.id)) {
                notify("interruption_UNCONFIRMED：还没有此任务的终止证明。解释器已隔离停用，运行槽和前台任务标记继续保留；等待实际终止，必要时由你强行停止 App。不会自动续跑或应用文件。")
                // Independent from the cancelled run's Job, and strictly read-only reconciliation.
                // If the controller itself dies/cancels, do NOT free unproven slots in a finally.
                scope.launch {
                    val terminal = runtime.awaitTerminalResult(snapshot.id) ?: return@launch
                    withContext(NonCancellable) {
                        try { saveRuntimeResult(RuntimeValidation.validateResult(terminal, snapshot.id)) }
                        finally { releaseRuntimeReservation(snapshot.id, acquired, pythonAcquired) }
                    }
                }
            } else {
                // ACK/gone can race the unconfirmed return/save and arrive BEFORE this finally.
                // Reconcile that actual cached outcome too, not only the detached wait path.
                try {
                    runtime.terminalResult(snapshot.id)?.let { terminal ->
                        if (terminal != receivedResult) saveRuntimeResult(RuntimeValidation.validateResult(terminal, snapshot.id))
                    }
                } finally { releaseRuntimeReservation(snapshot.id, acquired, pythonAcquired) }
            }
        }
    }
}

private fun WorkbenchController.releaseRuntimeReservation(id: String, acquired: Int, pythonAcquired: Boolean) {
    repeat(acquired) { runtimeBudget.release() }
    if (pythonAcquired) pythonBudget.release()
    update { it.copy(runtimeKeys = it.runtimeKeys - id) }
}
private fun WorkbenchController.runtimeInputContainsCredential(request: RuntimeRequest): Boolean {
    val secrets = configuredCredentialValues()
    return secrets.any { secret -> request.code.contains(secret) || request.files.any { (path, text) -> path.contains(secret) || text.contains(secret) } }
}

private suspend fun WorkbenchController.saveRuntimeResult(result: RuntimeResult) {
    val status = when (result.status) { RuntimeResultStatus.SUCCESS -> "completed"; RuntimeResultStatus.CANCELLED -> "cancelled"; RuntimeResultStatus.TIMED_OUT -> "timed_out"; else -> "failed" }
    changeStored { saved -> saved.copy(runtimeResults = listOf(result) + saved.runtimeResults.filterNot { it.id == result.id }.take(19), tasks = saved.tasks.map { task -> if (task.id == result.id) task.copy(status = status, exitCode = null, testsRan = false, detail = "解释器状态：${result.status}。没有 OS 进程退出码；SUCCESS 仅表示脚本返回，未证明测试通过。文件变化仍在虚拟工作区，未写 GitHub。${result.message.orEmpty()}") else task }) }
}
fun WorkbenchController.requestLocalRun(language: RuntimeLanguage, code: String, files: Map<String, String>, timeoutMs: Long = RuntimeTimeoutChoice.DEFAULT_MS) {
    val request = RuntimeValidation.snapshot(RuntimeRequest("local_${UUID.randomUUID().toString().replace("-", "")}", language, code, files, RuntimeTimeoutChoice.validate(timeoutMs)))
    if (runtimeInputContainsCredential(request)) { notify("不会把当前 App 凭据传入解释器。"); return }
    requestConfirmation("在手机离线解释器运行？", "语言：$language\n最长运行时间：${request.timeoutMs / 1000} 秒（含引擎准备）\n代码：${request.code}\n虚拟文件：${request.files}\n只访问这次传入的虚拟工作区，不联网、不访问手机目录，不使用 App 密钥。结果与文件变化都是不可信数据，应用到仓库还需另行确认。") {
        launch(request.id, replace = false) { executeLocal(request) }
    }
}
internal fun WorkbenchController.cancelRuntimeTasks() {
    state.value.runtimeKeys.toList().forEach { runtime.cancel(it); agent.cancel(it); jobs[it]?.cancel() }
}
