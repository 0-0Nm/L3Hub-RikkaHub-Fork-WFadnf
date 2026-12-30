package me.rerere.rikkahub.ui.pages.chat

import android.animation.ValueAnimator
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import me.rerere.rikkahub.RuntimeDiary
import me.rerere.rikkahub.Signal
import android.content.res.Configuration
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import me.rerere.ai.ui.UIMessagePart
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.ArrowUp01
import me.rerere.hugeicons.stroke.Tools
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.subagent.SubAgentContinuationGate
import me.rerere.rikkahub.data.ai.subagent.SUB_AGENT_STATE_COMPLETED
import me.rerere.rikkahub.data.ai.subagent.SUB_AGENT_STATE_FAILED
import me.rerere.rikkahub.data.ai.subagent.SUB_AGENT_STATE_RUNNING
import me.rerere.rikkahub.data.ai.subagent.SUB_AGENT_STATE_STOPPED
import me.rerere.rikkahub.data.ai.subagent.SUB_AGENT_STATE_WAITING_APPROVAL
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.TaskRippleSetting
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.getAssistantOf
import me.rerere.rikkahub.data.model.orderTaskTree
import me.rerere.rikkahub.ui.components.message.ConversationTodoCard
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.ui.components.ui.GlassSheetShape
import me.rerere.rikkahub.ui.components.ui.TaskListControlButtons
import me.rerere.rikkahub.ui.components.ui.rememberAutoJumpPreference
import me.rerere.rikkahub.ui.components.ui.rememberTaskSortPreferences
import me.rerere.rikkahub.ui.components.ui.glassOverlayAlpha
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.ui.toast.ToastType
import me.rerere.rikkahub.utils.JsonInstantPretty
import org.koin.compose.koinInject
import kotlin.uuid.Uuid

internal data class TaskNode(
    val conversation: Conversation,
    val children: List<TaskNode>,
)

/** 扁平成左栏用的一列，depth 决定缩进 */
private data class FlatAgent(
    val node: TaskNode,
    val depth: Int,
)

private const val MAX_TREE_DEPTH = 6

// One slot per ChatVM. No messages, tool payloads or execution rights are retained.
internal class TaskTreeMemory(val owner: Uuid) {
    private var epoch = 0L
    var cached: TaskNode? = null
        private set
    var selected by mutableStateOf(owner)
        private set

    fun select(id: Uuid) {
        if (selected == id) return
        resetDetail()
        selected = id
    }

    private fun resetDetail() {
        openTools.clear()
        todoOpen = true
        detailPosition = 0 to 0
    }

    fun missing(ticket: Long): Boolean {
        if (ticket != epoch) return false
        cached = null
        resetDetail()
        selected = owner
        listPosition = 0 to 0
        return true
    }
    var listPosition = 0 to 0
    var detailPosition = 0 to 0
    var todoOpen = true
    val openTools = androidx.compose.runtime.mutableStateMapOf<String, Boolean>()

    fun begin() = ++epoch
    fun accept(ticket: Long, root: TaskNode): Boolean {
        if (ticket != epoch || root.conversation.id != owner) return false
        if (!root.containsId(selected)) select(owner)
        var remaining = 256
        var chars = 131072
        fun fits(node: TaskNode): Boolean {
            val c = node.conversation
            chars -= c.title.length + c.subAgentTask.orEmpty().length + c.subAgentState.orEmpty().length
            return --remaining >= 0 && chars >= 0 && c.messageNodes.isEmpty() && node.children.all(::fits)
        }
        cached = root.takeIf { fits(it) }
        return true
    }
}

private fun TaskNode.containsId(id: Uuid): Boolean =
    conversation.id == id || children.any { it.containsId(id) }

// The resident session can contribute streaming messages only, never persisted metadata or todos.
internal fun taskDetail(stored: Conversation, streaming: Conversation?): Conversation {
    if (streaming == null || streaming.id != stored.id ||
        streaming.parentConversationId != stored.parentConversationId ||
        streaming.assistantId != stored.assistantId || streaming.subAgentState != stored.subAgentState ||
        streaming.updateAt < stored.updateAt || streaming.messageNodes.size < stored.messageNodes.size
    ) return stored
    // A newer sibling branch does not extend the selected messages.
    if (streaming.messageNodes.any { it.selectIndex !in it.messages.indices }) return stored
    for ((index, node) in stored.messageNodes.withIndex()) {
        val live = streaming.messageNodes[index]
        if (node.id != live.id || node.messages.getOrNull(node.selectIndex)?.id != live.currentMessage.id) return stored
    }
    return stored.copy(messageNodes = streaming.messageNodes)
}

