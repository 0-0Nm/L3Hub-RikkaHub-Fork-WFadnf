package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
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
import me.rerere.rikkahub.data.ai.tools.relayPolicy

internal data class RelayPreview(val label: String, val selection: RelaySelection? = null)

@Composable
internal fun relayPreview(source: Conversation, entry: RelayEntry, options: RelayChoices = RelayChoices()): RelayPreview {
    val current = me.rerere.rikkahub.ui.context.LocalSettings.current
    val manager = org.koin.compose.koinInject<me.rerere.rikkahub.data.skills.SkillManager>()
    return key(source.id, source.assistantId, source.config, source.lorebookIds, source.modeInjectionIds, source.customSystemPrompt, current, entry, options) {
        produceState(RelayPreview("正在核对模型与扩展…")) {
            value = try {
                val selection = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    source.relaySelection(current, entry, options) { manager.listSkills().map { it.name } }
                }
                RelayPreview(selection.preview(), selection)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { RelayPreview("无法核对模型或扩展，请检查后重新预览") }
        }.value
    }
}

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
    create: suspend (Conversation, String, RelayPlan, String, RelaySelection) -> Uuid, open: (Uuid) -> Unit) {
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
    val changedPlan = proposal.originalPlan != null && proposal.originalPlan != source.todos
    val stale = changedPlan || phase == RelayPhase.Stale || (proposal.requested && proposal.users != source.relayUsers())
    val eligible = mode == 2 && proposal.requested && proposal.fields.last().isBlank() &&
        proposal.ticket != null && proposal.ticket == ticket && !proposal.users.isNullOrEmpty()
    val (prior, ancestor) = rememberRelayRegistration(source, settings.policy.localTitles)
    val picked = proposal.numberChoice.collectAsState().value
    val segment = picked?.takeIf { it.first == ticket }?.second
    val input = RelayTitleInput(proposal.title, false, segment, ancestor)
    val countdown = eligible && !stale
    val plan = remember(source.todos, countdown, settings, input) {
        RelayPlan(source.todos, if (countdown) RelayEntry.Countdown else RelayEntry.Quick,
            settings.policy, ticket = ticket, input = input)
    }
    val naming = if (prior == RelayRegistration.Free) plan.resolvedTitle(source) else null
    val auto = eligible && !stale && phase == RelayPhase.Ready && naming != null
    val extensions = relayPreview(source, plan.entry)
    val blocked = reason ?: when {
        prior != RelayRegistration.Free -> "已有登记或状态待核对，保留原记录 · 请预览"
        naming == null -> "保留原标题建议 · 请选有效数字段，或关闭本地编号"
        extensions.selection == null -> extensions.label
        lifecycle != resumed || !window.isWindowFocused -> "等待会话回到前台"
        !relayReady(source, source, false, false) -> "会话尚未就绪"
        else -> null
    }
    val active = auto && blocked == null
    var seconds by remember(proposal, source, active, plan) { mutableIntStateOf(5) }
    val latestBlocker by rememberUpdatedState(blocker)
    val latestSource by rememberUpdatedState(source)
    fun safe(automatic: Boolean): Boolean = naming != null && (!plan.numbered || proposal.numberChoice.value == picked) &&
        latestSource == source && latestBlocker() == null &&
        window.isWindowFocused && owner.lifecycle.currentState == resumed &&
        relayReady(source, source, false, false) && HandoverCandidates.state.value[source.id] === proposal &&
        prefs.getInt("mode", 0) == mode && !stale && automatic == countdown &&
        plan.valid(source.todos, prefs.relayPolicy(), mode, prefs.getString("ticket", null)) &&
        (!automatic || (eligible && proposal.ticket == prefs.getString("ticket", null)))

    fun start(automatic: Boolean) {
        scope.launch {
            if (!safe(automatic) || !proposal.claim(automatic)) return@launch
            try {
                val id = create(source, "含 AI 候选，需独立核对。\n" + handoverText(proposal.fields), plan, checkNotNull(naming).requested, checkNotNull(extensions.selection))
                val navigate = safe(automatic)
                HandoverCandidates.drop(source.id, proposal)
                if (navigate) {
                    try { open(id) } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { /* confirmed target; source page consumes the notice */ }
                }
            } catch (e: CancellationException) { proposal.uncertain(); throw e }
            catch (e: me.rerere.rikkahub.service.RelayBlocked) { proposal.blocked(e.reason) }
            catch (e: me.rerere.rikkahub.service.RelayUnresolved) { proposal.uncertain(e.target) }
            catch (_: Exception) { proposal.uncertain() }
        }
    }
    LaunchedEffect(proposal, source, active, owner, window, extensions, plan) {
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
                val displayTitle = if (prior is RelayRegistration.Locked) "已登记，待核对目标"
                    else (naming?.requested ?: proposal.title).ifBlank { "原会话标题续号" }
                Text("AI 接力候选 · " + displayTitle, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                if (extensions.selection != null) Text(extensions.label, style = MaterialTheme.typography.bodySmall)
                if (!stale && !uncertain) Text((if (countdown) "自动 · " else "一键 · ") + plan.label,
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                Text(when {
                    uncertain -> "结果待核对，请打开预览检查本次目标"
                    busy -> "正在创建未发送草稿…"
                    changedPlan -> "清单已变化 · 请预览核对或撤销"
                    stale -> "用户消息已变化 · 仅可核对或撤销"
                    blocked != null -> (if (paused) "已暂停 · " else "") + blocked
                    active -> "${seconds} 秒后打开草稿 · 不发送"
                    paused && proposal.problem != null -> proposal.problem.orEmpty()
                    paused && eligible -> "已暂停 · 恢复后重新计时 5 秒"
                    proposal.fields.last().isNotBlank() -> "在途栏有内容 · 请先核对"
                    proposal.requested && mode == 2 -> "无有效预约 · 仅手动确认"
                    else -> "AI 候选 · 保留有效 MCP 选择及派发限制，不继承审批"
                }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (auto) TextButton(onClick = { proposal.pause() }) { Text("暂停") }
        }
        if (prior == RelayRegistration.Free && plan.numbered && !busy && !uncertain && !stale && !auto) {
            RelayNumberPicker(source, segment, ancestor != null) {
                proposal.pause()
                proposal.numberChoice.value = ticket to it
            }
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
                else Button(enabled = blocked == null && proposal.fields.last().isBlank(), onClick = { start(false) }) { Text("打开未发送草稿") }
            }
        }
    }
}

@Composable
internal fun rememberRelayRegistration(source: Conversation, numbered: Boolean): Pair<RelayRegistration, RelayOperation?> {
    val id = source.id
    val context = LocalContext.current.applicationContext
    val ledger = remember(context) { context.getSharedPreferences("handover-destination-v1", 0) }
    fun read() = runCatching {
        val entries = ledger.all
        relayRegistration(entries, id.toString(), numbered) to if (numbered) relayAncestor(entries, source) else null
    }.getOrDefault(RelayRegistration.Review to null)
    var prior by remember(ledger, id, source.title, source.assistantId, numbered) { mutableStateOf(read()) }
    DisposableEffect(ledger, id, source.title, source.assistantId, numbered) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> prior = read() }
        ledger.registerOnSharedPreferenceChangeListener(listener)
        prior = read()
        onDispose { ledger.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return prior
}

@Composable
internal fun RelayNumberPicker(source: Conversation, selected: RelaySegment?, inherited: Boolean, choose: (RelaySegment) -> Unit) {
    val runs = remember(source.id, source.title) { RelaySegment.choices(source) }
    var show by remember(source.id, source.title) { mutableStateOf(false) }
    if (inherited && selected == null) Text("沿用起始主题和数字段；重新选择可改用当前标题。")
    if (runs.isEmpty()) {
        if (inherited) return
        Text("没有可用数字段，保留原输入。请在接力设置关闭本地编号。")
        return
    }
    TextButton(onClick = { show = true }) {
        Text(selected?.takeIf { it.matches(source) }?.let { "更换数字段 · 第 ${it.range.first + 1} 位起" }
            ?: "为本次新接力选数字段")
    }
    if (show) AlertDialog(onDismissRequest = { show = false }, title = { Text("只递增括号中的数字") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                runs.forEachIndexed { index, run ->
                    val r = run.range
                    TextButton(onClick = { show = false; choose(run) }) {
                        Text("${index + 1}. " + source.title.replaceRange(r, "【${source.title.substring(r)}】"))
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { show = false }) { Text("取消") } })
}

internal data class StripSettings(val mode: Int, val ticket: String?, val threshold: Int, val policy: RelayPolicy)

@Composable
internal fun observeRelaySettings(prefs: android.content.SharedPreferences): State<StripSettings> {
    fun read() = StripSettings(prefs.getInt("mode", 0), prefs.getString("ticket", null), prefs.getInt("threshold", 0), prefs.relayPolicy())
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
internal fun RelayOptions(close: () -> Unit) {
    val prefs = relayPrefs(LocalContext.current)
    val settings by observeRelaySettings(prefs)
    val (mode, _, threshold) = settings
    androidx.compose.ui.window.Dialog(onDismissRequest = close, properties = androidx.compose.ui.window.DialogProperties(
        usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("会话接力", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = close) { Text("完成") }
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("接力方式", color = MaterialTheme.colorScheme.primary)
                    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
                        Column(Modifier.selectableGroup()) {
                            listOf("手动接力" to "只准备初稿，在会话菜单里编辑。", "一键接力" to "在聊天中确认后打开新会话。",
                                "自动接力" to "批准申请后，等待回复结束且会话空闲。倒计时 5 秒，可暂停。")
                                .forEachIndexed { i, (title, hint) ->
                                    Row(Modifier.fillMaxWidth().selectable(mode == i, role = androidx.compose.ui.semantics.Role.RadioButton) {
                                        if (mode != i) prefs.edit().putInt("mode", i).putString("ticket", Uuid.random().toString()).apply()
                                    }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                            Text(title, style = MaterialTheme.typography.titleMedium)
                                            Text(hint, style = MaterialTheme.typography.bodySmall)
                                        }
                                        RadioButton(selected = mode == i, onClick = null)
                                    }
                                }
                        }
                    }
                    Text("保留有效 MCP、世界书和技能勾选（含全关）和派发限制。只创建未发送的草稿，不复制凭据、工作区或单次审批。请先核实外部任务已结束。", style = MaterialTheme.typography.bodySmall)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("新接力 · 本地编号", Modifier.weight(1f))
                        Switch(checked = settings.policy.localTitles, onCheckedChange = {
                            prefs.edit().putBoolean("localTitles", it).putString("ticket", Uuid.random().toString()).apply()
                        })
                    }
                    Text("默认关闭。选择数字段后沿链递增，手改只影响本次。本机登记标题与编号主题，删除会话后登记可能保留。同源再建请在预览核对后另开分支，可重名。切换会使旧预约失效。", style = MaterialTheme.typography.bodySmall)
                    Text("独立清单", color = MaterialTheme.colorScheme.primary)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("一键接力携带清单", Modifier.weight(1f))
                        Switch(checked = settings.policy.quick, onCheckedChange = {
                            prefs.edit().putBoolean("quickPlan", it).apply()
                        })
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("自动倒计时携带清单", Modifier.weight(1f))
                        Switch(checked = settings.policy.automatic, onCheckedChange = {
                            // Never upgrade an outstanding reservation to wider disclosure.
                            prefs.edit().putBoolean("automaticPlan", it).putString("ticket", Uuid.random().toString()).apply()
                        })
                    }
                    Text("自动默认关闭，切换后旧预约需手动确认。预览可单独选择；副本保留层级与状态，后续请求可能发给模型。关闭复制不会删除正文中的摘要。", style = MaterialTheme.typography.bodySmall)
                    Text("上下文提醒", color = MaterialTheme.colorScheme.primary)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("接近模型上限时提醒", Modifier.weight(1f))
                        Switch(checked = threshold > 0, onCheckedChange = { enabled ->
                            prefs.edit().putInt("threshold", if (enabled) prefs.getInt("lastThreshold", 80) else 0)
                                .also { if (!enabled) it.putInt("lastThreshold", threshold) }.apply()
                        })
                    }
                    if (threshold > 0) Row(Modifier.fillMaxWidth().selectableGroup()) {
                        listOf(70, 80, 90).forEach { n ->
                            FilterChip(selected = threshold == n, onClick = { prefs.edit().putInt("threshold", n).apply() },
                                label = { Text("$n%") }, modifier = Modifier.weight(1f).padding(horizontal = 3.dp))
                        }
                    }
                    Text("按上次请求用量准备本地摘要；提醒不会中断生成，也不会触发接力。", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
internal fun RelayFeedback(page: Uuid, display: (String) -> Unit) {
    val queue by relayMailbox.events.collectAsState()
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val state by owner.lifecycle.currentStateFlow.collectAsState()
    val window = androidx.compose.ui.platform.LocalWindowInfo.current
    val focused = window.isWindowFocused
    val latest by rememberUpdatedState(display)
    val event = queue.firstOrNull { it.target == page } ?: queue.firstOrNull { it.source == page } ?: return
    LaunchedEffect(event, page, state, focused) {
        if (!focused || state != androidx.lifecycle.Lifecycle.State.RESUMED) return@LaunchedEffect
        // Give navigation precedence. A retained but invisible source must not eat the target's notice.
        if (event.source == page) kotlinx.coroutines.delay(1800L)
        if (window.isWindowFocused && owner.lifecycle.currentState == androidx.lifecycle.Lifecycle.State.RESUMED) {
            relayMailbox.take(event, page)?.let { latest(it) }
        }
    }
}
