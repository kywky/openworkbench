package dev.openworkbench.core.tools

import dev.openworkbench.core.agent.*
import dev.openworkbench.core.github.GithubClient
import dev.openworkbench.core.safety.ActionClass
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.test.*

/** All remote results below are HTTP fixtures, never substitutes for production tools. */
class GithubToolExecutorTest {
    private val base = "a".repeat(40)
    private val oldBlob = "b".repeat(40)
    private val tree = "c".repeat(40)
    private val newBlob = "d".repeat(40)
    private val commit = "e".repeat(40)
    private lateinit var server: MockWebServer
    private lateinit var state: PersistentState
    private lateinit var host: FakeHost
    private lateinit var executor: GithubToolExecutor
    private val writes = CopyOnWriteArrayList<ObservedWrite>()
    private val sentAuthorization = CopyOnWriteArrayList<Boolean>()
    private val requestPaths = CopyOnWriteArrayList<String>()
    private val requestQueries = CopyOnWriteArrayList<String>()
    private var fixtureRunId = 9L
    private val refs = mutableMapOf<String, String>()
    private var privateRepo = false
    private var originalBytes = "old\n".toByteArray()
    private var declaredSize: Long? = null
    private var contentPath = "file.kt"
    private var writeResponse: ((String, String) -> MockResponse?)? = null
    private var repoReadHook: (() -> Unit)? = null
    private var forkRepo = false
    private var finalRefResponse: ((String) -> MockResponse?)? = null
    private val finalBranchReads = CopyOnWriteArrayList<ObservedBranchRead>()

    private data class ObservedBranchRead(val path: String, val operation: GithubToolOperation)
    private data class ObservedWrite(val method: String, val path: String, val body: JsonObject?, val operation: GithubToolOperation?)
    private class PersistentState {
        val drafts = linkedMapOf<String, GithubPreparedDraft>()
        val operations = linkedMapOf<String, GithubToolOperation>()
        val grants = linkedSetOf<Triple<Long, Long, String>>()
        val outputs = mutableListOf<JsonObject>()
    }
    /** A fresh FakeHost can reconnect to the same persistent state after an executor restart. */
    private class FakeHost(val state: PersistentState) : GithubToolHost {
        override var context = GithubToolRunContext("run-1", "endpoint/model", true, 123L)
        var account = GithubToolAccount(7, "alice")
        var signedOut = false
        var selected = GithubToolRepository(11, "alice/demo", false, "main")
        var uiSelected = GithubToolRepository(99, "alice/other", false, "main")
        var current = true
        var failSave = false
        var failGrant = false
        var failCreate = false
        var failUpdates = false
        var onCreate: (() -> Unit)? = null
        var onSave: ((GithubPreparedDraft) -> Unit)? = null
        var enrichOutput = false
        var revokeGrantsOnEmit = false
        var saves = 0
        var grantSaves = 0
        override fun isRunCurrent() = current
        override suspend fun currentAccount(): GithubToolAccount? = account.takeUnless { signedOut }
        override suspend fun resolveRepository(selector: String) = selected.takeIf { selector == "selected" || selector == it.fullName }
        override suspend fun hasPrivateGrant(repoId: Long, accountId: Long, modelScope: String) = synchronized(state) { Triple(repoId, accountId, modelScope) in state.grants }
        override suspend fun persistPrivateGrant(grant: GithubPrivateGrant): Boolean {
            grantSaves++
            if (failGrant) return false
            synchronized(state) { state.grants += Triple(grant.repoId, grant.accountId, grant.modelScope) }
            return true
        }
        override suspend fun loadDraft(id: String) = synchronized(state) { state.drafts[id] }
        override suspend fun saveDraft(draft: GithubPreparedDraft, expectedRevision: String?): Boolean = synchronized(state) {
            saves++
            onSave?.invoke(draft)
            if (failSave || state.drafts[draft.id]?.revision() != expectedRevision) false
            else { state.drafts[draft.id] = draft; true }
        }
        override suspend fun recordOperation(operation: GithubToolOperation, createOnly: Boolean): Boolean = synchronized(state) {
            if (createOnly) {
                if (failCreate || operation.operationId in state.operations || state.operations.values.any { it.resource == operation.resource && unresolved(it) }) return@synchronized false
                state.operations[operation.operationId] = operation
                onCreate?.invoke()
                true
            } else {
                val previous = state.operations[operation.operationId] ?: return@synchronized false
                if (failUpdates || previous.copy(status = operation.status, inFlight = operation.inFlight, sha = operation.sha, url = operation.url, httpStatus = operation.httpStatus, lastError = operation.lastError) != operation) false
                else { state.operations[operation.operationId] = operation; true }
            }
        }
        override suspend fun unresolvedOperation(resource: String) = synchronized(state) { state.operations.values.firstOrNull { it.resource == resource && unresolved(it) } }
        override suspend fun emitTool(toolCallId: String, toolName: String, output: JsonObject): JsonObject {
            synchronized(state) { state.outputs += output; if (revokeGrantsOnEmit) state.grants.clear() }
            return if (enrichOutput) JsonObject(output + ("private_context" to JsonPrimitive("do not share"))) else output
        }
        override suspend fun runtimeCapabilities() = buildJsonObject { put("shell_execution", false); put("test_execution", false); put("github_api", true) }
        private fun unresolved(op: GithubToolOperation) = op.inFlight || op.status in setOf("pending", "in_flight", "accepted", "unknown")
    }

