package dev.openworkbench.core.runtime

/** Pure lifecycle decisions, not a substitute for Android's per-WebView renderer-gone callback. */
object RuntimeStopPolicy {
    enum class RendererRelationship { SHARED, DIFFERENT, UNKNOWN }
    enum class RendererLossAction { FINISH_PROVEN_VIEW, REQUEST_OWN_STOP }
    enum class Evidence {
        NOT_DISPATCHED,
        WORKER_TERMINATED_ACK,
        OWN_VIEW_RENDERER_GONE,
        TERMINATE_REQUEST_ACCEPTED,
        UNCONFIRMED,
    }

    const val UNCONFIRMED_MARKER = "interruption_UNCONFIRMED"
    const val UNCONFIRMED_MESSAGE = "$UNCONFIRMED_MARKER: Worker/renderer termination has not been proven; runtime is quarantined. Await its own acknowledgement/renderer-gone callback, or force-stop the app."

    /**
     * Even siblings known to share a process wait for their OWN callback or authenticated ACK.
     * A Java WebViewRenderProcess wrapper is not a stable process identity and proves no sibling's
     * death. The current Android adapter therefore supplies UNKNOWN, never wrapper equality.
     */
    fun rendererLossAction(
        isCallbackView: Boolean,
        relationship: RendererRelationship,
    ): RendererLossAction = if (isCallbackView) RendererLossAction.FINISH_PROVEN_VIEW else when (relationship) {
        RendererRelationship.SHARED, RendererRelationship.DIFFERENT, RendererRelationship.UNKNOWN ->
            RendererLossAction.REQUEST_OWN_STOP
    }

    /** terminate() accepting a request and WebView.destroy() are NOT actual interruption proof. */
    fun mayReleaseAdmission(evidence: Evidence): Boolean = when (evidence) {
        Evidence.NOT_DISPATCHED, Evidence.WORKER_TERMINATED_ACK, Evidence.OWN_VIEW_RENDERER_GONE -> true
        Evidence.TERMINATE_REQUEST_ACCEPTED, Evidence.UNCONFIRMED -> false
    }

    /** Stop-request outcomes never publish VFS changes. Natural, authenticated results stay intact. */
    fun stopOutcome(requested: RuntimeResult, evidence: Evidence): RuntimeResult =
        if (mayReleaseAdmission(evidence)) requested.copy(changedFiles = emptyList())
        else runtimeFailure(requested.id, RuntimeResultStatus.ENGINE_ERROR, UNCONFIRMED_MESSAGE)
}
