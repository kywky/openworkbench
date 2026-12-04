package dev.openworkbench.core.agent

import dev.openworkbench.core.safety.ActionClass
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import org.junit.Test
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import kotlin.test.*

/** Pure fake clients and exception subclasses: no HTTP, vault, Android or live service. */
class ChatFailureDiagnosticsTest {
    private val secret = "fixture-only-secret-provider-body https://private.fixture.invalid/path"

    @Test fun typedClientFailuresPreserveSafeValuesInResultAndLastStopWithoutRetry() = runBlocking {
        val failures = listOf(
            ChatClientException(ChatErrorKind.HTTP, 401),
            ChatClientException(ChatErrorKind.HTTP, 429),
            ChatClientException(ChatErrorKind.PROTOCOL),
            ChatClientException(ChatErrorKind.NETWORK, networkIssue = ChatNetworkIssue.DNS),
        )
        for (failure in failures) {
            var calls = 0
            val loop = AgentLoop(ChatClient { calls++; throw failure })
            val stopped = assertIs<AgentResult.Stopped>(loop.chat("Fixture public question"))
            assertEquals(AgentStopReason.CLIENT_FAILED, stopped.reason)
            assertEquals(ChatFailureDetails(failure.kind, failure.statusCode, failure.networkIssue), stopped.clientFailure)
            assertSame(stopped, loop.lastStop)
            assertEquals(stopped.clientFailure, loop.lastStop?.clientFailure)
            assertEquals(1, calls)
            assertNull(failure.cause)
            assertTrue(failure.suppressed.isEmpty())
            assertFalse(safeDump(stopped).contains(secret))
        }
    }

    @Test fun everyNetworkIssueAndAbsentOptionalDetailsRemainExact() = runBlocking {
        for (issue in ChatNetworkIssue.entries) {
            val loop = AgentLoop(ChatClient { throw ChatClientException(ChatErrorKind.NETWORK, networkIssue = issue) })
            val stopped = assertIs<AgentResult.Stopped>(loop.chat("Fixture question"))
            assertEquals(ChatFailureDetails(ChatErrorKind.NETWORK, networkIssue = issue), stopped.clientFailure)
            assertEquals(issue, loop.lastStop?.clientFailure?.networkIssue)
            assertNull(stopped.clientFailure?.statusCode)
        }
        val legacy = AgentLoop(ChatClient { throw ChatClientException(ChatErrorKind.NETWORK) })
        assertEquals(ChatFailureDetails(ChatErrorKind.NETWORK), assertIs<AgentResult.Stopped>(legacy.chat("Fixture")).clientFailure)
        assertNull(AgentResult.Stopped(AgentStopReason.CLIENT_FAILED, emptyList()).clientFailure)
    }

    @Test fun arbitraryExceptionTextAndCauseNeverBecomeClientFailureDetails() = runBlocking {
        for (failure in listOf(IllegalStateException(secret), IOException(secret, UnknownHostException(secret)))) {
            var calls = 0
            val loop = AgentLoop(ChatClient { calls++; throw failure })
            val stopped = assertIs<AgentResult.Stopped>(loop.chat("Fixture public question"))
            assertEquals(AgentStopReason.CLIENT_FAILED, stopped.reason)
            assertNull(stopped.clientFailure)
            assertNull(loop.lastStop?.clientFailure)
            assertSame(stopped, loop.lastStop)
            assertEquals(1, calls)
            assertFalse(safeDump(stopped).contains("fixture-only-secret"))
            assertFalse(safeDump(stopped).contains("private.fixture.invalid"))
        }
    }

    @Test fun cancellationStillRethrowsAndDoesNotPretendToBeNetworkFailure() = runBlocking {
        val loop = AgentLoop(ChatClient { throw CancellationException(secret) })
        assertFailsWith<CancellationException> { loop.chat("Fixture public question") }
        val stopped = assertNotNull(loop.lastStop)
        assertEquals(AgentStopReason.CANCELLED, stopped.reason)
        assertNull(stopped.clientFailure)
        assertFalse(safeDump(stopped).contains("fixture-only-secret"))
    }

    @Test fun trustedIoTypesMapWithoutReadingMessageCauseOrSubclassText() {
        class Timeout : SocketTimeoutException(secret)
        class Interrupted : InterruptedIOException(secret)
        class Dns : UnknownHostException(secret)
        class Tls : SSLException(secret)
        class Connection : ConnectException(secret)
        class Other : IOException(secret) {
            override val message: String get() = error("Mapping must not inspect messages")
            override fun toString(): String = error("Mapping must not inspect exception text")
        }
        val cases = listOf(
            Timeout() to ChatNetworkIssue.TIMEOUT,
            Interrupted() to ChatNetworkIssue.TIMEOUT,
            Dns() to ChatNetworkIssue.DNS,
            Tls() to ChatNetworkIssue.TLS,
            Connection() to ChatNetworkIssue.CONNECTION,
            Other() to ChatNetworkIssue.OTHER,
            IOException("timeout dns ssl connect", UnknownHostException(secret)) to ChatNetworkIssue.OTHER,
        )
        cases.forEach { (raw, expected) ->
            val issue = chatNetworkIssue(raw)
            assertEquals(expected, issue)
            val safe = ChatClientException(ChatErrorKind.NETWORK, networkIssue = issue)
            assertNull(safe.cause)
            assertTrue(safe.suppressed.isEmpty())
            assertFalse(safe.toString().contains("fixture-only-secret"))
            assertFalse(safe.toString().contains("private.fixture.invalid"))
            assertEquals(ChatFailureDetails(ChatErrorKind.NETWORK, networkIssue = expected).networkIssue, safe.networkIssue)
        }
    }

    @Test fun finishingRemainingToolPairsRetainsDetailsAndLastStop() {
        val first = ToolCall("call_first", "fixture_read", buildJsonObject {})
        val second = ToolCall("call_second", "fixture_read", buildJsonObject {})
        val history = listOf(ChatMessage.user("Fixture public question"),
            ChatMessage.assistant(null, listOf(first, second)), ChatMessage.tool(first.id, "Fixture result"))
        val details = ChatFailureDetails(ChatErrorKind.HTTP, 429)
        val original = AgentResult.Stopped(AgentStopReason.CLIENT_FAILED, history, first, ActionClass.READ, details)
        val loop = AgentLoop(ChatClient { AssistantTurn("Unused") })
        // The normal client-failure path has no unfinished tool calls. Exercise the copy boundary
        // explicitly so a later caller cannot silently drop the newly added diagnostic field.
        val finish = AgentLoop::class.java.getDeclaredMethod("finishStopped", AgentResult.Stopped::class.java,
            List::class.java, Int::class.javaPrimitiveType!!).apply { isAccessible = true }
        val copied = assertIs<AgentResult.Stopped>(finish.invoke(loop, original, listOf(first, second), 1))
        assertEquals(details, copied.clientFailure)
        assertEquals(original.reason, copied.reason)
        assertSame(first, copied.uncertainCall)
        assertEquals(ActionClass.READ, copied.uncertainAction)
        assertEquals(second.id, copied.messages.last().toolCallId)
        assertSame(copied, loop.lastStop)
        ChatJson.validateConversation(copied.messages, ProtocolLimits())
    }

    private fun safeDump(stopped: AgentResult.Stopped): String = listOf(stopped.reason, stopped.state,
        stopped.clientFailure, stopped.messages.map { it.content }, stopped.toString()).toString()
}
