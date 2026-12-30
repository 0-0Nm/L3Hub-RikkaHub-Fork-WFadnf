package me.rerere.rikkahub.data.model

import kotlin.uuid.Uuid
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayIntegrationTest {
    private val source = Conversation(assistantId = Uuid.random(), title = "V009 / 2026", messageNodes = emptyList())
    private val owner = source.id.toString()
    private val target = Uuid.random()
    private val request = "A".repeat(43) + "="
    private val operation = Uuid.random().toString()
    private val op = RelayOperation(operation, owner, source.assistantId.toString(), request, target.toString(),
        "特刊", listOf("V", "010", " / 2026"))
    private val row = mapOf("current:$owner" to operation, "operation:$operation" to op.encode(),
        "owner:$target" to owner, "origin:$target" to operation, op.slot to "pending:$target")

    @Test fun oldDraftNeverGuessesSuggestion() {
        val raw = """{"values":["x","","","","","",""],"ai":true,"captured":"2026-01-01T00:00:00Z","title":"保留"}"""
        val old = Json.decodeFromString<SavedHandover>(raw).checked()
        assertTrue(old.isManual())
        assertFalse(old.copy(title = "").isManual())
        val suggestion = old.copy(manualTitle = false)
        assertFalse(Json.decodeFromString<SavedHandover>(Json.encodeToString(SavedHandover.serializer(), suggestion)).isManual())
    }

    @Test fun threeEntrancesUseSameInputAndRejectOldTicket() {
        val policy = RelayPolicy(localTitles = true)
        val segment = RelaySegment.choices(source).first()
        for (entry in RelayEntry.entries) {
            fun plan(input: RelayTitleInput) = RelayPlan(emptyList(), entry, policy, ticket = "a", input = input)
            val input = RelayTitleInput("建议", false, segment)
            assertEquals("V010 / 2026", plan(input).resolvedTitle(source)?.requested)
            assertEquals("建议", plan(input.copy(manual = true)).resolvedTitle(source)?.requested)
            assertNull(plan(input.copy(segment = null)).resolvedTitle(source))
            assertNull(plan(input).resolvedTitle(source.copy(title = "V009 / 2027")))
            assertFalse(plan(input).valid(emptyList(), policy, 2, "b"))
            val old = RelayPlan(emptyList(), entry, RelayPolicy(), input = input.copy(raw = "  A  "))
            assertEquals("  A  ", old.resolvedTitle(source)?.requested)
        }
    }

    @Test fun disconnectAndChangedEntryCannotMintOperation() {
        for (local in listOf(true, false)) for (phase in listOf("pending", "done")) {
            val ledger = row + (op.slot to "$phase:$target")
            val prior = relayRegistration(ledger, owner, local) as RelayRegistration.Locked
            assertEquals(target, prior.target)
            assertEquals(op, relayOperation(ledger, prior.operation))
            for (entry in RelayEntry.entries) {
                val edit = RelayTitleInput("改名", true, null)
                fun plan(input: RelayTitleInput) = RelayPlan(emptyList(), entry, RelayPolicy(localTitles = local), input = input)
                assertFalse(plan(edit).accepts(prior))
                assertEquals(entry == RelayEntry.Preview, plan(edit.copy(branch = prior)).accepts(prior))
            }
        }
        for (bad in listOf(row - op.slot, row - "owner:$target", row - "operation:$operation")) {
            assertEquals(RelayRegistration.Review, relayRegistration(bad, owner, false))
        }
    }

    @Test fun siblingInvalidatesStaleConsentWithoutConsumingParentNumber() {
        val first = relayRegistration(row, owner, true) as RelayRegistration.Locked
        val input = RelayTitleInput("", false, RelaySegment.choices(source).first(), branch = first)
        val plan = RelayPlan(emptyList(), RelayEntry.Preview, RelayPolicy(localTitles = true), input = input)
        repeat(2) { assertEquals("V010 / 2026", plan.resolvedTitle(source)?.requested) }
        val sibling = op.copy(operation = Uuid.random().toString(), target = Uuid.random().toString())
        val fork = row + mapOf("current:$owner" to sibling.operation, "operation:${sibling.operation}" to sibling.encode(),
            "owner:${sibling.target}" to owner, "origin:${sibling.target}" to sibling.operation, sibling.slot to "done:${sibling.target}")
        assertFalse(plan.accepts(relayRegistration(fork, owner, true)))
        assertEquals(op, relayOperation(fork, operation))
        val child = source.copy(id = target, title = "特刊")
        val restored = RelayTitleInput("", false, null, relayAncestor(fork, child))
        for (entry in RelayEntry.entries) {
            val next = RelayPlan(emptyList(), entry, RelayPolicy(localTitles = true), input = restored)
            assertEquals("V011 / 2026", next.resolvedTitle(child)?.requested)
            assertNull(next.resolvedTitle(child.copy(id = Uuid.parse(sibling.target))))
        }
    }

    @Test fun historicalLinkIsStillBranchable() {
        val old = mapOf(owner to target.toString())
        assertEquals(RelayRegistration.Free, relayRegistration(old, owner, false))
        val link = relayRegistration(old, owner, true) as RelayRegistration.Locked
        assertTrue(RelayPlan(emptyList(), RelayEntry.Preview, RelayPolicy(localTitles = true),
            input = RelayTitleInput("", false, null, branch = link)).accepts(link))
    }
}
