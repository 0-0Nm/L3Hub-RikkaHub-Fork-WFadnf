package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.ArrowUp01
import me.rerere.hugeicons.stroke.Codesandbox
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.Folder01
import me.rerere.hugeicons.stroke.PencilEdit01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.model.Conversation
import java.time.LocalDate
import kotlin.uuid.Uuid

/**
 * 竖向排序下的侧边栏列表：文件夹段 → 置顶 / 日期分组 → 会话。
 *
 * 纵向分段不参与分页，数据由 [ChatDrawerVM.buildVerticalItems] 归好堆后整份传进来；
 * 条目渲染与扁平列表共用同一批组件，长按菜单、多选和折叠行为保持一致。
 * 文件夹段与周分组都能收起：收起状态由 [ChatDrawerVM] 持有，本组件只负责渲染与回调。
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun ColumnScope.ConversationSectionList(
    currentConversationId: Uuid,
    editingCurrent: Boolean = false,
    sidebarVisible: Boolean = false,
    titleMode: DrawerTitleMode = DrawerTitleMode.SMART,
    items: List<ConversationListItem>,
    conversationJobs: Map<Uuid, kotlinx.coroutines.Job?> = emptyMap(),
    listState: LazyListState,
    collapsedDates: Set<LocalDate> = emptySet(),
    onToggleDate: (LocalDate) -> Unit = {},
    collapsedFolders: Set<String> = emptySet(),
    onToggleFolder: (Uuid?) -> Unit = {},
    scopeKey: Any? = null,
    historyOwner: Any? = null,
    modifier: Modifier = Modifier,
    header: (@Composable () -> Unit)? = null,
    onClick: (Conversation) -> Unit = {},
    onDelete: (Conversation) -> Unit = {},
    onRegenerateTitle: (Conversation) -> Unit = {},
    onPin: (Conversation) -> Unit = {},
    onMoveToAssistant: (Conversation) -> Unit = {},
    onMoveToFolder: (Conversation) -> Unit = {},
    onRename: (Conversation, String) -> Unit = { _, _ -> },
    onRenameFolder: (Uuid) -> Unit = {},
    onDeleteFolder: (Uuid) -> Unit = {},
    onBindFolderWorkspace: (Uuid) -> Unit = {},
    onBatchFolder: (List<Conversation>, () -> Unit) -> Unit = { _, _ -> },
    onDeleteSelected: (List<Conversation>) -> Unit = {},
    onPinSelected: (List<Conversation>) -> Unit = {},
    scopeReady: Boolean = true,
    horizontalHistory: Boolean = false,
    pinnedFolders: (@Composable () -> Unit)? = null,
) {
    var hasScrolledToCurrent by remember(currentConversationId, scopeKey) { mutableStateOf(false) }
    var selectionMode by remember(scopeKey) { mutableStateOf(false) }
    val selectedIds = remember(scopeKey) { mutableStateListOf<Uuid>() }
    fun selectedConversations(): List<Conversation> = items
        .filterIsInstance<ConversationListItem.Item>()
        .map { it.conversation }
        .filter { it.id in selectedIds }
    val headerCount = (if (header != null) 1 else 0) + (if (pinnedFolders != null) 1 else 0)

    // 首份有效快照是恢复，不是从临时的“全部”切换。纵向换助手仍按当前会话定位。
    var hasReadyScope by remember { mutableStateOf(false) }
    var lastReadyScope by remember { mutableStateOf<Any?>(null) }
    var lastHorizontal by remember { mutableStateOf(false) }
    var lastOwner by remember { mutableStateOf<Any?>(null) }
    // Sample before LazyColumn can follow a shared conversation key into the new bucket.
    val switchAnchor = remember(scopeReady, scopeKey, horizontalHistory, listState) {
        if (scopeReady && hasReadyScope && horizontalHistory && lastHorizontal &&
            lastOwner == historyOwner && lastReadyScope != scopeKey
        ) {
            drawerSwitchAnchor(header != null, pinnedFolders != null,
                listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
        } else null
    }
    val heights = remember(scopeKey, listState) { mutableStateMapOf<String, Int>() }
    fun Modifier.trackHeight(key: String): Modifier = if (!horizontalHistory || header == null) this
        else onSizeChanged { heights[key] = it.height }

    // 每个下标属于哪个文件夹、哪一周：文件夹头重置分段，日期头开新段，会话沿用当前段
    val metas = remember(items) {
        var folderId: Uuid? = null
        var date: LocalDate? = null
        items.map { item ->
            when (item) {
                is ConversationListItem.FolderHeader -> {
                    folderId = item.folderId
                    date = null
                    SectionMeta(
                        key = "folder_${item.folderId ?: "unfiled"}",
                        date = null,
                        folderId = item.folderId,
                    )
                }

                is ConversationListItem.PinnedHeader -> {
                    date = null
                    SectionMeta(
                        key = "pinned_${folderId ?: "unfiled"}",
                        date = null,
                        folderId = folderId,
                    )
                }

                is ConversationListItem.DateHeader -> {
                    date = item.date
                    SectionMeta(
                        key = "date_${folderId ?: "unfiled"}_${item.date}",
                        date = item.date,
                        folderId = folderId,
                    )
                }

                is ConversationListItem.Item -> SectionMeta(
                    key = item.conversation.id.toString(),
                    date = date,
                    folderId = folderId,
                )
            }
        }
    }

    // 每个文件夹段里有几条会话，收起后标题上还看得见数量
    val folderCounts = remember(items) {
        val counts = mutableMapOf<Uuid?, Int>()
        var folderId: Uuid? = null
        items.forEach { item ->
            when (item) {
                is ConversationListItem.FolderHeader -> folderId = item.folderId
                is ConversationListItem.Item -> counts[folderId] = (counts[folderId] ?: 0) + 1
                else -> Unit
            }
        }
        counts
    }

    fun isFolderCollapsed(folderId: Uuid?): Boolean =
        folderCollapseKey(folderId) in collapsedFolders

    // 折叠后看不见的会话不应该还留在选中集合里
    LaunchedEffect(collapsedDates, collapsedFolders) {
        if (selectedIds.isEmpty()) return@LaunchedEffect
        val hiddenIds = items.mapIndexedNotNull { index, item ->
            val conversation = (item as? ConversationListItem.Item)?.conversation
                ?: return@mapIndexedNotNull null
            val meta = metas.getOrNull(index)
            val hidden = meta != null &&
                (isFolderCollapsed(meta.folderId) || meta.date?.let { it in collapsedDates } == true)
            if (hidden) conversation.id else null
        }
        if (hiddenIds.isNotEmpty()) {
            selectedIds.removeAll(hiddenIds.toSet())
        }
    }

    LaunchedEffect(
        scopeReady,
        scopeKey,
        horizontalHistory,
        listState,
        headerCount,
        currentConversationId,
        items,
        metas,
        collapsedDates,
        collapsedFolders,
    ) {
        if (!scopeReady) return@LaunchedEffect
        val reset = hasReadyScope && (lastHorizontal != horizontalHistory ||
            (horizontalHistory && lastReadyScope != scopeKey))
        lastOwner = historyOwner
        lastReadyScope = scopeKey
        lastHorizontal = horizontalHistory
        hasReadyScope = true
        if (reset) {
            hasScrolledToCurrent = true
            val (index, offset) = switchAnchor ?: (0 to 0)
            listState.requestScrollToItem(index, offset)
            return@LaunchedEffect
        }
        if (hasScrolledToCurrent) return@LaunchedEffect
        val itemIndex = items.indexOfFirst {
            (it as? ConversationListItem.Item)?.conversation?.id == currentConversationId
        }
        if (itemIndex < 0) return@LaunchedEffect

        // 当前会话所在的文件夹段或周被收起时保持收起：那是用户自己收的，
        // 列表刷新、切换会话、重进应用都不替他拉开，也不往 0 高度的条目上滚
        val meta = metas.getOrNull(itemIndex)
        val hidden = meta != null &&
            (isFolderCollapsed(meta.folderId) || meta.date?.let { it in collapsedDates } == true)
        if (hidden) {
            hasScrolledToCurrent = true
            return@LaunchedEffect
        }

        val currentIndex = itemIndex + headerCount
        val stickyHeight = if (pinnedFolders == null) 0 else
            listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "folder-strip" }?.size ?: 0
        val isVisible = listState.layoutInfo.visibleItemsInfo.any {
            it.index == currentIndex && (pinnedFolders == null || it.offset >= stickyHeight)
        }
        if (!isVisible) {
            listState.scrollToItem(currentIndex, -stickyHeight)
        }
        hasScrolledToCurrent = true
    }

    Column(modifier = modifier) {
        AnimatedVisibility(visible = selectionMode) {
            SelectionBar(
                count = selectedIds.size,
                onFolder = if (selectedIds.isEmpty()) null else ({
                    val selected = selectedConversations()
                    if (selected.size == selectedIds.size) onBatchFolder(selected) {
                        selectedIds.clear()
                        selectionMode = false
                    }
                }),
                onPin = {
                    onPinSelected(selectedConversations())
                    selectedIds.clear()
                    selectionMode = false
                },
                onDelete = {
                    onDeleteSelected(selectedConversations())
                    selectedIds.clear()
                    selectionMode = false
                },
                onClear = {
                    selectedIds.clear()
                    selectionMode = false
                },
            )
        }
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            verticalArrangement = Arrangement.Top,
        ) {
            if (header != null) {
                item(key = "header", contentType = "header") {
                    Box(modifier = Modifier.padding(bottom = 8.dp)) {
                        header()
                    }
                }
            }

            if (pinnedFolders != null) {
                stickyHeader(key = "folder-strip") {
                    Box(Modifier.fillMaxWidth().trackHeight("folder-strip")) { pinnedFolders() }
                }
            }

            if (items.isEmpty()) {
                item(key = "empty") {
                    Surface(
                        modifier = Modifier
                            .trackHeight("empty")
                            .fillMaxWidth()
                            .padding(16.dp),
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        Text(
                            text = stringResource(id = R.string.chat_page_no_conversations),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
            }

            itemsIndexed(
                items = items,
                key = { index, _ -> metas[index].key },
            ) { index, item ->
                val meta = metas.getOrNull(index)
                // 文件夹收起时整段（周标题、置顶头、会话）一起收，只剩文件夹标题；
                // 周收起时只收会话。条目留在列表里交给高度动画收放，直接从数据里删掉就没有过渡了
                val visible = when {
                    meta == null -> true
                    isFolderCollapsed(meta.folderId) -> item is ConversationListItem.FolderHeader
                    item is ConversationListItem.Item ->
                        meta.date?.let { it in collapsedDates } != true
                    else -> true
                }

                CollapsibleSectionItem(visible = visible, modifier = Modifier.trackHeight(metas[index].key)) {
                    // Clip the scrolling row, not the translucent folder strip or its menus.
                    val row = if (pinnedFolders == null) Modifier else Modifier.drawWithContent {
                        val layout = listState.layoutInfo.visibleItemsInfo
                        val strip = layout.firstOrNull { it.key == "folder-strip" }
                        val itemTop = layout.firstOrNull { it.key == meta?.key }?.offset
                        if (strip == null || itemTop == null || itemTop >= strip.offset + strip.size) {
                            drawContent()
                        } else {
                            val cut = (strip.offset + strip.size - itemTop).toFloat()
                            if (cut < size.height) clipRect(top = cut) { this@drawWithContent.drawContent() }
                        }
                    }
                    Box(modifier = row.padding(bottom = 8.dp)) {
                        when (item) {
                            is ConversationListItem.FolderHeader -> {
                                FolderSectionHeader(
                                    folderId = item.folderId,
                                    label = item.label,
                                    count = folderCounts[item.folderId] ?: 0,
                                    collapsed = isFolderCollapsed(item.folderId),
                                    onToggle = { onToggleFolder(item.folderId) },
                                    onRename = onRenameFolder,
                                    onDelete = onDeleteFolder,
                                    onBindWorkspace = onBindFolderWorkspace,
                                    modifier = Modifier.animateItem(),
                                )
                            }

                            is ConversationListItem.DateHeader -> {
                                DateHeaderItem(
                                    label = item.label,
                                    collapsed = item.date in collapsedDates,
                                    onToggle = { onToggleDate(item.date) },
                                    modifier = Modifier.animateItem(),
                                )
                            }

                            is ConversationListItem.PinnedHeader -> {
                                PinnedHeader(modifier = Modifier.animateItem())
                            }

                            is ConversationListItem.Item -> {
                                val current = item.conversation.id == currentConversationId
                                val eligible = sidebarVisible && visible && !selectionMode &&
                                    titleMode.allows(current, conversationJobs[item.conversation.id]?.isActive == true)
                                val inView = eligible && remember(listState, meta?.key) {
                                    androidx.compose.runtime.derivedStateOf {
                                        val info = listState.layoutInfo
                                        val rows = info.visibleItemsInfo
                                        val entry = rows.firstOrNull { it.key == meta?.key }
                                        val strip = rows.firstOrNull { it.key == "folder-strip" }
                                        entry != null && drawerTitleVisible(
                                            entry.offset, entry.size, info.viewportStartOffset, info.viewportEndOffset,
                                            strip?.let { it.offset + it.size },
                                        )
                                    }
                                }.value
                                ConversationItem(
                                    conversation = item.conversation,
                                    selected = item.conversation.id == currentConversationId,
                                    editing = editingCurrent && item.conversation.id == currentConversationId,
                                    allowTitleMotion = inView,
                                    pauseTitle = inView && listState.isScrollInProgress,
                                    loading = item.conversation.id in conversationJobs,
                                    selectionMode = selectionMode,
                                    checked = item.conversation.id in selectedIds,
                                    onToggleSelection = {
                                        if (item.conversation.id in selectedIds) {
                                            selectedIds.remove(item.conversation.id)
                                        } else {
                                            selectedIds.add(item.conversation.id)
                                        }
                                    },
                                    onEnterSelection = {
                                        selectionMode = true
                                        if (item.conversation.id !in selectedIds) {
                                            selectedIds.add(item.conversation.id)
                                        }
                                    },
                                    onClick = if (selectionMode) {
                                        { conversation ->
                                            if (conversation.id in selectedIds) {
                                                selectedIds.remove(conversation.id)
                                            } else {
                                                selectedIds.add(conversation.id)
                                            }
                                            Unit
                                        }
                                    } else {
                                        onClick
                                    },
                                    onDelete = onDelete,
                                    onRegenerateTitle = onRegenerateTitle,
                                    onPin = onPin,
                                    onMoveToAssistant = onMoveToAssistant,
                                    onMoveToFolder = onMoveToFolder,
                                    onRename = onRename,
                                    modifier = Modifier.animateItem(),
                                )
                            }
                        }
                    }
                }
            }
            // Only fill the missing body height. A full extra viewport would let long
            // lists scroll into blank space. Keep the shortcuts reachable by dragging back.
            if (horizontalHistory && header != null) {
                item(key = "folder-tail") {
                    Spacer(Modifier.layout { measurable, constraints ->
                        val viewport = measurable.measure(constraints)
                        var used = heights["folder-strip"] ?: 0
                        if (items.isEmpty()) used += heights["empty"] ?: 0
                        for ((i, meta) in metas.withIndex()) {
                            if (used >= viewport.height) break
                            if (items[i] is ConversationListItem.Item && meta.date?.let { it in collapsedDates } == true) continue
                            used += heights[meta.key] ?: 0
                        }
                        layout(viewport.width, drawerTailHeight(viewport.height, used)) {}
                    }.fillParentMaxHeight())
                }
            }
        }
    }
}

internal fun drawerTailHeight(viewport: Int, used: Int) = (viewport - used).coerceAtLeast(0)

internal fun drawerSwitchAnchor(header: Boolean, sticky: Boolean, first: Int, offset: Int): Pair<Int, Int> = when {
    !header -> 0 to 0 // fixed strip outside the list
    first == 0 -> 0 to offset // shortcuts still partly visible (also inline strip on tiny screens)
    sticky -> 1 to 0 // strip at top, discard the old body offset
    else -> 0 to 0
}

private data class SectionMeta(
    val key: String,
    val date: LocalDate?,
    // 所属文件夹段，null 表示「未归类」
    val folderId: Uuid?,
)

@Composable
private fun FolderSectionHeader(
    folderId: Uuid?,
    label: String,
    count: Int,
    collapsed: Boolean,
    onToggle: () -> Unit,
    onRename: (Uuid) -> Unit,
    onDelete: (Uuid) -> Unit,
    onBindWorkspace: (Uuid) -> Unit,
    modifier: Modifier = Modifier,
) {
    // 长按标题打开编辑菜单；「未归类」不是真实的文件夹，没有可编辑的内容
    var menuExpanded by remember { mutableStateOf(false) }
    Box(modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp)
                .clip(RoundedCornerShape(12.dp))
                .combinedClickable(
                    onClick = onToggle,
                    onLongClick = { if (folderId != null) menuExpanded = true },
                )
                .heightIn(min = 48.dp)
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = HugeIcons.Folder01,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (count > 0) {
                Text(
                    text = count.toString(),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                imageVector = if (collapsed) HugeIcons.ArrowDown01 else HugeIcons.ArrowUp01,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
        DrawerFolderMenu(folderId, menuExpanded, { menuExpanded = false }, onRename, onDelete, onBindWorkspace)
    }
}

@Composable
private fun DrawerFolderMenu(
    folderId: Uuid?,
    menuExpanded: Boolean,
    dismiss: () -> Unit,
    onRename: (Uuid) -> Unit,
    onDelete: (Uuid) -> Unit,
    onBindWorkspace: (Uuid) -> Unit,
) {
    if (folderId != null) {
        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { dismiss() },
        ) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.chat_page_rename)) },
                leadingIcon = { Icon(HugeIcons.PencilEdit01, null) },
                onClick = {
                    dismiss()
                    onRename(folderId)
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.chat_page_folder_bind_workspace)) },
                leadingIcon = { Icon(HugeIcons.Codesandbox, null) },
                onClick = {
                    dismiss()
                    onBindWorkspace(folderId)
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.chat_page_delete)) },
                leadingIcon = { Icon(HugeIcons.Delete01, null) },
                onClick = {
                    dismiss()
                    onDelete(folderId)
                },
            )
        }
    }
}

internal const val DRAWER_TAB_TOUCH_DP = 48
internal fun drawerTabIndex(keys: List<String>, selectedKey: String): Int =
    keys.indexOf(selectedKey).coerceAtLeast(0)

private data class DrawerTab(val key: String, val name: String, val count: Int, val id: Uuid? = null)

@Composable
internal fun DrawerFolderStrip(
    history: DrawerHistory,
    selection: String,
    onSelect: (String) -> Unit,
    onRename: (Uuid) -> Unit,
    onDelete: (Uuid) -> Unit,
    onBindWorkspace: (Uuid) -> Unit,
) {
    val all = stringResource(R.string.stats_page_range_all)
    val unfiled = stringResource(R.string.chat_page_folder_default)
    val tabs = remember(history, all, unfiled) {
        buildList {
            add(DrawerTab(DRAWER_ALL, all, history.conversations.size))
            add(DrawerTab(DRAWER_UNFILED, unfiled, history.buckets[DRAWER_UNFILED].orEmpty().size))
            history.folders.forEach { folder ->
                val key = folder.id.toString()
                add(DrawerTab(key, folder.name, history.buckets[key].orEmpty().size, folder.id))
            }
        }
    }
    val state = rememberLazyListState()
    val index = drawerTabIndex(tabs.map { it.key }, selection)
    LaunchedEffect(history.assistantId, selection, index) {
        val layout = state.layoutInfo
        val visible = layout.visibleItemsInfo.any {
            // A partly visible tab can be tapped without moving the row horizontally.
            it.key == tabs[index].key && it.offset < layout.viewportEndOffset &&
                it.offset + it.size > layout.viewportStartOffset
        }
        if (!visible) state.scrollToItem(index)
    }
    LazyRow(Modifier.fillMaxWidth(), state = state, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        itemsIndexed(tabs, key = { _, tab -> tab.key }) { position, tab ->
            val active = position == index
            var menu by remember { mutableStateOf(false) }
            val colors = MaterialTheme.colorScheme
            Box(
                modifier = Modifier
                    .semantics { selected = active }
                    .combinedClickable(
                        onClick = { onSelect(tab.key) },
                        onLongClick = if (tab.id == null) null else ({ menu = true }),
                    )
                    .heightIn(min = DRAWER_TAB_TOUCH_DP.dp)
                    .widthIn(min = DRAWER_TAB_TOUCH_DP.dp),
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    modifier = Modifier
                        .background(if (active) colors.secondaryContainer else androidx.compose.ui.graphics.Color.Transparent,
                            androidx.compose.foundation.shape.CircleShape)
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    val tint = if (active) colors.onSecondaryContainer else colors.onSurfaceVariant
                    Text(tab.name, Modifier.widthIn(max = 152.dp), color = tint,
                        style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(tab.count.toString(), color = tint, style = MaterialTheme.typography.labelMedium)
                }
                DrawerFolderMenu(tab.id, menu, { menu = false }, onRename, onDelete, onBindWorkspace)
            }
        }
    }
}
