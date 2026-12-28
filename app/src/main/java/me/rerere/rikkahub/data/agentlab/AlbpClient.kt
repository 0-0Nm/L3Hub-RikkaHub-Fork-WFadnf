package me.rerere.rikkahub.data.agentlab

import kotlinx.serialization.json.*
import lab.agent.bridge.v1.IAlbpBridge
import java.util.UUID

// Class namespace is me.rerere.rikkahub. The release applicationId is not that namespace.
internal object AlbpClient {
    const val STUDIO_APPLICATION_ID = "com.grd.l3hub.studio"
    const val LAB_APPLICATION_ID = "lab.agent.local"
    const val LAB_SERVICE = "$LAB_APPLICATION_ID.bridge.AlbpService"
    const val DESCRIPTOR = "lab.agent.bridge.v1.IAlbpBridge"

    sealed interface Outcome {
        class Reply(val body: JsonObject) : Outcome
        class Rejected(val code: String) : Outcome
        object Unknown : Outcome { const val code = "TRANSPORT_UNKNOWN" }
    }

    // The production review path never hands out a reusable Binder.
    interface VerifiedLease {
        val profile: String
        val studio: String
        val lab: String
        val pairing: String
        val generation: Long
        fun authorizedBridge(method: String, params: JsonObject, operation: String?): IAlbpBridge?
    }

    // Only a native trust owner may supply this narrower lease. Policy covers the
    // entire immutable resource, capability set and exact tools (no fallback).
    interface ReviewLease : VerifiedLease {
        fun online(): Boolean
        fun permits(run: StudioRun, record: JsonObject): Boolean
    }

    suspend fun decide(ledger: AlbpInbox, submission: LocalReview.Submission,
                       fresh: suspend () -> Boolean): Outcome {
        val denied = Outcome.Rejected("SCOPE_DENIED")
        val offer = submission.offer
        val approve = submission.approve
        val row = offer.target.row
        val run = row.run ?: return denied
        val route = offer.target.route ?: return denied
        val lease = offer.lease
        val record = offer.record
        val until = offer.until
        val intent = record.obj("intent")
        fun live(): Boolean {
            val now = System.currentTimeMillis()
            return offer.live() &&
                record.text("request_id") == row.request && record.text("state") == "PENDING" &&
                record.number("expires_at") > now && (!approve || (until > now &&
                until <= record.number("expires_at") && until - now <= intent.number("duration_ms")))
        }
        if (!fresh() || !live()) return denied
        val args = buildJsonObject {
            put("request_id", record.getValue("request_id")); put("request_version", record.getValue("request_version"))
            put("beneficiary", record.obj("beneficiary")); put("authority", "USER")
            put("decision", if (approve) "APPROVE" else "REJECT")
            put("allowed_operations", if (approve) intent.getValue("requested_operations") else buildJsonArray {})
            put("valid_until", if (approve) until else 0L); put("allow_rebind", false)
        }
        val digest = PairProof.digest(buildJsonArray { add(record); add(args) }.toString())
        val prepared = ledger.reserveDecision(run, row, route, digest) ?: return denied
        val op = ledger.takeOnce(run, prepared.revision) ?: return denied
        val params = buildJsonObject { put("decision_id", requireNotNull(op.decision)); args.forEach { (k,v) -> put(k,v) } }
        if (!fresh() || !ledger.decisionCurrent(run, row, route, op) || !live()) return Outcome.Unknown
        val reply = send(lease, "approval.decide", params, op.id) {
            ledger.decisionCurrent(run, row, route, op) && live()
        } as? Outcome.Reply ?: return Outcome.Unknown
        val result = reply.body["result"] as? JsonObject ?: return Outcome.Unknown
        val states = if (approve) setOf("APPROVED", "PROVISIONING", "PROVISIONING_FAILED", "READY") else setOf("REJECTED")
        if (!lease.online() || !route.accepts(lease) || result["decision_id"] != params["decision_id"] ||
            result.text("state") !in states || (record - "state").any { (k,v) -> result[k] != v } ||
            result["effective_beneficiary"] != record["effective_beneficiary"]) return Outcome.Unknown
        // Even a matching Request is not a receipt. Leave UNKNOWN for receipt reconciliation.
        return reply
    }

