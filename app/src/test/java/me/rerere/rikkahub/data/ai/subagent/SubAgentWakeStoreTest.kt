package me.rerere.rikkahub.data.ai.subagent

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import me.rerere.rikkahub.utils.JsonInstant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.uuid.Uuid

/** 稳定 ID 唤醒状态机：可见确认、provider 确认、普通关闭和进程恢复互不冒充。 */
class SubAgentWakeStoreTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun store() = SubAgentResultStore(temp.root, Dispatchers.IO)

    @Test
    fun `visible acknowledgement leaves the wake pending`() = runTest {
        val store = store()
        val parent = Uuid.random()
        store.appendFailureNotice(parent, Uuid.random(), "failed")
        val visible = store.peekFailureNotices(parent)

        store.commitFailureNotices(parent, visible)

        assertTrue(store.peekFailureNotices(parent).isEmpty)
        assertEquals(visible.notices.map { it.id }, store.peekWakeIntents(parent).intents.map { it.id })
        assertEquals(SubAgentWakeState.PENDING, states(parent).single().state)
    }

    @Test
    fun `provider acknowledgement settles only the request batch`() = runTest {
        val store = store()
        val parent = Uuid.random()
        val first = PendingSubAgentFailureNotice(Uuid.random().toString(), "first")
        val second = PendingSubAgentFailureNotice(Uuid.random().toString(), "second")
        store.appendFailureNotice(parent, first)
        store.appendFailureNotice(parent, second)

        store.commitWakeIntentIds(parent, setOf(Uuid.parse(first.id)))

        assertEquals(listOf(second.id), store.peekWakeIntents(parent).intents.map { it.id })
        assertEquals(
            listOf(SubAgentWakeState.ACKNOWLEDGED, SubAgentWakeState.PENDING),
            states(parent).map { it.state },
        )
    }

    @Test
    fun `historical stable id cannot wake again after acknowledgement`() = runTest {
        val parent = Uuid.random()
        val notice = PendingSubAgentFailureNotice(Uuid.random().toString(), "one attempt")
        store().appendFailureNotice(parent, notice)
        store().commitWakeIntentIds(parent, setOf(Uuid.parse(notice.id)))

        val reopened = store()
        reopened.appendFailureNotice(parent, notice)

        assertTrue(reopened.peekWakeIntents(parent).isEmpty)
        assertEquals(1, states(parent).size)
        assertEquals(SubAgentWakeState.ACKNOWLEDGED, states(parent).single().state)
    }

    @Test
    fun `ordinary cancellation or failure closes without marking the lost task failed`() = runTest {
        val store = store()
        val parent = Uuid.random()
        val attempted = PendingSubAgentFailureNotice(Uuid.random().toString(), "attempted")
        val arrivedLater = PendingSubAgentFailureNotice(Uuid.random().toString(), "later")
        store.appendFailureNotice(parent, attempted)
        store.appendFailureNotice(parent, arrivedLater)

        store.discardWakeIntentIds(parent, setOf(Uuid.parse(attempted.id)))

        assertEquals(listOf(arrivedLater.id), store.peekWakeIntents(parent).intents.map { it.id })
        assertEquals(SubAgentWakeState.CLOSED, states(parent).first().state)
        assertTrue(SubAgentWakeState.entries.none { it.name.contains("FAILED") })
    }

    @Test
    fun `process recovery is persisted and capped at one`() = runTest {
        val parent = Uuid.random()
        store().appendFailureNotice(parent, Uuid.random(), "interrupted")

        val firstBoot = store().markWakeRecovery(parent).intents.single()
        assertEquals(1, firstBoot.recoveryAttempts)
        assertTrue(store().markWakeRecovery(parent).isEmpty)
        store().commitWakeIntentIds(parent, setOf(Uuid.parse(firstBoot.id)))
        assertTrue(store().markWakeRecovery(parent).isEmpty)
    }

    @Test
    fun `legacy visible history does not fabricate a wake`() = runTest {
        val store = store()
        val parent = Uuid.random()
        File(temp.root, "$parent.json").writeText("""{"results":["old"]}""")

        assertTrue(store.peekWakeIntents(parent).isEmpty)
        assertTrue(store.markWakeRecovery(parent).isEmpty)
    }

    @Test
    fun `pending wake blocks its own child only even after restart`() = runTest {
        val parent = Uuid.random()
        val a = Uuid.random()
        val b = Uuid.random()
        val queue = store()
        queue.appendFailureNotice(parent, a, "failed")
        val visible = queue.peekFailureNotices(parent)
        queue.commitFailureNotices(parent, visible)
        for (reader in listOf(queue, store())) {
            assertTrue(reader.hasUnsettledContinuationReceipt(parent, a))
            assertTrue(!reader.hasUnsettledContinuationReceipt(parent, b))
            assertTrue(!reader.hasUnsettledContinuationReceipt(Uuid.random(), a))
        }
        store().markWakeRecovery(parent)
        assertTrue(!store().hasUnsettledContinuationReceipt(parent, b))
        store().commitWakeIntentIds(parent, setOf(Uuid.parse(visible.notices.single().id)))
        assertTrue(!store().hasUnsettledContinuationReceipt(parent, a))
    }

    @Test
    fun `unknown legacy owner blocks continuation until settled`() = runTest {
        val parent = Uuid.random()
        val id = Uuid.random()
        val child = Uuid.random()
        File(temp.root, "$parent.json").writeText("""{"wakeIntents":[{"id":"$id"}]}""")
        assertTrue(store().hasUnsettledContinuationReceipt(parent, child))
        store().discardWakeIntentIds(parent, setOf(id))
        assertTrue(!store().hasUnsettledContinuationReceipt(parent, child))
    }

    private fun states(parent: Uuid): List<SubAgentWakeIntent> {
        // 读真实持久文件，而不是由 peek 的 PENDING 过滤反推墓碑状态。
        val file = File(temp.root, "$parent.json")
        return JsonInstant.decodeFromString(PendingSubAgentResults.serializer(), file.readText()).wakeIntents
    }
}
