package dev.openworkbench.core.reconcile

import dev.openworkbench.core.github.*
import dev.openworkbench.core.safety.BranchName
import dev.openworkbench.core.safety.PayloadHash
import dev.openworkbench.core.tools.GithubPreparedDraft
import dev.openworkbench.core.tools.GithubToolOperation
import dev.openworkbench.core.tools.GithubToolPlan
import dev.openworkbench.core.tools.toolJson
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Local read evidence, not authorization to replay a write or change the operation ledger. */
sealed interface ReconciliationResult {
    enum class Status { CONFIRMED, OBSERVED, PENDING, REFUSED }
    val status: Status
    val note: String
    val sha: String?
    val url: String?
    data class Confirmed(override val note: String, override val sha: String? = null, override val url: String? = null) : ReconciliationResult { override val status = Status.CONFIRMED }
    data class Observed(override val note: String, override val sha: String? = null, override val url: String? = null) : ReconciliationResult { override val status = Status.OBSERVED }
    data class Pending(override val note: String, override val sha: String? = null, override val url: String? = null) : ReconciliationResult { override val status = Status.PENDING }
    data class Refused(override val note: String) : ReconciliationResult { override val status = Status.REFUSED; override val sha: String? = null; override val url: String? = null }
}

/**
 * One bounded GET-only inspection. No host/store, mutation, polling, persistence or replay API.
 * CONFIRMED means a precisely known requested condition holds NOW, not proof of historical
 * attribution/order. OBSERVED is explicitly UNPROVEN; a different head never proves rollback.
 * Snapshot contents, raw response strings and stored URLs/errors never enter results.
 */
class GithubReadOnlyReconciler(private val client: GithubClient) {
    suspend fun inspect(operation: GithubToolOperation, currentAccountId: Long): ReconciliationResult {
        if (currentAccountId <= 0 || operation.accountId != currentAccountId) return refused("Account identity does not match; inspection refused.")
        val intent = try { parse(operation) } catch (_: Exception) { return refused("Unsupported or malformed verification snapshot; inspection refused.") }
        return try {
            // Verify both the actual token identity and frozen repository ID before any other read.
            val account = client.user().value
            if (account.id != currentAccountId) return refused("Authenticated account identity does not match; inspection refused.")
            if (intent.accountLogin != null && !intent.accountLogin.equals(account.login, true)) return refused("Account owner does not match the recorded intent; inspection refused.")
            val repo = client.repository(intent.owner, intent.name).value
            if (!matches(repo, intent.repoId, intent.owner, intent.name)) return refused("Repository identity does not match; inspection refused.")
            when (operation.name) {
                "create_branch", "batch_commit", "sync_fork" -> inspectHead(operation, intent, repo)
                "fork_repository" -> inspectFork(intent, repo, account)
                "star_repository" -> {
                    val desired = requireNotNull(intent.desiredStar)
                    val current = client.isStarred(intent.owner, intent.name).value
                    if (current == desired) ReconciliationResult.Confirmed("Known desired star state matches the current account. Historical ordering is unproven.", url = repositoryUrl(repo))
                    else ReconciliationResult.Observed("UNPROVEN: current star state differs from the known desired state; no historical ordering or rollback is inferred.", url = repositoryUrl(repo))
                }
                "cancel_action", "rerun_action" -> inspectRun(operation, intent, repo)
                "dispatch_workflow" -> {
                    val requested = requireNotNull(intent.workflowId)
                    val workflow = client.workflow(intent.owner, intent.name, requested).value
                    if (workflow.id <= 0 || requested.toLongOrNull()?.let { it != workflow.id } == true) return refused("Workflow response identity is invalid; inspection refused.")
                    ReconciliationResult.Observed("UNPROVEN: workflow is currently observable, but dispatch has no recorded run ID. No execution or completion is confirmed.", url = repositoryUrl(repo))
                }
                else -> refused("Unsupported operation; inspection refused.")
            }
        } catch (e: CancellationException) { throw e }
        catch (_: GithubApiException) { ReconciliationResult.Pending("Read-only verification is unavailable; the write outcome remains UNPROVEN. No retry or replay was performed.") }
        catch (_: Exception) { refused("Invalid verification data or response; inspection refused.") }
    }

