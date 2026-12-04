package dev.openworkbench.android

import dev.openworkbench.core.runtime.RuntimeResult
import dev.openworkbench.core.runtime.RuntimeStopPolicy
import dev.openworkbench.core.runtime.RuntimeValidation
import dev.openworkbench.core.safety.PayloadHash
import dev.openworkbench.core.tools.GithubToolOperation
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

@Serializable
data class LocalCleanupOptions(
    val clearFinishedTasks: Boolean = true,
    val clearRuntimeResults: Boolean = true,
    val clearDeliveredDrafts: Boolean = false,
    val archiveFinishedOperationPayloads: Boolean = false,
    val clearClosedApprovals: Boolean = false,
)

/** Only opaque IDs and hashes: never titles, credentials, code or approval arguments. */
@Serializable
data class LocalCleanupCandidate(
    val id: String,
    val entityHash: String,
    val payloadHash: String,
    val dependencyHash: String,
)

@Serializable
data class LocalCleanupCounts(
    val finishedTasks: Int = 0,
    val runtimeResults: Int = 0,
    val deliveredDrafts: Int = 0,
    val archivedOperationPayloads: Int = 0,
    val closedApprovals: Int = 0,
) {
    val total: Int get() = finishedTasks + runtimeResults + deliveredDrafts + archivedOperationPayloads + closedApprovals
}

@Serializable
data class LocalCleanupPlan(
    val options: LocalCleanupOptions,
    val finishedTasks: List<LocalCleanupCandidate> = emptyList(),
    val runtimeResults: List<LocalCleanupCandidate> = emptyList(),
    val deliveredDrafts: List<LocalCleanupCandidate> = emptyList(),
    val finishedOperationPayloads: List<LocalCleanupCandidate> = emptyList(),
    val closedApprovals: List<LocalCleanupCandidate> = emptyList(),
    val counts: LocalCleanupCounts = LocalCleanupCounts(),
    val estimatedSerializedBytesBefore: Long = 0,
    val estimatedSerializedBytesAfter: Long = 0,
    val estimatedSerializedBytesReduction: Long = 0,
    val payloadHash: String = "",
) {
    override fun toString(): String = "LocalCleanupPlan(counts=$counts, estimatedSerializedBytesReduction=$estimatedSerializedBytesReduction, payloadHash=$payloadHash, contents=redacted)"
}

/**
 * Pure, explicitly requested local retention policy. No clock, Android, network or storage access.
 * The caller must display the preview, obtain user confirmation, then apply under its state lock
 * with FRESH active actor IDs. A plan is not permission to execute/publish/replay anything.
 * Estimates describe UTF-8 JSON with defaults/nulls, NOT freed OS storage or vault capacity.
 */
object LocalCleanupPolicy {
    private val json = Json { encodeDefaults = true; explicitNulls = true }
    private val terminalTasks = setOf("completed", "failed", "cancelled", "interrupted", "timed_out")
    private val closedOperations = setOf("completed", "rejected", "abandoned")
    private val closedApprovals = setOf("approved", "rejected", "invalidated", "interrupted", "cancelled")
    private const val REJECTED = "Cleanup preview is stale or invalid; nothing was changed."

