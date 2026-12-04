package dev.openworkbench.android

import dev.openworkbench.core.runtime.*
import dev.openworkbench.core.safety.PayloadHash
import dev.openworkbench.core.tools.GithubToolOperation
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Test
import kotlin.test.*

/** Fake in-memory fixtures only: no Android, vault, filesystem, network or clock. */
class LocalCleanupPolicyTest {
    private val all = LocalCleanupOptions(true, true, true, true, true)
    private val none = LocalCleanupOptions(false, false, false, false, false)
    private val archiveOnly = none.copy(archiveFinishedOperationPayloads = true)
    private fun task(id: String, status: String = "completed", inFlight: Boolean = false) =
        TaskRecord(id = id, title = "fake task", status = status, remoteWriteInFlight = inFlight, createdAt = 1)
    private fun result(id: String, status: RuntimeResultStatus = RuntimeResultStatus.SUCCESS) =
        RuntimeResult(id, status, stdout = "fake output", result = "fake result")
    private fun draft(id: String, status: String = "pushed") = DraftBundle(
        id = id, repoId = 42, repository = "fake/repo", branch = "feature", baseBranch = "main",
        baseSha = "base", createBranch = true, title = "fake title",
        changes = listOf(DraftChange("file.txt", "old", "new")), createdAt = 2, state = status,
        commitSha = "commit", pullRequestUrl = "https://example.invalid/pr/1",
    )
    private fun snapshot() = buildJsonObject {
        put("code", "FAKE_SECRET_PAYLOAD".repeat(100)); put("draft_id", "delivered")
    }
    private fun operation(id: String = "operation", status: String = "completed", run: String = "parent", inFlight: Boolean = false) =
        GithubToolOperation(id, "publish_draft", "repo:42:branch:feature", 7, run, "fake-model", status,
            inFlight, snapshot(), 3, sha = "remote-sha", url = "https://example.invalid/commit/1",
            httpStatus = 201, lastError = "audit metadata retained")
    private fun approval(id: String = "approval", status: String = "approved", draftId: String? = null) =
        PendingActionRecord(id, "publish_draft", buildJsonObject {
            put("tool_call", "{\"name\":\"publish_draft\",\"arguments\":{\"draft_id\":\"${draftId.orEmpty()}\"}}")
            put("execution_payload", "{\"draft\":{\"id\":\"${draftId.orEmpty()}\"},\"content\":\"FAKE_APPROVAL_SECRET\"}")
        }, "fake summary", "REMOTE_WRITE", "repo:42:branch:feature", "fake-payload-hash", "fake-model", status)
    private fun preview(state: StoredState, options: LocalCleanupOptions = all) = LocalCleanupPolicy.preview(state, options)
    private fun ids(candidates: List<LocalCleanupCandidate>) = candidates.map { it.id }.toSet()
    private fun reject(state: StoredState, plan: LocalCleanupPlan, runs: Set<String> = emptySet(), tasks: Set<String> = emptySet()) {
        val error = assertFailsWith<IllegalArgumentException> { LocalCleanupPolicy.apply(state, plan, runs, tasks) }
        assertEquals("Cleanup preview is stale or invalid; nothing was changed.", error.message)
    }

    @Test fun defaultsAreNarrowAndDoNotClearChatOrDraftsOrApprovalsOrLedger() {
        val op = operation()
        val original = StoredState(tasks = listOf(task("done")), runtimeResults = listOf(result("done")),
            drafts = listOf(draft("delivered")), operations = listOf(op), pendingActions = listOf(approval()),
            messages = listOf(ChatLine(id = "message", role = "user", text = "keep")))
        val plan = LocalCleanupPolicy.preview(original)
        assertEquals(LocalCleanupOptions(), plan.options)
        assertEquals(LocalCleanupCounts(1, 1), plan.counts)
        val cleaned = LocalCleanupPolicy.apply(original, plan)
        assertTrue(cleaned.tasks.isEmpty()); assertTrue(cleaned.runtimeResults.isEmpty())
        assertEquals(original.messages, cleaned.messages); assertEquals(original.drafts, cleaned.drafts)
        assertEquals(original.pendingActions, cleaned.pendingActions); assertEquals(listOf(op), cleaned.operations)
    }

