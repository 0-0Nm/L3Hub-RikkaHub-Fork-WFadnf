package me.rerere.rikkahub.data.chat

import org.junit.Assert.*
import org.junit.Test

class ComposerDraftTest {
    @Test fun isolatedConversationsAndLateExit() {
        val owners = DraftOwners()
        val a = owners.acquire("a")
        val b = owners.acquire("b")
        assertTrue(owners.owns("a", a))
        assertFalse(owners.owns("b", a))
        val replacement = owners.acquire("a")
        owners.release("a", a)
        assertTrue(owners.owns("a", replacement))
        assertFalse(owners.owns("a", a))
        owners.invalidate("a")
        assertFalse(owners.owns("a", replacement))
        assertTrue(owners.owns("b", b))
    }
}
