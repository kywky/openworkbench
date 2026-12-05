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
        assertEquals(12.dp, UiDesign.radius)
        assertEquals(12.dp, UiDesign.cardGap)
    }
    @Test fun typographyKeepsRequestedBreathingRoom() {
        assertEquals(20f, WorkbenchTypography.titleLarge.fontSize.value)
        assertEquals(30f, WorkbenchTypography.titleLarge.lineHeight.value)
        assertEquals(15f, WorkbenchTypography.bodyMedium.fontSize.value)
        assertEquals(22.5f, WorkbenchTypography.bodyMedium.lineHeight.value)
        assertEquals(12f, WorkbenchTypography.bodySmall.fontSize.value)
        assertEquals(18f, WorkbenchTypography.bodySmall.lineHeight.value)
    }
}
