package dev.openworkbench.android

import org.junit.Test
import kotlin.test.*

class StreamingPreviewThrottleTest {
    @Test fun firstDeltaAlwaysShowsThenThrottlesSmallRapidChanges() {
        val throttle = StreamingPreviewThrottle(minCharacterDelta = 24, minIntervalMillis = 120)
        assertTrue(throttle.accept("a", 1_000))
        assertFalse(throttle.accept("ab", 1_010))
        assertFalse(throttle.accept("abcdefghijklmnopqrstuvw", 1_020))
        assertTrue(throttle.accept("abcdefghijklmnopqrstuvwxyz", 1_030))
    }

    @Test fun enoughTimePassesEvenWithoutLargeGrowth() {
        val throttle = StreamingPreviewThrottle(minCharacterDelta = 50, minIntervalMillis = 100)
        assertTrue(throttle.accept("x", 0))
        assertFalse(throttle.accept("xx", 50))
        assertTrue(throttle.accept("xx", 100))
    }

    @Test fun repeatedIdenticalCumulativeTextIsNotRepublished() {
        val throttle = StreamingPreviewThrottle()
        assertTrue(throttle.accept("hello", 0))
        assertFalse(throttle.accept("hello", 10_000))
    }

    @Test fun shrinkingOrRewrittenTextIsRejectedInsteadOfRenderingTornOutput() {
        val throttle = StreamingPreviewThrottle()
        assertTrue(throttle.accept("abcdef", 0))
        assertFailsWith<IllegalArgumentException> { throttle.accept("abc", 100) }
    }

    @Test fun resetAllowsAFreshRoundToShowImmediately() {
        val throttle = StreamingPreviewThrottle()
        assertTrue(throttle.accept("first round", 0))
        throttle.reset()
        assertTrue(throttle.accept("second", 1))
    }
}
