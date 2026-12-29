package me.rerere.rikkahub.data.agentlab

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.serialization.json.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ManualRecoveryTest {
    private val methods = AlbpSchema.recoveryMethods + setOf("context.register", "context.status", "context.rebind",
        "grant.status", "receipt.get", "operation.status")

    @Test fun pendingOwnerSurvivesDatabaseReopenWithoutChangingSubmitter() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val db = UUID.randomUUID()
        val owner = Owner(UUID.randomUUID(), UUID.randomUUID(), Peer("lab", 1))
        val route = PairRoute(owner.peer, "studio", "pair")
        fun ctx(id: String, gen: Int = 1) = buildJsonObject { put("context_id", id); put("context_generation", gen) }
        val until = System.currentTimeMillis() + 600000
        var next: JsonObject? = null
        var move: String? = null
        fun binding(task: String) = buildJsonObject {
            val target = if (move == null) ctx("one") else ctx("two", 2)
            put("task_id", task); put("latest_task_generation", if (next == null) 1 else 2)
            put("binding_generation", if (move == null) 1 else 2); put("owner", target)
            val gap = next != null && move == null
            put("latest", if (gap) ctx("two") else target); put("state", if (gap) "RECOVERING" else "BOUND")
            putJsonArray("unbound_attempts") { if (gap) add(ctx("two")) }; putJsonArray("grants") {}
            putJsonArray("pending") { addJsonObject { put("request_id", "rq"); put("request_version", 1) } }
            move?.let { put("last_operation_id", it) }
        }
        fun request() = buildJsonObject {
            put("request_id", "rq"); put("request_version", 1); put("state", "PENDING"); put("expires_at", until)
            put("requester", ctx("one")); put("beneficiary", ctx("one"))
            put("effective_beneficiary", if (move == null) ctx("one") else ctx("two", 2))
            putJsonObject("intent") {
                put("workspace_type", "TEXT"); put("reason", "test"); put("duration_ms", 60000); put("allow_rebind", true)
                putJsonArray("requested_operations") { add("lab_read") }; putJsonArray("requested_capabilities") { add("source.read") }
            }
        }
        try {
            val first = AlbpInbox(app, db).use { ledger ->
                val run = ledger.register(StudioScope(owner, listOf(UUID.randomUUID()), "digest", "policy"))
                val task = run.attempt.task
                ledger.writableDatabase.apply {
                    execSQL("INSERT INTO recovery(task,authority) VALUES(?,?)", arrayOf(task, binding(task).toString()))
                    execSQL("INSERT INTO context_proofs VALUES(?,?,'old')", arrayOf(run.attempt.run, ctx("one").toString()))
                    execSQL("INSERT INTO operations VALUES('send',?,?,'workspace_request',?,'rq',NULL,'COMMITTED','sent')",
                        arrayOf(run.attempt.run, UUID.randomUUID().toString(), originalDigest(run, ctx("one"), route, request())))
                    execSQL("UPDATE native_tasks SET phase='WAITING_WORKSPACE' WHERE task=?", arrayOf(task))
                }
                checkNotNull(ledger.lookup(task))
            }
            val second = AlbpInbox(app, db).use { ledger ->
                checkNotNull(ledger.controlled(first, RecoverySource.MANUAL, "new", { true }, { true }, { it() },
                    methods + "request.status", route) { method, p, op, guard ->
                    check(guard())
                    when (method) {
                        "context.binding_status" -> binding(first.attempt.task)
                        "context.status" -> buildJsonObject {
                            val old = p.text("context_id") == "one"
                            val invalid = old && move != null
                            put("ctx", ctx(p.text("context_id"), if (move == null) 1 else 2))
                            put("identity", if (old) registeredIdentity(first) else checkNotNull(next))
                            put("state", if (invalid) "INVALIDATED" else "REGISTERED")
                            putJsonArray("grant_ids") {}; putJsonArray("request_ids") { if (old == (move == null)) add("rq") }
                        }
                        "request.status" -> request()
                        "operation.status" -> buildJsonObject {
                            put("state", "COMMITTED"); put("receipt_id", if (p.text("operation_id") == "send") "sent" else "moved")
                        }
                        "receipt.get" -> buildJsonObject {
                            put("receipt_id", p.getValue("receipt_id")); put("committed_at", 1)
                            if (p.text("receipt_id") == "sent") { put("operation_id", "send"); put("request_id", "rq") }
                            else put("operation_id", checkNotNull(move))
                        }
                        "context.register" -> { next = p; ctx("two") }
                        "context.rebind" -> buildJsonObject {
                            move = checkNotNull(op); put("previous", ctx("one", 2)); put("next", ctx("two", 2))
                            putJsonArray("grants") {}; putJsonArray("request_ids") { add("rq") }
                        }
                        else -> error(method)
                    }
                })
            }
            AlbpInbox(app, db).use { ledger ->
                assertEquals(second, ledger.lookup(first.attempt.task)); assertEquals(2L, second.taskGeneration)
                assertEquals(LocalPhase.WAITING_WORKSPACE, second.phase)
                assertTrue(ledger.effectiveRequest(second, "rq", ctx("one"), ctx("two", 2)))
                assertFalse(ledger.effectiveRequest(second, "rq", ctx("two", 2), ctx("two", 2)))
                assertNull(ledger.firstSlotFor(second))
                val proof = ledger.approval(second, route)
                proof.verifyRequest(request())
                val args = userDecision(request(), true, true, System.currentTimeMillis() + 30000, System.currentTimeMillis())
                val winner = ledger.claimApproval(proof, args)
                assertEquals(AlbpInbox.Phase.UNKNOWN, winner.phase)
                assertTrue(runCatching { ledger.claimApproval(proof, args) }.isFailure)
                assertEquals(proof.copy(decision = winner, params = args), ledger.approval(second, route))
                ledger.writableDatabase.execSQL("UPDATE recovery_log SET evidence=NULL WHERE method='context.rebind'")
                assertTrue(runCatching { ledger.approval(second, route) }.isFailure)
            }
        } finally { app.deleteDatabase(java.io.File(app.noBackupFilesDir, "albp-$db.db").absolutePath) }
    }

    @Test fun waitingRequiresCommittedSelfAndCannotPublishOnMissingProof() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val db = UUID.randomUUID()
        val owner = Owner(UUID.randomUUID(), UUID.randomUUID(), Peer("lab", 1))
        val route = PairRoute(owner.peer, "studio", "pair")
        try {
            val task = AlbpInbox(app, db).use { ledger ->
                val run = ledger.register(StudioScope(owner, listOf(UUID.randomUUID()), "digest", "policy"))
                ledger.writableDatabase.execSQL("UPDATE native_tasks SET phase='WAITING_WORKSPACE' WHERE task=?", arrayOf(run.attempt.task))
                run.attempt.task
            }
            AlbpInbox(app, db).use { ledger ->
                val waiting = checkNotNull(ledger.lookup(task))
                assertTrue(ledger.review(includeRecovery = true).first.any { it.kind == "RECOVERY" && it.run == waiting })
                assertNull(ledger.controlled(waiting, RecoverySource.MANUAL, "new", { true }, { true }, { it() }, methods, route) {
                    _, _, _, _ -> error("no original operation")
                })
                assertEquals(waiting, ledger.lookup(task)); assertTrue(waiting.phase.fenced)
            }
        } finally { app.deleteDatabase(java.io.File(app.noBackupFilesDir, "albp-$db.db").absolutePath) }
    }

    @Test fun candidateReopensReadOnlyAndStopFencesIt() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val db = UUID.randomUUID()
        val owner = Owner(UUID.randomUUID(), UUID.randomUUID(), Peer("lab", 1))
        val scope = StudioScope(owner, listOf(UUID.randomUUID()), "digest", "policy")
        try {
            val first = AlbpInbox(app, db).use { ledger ->
                checkNotNull(ledger.beginInitial(scope, "first") { true }).also {
                    assertTrue(it.sendOnce); assertTrue(it.run.phase.fenced)
                    assertEquals(0L, it.run.taskGeneration)
                    assertEquals("WORKER", it.identity.text("principal_type"))
                    assertFalse(ledger.interrupt(it.run))
                    assertTrue(ledger.initialLive(it))
                }
            }
            AlbpInbox(app, db).use { ledger ->
                val prior = checkNotNull(ledger.beginInitial(scope, "second") { true })
                assertEquals(first.copy(sendOnce = false), prior)
                assertNull(ledger.beginInitial(scope.copy(policy = "changed"), "second") { true })
                ledger.stopTree(checkNotNull(scope.parent))
                assertFalse(ledger.initialLive(prior))
                assertNull(ledger.beginInitial(scope, "third") { true })
                assertEquals(LocalPhase.CANCELLED, ledger.lookup(first.run.attempt.task)?.phase)
            }
        } finally {
            app.deleteDatabase(java.io.File(app.noBackupFilesDir, "albp-$db.db").absolutePath)
        }
    }

    @Test fun crashBetweenMigrationAndPublicationCannotStartAnotherClaim() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val db = UUID.randomUUID()
        val owner = Owner(UUID.randomUUID(), UUID.randomUUID(), Peer("lab", 1))
        try {
            val first = AlbpInbox(app, db).use { ledger ->
                val run = ledger.register(StudioScope(owner, emptyList(), "digest", "policy"))
                val task = run.attempt.task
                ledger.rememberClose("digest", buildJsonObject {
                    put("connection_id", "old"); put("verification_id", "verification")
                })
                ledger.writableDatabase.apply {
                    execSQL("INSERT INTO recovery(task,token) VALUES(?,'claim')", arrayOf(task))
                    execSQL("INSERT INTO recovery_edges VALUES(?,'old','claim',1)", arrayOf(task))
                    execSQL("UPDATE native_tasks SET phase='RECOVERING' WHERE task=?", arrayOf(task))
                }
                run
            }
            AlbpInbox(app, db).use { ledger ->
                val run = checkNotNull(ledger.lookup(first.attempt.task))
                assertEquals(first.copy(phase = LocalPhase.CHECKING), run)
                assertEquals(setOf("old"), ledger.closedFor("digest"))
                assertTrue(ledger.closedFor("other").isEmpty())
                for (source in RecoverySource.values()) {
                    assertNull(ledger.controlled(run, source, "new", { true }, { true }, { it() }, methods) {
                        _, _, _, _ -> error("unpublished migration is not a retry permit")
                    })
                }
                assertEquals(run, ledger.lookup(run.attempt.task))
            }
        } finally {
            app.deleteDatabase(java.io.File(app.noBackupFilesDir, "albp-$db.db").absolutePath)
        }
    }

    @Test fun lostTransferThenFinalUnknownSurvivesReopen() = recoverWithoutClose(false)
    @Test fun emptyRegistrationReopensAndOnlyResumesFullChain() = recoverWithoutClose(true)

    private fun recoverWithoutClose(emptyAttempt: Boolean) {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val db = UUID.randomUUID()
        val owner = Owner(UUID.randomUUID(), UUID.randomUUID(), Peer("lab", 1))
        var ledger = AlbpInbox(app, db)
        try {
            val first = ledger.register(StudioScope(owner, emptyList(), "digest", "policy"))
            assertTrue(ledger.interrupt(first))
            val task = first.attempt.task
            fun current() = checkNotNull(ledger.lookup(task))
            fun ctx(i: Int) = buildJsonObject { put("context_id", "ctx$i"); put("context_generation", 1) }
            ledger.writableDatabase.execSQL("INSERT INTO context_proofs VALUES(?,?,?)",
                arrayOf(first.attempt.run, ctx(1).toString(), "origin"))
            var candidate: JsonObject? = null
            var third: JsonObject? = null
            var cut = emptyAttempt
            var prior: String? = null
            var resolves = 0
            fun binding() = buildJsonObject {
                put("task_id", task); put("owner", ctx(1)); put("binding_generation", 1)
                val n = if (candidate == null) 1 else if (third == null) 2 else 3
                put("latest", ctx(n)); put("latest_task_generation", n); put("state", if (n == 1) "BOUND" else "RECOVERING")
                putJsonArray("unbound_attempts") { for (i in 2..n) add(ctx(i)) }
                putJsonArray("grants") { add(buildJsonObject { put("grant_id", "g"); put("expected_grant_generation", 1) }) }
                putJsonArray("pending") {}
            }
            val rpc: RecoveryRpc = { method, p, op, live ->
                assertTrue(live())
                when (method) {
                    "context.binding_status" -> if (cut && current().taskGeneration == 2L) {
                        cut = false; null
                    } else binding()
                    "context.status" -> buildJsonObject {
                        val index = p.text("context_id").removePrefix("ctx").toInt()
                        val original = index == 1
                        put("ctx", ctx(index)); put("state", if (original) "BOUND" else "REGISTERED")
                        putJsonArray("grant_ids") { if (original) add(JsonPrimitive("g")) }; putJsonArray("request_ids") {}
                        put("identity", if (!original) checkNotNull(if (index == 2) candidate else third) else buildJsonObject {
                            put("assistant_id", owner.agent.toString()); put("conversation_id", owner.conversation.toString())
                            put("principal_type", "CONTROLLER"); put("task_id", task); put("run_id", first.attempt.run)
                            put("task_generation", 1); put("policy_generation", 1)
                        })
                    }
                    "grant.status" -> buildJsonObject {
                        put("grant_id", "g"); put("grant_generation", 1); put("state", "ACTIVE"); put("binding", ctx(1))
                        put("resource_type", "WORKSPACE"); put("valid_until", System.currentTimeMillis() + 60000L)
                        put("allow_rebind", true)
                    }
                    "context.register" -> if (candidate == null) { candidate = p; ctx(2) } else {
                        assertTrue(emptyAttempt); assertNull(third); third = p; ctx(3)
                    }
                    "context.resume_binding" -> {
                        assertTrue(emptyAttempt); assertNull(prior); prior = checkNotNull(op)
                        assertEquals(ctx(1), p["previous"]); assertEquals(ctx(3), p["next"])
                        assertEquals(JsonArray(listOf(ctx(2))), p["intermediate"]); null
                    }
                    "context.rebind" -> { assertNull(prior); prior = checkNotNull(op); null }
                    "operation.status" -> { assertEquals(prior, p.text("operation_id")); buildJsonObject { put("state", "UNKNOWN") } }
                    "context.resolve_rebind" -> buildJsonObject {
                        resolves++; assertNotEquals(prior, checkNotNull(op)); assertEquals(prior, p.text("prior_operation_id"))
                        put("prior_operation_id", checkNotNull(prior)); put("outcome", "UNKNOWN"); put("binding", binding())
                    }
                    else -> error(method)
                }
            }
            fun claim(connection: String) = ledger.controlled(current(), RecoverySource.MANUAL, connection,
                { true }, { true }, { it() }, methods, rpc = rpc)
            assertNull(ledger.controlled(current(), RecoverySource.AUTOMATIC, "old", { true }, { true }, { it() }, methods) {
                _, _, _, _ -> error("no scoped preauthorization")
            })
            assertEquals(LocalPhase.INTERRUPTED, current().phase)
            assertNull(claim("old"))
            if (emptyAttempt) {
                assertNull(prior); assertEquals(2L, current().taskGeneration); ledger.close(); ledger = AlbpInbox(app, db)
                assertTrue(ledger.closedFor("digest").isEmpty()); assertNull(claim("new"))
                assertNotNull(prior); assertEquals(3L, current().taskGeneration); assertEquals(0, resolves)
                assertEquals(LocalPhase.CHECKING, current().phase); return
            }
            assertNotNull(prior); assertEquals(LocalPhase.CHECKING, current().phase)
            ledger.close(); ledger = AlbpInbox(app, db)
            assertNull(claim("old")); assertEquals(0, resolves)
            assertTrue(ledger.closedFor("digest").isEmpty())
            assertNull(claim("new")); assertEquals(1, resolves); assertEquals(LocalPhase.BLOCKED, current().phase)
            ledger.close(); ledger = AlbpInbox(app, db)
            assertNull(claim("again")); assertEquals(1, resolves); assertEquals(2L, current().taskGeneration)
            assertEquals(LocalPhase.BLOCKED, current().phase)
        } finally {
            ledger.close(); app.deleteDatabase(java.io.File(app.noBackupFilesDir, "albp-$db.db").absolutePath)
        }
    }

    @Test fun durableCasBlocksOtherSourceAndStopWinsAgainstLateReply() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = UUID.randomUUID()
        val owner = Owner(UUID.randomUUID(), UUID.randomUUID(), Peer("lab", 1))
        val scope = StudioScope(owner, emptyList(), "digest", "policy")
        val pool = Executors.newSingleThreadExecutor()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val ledger = AlbpInbox(context, db)
        try {
            val first = ledger.register(scope)
            assertTrue(ledger.interrupt(first))
            val old = checkNotNull(ledger.review(includeRecovery = true).first.single().run)
            val job = pool.submit<StudioRun?> {
                ledger.controlled(old, RecoverySource.MANUAL, "c1", { true }, { false }, { it() }, methods) { method, _, _, live ->
                    assertEquals("context.binding_status", method); assertTrue(live()); entered.countDown()
                    assertTrue(release.await(10, TimeUnit.SECONDS)); assertFalse(live()); null
                }
            }
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            assertEquals(LocalPhase.RECOVERING, ledger.lookup(first.attempt.task)?.phase)
            assertNull(ledger.controlled(old, RecoverySource.AUTOMATIC, "c2", { true }, { true }, { it() }, methods) {
                _, _, _, _ -> error("lost claim must not dispatch")
            })
            ledger.stopTree(owner.conversation); release.countDown(); assertNull(job.get(10, TimeUnit.SECONDS))
            ledger.close()
            AlbpInbox(context, db).use { reopened ->
                assertEquals(LocalPhase.CANCELLED, reopened.lookup(first.attempt.task)?.phase)
                assertTrue(reopened.review(includeRecovery = true).first.isEmpty())
            }
        } finally {
            release.countDown(); pool.shutdownNow(); ledger.close()
            context.deleteDatabase(java.io.File(context.noBackupFilesDir, "albp-$db.db").absolutePath)
        }
    }
}
