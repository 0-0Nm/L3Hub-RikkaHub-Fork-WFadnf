package me.rerere.rikkahub.ui.components.message

import androidx.compose.ui.util.fastForEachIndexed
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import me.rerere.ai.ui.ReplyPhase
import me.rerere.ai.ui.ServerToolStatus
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.rikkahub.data.ai.isInjectedTool
import me.rerere.rikkahub.data.ai.tools.local.ASK_USER_TOOL_NAME
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.utils.JsonInstant

internal const val CHART_DISPLAY_TOOL_NAME = "chart_display"

/**
 * 思考步骤类型，用于分组 Reasoning、客户端 Tool、ServerTool 和 Notice
 */
sealed interface ThinkingStep {
    data class ReasoningStep(
        val reasoning: UIMessagePart.Reasoning,
    ) : ThinkingStep

    data class ToolStep(
        val tool: UIMessagePart.Tool,
    ) : ThinkingStep

    data class ServerToolStep(
        val tool: UIMessagePart.ServerTool,
    ) : ThinkingStep

    data class NoticeStep(
        val notice: UIMessagePart.Notice,
    ) : ThinkingStep
}

/**
 * 消息部分块类型，用于保持渲染顺序
 */
sealed interface MessagePartBlock {
    data class ThinkingBlock(val steps: List<ThinkingStep>) : MessagePartBlock
    data class ContentBlock(val part: UIMessagePart, val index: Int) : MessagePartBlock

    /** 成功执行的 chart_display 工具调用, 在正文中以图表卡片展示 */
    data class ChartBlock(val tool: UIMessagePart.Tool, val index: Int) : MessagePartBlock
}

/**
 * 将 parts 分组成 ThinkingBlock 和 ContentBlock
 * 连续的 Reasoning、客户端 Tool、ServerTool 和 Notice 会被分组到一个 ThinkingBlock 中
 * 成功执行的 chart_display 原地替换为 ChartBlock (会切断所在的 ThinkingBlock);
 * 生成中或失败的调用仍作为普通 ToolStep 展示
 */
fun List<UIMessagePart>.groupMessageParts(ignoreBlankText: Boolean = false): List<MessagePartBlock> {
    val result = mutableListOf<MessagePartBlock>()
    var currentThinkingSteps = mutableListOf<ThinkingStep>()

    fun flushThinkingSteps() {
        if (currentThinkingSteps.isNotEmpty()) {
            result.add(MessagePartBlock.ThinkingBlock(currentThinkingSteps.toList()))
            currentThinkingSteps = mutableListOf()
        }
    }

    this.fastForEachIndexed { index, part ->
        if (ignoreBlankText && part is UIMessagePart.Text && part.text.isBlank()) return@fastForEachIndexed
        when (part) {
            is UIMessagePart.Reasoning -> {
                currentThinkingSteps.add(ThinkingStep.ReasoningStep(part))
            }

            is UIMessagePart.Tool -> {
                if (part.isSuccessfulChartDisplay()) {
                    flushThinkingSteps()
                    result.add(MessagePartBlock.ChartBlock(part, index))
                } else {
                    currentThinkingSteps.add(ThinkingStep.ToolStep(part))
                }
            }

            is UIMessagePart.ServerTool -> {
                currentThinkingSteps.add(ThinkingStep.ServerToolStep(part))
            }

            is UIMessagePart.Notice -> {
                currentThinkingSteps.add(ThinkingStep.NoticeStep(part))
            }

            else -> {
                flushThinkingSteps()
                result.add(MessagePartBlock.ContentBlock(part, index))
            }
        }
    }
    flushThinkingSteps()
    return result
}

private fun UIMessagePart.Tool.isSuccessfulChartDisplay(): Boolean {
    if (toolName != CHART_DISPLAY_TOOL_NAME || !isExecuted) return false
    val outputText = output.filterIsInstance<UIMessagePart.Text>().joinToString("\n") { it.text }
    val result = runCatching { JsonInstant.parseToJsonElement(outputText) }.getOrNull() as? JsonObject
    return (result?.get("success") as? JsonPrimitive)?.booleanOrNull == true
}

internal enum class StepTitle { Answer, Approval, Tool, Parallel, Typing, Active, Done, Stopped, Failed, History }

