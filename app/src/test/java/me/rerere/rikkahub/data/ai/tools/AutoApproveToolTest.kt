package me.rerere.rikkahub.data.ai.tools

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import me.rerere.ai.core.Tool
import me.rerere.rikkahub.data.model.narrowDispatchTools
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.tools.local.ASK_USER_TOOL_NAME
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoApproveToolTest {
    @Test fun nestedLimitsNeverExpandOrTreatEmptyAsAbsent() {
        val inherited = setOf("read", "list")
        assertEquals(setOf("read"), narrowDispatchTools(inherited, setOf("read", "write")))
        assertEquals(inherited, narrowDispatchTools(inherited, null))
        assertEquals(emptySet<String>(), narrowDispatchTools(inherited, emptySet()))
        assertEquals(emptySet<String>(), narrowDispatchTools(emptySet(), setOf("read")))
        assertEquals(emptySet<String>(), narrowDispatchTools(null, emptySet()))
    }

    private fun tool(name: String) = Tool(
        name = name,
        description = "",
        needsApproval = { true },
        execute = { listOf(UIMessagePart.Text("ok")) },
    )

    @Test
    fun `sub agent keeps per call policy`() = runBlocking {
        val wrapped = tool("shell").forSubAgent()
        assertTrue(wrapped.needsApproval(JsonNull))
        assertFalse(tool("read").copy(needsApproval = { false }).forSubAgent().needsApproval(JsonNull))
    }

    @Test
    fun `ask user is answered by the sub agent itself`() = runBlocking {
        val wrapped = tool(ASK_USER_TOOL_NAME).forSubAgent()
        assertFalse(wrapped.needsApproval(JsonNull))
        val text = (wrapped.execute(JsonNull).single() as UIMessagePart.Text).text
        assertTrue(text.contains("sub-agent conversation"))
        assertTrue(text.contains("Decide on your own"))
    }
}
