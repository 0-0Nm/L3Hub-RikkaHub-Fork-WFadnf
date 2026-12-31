package me.rerere.ai.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.sum
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.ui.ToolStop
import me.rerere.ai.ui.LiveMcpCall
import me.rerere.ai.ui.StreamChunkHandler
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.finishReasoning
import me.rerere.ai.util.json
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.TimeMark
import kotlin.time.TimeSource

// 输出为空的工具会被当成没执行过，之后每一步都会再执行一次，所以换成占位文本
private const val EMPTY_TOOL_OUTPUT = "(no output)"

private class StreamChunkHandlingException(override val cause: Throwable) : RuntimeException(cause)

private const val VERIFY = "MCP 可能已发送，结果未知；请先核对原操作，勿重发"
private const val LOST = "MCP 已返回但本地结果不完整；请先核对原操作，勿重发"
private const val STOPPED = "原批次已停止，请先核对各项结果"

// Notices are not a new user instruction and cannot lift a stop.
fun List<UIMessage>.toolStopReason(): String? = activeToolStop()?.reason

class ActiveToolStop(val message: UIMessage, val reason: String)

fun List<UIMessage>.activeToolStop(): ActiveToolStop? {
    val last = lastOrNull { !it.isSubAgentNotice && !it.isNoticeOnly && !it.isSynthetic &&
        !it.isContextCheckpoint && (it.role == MessageRole.USER || it.getTools().any { t -> t.localStop != null })
    } ?: return null
    if (last.role != MessageRole.ASSISTANT) return null
    val calls = last.getTools()
    val reason = when {
        calls.any { it.localStop == ToolStop.UNCONFIRMED } -> VERIFY
        calls.any { it.localStop == ToolStop.RESPONSE_LOST } -> LOST
        calls.any { it.localStop == ToolStop.REVIEW } -> STOPPED
        else -> return null
    }
    return ActiveToolStop(last, reason)
}

private val reviewReasons = setOf(VERIFY, LOST, STOPPED, "MCP 调用准备失败",
    "工具不可用", "参数无效", "调用标识不唯一", "缺少用户许可", "工具不可用或不唯一", "执行身份变化",
    "缺少一次性许可", "任务或调用变化", "执行范围变化", "许可过期", "执行会话变化", "助手身份变化",
    "超出授权范围", "权限无法核实", "任务变化", "工作区绑定变化", "会话权限变化", "工作目录变化",
    "工作区权限变化", "助手身份失效", "助手权限变化", "派发权限变化", "MCP 配置失效", "MCP 权限变化",
    "配置变化", "许可失效", "子任务变化", "会话指令变化", "用户轮次或分支变化", "模型或路由变化",
    "会话工具配置变化", "MCP 会话失效", "MCP 连接失效", "MCP 连接变化",
)

private fun safeReviewReason(value: String) = value.takeIf { it in reviewReasons } ?: "工具授权失效"

class ToolReviewRequired(detail: String = "工具授权失效") : IllegalStateException("${safeReviewReason(detail)}，本轮已停止") {
    val reason = safeReviewReason(detail)
}

