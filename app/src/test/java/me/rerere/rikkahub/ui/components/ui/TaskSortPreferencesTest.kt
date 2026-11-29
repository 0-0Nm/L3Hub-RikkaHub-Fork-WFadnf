package me.rerere.rikkahub.ui.components.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskSortPreferencesTest {
    private fun open(values: MutableMap<String, Boolean>) = TaskSortPreferences(
        read = { values[it] ?: false },
        write = { key, value -> values[key] = value },
    )

    @Test
    fun untouchedChoicesDefaultToFalseWithoutWriting() {
        val disk = mutableMapOf<String, Boolean>()
        val sorts = open(disk)
        assertFalse(sorts.treeNewestFirst.selected.value)
        assertFalse(sorts.checklistOpenFirst.selected.value)
        assertTrue(disk.isEmpty())
    }

    @Test
    fun choicesSurviveFreshOwnersIndependentlyWithoutTouchingJumpKeys() {
        val disk = mutableMapOf("task_tree_auto_jump_bottom" to true, "checklist_auto_jump_bottom" to false)
        val initial = open(disk)
        initial.treeNewestFirst.toggle()
        val reopened = open(disk.toMutableMap())
        assertTrue(reopened.treeNewestFirst.selected.value)
        assertFalse(reopened.checklistOpenFirst.selected.value)
        initial.checklistOpenFirst.toggle()
        initial.treeNewestFirst.toggle()
        val restored = open(disk.toMutableMap())
        assertFalse(restored.treeNewestFirst.selected.value)
        assertTrue(restored.checklistOpenFirst.selected.value)
        assertEquals(mapOf("task_tree_auto_jump_bottom" to true, "checklist_auto_jump_bottom" to false,
            "task_tree_sort_newest_first" to false, "checklist_sort_open_first" to true), disk)
    }

    @Test
    fun visibleCopiesObserveEachOthersTogglesAndReopenWithCurrentChoice() {
        val disk = mutableMapOf<String, Boolean>()
        val owner = open(disk)
        val card = owner.checklistOpenFirst
        val sheet = owner.checklistOpenFirst
        card.toggle()
        assertTrue(sheet.selected.value)
        sheet.toggle()
        assertFalse(card.selected.value)
        assertFalse(open(disk).checklistOpenFirst.selected.value)
    }
}
