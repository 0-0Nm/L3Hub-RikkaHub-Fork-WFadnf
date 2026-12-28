package me.rerere.rikkahub.data.agentlab

import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class BindingRecoveryTest {
    private class Sim : BindingRecovery.Store {
        private val owner = Owner(UUID.randomUUID(), UUID.randomUUID(), Peer("lab", 1))
        override var run = StudioRun(StudioScope(owner, emptyList(), "pair", "policy"),
            Attempt("task", "r1"), 1, 1, LocalPhase.INTERRUPTED)
        override var prior: BindingRecovery.Intent? = null
        override var claim = "claim"
        override var connection = "c1"
        override var methods = AlbpSchema.recoveryMethods + setOf("context.register", "context.status", "context.rebind",
            "grant.status", "receipt.get", "operation.status")
        override var expires = Long.MAX_VALUE
        var stop = false
        var disconnectAfterRegistration = false
        var allowed = true
        var pendingStatus = false
        var lost = false
        var outcome = "COMMITTED"
        val log = mutableListOf<String>()
        val moves = mutableListOf<BindingRecovery.Intent>()
        val tombstones = mutableSetOf<String>()
        private var active = 1
        private var transfers = 0
        private var last: String? = null
        private val identities = mutableListOf(buildJsonObject {
            put("assistant_id", owner.agent.toString()); put("conversation_id", owner.conversation.toString())
            put("task_id", "task"); put("run_id", "r1"); put("principal_type", "CONTROLLER")
            put("task_generation", 1); put("policy_generation", 1)
        })
        private fun ctx(i: Int) = buildJsonObject {
            put("context_id", "ctx$i"); put("context_generation", if (i == active && i > 1) 2 else 1)
        }
        private fun binding() = buildJsonObject {
            put("task_id", "task"); put("owner", ctx(active)); put("latest", ctx(identities.size))
            put("latest_task_generation", identities.size); put("binding_generation", 7 + transfers)
            put("state", if (active == identities.size) "BOUND" else "RECOVERING")
            put("grants", JsonArray(listOf(buildJsonObject {
                put("grant_id", "g"); put("expected_grant_generation", 3 + transfers)
            })))
            put("pending", JsonArray(emptyList())); last?.let { put("last_operation_id", it) }
            put("unbound_attempts", JsonArray((active + 1..identities.size).map { ctx(it) }))
        }
        override fun live() = !stop && run.phase == LocalPhase.RECOVERING
        var ready = true
        var loseRegister = false
        var corroborate = true
        var dirty = false
        val origins = mutableMapOf("r1" to "origin")
        override fun labFenceReady() = ready && live()
        override fun pinned(binding: JsonObject) = prior?.before?.let { it == binding } ?: (binding["owner"] == ctx(active))
        override fun registration(identity: JsonObject, ctx: JsonObject) = origins[identity.text("run_id")]
        override fun record(intent: BindingRecovery.Intent) {
            if (intent.method == "context.resolve_rebind") assertNotEquals(prior!!.id, intent.id)
            else { assertNull(prior); prior = intent }
        }
        override fun confirm(intent: BindingRecovery.Intent, binding: JsonObject, receipt: JsonObject?) {
            if (intent.method == "context.resolve_rebind") return
            assertEquals(prior, intent); prior = null
            if (intent.method == "context.register") {
                origins[intent.params.text("run_id")] = intent.connection
                run = run.copy(attempt = Attempt("task", intent.params.text("run_id")),
                    taskGeneration = intent.params.number("task_generation"))
            } else assertEquals(intent.id, receipt!!.text("operation_id"))
        }
        override fun finish(phase: LocalPhase): StudioRun? {
            run = run.copy(phase = if (stop) LocalPhase.CANCELLED else phase)
            return run.takeIf { !it.phase.fenced }
        }
        fun late(id: String) = if (id in tombstones) "REQUEST_CANCELLED" else "UNSEALED"
        private fun call(name: String, p: JsonObject, op: String?, guard: () -> Boolean): JsonObject? {
            assertTrue(guard()); assertTrue(run.phase.fenced)
            log.add(name)
            val q = buildJsonObject {
                put("protocol_version", "ALBP/1"); put("profile", "1-draft2"); put("rpc_id", "rpc")
                put("source", "STUDIO"); put("source_instance_id", "studio"); put("target_instance_id", "lab")
                put("pairing_id", "pair"); put("pairing_generation", 1); put("connection_id", connection)
                put("method", name); put("params", p); op?.let { put("operation_id", it) }
            }
            AlbpWire.encodeRequest(q)
            val result = when (name) {
                "context.status" -> buildJsonObject {
                    val i = p.text("context_id").removePrefix("ctx").toInt()
                    put("ctx", ctx(i)); put("identity", identities[i - 1]); put("request_ids", JsonArray(emptyList()))
                    put("state", if (i == active) "BOUND" else "REGISTERED")
                    put("grant_ids", buildJsonArray { if (i == active || (dirty && i == 2)) add(JsonPrimitive("g")) })
                }
                "context.binding_status" -> if (disconnectAfterRegistration && run.taskGeneration == 2L && prior == null) {
                    disconnectAfterRegistration = false; return null
                } else binding()
                "grant.status" -> buildJsonObject {
                    put("grant_id", "g"); put("grant_generation", 3 + transfers); put("binding", ctx(active))
                    put("allow_rebind", allowed); put("state", "SUSPENDED"); put("valid_until", 9007199254740991L)
                    put("request_id", "req"); put("decision_id", "dec"); put("resource_type", "WORKSPACE")
                    put("resource_id", "w"); putJsonArray("allowed_operations") { add(JsonPrimitive("lab_read")) }
                }
                "context.register" -> {
                    identities.add(p)
                    if (loseRegister) { loseRegister = false; last = op; return null }
                    ctx(identities.size)
                }
                "context.resume_binding", "context.rebind" -> {
                    moves.add(requireNotNull(prior)); assertEquals(ctx(active), p["previous"])
                    if (outcome == "COMMITTED") { last = op; active = identities.size; transfers++ }
                    if (lost) { lost = false; return null }
                    buildJsonObject {
                        put("previous", JsonObject(p.obj("previous") + ("context_generation" to
                            JsonPrimitive(p.obj("previous").number("context_generation") + 1))))
                        put("next", ctx(active)); put("request_ids", JsonArray(emptyList()))
                        put("grants", JsonArray(listOf(buildJsonObject { put("grant_id", "g"); put("grant_generation", 3 + transfers) })))
                        if (name == "context.resume_binding") { put("binding_generation", 7 + transfers); put("receipt_id", "rc$op") }
                    }
                }
                "operation.status" -> buildJsonObject {
                    if (p.text("operation_id") == last) { put("state", "COMMITTED"); put("receipt_id", "rc$last") }
                    else if (corroborate && p.text("operation_id") in tombstones) {
                        put("state", "FAILED"); put("error_code", "REQUEST_CANCELLED")
                    } else put("state", if (pendingStatus) "PENDING" else "UNKNOWN")
                }
                "receipt.get" -> buildJsonObject {
                    put("receipt_id", "rc$last"); put("operation_id", requireNotNull(last)); put("committed_at", 1)
                    if (prior?.method == "context.register") put("context_id", "ctx2")
                }
                "context.resolve_rebind" -> buildJsonObject {
                    val id = p.text("prior_operation_id"); if (outcome == "ABORTED") tombstones.add(id)
                    put("prior_operation_id", id); put("outcome", outcome); put("binding", binding())
                }
                else -> error(name)
            }
            val reply = buildJsonObject {
                put("protocol_version", "ALBP/1"); put("profile", "1-draft2"); put("rpc_id", "rpc")
                put("ok", true); put("result", result)
            }
            return AlbpWire.response(q, AlbpJson.write(reply)).obj("result")
        }
        fun inspect() = BindingInspection.read(run, prior?.id) { method, params ->
            check(method in BindingInspection.allowed)
            checkNotNull(call(method, params, null) { true })
        }
        fun resume(source: RecoverySource = RecoverySource.MANUAL, expected: StudioRun = run): StudioRun? {
            if (source != RecoverySource.MANUAL) return null
            synchronized(this) {
                run = BindingRecovery.claim(expected, run, stop) ?: return null
                claim = UUID.randomUUID().toString(); connection = source.name + claim
            }
            return BindingRecovery(this, ::call).execute()
        }
    }

    @Test fun inspectionNeverResolvesOrTreatsLatestAsOwner() = with(Sim()) {
        lost = true; outcome = "UNKNOWN"; assertNull(resume()); log.clear()
        val original = prior
        assertTrue(inspect().contains("资源归属第 1 代"))
        assertEquals(listOf("context.binding_status", "operation.status", "context.status", "context.status",
            "context.binding_status"), log)
        assertEquals(original, prior); assertEquals(LocalPhase.CHECKING, run.phase)
        ready = false; log.clear(); assertNull(resume()); assertEquals(LocalPhase.CHECKING, run.phase)
        assertEquals(listOf("context.binding_status", "operation.status"), log)
    }
    @Test fun incompleteNegotiationReadsButCannotRegister() = with(Sim()) {
        methods = methods - "context.resume_binding"
        assertNull(resume()); assertEquals("context.binding_status", log.first())
        assertNull(prior); assertFalse("context.register" in log); assertEquals(LocalPhase.CHECKING, run.phase)
    }
    @Test fun noGrantNoRegistration() = with(Sim()) {
        allowed = false; assertNull(resume()); assertTrue("grant.status" in log)
        assertNull(prior); assertFalse("context.register" in log); assertEquals(LocalPhase.CHECKING, run.phase)
    }
    @Test fun noResolveWhilePending() = with(Sim()) {
        lost = true; outcome = "PENDING"; assertNull(resume()); log.clear(); pendingStatus = true
        assertNull(resume()); assertEquals(listOf("context.binding_status", "operation.status"), log)
        assertEquals(LocalPhase.CHECKING, run.phase)
    }
    @Test fun lostRegistrationMustReadReceiptBeforeThirdRun() = with(Sim()) {
        loseRegister = true; assertNull(resume()); log.clear()
        assertNotNull(resume()); assertEquals(listOf("context.binding_status", "operation.status", "receipt.get"), log.take(3))
        assertEquals(1, log.count { it == "context.register" }); assertEquals("context.resume_binding", moves.single().method)
    }
    @Test fun newConnectionCannotReplaceProofOrEraseResources() {
        for (missing in listOf(true, false)) with(Sim()) {
            disconnectAfterRegistration = true; assertNull(resume()); log.clear()
            if (missing) origins.remove(run.attempt.run) else dirty = true
            assertNull(resume()); assertFalse("context.register" in log); assertTrue(moves.isEmpty())
            if (missing) assertEquals(LocalPhase.CHECKING, run.phase)
        }
    }
    @Test fun uncorroboratedAbortDoesNotClearPrior() = with(Sim()) {
        lost = true; outcome = "ABORTED"; corroborate = false; assertNull(resume()); val original = prior
        assertNull(resume()); assertEquals("operation.status", log.last()); assertEquals(original, prior)
        assertEquals(LocalPhase.CHECKING, run.phase); assertEquals(1, moves.size)
    }
    @Test fun emptyAttempt() = with(Sim()) {
        disconnectAfterRegistration = true; assertNull(resume()); assertEquals(2L, run.taskGeneration)
        assertNotNull(resume()); val move = moves.single()
        assertEquals("context.resume_binding", move.method)
        assertEquals("ctx1", move.params.obj("previous").text("context_id"))
        assertEquals("ctx2", move.params.getValue("intermediate").jsonArray.single().jsonObject.text("context_id"))
        assertEquals("ctx3", move.params.obj("next").text("context_id"))
    }
    @Test fun committedLoss() = with(Sim()) {
        lost = true; assertNull(resume()); log.clear(); assertNotNull(resume())
        assertEquals(listOf("context.binding_status", "operation.status", "receipt.get"), log.take(3))
        assertEquals(2, moves.size); assertEquals("context.rebind", moves.last().method)
        assertEquals("ctx2", moves.last().params.obj("previous").text("context_id"))
    }
    @Test fun pendingThenSealed() = with(Sim()) {
        lost = true; outcome = "PENDING"; assertNull(resume()); val id = prior!!.id
        assertNull(resume()); assertEquals(LocalPhase.CHECKING, run.phase)
        outcome = "ABORTED"; assertNull(resume()); assertEquals("REQUEST_CANCELLED", late(id))
        assertEquals(LocalPhase.BLOCKED, run.phase); assertEquals(3, log.count { it == "operation.status" })
        assertNull(resume(RecoverySource.AUTOMATIC)); assertEquals(2L, run.taskGeneration); assertEquals(1, moves.size)
    }
    @Test fun unknownIsSticky() = with(Sim()) {
        lost = true; outcome = "UNKNOWN"; assertNull(resume()); assertNull(resume())
        assertEquals(LocalPhase.BLOCKED, run.phase); val count = log.size
        assertNull(resume()); assertNull(resume(RecoverySource.AUTOMATIC)); assertEquals(count, log.size)
        assertEquals(2L, run.taskGeneration)
    }
    @Test fun oneWinner() = with(Sim()) {
        val pool = Executors.newFixedThreadPool(2); val gate = CountDownLatch(1)
        try {
            val snapshot = run
            val jobs = RecoverySource.values().map { source -> pool.submit<StudioRun?> { gate.await(); resume(source, snapshot) } }
            gate.countDown(); assertEquals(1, jobs.count { it.get() != null }); assertEquals(1, moves.size)
        } finally { pool.shutdownNow() }
    }
    @Test fun candidateHasNoAuthority() = with(Sim()) {
        disconnectAfterRegistration = true; assertNull(resume()); assertTrue(run.phase.fenced)
        stop = true; val count = log.size; assertNull(resume()); assertEquals(count, log.size); assertTrue(moves.isEmpty())
    }
}
