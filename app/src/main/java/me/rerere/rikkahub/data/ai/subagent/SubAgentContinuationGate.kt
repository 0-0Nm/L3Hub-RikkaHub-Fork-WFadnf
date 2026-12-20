package me.rerere.rikkahub.data.ai.subagent

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import me.rerere.rikkahub.data.model.Assistant
import kotlin.uuid.Uuid

/**
 * Per-parent-session continuation permission. This is deliberately in-memory: it is not a
 * global trust registry and it cannot be granted by a task-tree icon in another session.
 */
class SubAgentContinuationGate {
    private val _enabledByParent = MutableStateFlow<Map<Uuid, Boolean>>(emptyMap())
    val enabledByParent: StateFlow<Map<Uuid, Boolean>> = _enabledByParent.asStateFlow()

    fun isEnabled(parentConversationId: Uuid): Boolean =
        _enabledByParent.value[parentConversationId] == true

    fun setEnabled(parentConversationId: Uuid, enabled: Boolean) {
        _enabledByParent.update { current ->
            if (enabled) current + (parentConversationId to true)
            else current - parentConversationId
        }
    }
}

/** Dedicated user authorization; workspace execution permission is independent. */
internal fun Assistant.mayContinueSubAgent(): Boolean =
    allowSubAgentContinuation

internal fun SubAgentContinuationGate.allows(parentId: Uuid, dispatcher: Assistant): Boolean =
    dispatcher.mayContinueSubAgent() && isEnabled(parentId)

/** Called under the child session monitor. Never claim a waiter before all checks pass. */
internal fun admitContinuation(
    expectedParent: Uuid,
    expectedAssistant: Uuid,
    actualParent: Uuid?,
    actualAssistant: Uuid,
    state: String?,
    unchanged: Boolean,
    persisted: Boolean,
    generating: Boolean,
    submitting: Boolean,
    awaitingApproval: Boolean,
    queued: Boolean,
    settling: Boolean,
    authorized: () -> Boolean,
    claim: () -> Boolean,
): Boolean {
    if (!unchanged || !persisted || actualParent != expectedParent || actualAssistant != expectedAssistant) return false
    when (state) {
        SUB_AGENT_STATE_COMPLETED, SUB_AGENT_STATE_FAILED, SUB_AGENT_STATE_STOPPED -> Unit
        else -> return false
    }
    if (generating || submitting || awaitingApproval || queued || settling) return false
    return authorized() && claim()
}
