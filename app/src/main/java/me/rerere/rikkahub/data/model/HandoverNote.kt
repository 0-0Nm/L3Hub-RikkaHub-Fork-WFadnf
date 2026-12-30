package me.rerere.rikkahub.data.model

internal val handoverFields = listOf("已做＋已验", "已做＋未验", "推测与未知", "未做与接手顺序",
    "用户决定与否决", "AI 建议（未确认）", "在途操作与待拍板")

internal fun handoverText(fields: List<String>): String = buildString {
    require(fields.size == handoverFields.size)
    appendLine("# 会话交接")
    appendLine("仅供核对，不代表新授权。先查在途结果，不自动重放操作。")
    fields.forEachIndexed { index, value ->
        appendLine()
        appendLine("## ${index + 1}. ${handoverFields[index]}")
        appendLine(value.trim().ifEmpty { "未填写" })
    }
}

internal fun pendingForHandover(items: List<TodoItem>): String {
    val active = items.todoLeaves().filter { it.status == TodoStatus.IN_PROGRESS || it.status == TodoStatus.PENDING }
        .sortedByDescending { it.status == TodoStatus.IN_PROGRESS }
    return buildString {
        active.take(8).forEach { appendLine("- ${if (it.status == TodoStatus.IN_PROGRESS) "进行中" else "待办"} ${it.content}") }
        if (active.size > 8) appendLine("另有 ${active.size - 8} 项未列出，请核对原清单。")
    }.trim()
}

internal val factLabels = listOf("项目名称", "开发目标版本", "远端分支与提交", "证据来源", "核对人及核对时间")

internal fun projectEvidence(values: List<String>, source: String, host: String, installed: String, captured: String): String = buildString {
    require(values.size == factLabels.size)
    appendLine("## 版本与来源")
    appendLine("- 来源会话：$source · 采集于 $captured")
    appendLine("- 当前宿主（应用构建）：$host")
    appendLine("- 本机在装（系统查询）：${installed.ifBlank { "未知" }}")
    appendLine("- 以下为手填记录，可能过期，未联网核验：")
    factLabels.forEachIndexed { index, key ->
        appendLine("  - $key：${values[index].trim().replace('\n', ' ').replace('\r', ' ').ifBlank { "未知" }}")
    }
}

internal const val RELAY_TITLE_LIMIT = 120

internal fun checkedRelayTitle(raw: String): String {
    val value = raw.trim()
    require(value.length <= RELAY_TITLE_LIMIT && value.none {
        it.isISOControl() || it == '\u2028' || it == '\u2029'
    }) { "标题需为单行，最多 $RELAY_TITLE_LIMIT 个字符" }
    return value
}

internal fun relayTitle(source: String, requested: String, existing: Set<String>): String =
    checkedRelayTitle(requested).ifEmpty {
        forkConversationTitle(source.trim().ifEmpty { "未命名会话" }, existing)
    }

// A folder is also a live workspace binding. Never accept an ID from the draft.
internal fun Conversation.relayFolderId(
    stored: Conversation,
    folder: me.rerere.rikkahub.data.db.entity.FolderEntity?,
): kotlin.uuid.Uuid? {
    check(stored.id == id && stored.assistantId == assistantId && stored.parentConversationId == null)
    return folderId?.takeIf { candidate ->
        stored.folderId == candidate && folder?.id == candidate.toString() &&
            folder.assistantId == assistantId.toString()
    }
}

internal data class RelayPolicy(
    val quick: Boolean = true, val automatic: Boolean = false, val localTitles: Boolean = false,
)

// A preview is a local choice, not a change to either persistent default.
internal data class RelayTitleInput(val raw: String, val manual: Boolean, val segment: RelaySegment?,
    val ancestor: RelayOperation? = null, val branch: RelayRegistration.Locked? = null)
