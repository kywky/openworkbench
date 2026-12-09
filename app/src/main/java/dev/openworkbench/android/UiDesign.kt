package dev.openworkbench.android

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp

/** Shared geometry independent of the system's dynamic color palette. */
internal object UiDesign {
    val xSmall = 4.dp
    val small = 8.dp
    val medium = 16.dp
    val large = 24.dp
    val contentMaxWidth = 840.dp
    val cardGap = medium
    val radius = 16.dp
    val shape = RoundedCornerShape(radius)
    val composerShape = RoundedCornerShape(24.dp)
    val buttonShape = RoundedCornerShape(12.dp)
    val buttonPadding = PaddingValues(horizontal = medium, vertical = small)
}

@Composable
internal fun PaperHeading(title: String, subtitle: String, trailing: (@Composable () -> Unit)? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val ink = MaterialTheme.colorScheme.onSurfaceVariant
        Canvas(Modifier.width(28.dp).height(4.dp)) {
            drawLine(ink, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), strokeWidth = 1.dp.toPx())
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium)
            trailing?.invoke()
        }
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun PaperTabs(labels: List<String>, selectedIndex: Int, onSelect: (Int) -> Unit) {
    @Suppress("DEPRECATION")
    TabRow(selectedTabIndex = selectedIndex, containerColor = Color.Transparent,
        divider = { HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant) }) {
        labels.forEachIndexed { index, label ->
            Tab(selected = index == selectedIndex, onClick = { onSelect(index) }, modifier = Modifier.heightIn(min = 48.dp),
                selectedContentColor = MaterialTheme.colorScheme.primary,
                unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                text = { Text(label, style = MaterialTheme.typography.labelLarge) })
        }
    }
}

@Composable
internal fun PaperEmblem(modifier: Modifier = Modifier) {
    val ink = MaterialTheme.colorScheme.onSurface
    val line = MaterialTheme.colorScheme.outline
    Box(modifier.size(64.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val inset = 4.dp.toPx()
            val fold = 16.dp.toPx()
            drawLine(line, Offset(inset, fold), Offset(inset, size.height - inset), 1.dp.toPx())
            drawLine(line, Offset(inset, size.height - inset), Offset(size.width - fold, size.height - inset), 1.dp.toPx())
            drawLine(line, Offset(size.width - fold, inset), Offset(size.width - inset, fold), 1.dp.toPx())
            drawLine(line, Offset(size.width - inset, fold), Offset(size.width - inset, size.height - fold), 1.dp.toPx())
        }
        Icon(painterResource(R.drawable.ic_brand_k), null, Modifier.size(48.dp), tint = ink)
    }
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