internal fun buildTaskTree(root: Conversation, rows: List<Conversation>): TaskNode {
    val children = rows.groupBy { it.parentConversationId }
    val seen = mutableSetOf<Uuid>()
    fun visit(c: Conversation, level: Int): TaskNode {
        check(seen.add(c.id))
        val summary = Conversation(id = c.id, assistantId = c.assistantId, title = c.title,
            createAt = c.createAt, updateAt = c.createAt, parentConversationId = c.parentConversationId,
            subAgentTask = c.subAgentTask, subAgentState = c.subAgentState, messageNodes = emptyList())
        return TaskNode(summary, if (level >= MAX_TREE_DEPTH) emptyList() else
            children[c.id].orEmpty().map { visit(it, level + 1) })
    }
    return visit(root, 0)
}

/** Portrait-only task tree popup. Drag position is local to this dialog instance. */
@Composable
fun SubAgentTaskSheet(
    vm: ChatVM,
    conversationId: Uuid,
    onDismiss: () -> Unit,
    onOpenConversation: (Uuid) -> Unit,
    hazeState: HazeState? = null,
) {
    val configuration = LocalConfiguration.current
    if (configuration.orientation != Configuration.ORIENTATION_PORTRAIT) {
        val sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        )
        val bodyHeight = minOf(560.dp, configuration.screenHeightDp.dp * 0.75f)
        ModalBottomSheet(
            onDismissRequest = onDismiss,
            sheetState = sheetState,
            shape = GlassSheetShape,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow.copy(
                alpha = if (LocalSettings.current.displaySetting.enableBlurEffect) {
                    LocalSettings.current.displaySetting.glassOverlayAlpha(0.88f)
                } else 1f,
            ),
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            SubAgentTaskTree(
                vm = vm, conversationId = conversationId,
                onOpenConversation = onOpenConversation,
                modifier = Modifier.fillMaxWidth().height(bodyHeight + 40.dp),
            )
        }
        return
    }

    val defaultRatio = normalizeTaskTreePopupHeightPercent(
        LocalSettings.current.displaySetting.taskTreePopupHeightPercent,
    ) / 100f
    val panelRatio = remember(conversationId) { Animatable(defaultRatio) }
    val animatedRatio = panelRatio.value
    var isDragging by remember(conversationId) { mutableStateOf(false) }
    var dragStartRatio by remember(conversationId) { mutableFloatStateOf(defaultRatio) }
    var dragRatio by remember(conversationId) { mutableFloatStateOf(defaultRatio) }
    var settleJob by remember(conversationId) { mutableStateOf<Job?>(null) }
    val settleScope = rememberCoroutineScope()

    fun settleTo(ratio: Float, springBack: Boolean) {
        settleJob?.cancel()
        settleJob = settleScope.launch {
            panelRatio.snapTo(ratio)
            if (springBack) {
                isDragging = false
                panelRatio.animateTo(
                    TASK_TREE_POPUP_MAX_RATIO,
                    spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessLow),
                )
            } else {
                isDragging = false
            }
        }
    }

    BackHandler(onBack = onDismiss)
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val availableHeightPx = with(androidx.compose.ui.platform.LocalDensity.current) {
                maxHeight.toPx().coerceAtLeast(1f)
            }
            val displayedRatio = if (isDragging) dragRatio else animatedRatio
            val panelHeight = maxHeight * displayedRatio
            val panelColor = MaterialTheme.colorScheme.surfaceContainerLow.copy(
                alpha = if (LocalSettings.current.displaySetting.enableBlurEffect) {
                    LocalSettings.current.displaySetting.glassOverlayAlpha(0.88f)
                } else 1f,
            )
            Box(
                Modifier.fillMaxSize().pointerInput(Unit) {
                    detectTapGestures { onDismiss() }
                },
            )
            Surface(
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(panelHeight),
                shape = GlassSheetShape,
                color = panelColor,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
                Column(Modifier.fillMaxSize()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(28.dp)
                            .pointerInput(availableHeightPx) {
                                var totalDeltaY = 0f
                                detectDragGestures(
                                    onDragStart = {
                                        settleJob?.cancel()
                                        isDragging = true
                                        dragStartRatio = panelRatio.value
                                        dragRatio = dragStartRatio
                                        totalDeltaY = 0f
                                    },
                                    onDrag = { change, dragAmount ->
                                        change.consume()
                                        totalDeltaY += dragAmount.y
                                        dragRatio = taskTreePopupRatioAfterDrag(
                                            dragStartRatio, totalDeltaY, availableHeightPx,
                                        )
                                    },
                                    onDragEnd = {
                                        when (taskTreePopupReleaseAction(dragRatio)) {
                                            TaskTreePopupReleaseAction.Dismiss -> onDismiss()
                                            TaskTreePopupReleaseAction.SpringBackToMax ->
                                                settleTo(dragRatio, springBack = true)
                                            TaskTreePopupReleaseAction.Keep ->
                                                settleTo(
                                                    dragRatio.coerceIn(
                                                        TASK_TREE_POPUP_MIN_RATIO,
                                                        TASK_TREE_POPUP_MAX_RATIO,
                                                    ),
                                                    springBack = false,
                                                )
                                        }
                                    },
                                    onDragCancel = {
                                        // Cancellation is not a release: restore a legal height,
                                        // never leave the panel at the helper's overscroll values.
                                        settleTo(
                                            dragRatio.coerceIn(
                                                TASK_TREE_POPUP_MIN_RATIO,
                                                TASK_TREE_POPUP_MAX_RATIO,
                                            ),
                                            springBack = false,
                                        )
                                    },
                                )
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(Modifier.width(36.dp).height(4.dp).clip(RoundedCornerShape(2.dp))
                            .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)))
                    }
                    SubAgentTaskTree(
                        vm = vm, conversationId = conversationId,
                        onOpenConversation = onOpenConversation,
                        modifier = Modifier.fillMaxWidth().weight(1f),
                    )
                }
            }
        }
    }
}

