package me.rerere.rikkahub.data.agentlab

import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbpPolicyTest {
    @Test fun nativeScopeChecksAncestryAndIgnoresPresentation() {
        val parent = me.rerere.rikkahub.data.model.Assistant(localTools = listOf(
            me.rerere.rikkahub.data.ai.tools.local.LocalToolOption.SubAgent))
        val worker = parent.copy(id = kotlin.uuid.Uuid.random(), isSubAgent = true)
        val root = me.rerere.rikkahub.data.model.Conversation(assistantId = parent.id, messageNodes = emptyList())
        val child = root.copy(id = kotlin.uuid.Uuid.random(), assistantId = worker.id, parentConversationId = root.id)
        val peer = Peer(id(), 1)
        fun scope(agent: me.rerere.rikkahub.data.model.Assistant) =
            studioScope(listOf(child to agent, root to parent), peer, "pin") { error("unexpected server") }
        val original = scope(worker)
        assertEquals("WORKER", original.principalType)
        assertEquals(original, scope(worker.copy(name = "display only")))
        assertTrue(original.policy != scope(worker.copy(enableMemoryWrite = !worker.enableMemoryWrite)).policy)
        assertTrue(runCatching { scope(worker.copy(isSubAgent = false)) }.isFailure)
        assertTrue(runCatching { studioScope(listOf(child to worker), peer, "pin") { "" } }.isFailure)
        val run = StudioRun(original, event.attempt, 1, 1, LocalPhase.INTERRUPTED)
        repeat(2) { assertTrue(run.preview(original, false)) }
        assertTrue(!run.preview(original, true) && !run.copy(phase = LocalPhase.CANCELLED).preview(original, false))
    }

    private fun id() = UUID.randomUUID().toString()
    private val event = Envelope(Attempt(id(), id()), id(), 1, id(), Signal.PROGRESS, "a".repeat(64))

    @Test fun onlyExactReplayIsIdempotent() {
        assertEquals(Match.NEW, classify(event, emptyList()))
        assertEquals(Match.REPLAY, classify(event, listOf(event.copy())))
        val variants = listOf(event.copy(attempt = Attempt(id(), id())), event.copy(stream = id()),
            event.copy(sequence = 2), event.copy(eventId = id()), event.copy(signal = Signal.RESULT_OFFERED),
            event.copy(digest = "b".repeat(64)))
        for (other in variants) assertEquals(Match.COLLISION, classify(event, listOf(other)))
        assertEquals(Match.COLLISION, classify(event, variants.take(2)))
    }

    @Test fun shuffledReceiptsNeverJumpAcrossAHole() {
        repeat(40) { seed ->
            val stored = sortedSetOf<Long>()
            var mark = Watermark(0, 0)
            for (seq in (1L..50L).shuffled(kotlin.random.Random(seed))) {
                stored.add(seq)
                mark = mark.advance(seq) { stored.filter { it > seq }.iterator() }
                val missing = (1L..51L).first { it !in stored }
                assertEquals(missing - 1, mark.through)
                assertEquals(missing.takeIf { it < stored.last() }, mark.firstMissing)
                assertEquals(if (seq < missing) Delivery.READY else Delivery.HELD, mark.delivery(seq, true))
                assertEquals(Delivery.EVIDENCE_ONLY, mark.delivery(seq, false))
            }
        }
    }

    @Test fun rejectInvalidMetadataAndAvoidWalkingSparseRanges() {
        for (bad in listOf(0L, -1L, Long.MAX_VALUE)) {
            assertTrue(runCatching { event.copy(sequence = bad) }.isFailure)
        }
        assertTrue(runCatching { event.copy(digest = "not a digest") }.isFailure)
        assertTrue(runCatching { Peer(id(), 0) }.isFailure)
        assertEquals(1L, Watermark(0, 0).advance(Long.MAX_VALUE - 1) { error("unexpected scan") }.firstMissing)
    }

    @Test fun onlyCompleteLocalOperationHintsAreRecoverable() {
        val hint = OperationHint(id(), id(), id(), 1, null, id(), id())
        val ok = event.copy(signal = Signal.RESULT_OFFERED, hint = hint)
        assertTrue(ok.recoverable())
        assertTrue(!ok.copy(hint = null).recoverable())
        assertTrue(!ok.copy(hint = hint.copy(receipt = null)).recoverable())
        assertTrue(!ok.copy(hint = hint.copy(expiresAt = 0)).recoverable())
        assertTrue(!event.copy(hint = hint).recoverable())
        assertTrue(ok.copy(signal = Signal.FAILURE_REPORTED, hint = hint.copy(receipt = null)).recoverable())
        assertEquals(Match.COLLISION, classify(ok, listOf(ok.copy(hint = hint.copy(operation = id())))))
    }
}
