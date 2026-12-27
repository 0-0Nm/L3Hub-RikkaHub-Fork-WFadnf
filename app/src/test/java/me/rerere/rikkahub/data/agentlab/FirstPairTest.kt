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
        val s = encode(generator.generateKeyPair().public.encoded)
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
        for (bad in listOf("S\n$t", "L\n$t\n", "L\n${t.replace("studio", "other")}", "L\n${t.replace("lab", "other")}")) {
            assertTrue(runCatching { PairProof.verify(begin, answer(bad)) }.isFailure)
        }
    }
}
