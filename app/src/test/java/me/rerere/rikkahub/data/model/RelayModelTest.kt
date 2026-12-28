package me.rerere.rikkahub.data.model

import me.rerere.ai.provider.BuiltInTools
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.rikkahub.data.datastore.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class RelayModelTest {
    private val first = Model(modelId = "first")
    private val chosen = Model(modelId = "second", tools = setOf(BuiltInTools.Search))
    private val provider = ProviderSetting.OpenAI(models = listOf(first, chosen))
    private val owner = Assistant(chatModelId = first.id, workspaceIds = setOf(Uuid.random()))
    private val settings = Settings(assistants = listOf(owner), providers = listOf(provider), chatModelId = first.id)
    private val source = Conversation(assistantId = owner.id, messageNodes = emptyList(), config = ConversationConfig(
        chatModelId = chosen.id, workspaceId = Uuid.random(), workspaceIds = owner.workspaceIds,
        mcpServers = setOf(Uuid.random()), enabledSkills = setOf("private"), builtInSearch = true, enableWebSearch = true,
    ))

    @Test fun relayKeepsOnlyLiveReferencesAcrossFirstBindAndReload() {
        val trigger = PromptInjection.RegexInjection(keywords = listOf("moon"), content = "secret-entry")
        val book = Lorebook(entries = listOf(trigger, trigger.copy(id = Uuid.random(), enabled = false, constantActive = true)))
        val off = Lorebook(enabled = false)
        val other = Lorebook()
        val defaults = settings.copy(lorebooks = listOf(book, off, other), assistants = listOf(
            owner.copy(lorebookIds = setOf(other.id), enabledSkills = setOf("default"))))
        val chat = source.copy(lorebookIds = setOf(book.id, off.id, Uuid.random()), config = source.config!!.copy(
            enabledSkills = setOf("local", "builtin", "missing", "duplicate"), dispatchToolLimit = emptySet()))
        val selected = chat.relaySelection(defaults) { listOf("local", "builtin", "duplicate", "duplicate", "default") }
        assertEquals(2, selected.skippedBooks)
        assertEquals(2, selected.skippedSkills)
        assertTrue(selected.summary().contains("禁止调用"))
        val target = selected.applyTo(chat.relayTarget(false))
        val json = kotlinx.serialization.json.Json
        val text = json.encodeToString(Conversation.serializer(), target)
        assertTrue("secret-entry" !in text && "missing" !in text)
        val reopened = json.decodeFromString(Conversation.serializer(), text)
        for (row in listOf(target, reopened)) {
            assertSame(row, row.bindConfig(defaults))
            val effective = defaults.getAssistantOf(row)
            assertEquals(setOf(book.id), effective.lorebookIds)
            assertEquals(setOf("local", "builtin"), effective.enabledSkills)
            assertEquals(emptySet<String>(), row.config?.dispatchToolLimit)
            assertTrue(effective.allWorkspaceIds.isEmpty())
            assertTrue(me.rerere.rikkahub.data.ai.transformers.collectLorebookInjections(
                emptyList(), effective, defaults.lorebooks).isEmpty())
            assertEquals(selected.config, row.relaySelection(defaults) { listOf("builtin", "local", "missing") }.config)
        }
    }

    @Test fun legacyBindingVersusExplicitOffAndAmbiguousBooks() {
        val book = Lorebook()
        val legacy = Lorebook()
        val defaults = settings.copy(lorebooks = listOf(book, legacy), assistants = listOf(owner.copy(
            lorebookIds = setOf(book.id), enabledSkills = setOf("default"))))
        val unbound = source.copy(config = null)
        val inherited = unbound.relaySelection(defaults) { listOf("default") }
        assertEquals(setOf(book.id), inherited.books)
        assertEquals(setOf("default"), inherited.config.enabledSkills)
        assertEquals(setOf(legacy.id), unbound.copy(lorebookIds = setOf(legacy.id))
            .relaySelection(defaults) { emptyList() }.books)
        assertTrue(unbound.relaySelection(defaults.copy(lorebooks = listOf(book, book))) { emptyList() }.books.isEmpty())
        val closed = source.copy(config = ConversationConfig()).relaySelection(defaults) { error("no lookup") }
        assertTrue(closed.books.isEmpty() && closed.config.enabledSkills.isEmpty())
        assertEquals("世界书 全关 · 技能 全关", closed.summary())
    }

    @Test fun relayFreezesEffectiveServersAndDispatchCeiling() {
        val on = me.rerere.rikkahub.data.ai.mcp.McpServerConfig.StreamableHTTPServer()
        val off = on.copy(id = Uuid.random(), commonOptions = on.commonOptions.copy(enable = false))
        val defaults = settings.copy(assistants = listOf(owner.copy(mcpServers = setOf(on.id))),
            mcpServers = listOf(on, off))
        assertEquals(setOf(on.id), source.copy(config = null).relayModelConfig(defaults).mcpServers)
        val closed = source.copy(config = ConversationConfig(dispatchToolLimit = emptySet()))
        val target = closed.relayModelConfig(defaults)
        assertTrue(target.mcpServers.isEmpty())
        assertEquals(emptySet<String>(), target.dispatchToolLimit)
        val limit = setOf("todo_read")
        val mixed = source.copy(config = source.config!!.copy(
            mcpServers = setOf(on.id, off.id, Uuid.random()), dispatchToolLimit = limit))
        assertEquals(target.copy(chatModelId = chosen.id, modelRoute = defaults.modelRouteFor(chosen.id),
            mcpServers = setOf(on.id), dispatchToolLimit = limit), mixed.relayModelConfig(defaults))
        assertTrue(mixed.relayModelConfig(defaults.copy(mcpServers = listOf(on, on))).mcpServers.isEmpty())
    }

    @Test fun relayPinsOnlyTheActualSelection() {
        val config = source.relayModelConfig(settings)
        assertEquals(ConversationConfig(chatModelId = chosen.id, modelRoute = settings.modelRouteFor(chosen.id),
            relayIsolated = true), config)
        val target = source.relayTarget(false).copy(config = config)
        assertSame(target, target.bindConfig(settings))
        val assistant = settings.getAssistantOf(target)
        assertTrue(assistant.allWorkspaceIds.isEmpty())
        val unbound = owner.copy(workspaceIds = emptySet())
        val edited = assistant.copy(workspaceIds = setOf(Uuid.random()))
        assertTrue(edited.withoutConversationFields(target, unbound).allWorkspaceIds.isEmpty())
        assertTrue(settings.getChatModelOf(target)!!.tools.isEmpty())
        assertTrue(target.withAssistantUpdate(assistant.copy(enableWebSearch = true), settings).config!!.relayIsolated)
    }

    @Test fun deletedSelectionIsNotTheFallbackEvenAfterReload() {
        val remaining = settings.copy(providers = listOf(provider.copy(models = listOf(first))))
        assertTrue(runCatching { source.relayModelConfig(remaining) }.isFailure)
        val rebound = source.bindConfig(remaining)
        assertTrue(runCatching { rebound.relayModelConfig(remaining) }.isFailure)
        val confirmed = rebound.withAssistantUpdate(remaining.getAssistantOf(rebound), remaining, explicitModelSelection = true)
        assertEquals(first.id, confirmed.relayModelConfig(remaining).chatModelId)
        val target = source.relayTarget(false).copy(config = source.relayModelConfig(settings))
        assertNull(remaining.getChatModelOf(target))
        assertSame(target, target.bindConfig(remaining))
    }

    @Test fun ambiguousDisabledOverriddenOrChangedRoutesCannotSubstitute() {
        val bound = source.copy(config = null).bindConfig(settings)
        val relay = source.relayTarget(false).copy(config = bound.relayModelConfig(settings))
        listOf(
            listOf(provider, provider.copy(id = Uuid.random())),
            listOf(provider.copy(enabled = false)),
            listOf(provider.copy(id = Uuid.random())),
            listOf(provider.copy(baseUrl = "https://example.invalid")),
            listOf(provider.copy(models = listOf(first.copy(providerOverwrite = provider)))),
            listOf(provider.copy(models = listOf(first.copy(modelId = "replacement")))),
        ).forEach { providers ->
            val changed = settings.copy(providers = providers)
            assertTrue(runCatching { bound.relayModelConfig(changed) }.isFailure)
            assertNull(changed.getChatModelOf(relay))
        }
    }

    @Test fun globalDefaultIsResolvedOnlyWhenNotPinned() {
        val defaults = settings.copy(assistants = listOf(owner.copy(chatModelId = null)), chatModelId = chosen.id)
        assertEquals(chosen.id, source.copy(config = null).relayModelConfig(defaults).chatModelId)
        assertTrue(runCatching { source.relayModelConfig(settings.copy(assistants = emptyList())) }.isFailure)
    }
}
