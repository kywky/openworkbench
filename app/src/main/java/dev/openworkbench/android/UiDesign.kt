package dev.openworkbench.android

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Shared geometry independent of the system's dynamic color palette. */
internal object UiDesign {
    val xSmall = 4.dp
    val small = 8.dp
    val medium = 16.dp
    val large = 24.dp
    val contentMaxWidth = 840.dp
    val cardGap = small + xSmall
    val radius = 16.dp
    val shape = RoundedCornerShape(radius)
    val composerShape = RoundedCornerShape(24.dp)
    val buttonShape = RoundedCornerShape(12.dp)
    val buttonPadding = PaddingValues(horizontal = medium, vertical = small)
}

@Composable
internal fun UiPrimaryButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    contentPadding: PaddingValues = UiDesign.buttonPadding, content: @Composable RowScope.() -> Unit) {
    Button(onClick, modifier.heightIn(min = 48.dp), enabled = enabled, shape = UiDesign.buttonShape, contentPadding = contentPadding, content = content)
}

/** Secondary actions share geometry but are never another filled visual focal point. */
@Composable
internal fun UiSecondaryButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    contentPadding: PaddingValues = UiDesign.buttonPadding, content: @Composable RowScope.() -> Unit) {
    TextButton(onClick, modifier.heightIn(min = 48.dp), enabled = enabled, shape = UiDesign.buttonShape, contentPadding = contentPadding,
        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.primary), content = content)
}
