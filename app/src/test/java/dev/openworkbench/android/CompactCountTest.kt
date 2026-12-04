package dev.openworkbench.android

import org.junit.Test
import kotlin.test.*

class CompactCountTest {
    @Test fun smallCountsStayExact() {
        assertEquals("0", compactCount(0))
        assertEquals("999", compactCount(999))
    }

    @Test fun thousandsUseOneDecimalAndDropTrailingZero() {
        assertEquals("1k", compactCount(1_000))
        assertEquals("1.2k", compactCount(1_234))
        assertEquals("485.6k", compactCount(485_617))
        assertEquals("999.9k", compactCount(999_949))
    }

    @Test fun millionsUseOneDecimal() {
        assertEquals("1m", compactCount(1_000_000))
        assertEquals("2.7m", compactCount(2_749_000))
    }

    @Test fun negativeCountsAreNotFabricated() {
        assertEquals("-1", compactCount(-1))
    }
}
