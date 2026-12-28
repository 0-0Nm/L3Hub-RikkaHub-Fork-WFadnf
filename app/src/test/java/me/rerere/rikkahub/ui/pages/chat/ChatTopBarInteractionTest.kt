package me.rerere.rikkahub.ui.pages.chat

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.MessageNode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatTopBarInteractionTest {
    private fun key() = MessageKey(kotlin.uuid.Uuid.random(), kotlin.uuid.Uuid.random())

    private fun node(key: MessageKey, text: String = "x") = MessageNode(id = key.node,
        messages = listOf(UIMessage(id = key.message, role = MessageRole.USER, parts = listOf(UIMessagePart.Text(text)))))

    @Test fun filteredRangeSkipsGapsAndBulkPreservesOutside() {
        val ids = List(4) { key() }
        val scope = ids.mapIndexed { i, id -> node(id, if (i % 2 == 0) "HIT" else "miss") }
            .mapResults(" hit ").map { it.selectionKey }
        val state = ChatSelectionState()
        state.start(listOf(ids.last()))
        state.beginRange(ids)
        state.toggle(ids[2], ids, scope)
        state.toggle(ids[0], ids, scope)
        assertTrue(state.selectedItems == setOf(ids[0], ids[2], ids[3]))
        state.toggleAll(scope)
        assertTrue(state.selectedItems == setOf(ids[3]))
        state.toggleAll(emptyList())
        state.toggleAll(scope)
        assertTrue(state.selectedItems == ids.toSet() - ids[1])
        state.beginRange(ids)
        state.toggle(ids[0], ids, scope)
        state.reconcile(ids, scope.drop(1))
        assertTrue(state.anchor == null && state.reselectStart)
        state.toggle(ids[2], ids, scope.drop(1))
        assertTrue(state.anchor == ids[2] && !state.reselectStart)
    }

    @Test fun returningBranchCannotReviveRangeOrUndo() {
        val ids = List(3) { key() }
        val state = ChatSelectionState()
        state.start(listOf(ids[1]))
        state.beginRange(ids)
        state.toggle(ids.first(), ids)
        state.toggle(ids.last(), ids)
        state.toggle(ids.last(), ids)
        val changed = listOf(ids.first(), ids[1].copy(message = key().message), ids.last())
        state.reconcile(changed, changed)
        assertTrue(state.segmentCount(state.ranges.single(), changed.toSet()) == 1)
        state.reconcile(ids, ids)
        assertFalse(ids[1] in state.selectedItems)
        while (state.canUndo) {
            state.undo()
            assertFalse(ids[1] in state.selectedItems)
        }
    }

    @Test fun confirmedExportDetachesSameIdStreamAndNestedOutput() {
        val id = key()
        val output = mutableListOf<UIMessagePart>(UIMessagePart.Text("before"))
        val parts = mutableListOf<UIMessagePart>(UIMessagePart.Tool("call", "tool", "{}", output))
        val original = node(id)
        val live = original.copy(messages = listOf(original.currentMessage.copy(parts = parts)))
        val state = ChatSelectionState()
        state.start(listOf(id))
        state.confirm(listOf(live, live))
        output.clear()
        parts.add(UIMessagePart.Text("after"))
        state.confirm(listOf(node(id, "replacement")))
        val tool = state.exportMessages.single().parts.single() as UIMessagePart.Tool
        assertTrue((tool.output.single() as UIMessagePart.Text).text == "before")
    }

    @Test fun reverseAndForwardRangesOverlapAndUndoIndependently() {
        val ids = List(4) { key() }
        val state = ChatSelectionState()
        state.start(emptyList())
        for ((from, to) in listOf(2 to 0, 1 to 3)) {
            state.beginRange(ids)
            state.toggle(ids[from], ids)
            state.toggle(ids[to], ids)
        }
        assertTrue(state.selectedItems == ids.toSet())
        state.removeRange(0)
        assertTrue(state.selectedItems == ids.drop(1).toSet())
        state.undo()
        state.toggle(ids[2], ids)
        assertTrue(state.selectedItems == ids.toSet() - ids[2])
        state.undo()
        assertTrue(state.selectedItems == ids.toSet())
    }

    @Test fun noBranchSubstitutionOrStreamGrowth() {
        val a = key()
        val b = key()
        val replacement = b.copy(message = kotlin.uuid.Uuid.random())
        val live = listOf(a, b, key())
        val state = ChatSelectionState()
        state.start(emptyList())
        state.beginRange(listOf(a, b))
        state.toggle(a, live)
        state.toggle(live.last(), live)
        assertTrue(state.selectedItems.isEmpty())
        state.toggle(b, live)
        assertTrue(state.selectedItems == setOf(a, b))
        state.confirm(listOf(a, replacement, live.last()).map { node(it) })
        assertTrue(state.selectedItems == setOf(a))
    }

    @Test fun bodyAndCheckboxUseOneNodeAndLateTapsAreIgnored() {
        val a = key()
        val b = key()
        val state = ChatSelectionState()
        state.start(listOf(a, a))
        state.toggle(a, listOf(a, b))
        assertTrue(state.selectedItems.isEmpty())
        state.toggle(b, listOf(a, b))
        state.confirm(listOf(a, b).map { node(it) })
        state.toggle(b, listOf(a, b))
        assertFalse(state.selecting)
        assertTrue(state.exporting && state.selectedItems.single() == b)
        state.cancel()
        assertTrue(state.selectedItems.isEmpty() && !state.exporting)
        state.start(listOf(a))
        state.confirm(listOf(b).map { node(it) })
        assertFalse(state.exporting)
    }

    @Test fun detachedPillOnlyForCollapsedSinglePane() {
        assertTrue(detachedPlanVisible(true, true))
        assertFalse(detachedPlanVisible(true, false))
        assertFalse(detachedPlanVisible(false, true))
        assertFalse(detachedPlanVisible(false, false))
    }

    @Test fun `active pointer blocks hide delay`() {
        assertFalse(chatTopBarHideDelayAllowed(pointerActive = true, overlayOpen = false))
    }

    @Test fun `drawer or popup blocks hide delay`() {
        assertFalse(chatTopBarHideDelayAllowed(pointerActive = false, overlayOpen = true))
    }

    @Test fun `idle page allows hide delay`() {
        assertTrue(chatTopBarHideDelayAllowed(pointerActive = false, overlayOpen = false))
    }
}
