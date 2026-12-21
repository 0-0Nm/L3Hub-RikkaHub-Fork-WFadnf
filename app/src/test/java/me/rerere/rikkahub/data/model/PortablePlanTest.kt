package me.rerere.rikkahub.data.model

import org.junit.Assert.*
import org.junit.Test

class PortablePlanTest {
    @Test fun roundTripPreservesHierarchyAndManualCancellation() {
        val items = listOf(TodoItem("group", TodoStatus.IN_PROGRESS, "p")) + (1..48).map {
            TodoItem("item $it", TodoStatus.entries[it % 4], "id$it", "p")
        }
        val bytes = PortablePlan.encode(items)
        assertEquals(items, PortablePlan.read(bytes.inputStream()))
        assertFalse(bytes.decodeToString().contains("owner"))
    }
    @Test fun failClosedOnInvalidInput() {
        val root = TodoItem("a", id = "a")
        for (items in listOf(emptyList(), listOf(root, root), listOf(root.copy(parentId = "absent")),
            List(51) { TodoItem("x") }, listOf(root.copy(content = " ")))) {
            assertTrue(runCatching { PortablePlan.checked(items) }.isFailure)
        }
        for (bytes in listOf(ByteArray(PortablePlan.MAX_BYTES + 1), byteArrayOf(-1),
            """[{"content":"title","run":true}]""".encodeToByteArray())) {
            assertTrue(runCatching { PortablePlan.read(bytes.inputStream()) }.isFailure)
        }
    }
}
