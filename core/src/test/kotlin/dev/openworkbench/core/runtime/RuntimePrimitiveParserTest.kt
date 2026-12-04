package dev.openworkbench.core.runtime

import org.junit.Test
import kotlin.test.*

class RuntimePrimitiveParserTest {
    private val result = """{"id":"task_1","status":"SUCCESS","stdout":"","stderr":"","result":null,"exitCode":null,"changedFiles":[],"message":null,"untrusted":true}"""
    private fun wire(result: String) = """{"kind":"result","nativeToken":"native","workerToken":"worker","result":$result}"""

    @Test fun resultAndWireUntrustedFlagsCannotUseQuotedBooleanCoercion() {
        assertTrue(RuntimeResultParser.parse(result, "task_1").untrusted)
        assertTrue(RuntimeWireParser.parse(wire(result), "task_1", "native", "worker").result!!.untrusted)
        for (literal in listOf("\"true\"", "\"false\"", "1", "0", "null", "[]", "{}", "false")) {
            val fabricated = result.replace("\"untrusted\":true", "\"untrusted\":$literal")
            assertFailsWith<IllegalArgumentException> { RuntimeResultParser.parse(fabricated, "task_1") }
            assertFailsWith<IllegalArgumentException> { RuntimeWireParser.parse(wire(fabricated), "task_1", "native", "worker") }
        }
        // Safe model defaults remain compatible with previously serialized minimal results.
        val minimal = RuntimeResultParser.parse("""{"id":"task_1","status":"SUCCESS"}""", "task_1")
        assertTrue(minimal.untrusted)
        assertNull(minimal.exitCode)
    }

    @Test fun tokenIdOutputAndArtifactTextMustBeActualJsonStrings() {
        val numericId = result.replace("\"id\":\"task_1\"", "\"id\":123")
        assertFailsWith<IllegalArgumentException> { RuntimeResultParser.parse(numericId, "123") }
        assertFailsWith<IllegalArgumentException> { RuntimeResultParser.parse(result.replace("\"stdout\":\"\"", "\"stdout\":true"), "task_1") }
        assertFailsWith<IllegalArgumentException> { RuntimeResultParser.parse(result.replace("\"message\":null", "\"message\":42"), "task_1") }
        val artifact = result.replace("\"changedFiles\":[]", "\"changedFiles\":[{\"path\":\"output.txt\",\"operation\":\"WRITE\",\"content\":42}]")
        assertFailsWith<IllegalArgumentException> { RuntimeResultParser.parse(artifact, "task_1") }
        assertFailsWith<IllegalArgumentException> { RuntimeWireParser.parse(wire(result).replace("\"nativeToken\":\"native\"", "\"nativeToken\":123"), "task_1", "123", "worker") }
        assertFailsWith<IllegalArgumentException> { RuntimeWireParser.parse(wire(result).replace("\"workerToken\":\"worker\"", "\"workerToken\":456"), "task_1", "native", "456") }
    }
}
