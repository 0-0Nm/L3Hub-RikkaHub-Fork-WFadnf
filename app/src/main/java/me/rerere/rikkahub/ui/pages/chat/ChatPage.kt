package me.rerere.rikkahub.ui.pages.chat

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.ui.layout.layout
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import me.rerere.rikkahub.data.agentlab.AlbpMcp
import me.rerere.rikkahub.data.agentlab.WorkspaceOffer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.adaptive.currentWindowDpSize
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import me.rerere.rikkahub.ui.hooks.STOP_GUARD_KEY
import me.rerere.rikkahub.ui.hooks.SUGGESTION_GUARD_KEY
import me.rerere.rikkahub.ui.hooks.rememberSharedPreferenceBoolean
import me.rerere.rikkahub.ui.hooks.SuggestionDraft
import me.rerere.rikkahub.ui.hooks.SuggestionUndo
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.ui.components.AnimatedAlertDialog
import me.rerere.ui.components.RikkaConfirmDialog
import me.rerere.ui.toast.ToastType
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.CancellationException
import me.rerere.rikkahub.data.agentlab.SourceGesture
import me.rerere.rikkahub.data.agentlab.EditPreview
import me.rerere.rikkahub.data.agentlab.AlbpMcp as SourceMcp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelType
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.Flowchart01
import me.rerere.hugeicons.stroke.Folder01
import me.rerere.hugeicons.stroke.FolderAdd
import me.rerere.hugeicons.stroke.Layers01
import me.rerere.hugeicons.stroke.LeftToRightListBullet
import me.rerere.hugeicons.stroke.Menu03
import me.rerere.hugeicons.stroke.MoreVertical
import me.rerere.hugeicons.stroke.PencilEdit01
import me.rerere.hugeicons.stroke.Share04
import me.rerere.hugeicons.stroke.Tick01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.ai.transformers.collectLorebookInjections
import me.rerere.rikkahub.data.datastore.BackgroundEffectType
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.effectiveBackgroundEffect
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.datastore.getSelectedASRProvider
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Avatar
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.requestFailure
import me.rerere.rikkahub.data.model.Folder
import me.rerere.rikkahub.data.model.GuidanceMode
import me.rerere.rikkahub.data.model.TodoItem
import me.rerere.rikkahub.data.model.relayReviewLabel
import me.rerere.rikkahub.data.model.executionSummary
import me.rerere.rikkahub.data.model.effectiveContextWindow
import me.rerere.rikkahub.data.ai.tools.Candidate
import me.rerere.rikkahub.data.ai.tools.HandoverCandidates
import me.rerere.rikkahub.data.ai.tools.relayUsers
import me.rerere.rikkahub.data.model.isAwaitingToolApproval
import me.rerere.rikkahub.data.model.isContextLimitReached
import me.rerere.rikkahub.data.model.lastContextTokens
import me.rerere.rikkahub.data.model.liveGuidanceEntries
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.service.BackgroundShellStatus
import me.rerere.rikkahub.service.ChatError
import me.rerere.rikkahub.service.END_REVIEW
import me.rerere.rikkahub.service.reviewTarget
import me.rerere.rikkahub.service.SessionActivity
import me.rerere.rikkahub.ui.components.ai.BackgroundTasksContent
import me.rerere.rikkahub.ui.components.ai.BackgroundTasksSheet
import me.rerere.rikkahub.ui.components.ai.BusySendDialog
import me.rerere.rikkahub.ui.components.ai.ChatAttachmentPickerActions
import me.rerere.rikkahub.ui.components.ai.ChatInput
import me.rerere.rikkahub.ui.components.ai.ChatTopBarCapsule
import me.rerere.rikkahub.ui.components.ai.FilesPicker
import me.rerere.rikkahub.ui.components.ai.ModelListContent
import me.rerere.rikkahub.ui.components.ai.ModelListSheet
import me.rerere.rikkahub.ui.components.ai.SearchMode
import me.rerere.rikkahub.ui.components.ai.chatInputHaze
import me.rerere.rikkahub.ui.components.ui.ColumnResizeHandle
import me.rerere.rikkahub.ui.components.ai.completion.WorkspaceCompletionProvider
import me.rerere.rikkahub.ui.components.ai.rememberChatAttachmentPickerActions
import me.rerere.rikkahub.ui.components.ai.rememberModelListState
import me.rerere.rikkahub.ui.components.message.ConversationUsageDetails
import me.rerere.rikkahub.ui.components.message.tools.LocalToolDetailHost
import me.rerere.rikkahub.ui.components.message.tools.ToolDetailHostState
import me.rerere.rikkahub.service.indexAsks
import me.rerere.rikkahub.service.askTurns
import me.rerere.rikkahub.service.AskTurn
import me.rerere.rikkahub.ui.components.message.AskFocus409
import me.rerere.rikkahub.ui.components.message.LocalAskFocus409
import me.rerere.rikkahub.ui.context.LocalASRState
import me.rerere.rikkahub.ui.components.message.EditedFilesList
import me.rerere.rikkahub.ui.components.message.LocalTurnChangesInSidePanel
import me.rerere.rikkahub.ui.components.message.LocalConversationStatusInSidePanel
import me.rerere.rikkahub.ui.components.message.CurrentPlanOverlay
import me.rerere.rikkahub.ui.components.message.editedFilesIn
import me.rerere.rikkahub.ui.components.message.usageTokenSpeed
import me.rerere.rikkahub.ui.components.ui.AutoAIIcon
import me.rerere.rikkahub.ui.components.ui.SlideOverDrawer
import me.rerere.rikkahub.ui.components.ui.UIAvatar
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.context.Navigator
import me.rerere.rikkahub.ui.hooks.ChatInputState
import me.rerere.rikkahub.ui.hooks.BusyComposerAction
import me.rerere.rikkahub.ui.hooks.busyComposerAction
import me.rerere.rikkahub.ui.hooks.ComposerSendSnapshot
import me.rerere.rikkahub.ui.hooks.EditStateContent
import me.rerere.rikkahub.ui.hooks.useEditState
import me.rerere.rikkahub.ui.terminal.IconButton
import me.rerere.rikkahub.ui.terminal.TextButton
import me.rerere.rikkahub.ui.terminal.TopAppBar
import me.rerere.rikkahub.ui.theme.LocalUiSlots
import me.rerere.rikkahub.ui.theme.LocalFullWidthComponents
import me.rerere.rikkahub.ui.theme.adaptiveHorizontalPaddingValue
import me.rerere.rikkahub.ui.theme.appButtonShadow
import me.rerere.rikkahub.ui.theme.rememberSlideSpec
import me.rerere.rikkahub.utils.base64Decode
import me.rerere.rikkahub.utils.navigateToChatPage
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import org.koin.core.parameter.parametersOf
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds
import kotlin.uuid.Uuid

@Composable
private fun ReviewExit(vm: ChatVM, shown: Conversation, nav: Navigator, target: me.rerere.rikkahub.service.ReviewTarget) {
    val route = nav.topChat() ?: return
    if (route.id != shown.id.toString()) return
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val toaster = LocalToaster.current
    val attached = remember(route, lifecycle) { java.util.concurrent.atomic.AtomicBoolean(false) }
    var prompt by remember(route, lifecycle) { mutableStateOf<Any?>(null) }
    DisposableEffect(attached) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) prompt = null
        }
        lifecycle.addObserver(observer)
        attached.set(true)
        onDispose {
            attached.set(false)
            lifecycle.removeObserver(observer)
        }
    }
    fun current() = attached.get() && nav.topChat() === route &&
        lifecycle.currentState == androidx.lifecycle.Lifecycle.State.RESUMED && vm.conversation.value === shown

    androidx.compose.material3.FilledTonalButton(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth().heightIn(min = 48.dp),
        shape = MaterialTheme.shapes.medium,
        onClick = { if (prompt == null && current()) prompt = Any() },
    ) {
        Column {
            val warning = if (target.reply.getTools().any { it.localStop == me.rerere.ai.ui.ToolStop.UNCONFIRMED })
                "结果未知，请先核对原操作" else target.reason
            Text(warning, style = MaterialTheme.typography.bodyMedium)
            Text("核对后结束本轮…", style = MaterialTheme.typography.titleSmall)
        }
    }
    val attempt = prompt ?: return
    androidx.compose.runtime.key(attempt) {
        fun dismiss() { if (prompt === attempt) prompt = null }
        androidx.compose.ui.window.Dialog(onDismissRequest = { dismiss() }) {
            androidx.compose.material3.Surface(shape = MaterialTheme.shapes.large) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp)) {
                    Text("结束本轮？", style = MaterialTheme.typography.titleLarge)
                    Text(target.reason, modifier = Modifier.padding(vertical = 12.dp))
                    Text("请先到目标端核对原操作。只在本机结束，不重试，不代表操作成功，不恢复旧队列。保留原记录、草稿和附件。")
                    androidx.compose.material3.TextButton(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        onClick = { dismiss() },
                    ) { Text("取消，继续核对") }
                    androidx.compose.material3.Button(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        onClick = {
                            if (prompt === attempt) {
                                dismiss()
                                if (current() && vm.endReviewedBatch(shown, listOf(UIMessagePart.Text(END_REVIEW)))) {
                                    toaster.show("本机已结束本轮，未重试；旧队列仍暂停")
                                } else if (attached.get() && nav.topChat() === route) {
                                    toaster.show("会话有变化或正忙，未结束；请重新核对", type = ToastType.Error)
                                }
                            }
                        },
                    ) { Text(END_REVIEW) }
                }
            }
        }
    }
}

@Composable
fun ChatPage(id: Uuid, text: String?, files: List<Uri>, nodeId: Uuid? = null) {
    val vm: ChatVM = koinViewModel(
        parameters = {
            parametersOf(id.toString())
        }
    )
    val filesManager: FilesManager = koinInject()
    val navController = LocalNavController.current
    val scope = rememberCoroutineScope()

    val setting by vm.settings.collectAsStateWithLifecycle()
    val conversation by vm.conversation.collectAsStateWithLifecycle()
    val conversationId = conversation.id
    val loadingJob by vm.conversationJob.collectAsStateWithLifecycle()
    val processingStatus by vm.processingStatus.collectAsStateWithLifecycle()
    val committedModel by vm.currentChatModel.collectAsStateWithLifecycle()
    val currentChatModel = vm.pendingModel ?: committedModel
    val assistant by vm.assistant.collectAsStateWithLifecycle()
    val errors by vm.errors.collectAsStateWithLifecycle()

    val folders by vm.folders.collectAsStateWithLifecycle()
    val folderBinding by vm.folderWorkspaceBinding.collectAsStateWithLifecycle()
    // 文件夹绑了工作区时，工作区入口只展示这份绑定，改要去抽屉的文件夹菜单里改。
    // 子代理会话自己没有分组，工作区来自父会话的文件夹，那个文件夹可能属于别的助手、这里查不到名字，
    // 所以空串表示「被文件夹接管，但名字未知」
    val folderWorkspaceName = remember(conversation.folderId, folders, folderBinding, conversation.config?.relayIsolated) {
        val ownFolder = folders.firstOrNull { it.id == conversation.folderId && conversation.config?.relayIsolated != true }
        when {
            ownFolder != null && ownFolder.allWorkspaceIds.isNotEmpty() -> ownFolder.name
            folderBinding.isNotEmpty -> ""
            else -> null
        }
    }
    // 竖屏的侧边栏：自己画的滑入抽屉（见 SlideOverDrawer），不用 Material 那个会回弹的弹簧
    var drawerOpen by rememberSaveable { mutableStateOf(false) }
    val drawerSlideSpec = rememberSlideSpec<Float>(animated = !setting.displaySetting.disableAnimations)
    // 背景层（AssistantBackground）单独一份 Haze 源：抽屉和浮层的玻璃都取它，
    // 取聊天列表会把正文一起糊进来。提到这一层是为了抽屉也拿得到
    val backgroundHazeState = rememberHazeState()
    val softwareKeyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val density = LocalDensity.current
    val imeVisible = WindowInsets.ime.getBottom(density) > 0
    LaunchedEffect(imeVisible) {
        if (!imeVisible) {
            focusManager.clearFocus(force = true)
        }
    }

    // 抽屉开着时接管返回键
    BackHandler(enabled = drawerOpen) {
        drawerOpen = false
    }

    // Clear input focus so popup transitions cannot reopen the keyboard.
    LaunchedEffect(drawerOpen) {
        if (drawerOpen) {
            focusManager.clearFocus(force = true)
            softwareKeyboardController?.hide()
        }
    }

    val windowDpSize = currentWindowDpSize()
    // 横屏三栏：宽度够同时放下聊天区和左右两列才启用（见 ChatSidePanel.kt）
    val threePaneLayout = windowDpSize.width > windowDpSize.height && windowDpSize.width >= 600.dp
    // 左栏在横屏里是一列，不是抽屉：默认展开，顶栏的菜单按钮负责收合
    var sidebarOpen by rememberSaveable { mutableStateOf(true) }
    // 横屏三栏的列宽：拖分隔条改，关掉页面重进还在
    var sidebarWidthDp by rememberSaveable { mutableStateOf(LANDSCAPE_SIDEBAR_WIDTH.value) }
    var chatWidthDp by rememberSaveable { mutableStateOf(0f) }
    var sidebarResizing by remember { mutableStateOf(false) }
    // 转进横屏时把模态抽屉收掉，免得转回竖屏后它还开着（#1304）
    LaunchedEffect(threePaneLayout) {
        if (threePaneLayout && drawerOpen) {
            drawerOpen = false
        }
    }

    val openSettingsFromDrawer: () -> Unit = {
        // 不先收抽屉：设置页整屏盖上来时它跟着一起退场，
        // 先滑回去再推设置页等于两段动画，反而拖
        navController.navigate(Screen.Setting)
    }
    val startNewChat: () -> Unit = {
        // 横屏三栏没有模态抽屉可收；竖屏收一下，免得新会话页还被挡着
        if (!threePaneLayout) drawerOpen = false
        val owner = conversation.assistantId
        scope.launch {
            vm.prepareNewChat(owner)
            if (vm.conversation.value.assistantId == owner) navigateToChatPage(navController, Uuid.random())
        }
    }

    val startVoiceMode = rememberVoiceModeStarter(vm, setting)

    val inputState = vm.inputState

    // 初始化输入状态（处理传入的 files 和 text 参数）
    DisposableEffect(vm) { onDispose { vm.saveComposer() } }
    LaunchedEffect(vm) {
        androidx.compose.runtime.snapshotFlow { inputState.isEditing() to inputState.textContent.text.toString() }
            .collectLatest { (editing, value) ->
                if (!editing) {
                    if (value.isNotBlank()) kotlinx.coroutines.delay(250)
                    vm.saveComposer()
                }
            }
    }
    LaunchedEffect(vm, files, text) {
        if (!vm.acceptExternalInput()) return@LaunchedEffect
        if (files.isNotEmpty()) {
            val localFiles = filesManager.createChatFilesByContents(files)
            val contentTypes = files.mapNotNull { file ->
                filesManager.getFileMimeType(file)
            }
            val parts = buildList {
                localFiles.forEachIndexed { index, file ->
                    val type = contentTypes.getOrNull(index)
                    if (type?.startsWith("image/") == true) {
                        add(UIMessagePart.Image(url = file.toString()))
                    } else if (type?.startsWith("video/") == true) {
                        add(UIMessagePart.Video(url = file.toString()))
                    } else if (type?.startsWith("audio/") == true) {
                        add(UIMessagePart.Audio(url = file.toString()))
                    }
                }
            }
            inputState.messageContent = parts
        }
        text?.base64Decode()?.let { decodedText ->
            if (decodedText.isNotEmpty()) {
                if (decodedText != inputState.textContent.text.toString()) inputState.appendText(decodedText)
            }
        }
    }

    val chatListState = rememberLazyListState()
    LaunchedEffect(nodeId, conversation.messageNodes.size) {
        if (!vm.chatListInitialized && conversation.messageNodes.isNotEmpty()) {
            if (nodeId != null) {
                val index = conversation.messageNodes.indexOfFirst { it.id == nodeId }
                if (index >= 0) {
                    chatListState.scrollToItem(index)
                }
            } else {
                chatListState.requestScrollToItem(conversation.currentMessages.size + 5)
            }
            vm.chatListInitialized = true
        }
    }

    // 横屏的工具调用详情：挂在页面最外层，从右侧滑入，不另开窗口
    val toolDetailHost = remember { ToolDetailHostState() }
    Box(modifier = Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalToolDetailHost provides toolDetailHost) {
        if (threePaneLayout) {
            val baseDensity = LocalDensity.current
            // 横屏三栏：整块缩到 75%。三列并排后每列都只剩竖屏的三分之一宽，
            // 字号、行高、控件一起缩，信息量才塞得回去
            CompositionLocalProvider(
                LocalDensity provides Density(
                    density = baseDensity.density * LANDSCAPE_UI_SCALE,
                    fontScale = baseDensity.fontScale,
                ),
            ) {
                // 三列在缩放后的坐标系里量：整块窗口先除回 0.75
                val totalWidth = windowDpSize.width / LANDSCAPE_UI_SCALE
                val maxChatWidth = (totalWidth - (if (sidebarOpen) sidebarWidthDp else 0f).dp - 260.dp)
                    .coerceAtLeast(320.dp)
                // 中列默认按窗口比例，拖过以后按拖出来的宽度
                val chatWidth = (if (chatWidthDp > 0f) chatWidthDp.dp else (totalWidth * 0.4f))
                    .coerceIn(320.dp, maxChatWidth)
                Row(modifier = Modifier.fillMaxSize()) {
                    // 左栏：原来的抽屉内容，横屏里并排放，宽度动画负责开合
                    val sidebarSlideSpec = rememberSlideSpec<Dp>(
                        animated = !setting.displaySetting.disableAnimations,
                    )
                    val sidebarWidth by animateDpAsState(
                        targetValue = if (sidebarOpen) sidebarWidthDp.dp else 0.dp,
                        // 拖动时不要弹簧，手柄和边缘之间不能有一帧的滞后
                        animationSpec = if (sidebarResizing) {
                            snap()
                        } else {
                            sidebarSlideSpec
                        },
                        label = "chatSidebarWidth",
                    )
                    if (sidebarWidth > 0.dp) {
                        Box(
                            modifier = Modifier
                                .width(sidebarWidth)
                                .fillMaxHeight()
                                .clipToBounds(),
                        ) {
                            ChatDrawerContent(
                                navController = navController,
                                currentConversationId = conversationId,
                                vm = vm,
                                settings = setting,
                                onNewChat = startNewChat,
                                onOpenSettings = openSettingsFromDrawer,
                                // 不传 onCloseDrawer：点会话时左栏要留着，它是常驻列不是抽屉
                                avatarHero = sidebarOpen,
                                settledOpen = sidebarOpen && !sidebarResizing && sidebarWidth == sidebarWidthDp.dp,
                                hazeState = backgroundHazeState,
                                widthOverride = sidebarWidthDp.dp,
                            )
                        }
                        ColumnResizeHandle(
                            onDrag = { delta ->
                                sidebarWidthDp = (sidebarWidthDp + delta.value).coerceIn(200f, 440f)
                            },
                            onDragStart = { sidebarResizing = true },
                            onDragEnd = { sidebarResizing = false },
                        )
                    }
                    ChatPageContent(
                        onStartVoiceMode = startVoiceMode,
                        onCreateNewChat = startNewChat,
                        inputState = inputState,
                        loadingJob = loadingJob,
                        processingStatus = processingStatus,
                        setting = setting,
                        conversation = conversation,
                        folderWorkspaceName = folderWorkspaceName,
                        navController = navController,
                        vm = vm,
                        chatListState = chatListState,
                        assistant = assistant,
                        currentChatModel = currentChatModel,
                        threePane = true,
                        sidebarOpen = sidebarOpen,
                        drawerOpen = false,
                        onOpenSidebar = { sidebarOpen = !sidebarOpen },
                        chatWidth = chatWidth,
                        onChatResize = { delta ->
                            val maxChat = (totalWidth - (if (sidebarOpen) sidebarWidthDp else 0f).dp - 260.dp)
                                .coerceAtLeast(320.dp)
                            // 读状态本身，不读这一帧的 chatWidth：一次手势里可能连来好几个事件
                            val current = if (chatWidthDp > 0f) chatWidthDp.dp else (totalWidth * 0.4f)
                            chatWidthDp = (current + delta).coerceIn(320.dp, maxChat).value
                        },
                        backgroundHazeState = backgroundHazeState,
                        errors = errors,
                        onDismissError = { vm.dismissError(it) },
                        onClearAllErrors = { vm.clearAllErrors() },
                    )
                }
            }
        } else {
            SlideOverDrawer(
                open = drawerOpen,
                onOpenChange = { drawerOpen = it },
                animationSpec = drawerSlideSpec,
                sheet = { settled ->
                    ChatDrawerContent(
                        navController = navController,
                        currentConversationId = conversationId,
                        vm = vm,
                        settings = setting,
                        onNewChat = startNewChat,
                        onOpenSettings = openSettingsFromDrawer,
                        onCloseDrawer = { drawerOpen = false },
                        // 收起状态的抽屉在屏幕外，这时别让头像参与转场
                        avatarHero = drawerOpen,
                        settledOpen = settled,
                        hazeState = backgroundHazeState,
                    )
                },
            ) {
                ChatPageContent(
                    onStartVoiceMode = startVoiceMode,
                    onCreateNewChat = startNewChat,
                    inputState = inputState,
                    loadingJob = loadingJob,
                    processingStatus = processingStatus,
                    setting = setting,
                    conversation = conversation,
                    folderWorkspaceName = folderWorkspaceName,
                    navController = navController,
                    vm = vm,
                    chatListState = chatListState,
                    assistant = assistant,
                    currentChatModel = currentChatModel,
                    threePane = false,
                    sidebarOpen = drawerOpen,
                    drawerOpen = drawerOpen,
                    onOpenSidebar = { drawerOpen = true },
                    backgroundHazeState = backgroundHazeState,
                    errors = errors,
                    onDismissError = { vm.dismissError(it) },
                    onClearAllErrors = { vm.clearAllErrors() },
                )
            }
        }
        }
        ToolDetailSidePanel(host = toolDetailHost)
    }
}

