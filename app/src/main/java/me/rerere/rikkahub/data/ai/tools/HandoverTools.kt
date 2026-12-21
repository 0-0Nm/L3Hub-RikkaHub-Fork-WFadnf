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
internal fun draftTitle(input: JsonObject): String {
    val title = input["title"]?.jsonPrimitive ?: return ""
    require(title.isString)
    return me.rerere.rikkahub.data.model.checkedRelayTitle(title.content)
}
internal fun draftFields(input: JsonObject): List<String> {
    require(input.keys.all { it in draftKeys || it == "title" })
    val title = draftTitle(input)
    val fields = draftKeys.map { k -> input[k]?.jsonPrimitive?.let { require(it.isString); it.content.trim() }.orEmpty() }
    require(fields.any { it.isNotEmpty() } && fields.all { it.length <= 4000 } && fields.sumOf { it.length } + title.length <= 12000)
    return fields
}
internal class Candidate(val fields: List<String>, val created: Long = System.nanoTime(), val title: String = "", val requested: Boolean = false, val ticket: String? = null) { @Volatile var appointmentCancelled = false }
internal object HandoverCandidates {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val map = MutableStateFlow<Map<Uuid, Candidate>>(emptyMap())
    val state = map.asStateFlow()
    @Synchronized fun put(id: Uuid, fields: List<String>, title: String = "", requested: Boolean = false, ticket: String? = null) {
        require(id !in map.value) { "Review or discard the existing candidate first" }
        require(map.value.size < 16)
        val value = Candidate(fields.toList(), title = title, requested = requested, ticket = ticket)
        map.value = map.value + (id to value)
        scope.launch { delay(1800000L); drop(id, value) }
    }
    @Synchronized fun drop(id: Uuid, expected: Candidate? = null) {
        if (expected == null || expected === map.value[id]) map.value = map.value - id
    }
}
internal fun handoverDraftTool(id: Uuid, repo: ConversationRepository,
    request: android.content.Context? = null) = Tool(
    name = if (request == null) "handover_draft" else "request_relay",
    description = if (request != null) "Only when user explicitly asks to relay this chat at a completed task boundary. No outstanding actions or children. Request a successor draft, never send or grant permissions. Include title and at least one body field. No private data, secrets, logs or attachments. 4000 chars per field, 12000 total. Approval may create and open an unsent draft after this reply if scheduled mode is enabled. Leave pending empty only when no unresolved side effects. Not proof of creation." else "Only when explicitly asked to prepare a handover. Offer a review-only draft in the current chat. No send, no automatic adoption. No credentials, raw logs or private attachments. Optional title: single line, max 120 chars. Include at least one body field. Max 4000 chars per body field, 12000 total including title. Separate user decisions from suggestions.",
    parameters = { InputSchema.Obj(properties = buildJsonObject {
        put("title", buildJsonObject {
            put("type", "string")
            put("description", "Optional suggested successor chat title, single line, max 120 chars")
        })
        draftKeys.forEach { k -> put(k, buildJsonObject { put("type", "string") }) }
    }) },
    needsApproval = { true },
    execute = {
        val fields = draftFields(it.jsonObject)
        require(requireNotNull(repo.getConversationSummary(id)).parentConversationId == null)
        if (request != null) check(relayPrefs(request).getInt("mode", 0) >= 1)
        HandoverCandidates.put(id, fields, title = draftTitle(it.jsonObject), requested = request != null,
            ticket = request?.let { context ->
                val prefs = relayPrefs(context)
                if (prefs.getInt("mode", 0) == 2 && fields.last().isBlank()) prefs.getString("ticket", null) else null
            })
        listOf(UIMessagePart.Text(if (request != null) "接力申请已登记，等待安全点与本机确认。尚未创建或发送。" else "候选初稿已准备，30 分钟内打开 ⋮ → 会话交接审阅。未发送或覆盖。"))
    },
)

internal fun relayPrefs(context: android.content.Context) =
    context.applicationContext.getSharedPreferences("studio.relay.v1", android.content.Context.MODE_PRIVATE)
