package dev.openworkbench.android

import org.junit.Test
import kotlin.test.*

class FailureCardPolicyTest {
    @Test fun unknownAndInFlightWarningsCannotBeFoldedAway() {
        assertTrue(FailureCardPolicy.mustShowFullWarning(TaskRecord("a", "Fixture", status = "unknown")))
        assertTrue(FailureCardPolicy.mustShowFullWarning(TaskRecord("a", "Fixture", status = "failed", remoteWriteInFlight = true)))
        assertFalse(FailureCardPolicy.mustShowFullWarning(TaskRecord("a", "Fixture", status = "failed")))
    }
    @Test fun ordinarySummaryKeepsActualCauseAndFullDetailUnchanged() {
        val task = TaskRecord("a", "Fixture", detail = "HTTP 503 fixture\n\nFull warning fixture")
        assertEquals("HTTP 503 fixture", FailureCardPolicy.summary(task))
        assertEquals("HTTP 503 fixture\n\nFull warning fixture", task.detail)
        assertTrue(FailureCardPolicy.summary(task.copy(detail = "")).isNotBlank())
    }
}
