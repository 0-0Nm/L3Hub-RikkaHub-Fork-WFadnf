package me.rerere.rikkahub.ui.pages.chat

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import me.rerere.ai.provider.Model
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.isEmptyInputMessage
import me.rerere.rikkahub.BuildConfig
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.ChatRequestPreview
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Avatar
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.modelRouteFor
import me.rerere.rikkahub.service.ModelReview
import me.rerere.rikkahub.ui.hooks.ComposerSendSnapshot
import me.rerere.rikkahub.data.model.Folder
import me.rerere.rikkahub.data.model.Guidance
import me.rerere.rikkahub.data.model.GuidanceMode
import me.rerere.rikkahub.data.model.LiveGuidanceActionTarget
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.model.NodeFavoriteTarget
import me.rerere.rikkahub.data.model.TodoItem
import me.rerere.rikkahub.data.model.WorkspaceBinding
import me.rerere.rikkahub.data.model.getAssistantOf
import me.rerere.rikkahub.data.model.getChatModelOf
import me.rerere.rikkahub.data.model.withWorkspaceBinding
import me.rerere.rikkahub.data.repository.FavoriteRepository
import me.rerere.rikkahub.data.repository.FolderRepository
import me.rerere.rikkahub.service.BackgroundShellManager
import me.rerere.rikkahub.service.BackgroundShellTask
import me.rerere.rikkahub.service.ChatError
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.service.SessionActivity
import me.rerere.rikkahub.ui.hooks.writeStringPreference
import me.rerere.rikkahub.ui.hooks.ChatInputState
import me.rerere.rikkahub.utils.UiState
import me.rerere.rikkahub.utils.UpdateChecker
import me.rerere.rikkahub.web.ApiException
import java.util.Locale
import kotlin.uuid.Uuid

private const val TAG = "ChatVM"

