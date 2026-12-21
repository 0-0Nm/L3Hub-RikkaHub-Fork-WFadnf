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

internal fun Conversation.relayTarget(copyPlan: Boolean): Conversation {
    require(parentConversationId == null)
    return Conversation(assistantId = assistantId, title = "交接 · ${id.toString().take(8)}",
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
internal data class SavedHandover(val values: List<String>, val ai: Boolean, val captured: String) {
    fun checked(): SavedHandover {
        require(values.size == handoverFields.size && values.any { it.isNotBlank() })
        require(values.sumOf { it.encodeToByteArray().size.toLong() } <= 96L * 1024)
        java.time.OffsetDateTime.parse(captured)
        return this
    }
}
