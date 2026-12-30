package me.rerere.rikkahub

import java.util.IdentityHashMap
import kotlin.uuid.Uuid

internal data class ChildOwner(val parent: Uuid, val child: Uuid)
internal data class ChildHistory(val notice: String, val rows: List<Observation> = emptyList())

// Under RuntimeDiary's monitor only. No IDs in Observation, export or disk. Neither
// equal timestamps nor matching anonymous aliases are sufficient to join records.
internal class ChildLinks {
    private val links = IdentityHashMap<Observation, ChildOwner>()

    fun bind(row: Observation, owner: ChildOwner?) {
        if (owner != null) links[row] = owner
    }

    fun clear() = links.clear()

    fun keep(rows: List<Observation>) {
        if (links.isEmpty()) return
        val live = java.util.Collections.newSetFromMap(IdentityHashMap<Observation, Boolean>())
        live.addAll(rows)
        links.keys.retainAll(live)
    }

    fun history(view: DiaryView, owner: ChildOwner, now: Long): ChildHistory {
        when {
            view.error -> return ChildHistory("诊断不可用，记录未知。")
            !view.ready || view.pending -> return ChildHistory("诊断状态更新中，暂无法核对。")
            !view.enabled -> return ChildHistory("诊断未开启，没有可查看的关联记录。执行结果未知。")
        }
        val rows = retained(view.rows, now).filter { links[it] == owner }.asReversed()
        if (rows.isEmpty()) return ChildHistory("没有关联记录。可能已过期、被清除、当时未开启或重启后关联失效。执行结果未知。")
        return ChildHistory("本进程内该子会话的记录，最新在前，可能跨轮、跨分支或缺失。每条只说明该事件，不代表本轮原因或父模型已处理。连接恢复不代表原操作完成。", rows)
    }
}

internal fun childFinding(row: Observation): String = when {
    row.signal == Signal.USER_DENIED && row.stage == EntryPoint.BEFORE -> "用户拒绝，该次调用未执行。"
    row.stage == EntryPoint.BEFORE && row.signal in Signal.PERMIT..Signal.REVIEW -> "执行前被拦截，该次调用未执行。"
    row.signal == Signal.CHILD_GATE -> "可能需复核授权或调用结果，不能确定是拒绝。请核对原操作。"
    row.signal == Signal.CHILD_TIMEOUT || row.signal == Signal.CHILD_IO ->
        "超时或读写、通信异常。是否已执行未知，请先核对目标端。"
    row.signal == Signal.RECOVERED || row.signal == Signal.UP -> "仅连接和同步可用，不证明原调用成功。"
    row.signal == Signal.CHILD_DONE -> "子任务完成，回传请另看回执。"
    row.signal == Signal.MCP_OK -> "仅协议成功，业务结果需另核对。"
    row.signal == Signal.MCP_ERROR -> "协议返回错误，不能据此排除副作用。请核对目标端。"
    row.signal == Signal.MCP_BEFORE -> "该次未调用 SDK，远端操作未由该次调用执行。"
    row.signal == Signal.MCP_OUTPUT_LOST || row.signal == Signal.MCP_RESPONSE ->
        "已收到协议响应，业务结果未知，请核对目标端。"
    row.signal == Signal.MCP_UNCONFIRMED || row.signal == Signal.MCP_CANCELLED ->
        "请求可能已发送，结果未知。请先核对目标端，勿直接重试。"
    else -> "仅凭此记录结果未知，请核对原操作。"
}
