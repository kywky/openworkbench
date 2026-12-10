package dev.openworkbench.android

import org.junit.Test
import kotlin.test.*

class WorkbenchTypographyTest {
    @Test fun allScreensShareReadableBodyAndClearHeadingHierarchy() {
        val t = WorkbenchTypography
        assertTrue(t.bodyLarge.fontSize >= t.bodyMedium.fontSize)
        assertTrue(t.bodyMedium.fontSize > t.bodySmall.fontSize)
        assertTrue(t.titleLarge.fontSize > t.bodyLarge.fontSize)
        assertTrue(t.headlineLarge.fontSize > t.titleLarge.fontSize)
        assertEquals(t.bodyLarge.fontFamily, t.bodyMedium.fontFamily)
    }

    @Test fun auxiliaryTextStaysReadableAndLineHeightExceedsFontSize() {
        val t = WorkbenchTypography
        listOf(t.bodyLarge, t.bodyMedium, t.bodySmall, t.titleLarge, t.titleMedium, t.titleSmall,
            t.headlineLarge, t.headlineMedium, t.headlineSmall, t.labelLarge, t.labelMedium, t.labelSmall).forEach {
            assertTrue(it.fontSize.value >= 13)
            assertTrue(it.lineHeight.value >= it.fontSize.value * 1.3f)
        }
    }
}
