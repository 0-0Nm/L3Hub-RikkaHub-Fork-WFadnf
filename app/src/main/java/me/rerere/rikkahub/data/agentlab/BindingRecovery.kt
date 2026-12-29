package me.rerere.rikkahub.data.agentlab

import java.util.UUID
import kotlinx.serialization.json.*

internal typealias RecoveryRpc = (String, JsonObject, String?, () -> Boolean) -> JsonObject?

// No callbacks into the model or the tool dispatcher. The journal is committed before each mutation.
internal class BindingRecovery(private val store: Store, private val rpc: RecoveryRpc) {
    data class Intent(val id: String, val method: String, val params: JsonObject,
                      val before: JsonObject, val connection: String)
    // Keep the original operation immutable. The effective owner is a separate CAS projection.
    data class Origin(val run: StudioRun, val ctx: JsonObject, val route: PairRoute,
                      val operation: String, val receipt: String, val digest: String, val until: Long?)
    interface Store {
        fun origin(id: String): Origin? = null
        val waiting: Boolean get() = false
        val claim: String
        val connection: String
        val run: StudioRun
        val prior: Intent?
        val methods: Set<String>
        var expires: Long
        fun live(): Boolean
        fun labFenceReady(): Boolean
        fun pinned(binding: JsonObject): Boolean
        fun registration(identity: JsonObject, ctx: JsonObject): String?
        fun record(intent: Intent)
        fun confirm(intent: Intent, binding: JsonObject, receipt: JsonObject?)
        fun finish(phase: LocalPhase): StudioRun?
    }

    companion object {
        // Invoke inside the scheduler's exclusive transaction, not as a standalone permit.
        fun claim(expected: StudioRun, current: StudioRun?, stopped: Boolean): StudioRun? {
            if (stopped || expected != current || expected.phase !in setOf(LocalPhase.INTERRUPTED,
                    LocalPhase.READY_TO_RESUME, LocalPhase.WAITING_WORKSPACE, LocalPhase.CHECKING)) return null
            return expected.copy(phase = LocalPhase.RECOVERING)
        }
    }

    internal class Offline : Exception()
    private val task = store.run.attempt.task
    private fun fresh() = UUID.randomUUID().toString()
    private fun param(key: String, value: String) = buildJsonObject { put(key, value) }
    private fun request(method: String, p: JsonObject, id: String? = null): JsonObject {
        if (!live() || method !in store.methods) throw Offline()
        val result = rpc(method, p, id, ::live) ?: throw Offline()
        if (!live()) throw Offline()
        return result
    }
    private fun binding() = request("context.binding_status", param("task_id", task)).also {
        require(it.text("task_id") == task)
        require(it.text("state") in setOf("EMPTY", "BOUND", "RECOVERING"))
    }
    private fun identity(run: String, generation: Long) = buildJsonObject {
        val scope = store.run.scope
        put("assistant_id", scope.owner.agent.toString()); put("conversation_id", scope.owner.conversation.toString())
        scope.parent?.let { put("parent_conversation_id", it.toString()) }
        put("principal_type", scope.principalType); put("task_id", task); put("run_id", run)
        put("task_generation", generation); put("policy_generation", store.run.policyGeneration)
    }
    private fun JsonObject.items(key: String) = getValue(key).jsonArray.map { it.jsonObject }
    private fun status(ctx: JsonObject) = request("context.status", param("context_id", ctx.text("context_id")))
        .also { require(it["ctx"] == ctx) }

    // Local provenance is not evidence of death. Never reuse the current connection.
    private fun historical(who: JsonObject, ctx: JsonObject): String {
        val old = store.registration(who, ctx)
        if (old.isNullOrBlank() || old == store.connection) throw Offline()
        return old
    }

