package me.rerere.rikkahub.ui.pages.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class DrawerLayoutPolicyTest {
    @Test fun switchingBucketsKeepsShortcutsOffsetButNotOldBodyOffset() {
        assertEquals(0 to 73, drawerSwitchAnchor(true, true, 0, 73))
        assertEquals(0 to 27, drawerSwitchAnchor(true, false, 0, 27))
        assertEquals(1 to 0, drawerSwitchAnchor(true, true, 1, 25))
        assertEquals(1 to 0, drawerSwitchAnchor(true, true, 80, 45))
        assertEquals(0 to 0, drawerSwitchAnchor(false, false, 80, 45))
    }

    @Test fun shortAndEmptyBodiesCanKeepStripPinnedWithoutExtraLongListSpace() {
        assertEquals(492, drawerTailHeight(600, 48 + 60))
        assertEquals(0, drawerTailHeight(600, 600))
        assertEquals(0, drawerTailHeight(600, 900))
    }

    @Test fun horizontalTabsHaveOneActiveIndexAndFullTouchTarget() {
        val keys = listOf(DRAWER_ALL, DRAWER_UNFILED, "folder")
        assertEquals(2, drawerTabIndex(keys, "folder"))
        assertEquals(0, drawerTabIndex(keys, "removed"))
        assertEquals(48, DRAWER_TAB_TOUCH_DP)
    }

    @Test fun gridAdaptsToAvailableSpace() {
        assertEquals(3, drawerGridColumns(344f, 1f))
        assertEquals(2, drawerGridColumns(270f, 1f))
        assertEquals(2, drawerGridColumns(344f, 1.3f))
    }

    @Test fun selectionIsScopedAndDeletedIdsFallBack() {
        assertNotEquals(drawerFolderPreference("A"), drawerFolderPreference("B"))
        assertEquals("x", drawerFolderSelection("x", setOf("x")))
        assertEquals(DRAWER_ALL, drawerFolderSelection("x", emptySet()))
        assertEquals(DRAWER_ALL, drawerFolderSelection(null, setOf("x")))
        assertEquals(DRAWER_UNFILED, drawerFolderSelection(DRAWER_UNFILED, emptySet()))
    }

    @Test fun countsIncludeDanglingReferencesWithoutChangingOrder() {
        val rows = listOf(null, "x", "gone", "x", "y")
        val buckets = rows.groupBy { drawerFolderBucket(it, setOf("x", "y")) }
        assertEquals(listOf(null, "gone"), buckets[DRAWER_UNFILED])
        assertEquals(2, buckets["x"]?.size)
        assertEquals(rows.size, buckets.values.sumOf { it.size })
    }
}
