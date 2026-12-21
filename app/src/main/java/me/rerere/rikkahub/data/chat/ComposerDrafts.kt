package me.rerere.rikkahub.data.chat

import android.content.Context
import android.content.SharedPreferences
import kotlin.uuid.Uuid

/** One owner per composer; stale navigation entries cannot overwrite a newly opened chat. */
internal class DraftOwners {
    private val active = mutableMapOf<String, Any>()
    fun acquire(key: String): Any = Any().also { active[key] = it }
    fun owns(key: String, token: Any) = active[key] === token
    fun release(key: String, token: Any) { if (owns(key, token)) active.remove(key) }
    fun invalidate(key: String) { active.remove(key) }
}

// Separate from assistant streaming drafts, Settings, message history and model requests.
internal object ComposerDrafts {
    private val owners = DraftOwners()
    fun prefs(context: Context): SharedPreferences = context.applicationContext
        .getSharedPreferences("unsent-composer-v1", Context.MODE_PRIVATE)
    fun has(context: Context, id: Uuid) = prefs(context).contains(id.toString())
    @Synchronized fun open(context: Context, id: Uuid): Handle {
        val key = id.toString()
        return Handle(prefs(context), key, owners.acquire(key))
    }
    @Synchronized fun discard(context: Context, id: Uuid) {
        val key = id.toString()
        owners.invalidate(key)
        prefs(context).edit().remove(key).apply()
    }
    class Handle(private val prefs: SharedPreferences, private val key: String, private val token: Any) {
        val initial = prefs.getString(key, null)
        fun save(text: String): Boolean = synchronized(ComposerDrafts) {
            if (!owners.owns(key, token)) return@synchronized false
            val next = text.takeUnless { it.isBlank() }
            if (next != prefs.getString(key, null)) {
                if (next == null) prefs.edit().remove(key).apply()
                else prefs.edit().putString(key, next).apply()
            }
            true
        }
        fun close() = synchronized(ComposerDrafts) { owners.release(key, token) }
    }
}
