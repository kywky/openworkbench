package dev.openworkbench.android

private fun WorkbenchController.cleanupActiveTaskIds(): Set<String> =
    jobs.filter { (key, job) -> job.isActive && key !in setOf("cleanup-preview", "local-cleanup") }.keys.toSet() + state.value.runtimeKeys

fun WorkbenchController.requestLocalCleanup(options: LocalCleanupOptions) = launch("cleanup-preview", replace = false) {
    val plan = LocalCleanupPolicy.preview(state.value.stored, options, agent.activeRunIds(), cleanupActiveTaskIds())
    if (plan.counts.total == 0) { notify("当前没有符合条件的记录；未知、运行中和待授权数据保留。 "); return@launch }
    val counts = plan.counts
    val detail = "已结束任务：${counts.finishedTasks}\n本地运行结果：${counts.runtimeResults}\n已交付草稿：${counts.deliveredDrafts}\n已结束操作内容归档：${counts.archivedOperationPayloads}\n已关闭审批记录：${counts.closedApprovals}\n预计序列化 JSON 减少：${plan.estimatedSerializedBytesReduction} 字节（不是系统已释放空间）\n预览指纹：${plan.payloadHash}\n只影响这个预览中的本机记录；GitHub 操作和服务商已收到的数据不会撤回。未知、活动、待批准内容不清理，远端操作 ID 和结果证据保留。"
    requestConfirmation("确认清理这些本机记录？", detail) {
        launch("local-cleanup", replace = false) {
            changeStored { current -> LocalCleanupPolicy.apply(current, plan, agent.activeRunIds(), cleanupActiveTaskIds()) }
            notify("本机清理已原子保存；未删除新产生的记录、未知操作或修改 GitHub。")
        }
    }
}
