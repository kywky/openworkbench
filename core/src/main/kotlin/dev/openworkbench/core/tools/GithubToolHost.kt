package dev.openworkbench.core.tools

import dev.openworkbench.core.safety.PayloadHash
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** One host/executor per run. These values must never follow mutable UI selection/model changes. */
@Serializable data class GithubToolRunContext(val runId: String, val modelScope: String, val sharesWithModel: Boolean, val startedAtMillis: Long)
@Serializable data class GithubToolAccount(val id: Long, val login: String)
/** Frozen host selection identity; live GitHub metadata is checked against this ID. */
@Serializable data class GithubToolRepository(val id: Long, val fullName: String, val isPrivate: Boolean, val defaultBranch: String)
@Serializable data class GithubPrivateGrant(val repoId: Long, val accountId: Long, val modelScope: String, val createdAt: Long)
@Serializable data class GithubDraftChange(val path: String, val before: String? = null, val after: String? = null, val beforeSha: String? = null)
/** Field names intentionally match Android AppData.DraftBundle. No credentials or implicit publish authority. */
@Serializable data class GithubPreparedDraft(
    val id: String, val repoId: Long, val repository: String, val branch: String, val baseBranch: String,
    val baseSha: String, val createBranch: Boolean, val title: String, val changes: List<GithubDraftChange>,
    val createdAt: Long, val state: String = "prepared", val commitSha: String? = null,
    val pullRequestUrl: String? = null, val lastError: String? = null
) {
    /** Hash includes exact UTF-8 before+after content, identity, branch, revision and lifecycle state. */
    fun revision(): String = PayloadHash.sha256(toolJson.encodeToString(this))
    override fun toString(): String = "GithubPreparedDraft(id=$id, state=$state, contents=redacted)"
}
/** Snapshot is for LOCAL reconciliation only, never returned wholesale to a model. */
@Serializable data class GithubToolOperation(
    val operationId: String, val name: String, val resource: String, val accountId: Long,
    val runId: String, val modelScope: String, val status: String, val inFlight: Boolean,
    val verificationSnapshot: JsonObject, val createdAt: Long, val sha: String? = null,
    val url: String? = null, val httpStatus: Int? = null, val lastError: String? = null
) {
    override fun toString(): String = "GithubToolOperation(id=$operationId, status=$status, snapshot=redacted)"
}

/**
 * Implement using platform-secure local state. None of these methods may return tokens/secrets.
 * All persistence must finish durably before returning; a false atomic write means no action.
 * emitTool is a native UI callback. Its returned JSON is checked against model-sharing policy;
 * it must not add private names/content, secrets or credentials to the supplied redacted output.
 */
interface GithubToolHost {
    val context: GithubToolRunContext
    /** True only while the account, model endpoint/model name, run and frozen context remain current. */
    fun isRunCurrent(): Boolean
    suspend fun currentAccount(): GithubToolAccount?
    /** Resolve "selected" or an exact owner/name using this run's frozen context, never UI current selection. */
    suspend fun resolveRepository(selector: String): GithubToolRepository?
    suspend fun hasPrivateGrant(repoId: Long, accountId: Long, modelScope: String): Boolean
    suspend fun persistPrivateGrant(grant: GithubPrivateGrant): Boolean
    suspend fun loadDraft(id: String): GithubPreparedDraft?
    /** expectedRevision=null creates only if absent; otherwise atomically compare exact revision before replacing. */
    suspend fun saveDraft(draft: GithubPreparedDraft, expectedRevision: String?): Boolean
    /** Atomic createOnly rejects duplicate IDs and any other unresolved operation on this resource.
     * Updates must match the existing identity, including the exact local verification snapshot. */
    suspend fun recordOperation(operation: GithubToolOperation, createOnly: Boolean = false): Boolean
    /** Return pending/accepted/in-flight/unknown operation for this exact resource, or null after local reconciliation. */
    suspend fun unresolvedOperation(resource: String): GithubToolOperation?
    suspend fun emitTool(toolCallId: String, toolName: String, output: JsonObject): JsonObject
    /** Actual host capabilities only; absent runtime MUST NOT report tests/builds/execution as available or run. */
    suspend fun runtimeCapabilities(): JsonObject
}

internal val toolJson = Json { encodeDefaults = true; explicitNulls = true; ignoreUnknownKeys = false }
