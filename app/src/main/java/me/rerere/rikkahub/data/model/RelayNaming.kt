package me.rerere.rikkahub.data.model

import kotlin.uuid.Uuid

// Select a whole run from this exact source. Never infer intent from a date or a version.
internal class RelaySegment private constructor(
    private val owner: Uuid, private val title: String, val range: IntRange,
) {
    fun matches(source: Conversation) = owner == source.id && title == source.title

    companion object {
        fun choices(source: Conversation): List<RelaySegment> {
            val raw = source.title
            if (raw.isBlank() || raw.length > RELAY_TITLE_LIMIT ||
                runCatching { checkedRelayTitle(raw) }.getOrNull() != raw) return emptyList()
            return Regex("[0-9]+").findAll(raw).map { RelaySegment(source.id, raw, it.range) }.toList()
        }
    }
}

// Immutable per-node value. A one-off display override is not the next numerical seed.
internal class RelaySequence private constructor(
    private val owner: Uuid, private val displayed: String,
    private val prefix: String, private val digits: String, private val suffix: String,
) {
    fun matches(source: Conversation) = source.id == owner && source.title == displayed

    internal fun next(): String? = (prefix + increment() + suffix).takeIf { it.length <= RELAY_TITLE_LIMIT }

    private fun increment(): String {
        val n = digits.toCharArray()
        for (i in n.indices.reversed()) {
            if (n[i] != '9') {
                n[i] = n[i] + 1
                return n.concatToString()
            }
            n[i] = '0'
        }
        return "1" + n.concatToString()
    }

    fun nextSeed() = listOf(prefix, increment(), suffix)

    internal fun child(stored: Conversation) = RelaySequence(stored.id, stored.title, prefix, increment(), suffix)

    companion object {
        fun restore(source: Conversation, op: RelayOperation): RelaySequence? {
            val parts = op.seed
            if (op.target != source.id.toString() || op.assistant != source.assistantId.toString() ||
                op.title != source.title || parts.size != 3 || !Regex("[0-9]+").matches(parts[1])) return null
            val raw = parts.joinToString("")
            if (runCatching { checkedRelayTitle(raw) }.getOrNull() != raw) return null
            return RelaySequence(source.id, op.title, parts[0], parts[1], parts[2])
        }

        fun start(source: Conversation, segment: RelaySegment): RelaySequence? {
            if (!segment.matches(source)) return null
            val r = segment.range
            val raw = source.title
            return RelaySequence(source.id, raw, raw.substring(0, r.first), raw.substring(r), raw.substring(r.last + 1))
        }
    }
}

internal class RelayNaming private constructor(
    source: Conversation, private val carry: Boolean, val requested: String, private val sequence: RelaySequence?,
) {
    val childSeed get() = sequence?.nextSeed().orEmpty()
    private val sourceId = source.id
    private val assistant = source.assistantId
    private val original = source.title
    private val rows = source.todos.toList()

    // Preserve the legacy blank sentinel until the repository knows the actual title set.
    fun preview(existing: Set<String>) = relayTitle(original, requested, existing)

    // Call only after the existing ledger/owner lookup. Never turn an unknown lookup into absence.
    fun readback(selection: RelaySelection, target: Uuid,
        stored: Conversation?, published: Boolean): Readback {
        val retry = selection.retry(rows, carry, stored, published)
        val mismatch = stored != null && (stored.id != target || target == sourceId ||
            stored.assistantId != assistant || (sequence != null && stored.title != requested))
        val decision = if (mismatch) RelayRetry.Review else retry
        val summary = selection.receipt(rows, carry, stored) +
            if (mismatch) " · 目标或标题不符" else ""
        return Readback(decision, summary, if (decision == RelayRetry.Reuse && stored != null) sequence?.child(stored) else null)
    }

    class Readback(val decision: RelayRetry, val summary: String, val child: RelaySequence?)

    companion object {
        internal fun resolve(carry: Boolean, local: Boolean, source: Conversation, suggested: String, manual: String?,
            segment: RelaySegment?, inherited: RelaySequence?): RelayNaming? {
            val edit = manual?.let { runCatching { checkedRelayTitle(it) }.getOrNull() ?: return null }
            if (!local) {
                val raw = manual ?: suggested
                if (runCatching { checkedRelayTitle(raw) }.isFailure) return null
                return RelayNaming(source, carry, raw, null)
            }
            // Both absent or both supplied: require explicit selection/restart in preview.
            val seed = when {
                segment != null && inherited == null -> RelaySequence.start(source, segment)
                segment == null && inherited != null -> inherited.takeIf { it.matches(source) }
                else -> null
            } ?: return null
            val next = seed.next() ?: return null
            return RelayNaming(source, carry, edit?.takeIf { it.isNotEmpty() } ?: next, seed)
        }
    }
}
