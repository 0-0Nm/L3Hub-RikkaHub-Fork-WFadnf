package me.rerere.rikkahub.ui.pages.chat

import me.rerere.rikkahub.data.chat.QuestionDrafts
import android.content.SharedPreferences
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.rikkahub.data.chat.ComposerDrafts
import me.rerere.rikkahub.data.repository.ConversationRepository
import org.koin.compose.koinInject
import kotlin.uuid.Uuid

@Composable
internal fun ConversationTitleBadges(id: Uuid, editing: Boolean = false) {
    val repository = koinInject<ConversationRepository>()
    key(repository, id) {
        val answers = remember(repository, id) { repository.observePendingAnswerKeys(id) }
        val pending by answers.collectAsStateWithLifecycle(initialValue = emptySet())
        val prefs = QuestionDrafts.prefs(LocalContext.current)
        var hasReply by remember(prefs, pending) { mutableStateOf(pending.any { prefs.contains(it) }) }
        if (pending.isNotEmpty()) DisposableEffect(prefs, pending) {
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { store, changed ->
                if (changed == null || changed in pending) hasReply = pending.any { store.contains(it) }
            }
            prefs.registerOnSharedPreferenceChangeListener(listener)
            hasReply = pending.any { prefs.contains(it) }
            onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
        }
        if (editing) {
            val suffix = when {
                hasReply -> " · 待回答有草稿"
                pending.isNotEmpty() -> " · 待回答"
                else -> ""
            }
            Text("编辑中$suffix", color = MaterialTheme.colorScheme.tertiary,
                style = MaterialTheme.typography.labelSmall)
        } else {
            ComposerDraftBadge(id, hasReply)
            if (pending.isNotEmpty()) Text("[待回答] ", color = MaterialTheme.colorScheme.primary, maxLines = 1)
        }
    }
}

@Composable
private fun ComposerDraftBadge(id: Uuid, hasReply: Boolean) {
    val prefs = ComposerDrafts.prefs(LocalContext.current)
    val key = id.toString()
    var visible by remember(key) { mutableStateOf(prefs.contains(key)) }
    DisposableEffect(prefs, key) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { store, changed ->
            if (changed == null || changed == key) visible = store.contains(key)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        visible = prefs.contains(key)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    if (visible || hasReply) Text("[草稿] ", color = MaterialTheme.colorScheme.error, maxLines = 1)
}