    fun preview(
        state: StoredState,
        options: LocalCleanupOptions = LocalCleanupOptions(),
        activeRunIds: Set<String> = emptySet(),
        activeTaskIds: Set<String> = emptySet(),
    ): LocalCleanupPlan {
        val guard = Guard(state, activeRunIds + activeTaskIds)
        val tasks = if (options.clearFinishedTasks) state.tasks.filter(guard::taskEligible).map {
            candidate(it.id, element(it), it.verification ?: element(it), guard.taskDependencies(it))
        }.sortedBy { it.id } else emptyList()
        val results = if (options.clearRuntimeResults) state.runtimeResults.filter(guard::runtimeEligible).map {
            candidate(it.id, element(it), element(it), guard.taskDependencies(guard.tasks.getValue(it.id)))
        }.sortedBy { it.id } else emptyList()
        val drafts = if (options.clearDeliveredDrafts) state.drafts.filter(guard::draftEligible).map {
            candidate(it.id, element(it), element(it.changes), guard.relatedDependencies(it.id, "repo:${it.repoId}:", it.repository))
        }.sortedBy { it.id } else emptyList()
        val operations = if (options.archiveFinishedOperationPayloads) state.operations.filter(guard::operationEligible).filter {
            val marker = archive(it.verificationSnapshot)
            bytes(it.verificationSnapshot) > bytes(marker) && "archived" !in it.verificationSnapshot
        }.map {
            candidate(it.operationId, element(it), it.verificationSnapshot, guard.operationDependencies(it))
        }.sortedBy { it.id } else emptyList()
        val approvals = if (options.clearClosedApprovals) state.pendingActions.filter(guard::approvalEligible).map {
            candidate(it.id, element(it), it.arguments, guard.relatedDependencies(it.id, it.resource))
        }.sortedBy { it.id } else emptyList()
        val plan = LocalCleanupPlan(options, tasks, results, drafts, operations, approvals,
            LocalCleanupCounts(tasks.size, results.size, drafts.size, operations.size, approvals.size))
        val before = bytes(element(state))
        val after = if (plan.counts.total == 0) before else bytes(element(transform(state, plan)))
        val estimated = plan.copy(estimatedSerializedBytesBefore = before, estimatedSerializedBytesAfter = after,
            estimatedSerializedBytesReduction = before - after)
        return estimated.copy(payloadHash = planHash(estimated))
    }

    /** Rechecks all candidates BEFORE constructing a result; any mismatch rejects atomically. */
    fun apply(
        state: StoredState,
        plan: LocalCleanupPlan,
        activeRunIds: Set<String> = emptySet(),
        activeTaskIds: Set<String> = emptySet(),
    ): StoredState {
        require(plan.payloadHash == planHash(plan)) { REJECTED }
        require(plan.counts == LocalCleanupCounts(plan.finishedTasks.size, plan.runtimeResults.size,
            plan.deliveredDrafts.size, plan.finishedOperationPayloads.size, plan.closedApprovals.size)) { REJECTED }
        val fresh = preview(state, plan.options, activeRunIds, activeTaskIds)
        checkScope(plan.finishedTasks, fresh.finishedTasks)
        checkScope(plan.runtimeResults, fresh.runtimeResults)
        checkScope(plan.deliveredDrafts, fresh.deliveredDrafts)
        checkScope(plan.finishedOperationPayloads, fresh.finishedOperationPayloads)
        checkScope(plan.closedApprovals, fresh.closedApprovals)
        // New unrelated eligible records are NEVER added to the user's confirmed scope.
        return if (plan.counts.total == 0) state else transform(state, plan)
    }

    private fun checkScope(planned: List<LocalCleanupCandidate>, fresh: List<LocalCleanupCandidate>) {
        require(planned.map { it.id }.distinct().size == planned.size) { REJECTED }
        val byId = fresh.associateBy { it.id }
        require(planned.all { byId[it.id] == it }) { REJECTED }
    }

    private fun transform(state: StoredState, plan: LocalCleanupPlan): StoredState {
        val taskIds = plan.finishedTasks.map { it.id }.toSet()
        val resultIds = plan.runtimeResults.map { it.id }.toSet()
        val draftIds = plan.deliveredDrafts.map { it.id }.toSet()
        val approvalIds = plan.closedApprovals.map { it.id }.toSet()
        val operationIds = plan.finishedOperationPayloads.map { it.id }.toSet()
        val markers = state.operations.filter { it.operationId in operationIds }
            .associate { it.operationId to archive(it.verificationSnapshot) }
        return state.copy(
            tasks = state.tasks.filterNot { it.id in taskIds }.map { task ->
                val marker = markers[task.id]
                if (marker != null && task.verification != null) task.copy(verification = marker) else task
            },
            runtimeResults = state.runtimeResults.filterNot { it.id in resultIds },
            drafts = state.drafts.filterNot { it.id in draftIds },
            pendingActions = state.pendingActions.filterNot { it.id in approvalIds },
            operations = state.operations.map { operation ->
                markers[operation.operationId]?.let { operation.copy(verificationSnapshot = it) } ?: operation
            },
        )
    }

