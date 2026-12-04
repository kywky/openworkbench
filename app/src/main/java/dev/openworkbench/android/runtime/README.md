# Offline on-phone runtime integration

This implementation is an Android System WebView **classic Web Worker** provider.
It is not Node, an Android SDK, a subprocess terminal, proot, or a shell bridge.
JavaScript uses indirect global eval in the worker; Python uses the unmodified
Pyodide 0.27.7 classic loader and its CPython 3.12.7 wasm32/MEMFS interpreter.
Only the small authored bootstrap/worker, manifest and notice ship in the APK.
The exact six Python files (13,863,019 bytes) install on demand.

## Parent-owned integration

Add `implementation("androidx.webkit:webkit:1.13.0")` to the app dependencies.
Construct one `LocalRuntimeManager(applicationContext)` for the app. Existing
AppData/controller/AgentBridge/UI/Gradle/manifest were not modified here.

```kotlin
val runtime = LocalRuntimeManager(applicationContext)
val status: RuntimeStatus = runtime.inspect()
val installed: RuntimeStatus = runtime.installPython { progress ->
    // This callback runs on IO: marshal to UI if necessary.
}
val answer: RuntimeResult = runtime.run(
    RuntimeRequest(
        id = "task_123", language = RuntimeLanguage.PYTHON,
        code = "print('hello')\n6 * 7",
        files = mapOf("src/example.py" to "print(42)"),
        timeoutMs = 30_000,
    )
)
runtime.cancel("task_123")
```

Public API:

- `val state: StateFlow<RuntimeStatus>` starts unchecked/unavailable.
- `suspend inspect(): RuntimeStatus` verifies installed file sizes/digests and
  the actual provider/capabilities/multiprocess gate, without running user code.
  It loads one trusted bootstrap-only page (no worker or user code), requires a
  non-null native renderer after exact main-frame READY and onPageFinished, and
  checks real Worker/structuredClone/WebAssembly baseline features before advertising
  availability. RuntimeStatus workerSupported/structuredCloneSupported/webAssemblySupported
  are null until this actual check. Python availability requires all three plus a
  verified installed runtime; an old provider can support JavaScript but not Python.
- `suspend installPython(progress: (RuntimeInstallProgress) -> Unit = {}): RuntimeStatus`
  installs only the pinned release; installation failures are explicit in reason.
  Cancellation throws the usual coroutine CancellationException and cleans staging.
- `suspend run(request: RuntimeRequest): RuntimeResult` performs no implicit install.
  Admission, inspection and execution count toward the native wall deadline.
  Suspends awaiting messages; never blocks the UI with an interpreter wait.
- `cancel(id: String)` requests asynchronous stopping; calling it is not interruption proof.
- `cancelAndWait(id, timeoutMs=2000)` obtains bounded actual ACK/gone/terminal evidence; an `ENGINE_ERROR` interruption_UNCONFIRMED response is not a completed cancellation.
- `hasPendingTermination(id)`, `terminalResult(id)` and `awaitTerminalResult(id)` distinguish retained reservations from actual proven terminal results, and allow read-only late-proof reconciliation.
- `close()` gates new runs and requests each active task's own stop. Only that task's ACK/result, its own renderer-gone callback, or no-dispatch proof releases it. Unconfirmed interruption retains the view, listener and admission under sticky quarantine; loss of one renderer never proves another stopped.
- Native START uses a separate 2MiB UTF-8/character bound before dispatch; result/stop messages remain 1MiB. Worker response CSP uses `worker-src 'none'`, while trusted main may create its one worker. Exposed persistent-storage/OPFS/IDB/cache/cookie/legacy APIs are denied through both reachable own and prototype entry points; unsealable originals reject the provider before user code.

The parent must implement **RUN approval before calling run**, explicitly select
input snapshots, persist task/result metadata, and separately grant publication
or application of any private output/artifact. Runtime code never accesses
AppData, preferences, Android keystores, vault keys, repository handles or app HTTP
clients. Do not infer commands executed, tests passed, or artifact correctness
from stdout, `SUCCESS`, result strings, or nonces. `exitCode` is always null:
there is no OS process exit to report.

## Supported code and virtual files

- JavaScript: `console.log/info/debug/warn/error`, standard worker language APIs,
  and `workspace.readText(path)`, `writeText(path, text)`, `deleteFile(path)`,
  `listFiles()`. Code is a script; Promise-valued final expressions are awaited.
  Top-level `await` syntax is not supported: use an async function/IIFE expression.
  No CommonJS/Node imports, DOM, native interface, shell, or host filesystem.
- Python: standard library and the pinned runtime's built-in packages only.
  Current directory is `/workspace`; `open('src/example.py')` reads granted MEMFS
  input, and ordinary text writes under that directory become explicit artifacts.
  `/` is the worker's MEMFS, **not** Android's filesystem. Symlink/nonregular/binary
  artifacts and invalid paths are rejected. No optional wheels/micropip/network
  package downloads. `import js` sees worker globals only, not a DOM/native bridge.
- Relative paths deliberately use ASCII alphanumeric/underscore-started segments
  with subsequent alphanumeric/underscore/dot/hyphen characters. No hidden paths,
  traversal, `.git`, key formats, secrets, credentials, controls or encoded paths.
