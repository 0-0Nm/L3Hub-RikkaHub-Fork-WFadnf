package me.rerere.rikkahub.ui.pages.setting

import android.animation.ValueAnimator
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import me.rerere.rikkahub.ui.components.ui.NativeColorPalettePicker
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.rikkahub.ui.components.nav.BackButton
import org.koin.androidx.compose.koinViewModel
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.subagent.SUB_AGENT_STATE_COMPLETED
import me.rerere.rikkahub.data.ai.subagent.SUB_AGENT_STATE_FAILED
import me.rerere.rikkahub.data.ai.subagent.SUB_AGENT_STATE_RUNNING
import me.rerere.rikkahub.data.ai.subagent.SUB_AGENT_STATE_STOPPED
import me.rerere.rikkahub.data.datastore.TaskRippleSetting
import me.rerere.rikkahub.ui.pages.chat.AgentStatusDot
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TaskRippleSettingsPage(vm: SettingVM = koinViewModel()) {
    val saved by vm.settings.collectAsStateWithLifecycle()
    var settings by remember { mutableStateOf(saved.displaySetting.taskRipple) }
    var popupHeightPercent by remember(saved.displaySetting.taskTreePopupHeightPercent) {
        mutableIntStateOf(saved.displaySetting.taskTreePopupHeightPercent.coerceIn(40, 90))
    }
    var reset by remember { mutableStateOf(false) }
    var previewState by remember { mutableStateOf<String?>(SUB_AGENT_STATE_RUNNING) }
    val motion = !saved.displaySetting.disableAnimations && ValueAnimator.areAnimatorsEnabled()
    val onChange: (TaskRippleSetting) -> Unit = { value ->
        settings = value
        vm.updateSettings { current -> current.copy(displaySetting = current.displaySetting.copy(taskRipple = value)) }
    }
    Scaffold(topBar = {
        TopAppBar(title = { Text(stringResource(R.string.task_ripple_title)) },
            navigationIcon = { BackButton() },
            actions = { TextButton(onClick = { reset = true }) { Text(stringResource(R.string.task_ripple_reset)) } })
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding(), horizontalAlignment = Alignment.End) {
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.task_ripple_appearance), style = MaterialTheme.typography.titleMedium)
        RippleHex(R.string.task_ripple_core_color, R.string.task_ripple_theme, settings.coreColorRgb, MaterialTheme.colorScheme.primary) {
            onChange(settings.copy(coreColorRgb = it))
        }
        RippleHex(R.string.task_ripple_outer_color, R.string.task_ripple_core_link, settings.outerColorRgb, settings.coreColorRgb?.let { Color(it or 0xff000000.toInt()) } ?: MaterialTheme.colorScheme.primary) {
            onChange(settings.copy(outerColorRgb = it))
        }
        RippleHex(R.string.task_tree_state_completed, R.string.task_ripple_theme, settings.completedColorRgb, MaterialTheme.colorScheme.tertiary) {
            onChange(settings.copy(completedColorRgb = it))
        }
        RippleHex(R.string.task_tree_state_failed, R.string.task_ripple_theme, settings.failedColorRgb, MaterialTheme.colorScheme.error) {
            onChange(settings.copy(failedColorRgb = it))
        }
        RippleHex(R.string.task_ripple_root_color, R.string.task_ripple_theme, settings.rootColorRgb, MaterialTheme.colorScheme.outline) {
            onChange(settings.copy(rootColorRgb = it))
        }
        RippleHex(R.string.task_ripple_stopped_color, R.string.task_ripple_theme, settings.stoppedColorRgb, MaterialTheme.colorScheme.outline) {
            onChange(settings.copy(stoppedColorRgb = it))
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
        RippleSlider(
            label = R.string.task_tree_popup_height,
            value = popupHeightPercent.toFloat(),
            range = 40f..90f,
            unit = "%",
        ) { value ->
            val percent = value.roundToInt().coerceIn(40, 90)
            popupHeightPercent = percent
            vm.updateSettings { current ->
                current.copy(
                    displaySetting = current.displaySetting.copy(
                        taskTreePopupHeightPercent = percent,
                    ),
                )
            }
        }
            }
            Card(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    val (fallback, label) = when (previewState) {
                        SUB_AGENT_STATE_COMPLETED -> MaterialTheme.colorScheme.tertiary to R.string.task_tree_state_completed
                        SUB_AGENT_STATE_FAILED -> MaterialTheme.colorScheme.error to R.string.task_tree_state_failed
                        null -> MaterialTheme.colorScheme.outline to R.string.task_ripple_root_color
                        SUB_AGENT_STATE_STOPPED -> MaterialTheme.colorScheme.outline to R.string.task_ripple_stopped_color
                        else -> MaterialTheme.colorScheme.primary to R.string.task_tree_state_running
                    }
                    AgentStatusDot(previewState, fallback, motion && previewState == SUB_AGENT_STATE_RUNNING, settings, isRoot = previewState == null)
                    Spacer(Modifier.width(12.dp))
                    TextButton(onClick = {
                        previewState = when (previewState) {
                            SUB_AGENT_STATE_RUNNING -> SUB_AGENT_STATE_COMPLETED
                            SUB_AGENT_STATE_COMPLETED -> SUB_AGENT_STATE_FAILED
                            SUB_AGENT_STATE_FAILED -> SUB_AGENT_STATE_STOPPED
                            SUB_AGENT_STATE_STOPPED -> null
                            else -> SUB_AGENT_STATE_RUNNING
                        }
                    }) { Text(stringResource(label)) }
                }
            }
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
private fun RippleHex(label: Int, followLabel: Int, color: Int?, fallback: Color, onChange: (Int?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val current = color?.let { Color(it or 0xff000000.toInt()) } ?: fallback
    TextButton(onClick = { open = true }) {
        val value = color?.let { "#" + (it and 0xffffff).toString(16).uppercase().padStart(6, '0') }
            ?: stringResource(followLabel)
        Text("${stringResource(label)} · $value")
    }
    if (open) androidx.compose.ui.window.Dialog(onDismissRequest = { open = false }) {
        Surface(shape = MaterialTheme.shapes.large) {
            NativeColorPalettePicker(
                color = current,
                title = stringResource(label),
                fallbackLabel = stringResource(followLabel),
                onUseFallback = { onChange(null); open = false },
                onApply = { onChange(it.toArgb() and 0xffffff); open = false },
                onCancel = { open = false },
                modifier = Modifier.imePadding().heightIn(max = 640.dp)
                    .verticalScroll(rememberScrollState()).padding(16.dp),
            )
        }
    }
}