/** 任务树本体：不含外层 sheet，横屏时整块放进右侧栏 */
@Composable
internal fun SubAgentTaskTree(
    vm: ChatVM,
    conversationId: Uuid,
    onOpenConversation: (Uuid) -> Unit,
    modifier: Modifier = Modifier,
    // 侧栏自己画标题行，这里就不再重复一个
    showTitle: Boolean = true,
) {
    val repository: ConversationRepository = koinInject()
    val memory = remember(vm, conversationId) {
        vm.taskTreeMemory.takeIf { it.owner == conversationId } ?: TaskTreeMemory(conversationId)
    }
    var previewId by remember(memory) { mutableStateOf<Uuid?>(null) }
    val chatService: ChatService = koinInject()
    val settingsStore: SettingsStore = koinInject()
    val settings by settingsStore.settingsFlow.collectAsState()
    val continuationGate: SubAgentContinuationGate = koinInject()
    val continuationByParent by continuationGate.enabledByParent.collectAsState()
    val toaster = LocalToaster.current
    val continuationHint = stringResource(R.string.task_tree_continuation_hint)
    val context = LocalContext.current
    val assistantNames = remember(settings.assistants) {
        settings.assistants.associate { it.id to it.name }
    }
    var tree by remember(memory) { mutableStateOf(memory.cached) }
    var rootMissing by remember(memory) { mutableStateOf(false) }
    var failed by remember(memory) { mutableStateOf(false) }
    var retry by remember(memory) { mutableStateOf(0) }
    var fresh by remember(memory) { mutableStateOf(false) }
    val directParentId = tree?.conversation?.parentConversationId
    var rootConversationId by remember(conversationId, directParentId) { mutableStateOf<Uuid?>(null) }
    LaunchedEffect(showTitle, conversationId, directParentId) {
        val parentId = directParentId ?: return@LaunchedEffect
        if (showTitle) rootConversationId = runCatching {
            resolveTaskTreeRoot(repository, conversationId, parentId)
        }.getOrNull()
    }
    val liveRoot by remember(vm) {
        vm.conversation.map { it.assistantId to it.config }.distinctUntilChanged()
    }.collectAsState(initial = vm.conversation.value.let { it.assistantId to it.config })
    val parentAssistant = remember(settings.assistants, liveRoot, memory, fresh) {
        vm.conversation.value.takeIf { fresh && it.id == conversationId }?.let { settings.getAssistantOf(it) }
    }
    val continuationAvailable = parentAssistant?.allowSubAgentContinuation == true
    val continuationEnabled = continuationAvailable && continuationByParent[conversationId] == true
    LaunchedEffect(conversationId, continuationAvailable) {
        if (continuationAvailable) {
            val prefs = context.applicationContext.getSharedPreferences(
                "task_list_controls",
                android.content.Context.MODE_PRIVATE,
            )
            if (!prefs.getBoolean("task_tree_continuation_hint_seen", false)) {
                toaster.show(continuationHint, type = ToastType.Info)
                prefs.edit().putBoolean("task_tree_continuation_hint_seen", true).apply()
            }
        }
    }
    val jobs by remember(chatService) { chatService.getConversationJobs() }.collectAsState(initial = emptyMap())
    val revision by chatService.receiptRevisions.collectAsState()
    LaunchedEffect(memory, retry) {
        val ticket = memory.begin()
        val start = System.nanoTime()
        val hit = tree != null
        var initial = true
        rootMissing = false
        failed = false
        try {
            repository.taskBranch(conversationId, MAX_TREE_DEPTH).collect { rows ->
                val loaded = withContext(Dispatchers.Default) {
                    rows.firstOrNull { it.id == conversationId }?.let { buildTaskTree(it, rows) }
                }
                coroutineContext.ensureActive()
                if (loaded == null) {
                    if (memory.missing(ticket)) {
                        previewId = null
                        rootMissing = true
                        tree = null
                        fresh = false
                        failed = true
                    }
                } else if (memory.accept(ticket, loaded)) {
                    if (previewId?.let { loaded.containsId(it) } == false) previewId = null
                    failed = false
                    tree = loaded
                    fresh = true
                    if (initial) RuntimeDiary.tree(if (hit) Signal.HIT else Signal.COLD, start)
                    initial = false
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            coroutineContext.ensureActive()
            rootMissing = false
            failed = true
            fresh = false
            RuntimeDiary.tree(Signal.READ_ERROR, start)
        }
    }

    val sort = rememberTaskSortPreferences().treeNewestFirst
    val newestFirst by sort.selected.collectAsState()
    val autoJump = rememberAutoJumpPreference("task_tree_auto_jump_bottom")
    val taskListState = androidx.compose.runtime.key(memory) {
        rememberLazyListState(memory.listPosition.first, memory.listPosition.second)
    }
    DisposableEffect(memory) {
        onDispose {
            if (memory.cached != null) {
                memory.listPosition = taskListState.firstVisibleItemIndex to taskListState.firstVisibleItemScrollOffset
            }
        }
    }
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val reducedMotion = LocalSettings.current.displaySetting.disableAnimations
    val motionEnabled = rememberTaskDotAnimationsEnabled() && !reducedMotion &&
        lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    val orderedTree = remember(tree, newestFirst) {
        tree?.let { root ->
            orderTaskTree(
                root = root,
                newestFirst = newestFirst,
                children = { it.children },
                rebuild = { node, children -> node.copy(children = children) },
                createdAt = { it.conversation.createAt },
            )
        }
    }
    val flat = remember(orderedTree) { orderedTree?.let(::flattenTree).orEmpty() }
    LaunchedEffect(conversationId, autoJump.locked, flat.size, newestFirst) {
        if (autoJump.locked && flat.isNotEmpty()) {
            taskListState.scrollToItem(flat.lastIndex, scrollOffset = Int.MAX_VALUE / 4)
        }
    }
    val selectedId = memory.selected
    val selected = flat.firstOrNull { it.node.conversation.id == selectedId }
    val summary = selected?.node?.conversation
    val selectedConversationId = summary?.id
    val phase = summary?.subAgentState
    val selectedJob = selectedConversationId?.let { jobs[it] }
    var detailRetry by remember(memory, selectedConversationId) { mutableStateOf(0) }
    var detailFailed by remember(memory, summary, selectedJob) { mutableStateOf(false) }
    var detail by remember(memory, summary, selectedJob) { mutableStateOf<Conversation?>(null) }
    LaunchedEffect(memory, summary, selectedJob, detailRetry) {
        val id = selectedConversationId ?: return@LaunchedEffect
        detailFailed = false
        try {
            var stored: Conversation? = null
            fun publish() {
                detail = stored?.let { row ->
                    taskDetail(row, if (selectedJob?.isActive == true) chatService.residentChat(id) else null)
                }
            }
            // The timer never reads Room and only samples the selected running job.
            val sampler = launch {
                while (selectedJob?.isActive == true) {
                    delay(1000)
                    coroutineContext.ensureActive()
                    publish()
                }
            }
            try {
                repository.taskTodoRevision(id).collectLatest { raw ->
                    stored = null
                    detail = null
                    val row = if (raw == null) null else withContext(Dispatchers.IO) {
                        repository.readTaskDetail(id)
                    }
                    coroutineContext.ensureActive()
                    stored = row?.takeIf {
                        it.id == id && it.parentConversationId == summary?.parentConversationId &&
                            it.assistantId == summary?.assistantId
                    }
                    detailFailed = stored == null
                    publish()
                }
            } finally {
                sampler.cancel()
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            coroutineContext.ensureActive()
            detail = null
            detailFailed = true
        }
    }
    val current = detail
    var delivery by remember(summary, current != null, current?.messageNodes?.lastOrNull(), revision, selectedJob) {
        mutableStateOf("回传未核实")
    }
    LaunchedEffect(current, revision, selectedJob, phase) {
        if (current?.parentConversationId != null && current.subAgentState == phase &&
            (selectedJob == null || phase != SUB_AGENT_STATE_COMPLETED)) {
            val label = runCatching { withContext(Dispatchers.IO) { chatService.deliveryLabel(current) } }
                .getOrDefault("回传未核实")
            coroutineContext.ensureActive()
            delivery = label
        }
    }

    Column(modifier = modifier) {
        if (showTitle) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
            ) {
                val rootId = rootConversationId
                if (rootId == null) {
                    Text(
                        text = stringResource(R.string.task_tree_title),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        TaskTreeReturnAction(onClick = { onOpenConversation(rootId) })
                    }
                }
                TaskListControlButtons(
                    enabled = flat.isNotEmpty(),
                    sortSelected = newestFirst,
                    showContinuation = true,
                    continuationAvailable = continuationAvailable,
                    continuationEnabled = continuationEnabled,
                    continuationDescription = stringResource(
                        if (continuationEnabled) R.string.task_tree_continuation_on
                        else R.string.task_tree_continuation_toggle
                    ),
                    onContinuationClick = {
                        if (continuationAvailable) {
                            continuationGate.setEnabled(conversationId, !continuationEnabled)
                        } else {
                            toaster.show(continuationHint, type = ToastType.Info)
                        }
                    },
                    sortDescription = stringResource(
                        if (newestFirst) R.string.task_tree_sort_newest else R.string.task_tree_sort_oldest
                    ),
                    onSortClick = sort::toggle,
                    autoJump = autoJump,
                    onJumpBottom = {
                        if (flat.isNotEmpty()) {
                            taskListState.animateScrollToItem(
                                flat.lastIndex,
                                scrollOffset = Int.MAX_VALUE / 4,
                            )
                        }
                    },
                )
            }
        }
        if (detailFailed) {
            androidx.compose.material3.TextButton(onClick = { detailRetry++ }) { Text("详情读取失败 · 重试") }
        }
        if (failed) {
            androidx.compose.material3.TextButton(onClick = { retry++ }) {
                Text(if (rootMissing) "主会话尚未保存或已移除 · 重试" else if (tree == null) "读取失败 · 点此重试" else "刷新失败，显示上次结果 · 重试")
            }
        } else if (!fresh && tree != null) {
            Text("正在更新任务树…", style = MaterialTheme.typography.labelSmall)
        } else if (fresh && flat.size == 1 && directParentId == null) {
            Text("暂无子代理任务", style = MaterialTheme.typography.labelSmall)
        }
        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            if (flat.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (failed) "" else "正在读取任务树…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                    )
                }
            } else {
                Row(modifier = Modifier.fillMaxSize()) {
                    // Row measures the 1dp divider first, then splits the remaining width 30/70.
                    BoxWithConstraints(modifier = Modifier.weight(0.3f).fillMaxHeight()) {
                        val gutter = minOf(8.dp, maxOf(0.dp, (maxWidth - 48.dp) / 2f))
                        val rowWidth = maxWidth - gutter * 2f
                        // Reserve 32dp for the name after the 6dp dot and 4dp gap, when space allows.
                        // Shrink fixed padding and compress the depth step before taking name space.
                        val paddingBudget = maxOf(0.dp, rowWidth - 42.dp)
                        val rowEndPadding = minOf(6.dp, paddingBudget / 2f)
                        val rowStartPadding = minOf(8.dp, paddingBudget - rowEndPadding)
                        val depthStep = minOf(
                            10.dp,
                            (paddingBudget - rowStartPadding - rowEndPadding) / MAX_TREE_DEPTH.toFloat(),
                        )
                        LazyColumn(
                            state = taskListState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = gutter, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            items(flat, key = { it.node.conversation.id }) { item ->
                                val id = item.node.conversation.id
                                val visible by remember(taskListState, id) {
                                    derivedStateOf {
                                        val layout = taskListState.layoutInfo
                                        layout.visibleItemsInfo.any {
                                            it.key == id && it.offset < layout.viewportEndOffset &&
                                                it.offset + it.size > layout.viewportStartOffset
                                        }
                                    }
                                }
                                AgentRow(
                                    item = item,
                                    startPadding = rowStartPadding + depthStep * item.depth.toFloat(),
                                    endPadding = rowEndPadding,
                                    animateStatusDot = motionEnabled && visible,
                                    assistantName = assistantNames[item.node.conversation.assistantId].orEmpty(),
                                    selected = item.node.conversation.id == selected?.node?.conversation?.id,
                                    onClick = { memory.select(id) },
                                )
                            }
                        }
                    }
                    Box(
                        modifier = Modifier
                            .width(1.dp)
                            .fillMaxHeight()
                            .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
                    )
                    if (selected != null && current != null) {
                        AgentDetail(
                            memory = memory,
                            item = selected,
                            conversation = current,
                            delivery = delivery,
                            assistantName = assistantNames[selected.node.conversation.assistantId].orEmpty(),
                            onOpen = { previewId = it },
                            modifier = Modifier.weight(0.7f),
                        )
                    } else if (!detailFailed) {
                        Text("正在读取详情…", Modifier.weight(0.7f).padding(12.dp))
                    }
                }
            }
        }
    }
    previewId?.let { id ->
        SubAgentConversationWindow(
            conversationId = id,
            onDismiss = { previewId = null },
            onOpenFull = {
                previewId = null
                onOpenConversation(id)
            },
        )
    }
}

