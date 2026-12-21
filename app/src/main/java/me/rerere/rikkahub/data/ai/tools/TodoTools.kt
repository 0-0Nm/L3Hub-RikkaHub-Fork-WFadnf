package me.rerere.rikkahub.data.ai.tools

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.PortablePlan
import me.rerere.rikkahub.data.model.MAX_TODO_TEXT_CHARS
import me.rerere.rikkahub.data.model.TodoItem
import me.rerere.rikkahub.data.model.TodoStatus
import me.rerere.rikkahub.data.model.newTodoId
import me.rerere.rikkahub.data.model.todoLeaves
import me.rerere.rikkahub.data.model.treeRows
import me.rerere.rikkahub.data.model.hasValidTodoTopology
import me.rerere.rikkahub.data.repository.ConversationRepository
import org.koin.java.KoinJavaComponent.getKoin
import kotlin.uuid.Uuid

/** 两个工具参数里共用的状态枚举, 加新状态只改这一处 */
private val TODO_STATUS_ENUM: JsonArray = buildJsonArray {
    TodoStatus.entries.forEach { add(JsonPrimitive(it.name.lowercase())) }
}

const val TODO_WRITE_TOOL_NAME = "todo_write"
const val TODO_UPDATE_TOOL_NAME = "todo_update"

/**
 * 会话级任务清单工具。
 *
 * 清单存在 conversation 表里而不是消息历史里, 上下文压缩不会把它删掉,
 * 每次请求还会重新拼进系统提示词, 所以长任务不会因为压缩而丢掉目标。
 */