    fun exchange(lease: VerifiedLease, method: String, params: JsonObject, operation: String? = null): Outcome {
        if (method in AlbpSchema.recoveryMethods || operation != null || method == "call.issue") return Outcome.Rejected("UNSUPPORTED_CAPABILITY")
        if (lease is OnlineReview.Selection) return lease.read(method, params)
        // A raw call cannot opt itself into E1 or bypass the trusted pull window.
        if (method == "bridge.health_page" || method == "events.pull") return Outcome.Rejected("UNSUPPORTED_CAPABILITY")
        return send(lease, method, params, operation)
    }

    fun inspect(lease: VerifiedLease, op: AlbpInbox.Operation): AlbpInbox.Operation? {
        if (op.phase != AlbpInbox.Phase.UNKNOWN) return null
        val receipt = op.receipt
        val response = if (receipt == null) exchange(lease, "operation.status", buildJsonObject {
            put("operation_id", op.id)
        }) else exchange(lease, "receipt.get", buildJsonObject { put("receipt_id", receipt) })
        val body = (response as? Outcome.Reply)?.body ?: return null
        if (body["ok"] != JsonPrimitive(true)) return null
        val result = body.obj("result")
        if (receipt == null) return when (result.text("state")) {
            "FAILED" -> if ("receipt_id" in result) null else op.copy(phase = AlbpInbox.Phase.FAILED)
            "COMMITTED" -> if ("error_code" in result) null else op.copy(receipt = result.text("receipt_id"))
            else -> null
        }
        if (result.text("operation_id") != op.id || result.text("receipt_id") != receipt) return null
        if (op.request != null && result["request_id"] != JsonPrimitive(op.request)) return null
        if (op.decision != null && result["decision_id"] != JsonPrimitive(op.decision)) return null
        return op.copy(phase = AlbpInbox.Phase.COMMITTED)
    }

    // D must come from trusted continuous delivery evidence, never inferred from O or H.
    data class Window(val high: Long, val delivered: Long, val oldest: Long) {
        init {
            valid(high in 0L..AlbpSchema.LAST_SEQUENCE && delivered in 0L..high && oldest in 1L..(high + 1))
        }
        fun first(after: Long): Long? {
            valid(after in 0L..9007199254740991L)
            valid(after >= oldest - 1 && after <= delivered && after <= high, "STREAM_GAP")
            return if (after == high) null else after + 1
        }
    }

    fun pull(lease: VerifiedLease, stream: String, window: Window, after: Long, limit: Int): Outcome = try {
        AlbpSchema.limit(JsonPrimitive(limit))
        window.first(after)
        send(lease, "events.pull", buildJsonObject {
            put("stream_id", stream); put("after_sequence", after); put("limit", limit)
        })
    } catch (e: AlbpFault) {
        Outcome.Rejected(e.code)
    }

    // Independent business lease; never obtained from the settings probe.
    sealed interface RecoveryLease : VerifiedLease {
        fun exchangeRecovery(method: String, params: JsonObject, operation: String?, guard: () -> Boolean): JsonObject?
        fun publish(write: () -> Boolean): Boolean
        val connection: String
        val methods: Set<String>
        fun online(): Boolean
        fun authorized(run: StudioRun, source: RecoverySource): Boolean
        fun closed(previousConnection: String): Boolean
    }

