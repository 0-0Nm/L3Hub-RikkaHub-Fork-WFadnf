package me.rerere.rikkahub.data.model

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PlanShelfTest {
    @get:Rule val folder = TemporaryFolder()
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
