package me.rerere.rikkahub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DiaryOverviewTest {
    private val now = 90000000L
    private val denied = Observation(now, Signal.EXPIRED, 1, EntryPoint.BEFORE, tool = -2, attempt = 3)
    private fun snapshot(vararg rows: Observation) = DiaryView(true, rows.toList(), ready = true)
    private fun overview(vararg rows: Observation) = diaryOverview(snapshot(*rows), now)

    @Test fun deduplicateOnlyWithinCompleteTriple() {
        val duplicate = denied.copy()
        val result = overview(denied, duplicate, denied.copy(group = 2), denied.copy(tool = 5),
            denied.copy(attempt = 4), denied.copy(group = 0), denied.copy(tool = 0), denied.copy(attempt = 0))
        assertEquals(IssueCount(4, 3), result.count(DiaryIssue.ADMISSION))
        assertSame(duplicate, result.timeline(DiaryIssue.ADMISSION)[1])
    }

    @Test fun recoveryAndLaterSuccessDoNotResolveUnknown() {
        val lost = denied.copy(signal = Signal.UNKNOWN, stage = EntryPoint.INSIDE)
        val result = overview(lost, Observation(now, Signal.DOWN), Observation(now, Signal.RECOVERED),
            lost.copy(signal = Signal.MCP_OK, attempt = 8), lost.copy(signal = Signal.CANCELLED))
        assertEquals(IssueCount(1, 0), result.count(DiaryIssue.UNKNOWN))
        assertEquals(IssueCount(0, 1), result.count(DiaryIssue.FAULT))
        assertEquals(5, result.timeline(null).size)
        assertSame(lost, result.timeline(DiaryIssue.UNKNOWN).first())
    }

    @Test fun stageAndTaskFailuresAreNotInterchangeable() {
        val result = overview(denied.copy(stage = EntryPoint.INSIDE), Observation(now, Signal.CHILD_GATE),
            Observation(now, Signal.CHILD_IO), Observation(now, Signal.USER_DENIED))
        assertEquals(IssueCount(0, 0), result.count(DiaryIssue.ADMISSION))
        assertEquals(IssueCount(1, 0), result.count(DiaryIssue.UNKNOWN))
        assertEquals(IssueCount(0, 2), result.count(DiaryIssue.OTHER))
        assertEquals(IssueCount(0, 1), result.count(DiaryIssue.FAULT))
    }

    @Test fun conflictingEvidenceDoesNotDoubleCount() {
        val result = overview(denied, denied.copy(signal = Signal.MCP_ERROR, stage = EntryPoint.INSIDE))
        assertEquals(1, DiaryIssue.entries.sumOf { result.count(it).calls })
        assertEquals(2, result.timeline(DiaryIssue.OTHER).size)
    }

    @Test fun retainBeforeCounting() {
        val first = denied.copy(time = now - 86399999L)
        assertEquals(listOf(first), overview(first, denied.copy(time = first.time - 1),
            denied.copy(time = now + 1)).rows)
        val result = diaryOverview(DiaryView(true, listOf(denied) + List(256) {
            Observation(now, Signal.ENTER)
        }, ready = true), now)
        assertEquals(256, result.rows.size)
        assertTrue(result.empty)
    }

    @Test fun staleRowsNeverSurviveUnavailableOrClearedView() {
        val view = snapshot(denied)
        listOf(view.copy(enabled = false), view.copy(ready = false), view.copy(pending = true),
            view.copy(error = true), snapshot()).forEach {
            assertTrue(diaryOverview(it, now).timeline(null).isEmpty())
        }
    }

    @Test fun transportSignalsAndNormalReturns() {
        assertTrue(overview(Observation(now, Signal.RETURNED), Observation(now, Signal.UP)).empty)
        val expected = mapOf(Signal.MCP_BEFORE to DiaryIssue.OTHER, Signal.MCP_CANCELLED to DiaryIssue.UNKNOWN,
            Signal.MCP_UNCONFIRMED to DiaryIssue.UNKNOWN, Signal.MCP_OUTPUT_LOST to DiaryIssue.FAULT)
        Signal.entries.filter { it in expected }.forEach {
            assertEquals(IssueCount(1, 0), overview(denied.copy(signal = it)).count(expected.getValue(it)))
        }
    }
    @Test fun incidentCoverageMatchesDiary() {
        for (signal in Signal.entries) {
            val row = Observation(now, signal)
            assertEquals(row.incident, !overview(row).empty)
        }
        val gate = Observation(now, Signal.CHILD_GATE)
        assertTrue(incidentView(listOf(gate), gate)!!.finding.contains("原因未确定"))
    }
}
