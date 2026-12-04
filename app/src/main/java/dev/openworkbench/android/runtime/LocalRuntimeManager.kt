package dev.openworkbench.android.runtime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.os.Message
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ServiceWorkerClient
import android.webkit.ServiceWorkerController
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebViewRenderProcess
import android.webkit.WebViewRenderProcessClient
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import dev.openworkbench.core.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.security.SecureRandom

/**
 * App-private offline interpreter, not an OS terminal. Caller owns RUN approval, input selection,
 * output publication, task persistence and UI. This class never touches AppData or vault keys.
 * Construct one manager per application and close only at application-runtime disposal.
 */
class LocalRuntimeManager(context: Context) {
    private val context = context.applicationContext
    private val installer = PythonRuntimeInstaller(this.context)
    private val mutableState = MutableStateFlow(RuntimeStatus())
    val state: StateFlow<RuntimeStatus> = mutableState.asStateFlow()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val tasks = linkedMapOf<String, Task>() // Main dispatcher only; includes unproven stops.
    private val terminalResults = linkedMapOf<String, RuntimeResult>() // Only actual terminal proof, bounded.
    private var quarantineReason: String? = null // Sticky for this manager; inspect cannot reopen admission.
    private val random = SecureRandom()
    private val json = Json { encodeDefaults = true }
    private var closed = false
    private var installationInProgress = false
    private val rendererProbeMutex = Mutex()
    private var rendererProbe: Task? = null // Trusted bootstrap only, never dispatched user code.

    private class Task(
        val request: RuntimeRequest,
        val origin: String,
        val nativeToken: String,
        val workerToken: String,
        val probeOnly: Boolean = false,
        val deferred: CompletableDeferred<RuntimeResult> = CompletableDeferred(),
        val terminal: CompletableDeferred<RuntimeResult> = CompletableDeferred(),
    ) {
        var view: WebView? = null
        var proxy: JavaScriptReplyProxy? = null
        var started = false
        var released = false // Result completion is NOT interruption proof or admission release.
        var quarantined = false
        var pageLoaded = false
        var readyObserved = false
        var readyCapabilities: RuntimeReadyMessage? = null
        var stopResult: RuntimeResult? = null
        var watchdog: kotlinx.coroutines.Job? = null
        var stopWatchdog: kotlinx.coroutines.Job? = null
        // Avoid resolving the API29 renderer class while constructing gated tasks on API26-28.
        var renderer: Any? = null
    }

    suspend fun inspect(): RuntimeStatus {
        val installed = try { installer.inspect() } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { false }
        val (preliminary, needsRendererProbe) = withContext(Dispatchers.Main.immediate) {
            val api = Build.VERSION.SDK_INT
            val provider = try { WebViewCompat.getCurrentWebViewPackage(context) } catch (_: Exception) { null }
            val multiprocess = if (api >= 30) multiprocessState() else false
            val reason = when {
                closed -> "Runtime manager is closed"
                quarantineReason != null -> quarantineReason
                api < 30 -> "Execution requires Android API 30+: in-process WebViews could expose main-vault memory"
                provider == null -> "No usable Android System WebView provider"
                !feature(WebViewFeature.WEB_MESSAGE_LISTENER) -> "Provider lacks origin-scoped WebMessageListener"
                multiprocess == false -> "In-process or unverifiable WebView execution is denied"
                else -> null
            }
            // API level/provider presence is not evidence of Worker/WASM/structuredClone support.
            // Always load ONLY trusted bootstrap and verify renderer + baseline capabilities first.
            val needsProbe = reason == null
            RuntimeStatus(
                checked = true, apiLevel = api, providerPackage = provider?.packageName,
                providerVersion = provider?.versionName, executionGated = reason != null || needsProbe,
                javascriptAvailable = reason == null && !needsProbe, pythonInstalled = installed,
                pythonAvailable = reason == null && !needsProbe && installed, installing = installationInProgress,
                reason = reason ?: if (needsProbe) "Trusted renderer verification is pending"
                    else if (!installed) "Python 0.27.7 is not installed; JavaScript is available" else null,
            ) to needsProbe
        }
        val capabilities = if (needsRendererProbe) verifyRendererWithTrustedPage() else null
        return withContext(Dispatchers.Main.immediate) {
            val inspected = when {
                closed -> preliminary.copy(executionGated = true, javascriptAvailable = false, pythonAvailable = false, reason = "Runtime manager is closed")
                quarantineReason != null -> preliminary.copy(executionGated = true, javascriptAvailable = false, pythonAvailable = false, reason = quarantineReason)
                needsRendererProbe && capabilities == null -> preliminary.copy(reason = "Provider did not expose an isolated renderer with trusted capabilities after page load")
                capabilities != null -> preliminary.copy(
                    executionGated = !capabilities.worker, javascriptAvailable = capabilities.worker,
                    pythonAvailable = installed && capabilities.pythonSupported,
                    workerSupported = capabilities.worker, structuredCloneSupported = capabilities.structuredClone,
                    webAssemblySupported = capabilities.webAssembly,
                    reason = when {
                        !capabilities.worker -> "Provider lacks classic Web Worker support"
                        !capabilities.pythonSupported -> "Provider lacks structuredClone/WebAssembly required by pinned Python"
                        !installed -> "Python 0.27.7 is not installed; JavaScript is available"
                        else -> null
                    },
                )
                else -> preliminary
            }
            inspected.copy(installing = installationInProgress).also { mutableState.value = it }
        }
    }

