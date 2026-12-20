package me.rerere.rikkahub.data.sync

import org.junit.Assert.*
import org.junit.Test

class BackupSlotTest {
    @Test fun failuresDoNotExposePathsOrChatData() {
        assertEquals("存储不足", recoveryErrorCode(java.io.IOException("ENOSPC /private")))
        assertEquals("权限失效，请重新选目录", recoveryErrorCode(SecurityException("private")))
        assertEquals("IOException", recoveryErrorCode(java.io.IOException("private")))
    }

    @Test fun duplicateAndForeignRequestsCannotStartOrReleaseAnotherWriter() {
        val slot = BackupSlot()
        assertFalse(slot.start("a"))
        assertTrue(slot.reserve("a"))
        assertTrue(slot.reserve("a"))
        assertFalse(slot.reserve("b"))
        assertFalse(slot.start("b"))
        assertFalse(slot.release("b", false))
        assertTrue(slot.start("a"))
        assertFalse(slot.start("a"))
        assertFalse(slot.release("a", false))
        assertFalse(slot.reserve("a"))
        assertTrue(slot.release("a", true))
        assertFalse(slot.busy())
    }
    @Test fun interruptedTurnCannotReleaseSuccessor() {
        val slot = BackupSlot()
        assertTrue(slot.reserve("a"))
        assertTrue(slot.release("a", false))
        assertTrue(slot.reserve("b"))
        assertFalse(slot.release("a", false))
        assertTrue(slot.waiting("b"))
    }
}
