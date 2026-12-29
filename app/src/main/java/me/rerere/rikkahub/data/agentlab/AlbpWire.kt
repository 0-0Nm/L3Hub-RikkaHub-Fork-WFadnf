package me.rerere.rikkahub.data.agentlab

import kotlinx.serialization.json.*
import me.rerere.rikkahub.data.agentlab.AlbpSchema.fields
import me.rerere.rikkahub.data.agentlab.AlbpSchema.id
import me.rerere.rikkahub.data.agentlab.AlbpSchema.generation
import me.rerere.rikkahub.data.agentlab.AlbpSchema.string
import me.rerere.rikkahub.data.agentlab.AlbpSchema.one

internal object AlbpWire {
    private val actions = buildMap<String, String> {
        fun group(action: String, codes: String) = codes.split(' ').forEach { put(it, action) }
        group("RECONCILE", "ACK_OUT_OF_RANGE")
        group("REFRESH", "REBIND_SET_CHANGED TICKET_INVALID")
        group("REPAIR", "CHALLENGE_EXPIRED")
        group("STOP", "PAIRING_ALREADY_CONFIRMED")
        group("CORRECT", "INVALID_ARGUMENT INVALID_ENCODING PAYLOAD_TOO_LARGE")
        group("STOP", "UNSUPPORTED_VERSION UNSUPPORTED_PROFILE UNKNOWN_METHOD UNSUPPORTED_CAPABILITY CALLER_UNTRUSTED PROOF_INVALID")
        group("REPAIR", "PAIRING_REQUIRED INSTANCE_CHANGED PAIRING_REVOKED PAIRING_STALE")
        group("WAIT", "PAIRING_PENDING APPROVAL_PENDING GRANT_SUSPENDED PROJECT_PAUSED BUSY TEMPORARILY_UNAVAILABLE")
        group("REFRESH", "AUTH_CHANGED CONTEXT_STALE TICKET_EXPIRED TICKET_USED REQUEST_CHANGED STALE_VERSION STALE_GENERATION")
        group("STOP", "TICKET_MISMATCH SCOPE_DENIED READ_ONLY SELF_APPROVAL REQUEST_REJECTED REQUEST_EXPIRED REQUEST_CANCELLED")
        group("STOP", "GRANT_EXPIRED GRANT_REVOKED REBIND_DENIED TASK_STOPPED PROJECT_FROZEN QUOTA_EXCEEDED PROVISIONING_FAILED")
        group("STOP", "NOT_FOUND IDEMPOTENCY_CONFLICT EVENT_CONFLICT")
        group("RECONCILE", "OPERATION_PENDING OPERATION_UNKNOWN STREAM_GAP CURSOR_EXPIRED INTERNAL_ERROR TRANSPORT_UNKNOWN")
    }
    fun action(code: String) = actions[code] ?: "STOP"

    private val requestShape = fields(
        "protocol_version" to AlbpSchema.version, "profile" to AlbpSchema.profile, "rpc_id" to id,
        "method" to string, "source" to one("STUDIO LAB"), "source_instance_id" to id, "target_instance_id?" to id,
        "if_ref_generation?" to generation, "connection_id?" to id,
        "pairing_id?" to id, "pairing_generation?" to generation, "operation_id?" to id, "params" to AlbpSchema.objectOnly,
    )
    private val replyShape = fields(
        "protocol_version" to AlbpSchema.version, "profile" to AlbpSchema.profile, "rpc_id" to id,
        "ok" to AlbpSchema.bool, "result?" to AlbpSchema.objectOnly, "error?" to AlbpSchema.objectOnly,
    )
    private val errorShape = fields(
        "code" to string, "action" to one("STOP REFRESH RECONCILE WAIT REPAIR CORRECT"),
        "retry_after_ms?" to AlbpSchema.n, "current_revision?" to generation,
        "current_generation?" to generation, "message?" to string,
    )
    fun checkedError(error: JsonObject): String {
        errorShape(error)
        val code = error.text("code")
        valid(code.isNotBlank() && code != "TRANSPORT_UNKNOWN")
        val expected = action(code)
        if (code in actions) valid(error.text("action") == expected)
        if ("retry_after_ms" in error) valid(error.text("action") == "WAIT" && error.number("retry_after_ms") in 100L..60000L)
        return code
    }

    fun request(bytes: ByteArray): JsonObject = AlbpJson.read(bytes).also { q ->
        requestShape(q)
        val initialHello = q.text("method") == "bridge.hello" && "pairing_id" !in q
        valid(("pairing_id" in q) == ("pairing_generation" in q))
        if (!initialHello) {
            valid("target_instance_id" in q)
            valid(("pairing_id" in q) == (q.text("method") != "pairing.begin"))
        }
        val method = AlbpSchema.method(q.text("method"))
        AlbpSchema.direction(q.text("method"), q.text("source"), "if_ref_generation" in q)
        valid(("operation_id" in q) == method.mutation)
        method.params(q.obj("params"))
        val name = q.text("method")
        if (name in AlbpSchema.recoveryMethods) valid("connection_id" in q)
        if ("connection_id" in q) valid(name in AlbpSchema.recoveryMethods || name in setOf(
            "bridge.health", "bridge.health_page", "bridge.capabilities", "call.issue", "request.status", "grant.status", "approval.decide",
            "context.register", "context.status", "context.rebind", "operation.status", "receipt.get"))
        if (name == "context.resolve_rebind") valid(q["operation_id"] != q.obj("params")["prior_operation_id"])
    }
    fun encodeRequest(q: JsonObject) = AlbpJson.write(q).also { request(it) }

