package me.rerere.rikkahub.ui.components.ui

import me.rerere.rikkahub.ui.pages.chat.TaskTreePopupReleaseAction
import me.rerere.rikkahub.ui.pages.chat.normalizeTaskTreePopupHeightPercent
import me.rerere.rikkahub.ui.pages.chat.taskTreePopupRatioAfterDrag
import me.rerere.rikkahub.ui.pages.chat.taskTreePopupReleaseAction
import org.junit.Assert.assertEquals
import org.junit.Test

class TaskTreePopupSizingTest {
    @Test fun persistedDefaultIsClampedToTheAllowedRange() {
        assertEquals(40, normalizeTaskTreePopupHeightPercent(-1))
        assertEquals(75, normalizeTaskTreePopupHeightPercent(75))
        assertEquals(90, normalizeTaskTreePopupHeightPercent(101))
    }

    @Test fun dragUsesMeasuredAvailableHeightAndCumulativeDelta() {
        assertEquals(0.75f, taskTreePopupRatioAfterDrag(0.75f, 0f, 1000f), 0.0001f)
        assertEquals(0.90f, taskTreePopupRatioAfterDrag(0.75f, -150f, 1000f), 0.0001f)
        assertEquals(0.60f, taskTreePopupRatioAfterDrag(0.75f, 150f, 1000f), 0.0001f)
    }

    @Test fun releaseAtBoundsKeepsAndOutOfBoundsDismissesOrSpringsBack() {
        assertEquals(TaskTreePopupReleaseAction.Keep, taskTreePopupReleaseAction(0.40f))
        assertEquals(TaskTreePopupReleaseAction.Keep, taskTreePopupReleaseAction(0.90f))
        assertEquals(TaskTreePopupReleaseAction.Dismiss, taskTreePopupReleaseAction(0.399f))
        assertEquals(TaskTreePopupReleaseAction.SpringBackToMax, taskTreePopupReleaseAction(0.901f))
    }
}
