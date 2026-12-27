package me.rerere.rikkahub.data.agentlab

import java.util.UUID

// ALBP/1 local projection only. No deserializer, credentials, body, model text or transport status.
private val externalId = Regex("[A-Za-z0-9_-]{1,96}")
internal data class Peer(val instance: String, val generation: Long) {
    init { require(externalId.matches(instance) && generation > 0) }
}

// Supplied by the native owner, never derived from an event or from conversation content.
internal data class Owner(val conversation: UUID, val agent: UUID, val peer: Peer)
internal data class Attempt(val task: String, val run: String) {
    init { require(externalId.matches(task) && externalId.matches(run)) }
}
internal enum class Signal { PROGRESS, RESULT_OFFERED, FAILURE_REPORTED, WORKSPACE_REQUESTED }
// Local event references only, not a wire codec or a promise of other event mappings.
internal data class OperationHint(
    val target: String,
    val pairing: String,
    val correlation: String,
    val createdAt: Long,
    val expiresAt: Long?,
    val operation: String?,
    val receipt: String?,
    val request: String? = null,
) {
    fun validFor(signal: Signal): Boolean =
        listOfNotNull(target, pairing, correlation, operation, receipt, request).all { externalId.matches(it) } &&
        createdAt in 0L..9007199254740991L &&
        (expiresAt == null || expiresAt in createdAt..9007199254740991L) && when (signal) {
            Signal.RESULT_OFFERED -> operation != null && receipt != null // operation.committed
            Signal.FAILURE_REPORTED -> operation != null && receipt == null // operation.failed
            Signal.WORKSPACE_REQUESTED -> request != null
            Signal.PROGRESS -> false
        }
}

internal data class Envelope(
    val attempt: Attempt,
    val stream: String,
    val sequence: Long,
    val eventId: String,
    val signal: Signal,
    // Adapter fingerprint remains part of collision detection, never a substitute for the hint.
    val digest: String,
    val hint: OperationHint? = null, // null only for v1 evidence or rejected input
) {
    init {
        require(externalId.matches(stream) && externalId.matches(eventId))
        require(sequence in 1 until Long.MAX_VALUE)
        require(digest.length == 64 && digest.all { it in '0'..'9' || it in 'a'..'f' })
    }
}

internal enum class Delivery { HELD, READY, EVIDENCE_ONLY }
internal sealed interface Receipt {
    data object Invalid : Receipt
    data object Unbound : Receipt
    data object Conflict : Receipt
    data class Ack(
        val source: Peer,
        val stream: String,
        val eventId: String,
        val duplicate: Boolean,
        val contiguousThrough: Long,
        val firstMissing: Long?,
        val delivery: Delivery,
    ) : Receipt
}

internal data class Watermark(val through: Long, val highest: Long) {
    val firstMissing: Long? get() = if (highest > through) through + 1 else null

    fun delivery(sequence: Long, current: Boolean): Delivery = when {
        !current -> Delivery.EVIDENCE_ONLY
        sequence > through -> Delivery.HELD
        else -> Delivery.READY
    }

    // Only filling the first hole can release buffered successors. Input is sorted and unique.
    fun advance(incoming: Long, successors: () -> Iterator<Long>): Watermark {
        var end = through
        if (incoming == end + 1) {
            end = incoming
            for (next in successors()) {
                if (next != end + 1) break
                end = next
            }
        }
        return Watermark(end, maxOf(highest, incoming))
    }
}

internal enum class Match { NEW, REPLAY, COLLISION }

// Union of the two unique-key lookups. Two different matching rows are always a conflict.
internal fun classify(incoming: Envelope, hits: List<Envelope>): Match = when {
    hits.isEmpty() -> Match.NEW
    hits.singleOrNull() == incoming -> Match.REPLAY
    else -> Match.COLLISION
}

internal enum class Handling { PENDING, CLAIMED, CONSUMED, FAILED, UNKNOWN, LEGACY }
internal data class InboxItem(val owner: Owner, val event: Envelope, val handling: Handling, val delivery: Delivery)
internal data class InboxClaim(val item: InboxItem, val token: UUID)

internal fun Envelope.recoverable(): Boolean = sequence <= 9007199254740991L && hint?.validFor(signal) == true