    private suspend fun inspectHead(op: GithubToolOperation, intent: Intent, repo: GithubRepository): ReconciliationResult {
        val branch = requireNotNull(intent.branch)
        val ref = client.ref(intent.owner, intent.name, branch).value
        if (ref.ref != "refs/heads/$branch" || ref.target.type != "commit") return refused("Branch response identity does not match; inspection refused.")
        val actual = validSha(ref.target.sha)
        // create_branch has a known target in the intent. Batch/sync MUST NOT use a base SHA
        // as an attempted commit SHA, nor infer an outcome from file contents or commit messages.
        val attempted = op.sha ?: if (op.name == "create_branch") intent.createBranchSha else null
        val url = repositoryUrl(repo)?.let { "$it/commit/$actual" }
        return if (attempted != null && actual.equals(validSha(attempted), true)) {
            ReconciliationResult.Confirmed("Known attempted SHA matches the actual branch head now. This does not establish historical attribution.", actual, url)
        } else ReconciliationResult.Observed("UNPROVEN: actual branch head was observed but the attempted SHA is unknown or does not match. This is not evidence of rollback or non-execution.", actual, url)
    }

    private suspend fun inspectFork(intent: Intent, source: GithubRepository, account: GithubUser): ReconciliationResult {
        val destination = intent.destinationOwner ?: account.login
        if (!destination.equals(account.login, true)) return refused("Fork destination owner does not match the recorded account; inspection refused.")
        val name = intent.forkName ?: intent.name
        val fork = client.repository(destination, name).value
        if (fork.id <= 0 || fork.owner.id != account.id || !matchesName(fork, destination, name) || !fork.fork) return refused("Destination is not the exact expected account fork; inspection refused.")
        val parent = fork.parent ?: return ReconciliationResult.Pending("Fork parent metadata is not ready; creation remains UNPROVEN.")
        if (!matches(parent, source.id, intent.owner, intent.name)) return refused("Fork parent identity does not match the source; inspection refused.")
        val rootSource = source.source ?: source
        if (fork.source != null && !matches(fork.source, rootSource.id, rootSource.owner.login, rootSource.name)) return refused("Fork source identity does not match; inspection refused.")
        val branch = intent.branch ?: source.defaultBranch.also { BranchName.parse(it) }
        val ref = client.ref(destination, name, branch).value
        if (ref.ref != "refs/heads/$branch" || ref.target.type != "commit") return refused("Fork branch identity does not match; inspection refused.")
        return ReconciliationResult.Confirmed("Exact source, destination owner/name, parent and current branch are verified. Creation history is unproven.", validSha(ref.target.sha), repositoryUrl(fork))
    }

    private suspend fun inspectRun(op: GithubToolOperation, intent: Intent, repo: GithubRepository): ReconciliationResult {
        val id = requireNotNull(intent.runId)
        val run = client.run(intent.owner, intent.name, id).value
        if (run.id != id || run.runAttempt?.let { it <= 0 } == true || run.status !in runStatuses || (run.conclusion != null && run.conclusion !in conclusions)) return refused("Actions response identity or state is invalid; inspection refused.")
        val url = safeUrl(run.htmlUrl, "/${repo.fullName}/actions/runs/$id")
        val sha = run.headSha.takeIf { it.matches(shaPattern) }
        return if (op.name == "cancel_action") {
            if (run.status == "completed" && run.conclusion == "cancelled") ReconciliationResult.Confirmed("The exact Actions run is actually completed and cancelled now; command acceptance alone was not used as confirmation.", sha, url)
            else ReconciliationResult.Observed("UNPROVEN: current run status is ${run.status}; actual cancellation is not confirmed.", sha, url)
        } else {
            val before = intent.beforeAttempt
            if (before != null && run.runAttempt != null && run.runAttempt > before) ReconciliationResult.Confirmed("The exact run attempt advanced beyond the recorded before-attempt. Workflow success/completion and historical attribution are not implied.", sha, url)
            else ReconciliationResult.Observed("UNPROVEN: current run status is ${run.status}; no verified advance from a known before-attempt is available.", sha, url)
        }
    }