fun createTodoTools(
    conversationRepository: ConversationRepository,
    conversationId: Uuid,
): List<Tool> = listOf(
    Tool(
        name = TODO_WRITE_TOOL_NAME,
        description = """
            Create or replace the native task list for this conversation. In ordinary chat use it only for an explicit structured plan/checklist or meaningful multi-step work, never simple Q&A.
            In plan mode, write pending steps first for meaningful planning. Pass the full list every time: it replaces the previous one. Keep exactly one item in_progress, mark items completed only after real progress,
            and keep items short and concrete (one line each). The list is shown to the user as a pinned card in the chat, and the user can also edit it
            by hand between turns — if a status looks different from what you set, the user changed it; trust that, and never re-open a `cancelled` item.
        """.trimIndent().replace("\n", " "),
        parameters = {
            InputSchema.Obj(
                properties = buildJsonObject {
                    put("todos", buildJsonObject {
                        put("type", "array")
                        put("description", "Full task list, in execution order")
                        put("items", buildJsonObject {
                            put("type", "object")
                            put("properties", buildJsonObject {
                                put("content", buildJsonObject {
                                    put("type", "string")
                                    put("description", "One-line task description")
                                })
                                // 已存在的项把 id 原样带回来, 后续才能用 todo_update 单条更新
                                put("id", buildJsonObject {
                                    put("type", "string")
                                    put("description", "Omit for a new item; pass back the id shown in the current list to keep it")
                                })
                                put("parentId", buildJsonObject {
                                    put("type", "string")
                                    put("description", "Parent's stable id for a child item. Preserve existing parentId; omit for a top-level item.")
                                })
                                put("status", buildJsonObject {
                                    put("type", "string")
                                    put("enum", TODO_STATUS_ENUM)
                                })
                            })
                            put("required", buildJsonArray { add(JsonPrimitive("content")) })
                        })
                    })
                },
                required = listOf("todos"),
            )
        },
        needsApproval = { false },
        execute = {
            val params = it.jsonObject
            val raw = params["todos"] as? JsonArray
                ?: error("todos is required")
            val current = readTodos(conversationRepository, conversationId)
                ?: error("Cannot verify current tasks; no changes saved")
            val items = raw.map { element ->
                val obj = runCatching { element.jsonObject }.getOrNull()
                val content = obj?.get("content")?.jsonPrimitive?.contentOrNull
                    ?.trim()
                    ?.also { require(it.length <= MAX_TODO_TEXT_CHARS) { "Task text exceeds 300 characters" } }
                    ?.takeIf { text -> text.isNotEmpty() }
                require(obj != null && content != null) { "Invalid item; no changes saved" }
                // 已经带 id 的原样保留，没有的补一个：后续 todo_update 靠它定位单条
                val id = obj.get("id")?.jsonPrimitive?.contentOrNull
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?: newTodoId()
                val parentId = obj["parentId"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                TodoItem(content = content, status = obj.parseStatus(), id = id, parentId = parentId)
            }
            require(items.all { row -> row.id?.matches(Regex("[A-Za-z0-9_-]{1,64}")) == true }) {
                "Invalid task ID; nothing saved"
            }
            require(safePlanReplacement(current, items)) {
                "Partial or stale plan: retain every existing ID in a large plan. Use todo_read and todo_update."
            }
            writeTodos(conversationRepository, conversationId, items, expectedTodos = current)

            val leaves = items.todoLeaves()
            val completed = leaves.count { it.status == TodoStatus.COMPLETED }
            val cancelled = leaves.count { it.status == TodoStatus.CANCELLED }
            val inProgress = leaves.count { it.status == TodoStatus.IN_PROGRESS }
            listOf(
                UIMessagePart.Text(
                    buildString {
                        appendLine(
                            "total=${items.size} leaves=${leaves.size} completed=$completed cancelled=$cancelled " +
                                "inProgress=${leaves.firstOrNull { it.status == TodoStatus.IN_PROGRESS }?.content ?: "none"}"
                        )
                        if (inProgress > 1) {
                            appendLine("warning: $inProgress items are in_progress, keep exactly one")
                        }
                        append("Current todo list:\n")
                        append(formatTodoLines(items))
                    }
                )
            )
        },
    ),
    createTodoUpdateTool(conversationRepository, conversationId),
    Tool(
        name = "todo_append",
        description = "Append one pending task without replacing other rows. Optional parentId; at most seven levels. Do not duplicate an existing task.",
        parameters = { InputSchema.Obj(properties = buildJsonObject {
            put("content", buildJsonObject { put("type", "string") })
            put("parentId", buildJsonObject { put("type", "string") })
        }, required = listOf("content")) },
        needsApproval = { false },
        execute = {
            val params = it.jsonObject
            val text = params["content"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
            val parent = params["parentId"]?.jsonPrimitive?.contentOrNull
            val previous = readTodos(conversationRepository, conversationId) ?: error("Plan unavailable")
            val next = appendPlanItem(previous, text, parent)
            writeTodos(conversationRepository, conversationId, next, expectedTodos = previous)
            listOf(UIMessagePart.Text("Added id=${next.last().id} total=${next.size}\n" + formatTodoLines(next)))
        },
    ),
    Tool(
        name = "todo_read",
        description = "Read up to 10 current tasks from a zero-based offset, including IDs and parents. Never replace a plan from a partial page.",
        parameters = { InputSchema.Obj(properties = buildJsonObject {
            put("offset", buildJsonObject { put("type", "integer") })
        }) },
        isReadOnly = true,
        needsApproval = { false },
        execute = {
            val offset = it.jsonObject["offset"]?.let { value -> value.jsonPrimitive.content.toInt() } ?: 0
            val tasks = readTodos(conversationRepository, conversationId) ?: error("Plan not available")
            listOf(UIMessagePart.Text(todoPage(tasks, offset)))
        },
    ),
)

/**
 * 列表写入口。会话在内存里也有一份状态，只写库的话聊天页要等重新加载才更新；
 * 只改内存的话归属节点要等下一次整条保存才落库。两者都交给 ChatService 处理。
 */
private suspend fun writeTodos(
    conversationRepository: ConversationRepository,
    conversationId: Uuid,
    items: List<TodoItem>,
    expectedTodos: List<TodoItem>? = null,
) {
    require(PortablePlan.fits(items)) { "Plan exceeds safe storage budget; nothing was truncated or saved." }
    val chatService = runCatching { getKoin().get<me.rerere.rikkahub.service.ChatService>() }.getOrNull()
    if (chatService != null) {
        chatService.updateTodos(conversationId, items, protectChildren = true, expectedTodos = expectedTodos)
    } else {
        conversationRepository.updateTodos(conversationId, items, protectChildren = true, expectedTodos = expectedTodos)
    }
}

/**
 * 单条更新。
 *
 * 让模型「翻一个状态」时不必把整张表复述一遍：既省 token，也少一类手滑改坏别的项。
 * id 由 todo_write 分配并显示在清单里。
 */
private fun createTodoUpdateTool(
    conversationRepository: ConversationRepository,
    conversationId: Uuid,
): Tool = Tool(
    name = TODO_UPDATE_TOOL_NAME,
    description = """
        Change the status of one task without rewriting the whole list, only after real progress.
        Use the id shown next to each item (for example `3f2a9c1d`). Prefer this over todo_write once the list exists.
    """.trimIndent().replace("\n", " "),
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("id", buildJsonObject {
                    put("type", "string")
                    put("description", "Item id from the current task list")
                })
                put("status", buildJsonObject {
                    put("type", "string")
                    put("enum", TODO_STATUS_ENUM)
                })
            },
            required = listOf("id", "status"),
        )
    },
    needsApproval = { false },
    execute = {
        val params = it.jsonObject
        val id = params["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        require(id.isNotEmpty()) { "id is required" }
        val status = params.parseStatus()
        val current = readTodos(conversationRepository, conversationId)
            ?: error("This conversation is not loaded; call todo_write with the full list instead")
        val index = current.indexOfFirst { it.id == id }
        if (index < 0) {
            error(
                "Unknown todo id '$id'. Current ids: ${current.take(12).joinToString { it.id ?: "-" }} (use todo_read for more). " +
                    "If the list was written before ids existed, call todo_write once to assign them."
            )
        }
        val updated = current.toMutableList().apply { this[index] = this[index].copy(status = status) }
        writeTodos(conversationRepository, conversationId, updated, expectedTodos = current)

        val leaves = updated.todoLeaves()
        val completed = leaves.count { it.status == TodoStatus.COMPLETED }
        val cancelled = leaves.count { it.status == TodoStatus.CANCELLED }
        val inProgress = leaves.count { it.status == TodoStatus.IN_PROGRESS }
        listOf(
            UIMessagePart.Text(
                buildString {
                    appendLine("updated id=$id status=${status.name.lowercase()}")
                    appendLine(
                        "total=${updated.size} leaves=${leaves.size} completed=$completed cancelled=$cancelled inProgress=$inProgress"
                    )
                    if (inProgress > 1) appendLine("warning: $inProgress items are in_progress, keep exactly one")
                    append("Current todo list:\n")
                    append(formatTodoLines(updated))
                }
            )
        )
    },
)

