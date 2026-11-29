package me.rerere.rikkahub.ui.components.ui

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class TaskSortPreferences(
    private val read: (String) -> Boolean,
    private val write: (String, Boolean) -> Unit,
) {
    private fun choice(key: String) = Choice(read(key)) { write(key, it) }

    val treeNewestFirst = choice("task_tree_sort_newest_first")
    val checklistOpenFirst = choice("checklist_sort_open_first")

    class Choice(initial: Boolean, private val write: (Boolean) -> Unit) {
        private val state = MutableStateFlow(initial)
        val selected = state.asStateFlow()

        fun toggle() {
            val next = !state.value
            write(next)
            state.value = next
        }
    }
}