    @Test fun onlyExplicitTerminalTaskStatusesAreEligible() {
        val terminal = listOf("completed", "failed", "cancelled", "interrupted", "timed_out")
        val retained = listOf("queued", "running", "unknown", "accepted", "awaiting", "awaiting_approval", "pending", "abandoned", "COMPLETED", "future")
        val original = StoredState(tasks = (terminal + retained).map { task(it, it) } + task("inflight", inFlight = true))
        val plan = preview(original)
        assertEquals(terminal.toSet(), ids(plan.finishedTasks))
        val cleaned = LocalCleanupPolicy.apply(original, plan)
        assertEquals(retained.toSet() + "inflight", cleaned.tasks.map { it.id }.toSet())
    }

    @Test fun activeTasksRunsAndUnknownOperationOwnersAreRetained() {
        val op = operation()
        val own = task(op.operationId).copy(verification = op.verificationSnapshot)
        val original = StoredState(tasks = listOf(own, task("parent"), task("runtime")),
            operations = listOf(op), runtimeResults = listOf(result("runtime")))
        val active = LocalCleanupPolicy.preview(original, all, setOf("parent"), setOf("runtime"))
        assertTrue(active.finishedTasks.isEmpty()); assertTrue(active.runtimeResults.isEmpty())
        assertTrue(active.finishedOperationPayloads.isEmpty())
        val uncertain = original.copy(operations = listOf(op.copy(status = "unknown")))
        assertFalse("parent" in ids(preview(uncertain).finishedTasks))
        assertFalse("operation" in ids(preview(uncertain).finishedTasks))
    }

    @Test fun runtimeRequiresCorrespondingKnownTerminalTaskAndValidatedShape() {
        val statuses = listOf("completed", "unknown", "running", "accepted", "future")
        val original = StoredState(tasks = statuses.map { task(it, it) } + task("bad-exit") + task("trusted") + task("invalid-file"),
            runtimeResults = statuses.map { result(it) } + result("orphan") + result("bad-exit").copy(exitCode = 0) +
                result("trusted").copy(untrusted = false) + result("invalid-file").copy(changedFiles = listOf(
                    RuntimeFileChange("../unsafe", RuntimeFileOperation.WRITE, "content"))))
        val plan = preview(original)
        assertEquals(setOf("completed"), ids(plan.runtimeResults))
        assertEquals(setOf("completed"), ids(plan.finishedTasks))
        assertEquals(original.runtimeResults.size - 1, LocalCleanupPolicy.apply(original, plan).runtimeResults.size)
    }

    @Test fun unconfirmedEngineInterruptionIsNeverTerminalProof() {
        val unconfirmed = result("unconfirmed", RuntimeResultStatus.ENGINE_ERROR).copy(message = RuntimeStopPolicy.UNCONFIRMED_MESSAGE)
        val original = StoredState(tasks = listOf(task("unconfirmed", "failed"), task("detail-only", "failed")),
            runtimeResults = listOf(unconfirmed, result("detail-only")))
            .let { it.copy(tasks = it.tasks.map { t -> if (t.id == "detail-only") t.copy(detail = RuntimeStopPolicy.UNCONFIRMED_MARKER) else t }) }
        assertEquals(0, preview(original).counts.total)
        assertSame(original, LocalCleanupPolicy.apply(original, preview(original)))
    }

    @Test fun allValidatedRuntimeStatusesCanBeClearedButOnlyAfterTheirTaskCloses() {
        val results = RuntimeResultStatus.values().map { result("rt_${it.name}", it) }
        val original = StoredState(tasks = results.map { task(it.id, "failed") }, runtimeResults = results)
        assertEquals(results.size, preview(original).counts.runtimeResults)
        assertTrue(LocalCleanupPolicy.apply(original, preview(original)).runtimeResults.isEmpty())
    }

    @Test fun deliveredDraftsAreOptInAndOnlyPushedOrPullRequest() {
        val states = listOf("pushed", "pull_request", "prepared", "local", "local_only", "unknown", "publishing", "accepted", "future")
        val original = StoredState(drafts = states.map { draft(it, it) })
        assertEquals(setOf("pushed", "pull_request"), ids(preview(original).deliveredDrafts))
        assertTrue(LocalCleanupPolicy.preview(original).deliveredDrafts.isEmpty())
        val retained = LocalCleanupPolicy.apply(original, preview(original)).drafts.map { it.state }.toSet()
        assertEquals(states.drop(2).toSet(), retained)
    }

