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
    var elapsed by remember(task.serial) { mutableLongStateOf(0L) }
    LaunchedEffect(task.serial, task.running) {
        do {
            elapsed = ((task.ended ?: System.nanoTime()) - task.started).coerceAtLeast(0L) / 1_000_000_000L
            if (task.running) kotlinx.coroutines.delay(1000)
        } while (task.running)
    }
    val pct = task.percent
    Popup(alignment = Alignment.TopCenter, properties = PopupProperties(
        focusable = false, dismissOnBackPress = false, dismissOnClickOutside = false,
    )) {
        Surface(
            modifier = Modifier.statusBarsPadding().padding(top = 36.dp).widthIn(max = 310.dp),
            shape = MaterialTheme.shapes.extraLarge,
            shadowElevation = 5.dp,
            color = if (!task.running && !task.success) MaterialTheme.colorScheme.errorContainer
                else MaterialTheme.colorScheme.secondaryContainer,
            onClick = { if (task.running) compact = !compact else BackupTasks.dismiss(task.serial) },
        ) {
            Row(Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (task.running && pct == null) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                if (pct != null) CircularProgressIndicator(progress = { pct / 100f },
                    modifier = Modifier.size(20.dp), strokeWidth = 3.dp)
                Column(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    val title = if (compact && pct == null) task.kind else "${task.kind} · ${task.label}"
                    Text(title + (pct?.let { " · $it%" } ?: ""), style = MaterialTheme.typography.labelMedium)
                    if (!compact) {
                        if (task.running && pct != null) LinearProgressIndicator(progress = { pct / 100f }, modifier = Modifier.fillMaxWidth())
                        Text(listOf(task.volume, "${elapsed} 秒", if (task.running) "点击收起" else "点击关闭")
                            .filter { it.isNotBlank() }.joinToString(" · "), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}
