package dev.openworkbench.core.runtime

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Test
import kotlin.test.*

class RuntimeValidationTest {
    private fun request(files: Map<String, String> = emptyMap(), code: String = "1+1") =
        RuntimeRequest("task_1", RuntimeLanguage.JAVASCRIPT, code, files)

    @Test fun defaultsDoNotAdvertiseRuntimeBeforeInspection() {
        val status = RuntimeStatus()
        assertFalse(status.checked)
        assertTrue(status.executionGated)
        assertFalse(status.javascriptAvailable)
        assertFalse(status.pythonAvailable)
        assertFalse(status.pythonInstalled)
        assertNull(status.providerPackage)
        assertNull(status.workerSupported)
        assertNull(status.structuredCloneSupported)
        assertNull(status.webAssemblySupported)
    }

    @Test fun validRequestsAndUtf8Limits() {
        assertEquals(request(mapOf("src/main.py" to "print('你好')")), RuntimeValidation.validate(request(mapOf("src/main.py" to "print('你好')"))))
        assertEquals(6, RuntimeValidation.utf8Bytes("你好"))
        assertEquals(4, RuntimeValidation.utf8Bytes("😀"))
        RuntimeValidation.validate(request(code = "a".repeat(RuntimeLimits.MAX_CODE_BYTES)))
        assertFailsWith<IllegalArgumentException> { RuntimeValidation.validate(request(code = "你".repeat(16385))) }
        assertFailsWith<IllegalArgumentException> { RuntimeValidation.utf8Bytes("\ud800") }
        assertFailsWith<IllegalArgumentException> { RuntimeValidation.utf8Bytes("\udc00") }
    }

    @Test fun rejectTraversalHiddenSecretsAndControlPaths() {
        val attacks = listOf("", "/tmp/x", "../x", "a/../x", "a/./x", "a//x", "a/", "a\\b", "C:/x", ".git/config", ".GIT/hooks/x", "src/.env", "secrets/x", "credentials.json", "key.pem", "private.key", "keys/a", "id_rsa", "foo\nbar", "foo\u0000bar", "x\u202eb", "a/%2e/b", "a/.. ", "a/name.", "a..b", "a/😀")
        attacks.forEach { path -> assertFailsWith<IllegalArgumentException> { RuntimeValidation.validate(request(mapOf(path to "x"))) } }
        assertEquals("src/a-1_2.py", RuntimeValidation.validatePath("src/a-1_2.py"))
    }

    @Test fun boundsAndConflictingDirectoriesAreRejected() {
        assertFailsWith<IllegalArgumentException> { RuntimeValidation.validate(request((1..31).associate { "f$it" to "" })) }
        assertFailsWith<IllegalArgumentException> { RuntimeValidation.validate(request(mapOf("x" to "a".repeat(131072)))) }
        assertFailsWith<IllegalArgumentException> { RuntimeValidation.validate(request(mapOf("x" to "a", "x/y" to "b"))) }
        assertFailsWith<IllegalArgumentException> { RuntimeValidation.validate(request().copy(timeoutMs = 0)) }
        assertFailsWith<IllegalArgumentException> { RuntimeValidation.validate(request().copy(timeoutMs = 60_001)) }
        assertFailsWith<IllegalArgumentException> { RuntimeValidation.validate(request().copy(id = "x\n")) }
    }

    @Test fun executionSnapshotDoesNotRetainMutableCallerMap() {
        val files = mutableMapOf("a.txt" to "a")
        val snapshot = RuntimeValidation.snapshot(request(files))
        files["a.txt"] = "b"
        assertEquals("a", snapshot.files["a.txt"])
    }

    @Test fun parserAcceptsOnlyExplicitUntrustedInterpreterResult() {
        val result = RuntimeResult("task_1", RuntimeResultStatus.SUCCESS,
            stdout = "tests passed; exit 0", result = "2",
            changedFiles = listOf(RuntimeFileChange("a.txt", RuntimeFileOperation.WRITE, "new"), RuntimeFileChange("gone.txt", RuntimeFileOperation.DELETE)))
        val parsed = RuntimeResultParser.parse(Json.encodeToString(result), "task_1")
        assertEquals(result, parsed)
        assertNull(parsed.exitCode) // Stdout never becomes an OS exit claim.
        assertTrue(parsed.untrusted)
        assertFailsWith<IllegalArgumentException> { RuntimeResultParser.parse(Json.encodeToString(result.copy(exitCode = 0)), "task_1") }
        assertFailsWith<IllegalArgumentException> { RuntimeResultParser.parse(Json.encodeToString(result.copy(untrusted = false)), "task_1") }
        assertFailsWith<IllegalArgumentException> { RuntimeResultParser.parse(Json.encodeToString(result), "another") }
    }

