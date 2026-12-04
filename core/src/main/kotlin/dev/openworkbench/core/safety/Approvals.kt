package dev.openworkbench.core.safety

import java.security.MessageDigest
import java.util.Collections
import java.util.UUID

/**
 * Host-created scope, never trusted merely because the model supplied it.
 * Resource is an exact repository/account/workspace identifier; operation is the exact
 * host capability. All paths are included (an empty list is not a wildcard).
 */
class ApprovalScope(
    val action: ActionClass,
    val resource: String,
    val operation: String,
    val branch: BranchName? = null,
    paths: List<RepositoryPath> = emptyList(),
) {
    val paths: List<RepositoryPath> = Collections.unmodifiableList(paths.distinct().sortedBy { it.value })

    init {
        require(resource.isNotBlank() && resource.length <= 2048 && resource.none(Character::isISOControl)) {
            "Invalid approval resource"
        }
        require(operation.isNotBlank() && operation.length <= 256 && operation.none(Character::isISOControl)) {
            "Invalid approval operation"
        }
    }

    internal val fingerprint: String
        get() = PayloadHash.sha256(buildString {
            // Length prefixes prevent delimiter collisions between scope fields.
            fun field(value: String) { append(value.toByteArray(Charsets.UTF_8).size).append(':').append(value) }
            field(action.name)
            field(resource)
            field(operation)
            field(if (branch == null) "absent" else "present:${branch.value}")
            append(paths.size).append(':')
            paths.forEach { field(it.value) }
        })

    override fun equals(other: Any?): Boolean = other is ApprovalScope && fingerprint == other.fingerprint
    override fun hashCode(): Int = fingerprint.hashCode()
    override fun toString(): String = "ApprovalScope(action=$action, details=redacted)"
}

object PayloadHash {
    /** Hashes the exact UTF-8 bytes. Do not normalize or mutate the payload after approval. */
    fun sha256(payload: String): String = MessageDigest.getInstance("SHA-256")
        .digest(payload.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 0xff) }
}

/** Immutable request: the content itself stays with the host, not in an approval ledger. */
class ApprovalRequest private constructor(
    val id: String,
    val scope: ApprovalScope,
    val payloadHash: String,
    val createdAtMillis: Long,
    val expiresAtMillis: Long,
) {
    override fun toString(): String = "ApprovalRequest(id=$id, action=${scope.action}, payload=redacted)"

    companion object {
        internal fun create(scope: ApprovalScope, payloadHash: String, now: Long, expires: Long) =
            ApprovalRequest(UUID.randomUUID().toString(), scope, payloadHash, now, expires)
    }
}

/** Opaque, in-memory, single-attempt capability. Never persist or log it. */
class ApprovalToken internal constructor(internal val id: String) {
    override fun toString(): String = "ApprovalToken(redacted)"
}

enum class ApprovalRejection {
    UNKNOWN_REQUEST, UNKNOWN_TOKEN, ALREADY_USED, EXPIRED, REQUEST_MISMATCH, SCOPE_MISMATCH, PAYLOAD_MISMATCH,
}

sealed interface ApprovalResult {
    data object Granted : ApprovalResult
    data class Rejected(val reason: ApprovalRejection) : ApprovalResult
}

/**
 * In-memory host authority. Only call grant after the human has approved the displayed
 * exact scope AND payload. Model text cannot call grant. Tokens expire, are tied to this
 * authority instance and consume atomically on their first attempt (including mismatch).
 * Recreating the authority invalidates outstanding requests; a restart never resumes writes.
 */
class ApprovalAuthority(
    private val clockMillis: () -> Long = System::currentTimeMillis,
    private val ttlMillis: Long = 10 * 60 * 1000L,
    private val maxEntries: Int = 4096,
) {
    private data class Entry(val request: ApprovalRequest, var tokenId: String? = null, var used: Boolean = false)
    private val requests = LinkedHashMap<String, Entry>()
    private val tokens = HashMap<String, Entry>()

    init {
        require(ttlMillis in 1..(24 * 60 * 60 * 1000L)) { "Invalid approval lifetime" }
        require(maxEntries > 0) { "Invalid approval ledger bound" }
    }

    @Synchronized
    fun request(scope: ApprovalScope, exactPayload: String): ApprovalRequest {
        pruneExpired()
        check(requests.size < maxEntries) { "Approval ledger is full" }
        val now = clockMillis()
        val request = ApprovalRequest.create(scope, PayloadHash.sha256(exactPayload), now, Math.addExact(now, ttlMillis))
        requests[request.id] = Entry(request)
        return request
    }

    @Synchronized
    fun grant(request: ApprovalRequest): ApprovalToken {
        val entry = requests[request.id]
        check(entry != null && entry.request === request) { "Unknown approval request" }
        check(clockMillis() < request.expiresAtMillis) { "Approval request expired" }
        check(!entry.used && entry.tokenId == null) { "Approval request already granted or consumed" }
        val token = ApprovalToken(UUID.randomUUID().toString())
        entry.tokenId = token.id
        tokens[token.id] = entry
        return token
    }

    @Synchronized
    fun consume(
        token: ApprovalToken,
        request: ApprovalRequest,
        actualScope: ApprovalScope,
        exactPayload: String,
    ): ApprovalResult {
        val entry = tokens[token.id] ?: return ApprovalResult.Rejected(ApprovalRejection.UNKNOWN_TOKEN)
        if (entry.used) return ApprovalResult.Rejected(ApprovalRejection.ALREADY_USED)
        entry.used = true
        val rejection = when {
            clockMillis() >= entry.request.expiresAtMillis -> ApprovalRejection.EXPIRED
            entry.request !== request -> ApprovalRejection.REQUEST_MISMATCH
            entry.request.scope != actualScope -> ApprovalRejection.SCOPE_MISMATCH
            entry.request.payloadHash != PayloadHash.sha256(exactPayload) -> ApprovalRejection.PAYLOAD_MISMATCH
            else -> null
        }
        return if (rejection == null) ApprovalResult.Granted else ApprovalResult.Rejected(rejection)
    }

    @Synchronized
    fun revoke(request: ApprovalRequest) {
        requests[request.id]?.takeIf { it.request === request }?.used = true
    }

    private fun pruneExpired() {
        val now = clockMillis()
        val iterator = requests.values.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (now >= entry.request.expiresAtMillis) {
                entry.tokenId?.let(tokens::remove)
                iterator.remove()
            }
        }
    }
}
