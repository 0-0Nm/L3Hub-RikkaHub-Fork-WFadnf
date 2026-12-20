package me.rerere.rikkahub.ui.components.message

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StudioRenderingTest {
    @Test fun missingHeaderDoesNotCreateGenericPath() {
        val shape = JoinedPlanShape(0f, 0f, IntSize.Zero, IntSize.Zero, 14f, false)
        for (size in listOf(Size.Zero, Size(240f, 80f))) {
            assertTrue(shape.createOutline(size, LayoutDirection.Ltr, Density(1f)) is Outline.Rectangle)
        }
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
