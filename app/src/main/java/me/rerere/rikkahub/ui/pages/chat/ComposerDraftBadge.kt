package me.rerere.rikkahub.ui.pages.chat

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
internal fun ConversationTitleBadges(id: Uuid) {
    ComposerDraftBadge(id)
    val repository = koinInject<ConversationRepository>()
    key(repository, id) {
        val answers = remember(repository, id) { repository.observePendingAnswer(id) }
        val pending by answers.collectAsStateWithLifecycle(initialValue = false)
        if (pending) Text("[待回答] ", color = MaterialTheme.colorScheme.primary, maxLines = 1)
    }
}

@Composable
private fun ComposerDraftBadge(id: Uuid) {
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
    if (visible) Text("[草稿] ", color = MaterialTheme.colorScheme.error, maxLines = 1)
}