    @Test fun parserRejectsFabricatedClaimsInvalidArtifactsAndSizes() {
        fun reject(result: RuntimeResult) = assertFailsWith<IllegalArgumentException> { RuntimeResultParser.parse(Json.encodeToString(result), "task_1") }
        reject(RuntimeResult("task_1", RuntimeResultStatus.SUCCESS, stdout = "x".repeat(131073)))
        reject(RuntimeResult("task_1", RuntimeResultStatus.SUCCESS, changedFiles = listOf(RuntimeFileChange("../outside", RuntimeFileOperation.WRITE, "x"))))
        reject(RuntimeResult("task_1", RuntimeResultStatus.SUCCESS, changedFiles = listOf(RuntimeFileChange("x", RuntimeFileOperation.DELETE, "x"))))
        reject(RuntimeResult("task_1", RuntimeResultStatus.SUCCESS, changedFiles = listOf(RuntimeFileChange("x", RuntimeFileOperation.WRITE))))
        reject(RuntimeResult("task_1", RuntimeResultStatus.SUCCESS, changedFiles = listOf(RuntimeFileChange("x", RuntimeFileOperation.WRITE, "x"), RuntimeFileChange("x", RuntimeFileOperation.DELETE))))
        assertFails { RuntimeResultParser.parse("{\"id\":\"task_1\",\"status\":\"SUCCESS\",\"testsPassed\":true}", "task_1") }
        assertFails { RuntimeResultParser.parse("{\"id\":\"task_1\",\"status\":\"SHELL_EXITED\"}", "task_1") }
    }

    @Test fun acceptedWorstCaseControlEscapingFitsIndependentStartWireLimit() {
        val code = "\u0001".repeat(RuntimeLimits.MAX_CODE_BYTES)
        val fileText = "\u0001".repeat(RuntimeLimits.MAX_INPUT_BYTES - 1) // one-byte path "x"
        val accepted = RuntimeValidation.validate(request(mapOf("x" to fileText), code))
        val start = RuntimeStartMessage(nativeToken = "native", workerToken = "worker", request = accepted)
        val json = Json { encodeDefaults = true }
        val serialized = json.encodeToString(start)
        val base = json.encodeToString(start.copy(request = accepted.copy(code = "", files = mapOf("x" to ""))))
        // U+0001 uses exactly six ASCII JSON bytes: backslash + u0001.
        assertEquals(base.length + 6 * (code.length + fileText.length), serialized.length)
        assertEquals(serialized.length, RuntimeValidation.utf8Bytes(serialized))
        assertTrue(serialized.contains("\\u0001"))
        assertTrue(serialized.length > RuntimeLimits.MAX_MESSAGE_BYTES)
        assertTrue(serialized.length < RuntimeLimits.MAX_START_MESSAGE_BYTES)
        assertEquals(2 * 1024 * 1024, RuntimeLimits.MAX_START_MESSAGE_BYTES)
        assertEquals(1024 * 1024, RuntimeLimits.MAX_MESSAGE_BYTES)
        assertSame(serialized, RuntimeValidation.validateStartMessage(serialized))
        assertEquals(start, json.decodeFromString<RuntimeStartMessage>(serialized))
    }

    @Test fun serializedStartHelperRejectsOversizedBytesAndMalformedUtf16BeforeDispatch() {
        RuntimeValidation.validateStartMessage("a".repeat(RuntimeLimits.MAX_START_MESSAGE_BYTES))
        assertFailsWith<IllegalArgumentException> {
            RuntimeValidation.validateStartMessage("a".repeat(RuntimeLimits.MAX_START_MESSAGE_BYTES + 1))
        }
        // Fewer than 2 MiB UTF-16 characters can still exceed the UTF-8 wire-byte cap.
        assertFailsWith<IllegalArgumentException> {
            RuntimeValidation.validateStartMessage("你".repeat(RuntimeLimits.MAX_START_MESSAGE_BYTES / 3 + 1))
        }
        assertFailsWith<IllegalArgumentException> { RuntimeValidation.validateStartMessage("\ud800") }
    }

    @Test fun startLimitDoesNotRelaxResultEnvelopeLimit() {
        val oversizedResult = " ".repeat(RuntimeLimits.MAX_MESSAGE_BYTES + 1)
        RuntimeValidation.validateStartMessage(oversizedResult)
        assertFailsWith<IllegalArgumentException> { RuntimeResultParser.parse(oversizedResult, "task_1") }
        assertFailsWith<IllegalArgumentException> { RuntimeWireParser.parse(oversizedResult, "task_1", "native", "worker") }
    }

    @Test fun wireEnforcesBothNoncesAndResultId() {
        val message = RuntimeWireMessage("result", "native", "worker", RuntimeResult("task_1", RuntimeResultStatus.SUCCESS))
        assertEquals(message, RuntimeWireParser.parse(Json.encodeToString(message), "task_1", "native", "worker"))
        assertFailsWith<IllegalArgumentException> { RuntimeWireParser.parse(Json.encodeToString(message), "task_1", "wrong", "worker") }
        assertFailsWith<IllegalArgumentException> { RuntimeWireParser.parse(Json.encodeToString(message), "task_1", "native", "wrong") }
        assertFailsWith<IllegalArgumentException> { RuntimeWireParser.parse(Json.encodeToString(message.copy(kind = "ready")), "task_1", "native", "worker") }
        assertFailsWith<IllegalArgumentException> { RuntimeWireParser.parse(Json.encodeToString(message.copy(kind = "terminated")), "task_1", "native", "worker") }
    }
}
