package me.rerere.rikkahub.data.agentlab

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.File
import java.util.UUID

/**
 * Internal blocking ALBP/1 ledger. Call on an IO thread, one helper per process.
 * The local owner installs a verified generation, starts a task and may rotate its run or stop it.
 * No pairing or receive route is registered. A future adapter must authenticate before calling.
 * READY means eligible for local inspection only; there is no processing, approval or success here.
 */
internal class AlbpInbox(context: Context, databaseId: UUID? = null) : SQLiteOpenHelper(
    context.applicationContext,
    File(context.noBackupFilesDir, "albp-${databaseId ?: "studio"}.db").absolutePath,
    null, 1,
) {
    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
        db.execSQL("PRAGMA synchronous=FULL")
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE peers(source TEXT PRIMARY KEY NOT NULL, gen INTEGER NOT NULL)")
        db.execSQL("""CREATE TABLE tasks(
            task TEXT PRIMARY KEY NOT NULL, conversation TEXT NOT NULL, agent TEXT NOT NULL,
            source TEXT NOT NULL REFERENCES peers(source), gen INTEGER NOT NULL,
            active_run TEXT NOT NULL, stopped INTEGER NOT NULL DEFAULT 0)""")
        db.execSQL("""CREATE TABLE runs(
            task TEXT NOT NULL REFERENCES tasks(task), run TEXT NOT NULL UNIQUE,
            PRIMARY KEY(task,run))""")
        db.execSQL("""CREATE TABLE marks(
            source TEXT NOT NULL, gen INTEGER NOT NULL, stream TEXT NOT NULL,
            frontier INTEGER NOT NULL, highest INTEGER NOT NULL,
            PRIMARY KEY(source,gen,stream))""")
        db.execSQL("""CREATE TABLE events(
            source TEXT NOT NULL, gen INTEGER NOT NULL, stream TEXT NOT NULL, seq INTEGER NOT NULL,
            eid TEXT NOT NULL UNIQUE, task TEXT NOT NULL, run TEXT NOT NULL,
            signal TEXT NOT NULL, digest TEXT NOT NULL,
            PRIMARY KEY(source,gen,stream,seq), FOREIGN KEY(task,run) REFERENCES runs(task,run))""")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        error("ALBP ledger needs an explicit migration")
    }

    private fun <T> committed(block: SQLiteDatabase.() -> T): T {
        val db = writableDatabase
        check(!db.inTransaction()) // never acknowledge inside an enclosing transaction
        db.beginTransaction()
        try {
            val result = db.block()
            db.setTransactionSuccessful()
            return result
        } finally {
            db.endTransaction() // commit failure propagates instead of returning an ACK
        }
    }

    private fun SQLiteDatabase.rows(sql: String, vararg args: Any): Cursor =
        rawQuery(sql, args.map { it.toString() }.toTypedArray())

    private fun SQLiteDatabase.generation(source: UUID): Long =
        rows("SELECT gen FROM peers WHERE source=?", source).use { if (it.moveToFirst()) it.getLong(0) else 0L }

    fun installLocalGeneration(peer: Peer) = committed {
        val old = generation(peer.instance)
        require(peer.generation >= old)
        if (old == 0L) {
            execSQL("INSERT INTO peers VALUES(?,?)", arrayOf<Any>(peer.instance.toString(), peer.generation))
        } else if (old < peer.generation) {
            execSQL("UPDATE peers SET gen=? WHERE source=?", arrayOf<Any>(peer.generation, peer.instance.toString()))
        }
    }

    fun start(owner: Owner, attempt: Attempt) = committed {
        val peer = owner.peer
        require(generation(peer.instance) == peer.generation)
        execSQL("INSERT INTO tasks(task,conversation,agent,source,gen,active_run) VALUES(?,?,?,?,?,?)",
            arrayOf<Any>(attempt.task.toString(), owner.conversation.toString(), owner.agent.toString(),
                peer.instance.toString(), peer.generation, attempt.run.toString()))
        execSQL("INSERT INTO runs VALUES(?,?)", arrayOf(attempt.task.toString(), attempt.run.toString()))
    }

    // null = unknown binding. false = known historical binding, never eligible again.
    private fun SQLiteDatabase.current(owner: Owner, attempt: Attempt): Boolean? = rows(
        """SELECT t.stopped=0 AND t.active_run=r.run AND t.gen=p.gen
           FROM tasks t JOIN runs r ON r.task=t.task JOIN peers p ON p.source=t.source
           WHERE t.task=? AND r.run=? AND t.conversation=? AND t.agent=? AND t.source=? AND t.gen=?""",
        attempt.task, attempt.run, owner.conversation, owner.agent, owner.peer.instance, owner.peer.generation,
    ).use { if (it.moveToFirst()) it.getInt(0) == 1 else null }

    fun rotate(owner: Owner, expected: Attempt, next: UUID) = committed {
        require(current(owner, expected) == true)
        execSQL("INSERT INTO runs VALUES(?,?)", arrayOf(expected.task.toString(), next.toString()))
        execSQL("UPDATE tasks SET active_run=? WHERE task=?", arrayOf(next.toString(), expected.task.toString()))
    }

    fun stop(owner: Owner, expected: Attempt) = committed {
        require(current(owner, expected) == true)
        execSQL("UPDATE tasks SET stopped=1 WHERE task=?", arrayOf(expected.task.toString()))
    }

    private fun Cursor.envelope() = Envelope(
        Attempt(UUID.fromString(getString(0)), UUID.fromString(getString(1))),
        UUID.fromString(getString(2)), getLong(3), UUID.fromString(getString(4)),
        Signal.valueOf(getString(5)), getString(6),
    )

    private fun SQLiteDatabase.mark(peer: Peer, stream: UUID): Watermark = rows(
        "SELECT frontier,highest FROM marks WHERE source=? AND gen=? AND stream=?",
        peer.instance, peer.generation, stream,
    ).use { if (it.moveToFirst()) Watermark(it.getLong(0), it.getLong(1)) else Watermark(0, 0) }

    fun receive(owner: Owner, event: Envelope): Receipt = committed {
        val active = current(owner, event.attempt) ?: return@committed Receipt.Unbound
        val peer = owner.peer
        val source = peer.instance.toString()
        val gen = peer.generation
        val stream = event.stream.toString()
        val hits = rows(
            """SELECT task,run,stream,seq,eid,signal,digest FROM events
               WHERE eid=? OR (source=? AND gen=? AND stream=? AND seq=?)""",
            event.eventId, source, gen, stream, event.sequence,
        ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.envelope()) } }
        // Task identity is globally unique and fixes peer and generation immutably.
        val match = classify(event, hits)
        if (match == Match.COLLISION) return@committed Receipt.Conflict
        var mark = mark(peer, event.stream)
        if (match == Match.NEW) {
            execSQL("INSERT INTO events VALUES(?,?,?,?,?,?,?,?,?)",
                arrayOf<Any>(source, gen, stream, event.sequence, event.eventId.toString(),
                    event.attempt.task.toString(), event.attempt.run.toString(), event.signal.name, event.digest))
            if (event.sequence == mark.through + 1 && mark.highest > event.sequence) {
                rows("""SELECT seq FROM events WHERE source=? AND gen=? AND stream=? AND seq>?
                        ORDER BY seq""", source, gen, stream, event.sequence).use { cursor ->
                    mark = mark.advance(event.sequence) {
                        generateSequence { if (cursor.moveToNext()) cursor.getLong(0) else null }.iterator()
                    }
                }
            } else {
                mark = mark.advance(event.sequence) { emptyList<Long>().iterator() }
            }
            execSQL("INSERT OR REPLACE INTO marks VALUES(?,?,?,?,?)",
                arrayOf<Any>(source, gen, stream, mark.through, mark.highest))
        }
        Receipt.Ack(peer, event.stream, event.eventId, match == Match.REPLAY,
            mark.through, mark.firstMissing, mark.delivery(event.sequence, active))
    }

    // Recover the frontier after restart without relying on the last transport response.
    fun watermark(owner: Owner, attempt: Attempt, stream: UUID): Watermark? = committed {
        if (current(owner, attempt) == null) null else mark(owner.peer, stream)
    }

    // A snapshot, not an execution grant. Recheck lifecycle even for previously READY events.
    fun inspect(owner: Owner, attempt: Attempt, stream: UUID, sequence: Long): Pair<Envelope, Delivery>? = committed {
        val active = current(owner, attempt) ?: return@committed null
        rows("""SELECT task,run,stream,seq,eid,signal,digest FROM events
                WHERE source=? AND gen=? AND stream=? AND seq=? AND task=? AND run=?""",
            owner.peer.instance, owner.peer.generation, stream, sequence, attempt.task, attempt.run,
        ).use { cursor ->
            if (!cursor.moveToFirst()) null
            else cursor.envelope() to mark(owner.peer, stream).delivery(sequence, active)
        }
    }
}
