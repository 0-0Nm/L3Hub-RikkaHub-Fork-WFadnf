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
internal fun RelayStrip(source: Conversation, tokens: Int?, capacity: Int?, assistantName: String, blocked: Boolean, prepare: (List<String>) -> Unit, edit: () -> Unit,
    create: suspend (Conversation, String, Boolean, String) -> Uuid, open: (Uuid) -> Unit) {
    val prefs = relayPrefs(LocalContext.current)
    val mode by observeMode(prefs)
    if (source.parentConversationId != null) return
    val candidates by HandoverCandidates.state.collectAsState()
    val proposal = candidates[source.id]
    if (proposal == null || mode == 0) {
        val threshold = prefs.getInt("threshold", 0)
        var hidden by remember(threshold) { mutableStateOf(false) }
        if (proposal == null && !hidden && !blocked && relayThreshold(tokens, capacity, threshold)) {
            val preview = remember(source.title, assistantName, source.todos) {
                localHandover(source.title, assistantName, source.todos, false)
            }
            Surface(tonalElevation = 3.dp) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    Text("上次上下文 $tokens / $capacity · 已准备本地摘要", style = MaterialTheme.typography.bodySmall)
                    Text(preview.first(), maxLines = 2, style = MaterialTheme.typography.bodySmall)
                    Row {
                        TextButton(onClick = { hidden = true }) { Text("稍后") }
                        TextButton(onClick = {
                            prepare(preview)
                        }) { Text("核对本地初稿") }
                    }
                }
            }
        }
        return
    }
    val scope = rememberCoroutineScope()
    var carry by remember(proposal, source.todos) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var uncertain by remember { mutableStateOf(false) }
    var expanded by remember(proposal) { mutableStateOf(false) }
    val ready = relayReady(source, source, blocked, false) && !busy && !uncertain
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val lifecycle by lifecycleOwner.lifecycle.currentStateFlow.collectAsState()
    val focused = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
    val canSchedule = proposal.requested && mode == 2 && proposal.ticket != null &&
        proposal.ticket == prefs.getString("ticket", null) && proposal.fields.last().isBlank()
    var countdown by remember(proposal) { mutableStateOf(false) }
    var manualOnly by remember(proposal) { mutableStateOf(proposal.appointmentCancelled) }
    val foreground = focused && lifecycle == androidx.lifecycle.Lifecycle.State.RESUMED
    val currentBlocked by rememberUpdatedState(blocked)
    val currentSource by rememberUpdatedState(source)
    LaunchedEffect(proposal, ready, source, foreground, canSchedule, manualOnly) {
        if (!ready || !canSchedule || !foreground || manualOnly) return@LaunchedEffect
        if (proposal.appointmentCancelled) return@LaunchedEffect
        val snapshot = source
        countdown = true
        try { kotlinx.coroutines.delay(5000) } finally { countdown = false }
        if (busy || currentBlocked || currentSource != snapshot || prefs.getInt("mode", 0) != 2 ||
            prefs.getString("ticket", null) != proposal.ticket || HandoverCandidates.state.value[source.id] !== proposal ||
            lifecycleOwner.lifecycle.currentState != androidx.lifecycle.Lifecycle.State.RESUMED) return@LaunchedEffect
        busy = true
        proposal.appointmentCancelled = true
        manualOnly = true
        scope.launch {
            try {
                val id = create(snapshot, "含 AI 候选，需独立核对。\n" + handoverText(proposal.fields), false, proposal.title)
                HandoverCandidates.drop(source.id, proposal)
                if (!currentBlocked && currentSource == snapshot && prefs.getInt("mode", 0) == 2 &&
                    lifecycleOwner.lifecycle.currentState == androidx.lifecycle.Lifecycle.State.RESUMED) open(id)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { uncertain = true }
            finally { busy = false }
        }
    }
    Surface(tonalElevation = 3.dp) {
        Column(Modifier.fillMaxWidth().heightIn(max = 196.dp).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
            Text((if (proposal.requested) "接力申请 · " else "接力 · ") + proposal.title.ifBlank { "原会话标题续号" }, maxLines = 1, style = MaterialTheme.typography.titleSmall)
            Text(when {
                uncertain -> "结果待核对，请在详情中查看上次接力。"
                busy -> "正在创建…"
                countdown -> "5 秒后打开草稿 · 不带清单，不发送"
                !ready -> "等待生成、审批、引导或输入处理完毕"
                else -> "AI 候选 · 沿用有效文件夹和工作区绑定 · 不继承审批"
            }, style = MaterialTheme.typography.bodySmall)
            if (canSchedule && !manualOnly) TextButton(enabled = !busy, onClick = { proposal.appointmentCancelled = true; manualOnly = true }) { Text("取消预约，改为手动") }
            Row {
                TextButton(onClick = { proposal.appointmentCancelled = true; manualOnly = true; expanded = !expanded }) { Text(if (expanded) "收起" else "核对") }
                TextButton(enabled = !busy, onClick = { proposal.appointmentCancelled = true; manualOnly = true; edit() }) { Text("详情") }
                Button(enabled = ready, onClick = {
                    if (busy || uncertain || HandoverCandidates.state.value[source.id] !== proposal) return@Button
                    proposal.appointmentCancelled = true
                    manualOnly = true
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
            if ((!canSchedule || manualOnly) && source.todos.isNotEmpty()) TextButton(enabled = !busy, onClick = { carry = !carry }) {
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
    var threshold by remember { mutableIntStateOf(prefs.getInt("threshold", 0)) }
    AlertDialog(onDismissRequest = close, title = { Text("智能会话接力") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("仅主会话可申请；工具仍需审批。后继会话只收到未发送草稿，不继承单次授权。")
                listOf("仅生成初稿", "聊天内一键确认", "审批后预约创建并跳转").forEachIndexed { i, name ->
                    TextButton(onClick = { prefs.edit().putInt("mode", i).putString("ticket", Uuid.random().toString()).apply() }) {
                        Text(if (mode == i) "✓ $name" else name)
                    }
                }
                Text("上次请求用量达到模型上限的以下比例时，准备本地摘要。不会中断生成或自动接力。")
                listOf(0, 70, 80, 90).forEach { n ->
                    TextButton(onClick = { prefs.edit().putInt("threshold", n).apply(); threshold = n }) {
                        Text((if (threshold == n) "✓ " else "") + if (n == 0) "关闭提醒" else "$n%")
                    }
                }
                Text("预约仅用于已结束的事项，确认外部任务已结束后再批准。当前会话在前台、空闲且在途栏为空时，5 秒后创建并打开，不带清单、不发送。候选仅保留在内存中，约 30 分钟后失效。可随时在聊天中撤销。")
            }
        }, confirmButton = { TextButton(onClick = close) { Text("完成") } })
}
