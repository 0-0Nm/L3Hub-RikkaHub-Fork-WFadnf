package me.rerere.rikkahub.data.model

import me.rerere.ai.provider.ModelType
import me.rerere.ai.provider.ProviderSetting
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.getAssistantById
import java.security.MessageDigest
import kotlin.uuid.Uuid

internal const val UNVERIFIED_ROUTE = "unverified"

/** A UUID lookup alone can silently change provider after an import or a reorder. */
internal fun Settings.modelRouteFor(id: Uuid?): String? {
    if (id == null) return null
    val owner = providers.singleOrNull { provider -> provider.models.any { it.id == id } } ?: return null
    val model = owner.models.singleOrNull { it.id == id } ?: return null
    // findProvider would route an override outside the selected owner. Require explicit review instead.
    if (!owner.enabled || model.type != ModelType.CHAT || model.modelId.isBlank() || model.providerOverwrite != null) {
        return null
    }
    val endpoint = when (owner) {
        is ProviderSetting.OpenAI -> if (owner.useResponseApi) {
            listOf("responses", owner.baseUrl, owner.responsesPath)
        } else {
            listOf("openai", owner.baseUrl, owner.chatCompletionsPath)
        }
        is ProviderSetting.Google -> listOf("google", owner.baseUrl)
        is ProviderSetting.Claude -> listOf("claude", owner.baseUrl)
        is ProviderSetting.ChatGPT -> listOf("chatgpt")
        is ProviderSetting.Grok -> listOf("grok")
    }
    // Do not persist URLs, keys, headers or provider objects in the conversation.
    val fields = listOf(owner.id.toString(), id.toString(), model.modelId) + endpoint
    val bytes = fields.joinToString("") { "${it.length}:$it" }.encodeToByteArray()
    return MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
        (it.toInt() and 255).toString(16).padStart(2, '0')
    }
}

internal fun Conversation.relayModelConfig(settings: Settings): ConversationConfig {
    val assistant = checkNotNull(settings.getAssistantById(assistantId)) { "来源助手已失效" }
    val selected = config?.chatModelId ?: assistant.chatModelId ?: settings.chatModelId
    val route = checkNotNull(settings.modelRouteFor(selected)) {
        "接力模型不可用、存在提供商覆盖或归属不唯一，请重新选择模型"
    }
    check((config?.modelRoute == null || config.modelRoute == route) && settings.getChatModelOf(this)?.id == selected) {
        "模型或提供商已变化，请重新选择模型后再接力"
    }
    // A bound empty selection is intentional. Never inherit server objects or grants.
    val servers = (config?.mcpServers ?: assistant.mcpServers).filterTo(linkedSetOf()) { id ->
        settings.mcpServers.singleOrNull { it.id == id }?.commonOptions?.enable == true
    }
    return ConversationConfig(
        chatModelId = selected, modelRoute = route, relayIsolated = true,
        mcpServers = servers, dispatchToolLimit = config?.dispatchToolLimit?.toSet(),
    )
}

internal data class RelayChoices(val prompt: Boolean = false, val web: Boolean = false, val builtin: Boolean = false)

// A failed lookup never reaches this decision. A published or conflicting row must never be replaced.
internal enum class RelayRetry { Insert, Reuse, Review, Deleted }

