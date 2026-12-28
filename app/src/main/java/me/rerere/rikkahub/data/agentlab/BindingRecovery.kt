package me.rerere.rikkahub.data.agentlab

import java.util.UUID
import kotlinx.serialization.json.*

internal typealias RecoveryRpc = (String, JsonObject, String?, () -> Boolean) -> JsonObject?

// No callbacks into the model or the tool dispatcher. The journal is committed before each mutation.
internal class BindingRecovery(private val store: Store, private val rpc: RecoveryRpc) {
    data class Intent(val id: String, val method: String, val params: JsonObject,
                      val before: JsonObject, val connection: String)
    interface Store {
        val claim: String
        val connection: String
        val run: StudioRun
        val prior: Intent?
        fun live(): Boolean
        fun closed(connection: String): Boolean
        fun pinned(binding: JsonObject): Boolean
        fun known(identity: JsonObject, ctx: JsonObject): Boolean
        fun record(intent: Intent)
        fun confirm(intent: Intent, binding: JsonObject, receipt: JsonObject?)
        fun finish(phase: LocalPhase): StudioRun?
    }

    companion object {
        // Invoke inside the scheduler's exclusive transaction, not as a standalone permit.
        fun claim(expected: StudioRun, current: StudioRun?, stopped: Boolean): StudioRun? {
            if (stopped || expected != current || expected.phase !in setOf(LocalPhase.INTERRUPTED,
                    LocalPhase.READY_TO_RESUME, LocalPhase.CHECKING)) return null
            return expected.copy(phase = LocalPhase.RECOVERING)
        }
    }

    private class Offline : Exception()
    private val task = store.run.attempt.task
    private fun fresh() = UUID.randomUUID().toString()
    private fun param(key: String, value: String) = buildJsonObject { put(key, value) }
    private fun request(method: String, p: JsonObject, id: String? = null): JsonObject {
        if (!store.live()) throw Offline()
        val result = rpc(method, p, id, store::live) ?: throw Offline()
        if (!store.live()) throw Offline()
        return result
    }
    private fun binding() = request("context.binding_status", param("task_id", task)).also {
        require(it.text("task_id") == task && it.text("state") in setOf("BOUND", "RECOVERING"))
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

    // A single verified owner may be imported. Every empty successor needs its own local registration proof.
    private fun verify(b: JsonObject, latest: JsonObject, freshCandidate: Boolean = false) {
        require("unresolved_operation_id" !in b && b["latest_task_generation"] == latest["task_generation"])
        val chain = b.items("unbound_attempts")
        val owner = b.obj("owner")
        require((chain.lastOrNull() ?: owner) == b["latest"] && b.number("binding_generation") > 0)
        require((chain.isEmpty() && b.text("state") == "BOUND") || (chain.isNotEmpty() && b.text("state") == "RECOVERING"))
        val runs = mutableSetOf<String>()
        val first = b.number("latest_task_generation") - chain.size
        require(first > 0 && (b.items("grants").isNotEmpty() || b.items("pending").isNotEmpty()))
        (listOf(owner) + chain).forEachIndexed { i, ctx ->
            val record = status(ctx)
            val who = record.obj("identity")
            val run = who.text("run_id")
            require(runs.add(run) && who == identity(run, first + i))
            if (i == chain.size) require(who == latest)
            if (i == 0) {
                require(record.text("state") in setOf("BOUND", "INVALIDATED"))
                for ((key, field) in listOf("grants" to "grant_id", "pending" to "request_id")) {
                    val ids = record.getValue(field + "s").jsonArray.map { it.jsonPrimitive.content }
                    require(ids.sorted() == b.items(key).map { it.text(field) })
                }
                if (chain.isNotEmpty()) require(store.known(who, ctx))
            } else {
                require(record.text("state") == "REGISTERED" && record.getValue("grant_ids").jsonArray.isEmpty() &&
                    record.getValue("request_ids").jsonArray.isEmpty())
                if (!freshCandidate || i != chain.size) require(store.known(who, ctx))
            }
        }
    }
    private fun sameResources(a: JsonObject, b: JsonObject) {
        for (key in listOf("owner", "binding_generation", "grants", "pending")) require(a[key] == b[key])
    }
    private fun registered(op: Intent, ctx: JsonObject, receipt: JsonObject?): JsonObject {
        val b = binding()
        sameResources(op.before, b)
        require(b.obj("latest") == ctx && b.items("unbound_attempts") == op.before.items("unbound_attempts") + listOf(ctx))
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
        require(b.items("pending").map { it["request_id"] } == op.params.items("pending").map { it["request_id"] })
        verify(b, latest)
        require(status(target).text("state") == "BOUND" && binding() == b)
        store.confirm(op, b, rc)
        return b
    }
    private fun intent(name: String, p: JsonObject, before: JsonObject) =
        Intent(fresh(), name, p, before, store.connection).also { store.record(it) }

    private fun reconcile(op: Intent): JsonObject {
        if (op.connection == store.connection || !store.closed(op.connection)) throw Offline()
        val state = request("operation.status", param("operation_id", op.id))
        if (state.text("state") == "PENDING") throw Offline()
        val committed = state.text("state") == "COMMITTED"
        require(!committed || "error_code" !in state)
        val rc = if (committed) receipt(state.text("receipt_id"), op.id) else null
        if (op.method == "context.register") {
            require(rc != null)
            val ctx = binding().obj("latest")
            require(rc["context_id"] == ctx["context_id"])
            return registered(op, ctx, rc)
        }
        require(op.method in setOf("context.rebind", "context.resume_binding"))
        val latest = identity(store.run.attempt.run, store.run.taskGeneration)
        if (rc != null) return moved(op, rc, latest)
        val b = binding()
        status(b.obj("latest"))
        require(b["unresolved_operation_id"] == null || b.text("unresolved_operation_id") == op.id)
        val resolve = intent("context.resolve_rebind", buildJsonObject {
            put("task_id", task); put("prior_operation_id", op.id)
        }, b)
        val result = request(resolve.method, resolve.params, resolve.id)
        require(result.text("prior_operation_id") == op.id)
        val actual = result.obj("binding")
        require(actual.text("task_id") == task && actual.text("state") !in setOf("STOPPED", "BLOCKED"))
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
            require(store.pinned(start))
            verify(start, identity(store.run.attempt.run, store.run.taskGeneration))
            require(start.items("unbound_attempts").size < 64)
            val next = identity(fresh(), store.run.taskGeneration + 1)
            require(binding() == start)
            val reg = intent("context.register", next, start)
            val candidate = request(reg.method, next, reg.id)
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
            val state = request("operation.status", param("operation_id", move.id))
            if (state.text("state") == "PENDING") throw Offline()
            require(state.text("state") == "COMMITTED" && "error_code" !in state && ("receipt_id" !in result || result["receipt_id"] == state["receipt_id"]))
            moved(move, receipt(state.text("receipt_id"), move.id), next)
            LocalPhase.CREATED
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
