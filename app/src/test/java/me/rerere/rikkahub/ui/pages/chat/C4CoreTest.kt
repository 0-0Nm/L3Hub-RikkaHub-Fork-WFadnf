package me.rerere.rikkahub.ui.pages.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class C4CoreTest {
    @Test fun defaultCurveMatchesOriginal() {
        for (i in 0..100) {
            val t = i / 100f
            assertEquals((100f / 255f) * (1f - t), TaskRippleMath.outerAlpha(t, 100f / 255f, 0.5f, 1f), 0.00001f)
        }
    }
    @Test fun customCurveAndFadeEnd() {
        assertEquals(0.2f, TaskRippleMath.outerAlpha(0.5f, 0.8f, 0.25f, 0.8f), 0.00001f)
        assertEquals(0.1f, TaskRippleMath.outerAlpha(0.65f, 0.8f, 0.25f, 0.8f), 0.00001f)
        assertEquals(0f, TaskRippleMath.outerAlpha(0.8f, 0.8f, 0.25f, 0.8f), 0f)
        assertEquals(0f, TaskRippleMath.outerAlpha(0f, 0f, 0.5f, 1f), 0f)
    }
    @Test fun sharedLimitPreservesGeometryRatio() {
        val scale = TaskRippleMath.effectiveScale(true, 200, 14f, 17.5f)
        assertEquals(1.25f, scale, 0.00001f)
        assertEquals(7.5f, TaskRippleMath.diameterAt(0f, 6f, 14f, scale), 0.00001f)
        assertEquals(17.5f, TaskRippleMath.diameterAt(1f, 6f, 14f, scale), 0.00001f)
        assertEquals(1f, TaskRippleMath.effectiveScale(false, 200, 14f, 20f), 0f)
        assertTrue(TaskRippleMath.effectiveScale(true, 200, 14f, 5f) < 0.5f)
    }
}