    @Test fun pendingAndUnknownApprovalPayloadStringsProtectDeliveredDrafts() {
        for (status in listOf("pending", "awaiting", "awaiting_approval", "unknown", "future")) {
            val original = StoredState(drafts = listOf(draft("delivered"), draft("unreferenced")),
                pendingActions = listOf(approval(status = status, draftId = "delivered")))
            assertEquals(setOf("unreferenced"), ids(preview(original).deliveredDrafts))
            assertTrue(preview(original).closedApprovals.isEmpty())
        }
    }

    @Test fun activeOrUnresolvedDraftOwnerIsRetained() {
        val original = StoredState(drafts = listOf(draft("delivered")), operations = listOf(operation(status = "accepted")))
        assertTrue(preview(original).deliveredDrafts.isEmpty())
        assertTrue(LocalCleanupPolicy.preview(original.copy(operations = listOf(operation())), all,
            activeRunIds = setOf("parent")).deliveredDrafts.isEmpty())
    }

    @Test fun closedApprovalsRequireExplicitStatusesAndNonactiveOwners() {
        val closed = listOf("approved", "rejected", "invalidated", "interrupted", "cancelled")
        val open = listOf("pending", "awaiting", "awaiting_approval", "unknown", "accepted", "future")
        val original = StoredState(pendingActions = (closed + open).map { approval(it, it) })
        assertEquals(closed.toSet(), ids(preview(original).closedApprovals))
        assertTrue(LocalCleanupPolicy.preview(original, all, activeRunIds = setOf("unrepresented-run")).closedApprovals.isEmpty())
        val owner = original.copy(tasks = listOf(task("running", "running").copy(resource = "repo:42:branch:feature")))
        assertTrue(preview(owner).closedApprovals.isEmpty())
    }

    @Test fun archiveRetainsEveryAuditIdentityAndUpdatesMirroredTaskProof() {
        val op = operation()
        val original = StoredState(operations = listOf(op), tasks = listOf(task("parent"),
            task(op.operationId).copy(verification = op.verificationSnapshot)))
        val plan = preview(original, archiveOnly)
        assertEquals(1, plan.counts.archivedOperationPayloads)
        val cleaned = LocalCleanupPolicy.apply(original, plan)
        val marker = cleaned.operations.single().verificationSnapshot
        assertEquals(setOf("archived", "sha256"), marker.keys)
        assertEquals(true, marker.getValue("archived").jsonPrimitive.boolean)
        // The fixture snapshot has sorted keys, matching canonical JSON hashing.
        assertEquals(PayloadHash.sha256(op.verificationSnapshot.toString()), marker.getValue("sha256").jsonPrimitive.content)
        assertEquals(op.copy(verificationSnapshot = marker), cleaned.operations.single())
        assertEquals(marker, cleaned.tasks.single { it.id == op.operationId }.verification)
        assertEquals(op.verificationSnapshot, original.tasks.single { it.id == op.operationId }.verification)
        assertEquals(0, preview(cleaned, archiveOnly).counts.total)
    }

    @Test fun operationArchiveRequiresClosedStatusNoInflightAndClosedParent() {
        for (status in listOf("completed", "rejected", "abandoned", "accepted", "unknown", "in_flight", "pending", "future")) {
            val op = operation(status = status)
            val original = StoredState(operations = listOf(op), tasks = listOf(task("parent")))
            assertEquals(if (status in setOf("completed", "rejected", "abandoned")) 1 else 0,
                preview(original, archiveOnly).counts.archivedOperationPayloads)
        }
        for (parentStatus in listOf("running", "queued", "awaiting_approval", "awaiting", "pending", "unknown", "accepted", "future")) {
            assertEquals(0, preview(StoredState(operations = listOf(operation()), tasks = listOf(task("parent", parentStatus))),
                archiveOnly).counts.total)
        }
        assertEquals(0, preview(StoredState(operations = listOf(operation(inFlight = true))), archiveOnly).counts.total)
        assertEquals(0, LocalCleanupPolicy.preview(StoredState(operations = listOf(operation())), archiveOnly,
            activeTaskIds = setOf("operation")).counts.total)
    }

