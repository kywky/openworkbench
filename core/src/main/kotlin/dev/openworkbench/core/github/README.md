# GitHub core integration

Package: `dev.openworkbench.core.github`; Kotlin JVM 17, no Android APIs.

## Client and read models

```kotlin
val github = GithubClient(token = { secureTokenStore.read() })
val me: GithubUser = github.user().value
val repos = github.ownedRepos(PageRequest(page = 1, perPage = 30))
val next = repos.nextPage // null means no trusted next-page link
val search = github.searchRepos("language:Kotlin", sort = "stars", order = "desc")
```

`GithubResponse<T>` retains `GithubMetadata(status, requestId, rateLimit)`.
`GithubPage<T>` also retains page/nextPage/previousPage, search totalCount and
incompleteResults. Pages are explicit; no hidden unbounded collection or retries.
Rate-limit errors have `GithubApiException.info.kind == RATE_LIMIT` and numeric
remaining/resetEpochSeconds/retryAfterSeconds metadata. Raw error response bodies,
URLs and exception causes are deliberately not included.

Read APIs: `user`, `ownedRepos`, `starredRepos`, `searchRepos`, `repository`,
`readme`, `contents`, `branches`, `branch`, `ref`, `commits`, `commit`, `compare`,
`isStarred`, `topics`, `workflows`, `workflow`, `runs`, `run`, `jobs`.
Repository models include private/fork/parent/source/defaultBranch/license/topics,
archived/visibility, language, updatedAt, pushedAt and nullable permissions. Missing permission
metadata is unknown, not evidence of write access. updatedAt is not code-push time.
Contents return File or Directory; content remains GitHub's encoded payload.
The client never follows download URLs with Authorization.

## Writes: never collapse these outcomes into Boolean success

```kotlin
when (val result = github.createBranch(owner, repo, branch, fullBaseSha)) {
    is GithubWriteResult.Completed -> showConfirmed(result.value, result.metadata)
    is GithubWriteResult.Accepted -> showPending(result.metadata)
    is GithubWriteResult.Unknown -> showNeedsReadVerification(result.error)
    is GithubWriteResult.Rejected -> showRejected(result.error)
}
```

- Completed means the synchronous REST write returned a successful documented
  status with decodable data (or a successful no-content result).
- Accepted means asynchronous work/command acknowledgement, not business completion.
  Fork creation and action rerun/cancel/dispatch always use Accepted on HTTP success.
- Unknown means a transport timeout/disconnect, oversized/malformed success response,
  HTTP 408/5xx, or ambiguous partial batch stage. The write may already have happened.
  Never replay automatically. Coroutine cancellation propagates CancellationException
  and cancels Call; a cancelled write is also not evidence that the server did nothing.
- Rejected retains authentic HTTP/rate-limit information, or identifies a local guard.

Write APIs: `createBranch`, `star`, `unstar`, `createFork`, `mergeUpstream`,
`updateRepository`, `updateTopics`, `rerun`, `cancelRun`, `dispatchWorkflow`,
`batchCommit`, `createPullRequest`.
Repository updates leave null fields unchanged; empty description/homepage clears them.
Visibility is GithubVisibility.PUBLIC/PRIVATE. Topics are validated lowercase names.
PR head supports `owner:branch`; URLs/numbers/SHA come from GitHub responses.

## Forks: create once, verify through GETs

`createFork(owner, name, destinationOwner?, organization?, newName?, defaultBranchOnly)`
first reads the destination. An existing matching fork is returned without POST;
a different repository/parent is rejected. Personal destinationOwner, when explicitly
provided, must match the current authenticated login; organization must match destination.
An existing fork without parent metadata is pending, not proof of readiness.

