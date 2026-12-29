package me.rerere.rikkahub.service

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.subagent.*
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.toMessageNode
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.uuid.Uuid

class SuccessReceipt455Test {
    @get:Rule val temp = TemporaryFolder()
    private val parent = Uuid.random()
    private val child = Uuid.random()
    private fun store() = SubAgentResultStore(temp.root, Dispatchers.IO)

    @Test fun evictedAndColdReplayNeverSpendOrDuplicate() = runTest {
        val db = FakeConversationStore(Conversation.ofId(parent))
        val manager = ConversationSessionManager(backgroundScope, db, { Conversation.ofId(it) }, { _, _, _ -> })
        val id = Uuid.random()
        store().append(parent, child, "done", id)
        val disk = java.io.File(temp.root, "$parent.json")
        val crash = disk.readBytes()
        repeat(2) {
            assertNull(manager.get(parent))
            manager.withSession(parent) { session ->
                session.initialize(load = { db.persisted })
                assertFalse(successTurnAllowed(session.state.value, false, false))
                assertFalse(successTurnAllowed(session.state.value, true, true))
                persistSuccessReceipts(session, store(), store().peekDeliverable(parent))
                assertEquals(id, db.persisted!!.currentMessages.single().id)
                manager.get(parent)?.let { assertSame(session, it) }
            }
            manager.removeIfIdle(manager.get(parent)!!)
            if (it == 0) disk.writeBytes(crash)
        }
        store().append(parent, child, "done", id)
        assertTrue(store().peekDeliverable(parent).isEmpty)
        assertTrue(store().markWakeRecovery(parent).isEmpty)
        assertTrue(store().beginSuccessTurn(parent, setOf(id.toString())))
        assertFalse(store().beginSuccessTurn(parent, setOf(id.toString())))
        assertEquals(listOf(id), store().peekWakeIntents(parent).ids)
    }

