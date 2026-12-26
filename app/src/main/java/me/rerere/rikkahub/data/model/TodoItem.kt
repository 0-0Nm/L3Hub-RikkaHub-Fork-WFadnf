package me.rerere.rikkahub.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.uuid.Uuid

/** 单条任务文本上限 */
const val MAX_TODO_TEXT_CHARS = 300

/**
 * 会话级任务清单。存在 conversation 表里, 不放进消息历史, 上下文压缩后依然保留。
 */
@Serializable
data class TodoItem(
    val content: String,
    val status: TodoStatus = TodoStatus.PENDING,
    /**
     * 稳定标识，供 todo_update 单条翻状态用。
     * 老数据里没有这个字段（null），读出来照常显示；todo_write 或手动编辑会补上。
     */
    val id: String? = null,
    /** Parent ID, null for legacy and top-level tasks. */
    val parentId: String? = null,
)

@Serializable
enum class TodoStatus {
    @SerialName("pending")
    PENDING,

    @SerialName("in_progress")
    IN_PROGRESS,

    @SerialName("completed")
    COMPLETED,

    /**
     * 用户手动取消的任务。
     * 仍然留在清单里, 好让模型知道「这条别做了」；直接删掉的话它下一轮会当成还没做过再写回来。
     */
    @SerialName("cancelled")
    CANCELLED,
}

/** 手动编辑时新项用的 id，格式和 todo_write 分配的短 id 一致 */
fun newTodoId(): String = Uuid.random().toString().take(8)

/**
 * 老清单里的项可能没有 id（todo_update 之前写的）。
 * 手动编辑时顺手补上，之后模型的 todo_update 才认得出是哪一条；已经有 id 的保持原样。
 */
internal fun List<TodoItem>.ensureTodoIds(): List<TodoItem> =
    map { item -> if (item.id.isNullOrBlank()) item.copy(id = newTodoId()) else item }

/**
 * 点一下标记 = 完成 / 撤回。
 *
 * 已完成和已取消的都退回未开始：这两者都是「不打算现在做」，点一下是撤回那次决定，
 * 而不是把它直接标成做完。未开始和进行中才算完成。
 */
fun List<TodoItem>.toggleTodoCompletedAt(index: Int): List<TodoItem> {
    val item = getOrNull(index) ?: return this
    val next = when (item.status) {
        TodoStatus.COMPLETED, TodoStatus.CANCELLED -> TodoStatus.PENDING
        TodoStatus.PENDING, TodoStatus.IN_PROGRESS -> TodoStatus.COMPLETED
    }
    return setTodoStatusAt(index, next)
}

/**
 * 手动改某一条的状态。
 *
 * 清单一直约定「同一时刻只有一项进行中」，所以标记新的进行中时，原来那一项退回未开始，
 * 否则模型下一轮会看到两条进行中，它自己也拿不准该接着做哪条。
 */
fun List<TodoItem>.setTodoStatusAt(index: Int, status: TodoStatus): List<TodoItem> {
    val item = getOrNull(index) ?: return this
    if (item.status == status) return this
    val next = mapIndexed { i, todo ->
        when {
            i == index -> todo.copy(status = status)
            status == TodoStatus.IN_PROGRESS && todo.status == TodoStatus.IN_PROGRESS ->
                todo.copy(status = TodoStatus.PENDING)

            else -> todo
        }
    }
    return next.ensureTodoIds()
}

/** 移除一条。用户嫌清单太长时用；只想表达「别做这个」用 [setTodoStatusAt] + [TodoStatus.CANCELLED] */
fun List<TodoItem>.removeTodoAt(index: Int): List<TodoItem> {
    if (index !in indices) return this
    if (this[index].id?.let { id -> any { it.parentId == id } } == true) return this
    return toMutableList().apply { removeAt(index) }.ensureTodoIds()
}

/**
 * 清单里还有没有没做完的项。
 *
 * 全部完成或全部取消之后就不必再提醒模型了：那份清单里没有任何可执行的信息，
 * 每一批再贴一遍只是往上下文里塞同一段「都做完了」。
 *
 * 只管提醒。界面那张卡片另有开关（hideCompletedTodoCard），判的是「全部完成」，
 * 取消项也算占位，两者不是一回事，不要合并。
 */
fun List<TodoItem>.hasActiveTodo(): Boolean =
    todoLeaves().any { it.status == TodoStatus.PENDING || it.status == TodoStatus.IN_PROGRESS }

/** Group rows summarize their children, never count them as additional work. */
internal fun List<TodoItem>.todoLeaves(): List<TodoItem> {
    val parents = mapNotNull { it.parentId }.toSet()
    if (parents.isEmpty() || !hasValidTodoTopology()) return this
    return filterNot { it.id in parents }
}

/**
 * 追加一条。空文本和超上限都不改清单，返回原样。
 *
 * 一律以未开始加入：留一个 status 参数的话，调用方传 IN_PROGRESS 就能造出两条进行中，
 * 而「同一时刻只有一项进行中」是这个清单的约定。要标进行中就接着调 [setTodoStatusAt]。
 */
fun List<TodoItem>.addTodo(content: String): List<TodoItem> {
    val text = content.trim().take(MAX_TODO_TEXT_CHARS)
    if (text.isEmpty()) return this
    return (this + TodoItem(content = text, status = TodoStatus.PENDING, id = newTodoId())).ensureTodoIds()
}


internal data class TodoChildProgress(val completed: Int, val total: Int) {
    val isComplete: Boolean get() = total > 0 && completed == total
}

