package me.rerere.rikkahub.data.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.rerere.rikkahub.data.ai.tools.activeSearchOptions
import me.rerere.rikkahub.data.ai.tools.shouldUseExternalWebSearch
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.provider.BuiltInTools
import me.rerere.ai.provider.Model
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.getAssistantById
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import kotlin.uuid.Uuid

/**
 * 会话开始后固定在会话上的配置。
 *
 * 新会话没有这份配置，聊天页里的切换直接改助手；会话落库时从助手拍一份快照，
 * 之后的切换只影响当前会话，别处的改动不会打乱它的上下文和缓存。
 * 模式注入和 Lorebook 同样随会话固定，沿用 [Conversation.modeInjectionIds] 与 [Conversation.lorebookIds]。
 */
@Serializable
data class ConversationConfig(
    val chatModelId: Uuid? = null,
    val reasoningLevel: ReasoningLevel = ReasoningLevel.AUTO,
    val enableWebSearch: Boolean = false,
    val builtInSearch: Boolean = false, // 模型内置搜索，覆盖模型自身的开关
    val mcpServers: Set<Uuid> = emptySet(),
    val workspaceId: Uuid? = null,
    val workspaceIds: Set<Uuid> = emptySet(),
    val enabledSkills: Set<String> = emptySet(),
    // Runtime steering is stored in this existing JSON column; defaults keep old backups readable.
    // Legacy single-card mirror for older readers; canonical multi-card order is below.
    val liveGuidance: LiveGuidance? = null,
    val liveGuidances: List<LiveGuidance> = emptyList(),
    // Run-finished steering history: metadata only, never a message node or a user turn.
    val liveGuidanceArchive: List<ArchivedLiveGuidance> = emptyList(),
    // Route identity only, never credentials. Null denotes a legacy snapshot.
    val modelRoute: String? = null,
    val relayIsolated: Boolean = false,
    // Null means no extra restriction. Empty means no Studio tools, including nested dispatch.
    val dispatchToolLimit: Set<String>? = null,
    // Branch-local request preferences only; never grants or raw prompt text.
    val requestBaselines: Map<String, Map<String, String>> = emptyMap(),
)

/** Ordered active entries, including a legacy singleton that predates the multi-card field. */
fun ConversationConfig.liveGuidanceEntries(): List<LiveGuidance> {
    val legacy = liveGuidance
    return if (legacy != null && liveGuidances.none { it.id == legacy.id }) {
        listOf(legacy) + liveGuidances
    } else {
        liveGuidances
    }
}

/** Canonical writer for active-card mutations; IDs are unique and order is stable. */
fun ConversationConfig.withLiveGuidanceEntries(
    entries: List<LiveGuidance>,
): ConversationConfig {
    val ordered = entries.distinctBy { it.id }
    return copy(liveGuidance = ordered.firstOrNull(), liveGuidances = ordered)
}

// 内置搜索是模型的开关，不在助手上，由调用方另行填入
private fun Assistant.toConversationConfig() = ConversationConfig(
    chatModelId = chatModelId,
    reasoningLevel = reasoningLevel,
    enableWebSearch = enableWebSearch,
    mcpServers = mcpServers,
    workspaceId = workspaceId,
    workspaceIds = workspaceIds,
    enabledSkills = enabledSkills,
)

private fun Assistant.withConversationConfig(config: ConversationConfig) = copy(
    chatModelId = config.chatModelId,
    reasoningLevel = config.reasoningLevel,
    enableWebSearch = config.enableWebSearch,
    mcpServers = config.mcpServers,
    workspaceId = config.workspaceId,
    // 旧会话没有保存多工作区集合，沿用助手当前的绑定，升级后无需重新开会话
    workspaceIds = if (config.relayIsolated) config.workspaceIds else config.workspaceIds.ifEmpty { this.workspaceIds },
    enabledSkills = config.enabledSkills,
)

/** 会话视角下的助手：会话开始后，会话持有的字段覆盖助手自身的值。 */
fun Assistant.withConversation(conversation: Conversation): Assistant {
    val config = conversation.config ?: return this
    return withConversationConfig(config).copy(
        modeInjectionIds = conversation.modeInjectionIds,
        lorebookIds = conversation.lorebookIds,
    )
}