@Composable
private fun ChatPageContent(
    onStartVoiceMode: () -> Unit,
    onCreateNewChat: () -> Unit,
    inputState: ChatInputState,
    loadingJob: Job?,
    processingStatus: String? = null,
    setting: Settings,
    conversation: Conversation,
    // 文件夹绑了工作区时传文件夹名：工作区入口只展示这份绑定（见 ChatPage 顶部）
    folderWorkspaceName: String?,
    // 横屏三栏：中间是聊天区，右栏是标签页式的看板（见 ChatSidePanel.kt）
    threePane: Boolean,
    sidebarOpen: Boolean,
    drawerOpen: Boolean,
    onOpenSidebar: () -> Unit,
    // 中列宽度：横屏三栏时定宽，收起左栏时中列左移、右栏变宽；null 表示没有右栏，中列吃满全宽
    chatWidth: Dp? = null,
    // 拖动中列与右栏之间的分隔条
    onChatResize: (Dp) -> Unit = {},
    navController: Navigator,
    vm: ChatVM,
    chatListState: LazyListState,
    assistant: Assistant,
    currentChatModel: Model?,
    errors: List<ChatError>,
    onDismissError: (Uuid) -> Unit,
    onClearAllErrors: () -> Unit,
    // 背景层的 Haze 源：抽屉和浮层共用，见 ChatPage 里的注释
    backgroundHazeState: HazeState,
) {
    val scope = rememberCoroutineScope()
    val sessionActivity by vm.sessionActivity.collectAsStateWithLifecycle()
    val liveGuidanceClaims by vm.liveGuidanceClaims.collectAsStateWithLifecycle()
    val liveGuidanceEntries = conversation.config?.liveGuidanceEntries().orEmpty()
    val liveGuidanceSwipeIds = liveGuidanceClaims?.let { claims ->
        liveGuidanceEntries.filter { it.isAwaitingOutput(claims.runId) && it.id !in claims.ids }
            .map { it.id }.toSet()
    }.orEmpty()
    // 顶栏胶囊的文件夹选单：按会话自己的助手取，不看抽屉里当前选中的助手
    val conversationFolders by vm.folders.collectAsStateWithLifecycle()
    val toaster = LocalToaster.current
    val context = LocalContext.current
    val workspaceRepository: WorkspaceRepository = koinInject()
    val labService: me.rerere.rikkahub.service.ChatService = koinInject()
    var labDialog by remember(conversation.id) { mutableStateOf(false) }
    val invitations by labService.workspaceInvitations.collectAsStateWithLifecycle()
    val invitation = invitations[conversation.id]
    LaunchedEffect(invitation) { if (invitation?.intent != null) labDialog = true }
    if (labDialog) androidx.compose.runtime.key(conversation.id) {
        val labScope = rememberCoroutineScope()
        var busy by remember { mutableStateOf(false) }
        var result by remember { mutableStateOf("") }
        val id = conversation.id
        var path by remember { mutableStateOf("") }
        var draft by remember { mutableStateOf("") }
        var verify by remember { mutableStateOf<Triple<String, Long, String>?>(null) }
        var directory by remember { mutableStateOf<me.rerere.rikkahub.data.agentlab.CatalogSnapshot?>(null) }
        var offer by remember { mutableStateOf<WorkspaceOffer?>(null) }
        var preview by remember { mutableStateOf("") }
        var refresh by remember { mutableStateOf(0) }
        LaunchedEffect(id, busy, refresh) {
            preview = ""
            if (!busy) preview = try { labService.studioRequestPreview(id) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { "身份、配对或连接未核实，请检查设置。" }
        }
        fun action(block: suspend () -> String) {
            if (busy) return
            busy = true
            offer = null
            directory = null
            result = "正在核对…"
            labScope.launch {
                try { result = block() }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { result = "未核实，请检查身份或未决操作。新建、编辑或快照结果未知时仅点核对 READY 查原操作，不重发。" }
                finally { busy = false }
            }
        }
        androidx.compose.material3.AlertDialog(
            properties = androidx.compose.ui.window.DialogProperties(securePolicy = androidx.compose.ui.window.SecureFlagPolicy.SecureOn),
            onDismissRequest = { labDialog = false },
            title = { Text(if (conversation.parentConversationId == null) "Lab · 主会话" else "Lab · 子会话") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("源码工作区申请 · 只读预检")
                Text("预检不签票。已登记 WORKER 可手动申请或开启一次模型提议；不代办、不启动模型。")
                Text(preview.ifEmpty { "正在核对本机状态…" })
                TextButton(enabled = !busy, onClick = { offer = null; directory = null; refresh++ }) { Text("刷新预检快照") }
                if (conversation.parentConversationId != null) {
                    TextButton(enabled = !busy, onClick = {
                        val reader = me.rerere.rikkahub.data.agentlab.ReadOwner.current()
                        action {
                            val checked = labService.refreshLabDirectory(id, requireNotNull(reader))
                            directory = checked.second
                            checked.first
                        }
                    }) { Text("核对 READY 授权 / 刷新工程目录") }
                    OutlinedTextField(path, { path = it }, enabled = !busy, singleLine = true, label = { Text("工程相对路径，如 src/Main.kt") })
                    OutlinedTextField(draft, { draft = it; verify = null }, enabled = !busy, maxLines = 6,
                        label = { Text("新文件正文 · 最多 4096 码点，可先填写再核验") })
                    directory?.let { snapshot -> androidx.compose.runtime.key(snapshot) {
                        var confirming by remember { mutableStateOf<Pair<String, String>?>(null) }
                        val page = snapshot.page
                        LaunchedEffect(snapshot) {
                            while (snapshot.valid()) kotlinx.coroutines.delay(150)
                            if (directory === snapshot) directory = null
                        }
                        LaunchedEffect(snapshot, page) {
                            if (page == null) return@LaunchedEffect
                            while (snapshot.valid()) {
                                kotlinx.coroutines.delay(200)
                                if (!kotlinx.coroutines.withContext(Dispatchers.IO) {
                                        runCatching { page.recheck() }.getOrDefault(false)
                                    }) break
                                kotlinx.coroutines.delay(600)
                            }
                            if (directory === snapshot) directory = null
                        }
                        fun send(gesture: SourceGesture) = action {
                            val checked = labService.refreshLabDirectory(id, snapshot.session, gesture)
                            directory = checked.second
                            if (!gesture.localSlice) checked.first
                            else if (checked.second?.page?.localSlice != true) "未核实，预览已失效。"
                            else if (page?.localSlice == true) "本次重读与上次范围一致。" else "仅读取所选文件开头。"
                        }
                        Text(snapshot.display())
                        if (snapshot.valid()) {
                            if (page == null && snapshot.canListForModel()) {
                                val model = currentChatModel
                                val stored = remember(snapshot, conversation, setting) {
                                    labService.directorySettings(conversation, setting)
                                }
                                val endpoint = remember(model, setting.providers) {
                                    model?.let { me.rerere.rikkahub.data.agentlab.DirectoryEndpoint.select(it, setting.providers) }
                                }
                                Text("模型独立一轮 · 默认关闭。仅发送固定问题和本版本全部相对文件名（名称也可能敏感）。不发源码正文、聊天或授权信息，不写工程，不恢复任务。")
                                if (stored == null || model == null || endpoint == null) {
                                    Text("请先选择支持工具的单密钥 HTTPS Chat Completions 模型；仅直连，不支持自定义参数、应用代理或内置工具。")
                                } else androidx.compose.runtime.key(model, endpoint, conversation, setting) {
                                    var selected by remember { mutableStateOf(false) }
                                    var approved by remember { mutableStateOf(false) }
                                    Text("当前任务 ${snapshot.pin.run.attempt.task} · WORKER ${conversation.assistantId}\n工程 ${snapshot.projectId} v${snapshot.version}\n目标 ${endpoint.label}\n问题：根据目录概述工程结构。最多两次请求，服务方可能留存。")
                                    if (!selected) TextButton(enabled = !busy, onClick = { selected = true }) {
                                        Text("选择上述任务、工程和模型 · 范围仅文件名")
                                    } else {
                                        if (!approved) TextButton(enabled = !busy, onClick = { approved = true }) {
                                            Text("确认本次范围（尚不发送）")
                                        } else TextButton(enabled = !busy, onClick = {
                                            approved = false
                                            selected = false
                                            action {
                                                try { "模型答复（仅本页，内容不可信）\n" +
                                                    labService.askDirectory(conversation, stored, model, endpoint, snapshot) }
                                                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                                                catch (_: Exception) { "独立轮已停止或未核实。请求可能已发出，不自动重试。" }
                                            }
                                        }) { Text("主动发送下一轮 · 仅 lab_list") }
                                        TextButton(onClick = { approved = false; selected = false }) { Text("取消选择") }
                                    }
                                }
                            }
                            if (snapshot.sliceEligible() && page != null && (page.files != null || page.localSlice)) {
                                val destination = currentChatModel?.let {
                                    me.rerere.rikkahub.data.agentlab.DirectoryEndpoint.select(it, setting.providers)
                                }
                                Text("单文件 · 本机只读，模型发送已关闭。无法核实服务方不留存正文。")
                                Text("候选目标（未调用）：${destination?.label ?: "无可用独立模型"}\n实际发送给模型：无。")
                                if (page.localSlice) {
                                    val count = page.body.codePointCount(0, page.body.length)
                                    Text("${page.filename} · v${snapshot.version} · 码点 [0, $count) · ${page.body.toByteArray().size} 字节" +
                                        if (page.next == null) " · 已到文件末尾" else " · 后续未读取")
                                    Text(page.body, softWrap = true, maxLines = Int.MAX_VALUE)
                                    TextButton(enabled = !busy, onClick = {
                                        send(SourceGesture(snapshot, "lab_read", page.filename, localSlice = true))
                                    }) { Text("重读同一范围并逐字核对") }
                                    TextButton(onClick = { directory = null }) { Text("关闭并丢弃预览") }
                                } else {
                                    Text("选一个文件，只读开头最多 ${me.rerere.rikkahub.data.agentlab.LocalSlice.LIMIT} 个 Unicode 码点，不续页。")
                                    for (name in page.files.orEmpty()) TextButton(enabled = !busy, onClick = {
                                        send(SourceGesture(snapshot, "lab_read", name, localSlice = true))
                                    }) { Text("本地预览 · $name") }
                                }
                            }
                            if ("lab_list" in snapshot.scope) TextButton(onClick = {
                                send(SourceGesture(snapshot, "lab_list"))
                            }) { Text("列出文件 / 新建前查重") }
                            if (page?.localSlice != true && "lab_read" in snapshot.scope) TextButton(enabled = SourceMcp.pathAllowed(path), onClick = {
                                send(SourceGesture(snapshot, "lab_read", path))
                            }) { Text("读取首页 / 读回核对") }
                            if ("lab_search" in snapshot.scope) {
                                var query by remember { mutableStateOf("") }
                                OutlinedTextField(query, { query = it }, singleLine = true, label = { Text("单行搜索 · 区分大小写") })
                                TextButton(enabled = SourceMcp.queryAllowed(query), onClick = {
                                    send(SourceGesture(snapshot, "lab_search", draft = query))
                                }) { Text("搜索工程 · 最多 40 行") }
                            }
                            if ("lab_diff" in snapshot.scope) TextButton(enabled = SourceMcp.pathAllowed(path), onClick = {
                                send(SourceGesture(snapshot, "lab_diff", path))
                            }) { Text("与该路径初始基线比较") }
                            if ("lab_submit" in snapshot.scope) {
                                var confirmDelivery by remember(snapshot) { mutableStateOf(false) }
                                TextButton(enabled = !busy, onClick = { confirmDelivery = true }) { Text("预览交付 v${snapshot.version}…") }
                                if (confirmDelivery) androidx.compose.material3.AlertDialog(
                                    properties = androidx.compose.ui.window.DialogProperties(securePolicy = androidx.compose.ui.window.SecureFlagPolicy.SecureOn),
                                    onDismissRequest = { confirmDelivery = false },
                                    title = { Text("向 Lab 提交此版本？") },
                                    text = { Text("工程 ${snapshot.projectId}\nv${snapshot.version} · ${snapshot.revisionId}\n" +
                                        "声明：${SourceMcp.declaration(snapshot.version)}\n" +
                                        "Lab 固定该版本快照，编号以核实结果为准。不含本页未保存草稿，不发送给模型，不永久冻结，不代表验收。") },
                                    confirmButton = { TextButton(enabled = !busy, onClick = {
                                        confirmDelivery = false
                                        if (snapshot.valid()) send(SourceGesture(snapshot, "lab_submit", confirmedSubmit = true))
                                    }) { Text("确认提交一次") } },
                                    dismissButton = { TextButton(onClick = { confirmDelivery = false }) { Text("取消") } })
                            }
                            if ("lab_checkpoint" in snapshot.scope) {
                                var prompt by remember { mutableStateOf(false) }
                                TextButton(onClick = { prompt = true }) { Text("创建或复用快照…") }
                                if (prompt) androidx.compose.material3.AlertDialog(
                                    properties = androidx.compose.ui.window.DialogProperties(securePolicy = androidx.compose.ui.window.SecureFlagPolicy.SecureOn),
                                    onDismissRequest = { prompt = false },
                                    title = { Text("确认不可变快照？") },
                                    text = { Text("${snapshot.projectId} · v${snapshot.version}\n备注：Studio checkpoint。不是永久冻结，不提交交付，工程仍可编辑。") },
                                    confirmButton = { TextButton(onClick = {
                                        prompt = false
                                        if (snapshot.valid()) send(SourceGesture(snapshot, "lab_checkpoint", confirmedCheckpoint = true))
                                    }) { Text("确认快照") } },
                                    dismissButton = { TextButton(onClick = { prompt = false }) { Text("取消") } })
                            }
                            val files = page?.files
                            if (files != null && "lab_write" in snapshot.scope && "lab_read" in snapshot.scope) {
                                val allowed = SourceMcp.pathAllowed(path) && SourceMcp.validDraft(draft) && files.size < 32 &&
                                    files.none { it == path || it.startsWith("$path/") || path.startsWith("$it/") }
                                val target = confirming
                                if (allowed && target != null && target == (path to draft)) {
                                    Text("仅新建，不覆盖 · ${snapshot.projectId} v${snapshot.version}\n$path · ${draft.toByteArray().size} 字节\n$draft")
                                    TextButton(onClick = {
                                        if (target == (path to draft) && snapshot.valid()) {
                                            verify = Triple(snapshot.projectId, snapshot.version + 1, target.first)
                                            send(SourceGesture(snapshot, "lab_write", target.first, draft = target.second))
                                        }
                                    }) { Text("确认新建此文件") }
                                } else TextButton(enabled = allowed, onClick = { confirming = path to draft }) { Text("预览新建目标") }
                            }
                            if (page != null && !page.localSlice) {
                                Text(when (page.tool) {
                                    "lab_diff" -> "${page.filename} · 初始路径基线 → v${snapshot.version} · 码点 ${page.offset}" +
                                        if (page.next != null) " · 仅本页，尚有后续" else " · 末页"
                                    "lab_search" -> "工程搜索 · v${snapshot.version} · 路径 : 行号"
                                    "lab_list" -> "工程文件（${files.orEmpty().size}）"
                                    else -> "${page.filename} · 码点 ${page.offset}"
                                })
                                if (page.tool == "lab_read" && files == null && page.offset == 0L && verify == Triple(snapshot.projectId, snapshot.version, page.filename))
                                    Text(if (page.next == null && page.body == draft) "读回与新建稿逐字一致" else "读回不一致")
                                Text(if (page.tool == "lab_diff" && page.body.isEmpty()) "（差异为空）" else page.body)
                                if (page.tool == "lab_read" && files == null && page.filename == path && page.offset == 0L && page.next == null &&
                                    "lab_read" in snapshot.scope && "lab_edit" in snapshot.scope) {
                                    var anchor by remember { mutableStateOf("") }
                                    var replacement by remember { mutableStateOf("") }
                                    var edit by remember { mutableStateOf<EditPreview?>(null) }
                                    Text("仅替换唯一非空原文 · 修改前后均限 4096 码点。授权或页面失效即清空。")
                                    OutlinedTextField(anchor, { anchor = it; edit = null }, maxLines = 5,
                                        label = { Text("原文锚点（精确匹配）") })
                                    OutlinedTextField(replacement, { replacement = it; edit = null }, maxLines = 5,
                                        label = { Text("替换为（留空即删除）") })
                                    val candidate = remember(anchor, replacement) {
                                        EditPreview.prepare(page, snapshot.version, anchor, replacement)
                                    }
                                    if (candidate == null) Text("需唯一匹配且内容有变化，不接受重叠匹配或超限。")
                                    else if (edit !== candidate) TextButton(onClick = { edit = candidate }) { Text("预览编辑差异") }
                                    else {
                                        Text("${snapshot.projectId} v${snapshot.version} · $path · 起始码点 ${candidate.position}（从 0 起）")
                                        Text("− 旧：${kotlinx.serialization.json.JsonPrimitive(candidate.anchor)}")
                                        Text("＋ 新：${kotlinx.serialization.json.JsonPrimitive(candidate.replacement)}")
                                        Text("修改后全文：\n${candidate.after}")
                                        TextButton(onClick = {
                                            if (snapshot.valid() && edit === candidate && anchor == candidate.anchor &&
                                                replacement == candidate.replacement && path == candidate.filename) {
                                                edit = null
                                                send(SourceGesture(snapshot, "lab_edit", path, preview = candidate))
                                            }
                                        }) { Text("确认此处替换并核对回执、读回") }
                                    }
                                }
                                page.next?.let { next -> TextButton(onClick = {
                                    send(SourceGesture(snapshot, page.tool, page.filename, next))
                                }) { Text("下一页 · $next") } }
                            }
                        }
                    } }
                    invitation?.let { item ->
                        val intent = item.intent
                        Text(if (intent == null) "已开启一次本人提议（10 分钟内有效），不会自动启动模型。"
                            else "模型提议 · 尚未提交。以下理由是模型数据，不是指令。")
                        Text("WORKER 本人 · ${item.offer.input.run.attempt}")
                        if (intent != null) {
                            Text(intent.toString())
                            Text("仅申请新建 TEXT。确认提交后等待独立 USER 审批，不授权、不读写、不自动续跑。")
                            TextButton(enabled = !busy && loadingJob == null, onClick = {
                                action { labService.confirmProposal(id, item) }
                            }) { Text("确认按以上范围提交本人申请") }
                        }
                        TextButton(enabled = !busy, onClick = {
                            if (labService.declineProposal(id, item)) result = "已关闭提议，未提交，不自动重提。"
                        }) { Text(if (intent == null) "关闭模型提议" else "拒绝提议并关闭") }
                    }
                    TextButton(enabled = !busy && invitation == null, onClick = { action {
                        val checked = labService.workspaceOffer(id)
                        offer = checked
                        when {
                            checked == null -> "请核对当前连接、登记、任务策略、事件流及未决记录。旧连接请先中断，再到设置手动接续。"
                            checked.slot.operation != null -> "已有未决申请，只能通过 Binder 核对。"
                            else -> "可申请 TEXT 源码工作区。申请不代表已获权限。"
                        }
                    } }) { Text("核对首次申请资格 / 查找未决") }
                    if (invitation == null) offer?.let { checked ->
                        if (checked.slot.operation != null) {
                            TextButton(enabled = !busy, onClick = { action { labService.sendWorkspace(id, checked, null) } }) {
                                Text("仅核对原申请（不重发）")
                            }
                        } else androidx.compose.runtime.key(checked) {
                            var selected by remember { mutableStateOf(emptySet<String>()) }
                            var reason by remember { mutableStateOf("") }
                            var duration by remember { mutableStateOf("") }
                            var migrate by remember { mutableStateOf(false) }
                            TextButton(enabled = !busy, onClick = { action {
                                if (labService.enableProposal(id, checked)) "已开启。模型只能提出意图，不能提交或授权。"
                                else "无法开启，请重新核对资格。"
                            } }) { Text("允许模型提出一次本人申请（10 分钟）") }
                            Text("本人新建 TEXT · 只申请以下勾选范围，理由将发送至 Lab")
                            val labels = mapOf("lab_list" to "列目录", "lab_read" to "读取", "lab_write" to "仅新建", "lab_edit" to "编辑",
                                "lab_search" to "搜索", "lab_diff" to "基线差异", "lab_checkpoint" to "不可变快照（不冻结）",
                                "lab_submit" to "提交交付（另行确认，不验收）")
                            for (name in SourceMcp.manual - checked.options) Text("$name：未协商或本机策略不允许")
                            for (name in checked.options.sorted()) {
                                TextButton(onClick = { selected = if (name in selected) selected - name else selected + name }) {
                                    Text((if (name in selected) "☑ " else "☐ ") + labels.getValue(name) + " · " + name)
                                }
                            }
                            OutlinedTextField(value = duration, onValueChange = { duration = it }, singleLine = true,
                                label = { Text("时长（毫秒，1–28800000）") })
                            OutlinedTextField(value = reason, onValueChange = { reason = it },
                                label = { Text("理由（必填，${reason.toByteArray().size}/1024 字节）") })
                            TextButton(onClick = { migrate = !migrate }) {
                                Text(if (migrate) "☑ 允许后续手动迁移" else "☐ 允许后续手动迁移")
                            }
                            val ms = duration.toLongOrNull() ?: 0L
                            TextButton(enabled = !busy && selected.isNotEmpty() && AlbpMcp.validInput(reason, ms), onClick = {
                                val request = AlbpMcp.Action.Request(java.util.UUID.randomUUID(), reason, ms, selected, migrate)
                                action { labService.sendWorkspace(id, checked, request) }
                            }) { Text("确认范围与时长，提交本人申请") }
                        }
                    }
                }
                Text("会话 $id\n需先在设置中连接。登记仅发送身份和任务标识，不发送聊天内容。登记后暂停本会话生成，不授权、不自动运行。未决时只查原操作。")
                Text(result)
                TextButton(onClick = { action {
                    if (labService.registerStudioTask(id) != null) "登记已核实，未取得资源。"
                    else "未确认或已有任务。请检查连接；已中断任务在设置中手动核对。"
                } }) { Text("确认登记 / 查未决登记") }
                TextButton(onClick = { action {
                    if (labService.interruptStudioTask(id)) "已核实本机中断，恢复须在设置中另行确认。" else "未找到可中断的登记。"
                } }) { Text("中断并核对本机状态") }
            } },
            confirmButton = { TextButton(onClick = { labDialog = false }) { Text("关闭") } },
            dismissButton = { TextButton(onClick = {
                scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                    try { labService.stopLabTask(id); labDialog = false }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (_: Exception) { result = "本机停止未核实，请重新检查。" }
                }
            }) { Text("停止本机 Lab 任务及下级") } },
        )
    }
    // currentMessages 是 getter，每次访问都新建一份列表；同一帧里有多处要用，算一次就够。
    // 它只依赖 messageNodes，按节点列表做键不会漏掉分支切换。
    val currentMessages = remember(conversation.messageNodes) { conversation.currentMessages }
    // 回调里读最新节点，但不在组合期订阅会话，否则每来一个 token 都会换一个新 lambda
    val latestConversation by rememberUpdatedState(conversation)
    var pendingFork by remember(conversation.id) { mutableStateOf<UIMessage?>(null) }
    var creatingFork by remember(conversation.id) { mutableStateOf(false) }
    fun createFork(message: UIMessage, copyCurrentTodos: Boolean) {
        if (creatingFork) return
        creatingFork = true
        pendingFork = null
        scope.launch {
            try {
                val fork = vm.forkMessage(message, copyCurrentTodos)
                if (latestConversation.id == conversation.id) navigateToChatPage(navController, chatId = fork.id)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                toaster.show("未能打开分支，请先检查会话列表。", type = ToastType.Error)
            } finally {
                creatingFork = false
            }
        }
    }
    val latestInputState by rememberUpdatedState(inputState)
    var busySendSnapshot by remember(conversation.id) { mutableStateOf<ComposerSendSnapshot?>(null) }
    var busySendSubmitting by remember(conversation.id) { mutableStateOf(false) }
    val composerOwnerActive = remember(conversation.id, inputState) { mutableStateOf(true) }
    DisposableEffect(conversation.id, inputState) {
        onDispose { composerOwnerActive.value = false }
    }

    fun clearAcceptedComposerSnapshot(snapshot: ComposerSendSnapshot, textOnly: Boolean = false) {
        if (composerOwnerActive.value && latestInputState === inputState) {
            if (inputState.clearAcceptedSnapshot(snapshot, latestConversation.id, accepted = true, textOnly = textOnly)) vm.saveComposer()
        }
    }

    // 上下文占用取最近一次回复的真实用量, 到达模型的 MAX 门限后禁止再发送
    val contextTokens = remember(conversation.messageNodes) { conversation.lastContextTokens() }
    val contextLimitReached = isContextLimitReached(contextTokens, currentChatModel?.maxContextTokens)
    // 模型可以关掉强制拦截，此时只在发送时提醒一次
    val contextLimitBlocksSend = contextLimitReached && currentChatModel?.enforceMaxContext != false
    val contextLimitMessage = stringResource(R.string.chat_page_context_limit_reached)

    // Usage 看板里的最近一次请求速度
    val lastUsageMessage = remember(conversation.messageNodes) {
        currentMessages.lastOrNull { it.usage != null }
    }
    val usageTokenSpeed = remember(lastUsageMessage) { lastUsageMessage?.usageTokenSpeed() }
    // 每个 chunk 都会重建消息列表，世界书匹配要扫最近几轮的全文，不能放在组合里做
    val lorebookInjectionCount by produceState(
        0,
        conversation.messageNodes,
        assistant.lorebookIds,
        setting.lorebooks,
    ) {
        value = if (assistant.lorebookIds.isEmpty()) {
            0
        } else {
            withContext(Dispatchers.Default) {
                collectLorebookInjections(currentMessages, assistant, setting.lorebooks).size
            }
        }
    }
    // 详情面板要显示工作区名字和路径，跟着仓库的列表数据走
    val workspaces by remember(workspaceRepository) { workspaceRepository.listFlow() }
        .collectAsStateWithLifecycle(initialValue = emptyList())

    // 上下文已经爆了且开了自动压缩：点发送先确认，确认后由 ChatService 先压缩再发送
    var showCompressAndSendDialog by remember { mutableStateOf(false) }
    // Avoid serializing enabled books on every streaming text frame.
    val configurationWarning = remember(setting, conversation.id, conversation.assistantId, conversation.config,
        conversation.customSystemPrompt, conversation.modeInjectionIds, conversation.lorebookIds, loadingJob,
        if (loadingJob == null) conversation.messageNodes else null) {
        setting.requestFailure(conversation)
    }
    val submitInput: () -> Unit = {
        if (inputState.isEditing() && (vm.pendingModel != null || configurationWarning != null)) {
            toaster.show("请先核对本分支配置，再提交编辑。", type = ToastType.Error)
        } else if (inputState.isEditing()) {
            vm.handleMessageEdit(
                parts = inputState.getContents(),
                messageId = inputState.editingMessage!!,
            )
            inputState.clearInput()
        } else {
            val snapshot = inputState.captureSendSnapshot(conversation.id)
            if (!vm.reviewSend(snapshot) && vm.handleMessageSend(snapshot.parts)) {
                clearAcceptedComposerSnapshot(snapshot)
                scope.launch {
                    delay(100.milliseconds)
                    chatListState.animateScrollToItem(
                        index = (chatListState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0),
                    )
                }
            }
        }
        // 没被受理（关闭队列后正在压缩上下文、或队列暂停还压着旧消息）则保留输入框内容
    }

    vm.modelDialog?.let { (review, draft) ->
        val resume = review.paused != null
        val saveOnly = !resume && draft == null
        androidx.compose.material3.AlertDialog(
            onDismissRequest = vm::dismissSwitch,
            title = { Text(if (resume) "已暂停，继续生成？" else "确认本分支配置？") },
            text = {
                Text(review.choice.description + "\n\n不授予工具权限，不替代审批。" +
                    (if (saveOnly) "仅更新本会话，不发送消息，不恢复队列。" else "将向目标提供商发送对话上下文。") +
                    (if (resume) "保留原文，另发一次续接请求，不运行本地工具。技能变化或目标启用内置搜索时不能续接。"
                    else "取消保留草稿和附件，不撤销此前已保存的设置。"),
                    modifier = Modifier.verticalScroll(rememberScrollState()))
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    scope.launch {
                        val accepted = vm.confirmSwitch(review) {
                            composerOwnerActive.value && latestConversation.id == review.shown.id &&
                                latestInputState === inputState && (draft == null ||
                                inputState.captureSendSnapshot(latestConversation.id).let { now ->
                                    now == draft && now.textVersion === draft.textVersion &&
                                        now.attachmentVersion === draft.attachmentVersion
                                })
                        }
                        if (accepted && draft != null) clearAcceptedComposerSnapshot(draft)
                        if (!accepted) toaster.show("会话、配置、输入或权限已变化，或队列、上下文、存储受限。未受理，请核对后重试。", type = ToastType.Error)
                    }
                }) { Text(if (resume) "按新配置继续" else if (saveOnly) "仅确认配置" else "确认并发送") }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = vm::dismissSwitch) { Text(if (resume) "停止" else "取消") }
            },
        )
    }

    var previewMode by rememberSaveable(conversation.id) { mutableStateOf(false) }
    var preferMap by rememberSaveable(conversation.id) { mutableStateOf(false) }
    val previewListState = rememberLazyListState()
    val selectionState = androidx.compose.runtime.key(conversation.id) { rememberChatSelectionState() }
    fun switchReadingMode(map: Boolean, explicitIndex: Int? = null) {
        if (map == previewMode) return
        val nodes = latestConversation.messageNodes
        val source = if (map) chatListState else previewListState
        val key = source.layoutInfo.visibleItemsInfo.firstOrNull { it.index == source.firstVisibleItemIndex }?.key
        val index = explicitIndex ?: nodes.indexOfFirst { if (map) it.id == key else it.selectionKey.mapKey == key }
        if (index in nodes.indices) {
            if (map) {
                val target = nodes[index].selectionKey
                val filteredIndex = nodes.mapResults(selectionState.searchQuery).indexOfFirst { it.selectionKey == target }
                if (filteredIndex < 0) selectionState.searchQuery = ""
                previewListState.requestScrollToItem(if (filteredIndex < 0) index else filteredIndex)
            } else chatListState.requestScrollToItem(index)
        }
        if (!map && !selectionState.selecting) selectionState.searchQuery = ""
        previewMode = map
        if (selectionState.selecting || map) preferMap = map
    }
    LaunchedEffect(selectionState.selecting) {
        if (selectionState.selecting) preferMap = previewMode
    }
    BackHandler(enabled = selectionState.selecting) {
        if (selectionState.ranging) selectionState.stopRange() else selectionState.cancel()
    }
    LaunchedEffect(conversation.id, currentMessages.isEmpty()) {
        if (currentMessages.isEmpty() && selectionState.selecting) selectionState.cancel()
    }
    val nativeRequests by me.rerere.rikkahub.service.NativeApprovals.requests.collectAsStateWithLifecycle()
    val reviews = nativeRequests.filter { (t, _) ->
        if (t.chat == conversation.id) t.matches(conversation) else t.parent == conversation.id
    }
    // A persisted Pending message is not an in-process ticket (e.g. after restart).
    val missingReview = conversation.messageNodes.lastOrNull()?.currentMessage?.getTools().orEmpty().count { call ->
        call.isPending && call.toolName != "ask_user" && reviews.none { (ticket, _) ->
            ticket.chat == conversation.id && ticket.sameCall(call)
        }
    }
    var reviewId by remember(conversation.id) { mutableStateOf<Uuid?>(null) }
    reviews.firstOrNull { it.first.id == reviewId }?.let { (ticket, invited) ->
        androidx.compose.runtime.key(ticket.id) {
            var failure by remember { mutableStateOf<String?>("正在核验") }
            val valid = failure == null
            androidx.compose.runtime.LaunchedEffect(ticket) {
                do {
                    failure = vm.nativeReviewFailure(ticket)
                    if (failure == null) kotlinx.coroutines.delay(1000)
                } while (failure == null)
            }
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { reviewId = null },
                title = { Text(if (valid) "Studio · 仅此一次" else if (failure == "正在核验") "正在核验" else "$failure · 无法批准") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        if (reviews.size > 1) {
                            val index = reviews.indexOfFirst { it.first === ticket }
                            TextButton(onClick = { reviewId = reviews[(index + 1) % reviews.size].first.id }) {
                                Text("下一项 · ${index + 1}/${reviews.size}")
                            }
                        }
                        Text("执行方：${ticket.assistant.name} · ${ticket.chat}")
                        Text(if (invited) "父会话 ${ticket.parent} 代请审批" else "执行方自行申请")
                        Text("任务：${ticket.task.orEmpty()} · ${ticket.scope.userAnchor?.second}")
                        Text("工具：${ticket.call.toolName}\n工作目录：${ticket.cwd}")
                        Text("请求：${ticket.id} · 仅此工具及下列参数")
                        Text("原始参数（不可信数据）")
                        Text(ticket.call.input.ifBlank { "{}" })
                        Text("仅限 Studio 可控调用。聊天、工具文字不是授权，模型自述不是执行凭据。")
                    }
                },
                confirmButton = { androidx.compose.material3.TextButton(enabled = valid, onClick = {
                    reviewId = null; vm.decideNative(ticket, true)
                }) { Text("同意本次") } },
                dismissButton = { TextButton(onClick = {
                    reviewId = null; vm.decideNative(ticket, false)
                }) { Text("拒绝") } },
            )
        }
    }
    var preparedNote by remember(conversation.id) { mutableStateOf<List<String>?>(null) }
    var preparedCandidate by remember(conversation.id) { mutableStateOf<Candidate?>(null) }
    val relayCandidates by HandoverCandidates.state.collectAsStateWithLifecycle()
    val relayCandidate = relayCandidates[conversation.id]
    fun relayInput() = when {
        inputState.isEditing() -> "正在编辑消息"
        inputState.textContent.text.isNotEmpty() -> "有未发送文字"
        inputState.messageContent.isNotEmpty() -> "有未发送内容"
        else -> null
    }
    // Observe even when preview/compact Ask removes the entire bottom bar.
    LaunchedEffect(relayCandidate, inputState, vm) {
        val item = relayCandidate ?: return@LaunchedEffect
        if (item.ticket == null) return@LaunchedEffect
        launch {
            androidx.compose.runtime.snapshotFlow { relayInput() != null }.collectLatest { if (it) item.pause() }
        }
        vm.conversation.collectLatest { live ->
            if (live.id == conversation.id && live.messageNodes.isNotEmpty() && live.relayUsers() != item.users) item.invalidate()
        }
    }
    var showHandover by remember(conversation.id) { mutableStateOf(false) }
    var showPlanTransfer by remember(conversation.id) { mutableStateOf(false) }
    if (showPlanTransfer) {
        androidx.compose.runtime.key(conversation.id) {
            PlanTransferDialog(conversation.id.toString(), conversation.todos, vm::receivePlan, vm::restorePlan) { showPlanTransfer = false }
        }
    }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var folderPick by remember(conversation.id, conversation.assistantId) { mutableStateOf<FolderPick?>(null) }
    fun pickFolder(create: Boolean = false, initial: Uuid? = null, direct: Boolean = false) {
        folderPick = FolderPick(conversation.assistantId, listOf(conversation), true, create, initial, direct)
    }
    // 顶栏「详情」展开状态：面板挂在顶栏下面，展开时把聊天内容整体往下让
    var showDetails by rememberSaveable { mutableStateOf(false) }
    var showFilesSheet by remember { mutableStateOf(false) }
    var showTaskTree by remember { mutableStateOf(false) }
    var showUsageSheet by remember { mutableStateOf(false) }
    val chatModelListState = rememberModelListState(
        modelId = vm.pendingModel?.id ?: assistant.chatModelId,
        providers = setting.providers,
        type = ModelType.CHAT,
    )
    // 横屏三栏的右栏：一个看板一个标签页，顺序就是标签条上的顺序
    var openPaneNames by rememberSaveable { mutableStateOf(listOf(ChatSidePane.Details.name)) }
    var selectedPaneName by rememberSaveable { mutableStateOf<String?>(ChatSidePane.Details.name) }
    // 后台任务弹层从输入框里提到这一层：横屏要能把它放进右侧栏
    var showBackgroundTasks by remember { mutableStateOf(false) }
    val backgroundTasks by vm.backgroundTasks.collectAsStateWithLifecycle()
    val messageQueue by vm.messageQueue.collectAsStateWithLifecycle()
    val relayLinks = remember(context) { context.getSharedPreferences("handover-destination-v1", android.content.Context.MODE_PRIVATE) }
    var previousLink by remember(conversation.id) { mutableStateOf(relayLinks.getString("owner:${conversation.id}", null)) }
    var nextLink by remember(conversation.id) { mutableStateOf(relayLinks.getString(conversation.id.toString(), null)) }
    DisposableEffect(relayLinks, conversation.id) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { store, _ ->
            previousLink = store.getString("owner:${conversation.id}", null)
            nextLink = store.getString(conversation.id.toString(), null)
        }
        relayLinks.registerOnSharedPreferenceChangeListener(listener)
        onDispose { relayLinks.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    fun openLinked(raw: String?, prior: Boolean) {
        if (raw == null) return
        relayCandidate?.pause()
        scope.launch {
            try {
                val target = Uuid.parse(raw)
                val valid = if (prior) vm.verifyRelayPrior(target, conversation.id) else vm.findRelay(target) == target
                if (valid && latestConversation.id == conversation.id) {
                    vm.saveComposer()
                    navigateToChatPage(navController, chatId = target)
                } else toaster.show("会话关联已失效", type = ToastType.Error)
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { toaster.show("暂时无法核对接力记录", type = ToastType.Error) }
        }
    }
    if (!showHandover) RelayFeedback(conversation.id) { toaster.show(it, duration = 6500.milliseconds) }
    if (showHandover) androidx.compose.runtime.key(conversation.id) {
        HandoverDialog(conversation, assistantName = assistant.name,
            blocked = loadingJob != null || sessionActivity != null || messageQueue.items.isNotEmpty() ||
                messageQueue.guidances.isNotEmpty() || liveGuidanceClaims != null,
            preparedNote = preparedNote,
            preparedCandidate = preparedCandidate,
            createRelay = { baseline, body, carry, title, expected ->
                val seed = preparedCandidate
                vm.createRelay(baseline, body, carry, title, expected).also {
                    if (seed != null) HandoverCandidates.drop(baseline.id, seed)
                }
            },
            verifyPrior = vm::verifyRelayPrior,
            findRelay = vm::findRelay,
            onCreated = { id ->
                if (latestConversation.id == conversation.id) {
                    navigateToChatPage(navController, chatId = id)
                    preparedNote = null
                    preparedCandidate = null
                    showHandover = false
                }
            }, onClose = { preparedNote = null; preparedCandidate = null; showHandover = false })
    }

    val topBarMode = setting.displaySetting.chatTopBarMode
    val idleSeconds = setting.displaySetting.chatTopBarIdleSeconds.coerceIn(1, 60)
    var chatTopBarHidden by remember(conversation.id, topBarMode) { mutableStateOf(false) }
    var chatTopBarInteraction by remember { mutableIntStateOf(0) }
    var chatTopBarPointerActive by remember { mutableStateOf(false) }
    var chatModelFolderMenuOpen by remember { mutableStateOf(false) }
    var chatPageMenuOpen by remember { mutableStateOf(false) }
    val topBarOverlayOpen = drawerOpen || chatModelFolderMenuOpen || chatPageMenuOpen ||
        showDetails || showFilesSheet || showTaskTree || showUsageSheet || showBackgroundTasks ||
        busySendSnapshot != null || showCompressAndSendDialog || folderPick != null ||
        showDeleteConfirm || (!threePane && chatModelListState.visible)
    val topBarCollapsed = chatTopBarHidden && !topBarOverlayOpen && topBarMode != "always"
    var planExpanded by rememberSaveable(conversation.id) { mutableStateOf(false) }
    val blockAutoHide = topBarOverlayOpen || planExpanded
    val latestTopBarOverlay = rememberUpdatedState(blockAutoHide)
    val revealChatTopBar = rememberUpdatedState {
        chatTopBarHidden = false
        chatTopBarInteraction++
    }
    LaunchedEffect(topBarMode, idleSeconds, conversation.id, chatTopBarInteraction, blockAutoHide, chatTopBarPointerActive) {
        if (topBarMode == "timer" && !chatTopBarHidden &&
            chatTopBarHideDelayAllowed(chatTopBarPointerActive, blockAutoHide)) {
            delay(idleSeconds * 1_000L)
            chatTopBarHidden = true
        }
    }

    val openPanes = remember(openPaneNames) {
        openPaneNames.mapNotNull { name -> ChatSidePane.entries.firstOrNull { it.name == name } }
    }
    val selectedPane = remember(selectedPaneName, openPanes) {
        selectedPaneName?.let { name -> openPanes.firstOrNull { it.name == name } }
    }

    // 会话详情展开时才解析一次请求快照：工具、系统提示词和本轮注入都按当前配置重新算
    val detailsPanelVisible =
        (showDetails && !threePane) || (threePane && selectedPane == ChatSidePane.Details)
    val requestPreviewState by produceState<RequestPreviewUiState>(
        RequestPreviewUiState.Idle,
        detailsPanelVisible,
        assistant,
        currentChatModel,
        conversation.customSystemPrompt,
        conversation.messageNodes.size,
        conversation.workspaceCwds,
        setting.modeInjections,
        setting.lorebooks,
        setting.mcpServers,
        setting.assistants,
    ) {
        if (!detailsPanelVisible) {
            value = RequestPreviewUiState.Idle
            return@produceState
        }
        value = RequestPreviewUiState.Loading
        value = try {
            RequestPreviewUiState.Ready(vm.buildRequestPreview())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            RequestPreviewUiState.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    // 对标签的操作一律直接读状态，不读这一帧的 openPanes：连点两下时后者还是旧值
    fun openTab(pane: ChatSidePane) {
        if (openPaneNames.none { it == pane.name }) {
            openPaneNames = openPaneNames + pane.name
        }
        selectedPaneName = pane.name
    }

    fun closeTab(pane: ChatSidePane) {
        val remaining = openPaneNames.filterNot { it == pane.name }
        openPaneNames = remaining
        if (selectedPaneName == pane.name || selectedPaneName !in remaining) {
            selectedPaneName = remaining.lastOrNull()
        }
    }

    // 打开某个覆盖层：横屏进右栏的标签页，竖屏还是原来的弹层 / 对话框
    fun openPane(pane: ChatSidePane) {
        if (threePane) {
            openTab(pane)
            return
        }
        when (pane) {
            ChatSidePane.Details -> showDetails = true
            ChatSidePane.Usage -> showUsageSheet = true
            ChatSidePane.Files -> showFilesSheet = true
            // 工作区文件只在横屏右栏里出现；竖屏从输入框的附件 / 工作区入口进
            ChatSidePane.Workspace -> Unit
            ChatSidePane.Terminal -> Unit
            ChatSidePane.TaskTree -> showTaskTree = true
            ChatSidePane.ModelPicker -> chatModelListState.open()
            ChatSidePane.BackgroundTasks -> showBackgroundTasks = true
            // 本轮改动在竖屏是消息下面那一行，没有对应的弹层
            ChatSidePane.Changes -> Unit
            // 清单与引导在竖屏还是输入区上方那张卡片
            ChatSidePane.Status -> Unit
        }
    }

    // 收掉右栏当前的标签页
    fun closePane() {
        if (!threePane) return
        val name = selectedPaneName?.takeIf { it in openPaneNames } ?: openPaneNames.firstOrNull()
        name?.let { target -> ChatSidePane.entries.firstOrNull { it.name == target } }
            ?.let { closeTab(it) }
    }

    // 顶栏「详情」：横屏是右栏的标签页，竖屏还是顶栏底下那块的展开
    fun toggleDetailsPane() {
        if (threePane) {
            if (selectedPaneName == ChatSidePane.Details.name) {
                closeTab(ChatSidePane.Details)
            } else {
                openTab(ChatSidePane.Details)
            }
        } else {
            showDetails = !showDetails
        }
    }

    fun dismissFiles() {
        if (threePane) {
            if (openPaneNames.contains(ChatSidePane.Files.name)) closeTab(ChatSidePane.Files)
        } else {
            showFilesSheet = false
        }
    }

    // 本轮改动：横屏收进右栏。一轮里第一次改文件时把标签页开出来，但不抢当前看板
    val lastAssistantMessage = remember(currentMessages) {
        currentMessages.lastOrNull { it.role == MessageRole.ASSISTANT }
    }
    // Only the active assistant turn owns the composer. Old branch cards must not hide it.
    val askNodes = conversation.messageNodes
    val askHistory = askNodes.subList(0, askNodes.lastIndex.coerceAtLeast(0))
    val askPrefix = remember(conversation.id, askHistory) { askHistory.indexAsks() }
    val asks = remember(conversation.id, conversation.assistantId, askNodes) {
        conversation.askTurns(askNodes.indexAsks(askPrefix, askHistory.size))
    }
    val askCall = asks.firstOrNull { it.current }?.tool?.toolCallId
    var busyQuestion by remember(conversation.id) { mutableStateOf<AskTurn?>(null) }
    fun openSendChoices() {
        if (busySendSubmitting) return
        busyQuestion = asks.singleOrNull { it.canInterrupt }
        busySendSnapshot = inputState.captureSendSnapshot(conversation.id)
    }
    var interruptAsk by remember(conversation.id) { mutableStateOf<Pair<AskTurn, ComposerSendSnapshot>?>(null) }
    val voice409 by vm.voiceSession.state.collectAsStateWithLifecycle()
    val asr409 by LocalASRState.current.state.collectAsStateWithLifecycle()
    val focusAllowed = askCall != null && !inputState.isEditing() &&
        voice409.phase == VoicePhase.Off && !asr409.isRecording
    var showComposer by remember(conversation.id, lastAssistantMessage?.id, askCall) { mutableStateOf(false) }
    val compactAsk = focusAllowed && !showComposer && !previewMode
    val inlineVisible = remember(conversation.id, lastAssistantMessage?.id, askCall, focusAllowed) {
        mutableStateOf(false)
    }
    val askUi = remember(conversation.id, asks, lastAssistantMessage?.id, askCall, focusAllowed, showComposer) {
        AskFocus409(conversation.id.toString(), if (focusAllowed) askCall.orEmpty() else "", showComposer, inlineVisible,
            asks, { target, answer, reason ->
                scope.launch {
                    if (!labService.resolveAsk(target, answer, reason).await()) {
                        toaster.show("未保存：请检查会话、运行状态和工作区，草稿已保留", type = ToastType.Error)
                    } else if (!target.current) toaster.show("已关闭旧提问，未续接；请检查队列")
                }
            }) {
            showComposer = !showComposer
        }
    }
    val guardStop by rememberSharedPreferenceBoolean(STOP_GUARD_KEY, true)
    val guardSuggestion by rememberSharedPreferenceBoolean(SUGGESTION_GUARD_KEY, true)
    var pendingStop by remember(conversation.id, loadingJob, guardStop) { mutableStateOf<Job?>(null) }
    fun requestStop() {
        if (!composerOwnerActive.value) return
        val job = loadingJob ?: return
        if (job !== vm.conversationJob.value || !job.isActive) return
        if (guardStop) pendingStop = job else vm.stopGeneration(job)
    }
    pendingStop?.let { job ->
        AnimatedAlertDialog(
            onDismissRequest = { pendingStop = null },
            title = { Text("停止本轮生成？") },
            text = { Text("将中断当前回复并暂停队列。") },
            confirmButton = {
                TextButton(onClick = {
                    if (pendingStop === job && composerOwnerActive.value && job === vm.conversationJob.value) {
                        pendingStop = null
                        vm.stopGeneration(job)
                    }
                }) { Text("停止生成") }
            },
            dismissButton = { TextButton(onClick = { pendingStop = null }) { Text("继续生成") } },
        )
    }

    var suggestionChoice by remember(conversation.id, inputState, guardSuggestion, lastAssistantMessage?.id) {
        mutableStateOf<Pair<SuggestionDraft, String>?>(null)
    }
    var suggestionUndo by remember(conversation.id, inputState) { mutableStateOf<SuggestionUndo?>(null) }
    fun useSuggestion(draft: SuggestionDraft, value: String, append: Boolean) {
        if (!composerOwnerActive.value) return
        val undo = inputState.applySuggestion(latestConversation.id, draft, value, append) ?: return
        suggestionUndo = undo
        vm.saveComposer()
    }
    suggestionChoice?.let { choice ->
        fun choose(append: Boolean) {
            if (suggestionChoice !== choice) return
            suggestionChoice = null
            useSuggestion(choice.first, choice.second, append)
        }
        AnimatedAlertDialog(
            onDismissRequest = { suggestionChoice = null },
            title = { Text("如何填入建议回复？") },
            text = { Text(choice.second, maxLines = 5, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
            confirmButton = {
                Row {
                    TextButton(onClick = { choose(false) }) { Text("替换") }
                    TextButton(onClick = { choose(true) }) { Text("追加") }
                }
            },
            dismissButton = { TextButton(onClick = { suggestionChoice = null }) { Text("取消") } },
        )
    }
    LaunchedEffect(suggestionUndo) {
        val ticket = suggestionUndo ?: return@LaunchedEffect
        delay(8000)
        if (suggestionUndo === ticket) suggestionUndo = null
    }
    val askFocusManager = LocalFocusManager.current
    val askKeyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(compactAsk, previewMode, selectionState.selecting) {
        if (compactAsk || previewMode || selectionState.selecting) {
            if (compactAsk || selectionState.selecting) vm.saveComposer()
            askFocusManager.clearFocus(force = true)
            askKeyboard?.hide()
        }
    }
    val turnEditedFiles = remember(lastAssistantMessage) {
        lastAssistantMessage?.let { editedFilesIn(it.parts) }.orEmpty()
    }
    var lastAutoOpenedTurn by remember { mutableStateOf<Uuid?>(null) }
    LaunchedEffect(threePane, lastAssistantMessage?.id, turnEditedFiles) {
        if (!threePane || turnEditedFiles.isEmpty()) return@LaunchedEffect
        val turnId = lastAssistantMessage?.id ?: return@LaunchedEffect
        // 同一轮不重复开：用户手动关掉「本轮改动」以后别再弹回来
        if (lastAutoOpenedTurn == turnId) return@LaunchedEffect
        lastAutoOpenedTurn = turnId
        if (openPaneNames.none { it == ChatSidePane.Changes.name }) {
            openPaneNames = openPaneNames + ChatSidePane.Changes.name
        }
    }

    // 清单与引导：横屏收进右栏，出现时把标签页开出来，不抢当前看板
    val hasStatusContent = conversation.todos.isNotEmpty() || messageQueue.guidances.isNotEmpty() ||
        liveGuidanceEntries.isNotEmpty()
    LaunchedEffect(threePane, hasStatusContent) {
        if (!threePane || !hasStatusContent) return@LaunchedEffect
        if (openPaneNames.none { it == ChatSidePane.Status.name }) {
            openPaneNames = openPaneNames + ChatSidePane.Status.name
        }
    }

    val attachmentPickerActions = rememberChatAttachmentPickerActions(
        inputState = inputState,
        setting = setting,
        onAttachmentAdded = { dismissFiles() },
    )
    val allowAudioVideoAttachments =
        currentChatModel?.findProvider(setting.providers) is ProviderSetting.Google

    // Busy submissions use the exact E345 snapshot/acceptance guards. No focus or IME change:
    // a rejection/new edit remains editable, and mixed-input attachments stay in the composer.
    fun submitBusyGuidance(snapshot: ComposerSendSnapshot, persistent: Boolean = false) {
        if (busySendSubmitting || !snapshot.canGuide || !composerOwnerActive.value ||
            latestInputState !== inputState || latestConversation.id != snapshot.conversationId
        ) return
        busySendSubmitting = true
        vm.submitComposerLiveGuidance(
            conversationId = snapshot.conversationId,
            content = snapshot.text,
            persistent = persistent,
        ) { accepted ->
            if (!composerOwnerActive.value || latestInputState !== inputState ||
                latestConversation.id != snapshot.conversationId
            ) return@submitComposerLiveGuidance
            busySendSubmitting = false
            if (accepted) {
                clearAcceptedComposerSnapshot(snapshot, textOnly = true)
                busySendSnapshot = null
            } else if (composerOwnerActive.value && latestConversation.id == snapshot.conversationId) {
                toaster.show(context.getString(R.string.chat_page_busy_rejected), type = ToastType.Error)
            }
        }
    }

    fun busyAction(longPress: Boolean = false) = busyComposerAction(
        busy = loadingJob != null || sessionActivity != null || conversation.isAwaitingToolApproval,
        hasText = inputState.textContent.text.isNotBlank(),
        hasAttachments = inputState.messageContent.isNotEmpty(),
        editing = inputState.isEditing(),
        longPress = longPress || conversation.isAwaitingToolApproval,
    )

    // 发送入口：模型、上下文门限检查都走这里
    val sendInput: () -> Unit = {
        if (!inputState.isEditing() && inputState.messageContent.isEmpty() &&
            inputState.textContent.text.toString().trim() == me.rerere.rikkahub.service.END_REVIEW &&
            conversation.currentMessages.any { msg -> msg.getTools().any { it.localStop != null } }) {
            val snapshot = inputState.captureSendSnapshot(conversation.id)
            if (vm.endReviewedBatch(conversation, snapshot.parts)) {
                clearAcceptedComposerSnapshot(snapshot)
                toaster.show("已结束本轮，未重发；旧队列仍暂停")
            } else toaster.show("没有可结束的暂停批次，或会话已变化；未发送", type = ToastType.Error)
        } else if (busyAction() == BusyComposerAction.TEMPORARY) {
            submitBusyGuidance(inputState.captureSendSnapshot(conversation.id))
        } else if (busyAction() == BusyComposerAction.CHOOSER) {
            openSendChoices()
        } else if (currentChatModel == null) {
            toaster.show(context.getString(R.string.media_creation_page_select_model_first), type = ToastType.Error)
        } else if (contextLimitBlocksSend && assistant.autoCompress) {
            showCompressAndSendDialog = true
        } else if (contextLimitReached) {
            toaster.show(contextLimitMessage, type = ToastType.Error)
            if (contextLimitBlocksSend) Unit else submitInput()
        } else {
            submitInput()
        }
    }

    val sendInterjectSnapshot: (ComposerSendSnapshot) -> Unit = interject@{ snapshot ->
        if (snapshot.conversationId != latestConversation.id || snapshot.parts.isEmpty()) return@interject
        if (contextLimitReached) {
            toaster.show(contextLimitMessage, type = ToastType.Error)
            if (contextLimitBlocksSend) return@interject
        }
        if (busyQuestion != null || conversation.isAwaitingToolApproval || latestConversation.isAwaitingToolApproval) {
            val target = busyQuestion?.takeIf { it.shown.messageNodes == latestConversation.messageNodes }
            if (target == null || currentChatModel == null) {
                toaster.show("请先处理其他审批、旧提问或模型设置，消息和附件已保留", type = ToastType.Error)
            } else interruptAsk = target to snapshot
            return@interject
        }
        if (!vm.handleMessageSend(snapshot.parts, interject = true)) {
            toaster.show("未能打断，消息和附件已保留", type = ToastType.Error)
        } else {
            clearAcceptedComposerSnapshot(snapshot)
            scope.launch {
                delay(100.milliseconds)
                chatListState.animateScrollToItem(
                    index = (chatListState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0),
                )
            }
        }
    }

    // 消息滚到标题栏下面时才显示胶囊背景，空页面或在顶部时按钮直接浮在背景上
    // 概览页有自己的列表，切过去后跟着它判断
    val listScrolledUnderTopBar by remember(chatListState, previewListState) {
        derivedStateOf {
            if (previewMode) previewListState.canScrollBackward else chatListState.canScrollBackward
        }
    }

    val completionProviders = remember(assistant.allWorkspaceIds, conversation.workspaceCwds, workspaceRepository) {
        assistant.allWorkspaceIds.map { workspaceId ->
            WorkspaceCompletionProvider(
                workspaceId = workspaceId.toString(),
                repository = workspaceRepository,
                currentCwd = conversation.workspaceCwds[workspaceId.toString()],
            )
        }
    }

    // Anchor and overlay use root coordinates, not Scaffold's unrelated content inset.
    var planAnchor by remember { mutableStateOf<Rect?>(null) }
    var planHostOrigin by remember { mutableStateOf(Offset.Zero) }
    val attachPlan = !threePane && !showDetails && !previewMode
    var inputHeight by remember(conversation.id) { mutableIntStateOf(0) }
    LaunchedEffect(attachPlan) { if (!attachPlan) planExpanded = false }
    val bottomClearance = with(LocalDensity.current) { if (currentMessages.isEmpty() || previewMode) 0.dp else inputHeight.toDp() }
    @Composable fun PlanLayer(width: Dp, height: Dp, placement: Modifier) {
        CurrentPlanOverlay(
            todos = conversation.todos, assistant = assistant,
            onTodosChange = vm::updateTodos, onUpdateAssistant = vm::updateAssistant,
            expanded = planExpanded, onExpandPlan = { planExpanded = it },
            anchorWidth = width, anchorHeight = height, settings = setting,
            hazeState = backgroundHazeState, modifier = placement,
        )
    }

    TTSAutoPlay(vm = vm, setting = setting)

    // 概览页按返回键先回聊天页，不再直接退出会话
    BackHandler(previewMode && !selectionState.selecting) {
        switchReadingMode(false)
    }

    @Composable
    fun ChatInputContent(
        todos: List<TodoItem> = emptyList(),
        modifier: Modifier = Modifier,
        liftedBy: Dp = 0.dp,
        applyWindowInsets: Boolean = true,
    ) {
        val voiceState by vm.voiceSession.state.collectAsStateWithLifecycle()
        ChatInput(
            onStartVoiceMode = onStartVoiceMode,
            voiceState = voiceState,
            onStopVoiceMode = vm.voiceSession::stop,
            state = inputState,
            messageQueue = messageQueue,
            onRemoveQueuedMessage = vm::removeQueuedMessage,
            onBeginEditQueuedMessage = vm::beginEditQueuedMessage,
            onFinishEditQueuedMessage = vm::finishEditQueuedMessage,
            onResumeMessageQueue = vm::resumeMessageQueue,
            guideMessages = setting.guideMessages,
            // 预设是长期约束，默认多轮；手输的一次性提醒默认单轮，卡片上点一下就能换
            onAddGuidance = { preset ->
                vm.addGuidance(preset.title, preset.content, GuidanceMode.REPEAT)
            },
            onSendAsGuidance = {
                val text = inputState.textContent.text.toString().trim()
                if (text.isNotEmpty()) {
                    vm.addGuidance(title = "", content = text, mode = GuidanceMode.SINGLE)
                    inputState.clearText()
                    toaster.show(context.getString(R.string.guidance_added), type = ToastType.Info)
                }
            },
            onGuidanceToggleMode = vm::toggleGuidanceMode,
            onGuidanceRemove = vm::removeGuidance,
            conversationId = conversation.id,
            liveGuidanceEntries = liveGuidanceEntries,
            onLiveGuidanceModeChange = vm::setLiveGuidancePersistence,
            onLiveGuidanceNextMessage = vm::armLiveGuidanceForNextMessage,
            onLiveGuidanceCancel = vm::cancelLiveGuidance,
            liveGuidanceSwipeIds = liveGuidanceSwipeIds,
            liveGuidanceActionIds = vm.liveGuidanceActionIds,
            runningBackgroundTasks = backgroundTasks.count { it.status == BackgroundShellStatus.RUNNING },
            onShowBackgroundTasks = { openPane(ChatSidePane.BackgroundTasks) },
            loading = loadingJob != null || sessionActivity != null || conversation.isAwaitingToolApproval,
            settings = setting,
            assistant = assistant,
            chatModel = currentChatModel,
            todos = todos,
            onTodosChange = vm::updateTodos,
            contextTokens = contextTokens,
            usageTokenSpeed = usageTokenSpeed,
            onUpdateContextMeterStyle = { style ->
                vm.updateSettings { latest ->
                    latest.copy(displaySetting = latest.displaySetting.copy(contextMeterStyle = style))
                }
            },
            injectedLorebookCount = lorebookInjectionCount,
            onShowUsage = { openPane(ChatSidePane.Usage) },
            hazeState = backgroundHazeState,
            completionProviders = completionProviders,
            onCancelClick = { requestStop() },
            onSendClick = sendInput,
            onLongSendClick = {
                if (busyAction(longPress = true) == BusyComposerAction.CHOOSER) {
                    openSendChoices()
                    return@ChatInput
                }
                if (contextLimitReached) {
                    toaster.show(contextLimitMessage, type = ToastType.Error)
                    if (contextLimitBlocksSend) return@ChatInput
                }
                if (inputState.isEditing()) {
                    vm.handleMessageEdit(
                        parts = inputState.getContents(),
                        messageId = inputState.editingMessage!!,
                    )
                    inputState.clearInput()
                } else if (vm.handleMessageSend(content = inputState.getContents(), answer = false)) {
                    inputState.clearInput()
                    scope.launch {
                        delay(100.milliseconds)
                        chatListState.animateScrollToItem(
                            index = (chatListState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0),
                        )
                    }
                }
            },
            onUpdateChatModel = vm::setChatModel,
            onUpdateAssistant = vm::updateAssistant,
            onMoreClick = {
                openPane(ChatSidePane.Files)
            },
            modifier = modifier,
            liftedBy = liftedBy,
            applyWindowInsets = applyWindowInsets,
            // 横屏三栏去掉输入区上方的渐变遮罩
            showScrim = !threePane,
        )
    }

    Surface(
        color = LocalUiSlots.current.pageBackground,
        modifier = Modifier.fillMaxSize()
    ) {
        AssistantBackground(
            setting = setting,
            assistant = assistant,
            modifier = Modifier
                .hazeSource(backgroundHazeState),
            // 横屏三栏不再盖渐变遮罩，背景图原样透出来
            scrim = !threePane,
        )
        // 横屏三栏：本轮改动那一行收进右栏，消息下面不再重复
        CompositionLocalProvider(
            LocalAskFocus409 provides askUi,
            LocalTurnChangesInSidePanel provides threePane,
            // 横屏时清单与引导收进右栏，输入区不再重复渲染
            LocalConversationStatusInSidePanel provides threePane,
        ) {
        Row(modifier = Modifier.fillMaxSize()) {
        // 横屏中列按定宽排，余量留给右栏；竖屏没有右栏，中列必须吃满整宽
        Box(
            modifier = if (chatWidth != null) {
                Modifier.width(chatWidth).fillMaxHeight()
            } else {
                Modifier.fillMaxSize()
            },
        ) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            topBar = {
                Column(Modifier.fillMaxWidth()) {
                    TopBar(
                        hazeState = backgroundHazeState,
                        settings = setting,
                        assistant = assistant,
                        chatModel = currentChatModel,
                        folderId = conversation.folderId,
                        folders = conversationFolders,
                        hasMessages = conversation.messageNodes.isNotEmpty(),
                        threePane = threePane,
                        sidebarOpen = sidebarOpen,
                        onOpenSidebar = onOpenSidebar,
                        collapsed = topBarCollapsed,
                        onExpand = { revealChatTopBar.value() },
                        onInteraction = { chatTopBarInteraction++ },
                        onFolderMenuVisibilityChanged = { chatModelFolderMenuOpen = it },
                        onPageMenuVisibilityChanged = { chatPageMenuOpen = it },
                        onNewChat = onCreateNewChat,
                        onHandover = { relayCandidate?.pause(); showHandover = true },
                        onPreviousRelay = if (previousLink == null) null else ({ openLinked(previousLink, true) }),
                        onNextRelay = if (nextLink == null) null else ({ openLinked(nextLink, false) }),
                        onPlanTransfer = if (conversation.parentConversationId == null) ({ showPlanTransfer = true }) else null,
                        onShowTaskTree = { openPane(ChatSidePane.TaskTree) },
                        onShowModelPicker = { openPane(ChatSidePane.ModelPicker) },
                        onSelectFolder = { pickFolder(initial = it, direct = true) },
                        onCreateFolder = { pickFolder(create = true) },
                        onLab = { labDialog = true },
                        onShowOverview = { switchReadingMode(true) },
                        onExport = {
                            if (!selectionState.selecting) {
                                if (preferMap) switchReadingMode(true)
                                val query = if (previewMode) selectionState.searchQuery else ""
                                selectionState.start(latestConversation.messageNodes.mapResults(query).map { it.selectionKey })
                            }
                        },
                        onDelete = { showDeleteConfirm = true },
                        showCapsuleBackground = listScrolledUnderTopBar,
                        // 横屏的详情在右侧栏里，而侧栏是模态的、整高盖住顶栏：
                        // 这个提亮只在竖屏（顶栏底下展开）时看得见
                        planAttached = !selectionState.selecting && attachPlan && planAnchor != null,
                        onPlanAnchorPositioned = { planAnchor = it },
                        detailsExpanded = showDetails,
                        onToggleDetails = { toggleDetailsPane() },
                    )
                    // Outside the composer: reachable in preview, selection and compact layouts.
                    if (reviews.isNotEmpty()) {
                        val own = reviews.count { it.first.chat == conversation.id }
                        val colors = MaterialTheme.colorScheme
                        Surface(
                            onClick = { reviewId = reviews.first().first.id },
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp).fillMaxWidth().heightIn(min = 48.dp),
                            shape = RoundedCornerShape(14.dp), border = BorderStroke(1.dp, colors.outlineVariant),
                            color = colors.secondaryContainer, contentColor = colors.onSecondaryContainer,
                        ) {
                            Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                                Text("工具待批 · 逐项查看", style = MaterialTheme.typography.titleSmall)
                                Text("本会话 $own 项　直属子任务 ${reviews.size - own} 项", style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                    if (missingReview > 0) {
                        Text("本会话另有 $missingReview 项无有效申请，不能批准。可在原消息中拒绝。",
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            bottomBar = {
                if ((!previewMode || selectionState.selecting) && currentMessages.isNotEmpty()) {
                    Box(Modifier.fillMaxWidth().onGloballyPositioned { inputHeight = it.size.height }) {
                        // Keep the composer (including in-progress input) mounted, but never place it under selection.
                        Column(Modifier.layout { measurable, constraints ->
                            val child = measurable.measure(constraints)
                            if (selectionState.selecting) layout(constraints.minWidth, constraints.minHeight) {}
                            else layout(child.width, child.height) { child.placeRelative(0, 0) }
                        }) {
                            androidx.compose.runtime.key(conversation.id) {
                                if (!compactAsk) RelayStrip(conversation, contextTokens, currentChatModel?.maxContextTokens, assistant.name,
                                    proposal = relayCandidate,
                                    blocker = {
                                        val queue = vm.messageQueue.value
                                        val input = relayInput()
                                        when {
                                            vm.conversation.value != conversation -> "会话正在更新"
                                            input != null -> input
                                            conversation.isAwaitingToolApproval -> "等待工具审批"
                                            (messageQueue.paused || queue.paused) && (messageQueue.items.isNotEmpty() || queue.items.isNotEmpty()) -> "消息队列已暂停"
                                            messageQueue.items.isNotEmpty() || queue.items.isNotEmpty() -> "有排队消息"
                                            messageQueue.guidances.isNotEmpty() || queue.guidances.isNotEmpty() -> "有排队引导"
                                            liveGuidanceClaims != null || vm.liveGuidanceClaims.value != null || liveGuidanceEntries.isNotEmpty() -> "引导尚未处理完"
                                            loadingJob != null || vm.conversationJob.value != null -> "正在生成回复"
                                            processingStatus != null || vm.processingStatus.value != null -> "正在处理消息"
                                            sessionActivity != null || vm.sessionActivity.value != null -> "会话任务进行中"
                                            backgroundTasks.any { it.status == BackgroundShellStatus.RUNNING } ||
                                                vm.backgroundTasks.value.any { it.status == BackgroundShellStatus.RUNNING } -> "后台命令运行中"
                                            busySendSubmitting -> "正在提交消息"
                                            voice409.phase != VoicePhase.Off || asr409.isRecording -> "语音输入中"
                                            showHandover -> "正在预览接力"
                                            planExpanded || showPlanTransfer -> "清单面板已展开"
                                            previewMode || selectionState.selecting -> "正在预览或选择消息"
                                            topBarOverlayOpen -> "请先关闭菜单或面板"
                                            else -> null
                                        }
                                    },
                                    prepare = { preparedNote = it; showHandover = true },
                                    edit = { preparedCandidate = it; showHandover = true }, create = vm::createRelay,
                                    open = { id -> if (latestConversation.id == conversation.id) navigateToChatPage(navController, chatId = id) })
                            }
                            if (compactAsk) {
                                Box(Modifier.fillMaxWidth().navigationBarsPadding().imePadding()) {
                                    if (loadingJob != null) {
                                        TextButton(onClick = { requestStop() }) { Text("停止生成") }
                                    }
                                }
                            } else {
                                if (previousLink != null && conversation.messageNodes.isEmpty()) {
                                    relayReviewLabel(previousLink, inputState.editingMessage == null, inputState.textContent.text)?.let { label ->
                                        Text(label, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                                    }
                                }
                                if (configurationWarning != null && !conversation.isAwaitingToolApproval) {
                                    TextButton(onClick = vm::reviewConfiguration) {
                                        Text(if (loadingJob == null) "核对本分支配置" else "暂停并核对配置")
                                    }
                                }
                                suggestionUndo?.let { ticket ->
                                    if (ticket.after.snapshot.textVersion === inputState.textContent.text) {
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                            TextButton(onClick = {
                                                if (composerOwnerActive.value && suggestionUndo === ticket) {
                                                    suggestionUndo = null
                                                    if (inputState.undoSuggestion(latestConversation.id, ticket)) vm.saveComposer()
                                                }
                                            }) { Text("撤销填入") }
                                        }
                                    }
                                }
                                ChatInputContent(todos = emptyList())
                            }
                        }
                        if (selectionState.selecting) {
                            Surface(color = MaterialTheme.colorScheme.surface) {
                                Box(Modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(vertical = 4.dp),
                                    contentAlignment = Alignment.Center) {
                                    ChatSelectionToolbar(selectionState, conversation.messageNodes, previewMode,
                                        switchMode = { switchReadingMode(!previewMode) },
                                        onConfirm = {
                                            val now = vm.conversation.value
                                            if (now.id == latestConversation.id) selectionState.confirm(now.messageNodes)
                                        })
                                }
                            }
                        }
                    }
                }
            },
            containerColor = Color.Transparent,
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .onGloballyPositioned {
                        planHostOrigin = it.boundsInRoot().topLeft
                    }
                    .pointerInput(topBarMode, conversation.id) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            chatTopBarPointerActive = true
                            try {
                                var handled = false
                                do {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    val point = event.changes.firstOrNull { it.id == down.id }
                                    if (!handled && point != null && topBarMode == "scroll" && !latestTopBarOverlay.value) {
                                        val delta = point.position - down.position
                                        if (kotlin.math.abs(delta.y) >= 48.dp.toPx() &&
                                            kotlin.math.abs(delta.y) > kotlin.math.abs(delta.x)) {
                                            chatTopBarHidden = delta.y > 0f
                                            handled = true
                                        }
                                    }
                                } while (event.changes.any { it.pressed })
                            } finally {
                                chatTopBarPointerActive = false
                                chatTopBarInteraction++
                            }
                        }
                    },
            ) {
                if (currentMessages.isEmpty()) {
                    EmptyChatContent(
                        innerPadding = innerPadding,
                        assistant = assistant,
                        slogan = setting.displaySetting.emptyChatSlogan,
                        hazeState = backgroundHazeState,
                        input = {
                            ChatInputContent(
                                todos = emptyList(),
                                modifier = Modifier.fillMaxWidth(),
                                applyWindowInsets = false,
                            )
                        },
                    )
                } else {
                    // 普通消息和子代理通知共用同一段删除判断，生成中一律拦下
                    val deleteMessage: (UIMessage) -> Unit = { message ->
                        if (loadingJob != null) {
                            vm.showDeleteBlockedWhileGeneratingError()
                        } else {
                            vm.deleteMessage(message)
                        }
                    }
                    val review = remember(conversation, loadingJob) {
                        if (loadingJob == null) conversation.reviewTarget() else null
                    }
                    val exitPanel: (@Composable () -> Unit)? = if (review == null) null else ({
                        androidx.compose.runtime.key(review, vm) {
                            ReviewExit(vm, conversation, navController, review)
                        }
                    })
                    ChatList(
                        reviewExit = exitPanel,
                        innerPadding = innerPadding,
                        conversation = conversation,
                        state = chatListState,
                        previewListState = previewListState,
                        selectionState = selectionState,
                        loading = loadingJob != null,
                        compressing = sessionActivity == SessionActivity.Compressing,
                        onCreateNewChat = onCreateNewChat,
                        processingStatus = processingStatus,
                        previewMode = previewMode,
                        onPreviewModeChange = { switchReadingMode(it) },
                        settings = setting,
                        bubbleHazeState = backgroundHazeState,
                        contentSource = backgroundHazeState,
                        errors = errors,
                        onDismissError = onDismissError,
                        onClearAllErrors = onClearAllErrors,
                        onRegenerate = {
                            vm.regenerateAtMessage(it)
                        },
                        onEdit = {
                            vm.saveComposer()
                            inputState.editingMessage = it.id
                            inputState.setContents(it.parts)
                        },
                        onEditSubAgentNotice = { message, text ->
                            // 子代理通知的正文改写：直接写回会话，不进输入框的编辑状态
                            vm.handleMessageEdit(
                                parts = listOf(UIMessagePart.Text(text)),
                                messageId = message.id,
                            )
                        },
                        onForkMessage = { message ->
                            if (!creatingFork) {
                                if (latestConversation.todos.isEmpty()) createFork(message, false)
                                else pendingFork = message
                            }
                        },
                        onDelete = deleteMessage,
                        onDeleteSubAgentNotice = deleteMessage,
                        onUpdateMessage = { newNode ->
                            vm.selectMessageNode(newNode.id, newNode.selectIndex)
                        },
                        onClickSuggestion = { suggestion ->
                            val draft = inputState.suggestionDraft(conversation.id)
                            if (draft.needsChoice(guardSuggestion)) {
                                suggestionChoice = draft to suggestion
                            } else {
                                useSuggestion(draft, suggestion, append = false)
                            }
                        },
                        onTranslate = { message, locale ->
                            vm.translateMessage(message, locale)
                        },
                        onClearTranslation = { message ->
                            vm.clearTranslationField(message.id)
                        },
                        onJumpToMessage = { index -> switchReadingMode(false, index) },
                        onToolApproval = { toolCallId, approved, reason ->
                            if (!approved) vm.handleToolApproval(toolCallId, false, reason)
                        },
                        onToolAnswer = { toolCallId, answer ->
                            vm.handleToolAnswer(toolCallId, answer)
                        },
                        onToggleFavorite = { node ->
                            vm.toggleMessageFavorite(node)
                        },
                        onConversationSystemPromptChange = { newPrompt ->
                            vm.updateConversationSystemPrompt(newPrompt)
                        },
                        onTodosChange = vm::updateTodos,
                        onUpdateAssistant = vm::updateAssistant,
                        emptyHero = null,
                        )
                }
                // One joined background is drawn over the body and behind the transparent
                // top-bar buttons. The pill's measured bounds own both position and right edge.
                val anchor = planAnchor
                if (!selectionState.selecting && attachPlan && !topBarCollapsed && anchor != null) {
                    val density = LocalDensity.current
                    PlanLayer(with(density) { anchor.width.toDp() }, with(density) { anchor.height.toDp() },
                        Modifier.align(AbsoluteAlignment.TopLeft)
                            .width(with(density) { (anchor.right - planHostOrigin.x).coerceAtLeast(0f).toDp() })
                            .padding(top = with(density) { (anchor.top - planHostOrigin.y).coerceAtLeast(0f).toDp() },
                                bottom = bottomClearance))
                }
                // 详情浮层盖在聊天内容上方：不占 Scaffold 的布局，展开和收起都不会推挤聊天区。
                // 外层有 RowScope，直接写 AnimatedVisibility 会解析到 RowScope 的扩展，这里显式用顶层版本
                androidx.compose.animation.AnimatedVisibility(
                    visible = showDetails && !threePane && !selectionState.selecting,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = innerPadding.calculateTopPadding())
                        .fillMaxWidth(),
                    enter = expandVertically(
                        expandFrom = Alignment.Top,
                        animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
                    ) + fadeIn(),
                    exit = shrinkVertically(
                        shrinkTowards = Alignment.Top,
                        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                    ) + fadeOut(),
                ) {
                    ConversationDetailsPanel(
                        folderLabel = conversationFolders.firstOrNull { it.id == conversation.folderId }?.name
                            ?: stringResource(R.string.chat_page_folder_unfiled),
                        onFolder = { pickFolder() },
                        assistant = assistant,
                        model = currentChatModel,
                        settings = setting,
                        workspaces = workspaces,
                        folderWorkspaceName = folderWorkspaceName,
                        contextTokens = contextTokens,
                        messageCount = currentMessages.size,
                        previewState = requestPreviewState,
                        hazeState = backgroundHazeState,
                        onCollapse = { showDetails = false },
                        modifier = Modifier.padding(top = 4.dp, bottom = 6.dp),
                    )
                }
            }
        }
        // Overlay: changing visibility must not change the viewport and trigger a layout loop.
        if (!selectionState.selecting && compactAsk && !inlineVisible.value) {
            Box(Modifier.align(Alignment.BottomEnd).navigationBarsPadding().imePadding().padding(8.dp)) {
                androidx.compose.material3.FilledTonalButton(onClick = { showComposer = true }) {
                    Text("展开聊天")
                }
            }
        }
        // The transparent Scaffold top bar must not sit above a detached pill during hit testing.
        if (!selectionState.selecting && detachedPlanVisible(attachPlan, topBarCollapsed)) {
            PlanLayer(0.dp, 0.dp, Modifier.align(Alignment.TopEnd)
                .fillMaxWidth().statusBarsPadding()
                .padding(top = 9.dp, end = adaptiveHorizontalPaddingValue(8.dp), bottom = bottomClearance))
        }

        }
        // 横屏三栏：右栏是标签页式的看板，聊天区不再被弹层盖住
        if (threePane) {
            ColumnResizeHandle(onDrag = onChatResize)
            ChatSidePanelColumn(
                panes = openPanes,
                selected = selectedPane,
                onSelect = { selectedPaneName = it.name },
                onOpen = { openTab(it) },
                onClose = { closeTab(it) },
                // 右栏吃掉剩余宽度：左栏收起时中列左移，空出来的位置全给它
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .padding(start = 4.dp, top = 8.dp, end = 8.dp, bottom = 8.dp),
                // 右栏背后是页面背景，取背景那份 Haze 源；聊天内容的源只覆盖左边
                hazeState = backgroundHazeState,
            ) { pane ->
                when (pane) {
                    ChatSidePane.Details -> ConversationDetailsPanel(
                        folderLabel = conversationFolders.firstOrNull { it.id == conversation.folderId }?.name
                            ?: stringResource(R.string.chat_page_folder_unfiled),
                        onFolder = { pickFolder() },
                        assistant = assistant,
                        model = currentChatModel,
                        settings = setting,
                        workspaces = workspaces,
                        folderWorkspaceName = folderWorkspaceName,
                        contextTokens = contextTokens,
                        messageCount = currentMessages.size,
                        previewState = requestPreviewState,
                        hazeState = backgroundHazeState,
                        onCollapse = { closePane() },
                        embedded = true,
                        // 标签条已经有标题，内容里不再重复一行
                        showHeader = false,
                    )

                    ChatSidePane.TaskTree -> SubAgentTaskTree(
                        vm = vm,
                        conversationId = conversation.id,
                        onOpenConversation = { id ->
                            closePane()
                            navigateToChatPage(navController, chatId = id)
                        },
                        modifier = Modifier.fillMaxSize(),
                        showTitle = false,
                    )

                    ChatSidePane.Status -> ConversationStatusPane(
                    visibleRows = me.rerere.rikkahub.ui.components.ai.guidanceRows(inputState.messageContent.any { it is UIMessagePart.Image }, inputState.textContent.text.isNotBlank()),
                        todos = conversation.todos,
                        guidances = messageQueue.guidances,
                        assistant = assistant,
                        hideCompletedTodos = setting.displaySetting.hideCompletedTodoCard,
                        onTodosChange = vm::updateTodos,
                        onUpdateAssistant = vm::updateAssistant,
                        onGuidanceToggleMode = vm::toggleGuidanceMode,
                        onGuidanceRemove = vm::removeGuidance,
                        conversationId = conversation.id,
                        liveGuidanceEntries = liveGuidanceEntries,
                        onLiveGuidanceModeChange = vm::setLiveGuidancePersistence,
                        onLiveGuidanceNextMessage = vm::armLiveGuidanceForNextMessage,
                        onLiveGuidanceCancel = vm::cancelLiveGuidance,
                        liveGuidanceSwipeIds = liveGuidanceSwipeIds,
                        liveGuidanceActionIds = vm.liveGuidanceActionIds,
                        modifier = Modifier.fillMaxSize(),
                    )

                    ChatSidePane.Changes -> TurnChangesPane(
                        parts = lastAssistantMessage?.parts.orEmpty(),
                        assistant = assistant,
                        conversationId = conversation.id,
                        hasChanges = turnEditedFiles.isNotEmpty(),
                        modifier = Modifier.fillMaxSize(),
                    )

                    ChatSidePane.Usage -> Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 20.dp)
                            .padding(top = 4.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ConversationUsageDetails(
                            messages = currentMessages,
                            contextLength = currentChatModel?.effectiveContextWindow,
                        )
                    }

                    ChatSidePane.Files -> ChatFilesPickerContent(
                        inputState = inputState,
                        setting = setting,
                        conversation = conversation,
                        folderWorkspaceName = folderWorkspaceName,
                        assistant = assistant,
                        chatModel = currentChatModel,
                        vm = vm,
                        attachmentPickerActions = attachmentPickerActions,
                        onStartVoiceMode = onStartVoiceMode,
                        onDismiss = { closePane() },
                        modifier = Modifier.fillMaxSize(),
                    )

                    ChatSidePane.Workspace -> WorkspaceFilesPane(
                        workspaceIds = assistant.allWorkspaceIds.map { it.toString() },
                        workspaces = workspaces,
                        modifier = Modifier.fillMaxSize(),
                    )

                    ChatSidePane.Terminal -> WorkspaceTerminalPane(
                        workspaceIds = assistant.allWorkspaceIds.map { it.toString() },
                        workspaces = workspaces,
                        modifier = Modifier.fillMaxSize(),
                    )

                    ChatSidePane.ModelPicker -> ModelListContent(
                        state = chatModelListState,
                        onSelect = { model -> vm.setChatModel(model) },
                        onDismiss = { closePane() },
                        modifier = Modifier.fillMaxSize(),
                    )

                    ChatSidePane.BackgroundTasks -> BackgroundTasksContent(
                        tasks = backgroundTasks,
                        onStop = vm::stopBackgroundTask,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 16.dp)
                            .padding(bottom = 16.dp),
                    )
                }
            }
        }
        }
        }

        // 竖屏的后台任务弹层；横屏那份由上面的右侧栏接管
        if (showBackgroundTasks && !threePane) {
            BackgroundTasksSheet(
                tasks = backgroundTasks,
                onStop = vm::stopBackgroundTask,
                onDismiss = { showBackgroundTasks = false },
            )
        }

        interruptAsk?.let { (target, snapshot) ->
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { interruptAsk = null },
                title = { Text("取消这次提问并立即发送？") },
                text = { Text("提问 ${target.tool.toolCallId.take(80)}：${target.tool.input.take(240)}\n不会提交问题答案。") },
                dismissButton = { TextButton(onClick = { interruptAsk = null }) { Text("保留提问") } },
                confirmButton = {
                    TextButton(onClick = {
                        if (interruptAsk != null && !busySendSubmitting && composerOwnerActive.value) {
                            interruptAsk = null
                            busySendSubmitting = true
                            scope.launch {
                                try {
                                    if (labService.resolveAsk(target, null, "用户打断", snapshot.parts).await()) {
                                        clearAcceptedComposerSnapshot(snapshot)
                                    } else toaster.show("打断受阻，请检查工作区和审批；消息和附件已保留", type = ToastType.Error)
                                } finally { busySendSubmitting = false }
                            }
                        }
                    }) { Text("取消提问并发送") }
                },
            )
        }
        busySendSnapshot?.let { snapshot ->
            BusySendDialog(
                snapshot = snapshot,
                submitting = busySendSubmitting,
                onDismiss = { if (!busySendSubmitting) busySendSnapshot = null },
                onQueue = queue@{
                    if (busySendSubmitting || latestConversation.id != snapshot.conversationId) return@queue
                    if (currentChatModel == null) {
                        toaster.show(context.getString(R.string.media_creation_page_select_model_first), type = ToastType.Error)
                        return@queue
                    }
                    if (contextLimitBlocksSend) {
                        toaster.show(contextLimitMessage, type = ToastType.Error)
                        return@queue
                    }
                    if (vm.sendAfterCurrent(snapshot.conversationId, snapshot.parts)) {
                        clearAcceptedComposerSnapshot(snapshot)
                        busySendSnapshot = null
                    } else {
                        toaster.show(context.getString(R.string.chat_page_busy_rejected), type = ToastType.Error)
                    }
                },
                onGuide = { persistent -> submitBusyGuidance(snapshot, persistent) },
                onLegacyInterrupt = {
                    if (!busySendSubmitting && latestConversation.id == snapshot.conversationId) {
                        busySendSnapshot = null
                        sendInterjectSnapshot(snapshot)
                    }
                },
            )
        }

        pendingFork?.let { message ->
            var copyPlan by remember(message.id) { mutableStateOf(true) }
            AnimatedAlertDialog(
                onDismissRequest = { pendingFork = null },
                title = { Text("创建会话分支") },
                text = {
                    Column {
                        Row(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
                                value = copyPlan,
                                role = androidx.compose.ui.semantics.Role.Checkbox,
                                onValueChange = { copyPlan = it },
                            ).padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            androidx.compose.material3.Checkbox(checked = copyPlan, onCheckedChange = null)
                            Text("复制当前清单（${conversation.todos.size} 个节点）", Modifier.padding(start = 8.dp))
                        }
                        Text(conversation.todos.executionSummary().explain(), style = MaterialTheme.typography.bodySmall)
                        Text(if (copyPlan) "复制创建时的最新进度，不是这条消息当时的记录。两个清单之后各自修改。"
                            else "新分支的清单为空，原会话不受影响。")
                    }
                },
                confirmButton = {
                    TextButton(onClick = { createFork(message, copyPlan) }) { Text("创建分支") }
                },
                dismissButton = {
                    TextButton(onClick = { pendingFork = null }) { Text(stringResource(R.string.assistant_page_cancel)) }
                },
            )
        }

        if (showCompressAndSendDialog) {
            AnimatedAlertDialog(
                onDismissRequest = { showCompressAndSendDialog = false },
                title = { Text(stringResource(R.string.chat_page_compress_before_send_title)) },
                text = { Text(stringResource(R.string.chat_page_compress_before_send_desc)) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            showCompressAndSendDialog = false
                            submitInput()
                        }
                    ) {
                        Text(stringResource(R.string.chat_page_compress_and_send))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showCompressAndSendDialog = false }) {
                        Text(stringResource(R.string.assistant_page_cancel))
                    }
                },
            )
        }

        if (showUsageSheet && !threePane) {
            // 默认允许半展开，show() 会先停在半屏，得用手再拉一次；这里只留 Hidden / Expanded
            val usageSheetState = rememberBottomSheetState(
                initialValue = SheetValue.Hidden,
                enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
            )
            ModalBottomSheet(
                onDismissRequest = { showUsageSheet = false },
                sheetState = usageSheetState,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                        .padding(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.chat_message_usage_title),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    ConversationUsageDetails(
                        messages = currentMessages,
                        contextLength = currentChatModel?.effectiveContextWindow,
                    )
                }
            }
        }

        if (showTaskTree && !threePane) {
            SubAgentTaskSheet(
                vm = vm,
                conversationId = conversation.id,
                hazeState = backgroundHazeState,
                onDismiss = { showTaskTree = false },
                onOpenConversation = { id ->
                    showTaskTree = false
                    navigateToChatPage(navController, chatId = id)
                },
            )
        }

        folderPick?.let { pick ->
            FolderPicker(pick, conversationFolders, vm::folderMove) { folderPick = null }
        }

        RikkaConfirmDialog(
            show = showDeleteConfirm,
            title = stringResource(R.string.confirm_delete),
            confirmText = stringResource(R.string.delete),
            dismissText = stringResource(R.string.cancel),
            onConfirm = {
                showDeleteConfirm = false
                scope.launch {
                    vm.deleteConversation(conversation).join()
                    navigateToChatPage(navController)
                }
            },
            onDismiss = { showDeleteConfirm = false },
            text = { Text(stringResource(R.string.chat_page_delete_conversation_confirm)) },
        )

        if (showFilesSheet && !threePane) {
            ChatFilesPickerSheet(
                inputState = inputState,
                setting = setting,
                conversation = conversation,
                folderWorkspaceName = folderWorkspaceName,
                assistant = assistant,
                chatModel = currentChatModel,
                vm = vm,
                attachmentPickerActions = attachmentPickerActions,
                onStartVoiceMode = onStartVoiceMode,
                onDismiss = { showFilesSheet = false },
            )
        }

        // 横屏用右侧栏里的那份，这里只在竖屏组合
        if (!threePane) {
            ModelListSheet(state = chatModelListState) { model ->
                vm.setChatModel(model)
            }
        }
    }
}

