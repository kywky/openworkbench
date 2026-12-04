package dev.openworkbench.android

import kotlinx.serialization.json.*
import org.junit.Test
import kotlin.test.*

class CredentialTextPolicyTest {
    private val secret = "fixture-private-key-123"
    @Test fun checksRawAndUnicodeEscapedDecodedValuesAndKeys() {
        val escaped = secret.map { "\\u%04x".format(it.code) }.joinToString("")
        assertTrue(CredentialTextPolicy.contains("raw $secret", listOf(secret)))
        assertTrue(CredentialTextPolicy.contains("{\"value\":\"$escaped\"}", listOf(secret)))
        assertTrue(CredentialTextPolicy.contains("{\"$escaped\":42}", listOf(secret)))
        val nested = buildJsonObject { put("payload", "{\"value\":\"$escaped\"}") }
        assertTrue(CredentialTextPolicy.contains(nested.toString(), listOf(secret)))
    }
    @Test fun emptyCredentialsNeverMatchAndShortConfiguredSecretsStillProtected() {
        assertFalse(CredentialTextPolicy.contains("ordinary text", listOf("")))
        assertTrue(CredentialTextPolicy.contains("abc", listOf("abc")))
        assertFalse(CredentialTextPolicy.contains("{\"value\":\"ordinary\"}", listOf(secret)))
        assertFalse(CredentialTextPolicy.contains("not valid JSON {", listOf(secret)))
    }
    @Test fun redactsShortRawCredentialsAndWithholdsEscapedRemainder() {
        assertEquals("hello [凭据已移除]", CredentialTextPolicy.redact("hello abc", listOf("abc")))
        assertEquals("ordinary", CredentialTextPolicy.redact("ordinary", listOf(secret)))
        val escaped = secret.map { "\\u%04x".format(it.code) }.joinToString("")
        assertEquals("[内容含凭据或无法安全检查，已隐藏]", CredentialTextPolicy.redact("{\"value\":\"$escaped\"}", listOf(secret)))
        assertEquals("ordinary", CredentialTextPolicy.redact("ordinary", listOf("")))
    }
    @Test fun parseBoundsAreAppliedBeforeDecodingAndIgnoreBracketsInsideStrings() {
        assertTrue(CredentialTextPolicy.contains("[".repeat(2000) + "0" + "]".repeat(2000), listOf(secret)))
        assertTrue(CredentialTextPolicy.contains("[\"" + "x".repeat(1024 * 1024) + "\"]", listOf(secret)))
        assertFalse(CredentialTextPolicy.contains(JsonPrimitive("ordinary " + "[".repeat(2000)).toString(), listOf(secret)))
    }
    @Test fun excessiveNestedEncodedStringsFailClosedWithoutSecretDisclosure() {
        var text = "ordinary"
        repeat(30) { text = "[$text]" }
        text = text.replace("ordinary", "\"ordinary\"")
        assertTrue(CredentialTextPolicy.contains(text, listOf(secret)))
    }
}
