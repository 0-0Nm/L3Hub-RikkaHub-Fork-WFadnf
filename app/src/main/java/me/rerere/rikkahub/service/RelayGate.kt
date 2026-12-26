package me.rerere.rikkahub.service

import kotlin.uuid.Uuid
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.relayReady

// An idle session retains the last reply ID for history/notifications. It is not a job.
internal fun ConversationSession.relayBlock(source: Conversation, expected: Int): String? {
    val queue = inbox.state.value
    return when {
        !isInitialized || !existsInDatabase || incarnation != expected -> "来源会话未就绪，请重新打开"
        hasGenerationWork || generationRunId != null || activity.value != null ||
            submittingMessage != null || processingStatus.value != null -> "请等待当前回复或后台处理结束"
        queue.items.isNotEmpty() -> if (queue.paused) "请处理已暂停的消息队列" else "请先处理排队消息"
        queue.guidances.isNotEmpty() -> "请先处理排队引导"
        !canStartNextTurn -> "请先处理审批或等待当前任务结束"
        !relayReady(state.value, source, false, false) -> "来源内容或引导已变化，请返回编辑后重新预览"
        else -> null
    }
}

internal class RelayBlocked(val reason: String) : IllegalStateException(reason)
internal class RelayUnresolved(val target: Uuid) : IllegalStateException("接力记录待核实")
internal fun requireRelay(ok: Boolean, reason: String) {
    if (!ok) throw RelayBlocked(reason)
}
