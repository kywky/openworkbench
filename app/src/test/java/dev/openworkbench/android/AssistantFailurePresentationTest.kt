package dev.openworkbench.android

import dev.openworkbench.core.agent.*
import dev.openworkbench.core.tools.GithubToolOperation
import kotlinx.serialization.json.buildJsonObject
import org.junit.Test
import kotlin.test.*

class AssistantFailurePresentationTest {
    @Test fun httpFailuresExplainAuthenticationPathLimitsAndServerStatusWithoutBody() {
        val expected = mapOf(401 to "认证", 403 to "访问", 404 to "协议", 429 to "额度", 500 to "服务端", 504 to "超时", 413 to "过大")
        expected.forEach { (code, text) ->
            val message = AssistantFailurePresentation.client(ChatFailureDetails(ChatErrorKind.HTTP, code))
            assertTrue(message.contains("HTTP $code"))
            assertTrue(message.contains(text))
        }
        assertFalse(AssistantFailurePresentation.client(ChatFailureDetails(ChatErrorKind.HTTP, 99999)).contains("99999"))
    }

    @Test fun networkAndProtocolFailuresUseOnlySafeTypedClassifications() {
        val expected = mapOf(ChatNetworkIssue.TIMEOUT to "超时", ChatNetworkIssue.DNS to "解析", ChatNetworkIssue.TLS to "证书",
            ChatNetworkIssue.CONNECTION to "无法连接", ChatNetworkIssue.OTHER to "无法确认")
        expected.forEach { (issue, text) ->
            assertTrue(AssistantFailurePresentation.client(ChatFailureDetails(ChatErrorKind.NETWORK, networkIssue = issue)).contains(text))
        }
        assertTrue(AssistantFailurePresentation.client(ChatFailureDetails(ChatErrorKind.PROTOCOL)).contains("Responses"))
        assertTrue(AssistantFailurePresentation.client(ChatFailureDetails(ChatErrorKind.CONTEXT_LIMIT)).contains("限制"))
    }

    @Test fun arbitraryExceptionTextAndUrlAreNeverEchoedAndKnownLocalSecretsAreRedacted() {
        val secret = "fixture-only-secret"
        val raw = "https://private.invalid/?key=$secret server body"
        val message = AssistantFailurePresentation.exception(IllegalStateException(raw), listOf(secret))
        assertFalse(message.contains(secret)); assertFalse(message.contains("private.invalid")); assertFalse(message.contains("server body"))
        val local = AssistantFailurePresentation.exception(UserFacingException("本机检查拒绝 $secret"), listOf(secret))
        assertTrue(local.contains("本机检查")); assertFalse(local.contains(secret))
    }

    @Test fun stoppedResultUsesClientDetailsOrCapturedLocalReasonAndNeverInventsServerDetail() {
        val result = AgentResult.Stopped(AgentStopReason.CLIENT_FAILED, emptyList(),
            clientFailure = ChatFailureDetails(ChatErrorKind.HTTP, 401))
        assertTrue(AssistantFailurePresentation.stopped(result, "Local fixture").contains("401"))
        val localOnly = AgentResult.Stopped(AgentStopReason.CLIENT_FAILED, emptyList())
        assertEquals("Local fixture", AssistantFailurePresentation.stopped(localOnly, "Local fixture"))
        assertTrue(AssistantFailurePresentation.stopped(localOnly).contains("未取得"))
        assertTrue(AssistantFailurePresentation.stopped(AgentResult.Stopped(AgentStopReason.UNKNOWN_WRITE, emptyList())).contains("只读"))
    }

    @Test fun failureReasonPersistsInExactTaskWithoutEnteringMessageHistory() {
        val task = TaskRecord("run", "Fixture", operationName = "model_chat", createdAt = 100)
        val other = TaskRecord("other", "Other", createdAt = 100)
        val line = ChatLine("run", "user", "Fixture question", conversationId = "a")
        val saved = StoredState(tasks = listOf(task, other), messages = listOf(line))
        val reason = AssistantFailurePresentation.client(ChatFailureDetails(ChatErrorKind.HTTP, 429))
        val next = AssistantRunLifecycle.fail(saved, "run", emptySet(), false, false, failureReason = reason)
        assertEquals("failed", next.tasks.first().status)
        assertTrue(next.tasks.first().detail.contains(reason))
        assertEquals(other, next.tasks.last())
        assertEquals(saved.messages, next.messages)
        assertTrue(AssistantFailurePresentation.inlineTask(next.tasks.first()))
    }

    @Test fun concreteReasonNeverDowngradesUnknownRemoteOperationOrRewritesLedger() {
        val op = GithubToolOperation("op", "write", "fixture", 7, "run", "fixture", "unknown", false, buildJsonObject {}, 100)
        val saved = StoredState(tasks = listOf(TaskRecord("run", "Fixture", operationName = "model_chat")), operations = listOf(op))
        val next = AssistantRunLifecycle.fail(saved, "run", emptySet(), false, false, failureReason = "HTTP 500 fixture")
        assertEquals("unknown", next.tasks.single().status)
        assertTrue(next.tasks.single().detail.contains("HTTP 500"))
        assertTrue(next.tasks.single().detail.contains("只读"))
        assertEquals(saved.operations, next.operations)
    }

    @Test fun inlineFailureFilterExcludesSuccessfulRunningAndUnrelatedNativeTasks() {
        for (status in listOf("failed", "unknown", "interrupted", "cancelled")) {
            assertTrue(AssistantFailurePresentation.inlineTask(TaskRecord("run", "Fixture", status = status, operationName = "model_chat")))
            assertFalse(AssistantFailurePresentation.inlineTask(TaskRecord("run", "Fixture", status = status, operationName = "native")))
        }
        for (status in listOf("running", "queued", "completed", "awaiting_approval")) {
            assertFalse(AssistantFailurePresentation.inlineTask(TaskRecord("run", "Fixture", status = status, operationName = "model_chat")))
        }
    }
}