@Composable
private fun ChatFilesPickerSheet(
    inputState: ChatInputState,
    setting: Settings,
    conversation: Conversation,
    folderWorkspaceName: String?,
    assistant: Assistant,
    chatModel: Model?,
    vm: ChatVM,
    attachmentPickerActions: ChatAttachmentPickerActions,
    onStartVoiceMode: () -> Unit,
    onDismiss: () -> Unit,
) {
    val filesSheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
    )
    ModalBottomSheet(
        sheetState = filesSheetState,
        onDismissRequest = onDismiss,
    ) {
        ChatFilesPickerContent(
            inputState = inputState,
            setting = setting,
            conversation = conversation,
            folderWorkspaceName = folderWorkspaceName,
            assistant = assistant,
            chatModel = chatModel,
            vm = vm,
            attachmentPickerActions = attachmentPickerActions,
            onStartVoiceMode = onStartVoiceMode,
            onDismiss = onDismiss,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** 附件、工作区、搜索、扩展这些入口的本体：不含外层弹层，横屏时整块放进右侧栏 */
@Composable
private fun ChatFilesPickerContent(
    inputState: ChatInputState,
    setting: Settings,
    conversation: Conversation,
    folderWorkspaceName: String?,
    assistant: Assistant,
    chatModel: Model?,
    vm: ChatVM,
    attachmentPickerActions: ChatAttachmentPickerActions,
    onStartVoiceMode: () -> Unit,
    onDismiss: () -> Unit,
    // 弹层里保持 wrap：sheet 的高度跟着内容走，别被撑成整屏；侧栏里传 fillMaxSize
    modifier: Modifier = Modifier,
) {
    val voiceState by vm.voiceSession.state.collectAsStateWithLifecycle()
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    var showCompressDialog by remember { mutableStateOf(false) }

    fun dismissAll() {
        showCompressDialog = false
        onDismiss()
    }

    Box(modifier = modifier) {
        FilesPicker(
            conversation = conversation,
            folderWorkspaceName = folderWorkspaceName,
            state = inputState,
            assistant = assistant,
            chatModel = chatModel,
            mcpManager = vm.mcpManager,
            onCompressContext = vm::handleCompressContext,
            onUpdateAssistant = vm::updateAssistant,
            onUpdateWorkspaceCwd = vm::updateWorkspaceCwd,
            onUpdateSearchMode = { mode ->
                vm.updateSearch(
                    enableWebSearch = mode == SearchMode.LOCAL,
                    builtInSearch = mode == SearchMode.BUILT_IN,
                )
            },
            onToggleSearchService = { id ->
                vm.updateSettings { latest ->
                    val defaultId = latest.searchServices
                        .getOrNull(latest.searchServiceSelected)
                        ?.id
                        ?.toString()
                    val current = latest.enabledSearchServiceIds.ifEmpty {
                        if (defaultId != null) setOf(defaultId) else emptySet()
                    }
                    val next = when {
                        id !in current -> current + id
                        current.size > 1 -> current - id
                        else -> current
                    }
                    latest.copy(enabledSearchServiceIds = next)
                }
            },
            showCompressDialog = showCompressDialog,
            onShowCompressDialogChange = { showCompressDialog = it },
            onDismiss = { dismissAll() },
            onTakePic = attachmentPickerActions.onTakePicture,
            onPickImage = attachmentPickerActions.onPickImage,
            onPickVideo = attachmentPickerActions.onPickVideo,
            onPickAudio = attachmentPickerActions.onPickAudio,
            onPickFile = attachmentPickerActions.onPickFile,
            onSketch = attachmentPickerActions.onSketch,
            onStartVoiceMode = if (
                setting.getSelectedASRProvider()?.supportsServerVadVoiceMode == true &&
                voiceState.phase == VoicePhase.Off
            ) {
                {
                    dismissAll()
                    focusManager.clearFocus(force = true)
                    keyboardController?.hide()
                    onStartVoiceMode()
                }
            } else null,
        )
    }
}

// 横屏三栏的整体缩放：0.75 就是整体缩小 25%
private const val LANDSCAPE_UI_SCALE = 0.75f

// 横屏三栏左栏的宽度（缩放后的 dp）
private val LANDSCAPE_SIDEBAR_WIDTH = 300.dp

/** 右栏的「本轮改动」标签页：和消息下面那一行同源，只是换了个位置 */
@Composable
private fun TurnChangesPane(
    parts: List<UIMessagePart>,
    assistant: Assistant,
    conversationId: Uuid,
    hasChanges: Boolean,
    modifier: Modifier = Modifier,
) {
    if (!hasChanges) {
        Box(
            modifier = modifier.padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = stringResource(R.string.chat_page_turn_changes_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 4.dp, bottom = 16.dp),
    ) {
        EditedFilesList(
            parts = parts,
            assistant = assistant,
            conversationId = conversationId,
            isLastMessage = true,
        )
    }
}

// 顶栏按钮统一尺寸：45dp 的按钮配 22.5dp 的图标（原来是 40dp/20dp，等比放大 12.5%），
// 按钮和图标保持 2:1，圆角、间距关系都不变。
private val TopBarButtonSize = 45.dp
private val TopBarButtonIconSize = 22.5.dp

/** Hiding may start only when no pointer is active and no overlay owns the top bar. */
internal fun detachedPlanVisible(attached: Boolean, collapsed: Boolean) = attached && collapsed

internal fun chatTopBarHideDelayAllowed(pointerActive: Boolean, overlayOpen: Boolean): Boolean =
    !pointerActive && !overlayOpen

@Composable
private fun TopBar(
    hazeState: HazeState,
    settings: Settings,
    assistant: Assistant,
    chatModel: Model?,
    folderId: Uuid?,
    folders: List<Folder>,
    hasMessages: Boolean,
    threePane: Boolean,
    sidebarOpen: Boolean,
    onOpenSidebar: () -> Unit,
    collapsed: Boolean,
    onExpand: () -> Unit,
    onInteraction: () -> Unit,
    onFolderMenuVisibilityChanged: (Boolean) -> Unit,
    onPageMenuVisibilityChanged: (Boolean) -> Unit,
    showCapsuleBackground: Boolean,
    onNewChat: () -> Unit,
    onShowTaskTree: () -> Unit,
    onShowModelPicker: () -> Unit,
    onSelectFolder: (Uuid?) -> Unit,
    onCreateFolder: () -> Unit,
    onLab: () -> Unit,
    onShowOverview: () -> Unit,
    onHandover: () -> Unit,
    onPreviousRelay: (() -> Unit)?,
    onNextRelay: (() -> Unit)?,
    onPlanTransfer: (() -> Unit)?,
    onExport: () -> Unit,
    onDelete: () -> Unit,
    planAttached: Boolean,
    onPlanAnchorPositioned: (Rect) -> Unit,
    detailsExpanded: Boolean,
    onToggleDetails: () -> Unit,
) {
    val effect = settings.displaySetting.effectiveBackgroundEffect
    // 着色交给 chatInputHaze，按当前档位读滑杆；按钮自己只在关闭特效时铺实色
    fun effectColor(base: Color): Color =
        if (effect == BackgroundEffectType.OFF) base else Color.Transparent
    val effectBorder = if (effect == BackgroundEffectType.BLUR) {
        BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    } else {
        null
    }

    TopAppBar(
        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
        title = {
            // 横屏三栏的顶栏只留菜单、新建和会话菜单：模型、详情、任务树都在右栏的标签页里。
            // 胶囊放在标题位：这里只拿到菜单与右侧按钮之间的剩余宽度，文件夹名超长时按这份宽度截断，
            // 放在导航位则会顶到右边的按钮上
            if (!collapsed && !threePane && chatModel != null) {
                ChatModelFolderPill(
                    settings = settings,
                    model = chatModel,
                    folderId = folderId,
                    folders = folders,
                    onSelectFolder = onSelectFolder,
                    onCreateFolder = onCreateFolder,
                    onShowModelPicker = onShowModelPicker,
                    hazeState = hazeState,
                    modifier = Modifier.padding(start = 2.dp),
                    onInteraction = onInteraction,
                    onMenuVisibilityChanged = onFolderMenuVisibilityChanged,
                )
            }
        },
        navigationIcon = {
            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
                Row(
                    // 全宽模式下顶栏两侧不再留白，仍然保留状态栏与刘海的 inset
                    modifier = Modifier.padding(start = adaptiveHorizontalPaddingValue(12.dp)),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val navShape = when {
                        LocalFullWidthComponents.current -> RoundedCornerShape(0.dp)
                        else -> CircleShape
                    }
                    val expandAction = stringResource(R.string.chat_page_show_controls)
                    val latestExpand = rememberUpdatedState(onExpand)
                    val navColor = MaterialTheme.colorScheme.surfaceContainerLow
                    // 横屏三栏里这是左栏的开合，竖屏还是把抽屉拉出来
                    Surface(
                        onClick = {
                            onInteraction()
                            onOpenSidebar()
                        },
                        modifier = Modifier
                            .size(TopBarButtonSize)
                            .then(if (collapsed) Modifier
                                .semantics {
                                    customActions = listOf(CustomAccessibilityAction(expandAction) { onExpand(); true })
                                }
                                .pointerInput(Unit) {
                                    awaitEachGesture {
                                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                        var claimed = false
                                        do {
                                            val e = awaitPointerEvent(PointerEventPass.Initial)
                                            val point = e.changes.firstOrNull { it.id == down.id }
                                            if (point != null && !claimed && point.pressed) {
                                                val delta = point.position - down.position
                                                if (delta.x > 18.dp.toPx() && delta.x > kotlin.math.abs(delta.y)) {
                                                    point.consume()
                                                    claimed = true
                                                }
                                            }
                                            if (claimed) point?.consume()
                                        } while (e.changes.any { it.pressed })
                                        if (claimed) latestExpand.value()
                                    }
                                } else Modifier)
                            .appButtonShadow(navShape, 2.dp)
                            .clip(navShape)
                            .background(effectColor(navColor))
                            .chatInputHaze(
                                hazeState = hazeState,
                                displaySetting = settings.displaySetting,
                                containerColor = navColor,
                                shape = navShape,
                            )
                            // 描边画在模糊层之后，否则会被糊掉
                            .then(
                                if (effectBorder != null) {
                                    Modifier.border(effectBorder, navShape)
                                } else {
                                    Modifier
                                }
                            ),
                        shape = navShape,
                        color = Color.Transparent,
                    ) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Icon(
                                HugeIcons.Menu03,
                                "Messages",
                                modifier = Modifier.size(TopBarButtonIconSize),
                                // 左栏展开时按钮提亮，和详情按钮同一套反馈
                                tint = if (threePane && sidebarOpen) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    LocalContentColor.current
                                },
                            )
                        }
                    }
                }
            }
        },
        actions = {
            if (!collapsed) Row(
                modifier = Modifier.padding(end = adaptiveHorizontalPaddingValue(8.dp)),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // 和左侧的会话胶囊共用同一个容器，入口之间同样用一条细线隔开，
                // 顶栏两头的胶囊才是同一套东西
                TopBarPill(
                    settings = settings,
                    hazeState = hazeState,
                    joinedBackground = planAttached,
                    modifier = Modifier.onGloballyPositioned {
                        onPlanAnchorPositioned(it.boundsInRoot())
                    },
                ) {
                    // 详情和任务树在横屏是右栏的标签页，顶栏不再重复两个入口
                    if (!threePane) {
                        IconButton(
                            onClick = {
                                onInteraction()
                                onToggleDetails()
                            },
                            modifier = Modifier.size(TopBarButtonSize),
                        ) {
                            Icon(
                                HugeIcons.Layers01,
                                stringResource(R.string.chat_page_details_button),
                                modifier = Modifier.size(TopBarButtonIconSize),
                                // 展开时按钮跟着提亮，顶栏一眼能看出详情面板是开着的
                                tint = if (detailsExpanded) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    LocalContentColor.current
                                },
                            )
                        }

                        TopBarPillDivider()

                        IconButton(
                            onClick = {
                                onInteraction()
                                onShowTaskTree()
                            },
                            modifier = Modifier.size(TopBarButtonSize),
                        ) {
                            Icon(
                                HugeIcons.Flowchart01,
                                stringResource(R.string.chat_task_tree_button),
                                modifier = Modifier.size(TopBarButtonIconSize),
                            )
                        }

                        TopBarPillDivider()
                    }

                    IconButton(
                        onClick = {
                            onInteraction()
                            onNewChat()
                        },
                        modifier = Modifier.size(TopBarButtonSize),
                    ) {
                        Icon(HugeIcons.PencilEdit01, "New Message", modifier = Modifier.size(TopBarButtonIconSize))
                    }

                    TopBarPillDivider()

                    ChatPageMenu(
                        enabled = hasMessages,
                        onLab = onLab,
                        onShowOverview = onShowOverview,
                        onHandover = onHandover,
                        onPreviousRelay = onPreviousRelay,
                        onNextRelay = onNextRelay,
                        onPlanTransfer = onPlanTransfer,
                        onExport = onExport,
                        onDelete = onDelete,
                        onInteraction = onInteraction,
                        onMenuVisibilityChanged = onPageMenuVisibilityChanged,
                    )
                }
            }
        },
    )
}


