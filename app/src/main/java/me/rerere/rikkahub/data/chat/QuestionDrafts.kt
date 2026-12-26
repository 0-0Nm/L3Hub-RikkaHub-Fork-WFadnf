package me.rerere.rikkahub.data.chat

import android.content.Context
import kotlinx.serialization.Serializable
import me.rerere.rikkahub.utils.JsonInstant

@Serializable
internal data class QuestionDraft(
    val id: String, val text: String, val start: Int, val end: Int, val selected: List<String>,
)

internal object QuestionDrafts {
    fun prefs(context: Context) = context.applicationContext
        .getSharedPreferences("unsent-questions-v1", Context.MODE_PRIVATE)

    // conversation, node and message are UUIDs. The call id may contain delimiters.
    fun key(chat: String, message: String, call: String) = "$chat:$message:$call"

    fun encode(rows: List<QuestionDraft>): String? {
        val content = rows.filter { it.text.isNotEmpty() || it.selected.isNotEmpty() }
        return if (content.isEmpty()) null else JsonInstant.encodeToString(content)
    }

    fun decode(raw: String?): List<QuestionDraft> = if (raw == null) emptyList() else try {
        JsonInstant.decodeFromString<List<QuestionDraft>>(raw).map {
            it.copy(start = it.start.coerceIn(0, it.text.length), end = it.end.coerceIn(0, it.text.length))
        }
    } catch (_: IllegalArgumentException) { emptyList() }

    fun remove(context: Context, chat: String, call: String? = null) {
        val store = prefs(context)
        val keys = store.all.keys.filter { key -> key.startsWith("$chat:") &&
            (call == null || key.split(':', limit = 4).getOrNull(3) == call) }
        if (keys.isEmpty()) return
        val edit = store.edit()
        keys.forEach { edit.remove(it) }
        edit.apply()
    }
}
