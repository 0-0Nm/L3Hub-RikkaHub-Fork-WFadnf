package me.rerere.rikkahub.data.agentlab

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.security.*
import java.security.spec.ECGenParameterSpec
import java.util.Base64

class E2Test {
    private fun encode(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    private fun key() = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    private fun sign(pair: KeyPair, text: String) = Signature.getInstance("SHA256withECDSA").run {
        initSign(pair.private); update(text.toByteArray()); encode(sign())
    }
    @Test fun officialReceipt() {
        val t = "ALBP/1\nefd3488e-f813-4b4f-b1c1-24ef10f73ef9\n1\n275bd69b-7fc3-4fcb-b2b3-0606158710c8\n7ad9a9c8-2398-4ad6-9853-8ebd389ba46e\nMFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEvExVwG5BO8gX64hDIWirXexpYPwTJ3yOpCVHCnOSchC8dxNMlaLvjOl4LEqmkDy8A1JEo-fygJjaOd9gvzOaOg\nMFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEIgjbvGygILsnSGWZT-Zl5hrwFWobhCgavzqVBwtAZ0cmyBDESmjEFIT4hFmRkwlAnKXipjlQJNFYN-DArlHREA\npOcd864uTOEoHMEQ1Ymb7UdprtmC2hnP_dykMuso1j4\nWOC_af0wQkSszB-xmoUHfYWkuf--U2v63oFFvaI1TVc"
        var mono = 0L
        var utc = 1800000000250L
        val s = E2(t, AlbpJson.read("""{"connection_id":"fda12b6e-a038-4c6b-9c01-fbbec99688e2","verification_id":"33b5f5ab-42e1-4d79-baf6-bbccecceb610","forward_challenge":"cQWizZnVRSIn7LxJmDeHYCCoTDgKYQGacn82sM7cItQ"}""".toByteArray()), { mono }, { utc }) { true }
        s.forward(AlbpJson.read("""{"connection_id":"fda12b6e-a038-4c6b-9c01-fbbec99688e2","verification_id":"33b5f5ab-42e1-4d79-baf6-bbccecceb610","forward_challenge":"cQWizZnVRSIn7LxJmDeHYCCoTDgKYQGacn82sM7cItQ","reverse_challenge":"qbO-4wWQE1ViaZPEggqEtU2m8--d7YReUnpkDo_zAUU","proof":"MEUCIQCTGxVAEjuxeKfBuh_D5erg15LF0cT3BhQWC47-gI7sUAIgO8BTf5yvUI_KqJv8jTS81n555vmWXOjCxoejI6pI1aA"}""".toByteArray()))
        val status = AlbpJson.read("""{"connection_id":"fda12b6e-a038-4c6b-9c01-fbbec99688e2","verification_id":"33b5f5ab-42e1-4d79-baf6-bbccecceb610","forward_challenge":"cQWizZnVRSIn7LxJmDeHYCCoTDgKYQGacn82sM7cItQ","studio_instance_id":"275bd69b-7fc3-4fcb-b2b3-0606158710c8","lab_instance_id":"7ad9a9c8-2398-4ad6-9853-8ebd389ba46e","pairing_id":"efd3488e-f813-4b4f-b1c1-24ef10f73ef9","pairing_generation":1,"reverse_challenge":"qbO-4wWQE1ViaZPEggqEtU2m8--d7YReUnpkDo_zAUU","verification_state":"VERIFIED","issued_at":1800000000250,"expires_at":1800000060000,"proof":"MEYCIQCBm59pAtIRw4Se64y938b2DDDdpnhIZuN375sucNyxPwIhAMJW7dvjuevQQlEjjDRxfMrqzjSP2IEJzbG_NZA0tXV-"}""".toByteArray())
        assertTrue(s.status(status))
        val reverse = AlbpJson.read("""{"connection_id":"fda12b6e-a038-4c6b-9c01-fbbec99688e2","verification_id":"33b5f5ab-42e1-4d79-baf6-bbccecceb610","forward_challenge":"cQWizZnVRSIn7LxJmDeHYCCoTDgKYQGacn82sM7cItQ","reverse_challenge":"qbO-4wWQE1ViaZPEggqEtU2m8--d7YReUnpkDo_zAUU","proof":"MEUCIEYdf1AP4KzKAUE4G0p3bF5EGyxSoom3-JP_6F-RGrQaAiEA2GWatLv1uegKrDnA17q9m2ubNYcg6e2S2p6wSlcQKeM"}""".toByteArray())
        val confirm = AlbpJson.read("""{"connection_id":"fda12b6e-a038-4c6b-9c01-fbbec99688e2","verification_id":"33b5f5ab-42e1-4d79-baf6-bbccecceb610","forward_challenge":"cQWizZnVRSIn7LxJmDeHYCCoTDgKYQGacn82sM7cItQ","reverse_challenge":"qbO-4wWQE1ViaZPEggqEtU2m8--d7YReUnpkDo_zAUU","receipt_hash":"e0dbcdeedbe2a4c9f28ad4486703fbf00b1f0b0e03cb828975bd7f1e75752155","proof":"MEUCIDH3qnWFt18GsMuTwKJzUsXm70hW9SZ4bXhgFFL76UHiAiEAxXe-27DvP9RI7H80tqQhbTKPYUG8VZSwosCBj_uodQM"}""".toByteArray())
        assertEquals(confirm, s.confirmation(reverse, confirm.text("proof")))
        assertTrue(runCatching { s.request(E2.CAPS, buildJsonObject {}) }.isFailure)
        assertTrue(runCatching { s.status(JsonObject(status + ("extra" to JsonPrimitive(1)))) }.isFailure)
        val close = JsonObject(s.request(E2.CLOSE, s.ids) + mapOf("source" to JsonPrimitive("LAB"),
            "source_instance_id" to status.getValue("lab_instance_id"), "target_instance_id" to status.getValue("studio_instance_id")))
        assertEquals(s.ids, E2.closeIds(t, close))
        assertTrue(runCatching { E2.closeIds(t, JsonObject(close + ("pairing_generation" to JsonPrimitive("1")))) }.isFailure)
        utc--
        assertTrue(runCatching { s.checkLive() }.isFailure)
        mono = 59750L; utc = 1800000060000L
        assertTrue(runCatching { s.checkLive() }.isFailure)
        mono = 60000L; utc--
        assertTrue(runCatching { s.checkLive() }.isFailure)
    }
    private val studio = key()
    private val lab = key()
    private fun simulate(fault: String): List<String> {
        val calls = mutableListOf<String>()
        var alive = true
        var now = 0L
        val t = "ALBP/1\npair\n1\nstudio\nlab\n${encode(studio.public.encoded)}\n${encode(lab.public.encoded)}\n${encode(ByteArray(32))}\n${encode(ByteArray(32) { 1 })}"
        val k = E2.fresh()
        fun session() = E2(t, k, { now }, { now + 1000 }) { alive }
        val s = session(); val gate = session()
        val b = encode(ByteArray(32) { 2 })
        val c = "ALBP/1\n1-draft2\nE2.1\n${PairProof.digest(t)}\nstudio\nlab\npair\n1\n${k.text("connection_id")}\n${k.text("verification_id")}\n${k.text("forward_challenge")}\n$b"
        val first = JsonObject(k + mapOf("reverse_challenge" to JsonPrimitive(b), "proof" to JsonPrimitive(sign(lab, "LAB-FORWARD\n$c"))))
        var reverse: JsonObject? = null
        var accepted: String? = null
        var previous: JsonObject? = null
        val rpcs = mutableSetOf<String>()
        val receipt = sign(if (fault == "key") studio else lab, "LAB-RECEIPT\n$c\nVERIFIED\n1100\n61000")
        fun local(phase: String, data: JsonObject): JsonObject {
            when (phase) {
                "prepare" -> {
                    gate.forward(data.obj("first")); check(gate.status(data.obj("status")))
                    if (fault == "revoked") alive = false
                    if (accepted == null) accepted = sign(studio, gate.acceptInput())
                    return buildJsonObject { put("reverse", checkNotNull(reverse)); put("accept", checkNotNull(accepted)) }
                }
                "online" -> gate.confirmed(data)
                "check" -> gate.checkLive()
            }
            return buildJsonObject {}
        }
        fun send(raw: ByteArray): ByteArray? {
            val q = AlbpJson.read(raw); val method = q.text("method"); calls.add(method)
            val rpc = q.text("rpc_id"); check(rpcs.add(rpc))
            check(("connection_id" in q) == (method == E2.CAPS))
            val body = when (method) {
                E2.START -> {
                    val params = JsonObject((first - "proof") + ("forward_proof" to first.getValue("proof")))
                    val inbound = JsonObject(q + mapOf("source" to JsonPrimitive(if (fault == "role") "STUDIO" else "LAB"),
                        "method" to JsonPrimitive(E2.REVERSE), "source_instance_id" to JsonPrimitive("lab"),
                        "target_instance_id" to JsonPrimitive("studio"), "params" to params))
                    if (fault != "missing") reverse = gate.reverse(gate.incoming(inbound)) { sign(studio, it) }
                    first
                }
                E2.STATUS -> {
                    if (fault == "expired") now = 60000L
                    if (fault == "lost-status" && calls.size == 2) return null
                    val state = buildJsonObject {
                        put("studio_instance_id", "studio"); put("lab_instance_id", "lab"); put("pairing_id", "pair")
                        put("pairing_generation", 1); put("verification_state", if (fault == "pending") "PENDING" else "VERIFIED")
                        if (fault != "pending") { put("issued_at", 1100); put("expires_at", 61000); put("proof", receipt) }
                    }
                    val full = JsonObject((first - "proof") + state)
                    if (fault in full) JsonObject(full + (fault to JsonPrimitive("wrong"))) else full
                }
                E2.CONFIRM -> {
                    if (fault == "loss" && previous == null) { previous = q.obj("params"); return null }
                    if (fault == "loss") check(previous == q.obj("params"))
                    if (fault == "disconnect") alive = false
                    JsonObject(s.ids + mapOf("accepted" to JsonPrimitive(fault != "denied"), "verification_state" to JsonPrimitive("VERIFIED")))
                }
                E2.CAPS -> {
                    check(q["connection_id"] == k["connection_id"])
                    buildJsonObject {
                        putJsonArray("methods") { add(JsonPrimitive(E2.CAPS)) }; putJsonArray("tools") {}
                        putJsonArray("capabilities") {}; putJsonArray("event_types") {}
                    }
                }
                else -> error("unexpected")
            }
            return E2.envelope(if (fault == "rpc") "different" else rpc, body)
        }
        val result = runCatching { s.discover(::local, ::send) { now += it } }
        if (fault in setOf("ok", "loss", "lost-status")) assertTrue(result.getOrThrow().contains("未授权")) else assertTrue(fault, result.isFailure)
        return calls
    }
    @Test fun boundedDiscovery() {
        assertEquals(listOf(E2.START, E2.STATUS, E2.CONFIRM, E2.CAPS), simulate("ok"))
        assertEquals(listOf(E2.START, E2.STATUS, E2.CONFIRM, E2.STATUS, E2.CONFIRM, E2.CAPS), simulate("loss"))
        assertEquals(listOf(E2.START, E2.STATUS, E2.STATUS, E2.CONFIRM, E2.CAPS), simulate("lost-status"))
        assertEquals(8, simulate("pending").count { it == E2.STATUS })
        for (bad in listOf("key", "role", "rpc", "expired", "missing", "revoked", "disconnect", "denied", "pairing_id",
            "connection_id", "verification_id", "pairing_generation", "studio_instance_id", "lab_instance_id",
            "forward_challenge", "reverse_challenge", "proof", "issued_at", "expires_at", "verification_state")) {
            assertFalse(bad, E2.CAPS in simulate(bad))
        }
    }
}
