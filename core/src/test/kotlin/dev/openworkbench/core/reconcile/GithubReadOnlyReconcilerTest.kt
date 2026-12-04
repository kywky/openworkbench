package dev.openworkbench.core.reconcile

import dev.openworkbench.core.github.GithubClient
import dev.openworkbench.core.safety.PayloadHash
import dev.openworkbench.core.tools.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.test.*

class GithubReadOnlyReconcilerTest {
    private lateinit var server: MockWebServer
    private val accountId = 7L
    private val repoId = 42L
    private val base = "a".repeat(40)
    private val attempted = "b".repeat(40)
    private val bigRunId = 9_007_199_254_740_991L
    private val secret = "private_snapshot_key_never_in_results"
    private val runContext = GithubToolRunContext("agent-run", "scope", false, 10)
    @Before fun setup() { server = MockWebServer(); server.start() }
    @After fun teardown() {
        // This module must never perform a mutation, including internal follow-up writes.
        repeat(server.requestCount) { assertEquals("GET", server.takeRequest().method) }
        server.shutdown()
    }
    private fun reconciler() = GithubReadOnlyReconciler(GithubClient({ "test_bearer" }, server.url("/").toString()))
    private fun json(value: String, status: Int = 200) = MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json").setBody(value)
    private fun repo(id: Long = repoId, owner: String = "alice", name: String = "demo", ownerId: Long = 8, fork: Boolean = false, parent: String? = null, source: String? = null, url: String = "https://github.com/$owner/$name") =
        """{"id":$id,"name":"$name","full_name":"$owner/$name","owner":{"id":$ownerId,"login":"$owner"},"fork":$fork,"default_branch":"main","html_url":"$url"${parent?.let { ",\"parent\":$it" }.orEmpty()}${source?.let { ",\"source\":$it" }.orEmpty()}}"""
    private fun identity(id: Long = accountId, repository: String = repo()) {
        server.enqueue(json("""{"id":$id,"login":"bob"}""")); server.enqueue(json(repository))
    }
    private fun ref(sha: String = attempted, branch: String = "task/work") = """{"ref":"refs/heads/$branch","object":{"type":"commit","sha":"$sha"}}"""
    private fun operation(name: String, resource: String, args: JsonObject, sha: String? = null, status: String = "unknown") = GithubToolOperation("op-1", name, resource, accountId, "native-run", "native-ui", status, false, args, 10, sha, "https://evil.invalid/?sig=$secret", lastError = secret)
    private fun native(name: String, suffix: String, sha: String? = null, status: String = "unknown", block: JsonObjectBuilder.() -> Unit = {}) =
        operation(name, "repo:$repoId:$suffix", buildJsonObject { put("repository", "alice/demo"); block() }, sha, status)
    private fun head(name: String = "batch_commit", sha: String? = attempted) = native(name, "branch:task/work", sha) { put("branch", "task/work"); put("base_sha", base) }
    private fun run(name: String = "rerun_action", before: Long? = null) = native(name, "run:$bigRunId", status = "accepted") { put("run_id", bigRunId); before?.let { put("before_attempt", it) } }
    private fun actualRun(status: String, conclusion: String? = null, attempt: Long? = null, id: Long = bigRunId) = """{"id":$id,"status":"$status","head_sha":"$attempted","html_url":"https://github.com/alice/demo/actions/runs/$id"${conclusion?.let { ",\"conclusion\":\"$it\"" }.orEmpty()}${attempt?.let { ",\"run_attempt\":$it" }.orEmpty()}}"""
    private suspend fun inspect(op: GithubToolOperation) = reconciler().inspect(op, accountId)

