package me.rerere.rikkahub.ui.pages.chat

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.model.*
import me.rerere.ui.components.AnimatedAlertDialog

@Composable
internal fun HandoverDialog(conversation: Conversation, onClose: () -> Unit) {
    val fields = remember { mutableStateListOf<String>().apply { repeat(handoverFields.size) { add("") } } }
    var preview by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var discard by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    val resolver = LocalContext.current.applicationContext.contentResolver
    val scope = rememberCoroutineScope()
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        val body = preview
        if (uri == null || body == null) { busy = false; return@rememberLauncherForActivityResult }
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val bytes = body.encodeToByteArray()
                    checkNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
                    checkNotNull(resolver.openInputStream(uri)).use { input ->
                        val read = ByteArray(bytes.size)
                        java.io.DataInputStream(input).readFully(read)
                        check(input.read() == -1 && bytes.contentEquals(read))
                    }
                }
                notice = "已导出并回读核对。"
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { notice = "导出未确认，请检查文件。" }
            finally { busy = false }
        }
    }
    fun close() {
        if (busy) return
        if (preview != null) preview = null
        else if (fields.any { it.isNotBlank() }) discard = true else onClose()
    }
    val body = preview
    AnimatedAlertDialog(
        onDismissRequest = { if (discard) discard = false else close() },
        title = { Text(if (discard) "放弃编辑？" else if (body == null) "会话交接" else "核对交接内容") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (discard) Text("关闭后不保留本次编辑，已导出的文件不受影响。")
                else if (body == null) {
                    Text("仅在本地编辑。不会自动读取聊天正文或发送。导出前请移除隐私。", style = MaterialTheme.typography.bodySmall)
                    if (conversation.todos.isNotEmpty()) TextButton(enabled = fields[3].isBlank(), onClick = {
                        fields[3] = pendingForHandover(conversation.todos)
                    }) { Text("填入未做栏 · 最多 8 项") }
                    handoverFields.forEachIndexed { i, name ->
                        OutlinedTextField(value = fields[i], onValueChange = { fields[i] = it },
                            modifier = Modifier.fillMaxWidth(), label = { Text(name) }, minLines = 2, maxLines = 6)
                    }
                } else {
                    if (notice.isNotBlank()) Text(notice)
                    Text(body, style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && (discard || fields.any { it.isNotBlank() }), onClick = {
                if (discard) onClose()
                else if (body == null) { notice = ""; preview = handoverText(fields) }
                else try {
                    busy = true
                    export.launch("Studio-Handover-${System.currentTimeMillis()}.md")
                } catch (_: Exception) { busy = false; notice = "无法打开文件选择器。" }
            }) { Text(if (discard) "放弃" else if (body == null) "预览" else "导出 Markdown") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = { if (discard) discard = false else close() }) {
            Text(if (discard) "继续编辑" else if (body == null) "关闭" else "返回编辑")
        } },
    )
}
