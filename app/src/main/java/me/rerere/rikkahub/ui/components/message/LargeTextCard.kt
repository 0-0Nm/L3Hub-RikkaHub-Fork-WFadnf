package me.rerere.rikkahub.ui.components.message

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun needsTextReader(text: String): Boolean {
    if (text.length > 24000) return true
    var breaks = 0
    var run = 0
    for (ch in text) {
        if (ch == '\n' || ch == '\r' || ch == '\u2028' || ch == '\u2029') {
            if (++breaks >= 600) return true
            run = 0
        } else if (++run > 8192) return true
    }
    return false
}

// Offsets only; never create a list of all rendered strings. Preserve CRLF and surrogate pairs.
internal fun readerOffsets(text: String): List<Int> = buildList {
    add(0)
    var i = 0
    while (i < text.length) {
        val end = minOf(i + 1600, text.length)
        var lines = 0
        var boundary = i
        while (i < end && lines < 32) {
            val ch = text[i++]
            if (ch == '\r' && text.getOrNull(i) == '\n') i++
            if (ch == '\n' || ch == '\r' || ch == '\u2028' || ch == '\u2029') {
                boundary = i
                lines++
            }
        }
        if (i < text.length && boundary > last() + 800) i = boundary
        if (i < text.length && text[i-1].isHighSurrogate() && text[i].isLowSurrogate()) i--
        add(i)
    }
}

@Composable
internal fun LargeTextCard(display: String, raw: String, streaming: Boolean) {
    val context = LocalContext.current
    var snapshot by remember { mutableStateOf<Pair<String, String>?>(null) }
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(if (streaming) "长文本 · 正在生成" else "长文本 · ${display.length} 字符", style = MaterialTheme.typography.labelLarge)
            val n = minOf(360, display.length)
            Text(display.take(if (n > 0 && display[n-1].isHighSurrogate()) n-1 else n),
                maxLines = 5, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { snapshot = display to raw }) {
                Text(if (streaming) "分段查看当前快照" else "分段阅读 · 导出")
            }
        }
    }
    snapshot?.let { (text, original) ->
        Dialog(onDismissRequest = { snapshot = null }) {
            val offsets by produceState<List<Int>?>(null, text) {
                value = withContext(Dispatchers.Default) { readerOffsets(text) }
            }
            var page by remember { mutableIntStateOf(0) }
            val scope = rememberCoroutineScope()
            var saving by remember { mutableStateOf(false) }
            val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
                if (uri != null) scope.launch {
                    saving = true
                    val ok = withContext(Dispatchers.IO) {
                        runCatching {
                            checkNotNull(context.contentResolver.openOutputStream(uri, "wt"))
                                .bufferedWriter(Charsets.UTF_8).use { it.write(original) }
                        }.isSuccess
                    }
                    saving = false
                    Toast.makeText(context, if (ok) "本段原文已导出" else "导出失败，请检查可用空间或权限", Toast.LENGTH_LONG).show()
                }
            }
            Surface(shape = MaterialTheme.shapes.extraLarge) {
                Column(Modifier.fillMaxWidth().fillMaxHeight(.88f).padding(16.dp)) {
                    val points = offsets
                    if (points == null) {
                        Text("正在整理段落…")
                    } else {
                        val lastPage = points.size - 2
                        val chunk = text.substring(points[page], points[page + 1])
                        Text("纯文本 · ${page+1} / ${lastPage+1}", style = MaterialTheme.typography.titleMedium)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            TextButton(onClick = { page-- }, enabled = page > 0) { Text("上段") }
                            TextButton(onClick = { page++ }, enabled = page < lastPage) { Text("下段") }
                            TextButton(onClick = { page = if (page == lastPage) 0 else lastPage }) {
                                Text(if (page == lastPage) "首段" else "末段")
                            }
                        }
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            key(page) {
                                SelectionContainer(Modifier.verticalScroll(rememberScrollState())) {
                                    Text(chunk, style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                        if (text != original) Text("导出将包含显示替换前的原文", style = MaterialTheme.typography.labelSmall)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            TextButton(onClick = { export.launch("message.txt") }, enabled = !saving) { Text("导出本块全文") }
                            TextButton(onClick = { snapshot = null }) { Text("关闭") }
                        }
                    }
                }
            }
        }
    }
}
