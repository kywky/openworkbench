package dev.openworkbench.android

import org.junit.Test
import kotlin.test.*

class StreamingCredentialPreviewTest {
    private val key = "fixture-only-stream-key"

    @Test fun everyCumulativeDeltaWithholdsTrailingKeyPrefixUntilItCanBeRedacted() {
        val source = "Reply: $key after"
        for (size in 0..source.length) {
            val partial = source.take(size)
            val visible = StreamingCredentialPreview.safeText(partial, listOf(key))
            assertFalse(visible.contains(key))
            if (partial.startsWith("Reply: ") && partial.length < "Reply: $key".length) {
                assertEquals("Reply: ", visible)
            }
        }
        assertEquals("Reply: [凭据已移除] after", StreamingCredentialPreview.safeText(source, listOf(key)))
    }

    @Test fun mismatchingPrefixBecomesVisibleButOverlappingPrefixRemainsWithheld() {
        assertEquals("Reply: fixture-X", StreamingCredentialPreview.safeText("Reply: fixture-X", listOf(key)))
        assertEquals("", StreamingCredentialPreview.safeText("ababa", listOf("ababac")))
        assertEquals("z", StreamingCredentialPreview.safeText("zababa", listOf("ababac")))
        assertEquals("[凭据已移除]", StreamingCredentialPreview.safeText("ababac", listOf("ababac")))
    }

    @Test fun allChannelSecretsIncludingShortKeysAreProtectedWithoutChangingSafeText() {
        val keys = listOf(key, "fixture-other-key", "x", "", key)
        assertEquals("正常回复 😀", StreamingCredentialPreview.safeText("正常回复 😀", keys))
        assertEquals("[凭据已移除] / [凭据已移除] / [凭据已移除]",
            StreamingCredentialPreview.safeText("$key / fixture-other-key / x", keys))
        assertFalse(StreamingCredentialPreview.safeText("fixture-other-k", keys).contains("fixture-other-k"))
        assertEquals("anything", StreamingCredentialPreview.safeText("anything", emptyList()))
    }

    @Test fun completeJsonEscapedSecretAndExcessiveInspectionBudgetFailClosed() {
        val escaped = "\"" + key.map { "\\u%04x".format(it.code) }.joinToString("") + "\""
        assertEquals("[内容含凭据或无法安全检查，已隐藏]", StreamingCredentialPreview.safeText(escaped, listOf(key)))
        val tooDeep = "[".repeat(25) + "0" + "]".repeat(25)
        assertEquals("[内容含凭据或无法安全检查，已隐藏]", StreamingCredentialPreview.safeText(tooDeep, listOf(key)))
    }

    @Test fun safetyReplacementCanShrinkOrRewritePreviewWithoutTransportFailure() {
        val throttle = StreamingPreviewThrottle(minCharacterDelta = 100, minIntervalMillis = 1000)
        val keys = listOf("abc", "abcdX")
        val first = StreamingCredentialPreview.safeText("abcd", keys)
        val second = StreamingCredentialPreview.safeText("abcdX", keys)
        assertTrue(first.length > second.length)
        assertTrue(throttle.acceptSafePreview(first, 0))
        assertTrue(throttle.acceptSafePreview(second, 1)) // Redaction is not delayed or rejected.
        assertFalse(throttle.acceptSafePreview(second, 2))
        assertTrue(throttle.acceptSafePreview("", 3))
        assertFalse(second.contains("abc"))
    }

    @Test fun toolFollowupHasFreshThrottleEvenWhenNextResponseIsShorter() {
        // Each call to production stream constructs its own throttle; no run-global length.
        val firstRound = StreamingPreviewThrottle()
        assertTrue(firstRound.acceptSafePreview("I will inspect this repository now", 0))
        val nextRound = StreamingPreviewThrottle()
        assertTrue(nextRound.acceptSafePreview(StreamingCredentialPreview.safeText("OK", listOf(key)), 1))
    }

    @Test fun jsonSafetyReplacementRewritesLongPreviewImmediately() {
        val source = "\"" + key.map { "\\u%04x".format(it.code) }.joinToString("") + "\""
        val throttle = StreamingPreviewThrottle(minCharacterDelta = 1000, minIntervalMillis = 1000)
        val incomplete = StreamingCredentialPreview.safeText(source.dropLast(1), listOf(key))
        val complete = StreamingCredentialPreview.safeText(source, listOf(key))
        assertTrue(incomplete.length > complete.length)
        assertTrue(throttle.acceptSafePreview(incomplete, 0))
        assertTrue(throttle.acceptSafePreview(complete, 1))
        assertEquals("[内容含凭据或无法安全检查，已隐藏]", complete)
    }

    @Test fun partialSupplementaryCodePointIsNotPublishedAndCompleteEmojiIsKept() {
        assertEquals("Reply ", StreamingCredentialPreview.safeText("Reply \uD83D", listOf(key)))
        assertEquals("Reply 😀", StreamingCredentialPreview.safeText("Reply 😀", listOf(key)))
    }
}
