package dev.openworkbench.core.tools

import dev.openworkbench.core.agent.*
import dev.openworkbench.core.github.*
import dev.openworkbench.core.safety.*
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

@Serializable internal data class GithubToolPlan(
    val run: GithubToolRunContext, val account: GithubToolAccount, val tool: String, val phase: String,
    val repository: GithubToolRepository? = null, val arguments: JsonObject,
    val branch: String? = null, val baseSha: String? = null, val draft: GithubPreparedDraft? = null,
    val draftRevision: String? = null, val output: JsonObject = buildJsonObject {}, val resource: String, val callId: String
)

/** Host-validated, immutable GitHub operations. Validation performs reads only, never persistence. */
class GithubToolExecutor(private val client: GithubClient, private val host: GithubToolHost) : ToolExecutor {
    private val run = host.context.copy()
    val definitions: List<ToolDefinition> = GithubToolDefinitions.all.toList()
    private val maxBytes = 60 * 1024
    private val maxLogTextBytes = 16 * 1024
    // Internal identity only: never a verified account, grant recipient, or write authority.
    private val guestAccount = GithubToolAccount(0, "")
    private val guestReadTools = setOf("get_runtime_capabilities", "search_repositories", "read_repository", "read_file", "list_branches", "list_workflows", "list_action_runs", "list_action_jobs", "read_action_log")

    override suspend fun validate(call: ToolCall): ToolValidation = try {
        val plan = plan(call)
        require(current(plan.account) && (plan.phase == "grant" || mayShare(plan)))
        val payload = toolJson.encodeToString(plan)
        require(bytes(payload) <= maxBytes) { "Bounded tool plan required" }
        val scope = scope(plan)
        if (scope.action == ActionClass.READ) ToolValidation.Ready(scope, payload)
        else ToolValidation.RequiresApproval(scope, payload)
    } catch (e: CancellationException) { throw e } catch (_: Exception) { ToolValidation.Denied }

