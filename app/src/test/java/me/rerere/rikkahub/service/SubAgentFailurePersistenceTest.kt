package me.rerere.rikkahub.service

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.subagent.PendingSubAgentFailureNotice
import me.rerere.rikkahub.data.ai.subagent.SubAgentResultStore
import me.rerere.rikkahub.data.model.Conversation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import kotlin.uuid.Uuid

/** 使用真实 ConversationSession.flush + FakeConversationStore 验证持久确认边界。 */
class SubAgentFailurePersistenceTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `flush failure does not acknowledge and retry does not duplicate the stable notice`() = runTest {
        val parent = Uuid.random()
        val resultStore = SubAgentResultStore(temp.root, Dispatchers.IO)
        resultStore.appendFailureNotice(parent, Uuid.random(), "generation failed")
        val pending = resultStore.peekFailureNotices(parent)
        val initial = Conversation.ofId(parent)
        val conversationStore = FakeConversationStore(initial)
        val session = ConversationSession(parent, initial, this, conversationStore, {})
        session.initialize(load = { conversationStore.persisted })
        conversationStore.beforeWrite = { throw IOException("simulated kill before durable write") }

        val failure = runCatching {
            persistSubAgentFailureNotices(session, resultStore, pending, "Sub-agent", "notice")
        }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertFalse(resultStore.peekFailureNotices(parent).isEmpty)
        assertTrue(conversationStore.persisted!!.messageNodes.isEmpty())

        conversationStore.beforeWrite = {}
        persistSubAgentFailureNotices(session, resultStore, pending, "Sub-agent", "notice")

        val messages = conversationStore.persisted!!.currentMessages
        assertEquals(1, messages.size)
        assertEquals(Uuid.parse(pending.notices.single().id), messages.single().id)
        assertTrue(messages.single().parts.single() is UIMessagePart.Notice)
        assertTrue(resultStore.peekFailureNotices(parent).isEmpty)
        // 可见落库不等于模型触达；稳定 ID 的 PENDING 意图必须留给 StepRequest。
        assertEquals(
            listOf(Uuid.parse(pending.notices.single().id)),
            resultStore.peekWakeIntents(parent).ids,
        )
    }

    @Test
    fun `replay after node persistence but before queue commit is deduplicated`() = runTest {
        val parent = Uuid.random()
        val resultStore = SubAgentResultStore(temp.root, Dispatchers.IO)
        val notice = PendingSubAgentFailureNotice(Uuid.random().toString(), "stopped")
        resultStore.appendFailureNotice(parent, notice)
        val pending = resultStore.peekFailureNotices(parent)
        val initial = Conversation.ofId(parent)
        val conversationStore = FakeConversationStore(initial)
        val session = ConversationSession(parent, initial, this, conversationStore, {})
        session.initialize(load = { conversationStore.persisted })

        session.update { it.withMissingSubAgentFailureNotices(pending, "Sub-agent", "notice") }
        session.flush()
        // 模拟此处进程死亡：尚未 commitFailureNotices。
        val replayed = session.state.value.withMissingSubAgentFailureNotices(pending, "Sub-agent", "notice")

        assertEquals(1, replayed.currentMessages.size)
        assertEquals(Uuid.parse(notice.id), replayed.currentMessages.single().id)
        assertFalse(resultStore.peekFailureNotices(parent).isEmpty)
    }
}
