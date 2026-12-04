package me.rerere.rikkahub.ui.pages.setting

import android.animation.ValueAnimator
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.subagent.SUB_AGENT_STATE_COMPLETED
import me.rerere.rikkahub.data.ai.subagent.SUB_AGENT_STATE_RUNNING
import me.rerere.rikkahub.data.datastore.TaskRippleSetting
import me.rerere.rikkahub.ui.pages.chat.AgentStatusDot
import kotlin.math.roundToInt

@Composable
internal fun TaskRipplePreferences(
    settings: TaskRippleSetting,
    reduceMotion: Boolean,
    embedded: Boolean,
    onBack: () -> Unit,
    onChange: (TaskRippleSetting) -> Unit,
) {
    var reset by remember { mutableStateOf(false) }
    val motion = !reduceMotion && ValueAnimator.areAnimatorsEnabled()
    // An embedded item is already measured by the preferences LazyColumn.
    // Give it ordinary content; only the standalone viewport owns its scroll.
    val page = if (embedded) Modifier.fillMaxWidth()
        else Modifier.fillMaxSize().verticalScroll(rememberScrollState())
    Column(page.padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = onBack) { Text(stringResource(R.string.task_ripple_back)) }
            TextButton(onClick = { reset = true }) { Text(stringResource(R.string.task_ripple_reset)) }
        }
        Text(stringResource(R.string.task_ripple_title), style = MaterialTheme.typography.headlineSmall)
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.task_ripple_preview), style = MaterialTheme.typography.titleSmall)
                Row(Modifier.padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    AgentStatusDot(SUB_AGENT_STATE_RUNNING, MaterialTheme.colorScheme.primary, motion, settings)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.task_tree_state_running))
                }
                Row(Modifier.padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    AgentStatusDot(SUB_AGENT_STATE_COMPLETED, MaterialTheme.colorScheme.tertiary, false, settings)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.task_tree_state_completed))
                }
                if (!motion) Text(stringResource(R.string.task_ripple_motion_off))
            }
        }
        Text(stringResource(R.string.task_ripple_appearance), style = MaterialTheme.typography.titleMedium)
        RippleHex(R.string.task_ripple_core_color, R.string.task_ripple_theme, settings.coreColorRgb) {
            onChange(settings.copy(coreColorRgb = it))
        }
        RippleHex(R.string.task_ripple_outer_color, R.string.task_ripple_core_link, settings.outerColorRgb) {
            onChange(settings.copy(outerColorRgb = it))
        }
        RippleSlider(R.string.task_ripple_core_size, settings.coreDp, 4f..8f, "dp") {
            onChange(settings.copy(coreDp = it, outerDp = settings.outerDp.coerceAtLeast(it)))
        }
        RippleSlider(R.string.task_ripple_outer_size, settings.outerDp, settings.coreDp.coerceIn(4f, 8f)..36f, "dp") {
            onChange(settings.copy(outerDp = it))
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.task_ripple_scale), Modifier.weight(1f))
            Switch(checked = settings.scaleEnabled, onCheckedChange = { onChange(settings.copy(scaleEnabled = it)) },
                modifier = Modifier)
        }
        RippleSlider(R.string.task_ripple_scale, settings.scalePercent.toFloat(), 50f..200f, "%", settings.scaleEnabled) {
            onChange(settings.copy(scalePercent = it.roundToInt()))
        }
        Text(stringResource(R.string.task_ripple_animation), style = MaterialTheme.typography.titleMedium)
        RippleSlider(R.string.task_ripple_cycle, settings.cycleMillis.toFloat(), 800f..3000f, "ms") {
            onChange(settings.copy(cycleMillis = it.roundToInt()))
        }
        RippleSlider(R.string.task_ripple_alpha, settings.startAlpha * 100, 0f..100f, "%") {
            onChange(settings.copy(startAlpha = it / 100f))
        }
        RippleSlider(R.string.task_ripple_half, settings.halfwayRetention * 100, 0f..100f, "%") {
            onChange(settings.copy(halfwayRetention = it / 100f))
        }
        RippleSlider(R.string.task_ripple_end, settings.fadeEnd * 100, 60f..100f, "%") {
            onChange(settings.copy(fadeEnd = it / 100f))
        }
    }
    if (reset) AlertDialog(onDismissRequest = { reset = false },
        title = { Text(stringResource(R.string.task_ripple_reset)) },
        confirmButton = { TextButton(onClick = { reset = false; onChange(TaskRippleSetting()) }) {
            Text(stringResource(R.string.task_ripple_reset))
        } }, dismissButton = { TextButton(onClick = { reset = false }) {
            Text(stringResource(android.R.string.cancel))
        } })
}

@Composable
private fun RippleSlider(label: Int, value: Float, range: ClosedFloatingPointRange<Float>, unit: String,
    enabled: Boolean = true, onChange: (Float) -> Unit) {
    val safe = value.takeIf { it.isFinite() }?.coerceIn(range.start, range.endInclusive) ?: range.start
    var draft by remember(safe) { mutableFloatStateOf(safe) }
    Column {
        Text("${stringResource(label)} · ${((draft * 10f).roundToInt() / 10f)} $unit")
        Slider(value = draft, onValueChange = { draft = it; onChange(it) },
            modifier = Modifier.fillMaxWidth(), valueRange = range, enabled = enabled)
    }
}

@Composable
private fun RippleHex(label: Int, followLabel: Int, color: Int?, onChange: (Int?) -> Unit) {
    val current = color?.and(0xffffff)?.toString(16)?.uppercase()?.padStart(6, '0').orEmpty()
    var draft by remember(current) { mutableStateOf(current) }
    val clean = draft.removePrefix("#")
    val parsed = clean.takeIf { it.length == 6 && it.all { c -> c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F' } }?.toIntOrNull(16)
    Column {
        OutlinedTextField(value = draft, onValueChange = { if (it.length <= 7) draft = it },
            modifier = Modifier.fillMaxWidth(), singleLine = true,
            label = { Text(stringResource(label)) }, placeholder = { Text("#RRGGBB") })
        Row {
            TextButton(onClick = { onChange(null); draft = "" }) { Text(stringResource(followLabel)) }
            TextButton(onClick = { onChange(parsed) }, enabled = parsed != null) { Text(stringResource(taskRippleApply)) }
        }
    }
}

private val taskRippleApply = R.string.task_ripple_apply
