package me.rerere.rikkahub.data.model

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant

class TaskDisplayOrderTest {
    private data class Node(
        val name: String,
        val created: Instant,
        val children: List<Node> = emptyList(),
    )

    private fun order(root: Node, newestFirst: Boolean) = orderTaskTree(
        root = root,
        newestFirst = newestFirst,
        children = { it.children },
        rebuild = { node, children -> node.copy(children = children) },
        createdAt = { it.created },
    )

    @Test
    fun tree_defaults_oldest_first_and_keeps_root_and_hierarchy() {
        val old = Node("old", Instant.ofEpochSecond(1))
        val sameA = Node("same-a", Instant.ofEpochSecond(2))
        val sameB = Node("same-b", Instant.ofEpochSecond(2))
        val new = Node("new", Instant.ofEpochSecond(3))
        val parent = Node("parent", Instant.ofEpochSecond(9), listOf(new, sameA, old, sameB))
        val root = Node("root", Instant.ofEpochSecond(100), listOf(parent))

        val ordered = order(root, newestFirst = false)

        assertEquals("root", ordered.name)
        assertEquals(listOf("old", "same-a", "same-b", "new"), ordered.children.single().children.map { it.name })
        assertEquals(listOf("new", "same-a", "same-b", "old"), order(root, true).children.single().children.map { it.name })
    }

    @Test
    fun checklist_original_and_stable_partition_use_original_indices() {
        val statuses = listOf(
            TodoStatus.COMPLETED,
            TodoStatus.PENDING,
            TodoStatus.CANCELLED,
            TodoStatus.IN_PROGRESS,
            TodoStatus.PENDING,
            TodoStatus.COMPLETED,
        )
        assertEquals(listOf(0, 1, 2, 3, 4, 5), todoDisplayIndices(statuses, false))
        assertEquals(listOf(1, 3, 4, 0, 2, 5), todoDisplayIndices(statuses, true))
    }

    @Test
    fun checklist_empty_and_short_lists_are_safe() {
        assertEquals(emptyList<Int>(), todoDisplayIndices(emptyList(), true))
        assertEquals(listOf(0), todoDisplayIndices(listOf(TodoStatus.CANCELLED), true))
        assertEquals(listOf(0), todoDisplayIndices(listOf(TodoStatus.PENDING), false))
    }

    @Test
    fun display_order_does_not_change_edit_target_or_stored_order() {
        val original = listOf(
            TodoItem("done", TodoStatus.COMPLETED, "a"),
            TodoItem("open", TodoStatus.PENDING, "b"),
            TodoItem("cancelled", TodoStatus.CANCELLED, "c"),
        )
        val display = todoDisplayIndices(original.map { it.status }, true)
        assertEquals(listOf(1, 0, 2), display)

        val edited = original.toggleTodoCompletedAt(display.first())

        assertEquals(listOf("a", "b", "c"), edited.map { it.id })
        assertEquals(listOf(TodoStatus.COMPLETED, TodoStatus.COMPLETED, TodoStatus.CANCELLED), edited.map { it.status })
    }
}
