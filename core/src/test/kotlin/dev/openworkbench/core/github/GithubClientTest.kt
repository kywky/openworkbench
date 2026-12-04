package dev.openworkbench.core.github

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

class GithubClientTest {
    private lateinit var server: MockWebServer
    private val base = "a".repeat(40)
    private val tree = "b".repeat(40)
    private val newCommit = "c".repeat(40)
    private val secret = "github_test_secret_never_log"
    @Before fun setup() { server = MockWebServer(); server.start() }
    @After fun teardown() { server.shutdown() }
    private fun client(http: OkHttpClient = OkHttpClient(), limits: GithubLimits = GithubLimits()) = GithubClient({ secret }, server.url("/").toString(), http, limits)
    private fun json(body: String, status: Int = 200) = MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json").setBody(body)
    private fun repo(fullName: String = "alice/demo", fork: Boolean = false, parent: String? = null): String {
        val parts = fullName.split('/')
        return """{"id":1,"name":"${parts[1]}","full_name":"$fullName","owner":{"login":"${parts[0]}"},"fork":$fork,"private":true,"default_branch":"main","topics":["kotlin"],"license":{"key":"mit","name":"MIT"}${parent?.let { ",\"parent\":${repo(it)}" }.orEmpty()}}"""
    }
    private fun ref(sha: String = base) = """{"ref":"refs/heads/main","object":{"type":"commit","sha":"$sha"}}"""