internal enum class RelayEntry { Preview, Quick, Countdown }
internal class RelayPlan(
    rows: List<TodoItem>, val entry: RelayEntry, private val policy: RelayPolicy,
    choice: Boolean? = null, private val ticket: String? = null,
    private val input: RelayTitleInput? = null,
) {
    private val snapshot = rows.toList()
    val carry = snapshot.isNotEmpty() && when (entry) {
        RelayEntry.Preview -> choice ?: false
        RelayEntry.Quick -> policy.quick
        RelayEntry.Countdown -> policy.automatic
    }
    val label = when {
        snapshot.isEmpty() -> "清单为空 · 携带 0 项"
        carry -> "独立复制 ${snapshot.size} 项 · 后续请求可能发给模型"
        else -> "不带清单 · 携带 0 / ${snapshot.size} 项"
    }
    // Same resolver for preview, quick and countdown. A null result requires review.
    fun naming(source: Conversation, suggested: String, manual: String? = null,
        segment: RelaySegment? = null, inherited: RelaySequence? = null): RelayNaming? =
        RelayNaming.resolve(carry, policy.localTitles, source, suggested, manual, segment, inherited)

    val numbered get() = policy.localTitles
    val branch get() = input?.branch
    fun accepts(prior: RelayRegistration) = when (prior) {
        RelayRegistration.Free -> branch == null
        RelayRegistration.Review -> false
        is RelayRegistration.Locked -> entry == RelayEntry.Preview && prior == branch
    }
    fun currentSeed(entries: Map<String, *>, source: Conversation) = !numbered || input?.segment != null ||
        input?.ancestor == relayAncestor(entries, source)

    fun resolvedTitle(source: Conversation): RelayNaming? = input?.let { value ->
        val inherited = value.ancestor?.takeIf { value.segment == null }?.let { RelaySequence.restore(source, it) }
        naming(source, value.raw, value.raw.takeIf { value.manual }, value.segment, inherited)
    }

    fun valid(rows: List<TodoItem>, current: RelayPolicy, mode: Int, currentTicket: String?): Boolean =
        rows == snapshot && current.localTitles == policy.localTitles &&
            (!numbered || ticket == currentTicket) && when (entry) {
            RelayEntry.Preview -> true
            RelayEntry.Quick -> mode in 1..2 && current.quick == policy.quick
            RelayEntry.Countdown -> mode == 2 && ticket != null && ticket == currentTicket &&
                current.automatic == policy.automatic
        }
}

internal fun Conversation.relayTarget(copyPlan: Boolean, title: String = ""): Conversation {
    require(parentConversationId == null)
    return Conversation(assistantId = assistantId, title = relayTitle(this.title, title, emptySet()),
        messageNodes = emptyList(), todos = if (copyPlan && todos.isNotEmpty()) PortablePlan.checked(todos) else emptyList())
}

internal fun relayReady(current: Conversation, baseline: Conversation, busy: Boolean, queued: Boolean): Boolean =
    !busy && !queued && current.parentConversationId == null && current == baseline &&
        !current.isAwaitingToolApproval && current.config?.liveGuidanceEntries().isNullOrEmpty()

internal fun localHandover(title: String, assistant: String, rows: List<TodoItem>, busy: Boolean): List<String> {
    val leaves = rows.todoLeaves()
    val complete = leaves.filter { it.status == TodoStatus.COMPLETED }
    val pending = pendingForHandover(rows)
    return listOf(
        "本地记录：${title.ifBlank { "未命名会话" }} · ${assistant.ifBlank { "当前助手" }}。清单 ${rows.size} 项，${complete.size} 个末级任务标为完成。",
        complete.take(5).joinToString("\n") { "- 仅据清单状态，待核实：${it.content}" },
        "未读取聊天正文；实际验收结果和远端状态需另行核实。",
        pending, "", "", if (busy) "会话存在进行中操作或待处理输入，接力前请核对。" else "")
}

internal fun mergeEmpty(current: List<String>, draft: List<String>): List<String> {
    require(current.size == handoverFields.size && draft.size == current.size)
    return current.mapIndexed { i, value -> value.ifBlank { draft[i] } }
}

@kotlinx.serialization.Serializable
internal data class SavedHandover(
    val values: List<String>, val ai: Boolean, val captured: String, val title: String = "",
    val manualTitle: Boolean? = null,
) {
    fun isManual() = manualTitle ?: title.isNotEmpty()
    fun checked(): SavedHandover {
        require(values.size == handoverFields.size && values.any { it.isNotBlank() })
        require(values.sumOf { it.encodeToByteArray().size.toLong() } <= 96L * 1024)
        checkedRelayTitle(title)
        java.time.OffsetDateTime.parse(captured)
        return this
    }
}

internal fun relayThreshold(used: Int?, limit: Int?, percent: Int): Boolean =
    percent in setOf(70, 80, 90) && limit != null && limit > 0 && used != null && used > 0 &&
        used.toLong() * 100 >= limit.toLong() * percent

// UI only: never prepend the review label to the draft, export, or relay identity.
internal fun relayReviewLabel(previous: String?, fresh: Boolean, text: CharSequence): String? {
    if (!fresh || previous.isNullOrBlank()) return null
    val origin = when {
        text.startsWith("# 会话交接\n") -> "上一段会话"
        text.startsWith("含 AI 候选，需独立核对。\n# 会话交接\n") ||
            text.startsWith("含 AI 候选内容，需独立核对，不代表授权。\n# 会话交接\n") -> "上一段会话（含 AI 候选）"
        else -> return null
    }
    return "接力草稿 · 来自$origin · 待审阅，未发送"
}
