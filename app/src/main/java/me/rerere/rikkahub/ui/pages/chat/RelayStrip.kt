package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.foundation.layout.*
import androidx.compose.ui.platform.LocalContext
import me.rerere.rikkahub.data.ai.tools.relayPrefs
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import me.rerere.rikkahub.data.ai.tools.HandoverCandidates
import me.rerere.rikkahub.data.model.*

@Composable
internal fun RelayStrip(source: Conversation, blocked: Boolean, edit: () -> Unit,
    create: suspend (Conversation, String, Boolean, String) -> Uuid, open: (Uuid) -> Unit) {
    val prefs = relayPrefs(LocalContext.current)
    val mode by observeMode(prefs)
    if (mode == 0) return
    val candidates by HandoverCandidates.state.collectAsState()
    val proposal = candidates[source.id] ?: return
    val scope = rememberCoroutineScope()
    var carry by remember(proposal, source.todos) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var uncertain by remember { mutableStateOf(false) }
    var expanded by remember(proposal) { mutableStateOf(false) }
    val ready = relayReady(source, source, blocked, false) && !busy && !uncertain
    Surface(tonalElevation = 3.dp) {
        Column(Modifier.fillMaxWidth().heightIn(max = 196.dp).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
            Text((if (proposal.requested) "接力申请 · " else "接力 · ") + proposal.title.ifBlank { "原会话标题续号" }, maxLines = 1, style = MaterialTheme.typography.titleSmall)
            Text(when {
                uncertain -> "结果待核对，请在详情中查看上次接力。"
                busy -> "正在创建…"
                !ready -> "等待生成、审批、引导或输入处理完毕"
                else -> "AI 候选 · 沿用有效文件夹和工作区绑定 · 不继承审批"
            }, style = MaterialTheme.typography.bodySmall)
            Row {
                TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "收起" else "核对") }
                TextButton(enabled = !busy, onClick = edit) { Text("详情") }
                Button(enabled = ready, onClick = {
                    if (busy || uncertain || HandoverCandidates.state.value[source.id] !== proposal) return@Button
                    busy = true
                    scope.launch {
                        try {
                            val id = create(source, "含 AI 候选，需独立核对。\n" + handoverText(proposal.fields), carry, proposal.title)
                            HandoverCandidates.drop(source.id, proposal)
                            open(id)
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { uncertain = true }
                        finally { busy = false }
                    }
                }) { Text("接力 · 不发送") }
            }
            if (source.todos.isNotEmpty()) TextButton(enabled = !busy, onClick = { carry = !carry }) {
                Text((if (carry) "✓ 携带" else "不带") + "独立清单 · ${source.todos.size} 项")
            }
            if (expanded) handoverFields.forEachIndexed { i, name ->
                if (proposal.fields[i].isNotBlank()) {
                    Text(name, style = MaterialTheme.typography.titleSmall)
                    Text(proposal.fields[i])
                }
            }
            TextButton(enabled = !busy, onClick = { HandoverCandidates.drop(source.id, proposal) }) { Text("撤销候选") }
        }
    }
}

@Composable
private fun observeMode(prefs: android.content.SharedPreferences): State<Int> {
    val mode = remember(prefs) { mutableIntStateOf(prefs.getInt("mode", 0)) }
    DisposableEffect(prefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            mode.intValue = prefs.getInt("mode", 0)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        mode.intValue = prefs.getInt("mode", 0)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return mode
}

@Composable
internal fun RelayOptions(close: () -> Unit) {
    val prefs = relayPrefs(LocalContext.current)
    val mode by observeMode(prefs)
    AlertDialog(onDismissRequest = close, title = { Text("智能会话接力") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("仅主会话可申请；工具仍需审批。后继会话只收到未发送草稿，不继承单次授权。")
                listOf("仅生成初稿", "聊天内一键确认").forEachIndexed { i, name ->
                    TextButton(onClick = { prefs.edit().putInt("mode", i).apply() }) {
                        Text(if (mode == i) "✓ $name" else name)
                    }
                }
                Text("一键确认模式允许 AI 发起申请。候选仅保留在内存中，约 30 分钟后失效。可随时在聊天中撤销。")
            }
        }, confirmButton = { TextButton(onClick = close) { Text("完成") } })
}
