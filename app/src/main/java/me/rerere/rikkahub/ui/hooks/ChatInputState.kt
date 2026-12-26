package me.rerere.rikkahub.ui.hooks

import android.net.Uri
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.ui.text.TextRange
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import me.rerere.ai.ui.UIMessagePart
import kotlin.uuid.Uuid

internal const val STOP_GUARD_KEY = "composer.confirm_stop"
internal const val SUGGESTION_GUARD_KEY = "composer.confirm_suggestion"

internal class SuggestionDraft(
    val snapshot: ComposerSendSnapshot,
    val selection: TextRange,
) {
    fun needsChoice(enabled: Boolean) = enabled &&
        (snapshot.text.isNotEmpty() || snapshot.attachments.isNotEmpty() || snapshot.editingMessage != null)
}

internal class SuggestionUndo(val before: SuggestionDraft, val after: SuggestionDraft)

class ChatInputState(private val beforeEdit: (() -> String?)? = null) {
    val textContent = TextFieldState()
    var messageContent by mutableStateOf(listOf<UIMessagePart>())
    var editingMessage by mutableStateOf<Uuid?>(null)

    /** 编辑中的消息允许改思考内容时不为 null，见 [setContents] */
    var editingReasoning by mutableStateOf<TextFieldState?>(null)
        private set
    private var editingParts: List<UIMessagePart>? = null
    private var editingAttachmentUrls: Set<String> = emptySet()

    fun clearInput() {
        val draft = if (editingMessage != null) beforeEdit?.invoke() else null
        textContent.setTextAndPlaceCursorAtEnd(draft.orEmpty())
        messageContent = emptyList()
        editingMessage = null
        editingReasoning = null
        editingParts = null
        editingAttachmentUrls = emptySet()
    }

    /** 只清文字，附件留在输入框里：引导只取文字，连着把图一块清掉等于悄悄丢了附件 */
    fun clearText() {
        textContent.setTextAndPlaceCursorAtEnd("")
    }

    /** Capture exactly what the chooser displays, not whatever exists when an async call finishes. */
    fun captureSendSnapshot(conversationId: Uuid) = ComposerSendSnapshot(
        conversationId = conversationId,
        text = textContent.text.toString(),
        textVersion = textContent.text,
        parts = getContents().toList(),
        attachments = messageContent.toList(),
        attachmentVersion = messageContent,
        editingMessage = editingMessage,
        reasoning = editingReasoning?.text?.toString(),
        reasoningVersion = editingReasoning?.text,
    )

    /** False/rejected calls, changed conversations, edits and new attachments never clear a draft. */
    fun clearAcceptedSnapshot(
        snapshot: ComposerSendSnapshot,
        currentConversationId: Uuid,
        accepted: Boolean,
        textOnly: Boolean = false,
    ): Boolean {
        if (!accepted || !matchesSnapshot(snapshot, currentConversationId)) return false
        if (textOnly) clearText() else clearInput()
        return true
    }

    private fun matchesSnapshot(snapshot: ComposerSendSnapshot, currentConversationId: Uuid): Boolean {
        if (snapshot.conversationId != currentConversationId ||
            snapshot.textVersion !== textContent.text || snapshot.text != textContent.text.toString() ||
            snapshot.attachmentVersion !== messageContent ||
            snapshot.parts != getContents() || snapshot.attachments != messageContent ||
            snapshot.editingMessage != editingMessage || snapshot.reasoningVersion !== editingReasoning?.text ||
            snapshot.reasoning != editingReasoning?.text?.toString()
        ) return false
        return true
    }

    internal fun suggestionDraft(id: Uuid) = SuggestionDraft(captureSendSnapshot(id), textContent.selection)

    internal fun applySuggestion(id: Uuid, before: SuggestionDraft, value: String, append: Boolean): SuggestionUndo? {
        if (value.isBlank() || !matchesSnapshot(before.snapshot, id) || before.selection != textContent.selection) return null
        val old = before.snapshot.text
        val next = when {
            !append || old.isEmpty() -> value
            old.endsWith('\n') -> old + value
            else -> old + "\n" + value
        }
        if (old == next) return null
        val range = before.selection
        textContent.edit {
            replace(0, length, next)
            selection = if (old.isEmpty() || range == TextRange(old.length)) TextRange(next.length)
                else TextRange(range.start.coerceAtMost(next.length), range.end.coerceAtMost(next.length))
        }
        return SuggestionUndo(before, suggestionDraft(id))
    }

    internal fun undoSuggestion(id: Uuid, undo: SuggestionUndo): Boolean {
        if (!matchesSnapshot(undo.after.snapshot, id)) return false
        textContent.edit {
            replace(0, length, undo.before.snapshot.text)
            selection = undo.before.selection
        }
        return true
    }

    fun isEditing() = editingMessage != null

    fun setMessageText(text: String) {
        textContent.setTextAndPlaceCursorAtEnd(text)
    }

