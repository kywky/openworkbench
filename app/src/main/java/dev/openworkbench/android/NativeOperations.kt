package dev.openworkbench.android

import dev.openworkbench.core.github.*
import dev.openworkbench.core.safety.BranchName
import dev.openworkbench.core.safety.RepositoryPath
import dev.openworkbench.core.tools.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import java.util.UUID

private val unresolvedStatuses = setOf("in_flight", "accepted", "unknown")
internal fun GithubToolOperation.unresolved(): Boolean = inFlight || status in unresolvedStatuses
internal fun GithubPreparedDraft.toApp() = DraftBundle(id, repoId, repository, branch, baseBranch, baseSha, createBranch, title, changes.map { DraftChange(it.path, it.before, it.after, it.beforeSha) }, createdAt, state, commitSha, pullRequestUrl, lastError)
internal fun DraftBundle.toCore() = GithubPreparedDraft(id, repoId, repository, branch, baseBranch, baseSha, createBranch, title, changes.map { GithubDraftChange(it.path, it.before, it.after, it.beforeSha) }, createdAt, state, commitSha, pullRequestUrl, lastError)

/** One durable resource reservation covers every internal HTTP step of the declared operation. */
internal suspend fun WorkbenchController.persistOperation(op: GithubToolOperation, createOnly: Boolean, expectedEpoch: Int? = null, expectedAccountId: Long? = null, updateUi: Boolean = true): Boolean {
    val result = compareStored({ saved ->
        val existing = saved.operations.firstOrNull { it.operationId == op.operationId }
        val scopeCurrent = (expectedEpoch == null || securityEpoch == expectedEpoch) && (expectedAccountId == null || state.value.account?.id == expectedAccountId)
        if (createOnly) existing == null && scopeCurrent && state.value.account?.id == op.accountId && saved.operations.none { it.resource == op.resource && it.unresolved() }
        else existing != null && existing.name == op.name && existing.resource == op.resource && existing.accountId == op.accountId && existing.runId == op.runId && existing.modelScope == op.modelScope && existing.verificationSnapshot == op.verificationSnapshot
    }) { saved ->
        val operations = listOf(op) + saved.operations.filterNot { it.operationId == op.operationId }
        val task = TaskRecord(id = op.operationId, title = op.name, resource = op.resource,
            status = when (op.status) { "in_flight" -> "running"; "completed" -> "completed"; "rejected" -> "failed"; else -> op.status },
            stage = op.name, detail = when (op.status) { "accepted" -> "GitHub 已接受请求，最终结果尚需核查；不会重发。"; "unknown" -> "结果未知，不能认定已撤销或未发生。只读核查后再决定。"; "completed" -> "GitHub 返回结果已确认。"; "rejected" -> "请求未完成或前置条件不满足；未强制覆盖。"; else -> "操作意图已加密记录。" },
            remoteWriteInFlight = op.inFlight, resultUrl = op.url, accountId = op.accountId, operationName = op.name, verification = op.verificationSnapshot, createdAt = op.createdAt)
        saved.copy(operations = operations, tasks = listOf(task) + saved.tasks.filterNot { it.id == task.id })
    }
    if (result && updateUi && (expectedEpoch == null || securityEpoch == expectedEpoch) && (expectedAccountId == null || state.value.account?.id == expectedAccountId)) update { current ->
        val repoId = current.detail.repository?.id
        val unknown = repoId != null && current.stored.operations.any { it.resource.startsWith("repo:$repoId:") && it.status == "unknown" }
        current.copy(detail = current.detail.copy(operationUnknown = unknown))
    }
    return result
}

internal data class NativeWrite<T>(val operation: GithubToolOperation, val result: GithubWriteResult<T>, val client: GithubClient)

private fun WorkbenchController.nativeScopeCurrent(expectedEpoch: Int, accountId: Long): Boolean =
    securityEpoch == expectedEpoch && state.value.account?.id == accountId

