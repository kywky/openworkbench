package dev.openworkbench.core.runtime

import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.decodeFromJsonElement

@Serializable enum class RuntimeLanguage { JAVASCRIPT, PYTHON }
@Serializable enum class RuntimeResultStatus {
    SUCCESS, CODE_ERROR, TIMED_OUT, CANCELLED, REJECTED, UNAVAILABLE, ENGINE_ERROR, OUTPUT_LIMIT
}
@Serializable enum class RuntimeFileOperation { WRITE, DELETE }

/** An explicitly granted UTF-8 snapshot, never a host path or repository handle. */
@Serializable data class RuntimeRequest(
    val id: String,
    val language: RuntimeLanguage,
    val code: String,
    val files: Map<String, String> = emptyMap(),
    val timeoutMs: Long = 30_000,
)

/** Output is untrusted data. Applying these changes requires a separate parent-owned grant. */
@Serializable data class RuntimeFileChange(
    val path: String,
    val operation: RuntimeFileOperation,
    val content: String? = null,
)

/** SUCCESS means the interpreter returned, not that tests passed or OS commands ran. */
@Serializable data class RuntimeResult(
    val id: String,
    val status: RuntimeResultStatus,
    val stdout: String = "",
    val stderr: String = "",
    val result: String? = null,
    /** Always null for this provider: no OS process was launched or exited. */
    val exitCode: Int? = null,
    val changedFiles: List<RuntimeFileChange> = emptyList(),
    val message: String? = null,
    val untrusted: Boolean = true,
)

/** Defaults deliberately do not advertise availability before an actual device check. */
@Serializable data class RuntimeStatus(
    val checked: Boolean = false,
    val apiLevel: Int? = null,
    val providerPackage: String? = null,
    val providerVersion: String? = null,
    val executionGated: Boolean = true,
    val javascriptAvailable: Boolean = false,
    val pythonInstalled: Boolean = false,
    val pythonAvailable: Boolean = false,
    val pythonVersion: String = "0.27.7",
    val installing: Boolean = false,
    val reason: String? = "Runtime has not been inspected",
    /** null until a trusted renderer capability probe actually reports these features. */
    val workerSupported: Boolean? = null,
    val structuredCloneSupported: Boolean? = null,
    val webAssemblySupported: Boolean? = null,
)

@Serializable data class RuntimeInstallProgress(
    val downloadedBytes: Long,
    val totalBytes: Long,
    val file: String? = null,
)

object RuntimeLimits {
    const val MAX_FILES = 30
    const val MAX_INPUT_BYTES = 128 * 1024
    const val MAX_CODE_BYTES = 48 * 1024
    const val MAX_OUTPUT_BYTES = 128 * 1024
    const val MAX_PATH_BYTES = 240
    /** Result/termination envelopes retain their independent 1 MiB bound. */
    const val MAX_MESSAGE_BYTES = 1024 * 1024
    /** START JSON can expand accepted UTF-8 code/files up to sixfold (control escapes). */
    const val MAX_START_MESSAGE_BYTES = 2 * 1024 * 1024
    const val MIN_TIMEOUT_MS = 100L
    const val MAX_TIMEOUT_MS = 60_000L
}

