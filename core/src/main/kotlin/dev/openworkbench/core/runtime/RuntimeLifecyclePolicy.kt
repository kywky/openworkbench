package dev.openworkbench.core.runtime

/** Proof is per task/view: terminate() acceptance or another view's crash is never proof. */
enum class RuntimeStopProof { NOT_DISPATCHED, WORKER_ACKNOWLEDGED, OWN_RENDERER_GONE, NONE }
enum class RuntimeRendererRelation { SAME, DIFFERENT, UNKNOWN }
enum class RuntimeSiblingStopAction { RELEASE_NOT_DISPATCHED, REQUEST_OWN_STOP }

object RuntimeLifecyclePolicy {
    fun mayRelease(workerDispatched: Boolean, proof: RuntimeStopProof): Boolean =
        !workerDispatched || proof == RuntimeStopProof.WORKER_ACKNOWLEDGED || proof == RuntimeStopProof.OWN_RENDERER_GONE

    /** Even a shared renderer requires this sibling's own gone callback or worker stop ACK. */
    fun afterOtherRendererEvent(workerDispatched: Boolean, relation: RuntimeRendererRelation): RuntimeSiblingStopAction =
        when (relation) {
            RuntimeRendererRelation.SAME, RuntimeRendererRelation.DIFFERENT, RuntimeRendererRelation.UNKNOWN ->
                if (workerDispatched) RuntimeSiblingStopAction.REQUEST_OWN_STOP else RuntimeSiblingStopAction.RELEASE_NOT_DISPATCHED
        }
}
