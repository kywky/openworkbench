package dev.openworkbench.android

import dev.openworkbench.core.tools.GithubToolOperation
import kotlinx.coroutines.*
import kotlinx.serialization.json.buildJsonObject
import org.junit.Test
import kotlin.test.*

/** Exercises production reducers/ownership with fake records and deterministic suspend points. */
class AssistantRunLifecycleTest {
    private fun task(id: String = "run", status: String = "running") = TaskRecord(id, "Fixture", status = status, createdAt = 100)
    private fun pending(id: String = "pending", status: String = "pending") = PendingActionRecord(id,
        "fixture-tool", buildJsonObject {}, "Fixture", "RUN", "Fixture", "fixture-hash", status = status)
    private fun operation(runId: String = "run", status: String = "unknown", inFlight: Boolean = false) =
        GithubToolOperation("operation-$runId", "fixture", "fixture-resource", 7, runId, "fixture-scope", status,
            inFlight, buildJsonObject {}, 100)

    @Test fun oldFinallyCannotReleaseResumedOrDeniedContinuationAtSuspendedSave() = runBlocking {
        for (nextKey in listOf("resume", "deny")) {
            val gate = ConversationRunGate()
            val owner = ContinuationJobOwner("initial")
            assertTrue(gate.reserve("conversation", "run"))
            val saveStarted = CompletableDeferred<Unit>()
            val releaseOldSave = CompletableDeferred<Unit>()
            var hasPending = true
            val initial = launch {
                try { saveStarted.complete(Unit); releaseOldSave.await() }
                finally { if (owner.mayFinish("initial", hasPending)) gate.release("conversation", "run") }
            }
            saveStarted.await()
            // approve/deny remove the pending entry and hand the same session to a new job.
            hasPending = false
            owner.transfer(nextKey)
            releaseOldSave.complete(Unit)
            initial.join()
            assertTrue(gate.owns("conversation", "run"))
            assertFalse(gate.reserve("conversation", "new-run"))
            assertFalse(owner.mayFinish("initial", false))
            assertFalse(owner.mayFinish(nextKey, true))
            assertTrue(owner.mayFinish(nextKey, false))
            assertTrue(gate.release("conversation", "run"))
        }
    }

    @Test fun ownerRejectsBlankAndRepeatedHandoffsNeverBelongToPreviousJobs() {
        assertFailsWith<IllegalArgumentException> { ContinuationJobOwner("") }
        val owner = ContinuationJobOwner("initial")
        assertFailsWith<IllegalArgumentException> { owner.transfer("") }
        owner.transfer("first-resume"); owner.transfer("second-resume")
        assertFalse(owner.mayFinish("initial", false))
        assertFalse(owner.mayFinish("first-resume", false))
        assertTrue(owner.mayFinish("second-resume", false))
    }

    @Test fun foregroundWaitCancellationEndsNativeOrApprovalTaskAndPreservesOtherRecords() = runBlocking {
        for (status in listOf("running", "awaiting_approval")) {
            var saved = StoredState(tasks = listOf(task(status = status), task("other")),
                pendingActions = listOf(pending(), pending("other-pending")),
                messages = listOf(ChatLine("run", "user", "Fixture", status = "complete")))
            val started = CompletableDeferred<Unit>()
            val job = launch {
                try { started.complete(Unit); awaitCancellation() }
                catch (cancelled: CancellationException) {
                    withContext(NonCancellable) { saved = AssistantRunLifecycle.fail(saved, "run", setOf("pending"), true, false) }
                    throw cancelled
                }
            }
            started.await(); job.cancelAndJoin()
            assertEquals("interrupted", saved.tasks.first().status)
            assertEquals(task("other"), saved.tasks.last())
            assertEquals("interrupted", saved.pendingActions.first().status)
            assertEquals(pending("other-pending"), saved.pendingActions.last())
            assertEquals("complete", saved.messages.single().status)
        }
    }

    @Test fun cancellationAndFailureNeverDowngradeUnknownOrInflightRemoteEvidence() {
        for (cancelled in listOf(true, false)) {
            for (op in listOf(operation(), operation(status = "running", inFlight = true))) {
                val saved = StoredState(tasks = listOf(task()), operations = listOf(op))
                val next = AssistantRunLifecycle.fail(saved, "run", emptySet(), cancelled, false)
                assertEquals("unknown", next.tasks.single().status)
                assertEquals(saved.operations, next.operations)
            }
            assertEquals("unknown", AssistantRunLifecycle.fail(StoredState(tasks = listOf(task())), "run",
                emptySet(), cancelled, true).tasks.single().status)
            assertEquals("unknown", AssistantRunLifecycle.fail(StoredState(tasks = listOf(task().copy(remoteWriteInFlight = true))),
                "run", emptySet(), cancelled, false).tasks.single().status)
        }
    }

