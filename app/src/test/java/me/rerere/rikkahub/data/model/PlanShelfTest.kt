package me.rerere.rikkahub.data.model

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PlanShelfTest {
    @get:Rule val folder = TemporaryFolder()
    @Test fun historyIsScopedAndNeverPrunesManualCopies() {
        val shelf = PlanShelf(folder.root)
        val source = java.util.UUID.randomUUID().toString()
        val other = java.util.UUID.randomUUID().toString()
        val rows = listOf(TodoItem("initial", id = "a"))
        val manual = shelf.save(source, rows)
        val foreign = shelf.checkpoint(other, rows)
        repeat(12) { shelf.checkpoint(source, listOf(TodoItem("edit $it", id = "a"))) }
        assertEquals(10, shelf.list().count { shelf.isAuto(it) && shelf.belongsTo(it, source) })
        assertEquals(rows, shelf.read(manual))
        assertEquals(rows, shelf.read(foreign))
        assertFalse(shelf.belongsTo(foreign, source))
        assertTrue(planDifference(rows, listOf(TodoItem("changed", id = "a"))).contains("修改或移动 1"))
    }
    @Test fun independentCopiesSurviveReopen() {
        val source = java.util.UUID.randomUUID().toString()
        val shelf = PlanShelf(folder.root)
        val tasks = List(501) { TodoItem("task $it", id = "i$it") }
        val a = shelf.save(source, tasks)
        val b = shelf.save(source, tasks.dropLast(1))
        val reopened = PlanShelf(folder.root)
        assertEquals(2, reopened.list().size)
        assertEquals(tasks, reopened.read(a))
        assertTrue(runCatching { reopened.remove("../$a") }.isFailure)
        reopened.remove(b)
        assertEquals(listOf(a), reopened.list())
    }
}