    // A single verified owner may be imported. Every empty successor needs its own local registration proof.
    private fun verify(b: JsonObject, latest: JsonObject, freshCandidate: Boolean = false) {
        require("unresolved_operation_id" !in b && b["latest_task_generation"] == latest["task_generation"])
        val chain = b.items("unbound_attempts")
        if (b.text("state") == "EMPTY") {
            val ctx = b.obj("latest")
            require(emptyWorkspace(b, ctx, task, latest.number("task_generation")))
            val record = status(ctx)
            require(record["identity"] == latest && record.text("state") == "REGISTERED" &&
                record.items("grant_ids").isEmpty() && record.items("request_ids").isEmpty())
            return
        }
        val owner = b.obj("owner")
        require((chain.lastOrNull() ?: owner) == b["latest"] && b.number("binding_generation") > 0)
        require((chain.isEmpty() && b.text("state") == "BOUND") || (chain.isNotEmpty() && b.text("state") == "RECOVERING"))
        val runs = mutableSetOf<String>()
        val sessions = mutableSetOf<String>()
        val first = b.number("latest_task_generation") - chain.size
        require(first > 0 && (b.items("grants").isNotEmpty() || b.items("pending").isNotEmpty()))
        (listOf(owner) + chain).forEachIndexed { i, ctx ->
            val record = status(ctx)
            val who = record.obj("identity")
            val run = who.text("run_id")
            require(runs.add(run) && who == identity(run, first + i))
            if (i == chain.size) require(who == latest)
            if (i == 0) {
                val expected = if (pendingOnly(b)) "REGISTERED" else "BOUND"
                require(record.text("state") in setOf(expected, "INVALIDATED"))
                for ((key, field) in listOf("grants" to "grant_id", "pending" to "request_id")) {
                    val ids = record.getValue(field + "s").jsonArray.map { it.jsonPrimitive.content }
                    require(ids.sorted() == b.items(key).map { it.text(field) })
                }
                if (chain.isNotEmpty()) sessions.add(historical(who, ctx))
            } else {
                require(record.text("state") == "REGISTERED" && record.getValue("grant_ids").jsonArray.isEmpty() &&
                    record.getValue("request_ids").jsonArray.isEmpty())
                if (!freshCandidate || i != chain.size) require(sessions.add(historical(who, ctx)))
            }
        }
    }
    private fun pendingOnly(b: JsonObject) = b.items("grants").isEmpty() && b.items("pending").isNotEmpty()
    private var originalExpiry: Long? = null
    private fun verifyOriginal(id: String, r: JsonObject, owner: JsonObject) {
        val src = requireNotNull(store.origin(id))
        require(src.run.scope == store.run.scope && src.route.peer == src.run.scope.owner.peer &&
            src.run.attempt.task == task && src.run.taskGeneration in 1..store.run.taskGeneration &&
            src.run.policyGeneration == store.run.policyGeneration && src.run.scope.principalType == "WORKER")
        require(r["requester"] == src.ctx && r["beneficiary"] == src.ctx && r["effective_beneficiary"] == owner &&
            r.number("request_version") == 1L && r.text("state") == "PENDING" &&
            listOf("grant_id", "decision_id", "workspace_id", "project_id").none { it in r } &&
            r.obj("intent")["allow_rebind"] == JsonPrimitive(true) &&
            originalDigest(src.run, src.ctx, src.route, r) == src.digest)
        val until = r.number("expires_at")
        require((src.until ?: until) == until && (originalExpiry ?: until) == until && until > System.currentTimeMillis())
        originalExpiry = until
        store.expires = minOf(store.expires, until)
        val state = request("operation.status", param("operation_id", src.operation))
        require(state.text("state") == "COMMITTED" && "error_code" !in state && state.text("receipt_id") == src.receipt)
        val rc = receipt(src.receipt, src.operation)
        require(rc["request_id"] == JsonPrimitive(id) && ("context_id" !in rc || rc["context_id"] == src.ctx["context_id"]))
    }
    private fun sameResources(a: JsonObject, b: JsonObject) {
        for (key in listOf("owner", "binding_generation", "grants", "pending")) require(a[key] == b[key])
    }
    private fun registered(op: Intent, ctx: JsonObject, receipt: JsonObject?): JsonObject {
        val b = binding()
        sameResources(op.before, b)
        require(b.obj("latest") == ctx && ctx != op.before["latest"])
        if (op.before.text("state") == "EMPTY") {
            require(b.text("state") == "EMPTY" && receipt?.get("context_id") == ctx["context_id"])
        } else require(b.items("unbound_attempts") == op.before.items("unbound_attempts") + listOf(ctx))
        verify(b, op.params, true)
        store.confirm(op, b, receipt)
        return b
    }
    private fun receipt(id: String, operation: String) = request("receipt.get", param("receipt_id", id)).also {
        require(it.text("receipt_id") == id && it.text("operation_id") == operation)
    }
    private fun moved(op: Intent, rc: JsonObject, latest: JsonObject, resolved: JsonObject? = null): JsonObject {
        val b = binding()
        val next = op.params.obj("next")
        val target = b.obj("owner")
        require(resolved == null || resolved == b)
        require(b.text("last_operation_id") == op.id && b.number("binding_generation") == op.before.number("binding_generation") + 1)
        require(target["context_id"] == next["context_id"] && target.number("context_generation") == next.number("context_generation") + 1)
        require(b.obj("latest") == target && b.items("unbound_attempts").isEmpty())
        require(b.items("grants") == op.params.items("grants").map { old ->
            JsonObject(old + ("expected_grant_generation" to JsonPrimitive(old.number("expected_grant_generation") + 1)))
        })
        require(b["pending"] == op.params["pending"])
        verify(b, latest)
        if (pendingOnly(b)) {
            for (old in listOf(op.params.obj("previous")) + op.before.items("unbound_attempts").dropLast(1)) {
                val invalid = status(JsonObject(old + ("context_generation" to JsonPrimitive(old.number("context_generation") + 1))))
                require(invalid.text("state") == "INVALIDATED" && invalid.getValue("grant_ids").jsonArray.isEmpty() &&
                    invalid.getValue("request_ids").jsonArray.isEmpty())
            }
            permits(b)
        }
        val expected = if (pendingOnly(b)) "REGISTERED" else "BOUND"
        require(status(target).text("state") == expected && binding() == b)
        store.confirm(op, b, rc)
        return b
    }
    // No inferred delegation: even a pending intent is not a grant. Approved requests
    // without a verifiable decision flag must wait for an authoritative grant.
    private fun permits(b: JsonObject) {
        val owner = b.obj("owner")
        if (pendingOnly(b)) {
            // First-workspace currently issues exactly one self request. Never truncate a larger set.
            require(b.items("pending").size == 1)
        } else if (b.items("grants").isEmpty()) throw Offline()
        for (move in b.items("grants")) {
            val id = move.text("grant_id")
            val g = request("grant.status", param("grant_id", id))
            if (g.text("grant_id") != id || g["binding"] != owner || g["allow_rebind"] != JsonPrimitive(true) ||
                g["grant_generation"] != move["expected_grant_generation"] || g.text("state") !in setOf("ACTIVE", "SUSPENDED") ||
                (g.text("resource_type") == "PROJECT" && "expected_revision" !in move)) throw Offline()
            store.expires = minOf(store.expires, g.number("valid_until"))
        }
        for (move in b.items("pending")) {
            val id = move.text("request_id")
            val r = request("request.status", param("request_id", id))
            if (pendingOnly(b)) verifyOriginal(id, r, owner)
            if (r.text("request_id") != id || r["request_version"] != move["request_version"] ||
                (r["effective_beneficiary"] ?: r["beneficiary"]) != owner || r.text("state") != "PENDING" ||
                "grant_id" in r || "decision_id" in r || r.obj("intent")["allow_rebind"] != JsonPrimitive(true)) throw Offline()
            store.expires = minOf(store.expires, r.number("expires_at"))
        }
        if (!live()) throw Offline()
    }
    private fun live() = System.currentTimeMillis() < store.expires && store.live()
    private fun intent(name: String, p: JsonObject, before: JsonObject): Intent {
        val required = AlbpSchema.recoveryMethods + setOf("context.register", "context.status", "context.rebind",
            "operation.status", "receipt.get", "grant.status")
        // E2.1 §1 fences old submissions before registration. Only Lab can serialize
        // resolution and check dead intermediates (§2). Never downgrade to legacy RPCs.
        if (!store.labFenceReady() || !store.methods.containsAll(required)) throw Offline()
        if (before.text("state") == "EMPTY") require(name == "context.register") else permits(before)
        if (binding() != before || !live()) throw Offline()
        return Intent(fresh(), name, p, before, store.connection).also { store.record(it) }
    }

