package me.rerere.rikkahub

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import kotlin.uuid.Uuid
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.ui.pages.chat.TaskTreeMemory
import me.rerere.rikkahub.ui.pages.chat.buildTaskTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Studio479Test {
    private fun node(parent: Conversation? = null) = Conversation(
        assistantId = Uuid.random(), messageNodes = emptyList(), parentConversationId = parent?.id,
        workspaceCwd = "private", customSystemPrompt = "private",
    )

    @Test fun cacheIsOwnerAndEpochBounded() {
        val root = node()
        val memory = TaskTreeMemory(root.id)
        assertNull(memory.cached)
        val old = memory.begin()
        val latest = memory.begin()
        val child = node(root)
        val branch = buildTaskTree(root, listOf(node(), child, node(child)))
        assertTrue(memory.accept(latest, branch))
        assertFalse(memory.accept(old, buildTaskTree(root, emptyList())))
        assertFalse(memory.accept(latest, buildTaskTree(node(), emptyList())))
        assertEquals(branch, memory.cached)
        assertNull(branch.conversation.workspaceCwd)
        assertNull(branch.children.single().conversation.customSystemPrompt)
        assertEquals(1, branch.children.single().children.size)
        assertTrue(memory.accept(latest, buildTaskTree(root, emptyList())))
        assertTrue(checkNotNull(memory.cached).children.isEmpty())
        assertTrue(memory.accept(latest, buildTaskTree(root, List(256) { node(root) })))
        assertNull(memory.cached)
        assertTrue(memory.accept(latest, buildTaskTree(root.copy(title = "a".repeat(131073)), emptyList())))
        assertNull(memory.cached)
    }

    @Test fun treeStopsAtDepthSixAndRejectsCycles() {
        val root = node()
        val path = generateSequence(root) { node(it) }.take(10).toList()
        val tree = buildTaskTree(root, path)
        assertEquals(7, generateSequence(tree) { it.children.singleOrNull() }.count())
        assertTrue(runCatching { buildTaskTree(root, listOf(root.copy(parentConversationId = root.id))) }.isFailure)
    }

    @Test fun onlyClosedReasonsReachFixedSizeRecords() {
        assertEquals(Signal.EXPIRED, rejection("许可过期"))
        assertEquals(Signal.MCP, rejection("MCP 连接变化"))
        val unsafe = "许可过期: /private/test?token=not-a-real-token"
        assertEquals(Signal.REVIEW, rejection(unsafe))
        val rows = listOf(Observation(12, rejection(unsafe), 3, EntryPoint.BEFORE),
            Observation(13, Signal.MCP, 3, EntryPoint.INSIDE), Observation(14, Signal.HIT, ms = 4))
        val bytes = ByteArrayOutputStream().also { encodeDiary(DataOutputStream(it), rows) }.toByteArray()
        assertEquals(8 + 18 * rows.size, bytes.size)
        assertFalse(String(bytes, Charsets.UTF_8).contains("private"))
        fun read(b: ByteArray) = decodeDiary(DataInputStream(ByteArrayInputStream(b)))
        assertEquals(rows, read(bytes))
        assertTrue(runCatching { read(bytes.copyOf(9)) }.isFailure)
        assertTrue(runCatching { read(bytes + byteArrayOf(0)) }.isFailure)
        assertTrue(runCatching { read(bytes.clone().also { it[16] = -1 }) }.isFailure)
        assertTrue(runCatching { read(bytes.clone().also { it[4] = 1 }) }.isFailure)
    }

    @Test fun expiresByClockAndCapacity() {
        val now = 100000000L
        val row = Observation(now, Signal.UP)
        assertEquals(listOf(row), retained(listOf(row.copy(time = now - 86400000), row, row.copy(time = now + 1)), now))
        val full = List(300) { row.copy(group = it) }
        assertEquals(full.drop(44), retained(full, now))
        assertTrue(runCatching { encodeDiary(DataOutputStream(ByteArrayOutputStream()), full) }.isFailure)
    }
}