    // 追加到已有文本之后；已有内容且不以换行结尾时自动补一个换行
    fun appendText(content: String) {
        val current = textContent.text.toString()
        val text = when {
            current.isBlank() -> content
            current.endsWith('\n') -> current + content
            else -> current + "\n" + content
        }
        textContent.setTextAndPlaceCursorAtEnd(text)
    }

    fun setContents(contents: List<UIMessagePart>) {
        val lastTextIndex = contents.indexOfLast { it is UIMessagePart.Text }
        val text = if (lastTextIndex >= 0) {
            (contents[lastTextIndex] as UIMessagePart.Text).text
        } else {
            ""
        }
        textContent.setTextAndPlaceCursorAtEnd(text)
        val reasoning = contents.editableReasoningOrNull()
        editingReasoning = reasoning?.let { TextFieldState(it.reasoning) }
        messageContent = contents.filter { it !is UIMessagePart.Text && (reasoning == null || it !is UIMessagePart.Reasoning) }
        editingParts = contents
        editingAttachmentUrls = contents.mapNotNull { it.attachmentUrlOrNull() }.toSet()
    }

    fun getContents(): List<UIMessagePart> {
        val text = textContent.text.toString()
        if (isEditing()) {
            val originalParts = editingParts
            if (originalParts != null) {
                val editedTextIndex = originalParts.indexOfLast { it is UIMessagePart.Text }
                val remainingAttachments = messageContent.toMutableList()
                val merged = mutableListOf<UIMessagePart>()

                originalParts.forEachIndexed { index, part ->
                    when {
                        index == editedTextIndex -> {
                            if (text.isNotBlank()) {
                                merged.add(UIMessagePart.Text(text))
                            }
                        }

                        part is UIMessagePart.Text -> {
                            if (part.text.isNotBlank()) {
                                merged.add(part)
                            }
                        }

                        part is UIMessagePart.Reasoning && editingReasoning != null -> {
                            val reasoning = editingReasoning!!.text.toString()
                            if (reasoning.isNotBlank()) {
                                merged.add(part.copy(reasoning = reasoning))
                            }
                        }

                        else -> {
                            val currentIndex = remainingAttachments.indexOf(part)
                            if (currentIndex >= 0) {
                                merged.add(remainingAttachments.removeAt(currentIndex))
                            }
                        }
                    }
                }
                if (editedTextIndex < 0 && text.isNotBlank()) {
                    merged.add(0, UIMessagePart.Text(text))
                }
                // Newly added attachments are appended in insertion order.
                merged.addAll(remainingAttachments)
                return merged
            }
            return if (text.isBlank()) messageContent else listOf(UIMessagePart.Text(text)) + messageContent
        }
        return if (text.isBlank()) messageContent else listOf(UIMessagePart.Text(text)) + messageContent
    }

    fun isEmpty(): Boolean {
        return textContent.text.isBlank() && messageContent.isEmpty()
    }

    fun addImages(uris: List<Uri>) {
        val newMessage = messageContent.toMutableList()
        uris.forEach { uri ->
            newMessage.add(UIMessagePart.Image(uri.toString()))
        }
        messageContent = newMessage
    }

    fun addVideos(uris: List<Uri>) {
        val newMessage = messageContent.toMutableList()
        uris.forEach { uri ->
            newMessage.add(UIMessagePart.Video(uri.toString()))
        }
        messageContent = newMessage
    }

    fun addAudios(uris: List<Uri>) {
        val newMessage = messageContent.toMutableList()
        uris.forEach { uri ->
            newMessage.add(UIMessagePart.Audio(uri.toString()))
        }
        messageContent = newMessage
    }

    fun addFiles(uris: List<UIMessagePart.Document>) {
        val newMessage = messageContent.toMutableList()
        uris.forEach {
            newMessage.add(it)
        }
        messageContent = newMessage
    }

    /**
     * 仅删除当前输入组件临时新增的本地文件。
     * 编辑历史消息时，原有附件不在这里删除，由会话层统一做差异清理。
     */
    fun shouldDeleteFileOnRemove(part: UIMessagePart): Boolean {
        val url = part.attachmentUrlOrNull() ?: return false
        if (!url.startsWith("file:")) return false
        return !isEditing() || url !in editingAttachmentUrls
    }

    /**
     * 只有一段思考加正文的消息才允许改思考内容。
     * 带 metadata 的思考（Claude/Gemini 签名、OpenAI 加密内容等）回传时要和原文对得上，改了会失效或被拒，不允许编辑。
     */
    private fun List<UIMessagePart>.editableReasoningOrNull(): UIMessagePart.Reasoning? {
        if (!all { it is UIMessagePart.Text || it is UIMessagePart.Reasoning }) return null
        val reasoning = filterIsInstance<UIMessagePart.Reasoning>().singleOrNull() ?: return null
        return reasoning.takeIf { it.metadata.isNullOrEmpty() }
    }

    private fun UIMessagePart.attachmentUrlOrNull(): String? {
        return when (this) {
            is UIMessagePart.Image -> this.url
            is UIMessagePart.Video -> this.url
            is UIMessagePart.Audio -> this.url
            is UIMessagePart.Document -> this.url
            else -> null
        }
    }
}