    /** On-demand only; progress executes on IO and is data, not authorization or UI state. */
    suspend fun installPython(progress: (RuntimeInstallProgress) -> Unit = {}): RuntimeStatus {
        withContext(Dispatchers.Main.immediate) {
            check(!closed) { "Runtime manager is closed" }
            check(!installationInProgress) { "Runtime installation is already running" }
            installationInProgress = true
            mutableState.value = mutableState.value.copy(installing = true)
        }
        var failed = false
        try {
            installer.install(progress)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true }
        finally {
            withContext(NonCancellable + Dispatchers.Main.immediate) {
                installationInProgress = false
                mutableState.value = mutableState.value.copy(installing = false)
            }
        }
        val inspected = inspect()
        return if (failed) inspected.copy(reason = "Python runtime installation failed; prior verified installs were preserved")
            .also { mutableState.value = it } else inspected
    }

    /** Fresh unique origin, WebView, worker and MEMFS per run; no queued unbounded admission. */
    suspend fun run(request: RuntimeRequest): RuntimeResult {
        val startTime = SystemClock.elapsedRealtime()
        val snapshot = try { RuntimeValidation.snapshot(request) } catch (_: IllegalArgumentException) {
            return runtimeFailure(request.id, RuntimeResultStatus.REJECTED, "Invalid or oversized runtime request")
        }
        if (Build.VERSION.SDK_INT < 30) return runtimeFailure(snapshot.id, RuntimeResultStatus.UNAVAILABLE,
            "Execution requires Android API 30+: in-process WebViews could expose main-vault memory")
        val remaining = snapshot.timeoutMs - (SystemClock.elapsedRealtime() - startTime)
        if (remaining <= 0) return runtimeFailure(snapshot.id, RuntimeResultStatus.TIMED_OUT, "Runtime wall timeout exceeded during validation")
        var reservedTask: Task? = null
        return try {
            // Catch covers reservation too: cancellation on a dispatcher handoff must not orphan it.
            // Reserve BEFORE inspection; retained, unproven tasks still count against admission.
            val task = withContext(Dispatchers.Main.immediate) {
                if (closed || quarantineReason != null || tasks.containsKey(snapshot.id)) return@withContext null
                val limit = if (snapshot.language == RuntimeLanguage.PYTHON) 1 else 2
                if (tasks.values.count { it.request.language == snapshot.language } >= limit) return@withContext null
                Task(snapshot, "https://t-${nonce()}.runtime.invalid", nonce(), nonce()).also { reserved ->
                    reservedTask = reserved
                    terminalResults.remove(snapshot.id)
                    tasks[snapshot.id] = reserved
                    reserved.watchdog = scope.launch {
                        delay(remaining)
                        requestStop(reserved, runtimeFailure(snapshot.id, RuntimeResultStatus.TIMED_OUT, "Runtime wall timeout exceeded"))
                    }
                }
            } ?: return runtimeFailure(snapshot.id, RuntimeResultStatus.REJECTED, "Runtime is busy, closed, quarantined, or request id is already active")
            val status = coroutineScope {
                val inspection = async { inspect() }
                try {
                    select<RuntimeStatus?> {
                        inspection.onAwait { it }
                        task.deferred.onAwait { null }
                    }
                } finally { inspection.cancel() }
            }
            if (status != null) withContext(Dispatchers.Main.immediate) {
                if (!task.deferred.isCompleted) {
                    if (status.executionGated || !status.javascriptAvailable || (snapshot.language == RuntimeLanguage.PYTHON && !status.pythonAvailable)) {
                        finish(task, runtimeFailure(snapshot.id, RuntimeResultStatus.UNAVAILABLE,
                            if (status.executionGated) status.reason ?: "Runtime provider unavailable"
                            else if (!status.pythonInstalled) "Pinned Python runtime is not installed"
                            else status.reason ?: "Provider lacks required Python runtime capabilities"))
                    } else try { createView(task) } catch (_: Exception) {
                        requestStop(task, runtimeFailure(snapshot.id, RuntimeResultStatus.ENGINE_ERROR, "Could not initialize isolated WebView"))
                    }
                }
            }
            task.deferred.await()
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable + Dispatchers.Main.immediate) {
                reservedTask?.let { requestStop(it, runtimeFailure(snapshot.id, RuntimeResultStatus.CANCELLED, "Runtime caller cancelled")) }
            }
            throw cancelled
        }
    }

    fun cancel(id: String) {
        scope.launch { tasks[id]?.let { requestStop(it, runtimeFailure(id, RuntimeResultStatus.CANCELLED, "Runtime task cancelled")) } }
    }

    /**
     * Bounded cancellation reconciliation. A cached real result wins a completion/cancellation race.
     * null means no active reservation or cached result (e.g. cancelled before run was admitted).
     * ENGINE_ERROR + interruption_UNCONFIRMED is a notification, NOT terminal proof: the task/view
     * and admission remain reserved, and late authenticated ACK/gone callbacks are still accepted.
     * Cancellation cleanup callers must invoke this in NonCancellable.
     */
    suspend fun cancelAndWait(id: String, timeoutMs: Long = 2_000): RuntimeResult? {
        require(timeoutMs in 1..RuntimeLimits.MAX_TIMEOUT_MS) { "Invalid stop-proof wait" }
        val task = withContext(Dispatchers.Main.immediate) {
            tasks[id]?.also { requestStop(it, runtimeFailure(id, RuntimeResultStatus.CANCELLED, "Runtime task cancelled")) }
        }
        if (task == null) return withContext(Dispatchers.Main.immediate) { terminalResults[id] }
        withTimeoutOrNull(timeoutMs) { task.terminal.await() }?.let { return it }
        return withContext(Dispatchers.Main.immediate) {
            if (task.released) task.terminal.await()
            else reportUnconfirmed(task)
        }
    }

    /** True while any reservation remains, even after an unconfirmed result; not inferred from status. */
    suspend fun hasPendingTermination(id: String): Boolean = withContext(Dispatchers.Main.immediate) {
        tasks[id]?.let { !it.released } == true
    }

    /** Latest actual terminal proof only; unconfirmed notifications are never present here. */
    suspend fun terminalResult(id: String): RuntimeResult? = withContext(Dispatchers.Main.immediate) {
        terminalResults[id]
    }

    /** Read-only reconciliation, with no dispatch/retry. Waits for this task's actual terminal proof. */
    suspend fun awaitTerminalResult(id: String): RuntimeResult? {
        val task = withContext(Dispatchers.Main.immediate) { tasks[id] }
        return if (task != null) task.terminal.await()
        else withContext(Dispatchers.Main.immediate) { terminalResults[id] }
    }

    /** Asynchronous cleanup; worker termination is attempted before renderer termination/destruction. */
    fun close() {
        scope.launch {
            closed = true
            tasks.values.toList().forEach { requestStop(it, runtimeFailure(it.request.id, RuntimeResultStatus.CANCELLED, "Runtime manager closed")) }
            rendererProbe?.let { requestStop(it, runtimeFailure(it.request.id, RuntimeResultStatus.CANCELLED, "Runtime manager closed during renderer verification")) }
            mutableState.value = mutableState.value.copy(executionGated = true, javascriptAvailable = false, pythonAvailable = false, reason = "Runtime manager is closed")
        }
    }

    private fun feature(name: String) = try { WebViewFeature.isFeatureSupported(name) } catch (_: Exception) { false }
    /** null means deprecated feature absent; explicitly false/query failure NEVER uses fallback. */
    @Suppress("DEPRECATION") private fun multiprocessState(): Boolean? {
        if (!feature(WebViewFeature.MULTI_PROCESS)) return null
        return try { WebViewCompat.isMultiProcessEnabled() } catch (_: Exception) { false }
    }

    private suspend fun verifyRendererWithTrustedPage(): RuntimeReadyMessage? = rendererProbeMutex.withLock {
        val probe = withContext(Dispatchers.Main.immediate) {
            if (closed || quarantineReason != null || rendererProbe != null || Build.VERSION.SDK_INT < 30 || !feature(WebViewFeature.WEB_MESSAGE_LISTENER) || multiprocessState() == false) return@withContext null
            val id = "runtime_probe_${nonce()}"
            Task(RuntimeRequest(id, RuntimeLanguage.JAVASCRIPT, "", timeoutMs = 5_000),
                "https://t-${nonce()}.runtime.invalid", nonce(), nonce(), probeOnly = true).also { task ->
                rendererProbe = task
                task.watchdog = scope.launch {
                    delay(5_000)
                    requestStop(task, runtimeFailure(id, RuntimeResultStatus.UNAVAILABLE, "Trusted renderer verification timed out"))
                }
                try { createView(task) } catch (_: Exception) {
                    finish(task, runtimeFailure(id, RuntimeResultStatus.UNAVAILABLE, "Trusted renderer verification failed"))
                }
            }
        } ?: return@withLock null
        try {
            if (probe.deferred.await().status == RuntimeResultStatus.SUCCESS) probe.readyCapabilities else null
        } finally {
            withContext(NonCancellable + Dispatchers.Main.immediate) {
                if (!probe.deferred.isCompleted) requestStop(probe, runtimeFailure(probe.request.id, RuntimeResultStatus.CANCELLED, "Trusted renderer probe cancelled"))
            }
        }
    }

    private fun nonce(): String = ByteArray(24).also(random::nextBytes).hex()

    @SuppressLint("SetJavaScriptEnabled")
    @Suppress("DEPRECATION")
    private fun createView(task: Task) {
        check(Build.VERSION.SDK_INT >= 30 && feature(WebViewFeature.WEB_MESSAGE_LISTENER) && multiprocessState() != false)
        installServiceWorkerDenyPolicy()
        val view = WebView(context)
        task.view = view
        view.settings.apply {
            javaScriptEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            allowFileAccessFromFileURLs = false
            allowUniversalAccessFromFileURLs = false
            blockNetworkLoads = true
            blockNetworkImage = true
            domStorageEnabled = false
            databaseEnabled = false
            setGeolocationEnabled(false)
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
            mediaPlaybackRequiresUserGesture = true
            saveFormData = false
            setNeedInitialFocus(false)
        }
        // Runtime has no other WebViews today. This does not clear existing app/browser cookies.
        CookieManager.getInstance().setAcceptCookie(false)
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, false)
        view.importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        view.importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        view.isSaveEnabled = false
        view.setDownloadListener { _, _, _, _, _ -> /* No download bridge. */ }
        view.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest?) { request?.deny() }
            override fun onGeolocationPermissionsShowPrompt(origin: String?, callback: GeolocationPermissions.Callback?) { callback?.invoke(origin, false, false) }
            override fun onCreateWindow(view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message?) = false
            override fun onShowFileChooser(webView: WebView?, filePathCallback: android.webkit.ValueCallback<Array<Uri>>?, fileChooserParams: WebChromeClient.FileChooserParams?): Boolean {
                filePathCallback?.onReceiveValue(null); return true
            }
            override fun onJsAlert(view: WebView?, url: String?, message: String?, result: android.webkit.JsResult?): Boolean { result?.cancel(); return true }
            override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: android.webkit.JsResult?): Boolean { result?.cancel(); return true }
            override fun onJsPrompt(view: WebView?, url: String?, message: String?, defaultValue: String?, result: android.webkit.JsPromptResult?): Boolean { result?.cancel(); return true }
        }
        view.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse = response(task, request?.url)
            override fun shouldInterceptRequest(view: WebView?, url: String?): WebResourceResponse = response(task, url?.let(Uri::parse))
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?) = true
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?) = true
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                if (url != task.origin + "/main.html") requestStop(task, runtimeFailure(task.request.id, RuntimeResultStatus.ENGINE_ERROR, "Runtime navigation denied"))
            }
            override fun onPageFinished(view: WebView?, url: String?) {
                if (view === task.view && url == task.origin + "/main.html") {
                    task.pageLoaded = true
                    dispatchAfterTrustedLoad(task)
                }
            }
            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                // Only this callback's WebView is proven gone. Shared siblings get their own callback;
                // different/unknown renderers must stop via their OWN ACK, gone callback or watchdog.
                rendererLost(task, view, "WebView renderer exited")
                return true
            }
        }
        view.setWebViewRenderProcessClient(object : WebViewRenderProcessClient() {
            override fun onRenderProcessUnresponsive(view: WebView, renderer: WebViewRenderProcess?) {
                if (view !== task.view || task.released) return
                task.renderer = renderer
                requestStop(task, runtimeFailure(task.request.id, RuntimeResultStatus.TIMED_OUT, "Runtime renderer became unresponsive"))
            }
            override fun onRenderProcessResponsive(view: WebView, renderer: WebViewRenderProcess?) {
                if (view === task.view && !task.released) task.renderer = renderer
            }
        })
        WebViewCompat.addWebMessageListener(view, "NativeRuntime", setOf(task.origin)) { sourceView, message, sourceOrigin, isMainFrame, replyProxy ->
            if (sourceView !== task.view || !isMainFrame || sourceOrigin.toString() != task.origin || task.released) return@addWebMessageListener
            val payload = try { message.data } catch (_: Exception) { null } ?: return@addWebMessageListener
            if (!task.started) {
                val capabilities = try { RuntimeReadyParser.parse(payload) } catch (_: Exception) {
                    requestStop(task, runtimeFailure(task.request.id, RuntimeResultStatus.ENGINE_ERROR, "Invalid trusted runtime capability READY"))
                    return@addWebMessageListener
                }
                task.proxy = replyProxy
                task.readyCapabilities = capabilities
                task.readyObserved = true
                dispatchAfterTrustedLoad(task)
                return@addWebMessageListener
            }
            val wire = try { RuntimeWireParser.parse(payload, task.request.id, task.nativeToken, task.workerToken) } catch (_: Exception) {
                requestStop(task, runtimeFailure(task.request.id, RuntimeResultStatus.ENGINE_ERROR, "Invalid or oversized runtime result"))
                return@addWebMessageListener
            }
            if (wire.kind == "terminated") {
                task.stopResult?.let {
                    finish(task, RuntimeStopPolicy.stopOutcome(it, RuntimeStopPolicy.Evidence.WORKER_TERMINATED_ACK),
                        RuntimeStopPolicy.Evidence.WORKER_TERMINATED_ACK)
                }
            } else {
                // Bootstrap terminated its worker before this authenticated result. Preserve real
                // SUCCESS/CODE_ERROR/etc. if its completion raced with a requested cancellation.
                finish(task, wire.result!!, RuntimeStopPolicy.Evidence.WORKER_TERMINATED_ACK)
            }
        }
        view.loadUrl(task.origin + "/main.html")
    }

    private fun dispatchAfterTrustedLoad(task: Task) {
        if (task.released || task.started || !task.pageLoaded || !task.readyObserved) return
        if (task.stopResult != null) { finish(task, task.stopResult!!); return }
        if (closed) { finish(task, runtimeFailure(task.request.id, RuntimeResultStatus.CANCELLED, "Runtime manager closed before dispatch")); return }
        if (quarantineReason != null) { finish(task, runtimeFailure(task.request.id, RuntimeResultStatus.UNAVAILABLE, quarantineReason!!)); return }
        val view = task.view ?: return
        // Both exact main-frame READY and onPageFinished have occurred; no user code was sent.
        // API>=30 native non-null renderer proves this particular WebView is out-of-process.
        val renderer = if (Build.VERSION.SDK_INT >= 30) try { view.webViewRenderProcess } catch (_: Exception) { null } else null
        if (!RuntimeIsolationPolicy.mayDispatch(Build.VERSION.SDK_INT, feature(WebViewFeature.WEB_MESSAGE_LISTENER),
                multiprocessState(), task.pageLoaded && task.readyObserved, renderer != null)) {
            mutableState.value = mutableState.value.copy(executionGated = true, javascriptAvailable = false, pythonAvailable = false,
                reason = "Isolated native renderer could not be verified before user-code dispatch")
            finish(task, runtimeFailure(task.request.id, RuntimeResultStatus.UNAVAILABLE, "Isolated native renderer could not be verified before user-code dispatch"))
            return
        }
        task.renderer = renderer
        val capabilities = task.readyCapabilities ?: return
        if (task.probeOnly) {
            // This SUCCESS is internal isolation evidence, NEVER a code/worker execution claim.
            finish(task, RuntimeResult(task.request.id, RuntimeResultStatus.SUCCESS, message = "Trusted native renderer verified"))
            return
        }
        if (!capabilities.worker || (task.request.language == RuntimeLanguage.PYTHON && !capabilities.pythonSupported)) {
            val message = if (!capabilities.worker) "Provider lacks classic Web Worker support" else "Provider lacks structuredClone/WebAssembly required by pinned Python"
            mutableState.value = mutableState.value.copy(
                executionGated = !capabilities.worker, javascriptAvailable = capabilities.worker, pythonAvailable = false,
                workerSupported = capabilities.worker, structuredCloneSupported = capabilities.structuredClone,
                webAssemblySupported = capabilities.webAssembly, reason = message,
            )
            // The request/code/files have NOT been sent to a worker; this is a provider failure.
            finish(task, runtimeFailure(task.request.id, RuntimeResultStatus.UNAVAILABLE, message))
            return
        }
        val startPayload = try {
            json.encodeToString(RuntimeStartMessage(nativeToken = task.nativeToken, workerToken = task.workerToken, request = task.request))
        } catch (_: Exception) {
            finish(task, runtimeFailure(task.request.id, RuntimeResultStatus.ENGINE_ERROR, "Could not serialize offline worker request before dispatch"))
            return
        }
        // Bound the actual JSON envelope, including escaping, BEFORE declaring code dispatched.
        // The trusted bootstrap enforces this same 2 MiB UTF-8 and UTF-16-char ceiling.
        if (startPayload.length > RuntimeLimits.MAX_START_MESSAGE_BYTES ||
            RuntimeValidation.utf8Bytes(startPayload) > RuntimeLimits.MAX_START_MESSAGE_BYTES) {
            finish(task, runtimeFailure(task.request.id, RuntimeResultStatus.REJECTED, "Serialized runtime start message exceeds the byte/character limit; no user code was dispatched"))
            return
        }
        val proxy = task.proxy ?: run {
            finish(task, runtimeFailure(task.request.id, RuntimeResultStatus.ENGINE_ERROR, "Trusted reply channel missing before dispatch"))
            return
        }
        task.started = true // A postMessage exception is ambiguous; require actual stop proof afterward.
        try {
            proxy.postMessage(startPayload)
        } catch (_: Exception) {
            requestStop(task, runtimeFailure(task.request.id, RuntimeResultStatus.ENGINE_ERROR, "Could not dispatch offline worker request"))
        }
    }

    private fun requestStop(task: Task, answer: RuntimeResult) {
        if (task.released || task.stopResult != null) return
        task.stopResult = answer.copy(changedFiles = emptyList())
        if (!task.started) {
            // Native has not sent user code; destroying ONLY trusted bootstrap is safe cleanup.
            finish(task, RuntimeStopPolicy.stopOutcome(answer, RuntimeStopPolicy.Evidence.NOT_DISPATCHED))
            return
        }
        try {
            task.proxy?.postMessage(json.encodeToString(RuntimeStopMessage(nativeToken = task.nativeToken, workerToken = task.workerToken)))
        } catch (_: Exception) { /* The per-task watchdog still requests renderer termination. */ }
        task.stopWatchdog = scope.launch {
            delay(250) // Give this trusted main page first chance to call Worker.terminate().
            if (task.released) return@launch
            val accepted = try {
                val renderer = if (Build.VERSION.SDK_INT >= 30)
                    task.view?.webViewRenderProcess ?: (task.renderer as? WebViewRenderProcess) else null
                renderer?.terminate() == true
            } catch (_: Exception) { false }
            if (task.released) return@launch // A provider may deliver gone/ACK during the native call.
            if (!accepted) {
                reportUnconfirmed(task)
                return@launch
            }
            // terminate() true means request accepted, not this or any sibling worker proven dead.
            // Never identify shared processes by Java-wrapper identity. Others stop independently.
            requestSiblingStops(task, "Sibling renderer termination was requested; awaiting this task's own stop proof")
            delay(1_000)
            if (!task.released) reportUnconfirmed(task)
        }
    }

    private fun activeTasks(): List<Task> = tasks.values.toList() + listOfNotNull(rendererProbe)

    private fun requestSiblingStops(source: Task, message: String) {
        activeTasks().filterNot { it === source }.forEach { sibling ->
            requestStop(sibling, runtimeFailure(sibling.request.id, RuntimeResultStatus.ENGINE_ERROR, message))
        }
    }

    private fun rendererLost(source: Task, callbackView: WebView?, message: String) {
        if (source.released) return // Stale callback from an already cleaned-up view.
        val action = RuntimeStopPolicy.rendererLossAction(
            isCallbackView = callbackView != null && callbackView === source.view,
            relationship = RuntimeStopPolicy.RendererRelationship.UNKNOWN,
        )
        if (action == RuntimeStopPolicy.RendererLossAction.FINISH_PROVEN_VIEW) {
            val answer = source.stopResult ?: runtimeFailure(source.request.id, RuntimeResultStatus.ENGINE_ERROR, message)
            finish(source, RuntimeStopPolicy.stopOutcome(answer, RuntimeStopPolicy.Evidence.OWN_VIEW_RENDERER_GONE),
                RuntimeStopPolicy.Evidence.OWN_VIEW_RENDERER_GONE)
        } else requestStop(source, runtimeFailure(source.request.id, RuntimeResultStatus.ENGINE_ERROR, "Renderer exit callback did not identify this task's view"))
        // A/B may be shared, different or unknown. Only each one's OWN ACK/gone may release it.
        requestSiblingStops(source, "Another runtime renderer exited; awaiting this task's own stop proof")
    }

    private fun reportUnconfirmed(task: Task): RuntimeResult {
        check(!task.released && task.started)
        task.quarantined = true
        quarantineReason = RuntimeStopPolicy.UNCONFIRMED_MESSAGE
        mutableState.value = mutableState.value.copy(executionGated = true, javascriptAvailable = false,
            pythonAvailable = false, reason = quarantineReason)
        val answer = RuntimeStopPolicy.stopOutcome(
            task.stopResult ?: runtimeFailure(task.request.id, RuntimeResultStatus.ENGINE_ERROR, "Stop proof missing"),
            RuntimeStopPolicy.Evidence.UNCONFIRMED,
        )
        // Notify the awaiting caller, but RETAIN task/view/proxy/timers/admission for late proof.
        // Never cache this as terminal or use destroy() as an interruption fallback.
        task.deferred.complete(answer)
        requestSiblingStops(task, "Runtime quarantined after unconfirmed interruption; awaiting this task's own stop proof")
        return answer
    }

    private fun finish(
        task: Task,
        answer: RuntimeResult,
        evidence: RuntimeStopPolicy.Evidence = RuntimeStopPolicy.Evidence.NOT_DISPATCHED,
    ) {
        if (task.released) return
        check(RuntimeStopPolicy.mayReleaseAdmission(evidence) &&
            (!task.started || evidence != RuntimeStopPolicy.Evidence.NOT_DISPATCHED)) {
            "Dispatched runtime cleanup requires actual per-task interruption proof"
        }
        val terminalAnswer = if (answer.status == RuntimeResultStatus.CANCELLED)
            answer.copy(changedFiles = emptyList()) else answer
        task.released = true
        task.watchdog?.cancel()
        task.stopWatchdog?.cancel()
        if (task.probeOnly) {
            if (rendererProbe === task) rendererProbe = null
        } else {
            if (tasks[task.request.id] === task) tasks.remove(task.request.id)
            terminalResults[task.request.id] = terminalAnswer
            while (terminalResults.size > 64) terminalResults.remove(terminalResults.keys.first())
        }
        val view = task.view
        task.view = null
        task.proxy = null
        if (view != null) {
            // Only no-dispatch cleanup, this task's authenticated ACK, or THIS view's gone callback.
            try { WebViewCompat.removeWebMessageListener(view, "NativeRuntime") } catch (_: Exception) {}
            try { view.stopLoading(); view.destroy() } catch (_: Exception) {}
        }
        task.terminal.complete(terminalAnswer)
        task.deferred.complete(terminalAnswer) // May already contain the earlier unconfirmed notification.
    }

    private fun response(task: Task, uri: Uri?): WebResourceResponse {
        if (uri == null || uri.scheme != "https" || uri.host != Uri.parse(task.origin).host || uri.port != -1 ||
            uri.encodedQuery != null || uri.encodedFragment != null || uri.toString() != task.origin + uri.encodedPath) return denied()
        val path = uri.encodedPath
        val asset = when (path) {
            "/main.html" -> "main.html"
            "/bootstrap.js" -> "bootstrap.js"
            "/worker.js" -> "worker.js"
            else -> null
        }
        val mime: String
        val input: java.io.InputStream
        if (asset != null) {
            mime = if (asset.endsWith(".html")) "text/html" else "application/javascript"
            input = try { context.assets.open("runtime/$asset") } catch (_: Exception) { return denied() }
        } else {
            if (task.request.language != RuntimeLanguage.PYTHON || path == null || !path.startsWith("/python/")) return denied()
            val name = path.removePrefix("/python/")
            input = try { installer.openVerifiedFile(name) } catch (_: Exception) { null } ?: return denied()
            mime = when {
                name.endsWith(".js") || name.endsWith(".mjs") -> "application/javascript"
                name.endsWith(".wasm") -> "application/wasm"
                name.endsWith(".json") -> "application/json"
                else -> "application/octet-stream"
            }
        }
        return WebResourceResponse(mime, if (mime.startsWith("text/") || mime == "application/javascript" || mime == "application/json") "UTF-8" else null,
            200, "OK", mapOf(
                "Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff", "Referrer-Policy" to "no-referrer",
                // A worker inherits its own response policy: even saved original constructors
                // cannot create nested workers. Only the trusted main page may create worker.js.
                "Content-Security-Policy" to if (path == "/worker.js") WORKER_CSP else CSP,
                "Cross-Origin-Resource-Policy" to "same-origin",
            ), input)
    }

    private fun denied() = deniedResponse()
    private fun installServiceWorkerDenyPolicy() {
        // Process-global because Android service workers are process-global. App has no other WebViews.
        ServiceWorkerController.getInstance().apply {
            serviceWorkerWebSettings.apply { blockNetworkLoads = true; allowFileAccess = false; allowContentAccess = false }
            setServiceWorkerClient(object : ServiceWorkerClient() {
                override fun shouldInterceptRequest(request: WebResourceRequest?) = deniedResponse()
            })
        }
    }
    companion object {
        private const val CSP = "default-src 'none'; script-src 'self' 'unsafe-eval' 'wasm-unsafe-eval'; worker-src 'self'; connect-src 'self'; img-src 'none'; style-src 'none'; frame-src 'none'; object-src 'none'; base-uri 'none'; form-action 'none'"
        private const val WORKER_CSP = "default-src 'none'; script-src 'self' 'unsafe-eval' 'wasm-unsafe-eval'; worker-src 'none'; connect-src 'self'; img-src 'none'; style-src 'none'; frame-src 'none'; object-src 'none'; base-uri 'none'; form-action 'none'"
        private fun deniedResponse() = WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden",
            mapOf("Cache-Control" to "no-store", "Content-Security-Policy" to "default-src 'none'"), ByteArrayInputStream("Offline runtime URL denied".toByteArray(Charsets.UTF_8)))
    }
}
