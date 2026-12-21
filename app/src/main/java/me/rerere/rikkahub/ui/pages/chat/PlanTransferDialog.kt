package me.rerere.rikkahub.ui.pages.chat

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.model.PortablePlan
import me.rerere.rikkahub.data.model.TodoItem
import me.rerere.rikkahub.data.model.TodoStatus
import me.rerere.rikkahub.ui.terminal.TextButton
import me.rerere.ui.components.AnimatedAlertDialog

@Composable
internal fun PlanTransferDialog(
    current: List<TodoItem>,
    receive: suspend (List<TodoItem>) -> Unit,
    dismiss: () -> Unit,
) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var preview by remember { mutableStateOf<List<TodoItem>?>(null) }
    var exporting by remember { mutableStateOf<List<TodoItem>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    fun perform(failure: String, action: suspend () -> String) {
        if (busy) return
        busy = true
        notice = "处理中…"
        scope.launch {
            try {
                notice = action()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                notice = failure
            } finally {
                busy = false
            }
        }
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val items = exporting
        exporting = null
        if (uri != null && items != null) perform("导出未确认，请检查空间和文件权限。") {
            withContext(Dispatchers.IO) {
                val bytes = PortablePlan.encode(items)
                requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
                val saved = requireNotNull(resolver.openInputStream(uri)).use { PortablePlan.read(it) }
                check(saved == items)
            }
            "已回读核对 ${items.size} 项。清单文件不含聊天记录。"
        }
    }
    val load = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) perform("读取失败。请选择 128 KiB 以内、最多 50 项的两层清单 JSON，检查重复 ID 和父子关系。") {
            preview = withContext(Dispatchers.IO) {
                requireNotNull(resolver.openInputStream(uri)).use { PortablePlan.read(it) }
            }
            "请核对任务内容。只导入可信文件，清单可能随下一轮对话发送给模型。"
        }
    }
    val plan = preview
    val canImport = current.isEmpty()
    AnimatedAlertDialog(
        onDismissRequest = { if (!busy) dismiss() },
        title = { Text(if (plan == null) "清单接力" else "核对清单 · ${plan.size} 项") },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                if (notice.isNotEmpty()) Text(notice)
                if (plan == null) {
                    Text(if (canImport) "从其他会话导出的清单或 TASK_TREE.json 接续。先预览，确认后才写入，不会启动任务。"
                        else "当前有 ${current.size} 项。另存一份独立清单，再到空分支导入。文件含任务原文，请保存在私人目录。")
                } else {
                    if (!canImport) Text("当前清单已变化，不允许覆盖。")
                    plan.forEach { item ->
                        val state = when (item.status) {
                            TodoStatus.PENDING -> "待办"
                            TodoStatus.COMPLETED -> "已完成"
                            TodoStatus.IN_PROGRESS -> "进行中"
                            TodoStatus.CANCELLED -> "已取消"
                        }
                        Text((if (item.parentId == null) "" else "　↳ ") + "[$state] ${item.content}")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && (plan == null || canImport), onClick = {
                try {
                    when {
                        plan != null && canImport -> perform("接力未确认。请检查会话是否忙碌或已有清单，稍后重新核对。") {
                            receive(plan)
                            preview = null
                            "已接入 ${plan.size} 项，未启动任何任务。"
                        }
                        plan != null -> Unit
                        canImport -> load.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                        else -> {
                            exporting = current.toList()
                            save.launch("Studio-Plan-${System.currentTimeMillis()}.json")
                        }
                    }
                } catch (_: Exception) {
                    exporting = null
                    notice = "无法打开系统文件选择器。"
                }
            }) { Text(if (plan != null) "确认导入" else if (canImport) "选择清单" else "另存清单") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = dismiss) { Text("关闭") } },
    )
}
