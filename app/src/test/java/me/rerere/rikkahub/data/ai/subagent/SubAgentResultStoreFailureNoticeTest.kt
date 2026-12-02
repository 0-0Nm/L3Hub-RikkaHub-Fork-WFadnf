package me.rerere.rikkahub.data.ai.subagent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.uuid.Uuid

/** E357 第二轮：异常通知独立于普通结果欠账，确认只发生在可靠持久点之后。 */
class SubAgentResultStoreFailureNoticeTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun store() = SubAgentResultStore(temp.root, Dispatchers.IO)

    @Test
    fun `a failure notice is deliverable even while the child owes a result`() = runTest {
        val store = store()
        val parent = Uuid.random()
        val child = Uuid.random()
        store.append(parent, child, "被欠账压着的普通结果")
        store.recordAbort(parent, child)
        store.appendFailureNotice(parent, child, "这一轮没有产出文本")

        assertTrue(store.peekDeliverable(parent).isEmpty)
        assertEquals(listOf("这一轮没有产出文本"), store.peekFailureNotices(parent).notices.map { it.text })
    }

    @Test
    fun `an aborted parent round keeps the same failure notice instead of appending a normal result`() = runTest {
        val store = store()
        val parent = Uuid.random()
        val child = Uuid.random()
        val notice = PendingSubAgentFailureNotice(child.toString(), "生成失败")
        store.appendFailureNotice(parent, notice)
        store.recordAbort(parent, child)
        val claim = SubAgentClaim(child, notice.text, Uuid.parse(notice.id))

        settleSubAgentClaims(store, parent, setOf(claim), CancellationException("parent killed"))

        assertTrue(store.peekDeliverable(parent).isEmpty)
        assertEquals(listOf(notice.id), store.peekFailureNotices(parent).notices.map { it.id })
    }

    @Test
    fun `a clean parent round acknowledges the notice only at settlement`() = runTest {
        val store = store()
        val parent = Uuid.random()
        val child = Uuid.random()
        val notice = PendingSubAgentFailureNotice(child.toString(), "生成失败")
        store.appendFailureNotice(parent, notice)
        val claim = SubAgentClaim(child, notice.text, Uuid.parse(notice.id))

        assertFalse(store.peekFailureNotices(parent).isEmpty)
        settleSubAgentClaims(store, parent, setOf(claim), null)

        assertTrue(store.peekFailureNotices(parent).isEmpty)
        assertTrue(store.peekDeliverable(parent).isEmpty)
    }

    @Test
    fun `commit only clears delivered ids and keeps later arrivals`() = runTest {
        val store = store()
        val parent = Uuid.random()
        val child = Uuid.random()
        store.appendFailureNotice(parent, child, "先到达的失败")
        val batch = store.peekFailureNotices(parent)
        store.appendFailureNotice(parent, child, "投递期间到达的失败")

        store.commitFailureNotices(parent, batch)

        assertEquals(listOf("投递期间到达的失败"), store.peekFailureNotices(parent).notices.map { it.text })
    }

    @Test
    fun `stable ids survive restart and make append and commit idempotent`() = runTest {
        val parent = Uuid.random()
        val notice = PendingSubAgentFailureNotice(Uuid.random().toString(), "进程被杀前没人接走")
        store().appendFailureNotice(parent, notice)

        val reopened = store()
        reopened.appendFailureNotice(parent, notice)
        val batch = reopened.peekFailureNotices(parent)
        assertEquals(listOf(notice.id), batch.notices.map { it.id })
        reopened.commitFailureNotices(parent, batch)
        reopened.commitFailureNotices(parent, batch)
        assertTrue(reopened.peekFailureNotices(parent).isEmpty)
    }

    @Test
    fun `normal result delivery does not consume failure notices`() = runTest {
        val store = store()
        val parent = Uuid.random()
        store.appendFailureNotice(parent, Uuid.random(), "失败的回执")
        store.append(parent, Uuid.random(), "正常的结果")

        val normal = store.peekDeliverable(parent)
        assertEquals(listOf("正常的结果"), normal.texts)
        store.commit(parent, normal)
        assertEquals(listOf("失败的回执"), store.peekFailureNotices(parent).notices.map { it.text })
    }

    @Test
    fun `an old file without failure notices is still readable`() = runTest {
        val store = store()
        val parent = Uuid.random()
        File(temp.root, "$parent.json").writeText("""{"results":["老结果"]}""")

        assertEquals(listOf("老结果"), store.peekDeliverable(parent).texts)
        store.appendFailureNotice(parent, Uuid.random(), "新回执")
        assertEquals(listOf("新回执"), store.peekFailureNotices(parent).notices.map { it.text })
    }
}
