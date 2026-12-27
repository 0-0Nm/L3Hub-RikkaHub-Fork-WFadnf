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

private data class Picks(
    val singles: Set<MessageKey> = emptySet(),
    val ranges: List<Set<MessageKey>> = emptyList(),
    val excluded: Set<MessageKey> = emptySet(),
) {
    val union by lazy { (singles + ranges.flatten()) - excluded }
}

@Stable
class ChatSelectionState {
    var selecting by mutableStateOf(false)
        private set
    var exporting by mutableStateOf(false)
        private set
    private var picks by mutableStateOf(Picks())
    private var history by mutableStateOf<List<Picks>>(emptyList())
    private var order by mutableStateOf<List<MessageKey>?>(null)
    internal var anchor by mutableStateOf<MessageKey?>(null)
        private set
    internal val ranging get() = order != null
    internal val selectedItems get() = picks.union
    internal val ranges get() = picks.ranges
    internal val canUndo get() = history.isNotEmpty()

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
        order = ids.distinct()
    }

    internal fun stopRange() {
        order = null
        anchor = null
    }

    internal fun removeRange(index: Int) {
        if (index !in ranges.indices) return
        val rest = ranges.filterIndexed { i, _ -> i != index }
        change(picks.copy(ranges = rest, excluded = picks.excluded.intersect(rest.flatten().toSet())))
    }

    internal fun toggle(id: MessageKey, live: List<MessageKey>) {
        if (!selecting || id !in live) return
        val snapshot = order
        if (snapshot != null) {
            val end = snapshot.indexOf(id)
            if (end < 0) return
            val first = anchor
            if (first == null) {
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

    internal fun confirm(ids: List<MessageKey>) {
        if (!selecting) return
        val valid = selectedItems.intersect(ids.toSet())
        cancel()
        picks = Picks(valid)
        exporting = valid.isNotEmpty()
    }

    internal fun start(ids: List<MessageKey>) {
        if (selecting) return
        cancel()
        picks = Picks(ids.toSet())
        selecting = true
    }

    fun cancel() {
        stopRange()
        exporting = false
        selecting = false
        history = emptyList()
        picks = Picks()
    }

    internal fun isAllSelected(ids: List<MessageKey>) = ids.isNotEmpty() && selectedItems.containsAll(ids)

    internal fun toggleAll(ids: List<MessageKey>) {
        stopRange()
        change(if (isAllSelected(ids)) Picks() else Picks(ids.toSet()))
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
    allIds: List<MessageKey>,
    inMap: Boolean,
    switchMode: () -> Unit,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
) {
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
            Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                Text("已选 ${allIds.count { it in state.selectedItems }}")
                TextButton(onClick = switchMode) { Text(if (inMap) "原文" else "地图") }
                TextButton(onClick = {
                    if (state.ranging) state.stopRange() else state.beginRange(allIds)
                }) {
                    Text(when {
                        !state.ranging -> "区间"
                        state.anchor == null -> "点起点 · 取消"
                        else -> "点终点 · 取消"
                    })
                }
                TextButton(enabled = state.canUndo, onClick = state::undo) { Text("撤销") }
                state.ranges.forEachIndexed { index, segment ->
                    TextButton(onClick = { state.removeRange(index) }) {
                        Text("段${index + 1} (${segment.size}) ×")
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
                TextButton(onClick = { state.toggleAll(allIds) }) {
                    Text(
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
                    FilledIconButton(onClick = onConfirm) {
                        Icon(HugeIcons.Tick01, null)
                    }
                }
            }
        }
    }
}