    private data class Intent(val owner: String, val name: String, val repoId: Long, val accountLogin: String?, val branch: String?, val createBranchSha: String?, val desiredStar: Boolean?, val runId: Long?, val beforeAttempt: Long?, val workflowId: String?, val destinationOwner: String?, val forkName: String?)

    private fun parse(op: GithubToolOperation): Intent {
        require(op.name in supported && op.status in setOf("in_flight", "unknown", "accepted", "completed", "rejected"))
        op.sha?.let(::validSha)
        val snapshot = op.verificationSnapshot
        val encoded = snapshot["plan"] != null
        var accountLogin: String? = null
        val args: JsonObject
        val fullName: String
        val repoId: Long
        var branch: String? = null
        var branchSha: String? = null
        if (encoded) {
            require(snapshot.keys.all { it in setOf("stage", "plan", "plan_hash", "stage_draft", "before_attempt") })
            require(string(snapshot, "stage") == op.name)
            val plan = toolJson.decodeFromJsonElement<GithubToolPlan>(snapshot.getValue("plan"))
            val encodedPlan = toolJson.encodeToString(plan)
            require(encodedPlan.toByteArray(Charsets.UTF_8).size <= 60 * 1024)
            require(string(snapshot, "plan_hash") == PayloadHash.sha256(encodedPlan))
            require(plan.account.id == op.accountId && plan.run.runId == op.runId && plan.run.modelScope == op.modelScope && plan.resource == op.resource)
            val publishingStage = op.name in setOf("create_branch", "batch_commit")
            require(if (publishingStage) plan.tool == "publish_draft" && plan.phase == "publish" else plan.tool == op.name && plan.phase == "write")
            val repository = requireNotNull(plan.repository)
            fullName = repository.fullName; repoId = repository.id; args = plan.arguments
            accountLogin = repositorySegment(plan.account.login)
            branch = plan.branch?.also { BranchName.parse(it) }
            if (publishingStage) {
                val draft = toolJson.decodeFromJsonElement<GithubPreparedDraft>(snapshot.getValue("stage_draft"))
                val original = requireNotNull(plan.draft)
                require(toolJson.encodeToString(draft).toByteArray(Charsets.UTF_8).size <= 60 * 1024)
                require(plan.draftRevision == original.revision())
                require(draft.repoId == repoId && draft.repository == fullName && draft.branch == branch && draft.branch == original.branch && draft.baseSha == original.baseSha)
                branchSha = validSha(draft.baseSha)
            } else require(plan.draft == null && snapshot["stage_draft"] == null)
        } else {
            require(snapshot.keys.all { it in nativeFields.getValue(op.name) })
            fullName = requireNotNull(string(snapshot, "repository"))
            val resourceId = Regex("^repo:([1-9][0-9]*):").find(op.resource)?.groupValues?.get(1)?.toLongOrNull()
            repoId = number(snapshot, "repo_id") ?: requireNotNull(resourceId)
            if (resourceId != null) require(repoId == resourceId)
            args = snapshot
        }
        val parts = fullName.split('/')
        require(parts.size == 2 && repoId > 0)
        val owner = repositorySegment(parts[0]); val name = repositorySegment(parts[1])
        string(args, "repository")?.let { require(it == "selected" && encoded || it.equals(fullName, true)) }
        string(args, "base_branch")?.let { BranchName.parse(it) }
        string(args, "base_sha")?.let(::validSha)
        val argumentBranch = string(args, "branch")?.also { BranchName.parse(it) }
        require(branch == null || argumentBranch == null || branch == argumentBranch)
        branch = branch ?: argumentBranch
        if (encoded) {
            val argumentFields = if (op.name in setOf("create_branch", "batch_commit")) setOf("draft_id", "revision", "mode") else nativeFields.getValue(op.name) - setOf("repo_id", "destination_owner")
            require(args.keys.all { it in argumentFields })
        }
        val resourcePrefix = "repo:$repoId:"
        val forkName = string(args, "name")?.let(::repositorySegment)
        val destination = string(args, "destination_owner")?.let(::repositorySegment)
        var runId: Long? = null
        var workflowId: String? = null
        var desired: Boolean? = null
        when (op.name) {
            "fork_repository" -> {
                require(op.resource == "account:${op.accountId}:fork:${forkName ?: name}")
                boolean(args, "default_branch_only") // Validate if present; branch existence is read separately.
            }
            "star_repository" -> { require(op.resource == "${resourcePrefix}star"); desired = requireNotNull(boolean(args, "starred")) }
            "create_branch", "batch_commit", "sync_fork" -> {
                require(branch != null && op.resource == "${resourcePrefix}branch:$branch")
                if (op.name == "create_branch") branchSha = branchSha ?: validSha(requireNotNull(string(args, "base_sha")))
            }
            "rerun_action", "cancel_action" -> {
                runId = requireNotNull(number(args, "run_id")).also { require(it > 0) }
                require(op.resource == "${resourcePrefix}run:$runId")
                boolean(args, "failed_only")
            }
            "dispatch_workflow" -> {
                require(branch != null && op.resource == "${resourcePrefix}branch:$branch")
                val raw = args["workflow_id"] as? JsonPrimitive ?: error("Invalid workflow")
                workflowId = if (raw.isString) pathSegment(raw.content) else raw.long.also { require(it > 0) }.toString()
                args["inputs"]?.let { require(it is JsonObject && it.size <= 25 && it.values.all { value -> value is JsonPrimitive && value.isString }) }
            }
        }
        val rootAttempt = number(snapshot, "before_attempt")
        val argAttempt = number(args, "before_attempt")
        require(rootAttempt == null || argAttempt == null || rootAttempt == argAttempt)
        val before = (argAttempt ?: rootAttempt)?.also { require(it > 0) }
        return Intent(owner, name, repoId, accountLogin, branch, branchSha, desired, runId, before, workflowId, destination, forkName)
    }

