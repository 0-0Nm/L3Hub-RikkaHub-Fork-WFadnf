package me.rerere.rikkahub.data.agentlab

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.serialization.json.*
import java.io.File
import java.util.UUID
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AlbpInboxTest {
    private fun id() = UUID.randomUUID().toString()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val databaseId = UUID.randomUUID()
    private val owner = Owner(UUID.randomUUID(), UUID.randomUUID(), Peer(id(), 1))
    private val attempt = Attempt(id(), id())
    private val first = Envelope(attempt, id(), 1, id(), Signal.RESULT_OFFERED, "a".repeat(64),
        OperationHint(id(), id(), id(), 1, null, id(), id()))
    private val second = first.copy(sequence = 2, eventId = id())
    private var inbox = AlbpInbox(context, databaseId).apply {
        installLocalGeneration(owner.peer)
        start(owner, attempt)
    }

    private val scope = StudioScope(owner, listOf(UUID.randomUUID()), id(), id())

    @Test fun reviewIsBoundedRedactedAndDoesNotClaimOrInterrupt() {
        assertTrue(inbox.review().first.isEmpty())
        val run = inbox.register(scope)
        val route = PairRoute(owner.peer, id(), id())
        val op = inbox.prepareOperation(run, AlbpInbox.Revision(UUID.randomUUID(), AlbpInbox.Change.WRITE, "b".repeat(64)))
        val hint = OperationHint(route.studio, route.pairing, id(), 1, null, null, null, id())
        val event = first.copy(attempt = run.attempt, signal = Signal.WORKSPACE_REQUESTED, hint = hint)
        inbox.receive(owner, event)
        inbox.receive(owner, event.copy(eventId = id(), sequence = 3))
        val (rows, more) = inbox.review(1)
        assertTrue(more)
        assertEquals(2, rows.size)
        assertEquals(run, inbox.lookup(run.attempt.task))
        assertEquals(op, inbox.operations(run).single())
        val request = rows.first()
        assertTrue(LocalReview.describe(request, scope, route, 2).contains("缺口"))
        assertTrue(LocalReview.describe(request, scope, route.copy(pairing = id()), 2).contains("失效"))
        assertTrue(LocalReview.describe(request, scope.copy(policy = id()), route, 2).contains("失效"))
        assertTrue(LocalReview.describe(request.copy(expires = 2), scope, route, 2).contains("过期"))
        assertFalse(LocalReview.describe(rows.last(), scope, route, 2).contains(op.id))
        reopen()
        val reopened = inbox.review().first.single { it.kind == "OP" }
        assertEquals(op.id, reopened.key)
        assertEquals("UNKNOWN", reopened.state)
        assertTrue(LocalReview.describe(reopened, scope, route, 2).contains("结果未知"))
        assertNull(inbox.takeOnce(requireNotNull(reopened.run), op.revision))
        inbox.stopTree(owner.conversation)
        assertTrue(inbox.review().first.all { LocalReview.describe(it, null, null, 2).contains("已停止") })
    }

    @Test fun manualRequestChecksOnlySelfAndNeverConsumes() = exerciseReview(null)
    @Test fun explicitApprovalLostResponseIsNeverReplayed() = exerciseReview(true)
    @Test fun explicitRejectionHasNoRights() = exerciseReview(false)

    private fun exerciseReview(approve: Boolean?) {
        val run = inbox.register(scope)
        val route = PairRoute(owner.peer, id(), id())
        val requestId = id()
        val hint = OperationHint(route.studio, route.pairing, id(), 1, null, null, null, requestId)
        val event = first.copy(attempt = run.attempt, signal = Signal.WORKSPACE_REQUESTED, hint = hint)
        assertTrue(inbox.receive(owner, event) is Receipt.Ack)
        val row = inbox.review().first.single()
        val target = LocalReview.Target(row, scope, route)
        val calls = mutableListOf<String>()
        var mode = "ok"
        fun ctx(gen: Int) = buildJsonObject { put("context_id", "ctx"); put("context_generation", gen) }
        val bridge = object : lab.agent.bridge.v1.IAlbpBridge {
            override fun asBinder(): android.os.IBinder = error("local only")
            override fun exchange(request: ByteArray): ByteArray {
                val q = AlbpWire.request(request)
                val method = q.text("method")
                calls.add(method)
                if (method == "approval.decide") {
                    val op = inbox.operations(run).single()
                    val p = q.obj("params")
                    check(op.phase == AlbpInbox.Phase.UNKNOWN && op.id == q.text("operation_id"))
                    check(op.decision == p.text("decision_id") && op.id != op.decision && op.request == requestId)
                    check(p.text("authority") == "USER" && p.obj("beneficiary") == ctx(1) && p.number("request_version") == 1L)
                    check(p["allow_rebind"] == JsonPrimitive(false))
                    if (approve == true) {
                        check(p.text("decision") == "APPROVE" && p.number("valid_until") in 1L..(System.currentTimeMillis() + 60000L))
                        check(p["allowed_operations"] == buildJsonArray { add("lab_read") })
                    } else {
                        check(p.text("decision") == "REJECT" && p.number("valid_until") == 0L)
                        check(p.getValue("allowed_operations").jsonArray.isEmpty())
                    }
                    calls.add("verified")
                    return byteArrayOf()
                }
                check("operation_id" !in q)
                if (mode == "lost") return byteArrayOf()
                return AlbpWire.encodeResponse(q, buildJsonObject {
                    put("protocol_version", "ALBP/1"); put("profile", AlbpSchema.PROFILE)
                    put("rpc_id", q.text("rpc_id")); put("ok", true)
                    putJsonObject("result") {
                        if (method == "bridge.capabilities") {
                            putJsonArray("methods") { add("approval.decide") }
                            putJsonArray("capabilities") { add("source.read") }
                            putJsonArray("tools") { if (mode != "unsupported") add("lab_read") }
                            putJsonArray("event_types") {}
                        } else if (method == "request.status") {
                            put("request_id", requestId); put("request_version", if (mode == "changed") 2 else 1)
                            put("requester", ctx(1)); put("beneficiary", ctx(if (mode == "other") 2 else 1))
                            if (mode == "moved") put("effective_beneficiary", ctx(2))
                            put("state", "PENDING"); put("expires_at", if (mode == "expired") 1L else 9007199254740991L)
                            putJsonObject("intent") {
                                put("workspace_type", "TEXT"); put("reason", "private")
                                putJsonArray("requested_capabilities") { add("source.read") }
                                putJsonArray("requested_operations") { add("lab_read") }
                                put("duration_ms", 60000); put("allow_rebind", false)
                            }
                        } else {
                            check(method == "context.status")
                            put("ctx", ctx(if (mode == "generation") 2 else 1)); put("state", "REGISTERED")
                            putJsonArray("grant_ids") {}
                            putJsonArray("request_ids") { if (mode != "missing") add(requestId) }
                            putJsonObject("identity") {
                                put("assistant_id", owner.agent.toString()); put("principal_type", "WORKER")
                                put("conversation_id", if (mode == "chat") id() else owner.conversation.toString())
                                put("parent_conversation_id", scope.parent.toString())
                                put("task_id", if (mode == "task") id() else run.attempt.task)
                                put("run_id", run.attempt.run); put("task_generation", 1); put("policy_generation", 1)
                            }
                        }
                    }
                })
            }
        }
        val lease = object : AlbpClient.ReviewLease {
            override fun online() = mode != "offline"
            override fun permits(run: StudioRun, record: JsonObject) = mode != "denied"
            override val profile = AlbpSchema.PROFILE
            override val studio = route.studio
            override val lab = route.peer.instance
            override val generation = route.peer.generation
            override val pairing = route.pairing
            override fun authorizedBridge(method: String, params: JsonObject, operation: String?) = bridge
        }
        kotlinx.coroutines.runBlocking {
            if (approve != null) {
                suspend fun inspect(): LocalReview.Offer? {
                    var offer: LocalReview.Offer? = null
                    LocalReview.verify(inbox, target, lease, onOffer = { offer = it }) { true }
                    return offer
                }
                for (case in listOf("offline", "denied", "other", "moved", "task", "missing", "unsupported")) {
                    mode = case
                    assertNull(inspect())
                    if (case == "offline") assertTrue(calls.isEmpty())
                }
                mode = "ok"
                val offer = requireNotNull(inspect())
                for (case in listOf("changed", "unsupported", "offline", "denied", "moved", "task")) {
                    mode = case
                    LocalReview.commit(inbox, target, lease, offer, approve) { true }
                }
                assertTrue(inbox.operations(run).isEmpty())
                mode = "ok"
                repeat(2) { LocalReview.commit(inbox, target, lease, offer, approve) { true } }
                assertEquals(1, calls.count { it == "approval.decide" })
                assertEquals(1, calls.count { it == "verified" })
                assertNull(inspect())
                val op = inbox.operations(run).single()
                reopen()
                assertEquals(op, inbox.operations(requireNotNull(inbox.lookup(run.attempt.task))).single())
                return@runBlocking
            }
            assertTrue(LocalReview.verify(inbox, target.copy(row = row.copy(expires = 1L)), lease) { true }.contains("过期"))
            assertTrue(calls.isEmpty())
            for (case in listOf("lost", "expired", "other", "moved", "chat", "task", "generation", "missing", "ok")) {
                mode = case
                calls.clear()
                val result = LocalReview.verify(inbox, target, lease) { true }
                assertEquals(case, case == "ok", result.contains("对端已核实"))
                assertFalse(result.contains("private"))
                val expected = if (case in setOf("lost", "expired", "other", "moved")) listOf("request.status")
                    else listOf("request.status", "context.status")
                assertEquals(case, expected, calls)
                assertEquals(row, inbox.review().first.single())
            }
            mode = "task"
            LocalReview.verify(inbox, target, lease, park = true) { true }
            assertEquals(run, inbox.boundTask(owner.conversation))
            mode = "ok"
            LocalReview.verify(inbox, target, lease, park = true) { true }
            val waiting = run.copy(phase = LocalPhase.WAITING_WORKSPACE)
            assertEquals(waiting, inbox.boundTask(owner.conversation))
            reopen()
            assertEquals(waiting, inbox.boundTask(owner.conversation))
            assertNull(inbox.recover(waiting, scope, RecoverySource.AUTOMATIC))
            inbox.stopTree(owner.conversation)
            assertNull(inbox.boundTask(owner.conversation))
            LocalReview.verify(inbox, target, lease, park = true) { true }
            assertEquals(LocalPhase.CANCELLED, inbox.lookup(run.attempt.task)?.phase)
        }
    }

    @Test fun restartAndConcurrentRecoveryHaveOneWinnerThenParentStopWins() {
        val initial = inbox.register(scope)
        assertNull(inbox.lookup(attempt.task))
        reopen()
        val old = requireNotNull(inbox.lookup(initial.attempt.task))
        assertEquals(initial.copy(phase = LocalPhase.INTERRUPTED), old)
        assertNull(inbox.recover(old, scope.copy(ancestors = emptyList()), RecoverySource.MANUAL))
        val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            val gate = java.util.concurrent.CyclicBarrier(2)
            val candidates = RecoverySource.values().map { source ->
                pool.submit<StudioRun?> { gate.await(); inbox.recover(old, scope, source) }
            }
            val winner = candidates.mapNotNull { it.get(10, java.util.concurrent.TimeUnit.SECONDS) }.single()
            assertEquals(old.attempt.task, winner.attempt.task)
            assertNotEquals(old.attempt.run, winner.attempt.run)
            assertEquals(2L, winner.taskGeneration)
            assertEquals(1L, winner.policyGeneration)
            assertTrue(inbox.interrupt(winner))
            inbox.stopTree(scope.ancestors.single())
            reopen()
            assertNull(inbox.recover(winner.copy(phase = LocalPhase.INTERRUPTED), scope, RecoverySource.AUTOMATIC))
            assertEquals(LocalPhase.CANCELLED, inbox.lookup(old.attempt.task)?.phase)
        } finally { pool.shutdownNow() }
    }

    @Test fun unprocessed434HintBlocksRecoveryAndCannotMintAnotherIdentity() {
        val run = inbox.register(scope)
        val event = first.copy(attempt = run.attempt)
        assertTrue(inbox.receive(owner, event) is Receipt.Ack)
        assertTrue(inbox.interrupt(run))
        val old = requireNotNull(inbox.lookup(run.attempt.task))
        assertNull(inbox.recover(old, scope, RecoverySource.MANUAL))
        assertEquals(old, inbox.lookup(run.attempt.task))
        val unknown = Attempt(id(), id())
        assertEquals(Receipt.Unbound, inbox.receive(owner, event.copy(attempt = unknown)))
        assertNull(inbox.lookup(unknown.task))
    }

    @Test fun pendingAndChangedRightsNeverReplay() {
        val run = inbox.register(scope)
        inbox.writableDatabase.apply {
            execSQL("DROP TABLE operations")
            execSQL("INSERT INTO unresolved VALUES(?,?)", arrayOf(id(), run.attempt.run))
            version = 4
        }
        reopen()
        val old = requireNotNull(inbox.lookup(run.attempt.task))
        for (source in RecoverySource.values()) assertNull(inbox.recover(old, scope, source))
        assertEquals(old, inbox.lookup(run.attempt.task))
        val changed = scope.copy(policy = id())
        assertNull(inbox.recover(old, changed, RecoverySource.MANUAL))
        assertEquals(old.copy(scope = changed, policyGeneration = 2, phase = LocalPhase.PAUSED), inbox.lookup(run.attempt.task))
    }

    @Test fun durableIntentSingleWinnerAndPinnedReceipt() {
        val run = inbox.register(scope)
        val ref = AlbpInbox.Revision(UUID.randomUUID(), AlbpInbox.Change.DECIDE, PairProof.digest("a "), id())
        val op = inbox.prepareOperation(run, ref)
        assertEquals(3, listOfNotNull(op.id, op.request, op.decision).distinct().size)
        assertEquals(op, inbox.prepareOperation(run, ref))
        assertTrue(runCatching { inbox.prepareOperation(run, ref.copy(digest = PairProof.digest("a"))) }.isFailure)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            val gate = java.util.concurrent.CyclicBarrier(2)
            val contenders = List(2) { pool.submit<AlbpInbox.Operation?> {
                gate.await(); inbox.takeOnce(run, ref)
            } }
            assertEquals(1, contenders.mapNotNull { it.get(10, java.util.concurrent.TimeUnit.SECONDS) }.size)
        } finally { pool.shutdownNow() }
        reopen()
        val old = requireNotNull(inbox.lookup(run.attempt.task))
        assertEquals(AlbpInbox.Phase.UNKNOWN, inbox.operations(old).single().phase)
        val route = PairRoute(owner.peer, id(), id())
        var wrong = true
        val methods = mutableListOf<String>()
        val bridge = object : lab.agent.bridge.v1.IAlbpBridge {
            override fun asBinder(): android.os.IBinder = error("local only")
            override fun exchange(request: ByteArray): ByteArray {
                val q = AlbpWire.request(request)
                val method = q.text("method")
                methods.add(method)
                return AlbpWire.encodeResponse(q, buildJsonObject {
                    put("protocol_version", "ALBP/1"); put("profile", AlbpSchema.PROFILE)
                    put("rpc_id", q.text("rpc_id")); put("ok", true)
                    putJsonObject("result") {
                        put("receipt_id", "r1")
                        if (method == "operation.status") put("state", "COMMITTED") else {
                            put("operation_id", if (wrong) "other" else op.id); put("committed_at", 1)
                            put("request_id", requireNotNull(op.request)); put("decision_id", requireNotNull(op.decision))
                        }
                    }
                })
            }
        }
        val lease = object : AlbpClient.VerifiedLease {
            override val profile = AlbpSchema.PROFILE
            override val studio = route.studio
            override val lab = route.peer.instance
            override val generation = route.peer.generation
            override val pairing = route.pairing
            override fun authorizedBridge(method: String, params: JsonObject, operation: String?) = bridge
        }
        val target = LocalReview.Target(inbox.review().first.single(), scope, route)
        kotlinx.coroutines.runBlocking {
            assertTrue(LocalReview.verify(inbox, target, null) { true }.contains("租约"))
            assertTrue(LocalReview.verify(inbox, target, lease) { false }.contains("未发送"))
            assertTrue(methods.isEmpty())
            assertTrue(LocalReview.verify(inbox, target, lease) { true }.contains("结果未知"))
            assertEquals(listOf("operation.status", "receipt.get"), methods)
            methods.clear()
            wrong = false
            assertTrue(LocalReview.verify(inbox, target, lease) { true }.contains("已核实"))
            assertEquals(listOf("operation.status", "receipt.get"), methods)
            methods.clear()
            wrong = true
            assertNull(inbox.operations(old).single().receipt)
        }
        assertNull(inbox.reconcile(old, op.id, route.copy(pairing = id()), lease))
        assertEquals("r1", inbox.reconcile(old, op.id, route, lease)?.receipt)
        reopen()
        assertNull(inbox.reconcile(old, op.id, route, lease))
        for (source in RecoverySource.values()) assertNull(inbox.recover(old, scope, source))
        wrong = false
        assertEquals(AlbpInbox.Phase.COMMITTED, inbox.reconcile(old, op.id, route, lease)?.phase)
        assertEquals(listOf("operation.status", "receipt.get", "receipt.get"), methods)
        val next = requireNotNull(inbox.recover(old, scope, RecoverySource.MANUAL))
        assertEquals(op.id, inbox.prepareOperation(next, ref).id)
        assertNull(inbox.takeOnce(next, ref))
    }

    @Test fun interruptedPreparationNeverReplays() {
        val run = inbox.register(scope)
        val ref = AlbpInbox.Revision(UUID.randomUUID(), AlbpInbox.Change.REQUEST, PairProof.digest("intent"))
        val op = inbox.prepareOperation(run, ref)
        assertNotEquals(op.id, requireNotNull(op.request))
        assertNull(op.decision)
        assertTrue(inbox.interrupt(run))
        assertNull(inbox.takeOnce(run, ref))
        val old = requireNotNull(inbox.lookup(run.attempt.task))
        assertEquals(AlbpInbox.Phase.UNKNOWN, inbox.operations(old).single().phase)
        assertNull(inbox.recover(old, scope, RecoverySource.AUTOMATIC))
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
        for (wrong in listOf(owner.copy(agent = UUID.randomUUID()), owner.copy(conversation = UUID.randomUUID()),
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
        assertTrue(inbox.outstanding().isEmpty())
        assertEquals(Watermark(0, 0), inbox.watermark(owner, attempt, first.stream))
        db.execSQL("DROP TRIGGER fail_mark")
        assertFalse((inbox.receive(owner, first) as Receipt.Ack).duplicate)
    }

    private fun reopen() {
        inbox.close()
        inbox = AlbpInbox(context, databaseId)
    }

    @Test fun coldInventoryNeedsOnlyDatabaseIdentity() {
        inbox.receive(owner, first)
        reopen()
        val row = inbox.outstanding().single()
        assertEquals(first, row.event)
        assertEquals(owner, row.owner)
        val claim = requireNotNull(inbox.claim(row.owner, row.event.eventId))
        assertNull(inbox.claim(row.owner, row.event.eventId))
        assertFalse(inbox.finish(claim.copy(token = UUID.randomUUID()), true))
        assertTrue(inbox.finish(claim, true))
        assertFalse(inbox.finish(claim, true))
        reopen()
        assertTrue(inbox.outstanding().isEmpty())
        assertTrue((inbox.receive(owner, first) as Receipt.Ack).duplicate)
        assertNull(inbox.claim(owner, first.eventId))
    }

    @Test fun failedAndLostClaimsDoNotReplay() {
        inbox.receive(owner, second)
        assertNull(inbox.claim(owner, second.eventId))
        inbox.receive(owner, first)
        assertTrue(inbox.finish(requireNotNull(inbox.claim(owner, first.eventId)), false))
        val lost = requireNotNull(inbox.claim(owner, second.eventId))
        reopen()
        assertFalse(inbox.finish(lost, true))
        assertEquals(listOf(Handling.FAILED, Handling.UNKNOWN), inbox.outstanding().map { it.handling })
        for (event in listOf(first, second)) {
            assertTrue((inbox.receive(owner, event) as Receipt.Ack).duplicate)
            assertNull(inbox.claim(owner, event.eventId))
        }
    }

    @Test fun invalidAndFailedHintWritesNeverAdvance() {
        assertEquals(Receipt.Invalid, inbox.receive(owner, first.copy(hint = null)))
        assertEquals(Receipt.Invalid, inbox.receive(owner, first.copy(hint = first.hint!!.copy(receipt = null))))
        inbox.writableDatabase.execSQL("""CREATE TRIGGER fail_hint BEFORE INSERT ON hints
            BEGIN SELECT RAISE(ABORT,'injected failure'); END""")
        assertTrue(runCatching { inbox.receive(owner, first) }.isFailure)
        reopen()
        assertTrue(inbox.outstanding().isEmpty())
        assertEquals(Watermark(0, 0), inbox.watermark(owner, attempt, first.stream))
    }

    private fun historicalSchema(versionNumber: Int) {
        inbox.writableDatabase.apply {
            execSQL("DROP TABLE operations")
            execSQL("DROP TABLE unresolved")
            execSQL("DROP TABLE native_runs")
            execSQL("DROP TABLE native_tasks")
            execSQL("DROP TABLE hints")
            execSQL("ALTER TABLE events RENAME TO fixture_events")
            execSQL("""CREATE TABLE events(source TEXT NOT NULL, gen INTEGER NOT NULL, stream TEXT NOT NULL,
                seq INTEGER NOT NULL, eid TEXT NOT NULL UNIQUE, task TEXT NOT NULL, run TEXT NOT NULL,
                signal TEXT NOT NULL, digest TEXT NOT NULL, PRIMARY KEY(source,gen,stream,seq),
                FOREIGN KEY(task,run) REFERENCES runs(task,run))""")
            execSQL("INSERT INTO events SELECT source,gen,stream,seq,wire_id,task,run,signal,digest FROM fixture_events")
            execSQL("DROP TABLE fixture_events")
            if (versionNumber == 2) {
                execSQL("""CREATE TABLE hints(eid TEXT PRIMARY KEY NOT NULL REFERENCES events(eid), target TEXT NOT NULL,
                    pairing TEXT NOT NULL, correlation TEXT NOT NULL, created INTEGER NOT NULL, expires INTEGER,
                    operation TEXT NOT NULL, receipt TEXT, state TEXT NOT NULL DEFAULT 'PENDING', token TEXT)""")
                val h = requireNotNull(first.hint)
                execSQL("INSERT INTO hints VALUES(?,?,?,?,1,NULL,?,?,'PENDING',NULL)",
                    arrayOf(first.eventId, h.target, h.pairing, h.correlation, h.operation, h.receipt))
            }
            version = versionNumber
        }
        reopen()
    }

    @Test fun v2OperationAndFrontierSurviveUpgrade() {
        inbox.receive(owner, first)
        historicalSchema(2)
        assertEquals(first, inbox.outstanding().single().event)
        assertTrue((inbox.receive(owner, first) as Receipt.Ack).duplicate)
        val request = second.copy(signal = Signal.WORKSPACE_REQUESTED,
            hint = second.hint!!.copy(operation = null, receipt = null, request = "Req_2"))
        assertEquals(2L, (inbox.receive(owner, request) as Receipt.Ack).contiguousThrough)
        reopen()
        assertEquals(listOf(first, request), inbox.outstanding().map { it.event })
    }

    @Test fun oldSummariesAreEvidenceNotReliablePrefix() {
        inbox.receive(owner, first)
        historicalSchema(1)
        assertEquals(Handling.LEGACY, inbox.outstanding().single().handling)
        assertEquals(Receipt.Conflict, inbox.receive(owner, first))
        assertEquals(0L, (inbox.receive(owner, second) as Receipt.Ack).contiguousThrough)
        assertNull(inbox.claim(owner, first.eventId))
        assertNull(inbox.claim(owner, second.eventId))
    }

    @Test fun stopDuringClaimAndExpiryStayEvidence() {
        inbox.receive(owner, first)
        inbox.receive(owner, second.copy(hint = second.hint!!.copy(expiresAt = 2)))
        assertNull(inbox.claim(owner, second.eventId))
        val stale = requireNotNull(inbox.claim(owner, first.eventId))
        inbox.stop(owner, attempt)
        assertFalse(inbox.finish(stale, true))
        reopen()
        assertTrue(inbox.outstanding().all { it.delivery == Delivery.EVIDENCE_ONLY })
    }
}
