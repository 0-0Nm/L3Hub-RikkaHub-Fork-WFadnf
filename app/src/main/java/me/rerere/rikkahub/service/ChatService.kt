package me.rerere.rikkahub.service

import me.rerere.rikkahub.RuntimeDiary
import me.rerere.rikkahub.Signal

import me.rerere.rikkahub.data.chat.QuestionDrafts
import android.app.Application
import me.rerere.rikkahub.data.agentlab.DirectoryTurn
import me.rerere.rikkahub.data.agentlab.DirectoryEndpoint
import me.rerere.rikkahub.data.agentlab.CatalogSnapshot
import me.rerere.rikkahub.data.agentlab.SourceGesture
import me.rerere.rikkahub.data.agentlab.AlbpMcp
import me.rerere.rikkahub.data.agentlab.WorkspaceInput
import me.rerere.rikkahub.data.agentlab.WorkspaceOffer
import me.rerere.rikkahub.data.agentlab.ReadOwner
import me.rerere.rikkahub.data.agentlab.AlbpClient
import me.rerere.rikkahub.data.agentlab.PairRoute
import me.rerere.rikkahub.data.agentlab.StudioScope
import me.rerere.rikkahub.data.agentlab.AlbpInbox
import me.rerere.rikkahub.data.agentlab.FirstPair
import me.rerere.rikkahub.data.agentlab.RecoverySource
import me.rerere.rikkahub.data.agentlab.StudioRun
import me.rerere.rikkahub.data.agentlab.studioScope
import android.util.Log
import androidx.annotation.StringRes
import androidx.core.net.toUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.completeWith
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import me.rerere.rikkahub.data.agentlab.LocalPhase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
import me.rerere.ai.agent.AgentEvent
import me.rerere.ai.agent.AgentFinishReason
import me.rerere.ai.agent.activeToolStop
import me.rerere.ai.agent.toolStopReason
import me.rerere.ai.agent.RetryAttempt
import me.rerere.ai.agent.runAgent
import me.rerere.ai.core.MessageRole
import me.rerere.rikkahub.data.sync.DevelopmentBackup
import me.rerere.rikkahub.data.sync.ApprovalLink
import me.rerere.rikkahub.data.sync.hasRecoveryText
import me.rerere.ai.provider.BuiltInTools
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelAbility
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.ReplyPhase
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.isEmptyInputMessage
import me.rerere.common.android.Logging
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.ChatRequestFactory
import me.rerere.rikkahub.data.ai.ChatRequestPreview
import me.rerere.rikkahub.data.ai.ChatTurnContext
import me.rerere.rikkahub.data.ai.ToolScope
import me.rerere.rikkahub.data.model.ModelProposal
import me.rerere.rikkahub.data.model.proposeModel
import me.rerere.rikkahub.data.model.requestFailure
import me.rerere.rikkahub.data.model.activeModesFor
import me.rerere.rikkahub.data.model.activeBooksFor
import me.rerere.rikkahub.data.ai.tools.shouldUseExternalWebSearch
import me.rerere.rikkahub.data.model.requestBranch
import me.rerere.rikkahub.data.ai.tools.activeSearchOptions
import me.rerere.rikkahub.data.model.confirmedModel
import me.rerere.rikkahub.data.model.modelRouteFor
import me.rerere.rikkahub.data.ai.subagent.enabledDispatcher
import me.rerere.rikkahub.data.ai.subagent.parallelDispatchReceipt
import me.rerere.rikkahub.data.ai.subagent.dispatchableSubAgents
import me.rerere.rikkahub.data.ai.subagent.SubAgentWakeState
import me.rerere.rikkahub.data.ai.executionAnchor
import me.rerere.rikkahub.data.ai.executionConfig
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.ai.ConversationMetaGenerator
import me.rerere.rikkahub.data.ai.MemoryConsolidationScheduler
import me.rerere.rikkahub.data.ai.TranslationHandler
import me.rerere.rikkahub.data.ai.guidanceToolPart
import me.rerere.rikkahub.data.ai.requestMessage
import me.rerere.rikkahub.data.ai.isInjectedTool
import me.rerere.rikkahub.data.ai.stepsSinceLastGuidance
import me.rerere.rikkahub.data.ai.stepsSinceLastTodoReminder
import me.rerere.rikkahub.data.ai.todoReminderToolPart
import me.rerere.rikkahub.data.ai.mcp.McpManager
import me.rerere.rikkahub.data.ai.prompts.buildCompressPrompt
import me.rerere.rikkahub.data.ai.subagent.SUB_AGENT_NOTICE_FRAMING
import me.rerere.rikkahub.data.ai.subagent.SUB_AGENT_STATE_COMPLETED
import me.rerere.rikkahub.data.ai.subagent.SUB_AGENT_STATE_FAILED
import me.rerere.rikkahub.data.ai.subagent.SUB_AGENT_STATE_RUNNING
import me.rerere.rikkahub.data.ai.subagent.SUB_AGENT_STATE_STOPPED
import me.rerere.rikkahub.data.ai.subagent.SUB_AGENT_STATE_WAITING_APPROVAL
import me.rerere.rikkahub.data.ai.subagent.PendingSubAgentFailureNotice
import me.rerere.rikkahub.data.ai.subagent.ReceiptEvidence
import me.rerere.rikkahub.data.ai.subagent.SubAgentClaim
import me.rerere.rikkahub.data.ai.subagent.SubAgentFailureNoticeBatch
import me.rerere.rikkahub.data.ai.subagent.SubAgentResultBatch
import me.rerere.rikkahub.data.ai.subagent.SubAgentResultStore
import me.rerere.rikkahub.data.ai.subagent.SubAgentWakeBatch
import me.rerere.rikkahub.data.ai.subagent.SubAgentWaits
import me.rerere.rikkahub.data.ai.subagent.admitContinuation
import me.rerere.rikkahub.data.ai.subagent.subAgentLabel
import me.rerere.rikkahub.data.ai.subagent.SubAgentRoundDisposition
import me.rerere.rikkahub.data.ai.subagent.classifySubAgentRound
import me.rerere.rikkahub.data.ai.subagent.subAgentFailureReason
import me.rerere.rikkahub.data.ai.subagent.RequestedGenerationStop
import me.rerere.rikkahub.data.ai.subagent.formatSubAgentRoundFailure
import me.rerere.rikkahub.data.ai.subagent.formatSubAgentRoundResult
import me.rerere.rikkahub.data.ai.subagent.settleSubAgentClaims
import me.rerere.rikkahub.data.ai.subagent.formatSubAgentResults
import me.rerere.rikkahub.data.ai.tools.InvalidMcpServerNamesException
import me.rerere.rikkahub.data.ai.tools.matchesPlan
import me.rerere.rikkahub.data.ai.tools.planRevision
import me.rerere.rikkahub.data.ai.tools.shouldUseExternalWebSearch
import me.rerere.rikkahub.data.chat.DraftRestore
import me.rerere.rikkahub.data.chat.DraftStore
import me.rerere.rikkahub.data.chat.applyDraftRestore
import me.rerere.rikkahub.data.chat.decideDraftRestore
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.event.AppEvent
import me.rerere.rikkahub.data.event.AppEventBus
import me.rerere.rikkahub.data.event.ChatStatus
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.Guidance
import me.rerere.rikkahub.data.model.GuidanceMode
import me.rerere.rikkahub.data.model.LiveGuidance
import me.rerere.rikkahub.data.model.LiveGuidanceActionTarget
import me.rerere.rikkahub.data.model.LiveGuidanceDelivery
import me.rerere.rikkahub.data.model.LiveGuidanceMode
import me.rerere.rikkahub.data.model.TodoItem
import me.rerere.rikkahub.data.model.preservesExistingTodoChildren
import me.rerere.rikkahub.data.model.bindConfig
import me.rerere.rikkahub.data.model.cancelInterruptedTools
import me.rerere.rikkahub.data.model.deleteMessage
import me.rerere.rikkahub.data.model.hasActiveTodo
import me.rerere.rikkahub.data.model.editMessage
import me.rerere.rikkahub.data.model.fillModelSnapshots
import me.rerere.rikkahub.data.model.fork
import me.rerere.rikkahub.data.model.getAssistantOf
import me.rerere.rikkahub.data.model.autoCompressTriggerTokens
import me.rerere.rikkahub.data.model.getChatModelOf
import me.rerere.rikkahub.data.model.getStoredAssistantOf
import me.rerere.rikkahub.data.model.insertContextCheckpoint
import me.rerere.rikkahub.data.model.isAwaitingToolApproval
import me.rerere.rikkahub.data.model.RelayOperation
import me.rerere.rikkahub.data.model.RelayRegistration
import me.rerere.rikkahub.data.model.relayRegistration
import me.rerere.rikkahub.data.model.RelaySelection
import me.rerere.rikkahub.data.model.RelayRetry
import me.rerere.rikkahub.data.model.RelayNotice
import me.rerere.rikkahub.data.model.receipt
import me.rerere.rikkahub.data.model.relayMailbox
import me.rerere.rikkahub.data.ai.tools.relayPolicy
import me.rerere.rikkahub.data.model.relaySelection
import me.rerere.rikkahub.data.skills.SkillManager
import org.koin.java.KoinJavaComponent.getKoin
import me.rerere.rikkahub.data.model.relayTarget
import me.rerere.rikkahub.data.model.isContextLimitReached
import me.rerere.rikkahub.data.model.lastContextTokens
import me.rerere.rikkahub.data.model.finishLiveGuidance
import me.rerere.rikkahub.data.model.liveGuidanceAnchor
import me.rerere.rikkahub.data.model.liveGuidanceEntries
import me.rerere.rikkahub.data.model.recoverLiveGuidance
import me.rerere.rikkahub.data.model.withLiveGuidanceEntries
import me.rerere.rikkahub.data.model.localFileUrls
import me.rerere.rikkahub.data.model.replaceUserRegexes
import me.rerere.rikkahub.data.model.selectBranch
import me.rerere.rikkahub.data.model.toMessageNode
import me.rerere.rikkahub.data.model.withAssistantUpdate
import me.rerere.rikkahub.data.model.withNodeFavorite
import me.rerere.rikkahub.data.model.withToolApproval
import me.rerere.rikkahub.data.model.withTranslation
import me.rerere.rikkahub.data.model.withWorkspaceBinding
import me.rerere.rikkahub.data.model.withoutConversationFields
import me.rerere.rikkahub.data.model.withoutUnresumableToolCalls
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.data.repository.FolderRepository
import me.rerere.rikkahub.data.repository.checkedFolderName
import me.rerere.rikkahub.data.repository.writeFolderRows
import me.rerere.rikkahub.data.repository.FolderMoveBlocked
import me.rerere.rikkahub.data.db.entity.WorkspaceEntity
import me.rerere.rikkahub.data.model.Folder
import me.rerere.rikkahub.web.BadRequestException
import me.rerere.rikkahub.web.NotFoundException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.uuid.Uuid

private const val TAG = "ChatService"

// 只收能指向「上下文/输入超限」的说法。像 "payload too large" 和单独的「令牌数」这种
// 更像网关的请求体大小限制或无关的 token 报错，匹配上会白跑一次付费压缩再失败。
private val CONTEXT_OVERFLOW_HINTS = listOf(
    "context_length_exceeded",
    "maximum context length",
    "context window",
    "context length",
    "prompt is too long",
    "input is too long",
    "too many tokens",
    "exceeds the maximum number of tokens",
    "reduce the length of the messages",
    "context limit",
    "maximum context",
    "token limit",
    "context length exceeded",
    "input tokens exceed",
    "request too large",
    "exceeds the context window",
    "maximum number of tokens",
    "input length",
    "上下文长度",
    "上下文窗口",
    "超出上下文",
    "超过上下文",
    "输入过长",
    "请求过长",
    "提示词过长",
)

data class ChatError(
    val id: Uuid = Uuid.random(),
    val title: String? = null,
    val error: Throwable,
    val conversationId: Uuid? = null,
    val timestamp: Long = System.currentTimeMillis(),
    val solution: ChatErrorSolution? = null,
)

enum class ChatErrorSolution {
    CheckFastModelSettings,
}

/** 错误文案里没有列出的超限表达（常见于中转网关）再用一个宽松的语义匹配兜底 */
internal fun isContextOverflowMessage(message: String): Boolean {
    val text = message.lowercase()
    if (CONTEXT_OVERFLOW_HINTS.any { it in text }) return true
    return Regex(
        """(?:maximum|max|exceed(?:ed)?).{0,40}(?:context|prompt|input|token).{0,40}(?:length|window|token)""",
        RegexOption.IGNORE_CASE,
    ).containsMatchIn(text)
}