internal data class StepSummary(
    val steps: Int,
    val answer: Boolean,
    val approval: Boolean,
    val incomplete: Boolean,
    val running: Int,
    val label: String?,
    val liveMcp: me.rerere.ai.ui.LiveMcpCall? = null,
    val toolFailed: Boolean = false,
) {
    val pending get() = answer || approval

    fun calling(phase: ReplyPhase, collapsed: Boolean) =
        liveMcp.takeIf { collapsed && title(phase) == StepTitle.Tool }?.service

    fun title(phase: ReplyPhase): StepTitle = when {
        answer -> StepTitle.Answer
        approval -> StepTitle.Approval
        phase == ReplyPhase.Stopped -> StepTitle.Stopped
        phase == ReplyPhase.Failed -> StepTitle.Failed
        phase == ReplyPhase.Completed && !incomplete && steps > 0 -> StepTitle.Done
        phase == ReplyPhase.Parallel -> if (running > 1) StepTitle.Parallel else StepTitle.Active
        phase != ReplyPhase.Active && phase != ReplyPhase.Typing -> StepTitle.History
        running == 1 -> StepTitle.Tool
        phase == ReplyPhase.Typing -> StepTitle.Typing
        else -> StepTitle.Active
    }
}

// Count timeline rows, not blocks, model requests, or synthetic reminders.
internal fun List<MessagePartBlock>.stepSummary(): StepSummary {
    var steps = 0
    var answer = false
    var approval = false
    var incomplete = false
    var toolFailed = false
    var first: UIMessagePart.Tool? = null
    val ids = mutableSetOf<String>()
    var ambiguous = false
    for (block in this) when (block) {
        is MessagePartBlock.ChartBlock -> steps++
        is MessagePartBlock.ContentBlock -> Unit
        is MessagePartBlock.ThinkingBlock -> for (row in block.steps) when (row) {
            is ThinkingStep.NoticeStep -> Unit
            is ThinkingStep.ReasoningStep -> {
                steps++
                if (row.reasoning.finishedAt == null) incomplete = true
            }
            is ThinkingStep.ServerToolStep -> {
                steps++
                if (row.tool.status == ServerToolStatus.FAILED) toolFailed = true
                if (row.tool.status != ServerToolStatus.COMPLETED) incomplete = true
            }
            is ThinkingStep.ToolStep -> {
                val tool = row.tool
                if (tool.isPending) {
                    if (tool.toolName == ASK_USER_TOOL_NAME) answer = true else approval = true
                }
                if (tool.isInjectedTool()) continue
                steps++
                val output = (tool.output.singleOrNull() as? UIMessagePart.Text)?.text
                val error = output?.startsWith("{\"error\":") == true
                if (error && tool.approvalState !is ToolApprovalState.Denied) toolFailed = true
                if (!tool.isExecuted || tool.approvalState is ToolApprovalState.Denied || error) incomplete = true
                if (!tool.isExecutingStep()) continue
                // AgentLoop.executeParallel stamps one shared start on its read-only batch.
                val batch = first ?: tool.also { first = it }
                if (tool.startedAt != batch.startedAt || tool.toolCallId.isBlank() || !ids.add(tool.toolCallId)) {
                    ambiguous = true
                }
            }
        }
    }
    val single = first.takeIf { ids.size == 1 && !ambiguous }
    return StepSummary(steps, answer, approval, incomplete, if (ambiguous) 0 else ids.size,
        single?.safeStepLabel(), single?.liveMcp, toolFailed)
}

internal fun List<UIMessagePart>.splitStreamingBody(): Pair<List<UIMessagePart>, UIMessagePart.Text?> {
    val body = (lastOrNull() as? UIMessagePart.Text)?.takeIf { it.text.isNotBlank() }
    return (if (body == null) this else subList(0, lastIndex)) to body
}

// Chat only: export keeps the original part boundaries. Indices refer to the
// ordered blocks, never to the changing length or contents of a tool call.
internal class ChatTimeline(val blocks: List<MessagePartBlock>) {
    private val lastGroup = blocks.indexOfLast { it is MessagePartBlock.ThinkingBlock }

    fun phaseAt(index: Int, reply: ReplyPhase): ReplyPhase = when {
        reply == ReplyPhase.Completed -> reply
        index != lastGroup -> ReplyPhase.Unknown
        index != blocks.lastIndex && (reply == ReplyPhase.Active || reply == ReplyPhase.Parallel) -> ReplyPhase.Unknown
        else -> reply
    }
}

internal fun List<UIMessagePart>.chatTimeline() = ChatTimeline(groupMessageParts(ignoreBlankText = true))

internal fun stepGroupKey(messageKey: String, index: Int) = "$messageKey:steps:$index"

internal class StepGroup(private val block: MessagePartBlock.ThinkingBlock) {
    val summary = listOf(block).stepSummary()
    private val actions = block.steps.filter { it is ThinkingStep.ToolStep && it.tool.isPending }

    fun expanded(manual: Boolean?, autoClose: Boolean) = manual ?: !autoClose
    fun visible(expanded: Boolean) = if (expanded) block.steps else actions
}