// Extension bodies are resolved at request time; only a manually opted-in chat prompt is copied.
internal data class RelaySelection(
    val config: ConversationConfig,
    val books: Set<Uuid>,
    val skippedBooks: Int,
    val skippedSkills: Int,
    val skippedServers: Int = 0,
    val modes: Set<Uuid> = emptySet(),
    val skippedModes: Int = 0,
    val choices: RelayChoices = RelayChoices(),
    private val prompt: String? = null,
    val available: RelayChoices = RelayChoices(),
    val owner: Uuid? = null,
) {
    fun applyTo(target: Conversation) = target.copy(config = config, lorebookIds = books,
        modeInjectionIds = modes, customSystemPrompt = prompt)

    override fun toString() = preview()

    fun preview(): String {
        fun state(on: Boolean) = if (on) "沿用" else "重置"
        fun refs(n: Int, skipped: Int) = (if (n == 0) "全关" else "$n") +
            (if (skipped == 0) "" else "（不可用 $skipped）")
        return "MCP ${refs(config.mcpServers.size, skippedServers)} · ${summary()}" +
            " · 推理 ${config.reasoningLevel.name} · 模式 ${refs(modes.size, skippedModes)}" +
            " · 自定义提示${state(prompt != null)} · 联网${state(config.enableWebSearch)} · 内置搜索${state(config.builtInSearch)}"
    }

    // One comparison for refreshed selection, retry and Room readback. Labels only, never values.
    fun differences(stored: Conversation): List<String> = buildList {
        val actual = stored.config
        if (owner != null && owner != stored.assistantId) add("助手")
        if (stored.parentConversationId != null || stored.subAgentTask != null) add("子任务")
        if (actual == null) add("配置缺失") else {
            if (!actual.relayIsolated) add("隔离")
            if (actual.chatModelId != config.chatModelId) add("模型")
            if (actual.modelRoute != config.modelRoute) add("路由")
            if (actual.dispatchToolLimit != config.dispatchToolLimit) add("派发限制")
            if (actual.reasoningLevel != config.reasoningLevel) add("推理")
            if (actual.mcpServers != config.mcpServers) add("MCP")
            if (actual.enabledSkills != config.enabledSkills) add("技能")
            if (actual.enableWebSearch != config.enableWebSearch) add("联网")
            if (actual.builtInSearch != config.builtInSearch) add("内置搜索")
            if (actual.liveGuidance != null || actual.liveGuidances.isNotEmpty() || actual.liveGuidanceArchive.isNotEmpty()) add("引导")
        }
        if (actual?.workspaceId != null || !actual?.workspaceIds.isNullOrEmpty() ||
            stored.workspaceCwd != null || stored.workspaceCwds.isNotEmpty()) add("工作区")
        if (stored.lorebookIds != books) add("世界书")
        if (stored.modeInjectionIds != modes) add("模式")
        if (stored.customSystemPrompt?.takeIf { it.isNotBlank() } != prompt) add("自定义提示")
    }

    fun changes(next: RelaySelection, source: Conversation): List<String> = buildList {
        addAll(differences(next.applyTo(source.copy(assistantId = next.owner ?: source.assistantId,
            workspaceCwd = null, workspaceCwds = emptyMap()))))
        if (choices != next.choices || available != next.available) add("本次选择或可用性")
        if (skippedModes != next.skippedModes || skippedBooks != next.skippedBooks ||
            skippedSkills != next.skippedSkills || skippedServers != next.skippedServers) add("失效项")
    }

    fun mismatch(rows: List<TodoItem>, carry: Boolean, stored: Conversation) =
        differences(stored) + if (stored.todos == (if (carry) rows else emptyList())) emptyList() else listOf("清单")

    fun retry(rows: List<TodoItem>, carry: Boolean, stored: Conversation?, published: Boolean) = when {
        stored != null -> if (mismatch(rows, carry, stored).isEmpty()) RelayRetry.Reuse else RelayRetry.Review
        published -> RelayRetry.Deleted
        else -> RelayRetry.Insert
    }

    fun summary(): String {
        fun count(kept: Int, skipped: Int) = if (kept + skipped == 0) "全关"
            else "保留 $kept" + if (skipped == 0) "" else "，不可用 $skipped"
        val restricted = config.enabledSkills.isNotEmpty() && config.dispatchToolLimit?.contains("use_skill") == false
        return "世界书 ${count(books.size, skippedBooks)} · 技能 ${count(config.enabledSkills.size, skippedSkills)}" +
            if (restricted) "（派发限制禁止调用）" else ""
    }
}

