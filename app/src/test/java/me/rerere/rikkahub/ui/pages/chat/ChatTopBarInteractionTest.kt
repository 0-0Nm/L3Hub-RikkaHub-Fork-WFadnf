package me.rerere.rikkahub.ui.pages.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatTopBarInteractionTest {
    private fun key() = MessageKey(kotlin.uuid.Uuid.random(), kotlin.uuid.Uuid.random())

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
        state.confirm(listOf(a, replacement, live.last()))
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
        state.confirm(listOf(a, b))
        state.toggle(b, listOf(a, b))
        assertFalse(state.selecting)
        assertTrue(state.exporting && state.selectedItems.single() == b)
        state.cancel()
        assertTrue(state.selectedItems.isEmpty() && !state.exporting)
        state.start(listOf(a))
        state.confirm(listOf(b))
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
