package dev.openworkbench.android

import dev.openworkbench.core.runtime.*
import org.junit.Test
import kotlin.test.*

class RuntimeTimeoutChoiceTest {
    @Test fun defaultAndChoicesStayWithinEngineDeadline() {
        assertEquals(30_000L, RuntimeTimeoutChoice.DEFAULT_MS)
        assertEquals(listOf(10_000L, 30_000L, 60_000L), RuntimeTimeoutChoice.choices)
        for (value in RuntimeTimeoutChoice.choices) {
            assertEquals(value, RuntimeTimeoutChoice.validate(value))
            assertEquals(value, RuntimeValidation.snapshot(RuntimeRequest("timeout_test", RuntimeLanguage.JAVASCRIPT, "1", timeoutMs = value)).timeoutMs)
        }
    }
    @Test fun unsupportedAndOutOfRangeChoicesAreRejectedNotClamped() {
        for (value in listOf(-1L, 0L, 100L, 9999L, 30001L, 60001L, Long.MAX_VALUE)) assertFailsWith<IllegalArgumentException> { RuntimeTimeoutChoice.validate(value) }
    }
}
