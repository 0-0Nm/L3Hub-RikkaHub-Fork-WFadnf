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
    null, 2,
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
        createHints(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        check(oldVersion == 1 && newVersion == 2)
        // Keep both legacy keys and the old high-water evidence. No v1 prefix is reliable.
        db.execSQL("ALTER TABLE marks RENAME TO legacy_marks")
        db.execSQL("""CREATE TABLE marks(source TEXT NOT NULL, gen INTEGER NOT NULL, stream TEXT NOT NULL,
            frontier INTEGER NOT NULL, highest INTEGER NOT NULL, PRIMARY KEY(source,gen,stream))""")
        db.execSQL("INSERT INTO marks SELECT source,gen,stream,0,highest FROM legacy_marks")
        createHints(db)
    }

    private fun createHints(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE hints(
            eid TEXT PRIMARY KEY NOT NULL REFERENCES events(eid), target TEXT NOT NULL,
            pairing TEXT NOT NULL, correlation TEXT NOT NULL, created INTEGER NOT NULL, expires INTEGER,
            operation TEXT NOT NULL, receipt TEXT, state TEXT NOT NULL DEFAULT 'PENDING', token TEXT)""")
    }

    // Single native ledger owner. A lost claim is never a retry license.
    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        db.execSQL("UPDATE hints SET state='UNKNOWN',token=NULL WHERE state='CLAIMED'")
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

    private val projection = """SELECT e.task,e.run,e.stream,e.seq,e.eid,e.signal,e.digest,
        h.target,h.pairing,h.correlation,h.created,h.expires,h.operation,h.receipt,h.state,h.token,
        t.conversation,t.agent,e.source,e.gen FROM events e JOIN tasks t ON t.task=e.task
        LEFT JOIN hints h ON h.eid=e.eid"""

    private fun Cursor.uuid(i: Int): UUID = UUID.fromString(getString(i))

    private fun Cursor.envelope() = Envelope(
        Attempt(UUID.fromString(getString(0)), UUID.fromString(getString(1))),
        UUID.fromString(getString(2)), getLong(3), UUID.fromString(getString(4)),
        Signal.valueOf(getString(5)), getString(6),
        if (isNull(7)) null else OperationHint(uuid(7), uuid(8), uuid(9), getLong(10),
            if (isNull(11)) null else getLong(11), uuid(12), if (isNull(13)) null else uuid(13)),
    )

    private fun SQLiteDatabase.mark(peer: Peer, stream: UUID): Watermark = rows(
        "SELECT frontier,highest FROM marks WHERE source=? AND gen=? AND stream=?",
        peer.instance, peer.generation, stream,
    ).use { if (it.moveToFirst()) Watermark(it.getLong(0), it.getLong(1)) else Watermark(0, 0) }

    fun receive(owner: Owner, event: Envelope): Receipt = committed {
        val hint = event.hint ?: return@committed Receipt.Invalid
        if (!event.recoverable()) return@committed Receipt.Invalid
        if (current(owner, event.attempt) == null) return@committed Receipt.Unbound
        val peer = owner.peer
        val source = peer.instance.toString()
        val gen = peer.generation
        val stream = event.stream.toString()
        val hits = rows(
            """$projection WHERE e.eid=? OR (e.source=? AND e.gen=? AND e.stream=? AND e.seq=?)""",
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
            val values = android.content.ContentValues().apply {
                put("eid", event.eventId.toString())
                put("target", hint.target.toString())
                put("pairing", hint.pairing.toString())
                put("correlation", hint.correlation.toString())
                put("created", hint.createdAt)
                hint.expiresAt?.let { put("expires", it) }
                put("operation", hint.operation.toString())
                hint.receipt?.let { put("receipt", it.toString()) }
            }
            check(insertOrThrow("hints", null, values) != -1L)
            if (event.sequence == mark.through + 1 && mark.highest > event.sequence) {
                rows("""SELECT seq FROM events JOIN hints USING(eid) WHERE source=? AND gen=? AND stream=? AND seq>?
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
        val stored = requireNotNull(item(event.eventId))
        check(stored.owner == owner && stored.event == event && mark(peer, event.stream) == mark)
        Receipt.Ack(peer, event.stream, event.eventId, match == Match.REPLAY,
            mark.through, mark.firstMissing, stored.delivery)
    }

    // Marks are peer/generation scoped, but do not encode pairing or target.
    // Check the durable rows, including consumed items and buffered successors.
    fun trustedPrefix(route: AlbpRoute): Long? = committed {
        if (current(route.owner, route.attempt) != true) return@committed null
        val peer = route.owner.peer
        val end = mark(peer, route.stream).through
        var seen = 0L
        rows("""$projection WHERE e.source=? AND e.gen=? AND e.stream=? ORDER BY e.seq""",
            peer.instance, peer.generation, route.stream,
        ).use { c ->
            while (c.moveToNext()) {
                val event = c.envelope()
                val hint = event.hint ?: return@committed null
                if (!event.recoverable() || hint.target != route.studio || hint.pairing != route.pairing) {
                    return@committed null
                }
                if (event.sequence <= end) {
                    seen++
                    if (event.sequence != seen) return@committed null
                }
            }
        }
        end.takeIf { it == seen }
    }

    // Recover the frontier after restart without relying on the last transport response.
    fun watermark(owner: Owner, attempt: Attempt, stream: UUID): Watermark? = committed {
        if (current(owner, attempt) == null) null else mark(owner.peer, stream)
    }

    // A snapshot, not an execution grant. Recheck lifecycle even for previously READY events.
    fun inspect(owner: Owner, attempt: Attempt, stream: UUID, sequence: Long): Pair<Envelope, Delivery>? = committed {
        rows("""$projection WHERE e.source=? AND e.gen=? AND e.stream=? AND e.seq=? AND e.task=? AND e.run=?""",
            owner.peer.instance, owner.peer.generation, stream, sequence, attempt.task, attempt.run,
        ).use { cursor ->
            if (!cursor.moveToFirst()) null else readItem(cursor).takeIf { it.owner == owner }?.let {
                it.event to it.delivery
            }
        }
    }

    private fun SQLiteDatabase.readItem(c: Cursor): InboxItem {
        val owner = Owner(c.uuid(16), c.uuid(17), Peer(c.uuid(18), c.getLong(19)))
        val event = c.envelope()
        val state = if (c.isNull(14)) Handling.LEGACY else Handling.valueOf(c.getString(14))
        val eligible = state == Handling.PENDING && event.recoverable() &&
            (event.hint?.expiresAt ?: Long.MAX_VALUE) > System.currentTimeMillis() &&
            current(owner, event.attempt) == true
        return InboxItem(owner, event, state, mark(owner.peer, event.stream).delivery(event.sequence, eligible))
    }

    private fun SQLiteDatabase.item(id: UUID): InboxItem? = rows("$projection WHERE e.eid=?", id).use {
        if (it.moveToFirst()) readItem(it) else null
    }

    // Trusted local inventory, including gaps and reconciliation-only evidence. No caller-supplied IDs.
    fun outstanding(): List<InboxItem> = committed {
        rows("""$projection WHERE h.state IS NULL OR h.state <> 'CONSUMED'
            ORDER BY e.source,e.gen,e.stream,e.seq""").use { c ->
            buildList { while (c.moveToNext()) add(readItem(c)) }
        }
    }

    fun claim(owner: Owner, id: UUID): InboxClaim? = committed {
        val row = item(id) ?: return@committed null
        if (row.owner != owner || row.delivery != Delivery.READY) return@committed null
        val token = UUID.randomUUID()
        execSQL("UPDATE hints SET state='CLAIMED',token=? WHERE eid=? AND state='PENDING'",
            arrayOf(token.toString(), id.toString()))
        InboxClaim(row.copy(handling = Handling.CLAIMED, delivery = Delivery.EVIDENCE_ONLY), token)
    }

    // Local bookkeeping only. Failure and uncertainty require reconciliation, never automatic replay.
    fun finish(claim: InboxClaim, consumed: Boolean): Boolean = committed {
        val id = claim.item.event.eventId
        val row = item(id) ?: return@committed false
        if (row != claim.item || row.handling != Handling.CLAIMED) return@committed false
        val state = when {
            current(row.owner, row.event.attempt) != true ||
                (row.event.hint?.expiresAt ?: Long.MAX_VALUE) <= System.currentTimeMillis() -> Handling.UNKNOWN
            consumed -> Handling.CONSUMED
            else -> Handling.FAILED
        }
        compileStatement("UPDATE hints SET state=?,token=NULL WHERE eid=? AND state='CLAIMED' AND token=?").use {
            it.bindString(1, state.name)
            it.bindString(2, id.toString())
            it.bindString(3, claim.token.toString())
            it.executeUpdateDelete() == 1 && state != Handling.UNKNOWN
        }
    }
}
