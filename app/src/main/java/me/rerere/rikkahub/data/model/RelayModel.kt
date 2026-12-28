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