    override suspend fun execute(call: ValidatedToolCall): ToolExecutionResult {
        var remoteStarted = false
        try {
            val frozen = toolJson.decodeFromString<GithubToolPlan>(call.executionPayload)
            if (bytes(call.executionPayload) > maxBytes || !current(frozen.account) || frozen.run != run || frozen.tool != call.call.name || frozen.callId != call.call.id || scope(frozen) != call.scope) return ToolExecutionResult.KnownFailure
            if (call.scope.action != ActionClass.READ && !call.approvalConsumed) return ToolExecutionResult.KnownFailure
            // Recompute live identity, permissions, branch SHA, exact before/after bytes and persisted
            // draft revision. A changed approval must be rejected, never silently rewritten.
            val fresh = plan(call.call)
            if (toolJson.encodeToString(fresh) != call.executionPayload) return ToolExecutionResult.KnownFailure
            currentCoroutineContext().ensureActive()
            if (!current(frozen.account)) return ToolExecutionResult.KnownFailure
            if (frozen.phase == "grant") {
                if (frozen.account.id <= 0) return ToolExecutionResult.KnownFailure
                val repository = requireNotNull(frozen.repository)
                val saved = host.persistPrivateGrant(GithubPrivateGrant(repository.id, frozen.account.id, run.modelScope, System.currentTimeMillis()))
                if (!saved) return ToolExecutionResult.KnownFailure
                return emit(call.call, result("private_access_granted") { put("repeat_tool", frozen.tool); put("operation_executed", false) }, frozen)
            }
            if (!mayShare(frozen)) return ToolExecutionResult.KnownFailure
            if (frozen.phase == "read") return emit(call.call, frozen.output, frozen)
            if (frozen.phase == "read_log") return readActionLog(call.call, frozen)
            if (frozen.phase == "prepare") {
                val draft = requireNotNull(frozen.draft)
                if (!host.saveDraft(draft, null)) return ToolExecutionResult.KnownFailure
                return emit(call.call, draftOutput(draft), frozen)
            }
            if (frozen.phase == "publish") return publish(call.call, frozen)
            remoteStarted = true
            val remote = remoteWrite(call.call, frozen)
            return writeOutput(call.call, remote, frozen)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { return if (remoteStarted) ToolExecutionResult.Unknown else ToolExecutionResult.KnownFailure }
    }

    private suspend fun plan(call: ToolCall): GithubToolPlan {
        require(definitions.any { it.name == call.name } && bytes(call.arguments.toString()) <= maxBytes)
        require(host.context == run && host.isRunCurrent())
        require(run.runId.isNotBlank() && run.runId.length <= 256 && run.modelScope.isNotBlank() && run.modelScope.length <= 1024)
        require((run.runId + run.modelScope).none(Character::isISOControl))
        val actualAccount = host.currentAccount()
        val account = actualAccount ?: guestAccount
        if (actualAccount == null) require(call.name in guestReadTools)
        else require(account.id > 0 && validOwner(account.login))
        val args = arguments(call)
        val global = call.name in setOf("get_runtime_capabilities", "search_repositories", "list_my_repositories")
        if (global) {
            val output = when (call.name) {
                "get_runtime_capabilities" -> {
                    val capabilities = host.runtimeCapabilities()
                    result("capabilities") { put("capabilities", capabilities) }
                }
                "search_repositories" -> pageOutput(client.searchRepos(requiredString(args, "query", 4096), page(args), optionalString(args, "sort"), optionalString(args, "order")), account)
                else -> {
                    val collection = repositoryCollection(args)
                    val requestedPage = page(args)
                    val repositories = when (collection) {
                        "owned", "forks" -> client.ownedRepos(requestedPage)
                        "starred" -> client.starredRepos(requestedPage)
                        else -> error("Unsupported repository collection")
                    }
                    pageOutput(repositories, account, collection, scannedPage = collection == "forks")
                }
            }
            return GithubToolPlan(run, account, call.name, "read", arguments = args, output = output, resource = "account:${account.id}", callId = call.id)
        }
        val persisted = if (call.name == "publish_draft") requireNotNull(host.loadDraft(requiredString(args, "draft_id", 256))) else null
        if (persisted != null) require(persisted.state == "prepared" && persisted.revision() == requiredString(args, "revision", 64))
        val selector = persisted?.repository ?: optionalString(args, "repository") ?: "selected"
        require(selector == "selected" || validRepository(selector))
        val selected = requireNotNull(host.resolveRepository(selector))
        require(selected.id > 0 && validRepository(selected.fullName))
        val (owner, name) = splitRepository(selected.fullName)
        val live = client.repository(owner, name).value
        require(live.id == selected.id && live.fullName.equals(selected.fullName, true))
        val repository = GithubToolRepository(live.id, live.fullName, selected.isPrivate || live.isPrivate, live.defaultBranch)
        if (persisted != null) require(persisted.repoId == repository.id && persisted.repository == repository.fullName)
        // Even a broken host grant for account 0 cannot turn a guest into private authority.
        if (account == guestAccount) require(!repository.isPrivate)
        if (run.sharesWithModel && repository.isPrivate && !host.hasPrivateGrant(repository.id, account.id, run.modelScope)) {
            return GithubToolPlan(run, account, call.name, "grant", repository, args, resource = "repo:${repository.id}:model:${run.modelScope}", callId = call.id)
        }
        if (call.name == "read_action_log") {
            require(current(account))
            val runId = requiredId(args, "run_id")
            val jobId = requiredId(args, "job_id")
            val actionRun = client.run(owner, name, runId).value
            require(actionRun.id == runId)
            val jobs = client.jobs(owner, name, runId, page(args))
            val job = requireNotNull(jobs.items.singleOrNull { it.id == jobId })
            // Only stable identity/membership is frozen. Live status, step results, timestamps and
            // especially the raw log must not be fetched/serialized during validation or equality.
            val identity = result("action_log") {
                put("repository", repository.fullName); put("repository_id", repository.id)
                put("run_id", actionRun.id); actionRun.name?.let { put("run_name", logIdentityText(it)) }
                actionRun.runAttempt?.let { require(it > 0); put("run_attempt", it) }
                if (actionRun.headSha.isNotEmpty()) { require(validSha(actionRun.headSha)); put("head_sha", actionRun.headSha) }
                if (actionRun.workflowId > 0) put("workflow_id", actionRun.workflowId)
                put("job_id", job.id); put("job_name", logIdentityText(job.name))
                put("jobs_page", jobs.page)
            }
            return GithubToolPlan(run, account, call.name, "read_log", repository, args, output = identity,
                resource = "repo:${repository.id}:run:$runId:job:$jobId", callId = call.id)
        }
        val readTools = setOf("read_repository", "read_file", "list_branches", "verify_fork", "list_workflows", "list_action_runs", "list_action_jobs")
        if (call.name in readTools) {
            var branch: String? = null
            var sha: String? = null
            val output = when (call.name) {
                "read_repository" -> result("repository") { put("repository", repositoryOutput(live)) }
                "read_file" -> {
                    val path = path(requiredString(args, "path", 4096))
                    branch = BranchName.parse(optionalString(args, "branch") ?: repository.defaultBranch).value
                    sha = checkedRef(client.ref(owner, name, branch).value)
                    val entry = (client.contents(owner, name, path.value, sha).value as? GithubContents.File)?.entry ?: error("Expected regular file")
                    require(entry.path == path.value)
                    val text = decode(entry)
                    result("file") { put("repository", repository.fullName); put("branch", branch); put("base_sha", sha); put("path", path.value); put("sha", entry.sha); put("text", text) }
                }
                "list_branches" -> genericPage(client.branches(owner, name, page(args)))
                "list_workflows" -> genericPage(client.workflows(owner, name, page(args)))
                "list_action_runs" -> genericPage(client.runs(owner, name, page(args), optionalString(args, "branch")?.also { BranchName.parse(it) }, workflowId = optionalString(args, "workflow_id")))
                "list_action_jobs" -> genericPage(client.jobs(owner, name, requiredId(args, "run_id"), page(args)))
                else -> {
                    val forkName = optionalString(args, "name") ?: name
                    require(validOwner(forkName))
                    val readiness = client.verifyForkReady(account.login, forkName, owner, name, optionalString(args, "branch")?.also { BranchName.parse(it) })
                    when (readiness) {
                        is GithubForkReadiness.Ready -> {
                            val fork = readiness.repository
                            if (run.sharesWithModel && fork.isPrivate) result("fork_ready") { put("private_details_withheld", true) }
                            else result("fork_ready") { put("repository", fork.fullName); put("branch", readiness.branch); put("sha", readiness.sha); fork.htmlUrl?.let { put("url", it) } }
                        }
                        is GithubForkReadiness.Pending -> result("pending") { put("reason", readiness.reason) }
                        is GithubForkReadiness.Mismatch -> result("fork_mismatch")
                        is GithubForkReadiness.Failed -> errorOutput(readiness.error)
                    }
                }
            }
            return GithubToolPlan(run, account, call.name, "read", repository, args, branch, sha, output = output, resource = "repo:${repository.id}", callId = call.id)
        }
        if (call.name == "prepare_files") {
            val draftId = "draft-" + PayloadHash.sha256("${run.runId}:${call.id}").take(32)
            require(host.loadDraft(draftId) == null)
            val baseBranch = BranchName.parse(optionalString(args, "base_branch") ?: repository.defaultBranch).value
            val proposed = "agent/" + (if (call.id.first().isLetterOrDigit()) call.id else "task-${call.id}")
            val branch = BranchName.parse(optionalString(args, "branch") ?: proposed).value
            val branchRef = try { client.ref(owner, name, branch).value } catch (e: GithubApiException) { if (e.info.kind != GithubErrorKind.NOT_FOUND) throw e; null }
            val baseSha = branchRef?.let(::checkedRef) ?: checkedRef(client.ref(owner, name, baseBranch).value)
            val changes = requireNotNull(args["changes"] as? JsonArray).map { raw ->
                val change = raw as? JsonObject ?: error("Invalid change")
                val relative = path(requiredString(change, "path", 4096))
                val after = when (val value = change.getValue("after")) { JsonNull -> null; is JsonPrimitive -> { require(value.isString); value.content }; else -> error("Invalid content") }
                val before = try { (client.contents(owner, name, relative.value, baseSha).value as? GithubContents.File)?.entry ?: error("Not a regular file") } catch (e: GithubApiException) { if (e.info.kind != GithubErrorKind.NOT_FOUND) throw e; null }
                require(before != null || after != null)
                before?.let { require(it.path == relative.value) }
                val text = before?.let(::decode)
                after?.let(::safeText)
                require(text != after)
                GithubDraftChange(relative.value, text, after, before?.sha)
            }
            require(changes.isNotEmpty() && changes.size <= 30 && changes.map { it.path }.distinct().size == changes.size)
            val draft = GithubPreparedDraft(draftId, repository.id, repository.fullName, branch, baseBranch, baseSha, branchRef == null, requiredString(args, "title", 256), changes, run.startedAtMillis)
            validateDraft(draft)
            require(bytes(draftOutput(draft).toString()) <= maxBytes)
            return GithubToolPlan(run, account, call.name, "prepare", repository, args, branch, baseSha, draft, resource = "repo:${repository.id}:draft:$draftId", callId = call.id)
        }
        if (call.name == "publish_draft") {
            val draft = requireNotNull(persisted)
            validateDraft(draft)
            val mode = requiredString(args, "mode", 8)
            if (mode == "pr") require(draft.branch != draft.baseBranch)
            if (mode != "local") require(live.permissions?.push == true && !live.archived)
            val resource = "repo:${repository.id}:branch:${draft.branch}"
            require(host.unresolvedOperation(resource) == null)
            val actual = try { client.ref(owner, name, draft.branch).value.target.sha } catch (e: GithubApiException) { if (e.info.kind != GithubErrorKind.NOT_FOUND) throw e; null }
            if (draft.createBranch) {
                require(actual == null)
                require(client.ref(owner, name, draft.baseBranch).value.target.sha == draft.baseSha)
            } else require(actual == draft.baseSha)
            // Before bytes/SHAs are independently checked against GitHub before consenting to publish.
            for (change in draft.changes) {
                val entry = try { (client.contents(owner, name, change.path, draft.baseSha).value as? GithubContents.File)?.entry ?: error("Not a regular file") } catch (e: GithubApiException) { if (e.info.kind != GithubErrorKind.NOT_FOUND) throw e; null }
                entry?.let { require(it.path == change.path) }
                require(entry?.sha == change.beforeSha && entry?.let(::decode) == change.before)
            }
            return GithubToolPlan(run, account, call.name, "publish", repository, args, draft.branch, draft.baseSha, draft, draft.revision(), resource = resource, callId = call.id)
        }
        val branchWrite = call.name in setOf("sync_fork", "dispatch_workflow")
        val branch = if (branchWrite) BranchName.parse(optionalString(args, "branch") ?: repository.defaultBranch).value else null
        val baseSha = branch?.let { client.ref(owner, name, it).value.target.sha }
        if (call.name in setOf("sync_fork", "update_topics", "rerun_action", "cancel_action", "dispatch_workflow")) require(live.permissions?.push == true && !live.archived)
        if (call.name == "sync_fork") require(live.fork && live.parent != null)
        if (call.name == "update_repo") require(live.permissions?.admin == true)
        val resource = when (call.name) {
            "fork_repository" -> "account:${account.id}:fork:${optionalString(args, "name") ?: name}"
            "star_repository" -> "repo:${repository.id}:star"
            "sync_fork", "dispatch_workflow" -> "repo:${repository.id}:branch:$branch"
            "rerun_action", "cancel_action" -> "repo:${repository.id}:run:${requiredId(args, "run_id")}"
            else -> "repo:${repository.id}:metadata"
        }
        require(host.unresolvedOperation(resource) == null)
        return GithubToolPlan(run, account, call.name, "write", repository, args, branch, baseSha, resource = resource, callId = call.id)
    }

    private fun scope(plan: GithubToolPlan): ApprovalScope {
        val action = when (plan.phase) { "read", "read_log" -> ActionClass.READ; "grant" -> ActionClass.PRIVATE_CONTEXT; "prepare" -> ActionClass.LOCAL_WRITE; "publish" -> if (optionalString(plan.arguments, "mode") == "local") ActionClass.LOCAL_WRITE else ActionClass.REMOTE_WRITE; else -> ActionClass.REMOTE_WRITE }
        return ApprovalScope(action, "account:${plan.account.id}:${plan.resource}", if (plan.phase == "grant") "share_private_context" else plan.tool, plan.branch?.let(BranchName::parse), plan.draft?.changes?.map { RepositoryPath.parse(it.path) } ?: optionalString(plan.arguments, "path")?.let { listOf(RepositoryPath.parse(it)) } ?: emptyList())
    }
    private suspend fun current(account: GithubToolAccount): Boolean {
        if (host.context != run || !host.isRunCurrent()) return false
        val actual = host.currentAccount()
        val sameAccount = if (account == guestAccount) actual == null else account.id > 0 && actual == account
        return sameAccount && host.context == run && host.isRunCurrent()
    }
    private suspend fun mayShare(plan: GithubToolPlan): Boolean {
        if (!current(plan.account)) return false
        if (plan.account == guestAccount && (plan.phase !in setOf("read", "read_log") || plan.tool !in guestReadTools || plan.repository?.isPrivate == true)) return false
        if (run.sharesWithModel || plan.account == guestAccount) {
            val ids = mutableSetOf<Long>()
            plan.repository?.takeIf { it.isPrivate }?.let { ids += it.id }
            if (plan.tool in setOf("search_repositories", "list_my_repositories")) {
                (plan.output["items"] as? JsonArray)?.forEach { item ->
                    val repo = item.jsonObject
                    if (repo["private"]?.jsonPrimitive?.boolean == true) ids += repo.getValue("id").jsonPrimitive.long
                }
            }
            for (id in ids) if (plan.account == guestAccount || !host.hasPrivateGrant(id, plan.account.id, run.modelScope)) return false
        }
        return current(plan.account)
    }
    private suspend fun readActionLog(call: ToolCall, plan: GithubToolPlan): ToolExecutionResult {
        // execute() already recomputed the exact stable membership proof. Check account, run and
        // private grant again immediately before the single log retrieval and after it returns.
        if (!mayShare(plan)) return ToolExecutionResult.KnownFailure
        currentCoroutineContext().ensureActive()
        val repository = requireNotNull(plan.repository)
        val (owner, name) = splitRepository(repository.fullName)
        val log = client.jobLogs(owner, name, requiredId(plan.arguments, "job_id")).value
        if (!mayShare(plan)) return ToolExecutionResult.KnownFailure
        // Scan the ENTIRE client-bounded text before shortening it: a secret outside the model
        // prefix must still withhold the response. Never put raw text in exceptions or plans.
        require(bytes(log.text) <= 1024 * 1024 && !log.text.contains('\u0000'))
        require(!credentialPattern.containsMatchIn(log.text))
        fun output(text: String) = JsonObject(plan.output + mapOf(
            "text" to JsonPrimitive(text),
            "truncated" to JsonPrimitive(log.truncated || text.length < log.text.length)
        ))
        var text = logTextPrefix(log.text, maxLogTextBytes)
        // JSON escaping can expand control-heavy logs beyond the existing 60 KiB response cap.
        // Shorten further rather than weakening that cap or returning malformed UTF-8.
        if (bytes(output(text).toString()) > maxBytes) {
            var low = 0
            var high = bytes(text)
            while (low < high) {
                val middle = (low + high + 1) / 2
                if (bytes(output(logTextPrefix(text, middle)).toString()) <= maxBytes) low = middle
                else high = middle - 1
            }
            text = logTextPrefix(text, low)
        }
        return emit(call, output(text), plan)
    }
    private fun logIdentityText(text: String): String = text.also {
        require(bytes(it) <= 1024 && it.none(Character::isISOControl) && !credentialPattern.containsMatchIn(it))
    }
    private fun logTextPrefix(text: String, maximumBytes: Int): String {
        var end = 0
        var size = 0
        while (end < text.length) {
            val point = Character.codePointAt(text, end)
            val pointBytes = when { point <= 0x7f -> 1; point <= 0x7ff -> 2; point <= 0xffff -> 3; else -> 4 }
            if (size + pointBytes > maximumBytes) break
            size += pointBytes
            end += Character.charCount(point)
        }
        return text.substring(0, end)
    }
    private suspend fun emit(call: ToolCall, output: JsonObject, plan: GithubToolPlan): ToolExecutionResult {
        require(bytes(output.toString()) <= maxBytes && !credentialPattern.containsMatchIn(output.toString()))
        if (!mayShare(plan)) return ToolExecutionResult.KnownFailure
        val returned = host.emitTool(call.id, call.name, output)
        // UI can render/decorate locally; it cannot enrich model-bound output behind the privacy gate.
        if (returned != output || bytes(returned.toString()) > maxBytes || !mayShare(plan)) return ToolExecutionResult.KnownFailure
        return ToolExecutionResult.Success(output.toString())
    }
    private fun draftOutput(draft: GithubPreparedDraft) = result("draft_prepared") {
        put("draft", toolJson.encodeToJsonElement(draft)); put("revision", draft.revision()); put("remote_write", false)
        // A literal, complete replacement diff, not a simulated patch or a claimed test result.
        put("diff", JsonArray(draft.changes.map { change -> buildJsonObject {
            put("path", change.path)
            put("patch", buildString {
                append("--- ").append(if (change.before == null) "/dev/null" else "a/${change.path}").append('\n')
                append("+++ ").append(if (change.after == null) "/dev/null" else "b/${change.path}").append('\n')
                fun lines(text: String?): List<String> = if (text.isNullOrEmpty()) emptyList() else text.removeSuffix("\n").split('\n')
                val before = lines(change.before); val after = lines(change.after)
                append("@@ -").append(if (before.isEmpty()) 0 else 1).append(',').append(before.size)
                append(" +").append(if (after.isEmpty()) 0 else 1).append(',').append(after.size).append(" @@\n")
                fun side(text: String?, content: List<String>, prefix: Char) {
                    content.forEach { append(prefix).append(it).append('\n') }
                    if (!text.isNullOrEmpty() && !text.endsWith('\n')) append("\\ No newline at end of file\n")
                }
                side(change.before, before, '-'); side(change.after, after, '+')
            })
        } }))
    }
    private fun result(status: String, block: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject { put("status", status); block() }
    private fun errorOutput(error: GithubErrorInfo) = result("failed") { put("error", error.kind.name); error.metadata?.status?.let { put("http_status", it) }; error.metadata?.rateLimit?.remaining?.let { put("rate_remaining", it) }; error.metadata?.rateLimit?.resetEpochSeconds?.let { put("rate_reset", it) }; error.metadata?.rateLimit?.retryAfterSeconds?.let { put("retry_after_seconds", it) } }
    private suspend fun pageOutput(
        page: GithubPage<GithubRepository>,
        account: GithubToolAccount,
        collection: String? = null,
        scannedPage: Boolean = false
    ): JsonObject {
        val scanned = if (collection == "forks") page.items.filter { it.fork } else page.items
        val allowed = mutableListOf<JsonElement>()
        var withheld = 0
        for (repo in scanned) {
            if (repo.isPrivate && (account == guestAccount || (run.sharesWithModel && !host.hasPrivateGrant(repo.id, account.id, run.modelScope)))) withheld++ else allowed += repositoryOutput(repo)
        }
        return result("repositories") {
            collection?.let {
                put("collection", it)
                put("output_label", when (it) {
                    "owned" -> "owned repositories"
                    "forks" -> "forked repositories"
                    "starred" -> "starred repositories"
                    else -> error("Unsupported repository collection")
                })
            }
            put("items", JsonArray(allowed))
            put("page", page.page)
            if (scannedPage) {
                // Fork filtering is deliberately bounded to this raw owned page. The raw page
                // metadata remains authoritative; filtered items must not imply a full page.
                put("scanned_page", page.page)
                put("scanned_count", page.items.size)
                put("raw_pagination", buildJsonObject {
                    put("page", page.page)
                    page.previousPage?.let { put("previous_page", it) }
                    page.nextPage?.let { put("next_page", it) }
                    page.totalCount?.let { put("total_count", it) }
                    put("incomplete_results", page.incompleteResults)
                })
            }
            page.nextPage?.let { put("next_page", it) }
            page.totalCount?.let { put("total_count", it) }
            put("incomplete_results", page.incompleteResults)
            put("withheld_private_count", withheld)
        }
    }
    private fun repositoryOutput(repo: GithubRepository) = buildJsonObject {
        put("id", repo.id); put("repository", repo.fullName); put("private", repo.isPrivate); put("fork", repo.fork); put("default_branch", repo.defaultBranch)
        repo.description?.let { put("description", it) }; repo.homepage?.let { put("homepage", it) }; repo.htmlUrl?.let { put("url", it) }; repo.language?.let { put("language", it) }; repo.pushedAt?.let { put("pushed_at", it) }
        put("archived", repo.archived); put("topics", JsonArray(repo.topics.map(::JsonPrimitive))); repo.license?.let { put("license", it.name) }
        repo.parent?.takeIf { !it.isPrivate }?.let { put("parent", it.fullName) }
    }
    private inline fun <reified T> genericPage(page: GithubPage<T>) = result("items") { put("items", toolJson.encodeToJsonElement(page.items)); put("page", page.page); page.nextPage?.let { put("next_page", it) }; page.totalCount?.let { put("total_count", it) } }
    private fun decode(entry: GithubContent): String {
        require(entry.type == "file" && entry.encoding == "base64" && entry.size in 0..(30 * 1024).toLong() && validSha(entry.sha))
        val raw = requireNotNull(entry.content)
        require(raw.length <= 48 * 1024)
        val encoded = raw.replace(Regex("\\s"), "")
        val data = Base64.getDecoder().decode(encoded)
        require(data.size.toLong() == entry.size && data.size <= 30 * 1024)
        return Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(data)).toString().also(::safeText)
    }
    private fun path(value: String): RepositoryPath = RepositoryPath.parse(value).also { parsed ->
        require(parsed.segments.none { segment ->
            val name = segment.lowercase()
            name == ".env" || name.startsWith(".env.") || name in setOf(".git", ".gitconfig", ".git-credentials") ||
                name in setOf("secrets", "secret", "keys", "credentials", ".ssh", ".aws", ".gnupg", ".npmrc", ".pypirc", ".netrc", "keystore", "keychain") ||
                name.endsWith(".pem") || name.endsWith(".key") || name.endsWith(".p12") || name.endsWith(".pfx") || name.endsWith(".jks") || name.endsWith(".keystore") ||
                name.startsWith("id_rsa") || name.startsWith("id_ed25519") || name.startsWith("id_dsa") || name.startsWith("id_ecdsa") ||
                name.startsWith("credentials.") || name.startsWith("secrets.") || name.startsWith("secret.")
        })
    }
    // Do not serialize malformed UTF-16 by silently replacing it during UTF-8 encoding.
    private fun bytes(text: String): Int = Charsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(text)).remaining()
    private fun safeText(text: String) {
        require(bytes(text) <= 30 * 1024 && !text.contains('\u0000'))
        require(!credentialPattern.containsMatchIn(text))
    }
    private val credentialPattern = Regex(
        "-----BEGIN (?:[A-Z ]*PRIVATE KEY|PGP PRIVATE KEY BLOCK)-----|" +
            "https?://[^\\s/@:]+:[^\\s/@]+@|(?i:authorization\\s*[:=]\\s*(?:bearer|basic)\\s+[A-Za-z0-9_+/=-]{12,})|" +
            "(?:gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|AKIA[A-Z0-9]{16}|sk-[A-Za-z0-9_-]{20,})|" +
            "(?im)(?:[\\\"']?(?:password|passwd|client_secret|api_key|access_token|auth_token|private_key|token)[\\\"']?\\s*[:=]\\s*[\\\"']?)[A-Za-z0-9_+/=-]{12,}"
    )
    private fun checkedRef(ref: GithubRef): String = ref.target.sha.also { require(ref.target.type == "commit" && validSha(it)) }
    private fun validateDraft(draft: GithubPreparedDraft) {
        require(draft.id.isNotBlank() && draft.id.length <= 256 && validRepository(draft.repository) && draft.repoId > 0)
        require(draft.state == "prepared" && draft.commitSha == null && draft.pullRequestUrl == null && draft.lastError == null)
        require(draft.title.isNotBlank() && draft.title.length <= 256 && bytes(draft.title) <= 1024 && !draft.title.contains('\u0000') && !credentialPattern.containsMatchIn(draft.title))
        require(bytes(draft.id) <= 1024 && draft.id.none(Character::isISOControl))
        BranchName.parse(draft.branch); BranchName.parse(draft.baseBranch); require(validSha(draft.baseSha))
        require(bytes(toolJson.encodeToString(draft)) <= maxBytes && draft.changes.isNotEmpty() && draft.changes.size <= 30)
        require(draft.changes.map { it.path }.distinct().size == draft.changes.size)
        for (change in draft.changes) {
            path(change.path)
            require(change.before != change.after && (change.before == null) == (change.beforeSha == null))
            change.beforeSha?.let { require(validSha(it)) }; change.before?.let(::safeText); change.after?.let(::safeText)
            require(draft.changes.none { other -> other !== change && (other.path.startsWith("${change.path}/") || change.path.startsWith("${other.path}/")) })
        }
    }
    private fun validOwner(value: String) = value.matches(Regex("[A-Za-z0-9_][A-Za-z0-9_.-]{0,254}")) && value != "." && value != ".."
    private fun validRepository(value: String) = value.split('/').let { it.size == 2 && it.all(::validOwner) }
    private fun splitRepository(value: String) = value.split('/').let { it[0] to it[1] }
    private fun validSha(value: String) = value.matches(Regex("[a-fA-F0-9]{40}"))
    private fun optionalString(args: JsonObject, key: String): String? = args[key]?.let { require(it is JsonPrimitive && it.isString); it.content }
    private fun requiredString(args: JsonObject, key: String, max: Int): String = requireNotNull(optionalString(args, key)).also { require(it.isNotBlank() && it.length <= max && !it.any { c -> c == '\u0000' }) }
    private fun requiredId(args: JsonObject, key: String): Long = requireNotNull(args[key] as? JsonPrimitive).also { require(!it.isString) }.long.also { require(it in 1..GithubToolDefinitions.maxRunId) }
    private fun bool(args: JsonObject, key: String, default: Boolean = false): Boolean = args[key]?.let { require(it is JsonPrimitive && !it.isString); it.boolean } ?: default
    private fun page(args: JsonObject) = PageRequest(args["page"]?.jsonPrimitive?.int ?: 1, args["per_page"]?.jsonPrimitive?.int ?: 20)
    private fun repositoryCollection(args: JsonObject): String = optionalString(args, "collection") ?: "owned"
    private fun arguments(call: ToolCall): JsonObject {
        val definition = definitions.first { it.name == call.name }
        val args = call.arguments
        val schema = definition.parameters
        val properties = schema.getValue("properties").jsonObject
        require(args.keys.all { it in properties } && schema.getValue("required").jsonArray.all { it.jsonPrimitive.content in args })
        if (call.name == "read_action_log") {
            // JsonPrimitive.long can accept exponent notation. Require literal positive decimal
            // integers before resolving a repository, so malformed IDs/paging cannot cause HTTP.
            fun positiveInteger(key: String, maximum: Long, required: Boolean = false) {
                val value = args[key]
                if (value == null) { require(!required); return }
                require(value is JsonPrimitive && !value.isString && value.content.matches(Regex("[1-9][0-9]*")))
                require(value.content.toLong() in 1..maximum)
            }
            positiveInteger("run_id", GithubToolDefinitions.maxRunId, required = true)
            positiveInteger("job_id", GithubToolDefinitions.maxRunId, required = true)
            positiveInteger("page", 1000L)
            positiveInteger("per_page", 30L)
        }
        for ((key, value) in args) validateValue(value, properties.getValue(key).jsonObject)
        optionalString(args, "path")?.let(::path)
        optionalString(args, "branch")?.let(BranchName::parse)
        optionalString(args, "base_branch")?.let(BranchName::parse)
        optionalString(args, "repository")?.let { require(it == "selected" || validRepository(it)) }
        if (call.name == "publish_draft") require(requiredString(args, "revision", 64).matches(Regex("[a-f0-9]{64}")))
        if (call.name == "prepare_files") {
            requiredString(args, "title", 256)
            val changes = args.getValue("changes").jsonArray
            require(changes.isNotEmpty())
            val paths = changes.map { path(requiredString(it.jsonObject, "path", 4096)).value }
            require(paths.distinct().size == paths.size)
            require(paths.none { first -> paths.any { second -> second != first && second.startsWith("$first/") } })
            for (change in changes) if (change.jsonObject.getValue("after") != JsonNull) safeText(change.jsonObject.getValue("after").jsonPrimitive.content)
        }
        if (call.name == "update_repo") {
            require(args.keys.any { it != "repository" })
            optionalString(args, "name")?.let { require(validOwner(it)) }
            optionalString(args, "description")?.let { require(it.length <= 4096) }
            optionalString(args, "homepage")?.let { require(it.length <= 2048) }
        }
        if (call.name == "update_topics") {
            val topics = args.getValue("topics").jsonArray.map { it.jsonPrimitive.content }
            require(topics.distinct().size == topics.size && topics.all { it.matches(Regex("[a-z0-9][a-z0-9-]{0,49}")) })
        }
        optionalString(args, "name")?.let { require(validOwner(it)) }
        optionalString(args, "workflow_id")?.let { require(it.isNotBlank() && it.length <= 255 && it.none { char -> char == '/' || char == '\\' || Character.isISOControl(char) } && it != "." && it != "..") }
        args["inputs"]?.jsonObject?.forEach { (key, value) -> require(key.isNotBlank() && key.length <= 256 && value.jsonPrimitive.content.length <= 4096) }
        return canonical(args).jsonObject
    }
    private fun validateValue(value: JsonElement, schema: JsonObject) {
        val type = schema.getValue("type")
        val types = if (type is JsonArray) type.map { it.jsonPrimitive.content } else listOf(type.jsonPrimitive.content)
        if (value == JsonNull) { require("null" in types); return }
        when {
            "string" in types -> { require(value is JsonPrimitive && value.isString); require(bytes(value.content) <= maxBytes && !value.content.contains('\u0000') && !credentialPattern.containsMatchIn(value.content)) }
            "boolean" in types -> { require(value is JsonPrimitive && !value.isString); value.boolean }
            "integer" in types -> { require(value is JsonPrimitive && !value.isString); val number = value.long; require(number >= schema.getValue("minimum").jsonPrimitive.long && number <= schema.getValue("maximum").jsonPrimitive.long) }
            "array" in types -> { require(value is JsonArray && value.size <= schema.getValue("maxItems").jsonPrimitive.int); value.forEach { validateValue(it, schema.getValue("items").jsonObject) } }
            "object" in types -> {
                require(value is JsonObject)
                schema["maxProperties"]?.let { require(value.size <= it.jsonPrimitive.int) }
                val fields = schema["properties"] as? JsonObject
                if (fields != null) {
                    require(value.keys.all { it in fields } && schema.getValue("required").jsonArray.all { it.jsonPrimitive.content in value })
                    value.forEach { (key, child) -> validateValue(child, fields.getValue(key).jsonObject) }
                } else value.values.forEach { validateValue(it, schema.getValue("additionalProperties").jsonObject) }
            }
            else -> error("Unsupported schema")
        }
        schema["enum"]?.jsonArray?.let { require(value in it) }
    }
    private fun canonical(value: JsonElement): JsonElement = when (value) { is JsonObject -> JsonObject(value.toSortedMap().mapValues { canonical(it.value) }); is JsonArray -> JsonArray(value.map(::canonical)); else -> value }

