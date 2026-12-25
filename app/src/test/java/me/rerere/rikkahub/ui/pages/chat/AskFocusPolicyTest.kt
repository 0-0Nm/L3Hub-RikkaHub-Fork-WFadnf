package me.rerere.rikkahub.ui.pages.chat

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AskFocusPolicyTest {
    private val ask = UIMessagePart.Tool("a", "ask_user", "{}", approvalState = ToolApprovalState.Pending)
    private fun active(vararg tools: UIMessagePart.Tool) = activeAskCall(
        UIMessage(role = MessageRole.ASSISTANT, parts = tools.toList())
    )

    @Test fun onlyPendingQuestionsCollapseChat() {
        assertNull(activeAskCall(null))
        assertNull(active(ask.copy(toolName = "other")))
        assertNull(active(ask.copy(approvalState = ToolApprovalState.Denied())))
        assertNull(active(ask.copy(output = listOf(UIMessagePart.Text("ok")))))
        assertEquals("a", active(ask))
    }

    @Test fun nextQuestionBecomesActiveAfterAnswer() {
        val answered = ask.copy(approvalState = ToolApprovalState.Answered("yes"))
        assertNull(active(answered))
        assertEquals("b", active(answered, ask.copy(toolCallId = "b")))
    }
}
