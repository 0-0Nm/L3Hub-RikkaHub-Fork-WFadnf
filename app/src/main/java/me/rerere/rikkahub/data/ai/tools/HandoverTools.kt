package me.rerere.rikkahub.data.ai.tools

import kotlin.uuid.Uuid
import kotlinx.serialization.json.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.*
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.MessageRole
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.TodoItem
import me.rerere.rikkahub.data.model.RelayPolicy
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
    require(input.keys.all { it in draftKeys || it == "title" || it == "planAdvice" })
    val title = draftTitle(input)
    val fields = draftKeys.map { k -> input[k]?.jsonPrimitive?.let { require(it.isString); it.content.trim() }.orEmpty() }
    require(fields.any { it.isNotEmpty() } && fields.all { it.length <= 4000 } && fields.sumOf { it.length } + title.length <= 12000)
    return fields
}
internal fun Conversation.relayUsers(): List<Uuid> = messageNodes.mapNotNull { node ->
    node.messages.getOrNull(node.selectIndex)?.takeIf { it.role == MessageRole.USER }?.id
}

internal enum class RelayPhase { Ready, Paused, Stale, Creating, Uncertain }

internal class Candidate(
    val fields: List<String>, val created: Long = System.nanoTime(), val title: String = "",
    val requested: Boolean = false, val ticket: String? = null, val users: List<Uuid>? = null, val planAdvice: String? = null,
    val originalPlan: List<TodoItem>? = null,
) {
    // Per proposal only; never infer a segment from a model response.
    val numberChoice = MutableStateFlow<Pair<String?, me.rerere.rikkahub.data.model.RelaySegment>?>(null)
    // Keep the latch with the candidate, not with a transient bottom bar.
    private val status = MutableStateFlow(RelayPhase.Ready)
    val phase = status.asStateFlow()
    fun pause() = status.compareAndSet(RelayPhase.Ready, RelayPhase.Paused)
    fun resume(): Boolean { problem = null; return status.compareAndSet(RelayPhase.Paused, RelayPhase.Ready) }
    fun invalidate() {
        status.compareAndSet(RelayPhase.Ready, RelayPhase.Stale)
        status.compareAndSet(RelayPhase.Paused, RelayPhase.Stale)
    }
    fun claim(auto: Boolean): Boolean = status.compareAndSet(RelayPhase.Ready, RelayPhase.Creating) ||
        (!auto && status.compareAndSet(RelayPhase.Paused, RelayPhase.Creating))
    @Volatile var problem: String? = null
    @Volatile var unresolvedTarget: Uuid? = null
    fun blocked(reason: String) {
        problem = reason
        status.compareAndSet(RelayPhase.Creating, RelayPhase.Paused)
    }
    fun uncertain(target: Uuid? = null): Boolean {
        unresolvedTarget = target
        return status.compareAndSet(RelayPhase.Creating, RelayPhase.Uncertain)
    }
}
internal object HandoverCandidates {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val map = MutableStateFlow<Map<Uuid, Candidate>>(emptyMap())
    val state = map.asStateFlow()
    @Synchronized fun put(id: Uuid, fields: List<String>, title: String = "", requested: Boolean = false, ticket: String? = null, users: List<Uuid>? = null, planAdvice: String? = null, originalPlan: List<TodoItem>? = null) {
        require(id !in map.value) { "Review or discard the existing candidate first" }
        require(map.value.size < 16)
        val value = Candidate(fields.toList(), title = title, requested = requested, ticket = ticket, users = users?.toList(), planAdvice = planAdvice, originalPlan = originalPlan?.toList())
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
        put("planAdvice", buildJsonObject {
            put("type", "string")
            put("description", "Optional recommendation to include or omit the task list and short reason. Single line, max 64 characters. Advisory only.")
        })
        draftKeys.forEach { k -> put(k, buildJsonObject { put("type", "string") }) }
    }) },
    needsApproval = { true },
    execute = {
        val fields = draftFields(it.jsonObject)
        val source = requireNotNull(if (request != null) repo.getConversationById(id) else repo.getConversationSummary(id))
        require(source.parentConversationId == null)
        if (request != null) check(relayPrefs(request).getInt("mode", 0) >= 1)
        HandoverCandidates.put(id, fields, originalPlan = source.todos, title = draftTitle(it.jsonObject), requested = request != null,
            planAdvice = it.jsonObject["planAdvice"]?.jsonPrimitive?.takeIf { p -> p.isString }?.content
                ?.trim()?.takeIf { text -> text.length in 1..64 && text.none { ch -> ch.isISOControl() } },
            users = if (request != null) source.relayUsers() else null,
            ticket = request?.let { context ->
                val prefs = relayPrefs(context)
                if (prefs.getInt("mode", 0) == 2 && fields.last().isBlank()) prefs.getString("ticket", null) else null
            })
        listOf(UIMessagePart.Text(if (request != null) "接力申请已登记，等待安全点与本机确认。尚未创建或发送。" else "候选初稿已准备，30 分钟内打开 ⋮ → 会话接力审阅。未发送或覆盖。"))
    },
)

internal fun relayPrefs(context: android.content.Context) =
    context.applicationContext.getSharedPreferences("studio.relay.v1", android.content.Context.MODE_PRIVATE)

internal fun android.content.SharedPreferences.relayPolicy() = RelayPolicy(
    quick = getBoolean("quickPlan", true), automatic = getBoolean("automaticPlan", false),
    localTitles = getBoolean("localTitles", false),
)
