package me.rerere.rikkahub.data.agentlab

import kotlinx.serialization.json.*
import java.security.MessageDigest

/** Native-only snapshot of verified pairing, registered run and tracked operations.
 * Never derive from conversation/model text or wire claims. The caller holds the
 * authenticated lease and serializes lifecycle changes for the whole call.
 * External identifiers are opaque, case-sensitive ASCII.
 */
internal data class AlbpRoute(
    val profile: String, val studio: String, val pairing: String, val stream: String,
    val peer: Peer, val tasks: Map<Attempt, LocalTask>,
)

internal data class LocalTask(val owner: Owner, val operations: Set<String>)

// through is a candidate for this pull only, never a processing receipt.
internal data class PullProgress(val through: Long?, val accepted: Int, val stop: String?)

internal class AlbpReceiver(private val inbox: AlbpInbox) {
    // IO thread, original locally issued request and authenticated reply only.
    // No transport, ACK dispatch, grant, scheduling or model invocation.
    fun receive(route: AlbpRoute, request: ByteArray, reply: ByteArray): PullProgress {
        var through: Long? = null
        var accepted = 0
        fun stop(code: String) = PullProgress(through, accepted, code)
        try {
            val page = OperationPage.decode(route, request, reply)
            val prefix = inbox.trustedPrefix(route) ?: return stop("UNBOUND")
            var cursor = page.after
            if (cursor > prefix || page.high < prefix) return stop("STREAM_GAP")
            for (event in page.entries()) {
                if (event.sequence <= cursor) return PullProgress(null, accepted, "EVENT_CONFLICT")
                if (event.sequence != cursor + 1) return stop("STREAM_GAP")
                when (val receipt = inbox.receive(route.tasks.getValue(event.attempt).owner, event)) {
                    Receipt.Invalid -> return stop("INVALID_ARGUMENT")
                    Receipt.Unbound -> return stop("UNBOUND")
                    Receipt.Conflict -> return stop("EVENT_CONFLICT")
                    is Receipt.Ack -> {
                        if (receipt.contiguousThrough < event.sequence) return stop("STREAM_GAP")
                        // Filling a gap can release older buffered rows. Never credit
                        // successors not yet validated in this pull.
                        cursor = event.sequence
                        through = cursor
                        accepted++
                    }
                }
            }
            if (page.more != (cursor < page.high) || (page.more && accepted == 0)) return stop("STREAM_GAP")
            return PullProgress(through, accepted, null)
        } catch (e: AlbpFault) {
            return stop(e.code)
        } catch (_: android.database.sqlite.SQLiteException) {
            // The failing transaction earns no credit. Reconcile before retry.
            return stop("STORAGE_FAILURE")
        }
    }
}

internal class OperationPage private constructor(
    private val route: AlbpRoute, private val events: JsonArray,
    val after: Long, val high: Long, val more: Boolean,
) {
    companion object {
        fun decode(route: AlbpRoute, request: ByteArray, reply: ByteArray): OperationPage {
            valid(route.profile == AlbpSchema.PROFILE, "UNSUPPORTED_PROFILE")
            val q = AlbpWire.request(request)
            val params = q.obj("params")
            val peer = route.peer
            valid(q.text("method") == "events.pull" && q.text("source") == "STUDIO" &&
                q.text("source_instance_id") == route.studio &&
                q.text("target_instance_id") == peer.instance && q.text("pairing_id") == route.pairing &&
                q.number("pairing_generation") == peer.generation && params.text("stream_id") == route.stream,
                "SCOPE_DENIED")
            // Wire checks RPC, frame, limit, and every event's direction, endpoints,
            // generation, pairing, stream, required keys and upper sequence bound.
            val r = AlbpWire.response(q, reply)
            if ("error" in r) throw AlbpFault("PULL_REJECTED")
            val result = r.obj("result")
            return OperationPage(route, result.getValue("events").jsonArray, params.number("after_sequence"),
                result.number("high_water"), result.getValue("has_more").jsonPrimitive.boolean)
        }
    }

    fun entries(): Sequence<Envelope> = events.asSequence().map { raw ->
        val e = raw.jsonObject
        val signal = when (e.text("event_type")) {
            "workspace.requested" -> Signal.WORKSPACE_REQUESTED
            "operation.committed" -> Signal.RESULT_OFFERED
            "operation.failed" -> Signal.FAILURE_REPORTED
            else -> throw AlbpFault("UNSUPPORTED_CAPABILITY")
        }
        // The wire tuple is only a lookup key. The ledger checks the native owner again.
        val attempt = Attempt(e.text("task_id"), e.text("run_id"))
        val local = route.tasks[attempt] ?: throw AlbpFault("SCOPE_DENIED")
        valid(local.owner.peer == route.peer, "SCOPE_DENIED")
        val op = e["operation_id"]?.let { e.text("operation_id") }
        // A request correlation is evidence, not permission to accept operation results.
        if (signal != Signal.WORKSPACE_REQUESTED) valid(op != null && op in local.operations, "SCOPE_DENIED")
        val hint = OperationHint(route.studio, route.pairing, e.text("correlation_id"), e.number("created_at"),
            e["expires_at"]?.let { e.number("expires_at") }, op, e["receipt_id"]?.let { e.text("receipt_id") },
            e["request_id"]?.let { e.text("request_id") })
        valid(hint.validFor(signal) && e.number("sequence") > 0)
        // Supported payload is strictly {}. Include every optional reference but
        // ignore key ordering and whitespace when detecting changed evidence.
        val bytes = JsonObject(e.toSortedMap()).toString().toByteArray(Charsets.UTF_8)
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
            (it.toInt() and 255).toString(16).padStart(2, '0')
        }
        Envelope(attempt, route.stream, e.number("sequence"), e.text("event_id"), signal, digest, hint)
    }
}
