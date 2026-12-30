package me.rerere.rikkahub

internal enum class DiaryIssue(val title: String) {
    ADMISSION("准入拒绝"), FAULT("通信 / 执行异常"), UNKNOWN("结果未知"), OTHER("其他拒绝 / 待核实")
}

internal data class IssueCount(val calls: Int, val events: Int)

// Never infer a missing terminal from ENTER, normal return, or connection state.
private fun Observation.issue(): DiaryIssue? = when (signal) {
    Signal.PERMIT, Signal.EXPIRED, Signal.SCOPE, Signal.IDENTITY, Signal.CALL,
    Signal.MISSING, Signal.MCP, Signal.REVIEW -> when (stage) {
        EntryPoint.BEFORE -> DiaryIssue.ADMISSION
        EntryPoint.INSIDE -> DiaryIssue.UNKNOWN
        EntryPoint.NONE -> DiaryIssue.OTHER
    }
    Signal.USER_DENIED, Signal.CHILD_GATE -> DiaryIssue.OTHER
    Signal.UNKNOWN, Signal.CANCELLED -> DiaryIssue.UNKNOWN
    Signal.DOWN, Signal.OFFLINE, Signal.LIMIT, Signal.MCP_ERROR, Signal.READ_ERROR,
    Signal.CHILD_EMPTY, Signal.CHILD_TIMEOUT, Signal.CHILD_IO, Signal.CHILD_FAILED -> DiaryIssue.FAULT
    Signal.MCP_BEFORE -> DiaryIssue.OTHER
    Signal.MCP_UNCONFIRMED, Signal.MCP_CANCELLED -> DiaryIssue.UNKNOWN
    Signal.MCP_OUTPUT_LOST -> DiaryIssue.FAULT
    else -> null
}

private data class DiaryCall(val group: Int, val tool: Int, val attempt: Int)
private data class Evidence(val row: Observation, val issue: DiaryIssue, val call: DiaryCall?)

internal class DiaryOverview(val rows: List<Observation>) {
    private val evidence = rows.mapNotNull { row ->
        val issue = row.issue() ?: return@mapNotNull null
        val call = if (row.group != 0 && row.tool != 0 && row.attempt != 0)
            DiaryCall(row.group, row.tool, row.attempt) else null
        Evidence(row, issue, call)
    }
    // Conflicting signals for one alias triple: count once, preserve every source row for review.
    private val calls = mutableMapOf<DiaryCall, DiaryIssue>().apply {
        for ((_, issue, call) in evidence) {
            if (call == null) continue
            val previous = this[call]
            this[call] = if (previous == null || previous == issue) issue else DiaryIssue.OTHER
        }
    }
    val empty get() = evidence.isEmpty()

    fun count(issue: DiaryIssue) = IssueCount(calls.values.count { it == issue },
        evidence.count { it.call == null && it.issue == issue })

    fun timeline(issue: DiaryIssue?): List<Observation> = if (issue == null) rows else
        evidence.filter { (it.call?.let(calls::getValue) ?: it.issue) == issue }.map { it.row }
}

internal fun diaryOverview(view: DiaryView, now: Long) = DiaryOverview(
    if (view.ready && view.enabled && !view.pending && !view.error) retained(view.rows, now) else emptyList()
)