    private suspend fun remoteWrite(call: ToolCall, plan: GithubToolPlan): GithubWriteResult<*> {
        val repository = requireNotNull(plan.repository)
        val (owner, name) = splitRepository(repository.fullName)
        return tracked(call, plan, plan.tool) {
            when (plan.tool) {
                "star_repository" -> if (bool(plan.arguments, "starred", true)) client.star(owner, name) else client.unstar(owner, name)
                "fork_repository" -> client.createFork(owner, name, newName = optionalString(plan.arguments, "name"))
                "sync_fork" -> client.mergeUpstream(owner, name, requireNotNull(plan.branch))
                "update_topics" -> client.updateTopics(owner, name, plan.arguments.getValue("topics").jsonArray.map { it.jsonPrimitive.content })
                "update_repo" -> client.updateRepository(owner, name, GithubRepositoryUpdate(optionalString(plan.arguments, "name"), optionalString(plan.arguments, "description"), optionalString(plan.arguments, "homepage"), plan.arguments["archived"]?.jsonPrimitive?.boolean, optionalString(plan.arguments, "visibility")?.let { if (it == "public") GithubVisibility.PUBLIC else GithubVisibility.PRIVATE }))
                "rerun_action" -> client.rerun(owner, name, requiredId(plan.arguments, "run_id"), bool(plan.arguments, "failed_only"))
                "cancel_action" -> client.cancelRun(owner, name, requiredId(plan.arguments, "run_id"))
                "dispatch_workflow" -> client.dispatchWorkflow(owner, name, requiredString(plan.arguments, "workflow_id", 255), requireNotNull(plan.branch), (plan.arguments["inputs"] as? JsonObject)?.mapValues { it.value.jsonPrimitive.content } ?: emptyMap())
                else -> error("Unsupported write")
            }
        }
    }

