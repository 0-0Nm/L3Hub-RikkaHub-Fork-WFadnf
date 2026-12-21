package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*
import me.rerere.rikkahub.data.model.*

@Composable
internal fun ProjectRecordControls(source: String, facts: List<String>, apply: (List<String>, ProjectRecord) -> Unit) {
    val root = LocalContext.current.noBackupFilesDir
    val shelf = remember { ProjectFactShelf(root) }
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var records by remember { mutableStateOf<List<ProjectRecord>?>(null) }
    var chosen by remember { mutableStateOf<ProjectRecord?>(null) }
    var confirm by remember { mutableStateOf(false) }
    var page by remember { mutableIntStateOf(0) }
    var notice by remember { mutableStateOf("") }
    fun run(action: suspend () -> String) {
        if (busy) return
        busy = true
        scope.launch {
            try { notice = action() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { notice = "操作未确认，请核对字段冲突、长度或本机空间。" }
            finally { busy = false }
        }
    }
    Text("独立项目记录仅存本机，可在其他会话手动选用。删除会话后仍保留，卸载会丢失。请勿保存凭据。", style = MaterialTheme.typography.bodySmall)
    if (notice.isNotBlank()) Text(notice)
    TextButton(enabled = !busy && facts.first().isNotBlank(), onClick = {
        val copy = facts.toList()
        run {
            withContext(Dispatchers.IO) { shelf.save(source, copy) }
            records = null; chosen = null; confirm = false
            "项目记录已保存并核对。"
        }
    }) { Text("另存为跨会话项目记录") }
    TextButton(enabled = !busy, onClick = {
        if (records != null) { records = null; chosen = null; confirm = false }
        else run {
            records = withContext(Dispatchers.IO) { shelf.list() }; page = 0
            if (records.isNullOrEmpty()) "还没有独立记录。" else "先预览再引用。"
        }
    }) { Text(if (records == null) "选用本机项目记录" else "收起项目记录") }
    val row = chosen
    if (row == null) records?.let { list ->
        list.drop(page * 6).take(6).forEach { entry ->
            TextButton(enabled = !busy, onClick = { chosen = entry; confirm = false }) {
                Text("${entry.fields.first()} · ${entry.source.take(8)} · ${entry.captured.take(16)}")
            }
        }
        if (page > 0) TextButton(onClick = { page-- }) { Text("上一页") }
        if ((page + 1) * 6 < list.size) TextButton(onClick = { page++ }) { Text("下一页") }
    } else {
        Text(projectEvidence(row.fields, row.source.take(8), "原记录未采集", "原记录未采集", row.captured))
        val safe = runCatching { row.fill(facts) }.isSuccess
        if (!safe) Text("现有字段不同，不自动拼接。请先核对或清空冲突字段。")
        TextButton(enabled = safe && !busy && !confirm, onClick = {
            apply(row.fill(facts), row); chosen = null; records = null; notice = "仅填空栏，来源及版本需重新确认。"
        }) { Text("引用到空栏") }
        TextButton(enabled = !busy, onClick = { chosen = null; confirm = false }) { Text("返回列表") }
        TextButton(enabled = !busy, onClick = {
            if (!confirm) confirm = true else run {
                withContext(Dispatchers.IO) { shelf.remove(row) }
                chosen = null; records = null; confirm = false
                "已删除独立记录，不改变已引用的内容。"
            }
        }) { Text(if (confirm) "确认删除这一份" else "删除独立记录") }
    }
}