    private class Guard(val state: StoredState, val active: Set<String>) {
        val tasks = unique(state.tasks) { it.id }
        private val results = unique(state.runtimeResults) { it.id }
        private val drafts = unique(state.drafts) { it.id }
        private val operations = unique(state.operations) { it.operationId }
        private val approvals = unique(state.pendingActions) { it.id }
        // Unknown approval statuses are unresolved too; never infer closure from !pending.
        private val openApprovals = state.pendingActions.filter { it.status !in closedApprovals }
        private fun basicTask(task: TaskRecord) = task.id.isNotBlank() && tasks[task.id] == task &&
            task.status in terminalTasks && !task.remoteWriteInFlight && task.id !in active &&
            !task.detail.contains(RuntimeStopPolicy.UNCONFIRMED_MARKER)
        private fun relatedOperations(task: TaskRecord) = state.operations.filter {
            it.operationId == task.id || it.runId == task.id
        }
        private fun closedContext(operation: GithubToolOperation): Boolean {
            if (operation.operationId.isBlank() || operations[operation.operationId] != operation ||
                operation.status !in closedOperations || operation.inFlight ||
                operation.operationId in active || operation.runId in active) return false
            val own = tasks[operation.operationId]
            if (state.tasks.any { it.id == operation.operationId } && own == null) return false
            if (own != null && !(basicTask(own) || (own.status == "abandoned" &&
                        operation.status == "abandoned" && !own.remoteWriteInFlight && own.id !in active))) return false
            if (operation.runId != operation.operationId) {
                val parent = tasks[operation.runId]
                if (state.tasks.any { it.id == operation.runId } && parent == null) return false
                if (parent != null && !basicTask(parent)) return false
            }
            return true
        }
        fun taskEligible(task: TaskRecord): Boolean = basicTask(task) &&
            relatedOperations(task).all(::closedContext) &&
            state.runtimeResults.filter { it.id == task.id }.all { results[it.id] == it && provenResult(it) } &&
            openApprovals.none { references(it, task.id) || sameResource(it.resource, task.resource) }

        private fun provenResult(result: RuntimeResult): Boolean =
            !listOf(result.message.orEmpty(), result.stderr, result.stdout, result.result.orEmpty())
                .any { it.contains(RuntimeStopPolicy.UNCONFIRMED_MARKER) } &&
                runCatching { RuntimeValidation.validateResult(result, result.id) }.isSuccess

        fun runtimeEligible(result: RuntimeResult): Boolean = result.id.isNotBlank() &&
            results[result.id] == result && result.id !in active && provenResult(result) &&
            tasks[result.id]?.let(::taskEligible) == true

        fun draftEligible(draft: DraftBundle): Boolean {
            if (draft.id.isBlank() || drafts[draft.id] != draft || draft.id in active ||
                draft.state !in setOf("pushed", "pull_request")) return false
            if (openApprovals.any { references(it, draft.id) }) return false
            if (state.operations.any { operation ->
                    (operation.verificationSnapshot.toString().contains(draft.id) ||
                        operation.resource.startsWith("repo:${draft.repoId}:")) && !closedContext(operation)
                }) return false
            if (active.any { id -> id !in tasks && state.operations.none { it.runId == id || it.operationId == id } }) return false
            return state.tasks.none { task ->
                (task.resource == draft.repository || task.resource.startsWith("repo:${draft.repoId}:") ||
                    (task.id in active && task.resource.isBlank())) && !basicTask(task)
            }
        }

        fun operationEligible(operation: GithubToolOperation): Boolean {
            if (!closedContext(operation)) return false
            if (openApprovals.any { references(it, operation.operationId) || references(it, operation.runId) ||
                    sameResource(it.resource, operation.resource) }) return false
            if (state.operations.any { it.operationId != operation.operationId &&
                    sameResource(it.resource, operation.resource) && !closedContext(it) }) return false
            val own = tasks[operation.operationId]
            // Never compact contradictory mirrored proof; a null optional verification has no payload.
            return own?.verification == null || own.verification == operation.verificationSnapshot
        }

