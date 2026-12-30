package me.rerere.rikkahub.ui.components.message

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import me.rerere.ai.agent.AgentFinishReason
import me.rerere.ai.ui.ReplyPhase
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.service.replyEndPhase
import kotlin.time.Instant
import me.rerere.rikkahub.data.datastore.BackgroundEffectType

class StudioRenderingTest {
    @Test fun missingHeaderDoesNotCreateGenericPath() {
        val shape = JoinedPlanShape(0f, 0f, IntSize.Zero, IntSize.Zero, 14f, false)
        for (size in listOf(Size.Zero, Size(240f, 80f))) {
            val empty = shape.createOutline(size, LayoutDirection.Ltr, Density(1f))
            assertTrue(empty is Outline.Rectangle && empty.rect.isEmpty)
        }
    }

    @Test fun keyboardAndReattachNeverOutlineHost() {
        val shape = JoinedPlanShape(180f, 45f, IntSize.Zero, IntSize.Zero, 14f, false)
        for (direction in LayoutDirection.entries) {
            for (height in listOf(24f, 45f, 92f)) {
                val header = if (height <= 45f) IntSize(90, 26) else IntSize.Zero
                val outline = shape.copy(headerSize = header).createOutline(Size(360f, height), direction, Density(1f))
                val pill = (outline as Outline.Rounded).roundRect
                assertTrue(pill.left == 180f && pill.right == 360f && pill.bottom == minOf(height, 45f))
                assertTrue(pill.topLeftCornerRadius.x == pill.bottom / 2f)
            }
        }
    }

    @Test fun unionDoesNotApplyRectangularGlassLens() {
        assertTrue(joinedPlanEffect(BackgroundEffectType.GLASS) == BackgroundEffectType.BLUR)
        assertTrue(joinedPlanEffect(BackgroundEffectType.BLUR) == BackgroundEffectType.BLUR)
        assertTrue(joinedPlanEffect(BackgroundEffectType.OFF) == BackgroundEffectType.OFF)
    }

    @Test fun hugeMessageSkipsPackingBeforeMeasuringTheDecoration() {
        assertTrue(bubbleDecorationConstraints(974, 1_266_556) == null)
        assertTrue(bubbleDecorationConstraints(974, 0) == null)
        val normal = requireNotNull(bubbleDecorationConstraints(974, 200))
        assertTrue(normal.minWidth == 974 && normal.maxWidth == 974)
        assertTrue(normal.minHeight == 200 && normal.maxHeight == 200)
    }

    @Test fun decorationBudget() {
        assertTrue(bubbleLayerFits(1080, 1600))
        assertTrue(bubbleLayerFits(1024, 4096))
        assertFalse(bubbleLayerFits(1080, 4096))
        assertFalse(bubbleLayerFits(400, 9000))
        assertFalse(bubbleLayerFits(0, 60))
        assertFalse(bubbleLayerFits(Int.MAX_VALUE, Int.MAX_VALUE))
    }
}

class ReplySteps474Test {
    private val now = Instant.fromEpochMilliseconds(1000)
    private val call = UIMessagePart.Tool("id", "get_time_info", "private", startedAt = now)
    private val text = UIMessagePart.Text("body")
    private val done = call.copy(output = listOf(text), finishedAt = now)
    private fun summary(vararg parts: UIMessagePart) = parts.toList().groupMessageParts().stepSummary()

