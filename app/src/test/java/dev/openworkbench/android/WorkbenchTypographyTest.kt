package dev.openworkbench.android

import androidx.compose.ui.unit.sp
import org.junit.Test
import kotlin.test.*

class WorkbenchTypographyTest {
    @Test fun allScreensShareCompactBodyAndHeadingScale() {
        val t = WorkbenchTypography
        assertEquals(15.sp, t.bodyLarge.fontSize)
        assertEquals(15.sp, t.bodyMedium.fontSize)
        assertEquals(12.sp, t.bodySmall.fontSize)
        assertEquals(20.sp, t.titleLarge.fontSize)
        assertEquals(20.sp, t.headlineLarge.fontSize)
        assertEquals(t.bodyLarge.fontFamily, t.bodyMedium.fontFamily)
    }

    @Test fun auxiliaryTextStaysReadableAndLineHeightExceedsFontSize() {
        val t = WorkbenchTypography
        listOf(t.bodyLarge, t.bodyMedium, t.bodySmall, t.titleLarge, t.titleMedium, t.titleSmall,
            t.headlineLarge, t.headlineMedium, t.headlineSmall, t.labelLarge, t.labelMedium, t.labelSmall).forEach {
            assertTrue(it.fontSize.value >= 12)
            assertEquals(it.fontSize.value * 1.5f, it.lineHeight.value)
        }
    }
}
