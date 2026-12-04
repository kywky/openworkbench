package dev.openworkbench.android

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.core.content.ContextCompat
import dev.openworkbench.core.agent.*
import dev.openworkbench.core.discovery.*
import dev.openworkbench.core.github.*
import dev.openworkbench.core.safety.PayloadHash
import dev.openworkbench.core.safety.RepositoryPath
import dev.openworkbench.core.tools.GithubToolOperation
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Dispatcher as HttpDispatcher

internal val appJson = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = true }

enum class AppPage { DISCOVER, REPOSITORIES, ASSISTANT, DETAIL, SETTINGS, TASKS }

sealed interface WorkbenchDialog {
    data class Fork(val repo: GithubRepository, val epoch: Int) : WorkbenchDialog
    data class Organize(val repo: GithubRepository) : WorkbenchDialog
    data class BatchOrganize(val ids: Set<Long>) : WorkbenchDialog
    data class RepositorySettings(val repo: GithubRepository, val epoch: Int) : WorkbenchDialog
    data class Topics(val repo: GithubRepository, val epoch: Int) : WorkbenchDialog
    data class NewBranch(val repo: GithubRepository, val baseBranch: String, val epoch: Int) : WorkbenchDialog
    data class EditFile(val repo: GithubRepository, val file: RepositoryTextUi, val branch: String, val epoch: Int) : WorkbenchDialog
    data class Dispatch(val repo: GithubRepository, val workflow: GithubWorkflow, val ref: String, val epoch: Int) : WorkbenchDialog
    data object Context : WorkbenchDialog
    data object LocalCleanup : WorkbenchDialog
    data object SearchFilters : WorkbenchDialog
    data class DeepSearchReview(val query: String, val filters: dev.openworkbench.core.discovery.SearchFilters, val epoch: Int) : WorkbenchDialog
    data class Comparison(val repo: GithubRepository, val value: GithubComparison?, val loading: Boolean, val error: String? = null) : WorkbenchDialog
    data class CommitDetail(val repo: GithubRepository, val sha: String, val value: GithubCommit? = null, val loading: Boolean = true, val error: String? = null) : WorkbenchDialog
    data class ActionJobs(val repo: GithubRepository, val run: GithubWorkflowRun, val jobs: List<GithubJob> = emptyList(), val loading: Boolean = true, val error: String? = null) : WorkbenchDialog
    data class ActionLog(val repo: GithubRepository, val jobId: Long, val jobName: String, val text: String? = null, val truncated: Boolean = false, val loading: Boolean = true, val error: String? = null) : WorkbenchDialog
    class Confirm(val title: String, val detail: String, val epoch: Int, val action: () -> Unit) : WorkbenchDialog
}

data class WorkbenchState(
    val ready: Boolean = false,
    val storageError: String? = null,
    val stored: StoredState = StoredState(),
    val account: GithubUser? = null,
    val hasGithubToken: Boolean = false,
    val hasModelKey: Boolean = false,
    val page: AppPage = AppPage.DISCOVER,
    val backPage: AppPage = AppPage.DISCOVER,
    val discovery: DiscoveryUiState = DiscoveryUiState(),
    val library: MyRepositoriesUiState = MyRepositoriesUiState(),
    val detail: RepositoryDetailUiState = RepositoryDetailUiState(),
    val activeKeys: Set<String> = emptySet(),
    val longKeys: Set<String> = emptySet(),
    val settingsSaving: Boolean = false,
    val settingsStatus: String? = null,
    val deviceCode: GithubDeviceCode? = null,
    val deviceStatus: String? = null,
    val dialog: WorkbenchDialog? = null,
    val notice: String? = null,
    val forkResultId: Long? = null,
    val foreground: Boolean = false,
    val runtimeKeys: Set<String> = emptySet(),
    /** In-memory partial assistant text only; never persisted to the encrypted store. */
    val streamingText: String? = null,
    val streamingOwnerId: String? = null,
    val streamingConversationId: String? = null,
)

