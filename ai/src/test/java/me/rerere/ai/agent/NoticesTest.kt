package me.rerere.ai.agent

import kotlinx.serialization.json.Json
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class NoticesTest {
    private val tool = UIMessagePart.Tool(
        toolCallId = "call-1",
        toolName = "shell",
        input = "{}",
        output = listOf(UIMessagePart.Text("ok")),
    )
    private val notice = UIMessagePart.Notice(title = "done", text = "<notice>done</notice>")

    @Test
    fun `notice after tools splits the assistant message at that point`() {
        val assistant = UIMessage(
            role = MessageRole.ASSISTANT,
            parts = listOf(UIMessagePart.Text("checking"), tool, notice, UIMessagePart.Text("answer")),
        )

        val result = listOf(UIMessage.user("hi"), assistant).expandNotices()

        assertEquals(
            listOf(MessageRole.USER, MessageRole.ASSISTANT, MessageRole.USER, MessageRole.ASSISTANT),
            result.map { it.role },
        )
        assertEquals(listOf(UIMessagePart.Text("checking"), tool), result[1].parts)
        assertEquals("<notice>done</notice>", result[2].toText())
        assertEquals(listOf(UIMessagePart.Text("answer")), result[3].parts)
        assertTrue(result.none { message -> message.parts.any { it is UIMessagePart.Notice } })
    }

    @Test
    fun `notice at the start of a turn becomes a user message before the reply`() {
        val assistant = UIMessage(
            role = MessageRole.ASSISTANT,
            parts = listOf(notice, UIMessagePart.Text("answer")),
        )

        val result = listOf(UIMessage.user("hi"), assistant).expandNotices()

        assertEquals(listOf(MessageRole.USER, MessageRole.USER, MessageRole.ASSISTANT), result.map { it.role })
        assertEquals(listOf(UIMessagePart.Text("answer")), result[2].parts)
    }

    @Test
    fun `a notice only user message becomes plain user messages`() {
        val other = UIMessagePart.Notice(title = "other", text = "<notice>other</notice>")
        val message = UIMessage(role = MessageRole.USER, parts = listOf(notice, other))

        val result = listOf(message).expandNotices()

        assertEquals(listOf("<notice>done</notice>", "<notice>other</notice>"), result.map { it.toText() })
        assertTrue(result.all { it.role == MessageRole.USER && it.isSynthetic })
        assertTrue(result.all { it.createdAt == message.createdAt && it.id != message.id })
        assertEquals(2, result.map { it.id }.distinct().size)
    }

    @Test
    fun `ordinary notices keep value equality without an explicit ID`() {
        val sameNotice = UIMessagePart.Notice(title = "done", text = "<notice>done</notice>")

        assertNull(notice.id)
        assertEquals(notice, sameNotice)
        assertEquals(notice.hashCode(), sameNotice.hashCode())
    }

    @Test
    fun `legacy notice JSON without an ID decodes as an ordinary notice`() {
        val legacy = """{"type":"notice","title":"done","text":"<notice>done</notice>"}"""
        val decoded = Json.decodeFromString(UIMessagePart.serializer(), legacy) as UIMessagePart.Notice

        assertNull(decoded.id)
        assertEquals(notice, decoded)
    }

    @Test
    fun `explicit failure notice ID survives storage and every request expansion`() {
        val wakeId = Uuid.parse("12345678-1234-4abc-8def-123456789abc")
        val failure = UIMessagePart.Notice(title = "failed", text = "<notice>failed</notice>", id = wakeId)
        val saved = Json.encodeToString(UIMessagePart.serializer(), failure)
        val restored = Json.decodeFromString(UIMessagePart.serializer(), saved)
        val history = listOf(UIMessage(role = MessageRole.USER, parts = listOf(notice, restored)))

        repeat(2) {
            val request = history.expandNotices()
            assertEquals(listOf("<notice>done</notice>", "<notice>failed</notice>"), request.map { it.toText() })
            assertEquals(wakeId, request[1].id)
            assertTrue(request[1].isSynthetic)
            assertTrue(request[0].id != wakeId)
        }
    }

    @Test
    fun `messages without notices are returned as is`() {
        val assistant = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(tool, UIMessagePart.Text("answer")))

        val result = listOf(UIMessage.user("hi"), assistant).expandNotices()

        assertEquals(2, result.size)
        assertSame(assistant, result[1])
    }
}