        fun approvalEligible(approval: PendingActionRecord): Boolean {
            if (approval.id.isBlank() || approvals[approval.id] != approval || approval.status !in closedApprovals ||
                active.any { references(approval, it) }) return false
            if (state.tasks.any { task -> !basicTask(task) &&
                    (references(approval, task.id) || references(approval, task.resource) || sameResource(approval.resource, task.resource) ||
                        (task.id in active && task.resource.isBlank())) }) return false
            if (state.operations.any { operation -> !closedContext(operation) &&
                    (references(approval, operation.operationId) || references(approval, operation.runId) ||
                        sameResource(approval.resource, operation.resource)) }) return false
            // Approval records have no owner-run field. An unrepresented active actor is ambiguous.
            return active.none { id -> id !in tasks && state.operations.none { it.runId == id || it.operationId == id } }
        }

        fun taskDependencies(task: TaskRecord): JsonElement = buildJsonObject {
            put("task", element(task))
            put("operations", JsonArray(relatedOperations(task).sortedBy { it.operationId }.map { element(it) }))
            put("results", JsonArray(state.runtimeResults.filter { it.id == task.id }.sortedBy { it.id }.map { element(it) }))
        }
        fun operationDependencies(operation: GithubToolOperation): JsonElement = buildJsonObject {
            put("owner", tasks[operation.operationId]?.let { element(it) } ?: JsonNull)
            put("parent", tasks[operation.runId]?.let { element(it) } ?: JsonNull)
            put("related", relatedDependencies(operation.operationId, operation.resource, operation.runId))
        }
        fun relatedDependencies(id: String, resource: String, otherResource: String = ""): JsonElement = buildJsonObject {
            put("tasks", JsonArray(state.tasks.filter {
                it.id == id || it.id == otherResource || sameResource(it.resource, resource) || sameResource(it.resource, otherResource)
            }.sortedBy { it.id }.map { element(it) }))
            put("operations", JsonArray(state.operations.filter {
                it.operationId == id || it.runId == id || it.verificationSnapshot.toString().contains(id) ||
                    sameResource(it.resource, resource) || sameResource(it.resource, otherResource)
            }.sortedBy { it.operationId }.map { element(it) }))
            put("approvals", JsonArray(state.pendingActions.filter {
                references(it, id) || sameResource(it.resource, resource) || sameResource(it.resource, otherResource)
            }.sortedBy { it.id }.map { element(it) }))
        }
    }

    private fun references(approval: PendingActionRecord, id: String): Boolean = id.isNotBlank() &&
        (approval.id == id || approval.resource.contains(id) || approval.arguments.toString().contains(id))
    private fun sameResource(a: String, b: String): Boolean = a.isNotBlank() && b.isNotBlank() &&
        (a == b || a.startsWith(b) || b.startsWith(a))
    private fun <T> unique(items: List<T>, id: (T) -> String): Map<String, T> =
        items.groupBy(id).mapNotNull { (key, values) -> values.singleOrNull()?.let { key to it } }.toMap()
    private inline fun <reified T> element(value: T): JsonElement = json.encodeToJsonElement(value)
    private fun canonical(value: JsonElement): JsonElement = when (value) {
        is JsonObject -> JsonObject(value.toSortedMap().mapValues { canonical(it.value) })
        is JsonArray -> JsonArray(value.map(::canonical))
        else -> value
    }
    private fun hash(value: JsonElement): String = PayloadHash.sha256(canonical(value).toString())
    private fun bytes(value: JsonElement): Long = canonical(value).toString().toByteArray(Charsets.UTF_8).size.toLong()
    private fun candidate(id: String, entity: JsonElement, payload: JsonElement, dependency: JsonElement) =
        LocalCleanupCandidate(id, hash(entity), hash(payload), hash(dependency))
    private fun archive(snapshot: JsonObject): JsonObject = buildJsonObject {
        put("archived", true)
        put("sha256", hash(snapshot))
    }
    private fun planHash(plan: LocalCleanupPlan): String = hash(element(plan.copy(payloadHash = "")))
}