    @Test fun onlyLiveCollapsedSingleCallCanShowLocalService() = kotlinx.coroutines.runBlocking {
        val live = me.rerere.ai.ui.LiveMcpCall()
        val row = call.copy(toolName = "mcp__Spoof__private", liveMcp = live)
        val steps = summary(row)
        assertTrue(steps.label == null && steps.calling(ReplyPhase.Active, true)?.value == null)
        live.duringSdkCall("Local42") {
            assertTrue(steps.calling(ReplyPhase.Active, true)?.value == "Local42")
            assertTrue(steps.calling(ReplyPhase.Active, false) == null)
            for (phase in listOf(ReplyPhase.Stopped, ReplyPhase.Failed, ReplyPhase.Completed, ReplyPhase.Unknown)) {
                assertTrue(steps.calling(phase, true) == null)
            }
            val other = call.copy(toolCallId = "second")
            assertTrue(summary(row, other).calling(ReplyPhase.Parallel, true) == null)
            assertTrue(summary(row, other.copy(approvalState = ToolApprovalState.Pending))
                .calling(ReplyPhase.Active, true) == null)
            assertTrue(summary(row.copy(startedAt = null)).calling(ReplyPhase.Active, true) == null)
            assertTrue(summary(row.copy(output = listOf(text))).calling(ReplyPhase.Active, true) == null)
        }
        assertTrue(live.service.value == null)
    }

    @Test fun onlyConfirmedEndCounts() {
        val rows = summary(UIMessagePart.Reasoning("private"), done, text)
        assertTrue(rows.steps == 2 && rows.running == 0)
        assertTrue(rows.title(replyEndPhase(AgentFinishReason.Completed)) == StepTitle.Done)
        assertTrue(rows.title(replyEndPhase(AgentFinishReason.StepLimitReached)) == StepTitle.Stopped)
        assertTrue(rows.title(ReplyPhase.Stopped) == StepTitle.Stopped)
        assertTrue(rows.title(ReplyPhase.Failed) == StepTitle.Failed)
        assertTrue(rows.title(replyEndPhase(null)) == StepTitle.History)
        assertTrue(rows.title(replyEndPhase(AgentFinishReason.Paused)) == StepTitle.History)
        assertFalse(summary(call).title(ReplyPhase.Completed) == StepTitle.Done)
        val rejected = done.copy(approvalState = ToolApprovalState.Denied())
        assertFalse(summary(rejected).title(ReplyPhase.Completed) == StepTitle.Done)
    }

    @Test fun streamingCanReturnToTools() {
        repeat(3) { assertTrue(summary(done, text).title(ReplyPhase.Typing) == StepTitle.Typing) }
        val next = summary(done, text, call.copy(toolCallId = "next"))
        assertTrue(next.title(ReplyPhase.Active) == StepTitle.Tool && next.label == "get_time_info")
        assertTrue(summary(call.copy(toolName = "private")).label == null)
        assertTrue(summary(call.copy(startedAt = null)).running == 0)
        assertTrue(summary(call).title(ReplyPhase.Unknown) == StepTitle.History)
    }

    @Test fun parallelRequiresSharedStartAndDistinctRunningCalls() {
        val other = call.copy(toolCallId = "other")
        val batch = summary(call, other, call.copy(toolCallId = "queued", startedAt = null))
        assertFalse(batch.title(ReplyPhase.Active) == StepTitle.Parallel)
        assertTrue(batch.title(ReplyPhase.Parallel) == StepTitle.Parallel && batch.running == 2 && batch.steps == 3)
        assertTrue(summary(done, other).running == 1)
        assertFalse(summary(call, call).running > 1)
        assertFalse(summary(call, other.copy(startedAt = Instant.fromEpochMilliseconds(1200))).running > 1)
    }

    @Test fun pendingBeatsCompletionAndTyping() {
        val review = call.copy(approvalState = ToolApprovalState.Pending)
        val ask = review.copy(toolCallId = "ask", toolName = "ask_user")
        assertTrue(summary(review, text).title(ReplyPhase.Typing) == StepTitle.Approval)
        val both = summary(review, ask, text)
        assertTrue(both.pending && both.approval && both.answer && both.running == 0)
        assertTrue(both.title(ReplyPhase.Completed) == StepTitle.Answer)
    }
}

class ToolGroups478Test {
    private val now = Instant.fromEpochMilliseconds(2000)
    private val body = UIMessagePart.Text("one")
    private val call = UIMessagePart.Tool("a", "get_time_info", "{}", startedAt = now)
    private val done = call.copy(output = listOf(body), finishedAt = now)
    private fun ChatTimeline.group(i: Int) = StepGroup(blocks[i] as MessagePartBlock.ThinkingBlock)

