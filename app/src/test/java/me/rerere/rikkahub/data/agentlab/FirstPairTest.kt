package me.rerere.rikkahub.data.agentlab

import kotlinx.serialization.json.*
import me.rerere.rikkahub.data.agentlab.PairProof.Next
import org.junit.Assert.*
import org.junit.Test
import java.security.*
import java.security.spec.ECGenParameterSpec
import java.util.Base64

class FirstPairTest {
    @Test fun confirmationRequiresFreshMatchingDecisionAndNeverReplaysUnknown() {
        fun next(state: String = "PENDING", sent: Boolean = false, refused: Boolean = false,
                 live: Boolean = true, approval: String? = "digest", paired: Boolean = false) =
            PairProof.next(state, paired, sent, refused, live, "digest", approval)
        assertEquals(Next.ASK, next(approval = null))
        assertEquals(Next.CONFIRM, next())
        assertEquals(Next.STATUS_ONLY, next(approval = "old"))
        assertEquals(Next.STATUS_ONLY, next(sent = true))
        assertEquals(Next.STATUS_ONLY, next(live = false))
        assertEquals(Next.ASK, next(sent = true, refused = true, approval = null))
        assertEquals(Next.CONFIRM, next(sent = true, refused = true))
        assertEquals(Next.RECORDED, next("PAIRED", sent = true, live = false))
        assertEquals(Next.STOP, next("PAIRED"))
        assertEquals(Next.STOP, next(paired = true, sent = true))
        for (state in listOf("REVOKED", "EXPIRED", "UNKNOWN")) {
            assertEquals(Next.STOP, next(state, sent = true, refused = true))
        }
    }

    @Test fun strictLifetime() {
        fun live(now: Long, boot: Long = 3, wall: Long = 400) = PairProof.live(100, now, 3, boot, 120400, wall)
        assertTrue(live(120099))
        assertFalse(live(120100))
        assertFalse(live(99))
        assertFalse(live(101, 4))
        assertFalse(live(101, wall = 120400))
        assertFalse(live(101, wall = 399))
    }