class ChatVM(
    id: String,
    private val context: Application,
    private val settingsStore: SettingsStore,
    private val chatService: ChatService,
    val updateChecker: UpdateChecker,
    private val filesManager: FilesManager,
    private val favoriteRepository: FavoriteRepository,
    private val folderRepository: FolderRepository,
    private val backgroundShellManager: BackgroundShellManager,
) : ViewModel() {
    private val _conversationId: Uuid = Uuid.parse(id)
    internal val taskTreeMemory = TaskTreeMemory(_conversationId)
    val conversation: StateFlow<Conversation> = chatService.getConversationFlow(_conversationId)
    var chatListInitialized by mutableStateOf(false) // 聊天列表是否已经滚动到底部

    // 聊天输入状态 - 保存在 ViewModel 中避免 TransactionTooLargeException
    private val draftHandle = me.rerere.rikkahub.data.chat.ComposerDrafts.open(context, _conversationId)
    val inputState = ChatInputState { me.rerere.rikkahub.data.chat.ComposerDrafts.prefs(context).getString(_conversationId.toString(), null) }.apply {
        draftHandle.initial?.let { setMessageText(it) }
    }
    private var externalHandled = false
    internal fun acceptExternalInput(): Boolean {
        if (externalHandled) return false
        externalHandled = true
        return true
    }
    internal suspend fun prepareNewChat(owner: Uuid) {
        if (conversation.value.assistantId == owner) settingsStore.selectAssistant(owner)
    }

    internal fun saveComposer() {
        if (inputState.isEditing()) return
        val value = inputState.textContent.text.toString()
        if (draftHandle.save(value) && value.isNotBlank()) chatService.retainDraftEntry(_conversationId)
    }

    // Shared by portrait and landscape hosts; this VM is scoped to one conversation.
    var liveGuidanceDraft by mutableStateOf("")
        private set

    private var liveGuidanceDraftRevision = 0L

    fun updateLiveGuidanceDraft(value: String) {
        if (value != liveGuidanceDraft) liveGuidanceDraftRevision++
        liveGuidanceDraft = value
    }

    val voiceSession = VoiceSessionController(viewModelScope, context::getString) {
        chatService.enqueueVoiceMessage(_conversationId, it)
    }

    // 异步任务 (从ChatService获取，响应式)
    val conversationJob: StateFlow<Job?> =
        chatService
            .getGenerationJobStateFlow(_conversationId)
            .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val sessionActivity: StateFlow<SessionActivity?> =
        chatService
            .getActivityFlow(_conversationId)
            .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val processingStatus: StateFlow<String?> =
        chatService
            .getProcessingStatusFlow(_conversationId)

    val conversationJobs = chatService
        .getConversationJobs()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    init {
        // 添加对话引用
        chatService.addConversationReference(_conversationId)

        // 初始化对话
        viewModelScope.launch {
            chatService.initializeConversation(_conversationId)
            if (draftHandle.initial != null) chatService.retainDraftEntry(_conversationId)
        }

        // 记住对话ID, 方便下次启动恢复
        context.writeStringPreference("lastConversationId", _conversationId.toString())
    }

    override fun onCleared() {
        saveComposer()
        draftHandle.close()
        voiceSession.stop()
        super.onCleared()
        // 移除对话引用
        chatService.removeConversationReference(_conversationId)
    }

    // Read-only page projection: wallpaper and drawer follow the same owner as the body.
    // updateSettings still operates on the real store, never on this copy.
    val settings: StateFlow<Settings> = combine(
        settingsStore.settingsFlow,
        conversation.map { it.assistantId }.distinctUntilChanged(),
    ) { stored, owner -> stored.forChatOwner(owner) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, settingsStore.settingsFlow.value.forChatOwner(conversation.value.assistantId))

    // 流式输出时会话每个 chunk 都在变，助手和模型只取决于下面这几个字段
    private val configuredConversation = conversation.distinctUntilChanged { old, new ->
        old.assistantId == new.assistantId && old.config == new.config &&
            old.modeInjectionIds == new.modeInjectionIds && old.lorebookIds == new.lorebookIds
    }

    // 会话所在文件夹绑定的工作区。文件夹是分组的单位：换绑、移进移出都要立刻反映到界面上。
    // 子代理会话自己没有分组，跟父会话走，父链要现查一次（这里不像普通会话那样有现成的 Flow 可跟）
    val folderWorkspaceBinding: StateFlow<WorkspaceBinding> = conversation
        .map { if (it.config?.relayIsolated == true) null to null else it.folderId to it.parentConversationId }
        .distinctUntilChanged()
        .flatMapLatest { (folderId, parentId) ->
            if (parentId == null) {
                folderRepository.observeWorkspaceBinding(folderId)
            } else {
                flow { emit(folderRepository.workspaceBindingOf(folderId, parentId)) }
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, WorkspaceBinding.None)

    // 会话视角下的助手：会话开始后，模型、思考级别、搜索等以会话上固定的配置为准；
    // 文件夹绑了工作区时，那一组盖在会话自己的绑定上面
    val assistant: StateFlow<Assistant> = combine(
        settings,
        configuredConversation,
        folderWorkspaceBinding,
    ) { settings, conversation, binding ->
        settings.getAssistantOf(conversation).withWorkspaceBinding(binding)
    }.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        settings.value.getAssistantOf(conversation.value),
    )

    // 当前模型
    val currentChatModel: StateFlow<Model?> = combine(settings, configuredConversation) { settings, conversation ->
        settings.getChatModelOf(conversation)
    }.stateIn(viewModelScope, SharingStarted.Lazily, settings.value.getChatModelOf(conversation.value))

    // 错误状态
    val errors: StateFlow<List<ChatError>> = chatService.errors

    fun dismissError(id: Uuid) = chatService.dismissError(id)

    fun clearAllErrors() = chatService.clearAllErrors()

    val messageQueue = chatService.getInboxFlow(_conversationId)

    fun removeQueuedMessage(id: Uuid) = chatService.removeInboxItem(_conversationId, id)

    fun beginEditQueuedMessage(id: Uuid) = chatService.beginEditQueuedMessage(_conversationId, id)

    fun finishEditQueuedMessage(id: Uuid, parts: List<UIMessagePart>?) =
        chatService.finishEditQueuedMessage(_conversationId, id, parts)

    fun resumeMessageQueue() = chatService.resumeInbox(_conversationId)

    // 这个会话启动的后台命令，按启动时间排序
    val backgroundTasks: StateFlow<List<BackgroundShellTask>> = backgroundShellManager.tasks
        .map { tasks -> tasks.values.filter { it.conversationId == _conversationId }.sortedBy { it.startedAt } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    suspend fun stopBackgroundTask(id: String) = backgroundShellManager.stop(id)

    /**
     * 清单的手动编辑入口：用户在任务卡片上点完成、加一条、取消一条时走这里。
     * 和 todo_write 共用 ChatService.updateTodos 这一个写入口，内存和库里只有一份真值。
     */
    internal suspend fun restorePlan(key: String, expected: List<TodoItem>, items: List<TodoItem>) =
        chatService.restorePlan(_conversationId, key, expected, items)

    internal suspend fun verifyRelayPrior(prior: Uuid, current: Uuid): Boolean =
        current == _conversationId && chatService.findRelay(prior, current) == current

    internal suspend fun findRelay(id: Uuid) = chatService.readRelay(_conversationId, id)

    internal suspend fun createRelay(source: Conversation, body: String, plan: me.rerere.rikkahub.data.model.RelayPlan, title: String,
        expected: me.rerere.rikkahub.data.model.RelaySelection): Uuid {
        require(source.id == _conversationId)
        saveComposer()
        return chatService.createRelay(source, body, plan, title, expected)
    }

    internal suspend fun receivePlan(items: List<TodoItem>) = chatService.receivePlan(_conversationId, items)

    fun updateTodos(todos: List<TodoItem>) {
        // keepOwner：手改的清单不属于任何一条消息，别把归属挪到最新节点上，
        // 否则重新生成那条消息会连清单一起清掉
        val expected = conversation.value.todos
        viewModelScope.launch {
            try {
                val fits = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    me.rerere.rikkahub.data.model.PortablePlan.fits(todos)
                }
                require(fits) { "清单超过 512 KiB，请拆分后重试。" }
                chatService.updateTodos(_conversationId, todos, keepOwner = true, expectedTodos = expected)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                chatService.addError(error = e, conversationId = _conversationId,
                    title = context.getString(R.string.error_title_operation))
            }
        }
    }

    // 生成完成
    val generationDoneFlow: SharedFlow<Uuid> = chatService.generationDoneFlow

    // MCP管理器
    val mcpManager = chatService.mcpManager

    // 更新设置
    fun updateSettings(fn: (Settings) -> Settings): Job {
        return viewModelScope.launch {
            var oldSettings: Settings? = null
            var newSettings: Settings? = null
            settingsStore.update { old ->
                fn(old).also { new ->
                    oldSettings = old
                    newSettings = new
                }
            }
            // 检查用户头像是否有变化，如果有则删除旧头像
            checkUserAvatarDelete(oldSettings ?: return@launch, newSettings ?: return@launch)
        }
    }

    // 检查用户头像删除
    private fun checkUserAvatarDelete(oldSettings: Settings, newSettings: Settings) {
        val oldAvatar = oldSettings.displaySetting.userAvatar
        val newAvatar = newSettings.displaySetting.userAvatar

        if (oldAvatar is Avatar.Image && oldAvatar != newAvatar) {
            filesManager.deleteChatFiles(listOf(oldAvatar.url.toUri()))
        }
    }

    // 聊天页对助手的修改：新会话直接改助手，会话开始后只改当前会话
    fun updateAssistant(assistant: Assistant) {
        viewModelScope.launch {
            chatService.updateChatAssistant(_conversationId) { assistant }
        }
    }

    // 会话所在助手的文件夹，顶栏胶囊的选单用。文件夹属于助手，子代理会话或从别的助手打开的会话
    // 不能拿抽屉里当前助手的清单
    val folders: StateFlow<List<Folder>> = conversation
        .map { it.assistantId }
        .distinctUntilChanged()
        .flatMapLatest { assistantId -> folderRepository.getFoldersOfAssistant(assistantId) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    internal suspend fun folderMove(request: me.rerere.rikkahub.service.FolderRequest,
        confirmed: me.rerere.rikkahub.service.FolderPlan?) = chatService.folderMove(request, confirmed)

    // Selection is page-local until an explicit send or a safe text continuation.
    internal var pendingModel by mutableStateOf<Model?>(null)
        private set
    internal var modelDialog by mutableStateOf<Pair<ModelReview, ComposerSendSnapshot?>?>(null)
        private set
    private var switching = false

    fun setChatModel(model: Model) {
        if (switching || modelDialog != null) return
        pendingModel = null
        val live = settingsStore.settingsFlow.value
        if (live.modelRouteFor(model.id) == null || live.providers.flatMap { it.models }.singleOrNull { it.id == model.id } != model) {
            chatService.addError(IllegalStateException("无法唯一核实模型与提供商，未切换"), _conversationId)
            return
        }
        val review = chatService.modelReview(conversation.value, model.id) ?: return
        switching = true
        viewModelScope.launch {
            try {
                val ready = chatService.pauseForModel(review)
                if (ready.paused == null) pendingModel = model else modelDialog = ready to null
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                chatService.addError(IllegalStateException("未找到可安全续接的流式正文，或任务、工具审批及权限有变化。未切换，请核对现有进度。"), _conversationId)
            } finally { switching = false }
        }
    }

    internal fun reviewConfiguration() {
        if (switching || modelDialog != null) return
        val chat = conversation.value
        val review = chatService.modelReview(chat, pendingModel?.id) ?: run {
            chatService.addError(IllegalStateException("请核实助手和提供商，重新选择模型或刷新配置"), _conversationId)
            return
        }
        switching = true
        viewModelScope.launch {
            try {
                modelDialog = chatService.pauseForModel(review) to null
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) {
                chatService.addError(IllegalStateException("未找到安全正文边界，或权限与任务已变化。请核对现有输出，不会自动重发。"), _conversationId)
            } finally { switching = false }
        }
    }

    internal fun reviewSend(snapshot: ComposerSendSnapshot): Boolean {
        if (switching || modelDialog != null || snapshot.conversationId != _conversationId) return true
        val chat = conversation.value
        val settings = settingsStore.settingsFlow.value
        val target = pendingModel?.id ?: settings.getChatModelOf(chat)?.id
        if (settings.modelRouteFor(target) == null || settings.assistants.count { it.id == chat.assistantId } != 1) {
            chatService.addError(IllegalStateException("模型、提供商或助手身份不可核实，未发送。请重新选择。"), _conversationId)
            return true
        }
        val review = chatService.modelReview(chat, target) ?: run {
            pendingModel = null
            return false
        }
        modelDialog = review to snapshot
        return true
    }

    internal fun dismissSwitch() {
        modelDialog = null
        pendingModel = null
    }

    internal suspend fun confirmSwitch(shown: ModelReview, active: () -> Boolean): Boolean {
        val dialog = modelDialog ?: return false
        if (switching || dialog.first !== shown) return false
        switching = true
        dismissSwitch()
        return try {
            chatService.acceptModel(shown, dialog.second?.parts, active)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { false }
        finally { switching = false }
    }

    // 切换搜索方式
    fun updateSearch(enableWebSearch: Boolean, builtInSearch: Boolean) {
        viewModelScope.launch {
            chatService.updateChatSearch(_conversationId, enableWebSearch, builtInSearch)
        }
    }

    // Update checker
    val updateState = settingsStore.settingsFlow
        .map { settings ->
            BuildConfig.UPDATE_CHECK_ENABLED &&
                !BuildConfig.IS_PLAY_STORE &&
                !settings.init &&
                settings.displaySetting.updateCheckDisabledUntilEpochMillis <= System.currentTimeMillis()
        }
        .distinctUntilChanged()
        .flatMapLatest { enabled ->
            if (enabled) updateChecker.updateState else flowOf(UiState.Loading)
        }
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(stopTimeoutMillis = 5_000),
            UiState.Loading,
        )

    /**
     * 处理消息发送
     *
     * @param content 消息内容
     * @param answer 是否触发消息生成，如果为false，则仅添加消息到消息列表中
     * @return 是否已被受理；false 时调用方应把内容留在输入框里（关闭消息队列后正在压缩上下文、
     * 或者队列暂停还压着旧消息时会拒绝，不再退化成排队）
     */
    internal fun endReviewedBatch(shown: me.rerere.rikkahub.data.model.Conversation, parts: List<UIMessagePart>) =
        shown.id == _conversationId && chatService.endReviewedBatch(shown, parts, conversation)

    fun handleMessageSend(
        content: List<UIMessagePart>,
        answer: Boolean = true,
        interject: Boolean = false,
    ): Boolean {
        if (content.isEmptyInputMessage()) return false

        if (switching || modelDialog != null || pendingModel != null) return false
        return chatService.sendMessage(_conversationId, content, answer, interject)
    }

    /** Explicit next-message choice, independent of the ordinary queue setting; never interjects. */
    fun sendAfterCurrent(conversationId: Uuid, content: List<UIMessagePart>): Boolean {
        if (conversationId != _conversationId || content.isEmptyInputMessage()) return false
        return try {
            chatService.sendAfterCurrent(conversationId, content)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    /** Both composer modes share the noninterrupting service path; temporary is the default. */
    fun submitComposerLiveGuidance(
        conversationId: Uuid,
        content: String,
        persistent: Boolean = false,
        onResult: (Boolean) -> Unit,
    ) {
        if (conversationId != _conversationId || content.isBlank()) {
            onResult(false)
            return
        }
        viewModelScope.launch {
            val accepted = try {
                chatService.addLiveGuidance(conversationId, content, persistent)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // No success callback on persistence/service failure; retain the complete draft.
                false
            }
            onResult(accepted)
        }
    }

    fun submitLiveGuidance(text: String, onAccepted: () -> Unit) {
        val revision = liveGuidanceDraftRevision
        submitComposerLiveGuidance(_conversationId, text) { accepted ->
            // VM-owned revision also guards edits that return to the original characters.
            if (accepted && revision == liveGuidanceDraftRevision && liveGuidanceDraft == text) {
                onAccepted()
            }
        }
    }

    fun setLiveGuidancePersistence(id: Uuid, persistent: Boolean) {
        viewModelScope.launch {
            chatService.setLiveGuidancePersistence(_conversationId, id, persistent)
        }
    }

    var liveGuidanceActionIds by mutableStateOf<Set<Uuid>>(emptySet())
        private set

    internal val liveGuidanceClaims = chatService.getLiveGuidanceClaims(_conversationId)

    fun cancelLiveGuidance(target: LiveGuidanceActionTarget) = performLiveGuidanceAction(target.id) { conversationId ->
        chatService.cancelLiveGuidance(conversationId, target)
    }

    fun armLiveGuidanceForNextMessage(target: LiveGuidanceActionTarget) = performLiveGuidanceAction(target.id) { conversationId ->
        chatService.armLiveGuidanceForNextMessage(conversationId, target)
    }

    /** ID-scoped, service-owned mutation. Never remove/reorder rows optimistically or touch inbox. */
    private fun performLiveGuidanceAction(id: Uuid, action: suspend (Uuid) -> Boolean) {
        if (id in liveGuidanceActionIds) return
        val conversationId = _conversationId
        // Before launch: a release followed by a click/accessibility action cannot double-submit.
        liveGuidanceActionIds = liveGuidanceActionIds + id
        viewModelScope.launch {
            try {
                if (!action(conversationId)) {
                    chatService.addError(
                        error = IllegalStateException(context.getString(R.string.chat_page_guidance_action_rejected)),
                        conversationId = conversationId,
                        title = context.getString(R.string.error_title_operation),
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                chatService.addError(
                    error = error,
                    conversationId = conversationId,
                    title = context.getString(R.string.error_title_operation),
                )
            } finally {
                liveGuidanceActionIds = liveGuidanceActionIds - id
            }
        }
    }

    fun retryLiveGuidance() {
        viewModelScope.launch {
            chatService.retryLiveGuidance(_conversationId)
        }
    }

    /** 加入一条引导；预设用多轮，手输的用单轮，卡片上还能再切 */
    fun addGuidance(title: String, content: String, mode: GuidanceMode) {
        chatService.addGuidance(
            conversationId = _conversationId,
            content = content,
            title = title,
            mode = mode,
        )
    }

    fun toggleGuidanceMode(guidance: Guidance) {
        chatService.setGuidanceMode(
            conversationId = _conversationId,
            guidanceId = guidance.id,
            mode = if (guidance.mode == GuidanceMode.SINGLE) GuidanceMode.REPEAT else GuidanceMode.SINGLE,
        )
    }

    fun removeGuidance(guidance: Guidance) {
        chatService.removeGuidance(_conversationId, guidance.id)
    }

    fun handleMessageEdit(parts: List<UIMessagePart>, messageId: Uuid) {
        if (parts.isEmptyInputMessage()) return

        viewModelScope.launch {
            chatService.editMessage(_conversationId, messageId, parts)
        }
    }

    fun handleCompressContext(additionalPrompt: String, keepRecentMessages: Int): Job {
        return viewModelScope.launch {
            chatService.compressConversation(_conversationId, additionalPrompt, keepRecentMessages).onFailure {
                chatService.addError(it, title = context.getString(R.string.error_title_compress_conversation))
            }
        }
    }

    suspend fun forkMessage(message: UIMessage, copyCurrentTodos: Boolean): Conversation {
        return chatService.forkConversationAtMessage(_conversationId, message.id, copyCurrentTodos)
    }

    fun deleteMessage(message: UIMessage) {
        viewModelScope.launch {
            chatService.deleteMessage(_conversationId, message)
        }
    }

    fun showDeleteBlockedWhileGeneratingError() {
        chatService.addError(
            error = IllegalStateException(context.getString(R.string.chat_page_stop_generating_to_delete)),
            conversationId = _conversationId,
            title = context.getString(R.string.error_title_operation)
        )
    }

    fun regenerateAtMessage(message: UIMessage) {
        chatService.regenerateAtMessage(_conversationId, message.id)
    }

    internal suspend fun nativeReviewFailure(ticket: me.rerere.rikkahub.service.NativeTicket) =
        chatService.nativeReviewFailure(_conversationId, ticket)

    internal fun decideNative(ticket: me.rerere.rikkahub.service.NativeTicket, allow: Boolean) =
        chatService.decideNative(_conversationId, ticket, allow)

    fun handleToolApproval(
        toolCallId: String,
        approved: Boolean,
        reason: String = ""
    ) {
        chatService.handleToolApproval(_conversationId, toolCallId, approved, reason)
    }

    fun handleToolAnswer(
        toolCallId: String,
        answer: String,
    ) {
        chatService.handleToolApproval(_conversationId, toolCallId, approved = true, answer = answer)
    }

    fun stopGeneration(expectedJob: Job? = null) {
        viewModelScope.launch {
            chatService.stopGeneration(_conversationId, expectedJob)
        }
    }

    fun updateTitle(title: String) {
        viewModelScope.launch {
            chatService.updateTitle(_conversationId, title)
        }
    }

    fun updateTitle(conversationId: Uuid, title: String) {
        viewModelScope.launch {
            chatService.updateTitle(conversationId, title)
        }
    }

    fun deleteConversation(conversation: Conversation): Job =
        viewModelScope.launch {
            chatService.deleteConversation(conversation.id)
        }

    fun updatePinnedStatus(conversation: Conversation) {
        viewModelScope.launch {
            chatService.toggleConversationPinned(conversation.id)
        }
    }

    fun moveConversationToAssistant(conversation: Conversation, targetAssistantId: Uuid) {
        viewModelScope.launch {
            chatService.moveConversationToAssistant(conversation.id, targetAssistantId)
        }
    }

    fun translateMessage(message: UIMessage, targetLanguage: Locale) {
        chatService.translateMessage(_conversationId, message, targetLanguage)
    }

    fun generateTitle(conversation: Conversation, force: Boolean = false) {
        viewModelScope.launch {
            chatService.generateTitle(conversation.id, force)
        }
    }

    fun clearTranslationField(messageId: Uuid) {
        viewModelScope.launch {
            chatService.clearTranslationField(_conversationId, messageId)
        }
    }

    fun selectMessageNode(nodeId: Uuid, selectIndex: Int) {
        viewModelScope.launch {
            try {
                chatService.selectMessageNode(_conversationId, nodeId, selectIndex)
            } catch (e: ApiException) {
                // 界面上的分支已经过时（比如刚被清理掉），切换不了就算了
                Log.w(TAG, "selectMessageNode: ${e.message}")
            }
        }
    }

    fun updateConversationSystemPrompt(systemPrompt: String?) {
        viewModelScope.launch {
            chatService.updateConversationSystemPrompt(_conversationId, systemPrompt)
        }
    }

    /** 会话详情打开时读一次模型视角的请求快照；工具和 MCP 列表可能要等一会儿，由 ChatService 放到 IO 线程 */
    suspend fun buildRequestPreview(): ChatRequestPreview =
        chatService.buildRequestPreview(_conversationId)

    fun updateWorkspaceCwd(workspaceId: Uuid, workspaceCwd: String?) {
        viewModelScope.launch {
            chatService.updateWorkspaceCwd(_conversationId, workspaceId, workspaceCwd)
        }
    }

    fun toggleMessageFavorite(node: MessageNode) {
        viewModelScope.launch {
            val currentlyFavorited = favoriteRepository.isNodeFavorited(_conversationId, node.id)
            if (currentlyFavorited) {
                favoriteRepository.removeNodeFavorite(_conversationId, node.id)
            } else {
                favoriteRepository.addNodeFavorite(
                    NodeFavoriteTarget(
                        conversationId = _conversationId,
                        conversationTitle = conversation.value.title,
                        nodeId = node.id,
                        node = node
                    )
                )
            }

            chatService.setNodeFavorite(_conversationId, node.id, favorite = !currentlyFavorited)
        }
    }

}

internal fun Settings.forChatOwner(owner: Uuid): Settings =
    if (assistantId == owner || assistants.none { it.id == owner }) this else copy(assistantId = owner)