internal fun Conversation.relaySelection(settings: Settings, entry: RelayEntry = RelayEntry.Preview,
    options: RelayChoices = RelayChoices(), catalog: () -> List<String>): RelaySelection {
    val isolated = relayModelConfig(settings)
    // Match loadConversation/bindConfig, including legacy per-chat lorebooks. Never
    // use ifEmpty on a bound chat: an empty selection overrides assistant defaults.
    val bound = if (config == null) bindConfig(settings) else this
    val books = bound.lorebookIds.filterTo(linkedSetOf()) { id ->
        settings.lorebooks.singleOrNull { it.id == id }?.enabled == true
    }
    val requested = checkNotNull(bound.config).enabledSkills
    val counts = if (requested.isEmpty()) emptyMap() else catalog().groupingBy { it }.eachCount()
    val skills = requested.filterTo(linkedSetOf()) { it.isNotBlank() && counts[it] == 1 }
    val modes = bound.modeInjectionIds.filterTo(linkedSetOf()) { id ->
        settings.modeInjections.singleOrNull { it.id == id }?.enabled == true
    }
    val current = checkNotNull(bound.config)
    val available = RelayChoices(!customSystemPrompt.isNullOrBlank(), current.enableWebSearch,
        settings.getChatModelOf(this)?.tools?.contains(me.rerere.ai.provider.BuiltInTools.Search) == true)
    val choice = if (entry == RelayEntry.Preview) options else RelayChoices()
    val target = isolated.copy(enabledSkills = skills, reasoningLevel = current.reasoningLevel,
        enableWebSearch = choice.web && available.web, builtInSearch = choice.builtin && available.builtin)
    return RelaySelection(target, books,
        bound.lorebookIds.size - books.size, requested.size - skills.size,
        (config?.mcpServers ?: checkNotNull(settings.getAssistantById(assistantId)).mcpServers).size - isolated.mcpServers.size,
        modes, bound.modeInjectionIds.size - modes.size, choice,
        customSystemPrompt.takeIf { choice.prompt && available.prompt }, available, assistantId)
}

// Compare identities, not just counts. Nothing from the draft or a provider goes into the notice.
internal fun RelaySelection.receipt(rows: List<TodoItem>, carry: Boolean, stored: Conversation?): String {
    if (stored == null) return "携带未核验"
    val actual = stored.config ?: return "配置缺失 · 携带未核验"
    val diff = mismatch(rows, carry, stored)
    val plan = when {
        stored.todos != (if (carry) rows else emptyList()) -> if (stored.todos.isEmpty()) "缺失" else "不符"
        rows.isEmpty() -> "无内容"
        !carry -> "未选"
        else -> "${stored.todos.size}项"
    }
    fun selection(expected: Set<*>, found: Set<*>, skipped: Int): String {
        val missing = expected.count { it !in found }
        return when {
            found.any { it !in expected } -> "不符"
            missing > 0 -> "${found.size}（缺失$missing）"
            found.isEmpty() && skipped == 0 -> "未选"
            else -> found.size.toString()
        } + if (skipped > 0) "（不可用$skipped）" else ""
    }
    return "清单$plan · 配置：MCP ${selection(config.mcpServers, actual.mcpServers, skippedServers)}" +
        " · 技能 ${selection(config.enabledSkills, actual.enabledSkills, skippedSkills)}" +
        " · 世界书 ${selection(books, stored.lorebookIds, skippedBooks)}" +
        (if (owner == null) "" else " · 模式 ${selection(modes, stored.modeInjectionIds, skippedModes)}" +
            " · 推理 ${actual.reasoningLevel.name} · 自定义提示${if (stored.customSystemPrompt.isNullOrBlank()) "空" else "有"}" +
            " · 联网${if (actual.enableWebSearch) "开" else "关"} · 内置搜索${if (actual.builtInSearch) "开" else "关"}") +
        (if (diff.isEmpty()) "" else " · 不符：${diff.joinToString("、")}")
}

internal class RelayNotice(val source: Uuid, val target: Uuid, val summary: String, val existing: Boolean) {
    val started = System.nanoTime()
    fun label(atTarget: Boolean): String {
        val state = if (existing) "已有接力" else if (atTarget) "已接力" else "已创建"
        return state + (if (atTarget) "" else " · 未跳转") + " · " + summary
    }
}

// Only a short-lived delivery queue; never use a UI notice to authorize or retry a write.
internal class RelayMailbox {
    private val pending = kotlinx.coroutines.flow.MutableStateFlow<List<RelayNotice>>(emptyList())
    val events: kotlinx.coroutines.flow.StateFlow<List<RelayNotice>> = pending
    @Synchronized fun post(item: RelayNotice) {
        pending.value = pending.value.filter { it.target != item.target }.takeLast(15) + item
    }
    @Synchronized fun take(item: RelayNotice, page: Uuid): String? {
        if (item !in pending.value || (page != item.target && page != item.source)) return null
        pending.value = pending.value - item
        if (System.nanoTime() - item.started > 120_000_000_000L) return null
        return item.label(page == item.target)
    }
}
internal val relayMailbox = RelayMailbox()
