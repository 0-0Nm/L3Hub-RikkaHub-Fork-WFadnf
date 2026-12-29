package me.rerere.rikkahub.data.ai.subagent

import kotlinx.coroutines.CancellationException
import kotlin.uuid.Uuid

/**
 * background 子代理完成后送回父会话的提示。
 *
 * 父会话正忙时结果先缓冲，[formatSubAgentResults] 把积攒的多条结果合并成一条消息，
 * 让父代理空闲后一次读完，而不是被逐条打断。
 *
 * 这条消息是系统通知，不是用户发言：[NOTICE_FRAMING] 只在组装请求时加到最前面，
 * 界面和导出看到的是 [formatSubAgentResults] 的正文。
 */
internal const val SUB_AGENT_NOTICE_FRAMING = "(This is an automatic system notice carrying results from sub-agent tasks, not something the user typed. Continue from it directly.)"

internal fun formatSubAgentResults(results: List<String>): String = buildString {
    append(results.size)
    append(" parallel sub-agent task(s) have finished; their results are below. Continue the current work from them and do not repeat what is already done.")
    results.forEachIndexed { index, result ->
        appendLine()
        appendLine()
        append("## ")
        append(index + 1)
        appendLine()
        append(result.trim())
    }
}

/**
 * 一轮子代理结果的正文。
 *
 * 同一个子代理会分多轮回传：它自己派出去的任务回来后它又跑了一轮，这一轮同样要送回父会话。
 * [round] 是子代理会话的第几轮（每条用户消息开一轮），父会话据此区分「新的一轮」和「重复投递」。
 */
/**
 * 一轮无人接走的已知失败的回执正文。
 *
 * [reason] 只说分类（等待审批没人会点 / 没产出文本 / 生成失败等），不复制底层异常堆栈。
 * 它会被持久化到 [me.rerere.rikkahub.data.ai.subagent.SubAgentResultStore]，父会话空闲或
 * 正在生成时都会当异常通知收到；等待者当场接走的那一份不重复入队。
 */
internal fun formatSubAgentRoundFailure(
    assistantName: String,
    conversationId: Uuid,
    reason: String,
): String = buildString {
    append("Sub-agent \"")
    append(assistantName.ifBlank { conversationId.toString() })
    append("\" (conversation ")
    append(conversationId)
    append(") ended without a result: ")
    append(reason)
    append(". Do not wait for it again.")
}


/** 父回合里一份已叫醒等待者的交接；noticeId 非空表示它已先在通知队列落盘 */
internal data class SubAgentClaim(
    val conversationId: Uuid,
    val text: String,
    val noticeId: Uuid? = null,
    val resultId: Uuid = Uuid.random(),
    val previousTools: Set<Pair<Uuid, String>> = emptySet(),
)

/**
 * 父回合收尾时结算 claims。ConversationSession.finishGeneration 已先 flush：
 * 正常结束可确认通知；异常结束只退回普通结果，通知保留原稳定 ID 等持久节点补投。
 */
internal suspend fun settleSubAgentClaims(
    store: SubAgentResultStore,
    parentConversationId: Uuid,
    claims: Set<SubAgentClaim>,
    generationCause: Throwable?,
) {
    if (generationCause == null) {
        claims.filter { it.noticeId != null }.forEach { store.finishAwait(parentConversationId, it) }
    } else {
        claims.filter { it.noticeId == null }.forEach { claim ->
            store.append(parentConversationId, claim.conversationId, claim.text, claim.resultId)
        }
    }
}

internal enum class SubAgentRoundDisposition {
    COMPLETED,
    EMPTY_RESULT,
    AWAITING_APPROVAL,
    CANCELLED,
    FAILED,
}

/** 审批是待处理状态、取消是用户/生命周期终止；二者都不能冒充生成失败 */
internal fun classifySubAgentRound(
    cause: Throwable?,
    awaitingApproval: Boolean,
    answerBlank: Boolean,
): SubAgentRoundDisposition = when {
    cause is CancellationException -> SubAgentRoundDisposition.CANCELLED
    cause != null -> SubAgentRoundDisposition.FAILED
    awaitingApproval -> SubAgentRoundDisposition.AWAITING_APPROVAL
    answerBlank -> SubAgentRoundDisposition.EMPTY_RESULT
    else -> SubAgentRoundDisposition.COMPLETED
}

internal fun formatSubAgentRoundResult(
    assistantName: String,
    conversationId: Uuid,
    round: Int,
    answer: String,
): String = buildString {
    append("Sub-agent \"")
    append(assistantName.ifBlank { conversationId.toString() })
    append("\" finished round ")
    append(round)
    append(". Conversation ID: ")
    append(conversationId)
    appendLine()
    if (round > 1) {
        appendLine("This round was started by a result its own sub-agents sent back, so only its newest reply is below; earlier rounds are in that conversation.")
    } else {
        appendLine("The full transcript is in that conversation; it is also listed under history and in the task tree.")
    }
    append(answer.trim())
}

/** A stop request can come from app controls or another authorized client, not necessarily a tap. */
internal class RequestedGenerationStop : CancellationException("Stop requested")

/** Never send provider error text, request URLs or stack traces to the parent. */
internal fun subAgentFailureReason(cause: Throwable?): String {
    if (cause is RequestedGenerationStop) return "[STOP_REQUESTED] stopped by explicit request"
    if (cause is kotlinx.coroutines.TimeoutCancellationException) return "[TIMEOUT] generation timed out"
    if (cause is CancellationException) return "[CANCELLED] generation was cancelled; origin unknown"
    var current = cause
    repeat(10) {
        val error = current ?: return "[FAILED] generation failed"
        when (error) {
            is java.net.SocketTimeoutException, is java.util.concurrent.TimeoutException,
            is kotlinx.coroutines.TimeoutCancellationException -> return "[TIMEOUT] generation timed out"
            is java.net.SocketException, is java.net.UnknownHostException,
            is javax.net.ssl.SSLException -> return "[NETWORK] connection failed or was interrupted"
            is me.rerere.ai.util.HttpException -> return "[HTTP] request returned an error"
        }
        current = error.cause
    }
    return "[FAILED] generation failed"
}
