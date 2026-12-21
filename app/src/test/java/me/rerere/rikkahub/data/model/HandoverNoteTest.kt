package me.rerere.rikkahub.data.model

import org.junit.Assert.*
import org.junit.Test

class HandoverNoteTest {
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
