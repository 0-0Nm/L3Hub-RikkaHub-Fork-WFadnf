package me.rerere.rikkahub.data.repository

import me.rerere.rikkahub.data.chat.QuestionDrafts
import android.database.sqlite.SQLiteBlobTooBigException
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.PagingSource
import androidx.paging.map
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.ai.tools.TODO_WRITE_TOOL_NAME
import me.rerere.rikkahub.data.ai.tools.local.ASK_USER_TOOL_NAME
import me.rerere.rikkahub.data.datastore.ConversationSortOrder
import me.rerere.rikkahub.data.db.AppDatabase
import me.rerere.rikkahub.data.db.dao.ConversationDAO
import me.rerere.rikkahub.data.db.dao.FavoriteDAO
import me.rerere.rikkahub.data.db.dao.MessageNodeDAO
import me.rerere.rikkahub.data.db.entity.ConversationEntity
import me.rerere.rikkahub.data.db.entity.MessageNodeEntity
import me.rerere.rikkahub.data.db.fts.MessageFtsManager
import me.rerere.rikkahub.data.db.fts.MessageSearchSort
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.relayFolderId
import me.rerere.rikkahub.data.model.relayTitle
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.model.TodoItem
import me.rerere.rikkahub.data.model.preservesExistingTodoChildren
import me.rerere.rikkahub.utils.JsonInstant
import java.time.Instant
import kotlin.uuid.Uuid