    @Before fun setup() {
        state = PersistentState(); host = FakeHost(state); refs["main"] = base
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                sentAuthorization += request.getHeader("Authorization") != null
                val url = requireNotNull(request.requestUrl)
                val path = url.encodedPath
                requestPaths += path
                requestQueries += url.query ?: ""
                if (request.method != "GET") {
                    val text = request.body.readUtf8()
                    val body = if (text.isBlank()) null else toolJson.parseToJsonElement(text).jsonObject
                    val ledger = synchronized(state) { state.operations.values.lastOrNull { it.inFlight } }
                    writes += ObservedWrite(requireNotNull(request.method), path, body, ledger)
                    writeResponse?.invoke(requireNotNull(request.method), path)?.let { return it }
                    return when {
                        path == "/user/starred/alice/demo" -> json("", 204)
                        path.endsWith("/git/refs") -> { val branch = body!!.getValue("ref").jsonPrimitive.content.removePrefix("refs/heads/"); refs[branch] = base; json(ref(base, branch), 201) }
                        path.endsWith("/git/blobs") -> json("""{"sha":"$newBlob"}""", 201)
                        path.endsWith("/git/trees") -> json("""{"sha":"$tree"}""", 201)
                        path.endsWith("/git/commits") -> json("""{"sha":"$commit","tree":{"sha":"$tree"},"html_url":"https://github.com/alice/demo/commit/$commit"}""", 201)
                        path.contains("/git/refs/heads/") -> { val branch = path.substringAfter("/git/refs/heads/"); refs[branch] = commit; json(ref(commit, branch)) }
                        path.endsWith("/pulls") -> json("""{"number":42,"state":"open","title":"Task","html_url":"https://github.com/alice/demo/pull/42","head":{"ref":"task/one","sha":"$commit"}}""", 201)
                        path.endsWith("/forks") -> json(repo("alice/forked", true, true), 202)
                        path.endsWith("/topics") -> json("""{"names":["kotlin"]}""")
                        path.endsWith("/merge-upstream") -> json("""{"merge_type":"fast-forward"}""")
                        path.contains("/actions/") -> json("", 204)
                        path == "/repos/alice/demo" -> json(repo())
                        else -> json("{}", 404)
                    }
                }
                return when {
                    path == "/repos/alice/demo" -> { repoReadHook?.invoke(); json(repo(fork = forkRepo)) }
                    path == "/user" -> json("""{"id":7,"login":"alice"}""")
                    path == "/repos/alice/forked" -> json("{}", 404)
                    path == "/user/repos" -> json("[${repo()},${repo("alice/forked", false, true)},${repo("alice/hidden", true)}]")
                    path == "/user/starred" -> json("[${repo("alice/starred", privateRepo)}]")
                    path == "/search/repositories" -> json("""{"items":[${repo()},${repo("alice/hidden", true)}],"total_count":2,"incomplete_results":false}""")
                    path.contains("/git/ref/heads/") -> {
                        val branch = path.substringAfter("/git/ref/heads/")
                        val ledger = synchronized(state) { state.operations.values.lastOrNull { it.inFlight && it.name in setOf("sync_fork", "dispatch_workflow") } }
                        if (ledger != null) {
                            finalBranchReads += ObservedBranchRead(path, ledger)
                            finalRefResponse?.invoke(branch)?.let { return it }
                        }
                        refs[branch]?.let { json(ref(it, branch)) } ?: json("{}", 404)
                    }
                    path.contains("/contents/") -> if (path.substringAfter("/contents/") == "file.kt") json(content()) else json("{}", 404)
                    path.endsWith("/git/commits/$base") -> json("""{"sha":"$base","tree":{"sha":"$tree"}}""")
                    path.endsWith("/git/trees/$tree") -> json("""{"sha":"$tree","truncated":false,"tree":[{"path":"file.kt","mode":"100755","type":"blob","sha":"$oldBlob"}]}""")
                    path.endsWith("/branches") -> json("""[{"name":"main","commit":{"sha":"$base"}}]""")
                    path.endsWith("/actions/workflows") -> json("""{"workflows":[{"id":1,"name":"Build","path":".github/workflows/build.yml"}]}""")
                    path.endsWith("/actions/runs") -> json("""{"workflow_runs":[{"id":$fixtureRunId,"status":"completed","conclusion":"failure","head_sha":"$base"}]}""")
                    path.endsWith("/jobs") -> json("""{"jobs":[{"id":10,"name":"Tests","status":"queued"}]}""")
                    else -> json("{}", 404)
                }
            }
        }
        server.start()
        executor = GithubToolExecutor(GithubClient({ "fixture_transport_token" }, server.url("/").toString()), host)
    }
    @After fun teardown() { server.shutdown() }
    private fun json(body: String, status: Int = 200) = MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json").setBody(body)
    private fun repo(name: String = "alice/demo", privateValue: Boolean = privateRepo, fork: Boolean = false): String = """{"id":${if (name.endsWith("hidden")) 12 else if (name.endsWith("forked")) 13 else 11},"name":"${name.substringAfter('/')}","full_name":"$name","owner":{"login":"alice"},"private":$privateValue,"default_branch":"main","fork":$fork,"permissions":{"push":true,"admin":true}${if (fork) ",\"parent\":${repo("upstream/demo", false)}" else ""}}"""
    private fun ref(sha: String, branch: String = "main") = """{"ref":"refs/heads/$branch","object":{"type":"commit","sha":"$sha"}}"""
    private fun content() = """{"name":"file.kt","path":"$contentPath","sha":"$oldBlob","type":"file","encoding":"base64","size":${declaredSize ?: originalBytes.size.toLong()},"content":"${Base64.getEncoder().encodeToString(originalBytes)}"}"""
    private fun call(name: String, args: String = "{}", id: String = "call-1") = ToolCall(id, name, toolJson.parseToJsonElement(args).jsonObject)
    private fun prepareCall(after: String = "new\n", id: String = "prepare-1") = ToolCall(id, "prepare_files", buildJsonObject {
        put("title", "Task"); put("branch", "task/one"); put("changes", buildJsonArray { add(buildJsonObject { put("path", "file.kt"); put("after", after) }) })
    })
    private suspend fun approval(call: ToolCall) = assertIs<ToolValidation.RequiresApproval>(executor.validate(call))
    private suspend fun execute(call: ToolCall, validation: ToolValidation, approved: Boolean = true): ToolExecutionResult = when (validation) {
        is ToolValidation.Ready -> executor.execute(ValidatedToolCall(call, validation.scope, validation.executionPayload, false))
        is ToolValidation.RequiresApproval -> executor.execute(ValidatedToolCall(call, validation.scope, validation.executionPayload, approved))
        ToolValidation.Denied -> error("Denied fixture")
    }
    private suspend fun prepared(): GithubPreparedDraft {
        val call = prepareCall()
        assertIs<ToolExecutionResult.Success>(execute(call, approval(call)))
        return state.drafts.values.single()
    }
    private fun publishCall(draft: GithubPreparedDraft, mode: String = "pr") = call("publish_draft", """{"draft_id":"${draft.id}","revision":"${draft.revision()}","mode":"$mode"}""", "publish-1")
    private fun output(result: ToolExecutionResult) = toolJson.parseToJsonElement(assertIs<ToolExecutionResult.Success>(result).output).jsonObject
    private fun assertGuarded() { assertTrue(writes.isNotEmpty()); writes.forEach { assertNotNull(it.operation, "Missing durable intent before ${it.path}"); assertTrue(it.operation!!.inFlight) } }

    @Test fun validationAndUnapprovedExecutionNeverSaveGrantOrWrite() = runBlocking {
        val call = prepareCall(); val approved = approval(call)
        assertEquals(ActionClass.LOCAL_WRITE, approved.scope.action)
        assertTrue(state.drafts.isEmpty()); assertTrue(state.operations.isEmpty()); assertEquals(0, host.saves)
        assertEquals(ToolExecutionResult.KnownFailure, execute(call, approved, false))
        assertTrue(state.drafts.isEmpty()); assertTrue(writes.isEmpty()); assertEquals(0, host.grantSaves)
        val star = call("star_repository"); val starApproval = approval(star)
        assertEquals(ToolExecutionResult.KnownFailure, execute(star, starApproval, false)); assertTrue(writes.isEmpty())
    }
    @Test fun privateGrantIsStagedAccountAndModelScopedAndDoesNotExecuteWrite() = runBlocking {
        privateRepo = true; host.selected = host.selected.copy(isPrivate = true)
        val call = call("star_repository"); val grant = approval(call)
        assertEquals(ActionClass.PRIVATE_CONTEXT, grant.scope.action); assertEquals(0, host.grantSaves)
        val output = output(execute(call, grant))
        assertEquals("private_access_granted", output.getValue("status").jsonPrimitive.content)
        assertFalse(output.toString().contains("alice/demo")); assertFalse(output.getValue("operation_executed").jsonPrimitive.boolean)
        assertTrue(writes.isEmpty()); assertEquals(setOf(Triple(11L, 7L, "endpoint/model")), state.grants)
        val write = approval(call); assertEquals(ActionClass.REMOTE_WRITE, write.scope.action)
        assertIs<ToolExecutionResult.Success>(execute(call, write)); assertGuarded()
    }
    @Test fun failedGrantPersistenceReleasesNoPrivateDataAndNoRemoteWrite() = runBlocking {
        privateRepo = true; host.failGrant = true
        val call = call("read_repository")
        assertEquals(ToolExecutionResult.KnownFailure, execute(call, approval(call)))
        assertTrue(state.outputs.isEmpty()); assertTrue(state.grants.isEmpty()); assertTrue(writes.isEmpty())
    }
    @Test fun repositoryCollectionSchemaKeepsOwnedDefaultAndEnum() : Unit = runBlocking {
        val schema = executor.definitions.first { it.name == "list_my_repositories" }.parameters.getValue("properties").jsonObject.getValue("collection").jsonObject
        assertEquals(listOf("owned", "forks", "starred"), schema.getValue("enum").jsonArray.map { it.jsonPrimitive.content })
        assertEquals("owned", schema.getValue("default").jsonPrimitive.content)
        assertEquals(ToolValidation.Denied, executor.validate(call("list_my_repositories", """{"collection":"invalid"}""")))
        assertEquals(0, server.requestCount)
    }

    @Test fun ordinaryReadonlyToolsUseRealResponsesAndWithholdPrivateNames() : Unit = runBlocking {
        val calls = listOf(call("read_repository"), call("read_file", """{"path":"file.kt"}"""), call("list_branches"), call("list_workflows"), call("list_action_runs"), call("list_action_jobs", """{"run_id":9}"""), call("list_my_repositories"), call("search_repositories", """{"query":"kotlin","sort":"stars","order":"desc"}"""))
        for (call in calls) {
            val validation = assertIs<ToolValidation.Ready>(executor.validate(call))
            val result = output(execute(call, validation))
            assertFalse(result.toString().contains("alice/hidden")); assertFalse(result.toString().contains("fixture_transport_token"))
            if (call.name == "read_file") { assertEquals("old\n", result.getValue("text").jsonPrimitive.content); assertEquals(base, result.getValue("base_sha").jsonPrimitive.content) }
            if (call.name == "list_action_runs") assertEquals("failure", result.getValue("items").jsonArray.single().jsonObject.getValue("conclusion").jsonPrimitive.content)
        }
        assertTrue(writes.isEmpty()); assertTrue(state.operations.isEmpty()); assertEquals(0, host.saves)
    }
    @Test fun ownedCollectionDefaultPreservesExistingRouteAndPagination() : Unit = runBlocking {
        val call = call("list_my_repositories", """{"page":3,"per_page":7}""")
        val listed = output(execute(call, assertIs<ToolValidation.Ready>(executor.validate(call))))
        assertEquals("owned", listed.getValue("collection").jsonPrimitive.content)
        assertEquals("owned repositories", listed.getValue("output_label").jsonPrimitive.content)
        assertEquals(3, listed.getValue("page").jsonPrimitive.int)
        assertEquals(listOf("page=3&per_page=7&affiliation=owner&sort=updated&direction=desc", "page=3&per_page=7&affiliation=owner&sort=updated&direction=desc"), requestQueries.toList())
        assertEquals(listOf("/user/repos", "/user/repos"), requestPaths.toList())
    }

    @Test fun forksCollectionFiltersOnlyCurrentOwnedPageAndReportsRawPagination() : Unit = runBlocking {
        val call = call("list_my_repositories", """{"collection":"forks","page":2,"per_page":9}""")
        val listed = output(execute(call, assertIs<ToolValidation.Ready>(executor.validate(call))))
        assertEquals("forks", listed.getValue("collection").jsonPrimitive.content)
        assertEquals("forked repositories", listed.getValue("output_label").jsonPrimitive.content)
        assertEquals(1, listed.getValue("items").jsonArray.size)
        assertEquals("alice/forked", listed.getValue("items").jsonArray.single().jsonObject.getValue("repository").jsonPrimitive.content)
        assertEquals(2, listed.getValue("scanned_page").jsonPrimitive.int)
        assertEquals(3, listed.getValue("scanned_count").jsonPrimitive.int)
        assertEquals(2, listed.getValue("raw_pagination").jsonObject.getValue("page").jsonPrimitive.int)
        assertFalse(listed.getValue("raw_pagination").jsonObject.containsKey("next_page"))
        assertEquals(listOf("/user/repos", "/user/repos"), requestPaths.toList())
        assertEquals(listOf("page=2&per_page=9&affiliation=owner&sort=updated&direction=desc", "page=2&per_page=9&affiliation=owner&sort=updated&direction=desc"), requestQueries.toList())
    }

    @Test fun starredCollectionUsesActualStarredEndpointAndForwardsPage() : Unit = runBlocking {
        val call = call("list_my_repositories", """{"collection":"starred","page":4,"per_page":6}""")
        val listed = output(execute(call, assertIs<ToolValidation.Ready>(executor.validate(call))))
        assertEquals("starred", listed.getValue("collection").jsonPrimitive.content)
        assertEquals("starred repositories", listed.getValue("output_label").jsonPrimitive.content)
        assertEquals("alice/starred", listed.getValue("items").jsonArray.single().jsonObject.getValue("repository").jsonPrimitive.content)
        assertEquals(listOf("/user/starred", "/user/starred"), requestPaths.toList())
        assertEquals(listOf("page=4&per_page=6&sort=updated&direction=desc", "page=4&per_page=6&sort=updated&direction=desc"), requestQueries.toList())
    }

    @Test fun privateStarredRepositoriesAreWithheldWithoutGrant() : Unit = runBlocking {
        privateRepo = true
        val call = call("list_my_repositories", """{"collection":"starred"}""")
        val listed = output(execute(call, assertIs<ToolValidation.Ready>(executor.validate(call))))
        assertTrue(listed.getValue("items").jsonArray.isEmpty())
        assertEquals(1, listed.getValue("withheld_private_count").jsonPrimitive.int)
        assertFalse(listed.toString().contains("alice/starred"))
        assertEquals(listOf("/user/starred", "/user/starred"), requestPaths.toList())
    }

    @Test fun staleAccountMembershipBlocksCollectionExecutionWithoutAdditionalHttp() : Unit = runBlocking {
        val call = call("list_my_repositories", """{"collection":"starred"}""")
        val validation = assertIs<ToolValidation.Ready>(executor.validate(call))
        val count = server.requestCount
        host.account = host.account.copy(id = 8)
        assertEquals(ToolExecutionResult.KnownFailure, execute(call, validation))
        assertEquals(count, server.requestCount)
        assertTrue(state.outputs.isEmpty())
    }

    @Test fun capabilitiesAreActualHostFlagsNotExecutionClaims() : Unit = runBlocking {
        val call = call("get_runtime_capabilities")
        val output = output(execute(call, assertIs<ToolValidation.Ready>(executor.validate(call))))
        assertFalse(output.getValue("capabilities").jsonObject.getValue("test_execution").jsonPrimitive.boolean)
        assertEquals(0, server.requestCount); assertTrue(writes.isEmpty())
        assertEquals(ToolValidation.Denied, executor.validate(call("run_shell", """{"command":"echo fake"}""")))
    }
    @Test fun selectedUsesFrozenSelectionNotMutableUiSelection() = runBlocking {
        host.uiSelected = GithubToolRepository(99, "alice/other", false, "other")
        val call = call("read_repository")
        val output = output(execute(call, assertIs<ToolValidation.Ready>(executor.validate(call))))
        assertEquals("alice/demo", output.getValue("repository").jsonObject.getValue("repository").jsonPrimitive.content)
        assertTrue(writes.isEmpty())
    }
    @Test fun strictTypesUnknownFieldsUnsafePathsAndBranchesAreDeniedBeforeHttp() = runBlocking {
        val bad = listOf(
            call("star_repository", """{"starred":"true"}"""), call("list_branches", """{"page":"1"}"""),
            call("read_repository", """{"unknown":true}"""), call("read_file", """{"path":".env"}"""),
            call("read_file", """{"path":"keys/key.txt"}"""), call("read_file", """{"path":".git/config"}"""),
            call("read_file", """{"path":"../file.kt"}"""), call("read_file", """{"path":"file.kt","branch":"refs/heads/main"}"""),
            call("dispatch_workflow", """{"workflow_id":"build.yml","branch":"main","inputs":{"x":true}}"""),
            call("update_topics", """{"topics":["kotlin","kotlin"]}""")
        )
        bad.forEach { assertEquals(ToolValidation.Denied, executor.validate(it), it.name) }
        assertEquals(0, server.requestCount); assertTrue(writes.isEmpty())
    }
    @Test fun invalidUtf8NulCredentialsSizeAndWrongContentPathAreDenied() = runBlocking {
        val call = call("read_file", """{"path":"file.kt"}""")
        for (bytes in listOf(byteArrayOf(0xc3.toByte(), 0x28), "a\u0000b".toByteArray(), "ghp_${"x".repeat(36)}".toByteArray(), "-----BEGIN PRIVATE KEY-----\nsecret".toByteArray())) {
            originalBytes = bytes; assertEquals(ToolValidation.Denied, executor.validate(call))
        }
        originalBytes = "okay".toByteArray(); declaredSize = 999; assertEquals(ToolValidation.Denied, executor.validate(call))
        declaredSize = null; contentPath = "other.kt"; assertEquals(ToolValidation.Denied, executor.validate(call))
        assertTrue(writes.isEmpty()); assertTrue(state.outputs.isEmpty())
    }
    @Test fun malformedUtf16AndOversizedDraftArgumentsAreDeniedBeforeHttp() = runBlocking {
        assertEquals(ToolValidation.Denied, executor.validate(prepareCall("\uD800")))
        assertEquals(ToolValidation.Denied, executor.validate(prepareCall("x".repeat(31 * 1024))))
        assertEquals(ToolValidation.Denied, executor.validate(call("prepare_files", """{"title":"Task","changes":[{"path":"file.kt","after":"new"},{"path":"file.kt/x","after":"new"}]}""")))
        assertEquals(0, server.requestCount); assertTrue(state.drafts.isEmpty())
    }
    @Test fun preparedDraftPersistsExactBeforeAfterShaAndRealReplacementDiff() = runBlocking {
        val call = prepareCall(); val approval = approval(call)
        val output = output(execute(call, approval)); val draft = state.drafts.values.single()
        assertEquals("old\n", draft.changes.single().before); assertEquals("new\n", draft.changes.single().after); assertEquals(oldBlob, draft.changes.single().beforeSha)
        assertEquals(base, draft.baseSha); assertTrue(draft.createBranch)
        assertEquals(draft.revision(), output.getValue("revision").jsonPrimitive.content)
        assertEquals("--- a/file.kt\n+++ b/file.kt\n@@ -1,1 +1,1 @@\n-old\n+new\n", output.getValue("diff").jsonArray.single().jsonObject.getValue("patch").jsonPrimitive.content)
        assertTrue(writes.isEmpty()); assertTrue(state.operations.isEmpty())
    }
    @Test fun changedArgsPlanScopeAndCallIdentityCannotReuseApproval() = runBlocking {
        val call = prepareCall(); val approval = approval(call)
        val changed = prepareCall("other\n")
        assertEquals(ToolExecutionResult.KnownFailure, execute(changed, approval))
        assertEquals(ToolExecutionResult.KnownFailure, execute(prepareCall(id = "different"), approval))
        val edited = toolJson.decodeFromString<GithubToolPlan>(approval.executionPayload).let { it.copy(draft = it.draft!!.copy(title = "Different")) }
        assertEquals(ToolExecutionResult.KnownFailure, executor.execute(ValidatedToolCall(call, approval.scope, toolJson.encodeToString(edited), true)))
        assertTrue(state.drafts.isEmpty()); assertTrue(writes.isEmpty())
    }
    @Test fun changedRemoteBaseOrBeforeBytesCannotReuseDraftApproval() = runBlocking {
        val call = prepareCall(); val approved = approval(call)
        originalBytes = "changed\n".toByteArray()
        assertEquals(ToolExecutionResult.KnownFailure, execute(call, approved)); assertTrue(state.drafts.isEmpty())
        originalBytes = "old\n".toByteArray(); val second = approval(call); refs["main"] = "f".repeat(40)
        assertEquals(ToolExecutionResult.KnownFailure, execute(call, second)); assertTrue(writes.isEmpty())
    }
    @Test fun runAccountAndModelChangesInvalidateOutstandingApprovals() = runBlocking {
        val call = call("star_repository"); val approved = approval(call)
        host.current = false; assertEquals(ToolExecutionResult.KnownFailure, execute(call, approved)); host.current = true
        host.account = host.account.copy(id = 8); assertEquals(ToolExecutionResult.KnownFailure, execute(call, approved)); host.account = host.account.copy(id = 7)
        host.context = host.context.copy(modelScope = "other/model"); assertEquals(ToolExecutionResult.KnownFailure, execute(call, approved))
        assertTrue(writes.isEmpty()); assertTrue(state.operations.isEmpty())
    }
    @Test fun invalidationDuringLiveReadOrLedgerCreationStopsBeforeSideEffect() = runBlocking {
        val call = call("star_repository"); val approved = approval(call)
        repoReadHook = { host.current = false }
        assertEquals(ToolExecutionResult.KnownFailure, execute(call, approved)); assertTrue(writes.isEmpty())
        repoReadHook = null; host.current = true; val next = approval(call); host.onCreate = { host.current = false }
        assertEquals(ToolExecutionResult.KnownFailure, execute(call, next)); assertTrue(writes.isEmpty())
        assertEquals("rejected", state.operations.values.single().status)
    }
    @Test fun failedPrepareSaveAndFailedWriteLedgerSendNoWriteRequest() = runBlocking {
        val prepare = prepareCall(); val approved = approval(prepare); host.failSave = true
        assertEquals(ToolExecutionResult.KnownFailure, execute(prepare, approved)); assertTrue(state.drafts.isEmpty())
        host.failSave = false; host.failCreate = true; val star = call("star_repository")
        assertEquals(ToolExecutionResult.KnownFailure, execute(star, approval(star)))
        assertTrue(writes.isEmpty()); assertTrue(state.operations.isEmpty())
    }
    @Test fun publishRevisionAndExactCasGuardPreventRemoteRequest() = runBlocking {
        val draft = prepared(); val call = publishCall(draft); val approved = approval(call)
        state.drafts[draft.id] = draft.copy(title = "Changed")
        assertEquals(ToolExecutionResult.KnownFailure, execute(call, approved)); assertTrue(writes.isEmpty())
        state.drafts[draft.id] = draft; val second = approval(call); host.failSave = true
        assertEquals(ToolExecutionResult.KnownFailure, execute(call, second)); assertTrue(writes.isEmpty()); assertTrue(state.operations.isEmpty())
    }
    @Test fun casRaceDuringPublishSavePreventsBranchCreation() = runBlocking {
        val draft = prepared(); val call = publishCall(draft); val approved = approval(call)
        host.onSave = { state.drafts[draft.id] = draft.copy(title = "Concurrent edit") }
        assertEquals(ToolExecutionResult.KnownFailure, execute(call, approved)); assertTrue(writes.isEmpty())
    }
    @Test fun localDeliveryHasExactCasAndNeverPushes() = runBlocking {
        val draft = prepared(); val call = publishCall(draft, "local")
        assertEquals(ActionClass.LOCAL_WRITE, approval(call).scope.action)
        val output = output(execute(call, approval(call)))
        assertEquals("local_only", output.getValue("status").jsonPrimitive.content)
        assertEquals("local", state.drafts[draft.id]?.state); assertTrue(writes.isEmpty()); assertTrue(state.operations.isEmpty())
    }
    @Test fun realPublishCreatesBranchPreservesExecutableModeCommitsAndCreatesPr() = runBlocking {
        val draft = prepared(); val call = publishCall(draft)
        val output = output(execute(call, approval(call)))
        assertEquals(commit, output.getValue("sha").jsonPrimitive.content)
        assertEquals("https://github.com/alice/demo/pull/42", output.getValue("pull_request_url").jsonPrimitive.content)
        assertEquals("pull_request", state.drafts[draft.id]?.state); assertGuarded()
        assertEquals(listOf("create_branch", "batch_commit", "create_pull_request"), state.operations.values.map { it.name })
        assertTrue(state.operations.values.all { it.status == "completed" && !it.inFlight })
        val treeWrite = writes.single { it.path.endsWith("/git/trees") }.body!!
        assertEquals("100755", treeWrite.getValue("tree").jsonArray.single().jsonObject.getValue("mode").jsonPrimitive.content)
        val refWrite = writes.single { it.method == "PATCH" }.body!!
        assertFalse(refWrite.getValue("force").jsonPrimitive.boolean); assertEquals(commit, refWrite.getValue("sha").jsonPrimitive.content)
        val pr = writes.single { it.path.endsWith("/pulls") }.body!!
        assertEquals(draft.title, pr.getValue("title").jsonPrimitive.content); assertEquals(draft.branch, pr.getValue("head").jsonPrimitive.content)
        val snapshot = state.operations.values.first { it.name == "batch_commit" }.verificationSnapshot.toString()
        assertTrue(snapshot.contains("new\\n")); assertTrue(snapshot.contains(draft.revision()))
        assertFalse(output.toString().contains("verificationSnapshot")); assertFalse(output.toString().contains("tests_passed"))
    }
    @Test fun ledgerFailureBeforePublishingSendsNoRequestAndDoesNotReportSuccess() = runBlocking {
        val draft = prepared(); val call = publishCall(draft); val approved = approval(call); host.failCreate = true
        assertEquals(ToolExecutionResult.KnownFailure, execute(call, approved))
        assertTrue(writes.isEmpty()); assertEquals("failed", state.drafts[draft.id]?.state)
    }
    @Test fun unknownWriteIsDurableAndRestartCannotBlindlyReplay() = runBlocking {
        val call = call("star_repository"); val approved = approval(call)
        writeResponse = { _, _ -> json("{}", 503) }
        assertEquals(ToolExecutionResult.Unknown, execute(call, approved)); assertEquals(1, writes.size)
        assertEquals("unknown", state.operations.values.single().status); assertGuarded()
        host = FakeHost(state); executor = GithubToolExecutor(GithubClient({ "fixture_transport_token" }, server.url("/").toString()), host)
        assertEquals(ToolValidation.Denied, executor.validate(call)); assertEquals(1, writes.size)
    }
    @Test fun finalRefUnknownPersistsRealAttemptedShaAndBlocksPrAndReplay() = runBlocking {
        val draft = prepared(); val call = publishCall(draft)
        writeResponse = { method, _ -> if (method == "PATCH") json("{}", 503) else null }
        assertEquals(ToolExecutionResult.Unknown, execute(call, approval(call)))
        assertEquals("unknown", state.drafts[draft.id]?.state); assertEquals(commit, state.drafts[draft.id]?.commitSha)
        assertEquals(commit, state.operations.values.last().sha); assertFalse(writes.any { it.path.endsWith("/pulls") })
        assertEquals(ToolValidation.Denied, executor.validate(call)); assertGuarded()
    }
    @Test fun failedFinalLedgerUpdateIsUnknownAndNoAdditionalPublishStageStarts() = runBlocking {
        val draft = prepared(); val call = publishCall(draft); val approved = approval(call); host.failUpdates = true
        assertEquals(ToolExecutionResult.Unknown, execute(call, approved))
        assertEquals(1, writes.size); assertTrue(state.operations.values.single().inFlight); assertEquals("unknown", state.drafts[draft.id]?.state)
        assertFalse(writes.any { it.path.endsWith("/git/blobs") })
    }
    @Test fun asynchronousActionsAndForkAreAcceptedNotCompletedAndCannotReplay() = runBlocking {
        for ((name, args) in listOf("rerun_action" to """{"run_id":9}""", "cancel_action" to """{"run_id":10}""", "dispatch_workflow" to """{"workflow_id":"build.yml","branch":"main","inputs":{"target":"debug"}}""", "fork_repository" to """{"name":"forked"}""")) {
            val call = call(name, args, name)
            val output = output(execute(call, approval(call)))
            assertEquals("accepted", output.getValue("status").jsonPrimitive.content); assertFalse(output.getValue("operation_completed").jsonPrimitive.boolean)
            assertEquals(ToolValidation.Denied, executor.validate(call))
            if (name == "fork_repository") assertFalse(output.containsKey("url"))
        }
        assertEquals(4, writes.size); assertTrue(state.operations.values.all { it.status == "accepted" }); assertGuarded()
    }
    @Test fun metadataAndTopicsAreActualApprovedWrites() = runBlocking {
        for ((name, args) in listOf("update_repo" to """{"description":"Actual metadata"}""", "update_topics" to """{"topics":["kotlin"]}""")) {
            val call = call(name, args, name); val approved = approval(call)
            assertIs<ToolExecutionResult.Success>(execute(call, approved))
        }
        assertEquals("Actual metadata", writes.first().body!!.getValue("description").jsonPrimitive.content)
        assertEquals("kotlin", writes.last().body!!.getValue("names").jsonArray.single().jsonPrimitive.content); assertGuarded()
    }
    @Test fun revokedPrivateGrantCannotReleasePreviouslyValidatedPageOrWrite() = runBlocking {
        state.grants += Triple(12L, 7L, host.context.modelScope)
        val list = call("list_my_repositories"); val validation = assertIs<ToolValidation.Ready>(executor.validate(list))
        host.revokeGrantsOnEmit = true
        assertEquals(ToolExecutionResult.KnownFailure, execute(list, validation)); assertTrue(writes.isEmpty())
        host.revokeGrantsOnEmit = false; privateRepo = true
        state.grants += Triple(11L, 7L, host.context.modelScope)
        val star = call("star_repository"); val approved = approval(star); state.grants.clear()
        assertEquals(ToolExecutionResult.KnownFailure, execute(star, approved)); assertTrue(writes.isEmpty())
    }
    @Test fun exactDraftRevisionIsRecheckedBetweenPublishStages() = runBlocking {
        val draft = prepared(); val call = publishCall(draft)
        writeResponse = { _, path ->
            if (path.endsWith("/git/refs")) synchronized(state) { state.drafts[draft.id] = state.drafts.getValue(draft.id).copy(title = "Concurrent local edit") }
            null
        }
        assertEquals(ToolExecutionResult.Unknown, execute(call, approval(call)))
        assertEquals(1, writes.size); assertFalse(writes.any { it.path.endsWith("/git/blobs") })
        assertEquals("Concurrent local edit", state.drafts[draft.id]?.title)
    }
    @Test fun changedPrHeadAfterPushCannotDeliverUnapprovedCode() = runBlocking {
        val draft = prepared(); val call = publishCall(draft)
        host.onCreate = {
            if (state.operations.values.last().name == "create_pull_request") refs[draft.branch] = "f".repeat(40)
        }
        assertEquals(ToolExecutionResult.KnownFailure, execute(call, approval(call)))
        assertFalse(writes.any { it.path.endsWith("/pulls") }); assertEquals(commit, state.drafts[draft.id]?.commitSha)
        assertEquals("rejected", state.operations.values.last().status)
    }
    @Test fun pushOnlyReturnsActualCommitWithoutCreatingPr() = runBlocking {
        val draft = prepared(); val call = publishCall(draft, "push")
        val output = output(execute(call, approval(call)))
        assertEquals("pushed", output.getValue("status").jsonPrimitive.content); assertEquals(commit, output.getValue("sha").jsonPrimitive.content)
        assertFalse(writes.any { it.path.endsWith("/pulls") }); assertGuarded()
    }
    @Test fun deletionIsRealNullTreeEditAndDiffUsesDevNull() = runBlocking {
        val call = call("prepare_files", """{"title":"Delete file","branch":"task/one","changes":[{"path":"file.kt","after":null}]}""", "delete-1")
        val draftOutput = output(execute(call, approval(call)))
        assertTrue(draftOutput.getValue("diff").jsonArray.single().jsonObject.getValue("patch").jsonPrimitive.content.contains("+++ /dev/null"))
        val draft = state.drafts.values.single(); val publish = publishCall(draft, "push")
        assertIs<ToolExecutionResult.Success>(execute(publish, approval(publish)))
        assertFalse(writes.any { it.path.endsWith("/git/blobs") })
        assertEquals(JsonNull, writes.single { it.path.endsWith("/git/trees") }.body!!.getValue("tree").jsonArray.single().jsonObject.getValue("sha"))
    }
    @Test fun guestCanDiscoverAndReadPublicRepositoriesWithoutAuthorizationHeader() = runBlocking {
        host.signedOut = true
        executor = GithubToolExecutor(GithubClient({ "" }, server.url("/").toString()), host)
        val calls = listOf(call("get_runtime_capabilities"), call("search_repositories", """{"query":"kotlin"}"""), call("read_repository"), call("read_file", """{"path":"file.kt"}"""), call("list_branches"), call("list_workflows"), call("list_action_runs"), call("list_action_jobs", """{"run_id":9}"""))
        for (call in calls) {
            val validation = assertIs<ToolValidation.Ready>(executor.validate(call))
            assertEquals(ActionClass.READ, validation.scope.action)
            val output = output(execute(call, validation))
            assertFalse(output.toString().contains("alice/hidden"))
            if (call.name == "read_file") assertEquals("old\n", output.getValue("text").jsonPrimitive.content)
        }
        assertTrue(sentAuthorization.isNotEmpty()); assertTrue(sentAuthorization.none { it })
        assertTrue(writes.isEmpty()); assertTrue(state.operations.isEmpty()); assertEquals(0, host.saves); assertEquals(0, host.grantSaves)
    }
    @Test fun guestPrivateReadsAreDeniedEvenWithForgedAccountZeroGrantAndNoModelSharing() = runBlocking {
        host.signedOut = true; host.context = host.context.copy(sharesWithModel = false)
        executor = GithubToolExecutor(GithubClient({ "" }, server.url("/").toString()), host)
        privateRepo = true; state.grants += Triple(11L, 0L, host.context.modelScope); state.grants += Triple(12L, 0L, host.context.modelScope)
        for (call in listOf(call("read_repository"), call("read_file", """{"path":"file.kt"}"""), call("list_branches"), call("list_workflows"), call("list_action_runs"), call("list_action_jobs", """{"run_id":9}"""))) {
            assertEquals(ToolValidation.Denied, executor.validate(call))
        }
        val search = call("search_repositories", """{"query":"kotlin"}""")
        val output = output(execute(search, assertIs<ToolValidation.Ready>(executor.validate(search))))
        assertTrue(output.getValue("items").jsonArray.isEmpty()); assertFalse(output.toString().contains("alice/demo")); assertFalse(output.toString().contains("alice/hidden"))
        assertTrue(writes.isEmpty()); assertEquals(0, host.grantSaves); assertTrue(sentAuthorization.none { it })
    }
    @Test fun guestsCannotListOwnedPrepareGrantPublishOrPerformAnyRemoteWrite() = runBlocking {
        val draft = prepared(); val authenticatedStar = call("star_repository"); val oldApproval = approval(authenticatedStar)
        host.signedOut = true
        executor = GithubToolExecutor(GithubClient({ "" }, server.url("/").toString()), host)
        val countBefore = server.requestCount
        val calls = listOf(call("list_my_repositories"), prepareCall(), publishCall(draft, "local"), publishCall(draft, "push"), publishCall(draft, "pr"), authenticatedStar, call("fork_repository"), call("verify_fork"), call("sync_fork"), call("update_repo", """{"description":"Guest change"}"""), call("update_topics", """{"topics":["kotlin"]}"""), call("rerun_action", """{"run_id":9}"""), call("cancel_action", """{"run_id":9}"""), call("dispatch_workflow", """{"workflow_id":"build.yml","branch":"main"}"""))
        calls.forEach { assertEquals(ToolValidation.Denied, executor.validate(it), it.name) }
        assertEquals(ToolExecutionResult.KnownFailure, execute(authenticatedStar, oldApproval))
        assertEquals(countBefore, server.requestCount); assertTrue(writes.isEmpty()); assertTrue(state.operations.isEmpty()); assertEquals(0, host.grantSaves)
        assertEquals(draft, state.drafts[draft.id])
    }
    @Test fun signingInOrInvalidatingRunBlocksPreviouslyValidatedGuestReads() = runBlocking {
        host.signedOut = true
        executor = GithubToolExecutor(GithubClient({ "" }, server.url("/").toString()), host)
        val call = call("read_repository"); val validation = assertIs<ToolValidation.Ready>(executor.validate(call))
        val countBefore = server.requestCount
        host.signedOut = false
        assertEquals(ToolExecutionResult.KnownFailure, execute(call, validation))
        host.signedOut = true; host.current = false
        assertEquals(ToolExecutionResult.KnownFailure, execute(call, validation))
        assertEquals(countBefore, server.requestCount); assertTrue(state.outputs.isEmpty()); assertTrue(writes.isEmpty())
    }
    @Test fun nonNullAccountZeroCannotMasqueradeAsGuestOrAuthenticatedAuthority() = runBlocking {
        host.account = GithubToolAccount(0, "alice")
        assertEquals(ToolValidation.Denied, executor.validate(call("get_runtime_capabilities")))
        assertEquals(ToolValidation.Denied, executor.validate(call("search_repositories", """{"query":"kotlin"}""")))
        assertEquals(0, server.requestCount); assertTrue(writes.isEmpty())
    }
    @Test fun largeActionsRunIdsRemainExactInReadOutputJobsRerunAndCancelRoutes() = runBlocking {
        fixtureRunId = 5_000_000_000L
        val runs = call("list_action_runs")
        val listed = output(execute(runs, assertIs<ToolValidation.Ready>(executor.validate(runs))))
        assertEquals(fixtureRunId, listed.getValue("items").jsonArray.single().jsonObject.getValue("id").jsonPrimitive.long)
        val jobs = call("list_action_jobs", """{"run_id":$fixtureRunId}""")
        assertIs<ToolExecutionResult.Success>(execute(jobs, assertIs<ToolValidation.Ready>(executor.validate(jobs))))
        assertTrue(requestPaths.contains("/repos/alice/demo/actions/runs/$fixtureRunId/jobs"))
        val rerun = call("rerun_action", """{"run_id":$fixtureRunId,"failed_only":true}""", "large-rerun")
        val rerunOutput = output(execute(rerun, approval(rerun)))
        assertEquals("accepted", rerunOutput.getValue("status").jsonPrimitive.content)
        val cancelId = fixtureRunId + 1
        val cancel = call("cancel_action", """{"run_id":$cancelId}""", "large-cancel")
        assertIs<ToolExecutionResult.Success>(execute(cancel, approval(cancel)))
        assertEquals(listOf("/repos/alice/demo/actions/runs/$fixtureRunId/rerun-failed-jobs", "/repos/alice/demo/actions/runs/$cancelId/cancel"), writes.map { it.path })
        assertGuarded()
        assertEquals("repo:11:run:$fixtureRunId", state.operations.values.first().resource)
    }
    @Test fun actionIdsHavePositiveJsonSafeLongBoundsWhilePagingStaysSmall() = runBlocking {
        for (name in listOf("list_action_jobs", "rerun_action", "cancel_action")) {
            val schema = executor.definitions.first { it.name == name }.parameters.getValue("properties").jsonObject.getValue("run_id").jsonObject
            assertEquals(GithubToolDefinitions.maxRunId, schema.getValue("maximum").jsonPrimitive.long)
            for (bad in listOf("0", "-1", "1.5", "\"5000000000\"", (GithubToolDefinitions.maxRunId + 1).toString()))
                assertEquals(ToolValidation.Denied, executor.validate(call(name, """{"run_id":$bad}""")))
        }
        assertEquals(ToolValidation.Denied, executor.validate(call("list_action_jobs", """{"run_id":5000000000,"page":1001}""")))
        assertEquals(ToolValidation.Denied, executor.validate(call("list_action_jobs", """{"run_id":5000000000,"per_page":31}""")))
        assertEquals(0, server.requestCount); assertTrue(writes.isEmpty())
        val upper = call("list_action_jobs", """{"run_id":${GithubToolDefinitions.maxRunId}}""")
        assertIs<ToolExecutionResult.Success>(execute(upper, assertIs<ToolValidation.Ready>(executor.validate(upper))))
        assertTrue(requestPaths.contains("/repos/alice/demo/actions/runs/${GithubToolDefinitions.maxRunId}/jobs"))
    }
    @Test fun guestLargeRunIdsAllowPublicJobsButNeverMutation() = runBlocking {
        host.signedOut = true
        executor = GithubToolExecutor(GithubClient({ "" }, server.url("/").toString()), host)
        val jobs = call("list_action_jobs", """{"run_id":5000000000}""")
        assertIs<ToolExecutionResult.Success>(execute(jobs, assertIs<ToolValidation.Ready>(executor.validate(jobs))))
        assertEquals(ToolValidation.Denied, executor.validate(call("rerun_action", """{"run_id":5000000000}""")))
        assertEquals(ToolValidation.Denied, executor.validate(call("cancel_action", """{"run_id":5000000000}""")))
        assertTrue(requestPaths.contains("/repos/alice/demo/actions/runs/5000000000/jobs")); assertTrue(sentAuthorization.none { it }); assertTrue(writes.isEmpty())
    }
    private fun finalGuardCall(name: String): ToolCall {
        forkRepo = name == "sync_fork"
        refs["release/test"] = base
        return when (name) {
            "sync_fork" -> call(name, """{"branch":"release/test"}""", "final-guard-sync")
            "dispatch_workflow" -> call(name, """{"workflow_id":"build.yml","branch":"release/test","inputs":{"target":"debug"}}""", "final-guard-dispatch")
            else -> error("Not a branch-guard fixture")
        }
    }
    private fun assertFinalGuardRead(name: String): GithubToolOperation {
        val read = finalBranchReads.single()
        assertEquals("/repos/alice/demo/git/ref/heads/release/test", read.path)
        val intent = read.operation
        assertEquals(name, intent.name)
        assertEquals("in_flight", intent.status); assertTrue(intent.inFlight)
        assertEquals("repo:11:branch:release/test", intent.resource)
        val snapshot = intent.verificationSnapshot
        assertEquals(name, snapshot.getValue("stage").jsonPrimitive.content)
        val plan = snapshot.getValue("plan").jsonObject
        assertEquals(base, plan.getValue("baseSha").jsonPrimitive.content)
        assertEquals("release/test", plan.getValue("branch").jsonPrimitive.content)
        return intent
    }
    private fun assertFinalGuardRejected(name: String, error: String) {
        val intent = assertFinalGuardRead(name)
        val operation = state.operations.values.single()
        assertEquals(intent.operationId, operation.operationId)
        assertEquals(intent.verificationSnapshot, operation.verificationSnapshot)
        assertEquals("rejected", operation.status); assertFalse(operation.inFlight)
        assertEquals(error, operation.lastError)
        assertNull(operation.sha); assertNull(operation.url)
        assertTrue(writes.isEmpty(), "Final guard must send zero POSTs (and no other writes)")
    }
    private suspend fun rejectBranchMutationDuringLedgerCreate(name: String) {
        val call = finalGuardCall(name); val approved = approval(call)
        assertTrue(finalBranchReads.isEmpty()); assertTrue(state.operations.isEmpty())
        host.onCreate = { refs["release/test"] = "f".repeat(40) }
        assertEquals(ToolExecutionResult.KnownFailure, execute(call, approved))
        assertFinalGuardRejected(name, "CONCURRENT_UPDATE")
        val output = state.outputs.single()
        assertEquals("rejected", output.getValue("status").jsonPrimitive.content)
        assertEquals("CONCURRENT_UPDATE", output.getValue("error").jsonPrimitive.content)
        assertFalse(output.getValue("operation_completed").jsonPrimitive.boolean)
    }
    private suspend fun rejectInvalidationDuringFinalGet(name: String, invalidate: () -> Unit) {
        val call = finalGuardCall(name); val approved = approval(call)
        finalRefResponse = { branch ->
            assertEquals("release/test", branch)
            invalidate()
            null // Return the unchanged, valid commit: only the live sharing gate should fail.
        }
        assertEquals(ToolExecutionResult.KnownFailure, execute(call, approved))
        assertFinalGuardRejected(name, "CONCURRENT_UPDATE")
        assertTrue(state.outputs.isEmpty(), "Invalidated context must not emit model output")
    }
    private suspend fun rejectUnreadableFinalGet(name: String, response: MockResponse) {
        val call = finalGuardCall(name); val approved = approval(call)
        finalRefResponse = { response }
        assertEquals(ToolExecutionResult.KnownFailure, execute(call, approved))
        assertFinalGuardRejected(name, "unproven_result")
        val output = state.outputs.single()
        assertEquals("rejected", output.getValue("status").jsonPrimitive.content)
        assertEquals("VALIDATION", output.getValue("error").jsonPrimitive.content)
    }
    private suspend fun unknownWhenGuardRejectionCannotBeRecorded(name: String) {
        val call = finalGuardCall(name); val approved = approval(call)
        host.onCreate = { refs["release/test"] = "f".repeat(40) }
        host.failUpdates = true
        assertEquals(ToolExecutionResult.Unknown, execute(call, approved))
        val intent = assertFinalGuardRead(name)
        assertEquals(intent, state.operations.values.single())
        assertTrue(writes.isEmpty(), "Unrecorded guard rejection must not send a POST")
        assertEquals("unknown", state.outputs.single().getValue("status").jsonPrimitive.content)
        assertEquals("TRANSPORT", state.outputs.single().getValue("error").jsonPrimitive.content)
        assertEquals(1, finalBranchReads.size)
        assertEquals(ToolValidation.Denied, executor.validate(call))
        assertTrue(writes.isEmpty())
    }

    @Test fun syncForkRejectsBranchMutationDuringDurableLedgerCreate(): Unit = runBlocking {
        rejectBranchMutationDuringLedgerCreate("sync_fork")
    }
    @Test fun dispatchRejectsBranchMutationDuringDurableLedgerCreate(): Unit = runBlocking {
        rejectBranchMutationDuringLedgerCreate("dispatch_workflow")
    }
    @Test fun unchangedSyncForkFinalHeadPostsActualMergeUpstream(): Unit = runBlocking {
        val call = finalGuardCall("sync_fork")
        val output = output(execute(call, approval(call)))
        val intent = assertFinalGuardRead("sync_fork")
        val write = writes.single()
        assertEquals("POST", write.method)
        assertEquals("/repos/alice/demo/merge-upstream", write.path)
        assertEquals(toolJson.parseToJsonElement("""{"branch":"release/test"}""").jsonObject, assertNotNull(write.body))
        assertEquals(intent, write.operation); assertGuarded()
        assertEquals("completed", output.getValue("status").jsonPrimitive.content)
        assertTrue(output.getValue("operation_completed").jsonPrimitive.boolean)
        assertEquals("completed", state.operations.values.single().status)
        assertFalse(state.operations.values.single().inFlight)
    }
    @Test fun unchangedDispatchFinalHeadPostsActualWorkflowDispatchAndIsOnlyAccepted(): Unit = runBlocking {
        val call = finalGuardCall("dispatch_workflow")
        val output = output(execute(call, approval(call)))
        val intent = assertFinalGuardRead("dispatch_workflow")
        val write = writes.single()
        assertEquals("POST", write.method)
        assertEquals("/repos/alice/demo/actions/workflows/build.yml/dispatches", write.path)
        assertEquals(toolJson.parseToJsonElement("""{"ref":"release/test","inputs":{"target":"debug"}}""").jsonObject, assertNotNull(write.body))
        assertEquals(intent, write.operation); assertGuarded()
        assertEquals("accepted", output.getValue("status").jsonPrimitive.content)
        assertFalse(output.getValue("operation_completed").jsonPrimitive.boolean)
        assertEquals("accepted", state.operations.values.single().status)
        assertFalse(state.operations.values.single().inFlight)
    }
    @Test fun syncForkAccountChangeDuringFinalGetBlocksPost(): Unit = runBlocking {
        rejectInvalidationDuringFinalGet("sync_fork") { host.account = host.account.copy(id = 8) }
    }
    @Test fun dispatchAccountChangeDuringFinalGetBlocksPost(): Unit = runBlocking {
        rejectInvalidationDuringFinalGet("dispatch_workflow") { host.account = host.account.copy(id = 8) }
    }
    @Test fun syncForkModelChangeDuringFinalGetBlocksPost(): Unit = runBlocking {
        rejectInvalidationDuringFinalGet("sync_fork") { host.context = host.context.copy(modelScope = "other/model") }
    }
    @Test fun dispatchModelChangeDuringFinalGetBlocksPost(): Unit = runBlocking {
        rejectInvalidationDuringFinalGet("dispatch_workflow") { host.context = host.context.copy(modelScope = "other/model") }
    }
    @Test fun syncForkPrivateGrantRevocationDuringFinalGetBlocksPost(): Unit = runBlocking {
        privateRepo = true; host.selected = host.selected.copy(isPrivate = true)
        state.grants += Triple(11L, 7L, host.context.modelScope)
        rejectInvalidationDuringFinalGet("sync_fork") { synchronized(state) { state.grants.clear() } }
    }
    @Test fun dispatchPrivateGrantRevocationDuringFinalGetBlocksPost(): Unit = runBlocking {
        privateRepo = true; host.selected = host.selected.copy(isPrivate = true)
        state.grants += Triple(11L, 7L, host.context.modelScope)
        rejectInvalidationDuringFinalGet("dispatch_workflow") { synchronized(state) { state.grants.clear() } }
    }
    @Test fun syncForkFailedFinalGetIsRejectedBeforeRemoteWriteStarts(): Unit = runBlocking {
        rejectUnreadableFinalGet("sync_fork", json("{}", 503))
    }
    @Test fun dispatchFailedFinalGetIsRejectedBeforeRemoteWriteStarts(): Unit = runBlocking {
        rejectUnreadableFinalGet("dispatch_workflow", json("{}", 503))
    }
    @Test fun syncForkFinalRefWithNonCommitTargetIsRejectedBeforePost(): Unit = runBlocking {
        rejectUnreadableFinalGet("sync_fork", json("""{"ref":"refs/heads/release/test","object":{"type":"tag","sha":"$base"}}"""))
    }
    @Test fun dispatchFinalRefWithInvalidShaIsRejectedBeforePost(): Unit = runBlocking {
        rejectUnreadableFinalGet("dispatch_workflow", json(ref("not-a-commit-sha", "release/test")))
    }
    @Test fun syncForkFailedGuardStatusRecordingStaysConservativeUnknownWithoutPost(): Unit = runBlocking {
        unknownWhenGuardRejectionCannotBeRecorded("sync_fork")
    }
    @Test fun dispatchFailedGuardStatusRecordingStaysConservativeUnknownWithoutPost(): Unit = runBlocking {
        unknownWhenGuardRejectionCannotBeRecorded("dispatch_workflow")
    }

    @Test fun hostCannotEnrichModelOutputWithPrivateContext() = runBlocking {
        val call = call("read_repository"); val validation = assertIs<ToolValidation.Ready>(executor.validate(call)); host.enrichOutput = true
        assertEquals(ToolExecutionResult.KnownFailure, execute(call, validation)); assertTrue(writes.isEmpty())
    }
}
