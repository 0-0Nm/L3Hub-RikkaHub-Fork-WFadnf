package me.rerere.rikkahub.service

import me.rerere.ai.agent.expandNotices
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.subagent.PendingSubAgentFailureNotice
import me.rerere.rikkahub.data.ai.subagent.SubAgentFailureNoticeBatch
import me.rerere.rikkahub.data.ai.subagent.SubAgentWakeBatch
import me.rerere.rikkahub.data.ai.subagent.SubAgentWakeIntent
import me.rerere.rikkahub.data.ai.subagent.SUB_AGENT_NOTICE_FRAMING
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import me.rerere.rikkahub.data.ai.subagent.SubAgentResultStore
import org.junit.Test
import kotlin.uuid.Uuid

/** 模型触达契约：注入正文、自动轮次门卫与禁止重复启动的条件必须可单测。 */
class SubAgentFailureNoticeTurnTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun trimmedNoticeSurvivesSettlementWithoutAnAutomaticLoop() = runTest {
        val parent = Uuid.random()
        val store = SubAgentResultStore(temp.root, Dispatchers.IO)
        val ledger = SubAgentWakeLedger()
        val a = PendingSubAgentFailureNotice(Uuid.random().toString(), "trimmed")
        val b = PendingSubAgentFailureNotice(Uuid.random().toString(), "included")
        store.appendFailureNotice(parent, a)
        store.appendFailureNotice(parent, b)
        val visible = store.peekFailureNotices(parent)
        store.commitFailureNotices(parent, visible)
        val pending = store.peekWakeIntents(parent)
        ledger.reserve(parent, pending.ids)
        fun request(notice: PendingSubAgentFailureNotice): List<UIMessage> {
            val parts = subAgentFailureNoticeParts(SubAgentFailureNoticeBatch(listOf(notice)), "child")
            return listOf(UIMessage(role = MessageRole.USER, parts = parts)).expandNotices()
        }
        val included = subAgentWakeIdsForRequest(pending, request(b))
        ledger.bind(parent, included)
        store.commitWakeIntentIds(parent, included.toSet())
        store.discardWakeIntentIds(parent, ledger.finish(parent))
        val left = store.peekWakeIntents(parent)
        assertEquals(listOf(Uuid.parse(a.id)), left.ids)
        assertTrue(ledger.eligible(parent, left).isEmpty)
        val reopened = SubAgentResultStore(temp.root, Dispatchers.IO)
        assertEquals(left.ids, reopened.markWakeRecovery(parent).ids)
        assertTrue(reopened.markWakeRecovery(parent).isEmpty)
        val later = subAgentWakeIdsForRequest(reopened.peekWakeIntents(parent), request(a))
        reopened.commitWakeIntentIds(parent, later.toSet())
        assertTrue(reopened.peekWakeIntents(parent).isEmpty)
    }

    @Test fun cancellationBeforeRequestDoesNotCloseUnseenIdsOrBlockNewOnes() {
        val parent = Uuid.random()
        val old = Uuid.random()
        val fresh = Uuid.random()
        val ledger = SubAgentWakeLedger()
        val pending = SubAgentWakeBatch(listOf(old, fresh).map { SubAgentWakeIntent(it.toString()) })
        ledger.reserve(parent, listOf(old))
        assertTrue(ledger.finish(parent).isEmpty())
        assertEquals(listOf(fresh), ledger.eligible(parent, pending).ids)
        assertEquals(pending.ids, ledger.eligible(Uuid.random(), pending).ids)
        ledger.release(parent, listOf(old))
        assertEquals(pending.ids, ledger.eligible(parent, pending).ids)
        ledger.bind(parent, listOf(fresh, fresh))
        assertEquals(setOf(fresh), ledger.finish(parent))
        assertTrue(ledger.finish(parent).isEmpty())
    }

    @Test
    fun `active turn receives every persisted failure notice with framing`() {
        val first = PendingSubAgentFailureNotice(Uuid.random().toString(), "generation failed")
        val second = PendingSubAgentFailureNotice(Uuid.random().toString(), "waiting approval")
        val parts = subAgentFailureNoticeParts(
            SubAgentFailureNoticeBatch(listOf(first, second)),
            "Sub-agent",
        )

        assertEquals(2, parts.size)
        assertEquals("Sub-agent", parts[0].title)
        assertTrue(parts.all { it is UIMessagePart.Notice })
        assertEquals(SUB_AGENT_NOTICE_FRAMING + "\n" + first.text, parts[0].text)
        assertEquals(SUB_AGENT_NOTICE_FRAMING + "\n" + second.text, parts[1].text)
        assertEquals(listOf(first.id, second.id), parts.map { it.id.toString() })
    }

    @Test
    fun `request binding uses expanded notice ids and excludes later arrivals`() {
        val included = PendingSubAgentFailureNotice(Uuid.random().toString(), "included")
        val later = PendingSubAgentFailureNotice(Uuid.random().toString(), "later")
        val part = subAgentFailureNoticeParts(
            SubAgentFailureNoticeBatch(listOf(included)), "Sub-agent",
        ).single()
        val requestMessages = listOf(
            UIMessage(role = MessageRole.USER, parts = listOf(part)),
        ).expandNotices()
        val pending = SubAgentWakeBatch(listOf(
            SubAgentWakeIntent(included.id),
            SubAgentWakeIntent(later.id),
        ))

        assertEquals(listOf(Uuid.parse(included.id)), requestMessages.map { it.id })
        assertEquals(listOf(Uuid.parse(included.id)), subAgentWakeIdsForRequest(pending, requestMessages))
    }

    @Test
    fun `idle loaded session may start one notice turn`() {
        assertTrue(
            canStartSubAgentFailureTurn(
                hasGenerationWork = false,
                awaitingToolApproval = false,
                existsInDatabase = true,
                inboxPaused = false,
                inboxQueuedMessages = 0,
                maxContextReached = false,
                autoCompressEnabled = false,
            )
        )
    }

    @Test
    fun `running turn approval and deleted conversation never auto-start`() {
        assertFalse(gate(hasGenerationWork = true))
        assertFalse(gate(awaitingToolApproval = true))
        assertFalse(gate(existsInDatabase = false))
    }

    @Test
    fun `user pause with queued messages blocks wake but residual empty pause does not`() {
        assertFalse(gate(inboxPaused = true, inboxQueuedMessages = 2))
        assertFalse(gate(inboxPaused = false, inboxQueuedMessages = 1))
        assertTrue(gate(inboxPaused = true, inboxQueuedMessages = 0))
    }

    @Test
    fun `context gate allows auto-compress but never bypasses it when disabled`() {
        assertFalse(gate(maxContextReached = true, autoCompressEnabled = false))
        assertTrue(gate(maxContextReached = true, autoCompressEnabled = true))
    }

    private fun gate(
        hasGenerationWork: Boolean = false,
        awaitingToolApproval: Boolean = false,
        existsInDatabase: Boolean = true,
        inboxPaused: Boolean = false,
        inboxQueuedMessages: Int = 0,
        maxContextReached: Boolean = false,
        autoCompressEnabled: Boolean = false,
    ) = canStartSubAgentFailureTurn(
        hasGenerationWork,
        awaitingToolApproval,
        existsInDatabase,
        inboxPaused,
        inboxQueuedMessages,
        maxContextReached,
        autoCompressEnabled,
    )
}
