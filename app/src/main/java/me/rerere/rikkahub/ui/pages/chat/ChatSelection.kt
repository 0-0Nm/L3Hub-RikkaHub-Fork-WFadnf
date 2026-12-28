package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.Alignment
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Tick01
import me.rerere.rikkahub.R
import me.rerere.ui.components.Tooltip
import kotlin.uuid.Uuid

internal data class MessageKey(val node: Uuid, val message: Uuid) {
    val mapKey get() = "$node/$message"
}

internal val MessageNode.selectionKey get() = MessageKey(id, currentMessage.id)

internal fun List<MessageNode>.mapResults(search: String): List<MessageNode> {
    val query = search.trim()
    return if (query.isEmpty()) this else filter { it.currentMessage.toText().contains(query, ignoreCase = true) }
}

// Streams replace messages, but parts also have writable metadata and nested tool output.
private fun UIMessagePart.snapshotPart(): UIMessagePart = when (this) {
    is UIMessagePart.Text -> copy()
    is UIMessagePart.Image -> copy()
    is UIMessagePart.Video -> copy()
    is UIMessagePart.Audio -> copy()
    is UIMessagePart.Document -> copy()
    is UIMessagePart.Reasoning -> copy()
    is UIMessagePart.ToolCall -> copy()
    is UIMessagePart.ToolResult -> copy()
    is UIMessagePart.ServerTool -> copy()
    is UIMessagePart.Tool -> copy(output = output.map { it.snapshotPart() })
    is UIMessagePart.Notice -> copy()
    UIMessagePart.Search -> this
}

private data class Picks(
    val singles: Set<MessageKey> = emptySet(),
    val ranges: List<Set<MessageKey>> = emptyList(),
    val excluded: Set<MessageKey> = emptySet(),
) {
    val union by lazy { (singles + ranges.flatten()) - excluded }

    fun retain(keys: Set<MessageKey>): Picks = Picks(
        singles.intersect(keys),
        ranges.map { it.intersect(keys) }.filter { it.isNotEmpty() }.distinct(),
        excluded.intersect(keys),
    )
}

@Stable
class ChatSelectionState {
    var selecting by mutableStateOf(false)
        private set
    internal var searchQuery by mutableStateOf("")
    internal var exportMessages by mutableStateOf<List<UIMessage>>(emptyList())
        private set
    val exporting get() = exportMessages.isNotEmpty()
    internal var reselectStart by mutableStateOf(false)
        private set
    private var picks by mutableStateOf(Picks())
    private var history by mutableStateOf<List<Picks>>(emptyList())
    // A query edit should not rebuild up to 32 long selection snapshots.
    private var lastLive: Set<MessageKey>? = null
    private var order by mutableStateOf<List<MessageKey>?>(null)
    internal var anchor by mutableStateOf<MessageKey?>(null)
        private set
    internal val ranging get() = order != null
    internal val selectedItems get() = picks.union
    internal val ranges get() = picks.ranges
    internal val canUndo get() = history.isNotEmpty()

    internal fun segmentCount(segment: Set<MessageKey>, live: Set<MessageKey>) =
        segment.count { it in live && it in selectedItems }

    // A filter is not a branch change. Only the full live key set may prune history.
    internal fun reconcile(live: List<MessageKey>, visible: List<MessageKey>) {
        if (!selecting) return
        val keys = live.toHashSet()
        if (lastLive != keys) {
            lastLive = keys
            pruneBranch(keys)
        }
        if (anchor?.let { it !in visible || it !in keys } == true) {
            anchor = null
            reselectStart = true
            order = live.distinct()
        }
    }

    private fun pruneBranch(keys: Set<MessageKey>) {
        val current = picks.retain(keys)
        val cleaned = mutableListOf<Picks>()
        for (entry in history) {
            val kept = entry.retain(keys)
            if (cleaned.lastOrNull() != kept) cleaned.add(kept)
        }
        if (cleaned.lastOrNull() == current) cleaned.removeAt(cleaned.lastIndex)
        history = cleaned
        picks = current
        order = order?.filter { it in keys }
    }

    private fun change(next: Picks) {
        if (!selecting || next == picks) return
        history = history.takeLast(31) + picks
        picks = next
    }

    internal fun undo() {
        if (!selecting || !canUndo) return
        stopRange()
        picks = history.last()
        history = history.dropLast(1)
    }

    internal fun beginRange(ids: List<MessageKey>) {
        if (!selecting) return
        anchor = null
        reselectStart = false
        order = ids.distinct()
    }

    internal fun stopRange() {
        reselectStart = false
        order = null
        anchor = null
    }

    internal fun removeRange(index: Int) {
        if (index !in ranges.indices) return
        val rest = ranges.filterIndexed { i, _ -> i != index }
        change(picks.copy(ranges = rest, excluded = picks.excluded.intersect(rest.flatten().toSet())))
    }

