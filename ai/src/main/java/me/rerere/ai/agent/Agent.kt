package me.rerere.ai.agent

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import me.rerere.ai.core.Tool
import me.rerere.ai.provider.Provider
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart

/**
 * 一次 agent 运行的输入。
 *
 * [messages] 的最后一条是助手消息时，从它继续：先处理它上面还没执行的工具调用（比如审批之后），
 * 再请求模型；否则新建一条助手消息。一次运行只产出这一条助手消息，其余消息只读，不会被改写。
 */
data class AgentRequest(
    val provider: Provider<ProviderSetting>,
    val providerSetting: ProviderSetting,
    val messages: List<UIMessage>,
    val tools: List<Tool> = emptyList(),
    /**
     * 只参与执行、不声明给模型的工具。
     *
     * 应用注入的合成调用（引导、任务清单）如果被模型照着历史误调，会落到这里拿到一句说明，
     * 而不是让这一步以「Tool xxx not found」的堆栈收尾。
     */
    val executorOnlyTools: List<Tool> = emptyList(),
    val stream: Boolean = true,
    /** 最多请求模型的次数 */
    val maxSteps: Int = 256,
    val retry: RetryPolicy = RetryPolicy.NONE,
    // Native latch only. Never derived from generated text, arguments or tool output.
    val workspaceWaiting: (suspend () -> Boolean)? = null,
    // Local preview sink only; receives raw arguments, not a parsed/re-encoded map.
    val previewWorkspace: (suspend (UIMessage, UIMessagePart.Tool) -> Boolean)? = null,
    // Optional observer receives only normalized reasons, never a tool or payload.
    val onReviewBlocked: ((String, Boolean) -> Unit)? = null,
    // Name is consumed synchronously for aliasing. No arguments, outputs or call IDs.
    val beginTrace: ((String) -> ToolTrace?)? = null,
    // Studio binds approvals to a live turn, never just the serialized Approved flag.
    // Called only at provider boundaries, never inside a tool executor.
    val beforeProvider: (suspend () -> Unit)? = null,
    val pauseAfterText: (() -> Boolean)? = null,
    val admitCall: (suspend (UIMessage, UIMessagePart.Tool) -> String?)? = null,
)

class ModelTextPaused : RuntimeException()

enum class ToolPhase { BLOCKED, ENTER, BLOCKED_INSIDE, RETURNED, MCP_OK, MCP_ERROR, UNKNOWN, CANCELLED,
    MCP_BEFORE, MCP_UNCONFIRMED, MCP_RESPONSE, MCP_OUTPUT_LOST, MCP_CANCELLED }

fun interface ToolTrace {
    fun event(phase: ToolPhase, safeReason: String?)
}

/** 调用方在循环各个节点上的介入点 */
interface AgentHooks {
    /**
     * 每次请求模型之前调用，返回这一步实际发出的消息和参数，系统提示词、上下文裁剪、输入转换都在这里做。
     *
     * [messages] 是历史加上本轮的助手消息；第一步还没有内容时不包含它。
     * 返回的 [StepRequest.params] 里的 tools 会被换成 [AgentRequest.tools]，声明给模型的工具和能执行的工具始终是同一份。
     */
    suspend fun prepareStep(messages: List<UIMessage>): StepRequest

    /**
     * 生成过程中每次发出更新之前调用，返回值只用于这一次 [AgentEvent.MessageUpdated]，不会写回循环内部。
     * 适合 think 标签这类要边生成边展示、等这一步结束才真正处理的转换；[newPartsFrom] 的含义同 [finishStep]。
     */
    suspend fun previewStep(message: UIMessage, newPartsFrom: Int): UIMessage = message

    /**
     * 每一步生成结束、执行工具之前调用，返回值作为这一步的结果。
     *
     * 下标 [newPartsFrom] 及之后的 part 是这一步新生成的；之前的来自更早的步骤，已经处理过一次。
     */
    suspend fun finishStep(message: UIMessage, newPartsFrom: Int): UIMessage = message

    /**
     * 请求模型之前、[prepareStep] 之前调用，返回要追加到本轮助手消息末尾的 part，
     * 通常是 [UIMessagePart.Notice]，或者是应用合成的工具调用（引导、任务清单）。
     *
     * 只在轮到模型回复时调用：新的一轮开始时，一批工具执行完之后，或消息以通知结尾时；续写已有的回复时不调用，
     * 否则追加的内容会变成新的一轮。返回的 part 会立即写回消息，调用方取出后应当不再重复返回。
     *
     * [current] 是本轮正在写的助手消息，新的一轮还没有内容时为 null。调用方靠它判断这一批要追加的
     * 内容是不是已经在消息里了——比如清单没变过就不必再贴一遍。
     */
    suspend fun pendingParts(current: UIMessage?): List<UIMessagePart> = emptyList()

    /**
     * 一批工具执行完、再次请求模型之前调用，返回 true 时以 [AgentFinishReason.Paused] 结束这次运行。
     *
     * 这时 [message] 上的工具调用都已经有结果，调用方可以在这里改写历史（比如压缩上下文）再开始下一次运行。
     */
    suspend fun shouldPause(message: UIMessage): Boolean = false
}

data class StepRequest(
    val messages: List<UIMessage>,
    val params: TextGenerationParams,
    /** Called once for this step, on the first new provider output across all attempts. */
    val onProviderOutput: (suspend () -> Unit)? = null,
)

sealed interface AgentEvent {
    /** 本轮助手消息的最新内容，整次运行 id 不变 */
    data class MessageUpdated(
        val message: UIMessage,
        val streamingBody: Boolean = false,
        val parallelBatch: Boolean = false,
    ) : AgentEvent

    /** 请求失败，即将重试；之后再收到 [MessageUpdated] 说明重试的请求已经返回内容 */
    data class Retrying(val attempt: RetryAttempt) : AgentEvent

    /** 运行结束，总是最后一个事件；出错时直接抛出异常，不会发出这个事件 */
    data class Finished(val message: UIMessage, val reason: AgentFinishReason) : AgentEvent
}

sealed interface AgentFinishReason {
    /** 模型最后一步没有再调用工具 */
    data object Completed : AgentFinishReason

    /** Terminal for this invocation. Not a compression checkpoint or a tool approval. */
    data object WaitingForWorkspace : AgentFinishReason

    /** 有工具在等待用户审批；写入审批结果后，用这条消息再运行一次即可继续 */
    data class AwaitingApproval(val toolCallIds: Set<String>) : AgentFinishReason

    /** [AgentHooks.shouldPause] 要求停下：工具都已经执行，模型还没有回复；再运行一次即可继续 */
    data object Paused : AgentFinishReason

    /** 达到 [AgentRequest.maxSteps]，最后一步调用的工具已经执行，但模型还没有回复 */
    data object StepLimitReached : AgentFinishReason
}

/**
 * 运行 agent 循环：请求模型 → 执行工具 → 再请求模型，直到模型不再调用工具、有工具需要审批、调用方要求暂停或达到步数上限。
 *
 * 工具按调用顺序逐个执行，有任意一个需要审批时，同一批的工具都等审批后再一起执行。
 * 返回的 Flow 不切换调度器，Provider 请求和工具执行都在收集方的上下文里运行，需要时由调用方 flowOn。
 * 取消时直接抛出，最后一个 [AgentEvent.MessageUpdated] 就是取消前的状态，已经执行完的工具结果都在里面。
 */
fun runAgent(request: AgentRequest, hooks: AgentHooks): Flow<AgentEvent> = flow {
    require(request.maxSteps > 0) { "maxSteps must be positive" }
    AgentLoop(request, hooks, this).run()
}
