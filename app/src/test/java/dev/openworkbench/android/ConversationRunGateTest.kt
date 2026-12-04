package dev.openworkbench.android

import org.junit.Test
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.*

/** Only immutable fake records and an in-memory gate: no controller, vault or service. */
class ConversationRunGateTest {
    private val scope = "fixture-model-scope"
    private fun line(id: String, role: String = "user") = ChatLine(id, role, "Fixture $id",
        conversationId = "a", modelScope = scope)
    private fun history(lines: List<ChatLine>, grants: List<PrivateAuthorization> = emptyList(), account: Long? = null) =
        ConversationRunGate.safeHistoryLines(StoredState(messages = lines, privateAuthorizations = grants), "a", scope, account)

    @Test fun oneOwnerPerConversationAndLateFinishCannotReleaseNewOwner() {
        val gate = ConversationRunGate()
        assertTrue(gate.reserve("a", "old"))
        assertFalse(gate.reserve("a", "other"))
        assertTrue(gate.reserve("b", "independent"))
        assertFalse(gate.release("a", "other"))
        assertTrue(gate.owns("a", "old"))
        assertTrue(gate.release("a", "old"))
        assertTrue(gate.reserve("a", "new"))
        assertFalse(gate.release("a", "old"))
        assertTrue(gate.owns("a", "new"))
        assertTrue(gate.isBusy("b"))
    }

    @Test fun simultaneousReservationHasExactlyOneWinner() {
        val gate = ConversationRunGate()
        val executor = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        try {
            val results = (1..8).map { index -> executor.submit(Callable {
                assertTrue(start.await(5, TimeUnit.SECONDS))
                "run-$index" to gate.reserve("a", "run-$index")
            }) }
            start.countDown()
            val outcomes = results.map { it.get(5, TimeUnit.SECONDS) }
            val winner = outcomes.single { it.second }.first
            assertTrue(gate.owns("a", winner))
            outcomes.filterNot { it.second }.forEach { assertFalse(gate.release("a", it.first)) }
            assertTrue(gate.owns("a", winner))
        } finally { executor.shutdownNow() }
    }

    @Test fun invalidationDropsAllOwnersButNeverReleasesLaterReservation() {
        val gate = ConversationRunGate()
        gate.reserve("a", "old-a"); gate.reserve("b", "old-b")
        assertEquals(setOf("old-a", "old-b"), gate.invalidate())
        assertFalse(gate.isBusy("a")); assertFalse(gate.isBusy("b"))
        assertTrue(gate.reserve("a", "new-a"))
        assertFalse(gate.release("a", "old-a"))
        assertTrue(gate.owns("a", "new-a"))
        assertFailsWith<IllegalArgumentException> { gate.reserve("", "run") }
        assertFailsWith<IllegalArgumentException> { gate.reserve("a", "") }
    }

    @Test fun historyIsCanonicalOrderedTextWithExactConversationAndModelScope() {
        val safe = listOf(line("first"), line("second", "assistant"))
        val excluded = listOf(line("other-conversation").copy(conversationId = "b"),
            line("other-model").copy(modelScope = "other"),
            line("legacy").copy(historyEligible = false),
            line("queued").copy(status = "queued"),
            line("interrupted").copy(status = "interrupted"),
            line("failed").copy(status = "not_sent"),
            line("tool", "tool").copy(kind = "tool"),
            line("approval", "system").copy(kind = "approval"),
            line("system", "system"))
        assertEquals(safe, history(listOf(safe.first()) + excluded + safe.last()))
    }

    @Test fun privateDerivedHistoryRequiresEveryGrantAndOriginalAccount() {
        val privateLine = line("private-answer", "assistant").copy(privateRepoIds = listOf(11, 22), privacyAccountId = 7)
        val grantA = PrivateAuthorization(11, scope, 7)
        val grantB = PrivateAuthorization(22, scope, 7)
        assertTrue(history(listOf(privateLine), listOf(grantA, grantB), 7).isNotEmpty())
        assertTrue(history(listOf(privateLine), listOf(grantA), 7).isEmpty())
        assertTrue(history(listOf(privateLine), listOf(grantA, grantB), null).isEmpty())
        assertTrue(history(listOf(privateLine), listOf(grantA, grantB), 8).isEmpty())
        assertTrue(history(listOf(privateLine.copy(privacyAccountId = null)), listOf(grantA, grantB), 7).isEmpty())
        assertTrue(history(listOf(privateLine), listOf(grantA, grantB.copy(modelScope = "other")), 7).isEmpty())
        assertTrue(history(listOf(privateLine), listOf(grantA, grantB.copy(accountId = 8)), 7).isEmpty())
        assertEquals(listOf(line("public")), history(listOf(line("public"), privateLine), account = 0))
    }
}
