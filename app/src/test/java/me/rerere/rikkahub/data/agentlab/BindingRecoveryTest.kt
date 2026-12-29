package me.rerere.rikkahub.data.agentlab

import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class BindingRecoveryTest {
    private class Sim(private val pendingOnly: Boolean = false) : BindingRecovery.Store {
        private val owner = Owner(UUID.randomUUID(), UUID.randomUUID(), Peer("lab", 1))
        override var run = StudioRun(StudioScope(owner, if (pendingOnly) listOf(UUID.randomUUID()) else emptyList(), "pair", "policy"),
            Attempt("task", "r1"), 1, 1, if (pendingOnly) LocalPhase.WAITING_WORKSPACE else LocalPhase.INTERRUPTED)
        override var prior: BindingRecovery.Intent? = null
        override var claim = "claim"
        override var connection = "c1"
        override var methods = AlbpSchema.recoveryMethods + setOf("context.register", "context.status", "context.rebind",
            "request.status", "grant.status", "receipt.get", "operation.status")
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
        private val original = run
        private val identities = mutableListOf(registeredIdentity(run))
        private val route = PairRoute(owner.peer, "studio", "pair")
        var fault = ""
        override val waiting get() = pendingOnly
        private val first = buildJsonObject { put("context_id", "ctx1"); put("context_generation", 1) }
        fun application(bad: String) = buildJsonObject {
            put("request_id", "rq"); put("request_version", if (bad == "version") 2 else 1)
            put("requester", first); put("beneficiary", if (bad == "beneficiary") ctx(9) else first)
            put("effective_beneficiary", if (bad == "effective" || bad == "post" && transfers > 0) ctx(9) else ctx(active))
            put("state", if (bad in setOf("CANCELLED", "REJECTED")) bad else "PENDING")
            put("expires_at", if (bad == "expired") 1L else 9007199254740991L)
            putJsonObject("intent") {
                put("workspace_type", "TEXT"); put("duration_ms", 60000); put("allow_rebind", bad != "fixed")
                put("reason", if (bad == "intent") "changed" else "manual")
                putJsonArray("requested_capabilities") { add("source.read") }
                putJsonArray("requested_operations") { add("lab_read") }
            }
        }
        override fun origin(id: String) = if (id != "rq" || fault == "missing") null else
            BindingRecovery.Origin(original, first, route, "send", "sent", originalDigest(original, first, route,
                application(if (fault == "fixed") fault else "")), 9007199254740991L)
        private fun ctx(i: Int) = buildJsonObject {
            put("context_id", "ctx$i"); put("context_generation", if (pendingOnly && i < active || i == active && i > 1) 2 else 1)
        }
        private fun binding() = buildJsonObject {
            put("task_id", "task"); put("owner", ctx(active)); put("latest", ctx(identities.size))
            put("latest_task_generation", identities.size); put("binding_generation", 7 + transfers)
            put("state", if (active == identities.size) "BOUND" else "RECOVERING")
            put("grants", if (pendingOnly) JsonArray(emptyList()) else JsonArray(listOf(buildJsonObject {
                put("grant_id", "g"); put("expected_grant_generation", 3 + transfers)
            })))
            putJsonArray("pending") {
                if (pendingOnly) addJsonObject { put("request_id", "rq"); put("request_version", 1) }
                if (fault == "extra") addJsonObject { put("request_id", "zz"); put("request_version", 1) }
            }; last?.let { put("last_operation_id", it) }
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
                    put("ctx", ctx(i)); put("identity", identities[i - 1]); putJsonArray("request_ids") { if (pendingOnly && i == active) add("rq") }
                    put("state", when {
                        i < active -> "INVALIDATED"
                        i == active && !pendingOnly -> "BOUND"
                        else -> "REGISTERED"
                    })
                    put("grant_ids", buildJsonArray { if (i == active && !pendingOnly || (dirty && i == 2)) add(JsonPrimitive("g")) })
                }
                "context.binding_status" -> if (disconnectAfterRegistration && run.taskGeneration == 2L && prior == null) {
                    disconnectAfterRegistration = false; return null
                } else binding()
                "request.status" -> application(fault)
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
                        put("next", ctx(active)); putJsonArray("request_ids") { if (pendingOnly) add("rq") }
                        put("grants", if (pendingOnly) JsonArray(emptyList()) else JsonArray(listOf(buildJsonObject { put("grant_id", "g"); put("grant_generation", 3 + transfers) })))
                        if (name == "context.resume_binding") { put("binding_generation", 7 + transfers); put("receipt_id", "rc$op") }
                    }
                }
                "operation.status" -> buildJsonObject {
                    if (p.text("operation_id") == "send") { put("state", "COMMITTED"); put("receipt_id", "sent") }
                    else if (p.text("operation_id") == last) { put("state", "COMMITTED"); put("receipt_id", "rc$last") }
                    else if (corroborate && p.text("operation_id") in tombstones) {
                        put("state", "FAILED"); put("error_code", "REQUEST_CANCELLED")
                    } else put("state", if (pendingStatus) "PENDING" else "UNKNOWN")
                }
                "receipt.get" -> if (p.text("receipt_id") == "sent") buildJsonObject {
                    put("receipt_id", "sent"); put("operation_id", "send"); put("committed_at", 1); put("request_id", "rq")
                } else buildJsonObject {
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

    @Test fun pendingAdjacentAndSkipStayFenced() {
        for (skip in listOf(false, true)) with(Sim(true)) {
            if (skip) { disconnectAfterRegistration = true; assertNull(resume()); assertTrue(moves.isEmpty()) }
            resume()
            val move = moves.single()
            assertEquals(if (skip) "context.resume_binding" else "context.rebind", move.method)
            assertEquals(if (skip) 3L else 2L, run.taskGeneration)
            assertEquals(LocalPhase.WAITING_WORKSPACE, run.phase)
            assertTrue(run.phase.fenced)
            assertEquals(skip, "intermediate" in move.params)
            assertEquals(skip, "claim_id" in move.params)
            val r = application("")
            val args = userDecision(r, true, true, 50000L, 10L)
            assertEquals(move.params["previous"], args["beneficiary"])
            assertNotEquals(r["effective_beneficiary"], args["beneficiary"])
            assertEquals(JsonPrimitive(true), args["allow_rebind"])
            AlbpSchema.method("approval.decide").params(args)
            val ctx = r.obj("effective_beneficiary")
            val ready = JsonObject(r + buildJsonObject {
                put("state", "READY"); put("grant_id", "g"); put("project_id", "p"); put("workspace_id", "w")
                put("decision_id", args.getValue("decision_id"))
            })
            val b = buildJsonObject {
                put("owner", ctx); put("latest", ctx); put("state", "BOUND")
                putJsonArray("pending") {}; putJsonArray("unbound_attempts") {}
                putJsonArray("grants") { addJsonObject { put("grant_id", "g"); put("expected_grant_generation", 7) } }
            }
            val g = buildJsonObject {
                put("grant_generation", 7); put("resource_type", "PROJECT"); put("resource_id", "p")
                put("binding", ctx); put("state", "ACTIVE"); put("grant_id", "g")
                for (key in listOf("request_id", "decision_id", "allow_rebind", "valid_until", "allowed_operations"))
                    put(key, args.getValue(key))
            }
            assertEquals(7L, verifiedProject(ready, args, ctx, b, g, 20L))
            for ((key, value) in listOf("binding" to r.obj("beneficiary"), "grant_generation" to JsonPrimitive(1),
                "resource_type" to JsonPrimitive("WORKSPACE"), "valid_until" to JsonPrimitive(20),
                "allowed_operations" to buildJsonArray { add("lab_write") })) {
                assertTrue(runCatching { verifiedProject(ready, args, ctx, b, JsonObject(g + (key to value)), 20L) }.isFailure)
            }
            for (bad in listOf("fixed", "expired", "version", "beneficiary", "CANCELLED")) {
                assertTrue(runCatching { userDecision(application(bad), true, true, 50000L, 10L) }.isFailure)
            }
            assertTrue(runCatching { userDecision(r, true, false, 50000L, 10L) }.isFailure)
            assertTrue(runCatching { userDecision(r, true, true, 60011L, 10L) }.isFailure)
            val rejected = userDecision(r, false, false, 0L, 10L)
            assertEquals(0L, rejected.number("valid_until"))
            assertTrue(rejected.getValue("allowed_operations").jsonArray.isEmpty())
            assertEquals(JsonPrimitive(false), rejected["allow_rebind"])
            assertTrue(move.params.getValue("grants").jsonArray.isEmpty())
            assertTrue(log.count { it == "request.status" } >= 3)
            assertFalse(log.any { it in setOf("call.issue", "grant.status", "workspace_request_status") })
        }
    }
    @Test fun pendingMustMatchBeforeAndAfter() {
        for (bad in listOf("fixed", "expired", "intent", "missing", "extra", "version", "beneficiary", "effective",
                "REJECTED", "CANCELLED", "post")) with(Sim(true)) {
            fault = bad; assertNull(resume()); assertEquals(bad, LocalPhase.BLOCKED, run.phase)
            assertEquals(bad, bad == "post", "context.register" in log)
            val count = log.size; assertNull(resume()); assertEquals(count, log.size)
        }
    }
    @Test fun pendingTransferUnresolvedNeverReplays() = with(Sim(true)) {
        lost = true; outcome = "UNKNOWN"; resume(); pendingStatus = true; resume()
        assertEquals(LocalPhase.CHECKING, run.phase); assertFalse("context.resolve_rebind" in log)
        pendingStatus = false; resume(); assertEquals(LocalPhase.BLOCKED, run.phase)
        assertEquals(1, moves.size); assertEquals(1, log.count { it == "context.register" })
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
