package dev.openworkbench.core.github

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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

class GithubDeviceAuthTest {
    private lateinit var server: MockWebServer
    @Before fun setup() { server = MockWebServer(); server.start() }
    @After fun teardown() { server.shutdown() }
    private fun auth() = GithubDeviceAuth("configured_test_client", baseUrl = server.url("/").toString())
    private fun code(expires: Long = 60) = GithubDeviceCode("private-device-code", "ABCD-EFGH", server.url("/login/device").toString(), expires, 1)
    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)
    @Test fun deviceCodeUsesConfiguredClientIdAndNeverBearerOrSecret() = runBlocking {
        server.enqueue(json("""{"device_code":"private-device-code","user_code":"ABCD-EFGH","verification_uri":"${server.url("/login/device")}","expires_in":900,"interval":5}"""))
        val result = auth().requestCode(setOf("repo", "workflow"))
        assertEquals("ABCD-EFGH", result.value.userCode)
        assertFalse(result.value.toString().contains("private-device-code"))
        val request = server.takeRequest()
        assertEquals("/login/device/code", request.path)
        assertNull(request.getHeader("Authorization"))
        assertNull(request.getHeader("X-GitHub-Api-Version"))
        assertEquals("application/json", request.getHeader("Accept"))
        val body = githubJson.parseToJsonElement(request.body.readUtf8()).jsonObject
        assertEquals("configured_test_client", body.getValue("client_id").jsonPrimitive.content)
        assertEquals("repo workflow", body.getValue("scope").jsonPrimitive.content)
        assertNull(body["client_secret"])
    }
    @Test fun pollingHonorsPendingThenAuthorizesAndRedactsTokenString() = runBlocking {
        server.enqueue(json("""{"error":"authorization_pending"}"""))
        server.enqueue(json("""{"access_token":"secret-access-token","token_type":"bearer","scope":"repo,workflow"}"""))
        val events = mutableListOf<GithubDevicePollEvent>()
        val started = System.nanoTime()
        val result = auth().poll(code()) { events += it }
        assertTrue(System.nanoTime() - started >= 1_800_000_000L)
        assertIs<GithubDevicePollResult.Authorized>(result)
        assertEquals("secret-access-token", result.token.accessToken)
        assertEquals(setOf("repo", "workflow"), result.token.scopes)
        assertFalse(result.toString().contains("secret-access-token"))
        assertEquals(listOf<GithubDevicePollEvent>(GithubDevicePollEvent.Pending(1)), events)
        val first = server.takeRequest(); val second = server.takeRequest()
        assertEquals("/login/oauth/access_token", first.path)
        assertEquals("/login/oauth/access_token", second.path)
        assertNull(first.getHeader("Authorization"))
        val body = githubJson.parseToJsonElement(first.body.readUtf8()).jsonObject
        assertEquals("urn:ietf:params:oauth:grant-type:device_code", body.getValue("grant_type").jsonPrimitive.content)
        assertEquals("private-device-code", body.getValue("device_code").jsonPrimitive.content)
        assertNull(body["client_secret"])
    }
    @Test fun slowDownAddsFiveSecondsAndCancellationStopsPolling() = runBlocking {
        server.enqueue(json("""{"error":"slow_down"}"""))
        var observed: GithubDevicePollEvent? = null
        try {
            auth().poll(code()) { observed = it; throw CancellationException("test cancelled") }
            fail("Expected cancellation")
        } catch (_: CancellationException) { }
        assertEquals(GithubDevicePollEvent.SlowDown(6), observed)
        assertEquals(1, server.requestCount)
    }
    @Test fun expiryBeforeFirstIntervalDoesNotPoll() = runBlocking {
        assertIs<GithubDevicePollResult.Expired>(auth().poll(code(expires = 1)))
        assertEquals(0, server.requestCount)
    }
    @Test fun accessDeniedStopsAndDoesNotExposeErrorDescription() = runBlocking {
        server.enqueue(json("""{"error":"access_denied","error_description":"private-device-code"}"""))
        val result = auth().poll(code())
        assertIs<GithubDevicePollResult.Denied>(result)
        assertEquals(1, server.requestCount)
    }
    @Test fun inFlightPollCancellationCancelsCall() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val task = async { auth().poll(code()) }
        withContext(Dispatchers.IO) { assertNotNull(server.takeRequest(5, TimeUnit.SECONDS)) }
        task.cancelAndJoin()
        assertTrue(task.isCancelled)
        assertEquals(1, server.requestCount)
    }
    @Test fun invalidClientIdAndUntrustedVerificationUrlAreRejected() = runBlocking {
        try { GithubDeviceAuth(""); fail("Expected missing client ID") } catch (_: IllegalArgumentException) { }
        server.enqueue(json("""{"device_code":"private-device-code","user_code":"ABCD","verification_uri":"https://evil.invalid/login/device","expires_in":900,"interval":5}"""))
        try { auth().requestCode(); fail("Expected invalid origin") } catch (e: GithubApiException) {
            assertEquals(GithubErrorKind.INVALID_RESPONSE, e.info.kind)
            assertFalse(e.toString().contains("private-device-code"))
            assertFalse(e.toString().contains("evil.invalid"))
        }
    }
}