/** This policy is intentionally narrower than repository paths; no hidden/sensitive files. */
object RuntimeValidation {
    private val idPattern = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,63}")
    private val segmentPattern = Regex("[A-Za-z0-9_][A-Za-z0-9_.-]{0,79}")
    private val sensitive = setOf("secrets", "secret", "credentials", "credential", "vault", "keys", "keystore", "id_rsa", "id_ed25519", "authorized_keys", "passwd", "shadow", "token", "tokens")
    private val sensitiveSuffixes = listOf(".pem", ".key", ".p12", ".pfx", ".jks", ".keystore", ".env")

    fun utf8Bytes(value: String): Int {
        // Reject malformed UTF-16: replacement encoding would otherwise break byte accounting.
        var i = 0
        while (i < value.length) {
            val c = value[i++]
            if (c.isHighSurrogate()) {
                require(i < value.length && value[i].isLowSurrogate()) { "Invalid UTF-16 text" }
                i++
            } else require(!c.isLowSurrogate()) { "Invalid UTF-16 text" }
        }
        return value.toByteArray(Charsets.UTF_8).size
    }

    fun validatePath(path: String): String {
        require(utf8Bytes(path) in 1..RuntimeLimits.MAX_PATH_BYTES) { "Invalid virtual path length" }
        val segments = path.split('/')
        require(segments.size <= 12) { "Virtual path is too deep" }
        for (segment in segments) {
            val lower = segment.lowercase()
            require(segmentPattern.matches(segment) && !segment.endsWith('.') && !segment.contains("..")) { "Invalid relative virtual path" }
            require(lower !in sensitive && !lower.contains("secret") && !lower.contains("credential") &&
                !lower.startsWith(".git") && !lower.startsWith(".env") && sensitiveSuffixes.none(lower::endsWith)) { "Sensitive virtual path denied" }
        }
        return path
    }

    fun validate(request: RuntimeRequest): RuntimeRequest {
        require(idPattern.matches(request.id)) { "Invalid runtime request id" }
        require(request.timeoutMs in RuntimeLimits.MIN_TIMEOUT_MS..RuntimeLimits.MAX_TIMEOUT_MS) { "Invalid runtime wall timeout" }
        require(utf8Bytes(request.code) <= RuntimeLimits.MAX_CODE_BYTES) { "Code exceeds runtime limit" }
        require(request.files.size <= RuntimeLimits.MAX_FILES) { "Too many virtual files" }
        var total = 0L
        request.files.forEach { (path, text) ->
            validatePath(path)
            total += utf8Bytes(path) + utf8Bytes(text)
            require(total <= RuntimeLimits.MAX_INPUT_BYTES) { "Virtual files exceed input limit" }
        }
        // A file cannot simultaneously be a directory.
        val paths = request.files.keys
        require(paths.none { path -> paths.any { it != path && it.startsWith("$path/") } }) { "Conflicting virtual paths" }
        return request
    }

    fun snapshot(request: RuntimeRequest): RuntimeRequest = validate(request.copy(files = request.files.toMap()))

    /** Validate the EXACT serialized START before marking a task started or dispatching it.
     * Request validation alone cannot bound JSON escaping or caller-supplied envelope nonces.
     * This is a wire-size/UTF-8 helper, not a replacement for validate(request).
     */
    fun validateStartMessage(serialized: String): String {
        require(utf8Bytes(serialized) <= RuntimeLimits.MAX_START_MESSAGE_BYTES) { "Runtime START message exceeds limit" }
        return serialized
    }

    fun validateResult(result: RuntimeResult, expectedId: String): RuntimeResult {
        require(result.id == expectedId) { "Runtime result id mismatch" }
        require(result.exitCode == null && result.untrusted) { "Invalid runtime result claims" }
        require(result.changedFiles.size <= RuntimeLimits.MAX_FILES) { "Too many changed files" }
        var total = utf8Bytes(result.stdout).toLong() + utf8Bytes(result.stderr) + utf8Bytes(result.result.orEmpty()) + utf8Bytes(result.message.orEmpty())
        val seen = mutableSetOf<String>()
        result.changedFiles.forEach { change ->
            validatePath(change.path)
            require(seen.add(change.path)) { "Duplicate changed file" }
            require((change.operation == RuntimeFileOperation.WRITE) == (change.content != null)) { "Invalid file change" }
            total += utf8Bytes(change.path) + utf8Bytes(change.content.orEmpty())
        }
        require(total <= RuntimeLimits.MAX_OUTPUT_BYTES) { "Runtime output exceeds limit" }
        return result
    }
}

/** Strict bounded wire parser; authentication/one-shot binding happens in native code. */
object RuntimeResultParser {
    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = false; isLenient = false; coerceInputValues = false }
    fun parse(payload: String, expectedId: String): RuntimeResult {
        require(RuntimeValidation.utf8Bytes(payload) <= RuntimeLimits.MAX_MESSAGE_BYTES) { "Runtime message exceeds limit" }
        val root = RuntimeJsonChecks.objectOf(json, payload)
        RuntimeJsonChecks.result(root)
        return RuntimeValidation.validateResult(json.decodeFromJsonElement<RuntimeResult>(root), expectedId)
    }
}

/** Fixed capability data from trusted main bootstrap only; no request, tokens or user strings. */
@Serializable data class RuntimeReadyMessage(
    val kind: String,
    val worker: Boolean,
    val structuredClone: Boolean,
    val webAssembly: Boolean,
) {
    val pythonSupported: Boolean get() = worker && structuredClone && webAssembly
}

object RuntimeReadyParser {
    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = false; isLenient = false; coerceInputValues = false }
    fun parse(payload: String): RuntimeReadyMessage {
        require(RuntimeValidation.utf8Bytes(payload) <= 512) { "Runtime READY exceeds limit" }
        val root = RuntimeJsonChecks.objectOf(json, payload)
        RuntimeJsonChecks.ready(root)
        return json.decodeFromJsonElement<RuntimeReadyMessage>(root)
    }
}

@Serializable data class RuntimeWireMessage(
    val kind: String,
    val nativeToken: String,
    val workerToken: String,
    val result: RuntimeResult? = null,
)

