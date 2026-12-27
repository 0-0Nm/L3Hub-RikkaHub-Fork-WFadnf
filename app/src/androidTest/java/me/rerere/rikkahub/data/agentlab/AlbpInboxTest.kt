package me.rerere.rikkahub.data.agentlab

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AlbpInboxTest {
    private fun id() = UUID.randomUUID()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val databaseId = id()
    private val owner = Owner(id(), id(), Peer(id(), 1))
    private val attempt = Attempt(id(), id())
    private val first = Envelope(attempt, id(), 1, id(), Signal.RESULT_OFFERED, "a".repeat(64))
    private val second = first.copy(sequence = 2, eventId = id())
    private var inbox = AlbpInbox(context, databaseId).apply {
        installLocalGeneration(owner.peer)
        start(owner, attempt)
    }

    @After fun close() {
        inbox.close()
        android.database.sqlite.SQLiteDatabase.deleteDatabase(File(context.noBackupFilesDir, "albp-$databaseId.db"))
    }

    @Test fun reopenFillGapAndDetectBothKeys() {
        val ack = inbox.receive(owner, second) as Receipt.Ack
        assertEquals(Delivery.HELD, ack.delivery)
        assertEquals(1L, ack.firstMissing)
        inbox.close()
        inbox = AlbpInbox(context, databaseId)
        assertTrue((inbox.receive(owner, second) as Receipt.Ack).duplicate)
        assertEquals(Receipt.Conflict, inbox.receive(owner, second.copy(eventId = id())))
        assertEquals(Receipt.Conflict, inbox.receive(owner, second.copy(sequence = 1)))
        assertEquals(Receipt.Conflict, inbox.receive(owner, second.copy(digest = "b".repeat(64))))
        assertEquals(Watermark(0, 2), inbox.watermark(owner, attempt, first.stream))
        assertEquals(2L, (inbox.receive(owner, first) as Receipt.Ack).contiguousThrough)
        assertEquals(second to Delivery.READY, inbox.inspect(owner, attempt, first.stream, 2))
        assertEquals(Receipt.Conflict, inbox.receive(owner, first.copy(eventId = second.eventId)))
    }

    @Test fun scopedLifecycleNeverResurrects() {
        for (wrong in listOf(owner.copy(agent = id()), owner.copy(conversation = id()),
            owner.copy(peer = Peer(id(), 1)), owner.copy(peer = owner.peer.copy(generation = 2)))) {
            assertEquals(Receipt.Unbound, inbox.receive(wrong, first))
        }
        val next = attempt.copy(run = id())
        assertEquals(Receipt.Unbound, inbox.receive(owner, first.copy(attempt = next)))
        inbox.receive(owner, second)
        inbox.rotate(owner, attempt, next.run)
        assertEquals(Delivery.EVIDENCE_ONLY, (inbox.receive(owner, first) as Receipt.Ack).delivery)
        assertEquals(Delivery.EVIDENCE_ONLY, inbox.inspect(owner, attempt, first.stream, 2)?.second)
        val live = first.copy(attempt = next, sequence = 3, eventId = id())
        assertEquals(Delivery.READY, (inbox.receive(owner, live) as Receipt.Ack).delivery)
        inbox.stop(owner, next)
        assertEquals(Delivery.EVIDENCE_ONLY, (inbox.receive(owner, live) as Receipt.Ack).delivery)
        val late = live.copy(sequence = 4, eventId = id())
        assertEquals(Delivery.EVIDENCE_ONLY, (inbox.receive(owner, late) as Receipt.Ack).delivery)
        assertTrue(runCatching { inbox.rotate(owner, next, id()) }.isFailure)
    }

    @Test fun newGenerationHasIndependentFrontierAndCannotRollBack() {
        inbox.receive(owner, second)
        val newer = owner.copy(peer = owner.peer.copy(generation = 2))
        inbox.installLocalGeneration(newer.peer)
        assertTrue(runCatching { inbox.installLocalGeneration(owner.peer) }.isFailure)
        assertEquals(Delivery.EVIDENCE_ONLY, (inbox.receive(owner, first) as Receipt.Ack).delivery)
        val fresh = Attempt(id(), id())
        inbox.start(newer, fresh)
        val ack = inbox.receive(newer, first.copy(attempt = fresh, eventId = id())) as Receipt.Ack
        assertEquals(1L, ack.contiguousThrough)
        assertEquals(Delivery.READY, ack.delivery)
    }

    @Test fun failedFrontierWriteRollsBackEventAndCannotAck() {
        val db = inbox.writableDatabase
        db.execSQL("""CREATE TRIGGER fail_mark BEFORE INSERT ON marks
            BEGIN SELECT RAISE(ABORT,'injected failure'); END""")
        val failure = runCatching { inbox.receive(owner, first) }.exceptionOrNull()
        assertTrue(failure is android.database.sqlite.SQLiteException)
        assertNull(inbox.inspect(owner, attempt, first.stream, 1))
        db.execSQL("DROP TRIGGER fail_mark")
        assertFalse((inbox.receive(owner, first) as Receipt.Ack).duplicate)
    }
}
