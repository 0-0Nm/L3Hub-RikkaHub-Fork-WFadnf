package me.rerere.rikkahub.ui.pages.chat

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.ai.tools.local.ASK_USER_TOOL_NAME

internal fun activeAskCall(message: UIMessage?): String? {
    if (message == null || message.role != MessageRole.ASSISTANT) return null
    return message.getTools().firstOrNull {
        it.toolName == ASK_USER_TOOL_NAME && it.isPending && it.toolCallId.isNotBlank()
    }?.toolCallId
}
