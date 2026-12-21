package me.rerere.rikkahub.data.ai.tools

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.rikkahub.data.model.TodoItem
import me.rerere.rikkahub.data.model.TodoStatus
import me.rerere.rikkahub.utils.JsonInstant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TodoToolsTest {
    @Test fun subtreeReadMoveAndRevisionCheck() {
        val items = listOf(TodoItem("source", id = "s"), TodoItem("branch", id = "b", parentId = "s"),
            TodoItem("needle", id = "leaf", parentId = "b"), TodoItem("dest", id = "d"))
        val revision = planRevision(items)
        val next = editPlanRow(items, revision, "b", "renamed", "d")
        assertTrue(todoPage(next, 0, "d", "needle").contains("matches=1"))
        assertTrue(todoPage(next, 0, "s").contains("matches=1"))
        assertTrue(runCatching { editPlanRow(next, revision, "b", "overwrite", null) }.isFailure)
        assertTrue(runCatching { editPlanRow(items, revision, "s", null, "leaf") }.isFailure)
    }

    @Test fun appendPreservesSiblingsAndRendersAncestors() {
        val root = TodoItem("root", id = "r")
        val child = TodoItem("child", id = "c", parentId = "r")
        val rows = appendPlanItem(listOf(root, child), "leaf", "c")
        assertEquals(child, rows[1])
        assertTrue(buildTodoPrompt(rows).contains("    - [ ] ${rows.last().id} (parentId=c) leaf"))
        assertTrue(runCatching { appendPlanItem(rows, "leaf", "c") }.isFailure)
    }

    @Test fun longPromptPreservesActiveTailAndRequiresAllIds() {
        val rows = (1..500).map { TodoItem("task $it", id = "id$it") } +
            TodoItem("active tail", TodoStatus.IN_PROGRESS, "tail", "id500")
        val prompt = buildTodoPrompt(rows)
        assertTrue(prompt.length < 4096)
        assertTrue(prompt.contains("active tail") && prompt.contains("task 500"))
        assertTrue(prompt.contains("omitted="))
        assertTrue(!safePlanReplacement(rows, rows.take(50)))
        assertTrue(safePlanReplacement(rows, rows))
        assertTrue(todoPage(rows, 500).contains("active tail"))
        assertTrue(todoPage(rows, 0).contains("next=10"))
    }


    @Test
    fun `prompt lists every item with a status mark`() {
        val todos = listOf(
            TodoItem("读代码", TodoStatus.COMPLETED),
            TodoItem("改实现", TodoStatus.IN_PROGRESS),
            TodoItem("跑测试", TodoStatus.PENDING),
            TodoItem("不做的", TodoStatus.CANCELLED),
        )

        val prompt = buildTodoPrompt(todos)

        assertTrue(prompt.contains("- [x] 读代码"))
        assertTrue(prompt.contains("- [>] 改实现"))
        assertTrue(prompt.contains("- [ ] 跑测试"))
        assertTrue(prompt.contains("- [-] 不做的"))
        assertTrue(prompt.contains("todo_write"))
        // [-] 才认得出来是用户取消的，得配一行图例
        assertTrue(prompt.contains("[-] cancelled by the user"))
    }

    @Test
    fun `todo item round trips through json with snake case status`() {
        val todos = listOf(
            TodoItem("a", TodoStatus.IN_PROGRESS),
            TodoItem("b", TodoStatus.COMPLETED),
            TodoItem("c", TodoStatus.CANCELLED),
        )

        val json = JsonInstant.encodeToString(todos)
        val decoded = JsonInstant.decodeFromString<List<TodoItem>>(json)

        assertEquals(todos, decoded)
        assertTrue(json.contains("in_progress"))
        assertTrue(json.contains("completed"))
        // 新加的 cancelled 也要钉住线上格式：旧的存量数据靠它判断降级后还能不能读
        assertTrue(json.contains("cancelled"))
    }

    @Test
    fun `status synonyms are accepted`() {
        fun status(value: String?): TodoStatus = buildJsonObject {
            if (value != null) put("status", value)
        }.parseStatus()

        assertEquals(TodoStatus.IN_PROGRESS, status("in_progress"))
        assertEquals(TodoStatus.IN_PROGRESS, status("In-Progress"))
        assertEquals(TodoStatus.IN_PROGRESS, status("  doing  "))
        assertEquals(TodoStatus.IN_PROGRESS, status("running"))
        assertEquals(TodoStatus.COMPLETED, status("done"))
        assertEquals(TodoStatus.COMPLETED, status("FINISHED"))
        assertEquals(TodoStatus.COMPLETED, status("completed"))
        // 认不出来的写法一律当未开始, 不要猜成进行中
        assertEquals(TodoStatus.CANCELLED, status("cancelled"))
        assertEquals(TodoStatus.CANCELLED, status("Canceled"))
        assertEquals(TodoStatus.CANCELLED, status("dropped"))
        assertEquals(TodoStatus.PENDING, status("whatever"))
        assertEquals(TodoStatus.PENDING, status(null))
    }
}
