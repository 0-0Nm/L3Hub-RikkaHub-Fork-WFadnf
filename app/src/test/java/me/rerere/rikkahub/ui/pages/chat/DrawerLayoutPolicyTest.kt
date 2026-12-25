package me.rerere.rikkahub.ui.pages.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class DrawerLayoutPolicyTest {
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
