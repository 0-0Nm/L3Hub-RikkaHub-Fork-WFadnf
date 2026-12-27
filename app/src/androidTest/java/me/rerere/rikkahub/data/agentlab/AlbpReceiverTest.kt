package me.rerere.rikkahub.data.agentlab

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AlbpReceiverTest {
    private fun uid() = java.util.UUID.randomUUID()
    private val peer = Peer(uid(), 3)
    private val op = uid()
    private val other = uid()
    private val receipt = uid()
    private val route = AlbpRoute("1-draft2", uid(), uid(), uid(), Owner(uid(), uid(), peer), Attempt(uid(), uid()), setOf(op, other))
    private val requestBytes = """{"protocol_version":"ALBP/1","profile":"1-draft2","rpc_id":"rpc-1",
        "source":"STUDIO","source_instance_id":"${route.studio}","target_instance_id":"${peer.instance}",
        "pairing_id":"${route.pairing}","pairing_generation":3,"method":"events.pull",
        "params":{"stream_id":"${route.stream}","after_sequence":0,"limit":10}}""".toByteArray()
    private fun event(n: Int) = """{"protocol_version":"ALBP/1","event_id":"${uid()}","source":"LAB",
        "source_instance_id":"${peer.instance}","target_instance_id":"${route.studio}","pairing_id":"${route.pairing}",
        "pairing_generation":3,"stream_id":"${route.stream}","sequence":$n,"created_at":10,"correlation_id":"${uid()}",
        "task_id":"${route.attempt.task}","run_id":"${route.attempt.run}","payload":{},""" +
        if (n == 1) """"operation_id":"$op","event_type":"operation.committed","receipt_id":"$receipt"}"""
        else """"operation_id":"$other","event_type":"operation.failed"}"""
    private fun pageBytes(vararg rows: String) = """{"protocol_version":"ALBP/1","profile":"1-draft2",
        "rpc_id":"rpc-1","ok":true,"result":{"events":[${rows.joinToString(",")}],"high_water":2,"has_more":false}}""".toByteArray()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dbId = uid()
    private var inbox = AlbpInbox(context, dbId).apply {
        installLocalGeneration(peer)
        start(route.owner, route.attempt)
    }
    private val one = event(1)
    private val two = event(2)
    private fun pull(vararg rows: String) = AlbpReceiver(inbox).receive(route, requestBytes, pageBytes(*rows))
    private fun reopen() {
        inbox.close()
        inbox = AlbpInbox(context, dbId)
    }
    @After fun close() {
        inbox.close()
        android.database.sqlite.SQLiteDatabase.deleteDatabase(File(context.noBackupFilesDir, "albp-$dbId.db"))
    }

    @Test fun bytesToColdInventoryAndReplay() {
        assertEquals(PullProgress(null, 0, "STREAM_GAP"), pull(two, one))
        assertNull(pull(one, two.replace("operation.failed", "future.type")).through)
        assertTrue(inbox.outstanding().isEmpty())
        assertEquals(PullProgress(2L, 2, null), pull(one, two))
        reopen()
        val rows = inbox.outstanding()
        assertEquals(listOf(1L, 2L), rows.map { it.event.sequence })
        assertEquals(receipt, rows.first().event.hint?.receipt)
        assertEquals(other, rows.last().event.hint?.operation)
        assertEquals(Signal.FAILURE_REPORTED, rows.last().event.signal)
        assertTrue(rows.all { it.owner == route.owner && it.delivery == Delivery.READY })
        assertEquals(2L, inbox.trustedPrefix(route))
        assertNull(inbox.trustedPrefix(route.copy(pairing = uid())))
        assertEquals(2L, pull(one, two).through)
        assertEquals(PullProgress(1L, 1, "EVENT_CONFLICT"), pull(one, event(2)))
        assertNull(pull(one.replace(receipt.toString(), uid().toString()), two).through)
        assertEquals(rows, inbox.outstanding())
        inbox.stop(route.owner, route.attempt)
        assertNull(pull(one, two).through)
    }

    @Test fun partialCommitSurvivesAndRetryOnlyFillsMissingRow() {
        inbox.writableDatabase.execSQL("""CREATE TRIGGER fail_two BEFORE INSERT ON marks WHEN NEW.frontier=2
            BEGIN SELECT RAISE(ABORT,'injected'); END""")
        assertEquals(PullProgress(1L, 1, "STORAGE_FAILURE"), pull(one, two))
        reopen()
        assertEquals(receipt, inbox.outstanding().single().event.hint?.receipt)
        assertEquals(1L, inbox.trustedPrefix(route))
        inbox.writableDatabase.execSQL("DROP TRIGGER fail_two")
        assertEquals(2L, pull(one, two).through)
        reopen()
        assertEquals(2, inbox.outstanding().size)
    }
}