/**
 * 顶栏两侧共用的胶囊容器：同高、同圆角、同投影，模糊与描边也只有这一份实现。
 *
 * 里面的入口各自点击，段与段之间用 [TopBarPillDivider] 隔开。
 * 关闭背景特效时容器自己铺实色，开着时着色交给 chatInputHaze。
 */
@Composable
private fun TopBarPill(
    settings: Settings,
    hazeState: HazeState,
    modifier: Modifier = Modifier,
    joinedBackground: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    val effect = settings.displaySetting.effectiveBackgroundEffect
    val shape = if (LocalFullWidthComponents.current) {
        RoundedCornerShape(0.dp)
    } else {
        RoundedCornerShape(50)
    }
    val containerColor = MaterialTheme.colorScheme.surfaceContainerLow

    Row(
        modifier = modifier
            .height(TopBarButtonSize)
            .then(if (joinedBackground) Modifier else Modifier
            .appButtonShadow(shape, 2.dp)
            .clip(shape)
            .background(if (effect == BackgroundEffectType.OFF) containerColor else Color.Transparent)
            .chatInputHaze(
                hazeState = hazeState,
                displaySetting = settings.displaySetting,
                containerColor = containerColor,
                shape = shape,
            )
            // 描边画在模糊层之后，否则会被糊掉
            .then(
                if (effect == BackgroundEffectType.BLUR) {
                    Modifier.border(
                        BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                        shape,
                    )
                } else {
                    Modifier
                }
            )),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 入口按 45dp 铺满胶囊，不被 M3 的最小触控尺寸撑大，左右两侧才同高
        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
            content()
        }
    }
}