/** 聊天页改动助手后留在会话上的部分，[updated] 是会话视角下改动后的助手。 */
fun Conversation.withAssistantUpdate(
    updated: Assistant,
    settings: Settings,
    explicitModelSelection: Boolean = false,
): Conversation {
    val previous = settings.getAssistantOf(this)
    val config = config
    val conversation = if (config == null) {
        this
    } else {
        copy(
            config = updated.toConversationConfig().copy(
                requestBaselines = config.requestBaselines,
                relayIsolated = config.relayIsolated,
                dispatchToolLimit = config.dispatchToolLimit,
                modelRoute = if (!explicitModelSelection && updated.chatModelId == config.chatModelId) {
                    config.modelRoute
                } else {
                    settings.modelRouteFor(updated.chatModelId) ?: UNVERIFIED_ROUTE
                },
                liveGuidance = config.liveGuidance,
                liveGuidances = config.liveGuidances,
                liveGuidanceArchive = config.liveGuidanceArchive,
                builtInSearch = if (updated.chatModelId == config.chatModelId) {
                    config.builtInSearch
                } else {
                    // 内置搜索是模型自身的能力，换模型后跟随新模型的开关
                    settings.findModelById(updated.chatModelId)?.tools?.contains(BuiltInTools.Search) == true
                }
            ),
            modeInjectionIds = updated.modeInjectionIds,
            lorebookIds = updated.lorebookIds,
        )
    }
    // 工作目录属于原来的工作区，解绑或换工作区后失效
    val boundIds = updated.allWorkspaceIds.map { it.toString() }.toSet()
    val merged = conversation.copy(
        workspaceCwd = if (updated.workspaceId != previous.workspaceId) null else conversation.workspaceCwd,
        workspaceCwds = conversation.workspaceCwds.filterKeys { it in boundIds },
    )
    // 没有实际变化时保留原实例，界面按引用判断是否需要重组
    return if (merged == this) this else merged
}

/** 聊天页改动助手后写回助手设置的部分：会话持有的字段保持 [stored] 的原值。 */
fun Assistant.withoutConversationFields(conversation: Conversation, stored: Assistant): Assistant =
    if (conversation.config == null) {
        this
    } else {
        withConversationConfig(stored.toConversationConfig().copy(relayIsolated = conversation.config.relayIsolated)).copy(
            modeInjectionIds = stored.modeInjectionIds,
            lorebookIds = stored.lorebookIds,
        )
    }

/** 会话所属助手自身的设置，不含会话上固定的配置；助手被删除后退回当前助手。 */
fun Settings.getStoredAssistantOf(conversation: Conversation): Assistant =
    getAssistantById(conversation.assistantId) ?: getCurrentAssistant()

/** 会话所属的助手（会话视角）。 */
fun Settings.getAssistantOf(conversation: Conversation): Assistant {
    val assistant = getStoredAssistantOf(conversation).withConversation(conversation)
    if (conversation.config == null) return assistant
    // 助手自身的失效引用在读取设置时已清理，会话上固定的这份在这里滤掉
    return assistant.copy(
        mcpServers = assistant.mcpServers.filterTo(mutableSetOf()) { id -> mcpServers.any { it.id == id } },
        modeInjectionIds = assistant.modeInjectionIds
            .filterTo(mutableSetOf()) { id -> modeInjections.any { it.id == id } },
        lorebookIds = assistant.lorebookIds.filterTo(mutableSetOf()) { id -> lorebooks.any { it.id == id } },
    )
}

/** 会话使用的聊天模型；会话开始后内置搜索以会话上固定的开关为准。 */
fun Settings.getChatModelOf(conversation: Conversation): Model? {
    val assistantModel = findModelById(getStoredAssistantOf(conversation).chatModelId ?: chatModelId)
    val config = conversation.config ?: return assistantModel
    if (config.relayIsolated && (getAssistantById(conversation.assistantId) == null ||
            config.modelRoute == null || config.modelRoute != modelRouteFor(config.chatModelId))
    ) return null
    // 固定的模型被删除后退回助手当前的模型，内置搜索也跟随该模型自身的开关
    val model = findModelById(config.chatModelId) ?: return assistantModel
    return model.copy(
        tools = if (config.builtInSearch) model.tools + BuiltInTools.Search else model.tools - BuiltInTools.Search
    )
}

/**
 * 把助手当前的配置固定到会话上。已经固定过的会话原样返回，
 * 只有固定的模型被删除时才改为固定助手当前的模型，之后不再跟着助手变。
 */