    internal fun toggle(id: MessageKey, live: List<MessageKey>, visible: List<MessageKey> = live) {
        if (!selecting || id !in live || id !in visible) return
        val snapshot = order?.let { frozen ->
            val scope = visible.toHashSet()
            frozen.filter { it in scope }
        }
        if (snapshot != null) {
            val end = snapshot.indexOf(id)
            if (end < 0) return
            val first = anchor
            if (first == null) {
                reselectStart = false
                anchor = id
                return
            }
            val start = snapshot.indexOf(first)
            stopRange()
            if (start < 0 || first !in live) return
            // Freeze membership before the first tap. Reject a changed branch, never fill by live indices.
            val segment = snapshot.subList(minOf(start, end), maxOf(start, end) + 1).toSet()
            if (!live.toSet().containsAll(segment)) return
            change(picks.copy(ranges = (ranges + listOf(segment)).distinct(), excluded = picks.excluded - segment))
            return
        }
        val covered = ranges.any { id in it }
        change(when {
            id !in selectedItems && covered -> picks.copy(excluded = picks.excluded - id)
            id !in selectedItems -> picks.copy(singles = picks.singles + id)
            else -> picks.copy(singles = picks.singles - id,
                excluded = if (covered) picks.excluded + id else picks.excluded)
        })
    }

    internal fun confirm(nodes: List<MessageNode>) {
        if (!selecting) return
        val chosen = nodes.filter { it.selectionKey in selectedItems }.distinctBy { it.selectionKey }
        val messages = chosen.map { node ->
            val message = node.currentMessage
            message.copy(parts = message.parts.map { it.snapshotPart() }, annotations = message.annotations.toList())
        }
        cancel()
        picks = Picks(chosen.map { it.selectionKey }.toSet())
        exportMessages = messages
    }

    internal fun start(ids: List<MessageKey>) {
        if (selecting || exporting) return
        cancel()
        picks = Picks(ids.toSet())
        selecting = true
    }

    fun cancel() {
        stopRange()
        exportMessages = emptyList()
        selecting = false
        lastLive = null
        history = emptyList()
        picks = Picks()
    }

    internal fun isAllSelected(ids: List<MessageKey>) = ids.isNotEmpty() && selectedItems.containsAll(ids)

    internal fun toggleAll(ids: List<MessageKey>) {
        if (ids.isEmpty()) return
        stopRange()
        val scope = ids.toHashSet()
        val outside = picks.retain(selectedItems.plus(picks.excluded) - scope)
        change(if (isAllSelected(ids)) outside else outside.copy(singles = outside.singles + scope))
    }
}

@Composable
fun rememberChatSelectionState(): ChatSelectionState = remember { ChatSelectionState() }

/**
 * 多选时浮在底部的工具栏：取消、全选/取消全选、确认。
 */
@Composable
internal fun ChatSelectionToolbar(
    state: ChatSelectionState,
    nodes: List<MessageNode>,
    inMap: Boolean,
    switchMode: () -> Unit,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val query = if (inMap) state.searchQuery.trim() else ""
    val filtered = query.isNotEmpty()
    val allIds = remember(nodes) { nodes.map { it.selectionKey }.distinct() }
    val scope = remember(nodes, query) {
        if (filtered) nodes.mapResults(query).map { it.selectionKey }.distinct() else allIds
    }
    val live = remember(allIds) { allIds.toHashSet() }
    val count = state.selectedItems.count { it in live }
    val outside = count - scope.count { it in state.selectedItems }
    androidx.compose.runtime.DisposableEffect(state, allIds, scope) {
        state.reconcile(allIds, scope)
        onDispose { }
    }
    AnimatedVisibility(
        visible = state.selecting,
        modifier = modifier,
        enter = slideInVertically(
            initialOffsetY = { it * 2 },
        ),
        exit = slideOutVertically(
            targetOffsetY = { it * 2 },
        ),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (state.reselectStart) Text("起点已不在当前结果，请重选起点")
            if (filtered) Text("筛选外已选 $outside 条，保留并一并导出")
            Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                Text("已选 $count")
                TextButton(onClick = switchMode) { Text(if (inMap) "原文" else "地图") }
                TextButton(enabled = scope.isNotEmpty() || state.ranging, onClick = {
                    if (state.ranging) state.stopRange() else state.beginRange(allIds)
                }) {
                    Text(when {
                        !state.ranging -> if (filtered) "筛选内区间" else "区间"
                        state.anchor == null -> "点起点 · 取消"
                        else -> "点终点 · 取消"
                    })
                }
                TextButton(enabled = state.canUndo, onClick = state::undo) { Text("撤销") }
                state.ranges.forEachIndexed { index, segment ->
                    TextButton(onClick = { state.removeRange(index) }) {
                        Text("段${index + 1} (${state.segmentCount(segment, live)}) ×")
                    }
                }
            }
            HorizontalFloatingToolbar(
                expanded = true,
            ) {
                Tooltip(
                    tooltip = {
                        Text(stringResource(R.string.chat_page_clear_selection))
                    }
                ) {
                    IconButton(onClick = { state.cancel() }) {
                        Icon(HugeIcons.Cancel01, null)
                    }
                }
                // 图标看不出是全选，直接写文字；全部选中时变成取消全选
                TextButton(enabled = scope.isNotEmpty(), onClick = { state.toggleAll(scope) }) {
                    if (filtered) Text(if (state.isAllSelected(scope)) "取消全选筛选结果" else "全选筛选结果")
                    else Text(
                        stringResource(
                            if (state.isAllSelected(allIds)) R.string.chat_page_deselect_all
                            else R.string.chat_page_select_all
                        )
                    )
                }
                Tooltip(
                    tooltip = {
                        Text(stringResource(R.string.confirm))
                    }
                ) {
                    FilledIconButton(enabled = count > 0, onClick = onConfirm) {
                        Icon(HugeIcons.Tick01, null)
                    }
                }
            }
        }
    }
}