    @Test fun accountAndRepositoryIdentitiesAreVerifiedBeforeAnyOutcomeReads(): Unit = runBlocking {
        assertIs<ReconciliationResult.Refused>(reconciler().inspect(head().copy(accountId = 99), accountId))
        assertEquals(0, server.requestCount)
        server.enqueue(json("""{"id":99,"login":"bob"}"""))
        assertIs<ReconciliationResult.Refused>(inspect(head())); assertEquals(1, server.requestCount)
        identity(repository = repo(id = 99))
        assertIs<ReconciliationResult.Refused>(inspect(head())); assertEquals(3, server.requestCount)
        identity(repository = repo(name = "renamed"))
        assertIs<ReconciliationResult.Refused>(inspect(head())); assertEquals(5, server.requestCount)
    }

    @Test fun knownAttemptedHeadIsConfirmedButNonmatchNeverClaimsRollback(): Unit = runBlocking {
        val op = head()
        identity(); server.enqueue(json(ref()))
        val confirmed = assertIs<ReconciliationResult.Confirmed>(inspect(op))
        assertEquals(ReconciliationResult.Status.CONFIRMED, confirmed.status)
        assertEquals(attempted, confirmed.sha); assertEquals("https://github.com/alice/demo/commit/$attempted", confirmed.url)
        assertEquals(op, head()) // The reconciler cannot alter the supplied immutable record.
        identity(); server.enqueue(json(ref(base)))
        val observed = assertIs<ReconciliationResult.Observed>(inspect(op))
        assertTrue(observed.note.contains("UNPROVEN")); assertTrue(observed.note.contains("not evidence of rollback")); assertEquals(base, observed.sha)
        assertEquals(6, server.requestCount)
    }

    @Test fun unknownAttemptedCommitCannotBeInferredFromBaseHeadOrStoredUrl(): Unit = runBlocking {
        identity(repository = repo(url = "https://github.com/alice/demo?token=$secret")); server.enqueue(json(ref(base)))
        val result = assertIs<ReconciliationResult.Observed>(inspect(head(sha = null)))
        assertEquals(base, result.sha); assertNull(result.url)
        assertFalse(result.toString().contains(secret)); assertTrue(result.note.contains("UNPROVEN"))
        identity(); server.enqueue(json(ref(base)))
        assertIs<ReconciliationResult.Confirmed>(inspect(head("create_branch", null)))
        identity(); server.enqueue(json(ref(base)))
        val sync = native("sync_fork", "branch:task/work") { put("branch", "task/work") }
        assertIs<ReconciliationResult.Observed>(inspect(sync))
    }

    @Test fun mismatchingRefAndMalformedSnapshotsAreRefusedWithoutEchoingKeysOrContents(): Unit = runBlocking {
        identity(); server.enqueue(json(ref(branch = "different")))
        assertIs<ReconciliationResult.Refused>(inspect(head()))
        val bad = listOf(
            head().copy(name = "delete_repository"),
            head().copy(verificationSnapshot = buildJsonObject { put(secret, secret) }),
            head().copy(sha = secret),
            head().copy(resource = "repo:99:branch:task/work", verificationSnapshot = JsonObject(head().verificationSnapshot + ("repo_id" to JsonPrimitive(repoId)))),
            native("rerun_action", "run:$bigRunId") { put("run_id", bigRunId.toString()) },
            native("rerun_action", "run:$bigRunId") { put("run_id", bigRunId); put("before_attempt", -1) },
            native("star_repository", "star"),
            native("star_repository", "star") { put("starred", "true") }
        )
        for (op in bad) {
            val result = assertIs<ReconciliationResult.Refused>(inspect(op))
            assertFalse(result.toString().contains(secret)); assertNull(result.sha); assertNull(result.url)
        }
        assertEquals(3, server.requestCount)
    }