internal class AgentLoop(
    private val request: AgentRequest,
    private val hooks: AgentHooks,
    private val events: FlowCollector<AgentEvent>,
) {
    private val reviewBlocked = java.util.concurrent.atomic.AtomicReference<String?>(null)

    private fun trace(name: String) = runCatching { request.beginTrace?.invoke(name) }.getOrNull()

    private fun ToolTrace?.note(phase: ToolPhase, reason: String? = null) {
        runCatching { this?.event(phase, reason) }
    }

    private fun observeBlock(reason: String, entered: Boolean = false) {
        runCatching { request.onReviewBlocked?.invoke(reason, entered) }
    }

    private val stops = java.util.concurrent.ConcurrentHashMap<String, ToolStop>()
    private val notStarted = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())

    private fun UIMessagePart.Tool.settle(result: List<UIMessagePart>, end: kotlin.time.Instant?) = copy(
        output = result, liveMcp = null, localStop = stops[toolCallId],
        startedAt = if (toolCallId in notStarted) null else startedAt,
        finishedAt = if (toolCallId in notStarted) null else end,
    )

    private val history: List<UIMessage>

    // 本轮的助手消息；新的一轮在第一次请求模型时才创建
    private var message: UIMessage?

    init {
        val last = request.messages.lastOrNull()
        if (last?.role == MessageRole.ASSISTANT) {
            history = request.messages.dropLast(1)
            message = last
        } else {
            history = request.messages
            message = null
        }
    }

    private class WorkspaceBoundary : CancellationException()

    private suspend fun checkpoint() {
        currentCoroutineContext().ensureActive()
        val waiting = request.workspaceWaiting?.invoke() == true
        currentCoroutineContext().ensureActive()
        if (waiting) throw WorkspaceBoundary()
    }

    suspend fun run() {
        try {
            drive()
        } catch (_: WorkspaceBoundary) {
            currentCoroutineContext().ensureActive()
            // No synthetic MessageUpdated when the first request was blocked.
            val snapshot = message ?: UIMessage(role = MessageRole.ASSISTANT, parts = emptyList())
            events.emit(AgentEvent.Finished(snapshot, AgentFinishReason.WaitingForWorkspace))
        }
    }

    private suspend fun drive() {
        currentCoroutineContext().ensureActive()
        request.messages.toolStopReason()?.let { throw ToolReviewRequired(it) }
        var steps = 0
        while (true) {
            checkpoint()
            val current = message
            var toolsExecuted = false
            if (current != null && current.getTools().any { !it.isExecuted }) {
                if (request.admitCall != null) {
                    val ids = current.getTools().map { it.toolCallId }
                    if (ids.any { it.isBlank() } || ids.distinct().size != ids.size) {
                        trace("").note(ToolPhase.BLOCKED, "调用标识不唯一")
                        observeBlock("调用标识不唯一")
                        throw ToolReviewRequired("调用标识不唯一")
                    }
                }
                val batch = current.getTools()
                val proposal = batch.firstOrNull { !it.isExecuted && it.toolName == "workspace_request" }
                if (proposal != null) {
                    // Never resume a serialized proposal or treat an Approved flag as a user gesture.
                    val admit = request.admitCall
                    val preview = request.previewWorkspace
                    if (steps == 0 || batch.size != 1 || proposal.approvalState != ToolApprovalState.Auto ||
                        request.tools.count { it.name == proposal.toolName } != 1 || request.workspaceWaiting == null ||
                        admit == null || preview == null || admit(current, proposal) != null)
                        throw ToolReviewRequired("工作区提议不可用")
                    checkpoint()
                    if (!preview(current, proposal)) throw ToolReviewRequired("工作区提议无效")
                    updateTool(proposal.toolCallId) { it.copy(output = listOf(UIMessagePart.Text(
                        "模型提议已送本机 Lab 预览。未提交、未授权；请用户确认或拒绝，勿重提。"))) }
                    return finish(AgentFinishReason.WaitingForWorkspace)
                }
                val pending = requestApprovals(current)
                if (pending.isNotEmpty()) return finish(AgentFinishReason.AwaitingApproval(pending))
                executeTools()
                currentCoroutineContext().ensureActive()
                reviewBlocked.get()?.let { throw ToolReviewRequired(it) }
                checkpoint()
                toolsExecuted = true
            } else if (current != null && steps > 0) {
                return finish(AgentFinishReason.Completed)
            }
            if (steps == request.maxSteps) return finish(AgentFinishReason.StepLimitReached)
            // 只在刚执行完工具时问：接着一条已经执行完的消息继续时不问，否则暂停之后再运行又会立刻暂停
            if (toolsExecuted && hooks.shouldPause(checkNotNull(message))) return finish(AgentFinishReason.Paused)
            checkpoint()
            generateStep()
            steps++
        }
    }

    // 新的工具调用按定义判断是否需要审批，需要的标为 Pending；返回仍在等待审批的调用
    private suspend fun requestApprovals(current: UIMessage): Set<String> {
        val updated = current.copy(
            parts = current.parts.map { part ->
                if (part is UIMessagePart.Tool && !part.isExecuted &&
                    part.approvalState == ToolApprovalState.Auto &&
                    requiresApproval(part)
                ) {
                    part.copy(approvalState = ToolApprovalState.Pending)
                } else {
                    part
                }
            }
        )
        if (updated != current) update(updated)
        return updated.getTools().filter { it.isPending }.mapTo(LinkedHashSet()) { it.toolCallId }
    }

    // 审批回调可能是工具作者写的任意代码，抛异常时按需要审批处理，不能让它中断整轮生成
    private fun requiresApproval(part: UIMessagePart.Tool): Boolean = runCatching {
        findTool(part.toolName)?.needsApproval?.invoke(part.inputAsJson()) == true
    }.getOrDefault(true)

    private suspend fun generateStep() {
        appendPendingParts()
        val current = message
        val step = hooks.prepareStep(if (current == null) history else history + current)
        val params = step.params.copy(tools = request.tools)
        val base = current?.let { it.copy(modelId = it.modelId ?: params.model.id) }
            ?: UIMessage(
                role = MessageRole.ASSISTANT,
                parts = emptyList(),
                modelId = params.model.id,
            )
        val generated = if (request.stream) {
            stream(step.messages, params, base, step.onProviderOutput)
        } else {
            generate(step.messages, params, base, step.onProviderOutput)
        }
        update(hooks.finishStep(generated, newPartsFrom = base.parts.size).copy(finishedAt = now()))
    }

    // 续写普通回复时最后一个 part 不是执行完的工具或通知，这时追加会把续写变成新的一轮
    private suspend fun appendPendingParts() {
        val current = message
        if (current != null && !current.parts.lastOrNull().isModelsTurn()) return
        val parts = hooks.pendingParts(current)
        if (parts.isEmpty()) return
        val base = current ?: UIMessage(role = MessageRole.ASSISTANT, parts = emptyList())
        update(base.copy(parts = base.parts + parts))
    }

    private suspend fun stream(
        messages: List<UIMessage>,
        params: TextGenerationParams,
        base: UIMessage,
        onProviderOutput: (suspend () -> Unit)?,
    ): UIMessage {
        // 多轮工具调用共用同一条助手消息，消息上已有的 usage 和耗时来自之前的步骤。
        // 本步从清空的统计开始（merge 只适合同一次请求内的快照），再与之前的步骤累加。
        val stepStart = base.copy(usage = null, generationTimeMs = null)
        var outputReported = false
        return try {
            withRetry(request.retry, onRetry = { checkpoint(); events.emit(AgentEvent.Retrying(it)) }) {
                // 每次重试都从本步开始时的消息重新合并，不会把重试的响应接在已经展示的半截回复后面；
                // 各次尝试共用同一个消息 id，调用方直接覆盖即可。
                val handler = StreamChunkHandler(params.model)
                var attempt = stepStart
                var firstChunk: TimeMark? = null
                checkpoint()
                request.beforeProvider?.invoke()
                request.provider.streamText(request.providerSetting, messages, params).collect { chunk ->
                    try {
                        val mark = firstChunk ?: TimeSource.Monotonic.markNow().also { firstChunk = it }
                        attempt = handler.handle(listOf(attempt), chunk).single()
                        if (onProviderOutput != null && !outputReported &&
                            attempt.parts.subList(base.parts.size, attempt.parts.size).any { it.isProviderOutput() }
                        ) {
                            outputReported = true
                            onProviderOutput()
                        }
                        preview(attempt.withStepStats(base, mark.elapsedNow()), newPartsFrom = base.parts.size, streaming = true)
                        if (request.pauseAfterText != null &&
                            (attempt.parts.lastOrNull() as? UIMessagePart.Text)?.text?.isNotBlank() == true &&
                            attempt.parts.size > base.parts.size && attempt.getTools().isEmpty() &&
                            request.pauseAfterText.invoke()) throw ModelTextPaused()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        // 合并失败或下游处理失败都不是网络故障，不能重放模型请求
                        throw StreamChunkHandlingException(e)
                    }
                }
                attempt.withStepStats(base, firstChunk?.elapsedNow() ?: Duration.ZERO)
            }
        } catch (e: StreamChunkHandlingException) {
            throw e.cause
        }
    }

    private suspend fun generate(
        messages: List<UIMessage>,
        params: TextGenerationParams,
        base: UIMessage,
        onProviderOutput: (suspend () -> Unit)?,
    ): UIMessage {
        // 非流式拿不到首 token 时间，只能统计最后一次尝试的整个请求耗时
        var requestMark = TimeSource.Monotonic.markNow()
        val result = withRetry(request.retry, onRetry = { checkpoint(); events.emit(AgentEvent.Retrying(it)) }) {
            requestMark = TimeSource.Monotonic.markNow()
            checkpoint()
            request.beforeProvider?.invoke()
            request.provider.generateText(request.providerSetting, messages, params)
        }
        val requestTime = requestMark.elapsedNow()
        if (onProviderOutput != null && result.message.parts.any { it.isProviderOutput() }) {
            onProviderOutput()
        }
        // 和流式一样只追加 part，不并进之前步骤的文本或推理里，否则 newPartsFrom 之后就不全是这一步的内容了。
        // 一次请求只有一份 usage；没有返回时保持为空，累加时沿用之前步骤的统计
        val generated = base.copy(
            parts = base.parts + result.message.parts,
            annotations = result.message.annotations.ifEmpty { base.annotations },
            modelId = params.model.id,
            usage = result.usage,
        ).finishReasoning().withStepStats(base, requestTime)
        preview(generated, newPartsFrom = base.parts.size)
        return generated
    }

    // 连续只读调用并发跑，整组收齐再写回；写操作仍按顺序逐项写回。
    private suspend fun executeTools() {
        val tools = checkNotNull(message).getTools().filter { !it.isExecuted }
        var index = 0
        while (index < tools.size) {
            currentCoroutineContext().ensureActive()
            if (reviewBlocked.get() != null) {
                // Do not consult the workspace or consume another permit to settle the tail.
                val tail = tools.drop(index).associate { it.toolCallId to execute(it) }
                val current = checkNotNull(message)
                update(current.copy(parts = current.parts.map { part ->
                    if (part is UIMessagePart.Tool && part.toolCallId in tail)
                        part.settle(tail.getValue(part.toolCallId), null) else part
                }))
                return
            }
            checkpoint()
            // A gated task cannot pre-start siblings, even for read-only definitions.
            if (request.workspaceWaiting == null && canRunInParallel(tools[index])) {
                var end = index + 1
                while (end < tools.size && canRunInParallel(tools[end])) end++
                executeParallel(tools.subList(index, end))
                index = end
            } else {
                executeOne(tools[index])
                index++
            }
        }
    }

    private suspend fun executeOne(tool: UIMessagePart.Tool) {
        // 只给真正运行的工具计时；开始时先写一次，界面才能在执行中实时显示耗时
        val runs = tool.approvalState == ToolApprovalState.Auto || tool.approvalState == ToolApprovalState.Approved
        if (runs) updateTool(tool.toolCallId) {
            // The empty channel is not execution evidence.
            val live = if (findTool(tool.toolName)?.name?.startsWith("mcp__") == true) LiveMcpCall() else null
            it.copy(startedAt = Clock.System.now(), finishedAt = null, liveMcp = live,
                // A recovered start frame is not evidence that it is safe to retry.
                localStop = when {
                    live != null && findTool(tool.toolName)?.isReadOnly != true -> ToolStop.UNCONFIRMED
                    else -> null
                })
        }
        val output = execute(tool)
        updateTool(tool.toolCallId) {
            it.settle(output, if (runs) Clock.System.now() else it.finishedAt)
        }
    }

    private suspend fun executeParallel(group: List<UIMessagePart.Tool>) {
        val started = Clock.System.now()
        group.forEachIndexed { index, tool ->
            updateTool(tool.toolCallId, parallelBatch = group.size > 1 && index == group.lastIndex) {
                // Never resume a partial guarded group while a sibling decision is outstanding.
                it.copy(startedAt = started, finishedAt = null,
                    liveMcp = if (tool.toolName.startsWith("mcp__")) LiveMcpCall() else null,
                    localStop = if (group.size > 1 && request.admitCall != null) ToolStop.REVIEW else null)
            }
        }
        val results = coroutineScope {
            group.map { tool ->
                async { tool.toolCallId to execute(tool) }
            }.awaitAll()
        }
        val finished = Clock.System.now()
        // Publish all outcomes together; no resumable prefix between a rejection and its peers.
        val outputs = results.toMap()
        val current = checkNotNull(message)
        update(current.copy(parts = current.parts.map { part ->
            if (part is UIMessagePart.Tool && part.toolCallId in outputs)
                part.settle(outputs.getValue(part.toolCallId), finished) else part
        }))
    }

    private fun canRunInParallel(tool: UIMessagePart.Tool): Boolean {
        val runs = tool.approvalState == ToolApprovalState.Auto || tool.approvalState == ToolApprovalState.Approved
        if (!runs) return false
        val definition = findTool(tool.toolName) ?: return false
        return definition.isReadOnly
    }

    private suspend fun updateTool(
        toolCallId: String,
        parallelBatch: Boolean = false,
        transform: (UIMessagePart.Tool) -> UIMessagePart.Tool,
    ) {
        val current = checkNotNull(message)
        update(
            current.copy(
                parts = current.parts.map { part ->
                    if (part is UIMessagePart.Tool && part.toolCallId == toolCallId) transform(part) else part
                }
            ),
            parallelBatch = parallelBatch,
        )
    }

    private suspend fun execute(tool: UIMessagePart.Tool): List<UIMessagePart> =
        when (val state = tool.approvalState) {
            is ToolApprovalState.Denied -> {
                trace(tool.toolName).note(ToolPhase.BLOCKED, "用户拒绝")
                observeBlock("用户拒绝")
                errorOutput("Tool execution denied by user. Reason: ${state.reason.ifBlank { "No reason provided" }}")
            }

            is ToolApprovalState.Answered -> listOf(UIMessagePart.Text(state.answer))
            ToolApprovalState.Auto, ToolApprovalState.Approved -> runTool(tool)
            ToolApprovalState.Pending -> error("Tool ${tool.toolCallId} is still waiting for approval")
        }

    private suspend fun runTool(tool: UIMessagePart.Tool): List<UIMessagePart> {
        val sink = trace(tool.toolName)
        val live = if (tool.toolName.startsWith("mcp__"))
            message?.getTools()?.singleOrNull { it.toolCallId == tool.toolCallId }?.liveMcp else null
        var entered = false
        fun blocked(reason: String): List<UIMessagePart> {
            val safe = safeReviewReason(reason)
            // Publish before diagnostics or any observer (which may unblock a sibling).
            reviewBlocked.compareAndSet(null, safe)
            stops[tool.toolCallId] = ToolStop.REVIEW
            if (!entered || live != null) notStarted.add(tool.toolCallId)
            val phase = when {
                live != null -> ToolPhase.MCP_BEFORE
                entered -> ToolPhase.BLOCKED_INSIDE
                else -> ToolPhase.BLOCKED
            }
            sink.note(phase, safe)
            observeBlock(safe, entered)
            val status = when {
                live != null -> "未执行远端工具，未调用 MCP SDK"
                entered -> "已进入执行器，未确认完成"
                else -> "未执行"
            }
            return errorOutput("$safe，$status；本轮已停止，请勿自动重试")
        }
        fun skipped(): List<UIMessagePart> {
            stops[tool.toolCallId] = ToolStop.REVIEW
            notStarted.add(tool.toolCallId)
            sink.note(ToolPhase.BLOCKED, STOPPED)
            return errorOutput("同批已停止，本调用未执行；请勿自动重试")
        }
        val readOnly = findTool(tool.toolName)?.isReadOnly == true
        fun incomplete(response: Boolean): List<UIMessagePart> {
            val reason = if (response) LOST else VERIFY
            if (!readOnly) {
                reviewBlocked.compareAndSet(null, reason)
                stops[tool.toolCallId] = if (response) ToolStop.RESPONSE_LOST else ToolStop.UNCONFIRMED
            }
            sink.note(if (response) ToolPhase.MCP_OUTPUT_LOST else ToolPhase.MCP_UNCONFIRMED)
            return errorOutput(reason)
        }
        try {
            if (reviewBlocked.get() != null) return skipped()
            val definition = findTool(tool.toolName) ?: if (request.admitCall != null) {
                return blocked("工具不可用")
            } else error("Tool ${tool.toolName} not found")
            val args = runCatching { json.parseToJsonElement(tool.input.ifBlank { "{}" }) }
                .getOrElse {
                    if (request.admitCall != null) return blocked("参数无效")
                    error("Invalid tool arguments JSON for ${tool.toolName}: ${it.message}")
                }
            request.admitCall?.let { admit ->
                val current = checkNotNull(message)
                if (tool.toolCallId.isBlank() || current.getTools().count { it.toolCallId == tool.toolCallId } != 1)
                    return blocked("调用标识不唯一")
                if (tool.approvalState == ToolApprovalState.Auto &&
                    runCatching { definition.needsApproval(args) }.getOrDefault(true))
                    return blocked("缺少用户许可")
                if (reviewBlocked.get() != null) return skipped()
                admit(current, tool)?.let { return blocked(it) }
            }
            checkpoint()
            suspend fun start(): List<UIMessagePart> {
                // Atomic read is the start linearization point; no suspension before entry.
                currentCoroutineContext().ensureActive()
                if (reviewBlocked.get() != null) return skipped()
                entered = true
                sink.note(ToolPhase.ENTER)
                return definition.execute(args)
            }
            val result = if (live == null) start() else kotlinx.coroutines.withContext(live) { start() }
            if (!entered) return result
            if (live?.stage == LiveMcpCall.Stage.TRANSPORT) return incomplete(false)
            sink.note(when (live?.sdkError) {
                false -> ToolPhase.MCP_OK
                true -> ToolPhase.MCP_ERROR
                null -> if (live?.stage == LiveMcpCall.Stage.RESPONSE) ToolPhase.MCP_RESPONSE else ToolPhase.RETURNED
            })
            return result.ifEmpty { listOf(UIMessagePart.Text(EMPTY_TOOL_OUTPUT)) }
        } catch (e: CancellationException) {
            // SDK timeouts can cancel a nested scope without cancelling the parent.
            if (e is kotlinx.coroutines.TimeoutCancellationException &&
                live?.stage == LiveMcpCall.Stage.TRANSPORT && currentCoroutineContext().isActive)
                return incomplete(false)
            if (entered) sink.note(when (live?.stage) {
                LiveMcpCall.Stage.TRANSPORT -> ToolPhase.MCP_CANCELLED
                LiveMcpCall.Stage.RESPONSE -> ToolPhase.MCP_OUTPUT_LOST
                else -> ToolPhase.CANCELLED
            })
            throw e
        } catch (e: Throwable) {
            currentCoroutineContext().ensureActive()
            when (live?.stage) {
                LiveMcpCall.Stage.TRANSPORT -> return incomplete(false)
                LiveMcpCall.Stage.RESPONSE -> return incomplete(true)
                else -> Unit
            }
            if (e is ToolReviewRequired) return blocked(e.reason)
            if (!entered && request.admitCall != null) return blocked("权限无法核实")
            if (live != null) {
                if (!readOnly) return blocked("MCP 调用准备失败")
                sink.note(ToolPhase.MCP_BEFORE)
                return errorOutput("MCP 调用准备失败，未调用 SDK")
            }
            if (entered) sink.note(ToolPhase.UNKNOWN)
            return errorOutput("[${e.javaClass.name}] ${e.message}\n${e.stackTraceToString()}")
        }
    }

    private fun findTool(name: String) =
        request.tools.find { it.name == name } ?: request.executorOnlyTools.find { it.name == name }

    private suspend fun update(updated: UIMessage, parallelBatch: Boolean = false) {
        message = updated
        events.emit(AgentEvent.MessageUpdated(updated, parallelBatch = parallelBatch))
    }

    // 生成中途的内容只发给调用方，这一步结束前循环内部一直基于原始内容合并
    private suspend fun preview(generating: UIMessage, newPartsFrom: Int, streaming: Boolean = false) {
        val frame = hooks.previewStep(generating, newPartsFrom)
        val body = frame.parts.lastOrNull() as? UIMessagePart.Text
        events.emit(AgentEvent.MessageUpdated(frame,
            streamingBody = streaming && frame.parts.size > newPartsFrom && body != null && body.text.isNotBlank()))
    }

    private suspend fun finish(reason: AgentFinishReason) {
        checkpoint()
        events.emit(AgentEvent.Finished(checkNotNull(message), reason))
    }
}