    fun recover(ledger: AlbpInbox, run: StudioRun, source: RecoverySource, route: PairRoute,
                lease: RecoveryLease, current: () -> Boolean): StudioRun? {
        if (source != RecoverySource.MANUAL) return null
        val connection = lease.connection
        fun live() = current() && route.peer == run.scope.owner.peer && route.accepts(lease) &&
            lease.online() && connection == lease.connection && lease.authorized(run, source) &&
            "context.binding_status" in lease.methods
        if (!live()) return null
        return ledger.controlled(run, source, connection, ::live, lease::closed, lease::publish, lease.methods) { method, params, op, guard ->
            val body = lease.exchangeRecovery(method, params, op, guard)
            when {
                body == null -> null
                body["ok"] == JsonPrimitive(true) -> body.obj("result")
                method == "operation.status" && body.obj("error").text("code") == "NOT_FOUND" ->
                    buildJsonObject { put("state", "UNKNOWN") }
                body.obj("error").text("code") in setOf("NOT_FOUND", "TEMPORARILY_UNAVAILABLE", "BUSY",
                    "OPERATION_PENDING", "SCOPE_DENIED", "UNSUPPORTED_CAPABILITY") -> null
                else -> throw AlbpFault(body.obj("error").text("code"))
            }
        }
    }

    private fun send(lease: VerifiedLease, method: String, params: JsonObject, operation: String? = null,
                     connection: String? = null, beforeExchange: () -> Boolean = { true }): Outcome {
        // Initial hello lives in AlbpProbe; the exchange path always needs a paired lease.
        if (lease.profile != AlbpSchema.PROFILE) return Outcome.Rejected("UNSUPPORTED_PROFILE")
        // Pairing and MCP ticket issuance are private to their respective state machines.
        if (method in setOf("pairing.begin", "pairing.confirm", "call.issue")) return Outcome.Rejected("UNSUPPORTED_CAPABILITY")
        if (lease.generation < 1) return Outcome.Rejected("PAIRING_REQUIRED")
        val bytes = try {
            AlbpWire.encodeRequest(buildJsonObject {
                put("protocol_version", "ALBP/1")
                put("profile", AlbpSchema.PROFILE)
                put("source", "STUDIO")
                put("source_instance_id", lease.studio)
                put("target_instance_id", lease.lab)
                put("pairing_id", lease.pairing)
                put("pairing_generation", lease.generation)
                put("rpc_id", UUID.randomUUID().toString())
                if (connection != null) put("connection_id", connection)
                put("method", method)
                put("params", params)
                if (operation != null) put("operation_id", operation)
            })
        } catch (e: AlbpFault) {
            return Outcome.Rejected(e.code)
        }
        val request = AlbpWire.request(bytes)
        if (lease is ReviewLease && !lease.online()) return Outcome.Rejected("SCOPE_DENIED")
        val bridge = lease.authorizedBridge(method, request.obj("params"), operation)
            ?: return Outcome.Rejected("SCOPE_DENIED")
        return try {
            if (!beforeExchange() || (lease is ReviewLease && !lease.online())) return Outcome.Unknown
            val reply = bridge.exchange(bytes) ?: return Outcome.Unknown
            Outcome.Reply(AlbpWire.response(request, reply))
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: AlbpFault) {
            if (method in setOf("bridge.health", "bridge.health_page") && e.code == "PAYLOAD_TOO_LARGE")
                Outcome.Rejected(e.code) else Outcome.Unknown
        } catch (_: Exception) {
            // A lost or malformed reply is not evidence of failure. Never replay here.
            Outcome.Unknown
        }
    }

