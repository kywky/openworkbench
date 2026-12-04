package dev.openworkbench.core.github

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient

/**
 * OAuth device flow, separate from the API-token client. A GitHub OAuth App client ID must be
 * configured by the developer/user with device flow enabled. No client secret is used.
 * Cancelling the coroutine cancels an in-flight Call or poll delay; cancellation is propagated.
 * Tokens are returned to the caller for platform-secure storage, never persisted here.
 */
class GithubDeviceAuth(
    private val clientId: String,
    http: OkHttpClient = OkHttpClient.Builder().retryOnConnectionFailure(false).build(),
    baseUrl: String = "https://github.com",
    limits: GithubLimits = GithubLimits(maxResponseBytes = 64 * 1024)
) {
    init { require(clientId.isNotBlank() && clientId.length <= 256 && clientId.all { it.isLetterOrDigit() || it == '_' || it == '-' }) { "Configure a valid OAuth App client ID" } }
    private val transport = GithubTransport(baseUrl, http, null, limits, apiHeaders = false)

    suspend fun requestCode(scopes: Set<String> = setOf("repo", "workflow")): GithubResponse<GithubDeviceCode> {
        require(scopes.size <= 32 && scopes.all { it.matches(Regex("[a-zA-Z0-9_:.-]{1,64}")) }) { "Invalid OAuth scopes" }
        val requestedAt = System.nanoTime()
        val raw = transport.execute("POST", transport.url(listOf("login", "device", "code")), buildJsonObject { put("client_id", clientId); put("scope", scopes.sorted().joinToString(" ")) })
        if (raw.metadata.status !in 200..299) throw GithubApiException(raw.error())
        val code = try { githubJson.decodeFromJsonElement<GithubDeviceCode>(raw.element()) } catch (_: Exception) { throw GithubApiException(GithubErrorInfo(GithubErrorKind.INVALID_RESPONSE, raw.metadata)) }
        validate(code, raw.metadata)
        return GithubResponse(code.copy(receivedAtNanos = requestedAt), raw.metadata)
    }

    /** The initial request waits the provided interval; slow_down adds five seconds permanently. */
    suspend fun poll(code: GithubDeviceCode, onEvent: suspend (GithubDevicePollEvent) -> Unit = {}): GithubDevicePollResult {
        validate(code, null)
        var interval = code.interval
        val lifetimeNanos = code.expiresInSeconds * 1_000_000_000L
        while (true) {
            val remainingNanos = lifetimeNanos - (System.nanoTime() - code.receivedAtNanos)
            if (remainingNanos <= 0) return GithubDevicePollResult.Expired
            val sleepMillis = minOf(interval * 1000, (remainingNanos + 999_999) / 1_000_000)
            delay(sleepMillis)
            if (System.nanoTime() - code.receivedAtNanos >= lifetimeNanos) return GithubDevicePollResult.Expired
            val raw = try {
                transport.execute("POST", transport.url(listOf("login", "oauth", "access_token")), buildJsonObject {
                    put("client_id", clientId); put("device_code", code.deviceCode); put("grant_type", "urn:ietf:params:oauth:grant-type:device_code")
                })
            } catch (e: CancellationException) { throw e } catch (e: GithubApiException) { return GithubDevicePollResult.Failed(e.info) }
            val body = try { raw.element() as? JsonObject } catch (e: GithubApiException) { return GithubDevicePollResult.Failed(e.info) }
                ?: return GithubDevicePollResult.Failed(GithubErrorInfo(GithubErrorKind.INVALID_RESPONSE, raw.metadata))
            val oauthError = (body["error"] as? kotlinx.serialization.json.JsonPrimitive)?.content
            when (oauthError) {
                "authorization_pending" -> onEvent(GithubDevicePollEvent.Pending(interval))
                "slow_down" -> { interval = minOf(interval + 5, 86400); onEvent(GithubDevicePollEvent.SlowDown(interval)) }
                "expired_token" -> return GithubDevicePollResult.Expired
                "access_denied" -> return GithubDevicePollResult.Denied
                null -> {
                    if (raw.metadata.status !in 200..299) return GithubDevicePollResult.Failed(raw.error())
                    val token = (body["access_token"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                    val tokenType = (body["token_type"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                    if (token.isNullOrBlank() || token.length > 16384 || token.any { it.code < 33 || it.code > 126 } || !tokenType.equals("bearer", ignoreCase = true)) return GithubDevicePollResult.Failed(GithubErrorInfo(GithubErrorKind.INVALID_RESPONSE, raw.metadata))
                    val scopeText = (body["scope"] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()
                    val scopes = scopeText.split(',', ' ').filter { it.isNotBlank() }.toSet()
                    if (scopes.any { !it.matches(Regex("[a-zA-Z0-9_:.-]{1,64}")) }) return GithubDevicePollResult.Failed(GithubErrorInfo(GithubErrorKind.INVALID_RESPONSE, raw.metadata))
                    return GithubDevicePollResult.Authorized(GithubDeviceToken(token, "bearer", scopes))
                }
                else -> return GithubDevicePollResult.Failed(GithubErrorInfo(GithubErrorKind.AUTHENTICATION, raw.metadata))
            }
        }
    }

    private fun validate(code: GithubDeviceCode, metadata: GithubMetadata?) {
        val verification = code.verificationUri.let { try { trustedBase(it) } catch (_: IllegalArgumentException) { null } }
        if (code.deviceCode.isBlank() || code.deviceCode.length > 4096 || code.userCode.isBlank() || code.userCode.length > 128 || code.expiresInSeconds !in 1..86400 || code.interval !in 1..600 || verification == null || !sameOrigin(verification, transport.base)) {
            throw GithubApiException(GithubErrorInfo(GithubErrorKind.INVALID_RESPONSE, metadata))
        }
    }
}
