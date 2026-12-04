package dev.openworkbench.android

import org.junit.Test
import kotlin.test.*

class TaskPresentationPolicyTest {
    private fun task(id: String, status: String, time: Long) = TaskRecord(id = id, title = id, status = status, createdAt = time)
    @Test fun onlyKnownActiveStatesOfferCancellation() {
        for (status in listOf("queued", "running", "pending", "awaiting_approval", "in_flight", "cancelling")) assertTrue(TaskPresentationPolicy.canRequestCancel(task("id", status, 1)), status)
        for (status in listOf("timed_out", "interrupted", "unknown", "accepted", "completed", "failed", "cancelled", "abandoned", "future_status")) assertFalse(TaskPresentationPolicy.canRequestCancel(task("id", status, 1)), status)
    }
    @Test fun activeFirstThenNewestWithoutMutatingSource() {
        val tasks = listOf(task("old", "completed", 1), task("new", "completed", 100), task("run", "running", 2), task("queue", "queued", 3))
        assertEquals(listOf("queue", "run", "new", "old"), TaskPresentationPolicy.displayOrder(tasks).map { it.id })
        assertEquals(listOf("old", "new", "run", "queue"), tasks.map { it.id })
    }
    @Test fun duplicateIdsAreDisplayedOnceAndUnknownWritesNeverGainCancelAuthority() {
        val first = task("id", "unknown", 4).copy(remoteWriteInFlight = true)
        assertFalse(TaskPresentationPolicy.canRequestCancel(first))
        assertEquals(listOf(first), TaskPresentationPolicy.displayOrder(listOf(first, task("id", "running", 5))))
    }
}
