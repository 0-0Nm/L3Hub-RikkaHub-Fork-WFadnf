package me.rerere.rikkahub.data.model

import kotlin.uuid.Uuid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayNamingTest {
    private val source = Conversation(assistantId = Uuid.random(), title = "项目009", messageNodes = emptyList())
    private val local = RelayPolicy(localTitles = true)
    private val plan = RelayPlan(emptyList(), RelayEntry.Preview, local)
    private val selection = RelaySelection(ConversationConfig(relayIsolated = true), emptySet(), 0, 0, owner = source.assistantId)
    private val segment = RelaySegment.choices(source).single()

    @Test fun defaultKeepsRepositoryFallbackAndRawIdentity() {
        val legacy = RelayPlan(emptyList(), RelayEntry.Preview, RelayPolicy())
        val existing = setOf(source.title)
        assertEquals(relayTitle(source.title, "", existing), legacy.naming(source, "")!!.preview(existing))
        assertEquals("  A  ", legacy.naming(source, "  A  ")!!.requested)
        assertEquals("", legacy.naming(source, "A", manual = "")!!.requested)
    }

    @Test fun examplesAndLongCarry() {
        for ((input, expected) in listOf("apple 1" to "apple 2", "Studio V1" to "Studio V2",
            "LAB 2.1" to "LAB 2.2", "项目009" to "项目010", "A-099!" to "A-100!",
            "x" + "9".repeat(30) to "x1" + "0".repeat(30))) {
            val s = source.copy(title = input)
            val name = plan.naming(s, "AI", segment = RelaySegment.choices(s).last())!!
            assertEquals(expected, name.preview(setOf(expected)))
        }
    }

    @Test fun explicitRunOnlyAndNoStaleReplay() {
        val s = source.copy(title = "2026-12-31 V2.1 / 第009期 88")
        val options = RelaySegment.choices(s)
        assertNull(plan.naming(s, "AI"))
        assertEquals("2026-12-31 V2.1 / 第010期 88", plan.naming(s, "", segment = options[5])!!.requested)
        assertEquals("2026-12-31 V3.1 / 第009期 88", plan.naming(s, "", segment = options[3])!!.requested)
        assertNull(plan.naming(source.copy(id = Uuid.random()), "", segment = segment))
        assertNull(plan.naming(s, "", segment = segment))
        assertTrue(RelaySegment.choices(source.copy(title = "没有数字")).isEmpty())
    }

    @Test fun allEntriesRecheckPolicy() {
        for (entry in RelayEntry.entries) {
            val p = RelayPlan(emptyList(), entry, local, ticket = "t")
            assertTrue(p.valid(emptyList(), local, 2, "t"))
            assertFalse(p.valid(emptyList(), RelayPolicy(), 2, "t"))
            assertEquals("项目010", p.naming(source, "AI", segment = segment)!!.requested)
            assertEquals("手改", p.naming(source, "AI", manual = " 手改 ", segment = segment)!!.requested)
        }
    }

    @Test fun cancelRetryAndSiblingDoNotAdvanceParent() {
        val n = plan.naming(source, "", manual = "特刊 42", segment = segment)!!
        val row = selection.applyTo(source.relayTarget(false, n.requested))
        assertEquals(RelayRetry.Insert, n.readback(selection, row.id, null, false).decision)
        assertNull(n.readback(selection, row.id, null, false).child)
        assertEquals(RelayRetry.Deleted, n.readback(selection, row.id, null, true).decision)
        for (published in listOf(false, true)) {
            val r = n.readback(selection, row.id, row, published)
            assertEquals(RelayRetry.Reuse, r.decision)
            assertNotNull(r.child)
            assertEquals("项目011", plan.naming(row, "", inherited = r.child)!!.requested)
            assertNull(plan.naming(row.copy(id = Uuid.random()), "", inherited = r.child))
            assertNull(plan.naming(row.copy(title = "新版"), "", inherited = r.child))
        }
        assertEquals("项目010", plan.naming(source, "", segment = segment)!!.requested)
    }

    @Test fun conflictsNeverIssueChild() {
        val n = plan.naming(source, "", segment = segment)!!
        val row = selection.applyTo(source.relayTarget(false, n.requested))
        for (bad in listOf(row.copy(title = "别名"), row.copy(config = null), row.copy(id = Uuid.random()))) {
            val result = n.readback(selection, row.id, bad, true)
            assertEquals(RelayRetry.Review, result.decision)
            assertNull(result.child)
            assertFalse(result.summary.contains("别名"))
        }
    }

    @Test fun invalidOrOverLimitRequiresReview() {
        val s = source.copy(title = "9".repeat(RELAY_TITLE_LIMIT))
        assertNull(plan.naming(s, "", segment = RelaySegment.choices(s).single()))
        assertNull(plan.naming(source, "", manual = "a\nb", segment = segment))
        assertEquals("项目010", plan.naming(source, "AI", manual = " ", segment = segment)!!.requested)
    }
}
