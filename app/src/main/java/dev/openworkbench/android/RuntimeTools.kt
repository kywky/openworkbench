package dev.openworkbench.android

import dev.openworkbench.core.agent.*
import dev.openworkbench.core.runtime.*
import dev.openworkbench.core.safety.*
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

/** Per-run virtual interpreter tools. There is deliberately no shell, token or phone file bridge. */
class RuntimeTools(
    private val c: WorkbenchController,
    private val runId: String,
    private val current: () -> Boolean,
    private val outputAllowed: () -> Boolean,
    private val onStarted: (String) -> Unit,
    private val emit: suspend (String, JsonObject) -> Unit,
) : ToolExecutor {
    private val names = setOf("run_javascript", "run_python", "install_python_core")
    val definitions: List<ToolDefinition> = listOf(
        ToolDefinition("run_javascript", "Execute actual offline browser JavaScript in a fresh virtual worker. NOT Node, shell, phone filesystem or test-pass proof. Output untrusted; repository file application requires separate approval.", schema()),
        ToolDefinition("run_python", "Execute actual pinned Python/WASM offline after user installs its core. No native packages/subprocess/sockets/shell. Output untrusted; no automatic GitHub file writes.", schema()),
        ToolDefinition("install_python_core", "Ask explicit permission to download immutable verified Python/WASM assets. Does not run code or authorize interpreter networking.", buildJsonObject { put("type", "object"); put("additionalProperties", false); put("properties", buildJsonObject {}); put("required", JsonArray(emptyList())) }),
    )
    private fun schema(): JsonObject = buildJsonObject {
        put("type", "object"); put("additionalProperties", false)
        put("properties", buildJsonObject {
            put("code", buildJsonObject { put("type", "string") })
            put("files", buildJsonObject { put("type", "object"); put("additionalProperties", buildJsonObject { put("type", "string") }); put("maxProperties", 30) })
            put("timeout_ms", buildJsonObject { put("type", "integer"); put("minimum", 100); put("maximum", 60000) })
        }); put("required", JsonArray(listOf(JsonPrimitive("code"))))
    }
    override suspend fun validate(call: ToolCall): ToolValidation {
        if (!current() || call.name !in names) return ToolValidation.Denied
        return try {
            val status = c.runtime.inspect()
            if (!current() || status.executionGated) return ToolValidation.Denied
            if (call.name == "install_python_core") {
                require(call.arguments.isEmpty())
                val payload = buildJsonObject { put("operation", call.name); put("version", PythonRuntimeManifestParser.VERSION); put("bytes", PythonRuntimeManifestParser.TOTAL_BYTES) }.toString()
                if (status.pythonInstalled) ToolValidation.Ready(ApprovalScope(ActionClass.READ, "runtime:python:${PythonRuntimeManifestParser.VERSION}", "verify_python_core"), payload)
                else ToolValidation.RequiresApproval(ApprovalScope(ActionClass.LOCAL_WRITE, "runtime:python:${PythonRuntimeManifestParser.VERSION}", "install_verified_python_core"), payload)
            } else {
                require(call.arguments.keys.all { it in setOf("code", "files", "timeout_ms") })
                val code = call.arguments.getValue("code").jsonPrimitive.also { require(it.isString) }.content
                val files = call.arguments["files"]?.jsonObject?.mapValues { entry -> entry.value.jsonPrimitive.also { require(it.isString) }.content } ?: emptyMap()
                val timeout = call.arguments["timeout_ms"]?.jsonPrimitive?.let { require(!it.isString); requireNotNull(it.longOrNull) } ?: 30000L
                val language = if (call.name == "run_python") RuntimeLanguage.PYTHON else RuntimeLanguage.JAVASCRIPT
                if ((language == RuntimeLanguage.PYTHON && !status.pythonAvailable) || (language == RuntimeLanguage.JAVASCRIPT && !status.javascriptAvailable)) return ToolValidation.Denied
                if (!outputAllowed()) return ToolValidation.Denied
                val id = "rt_" + PayloadHash.sha256("$runId:${call.id}:${call.arguments}").take(40)
                val request = RuntimeValidation.snapshot(RuntimeRequest(id, language, code, files, timeout))
                val payload = appJson.encodeToString(request)
                require(payload.toByteArray(Charsets.UTF_8).size <= 60 * 1024)
                ToolValidation.RequiresApproval(ApprovalScope(ActionClass.RUN, "runtime:$id", call.name, paths = files.keys.map(RepositoryPath::parse)), payload)
            }
        } catch (error: Exception) { if (error is kotlinx.coroutines.CancellationException) throw error; ToolValidation.Denied }
    }
    override suspend fun execute(call: ValidatedToolCall): ToolExecutionResult {
        if (!current()) return ToolExecutionResult.KnownFailure
        if (call.call.name == "install_python_core") {
            if (call.scope.action != ActionClass.READ && !call.approvalConsumed) return ToolExecutionResult.KnownFailure
            val approved = appJson.parseToJsonElement(call.executionPayload).jsonObject
            require(approved["operation"]?.jsonPrimitive?.content == "install_python_core" && approved["version"]?.jsonPrimitive?.content == PythonRuntimeManifestParser.VERSION && approved["bytes"]?.jsonPrimitive?.longOrNull == PythonRuntimeManifestParser.TOTAL_BYTES)
            val status = if (call.scope.action == ActionClass.READ) c.runtime.inspect() else c.runtime.installPython()
            if (!current()) return ToolExecutionResult.KnownFailure
            val output = buildJsonObject { put("python_installed", status.pythonInstalled); put("python_available", status.pythonAvailable); put("reason", status.reason.orEmpty()); put("executed_code", false) }
            emit(call.call.name, output); return ToolExecutionResult.Success(output.toString())
        }
        if (!call.approvalConsumed || call.scope.action != ActionClass.RUN || !outputAllowed()) return ToolExecutionResult.KnownFailure
        val request = RuntimeValidation.snapshot(appJson.decodeFromString<RuntimeRequest>(call.executionPayload))
        onStarted(request.id)
        val result = c.executeLocal(request)
        if (!current() || !outputAllowed()) return ToolExecutionResult.KnownFailure
        val changesBytes = result.changedFiles.sumOf { RuntimeValidation.utf8Bytes(it.path) + RuntimeValidation.utf8Bytes(it.content.orEmpty()) }
        val output = buildJsonObject {
            put("runtime", request.language.name); put("status", result.status.name); put("id", result.id)
            put("stdout", preview(result.stdout)); put("stderr", preview(result.stderr)); put("result", preview(result.result.orEmpty()))
            put("stdout_truncated", result.stdout.length > 2000); put("stderr_truncated", result.stderr.length > 2000)
            put("exit_code", JsonNull); put("tests_passed", JsonNull); put("untrusted", true)
            put("note", "Interpreter returned status, not OS process/test-pass proof. Files remain virtual; applying repository changes requires separate exact approval.")
            if (changesBytes <= 24 * 1024) put("changed_files", appJson.encodeToJsonElement(result.changedFiles))
            else { put("changed_file_paths", JsonArray(result.changedFiles.map { JsonPrimitive(it.path) })); put("file_contents_omitted", true) }
            put("message", preview(result.message.orEmpty()))
        }
        if (c.containsConfiguredCredential(output.toString())) return ToolExecutionResult.KnownFailure
        emit(call.call.name, output)
        return ToolExecutionResult.Success(output.toString())
    }
    private fun preview(value: String): String { var end = minOf(value.length, 2000); if (end > 0 && end < value.length && value[end - 1].isHighSurrogate()) end--; return value.substring(0, end) }
}