private suspend fun <T> WorkbenchController.remote(
    id: String, name: String, resource: String, repo: GithubRepository, verification: JsonObject,
    expectedEpoch: Int, frozenClient: GithubClient? = null,
    call: suspend (GithubClient) -> GithubWriteResult<T>,
    prepare: suspend (GithubClient, GithubRepository) -> JsonObject = { _, _ -> verification },
): NativeWrite<T> {
    awaitForeground()
    if (securityEpoch != expectedEpoch) throw UserFacingException("账号或配置已变化，请重新确认此操作。")
    val account = state.value.account ?: throw UserFacingException("请先连接 GitHub。")
    val client = frozenClient ?: githubClient(true)
    if (!nativeScopeCurrent(expectedEpoch, account.id)) throw UserFacingException("账号或配置已变化，请重新确认此操作。")
    val authenticated = withContext(Dispatchers.IO) { client.user().value }
    if (authenticated.id != account.id) throw UserFacingException("认证账号已变化，请重新确认此操作。")
    val lock = repoLocks.getOrPut(resource) { kotlinx.coroutines.sync.Mutex() }
    return lock.withLock {
        // Every operation uses the same frozen client/account/epoch for identity, reads, and POST.
        if (!nativeScopeCurrent(expectedEpoch, account.id)) throw UserFacingException("账号或配置已变化，请重新确认此操作。")
        val live = withContext(Dispatchers.IO) { client.repository(repo.owner.login, repo.name).value }
        if (live.id != repo.id) throw UserFacingException("仓库身份已变化，请重新打开并确认。")
        var snapshot: JsonObject
        try {
            snapshot = NativeOperationSnapshotPolicy.withRepoId(withContext(Dispatchers.IO) { prepare(client, live) }, live.id)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val rejected = GithubToolOperation(id, name, resource, account.id, id, "native-ui", "rejected", false, NativeOperationSnapshotPolicy.withRepoId(verification, live.id), System.currentTimeMillis(), lastError = "pre_dispatch_read_failed")
            withContext(NonCancellable) { persistOperation(rejected, true, expectedEpoch, account.id, updateUi = false) }
            throw UserFacingException("无法读取当前远端状态；没有发出请求。")
        }
        if (name in setOf("sync_fork", "dispatch_workflow")) {
            val branch = NativeOperationSnapshotPolicy.branch(snapshot)
                ?: throw UserFacingException("分支参数缺失，请重新确认此操作。")
            val baseSha = try {
                val ref = withContext(Dispatchers.IO) { client.ref(live.owner.login, live.name, branch).value }
                require(ref.ref == "refs/heads/$branch" && ref.target.type == "commit" && NativeOperationSnapshotPolicy.isCommitSha(ref.target.sha))
                ref.target.sha
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val rejected = GithubToolOperation(id, name, resource, account.id, id, "native-ui", "rejected", false, snapshot, System.currentTimeMillis(), lastError = "pre_dispatch_read_failed")
                withContext(NonCancellable) { persistOperation(rejected, true, expectedEpoch, account.id, updateUi = false) }
                throw UserFacingException("无法读取分支当前版本；没有发出请求。")
            }
            snapshot = NativeOperationSnapshotPolicy.withBaseSha(snapshot, baseSha)
        }
        val op = GithubToolOperation(id, name, resource, account.id, id, "native-ui", "in_flight", true, snapshot, System.currentTimeMillis())
        if (!nativeScopeCurrent(expectedEpoch, account.id) || !persistOperation(op, true, expectedEpoch, account.id)) throw UserFacingException("此资源已有未核查操作，或账本无法保存；没有发出新请求。")
        var dispatched = false
        try {
            if (!nativeScopeCurrent(expectedEpoch, account.id)) {
                persistOperation(op.copy(status = "rejected", inFlight = false, lastError = "stale_account"), false, updateUi = false)
                throw UserFacingException("配置已变化，请重新确认。")
            }
            if (name in setOf("sync_fork", "dispatch_workflow")) {
                val branch = NativeOperationSnapshotPolicy.branch(snapshot)!!
                val expectedSha = snapshot["base_sha"]!!.jsonPrimitive.content
                val finalSha = try {
                    val ref = withContext(Dispatchers.IO) { client.ref(live.owner.login, live.name, branch).value }
                    require(ref.ref == "refs/heads/$branch" && ref.target.type == "commit" && NativeOperationSnapshotPolicy.isCommitSha(ref.target.sha))
                    ref.target.sha
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    withContext(NonCancellable) { persistOperation(op.copy(status = "rejected", inFlight = false, lastError = "pre_dispatch_final_read_failed"), false, updateUi = false) }
                    throw UserFacingException("无法确认分支仍未变化；没有发出请求。")
                }
                if (!nativeScopeCurrent(expectedEpoch, account.id) || !finalSha.equals(expectedSha, true)) {
                    withContext(NonCancellable) { persistOperation(op.copy(status = "rejected", inFlight = false, lastError = if (securityEpoch != expectedEpoch) "stale_account" else "branch_changed_before_dispatch"), false, updateUi = false) }
                    throw UserFacingException("分支在确认后发生变化；没有发出请求。")
                }
            }
            dispatched = true
            val response = withContext(Dispatchers.IO) { call(client) }
            val value = when (response) { is GithubWriteResult.Completed -> response.value; is GithubWriteResult.Accepted -> response.value; else -> null }
            val status = when (response) { is GithubWriteResult.Completed -> "completed"; is GithubWriteResult.Accepted -> "accepted"; is GithubWriteResult.Unknown -> "unknown"; is GithubWriteResult.Rejected -> "rejected" }
            val metadata = when (response) { is GithubWriteResult.Completed -> response.metadata; is GithubWriteResult.Accepted -> response.metadata; is GithubWriteResult.Unknown -> response.error.metadata; is GithubWriteResult.Rejected -> response.error.metadata }
            val sha = when (value) { is GithubBatchCommit -> value.sha; is GithubRef -> value.target.sha; else -> (response as? GithubWriteResult.Unknown)?.attemptedSha ?: (response as? GithubWriteResult.Rejected)?.attemptedSha }
            val url = when (value) { is GithubRepository -> value.htmlUrl; is GithubBatchCommit -> value.commitUrl; is GithubPullRequest -> value.htmlUrl; else -> (response as? GithubWriteResult.Unknown)?.resourceUrl ?: (response as? GithubWriteResult.Rejected)?.resourceUrl }
            val finished = op.copy(status = status, inFlight = false, sha = sha, url = url, httpStatus = metadata?.status)
            if (!persistOperation(finished, false, expectedEpoch, account.id)) throw UserFacingException("请求已发出，但最终状态无法保存；请只读核查，不能重发。")
            if (nativeScopeCurrent(expectedEpoch, account.id)) update { current ->
                if (current.detail.repository?.id == repo.id) current.copy(detail = current.detail.copy(operationMessage = when (status) { "completed" -> "GitHub 操作结果已确认。"; "accepted" -> "请求已接受，最终运行状态待查。"; "unknown" -> "写入结果未知，请到任务页核查。"; else -> "操作未完成，检查权限或分支状态。" })) else current
            }
            NativeWrite(finished, response, client)
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { persistOperation(op.copy(status = if (dispatched) "unknown" else "rejected", inFlight = false, lastError = "cancelled_after_intent"), false, expectedEpoch, account.id, updateUi = false) }
            throw cancelled
        } catch (error: Exception) {
            withContext(NonCancellable) { persistOperation(op.copy(status = if (dispatched) "unknown" else "rejected", inFlight = false, lastError = "unproven_result"), false, expectedEpoch, account.id, updateUi = false) }
            throw error
        }
    }
}