/** Application-owned coordinator: configuration changes do not cancel a task or imply rollback. */
class WorkbenchController(val app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val store = EncryptedStore(app)
    private val mutable = MutableStateFlow(WorkbenchState())
    val state: StateFlow<WorkbenchState> = mutable.asStateFlow()
    private val stateMutex = Mutex()
    private val apiHttp = OkHttpClient.Builder()
        .dispatcher(HttpDispatcher().apply { maxRequests = 3; maxRequestsPerHost = 3 })
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS).retryOnConnectionFailure(false).build()
    internal var credentials = Credentials()
        private set
    private val epochCounter = AtomicInteger(0)
    val securityEpoch: Int get() = epochCounter.get()
    internal val jobs = mutableMapOf<String, Job>()
    internal val repoLocks = mutableMapOf<String, Mutex>()
    internal val agent: AgentBridge by lazy { AgentBridge(this) }
    val runtime by lazy { dev.openworkbench.android.runtime.LocalRuntimeManager(app) }
    private var owned = emptyList<GithubRepository>()
    private var starred = emptyList<GithubRepository>()
    private var starStates = emptyMap<Long, Boolean>()
    private val listRequests = DetailRequestGate()
    private data class ListPageCursor(val token: DetailRequestToken, val nextPage: Int)
    private var ownedNext: ListPageCursor? = null
    private var starredNext: ListPageCursor? = null
    private var discoverNext: ListPageCursor? = null
    private var ownedLoaded = false
    private var starredLoaded = false
    private var discoveryQueries = emptyList<String>()
    private var isSearch = false
    private var recommendations = emptyList<Recommendation>()
    private val detailRequests = DetailRequestGate()
    private data class DetailPageCursor(val token: DetailRequestToken, val nextPage: Int)
    private var branchNext: DetailPageCursor? = null
    private var commitNext: DetailPageCursor? = null
    private var runNext: DetailPageCursor? = null

    init {
        scope.launch {
            try {
                val migrated = AssistantStatePolicy.migrate(store.loadState(), store.loadCredentials())
                val saved = migrated.state
                credentials = migrated.credentials
                val recovered = AssistantRunLifecycle.recover(saved)
                store.saveConfiguration(recovered, credentials)
                apiHttp.dispatcher.maxRequests = recovered.preferences.maxParallelReads.coerceIn(1, 4)
                apiHttp.dispatcher.maxRequestsPerHost = apiHttp.dispatcher.maxRequests
                mutable.update { it.copy(ready = true, stored = recovered, hasGithubToken = credentials.githubToken.isNotBlank(), hasModelKey = credentials.modelApiKey.isNotBlank()) }
                refreshDiscoveryCache()
                if (credentials.githubToken.isNotBlank()) refreshAccount()
                refreshDiscovery()
            } catch (error: Exception) {
                mutable.update { it.copy(storageError = friendly(error), notice = "本机数据读取失败，旧数据没有被清空或覆盖。") }
            }
        }
    }

    fun notify(message: String) { mutable.update { it.copy(notice = message) } }
    fun clearNotice() { mutable.update { it.copy(notice = null) } }
    fun update(transform: (WorkbenchState) -> WorkbenchState) { mutable.update(transform) }
    fun navigate(page: AppPage) { mutable.update { it.copy(page = page, dialog = null) }; if (page == AppPage.REPOSITORIES && owned.isEmpty()) refreshLibrary() }
    fun showDialog(dialog: WorkbenchDialog) { mutable.update { it.copy(dialog = dialog) } }
    fun closeDialog() { mutable.update { it.copy(dialog = null) } }
    fun back() { mutable.update { it.copy(page = if (it.page == AppPage.DETAIL) it.backPage else AppPage.DISCOVER, dialog = null) } }
    fun setForeground(value: Boolean) { mutable.update { it.copy(foreground = value) }; if (!value && !state.value.stored.preferences.continueInBackground && state.value.runtimeKeys.isNotEmpty()) cancelRuntimeTasks() }
    suspend fun awaitForeground() { state.first { it.foreground || it.stored.preferences.continueInBackground } }

    internal fun launch(key: String, long: Boolean = false, replace: Boolean = true, block: suspend CoroutineScope.() -> Unit) {
        if (!state.value.ready) { notify(state.value.storageError ?: "正在读取本机数据。"); return }
        if (jobs[key]?.isActive == true) { if (!replace) { notify("此操作正在执行，请等待。"); return }; jobs[key]?.cancel() }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            mutable.update { it.copy(activeKeys = it.activeKeys + key, longKeys = if (long) it.longKeys + key else it.longKeys) }
            if (long && state.value.stored.preferences.continueInBackground) startTaskService()
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { notify(friendly(error)) }
            finally {
                if (jobs[key] === coroutineContext.job) {
                    jobs.remove(key)
                    mutable.update { it.copy(activeKeys = it.activeKeys - key, longKeys = it.longKeys - key) }
                }
            }
        }
        jobs[key] = job
        job.start()
    }

    private fun startTaskService() {
        try { ContextCompat.startForegroundService(app, Intent(app, TaskService::class.java)) }
        catch (_: Exception) { notify("系统未允许后台服务，当前任务仍可前台执行；中断后会保留状态。") }
    }

    suspend fun changeStored(transform: (StoredState) -> StoredState): StoredState = withContext(NonCancellable) {
        stateMutex.withLock {
            check(state.value.ready) { "Storage not initialized" }
            val next = transform(state.value.stored)
            store.saveState(next)
            mutable.update { it.copy(stored = next) }
            next
        }
    }

    internal suspend fun compareStored(test: (StoredState) -> Boolean, transform: (StoredState) -> StoredState): Boolean = withContext(NonCancellable) {
        stateMutex.withLock {
            if (!state.value.ready || !test(state.value.stored)) return@withLock false
            val next = transform(state.value.stored)
            store.saveState(next)
            mutable.update { it.copy(stored = next) }
            true
        }
    }

    fun modelScope(preferences: AppPreferences = state.value.stored.preferences): String = PayloadHash.sha256(preferences.modelBaseUrl.trimEnd('/') + "\n" + preferences.model + "\n" + credentials.modelProfileId)
    fun githubClient(requireAccount: Boolean = false): GithubClient {
        if (requireAccount && state.value.account == null) throw UserFacingException("请先在设置连接 GitHub，并确认令牌权限。")
        val snapshot = if (state.value.account != null || requireAccount) credentials.githubToken else ""
        return GithubClient({ snapshot }, http = apiHttp)
    }
    internal fun modelConfig(): OpenAiConfig {
        val saved = state.value.stored
        val choice = saved.conversations.firstOrNull { it.id == saved.activeConversationId }?.selection
        val resolved = AssistantStatePolicy.resolve(saved, choice) ?: throw UserFacingException("请先为当前对话选择一个模型。")
        val secret = credentials.channelCredentials[resolved.first.id] ?: throw UserFacingException("请在渠道管理中填写此渠道的 API Key。")
        if (secret.apiKey.isBlank()) throw UserFacingException("此渠道尚未配置密钥，不会借用其他渠道的 Key。")
        if (secret.profileId.isBlank()) throw UserFacingException("旧版密钥尚未绑定地址，请在此渠道重新填写并保存 Key。")
        return OpenAiConfig(resolved.first.baseUrl, secret.apiKey, resolved.second.id,
            reasoning = AssistantStatePolicy.reasoning(resolved.second, choice?.reasoning.orEmpty()))
    }

    internal fun modelClient(config: OpenAiConfig): StreamingChatClient {
        val saved = state.value.stored
        val choice = saved.conversations.firstOrNull { it.id == saved.activeConversationId }?.selection
        val channel = AssistantStatePolicy.resolve(saved, choice)?.first ?: throw UserFacingException("当前渠道已失效，请重新选择模型。")
        return ModelClientFactory.create(config, channel.apiProtocol)
    }

    internal suspend fun commitAssistant(transform: (StoredState, Credentials) -> AssistantSnapshot): AssistantSnapshot = withContext(NonCancellable) {
        stateMutex.withLock {
            check(state.value.ready)
            val transformed = transform(state.value.stored, credentials)
            val next = AssistantStatePolicy.project(transformed.state, transformed.credentials)
            store.saveConfiguration(next.state, next.credentials)
            credentials = next.credentials
            mutable.update { it.copy(stored = next.state, hasModelKey = next.credentials.modelApiKey.isNotBlank()) }
            next
        }
    }

    internal fun configuredCredentialValues(): List<String> =
        (listOf(credentials.githubToken, credentials.modelApiKey) + credentials.channelCredentials.values.map { it.apiKey }).filter(String::isNotBlank).distinct()

    fun repository(id: Long): GithubRepository? = state.value.stored.cachedRepositories.firstOrNull { it.repository.id == id }?.repository
    fun selectedRepository(): GithubRepository? = state.value.stored.selectedRepoId?.let(::repository)

    suspend fun cacheRepositories(repos: List<GithubRepository>, reason: String = "") {
        if (repos.isEmpty()) return
        changeStored { saved ->
            val updated = repos.map { CachedRepository(it, reason) }
            val ids = repos.map { it.id }.toSet()
            saved.copy(cachedRepositories = (updated + saved.cachedRepositories.filterNot { it.repository.id in ids }).take(400))
        }
    }

    internal suspend fun invalidateSecurity(clearGrants: Boolean = true): Int {
        val invalidatedEpoch = epochCounter.incrementAndGet()
        listRequests.invalidateAll()
        val invalidatedRuns = agent.activeRunIds()
        agent.invalidate()
        changeStored { AssistantRunLifecycle.invalidateWaiting(it, invalidatedRuns).copy(
            privateAuthorizations = if (clearGrants) emptyList() else it.privateAuthorizations) }
        mutable.update { it.copy(dialog = null) }
        return invalidatedEpoch
    }

    private suspend fun commitGithub(token: String, user: GithubUser?) = withContext(NonCancellable) {
        stateMutex.withLock {
            val nextCredentials = credentials.copy(githubToken = token)
            val nextState = state.value.stored.copy(accountId = user?.id)
            store.saveConfiguration(nextState, nextCredentials)
            credentials = nextCredentials
            mutable.update { it.copy(stored = nextState, account = user, hasGithubToken = token.isNotBlank()) }
        }
    }

    fun savePreferences(preferences: AppPreferences, newKey: String?): Unit = launch("settings", replace = false) {
        mutable.update { it.copy(settingsSaving = true, settingsStatus = null) }
        try {
            require(newKey.isNullOrBlank()) { "请在渠道管理中修改模型密钥。" }
            require(preferences.githubOauthClientId.length <= 256 && preferences.githubOauthClientId.none(Char::isISOControl))
            val cleaned = preferences.copy(interests = preferences.interests.map { it.trim().lowercase() }.filter { it.matches(Regex("[a-z0-9][a-z0-9-]{0,49}")) }.distinct().take(20), maxParallelReads = preferences.maxParallelReads.coerceIn(1, 4), maxParallelBuilds = preferences.maxParallelBuilds.coerceIn(1, 2))
            commitAssistant { saved, keys -> AssistantSnapshot(saved.copy(preferences = cleaned.copy(
                modelBaseUrl = saved.preferences.modelBaseUrl, model = saved.preferences.model, toolsEnabled = saved.preferences.toolsEnabled)), keys) }
            apiHttp.dispatcher.maxRequests = cleaned.maxParallelReads
            apiHttp.dispatcher.maxRequestsPerHost = cleaned.maxParallelReads
            mutable.update { it.copy(settingsStatus = "本分区已加密保存，没有修改其他渠道或调用模型。") }
        } finally { mutable.update { it.copy(settingsSaving = false) } }
    }

    fun connectToken(token: String) = launch("settings", replace = false) {
        cancelDeviceLogin()
        mutable.update { it.copy(settingsSaving = true, settingsStatus = null) }
        try {
            val value = token.trim()
            require(value.isNotBlank() && value.length <= 16384 && value.none { it.isISOControl() })
            val verified = withContext(Dispatchers.IO) { GithubClient({ value }).user().value }
            invalidateSecurity()
            clearPrivateRepositoryCache()
            currentCoroutineContext().ensureActive()
            commitGithub(value, verified)
            owned = emptyList(); starred = emptyList(); starStates = emptyMap()
            ownedNext = null; starredNext = null; ownedLoaded = false; starredLoaded = false
            mutable.update { it.copy(account = verified, hasGithubToken = true, settingsStatus = "已连接 ${verified.login}；具体写权限由 GitHub 接口校验。") }
            refreshLibrary(); refreshDiscovery()
        } finally { mutable.update { it.copy(settingsSaving = false) } }
    }

    private suspend fun refreshAccount() {
        try {
            val token = credentials.githubToken
            var expectedEpoch = securityEpoch
            val user = withContext(Dispatchers.IO) { GithubClient({ token }).user().value }
            if (expectedEpoch != securityEpoch || credentials.githubToken != token) return
            if (state.value.stored.accountId != null && state.value.stored.accountId != user.id) {
                expectedEpoch = invalidateSecurity()
                clearPrivateRepositoryCache()
            }
            val applied = withContext(NonCancellable) {
                stateMutex.withLock {
                    if (expectedEpoch != securityEpoch || credentials.githubToken != token) false else {
                        val next = state.value.stored.copy(accountId = user.id)
                        store.saveConfiguration(next, credentials)
                        mutable.update { it.copy(stored = next, account = user) }
                        true
                    }
                }
            }
            if (!applied) return
            refreshLibrary()
        } catch (error: Exception) { notify("GitHub 凭据验证未完成：${friendly(error)}；公开发现与普通模型聊天仍可使用。") }
    }

    fun deviceLogin(includePrivate: Boolean, includeWorkflow: Boolean) = launch("device-login", long = true, replace = false) {
        val clientId = state.value.stored.preferences.githubOauthClientId
        if (clientId.isBlank()) throw UserFacingException("开发版需填写自己注册且启用 Device Flow 的 OAuth App client ID，也可使用 Token 接入。")
        val auth = GithubDeviceAuth(clientId)
        val scopes = buildSet { add("read:user"); add(if (includePrivate) "repo" else "public_repo"); if (includeWorkflow) add("workflow") }
        val code = withContext(Dispatchers.IO) { auth.requestCode(scopes).value }
        mutable.update { it.copy(deviceCode = code, deviceStatus = "请打开 GitHub 官方授权页，输入显示的用户代码。") }
        try {
            when (val result = auth.poll(code) { event -> mutable.update { it.copy(deviceStatus = if (event is GithubDevicePollEvent.SlowDown) "GitHub 要求放慢轮询，继续等待授权。" else "等待你在 GitHub 确认授权。") } }) {
                is GithubDevicePollResult.Authorized -> {
                    val token = result.token.accessToken
                    val verified = withContext(Dispatchers.IO) { GithubClient({ token }).user().value }
                    invalidateSecurity()
                    currentCoroutineContext().ensureActive()
                    commitGithub(token, verified)
                    owned = emptyList(); starred = emptyList(); starStates = emptyMap()
            ownedNext = null; starredNext = null; ownedLoaded = false; starredLoaded = false
                    mutable.update { it.copy(account = verified, hasGithubToken = true, deviceCode = null, deviceStatus = "GitHub 授权已完成。") }
                    refreshLibrary(); refreshDiscovery()
                }
                GithubDevicePollResult.Denied -> mutable.update { it.copy(deviceStatus = "GitHub 授权被拒绝。", deviceCode = null) }
                GithubDevicePollResult.Expired -> mutable.update { it.copy(deviceStatus = "授权代码已过期，请重新发起。", deviceCode = null) }
                is GithubDevicePollResult.Failed -> throw GithubApiException(result.error)
            }
        } catch (cancelled: CancellationException) { mutable.update { it.copy(deviceCode = null, deviceStatus = "已停止轮询；如已在 GitHub 授权，可到 GitHub 设置撤销。") }; throw cancelled }
    }
    fun cancelDeviceLogin() { jobs["device-login"]?.cancel() }
    fun disconnectGithub() = launch("settings", replace = false) {
        cancelDeviceLogin()
        invalidateSecurity()
        clearPrivateRepositoryCache()
        commitGithub("", null)
        owned = emptyList(); starred = emptyList(); starStates = emptyMap()
        ownedNext = null; starredNext = null; ownedLoaded = false; starredLoaded = false
        mutable.update { it.copy(account = null, hasGithubToken = false, library = MyRepositoriesUiState(load = RepositoryLoadUi(error = "请连接 GitHub。")), settingsStatus = "已移除本机 GitHub 令牌；不会替你撤销服务器端授权。") }
    }
    fun clearModelKey() {
        currentModelSelection()?.channelId?.let(::clearChannelKey) ?: notify("当前对话没有选择渠道。")
    }
    fun revokePrivate(repoId: Long) = launch("private-grant-$repoId") {
        invalidateSecurity(clearGrants = false)
        changeStored { it.copy(privateAuthorizations = it.privateAuthorizations.filterNot { g -> g.repoId == repoId }) }
        notify("已撤销后续模型访问；不会撤回已经发送给服务商的数据。")
    }
    fun testModel() = launch("model-test", long = true, replace = false) {
        val epoch = securityEpoch
        val config = modelConfig()
        val client = modelClient(config)
        val turn = withContext(Dispatchers.IO) { client.complete(CompletionRequest(listOf(ChatMessage.user("请只回复 OK。")))) }
        if (epoch != securityEpoch) return@launch
        mutable.update { it.copy(settingsStatus = "收到真实模型回复；工具调用能力未在此次测试中验证。" + (turn.usage?.let { usage -> " 本次返回用量：${usage.totalTokens} tokens。" } ?: " 服务没有返回用量。")) }
    }

    private fun card(repo: GithubRepository, reason: String = "", channel: DiscoveryChannel? = null) = RepositoryCardUi(repo, reason, starStates[repo.id], state.value.stored.decorations[repo.id.toString()] ?: RepoDecoration(), channel, state.value.activeKeys.any { it.contains("repo-${repo.id}") })
    private fun refreshDiscoveryCache() {
        val cached = state.value.stored.cachedRepositories.filter { !it.repository.isPrivate && !it.repository.archived }
        if (cached.isNotEmpty()) {
            recommendations = DiscoveryEngine.rank(cached.map { it.repository }, DiscoveryEngine.profile(state.value.stored.preferences.interests, emptyList()), dismissed())
            mutable.update { it.copy(discovery = it.discovery.copy(items = recommendations.map { r -> card(r.repository, r.reason, r.channel) }, load = RepositoryLoadUi(fromCache = true, fetchedAtLabel = timeLabel(cached.minOf { r -> r.fetchedAt })))) }
        }
    }
    private fun dismissed() = state.value.stored.decorations.filterValues { it.dismissed }.keys.mapNotNull { it.toLongOrNull() }.toSet()
    private fun listMatches(token: DetailRequestToken, accountId: Long? = null, ref: String = ""): Boolean =
        listRequests.isCurrent(token) && securityEpoch == token.securityEpoch && (accountId == null || state.value.account?.id == accountId) && token.ref == ref

    private suspend fun clearPrivateRepositoryCache() = withContext(NonCancellable) {
        stateMutex.withLock {
            val saved = state.value.stored
            val next = saved.copy(cachedRepositories = saved.cachedRepositories.filterNot { it.repository.isPrivate })
            if (next != saved) {
                store.saveState(next)
                mutable.update { it.copy(stored = next) }
            }
        }
    }

    private suspend fun cacheListIfCurrent(token: DetailRequestToken, repos: List<GithubRepository>, reason: String, accountId: Long? = null, allowPrivate: Boolean = false): Boolean = withContext(NonCancellable) {
        stateMutex.withLock {
            if (!listMatches(token, accountId, token.ref)) return@withLock false
            val cacheable = repos.filter { allowPrivate || !it.isPrivate }
            if (cacheable.isEmpty()) return@withLock true
            val saved = state.value.stored
            val ids = cacheable.map { it.id }.toSet()
            val next = saved.copy(cachedRepositories = (cacheable.map { CachedRepository(it, reason) } + saved.cachedRepositories.filterNot { it.repository.id in ids }).take(400))
            store.saveState(next)
            mutable.update { it.copy(stored = next) }
            true
        }
    }

    private fun updateDiscoveryIfCurrent(token: DetailRequestToken, transform: (DiscoveryUiState) -> DiscoveryUiState) {
        mutable.update { current -> if (listMatches(token, ref = token.ref)) current.copy(discovery = transform(current.discovery)) else current }
    }

    fun setQuery(value: String) { discoverNext = null; listRequests.invalidate("discovery"); mutable.update { it.copy(discovery = it.discovery.copy(query = value, load = it.discovery.load.copy(loading = false, loadingMore = false, hasMore = false))) } }
    fun setFilters(value: SearchFilters) { discoverNext = null; listRequests.invalidate("discovery"); mutable.update { it.copy(discovery = it.discovery.copy(filters = value, load = it.discovery.load.copy(loading = false, loadingMore = false, hasMore = false))) } }
    fun setChannel(value: DiscoveryChannel) { mutable.update { it.copy(discovery = it.discovery.copy(channel = value)) } }
    fun refreshDiscovery(search: Boolean = isSearch, more: Boolean = false) = launch("discovery") {
        awaitForeground()
        isSearch = search
        val snapshot = state.value.discovery
        val cursor = if (more) discoverNext else null
        if (more && (cursor == null || cursor.nextPage <= 0 || !listMatches(cursor.token, ref = cursor.token.ref))) return@launch
        val page = cursor?.nextPage ?: 1
        val query = if (search) snapshot.filters.query(snapshot.query) else ""
        val queries = if (search) listOf(query) else DiscoveryEngine.feedQueries(state.value.stored.preferences.interests)
        val requestRef = "$search|$query|${snapshot.filters.sort.wireValue}"
        val token = cursor?.token ?: listRequests.begin("discovery", 0L, requestRef, securityEpoch)
        if (!listMatches(token, ref = requestRef)) return@launch
        updateDiscoveryIfCurrent(token) { it.copy(load = it.load.copy(loading = !more, loadingMore = more, error = null)) }
        try {
            val client = githubClient()
            val pages = withContext(Dispatchers.IO) { queries.map { client.searchRepos(it, PageRequest(page, 30), if (search) snapshot.filters.sort.wireValue else "updated", "desc") } }
            val repos = pages.flatMap { it.items }.filterNot { it.isPrivate }
            if (!listMatches(token, ref = requestRef)) return@launch
            if (!cacheListIfCurrent(token, repos, "公开检索")) return@launch
            discoverNext = pages.mapNotNull { it.nextPage }.minOrNull()?.let { ListPageCursor(token, it) }
            val profile = DiscoveryEngine.profile(state.value.stored.preferences.interests, starred + owned.filter { it.fork })
            recommendations = DiscoveryEngine.rank((if (more) recommendations.map { it.repository } else emptyList()) + repos, profile, dismissed())
            val items = recommendations.map { card(it.repository, if (search) "匹配检索条件 · ${it.reason}" else it.reason, if (search) null else it.channel) }
            updateDiscoveryIfCurrent(token) { it.copy(items = items, load = RepositoryLoadUi(hasMore = discoverNext != null, fetchedAtLabel = timeLabel(System.currentTimeMillis()), pageLabel = "第 $page 页 · ${items.size} 个已加载项目", incompleteResults = pages.any { p -> p.incompleteResults })) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { updateDiscoveryIfCurrent(token) { it.copy(load = it.load.copy(loading = false, loadingMore = false, error = friendly(error))) } }
    }
    fun search() = refreshDiscovery(search = true)
    fun loadMoreDiscovery() = refreshDiscovery(search = isSearch, more = true)
    fun deepSearch() {
        val current = state.value.discovery
        showDialog(WorkbenchDialog.DeepSearchReview(current.query, current.filters, securityEpoch))
    }

    fun setCollection(value: RepositoryCollection) {
        val changed = state.value.library.collection != value
        if (changed) {
            listRequests.invalidate("library")
            if (value == RepositoryCollection.STARRED) starredNext = null else ownedNext = null
        }
        mutable.update { it.copy(library = it.library.copy(collection = value, selectedIds = emptySet(), selectionMode = false)) }
        publishLibrary()
        if (changed || (value == RepositoryCollection.OWNED && !ownedLoaded) || (value == RepositoryCollection.STARRED && !starredLoaded) || (value == RepositoryCollection.FORKS && !ownedLoaded)) refreshLibrary()
    }
    fun setLibraryQuery(value: String) { mutable.update { it.copy(library = it.library.copy(query = value)) } }
    fun setGroup(value: String?) { mutable.update { it.copy(library = it.library.copy(selectedGroup = value)) } }
    fun setPinnedOnly(value: Boolean) { mutable.update { it.copy(library = it.library.copy(pinnedOnly = value)) } }
    fun setNotesOnly(value: Boolean) { mutable.update { it.copy(library = it.library.copy(notesOnly = value)) } }
    private fun publishLibrary(load: RepositoryLoadUi = state.value.library.load) {
        val mode = state.value.library.collection
        val repos = when (mode) { RepositoryCollection.OWNED -> owned.filterNot { it.fork }; RepositoryCollection.FORKS -> owned.filter { it.fork }; RepositoryCollection.STARRED -> starred }
        val next = if (mode == RepositoryCollection.STARRED) starredNext else ownedNext
        mutable.update { it.copy(library = it.library.copy(items = repos.map { r -> card(r) }, groups = it.stored.decorations.values.map { d -> d.group }.filter { g -> g.isNotBlank() }.distinct().sorted(), load = load.copy(hasMore = next != null))) }
    }
    fun refreshLibrary(more: Boolean = false) = launch("library") {
        val account = state.value.account ?: run { publishLibrary(RepositoryLoadUi(error = "请先连接 GitHub；不会展示其他账号的缓存私有仓库。")); return@launch }
        awaitForeground()
        val mode = state.value.library.collection
        val cursor = if (more) (if (mode == RepositoryCollection.STARRED) starredNext else ownedNext) else null
        if (more && (cursor == null || cursor.nextPage <= 0 || !listMatches(cursor.token, account.id, cursor.token.ref))) return@launch
        val token = cursor?.token ?: listRequests.begin("library", account.id, mode.name, securityEpoch)
        if (!listMatches(token, account.id, mode.name)) return@launch
        publishLibrary(state.value.library.load.copy(loading = !more, loadingMore = more, error = null))
        try {
            val client = githubClient(true)
            if (!more || mode != RepositoryCollection.STARRED) {
                val ownedCursor = if (more) ownedNext else null
                val page = ownedCursor?.nextPage ?: 1
                if (more && mode != RepositoryCollection.STARRED && ownedCursor == null) return@launch
                val response = withContext(Dispatchers.IO) { client.ownedRepos(PageRequest(page, 50)) }
                if (!listMatches(token, account.id, mode.name)) return@launch
                owned = ((if (more) owned else emptyList()) + response.items).distinctBy { it.id }; ownedNext = response.nextPage?.let { ListPageCursor(token, it) }; ownedLoaded = true
                if (!cacheListIfCurrent(token, response.items, "个人仓库", account.id, allowPrivate = true)) return@launch
            }
            if (!more || mode == RepositoryCollection.STARRED) {
                val starredCursor = if (more) starredNext else null
                val page = starredCursor?.nextPage ?: 1
                if (more && mode == RepositoryCollection.STARRED && starredCursor == null) return@launch
                val response = withContext(Dispatchers.IO) { client.starredRepos(PageRequest(page, 50)) }
                if (!listMatches(token, account.id, mode.name)) return@launch
                starred = ((if (more) starred else emptyList()) + response.items).distinctBy { it.id }; starredNext = response.nextPage?.let { ListPageCursor(token, it) }; starredLoaded = true
                starStates = starStates + response.items.associate { it.id to true }
                if (!cacheListIfCurrent(token, response.items, "已 Star", account.id, allowPrivate = true)) return@launch
            }
            if (!listMatches(token, account.id, mode.name)) return@launch
            if (!isSearch) {
                val profile = DiscoveryEngine.profile(state.value.stored.preferences.interests, starred + owned.filter { it.fork })
                recommendations = DiscoveryEngine.rank(recommendations.map { it.repository }, profile, dismissed())
                if (!listMatches(token, account.id, mode.name)) return@launch
                mutable.update { current ->
                    if (listMatches(token, account.id, mode.name)) current.copy(discovery = current.discovery.copy(items = recommendations.map { r -> card(r.repository, r.reason, r.channel) })) else current
                }
            }
            publishLibrary(RepositoryLoadUi(fetchedAtLabel = timeLabel(System.currentTimeMillis()), pageLabel = "仅显示已加载页面，支持继续加载"))
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { if (listMatches(token, account.id, mode.name)) publishLibrary(state.value.library.load.copy(loading = false, loadingMore = false, error = friendly(error))) }
    }

    fun selectionMode(value: Boolean) { mutable.update { it.copy(library = it.library.copy(selectionMode = value, selectedIds = if (value) it.library.selectedIds else emptySet())) } }
    fun selectForBatch(id: Long, value: Boolean) {
        if (state.value.library.items.none { it.repository.id == id }) return
        mutable.update { it.copy(library = it.library.copy(selectedIds = if (value) it.library.selectedIds + id else it.library.selectedIds - id)) }
    }
    fun batchOrganize(ids: Set<Long>, group: String?, note: String?, pinned: Boolean?) = launch("batch-organize") {
        val known = (state.value.library.items.map { it.repository.id } + state.value.stored.cachedRepositories.map { it.repository.id }).toSet()
        changeStored { saved -> saved.copy(decorations = BatchOrganizePolicy.apply(saved.decorations, ids, known, group, note, pinned)) }
        closeDialog(); selectionMode(false); publishLibrary(); repaintCards()
        notify("已实际整理 ${ids.size} 个本地仓库条目；未修改 GitHub 数据。")
    }

    fun organize(repo: GithubRepository, group: String, note: String, pinned: Boolean) = launch("organize-${repo.id}") {
        require(group.length <= 100 && note.length <= 4000)
        changeStored { saved -> saved.copy(decorations = saved.decorations + (repo.id.toString() to (saved.decorations[repo.id.toString()] ?: RepoDecoration()).copy(group = group.trim(), note = note, pinned = pinned))) }
        closeDialog(); publishLibrary(); repaintCards()
    }
    fun pin(repo: GithubRepository, value: Boolean) { val d = state.value.stored.decorations[repo.id.toString()] ?: RepoDecoration(); organize(repo, d.group, d.note, value) }
    fun dismiss(repo: GithubRepository) = launch("dismiss-${repo.id}") {
        changeStored { it.copy(decorations = it.decorations + (repo.id.toString() to (it.decorations[repo.id.toString()] ?: RepoDecoration()).copy(dismissed = true))) }
        recommendations = recommendations.filterNot { it.repository.id == repo.id }; repaintCards()
    }
    private fun repaintCards() { mutable.update { it.copy(discovery = it.discovery.copy(items = it.discovery.items.filterNot { c -> c.repository.id in dismissed() }.map { c -> card(c.repository, c.reason, c.channel) })) }; publishLibrary() }
    fun setContext(repo: GithubRepository?) {
        val id = state.value.stored.activeConversationId
        val generation = state.value.stored.conversations.firstOrNull { it.id == id }?.generation ?: return
        launch("context") {
            repo?.let { cacheRepositories(listOf(it)) }
            val applied = compareStored({ AssistantStatePolicy.isCurrent(it, id, generation) }) { saved ->
                saved.copy(selectedRepoId = repo?.id, conversations = saved.conversations.map { if (it.id == id) it.copy(selectedRepoId = repo?.id) else it })
            }
            if (applied) mutable.update { it.copy(page = AppPage.ASSISTANT, dialog = null) }
        }
    }

    private fun detailMatches(token: DetailRequestToken, repoId: Long, ref: String, detail: RepositoryDetailUiState = state.value.detail): Boolean =
        detailRequests.isCurrent(token) && securityEpoch == token.securityEpoch && detail.repository?.id == repoId && (detail.selectedBranch ?: detail.repository?.defaultBranch) == ref

    private inline fun updateDetailIfCurrent(token: DetailRequestToken, repoId: Long, ref: String, transform: (RepositoryDetailUiState) -> RepositoryDetailUiState) {
        mutable.update { current -> if (detailMatches(token, repoId, ref, current.detail)) current.copy(detail = transform(current.detail)) else current }
    }

    private suspend fun cacheDetailRepositoryIfCurrent(token: DetailRequestToken, repoId: Long, ref: String, live: GithubRepository): Boolean =
        withContext(NonCancellable) {
            stateMutex.withLock {
                if (!detailMatches(token, repoId, ref)) return@withLock false
                val saved = state.value.stored
                val next = saved.copy(cachedRepositories = (listOf(CachedRepository(live, "仓库详情") ) + saved.cachedRepositories.filterNot { it.repository.id == live.id }).take(400))
                store.saveState(next)
                mutable.update { it.copy(stored = next) }
                true
            }
        }

    private fun cancelDetailReads() {
        listOf("detail", "readme", "contents", "history", "history-branches", "actions").forEach { jobs[it]?.cancel() }
    }

    fun openRepository(repo: GithubRepository) {
        val current = state.value.detail
        val sameRepository = current.repository?.id == repo.id
        val preservedBranch = if (sameRepository) current.selectedBranch else null
        cancelDetailReads()
        detailRequests.invalidateAll()
        branchNext = null; commitNext = null; runNext = null
        val previous = state.value.page
        val ref = preservedBranch ?: repo.defaultBranch
        val token = detailRequests.begin("detail", repo.id, ref, securityEpoch)
        mutable.update { it.copy(page = AppPage.DETAIL, backPage = if (previous == AppPage.DETAIL) it.backPage else previous, detail = RepositoryDetailUiState(repository = repo, selectedBranch = preservedBranch, starred = starStates[repo.id], load = RepositoryLoadUi(loading = true))) }
        launch("detail") {
            try {
                val live = withContext(Dispatchers.IO) { githubClient().repository(repo.owner.login, repo.name).value }
                if (!detailMatches(token, repo.id, ref)) return@launch
                if (!cacheDetailRepositoryIfCurrent(token, repo.id, ref, live)) return@launch
                updateDetailIfCurrent(token, repo.id, ref) { it.copy(repository = live, load = RepositoryLoadUi(fetchedAtLabel = timeLabel(System.currentTimeMillis()))) }
                if (state.value.account != null) {
                    val starredValue = withContext(Dispatchers.IO) { githubClient(true).isStarred(live.owner.login, live.name).value }
                    if (!detailMatches(token, repo.id, ref)) return@launch
                    setStarStatus(live.id, starredValue)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { updateDetailIfCurrent(token, repo.id, ref) { it.copy(load = RepositoryLoadUi(error = friendly(error))) } }
        }
    }
    fun setStarStatus(id: Long, value: Boolean) { starStates = starStates + (id to value); mutable.update { it.copy(detail = if (it.detail.repository?.id == id) it.detail.copy(starred = value) else it.detail) }; repaintCards() }
    fun detailTab(tab: RepositoryDetailTab) { mutable.update { it.copy(detail = it.detail.copy(selectedTab = tab)) }; loadDetailTab() }
    fun selectBranch(branch: String) {
        val repo = state.value.detail.repository ?: return
        cancelDetailReads()
        detailRequests.invalidateAll()
        branchNext = null; commitNext = null; runNext = null
        mutable.update { current ->
            if (current.detail.repository?.id != repo.id) current else current.copy(detail = current.detail.copy(selectedBranch = branch, file = null, contents = emptyList(), readme = null, commits = emptyList(), branches = emptyList(), workflows = emptyList(), runs = emptyList(), readmeLoad = RepositoryLoadUi(), codeLoad = RepositoryLoadUi(), branchLoad = RepositoryLoadUi(), commitLoad = RepositoryLoadUi(), actionsLoad = RepositoryLoadUi()))
        }
        loadDetailTab()
    }
    fun loadDetailTab() {
        when (state.value.detail.selectedTab) { RepositoryDetailTab.OVERVIEW -> state.value.detail.repository?.let(::openRepository); RepositoryDetailTab.README -> loadReadme(); RepositoryDetailTab.CODE -> loadContents(state.value.detail.directoryPath); RepositoryDetailTab.HISTORY -> loadHistory(); RepositoryDetailTab.ACTIONS -> loadActions() }
    }
    fun loadReadme() = launch("readme") {
        val repo = state.value.detail.repository ?: return@launch; val ref = state.value.detail.selectedBranch ?: repo.defaultBranch
        val token = detailRequests.begin("readme", repo.id, ref, securityEpoch)
        updateDetailIfCurrent(token, repo.id, ref) { it.copy(readmeLoad = RepositoryLoadUi(loading = true)) }
        try {
            val file = withContext(Dispatchers.IO) { githubClient().readme(repo.owner.login, repo.name, ref).value }
            if (!detailMatches(token, repo.id, ref)) return@launch
            val text = withContext(Dispatchers.IO) { decodeText(file) }
            updateDetailIfCurrent(token, repo.id, ref) { it.copy(readme = text, readmeLoad = RepositoryLoadUi()) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { updateDetailIfCurrent(token, repo.id, ref) { it.copy(readmeLoad = RepositoryLoadUi(error = friendly(error))) } }
    }
    fun loadContents(path: String) = launch("contents") {
        val repo = state.value.detail.repository ?: return@launch; val ref = state.value.detail.selectedBranch ?: repo.defaultBranch
        if (path.isNotBlank()) RepositoryPath.parse(path)
        val token = detailRequests.begin("contents", repo.id, ref, securityEpoch)
        updateDetailIfCurrent(token, repo.id, ref) { it.copy(directoryPath = path, file = null, codeLoad = RepositoryLoadUi(loading = true)) }
        try {
            val value = withContext(Dispatchers.IO) { githubClient().contents(repo.owner.login, repo.name, path, ref).value }
            if (!detailMatches(token, repo.id, ref)) return@launch
            when (value) {
                is GithubContents.Directory -> updateDetailIfCurrent(token, repo.id, ref) { it.copy(contents = value.entries, codeLoad = RepositoryLoadUi()) }
                is GithubContents.File -> {
                    val text = withContext(Dispatchers.IO) { decodeText(value.entry) }
                    updateDetailIfCurrent(token, repo.id, ref) { it.copy(file = text, codeLoad = RepositoryLoadUi()) }
                }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { updateDetailIfCurrent(token, repo.id, ref) { it.copy(codeLoad = RepositoryLoadUi(error = friendly(error))) } }
    }
    fun openContent(file: GithubContent) { if (file.type in setOf("symlink", "submodule")) { notify("符号链接和子模块不会自动作为普通文件读取或覆盖。"); return }; loadContents(file.path) }
    fun loadMoreBranches() = launch("history-branches") {
        val repo = state.value.detail.repository ?: return@launch
        val ref = state.value.detail.selectedBranch ?: repo.defaultBranch
        val cursor = branchNext ?: return@launch
        if (!detailMatches(cursor.token, repo.id, ref)) return@launch
        updateDetailIfCurrent(cursor.token, repo.id, ref) { it.copy(branchLoad = RepositoryLoadUi(loadingMore = true, hasMore = true)) }
        try {
            val page = withContext(Dispatchers.IO) { githubClient().branches(repo.owner.login, repo.name, PageRequest(cursor.nextPage, 100)) }
            if (!detailMatches(cursor.token, repo.id, ref)) return@launch
            branchNext = page.nextPage?.let { DetailPageCursor(cursor.token, it) }
            updateDetailIfCurrent(cursor.token, repo.id, ref) { detail ->
                detail.copy(
                    branches = (detail.branches + page.items).distinctBy { it.name },
                    branchLoad = RepositoryLoadUi(hasMore = page.nextPage != null),
                )
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { updateDetailIfCurrent(cursor.token, repo.id, ref) { it.copy(branchLoad = RepositoryLoadUi(hasMore = branchNext != null, error = friendly(error))) } }
    }
    fun loadHistory(more: Boolean = false) = launch("history") {
        val repo = state.value.detail.repository ?: return@launch; val ref = state.value.detail.selectedBranch ?: repo.defaultBranch
        val cursor = if (more) commitNext else null
        if (more && (cursor == null || cursor.nextPage <= 0 || !detailMatches(cursor.token, repo.id, ref))) return@launch
        val token = cursor?.token ?: detailRequests.begin("history", repo.id, ref, securityEpoch)
        if (!detailMatches(token, repo.id, ref)) return@launch
        updateDetailIfCurrent(token, repo.id, ref) { it.copy(branchLoad = RepositoryLoadUi(loading = !more), commitLoad = RepositoryLoadUi(loading = !more, loadingMore = more)) }
        try {
            val client = githubClient()
            if (!more) {
                val branches = withContext(Dispatchers.IO) { client.branches(repo.owner.login, repo.name, PageRequest(1, 100)) }
                if (!detailMatches(token, repo.id, ref)) return@launch
                branchNext = branches.nextPage?.let { DetailPageCursor(token, it) }
                updateDetailIfCurrent(token, repo.id, ref) { it.copy(branches = branches.items, branchLoad = RepositoryLoadUi(hasMore = branches.nextPage != null)) }
            }
            if (!detailMatches(token, repo.id, ref)) return@launch
            val page = if (more) cursor!!.nextPage else 1
            val commits = withContext(Dispatchers.IO) { client.commits(repo.owner.login, repo.name, ref, page = PageRequest(page, 30)) }
            if (!detailMatches(token, repo.id, ref)) return@launch
            commitNext = commits.nextPage?.let { DetailPageCursor(token, it) }
            updateDetailIfCurrent(token, repo.id, ref) { it.copy(commits = (if (more) it.commits else emptyList()) + commits.items, commitLoad = RepositoryLoadUi(hasMore = commits.nextPage != null, pageLabel = "第 $page 页")) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { updateDetailIfCurrent(token, repo.id, ref) { it.copy(branchLoad = RepositoryLoadUi(error = friendly(error)), commitLoad = RepositoryLoadUi(error = friendly(error))) } }
    }
    fun loadActions(more: Boolean = false) = launch("actions") {
        val repo = state.value.detail.repository ?: return@launch; val ref = state.value.detail.selectedBranch ?: repo.defaultBranch
        val cursor = if (more) runNext else null
        if (more && (cursor == null || cursor.nextPage <= 0 || !detailMatches(cursor.token, repo.id, ref))) return@launch
        val token = cursor?.token ?: detailRequests.begin("actions", repo.id, ref, securityEpoch)
        if (!detailMatches(token, repo.id, ref)) return@launch
        updateDetailIfCurrent(token, repo.id, ref) { it.copy(actionsLoad = RepositoryLoadUi(loading = !more, loadingMore = more)) }
        try {
            val client = githubClient()
            if (!more) {
                val workflows = withContext(Dispatchers.IO) { client.workflows(repo.owner.login, repo.name).items }
                if (!detailMatches(token, repo.id, ref)) return@launch
                updateDetailIfCurrent(token, repo.id, ref) { it.copy(workflows = workflows) }
            }
            if (!detailMatches(token, repo.id, ref)) return@launch
            val page = if (more) cursor!!.nextPage else 1
            val runs = withContext(Dispatchers.IO) { client.runs(repo.owner.login, repo.name, PageRequest(page, 30)) }
            if (!detailMatches(token, repo.id, ref)) return@launch
            runNext = runs.nextPage?.let { DetailPageCursor(token, it) }
            updateDetailIfCurrent(token, repo.id, ref) { it.copy(runs = (if (more) it.runs else emptyList()) + runs.items, actionsLoad = RepositoryLoadUi(hasMore = runs.nextPage != null, pageLabel = "GitHub Runner · 第 $page 页")) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { updateDetailIfCurrent(token, repo.id, ref) { it.copy(actionsLoad = RepositoryLoadUi(error = friendly(error))) } }
    }

    fun requestConfirmation(title: String, detail: String, action: () -> Unit) { showDialog(WorkbenchDialog.Confirm(title, detail, securityEpoch, action)) }
    fun confirm(dialog: WorkbenchDialog.Confirm) { closeDialog(); if (dialog.epoch != securityEpoch) { notify("账号或模型配置已变化，请重新确认。"); return }; dialog.action() }
    fun openHttps(value: String) {
        try { requireSafeHttps(value); app.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(value)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        catch (_: Exception) { notify("无法打开此 HTTPS 链接。") }
    }
    fun sendMessage(text: String) { agent.send(text) }
    fun approve(record: PendingActionRecord) { agent.approve(record.id) }
    fun reject(record: PendingActionRecord) { agent.reject(record.id) }
    fun cancelTask(record: TaskRecord) { requestConfirmation("停止任务？", if (record.remoteWriteInFlight) "远端操作可能已发生；停止不会撤销，结果将记为未知并只读核查。" else "将停止尚在执行的请求，不会自动重试。") { if (record.id in state.value.runtimeKeys) runtime.cancel(record.id); agent.cancel(record.id); jobs[record.id]?.cancel() } }
    fun cancelLongTasks() { jobs.filterKeys { it in state.value.longKeys }.values.toList().forEach { it.cancel() } }
    fun refreshTasks() { inspectOutstandingTasks() }

    companion object {
        fun requireSafeHttps(value: String) {
            val uri = URI(value)
            require(uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() && uri.userInfo == null && value.none { it.isISOControl() }) { "Use a safe HTTPS address" }
        }
        fun decodeText(file: GithubContent): RepositoryTextUi {
            if (file.type != "file" || file.encoding != "base64" || file.size > 512 * 1024) return RepositoryTextUi(file.path, sha = file.sha, binary = file.type != "file", truncated = file.size > 512 * 1024)
            return try {
                val bytes = Base64.getDecoder().decode(file.content.orEmpty().filterNot { it.isWhitespace() })
                if (bytes.size > 512 * 1024) return RepositoryTextUi(file.path, sha = file.sha, truncated = true)
                val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
                if ('\u0000' in text) RepositoryTextUi(file.path, sha = file.sha, binary = true) else RepositoryTextUi(file.path, text, file.sha)
            } catch (_: Exception) { RepositoryTextUi(file.path, sha = file.sha, binary = true) }
        }
        fun friendly(error: Exception): String = when (error) {
            is UserFacingException, is LocalStorageException -> error.message ?: "本机操作失败。"
            is GithubApiException -> when (error.info.kind) { GithubErrorKind.RATE_LIMIT -> "GitHub 请求额度或频率受限，请稍后再试。"; GithubErrorKind.AUTHENTICATION -> "GitHub 令牌无效、过期或权限不足。"; GithubErrorKind.NOT_FOUND -> "仓库、文件不存在，或当前令牌没有访问权限。"; GithubErrorKind.CONFLICT, GithubErrorKind.CONCURRENT_UPDATE -> "分支状态变化或发生冲突，未强制覆盖。"; else -> "GitHub 请求未完成：${error.info.kind}${error.info.metadata?.let { "（HTTP ${it.status}）" }.orEmpty()}。" }
            is ChatClientException -> AssistantFailurePresentation.client(ChatFailureDetails(error.kind, error.statusCode, error.networkIssue))
            is IllegalArgumentException -> "输入格式不正确，请检查地址、仓库、路径、分支或筛选条件。"
            else -> "操作未完成，请检查网络与配置；不会据此认定远端写入没有发生。"
        }
        fun timeLabel(epoch: Long): String = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(epoch))
    }
}
class UserFacingException(message: String) : Exception(message)