internal fun List<TodoItem>.progressIndex(): Map<String, TodoChildProgress> {
    val groups = mapNotNull { it.parentId }.associateWith { intArrayOf(0, 0) }
    val parents = associate { it.id to it.parentId }
    for (leaf in this) {
        if (leaf.id in groups || leaf.status == TodoStatus.CANCELLED) continue
        var parent = leaf.parentId
        var depth = 0
        while (parent != null && depth++ < 7) {
            val stats = groups[parent] ?: break
            stats[1]++
            if (leaf.status == TodoStatus.COMPLETED) stats[0]++
            parent = parents[parent]
        }
    }
    return groups.mapValues { TodoChildProgress(it.value[0], it.value[1]) }
}

internal fun List<TodoItem>.childProgress(parentId: String): TodoChildProgress =
    progressIndex()[parentId] ?: TodoChildProgress(0, 0)

internal fun List<TodoItem>.addTodoChild(parentId: String, content: String): List<TodoItem> {
    val text = content.trim().take(MAX_TODO_TEXT_CHARS)
    if (text.isEmpty() || parentId.isBlank() || none { it.id == parentId && it.status != TodoStatus.CANCELLED }) return this
    val result = (this + TodoItem(content = text, id = newTodoId(), parentId = parentId)).ensureTodoIds()
    return if (result.hasValidTodoTopology()) result else this
}

internal fun List<TodoItem>.hasValidTodoTopology(): Boolean {
    val byId = mutableMapOf<String, TodoItem>()
    for (item in this) {
        val id = item.id
        if (id == null) { if (item.parentId != null) return false }
        else if (id.isBlank() || byId.put(id, item) != null) return false
    }
    for (row in this) {
        var depth = 1
        var parent = row.parentId
        while (parent != null) {
            if (++depth > 7) return false
            val p = byId[parent] ?: return false
            parent = p.parentId
        }
    }
    return true
}

internal fun List<TodoItem>.treeRows(order: List<Int>, expanded: Set<String>? = null): List<Pair<Int, Int>> {
    if (!hasValidTodoTopology()) return order.map { it to 0 }
    val children = order.groupBy { this[it].parentId }
    val rows = mutableListOf<Pair<Int, Int>>()
    fun walk(parent: String?, level: Int) {
        for (index in children[parent].orEmpty()) {
            rows.add(index to level)
            val id = this@treeRows[index].id ?: continue
            if (expanded == null || id in expanded) walk(id, level + 1)
        }
    }
    walk(null, 0)
    return rows
}

/** A legacy whole-list write must never clear, move or flatten an existing child. */
internal fun List<TodoItem>.preservesExistingTodoChildren(replacement: List<TodoItem>): Boolean {
    if (!hasValidTodoTopology() || !replacement.hasValidTodoTopology()) return false
    val byId = replacement.filter { it.id != null }.associateBy { it.id }
    return all { item ->
        val next = byId[item.id]
        val keepParent = item.parentId == null || next?.parentId == item.parentId
        val keepCancelled = item.status != TodoStatus.CANCELLED || item.id == null || next == item
        keepParent && keepCancelled
    }
}

/** Manual group edits only. Freeze the entire list, not just a count or visible rows. */
internal class TodoBranchSnapshot private constructor(
    private val original: List<TodoItem>,
    val root: TodoItem,
    private val ids: Set<String>,
    val groups: Set<String>,
) {
    val count: Int get() = ids.size

    fun matches(current: List<TodoItem>) = current == original

    fun rename(current: List<TodoItem>, name: String): List<TodoItem>? {
        val text = name.trim()
        if (!matches(current) || text.isEmpty() || text.length > MAX_TODO_TEXT_CHARS || text == root.content) return null
        return current.map { if (it.id == root.id) it.copy(content = text) else it }
    }

    fun remove(current: List<TodoItem>, keepChildren: Boolean): List<TodoItem>? {
        if (!matches(current)) return null
        if (!keepChildren) return current.filterNot { it.id in ids }
        return current.mapNotNull {
            when {
                it.id == root.id -> null
                it.parentId == root.id -> it.copy(parentId = root.parentId)
                else -> it
            }
        }
    }

    companion object {
        fun capture(todos: List<TodoItem>, id: String): TodoBranchSnapshot? {
            val original = todos.toList()
            if (!original.hasValidTodoTopology()) return null
            val root = original.firstOrNull { it.id == id } ?: return null
            val children = original.groupBy { it.parentId }
            if (id !in children) return null
            val ids = mutableSetOf<String>()
            fun visit(key: String) {
                ids.add(key)
                for (child in children[key].orEmpty()) visit(requireNotNull(child.id))
            }
            visit(id)
            return TodoBranchSnapshot(original, root, ids, ids.filterTo(mutableSetOf()) { it in children })
        }
    }
}

internal data class ExecutionSummary(val nodes: Int, val leaves: List<TodoItem>) {
    val parents = nodes - leaves.size
    val completed = leaves.count { it.status == TodoStatus.COMPLETED }
    val cancelled = leaves.count { it.status == TodoStatus.CANCELLED }
    val countable = leaves.size - cancelled
    fun explain(): String {
        val ratio = if (countable == 0) "无可执行项" else "$completed/$countable"
        return "共 $nodes 个节点：$parents 个父节点、${leaves.size} 个末级任务。" +
            "执行进度 $ratio，只统计末级任务，已取消 $cancelled 个不计入分母。"
    }
}

internal fun List<TodoItem>.executionSummary() = ExecutionSummary(size, todoLeaves())
