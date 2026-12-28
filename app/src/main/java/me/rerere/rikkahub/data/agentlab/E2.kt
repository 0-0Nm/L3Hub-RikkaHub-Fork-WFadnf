package me.rerere.rikkahub.data.agentlab

import kotlinx.serialization.json.*
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

// Separate strict codec: no wider method vocabulary or optional connection on legacy business calls.
internal class E2(val t: String, val k: JsonObject, private val elapsed: () -> Long,
                  private val utc: () -> Long, private val alive: () -> Boolean) {
    companion object {
        const val START = "bridge.verification_start"
        const val REVERSE = "bridge.verification_reverse"
        const val STATUS = "bridge.verification_status"
        const val CONFIRM = "bridge.verification_confirm"
        const val CAPS = "bridge.capabilities"
        const val CLOSE = "bridge.connection_close"
        private fun validateIds(ids: JsonObject) {
            valid(ids.keys == setOf("connection_id", "verification_id") && ids.values.toSet().size == 2)
            for (key in ids.keys) {
                val id = ids.text(key)
                valid(UUID.fromString(id).let { it.toString() == id && it.version() == 4 && it.variant() == 2 })
            }
        }
        fun closeIds(t: String, q: JsonObject): JsonObject {
            AlbpSchema.fields("protocol_version" to AlbpSchema.version, "profile" to AlbpSchema.profile,
                "rpc_id" to AlbpSchema.id, "source" to AlbpSchema.one("LAB"),
                "source_instance_id" to AlbpSchema.id, "target_instance_id" to AlbpSchema.id,
                "pairing_id" to AlbpSchema.id, "pairing_generation" to AlbpSchema.generation,
                "method" to AlbpSchema.one(CLOSE), "params" to AlbpSchema.objectOnly)(q)
            PairProof.match(t, q, true)
            return q.obj("params").also { validateIds(it) }
        }
        private fun uuid() = UUID.randomUUID().toString()
        fun fresh() = buildJsonObject {
            put("connection_id", uuid()); put("verification_id", uuid())
            put("forward_challenge", Base64.getUrlEncoder().withoutPadding().encodeToString(
                ByteArray(32).also { SecureRandom().nextBytes(it) }))
        }
        fun envelope(rpc: String, result: JsonObject?, code: String = "AUTH_CHANGED") = AlbpJson.write(buildJsonObject {
            put("protocol_version", "ALBP/1"); put("profile", AlbpSchema.PROFILE); put("rpc_id", rpc)
            put("ok", result != null)
            if (result != null) put("result", result) else putJsonObject("error") {
                put("code", code); put("action", AlbpWire.action(code))
            }
        })
        private fun decode(value: String): ByteArray {
            val bytes = Base64.getUrlDecoder().decode(value)
            valid(Base64.getUrlEncoder().withoutPadding().encodeToString(bytes) == value, "PROOF_INVALID")
            return bytes
        }
    }
    private val p = t.lines()
    private val start = elapsed()
    private val wall = utc()
    private val f = k.text("forward_challenge")
    val ids = JsonObject(k - "forward_challenge")
    private val c = listOf("ALBP/1", AlbpSchema.PROFILE, "E2.1", PairProof.digest(t), p[3], p[4], p[1], p[2],
        ids.text("connection_id"), ids.text("verification_id"), f).joinToString("\n")
    private var forward: JsonObject? = null
    private var receipt: JsonObject? = null
    @Volatile private var acceptedAt: Long? = null
    var methods: Set<String> = emptySet()
        private set

    fun capabilities(body: JsonObject): String {
        val label = OnlineCheck.summarize(body)
        methods = body.getValue("methods").jsonArray.map { it.jsonPrimitive.content }.toSet()
        return label
    }

    // Evidence time is the start of the correlated RPC, never the time a queued reply is applied.
    fun heartbeat(sent: Long) {
        checkLive()
        val old = checkNotNull(acceptedAt)
        val now = elapsed()
        check(sent in old..now && now - old < 30000L && now - sent < 5000L)
        acceptedAt = sent
    }
    init {
        valid(p.size == 9 && p[0] == "ALBP/1" && p[3] != p[4])
        validateIds(ids)
        valid(decode(f).size == 32 && f !in p.takeLast(2))
    }
    fun remaining(): Long {
        val online = acceptedAt
        if (online != null) return 30000L - (elapsed() - online)
        val window = 60000L - (elapsed() - start)
        return minOf(window, receipt?.let { it.number("expires_at") - utc() } ?: window)
    }
    fun checkLive() {
        valid(alive(), "AUTH_CHANGED")
        val now = elapsed()
        val online = acceptedAt
        if (online != null) {
            valid(now - online in 0L until 30000L, "AUTH_CHANGED")
            return
        }
        val age = now - start
        val time = utc()
        valid(age in 0L until 60000L && time >= wall && kotlin.math.abs(time - wall - age) < 1000L, "CHALLENGE_EXPIRED")
        receipt?.let { valid(time in it.number("issued_at") until it.number("expires_at"), "CHALLENGE_EXPIRED") }
    }
    fun request(method: String, params: JsonObject): JsonObject = buildJsonObject {
        valid(method in setOf(START, STATUS, CONFIRM, CAPS, CLOSE))
        if (method == CAPS) valid(acceptedAt != null && params.isEmpty())
        put("protocol_version", "ALBP/1"); put("profile", AlbpSchema.PROFILE); put("rpc_id", uuid())
        put("source", "STUDIO"); put("source_instance_id", p[3]); put("target_instance_id", p[4])
        put("pairing_id", p[1]); put("pairing_generation", p[2].toLong())
        put("method", method); put("params", params)
        if (method == CAPS) put("connection_id", ids.getValue("connection_id"))
    }
    fun incoming(q: JsonObject): JsonObject {
        val method = q.text("method")
        valid(method in setOf(REVERSE, CAPS))
        AlbpSchema.id(q.getValue("rpc_id"))
        PairProof.match(t, q, true)
        val expected = buildJsonObject {
            put("protocol_version", "ALBP/1"); put("profile", AlbpSchema.PROFILE); put("rpc_id", q.getValue("rpc_id"))
            put("source", "LAB"); put("source_instance_id", p[4]); put("target_instance_id", p[3])
            put("pairing_id", p[1]); put("pairing_generation", p[2].toLong())
            put("method", method); put("params", q.obj("params"))
            if (method == CAPS) put("connection_id", ids.getValue("connection_id"))
        }
        valid(q == expected)
        return q.obj("params")
    }
    fun result(q: JsonObject, raw: ByteArray): JsonObject {
        val r = AlbpJson.read(raw)
        if (r["ok"] == JsonPrimitive(false)) {
            valid(r.keys == setOf("protocol_version", "profile", "rpc_id", "ok", "error") &&
                listOf("rpc_id", "protocol_version", "profile").all { r[it] == q[it] })
            throw AlbpFault(AlbpWire.checkedError(r.obj("error")))
        }
        val body = r.obj("result")
        valid(r == AlbpJson.read(envelope(q.text("rpc_id"), body)))
        return body
    }
    private fun verify(key: String, input: String, proof: String) {
        valid(decode(proof).size in 8..72, "PROOF_INVALID")
        PairProof.verifySignature(key, input, proof)
    }
    fun forward(body: JsonObject) {
        checkLive()
        valid(acceptedAt == null && body - "proof" - "reverse_challenge" == k)
        AlbpSchema.string(body.getValue("reverse_challenge"))
        AlbpSchema.string(body.getValue("proof"))
        val b = body.text("reverse_challenge")
        valid(decode(b).size == 32 && b != f && b !in p.takeLast(2), "PROOF_INVALID")
        valid(forward == null || forward == body, "IDEMPOTENCY_CONFLICT")
        verify(p[6], "LAB-FORWARD\n$c\n$b", body.text("proof"))
        forward = body
        checkLive()
    }
    fun reverseInput() = "STUDIO-REVERSE\n$c\n${checkNotNull(forward).text("reverse_challenge")}"
    fun reverse(params: JsonObject, sign: (String) -> String): JsonObject {
        valid("proof" !in params)
        val base = params - "forward_proof"
        forward(JsonObject(base + ("proof" to params.getValue("forward_proof"))))
        val proof = sign(reverseInput())
        checkLive()
        return JsonObject(base + ("proof" to JsonPrimitive(proof)))
    }
    private fun evidence() = checkNotNull(forward).let { it - "proof" }
    fun status(body: JsonObject): Boolean {
        checkLive()
        valid(acceptedAt == null)
        val state = body.text("verification_state")
        val common = buildJsonObject {
            evidence().forEach { (key, value) -> put(key, value) }
            put("studio_instance_id", p[3]); put("lab_instance_id", p[4]); put("pairing_id", p[1])
            put("pairing_generation", p[2].toLong()); put("verification_state", state)
        }
        if (state == "PENDING") {
            valid(body == common && receipt == null)
            return false
        }
        valid(state == "VERIFIED" && body - "issued_at" - "expires_at" - "proof" == common, "PROOF_INVALID")
        valid(receipt == null || receipt == body, "IDEMPOTENCY_CONFLICT")
        AlbpSchema.n(body.getValue("issued_at")); AlbpSchema.n(body.getValue("expires_at"))
        valid(body.number("expires_at") - body.number("issued_at") in 1L..60000L, "CHALLENGE_EXPIRED")
        AlbpSchema.string(body.getValue("proof"))
        verify(p[6], "LAB-RECEIPT\n${suffix(body)}", body.text("proof"))
        receipt = body
        checkLive()
        return true
    }
    private fun suffix(r: JsonObject) = "$c\n${r.text("reverse_challenge")}\nVERIFIED\n${r.number("issued_at")}\n${r.number("expires_at")}"
    private fun hash(r: JsonObject) = MessageDigest.getInstance("SHA-256").digest(decode(r.text("proof")))
        .joinToString("") { "%02x".format(it) }
    fun acceptInput(): String {
        val r = checkNotNull(receipt)
        return "STUDIO-ACCEPT\n${suffix(r)}\n${hash(r)}"
    }
    fun confirmation(reverse: JsonObject, proof: String): JsonObject {
        checkLive()
        valid(acceptedAt == null && reverse - "proof" == evidence())
        verify(p[5], reverseInput(), reverse.text("proof"))
        verify(p[5], acceptInput(), proof)
        checkLive()
        return JsonObject(evidence() + mapOf("receipt_hash" to JsonPrimitive(hash(checkNotNull(receipt))),
            "proof" to JsonPrimitive(proof)))
    }
    fun confirmed(reply: JsonObject) {
        valid(acceptedAt == null && receipt != null && reply == JsonObject(ids + mapOf(
            "verification_state" to JsonPrimitive("VERIFIED"), "accepted" to JsonPrimitive(true))))
        val now = elapsed()
        checkLive()
        acceptedAt = now
    }
}

