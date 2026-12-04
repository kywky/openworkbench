package dev.openworkbench.android

import dev.openworkbench.core.reconcile.*
import dev.openworkbench.core.tools.GithubToolOperation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

fun WorkbenchController.inspectOutstandingTasks() = launch("inspect-operations", replace = false) {
    val account = state.value.account ?: throw UserFacingException("请先连接原操作对应的 GitHub 账号，才能只读核查。")
    val operations = state.value.stored.operations.filter { it.unresolved() && !it.inFlight && it.accountId == account.id }.take(20)
    val inspector = GithubReadOnlyReconciler(githubClient(true))
    for (operation in operations) applyInspection(operation, withContext(Dispatchers.IO) { inspector.inspect(operation, account.id) })
    notify("已只读核查 ${operations.size} 项；未发出任何重试、推送或取消请求。无法证实的操作保持待核查。")
}
fun WorkbenchController.inspectTask(task: TaskRecord) = launch("inspect-${task.id}", replace = false) {
    val op = state.value.stored.operations.firstOrNull { it.operationId == task.id } ?: throw UserFacingException("这是本地对话记录，没有可对照的远端操作。")
    val account = state.value.account ?: throw UserFacingException("请先连接原操作账号。")
    applyInspection(op, withContext(Dispatchers.IO) { GithubReadOnlyReconciler(githubClient(true)).inspect(op, account.id) })
}
private suspend fun WorkbenchController.applyInspection(op: GithubToolOperation, result: ReconciliationResult) {
    if (result is ReconciliationResult.Confirmed) {
        persistOperation(op.copy(status = "completed", inFlight = false, sha = result.sha ?: op.sha, url = result.url ?: op.url, lastError = "read_only_confirmed"), false)
    }
    changeStored { it.copy(tasks = it.tasks.map { task -> if (task.id == op.operationId) task.copy(detail = "只读核查：${result.note}", resultUrl = result.url ?: task.resultUrl) else task }) }
    // OBSERVED/PENDING/REFUSED do not release the resource or become replay authorization.
}
fun WorkbenchController.abandonTask(task: TaskRecord) {
    val op = state.value.stored.operations.firstOrNull { it.operationId == task.id } ?: run { notify("此记录没有远端操作账本。"); return }
    requestConfirmation("放弃跟踪这条记录？", "资源：${op.resource}\n不撤销或回滚 GitHub 操作，也不重发请求。原结果可能已经生效；之后的新操作仍需重新确认。建议先做只读核查。") {
        launch("abandon-${op.operationId}") {
            persistOperation(op.copy(status = "abandoned", inFlight = false, lastError = "user_abandoned_tracking_no_rollback"), false)
            changeStored { it.copy(tasks = it.tasks.map { t -> if (t.id == op.operationId) t.copy(status = "cancelled", detail = "用户仅放弃跟踪，未撤销、回滚或重发远端操作。", remoteWriteInFlight = false) else t }) }
            notify("仅放弃本机跟踪，不意味着原操作没有发生。")
        }
    }
}
