package dev.openworkbench.android

import org.junit.Test
import kotlin.test.*

class ChatHistoryGenerationTest {
    @Test fun laterChatSupersedesPendingRunWithoutWaitingForIt() {
        val gate = ChatHistoryGeneration()
        val pending = gate.begin(); val ordinary = gate.begin()
        assertFalse(gate.accepts(pending)); assertTrue(gate.accepts(ordinary))
        gate.committed(ordinary)
        assertFalse(gate.accepts(pending)); assertFalse(gate.accepts(ordinary))
    }
    @Test fun clearOrConfigurationChangeRejectsOldCompletions() {
        val gate = ChatHistoryGeneration(); val old = gate.begin()
        gate.invalidate(); assertFalse(gate.accepts(old))
        assertFailsWith<IllegalStateException> { gate.committed(old) }
        val fresh = gate.begin(); assertTrue(gate.accepts(fresh))
    }
}
