package me.rerere.rikkahub.data.agentlab

import kotlinx.serialization.json.*
import me.rerere.rikkahub.data.agentlab.AlbpProbe.Status
import org.junit.Assert.*
import org.junit.Test

class AlbpProbeTest {
    @Test fun onlyExactCurrentSignerAndUniqueOwner() {
        val lab = "lab.agent.local"
        val pin = "3b2864442355767f3d1e99ee5bbfd7289ddc798b5660e92430ec2d22fa52c29c"
        assertTrue(AlbpProbe.matches(lab, listOf(lab), listOf(pin)))
        assertFalse(AlbpProbe.matches("other", listOf(lab), listOf(pin)))
        assertFalse(AlbpProbe.matches(lab, listOf(lab, "other"), listOf(pin)))
        assertFalse(AlbpProbe.matches(lab, listOf(lab), listOf(pin, "other")))
        assertFalse(AlbpProbe.matches(lab, listOf(lab), listOf("other")))
        assertFalse(AlbpProbe.matches(lab, null, null))
    }

    private fun probe(role: String = "LAB", profile: String = "1-draft2", stale: Boolean = false,
                      proof: Boolean = false, seen: (JsonObject) -> Unit = {}) = AlbpProbe.hello("studio") { bytes ->
        val q = AlbpWire.request(bytes)
        seen(q)
        AlbpJson.write(buildJsonObject {
            put("protocol_version", "ALBP/1")
            put("profile", profile)
            put("rpc_id", if (stale) "old" else q.text("rpc_id"))
            put("ok", true)
            put("result", buildJsonObject {
                put("role", role)
                put("instance_id", "lab")
                if (proof) put("proof", "AQ")
            })
        })
    }

    @Test fun freshUnpairedHelloOnly() {
        val calls = mutableListOf<JsonObject>()
        repeat(2) { assertEquals(Status.CANDIDATE, probe { calls.add(it) }) }
        assertEquals(2, calls.size)
        calls.forEach {
            assertEquals("bridge.hello", it.text("method"))
            assertEquals("STUDIO", it.text("source"))
            assertEquals(setOf("protocol_version", "profile", "rpc_id", "method", "source", "source_instance_id", "params"), it.keys)
        }
        assertNotEquals(calls.first()["rpc_id"], calls.last()["rpc_id"])
        assertNotEquals(calls.first()["params"], calls.last()["params"])
    }

    @Test fun invalidOrUnverifiableReplyNeverQualifies() {
        assertEquals(Status.INCOMPATIBLE, probe(role = "STUDIO"))
        assertEquals(Status.INCOMPATIBLE, probe(profile = "1-draft1"))
        assertEquals(Status.INCOMPATIBLE, probe(stale = true))
        assertEquals(Status.MISMATCH, probe(proof = true))
        assertEquals(Status.LOST, AlbpProbe.hello("studio") { null })
    }
}
