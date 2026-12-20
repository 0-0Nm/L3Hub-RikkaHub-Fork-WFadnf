package me.rerere.rikkahub.ui.components.message

import org.junit.Assert.*
import org.junit.Test

class LargeTextTest {
    private fun checkPages(input: String) {
        assertTrue(needsTextReader(input))
        val pages = readerOffsets(input).zipWithNext { a, b -> input.substring(a, b) }
        assertTrue(pages.all { it.length in 1..1601 && it.count { ch -> ch == '\n' } <= 32 })
        assertTrue(pages.none { it.first().isLowSurrogate() || it.last().isHighSurrogate() || it.endsWith("\r") })
        assertEquals(input, pages.joinToString(""))
    }

    @Test fun repeatedMessagePreservesAllContent() {
        val lines = List(13599) { "x".repeat(if (it < 10867) 26 else 25) }
        val text = lines.joinToString("\n")
        assertEquals(364440, text.length)
        checkPages(text)
    }

    @Test fun longSingleLineAndUnicode() {
        checkPages("x".repeat(1_000_000))
        checkPages(("x".repeat(1599) + "🙂").repeat(20))
        checkPages(("a".repeat(1599) + "\r\n").repeat(20))
        checkPages("a\n".repeat(600))
        assertFalse(needsTextReader("x".repeat(8192)))
        assertFalse(needsTextReader("## normal\n\n`hello`"))
    }
}
