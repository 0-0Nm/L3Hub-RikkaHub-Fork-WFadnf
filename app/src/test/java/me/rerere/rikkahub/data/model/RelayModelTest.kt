package me.rerere.rikkahub.data.model

import me.rerere.ai.core.ReasoningLevel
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

    @Test fun allEntriesFreezeReasoningAndFilterModesWithoutFallingBackOnEmpty() {
        val mode = PromptInjection.ModeInjection(content = "private-mode")
        val off = mode.copy(id = Uuid.random(), enabled = false)
        val dup = mode.copy(id = Uuid.random())
        val defaults = settings.copy(modeInjections = listOf(mode, off, dup, dup), assistants = listOf(
            owner.copy(modeInjectionIds = setOf(mode.id), reasoningLevel = ReasoningLevel.LOW)))
        val chat = source.copy(customSystemPrompt = "private-prompt", config = source.config!!.copy(
            reasoningLevel = ReasoningLevel.OFF, dispatchToolLimit = emptySet()),
            modeInjectionIds = setOf(mode.id, off.id, dup.id, Uuid.random()))
        for (entry in RelayEntry.entries) {
            val selected = chat.relaySelection(defaults, entry) { emptyList() }
            val target = selected.applyTo(chat.relayTarget(false))
            assertEquals(ReasoningLevel.OFF, defaults.getAssistantOf(target).reasoningLevel)
            assertEquals(setOf(mode.id), target.modeInjectionIds)
            assertEquals(3, selected.skippedModes)
            assertNull(target.customSystemPrompt)
            assertTrue(!selected.config.enableWebSearch && !selected.config.builtInSearch)
            assertTrue(defaults.getAssistantOf(target).allWorkspaceIds.isEmpty())
            assertEquals(emptySet<String>(), selected.config.dispatchToolLimit)
            assertTrue("重置" in selected.preview() && "private" !in selected.preview())
            val closed = chat.copy(modeInjectionIds = emptySet()).relaySelection(defaults, entry) { emptyList() }
            assertTrue(closed.modes.isEmpty())
            val legacy = source.copy(config = null).relaySelection(defaults, entry) { emptyList() }
            assertEquals(setOf(mode.id), legacy.modes)
            assertEquals(ReasoningLevel.LOW, legacy.config.reasoningLevel)
            if (entry != RelayEntry.Preview) assertEquals(selected,
                chat.relaySelection(defaults, entry, RelayChoices(true, true, true)) { emptyList() })
        }
    }

    @Test fun promptAndSearchAreSeparateOnceOnlyIntersections() {
        val flags = listOf(false, true)
        for (web in flags) for (builtin in flags) for (w in flags) for (b in flags) {
            val chat = source.copy(config = source.config!!.copy(enableWebSearch = web, builtInSearch = builtin))
            val selected = chat.relaySelection(settings, RelayEntry.Preview, RelayChoices(web = w, builtin = b)) { emptyList() }
            val target = selected.applyTo(chat.relayTarget(false))
            assertEquals(web && w, settings.getAssistantOf(target).enableWebSearch)
            assertEquals(builtin && b, BuiltInTools.Search in settings.getChatModelOf(target)!!.tools)
        }
        for (body in listOf(null, "", "   ", " private-prompt ")) {
            val chat = source.copy(customSystemPrompt = body)
            val selected = chat.relaySelection(settings, options = RelayChoices(prompt = true)) { emptyList() }
            val target = selected.applyTo(chat.relayTarget(false))
            assertEquals(body?.takeIf { it.isNotBlank() }, target.customSystemPrompt)
            assertNull(chat.relaySelection(settings) { emptyList() }.applyTo(chat.relayTarget(false)).customSystemPrompt)
            assertTrue("private" !in selected.toString() + selected.receipt(emptyList(), false, target))
        }
    }

    @Test fun driftAndDisconnectedRetryCompareIdentitiesNotCounts() {
        val one = PromptInjection.ModeInjection()
        val two = PromptInjection.ModeInjection()
        val book = Lorebook()
        val server = me.rerere.rikkahub.data.ai.mcp.McpServerConfig.StreamableHTTPServer()
        val env = settings.copy(modeInjections = listOf(one, two), lorebooks = listOf(book), mcpServers = listOf(server))
        val chat = source.copy(modeInjectionIds = setOf(one.id), customSystemPrompt = "private-one",
            lorebookIds = setOf(book.id), config = source.config!!.copy(mcpServers = setOf(server.id)))
        fun resolve(c: Conversation) = c.relaySelection(env, options = RelayChoices(true, true, true)) { listOf("private") }
        val selected = resolve(chat)
        val row = selected.applyTo(chat.relayTarget(false))
        val changed = chat.copy(modeInjectionIds = setOf(two.id), customSystemPrompt = "private-two")
        assertEquals(setOf("模式", "自定义提示"), selected.changes(resolve(changed), changed).toSet())
        assertTrue(selected.changes(resolve(chat), chat).isEmpty())
        val altered = row.copy(modeInjectionIds = setOf(two.id), lorebookIds = setOf(Uuid.random()),
            customSystemPrompt = "private-two", config = selected.config.copy(enabledSkills = setOf("other"),
                mcpServers = setOf(Uuid.random()), reasoningLevel = ReasoningLevel.LOW,
                builtInSearch = false, enableWebSearch = false, dispatchToolLimit = emptySet()))
        val fields = setOf("模式", "世界书", "技能", "MCP", "推理", "联网", "内置搜索", "派发限制", "自定义提示")
        assertEquals(fields, selected.differences(altered).toSet())
        val receipt = selected.receipt(emptyList(), false, altered)
        assertTrue(fields.all { it in receipt } && "private" !in receipt)
        for (published in listOf(false, true)) {
            assertEquals(RelayRetry.Reuse, selected.retry(emptyList(), false, row, published))
            assertEquals(RelayRetry.Review, selected.retry(emptyList(), false, altered, published))
            assertEquals(RelayRetry.Review, selected.retry(listOf(TodoItem("x")), true, row, published))
        }
        assertEquals(RelayRetry.Deleted, selected.retry(emptyList(), false, null, true))
        assertEquals(RelayRetry.Insert, selected.retry(emptyList(), false, null, false))
    }
}
