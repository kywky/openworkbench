package dev.openworkbench.android

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.drawscope.Stroke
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

/** Small brand accents do not replace readable paper/ink or semantic status colors. */
@Composable
internal fun signatureColors(): List<Color> = if (MaterialTheme.colorScheme.background.luminance() < 0.2f) {
    listOf(Color(0xFF7FD7DE), Color(0xFFBEA5EF))
} else {
    listOf(Color(0xFF398C92), Color(0xFF7160A4))
}

@Composable
internal fun PaperHeading(title: String, subtitle: String, trailing: (@Composable () -> Unit)? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val accent = Brush.horizontalGradient(signatureColors())
        Canvas(Modifier.width(36.dp).height(4.dp)) {
            drawLine(accent, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), strokeWidth = 2.dp.toPx())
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
    val accent = Brush.horizontalGradient(signatureColors())
    @Suppress("DEPRECATION")
    TabRow(selectedTabIndex = selectedIndex, containerColor = Color.Transparent,
        indicator = { positions ->
            positions.getOrNull(selectedIndex)?.let { position ->
                Box(Modifier.tabIndicatorOffset(position)
                    .padding(horizontal = ((position.width - 40.dp) / 2).coerceAtLeast(0.dp))
                    .height(3.dp).background(accent, RoundedCornerShape(3.dp)))
            }
        },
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
    var appeared by remember { mutableStateOf(false) }
    val entrance by animateFloatAsState(if (appeared) 1f else 0f,
        animationSpec = tween(360, easing = FastOutSlowInEasing), label = "K emblem entrance")
    LaunchedEffect(Unit) { appeared = true }
    val colors = signatureColors()
    val glow = Brush.radialGradient(listOf(colors.first().copy(alpha = 0.18f), Color.Transparent))
    val orbit = Brush.sweepGradient(colors)
    Box(modifier.size(80.dp).graphicsLayer {
        alpha = entrance
        scaleX = 0.92f + 0.08f * entrance
        scaleY = scaleX
    }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(glow)
            val inset = 5.dp.toPx()
            val bounds = Size(size.width - inset * 2, size.height - inset * 2)
            drawArc(orbit, -60f + 24f * entrance, 64f, false, Offset(inset, inset), bounds, style = Stroke(1.5.dp.toPx()))
            drawArc(orbit, 120f + 24f * entrance, 32f, false, Offset(inset, inset), bounds, style = Stroke(1.dp.toPx()))
        }
        Image(painterResource(R.drawable.ic_launcher), null, Modifier.size(56.dp))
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
