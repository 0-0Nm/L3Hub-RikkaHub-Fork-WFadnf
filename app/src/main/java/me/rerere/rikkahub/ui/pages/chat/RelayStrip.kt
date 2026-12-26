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
import android.os.SystemClock
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextOverflow
import me.rerere.rikkahub.data.ai.tools.Candidate
import me.rerere.rikkahub.data.ai.tools.RelayPhase
import me.rerere.rikkahub.data.ai.tools.relayUsers
import me.rerere.rikkahub.data.ai.tools.HandoverCandidates
import me.rerere.rikkahub.data.model.*

@Composable
private fun RelayCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 3.dp),
        shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), content = content)
    }
}

@Composable
internal fun RelayStrip(source: Conversation, tokens: Int?, capacity: Int?, assistantName: String,
    proposal: Candidate?, blocker: () -> String?, prepare: (List<String>) -> Unit, edit: (Candidate) -> Unit,
    create: suspend (Conversation, String, Boolean, String) -> Uuid, open: (Uuid) -> Unit) {
    if (source.parentConversationId != null) return
    val prefs = relayPrefs(LocalContext.current)
    val settings by observeRelaySettings(prefs)
    val (mode, ticket, threshold) = settings
    val reason = if (proposal != null || threshold != 0) blocker() else null
    if (proposal == null || mode == 0) {
        var hidden by remember(threshold) { mutableStateOf(false) }
        if (proposal == null && !hidden && reason == null && relayThreshold(tokens, capacity, threshold)) {
            RelayCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("上次用量 $tokens / $capacity", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { hidden = true }) { Text("稍后") }
                    TextButton(onClick = { prepare(localHandover(source.title, assistantName, source.todos, false)) }) { Text("核对初稿") }
                }
            }
        }
        return
    }
    val scope = rememberCoroutineScope()
    val phase by proposal.phase.collectAsState()
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val lifecycle by owner.lifecycle.currentStateFlow.collectAsState()
    val window = androidx.compose.ui.platform.LocalWindowInfo.current
    val resumed = androidx.lifecycle.Lifecycle.State.RESUMED
    val blocked = reason ?: when {
        lifecycle != resumed || !window.isWindowFocused -> "等待会话回到前台"
        !relayReady(source, source, false, false) -> "会话尚未就绪"
        else -> null
    }
    val stale = phase == RelayPhase.Stale || (proposal.requested && proposal.users != source.relayUsers())
    val eligible = mode == 2 && proposal.requested && proposal.fields.last().isBlank() &&
        proposal.ticket != null && proposal.ticket == ticket && !proposal.users.isNullOrEmpty()
    val auto = eligible && !stale && phase == RelayPhase.Ready
    val active = auto && blocked == null
    var seconds by remember(proposal, source, active) { mutableIntStateOf(5) }
    val latestBlocker by rememberUpdatedState(blocker)
    val latestSource by rememberUpdatedState(source)
    fun safe(automatic: Boolean): Boolean = latestSource == source && latestBlocker() == null &&
        window.isWindowFocused && owner.lifecycle.currentState == resumed &&
        relayReady(source, source, false, false) && HandoverCandidates.state.value[source.id] === proposal &&
        prefs.getInt("mode", 0) == mode && !stale &&
        (!automatic || (eligible && proposal.ticket == prefs.getString("ticket", null)))

    fun start(automatic: Boolean) {
        scope.launch {
            if (!safe(automatic) || !proposal.claim(automatic)) return@launch
            try {
                val id = create(source, "含 AI 候选，需独立核对。\n" + handoverText(proposal.fields), false, proposal.title)
                val navigate = safe(automatic)
                HandoverCandidates.drop(source.id, proposal)
                if (navigate) open(id)
            } catch (e: CancellationException) { proposal.uncertain(); throw e }
            catch (_: Exception) { proposal.uncertain() }
        }
    }
    LaunchedEffect(proposal, source, active, owner, window) {
        if (!active) return@LaunchedEffect
        val end = SystemClock.elapsedRealtime() + 5000L
        while (true) {
            val left = end - SystemClock.elapsedRealtime()
            if (left <= 0L) break
            seconds = ((left + 999L) / 1000L).toInt()
            kotlinx.coroutines.delay(left - (seconds - 1) * 1000L)
        }
        start(true)
    }
    val busy = phase == RelayPhase.Creating
    val paused = phase == RelayPhase.Paused
    val uncertain = phase == RelayPhase.Uncertain
    RelayCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("接力 · " + proposal.title.ifBlank { "原会话标题续号" }, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                Text(when {
                    uncertain -> "创建结果待核对，请先检查会话列表"
                    busy -> "正在创建未发送草稿…"
                    stale -> "用户消息已变化 · 仅可核对或撤销"
                    blocked != null -> (if (paused) "已暂停 · " else "") + blocked
                    active -> "${seconds} 秒后打开草稿 · 不带清单，不发送"
                    paused && eligible -> "已暂停 · 恢复后重新计时 5 秒"
                    proposal.fields.last().isNotBlank() -> "在途栏有内容 · 请先核对"
                    proposal.requested && mode == 2 -> "无有效预约 · 仅手动确认"
                    else -> "AI 候选 · 默认不带清单，不继承审批"
                }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (auto) TextButton(onClick = { proposal.pause() }) { Text("暂停") }
        }
        if (active) LinearProgressIndicator(progress = { seconds / 5f }, modifier = Modifier.fillMaxWidth())
        if (!auto && !busy) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = {
                if (HandoverCandidates.state.value[source.id] === proposal) {
                    proposal.pause()
                    edit(proposal)
                }
            }) { Text("预览") }
            TextButton(onClick = { HandoverCandidates.drop(source.id, proposal) }) { Text("撤销") }
            if (!stale && !uncertain) {
                if (eligible && paused) TextButton(enabled = blocked == null, onClick = {
                    if (safe(true)) proposal.resume()
                }) { Text("恢复") }
                else Button(enabled = blocked == null && proposal.fields.last().isBlank(), onClick = { start(false) }) { Text("打开草稿") }
            }
        }
    }
}

@Composable
private fun observeRelaySettings(prefs: android.content.SharedPreferences): State<Triple<Int, String?, Int>> {
    fun read() = Triple(prefs.getInt("mode", 0), prefs.getString("ticket", null), prefs.getInt("threshold", 0))
    val settings = remember(prefs) { mutableStateOf(read()) }
    DisposableEffect(prefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> settings.value = read() }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        settings.value = read()
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return settings
}

@Composable
private fun observeMode(prefs: android.content.SharedPreferences): State<Int> {
    val settings = observeRelaySettings(prefs)
    return remember(settings) { derivedStateOf { settings.value.first } }
}

@Composable
internal fun RelayOptions(close: () -> Unit) {
    val prefs = relayPrefs(LocalContext.current)
    val mode by observeMode(prefs)
    var threshold by remember { mutableIntStateOf(prefs.getInt("threshold", 0)) }
    AlertDialog(onDismissRequest = close, title = { Text("会话接力") },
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