    private fun reconcile(op: Intent): JsonObject {
        val observed = binding()
        if (observed["unresolved_operation_id"]?.let { it != JsonPrimitive(op.id) } == true) throw Offline()
        val state = request("operation.status", param("operation_id", op.id))
        if (state.text("state") == "PENDING") throw Offline()
        val committed = state.text("state") == "COMMITTED"
        require(!committed || "error_code" !in state)
        val rc = if (committed) receipt(state.text("receipt_id"), op.id) else null
        if (op.connection.isBlank() || op.connection == store.connection || !store.labFenceReady()) throw Offline()
        if (op.before["task_id"] != JsonPrimitive(task) || !store.pinned(op.before)) throw Offline()
        if (op.method == "context.register") {
            if (rc == null || "unresolved_operation_id" in observed) throw Offline()
            val ctx = binding().obj("latest")
            if (rc["context_id"] != ctx["context_id"]) throw Offline()
            return registered(op, ctx, rc)
        }
        require(op.method in setOf("context.rebind", "context.resume_binding"))
        val latest = identity(store.run.attempt.run, store.run.taskGeneration)
        val before = op.before
        val chain = before.items("unbound_attempts")
        val p = op.params
        if (chain.isEmpty() || chain.last() != before["latest"] || p["next"] != chain.last() ||
            p["previous"] != before["owner"] || p["grants"] != before["grants"] || p["pending"] != before["pending"] ||
            before["latest_task_generation"] != latest["task_generation"] || "unresolved_operation_id" in before ||
            historical(latest, chain.last()) != op.connection) throw Offline()
        if (op.method == "context.rebind") {
            if (chain.size != 1 || "intermediate" in p) throw Offline()
        } else if (chain.size < 2 || p["intermediate"] != JsonArray(chain.dropLast(1)) ||
            p["expected_binding_generation"] != before["binding_generation"] || p["task_id"] != before["task_id"] ||
            p["claim_id"] == null) throw Offline()
        if (rc != null) {
            if ("unresolved_operation_id" in observed) throw Offline()
            return moved(op, rc, latest)
        }
        val b = binding()
        if (b != observed) throw Offline()
        if (state.text("state") == "FAILED") {
            if (pendingOnly(before) || state["error_code"] == JsonPrimitive("REQUEST_CANCELLED")) error("Sealed; do not advance")
            throw Offline()
        }
        if (state.text("state") != "UNKNOWN" || "receipt_id" in state || "error_code" in state ||
            JsonObject(b - "unresolved_operation_id") != before || !store.pinned(b)) throw Offline()
        verify(before, latest)
        val resolve = intent("context.resolve_rebind", buildJsonObject {
            put("task_id", task); put("prior_operation_id", op.id)
        }, b)
        val result = request(resolve.method, resolve.params, resolve.id)
        require(result.text("prior_operation_id") == op.id)
        val actual = result.obj("binding")
        require(actual.text("task_id") == task)
        if (result.text("outcome") == "UNKNOWN") {
            store.confirm(resolve, actual, result)
            error("Unknown transfer sealed")
        }
        require(actual.text("state") !in setOf("STOPPED", "BLOCKED"))
        if (result.text("outcome") == "ABORTED") {
            val sealedOp = request("operation.status", param("operation_id", op.id))
            if (sealedOp.text("state") != "FAILED" || sealedOp["error_code"] != JsonPrimitive("REQUEST_CANCELLED") ||
                "receipt_id" in sealedOp || actual != before || binding() != actual) throw Offline()
        }
        store.confirm(resolve, actual, result)
        when (result.text("outcome")) {
            "COMMITTED" -> return moved(op, receipt(result.text("prior_receipt_id"), op.id), latest, actual)
            "PENDING" -> throw Offline()
            // A seal prevents late commits; it does not grant authority to advance.
            "ABORTED", "UNKNOWN" -> error("Explicit authorization required")
            else -> error("Unrecognized resolution")
        }
    }

