package me.rerere.rikkahub.data.agentlab

import java.util.UUID
import me.rerere.rikkahub.data.ai.subagent.dispatchableSubAgents
import me.rerere.rikkahub.data.ai.tools.local.LocalToolOption
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation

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

// Native snapshots only. No wire constructor, permit, grant, ticket or online flag.
internal data class StudioScope(
    val owner: Owner, val ancestors: List<UUID>, val pairingDigest: String, val policy: String,
) {
    val parent get() = ancestors.firstOrNull()
    val principalType get() = if (parent == null) "CONTROLLER" else "WORKER"
}

// Leaf first. Verify every edge, including inherited dispatch restrictions. The caller
// supplies persisted conversations and unique stored assistants, never tool arguments.
internal fun studioScope(
    chain: List<Pair<Conversation, Assistant>>, peer: Peer, pairingDigest: String,
    serverPolicy: (String) -> String,
): StudioScope {
    require(chain.size in 1..3 && chain.map { it.first.id }.distinct().size == chain.size)
    val fields = StringBuilder()
    fun field(value: Any?) {
        val text = value?.toString()
        fields.append(text?.length ?: -1).append(':').append(text.orEmpty())
    }
    fun group(values: Collection<*>?) {
        field(values?.size)
        values?.map { it.toString() }?.sorted()?.forEach { field(it) }
    }
    chain.forEachIndexed { index, (chat, agent) ->
        val parent = chain.getOrNull(index + 1)
        require(chat.assistantId == agent.id && chat.parentConversationId == parent?.first?.id)
        require(chat.subAgentState != "stopped")
        if (parent == null) {
            require(chat.subAgentTask == null && chat.subAgentState == null && !agent.isSubAgent)
        } else {
            require(LocalToolOption.SubAgent in parent.second.localTools &&
                dispatchableSubAgents(parent.second, listOf(agent)).size == 1)
            parent.first.config?.dispatchToolLimit?.let { limit ->
                require("dispatch_sub_agent" in limit && limit.containsAll(requireNotNull(chat.config?.dispatchToolLimit)))
            }
        }
        val config = chat.config
        field(agent.executionPermission.name); field(agent.allowSubAgentContinuation)
        field(agent.enableMemory); field(agent.enableMemoryWrite); field(agent.useGlobalMemory)
        field(agent.enableRecentChatsReference); field(agent.enableWebSearch); field(config?.enableWebSearch ?: agent.enableWebSearch)
        field(config?.builtInSearch ?: false); field(config?.relayIsolated ?: false)
        group(agent.localTools); group(agent.allowedSubAgentIds); group(config?.dispatchToolLimit)
        group(agent.allWorkspaceIds); group(config?.let { it.workspaceIds + listOfNotNull(it.workspaceId) } ?: agent.allWorkspaceIds)
        group(agent.enabledSkills); group(config?.enabledSkills ?: agent.enabledSkills)
        group(agent.mcpServers); group(config?.mcpServers ?: agent.mcpServers)
        (agent.mcpServers + config?.mcpServers.orEmpty()).map { it.toString() }.sorted().forEach { field(serverPolicy(it)) }
    }
    val leaf = chain.first().first
    val owner = Owner(UUID.fromString(leaf.id.toString()), UUID.fromString(leaf.assistantId.toString()), peer)
    val ancestors = chain.drop(1).map { UUID.fromString(it.first.id.toString()) }
    val binding = chain.joinToString("/") { "${it.first.id}:${it.second.id}" }
    return StudioScope(owner, ancestors, PairProof.digest("$pairingDigest/$binding"), PairProof.digest(fields.toString()))
}

internal enum class RecoverySource { MANUAL, AUTOMATIC }
internal enum class LocalPhase { CREATED, WAITING_WORKSPACE, INTERRUPTED, READY_TO_RESUME, PAUSED, CANCELLED,
    RECOVERING, CHECKING, BLOCKED, REGISTERING, REGISTERED;
    val fenced get() = this != CREATED
}
internal data class StudioRun(
    val scope: StudioScope, val attempt: Attempt, val taskGeneration: Long,
    val policyGeneration: Long, val phase: LocalPhase,
) {
    // Pure preview. Even a positive answer is only eligibility for local CAS.
    fun preview(live: StudioScope, unresolved: Boolean): Boolean =
        !unresolved && scope == live && phase in setOf(LocalPhase.INTERRUPTED, LocalPhase.READY_TO_RESUME)
}