/** The only accepted main-frame result envelope. Nonces prevent confusion, not hostile output. */
object RuntimeWireParser {
    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = false; isLenient = false }
    fun parse(payload: String, expectedId: String, nativeToken: String, workerToken: String): RuntimeWireMessage {
        require(RuntimeValidation.utf8Bytes(payload) <= RuntimeLimits.MAX_MESSAGE_BYTES) { "Runtime message exceeds limit" }
        val root = RuntimeJsonChecks.objectOf(json, payload)
        RuntimeJsonChecks.wire(root)
        val wire = json.decodeFromJsonElement<RuntimeWireMessage>(root)
        require(wire.nativeToken == nativeToken && wire.workerToken == workerToken) { "Runtime nonce mismatch" }
        require(wire.kind == "result" || wire.kind == "terminated") { "Invalid runtime message kind" }
        if (wire.kind == "result") RuntimeValidation.validateResult(requireNotNull(wire.result), expectedId)
        else require(wire.result == null) { "Invalid termination acknowledgement" }
        return wire
    }
}

@Serializable data class RuntimeStartMessage(
    val kind: String = "start",
    val nativeToken: String,
    val workerToken: String,
    val request: RuntimeRequest,
)

@Serializable data class RuntimeStopMessage(
    val kind: String = "stop",
    val nativeToken: String,
    val workerToken: String,
)

/** A bounded failure, never including code, input filenames, credentials or arbitrary exceptions. */
fun runtimeFailure(id: String, status: RuntimeResultStatus, message: String) =
    RuntimeResult(id = id, status = status, message = message)

@Serializable data class PythonRuntimeFile(val name: String, val bytes: Long, val sha256: String, val url: String)
@Serializable data class PythonRuntimeManifest(
    val version: String,
    val sourceMetadata: String,
    val sourceArchive: String,
    val sourceIntegrity: String,
    val files: List<PythonRuntimeFile>,
    val totalBytes: Long,
    val license: String,
    val status: String,
)

object PythonRuntimeManifestParser {
    const val VERSION = "0.27.7"
    const val TOTAL_BYTES = 13_863_019L
    const val CDN_BASE = "https://cdn.jsdelivr.net/pyodide/v0.27.7/full/"
    private val expected = linkedMapOf(
        "pyodide.js" to (14913L to "b4cb23a53aba19c221659b9fb40a2f18281d685691dc06647fb0afd0681baf98"),
        "pyodide.mjs" to (13931L to "04c052c815abb0bf2981fa38c2dfa58e3120ee5288c956df2b2a15e301782c5f"),
        "pyodide.asm.js" to (1255688L to "6b4c90de5b7172873f04f21884d0e9d2274e305fe32116558fe3e4fbe3618d51"),
        "pyodide.asm.wasm" to (10105545L to "a50dd1843f805a0b7c45b61037ee0d7b26dfe85efe0e18ef95a34ad24e401f5f"),
        "python_stdlib.zip" to (2360737L to "16611534726e5d8ac2bd8f926410b2dcb8d6f49aa24913463533b457a2115c16"),
        "pyodide-lock.json" to (112205L to "9c45b916001a750f4102fc287494f3eab215909c7535c626a20db80fd6333e2c"),
    )
    fun parse(text: String): PythonRuntimeManifest {
        require(RuntimeValidation.utf8Bytes(text) <= 16 * 1024) { "Runtime manifest too large" }
        val manifest = kotlinx.serialization.json.Json.decodeFromString<PythonRuntimeManifest>(text)
        require(manifest.version == VERSION && manifest.totalBytes == TOTAL_BYTES && manifest.license == "MPL-2.0") { "Unsupported Python runtime manifest" }
        require(manifest.sourceMetadata == "https://registry.npmjs.org/pyodide/0.27.7" &&
            manifest.sourceArchive == "https://registry.npmjs.org/pyodide/-/pyodide-0.27.7.tgz" &&
            manifest.sourceIntegrity == "sha512-RUSVJlhQdfWfgO9hVHCiXoG+nVZQRS5D9FzgpLJ/VcgGBLSAKoPL8kTiOikxbHQm1kRISeWUBdulEgO26qpSRA==") { "Runtime source mismatch" }
        require(manifest.files.size == expected.size && manifest.files.map { it.name }.toSet().size == expected.size) { "Invalid runtime file set" }
        manifest.files.forEach { file ->
            val pin = requireNotNull(expected[file.name]) { "Unknown runtime file" }
            require(file.bytes == pin.first && file.sha256 == pin.second && file.url == CDN_BASE + file.name) { "Runtime file pin mismatch" }
        }
        require(manifest.files.sumOf { it.bytes } == TOTAL_BYTES) { "Runtime manifest total mismatch" }
        return manifest
    }
}