    @Test fun uncertainMirrorsSmallSnapshotsAndPendingApprovalAreNotArchived() {
        val op = operation()
        val inconsistent = StoredState(operations = listOf(op), tasks = listOf(task(op.operationId)
            .copy(verification = buildJsonObject { put("different", "proof") })))
        assertEquals(0, preview(inconsistent, archiveOnly).counts.total)
        assertEquals(0, preview(StoredState(operations = listOf(op.copy(verificationSnapshot = buildJsonObject {}))), archiveOnly).counts.total)
        assertEquals(0, preview(StoredState(operations = listOf(op), pendingActions = listOf(approval(status = "pending"))), archiveOnly).counts.total)
    }

    @Test fun optionalNullProofAndMissingParentDoNotPreventSafeClosedOperationArchive() {
        val original = StoredState(operations = listOf(operation()), tasks = listOf(task("operation")))
        val cleaned = LocalCleanupPolicy.apply(original, preview(original, archiveOnly))
        assertNull(cleaned.tasks.single().verification)
        assertTrue(cleaned.operations.single().verificationSnapshot.getValue("archived").jsonPrimitive.boolean)
    }

    @Test fun staleCandidateContentStatusAndInflightRejectTheWholePlan() {
        val original = StoredState(tasks = listOf(task("one"), task("two")), runtimeResults = listOf(result("one")))
        val plan = preview(original)
        for (replacement in listOf(task("one").copy(detail = "new payload"), task("one", "failed"),
                task("one", "running"), task("one", inFlight = true))) {
            val changed = original.copy(tasks = listOf(replacement, task("two")))
            reject(changed, plan)
            assertEquals(2, changed.tasks.size); assertEquals(1, changed.runtimeResults.size)
        }
        reject(original.copy(runtimeResults = listOf(result("one").copy(stdout = "changed"))), plan)
        reject(original, plan, tasks = setOf("one"))
        assertEquals(2, original.tasks.size)
    }

    @Test fun newPendingApprovalDraftRevisionAndNewActiveRunRejectStaleScope() {
        val original = StoredState(drafts = listOf(draft("delivered")), operations = listOf(operation()), tasks = listOf(task("parent")))
        val plan = preview(original)
        reject(original.copy(pendingActions = listOf(approval(status = "pending", draftId = "delivered"))), plan)
        reject(original.copy(drafts = listOf(draft("delivered").copy(changes = listOf(DraftChange("file.txt", "old", "fresh"))))), plan)
        reject(original.copy(operations = listOf(operation().copy(verificationSnapshot = buildJsonObject { put("fresh", "payload".repeat(200)) }))), plan)
        reject(original, plan, runs = setOf("parent"))
        reject(original.copy(tasks = listOf(task("parent", "awaiting_approval"))), plan)
    }

    @Test fun staleApprovalArgumentsAndRelatedMirrorChangeRejectAtomically() {
        val original = StoredState(pendingActions = listOf(approval()), operations = listOf(operation()),
            tasks = listOf(task("parent"), task("operation").copy(verification = snapshot())))
        val plan = preview(original)
        reject(original.copy(pendingActions = listOf(approval().copy(arguments = buildJsonObject { put("new", "arguments") }))), plan)
        reject(original.copy(tasks = original.tasks.map { if (it.id == "operation") it.copy(detail = "changed") else it }), plan)
        reject(original.copy(operations = listOf(operation().copy(status = "rejected"))), plan)
    }

    @Test fun exactSelectionDoesNotSweepNewRecordsAndUnrelatedPreferencesCanChange() {
        val original = StoredState(tasks = listOf(task("confirmed")), drafts = listOf(draft("keep", "local")))
        val plan = preview(original)
        val latest = original.copy(tasks = original.tasks + task("new-finished"),
            preferences = AppPreferences(model = "fresh-model"), drafts = original.drafts + draft("new-delivered"))
        val cleaned = LocalCleanupPolicy.apply(latest, plan)
        assertEquals(listOf("new-finished"), cleaned.tasks.map { it.id })
        assertEquals(latest.drafts, cleaned.drafts)
        assertEquals(latest.preferences, cleaned.preferences)
    }

