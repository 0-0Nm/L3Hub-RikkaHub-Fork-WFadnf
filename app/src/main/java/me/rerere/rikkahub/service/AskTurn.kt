package me.rerere.rikkahub.service

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.toMessageNode

// Captured by the rendered card, not reconstructed from a call id at click time.
internal data class AskTurn(val shown: Conversation, val index: Int, val part: Int) {
    val node = shown.messageNodes[index]
    val message = node.currentMessage
    val tool = message.parts[part] as UIMessagePart.Tool
    val key = "${node.id}:${message.id}"
    val current = message.role == MessageRole.ASSISTANT && tool.toolCallId.isNotBlank() &&
        message.getTools().all { it.toolCallId.isNotBlank() } &&
        message.getTools().distinctBy { it.toolCallId }.size == message.getTools().size &&
        shown.currentMessages.drop(index + 1).all { m ->
            m.role == MessageRole.USER && m.getTools().isEmpty() &&
                (m.isSubAgentNotice || (m.parts.singleOrNull() as? UIMessagePart.Notice)?.id == m.id)
        } && shown.currentMessages.take(index).none { m -> m.getTools().any { !it.isExecuted } } &&
        (index == shown.messageNodes.lastIndex || message.getTools().count { !it.isExecuted } == 1)
    val canInterrupt = current && shown.currentMessages.sumOf { m -> m.getTools().count { !it.isExecuted } } == 1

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

internal fun Conversation.askTurns(): List<AskTurn> = buildList {
    messageNodes.forEachIndexed { i, n ->
        n.currentMessage.parts.forEachIndexed { j, p ->
            if (p is UIMessagePart.Tool && p.isPending && p.toolName == "ask_user")
                add(AskTurn(this@askTurns, i, j))
        }
    }
}
