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