    @Test fun noMutationAndUnrelatedStateAndMessagesRemainExactlyIntact() {
        val decorations = mutableMapOf("42" to RepoDecoration("group", "note", true, true))
        val originalTasks = mutableListOf(task("done"), task("unknown", "unknown"))
        val proof = buildJsonObject { put("private", "fake private content") }
        val original = StoredState(schemaVersion = 7, preferences = AppPreferences(model = "keep", interests = listOf("kotlin")),
            decorations = decorations, messages = listOf(ChatLine(id = "message", role = "tool", text = "keep", payload = proof)),
            privateAuthorizations = listOf(PrivateAuthorization(42, "model", 7)), selectedRepoId = 42,
            accountId = 7, tasks = originalTasks, drafts = listOf(draft("local", "local")))
        val cleaned = LocalCleanupPolicy.apply(original, preview(original))
        assertEquals(original.copy(tasks = listOf(task("unknown", "unknown"))), cleaned)
        assertEquals(2, originalTasks.size); assertEquals(RepoDecoration("group", "note", true, true), decorations["42"])
        assertEquals(proof, original.messages.single().payload)
    }

    @Test fun optionalFieldsDisabledOptionsAndNoCandidatesAreNoOp() {
        val empty = StoredState()
        assertSame(empty, LocalCleanupPolicy.apply(empty, preview(empty)))
        val original = StoredState(tasks = listOf(task("done")), runtimeResults = listOf(result("done")), drafts = listOf(draft("delivered")))
        assertSame(original, LocalCleanupPolicy.apply(original, preview(original, none)))
        val onlyResults = preview(original, none.copy(clearRuntimeResults = true))
        val cleaned = LocalCleanupPolicy.apply(original, onlyResults)
        assertEquals(original.tasks, cleaned.tasks); assertEquals(original.drafts, cleaned.drafts)
        assertTrue(cleaned.runtimeResults.isEmpty())
    }

    @Test fun ambiguousDuplicateIdsAreNeverCandidates() {
        val original = StoredState(tasks = listOf(task("duplicate"), task("duplicate")),
            runtimeResults = listOf(result("duplicate"), result("duplicate")),
            drafts = listOf(draft("duplicate"), draft("duplicate")),
            operations = listOf(operation(), operation()), pendingActions = listOf(approval(), approval()))
        assertEquals(0, preview(original).counts.total)
    }

    @Test fun planIsDeterministicSerializableBoundedAndContainsNoRawPayload() {
        val op = operation()
        val original = StoredState(tasks = listOf(task("z"), task("a")), operations = listOf(op), drafts = listOf(draft("delivered")),
            pendingActions = listOf(approval()))
        val plan = preview(original)
        val reordered = original.copy(tasks = original.tasks.reversed(), operations = listOf(op.copy(
            verificationSnapshot = JsonObject(op.verificationSnapshot.entries.reversed().associate { it.key to it.value }))))
        // Candidate fingerprints ignore map iteration order; byte estimates retain list order size.
        assertEquals(plan, preview(reordered))
        val encoded = Json.encodeToString(plan)
        assertEquals(plan, Json.decodeFromString<LocalCleanupPlan>(encoded))
        assertFalse(encoded.contains("FAKE_SECRET_PAYLOAD")); assertFalse(encoded.contains("FAKE_APPROVAL_SECRET"))
        assertFalse(plan.toString().contains("fake title")); assertFalse(plan.toString().contains("fake summary"))
        assertEquals(64, plan.payloadHash.length)
        assertTrue(plan.estimatedSerializedBytesReduction > 0)
        assertEquals(plan.estimatedSerializedBytesBefore - plan.estimatedSerializedBytesAfter, plan.estimatedSerializedBytesReduction)
        assertTrue(encoded.length < 6000)
    }

    @Test fun forgedOrAccidentallyModifiedPlanFailsClosedWithoutMutation() {
        val original = StoredState(tasks = listOf(task("one"), task("two")))
        val plan = preview(original)
        reject(original, plan.copy(finishedTasks = plan.finishedTasks.take(1)))
        reject(original, plan.copy(options = none))
        reject(original, plan.copy(payloadHash = "wrong"))
        reject(original.copy(tasks = listOf(task("two"))), plan)
        assertEquals(2, original.tasks.size)
    }
}