    private suspend fun tracked(call: ToolCall, plan: GithubToolPlan, stage: String, expectedDraft: GithubPreparedDraft? = null, action: suspend () -> GithubWriteResult<*>): GithubWriteResult<*> {
        fun denied() = GithubWriteResult.Rejected(GithubErrorInfo(GithubErrorKind.VALIDATION), "local_preflight:$stage")
        if (plan.account.id <= 0 || !mayShare(plan) || host.unresolvedOperation(plan.resource) != null) return denied()
        if (expectedDraft != null && host.loadDraft(expectedDraft.id)?.revision() != expectedDraft.revision()) return denied()
        // Persist the entire immutable approved plan locally. For batch_commit this one durable
        // intent covers ALL object creation and the non-force ref write inside GithubClient;
        // it remains in-flight throughout, including process death between internal HTTP calls.
        val snapshot = buildJsonObject { put("stage", stage); put("plan", toolJson.encodeToJsonElement(plan)); expectedDraft?.let { put("stage_draft", toolJson.encodeToJsonElement(it)) }; put("plan_hash", PayloadHash.sha256(toolJson.encodeToString(plan))) }
        val operation = GithubToolOperation("op-" + PayloadHash.sha256("${run.runId}:${call.id}:$stage:${snapshot}").take(40), stage, plan.resource, plan.account.id, run.runId, run.modelScope, "in_flight", true, snapshot, System.currentTimeMillis())
        val recorded = try { host.recordOperation(operation, createOnly = true) } catch (e: CancellationException) { throw e } catch (_: Exception) { false }
        if (!recorded) return denied()
        var started = false
        try {
            if (!mayShare(plan) || (expectedDraft != null && host.loadDraft(expectedDraft.id)?.revision() != expectedDraft.revision())) {
                host.recordOperation(operation.copy(status = "rejected", inFlight = false, lastError = "stale_context"))
                return denied()
            }
            currentCoroutineContext().ensureActive()
            if (stage in setOf("sync_fork", "dispatch_workflow")) {
                val repository = requireNotNull(plan.repository)
                val (owner, name) = splitRepository(repository.fullName)
                val head = checkedRef(client.ref(owner, name, requireNotNull(plan.branch)).value)
                if (head != plan.baseSha || !mayShare(plan)) {
                    val rejected = GithubWriteResult.Rejected(GithubErrorInfo(GithubErrorKind.CONCURRENT_UPDATE), "final_branch_guard:$stage")
                    if (!host.recordOperation(operationResult(operation, rejected))) return GithubWriteResult.Unknown(GithubErrorInfo(GithubErrorKind.TRANSPORT), stage)
                    return rejected
                }
                currentCoroutineContext().ensureActive()
            }
            started = true
            val result = action()
            val final = operationResult(operation, result)
            if (!host.recordOperation(final)) return GithubWriteResult.Unknown(GithubErrorInfo(GithubErrorKind.TRANSPORT), stage, final.sha, final.url)
            return result
        } catch (e: CancellationException) {
            withContext(NonCancellable) { runCatching { host.recordOperation(operation.copy(status = if (started) "unknown" else "rejected", inFlight = false, lastError = "cancelled_in_flight")) } }
            throw e
        } catch (_: Exception) {
            withContext(NonCancellable) { runCatching { host.recordOperation(operation.copy(status = if (started) "unknown" else "rejected", inFlight = false, lastError = "unproven_result")) } }
            return if (started) GithubWriteResult.Unknown(GithubErrorInfo(GithubErrorKind.TRANSPORT), stage) else denied()
        }
    }
    private fun operationResult(operation: GithubToolOperation, result: GithubWriteResult<*>): GithubToolOperation {
        val status = when (result) { is GithubWriteResult.Completed -> "completed"; is GithubWriteResult.Accepted -> "accepted"; is GithubWriteResult.Unknown -> "unknown"; is GithubWriteResult.Rejected -> "rejected" }
        val metadata = when (result) { is GithubWriteResult.Completed -> result.metadata; is GithubWriteResult.Accepted -> result.metadata; is GithubWriteResult.Unknown -> result.error.metadata; is GithubWriteResult.Rejected -> result.error.metadata }
        val value = when (result) { is GithubWriteResult.Completed -> result.value; is GithubWriteResult.Accepted -> result.value; else -> null }
        val sha = when (value) { is GithubRef -> value.target.sha; is GithubBatchCommit -> value.sha; is GithubPullRequest -> value.head?.sha; else -> (result as? GithubWriteResult.Unknown)?.attemptedSha ?: (result as? GithubWriteResult.Rejected)?.attemptedSha }
        val url = when (value) { is GithubRepository -> value.htmlUrl; is GithubBatchCommit -> value.commitUrl; is GithubPullRequest -> value.htmlUrl; else -> (result as? GithubWriteResult.Unknown)?.resourceUrl ?: (result as? GithubWriteResult.Rejected)?.resourceUrl }
        val error = when (result) { is GithubWriteResult.Unknown -> result.error.kind.name; is GithubWriteResult.Rejected -> result.error.kind.name; else -> null }
        return operation.copy(status = status, inFlight = false, sha = sha, url = url, httpStatus = metadata?.status, lastError = error)
    }
    private suspend fun writeOutput(call: ToolCall, remote: GithubWriteResult<*>, plan: GithubToolPlan): ToolExecutionResult {
        val op = operationResult(GithubToolOperation("output", call.name, "output", 0, run.runId, run.modelScope, "", false, buildJsonObject {}, 0), remote)
        val value = when (remote) { is GithubWriteResult.Completed -> remote.value; is GithubWriteResult.Accepted -> remote.value; else -> null }
        // A newly created private fork or visibility change is NOT a grant for its new identity.
        val hideRepositoryUrl = run.sharesWithModel && value is GithubRepository && value.isPrivate
        val output = result(op.status) { op.sha?.let { put("sha", it) }; if (!hideRepositoryUrl) op.url?.let { put("url", it) }; op.httpStatus?.let { put("http_status", it) }; op.lastError?.let { put("error", it) }; put("operation_completed", remote is GithubWriteResult.Completed) }
        if (remote is GithubWriteResult.Unknown) { emit(call, output, plan); return ToolExecutionResult.Unknown }
        if (remote is GithubWriteResult.Rejected) { emit(call, output, plan); return ToolExecutionResult.KnownFailure }
        return emit(call, output, plan)
    }