class ChatService(
    private val context: Application,
    private val appScope: AppScope,
    private val appEventBus: AppEventBus,
    private val settingsStore: SettingsStore,
    private val conversationRepo: ConversationRepository,
    private val requestFactory: ChatRequestFactory,
    private val memoryConsolidationScheduler: MemoryConsolidationScheduler,
    private val translationHandler: TranslationHandler,
    private val metaGenerator: ConversationMetaGenerator,
    val mcpManager: McpManager,
    private val filesManager: FilesManager,
    private val folderRepository: FolderRepository,
    private val draftStore: DraftStore,
    private val subAgentResultStore: SubAgentResultStore,
    private val subAgentWaits: SubAgentWaits,
    private val backgroundShellManager: BackgroundShellManager,
) {
    /** 一次 agent 运行发给模型的消息，和回复要写进的节点 */
    private class ReplyTarget(val history: List<UIMessage>, val nodeId: Uuid) {
        /** 接着已有的助手消息写时是它的 id，新开回复时为空 */
        val continuedMessageId: Uuid? get() = history.lastOrNull()?.takeIf { it.role == MessageRole.ASSISTANT }?.id
    }

    private fun replyTargetOf(conversation: Conversation, regenerateNodeId: Uuid?): ReplyTarget {
        val nodes = conversation.messageNodes
        val history = if (regenerateNodeId != null) {
            val index = nodes.indexOfFirst { it.id == regenerateNodeId }
            check(index != -1) { "Message node $regenerateNodeId not found" }
            conversation.currentMessages.take(index)
        } else {
            conversation.currentMessages
        }
        val nodeId = when {
            history.lastOrNull()?.role == MessageRole.ASSISTANT -> nodes[history.lastIndex].id
            regenerateNodeId != null -> regenerateNodeId
            else -> Uuid.random()
        }
        return ReplyTarget(history, nodeId)
    }

    /** 一轮生成的结果 */
    private sealed interface TurnResult {
        data class Finished(val reason: AgentFinishReason) : TurnResult

        /** 没能完成：错误已经报告给用户，消息队列也已暂停 */
        data object Failed : TurnResult
    }

    private val conversationStore = object : ConversationStore {
        override suspend fun prepareWrite(): (Conversation) -> Conversation {
            // 会话落库即视为开始，此时把助手的配置固定到会话上
            val settings = settingsStore.awaitLoaded()
            return { it.bindConfig(settings).fillModelSnapshots(settings) }
        }

        override suspend fun write(previous: Conversation?, current: Conversation) {
            if (previous == null && !conversationRepo.existsConversationById(current.id)) {
                conversationRepo.insertConversation(current)
            } else {
                conversationRepo.updateConversation(current)
            }
            if (previous != null && previous.messageNodes !== current.messageNodes) {
                withContext(Dispatchers.IO) { deleteUnreferencedFiles(previous, current) }
                val currentNodeIds = current.messageNodes.mapTo(HashSet()) { it.id }
                val removedNodeIds = previous.messageNodes.map { it.id }.filterNot { it in currentNodeIds }
                if (removedNodeIds.isNotEmpty()) conversationRepo.deleteNodeFavorites(current.id, removedNodeIds)
            }
        }
    }

    /** 会话当前内存里的清单；会话没加载时返回 null，由调用方决定是否读库 */
    fun currentTodos(conversationId: Uuid): List<TodoItem>? =
        sessionManager.get(conversationId)?.state?.value?.todos

    /**
     * 任务清单的唯一写入口。
     *
     * 之前是「工具直接写库 + 另一次调用同步内存」，两条路没有顺序保证：库先写、内存后改，
     * 中间任何一次 flush 都会把旧清单整条写回去；而内存里算出来的归属节点要等下一次整条保存
     * 才落库，进程在这之间被杀就丢了归属（压缩恰好会删掉那条 todo_write 消息）。
     * 这里按会话的既有规矩走：先 update 再 flush。
     *
     * @param keepOwner 用户手动改清单时为 true。模型写的清单跟着那条 todo_write 消息走，
     *   手动改的清单不属于任何消息——沿用原归属。否则归属会被搬到最新一条消息上，
     *   之后重新生成或删除那条消息，会连用户自己写进去的任务一起清掉。
     */
    suspend fun updateTodos(
        conversationId: Uuid,
        todos: List<TodoItem>,
        keepOwner: Boolean = false,
        protectChildren: Boolean = false,
        expectedTodos: List<TodoItem>? = null,
    ): Unit = planLock(conversationId).withLock {
        val session = sessionManager.get(conversationId)
        val history = context.getSharedPreferences("plan-history-v1", android.content.Context.MODE_PRIVATE)
        var guarded = expectedTodos
        if (history.getBoolean(conversationId.toString(), false)) {
            val before = session?.state?.value?.todos ?: conversationRepo.getConversationSummary(conversationId)?.todos
            require(expectedTodos == null || before == expectedTodos) { "Plan changed; refresh" }
            if (before != null && before.isNotEmpty() && before != todos) {
                withContext(Dispatchers.IO) {
                    me.rerere.rikkahub.data.model.PlanShelf(context.noBackupFilesDir).checkpoint(conversationId.toString(), before)
                }
                guarded = before
            }
        }
        val expected = guarded
        if (session == null) {
            // 会话没加载（比如从终端/Web 入口触发），只能直接落库。
            // keepOwner 时得先把库里的归属读出来再写回去：传 null 等于把归属清掉，
            // 之后读出清单会退回「最后一个 todo_write 节点」的推断，重新生成那条消息照样会清掉手改的内容。
            val owner = if (keepOwner) {
                conversationRepo.getConversationSummary(conversationId)?.todosOwnerNodeId
            } else {
                null
            }
            conversationRepo.updateTodos(conversationId, todos, owner, protectChildren = protectChildren, expectedTodos = expected)
            return@withLock
        }
        session.update { current ->
            require(expected == null || current.todos == expected) { "Todo list changed. Refresh before retrying." }
            require(!protectChildren || current.todos.preservesExistingTodoChildren(todos)) {
                "Invalid or changed list. Keep child IDs, parent links and cancelled items unchanged. Refresh before retrying."
            }
            // 清单跟着写下它的那条消息走：记住写入时的最后一个节点
            val ownerNodeId = if (keepOwner) {
                current.todosOwnerNodeId
            } else {
                current.messageNodes.lastOrNull()?.id
            }
            if (current.todos == todos && current.todosOwnerNodeId == ownerNodeId) {
                current
            } else {
                current.copy(todos = todos, todosOwnerNodeId = ownerNodeId)
            }
        }
        session.flush()
    }

    // Serialize plan edits and import/restore for the same chat, without retaining conversation IDs.
    private val planLocks = Array(32) { kotlinx.coroutines.sync.Mutex() }
    private fun planLock(id: Uuid) = planLocks[id.hashCode() and 31]

    private val sessionManager = ConversationSessionManager(
        scope = appScope,
        store = conversationStore,
        createInitialConversation = { id ->
            Conversation.ofId(id, assistantId = settingsStore.settingsFlow.value.getCurrentAssistant().id)
        },
        onGenerationFinished = ::onSessionGenerationFinished,
        // MemoryConsolidator rechecks the durable fence at scan and provider boundaries.
        onSessionRemoved = memoryConsolidationScheduler::onConversationLeft,
    )

    // 子代理轮次结局流（E335 角标）：在 reportSubAgentRound 的判定点发射，
    // 消费方（悬浮球角标）按子会话 ID 去重计数；重复发射同 id 由消费方去重。
    // E335 审核修复：事件带单调递增 sequence，消费方只处理比已见序号大的事件，
    // flow 重建/combine 重跑不会把同一个事件消费两次（重复刷新绿暂留）
    private val _subAgentRoundEvents = MutableSharedFlow<SubAgentRoundEvent>(extraBufferCapacity = 16)
    val subAgentRoundEvents: SharedFlow<SubAgentRoundEvent> = _subAgentRoundEvents.asSharedFlow()
    // 与 _subAgentRoundEvents 同锁递增：setSubAgentState 每次真实判定才推进
    private val subAgentEventSequence = java.util.concurrent.atomic.AtomicLong()
    /** 服务侧保留的最近事件（含序号），供角标作用域建立时恢复状态，不依赖 SharedFlow 的无 replay */
    private val _subAgentRoundEventsSnapshot = MutableStateFlow<List<SubAgentRoundEvent>>(emptyList())
    val subAgentRoundEventsSnapshot: StateFlow<List<SubAgentRoundEvent>> = _subAgentRoundEventsSnapshot.asStateFlow()

    // 错误状态
    private val _errors = MutableStateFlow<List<ChatError>>(emptyList())
    val errors: StateFlow<List<ChatError>> = _errors.asStateFlow()

    fun addError(
        error: Throwable,
        conversationId: Uuid? = null,
        title: String? = null,
        solution: ChatErrorSolution? = null,
    ) {
        if (error is CancellationException) return
        _errors.update {
            it + ChatError(title = title, error = error, conversationId = conversationId, solution = solution)
        }
    }

    fun dismissError(id: Uuid) {
        _errors.update { list -> list.filter { it.id != id } }
    }

    fun clearAllErrors() {
        _errors.value = emptyList()
    }

    // 生成完成流
    private val _generationDoneFlow = MutableSharedFlow<Uuid>()
    val generationDoneFlow: SharedFlow<Uuid> = _generationDoneFlow.asSharedFlow()

    fun cleanup() = runCatching { sessionManager.cleanup() }

    init {
        appScope.launch {
            backgroundShellManager.noticeEvents.collect { event ->
                when (event) {
                    is BackgroundShellNoticeEvent.Posted -> postNotice(event.conversationId, event.key, event.notice)
                    is BackgroundShellNoticeEvent.Withdrawn ->
                        sessionManager.get(event.conversationId)?.inbox?.withdraw(event.key)
                }
            }
        }
    }

    private val settlingSubAgentRounds = ConcurrentHashMap.newKeySet<Uuid>()

    private fun onSessionGenerationFinished(
        session: ConversationSession,
        cause: Throwable?,
        activity: SessionActivity?,
    ) {
        // 取消只来自停止（已自行暂停）或删除，这里再暂停会盖掉停止后用户发送时恢复的队列
        if (cause is WorkspaceHold) {
            session.inbox.pause()
            session.inbox.failReplyWaiters("等待工作区，未完成")
        }
        if (cause != null && cause !is CancellationException) session.inbox.pause()
        if (session.state.value.isAwaitingToolApproval) {
            session.inbox.failReplyWaiters(context.getString(R.string.chat_page_voice_tool_approval))
        }
        // ConversationSession invokes this callback under the same monitor used by sendMessage.
        val completed = completedChildren.remove(session.id)?.takeIf { cause == null }
        if (cause != null || session.inbox.state.value.paused || session.state.value.receiptBlocked()) {
            parentWakeGate.revoke(session.id)
        }
        val settlesChild = activity != SessionActivity.Compressing && session.state.value.parentConversationId != null
        if (settlesChild) settlingSubAgentRounds.add(session.id)
        val settleJob = appScope.launch {
            val held = cause is WorkspaceHold || (cause == null &&
                nativeRun(session.id)?.phase?.fenced == true)
            // 先回报这一轮（读到的还是刚跑完的状态），再放行下一条排队消息：
            // 否则新的一轮已经把用户消息追加进来，轮次和内容都会算错
            try {
                // 压缩任务也占任务槽，但它不是子代理的一轮，不能在这里回报
                if (held) {
                    session.inbox.pause()
                    // Do not publish a terminal child result or wake its parent.
                } else if (activity != SessionActivity.Compressing) reportSubAgentRound(session, cause, completed)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 回报失败不能拖住这个会话后面的排队消息和缓冲结果
                Log.w(TAG, "report sub agent round failed: ${session.id}", e)
            }
            // finishGeneration 已先把工具输出落库。通知 claim 正常结束时才确认；
            // 异常时通知保留原稳定 ID，普通结果才退回普通队列，不会被 recordAbort 欠账压住。
            settleSubAgentClaims(subAgentResultStore, session.id, takeClaims(session.id), if (held) null else cause)
            // 已纳入实际请求却没有首个有效输出的唤醒，在普通完成/失败/取消后关闭，绝不自动循环。
            // 进程强杀不会执行这里，PENDING 才会在下次启动按持久计数最多恢复一次。
            subAgentResultStore.discardWakeIntentIds(session.id, wakeLedger.finish(session.id))
            if (held) return@launch
            // 先压缩再处理收件箱：压缩任务结束时会再回到这里
            if (cause == null && launchAutoCompressIfNeeded(session) != null) {
                flushSubAgentResults(session.id)
                return@launch
            }
            dispatchInbox(session.id)
            flushSubAgentResults(session.id)
        }
        if (settlesChild) settleJob.invokeOnCompletion { settlingSubAgentRounds.remove(session.id) }
    }

    // 保留 UI/Web 的入口，生命周期和状态查询统一交给 SessionManager。
    fun addConversationReference(conversationId: Uuid) {
        sessionManager.acquire(conversationId)
    }

    internal fun retainDraftEntry(conversationId: Uuid) {
        val session = sessionManager.get(conversationId) ?: return
        if (!session.isInitialized || session.existsInDatabase) return
        val generation = session.incarnation
        appScope.launch {
            try {
                if (me.rerere.rikkahub.data.chat.ComposerDrafts.has(context, conversationId)) {
                    session.retainDraftEntry(generation)
                }
            } catch (e: Exception) {
                addError(e, conversationId, "未能保存草稿入口")
            }
        }
    }

    fun removeConversationReference(conversationId: Uuid) {
        sessionManager.release(conversationId)
    }

    fun getConversationFlow(conversationId: Uuid): StateFlow<Conversation> =
        sessionManager.getConversationFlow(conversationId)

    internal fun residentChat(id: Uuid) = sessionManager.get(id)?.takeIf { it.isInitialized }?.state?.value
    internal val receiptRevisions get() = subAgentResultStore.revisions

    internal suspend fun deliveryLabel(chat: Conversation): String {
        val parent = chat.parentConversationId ?: return ""
        val reply = chat.currentMessages.lastOrNull()?.takeIf { it.role == MessageRole.ASSISTANT }
        val receipt = reply?.takeIf { chat.subAgentState == SUB_AGENT_STATE_COMPLETED }?.let { resultReceipt(chat.id, it.id) }
        val detail = receipt?.let { subAgentResultStore.successDetail(parent, chat.id, it) }
        val evidence = when {
            receipt == null -> ReceiptEvidence.UNKNOWN
            detail?.state == SubAgentWakeState.ACKNOWLEDGED -> ReceiptEvidence.OUTPUT
            detail != null -> ReceiptEvidence.WRITTEN
            else -> subAgentResultStore.evidence(parent, chat.id, receipt)
        }
        val holder = sessionManager.get(parent)
        val waiting = holder?.state?.value?.isAwaitingToolApproval == true
        val childPaused = stopped(chat.id) || sessionManager.get(chat.id)?.inbox?.state?.value?.paused == true
        val paused = stopped(parent) || holder?.inbox?.state?.value?.paused == true
        val status = if (childPaused) "子任务暂停 · " else ""
        fun stamp(label: String, at: Long?): String = at?.let {
            " · $label " + java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date(it))
        }.orEmpty()
        val reason = when {
            evidence == ReceiptEvidence.OUTPUT -> ""
            waiting -> " · 父会话等待回答或审批"
            paused -> " · 父会话暂停"
            holder?.inbox?.state?.value?.items?.isNotEmpty() == true -> " · 父会话有排队项"
            detail?.attempted == true -> " · 已占用一次接续机会，启动或结果未核实"
            detail?.state == SubAgentWakeState.PENDING && holder?.hasGenerationWork != true ->
                " · 未自动启动（无有效后台票或条件未满足）"
            else -> ""
        }
        return status + receiptLabel(evidence) + reason + stamp("记账", detail?.writtenAt) + stamp("输出确认", detail?.outputAt)
    }

    internal fun getLiveGuidanceClaims(conversationId: Uuid): StateFlow<LiveGuidanceClaims?> =
        sessionManager.getOrCreate(conversationId).liveGuidanceClaims

    /** 会话的最新内容：已加载的以内存为准，否则读数据库 */
    suspend fun getConversation(conversationId: Uuid): Conversation? =
        sessionManager.get(conversationId)?.takeIf { it.isInitialized }?.state?.value
            ?: conversationRepo.getConversationById(conversationId)

    /**
     * 只读解析真实根会话，不通过 getConversationFlow/getOrCreate 创建空会话。
     * 悬浮球目标可能是子会话；角标必须按这个稳定根作用域累计。
     */
    suspend fun resolveRootConversationId(conversationId: Uuid): Uuid? {
        var current = getConversation(conversationId) ?: return null
        val visited = HashSet<Uuid>()
        while (visited.add(current.id)) {
            val parentId = current.parentConversationId ?: return current.id
            current = getConversation(parentId) ?: return null
        }
        return null
    }

    /** 会话详情里展示的请求快照：工具、系统提示词和本轮注入，按当前设置重新解析一次 */
    suspend fun buildRequestPreview(conversationId: Uuid): ChatRequestPreview =
        withContext(Dispatchers.IO) {
            val settings = settingsStore.awaitLoaded()
            val conversation = getConversation(conversationId)
                ?: error("Conversation not found: $conversationId")
            requestFactory.createPreview(settings, conversation)
        }

    fun getGenerationJobStateFlow(conversationId: Uuid): Flow<Job?> =
        sessionManager.getGenerationJobStateFlow(conversationId)

    fun getProcessingStatusFlow(conversationId: Uuid): StateFlow<String?> =
        sessionManager.getProcessingStatusFlow(conversationId)

    fun getReplyMessageIdFlow(conversationId: Uuid): StateFlow<Uuid?> =
        sessionManager.getReplyMessageIdFlow(conversationId)

    fun getGenerationStartedAtFlow(conversationId: Uuid): StateFlow<Long?> =
        sessionManager.getGenerationStartedAtFlow(conversationId)

    fun getConversationJobs(): Flow<Map<Uuid, Job?>> = sessionManager.getConversationJobs()

    /** 任务槽里的任务在做什么，槽空着时是 null */
    fun getActivityFlow(conversationId: Uuid): Flow<SessionActivity?> =
        sessionManager.getActivityFlow(conversationId)

    private fun launchGenerationJob(
        conversationId: Uuid,
        keepAliveInBackground: Boolean = true,
        activity: SessionActivity = SessionActivity.Generating,
        block: suspend () -> Unit,
    ): Job {
        if (!keepAliveInBackground) return appScope.launch(start = CoroutineStart.LAZY) { block() }

        return appScope.launch(start = CoroutineStart.LAZY) {
            val generationId = Uuid.random()
            val foregroundStarted = ChatGenerationForegroundService.acquire(
                context = context,
                generationId = generationId,
                conversationId = conversationId,
                activity = activity,
            )
            try {
                block()
            } finally {
                if (foregroundStarted) {
                    ChatGenerationForegroundService.release(context, generationId)
                }
            }
        }
    }

    // ---- 初始化对话 ----

    suspend fun initializeConversation(conversationId: Uuid) {
        withLoadedSession(conversationId) { session ->
            // Opening a conversation is not a global assistant selection (multiple pages can coexist).
            // 上一轮被进程杀掉时留下的草稿，进页面时补一次
            interactive[session] = true
            restoreDraft(session)
        }
        // 上一轮还在忙的时候攒下的子代理结果，等用户打开这个会话再投递
        flushSubAgentResults(conversationId)
    }

    private suspend fun ensureInitialized(session: ConversationSession) {
        session.initialize(
            load = { loadConversation(session.id) },
            create = { newConversation(session.id) },
        )
        restoreDraft(session)
    }

    // 每个会话在进程里只恢复一次草稿：之后进页面、重连都不再拿旧草稿盖库里的内容
    private val draftRestored = ConcurrentHashMap.newKeySet<Uuid>()

    /**
     * 上一轮生成写到一半进程就被杀掉的话，那份内容从来没落过库，这里用草稿补回来：
     * 节点还在就补这一条消息的 parts，节点不在了就把它作为助手消息接在会话末尾。
     * 补完把草稿删掉，下次打开不再恢复一遍。这件事发生在整轮生成之外，和流式循环无关。
     */
    private suspend fun restoreDraft(session: ConversationSession) {
        if (!session.isInitialized) return
        // 正在生成的那一轮自己在写草稿，不能把它当成上次崩掉留下的内容恢复出来
        if (session.isGenerating) return
        if (!draftRestored.add(session.id)) return
        val draft = draftStore.load(session.id) ?: return
        val restore = decideDraftRestore(draft, session.state.value)
        if (restore !is DraftRestore.Discard) {
            session.update { it.applyDraftRestore(restore) }
            // 先把恢复出来的内容落库，再删草稿：这中间被杀也不会丢
            runCatching { session.flush() }
        }
        draftStore.clear(session.id)
    }

    /** 持有会话引用并确保已加载后执行 [block]；[createIfMissing] 为 false 时数据库里没有就抛 NotFoundException */
    private suspend fun <T> withLoadedSession(
        conversationId: Uuid,
        createIfMissing: Boolean = true,
        block: suspend (ConversationSession) -> T,
    ): T = sessionManager.withSession(conversationId) { session ->
        session.initialize(
            load = { loadConversation(conversationId) },
            create = {
                if (!createIfMissing) throw NotFoundException("Conversation not found")
                newConversation(conversationId)
            },
        )
        block(session)
    }

    // 新建对话, 并添加预设消息
    private suspend fun newConversation(conversationId: Uuid): Conversation {
        val assistant = settingsStore.awaitLoaded().getCurrentAssistant()
        return Conversation.ofId(
            id = conversationId,
            assistantId = assistant.id,
            newConversation = true
        ).updateCurrentMessages(assistant.presetMessages)
    }

    // 引入会话配置之前创建的会话没有固定配置，加载时按助手当前的值补上，之后不再随助手变化。
    private suspend fun loadConversation(conversationId: Uuid): Conversation? {
        val conversation = conversationRepo.getConversationById(conversationId) ?: return null
        // settingsFlow 在启动初期还是占位值，固定配置必须基于真实设置
        val bound = conversation.bindConfig(settingsStore.awaitLoaded())
        // Also migrates an old delivered config into anchored history, without touching messages.
        val recovered = bound.recoverLiveGuidance()
        if (recovered !== conversation) conversationRepo.updateConversationConfig(recovered)
        return recovered
    }

    /**
     * 加载会话后在最新状态上修改并落库。
     * 删除消息或切换分支也可能解除工具审批阻塞，落库后重新检查队列。
     */
    private suspend fun mutate(conversationId: Uuid, transform: (Conversation) -> Conversation): Conversation =
        withLoadedSession(conversationId) { session ->
            session.update(transform)
            session.flush().also {
                dispatchInbox(conversationId)
                if (!it.receiptBlocked()) appScope.launch { flushSubAgentResults(conversationId) }
            }
        }

    // 只删上次落库时引用、这次落库不再引用的文件；只在内存里出现过的文件宁可漏删也不误删
    private fun deleteUnreferencedFiles(previous: Conversation, current: Conversation) {
        val session = sessionManager.get(current.id)
        val queuedFiles = (session?.inbox?.state?.value?.messages.orEmpty() +
            listOfNotNull(session?.submittingMessage))
            .flatMap { it.parts }.localFileUrls().map { it.toUri() }
        val retainedFiles = (current.files + queuedFiles).toSet()
        val deletedFiles = previous.files.filter { it !in retainedFiles }
        if (deletedFiles.isNotEmpty()) {
            filesManager.deleteChatFiles(deletedFiles)
            Log.w(TAG, "deleteUnreferencedFiles: $deletedFiles")
        }
    }

    // ---- 发送消息 ----

    fun getInboxFlow(conversationId: Uuid): StateFlow<InboxState> =
        sessionManager.getInboxFlow(conversationId)

    /** 删除收件箱里的一项：用户输入连同只被它引用的附件一起删，通知直接丢弃 */
    fun removeInboxItem(conversationId: Uuid, itemId: Uuid) {
        (sessionManager.get(conversationId)?.inbox?.remove(itemId) as? QueuedMessage)
            ?.let(::cleanupQueuedAttachments)
        dispatchInbox(conversationId)
        appScope.launch { flushSubAgentResults(conversationId) }
    }

    fun beginEditQueuedMessage(conversationId: Uuid, messageId: Uuid): QueuedMessage? =
        sessionManager.get(conversationId)?.inbox?.beginEdit(messageId)

    fun finishEditQueuedMessage(
        conversationId: Uuid,
        messageId: Uuid,
        parts: List<UIMessagePart>? = null
    ) {
        sessionManager.get(conversationId)?.inbox?.finishEdit(messageId, parts)
            ?.let(::cleanupQueuedAttachments)
        dispatchInbox(conversationId)
    }

    private fun cleanupQueuedAttachments(previous: QueuedMessage) {
        val candidates = previous.parts.localFileUrls()
        if (candidates.isEmpty()) return
        appScope.launch {
            try {
                // 未打开的会话及未选中的分支也可能引用同一附件。
                val persistedReferences =
                    candidates.filter { conversationRepo.hasFileReference(it) }.toSet()
                // 数据库查询挂起期间队列可能已推进，删除前重新读取内存引用。
                val currentSessions = sessionManager.snapshot()
                val unusedFiles = unreferencedQueuedAttachmentUrls(
                    previous = previous,
                    conversations = currentSessions.map { it.state.value },
                    pendingMessages = currentSessions.flatMap {
                        it.inbox.state.value.messages + listOfNotNull(it.submittingMessage)
                    },
                ) - persistedReferences
                if (unusedFiles.isNotEmpty()) {
                    filesManager.deleteChatFiles(unusedFiles.map { it.toUri() })
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                // 无法确认引用时保留文件，避免误删。
                Log.w(TAG, "Failed to clean queued attachments", e)
            }
        }
    }

    fun resumeInbox(conversationId: Uuid) {
        resumeReceipts(conversationId)
        sessionManager.get(conversationId)?.let { interactive[it] = true; it.inbox.resume() }
        // 先把积压的子代理结果排到队尾再开跑：只 dispatch 的话它要等下一轮结束才轮得到。
        // flush 抛异常也必须把队列开起来，否则 resume() 之后没有任何 job，界面像死了一样
        appScope.launch {
            try {
                flushSubAgentResults(conversationId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "flush sub agent results on resume failed: $conversationId", e)
            } finally {
                dispatchInbox(conversationId)
            }
        }
    }

    /** 当前会话是否已经到达模型的 MAX 上下文门限 */
    private fun ConversationSession.maxContextReached(): Boolean {
        val conversation = state.value
        val model = settingsStore.settingsFlow.value.getChatModelOf(conversation)
        if (model?.enforceMaxContext == false) return false
        return isContextLimitReached(conversation.lastContextTokens(), model?.maxContextTokens)
    }

    private fun reportContextLimit(conversationId: Uuid) {
        addError(
            error = IllegalStateException(context.getString(R.string.chat_page_context_limit_reached)),
            conversationId = conversationId,
            title = context.getString(R.string.error_title_operation),
        )
    }

    /**
     * @param interject 强制插话：不等当前回复结束，直接打断并把这条消息插到队首（只在消息队列开启时有意义，
     * 关闭后每条消息本来就按插话处理）
     * @return 消息是否已被受理。内容为空、上下文到达 MAX 又没开自动压缩、
     * 或者队列暂停又压着旧消息时返回 false；调用方据此决定要不要把内容留着下次再送
     * （子代理结果回投就是这么用的）
     */
    /**
     * Queue a real user turn after the current work without interrupting it.
     * Unlike [sendMessage], this explicit choice remains a queue operation when the ordinary
     * queue preference is disabled. Existing pause/context admission failures still return false
     * so the composer can preserve the complete parts, including attachments.
     */
    private fun blockedConfig(session: ConversationSession): Boolean {
        if (!session.isInitialized) return false // checked again after load, before publishing a queued node
        val reason = settingsStore.settingsFlow.value.requestFailure(session.state.value) ?: return false
        addError(IllegalStateException(reason), session.id)
        return true
    }

    fun sendAfterCurrent(conversationId: Uuid, content: List<UIMessagePart>): Boolean {
        if (content.isEmptyInputMessage()) return false
        val session = sessionManager.getOrCreate(conversationId)
        return synchronized(session) {
            if (blockedConfig(session) || !canEnqueueAfterCurrent(session)) return@synchronized false
            enqueueAfterCurrentAdmitted(session, content)
            dispatchInbox(conversationId)
            true
        }
    }

    /** Caller holds the session monitor; no queue state or generation job is changed by admission. */
    private fun canEnqueueAfterCurrent(session: ConversationSession): Boolean {
        if (session.maxContextReached() && !autoCompressEnabled(session)) {
            reportContextLimit(session.id)
            return false
        }
        val inbox = session.inbox.state.value
        if (inbox.paused && inbox.messages.isNotEmpty()) {
            reportUnqueueableSend(session.id, R.string.chat_page_voice_resume_queue)
            return false
        }
        return true
    }

    /** Admission and insertion are separate so a persisted card transfer never dispatches half-way. */
    private fun enqueueAfterCurrentAdmitted(
        session: ConversationSession,
        content: List<UIMessagePart>,
        liveGuidanceTransfer: Boolean = false,
    ) {
        if (session.inbox.state.value.messages.isEmpty()) session.inbox.resume()
        session.inbox.enqueue(
            content,
            answer = true,
            afterCurrent = true,
            liveGuidanceTransfer = liveGuidanceTransfer,
        )
    }

    internal val parentWakeGate = ParentWakeGate()
    private val dispatchScopes = ConcurrentHashMap<Uuid, ToolScope>()
    private val launchingChildren = ConcurrentHashMap<Uuid, ParentWake>()
    private val completedChildren = ConcurrentHashMap<Uuid, Pair<Uuid, ParentWake>>()
    private val freshReceipts = ConcurrentHashMap<String, ParentWake>()

    internal fun captureDispatch(parent: Uuid): ToolScope? {
        val scope = dispatchScopes[parent] ?: return null
        val session = sessionManager.get(parent) ?: return null
        if (interactive[session] != true || session.getJob()?.isActive != true || stopped(parent) ||
            session.inbox.state.value.paused || scope.assistant.id !in parentWakeGate.grants.value) return null
        return scope
    }

    internal fun startNewChild(child: Conversation, ticket: ParentWake?, task: String): Boolean {
        val id = child.id
        val session = sessionManager.getOrCreate(id)
        return synchronized(session) {
            if (ticket != null && ticket.child == id && captureDispatch(ticket.scope.chatId) === ticket.scope &&
                !session.hasGenerationWork && session.inbox.state.value.items.isEmpty()) launchingChildren[id] = ticket
            try {
                sendMessage(id, listOf(UIMessagePart.Text(task)), answer = true)
            } finally {
                // Only the synchronous dequeue of this exact new child may take the ticket.
                launchingChildren.remove(id)
            }
        }
    }

    private suspend fun validBackground(session: ConversationSession, batch: Map<String, ParentWake>): Boolean {
        val chat = session.state.value
        if (batch.isEmpty() || session.maxContextReached() || !session.existsInDatabase ||
            !backgroundIdle(chat, session.inbox.state.value, stopped(session.id), false) || workspaceWaiting(chat.id)) return false
        val durable = conversationRepo.getConversationById(chat.id) ?: return false
        if (!durable.sameExecutionContext(chat, toolAdmission = true) || durable.receiptBlocked()) return false
        val tail = durable.currentMessages.takeLastWhile { it.isSubAgentNotice }
        if (tail.map { it.id.toString() }.toSet() != batch.keys) return false
        for ((id, ticket) in batch) {
            if (!chat.keptDispatch(ticket) || !durable.keptDispatch(ticket) || stopped(ticket.child) ||
                !parentWakeGate.current(ticket, chat, settingsStore.settingsFlow.value) ||
                permissionFailure(ticket.scope, chat, "dispatch_sub_agent") != null) return false
            val child = conversationRepo.getConversationById(ticket.child) ?: return false
            val reply = child.currentMessages.lastOrNull() ?: return false
            if (child.parentConversationId != chat.id || child.assistantId != ticket.target ||
                child.subAgentState != SUB_AGENT_STATE_COMPLETED || reply.role != MessageRole.ASSISTANT ||
                resultReceipt(child.id, reply.id).toString() != id) return false
        }
        return !workspaceWaiting(chat.id) && session.state.value === chat && session.existsInDatabase && !stopped(chat.id) &&
            session.inbox.state.value.let { !it.paused && it.items.isEmpty() } &&
            batch.values.all { parentWakeGate.current(it, chat, settingsStore.settingsFlow.value) }
    }

    // Read the live owner without suspending between the final permission check and send.
    internal fun activeDispatchOwner(id: Uuid): Uuid? = sessionManager.get(id)
        ?.takeIf { it.isInitialized && it.existsInDatabase }?.state?.value?.assistantId

    internal suspend fun sendSubAgentContinuationIfIdle(
        parentId: Uuid,
        childId: Uuid,
        assistantId: Uuid,
        content: List<UIMessagePart>,
        isStillAllowed: () -> Boolean,
        prepareWaiter: () -> Boolean,
    ): Boolean = withLoadedSession(childId, createIfMissing = false) { session ->
        val snapshot = session.state.value
        if (childId in settlingSubAgentRounds ||
            subAgentResultStore.hasUnsettledContinuationReceipt(parentId, childId)
        ) return@withLoadedSession false
        synchronized(session) {
            val current = session.state.value
            if (stopped(childId) || stopped(parentId) || session.inbox.state.value.paused) return@synchronized false
            val accepted = admitContinuation(
                expectedParent = parentId,
                expectedAssistant = assistantId,
                actualParent = current.parentConversationId,
                actualAssistant = current.assistantId,
                state = current.subAgentState,
                unchanged = current === snapshot && current.id == childId,
                persisted = session.existsInDatabase,
                generating = session.hasGenerationWork,
                submitting = session.submittingMessage != null,
                awaitingApproval = current.isAwaitingToolApproval,
                queued = session.inbox.state.value.items.isNotEmpty(),
                settling = childId in settlingSubAgentRounds,
                authorized = isStillAllowed,
                claim = prepareWaiter,
            )
            if (!accepted) return@synchronized false
            sendMessage(childId, content, answer = true)
        }
    }

    // Check the durable target before loading. Never create a replacement on a failed lookup,
    // restore a draft as a side effect, or enter either branch of the human queue dispatcher.
    internal suspend fun offerHeartbeat(
        offer: HeartbeatOffer,
        prepareRotation: (suspend () -> Unit)? = null,
        publishRotation: (() -> Unit)? = null,
    ): Boolean {
        val id = offer.id
        val rotating = prepareRotation != null
        require(rotating == (publishRotation != null))
        if (sessionManager.get(id)?.hasGenerationWork == true || stopped(id)) return false
        val stored = conversationRepo.getConversationById(id) ?: return false
        if (!offer.allowed(stored, settingsStore.settingsFlow.value, InboxState(), stopped(id),
                busy = false, waiting = workspaceWaiting(id), rotating = rotating)) return false
        return withLoadedSession(id, createIfMissing = false) { session ->
            receiptLock(id).withLock {
                val snapshot = session.state.value
                fun idle() = session.existsInDatabase && session.state.value === snapshot &&
                    (rotating || !session.maxContextReached()) && offer.allowed(snapshot, settingsStore.settingsFlow.value,
                        session.inbox.state.value, stopped(id), session.hasGenerationWork, false, rotating)
                suspend fun blocked() = !idle() || draftStore.load(id) != null ||
                    !subAgentResultStore.peekDeliverable(id).isEmpty ||
                    !subAgentResultStore.peekFailureNotices(id).isEmpty ||
                    !subAgentResultStore.peekWakeIntents(id).isEmpty || workspaceWaiting(id)
                if (blocked()) return@withLock false
                if (prepareRotation != null) {
                    prepareRotation()
                    if (blocked()) return@withLock false
                }
                currentCoroutineContext().ensureActive()
                synchronized(session) {
                    if (!idle()) return@synchronized false
                    if (publishRotation != null) {
                        publishRotation()
                        return@synchronized true
                    }
                    val job = launchGenerationJob(id) {
                        val owner = currentCoroutineContext()[Job]
                        if (workspaceWaiting(id)) throw CancellationException("心跳等待工作区")
                        currentCoroutineContext().ensureActive()
                        session.tryUpdate { live ->
                            if (live !== snapshot || !session.existsInDatabase || !offer.allowed(live,
                                    settingsStore.settingsFlow.value, session.inbox.state.value, stopped(id),
                                    session.getJob() !== owner, false)) null
                            else live.copy(messageNodes = live.messageNodes + offer.notice.toMessageNode())
                        } ?: throw CancellationException("心跳条件已变化")
                        session.flush()
                        runTurn(session, origin = GenerationRunOrigin.NOTICE, heartbeat = offer)
                        _generationDoneFlow.emit(id)
                    }
                    session.setJob(job, cancelPrevious = false)
                    true
                }
            }
        }
    }

    // Direct native gesture only. Never queue, invoke the model, issue a permit or resume old work.
    internal fun endReviewedBatch(
        shown: Conversation, content: List<UIMessagePart>, owner: StateFlow<Conversation>,
    ): Boolean {
        val session = sessionManager.get(shown.id) ?: return false
        synchronized(session) {
            if (session.movingFolder || !session.isInitialized || session.hasGenerationWork ||
                session.submittingMessage != null) return false
            session.tryUpdate { live ->
                if (sessionManager.get(shown.id) !== session || session.state !== owner) null
                else live.endReviewedBatch(content, shown)
            } ?: return false
            session.inbox.pause()
        }
        appScope.launch {
            try { session.flush() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { addError(e, shown.id) }
        }
        return true
    }

    fun sendMessage(
        conversationId: Uuid,
        content: List<UIMessagePart>,
        answer: Boolean = true,
        interject: Boolean = false,
        notice: Boolean = false,
    ): Boolean {
        if (content.isEmptyInputMessage()) return false
        val session = sessionManager.getOrCreate(conversationId)
        return synchronized(session) {
            if (session.movingFolder || session.generationSlotReserved) return@synchronized false
            if (blockedConfig(session)) return@synchronized false
            val stop = session.state.value.currentMessages.toolStopReason()
            if (stop != null && !session.hasGenerationWork) {
                reviewError(conversationId, stop)
                return@synchronized false
            }
            if (session.maxContextReached() && !autoCompressEnabled(session)) {
                reportContextLimit(conversationId)
                return@synchronized false
            }
            if (interject && (!session.isInitialized || session.state.value.isAwaitingToolApproval)) {
                addError(IllegalStateException("请等待加载完成并明确处理提问或审批，未发送"), conversationId)
                return@synchronized false
            }
            // 关掉消息队列后，用户消息一条都不进队列：能发就当场发，发不了就拒绝，
            // 由调用方把内容留在输入框里（语音消息和系统回投也走这里，见 sendWithoutQueue）
            if (!settingsStore.settingsFlow.value.enableMessageQueue) {
                return@synchronized sendWithoutQueue(session, content, answer, notice)
            }
            if (interject) {
                session.inbox.enqueueFirst(content, answer, notice = notice)
                session.inbox.resume()
                val job = session.getJob()
                if (job != null) {
                    // 取消后 onSessionGenerationFinished 会立刻派发队首
                    job.cancel()
                } else {
                    dispatchInbox(conversationId)
                }
                return@synchronized true
            }
            if (session.inbox.state.value.messages.isEmpty()) session.inbox.resume()
            session.inbox.enqueue(content, answer, notice = notice)
            dispatchInbox(conversationId)
            return@synchronized true
        }
    }

    /**
     * 消息队列关闭时的发送：不排队等这一轮结束。
     *
     * - 正在生成或压缩上下文：打断当前任务，立刻发（压缩随这一轮一起取消）
     * - 等待工具审批：拒绝隐式打断
     * - 系统回投（子代理结果）：不是用户输入，忙时交回调用方保留，不为它打断任何东西
     * - 其余情况：立即派发
     */
    private fun sendWithoutQueue(
        session: ConversationSession,
        content: List<UIMessagePart>,
        answer: Boolean,
        notice: Boolean,
    ): Boolean {
        val conversationId = session.id
        val inbox = session.inbox.state.value
        // 队列暂停又还压着旧消息时新消息根本派发不出去（takeNext 直接返回 null）：
        // 拒绝并把内容留在输入框里，不能假装受理
        if (!notice && inbox.paused && inbox.messages.isNotEmpty()) {
            reportUnqueueableSend(conversationId, R.string.chat_page_voice_resume_queue)
            return false
        }
        return when (decideUnqueuedSend(
            notice = notice,
            hasJob = session.hasGenerationWork,
            awaitingApproval = session.state.value.isAwaitingToolApproval,
        )) {
            UnqueuedSend.DeferNotice -> false
            UnqueuedSend.Blocked -> {
                reportUnqueueableSend(conversationId, R.string.chat_page_voice_tool_approval)
                false
            }

            UnqueuedSend.Interrupt -> {
                // 排在队尾：关掉队列后连发两条时顺序不能反过来，旧消息也按提交顺序先走
                session.inbox.enqueue(
                    parts = content,
                    answer = answer,
                    notice = notice,
                    sentWithoutQueue = true,
                )
                session.inbox.resume()
                val job = session.getJob()
                if (job != null) {
                    // 取消后 onSessionGenerationFinished 会立刻派发队首
                    job.cancel()
                } else {
                    dispatchInbox(conversationId)
                }
                true
            }

            UnqueuedSend.Dispatch -> {
                if (session.inbox.state.value.messages.isEmpty()) session.inbox.resume()
                session.inbox.enqueue(content, answer, notice = notice)
                dispatchInbox(conversationId)
                true
            }
        }
    }

    /** 关闭消息队列后，发送被当前状态挡住：说明原因，内容留给调用方。 */
    private fun reportUnqueueableSend(conversationId: Uuid, @StringRes message: Int) {
        addError(
            error = IllegalStateException(context.getString(message)),
            conversationId = conversationId,
            title = context.getString(R.string.error_title_operation),
        )
    }

    /** 子代理结束时更新任务树状态；会话可能已经被回收，因此从数据库重新加载。 */
    suspend fun updateSubAgentState(conversationId: Uuid, state: String) {
        withLoadedSession(conversationId, createIfMissing = false) { session ->
            session.update { it.copy(subAgentState = state) }
            session.flush()
        }
    }

    // A temporary random tag follows only this live session, never serialized with chat data.
    private val incidentTags = java.util.WeakHashMap<ConversationSession, Int>()
    private fun incidentTag(session: ConversationSession) = synchronized(incidentTags) {
        incidentTags.getOrPut(session) { kotlin.random.Random.nextInt(1, Int.MAX_VALUE) }
    }

    private fun diaryOwner(session: ConversationSession) = session.state.value.parentConversationId?.let {
        me.rerere.rikkahub.ChildOwner(it, session.id)
    }

    private fun observeSession(session: ConversationSession, signal: Signal) {
        if (!RuntimeDiary.view.value.enabled) return
        runCatching { RuntimeDiary.recordChild(signal, incidentTag(session), diaryOwner(session)) }
    }

    /**
     * 子代理会话每跑完一轮就把这一轮的结果投回父会话。
     *
     * 一轮就是一次生成任务；被子代理回传的结果触发的新一轮同样会走到这里，所以中间层不会只回传第一次。
     * 只在生成任务的完成回调里触发，一个任务只完成一次，因此天然不会重复投递。
     */
    private suspend fun reportSubAgentRound(session: ConversationSession, cause: Throwable?, completed: Pair<Uuid, ParentWake>?) {
        val conversation = session.state.value
        val parentConversationId = conversation.parentConversationId ?: return
        val messages = conversation.currentMessages
        val turnStart = messages.indexOfLast { it.role == MessageRole.USER && !it.isContextCheckpoint }
        val answer = messages.asSequence().drop(turnStart + 1)
            .lastOrNull { it.role == MessageRole.ASSISTANT }
            ?.toText()
            ?.trim()
            .orEmpty()
        when (classifySubAgentRound(cause, conversation.isAwaitingToolApproval, answer.isBlank())) {
            SubAgentRoundDisposition.CANCELLED -> {
                setSubAgentState(session, SUB_AGENT_STATE_STOPPED)
                subAgentResultStore.recordAbort(parentConversationId, session.id)
                notifySubAgentNoResult(session, parentConversationId, subAgentFailureReason(cause))
                return
            }
            SubAgentRoundDisposition.FAILED -> {
                observeSession(session, when (cause) {
                    is me.rerere.ai.agent.ToolReviewRequired -> Signal.CHILD_GATE
                    is java.net.SocketTimeoutException -> Signal.CHILD_TIMEOUT
                    is java.io.IOException -> Signal.CHILD_IO
                    else -> Signal.CHILD_FAILED
                })
                setSubAgentState(session, SUB_AGENT_STATE_FAILED)
                subAgentResultStore.recordAbort(parentConversationId, session.id)
                notifySubAgentNoResult(session, parentConversationId, subAgentFailureReason(cause))
                return
            }
            SubAgentRoundDisposition.AWAITING_APPROVAL -> {
                // 待审批不是终止，也不记 abort：用户批准后正常完成仍应回传这一轮。
                setSubAgentState(session, SUB_AGENT_STATE_WAITING_APPROVAL)
                notifySubAgentNoResult(
                    session,
                    parentConversationId,
                    "it is still waiting for a tool approval; this is not a terminal failure",
                )
                return
            }
            SubAgentRoundDisposition.EMPTY_RESULT -> {
                observeSession(session, Signal.CHILD_EMPTY)
                setSubAgentState(session, SUB_AGENT_STATE_FAILED)
                subAgentResultStore.recordAbort(parentConversationId, session.id)
                notifySubAgentNoResult(session, parentConversationId, "it produced no text")
                return
            }
            SubAgentRoundDisposition.COMPLETED -> Unit
        }
        setSubAgentState(session, SUB_AGENT_STATE_COMPLETED)
        observeSession(session, Signal.CHILD_DONE)
        val round = conversation.currentMessages.count { message ->
            message.role == MessageRole.USER && !message.isContextCheckpoint
        }
        val assistantName = subAgentLabel(settingsStore.awaitLoaded().getStoredAssistantOf(conversation))
        val result = formatSubAgentRoundResult(assistantName, session.id, round, answer)
        val receipt = resultReceipt(session.id, messages.last { it.role == MessageRole.ASSISTANT }.id)
        val awaited = subAgentWaits.complete(session.id, result)
        if (!awaited || !rememberClaim(parentConversationId, session.id, result, resultId = receipt)) {
            val ticket = completed?.takeIf { it.first == messages.lastOrNull()?.id }?.second
            if (ticket != null) freshReceipts[receipt.toString()] = ticket
            try {
                deliverSubAgentResult(parentConversationId, session.id, result, receipt)
            } finally {
                freshReceipts.remove(receipt.toString())
            }
        }
    }

    /**
     * 无正文结局/待审批提示：先给通知一个稳定 ID 并落盘，再叫醒等待者。
     * 等待者接走不代表已经消费；父回合 finishGeneration 落库后才确认这份通知。
     * 没人接走时直接持久化为可见 Notice，不为了通知在后台开模型轮次。
     */
    private suspend fun notifySubAgentNoResult(
        session: ConversationSession,
        parentConversationId: Uuid,
        reason: String,
    ) {
        val assistantName = subAgentLabel(settingsStore.awaitLoaded().getStoredAssistantOf(session.state.value))
        val text = formatSubAgentRoundFailure(assistantName, session.id, reason)
        val notice = PendingSubAgentFailureNotice(session.id.toString(), text)
        if (!subAgentResultStore.appendFailureNotice(parentConversationId, notice)) {
            // 这种存储失败无法提供重启保证；不能用内存叫醒冒充可靠投递。
            Log.e(TAG, "sub agent notice: durable queue write failed for $parentConversationId")
        }
        val awaited = failSubAgentWaiter(session, text)
        if (awaited && rememberClaim(parentConversationId, session.id, text, Uuid.parse(notice.id))) return
        flushSubAgentResults(parentConversationId)
    }

    /** 子代理没跑出结果：叫醒工具调用里的等待者；返回有没有等待者接走这份回执 */
    private fun failSubAgentWaiter(session: ConversationSession, text: String): Boolean =
        subAgentWaits.complete(session.id, text)

    /** 改任务树上的状态；会话被回收或还没加载时只记一条日志，不影响对话本身 */
    private suspend fun setSubAgentState(session: ConversationSession, state: String) {
        if (session.state.value.subAgentState == state) return
        try {
            session.update { it.copy(subAgentState = state) }
            session.flush()
            // 角标事件在真实落库后发射：消费方按序号只消费一次，按子会话 ID 去重计数。
            // 每次发射同步落进 subAgentRoundEventsSnapshot：角标作用域重建（UI 后台才订阅、
            // 切根 flatMapLatest 重启）时从快照恢复，不靠无 replay 的 SharedFlow
            if (session.state.value.parentConversationId != null && state != SUB_AGENT_STATE_WAITING_APPROVAL) {
                val rootId = resolveRootConversationId(session.id) ?: return
                val event = SubAgentRoundEvent(
                    childId = session.id,
                    completed = state == SUB_AGENT_STATE_COMPLETED,
                    sequence = subAgentEventSequence.incrementAndGet(),
                    rootId = rootId,
                    occurredAtMillis = android.os.SystemClock.elapsedRealtime(),
                )
                // Keep at most one successful and one failed outcome per child, not an
                // unbounded log of continuation rounds. The latest real timestamps survive
                // UI subscription changes; no replay restarts the three-second timer.
                _subAgentRoundEventsSnapshot.update { previous ->
                    val newer = previous.any {
                        it.childId == event.childId && it.completed == event.completed && it.sequence > event.sequence
                    }
                    if (newer) previous else previous.filterNot {
                        it.childId == event.childId && it.completed == event.completed
                    } + event
                }
                _subAgentRoundEvents.tryEmit(event)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "set sub agent state failed: ${session.id}", e)
        }
    }

    // ---- background 子代理的结果投递 ----

    // Every trigger waits its turn, including a completion arriving during a suspending flush.
    private val receiptLocks = Array(64) { kotlinx.coroutines.sync.Mutex() }
    private fun receiptLock(id: Uuid) = receiptLocks[id.hashCode() and 63]
    private val injecting = ConcurrentHashMap<Uuid, Set<String>>()
    private val wakeLedger = SubAgentWakeLedger()
    private val receiptStops by lazy { context.getSharedPreferences("sub-agent-stops", 0) }
    private fun stopped(id: Uuid) = receiptStops.getBoolean(id.toString(), false)
    private fun resumeReceipts(id: Uuid) {
        if (stopped(id)) receiptStops.edit().remove(id.toString()).apply()
    }
    // A transient read must not turn a later background receipt into permission to spend.
    private val interactive = java.util.Collections.synchronizedMap(
        java.util.WeakHashMap<ConversationSession, Boolean>())

    init {
        // 进程被杀时还有子代理结果没投递出去：启动后补投一次，否则整条子代理链会停在这一层。
        // 放在这里而不是类开头：补投链路要用 sessionManager 和上面这个集合，属性还没初始化就会被
        // 协程撞上（虽然 Dispatchers.Main 的 launch 通常会延后，但不能靠调度时序兜底）
        appScope.launch {
            settingsStore.awaitLoaded()
            resumePendingSubAgentResults()
        }
    }

    /**
     * Unloaded parents get durable receipts; loading alone never permits an automatic main turn.
     */
    suspend fun deliverSubAgentResult(
        parentConversationId: Uuid,
        childConversationId: Uuid,
        result: String,
        receipt: Uuid = Uuid.random(),
    ) {
        if (!subAgentResultStore.append(parentConversationId, childConversationId, result, receipt)) {
            Log.e(TAG, "deliver sub agent result: not persisted for $parentConversationId")
        }
        flushSubAgentResults(parentConversationId)
    }

    /**
     * await_sub_agent 用：取走某条子会话最早一段还没回传的结果。
     *
     * 取走就算回传（这一段不再当通知投递，账同时 -1）。父回合在这之后被打断、工具输出没落库时，
     * 会按 [claimedInRound] 里这条记录把正文退回待回传，两头都不丢。
     */
    suspend fun takePendingSubAgentResult(
        parentConversationId: Uuid,
        childConversationId: Uuid,
    ): String? = receiptLock(parentConversationId).withLock {
        withContext(NonCancellable) {
            val excluded = injecting[parentConversationId].orEmpty() +
                residentChat(parentConversationId)?.receiptIds().orEmpty()
            val taken = subAgentResultStore.takeReceipt(parentConversationId, childConversationId, excluded)
                ?: return@withContext null
            val id = Uuid.parse(taken.id)
            if (!rememberClaim(parentConversationId, childConversationId, taken.text, resultId = id)) {
                subAgentResultStore.append(parentConversationId, childConversationId, taken.text, id)
                return@withContext null
            }
            taken.text
        }
    }

    // 这一轮生成里交给 await_sub_agent 的那几份：正常结束就算送到，被打断就退回待回传
    private val claimedInRound = mutableMapOf<Uuid, MutableSet<SubAgentClaim>>()

    /**
     * 记一笔「这一份已经交给父会话」，返回能不能记。
     *
     * 「父回合还在跑」的判断和 [takeClaims] 在同一把锁里：父回合收尾时把整份账取走，
     * 这里要么在取走之前记上（那一轮被打断时会把它退回队列），要么看到回合已经结束、改成入队。
     * 不这样的话，一份结果可能落在结账之后，既没人接管、也不会补投。
     */
    private fun rememberClaim(
        parentConversationId: Uuid,
        childConversationId: Uuid,
        text: String,
        noticeId: Uuid? = null,
        resultId: Uuid = Uuid.random(),
    ): Boolean = synchronized(claimedInRound) {
            if (sessionManager.get(parentConversationId)?.isGenerating != true) {
                return@synchronized false
            }
            claimedInRound.getOrPut(parentConversationId) { mutableSetOf() }
                .add(SubAgentClaim(childConversationId, text, noticeId, resultId,
                    residentChat(parentConversationId)?.executedHandoffs().orEmpty()))
            true
        }

    private fun takeClaims(parentConversationId: Uuid): Set<SubAgentClaim> =
        synchronized(claimedInRound) { claimedInRound.remove(parentConversationId) }.orEmpty()

    /**
     * 进程重启后的补投。
     *
     * 待投递的结果已经从内存挪到文件里，重启后不会自己消失；这里按会话把它们再送一次，
     * 否则中间层子代理收到孙代理结果也接不上下一轮，整条链停在那里。
     * 普通会话立即补可见回执；冷启动不为普通成功回执启动模型。
     */
    private suspend fun resumePendingSubAgentResults() {
        subAgentResultStore.listAll().forEach { conversationId ->
            try {
                // 在启动恢复前持久化计数；即使紧接着再次被 kill，也不会超过一次恢复。
                val recoverable = subAgentResultStore.markWakeRecovery(conversationId)
                // 第二次及以后启动 recoverable 为空：只补可见状态，不再自动恢复同一唤起。
                flushSubAgentResults(conversationId, recoverable.ids.toSet())
            } catch (e: CancellationException) {
                // AppScope 被取消时别再把剩下的会话跑一遍、每个记一条 warn
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "resume sub agent results failed: $conversationId", e)
            }
        }
    }

    private suspend fun flushSubAgentResults(
        conversationId: Uuid,
        allowedWakeIds: Set<Uuid>? = null,
    ) {
        receiptLock(conversationId).withLock {
            val pending = subAgentResultStore.peekDeliverable(conversationId)
            val failures = subAgentResultStore.peekFailureNotices(conversationId)
            val before = subAgentResultStore.peekWakeIntents(conversationId)
            if (pending.isEmpty && failures.isEmpty && before.isEmpty) return@withLock
            try {
                withLoadedSession(conversationId, createIfMissing = false) { session ->
                    if (!session.existsInDatabase) {
                        if (!session.hasGenerationWork) subAgentResultStore.clear(conversationId)
                        return@withLoadedSession
                    }
                    if (session.hasGenerationWork || session.state.value.receiptBlocked()) return@withLoadedSession
                    if (nativeRun(conversationId)?.phase?.fenced == true) return@withLoadedSession
                    if (!session.readyForReceipts() || stopped(conversationId)) return@withLoadedSession
                    persistSubAgentFailureNotices(session, failures)
                    persistSuccessReceipts(session, subAgentResultStore, pending)
                    if (!session.readyForReceipts() || stopped(conversationId)) return@withLoadedSession
                    val chat = session.state.value
                    val eligible = wakeLedger.eligible(conversationId, subAgentResultStore.peekWakeIntents(conversationId))
                    // A later user/assistant turn owns its history; never launch on a stale branch.
                    val visible = chat.currentMessages.takeLastWhile {
                        it.isSubAgentNotice || it.parts.singleOrNull() is UIMessagePart.Notice
                    }.mapTo(hashSetOf()) { it.id.toString() }
                    val wakes = SubAgentWakeBatch(eligible.intents.filter { intent ->
                        if (intent.success) !intent.attempted && intent.id in visible &&
                            successTurnAllowed(chat, interactive[session] == true, allowedWakeIds != null)
                        else allowedWakeIds == null || Uuid.parse(intent.id) in allowedWakeIds
                    })
                    if (!wakes.isEmpty) {
                        startSubAgentReceiptTurn(session, wakes)
                    } else if (chat.parentConversationId == null && interactive[session] != true &&
                        backgroundIdle(chat, session.inbox.state.value, stopped(conversationId), allowedWakeIds != null)) {
                        // Only this live delivery window. Never replay a disk-only, attempted or unrelated tail.
                        val fresh = eligible.intents.filter { it.success && !it.attempted && it.id in visible }
                        val batch = fresh.mapNotNull { intent ->
                            freshReceipts[intent.id]?.takeIf { it.child.toString() == intent.childConversationId }
                                ?.let { intent.id to it }
                        }.toMap()
                        if (batch.isNotEmpty() && batch.keys == visible && batch.size == fresh.size &&
                            validBackground(session, batch)) {
                            startSubAgentReceiptTurn(session, SubAgentWakeBatch(fresh), batch)
                        }
                    }
                }
            } catch (_: NotFoundException) {
                subAgentResultStore.clear(conversationId)
            }
        }
    }

    private suspend fun persistSubAgentFailureNotices(
        session: ConversationSession,
        pending: SubAgentFailureNoticeBatch,
    ) = persistSubAgentFailureNotices(
        session = session,
        store = subAgentResultStore,
        pending = pending,
        title = context.getString(R.string.chat_message_sub_agent_notice_title),
        framing = SUB_AGENT_NOTICE_FRAMING,
    )


    /** Enqueue immediately; the result belongs to this item even after edits or later turns. */
    fun enqueueVoiceMessage(conversationId: Uuid, text: String): Deferred<String?> {
        val session = sessionManager.getOrCreate(conversationId)
        val reply = CompletableDeferred<String?>()
        synchronized(session) {
            check(!session.movingFolder) { "正在移动会话" }
            check(text.isNotBlank()) { context.getString(R.string.chat_page_voice_empty) }
            if (session.isInitialized) settingsStore.settingsFlow.value.requestFailure(session.state.value)?.let { error(it) }
            check(!session.inbox.state.value.paused || session.inbox.state.value.messages.isEmpty()) {
                context.getString(R.string.chat_page_voice_resume_queue)
            }
            check(!session.maxContextReached()) {
                context.getString(R.string.chat_page_context_limit_reached)
            }
            // 关闭队列时语音同样不许排队：生成中、等审批都和打字发送一样直接打断
            val queueEnabled = settingsStore.settingsFlow.value.enableMessageQueue
            if (!queueEnabled) {
                session.inbox.enqueue(
                    parts = listOf(UIMessagePart.Text(text)),
                    reply = reply,
                    sentWithoutQueue = true,
                )
                session.inbox.resume()
                val job = session.getJob()
                if (job != null) {
                    // 取消后 onSessionGenerationFinished 会立刻派发队首
                    job.cancel()
                } else {
                    dispatchInbox(conversationId)
                }
                return reply
            }
            check(!session.state.value.isAwaitingToolApproval) {
                context.getString(R.string.chat_page_voice_tools_before_resume)
            }
            if (session.inbox.state.value.messages.isEmpty()) session.inbox.resume()
            session.inbox.enqueue(listOf(UIMessagePart.Text(text)), reply = reply)
            dispatchInbox(conversationId)
        }
        return reply
    }

    /**
     * 放入一条运行时通知，例如后台命令结束。
     * 正在生成时这一轮在下一步请求模型前取走；空闲时主动开一轮，不用等用户再发消息。
     */
    fun postNotice(conversationId: Uuid, key: String, notice: UIMessagePart.Notice) {
        sessionManager.getOrCreate(conversationId).inbox.post(key, notice)
        dispatchInbox(conversationId)
    }

    /**
     * Submit pure-text live steering without dispatching, cancelling, or changing the ordinary inbox.
     * Idle submissions stay NOT_USED until the user explicitly arms next-message delivery or retry.
     */
    suspend fun addLiveGuidance(
        conversationId: Uuid,
        content: String,
        persistent: Boolean = false,
    ): Boolean {
        val text = content.trim()
        if (text.isEmpty()) return false
        return withLoadedSession(conversationId) { session ->
            val settings = settingsStore.awaitLoaded()
            session.updateMetadataChecked(
                transform = { latest ->
                    val bound = latest.bindConfig(settings)
                    val config = checkNotNull(bound.config)
                    val runId = session.generationRunId
                    bound.copy(
                        config = config.withLiveGuidanceEntries(
                            config.liveGuidanceEntries() + LiveGuidance(
                                content = text,
                                mode = if (persistent) LiveGuidanceMode.PERSISTENT else LiveGuidanceMode.TEMPORARY,
                                delivery = if (runId == null) {
                                    LiveGuidanceDelivery.NOT_USED
                                } else {
                                    LiveGuidanceDelivery.WAITING
                                },
                                runId = runId,
                                finishLocked = runId == null,
                            )
                        )
                    )
                },
                persist = conversationRepo::updateConversationConfig,
            )
        }
    }

    /** Explicit target value avoids stale rapid-toggle snapshots; the card keeps the same ID. */
    suspend fun setLiveGuidancePersistence(
        conversationId: Uuid,
        guidanceId: Uuid,
        persistent: Boolean,
    ): Boolean = withLoadedSession(conversationId) { session ->
        session.mutateLiveGuidance(guidanceId) { current ->
            current.withPersistence(persistent, session.generationRunId)
        }
    }

    /** Cancel exactly the displayed card, only if its pending request has not claimed it. */
    suspend fun cancelLiveGuidance(conversationId: Uuid, target: LiveGuidanceActionTarget): Boolean =
        withLoadedSession(conversationId) { session ->
            session.swipeLiveGuidance(target, defer = false, persist = conversationRepo::updateConversationConfig)
        }

    /**
     * Convert an unclaimed or missed card to one standalone USER turn. The ordinary inbox dispatcher
     * starts it immediately when idle or after the active job finishes; no active job is cancelled.
     */
    suspend fun armLiveGuidanceForNextMessage(conversationId: Uuid, target: LiveGuidanceActionTarget): Boolean =
        withLoadedSession(conversationId) { session ->
            // A caller disappearing during the metadata write must not strand an admitted idle item.
            withContext(NonCancellable) {
                val transferred = session.transferLiveGuidanceToInbox(
                    target = target,
                    admit = { synchronized(session) { canEnqueueAfterCurrent(session) } },
                    enqueue = { text ->
                        synchronized(session) {
                            enqueueAfterCurrentAdmitted(
                                session,
                                listOf(UIMessagePart.Text(text)),
                                liveGuidanceTransfer = true,
                            )
                        }
                    },
                    persist = conversationRepo::updateConversationConfig,
                )
                if (transferred) dispatchInbox(conversationId)
                transferred
            }
        }

    /** Explicit retry has the same standalone-user semantics as the card's next-round action. */
    suspend fun retryLiveGuidance(conversationId: Uuid): Boolean = withLoadedSession(conversationId) { session ->
        val target = session.state.value.config?.liveGuidanceEntries()
            ?.lastOrNull { it.delivery == LiveGuidanceDelivery.NOT_USED }?.actionTarget
        target != null && armLiveGuidanceForNextMessage(conversationId, target)
    }

    /** Atomic config-only mutation; message nodes, approvals and queue state are not rewritten. */
    private suspend fun ConversationSession.mutateLiveGuidance(
        transform: (List<LiveGuidance>) -> List<LiveGuidance>,
    ): Boolean {
        var changed = false
        val retained = updateMetadataChecked(
            transform = { latest ->
                val config = latest.config ?: return@updateMetadataChecked latest
                val previous = config.liveGuidanceEntries()
                val updated = transform(previous).distinctBy { it.id }
                if (updated == previous) {
                    latest
                } else {
                    changed = true
                    latest.copy(config = config.withLiveGuidanceEntries(updated))
                }
            },
            persist = conversationRepo::updateConversationConfig,
        )
        return changed && retained
    }

    private suspend fun ConversationSession.mutateLiveGuidance(
        guidanceId: Uuid,
        transform: (LiveGuidance) -> LiveGuidance,
    ): Boolean = mutateLiveGuidance { entries ->
        entries.map { current -> if (current.id == guidanceId) transform(current) else current }
    }

    /**
     * Run-finish archival: a delivered note leaves the composer card and becomes an anchored history
     * entry in the same atomic config write. Missed notes are only finish-locked, never archived.
     */
    private suspend fun ConversationSession.finishLiveGuidanceRun(runId: Uuid) {
        val replyId = replyMessageId.value
        updateMetadataChecked(
            transform = { latest ->
                val config = latest.config ?: return@updateMetadataChecked latest
                val updated = config.finishLiveGuidance(runId) { latest.liveGuidanceAnchor(replyId) }
                if (updated == config) latest else latest.copy(config = updated)
            },
            persist = conversationRepo::updateConversationConfig,
        )
    }

    private suspend fun ConversationSession.acknowledgeLiveGuidance(runId: Uuid, guidanceIds: List<Uuid>) {
        if (generationRunId != runId) return
        val ids = guidanceIds.toSet()
        // Mark the whole captured ID set in memory before one persistence call. If that call throws,
        // no later ID loses its delivery bookkeeping and the dirty state remains available for flush.
        withContext(NonCancellable) {
            mutateLiveGuidance { entries ->
                entries.map { current ->
                    if (generationRunId == runId && current.id in ids) {
                        current.acknowledgeDelivery(runId)
                    } else {
                        current
                    }
                }
            }
        }
    }

    /**
     * 加入一条引导。
     *
     * 单轮的在下一个工具间隙插一次就从收件箱删掉；多轮的每一批工具之后都会再插一次，直到 [removeGuidance]。
     * 生成中加进去的，这一轮的下一步就能看到；空闲时加进去的，等下一轮真正跑起工具再插——
     * 它管的是「跑到一半改方向」，不是「代替下一条消息」。
     */
    fun addGuidance(
        conversationId: Uuid,
        content: String,
        title: String = "",
        mode: GuidanceMode = GuidanceMode.SINGLE,
    ) {
        if (content.isBlank()) return
        sessionManager.getOrCreate(conversationId).inbox.addGuidance(
            Guidance(title = title.trim(), content = content.trim(), mode = mode),
        )
    }

    fun setGuidanceMode(conversationId: Uuid, guidanceId: Uuid, mode: GuidanceMode) {
        sessionManager.getOrCreate(conversationId).inbox.setGuidanceMode(guidanceId, mode)
    }

    fun removeGuidance(conversationId: Uuid, guidanceId: Uuid) {
        sessionManager.getOrCreate(conversationId).inbox.removeGuidance(guidanceId)
    }

    /**
     * 这一批要插进本轮的合成工具调用。
     *
     * 通知排在最前，清单居中，引导排在最后——模型最后读到的是用户新给的指令。
     * 清单每一批都补一份（模型这一批刚写过清单时跳过），不受引导间隔约束；
     * 它带的是当前进度，不是一次性指令。
     *
     * [current] 为 null 表示这是一轮的第一步，模型还没动过手。这时只放通知，不插引导和清单：
     * 否则回答开头会凭空出现一条工具调用，而引导本来该出现在「跑到一半」的时候。
     *
     * 引导按助手上的 [guidanceInterval] 隔步插：1 是每步都插，4 是每四步插一次。
     * 步号记在合成调用的参数里，按 [UIMessage.stepCount] 的差值算；还没插过的这一步立刻插。
     * 间隔只挡多轮引导，单轮的当批就插——它只有一次机会。
     */
    private suspend fun ConversationSession.takeInjectionParts(
        previousPlan: List<TodoItem>,
        current: UIMessage?,
        assistant: Assistant,
    ): List<UIMessagePart> {
        val parts = mutableListOf<UIMessagePart>()
        parts += inbox.takeNotices()
        // 子代理结果也在这里进来：父会话正在跑的时候，结果不该等到这一轮收尾才被看到
        parts += takeSubAgentNotices()
        if (current == null) return parts
        // 上下文超限后这一步会重装，[appendPendingParts] 会被再调一次；末尾还是上一次插进去的合成调用，
        // 说明中间没有跑过新的工具批次，这一批已经在消息里了
        if (current.parts.lastOrNull()?.isInjectedTool() == true) return parts

        val step = current.stepCount ?: 0

        val latest = state.value.todos
        if (assistant.todoReminderEnabled && (latest.isNotEmpty() || previousPlan.isNotEmpty())) {
            val changed = previousPlan != latest
            val revision = planRevision(latest)
            val fresh = current.getTools().lastOrNull { it.toolName in setOf("todo_write", "todo_update", "todo_append", "todo_edit") }
            if (changed && fresh?.matchesPlan(revision) != true) {
                val old = previousPlan.associateBy { it.id }
                val changedRows = latest.filter { old[it.id] != it }
                val removed = previousPlan.mapNotNull { it.id }.toSet() - latest.mapNotNull { it.id }.toSet()
                val delta = "Plan changed: ${changedRows.size} updated, ${removed.size} removed. " +
                    "Removed IDs: ${removed.take(10)}. Recheck via todo_read.\n" +
                    me.rerere.rikkahub.utils.JsonInstant.encodeToString(changedRows.take(5)) + "\n"
                val tool = todoReminderToolPart(latest.ifEmpty { previousPlan }, step)
                if (tool != null) {
                    val body = if (latest.isEmpty()) "Plan cleared. Do not resume previous tasks.\nplanRevision=$revision"
                        else delta + (tool.output.first() as UIMessagePart.Text).text
                    parts += tool.copy(output = listOf(UIMessagePart.Text(body)))
                }
            } else if (!changed && latest.hasActiveTodo() && current.todoReminderDue(assistant.todoReminderInterval, revision)) {
                todoReminderToolPart(latest, step)?.let { parts += it }
            }
        }

        // 引导按助手的插入间隔走；单轮的不等，它只有一次机会，当批就该生效
        val sinceLastGuidance = current.stepsSinceLastGuidance()
        val repeatingDue = sinceLastGuidance == null ||
            sinceLastGuidance >= assistant.guidanceInterval.coerceIn(1, 4)
        inbox.takeGuidances(includeRepeating = repeatingDue).forEach { guidance ->
            parts += guidanceToolPart(guidance, step)
        }
        return parts
    }

    /** 这一批该不该补清单：刚写完清单不补，间隔没到也不补 */
    private fun UIMessage.todoReminderDue(interval: Int, revision: String): Boolean {
        if (parts.asReversed().takeWhile { it is UIMessagePart.Tool }.filterIsInstance<UIMessagePart.Tool>()
                .any { it.matchesPlan(revision) && !it.isInjectedTool() }) return false
        // The prior reminder is still present in this generation. Do not store another full copy.
        if (getTools().lastOrNull { it.isInjectedTool() && it.toolName == "todo_reminder" }?.matchesPlan(revision) == true) return false
        val sinceLast = stepsSinceLastTodoReminder()
        return sinceLast == null || sinceLast >= interval.coerceIn(1, 4)
    }

    /**
     * 父会话正在这一轮里跑时，把子代理回传结果直接插进这一步。
     *
     * 走 Notice 而不是合成工具调用：它和后台命令结束是同一类运行时事件，展开后是一条
     * 合成 user 消息，位置就在工具结果之后。框架语要跟着正文一起发，模型才知道这不是用户说的。
     *
     * Keep the queue until MessageUpdated actually contains the stable part and flush succeeds.
     */
    private suspend fun ConversationSession.takeSubAgentNotices(): List<UIMessagePart.Notice> =
        receiptLock(id).withLock {
            if (!existsInDatabase || inbox.state.value.paused || stopped(id) ||
                state.value.isAwaitingToolApproval || nativeRun(id)?.phase?.fenced == true) return@withLock emptyList()
            // 先 update + flush，再 commit；持久节点由稳定 UIMessage.id 去重。
            // 活动轮次的 target.history 是轮次开始时的快照，持久节点不会自动进入本次模型请求；
            // 必须把同一批异常 Notice 作为注入部分交给 takeInjectionParts，落库不等于模型已读到。
            val failures = subAgentResultStore.peekFailureNotices(id)
            persistSubAgentFailureNotices(this, failures)
            val failureNotices = subAgentFailureNoticeParts(
                failures,
                context.getString(R.string.chat_message_sub_agent_notice_title),
            )
            val pending = subAgentResultStore.peekDeliverable(id)
            val seen = state.value.receiptIds() + injecting[id].orEmpty()
            val fresh = pending.ids.indices.filter { pending.ids[it] !in seen }
            if (fresh.isEmpty()) return@withLock failureNotices
            injecting[id] = injecting[id].orEmpty() + fresh.map { pending.ids[it] }
            failureNotices + fresh.map { index ->
                UIMessagePart.Notice(
                    id = Uuid.parse(pending.ids[index]),
                    title = context.getString(R.string.chat_message_sub_agent_notice_title),
                    text = SUB_AGENT_NOTICE_FRAMING + "\n" + formatSubAgentResults(listOf(pending.texts[index])),
                )
            }
        }

    private suspend fun confirmInjected(session: ConversationSession) {
        if (!injecting.containsKey(session.id)) return
        receiptLock(session.id).withLock {
            val ids = injecting[session.id] ?: return@withLock
            val present = session.state.value.receiptIds().intersect(ids)
            if (present.isEmpty()) return@withLock
            val durable = session.flush().receiptIds(noticesOnly = true).intersect(present)
            subAgentResultStore.acknowledge(session.id, subAgentResultStore.peekDeliverable(session.id), durable, emptySet(), recordWritten = true)
            val left = ids - durable
            if (left.isEmpty()) injecting.remove(session.id) else injecting[session.id] = left
        }
    }

    /** 会话空闲时从收件箱开始下一轮：先发用户输入，只剩通知时单独开一轮 */
    private fun dispatchInbox(conversationId: Uuid): Job? {
        val session = sessionManager.get(conversationId) ?: return null
        synchronized(session) {
            val canDispatch = canDispatchInbox(
                hasJob = session.hasGenerationWork,
                awaitingApproval = session.state.value.isAwaitingToolApproval,
                queueEnabled = settingsStore.settingsFlow.value.enableMessageQueue ||
                    session.inbox.state.value.messages.any { it.afterCurrent },
                hasUserMessage = session.inbox.state.value.messages.isNotEmpty(),
            )
            if (!canDispatch) return null
            if (session.inbox.state.value.messages.firstOrNull()?.reply == null &&
                session.inbox.state.value.messages.isNotEmpty() && !session.inbox.state.value.paused && blockedConfig(session)) {
                session.inbox.pause()
                return null
            }
            if (session.state.value.currentMessages.toolStopReason() != null) {
                session.inbox.pause()
                return null
            }
            // 队列里还有消息但已经到达 MAX: 暂停队列, 压缩上下文后可以手动恢复
            if (session.inbox.state.value.messages.isNotEmpty() &&
                session.maxContextReached() &&
                !autoCompressEnabled(session)
            ) {
                session.inbox.pause()
                reportContextLimit(conversationId)
                return null
            }
            return when (val next = session.inbox.takeNext() ?: return null) {
                is InboxTurn.Message -> {
                    session.submittingMessage = next.message
                    sendQueuedMessage(session, next.message)
                }

                InboxTurn.Notices -> sendQueuedNotices(session)
            }
        }
    }

    private fun sendQueuedMessage(session: ConversationSession, queued: QueuedMessage): Job {
        val conversationId = session.id
        val wake = launchingChildren.remove(conversationId)
        var published = false
        // 新消息开始初始化前就清掉旧回复，初始化失败或任务启动前取消也不能留下旧预览。
        session.replyMessageId.value = null
        val job = launchGenerationJob(
            conversationId = conversationId,
            keepAliveInBackground = queued.answer,
        ) {
            try {
                ensureInitialized(session)
                checkWorkspace(session)
                session.state.value.currentMessages.toolStopReason()?.let {
                    session.inbox.holdForReview(queued)
                    reviewError(conversationId, it)
                    return@launchGenerationJob
                }
                if (session.state.value.isAwaitingToolApproval) {
                    session.inbox.holdForReview(queued)
                    reportUnqueueableSend(conversationId, R.string.chat_page_voice_tool_approval)
                    return@launchGenerationJob
                }
                if (blockedConfig(session)) {
                    if (queued.reply != null) queued.reply?.completeExceptionally(IllegalStateException("配置有变化，请先在聊天页核对"))
                    else session.inbox.holdForReview(queued)
                    return@launchGenerationJob
                }
                if (!queued.notice) { interactive[session] = true; resumeReceipts(session.id) }
                finishInterruptedPendingTools(session)

                val assistant = settingsStore.awaitLoaded().getStoredAssistantOf(session.state.value)
                val processedContent = queued.parts.replaceUserRegexes(assistant)

                // 添加消息到列表
                val previousIds = session.state.value.currentMessages.mapTo(HashSet()) { it.id }
                // 等待中的通知存成用户消息之前的节点：写进回复的话，重新生成时就丢了。
                // 不回复时留在收件箱，这一轮结束后单独开一轮
                currentCoroutineContext().ensureActive()
                val notices = if (queued.answer) session.inbox.takeNotices() else emptyList()
                session.update {
                    it.copy(
                        messageNodes = it.messageNodes +
                            listOfNotNull(notices.takeIf { n -> n.isNotEmpty() }?.toNoticeNode()) +
                            UIMessage(
                                role = MessageRole.USER,
                                parts = processedContent,
                                isSubAgentNotice = queued.notice,
                            ).toMessageNode(),
                        // 子代理会话每开一轮就回到 running：上一轮之后还会被回传的结果再触发一轮，任务树不该停在「已完成」
                        subAgentState = if (it.parentConversationId != null) SUB_AGENT_STATE_RUNNING else it.subAgentState,
                    )
                }
                // The user node is visible now. A throwing flush may already have committed: never enqueue a duplicate.
                published = true
                session.flush()
                session.submittingMessage = null

                // 开始补全
                val result = if (queued.answer) {
                    runTurn(
                        session,
                        origin = when {
                            queued.notice -> GenerationRunOrigin.NOTICE
                            // The converted card is already the complete USER turn. Legacy armed cards
                            // must wait for a later human submission instead of riding this auto-dispatch.
                            queued.liveGuidanceTransfer -> GenerationRunOrigin.LIVE_GUIDANCE_RETRY
                            else -> GenerationRunOrigin.USER_MESSAGE
                        },
                    )
                } else {
                    null
                }

                if (wake != null && result is TurnResult.Finished && result.reason == AgentFinishReason.Completed &&
                    session.getJob() === currentCoroutineContext()[Job]) {
                    session.state.value.currentMessages.lastOrNull()?.takeIf { it.role == MessageRole.ASSISTANT }?.let {
                        completedChildren[conversationId] = it.id to wake
                    }
                }
                queued.reply?.completeWith(runCatching {
                    check(result != TurnResult.Failed) { context.getString(R.string.chat_page_voice_generation_failed) }
                    check((result as? TurnResult.Finished)?.reason !is AgentFinishReason.AwaitingApproval) {
                        context.getString(R.string.chat_page_voice_tool_approval)
                    }
                    session.state.value.currentMessages
                        .filter { it.id !in previousIds && it.role == MessageRole.ASSISTANT }
                        .joinToString("\n") { it.toText() }
                })
                // Voice owns playback, including when its observer has already left the page.
                // The ordinary autoplay collector must not read a late voice reply again.
                if (queued.reply == null) _generationDoneFlow.emit(conversationId)
            } catch (e: Exception) {
                // Workspace fences can also throw an active CancellationException. Actual job cancellation
                // (interrupt/delete/stop) must not resurrect an item ahead of its replacement.
                if (!published && (e is WorkspaceHold || e !is CancellationException || currentCoroutineContext().isActive)) {
                    if (!session.inbox.returnUnpublished(queued, e) && e is CancellationException && queued.reply == null) {
                        addError(IllegalStateException("等待工作区，本次即时输入未发送，请核对后重试"),
                            conversationId, context.getString(R.string.error_title_send_message))
                    }
                }
                queued.reply?.completeExceptionally(e)
                e.printStackTrace()
                reportFailure(session, e, R.string.error_title_send_message)
            }
        }
        job.invokeOnCompletion { cause ->
            if (cause != null) queued.reply?.completeExceptionally(cause)
            synchronized(session) {
                if (session.submittingMessage?.id == queued.id) session.submittingMessage = null
            }
        }
        session.setJob(job)
        return job
    }

    /** 只有通知在等时开的一轮：通知存成一个 user 节点，模型的回复是它的下一个节点 */
    private fun sendQueuedNotices(session: ConversationSession): Job {
        val conversationId = session.id
        session.replyMessageId.value = null
        val job = launchGenerationJob(conversationId = conversationId) {
            try {
                // 通知来自已经开始过的会话；会话刚被删除时不能重新创建
                session.initialize(
                    load = { loadConversation(conversationId) },
                    create = { throw NotFoundException("Conversation not found") },
                )
                // 加载前不知道是否在等审批；审批后执行完工具，这一轮会自己取走通知
                if (session.state.value.isAwaitingToolApproval) return@launchGenerationJob
                if (session.state.value.currentMessages.toolStopReason() != null) {
                    session.inbox.pause()
                    return@launchGenerationJob
                }
                checkWorkspace(session)
                if (blockedConfig(session)) {
                    session.inbox.pause()
                    return@launchGenerationJob
                }
                val notices = session.inbox.takeNotices()
                if (notices.isEmpty()) return@launchGenerationJob
                // 存成 user 节点：重新生成和分支都和普通消息一样
                session.update { it.copy(messageNodes = it.messageNodes + notices.toNoticeNode()) }
                session.flush()
                runTurn(session, origin = GenerationRunOrigin.NOTICE)
                _generationDoneFlow.emit(conversationId)
            } catch (e: NotFoundException) {
                Log.w(TAG, "sendQueuedNotices: conversation $conversationId not found, dropping notices")
                session.inbox.takeNotices()
            } catch (e: Exception) {
                reportFailure(session, e, R.string.error_title_generation)
            }
        }
        session.setJob(job)
        return job
    }

    /**
     * 空闲会话的一次通知轮次：成功和异常回执已经分别落库，
     * [runTurn] 会从最新会话状态取 target.history，因此模型请求包含该 Notice。
     * 用户暂停且队列仍有消息、工具待审批、已有任务或上下文已满时不启动。
     */
    private fun startSubAgentReceiptTurn(
        session: ConversationSession,
        wakes: SubAgentWakeBatch,
        background: Map<String, ParentWake>? = null,
    ) {
        synchronized(session) {
            val inbox = session.inbox.state.value
            if (inbox.paused || stopped(session.id) || session.state.value.receiptBlocked()) return
            if (!canStartSubAgentFailureTurn(
                    hasGenerationWork = session.hasGenerationWork,
                    awaitingToolApproval = session.state.value.isAwaitingToolApproval,
                    existsInDatabase = session.existsInDatabase,
                    inboxPaused = inbox.paused,
                    inboxQueuedMessages = inbox.messages.size,
                    maxContextReached = session.maxContextReached(),
                    autoCompressEnabled = autoCompressEnabled(session),
                )
            ) {
                return
            }
            // 在 launch 前登记：普通取消即使发生在协程开始执行之前，也不会形成自动重启循环。
            // 这不是确认；只有 StepRequest.onProviderOutput 才能把 PENDING 改为 ACKNOWLEDGED。
            wakeLedger.reserve(session.id, wakes.ids)
            val job = try {
                launchGenerationJob(conversationId = session.id) {
                try {
                    // withLoadedSession 已完成读取；不在通知轮次里执行允许重建会话的初始化。
                    checkWorkspace(session)
                    val currentJob = currentCoroutineContext()[Job]
                    // 门卫到 Job 真正运行之间仍可能有用户操作；重新检查，不抢跑用户队列。
                    val latestInbox = session.inbox.state.value
                    if (latestInbox.paused || stopped(session.id) || session.state.value.receiptBlocked() ||
                        !canStartSubAgentFailureTurn(
                            hasGenerationWork = currentJob == null || session.getJob() !== currentJob,
                            awaitingToolApproval = session.state.value.isAwaitingToolApproval,
                            existsInDatabase = session.existsInDatabase,
                            inboxPaused = latestInbox.paused,
                            inboxQueuedMessages = latestInbox.messages.size,
                            maxContextReached = session.maxContextReached(),
                            autoCompressEnabled = autoCompressEnabled(session),
                        )
                    ) {
                        // 第二道门卫暂阻必须保留 PENDING，并撤销本进程的自动轮次受理标记。
                        wakeLedger.release(session.id, wakes.ids)
                        return@launchGenerationJob
                    }
                    val successes = wakes.intents.filter { it.success }.mapTo(hashSetOf()) { it.id }
                    if (successes.isNotEmpty()) {
                        if (background != null && !validBackground(session, background)) return@launchGenerationJob
                        if (!subAgentResultStore.beginSuccessTurn(session.id, successes)) return@launchGenerationJob
                        checkWorkspace(session)
                        if (session.getJob() !== currentJob || !session.existsInDatabase || stopped(session.id) ||
                            session.inbox.state.value.let { it.paused || it.messages.isNotEmpty() } ||
                            session.state.value.receiptBlocked()) return@launchGenerationJob
                    }
                    if (background != null && !validBackground(session, background)) return@launchGenerationJob
                    runTurn(session, origin = GenerationRunOrigin.NOTICE, background = background)
                    _generationDoneFlow.emit(session.id)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // 不把模型轮次失败改写成通知失败；可见通知已持久化，绝不自动重派。
                    Log.w(TAG, "sub agent receipt turn failed: ${session.id}", e)
                    reportFailure(session, e, R.string.error_title_generation)
                }
                }
            } catch (e: Exception) {
                wakeLedger.release(session.id, wakes.ids)
                throw e
            }
            session.setJob(job)
        }
    }

    private fun List<UIMessagePart.Notice>.toNoticeNode() =
        UIMessage(role = MessageRole.USER, parts = this).toMessageNode()

    // 发送、重新生成和审批失败时报告错误并暂停队列，排队的消息等用户处理完再继续
    private suspend fun reportFailure(session: ConversationSession, error: Exception, @StringRes title: Int) {
        if (error is CancellationException) throw error
        session.noteGenerationFailure(currentCoroutineContext()[Job], error)
        session.inbox.pause()
        addError(error, session.id, title = context.getString(title))
    }

    // ---- 重新生成消息 ----

    /** 重新生成用户消息时去掉它之后的节点再回复；重新生成助手消息时在它的节点上新开一个分支 */
    fun regenerateAtMessage(conversationId: Uuid, messageId: Uuid) {
        regenerateAtMessage(conversationId, messageId, reserved = false)
    }

    private fun regenerateAtMessage(conversationId: Uuid, messageId: Uuid, reserved: Boolean) {
        val session = sessionManager.getOrCreate(conversationId)
        synchronized(session) {
            if (!reserved && session.generationSlotReserved) return
            if (reserved && !session.generationSlotReserved) return
            val previousJob = session.getJob()
            val job = launchGenerationJob(conversationId = conversationId) {
                try {
                    previousJob?.join()
                    session.replyMessageId.value = null
                    ensureInitialized(session)
                    checkWorkspace(session)
                    if (blockedConfig(session)) return@launchGenerationJob
                    val node = session.state.value.getMessageNodeByMessageId(messageId)
                        ?: return@launchGenerationJob

                    session.state.value.currentMessages.toolStopReason()?.let {
                        reviewError(conversationId, it)
                        return@launchGenerationJob
                    }
                    if (node.role == MessageRole.USER) {
                        var todosCleared = false
                        session.tryUpdate { conversation ->
                            val index = conversation.messageNodes.indexOfFirst { it.id == node.id }
                            // 查找之后这条消息被删掉了
                            if (index == -1) return@tryUpdate null
                            val keptNodes = conversation.messageNodes.take(index + 1)
                            settingsStore.settingsFlow.value.requestFailure(conversation.copy(messageNodes = keptNodes))?.let {
                                error("$it；未截断原分支")
                            }
                            // 截掉的消息里就有清单的来源时，清单一起清掉
                            val ownerRemoved = conversation.todosOwnerNodeId?.let { owner ->
                                keptNodes.none { it.id == owner }
                            } == true
                            if (ownerRemoved) todosCleared = true
                            conversation.copy(
                                messageNodes = keptNodes,
                                todos = if (ownerRemoved) emptyList() else conversation.todos,
                                todosOwnerNodeId = if (ownerRemoved) null else conversation.todosOwnerNodeId,
                            )
                        } ?: return@launchGenerationJob
                        session.flush()
                        // 整条保存会把库里还在的清单当成内存没同步捡回来，清空要单独落库
                        if (todosCleared) conversationRepo.updateTodos(conversationId, emptyList())
                        runTurn(
                            session,
                            regenerateNodeId = null,
                            origin = if (reserved) {
                                GenerationRunOrigin.LIVE_GUIDANCE_RETRY
                            } else {
                                GenerationRunOrigin.REGENERATION
                            },
                        )
                    } else {
                        runTurn(
                            session,
                            regenerateNodeId = node.id,
                            origin = if (reserved) {
                                GenerationRunOrigin.LIVE_GUIDANCE_RETRY
                            } else {
                                GenerationRunOrigin.REGENERATION
                            },
                        )
                    }

                    _generationDoneFlow.emit(conversationId)
                } catch (e: Exception) {
                    reportFailure(session, e, R.string.error_title_regenerate_message)
                }
            }

            session.setJob(job)
        }
    }

    // ---- 处理工具调用审批 ----

    private suspend fun permissionFailure(scope: ToolScope, chat: Conversation, name: String,
        fallback: Boolean = false, auto: Boolean = false): String? = try {
        val independent = independentAuto(name, auto, fallback)
        when {
            chat.assistantId != scope.assistant.id -> "助手身份变化"
            chat.config?.dispatchToolLimit?.contains(name) == false -> "超出授权范围"
            else -> kotlinx.coroutines.withContext(Dispatchers.IO) {
                requestFactory.scopeFailure(scope, chat, name, fallback, independent)
            }
                ?: approvalSettingsFailure(scope.settings, settingsStore.settingsFlow.value, scope.assistant, name, auto, fallback, chat)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        "权限无法核实"
    }

    internal suspend fun nativeReviewFailure(owner: Uuid, ticket: NativeTicket): String? {
        if (owner != ticket.chat && owner != ticket.parent) return "审批身份不符"
        val session = sessionManager.get(ticket.chat) ?: return "会话失效"
        val chat = session.state.value
        if (!ticket.matches(chat)) return "任务或调用变化"
        return permissionFailure(ticket.scope, chat, ticket.call.toolName) ?: when {
            !ticket.live() -> "申请过期"
            !session.state.value.let { latest -> ticket.matches(latest) &&
                chat.sameExecutionContext(latest, toolAdmission = true) } -> "会话变化"
            else -> null
        }
    }

    private fun reviewError(owner: Uuid, reason: String) {
        val exit = if (sessionManager.get(owner)?.state?.value?.currentMessages?.toolStopReason() != null)
            "；核对原操作后，在聊天输入框单独发送「$END_REVIEW」。仅本地结束，不确认成功、不重发；旧队列仍暂停" else ""
        addError(IllegalStateException("$reason；请检查执行会话，不会自动重试$exit"), owner)
    }

    internal fun decideNative(owner: Uuid, ticket: NativeTicket, allow: Boolean) {
        if (owner != ticket.parent && owner != ticket.chat) return
        if (sessionManager.get(ticket.chat)?.state?.value?.let { ticket.matches(it) } != true) {
            reviewError(owner, "任务或调用变化")
            return
        }
        resolveApproval(ticket.chat, ticket.call.toolCallId, allow, "", ticket, owner)
    }

    internal fun resolveAsk(turn: AskTurn, answer: String?, reason: String,
                            send: List<UIMessagePart>? = null): CompletableDeferred<Boolean> {
        val done = CompletableDeferred<Boolean>()
        val id = turn.shown.id
        val session = sessionManager.get(id) ?: return done.apply { complete(false) }
        synchronized(session) {
            if (session.hasGenerationWork || !session.isInitialized ||
                session.state.value.messageNodes != turn.shown.messageNodes ||
                (send != null && (send.isEmptyInputMessage() || !turn.canInterrupt || !canEnqueueAfterCurrent(session)))) {
                return done.apply { complete(false) }
            }
            val job = launchGenerationJob(id, keepAliveInBackground = turn.current) {
                try {
                    checkWorkspace(session)
                    val settings = settingsStore.awaitLoaded()
                    val parts = send?.replaceUserRegexes(settings.getStoredAssistantOf(session.state.value))
                    if (parts != null) check(!parts.isEmptyInputMessage() && settings.getChatModelOf(session.state.value) != null)
                    checkWorkspace(session)
                    val saved = session.commitAsk(turn, answer, reason, parts) ?: return@launchGenerationJob
                    if (turn.tool.toolCallId.isNotBlank() && turn.message.getTools().count {
                            it.toolCallId == turn.tool.toolCallId } == 1) {
                        QuestionDrafts.prefs(context).edit().remove(QuestionDrafts.key(
                            id.toString(), turn.key, turn.tool.toolCallId)).apply()
                    }
                    done.complete(true)
                    if (!turn.current) {
                        session.inbox.pause()
                        receiptStops.edit().putBoolean(id.toString(), true).apply()
                        return@launchGenerationJob
                    }
                    if (saved.isAwaitingToolApproval) return@launchGenerationJob
                    checkWorkspace(session)
                    check(session.state.value.messageNodes == saved.messageNodes)
                    if (parts != null) {
                        interactive[session] = true
                        resumeReceipts(id)
                    }
                    val origin = if (parts == null) GenerationRunOrigin.TOOL_APPROVAL else GenerationRunOrigin.USER_MESSAGE
                    if (runTurn(session, origin = origin) == TurnResult.Failed) reviewError(id, "已保存，续接失败")
                    _generationDoneFlow.emit(id)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    reportFailure(session, e, R.string.error_title_tool_approval)
                }
            }
            job.invokeOnCompletion { done.complete(false) }
            session.setJob(job, cancelPrevious = false)
        }
        return done
    }

    fun handleToolApproval(
        conversationId: Uuid,
        toolCallId: String,
        approved: Boolean,
        reason: String = "",
        answer: String? = null,
    ) {
        // A bare id cannot identify a question, even for cancellation.
        if (approved || answer != null) return
        resolveApproval(conversationId, toolCallId, approved, reason, null)
    }

    private fun resolveApproval(
        conversationId: Uuid, toolCallId: String, approved: Boolean, reason: String,
        ticket: NativeTicket?, owner: Uuid = conversationId,
    ) {
        val session = sessionManager.getOrCreate(conversationId)
        synchronized(session) {
            if (session.movingFolder) return
            val previousJob = session.getJob()

            val hasOtherPendingTools = session.state.value.currentMessages.any { message ->
                message.getTools().any { it.isPending && it.toolCallId != toolCallId }
            }

            val job = launchGenerationJob(
                conversationId = conversationId,
                keepAliveInBackground = !hasOtherPendingTools,
            ) {
                try {
                    afterPreviousGeneration(previousJob) {
                        ensureInitialized(session)
                        checkWorkspace(session)
                        val newApprovalState = when {
                            approved -> ToolApprovalState.Approved
                            else -> ToolApprovalState.Denied(reason)
                        }

                        val checked = session.state.value
                        if (approved && blockedConfig(session)) return@afterPreviousGeneration
                        if (ticket != null && approved) {
                            nativeReviewFailure(owner, ticket)?.let {
                                reviewError(owner, it)
                                return@afterPreviousGeneration
                            }
                        }
                        val updated = session.tryUpdate { chat ->
                            if (ticket != null && !ticket.matches(chat)) return@tryUpdate null
                            val pending = chat.messageNodes.lastOrNull()?.currentMessage?.getTools()
                                ?.singleOrNull { it.toolCallId == toolCallId && it.isPending } ?: return@tryUpdate null
                            if (pending.toolName == "ask_user") return@tryUpdate null
                            if (newApprovalState == ToolApprovalState.Approved &&
                                (ticket == null || !ticket.live() || !checked.sameExecutionContext(chat, toolAdmission = true) ||
                                    approvalSettingsFailure(ticket.scope.settings, settingsStore.settingsFlow.value,
                                        ticket.assistant, pending.toolName, bound = chat) != null)
                            ) return@tryUpdate null
                            val next = chat.withToolApproval(toolCallId, newApprovalState) ?: return@tryUpdate null
                            if (ticket != null && !NativeApprovals.take(ticket)) return@tryUpdate null
                            next
                        }
                            ?: run {
                                reviewError(owner, "申请已消费、过期或范围变化")
                                return@afterPreviousGeneration
                            }
                        session.flush()
                        if (!currentCoroutineContext().isActive) throw CancellationException("approval interrupted")
                        NativeApprovals.record(updated, toolCallId, ticket?.takeIf { approved })

                        // Only continue generation when all pending tools are handled
                        if (!updated.isAwaitingToolApproval) {
                            if (runTurn(session, origin = GenerationRunOrigin.TOOL_APPROVAL) == TurnResult.Failed)
                                reviewError(owner, "审批续接失败")
                        }

                        _generationDoneFlow.emit(conversationId)
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    ticket?.let { NativeApprovals.revoke(it) }
                    reportFailure(session, IllegalStateException("审批处理失败，操作已停止"), R.string.error_title_tool_approval)
                    if (owner != conversationId) reviewError(owner, "审批处理失败")
                }
            }

            job.invokeOnCompletion { cause ->
                if (cause != null) {
                    ticket?.let { NativeApprovals.revoke(it) }
                    reviewError(owner, "审批处理中断")
                }
            }
            session.setJob(job, cancelPrevious = false)
        }
    }

    // ---- 生成回复 ----

    /**
     * 生成一轮回复：请求模型、执行工具，直到模型不再调用工具、有工具需要审批或达到步数上限。
     *
     * 默认接着当前分支的末尾回复；[regenerateNodeId] 不为空时只发送这个节点之前的消息，回复作为它的新分支。
     * 发送的最后一条是助手消息时从它继续（比如审批之后），回复写回那条消息。
     * 开了自动压缩时，工具执行完发现上下文占用达到阈值就在这里压缩，之后的步骤写进检查点后面新的一条回复。
     * 失败时报告错误、暂停消息队列并返回 [TurnResult.Failed]；取消时直接抛出。
     */
    private suspend fun runTurn(
        session: ConversationSession,
        regenerateNodeId: Uuid? = null,
        origin: GenerationRunOrigin,
        background: Map<String, ParentWake>? = null,
        heartbeat: HeartbeatOffer? = null,
        continuation: Pair<Conversation, ToolScope>? = null,
    ): TurnResult {
        val conversationId = session.id
        val ownerJob = currentCoroutineContext()[Job]
        fun verifyHeartbeat() {
            if (heartbeat == null) return
            val live = session.state.value
            if (!session.existsInDatabase || !heartbeat.allowed(live, settingsStore.settingsFlow.value,
                    session.inbox.state.value, stopped(conversationId), session.getJob() !== ownerJob, false) ||
                live.currentMessages.none { it == heartbeat.notice }) throw CancellationException("心跳已失效")
        }
        val runId = Uuid.random()
        // 先清理上一轮状态；确定历史后，仅为真正的续写恢复消息 ID。
        session.replyMessageId.value = null
        // 生成开始前失败时通知只用来取消 Live Update，用不到发送者名称
        var senderName = ""
        try {
            val pinned = nativeRun(conversationId)
            checkWorkspace(session, pinned)
            verifyHeartbeat()
            settingsStore.awaitLoaded().requestFailure(session.state.value)?.let { error(it) }
            val permits = NativeApprovals.begin(conversationId, origin == GenerationRunOrigin.TOOL_APPROVAL)
            session.startGenerationRun(runId, origin, conversationRepo::updateConversationConfig)
            val settings = settingsStore.awaitLoaded()
            // 清掉上一轮的建议；没法继续执行的工具调用发给模型会被拒绝，先去掉。
            // 重新生成时只清理要发给模型的节点，被重新生成的节点保持原样，旧回复留作分支
            val conversation = session.update { latest ->
                val untilNode = regenerateNodeId
                    ?.let { nodeId -> latest.messageNodes.indexOfFirst { it.id == nodeId } }
                    ?.takeIf { it != -1 }
                    ?: latest.messageNodes.size
                latest.currentMessages.toolStopReason()?.let {
                    throw me.rerere.ai.agent.ToolReviewRequired(it)
                }
                latest.copy(chatSuggestions = emptyList(),
                    subAgentState = if (latest.parentConversationId != null) SUB_AGENT_STATE_RUNNING else latest.subAgentState,
                ).withoutUnresumableToolCalls(untilNode)
            }

            var target = if (continuation == null) replyTargetOf(conversation, regenerateNodeId) else {
                val (expected, old) = continuation
                check(expected.messageNodes == conversation.messageNodes && expected.sameExecutionContext(conversation) &&
                    approvalSettingsFailure(old.settings, settings, old.assistant, "dispatch_sub_agent") == null) {
                    "分支或权限已变化，未继续生成"
                }
                // Request-only hint. The old assistant node and its provider attribution remain intact.
                ReplyTarget(conversation.currentMessages + UIMessage.user("从上一条已输出的正文末尾继续，不重复已有内容，也不调用工具。"), Uuid.random())
            }
            val resumed = target.history.lastOrNull()?.takeIf {
                origin == GenerationRunOrigin.TOOL_APPROVAL && conversation.parentConversationId == null &&
                    it.role == MessageRole.ASSISTANT && !conversation.isAwaitingToolApproval
            }?.let { message ->
                ApprovalLink(conversationId.toString(), target.nodeId.toString(), message.id.toString(),
                    message.getTools().filter { !it.isExecuted && (it.approvalState == ToolApprovalState.Approved ||
                        it.approvalState is ToolApprovalState.Answered) }.map { it.toolCallId }.toSet())
            }
            DevelopmentBackup.continueOrDrop(context, conversationId, runId, resumed)
            // 接着上一条助手消息写时就是它，否则等第一次输出。要在 createContext 之前换掉，
            // 它会挂起也可能失败，期间或失败后不能还指着上一轮的回复
            session.replyMessageId.value = target.continuedMessageId
            // 中途压缩把检查点插在回复之后；重新生成较早的消息时后面还有别的节点，不压缩
            val canCompress = regenerateNodeId == null ||
                conversation.messageNodes.lastOrNull()?.id == regenerateNodeId

            val invitation = invitations.value[conversationId]?.takeIf {
                it.offer.input.run == pinned && it.intent == null && origin != GenerationRunOrigin.TOOL_APPROVAL &&
                    conversation.parentConversationId != null && currentOffer(conversationId, it)
            }
            settings.requestFailure(conversation)?.let { error(it) }
            val turn = requestFactory.createContext(settings, conversation,
                heartbeatOnly = heartbeat != null,
                proposalOptions = invitation?.offer?.options.orEmpty(),
                backupRun = runId.takeIf { origin == GenerationRunOrigin.USER_MESSAGE && conversation.parentConversationId == null })
            if (origin == GenerationRunOrigin.USER_MESSAGE && conversation.parentConversationId == null &&
                conversation.assistantId in parentWakeGate.grants.value && runCatching {
                    context.getSharedPreferences("heartbeat", android.content.Context.MODE_PRIVATE)
                        .getString("conversation_${conversation.assistantId}", null) != conversationId.toString()
                }.getOrDefault(false)) {
                dispatchScopes[conversationId] = turn.scope
            }
            senderName = if (turn.assistant.useAssistantAvatar) {
                turn.assistant.name.ifEmpty { context.getString(R.string.assistant_page_default_assistant) }
            } else {
                turn.model.displayName
            }
            continuation?.second?.let { old ->
                check(old.binding == turn.scope.binding && old.workspaces == turn.scope.workspaces && old.cwd == turn.scope.cwd &&
                    old.userAnchor == turn.scope.userAnchor) { "工作区或轮次已变化，未继续生成" }
            }
            warnIfToolsUnavailable(turn, conversationId)

            // 清单和引导的开关、间隔按最新设置走：一轮可能跑很久，用户中途关掉插入要当步生效。
            // 其它字段仍用 turn 的快照，避免一轮里换模型或改系统提示词
            val liveAssistant: suspend () -> Assistant = {
                settingsStore.awaitLoaded().getAssistantOf(session.state.value)
            }
            lateinit var savedTurn: Conversation
            var previousPlan = session.state.value.todos
            var finishReason: AgentFinishReason? = null
            var displayedReply: Uuid? = null
            var terminal = ReplyPhase.Unknown
            // 上一段是压缩后新开的；摘要加系统提示词本身就超过阈值时再压也没用，这一轮不再压缩
            var afterCompression = false
            var compressionUseless = false
            try {
                while (true) {
                    val replyNodeId = target.nodeId
                    val freshReply = afterCompression
                    val (request, hooks) = requestFactory.createAgent(
                        turn = turn,
                        messages = target.history,
                        processingStatus = session.processingStatus,
                        pendingInjections = {
                            if (heartbeat != null) emptyList() else session.claimLiveGuidanceRequest(runId)
                        },
                        archivedGuidance = {
                            session.archivedLiveGuidanceSnapshot()
                        },
                        acknowledgeInjections = { guidanceIds ->
                            session.acknowledgeLiveGuidance(runId, guidanceIds)
                        },
                        subAgentWakesForRequest = wakes@{ step ->
                            if (heartbeat != null) {
                                if (step.messages.none { it.id == heartbeat.notice.id })
                                    throw CancellationException("心跳未进入请求")
                                return@wakes emptyList()
                            }
                            val ids = subAgentWakeIdsForRequest(
                                subAgentResultStore.peekWakeIntents(session.id),
                                step.messages,
                            )
                            if (background != null) {
                                currentCoroutineContext().ensureActive()
                                val valid = ids.map { it.toString() }.containsAll(background.keys) &&
                                    validBackground(session, background)
                                if (!valid || !session.existsInDatabase || stopped(session.id) ||
                                    session.inbox.state.value.let { it.paused || it.items.isNotEmpty() } ||
                                    background.values.any { !parentWakeGate.current(it, session.state.value, settingsStore.settingsFlow.value) ||
                                        turn.model != it.scope.model || turn.assistant != it.scope.assistant ||
                                        turn.scope.binding != it.scope.binding || turn.scope.workspaces != it.scope.workspaces }) {
                                    throw CancellationException("后台接续条件已变化")
                                }
                            }
                            wakeLedger.bind(session.id, ids)
                            ids
                        },
                        acknowledgeSubAgentWakes = { ids ->
                            subAgentResultStore.commitWakeIntentIds(session.id, ids.toSet())
                        },
                        pauseAfterTools = pause@{ message ->
                            if (!canCompress || compressionUseless) return@pause false
                            // 同一条回复只试一次，压缩失败后接着它写时不再重试
                            if (message.id == session.autoCompressedReplyId) return@pause false
                            if (!reachesAutoCompressThreshold(turn.model, turn.assistant, message.contextTokens())) {
                                return@pause false
                            }
                            if (freshReply && (message.stepCount ?: 0) <= 1) {
                                compressionUseless = true
                                return@pause false
                            }
                            true
                        },
                        liveAssistant = liveAssistant,
                        // 全部完成或取消后不再贴，和轮次开始时的判断保持一致
                        liveTodos = {
                            session.state.value.todos.takeIf { it.hasActiveTodo() } ?: emptyList()
                        },
                        takePendingParts = pending@{ current ->
                            if (heartbeat != null) return@pending emptyList()
                            val before = session.state.value.todos
                            session.takeInjectionParts(previousPlan, current, liveAssistant()).also {
                                if (current != null && current.parts.lastOrNull()?.isInjectedTool() != true) previousPlan = before
                            }
                        },
                    )
                    finishReason = null
                    val gate: (suspend () -> Boolean)? = if (pinned == null && heartbeat == null) null else suspend {
                        val waiting = workspaceWaiting(conversationId, pinned)
                        if (heartbeat != null) {
                            verifyHeartbeat()
                            val latest = settingsStore.settingsFlow.value
                            if (waiting || latest.getChatModelOf(session.state.value) != turn.model ||
                                latest.providers != settings.providers || turn.model.id != heartbeat.owner.heartbeat.modelId ||
                                session.state.value.executionAnchor() != turn.scope.userAnchor)
                                throw CancellationException("心跳请求条件已变化")
                        }
                        waiting
                    }
                    val guarded = request.copy(
                        beforeProvider = {
                            val live = settingsStore.settingsFlow.value
                            val now = session.state.value
                            checkRequest(turn.scope, conversation, now, live)
                            val route = live.modelRouteFor(turn.model.id)
                            check(session.modelPause?.run != runId) { "切换时还没有安全的流式正文，已停止，未请求新模型" }
                            check(now.assistantId == conversation.assistantId && live.assistants.count { it.id == now.assistantId } == 1 &&
                                now.config?.chatModelId == turn.model.id && now.config?.modelRoute == route && route != null &&
                                settings.modelRouteFor(turn.model.id) == route) { "模型或路由变化，请回到聊天页确认后发送" }
                            if (continuation != null) check(now.messageNodes == conversation.messageNodes &&
                                now.sameExecutionContext(conversation) && nativeRun(conversationId) == null && !stopped(conversationId) &&
                                approvalSettingsFailure(settings, live, turn.assistant, "dispatch_sub_agent") == null) {
                                "会话或权限已变化，未继续生成"
                            }
                        },
                        pauseAfterText = {
                            session.modelPause?.run == runId && origin == GenerationRunOrigin.USER_MESSAGE &&
                                heartbeat == null && background == null && pinned == null && conversation.parentConversationId == null
                        },
                        beginTrace = { name ->
                            if (RuntimeDiary.view.value.enabled) RuntimeDiary.trace(incidentTag(session), name, diaryOwner(session)) else null
                        },
                        tools = if (heartbeat == null && continuation == null) request.tools else emptyList(),
                        executorOnlyTools = if (continuation == null) request.executorOnlyTools else emptyList(),
                        maxSteps = if (continuation == null && background == null && heartbeat == null) request.maxSteps else 1,
                        retry = if (continuation == null && background == null && heartbeat == null) request.retry else me.rerere.ai.agent.RetryPolicy.NONE,
                        workspaceWaiting = gate, previewWorkspace = { message, call ->
                        invitation != null && stageProposal(conversationId, invitation, turn.scope, message.id, call)
                    }, admitCall = { message, call ->
                        val live = session.state.value
                        val permit = if (call.approvalState == ToolApprovalState.Approved)
                            permits.remove(call.toolCallId) else null
                        val fallback = turn.tools.none { it.name == call.toolName } &&
                            request.executorOnlyTools.count { it.name == call.toolName } == 1
                        val failure = when {
                            continuation != null || session.modelPause?.run == runId -> "模型或路由变化"
                            !fallback && turn.tools.count { it.name == call.toolName } != 1 -> "工具不可用或不唯一"
                            live.id != conversationId || live.parentConversationId != conversation.parentConversationId ||
                                live.assistantId != conversation.assistantId || live.subAgentTask != conversation.subAgentTask -> "执行身份变化"
                            call.approvalState == ToolApprovalState.Auto -> permissionFailure(turn.scope, live, call.toolName, fallback, auto = true)
                            permit == null -> "缺少一次性许可"
                            fallback || permit.node != replyNodeId || permit.reply != message.id ||
                                !permit.matches(live, ToolApprovalState.Approved) || !permit.sameCall(call) -> "任务或调用变化"
                            permit.assistant.executionView() != turn.assistant.executionView() || permit.cwd != turn.workspaceCwds ||
                                permit.scope.workspaces != turn.scope.workspaces -> "执行范围变化"
                            else -> approvalSettingsFailure(permit.scope.settings, settings, turn.assistant, call.toolName, bound = live)
                                ?: permissionFailure(permit.scope, live, call.toolName)
                                ?: if (!permit.live()) "许可过期" else null
                        } ?: session.state.value.let { latest ->
                            // Parallel starts update timestamps while scope checks suspend.
                            if (!live.sameExecutionContext(latest, independentAuto(call.toolName,
                                    call.approvalState == ToolApprovalState.Auto, fallback), toolAdmission = true) ||
                                (permit != null && !permit.matches(latest, ToolApprovalState.Approved))
                            ) "执行会话变化" else null
                        }
                        failure
                    })
                    // Drain all prior MessageUpdated frames before propagating the terminal gate.
                    var blockedTurn: me.rerere.ai.agent.ToolReviewRequired? = null
                    var textPaused = false
                    runAgent(guarded, hooks).catch { failure ->
                        if (failure is me.rerere.ai.agent.ModelTextPaused) {
                            textPaused = true
                            return@catch
                        }
                        if (failure !is me.rerere.ai.agent.ToolReviewRequired) throw failure
                        blockedTurn = failure
                    }.flowOn(Dispatchers.IO).collect { event ->
                        when (event) {
                            is AgentEvent.MessageUpdated -> {
                                // 生成过程中只有网络重试的提示会留着，收到新内容说明重试已经成功
                                session.processingStatus.value = null
                                val phase = when {
                                    event.streamingBody -> ReplyPhase.Typing
                                    event.parallelBatch -> ReplyPhase.Parallel
                                    else -> ReplyPhase.Active
                                }
                                session.update { it.upsertMessage(replyNodeId, event.message.copy(replyPhase = phase)) }
                                displayedReply = event.message.id
                                confirmInjected(session)
                                session.replyMessageId.value = event.message.id
                                // 内存更新完就把这一帧投给草稿文件：进程被杀时这一轮还能从这里恢复
                                draftStore.record(conversationId, replyNodeId, event.message)
                                // 通知等边缘副作用由 ChatNotificationManager 消费；
                                // tryEmit 不挂起，事件丢失只影响单次通知更新，不能反压生成链
                                appEventBus.tryEmit(
                                    AppEvent.ChatGenerationUpdate(conversationId, event.message, senderName)
                                )
                            }

                            is AgentEvent.Retrying -> {
                                logRetry(event.attempt)
                                session.processingStatus.value = retryStatus(event.attempt)
                                displayedReply?.let { id ->
                                    session.update { current ->
                                        val reply = current.messageNodes.lastOrNull { it.id == replyNodeId }
                                            ?.messages?.firstOrNull { it.id == id }
                                        if (reply?.replyPhase == ReplyPhase.Typing)
                                            current.upsertMessage(replyNodeId, reply.copy(replyPhase = ReplyPhase.Active))
                                        else current
                                    }
                                }
                            }

                            is AgentEvent.Finished -> {
                                Log.i(TAG, "runTurn: finished (${event.reason})")
                                finishReason = event.reason
                            }
                        }
                    }
                    currentCoroutineContext().ensureActive()
                    blockedTurn?.let { throw it }
                    if (textPaused) {
                        terminal = ReplyPhase.Stopped
                        session.inbox.pause()
                        session.modelPause?.takeIf { it.run == runId }?.scope = turn.scope
                        return TurnResult.Failed
                    }
                    if (finishReason == AgentFinishReason.WaitingForWorkspace) throw WorkspaceHold()
                    checkWorkspace(session, pinned)
                    if (finishReason != AgentFinishReason.Paused) {
                        terminal = replyEndPhase(finishReason)
                        break
                    }

                    afterCompression = compressMidTurn(session)
                    displayedReply = null
                    // 压缩成功：检查点在末尾，新开一条回复；失败：接着刚才那条回复写
                    target = replyTargetOf(session.state.value, regenerateNodeId = null)
                    session.replyMessageId.value = target.continuedMessageId
                }
            } catch (e: CancellationException) {
                terminal = if (e is WorkspaceHold) ReplyPhase.Unknown else ReplyPhase.Stopped
                throw e
            } catch (e: Exception) {
                terminal = ReplyPhase.Failed
                throw e
            } finally {
                val active = currentCoroutineContext().isActive
                withContext(NonCancellable) {
                    session.processingStatus.value = null
                    // 可能被取消了，或者意外结束，兜底保存
                    injecting.remove(conversationId)
                    val finished = session.finishGeneration(displayedReply,
                        if (active) terminal else ReplyPhase.Stopped)
                    savedTurn = finished
                    session.modelPause?.takeIf { it.scope === turn.scope && it.run == runId && active &&
                        finished.currentMessages.lastOrNull()?.id == displayedReply }?.saved = finished
                    // A later provider error must not turn a flushed await into a second notice.
                    val claims = synchronized(claimedInRound) { claimedInRound[conversationId]?.toList().orEmpty() }
                    for (claim in claims) if (finished.containsHandoff(claim)) {
                        synchronized(claimedInRound) { claimedInRound[conversationId]?.remove(claim) }
                        try {
                            subAgentResultStore.finishAwait(conversationId, claim)
                        } catch (e: Exception) {
                            Log.w(TAG, "Cannot persist await receipt: $conversationId")
                        }
                    }
                    // 成功、失败、取消都走这里：内容已经落库，草稿留着只会被下次打开当成更新的一份恢复出来
                    draftStore.clear(conversationId)
                    // 生成结束：取消 Live Update 通知，后台时发送完成通知
                    appEventBus.emit(
                        AppEvent.ChatGenerationEnded(
                            conversationId = conversationId,
                            senderName = senderName,
                            contentPreview = if (active && finishReason == AgentFinishReason.Completed &&
                                !workspaceWaiting(conversationId, pinned)) {
                                finished.currentMessages.lastOrNull()?.toText()?.take(50)?.trim().orEmpty()
                            } else null,
                        )
                    )
                }
            }

            checkWorkspace(session, pinned)
            val reason = checkNotNull(finishReason)
            if (reason is AgentFinishReason.AwaitingApproval && savedTurn.messageNodes.lastOrNull()?.id == target.nodeId) {
                // Persisted pending calls must never acquire a fresh TTL on resume.
                val prior = conversation.messageNodes.lastOrNull()?.currentMessage
                val existing = if (prior?.id == savedTurn.messageNodes.lastOrNull()?.currentMessage?.id)
                    prior?.getTools().orEmpty().filter { it.isPending }.map { it.toolCallId } else emptyList()
                NativeApprovals.publish(savedTurn, turn, reason.toolCallIds.toSet() - existing.toSet())
            }
            if (DevelopmentBackup.waiting(runId)) {
                val node = savedTurn.messageNodes.lastOrNull()
                val reply = node?.currentMessage
                when {
                    node == null || reply == null || node.id != target.nodeId || savedTurn.parentConversationId != null ||
                        reply.role != MessageRole.ASSISTANT || reply.id != session.replyMessageId.value ->
                        DevelopmentBackup.abandon(context, runId, "本轮回复节点已变化")
                    reason is AgentFinishReason.AwaitingApproval -> {
                        DevelopmentBackup.pause(context, runId, ApprovalLink(conversationId.toString(),
                            node.id.toString(), reply.id.toString(), reason.toolCallIds.toSet()))
                    }
                    reason == AgentFinishReason.StepLimitReached -> DevelopmentBackup.abandon(context, runId, "达到工具步数上限")
                    reason != AgentFinishReason.Completed || savedTurn.isAwaitingToolApproval ->
                        DevelopmentBackup.abandon(context, runId, "本轮尚未完成")
                    !hasRecoveryText(reply.parts) -> DevelopmentBackup.abandon(context, runId, "工具调用后没有最终正文")
                    else -> DevelopmentBackup.finish(context, conversationId, runId, node)
                }
            }
            // 等待审批时这一轮还没结束，标题、建议和记忆整理等审批之后再做
            if (continuation == null && background == null && heartbeat == null && (reason == AgentFinishReason.Completed || reason == AgentFinishReason.StepLimitReached)) {
                checkWorkspace(session, pinned)
                sessionManager.launchWithSession(conversationId) { generateTitle(conversationId) }
                sessionManager.launchWithSession(conversationId) { generateSuggestion(conversationId) }
                if (turn.assistant.enableMemory) {
                    checkWorkspace(session, pinned)
                    memoryConsolidationScheduler.onTurnFinished(session.state.value)
                }
            }
            return TurnResult.Finished(reason)
        } catch (e: CancellationException) {
            appEventBus.tryEmit(AppEvent.ChatGenerationEnded(conversationId, senderName, null))
            throw e
        } catch (e: me.rerere.ai.agent.ToolReviewRequired) {
            session.noteGenerationFailure(currentCoroutineContext()[Job], e)
            session.inbox.pause()
            DevelopmentBackup.abandon(context, runId, e.reason)
            reviewError(conversationId, e.reason)
            return TurnResult.Failed
        } catch (e: InvalidMcpServerNamesException) {
            session.noteGenerationFailure(currentCoroutineContext()[Job], e)
            session.inbox.pause()
            addError(
                error = IllegalStateException(
                    context.getString(R.string.error_mcp_invalid_server_name, e.names.joinToString(", "))
                ),
                conversationId = conversationId,
            )
            return TurnResult.Failed
        } catch (e: Exception) {
            session.noteGenerationFailure(currentCoroutineContext()[Job], e)
            // 兜底取消 Live Update 通知（生成开始前失败时上面的 finally 不会执行）
            appEventBus.tryEmit(AppEvent.ChatGenerationEnded(conversationId, senderName, null))
            session.inbox.pause()
            e.printStackTrace()
            addError(e, conversationId, title = context.getString(R.string.error_title_generation))
            Logging.log(TAG, "runTurn: $e")
            Logging.log(TAG, e.stackTraceToString())
            return TurnResult.Failed
        } finally {
            withContext(NonCancellable) {
                if (session.generationRunId == runId) dispatchScopes.remove(conversationId)
                // Clear first: a submission after this point belongs to no active run.
                DevelopmentBackup.abandon(context, runId)
                session.finishGenerationRun(runId)
                session.finishLiveGuidanceRun(runId)
            }
        }
    }

    // 模型不支持工具调用时，搜索和 MCP 工具都不会生效，提醒一下
    private fun warnIfToolsUnavailable(turn: ChatTurnContext, conversationId: Uuid) {
        if (ModelAbility.TOOL in turn.model.abilities) return
        if (shouldUseExternalWebSearch(turn.assistant, turn.model) ||
            mcpManager.getAllAvailableTools(turn.assistant, turn.settings).isNotEmpty()
        ) {
            addError(
                IllegalStateException(context.getString(R.string.tools_warning)),
                conversationId,
                title = context.getString(R.string.error_title_tool_unavailable)
            )
        }
    }

    private fun logRetry(attempt: RetryAttempt) {
        Log.w(
            TAG,
            "Provider connection failed, retrying in ${attempt.delay} (${attempt.retry}/${attempt.maxRetries})",
            attempt.cause,
        )
    }

    private fun retryStatus(attempt: RetryAttempt): String {
        val reason = when (attempt.cause) {
            is UnknownHostException -> R.string.chat_generation_network_unknown_host
            is SocketTimeoutException -> R.string.chat_generation_network_timeout
            is ConnectException, is NoRouteToHostException -> R.string.chat_generation_network_unreachable
            else -> R.string.chat_generation_network_disconnected
        }
        return context.getString(
            R.string.chat_generation_network_retrying,
            context.getString(reason),
            attempt.retry,
            attempt.maxRetries,
        )
    }

    private suspend fun finishInterruptedPendingTools(session: ConversationSession) {
        session.tryUpdate { if (it.isAwaitingToolApproval) null else it.cancelInterruptedTools() }
        session.flush()
    }

    // ---- 生成标题 ----

    suspend fun generateTitle(
        conversationId: Uuid,
        force: Boolean = false
    ): Unit = withContext(Dispatchers.IO) {
        withLoadedSession<Unit>(conversationId) { session ->
            val incarnation = session.incarnation
            val conversation = session.state.value
            if (!force && conversation.title.isNotBlank()) return@withLoadedSession

            val settings = settingsStore.awaitLoaded()
            // 关掉自动生成后只跳过对话结束时的自动调用，手动重新生成照常执行
            if (!force && !settings.enableAutoTitle) return@withLoadedSession

            runCatching {
                checkWorkspace(session)
                val title = metaGenerator.generateTitle(settings, conversation)
                // 只写标题这一列：这时可能已经在生成下一轮，不能把还没生成完的内容一起落库。
                // 生成期间会话被删除的话不写入
                session.updateMetadata(
                    transform = { it.copy(title = title) },
                    persist = { conversationRepo.updateTitle(conversationId, title) },
                    expectedIncarnation = incarnation,
                )
            }.onFailure {
                it.printStackTrace()
                addError(
                    error = it,
                    conversationId = conversationId,
                    title = context.getString(R.string.error_title_generate_title),
                    solution = ChatErrorSolution.CheckFastModelSettings,
                )
            }
        }
    }

    // ---- 生成建议 ----

    private suspend fun generateSuggestion(conversationId: Uuid): Unit = withContext(Dispatchers.IO) {
        sessionManager.withSession<Unit>(conversationId) { session ->
            runCatching {
                val settings = settingsStore.awaitLoaded()
                if (!settings.enableSuggestion) return@runCatching

                // 上一轮的建议在这一轮开始时已经清掉了
                ensureInitialized(session)
                val incarnation = session.incarnation
                checkWorkspace(session)
                val suggestions = metaGenerator.generateSuggestions(settings, session.state.value)
                    ?: return@runCatching

                // 只写建议这一列，理由同标题
                session.updateMetadata(
                    transform = { it.copy(chatSuggestions = suggestions) },
                    persist = { conversationRepo.updateChatSuggestions(conversationId, suggestions) },
                    expectedIncarnation = incarnation,
                )
            }.onFailure {
                it.printStackTrace()
            }
        }
    }

    // ---- 压缩对话历史 ----

    /**
     * 手动压缩：把上一个检查点之后、最近 [keepRecentMessages] 条之前的消息压成摘要检查点。
     *
     * [keepRecentMessages] 为 0 时压缩全部消息，请求和上一轮对话前缀一致，缓存命中最好；
     * 大于 0 时最近的这些消息不参与压缩、留在检查点之后，对话已经超出模型上下文、整段发不出去时用来缩小压缩请求。
     */
    suspend fun compressConversation(
        conversationId: Uuid,
        additionalPrompt: String,
        keepRecentMessages: Int = 0,
    ): Result<Unit> = try {
        withLoadedSession<Unit>(conversationId) { session ->
            val result = CompletableDeferred<Unit>()
            val job = synchronized(session) {
                // 生成中的回复还没写完，压缩不到它，检查点也不能插到它前面。
                // 等审批时允许压缩：保留区可以把待审批的工具留在检查点之后
                check(!session.hasGenerationWork) { context.getString(R.string.chat_page_compress_blocked_generating) }
                launchCompressionJob(
                    session = session,
                    additionalPrompt = additionalPrompt,
                    keepRecentMessages = keepRecentMessages,
                    clearSuggestions = true,
                ) { outcome -> result.completeWith(outcome) }
            }
            try {
                result.await()
            } catch (e: CancellationException) {
                // 压缩弹窗取消时调用方被取消，压缩任务跟着取消
                job.cancel()
                throw e
            }
        }
        Result.success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    /**
     * 回复结束后上下文占用达到助手的门限时开一个任务自动压缩，返回这个任务；不需要压缩时返回 null。
     * 上一轮失败或被停止时队列是暂停的，这时不压缩，等用户恢复队列、下一轮结束后再看。
     */
    private fun launchAutoCompressIfNeeded(session: ConversationSession): Job? {
        synchronized(session) {
            val settings = settingsStore.settingsFlow.value
            if (!session.isInitialized) return null
            if (!session.canStartNextTurn || session.inbox.state.value.paused) return null
            val conversation = session.state.value
            val assistant = settings.getAssistantOf(conversation)
            if (!assistant.autoCompress) return null
            val reply = conversation.currentMessages.lastOrNull { it.role == MessageRole.ASSISTANT } ?: return null
            if (reply.id == session.autoCompressedReplyId) return null
            // 已经压缩过的话检查点在回复之后，这里取到的是 null
            val model = settings.getChatModelOf(conversation) ?: return null
            if (!reachesAutoCompressThreshold(model, assistant, conversation.lastContextTokens())) return null

            session.autoCompressedReplyId = reply.id
            return launchCompressionJob(
                session = session,
                additionalPrompt = "",
                keepRecentMessages = 0,
                // 建议是这一轮刚生成的，自动压缩不清掉
                clearSuggestions = false,
            ) { result ->
                result.onFailure { e ->
                    Log.w(TAG, "Auto compression failed", e)
                    // 这一轮的回复已经完成，压缩失败不暂停队列；取消时 addError 会忽略
                    addError(e, session.id, title = context.getString(R.string.chat_page_auto_compress_failed))
                }
            }
        }
    }

    /**
     * 开一个压缩任务占住任务槽，调用方须持有会话锁并确认槽是空的。
     *
     * 和生成共用任务槽：期间界面显示加载中，新消息照常排队、压缩完再发，停止生成能取消它，
     * 重新生成会取消它，审批会排在它后面。[onResult] 恰好调用一次，取消时收到 CancellationException。
     * 失败只交给 [onResult]，任务本身正常结束，免得被当成生成失败暂停收件箱。
     */
    private fun launchCompressionJob(
        session: ConversationSession,
        additionalPrompt: String,
        keepRecentMessages: Int,
        clearSuggestions: Boolean,
        onResult: (Result<Unit>) -> Unit,
    ): Job {
        // 成功回调之后、任务结束之前被取消的话完成回调还会再报一次取消，只认第一次
        val delivered = AtomicBoolean(false)
        val deliver = { result: Result<Unit> -> if (delivered.compareAndSet(false, true)) onResult(result) }
        val statusSender = settingsStore.settingsFlow.value
            .getAssistantOf(session.state.value)
            .name.ifEmpty { context.getString(R.string.assistant_page_default_assistant) }
        val job = launchGenerationJob(conversationId = session.id, activity = SessionActivity.Compressing) {
            session.processingStatus.value = context.getString(R.string.chat_page_compressing)
            appEventBus.tryEmit(AppEvent.ChatGenerationStatus(session.id, statusSender, ChatStatus.COMPRESSING))
            try {
                insertCompressionCheckpoint(session, additionalPrompt, keepRecentMessages, clearSuggestions)
                deliver(Result.success(Unit))
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                deliver(Result.failure(e))
            } finally {
                session.processingStatus.value = null
                // 压缩任务结束时后面不一定还有事件来更新这条通知，直接收掉
                appEventBus.tryEmit(AppEvent.ChatGenerationEnded(session.id, statusSender, null))
            }
        }
        // 包括任务还没进入函数体就被取消的情况
        job.invokeOnCompletion { cause -> if (cause != null) deliver(Result.failure(cause)) }
        session.setJob(job, activity = SessionActivity.Compressing)
        return job
    }

    /** 上下文占用是否已经达到这个助手的自动压缩门限 */
    private fun reachesAutoCompressThreshold(model: Model, assistant: Assistant, contextTokens: Int?): Boolean {
        if (!assistant.autoCompress || contextTokens == null) return false
        val limit = model.autoCompressTriggerTokens(assistant) ?: return false
        return contextTokens >= limit
    }

    /**
     * 一轮回复的中途压缩上下文：这时回复里的工具都已经执行完，把到它为止的全部消息压成检查点。
     * 在生成任务里直接做，任务槽和前台服务一直占着，停止生成同样能取消。
     *
     * @return 是否压缩成功；失败时报告错误，这一轮照常继续
     */
    private suspend fun compressMidTurn(session: ConversationSession): Boolean {
        val reply = session.state.value.currentMessages.lastOrNull { it.role == MessageRole.ASSISTANT }
        session.autoCompressedReplyId = reply?.id
        // 压缩前把已经生成的内容存下来
        session.finishGeneration()
        session.setActivity(SessionActivity.Compressing)
        session.processingStatus.value = context.getString(R.string.chat_page_compressing)
        val statusSender = settingsStore.settingsFlow.value
            .getAssistantOf(session.state.value)
            .name.ifEmpty { context.getString(R.string.assistant_page_default_assistant) }
        appEventBus.tryEmit(AppEvent.ChatGenerationStatus(session.id, statusSender, ChatStatus.COMPRESSING))
        return try {
            insertCompressionCheckpoint(
                session = session,
                additionalPrompt = "",
                keepRecentMessages = 0,
                clearSuggestions = false,
                midTurn = true,
            )
            true
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w(TAG, "Mid-turn compression failed", e)
            addError(e, session.id, title = context.getString(R.string.chat_page_auto_compress_failed))
            false
        } finally {
            session.processingStatus.value = null
            appEventBus.tryEmit(AppEvent.ChatGenerationStatus(session.id, statusSender, null))
            // 被取消时任务槽可能已经换成别的任务，不能改它的状态
            if (currentCoroutineContext().isActive) session.setActivity(SessionActivity.Generating)
        }
    }

    /**
     * 把上一个检查点之后、最近 [keepRecentMessages] 条之前的消息压缩成摘要检查点。
     * 只在占着任务槽的任务里调用：期间别的生成开始时会先取消它，提交时不用再检查是否在生成。
     */
    private suspend fun insertCompressionCheckpoint(
        session: ConversationSession,
        additionalPrompt: String,
        keepRecentMessages: Int,
        clearSuggestions: Boolean,
        midTurn: Boolean = false,
    ) {
        val conversation = session.state.value
        val nodes = conversation.messageNodes
        val checkpointIndex = nodes.indexOfLast { it.currentMessage.isContextCheckpoint }
        // 压缩范围是 (checkpointIndex, endIndex)，之后的节点原样保留
        val endIndex = nodes.size - keepRecentMessages.coerceAtLeast(0)
        // 上一个检查点之后没有可压缩的消息
        if (endIndex <= checkpointIndex + 1) {
            throw IllegalStateException(
                context.getString(
                    if (keepRecentMessages > 0) {
                        R.string.chat_page_compress_not_enough_messages
                    } else {
                        R.string.chat_page_compress_nothing_to_compress
                    }
                )
            )
        }
        // 未完成的工具调用没有结果，请求会被服务端拒绝；压到检查点之前也再不会执行。
        // 保留区里的不发给压缩请求，压缩后照常留在检查点之后，不用检查
        check(nodes.subList(checkpointIndex + 1, endIndex).none { node ->
            node.currentMessage.getTools().any { it.isPending || it.canResumeExecution }
        }) { context.getString(R.string.chat_page_compress_handle_pending_tools) }

        // 必须和对话用同一个模型、同一套请求组装，才能命中提示词缓存
        val compressionSettings = settingsStore.awaitLoaded()
        compressionSettings.requestFailure(conversation)?.let { error(it) }
        val turn = requestFactory.createContext(compressionSettings, conversation)
        // 上一个检查点本身要进摘要输入，否则上次压缩之前的信息全丢；
        // 但它之前的原文已经由它替代，再发一遍既重复付费，也可能把压缩请求顶出模型窗口
        val checkpointMessage = nodes.getOrNull(checkpointIndex)?.currentMessage
        val summaryMessages = buildList {
            checkpointMessage?.let { add(it) }
            addAll(conversation.currentMessages.subList(checkpointIndex + 1, endIndex))
        }
        checkWorkspace(session)
        val summary = requestFactory.generateCompressionSummary(
            turn = turn,
            messages = summaryMessages,
            checkRequestLive = { checkRequest(turn.scope, conversation, session.state.value, settingsStore.settingsFlow.value) },
            compressPrompt = buildCompressPrompt(
                additionalPrompt = additionalPrompt,
                locale = Locale.getDefault().displayName,
                midTurn = midTurn,
            ),
        )

        // 原消息原样保留，摘要插在压缩范围的最后一条消息之后。摘要生成期间对话可能已变化，
        // 因此按节点定位插入到最新状态。
        session.update { latest ->
            val updated = latest.insertContextCheckpoint(
                afterNodeId = nodes[endIndex - 1].id,
                summary = summary,
            ) ?: throw IllegalStateException(
                context.getString(R.string.chat_page_compress_conversation_changed)
            )
            if (clearSuggestions) updated.copy(chatSuggestions = emptyList()) else updated
        }
        session.flush()
    }

    /** 这个助手的自动压缩是否开启；MAX 拦截在开启时先放行，由自动压缩处理 */
    private fun autoCompressEnabled(session: ConversationSession): Boolean =
        settingsStore.settingsFlow.value.getAssistantOf(session.state.value).autoCompress

    // ---- 聊天页配置 ----

    /**
     * 聊天页对助手的修改：会话持有的字段只改当前会话，其余写回助手设置。
     *
     * @param update 接收会话视角下的助手，返回修改后的助手
     */
    suspend fun updateChatAssistant(conversationId: Uuid, update: (Assistant) -> Assistant) =
        updateChatAssistant(conversationId, false, update)

    private fun checkRequest(scope: ToolScope, start: Conversation, now: Conversation, live: Settings) {
        check(start.sameExecutionContext(now, toolAdmission = true) && start.requestBranch() == now.requestBranch()) {
            "会话、分支、工作区或工具范围已变化，已阻止新请求"
        }
        live.requestFailure(now)?.let { error(it) }
        approvalSettingsFailure(scope.settings, live, scope.assistant, "<provider-request>", bound = start)?.let { error(it) }
    }

    internal fun modelReview(chat: Conversation, selected: Uuid?): ModelReview? {
        val settings = settingsStore.settingsFlow.value
        if (settings.assistants.count { it.id == chat.assistantId } != 1) return null
        return settings.proposeModel(chat, selected)?.let { ModelReview(chat, it, settings) }
    }

    internal suspend fun pauseForModel(review: ModelReview): ModelReview {
        val chat = review.shown
        val session = checkNotNull(sessionManager.get(chat.id))
        check(nativeRun(chat.id) == null)
        val pause = synchronized(session) {
            val job = session.getJob() ?: return review
            check(chat.currentMessages.lastOrNull()?.getTools().isNullOrEmpty())
            check(job.isActive && session.modelPause == null && chat.parentConversationId == null &&
                !chat.isAwaitingToolApproval && session.state.value.sameExecutionContext(chat))
            ModelPause(checkNotNull(session.generationRunId), job).also { session.modelPause = it }
        }
        try {
            pause.job.join()
            val saved = checkNotNull(pause.saved)
            val scope = checkNotNull(pause.scope)
            check(!pause.job.isCancelled && saved === session.state.value && saved.sameExecutionContext(chat, toolAdmission = true) &&
                saved.currentMessages.lastOrNull()?.replyPhase == ReplyPhase.Stopped &&
                saved.messageNodes.dropLast(1) == chat.messageNodes.let { nodes ->
                    if (nodes.lastOrNull()?.currentMessage?.role == MessageRole.ASSISTANT) nodes.dropLast(1) else nodes
                } &&
                saved.currentMessages.last().toText().isNotBlank() && !saved.isAwaitingToolApproval &&
                saved.currentMessages.none { m -> m.getTools().any { !it.isExecuted || it.localStop != null } } &&
                approvalSettingsFailure(scope.settings, review.settings, scope.assistant, "dispatch_sub_agent") == null)
            check(review.settings.proposeModel(saved, review.choice.id) == review.choice)
            return ModelReview(saved, review.choice, review.settings, scope)
        } finally {
            synchronized(session) { if (session.modelPause === pause) session.modelPause = null }
        }
    }

    internal suspend fun acceptModel(review: ModelReview, parts: List<UIMessagePart>?, stillCurrent: () -> Boolean): Boolean {
        val before = review.shown
        val id = before.id
        val session = sessionManager.get(id) ?: return false
        val next = review.settings.confirmedModel(before, review.choice)
        val old = review.paused
        fun valid(): Boolean {
            val live = settingsStore.settingsFlow.value
            return stillCurrent() && sessionManager.get(id) === session && !session.movingFolder &&
                !before.isAwaitingToolApproval && before.currentMessages.toolStopReason() == null &&
                before.currentMessages.none { m -> m.getTools().any { !it.isExecuted && it.canResumeExecution } } &&
                (old == null || before.currentMessages.lastOrNull()?.getTools().isNullOrEmpty()) &&
                !before.receiptBlocked() && live.getChatModelOf(next)?.let { model ->
                    (old == null || BuiltInTools.Search !in model.tools) &&
                        (old == null && parts == null || !model.enforceMaxContext ||
                            !isContextLimitReached(next.lastContextTokens(), model.maxContextTokens))
                } == true &&
                (old == null && parts == null || session.inbox.state.value.items.isEmpty()) && (old == null || (!stopped(id) &&
                    old.assistant.contextMessageLimit !in 1..2 && session.inbox.state.value.guidances.isEmpty())) &&
                live.proposeModel(before, review.choice.id) == review.choice &&
                approvalSettingsFailure(review.settings, live, review.settings.getAssistantOf(before), "dispatch_sub_agent") == null
        }
        if (nativeRun(id) != null || !valid() || !session.reserveGenerationSlot()) return false
        var reserved = true
        try {
            if (old != null) {
                val scope = requestFactory.createContext(settingsStore.awaitLoaded(), before).scope
                if (scope.assistant.id != old.assistant.id || scope.parent != old.parent || scope.task != old.task ||
                    scope.folder != old.folder || scope.config?.dispatchToolLimit != old.config?.dispatchToolLimit ||
                    scope.config?.relayIsolated != old.config?.relayIsolated || scope.config?.mcpServers != old.config?.mcpServers ||
                    scope.assistant.mcpServers != old.assistant.mcpServers ||
                    scope.assistant.enabledSkills != old.assistant.enabledSkills ||
                    scope.config?.workspaceIds?.toList() != old.config?.workspaceIds?.toList() ||
                    scope.config?.workspaceId != old.config?.workspaceId ||
                    scope.binding != old.binding || scope.workspaces != old.workspaces || scope.cwd != old.cwd ||
                    scope.userAnchor != old.userAnchor || scope.model != old.model || old.workspaces.any { it == null }) return false
            }
            if (session.state.value !== before || nativeRun(id) != null ||
                !session.commitModel(before, next, conversationRepo::updateConversationConfig, ::valid)) return false
            return synchronized(session) {
                if (!session.generationSlotReserved || session.state.value !== next || !valid()) return@synchronized false
                session.releaseGenerationSlot()
                reserved = false
                if (old == null) return@synchronized parts == null || sendMessage(id, parts)
                val job = launchGenerationJob(id) {
                    if (session.state.value !== next || nativeRun(id) != null || stopped(id)) {
                        addError(IllegalStateException("会话已变化，未继续生成"), id)
                    } else runTurn(session, origin = GenerationRunOrigin.REGENERATION, continuation = next to old)
                }
                session.setJob(job)
                true
            }
        } finally {
            if (reserved) session.releaseGenerationSlot()
        }
    }

    private suspend fun updateChatAssistant(
        conversationId: Uuid,
        explicitModelSelection: Boolean,
        update: (Assistant) -> Assistant,
    ) {
        withLoadedSession(conversationId) { session ->
            val settings = settingsStore.awaitLoaded()
            val conversation = session.state.value
            val stored = settings.getStoredAssistantOf(conversation)
            val current = settings.getAssistantOf(conversation)
            // 文件夹接管的只是「这个分组用哪组工作区」，不是会话自己的绑定：
            // 界面里那份助手带着文件夹的覆盖，写回前还原，离开文件夹后会话才不会留着上一个分组的工作区
            val folderBinding = folderRepository.workspaceBindingOf(conversation)
            val updated = update(current.withWorkspaceBinding(folderBinding)).let { result ->
                if (folderBinding.isEmpty) {
                    result
                } else {
                    result.copy(workspaceId = current.workspaceId, workspaceIds = current.workspaceIds)
                }
            }
            val assistant = updated.withoutConversationFields(conversation, stored)
            session.updateMetadata(
                transform = { it.withAssistantUpdate(updated, settings, explicitModelSelection) },
                persist = conversationRepo::updateConversationConfig,
            )
            if (assistant != stored) {
                settingsStore.update { latest ->
                    latest.copy(assistants = latest.assistants.map { if (it.id == assistant.id) assistant else it })
                }
            }
        }
    }

    /**
     * 切换搜索方式，传 null 的一项保持不变。
     * 模型内置搜索在会话开始前是模型自身的开关，开始后固定在会话上。
     */
    suspend fun updateChatSearch(
        conversationId: Uuid,
        enableWebSearch: Boolean? = null,
        builtInSearch: Boolean? = null,
    ) {
        withLoadedSession(conversationId) { session ->
            val conversation = session.state.value
            if (conversation.config != null) {
                session.updateMetadata(
                    transform = {
                        it.copy(
                            config = it.config?.let { config ->
                                config.copy(
                                    enableWebSearch = enableWebSearch ?: config.enableWebSearch,
                                    builtInSearch = builtInSearch ?: config.builtInSearch,
                                )
                            }
                        )
                    },
                    persist = conversationRepo::updateConversationConfig,
                )
                return@withLoadedSession
            }
            settingsStore.update { settings ->
                val assistant = settings.getAssistantOf(conversation)
                val model = settings.getChatModelOf(conversation)
                settings.copy(
                    assistants = if (enableWebSearch == null) {
                        settings.assistants
                    } else {
                        settings.assistants.map {
                            if (it.id == assistant.id) it.copy(enableWebSearch = enableWebSearch) else it
                        }
                    },
                    providers = if (builtInSearch == null || model == null) {
                        settings.providers
                    } else {
                        settings.providers.map { provider ->
                            provider.editModel(
                                model.copy(
                                    tools = if (builtInSearch) {
                                        model.tools + BuiltInTools.Search
                                    } else {
                                        model.tools - BuiltInTools.Search
                                    }
                                )
                            )
                        }
                    },
                )
            }
        }
    }

    // 工作目录和配置一起按列落库；还没落过库的新会话先留在内存里，发出第一条消息时一起写入
    suspend fun updateWorkspaceCwd(conversationId: Uuid, workspaceId: Uuid, workspaceCwd: String?) {
        withLoadedSession(conversationId) { session ->
            session.updateMetadata(
                transform = { conversation ->
                    val key = workspaceId.toString()
                    val cwds = if (workspaceCwd.isNullOrBlank()) {
                        conversation.workspaceCwds - key
                    } else {
                        conversation.workspaceCwds + (key to workspaceCwd)
                    }
                    conversation.copy(workspaceCwds = cwds)
                },
                persist = conversationRepo::updateConversationConfig,
            )
        }
    }

    suspend fun updateConversationSystemPrompt(conversationId: Uuid, systemPrompt: String?) {
        updateColumn(
            conversationId = conversationId,
            transform = { it.copy(customSystemPrompt = systemPrompt) },
            persist = { conversationRepo.updateCustomSystemPrompt(conversationId, systemPrompt) },
        )
    }

    suspend fun updateTitle(conversationId: Uuid, title: String) {
        updateColumn(
            conversationId = conversationId,
            transform = { it.copy(title = title) },
            persist = { conversationRepo.updateTitle(conversationId, title) },
        )
    }

    /**
     * 用户在聊天页改的单列字段：已落库的会话只写这一列，生成中也不会顺带写入还没生成完的回复；
     * 还没落过库的新会话整份落库，留下记录（没有内容的新会话仍然不写）。
     */
    private suspend fun updateColumn(
        conversationId: Uuid,
        transform: (Conversation) -> Conversation,
        persist: suspend () -> Unit,
    ) {
        withLoadedSession(conversationId) { session ->
            session.updateMetadata(transform, persist = { persist() })
            if (!session.existsInDatabase) session.flush()
        }
    }

    // ---- 会话元数据 ----

    private suspend fun updateConversationMetadata(
        conversationId: Uuid,
        transform: (Conversation) -> Conversation,
        persist: suspend (Conversation) -> Unit,
    ) {
        withLoadedSession(conversationId, createIfMissing = false) { session ->
            session.updateMetadata(transform, persist)
        }
    }

    suspend fun toggleConversationPinned(conversationId: Uuid) {
        updateConversationMetadata(
            conversationId = conversationId,
            transform = { it.copy(isPinned = !it.isPinned) },
            persist = { conversationRepo.updatePinStatus(conversationId, it.isPinned) },
        )
    }

    suspend fun moveConversationToAssistant(conversationId: Uuid, assistantId: Uuid) {
        updateConversationMetadata(
            conversationId = conversationId,
            // 文件夹属于助手，移动后清除原助手的文件夹归属。
            transform = { it.copy(assistantId = assistantId, folderId = null) },
            persist = { conversationRepo.updateConversationAssistant(conversationId, it.assistantId) },
        )
    }

    // Web has no native confirmation step: never accept a workspace transition there.
    suspend fun moveConversationToFolder(conversationId: Uuid, folderId: Uuid?) {
        val chat = conversationRepo.readFolderSource(conversationId) ?: throw NotFoundException("Conversation not found")
        val plan = folderMove(FolderRequest(chat.assistantId, mapOf(chat.id to chat.folderId), folderId))
        if (plan.affected != 0) throw FolderMoveBlocked("工作区变化需在客户端确认")
        if (plan.rows.isNotEmpty()) folderMove(plan.request, plan)
    }

    internal suspend fun folderMove(request: FolderRequest, confirmed: FolderPlan? = null): FolderPlan =
        withContext(Dispatchers.IO) {
            val settings = settingsStore.awaitLoaded()
            val held = mutableListOf<ConversationSession>()
            val refs = mutableListOf<ConversationSession>()
            val owner = request.owner
            val busy = "会话忙、存在审批或关联任务，请先处理后重试"
            val stale = "会话、文件夹或权限已变化，请重新选择"
            fun ensure(ok: Boolean, reason: String = stale) {
                if (!ok) throw FolderMoveBlocked(reason)
            }
            ensure(settings.assistants.singleOrNull { it.id == owner } != null && request.sources.isNotEmpty())
            ensure(request.create == null || request.target == null)
            try {
                for (id in request.changes.keys) {
                    val session = sessionManager.acquire(id)
                    refs.add(session)
                    ensure(session.holdFolder(), busy)
                    held.add(session)
                }
                taskLock.withLock {
                    val caller = currentCoroutineContext()
                    withContext(NonCancellable) {
                        val plan = conversationRepo.folderTransaction {
                            suspend fun folder(id: Uuid?): Folder? {
                                if (id == null) return null
                                return folderRepository.getFolderById(id)?.takeIf { it.assistantId == owner }
                                    ?: throw FolderMoveBlocked(stale)
                            }
                            val target = folder(request.target)
                            val name = request.create?.let { raw ->
                                checkedFolderName(raw, folderDao().getAll().filter { it.assistantId == owner.toString() }.map { it.name })
                            }
                            for ((id, source) in request.sources) {
                                if (id in request.changes) continue
                                val row = conversationDao().getConversationById(id.toString())
                                ensure(row != null && row.assistantId == owner.toString() && row.folderId == source?.toString().orEmpty())
                            }
                            val snapshots = held.associateWith { it.state.value }
                            suspend fun idle() {
                                ensure(settingsStore.settingsFlow.value == settings && caller.isActive)
                                ensure(!me.rerere.rikkahub.data.sync.BackupTasks.relayBlocked() &&
                                    !me.rerere.rikkahub.data.sync.DevelopmentBackup.relayBlocked(), busy)
                                val children = sessionManager.snapshot().mapNotNull { it.state.value.parentConversationId }.toSet()
                                for ((session, snapshot) in snapshots) {
                                    val id = session.id
                                    ensure(sessionManager.get(id) === session && session.state.value === snapshot)
                                    ensure(session.folderIdle() && !NativeApprovals.hasFolderTicket(id) && id !in children &&
                                        backgroundShellManager.tasks.value.values.none {
                                            it.conversationId == id && it.status == BackgroundShellStatus.RUNNING
                                        } && nativeRun(id) == null, busy)
                                }
                            }
                            idle()
                            val rows = held.map { session ->
                                val id = session.id
                                val stored = conversationRepo.readFolderSource(id)
                                val live = snapshots.getValue(session).takeIf { session.isInitialized }
                                ensure(live == null || session.existsInDatabase == (stored != null))
                                ensure(stored != null || (request.draft && request.sources.size == 1 && live?.newConversation == true))
                                val chat = live ?: stored ?: throw FolderMoveBlocked(stale)
                                for (item in listOfNotNull(stored, live)) {
                                    ensure(item.assistantId == owner && item.folderId == request.sources[id])
                                    ensure(item.folderSafe() && conversationDao().relayChildStates(id.toString()).isEmpty(), busy)
                                }
                                val source = folder(chat.folderId)
                                val base = settings.getAssistantOf(chat)
                                suspend fun scope(c: Conversation): FolderScope {
                                    val binding = folderRepository.workspaceBindingOf(c)
                                    val effective = base.withWorkspaceBinding(binding)
                                    return FolderScope(binding.isNotEmpty, effective.primaryWorkspaceId,
                                        effective.allWorkspaceIds.map { key -> workspaceDao().getById(key.toString())
                                            ?: throw FolderMoveBlocked("工作区不可用，请先检查绑定") })
                                }
                                val before = scope(chat)
                                val after = scope(chat.copy(folderId = request.target))
                                if (stored != null && live != null) {
                                    val saved = settings.getAssistantOf(stored)
                                    ensure(saved.allWorkspaceIds.toList() == base.allWorkspaceIds.toList() &&
                                        saved.primaryWorkspaceId == base.primaryWorkspaceId &&
                                        (stored.config?.relayIsolated == true) == (chat.config?.relayIsolated == true))
                                }
                                FolderChange(id, source, stored == null, before, after, chat.workspaceCwd, chat.workspaceCwds.toMap())
                            }
                            val preview = FolderPlan(request, target, name, rows)
                            if (confirmed == null) return@folderTransaction preview
                            ensure(confirmed == preview && rows.isNotEmpty())
                            val created = name?.let { folderRepository.createFolder(owner, it) }
                            val destination = created?.id ?: request.target
                            if (created != null) ensure(folder(destination) == created.copy(createAt = java.time.Instant.ofEpochMilli(created.createAt.toEpochMilli())))
                            writeFolderRows(rows.filterNot { it.draft }.associate { it.id to it.source?.id }, owner, destination)
                            idle()
                            preview.copy(target = created ?: target)
                        }
                        if (confirmed != null) held.forEach { session ->
                            NativeApprovals.begin(session.id, false)
                            session.publishFolder(plan.target?.id)
                        }
                        plan
                    }
                }
            } finally {
                held.forEach { it.releaseFolder() }
                refs.forEach { sessionManager.release(it.id) }
            }
        }

    /**
     * 还没开始的新会话跟随抽屉里选中的文件夹，首次落库时归入；已经落库的会话不受影响，移动走 [moveConversationToFolder]。
     */
    suspend fun updateDraftConversationFolder(conversationId: Uuid, folderId: Uuid?) {
        val chat = withLoadedSession(conversationId) { session ->
            session.state.value.takeUnless { session.existsInDatabase }
        } ?: return
        if (chat.folderId == folderId) return
        val plan = folderMove(FolderRequest(chat.assistantId, mapOf(chat.id to chat.folderId), folderId, draft = true))
        if (plan.affected != 0 || plan.rows.singleOrNull()?.draft != true) throw FolderMoveBlocked("请在客户端确认归类")
        folderMove(plan.request, plan)
    }

    /**
     * 文件夹内是否存在正在生成回复的会话。
     * 仅活跃 session 可能在生成；内存态 folderId 为权威（移动会先同步内存态）。
     */
    fun hasGeneratingConversationInFolder(folderId: Uuid): Boolean {
        return sessionManager.snapshot().any { it.isGenerating && it.state.value.folderId == folderId }
    }

    /**
     * 删除文件夹（folder_id 归属会被清空，会话本身保留）。
     * 已加载的会话先改内存再删库，之后落库不会写回已删除的文件夹。
     */
    suspend fun deleteFolder(folderId: Uuid) {
        sessionManager.snapshot()
            .filter { it.isInitialized && it.state.value.folderId == folderId }
            .forEach { session ->
                // 这一列由下面删文件夹时统一清空，这里只改内存，不让会话因此变成有未落库的修改
                session.updateMetadata(
                    transform = { if (it.folderId == folderId) it.copy(folderId = null) else it },
                    persist = {},
                )
            }
        folderRepository.deleteFolder(folderId)
    }

    // ---- 删除会话 ----

    /**
     * 删除会话：停掉生成后在会话的写锁内删库，内存换成一个还没落过库的新会话。
     * 还停在这个会话上的页面看到的是空会话，之后再发消息会新建记录，不会写回已删除的那条。
     */
    suspend fun deleteConversation(conversationId: Uuid) {
        parentWakeGate.revoke(conversationId)
        val session = sessionManager.getOrCreate(conversationId)
        // 正在生成的这一轮必须先停掉：否则它会把内容写回刚被清空的会话，甚至把会话重新落库
        val jobs = synchronized(session) {
            session.inbox.pause()
            session.cancelJobs()
        }
        jobs.forEach { job -> runCatching { job.join() } }
        discardQueuedMessages(session)
        // 有人在工具调用里等这个子代理的话，先告诉他会话没了，别干等到超时
        subAgentWaits.complete(
            conversationId,
            "Sub-agent conversation $conversationId was deleted before it produced a result. Do not wait for it again.",
        )
        receiptLock(conversationId).withLock {
            session.replace(newConversation(conversationId), existsInDatabase = false) { previous ->
                conversationRepo.getConversationById(conversationId)?.let { conversationRepo.deleteConversation(it) }
                // 数据库那份不知道只在内存里出现过的附件
                previous?.let { filesManager.deleteChatFiles(it.files) }
            }
            me.rerere.rikkahub.data.ai.tools.HandoverCandidates.drop(conversationId)
            me.rerere.rikkahub.data.chat.ComposerDrafts.discard(context, conversationId)
            QuestionDrafts.remove(context, conversationId.toString())
            for (name in listOf("handover-edits-v1", "handover-destination-v1")) {
                context.getSharedPreferences(name, android.content.Context.MODE_PRIVATE).edit().remove(conversationId.toString()).apply()
            }
            context.getSharedPreferences("handover-facts-v1", android.content.Context.MODE_PRIVATE)
                .edit().remove(conversationId.toString()).apply()
            // 会话没了草稿也没用了，否则同一个 id 再打开会恢复出已经删掉的内容
            draftStore.clear(conversationId)
            // 待投递的子代理结果没有接收方了
            subAgentResultStore.clear(conversationId)
            injecting.remove(conversationId)
            resumeReceipts(conversationId)
        }
        draftRestored.remove(conversationId)
        sessionManager.removeIfIdle(session)
        // 后台命令随会话一起终止, 撤销删除也不会恢复; 终止要等宽限期, 不阻塞删除
        appScope.launch { backgroundShellManager.killConversation(conversationId) }
    }

    suspend fun deleteConversationsOfAssistant(assistantId: Uuid) {
        val persisted = conversationRepo.getConversationsOfAssistant(assistantId).first().map { it.id }
        val loaded = sessionManager.snapshot()
            .filter { it.isInitialized && it.state.value.assistantId == assistantId }
            .map { it.id }
        (persisted + loaded).distinct().forEach { deleteConversation(it) }
    }

    private fun discardQueuedMessages(session: ConversationSession) {
        session.inbox.pause()
        session.inbox.state.value.messages.forEach { queued ->
            (session.inbox.remove(queued.id) as? QueuedMessage)?.let(::cleanupQueuedAttachments)
        }
        session.inbox.takeNotices()
    }

    // ---- 翻译消息 ----

    fun translateMessage(
        conversationId: Uuid,
        message: UIMessage,
        targetLanguage: Locale
    ) {
        appScope.launch(Dispatchers.IO) {
            sessionManager.withSession<Unit>(conversationId) { session ->
                try {
                    ensureInitialized(session)
                    val settings = settingsStore.awaitLoaded()

                    val messageText = message.parts.filterIsInstance<UIMessagePart.Text>()
                        .joinToString("\n\n") { it.text }
                        .trim()

                    if (messageText.isBlank()) return@withSession

                    // Set loading state for translation
                    val loadingText = context.getString(R.string.translating)
                    session.update { it.withTranslation(message.id, loadingText) }

                    translationHandler.translateText(
                        settings = settings,
                        sourceText = messageText,
                        targetLanguage = targetLanguage
                    ) { translatedText ->
                        // Update translation field in real-time
                        session.update { it.withTranslation(message.id, translatedText) }
                    }.collect { /* Final translation already handled in onStreamUpdate */ }

                    session.flush()
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    // Clear translation field on error
                    if (session.isInitialized) session.update { it.withTranslation(message.id, null) }
                    addError(e, conversationId, title = context.getString(R.string.error_title_translate_message))
                }
            }
        }
    }

    suspend fun clearTranslationField(conversationId: Uuid, messageId: Uuid) {
        mutate(conversationId) { it.withTranslation(messageId, null) }
    }

    // ---- 消息操作 ----

    suspend fun editMessage(
        conversationId: Uuid,
        messageId: Uuid,
        parts: List<UIMessagePart>
    ) {
        if (parts.isEmptyInputMessage()) return
        val settings = settingsStore.awaitLoaded()

        mutate(conversationId) { conversation ->
            conversation.editMessage(messageId, parts.replaceUserRegexes(settings.getStoredAssistantOf(conversation)))
        }
    }

    internal suspend fun restorePlan(conversationId: Uuid, key: String, expected: List<TodoItem>, items: List<TodoItem>): Unit = planLock(conversationId).withLock {
        require(expected.isNotEmpty() && expected != items)
        val source = conversationId.toString()
        val shelf = me.rerere.rikkahub.data.model.PlanShelf(context.noBackupFilesDir)
        require(shelf.belongsTo(key, source))
        withLoadedSession(conversationId, createIfMissing = false) { session ->
            session.receivePlan(items, expected) {
                withContext(Dispatchers.IO) {
                    check(shelf.read(key) == items)
                    shelf.save(source, expected)
                }
                conversationRepo.updateTodos(conversationId, items, ownerNodeId = null, expectedTodos = expected)
            }
        }
    }

    internal suspend fun receivePlan(conversationId: Uuid, items: List<TodoItem>): Unit = planLock(conversationId).withLock {
        val plan = me.rerere.rikkahub.data.model.PortablePlan.checked(items)
        withLoadedSession(conversationId, createIfMissing = false) { session ->
            session.receivePlan(plan) {
                conversationRepo.updateTodos(conversationId, plan, ownerNodeId = null,
                    protectChildren = true, expectedTodos = emptyList())
            }
        }
    }

    private fun relayIdentity406(source: Conversation, body: String, copyPlan: Boolean, title: String): Pair<String, Uuid> {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        fun field(value: String?) {
            val bytes = value?.encodeToByteArray(throwOnInvalidSequence = true)
            digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes?.size ?: -1).array())
            if (bytes != null) digest.update(bytes)
        }
        val last = source.messageNodes.lastOrNull()
        field("relay406")
        field(source.id.toString())
        field(last?.id?.toString())
        field(last?.selectIndex?.toString())
        field(last?.currentMessage?.id?.toString())
        // Room persists milliseconds, not Instant's sub-millisecond remainder.
        field(source.updateAt.toEpochMilli().toString())
        field(body)
        field(title)
        field(copyPlan.toString())
        if (copyPlan) source.todos.forEach {
            field(it.id); field(it.parentId); field(it.content); field(it.status.name)
        }
        val bytes = digest.digest()
        val request = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP or android.util.Base64.URL_SAFE)
        bytes[6] = ((bytes[6].toInt() and 15) or 128).toByte()
        bytes[8] = ((bytes[8].toInt() and 63) or 128).toByte()
        return request to Uuid.fromByteArray(bytes.copyOf(16))
    }

    private fun relayLedger406() = context.getSharedPreferences("handover-destination-v1", android.content.Context.MODE_PRIVATE)

    internal suspend fun findRelay(sourceId: Uuid, targetId: Uuid): Uuid? = withContext(Dispatchers.IO) {
        val ledger = relayLedger406()
        val owner = sourceId.toString()
        val key = targetId.toString()
        if (sourceId == targetId || (ledger.getString(owner, null) != key &&
                ledger.getString("owner:$key", null) != owner)) return@withContext null
        val source = conversationRepo.getConversationSummary(sourceId) ?: return@withContext null
        val target = conversationRepo.getConversationSummary(targetId) ?: return@withContext null
        targetId.takeIf { source.parentConversationId == null && target.assistantId == source.assistantId && target.parentConversationId == null }
    }

    internal suspend fun readRelay(sourceId: Uuid, targetId: Uuid): Conversation? = withContext(Dispatchers.IO) {
        if (findRelay(sourceId, targetId) != targetId) return@withContext null
        conversationRepo.getConversationSummary(targetId)
    }

    private fun resolveRelay(source: Conversation, settings: Settings,
        plan: me.rerere.rikkahub.data.model.RelayPlan, expected: RelaySelection) =
        source.relaySelection(settings, plan.entry, expected.choices) {
            getKoin().get<SkillManager>().listSkills().map { it.name }
        }

    internal suspend fun createRelay(source: Conversation, body: String, plan: me.rerere.rikkahub.data.model.RelayPlan, title: String,
        expected: RelaySelection): Uuid =
        planLock(source.id).withLock {
            require(body.isNotBlank() && body.encodeToByteArray().size <= 128 * 1024)
            withLoadedSession(source.id, createIfMissing = false) { session ->
                val incarnation406 = session.incarnation
                val caller406 = currentCoroutineContext()
                val copyPlan = plan.carry
                val prefs = me.rerere.rikkahub.data.ai.tools.relayPrefs(context)
                fun safe406() {
                    requireRelay(plan.valid(session.state.value.todos, prefs.relayPolicy(), prefs.getInt("mode", 0),
                        prefs.getString("ticket", null)), "清单或接力设置已变化，请重新预览")
                    if (!caller406.isActive) throw kotlinx.coroutines.CancellationException("接力已取消")
                    session.relayBlock(source, incarnation406)?.let { throw RelayBlocked(it) }
                    requireRelay(!me.rerere.rikkahub.data.sync.BackupTasks.relayBlocked() &&
                        !me.rerere.rikkahub.data.sync.DevelopmentBackup.relayBlocked(), "备份或恢复尚未结束")
                    requireRelay(backgroundShellManager.tasks.value.values.none {
                        it.conversationId == source.id && it.status == BackgroundShellStatus.RUNNING
                    }, "请等待后台命令结束")
                    requireRelay(sessionManager.snapshot().none {
                        it.state.value.parentConversationId == source.id && it.hasGenerationWork
                    }, "子任务仍在运行，请查看任务树")
                }
                withContext(Dispatchers.IO) {
                    safe406()
                    val ledger = relayLedger406()
                    val owner = source.id.toString()
                    val entries = ledger.all
                    val prior = relayRegistration(entries, owner, plan.numbered)
                    if (!plan.accepts(prior)) {
                        if (prior is RelayRegistration.Locked) throw RelayUnresolved(prior.target)
                        throw RelayBlocked("登记已变化或不完整，请重新核对")
                    }
                    val naming = plan.resolvedTitle(source)
                    requireRelay(naming != null && naming.requested == title && plan.currentSeed(entries, source),
                        "标题或编号来源已变化，请重新预览")
                    val (request, legacyId) = relayIdentity406(source, body, copyPlan, title)
                    val isolated = plan.numbered || plan.branch != null
                    val id = if (isolated) Uuid.random() else legacyId
                    require(id != source.id && source.parentConversationId == null)
                    val key = id.toString()
                    val operation = if (!isolated) null else RelayOperation(Uuid.random().toString(), owner,
                        source.assistantId.toString(), request, key, title, checkNotNull(naming).childSeed)
                    if (operation != null) {
                        requireRelay(!entries.containsKey("operation:${operation.operation}") &&
                            !entries.containsKey("origin:$key") && !entries.containsKey(operation.slot), "登记冲突，请核对")
                    }
                    val slot = operation?.slot ?: "request:$request"
                    val state = ledger.getString(slot, null)
                    val pending = "pending:$key"
                    val done = "done:$key"
                    if (state != null && state != pending && state != done) throw RelayUnresolved(id)
                    if (ledger.getString("owner:$key", null) != (if (state == null) null else owner)) throw RelayUnresolved(id)
                    val resolved = try { resolveRelay(source, settingsStore.awaitLoaded(), plan, expected) }
                    catch (e: Exception) {
                        if (e is CancellationException) throw e
                        if (state != null) throw RelayUnresolved(id)
                        throw RelayBlocked("模型或扩展不可用，请核对来源后重新预览")
                    }
                    val changed = expected.changes(resolved, source)
                    requireRelay(changed.isEmpty(), "${changed.joinToString("、")}已变化，请重新预览")
                    val selection = resolved.config
                    if (state == pending) {
                        if (ledger.getString("route:$key", null) != selection.modelRoute) throw RelayUnresolved(id)
                    }
                    fun record406(phase: String) {
                        val editor = ledger.edit().putString(slot, phase).putString("owner:$key", owner)
                        if (operation != null && phase == pending) {
                            check(plan.accepts(relayRegistration(ledger.all, owner, plan.numbered)))
                            editor.putString("current:$owner", operation.operation)
                                .putString("operation:${operation.operation}", operation.encode())
                                .putString("origin:$key", operation.operation)
                        }
                        // Force a real prefs write even after commit(false) changed the memory cache.
                        editor.putString("write:$key", Uuid.random().toString())
                        if (phase == pending) editor.putString("route:$key", selection.modelRoute)
                        else editor.remove("route:$key")
                        if (phase == done) editor.putString(owner, key)
                        check(editor.commit()) { "接力记录写入失败，请按原内容重试" }
                    }
                    fun announce(stored: Conversation?, existingTarget: Boolean) {
                        val summary = resolved.receipt(source.todos, copyPlan, stored)
                        relayMailbox.post(RelayNotice(source.id, id, summary, existingTarget))
                    }
                    // A lookup error is NOT proof of absence. Never touch a published composer.
                    val existing = try { conversationRepo.getConversationSummary(id) } catch (e: CancellationException) { throw e } catch (_: Exception) { throw RelayUnresolved(id) }
                    val retry = resolved.retry(source.todos, copyPlan, existing, state == done)
                    if (existing != null) {
                        if (state == null || findRelay(source.id, id) != id) throw RelayUnresolved(id)
                        safe406()
                        if (retry != RelayRetry.Reuse) {
                            announce(existing, true)
                            throw RelayUnresolved(id)
                        }
                        try { record406(done) } catch (_: Exception) { throw RelayUnresolved(id) }
                        announce(existing, true)
                        return@withContext id
                    }
                    requireRelay(retry == RelayRetry.Insert, "目标会话已删除，不能重复创建同一份接力")
                    safe406()
                    try { session.flush() }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { throw RelayBlocked("来源会话保存失败，请检查存储空间") }
                    safe406()
                    val children = try { conversationRepo.relayChildStates(source.id) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { throw RelayBlocked("无法读取子任务状态，请稍后重试") }
                    val waiting = children.count { it == SUB_AGENT_STATE_WAITING_APPROVAL }
                    val running = children.count { it == SUB_AGENT_STATE_RUNNING }
                    requireRelay(waiting == 0, "任务树中有 $waiting 个子任务等待审批")
                    requireRelay(running == 0, "仍有 $running 个子任务标记为运行中，请核对任务树")
                    val target = try { resolved.applyTo(source.relayTarget(copyPlan, title)).copy(id = id) }
                    catch (_: IllegalArgumentException) {
                        throw RelayBlocked(if (copyPlan) "请检查清单层级、重复 ID、长度或标题" else "请检查新会话标题")
                    }
                    val drafts = me.rerere.rikkahub.data.chat.ComposerDrafts.prefs(context)
                    val draft = drafts.getString(key, null)
                    requireRelay(draft == null || (state == pending && draft == body), "目标草稿已有不同内容，未覆盖")
                    if (sessionManager.get(id) != null || conversationRepo.existsConversationById(id)) throw RelayUnresolved(id)
                    safe406()
                    try { record406(pending) } catch (e: IllegalStateException) {
                        if (e is CancellationException) throw e
                        throw RelayBlocked("写入接力登记失败，请检查存储空间")
                    }
                    withContext(NonCancellable) {
                        safe406()
                        requireRelay(runCatching { resolveRelay(source, settingsStore.settingsFlow.value, plan, expected) }
                            .getOrNull()?.let { resolved.changes(it, source).isEmpty() } == true,
                            "接力模型、提供商或扩展已变化，请重新确认")
                        requireRelay(drafts.getString(key, null) == draft, "目标草稿已变化，未覆盖")
                        requireRelay(drafts.edit().putString(key, body).commit(),
                            "目标草稿写入失败，请检查存储空间")
                        safe406()
                        try {
                            val last = runCatching { resolveRelay(source, settingsStore.settingsFlow.value, plan, expected) }.getOrNull()
                            requireRelay(last != null && resolved.changes(last, source).isEmpty(), "接力配置已变化，请重新预览")
                            safe406()
                            conversationRepo.insertRelay(source, target, title)
                        } catch (failure: Exception) {
                            // The FTS index can throw after the Room transaction was committed.
                            val present = try { conversationRepo.existsConversationById(id) }
                                catch (_: Exception) { throw RelayUnresolved(id) }
                            if (!present) {
                                if (failure is RelayBlocked) throw failure
                                throw RelayBlocked("未创建会话，请检查存储空间、来源配置和清单后重新预览")
                            }
                        }
                        try {
                            if (findRelay(source.id, id) != id) throw RelayUnresolved(id)
                            record406(done)
                        } catch (_: Exception) { throw RelayUnresolved(id) }
                        // Already committed and linked. A failed optional read must not trigger another create.
                        val stored = try { conversationRepo.getConversationSummary(id) } catch (_: Exception) { null }
                        announce(stored, false)
                        if (stored == null || (plan.numbered && stored.title != title) || resolved.mismatch(source.todos, copyPlan, stored).isNotEmpty()) throw RelayUnresolved(id)
                        id
                    }
                }
            }
        }

    suspend fun forkConversationAtMessage(
        conversationId: Uuid,
        messageId: Uuid,
        // Old clients without the choice UI must not silently copy future tasks.
        copyCurrentTodos: Boolean = false,
    ): Conversation {
        val source = withLoadedSession(conversationId) { it.state.value }
        val existingTitles = conversationRepo.getTitlesOfAssistant(source.assistantId)
        val fork = source.fork(messageId, existingTitles, copyCurrentTodos, copyFile = ::copyChatFile)
            ?: throw NotFoundException("Message not found")
        // 新会话直接落库，打开时再从数据库加载
        val forkConversation = conversationStore.prepareWrite()(fork)
        conversationRepo.insertConversation(forkConversation)
        memoryConsolidationScheduler.onConversationForked(forkConversation)
        return forkConversation
    }

    private fun copyChatFile(url: String): String =
        filesManager.createChatFilesByContents(listOf(url.toUri())).firstOrNull()?.toString() ?: url

    suspend fun selectMessageNode(
        conversationId: Uuid,
        nodeId: Uuid,
        selectIndex: Int
    ) {
        mutate(conversationId) { conversation ->
            val targetNode = conversation.messageNodes.firstOrNull { it.id == nodeId }
                ?: throw NotFoundException("Message node not found")
            if (selectIndex !in targetNode.messages.indices) {
                throw BadRequestException("Invalid selectIndex")
            }
            if (targetNode.selectIndex == selectIndex) return@mutate conversation
            conversation.selectBranch(nodeId, selectIndex)
        }
    }

    // 收藏记录在单独的表里，节点上的标记只用于显示，不需要落库
    suspend fun setNodeFavorite(conversationId: Uuid, nodeId: Uuid, favorite: Boolean) {
        val session = sessionManager.get(conversationId)?.takeIf { it.isInitialized } ?: return
        session.updateMetadata(transform = { it.withNodeFavorite(nodeId, favorite) }, persist = {})
    }

    suspend fun deleteMessage(
        conversationId: Uuid,
        messageId: Uuid,
        failIfMissing: Boolean = true,
    ) {
        var todosCleared = false
        mutate(conversationId) { conversation ->
            val nodeId = conversation.getMessageNodeByMessageId(messageId)?.id
            val updated = conversation.deleteMessage(messageId)
                ?: if (failIfMissing) throw NotFoundException("Message not found") else conversation
            // 清单是这条消息写下的，消息没了清单也就没有来源
            if (nodeId != null && nodeId == updated.todosOwnerNodeId) {
                todosCleared = true
                updated.copy(todos = emptyList(), todosOwnerNodeId = null)
            } else {
                updated
            }
        }
        // 整条保存会把库里还在的清单当成内存没同步捡回来，清空要单独落库
        if (todosCleared) conversationRepo.updateTodos(conversationId, emptyList())
    }

    suspend fun deleteMessage(
        conversationId: Uuid,
        message: UIMessage,
    ) {
        deleteMessage(conversationId, message.id, failIfMissing = false)
    }

    // Trusted native entry only. Never registered with tools, Binder or event handlers.
    private class WorkspaceHold : CancellationException("等待工作区，未完成")

    private suspend fun nativeRun(id: Uuid): StudioRun? = withContext(Dispatchers.IO) {
        AlbpInbox.localRun(context, java.util.UUID.fromString(id.toString()))
    }

    // Pin the task and run for the whole turn. Stop/replacement cannot turn a failed
    // lookup into permission to send the next request. No IPC or polling for status.
    private suspend fun workspaceWaiting(id: Uuid, pinned: StudioRun? = null): Boolean {
        currentCoroutineContext().ensureActive()
        if (invitations.value[id]?.intent != null || submitting.contains(id)) return true
        val live = nativeRun(id)
        if (pinned != null && (live == null || live.copy(phase = pinned.phase) != pinned))
            throw CancellationException("原生任务已停止或变化")
        if (live == null) return false
        if (live.phase == LocalPhase.REGISTERED && withContext(Dispatchers.IO) {
                taskLedger.firstSlotFor(live)?.operation != null
            }) return true // UNKNOWN: reconcile the original operation, never generate a replacement.
        if (live.phase != LocalPhase.WAITING_WORKSPACE) {
            if (live.phase.fenced) throw CancellationException("原生任务尚未接管或已停用")
            if (pinned != null && live.phase != pinned.phase) throw CancellationException("任务阶段已变化")
            return false
        }
        val verified = withStudioScope(id) { scope, _ ->
            scope == live.scope && taskLedger.boundTask(scope.owner.conversation) == live
        }
        currentCoroutineContext().ensureActive()
        if (verified != true) throw CancellationException("原生任务身份已变化")
        return true
    }

    private suspend fun checkWorkspace(session: ConversationSession, pinned: StudioRun? = null) {
        if (workspaceWaiting(session.id, pinned)) throw WorkspaceHold()
    }

    private val taskLedger by lazy { AlbpInbox.shared(context) }
    private val taskLock = kotlinx.coroutines.sync.Mutex()
    private val stopEpoch = AlbpInbox.stopEpoch

    private val stoppingTasks = AlbpInbox.stopping

    internal suspend fun studioRequestPreview(id: Uuid): String = withContext(Dispatchers.IO) {
        val reader = me.rerere.rikkahub.data.agentlab.ReadOwner.current()
        val pair = reader?.let {
            FirstPair(context, null, pairedOnly = true).withTaskPair { _, hash, route -> route to hash }
        }
        withStudioScope(id) { scope, route ->
            val snapshot = try { AlbpInbox.requestSnapshot(context, scope) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { return@withStudioScope "${scope.principalType} · 本机登记不可读或与当前身份、策略不符。" }
            val link = when {
                reader == null || pair == null -> "未连接，请在设置中核对"
                pair.first != route || me.rerere.rikkahub.data.agentlab.ReadOwner.current() !== reader -> "连接已变化"
                else -> reader.requestLink(route, pair.second, snapshot?.second)
            }
            me.rerere.rikkahub.data.agentlab.requestExplanation(scope, snapshot?.first, link)
        } ?: "会话身份、配对或任务状态未核实。"
    }

    private suspend fun workspaceInput(id: Uuid): WorkspaceInput? = withStudioDetails(id) { scope, route, hash, chain ->
        if (scope.principalType != "WORKER") return@withStudioDetails null
        val run = taskLedger.boundTask(scope.owner.conversation) ?: return@withStudioDetails null
        if (run.scope != scope) return@withStudioDetails null
        // Intent policy only. No project adapter or grant is exposed to this path.
        val policy = AlbpMcp.Local.from(chain, run.policyGeneration, null, null,
            setOf("source.read", "source.create", "source.edit", "source.search", "project.snapshot", "delivery.submit"))
        WorkspaceInput(run, route, hash, policy)
    }

    internal suspend fun refreshLabDirectory(id: Uuid, reader: me.rerere.rikkahub.data.agentlab.OnlineReview,
        gesture: SourceGesture? = null, additionalFence: () -> Boolean = { true }) = withContext(Dispatchers.IO) {
        val job = currentCoroutineContext()[Job]
        val epoch = stopEpoch.get()
        val settings = settingsStore.awaitLoaded()
        val input = requireNotNull(workspaceInput(id))
        val run = input.run
        check(run.phase == LocalPhase.WAITING_WORKSPACE)
        fun live() = job != null && !job.isCancelled && stopEpoch.get() == epoch && stoppingTasks.get() == 0 &&
            sessionManager.get(id)?.hasGenerationWork != true && settingsStore.settingsFlow.value == settings &&
            ReadOwner.current() === reader && additionalFence()
        fun refresh() = live() && kotlinx.coroutines.runBlocking { workspaceInput(id) == input } && live()
        val row = AlbpInbox.Evidence(run, false, false, "RECOVERY", run.phase.name, null, null, null,
            run.attempt.task, null, null)
        val target = me.rerere.rikkahub.data.agentlab.LocalReview.Target(row, run.scope, input.route, input.hash, input.policy)
        var snapshot: me.rerere.rikkahub.data.agentlab.CatalogSnapshot? = null
        val result = reader.reviewWorkspace(taskLedger, target, null, ::live, ::refresh, catalogOnly = true, source = gesture) { snapshot = it }
        check(refresh())
        result.first to snapshot
    }

    // The UI projects assistantId to the chat owner. Pin the underlying store, not that copy.
    internal fun directorySettings(chat: Conversation, projected: Settings): Settings? =
        settingsStore.settingsFlow.value.takeIf {
            it.copy(assistantId = chat.assistantId) == projected && it.providerProxies.isEmpty() && it.networkSetting.proxyUrl.isBlank()
        }

    // Dedicated foreground turn. Never release WAITING_WORKSPACE or resume the agent loop.
    internal suspend fun askDirectory(chat: Conversation, settings: Settings, model: Model,
        endpoint: DirectoryEndpoint, chosen: CatalogSnapshot): String = withContext(Dispatchers.IO) {
        val id = chat.id
        val session = requireNotNull(sessionManager.get(id))
        val job = requireNotNull(currentCoroutineContext()[Job])
        val epoch = stopEpoch.get()
        val started = android.os.SystemClock.elapsedRealtime()
        fun live(): Boolean {
            val now = session.state.value
            return job.isActive && epoch == stopEpoch.get() && stoppingTasks.get() == 0 &&
                android.os.SystemClock.elapsedRealtime() - started in 0L until 120000L &&
                sessionManager.get(id) === session && session.state.value === chat && now.sameExecutionContext(chat) &&
                !session.hasGenerationWork && settingsStore.settingsFlow.value === settings &&
                chat.parentConversationId != null && !chat.subAgentTask.isNullOrBlank() &&
                settings.getChatModelOf(now) == model && endpoint.matches(model, settings.providers) &&
                ReadOwner.current() === chosen.session
        }
        check(live() && chosen.page == null && chosen.canListForModel() &&
            chosen.pin.run.scope.owner.conversation.toString() == id.toString())
        var latest = chosen
        fun refresh(list: Boolean): CatalogSnapshot {
            check(live())
            val gesture = if (list) SourceGesture(latest, "lab_list") else null
            val next = requireNotNull(kotlinx.coroutines.runBlocking {
                refreshLabDirectory(id, chosen.session, gesture, ::live).second
            })
            check(next.pin == chosen.pin && next.session === chosen.session && next.canListForModel() && live())
            latest = next
            return next
        }
        DirectoryTurn.run(model.modelId, checkpoint = { refresh(false) }, files = {
            val page = requireNotNull(refresh(true).page)
            check(page.recheck() && live())
            requireNotNull(page.files)
        }, send = { request, beforeWrite ->
            endpoint.post(request) {
                beforeWrite()
                check(latest.canListForModel() && live())
            }
        }).also { check(latest.canListForModel() && live()) }
    }

    internal class Invitation(val offer: WorkspaceOffer, val epoch: Long, val start: Long,
        val intent: kotlinx.serialization.json.JsonObject? = null, val scope: ToolScope? = null,
        val reply: Uuid? = null, val call: UIMessagePart.Tool? = null)
    private val invitations = MutableStateFlow<Map<Uuid, Invitation>>(emptyMap())
    internal val workspaceInvitations = invitations.asStateFlow()
    private val submitting = java.util.concurrent.ConcurrentHashMap.newKeySet<Uuid>()

    @Synchronized private fun swapInvitation(id: Uuid, old: Invitation?, next: Invitation?): Boolean {
        val all = invitations.value
        if (all[id] !== old) return false
        invitations.value = if (next == null) all - id else all + (id to next)
        return true
    }

    internal fun declineProposal(id: Uuid, expected: Invitation) = swapInvitation(id, expected, null)

    private suspend fun currentOffer(id: Uuid, item: Invitation): Boolean = withContext(Dispatchers.IO) {
        val expected = item.offer
        val job = currentCoroutineContext()[Job]
        fun live() = job?.isActive == true && item.epoch == stopEpoch.get() && stoppingTasks.get() == 0 &&
            nativeApprovalLive(item.start, android.os.SystemClock.elapsedRealtime()) && ReadOwner.current() === expected.session
        try {
            if (!live() || expected.slot.operation != null || expected.options.isEmpty() || workspaceInput(id) != expected.input)
                return@withContext false
            val fresh = expected.session.offer(taskLedger, expected.input, ::live)
            fresh != null && fresh.slot == expected.slot && fresh.options == expected.options && live()
        } catch (e: CancellationException) { throw e } catch (_: Exception) { false }
    }

    internal suspend fun enableProposal(id: Uuid, offer: WorkspaceOffer): Boolean {
        val item = Invitation(offer, stopEpoch.get(), android.os.SystemClock.elapsedRealtime())
        return currentOffer(id, item) && sessionManager.get(id)?.hasGenerationWork != true &&
            !submitting.contains(id) && swapInvitation(id, null, item)
    }

    private suspend fun stageProposal(id: Uuid, item: Invitation, scope: ToolScope, reply: Uuid,
        call: UIMessagePart.Tool): Boolean {
        val intent = try { AlbpMcp.proposal(call.input, item.offer.options) } catch (_: Exception) { return false }
        if (invitations.value[id] !== item || !currentOffer(id, item)) return false
        currentCoroutineContext().ensureActive()
        return swapInvitation(id, item, Invitation(item.offer, item.epoch, item.start, intent, scope, reply, call))
    }

    internal suspend fun confirmProposal(id: Uuid, item: Invitation): String {
        val stale = "提议已失效或范围变化，未提交。"
        if (!submitting.add(id)) return stale
        try {
            if (!swapInvitation(id, item, null)) return stale
            val call = item.call ?: return stale
            val scope = item.scope ?: return stale
            val intent = item.intent ?: return stale
            val chat = sessionManager.get(id)?.state?.value ?: return stale
            val reply = chat.messageNodes.lastOrNull()?.currentMessage ?: return stale
            val saved = reply.getTools().singleOrNull() ?: return stale
            if (reply.id != item.reply || saved.toolCallId != call.toolCallId || saved.input != call.input ||
                saved.toolName != "workspace_request" || !saved.isExecuted || !currentOffer(id, item) ||
                permissionFailure(scope, chat, saved.toolName, auto = true) != null ||
                sessionManager.get(id)?.state?.value != chat) return stale
            val request = AlbpMcp.confirmedProposal(intent)
            return sendWorkspace(id, item.offer, request, item)
        } finally { submitting.remove(id) }
    }

    internal suspend fun workspaceOffer(id: Uuid): WorkspaceOffer? = withContext(Dispatchers.IO) {
        val reader = ReadOwner.current() ?: return@withContext null
        val job = currentCoroutineContext()[Job]
        val epoch = stopEpoch.get()
        val input = workspaceInput(id) ?: return@withContext null
        reader.offer(taskLedger, input) {
            job?.isActive == true && epoch == stopEpoch.get() && stoppingTasks.get() == 0 &&
                sessionManager.get(id)?.hasGenerationWork != true && ReadOwner.current() === reader
        }
    }

    internal suspend fun sendWorkspace(id: Uuid, offer: WorkspaceOffer, request: AlbpMcp.Action.Request?,
        proposal: Invitation? = null): String =
        withContext(Dispatchers.IO) {
            val job = currentCoroutineContext()[Job]
            val epoch = stopEpoch.get()
            val settings = settingsStore.awaitLoaded()
            fun active() = job?.isActive == true && stopEpoch.get() == epoch && stoppingTasks.get() == 0 &&
                sessionManager.get(id)?.hasGenerationWork != true && settingsStore.settingsFlow.value == settings &&
                ReadOwner.current() === offer.session && (proposal == null ||
                    (epoch == proposal.epoch && settings == proposal.scope?.settings &&
                        nativeApprovalLive(proposal.start, android.os.SystemClock.elapsedRealtime()) &&
                        sessionManager.get(id)?.state?.value?.messageNodes?.lastOrNull()?.currentMessage?.id == proposal.reply))
            val verified = try {
                offer.session.submitFirst(taskLedger, offer, request, ::active) {
                    active() && kotlinx.coroutines.runBlocking { workspaceInput(id) == offer.input } && active()
                }
            } catch (e: CancellationException) { throw e } catch (_: Exception) { false }
            if (verified) "已核实本人待办，等待审批。未授权、未执行工程操作。"
            else "未确认提交结果。请刷新资格；如有未决记录，仅核对原申请，不重发。"
        }

    internal suspend fun registerStudioTask(id: Uuid): StudioRun? = withContext(Dispatchers.IO) {
        val epoch = stopEpoch.get()
        val job = currentCoroutineContext()[Job]
        val reader = me.rerere.rikkahub.data.agentlab.ReadOwner.current() ?: return@withContext null
        val settings = settingsStore.awaitLoaded()
        fun live() = job?.isActive == true && epoch == stopEpoch.get() && stoppingTasks.get() == 0 &&
            sessionManager.get(id)?.hasGenerationWork != true && settingsStore.settingsFlow.value == settings &&
            me.rerere.rikkahub.data.agentlab.ReadOwner.current() === reader
        suspend fun snapshot() = withStudioScope(id, { scope, route -> scope to route })
        val expected = snapshot() ?: return@withContext null
        if (!live()) return@withContext null
        val digest = FirstPair(context, null, pairedOnly = true).withTaskPair { _, hash, route ->
            hash.takeIf { route == expected.second }
        } ?: return@withContext null
        reader.initial(taskLedger, expected.first, expected.second, digest, ::live) { live() && snapshot() == expected }
    }

    internal suspend fun recoverStudioTask(expected: StudioRun, source: RecoverySource,
                                           lease: AlbpClient.RecoveryLease? = null): StudioRun? {
        if (lease == null) return null
        val id = Uuid.parse(expected.scope.owner.conversation.toString())
        val epoch = stopEpoch.get()
        val policy = settingsStore.settingsFlow.value
        return withStudioScope(id) { scope, route ->
            if (scope != expected.scope) return@withStudioScope null
            AlbpClient.recover(taskLedger, expected, source, route, lease) {
                epoch == stopEpoch.get() && stoppingTasks.get() == 0 && settingsStore.settingsFlow.value == policy &&
                    sessionManager.get(id)?.hasGenerationWork != true
            }
        }
    }

    internal suspend fun readStudioTask(task: String): StudioRun? = withContext(Dispatchers.IO) {
        taskLedger.lookup(task)
    }

    internal suspend fun interruptStudioTask(run: StudioRun): Boolean = withContext(Dispatchers.IO) {
        taskLedger.interrupt(run)
    }

    internal suspend fun interruptStudioTask(id: Uuid): Boolean {
        val run = nativeRun(id) ?: return false
        return interruptStudioTask(run) && nativeRun(id) == run.copy(phase = LocalPhase.INTERRUPTED)
    }

    internal suspend fun stopLabTask(id: Uuid) = stopStudioTasks(id)

    internal suspend fun prepareStudioOperation(run: StudioRun, revision: AlbpInbox.Revision) =
        withStudioScope(Uuid.parse(run.scope.owner.conversation.toString())) { scope, _ ->
            if (scope == run.scope) taskLedger.prepareOperation(run, revision) else null
        }

    internal suspend fun takeStudioOperationOnce(run: StudioRun, revision: AlbpInbox.Revision) =
        withStudioScope(Uuid.parse(run.scope.owner.conversation.toString())) { scope, _ ->
            if (scope == run.scope) taskLedger.takeOnce(run, revision) else null
        }

    internal suspend fun studioOperations(run: StudioRun) =
        withStudioScope(Uuid.parse(run.scope.owner.conversation.toString())) { scope, _ ->
            if (scope == run.scope) taskLedger.operations(run) else null
        }

    internal suspend fun reconcileStudioOperation(run: StudioRun, operation: String, lease: AlbpClient.VerifiedLease) =
        withStudioScope(Uuid.parse(run.scope.owner.conversation.toString())) { scope, route ->
            if (scope == run.scope) taskLedger.reconcile(run, operation, route, lease) else null
        }

    private suspend fun <T : Any> withStudioScope(id: Uuid, action: (StudioScope, PairRoute) -> T?): T? =
        withStudioDetails(id) { scope, route, _, _ -> action(scope, route) }

    private suspend fun <T : Any> withStudioDetails(id: Uuid,
        action: (StudioScope, PairRoute, String, List<Pair<Conversation, Assistant>>) -> T?): T? {
        val epoch = stopEpoch.get()
        if (stoppingTasks.get() != 0) return null
        return withContext(Dispatchers.IO) {
            taskLock.withLock {
                val settings = settingsStore.awaitLoaded()
                val chain = mutableListOf<Pair<Conversation, Assistant>>()
                var next = id
                while (true) {
                    if (chain.size >= 3) return@withLock null
                    val row = conversationRepo.getConversationById(next) ?: return@withLock null
                    if (row.id != next) return@withLock null
                    val agent = settings.assistants.singleOrNull { it.id == row.assistantId } ?: return@withLock null
                    chain.add(row to agent)
                    next = row.parentConversationId ?: break
                }
                FirstPair(context, null, pairedOnly = true).withTaskPair { peer, digest, route ->
                    val scope = studioScope(chain, peer, digest) { key ->
                        val server = settings.mcpServers.single { it.id.toString() == key }.commonOptions
                        server.enable.toString() + server.tools.map {
                            "${it.name.length}:${it.name}:${it.enable}:${it.needsApproval}"
                        }.sorted().joinToString()
                    }
                    if (settingsStore.settingsFlow.value != settings || epoch != stopEpoch.get()) return@withTaskPair null
                    for ((row, _) in chain) {
                        val session = sessionManager.get(row.id) ?: continue
                        val live = session.state.value
                        if (!session.isInitialized || !session.existsInDatabase || !live.sameExecutionContext(row) ||
                            live.subAgentState != row.subAgentState) return@withTaskPair null
                    }
                    val recorded = action(scope, route, digest, chain)
                    recorded?.takeIf { epoch == stopEpoch.get() && stoppingTasks.get() == 0 }
                }
            }
        }
    }

    private suspend fun stopStudioTasks(id: Uuid) {
        invitations.value[id]?.let { declineProposal(id, it) }
        stoppingTasks.incrementAndGet()
        stopEpoch.incrementAndGet()
        try {
            withContext(NonCancellable + Dispatchers.IO) {
                taskLock.withLock {
                    if (java.io.File(context.noBackupFilesDir, "albp-studio.db").exists()) {
                        taskLedger.stopTree(java.util.UUID.fromString(id.toString()))
                    }
                }
            }
        } finally {
            stoppingTasks.decrementAndGet()
        }
    }

    // 停止当前会话生成任务（不清理会话缓存）
    suspend fun stopGeneration(conversationId: Uuid, expectedJob: Job? = null) {
        val session = sessionManager.get(conversationId) ?: run {
            if (expectedJob == null) {
                parentWakeGate.revoke(conversationId)
                receiptStops.edit().putBoolean(conversationId.toString(), true).apply()
                stopStudioTasks(conversationId)
            }
            return
        }
        val jobs = synchronized(session) {
            // setJob uses this same monitor. Never pause the next turn for a stale dialog.
            if (expectedJob != null && !matchesStopTurn(expectedJob, session.getJob())) return
            parentWakeGate.revoke(conversationId)
            session.inbox.pause()
            receiptStops.edit().putBoolean(conversationId.toString(), true).apply()
            session.cancelJobs(RequestedGenerationStop())
        }
        stopStudioTasks(conversationId)
        if (jobs.isEmpty()) return
        jobs.forEach { it.join() }
        if (session.isInitialized) finishInterruptedPendingTools(session)
        draftStore.clear(conversationId)
    }
}

// Ephemeral and separate from child continuation. No Session, Activity or message history retained.
internal class ParentWakeGate {
    private val epochs = kotlinx.coroutines.flow.MutableStateFlow<Map<Uuid, Uuid>>(emptyMap())
    val grants: StateFlow<Map<Uuid, Uuid>> get() = epochs
    private val invalidated = mutableMapOf<Uuid, Uuid>()

    @Synchronized fun enable(owner: Uuid, enabled: Boolean) {
        epochs.value = if (enabled) epochs.value + (owner to Uuid.random()) else epochs.value - owner
        if (epochs.value.isEmpty()) invalidated.clear()
    }

    @Synchronized fun revoke(id: Uuid) {
        if (epochs.value.isNotEmpty()) invalidated[id] = Uuid.random()
    }

    @Synchronized fun issue(scope: ToolScope, child: Conversation, interactive: Boolean): ParentWake? {
        val token = epochs.value[scope.assistant.id] ?: return null
        if (!interactive || scope.parent != null || scope.userAnchor == null || child.parentConversationId != scope.chatId ||
            scope.config?.chatModelId != scope.model.id || scope.settings.modelRouteFor(scope.model.id) == null) return null
        val owner = scope.settings.enabledDispatcher(scope.assistant.id) ?: return null
        val target = scope.settings.assistants.singleOrNull { it.id == child.assistantId } ?: return null
        if (target !in dispatchableSubAgents(owner, scope.settings.assistants)) return null
        return ParentWake(scope, child.id, child.assistantId, token, invalidated[scope.chatId], invalidated[child.id])
    }

    @Synchronized fun current(ticket: ParentWake, chat: Conversation, settings: Settings): Boolean {
        val scope = ticket.scope
        return epochs.value[scope.assistant.id] == ticket.token && invalidated[scope.chatId] == ticket.parentEpoch &&
            invalidated[ticket.child] == ticket.childEpoch && chat.id == scope.chatId && chat.parentConversationId == null &&
            chat.assistantId == scope.assistant.id && chat.executionAnchor() == scope.userAnchor &&
            chat.config.executionConfig(false) == scope.config.executionConfig(false) &&
            approvalSettingsFailure(scope.settings, settings, scope.assistant, "dispatch_sub_agent") == null
    }
}

internal class ParentWake(val scope: ToolScope, val child: Uuid, val target: Uuid, val token: Uuid,
    val parentEpoch: Uuid?, val childEpoch: Uuid?)

// A grant alone cannot follow a regeneration or a branch that lost the actual dispatch.
internal fun Conversation.keptDispatch(ticket: ParentWake): Boolean {
    val target = ticket.scope.settings.assistants.singleOrNull { it.id == ticket.target } ?: return false
    val expected = parallelDispatchReceipt(target, ticket.child)
    return handoffs().count { (_, tool) ->
        tool.toolName == "dispatch_sub_agent" && (tool.output.singleOrNull() as? UIMessagePart.Text)?.text == expected
    } == 1
}

internal fun heartbeatEnabled(owner: Assistant, settings: Settings, hour: Int): Boolean {
    val rule = owner.heartbeat
    if (!rule.enabled || !rule.isActiveAt(hour) || settings.assistants.singleOrNull { it.id == owner.id } != owner)
        return false
    val model = rule.modelId ?: return true // alarm only
    return settings.providers.singleOrNull { provider -> provider.models.any { it.id == model } }?.enabled == true
}

internal class HeartbeatOffer(val owner: Assistant, val id: Uuid, prompt: String, private val mapped: () -> String?) {
    private val source = Uuid.random()
    val notice = UIMessage(id = source, role = MessageRole.USER, parts = listOf(UIMessagePart.Notice(
        title = "自动心跳", text = "（定时系统心跳，非用户输入，不授予工具权限）\n$prompt", id = source)))

    fun allowed(chat: Conversation, settings: Settings, inbox: InboxState, stopped: Boolean, busy: Boolean,
                waiting: Boolean, rotating: Boolean = false, hour: Int = java.time.LocalDateTime.now().hour): Boolean =
        !busy && !waiting && owner.heartbeat.modelId != null && mapped() == id.toString() &&
            chat.id == id && chat.assistantId == owner.id && chat.parentConversationId == null &&
            chat.subAgentTask == null && chat.config?.relayIsolated != true && heartbeatEnabled(owner, settings, hour) &&
            (rotating || (chat.config?.chatModelId == owner.heartbeat.modelId &&
                settings.getChatModelOf(chat)?.id == owner.heartbeat.modelId)) && backgroundIdle(chat, inbox, stopped, false)
}

internal fun backgroundIdle(chat: Conversation, inbox: InboxState, stopped: Boolean, recovering: Boolean): Boolean =
    !recovering && !stopped && !inbox.paused && inbox.items.isEmpty() && !chat.receiptBlocked() &&
        chat.currentMessages.none { message -> message.getTools().any { !it.isExecuted } }

internal fun resultReceipt(child: Uuid, reply: Uuid): Uuid = Uuid.parse(
    java.util.UUID.nameUUIDFromBytes("result:$child:$reply".toByteArray()).toString())

internal fun receiptLabel(evidence: ReceiptEvidence): String = when (evidence) {
    ReceiptEvidence.UNKNOWN -> "本轮回传未核实 · 请求输出未核实"
    ReceiptEvidence.QUEUED -> "待回传 · 请求输出未核实"
    ReceiptEvidence.WRITTEN -> "已写入父会话 · 请求输出未核实"
    ReceiptEvidence.OUTPUT -> "已写入父会话 · 携带本回执的模型请求已获有效输出"
}

private fun Conversation.handoffs() = currentMessages.asSequence().filter { it.role == MessageRole.ASSISTANT }
    .flatMap { message -> message.getTools().asSequence().filter { tool ->
        tool.isExecuted && tool.toolCallId.isNotBlank() &&
            (tool.toolName == "dispatch_sub_agent" || tool.toolName == "await_sub_agent")
    }.map { (message.id to it.toolCallId) to it } }

internal fun Conversation.executedHandoffs() = handoffs().map { it.first }.toSet()

internal fun Conversation.containsHandoff(claim: SubAgentClaim): Boolean = handoffs().any { (key, tool) ->
    val output = (tool.output.singleOrNull() as? UIMessagePart.Text)?.text
    key !in claim.previousTools && (output == claim.text ||
        (tool.toolName == "await_sub_agent" && output == earlierResult(claim.text)))
}

internal fun earlierResult(text: String) =
    "This result was produced before the wait started and has not been delivered yet; it is from an earlier round, not a new one.\n\n$text"

internal const val END_REVIEW = "已核对，结束本轮"

internal class ReviewTarget(val nodeId: Uuid, val reply: UIMessage, val reason: String)

internal fun Conversation.reviewTarget(): ReviewTarget? {
    val stop = currentMessages.activeToolStop() ?: return null
    if (isAwaitingToolApproval) return null
    // upsertMessage addresses a node then a message by id. Reject ambiguous imports.
    val node = messageNodes.singleOrNull { it.currentMessage === stop.message } ?: return null
    if (messageNodes.count { it.id == node.id } != 1 ||
        node.messages.count { it.id == stop.message.id } != 1) return null
    return ReviewTarget(node.id, stop.message, stop.reason)
}

internal fun Conversation.endReviewedBatch(
    content: List<UIMessagePart>, shown: Conversation = this,
): Conversation? {
    // Pin the immutable displayed revision (including branch, message, calls and stop), not just ids.
    if (this !== shown || (content.singleOrNull() as? UIMessagePart.Text)?.text?.trim() != END_REVIEW) return null
    val target = reviewTarget() ?: return null
    val reason = target.reason
    val reply = target.reply
    val closed = reply.copy(parts = reply.parts.map { part ->
        if (part !is UIMessagePart.Tool || part.isExecuted) part else {
            val text = when (val state = part.approvalState) {
                is ToolApprovalState.Answered -> state.answer
                is ToolApprovalState.Denied -> "Tool execution denied by user."
                else -> "$reason；本轮已结束，不重试，未确认完成"
            }
            part.copy(output = listOf(UIMessagePart.Text(text)), liveMcp = null)
        }
    })
    val settled = upsertMessage(target.nodeId, closed)
    return settled.copy(messageNodes = settled.messageNodes + UIMessage.user(END_REVIEW).toMessageNode())
}

internal fun Conversation.receiptBlocked(): Boolean = isAwaitingToolApproval || currentMessages.toolStopReason() != null ||
    currentMessages.lastOrNull()?.getTools()?.any { !it.isExecuted } == true

internal fun ConversationSession.readyForReceipts(): Boolean = existsInDatabase && !hasGenerationWork &&
    !state.value.receiptBlocked() && inbox.state.value.let { !it.paused && it.messages.isEmpty() }

internal fun successTurnAllowed(chat: Conversation, interactive: Boolean, recovering: Boolean): Boolean =
    chat.parentConversationId != null || (interactive && !recovering)

internal fun Conversation.receiptIds(noticesOnly: Boolean = false): Set<String> = buildSet {
    for (node in messageNodes) for (message in node.messages) {
        if (!noticesOnly || message.isSubAgentNotice) add(message.id.toString())
        for (part in message.parts) if (part is UIMessagePart.Notice) part.id?.let { add(it.toString()) }
    }
}

internal suspend fun persistSuccessReceipts(session: ConversationSession, store: SubAgentResultStore,
    pending: SubAgentResultBatch) {
    if (pending.isEmpty) return
    session.tryUpdate { chat ->
        if (!session.readyForReceipts()) return@tryUpdate null
        val seen = chat.receiptIds()
        val nodes = pending.ids.indices.filter { pending.ids[it] !in seen }.map { index ->
            UIMessage(id = Uuid.parse(pending.ids[index]), role = MessageRole.USER, isSubAgentNotice = true,
                parts = listOf(UIMessagePart.Text(formatSubAgentResults(listOf(pending.texts[index]))))).toMessageNode()
        }
        if (nodes.isEmpty()) chat else chat.copy(messageNodes = chat.messageNodes + nodes)
    } ?: return
    val saved = session.flush()
    val standalone = saved.currentMessages.filter { it.isSubAgentNotice }.mapTo(hashSetOf()) { it.id.toString() }
    store.acknowledge(session.id, pending, saved.receiptIds(noticesOnly = true), standalone, recordWritten = true)
}

/** 活动轮次注入用：与持久 Notice 节点相同正文，不能省略或改成普通结果。 */
internal fun subAgentFailureNoticeParts(
    pending: SubAgentFailureNoticeBatch,
    title: String,
): List<UIMessagePart.Notice> = pending.notices.map { notice ->
    UIMessagePart.Notice(
        title = title,
        text = SUB_AGENT_NOTICE_FRAMING + "\n" + notice.text,
        id = Uuid.parse(notice.id),
    )
}

/**
 * 异常通知自动轮次门卫。暂停且队列为空是上一轮留下的状态，与既有结果投递规则一致；
 * 只要仍有用户消息就优先等待用户队列。门卫只决定受理，不代表模型已经消费。
 */
internal fun canStartSubAgentFailureTurn(
    hasGenerationWork: Boolean,
    awaitingToolApproval: Boolean,
    existsInDatabase: Boolean,
    inboxPaused: Boolean,
    inboxQueuedMessages: Int,
    maxContextReached: Boolean,
    autoCompressEnabled: Boolean,
): Boolean {
    if (hasGenerationWork || awaitingToolApproval || !existsInDatabase) return false
    if (inboxQueuedMessages > 0) return false
    if (maxContextReached && !autoCompressEnabled) return false
    return true
}

/** 子代理一轮的结局事件（悬浮球角标用）：completed=false 表示失败/取消，不计成功 */
data class SubAgentRoundEvent(
    val childId: Uuid,
    val completed: Boolean,
    /** 单调递增序号，同一进程内唯一；消费方据此只消费每个事件一次 */
    val sequence: Long,
    /** Stable owner and original monotonic completion time; never resolved at replay time. */
    val rootId: Uuid,
    val occurredAtMillis: Long,
)

/** 只绑定实际进入最终 StepRequest 的消息 ID；未展开进请求或后续新到的 ID 不得确认。 */
internal fun subAgentWakeIdsForRequest(
    pending: SubAgentWakeBatch,
    requestMessages: List<UIMessage>,
): List<Uuid> {
    val requestIds = requestMessages.mapTo(HashSet()) { it.id }
    return pending.ids.filter { it in requestIds }
}

/** 以通知稳定 UUID 作为 UIMessage.id，覆盖“节点已落库、队列未确认”的崩溃窗口。 */
internal fun Conversation.withMissingSubAgentFailureNotices(
    pending: SubAgentFailureNoticeBatch,
    title: String,
    framing: String,
): Conversation {
    val existingIds = messageNodes.flatMapTo(HashSet()) { node -> node.messages.map { it.id } }
    val missing = pending.notices.filterNot { Uuid.parse(it.id) in existingIds }
    if (missing.isEmpty()) return this
    val nodes = missing.map { notice ->
        UIMessage(
            id = Uuid.parse(notice.id),
            role = MessageRole.USER,
            parts = listOf(
                UIMessagePart.Notice(
                    title = title,
                    text = framing + "\n" + notice.text,
                    id = Uuid.parse(notice.id),
                )
            ),
        ).toMessageNode()
    }
    return copy(messageNodes = messageNodes + nodes)
}

/** 测试 seam：只有 flush 成功才确认队列；flush 抛错时通知仍可重放。 */
internal suspend fun persistSubAgentFailureNotices(
    session: ConversationSession,
    store: SubAgentResultStore,
    pending: SubAgentFailureNoticeBatch,
    title: String,
    framing: String,
) {
    if (pending.isEmpty) return
    session.update { it.withMissingSubAgentFailureNotices(pending, title, framing) }
    session.flush()
    store.commitFailureNotices(session.id, pending)
}

/** Scheduling suppresses another auto-turn, but is NOT evidence of request inclusion.
 * Only request-bound IDs may be closed at settlement. Omitted IDs remain in the store;
 * natural requests can still acknowledge them, regardless of auto-turn suppression.
 */
internal class SubAgentWakeLedger {
    private val reserved = mutableMapOf<Uuid, MutableSet<Uuid>>()
    private val bound = mutableMapOf<Uuid, MutableSet<Uuid>>()

    @Synchronized fun reserve(parent: Uuid, ids: Collection<Uuid>) {
        if (ids.isNotEmpty()) reserved.getOrPut(parent) { mutableSetOf() }.addAll(ids)
    }

    @Synchronized fun release(parent: Uuid, ids: Collection<Uuid>) {
        val set = reserved[parent] ?: return
        set.removeAll(ids.toSet())
        if (set.isEmpty()) reserved.remove(parent)
    }

    @Synchronized fun eligible(parent: Uuid, pending: SubAgentWakeBatch): SubAgentWakeBatch {
        val set = reserved[parent] ?: return pending
        set.retainAll(pending.ids.toSet())
        if (set.isEmpty()) reserved.remove(parent)
        return SubAgentWakeBatch(pending.intents.filterNot { Uuid.parse(it.id) in set })
    }

    @Synchronized fun bind(parent: Uuid, ids: Collection<Uuid>) {
        if (ids.isNotEmpty()) bound.getOrPut(parent) { mutableSetOf() }.addAll(ids)
    }

    @Synchronized fun finish(parent: Uuid): Set<Uuid> = bound.remove(parent).orEmpty()
}

internal fun matchesStopTurn(expected: Job, current: Job?): Boolean =
    expected === current && expected.isActive

// In-memory only. The model can nominate a pending ticket, never mint or consume a permit.
// Closed set of native registrations. No prefix inference, executor fallback or delegated authority.
private val independentTools = setOf(
    "get_time_info", "eval_javascript", "chart_display", "recent_chats", "conversation_search", "conversation_read",
    "memory_read", "memory_list", "memory_write", "memory_str_replace", "memory_append", "memory_delete",
    "todo_read", "todo_write", "todo_update", "todo_append", "todo_edit", "use_skill", "search_web", "scrape_web",
    "workspace_read_file", "workspace_write_file", "workspace_edit_file", "workspace_apply_patch",
    "workspace_list", "workspace_glob", "workspace_grep", "workspace_repo_map", "workspace_git", "workspace_test",
    "workspace_shell", "workspace_shell_output", "workspace_shell_kill",
)

internal fun independentAuto(name: String, auto: Boolean, fallback: Boolean) =
    auto && !fallback && name in independentTools

internal class ModelPause(val run: Uuid, val job: Job) {
    @Volatile var saved: Conversation? = null
    @Volatile var scope: ToolScope? = null
}

internal class ModelReview(val shown: Conversation, val choice: ModelProposal, val settings: Settings,
    val paused: ToolScope? = null)

private fun Assistant.executionView() = copy(avatar = me.rerere.rikkahub.data.model.Avatar.Dummy, useAssistantAvatar = false,
    tags = emptyList(), background = null, backgroundOpacity = 1f, backgroundBlur = 0f,
    useGradientBackground = false, enableNotification = false)

internal fun approvalSettingsFailure(base: Settings, live: Settings, assistant: Assistant, name: String,
    auto: Boolean = false, fallback: Boolean = false, bound: Conversation? = null): String? {
    val independent = independentAuto(name, auto, fallback)
    val owner = base.assistants.singleOrNull { it.id == assistant.id } ?: return "助手身份失效"
    val current = live.assistants.singleOrNull { it.id == assistant.id } ?: return "助手身份失效"
    // Only known local tools / request assembly use the pinned defaults. Dispatch and unknown
    // operations can consult other assistants and global defaults. Keep those comparisons strict.
    val cfg = bound?.config
    val pinned = !fallback && (name in independentTools || name == "<provider-request>") && bound != null && cfg != null &&
        bound.assistantId == owner.id && cfg.chatModelId != null && cfg.modelRoute != null &&
        cfg.modelRoute == base.modelRouteFor(cfg.chatModelId) && cfg.modelRoute == live.modelRouteFor(cfg.chatModelId)
    var effective = if (independent) current.copy(mcpServers = owner.mcpServers) else current
    if (pinned) effective = effective.copy(chatModelId = owner.chatModelId, reasoningLevel = owner.reasoningLevel,
        enableWebSearch = owner.enableWebSearch, modeInjectionIds = owner.modeInjectionIds, lorebookIds = owner.lorebookIds)
    if (effective.executionView() != owner.executionView()) return "助手权限变化"
    if (name in setOf("dispatch_sub_agent", "await_sub_agent", "request_child_review", "<provider-request>") &&
        live.assistants != base.assistants) {
        fun candidates(settings: Settings) = me.rerere.rikkahub.data.ai.subagent.dispatchableSubAgents(owner, settings.assistants)
            .map { it.executionView() }
        val targets = candidates(base)
        if (targets != candidates(live) || targets.any { target ->
                live.assistants.count { it.id == target.id } != 1 || base.assistants.count { it.id == target.id } != 1
            }) return "派发权限变化"
    }
    if (!independent) for (id in assistant.mcpServers + owner.mcpServers) {
        val server = base.mcpServers.singleOrNull { it.id == id } ?: return "MCP 配置失效"
        if (live.mcpServers.singleOrNull { it.id == id } != server) return "MCP 权限变化"
    }
    val display = base.displaySetting
    // selectAssistant changes the foreground default only. The owner above must still be unique.
    if (!pinned && live.chatModelId != base.chatModelId) return "模型或路由变化"
    if (pinned) {
        val chat = checkNotNull(bound)
        val active = base.getAssistantOf(chat)
        val latest = live.getAssistantOf(chat)
        if (base.activeModesFor(active) != live.activeModesFor(latest) ||
            base.activeBooksFor(active) != live.activeBooksFor(latest)) return "模式或世界书变化"
        val model = base.getChatModelOf(chat) ?: return "模型失效"
        if (shouldUseExternalWebSearch(active, model) &&
            (base.activeSearchOptions() != live.activeSearchOptions() || base.searchCommonOptions != live.searchCommonOptions))
            return "搜索服务变化"
    }
    val normalized = live.copy(assistantId = base.assistantId, assistants = base.assistants, mcpServers = base.mcpServers,
        themeId = base.themeId, dynamicColor = base.dynamicColor,
        customThemes = base.customThemes, palette = base.palette, favoriteModels = base.favoriteModels,
        providerGroups = base.providerGroups, providerGroupAssignments = base.providerGroupAssignments,
        assistantTags = base.assistantTags,
        displaySetting = display.copy(userNickname = live.displaySetting.userNickname,
            userAvatar = live.displaySetting.userAvatar))
    // Unknown future settings stay in the residual guard; never derive approval from a UI digest.
    val residual = if (!pinned) normalized else normalized.copy(chatModelId = base.chatModelId,
        modeInjections = base.modeInjections, lorebooks = base.lorebooks, searchServices = base.searchServices,
        searchCommonOptions = base.searchCommonOptions, enabledSearchServiceIds = base.enabledSearchServiceIds,
        searchServiceSelected = base.searchServiceSelected)
    return if (residual == base) null else "配置变化"
}

internal fun Conversation.sameExecutionContext(other: Conversation, independent: Boolean = false,
    toolAdmission: Boolean = false) =
    id == other.id && assistantId == other.assistantId && parentConversationId == other.parentConversationId &&
        subAgentTask == other.subAgentTask && folderId == other.folderId &&
        (if (toolAdmission) config.executionConfig(independent) == other.config.executionConfig(independent) &&
            config?.workspaceIds?.toList() == other.config?.workspaceIds?.toList()
        else config == other.config) &&
        customSystemPrompt == other.customSystemPrompt && modeInjectionIds == other.modeInjectionIds &&
        lorebookIds == other.lorebookIds && workspaceCwd == other.workspaceCwd && workspaceCwds == other.workspaceCwds &&
        (if (toolAdmission) executionAnchor() == other.executionAnchor()
        else messageNodes.lastOrNull { it.currentMessage.role == MessageRole.USER }?.currentMessage?.id ==
            other.messageNodes.lastOrNull { it.currentMessage.role == MessageRole.USER }?.currentMessage?.id)

internal fun nativeApprovalLive(start: Long, now: Long) = start >= 0 && now >= start && now - start < 600_000L

internal fun UIMessagePart.Tool.sameOperation(other: UIMessagePart.Tool) = toolCallId == other.toolCallId &&
    toolName == other.toolName && input == other.input && !other.isExecuted

internal class NativeTicket(
    val chat: Uuid, val parent: Uuid?, val node: Uuid, val reply: Uuid,
    val task: String?, val assistant: Assistant, val limit: Set<String>?,
    val cwd: Map<String, String>, val scope: ToolScope,
    val call: UIMessagePart.Tool,
) {
    val id = Uuid.random()
    private val created = android.os.SystemClock.elapsedRealtime()
    fun live() = nativeApprovalLive(created, android.os.SystemClock.elapsedRealtime())
    fun sameCall(other: UIMessagePart.Tool) = call.sameOperation(other)
    fun matches(c: Conversation, state: ToolApprovalState = ToolApprovalState.Pending): Boolean {
        val last = c.messageNodes.lastOrNull() ?: return false
        val current = last.currentMessage.getTools().singleOrNull { it.toolCallId == call.toolCallId } ?: return false
        return c.id == chat && c.parentConversationId == parent && c.subAgentTask == task &&
            c.config?.dispatchToolLimit == limit && c.assistantId == assistant.id && last.id == node && last.currentMessage.id == reply &&
            c.executionAnchor() == scope.userAnchor &&
            current.approvalState == state && sameCall(current)
    }
}

internal object NativeApprovals {
    private val waiting = MutableStateFlow<List<Pair<NativeTicket, Boolean>>>(emptyList())
    val requests = waiting.asStateFlow()
    private val granted = mutableMapOf<Uuid, MutableMap<String, NativeTicket>>()

    @Synchronized fun hasFolderTicket(id: Uuid) = waiting.value.any { it.first.chat == id && it.first.live() } ||
        granted[id]?.values?.any { it.live() } == true

    @Synchronized fun begin(chat: Uuid, resume: Boolean): java.util.concurrent.ConcurrentHashMap<String, NativeTicket> {
        waiting.value = waiting.value.filterNot { it.first.chat == chat || !it.first.live() }
        granted.values.forEach { it.entries.removeAll { entry -> !entry.value.live() } }
        val permits = granted.remove(chat)
        return java.util.concurrent.ConcurrentHashMap<String, NativeTicket>().apply {
            if (resume && permits != null) putAll(permits)
        }
    }

    @Synchronized fun publish(c: Conversation, turn: ChatTurnContext, ids: Set<String>) {
        val last = c.messageNodes.lastOrNull() ?: return
        val calls = last.currentMessage.getTools()
        val fresh = if (c.executionAnchor() != turn.scope.userAnchor) emptyList() else calls.filter { t -> t.isPending && t.toolName != "ask_user" && t.toolCallId in ids &&
            t.toolCallId.isNotBlank() && calls.count { it.toolCallId == t.toolCallId } == 1 &&
            turn.tools.count { it.name == t.toolName } == 1 }.map {
            NativeTicket(c.id, c.parentConversationId, last.id, last.currentMessage.id, c.subAgentTask,
                turn.assistant, c.config?.dispatchToolLimit, turn.workspaceCwds.toMap(), turn.scope, it) to false
        }
        waiting.value = waiting.value.filterNot { it.first.chat == c.id } + fresh
    }

    @Synchronized fun review(parent: Uuid, child: String?, request: String?, tool: String?): String {
        val rows = waiting.value.filter { (t, _) -> t.parent == parent && t.chat.toString() == child && t.live() }
        if (request == null && tool == null) return rows.joinToString("\n") { (t, asked) ->
            "pending request_id=${t.id} tool=${t.call.toolName} requested=$asked"
        }.ifEmpty { "No live pending request" }
        val row = rows.singleOrNull { it.first.id.toString() == request && it.first.call.toolName == tool }
            ?: return "No matching live request"
        waiting.value = waiting.value.map { if (it == row) row.first to true else it }
        return "Pending user review only; no permission granted"
    }

    @Synchronized fun take(t: NativeTicket): Boolean {
        if (waiting.value.none { it.first === t }) return false
        waiting.value = waiting.value.filterNot { it.first === t }
        return true
    }

    @Synchronized fun revoke(ticket: NativeTicket) {
        granted[ticket.chat]?.remove(ticket.call.toolCallId, ticket)
    }

    @Synchronized fun record(c: Conversation, id: String, ticket: NativeTicket?) {
        waiting.value = waiting.value.filterNot { it.first.chat == c.id && it.first.call.toolCallId == id }
        if (ticket != null) granted.getOrPut(c.id) { mutableMapOf() }[id] = ticket
    }
}

internal fun replyEndPhase(reason: AgentFinishReason?): ReplyPhase = when (reason) {
    AgentFinishReason.Completed -> ReplyPhase.Completed
    AgentFinishReason.StepLimitReached -> ReplyPhase.Stopped
    else -> ReplyPhase.Unknown
}

internal data class FolderRequest(val owner: Uuid, val sources: Map<Uuid, Uuid?>, val target: Uuid?,
    val create: String? = null, val draft: Boolean = false) {
    val changes = sources.filterValues { create != null || it != target }
}

internal data class FolderScope(val overridden: Boolean, val primary: Uuid?, val workspaces: List<WorkspaceEntity>)
internal data class FolderChange(val id: Uuid, val source: Folder?, val draft: Boolean,
    val before: FolderScope, val after: FolderScope, val cwd: String? = null, val cwds: Map<String, String> = emptyMap())
internal data class FolderPlan(val request: FolderRequest, val target: Folder?, val name: String?, val rows: List<FolderChange>) {
    val affected get() = rows.count { it.before != it.after }
    val skipped get() = request.sources.size - rows.size
}

internal fun Conversation.folderSafe() = parentConversationId == null && subAgentTask == null && subAgentState == null &&
    config?.liveGuidanceEntries().isNullOrEmpty() && !isAwaitingToolApproval && messageNodes.none { node ->
        node.messages.any { message -> message.getTools().any { !it.isExecuted } }
    }

internal fun ConversationSession.folderIdle() = movingFolder && generationSlotReserved && getJob() == null &&
    generationRunId == null && activity.value == null && submittingMessage == null && processingStatus.value == null &&
    inbox.state.value.let { it.items.isEmpty() && it.guidances.isEmpty() }
