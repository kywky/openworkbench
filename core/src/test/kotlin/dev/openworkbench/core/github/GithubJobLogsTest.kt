package dev.openworkbench.core.github

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.EventListener
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.test.*

class GithubJobLogsTest {
    private lateinit var api: MockWebServer
    private lateinit var download: MockWebServer
    private val bearer = "github_test_bearer_not_for_download"
    private val signedSecret = "signed_private_location_secret"
    private val bigId = 9_007_199_254_740_991L
    @Before fun setup() { api = MockWebServer(); api.start(); download = MockWebServer(); download.start() }
    @After fun teardown() { download.shutdown(); api.shutdown() }
    private fun client(http: OkHttpClient = OkHttpClient(), limits: GithubLimits = GithubLimits()) = GithubClient({ bearer }, api.url("/").toString(), http, limits)
    private fun redirect(location: String = download.url("/job.txt?sig=$signedSecret").toString()) = MockResponse().setResponseCode(302).setHeader("Location", location)
    private suspend fun failure(block: suspend () -> Unit): GithubApiException {
        try { block(); fail("Expected sanitized failure") } catch (e: GithubApiException) { return e }
    }

    @Test fun signedDownloadIsIsolatedFromBearerCookiesAuthenticatorsInterceptorsAndListeners() = runBlocking {
        var tokenReads = 0
        var interceptorCalls = 0
        var authenticatorCalls = 0
        val listenerUrls = mutableListOf<String>()
        val http = OkHttpClient.Builder()
            .cookieJar(object : CookieJar {
                override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = Unit
                override fun loadForRequest(url: HttpUrl) = listOf(Cookie.Builder().name("private_cookie").value(bearer).domain(url.host).build())
            })
            .authenticator(Authenticator { _, _ -> authenticatorCalls++; null })
            .addInterceptor { chain -> interceptorCalls++; chain.proceed(chain.request().newBuilder().header("Authorization", "Bearer interceptor_secret").build()) }
            .addNetworkInterceptor { chain -> interceptorCalls++; chain.proceed(chain.request()) }
            .eventListener(object : EventListener() { override fun callStart(call: Call) { listenerUrls += call.request().url.toString() } })
            .build()
        api.enqueue(redirect().setHeader("X-RateLimit-Remaining", "4999"))
        download.enqueue(MockResponse().setBody("2026-11-28T00:00:00Z real job output\n"))
        val result = GithubClient({ tokenReads++; bearer }, api.url("/").toString(), http).jobLogs("alice", "demo", bigId)
        assertEquals("2026-11-28T00:00:00Z real job output\n", result.value.text)
        assertFalse(result.value.truncated)
        assertEquals(302, result.metadata.status)
        assertEquals(4999L, result.metadata.rateLimit?.remaining)
        val apiRequest = assertNotNull(api.takeRequest(5, TimeUnit.SECONDS))
        assertEquals("/repos/alice/demo/actions/jobs/$bigId/logs", apiRequest.path)
        assertEquals("Bearer $bearer", apiRequest.getHeader("Authorization"))
        assertNull(apiRequest.getHeader("Cookie"))
        val downloaded = assertNotNull(download.takeRequest(5, TimeUnit.SECONDS))
        assertEquals("GET", downloaded.method)
        assertNull(downloaded.getHeader("Authorization")); assertNull(downloaded.getHeader("Cookie"))
        assertNull(downloaded.getHeader("X-GitHub-Api-Version"))
        assertEquals("text/plain", downloaded.getHeader("Accept"))
        assertEquals(1, tokenReads); assertEquals(0, interceptorCalls); assertEquals(0, authenticatorCalls)
        assertTrue(listenerUrls.isEmpty()) // Includes API response headers carrying signed Location.
        assertFalse(result.toString().contains(signedSecret)); assertFalse(result.value.toString().contains("real job output"))
    }

    @Test fun directTextUsesRealLongIdAndAuthenticOptionalRunAttempt() = runBlocking {
        api.enqueue(MockResponse().setBody("hello 世界\n"))
        assertEquals("hello 世界\n", client().jobLogs("alice", "demo", bigId).value.text)
        assertEquals("/repos/alice/demo/actions/jobs/$bigId/logs", api.takeRequest().path)
        api.enqueue(MockResponse().setBody(""))
        assertEquals(GithubLogText("", false), client().jobLogs("alice", "demo", 1).value)
        api.takeRequest()
        api.enqueue(MockResponse().setBody("""{"id":$bigId,"run_attempt":4,"run_number":10}"""))
        assertEquals(4L, client().run("alice", "demo", bigId).value.runAttempt)
        api.enqueue(MockResponse().setBody("""{"id":$bigId}"""))
        assertNull(client().run("alice", "demo", bigId).value.runAttempt)
        for (id in listOf(0L, -1L)) {
            try { client().jobLogs("alice", "demo", id); fail("Invalid ID") } catch (_: IllegalArgumentException) { }
        }
        assertEquals(4, api.requestCount)
    }

    @Test fun maliciousLocationsAreRejectedWithoutFollowingOrLeakingSignedLocation() = runBlocking {
        val locations = listOf(
            "file:///sdcard/private?sig=$signedSecret",
            "http://192.168.1.1/log?sig=$signedSecret",
            "http://evil.invalid/log?sig=$signedSecret",
            "https://localhost/log?sig=$signedSecret",
            "https://127.0.0.1/log?sig=$signedSecret",
            "https://evil.invalid/log?sig=$signedSecret",
            "https://api.github.com/log?sig=$signedSecret",
            "https://actions.githubusercontent.com.evil.invalid/log?sig=$signedSecret",
            "https://evilblob.core.windows.net.invalid/log?sig=$signedSecret",
            "https://results.actions.githubusercontent.com:444/log?sig=$signedSecret",
            "https://user:password@results.actions.githubusercontent.com/log?sig=$signedSecret",
            "https://results.actions.githubusercontent.com/log?sig=$signedSecret#fragment",
            "https://results.actions.githubusercontent.com/log",
            "/relative?sig=$signedSecret"
        )
        for (location in locations) {
            api.enqueue(redirect(location))
            val error = failure { client().jobLogs("alice", "demo", bigId) }
            assertEquals(GithubErrorKind.INVALID_RESPONSE, error.info.kind)
            assertFalse(error.toString().contains(signedSecret)); assertFalse(error.info.toString().contains(location)); assertNull(error.cause)
        }
        assertEquals(locations.size, api.requestCount); assertEquals(0, download.requestCount)
    }