fun WorkbenchController.toggleStar(repo: GithubRepository) {
    val epoch = securityEpoch; val id = "native-repo-${repo.id}-star-${UUID.randomUUID()}"
    val client = githubClient(true)
    val accountId = state.value.account?.id ?: return
    launch(id, replace = false) {

        val desired = !withContext(Dispatchers.IO) { client.isStarred(repo.owner.login, repo.name).value }
        val write = remote(id, "star_repository", "repo:${repo.id}:star", repo, buildJsonObject { put("repository", repo.fullName); put("repo_id", repo.id); put("starred", desired) }, epoch, frozenClient = client, call = { if (desired) it.star(repo.owner.login, repo.name) else it.unstar(repo.owner.login, repo.name) })
        if (!nativeScopeCurrent(epoch, accountId)) return@launch
        val observed = withContext(Dispatchers.IO) { write.client.isStarred(repo.owner.login, repo.name).value }
        if (!nativeScopeCurrent(epoch, accountId)) return@launch
        setStarStatus(repo.id, observed)
        if ((write.result is GithubWriteResult.Unknown || write.result is GithubWriteResult.Accepted) && observed == desired) persistOperation(write.operation.copy(status = "completed", inFlight = false, lastError = "verified_current_star_state"), false, updateUi = true)
        if (!nativeScopeCurrent(epoch, accountId)) return@launch
        notify(if (observed) "当前账号已 Star。" else "当前账号未 Star。")
        refreshLibrary()
    }
}

