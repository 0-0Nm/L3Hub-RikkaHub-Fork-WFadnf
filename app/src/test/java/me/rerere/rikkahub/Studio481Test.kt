package me.rerere.rikkahub

import java.io.File
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.repository.verifyTaskTodos
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.TodoItem
import me.rerere.rikkahub.data.repository.encodeTodos
import me.rerere.rikkahub.data.repository.taskTodoChanges
import me.rerere.rikkahub.ui.pages.chat.TaskTreeMemory
import me.rerere.rikkahub.ui.pages.chat.buildTaskTree
import me.rerere.rikkahub.ui.pages.chat.taskDetail
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Studio481Test {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun offThenClearCannotReplayOldEnabledOrOldBatch() {
        val gate = DiaryGate()
        assertFalse(gate.accepts(0L))
        gate.finish(0L, true)
        val batch = gate.epoch
        assertTrue(gate.accepts(batch))
        gate.request(false)
        val closing = gate.epoch
        assertFalse(gate.accepts(batch))
        gate.request()
        assertFalse(gate.target)
        assertFalse(gate.finish(batch, true))
        assertFalse(gate.finish(closing, false))
        assertTrue(gate.pending)
        assertTrue(gate.finish(gate.epoch, gate.target))
        assertFalse(gate.accepts(gate.epoch))
        gate.request(true)
        gate.request()
        assertTrue(gate.target)
        assertFalse(gate.accepts(gate.epoch))
        gate.finish(gate.epoch, gate.target)
        assertTrue(gate.accepts(gate.epoch))
        assertFalse(gate.accepts(batch))
    }

    @Test fun aliasIsNotTheInputAndZeroStaysUngrouped() {
        val gate = DiaryGate()
        val alias = gate.alias(42)
        assertTrue(alias != 42 && alias != 0)
        assertEquals(alias, gate.alias(42))
        assertTrue(alias != gate.alias(43))
        assertEquals(0, gate.alias(0))
    }

    @Test fun failedPurgeBlocksRestoreBeforeDecoderRuns() {
        val dir = temporary.newFolder()
        val disk = DiaryFiles(dir)
        assertTrue(disk.base.createNewFile())
        disk.revoke()
        fun restart() {
            val view = DiaryFiles(dir).restore(100L) { error("revoked payload opened") }
            assertTrue(view.ready && view.error && !view.enabled && view.rows.isEmpty())
        }
        restart()
        assertTrue(File(disk.base.path + ".bak").mkdir())
        assertTrue(runCatching { disk.purge() }.isFailure)
        restart()
    }

    @Test fun startupPrunesBeforeExposureAndSuccessfulOffRemovesSidecars() {
        val dir = temporary.newFolder()
        val disk = DiaryFiles(dir)
        assertTrue(disk.base.createNewFile())
        val now = 100000000L
        val row = Observation(now, Signal.UP)
        val view = disk.restore(now) {
            listOf(row.copy(time = now - 86400000L), row, row.copy(time = now + 1))
        }
        assertEquals(listOf(row), view.rows)
        for (suffix in listOf(".bak", ".new")) assertTrue(File(disk.base.path + suffix).createNewFile())
        disk.purge()
        disk.release()
        assertTrue(dir.listFiles()!!.isEmpty())
        assertEquals(DiaryView(ready = true), DiaryFiles(dir).restore(now) { error("absent") })
    }

    private fun node(parent: Conversation? = null) = Conversation(assistantId = Uuid.random(),
        messageNodes = emptyList(), parentConversationId = parent?.id)

    @Test fun evenNewerResidentTimestampDoesNotOwnStoredFields() {
        val stored = node().copy(title = "db", subAgentTask = "saved", todos = listOf(TodoItem("new")))
        val live = stored.copy(title = "old", subAgentTask = "old", todos = emptyList(),
            updateAt = stored.updateAt.plusSeconds(1))
        assertEquals(stored, taskDetail(stored, live))
        assertEquals(stored, taskDetail(stored, live.copy(subAgentState = "old")))
        assertTrue(buildTaskTree(stored, listOf(stored)).conversation.todos.isEmpty())
    }

    @Test fun streamMayExtendButNotReplaceTheSelectedBranch() {
        val first = MessageNode(messages = listOf(UIMessage.user("a"), UIMessage.user("b")))
        val next = MessageNode(messages = listOf(UIMessage.user("next")))
        val saved = node().copy(messageNodes = listOf(first), title = "saved")
        val live = saved.copy(title = "draft", messageNodes = listOf(first, next))
        assertEquals(live.copy(title = "saved"), taskDetail(saved, live))
        assertEquals(saved, taskDetail(saved, live.copy(messageNodes = listOf(first.copy(selectIndex = 1), next))))
        assertEquals(saved, taskDetail(saved, live.copy(messageNodes = listOf(first, next.copy(selectIndex = 3)))))
    }

    @Test fun invalidChecklistIsNotReportedAsEmpty() {
        verifyTaskTodos("", emptyList())
        verifyTaskTodos("[]", emptyList())
        val items = listOf(TodoItem("task"))
        verifyTaskTodos(encodeTodos(items, null), items)
        for (bad in listOf("{", "{}", "[42]", encodeTodos(items, null))) {
            assertTrue(runCatching { verifyTaskTodos(bad, emptyList()) }.isFailure)
        }
    }

    @Test fun sameCountEditsOwnerChangesAndDeletionAreDistinct() = runBlocking {
        val owner = Uuid.random()
        val a = encodeTodos(listOf(TodoItem("a")), owner)
        val b = encodeTodos(listOf(TodoItem("b")), owner)
        val moved = encodeTodos(listOf(TodoItem("b")), Uuid.random())
        val revisions = taskTodoChanges(flowOf<String?>(a, a, b, moved, moved, "", null)).toList()
        assertEquals(listOf(a, b, moved, "", null), revisions)
    }

    @Test fun acceptedDeletionResetsDetailAndDoesNotReselectReappearingChild() {
        val root = node()
        val child = node(root)
        val memory = TaskTreeMemory(root.id)
        val old = memory.begin()
        val full = buildTaskTree(root, listOf(child))
        val empty = buildTaskTree(root, emptyList())
        memory.accept(old, full)
        memory.select(child.id)
        memory.todoOpen = false
        memory.detailPosition = 8 to 11
        memory.openTools["synthetic"] = true
        val current = memory.begin()
        assertFalse(memory.accept(old, empty))
        assertFalse(memory.missing(old))
        assertTrue(memory.accept(current, full))
        assertEquals(child.id, memory.selected)
        assertFalse(memory.todoOpen)
        assertTrue(memory.accept(current, empty))
        assertTrue(memory.openTools.isEmpty() && memory.todoOpen)
        assertEquals(0 to 0, memory.detailPosition)
        assertTrue(memory.accept(current, full))
        assertEquals(root.id, memory.selected)
        assertTrue(memory.missing(current))
        assertNull(memory.cached)
    }
}
