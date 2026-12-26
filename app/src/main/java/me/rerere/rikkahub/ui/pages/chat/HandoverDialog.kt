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
import me.rerere.rikkahub.data.ai.tools.HandoverCandidates

@Composable
internal fun HandoverDialog(conversation: Conversation, assistantName: String, blocked: Boolean,
    createRelay: suspend (Conversation, String, Boolean, String) -> kotlin.uuid.Uuid,
    preparedNote: List<String>?,
    verifyPrior: suspend (kotlin.uuid.Uuid, kotlin.uuid.Uuid) -> Boolean,
    findRelay: suspend (kotlin.uuid.Uuid) -> kotlin.uuid.Uuid?,
    onCreated: (kotlin.uuid.Uuid) -> Unit, onClose: () -> Unit,
    preparedCandidate: me.rerere.rikkahub.data.ai.tools.Candidate? = null) {
    val candidates by HandoverCandidates.state.collectAsState()
    val candidate = candidates[conversation.id]
    var review by remember(candidate) { mutableStateOf(false) }
    var usedAI by remember { mutableStateOf(false) }
    val fields = remember { mutableStateListOf<String>().apply { repeat(handoverFields.size) { add("") } } }
    var picking by remember { mutableStateOf(false) }
    var excerpts by remember { mutableStateOf<List<HandoverExcerpt>>(emptyList()) }
    var editing by remember { mutableIntStateOf(-1) }
    var baseline by remember { mutableStateOf(conversation) }
    var tasksFrom by remember { mutableStateOf<List<TodoItem>?>(null) }
    var copyPlan by remember { mutableStateOf(false) }
    var armed by remember { mutableStateOf(false) }
    var created by remember { mutableStateOf<kotlin.uuid.Uuid?>(null) }
    var preview by remember { mutableStateOf<String?>(null) }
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
    var uncertain by remember { mutableStateOf(false) }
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
    val editorScroll = rememberScrollState()
    val readerScroll = rememberScrollState()
    val exitScroll = rememberScrollState()
    var savedFields by remember { mutableStateOf(fields.toList()) }
    var savedFacts by remember { mutableStateOf(facts.toList()) }
    var successor by remember { mutableStateOf("") }
    var touched by remember { mutableStateOf(false) }
    var savedTitle by remember { mutableStateOf("") }
    LaunchedEffect(key) {
        val seed = preparedCandidate
        if (seed != null && seed.fields.size == fields.size && fields.all { it.isEmpty() }) {
            seed.fields.forEachIndexed { i, value -> fields[i] = value }
            successor = seed.title
            touched = true
            usedAI = true
            copyPlan = false
            preview = "含 AI 候选，需独立核对。\n" + handoverText(fields)
        } else if (preparedNote != null && fields.all { it.isEmpty() }) {
            preparedNote.forEachIndexed { i, value -> fields[i] = value }
            tasksFrom = conversation.todos.toList()
            notice = "本地初稿仅据清单生成，没有读取聊天正文或替换已存草稿。"
        }
    }
    val draftDirty = fields.toList() != savedFields || successor != savedTitle
    val factsDirty = facts.toList() != savedFacts
    fun saveDraft(exit: Boolean) {
        if (busy) return
        val snapshot = SavedHandover(fields.toList(), usedAI, java.time.OffsetDateTime.now().toString(), successor)
        busy = true
        scope.launch {
            try {
                check(withContext(Dispatchers.IO) {
                    val raw = me.rerere.rikkahub.utils.JsonInstant.encodeToString(snapshot.checked())
                    local.edit().putString(key, raw).commit() && local.getString(key, null) == raw
                })
                hasSaved = true
                savedFields = snapshot.values; savedTitle = snapshot.title
                notice = "七栏已保存。项目记录需单独保存，引用只用于本次交接。"
                if (exit && successor == snapshot.title && fields.toList() == snapshot.values && facts.toList() == savedFacts && excerpts.isEmpty()) onClose()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { notice = "保存未确认，请检查空间，正文不超过 96 KiB。" }
            finally { busy = false; confirmSave = false }
        }
    }
    fun close() {
        if (busy) return
        if (preview != null) preview = null
        else if (draftDirty || factsDirty || excerpts.isNotEmpty()) {
            notice = ""
            discard = true
        } else onClose()
    }
    val body = preview
    AlertDialog(
        onDismissRequest = { if (!busy) { if (discard) discard = false else close() } },
        title = { Text(if (discard) "有未保存的修改" else if (body == null) "会话接力" else "接力预览") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(if (discard) exitScroll else if (body == null) editorScroll else readerScroll),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (discard) {
                    if (draftDirty) Text("交接草稿已修改。放弃不会删除已保存的版本。")
                    if (factsDirty) Text("项目记录有修改，请返回编辑单独保存。")
                    if (excerpts.isNotEmpty()) Text("当前选中的引用不会写入本机草稿，退出将取消选择。")
                    if (notice.isNotBlank()) Text(notice)
                    if (draftDirty && fields.any { it.isNotBlank() }) {
                        val exit = !factsDirty && excerpts.isEmpty()
                        Button(enabled = !busy, onClick = { saveDraft(exit) }) {
                            Text((if (hasSaved) "替换本机草稿" else "保存草稿") + if (exit) "并退出" else "（仅七栏）")
                        }
                    }
                }
                else if (body == null) {
                    Text("只在本机编辑。摘录、项目记录和清单需要单独选择。")
                    if (notice.isNotBlank()) Text(notice)
                    OutlinedTextField(value = successor, enabled = !busy, singleLine = true,
                        modifier = Modifier.fillMaxWidth(), label = { Text("后继会话标题") },
                        placeholder = { Text("留空按原标题续号") }, onValueChange = { value ->
                            if (runCatching { checkedRelayTitle(value) }.isSuccess && value.length <= RELAY_TITLE_LIMIT) {
                                successor = value; touched = true
                            }
                        })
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
                    if (link != null) TextButton(enabled = !busy && !draftDirty && !factsDirty && excerpts.isEmpty(), onClick = {
                        val raw = link ?: return@TextButton
                        busy = true
                        scope.launch {
                            try {
                                val target = findRelay(kotlin.uuid.Uuid.parse(raw))
                                if (target == null) notice = "未找到对应会话，请检查会话列表。" else onCreated(target)
                            } catch (e: CancellationException) { throw e }
                            catch (_: Exception) { notice = "暂时无法核对接力记录。" }
                            finally { busy = false }
                        }
                    }) { Text("核对并打开上次接力会话") }
                    if (hasSaved) {
                        TextButton(enabled = !busy && successor.isBlank() && fields.all { it.isBlank() }, onClick = {
                            val record = runCatching { me.rerere.rikkahub.utils.JsonInstant.decodeFromString<SavedHandover>(
                                requireNotNull(local.getString(key, null))).checked() }.getOrNull()
                            if (record == null) notice = "暂时无法读取草稿。" else {
                                record.values.forEachIndexed { i, text -> fields[i] = text }
                                successor = record.title; savedTitle = record.title; touched = true
                                savedFields = record.values; usedAI = record.ai; tasksFrom = null
                                notice = "已载入 ${record.captured} 的七栏快照，请重新核实进度。"
                            }
                        }) { Text("载入交接草稿 · 仅限空白表单") }
                        TextButton(enabled = !busy, onClick = {
                            if (!confirmDelete) confirmDelete = true else {
                                local.edit().remove(key).apply(); hasSaved = false; savedTitle = ""; savedFields = List(fields.size) { "" }; confirmDelete = false; confirmSave = false
                                notice = "已移除本机草稿，不改当前编辑。"
                            }
                        }) { Text(if (confirmDelete) "确认移除本机草稿" else "移除本机草稿") }
                    }
                    if (fields.any { it.isNotBlank() }) TextButton(enabled = !busy, onClick = {
                        if (hasSaved && !confirmSave) { confirmSave = true; return@TextButton }
                        saveDraft(false)
                    }) { Text(if (confirmSave) "确认替换已存草稿" else "保存七栏草稿到本机") }
                    Text("${conversation.title.ifBlank { "未命名会话" }} · $assistantName", style = MaterialTheme.typography.titleSmall)
                    Text("${me.rerere.rikkahub.BuildConfig.VERSION_NAME} · 清单 ${conversation.todos.size} 项")
                    Button(onClick = {
                        val draft = localHandover(conversation.title, assistantName, conversation.todos, blocked)
                        val merged = mergeEmpty(fields, draft)
                        if (fields[3].isBlank() && draft[3].isNotBlank()) tasksFrom = conversation.todos.toList()
                        merged.forEachIndexed { i, text -> fields[i] = text }
                        notice = "已用本地信息填充空栏，手填内容未覆盖。"
                    }) { Text("本地生成初稿") }
                    if (candidate != null) {
                        TextButton(onClick = { review = !review }) { Text(if (review) "收起 AI 候选" else "审阅 AI 候选初稿") }
                        if (review) {
                            Text("AI 整理的候选并非用户确认。候选缓存约 30 分钟，工具参数可能保留在聊天记录中。")
                            if (candidate.title.isNotEmpty()) Text("建议标题：${candidate.title}")
                            candidate.fields.forEachIndexed { i, text ->
                                if (text.isNotBlank()) {
                                    Text(handoverFields[i], style = MaterialTheme.typography.titleSmall)
                                    Text(text)
                                    TextButton(enabled = fields[i].isBlank(), onClick = {
                                        if (fields[i].isBlank() && HandoverCandidates.state.value[conversation.id] === candidate) {
                                            fields[i] = text; usedAI = true; editing = i
                                        }
                                    }) { Text(if (fields[i].isBlank()) "采纳此栏" else "已有内容，保留原文") }
                                }
                            }
                            TextButton(onClick = {
                                if (HandoverCandidates.state.value[conversation.id] === candidate) {
                                    if (!touched && successor.isBlank()) successor = candidate.title
                                    val merged = mergeEmpty(fields, candidate.fields)
                                    if (fields.toList() != merged) usedAI = true
                                    merged.forEachIndexed { i, text -> fields[i] = text }
                                    review = false
                                }
                            }) { Text("填入空栏与未编辑的标题") }
                            TextButton(onClick = { HandoverCandidates.drop(conversation.id, candidate) }) { Text("丢弃候选，保留已填内容") }
                        }
                    } else Text("需要 AI 初稿时，可在主对话请求「准备交接初稿」，批准工具后到这里审阅。", style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { picking = !picking }) { Text((if (picking) "收起引用" else "选择消息与工具记录") + " · 已选 ${excerpts.size}") }
                    if (picking) ExcerptPicker(conversation, excerpts) { excerpts = it }
                    TextButton(onClick = { includeFacts = !includeFacts }) {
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
                    if (conversation.todos.isNotEmpty()) TextButton(enabled = fields[3].isBlank(), onClick = {
                        tasksFrom = conversation.todos.toList()
                        fields[3] = pendingForHandover(conversation.todos)
                    }) { Text("填入未做栏 · 最多 8 项") }
                    handoverFields.forEachIndexed { i, name ->
                        TextButton(modifier = Modifier.fillMaxWidth(), onClick = { editing = if (editing == i) -1 else i }) {
                            Text("${i + 1} · $name", Modifier.weight(1f))
                            Text(if (editing == i) "收起" else if (fields[i].isBlank()) "填写" else "已填 · 编辑")
                        }
                        if (editing == i) OutlinedTextField(value = fields[i], onValueChange = { fields[i] = it; if (i == 3) tasksFrom = null },
                            modifier = Modifier.fillMaxWidth(), label = { Text(name) }, minLines = 2, maxLines = 6)
                    }
                } else {
                    if (notice.isNotBlank()) Text(notice)
                    Text(successor.ifBlank { "按原会话标题续号" }, style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = { rawView = !rawView }) { Text(if (rawView) "阅读预览" else "查看 Markdown 原文") }
                    if (rawView) Text(body, style = MaterialTheme.typography.bodyMedium)
                    else {
                        if (usedAI) Text("含 AI 候选，请核对。")
                        Text("仅供核对，不代表新授权。先查在途结果，不自动重放操作。")
                        handoverFields.forEachIndexed { i, name ->
                            Text(name, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                            Text(fields[i].trim().ifBlank { "未填写" })
                        }
                        val extra = body.substringAfter(handoverText(fields), "")
                        if (extra.isNotBlank()) Text(extra.lines().joinToString("\n") { it.removePrefix("## ").replaceFirst(Regex("^- "), "• ") })
                    }
                    HorizontalDivider()
                    Text("同一助手及有效原文件夹的当前工作区绑定。仅创建未发送草稿，不复制历史、附件或审批。")
                }
            }
        },
        confirmButton = {
            Column(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
                if (body != null && !discard) {
                    val stale = tasksFrom != null && tasksFrom != conversation.todos
                    val ready = !uncertain && !stale && body.encodeToByteArray().size <= 131072 && relayReady(conversation, baseline, blocked, false)
                    if (stale) Text("自动填入后任务已变化，请清空未做栏重新填入，或手动核对编辑。")

                    if (baseline.todos.isNotEmpty()) Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Checkbox(checked = copyPlan, enabled = !busy && created == null,
                            onCheckedChange = { copyPlan = it; armed = false })
                        Text("另带独立清单（${baseline.todos.size} 项，可能随请求发给模型）")
                    }
                    if (!ready) Text(when {
                        uncertain -> "上次创建结果未确认。请返回编辑核对接力记录或检查会话列表，先不要重试。"
                        body.encodeToByteArray().size > 131072 -> "交接超过 128 KiB，请缩短后接力。仍可导出。"
                        else -> "会话有变化或仍有生成、审批、排队或引导。请处理后返回编辑并重新预览。"
                    })
                    val target = created
                    if (target != null) TextButton(onClick = { onCreated(target) }) { Text("打开已创建的草稿") }
                    else Button(enabled = !busy && ready, onClick = {
                        if (!armed) armed = true else if (!busy && created == null) {
                            busy = true
                            scope.launch {
                                try {
                                    val id = createRelay(baseline, body, copyPlan, successor)
                                    created = id
                                    onCreated(id)
                                } catch (e: CancellationException) { throw e }
                                catch (_: Exception) { uncertain = true; link = receipts.getString(key, null); notice = "未确认接力，请先检查会话列表，不要重复创建。" }
                                finally { busy = false; armed = false }
                            }
                        }
                    }) { Text(if (armed) "确认创建 · 不发送" else "接力到新会话") }
                }
            TextButton(enabled = !busy && (discard || excerpts.isNotEmpty() || includeFacts || fields.any { it.isNotBlank() }), onClick = {
                if (discard) onClose()
                else if (body == null) { notice = ""; baseline = conversation; armed = false; copyPlan = false; preview = (if (usedAI) "含 AI 候选内容，需独立核对，不代表授权。\n" else "") + handoverText(fields) + sourceInfo() + quoteExcerpts(excerpts) }
                else try {
                    busy = true
                    export.launch("Studio-Handover-${System.currentTimeMillis()}.md")
                } catch (_: Exception) { busy = false; notice = "无法打开文件选择器。" }
            }) { Text(if (discard) "放弃修改" else if (body == null) "预览" else "导出 Markdown") }
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = { if (discard) discard = false else close() }) {
            Text(if (discard) "继续编辑" else if (body == null) "关闭" else "返回编辑")
        } },
    )
}
