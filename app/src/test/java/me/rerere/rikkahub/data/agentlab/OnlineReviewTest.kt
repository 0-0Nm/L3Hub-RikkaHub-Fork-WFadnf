package me.rerere.rikkahub.data.agentlab

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class OnlineReviewTest {
    private var now = 0L
    private var live = true
    private var registered = true
    private var pulses = 0
    private val calls = mutableListOf<JsonObject>()
    private val id = E2.fresh().text("connection_id")
    private val transcript = "ALBP/1\npair\n1\nstudio\nlab\na\nb\nc\nd"
    private fun reader(page: Boolean = false, reply: (JsonObject) -> ByteArray? = ::ok) = OnlineReview(
        transcript, id,
        setOf(if (page) "bridge.health_page" else "bridge.health", "operation.status", "receipt.get",
            "request.status", "context.status", "approval.decide", "call.issue", "context.resume_binding"), { now }, { live },
        { check(registered) }, { pulses++ }, { bytes -> AlbpWire.request(bytes).let { calls.add(it); reply(it) } },
    )
    private fun ok(q: JsonObject) = E2.envelope(q.text("rpc_id"), buildJsonObject {
        put("state", "READY"); putJsonArray("streams") {}
    })
    @Test fun firstRegistrationNeedsExactEvidenceAndNeverReplays() {
        val base = checkNotNull(target().row.run)
        val run = base.copy(taskGeneration = 0, phase = LocalPhase.REGISTERING)
        val i = AlbpInbox.Initial(run, "op", id, initialIdentity(run), true)
        val ctx = buildJsonObject { put("context_id", "ctx"); put("context_generation", 1) }
        var writes = 0
        var state = "UNKNOWN"
        var hasOwner = false
        var active = true
        val rpc: RecoveryRpc = { method, _, op, guard ->
            assertTrue(guard())
            if (method == "context.register") { writes++; assertEquals("op", op); ctx }
            else buildJsonObject {
                assertNull(op)
                when (method) {
                    "operation.status" -> { put("state", state); put("receipt_id", "r") }
                    "receipt.get" -> { put("operation_id", "op"); put("receipt_id", "r"); put("context_id", "ctx") }
                    "context.status" -> {
                        put("identity", i.identity); put("ctx", ctx); put("state", "REGISTERED")
                        putJsonArray("grant_ids") {}; putJsonArray("request_ids") {}
                    }
                    "context.binding_status" -> {
                        put("task_id", run.attempt.task); put("latest", ctx); put("latest_task_generation", 1)
                        put("binding_generation", 0); put("state", "EMPTY"); if (hasOwner) put("owner", ctx)
                        putJsonArray("grants") {}; putJsonArray("pending") {}; putJsonArray("unbound_attempts") { add(ctx) }
                    }
                    else -> error(method)
                }
            }
        }
        assertNull(InitialProof.verify(i, { active }, rpc))
        val prior = i.copy(sendOnce = false)
        state = "COMMITTED"; hasOwner = true
        assertNull(InitialProof.verify(prior, { active }, rpc))
        hasOwner = false
        assertNotNull(InitialProof.verify(prior, { active }, rpc))
        active = false
        assertNull(InitialProof.verify(prior, { active }, rpc))
        assertEquals(1, writes)
    }

    @Test fun secondEmptyRegistrationIsNotAnUnboundCandidate() {
        val ctx = buildJsonObject { put("context_id", "second"); put("context_generation", 1) }
        val b = buildJsonObject {
            put("task_id", "task"); put("latest", ctx); put("latest_task_generation", 2)
            put("binding_generation", 0); put("state", "EMPTY")
            for (key in listOf("grants", "pending", "unbound_attempts")) putJsonArray(key) {}
        }
        assertTrue(emptyWorkspace(b, ctx, "task", 2))
        assertFalse(emptyWorkspace(b, ctx, "task", 1))
        for (key in listOf("owner", "unresolved_operation_id", "grants", "pending", "unbound_attempts")) {
            val bad = JsonObject(b + (key to JsonArray(listOf(ctx))))
            assertFalse(emptyWorkspace(bad, ctx, "task", 2))
        }
    }

    @Test fun recoveryIsNotASelection() {
        val session = reader(); assertTrue(session.health())
        val t = target(); val run = checkNotNull(t.row.run).copy(phase = LocalPhase.INTERRUPTED)
        assertNull(session.select(t.copy(row = t.row.copy(run = run, kind = "RECOVERY"))) { true })
        val read = checkNotNull(session.select(t) { true })
        for (name in AlbpSchema.recoveryMethods + setOf("grant.status", "context.register", "context.rebind")) {
            assertNull(read.authorizedBridge(name, buildJsonObject {}, null))
            assertTrue(read.read(name, buildJsonObject {}) is AlbpClient.Outcome.Rejected)
        }
        assertEquals(1, calls.size)
    }
    @Test fun hardDeadlineAndNewRpc() {
        val lease = reader()
        assertFalse(lease.instant()); assertTrue(lease.health())
        now = 29999; assertTrue(lease.health())
        assertEquals(2, calls.map { it.text("rpc_id") }.distinct().size)
        assertTrue(calls.all { it.text("connection_id") == id && it.obj("params").isEmpty() && "operation_id" !in it })
        now += 30000; assertFalse(lease.health()); now = 30000
        assertFalse(lease.health()); assertEquals(2, pulses)
    }
    @Test fun negotiatedFirstPageOnly() {
        assertTrue(reader(true).health())
        assertEquals("bridge.health_page", calls.single().text("method"))
        assertEquals(buildJsonObject { put("limit", 32) }, calls.single().obj("params"))
    }
    private fun target(): LocalReview.Target {
        val peer = Peer("lab", 1)
        val scope = StudioScope(Owner(java.util.UUID.randomUUID(), java.util.UUID.randomUUID(), peer),
            emptyList(), PairProof.digest(transcript), "policy")
        val run = StudioRun(scope, Attempt("task", "run"), 1, 1, LocalPhase.CREATED)
        val row = AlbpInbox.Evidence(run, false, false, "OP", "UNKNOWN", null, null, null, "op", null, null)
        return LocalReview.Target(row, scope, PairRoute(peer, "studio", "pair"))
    }
    @Test fun onlySelectedReadAndCorrelatedReceipt() {
        val session = reader { q ->
            when (q.text("method")) {
                "operation.status" -> E2.envelope(q.text("rpc_id"), buildJsonObject {
                    put("state", "COMMITTED"); put("receipt_id", "r")
                })
                "receipt.get" -> E2.envelope(q.text("rpc_id"), buildJsonObject {
                    put("receipt_id", "r"); put("operation_id", "op"); put("committed_at", 1)
                })
                else -> ok(q)
            }
        }
        val t = target()
        assertNull(session.select(t) { true }); assertTrue(session.health())
        assertNull(session.select(t.copy(route = PairRoute(Peer("lab", 2), "studio", "pair"))) { true })
        assertNull(session.select(t.copy(live = t.live?.copy(policy = "other"))) { true })
        assertNull(session.select(t.copy(row = t.row.copy(stopped = true))) { true })
        val selected = checkNotNull(session.select(t) { true })
        assertFalse(selected.matches(target()))
        fun call(method: String, key: String, id: String) = AlbpClient.exchange(selected, method, buildJsonObject { put(key, id) })
        for (name in listOf("approval.decide", "call.issue", "context.resume_binding", "request.status", "receipt.get"))
            assertTrue(call(name, "operation_id", "op") is AlbpClient.Outcome.Rejected)
        assertTrue(call("operation.status", "operation_id", "other") is AlbpClient.Outcome.Rejected)
        assertTrue(call("operation.status", "operation_id", "op") is AlbpClient.Outcome.Reply)
        assertTrue(call("receipt.get", "receipt_id", "other") is AlbpClient.Outcome.Rejected)
        assertTrue(call("receipt.get", "receipt_id", "r") is AlbpClient.Outcome.Reply)
        assertTrue(call("receipt.get", "receipt_id", "r") is AlbpClient.Outcome.Rejected)
        assertEquals(3, calls.size); assertEquals(1, pulses)
        assertTrue(calls.all { it.text("connection_id") == id && "operation_id" !in it })
    }
    @Test fun lostGateAfterReadIsTerminal() {
        val session = reader { q ->
            if (q.text("method") == "bridge.health") ok(q) else {
                registered = false
                E2.envelope(q.text("rpc_id"), buildJsonObject { put("state", "UNKNOWN") })
            }
        }
        assertTrue(session.health())
        val selected = checkNotNull(session.select(target()) { true })
        assertSame(AlbpClient.Outcome.Unknown, selected.read("operation.status", buildJsonObject { put("operation_id", "op") }))
        registered = true
        assertFalse(session.health()); assertEquals(2, calls.size)
    }
    @Test fun lossDuringExchangeNeverRenews() {
        for (mode in 0..5) {
            live = true; registered = true; now = 0
            val lease = reader { q ->
                when (mode) {
                    0 -> live = false
                    1 -> registered = false
                    2 -> now += 5000
                    3 -> return@reader null
                    4 -> return@reader ok(JsonObject(q + ("rpc_id" to JsonPrimitive("old"))))
                    else -> now += 30000
                }
                ok(q)
            }
            assertFalse(lease.health()); live = true; registered = true
            assertFalse(lease.health()); assertFalse(lease.instant())
        }
        assertEquals(0, pulses); assertEquals(6, calls.size)
    }
}
