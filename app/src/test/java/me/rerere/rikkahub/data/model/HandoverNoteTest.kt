package me.rerere.rikkahub.data.model

import org.junit.Assert.*
import org.junit.Test

class HandoverNoteTest {
    @Test fun successorIsAnIndependentBlankConversation() {
        val source = Conversation(assistantId = kotlin.uuid.Uuid.random(), messageNodes = emptyList(),
            customSystemPrompt = "private", workspaceCwd = "/private", todos = listOf(TodoItem("test", id = "x")))
        val target = source.relayTarget(true)
        assertNotEquals(source.id, target.id)
        assertEquals(source.todos, target.todos)
        assertTrue(target.todos !== source.todos)
        assertNull(target.todosOwnerNodeId)
        assertNull(target.config)
        assertNull(target.customSystemPrompt)
        assertNull(target.workspaceCwd)
        assertTrue(target.messageNodes.isEmpty())
        assertTrue(source.relayTarget(false).todos.isEmpty())
        assertTrue(relayReady(source, source, false, false))
        assertFalse(relayReady(source, source, true, false))
        assertFalse(relayReady(source, source, false, true))
        assertFalse(relayReady(source.copy(title = "changed"), source, false, false))
    }

    @Test fun unknownRemoteCannotBorrowBuildNumber() {
        val note = projectEvidence(listOf("project", "new", "", "", ""), "origin", "host", "installed", "now")
        assertTrue(note.contains("远端分支与提交：未知"))
        assertTrue(note.contains("本机在装（系统查询）：installed"))
        assertTrue(note.contains("开发目标版本：new"))
        assertTrue(note.contains("未联网核验"))
    }

    @Test fun distinguishEvidenceFromSuggestions() {
        val note = handoverText(listOf("checked", "not tested", "unknown", "next", "no", "maybe", "pending"))
        assertTrue(note.contains("用户决定与否决\nno"))
        assertTrue(note.contains("AI 建议（未确认）\nmaybe"))
        assertTrue(note.contains("不代表新授权"))
    }
    @Test fun neverSuggestCancelledOrCompletedRows() {
        val rows = List(12) { TodoItem("item $it") } + listOf(TodoItem("skip", TodoStatus.CANCELLED),
            TodoItem("done", TodoStatus.COMPLETED), TodoItem("active", TodoStatus.IN_PROGRESS))
        val result = pendingForHandover(rows)
        assertTrue(result.startsWith("- 进行中 active"))
        assertFalse(result.contains("skip"))
        assertFalse(result.contains("done"))
        assertTrue(result.contains("另有 5 项"))
    }
}
