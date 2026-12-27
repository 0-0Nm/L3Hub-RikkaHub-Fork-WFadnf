package me.rerere.rikkahub.data.agentlab

import org.junit.Assert.*
import org.junit.Test

class InitialHelloTest {
    private val challenge = "A".repeat(43)
    private val request = """{"protocol_version":"ALBP/1","profile":"1-draft2","rpc_id":"r","method":"bridge.hello","source":"LAB","source_instance_id":"lab","params":{"challenge":"$challenge"}}"""

    @Test fun onlyPublicCandidateAndNoProof() {
        val service = InitialHello()
        val bytes = request.toByteArray()
        val result = AlbpWire.response(AlbpWire.request(bytes), service.reply(bytes, 0) { "studio" })
        assertEquals(setOf("role", "instance_id"), result.obj("result").keys)
        assertEquals("STUDIO", result.obj("result").text("role"))
        assertEquals("studio", result.obj("result").text("instance_id"))
        fun denied(time: Long) = AlbpJson.read(service.reply(bytes, time) { throw AssertionError() }).obj("error").text("code")
        assertEquals("BUSY", denied(1))
        assertEquals("PROOF_INVALID", denied(1000))
    }

    @Test fun rejectBeforeReadingInstallation() {
        val paired = request.replace("{\"protocol", "{\"target_instance_id\":\"studio\",\"pairing_id\":\"p\",\"pairing_generation\":1,\"protocol")
        listOf(request.replace("LAB", "STUDIO"), request.replace("ALBP/1", "ALBP/2"),
            request.replace("draft2", "draft1"), request.replace(challenge, challenge.drop(1)),
            request.replace(challenge, challenge.dropLast(1) + "B"), request.replace("{", "{\"extra\":1,"),
            request.replace("{", "{\"rpc_id\":\"other\","), paired,
            paired.replace("bridge.hello", "bridge.health").replace("\"challenge\":\"$challenge\"", ""),
            request.padEnd(65537)).forEach {
            val reply = AlbpJson.read(InitialHello().reply(it.toByteArray(), 0) { throw AssertionError() })
            assertFalse("result" in reply)
            assertTrue("error" in reply)
        }
    }

    @Test fun uidAndTargetMustMatch() {
        assertTrue(AlbpProbe.acceptsUid(12, 12, 11))
        assertFalse(AlbpProbe.acceptsUid(11, 12, 10))
        assertFalse(AlbpProbe.acceptsUid(12, 12, 12))
        val bytes = request.replace("\"params\"", "\"target_instance_id\":\"old\",\"params\"").toByteArray()
        val reply = AlbpJson.read(InitialHello().reply(bytes, 0) { "new" })
        assertEquals("INSTANCE_CHANGED", reply.obj("error").text("code"))
    }
}
