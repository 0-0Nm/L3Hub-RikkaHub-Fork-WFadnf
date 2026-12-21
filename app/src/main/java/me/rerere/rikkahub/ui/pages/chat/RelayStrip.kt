package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.foundation.layout.*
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
            Text("接力 · " + proposal.title.ifBlank { "原会话标题续号" }, maxLines = 1, style = MaterialTheme.typography.titleSmall)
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
