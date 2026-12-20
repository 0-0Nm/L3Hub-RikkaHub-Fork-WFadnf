package me.rerere.rikkahub.service

import me.rerere.rikkahub.data.ai.subagent.formatSubAgentRoundFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

/** E357：无回执的已知失败也要有一条父会话可读的正文，等待者接走和落盘补投用同一份。 */
class SubAgentFailureReceiptTest {
    @Test fun failureKindsDoNotExposeProviderDetails() {
        fun reason(e: Throwable) = me.rerere.rikkahub.data.ai.subagent.subAgentFailureReason(e)
        val network = reason(IllegalStateException(java.net.ConnectException("private-details")))
        assertTrue(network.startsWith("[NETWORK]"))
        assertTrue(!network.contains("private-details"))
        assertTrue(reason(java.net.SocketTimeoutException()).startsWith("[TIMEOUT]"))
        assertTrue(reason(java.io.IOException()).startsWith("[FAILED]"))
        assertTrue(reason(kotlinx.coroutines.CancellationException("user")).startsWith("[CANCELLED]"))
        assertTrue(reason(me.rerere.rikkahub.data.ai.subagent.RequestedGenerationStop()).startsWith("[STOP_REQUESTED]"))
    }

    @Test fun partialTextCannotTurnAFailureIntoSuccess() {
        assertEquals(
            me.rerere.rikkahub.data.ai.subagent.SubAgentRoundDisposition.FAILED,
            me.rerere.rikkahub.data.ai.subagent.classifySubAgentRound(java.net.ConnectException(), false, false),
        )
        assertEquals(
            me.rerere.rikkahub.data.ai.subagent.SubAgentRoundDisposition.EMPTY_RESULT,
            me.rerere.rikkahub.data.ai.subagent.classifySubAgentRound(null, false, true),
        )
    }

    @Test
    fun `zero-text exit names the child and the reason`() {
        val id = Uuid.random()
        val text = formatSubAgentRoundFailure("Researcher", id, "it produced no text")

        assertTrue(text.contains("Researcher"))
        assertTrue(text.contains(id.toString()))
        assertTrue(text.contains("it produced no text"))
        assertTrue(text.endsWith("Do not wait for it again."))
    }

    @Test
    fun `a nameless child falls back to its conversation id only once`() {
        val id = Uuid.random()
        val text = formatSubAgentRoundFailure("", id, "generation failed")

        assertTrue(text.contains(id.toString()))
        assertEquals(2, id.toString().toRegex().findAll(text).count())
    }

    @Test
    fun `a stopped child is not dressed up as a finished result`() {
        val text = formatSubAgentRoundFailure("X", Uuid.random(), "it was stopped")

        assertTrue(text.contains("ended without a result"))
        assertFalseText(text)
    }

    private fun assertFalseText(text: String) {
        assertTrue(!text.contains("finished round"))
        assertTrue(!text.contains("have finished"))
    }
}

class SubAgentRoundDispositionTest {
    @Test
    fun `approval is pending rather than terminal failure`() {
        assertEquals(
            me.rerere.rikkahub.data.ai.subagent.SubAgentRoundDisposition.AWAITING_APPROVAL,
            me.rerere.rikkahub.data.ai.subagent.classifySubAgentRound(null, true, true),
        )
    }

    @Test
    fun `cancellation is separate from generation failure even with blank output`() {
        assertEquals(
            me.rerere.rikkahub.data.ai.subagent.SubAgentRoundDisposition.CANCELLED,
            me.rerere.rikkahub.data.ai.subagent.classifySubAgentRound(
                kotlinx.coroutines.CancellationException("stopped"), false, true,
            ),
        )
        assertEquals(
            me.rerere.rikkahub.data.ai.subagent.SubAgentRoundDisposition.FAILED,
            me.rerere.rikkahub.data.ai.subagent.classifySubAgentRound(IllegalStateException("boom"), false, true),
        )
    }
}
