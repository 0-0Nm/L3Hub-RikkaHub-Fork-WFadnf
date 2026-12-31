package me.rerere.rikkahub.data.ai.subagent

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.bindConfig
import me.rerere.rikkahub.data.model.seedRequest
import me.rerere.rikkahub.data.model.narrowDispatchTools
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.service.ChatService
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

const val SUB_AGENT_STATE_RUNNING = "running"
const val SUB_AGENT_STATE_COMPLETED = "completed"
const val SUB_AGENT_STATE_FAILED = "failed"
const val SUB_AGENT_STATE_STOPPED = "stopped"
const val SUB_AGENT_STATE_WAITING_APPROVAL = "waiting_approval"

private const val TAG = "SubAgentRunner"

// 主代理 → 子代理 → 孙代理，最多三代；depthOf 返回祖先数量，父会话在第 2 层起拒绝继续派发
private const val MAX_DEPTH = 2

// wait=true 时最多让父回合等多久；超时后按后台任务处理，结果照常投递
const val DEFAULT_SUB_AGENT_WAIT_SECONDS = 600
private const val MIN_WAIT_TIMEOUT_SECONDS = 30
private const val MAX_WAIT_TIMEOUT_SECONDS = 1800

/** 子代理的显示名：名字没填时用 id，回复里不会出现一对空引号 */
internal fun subAgentLabel(assistant: Assistant): String =
    assistant.name.ifBlank { assistant.id.toString() }

internal fun parallelDispatchReceipt(candidate: Assistant, child: Uuid): String =
    "Sub-agent \"${subAgentLabel(candidate)}\" is now running in parallel. Its result will be delivered back to this conversation automatically; open conversation $child to watch progress."

/**
 * 派发目标匹配：助手名（忽略大小写）或 id。
 *
 * 工具层先用它筛一遍，[SubAgentRunner] 再用它做最终解析。两边规则必须一致，
 * 否则会出现「工具说没有这个子代理，runner 其实能匹配上」这种自相矛盾的回复。
 */
internal fun Assistant.matchesSubAgentName(target: String): Boolean {
    val name = target.trim()
    if (name.isEmpty()) return false
    return this.name.equals(name, ignoreCase = true) || id.toString().equals(name, ignoreCase = true)
}

/**
 * 把任务交给一个普通助手会话，复用 ChatService 的会话、流式状态和生成生命周期。
 * 会话通过 [Conversation.parentConversationId] 挂在父会话下面，任务树据此渲染。
 *
 * 派发一律是并行的：调用立即返回。结果回传不在这里守着——子代理每跑完一轮都由
 * ChatService 把这一轮的结果送回父会话（`ChatService.reportSubAgentRound`），
 * 所以派发方只负责把子会话开起来。
 */