    @Test fun firstMiddleAndSingleTailKeepBodyAndOwnCounts() {
        val second = UIMessagePart.Text("two")
        val timeline = listOf(done, body, done, UIMessagePart.Text(" \n"), UIMessagePart.Notice("n", "x"),
            UIMessagePart.Reasoning("r"), done, second, call).chatTimeline()
        assertTrue(timeline.blocks.filterIsInstance<MessagePartBlock.ContentBlock>().map { it.part } == listOf(body, second))
        assertTrue(listOf(0, 2, 4).map { timeline.group(it).summary.steps } == listOf(1, 3, 1))
        for (i in listOf(0, 2, 4)) {
            val group = timeline.group(i)
            assertTrue(group.visible(false).isEmpty() && group.visible(true).isNotEmpty())
            assertTrue(group.summary.title(timeline.phaseAt(i, ReplyPhase.Active)) ==
                if (i == 4) StepTitle.Tool else StepTitle.History)
        }
    }

    @Test fun appendKeepsManualChoiceAndSeparatesBranches() {
        val state = mapOf(stepGroupKey("node:a", 0) to true, stepGroupKey("node:a", 2) to false)
        val parts = listOf(done, body, call)
        for (frame in listOf(parts, parts + done, parts + done + body, parts + done + body + call)) {
            val (prefix, tail) = frame.splitStreamingBody()
            assertTrue(tail == (frame.last() as? UIMessagePart.Text))
            val timeline = prefix.chatTimeline()
            assertTrue(timeline.group(0).expanded(state[stepGroupKey("node:a", 0)], true))
            assertFalse(timeline.group(2).expanded(state[stepGroupKey("node:a", 2)], false))
            assertFalse(timeline.group(0).expanded(state[stepGroupKey("node:b", 0)], true))
            assertTrue(timeline.group(0).expanded(null, false))
        }
    }

    @Test fun appendedTextKeepsPrefixAndDoesNotReanimateEarlierGroups() {
        val prefix = listOf(done, body, done)
        for (text in listOf("t", "typing", "typing more")) {
            val (stable, tail) = (prefix + UIMessagePart.Text(text)).splitStreamingBody()
            assertTrue(stable == prefix && tail?.text == text)
            val timeline = stable.chatTimeline()
            assertTrue(timeline.phaseAt(0, ReplyPhase.Typing) == ReplyPhase.Unknown)
            assertTrue(timeline.group(2).summary.title(timeline.phaseAt(2, ReplyPhase.Typing)) == StepTitle.Typing)
        }
        val server = UIMessagePart.ServerTool("s", "search", status = me.rerere.ai.ui.ServerToolStatus.FAILED)
        val group = listOf(server).chatTimeline().group(0)
        assertTrue(group.summary.toolFailed && group.summary.title(ReplyPhase.Completed) == StepTitle.History)
    }

    @Test fun onlyPendingRowsSurviveCollapse() {
        val review = call.copy(approvalState = ToolApprovalState.Pending)
        val ask = review.copy(toolName = "ask_user", toolCallId = "q")
        val group = listOf(done, review, done, ask, done).chatTimeline().group(0)
        assertTrue(group.visible(false).map { (it as ThinkingStep.ToolStep).tool } == listOf(review, ask))
        assertTrue(group.visible(true).size == 5 && group.summary.answer && group.summary.approval)
    }

    @Test fun failuresAndTerminalPhasesStayLocal() {
        val error = done.copy(output = listOf(UIMessagePart.Text("{\"error\":true}")))
        val timeline = listOf(error, body, call).chatTimeline()
        assertTrue(timeline.group(0).summary.toolFailed && !timeline.group(2).summary.toolFailed)
        for (phase in listOf(ReplyPhase.Failed, ReplyPhase.Stopped)) {
            assertTrue(timeline.phaseAt(0, phase) == ReplyPhase.Unknown && timeline.phaseAt(2, phase) == phase)
        }
        for (i in listOf(0, 2)) assertFalse(timeline.group(i).summary.title(ReplyPhase.Completed) == StepTitle.Done)
    }
}
