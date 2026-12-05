package me.rerere.rikkahub.ui.components.ui

import android.content.Context
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.Flowchart01
import me.rerere.hugeicons.stroke.Sorting01
import me.rerere.rikkahub.R

private const val TASK_LIST_PREFERENCES = "task_list_controls"

// Each visible copy observes the same choices; only the first access after process start reads disk.
private object TaskSortPreferenceOwner {
    private var instance: TaskSortPreferences? = null

    @Synchronized
    fun get(context: Context): TaskSortPreferences = instance ?: run {
        val preferences = context.getSharedPreferences(TASK_LIST_PREFERENCES, Context.MODE_PRIVATE)
        TaskSortPreferences(
            read = { key -> preferences.getBoolean(key, false) },
            write = { key, value -> preferences.edit().putBoolean(key, value).apply() },
        ).also { instance = it }
    }
}

@Composable
internal fun rememberTaskSortPreferences(): TaskSortPreferences {
    val app = LocalContext.current.applicationContext
    return remember(app) { TaskSortPreferenceOwner.get(app) }
}

/** Small per-surface preference; independent keys prevent one list locking the other. */
internal class AutoJumpPreference internal constructor(
    private val preferences: android.content.SharedPreferences,
    private val key: String,
    initiallyLocked: Boolean,
) {
    var locked by mutableStateOf(initiallyLocked)
        private set

    fun updateLocked(value: Boolean) {
        locked = value
        preferences.edit().putBoolean(key, value).apply()
    }
}

@Composable
internal fun rememberAutoJumpPreference(key: String): AutoJumpPreference {
    val context = LocalContext.current
    return remember(key) {
        val preferences = context.applicationContext.getSharedPreferences(
            TASK_LIST_PREFERENCES,
            Context.MODE_PRIVATE,
        )
        AutoJumpPreference(preferences, key, preferences.getBoolean(key, false))
    }
}

/** Sort is tint-selected only; only the locked jump action gets a shallow rounded square. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TaskListControlButtons(
    enabled: Boolean,
    sortSelected: Boolean,
    showContinuation: Boolean = false,
    continuationAvailable: Boolean = false,
    continuationEnabled: Boolean = false,
    continuationDescription: String = "",
    onContinuationClick: () -> Unit = {},
    sortDescription: String,
    onSortClick: () -> Unit,
    autoJump: AutoJumpPreference,
    onJumpBottom: suspend () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    var jumpActive by remember { mutableStateOf(false) }
    val normalTint = MaterialTheme.colorScheme.onSurfaceVariant
    val disabledTint = normalTint.copy(alpha = 0.38f)
    val longClickLabel = stringResource(
        if (autoJump.locked) R.string.task_list_auto_jump_disable else R.string.task_list_auto_jump_enable
    )
    val jumpDescription = stringResource(R.string.task_list_jump_bottom)
    val lockedDescription = stringResource(R.string.task_list_auto_jump_locked)

    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .clickable(enabled = enabled, onClick = onSortClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = HugeIcons.Sorting01,
                contentDescription = sortDescription,
                modifier = Modifier.size(16.dp),
                tint = when {
                    !enabled -> disabledTint
                    sortSelected -> MaterialTheme.colorScheme.primary
                    else -> normalTint
                },
            )
        }
        if (showContinuation) Box(
            modifier = Modifier
                .size(28.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(
                    if (continuationAvailable && continuationEnabled) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.48f)
                    } else {
                        androidx.compose.ui.graphics.Color.Transparent
                    }
                )
                .semantics {
                    contentDescription = continuationDescription
                    if (continuationEnabled) stateDescription = continuationDescription
                }
                .clickable(
                    enabled = true,
                    onClick = onContinuationClick,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = HugeIcons.Flowchart01,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = when {
                    !continuationAvailable -> disabledTint
                    continuationEnabled -> MaterialTheme.colorScheme.primary
                    else -> normalTint
                },
            )
        }
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(
                    if (autoJump.locked) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.48f)
                    } else {
                        androidx.compose.ui.graphics.Color.Transparent
                    }
                )
                .semantics {
                    contentDescription = jumpDescription
                    if (autoJump.locked) stateDescription = lockedDescription
                }
                .combinedClickable(
                    enabled = enabled,
                    onClickLabel = jumpDescription,
                    onLongClickLabel = longClickLabel,
                    onLongClick = { autoJump.updateLocked(!autoJump.locked) },
                    onClick = {
                        scope.launch {
                            jumpActive = true
                            try {
                                onJumpBottom()
                                delay(300)
                            } finally {
                                jumpActive = false
                            }
                        }
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = HugeIcons.ArrowDown01,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = when {
                    !enabled -> disabledTint
                    jumpActive -> MaterialTheme.colorScheme.primary
                    else -> normalTint
                },
            )
        }
    }
}
