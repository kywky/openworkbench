package dev.openworkbench.core.github

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.OkHttpClient

/**
 * GitHub REST API client. All I/O is cancellable; writes are never replayed.
 * The supplied HTTP client's timeouts, TLS and dispatcher are retained, but interceptors,
 * redirects and authenticators are removed to enforce token isolation and one-shot writes.
 * The configured base URL is the explicitly trusted API origin (including GitHub Enterprise).
 */
class GithubClient(
    token: () -> String,
    baseUrl: String = "https://api.github.com",
    http: OkHttpClient = OkHttpClient.Builder().retryOnConnectionFailure(false).build(),
    private val limits: GithubLimits = GithubLimits()
) {
    private val transport = GithubTransport(baseUrl, http, token, limits)
    private fun repo(owner: String, name: String) = listOf("repos", repositorySegment(owner), repositorySegment(name))
    private fun pageQuery(page: PageRequest) = mapOf("page" to page.page.toString(), "per_page" to page.perPage.toString())

    suspend fun user(): GithubResponse<GithubUser> = read(transport.url(listOf("user")))
    suspend fun ownedRepos(page: PageRequest = PageRequest()): GithubPage<GithubRepository> = list(transport.url(listOf("user", "repos"), pageQuery(page) + mapOf("affiliation" to "owner", "sort" to "updated", "direction" to "desc")), page)
    suspend fun starredRepos(page: PageRequest = PageRequest()): GithubPage<GithubRepository> = list(transport.url(listOf("user", "starred"), pageQuery(page) + mapOf("sort" to "updated", "direction" to "desc")), page)
    suspend fun searchRepos(query: String, page: PageRequest = PageRequest(), sort: String? = null, order: String? = null): GithubPage<GithubRepository> {
        require(query.isNotBlank() && query.length <= 4096) { "Invalid search query" }
        require(sort == null || sort in setOf("stars", "forks", "help-wanted-issues", "updated")) { "Invalid repository search sort" }
        require(order == null || order in setOf("asc", "desc")) { "Invalid repository search order" }
        return list(transport.url(listOf("search", "repositories"), pageQuery(page) + mapOf("q" to query, "sort" to sort, "order" to order)), page, "items")
    }
    suspend fun repository(owner: String, name: String): GithubResponse<GithubRepository> = read(transport.url(repo(owner, name)))
    suspend fun readme(owner: String, name: String, ref: String? = null): GithubResponse<GithubContent> {
        ref?.let(::branchSegments)
        return read(transport.url(repo(owner, name) + "readme", mapOf("ref" to ref)))
    }
    suspend fun contents(owner: String, name: String, path: String = "", ref: String? = null): GithubResponse<GithubContents> {
        ref?.let(::branchSegments)
        val raw = get(transport.url(repo(owner, name) + "contents" + fileSegments(path, true), mapOf("ref" to ref)))
        val element = raw.element()
        val value = try {
            if (element is JsonArray) GithubContents.Directory(githubJson.decodeFromJsonElement<List<GithubContent>>(element))
            else GithubContents.File(githubJson.decodeFromJsonElement<GithubContent>(element))
        } catch (_: Exception) { throw invalid(raw) }
        return GithubResponse(value, raw.metadata)
    }
    suspend fun branches(owner: String, name: String, page: PageRequest = PageRequest()): GithubPage<GithubBranch> = list(transport.url(repo(owner, name) + "branches", pageQuery(page)), page)
    suspend fun branch(owner: String, name: String, branch: String): GithubResponse<GithubBranch> {
        branchSegments(branch)
        return read(transport.url(repo(owner, name) + listOf("branches", branch)))
    }
    suspend fun ref(owner: String, name: String, branch: String): GithubResponse<GithubRef> = read(transport.url(repo(owner, name) + listOf("git", "ref", "heads") + branchSegments(branch)))
    suspend fun createBranch(owner: String, name: String, branch: String, fromSha: String): GithubWriteResult<GithubRef> {
        branchSegments(branch); validSha(fromSha)
        return write("POST", transport.url(repo(owner, name) + listOf("git", "refs")), buildJsonObject { put("ref", "refs/heads/$branch"); put("sha", fromSha) })
    }
    suspend fun commits(owner: String, name: String, ref: String? = null, path: String? = null, page: PageRequest = PageRequest()): GithubPage<GithubCommit> {
        ref?.let(::branchSegments); path?.let { fileSegments(it) }
        return list(transport.url(repo(owner, name) + "commits", pageQuery(page) + mapOf("sha" to ref, "path" to path)), page)
    }
    suspend fun commit(owner: String, name: String, sha: String): GithubResponse<GithubCommit> = read(transport.url(repo(owner, name) + listOf("commits", validSha(sha))))
    suspend fun compare(owner: String, name: String, base: String, head: String, page: PageRequest = PageRequest()): GithubResponse<GithubComparison> {
        validateComparisonRef(base); validateComparisonRef(head)
        return read(transport.url(repo(owner, name) + listOf("compare", "$base...$head"), pageQuery(page)))
    }
    suspend fun isStarred(owner: String, name: String): GithubResponse<Boolean> {
        val raw = transport.execute("GET", transport.url(listOf("user", "starred", repositorySegment(owner), repositorySegment(name))))
        if (raw.metadata.status != 204 && raw.metadata.status != 404) throw GithubApiException(raw.error())
        return GithubResponse(raw.metadata.status == 204, raw.metadata)
    }
    suspend fun star(owner: String, name: String): GithubWriteResult<Unit> = write("PUT", transport.url(listOf("user", "starred", repositorySegment(owner), repositorySegment(name))))
    suspend fun unstar(owner: String, name: String): GithubWriteResult<Unit> = write("DELETE", transport.url(listOf("user", "starred", repositorySegment(owner), repositorySegment(name))))

    /**
     * Read-before-create recognizes an existing fork. A 202 only means creation was queued.
     * An Unknown result MUST be resolved by verifyForkReady/awaitForkReady, never another POST.
     * destinationOwner must be the authenticated login, or match organization if supplied.
     */
    suspend fun createFork(owner: String, name: String, destinationOwner: String? = null, organization: String? = null, newName: String? = null, defaultBranchOnly: Boolean = false): GithubWriteResult<GithubRepository> {
        repo(owner, name); organization?.let(::repositorySegment); newName?.let(::repositorySegment)
        val destination = destinationOwner?.let(::repositorySegment) ?: organization ?: user().value.login
        require(organization == null || organization.equals(destination, ignoreCase = true)) { "Fork organization and destination must match" }
        if (organization == null && destinationOwner != null) {
            require(user().value.login.equals(destination, ignoreCase = true)) { "Personal forks must target the authenticated user" }
        }
        val forkName = newName ?: name
        try {
            val existing = repository(destination, forkName)
            if (existing.value.fork && existing.value.parent?.fullName.equals("$owner/$name", ignoreCase = true)) return GithubWriteResult.Completed(existing.value, existing.metadata)
            if (existing.value.fork && existing.value.parent == null) return GithubWriteResult.Accepted(existing.value, existing.metadata)
            return GithubWriteResult.Rejected(GithubErrorInfo(GithubErrorKind.CONFLICT, existing.metadata), "existing_destination")
        } catch (e: GithubApiException) { if (e.info.kind != GithubErrorKind.NOT_FOUND) throw e }
        return write("POST", transport.url(repo(owner, name) + "forks"), buildJsonObject {
            organization?.let { put("organization", it) }; newName?.let { put("name", it) }; put("default_branch_only", defaultBranchOnly)
        }, asynchronous = true)
    }

    /** GET-only verification works after Accepted, Unknown, or an already-existing fork. */
    suspend fun verifyForkReady(destinationOwner: String, forkName: String, upstreamOwner: String, upstreamName: String, branch: String? = null): GithubForkReadiness {
        repo(destinationOwner, forkName); repo(upstreamOwner, upstreamName); branch?.let(::branchSegments)
        return try {
            val repository = repository(destinationOwner, forkName).value
            if (!repository.fork) return GithubForkReadiness.Mismatch(repository)
            val parent = repository.parent ?: return GithubForkReadiness.Pending("parent_metadata_pending")
            if (!parent.fullName.equals("$upstreamOwner/$upstreamName", ignoreCase = true)) return GithubForkReadiness.Mismatch(repository)
            val branchName = branch ?: repository.defaultBranch
            val current = ref(destinationOwner, forkName, branchName).value
            GithubForkReadiness.Ready(repository, branchName, current.target.sha)
        } catch (e: GithubApiException) {
            when (e.info.kind) {
                GithubErrorKind.NOT_FOUND, GithubErrorKind.CONFLICT -> GithubForkReadiness.Pending("repository_or_branch_pending")
                else -> GithubForkReadiness.Failed(e.info)
            }
        }
    }
    suspend fun awaitForkReady(destinationOwner: String, forkName: String, upstreamOwner: String, upstreamName: String, branch: String? = null, maxAttempts: Int = 20, pollIntervalMillis: Long = 3000): GithubForkReadiness {
        require(maxAttempts in 1..120 && pollIntervalMillis in 1..60000) { "Invalid polling limits" }
        var last: GithubForkReadiness = GithubForkReadiness.Pending("not_checked")
        repeat(maxAttempts) { attempt ->
            if (attempt > 0) delay(pollIntervalMillis)
            last = verifyForkReady(destinationOwner, forkName, upstreamOwner, upstreamName, branch)
            if (last !is GithubForkReadiness.Pending) return last
        }
        return last
    }
    /** GitHub returns 409/422 when upstream sync cannot be merged; no forced merge is attempted. */
    suspend fun mergeUpstream(owner: String, name: String, branch: String): GithubWriteResult<GithubMergeUpstream> {
        branchSegments(branch)
        return write("POST", transport.url(repo(owner, name) + "merge-upstream"), buildJsonObject { put("branch", branch) })
    }
    suspend fun updateRepository(owner: String, name: String, update: GithubRepositoryUpdate): GithubWriteResult<GithubRepository> {
        update.name?.let(::repositorySegment)
        require(update.description == null || update.description.length <= 4096) { "Description too long" }
        require(update.homepage == null || update.homepage.length <= 2048) { "Homepage too long" }
        val payload = buildJsonObject {
            update.name?.let { put("name", it) }; update.description?.let { put("description", it) }
            update.homepage?.let { put("homepage", it) }; update.archived?.let { put("archived", it) }
            update.visibility?.let { put("visibility", it.name.lowercase()) }
        }
        require(payload.isNotEmpty()) { "Repository update is empty" }
        return write("PATCH", transport.url(repo(owner, name)), payload)
    }
    suspend fun topics(owner: String, name: String): GithubResponse<GithubTopics> = read(transport.url(repo(owner, name) + "topics"))
    suspend fun updateTopics(owner: String, name: String, topics: List<String>): GithubWriteResult<GithubTopics> {
        require(topics.size <= 20 && topics.distinct().size == topics.size && topics.all { it.matches(Regex("[a-z0-9][a-z0-9-]{0,49}")) }) { "Invalid repository topics" }
        return write("PUT", transport.url(repo(owner, name) + "topics"), buildJsonObject { put("names", JsonArray(topics.map(::JsonPrimitive))) })
    }
    suspend fun workflows(owner: String, name: String, page: PageRequest = PageRequest()): GithubPage<GithubWorkflow> = list(transport.url(repo(owner, name) + listOf("actions", "workflows"), pageQuery(page)), page, "workflows")
    suspend fun workflow(owner: String, name: String, workflowId: String): GithubResponse<GithubWorkflow> = read(transport.url(repo(owner, name) + listOf("actions", "workflows", pathSegment(workflowId))))
    suspend fun runs(owner: String, name: String, page: PageRequest = PageRequest(), branch: String? = null, status: String? = null, workflowId: String? = null): GithubPage<GithubWorkflowRun> {
        branch?.let(::branchSegments)
        require(status == null || status in setOf("completed", "action_required", "cancelled", "failure", "neutral", "skipped", "stale", "success", "timed_out", "in_progress", "queued", "requested", "waiting", "pending")) { "Invalid run status" }
        val route = repo(owner, name) + if (workflowId == null) listOf("actions", "runs") else listOf("actions", "workflows", pathSegment(workflowId), "runs")
        return list(transport.url(route, pageQuery(page) + mapOf("branch" to branch, "status" to status)), page, "workflow_runs")
    }
    suspend fun run(owner: String, name: String, runId: Long): GithubResponse<GithubWorkflowRun> = read(transport.url(repo(owner, name) + listOf("actions", "runs", validId(runId))))
    suspend fun jobs(owner: String, name: String, runId: Long, page: PageRequest = PageRequest()): GithubPage<GithubJob> = list(transport.url(repo(owner, name) + listOf("actions", "runs", validId(runId), "jobs"), pageQuery(page)), page, "jobs")
    /** Bounded UTF-8 job text, not the run-log ZIP endpoint. Signed URLs stay transport-private. */
    suspend fun jobLogs(owner: String, name: String, jobId: Long): GithubResponse<GithubLogText> =
        transport.jobLogs(transport.url(repo(owner, name) + listOf("actions", "jobs", validId(jobId), "logs")))
    /** Accepted refers to the command, NOT completion of workflow execution/cancellation. */
    suspend fun rerun(owner: String, name: String, runId: Long, failedJobsOnly: Boolean = false): GithubWriteResult<Unit> = write("POST", transport.url(repo(owner, name) + listOf("actions", "runs", validId(runId), if (failedJobsOnly) "rerun-failed-jobs" else "rerun")), asynchronous = true)
    suspend fun cancelRun(owner: String, name: String, runId: Long): GithubWriteResult<Unit> = write("POST", transport.url(repo(owner, name) + listOf("actions", "runs", validId(runId), "cancel")), asynchronous = true)
    suspend fun dispatchWorkflow(owner: String, name: String, workflowId: String, ref: String, inputs: Map<String, String> = emptyMap()): GithubWriteResult<Unit> {
        branchSegments(ref)
        require(inputs.size <= 25 && inputs.all { (key, value) -> key.isNotBlank() && key.length <= 256 && value.length <= 16384 }) { "Invalid workflow inputs" }
        return write("POST", transport.url(repo(owner, name) + listOf("actions", "workflows", pathSegment(workflowId), "dispatches")), buildJsonObject {
            put("ref", ref); put("inputs", JsonObject(inputs.mapValues { JsonPrimitive(it.value) }))
        }, asynchronous = true)
    }

    /**
     * Creates blobs/tree/commit, then updates refs/heads/<branch> with force=false.
     * The expected base SHA is checked before any write and again immediately before updating
     * the ref. GitHub lacks an atomic compare-and-swap ref endpoint: the final non-force update
     * rejects divergent concurrent commits, but a race to an ancestor can still fast-forward.
     * Unreferenced objects can remain after failure; never retry the batch automatically.
     */
    suspend fun batchCommit(owner: String, name: String, branch: String, baseSha: String, message: String, edits: List<GithubFileEdit>): GithubWriteResult<GithubBatchCommit> {
        repo(owner, name); branchSegments(branch); validSha(baseSha)
        require(message.isNotBlank() && message.length <= 65536) { "Invalid commit message" }
        require(edits.isNotEmpty() && edits.size <= limits.maxBatchFiles && edits.map { it.path }.distinct().size == edits.size) { "Invalid batch files" }
        var byteCount = 0L
        edits.forEach {
            fileSegments(it.path)
            val size = it.content?.toByteArray(Charsets.UTF_8)?.size ?: 0
            require(size <= limits.maxFileBytes) { "File exceeds batch safety limit" }
            byteCount += size
        }
        require(byteCount <= limits.maxBatchBytes) { "Batch exceeds safety limit" }
        val initial = ref(owner, name, branch)
        if (!initial.value.target.sha.equals(baseSha, ignoreCase = true)) return concurrency(initial.metadata, "base_guard")
        val baseCommit: GithubResponse<GithubGitCommit> = read(transport.url(repo(owner, name) + listOf("git", "commits", baseSha)))
        val baseTree: GithubResponse<GithubGitTree> = read(transport.url(repo(owner, name) + listOf("git", "trees", validSha(baseCommit.value.tree.sha)), mapOf("recursive" to "1")))
        if (baseTree.value.truncated) return GithubWriteResult.Rejected(GithubErrorInfo(GithubErrorKind.VALIDATION, baseTree.metadata), "truncated_base_tree")
        val existingPaths = baseTree.value.tree.associateBy { it.path }
        val modes = mutableMapOf<String, String>()
        for (edit in edits) {
            val existing = existingPaths[edit.path]
            val ancestors = fileSegments(edit.path).dropLast(1).runningFold("") { prefix, part -> if (prefix.isEmpty()) part else "$prefix/$part" }.drop(1)
            if ((existing != null && (existing.type != "blob" || existing.mode !in setOf("100644", "100755"))) || ancestors.any { existingPaths[it]?.type?.let { type -> type != "tree" } == true } || edits.any { other -> other !== edit && (other.path.startsWith("${edit.path}/") || edit.path.startsWith("${other.path}/")) }) {
                return GithubWriteResult.Rejected(GithubErrorInfo(GithubErrorKind.VALIDATION, baseTree.metadata), "unsupported_file_type")
            }
            // Missing deletion targets are rejected rather than manufacturing a no-op commit.
            if (edit.content == null && existing == null) return GithubWriteResult.Rejected(GithubErrorInfo(GithubErrorKind.NOT_FOUND, baseTree.metadata), "delete_missing_file")
            modes[edit.path] = existing?.mode ?: "100644"
        }
        val treeEntries = mutableListOf<JsonElement>()
        for (edit in edits) {
            val blobSha = if (edit.content == null) null else {
                val blob: GithubWriteResult<GithubSha> = write("POST", transport.url(repo(owner, name) + listOf("git", "blobs")), buildJsonObject { put("content", edit.content); put("encoding", "utf-8") })
                when (blob) {
                    is GithubWriteResult.Completed -> blob.value.sha
                    else -> return stageFailure(blob, "create_blob")
                }
            }
            treeEntries += buildJsonObject { put("path", edit.path); put("mode", modes.getValue(edit.path)); put("type", "blob"); put("sha", blobSha?.let(::JsonPrimitive) ?: JsonNull) }
        }
        val tree: GithubWriteResult<GithubSha> = write("POST", transport.url(repo(owner, name) + listOf("git", "trees")), buildJsonObject { put("base_tree", baseCommit.value.tree.sha); put("tree", JsonArray(treeEntries)) })
        val treeSha = when (tree) { is GithubWriteResult.Completed -> tree.value.sha; else -> return stageFailure(tree, "create_tree") }
        val created: GithubWriteResult<GithubGitCommit> = write("POST", transport.url(repo(owner, name) + listOf("git", "commits")), buildJsonObject { put("message", message); put("tree", treeSha); put("parents", JsonArray(listOf(JsonPrimitive(baseSha)))) })
        val commit = when (created) { is GithubWriteResult.Completed -> created.value; else -> return stageFailure(created, "create_commit") }
        val commitUrl = commit.htmlUrl ?: commit.url
        val latest = try { ref(owner, name, branch) } catch (e: GithubApiException) { return GithubWriteResult.Rejected(e.info, "pre_update_read", commit.sha, commitUrl) }
        if (!latest.value.target.sha.equals(baseSha, ignoreCase = true)) return concurrency(latest.metadata, "pre_update_guard").copy(attemptedSha = commit.sha, resourceUrl = commitUrl)
        val updated: GithubWriteResult<GithubRef> = write("PATCH", transport.url(repo(owner, name) + listOf("git", "refs", "heads") + branchSegments(branch)), buildJsonObject { put("sha", commit.sha); put("force", false) })
        return when (updated) {
            is GithubWriteResult.Completed -> {
                if (updated.value.target.sha != commit.sha) GithubWriteResult.Unknown(GithubErrorInfo(GithubErrorKind.INVALID_RESPONSE, updated.metadata), "update_ref", commit.sha, commitUrl)
                else GithubWriteResult.Completed(GithubBatchCommit(commit.sha, treeSha, branch, updated.value, commitUrl), updated.metadata)
            }
            else -> when (val failure = stageFailure(updated, "update_ref")) {
                is GithubWriteResult.Unknown -> failure.copy(attemptedSha = commit.sha, resourceUrl = commitUrl)
                is GithubWriteResult.Rejected -> failure.copy(attemptedSha = commit.sha, resourceUrl = commitUrl)
                else -> failure
            }
        }
    }
    suspend fun createPullRequest(owner: String, name: String, title: String, head: String, base: String, body: String = "", draft: Boolean = false, maintainerCanModify: Boolean = true): GithubWriteResult<GithubPullRequest> {
        require(title.isNotBlank() && title.length <= 256 && body.length <= 65536) { "Invalid pull request text" }
        validateComparisonRef(head); branchSegments(base)
        return write("POST", transport.url(repo(owner, name) + "pulls"), buildJsonObject { put("title", title); put("head", head); put("base", base); put("body", body); put("draft", draft); put("maintainer_can_modify", maintainerCanModify) })
    }

    private suspend fun get(url: HttpUrl): GithubRawResponse {
        val raw = transport.execute("GET", url)
        if (raw.metadata.status !in 200..299) throw GithubApiException(raw.error())
        if (raw.metadata.status == 202) throw GithubApiException(GithubErrorInfo(GithubErrorKind.INVALID_RESPONSE, raw.metadata))
        return raw
    }
    private suspend inline fun <reified T> read(url: HttpUrl): GithubResponse<T> {
        val raw = get(url)
        val value: T = try { githubJson.decodeFromString(raw.body) } catch (_: Exception) { throw invalid(raw) }
        return GithubResponse(value, raw.metadata)
    }
    private suspend inline fun <reified T> list(url: HttpUrl, page: PageRequest, key: String? = null): GithubPage<T> {
        val raw = get(url)
        val root = raw.element()
        val items: List<T> = try { githubJson.decodeFromJsonElement(if (key == null) root else root.jsonObject.getValue(key)) } catch (_: Exception) { throw invalid(raw) }
        val pagination = raw.pagination(url, page.page)
        val objectRoot = root as? JsonObject
        val total = objectRoot?.get("total_count")?.jsonPrimitive?.content?.toIntOrNull()
        val incomplete = objectRoot?.get("incomplete_results")?.jsonPrimitive?.content == "true"
        return GithubPage(items, raw.metadata, page.page, pagination.first, pagination.second, total, incomplete)
    }
    private suspend inline fun <reified T> write(method: String, url: HttpUrl, payload: JsonElement? = null, asynchronous: Boolean = false): GithubWriteResult<T> {
        val raw = try { transport.execute(method, url, payload) } catch (e: CancellationException) { throw e } catch (e: GithubApiException) { return GithubWriteResult.Unknown(e.info) }
        if (raw.metadata.status !in 200..299) {
            return if (raw.metadata.status >= 500 || raw.metadata.status == 408) GithubWriteResult.Unknown(raw.error()) else GithubWriteResult.Rejected(raw.error())
        }
        val pending = asynchronous || raw.metadata.status == 202 || raw.metadata.status !in setOf(200, 201, 204)
        val value: T? = try {
            if (T::class == Unit::class) { @Suppress("UNCHECKED_CAST") (Unit as T) }
            else if (raw.body.isBlank() && pending) null
            else githubJson.decodeFromString<T>(raw.body)
        } catch (_: Exception) {
            if (pending) return GithubWriteResult.Accepted(null, raw.metadata)
            return GithubWriteResult.Unknown(GithubErrorInfo(GithubErrorKind.INVALID_RESPONSE, raw.metadata))
        }
        return if (pending) GithubWriteResult.Accepted(value, raw.metadata) else {
            if (value == null) GithubWriteResult.Unknown(GithubErrorInfo(GithubErrorKind.INVALID_RESPONSE, raw.metadata)) else GithubWriteResult.Completed(value, raw.metadata)
        }
    }
    private fun invalid(raw: GithubRawResponse) = GithubApiException(GithubErrorInfo(GithubErrorKind.INVALID_RESPONSE, raw.metadata))
    private fun concurrency(metadata: GithubMetadata, stage: String) = GithubWriteResult.Rejected(GithubErrorInfo(GithubErrorKind.CONCURRENT_UPDATE, metadata), stage)
    private fun stageFailure(result: GithubWriteResult<*>, stage: String): GithubWriteResult<Nothing> = when (result) {
        is GithubWriteResult.Unknown -> result.copy(stage = stage)
        is GithubWriteResult.Rejected -> result.copy(stage = stage)
        is GithubWriteResult.Accepted -> GithubWriteResult.Unknown(GithubErrorInfo(GithubErrorKind.INVALID_RESPONSE, result.metadata), stage)
        is GithubWriteResult.Completed -> error("Internal stage handling error")
    }
    private fun validateComparisonRef(value: String) {
        val parts = value.split(':')
        require(parts.size in 1..2) { "Invalid comparison ref" }
        if (parts.size == 2) repositorySegment(parts[0])
        branchSegments(parts.last())
    }
}