// Shared handshake; the caller decides whether to retain the live binding. Lost replies may be retried on the same healthy binding, never after timeout.
internal fun E2.discover(local: (String, JsonObject) -> JsonObject, send: (ByteArray) -> ByteArray?,
                         pause: (Long) -> Unit): String {
    fun rpc(method: String, params: JsonObject): JsonObject? {
        checkLive()
        val q = request(method, params)
        val reply = send(AlbpJson.write(q))
        checkLive()
        return reply?.let { result(q, it) }
    }
    local("register", k)
    val first = checkNotNull(rpc(E2.START, k))
    forward(first)
    var confirm: JsonObject? = null
    for (delay in listOf(250L, 500L, 1000L, 2000L, 4000L, 8000L, 12000L, 16000L)) {
        checkLive()
        pause(minOf(delay, remaining().coerceAtLeast(0L)))
        val state = rpc(E2.STATUS, k) ?: continue
        if (!status(state)) continue
        val bundle = local("prepare", buildJsonObject { put("first", first); put("status", state) })
        val next = confirmation(bundle.obj("reverse"), bundle.text("accept"))
        valid(confirm == null || confirm == next)
        confirm = next
        val ack = rpc(E2.CONFIRM, next) ?: continue
        confirmed(ack)
        local("online", ack)
        val empty = buildJsonObject {}
        local("check", empty)
        // Lab activates asynchronously after confirm. Retry only explicit not-ready on this K.
        var retries = 0
        var caps: JsonObject? = null
        while (caps == null) {
            try {
                caps = checkNotNull(rpc(E2.CAPS, empty))
            } catch (e: AlbpFault) {
                if (e.code != "TEMPORARILY_UNAVAILABLE" || retries >= 4) throw e
                pause(250L shl retries++)
                local("check", empty)
            }
        }
        val snapshot = capabilities(checkNotNull(caps))
        local("check", empty)
        checkLive()
        return snapshot
    }
    throw AlbpFault("BUSY")
}