class ConversationRepository(
    private val conversationDAO: ConversationDAO,
    private val messageNodeDAO: MessageNodeDAO,
    private val favoriteDAO: FavoriteDAO,
    private val database: AppDatabase,
    private val filesManager: FilesManager,
    private val messageFtsManager: MessageFtsManager,
) {
    companion object {
        private const val PAGE_SIZE = 20
        private const val INITIAL_LOAD_SIZE = 40
    }

    internal fun observePendingAnswerKeys(id: Uuid): Flow<Set<String>> {
        val chat = id.toString()
        return messageNodeDAO.observeAnswerCandidates(chat, ASK_USER_TOOL_NAME)
            .map { candidates ->
                val keys = mutableSetOf<String>()
                for (node in candidates) {
                    val raw = readAnswerNode(chat, node.id, node.selectedIndex) ?: continue
                    keys.addAll(selectedPendingKeys(chat, node.id, raw, node.selectedIndex))
                }
                keys.toSet()
            }
            .distinctUntilChanged()
            .flowOn(Dispatchers.IO)
    }

    fun observePendingAnswer(id: Uuid): Flow<Boolean> =
        observePendingAnswerKeys(id).map { it.isNotEmpty() }.distinctUntilChanged()

    private suspend fun readAnswerNode(conversationId: String, nodeId: String, index: Int): String? {
        val size = 128 * 1024
        suspend fun chunk(start: Int) = messageNodeDAO.answerChunk(conversationId, nodeId, index, start, size)
        val first = chunk(1) ?: return null
        if (first.length < size) return first
        // 多段必须在同一快照重读，不能拼接两次保存的内容。SQLite 偏移不是 UTF-16 下标。
        return database.withTransaction {
            val result = StringBuilder()
            var start = 1
            while (true) {
                val part = chunk(start) ?: return@withTransaction null
                result.append(part)
                if (part.length < size) break
                start += size
            }
            result.toString()
        }
    }

    suspend fun hasFileReference(fileUrl: String): Boolean =
        messageNodeDAO.hasFileReference(JsonInstant.encodeToString(fileUrl))

    suspend fun getRecentConversations(assistantId: Uuid, limit: Int = 10): List<Conversation> {
        return conversationDAO.getRecentConversationsOfAssistant(
            assistantId = assistantId.toString(),
            limit = limit
        ).map { entity ->
            val nodes = loadMessageNodes(entity.id)
            conversationEntityToConversation(entity, nodes)
        }
    }

    fun getConversationsOfAssistant(assistantId: Uuid): Flow<List<Conversation>> {
        return conversationDAO
            .getConversationsOfAssistant(assistantId.toString())
            .map { flow ->
                flow.map { entity ->
                    // 列表视图不需要完整的 nodes，使用空列表
                    conversationEntityToConversation(entity, emptyList())
                }
            }
    }

    suspend fun getTitlesOfAssistant(assistantId: Uuid): Set<String> =
        conversationDAO.getTitlesOfAssistant(assistantId.toString()).toSet()

    fun getConversationsOfAssistantPaging(assistantId: Uuid): Flow<PagingData<Conversation>> = Pager(
        config = PagingConfig(
            pageSize = PAGE_SIZE,
            initialLoadSize = INITIAL_LOAD_SIZE,
            enablePlaceholders = false
        ),
        pagingSourceFactory = { conversationDAO.getConversationsOfAssistantPaging(assistantId.toString()) }
    ).flow.map { pagingData ->
        pagingData.map { entity ->
            conversationSummaryToConversation(entity)
        }
    }

    fun getUnfiledConversationsOfAssistantPaging(
        assistantId: Uuid,
        sortOrder: ConversationSortOrder = ConversationSortOrder.UPDATE_TIME,
    ): Flow<PagingData<Conversation>> = Pager(
        config = PagingConfig(
            pageSize = PAGE_SIZE,
            initialLoadSize = INITIAL_LOAD_SIZE,
            enablePlaceholders = false
        ),
        pagingSourceFactory = {
            conversationDAO.getUnfiledConversationsOfAssistantPaging(
                assistantId = assistantId.toString(),
                sortByCreateTime = sortOrder == ConversationSortOrder.CREATE_TIME,
            )
        }
    ).flow.map { pagingData ->
        pagingData.map { entity ->
            conversationSummaryToConversation(entity)
        }
    }

    /** 抽屉的竖向分组用：全部会话的清单列，按文件夹归堆时再分组 */
    fun getLightConversationsOfAssistant(
        assistantId: Uuid,
        sortOrder: ConversationSortOrder = ConversationSortOrder.UPDATE_TIME,
    ): Flow<List<Conversation>> = conversationDAO
        .getLightConversationsOfAssistant(
            assistantId = assistantId.toString(),
            sortByCreateTime = sortOrder == ConversationSortOrder.CREATE_TIME,
        )
        .map { entities -> entities.map { entity -> conversationSummaryToConversation(entity) } }

    fun getConversationsOfFolderPaging(
        assistantId: Uuid,
        folderId: Uuid,
        sortOrder: ConversationSortOrder = ConversationSortOrder.UPDATE_TIME,
    ): Flow<PagingData<Conversation>> = Pager(
        config = PagingConfig(
            pageSize = PAGE_SIZE,
            initialLoadSize = INITIAL_LOAD_SIZE,
            enablePlaceholders = false
        ),
        pagingSourceFactory = {
            conversationDAO.getConversationsOfFolderPaging(
                assistantId = assistantId.toString(),
                folderId = folderId.toString(),
                sortByCreateTime = sortOrder == ConversationSortOrder.CREATE_TIME,
            )
        }
    ).flow.map { pagingData ->
        pagingData.map { entity ->
            conversationSummaryToConversation(entity)
        }
    }

    suspend fun getConversationsOfAssistantPage(
        assistantId: Uuid,
        offset: Int,
        limit: Int,
    ): ConversationPageResult {
        val pagingSource = conversationDAO.getConversationsOfAssistantPaging(assistantId.toString())
        return try {
            when (
                val result = pagingSource.load(
                    PagingSource.LoadParams.Refresh(
                        key = if (offset == 0) null else offset,
                        loadSize = limit,
                        placeholdersEnabled = false
                    )
                )
            ) {
                is PagingSource.LoadResult.Page -> ConversationPageResult(
                    items = result.data.map { entity ->
                        conversationSummaryToConversation(entity)
                    },
                    nextOffset = result.nextKey
                )

                is PagingSource.LoadResult.Error -> throw result.throwable
                is PagingSource.LoadResult.Invalid -> ConversationPageResult(emptyList(), null)
            }
        } finally {
            pagingSource.invalidate()
        }
    }

    suspend fun searchConversationsOfAssistantPage(
        assistantId: Uuid,
        titleKeyword: String,
        offset: Int,
        limit: Int,
    ): ConversationPageResult {
        val pagingSource = conversationDAO.searchConversationsOfAssistantPaging(
            assistantId = assistantId.toString(),
            searchText = titleKeyword
        )
        return try {
            when (
                val result = pagingSource.load(
                    PagingSource.LoadParams.Refresh(
                        key = if (offset == 0) null else offset,
                        loadSize = limit,
                        placeholdersEnabled = false
                    )
                )
            ) {
                is PagingSource.LoadResult.Page -> ConversationPageResult(
                    items = result.data.map { entity ->
                        conversationSummaryToConversation(entity)
                    },
                    nextOffset = result.nextKey
                )

                is PagingSource.LoadResult.Error -> throw result.throwable
                is PagingSource.LoadResult.Invalid -> ConversationPageResult(emptyList(), null)
            }
        } finally {
            pagingSource.invalidate()
        }
    }

    suspend fun getUnfiledConversationsOfAssistantPage(
        assistantId: Uuid,
        offset: Int,
        limit: Int,
    ): ConversationPageResult = loadConversationPage(
        conversationDAO.getUnfiledConversationsOfAssistantPaging(assistantId.toString(), sortByCreateTime = false),
        offset,
        limit,
    )

    suspend fun getConversationsOfFolderPage(
        assistantId: Uuid,
        folderId: Uuid,
        offset: Int,
        limit: Int,
    ): ConversationPageResult = loadConversationPage(
        conversationDAO.getConversationsOfFolderPaging(
            assistantId = assistantId.toString(),
            folderId = folderId.toString(),
            sortByCreateTime = false,
        ),
        offset,
        limit,
    )

    private suspend fun loadConversationPage(
        pagingSource: PagingSource<Int, LightConversationEntity>,
        offset: Int,
        limit: Int,
    ): ConversationPageResult {
        return try {
            when (
                val result = pagingSource.load(
                    PagingSource.LoadParams.Refresh(
                        key = if (offset == 0) null else offset,
                        loadSize = limit,
                        placeholdersEnabled = false
                    )
                )
            ) {
                is PagingSource.LoadResult.Page -> ConversationPageResult(
                    items = result.data.map { entity ->
                        conversationSummaryToConversation(entity)
                    },
                    nextOffset = result.nextKey
                )

                is PagingSource.LoadResult.Error -> throw result.throwable
                is PagingSource.LoadResult.Invalid -> ConversationPageResult(emptyList(), null)
            }
        } finally {
            pagingSource.invalidate()
        }
    }

    fun searchConversations(titleKeyword: String): Flow<List<Conversation>> {
        return conversationDAO
            .searchConversations(titleKeyword)
            .map { flow ->
                flow.map { entity ->
                    conversationEntityToConversation(entity, emptyList())
                }
            }
    }

    fun searchConversationsPaging(titleKeyword: String): Flow<PagingData<Conversation>> = Pager(
        config = PagingConfig(
            pageSize = PAGE_SIZE,
            initialLoadSize = INITIAL_LOAD_SIZE,
            enablePlaceholders = false
        ),
        pagingSourceFactory = { conversationDAO.searchConversationsPaging(titleKeyword) }
    ).flow.map { pagingData ->
        pagingData.map { entity ->
            conversationSummaryToConversation(entity)
        }
    }

    fun searchConversationsOfAssistant(assistantId: Uuid, titleKeyword: String): Flow<List<Conversation>> {
        return conversationDAO
            .searchConversationsOfAssistant(assistantId.toString(), titleKeyword)
            .map { flow ->
                flow.map { entity ->
                    conversationEntityToConversation(entity, emptyList())
                }
            }
    }

    fun searchConversationsOfAssistantPaging(assistantId: Uuid, titleKeyword: String): Flow<PagingData<Conversation>> =
        Pager(
            config = PagingConfig(
                pageSize = PAGE_SIZE,
                initialLoadSize = INITIAL_LOAD_SIZE,
                enablePlaceholders = false
            ),
            pagingSourceFactory = {
                conversationDAO.searchConversationsOfAssistantPaging(
                    assistantId.toString(),
                    titleKeyword
                )
            }
        ).flow.map { pagingData ->
            pagingData.map { entity ->
                conversationSummaryToConversation(entity)
            }
        }

    suspend fun getConversationById(uuid: Uuid): Conversation? {
        val entity = conversationDAO.getConversationById(uuid.toString())
        return if (entity != null) {
            val nodes = loadMessageNodes(entity.id)
            conversationEntityToConversation(entity, nodes)
        } else {
            null
        }
    }

    suspend fun existsConversationById(uuid: Uuid): Boolean {
        return conversationDAO.existsById(uuid.toString())
    }

    suspend fun countConversations(): Int {
        return conversationDAO.countAll()
    }

    suspend fun countConversationsByAssistant(): Map<Uuid, Int> {
        return conversationDAO.countByAssistant().mapNotNull { row ->
            runCatching { Uuid.parse(row.assistantId) }.getOrNull()?.let { it to row.count }
        }.toMap()
    }

    internal suspend fun relayChildStates(id: Uuid): List<String> = conversationDAO.relayChildStates(id.toString())

    internal suspend fun insertRelay(source: Conversation, target: Conversation, title: String) {
        check(source.assistantId == target.assistantId && source.id != target.id)
        insertResolved {
            val stored = checkNotNull(getConversationSummary(source.id))
            me.rerere.rikkahub.service.requireRelay(stored.assistantId == source.assistantId &&
                stored.config == source.config && stored.lorebookIds == source.lorebookIds &&
                stored.modeInjectionIds == source.modeInjectionIds &&
                stored.customSystemPrompt.orEmpty() == source.customSystemPrompt.orEmpty(), "来源配置已变化，请重新打开会话核对")
            me.rerere.rikkahub.service.requireRelay(stored.todos == source.todos && stored.folderId == source.folderId && stored.title == source.title, "清单、文件夹或标题已变化，请重新预览")
            val folder = source.folderId?.let { database.folderDao().getFolderById(it.toString()) }
            val titles = if (title.isBlank()) getTitlesOfAssistant(source.assistantId) else emptySet()
            target.copy(
                title = relayTitle(source.title, title, titles),
                folderId = source.relayFolderId(stored, folder),
            )
        }
    }

    suspend fun insertConversation(conversation: Conversation) {
        insertResolved { conversation }
    }

    private suspend fun insertResolved(resolve: suspend () -> Conversation) {
        val published = database.withTransaction {
            val conversation = resolve()
            conversationDAO.insert(
                conversationToConversationEntity(conversation)
            )
            saveMessageNodes(conversation.id.toString(), conversation.messageNodes)
            conversation
        }
        messageFtsManager.indexConversation(published)
    }

    suspend fun updateConversation(conversation: Conversation) {
        // A direct todo write may have reached Room before the session. Preserve its exact wire format.
        val row = conversationToConversationEntity(conversation)
        database.withTransaction {
            val stored = if (conversation.todos.isEmpty()) {
                conversationDAO.getConversationById(conversation.id.toString())?.todos
            } else null
            conversationDAO.update(if (stored.isNullOrBlank()) row else row.copy(todos = stored))
            // 删除旧的节点，插入新的节点
            messageNodeDAO.deleteByConversation(conversation.id.toString())
            saveMessageNodes(conversation.id.toString(), conversation.messageNodes)
        }
        messageFtsManager.indexConversation(conversation)
    }

    suspend fun deleteConversation(conversation: Conversation) {
        // 获取完整的 Conversation（包含 messageNodes）以正确清理文件
        val fullConversation = if (conversation.messageNodes.isEmpty()) {
            getConversationById(conversation.id) ?: conversation
        } else {
            conversation
        }
        val conversationId = conversation.id.toString()
        messageFtsManager.deleteConversation(conversationId)
        database.withTransaction {
            // 收藏表和会话没有外键，要单独删
            favoriteDAO.deleteNodeFavoritesOfConversation(conversationId)
            // message_node 会通过 CASCADE 自动删除
            conversationDAO.delete(
                conversationToConversationEntity(conversation)
            )
        }
        filesManager.deleteChatFiles(fullConversation.files)
    }

    /** 删除这些节点的收藏，节点从会话里移除后调用 */
    suspend fun deleteNodeFavorites(conversationId: Uuid, nodeIds: Collection<Uuid>) {
        nodeIds
            .map { NodeFavoriteAdapter.buildRefKey(conversationId.toString(), it.toString()) }
            .chunked(500)
            .forEach { favoriteDAO.deleteByRefKeys(it) }
    }

    suspend fun searchMessages(
        keyword: String,
        sort: MessageSearchSort = MessageSearchSort.RELEVANCE,
        assistantId: Uuid? = null,
    ) = messageFtsManager.search(keyword, sort, assistantId?.let { listOf(it.toString()) })

    /** 只在 [assistantIds] 这些助手的对话里搜索 */
    suspend fun searchMessagesOfAssistants(keyword: String, assistantIds: Set<Uuid>) =
        messageFtsManager.search(keyword, MessageSearchSort.RELEVANCE, assistantIds.map { it.toString() })

    suspend fun rebuildAllIndexes(onProgress: (current: Int, total: Int) -> Unit = { _, _ -> }) {
        messageFtsManager.deleteAll()
        val allIds = conversationDAO.getAllIds()
        val total = allIds.size
        allIds.forEachIndexed { index, id ->
            val entity = conversationDAO.getConversationById(id) ?: return@forEachIndexed
            val nodes = loadMessageNodes(entity.id)
            val conversation = conversationEntityToConversation(entity, nodes)
            messageFtsManager.indexConversation(conversation)
            onProgress(index + 1, total)
        }
    }

    fun conversationToConversationEntity(conversation: Conversation): ConversationEntity {
        require(conversation.messageNodes.none { it.messages.any { message -> message.hasBase64Part() } })
        return ConversationEntity(
            id = conversation.id.toString(),
            title = conversation.title,
            nodes = "[]", // nodes 现在存储在单独的表中
            createAt = conversation.createAt.toEpochMilli(),
            updateAt = conversation.updateAt.toEpochMilli(),
            assistantId = conversation.assistantId.toString(),
            chatSuggestions = JsonInstant.encodeToString(conversation.chatSuggestions),
            isPinned = conversation.isPinned,
            customSystemPrompt = conversation.customSystemPrompt ?: "",
            modeInjectionIds = JsonInstant.encodeToString(conversation.modeInjectionIds),
            lorebookIds = JsonInstant.encodeToString(conversation.lorebookIds),
            workspaceCwd = conversation.workspaceCwd ?: "",
            workspaceCwds = JsonInstant.encodeToString(conversation.workspaceCwds),
            folderId = conversation.folderId?.toString() ?: "",
            config = conversation.config?.let { JsonInstant.encodeToString(it) } ?: "",
            parentConversationId = conversation.parentConversationId?.toString() ?: "",
            subAgentTask = conversation.subAgentTask ?: "",
            subAgentState = conversation.subAgentState ?: "",
            todos = encodeTodos(conversation.todos, conversation.todosOwnerNodeId),
        )
    }

    fun conversationEntityToConversation(
        conversationEntity: ConversationEntity,
        messageNodes: List<MessageNode>
    ): Conversation {
        val decodedTodos = decodeTodos(conversationEntity.todos, messageNodes)
        return Conversation(
            id = Uuid.parse(conversationEntity.id),
            title = conversationEntity.title,
            messageNodes = messageNodes.filter { it.messages.isNotEmpty() },
            createAt = Instant.ofEpochMilli(conversationEntity.createAt),
            updateAt = Instant.ofEpochMilli(conversationEntity.updateAt),
            assistantId = Uuid.parse(conversationEntity.assistantId),
            chatSuggestions = JsonInstant.decodeFromString(conversationEntity.chatSuggestions),
            isPinned = conversationEntity.isPinned,
            customSystemPrompt = conversationEntity.customSystemPrompt.ifEmpty { null },
            modeInjectionIds = JsonInstant.decodeFromString(conversationEntity.modeInjectionIds),
            lorebookIds = JsonInstant.decodeFromString(conversationEntity.lorebookIds),
            workspaceCwd = conversationEntity.workspaceCwd.ifEmpty { null },
            workspaceCwds = conversationEntity.workspaceCwds
                .ifEmpty { "{}" }
                .let { JsonInstant.decodeFromString(it) },
            folderId = conversationEntity.folderId.ifEmpty { null }?.let { Uuid.parse(it) },
            config = conversationEntity.config.ifEmpty { null }?.let { JsonInstant.decodeFromString(it) },
            parentConversationId = conversationEntity.parentConversationId.ifEmpty { null }?.let { Uuid.parse(it) },
            subAgentTask = conversationEntity.subAgentTask.ifEmpty { null },
            subAgentState = conversationEntity.subAgentState.ifEmpty { null },
            todos = decodedTodos.first,
            todosOwnerNodeId = decodedTodos.second,
        )
    }

    suspend fun getChildConversations(parentId: Uuid): List<Conversation> =
        conversationDAO.getChildrenOf(parentId.toString()).map { entity ->
            conversationEntityToConversation(entity, loadMessageNodes(entity.id))
        }

    /** 只带会话本身（标题/状态/清单），不读消息：任务树轮询用 */
    suspend fun getConversationSummary(uuid: Uuid): Conversation? {
        val entity = conversationDAO.getConversationById(uuid.toString()) ?: return null
        return conversationEntityToConversation(entity, emptyList())
    }

    // Exact encoded content includes owner, ordering and status. Never put it in the VM tree.
    internal fun taskTodoRevision(id: Uuid) = taskTodoChanges(conversationDAO.observeTaskTodos(id.toString()))

    // Read a single snapshot; skipped pages must not appear as empty tasks.
    internal suspend fun readTaskDetail(id: Uuid): Conversation? = database.withTransaction {
        val row = conversationDAO.getConversationById(id.toString()) ?: return@withTransaction null
        val nodes = loadMessageNodes(row.id, strict = true)
        check(nodes.all { it.selectIndex in it.messages.indices })
        conversationEntityToConversation(row, nodes).also { verifyTaskTodos(row.todos, it.todos) }
    }

    internal fun taskBranch(root: Uuid, depth: Int) = conversationDAO.observeBranch(root.toString(), depth)
        .distinctUntilChanged().map { rows ->
            rows.map { row ->
                val created = Instant.ofEpochMilli(row.created)
                Conversation(id = Uuid.parse(row.id), assistantId = Uuid.parse(row.assistant),
                    messageNodes = emptyList(), title = row.title, createAt = created, updateAt = created,
                    parentConversationId = row.parent.takeIf { it.isNotEmpty() }?.let { Uuid.parse(it) },
                    subAgentState = row.phase.ifEmpty { null }, subAgentTask = row.task.ifEmpty { null })
            }
        }.flowOn(Dispatchers.IO)

    /** 子会话摘要，同样不读消息 */
    suspend fun getChildConversationSummaries(parentId: Uuid): List<Conversation> =
        conversationDAO.getChildrenOf(parentId.toString()).map { entity ->
            conversationEntityToConversation(entity, emptyList())
        }

    fun getPinnedConversations(): Flow<List<Conversation>> {
        return conversationDAO
            .getPinnedConversations()
            .map { flow ->
                flow.map { entity ->
                    conversationEntityToConversation(entity, emptyList())
                }
            }
    }

    suspend fun updatePinStatus(conversationId: Uuid, isPinned: Boolean) {
        conversationDAO.updatePinStatus(
            id = conversationId.toString(),
            isPinned = isPinned,
        )
    }

    suspend fun updateConversationAssistant(conversationId: Uuid, assistantId: Uuid) {
        conversationDAO.updateAssistantId(conversationId.toString(), assistantId.toString())
    }

    /**
     * 只更新会话持有的配置（含注入绑定和工作目录），不重写消息节点。
     */
    suspend fun updateConversationConfig(conversation: Conversation): Boolean =
        conversationDAO.updateConfig(
            id = conversation.id.toString(),
            config = conversation.config?.let { JsonInstant.encodeToString(it) } ?: "",
            modeInjectionIds = JsonInstant.encodeToString(conversation.modeInjectionIds),
            lorebookIds = JsonInstant.encodeToString(conversation.lorebookIds),
            workspaceCwd = conversation.workspaceCwd ?: "",
            workspaceCwds = JsonInstant.encodeToString(conversation.workspaceCwds),
        ) == 1

    suspend fun updateTitle(conversationId: Uuid, title: String) {
        conversationDAO.updateTitle(conversationId.toString(), title)
    }

    suspend fun updateCustomSystemPrompt(conversationId: Uuid, customSystemPrompt: String?) {
        conversationDAO.updateCustomSystemPrompt(conversationId.toString(), customSystemPrompt ?: "")
    }

    suspend fun updateTodos(
        conversationId: Uuid,
        todos: List<TodoItem>,
        ownerNodeId: Uuid? = null,
        protectChildren: Boolean = false,
        expectedTodos: List<TodoItem>? = null,
    ) {
        val id = conversationId.toString()
        database.withTransaction {
            if (protectChildren || expectedTodos != null) {
                val row = requireNotNull(conversationDAO.getConversationById(id)) { "Conversation no longer exists" }
                // Do not treat malformed stored JSON as an empty list for a guarded write.
                val raw = row.todos.ifBlank { "[]" }.trim()
                val array = if (raw.startsWith("{")) {
                    val start = raw.indexOf('[')
                    val end = raw.lastIndexOf(']')
                    check(start >= 0 && end > start) { "Cannot read current todo hierarchy" }
                    raw.substring(start, end + 1)
                } else raw
                val current = JsonInstant.decodeFromString<List<TodoItem>>(array)
                require(expectedTodos == null || current == expectedTodos) { "Todo list changed. Refresh before retrying." }
                require(!protectChildren || current.preservesExistingTodoChildren(todos)) {
                    "Invalid or changed list. Keep child IDs, parent links and cancelled items unchanged. Refresh before retrying."
                }
            }
            conversationDAO.updateTodos(id = id, todos = encodeTodos(todos, ownerNodeId))
        }
    }

    suspend fun updateChatSuggestions(conversationId: Uuid, chatSuggestions: List<String>) {
        conversationDAO.updateChatSuggestions(
            id = conversationId.toString(),
            chatSuggestions = JsonInstant.encodeToString(chatSuggestions),
        )
    }

    internal suspend fun <T> folderTransaction(block: suspend AppDatabase.() -> T): T =
        database.withTransaction { database.block() }

    // Never skip pages containing approvals or migrate cold chats during preview.
    internal suspend fun readFolderSource(id: Uuid): Conversation? {
        val row = conversationDAO.getConversationById(id.toString()) ?: return null
        return conversationEntityToConversation(row, loadMessageNodes(row.id, strict = true))
    }

    private fun conversationSummaryToConversation(entity: LightConversationEntity): Conversation {
        return Conversation(
            id = Uuid.parse(entity.id),
            assistantId = Uuid.parse(entity.assistantId),
            title = entity.title,
            isPinned = entity.isPinned,
            createAt = Instant.ofEpochMilli(entity.createAt),
            updateAt = Instant.ofEpochMilli(entity.updateAt),
            messageNodes = emptyList(),
            folderId = entity.folderId.ifEmpty { null }?.let { Uuid.parse(it) },
        )
    }

    private suspend fun loadMessageNodes(conversationId: String, strict: Boolean = false): List<MessageNode> {
        val favoriteNodeIds = favoriteDAO
            .getFavoriteNodeIdsOfConversation(conversationId)
            .mapNotNull { runCatching { Uuid.parse(it) }.getOrNull() }
            .toSet()

        return database.withTransaction {
            val nodes = mutableListOf<MessageNode>()
            var offset = 0
            val pageSize = 64
            while (true) {
                val page = try {
                    messageNodeDAO.getNodesOfConversationPaged(conversationId, pageSize, offset)
                } catch (e: SQLiteBlobTooBigException) {
                    if (strict) throw e
                    e.printStackTrace()
                    offset += pageSize
                    continue
                } catch (e: CancellationException) {
                    // CancellationException 是 IllegalStateException 的子类，必须先重新抛出，否则取消后会在事务内无限循环
                    throw e
                } catch (e: IllegalStateException) {
                    if (strict) throw e
                    e.printStackTrace()
                    offset += pageSize
                    continue
                }
                if (page.isEmpty()) break
                page.forEach { entity ->
                    val messages = JsonInstant.decodeFromString<List<UIMessage>>(entity.messages)
                    val nodeId = Uuid.parse(entity.id)
                    nodes.add(
                        MessageNode(
                            id = nodeId,
                            messages = messages,
                            selectIndex = entity.selectIndex,
                            isFavorite = favoriteNodeIds.contains(nodeId)
                        )
                    )
                }
                offset += page.size
            }
            nodes
        }
    }

    private suspend fun saveMessageNodes(conversationId: String, nodes: List<MessageNode>) {
        val entities = nodes.mapIndexed { index, node ->
            MessageNodeEntity(
                id = node.id.toString(),
                conversationId = conversationId,
                nodeIndex = index,
                messages = JsonInstant.encodeToString(node.messages),
                selectIndex = node.selectIndex
            )
        }
        messageNodeDAO.insertAll(entities)
    }
}