// Only call this on newly generated parts, before any display transforms. Start/finish chunks,
// usage, and metadata alone do not count; a newly named tool call does.
private fun UIMessagePart.isProviderOutput(): Boolean = when (this) {
    is UIMessagePart.Text -> text.isNotBlank()
    is UIMessagePart.Reasoning -> reasoning.isNotBlank()
    is UIMessagePart.Tool -> toolName.isNotBlank()
    is UIMessagePart.ServerTool -> toolName.isNotBlank() || output != null
    is UIMessagePart.Image -> url.isNotBlank() && (!url.startsWith("data:") || url.substringAfter(',', "").isNotBlank())
    else -> false
}

private fun UIMessagePart?.isModelsTurn() =
    (this is UIMessagePart.Tool && isExecuted) || this is UIMessagePart.Notice

private fun errorOutput(error: String): List<UIMessagePart> =
    listOf(UIMessagePart.Text(buildJsonObject { put("error", error) }.toString()))

// 把本步的 usage 和生成耗时累加到之前步骤的统计上；接收者只带本步的 usage
private fun UIMessage.withStepStats(stepBase: UIMessage, stepTime: Duration): UIMessage = copy(
    usage = stepBase.usage.sum(usage),
    generationTimeMs = (stepBase.generationTimeMs ?: 0L) + stepTime.inWholeMilliseconds,
    // 上下文占用只看最后一次请求，usage 是多步累计值；本步没返回 usage 时沿用之前步骤的
    lastUsage = usage ?: stepBase.lastUsage,
    stepCount = (stepBase.stepCount ?: 0) + 1,
)

private fun now() = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault())
