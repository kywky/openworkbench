package dev.openworkbench.core.github

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** HTTP metadata is retained even when GitHub accepts asynchronous work. */
data class GithubMetadata(val status: Int, val requestId: String? = null, val rateLimit: GithubRateLimit? = null)
data class GithubRateLimit(val limit: Long?, val remaining: Long?, val used: Long?, val resetEpochSeconds: Long?, val resource: String?, val retryAfterSeconds: Long?)
data class GithubResponse<T>(val value: T, val metadata: GithubMetadata)
/** Raw job text only; signed download URLs are intentionally never retained. */
data class GithubLogText(val text: String, val truncated: Boolean) {
    override fun toString(): String = "GithubLogText(truncated=$truncated, text=redacted)"
}
data class GithubPage<T>(val items: List<T>, val metadata: GithubMetadata, val page: Int, val nextPage: Int?, val previousPage: Int?, val totalCount: Int? = null, val incompleteResults: Boolean = false)
data class PageRequest(val page: Int = 1, val perPage: Int = 30) {
    init { require(page > 0 && perPage in 1..100) { "Invalid pagination" } }
}
enum class GithubErrorKind { HTTP, RATE_LIMIT, CONFLICT, VALIDATION, NOT_FOUND, AUTHENTICATION, TRANSPORT, RESPONSE_TOO_LARGE, INVALID_RESPONSE, CONCURRENT_UPDATE }
/** Deliberately excludes raw response bodies, request URLs, tokens and throwable causes. */
data class GithubErrorInfo(val kind: GithubErrorKind, val metadata: GithubMetadata? = null)
class GithubApiException(val info: GithubErrorInfo) : Exception("GitHub request failed: ${info.kind}${info.metadata?.let { " (HTTP ${it.status})" }.orEmpty()}")
sealed interface GithubWriteResult<out T> {
    data class Completed<T>(val value: T, val metadata: GithubMetadata) : GithubWriteResult<T>
    data class Accepted<T>(val value: T?, val metadata: GithubMetadata) : GithubWriteResult<T>
    /** The server may have applied this write. Verify through reads; do not replay automatically. */
    data class Unknown(val error: GithubErrorInfo, val stage: String? = null, val attemptedSha: String? = null, val resourceUrl: String? = null) : GithubWriteResult<Nothing>
    data class Rejected(val error: GithubErrorInfo, val stage: String? = null, val attemptedSha: String? = null, val resourceUrl: String? = null) : GithubWriteResult<Nothing>
}

@Serializable data class GithubUser(val login: String, val id: Long = 0, @SerialName("avatar_url") val avatarUrl: String? = null, @SerialName("html_url") val htmlUrl: String? = null, val name: String? = null, val bio: String? = null)
@Serializable data class GithubLicense(val key: String = "", val name: String = "", @SerialName("spdx_id") val spdxId: String? = null, val url: String? = null)
@Serializable data class GithubRepository(
    val id: Long = 0, val name: String, @SerialName("full_name") val fullName: String,
    val owner: GithubUser, @SerialName("private") val isPrivate: Boolean = false,
    val fork: Boolean = false, val parent: GithubRepository? = null, val source: GithubRepository? = null,
    @SerialName("default_branch") val defaultBranch: String = "main", val description: String? = null,
    val homepage: String? = null, @SerialName("html_url") val htmlUrl: String? = null,
    @SerialName("clone_url") val cloneUrl: String? = null, @SerialName("ssh_url") val sshUrl: String? = null,
    val archived: Boolean = false, val visibility: String? = null, val license: GithubLicense? = null,
    val topics: List<String> = emptyList(), @SerialName("stargazers_count") val stargazersCount: Int = 0,
    @SerialName("forks_count") val forksCount: Int = 0, @SerialName("updated_at") val updatedAt: String? = null,
    @SerialName("pushed_at") val pushedAt: String? = null, val permissions: GithubRepositoryPermissions? = null,
    val language: String? = null
)
@Serializable data class GithubRepositoryPermissions(val admin: Boolean = false, val push: Boolean = false, val pull: Boolean = false, val maintain: Boolean = false, val triage: Boolean = false)
@Serializable data class GithubContent(val name: String, val path: String, val sha: String, val size: Long = 0, val type: String = "file", val encoding: String? = null, val content: String? = null, @SerialName("html_url") val htmlUrl: String? = null, @SerialName("download_url") val downloadUrl: String? = null)
sealed interface GithubContents { data class File(val entry: GithubContent) : GithubContents; data class Directory(val entries: List<GithubContent>) : GithubContents }
@Serializable data class GithubBranch(val name: String, val commit: GithubSha, val protected: Boolean = false)
@Serializable data class GithubSha(val sha: String, val url: String? = null)
@Serializable data class GithubRef(val ref: String, val url: String? = null, @SerialName("object") val target: GithubGitObject)
@Serializable data class GithubGitObject(val sha: String, val type: String = "commit", val url: String? = null)
@Serializable data class GithubCommitIdentity(val name: String? = null, val email: String? = null, val date: String? = null)
@Serializable data class GithubCommitDetails(val message: String = "", val tree: GithubSha? = null, val author: GithubCommitIdentity? = null, val committer: GithubCommitIdentity? = null)
@Serializable data class GithubCommit(val sha: String, @SerialName("html_url") val htmlUrl: String? = null, val commit: GithubCommitDetails = GithubCommitDetails(), val parents: List<GithubSha> = emptyList(), val files: List<GithubChangedFile> = emptyList())
@Serializable data class GithubGitCommit(val sha: String, val tree: GithubSha, val message: String = "", val parents: List<GithubSha> = emptyList(), @SerialName("html_url") val htmlUrl: String? = null, val url: String? = null)
@Serializable data class GithubGitTree(val sha: String, val tree: List<GithubGitTreeEntry>, val truncated: Boolean)
@Serializable data class GithubGitTreeEntry(val path: String, val mode: String, val type: String, val sha: String, val size: Long? = null)
@Serializable data class GithubChangedFile(val filename: String, val status: String, val additions: Int = 0, val deletions: Int = 0, val changes: Int = 0, val patch: String? = null)
@Serializable data class GithubComparison(val status: String, @SerialName("ahead_by") val aheadBy: Int = 0, @SerialName("behind_by") val behindBy: Int = 0, @SerialName("total_commits") val totalCommits: Int = 0, @SerialName("html_url") val htmlUrl: String? = null, val commits: List<GithubCommit> = emptyList(), val files: List<GithubChangedFile> = emptyList())
@Serializable data class GithubMergeUpstream(val message: String? = null, @SerialName("merge_type") val mergeType: String? = null, @SerialName("base_branch") val baseBranch: String? = null)
@Serializable data class GithubTopics(val names: List<String> = emptyList())

