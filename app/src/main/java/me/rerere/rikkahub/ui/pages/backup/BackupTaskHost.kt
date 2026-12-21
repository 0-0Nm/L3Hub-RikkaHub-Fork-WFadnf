package me.rerere.rikkahub.ui.pages.backup

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.rikkahub.data.sync.BackupTasks

@Composable
internal fun BackupTaskHost() {
    val state by BackupTasks.state.collectAsStateWithLifecycle()
    val task = state ?: return
    var compact by remember(task.serial, task.running) { mutableStateOf(false) }
    LaunchedEffect(task.serial, task.running) {
        if (!task.running && task.success) {
            kotlinx.coroutines.delay(5500)
            BackupTasks.dismiss(task.serial)
        }
    }
    Popup(alignment = Alignment.TopCenter, properties = PopupProperties(
        focusable = false, dismissOnBackPress = false, dismissOnClickOutside = false,
    )) {
        Surface(
            modifier = Modifier.statusBarsPadding().padding(top = 4.dp).widthIn(max = 310.dp),
            shape = MaterialTheme.shapes.extraLarge,
            shadowElevation = 5.dp,
            color = if (!task.running && !task.success) MaterialTheme.colorScheme.errorContainer
                else MaterialTheme.colorScheme.secondaryContainer,
            onClick = { if (task.running) compact = !compact else BackupTasks.dismiss(task.serial) },
        ) {
            Row(Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (task.running) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Text(if (compact) task.kind else "${task.kind} · ${task.label}", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}
