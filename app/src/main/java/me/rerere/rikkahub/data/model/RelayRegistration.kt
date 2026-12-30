package me.rerere.rikkahub.data.model

import kotlin.uuid.Uuid
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

// Current is a compare-and-set cursor. A new sibling never overwrites its predecessor.
@Serializable
internal data class RelayOperation(
    val operation: String, val owner: String, val assistant: String, val request: String,
    val target: String, val title: String, val seed: List<String>,
) {
    val slot get() = "request:$request:$operation"
    fun encode() = Json.encodeToString(serializer(), this)
    override fun toString() = "RelayOperation(redacted)"
}

internal sealed interface RelayRegistration {
    data object Free : RelayRegistration
    data object Review : RelayRegistration
    data class Locked(val operation: String, val target: Uuid, val pending: Boolean) : RelayRegistration
}

internal fun relayOperation(entries: Map<String, *>, operation: String): RelayOperation? = runCatching {
    val op = Json.decodeFromString(RelayOperation.serializer(), entries["operation:$operation"] as String)
    check(op.operation == operation && op.owner != op.target && entries["owner:${op.target}"] == op.owner &&
        entries["origin:${op.target}"] == operation && Regex("[A-Za-z0-9_-]{43}=").matches(op.request))
    for (id in listOf(operation, op.owner, op.assistant, op.target)) check(Uuid.parse(id).toString() == id)
    val phase = entries[op.slot]
    check(phase == "pending:${op.target}" || phase == "done:${op.target}")
    checkedRelayTitle(op.title)
    op
}.getOrNull()

internal fun relayRegistration(entries: Map<String, *>, owner: String, numbered: Boolean): RelayRegistration {
    val slot = "current:$owner"
    if (entries.containsKey(slot)) {
        val op = relayOperation(entries, entries[slot] as? String ?: return RelayRegistration.Review)
            ?: return RelayRegistration.Review
        if (op.owner != owner) return RelayRegistration.Review
        return RelayRegistration.Locked(op.operation, Uuid.parse(op.target), entries[op.slot] == "pending:${op.target}")
    }
    if (entries.containsKey("numbered:$owner")) return RelayRegistration.Review
    // Leave ordinary 406 requests untouched. Numbering from an old node needs explicit consent.
    val targets = entries.keys.filter { it.startsWith("owner:") && entries[it] == owner }.map { it.removePrefix("owner:") }
    if (targets.any { entries.containsKey("origin:$it") }) return RelayRegistration.Review
    if (numbered) {
        val key = entries[owner] as? String ?: targets.sorted().firstOrNull()
        if (key != null) {
            val target = runCatching { Uuid.parse(key) }.getOrNull() ?: return RelayRegistration.Review
            if (key == owner || (entries["owner:$key"] ?: owner) != owner) return RelayRegistration.Review
            return RelayRegistration.Locked("legacy:$key", target, true)
        }
    }
    return RelayRegistration.Free
}

internal fun relayAncestor(entries: Map<String, *>, source: Conversation): RelayOperation? {
    val origin = entries["origin:${source.id}"] as? String ?: return null
    return relayOperation(entries, origin)?.takeIf { RelaySequence.restore(source, it) != null }
}