fun Conversation.bindConfig(settings: Settings): Conversation {
    val model = settings.getChatModelOf(this)
    val builtInSearch = model != null && BuiltInTools.Search in model.tools
    val config = config
    if (config != null) {
        if (model == null || model.id == config.chatModelId) return this
        // Ordinary chats retain their legacy fallback, but it is not an explicit relay selection.
        return copy(config = config.copy(
            chatModelId = model.id,
            builtInSearch = builtInSearch,
            modelRoute = UNVERIFIED_ROUTE,
        ))
    }
    val assistant = settings.getAssistantOf(this)
    return copy(
        config = assistant.toConversationConfig().copy(
            chatModelId = model?.id,
            builtInSearch = builtInSearch,
            modelRoute = settings.modelRouteFor(model?.id) ?: UNVERIFIED_ROUTE,
        ),
        // 旧版本允许会话单独绑定注入，这类会话保留自己的绑定
        modeInjectionIds = modeInjectionIds.ifEmpty { assistant.modeInjectionIds },
        lorebookIds = lorebookIds.ifEmpty { assistant.lorebookIds },
    ).let { if (newConversation) settings.seedRequest(it) else it }
}

internal fun narrowDispatchTools(inherited: Set<String>?, requested: Set<String>?): Set<String>? = when {
    inherited == null -> requested?.toSet()
    requested == null -> inherited.toSet()
    else -> inherited.intersect(requested)
}

// A proposal is not an authorization. Keep it out of Settings and conversation backups.
internal data class ModelProposal(val id: Uuid, val route: String, val description: String,
    val branch: String, val snapshot: Map<String, String>, val previous: Map<String, String>?)

private fun fingerprint(text: String) = java.security.MessageDigest.getInstance("SHA-256")
    .digest(text.encodeToByteArray()).joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }

// Appending a turn is not a fork. Changing a selected variant is.
internal fun Conversation.requestBranch() = fingerprint(buildString {
    append("488:$id:$assistantId:$parentConversationId")
    for (node in messageNodes) if (node.messages.size > 1) append(":${node.id}:${node.currentMessage.id}")
})

internal fun Assistant.requestPrompt(custom: String?): String =
    if (allowConversationSystemPrompt && !custom.isNullOrBlank()) custom else systemPrompt

internal fun Settings.activeModesFor(a: Assistant) = modeInjections.filter { it.enabled && it.id in a.modeInjectionIds }
internal fun Settings.activeBooksFor(a: Assistant) = lorebooks.filter { it.enabled && it.id in a.lorebookIds }

private fun Settings.requestSnapshot(chat: Conversation): Map<String, String> {
    val a = getAssistantOf(chat)
    val model = checkNotNull(getChatModelOf(chat))
    val source = if (a.allowConversationSystemPrompt && !chat.customSystemPrompt.isNullOrBlank()) "会话" else "助手"
    val modes = activeModesFor(a)
    val books = activeBooksFor(a)
    return linkedMapOf(
        "模型路由" to checkNotNull(chat.config?.modelRoute),
        "会话推理" to a.reasoningLevel.name,
        "系统提示" to "$source:${fingerprint(a.requestPrompt(chat.customSystemPrompt))}",
        "助手模板" to fingerprint(a.messageTemplate),
        "模式" to "${modes.size}:${fingerprint(Json.encodeToString(modes))}",
        "世界书" to "${books.size}:${fingerprint(Json.encodeToString(books))}",
        "技能选择" to "${a.enabledSkills.size}:${fingerprint(Json.encodeToString(a.enabledSkills.sorted()))}",
        "搜索" to when {
            BuiltInTools.Search in model.tools -> "模型内置"
            shouldUseExternalWebSearch(a, model) -> {
                val engines = activeSearchOptions()
                "外部×${engines.size}:" + fingerprint(Json.encodeToString(engines) + ":" + Json.encodeToString(searchCommonOptions))
            }
            else -> "关闭"
        },
        "助手采样与输出" to fingerprint("${a.temperature}:${a.topP}:${a.topK}:${a.maxTokens}:${a.streamOutput}:${a.contextMessageLimit}"),
    )
}

private fun Conversation.recordRequest(branch: String, values: Map<String, String>): Conversation {
    val cfg = checkNotNull(config)
    // Eviction requires another review, never implicit consent.
    val retained = (cfg.requestBaselines - branch).entries.toList().takeLast(31).associate { it.toPair() }
    return copy(config = cfg.copy(requestBaselines = retained + (branch to values)))
}

internal fun Settings.seedRequest(bound: Conversation): Conversation {
    val cfg = bound.config ?: return bound
    if (cfg.modelRoute == null || cfg.modelRoute != modelRouteFor(cfg.chatModelId) ||
        assistants.count { it.id == bound.assistantId } != 1) return bound
    return bound.recordRequest(bound.requestBranch(), requestSnapshot(bound))
}