After Accepted **or Unknown**, use `verifyForkReady(destinationOwner, forkName,
upstreamOwner, upstreamName, branch?)`, or bounded/cancellable `awaitForkReady(...)`.
These functions only issue GET requests: repository parent identity and branch ref SHA
must both be present. Outcomes are Ready(repository, branch, sha), Pending, Mismatch,
or Failed. A missing repository/branch can be asynchronous propagation. No polling
function can create/re-create a fork or merge upstream. Merge-upstream 409 returns a
CONFLICT rejection; protected/non-fast-forward rejection is not bypassed.

## Batch commit safety

`batchCommit(owner, name, branch, baseSha, message, edits)` requires a full 40-digit
base SHA and unique validated relative paths. UTF-8 content writes a blob; null deletes.
Default limits: 100 files, 1 MiB/file, 4 MiB total; response limit is 8 MiB (hard maximum
16 MiB, configurable downwards through GithubLimits).

The client checks branch SHA before any write, reads the base Git commit and full
recursive tree, rejects truncated trees/unsupported paths, preserves existing 100644
and 100755 modes, and rejects editing symlinks, submodules, directories or paths
beneath a non-directory. New files use 100644. It creates blobs, a tree with base_tree,
and a commit with exactly one parent (baseSha). Before PATCH it re-reads the branch,
then updates the ref with force=false. Unknown/rejected final stages retain attemptedSha
and the authentic commit resourceUrl for read-only investigation. Failed attempts may
leave unreachable Git objects; no destructive cleanup is attempted.

**REST is not atomic exact-SHA compare-and-swap.** A concurrent divergent descendant
is rejected by non-force update, but a narrow race that moves the ref to an ancestor
can still fast-forward. The guards do not claim atomicity. No force update is offered.

## Device authentication

```kotlin
val auth = GithubDeviceAuth(clientId = configuredOAuthAppClientId)
val code = auth.requestCode(setOf("repo", "workflow")).value
// Display code.userCode and code.verificationUri; user authorizes in their browser.
when (val result = auth.poll(code) { event -> displayPollingState(event) }) {
    is GithubDevicePollResult.Authorized -> secureTokenStore.save(result.token.accessToken)
    GithubDevicePollResult.Expired -> showExpired()
    GithubDevicePollResult.Denied -> showDenied()
    is GithubDevicePollResult.Failed -> showError(result.error)
}
```

The user/developer must configure their own GitHub OAuth App client ID and enable
device flow. No embedded/borrowed ID, client secret, password or token persistence.
Device endpoints are github.com/login/device/code and /login/oauth/access_token,
not api.github.com; requests use JSON and never API Authorization headers.
Polling waits the supplied interval even before the first request, honors pending,
increases the interval by five seconds permanently for slow_down, uses monotonic expiry
including code-request latency, and propagates cancellation during delays or calls.
Device-code/token toString representations redact credentials. Scopes are returned
for UI inspection; granted scope does not guarantee every repository permission.

## Transport guarantees and tests

HTTPS is required except explicit loopback test origins (localhost/127.0.0.1/::1).
The configured baseUrl is the explicit trusted API origin; Enterprise base paths work.
Authorization is used only there. Redirects, authenticators and supplied HTTP
interceptors are removed; supplied TLS/timeouts/dispatcher/proxy settings remain.
retryOnConnectionFailure(false) is enforced. A network guard also prevents OkHttp's
special 503 Retry-After:0 retry. No application-level write retries exist.
Every response, including errors, is streamed under the byte cap; redirects are errors.
Path segments are encoded individually and traversal/control characters are rejected.

MockWebServer tests cover API headers, private metadata, trusted pagination, real
search sorting, primary/secondary rate limits, redirects, connection loss/timeouts,
503 no-replay, response limits, cancellation, traversal/encoding, accepted/existing/
unknown forks and GET-only readiness, merge conflict, both commit guards, executable
modes/deletions/types/truncation, non-force ref update, unknown final stages, async action
acknowledgement, real PR URL, configured device ID/no secret, polling/slow-down/expiry/
denial/cancellation and credential redaction. Parent runs Gradle/toolchain validation.
