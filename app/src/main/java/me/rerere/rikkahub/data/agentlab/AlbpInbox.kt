package me.rerere.rikkahub.data.agentlab

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.jsonArray
import me.rerere.rikkahub.data.agentlab.BindingRecovery.Intent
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
    null, 6,
) {
    companion object {
        private var ledger: AlbpInbox? = null
        val catalogEpoch = java.util.concurrent.atomic.AtomicLong()
        val stopEpoch = java.util.concurrent.atomic.AtomicLong()
        val stopping = java.util.concurrent.atomic.AtomicInteger()

        // Shared by background memory scans and compression. No new database for ordinary chats.
        fun localRun(context: Context, conversation: UUID): StudioRun? {
            val file = File(context.noBackupFilesDir, "albp-studio.db")
            if (java.nio.file.Files.notExists(file.toPath())) return null
            check(file.isFile && file.canRead() && file.length() > 0)
            return shared(context).boundTask(conversation)
        }

        // A single read-only snapshot. SQLiteOpenHelper.onOpen would mutate recovery state.
        fun requestSnapshot(context: Context, scope: StudioScope): Pair<LocalPhase, String?>? {
            val file = File(context.noBackupFilesDir, "albp-studio.db")
            if (java.nio.file.Files.notExists(file.toPath())) return null
            check(file.isFile && file.length() > 0)
            val flags = SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
            return SQLiteDatabase.openDatabase(file.absolutePath, null, flags) { error("Ledger unreadable") }.use { db ->
                check(db.isReadOnly)
                db.rawQuery("""SELECT n.phase,c.connection,t.agent,t.source,t.gen,n.parent,n.root,n.binding,n.policy
                    FROM tasks t JOIN native_tasks n USING(task)
                    JOIN peers p ON p.source=t.source AND p.gen=t.gen
                    LEFT JOIN context_proofs c ON c.run=t.active_run
                    WHERE t.conversation=? AND t.stopped=0 LIMIT 2""",
                    arrayOf(scope.owner.conversation.toString())).use { row ->
                    if (!row.moveToFirst()) return null
                    check(row.count == 1 && row.getString(2) == scope.owner.agent.toString() &&
                        row.getString(3) == scope.owner.peer.instance && row.getLong(4) == scope.owner.peer.generation &&
                        row.getString(5) == scope.parent?.toString() && row.getString(6) == scope.ancestors.getOrNull(1)?.toString() &&
                        row.getString(7) == scope.pairingDigest && row.getString(8) == scope.policy)
                    LocalPhase.valueOf(row.getString(0)) to row.getString(1)
                }
            }
        }

        // onOpen fences the previous process. Never open a second helper for inspection.
        @Synchronized fun shared(context: Context): AlbpInbox =
            ledger ?: AlbpInbox(context.applicationContext).also { ledger = it }
    }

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
        addReferences(db)
        createRegistry(db)
        createOperations(db)
        createRecovery(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        check(oldVersion in 1..5 && newVersion == 6)
        if (oldVersion == 1) migrateLegacy(db)
        if (oldVersion < 3) addReferences(db)
        if (oldVersion < 4) createRegistry(db)
        if (oldVersion < 5) createOperations(db)
        createRecovery(db)
    }

    private fun createRecovery(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE recovery(task TEXT PRIMARY KEY REFERENCES native_tasks(task),
            token TEXT UNIQUE, prior TEXT, authority TEXT)""")
        db.execSQL("""CREATE TABLE recovery_log(op TEXT PRIMARY KEY, task TEXT NOT NULL REFERENCES recovery(task),
            token TEXT NOT NULL, connection TEXT NOT NULL, method TEXT NOT NULL, params TEXT NOT NULL,
            baseline TEXT NOT NULL, result TEXT, evidence TEXT)""")
        db.execSQL("""CREATE TABLE context_proofs(run TEXT PRIMARY KEY REFERENCES native_runs(run),
            ctx TEXT NOT NULL, connection TEXT)""")
    }

    // Legacy unresolved keys have no trustworthy intent. Keep them as independent blockers.
    private fun createOperations(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE operations(
            operation TEXT PRIMARY KEY NOT NULL, run TEXT NOT NULL REFERENCES native_runs(run),
            local_ref TEXT UNIQUE NOT NULL, method TEXT NOT NULL, digest TEXT NOT NULL,
            request_id TEXT, decision_id TEXT UNIQUE, phase TEXT NOT NULL, receipt TEXT)""")
        db.execSQL("CREATE INDEX operation_run ON operations(run,phase)")
    }

    // Never promote historical 434 rows to native identities on upgrade.
    private fun createRegistry(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE native_tasks(task TEXT PRIMARY KEY NOT NULL REFERENCES tasks(task),
            parent TEXT, root TEXT, binding TEXT NOT NULL, policy TEXT NOT NULL,
            task_gen INTEGER NOT NULL, policy_gen INTEGER NOT NULL, phase TEXT NOT NULL)""")
        db.execSQL("""CREATE TABLE native_runs(run TEXT PRIMARY KEY NOT NULL REFERENCES runs(run),
            task_gen INTEGER NOT NULL, policy_gen INTEGER NOT NULL, origin TEXT NOT NULL)""")
        db.execSQL("""CREATE TABLE unresolved(operation TEXT PRIMARY KEY NOT NULL,
            run TEXT NOT NULL REFERENCES native_runs(run))""")
    }

    // Keep all v2 keys and foreign keys intact. Old eid values are bare UUIDs;
    // new internal keys use ':' (outside the wire alphabet) to namespace by source.
    private fun addReferences(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE hints ADD COLUMN request_id TEXT")
        db.execSQL("ALTER TABLE events ADD COLUMN wire_id TEXT")
        db.execSQL("UPDATE events SET wire_id=eid")
        db.execSQL("CREATE UNIQUE INDEX source_event ON events(source,wire_id)")
    }

    private fun migrateLegacy(db: SQLiteDatabase) {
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
        // Additive fences. Never synthesize evidence when upgrading.
        db.execSQL("""CREATE TABLE IF NOT EXISTS lab_closed(digest TEXT, connection TEXT, verification TEXT NOT NULL,
            PRIMARY KEY(digest,connection))""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS recovery_edges(task TEXT, connection TEXT, token TEXT UNIQUE,
            unpublished INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(task,connection))""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS workspace_owner(operation TEXT PRIMARY KEY REFERENCES operations(operation),
            effective_run TEXT NOT NULL REFERENCES native_runs(run), expiry INTEGER NOT NULL)""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS user_decisions(operation TEXT PRIMARY KEY REFERENCES operations(operation),
            params TEXT NOT NULL)""")
        db.execSQL("UPDATE native_tasks SET phase='CHECKING' WHERE phase='RECOVERING'")
        db.execSQL("UPDATE recovery SET token=NULL")
        db.execSQL("UPDATE operations SET phase='UNKNOWN' WHERE phase='PREPARED'")
        db.execSQL("UPDATE native_tasks SET phase='INTERRUPTED' WHERE phase='CREATED'")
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

    private fun SQLiteDatabase.generation(source: String): Long =
        rows("SELECT gen FROM peers WHERE source=?", source).use { if (it.moveToFirst()) it.getLong(0) else 0L }

    fun installLocalGeneration(peer: Peer) = committed { install(peer) }

    private fun SQLiteDatabase.install(peer: Peer) {
        val old = generation(peer.instance)
        require(peer.generation >= old)
        if (old == 0L) {
            execSQL("INSERT INTO peers VALUES(?,?)", arrayOf<Any>(peer.instance.toString(), peer.generation))
        } else if (old < peer.generation) {
            execSQL("""UPDATE operations SET phase='UNKNOWN' WHERE phase='PREPARED' AND run IN
                (SELECT active_run FROM tasks WHERE source=?)""", arrayOf(peer.instance))
            execSQL("UPDATE peers SET gen=? WHERE source=?", arrayOf<Any>(peer.generation, peer.instance.toString()))
        }
    }

    fun start(owner: Owner, attempt: Attempt) = committed { insertTask(owner, attempt) }

    private fun SQLiteDatabase.insertTask(owner: Owner, attempt: Attempt) {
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
           AND NOT EXISTS(SELECT 1 FROM native_tasks n WHERE n.task=t.task AND n.phase!='CREATED')
           FROM tasks t JOIN runs r ON r.task=t.task JOIN peers p ON p.source=t.source
           WHERE t.task=? AND r.run=? AND t.conversation=? AND t.agent=? AND t.source=? AND t.gen=?""",
        attempt.task, attempt.run, owner.conversation, owner.agent, owner.peer.instance, owner.peer.generation,
    ).use { if (it.moveToFirst()) it.getInt(0) == 1 else null }

    fun rotate(owner: Owner, expected: Attempt, next: String) = committed {
        Attempt(expected.task, next) // validate before writing
        require(snapshot(expected.task) == null && current(owner, expected) == true)
        execSQL("INSERT INTO runs VALUES(?,?)", arrayOf(expected.task.toString(), next.toString()))
        execSQL("UPDATE tasks SET active_run=? WHERE task=?", arrayOf(next.toString(), expected.task.toString()))
    }

    fun stop(owner: Owner, expected: Attempt) = committed {
        require(snapshot(expected.task) == null && current(owner, expected) == true)
        execSQL("UPDATE tasks SET stopped=1 WHERE task=?", arrayOf(expected.task.toString()))
    }

    private fun SQLiteDatabase.snapshot(task: String): StudioRun? = rows(
        """SELECT conversation,agent,source,gen,parent,root,binding,policy,active_run,task_gen,policy_gen,phase
           FROM tasks JOIN native_tasks USING(task) WHERE task=?""", task,
    ).use { c ->
        if (!c.moveToFirst()) return@use null
        val owner = Owner(c.uuid(0), c.uuid(1), Peer(c.getString(2), c.getLong(3)))
        val scope = StudioScope(owner, (4..5).filterNot { c.isNull(it) }.map { c.uuid(it) }, c.getString(6), c.getString(7))
        StudioRun(scope, Attempt(task, c.getString(8)), c.getLong(9), c.getLong(10), LocalPhase.valueOf(c.getString(11)))
    }

    // Only one live native owner may bind a conversation. Never guess by recency.
    private fun SQLiteDatabase.bound(conversation: UUID): StudioRun? = rows(
        """SELECT t.task FROM tasks t JOIN native_tasks n USING(task)
           JOIN peers p ON p.source=t.source AND p.gen=t.gen
           WHERE t.conversation=? AND t.stopped=0 LIMIT 2""", conversation,
    ).use {
        if (!it.moveToFirst()) return@use null
        val task = it.getString(0)
        check(!it.moveToNext()) { "原生任务绑定不唯一" }
        snapshot(task)
    }

    fun boundTask(conversation: UUID) = committed {
        bound(conversation)?.takeIf { activeIdentity(it) }
    }

    fun parkWorkspace(proof: LocalReview.VerifiedWait): Boolean = committed {
        val (row, live, route) = proof.target
        val run = row.run ?: return@committed false
        if (live != run.scope || route == null || proof.until <= System.currentTimeMillis()) return@committed false
        if (run.phase != LocalPhase.CREATED || bound(run.scope.owner.conversation) != run ||
            !eligible(run, row, route) || !proof.current()) return@committed false
        fenceOperations(run.attempt.task)
        execSQL("UPDATE native_tasks SET phase='WAITING_WORKSPACE' WHERE task=? AND phase='CREATED'",
            arrayOf(run.attempt.task))
        check(proof.current()) // roll back both writes on observed loss
        true
    }

    fun lookup(task: String): StudioRun? = committed { snapshot(task) }

    // Zero is local only. The candidate identity, not a confirmed generation, goes on the wire.
    data class Initial(val run: StudioRun, val operation: String, val connection: String,
                       val identity: JsonObject, val sendOnce: Boolean)

    fun beginInitial(scope: StudioScope, connection: String, live: () -> Boolean): Initial? = committed {
        if (!live()) return@committed null
        install(scope.owner.peer)
        val existing = bound(scope.owner.conversation)
        // A stopped, unresolved intent is not permission to mint a replacement task.
        if (existing == null && rows("""SELECT 1 FROM tasks t JOIN native_tasks n USING(task)
            LEFT JOIN recovery r USING(task) WHERE t.conversation=? AND t.source=? AND t.gen=?
            AND (r.prior IS NOT NULL OR n.phase='BLOCKED') LIMIT 1""", scope.owner.conversation,
            scope.owner.peer.instance, scope.owner.peer.generation).use { it.moveToFirst() }) return@committed null
        if (existing != null) {
            if (existing.scope != scope || existing.phase != LocalPhase.REGISTERING || existing.taskGeneration != 0L)
                return@committed null
            return@committed rows("""SELECT op,connection,params FROM recovery JOIN recovery_log USING(task)
                WHERE task=? AND prior=op AND method='context.register' AND result IS NULL AND recovery.token IS NULL""",
                existing.attempt.task).use { c ->
                check(c.moveToFirst())
                Initial(existing, c.getString(0), c.getString(1), AlbpJson.read(c.getString(2).toByteArray()), false)
            }
        }
        val attempt = Attempt(UUID.randomUUID().toString(), UUID.randomUUID().toString())
        insertTask(scope.owner, attempt)
        execSQL("INSERT INTO native_tasks VALUES(?,?,?,?,?,0,1,'REGISTERING')", arrayOf(
            attempt.task, scope.parent?.toString(), scope.ancestors.getOrNull(1)?.toString(), scope.pairingDigest, scope.policy))
        execSQL("INSERT INTO native_runs VALUES(?,0,1,'NATIVE')", arrayOf(attempt.run))
        val run = checkNotNull(snapshot(attempt.task))
        val op = UUID.randomUUID().toString()
        val params = initialIdentity(run)
        execSQL("INSERT INTO recovery(task,prior) VALUES(?,?)", arrayOf(attempt.task, op))
        execSQL("INSERT INTO recovery_log VALUES(?,?,?,?, 'context.register',?,'{}',NULL,NULL)",
            arrayOf(op, attempt.task, UUID.randomUUID().toString(), connection, params.toString()))
        execSQL("INSERT INTO operations VALUES(?,?,?,'context.register',?,NULL,NULL,'UNKNOWN',NULL)",
            arrayOf(op, attempt.run, UUID.randomUUID().toString(), PairProof.digest(params.toString())))
        check(live())
        Initial(run, op, connection, params, true)
    }

    private fun SQLiteDatabase.initialCurrent(i: Initial) = activeIdentity(i.run) &&
        i.run.phase == LocalPhase.REGISTERING && i.run.taskGeneration == 0L && i.identity == initialIdentity(i.run) &&
        !pending(i.run.attempt.task, ownOp = i.operation) && rows("""SELECT 1 FROM recovery r JOIN recovery_log l USING(task)
            JOIN operations o ON o.operation=l.op WHERE task=? AND r.token IS NULL AND r.prior=l.op AND l.op=?
            AND l.connection=? AND l.params=? AND l.result IS NULL AND l.method='context.register'
            AND o.method=l.method AND o.phase='UNKNOWN' AND o.run=? AND o.digest=?""", i.run.attempt.task,
            i.operation, i.connection, i.identity.toString(), i.run.attempt.run, PairProof.digest(i.identity.toString()))
            .use { it.moveToFirst() }

    fun initialLive(i: Initial) = committed { initialCurrent(i) }

    fun confirmInitial(i: Initial, proof: InitialProof, live: () -> Boolean): StudioRun? = committed {
        if (!live() || !initialCurrent(i) || proof.intent != i) return@committed null
        val task = i.run.attempt.task
        val run = i.run.attempt.run
        execSQL("UPDATE recovery_log SET result=?,evidence=? WHERE op=?",
            arrayOf(proof.binding.toString(), proof.receipt.toString(), i.operation))
        execSQL("UPDATE operations SET phase='COMMITTED',receipt=? WHERE operation=?",
            arrayOf(proof.receipt.text("receipt_id"), i.operation))
        execSQL("UPDATE recovery SET prior=NULL,authority=? WHERE task=?", arrayOf(proof.binding.toString(), task))
        execSQL("INSERT INTO context_proofs VALUES(?,?,?)", arrayOf(run, proof.binding.obj("latest").toString(), i.connection))
        execSQL("UPDATE native_runs SET task_gen=1 WHERE run=?", arrayOf(run))
        execSQL("UPDATE native_tasks SET task_gen=1,phase='REGISTERED' WHERE task=?", arrayOf(task))
        check(live())
        checkNotNull(snapshot(task))
    }

    fun register(scope: StudioScope): StudioRun = committed {
        install(scope.owner.peer)
        check(bound(scope.owner.conversation) == null) { "已有原生任务" }
        val attempt = Attempt(UUID.randomUUID().toString(), UUID.randomUUID().toString())
        insertTask(scope.owner, attempt)
        execSQL("INSERT INTO native_tasks VALUES(?,?,?,?,?,1,1,'CREATED')", arrayOf(
            attempt.task, scope.parent?.toString(), scope.ancestors.getOrNull(1)?.toString(), scope.pairingDigest, scope.policy))
        execSQL("INSERT INTO native_runs VALUES(?,1,1,'NATIVE')", arrayOf(attempt.run))
        checkNotNull(snapshot(attempt.task))
    }

    private fun SQLiteDatabase.matches(expected: StudioRun): Boolean =
        snapshot(expected.attempt.task) == expected && current(expected.scope.owner, expected.attempt) == true

    fun interrupt(expected: StudioRun): Boolean = committed {
        if (expected.phase == LocalPhase.REGISTERED) {
            if (!activeIdentity(expected)) return@committed false
        } else if (expected.phase != LocalPhase.CREATED || !matches(expected)) return@committed false
        fenceOperations(expected.attempt.task)
        execSQL("UPDATE native_tasks SET phase='INTERRUPTED' WHERE task=?", arrayOf(expected.attempt.task))
        true
    }

    // Native immutable protected revision, never a path, ticket, RPC or tool ID.
    // The owner supplies a digest over typed arguments, resource and beneficiary.
    enum class Change(val wire: String) {
        REQUEST("workspace_request"), DECIDE("approval.decide"), WRITE("lab_write"), EDIT("lab_edit"),
        CHECKPOINT("lab_checkpoint"), SUBMIT("lab_submit"), PAUSE("control_pause"), RESUME("control_resume"),
        FREEZE("control_freeze"), REVIEW("control_review"), REPORT("review_submit"), GRANT("grant.change"),
        REGISTER("context.register"), INVALIDATE("context.invalidate"), REBIND("context.rebind"),
        RESUME_BINDING("context.resume_binding")
    }
    data class Revision(val ref: UUID, val change: Change, val digest: String, val forRequest: String? = null) {
        init {
            require(Regex("[0-9a-f]{64}").matches(digest))
            require((change == Change.DECIDE) == (forRequest != null))
            forRequest?.let { require(Regex("[A-Za-z0-9_-]{1,96}").matches(it)) }
        }
    }
    enum class Phase { PREPARED, UNKNOWN, COMMITTED, FAILED }
    data class Operation(val id: String, val revision: Revision, val request: String?, val decision: String?,
                         val phase: Phase, val receipt: String?)

    private fun SQLiteDatabase.fenceOperations(task: String) {
        execSQL("""UPDATE operations SET phase='UNKNOWN' WHERE phase='PREPARED'
            AND run IN (SELECT run FROM runs WHERE task=?)""", arrayOf(task))
    }

    private fun SQLiteDatabase.inventory(run: StudioRun): List<Operation> = rows(
        """SELECT operation,local_ref,method,digest,request_id,decision_id,phase,receipt
            FROM operations JOIN runs USING(run) WHERE task=? ORDER BY operations.rowid""", run.attempt.task,
    ).use { c ->
        buildList {
            while (c.moveToNext()) {
                val change = Change.values().single { it.wire == c.getString(2) }
                val revision = Revision(c.uuid(1), change, c.getString(3),
                    if (change == Change.DECIDE) c.getString(4) else null)
                add(Operation(c.getString(0), revision, c.getString(4), c.getString(5),
                    Phase.valueOf(c.getString(6)), c.getString(7)))
            }
        }
    }

    fun operations(run: StudioRun) = committed {
        require(activeIdentity(run))
        inventory(run)
    }

    // Never exempt other pending work or a claim from a previous run.
    // This path never changes current()/matches(): REGISTERED remains fenced for every other tool.
    data class Slot(val run: StudioRun, val ctx: JsonObject, val connection: String, val operation: Operation?)

    private fun SQLiteDatabase.firstSlot(run: StudioRun): Slot? {
        if (run.scope.principalType != "WORKER" || run.phase !in setOf(LocalPhase.REGISTERED, LocalPhase.INTERRUPTED) ||
            run.taskGeneration < 1 || !activeIdentity(run) || stopping.get() != 0) return null
        val history = inventory(run)
        if (history.any { it.revision.change !in setOf(Change.REGISTER, Change.REQUEST) }) return null
        val requests = history.filter { it.revision.change == Change.REQUEST }
        if (requests.size > 1) return null
        val op = requests.singleOrNull()
        if (pending(run.attempt.task, ownOp = op?.id)) return null
        if (op != null && (op.phase != Phase.UNKNOWN || op.request == null || op.request == op.id ||
                !rows("SELECT 1 FROM operations WHERE run=? AND operation=?", run.attempt.run, op.id)
                    .use { it.moveToFirst() })) return null
        return rows("""SELECT c.ctx,c.connection,r.authority FROM context_proofs c JOIN runs USING(run)
            JOIN recovery r USING(task) WHERE run=? AND task=? AND r.token IS NULL AND r.prior IS NULL""",
            run.attempt.run, run.attempt.task).use { c ->
            if (!c.moveToFirst() || c.isNull(1) || c.isNull(2)) return@use null
            val ctx = AlbpJson.read(c.getString(0).toByteArray())
            val b = AlbpJson.read(c.getString(2).toByteArray())
            if (!emptyWorkspace(b, ctx, run.attempt.task, run.taskGeneration)) return@use null
            Slot(run, ctx, c.getString(1), op)
        }
    }

    fun firstSlotFor(run: StudioRun) = committed { firstSlot(run) }

    // A single transaction allocates both identifiers and burns the only send permit.
    fun claimFirst(slot: Slot, revision: Revision): Operation? = committed {
        val run = slot.run
        if (slot.operation != null || revision.change != Change.REQUEST || run.phase != LocalPhase.REGISTERED ||
            firstSlot(run) != slot) return@committed null
        val id = UUID.randomUUID().toString()
        val request = UUID.randomUUID().toString()
        check(id != request)
        execSQL("INSERT INTO operations VALUES(?,?,?,?,?,?,NULL,'UNKNOWN',NULL)", arrayOf(id, run.attempt.run,
            revision.ref.toString(), revision.change.wire, revision.digest, request))
        Operation(id, revision, request, null, Phase.UNKNOWN, null)
    }

    fun parkFirst(slot: Slot, proof: PendingWorkspace, live: () -> Boolean) = committed {
        val op = slot.operation ?: return@committed false
        if (!live() || firstSlot(slot.run) != slot || proof.slot != slot || proof.until <= System.currentTimeMillis())
            return@committed false
        execSQL("UPDATE operations SET phase='COMMITTED',receipt=? WHERE operation=? AND phase='UNKNOWN'",
            arrayOf(proof.receipt, op.id))
        execSQL("INSERT INTO workspace_owner VALUES(?,?,?)", arrayOf<Any>(op.id, slot.run.attempt.run, proof.until))
        execSQL("UPDATE recovery SET authority=? WHERE task=?", arrayOf(proof.binding.toString(), slot.run.attempt.task))
        execSQL("UPDATE native_tasks SET phase='WAITING_WORKSPACE' WHERE task=?", arrayOf(slot.run.attempt.task))
        check(live() && proof.until > System.currentTimeMillis())
        true
    }

    fun mcpCurrent(run: StudioRun, claim: Operation?): Boolean = committed {
        matches(run) && !pending(run.attempt.task, ownOp = claim?.id) &&
            (claim == null || (claim.phase == Phase.UNKNOWN && claim.receipt == null &&
                claim in inventory(run) && rows("SELECT 1 FROM operations WHERE run=? AND operation=?",
                    run.attempt.run, claim.id).use { it.moveToFirst() }))
    }

    fun prepareOperation(run: StudioRun, revision: Revision): Operation = committed {
        reserve(run, revision, null)
    }

    // Only this exact, contiguous, unclaimed hint can be excluded from the task fence.
    private fun SQLiteDatabase.eligible(run: StudioRun, row: Evidence, route: PairRoute): Boolean {
        if (!activeIdentity(run) || run.phase !in setOf(LocalPhase.CREATED, LocalPhase.WAITING_WORKSPACE) ||
            row.run != run || row.stale || row.stopped || row.state != "PENDING" ||
            row.kind != "WORKSPACE_REQUESTED" || row.request == null || route.peer != run.scope.owner.peer ||
            row.target != route.studio || row.pairing != route.pairing ||
            (row.expires ?: Long.MAX_VALUE) <= System.currentTimeMillis()) return false
        return rows("""SELECT 1 FROM events e JOIN hints h USING(eid) JOIN marks m
            ON m.source=e.source AND m.gen=e.gen AND m.stream=e.stream
            WHERE e.eid=? AND e.task=? AND e.run=? AND e.signal=? AND h.state='PENDING'
            AND h.target=? AND h.pairing=? AND h.request_id=? AND e.seq<=m.frontier
            AND (h.expires IS NULL OR h.expires>?)""", row.key, run.attempt.task, run.attempt.run,
            row.kind, route.studio, route.pairing, row.request, System.currentTimeMillis()).use { it.moveToFirst() }
    }

    private fun SQLiteDatabase.undecided(run: StudioRun, row: Evidence, route: PairRoute) =
        eligible(run, row, route) && !pending(run.attempt.task, row.key) &&
            !rows("""SELECT 1 FROM operations o JOIN runs r USING(run) JOIN tasks t USING(task)
                WHERE t.source=? AND t.gen=? AND o.method='approval.decide' AND o.request_id=?""",
                route.peer.instance, route.peer.generation, requireNotNull(row.request)).use { it.moveToFirst() }

    fun canDecide(run: StudioRun, row: Evidence, route: PairRoute) = committed { undecided(run, row, route) }

    fun reserveDecision(run: StudioRun, row: Evidence, route: PairRoute, digest: String): Operation? = committed {
        if (!undecided(run, row, route)) return@committed null
        reserve(run, Revision(UUID.randomUUID(), Change.DECIDE, digest, row.request), row.key)
    }

    fun decisionCurrent(run: StudioRun, row: Evidence, route: PairRoute, op: Operation) = committed {
        eligible(run, row, route) && op.phase == Phase.UNKNOWN && op.request == row.request &&
            op.decision != null && op in inventory(run) && !pending(run.attempt.task, row.key, op.id)
    }

    private fun SQLiteDatabase.reserve(run: StudioRun, revision: Revision, except: String?): Operation {
        require(revision.change !in setOf(Change.REBIND, Change.RESUME_BINDING))
        require(matches(run) || (except != null && revision.change == Change.DECIDE &&
            run.phase == LocalPhase.WAITING_WORKSPACE && activeIdentity(run)))
        inventory(run).singleOrNull { it.revision.ref == revision.ref }?.let {
            valid(it.revision == revision, "IDEMPOTENCY_CONFLICT")
            return it
        }
        valid(!rows("SELECT 1 FROM operations WHERE local_ref=?", revision.ref).use { it.moveToFirst() },
            "IDEMPOTENCY_CONFLICT")
        valid(!pending(run.attempt.task, except), "OPERATION_PENDING")
        fun fresh() = UUID.randomUUID().toString()
        val id = fresh()
        val request = if (revision.change == Change.REQUEST) fresh() else revision.forRequest
        val decision = if (revision.change == Change.DECIDE) fresh() else null
        val keys = listOfNotNull(id, request, decision)
        check(keys.distinct().size == keys.size)
        check(!rows("SELECT 1 FROM unresolved WHERE operation=?", id).use { it.moveToFirst() })
        execSQL("INSERT INTO operations VALUES(?,?,?,?,?,?,?,'PREPARED',NULL)", arrayOf(
            id, run.attempt.run, revision.ref.toString(), revision.change.wire, revision.digest, request, decision))
        return Operation(id, revision, request, decision, Phase.PREPARED, null)
    }

    // Consume before returning the sole local permit. Even a crash before transport is
    // uncertain. No transition back to PREPARED even on transport failure.
    fun takeOnce(run: StudioRun, revision: Revision): Operation? = committed {
        if (!matches(run) && !(revision.change == Change.DECIDE &&
                run.phase == LocalPhase.WAITING_WORKSPACE && activeIdentity(run))) return@committed null
        if (revision.change in setOf(Change.REBIND, Change.RESUME_BINDING)) return@committed null
        val op = inventory(run).singleOrNull { it.revision.ref == revision.ref } ?: return@committed null
        valid(op.revision == revision, "IDEMPOTENCY_CONFLICT")
        if (op.phase != Phase.PREPARED) return@committed null
        compileStatement("UPDATE operations SET phase='UNKNOWN' WHERE operation=? AND run=? AND phase='PREPARED'").use {
            it.bindString(1, op.id); it.bindString(2, run.attempt.run)
            if (it.executeUpdateDelete() != 1) return@committed null
        }
        op.copy(phase = Phase.UNKNOWN)
    }

    // Pin the receipt before looking it up. Each pass performs at most one read.
    fun reconcile(run: StudioRun, id: String, route: PairRoute, lease: AlbpClient.VerifiedLease): Operation? {
        fun SQLiteDatabase.live() = activeIdentity(run) && run.phase in setOf(LocalPhase.CREATED, LocalPhase.INTERRUPTED, LocalPhase.WAITING_WORKSPACE) &&
            route.peer == run.scope.owner.peer && route.accepts(lease)
        val op = committed {
            if (live()) inventory(run).singleOrNull { it.id == id && it.phase == Phase.UNKNOWN } else null
        } ?: return null
        val next = AlbpClient.inspect(lease, op) ?: return null
        return committed {
            if (!live() || op !in inventory(run)) return@committed null
            execSQL("UPDATE operations SET phase=?,receipt=? WHERE operation=? AND phase='UNKNOWN'",
                arrayOf(next.phase.name, next.receipt, id))
            next
        }
    }

    private fun SQLiteDatabase.pending(task: String, except: String? = null, ownOp: String? = null): Boolean = rows(
        """SELECT 1 FROM unresolved JOIN runs USING(run) WHERE task=? UNION ALL
           SELECT 1 FROM operations JOIN runs USING(run) WHERE task=? AND operation!=? AND phase NOT IN ('COMMITTED','FAILED') UNION ALL
           SELECT 1 FROM events LEFT JOIN hints USING(eid) WHERE task=? AND events.eid!=? AND
           (state IS NULL OR state!='CONSUMED') LIMIT 1""", task, task, ownOp.orEmpty(), task, except.orEmpty(),
    ).use { it.moveToFirst() }

    private fun SQLiteDatabase.activeIdentity(expected: StudioRun): Boolean =
        snapshot(expected.attempt.task) == expected && rows(
            """SELECT 1 FROM tasks t JOIN peers p ON t.source=p.source AND t.gen=p.gen
               WHERE t.task=? AND t.stopped=0 AND t.active_run=?""", expected.attempt.task, expected.attempt.run,
        ).use { it.moveToFirst() }

    fun rememberClose(digest: String, ids: JsonObject) = committed {
        execSQL("INSERT OR IGNORE INTO lab_closed VALUES(?,?,?)",
            arrayOf(digest, ids.text("connection_id"), ids.text("verification_id")))
    }

    fun closedFor(digest: String): Set<String> = committed {
        rows("SELECT connection FROM lab_closed WHERE digest=?", digest).use { c ->
            buildSet { while (c.moveToNext()) add(c.getString(0)) }
        }
    }

    // At most one contiguous self notification may accompany the committed application.
    // It stays unconsumed; every other outstanding event remains a fence.
    private fun SQLiteDatabase.selfHint(task: String, route: PairRoute?): String? {
        if (route == null) return null
        return rows("""SELECT e.eid FROM events e JOIN hints h USING(eid) JOIN marks m
            ON m.source=e.source AND m.gen=e.gen AND m.stream=e.stream
            JOIN operations o ON o.run=e.run AND o.request_id=h.request_id JOIN runs r ON r.run=o.run
            WHERE r.task=? AND e.task=r.task AND e.source=? AND e.gen=? AND e.seq<=m.frontier
            AND e.signal='WORKSPACE_REQUESTED' AND h.state='PENDING' AND h.target=? AND h.pairing=?
            AND (h.expires IS NULL OR h.expires>?) AND o.method='workspace_request' AND o.phase='COMMITTED'
            AND o.receipt IS NOT NULL AND (h.operation='' OR h.operation=o.operation)""",
            task, route.peer.instance, route.peer.generation, route.studio, route.pairing, System.currentTimeMillis())
            .use { if (it.moveToFirst()) it.getString(0) else null }
    }

    // Rebuild provenance under the same SQLite fence as the one-shot claim.
    private fun SQLiteDatabase.approvalProof(run: StudioRun, route: PairRoute): ApprovalProof {
        val task = run.attempt.task
        check(run.phase == LocalPhase.WAITING_WORKSPACE && run.scope.principalType == "WORKER" &&
            activeIdentity(run) && bound(run.scope.owner.conversation) == run && route.peer == run.scope.owner.peer)
        val history = inventory(run)
        val source = history.single { it.revision.change == Change.REQUEST }
        check(source.phase == Phase.COMMITTED && source.receipt != null && source.request != null)
        val decisions = history.filter { it.revision.change == Change.DECIDE }
        check(decisions.size <= 1)
        val decision = decisions.singleOrNull()
        val params = decision?.let { op ->
            check(op.request == source.request && op.phase in setOf(Phase.UNKNOWN, Phase.COMMITTED))
            rows("SELECT params FROM user_decisions JOIN operations USING(operation) WHERE operation=? AND run=?",
                op.id, run.attempt.run).use {
                check(it.moveToFirst())
                val raw = it.getString(0)
                check(PairProof.digest(raw) == op.revision.digest)
                AlbpJson.read(raw.toByteArray()).also { value -> check(value.text("decision_id") == op.decision) }
            }
        }
        val chain = rows("""SELECT run,task_gen,policy_gen,ctx,connection FROM runs JOIN native_runs USING(run)
            JOIN context_proofs USING(run) WHERE task=? ORDER BY task_gen""", task).use { c ->
            buildList {
                while (c.moveToNext()) {
                    check(c.getLong(1) == size + 1L && c.getLong(2) == run.policyGeneration && !c.getString(4).isNullOrBlank())
                    add(ApprovalContext(c.getString(0), AlbpJson.read(c.getString(3).toByteArray()), c.getString(4)))
                }
            }
        }
        check(chain.size.toLong() == run.taskGeneration && chain.last().id == run.attempt.run &&
            chain.map { it.ctx.text("context_id") }.distinct().size == chain.size)
        val moves = history.filter { it.revision.change in setOf(Change.REBIND, Change.RESUME_BINDING) && it.phase == Phase.COMMITTED }.map { op ->
            rows("""SELECT l.params,l.baseline,l.result,l.evidence,l.connection,o.run FROM recovery_log l
                JOIN recovery_edges e ON e.task=l.task AND e.connection=l.connection AND e.token=l.token
                JOIN operations o ON o.operation=l.op AND o.method=l.method
                WHERE l.task=? AND l.op=? AND e.unpublished=0""", task, op.id).use { c ->
                check(c.moveToFirst() && PairProof.digest(c.getString(0)) == op.revision.digest)
                fun json(i: Int) = AlbpJson.read(c.getString(i).toByteArray())
                check(json(3).text("operation_id") == op.id && json(3).text("receipt_id") == op.receipt)
                check(chain.single { it.id == c.getString(5) }.ctx["context_id"] == json(0).obj("next")["context_id"])
                ApprovalMove(op, json(0), json(1), json(2), c.getString(4))
            }
        }
        return rows("""SELECT w.expiry,r.authority FROM operations o JOIN workspace_owner w USING(operation)
            JOIN runs t ON t.run=o.run JOIN recovery r USING(task) WHERE o.operation=? AND o.run=? AND w.effective_run=?
            AND r.prior IS NULL AND r.token IS NULL AND NOT EXISTS
            (SELECT 1 FROM recovery_edges e WHERE e.task=t.task AND e.unpublished!=0)""",
            source.id, chain.first().id, run.attempt.run).use {
            check(it.moveToFirst())
            ApprovalProof(run, route, source, chain, moves, it.getLong(0), AlbpJson.read(it.getString(1).toByteArray()),
                decision, params).also { proof -> proof.verifyPath() }
        }
    }

    fun approval(run: StudioRun, route: PairRoute) = committed { approvalProof(run, route) }

    private fun SQLiteDatabase.clearFor(proof: ApprovalProof): Boolean {
        val task = proof.run.attempt.task
        return stopping.get() == 0 && proof.expiry > System.currentTimeMillis() &&
            !pending(task, selfHint(task, proof.route), proof.decision?.id)
    }

    fun claimApproval(proof: ApprovalProof, args: JsonObject): Operation = committed {
        check(proof.decision == null && approvalProof(proof.run, proof.route) == proof && clearFor(proof))
        val id = UUID.randomUUID().toString()
        val rev = Revision(UUID.randomUUID(), Change.DECIDE, PairProof.digest(args.toString()), proof.source.request)
        val decision = args.text("decision_id")
        check(args.text("request_id") == proof.source.request)
        execSQL("INSERT INTO operations VALUES(?,?,?,'approval.decide',?,?,?,'UNKNOWN',NULL)", arrayOf(
            id, proof.run.attempt.run, rev.ref.toString(), rev.digest, rev.forRequest, decision))
        execSQL("INSERT INTO user_decisions VALUES(?,?)", arrayOf(id, args.toString()))
        Operation(id, rev, rev.forRequest, decision, Phase.UNKNOWN, null)
    }

    // Same operations journal, but only the verified READY owner can consume a source mutation.
    private fun SQLiteDatabase.sourceFence(proof: ApprovalProof, op: Operation?) =
        stopping.get() == 0 && proof.decision?.phase == Phase.COMMITTED &&
            approvalProof(proof.run, proof.route) == proof &&
            !pending(proof.run.attempt.task, selfHint(proof.run.attempt.task, proof.route), op?.id) &&
            (op == null || op.revision.change in setOf(Change.WRITE, Change.EDIT, Change.CHECKPOINT, Change.SUBMIT) && op.phase == Phase.UNKNOWN &&
                op in inventory(proof.run) && rows("SELECT 1 FROM operations WHERE run=? AND operation=?",
                    proof.run.attempt.run, op.id).use { it.moveToFirst() })

    fun sourceCurrent(proof: ApprovalProof, op: Operation?) = committed { sourceFence(proof, op) }

    fun claimSource(proof: ApprovalProof, rev: Revision) = committed {
        check(rev.change in setOf(Change.WRITE, Change.EDIT, Change.CHECKPOINT, Change.SUBMIT) && sourceFence(proof, null))
        val id = UUID.randomUUID().toString()
        check(!rows("SELECT 1 FROM operations WHERE local_ref=? UNION ALL SELECT 1 FROM unresolved WHERE operation=?",
            rev.ref, id).use { it.moveToFirst() })
        execSQL("INSERT INTO operations VALUES(?,?,?,?,?,NULL,NULL,'UNKNOWN',NULL)",
            arrayOf(id, proof.run.attempt.run, rev.ref.toString(), rev.change.wire, rev.digest))
        Operation(id, rev, null, null, Phase.UNKNOWN, null)
    }

    fun noteSource(proof: ApprovalProof, op: Operation, receipt: String, verified: Boolean) = committed {
        check(sourceFence(proof, op) && (op.receipt == null || op.receipt == receipt))
        if (verified) check(op.receipt == receipt)
        execSQL("UPDATE operations SET phase=?,receipt=? WHERE operation=? AND phase='UNKNOWN'",
            arrayOf(if (verified) "COMMITTED" else "UNKNOWN", receipt, op.id))
    }

    fun approvalCurrent(proof: ApprovalProof) = committed {
        approvalProof(proof.run, proof.route) == proof && clearFor(proof)
    }

    fun acknowledgeApproval(proof: ApprovalProof, receipt: String) = committed {
        val op = requireNotNull(proof.decision)
        check(approvalProof(proof.run, proof.route) == proof && (op.receipt == null || op.receipt == receipt))
        execSQL("UPDATE operations SET phase='COMMITTED',receipt=? WHERE operation=? AND phase='UNKNOWN'", arrayOf(receipt, op.id))
    }

    fun effectiveRequest(run: StudioRun, id: String, original: JsonObject, effective: JsonObject) = committed {
        activeIdentity(run) && run.phase == LocalPhase.WAITING_WORKSPACE && rows("""SELECT a.ctx,b.ctx FROM workspace_owner w
            JOIN operations o USING(operation) JOIN context_proofs a ON a.run=o.run
            JOIN context_proofs b ON b.run=w.effective_run WHERE w.effective_run=? AND o.request_id=?
            AND o.phase='COMMITTED' AND w.expiry>?""", run.attempt.run, id, System.currentTimeMillis()).use {
            it.moveToFirst() && AlbpJson.read(it.getString(0).toByteArray()) == original &&
                AlbpJson.read(it.getString(1).toByteArray()) == effective
        }
    }

    // A short SQLite CAS, never a database transaction spanning Binder. Old phases cannot win again.
    fun controlled(expected: StudioRun, source: RecoverySource, connection: String,
                   authorized: () -> Boolean, labReady: () -> Boolean,
                   publish: (() -> Boolean) -> Boolean, methods: Set<String>, route: PairRoute? = null, rpc: RecoveryRpc): StudioRun? {
        val task = expected.attempt.task
        val token = UUID.randomUUID().toString()
        val won = committed {
            // No scoped automatic grant exists. A lease or manual click cannot substitute for it.
            if (source != RecoverySource.MANUAL || connection.isBlank() || stopping.get() != 0) return@committed null
            val candidate = BindingRecovery.claim(expected, snapshot(task), !activeIdentity(expected) || !authorized())
                ?: return@committed null
            execSQL("INSERT OR IGNORE INTO recovery(task) VALUES(?)", arrayOf(task))
            val prior = rows("SELECT prior,token FROM recovery WHERE task=?", task).use {
                check(it.moveToFirst())
                if (!it.isNull(1)) return@committed null
                it.getString(0)
            }
            if (expected.phase == LocalPhase.WAITING_WORKSPACE && (route == null || route.peer != expected.scope.owner.peer ||
                    prior != null || inventory(expected).none { it.revision.change == Change.REQUEST && it.phase == Phase.COMMITTED }))
                return@committed null
            if (pending(task, selfHint(task, route), prior)) return@committed null
            if (rows("SELECT 1 FROM recovery_edges WHERE task=? AND (connection=? OR unpublished=1)", task, connection)
                    .use { it.moveToFirst() }) return@committed null
            execSQL("INSERT INTO recovery_edges(task,connection,token) VALUES(?,?,?)", arrayOf(task, connection, token))
            execSQL("UPDATE recovery SET token=? WHERE task=?", arrayOf(token, task))
            execSQL("UPDATE native_tasks SET phase=? WHERE task=?", arrayOf(candidate.phase.name, task))
            candidate
        } ?: return null
        val journal = RecoveryJournal(won, source, token, connection, authorized, labReady, publish, methods, route,
            expected.phase == LocalPhase.WAITING_WORKSPACE)
        return try {
            BindingRecovery(journal, rpc).execute()
        } finally {
            journal.release()
        }
    }

    private inner class RecoveryJournal(
        override var run: StudioRun, val source: RecoverySource, override val claim: String,
        override val connection: String, val authorized: () -> Boolean, val labReady: () -> Boolean,
        val publish: (() -> Boolean) -> Boolean, override val methods: Set<String>,
        val route: PairRoute?, override val waiting: Boolean,
        override var expires: Long = Long.MAX_VALUE,
    ) : BindingRecovery.Store {
        private val task = run.attempt.task
        private fun SQLiteDatabase.owns() = activeIdentity(run) &&
            rows("SELECT 1 FROM recovery WHERE task=? AND token=?", task, claim).use { it.moveToFirst() }
        private fun SQLiteDatabase.safe(): Boolean {
            if (!owns() || stopping.get() != 0 || !authorized() || System.currentTimeMillis() >= expires) return false
            val op = rows("SELECT prior FROM recovery WHERE task=?", task).use { it.moveToFirst(); it.getString(0) }
            return !pending(task, selfHint(task, route), op)
        }
        private var verifiedOrigin: BindingRecovery.Origin? = null
        override fun origin(id: String): BindingRecovery.Origin? = committed {
            val pair = route ?: return@committed null
            check(safe())
            val op = inventory(run).singleOrNull { it.revision.change == Change.REQUEST } ?: return@committed null
            if (op.request != id || op.phase != Phase.COMMITTED || op.receipt == null) return@committed null
            rows("""SELECT o.run,n.task_gen,c.ctx,w.expiry,e.ctx,r.authority FROM operations o
                JOIN native_runs n USING(run) JOIN context_proofs c USING(run) JOIN runs t USING(run)
                JOIN recovery r USING(task) LEFT JOIN workspace_owner w USING(operation)
                LEFT JOIN context_proofs e ON e.run=coalesce(w.effective_run,o.run)
                WHERE o.operation=? AND n.policy_gen=? AND t.task=? AND c.connection IS NOT NULL""",
                op.id, run.policyGeneration, task).use { cur ->
                if (!cur.moveToFirst() || cur.isNull(4) || cur.isNull(5)) return@use null
                fun json(i: Int) = AlbpJson.read(cur.getString(i).toByteArray())
                val pinned = json(5)
                if (pinned["owner"] != json(4) || pinned.getValue("pending").jsonArray.isEmpty()) return@use null
                val original = run.copy(attempt = Attempt(task, cur.getString(0)), taskGeneration = cur.getLong(1))
                BindingRecovery.Origin(original, json(2), pair, op.id, op.receipt, op.revision.digest,
                    if (cur.isNull(3)) null else cur.getLong(3)).also { verifiedOrigin = it }
            }
        }
        override fun live() = committed { safe() }
        override fun labFenceReady() = live() && labReady()
        override val prior: Intent? get() = committed {
            check(safe())
            rows("""SELECT op,method,params,baseline,connection FROM recovery JOIN recovery_log USING(task)
                WHERE task=? AND op=prior AND result IS NULL""", task).use { c ->
                if (!c.moveToFirst()) {
                    check(rows("SELECT 1 FROM recovery WHERE task=? AND prior IS NULL", task).use { it.moveToFirst() })
                    null
                } else {
                    val intent = Intent(c.getString(0), c.getString(1), AlbpJson.read(c.getString(2).toByteArray()),
                        AlbpJson.read(c.getString(3).toByteArray()), c.getString(4))
                    if (!rows("""SELECT 1 FROM operations o JOIN recovery_log l ON l.op=o.operation
                        JOIN recovery_edges e ON e.task=l.task AND e.token=l.token AND e.connection=l.connection
                        WHERE l.task=? AND o.operation=? AND o.method=l.method AND o.run=? AND o.digest=?
                        AND o.phase='UNKNOWN' AND o.receipt IS NULL AND l.token!=?
                        AND (l.method!='context.resume_binding' OR l.token=?)""", task, intent.id, run.attempt.run,
                        PairProof.digest(c.getString(2)), claim, intent.params["claim_id"]?.jsonPrimitive?.content.orEmpty())
                        .use { it.moveToFirst() }) throw BindingRecovery.Offline()
                    intent
                }
            }
        }
        override fun pinned(binding: JsonObject) = committed {
            rows("SELECT authority FROM recovery WHERE task=?", task).use { c ->
                check(c.moveToFirst())
                if (c.isNull(0)) {
                    // Upgrade without a migration journal: only an unambiguous single owner.
                    binding["owner"] == binding["latest"] && binding.text("state") == "BOUND"
                } else {
                    val old = AlbpJson.read(c.getString(0).toByteArray())
                    if (old.getValue("grants").jsonArray.isEmpty() && old.getValue("pending").jsonArray.isNotEmpty())
                        return@use JsonObject(old - "unresolved_operation_id") == JsonObject(binding - "unresolved_operation_id")
                    // First resource association must independently prove a unique owner (verified below by BindingRecovery).
                    if (old.text("state") == "EMPTY") {
                        old == binding || binding.text("state") == "BOUND" && binding["owner"] == old["latest"] &&
                            binding["latest"] == old["latest"] && binding["latest_task_generation"] == old["latest_task_generation"]
                    } else old["owner"] == binding["owner"] && old["latest"] == binding["latest"] &&
                        old["unbound_attempts"] == binding["unbound_attempts"] &&
                        (old.number("binding_generation") < binding.number("binding_generation") ||
                            (old["binding_generation"] == binding["binding_generation"] && old["grants"] == binding["grants"] &&
                                old["pending"] == binding["pending"]))
                }
            }
        }
        override fun registration(identity: JsonObject, ctx: JsonObject): String? = committed {
            rows("""SELECT ctx,connection FROM context_proofs JOIN native_runs USING(run) JOIN runs USING(run)
                WHERE task=? AND run=? AND task_gen=? AND policy_gen=?""", task, identity.text("run_id"),
                identity.number("task_generation"), run.policyGeneration).use { c ->
                if (c.moveToFirst() && !c.isNull(1) && AlbpJson.read(c.getString(0).toByteArray()) == ctx)
                    c.getString(1) else null
            }
        }
        override fun record(intent: Intent) = committed {
            check(safe())
            val op = intent.id
            // Pin legacy expiry on the first fully verified write, never from a notification.
            verifiedOrigin?.let { src ->
                if (src.until == null) {
                    check(expires < Long.MAX_VALUE)
                    execSQL("INSERT OR IGNORE INTO workspace_owner VALUES(?,?,?)", arrayOf<Any>(src.operation, src.run.attempt.run, expires))
                }
            }
            execSQL("INSERT INTO recovery_log VALUES(?,?,?,?,?,?,?,NULL,NULL)", arrayOf(op, task, claim,
                connection, intent.method, intent.params.toString(), intent.before.toString()))
            if (intent.method != "context.resolve_rebind") {
                check(rows("SELECT 1 FROM recovery WHERE task=? AND prior IS NULL", task).use { it.moveToFirst() })
                execSQL("INSERT INTO operations VALUES(?,?,?,?,?,NULL,NULL,'UNKNOWN',NULL)", arrayOf(op,
                    run.attempt.run, UUID.randomUUID().toString(), intent.method, PairProof.digest(intent.params.toString())))
                execSQL("UPDATE recovery SET prior=?,authority=? WHERE task=?", arrayOf(op, intent.before.toString(), task))
            }
        }
        override fun confirm(intent: Intent, binding: JsonObject, receipt: JsonObject?) {
            val next = committed {
                check(safe())
                execSQL("UPDATE recovery_log SET result=?,evidence=? WHERE task=? AND op=? AND result IS NULL",
                    arrayOf(binding.toString(), receipt?.toString(), task, intent.id))
                if (intent.method == "context.resolve_rebind") {
                    val outcome = requireNotNull(receipt).text("outcome")
                    if (outcome in setOf("UNKNOWN", "ABORTED")) {
                        if (outcome == "ABORTED") execSQL("UPDATE operations SET phase='FAILED' WHERE operation=?",
                            arrayOf(intent.params.text("prior_operation_id")))
                        execSQL("UPDATE native_tasks SET phase='BLOCKED' WHERE task=?", arrayOf(task))
                    }
                    return@committed run
                }
                check(rows("SELECT 1 FROM recovery WHERE task=? AND prior=?", task, intent.id).use { it.moveToFirst() })
                execSQL("UPDATE operations SET phase='COMMITTED',receipt=? WHERE operation=?",
                    arrayOf(receipt?.text("receipt_id"), intent.id))
                execSQL("UPDATE recovery SET prior=NULL,authority=? WHERE task=?", arrayOf(binding.toString(), task))
                if (intent.method == "context.register") {
                    val id = intent.params.text("run_id")
                    check(intent.params.number("task_generation") == run.taskGeneration + 1)
                    execSQL("INSERT INTO runs VALUES(?,?)", arrayOf(task, id))
                    execSQL("UPDATE tasks SET active_run=? WHERE task=?", arrayOf(id, task))
                    execSQL("UPDATE native_tasks SET task_gen=task_gen+1 WHERE task=?", arrayOf(task))
                    execSQL("INSERT INTO native_runs SELECT ?,task_gen,policy_gen,? FROM native_tasks WHERE task=?",
                        arrayOf(id, source.name, task))
                    execSQL("INSERT INTO context_proofs VALUES(?,?,?)", arrayOf(id, binding.obj("latest").toString(), intent.connection))
                } else {
                    execSQL("UPDATE context_proofs SET ctx=?,connection=? WHERE run=?",
                        arrayOf(binding.obj("owner").toString(), intent.connection, run.attempt.run))
                    if (binding.getValue("grants").jsonArray.isEmpty()) {
                        val src = checkNotNull(verifiedOrigin)
                        check(expires < Long.MAX_VALUE && expires > System.currentTimeMillis())
                        execSQL("INSERT OR REPLACE INTO workspace_owner VALUES(?,?,?)", arrayOf<Any>(src.operation, run.attempt.run, expires))
                    }
                    // A crash before publication must not turn success into a second migration.
                    // Reconciled history is not a new publication on this lease.
                    if (intent.connection == connection) {
                        execSQL("UPDATE recovery_edges SET unpublished=1 WHERE token=?", arrayOf(claim))
                    }
                }
                checkNotNull(snapshot(task))
            }
            run = next
        }
        override fun finish(phase: LocalPhase): StudioRun? {
            if (phase !in setOf(LocalPhase.CREATED, LocalPhase.REGISTERED, LocalPhase.WAITING_WORKSPACE)) return complete(phase)
            var result: StudioRun? = null
            if (!publish { result = complete(phase); result != null }) return null
            return result
        }
        private fun complete(phase: LocalPhase): StudioRun? = committed {
            if (!owns()) return@committed null
            if (phase in setOf(LocalPhase.CREATED, LocalPhase.REGISTERED, LocalPhase.WAITING_WORKSPACE)) {
                if (!safe()) return@committed null
                check(rows("SELECT 1 FROM recovery WHERE task=? AND prior IS NULL AND authority IS NOT NULL", task)
                    .use { it.moveToFirst() })
            }
            execSQL("UPDATE native_tasks SET phase=? WHERE task=?", arrayOf(phase.name, task))
            if (phase in setOf(LocalPhase.CREATED, LocalPhase.REGISTERED, LocalPhase.WAITING_WORKSPACE)) {
                execSQL("UPDATE recovery_edges SET unpublished=0 WHERE token=?", arrayOf(claim))
                check(authorized() && stopping.get() == 0 && System.currentTimeMillis() < expires)
                snapshot(task)
            } else null
        }
        fun release() = committed {
            if (owns()) execSQL("UPDATE native_tasks SET phase='CHECKING' WHERE task=?", arrayOf(task))
            execSQL("UPDATE recovery SET token=NULL WHERE task=? AND token=?", arrayOf(task, claim))
        }
    }

    // Legacy callers may only reduce rights, never allocate a successor.
    @Suppress("UNUSED_PARAMETER")
    fun recover(expected: StudioRun, live: StudioScope, source: RecoverySource): StudioRun? = committed {
        if (expected.phase in setOf(LocalPhase.INTERRUPTED, LocalPhase.READY_TO_RESUME) && activeIdentity(expected) &&
            expected.scope.copy(policy = live.policy) == live && expected.scope.policy != live.policy) {
            fenceOperations(expected.attempt.task)
            execSQL("UPDATE native_tasks SET policy=?,policy_gen=policy_gen+1,phase='PAUSED' WHERE task=?",
                arrayOf(live.policy, expected.attempt.task))
        }
        null
    }

    // Stop targets logical tasks, not a potentially stale run. Include descendants.
    fun stopTree(conversation: UUID) = committed {
        val ids = rows("""SELECT task FROM tasks JOIN native_tasks USING(task)
            WHERE stopped=0 AND (conversation=? OR parent=? OR root=?)""", conversation, conversation, conversation)
            .use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
        for (task in ids) {
            fenceOperations(task)
            execSQL("UPDATE tasks SET stopped=1 WHERE task=?", arrayOf(task))
            execSQL("UPDATE native_tasks SET phase='CANCELLED',task_gen=CASE WHEN task_gen=0 THEN 0 ELSE task_gen+1 END WHERE task=?", arrayOf(task))
        }
    }

    private val projection = """SELECT e.task,e.run,e.stream,e.seq,e.wire_id,e.signal,e.digest,
        h.target,h.pairing,h.correlation,h.created,h.expires,h.operation,h.receipt,h.state,h.token,
        t.conversation,t.agent,e.source,e.gen,h.request_id FROM events e JOIN tasks t ON t.task=e.task
        LEFT JOIN hints h ON h.eid=e.eid"""

    private fun Cursor.uuid(i: Int): UUID = UUID.fromString(getString(i))

    private fun Cursor.envelope() = Envelope(
        Attempt(getString(0), getString(1)),
        getString(2), getLong(3), getString(4),
        Signal.valueOf(getString(5)), getString(6),
        if (isNull(7)) null else OperationHint(getString(7), getString(8), getString(9), getLong(10),
            if (isNull(11)) null else getLong(11),
            getString(12).ifEmpty { null }, getString(13), getString(20)),
    )

    private fun SQLiteDatabase.mark(peer: Peer, stream: String): Watermark = rows(
        "SELECT frontier,highest FROM marks WHERE source=? AND gen=? AND stream=?",
        peer.instance, peer.generation, stream,
    ).use { if (it.moveToFirst()) Watermark(it.getLong(0), it.getLong(1)) else Watermark(0, 0) }

    fun receive(owner: Owner, event: Envelope): Receipt = committed {
        val hint = event.hint ?: return@committed Receipt.Invalid
        if (!event.recoverable()) return@committed Receipt.Invalid
        if (current(owner, event.attempt) == null) return@committed Receipt.Unbound
        catalogEpoch.incrementAndGet()
        val peer = owner.peer
        val source = peer.instance.toString()
        val gen = peer.generation
        val stream = event.stream.toString()
        val hits = rows(
            """$projection WHERE (e.source=? AND e.wire_id=?) OR (e.source=? AND e.gen=? AND e.stream=? AND e.seq=?)""",
            source, event.eventId, source, gen, stream, event.sequence,
        ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.envelope()) } }
        // Task identity is globally unique and fixes peer and generation immutably.
        val match = classify(event, hits)
        if (match == Match.COLLISION) return@committed Receipt.Conflict
        var mark = mark(peer, event.stream)
        if (match == Match.NEW) {
            val key = "$source:${event.eventId}"
            execSQL("INSERT INTO events VALUES(?,?,?,?,?,?,?,?,?,?)",
                arrayOf<Any>(source, gen, stream, event.sequence, key,
                    event.attempt.task.toString(), event.attempt.run.toString(), event.signal.name, event.digest, event.eventId))
            val values = android.content.ContentValues().apply {
                put("eid", key)
                put("target", hint.target.toString())
                put("pairing", hint.pairing.toString())
                put("correlation", hint.correlation.toString())
                put("created", hint.createdAt)
                hint.expiresAt?.let { put("expires", it) }
                // v2 operation is NOT NULL; empty is outside the ID alphabet.
                put("operation", hint.operation.orEmpty())
                hint.request?.let { put("request_id", it) }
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
        val stored = requireNotNull(item(peer, event.eventId))
        check(stored.owner == owner && stored.event == event && mark(peer, event.stream) == mark)
        Receipt.Ack(peer, event.stream, event.eventId, match == Match.REPLAY,
            mark.through, mark.firstMissing, stored.delivery)
    }

    // Marks are peer/generation scoped, but do not encode pairing or target.
    // Check the durable rows, including consumed items and buffered successors.
    fun trustedPrefix(route: AlbpRoute): Long? = committed {
        val peer = route.peer
        if (route.tasks.none { (attempt, task) ->
                task.owner.peer == peer && current(task.owner, attempt) == true
            }) return@committed null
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
    fun watermark(owner: Owner, attempt: Attempt, stream: String): Watermark? = committed {
        if (current(owner, attempt) == null) null else mark(owner.peer, stream)
    }

    // A snapshot, not an execution grant. Recheck lifecycle even for previously READY events.
    fun inspect(owner: Owner, attempt: Attempt, stream: String, sequence: Long): Pair<Envelope, Delivery>? = committed {
        rows("""$projection WHERE e.source=? AND e.gen=? AND e.stream=? AND e.seq=? AND e.task=? AND e.run=?""",
            owner.peer.instance, owner.peer.generation, stream, sequence, attempt.task, attempt.run,
        ).use { cursor ->
            if (!cursor.moveToFirst()) null else readItem(cursor).takeIf { it.owner == owner }?.let {
                it.event to it.delivery
            }
        }
    }

    private fun SQLiteDatabase.readItem(c: Cursor): InboxItem {
        val owner = Owner(c.uuid(16), c.uuid(17), Peer(c.getString(18), c.getLong(19)))
        val event = c.envelope()
        val state = if (c.isNull(14)) Handling.LEGACY else Handling.valueOf(c.getString(14))
        val eligible = state == Handling.PENDING && event.recoverable() &&
            (event.hint?.expiresAt ?: Long.MAX_VALUE) > System.currentTimeMillis() &&
            current(owner, event.attempt) == true
        return InboxItem(owner, event, state, mark(owner.peer, event.stream).delivery(event.sequence, eligible))
    }

    private fun SQLiteDatabase.item(peer: Peer, id: String): InboxItem? =
        rows("$projection WHERE e.source=? AND e.wire_id=?", peer.instance, id).use {
        if (it.moveToFirst()) readItem(it) else null
    }

    // Trusted local inventory, including gaps and reconciliation-only evidence. No caller-supplied IDs.
    fun outstanding(): List<InboxItem> = committed {
        rows("""$projection WHERE h.state IS NULL OR h.state <> 'CONSUMED'
            ORDER BY e.source,e.gen,e.stream,e.seq""").use { c ->
            buildList { while (c.moveToNext()) add(readItem(c)) }
        }
    }

    // Internal only: never send identifiers or ownership data to Compose.
    data class Evidence(
        val run: StudioRun?, val stopped: Boolean, val stale: Boolean,
        val kind: String, val state: String, val target: String?, val pairing: String?, val expires: Long?,
        val key: String, val request: String?, val receipt: String?,
    )

    // Independent budgets prevent a large event backlog from hiding journal blockers.
    fun review(limit: Int = 24, includeRecovery: Boolean = false): Pair<List<Evidence>, Boolean> = committed {
        require(limit in 1..64)
        val result = mutableListOf<Evidence>()
        var more = false
        fun collect(source: String) {
            rows("""SELECT q.*,t.stopped,t.active_run,p.gen,t.gen,t.source FROM ($source) q
                JOIN tasks t ON t.task=q.task JOIN peers p ON p.source=t.source LIMIT ${limit + 1}""").use { c ->
                var count = 0
                while (c.moveToNext()) {
                    if (++count > limit) { more = true; break }
                    val run = snapshot(c.getString(0))
                    val stale = c.getString(1) != c.getString(13) || c.getLong(14) != c.getLong(15) ||
                        (!c.isNull(7) && (c.getString(7) != c.getString(16) || c.getLong(8) != c.getLong(15)))
                    result += Evidence(run, c.getInt(12) != 0, stale, c.getString(2), c.getString(3),
                        c.getString(4), c.getString(5), if (c.isNull(6)) null else c.getLong(6),
                        c.getString(9), c.getString(10), c.getString(11))
                }
            }
        }
        // Project the original notification onto its verified successor for read-only review.
        // The immutable event and the operation still belong to the submitting run.
        collect("""SELECT e.task AS task,coalesce(w.effective_run,e.run),e.signal,
            CASE WHEN h.state IS NULL THEN 'LEGACY'
                 WHEN h.state='PENDING' AND e.seq>coalesce(m.frontier,0) THEN 'HELD' ELSE h.state END,
            h.target,h.pairing,h.expires,e.source,e.gen,e.eid,h.request_id,h.receipt FROM events e LEFT JOIN hints h USING(eid)
            LEFT JOIN operations o ON e.signal='WORKSPACE_REQUESTED' AND o.run=e.run AND o.request_id=h.request_id
                AND o.method='workspace_request' AND o.phase='COMMITTED'
            LEFT JOIN workspace_owner w ON w.operation=o.operation AND w.effective_run IN (SELECT run FROM runs WHERE task=e.task)
            LEFT JOIN marks m ON m.source=e.source AND m.gen=e.gen AND m.stream=e.stream
            WHERE h.state IS NULL OR h.state!='CONSUMED' ORDER BY e.rowid DESC LIMIT ${limit + 1}""")
        collect("""SELECT r.task AS task,o.run,'OP',o.phase,NULL,NULL,NULL,NULL,NULL,o.operation,o.request_id,o.receipt
            FROM operations o JOIN runs r USING(run) WHERE o.phase NOT IN ('COMMITTED','FAILED')
            ORDER BY o.rowid DESC LIMIT ${limit + 1}""")
        collect("""SELECT r.task AS task,u.run,'OLD','UNKNOWN',NULL,NULL,NULL,NULL,NULL,u.operation,NULL,NULL
            FROM unresolved u JOIN runs r USING(run) ORDER BY u.rowid DESC LIMIT ${limit + 1}""")
        if (includeRecovery) collect("""SELECT t.task AS task,t.active_run,'RECOVERY',n.phase,NULL,NULL,NULL,NULL,NULL,
            t.task,r.prior,NULL FROM native_tasks n JOIN tasks t USING(task) LEFT JOIN recovery r USING(task)
            WHERE t.stopped=0 AND n.phase IN ('INTERRUPTED','READY_TO_RESUME','CHECKING','BLOCKED','WAITING_WORKSPACE')
            ORDER BY n.rowid DESC LIMIT ${limit + 1}""")
        result.toList() to more
    }

    fun claim(owner: Owner, id: String): InboxClaim? = committed {
        val row = item(owner.peer, id) ?: return@committed null
        if (row.owner != owner || row.delivery != Delivery.READY) return@committed null
        val token = UUID.randomUUID()
        execSQL("UPDATE hints SET state='CLAIMED',token=? WHERE eid=(SELECT eid FROM events WHERE source=? AND wire_id=?) AND state='PENDING'",
            arrayOf(token.toString(), owner.peer.instance, id))
        InboxClaim(row.copy(handling = Handling.CLAIMED, delivery = Delivery.EVIDENCE_ONLY), token)
    }

    // Local bookkeeping only. Failure and uncertainty require reconciliation, never automatic replay.
    fun finish(claim: InboxClaim, consumed: Boolean): Boolean = committed {
        val id = claim.item.event.eventId
        val row = item(claim.item.owner.peer, id) ?: return@committed false
        if (row != claim.item || row.handling != Handling.CLAIMED) return@committed false
        val state = when {
            current(row.owner, row.event.attempt) != true ||
                (row.event.hint?.expiresAt ?: Long.MAX_VALUE) <= System.currentTimeMillis() -> Handling.UNKNOWN
            consumed -> Handling.CONSUMED
            else -> Handling.FAILED
        }
        compileStatement("UPDATE hints SET state=?,token=NULL WHERE eid=(SELECT eid FROM events WHERE source=? AND wire_id=?) AND state='CLAIMED' AND token=?").use {
            it.bindString(1, state.name)
            it.bindString(2, row.owner.peer.instance)
            it.bindString(3, id)
            it.bindString(4, claim.token.toString())
            it.executeUpdateDelete() == 1 && state != Handling.UNKNOWN
        }
    }
}