/**
 * 轻量级的会话查询结果，不包含 nodes 和 suggestions 字段
 */
data class LightConversationEntity(
    val id: String,
    val assistantId: String,
    val title: String,
    val isPinned: Boolean,
    val createAt: Long,
    val updateAt: Long,
    val folderId: String = "",
)

data class ConversationPageResult(
    val items: List<Conversation>,
    val nextOffset: Int?,
)

internal fun hasSelectedPendingAnswer(raw: String, selectedIndex: Int): Boolean =
    selectedPendingKeys("", "", raw, selectedIndex).isNotEmpty()

internal fun selectedPendingKeys(chat: String, node: String, raw: String, index: Int): Set<String> {
    val message = try {
        JsonInstant.decodeFromString<List<UIMessage>>(raw).getOrNull(index) ?: return emptySet()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) { return emptySet() }
    return message.getTools().filter { it.toolName == ASK_USER_TOOL_NAME && it.isPending }
        .map { QuestionDrafts.key(chat, "$node:${message.id}", it.toolCallId) }.toSet()
}

// Legacy arrays infer ownership. Explicit owner=null means independent, not unknown.
internal fun encodeTodos(todos: List<TodoItem>, ownerNodeId: Uuid?): String =
    if (todos.isEmpty()) {
        "[]"
    } else if (ownerNodeId == null) {
        """{"owner":null,"items":${JsonInstant.encodeToString(todos)}}"""
    } else {
        "{\"owner\":\"$ownerNodeId\",\"items\":${JsonInstant.encodeToString(todos)}}"
    }

