package me.rerere.rikkahub.service

import kotlinx.coroutines.test.runTest
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.isAwaitingToolApproval
import me.rerere.rikkahub.data.model.toMessageNode
import org.junit.Assert.*
import org.junit.Test
import kotlin.uuid.Uuid

class AskTurnTest {
    private val ask = UIMessagePart.Tool("a", "ask_user", "{}", approvalState = ToolApprovalState.Pending)
    private val question = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(ask))
    private val text = listOf(UIMessagePart.Text("next"))
    private val human = UIMessage(role = MessageRole.USER, parts = text)
    private val chat = Conversation.ofId(Uuid.random(), messages = listOf(question.toMessageNode()))

    @Test fun cachedPrefixRetainsOldPendingAndChecksTail() {
        val history = List(300) { UIMessage.user("old").toMessageNode() } + chat.messageNodes
        val prefix = history.indexAsks()
        for (tail in listOf(human.copy(isSubAgentNotice = true), human, question)) {
            val c = chat.copy(messageNodes = history + tail.toMessageNode())
            val cards = c.askTurns(c.messageNodes.indexAsks(prefix, history.size))
            assertEquals(c.askTurns(), cards)
            assertEquals(tail.isSubAgentNotice, cards.first().canInterrupt)
            assertEquals(if (tail == question) 2 else 1, cards.size)
        }
    }

    @Test fun overnightWriteFailureRetryAndRestart() = runTest {
        val db = FakeConversationStore(chat)
        suspend fun cold() = ConversationSession(chat.id, Conversation.ofId(chat.id), backgroundScope, db, {}).also {
            it.initialize(load = { db.persisted })
        }
        val session = cold()
        val turn = session.state.value.askTurns().single()
        assertTrue(session.state.value.receiptBlocked())
        db.beforeWrite = { error("disk") }
        assertTrue(runCatching { session.commitAsk(turn, "answer", "") }.isFailure)
        assertTrue(session.state.value.isAwaitingToolApproval)
        db.beforeWrite = {}
        assertNotNull(session.commitAsk(turn, "answer", ""))
        assertNull(cold().commitAsk(turn, "answer", ""))
        assertEquals(1, db.writes.size)
        assertEquals(ToolApprovalState.Answered("answer"), db.persisted!!.currentMessages.single().getTools().single().approvalState)
    }

    @Test fun receiptIsNotANewHumanTurn() {
        val receipt = human.copy(isSubAgentNotice = true).toMessageNode()
        val c = chat.copy(messageNodes = chat.messageNodes + receipt)
        val next = c.askTurns().single().change(c, "answer", "")!!
        assertEquals(receipt, next.messageNodes.last())
        assertTrue(next.currentMessages.first().getTools().single().isExecuted)
    }

    @Test fun mixedApprovalAndStalePending() {
        val other = ask.copy(toolCallId = "b", toolName = "write")
        val mixed = chat.copy(messageNodes = listOf(question.copy(parts = listOf(ask, other)).toMessageNode()))
        val turn = mixed.askTurns().single()
        assertNull(turn.change(mixed, null, "stop", text))
        assertTrue(turn.change(mixed, "answer", "")!!.isAwaitingToolApproval)
        val old = chat.copy(messageNodes = chat.messageNodes + human.toMessageNode())
        val stale = old.askTurns().single()
        assertNull(stale.change(old, "answer", ""))
        assertFalse(stale.change(old, null, "stop")!!.isAwaitingToolApproval)
        assertNull(chat.askTurns().single().change(mixed, "answer", ""))
    }

    @Test fun reusedIdCannotCrossBranchOrMutateSibling() {
        val sibling = question.copy(id = Uuid.random())
        val node = chat.messageNodes.single().copy(messages = listOf(question, sibling))
        val c = chat.copy(messageNodes = listOf(node))
        val turn = c.askTurns().single()
        val switched = c.copy(messageNodes = listOf(node.copy(selectIndex = 1)))
        assertNull(turn.change(switched, "answer", ""))
        assertNull(turn.change(switched, null, "stop", text))
        assertEquals(sibling, turn.change(c, "answer", "")!!.messageNodes.single().messages[1])
        val duplicate = question.copy(parts = listOf(ask, ask.copy(input = "other")))
        val conflict = c.copy(messageNodes = listOf(duplicate.toMessageNode()))
        assertTrue(conflict.askTurns().none { it.current })
        assertEquals(1, conflict.askTurns().first().change(conflict, null, "stop")!!.askTurns().size)
    }

    @Test fun onlyExplicitInterruptAddsOneUserTurn() {
        val turn = chat.askTurns().single()
        val next = turn.change(chat, null, "stop", text)!!
        assertEquals(text, next.currentMessages.last().parts)
        assertFalse(next.isAwaitingToolApproval)
        assertNull(turn.change(next, null, "stop", text))
        val inbox = ConversationInbox()
        inbox.holdForReview(QueuedMessage(parts = text, sentWithoutQueue = true))
        assertNull(inbox.takeNext())
        assertEquals(text, inbox.state.value.messages.single().parts)
    }
}
