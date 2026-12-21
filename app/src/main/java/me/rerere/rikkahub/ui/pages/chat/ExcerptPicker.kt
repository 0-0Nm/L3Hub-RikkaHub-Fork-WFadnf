package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.runtime.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import me.rerere.rikkahub.data.model.*

@Composable
internal fun ExcerptPicker(source: Conversation, selected: List<HandoverExcerpt>, change: (List<HandoverExcerpt>) -> Unit) {
    var first by remember { mutableStateOf((source.messageNodes.size - 5).coerceAtLeast(1).toString()) }
    var last by remember { mutableStateOf(source.messageNodes.size.toString()) }
    var user by remember { mutableStateOf(true) }
    var assistant by remember { mutableStateOf(false) }
    var tools by remember { mutableStateOf(false) }
    val start = first.toIntOrNull() ?: 0
    val end = last.toIntOrNull() ?: 0
    val valid = start > 0 && end in start..source.messageNodes.size && end - start < 20
    Text("按当前分支节点编号，从 1 开始，共 ${source.messageNodes.size} 条。最多查看 20 条，逐条勾选。")
    Row {
        OutlinedTextField(first, { first = it.filter(Char::isDigit).take(8) }, Modifier.weight(1f), label = { Text("起始") }, singleLine = true)
        OutlinedTextField(last, { last = it.filter(Char::isDigit).take(8) }, Modifier.weight(1f), label = { Text("结束") }, singleLine = true)
    }
    Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(user, { user = it }); Text("用户文字") }
    Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(assistant, { assistant = it }); Text("助手文字") }
    Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(tools, { tools = it }); Text("工具名与回执状态，不含输入输出") }
    if (!valid) { Text("请核对范围，最多 20 条。 "); return }
    val rows = remember(source.messageNodes, start, end, user, assistant, tools) { source.excerpts(start, end, user, assistant, tools) }
    if (rows.isEmpty()) Text("范围内没有可引用的内容。")
    if (selected.isNotEmpty()) TextButton(onClick = { change(emptyList()) }) { Text("清空已选 ${selected.size} 条（包括其他范围）") }
    rows.forEach { row ->
        val checked = row in selected
        Row {
            Checkbox(checked, { change(if (it) (selected + row).distinct().sortedBy { entry -> entry.index } else selected - row) },
                enabled = checked || selected.size < 20)
            Column(Modifier.weight(1f)) {
                Text("${row.index} · ${row.label}", style = MaterialTheme.typography.labelMedium)
                Text(row.text, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