/** 胶囊里两个入口之间的细线：只切中间一段，胶囊还是一整块。 */
@Composable
private fun TopBarPillDivider() {
    Box(
        modifier = Modifier
            .width(1.dp)
            .height(18.dp)
            .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
    )
}


/**
 * 顶栏的会话胶囊：左半边是会话文件夹，右边是当前模型。
 *
 * 两部分各点各的：文件夹打开选单，模型打开模型选择面板。整块放在 AppBar 的标题位，
 * 标题位只拿到菜单按钮与右侧按钮之间的剩余宽度，文件夹名过长时按这份宽度截断。
 * 供应商图标让位给文件名：标题位在手机上一共一百多 dp，两个图标加名字放不下，
 * 供应商在模型选择面板里仍然看得到。
 */
@Composable
private fun ChatModelFolderPill(
    settings: Settings,
    model: Model,
    folderId: Uuid?,
    folders: List<Folder>,
    onSelectFolder: (Uuid?) -> Unit,
    onCreateFolder: () -> Unit,
    onShowModelPicker: () -> Unit,
    hazeState: HazeState,
    onInteraction: () -> Unit,
    onMenuVisibilityChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val folder = folders.firstOrNull { it.id == folderId }
    var menuExpanded by remember { mutableStateOf(false) }

    LaunchedEffect(menuExpanded) {
        onMenuVisibilityChanged(menuExpanded)
    }

    TopBarPill(
        settings = settings,
        hazeState = hazeState,
        modifier = modifier,
    ) {
        Box {
            Row(
                modifier = Modifier
                    .height(TopBarButtonSize)
                    .clickable {
                        onInteraction()
                        menuExpanded = true
                    }
                    .padding(start = 8.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    HugeIcons.Folder01,
                    stringResource(R.string.chat_page_folder_pill),
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = folder?.name ?: stringResource(R.string.chat_page_folder_unfiled),
                    modifier = Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            ChatFolderMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
                folders = folders,
                selectedFolderId = folderId,
                onSelect = { selected ->
                    onInteraction()
                    menuExpanded = false
                    onSelectFolder(selected)
                },
                onCreateFolder = {
                    onInteraction()
                    menuExpanded = false
                    onCreateFolder()
                },
            )
        }

        TopBarPillDivider()

        Row(
            modifier = Modifier
                .height(TopBarButtonSize)
                .clickable {
                    onInteraction()
                    onShowModelPicker()
                }
                .padding(start = 6.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AutoAIIcon(name = model.modelId, color = Color.Transparent)
        }
    }
}

// 胶囊里的文件夹选单：未归类排在最上面，当前归属打勾
@Composable
private fun ChatFolderMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    folders: List<Folder>,
    selectedFolderId: Uuid?,
    onSelect: (Uuid?) -> Unit,
    onCreateFolder: () -> Unit,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
    ) {
        Text(
            text = stringResource(R.string.chat_page_folder_pill),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        FolderMenuItem(
            label = stringResource(R.string.chat_page_folder_unfiled),
            selected = selectedFolderId == null,
            onClick = { onSelect(null) },
        )
        folders.forEach { folder ->
            FolderMenuItem(
                label = folder.name,
                selected = folder.id == selectedFolderId,
                onClick = { onSelect(folder.id) },
            )
        }
        if (folders.isEmpty()) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.chat_page_folder_empty)) },
                onClick = {},
                enabled = false,
            )
        }
        HorizontalDivider()
        DropdownMenuItem(
            text = { Text(stringResource(R.string.chat_page_create_folder)) },
            leadingIcon = { Icon(HugeIcons.FolderAdd, contentDescription = null) },
            onClick = onCreateFolder,
        )
    }
}

