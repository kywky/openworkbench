package dev.openworkbench.core.safety

import org.junit.Test
import kotlin.test.*

class TaskLifecycleTest {
    @Test fun reviewApprovalAndPublishingTransitions() {
        val task = TaskLifecycle()
        task.start()
        assertFailsWith<IllegalStateException> { task.beginAction(ActionClass.REMOTE_WRITE) }
        task.awaitApproval()
        assertEquals(TaskState.AWAITING_APPROVAL, task.state)
        assertFailsWith<IllegalStateException> { task.beginAction(ActionClass.LOCAL_WRITE) }
        task.resumeAfterApproval()
        task.readyForReview()
        task.awaitApproval()
        task.resumeAfterApproval()
        assertEquals(TaskState.REVIEW, task.state)
        task.beginPublishing()
        task.beginAction(ActionClass.REMOTE_WRITE)
        task.finishAction(ActionOutcome.SUCCEEDED)
        task.complete()
        assertEquals(TaskState.COMPLETED, task.state)
        assertFailsWith<IllegalStateException> { task.start() }
    }

    @Test fun unknownWriteCannotRetryCompleteCancelOrClaimRollback() {
        val task = publishingTask()
        task.beginAction(ActionClass.REMOTE_WRITE)
        task.finishAction(ActionOutcome.UNKNOWN)
        assertEquals(TaskState.UNKNOWN, task.state)
        assertFailsWith<IllegalStateException> { task.beginAction(ActionClass.REMOTE_WRITE) }
        assertFailsWith<IllegalStateException> { task.complete() }
        assertFailsWith<IllegalStateException> { task.cancel() }
        assertFailsWith<IllegalStateException> { task.resumeAfterApproval() }
        task.reconcileUnknown(UnknownResolution.CONFIRMED_NOT_APPLIED)
        assertEquals(TaskState.REVIEW, task.state) // explicit review, not automatic replay
        assertFailsWith<IllegalStateException> { task.beginAction(ActionClass.REMOTE_WRITE) }
    }

    @Test fun cancellationOrFailureDuringSideEffectIsUnknownNotRollback() {
        listOf(ActionClass.LOCAL_WRITE, ActionClass.REMOTE_WRITE, ActionClass.RUN).forEach { action ->
            val cancelled = publishingTask()
            cancelled.beginAction(action)
            cancelled.cancel()
            assertEquals(TaskState.UNKNOWN, cancelled.state)
            cancelled.reconcileUnknown(UnknownResolution.ABANDON)
            assertEquals(TaskState.CANCELLED, cancelled.state)
            val failed = publishingTask()
            failed.beginAction(action)
            failed.fail()
            assertEquals(TaskState.UNKNOWN, failed.state)
        }
    }

    @Test fun ordinaryReadCanBeCancelledAndInFlightActionCannotComplete() {
        val task = TaskLifecycle()
        task.start()
        task.beginAction(ActionClass.READ)
        assertFailsWith<IllegalStateException> { task.complete() }
        assertFailsWith<IllegalStateException> { task.awaitApproval() }
        task.cancel()
        assertEquals(TaskState.CANCELLED, task.state)
        assertNull(task.activeAction)
    }

    private fun publishingTask() = TaskLifecycle().apply { start(); readyForReview(); beginPublishing() }
}
