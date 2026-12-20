package me.rerere.rikkahub.data.model

import org.junit.Assert.*
import org.junit.Test

class TodoHierarchyTest {
    @Test fun parentSummaryDoesNotKeepFinishedPlanActive() {
        val root = TodoItem("root", TodoStatus.IN_PROGRESS, "p")
        val done = TodoItem("finished", TodoStatus.COMPLETED, "c", "p")
        val skip = TodoItem("skip", TodoStatus.CANCELLED, "s", "p")
        val all = listOf(root, done, skip)
        assertEquals(listOf(done, skip), all.todoLeaves())
        assertFalse(all.hasActiveTodo())
        assertTrue((all + TodoItem("legacy")).hasActiveTodo())
        assertEquals(1, listOf(root, done.copy(status = TodoStatus.IN_PROGRESS)).todoLeaves().count { it.status == TodoStatus.IN_PROGRESS })
    }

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

    @Test fun ambiguousOriginalCannotCollapseTwoChildrenToOne() {
        val parent = TodoItem("parent", id = "p")
        val child = TodoItem("child", id = "c", parentId = "p")
        val old = listOf(parent, child, child.copy(content = "different"))
        assertFalse(old.preservesExistingTodoChildren(listOf(parent, child)))
    }

    @Test fun guardedWritesPreserveCancelledItemsButManualUndoStillWorks() {
        val root = TodoItem("root", id = "p")
        val child = TodoItem("child", TodoStatus.CANCELLED, "c", "p")
        val current = listOf(root, child)
        assertTrue(current.preservesExistingTodoChildren(current))
        assertFalse(current.preservesExistingTodoChildren(listOf(root, child.copy(status = TodoStatus.PENDING))))
        assertFalse(current.preservesExistingTodoChildren(listOf(root, child.copy(content = "changed"))))
        assertEquals(TodoStatus.PENDING, current.toggleTodoCompletedAt(1)[1].status)
        assertTrue(listOf(TodoItem("legacy")).preservesExistingTodoChildren(listOf(root)))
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