    @Test fun productionApiNeverAllowsLoopbackHttpDownload() = runBlocking {
        // Pure transport provenance check: no network is needed for a production base.
        val transport = GithubTransport("https://api.github.com", OkHttpClient(), { bearer }, GithubLimits())
        val check = transport.javaClass.getDeclaredMethod("allowedLogLocation", HttpUrl::class.java).apply { isAccessible = true }
        assertFalse(check.invoke(transport, download.url("/job.txt?sig=$signedSecret")) as Boolean)
        assertTrue(check.invoke(transport, "https://productionresultssa1.blob.core.windows.net/jobs/log.txt?sig=$signedSecret".toHttpUrl()) as Boolean)
        assertTrue(check.invoke(transport, "https://results.actions.githubusercontent.com/job.txt?token=$signedSecret".toHttpUrl()) as Boolean)
    }

    @Test fun downloadRedirectIsNotFollowed() = runBlocking {
        val other = MockWebServer(); other.start()
        try {
            api.enqueue(redirect()); download.enqueue(MockResponse().setResponseCode(302).setHeader("Location", other.url("/steal").toString()))
            val error = failure { client().jobLogs("alice", "demo", bigId) }
            assertEquals(302, error.info.metadata?.status)
            assertEquals(1, api.requestCount); assertEquals(1, download.requestCount); assertEquals(0, other.requestCount)
            assertFalse(error.toString().contains(signedSecret))
        } finally { other.shutdown() }
    }

    @Test fun declaredAndChunkedSizesTruncateAtHardOneMiB() = runBlocking {
        val max = 1024 * 1024
        api.enqueue(MockResponse().setBody("x".repeat(max)))
        val exact = client().jobLogs("alice", "demo", 1).value
        assertEquals(max, exact.text.toByteArray().size); assertFalse(exact.truncated)
        api.enqueue(redirect()); download.enqueue(MockResponse().setBody("y".repeat(max + 100)))
        val declared = client().jobLogs("alice", "demo", 2).value
        assertEquals(max, declared.text.toByteArray().size); assertTrue(declared.truncated)
        api.enqueue(redirect()); download.enqueue(MockResponse().setChunkedBody("z".repeat(max + 100), 997))
        val chunked = client().jobLogs("alice", "demo", 3).value
        assertEquals(max, chunked.text.toByteArray().size); assertTrue(chunked.truncated)
        try { GithubLimits(maxJobLogBytes = max + 1); fail("Must keep hard cap") } catch (_: IllegalArgumentException) { }
    }

    @Test fun utf8CapOmitsOnlyAnIncompleteTrailingCodepointAndRejectsMalformedTextOrZip() = runBlocking {
        api.enqueue(MockResponse().setBody("abc🙂rest"))
        val split = client(limits = GithubLimits(maxJobLogBytes = 5)).jobLogs("alice", "demo", 1).value
        assertEquals("abc", split.text); assertTrue(split.truncated)
        for (bytes in listOf(byteArrayOf(0x61, 0xc3.toByte(), 0x28), byteArrayOf(0xf0.toByte(), 0x9f.toByte()), byteArrayOf(0x50, 0x4b, 0x03, 0x04, 0x00))) {
            api.enqueue(MockResponse().setBody(Buffer().write(bytes)))
            val error = failure { client().jobLogs("alice", "demo", 1) }
            assertEquals(GithubErrorKind.INVALID_RESPONSE, error.info.kind); assertNull(error.cause)
        }
        api.enqueue(MockResponse().setBody(Buffer().write(byteArrayOf(0xff.toByte(), 0x61, 0x62, 0x63))))
        assertEquals(GithubErrorKind.INVALID_RESPONSE, failure { client(limits = GithubLimits(maxJobLogBytes = 2)).jobLogs("alice", "demo", 1) }.info.kind)
    }

    @Test fun apiAndDownload403ErrorsAreSanitized() = runBlocking {
        api.enqueue(MockResponse().setResponseCode(403).setHeader("X-RateLimit-Remaining", "0").setBody("API rate limit $bearer $signedSecret"))
        val apiError = failure { client().jobLogs("alice", "demo", bigId) }
        assertEquals(GithubErrorKind.RATE_LIMIT, apiError.info.kind); assertEquals(403, apiError.info.metadata?.status)
        api.enqueue(redirect()); download.enqueue(MockResponse().setResponseCode(403).setHeader("X-GitHub-Request-Id", signedSecret).setBody("Forbidden signed URL $signedSecret token $bearer"))
        val downloadError = failure { client().jobLogs("alice", "demo", bigId) }
        assertEquals(GithubErrorKind.HTTP, downloadError.info.kind); assertEquals(403, downloadError.info.metadata?.status)
        assertNull(downloadError.info.metadata?.requestId)
        for (error in listOf(apiError, downloadError)) {
            assertFalse(error.toString().contains(bearer)); assertFalse(error.toString().contains(signedSecret))
            assertFalse(error.info.toString().contains(signedSecret)); assertNull(error.cause)
        }
    }
}
