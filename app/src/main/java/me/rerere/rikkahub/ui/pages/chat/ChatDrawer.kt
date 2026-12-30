package me.rerere.rikkahub.ui.pages.chat

import androidx.activity.ComponentActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.platform.LocalDensity
import me.rerere.rikkahub.ui.hooks.rememberSharedPreferenceString
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.ArrowUp01
import me.rerere.hugeicons.stroke.ChartColumn
import me.rerere.hugeicons.stroke.Folder01
import me.rerere.hugeicons.stroke.GridView
import me.rerere.hugeicons.stroke.LeftToRightListBullet
import me.rerere.hugeicons.stroke.Image02
import me.rerere.hugeicons.stroke.ImageToVideo
import me.rerere.hugeicons.stroke.InLove
import me.rerere.hugeicons.stroke.LanguageCircle
import me.rerere.hugeicons.stroke.LookTop
import me.rerere.hugeicons.stroke.PencilEdit01
import me.rerere.hugeicons.stroke.Search01
import me.rerere.hugeicons.stroke.Settings03
import me.rerere.hugeicons.stroke.Sorting01
import me.rerere.hugeicons.stroke.Sparkles
import me.rerere.hugeicons.stroke.Tick01
import me.rerere.hugeicons.stroke.TransactionHistory
import me.rerere.rikkahub.BuildConfig
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.datastore.ConversationSortOrder
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Avatar
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.Folder
import me.rerere.rikkahub.data.repository.FolderMoveBlocked
import me.rerere.rikkahub.service.FolderRequest
import me.rerere.rikkahub.service.FolderPlan
import me.rerere.rikkahub.service.FolderScope
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.ui.components.ai.AssistantPicker
import me.rerere.rikkahub.ui.components.ai.WorkspaceSelectSheet
import me.rerere.rikkahub.ui.components.ui.BackupReminderCard
import me.rerere.rikkahub.ui.components.ui.Greeting
import me.rerere.rikkahub.ui.components.ui.UIAvatar
import me.rerere.rikkahub.ui.components.ui.UpdateCard
import me.rerere.rikkahub.ui.components.ui.glassColor
import me.rerere.rikkahub.ui.components.ui.glassSurface
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.context.Navigator
import me.rerere.rikkahub.ui.hooks.rememberDrawerAvatarBoundsTransform
import me.rerere.rikkahub.ui.hooks.DrawerSettingsAvatarKey
import me.rerere.rikkahub.ui.hooks.EditStateContent
import me.rerere.rikkahub.ui.hooks.readBooleanPreference
import me.rerere.rikkahub.ui.hooks.heroAnimation
import me.rerere.rikkahub.ui.hooks.rememberSharedPreferenceBoolean
import me.rerere.rikkahub.ui.hooks.useEditState
import me.rerere.rikkahub.ui.modifier.onClick
import me.rerere.rikkahub.ui.terminal.TextButton
import me.rerere.rikkahub.ui.theme.adaptiveShape
import me.rerere.rikkahub.utils.navigateToChatPage
import me.rerere.rikkahub.utils.toDp
import me.rerere.ui.components.AnimatedAlertDialog
import me.rerere.ui.components.Tooltip
import me.rerere.ui.toast.ToastType
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import kotlin.uuid.Uuid

// 抽屉宽度：原来是写死的 300dp，按比例放大后还要跟屏幕宽度取小，免得窄屏上撑出屏幕
private val DRAWER_WIDTH_BASE = 300.dp
private const val DRAWER_WIDTH_SCALE = 1.2f

// 「新聊天」胶囊整体缩放的倍数，锚点在自己的左下角：左下角不动，向右上收缩
private const val NEW_CHAT_PILL_SCALE = 0.8f

// 底部用户头像（设置入口）整体缩放的倍数，锚点在自己的右下角
private const val DRAWER_AVATAR_SCALE = 0.8f

// 滚动停下后再写 SavedStateHandle，避免逐帧写
private const val SCROLL_POSITION_SAVE_DELAY_MS = 300L

// scrollIndex 存的是会话列表内的下标（不含 header 项），放回 LazyColumn 时要补上 header
private fun Int.toListItemIndex(headerCount: Int): Int =
    if (this <= 0) 0 else this + headerCount

