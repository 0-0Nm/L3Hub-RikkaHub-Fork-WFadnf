package me.rerere.rikkahub.data.model

import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.provider.BuiltInTools
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.rikkahub.data.ai.mcp.McpServerConfig
import me.rerere.rikkahub.data.datastore.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class ConversationConfigTest {
    private val modelA = Model(modelId = "model-a", displayName = "Model A", tools = setOf(BuiltInTools.Search))
    private val modelB = Model(modelId = "model-b", displayName = "Model B")
    private val mcpServer = Uuid.random()
    private val workspace = Uuid.random()
    private val injection = Uuid.random()
    private val lorebook = Uuid.random()

    private val assistant = Assistant(
        chatModelId = modelA.id,
        reasoningLevel = ReasoningLevel.HIGH,
        enableWebSearch = true,
        mcpServers = setOf(mcpServer),
        workspaceId = workspace,
        enabledSkills = setOf("skill"),
        modeInjectionIds = setOf(injection),
        lorebookIds = setOf(lorebook),
    )

    private fun settings(assistant: Assistant = this.assistant) = Settings(
        assistantId = assistant.id,
        assistants = listOf(assistant),
        chatModelId = modelB.id,
        providers = listOf(ProviderSetting.OpenAI(models = listOf(modelA, modelB))),
        mcpServers = listOf(McpServerConfig.StreamableHTTPServer(id = mcpServer)),
        modeInjections = listOf(PromptInjection.ModeInjection(id = injection)),
        lorebooks = listOf(Lorebook(id = lorebook)),
    )

    private fun conversation(assistant: Assistant = this.assistant) = Conversation(
        assistantId = assistant.id,
        messageNodes = emptyList(),
    )

    @Test
    fun `unstarted conversation follows the assistant`() {
        val conversation = conversation()

        assertSame(assistant, settings().getAssistantOf(conversation))
        assertEquals(modelA, settings().getChatModelOf(conversation))
    }

    @Test
    fun `binding snapshots the assistant configuration`() {
        val initial = settings()
        val bound = conversation().bindConfig(initial)

        assertEquals(
            ConversationConfig(
                chatModelId = modelA.id,
                modelRoute = initial.modelRouteFor(modelA.id),
                reasoningLevel = ReasoningLevel.HIGH,
                enableWebSearch = true,
                builtInSearch = true,
                mcpServers = setOf(mcpServer),
                workspaceId = workspace,
                enabledSkills = setOf("skill"),
            ),
            bound.config,
        )
        assertEquals(setOf(injection), bound.modeInjectionIds)
        assertEquals(setOf(lorebook), bound.lorebookIds)
        assertSame(bound, bound.bindConfig(settings(assistant.copy(reasoningLevel = ReasoningLevel.OFF))))
    }

    @Test
    fun `binding resolves the global default model`() {
        val assistant = assistant.copy(chatModelId = null)

        val bound = conversation(assistant).bindConfig(settings(assistant))

        assertEquals(modelB.id, bound.config?.chatModelId)
        assertEquals(false, bound.config?.builtInSearch)
    }

    @Test
    fun `bound conversation ignores later assistant changes`() {
        val bound = conversation().bindConfig(settings())
        val changed = assistant.copy(
            chatModelId = modelB.id,
            reasoningLevel = ReasoningLevel.OFF,
            enableWebSearch = false,
            mcpServers = emptySet(),
            workspaceId = null,
            enabledSkills = emptySet(),
            modeInjectionIds = emptySet(),
            lorebookIds = emptySet(),
            systemPrompt = "changed",
        )

        val resolved = settings(changed).getAssistantOf(bound)

        assertEquals(assistant.copy(systemPrompt = "changed"), resolved)
        assertEquals(modelA, settings(changed).getChatModelOf(bound))
    }

    @Test
    fun `bound built-in search overrides the model switch`() {
        val bound = conversation().bindConfig(settings())
        val disabled = bound.copy(config = bound.config?.copy(builtInSearch = false))
        val withoutModelSearch = settings().copy(
            providers = listOf(ProviderSetting.OpenAI(models = listOf(modelA.copy(tools = emptySet()), modelB))),
        )

        assertFalse(BuiltInTools.Search in settings().getChatModelOf(disabled)!!.tools)
        assertTrue(BuiltInTools.Search in withoutModelSearch.getChatModelOf(bound)!!.tools)
    }

    @Test
    fun `bound conversation falls back to the assistant model when its model is removed`() {
        val bound = conversation().bindConfig(settings())
        val withoutModelA = settings(assistant.copy(chatModelId = null)).copy(
            providers = listOf(ProviderSetting.OpenAI(models = listOf(modelB))),
        )

        assertEquals(modelB.id, withoutModelA.getChatModelOf(bound)?.id)
        // 会话上固定的内置搜索开关属于被删掉的模型，不能套到退回的模型上
        assertEquals(modelB, withoutModelA.getChatModelOf(bound))
    }

    @Test
    fun `binding again pins the assistant model once the pinned model is removed`() {
        val bound = conversation().bindConfig(settings())
        val withoutModelA = settings(assistant.copy(chatModelId = null)).copy(
            providers = listOf(ProviderSetting.OpenAI(models = listOf(modelB))),
        )

        val rebound = bound.bindConfig(withoutModelA)

        assertEquals(bound.config?.copy(chatModelId = modelB.id, builtInSearch = false, modelRoute = UNVERIFIED_ROUTE), rebound.config)
        assertEquals(bound.modeInjectionIds, rebound.modeInjectionIds)
        assertSame(rebound, rebound.bindConfig(withoutModelA))
    }

    @Test
    fun `bound conversation drops references to removed items`() {
        val bound = conversation().bindConfig(settings())
        val emptied = settings().copy(mcpServers = emptyList(), modeInjections = emptyList(), lorebooks = emptyList())

        val resolved = emptied.getAssistantOf(bound)

        assertEquals(emptySet<Uuid>(), resolved.mcpServers)
        assertEquals(emptySet<Uuid>(), resolved.modeInjectionIds)
        assertEquals(emptySet<Uuid>(), resolved.lorebookIds)
    }

    @Test
    fun `chat page update goes to the assistant before the conversation starts`() {
        val conversation = conversation()
        val updated = assistant.copy(reasoningLevel = ReasoningLevel.LOW)

        assertSame(conversation, conversation.withAssistantUpdate(updated, settings()))
        assertSame(updated, updated.withoutConversationFields(conversation, assistant))
    }

    @Test
    fun `chat page update stays on the started conversation`() {
        val bound = conversation().bindConfig(settings())
        val newInjection = Uuid.random()
        val updated = settings().getAssistantOf(bound).copy(
            reasoningLevel = ReasoningLevel.LOW,
            modeInjectionIds = setOf(newInjection),
            quickMessageIds = setOf(Uuid.random()),
        )

        val conversation = bound.withAssistantUpdate(updated, settings())
        val stored = updated.withoutConversationFields(bound, assistant)

        assertEquals(ReasoningLevel.LOW, conversation.config?.reasoningLevel)
        assertEquals(setOf(newInjection), conversation.modeInjectionIds)
        // 不随会话固定的字段仍然写回助手
        assertEquals(assistant.copy(quickMessageIds = updated.quickMessageIds), stored)
    }

    @Test
    fun `switching model follows the new model's built-in search`() {
        val bound = conversation().bindConfig(settings())
        val updated = settings().getAssistantOf(bound).copy(chatModelId = modelB.id)

        val conversation = bound.withAssistantUpdate(updated, settings())

        assertEquals(modelB.id, conversation.config?.chatModelId)
        assertEquals(false, conversation.config?.builtInSearch)
    }

    @Test
    fun `switching workspace resets the working directory`() {
        val bound = conversation().bindConfig(settings()).copy(workspaceCwd = "/workspace/project")
        val assistantView = settings().getAssistantOf(bound)

        val sameWorkspace = bound.withAssistantUpdate(assistantView.copy(reasoningLevel = ReasoningLevel.LOW), settings())
        val otherWorkspace = bound.withAssistantUpdate(assistantView.copy(workspaceId = Uuid.random()), settings())

        assertEquals("/workspace/project", sameWorkspace.workspaceCwd)
        assertNull(otherWorkspace.workspaceCwd)
    }

    @Test
    fun `conversation bound before per-conversation config keeps its own injections`() {
        val conversationInjection = Uuid.random()
        val conversation = conversation().copy(modeInjectionIds = setOf(conversationInjection))

        val bound = conversation.bindConfig(settings())

        // 会话自己绑定过的保留，没绑定过的继承助手
        assertEquals(setOf(conversationInjection), bound.modeInjectionIds)
        assertEquals(setOf(lorebook), bound.lorebookIds)
    }
    @Test fun `switch preserves limits and never mutates defaults or asks twice`() {
        val s = settings()
        val draft = conversation()
        val chat = draft.bindConfig(s).let { it.copy(config = it.config!!.copy(dispatchToolLimit = emptySet())) }
        val change = checkNotNull(s.proposeModel(chat, modelB.id))
        assertTrue(change.description.contains("model-a") && change.description.contains("model-b"))
        val accepted = s.confirmedModel(chat, change)
        assertNull(s.proposeModel(accepted, modelB.id))
        assertEquals(emptySet<String>(), accepted.config?.dispatchToolLimit)
        assertEquals(modelA.id, s.getChatModelOf(draft)?.id)
        assertTrue(runCatching { s.confirmedModel(accepted, change) }.isFailure)
        assertEquals(modelB.id, s.confirmedModel(draft, change).config?.chatModelId)
    }

    @Test fun `same UUID on another provider requires review and stale choice fails`() {
        val first = settings()
        val chat = conversation().bindConfig(first)
        val changed = settings()
        val review = checkNotNull(changed.proposeModel(chat, null))
        assertTrue(runCatching { first.confirmedModel(chat, review) }.isFailure)
        assertNull(changed.proposeModel(changed.confirmedModel(chat, review), null))
    }

    @Test fun `dispatch compares reachable identities not all assistant preferences`() {
        val child = Assistant(isSubAgent = true)
        val unrelated = Assistant(isSubAgent = true)
        val owner = Assistant(allowedSubAgentIds = setOf(child.id))
        val base = settings().copy(assistants = listOf(owner, child, unrelated))
        fun failure(live: Settings) = me.rerere.rikkahub.service.approvalSettingsFailure(base, live, owner, "dispatch_sub_agent")
        assertNull(failure(base.copy(assistants = listOf(owner, child.copy(backgroundOpacity = .5f),
            unrelated.copy(chatModelId = modelB.id)), displaySetting = base.displaySetting.copy(showModelIcon = false))))
        assertEquals("派发权限变化", failure(base.copy(assistants = listOf(owner, unrelated))))
        assertEquals("助手权限变化", failure(base.copy(assistants = listOf(owner.copy(planMode = true), child))))
        assertEquals("助手身份失效", failure(base.copy(assistants = listOf(child))))
    }

    @Test fun mergedReviewUsesEffectiveInputsAndRejectsStalePrompt() {
        val s = settings(assistant.copy(allowConversationSystemPrompt = true))
        val initial = s.seedRequest(conversation().bindConfig(s))
        val chat = initial.copy(customSystemPrompt = "private-A", config = initial.config!!.copy(
            reasoningLevel = ReasoningLevel.OFF, enabledSkills = setOf("private-B")))
        val live = s.copy(modeInjections = listOf(s.modeInjections.single().copy(content = "private-C")),
            lorebooks = listOf(s.lorebooks.single().copy(name = "private-D")))
        val proposal = checkNotNull(live.proposeModel(chat, modelB.id))
        for (name in listOf("推理", "系统提示", "模式", "世界书", "技能", "搜索", "model-b"))
            assertTrue(proposal.description.contains(name))
        assertFalse(proposal.description.contains("private-"))
        assertFalse(proposal.snapshot.toString().contains("private-"))
        assertTrue(runCatching { live.confirmedModel(chat.copy(customSystemPrompt = "changed"), proposal) }.isFailure)
        val next = live.confirmedModel(chat, proposal)
        assertNull(live.requestFailure(next))
        assertNull(live.proposeModel(next, null))
        assertTrue(live.requestFailure(chat) != null)
        assertEquals(initial.config?.mcpServers, next.config?.mcpServers)
    }

    @Test fun legacyAndForkRequireIndependentReview() {
        val s = settings()
        val legacy = conversation().bindConfig(s)
        assertTrue(s.requestFailure(legacy) != null)
        val node = MessageNode(messages = listOf(me.rerere.ai.ui.UIMessage.user("a"), me.rerere.ai.ui.UIMessage.user("b")))
        val first = legacy.copy(messageNodes = listOf(node))
        val verified = s.confirmedModel(first, checkNotNull(s.proposeModel(first, null)))
        val other = verified.copy(messageNodes = listOf(node.copy(selectIndex = 1)))
        assertTrue(s.requestFailure(other) != null)
        val saved = s.confirmedModel(other, checkNotNull(s.proposeModel(other, null)))
        val encoded = kotlinx.serialization.json.Json.encodeToString(ConversationConfig.serializer(), saved.config!!)
        val restored = saved.copy(config = kotlinx.serialization.json.Json.decodeFromString(ConversationConfig.serializer(), encoded))
        assertNull(s.requestFailure(restored))
        assertNull(s.requestFailure(restored.copy(messageNodes = first.messageNodes)))
        assertTrue(s.requestFailure(saved.copy(id = Uuid.random())) != null)
        assertTrue(s.copy(assistants = emptyList()).requestFailure(saved) != null)
        assertTrue(s.requestFailure(saved.copy(config = saved.config!!.copy(modelRoute = UNVERIFIED_ROUTE))) != null)
    }

    @Test fun pinnedDefaultsAndInactiveSearchAreNotRevocation() {
        val s = settings()
        val chat = s.seedRequest(conversation().bindConfig(s))
        fun failure(next: Settings, name: String = "todo_write") = me.rerere.rikkahub.service.approvalSettingsFailure(
            s, next, s.getAssistantOf(chat), name, bound = chat)
        val drift = s.copy(chatModelId = Uuid.random(), assistants = listOf(assistant.copy(reasoningLevel = ReasoningLevel.OFF)),
            searchCommonOptions = s.searchCommonOptions.copy(resultSize = 42),
            lorebooks = s.lorebooks + Lorebook())
        assertNull(failure(drift))
        assertNull(drift.requestFailure(chat.copy(customSystemPrompt = "ignored")))
        assertTrue(failure(drift, "dispatch_sub_agent") != null)
        assertTrue(failure(drift, "unknown") != null)
        assertTrue(failure(s.copy(developerMode = !s.developerMode)) != null)
        assertTrue(failure(s.copy(mcpServers = emptyList())) != null)
        assertTrue(failure(s.copy(assistants = listOf(assistant.copy(planMode = true)))) != null)
        val external = s.confirmedModel(chat, checkNotNull(s.proposeModel(chat, modelB.id)))
        assertTrue(drift.requestFailure(external) != null)
        assertTrue(drift.proposeModel(external, null)!!.description.contains("搜索"))
    }
}