    @Test fun proofBindsRoleOrderAndBothInstances() {
        val generator = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
        val lab = generator.generateKeyPair()
        fun encode(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        val studio = generator.generateKeyPair()
        val s = encode(studio.public.encoded)
        val l = encode(lab.public.encoded)
        val a = encode(ByteArray(32))
        val b = encode(ByteArray(32) { 1 })
        val begin = buildJsonObject {
            put("source_instance_id", "studio")
            put("target_instance_id", "lab")
            put("params", buildJsonObject { put("studio_key", s); put("studio_nonce", a) })
        }
        val t = "ALBP/1\npair\n1\nstudio\nlab\n$s\n$l\n$a\n$b"
        fun answer(message: String) = buildJsonObject {
            put("pairing_id", "pair"); put("pairing_generation", 1)
            put("lab_key", l); put("lab_nonce", b)
            put("proof", encode(Signature.getInstance("SHA256withECDSA").run {
                initSign(lab.private); update(message.toByteArray()); sign()
            }))
        }
        assertEquals(t, PairProof.verify(begin, answer("L\n$t")))
        assertEquals(64, PairProof.digest(t).length)
        val base = buildJsonObject {
            put("protocol_version", "ALBP/1"); put("profile", "1-draft2"); put("source", "STUDIO")
        }
        val start = JsonObject(base + begin + buildJsonObject {
            put("method", "pairing.begin"); put("rpc_id", "r1"); put("operation_id", "op1")
        })
        val pending = buildJsonObject {
            put("begin", start)
            put("answer", buildJsonObject {
                put("protocol_version", "ALBP/1"); put("profile", "1-draft2"); put("rpc_id", "r1"); put("ok", true)
                put("result", JsonObject(answer("L\n$t") + ("expires_at" to JsonPrimitive(120000))))
            })
        }
        val confirm = JsonObject(base + buildJsonObject {
            put("source_instance_id", "studio"); put("target_instance_id", "lab")
            put("method", "pairing.confirm"); put("rpc_id", "r2"); put("operation_id", "op2")
            put("pairing_id", "pair"); put("pairing_generation", 1)
            put("params", buildJsonObject {
                put("proof", encode(Signature.getInstance("SHA256withECDSA").run {
                    initSign(studio.private); update("S\n$t".toByteArray()); sign()
                }))
            })
        })
        fun saved(c: JsonObject) = JsonObject(pending + ("confirm" to c))
        assertEquals(t, PairProof.pinned(pending, "studio", s, allowPending = true))
        assertTrue(runCatching { PairProof.pinned(pending, "studio", s) }.isFailure)
        assertEquals(t, PairProof.pinned(saved(confirm), "studio", s))
        assertTrue(runCatching { PairProof.pinned(saved(confirm), "other", s) }.isFailure)
        assertTrue(runCatching { PairProof.pinned(saved(confirm), "studio", l) }.isFailure)
        for ((field, value) in mapOf("pairing_generation" to JsonPrimitive(2), "operation_id" to JsonPrimitive("op1"),
            "target_instance_id" to JsonPrimitive("other"), "params" to buildJsonObject { put("proof", a) })) {
            assertTrue(runCatching { PairProof.pinned(saved(JsonObject(confirm + (field to value))), "studio", s) }.isFailure)
        }
        val challenge = encode(ByteArray(32) { 2 })
        val q = buildJsonObject {
            put("source", "STUDIO"); put("source_instance_id", "studio"); put("target_instance_id", "lab")
            put("pairing_id", "pair"); put("pairing_generation", 1); put("method", "bridge.hello")
            put("params", buildJsonObject { put("challenge", challenge) })
        }
        fun result(message: String) = buildJsonObject {
            put("role", "LAB"); put("instance_id", "lab"); put("proof", answer(message).getValue("proof"))
        }
        val signed = result("L\n$t\n$challenge")
        PairProof.labHello(t, q, signed)
        val paired = buildJsonObject { put("state", "PAIRED"); put("generation", 1) }
        var calls = 0
        fun attempt(check: OnlineCheck, status: JsonObject = paired, current: () -> Boolean = { true }) =
            check.discover(t, q, signed, status, current) { calls++; buildJsonObject {} }
        val one = OnlineCheck { true }
        assertTrue(attempt(one).contains("未查询能力"))
        assertTrue(runCatching { attempt(one) }.isFailure)
        assertTrue(runCatching { attempt(OnlineCheck { false }) }.isFailure)
        assertTrue(runCatching { attempt(OnlineCheck { true }.also { it.close() }) }.isFailure)
        for (changed in listOf("generation" to JsonPrimitive(2), "state" to JsonPrimitive("REVOKED"))) {
            assertTrue(runCatching { attempt(OnlineCheck { true }, JsonObject(paired + changed)) }.isFailure)
        }
        var reads = 0
        assertTrue(runCatching { attempt(OnlineCheck { true }) { ++reads == 1 } }.isFailure)
        assertEquals(0, calls)
        for (bad in listOf("L\n$t", "S\n$t\n$challenge", "L\n$t\n$a", "L\n$t\n$challenge\n")) {
            assertTrue(runCatching { PairProof.labHello(t, q, result(bad)) }.isFailure)
        }
        val reverse = JsonObject(q + mapOf("source" to JsonPrimitive("LAB"),
            "source_instance_id" to JsonPrimitive("lab"), "target_instance_id" to JsonPrimitive("studio")))
        PairProof.match(t, reverse, true)
        assertTrue(runCatching { PairProof.match(t, q, true) }.isFailure)
        for (field in listOf("source_instance_id", "target_instance_id", "pairing_id", "pairing_generation")) {
            val different = if (field == "pairing_generation") JsonPrimitive(2) else JsonPrimitive("other")
            val changed = JsonObject(reverse + (field to different))
            assertTrue(runCatching { PairProof.match(t, changed, true) }.isFailure)
        }
        for (bad in listOf("S\n$t", "L\n$t\n", "L\n${t.replace("studio", "other")}", "L\n${t.replace("lab", "other")}")) {
            assertTrue(runCatching { PairProof.verify(begin, answer(bad)) }.isFailure)
        }
    }

    @Test fun revokeBypassesHelloCooldownAndRetryUsesCurrentRpc() {
        val service = InitialHello()
        var revoked = false
        fun exchange(method: String, rpc: String, now: Long): JsonObject {
            val q = buildJsonObject {
                put("protocol_version", "ALBP/1"); put("profile", "1-draft2"); put("rpc_id", rpc)
                put("source", "LAB"); put("source_instance_id", "lab"); put("target_instance_id", "studio")
                put("pairing_id", "pair"); put("pairing_generation", 1); put("method", method)
                if (method == "pairing.revoke") put("operation_id", "revoke")
                put("params", buildJsonObject {
                    if (method == "bridge.hello") put("challenge", "A".repeat(42) + if (revoked) "E" else "A")
                })
            }
            val bytes = service.reply(AlbpWire.encodeRequest(q), now, paired = { req ->
                when (req.text("method")) {
                    "pairing.revoke" -> { revoked = true; buildJsonObject { put("state", "REVOKED") } }
                    "bridge.hello" -> {
                        if (revoked) throw AlbpFault("PAIRING_REVOKED")
                        buildJsonObject { put("role", "STUDIO"); put("instance_id", "studio"); put("proof", "AA") }
                    }
                    else -> throw AssertionError()
                }
            }) { throw AssertionError() }
            return AlbpWire.response(q, bytes)
        }
        assertTrue("result" in exchange("bridge.hello", "a", 0))
        assertEquals("PROOF_INVALID", exchange("bridge.hello", "b", 500).obj("error").text("code"))
        for (rpc in listOf("c", "d")) {
            assertEquals("REVOKED", exchange("pairing.revoke", rpc, 501).obj("result").text("state"))
        }
        assertEquals("PAIRING_REVOKED", exchange("bridge.hello", "e", 1000).obj("error").text("code"))
        assertEquals("PAIRING_REQUIRED", exchange("bridge.health", "f", 1001).obj("error").text("code"))
    }

    @Test fun loopbackDeclarationIsNotBusinessScope() {
        val body = buildJsonObject {
            putJsonArray("methods") { add(JsonPrimitive("bridge.capabilities")); add(JsonPrimitive("call.issue")) }
            putJsonArray("tools") { add(JsonPrimitive("untrusted")) }
            putJsonArray("capabilities") {}; putJsonArray("event_types") {}
            put("mcp_port", 65535); put("mcp_path", "/albp/v1/mcp")
        }
        val summary = OnlineCheck.summarize(body)
        assertTrue(summary.contains("127.0.0.1:65535/albp/v1/mcp"))
        assertTrue(summary.contains("bridge.capabilities"))
        assertFalse(summary.contains("call.issue") || summary.contains("untrusted"))
        for (bad in listOf("mcp_port" to JsonPrimitive(0), "mcp_port" to JsonPrimitive(65536),
            "mcp_path" to JsonPrimitive("//host/albp/v1/mcp"), "mcp_path" to JsonPrimitive("/albp/v1/mcp?x"),
            "mcp_host" to JsonPrimitive("localhost"))) {
            assertTrue(runCatching { OnlineCheck.summarize(JsonObject(body + bad)) }.isFailure)
        }
        for (key in listOf("mcp_port", "mcp_path")) {
            assertTrue(runCatching { OnlineCheck.summarize(JsonObject(body - key)) }.isFailure)
        }
    }

    @Test fun stopAlwaysOverridesPairedMarker() {
        val paired = buildJsonObject { put("paired", true) }
        PairProof.active(paired)
        for (code in listOf("REVOKED", "PAIRING_REVOKED", "EXPIRED", "INSTANCE_CHANGED", "PAIRING_STALE")) {
            val stale = JsonObject(paired + ("stop" to JsonPrimitive(code)))
            val fault = runCatching { PairProof.active(stale) }.exceptionOrNull() as AlbpFault
            assertEquals(if (code.endsWith("REVOKED")) "PAIRING_REVOKED" else "PAIRING_STALE", fault.code)
        }
        assertTrue(runCatching { PairProof.active(buildJsonObject { put("paired", false) }) }.isFailure)
    }
}
