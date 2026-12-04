package dev.openworkbench.android

import kotlin.test.*
import org.junit.Test

class DetailRequestGateTest {
    private fun gate() = DetailRequestGate()

    @Test fun newerRequestWinsForSameChannelAndKey() {
        val g = gate()
        val older = g.begin("readme", 7, "main", 3)
        val newer = g.begin("readme", 7, "main", 3)
        assertFalse(g.isCurrent(older))
        assertTrue(g.isCurrent(newer))
        assertTrue(g.isCurrent(newer, 7, "main", 3))
    }

    @Test fun contextChangesRejectTokenEvenWhenCallerPassesDifferentContext() {
        val g = gate()
        val token = g.begin("contents", 7, "main", 3)
        assertFalse(g.isCurrent(token, 8, "main", 3))
        assertFalse(g.isCurrent(token, 7, "release", 3))
        assertFalse(g.isCurrent(token, 7, "main", 4))
        assertTrue(g.isCurrent(token, 7, "main", 3))
    }

    @Test fun invalidateAndReturnToSameContextRejectsAbA() {
        val g = gate()
        val firstA = g.begin("history", 7, "main", 3)
        g.invalidateAll()
        val secondA = g.begin("history", 7, "main", 3)
        assertFalse(g.isCurrent(firstA))
        assertTrue(g.isCurrent(secondA))
        assertNotEquals(firstA.requestId, secondA.requestId)
    }

    @Test fun channelsAreIndependent() {
        val g = gate()
        val readme = g.begin("readme", 7, "main", 3)
        val contents = g.begin("contents", 7, "main", 3)
        assertTrue(g.isCurrent(readme))
        assertTrue(g.isCurrent(contents))
        g.begin("readme", 7, "main", 3)
        assertFalse(g.isCurrent(readme))
        assertTrue(g.isCurrent(contents))
    }

    @Test fun branchInvalidationRejectsOlderRead() {
        val g = gate()
        val main = g.begin("readme", 7, "main", 3)
        g.invalidateAll()
        val release = g.begin("readme", 7, "release", 3)
        assertFalse(g.isCurrent(main))
        assertTrue(g.isCurrent(release, 7, "release", 3))
    }

    @Test fun channelInvalidationRejectsOnlyThatChannel() {
        val g = gate()
        val readme = g.begin("readme", 7, "main", 3)
        val actions = g.begin("actions", 7, "main", 3)
        g.invalidate("readme")
        assertFalse(g.isCurrent(readme))
        assertTrue(g.isCurrent(actions))
    }
}
