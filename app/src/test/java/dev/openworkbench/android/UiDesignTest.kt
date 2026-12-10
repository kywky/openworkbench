package dev.openworkbench.android

import androidx.compose.ui.unit.dp
import org.junit.Test
import kotlin.test.*

class UiDesignTest {
    @Test fun geometryUsesSharedContract() {
        assertEquals(4.dp, UiDesign.xSmall)
        assertEquals(8.dp, UiDesign.small)
        assertEquals(16.dp, UiDesign.medium)
        assertEquals(24.dp, UiDesign.large)
        assertEquals(16.dp, UiDesign.radius)
        assertTrue(UiDesign.cardGap >= UiDesign.medium)
    }
    @Test fun typographyKeepsRequestedBreathingRoom() {
        assertTrue(WorkbenchTypography.titleLarge.fontSize.value >= 20f)
        assertTrue(WorkbenchTypography.bodyMedium.fontSize.value >= 16f)
        assertTrue(WorkbenchTypography.bodyMedium.lineHeight.value >= 26f)
        assertTrue(WorkbenchTypography.bodySmall.fontSize.value >= 13f)
        assertTrue(WorkbenchTypography.bodySmall.lineHeight.value >= 20f)
    }
}
