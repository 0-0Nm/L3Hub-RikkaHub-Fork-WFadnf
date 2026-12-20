package me.rerere.rikkahub.data.ai.subagent

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import me.rerere.rikkahub.data.model.Assistant
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.uuid.Uuid

class ContinuationAdmissionTest {
    @get:Rule val temp = TemporaryFolder()
    private val parent = Uuid.random()
    private val child = Uuid.random()
    private val assistant = Uuid.random()
    private val gate = SubAgentContinuationGate()
    private val dispatcher = Assistant(name = "test", allowSubAgentContinuation = true)
    private var claims = 0

    private fun admit(
        owner: Uuid? = parent,
        agent: Uuid = assistant,
        state: String? = SUB_AGENT_STATE_COMPLETED,
        block: String = "",
        permission: () -> Boolean = { true },
        register: () -> Boolean = { true },
    ) = admitContinuation(
        parent, assistant, owner, agent, state,
        unchanged = block != "changed", persisted = block != "deleted",
        generating = block == "generating", submitting = block == "submitting",
        awaitingApproval = block == "approval", queued = block == "queued", settling = block == "settling",
        authorized = permission, claim = { claims++; register() },
    )

    @Test fun doublePermissionIsScopedAndRevocable() {
        for (enabled in listOf(false, true)) {
            gate.setEnabled(parent, enabled)
            for (allowed in listOf(false, true)) {
                val current = dispatcher.copy(allowSubAgentContinuation = allowed)
                assertEquals(enabled && allowed, admit(permission = { gate.allows(parent, current) }))
                assertFalse(gate.allows(Uuid.random(), current))
            }
        }
        gate.setEnabled(parent, false)
        assertFalse(admit(permission = { gate.allows(parent, dispatcher) }))
        assertFalse(SubAgentContinuationGate().allows(parent, dispatcher))
        assertEquals(1, claims)
    }

    @Test fun invalidOrBusyChildNeverClaimsWaiter() {
        assertFalse(admit(owner = null))
        assertFalse(admit(owner = Uuid.random()))
        assertFalse(admit(agent = Uuid.random()))
        for (state in listOf(null, "unknown", SUB_AGENT_STATE_RUNNING, SUB_AGENT_STATE_WAITING_APPROVAL)) {
            assertFalse(admit(state = state))
        }
        for (reason in listOf("changed", "deleted", "generating", "submitting", "approval", "queued", "settling")) {
            assertFalse(admit(block = reason))
        }
        assertEquals(0, claims)
        for (state in listOf(SUB_AGENT_STATE_COMPLETED, SUB_AGENT_STATE_STOPPED, SUB_AGENT_STATE_FAILED)) {
            assertTrue(admit(state = state))
        }
    }

    @Test fun oldReceiptAndExistingWaiterNeverBecomeNewResult() = runTest {
        val store = SubAgentResultStore(temp.root, Dispatchers.IO)
        val waits = SubAgentWaits()
        store.append(parent, child, "old")
        assertTrue(store.hasUnsettledContinuationReceipt(parent, child))
        assertEquals("old", store.take(parent, child))
        assertFalse(store.hasUnsettledContinuationReceipt(parent, child))
        val first = requireNotNull(waits.register(child))
        assertFalse(admit(register = { waits.register(child) != null }))
        waits.unregister(child, first)
        val next = requireNotNull(waits.register(child))
        waits.unregister(child, first)
        assertTrue(waits.complete(child, "new"))
        assertEquals("new", next.await())
        assertFalse(first.isCompleted)
        assertFalse(waits.hasWaiter(child))
    }

    @Test fun corruptQueueCannotBeMistakenForAnEmptyQueue() = runTest {
        val file = File(temp.root, "$parent.json")
        file.writeText("{broken")
        val store = SubAgentResultStore(temp.root, Dispatchers.IO)
        val failure = runCatching { store.hasUnsettledContinuationReceipt(parent, child) }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertEquals("{broken", file.readText())
    }
}
