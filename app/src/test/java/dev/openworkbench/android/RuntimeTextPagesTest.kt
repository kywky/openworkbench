package dev.openworkbench.android

import org.junit.Test
import kotlin.test.*

class RuntimeTextPagesTest {
    @Test fun allTextCanBeReadAndUnicodePairsAreNotSplit() {
        val text = "a".repeat(2999) + "😀" + "中文".repeat(4000)
        val pages = RuntimeTextPages.split(text)
        assertEquals(text, pages.joinToString(""))
        assertTrue(pages.all { it.length <= 3000 && !it.last().isHighSurrogate() && !it.first().isLowSurrogate() })
    }
    @Test fun emptyAndInvalidPageSize() {
        assertEquals(listOf(""), RuntimeTextPages.split(""))
        assertFailsWith<IllegalArgumentException> { RuntimeTextPages.split("text", 1) }
        assertFailsWith<IllegalArgumentException> { RuntimeTextPages.split("text", 12001) }
    }
}
