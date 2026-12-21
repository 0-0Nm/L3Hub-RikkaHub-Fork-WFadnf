package me.rerere.rikkahub.data.ai.tools

import kotlin.uuid.Uuid
import kotlinx.serialization.json.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.*
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.repository.ConversationRepository

internal val draftKeys = listOf("verified", "unverified", "unknown", "next", "decisions", "suggestions", "pending")
internal fun draftFields(input: JsonObject): List<String> {
    require(input.keys.all { it in draftKeys })
    val fields = draftKeys.map { k -> input[k]?.jsonPrimitive?.let { require(it.isString); it.content.trim() }.orEmpty() }
    require(fields.any { it.isNotEmpty() } && fields.all { it.length <= 4000 } && fields.sumOf { it.length } <= 12000)
    return fields
}
internal class Candidate(val fields: List<String>, val created: Long = System.nanoTime())
internal object HandoverCandidates {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val map = MutableStateFlow<Map<Uuid, Candidate>>(emptyMap())
    val state = map.asStateFlow()
    @Synchronized fun put(id: Uuid, fields: List<String>) {
        require(id !in map.value) { "Review or discard the existing candidate first" }
        require(map.value.size < 16)
        val value = Candidate(fields.toList())
        map.value = map.value + (id to value)
        scope.launch { delay(1800000L); drop(id, value) }
    }
    @Synchronized fun drop(id: Uuid, expected: Candidate? = null) {
        if (expected == null || expected === map.value[id]) map.value = map.value - id
    }
}
internal fun handoverDraftTool(id: Uuid, repo: ConversationRepository) = Tool(
    name = "handover_draft",
    description = "Only when explicitly asked to prepare a handover. Offer a review-only draft in the current chat. No send, no automatic adoption. No credentials, raw logs or private attachments. Max 4000 chars per field, 12000 total. Separate user decisions from suggestions.",
    parameters = { InputSchema.Obj(properties = buildJsonObject {
        draftKeys.forEach { k -> put(k, buildJsonObject { put("type", "string") }) }
    }) },
    needsApproval = { true },
    execute = {
        val fields = draftFields(it.jsonObject)
        require(requireNotNull(repo.getConversationSummary(id)).parentConversationId == null)
        HandoverCandidates.put(id, fields)
        listOf(UIMessagePart.Text("候选初稿已准备，30 分钟内打开 ⋮ → 会话交接审阅。未发送或覆盖。"))
    },
)
