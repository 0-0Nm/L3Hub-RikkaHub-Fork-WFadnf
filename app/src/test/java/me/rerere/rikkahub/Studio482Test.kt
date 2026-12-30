package me.rerere.rikkahub

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import me.rerere.ai.agent.ToolPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Studio482Test {
    private val block = toolRow(10, ToolPhase.BLOCKED, "许可过期", 1, 2, 3)
    private val enter = toolRow(11, ToolPhase.ENTER, null, 1, 2, 4)
    private val ok = toolRow(12, ToolPhase.MCP_OK, null, 1, 2, 4)

    @Test fun parallelSessionsAndOtherToolsNeverRepairEachOther() {
        val rows = listOf(enter.copy(time = 9), block, ok, enter.copy(group = 8), ok.copy(group = 8),
            enter.copy(tool = 7), ok.copy(tool = 7), enter.copy(attempt = 9), ok.copy(attempt = 10))
        assertNull(incidentView(rows, block)!!.success)
        val later = ok.copy(attempt = 9)
        assertTrue(incidentView(rows + later, block)!!.success === later)
        assertNull(incidentView(rows, block.copy()))
    }

    @Test fun noInferenceFromReturnCancellationOrConnection() {
        for (signal in listOf(Signal.RETURNED, Signal.MCP_ERROR, Signal.UNKNOWN, Signal.CANCELLED)) {
            val rows = listOf(block, enter, enter.copy(signal = signal), Observation(12, Signal.RECOVERED), ok)
            assertNull(incidentView(rows, block)!!.success)
        }
        assertNull(incidentView(listOf(block, ok), block)!!.success)
        assertEquals(EntryPoint.BEFORE, block.stage)
        assertEquals(EntryPoint.INSIDE, toolRow(1, ToolPhase.BLOCKED_INSIDE, null, 1, 2, 3).stage)
    }

    @Test fun keepsDistantPairAndNearbyContext() {
        val rows = listOf(Observation(9, Signal.BACKGROUND), block, Observation(10, Signal.DOWN),
            Observation(10, Signal.CHILD_FAILED, 1)) + List(100) { enter.copy(attempt = it + 20) } + enter + ok
        val view = incidentView(rows, block)!!
        assertEquals(ok, view.success)
        assertTrue(view.rows.containsAll(rows.take(4) + enter + ok))
        assertTrue(view.rows.size <= 19)
    }

    @Test fun lateResultCannotCrossClearAndReenable() {
        val gate = DiaryGate()
        gate.finish(0, true)
        val ticket = gate.epoch
        val old = gate.toolAlias("sensitive-name", 1)
        assertEquals(old, gate.toolAlias("sensitive-name", 2))
        gate.request()
        assertFalse(gate.accepts(ticket))
        gate.request(false)
        gate.request(true)
        assertFalse(gate.finish(ticket, true))
        assertTrue(gate.finish(gate.epoch, true))
        assertFalse(gate.accepts(ticket))
        assertTrue(old != gate.toolAlias("sensitive-name", 3))
    }

    @Test fun privateStringsCannotEnterBytesOrPreview() {
        val raw = "mcp__SecretName__read /sdcard/private Bearer fake-token input=secret stacktrace"
        val row = toolRow(1, ToolPhase.BLOCKED, raw, 1, DiaryGate().toolAlias(raw, 1), 3)
        val bytes = ByteArrayOutputStream().also { encodeDiary(DataOutputStream(it), listOf(row)) }.toByteArray()
        assertEquals(34, bytes.size)
        assertEquals(listOf(row), decodeDiary(DataInputStream(ByteArrayInputStream(bytes))))
        val preview = incidentView(listOf(row), row)!!.preview()
        assertEquals(Signal.REVIEW, row.signal)
        raw.split(' ').forEach { token ->
            assertFalse(preview.contains(token))
            assertFalse(String(bytes, Charsets.UTF_8).contains(token))
        }
    }
}
