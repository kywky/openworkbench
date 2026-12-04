package dev.openworkbench.core.runtime

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RuntimeStopPolicyTest {
    @Test fun actualGoneCallbackProvesOnlyItsOwnViewRegardlessOfRelationship() {
        RuntimeStopPolicy.RendererRelationship.entries.forEach { relationship ->
            assertEquals(RuntimeStopPolicy.RendererLossAction.FINISH_PROVEN_VIEW,
                RuntimeStopPolicy.rendererLossAction(true, relationship))
        }
    }

    @Test fun sharedRendererSiblingWaitsForItsOwnGoneOrAck() {
        assertEquals(RuntimeStopPolicy.RendererLossAction.REQUEST_OWN_STOP,
            RuntimeStopPolicy.rendererLossAction(false, RuntimeStopPolicy.RendererRelationship.SHARED))
    }

    @Test fun differentRendererSiblingIsNotFinishedWhenAnotherRendererDies() {
        assertEquals(RuntimeStopPolicy.RendererLossAction.REQUEST_OWN_STOP,
            RuntimeStopPolicy.rendererLossAction(false, RuntimeStopPolicy.RendererRelationship.DIFFERENT))
    }

    @Test fun unknownOrJavaWrapperOnlyIdentityIsNotInterruptionProof() {
        assertEquals(RuntimeStopPolicy.RendererLossAction.REQUEST_OWN_STOP,
            RuntimeStopPolicy.rendererLossAction(false, RuntimeStopPolicy.RendererRelationship.UNKNOWN))
    }

    @Test fun acceptedNativeTerminateRequestDoesNotReleaseAdmission() {
        assertFalse(RuntimeStopPolicy.mayReleaseAdmission(RuntimeStopPolicy.Evidence.TERMINATE_REQUEST_ACCEPTED))
        assertFalse(RuntimeStopPolicy.mayReleaseAdmission(RuntimeStopPolicy.Evidence.UNCONFIRMED))
    }

    @Test fun onlyNoDispatchOwnAckOrOwnGoneMayReleaseAdmission() {
        assertTrue(RuntimeStopPolicy.mayReleaseAdmission(RuntimeStopPolicy.Evidence.NOT_DISPATCHED))
        assertTrue(RuntimeStopPolicy.mayReleaseAdmission(RuntimeStopPolicy.Evidence.WORKER_TERMINATED_ACK))
        assertTrue(RuntimeStopPolicy.mayReleaseAdmission(RuntimeStopPolicy.Evidence.OWN_VIEW_RENDERER_GONE))
    }

    @Test fun cancellationWithoutProofReportsEngineErrorNotFalseCancelled() {
        val requested = RuntimeResult("task", RuntimeResultStatus.CANCELLED,
            changedFiles = listOf(RuntimeFileChange("output.txt", RuntimeFileOperation.WRITE, "untrusted")))
        for (evidence in listOf(RuntimeStopPolicy.Evidence.UNCONFIRMED, RuntimeStopPolicy.Evidence.TERMINATE_REQUEST_ACCEPTED)) {
            val outcome = RuntimeStopPolicy.stopOutcome(requested, evidence)
            assertEquals(RuntimeResultStatus.ENGINE_ERROR, outcome.status)
            assertTrue(outcome.message.orEmpty().startsWith(RuntimeStopPolicy.UNCONFIRMED_MARKER))
            assertTrue(outcome.changedFiles.isEmpty())
            assertEquals(null, outcome.exitCode)
            assertTrue(outcome.untrusted)
        }
    }

    @Test fun timeoutWithoutProofIsAlsoUnconfirmedRatherThanAStoppedTask() {
        val outcome = RuntimeStopPolicy.stopOutcome(
            runtimeFailure("task", RuntimeResultStatus.TIMED_OUT, "Wall timeout"), RuntimeStopPolicy.Evidence.UNCONFIRMED)
        assertEquals(RuntimeResultStatus.ENGINE_ERROR, outcome.status)
        assertTrue(outcome.message.orEmpty().startsWith(RuntimeStopPolicy.UNCONFIRMED_MARKER))
    }

    @Test fun actualAckOrGoneRetainsCancellationReasonAndNeverPublishesChanges() {
        val requested = RuntimeResult("task", RuntimeResultStatus.CANCELLED, message = "Caller cancelled",
            changedFiles = listOf(RuntimeFileChange("output.txt", RuntimeFileOperation.DELETE)))
        for (evidence in listOf(RuntimeStopPolicy.Evidence.WORKER_TERMINATED_ACK, RuntimeStopPolicy.Evidence.OWN_VIEW_RENDERER_GONE)) {
            val outcome = RuntimeStopPolicy.stopOutcome(requested, evidence)
            assertEquals(RuntimeResultStatus.CANCELLED, outcome.status)
            assertEquals("Caller cancelled", outcome.message)
            assertTrue(outcome.changedFiles.isEmpty())
        }
    }

    @Test fun noDispatchCancellationAndCodeErrorRemainDistinct() {
        val cancelled = RuntimeStopPolicy.stopOutcome(
            runtimeFailure("task", RuntimeResultStatus.CANCELLED, "No user code dispatched"), RuntimeStopPolicy.Evidence.NOT_DISPATCHED)
        val codeError = RuntimeStopPolicy.stopOutcome(
            runtimeFailure("task", RuntimeResultStatus.CODE_ERROR, "Interpreter returned an error"), RuntimeStopPolicy.Evidence.WORKER_TERMINATED_ACK)
        assertEquals(RuntimeResultStatus.CANCELLED, cancelled.status)
        assertEquals("No user code dispatched", cancelled.message)
        assertEquals(RuntimeResultStatus.CODE_ERROR, codeError.status)
    }
}