    @Test fun approvalStopAndDeletedNeverAppend() = runTest {
        val tool = UIMessagePart.Tool("question", "ask_user", "{}", approvalState = ToolApprovalState.Pending)
        val tail = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(tool)).toMessageNode()
        val initial = Conversation.ofId(parent, messages = listOf(tail))
        val db = FakeConversationStore(initial)
        val session = ConversationSession(parent, initial, backgroundScope, db, {})
        session.initialize(load = { db.persisted })
        store().append(parent, child, "pending")
        suspend fun attempt() = persistSuccessReceipts(session, store(), store().peekDeliverable(parent))
        attempt()
        assertEquals(tail, db.persisted!!.messageNodes.last())
        session.update { it.copy(messageNodes = emptyList()) }
        session.inbox.pause()
        attempt()
        assertTrue(db.writes.isEmpty())
        session.inbox.resume()
        session.replace(Conversation.ofId(parent), false) { db.persisted = null }
        attempt()
        assertNull(db.persisted)
        assertEquals(listOf("pending"), store().peekDeliverable(parent).texts)
    }

    @Test fun awaitDoesNotConsumeNextArrivalThroughStaleCommit() = runTest {
        val queue = store()
        queue.append(parent, child, "first")
        val stale = queue.peekDeliverable(parent)
        assertEquals("first", queue.take(parent, child))
        queue.append(parent, child, "second")
        queue.commit(parent, stale)
        assertEquals(listOf("second"), store().peekDeliverable(parent).texts)
    }

    @Test fun failedFlushAndBlockedQueueRetryOnlyAfterRelease() = runTest {
        val db = FakeConversationStore(Conversation.ofId(parent))
        val session = ConversationSession(parent, Conversation.ofId(parent), backgroundScope, db, {})
        session.initialize(load = { db.persisted })
        val id = Uuid.random()
        store().append(parent, child, "done", id)
        suspend fun deliver() = persistSuccessReceipts(session, store(), store().peekDeliverable(parent))
        session.inbox.enqueue(listOf(UIMessagePart.Text("user")), answer = true)
        deliver()
        assertTrue(db.writes.isEmpty())
        session.inbox.remove(session.inbox.state.value.messages.single().id)
        db.beforeWrite = { throw java.io.IOException("before commit") }
        assertTrue(runCatching { deliver() }.exceptionOrNull() is java.io.IOException)
        assertFalse(store().peekDeliverable(parent).isEmpty)
        assertTrue(store().peekWakeIntents(parent).isEmpty)
        db.beforeWrite = {}
        deliver()
        assertEquals(id, db.persisted!!.currentMessages.single().id)
        assertTrue(successTurnAllowed(db.persisted!!, true, false))
        assertTrue(store().peekDeliverable(parent).isEmpty)
    }

    @Test fun injectedPartReplayIsNotAnIdleTurn() = runTest {
        val id = Uuid.random()
        val part = UIMessagePart.Notice(title = "child", text = "done", id = id)
        val node = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(part)).toMessageNode()
        val initial = Conversation.ofId(parent, messages = listOf(node))
        val db = FakeConversationStore(initial)
        val session = ConversationSession(parent, initial, backgroundScope, db, {})
        session.initialize(load = { db.persisted })
        store().append(parent, child, "done", id)
        persistSuccessReceipts(session, store(), store().peekDeliverable(parent))
        assertTrue(store().peekWakeIntents(parent).isEmpty)
        assertTrue(store().peekDeliverable(parent).isEmpty)
        assertEquals(initial, db.persisted)
        assertEquals(ReceiptEvidence.WRITTEN, store().evidence(parent, child, id))
        store().append(parent, child, "done", id)
        assertTrue(store().peekDeliverable(parent).isEmpty)
    }

    @Test fun awaitedFailureClosesOnlyItsOwnWake() = runTest {
        val notice = PendingSubAgentFailureNotice(child.toString(), "failure")
        store().appendFailureNotice(parent, notice)
        val other = Uuid.random()
        store().appendFailureNotice(parent, other, "other")
        store().finishAwait(parent, SubAgentClaim(child, notice.text, Uuid.parse(notice.id)))
        assertFalse(store().hasUnsettledContinuationReceipt(parent, child))
        assertTrue(store().hasUnsettledContinuationReceipt(parent, other))
        assertEquals(ReceiptEvidence.UNKNOWN, store().evidence(parent, child, Uuid.parse(notice.id)))
    }

    @Test fun evidenceRequiresExactReplyAndBoundOutput() = runTest {
        val id = resultReceipt(child, Uuid.random())
        val db = FakeConversationStore(Conversation.ofId(parent))
        val session = ConversationSession(parent, Conversation.ofId(parent), backgroundScope, db, {})
        session.initialize(load = { db.persisted })
        suspend fun status() = store().evidence(parent, child, id)
        assertEquals(ReceiptEvidence.UNKNOWN, status())
        store().append(parent, child, "private payload", id)
        assertEquals(ReceiptEvidence.QUEUED, status())
        persistSuccessReceipts(session, store(), store().peekDeliverable(parent))
        assertTrue(store().beginSuccessTurn(parent, setOf(id.toString())))
        assertEquals(ReceiptEvidence.WRITTEN, status())
        val pending = store().peekWakeIntents(parent)
        assertTrue(subAgentWakeIdsForRequest(pending, emptyList()).isEmpty())
        val included = subAgentWakeIdsForRequest(pending, db.persisted!!.currentMessages)
        assertEquals(ReceiptEvidence.WRITTEN, status())
        store().commitWakeIntentIds(parent, included.toSet())
        assertEquals(ReceiptEvidence.OUTPUT, status())
        assertEquals(ReceiptEvidence.UNKNOWN, store().evidence(parent, Uuid.random(), id))
        assertEquals(ReceiptEvidence.UNKNOWN, store().evidence(parent, child, resultReceipt(child, Uuid.random())))
        assertFalse(receiptLabel(status()).contains("private payload"))
    }

    @Test fun awaitRollbackKeepsIdAndWrittenHandoffNeverWakes() = runTest {
        val id = Uuid.random()
        store().append(parent, child, "result", id)
        val taken = store().takeReceipt(parent, child, emptySet())!!
        val claim = SubAgentClaim(child, taken.text, resultId = Uuid.parse(taken.id))
        settleSubAgentClaims(store(), parent, setOf(claim), Exception())
        assertEquals(listOf(id.toString()), store().peekDeliverable(parent).ids)
        val tool = UIMessagePart.Tool("a", "await_sub_agent", "{}", listOf(UIMessagePart.Text(earlierResult(taken.text))))
        val saved = Conversation.ofId(parent, messages = listOf(
            UIMessage(role = MessageRole.ASSISTANT, parts = listOf(tool)).toMessageNode()))
        assertTrue(saved.containsHandoff(claim))
        assertFalse(saved.containsHandoff(claim.copy(previousTools = saved.executedHandoffs())))
        store().finishAwait(parent, claim)
        store().append(parent, child, "result", id)
        assertEquals(ReceiptEvidence.WRITTEN, store().evidence(parent, child, id))
        assertTrue(store().peekDeliverable(parent).isEmpty)
        assertTrue(store().peekWakeIntents(parent).isEmpty)
        assertFalse(store().hasUnsettledContinuationReceipt(parent, child))
    }

    @Test fun answeredTurnWithTrailingReceiptKeepsOneNode() = runTest {
        val id = Uuid.random()
        val tool = UIMessagePart.Tool("q", "ask_user", "{}", approvalState = ToolApprovalState.Pending)
        val chat = Conversation.ofId(parent, messages = listOf(
            UIMessage(role = MessageRole.ASSISTANT, parts = listOf(tool)).toMessageNode(),
            UIMessage(id = id, role = MessageRole.USER, isSubAgentNotice = true,
                parts = listOf(UIMessagePart.Text("receipt"))).toMessageNode()))
        assertTrue(chat.receiptBlocked())
        val answered = chat.askTurns().single().change(chat, "answer", "")!!
        assertFalse(answered.receiptBlocked())
        val db = FakeConversationStore(answered)
        val session = ConversationSession(parent, answered, backgroundScope, db, {})
        session.initialize(load = { db.persisted })
        store().append(parent, child, "receipt", id)
        repeat(2) { persistSuccessReceipts(session, store(), store().peekDeliverable(parent)) }
        assertEquals(1, db.persisted!!.currentMessages.count { it.id == id })
        store().discardWakeIntentIds(parent, setOf(id))
        assertEquals(ReceiptEvidence.WRITTEN, store().evidence(parent, child, id))
        assertFalse(store().hasUnsettledContinuationReceipt(parent, child))
    }
}