@Composable
fun ChatDrawerContent(
    navController: Navigator,
    vm: ChatVM,
    settings: Settings,
    currentConversationId: Uuid,
    onNewChat: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    // 大屏的抽屉是常驻栏，没有"收起来"这回事；只有模态抽屉会传这个
    onCloseDrawer: (suspend () -> Unit)? = null,
    // 头像能不能当共享元素：抽屉收起时它在屏幕外，参与转场会从界面外侧飞进来
    avatarHero: Boolean = false,
    settledOpen: Boolean = false,
    // 抽屉底板的玻璃取样源（聊天页的背景层）。没有源时 canGlassPane 返回 false，底板退回实色
    hazeState: HazeState? = null,
    // 横屏三栏的左栏宽度由列宽决定，不再按窗口比例算
    widthOverride: Dp? = null,
) {
    val scope = rememberCoroutineScope()
    // 抽屉还在收起时列表仍然可点，两次点击的导航落地顺序由动画时长决定
    var lastConversationOpenAt by remember { mutableStateOf(0L) }
    val context = LocalContext.current
    val toaster = LocalToaster.current
    val repo = koinInject<ConversationRepository>()

    val activity = context as ComponentActivity
    val drawerVm: ChatDrawerVM = koinViewModel(viewModelStoreOwner = activity)

    val bindableWorkspaces by drawerVm.workspaces.collectAsStateWithLifecycle()
    val memoryDreaming = key(drawerVm, settings.assistantId) {
        remember { drawerVm.memoryDreamingFor(settings.assistantId) }.collectAsStateWithLifecycle(false).value
    }
    val collapsedDates by drawerVm.collapsedDates.collectAsStateWithLifecycle()
    val collapsedFolders by drawerVm.collapsedFolders.collectAsStateWithLifecycle()
    var horizontal by rememberSharedPreferenceBoolean("drawer_history_horizontal", false)
    val snapshot = key(drawerVm, settings.assistantId) {
        remember { drawerVm.historyFor(settings.assistantId) }.collectAsStateWithLifecycle<DrawerHistory?>(null).value
    }
    val history = snapshot?.takeIf { it.assistantId == settings.assistantId }
    // 偏好钩子的 setter 会记住第一次的键，切助手时必须重建整个钩子。
    val folders = history?.folders.orEmpty()
    var savedFolder by key(settings.assistantId) {
        rememberSharedPreferenceString(drawerFolderPreference(settings.assistantId.toString()))
    }
    val selectedFolder = history?.let { drawerFolderSelection(savedFolder, it.folderIds) } ?: DRAWER_ALL
    LaunchedEffect(settings.assistantId, history?.folderIds, savedFolder) {
        if (history != null && savedFolder != null && savedFolder != selectedFolder) savedFolder = DRAWER_ALL
    }
    val filter = selectedFolder.takeIf { horizontal }
    val verticalItems = remember(history, filter) {
        history?.let { drawerVm.buildVerticalItems(it, filter) }.orEmpty()
    }

    // 矮屏（如手表、横屏手机）上顶部固定会把会话列表挤没，改为跟随列表一起滚动
    val windowHeight = LocalWindowInfo.current.containerDpSize.height
    val windowWidth = LocalWindowInfo.current.containerDpSize.width
    val drawerWidth = widthOverride ?: minOf(DRAWER_WIDTH_BASE * DRAWER_WIDTH_SCALE, windowWidth)
    val scrollableHeader = windowHeight < (if (horizontal) 800.dp else 740.dp) ||
        LocalDensity.current.fontScale >= 1.3f
    // header 是否占掉 LazyColumn 的第 0 位，决定保存/恢复滚动位置时要不要补一位
    val pinStrip = horizontal && scrollableHeader && windowHeight >= 360.dp
    val listHeaderCount = if (pinStrip) 2 else if (scrollableHeader) 1 else 0

    var savedTitleMode by rememberSharedPreferenceString("drawer_title_motion")
    val titleMode = DrawerTitleMode.read(savedTitleMode)
    val motionScale = scope.coroutineContext[androidx.compose.ui.MotionDurationScale]
    val drawerSortOrder = settings.displaySetting.conversationSortOrder
    // 换排序方式时重建列表状态，回到顶部，不留在另一种排序下的位置
    val verticalListState = remember(settings.assistantId, drawerSortOrder) {
        LazyListState(
            firstVisibleItemIndex = drawerVm.verticalScrollIndex.toListItemIndex(listHeaderCount),
            firstVisibleItemScrollOffset = drawerVm.verticalScrollOffset,
        )
    }

    val conversationJobs by vm.conversationJobs.collectAsStateWithLifecycle(
        initialValue = emptyMap(),
    )

    // 昵称编辑状态
    val nicknameEditState = useEditState<String> { newNickname ->
        vm.updateSettings {
            it.copy(
                displaySetting = it.displaySetting.copy(
                    userNickname = newNickname
                )
            )
        }
    }

    // 移动对话状态
    var showMoveToAssistantSheet by remember { mutableStateOf(false) }
    var conversationToMove by remember { mutableStateOf<Conversation?>(null) }
    val bottomSheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden)

    // 文件夹相关状态
    var folderPick by remember(settings.assistantId) { mutableStateOf<FolderPick?>(null) }

    var folderToRename by remember { mutableStateOf<Folder?>(null) }
    var folderToDelete by remember { mutableStateOf<Folder?>(null) }
    var folderToBindWorkspace by remember { mutableStateOf<Folder?>(null) }
    // 这次勾选的草稿：Room 回流要一个来回，草稿保证连续点几下不会互相盖掉
    var folderWorkspaceDraft by remember { mutableStateOf<Set<Uuid>>(emptySet()) }

    // 扁平与竖向两种列表共用同一批回调，省得两处各写一份后行为走样
    fun openConversation(conversation: Conversation, index: Int?, itemCount: Int) {
        val now = SystemClock.uptimeMillis()
        if (now - lastConversationOpenAt < 400L) return
        lastConversationOpenAt = now
        // 点的是列表上半部分就从上方落进来，下半部分从下方升上来
        val fromTop = index != null && index * 2 < itemCount
        scope.launch {
            // 先把抽屉收回去再换会话，两段动画分开走，别叠在一起
            onCloseDrawer?.invoke()
            navigateToChatPage(navController, conversation.id, enterFromTop = fromTop)
        }
    }

    val onDeleteConversation: (Conversation) -> Unit = { conversation ->
        scope.launch {
            vm.deleteConversation(conversation).join()
            if (conversation.id == currentConversationId) {
                navigateToChatPage(navController)
            }
        }
    }
    val onRenameConversation: (Conversation, String) -> Unit = { conversation, title ->
        vm.updateTitle(conversation.id, title)
    }
    val onPinConversation: (Conversation) -> Unit = { vm.updatePinnedStatus(it) }
    val onMoveConversationToAssistant: (Conversation) -> Unit = {
        conversationToMove = it
        showMoveToAssistantSheet = true
    }
    val onMoveConversationToFolder: (Conversation) -> Unit = {
        folderPick = FolderPick(settings.assistantId, listOf(it))
    }
    val onDeleteSelectedConversations: (List<Conversation>) -> Unit = { list ->
        scope.launch {
            list.forEach { vm.deleteConversation(it).join() }
            if (list.any { it.id == currentConversationId }) {
                navigateToChatPage(navController)
            }
        }
    }
    val onPinSelectedConversations: (List<Conversation>) -> Unit = { list ->
        // 有未置顶的就全部置顶，否则全部取消置顶
        val target = list.any { !it.isPinned }
        list.filter { it.isPinned != target }.forEach { vm.updatePinnedStatus(it) }
    }

    val updateCheckDisabledUntil = settings.displaySetting.updateCheckDisabledUntilEpochMillis
    var updateChecksEnabled by remember(updateCheckDisabledUntil) {
        mutableStateOf(updateCheckDisabledUntil <= System.currentTimeMillis())
    }
    LaunchedEffect(updateCheckDisabledUntil) {
        while (true) {
            val remaining = updateCheckDisabledUntil - System.currentTimeMillis()
            if (remaining <= 0) {
                updateChecksEnabled = true
                break
            }
            updateChecksEnabled = false
            delay(minOf(remaining, 60 * 60 * 1_000L))
        }
    }

    val renameFolder: (Uuid) -> Unit = { id -> folderToRename = folders.find { it.id == id } }
    val deleteFolder: (Uuid) -> Unit = { id -> folderToDelete = folders.find { it.id == id } }
    val bindFolder: (Uuid) -> Unit = { id ->
        folders.find { it.id == id }?.let { folder ->
            folderWorkspaceDraft = folder.allWorkspaceIds
            folderToBindWorkspace = folder
        }
    }

    // 抽屉顶部：更新/备份提醒、用户信息、常用入口和排序
    val folderStrip: @Composable () -> Unit = {
            if (horizontal && history != null) {
                DrawerFolderStrip(
                    history = history,
                    selection = selectedFolder,
                    onSelect = { savedFolder = it },
                    onRename = renameFolder,
                    onDelete = deleteFolder,
                    onBindWorkspace = bindFolder,
                )
            }
    }
    val drawerHeader: @Composable () -> Unit = {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (BuildConfig.UPDATE_CHECK_ENABLED && updateChecksEnabled && !BuildConfig.IS_PLAY_STORE) {
                UpdateCard(vm)
            }

            BackupReminderCard(
                settings = settings,
                onClick = { navController.navigate(Screen.Backup) },
            )

            DrawerActions(navController = navController)

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.chat_page_conversation_history),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 8.dp),
                )
                DrawerLayoutToggle(horizontal, grid = false) { horizontal = it }
                ConversationSortButton(
                    titleMode = titleMode,
                    onTitleMode = { savedTitleMode = it.name },
                    sortOrder = settings.displaySetting.conversationSortOrder,
                    onSortOrderChange = { sortOrder ->
                        vm.updateSettings {
                            it.copy(
                                displaySetting = it.displaySetting.copy(
                                    conversationSortOrder = sortOrder
                                )
                            )
                        }
                        // 换排序后回到顶部，否则会停留在原来滚动到的位置
                        drawerVm.resetScrollPositions()
                    },
                )
            }
            if (!pinStrip) folderStrip()
        }
    }

    // 左栏不要圆角：横屏它是常驻的一列，竖屏滑出来也是一整块边，圆角会让它像浮在页面上的卡片
    val drawerShape = RectangleShape
    // 底板自己就是一块玻璃：取背景层，不取会话列表，抽屉滑出来时列表内容不会跟着糊成一团
    ModalDrawerSheet(
        modifier = Modifier
            .width(drawerWidth)
            .glassSurface(
                shape = drawerShape,
                baseColor = MaterialTheme.colorScheme.surfaceContainerLow,
                hazeState = hazeState,
                // 抽屉压在会话列表上，取值不掉到 0.65 以下：再低正文会透上来。
                // 下限之内仍然跟着「玻璃透明度」变化。
                minAlpha = 0.65f,
            ),
        drawerShape = drawerShape,
        // 着色由 glassSurface 统一铺，这里保持透明；没有源时它会退化成半透明色
        drawerContainerColor = if (LocalSettings.current.displaySetting.enableBlurEffect) {
            Color.Transparent
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        // 底色交给玻璃层以后 contentColorFor 推不出内容色，这里显式钉住（= surfaceContainerLow 的默认值）
        drawerContentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier.padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!scrollableHeader) {
                drawerHeader()
            }

            // 等待本助手的快照时，空行和可滚动头不能把真实列表的位置压到 0。
            val ready = history != null
            val loadingListState = remember { LazyListState() }
            LaunchedEffect(verticalListState, listHeaderCount, ready) {
                if (!ready) return@LaunchedEffect
                snapshotFlow {
                    verticalListState.firstVisibleItemIndex to verticalListState.firstVisibleItemScrollOffset
                }
                    .distinctUntilChanged()
                    .collectLatest { (index, offset) ->
                        delay(SCROLL_POSITION_SAVE_DELAY_MS)
                        drawerVm.saveVerticalScrollPosition(
                            (index - listHeaderCount).coerceAtLeast(0),
                            offset,
                        )
                    }
            }
            ConversationSectionList(
                currentConversationId = currentConversationId,
                editingCurrent = vm.inputState.isEditing(),
                sidebarVisible = settledOpen && ready && !settings.displaySetting.disableAnimations &&
                    (motionScale?.scaleFactor ?: 1f) > 0f && LocalWindowInfo.current.isWindowFocused &&
                    folderToRename == null,
                titleMode = titleMode,
                items = verticalItems,
                conversationJobs = conversationJobs,
                listState = if (ready) verticalListState else loadingListState,
                collapsedDates = collapsedDates,
                onToggleDate = drawerVm::toggleDateCollapsed,
                collapsedFolders = if (horizontal) emptySet() else collapsedFolders,
                onToggleFolder = drawerVm::toggleFolderCollapsed,
                scopeKey = settings.assistantId to filter,
                historyOwner = settings.assistantId,
                scopeReady = ready,
                horizontalHistory = horizontal,
                pinnedFolders = if (pinStrip && ready) folderStrip else null,
                header = if (scrollableHeader) drawerHeader else null,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                onClick = { conversation ->
                    val index = verticalItems.indexOfFirst {
                        (it as? ConversationListItem.Item)?.conversation?.id == conversation.id
                    }
                    openConversation(conversation, index.takeIf { it >= 0 }, verticalItems.size)
                },
                onRegenerateTitle = { vm.generateTitle(it, true) },
                onRename = onRenameConversation,
                onDelete = onDeleteConversation,
                onPin = onPinConversation,
                onMoveToAssistant = onMoveConversationToAssistant,
                onMoveToFolder = onMoveConversationToFolder,
                onBatchFolder = { chats, done -> folderPick = FolderPick(settings.assistantId, chats, done = done) },
                onRenameFolder = renameFolder,
                onDeleteFolder = deleteFolder,
                onBindFolderWorkspace = bindFolder,
                onDeleteSelected = onDeleteSelectedConversations,
                onPinSelected = onPinSelectedConversations,
            )

            if (memoryDreaming) {
                MemoryDreamingEntry(
                    onClick = { navController.navigate(Screen.AssistantMemory(settings.assistantId.toString())) },
                )
            }

            // 助手选择器
            AssistantPicker(
                settings = settings,
                onSelectAssistant = { assistant ->
                    val updateJob = vm.updateSettings { it.copy(assistantId = assistant.id) }
                    scope.launch {
                        updateJob.join()
                        val id = if (context.readBooleanPreference("create_new_conversation_on_start", true)) {
                            Uuid.random()
                        } else {
                            repo.getConversationsOfAssistant(assistant.id)
                                .first()
                                .firstOrNull()
                                ?.id ?: Uuid.random()
                        }
                        navigateToChatPage(navigator = navController, chatId = id)
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                onClickSetting = {
                    val currentAssistantId = settings.assistantId
                    navController.navigate(Screen.AssistantDetail(id = currentAssistantId.toString()))
                }
            )

            DrawerBottomBar(
                avatar = settings.displaySetting.userAvatar,
                name = settings.displaySetting.userNickname.ifBlank { stringResource(R.string.user_default_name) },
                onNewChat = onNewChat,
                onOpenSettings = onOpenSettings,
                heroAvatar = avatarHero,
            )
        }
    }

    // 昵称编辑对话框
    nicknameEditState.EditStateContent { nickname, onUpdate ->
        AnimatedAlertDialog(
            onDismissRequest = {
                nicknameEditState.dismiss()
            },
            title = {
                Text(stringResource(R.string.chat_page_edit_nickname))
            },
            text = {
                OutlinedTextField(
                    value = nickname,
                    onValueChange = onUpdate,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.chat_page_nickname_placeholder)) }
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        nicknameEditState.confirm()
                    }
                ) {
                    Text(stringResource(R.string.chat_page_save))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        nicknameEditState.dismiss()
                    }
                ) {
                    Text(stringResource(R.string.chat_page_cancel))
                }
            }
        )
    }

    folderPick?.let { pick ->
        FolderPicker(pick, folders, drawerVm::folderMove) { folderPick = null }
    }

    // 重命名文件夹对话框
    folderToRename?.let { folder ->
        var name by remember(folder.id) { mutableStateOf(folder.name) }
        AnimatedAlertDialog(
            onDismissRequest = { folderToRename = null },
            title = { Text(stringResource(R.string.chat_page_rename_folder)) },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        drawerVm.renameFolder(folder.id, name)
                        folderToRename = null
                    },
                    enabled = name.isNotBlank()
                ) { Text(stringResource(R.string.chat_page_save)) }
            },
            dismissButton = {
                TextButton(onClick = { folderToRename = null }) {
                    Text(stringResource(R.string.chat_page_cancel))
                }
            }
        )
    }

    // 删除文件夹确认
    folderToDelete?.let { folder ->
        AnimatedAlertDialog(
            onDismissRequest = { folderToDelete = null },
            title = { Text(stringResource(R.string.chat_page_delete_folder)) },
            text = { Text(stringResource(R.string.chat_page_delete_folder_confirm, folder.name)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (drawerVm.deleteFolder(folder.id)) {
                            folderToDelete = null
                        } else {
                            toaster.show(context.getString(R.string.chat_page_delete_folder_generating), type = ToastType.Warning)
                        }
                    }
                ) { Text(stringResource(R.string.chat_page_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { folderToDelete = null }) {
                    Text(stringResource(R.string.chat_page_cancel))
                }
            }
        )
    }

    // 文件夹绑定工作区：这个分组里的会话共用这组工作区
    folderToBindWorkspace?.let { folder ->
        WorkspaceSelectSheet(
            boundIds = folderWorkspaceDraft,
            workspaces = bindableWorkspaces,
            supportingText = stringResource(R.string.chat_page_folder_workspace_hint),
            onSelect = { ids ->
                val parsed = ids.mapNotNull { runCatching { Uuid.parse(it) }.getOrNull() }.toSet()
                folderWorkspaceDraft = parsed
                drawerVm.updateFolderWorkspaces(folder.id, parsed)
            },
            onManage = {
                folderToBindWorkspace = null
                navController.navigate(Screen.Workspaces)
            },
            onDismiss = { folderToBindWorkspace = null },
        )
    }

    // 移动到助手 Bottom Sheet
    if (showMoveToAssistantSheet) {
        ModalBottomSheet(
            onDismissRequest = {
                showMoveToAssistantSheet = false
                conversationToMove = null
            },
            sheetState = bottomSheetState
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 400.dp)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.chat_page_move_to_assistant),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(bottom = 8.dp)
                )

                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(settings.assistants) { assistant ->
                        AssistantItem(
                            assistant = assistant,
                            isCurrentAssistant = assistant.id == conversationToMove?.assistantId,
                            onClick = {
                                conversationToMove?.let { conversation ->
                                    vm.moveConversationToAssistant(conversation, assistant.id)
                                    scope.launch {
                                        bottomSheetState.hide()
                                        showMoveToAssistantSheet = false
                                        conversationToMove = null
                                    }
                                }
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DrawerActions(navController: Navigator) {
    var collapsed by rememberSharedPreferenceBoolean("drawer_actions_collapsed", false)
    var grid by rememberSharedPreferenceBoolean("drawer_actions_grid", false)
    val search: () -> Unit = { navController.navigate(Screen.MessageSearch) }
    val entries = listOf(
        DrawerShortcut(HugeIcons.TransactionHistory, R.string.chat_page_history) { navController.navigate(Screen.History) },
        DrawerShortcut(HugeIcons.ImageToVideo, R.string.media_creation_title) { navController.navigate(Screen.MediaCreationSessions) },
        DrawerShortcut(HugeIcons.LanguageCircle, R.string.chat_page_menu_ai_translator) { navController.navigate(Screen.Translator) },
        DrawerShortcut(HugeIcons.LookTop, R.string.assistant_page_title) { navController.navigate(Screen.Assistant) },
        DrawerShortcut(HugeIcons.InLove, R.string.favorite_page_title) { navController.navigate(Screen.Favorite) },
        DrawerShortcut(HugeIcons.ChartColumn, R.string.chat_page_stats) { navController.navigate(Screen.Stats) },
    )
    Column {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val shortcuts = stringResource(R.string.chat_page_shortcuts)
            val toggle = { collapsed = !collapsed }
            Box(
                modifier = Modifier.weight(1f).clip(MaterialTheme.shapes.medium)
                    .clickable(onClick = toggle).heightIn(min = 48.dp).padding(start = 8.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    text = shortcuts,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (grid) {
                Box(Modifier.size(48.dp).clip(CircleShape).clickable(onClick = search), Alignment.Center) {
                    Icon(HugeIcons.Search01, stringResource(R.string.chat_page_search_chats), Modifier.size(18.dp))
                }
            }
            DrawerLayoutToggle(grid, grid = true) { grid = it }
            Box(
                Modifier.size(48.dp).clip(CircleShape).toggleable(!collapsed) { collapsed = !it },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (collapsed) HugeIcons.ArrowDown01 else HugeIcons.ArrowUp01,
                    contentDescription = shortcuts,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        AnimatedVisibility(visible = !collapsed) {
            if (grid) {
                DrawerShortcutGrid(entries)
            } else {
                Column {
                    entries.forEachIndexed { index, entry ->
                        DrawerEntry(
                            icon = entry.icon,
                            text = stringResource(entry.label),
                            onClick = entry.open,
                            trailingIcon = if (index == 0) HugeIcons.Search01 else null,
                            trailingDescription = stringResource(R.string.chat_page_search_chats),
                            onTrailingClick = search,
                        )
                    }
                }
            }
        }
    }
}

private class DrawerShortcut(val icon: ImageVector, val label: Int, val open: () -> Unit)

@Composable
private fun DrawerShortcutGrid(entries: List<DrawerShortcut>) {
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        val columns = drawerGridColumns(maxWidth.value, LocalDensity.current.fontScale)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            entries.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    row.forEach { entry ->
                        Surface(
                            onClick = entry.open,
                            modifier = Modifier.weight(1f),
                            shape = MaterialTheme.shapes.medium,
                            color = glassColor(MaterialTheme.colorScheme.surfaceContainerLow),
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 3.dp, vertical = 8.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(entry.icon, null, Modifier.size(20.dp))
                                Text(stringResource(entry.label), style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DrawerLayoutToggle(active: Boolean, grid: Boolean, onChange: (Boolean) -> Unit) {
    val zh = LocalContext.current.resources.configuration.locales[0].language == "zh"
    val label = when {
        grid && active -> if (zh) "切换为快捷入口列表" else "Show shortcut list"
        grid -> if (zh) "切换为快捷入口网格" else "Show shortcut grid"
        active -> if (zh) "切换为纵向文件夹" else "Show vertical folders"
        else -> if (zh) "切换为横向文件夹" else "Show horizontal folders"
    }
    Tooltip(tooltip = { Text(label) }) {
        Icon(
            imageVector = when {
                active -> HugeIcons.LeftToRightListBullet
                grid -> HugeIcons.GridView
                else -> HugeIcons.Folder01
            },
            contentDescription = label,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(48.dp).clip(CircleShape)
                .toggleable(active, onValueChange = onChange).padding(15.dp),
        )
    }
}

@Composable
private fun DrawerEntry(
    icon: ImageVector,
    text: String,
    onClick: () -> Unit,
    trailingIcon: ImageVector? = null,
    trailingDescription: String? = null,
    onTrailingClick: () -> Unit = {},
) {
    Surface(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
        shape = MaterialTheme.shapes.medium,
        color = glassColor(MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Row(modifier = Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            if (trailingIcon != null) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onTrailingClick),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = trailingIcon,
                        contentDescription = trailingDescription,
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

// 后台正在整理当前助手的记忆，点开是记忆页
@Composable
private fun DrawerBottomBar(
    avatar: Avatar,
    name: String,
    onNewChat: () -> Unit,
    onOpenSettings: () -> Unit,
    heroAvatar: Boolean,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Surface(
            onClick = onNewChat,
            modifier = Modifier
                .weight(1f)
                .height(52.dp)
                // 只缩绘制，不改布局：缩小后左下角留在原位，点击热区跟着变小的同时仍对齐视觉范围
                .graphicsLayer {
                    scaleX = NEW_CHAT_PILL_SCALE
                    scaleY = NEW_CHAT_PILL_SCALE
                    transformOrigin = TransformOrigin(0f, 1f)
                },
            shape = CircleShape,
            // primaryContainer 不是主色 CTA 的实心底色，跟着抽屉一起玻璃；
            // 文字色 onPrimaryContainer 保持不透明，深色主题下的对比度要真机确认
            color = glassColor(MaterialTheme.colorScheme.primaryContainer),
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = HugeIcons.PencilEdit01,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = stringResource(R.string.chat_page_new_chat),
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        UIAvatar(
            name = name,
            value = avatar,
            avatarSize = 52.dp,
            modifier = Modifier
                // 点开设置时这张头像飞到设置页顶部那个位置
                .then(
                    if (heroAvatar) {
                        Modifier.heroAnimation(
                            key = DrawerSettingsAvatarKey,
                            // 抽屉被顺手滑回去时目标是快速移出屏幕的，用硬曲线贴着走，别落在后面
                            boundsTransform = rememberDrawerAvatarBoundsTransform(),
                        )
                    } else {
                        Modifier
                    }
                )
                .graphicsLayer {
                    scaleX = DRAWER_AVATAR_SCALE
                    scaleY = DRAWER_AVATAR_SCALE
                    transformOrigin = TransformOrigin(1f, 1f)
                },
            onClick = onOpenSettings,
        )
    }
}

@Composable
private fun MemoryDreamingEntry(onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
        shape = MaterialTheme.shapes.medium,
        color = glassColor(MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ContainedLoadingIndicator(modifier = Modifier.size(18.dp))
            Text(
                text = stringResource(R.string.memory_dreaming),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@Composable
private fun DrawerAction(
    modifier: Modifier = Modifier,
    icon: @Composable () -> Unit,
    label: @Composable () -> Unit,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        color = MaterialTheme.colorScheme.primaryContainer,
        shape = CircleShape,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Tooltip(
            tooltip = {
                label()
            }
        ) {
            Box(
                modifier = Modifier
                    .padding(10.dp)
                    .size(20.dp),
            ) {
                icon()
            }
        }
    }
}

@Composable
private fun ConversationSortButton(
    titleMode: DrawerTitleMode,
    onTitleMode: (DrawerTitleMode) -> Unit,
    sortOrder: ConversationSortOrder,
    onSortOrderChange: (ConversationSortOrder) -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    Box {
        Surface(
            onClick = { menuExpanded = true },
            modifier = Modifier.size(48.dp),
            shape = CircleShape,
            color = glassColor(MaterialTheme.colorScheme.surfaceContainerLow),
        ) {
            Tooltip(
                tooltip = { Text(stringResource(R.string.chat_page_sort_conversations)) }
            ) {
                Icon(
                    imageVector = HugeIcons.Sorting01,
                    contentDescription = stringResource(R.string.chat_page_sort_conversations),
                    modifier = Modifier.padding(15.dp).size(18.dp),
                )
            }
        }
        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
        ) {
            ConversationSortOrder.entries.forEach { option ->
                DropdownMenuItem(
                    text = {
                        Text(
                            stringResource(
                                when (option) {
                                    ConversationSortOrder.UPDATE_TIME -> R.string.chat_page_sort_by_update_time
                                    ConversationSortOrder.CREATE_TIME -> R.string.chat_page_sort_by_create_time
                                }
                            )
                        )
                    },
                    trailingIcon = {
                        if (option == sortOrder) {
                            Icon(HugeIcons.Tick01, null, modifier = Modifier.size(18.dp))
                        }
                    },
                    onClick = {
                        menuExpanded = false
                        if (option != sortOrder) onSortOrderChange(option)
                    }
                )
            }
            androidx.compose.material3.HorizontalDivider()
            Text(
                stringResource(R.string.drawer_title_motion),
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            )
            DrawerTitleMode.entries.forEach { mode ->
                DropdownMenuItem(
                    modifier = Modifier.semantics { selected = mode == titleMode },
                    text = {
                        Text(stringResource(when (mode) {
                            DrawerTitleMode.ELLIPSIS -> R.string.drawer_title_ellipsis
                            DrawerTitleMode.CURRENT -> R.string.drawer_title_current
                            DrawerTitleMode.SMART -> R.string.drawer_title_smart
                            DrawerTitleMode.ALL -> R.string.drawer_title_all
                        }))
                    },
                    trailingIcon = {
                        if (mode == titleMode) Icon(HugeIcons.Tick01, null, modifier = Modifier.size(18.dp))
                    },
                    onClick = {
                        menuExpanded = false
                        if (mode != titleMode) onTitleMode(mode)
                    },
                )
            }
        }
    }
}

@Composable
private fun AssistantItem(
    assistant: Assistant,
    isCurrentAssistant: Boolean,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = if (isCurrentAssistant) {
            MaterialTheme.colorScheme.surfaceVariant
        } else {
            MaterialTheme.colorScheme.surface
        },
        tonalElevation = if (isCurrentAssistant) 2.dp else 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            UIAvatar(
                name = assistant.name,
                value = assistant.avatar,
                onUpdate = {},
                modifier = Modifier.size(40.dp),
            )
            Column(
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = assistant.name.ifBlank { stringResource(R.string.assistant_page_default_assistant) },
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (isCurrentAssistant) {
                    Text(
                        text = stringResource(R.string.assistant_page_current_assistant),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

internal class FolderPick(
    val owner: Uuid,
    chats: List<Conversation>,
    val draft: Boolean = false,
    val create: Boolean = false,
    val initial: Uuid? = null,
    val previewInitial: Boolean = false,
    val done: () -> Unit = {},
) {
    val sources = chats.associate { it.id to it.folderId }
}

private fun FolderScope.label(): String {
    val scope = if (overridden) "文件夹" else "会话"
    return scope + " · " + workspaces.joinToString("、") {
        (if (it.id == primary?.toString()) "主：" else "") + it.name + " [" + it.id.take(8) + "]"
    }.ifEmpty { "无工作区" }
}

@Composable
internal fun FolderPicker(
    pick: FolderPick,
    folders: List<Folder>,
    move: suspend (FolderRequest, FolderPlan?) -> FolderPlan,
    close: () -> Unit,
) = key(pick) {
    val scope = rememberCoroutineScope()
    val toast = LocalToaster.current
    var editing by remember { mutableStateOf(pick.create) }
    var name by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val sheet = rememberBottomSheetState(initialValue = SheetValue.Hidden)
    var preview by remember { mutableStateOf<FolderPlan?>(null) }
    fun submit(target: Uuid?, create: String? = null, plan: FolderPlan? = null) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            val result = try {
                move(FolderRequest(pick.owner, pick.sources, target, create, pick.draft), plan)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                preview = null
                error = (e as? FolderMoveBlocked)?.message ?: "未能核实移动结果，请检查归类后重试"
                return@launch
            } finally {
                busy = false
            }
            when {
                result.rows.isEmpty() -> error = "已在目标位置，无需移动"
                plan == null -> preview = result
                else -> {
                    pick.done()
                    close()
                    toast.show(if (result.rows.any { it.draft }) "已选择，首次保存会话时归类"
                        else "已移动 ${result.rows.size} 条，跳过 ${result.skipped} 条")
                }
            }
        }
    }
    LaunchedEffect(pick) { if (pick.previewInitial) submit(pick.initial) }
    ModalBottomSheet(onDismissRequest = { if (!busy) close() else scope.launch { sheet.show() } }, sheetState = sheet) {
        val plan = preview
        val scroll = key(plan, editing, error) { androidx.compose.foundation.lazy.rememberLazyListState() }
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 440.dp).padding(horizontal = 16.dp), state = scroll) {
            item {
                Text("移动到文件夹 · ${pick.sources.size}", style = MaterialTheme.typography.titleMedium)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (busy) Text("正在核对…")
            }
            if (plan != null) {
                item {
                    Text(plan.name?.let { "新建并选中：$it" } ?: plan.target?.let { "移入：${it.name}" } ?: "移出到未归类")
                    Text("移动 ${plan.rows.size} 条 · 已在目标 ${plan.skipped} 条 · 工作区变化 ${plan.affected} 条")
                    if (plan.affected > 0) Text("文件夹绑定会覆盖会话工作区；移出或进入无绑定文件夹会恢复自身配置。后续工具可访问范围可能扩大，不沿用旧审批。",
                        color = MaterialTheme.colorScheme.error)
                }
                val groups = plan.rows.filter { it.before != it.after }.groupingBy { it.before to it.after }.eachCount()
                groups.forEach { (pair, count) ->
                    item { Text("$count 条：${pair.first.label()} → ${pair.second.label()}", style = MaterialTheme.typography.bodySmall) }
                }
                item {
                    TextButton(enabled = !busy, onClick = { submit(plan.request.target, plan.request.create, plan) }) {
                        Text(if (plan.affected > 0) "确认变更工作区并移动" else "确认移动")
                    }
                    TextButton(enabled = !busy, onClick = { preview = null }) { Text("重新选择") }
                }
            } else if (editing) {
                item {
                    OutlinedTextField(value = name, onValueChange = { name = it; error = null }, enabled = !busy,
                        singleLine = true, label = { Text("文件夹名称") }, modifier = Modifier.fillMaxWidth())
                    TextButton(enabled = !busy && name.isNotBlank(), onClick = { submit(null, name) }) { Text("新建并选中 · 预览") }
                    TextButton(enabled = !busy, onClick = { editing = false; error = null }) { Text("返回列表") }
                }
            } else {
                item { TextButton(enabled = !busy, onClick = { editing = true; error = null }) { Text("＋ 新建文件夹") } }
                val options = folders.filter { it.assistantId == pick.owner }
                items(listOf<Folder?>(null) + options) { folder ->
                    val current = pick.sources.values.count { it == folder?.id }
                    val label = folder?.name ?: "移出到未归类"
                    Row(Modifier.fillMaxWidth().clickable(enabled = !busy && current < pick.sources.size) { submit(folder?.id) }
                        .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(HugeIcons.Folder01, null)
                        Text(label, Modifier.weight(1f).padding(horizontal = 8.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (current > 0) Text("已有 $current", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            item { TextButton(enabled = !busy, onClick = close) { Text(stringResource(R.string.chat_page_cancel)) } }
        }
    }
}
