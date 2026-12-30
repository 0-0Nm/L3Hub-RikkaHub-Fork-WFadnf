package me.rerere.rikkahub.ui.pages.chat

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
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
import me.rerere.rikkahub.data.ai.tools.relayPolicy
import me.rerere.rikkahub.data.ai.tools.HandoverCandidates

@Composable
internal fun HandoverDialog(conversation: Conversation, assistantName: String, blocked: Boolean,
    createRelay: suspend (Conversation, String, RelayPlan, String, RelaySelection) -> kotlin.uuid.Uuid,
    preparedNote: List<String>?,
    verifyPrior: suspend (kotlin.uuid.Uuid, kotlin.uuid.Uuid) -> Boolean,
    findRelay: suspend (kotlin.uuid.Uuid) -> Conversation?,
    onCreated: (kotlin.uuid.Uuid) -> Unit, onClose: () -> Unit,
    preparedCandidate: me.rerere.rikkahub.data.ai.tools.Candidate? = null,
): Unit = key(conversation.id) {
    // Snapshot on entry only. Cache changes must never reset an edited form.
    val seed = remember { preparedCandidate }
    val candidates by HandoverCandidates.state.collectAsState()
    val candidate = candidates[conversation.id]
    var sourceLabel by remember { mutableStateOf(when {
        seed != null -> "AI 候选"
        preparedNote != null -> "本地清单摘要"
        else -> "手动编辑"
    }) }
    var adopted by remember { mutableStateOf(seed) }
    var unresolvedTarget by remember { mutableStateOf(seed?.unresolvedTarget) }

    var review by remember(candidate) { mutableStateOf(false) }
    var usedAI by remember { mutableStateOf(seed != null) }
    val fields = remember {
        mutableStateListOf<String>().apply {
            repeat(handoverFields.size) { add(seed?.fields?.getOrNull(it).orEmpty()) }
        }
    }
    var advanced by remember { mutableStateOf(false) }
    var saveAndExit by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var excerpts by remember { mutableStateOf<List<HandoverExcerpt>>(emptyList()) }
    var editing by remember { mutableIntStateOf(-1) }
    var baseline by remember { mutableStateOf(conversation) }
    var tasksFrom by remember { mutableStateOf<List<TodoItem>?>(null) }
    var choice by remember { mutableStateOf<Boolean?>(null) }
    var armed by remember { mutableStateOf(false) }
    var created by remember { mutableStateOf<kotlin.uuid.Uuid?>(null) }
    val aiWarning = "含 AI 候选内容，需独立核对，不代表授权。\n"
    var preview by remember { mutableStateOf(seed?.let { aiWarning + handoverText(fields) }) }
    var busy by remember { mutableStateOf(false) }
    var discard by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    val app = LocalContext.current.applicationContext
    val resolver = app.contentResolver
    val facts = remember { mutableStateListOf<String>().apply { repeat(factLabels.size) { add("") } } }
    var factOrigin by remember { mutableStateOf<ProjectRecord?>(null) }
    var includeFacts by remember { mutableStateOf(false) }
    val store = remember { app.getSharedPreferences("handover-facts-v1", android.content.Context.MODE_PRIVATE) }
    val key = conversation.id.toString()
    val local = remember { app.getSharedPreferences("handover-edits-v1", android.content.Context.MODE_PRIVATE) }
    var hasSaved by remember { mutableStateOf(local.contains(key)) }
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmSave by remember { mutableStateOf(false) }
    var uncertain by remember { mutableStateOf(seed?.phase?.value == me.rerere.rikkahub.data.ai.tools.RelayPhase.Uncertain) }
    val receipts = remember { app.getSharedPreferences("handover-destination-v1", android.content.Context.MODE_PRIVATE) }
    val previous = remember(key) { receipts.getString("owner:$key", null) }
    var link by remember { mutableStateOf(receipts.getString(key, null)) }
    fun sourceInfo(): String {
        if (!includeFacts) return ""
        val installed = runCatching {
            @Suppress("DEPRECATION")
            val pkg = app.packageManager.getPackageInfo(app.packageName, 0)
            @Suppress("DEPRECATION")
            "${pkg.versionName} (${pkg.versionCode})"
        }.getOrDefault("")
        val host = "${app.packageName} · ${me.rerere.rikkahub.BuildConfig.VERSION_NAME}"
        return "\n" + projectEvidence(facts, key.take(8), host, installed, java.time.OffsetDateTime.now().toString()) +
            (factOrigin?.let { "\n参考记录：${it.source.take(8)} · ${it.captured}（可编辑，非实时核验）\n" } ?: "")
    }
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
    var rawView by remember { mutableStateOf(false) }
    val optionsScroll = rememberScrollState()
    val candidateScroll = key(candidate) { rememberScrollState() }
    val editorScroll = rememberScrollState()
    val readerScroll = rememberScrollState()
    val markdownScroll = rememberScrollState()
    var savedFields by remember { mutableStateOf(List(handoverFields.size) { "" }) }
    var savedFacts by remember { mutableStateOf(facts.toList()) }
    var successor by remember { mutableStateOf(seed?.title.orEmpty()) }
    var touched by remember { mutableStateOf(seed != null) }
    val settings by observeRelaySettings(me.rerere.rikkahub.data.ai.tools.relayPrefs(app))
    val defaults = settings.policy
    var segment by remember(settings.ticket, defaults.localTitles) {
        mutableStateOf(seed?.numberChoice?.value?.takeIf { it.first == settings.ticket }?.second)
    }
    var manual by remember { mutableStateOf(false) }
    var savedManual by remember { mutableStateOf(false) }
    var savedTitle by remember { mutableStateOf("") }
    LaunchedEffect(key) {
        if (seed == null && preparedNote != null && fields.all { it.isEmpty() }) {
            preparedNote.forEachIndexed { i, value -> fields[i] = value }
            tasksFrom = conversation.todos.toList()
            notice = "本地初稿仅据清单生成，没有读取聊天正文或替换已存草稿。"
        }
    }
    val draftDirty = fields.toList() != savedFields || successor != savedTitle || manual != savedManual
    val factsDirty = facts.toList() != savedFacts
    fun saveDraft(exit: Boolean) {
        if (busy) return
        val snapshot = SavedHandover(fields.toList(), usedAI, java.time.OffsetDateTime.now().toString(), successor, manualTitle = manual)
        busy = true
        scope.launch {
            try {
                check(withContext(Dispatchers.IO) {
                    val raw = me.rerere.rikkahub.utils.JsonInstant.encodeToString(snapshot.checked())
                    local.edit().putString(key, raw).commit() && local.getString(key, null) == raw
                })
                hasSaved = true
                savedFields = snapshot.values; savedTitle = snapshot.title; savedManual = snapshot.isManual()
                notice = "七栏已保存。项目记录需单独保存，引用只用于本次交接。"
                if (exit && successor == snapshot.title && fields.toList() == snapshot.values && facts.toList() == savedFacts && excerpts.isEmpty()) onClose()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { notice = "保存未确认，请检查空间，正文不超过 96 KiB。" }
            finally { busy = false; confirmSave = false }
        }
    }
    fun close() {
        if (busy) return
        if (preview != null) { preview = null; armed = false }
        else if (review || advanced) { review = false; advanced = false; confirmDelete = false }
        else if (draftDirty || factsDirty || excerpts.isNotEmpty()) {
            notice = ""
            discard = true
        } else onClose()
    }
    val body = preview
    fun requestSave(exit: Boolean) {
        if (busy) return
        if (hasSaved || local.contains(key)) {
            saveAndExit = exit
            confirmSave = true
        } else saveDraft(exit)
    }
    val filled = fields.count { it.isNotBlank() }
    val (registration, ancestor) = rememberRelayRegistration(conversation, defaults.localTitles)
    val previousOp = registration as? RelayRegistration.Locked
    var branching by remember(registration, settings.ticket) { mutableStateOf(false) }
    var inspected by remember(registration) { mutableStateOf(false) }
    val prior = if (branching) RelayRegistration.Free else registration
    val input = RelayTitleInput(successor, manual, segment, ancestor, previousOp.takeIf { branching })
    val plan = remember(baseline.todos, choice, adopted, settings, input) {
        RelayPlan(baseline.todos, RelayEntry.Preview, defaults, choice ?: (adopted != null && defaults.quick),
            ticket = settings.ticket, input = input)
    }
    val locked = prior as? RelayRegistration.Locked
    var verifiedTitle by remember { mutableStateOf<String?>(null) }
    val naming = if (prior == RelayRegistration.Free) plan.resolvedTitle(baseline) else null
    LaunchedEffect(plan, baseline) { armed = false }
    val stale = tasksFrom != null && tasksFrom != conversation.todos
    val oversized = remember(body) { body != null && body.encodeToByteArray().size > 131072 }
    var options by remember(body, baseline) { mutableStateOf(RelayChoices()) }
    var attempted by remember { mutableStateOf<RelaySelection?>(null) }
    var attemptedPlan by remember { mutableStateOf<RelayPlan?>(null) }
    val extensions = if (body != null) relayPreview(baseline, plan.entry, options) else null
    LaunchedEffect(extensions) { armed = false }
    val issue = when {
        body == null -> null
        uncertain -> if (unresolvedTarget != null) "结果待核实，请核对本次目标，勿重复创建" else "暂时无法确认，请先检查会话列表"
        locked != null -> "已登记，先核对目标；要独立创建请另开分支"
        prior == RelayRegistration.Review -> "已有接力或登记不完整，请从高级选项或会话列表核对原目标"
        naming == null -> "原输入已保留。请返回编辑选择有效数字段，或关闭本地编号。"
        extensions?.selection == null -> extensions?.label ?: "等待核对扩展"
        baseline.todos != conversation.todos -> "清单已变化，请返回编辑重新预览。"
        stale -> "清单已变更，请返回编辑，重新填入或手动核对未做栏。"
        oversized -> "正文超过 128 KiB，请缩短后接力。仍可导出。"
        !relayReady(conversation, baseline, blocked, false) -> "会话已变化或有生成、审批、排队或引导。处理后请重新预览。"
        else -> null
    }
    val colors = MaterialTheme.colorScheme
    Dialog(onDismissRequest = { close() }, properties = DialogProperties(
        usePlatformDefaultWidth = false, decorFitsSystemWindows = false, dismissOnClickOutside = false,
    )) {
        Surface(Modifier.fillMaxSize()) {
            BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
            val compactEditor = body == null && maxHeight < 300.dp && WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) > 0
            val footerLimit = maxHeight * 0.42f
            val noticeLimit = minOf(78.dp, maxHeight * 0.16f)
            Column(Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally) {
                RelayFeedback(conversation.id) { notice = it }
                if (!compactEditor) Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    TextButton(enabled = !busy, onClick = { close() }) {
                        Text(if (body == null && !advanced && !review) "关闭" else "返回编辑")
                    }
                    Text(when { body != null -> "接力预览"; review -> "审阅 AI 候选"; advanced -> "高级选项"; else -> "会话接力" }, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    if (body == null) Text("$filled / ${fields.size} 栏", Modifier.padding(end = 12.dp),
                        color = colors.primary, style = MaterialTheme.typography.labelLarge)
                }
                if (body == null) {
                    val focus = androidx.compose.ui.platform.LocalFocusManager.current
                    Row(Modifier.widthIn(max = 760.dp).fillMaxWidth().horizontalScroll(key(review) { rememberScrollState() }),
                        verticalAlignment = Alignment.CenterVertically) {
                        TextButton(enabled = !busy, onClick = {
                            focus.clearFocus(); confirmDelete = false
                            advanced = !advanced; review = false
                        }) { Text(if (advanced) "收起高级" else "高级选项") }
                        if (candidate != null && review) {
                            TextButton(enabled = !busy, onClick = {
                                if (HandoverCandidates.state.value[conversation.id] === candidate) {
                                    val priorTitle = successor
                                    if (!touched && successor.isBlank()) successor = candidate.title
                                    val merged = mergeEmpty(fields, candidate.fields)
                                    if (fields.toList() != merged) {
                                        usedAI = true; adopted = candidate
                                        sourceLabel = if (filled == 0) "AI 候选" else "混合编辑 · AI 补空"
                                    }
                                    val added = merged.indices.count { fields[it] != merged[it] }
                                    notice = "补入 $added 栏" + if (priorTitle != successor) "及标题" else " · 标题未改"
                                    merged.forEachIndexed { i, text -> fields[i] = text }
                                    review = false
                                }
                            }) { Text("填入空栏与未编辑的标题") }
                        } else {
                            if (candidate != null) TextButton(enabled = !busy, onClick = {
                                focus.clearFocus(); confirmDelete = false; advanced = false; review = true
                            }) { Text("审阅 AI 候选") }
                            Button(enabled = !busy, onClick = {
                                sourceLabel = if (filled == 0) "本地清单摘要" else "混合编辑 · 本地补空"
                                val draft = localHandover(conversation.title, assistantName, conversation.todos, blocked)
                                val merged = mergeEmpty(fields, draft)
                                if (fields[3].isBlank() && draft[3].isNotBlank()) tasksFrom = conversation.todos.toList()
                                merged.forEachIndexed { i, text -> fields[i] = text }
                                notice = "已用本地信息填充空栏，手填内容未覆盖。"
                            }) { Text("本地补空") }
                            if (conversation.todos.isNotEmpty()) TextButton(enabled = !busy && fields[3].isBlank(), onClick = {
                                if (fields[3].isBlank()) {
                                    tasksFrom = conversation.todos.toList()
                                    fields[3] = pendingForHandover(conversation.todos)
                                }
                            }) { Text("填入未做栏 · 最多 8 项") }
                        }
                    }
                } else {
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (created == null && !uncertain) TextButton(enabled = !busy, onClick = {
                            armed = false; preview = null; advanced = true; confirmDelete = false
                        }) { Text("高级选项") }
                        Spacer(Modifier.width(8.dp))
                        HandoverModes(rawView) { rawView = it }
                    }
                }
                HorizontalDivider()
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (notice.isNotBlank()) Surface(color = colors.secondaryContainer) {
                    Text(notice, Modifier.fillMaxWidth().heightIn(max = noticeLimit).verticalScroll(rememberScrollState()).clickable { notice = "" }.padding(12.dp, 6.dp),
                        style = MaterialTheme.typography.bodySmall)
                }
                val scroll = when {
                    body != null -> if (rawView) markdownScroll else readerScroll
                    review -> candidateScroll
                    advanced -> optionsScroll
                    else -> editorScroll
                }
                Column(Modifier.weight(1f).widthIn(max = 760.dp).fillMaxWidth()
                    .verticalScroll(scroll).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (body == null && review && candidate != null) {
                        Text("AI 整理的候选并非用户确认。候选缓存约 30 分钟，工具参数可能保留在聊天记录中。")
                        if (candidate.title.isNotEmpty()) Text("建议标题：${candidate.title}")
                        candidate.fields.forEachIndexed { i, text ->
                            if (text.isNotBlank()) {
                                Text(handoverFields[i], style = MaterialTheme.typography.titleSmall)
                                Text(text)
                                TextButton(enabled = !busy && fields[i].isBlank(), onClick = {
                                    if (fields[i].isBlank() && HandoverCandidates.state.value[conversation.id] === candidate) {
                                        fields[i] = text; usedAI = true; editing = i
                                        adopted = candidate; sourceLabel = "混合编辑 · AI 补空"; notice = "已填入${handoverFields[i]}"
                                    }
                                }) { Text(if (fields[i].isBlank()) "采纳此栏" else "已有内容，保留原文") }
                            }
                        }
                    } else if (body == null && advanced) {
                        Text("引用 ${excerpts.size} · 来源${if (includeFacts) "已附" else "未附"}")
                        if (candidate != null) {
                            TextButton(enabled = !busy, onClick = { HandoverCandidates.drop(conversation.id, candidate) }) { Text("丢弃候选，保留已填内容") }
                        } else Text("需要 AI 初稿时，可在主对话请求「准备交接初稿」，批准工具后到这里审阅。", style = MaterialTheme.typography.bodySmall)
                        Text("${conversation.title.ifBlank { "未命名会话" }} · $assistantName", style = MaterialTheme.typography.titleSmall)
                        Text("${me.rerere.rikkahub.BuildConfig.VERSION_NAME} · 清单 ${conversation.todos.size} 个节点")
                        TextButton(enabled = !busy, onClick = { picking = !picking }) { Text((if (picking) "收起引用" else "选择消息与工具记录") + " · 已选 ${excerpts.size}") }
                        if (picking) ExcerptPicker(conversation, excerpts) { excerpts = it }
                        TextButton(enabled = !busy, onClick = { includeFacts = !includeFacts }) {
                            Text(if (includeFacts) "移除版本与来源（保留填写）" else "附上版本与来源")
                        }
                        if (includeFacts) {
                            Text("本机信息在预览时读取。手填资料不自动共享，保存后仅供本会话下次载入。", style = MaterialTheme.typography.bodySmall)
                            ProjectRecordControls(key, facts.toList()) { next, origin ->
                                next.forEachIndexed { i, value -> facts[i] = value }
                                factOrigin = origin
                            }
                            factLabels.forEachIndexed { i, label ->
                                OutlinedTextField(value = facts[i], onValueChange = { facts[i] = it },
                                    modifier = Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true)
                            }
                            TextButton(enabled = facts.all { it.isBlank() }, onClick = {
                                val prior = store.getString(key, null)
                                val values = prior?.let { runCatching { me.rerere.rikkahub.utils.JsonInstant.decodeFromString<List<String>>(it) }.getOrNull() }
                                if (values?.size == facts.size) { savedFacts = values; factOrigin = null; values.forEachIndexed { i, text -> facts[i] = text }; notice = "已载入，提交与时间请重新核实。" }
                                else notice = "本会话暂无可用记录。"
                            }) { Text("载入本会话上次记录") }
                            TextButton(onClick = {
                                if (busy) return@TextButton
                                val snapshot = facts.toList()
                                val empty = snapshot.all { it.isBlank() }
                                busy = true
                                scope.launch {
                                    try {
                                        check(withContext(Dispatchers.IO) {
                                            val raw = if (empty) null else me.rerere.rikkahub.utils.JsonInstant.encodeToString(snapshot)
                                            store.edit().putString(key, raw).commit() && store.getString(key, null) == raw
                                        })
                                        savedFacts = snapshot
                                        notice = if (empty) "已清除本地记录。" else "已保存本会话记录。"
                                    } catch (e: CancellationException) { throw e }
                                    catch (_: Exception) { notice = "项目记录保存未确认，输入已保留。" }
                                    finally { busy = false }
                                }
                            }) { Text(if (facts.all { it.isBlank() }) "清除本地记录" else "保存手填记录到本机") }
                        }
                        HorizontalDivider()
                        Text("本机草稿与接力记录", style = MaterialTheme.typography.titleSmall)
                        if (hasSaved) {
                            TextButton(enabled = !busy && successor.isBlank() && fields.all { it.isBlank() }, onClick = {
                                val record = runCatching { me.rerere.rikkahub.utils.JsonInstant.decodeFromString<SavedHandover>(
                                    requireNotNull(local.getString(key, null))).checked() }.getOrNull()
                                if (record == null) notice = "暂时无法读取草稿。" else {
                                    record.values.forEachIndexed { i, text -> fields[i] = text }
                                    successor = record.title; savedTitle = record.title; touched = true
                                    manual = record.isManual(); savedManual = manual; segment = null
                                    savedFields = record.values; usedAI = record.ai; tasksFrom = null
                            adopted = null; sourceLabel = "已存草稿"
                                    notice = "已载入 ${record.captured} 的七栏快照，请重新核实进度。"
                                }
                            }) { Text("载入交接草稿 · 仅限空白表单") }
                            TextButton(enabled = !busy, onClick = {
                                if (!confirmDelete) confirmDelete = true else {
                                    local.edit().remove(key).apply(); hasSaved = false; savedTitle = ""; savedManual = false; savedFields = List(fields.size) { "" }; confirmDelete = false; confirmSave = false
                                    notice = "已移除本机草稿，不改当前编辑。"
                                }
                            }) { Text(if (confirmDelete) "确认移除本机草稿" else "移除本机草稿") }
                        } else Text("暂无本机草稿", style = MaterialTheme.typography.bodySmall)
                        if ((previous != null || link != null) && (draftDirty || factsDirty || excerpts.isNotEmpty())) {
                            Text("请先保存修改并取消引用，再切换会话。", style = MaterialTheme.typography.bodySmall)
                        }
                        if (previous != null) TextButton(enabled = !busy && !draftDirty && !factsDirty && excerpts.isEmpty(), onClick = {
                            busy = true
                            scope.launch {
                                try {
                                    val prior = kotlin.uuid.Uuid.parse(previous)
                                    if (verifyPrior(prior, conversation.id)) onCreated(prior)
                                    else notice = "来源已失效或不属于当前助手。"
                                } catch (e: CancellationException) { throw e }
                                catch (_: Exception) { notice = "暂时无法核对来源。" }
                                finally { busy = false }
                            }
                        }) { Text("回看上一段会话") }
                        val linkedKey = locked?.target?.toString() ?: link
                        if (linkedKey != null) TextButton(enabled = !busy && !draftDirty && !factsDirty && excerpts.isEmpty(), onClick = {
                            val raw = linkedKey
                            busy = true
                            scope.launch {
                                try {
                                    val target = findRelay(kotlin.uuid.Uuid.parse(raw))
                                    if (target == null) notice = "未找到对应会话，请检查会话列表。" else onCreated(target.id)
                                } catch (e: CancellationException) { throw e }
                                catch (_: Exception) { notice = "暂时无法核对接力记录。" }
                                finally { busy = false }
                            }
                        }) { Text("打开上次接力（仅核对关联）") }
                    } else if (body == null) {
                        Text("$sourceLabel · 引用 ${excerpts.size} · 来源${if (includeFacts) "已附" else "未附"}",
                            style = MaterialTheme.typography.labelMedium)
                        if (prior == RelayRegistration.Free && defaults.localTitles && !busy && !uncertain && created == null) {
                            RelayNumberPicker(conversation, segment, ancestor != null) { segment = it }
                            Text(if (manual && successor.isNotBlank()) "本次保留手改标题，清空可恢复编号"
                                else "编号替代建议标题，保存草稿不保存选段。")
                        }
                        OutlinedTextField(value = successor, enabled = !busy, singleLine = true,
                            modifier = Modifier.fillMaxWidth(), label = { Text("后继会话标题") },
                            placeholder = { Text(if (defaults.localTitles && prior == RelayRegistration.Free) "留空按所选数字段递增" else "留空按原标题续号") }, onValueChange = { value ->
                                if (runCatching { checkedRelayTitle(value) }.isSuccess && value.length <= RELAY_TITLE_LIMIT) {
                                    successor = value; touched = true; manual = value.isNotEmpty()
                                }
                            })
                        HandoverSections(fields, editing, !busy, { editing = it }) { i, value ->
                            fields[i] = value
                            if (i == 3) tasksFrom = null
                        }
                    } else {
                        val heading = verifiedTitle ?: if (locked != null) "已登记 · 请核对目标标题"
                            else (naming?.requested ?: successor).ifBlank { "按原会话标题续号" }
                        Text(heading, style = MaterialTheme.typography.headlineSmall)
                        Text("接力草稿 · 来源：$sourceLabel · 待审阅，未发送", color = colors.primary)
                        if (baseline.todos.isNotEmpty()) Text("原会话清单：" + baseline.todos.executionSummary().explain(),
                            style = MaterialTheme.typography.bodySmall)
                        HorizontalDivider()
                        Text(extensions?.label.orEmpty(), color = colors.primary)
                        val available = extensions?.selection?.available
                        if (available != null && !uncertain && created == null) {
                            Text("仅本次沿用来源已开启项；不选则重置。提示可能随后续请求发出，搜索可能联网。",
                                style = MaterialTheme.typography.bodySmall)
                            @Composable fun option(label: String, enabled: Boolean, checked: Boolean, change: (Boolean) -> Unit) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(checked = checked && enabled, enabled = !busy && enabled, onCheckedChange = {
                                        armed = false
                                        change(it)
                                    })
                                    Text(label + if (enabled) "" else "（来源为空或关闭）")
                                }
                            }
                            option("自定义系统提示", available.prompt, options.prompt) { options = options.copy(prompt = it) }
                            option("联网搜索", available.web, options.web) { options = options.copy(web = it) }
                            option("内置搜索", available.builtin, options.builtin) { options = options.copy(builtin = it) }
                        }
                        Text("仅沿用选择，世界书按原规则匹配新上下文，技能按需加载；不可用项跳过。")
                        Text("沿用当前助手、可核实的模型及有效原文件夹。保留有效 MCP 勾选（含全关）和派发限制。仅保存草稿，不复制历史、附件、凭据、工作区或单次审批。")
                        if (rawView) {
                            Text("以下为导出原文，不含会话标题和独立清单。", style = MaterialTheme.typography.bodySmall)
                            SelectionContainer {
                                Text(body, style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace))
                            }
                        } else {
                            if (usedAI) Text(aiWarning.trim(), color = colors.primary)
                            Text("仅供核对，不代表新授权。先查在途结果，不自动重放操作。")
                            handoverFields.forEachIndexed { i, name ->
                                if (fields[i].isBlank()) return@forEachIndexed
                                Text(name, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                                Text(fields[i].trim().ifBlank { "未填写" })
                            }
                            val extra = body.substringAfter(handoverText(fields), "")
                            if (extra.isNotBlank()) Text(extra.lines().joinToString("\n") { it.removePrefix("## ").replaceFirst(Regex("^- "), "• ") })
                        }
                    }
                }
                HorizontalDivider()
                if (!compactEditor) Column(Modifier.widthIn(max = 760.dp).fillMaxWidth().heightIn(max = footerLimit)
                    .verticalScroll(key(body == null) { rememberScrollState() }).padding(horizontal = 12.dp)) {
                    if (body != null && created == null) {
                        if (issue != null && (!uncertain || notice.isBlank())) Text(issue, color = colors.error, style = MaterialTheme.typography.bodySmall)
                        if (baseline.todos.isEmpty()) Text(plan.label) else Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Checkbox(checked = plan.carry, enabled = !busy && !uncertain && created == null,
                                onCheckedChange = { choice = it; armed = false })
                            Column(Modifier.weight(1f)) {
                                Text(plan.label)
                                Text("仅本次 · 不影响接力设置", style = MaterialTheme.typography.bodySmall)
                                if (usedAI) adopted?.planAdvice?.let { advice ->
                                    Text("AI 建议：$advice", style = MaterialTheme.typography.bodySmall, color = colors.primary)
                                }
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth().horizontalScroll(key(body == null) { rememberScrollState() }).padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        if (body == null) {
                            TextButton(enabled = !busy && filled > 0, onClick = { requestSave(false) }) { Text("保存草稿") }
                            Button(enabled = !busy && (filled > 0 || excerpts.isNotEmpty() || includeFacts), onClick = {
                                notice = ""
                                baseline = conversation
                                armed = false
                                review = false; advanced = false; confirmDelete = false
                                rawView = false
                                preview = (if (usedAI) aiWarning else "") + handoverText(fields) + sourceInfo() + quoteExcerpts(excerpts)
                                scope.launch { readerScroll.scrollTo(0); markdownScroll.scrollTo(0) }
                            }) { Text("预览接力内容") }
                        } else {
                            TextButton(enabled = !busy, onClick = {
                                armed = false
                                try {
                                    busy = true
                                    export.launch("Studio-Handover-${System.currentTimeMillis()}.md")
                                } catch (_: Exception) { busy = false; notice = "无法打开文件选择器。" }
                            }) { Text("导出原文") }
                            if (locked != null && inspected) TextButton(enabled = !busy, onClick = {
                                branching = true; armed = false; uncertain = false; created = null
                                unresolvedTarget = null; verifiedTitle = null; attempted = null; attemptedPlan = null
                                preview = null; advanced = false; review = false
                                notice = "另开独立分支，原登记保留，目标可能重名。请重新预览并确认创建。"
                            }) { Text("另开分支（不是重试）") }
                            val target = created
                            val pendingId = unresolvedTarget ?: locked?.target
                            if (target != null) TextButton(enabled = !busy, onClick = {
                                try { onCreated(target) } catch (_: Exception) { notice = "已创建，打开失败，请从列表进入" }
                            }) { Text("打开已创建的草稿") }
                            else if ((uncertain || locked != null) && pendingId != null) TextButton(enabled = !busy, onClick = {
                                busy = true
                                scope.launch {
                                    try {
                                        val stored = findRelay(pendingId)
                                        if (pendingId == previousOp?.target) inspected = true
                                        if (stored?.id == pendingId) {
                                            verifiedTitle = stored.title
                                            created = pendingId
                                            uncertain = false
                                            val original = attempted
                                            val comparison = original ?: extensions?.selection
                                            val result = comparison?.receipt(baseline.todos, attemptedPlan?.carry ?: plan.carry, stored)
                                            notice = "已有目标，不重建 · " + (if (original == null) "原选择未核验，按当前预览比较：" else "") +
                                                (result ?: "配置未核验")
                                        } else notice = "未找到匹配的目标记录，请检查会话列表"
                                    } catch (e: CancellationException) { throw e }
                                    catch (_: Exception) { notice = "读取失败，请稍后重新核对" }
                                    finally { busy = false }
                                }
                            }) { Text("核对本次目标") }
                            else Button(enabled = !busy && issue == null, onClick = {
                                if (!armed) armed = true else if (!busy && created == null) {
                                    busy = true
                                    scope.launch {
                                        try {
                                            notice = ""
                                            val selected = checkNotNull(extensions?.selection)
                                            attempted = selected
                                            attemptedPlan = plan
                                            val requested = checkNotNull(naming).requested
                                            val id = createRelay(baseline, body, plan, requested, selected)
                                            if (plan.numbered) verifiedTitle = requested
                                            created = id
                                            onCreated(id)
                                        } catch (e: CancellationException) { throw e }
                                        catch (e: me.rerere.rikkahub.service.RelayBlocked) {
                                            notice = "${e.reason}（本次未新建）"
                                        }
                                        catch (e: me.rerere.rikkahub.service.RelayUnresolved) {
                                            unresolvedTarget = e.target; uncertain = true
                                        }
                                        catch (_: Exception) {
                                            if (created == null) uncertain = true
                                        }
                                        finally { busy = false; armed = false }
                                    }
                                }
                            }) { Text(if (armed) (if (branching) "确认另开分支 · 不发送" else "确认创建 · 不发送") else "创建未发送草稿") }
                        }
                    }
                }
            }
        }
    }
    }
    if (confirmSave) {
        AlertDialog(onDismissRequest = { if (!busy) confirmSave = false },
            title = { Text("替换本机草稿？") },
            text = { Text("当前标题和七栏将覆盖已存版本。项目记录与引用不写入草稿。") },
            confirmButton = { Button(enabled = !busy, onClick = { saveDraft(saveAndExit) }) { Text("确认替换") } },
            dismissButton = { TextButton(enabled = !busy, onClick = { confirmSave = false }) { Text("取消") } })
    } else if (discard) {
        AlertDialog(onDismissRequest = { if (!busy) discard = false },
            title = { Text("有未保存的修改") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (draftDirty) Text("交接草稿已修改。放弃不会删除已保存的版本。")
                    if (factsDirty) Text("项目记录有修改，请返回编辑单独保存。")
                    if (excerpts.isNotEmpty()) Text("当前选中的引用不会写入本机草稿，退出将取消选择。")
                    if (notice.isNotBlank()) Text(notice)
                    if (draftDirty && fields.any { it.isNotBlank() }) {
                        val exit = !factsDirty && excerpts.isEmpty()
                        Button(enabled = !busy, onClick = { requestSave(exit) }) {
                            Text("保存草稿" + if (exit) "并退出" else "（标题与七栏）")
                        }
                    }
                }
            },
            confirmButton = { TextButton(enabled = !busy, onClick = onClose) { Text("放弃修改", color = colors.error) } },
            dismissButton = { TextButton(enabled = !busy, onClick = { discard = false }) { Text("继续编辑") } })
    }
}

