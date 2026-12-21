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
import me.rerere.rikkahub.data.model.treeRows
import me.rerere.rikkahub.data.model.TodoStatus
import me.rerere.rikkahub.ui.terminal.TextButton
import me.rerere.ui.components.AnimatedAlertDialog

@Composable
internal fun PlanTransferDialog(
    sourceId: String,
    current: List<TodoItem>,
    receive: suspend (List<TodoItem>) -> Unit,
    restore: suspend (String, List<TodoItem>, List<TodoItem>) -> Unit,
    dismiss: () -> Unit,
) {
    val context = LocalContext.current
    val resolver = context.contentResolver
    val shelf = remember { me.rerere.rikkahub.data.model.PlanShelf(context.noBackupFilesDir) }
    val prefs = remember { context.getSharedPreferences("plan-history-v1", android.content.Context.MODE_PRIVATE) }
    var history by remember { mutableStateOf(prefs.getBoolean(sourceId, false)) }
    var selectedKey by remember { mutableStateOf<String?>(null) }
    var baseline by remember { mutableStateOf<List<TodoItem>>(emptyList()) }
    var armed by remember { mutableStateOf(false) }
    var entries by remember { mutableStateOf<List<String>?>(null) }
    var removing by remember { mutableStateOf<String?>(null) }
    var page by remember { mutableIntStateOf(0) }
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
        if (uri != null) perform("读取失败。请选择 512 KiB 以内的最多七层的清单 JSON，检查重复 ID 和父子关系。") {
            selectedKey = null
            armed = false
            baseline = current.toList()
            preview = withContext(Dispatchers.IO) {
                requireNotNull(resolver.openInputStream(uri)).use { PortablePlan.read(it) }
            }
            "请核对任务内容。只导入可信文件，清单可能随下一轮对话发送给模型。"
        }
    }
    val plan = preview
    val saved = entries
    val deleting = removing
    val canImport = current.isEmpty() && (plan == null || baseline.isEmpty())
    val selected = selectedKey
    val canRestore = plan != null && current.isNotEmpty() && current == baseline && current != plan &&
        selected != null && shelf.belongsTo(selected, sourceId)
    AnimatedAlertDialog(
        onDismissRequest = { if (!busy) dismiss() },
        title = { Text(when {
            deleting != null -> "删除本机副本？"
            armed -> "确认替换当前清单？"
            saved != null -> "本机计划副本"
            plan != null -> "核对清单 · ${plan.size} 项"
            else -> "清单接力"
        }) },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                if (notice.isNotEmpty()) Text(notice)
                if (deleting != null) {
                    Text("仅删除所选副本，不影响原会话、其他副本或已导出的文件。")
                } else if (saved != null) {
                    if (saved.isEmpty()) Text("还没有保存副本。")
                    if (!canImport) Text("仅本会话副本可恢复，其他会话的副本只供预览。")
                    saved.drop(page * 8).take(8).forEach { key ->
                        val date = java.text.DateFormat.getDateTimeInstance().format(java.util.Date(key.substringBefore('-').toLong()))
                        TextButton(enabled = !busy, onClick = {
                            perform("无法读取副本，原清单未改动。") {
                                selectedKey = key
                                baseline = current.toList()
                                armed = false
                                preview = withContext(Dispatchers.IO) { shelf.read(key) }
                                entries = null
                                page = 0
                                "本机副本 · $date。请核对内容，导入后清单可能发送给模型。"
                            }
                        }) { Text((if (shelf.isAuto(key)) "自动 · " else "手动 · ") + date + (if (shelf.belongsTo(key, sourceId)) " · 本会话" else " · ${key.substringAfter('-').take(8)}")) }
                        TextButton(enabled = !busy, onClick = { removing = key; notice = date }) { Text("删除副本") }
                    }
                    if (page > 0) TextButton(onClick = { page-- }) { Text("上一页") }
                    if ((page + 1) * 8 < saved.size) TextButton(onClick = { page++ }) { Text("下一页") }
                } else if (plan == null) {
                    Text("本会话自动历史：" + if (history) "已开启" else "已关闭")
                    Text("启用后，手动或工具修改清单前保留最近 10 份非空版本，删除会话后仍保留。关闭不会删除已有副本。")
                    TextButton(enabled = !busy, onClick = {
                        val next = !history
                        perform("未确认保存开关，请重新检查。") {
                            check(withContext(Dispatchers.IO) { prefs.edit().putBoolean(sourceId, next).commit() })
                            history = next
                            "已更新此会话的历史设置。"
                        }
                    }) { Text(if (history) "关闭自动历史" else "开启自动历史") }
                    if (current.isNotEmpty()) TextButton(enabled = !busy, onClick = {
                        val snapshot = current.toList()
                        perform("无法保存，请检查空间、任务格式与文件大小。") {
                            withContext(Dispatchers.IO) { shelf.save(sourceId, snapshot) }
                            "已保存并回读 ${snapshot.size} 项。副本独立于原会话，不自动同步。"
                        }
                    }) { Text("保存本机副本") }
                    TextButton(enabled = !busy, onClick = {
                        perform("无法读取本机计划目录。") {
                            entries = withContext(Dispatchers.IO) { shelf.list() }
                            page = 0
                            "点日期预览，末尾为来源会话编号。"
                        }
                    }) { Text("查看本机副本") }
                    Text("本机副本在删除会话后仍保留，不随备份迁移，卸载会丢失。长期保留请另存 JSON。")
                    Text(if (canImport) "从其他会话导出的清单或 TASK_TREE.json 接续。先预览，确认后才写入，不会启动任务。"
                        else "当前有 ${current.size} 项。另存一份独立清单，再到空分支导入。文件含任务原文，请保存在私人目录。")
                } else {
                    Text(remember(baseline, plan) { me.rerere.rikkahub.data.model.planDifference(baseline, plan) })
                    if (current != baseline) Text("预览后清单已变化，请重新打开副本。")
                    else if (canRestore) Text("恢复将用本副本替换当前任务及状态，包括取消状态。先保存独立回退副本，不会启动任务。")
                    else if (!canImport) Text("当前仅可预览，不覆盖清单。")
                    if (page > 0) TextButton(onClick = { page-- }) { Text("上一页") }
                    Text("第 ${page + 1} / ${(plan.size + 19) / 20} 页")
                    if ((page + 1) * 20 < plan.size) TextButton(onClick = { page++ }) { Text("下一页") }
                    val order = remember(plan) { plan.treeRows(plan.indices.toList()) }
                    order.drop(page * 20).take(20).forEach { (index, depth) ->
                        val item = plan[index]
                        val state = when (item.status) {
                            TodoStatus.PENDING -> "待办"
                            TodoStatus.COMPLETED -> "已完成"
                            TodoStatus.IN_PROGRESS -> "进行中"
                            TodoStatus.CANCELLED -> "已取消"
                        }
                        Text(("　".repeat(depth) + if (depth == 0) "" else "↳ ") + "[$state] ${item.content}")
                    }
                }
            }
        },
        confirmButton = {
            if (deleting != null) {
                TextButton(enabled = !busy, onClick = {
                    perform("未确认删除，请重新打开核对。") {
                        entries = withContext(Dispatchers.IO) { shelf.remove(deleting); shelf.list() }
                        removing = null
                        page = 0
                        "已删除所选副本。"
                    }
                }) { Text("确认删除") }
            } else if (saved != null) {
                TextButton(enabled = !busy, onClick = { entries = null; notice = ""; page = 0 }) { Text("返回") }
            } else if (canRestore && selected != null && plan != null) {
                TextButton(enabled = !busy, onClick = {
                    if (!armed) armed = true else perform("恢复未确认，请检查清单、会话状态与空间后重新核对。") {
                        restore(selected, baseline, plan)
                        armed = false
                        selectedKey = null
                        preview = null
                        page = 0
                        "已恢复 ${plan.size} 项，替换前的清单已另存为手动副本。"
                    }
                }) { Text(if (armed) "确认替换" else "恢复此版本") }
            } else TextButton(enabled = !busy && (plan == null || canImport), onClick = {
                try {
                    when {
                        plan != null && canImport -> perform("接力未确认。请检查会话是否忙碌或已有清单，稍后重新核对。") {
                            receive(plan)
                            page = 0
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
        dismissButton = {
            TextButton(enabled = !busy, onClick = {
                if (deleting != null) { removing = null; notice = "" }
                else if (plan != null) { armed = false; selectedKey = null; preview = null; notice = ""; page = 0 }
                else dismiss()
            }) { Text(if (deleting != null || plan != null) "取消" else "关闭") }
        },
    )
}