    @Test fun ordinaryFailureDoesNotBorrowUnrelatedUnknownAndNeverClaimsNotSentAfterRequest() {
        val saved = StoredState(tasks = listOf(task(), task("other")), operations = listOf(operation("other")),
            messages = listOf(ChatLine("run", "user", "Fixture", status = "complete")))
        val failed = AssistantRunLifecycle.fail(saved, "run", emptySet(), false, false, "interrupted")
        assertEquals("failed", failed.tasks.first().status)
        assertEquals("interrupted", failed.messages.single().status)
        assertEquals(saved.operations, failed.operations)
        assertEquals("not_sent", AssistantRunLifecycle.fail(saved, "run", emptySet(), false, false, "not_sent").messages.single().status)
        val accepted = saved.copy(operations = listOf(operation(status = "accepted")))
        assertEquals("interrupted", AssistantRunLifecycle.fail(accepted, "run", emptySet(), true, false).tasks.first().status)
        assertEquals(accepted.operations, AssistantRunLifecycle.fail(accepted, "run", emptySet(), true, false).operations)
    }

    @Test fun restartTerminatesPendingConsentAndRetainsCompletedAndUnknownRecords() {
        val saved = StoredState(tasks = listOf(task("queued", "queued"), task("running"), task("consent", "awaiting_approval"),
            task("write").copy(remoteWriteInFlight = true), task("complete", "completed"), task("unknown", "unknown")),
            pendingActions = listOf(pending(), pending("approved", "approved")),
            operations = listOf(operation(status = "running", inFlight = true), operation("completed", "completed")),
            messages = listOf(ChatLine("queued", "user", "Fixture", status = "queued"), ChatLine("complete", "assistant", "Fixture")))
        val next = AssistantRunLifecycle.recover(saved)
        assertEquals(listOf("interrupted", "interrupted", "interrupted", "unknown", "completed", "unknown"), next.tasks.map { it.status })
        assertFalse(next.tasks[3].remoteWriteInFlight)
        assertEquals(listOf("interrupted", "approved"), next.pendingActions.map { it.status })
        assertEquals("unknown", next.operations.first().status)
        assertFalse(next.operations.first().inFlight)
        assertEquals(saved.operations.last(), next.operations.last())
        assertEquals(listOf("interrupted", "complete"), next.messages.map { it.status })
        assertEquals(next, AssistantRunLifecycle.recover(next))
        assertEquals("awaiting_approval", saved.tasks[2].status)
    }

    @Test fun cancellationAfterExecutableEntryRemovedStillEndsCapturedConsentWithoutRewritingApproved() = runBlocking {
        for (handoff in listOf("initial", "resume", "deny")) {
            val executable = mutableSetOf("pending")
            // Session ownership is registered before the initial save, independent of the map.
            val registeredIds = setOf("pending", "previous-approved", "previous-invalidated")
            var saved = StoredState(tasks = listOf(task(status = "awaiting_approval")), pendingActions = listOf(
                pending(), pending("previous-approved", "approved"), pending("previous-invalidated", "invalidated")))
            val saveStarted = CompletableDeferred<Unit>()
            val finishSave = CompletableDeferred<Unit>()
            if (handoff != "initial") executable.remove("pending") // approve/deny before durable terminal save
            val cancelledJob = launch {
                try { saveStarted.complete(Unit); finishSave.await() }
                catch (cancelled: CancellationException) {
                    saved = AssistantRunLifecycle.fail(saved, "run", registeredIds + executable, true, false)
                    throw cancelled
                }
            }
            saveStarted.await()
            val captured = (registeredIds + executable).toSet()
            executable.clear() // cancel revokes and removes the executable entry before the catch
            cancelledJob.cancelAndJoin()
            saved = AssistantRunLifecycle.cancelRequests(saved, "run", captured, true, false)
            assertEquals("interrupted", saved.tasks.single().status)
            assertTrue(saved.pendingActions.first().status in setOf("interrupted", "cancelled"))
            assertEquals(listOf("approved", "invalidated"), saved.pendingActions.drop(1).map { it.status })
            val idle = StoredState(tasks = listOf(task(status = "awaiting_approval")), pendingActions = listOf(pending()),
                operations = listOf(operation()))
            val idleCancelled = AssistantRunLifecycle.cancelRequests(idle, "run", captured, false, false)
            assertEquals("cancelled", idleCancelled.pendingActions.single().status)
            assertEquals("unknown", idleCancelled.tasks.single().status)
            assertEquals(idle.operations, idleCancelled.operations)
        }
    }

    @Test fun configurationChangeEndsOnlyRegisteredWaitingRunsWithoutTouchingLedger() {
        val saved = StoredState(tasks = listOf(task("consent", "awaiting_approval"), task("active"), task("unrelated", "awaiting_approval")),
            pendingActions = listOf(pending(), pending("done", "approved")), operations = listOf(operation()),
            privateAuthorizations = listOf(PrivateAuthorization(11, "fixture-scope", 7)))
        val next = AssistantRunLifecycle.invalidateWaiting(saved, setOf("consent", "active"))
        assertEquals(listOf("interrupted", "running", "awaiting_approval"), next.tasks.map { it.status })
        assertEquals(listOf("invalidated", "approved"), next.pendingActions.map { it.status })
        assertEquals(saved.operations, next.operations)
        assertEquals(saved.privateAuthorizations, next.privateAuthorizations)
    }
}
