package me.rerere.rikkahub.ui.components.ai

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.mcp.McpStatusLightAppearance
import me.rerere.rikkahub.ui.components.ui.NativeColorPalettePicker
import me.rerere.rikkahub.ui.theme.extendColors

/**
 * Self-contained settings card for the MCP status light.
 *
 * The host page owns persistence through [onChange]. Keeping this component
 * value-based makes it usable from Settings -> MCP without adding a route.
 */
@Composable
fun McpStatusLightAppearanceCard(
    appearance: McpStatusLightAppearance,
    onChange: (McpStatusLightAppearance) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showColorPicker by remember { mutableStateOf(false) }
    val config = appearance.normalized()

    Card(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.mcp_status_light_appearance_title),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = stringResource(R.string.mcp_status_light_appearance_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = config.rippleEnabled,
                    onCheckedChange = { enabled ->
                        onChange(config.copy(rippleEnabled = enabled))
                    },
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                McpStatusLight(
                    status = me.rerere.rikkahub.data.ai.mcp.McpStatus.Connected,
                    appearance = config,
                )
                Spacer(Modifier.width(12.dp))
                Text(stringResource(R.string.mcp_status_light_appearance_preview))
            }

            if (config.rippleEnabled) {
                TextButton(onClick = { showColorPicker = true }) {
                    Text(
                        text = stringResource(
                            R.string.mcp_status_light_appearance_color,
                            config.rippleColorRgb?.let(::formatRgb) ?: stringResource(
                                R.string.mcp_status_light_appearance_follow_theme
                            ),
                        )
                    )
                }
                AppearanceSlider(
                    label = R.string.mcp_status_light_appearance_range,
                    value = config.rippleRangeDp,
                    valueRange = McpStatusLightAppearance.MIN_RANGE_DP..McpStatusLightAppearance.MAX_RANGE_DP,
                    suffix = "dp",
                    onValueChange = { value -> onChange(config.copy(rippleRangeDp = value).normalized()) },
                )
                AppearanceSlider(
                    label = R.string.mcp_status_light_appearance_intensity,
                    value = config.rippleIntensity * 100f,
                    valueRange = 0f..100f,
                    suffix = "%",
                    onValueChange = {
                        onChange(config.copy(rippleIntensity = it / 100f).normalized())
                    },
                )
                AppearanceSlider(
                    label = R.string.mcp_status_light_appearance_cycle,
                    value = config.rippleCycleMillis.toFloat(),
                    valueRange = McpStatusLightAppearance.MIN_CYCLE_MILLIS.toFloat()..
                        McpStatusLightAppearance.MAX_CYCLE_MILLIS.toFloat(),
                    suffix = "ms",
                    onValueChange = {
                        onChange(config.copy(rippleCycleMillis = it.toInt()).normalized())
                    },
                )
            }
        }
    }

    if (showColorPicker) {
        val fallback = MaterialTheme.extendColors.green6
        val current = config.rippleColorRgb?.let { Color(it or 0xFF000000.toInt()) } ?: fallback
        AlertDialog(
            onDismissRequest = { showColorPicker = false },
            confirmButton = {},
            text = {
                Surface(shape = MaterialTheme.shapes.large) {
                    NativeColorPalettePicker(
                        color = current,
                        title = stringResource(R.string.mcp_status_light_appearance_color_title),
                        fallbackLabel = stringResource(R.string.mcp_status_light_appearance_follow_theme),
                        onUseFallback = {
                            onChange(config.copy(rippleColorRgb = null))
                            showColorPicker = false
                        },
                        onApply = { selected ->
                            onChange(config.copy(rippleColorRgb = selected.toArgb() and 0x00FFFFFF))
                            showColorPicker = false
                        },
                        onCancel = { showColorPicker = false },
                        modifier = Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                    )
                }
            },
        )
    }
}

@Composable
private fun AppearanceSlider(
    label: Int,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    suffix: String,
    onValueChange: (Float) -> Unit,
) {
    val safe = value.coerceIn(valueRange.start, valueRange.endInclusive)
    Column {
        Text(
            text = "${stringResource(label)} · ${safe.toDisplayNumber()} $suffix",
            style = MaterialTheme.typography.bodyMedium,
        )
        Slider(
            value = safe,
            onValueChange = onValueChange,
            valueRange = valueRange,
        )
    }
}

private fun Float.toDisplayNumber(): String =
    if (this % 1f == 0f) toInt().toString() else "%.1f".format(this)

private fun formatRgb(rgb: Int): String =
    "#${(rgb and 0x00FFFFFF).toString(16).uppercase().padStart(6, '0')}"
