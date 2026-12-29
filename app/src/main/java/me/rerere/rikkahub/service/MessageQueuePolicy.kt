package me.rerere.rikkahub.service

/**
 * 消息队列关闭时，一次发送该怎么处理。
 *
 * 关掉开关以后不允许有任何用户消息在收件箱里等待：能立刻开一轮就 [Dispatch]，
 * 正在生成可打断，等待审批时必须先显式处理。
 */
internal enum class UnqueuedSend {
    /** 现在就能开一轮，立刻派发 */
    Dispatch,

    Blocked,

    /** 正在生成：打断这一轮，这一轮收尾后立刻发 */
    Interrupt,

    /** 系统回投（子代理结果）：不是用户输入，忙时留在调用方，不打断当前回复 */
    DeferNotice,
}

/**
 * 判定顺序就是优先级：
 *
 * - 系统回投永远不打断正在进行的任何工作，只在完全空闲时投递
 * - 正在生成（压缩上下文也占着任务槽）：直接打断
 * - 等审批不隐式取消任何调用。
 * - 剩下就是立刻派发
 */
internal fun decideUnqueuedSend(
    notice: Boolean,
    hasJob: Boolean,
    awaitingApproval: Boolean,
): UnqueuedSend = when {
    notice && (hasJob || awaitingApproval) -> UnqueuedSend.DeferNotice
    notice -> UnqueuedSend.Dispatch
    awaitingApproval -> UnqueuedSend.Blocked
    hasJob -> UnqueuedSend.Interrupt
    else -> UnqueuedSend.Dispatch
}

/**
 * 收件箱现在能不能派发下一条。
 *
 * 两种队列设置都不能代替工具决定。
 */
@Suppress("UNUSED_PARAMETER")
internal fun canDispatchInbox(
    hasJob: Boolean,
    awaitingApproval: Boolean,
    queueEnabled: Boolean,
    hasUserMessage: Boolean,
): Boolean = when {
    hasJob -> false
    awaitingApproval -> false
    else -> true
}