    private fun string(objectValue: JsonObject, key: String): String? = objectValue[key]?.let { value ->
        if (value == JsonNull) null else requireNotNull(value as? JsonPrimitive).also { require(it.isString && it.content.isNotBlank() && it.content.length <= 1024) }.content
    }
    private fun number(objectValue: JsonObject, key: String): Long? = objectValue[key]?.let { value -> requireNotNull(value as? JsonPrimitive).also { require(!it.isString) }.long }
    private fun boolean(objectValue: JsonObject, key: String): Boolean? = objectValue[key]?.let { value -> requireNotNull(value as? JsonPrimitive).also { require(!it.isString) }.boolean }
    private fun matchesName(repo: GithubRepository, owner: String, name: String) = repo.name.equals(name, true) && repo.owner.login.equals(owner, true) && repo.fullName.equals("$owner/$name", true)
    private fun matches(repo: GithubRepository, id: Long, owner: String, name: String) = repo.id == id && matchesName(repo, owner, name)
    private fun repositoryUrl(repo: GithubRepository) = safeUrl(repo.htmlUrl, "/${repo.fullName}")
    private fun safeUrl(value: String?, path: String): String? {
        val url = value?.toHttpUrlOrNull() ?: return null
        return url.takeIf { it.isHttps && it.host == "github.com" && it.port == 443 && it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null && it.encodedPath.equals(path, true) }?.toString()
    }
    private fun refused(note: String) = ReconciliationResult.Refused(note)

    companion object {
        private val shaPattern = Regex("[0-9a-fA-F]{40}")
        private val supported = setOf("create_branch", "batch_commit", "sync_fork", "fork_repository", "star_repository", "cancel_action", "rerun_action", "dispatch_workflow")
        private val identityFields = setOf("repository", "repo_id")
        private val nativeFields = mapOf(
            "create_branch" to identityFields + setOf("branch", "base_branch", "base_sha"),
            "batch_commit" to identityFields + setOf("branch", "base_sha"),
            "sync_fork" to identityFields + "branch",
            "fork_repository" to identityFields + setOf("destination_owner", "name", "default_branch_only", "branch"),
            "star_repository" to identityFields + "starred",
            "cancel_action" to identityFields + setOf("run_id", "before_attempt"),
            "rerun_action" to identityFields + setOf("run_id", "before_attempt", "failed_only"),
            "dispatch_workflow" to identityFields + setOf("workflow_id", "branch", "inputs")
        )
        private val runStatuses = setOf("completed", "in_progress", "queued", "requested", "waiting", "pending")
        private val conclusions = setOf("action_required", "cancelled", "failure", "neutral", "skipped", "stale", "success", "timed_out", "startup_failure")
    }
}