@Composable
private fun HandoverModes(raw: Boolean, select: (Boolean) -> Unit) {
    Row(Modifier.selectableGroup()) {
        listOf("阅读", "Markdown").forEachIndexed { index, label ->
            val active = raw == (index == 1)
            val colors = MaterialTheme.colorScheme
            Surface(shape = MaterialTheme.shapes.large,
                color = if (active) colors.secondaryContainer else colors.surface,
                contentColor = if (active) colors.onSecondaryContainer else colors.onSurfaceVariant) {
                Box(Modifier.selectable(active, role = Role.Tab, onClick = { select(index == 1) })
                    .heightIn(min = 48.dp).padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
                    Text(label, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

@Composable
private fun HandoverSections(
    fields: List<String>, editing: Int, enabled: Boolean,
    expand: (Int) -> Unit, update: (Int, String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    handoverFields.forEachIndexed { i, name ->
        val open = editing == i
        val value = fields[i]
        Surface(shape = MaterialTheme.shapes.medium,
            color = if (open) colors.secondaryContainer else colors.surfaceVariant.copy(alpha = 0.45f)) {
            Column {
                Column(Modifier.fillMaxWidth().clickable(enabled = enabled,
                    onClickLabel = if (open) "收起" else "展开编辑",
                    onClick = { expand(if (open) -1 else i) }).padding(14.dp, 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("0${i + 1}", style = MaterialTheme.typography.labelLarge, color = colors.primary)
                        Text(name, Modifier.weight(1f).padding(horizontal = 10.dp), style = MaterialTheme.typography.titleSmall)
                        Text(when { open -> "收起"; value.isBlank() -> "填写"; else -> "编辑" },
                            color = colors.primary, style = MaterialTheme.typography.labelLarge)
                    }
                    if (!open && value.isNotBlank()) Text(value.trim(), Modifier.padding(top = 6.dp),
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                }
                if (open) OutlinedTextField(value = value, enabled = enabled,
                    onValueChange = { update(i, it) }, label = { Text(name) },
                    modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                    minLines = 3, maxLines = 10)
            }
        }
    }
}
