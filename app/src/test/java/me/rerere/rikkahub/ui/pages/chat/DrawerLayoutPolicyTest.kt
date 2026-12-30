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

class DrawerTitleTest {
    @Test fun preferenceAndEligibility() {
        assertEquals(DrawerTitleMode.SMART, DrawerTitleMode.read(null))
        assertEquals(DrawerTitleMode.SMART, DrawerTitleMode.read("unknown"))
        val cases = listOf(false to false, false to true, true to false, true to true)
        fun mask(mode: DrawerTitleMode) = cases.map { (current, active) ->
            DrawerTitleMode.read(mode.name).allows(current, active)
        }
        assertEquals(listOf(false, false, false, false), mask(DrawerTitleMode.ELLIPSIS))
        assertEquals(listOf(false, false, true, true), mask(DrawerTitleMode.CURRENT))
        assertEquals(listOf(false, true, true, true), mask(DrawerTitleMode.SMART))
        assertEquals(List(4) { true }, mask(DrawerTitleMode.ALL))
    }

    @Test fun excludePrefetchCollapsedAndCoveredRows() {
        assertEquals(false, drawerTitleVisible(100, 10, 0, 100, null))
        assertEquals(false, drawerTitleVisible(12, 0, 0, 100, null))
        assertEquals(false, drawerTitleVisible(-10, 30, 0, 100, 20))
        assertEquals(true, drawerTitleVisible(-10, 31, 0, 100, 20))
    }

    @Test fun scrollFreezesClockAndReopeningGetsFreshDelay() {
        val clock = TitleClock()
        clock.resume(100)
        clock.resume(500) // same title, unrelated update
        clock.pause(1400)
        assertEquals(1300L, clock.elapsed(9900))
        clock.resume(10000)
        assertEquals(1400L, clock.elapsed(10100))
        assertEquals(0L, TitleClock().elapsed(10100))
    }

    @Test fun activeClockHoldsReversesAndRepeatsWithoutExtraOpenDelay() {
        val trip = TitleTrip(44, 2f)
        assertEquals(TitleFrame(0f, 800), trip.sample(0))
        assertEquals(TitleFrame(.5f), trip.sample(1300))
        assertEquals(TitleFrame(1f, 2000), trip.sample(1800))
        assertEquals(TitleFrame(1f, 1), trip.sample(3799))
        assertEquals(TitleFrame(.5f), trip.sample(4300))
        assertEquals(TitleFrame(0f, 3000), trip.sample(4800))
        assertEquals(trip.sample(1300), trip.sample(8300))
        assertEquals(trip.sample(1300), trip.sample(15300))
    }
}
