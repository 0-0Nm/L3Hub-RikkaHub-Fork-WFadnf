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
    private fun uid() = java.util.UUID.randomUUID().toString()
    private val peer = Peer(uid(), 3)
    private val op = uid()
    private val other = uid()
    private val receipt = uid()
    private val owner = Owner(java.util.UUID.randomUUID(), java.util.UUID.randomUUID(), peer)
    private val attempt = Attempt(uid(), uid())
    private val route = AlbpRoute("1-draft2", uid(), uid(), uid(), peer,
        mapOf(attempt to LocalTask(owner, setOf(op, other))))
    private val requestBytes = """{"protocol_version":"ALBP/1","profile":"1-draft2","rpc_id":"rpc-1",
        "source":"STUDIO","source_instance_id":"${route.studio}","target_instance_id":"${peer.instance}",
        "pairing_id":"${route.pairing}","pairing_generation":3,"method":"events.pull",
        "params":{"stream_id":"${route.stream}","after_sequence":0,"limit":10}}""".toByteArray()
    private fun event(n: Int) = """{"protocol_version":"ALBP/1","event_id":"${uid()}","source":"LAB",
        "source_instance_id":"${peer.instance}","target_instance_id":"${route.studio}","pairing_id":"${route.pairing}",
        "pairing_generation":3,"stream_id":"${route.stream}","sequence":$n,"created_at":10,"correlation_id":"${uid()}",
        "task_id":"${attempt.task}","run_id":"${attempt.run}","payload":{},""" +
        if (n == 1) """"operation_id":"$op","event_type":"operation.committed","receipt_id":"$receipt"}"""
        else """"operation_id":"$other","event_type":"operation.failed"}"""
    private fun pageBytes(vararg rows: String) = """{"protocol_version":"ALBP/1","profile":"1-draft2",
        "rpc_id":"rpc-1","ok":true,"result":{"events":[${rows.joinToString(",")}],"high_water":2,"has_more":false}}""".toByteArray()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dbId = java.util.UUID.randomUUID()
    private var inbox = AlbpInbox(context, dbId).apply {
        installLocalGeneration(peer)
        start(owner, attempt)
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
        assertTrue(rows.all { it.owner == owner && it.delivery == Delivery.READY })
        assertEquals(2L, inbox.trustedPrefix(route))
        assertNull(inbox.trustedPrefix(route.copy(pairing = uid())))
        assertEquals(2L, pull(one, two).through)
        assertEquals(PullProgress(1L, 1, "EVENT_CONFLICT"), pull(one, event(2)))
        assertNull(pull(one.replace(receipt.toString(), uid().toString()), two).through)
        assertEquals(rows, inbox.outstanding())
        inbox.stop(owner, attempt)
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

    @Test fun mixedOwnersAndRequestEvidenceSurviveRestart() {
        val secondOwner = owner.copy(agent = java.util.UUID.randomUUID())
        val secondRun = Attempt("Task_B", "Run_B")
        val mixed = route.copy(tasks = route.tasks + (secondRun to LocalTask(secondOwner, emptySet())))
        val request = two.replace(attempt.task, secondRun.task).replace(attempt.run, secondRun.run)
            .replace("operation.failed", "workspace.requested").replace(other, "Op_B")
            .replace("\"payload\"", "\"request_id\":\"Req_B\",\"payload\"")
        fun receive(row: String) = AlbpReceiver(inbox).receive(mixed, requestBytes, pageBytes(one, row))
        assertEquals(PullProgress(1L, 1, "UNBOUND"), receive(request))
        inbox.start(secondOwner, secondRun)
        assertEquals(PullProgress(1L, 1, "SCOPE_DENIED"), pull(one, request))
        assertEquals(2L, receive(request).through)
        reopen()
        val rows = inbox.outstanding()
        assertEquals(listOf(owner, secondOwner), rows.map { it.owner })
        val row = rows.last()
        assertEquals("Req_B", row.event.hint?.request)
        assertEquals("Op_B", row.event.hint?.operation)
        assertNull(row.event.hint?.receipt)
        assertEquals(2L, receive(request).through)
        assertEquals("EVENT_CONFLICT", receive(request.replace("Req_B", "req_b")).stop)
        inbox.stop(secondOwner, secondRun)
        reopen()
        assertEquals(2L, receive(request).through)
        assertEquals(Delivery.EVIDENCE_ONLY, inbox.outstanding().last().delivery)
        assertNull(inbox.claim(secondOwner, row.event.eventId))
    }
}
