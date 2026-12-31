package me.rerere.rikkahub.data.model

import kotlinx.serialization.Serializable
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
    )
}

internal fun narrowDispatchTools(inherited: Set<String>?, requested: Set<String>?): Set<String>? = when {
    inherited == null -> requested?.toSet()
    requested == null -> inherited.toSet()
    else -> inherited.intersect(requested)
}

// A proposal is not an authorization. Keep it out of Settings and conversation backups.
internal data class ModelProposal(val id: Uuid, val route: String, val description: String)

internal fun Settings.proposeModel(chat: Conversation, selected: Uuid?): ModelProposal? {
    val config = chat.config
    val id = selected ?: getChatModelOf(chat)?.id ?: return null
    val route = modelRouteFor(id) ?: return null
    if (config == null && getChatModelOf(chat)?.id == id ||
        config?.chatModelId == id && config.modelRoute == route) return null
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
    return ModelProposal(id, route, label(prior, old) + "\n→ " + label(id, route))
}

internal fun Settings.confirmedModel(chat: Conversation, choice: ModelProposal): Conversation {
    require(proposeModel(chat, choice.id) == choice && assistants.singleOrNull { it.id == chat.assistantId } != null)
    val bound = if (chat.config == null) chat.bindConfig(this) else chat
    val config = checkNotNull(bound.config)
    val next = config.copy(chatModelId = choice.id, modelRoute = choice.route,
        builtInSearch = if (config.chatModelId == choice.id) config.builtInSearch
            else findModelById(choice.id)?.tools?.contains(BuiltInTools.Search) == true)
    return bound.copy(config = next)
}