class SubAgentRunner(
    private val settingsStore: SettingsStore,
    private val conversationRepository: ConversationRepository,
    private val chatServiceProvider: () -> ChatService,
    private val subAgentWaits: SubAgentWaits,
    private val continuationGate: SubAgentContinuationGate,
) {
    private val dispatchLocks = mutableMapOf<Uuid, Mutex>()

    private fun lockFor(parentConversationId: Uuid): Mutex = synchronized(dispatchLocks) {
        dispatchLocks.getOrPut(parentConversationId) { Mutex() }
    }
    suspend fun dispatch(
        parentConversationId: Uuid,
        target: String,
        task: String,
        wait: Boolean = false,
        timeoutSeconds: Int = DEFAULT_SUB_AGENT_WAIT_SECONDS,
        resumeConversationId: Uuid? = null,
        allowedTools: Set<String>? = null,
    ): String {
        val service = chatServiceProvider()
        val scope = if (!wait && resumeConversationId == null) service.captureDispatch(parentConversationId) else null
        val token = scope?.let { service.parentWakeGate.grants.value[it.assistant.id] }
        return lockFor(parentConversationId).withLock {
            dispatchLocked(parentConversationId, target, task, wait, timeoutSeconds, resumeConversationId, allowedTools) { child ->
                scope?.let { service.parentWakeGate.issue(it, child, service.captureDispatch(parentConversationId) === it) }
                    ?.takeIf { it.token == token }
            }
        }
    }

    private suspend fun dispatchLocked(
        parentConversationId: Uuid,
        target: String,
        task: String,
        wait: Boolean,
        timeoutSeconds: Int,
        resumeConversationId: Uuid?,
        allowedTools: Set<String>?,
        wake: (Conversation) -> me.rerere.rikkahub.service.ParentWake?,
    ): String {
        val parent = conversationRepository.getConversationById(parentConversationId)
            ?: return "The parent conversation no longer exists, so the task cannot be dispatched."
        val settings = settingsStore.awaitLoaded()
        val dispatcher = settings.enabledDispatcher(parent.assistantId)
            ?: return "Sub-agent dispatch is not enabled for this conversation's assistant."
        val named = settings.assistants.firstOrNull { assistant ->
            assistant.isSubAgent && assistant.matchesSubAgentName(target)
        } ?: return "No sub-agent named \"$target\". Use one of the names in the available sub-agent list."

        if (named.id == dispatcher.id) {
            return "A sub-agent cannot dispatch a task to itself. Pick another sub-agent."
        }

        // 工具层的目录已经按 allowedSubAgentIds 过滤过，这里再查一次：模型可能凭历史记录直接报名字，
        // 而设置可能在派发期间被改过
        val candidates = dispatchableSubAgents(dispatcher, settings.assistants)
        val candidate = candidates.firstOrNull { assistant ->
            assistant.matchesSubAgentName(target)
        } ?: return "Sub-agent \"${subAgentLabel(named)}\" is not in the allowed sub-agent list of \"${subAgentLabel(dispatcher)}\". Available: ${candidates.joinToString { subAgentLabel(it) }}"

        val depth = depthOf(parentConversationId)
        if (depth >= MAX_DEPTH) {
            return "Sub-agent nesting is limited to three generations (main -> child -> grandchild), and this conversation is already the deepest one. Finish the task here instead of dispatching it again."
        }

        val inherited = parent.config?.dispatchToolLimit
        if (inherited != null && "dispatch_sub_agent" !in inherited) return "Dispatch outside task scope."
        if (resumeConversationId != null) {
            if (allowedTools != null) return "Cannot change a continued task's scope; start a new task."
            return resumeExistingChild(
                parent = parent,
                dispatcher = dispatcher,
                candidate = candidate,
                childConversationId = resumeConversationId,
                task = task,
                wait = wait,
                timeoutSeconds = timeoutSeconds,
            )
        }

        val limit = narrowDispatchTools(inherited, allowedTools)
        val initial = Conversation(
            assistantId = candidate.id,
            title = task.trim().lineSequence().firstOrNull()?.take(40)?.ifBlank { "Sub-agent task" }
                ?: "Sub-agent task",
            messageNodes = emptyList(),
            parentConversationId = parent.id,
            subAgentTask = task,
            subAgentState = SUB_AGENT_STATE_RUNNING,
        )
        val child = settings.seedRequest(initial.bindConfig(settings)).let { bound ->
            bound.copy(config = checkNotNull(bound.config).copy(dispatchToolLimit = limit))
        }
        // Depth lookup suspends. Recheck both the owner and the live grant before insertion.
        val owner = chatServiceProvider().activeDispatchOwner(parent.id)
        val latest = settingsStore.settingsFlow.value
        val current = latest.enabledDispatcher(dispatcher.id)
        if (owner != dispatcher.id || current == null ||
            dispatchableSubAgents(current, latest.assistants).none { it.id == candidate.id && it.matchesSubAgentName(target) }
        ) return "Sub-agent dispatch permission or target changed; no task was created."
        conversationRepository.insertConversation(child)

        val chatService = chatServiceProvider()
        val sendingOwner = chatService.activeDispatchOwner(parent.id)
        val sendingSettings = settingsStore.settingsFlow.value
        val sender = sendingSettings.enabledDispatcher(dispatcher.id)
        if (sendingOwner != dispatcher.id || sender == null ||
            dispatchableSubAgents(sender, sendingSettings.assistants).none { it.id == candidate.id }
        ) {
            markFailed(chatService, child.id)
            return "Sub-agent permission changed before launch; the task was not sent."
        }
        // 等待者要在启动子会话之前登记：子代理可能很快就跑完，先发后登记会错过这一轮
        // register 在已经有人等同一条子会话时返回 null；新会话 id 不会撞上，真撞上就按后台模式返回
        val waiter = if (wait) subAgentWaits.register(child.id) else null
        try {
            // 新会话一般不会触到上下文上限；真被拒的话子会话会停在 running、父会话永远等不到结果，
            // 所以这里按失败处理，至少任务树上能看到状态
            val accepted = chatService.startNewChild(child, wake(child), task)
            if (!accepted) {
                markFailed(chatService, child.id)
                waiter?.let { subAgentWaits.unregister(child.id, it) }
                return "Sub-agent \"${subAgentLabel(candidate)}\" could not start: the conversation refused the message."
            }
        } catch (e: CancellationException) {
            waiter?.let { subAgentWaits.unregister(child.id, it) }
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "start sub agent failed", e)
            markFailed(chatService, child.id)
            waiter?.let { subAgentWaits.unregister(child.id, it) }
            return "Sub-agent \"${subAgentLabel(candidate)}\" failed to start: ${e.message ?: e::class.simpleName}"
        }

        if (waiter == null) {
            return parallelDispatchReceipt(candidate, child.id)
        }

        val timeout = waitTimeout(timeoutSeconds)
        val result = try {
            withTimeoutOrNull(timeout) { waiter.await() }
        } catch (e: CancellationException) {
            // 父回合被掐断：等待者摘掉，让下一轮的结果走通知投递
            subAgentWaits.unregister(child.id, waiter)
            throw e
        }
        // 超时和完成撞在同一刻时 withTimeoutOrNull 会返回 null，但值已经放进等待者里
        val received = result ?: if (waiter.isCompleted && !waiter.isCancelled) waiter.await() else null
        if (received == null) {
            subAgentWaits.unregister(child.id, waiter)
            return "Sub-agent \"${subAgentLabel(candidate)}\" is still running after ${timeout.inWholeSeconds} seconds. Its result will be delivered back to this conversation when it finishes; do not wait for it again."
        }
        // 这一份的账由子代理那一侧记：有人在等，它就按「已经通过 await 回传」认领，
        // 落地的那一份留在队里当兜底；父回合在这之后被掐断时认领会撤回，照常当通知补投。
        // 这里只负责把正文交回去
        return received
    }

    private suspend fun resumeExistingChild(
        parent: Conversation,
        dispatcher: Assistant,
        candidate: Assistant,
        childConversationId: Uuid,
        task: String,
        wait: Boolean,
        timeoutSeconds: Int,
    ): String {
        if (!dispatcher.mayContinueSubAgent()) {
            return "Continuing an existing sub-agent conversation is not authorized for the parent assistant."
        }
        if (!continuationGate.isEnabled(parent.id)) {
            return "Continuing an existing sub-agent conversation is not enabled for this parent conversation."
        }
        val child = conversationRepository.getConversationById(childConversationId)
            ?: return "Sub-agent conversation $childConversationId no longer exists, so it cannot be continued."
        if (child.parentConversationId != parent.id) {
            return "Conversation $childConversationId does not belong to this parent conversation, so it cannot be continued."
        }
        parent.config?.dispatchToolLimit?.let { inherited ->
            val existing = child.config?.dispatchToolLimit
            if (existing == null || !inherited.containsAll(existing)) return "Continuation exceeds parent task scope."
        }
        if (child.assistantId != candidate.id) {
            return "Conversation $childConversationId belongs to a different sub-agent than the selected target."
        }
        when (child.subAgentState) {
            SUB_AGENT_STATE_RUNNING -> return "Sub-agent conversation $childConversationId is already running; it was not overwritten."
            SUB_AGENT_STATE_WAITING_APPROVAL -> return "Sub-agent conversation $childConversationId is waiting for approval; it was not overwritten."
            SUB_AGENT_STATE_COMPLETED, SUB_AGENT_STATE_FAILED, SUB_AGENT_STATE_STOPPED -> Unit
            else -> return "Sub-agent conversation $childConversationId is not in a resumable terminal state."
        }

        val chatService = chatServiceProvider()
        if (chatService.activeDispatchOwner(parent.id) != dispatcher.id) {
            return "The parent assistant changed; continuation denied."
        }
        var registeredWaiter: kotlinx.coroutines.CompletableDeferred<String>? = null
        try {
            val accepted = chatService.sendSubAgentContinuationIfIdle(
                parentId = parent.id,
                childId = child.id,
                assistantId = child.assistantId,
                content = listOf(UIMessagePart.Text(task)),
                isStillAllowed = {
                    val latest = settingsStore.settingsFlow.value
                    val currentDispatcher = latest.enabledDispatcher(parent.assistantId)
                    currentDispatcher != null && chatService.activeDispatchOwner(parent.id) == dispatcher.id &&
                        continuationGate.allows(parent.id, currentDispatcher) &&
                        dispatchableSubAgents(currentDispatcher, latest.assistants).any { it.id == child.assistantId }
                },
                prepareWaiter = {
                    if (wait) {
                        registeredWaiter = subAgentWaits.register(child.id)
                        registeredWaiter != null
                    } else {
                        !subAgentWaits.hasWaiter(child.id)
                    }
                },
            )
            if (!accepted) {
                registeredWaiter?.let { subAgentWaits.unregister(child.id, it) }
                return "Continuation was not accepted: the child is busy, has an older pending receipt or waiter, or permission changed. No new conversation was created."
            }
        } catch (e: CancellationException) {
            registeredWaiter?.let { subAgentWaits.unregister(child.id, it) }
            throw e
        } catch (e: Exception) {
            registeredWaiter?.let { subAgentWaits.unregister(child.id, it) }
            return "Could not continue sub-agent conversation $childConversationId. Check its state before retrying."
        }
        val waiter = registeredWaiter

        if (waiter == null) {
            return "Continued sub-agent conversation ${child.id} in the same parent; the new round has its own result receipt."
        }
        val timeout = waitTimeout(timeoutSeconds)
        val result = try {
            withTimeoutOrNull(timeout) { waiter.await() }
        } catch (e: CancellationException) {
            subAgentWaits.unregister(child.id, waiter)
            throw e
        }
        val received = result ?: if (waiter.isCompleted && !waiter.isCancelled) waiter.await() else null
        if (received != null) return received
        subAgentWaits.unregister(child.id, waiter)
        return "Sub-agent conversation ${child.id} is still running after ${timeout.inWholeSeconds} seconds; its new-round receipt will be delivered separately."
    }

    /**
     * 等一条已经派发出去的子会话，按「没有可等待对象」的几种情形依次处理：
     *
     * 1. 会话不存在（被删了）→ 直接说明；
     * 2. 已经完成、结果还排在待投递队列里 → 直接返回那一份，不再等；
     * 3. 已经完成、结果早就投递过 → 直接说明，不重复送；
     * 4. 还在跑 → 注册等待者，和 `dispatch(wait=true)` 共用同一套叫醒逻辑；
     * 5. 失败 → 直接返回失败说明。
     *
     * 先登记再查询：子代理可能正好在查询和登记之间跑完，先登记就不会漏掉那一轮。
     * 队列里那一份在这一步取走：取走就算回传（不再当通知投递）；父回合中途被掐断时
     * 会把正文退回待回传，照常补投。
     */
    suspend fun awaitResult(
        parentConversationId: Uuid,
        childConversationId: Uuid,
        timeoutSeconds: Int = DEFAULT_SUB_AGENT_WAIT_SECONDS,
    ): String {
        val chatService = chatServiceProvider()
        val child = chatService.getConversation(childConversationId)
            ?: return "Sub-agent conversation $childConversationId no longer exists, so there is nothing to wait for."
        if (child.parentConversationId != parentConversationId) {
            return "Conversation $childConversationId is not a sub-agent of this conversation, so it cannot be awaited here."
        }
        val parent = chatService.getConversation(parentConversationId)
            ?: return "The parent conversation no longer exists."
        val settings = settingsStore.awaitLoaded()
        val dispatcher = settings.enabledDispatcher(parent.assistantId)
            ?: return "Sub-agent dispatch is not enabled for this conversation's assistant."
        val name = subAgentLabel(dispatchableSubAgents(dispatcher, settings.assistants)
            .firstOrNull { it.id == child.assistantId } ?: return "The sub-agent is no longer allowed.")
        val waiter = subAgentWaits.register(childConversationId)
            ?: return "Sub-agent \"$name\" is already being awaited by another call; that call will receive the next result."
        try {
            // 登记和叫醒撞在同一刻：值已经在等待者里
            if (waiter.isCompleted) return waiter.await()
            val latest = chatService.getConversation(childConversationId)
                ?: return "Sub-agent conversation $childConversationId no longer exists, so there is nothing to wait for."
            if (latest.parentConversationId != parentConversationId) return "The child no longer belongs to this conversation."
            if (waiter.isCompleted) return waiter.await()
            val state = latest.subAgentState
            // 还在跑就先等这一轮：队列里可能压着上一轮没投递的结果，但那是旧轮次，不能当成
            // 「下一轮」返回；它会在本轮结束后照常当通知送到
            if (state != SUB_AGENT_STATE_RUNNING) {
                val pending = chatService.takePendingSubAgentResult(parentConversationId, childConversationId)
                if (pending != null) {
                    return me.rerere.rikkahub.service.earlierResult(pending)
                }
                if (waiter.isCompleted) return waiter.await()
                if (state == SUB_AGENT_STATE_FAILED) {
                    return "Sub-agent \"$name\" (conversation $childConversationId) ended without a result. Do not wait for it again."
                }
                if (state == SUB_AGENT_STATE_STOPPED) {
                    return "Sub-agent \"$name\" (conversation $childConversationId) was cancelled before producing a result. Do not wait for it again."
                }
                if (state == SUB_AGENT_STATE_WAITING_APPROVAL) {
                    return "Sub-agent \"$name\" (conversation $childConversationId) is still waiting for a tool approval; this is not a terminal failure. Do not wait for it again."
                }
                val round = latest.currentMessages.count { message ->
                    message.role == MessageRole.USER && !message.isContextCheckpoint
                }
                return "Sub-agent \"$name\" (conversation $childConversationId) already finished round $round and has no undelivered result left. Do not wait for it again."
            }
            val timeout = waitTimeout(timeoutSeconds)
            val received = withTimeoutOrNull(timeout) { waiter.await() }
            // 超时和完成撞在同一刻时 withTimeoutOrNull 会返回 null，但值已经放进等待者里
            val result = received ?: if (waiter.isCompleted && !waiter.isCancelled) waiter.await() else null
            if (result != null) return result
            return "Sub-agent \"$name\" is still running after ${timeout.inWholeSeconds} seconds. Its result will be delivered back to this conversation when it finishes; do not wait for it again."
        } finally {
            subAgentWaits.unregister(childConversationId, waiter)
        }
    }

    private fun waitTimeout(timeoutSeconds: Int): Duration =
        timeoutSeconds.coerceIn(MIN_WAIT_TIMEOUT_SECONDS, MAX_WAIT_TIMEOUT_SECONDS).seconds

    private suspend fun markFailed(chatService: ChatService, conversationId: Uuid) {
        runCatching {
            chatService.updateSubAgentState(conversationId, SUB_AGENT_STATE_FAILED)
        }.onFailure {
            Log.w(TAG, "mark sub agent failed", it)
        }
    }

    private suspend fun depthOf(conversationId: Uuid): Int {
        var current = conversationRepository.getConversationById(conversationId)
        var depth = 0
        while (depth < 32) {
            val parentId = current?.parentConversationId ?: break
            depth++
            current = conversationRepository.getConversationById(parentId)
        }
        return depth
    }
}
