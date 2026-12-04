package dev.openworkbench.android

/** UI only: cancellation is never rollback/replay authority or proof of interruption. */
object TaskPresentationPolicy {
    private val cancellable = setOf("queued", "running", "pending", "awaiting_approval", "in_flight", "cancelling")
    fun canRequestCancel(task: TaskRecord): Boolean = task.status.lowercase() in cancellable
    fun displayOrder(tasks: List<TaskRecord>): List<TaskRecord> = tasks.distinctBy { it.id }
        .sortedWith(compareBy<TaskRecord> { if (canRequestCancel(it)) 0 else 1 }.thenByDescending { it.createdAt })
}
