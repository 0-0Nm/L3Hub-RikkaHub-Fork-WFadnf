package me.rerere.rikkahub.ui.components.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.R

/**
 * A reusable native Compose color-palette wrapper around [ColorPickerRow].
 *
 * The component owns a draft color. [onApply] receives the draft only after the
 * Apply button is pressed; [onCancel] discards it. The optional [onDraftChange]
 * is an observation hook and must not be used as the persistence callback.
 */
@Composable
fun NativeColorPalettePicker(
    color: Color,
    onApply: (Color) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    fallbackLabel: String? = null,
    onUseFallback: (() -> Unit)? = null,
    showAlpha: Boolean = false,
    presets: List<Color> = NativeColorPalettePickerDefaults.presets,
    onDraftChange: (Color) -> Unit = {},
    cancelLabel: String? = null,
    applyLabel: String? = null,
) {
    var draft by remember(color) { mutableStateOf(color) }
    var changed by remember(color) { mutableStateOf(false) }
    var lastExternalColor by remember { mutableStateOf(color) }

    // Accept an external commit while preserving an in-progress draft.
    LaunchedEffect(color) {
        if (color != lastExternalColor && !changed) {
            draft = color
        }
        lastExternalColor = color
    }

    fun updateDraft(next: Color) {
        draft = next
        changed = next != color
        onDraftChange(next)
    }

    val resolvedCancelLabel = cancelLabel ?: stringResource(R.string.native_color_picker_cancel)
    val resolvedApplyLabel = applyLabel ?: stringResource(R.string.native_color_picker_apply)

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (title != null || fallbackLabel != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                if (title != null) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                } else {
                    Box(Modifier.weight(1f))
                }
                if (fallbackLabel != null) {
                    if (onUseFallback != null) {
                        AssistChip(
                            onClick = onUseFallback,
                            label = { Text(fallbackLabel) },
                        )
                    } else {
                        Text(
                            text = fallbackLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        HsvPaletteSurface(
            color = draft,
            onColorChange = ::updateDraft,
            modifier = Modifier.fillMaxWidth(),
        )

        PresetRow(
            colors = presets,
            selected = draft,
            onColorSelected = { preset ->
                updateDraft(preset.copy(alpha = draft.alpha))
            },
        )

        ColorPickerRow(
            color = draft,
            onColorChange = ::updateDraft,
            showAlpha = showAlpha,
            scrollable = false,
        )

        HorizontalDivider()

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            TextButton(
                onClick = {
                    draft = color
                    changed = false
                    onCancel()
                },
            ) {
                Text(resolvedCancelLabel)
            }
            Button(
                enabled = changed,
                onClick = {
                    onApply(draft)
                    changed = false
                    lastExternalColor = draft
                },
            ) {
                Text(resolvedApplyLabel)
            }
        }
    }
}

/** Built-in Material-oriented seed colors; callers can provide their own list. */
object NativeColorPalettePickerDefaults {
    val presets: List<Color> = listOf(
        Color(0xFF6750A4),
        Color(0xFF116682),
        Color(0xFF4C662B),
        Color(0xFF8B5000),
        Color(0xFF8E4955),
        Color(0xFF5C5C5C),
        Color(0xFFB3261E),
        Color(0xFF0061A4),
    )
}

@Composable
private fun HsvPaletteSurface(
    color: Color,
    onColorChange: (Color) -> Unit,
    modifier: Modifier = Modifier,
) {
    val hsv = remember(color.toArgb()) { color.toHsv() }
    val latestColorChange by rememberUpdatedState(onColorChange)
    val latestHsv by rememberUpdatedState(hsv)
    var paletteSize by remember { mutableStateOf(IntSize.Zero) }
    var hueSize by remember { mutableStateOf(IntSize.Zero) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Canvas(
            modifier = modifier
                .height(176.dp)
                .clip(RoundedCornerShape(16.dp))
                .onSizeChanged { paletteSize = it }
                .pointerInput(paletteSize) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        updatePaletteColor(down.position, paletteSize, latestHsv, latestColorChange)
                        drag(down.id) { change ->
                            change.consume()
                            updatePaletteColor(change.position, paletteSize, latestHsv, latestColorChange)
                        }
                    }
                },
        ) {
            val hueColor = hsvToColor(hsv[0], 1f, 1f, 1f)
            drawRect(
                brush = Brush.horizontalGradient(listOf(Color.White, hueColor)),
            )
            drawRect(
                brush = Brush.verticalGradient(listOf(Color.Transparent, Color.Black)),
            )
            drawPaletteIndicator(hsv[1], hsv[2], size.width, size.height, color)
        }

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp)
                .clip(RoundedCornerShape(14.dp))
                .onSizeChanged { hueSize = it }
                .pointerInput(hueSize) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        updateHue(down.position, hueSize, latestHsv, latestColorChange)
                        drag(down.id) { change ->
                            change.consume()
                            updateHue(change.position, hueSize, latestHsv, latestColorChange)
                        }
                    }
                },
        ) {
            drawHueStrip()
            val x = (hsv[0] / 360f).coerceIn(0f, 1f) * size.width
            drawCircle(
                color = Color.White,
                radius = 9.dp.toPx(),
                center = Offset(x, size.height / 2f),
            )
            drawCircle(
                color = Color.Black,
                radius = 7.dp.toPx(),
                center = Offset(x, size.height / 2f),
            )
        }
    }
}