fun WorkbenchController.openFork(repo: GithubRepository) {
    if (state.value.account == null) { notify("请先连接 GitHub 再 Fork。"); navigate(AppPage.SETTINGS); return }
    if (repo.owner.id == state.value.account?.id) { notify("不能把自己的仓库 Fork 到同一账号。当前版本只支持个人账号目标。"); return }
    showDialog(WorkbenchDialog.Fork(repo, securityEpoch))
}
fun WorkbenchController.createFork(repo: GithubRepository, name: String, onlyDefault: Boolean, epoch: Int) {
    val account = state.value.account ?: run { notify("请先连接 GitHub。"); return }
    val id = "native-repo-${repo.id}-fork-${UUID.randomUUID()}"
    closeDialog()
    launch(id, long = true, replace = false) {
        val frozenAccountId = account.id
        val frozenLogin = account.login
        val frozenClient = githubClient(true)
        val snapshot = buildJsonObject { put("repository", repo.fullName); put("repo_id", repo.id); put("destination_owner", frozenLogin); put("name", name); put("default_branch_only", onlyDefault) }
        val write = remote(id, "fork_repository", "account:$frozenAccountId:fork:$name", repo, snapshot, epoch, frozenClient = frozenClient, call = { it.createFork(repo.owner.login, repo.name, frozenLogin, newName = name, defaultBranchOnly = onlyDefault) })
        if (write.result is GithubWriteResult.Rejected) { if (nativeScopeCurrent(epoch, frozenAccountId)) notify("Fork 未完成，可能是名称冲突、权限不足或仓库限制。"); return@launch }
        var ready: GithubForkReadiness = GithubForkReadiness.Pending("not_checked")
        for (attempt in 0 until 20) {
            if (attempt > 0) delay(3000)
            if (!nativeScopeCurrent(epoch, frozenAccountId)) return@launch
            ready = withContext(Dispatchers.IO) { write.client.verifyForkReady(frozenLogin, name, repo.owner.login, repo.name) }
            if (ready !is GithubForkReadiness.Pending) break
        }
        if (!nativeScopeCurrent(epoch, frozenAccountId)) return@launch
        val finalReady = ready
        when (finalReady) {
            is GithubForkReadiness.Ready -> {
                if (!persistOperation(write.operation.copy(status = "completed", inFlight = false, sha = finalReady.sha, url = finalReady.repository.htmlUrl), false, expectedEpoch = epoch, expectedAccountId = frozenAccountId)) throw UserFacingException("Fork 已创建，但最终状态无法保存；请只读核查。")
                if (!nativeScopeCurrent(epoch, frozenAccountId)) return@launch
                changeStored { saved ->
                    if (!nativeScopeCurrent(epoch, frozenAccountId)) saved
                    else {
                        val cached = CachedRepository(finalReady.repository, "我的 Fork")
                        saved.copy(cachedRepositories = (listOf(cached) + saved.cachedRepositories.filterNot { it.repository.id == finalReady.repository.id }).take(400))
                    }
                }
                if (!nativeScopeCurrent(epoch, frozenAccountId)) return@launch
                update { current -> if (nativeScopeCurrent(epoch, frozenAccountId)) current.copy(forkResultId = finalReady.repository.id) else current }
                notify("Fork 已实际可用；保持当前页面，可打开自己的 Fork 或交给 Agent。")
                refreshLibrary()
            }
            is GithubForkReadiness.Pending -> notify("Fork 尚未就绪，已保留任务记录；不会再次发送创建请求。")
            is GithubForkReadiness.Mismatch -> notify("目标仓库不是预期 Fork，未当作成功。")
            is GithubForkReadiness.Failed -> notify("Fork 的只读核查失败，创建结果仍需确认。")
        }
    }
}