private fun flattenTree(
    node: TaskNode,
    depth: Int = 0,
): List<FlatAgent> = listOf(FlatAgent(node, depth)) + node.children.flatMap { child ->
    flattenTree(child, depth + 1)
}

@Composable
private fun TaskTreeReturnAction(onClick: () -> Unit) {
    val color = MaterialTheme.colorScheme.primary
    Row(
        modifier = Modifier.clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Canvas(Modifier.size(16.dp)) {
            val path = Path().apply {
                moveTo(size.width * 0.68f, size.height * 0.18f)
                lineTo(size.width * 0.34f, size.height * 0.5f)
                lineTo(size.width * 0.68f, size.height * 0.82f)
            }
            drawPath(path, color, style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        Text(
            text = stringResource(R.string.task_tree_return_root),
            color = color,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private suspend fun resolveTaskTreeRoot(
    repository: ConversationRepository,
    conversationId: Uuid,
    directParentId: Uuid,
): Uuid? = withContext(Dispatchers.IO) {
    val visited = mutableSetOf(conversationId)
    var id = directParentId
    while (visited.add(id)) {
        val parent = repository.getConversationSummary(id) ?: return@withContext null
        id = parent.parentConversationId ?: return@withContext parent.id
    }
    null
}

/** 左栏：代理关系，一层缩进一级 */
@Composable
private fun AgentRow(
    item: FlatAgent,
    startPadding: Dp,
    endPadding: Dp,
    animateStatusDot: Boolean,
    assistantName: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val conversation = item.node.conversation
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
    ) {
        Column(
            modifier = Modifier.padding(
                start = startPadding,
                end = endPadding,
                top = 6.dp,
                bottom = 6.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AgentStatusDot(
                    state = conversation.subAgentState,
                    color = stateColor(conversation.subAgentState),
                    animate = animateStatusDot && conversation.parentConversationId != null,
                    config = LocalSettings.current.displaySetting.taskRipple,
                    isRoot = conversation.parentConversationId == null,
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = assistantName.ifBlank { conversation.title }.ifBlank { "?" },
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = conversation.title.ifBlank { conversation.subAgentTask.orEmpty() },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 右栏：选中的代理的本体信息、任务和工具，工具新的在上 */
@Composable
private fun AgentDetail(
    memory: TaskTreeMemory,
    item: FlatAgent,
    conversation: Conversation,
    delivery: String,
    assistantName: String,
    onOpen: (Uuid) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tools = remember(conversation.currentMessages) {
        conversation.currentMessages.flatMap { message ->
            message.parts.filterIsInstance<UIMessagePart.Tool>()
        }
    }
    val isSubAgent = conversation.parentConversationId != null

    val scroll = androidx.compose.runtime.key(memory, conversation.id) {
        rememberLazyListState(memory.detailPosition.first, memory.detailPosition.second)
    }
    DisposableEffect(memory, conversation.id) {
        onDispose {
            if (memory.selected == conversation.id && memory.cached != null) {
                memory.detailPosition = scroll.firstVisibleItemIndex to scroll.firstVisibleItemScrollOffset
            }
        }
    }
    var todoOpen by remember(memory, conversation.id) { mutableStateOf(memory.todoOpen) }
    LazyColumn(
        state = scroll,
        modifier = modifier.fillMaxHeight(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = assistantName.ifBlank { "?" },
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = stringResource(R.string.task_tree_generation, item.depth + 1),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(end = 6.dp),
                    )
                    StateBadge(state = conversation.subAgentState)
                }
                Text(
                    text = conversation.title.ifBlank { conversation.subAgentTask.orEmpty() },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                if (isSubAgent) {
                    Text(delivery, style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary)
                    androidx.compose.runtime.key(conversation.parentConversationId, conversation.id) {
                        ChildFeedback(conversation, tools)
                    }
                    Text(
                        text = stringResource(R.string.task_tree_open),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .clickable { onOpen(conversation.id) }
                            .padding(vertical = 4.dp),
                    )
                }
            }
        }

        val task = conversation.subAgentTask
        if (!task.isNullOrBlank()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    SectionTitle(stringResource(R.string.task_tree_task))
                    CodeBlock(text = task, maxLines = 10)
                }
            }
        }

        // 选中哪个会话就看哪个会话的清单：主会话和子代理各自有一份
        if (conversation.todos.isNotEmpty()) {
            item {
                // 卡片自己带「任务 x/y」标题，这里不再叠一层
                ConversationTodoCard(todos = conversation.todos, expandedOverride = todoOpen,
                    onExpandedChange = { todoOpen = it; memory.todoOpen = it })
            }
        }

        item {
            SectionTitle(
                stringResource(R.string.task_tree_tools) + " · " + tools.size
            )
        }

        if (tools.isEmpty()) {
            item {
                Text(
                    text = stringResource(R.string.task_tree_no_tools),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            items(
                items = tools.reversed(),
                key = { tool -> tool.toolCallId.ifBlank { tool.hashCode().toString() } },
            ) { tool ->
                ToolDetailRow(tool = tool, memory = memory, owner = conversation.id)
            }
        }
    }
}

@Composable
private fun ChildFeedback(conversation: Conversation, tools: List<UIMessagePart.Tool>) {
    val parent = conversation.parentConversationId ?: return
    val failed = conversation.subAgentState == SUB_AGENT_STATE_FAILED
    val denied = remember(tools) { tools.any { it.approvalState is me.rerere.ai.ui.ToolApprovalState.Denied } }
    var open by remember { mutableStateOf(false) }
    if (denied) {
        Text("当前分支有审批拒绝记录，仅针对所拒调用，其他操作需分别核对。",
            style = MaterialTheme.typography.bodySmall)
    }
    if (failed) {
        Text("子任务失败不代表工具未执行。未确认的操作请先到目标端核对，勿直接重试。",
            style = MaterialTheme.typography.bodySmall)
    }
    androidx.compose.material3.TextButton(onClick = { open = true }) { Text("查看子任务脱敏时间线") }
    if (!open) return
    val diary by RuntimeDiary.view.collectAsState()
    // Recheck expiry even while the diary is idle. Never save the selection or rows.
    var tick by remember { mutableStateOf(0L) }
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(1000L)
            tick++
        }
    }
    val history = remember(diary, tick, parent, conversation.id) {
        RuntimeDiary.childHistory(me.rerere.rikkahub.ChildOwner(parent, conversation.id))
    }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { open = false },
        title = { Text("子任务脱敏时间线") },
        text = {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item { Text(history.notice, style = MaterialTheme.typography.bodySmall) }
                items(history.rows.size) { index ->
                    val row = history.rows[index]
                    Column {
                        Text(row.summary(), style = MaterialTheme.typography.labelMedium)
                        Text(me.rerere.rikkahub.childFinding(row), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = { androidx.compose.material3.TextButton(onClick = { open = false }) { Text("关闭") } },
    )
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun ToolDetailRow(tool: UIMessagePart.Tool, memory: TaskTreeMemory, owner: Uuid) {
    val key = "$owner:${tool.toolCallId}"
    val open = memory.openTools[key] == true
    val input = remember(tool.input) { formatToolInput(tool.input) }
    val output = remember(tool.output) { formatToolOutput(tool.output) }
    val running = !tool.isExecuted

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Surface(
            onClick = {
                if (open) memory.openTools.remove(key) else {
                    if (memory.openTools.size >= 64) memory.openTools.remove(memory.openTools.keys.first())
                    memory.openTools[key] = true
                }
            },
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = HugeIcons.Tools,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = MaterialTheme.colorScheme.secondary,
                )
                Text(
                    text = tool.toolName,
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = stringResource(
                        if (running) R.string.task_tree_state_running else R.string.task_tree_state_completed
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (running) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                )
                Icon(
                    imageVector = if (open) HugeIcons.ArrowUp01 else HugeIcons.ArrowDown01,
                    contentDescription = null,
                    modifier = Modifier.size(12.dp),
                    tint = MaterialTheme.colorScheme.outline,
                )
            }
        }
        if (open) {
            Column(
                modifier = Modifier.padding(start = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (input.isNotBlank()) {
                    CodeBlock(text = input, maxLines = 12)
                }
                if (output.isNotBlank()) {
                    CodeBlock(text = output, maxLines = 16, emphasized = true)
                }
                if (input.isBlank() && output.isBlank()) {
                    Text(
                        text = stringResource(R.string.task_tree_no_tools),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun CodeBlock(text: String, maxLines: Int, emphasized: Boolean = false) {
    var expanded by remember(text) { mutableStateOf(false) }
    var overflowing by remember(text) { mutableStateOf(false) }
    Surface(
        onClick = { if (overflowing) expanded = !expanded },
        color = if (emphasized) {
            MaterialTheme.colorScheme.surfaceContainerHigh
        } else {
            MaterialTheme.colorScheme.surfaceContainerHighest
        },
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = text,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                // 超出行数时点一下看全文，再点收起
                maxLines = if (expanded) Int.MAX_VALUE else maxLines,
                overflow = if (expanded) TextOverflow.Clip else TextOverflow.Ellipsis,
                onTextLayout = { layout -> if (!expanded) overflowing = layout.hasVisualOverflow },
                modifier = Modifier.fillMaxWidth(),
            )
            if (overflowing) {
                Text(
                    text = stringResource(
                        if (expanded) R.string.task_tree_collapse else R.string.task_tree_expand
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
private fun rememberTaskDotAnimationsEnabled(): Boolean {
    val resolver = LocalContext.current.contentResolver
    // Settings can notify before WindowManager updates ValueAnimator's in-process scale.
    fun readEnabled() =
        Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    var enabled by remember(resolver) { mutableStateOf(readEnabled()) }
    DisposableEffect(resolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                enabled = readEnabled()
            }
        }
        resolver.registerContentObserver(
            Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, observer,
        )
        enabled = readEnabled()
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    return enabled
}

@Composable
internal fun AgentStatusDot(
    state: String?,
    color: Color,
    animate: Boolean,
    config: TaskRippleSetting,
    availableDiameterDp: Float = 14f,
    isRoot: Boolean = false,
) {
    val running = state == SUB_AGENT_STATE_RUNNING
    val coreDp = config.coreDp.takeIf { it.isFinite() }?.coerceIn(4f, 8f) ?: TaskRippleMath.defaultCoreDp
    val outerDp = config.outerDp.takeIf { it.isFinite() }?.coerceIn(coreDp, 36f) ?: TaskRippleMath.defaultOuterDp
    val cycle = config.cycleMillis.coerceIn(800, 3000)
    val scale = TaskRippleMath.effectiveScale(config.scaleEnabled, config.scalePercent, outerDp, availableDiameterDp)
    val runningColor = config.coreColorRgb?.let { Color(it or 0xff000000.toInt()) } ?: color
    val waveColor = config.outerColorRgb?.let { Color(it or 0xff000000.toInt()) } ?: runningColor
    var lastWaveColor by remember { mutableStateOf(waveColor) }
    SideEffect { if (running) lastWaveColor = waveColor }
    val phase = remember { Animatable(0f) }
    val opacity = remember { Animatable(0f) }
    LaunchedEffect(state, animate, cycle) {
        when {
            !animate -> opacity.snapTo(0f)
            state == SUB_AGENT_STATE_RUNNING -> {
                while (true) {
                    // Also honor effective platform suppression (e.g. battery saver) without requesting frames.
                    if (!ValueAnimator.areAnimatorsEnabled()) {
                        opacity.snapTo(0f)
                        delay(250)
                        continue
                    }
                    opacity.snapTo(1f)
                    phase.snapTo(0f)
                    phase.animateTo(1f, tween(cycle, easing = LinearEasing))
                }
            }
            state == SUB_AGENT_STATE_COMPLETED && ValueAnimator.areAnimatorsEnabled() ->
                opacity.animateTo(0f, tween(180))
            else -> opacity.snapTo(0f)
        }
    }
    Canvas(Modifier.size(6.dp)) {
        if (animate && (running || state == SUB_AGENT_STATE_COMPLETED)) {
            val t = phase.value
            val alpha = TaskRippleMath.outerAlpha(t, config.startAlpha, config.halfwayRetention, config.fadeEnd) * opacity.value
            if (alpha > 0f) {
                val tint = if (running) waveColor else lastWaveColor
                val radius = (TaskRippleMath.diameterAt(t, coreDp, outerDp, scale) / 2f).dp.toPx()
                drawCircle(tint.copy(alpha = tint.alpha * alpha), radius)
            }
        }
        val centerDiameter = if (running) coreDp * scale else TaskRippleMath.defaultCoreDp
        val terminalRgb = if (isRoot) config.rootColorRgb else when (state) {
            SUB_AGENT_STATE_STOPPED -> config.stoppedColorRgb
            SUB_AGENT_STATE_COMPLETED -> config.completedColorRgb
            SUB_AGENT_STATE_FAILED -> config.failedColorRgb
            else -> null
        }
        val dotColor = if (running) runningColor else terminalRgb?.let { Color(it or 0xff000000.toInt()) } ?: color
        drawCircle(dotColor, (centerDiameter / 2f).dp.toPx())
    }
}

@Composable
private fun stateColor(state: String?): Color = when (state) {
    SUB_AGENT_STATE_RUNNING -> MaterialTheme.colorScheme.primary
    SUB_AGENT_STATE_COMPLETED -> MaterialTheme.colorScheme.tertiary
    SUB_AGENT_STATE_FAILED -> MaterialTheme.colorScheme.error
    else -> MaterialTheme.colorScheme.outline
}

@Composable
private fun StateBadge(state: String?) {
    val (label, color) = when (state) {
        SUB_AGENT_STATE_RUNNING -> stringResource(R.string.task_tree_state_running) to MaterialTheme.colorScheme.primary
        SUB_AGENT_STATE_COMPLETED -> stringResource(R.string.task_tree_state_completed) to MaterialTheme.colorScheme.tertiary
        SUB_AGENT_STATE_FAILED -> stringResource(R.string.task_tree_state_failed) to MaterialTheme.colorScheme.error
        SUB_AGENT_STATE_WAITING_APPROVAL -> "等待回答或审批" to MaterialTheme.colorScheme.primary
        SUB_AGENT_STATE_STOPPED -> "已停止" to MaterialTheme.colorScheme.outline
        else -> return
    }
    Text(
        text = label,
        style = MaterialTheme.typography.labelSmall,
        color = color,
    )
}

private fun formatToolInput(raw: String): String {
    if (raw.isBlank()) return ""
    val element = runCatching { Json.parseToJsonElement(raw) }.getOrNull() ?: return raw
    return runCatching {
        JsonInstantPretty.encodeToString(JsonElement.serializer(), element)
    }.getOrDefault(raw)
}

private fun formatToolOutput(parts: List<UIMessagePart>): String {
    val text = parts.filterIsInstance<UIMessagePart.Text>()
        .joinToString("\n") { it.text }
        .trim()
    if (text.isEmpty()) return ""
    val obj = runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return text
    val exitCode = (obj["exitCode"] as? JsonPrimitive)?.contentOrNull
    val stdout = (obj["stdout"] as? JsonPrimitive)?.contentOrNull
    if (stdout != null) {
        return buildString {
            if (exitCode != null) appendLine("exit $exitCode")
            append(stdout.trim())
        }.trim()
    }
    return formatToolInput(text)
}
