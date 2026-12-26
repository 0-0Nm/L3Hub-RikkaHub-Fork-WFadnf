package me.rerere.rikkahub.data.repository

import me.rerere.rikkahub.data.chat.QuestionDrafts
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.utils.JsonInstant
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingAnswerTest {
    @Test fun draftIdentityTracksSelectedBranch() {
        val a = message(ask)
        val b = message(ask)
        val raw = JsonInstant.encodeToString(listOf(a, b))
        val first = QuestionDrafts.key("chat", "node:${a.id}", "call")
        assertEquals(setOf(first), selectedPendingKeys("chat", "node", raw, 0))
        assertFalse(first in selectedPendingKeys("chat", "node", raw, 1))
        assertFalse(first in selectedPendingKeys("other", "node", raw, 0))
    }

    @Test fun multiSelectAndTextSurviveRoundTrip() {
        val row = me.rerere.rikkahub.data.chat.QuestionDraft("q", "中文😀", 4, 1, listOf("a", "b"))
        assertEquals(listOf(row), QuestionDrafts.decode(QuestionDrafts.encode(listOf(row))))
        val choices = row.copy(text = "", start = 0, end = 0)
        assertEquals(listOf(choices), QuestionDrafts.decode(QuestionDrafts.encode(listOf(choices))))
        assertNull(QuestionDrafts.encode(listOf(choices.copy(selected = emptyList()))))
        assertTrue(QuestionDrafts.decode("bad").isEmpty())
    }

    private val ask = UIMessagePart.Tool("call", "ask_user", "{}", approvalState = ToolApprovalState.Pending)
    private fun message(vararg tools: UIMessagePart.Tool) =
        UIMessage(role = MessageRole.ASSISTANT, parts = tools.toList())

    @Test
    fun selectedBranchOnly() {
        val raw = JsonInstant.encodeToString(listOf(message(ask), message(ask.copy(toolName = "other"))))
        assertTrue(hasSelectedPendingAnswer(raw, 0))
        assertFalse(hasSelectedPendingAnswer(raw, 1))
        assertFalse(hasSelectedPendingAnswer(raw, -1))
        assertFalse(hasSelectedPendingAnswer("[]", 0))
        assertFalse(hasSelectedPendingAnswer("bad", 0))
    }

    @Test
    fun resolvedOrExecutedIsNotPending() {
        val answered = ask.copy(approvalState = ToolApprovalState.Answered("yes"))
        val denied = ask.copy(approvalState = ToolApprovalState.Denied())
        val executed = ask.copy(output = listOf(UIMessagePart.Text("done")))
        val raw = JsonInstant.encodeToString(listOf(message(answered, denied, executed, ask.copy(toolName = "other"))))
        assertFalse(hasSelectedPendingAnswer(raw, 0))
        assertTrue(hasSelectedPendingAnswer(JsonInstant.encodeToString(listOf(message(answered, ask))), 0))
    }
}