    fun response(request: JsonObject, bytes: ByteArray): JsonObject {
        encodeRequest(request) // Do not correlate an unchecked or old-profile request.
        val r = AlbpJson.read(bytes)
        replyShape(r)
        valid(r["rpc_id"] == request["rpc_id"])
        val ok = r.getValue("ok").jsonPrimitive.boolean
        valid(("result" in r) == ok && ("error" in r) != ok)
        if (!ok) {
            val error = r.obj("error")
            val code = checkedError(error)
            if (code !in actions) return JsonObject(r + ("error" to JsonObject(
                (error - "retry_after_ms") + ("action" to JsonPrimitive("STOP"))
            )))
        } else {
            val result = r.obj("result")
            val name = request.text("method")
            AlbpSchema.method(name).result(result)
            when (name) {
                "receipt.get" -> valid(result["receipt_id"] == request.obj("params")["receipt_id"])
                "bridge.hello" -> {
                    valid(result["role"] != request["source"])
                    if ("pairing_id" in request) valid("proof" in result)
                    if ("target_instance_id" in request) valid(result["instance_id"] == request["target_instance_id"])
                }
                "bridge.health", "bridge.health_page" -> {
                    val ids = result.getValue("streams").jsonArray.map { it.jsonObject.text("stream_id") }
                    valid(ids.distinct().size == ids.size)
                    if (name == "bridge.health_page") {
                        val params = request.obj("params")
                        valid(ids.size.toLong() <= params.number("limit") && ids == ids.sorted())
                        valid(ids.isNotEmpty() || ("cursor" !in params && "next_cursor" !in result))
                        if ("next_cursor" in result) valid(result["next_cursor"] != params["cursor"])
                    }
                }
                "state.reconcile" -> {
                    val items = result.getValue("items").jsonArray
                    valid(items.size.toLong() <= request.obj("params").number("limit"))
                    valid(items.distinctBy { it.jsonObject["kind"] to it.jsonObject["id"] }.size == items.size)
                    valid(("next_cursor" in result) != ("reconcile_token" in result))
                }
                "pairing.begin" -> valid(result.number("pairing_generation") == 1L)
                "pairing.status" -> valid(result["generation"] == request["pairing_generation"])
                "context.status" -> valid(result.obj("ctx")["context_id"] == request.obj("params")["context_id"])
                "context.binding_status" -> valid(result["task_id"] == request.obj("params")["task_id"])
                "context.resolve_rebind" -> {
                    val p = request.obj("params")
                    valid(result["prior_operation_id"] == p["prior_operation_id"] && result.obj("binding")["task_id"] == p["task_id"])
                    valid((result.text("outcome") == "COMMITTED") == ("prior_receipt_id" in result))
                }
                "context.resume_binding" -> {
                    val p = request.obj("params")
                    AlbpSchema.checkMove(p, result)
                    valid(result.number("binding_generation") == p.number("expected_binding_generation") + 1)
                    valid(result.getValue("request_ids").jsonArray.toList() == p.getValue("pending").jsonArray.map { it.jsonObject.getValue("request_id") })
                    valid(result.getValue("grants").jsonArray.map { it.jsonObject["grant_id"] } ==
                        p.getValue("grants").jsonArray.map { it.jsonObject["grant_id"] })
                }
                "context.rebind" -> AlbpSchema.checkMove(request.obj("params"), result)
                "events.ack" -> valid(result.number("acked_through") >= request.obj("params").number("through_sequence"))
                "request.status", "approval.decide" -> valid(result["request_id"] == request.obj("params")["request_id"])
                "task.status", "project.status", "snapshot.status", "delivery.status", "review.status" -> {
                    val key = name.substringBefore('.') + "_id"
                    valid(result[key] == request.obj("params")[key])
                }
                "grant.change", "grant.status" -> valid(result["grant_id"] == request.obj("params")["grant_id"])
                "events.pull" -> AlbpSchema.page(request, result)
            }
        }
        return r
    }
    fun encodeResponse(request: JsonObject, reply: JsonObject): ByteArray {
        if (request["method"] == JsonPrimitive("bridge.health")) {
            val result = reply["result"] as? JsonObject
            val streams = result?.get("streams") as? JsonArray
            if (streams != null) valid(streams.size <= 64, "PAYLOAD_TOO_LARGE")
        }
        val bytes = AlbpJson.write(reply)
        valid(response(request, bytes) == reply)
        return bytes
    }
}

// Pure 05 decision table, not a sender, credential verifier or durable ACK.
// Caller supplies trusted A/D/H and a separately verified final-page watermark.
internal object AlbpAck {
    data class Prefix(val ack: Long, val delivered: Long, val high: Long) {
        init { require(ack in 0L..delivered && delivered <= high && high <= AlbpSchema.LAST_SEQUENCE) }
    }
    sealed interface Proof {
        object Absent : Proof
        object Invalid : Proof
        data class Verified(val watermark: Long) : Proof
    }
    fun decide(p: Prefix, x: Long, proof: Proof, belongs: Boolean): Prefix {
        valid(x in 0L..9007199254740991L)
        valid(belongs, "NOT_FOUND")
        if (x <= p.ack) return p
        valid(x <= p.high, "ACK_OUT_OF_RANGE")
        if (proof == Proof.Absent) valid(x <= p.delivered, "ACK_OUT_OF_RANGE")
        else valid(proof is Proof.Verified && proof.watermark == x, "CURSOR_EXPIRED")
        return p.copy(ack = x, delivered = maxOf(x, p.delivered))
    }
}