/** 解析 [encodeTodos] 的两种格式，返回（清单, 归属节点）；归属缺失时为 null，由调用方退回推断 */
internal fun decodeTodos(raw: String, nodes: List<MessageNode> = emptyList()): Pair<List<TodoItem>, Uuid?> {
    val text = raw.ifBlank { "[]" }
    val isObject = text.trimStart().startsWith("{")
    val owner = if (isObject) {
        Regex("\"owner\"\\s*:\\s*\"([0-9a-fA-F-]{36})\"").find(text)
            ?.groupValues?.getOrNull(1)
            ?.let { runCatching { Uuid.parse(it) }.getOrNull() }
    } else {
        null
    }
    val arrayText = if (isObject) {
        val start = text.indexOf('[')
        val end = text.lastIndexOf(']')
        if (start >= 0 && end > start) text.substring(start, end + 1) else "[]"
    } else {
        text
    }
    val items = runCatching { JsonInstant.decodeFromString<List<TodoItem>>(arrayText) }
        .getOrDefault(emptyList())
    if (items.isEmpty()) return items to null
    val effectiveOwner = if (isObject) owner else nodes.lastOrNull { node ->
        node.messages.any { message -> message.getTools().any { it.toolName == TODO_WRITE_TOOL_NAME } }
    }?.id
    return items to effectiveOwner
}

internal suspend fun AppDatabase.writeFolderRows(changes: Map<Uuid, Uuid?>, owner: Uuid, target: Uuid?) {
    val destination = target?.toString().orEmpty()
    val dao = conversationDao()
    changes.forEach { (id, source) ->
        val key = id.toString()
        val row = checkNotNull(dao.getConversationById(key))
        check(row.assistantId == owner.toString() && row.folderId == source?.toString().orEmpty())
        dao.updateFolderId(key, destination)
        check(dao.getConversationById(key) == row.copy(folderId = destination))
    }
}

internal fun taskTodoChanges(source: Flow<String?>): Flow<String?> = source.distinctUntilChanged()

internal fun verifyTaskTodos(raw: String, decoded: List<TodoItem>) {
    val value = JsonInstant.parseToJsonElement(raw.ifBlank { "[]" })
    val items = if (value is kotlinx.serialization.json.JsonObject) value.getValue("items") else value
    check(JsonInstant.decodeFromString<List<TodoItem>>(items.toString()) == decoded)
}
