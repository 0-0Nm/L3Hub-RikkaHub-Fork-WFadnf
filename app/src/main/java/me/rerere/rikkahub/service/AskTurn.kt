package me.rerere.rikkahub.service

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.model.toMessageNode

// Captured by the rendered card, not reconstructed from a call id at click time.
internal data class AskTurn(val shown: Conversation, val index: Int, val part: Int,
    val current: Boolean, val canInterrupt: Boolean) {
    val node = shown.messageNodes[index]
    val message = node.currentMessage
    val tool = message.parts[part] as UIMessagePart.Tool
    val key = "${node.id}:${message.id}"

    fun change(chat: Conversation, answer: String?, reason: String,
               send: List<UIMessagePart>? = null): Conversation? {
        if (chat.id != shown.id || chat.assistantId != shown.assistantId || chat.messageNodes != shown.messageNodes ||
            !tool.isPending || tool.toolName != "ask_user" ||
            (answer != null && (!current || answer.isBlank())) ||
            (send != null && (!canInterrupt || answer != null || send.isEmpty()))) return null
        val decision = if (answer != null) ToolApprovalState.Answered(answer) else ToolApprovalState.Denied(reason)
        // A trailing standalone receipt is not a human turn. Keep its order and UUID;
        // AgentLoop can only materialize tool output itself at the assistant tail.
        val result = if (current && send == null && index == chat.messageNodes.lastIndex) emptyList()
            else listOf(UIMessagePart.Text(answer ?: """{"status":"cancelled"}"""))
        val updated = message.copy(parts = message.parts.mapIndexed { i, p ->
            if (i == part) tool.copy(approvalState = decision, output = result) else p
        })
        val nodes = chat.messageNodes.toMutableList()
        nodes[index] = node.copy(messages = node.messages.mapIndexed { i, m ->
            if (i == node.selectIndex) updated else m
        })
        if (send != null) nodes.add(UIMessage(role = MessageRole.USER, parts = send).toMessageNode())
        return chat.copy(messageNodes = nodes.toList())
    }
}

// A streaming reply usually replaces just the last node. Cache coordinates, never a stale card.
internal data class AskIndex(
    val pending: List<Pair<Int, Int>> = emptyList(),
    val firstOpen: Int = -1,
    val openCount: Int = 0,
    val lastNonReceipt: Int = -1,
)

internal fun List<MessageNode>.indexAsks(prefix: AskIndex = AskIndex(), start: Int = 0): AskIndex {
    var first = prefix.firstOpen
    var count = prefix.openCount
    var last = prefix.lastNonReceipt
    val pending = prefix.pending.toMutableList()
    for (i in start until size) {
        val m = this[i].currentMessage
        var hasTool = false
        m.parts.forEachIndexed { j, p ->
            if (p is UIMessagePart.Tool) {
                hasTool = true
                if (!p.isExecuted) {
                    if (first < 0) first = i
                    count++
                }
                if (p.isPending && p.toolName == "ask_user") pending.add(i to j)
            }
        }
        if (hasTool || m.role != MessageRole.USER ||
            !(m.isSubAgentNotice || (m.parts.singleOrNull() as? UIMessagePart.Notice)?.id == m.id)) last = i
    }
    return AskIndex(pending, first, count, last)
}

internal fun Conversation.askTurns(index: AskIndex = messageNodes.indexAsks()): List<AskTurn> {
    if (index.pending.isEmpty()) return emptyList()
    val i = index.firstOpen
    val current = i == index.lastNonReceipt && (i == messageNodes.lastIndex || index.openCount == 1) &&
        messageNodes[i].currentMessage.let { m ->
            val ids = HashSet<String>()
            m.role == MessageRole.ASSISTANT && m.getTools().all { it.toolCallId.isNotBlank() && ids.add(it.toolCallId) }
        }
    return index.pending.map { (node, part) ->
        val active = current && node == i
        AskTurn(this, node, part, active, active && index.openCount == 1)
    }
}
