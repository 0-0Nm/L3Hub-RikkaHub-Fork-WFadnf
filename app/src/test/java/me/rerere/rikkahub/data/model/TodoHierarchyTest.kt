package me.rerere.rikkahub.data.model

import org.junit.Assert.*
import org.junit.Test

class TodoHierarchyTest {
    @Test fun legacyItemsAreRootsAndChildrenCannotNestAgain() {
        val roots = listOf(TodoItem("legacy"), TodoItem("parent", id = "p"))
        assertTrue(roots.hasValidTodoTopology())
        val tree = roots.addTodoChild("p", " child ")
        val child = tree.last()
        assertEquals("child", child.content)
        assertEquals("p", child.parentId)
        assertTrue(tree.hasValidTodoTopology())
        assertEquals(tree, tree.addTodoChild(requireNotNull(child.id), "grandchild"))
    }

    @Test fun cancelledChildrenDoNotCountOrImplyDone() {
        val cancelled = TodoItem("skip", TodoStatus.CANCELLED, "c", "p")
        assertEquals(TodoChildProgress(0, 0), listOf(cancelled).childProgress("p"))
        assertFalse(listOf(cancelled).childProgress("p").isComplete)
        assertTrue(listOf(cancelled, TodoItem("done", TodoStatus.COMPLETED, "d", "p")).childProgress("p").isComplete)
    }

    @Test fun legacyWriteCannotDropOrDetachChild() {
        val parent = TodoItem("parent", id = "p")
        val child = TodoItem("child", id = "c", parentId = "p")
        val tree = listOf(parent, child)
        assertFalse(tree.preservesExistingTodoChildren(listOf(parent)))
        assertFalse(tree.preservesExistingTodoChildren(listOf(parent, child.copy(parentId = null))))
        assertFalse(tree.preservesExistingTodoChildren(listOf(child)))
        assertTrue(tree.preservesExistingTodoChildren(listOf(parent, child.copy(status = TodoStatus.COMPLETED))))
    }
}
