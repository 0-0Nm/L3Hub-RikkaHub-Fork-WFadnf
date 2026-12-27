package me.rerere.rikkahub.data.agentlab

import kotlinx.serialization.json.*

// Process-local abuse bound only, not a trust decision.
internal class InitialHello {
    private var next = 0L
    private val recent = linkedMapOf<String, Long>()

    @Synchronized
    fun reply(bytes: ByteArray, now: Long, paired: ((JsonObject) -> JsonObject)? = null, instance: () -> String): ByteArray {
        var rpc = "invalid"
        return try {
            val raw = AlbpJson.read(bytes)
            raw["rpc_id"]?.let { AlbpSchema.id(it); rpc = raw.text("rpc_id") }
            val q = AlbpWire.request(bytes)
            valid(q.text("source") == "LAB", "CALLER_UNTRUSTED")
            val method = q.text("method")
            if (method == "bridge.hello") {
                valid(now >= next, "BUSY")
                next = now + 500L
            }
            if (method == "pairing.status" || method == "pairing.revoke") {
                val body = paired?.invoke(q) ?: throw AlbpFault("PAIRING_REQUIRED")
                return AlbpWire.encodeResponse(q, envelope(rpc, true, body))
            }
            valid(method == "bridge.hello", "PAIRING_REQUIRED")
            val challenge = q.obj("params").text("challenge")
            recent.entries.removeAll { it.value <= now }
            valid(challenge !in recent, "PROOF_INVALID")
            if ("pairing_id" in q) {
                val body = paired?.invoke(q) ?: throw AlbpFault("PAIRING_REQUIRED")
                recent[challenge] = now + 120_000L
                return AlbpWire.encodeResponse(q, envelope(rpc, true, body))
            }
            val local = instance()
            valid(q.text("source_instance_id") != local, "INSTANCE_CHANGED")
            valid("target_instance_id" !in q || q.text("target_instance_id") == local, "INSTANCE_CHANGED")
            recent[challenge] = now + 120_000L
            AlbpWire.encodeResponse(q, envelope(rpc, true, buildJsonObject {
                put("role", "STUDIO")
                put("instance_id", local)
            }))
        } catch (e: AlbpFault) {
            errorReply(rpc, e.code)
        } catch (_: Exception) {
            errorReply(rpc, "TEMPORARILY_UNAVAILABLE")
        }
    }

    private fun errorReply(rpc: String, code: String) = AlbpJson.write(envelope(rpc, false, buildJsonObject {
        put("code", code)
        put("action", AlbpWire.action(code))
    }))

    private fun envelope(rpc: String, ok: Boolean, body: JsonObject) = buildJsonObject {
        put("protocol_version", "ALBP/1")
        put("profile", AlbpSchema.PROFILE)
        put("rpc_id", rpc)
        put("ok", ok)
        put(if (ok) "result" else "error", body)
    }
}