internal fun Settings.requestFailure(chat: Conversation): String? {
    if (assistants.count { it.id == chat.assistantId } != 1) return "助手身份不可核实"
    val model = getChatModelOf(chat) ?: return "模型失效，请重新选择提供商和模型"
    val route = modelRouteFor(model.id) ?: return "提供商不可核实，请重新选择模型"
    val cfg = chat.config ?: return if (chat.newConversation) null else "旧会话未绑定，请先在聊天页确认配置"
    if (cfg.chatModelId != model.id || cfg.modelRoute != route) return "模型或路由变化，请先在聊天页确认"
    if (cfg.requestBaselines[chat.requestBranch()] != requestSnapshot(chat))
        return "本分支配置变化或尚未核对，请在聊天页确认配置后发送"
    return null
}

internal fun Settings.proposeModel(chat: Conversation, selected: Uuid?): ModelProposal? {
    if (assistants.count { it.id == chat.assistantId } != 1) return null
    val config = chat.config
    val id = selected ?: getChatModelOf(chat)?.id ?: return null
    val route = modelRouteFor(id) ?: return null
    if (config == null && chat.newConversation && getChatModelOf(chat)?.id == id) return null
    val branch = chat.requestBranch()
    val previous = config?.requestBaselines?.get(branch)
    val target = targetChat(chat, id, route)
    if (getChatModelOf(target) == null) return null
    val snapshot = requestSnapshot(target)
    if (config?.chatModelId == id && config.modelRoute == route && previous == snapshot) return null
    fun label(key: Uuid?, fingerprint: String?): String {
        val provider = providers.singleOrNull { p -> p.models.any { it.id == key } }
        val model = provider?.models?.singleOrNull { it.id == key }
        fun String.safe() = filterNot { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }.take(96)
        val suffix = fingerprint?.takeIf { it.matches(Regex("[a-f0-9]{64}")) }?.take(10) ?: "未验证"
        return if (provider == null || model == null || fingerprint != modelRouteFor(key))
            "旧提供商未核实 · ${key ?: "未知模型"} · $suffix"
        else "${provider.name.safe()} · ${model.displayName.safe()} (${model.modelId.safe()}) · $suffix"
    }
    val prior = config?.chatModelId ?: getChatModelOf(chat)?.id
    val old = if (config == null) modelRouteFor(prior) else config.modelRoute
    val description = buildList {
        if (previous == null) add("本分支没有已核对的配置记录")
        add(if (id != prior || route != old) label(prior, old) + "\n→ " + label(id, route) else label(id, route))
        for ((key, value) in snapshot) {
            val before = previous?.get(key)
            if (value == before || key == "模型路由") continue
            // Never render strings from imported baseline maps.
            val priorHint = before?.substringBefore(':')?.takeIf { oldValue ->
                when (key) {
                    "会话推理" -> ReasoningLevel.entries.any { it.name == oldValue }
                    "搜索" -> oldValue in setOf("模型内置", "关闭") || oldValue.matches(Regex("外部×[0-9]{1,6}"))
                    "系统提示" -> oldValue in setOf("会话", "助手")
                    "模式", "世界书", "技能选择" -> oldValue.matches(Regex("[0-9]{1,6}"))
                    else -> false
                }
            }?.let { "$it → " }.orEmpty()
            val summary = when (key) {
                "会话推理", "搜索", "系统提示" -> value.substringBefore(':')
                "模式", "世界书", "技能选择" -> value.substringBefore(':') + " 项"
                else -> "内容隐藏"
            }
            add("$key · ${if (before == null) "当前" else "已变更"}：$priorHint$summary")
        }
    }.joinToString("\n")
    return ModelProposal(id, route, description, branch, snapshot, previous)
}

internal fun Settings.confirmedModel(chat: Conversation, choice: ModelProposal): Conversation {
    require(proposeModel(chat, choice.id) == choice && assistants.singleOrNull { it.id == chat.assistantId } != null)
    return targetChat(chat, choice.id, choice.route).recordRequest(choice.branch, choice.snapshot)
}

private fun Settings.targetChat(chat: Conversation, id: Uuid, route: String): Conversation {
    val bound = if (chat.config == null) chat.bindConfig(this) else chat
    val config = checkNotNull(bound.config)
    val next = config.copy(chatModelId = id, modelRoute = route,
        builtInSearch = if (config.chatModelId == id) config.builtInSearch
            else findModelById(id)?.tools?.contains(BuiltInTools.Search) == true)
    return bound.copy(config = next)
}
