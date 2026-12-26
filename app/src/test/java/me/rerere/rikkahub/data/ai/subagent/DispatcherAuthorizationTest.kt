package me.rerere.rikkahub.data.ai.subagent

import me.rerere.rikkahub.data.ai.tools.local.LocalToolOption
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.withoutInvalidReferences
import me.rerere.rikkahub.data.model.Assistant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class DispatcherAuthorizationTest {
    @Test fun childStatusAndContinuationDoNotGrantDispatch() {
        val child = Assistant(isSubAgent = true, allowSubAgentContinuation = true)
        val main = Assistant(localTools = listOf(LocalToolOption.SubAgent))
        val settings = Settings(assistantId = main.id, assistants = listOf(main, child))
        assertNull(settings.enabledDispatcher(child.id))
        assertNull(settings.enabledDispatcher(Uuid.random()))
        assertEquals(main, settings.enabledDispatcher(main.id))
        assertNull(settings.copy(assistants = listOf(main.copy(localTools = emptyList()))).enabledDispatcher(main.id))
    }

    @Test fun lastTargetDisappearingNeverOpensTheList() {
        val other = Assistant(isSubAgent = true)
        val removed = Assistant()
        val owner = Assistant(localTools = listOf(LocalToolOption.SubAgent), allowedSubAgentIds = setOf(removed.id))
        listOf(listOf(owner, other, removed), listOf(owner, other)).forEach { list ->
            val settings = Settings(assistants = list).withoutInvalidReferences().withoutInvalidReferences()
            val dispatcher = settings.enabledDispatcher(owner.id)!!
            assertTrue(dispatchableSubAgents(dispatcher, settings.assistants).isEmpty())
            assertEquals(listOf(other), dispatchableSubAgents(dispatcher.copy(allowedSubAgentIds = emptySet()), list))
        }
    }
}
