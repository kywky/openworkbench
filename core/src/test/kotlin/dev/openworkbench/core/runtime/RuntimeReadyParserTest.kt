package dev.openworkbench.core.runtime

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Test
import kotlin.test.*

class RuntimeReadyParserTest {
    @Test fun trustedReadyNeedsExplicitBaselineFeatureBooleans() {
        val ready = RuntimeReadyMessage("ready", worker = true, structuredClone = true, webAssembly = true)
        assertEquals(ready, RuntimeReadyParser.parse(Json.encodeToString(ready)))
        assertTrue(ready.pythonSupported)
        assertFalse(ready.copy(structuredClone = false).pythonSupported)
        assertFalse(ready.copy(webAssembly = false).pythonSupported)
        assertFalse(ready.copy(worker = false).pythonSupported)
    }

    @Test fun missingFeaturesCannotDefaultToSupportOrCarryUserData() {
        assertFails { RuntimeReadyParser.parse("{\"kind\":\"ready\"}") }
        assertFails { RuntimeReadyParser.parse("{\"kind\":\"ready\",\"worker\":true,\"structuredClone\":true,\"webAssembly\":true,\"code\":\"secret\"}") }
        assertFails { RuntimeReadyParser.parse("{\"kind\":\"ready\",\"worker\":\"true\",\"structuredClone\":true,\"webAssembly\":true}") }
        assertFailsWith<IllegalArgumentException> {
            RuntimeReadyParser.parse(Json.encodeToString(RuntimeReadyMessage("result", true, true, true)))
        }
        assertFailsWith<IllegalArgumentException> { RuntimeReadyParser.parse("x".repeat(513)) }
    }

    @Test fun everyBaselineFieldRequiresUnquotedJsonBooleanPrimitive() {
        val base = "{\"kind\":\"ready\",\"worker\":true,\"structuredClone\":true,\"webAssembly\":true}"
        for (field in listOf("worker", "structuredClone", "webAssembly")) {
            for (literal in listOf("\"true\"", "\"false\"", "1", "0", "null", "[]", "{}")) {
                assertFailsWith<IllegalArgumentException> {
                    RuntimeReadyParser.parse(base.replace("\"$field\":true", "\"$field\":$literal"))
                }
            }
            val falseFlag = RuntimeReadyParser.parse(base.replace("\"$field\":true", "\"$field\":false"))
            assertFalse(falseFlag.pythonSupported)
        }
        assertFailsWith<IllegalArgumentException> { RuntimeReadyParser.parse(base.replace("\"ready\"", "1")) }
    }
}