    @Test fun headersPaginationAndPrivateMetadataArePreserved() = runBlocking {
        server.enqueue(json("[${repo()}]").setHeader("Link", "<${server.url("/user/repos?page=2&per_page=1")}>; rel=\"next\"").setHeader("X-RateLimit-Limit", "5000").setHeader("X-RateLimit-Remaining", "4999").setHeader("X-RateLimit-Reset", "1700000000"))
        val page = client().ownedRepos(PageRequest(1, 1))
        assertEquals(2, page.nextPage)
        assertEquals(4999L, page.metadata.rateLimit?.remaining)
        assertTrue(page.items.single().isPrivate)
        assertEquals("mit", page.items.single().license?.key)
        assertEquals(listOf("kotlin"), page.items.single().topics)
        val request = server.takeRequest()
        assertEquals("Bearer $secret", request.getHeader("Authorization"))
        assertEquals("application/vnd.github+json", request.getHeader("Accept"))
        assertEquals("2022-11-28", request.getHeader("X-GitHub-Api-Version"))
        assertEquals("owner", request.requestUrl?.queryParameter("affiliation"))
        assertEquals("1", request.requestUrl?.queryParameter("per_page"))
    }
    @Test fun searchQueryIsEncodedAndExternalPaginationIsNotFollowed() = runBlocking {
        server.enqueue(json("""{"total_count":7,"incomplete_results":true,"items":[${repo()}]}""").setHeader("Link", "<https://evil.invalid/search/repositories?page=2>; rel=\"next\""))
        val result = client().searchRepos("android language:Kotlin & private", PageRequest(1, 10))
        assertEquals(7, result.totalCount); assertTrue(result.incompleteResults); assertNull(result.nextPage)
        val request = server.takeRequest()
        assertEquals("android language:Kotlin & private", request.requestUrl?.queryParameter("q"))
        assertEquals(1, server.requestCount)
    }
    @Test fun primaryAndSecondaryRateLimitsAreStructuredAndDoNotExposeToken() = runBlocking {
        server.enqueue(json("""{"message":"API rate limit exceeded $secret"}""", 403).setHeader("X-RateLimit-Remaining", "0").setHeader("X-RateLimit-Reset", "1700000999").setHeader("X-GitHub-Request-Id", "A1:B2"))
        try { client().user(); fail("Expected rate limit") } catch (e: GithubApiException) {
            assertEquals(GithubErrorKind.RATE_LIMIT, e.info.kind)
            assertEquals(403, e.info.metadata?.status)
            assertEquals(1700000999L, e.info.metadata?.rateLimit?.resetEpochSeconds)
            assertFalse(e.toString().contains(secret)); assertNull(e.cause)
        }
        server.enqueue(json("""{"message":"secondary rate limit"}""", 403).setHeader("Retry-After", "60"))
        try { client().user(); fail("Expected secondary limit") } catch (e: GithubApiException) {
            assertEquals(GithubErrorKind.RATE_LIMIT, e.info.kind)
            assertEquals(60L, e.info.metadata?.rateLimit?.retryAfterSeconds)
        }
    }
    @Test fun redirectsNeverReceiveCredentialsOrReplayWrites() = runBlocking {
        val other = MockWebServer(); other.start()
        try {
            server.enqueue(MockResponse().setResponseCode(307).setHeader("Location", other.url("/steal").toString()))
            val result = client().star("alice", "demo")
            assertIs<GithubWriteResult.Rejected>(result)
            assertEquals(307, result.error.metadata?.status)
            assertEquals(0, other.requestCount)
            assertEquals(1, server.requestCount)
        } finally { other.shutdown() }
    }
    @Test fun disconnectedWriteIsUnknownAndNotRetried() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        val result = client().createBranch("alice", "demo", "task/one", base)
        assertIs<GithubWriteResult.Unknown>(result)
        assertEquals(GithubErrorKind.TRANSPORT, result.error.kind)
        assertEquals(1, server.requestCount)
    }
    @Test fun timeoutAfterRequestIsUnknownNotComplete() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val http = OkHttpClient.Builder().readTimeout(100, TimeUnit.MILLISECONDS).build()
        val result = client(http).star("alice", "demo")
        assertIs<GithubWriteResult.Unknown>(result)
        assertEquals(1, server.requestCount)
    }
    @Test fun okhttp503RetryAfterZeroCannotReplayAWrite() = runBlocking {
        server.enqueue(json("{}", 503).setHeader("Retry-After", "0"))
        server.enqueue(MockResponse().setResponseCode(204))
        val result = client().star("alice", "demo")
        assertIs<GithubWriteResult.Unknown>(result)
        assertEquals(503, result.error.metadata?.status)
        assertEquals(0L, result.error.metadata?.rateLimit?.retryAfterSeconds)
        assertEquals(1, server.requestCount)
    }
    @Test fun responseLimitAppliesToDeclaredAndStreamedBodies() = runBlocking {
        server.enqueue(json("x".repeat(2048)))
        try { client(limits = GithubLimits(maxResponseBytes = 1024)).user(); fail("Expected limit") } catch (e: GithubApiException) { assertEquals(GithubErrorKind.RESPONSE_TOO_LARGE, e.info.kind) }
        server.enqueue(MockResponse().setChunkedBody("x".repeat(2048), 17))
        val result = client(limits = GithubLimits(maxResponseBytes = 1024)).createBranch("alice", "demo", "task", base)
        assertIs<GithubWriteResult.Unknown>(result)
        assertEquals(GithubErrorKind.RESPONSE_TOO_LARGE, result.error.kind)
    }
    @Test fun cancellationCancelsTheCallAndIsPropagated() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val task = async { client().user() }
        // Blocking on a different dispatcher allows the child coroutine to enqueue its request.
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { assertNotNull(server.takeRequest(5, TimeUnit.SECONDS)) }
        task.cancelAndJoin()
        assertTrue(task.isCancelled)
        assertEquals(1, server.requestCount)
    }
    @Test fun pathsRejectTraversalBeforeNetworkAndEncodeSpaces() = runBlocking {
        val client = client()
        for (path in listOf("../secret", "a/../b", "/absolute", "a//b", "a\\b", "a/./b")) {
            try { client.contents("alice", "demo", path); fail("Expected invalid path") } catch (_: IllegalArgumentException) { }
        }
        try { client.createBranch("alice", "demo", "../bad", base); fail("Expected invalid ref") } catch (_: IllegalArgumentException) { }
        assertEquals(0, server.requestCount)
        server.enqueue(json("""{"name":"hello world.md","path":"docs/hello world.md","sha":"$base"}"""))
        assertIs<GithubContents.File>(client.contents("alice", "demo", "docs/hello world.md").value)
        assertEquals("/repos/alice/demo/contents/docs/hello%20world.md", server.takeRequest().path)
    }
    @Test fun forkAcceptedAndReadOnlyPollingIncludingBranchDelay() = runBlocking {
        server.enqueue(json("""{"login":"bob"}"""))
        server.enqueue(json("{}", 404))
        server.enqueue(json(repo("bob/demo", true, "alice/demo"), 202))
        val client = client()
        val created = client.createFork("alice", "demo")
        assertIs<GithubWriteResult.Accepted<GithubRepository>>(created)
        assertEquals(202, created.metadata.status)
        server.enqueue(json("{}", 404))
        server.enqueue(json(repo("bob/demo", true, "alice/demo")))
        server.enqueue(json("{}", 404))
        server.enqueue(json(repo("bob/demo", true, "alice/demo")))
        server.enqueue(json(ref()))
        val ready = client.awaitForkReady("bob", "demo", "alice", "demo", maxAttempts = 3, pollIntervalMillis = 1)
        assertIs<GithubForkReadiness.Ready>(ready); assertEquals(base, ready.sha)
        val requests = (1..server.requestCount).map { server.takeRequest() }
        assertEquals(1, requests.count { it.method == "POST" })
        assertTrue(requests.drop(3).all { it.method == "GET" })
    }
    @Test fun existingForkDoesNotPostAndWrongRepositoryIsRejected() = runBlocking {
        server.enqueue(json("""{"login":"bob"}"""))
        server.enqueue(json(repo("bob/demo", true, "alice/demo")))
        assertIs<GithubWriteResult.Completed<GithubRepository>>(client().createFork("alice", "demo"))
        assertEquals(2, server.requestCount)
        server.enqueue(json("""{"login":"bob"}"""))
        server.enqueue(json(repo("bob/demo")))
        assertIs<GithubWriteResult.Rejected>(client().createFork("alice", "demo"))
        assertTrue((1..server.requestCount).map { server.takeRequest() }.all { it.method == "GET" })
    }
    @Test fun unknownForkCreationCanBeVerifiedWithoutReposting() = runBlocking {
        server.enqueue(json("""{"login":"bob"}""")); server.enqueue(json("{}", 404))
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        val client = client()
        assertIs<GithubWriteResult.Unknown>(client.createFork("alice", "demo"))
        server.enqueue(json(repo("bob/demo", true, "alice/demo"))); server.enqueue(json(ref()))
        assertIs<GithubForkReadiness.Ready>(client.verifyForkReady("bob", "demo", "alice", "demo"))
        val requests = (1..server.requestCount).map { server.takeRequest() }
        assertEquals(1, requests.count { it.method == "POST" })
    }
    @Test fun upstreamConflictIsNotReportedAsSuccess() = runBlocking {
        server.enqueue(json("""{"message":"merge conflict"}""", 409))
        val result = client().mergeUpstream("bob", "demo", "main")
        assertIs<GithubWriteResult.Rejected>(result); assertEquals(GithubErrorKind.CONFLICT, result.error.kind)
    }
    @Test fun initialCommitConcurrencyGuardPreventsAnyWrites() = runBlocking {
        server.enqueue(json(ref("d".repeat(40))))
        val result = client().batchCommit("alice", "demo", "main", base, "task", listOf(GithubFileEdit("file.kt", "hello")))
        assertIs<GithubWriteResult.Rejected>(result)
        assertEquals(GithubErrorKind.CONCURRENT_UPDATE, result.error.kind)
        assertEquals("base_guard", result.stage)
        assertEquals(1, server.requestCount)
        assertEquals("GET", server.takeRequest().method)
    }
    private fun enqueueBatchPrefix() {
        server.enqueue(json(ref()))
        server.enqueue(json("""{"sha":"$base","tree":{"sha":"$tree"}}"""))
        server.enqueue(json("""{"sha":"$tree","truncated":false,"tree":[{"path":"file.kt","mode":"100755","type":"blob","sha":"$base"},{"path":"old.kt","mode":"100644","type":"blob","sha":"$base"}]}"""))
        server.enqueue(json("""{"sha":"${"e".repeat(40)}"}""", 201))
        server.enqueue(json("""{"sha":"$tree"}""", 201))
        server.enqueue(json("""{"sha":"$newCommit","tree":{"sha":"$tree"},"html_url":"https://github.com/alice/demo/commit/$newCommit"}""", 201))
    }
    @Test fun finalCommitConcurrencyGuardDoesNotUpdateTheRef() = runBlocking {
        enqueueBatchPrefix(); server.enqueue(json(ref("d".repeat(40))))
        val result = client().batchCommit("alice", "demo", "main", base, "task", listOf(GithubFileEdit("file.kt", "hello")))
        assertIs<GithubWriteResult.Rejected>(result)
        assertEquals(GithubErrorKind.CONCURRENT_UPDATE, result.error.kind)
        assertEquals("pre_update_guard", result.stage)
        assertEquals(7, server.requestCount)
        assertFalse((1..server.requestCount).map { server.takeRequest() }.any { it.method == "PATCH" })
    }
    @Test fun successfulBatchUsesOneParentAndNonForceUpdateWithAuthenticSha() = runBlocking {
        enqueueBatchPrefix(); server.enqueue(json(ref())); server.enqueue(json(ref(newCommit)))
        val result = client().batchCommit("alice", "demo", "main", base, "task", listOf(GithubFileEdit("file.kt", "hello"), GithubFileEdit("old.kt", null)))
        assertIs<GithubWriteResult.Completed<GithubBatchCommit>>(result)
        assertEquals(newCommit, result.value.sha)
        val requests = (1..server.requestCount).map { server.takeRequest() }
        assertEquals("1", requests[2].requestUrl?.queryParameter("recursive"))
        val treeBody = githubJson.parseToJsonElement(requests[4].body.readUtf8()).jsonObject
        assertEquals("100755", treeBody.getValue("tree").jsonArray[0].jsonObject.getValue("mode").jsonPrimitive.content)
        assertEquals(JsonNull, treeBody.getValue("tree").jsonArray[1].jsonObject["sha"])
        val commitBody = githubJson.parseToJsonElement(requests[5].body.readUtf8()).jsonObject
        assertEquals(base, commitBody.getValue("parents").jsonArray.single().jsonPrimitive.content)
        val final = requests.last()
        assertEquals("PATCH", final.method); assertEquals("/repos/alice/demo/git/refs/heads/main", final.path)
        val finalBody = githubJson.parseToJsonElement(final.body.readUtf8()).jsonObject
        assertEquals("false", finalBody.getValue("force").jsonPrimitive.content)
        assertEquals(newCommit, finalBody.getValue("sha").jsonPrimitive.content)
    }
    @Test fun finalRefTimeoutLeavesUnknownStageAndNeverRetries() = runBlocking {
        enqueueBatchPrefix(); server.enqueue(json(ref())); server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        val result = client().batchCommit("alice", "demo", "main", base, "task", listOf(GithubFileEdit("file.kt", "hello")))
        assertIs<GithubWriteResult.Unknown>(result); assertEquals("update_ref", result.stage)
        assertEquals(newCommit, result.attemptedSha)
        assertEquals("https://github.com/alice/demo/commit/$newCommit", result.resourceUrl)
        assertEquals(8, server.requestCount)
    }
    @Test fun unsafeTreeTypesAndTruncationAreRejectedBeforeWrites() = runBlocking {
        for ((mode, type, truncated) in listOf(Triple("120000", "blob", false), Triple("160000", "commit", false), Triple("040000", "tree", false), Triple("100644", "blob", true))) {
            server.enqueue(json(ref()))
            server.enqueue(json("""{"sha":"$base","tree":{"sha":"$tree"}}"""))
            server.enqueue(json("""{"sha":"$tree","truncated":$truncated,"tree":[{"path":"unsafe","mode":"$mode","type":"$type","sha":"$base"}]}"""))
            val result = client().batchCommit("alice", "demo", "main", base, "task", listOf(GithubFileEdit("unsafe", "text")))
            assertIs<GithubWriteResult.Rejected>(result)
            assertEquals(GithubErrorKind.VALIDATION, result.error.kind)
            assertEquals(if (truncated) "truncated_base_tree" else "unsupported_file_type", result.stage)
        }
        assertEquals(12, server.requestCount)
        assertTrue((1..server.requestCount).map { server.takeRequest() }.all { it.method == "GET" })
    }
    @Test fun newFileBeneathSymlinkIsRejectedBeforeWrites() = runBlocking {
        server.enqueue(json(ref()))
        server.enqueue(json("""{"sha":"$base","tree":{"sha":"$tree"}}"""))
        server.enqueue(json("""{"sha":"$tree","truncated":false,"tree":[{"path":"link","mode":"120000","type":"blob","sha":"$base"}]}"""))
        val result = client().batchCommit("alice", "demo", "main", base, "task", listOf(GithubFileEdit("link/child.kt", "text")))
        assertIs<GithubWriteResult.Rejected>(result)
        assertEquals("unsupported_file_type", result.stage)
        assertEquals(3, server.requestCount)
    }
    @Test fun searchSortAndOrderUseValidatedQueryParameters() = runBlocking {
        server.enqueue(json("""{"total_count":0,"items":[]}"""))
        val client = client()
        client.searchRepos("language:Kotlin", sort = "stars", order = "desc")
        val request = server.takeRequest()
        assertEquals("stars", request.requestUrl?.queryParameter("sort")); assertEquals("desc", request.requestUrl?.queryParameter("order"))
        try { client.searchRepos("kotlin", sort = "invalid"); fail("Expected invalid sort") } catch (_: IllegalArgumentException) { }
        assertEquals(1, server.requestCount)
    }
    @Test fun actionsDispatchIsAcceptedNotExecutionCompletionAndPrKeepsServerUrl() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(204))
        val client = client()
        assertIs<GithubWriteResult.Accepted<Unit>>(client.dispatchWorkflow("alice", "demo", "build.yml", "main", mapOf("task" to "42")))
        server.enqueue(json("""{"number":42,"state":"open","title":"Task delivery","html_url":"https://github.com/alice/demo/pull/42"}""", 201))
        val pr = client.createPullRequest("alice", "demo", "Task delivery", "bob:task/42", "main", "Changed files")
        assertIs<GithubWriteResult.Completed<GithubPullRequest>>(pr)
        assertEquals("https://github.com/alice/demo/pull/42", pr.value.htmlUrl)
        server.takeRequest()
        val request = server.takeRequest()
        assertEquals("bob:task/42", githubJson.parseToJsonElement(request.body.readUtf8()).jsonObject.getValue("head").jsonPrimitive.content)
    }
}
