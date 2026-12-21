package me.rerere.rikkahub.ui.pages.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatTopBarInteractionTest {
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
