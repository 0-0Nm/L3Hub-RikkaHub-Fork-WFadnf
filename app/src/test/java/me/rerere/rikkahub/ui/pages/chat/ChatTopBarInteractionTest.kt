package me.rerere.rikkahub.ui.pages.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatTopBarInteractionTest {
    @Test fun bodyAndCheckboxUseOneNodeAndLateTapsAreIgnored() {
        val a = kotlin.uuid.Uuid.random()
        val b = kotlin.uuid.Uuid.random()
        val state = ChatSelectionState()
        state.start(listOf(a, a))
        state.toggle(a)
        assertTrue(state.selectedItems.isEmpty())
        state.toggle(b)
        state.confirm(listOf(a, b))
        state.toggle(b)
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
