package dev.openworkbench.android

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/** Fixed header/actions with a scrollable form; callbacks remain host-owned intents. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WorkbenchFormSheet(
    title: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    dismissLabel: String = "取消",
    confirmLabel: String = "确认",
    confirmEnabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(Modifier.fillMaxSize().systemBarsPadding().imePadding(), contentAlignment = Alignment.Center) {
            Surface(Modifier.fillMaxWidth(0.94f).widthIn(max = 620.dp).heightIn(max = maxHeight * 0.92f),
                shape = UiDesign.shape, color = MaterialTheme.colorScheme.surface) {
                Column {
                    Text(title, Modifier.padding(horizontal = 16.dp, vertical = 16.dp), style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(UiDesign.medium))
                    Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp), content = content)
                    Spacer(Modifier.height(UiDesign.medium))
                    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.End) {
                        UiSecondaryButton(onDismiss) { Text(dismissLabel) }
                        Spacer(Modifier.width(8.dp))
                        UiPrimaryButton(onConfirm, enabled = confirmEnabled) { Text(confirmLabel) }
                    }
                }
            }
        }
    }
}
