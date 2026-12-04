package dev.openworkbench.core.safety

/** UNKNOWN means a side effect may already exist: no retry or rollback is implied. */
enum class TaskState {
    DRAFT, RUNNING, AWAITING_APPROVAL, REVIEW, PUBLISHING, COMPLETED, UNKNOWN, CANCELLED, FAILED,
}

enum class ActionOutcome { SUCCEEDED, KNOWN_FAILURE, UNKNOWN }
enum class UnknownResolution { CONFIRMED_APPLIED, CONFIRMED_NOT_APPLIED, ABANDON }

/**
 * Host-owned lifecycle, independent of repositories and the model. There is intentionally
 * no generic setState, retry or rollback method. PUBLISHING starts only after REVIEW;
 * the host must additionally consume its remote-write approval before beginAction.
 * Persist UNKNOWN before abandoning an in-flight write or handling process death.
 */
class TaskLifecycle {
    @Volatile
    var state: TaskState = TaskState.DRAFT
        private set

    @Volatile
    var activeAction: ActionClass? = null
        private set

    private var beforeApproval: TaskState? = null

    @Synchronized
    fun start() {
        requireState(TaskState.DRAFT)
        state = TaskState.RUNNING
    }

    @Synchronized
    fun awaitApproval() {
        requireState(TaskState.RUNNING, TaskState.REVIEW, TaskState.PUBLISHING)
        requireIdle()
        beforeApproval = state
        state = TaskState.AWAITING_APPROVAL
    }

    /** Call only after host consent validation, not on a model's claim of approval. */
    @Synchronized
    fun resumeAfterApproval() {
        requireState(TaskState.AWAITING_APPROVAL)
        state = checkNotNull(beforeApproval)
        beforeApproval = null
    }

    @Synchronized
    fun readyForReview() {
        requireState(TaskState.RUNNING, TaskState.PUBLISHING)
        requireIdle()
        state = TaskState.REVIEW
    }

    @Synchronized
    fun beginPublishing() {
        requireState(TaskState.REVIEW)
        requireIdle()
        state = TaskState.PUBLISHING
    }

    @Synchronized
    fun beginAction(action: ActionClass) {
        requireState(TaskState.RUNNING, TaskState.PUBLISHING)
        requireIdle()
        check(action != ActionClass.REMOTE_WRITE || state == TaskState.PUBLISHING) {
            "Remote writes require review and publishing state"
        }
        activeAction = action
    }

    @Synchronized
    fun finishAction(outcome: ActionOutcome) {
        requireState(TaskState.RUNNING, TaskState.PUBLISHING)
        val action = checkNotNull(activeAction) { "No action is in flight" }
        activeAction = null
        when (outcome) {
            ActionOutcome.SUCCEEDED -> Unit
            ActionOutcome.KNOWN_FAILURE -> state = TaskState.FAILED
            ActionOutcome.UNKNOWN -> state = if (action.mayHaveWriteSideEffects) TaskState.UNKNOWN else TaskState.FAILED
        }
    }

    @Synchronized
    fun complete() {
        requireState(TaskState.RUNNING, TaskState.REVIEW, TaskState.PUBLISHING)
        requireIdle()
        state = TaskState.COMPLETED
    }

    @Synchronized
    fun fail() {
        requireState(TaskState.DRAFT, TaskState.RUNNING, TaskState.AWAITING_APPROVAL, TaskState.REVIEW, TaskState.PUBLISHING)
        state = if (activeAction?.mayHaveWriteSideEffects == true) TaskState.UNKNOWN else TaskState.FAILED
        activeAction = null
        beforeApproval = null
    }

    @Synchronized
    fun cancel() {
        requireState(TaskState.DRAFT, TaskState.RUNNING, TaskState.AWAITING_APPROVAL, TaskState.REVIEW, TaskState.PUBLISHING)
        state = if (activeAction?.mayHaveWriteSideEffects == true) TaskState.UNKNOWN else TaskState.CANCELLED
        activeAction = null
        beforeApproval = null
    }

    /**
     * Only an explicit host reconciliation (e.g. fetching the published ref) can resolve
     * ambiguity. Even CONFIRMED_NOT_APPLIED returns to REVIEW, never auto-replays a write.
     */
    @Synchronized
    fun reconcileUnknown(resolution: UnknownResolution) {
        requireState(TaskState.UNKNOWN)
        state = if (resolution == UnknownResolution.ABANDON) TaskState.CANCELLED else TaskState.REVIEW
    }

    private fun requireIdle() = check(activeAction == null) { "An action is in flight" }
    private fun requireState(vararg allowed: TaskState) = check(state in allowed) { "Invalid task transition from $state" }
}
