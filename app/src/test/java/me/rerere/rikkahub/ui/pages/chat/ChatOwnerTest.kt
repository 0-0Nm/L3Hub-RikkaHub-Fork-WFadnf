package me.rerere.rikkahub.ui.pages.chat

import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.model.Assistant
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatOwnerTest {
    @Test fun simultaneousPagesDoNotCompeteForTheGlobalSelection() {
        val main = Assistant()
        val child = Assistant(isSubAgent = true)
        val stored = Settings(assistantId = main.id, assistants = listOf(main, child))
        assertEquals(child, stored.forChatOwner(child.id).getCurrentAssistant())
        assertEquals(main, stored.copy(assistantId = child.id).forChatOwner(main.id).getCurrentAssistant())
        assertEquals(main, stored.getCurrentAssistant())
    }
}