    @Test fun forkRequiresExactSourceDestinationOwnerNameParentAndBranch(): Unit = runBlocking {
        val source = repo()
        val op = operation("fork_repository", "account:$accountId:fork:copy", buildJsonObject { put("repository", "alice/demo"); put("repo_id", repoId); put("destination_owner", "bob"); put("name", "copy"); put("default_branch_only", true); put("branch", "main") })
        identity(); server.enqueue(json(repo(99, "bob", "copy", accountId, true, source, source))); server.enqueue(json(ref(branch = "main")))
        val ready = assertIs<ReconciliationResult.Confirmed>(inspect(op))
        assertEquals(attempted, ready.sha); assertEquals("https://github.com/bob/copy", ready.url)
        identity(); server.enqueue(json(repo(99, "bob", "copy", accountId, true, repo(id = 123), source)))
        assertIs<ReconciliationResult.Refused>(inspect(op))
        identity(); server.enqueue(json(repo(99, "bob", "copy", 123, true, source, source)))
        assertIs<ReconciliationResult.Refused>(inspect(op))
        identity(); server.enqueue(json(repo(99, "bob", "copy", accountId, true)))
        assertIs<ReconciliationResult.Pending>(inspect(op))
        identity(); server.enqueue(json(repo(99, "bob", "copy", accountId, true, source, repo(id = 123))))
        assertIs<ReconciliationResult.Refused>(inspect(op))
        identity(); server.enqueue(json(repo(99, "bob", "copy", accountId, true, source, source))); server.enqueue(json(ref(branch = "other")))
        assertIs<ReconciliationResult.Refused>(inspect(op))
        assertEquals(20, server.requestCount)
    }

    @Test fun starOnlyConfirmsKnownDesiredCurrentStateNotHistoricalOrdering(): Unit = runBlocking {
        val op = native("star_repository", "star") { put("starred", false) }
        identity(); server.enqueue(json("", 404))
        val matched = assertIs<ReconciliationResult.Confirmed>(inspect(op))
        assertTrue(matched.note.contains("Historical ordering is unproven"))
        identity(); server.enqueue(json("", 204))
        assertIs<ReconciliationResult.Observed>(inspect(op))
    }

    @Test fun cancellationRequiresActualCancelledConclusionNotCommandAcceptance(): Unit = runBlocking {
        identity(); server.enqueue(json(actualRun("in_progress", attempt = 2)))
        assertIs<ReconciliationResult.Observed>(inspect(run("cancel_action")))
        identity(); server.enqueue(json(actualRun("completed", "success", 2)))
        assertIs<ReconciliationResult.Observed>(inspect(run("cancel_action")))
        identity(); server.enqueue(json(actualRun("completed", "cancelled", 2)))
        assertIs<ReconciliationResult.Confirmed>(inspect(run("cancel_action")))
    }

    @Test fun rerunOnlyConfirmsAttemptAdvanceWhenBeforeAttemptWasActuallyRecorded(): Unit = runBlocking {
        identity(); server.enqueue(json(actualRun("completed", "success", 10)))
        assertIs<ReconciliationResult.Observed>(inspect(run()))
        identity(); server.enqueue(json(actualRun("queued", attempt = 3)))
        val advanced = assertIs<ReconciliationResult.Confirmed>(inspect(run(before = 2)))
        assertTrue(advanced.note.contains("success/completion"))
        identity(); server.enqueue(json(actualRun("completed", "success", 2)))
        assertIs<ReconciliationResult.Observed>(inspect(run(before = 2)))
        identity(); server.enqueue(json(actualRun("in_progress")))
        assertIs<ReconciliationResult.Observed>(inspect(run(before = 2)))
        identity(); server.enqueue(json(actualRun("completed", "cancelled", 3, id = bigRunId - 1)))
        assertIs<ReconciliationResult.Refused>(inspect(run(before = 2)))
        assertEquals(15, server.requestCount)
    }

    @Test fun workflowDispatchWithoutRunIdIsObservedUnprovenNeverCompletion(): Unit = runBlocking {
        identity(); server.enqueue(json("""{"id":55,"state":"active","html_url":"https://github.com/alice/demo/actions/workflows/55"}"""))
        val op = native("dispatch_workflow", "branch:main", status = "accepted") { put("workflow_id", 55); put("branch", "main"); put("inputs", buildJsonObject { put("text", secret) }) }
        val result = assertIs<ReconciliationResult.Observed>(inspect(op))
        assertTrue(result.note.contains("no recorded run ID")); assertFalse(result.toString().contains(secret))
        assertEquals(3, server.requestCount)
    }

