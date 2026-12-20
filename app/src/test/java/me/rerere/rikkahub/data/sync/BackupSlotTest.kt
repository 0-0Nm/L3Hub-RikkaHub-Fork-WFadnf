package me.rerere.rikkahub.data.sync

import org.junit.Assert.*
import org.junit.Test

class BackupSlotTest {
    @Test fun revokeDoesNotCancelManualOrReleaseWriter() {
        val slot = BackupSlot()
        assertTrue(slot.reserve("manual", manualRequest = true))
        assertFalse(slot.cancelPendingAi())
        assertTrue(slot.start("manual"))
        assertTrue(slot.release("manual", true))
        assertTrue(slot.reserve("ai"))
        assertTrue(slot.cancelPendingAi())
        assertFalse(slot.start("ai"))
        assertTrue(slot.reserve("next"))
        assertTrue(slot.start("next"))
        assertFalse(slot.cancelPendingAi())
        assertTrue(slot.release("next", true))
    }
    @Test fun interruptionIsNotOldSuccess() {
        val old = "预约：恢复点已校验"
        assertEquals(old, recoveryHistory(false, null, old))
        val report = recoveryHistory(true, "预约 · 回读 ZIP", old)
        assertTrue(report.startsWith("上次任务中断"))
        assertTrue(report.contains("回读 ZIP"))
        assertTrue(report.contains("不代表本次成功"))
        assertTrue(report.endsWith(old))
        assertFalse(recoveryHistory(true, null, "").contains("null"))
    }

    @Test fun approvalCannotLeakToAnotherTurnOrExpireItsSuccessor() {
        val slot = BackupSlot()
        val key = ApprovalLink("chat", "node", "reply", setOf("call"))
        assertTrue(slot.reserve("a"))
        assertTrue(slot.pause("a", key))
        assertFalse(slot.release("a", false))
        assertFalse(slot.start("a"))
        assertFalse(slot.reserve("b"))
        assertFalse(slot.resume("b", key.copy(chat = "different")))
        assertFalse(slot.resume("b", key.copy(reply = "different")))
        assertFalse(slot.resume("b", key.copy(calls = emptySet())))
        assertTrue(slot.resume("b", key.copy()))
        assertFalse(slot.release("a", false))
        val next = key.copy(calls = setOf("next"))
        assertTrue(slot.pause("b", next))
        assertFalse(slot.dropPause(key))
        assertTrue(slot.resume("c", next))
        assertTrue(slot.start("c"))
        assertFalse(slot.start("c"))
        assertTrue(slot.release("c", true))
    }
    @Test fun expiredApprovalReleasesSlot() {
        val slot = BackupSlot()
        val key = ApprovalLink("c", "n", "r", setOf("t"))
        assertTrue(slot.reserve("a"))
        assertTrue(slot.pause("a", key))
        assertTrue(slot.dropPause(key))
        assertFalse(slot.resume("b", key))
        assertTrue(slot.reserve("manual"))
    }
    @Test fun requireTextAfterLastTool() {
        val before = listOf(me.rerere.ai.ui.UIMessagePart.Text("准备"),
            me.rerere.ai.ui.UIMessagePart.Tool("1", "backup", "{}"))
        assertFalse(hasRecoveryText(before))
        assertFalse(hasRecoveryText(before + me.rerere.ai.ui.UIMessagePart.Text("  ")))
        assertTrue(hasRecoveryText(before + me.rerere.ai.ui.UIMessagePart.Text("完成")))
    }
    @Test fun retainSpaceForLiveDatabase() {
        val reserve = 256L * 1024 * 1024
        checkRecoverySpace(reserve + 1, 1)
        assertEquals("存储不足", recoveryErrorCode(requireNotNull(runCatching {
            checkRecoverySpace(reserve, 1)
        }.exceptionOrNull())))
    }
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
