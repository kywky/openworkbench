package dev.openworkbench.android

/** Approval resumes own a new job; a late finally from the previous job must not end them. */
internal class ContinuationJobOwner(initialKey: String) {
    @Volatile var key: String = initialKey
        private set

    init { require(initialKey.isNotBlank()) }
    fun transfer(nextKey: String) { require(nextKey.isNotBlank()); key = nextKey }
    fun mayFinish(finishingKey: String, hasPending: Boolean): Boolean = key == finishingKey && !hasPending
}

/** Interrupted consent is not a live continuation. Never infer a remote rollback or retry. */
internal object AssistantRunLifecycle {
    private val activeStates = setOf("queued", "running", "awaiting_approval")

    fun fail(saved: StoredState, runId: String, pendingIds: Set<String>, cancelled: Boolean,
             lastStopUnknown: Boolean, userStatus: String? = null, failureReason: String? = null): StoredState {
        val unknown = lastStopUnknown || saved.operations.any {
            it.runId == runId && (it.inFlight || it.status == "unknown")
        } || saved.tasks.any { it.id == runId && it.remoteWriteInFlight }
        val status = if (unknown) "unknown" else if (cancelled) "interrupted" else "failed"
        return saved.copy(
            tasks = saved.tasks.map { if (it.id == runId) it.copy(status = status,
                detail = listOfNotNull(failureReason?.takeIf(String::isNotBlank),
                    if (unknown) "流程中断，远端结果未知；仅只读核查，不自动重发。" else
                    "本轮已停止；已发送内容、计费或已发生的操作不能撤回，实际状态见独立账本。").joinToString("\n\n")) else it },
            pendingActions = saved.pendingActions.map { if (it.id in pendingIds && it.status == "pending") it.copy(status = "interrupted") else it },
            messages = saved.messages.map { if (it.id == runId && userStatus != null) it.copy(status = userStatus) else it },
        )
    }

    fun cancelRequests(saved: StoredState, runId: String, capturedPendingIds: Set<String>,
                       hadActiveJob: Boolean, lastStopUnknown: Boolean): StoredState {
        val next = if (hadActiveJob) saved else fail(saved, runId, emptySet(), true, lastStopUnknown)
        return next.copy(pendingActions = next.pendingActions.map {
            if (it.id in capturedPendingIds && it.status == "pending") it.copy(status = "cancelled") else it
        })
    }

    fun recover(saved: StoredState): StoredState = saved.copy(
        tasks = saved.tasks.map { task -> when {
            task.remoteWriteInFlight -> task.copy(status = "unknown", remoteWriteInFlight = false,
                detail = "进程中断，写入结果未知；需只读核查，不自动重试。")
            task.status in activeStates -> task.copy(status = "interrupted", detail = "上次任务或审批中断，没有自动续跑。")
            else -> task
        } },
        pendingActions = saved.pendingActions.map { if (it.status == "pending") it.copy(status = "interrupted") else it },
        operations = saved.operations.map { if (it.inFlight) it.copy(status = "unknown", inFlight = false,
            lastError = "进程中断；需要只读核查。") else it },
        messages = saved.messages.map { if (it.status in setOf("queued", "running")) it.copy(status = "interrupted") else it },
    )

    fun invalidateWaiting(saved: StoredState, runIds: Set<String>): StoredState = saved.copy(
        pendingActions = saved.pendingActions.map { if (it.status == "pending") it.copy(status = "invalidated") else it },
        tasks = saved.tasks.map { if (it.id in runIds && it.status == "awaiting_approval")
            it.copy(status = "interrupted", detail = "对话、账号或模型配置已变化，旧审批失效，没有自动执行。") else it },
    )
}