/** 当前清单：优先内存（会话已加载），否则读库 */
private suspend fun readTodos(
    conversationRepository: ConversationRepository,
    conversationId: Uuid,
): List<TodoItem>? {
    runCatching { getKoin().get<me.rerere.rikkahub.service.ChatService>() }
        .getOrNull()
        ?.currentTodos(conversationId)
        ?.let { return it }
    return runCatching { conversationRepository.getConversationById(conversationId)?.todos }.getOrNull()
}

/** 模型的输出不一定守规矩, 常见的同义写法都收下 */
internal fun JsonObject.parseStatus(): TodoStatus {
    val value = this["status"]?.jsonPrimitive?.contentOrNull
        ?.trim()
        ?.lowercase()
        ?.replace('-', '_')
        ?.replace(' ', '_')
        ?: return TodoStatus.PENDING
    return when (value) {
        "in_progress", "inprogress", "running", "doing", "active", "current" -> TodoStatus.IN_PROGRESS
        "completed", "complete", "done", "finished", "resolved" -> TodoStatus.COMPLETED
        "cancelled", "canceled", "cancel", "dropped", "skipped", "abandoned" -> TodoStatus.CANCELLED
        else -> TodoStatus.PENDING
    }
}

/** 拼进系统提示词的任务清单, 用纯文本以免模型误以为是工具结果 */
fun buildTodoPrompt(todos: List<TodoItem>): String = buildString {
    appendLine("## Current task list")
    append(
        "Marks: [x] done, [>] in progress, [ ] pending, " +
            "[-] cancelled by the user (dropped on purpose, do not redo it).\n"
    )
    append(formatTodoLines(todos))
    append("Prefer todo_update. Use todo_write only with the full list. It survives context compression; the user sees it as a pinned card and can tick items off by hand, so the statuses here are the shared truth.")
}

/** 清单的纯文本形式：一行一条，带状态标记 */
internal fun appendPlanItem(previous: List<TodoItem>, text: String, parent: String?): List<TodoItem> {
    require(text.isNotBlank() && text.length <= MAX_TODO_TEXT_CHARS)
    require(previous.none { it.content == text && it.parentId == parent }) { "Duplicate task; use todo_read" }
    if (parent != null) require(previous.any { it.id == parent && it.status != TodoStatus.CANCELLED })
    val next = previous + TodoItem(text, id = newTodoId(), parentId = parent)
    require(next.hasValidTodoTopology()) { "Invalid hierarchy or depth above seven" }
    return next
}