private fun WorkbenchController.nativeIntent(
    title: String, repo: GithubRepository, name: String, resource: String, args: JsonObject,
    prepare: suspend (GithubClient, GithubRepository) -> JsonObject = { _, _ -> args },
    call: suspend (GithubClient) -> GithubWriteResult<*>,
) {
    val epoch = securityEpoch
    if (containsConfiguredCredential(args.toString())) { notify("操作参数包含本机凭据，不会提交到仓库或工作流。"); return }
    requestConfirmation(title, "账号：${state.value.account?.login ?: "未连接"}\n目标：${repo.fullName}\n操作：$name\n参数：$args\n只执行这次操作；不会强制推送或自动重试未知结果。") {
        val id = "native-repo-${repo.id}-$name-${UUID.randomUUID()}"
        launch(id, long = true, replace = false) {
            val frozenAccountId = state.value.account?.id ?: return@launch
            val result = remote(id, name, resource, repo, args, epoch, call = call, prepare = prepare)
            if (!nativeScopeCurrent(epoch, frozenAccountId)) return@launch
            if (result.result is GithubWriteResult.Completed) { notify("GitHub 已确认操作结果。"); openRepository((result.result.value as? GithubRepository) ?: repo) }
            else if (result.result is GithubWriteResult.Accepted) { notify("GitHub 已接受命令，运行是否完成需要查看实际状态。"); loadActions() }
            else notify("操作未确认完成，查看任务记录；不会自动重试。")
        }
    }
}
fun WorkbenchController.updateRepo(repo: GithubRepository, update: GithubRepositoryUpdate, epoch: Int) {
    if (epoch != securityEpoch) { notify("账号已变化，请重新打开设置。"); return }
    closeDialog()
    val args = buildJsonObject { put("repository", repo.fullName); update.name?.let { put("name", it) }; update.description?.let { put("description", it) }; update.homepage?.let { put("homepage", it) }; update.archived?.let { put("archived", it) }; update.visibility?.let { put("visibility", it.name.lowercase()) } }
    nativeIntent(if (update.visibility == GithubVisibility.PUBLIC) "确认公开仓库？请先检查代码及历史中的敏感信息。" else "确认修改仓库资料？", repo, "update_repo", "repo:${repo.id}:metadata", args) { it.updateRepository(repo.owner.login, repo.name, update) }
}
fun WorkbenchController.archive(repo: GithubRepository, value: Boolean) = updateRepo(repo, GithubRepositoryUpdate(archived = value), securityEpoch)
fun WorkbenchController.visibility(repo: GithubRepository) = updateRepo(repo, GithubRepositoryUpdate(visibility = if (repo.isPrivate) GithubVisibility.PUBLIC else GithubVisibility.PRIVATE), securityEpoch)
fun WorkbenchController.saveTopics(repo: GithubRepository, names: List<String>, epoch: Int) {
    if (epoch != securityEpoch) { notify("配置已变化，请重新确认。"); return }; closeDialog()
    nativeIntent("确认替换 Topics？", repo, "update_topics", "repo:${repo.id}:metadata", buildJsonObject { put("repository", repo.fullName); put("topics", JsonArray(names.map(::JsonPrimitive))) }) { it.updateTopics(repo.owner.login, repo.name, names) }
}
fun WorkbenchController.newBranch(repo: GithubRepository, base: String, branch: String, epoch: Int) {
    BranchName.parse(branch); closeDialog()
    if (epoch != securityEpoch) { notify("配置已变化，请重新确认。"); return }
    launch("branch-plan") {
        val sha = withContext(Dispatchers.IO) { githubClient(true).ref(repo.owner.login, repo.name, base).value.target.sha }
        nativeIntent("确认创建工作分支？", repo, "create_branch", "repo:${repo.id}:branch:$branch", buildJsonObject { put("repository", repo.fullName); put("branch", branch); put("base_branch", base); put("base_sha", sha) }) { it.createBranch(repo.owner.login, repo.name, branch, sha) }
    }
}
fun WorkbenchController.syncFork(repo: GithubRepository) {
    val branch = state.value.detail.selectedBranch ?: repo.defaultBranch
    nativeIntent("确认同步上游？", repo, "sync_fork", "repo:${repo.id}:branch:$branch", buildJsonObject { put("repository", repo.fullName); put("branch", branch) }) { it.mergeUpstream(repo.owner.login, repo.name, branch) }
}
fun WorkbenchController.compareUpstream(repo: GithubRepository) = launch("comparison") {
    val epoch = securityEpoch
    val head = state.value.detail.selectedBranch ?: repo.defaultBranch
    val initial = WorkbenchDialog.Comparison(repo, null, true)
    showDialog(initial)
    try {
        val live = withContext(Dispatchers.IO) { githubClient().repository(repo.owner.login, repo.name).value }
        val parent = live.parent ?: throw UserFacingException("这个仓库没有可读取的上游信息。")
        val comparison = withContext(Dispatchers.IO) { githubClient().compare(parent.owner.login, parent.name, "${parent.owner.login}:${parent.defaultBranch}", "${live.owner.login}:$head").value }
        if (epoch == securityEpoch && state.value.dialog === initial) showDialog(WorkbenchDialog.Comparison(live, comparison, false))
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (error: Exception) { if (epoch == securityEpoch && state.value.dialog === initial) showDialog(initial.copy(loading = false, error = WorkbenchController.friendly(error))) }
}
fun WorkbenchController.rerun(run: GithubWorkflowRun) {
    val repo = state.value.detail.repository ?: return
    val initial = buildJsonObject { put("repository", repo.fullName); put("run_id", run.id) }
    nativeIntent("确认重跑 Actions？", repo, "rerun_action", "repo:${repo.id}:run:${run.id}", initial,
        call = { it.rerun(repo.owner.login, repo.name, run.id) },
        prepare = { client, live ->
            val actual = withContext(Dispatchers.IO) { client.run(live.owner.login, live.name, run.id).value }
            val attempt = actual.runAttempt ?: throw UserFacingException("无法读取这次运行的实际 attempt；没有发出重跑请求。")
            require(actual.id == run.id && attempt > 0) { "Actions 运行身份无效；没有发出重跑请求。" }
            NativeOperationSnapshotPolicy.withBeforeAttempt(initial, attempt)
        })
}
fun WorkbenchController.cancelRun(run: GithubWorkflowRun) { val repo = state.value.detail.repository ?: return; nativeIntent("确认取消 Actions？", repo, "cancel_action", "repo:${repo.id}:run:${run.id}", buildJsonObject { put("repository", repo.fullName); put("run_id", run.id) }) { it.cancelRun(repo.owner.login, repo.name, run.id) } }
fun WorkbenchController.dispatch(repo: GithubRepository, workflow: GithubWorkflow, ref: String, inputs: Map<String, String>, epoch: Int) {
    if (epoch != securityEpoch) { notify("配置已变化，请重新确认。"); return }; closeDialog()
    nativeIntent("确认触发工作流？", repo, "dispatch_workflow", "repo:${repo.id}:branch:$ref", buildJsonObject { put("repository", repo.fullName); put("workflow_id", workflow.id); put("branch", ref); put("inputs", JsonObject(inputs.mapValues { JsonPrimitive(it.value) })) }) { it.dispatchWorkflow(repo.owner.login, repo.name, workflow.id.toString(), ref, inputs) }
}

fun WorkbenchController.saveManualDraft(repo: GithubRepository, file: RepositoryTextUi, base: String, after: String, targetBranch: String, createBranch: Boolean, title: String, epoch: Int) {
    closeDialog()
    launch("manual-draft-repo-${repo.id}") {
        if (epoch != securityEpoch) throw UserFacingException("配置已变化，请重新打开编辑器。")
        RepositoryPath.parse(file.path); BranchName.parse(targetBranch)
        ManualDraftPolicy.validate(file.text, after, title)
        if (file.binary || file.truncated || file.sha == null) throw UserFacingException("只能编辑完整、已读取 SHA 的 UTF-8 文件。")
        if (containsConfiguredCredential(after)) throw UserFacingException("改动含当前 App 凭据，不会保存为可提交草稿。")
        val client = githubClient(true)
        val baseSha = withContext(Dispatchers.IO) { client.ref(repo.owner.login, repo.name, base).value.target.sha }
        val live = withContext(Dispatchers.IO) { (client.contents(repo.owner.login, repo.name, file.path, baseSha).value as? GithubContents.File)?.entry }
        if (live == null || live.sha != file.sha || WorkbenchController.decodeText(live).text != file.text) throw UserFacingException("文件已经变化，请重新读取并编辑；未覆盖。")
        val draft = DraftBundle(repoId = repo.id, repository = repo.fullName, branch = targetBranch, baseBranch = base, baseSha = baseSha, createBranch = createBranch, title = title,
            changes = listOf(DraftChange(file.path, file.text, after, file.sha)), state = "prepared")
        changeStored { it.copy(drafts = listOf(draft) + it.drafts) }
        navigate(AppPage.ASSISTANT); notify("实际草稿已加密保存；尚未创建提交、推送或运行测试。")
    }
}
fun WorkbenchController.publishDraft(draft: DraftBundle, delivery: DraftDelivery) {
    val current = state.value.stored.drafts.firstOrNull { it.id == draft.id } ?: run { notify("草稿不存在。"); return }
    if (current.toCore().revision() != draft.toCore().revision()) { notify("草稿已变化，请重新审阅。"); return }
    agent.nativeTool("publish_draft", buildJsonObject { put("draft_id", current.id); put("revision", current.toCore().revision()); put("mode", delivery.name.lowercase()) })
}
internal fun WorkbenchController.containsConfiguredCredential(value: String): Boolean = CredentialTextPolicy.contains(value, configuredCredentialValues())
internal fun WorkbenchController.redactKnownCredentials(value: String): String = CredentialTextPolicy.redact(value, configuredCredentialValues())