    private suspend fun publish(call: ToolCall, plan: GithubToolPlan): ToolExecutionResult {
        val original = requireNotNull(plan.draft)
        val mode = requiredString(plan.arguments, "mode", 8)
        if (mode == "local") {
            val local = original.copy(state = "local")
            if (!host.saveDraft(local, original.revision())) return ToolExecutionResult.KnownFailure
            return emit(call, result("local_only") { put("draft_id", local.id); put("revision", local.revision()); put("remote_write", false) }, plan)
        }
        var draft = original.copy(state = "publishing")
        if (!host.saveDraft(draft, original.revision())) return ToolExecutionResult.KnownFailure
        val (owner, name) = splitRepository(draft.repository)
        try {
            if (draft.createBranch) {
                val branchResult = tracked(call, plan, "create_branch", draft) { client.createBranch(owner, name, draft.branch, draft.baseSha) }
                if (branchResult !is GithubWriteResult.Completed) return finishDraft(call, plan, draft, branchResult)
            }
            val commit = tracked(call, plan, "batch_commit", draft) { client.batchCommit(owner, name, draft.branch, draft.baseSha, draft.title, draft.changes.map { GithubFileEdit(it.path, it.after) }) }
            if (commit !is GithubWriteResult.Completed) return finishDraft(call, plan, draft, commit)
            val batch = commit.value as? GithubBatchCommit ?: return finishDraft(call, plan, draft, GithubWriteResult.Unknown(GithubErrorInfo(GithubErrorKind.INVALID_RESPONSE), "batch_commit"))
            val pushed = draft.copy(state = if (mode == "pr") "publishing" else "pushed", commitSha = batch.sha)
            if (!host.saveDraft(pushed, draft.revision())) return ToolExecutionResult.Unknown
            draft = pushed
            if (mode == "pr") {
                val pr = tracked(call, plan, "create_pull_request", draft) {
                    if (checkedRef(client.ref(owner, name, draft.branch).value) != batch.sha || !mayShare(plan))
                        GithubWriteResult.Rejected(GithubErrorInfo(GithubErrorKind.CONCURRENT_UPDATE), "pull_request_head_guard")
                    else client.createPullRequest(owner, name, draft.title, draft.branch, draft.baseBranch, "Task delivery from OpenWorkbench. Commit: ${batch.sha}")
                }
                if (pr !is GithubWriteResult.Completed) return finishDraft(call, plan, draft, pr)
                val pullRequest = pr.value as? GithubPullRequest ?: return finishDraft(call, plan, draft, GithubWriteResult.Unknown(GithubErrorInfo(GithubErrorKind.INVALID_RESPONSE), "create_pull_request"))
                val delivered = draft.copy(state = "pull_request", pullRequestUrl = pullRequest.htmlUrl)
                if (!host.saveDraft(delivered, draft.revision())) return ToolExecutionResult.Unknown
                draft = delivered
            }
            return emit(call, result(draft.state) { put("draft_id", draft.id); put("sha", draft.commitSha); put("pull_request_url", draft.pullRequestUrl); put("revision", draft.revision()) }, plan)
        } catch (e: CancellationException) {
            withContext(NonCancellable) { runCatching { host.saveDraft(draft.copy(state = "unknown", lastError = "cancelled_in_flight"), draft.revision()) } }
            throw e
        } catch (_: Exception) {
            withContext(NonCancellable) { runCatching { host.saveDraft(draft.copy(state = "unknown", lastError = "unproven_result"), draft.revision()) } }
            return ToolExecutionResult.Unknown
        }
    }
    private suspend fun finishDraft(call: ToolCall, plan: GithubToolPlan, draft: GithubPreparedDraft, result: GithubWriteResult<*>): ToolExecutionResult {
        val state = when (result) { is GithubWriteResult.Unknown -> "unknown"; is GithubWriteResult.Accepted -> "accepted"; else -> "failed" }
        val attempted = (result as? GithubWriteResult.Unknown)?.attemptedSha ?: (result as? GithubWriteResult.Rejected)?.attemptedSha
        val error = when (result) { is GithubWriteResult.Unknown -> result.error.kind.name; is GithubWriteResult.Rejected -> result.error.kind.name; else -> null }
        val saved = host.saveDraft(draft.copy(state = state, commitSha = attempted ?: draft.commitSha, lastError = error), draft.revision())
        if (!saved) return ToolExecutionResult.Unknown
        return writeOutput(call, result, plan)
    }
}
