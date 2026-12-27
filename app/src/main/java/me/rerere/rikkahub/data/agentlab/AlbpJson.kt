package me.rerere.rikkahub.data.agentlab

import kotlinx.serialization.json.*
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

internal class AlbpFault(val code: String) : IllegalArgumentException(code)

internal fun valid(condition: Boolean, code: String = "INVALID_ARGUMENT") {
    if (!condition) throw AlbpFault(code)
}

// Parse before creating maps: decoding directly into JsonObject loses duplicate keys.
internal object AlbpJson {
    private const val MAX = 65536

    fun read(bytes: ByteArray): JsonObject = parse(bytes, MAX)
    fun mcp(bytes: ByteArray): JsonObject = parse(bytes, 512 * 1024)

    private fun parse(bytes: ByteArray, ceiling: Int): JsonObject {
        valid(bytes.size <= ceiling, "PAYLOAD_TOO_LARGE")
        val text = try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            throw AlbpFault("INVALID_ENCODING")
        }
        valid(!text.startsWith('\uFEFF'), "INVALID_ENCODING")
        return Reader(text).root()
    }

    fun write(value: JsonObject): ByteArray {
        val text = value.toString()
        valid(Charsets.UTF_8.newEncoder().canEncode(text), "INVALID_ENCODING")
        return text.toByteArray().also { read(it) }
    }

    private class Reader(val input: String) {
        var pos = 0
        fun peek() = input.getOrNull(pos)
        fun take(c: Char): Boolean {
            if (peek() != c) return false
            pos++
            return true
        }
        fun space() {
            while (take(' ') || take('\n') || take('\r') || take('\t')) Unit
        }
        fun root(): JsonObject {
            val result = value(0) as? JsonObject ?: throw AlbpFault("INVALID_ARGUMENT")
            space()
            valid(pos == input.length)
            return result
        }
        fun string(): String {
            valid(take('"'))
            val out = StringBuilder()
            while (!take('"')) {
                valid(pos < input.length)
                val c = input[pos++]
                valid(c >= ' ')
                if (c != '\\') {
                    out.append(c)
                    continue
                }
                valid(pos < input.length)
                out.append(when (val e = input[pos++]) {
                    '"', '\\', '/' -> e
                    'b' -> '\b'
                    'f' -> '\u000c'
                    'n' -> '\n'
                    'r' -> '\r'
                    't' -> '\t'
                    'u' -> {
                        valid(pos + 4 <= input.length)
                        val hex = input.substring(pos, pos + 4)
                        valid(hex.all { it in "0123456789abcdefABCDEF" })
                        pos += 4
                        hex.toInt(16).toChar()
                    }
                    else -> throw AlbpFault("INVALID_ARGUMENT")
                })
            }
            val s = out.toString()
            valid(Charsets.UTF_8.newEncoder().canEncode(s), "INVALID_ENCODING")
            return s
        }
        fun value(depth: Int): JsonElement {
            space()
            when {
                take('{') -> {
                    valid(depth < 16)
                    val fields = linkedMapOf<String, JsonElement>()
                    space()
                    if (!take('}')) {
                        do {
                            space()
                            val key = string()
                            space()
                            valid(key !in fields && take(':'))
                            fields[key] = value(depth + 1)
                            space()
                        } while (take(','))
                        valid(take('}'))
                    }
                    return JsonObject(fields)
                }
                take('[') -> {
                    valid(depth < 16)
                    val items = mutableListOf<JsonElement>()
                    space()
                    if (!take(']')) {
                        do {
                            valid(items.size < 64, "PAYLOAD_TOO_LARGE")
                            items.add(value(depth + 1))
                            space()
                        } while (take(','))
                        valid(take(']'))
                    }
                    valid(items.distinct().size == items.size)
                    return JsonArray(items)
                }
                input.startsWith("true", pos) -> { pos += 4; return JsonPrimitive(true) }
                input.startsWith("false", pos) -> { pos += 5; return JsonPrimitive(false) }
                else -> {
                    if (peek() == '"') return JsonPrimitive(string())
                    val start = pos
                    if (!take('0')) while (pos < input.length && input[pos] in '0'..'9') pos++
                    valid(pos - start in 1..16)
                    val number = input.substring(start, pos).toLong()
                    valid(number <= 9007199254740991L)
                    return JsonPrimitive(number)
                }
            }
        }
    }
}