    // One serialized worker per verified lease. One explicit step = at most one RPC.
    // No inbox or ACK handle. Absence from a snapshot is not cleanup evidence.
    class Discovery(private val lease: VerifiedLease, private val limit: Int = 32) {
        private val scope = scopeNow()
        private fun scopeNow() = listOf(lease.profile, lease.studio, lease.lab, lease.pairing, lease.generation.toString())
        private var paged: Boolean? = null
        private var cursor: String? = null
        private var state: String? = null
        private val seen = mutableSetOf<String>()
        private val pending = linkedMapOf<String, JsonObject>()
        var known: Map<String, JsonObject> = emptyMap()
            private set
        var complete: Map<String, JsonObject>? = null
            private set
        var rescan = false
            private set
        fun remind() { rescan = true }
        private fun reset() {
            cursor = null; state = null; pending.clear(); seen.clear()
        }
        fun step(): Outcome {
            if (scope != scopeNow()) return Outcome.Rejected("PAIRING_STALE")
            if (limit !in 1..32) return Outcome.Rejected("INVALID_ARGUMENT")
            if (paged == null) {
                val caps = exchange(lease, "bridge.capabilities", buildJsonObject {})
                if (caps is Outcome.Reply && "result" in caps.body) {
                    paged = JsonPrimitive("bridge.health_page") in caps.body.obj("result").getValue("methods").jsonArray
                }
                return caps
            }
            if (cursor == null) { complete = null; rescan = false }
            val reply = if (paged == true) send(lease, "bridge.health_page", buildJsonObject {
                put("limit", limit); cursor?.let { put("cursor", it) }
            }) else exchange(lease, "bridge.health", buildJsonObject {})
            if (reply === Outcome.Unknown) return reply // retain position for explicit retry
            val code = when (reply) {
                is Outcome.Rejected -> reply.code
                is Outcome.Reply -> (reply.body["error"] as? JsonObject)?.text("code")
                else -> null
            }
            if (code != null) {
                reset()
                if (code == "PAYLOAD_TOO_LARGE" && paged == false) {
                    paged = null
                    return Outcome.Rejected("HEALTH_PAGING_REQUIRED")
                }
                if (code != "CURSOR_EXPIRED") paged = null
                return reply
            }
            val page = (reply as Outcome.Reply).body.obj("result")
            val rows = page.getValue("streams").jsonArray.map { it.jsonObject }
            val next = page["next_cursor"]?.jsonPrimitive?.content
            val last = pending.keys.lastOrNull()
            if ((state != null && state != page.text("state")) || (next != null && !seen.add(next)) ||
                (last != null && rows.first().text("stream_id") <= last)) {
                reset()
                return Outcome.Rejected("INVALID_ARGUMENT")
            }
            state = page.text("state")
            for (row in rows) pending[row.text("stream_id")] = row
            cursor = next
            if (next == null) {
                complete = pending.toMap()
                known = known + pending
                reset()
            }
            return reply
        }
    }

    // Codec only. Native owner retains the original request and terminal tombstone;
    // confirm requires a fresh verified status lookup. Never bind, sign or send here.
    class PairingRetry(original: ByteArray) {
        private val request = AlbpWire.request(original)
        private val method = request.text("method")
        private val used = mutableSetOf(request.text("rpc_id"))
        private var revoked = false
        private var expired = false
        private var awaiting: JsonObject? = null
        fun receive(bytes: ByteArray): JsonObject {
            val sent = awaiting ?: throw AlbpFault("INVALID_ARGUMENT")
            val reply = AlbpWire.response(sent, bytes)
            awaiting = null
            val error = (reply["error"] as? JsonObject)?.text("code")
            if (error == "PAIRING_REVOKED" || (method == "pairing.revoke" && "result" in reply)) revoked = true
            if (error == "CHALLENGE_EXPIRED") expired = true
            return reply
        }
        init {
            valid(request.text("source") == "STUDIO" && method in setOf("pairing.begin", "pairing.confirm", "pairing.revoke"))
        }
        fun prepare(rpc: String, verifiedState: String, challengeLive: Boolean, candidate: ByteArray? = null): ByteArray {
            valid(verifiedState in setOf("PENDING", "PAIRED", "EXPIRED", "REVOKED"))
            if (verifiedState == "REVOKED") { revoked = true; awaiting = null }
            valid(!revoked || method == "pairing.revoke", "PAIRING_REVOKED")
            if (verifiedState == "EXPIRED" || (verifiedState == "PENDING" && !challengeLive)) {
                expired = true
                awaiting = null
            }
            valid(!expired || method == "pairing.revoke", "CHALLENGE_EXPIRED")
            if (candidate != null) valid((AlbpWire.request(candidate) - "rpc_id") == (request - "rpc_id"), "IDEMPOTENCY_CONFLICT")
            val bytes = AlbpWire.encodeRequest(JsonObject(request + ("rpc_id" to JsonPrimitive(rpc))))
            valid(used.add(rpc))
            awaiting = AlbpWire.request(bytes)
            return bytes
        }
    }
}
