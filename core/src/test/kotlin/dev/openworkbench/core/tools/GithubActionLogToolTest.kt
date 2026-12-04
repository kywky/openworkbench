package dev.openworkbench.core.tools

import dev.openworkbench.core.agent.*
import dev.openworkbench.core.github.GithubClient
import dev.openworkbench.core.github.GithubLimits
import dev.openworkbench.core.safety.ActionClass
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.test.*

/** Real executor/client with HTTP fixtures; no model, runtime execution or simulated test claims. */
class GithubActionLogToolTest {
    @Volatile private var runId = 5_000_000_000L
    private val jobId = GithubToolDefinitions.maxRunId
    private val sha = "a".repeat(40)
    private val transportToken = "fixture_transport_token"
    private lateinit var api: MockWebServer
    private lateinit var download: MockWebServer
    private lateinit var host: RecordingHost
    private lateinit var executor: GithubToolExecutor
    private val requests = CopyOnWriteArrayList<RecordedRequest>()
    @Volatile private var privateRepo = false
    @Volatile private var actualRepoId = 11L
    @Volatile private var actualRepoName = "alice/demo"
    @Volatile private var actualRunId = runId
    @Volatile private var runName = "Build and check"
    @Volatile private var jobName = "Kotlin checks"
    @Volatile private var runAttempt = 2L
    @Volatile private var liveStatus = "in_progress"
    @Volatile private var member = true
    @Volatile private var memberPage = 1
    @Volatile private var logBody = "2026-11-28T00:00:00Z Task :core:compileKotlin FAILED\nUnresolved reference: example\n"
    @Volatile private var logStatus = 200
    @Volatile private var redirect = false
    @Volatile private var malformedLog: ByteArray? = null
    @Volatile private var onJobs: (() -> Unit)? = null
    @Volatile private var onLog: (() -> Unit)? = null

    private class RecordingHost : GithubToolHost {
        override var context = GithubToolRunContext("chat-run", "endpoint/model", true, 123L)
        @Volatile var account: GithubToolAccount? = GithubToolAccount(7, "alice")
        @Volatile var current = true
        var selected = GithubToolRepository(11, "alice/demo", false, "main")
        val grants = CopyOnWriteArrayList<Triple<Long, Long, String>>()
        val outputs = CopyOnWriteArrayList<JsonObject>()
        var grantSaves = 0
        var failGrant = false
        var enrichOutput = false
        // Model/API keys are host-only; emulate the host's existing known-key guard without
        // adding a credential source to Core or returning the fixture key to the executor.
        var knownAppKey: String? = null
        override fun isRunCurrent() = current
        override suspend fun currentAccount() = account
        override suspend fun resolveRepository(selector: String) = selected.takeIf { selector == "selected" || selector == it.fullName }
        override suspend fun hasPrivateGrant(repoId: Long, accountId: Long, modelScope: String) = Triple(repoId, accountId, modelScope) in grants
        override suspend fun persistPrivateGrant(grant: GithubPrivateGrant): Boolean {
            grantSaves++
            if (failGrant) return false
            grants += Triple(grant.repoId, grant.accountId, grant.modelScope)
            return true
        }
        override suspend fun loadDraft(id: String): GithubPreparedDraft? = null
        override suspend fun saveDraft(draft: GithubPreparedDraft, expectedRevision: String?): Boolean = error("Log reads must not save drafts")
        override suspend fun recordOperation(operation: GithubToolOperation, createOnly: Boolean): Boolean = error("Log reads must not record remote operations")
        override suspend fun unresolvedOperation(resource: String): GithubToolOperation? = error("Log reads must not enter remote mutation preflight")
        override suspend fun emitTool(toolCallId: String, toolName: String, output: JsonObject): JsonObject {
            if (knownAppKey?.let { output.toString().contains(it) } == true) error("Tool output withheld")
            outputs += output
            return if (enrichOutput) JsonObject(output + ("private_context" to JsonPrimitive("unapproved enrichment"))) else output
        }
        override suspend fun runtimeCapabilities() = buildJsonObject { put("test_execution", false) }
    }