    fun execute(): StudioRun? {
        val phase = try {
            val start = store.prior?.let { reconcile(it) } ?: binding()
            if ("unresolved_operation_id" in start) throw Offline()
            require(store.pinned(start) && (!store.waiting || pendingOnly(start)))
            val current = identity(store.run.attempt.run, store.run.taskGeneration)
            verify(start, current)
            historical(current, start.obj("latest"))
            require(start.items("unbound_attempts").size < 64)
            val next = identity(fresh(), store.run.taskGeneration + 1)
            require(binding() == start)
            val reg = intent("context.register", next, start)
            val candidate = request(reg.method, next, reg.id)
            if (start.text("state") == "EMPTY") {
                // No owner or resources to transfer. Prove this registration on Binder only.
                val state = request("operation.status", param("operation_id", reg.id))
                if (state.text("state") != "COMMITTED" || "error_code" in state) throw Offline()
                val b = registered(reg, candidate, receipt(state.text("receipt_id"), reg.id))
                if (binding() != b || !live()) throw Offline()
                return store.finish(LocalPhase.REGISTERED)
            }
            val b = registered(reg, candidate, null)
            val gap = b.items("unbound_attempts").dropLast(1)
            val params = buildJsonObject {
                put("previous", b.obj("owner")); put("next", candidate)
                put("grants", b.getValue("grants")); put("pending", b.getValue("pending"))
                if (gap.isNotEmpty()) {
                    put("task_id", task); put("claim_id", store.claim)
                    put("expected_binding_generation", b.number("binding_generation")); put("intermediate", JsonArray(gap))
                }
            }
            require(binding() == b)
            val move = intent(if (gap.isEmpty()) "context.rebind" else "context.resume_binding", params, b)
            val result = request(move.method, params, move.id)
            AlbpSchema.checkMove(params, result)
            require(result.getValue("request_ids").jsonArray.toList() == b.items("pending").map { it.getValue("request_id") })
            if (gap.isEmpty()) require("binding_generation" !in result && "receipt_id" !in result)
            else require("receipt_id" in result && result.number("binding_generation") == b.number("binding_generation") + 1)
            val state = request("operation.status", param("operation_id", move.id))
            if (state.text("state") == "PENDING") throw Offline()
            if (state.text("state") == "UNKNOWN") throw Offline()
            require(state.text("state") == "COMMITTED" && "error_code" !in state && ("receipt_id" !in result || result["receipt_id"] == state["receipt_id"]))
            val verified = moved(move, receipt(state.text("receipt_id"), move.id), next)
            permits(verified)
            if (binding() != verified || !live()) throw Offline()
            if (pendingOnly(verified)) LocalPhase.WAITING_WORKSPACE else LocalPhase.CREATED
        } catch (_: Offline) {
            LocalPhase.CHECKING
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (_: Exception) {
            LocalPhase.BLOCKED
        }
        return store.finish(phase)
    }
}

// No operation slot, journal, consent, claim or mutation transport.
internal object BindingInspection {
    val allowed = setOf("context.binding_status", "context.status", "operation.status", "receipt.get")
    fun read(run: StudioRun, prior: String?, fetch: (String, JsonObject) -> JsonObject): String {
        fun get(method: String, key: String, id: String): JsonObject {
            require(method in allowed)
            return fetch(method, buildJsonObject { put(key, id) })
        }
        val task = run.attempt.task
        fun binding() = get("context.binding_status", "task_id", task).also { require(it.text("task_id") == task) }
        val b = binding()
        val state = b.text("state")
        if (state in setOf("STOPPED", "BLOCKED")) return "Lab · $state · 不可接续"
        val op = prior?.let {
            val status = get("operation.status", "operation_id", it)
            if (status.text("state") == "COMMITTED") {
                val id = status.text("receipt_id")
                val rc = get("receipt.get", "receipt_id", id)
                require(rc.text("receipt_id") == id && rc.text("operation_id") == it && "error_code" !in status)
            }
            status.text("state")
        }
        val owner = b["owner"]?.jsonObject
        val chain = b.getValue("unbound_attempts").jsonArray.map { it.jsonObject }
        val contexts = (listOfNotNull(owner) + chain + listOf(b.obj("latest"))).distinct()
        val latest = b.number("latest_task_generation")
        val runs = mutableSetOf<String>()
        contexts.forEachIndexed { index, ctx ->
            val status = get("context.status", "context_id", ctx.text("context_id"))
            val who = status.obj("identity")
            val generation = latest - contexts.lastIndex + index
            val id = who.text("run_id")
            require(status["ctx"] == ctx && runs.add(id) && generation > 0 &&
                who == JsonObject(initialIdentity(run) + mapOf("task_generation" to JsonPrimitive(generation),
                    "run_id" to JsonPrimitive(id))))
            if (generation == run.taskGeneration) require(id == run.attempt.run)
        }
        require(binding() == b)
        val origin = if (owner == null) "无资源归属" else "资源归属第 ${latest - chain.size} 代"
        return "Lab 只读 · $state · $origin · 最新第 $latest 代" + (op?.let { " · 原操作 $it" } ?: "") +
            (if ("unresolved_operation_id" in b) " · 存在未决" else "") + " · 未接续"
    }
}
