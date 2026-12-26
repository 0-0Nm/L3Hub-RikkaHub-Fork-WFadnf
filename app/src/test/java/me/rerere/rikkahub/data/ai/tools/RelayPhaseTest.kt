package me.rerere.rikkahub.data.ai.tools

import org.junit.Assert.*
import org.junit.Test

class RelayPhaseTest {
    @Test fun pauseInvalidateAndNeverAutoResume() {
        val c = Candidate(listOf("a"))
        assertTrue(c.pause())
        assertFalse(c.claim(true))
        assertTrue(c.resume())
        c.invalidate()
        assertFalse(c.resume())
        assertFalse(c.claim(false))
    }

    @Test fun onlyOneClaimEvenAfterUncertain() {
        val c = Candidate(listOf("b"))
        assertTrue(c.claim(true))
        assertFalse(c.claim(false))
        c.uncertain()
        assertFalse(c.claim(true))
    }
}