@Composable
private fun PresetRow(
    colors: List<Color>,
    selected: Color,
    onColorSelected: (Color) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = stringResource(R.string.native_color_picker_presets),
            style = MaterialTheme.typography.labelLarge,
        )
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 2.dp),
        ) {
            items(colors) { preset ->
                val selectedPreset =
                    (preset.toArgb() and 0x00FFFFFF) == (selected.toArgb() and 0x00FFFFFF)
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(preset)
                        .border(
                            width = if (selectedPreset) 3.dp else 1.dp,
                            color = if (selectedPreset) {
                                MaterialTheme.colorScheme.onSurface
                            } else {
                                MaterialTheme.colorScheme.outlineVariant
                            },
                            shape = CircleShape,
                        )
                        .clickable { onColorSelected(preset) },
                )
            }
        }
    }
}

private fun updatePaletteColor(
    position: Offset,
    size: IntSize,
    hsv: FloatArray,
    onColorChange: (Color) -> Unit,
) {
    if (size.width <= 0 || size.height <= 0) return
    val saturation = (position.x / size.width).coerceIn(0f, 1f)
    val value = (1f - position.y / size.height).coerceIn(0f, 1f)
    onColorChange(hsvToColor(hsv[0], saturation, value, hsv[3]))
}

private fun updateHue(
    position: Offset,
    size: IntSize,
    hsv: FloatArray,
    onColorChange: (Color) -> Unit,
) {
    if (size.width <= 0) return
    val hue = (position.x / size.width * 360f).coerceIn(0f, 360f)
    onColorChange(hsvToColor(hue, hsv[1], hsv[2], hsv[3]))
}

private fun DrawScope.drawPaletteIndicator(
    saturation: Float,
    value: Float,
    width: Float,
    height: Float,
    color: Color,
) {
    val center = Offset(
        x = saturation.coerceIn(0f, 1f) * width,
        y = (1f - value.coerceIn(0f, 1f)) * height,
    )
    drawCircle(Color.White, radius = 11.dp.toPx(), center = center)
    drawCircle(Color.Black, radius = 9.dp.toPx(), center = center)
    drawCircle(color, radius = 7.dp.toPx(), center = center)
}

private fun DrawScope.drawHueStrip() {
    drawRect(
        brush = Brush.horizontalGradient(
            listOf(
                Color.Red,
                Color.Yellow,
                Color.Green,
                Color.Cyan,
                Color.Blue,
                Color.Magenta,
                Color.Red,
            )
        )
    )
}

private fun Color.toHsv(): FloatArray {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(toArgb(), hsv)
    return floatArrayOf(hsv[0], hsv[1], hsv[2], alpha)
}

private fun hsvToColor(hue: Float, saturation: Float, value: Float, alpha: Float): Color =
    Color(
        android.graphics.Color.HSVToColor(
            floatArrayOf(
                hue.coerceIn(0f, 360f),
                saturation.coerceIn(0f, 1f),
                value.coerceIn(0f, 1f),
            )
        )
    ).copy(alpha = alpha.coerceIn(0f, 1f))