private const val PROMPT_BUDGET = 3400

internal fun todoPage(items: List<TodoItem>, offset: Int): String {
    require(offset in 0..items.size)
    val end = minOf(offset + 10, items.size)
    val next = if (end < items.size) end.toString() else "end"
    return "total=${items.size} offset=$offset next=$next\n" +
        me.rerere.rikkahub.utils.JsonInstant.encodeToString(items.subList(offset, end))
}

private fun needsSummary(items: List<TodoItem>) = items.sumOf {
    it.content.length + (it.id?.length ?: 0) + (it.parentId?.length ?: 0) + 36
} > PROMPT_BUDGET

internal fun safePlanReplacement(current: List<TodoItem>, next: List<TodoItem>): Boolean {
    if (!needsSummary(current)) return true
    val ids = next.mapNotNull { it.id }.toSet()
    val legacy = next.groupingBy { it.content to it.status }.eachCount().toMutableMap()
    return current.all { item ->
        if (item.id != null) item.id in ids else {
            val key = item.content to item.status
            val count = legacy[key] ?: 0
            legacy[key] = count - 1
            count > 0
        }
    }
}

private fun formatTodoLines(todos: List<TodoItem>): String {
    if (!needsSummary(todos)) return renderTodoLines(todos)
    val parents = todos.mapIndexedNotNull { i, t -> t.id?.let { it to i } }.toMap()
    val chosen = linkedSetOf<Int>()
    var left = PROMPT_BUDGET
    for (state in listOf(TodoStatus.IN_PROGRESS, TodoStatus.PENDING, TodoStatus.CANCELLED, TodoStatus.COMPLETED)) {
        for ((index, item) in todos.withIndex()) {
            if (item.status != state || index in chosen) continue
            val group = mutableListOf(index)
            var parent = item.parentId
            while (parent != null && group.size < 7) {
                val ancestor = parents[parent] ?: break
                if (ancestor in chosen || ancestor in group) break
                group.add(ancestor)
                parent = todos[ancestor].parentId
            }
            val cost = group.sumOf { i ->
                val row = todos[i]
                row.content.length + (row.id?.length ?: 0) + (row.parentId?.length ?: 0) + 36
            }
            if (cost <= left) { chosen.addAll(group); left -= cost }
            if (left < 24) break
        }
    }
    return "Partial plan: total=${todos.size} omitted=${todos.size - chosen.size}. Use todo_read(offset) and todo_update; never replace from this summary.\n" +
        renderTodoLines(todos, chosen)
}

private fun renderTodoLines(todos: List<TodoItem>, selected: Set<Int>? = null): String = buildString {
    val rows = todos.treeRows(todos.indices.toList())
    val statuses = HashMap<String, TodoStatus>()
    val groups = todos.filter { it.parentId != null }.groupBy { it.parentId }
    for ((index, _) in rows.asReversed()) {
        val item = todos[index]
        val id = item.id ?: continue
        val group = groups[id] ?: continue
        val active = group.map { statuses[it.id] ?: it.status }.filterNot { it == TodoStatus.CANCELLED }
        statuses[id] = when {
            active.isEmpty() -> TodoStatus.CANCELLED
            active.all { it == TodoStatus.COMPLETED } -> TodoStatus.COMPLETED
            TodoStatus.IN_PROGRESS in active -> TodoStatus.IN_PROGRESS
            else -> TodoStatus.PENDING
        }
    }
    for ((index, depth) in rows) {
        if (selected != null && index !in selected) continue
        val item = todos[index]
        val parentId = item.parentId
        val status = statuses[item.id] ?: item.status
        val mark = when (status) {
            TodoStatus.COMPLETED -> "[x]"
            TodoStatus.IN_PROGRESS -> "[>]"
            TodoStatus.PENDING -> "[ ]"
            TodoStatus.CANCELLED -> "[-]"
        }
        val id = item.id?.let { "$it " }.orEmpty()
        val prefix = "  ".repeat(depth)
        val relation = parentId?.let { "(parentId=$it) " }.orEmpty()
        appendLine("$prefix- $mark $id$relation${item.content}")
    }
}