    @Before fun setup() {
        host = RecordingHost()
        api = MockWebServer()
        download = MockWebServer()
        api.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                val url = requireNotNull(request.requestUrl)
                if (request.method != "GET") return json("{}", 405)
                return when (url.encodedPath) {
                    "/repos/alice/demo" -> json("""{"id":$actualRepoId,"name":"demo","full_name":"$actualRepoName","owner":{"login":"alice"},"private":$privateRepo,"default_branch":"main"}""")
                    "/repos/alice/demo/actions/runs/$runId" -> json("""{"id":$actualRunId,"name":"$runName","head_sha":"$sha","workflow_id":42,"run_attempt":$runAttempt,"status":"$liveStatus","conclusion":null,"updated_at":"$liveStatus"}""")
                    "/repos/alice/demo/actions/runs/$runId/jobs" -> {
                        onJobs?.invoke()
                        val jobs = if (member && url.queryParameter("page") == memberPage.toString()) """{"id":$jobId,"name":"$jobName","status":"$liveStatus","conclusion":null,"started_at":"$liveStatus","steps":[{"name":"check","status":"$liveStatus","number":1}]}""" else """{"id":123,"name":"Other job","status":"queued"}"""
                        json("""{"total_count":2,"jobs":[$jobs]}""")
                    }
                    "/repos/alice/demo/actions/jobs/$jobId/logs" -> {
                        onLog?.invoke()
                        when {
                            redirect -> MockResponse().setResponseCode(302).setHeader("Location", download.url("/job.txt?sig=fixture_signed_location").toString())
                            malformedLog != null -> MockResponse().setBody(Buffer().write(requireNotNull(malformedLog)))
                            else -> MockResponse().setResponseCode(logStatus).setHeader("Content-Type", "text/plain").setBody(logBody)
                        }
                    }
                    else -> json("{}", 404)
                }
            }
        }
        api.start(); download.start()
        executor = GithubToolExecutor(GithubClient({ transportToken }, api.url("/").toString()), host)
    }
    @After fun teardown() { download.shutdown(); api.shutdown() }
    private fun json(body: String, status: Int = 200) = MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json").setBody(body)
    private fun call(args: String = """{"run_id":$runId,"job_id":$jobId}""", id: String = "log-call") = ToolCall(id, "read_action_log", toolJson.parseToJsonElement(args).jsonObject)
    private suspend fun ready(call: ToolCall) = assertIs<ToolValidation.Ready>(executor.validate(call))
    private suspend fun execute(call: ToolCall, ready: ToolValidation.Ready) = executor.execute(ValidatedToolCall(call, ready.scope, ready.executionPayload, false))
    private suspend fun executeGrant(call: ToolCall, grant: ToolValidation.RequiresApproval, approved: Boolean = true) = executor.execute(ValidatedToolCall(call, grant.scope, grant.executionPayload, approved))
    private fun output(result: ToolExecutionResult) = toolJson.parseToJsonElement(assertIs<ToolExecutionResult.Success>(result).output).jsonObject
    private fun logRequests() = requests.filter { it.requestUrl?.encodedPath?.endsWith("/logs") == true }
    private fun jobsRequests() = requests.filter { it.requestUrl?.encodedPath?.endsWith("/jobs") == true }
    private fun strictBytes(text: String) = Charsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(text)).remaining()
    private fun assertNoLogOrOutput() { assertTrue(logRequests().isEmpty()); assertTrue(host.outputs.isEmpty()); assertEquals(0, download.requestCount) }

    @Test fun authenticLargeIdLogIsFetchedOnceOnlyAfterStableMembershipValidation() = runBlocking {
        val call = call()
        val ready = ready(call)
        assertEquals(ActionClass.READ, ready.scope.action)
        assertEquals("account:7:repo:11:run:$runId:job:$jobId", ready.scope.resource)
        val plan = toolJson.decodeFromString<GithubToolPlan>(ready.executionPayload)
        assertEquals("read_log", plan.phase)
        assertFalse(plan.output.containsKey("text")); assertFalse(plan.output.containsKey("truncated"))
        assertFalse(ready.executionPayload.contains("Unresolved reference"))
        assertFalse(ready.executionPayload.contains("in_progress")); assertFalse(ready.executionPayload.contains("steps"))
        assertNoLogOrOutput()
        val result = output(execute(call, ready))
        assertEquals("action_log", result.getValue("status").jsonPrimitive.content)
        assertEquals("alice/demo", result.getValue("repository").jsonPrimitive.content)
        assertEquals(11L, result.getValue("repository_id").jsonPrimitive.long)
        assertEquals(runId, result.getValue("run_id").jsonPrimitive.long)
        assertEquals("Build and check", result.getValue("run_name").jsonPrimitive.content)
        assertEquals(jobId, result.getValue("job_id").jsonPrimitive.long)
        assertEquals("Kotlin checks", result.getValue("job_name").jsonPrimitive.content)
        assertEquals(logBody, result.getValue("text").jsonPrimitive.content)
        assertFalse(result.getValue("truncated").jsonPrimitive.boolean)
        assertEquals(1, logRequests().size)
        assertEquals(2, jobsRequests().size)
        assertEquals(7, requests.size)
        assertTrue(requests.all { it.method == "GET" && it.getHeader("Authorization") == "Bearer $transportToken" })
        assertFalse(result.toString().contains(transportToken)); assertFalse(result.containsKey("tests_passed")); assertFalse(result.containsKey("test_execution"))
        assertEquals(listOf(result), host.outputs); assertEquals(0, host.grantSaves)
    }

    @Test fun maximumJsonSafeRunAndJobIdsRemainExactThroughRoutesPlansAndOutput() = runBlocking {
        runId = GithubToolDefinitions.maxRunId; actualRunId = runId
        val call = call(); val ready = ready(call)
        val plan = toolJson.decodeFromString<GithubToolPlan>(ready.executionPayload)
        assertEquals(runId, plan.arguments.getValue("run_id").jsonPrimitive.long)
        assertEquals(jobId, plan.arguments.getValue("job_id").jsonPrimitive.long)
        val result = output(execute(call, ready))
        assertEquals(runId, result.getValue("run_id").jsonPrimitive.long)
        assertEquals(jobId, result.getValue("job_id").jsonPrimitive.long)
        assertTrue(jobsRequests().all { it.requestUrl?.encodedPath == "/repos/alice/demo/actions/runs/$runId/jobs" })
        assertEquals("/repos/alice/demo/actions/jobs/$jobId/logs", logRequests().single().requestUrl?.encodedPath)
    }

    @Test fun appendedLogAndVolatileStatusesStepsAndTimestampsDoNotInvalidateIdentity() = runBlocking {
        val call = call(); val ready = ready(call)
        liveStatus = "completed"
        logBody += "New output appended by live CI\n"
        val result = output(execute(call, ready))
        assertEquals(logBody, result.getValue("text").jsonPrimitive.content)
        assertFalse(result.getValue("truncated").jsonPrimitive.boolean)
        assertEquals(1, logRequests().size)
    }

    @Test fun modelTextCapIsExactUtf8AndNeverSplitsMultibyteCodepoints() = runBlocking {
        val call = call(); val ready = ready(call)
        logBody = "x".repeat(16 * 1024 - 2) + "🙂tail"
        val result = output(execute(call, ready))
        val text = result.getValue("text").jsonPrimitive.content
        assertEquals("x".repeat(16 * 1024 - 2), text)
        assertEquals(16 * 1024 - 2, strictBytes(text)); assertTrue(result.getValue("truncated").jsonPrimitive.boolean)
        val encoded = text.toByteArray(Charsets.UTF_8)
        assertEquals(text, Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(encoded)).toString())
        assertEquals(1, logRequests().size)
    }

    @Test fun exactTextLimitIsNotTruncatedButEscapedJsonRespectsExistingTotalCap() = runBlocking {
        logBody = "界".repeat(5461) + "x"
        val exact = call(id = "exact")
        val exactResult = output(execute(exact, ready(exact)))
        assertEquals(16 * 1024, strictBytes(exactResult.getValue("text").jsonPrimitive.content))
        assertFalse(exactResult.getValue("truncated").jsonPrimitive.boolean)
        logBody = "\u0001".repeat(16 * 1024)
        val escaped = call(id = "escaped")
        val escapedResult = output(execute(escaped, ready(escaped)))
        assertTrue(strictBytes(escapedResult.toString()) <= 60 * 1024)
        assertTrue(escapedResult.getValue("text").jsonPrimitive.content.length < logBody.length)
        assertTrue(escapedResult.getValue("truncated").jsonPrimitive.boolean)
        assertEquals(2, logRequests().size)
    }

    @Test fun apiTruncationFlagIsRetainedEvenWhenBelowModelTextLimit() = runBlocking {
        executor = GithubToolExecutor(GithubClient({ transportToken }, api.url("/").toString(), limits = GithubLimits(maxJobLogBytes = 5)), host)
        logBody = "abc🙂rest"
        val call = call(); val result = output(execute(call, ready(call)))
        assertEquals("abc", result.getValue("text").jsonPrimitive.content)
        assertTrue(result.getValue("truncated").jsonPrimitive.boolean)
        assertEquals(1, logRequests().size)
    }

    @Test fun partialAndEmptyActualLogsAreReturnedWithoutInventedCompletion() = runBlocking {
        for ((index, text) in listOf("Started building\n", "").withIndex()) {
            logBody = text
            val call = call(id = "partial-$index"); val result = output(execute(call, ready(call)))
            assertEquals(text, result.getValue("text").jsonPrimitive.content)
            assertFalse(result.getValue("truncated").jsonPrimitive.boolean)
            assertEquals("action_log", result.getValue("status").jsonPrimitive.content)
            assertFalse(result.containsKey("conclusion")); assertFalse(result.containsKey("operation_completed"))
        }
        assertEquals(2, logRequests().size)
    }

    @Test fun privateConsentIsGrantOnlyFirstWithZeroRunJobsLogsBeforeApprovalAndRepeat() = runBlocking {
        privateRepo = true
        val call = call(); val grant = assertIs<ToolValidation.RequiresApproval>(executor.validate(call))
        assertEquals(ActionClass.PRIVATE_CONTEXT, grant.scope.action)
        assertEquals(1, requests.size); assertTrue(jobsRequests().isEmpty()); assertNoLogOrOutput()
        assertEquals(ToolExecutionResult.KnownFailure, executeGrant(call, grant, false)); assertEquals(1, requests.size)
        val granted = output(executeGrant(call, grant))
        assertEquals("private_access_granted", granted.getValue("status").jsonPrimitive.content)
        assertFalse(granted.getValue("operation_executed").jsonPrimitive.boolean)
        assertFalse(granted.toString().contains("alice/demo")); assertFalse(granted.toString().contains(jobName))
        assertEquals(listOf(Triple(11L, 7L, "endpoint/model")), host.grants)
        assertEquals(1, host.grantSaves); assertEquals(2, requests.size); assertTrue(jobsRequests().isEmpty()); assertTrue(logRequests().isEmpty())
        val result = output(execute(call, ready(call)))
        assertEquals(logBody, result.getValue("text").jsonPrimitive.content)
        assertEquals(1, logRequests().size); assertEquals(2, jobsRequests().size)
    }

    @Test fun failedPrivateGrantNeverRetrievesOrReleasesPrivateLogs() = runBlocking {
        privateRepo = true; host.failGrant = true
        val call = call(); val grant = assertIs<ToolValidation.RequiresApproval>(executor.validate(call))
        assertEquals(ToolExecutionResult.KnownFailure, executeGrant(call, grant))
        assertTrue(host.grants.isEmpty()); assertEquals(1, host.grantSaves)
        assertTrue(jobsRequests().isEmpty()); assertNoLogOrOutput()
    }

    @Test fun publicGuestReadsUseNoBearerIncludingIsolatedSignedDownload() = runBlocking {
        host.account = null; redirect = true
        executor = GithubToolExecutor(GithubClient({ "" }, api.url("/").toString()), host)
        download.enqueue(MockResponse().setBody(logBody))
        val call = call(); val ready = ready(call)
        assertEquals(ActionClass.READ, ready.scope.action)
        val result = output(execute(call, ready))
        assertEquals(logBody, result.getValue("text").jsonPrimitive.content)
        assertTrue(requests.all { it.getHeader("Authorization") == null })
        val downloaded = download.takeRequest()
        assertNull(downloaded.getHeader("Authorization")); assertNull(downloaded.getHeader("Cookie"))
        assertFalse(result.toString().contains("fixture_signed_location")); assertFalse(result.toString().contains("http://"))
        assertEquals(1, logRequests().size); assertEquals(1, download.requestCount); assertEquals(0, host.grantSaves)
    }

    @Test fun authenticatedSignedDownloadNeverReceivesBearerAndNoUrlIsEmitted() = runBlocking {
        redirect = true; download.enqueue(MockResponse().setBody(logBody))
        val call = call(); val result = output(execute(call, ready(call)))
        assertEquals(logBody, result.getValue("text").jsonPrimitive.content)
        assertEquals("Bearer $transportToken", logRequests().single().getHeader("Authorization"))
        val downloaded = download.takeRequest()
        assertNull(downloaded.getHeader("Authorization")); assertNull(downloaded.getHeader("Cookie")); assertNull(downloaded.getHeader("X-GitHub-Api-Version"))
        assertFalse(result.toString().contains("fixture_signed_location")); assertFalse(result.containsKey("url"))
        assertEquals(1, logRequests().size); assertEquals(1, download.requestCount)
    }

    @Test fun privateGuestIsDeniedEvenWithForgedZeroAccountGrant() = runBlocking {
        privateRepo = true; host.account = null; host.grants += Triple(11L, 0L, host.context.modelScope)
        executor = GithubToolExecutor(GithubClient({ "" }, api.url("/").toString()), host)
        assertEquals(ToolValidation.Denied, executor.validate(call()))
        assertTrue(jobsRequests().isEmpty()); assertNoLogOrOutput(); assertEquals(0, host.grantSaves)
    }

    @Test fun jobMustBeMemberOfSpecifiedRepositoryRunAndRequestedJobsPage() = runBlocking {
        val arbitraryJob = call("""{"run_id":$runId,"job_id":999}""")
        assertEquals(ToolValidation.Denied, executor.validate(arbitraryJob))
        val otherRun = call("""{"run_id":${runId + 1},"job_id":$jobId}""")
        assertEquals(ToolValidation.Denied, executor.validate(otherRun))
        val otherRepo = call("""{"repository":"other/repo","run_id":$runId,"job_id":$jobId}""")
        assertEquals(ToolValidation.Denied, executor.validate(otherRepo))
        memberPage = 3
        assertEquals(ToolValidation.Denied, executor.validate(call()))
        assertNoLogOrOutput()
        val paged = call("""{"run_id":$runId,"job_id":$jobId,"page":3,"per_page":7}""")
        val result = output(execute(paged, ready(paged)))
        assertEquals(jobId, result.getValue("job_id").jsonPrimitive.long)
        assertEquals(3, result.getValue("jobs_page").jsonPrimitive.int)
        assertTrue(jobsRequests().takeLast(2).all { it.requestUrl?.queryParameter("page") == "3" && it.requestUrl?.queryParameter("per_page") == "7" })
        assertEquals(1, logRequests().size)
    }

    @Test fun membershipRemovalAndStableIdentityChangesDenyBeforeLogEndpoint() = runBlocking {
        val call = call(); val ready = ready(call)
        member = false; assertEquals(ToolExecutionResult.KnownFailure, execute(call, ready)); member = true
        jobName = "Different job"; assertEquals(ToolExecutionResult.KnownFailure, execute(call, ready)); jobName = "Kotlin checks"
        runName = "Different workflow"; assertEquals(ToolExecutionResult.KnownFailure, execute(call, ready)); runName = "Build and check"
        runAttempt++; assertEquals(ToolExecutionResult.KnownFailure, execute(call, ready)); runAttempt--
        actualRunId++; assertEquals(ToolExecutionResult.KnownFailure, execute(call, ready)); actualRunId--
        actualRepoId++; assertEquals(ToolExecutionResult.KnownFailure, execute(call, ready)); actualRepoId--
        actualRepoName = "alice/other"; assertEquals(ToolExecutionResult.KnownFailure, execute(call, ready))
        assertNoLogOrOutput()
    }

    @Test fun changedAccountRunModelAndForgedArgsOrPlanDenyBeforeLogRetrieval() = runBlocking {
        val call = call(); val ready = ready(call); val account = host.account
        val count = requests.size
        host.account = GithubToolAccount(8, "bob"); assertEquals(ToolExecutionResult.KnownFailure, execute(call, ready)); host.account = account
        host.current = false; assertEquals(ToolExecutionResult.KnownFailure, execute(call, ready)); host.current = true
        host.context = host.context.copy(modelScope = "other/model"); assertEquals(ToolExecutionResult.KnownFailure, execute(call, ready)); host.context = host.context.copy(modelScope = "endpoint/model")
        assertEquals(count, requests.size)
        val changed = call("""{"run_id":$runId,"job_id":999}""")
        assertEquals(ToolExecutionResult.KnownFailure, execute(changed, ready))
        assertEquals(ToolExecutionResult.KnownFailure, execute(call(id = "other-call"), ready))
        val altered = toolJson.decodeFromString<GithubToolPlan>(ready.executionPayload).let { it.copy(output = JsonObject(it.output + ("job_id" to JsonPrimitive(999)))) }
        assertEquals(ToolExecutionResult.KnownFailure, executor.execute(ValidatedToolCall(call, ready.scope, toolJson.encodeToString(altered), false)))
        assertNoLogOrOutput()
    }

    @Test fun accountOrGrantChangesDuringMembershipRecheckPreventLogFetch() = runBlocking {
        val call = call(); val ready = ready(call)
        onJobs = { host.account = GithubToolAccount(8, "bob") }
        assertEquals(ToolExecutionResult.KnownFailure, execute(call, ready)); assertNoLogOrOutput()
        host.account = GithubToolAccount(7, "alice"); onJobs = null; privateRepo = true
        host.grants += Triple(11L, 7L, host.context.modelScope)
        val privateReady = ready(call)
        onJobs = { host.grants.clear() }
        assertEquals(ToolExecutionResult.KnownFailure, execute(call, privateReady)); assertNoLogOrOutput()
    }

    @Test fun accountRunOrGrantChangesDuringLogFetchWithholdEmission() = runBlocking {
        val call = call(); val ready = ready(call)
        onLog = { host.account = GithubToolAccount(8, "bob") }
        assertEquals(ToolExecutionResult.KnownFailure, execute(call, ready)); assertTrue(host.outputs.isEmpty())
        host.account = GithubToolAccount(7, "alice"); onLog = null
        val runReady = ready(call); onLog = { host.current = false }
        assertEquals(ToolExecutionResult.KnownFailure, execute(call, runReady)); assertTrue(host.outputs.isEmpty())
        host.current = true; onLog = null; privateRepo = true
        host.grants += Triple(11L, 7L, host.context.modelScope)
        val privateReady = ready(call); onLog = { host.grants.clear() }
        assertEquals(ToolExecutionResult.KnownFailure, execute(call, privateReady)); assertTrue(host.outputs.isEmpty())
        assertEquals(3, logRequests().size)
    }

    @Test fun absentUnavailableOrMalformedLogNeverReturnsRawErrorsOrFakeSuccess() = runBlocking {
        for ((index, status) in listOf(404, 403, 503).withIndex()) {
            logStatus = status; logBody = "private error body ghp_${"x".repeat(36)} fixture_signed_location"
            val call = call(id = "no-log-$index")
            assertEquals(ToolExecutionResult.KnownFailure, execute(call, ready(call)))
            assertTrue(host.outputs.isEmpty())
        }
        logStatus = 200; malformedLog = byteArrayOf(0xc3.toByte(), 0x28)
        val bad = call(id = "bad-utf8")
        assertEquals(ToolExecutionResult.KnownFailure, execute(bad, ready(bad)))
        assertTrue(host.outputs.isEmpty()); assertEquals(4, logRequests().size)
    }

    @Test fun suspiciousSecretsAnywhereInFullFetchedTextAreWithheldBeforeTruncationOrEmit() = runBlocking {
        val secrets = listOf("ghp_${"x".repeat(36)}", "-----BEGIN PRIVATE KEY-----\nfixture", "api_key=${"x".repeat(24)}", "Authorization: Bearer ${"x".repeat(24)}", "prefix\u0000suffix")
        for ((index, secret) in secrets.withIndex()) {
            logBody = "x".repeat(20 * 1024) + "\n" + secret
            val call = call(id = "secret-$index")
            val ready = ready(call)
            assertFalse(ready.executionPayload.contains(secret))
            assertEquals(ToolExecutionResult.KnownFailure, execute(call, ready))
            assertTrue(host.outputs.isEmpty())
        }
        assertEquals(secrets.size, logRequests().size)
    }

    @Test fun hostKnownAppKeyGuardAndOutputEnrichmentRemainFailClosed() = runBlocking {
        host.knownAppKey = "fixtureKnownOpaqueCredential"
        logBody = "Output includes fixtureKnownOpaqueCredential"
        val call = call(); assertEquals(ToolExecutionResult.KnownFailure, execute(call, ready(call)))
        assertTrue(host.outputs.isEmpty())
        host.knownAppKey = null; host.enrichOutput = true; logBody = "ordinary actual output\n"
        assertEquals(ToolExecutionResult.KnownFailure, execute(call, ready(call)))
        assertEquals(1, host.outputs.size); assertEquals(logBody, host.outputs.single().getValue("text").jsonPrimitive.content)
        assertEquals(2, logRequests().size)
    }

    @Test fun identityNamesAreBoundedAndSecretScannedBeforeSerializingAnyPlan() = runBlocking {
        jobName = "x".repeat(1025)
        assertEquals(ToolValidation.Denied, executor.validate(call()))
        jobName = "ghp_${"x".repeat(36)}"
        assertEquals(ToolValidation.Denied, executor.validate(call()))
        jobName = "Kotlin checks"; runName = "ghp_${"x".repeat(36)}"
        assertEquals(ToolValidation.Denied, executor.validate(call()))
        assertNoLogOrOutput()
    }

    @Test fun strictSchemaRequiredSafeLongIdsUnknownFieldsAndPagingDenyBeforeHttp() = runBlocking {
        val schema = executor.definitions.single { it.name == "read_action_log" }.parameters
        assertFalse(schema.getValue("additionalProperties").jsonPrimitive.boolean)
        assertEquals(setOf("run_id", "job_id"), schema.getValue("required").jsonArray.map { it.jsonPrimitive.content }.toSet())
        val properties = schema.getValue("properties").jsonObject
        assertEquals(setOf("repository", "run_id", "job_id", "page", "per_page"), properties.keys)
        for (key in listOf("run_id", "job_id")) {
            val idSchema = properties.getValue(key).jsonObject
            assertEquals("integer", idSchema.getValue("type").jsonPrimitive.content)
            assertEquals(1L, idSchema.getValue("minimum").jsonPrimitive.long)
            assertEquals(GithubToolDefinitions.maxRunId, idSchema.getValue("maximum").jsonPrimitive.long)
            for (bad in listOf("0", "-1", "1.5", "1e3", "\"5000000000\"", "true", "null", (GithubToolDefinitions.maxRunId + 1).toString(), Long.MAX_VALUE.toString())) {
                val args = if (key == "run_id") """{"run_id":$bad,"job_id":$jobId}""" else """{"run_id":$runId,"job_id":$bad}"""
                assertEquals(ToolValidation.Denied, executor.validate(call(args)), "$key=$bad")
                assertEquals(0, requests.size, "Invalid $key=$bad must not reach HTTP")
            }
        }
        for (key in listOf("page", "per_page")) {
            for (bad in listOf("0", "-1", "1.0", "1e1", "true", "null", "\"1\"")) {
                val args = """{"run_id":$runId,"job_id":$jobId,"$key":$bad}"""
                assertEquals(ToolValidation.Denied, executor.validate(call(args)), "$key=$bad")
                assertEquals(0, requests.size, "Invalid $key=$bad must not reach HTTP")
            }
        }
        for (args in listOf("{}", """{"run_id":$runId}""", """{"job_id":$jobId}""", """{"run_id":$runId,"job_id":$jobId,"unknown":true}""", """{"run_id":$runId,"job_id":$jobId,"page":1001}""", """{"run_id":$runId,"job_id":$jobId,"per_page":31}""", """{"run_id":$runId,"job_id":$jobId,"page":"1"}""", """{"repository":"../other","run_id":$runId,"job_id":$jobId}""")) {
            assertEquals(ToolValidation.Denied, executor.validate(call(args)))
        }
        assertEquals(0, requests.size); assertNoLogOrOutput()
    }
}