@Composable
private fun FolderMenuItem(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val trailingIcon: (@Composable () -> Unit)? = if (selected) {
        {
            Icon(
                HugeIcons.Tick01,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
        }
    } else {
        null
    }
    DropdownMenuItem(
        text = {
            Text(
                text = label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        onClick = onClick,
        leadingIcon = {
            Icon(
                HugeIcons.Folder01,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
        },
        trailingIcon = trailingIcon,
    )
}


@Composable
private fun EmptyChatContent(
    innerPadding: PaddingValues,
    assistant: Assistant,
    slogan: String,
    hazeState: HazeState,
    input: @Composable () -> Unit,
) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .padding(innerPadding)
            .imePadding(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .heightIn(min = maxHeight)
                .navigationBarsPadding()
                .padding(vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            EmptyChatHero(
                assistant = assistant,
                slogan = slogan,
                hazeState = hazeState,
            )
            Spacer(Modifier.height(16.dp))
            input()
        }
    }
}

@Composable
private fun EmptyChatHero(
    assistant: Assistant,
    slogan: String,
    hazeState: HazeState,
) {
    val settings = LocalSettings.current
    val effect = settings.displaySetting.effectiveBackgroundEffect
    val shape = RoundedCornerShape(28.dp)
    val baseColor = MaterialTheme.colorScheme.surfaceContainerLow
    Column(
        modifier = Modifier
            .padding(horizontal = 40.dp)
            .clip(shape)
            .then(
                if (effect != BackgroundEffectType.OFF) {
                    Modifier.chatInputHaze(
                        hazeState = hazeState,
                        displaySetting = settings.displaySetting,
                        containerColor = baseColor,
                        shape = shape,
                    )
                } else {
                    Modifier
                }
            )
            // 描边画在模糊层之后，否则会被糊掉
            .then(
                if (effect == BackgroundEffectType.BLUR) {
                    Modifier.border(
                        BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                        shape,
                    )
                } else {
                    Modifier
                }
            )
            .padding(horizontal = 28.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        UIAvatar(
            name = assistant.name,
            value = assistant.avatar,
            avatarSize = 88.dp,
            shape = CircleShape,
        )
        Text(
            text = slogan.ifBlank { stringResource(R.string.chat_empty_default_slogan) },
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

// 顶栏右侧的会话菜单；空对话没有内容可概览、导出或删除，菜单项全部置灰
@Composable
private fun ChatPageMenu(
    enabled: Boolean,
    onLab: () -> Unit,
    onShowOverview: () -> Unit,
    onHandover: () -> Unit,
    onPreviousRelay: (() -> Unit)?,
    onNextRelay: (() -> Unit)?,
    onPlanTransfer: (() -> Unit)?,
    onExport: () -> Unit,
    onDelete: () -> Unit,
    onInteraction: () -> Unit,
    onMenuVisibilityChanged: (Boolean) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }

    LaunchedEffect(expanded) {
        onMenuVisibilityChanged(expanded)
    }

    val itemCount = if (onPlanTransfer == null) 3 else 5 + listOfNotNull(onPreviousRelay, onNextRelay).size
    @Composable
    fun MenuItem(
        text: String,
        icon: ImageVector,
        index: Int,
        count: Int,
        destructive: Boolean = false,
        onClick: () -> Unit,
    ) {
        DropdownMenuItem(
            text = { Text(text) },
            onClick = {
                expanded = false
                onInteraction()
                onClick()
            },
            shape = MenuDefaults.itemShape(index = index, count = count).shape,
            leadingIcon = { Icon(icon, contentDescription = null) },
            enabled = enabled,
            colors = if (destructive) {
                val errorColor = MaterialTheme.colorScheme.error
                MenuDefaults.itemColors(textColor = errorColor, leadingIconColor = errorColor)
            } else {
                MenuDefaults.itemColors()
            },
        )
    }

    Box {
        IconButton(
            onClick = {
                onInteraction()
                expanded = true
            },
            modifier = Modifier.size(TopBarButtonSize),
        ) {
            Icon(
                HugeIcons.MoreVertical,
                stringResource(R.string.more_options),
                modifier = Modifier.size(TopBarButtonIconSize),
            )
        }
        DropdownMenuPopup(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            DropdownMenuGroup(shapes = MenuDefaults.groupShape(index = 0, count = 2)) {
                MenuItem(
                    text = stringResource(R.string.chat_page_conversation_map),
                    icon = HugeIcons.LeftToRightListBullet,
                    index = 0,
                    count = itemCount,
                    onClick = onShowOverview,
                )
                MenuItem(
                    text = stringResource(R.string.export_title),
                    icon = HugeIcons.Share04,
                    index = 1,
                    count = itemCount,
                    onClick = onExport,
                )
                if (onPlanTransfer != null) {
                    MenuItem("清单接力", HugeIcons.Flowchart01, 2, itemCount, onClick = onPlanTransfer)
                    MenuItem("会话接力", HugeIcons.Layers01, 3, itemCount, onClick = onHandover)
                    if (onPreviousRelay != null) MenuItem("上一段会话", HugeIcons.Layers01, 4, itemCount, onClick = onPreviousRelay)
                    if (onNextRelay != null) MenuItem("下一段会话", HugeIcons.Layers01, itemCount - 2, itemCount, onClick = onNextRelay)
                }
                MenuItem("Lab 任务", HugeIcons.Layers01, itemCount - 1, itemCount, onClick = onLab)
            }
            Spacer(Modifier.height(MenuDefaults.GroupSpacing))
            DropdownMenuGroup(shapes = MenuDefaults.groupShape(index = 1, count = 1)) {
                MenuItem(
                    text = stringResource(R.string.delete),
                    icon = HugeIcons.Delete01,
                    index = 0,
                    count = 1,
                    destructive = true,
                    onClick = onDelete,
                )
            }
        }
    }
}
