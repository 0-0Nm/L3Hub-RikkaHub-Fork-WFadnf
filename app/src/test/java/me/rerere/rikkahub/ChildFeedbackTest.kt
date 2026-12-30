package me.rerere.rikkahub

import kotlin.uuid.Uuid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChildFeedbackTest {
    private val owner = ChildOwner(Uuid.random(), Uuid.random())
    private val row = Observation(10, Signal.USER_DENIED, 8, EntryPoint.BEFORE)
    private val links = ChildLinks()
    private val view = DiaryView(true, listOf(row), ready = true)

    @Test fun identityNotTimeOrAlias() {
        val sibling = row.copy()
        links.bind(row, owner)
        links.bind(sibling, owner.copy(child = Uuid.random()))
        val history = links.history(view.copy(rows = listOf(row, sibling, row.copy())), owner, 10)
        assertTrue(history.rows.single() === row)
        assertTrue(links.history(view, owner.copy(parent = Uuid.random()), 10).rows.isEmpty())
        links.keep(listOf(sibling))
        assertTrue(links.history(view, owner, 10).rows.isEmpty())
    }

    @Test fun disabledExpiredAndResetHideRows() {
        links.bind(row, owner)
        for (v in listOf(view.copy(enabled = false), view.copy(pending = true),
            view.copy(error = true), view.copy(ready = false))) {
            assertTrue(links.history(v, owner, 10).rows.isEmpty())
        }
        assertTrue(links.history(view, owner, 86400010).notice.contains("过期"))
        links.clear()
        assertTrue(links.history(view, owner, 10).rows.isEmpty())
    }

    @Test fun onlyExplicitBeforeProvesNonExecution() {
        assertTrue(childFinding(row).contains("未执行"))
        assertFalse(childFinding(row.copy(stage = EntryPoint.INSIDE)).contains("未执行"))
        assertFalse(childFinding(Observation(10, Signal.CHILD_GATE)).contains("未执行"))
        assertTrue(childFinding(Observation(10, Signal.CHILD_IO)).contains("未知"))
    }

    @Test fun laterSuccessDoesNotRepairUnknown() {
        val rows = listOf(Signal.UNKNOWN, Signal.MCP_OK).map { Observation(10, it) }
        rows.forEach { links.bind(it, owner) }
        val history = links.history(view.copy(rows = rows), owner, 10)
        assertEquals(rows.reversed(), history.rows)
        assertTrue(childFinding(history.rows.last()).contains("未知"))
        assertTrue(childFinding(Observation(11, Signal.RECOVERED)).contains("仅连接"))
    }

    @Test fun transportEvidenceIsPerEvent() {
        for (signal in Signal.entries) {
            val finding = childFinding(Observation(10, signal))
            when (signal) {
                Signal.MCP_BEFORE -> assertTrue(finding.contains("未调用 SDK"))
                Signal.MCP_UNCONFIRMED, Signal.MCP_CANCELLED -> assertTrue(finding.contains("可能已发送"))
                Signal.MCP_OUTPUT_LOST, Signal.MCP_RESPONSE -> assertTrue(finding.contains("业务结果未知"))
                else -> Unit
            }
        }
        assertTrue(childFinding(row.copy(signal = Signal.EXPIRED)).contains("未执行"))
        assertTrue(childFinding(Observation(10, Signal.CHILD_TIMEOUT)).contains("未知"))
    }
}