    @Test fun failedReadLeavesOutcomeUnprovenAndNeverExposesRawError(): Unit = runBlocking {
        identity(); server.enqueue(json("""{"message":"$secret"}""", 403))
        val result = assertIs<ReconciliationResult.Pending>(inspect(head()))
        assertTrue(result.note.contains("UNPROVEN")); assertFalse(result.toString().contains(secret)); assertNull(result.sha); assertNull(result.url)
        assertEquals(3, server.requestCount)
    }

    private fun toolOperation(stage: String, draft: GithubPreparedDraft? = null, args: JsonObject = buildJsonObject { put("starred", true) }): GithubToolOperation {
        val publishing = draft != null
        val resource = if (publishing) "repo:$repoId:branch:${draft!!.branch}" else "repo:$repoId:star"
        val plan = GithubToolPlan(runContext, GithubToolAccount(accountId, "bob"), if (publishing) "publish_draft" else stage, if (publishing) "publish" else "write", GithubToolRepository(repoId, "alice/demo", true, "main"), args, draft?.branch, draft?.baseSha, draft, draftRevision = draft?.revision(), resource = resource, callId = "call-1")
        val snapshot = buildJsonObject {
            put("stage", stage); put("plan", toolJson.encodeToJsonElement(plan)); put("plan_hash", PayloadHash.sha256(toolJson.encodeToString(plan)))
            draft?.let { put("stage_draft", toolJson.encodeToJsonElement(it.copy(state = "publishing"))) }
        }
        return GithubToolOperation("tool-1", stage, resource, accountId, runContext.runId, runContext.modelScope, "unknown", false, snapshot, 10, if (stage == "batch_commit") attempted else null)
    }

    @Test fun authenticEncodedToolPlanAndStageDraftAreReadWithoutReturningDraftContent(): Unit = runBlocking {
        val draft = GithubPreparedDraft("draft-1", repoId, "alice/demo", "task/work", "main", base, true, "delivery", listOf(GithubDraftChange("file.kt", "before", secret, base)), 10)
        val commit = toolOperation("batch_commit", draft, buildJsonObject { put("draft_id", draft.id); put("revision", draft.revision()); put("mode", "push") })
        identity(); server.enqueue(json(ref()))
        val result = assertIs<ReconciliationResult.Confirmed>(inspect(commit))
        assertEquals(attempted, result.sha); assertFalse(result.toString().contains(secret))
        identity(); server.enqueue(json(ref(base)))
        assertIs<ReconciliationResult.Confirmed>(inspect(toolOperation("create_branch", draft, buildJsonObject { put("draft_id", draft.id); put("revision", draft.revision()); put("mode", "push") })))
        identity(); server.enqueue(json("", 204))
        assertIs<ReconciliationResult.Confirmed>(inspect(toolOperation("star_repository")))
        assertEquals(9, server.requestCount)
    }

    @Test fun malformedEncodedPlanStageDraftAccountAndHashAreRefusedWithoutReads(): Unit = runBlocking {
        val valid = toolOperation("star_repository")
        val badHash = JsonObject(valid.verificationSnapshot + ("plan_hash" to JsonPrimitive(secret)))
        val badStage = JsonObject(valid.verificationSnapshot + ("stage" to JsonPrimitive("batch_commit")))
        for (bad in listOf(valid.copy(verificationSnapshot = badHash), valid.copy(verificationSnapshot = badStage), valid.copy(runId = "different"), valid.copy(resource = "repo:99:star"))) {
            val result = assertIs<ReconciliationResult.Refused>(inspect(bad))
            assertFalse(result.toString().contains(secret))
        }
        assertEquals(0, server.requestCount)
    }
}