/** Null means leave unchanged; use an empty string to clear description/homepage. */
data class GithubRepositoryUpdate(val name: String? = null, val description: String? = null, val homepage: String? = null, val archived: Boolean? = null, val visibility: GithubVisibility? = null)
enum class GithubVisibility { PUBLIC, PRIVATE }
@Serializable data class GithubWorkflow(val id: Long, val name: String = "", val path: String = "", val state: String = "", @SerialName("html_url") val htmlUrl: String? = null)
@Serializable data class GithubWorkflowRun(val id: Long, val name: String? = null, @SerialName("head_branch") val headBranch: String? = null, @SerialName("head_sha") val headSha: String = "", val status: String = "", val conclusion: String? = null, val event: String = "", @SerialName("html_url") val htmlUrl: String? = null, @SerialName("workflow_id") val workflowId: Long = 0, @SerialName("run_number") val runNumber: Long = 0, @SerialName("created_at") val createdAt: String? = null, @SerialName("updated_at") val updatedAt: String? = null, @SerialName("run_attempt") val runAttempt: Long? = null)
@Serializable data class GithubJobStep(val name: String = "", val status: String = "", val conclusion: String? = null, val number: Int = 0)
@Serializable data class GithubJob(val id: Long, val name: String = "", val status: String = "", val conclusion: String? = null, @SerialName("html_url") val htmlUrl: String? = null, @SerialName("started_at") val startedAt: String? = null, @SerialName("completed_at") val completedAt: String? = null, val steps: List<GithubJobStep> = emptyList())
@Serializable data class GithubPullRequest(val id: Long = 0, val number: Int, val state: String, val title: String, @SerialName("html_url") val htmlUrl: String, val draft: Boolean = false, val head: GithubPullRequestRef? = null, val base: GithubPullRequestRef? = null)
@Serializable data class GithubPullRequestRef(val label: String = "", val ref: String, val sha: String)

sealed interface GithubForkReadiness {
    data class Ready(val repository: GithubRepository, val branch: String, val sha: String) : GithubForkReadiness
    data class Pending(val reason: String) : GithubForkReadiness
    data class Mismatch(val repository: GithubRepository) : GithubForkReadiness
    data class Failed(val error: GithubErrorInfo) : GithubForkReadiness
}
/** UTF-8 edits; null deletes. Existing regular-file modes are preserved; symlink/submodule edits are rejected. */
data class GithubFileEdit(val path: String, val content: String?)
data class GithubBatchCommit(val sha: String, val treeSha: String, val branch: String, val ref: GithubRef, val commitUrl: String?)

@Serializable data class GithubDeviceCode(@SerialName("device_code") val deviceCode: String, @SerialName("user_code") val userCode: String, @SerialName("verification_uri") val verificationUri: String, @SerialName("expires_in") val expiresInSeconds: Long, val interval: Long = 5, @kotlinx.serialization.Transient internal val receivedAtNanos: Long = System.nanoTime()) {
    // Prevent accidental credential disclosure in logs/debugger UI.
    override fun toString(): String = "GithubDeviceCode(expiresInSeconds=$expiresInSeconds)"
}
data class GithubDeviceToken(val accessToken: String, val tokenType: String, val scopes: Set<String>) {
    override fun toString(): String = "GithubDeviceToken([redacted])"
}
sealed interface GithubDevicePollResult {
    data class Authorized(val token: GithubDeviceToken) : GithubDevicePollResult
    data object Expired : GithubDevicePollResult
    data object Denied : GithubDevicePollResult
    data class Failed(val error: GithubErrorInfo) : GithubDevicePollResult
}
sealed interface GithubDevicePollEvent { data class Pending(val intervalSeconds: Long) : GithubDevicePollEvent; data class SlowDown(val intervalSeconds: Long) : GithubDevicePollEvent }

data class GithubLimits(val maxResponseBytes: Long = 8L * 1024 * 1024, val maxBatchFiles: Int = 100, val maxFileBytes: Int = 1024 * 1024, val maxBatchBytes: Int = 4 * 1024 * 1024, val maxJobLogBytes: Int = 1024 * 1024) {
    init { require(maxResponseBytes in 1024..(16L * 1024 * 1024) && maxBatchFiles in 1..1000 && maxFileBytes in 1..(4 * 1024 * 1024) && maxBatchBytes in 1..(8 * 1024 * 1024) && maxJobLogBytes in 1..(1024 * 1024)) { "Invalid safety limits" } }
}
// Short aliases for callers which prefer GitHub's conventional capitalization.
typealias GitHubRepository = GithubRepository
typealias GitHubUser = GithubUser
