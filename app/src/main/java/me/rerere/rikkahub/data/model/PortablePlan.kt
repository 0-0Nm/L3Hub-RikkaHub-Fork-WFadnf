package me.rerere.rikkahub.data.model

import java.io.InputStream
import kotlinx.serialization.json.Json

// Deliberately not a conversation export. No messages, owner, runtime state or permissions.
internal object PortablePlan {
    const val MAX_BYTES = 512 * 1024
    private val format = Json { encodeDefaults = true; prettyPrint = false }

    fun checked(items: List<TodoItem>): List<TodoItem> {
        require(items.isNotEmpty() && items.hasValidTodoTopology())
        require(items.all { item ->
            item.content.isNotBlank() && item.content.length <= MAX_TODO_TEXT_CHARS &&
                (item.id == null || item.id.matches(Regex("[A-Za-z0-9_-]{1,64}")))
        })
        val copy = items.map { it.copy() }
        require(fits(copy)) { "Plan exceeds the safe storage budget; split it before saving." }
        return copy
    }

    fun fits(items: List<TodoItem>): Boolean = format.encodeToString(items).encodeToByteArray().size <= MAX_BYTES

    fun encode(items: List<TodoItem>): ByteArray = format.encodeToString(checked(items))
        .encodeToByteArray().also { require(it.size <= MAX_BYTES) }

    fun read(input: InputStream): List<TodoItem> {
        val bytes = ByteArray(MAX_BYTES + 1)
        var count = 0
        while (count < bytes.size) {
            val n = input.read(bytes, count, bytes.size - count)
            if (n < 0) break
            require(n > 0)
            count += n
        }
        require(count in 1..MAX_BYTES)
        val text = bytes.decodeToString(0, count, throwOnInvalidSequence = true).removePrefix("\uFEFF")
        return checked(format.decodeFromString<List<TodoItem>>(text))
    }
}
