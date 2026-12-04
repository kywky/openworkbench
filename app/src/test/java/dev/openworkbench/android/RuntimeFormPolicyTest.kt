package dev.openworkbench.android

import dev.openworkbench.core.runtime.RuntimeLanguage
import org.junit.Test
import kotlin.test.*

class RuntimeFormPolicyTest {
    @Test fun previewKeepsCodeFilesAndTimeoutWithoutExecuting() {
        val request = RuntimeFormPolicy.preview(RuntimeLanguage.JAVASCRIPT, "console.log(42)", """{"a.txt":"你好"}""", 30000)
        assertEquals("console.log(42)", request.code)
        assertEquals(mapOf("a.txt" to "你好"), request.files)
        assertEquals(30000L, request.timeoutMs)
    }
    @Test fun invalidFilesPathsAndTypesDoNotCreateRunRequests() {
        for (raw in listOf("[]", """{"a.txt":42}""", """{"../bad":"x"}""", """{".git/config":"x"}""")) {
            assertFailsWith<Exception> { RuntimeFormPolicy.preview(RuntimeLanguage.PYTHON, "print(1)", raw, 30000) }
        }
        assertFailsWith<Exception> { RuntimeFormPolicy.preview(RuntimeLanguage.PYTHON, "", "{}", 30000) }
        assertFailsWith<Exception> { RuntimeFormPolicy.preview(RuntimeLanguage.PYTHON, "print(1)", "{}", 99999) }
    }
    @Test fun sizeAndDepthAreBoundedBeforeParsingOrDispatch() {
        assertFailsWith<Exception> { RuntimeFormPolicy.files("x".repeat(1024 * 1024 + 1)) }
        assertFailsWith<Exception> { RuntimeFormPolicy.files("[".repeat(33) + "0" + "]".repeat(33)) }
        assertFailsWith<Exception> { RuntimeFormPolicy.preview(RuntimeLanguage.PYTHON, "x".repeat(48 * 1024 + 1), "{}", 30000) }
    }
}
