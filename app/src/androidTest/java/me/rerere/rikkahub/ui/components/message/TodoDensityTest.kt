package me.rerere.rikkahub.ui.components.message

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.model.TodoItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TodoDensityTest {
    @get:Rule val rule = createComposeRule()

    @Test fun expandingKeepsTheSameRowSpacingAcrossLevels() {
        val items = listOf(
            TodoItem("Parent", id = "p"),
            TodoItem("Child A", id = "a", parentId = "p"),
            TodoItem("Child B", id = "b", parentId = "p"),
            TodoItem("Other", id = "o"),
        )
        val state = mutableStateOf(items)
        rule.setContent {
            MaterialTheme {
                Box(Modifier.width(320.dp)) {
                    ConversationTodoCard(state.value, initiallyExpanded = true, onTodosChange = { state.value = it })
                }
            }
        }
        val strings = InstrumentationRegistry.getInstrumentation().targetContext.resources
        val add = strings.getString(R.string.todo_tree_add_child)
        assertEquals(2, rule.onAllNodesWithContentDescription(add).fetchSemanticsNodes().size)
        rule.onNodeWithText("Parent").assertExists()
        rule.onNodeWithText("Child A").assertDoesNotExist()
        rule.onNodeWithContentDescription(strings.getString(R.string.todo_tree_expand, "Parent")).performClick()
        val rows = listOf("p", "a", "b", "o").map {
            rule.onNodeWithTag("todo_row_$it").fetchSemanticsNode().boundsInRoot
        }
        assertTrue(rows.zipWithNext().all { (a, b) -> b.top >= a.bottom })
        assertTrue(rows.all { kotlin.math.abs(it.height - rows.first().height) <= 1f })
        val gaps = rows.zipWithNext { a, b -> b.top - a.bottom }
        assertTrue(gaps.all { kotlin.math.abs(it - gaps.first()) <= 1f })
        assertEquals(items, state.value)
    }
}