- Max 30 input files, 128KiB total input UTF-8 including paths; 48KiB code;
  timeout 100..60,000ms; 128KiB total stdout/stderr/result/artifact/diagnostic output.
  Oversized output yields `OUTPUT_LIMIT`, without partially publishable artifacts.
  Text artifacts are returned only after successful evaluation and a validated
  workspace snapshot. Error/cancel/timeout results deliberately do not publish
  partial filesystem changes.

## Isolation, watchdog and limits

Execution is always denied on API 26-29, including low-memory/32-bit in-process
WebView configurations. On API 30+, both origin-scoped `WEB_MESSAGE_LISTENER` and
verified multiprocess WebView are required. An explicitly supported MULTI_PROCESS
query returning false (or failing) always denies execution. A missing deprecated
feature bit is handled only by actual native renderer verification, never by an
in-process fallback. Every task also requires a non-null WebViewRenderProcess
after trusted page load and READY, before any RuntimeStartMessage is sent. READY
contains only fixed checked capability booleans, never request/code/files/tokens.
Python additionally requires structuredClone and WebAssembly baseline checks both
in trusted main READY before forwarding user data and in the worker before loading
Pyodide or executing Python. Actual engine initialization can still reject unsupported
WASM features explicitly; these baseline checks are not full engine certification.
Unsupported providers return explicit
`UNAVAILABLE`/`ENGINE_ERROR`; JavaScript/Python functionality is not asserted merely
because a provider package exists. A runtime load/code error is never fabricated
as success.

Each admitted request has a new unguessable HTTPS `t-….runtime.invalid` origin,
WebView, classic Worker, native nonce and worker nonce. No user strings are
interpolated into HTML/JavaScript; bounded structured JSON initializes the page and
worker. The native nonce remains in the trusted main frame; the worker nonce is a
private strict lexical binding. Pristine messaging functions are captured before
indirect user eval, and both nonces plus the result id and exact main-frame origin
bind one result. Primordial constructors/prototype ROOTS stay frozen and global
constructor references/JSON/Reflect stay locked. Original writable+configurable
prototype DATA slots (constructor/toString/etc) use nonconfigurable accessors that
return captured pristine values, reject root mutation, but allow a descendant to
create its own ordinary data-property shadow via captured defineProperty. This
preserves normal JavaScript/PyProxy own-property assignment without allowing
Object.prototype.toJSON additions or prototype-root poisoning. Existing accessor
slots and originally readonly/nonconfigurable slots are not loosened.
Pinned Pyodide's numeric Error.stackTraceLimit writes are narrowly supported by a
private-backed nonconfigurable accessor; Error itself/prototype remain frozen and
prepareStackTrace cannot be replaced. Pristine messaging/nonces are unchanged.
Nonces prevent confusion, **not** hostile output or engine exploits.

WebView routing explicitly returns 403 for every unknown/external URL, never null
network fallback. Only exact trusted bootstrap names and freshly checksum-verified
pinned Python files are served. File/content access, navigation, new windows,
downloads, geolocation, media permissions, cookies, DOM storage, form persistence
and service-worker resource loads are disabled; CSP permits only local script/WASM
and pinned local resource fetching. JavaScript eval/WASM require CSP unsafe-eval;
that is confined to the isolated worker, with no user code in the main document.

Worker termination happens in the trusted main page before any result/stop ACK.
A native wall/renderer-unresponsive watchdog gives Worker.terminate first chance,
then uses API29+ native renderer.terminate if no ACK arrives within 250ms.
All views handle onRenderProcessGone; because renderers may be shared, a renderer
loss conservatively cancels all siblings. `WebView.destroy()` is cleanup, never an
assertion that malicious JS has stopped. If native interruption cannot be confirmed,
the manager closes/gates further runs and says a restart is needed.

Admission is immediate and bounded: JavaScript 2, Python 1, including pending
inspections. At most one additional trusted bootstrap-only renderer probe (no
worker/user code) is serialized for capability inspection. These quotas and
text/files/output caps are not an OS hard memory
limit. Malicious WASM/JS allocation can still cause renderer/OOM failure, and the
Android/WebView engine sandbox remains part of the trust boundary. No portable
per-task OS memory cap is promised.

Cookie and ServiceWorkerController deny settings are process-global. The existing
app has no other WebViews. If a future feature adds authenticated WebViews, isolate
runtime in a separate dedicated process/profile or coordinate these settings; do
not relax this runtime's no-network/no-cookie policy for another feature.

## Verification scope

Pure core tests cover request validation, immutable snapshots, actual shipped
manifest pins and strict bounded result/nonces/artifact parsing. Node-compatible
worker tests cover the authored VFS and actual indirect JS eval in an isolated VM:

```sh
node --test app/src/test/js/runtime/worker.test.cjs
```

These are not evidence of Android WebView/WASM execution. Parent owns Gradle/Node
runs and pinned-engine smoke validation. On-device tests must additionally verify
classic Worker loading with blockNetworkLoads/interception, actual provider gates,
Python stdout/return/MEMFS artifacts, unknown URL denial, infinite-loop timeout,
allocation/renderer loss, cancellation and shared-renderer sibling behavior.

MPL-2.0/PSF notice and fixed upstream source links ship in the runtime notice asset.
Pyodide/CPython package files remain unmodified; authored bootstrap code is separate.
