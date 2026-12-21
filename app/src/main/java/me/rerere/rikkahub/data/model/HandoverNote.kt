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
