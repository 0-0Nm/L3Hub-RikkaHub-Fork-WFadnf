package me.rerere.rikkahub.ui.components.ai

import android.animation.ValueAnimator
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.mcp.McpStatus
import me.rerere.rikkahub.data.ai.mcp.McpStatusLightAppearance
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.theme.extendColors

/**
 * MCP connection indicator shared by the settings list and the MCP picker.
 *
 * The status mapping is intentionally unchanged: Connecting, Reconnecting and
 * Authorizing remain spinners; Connected is the only state that can animate;
 * Idle, Error and NeedsAuthorization remain static red/green-compatible dots.
 */
@Composable
fun McpStatusLight(
    status: McpStatus,
    modifier: Modifier = Modifier,
    appearance: McpStatusLightAppearance = McpStatusLightAppearance(),
) {
    val connecting = status == McpStatus.Connecting ||
        status == McpStatus.Authorizing ||
        status is McpStatus.Reconnecting
    val description = stringResource(
        when {
            connecting -> R.string.mcp_status_connecting
            status == McpStatus.Connected -> R.string.mcp_status_connected
            else -> R.string.mcp_status_disconnected
        }
    )
    val motionEnabled = !LocalSettings.current.displaySetting.disableAnimations &&
        ValueAnimator.areAnimatorsEnabled()
    val config = appearance.normalized()
    val connected = status == McpStatus.Connected
    val animateRipple = connected && config.rippleEnabled && motionEnabled

    Box(
        modifier = modifier
            .size(24.dp)
            .clearAndSetSemantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        if (connecting) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.primary,
            )
        } else {
            val color = if (connected) {
                MaterialTheme.extendColors.green6
            } else {
                MaterialTheme.extendColors.red6
            }
            val rippleColor = config.rippleColorRgb?.let { rgb ->
                androidx.compose.ui.graphics.Color(rgb or 0xFF000000.toInt())
            } ?: color
            val progress by rememberMcpRippleProgress(
                enabled = animateRipple,
                cycleMillis = config.rippleCycleMillis,
            )
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .drawBehind {
                        val dotRadius = 4.5.dp.toPx() // 9dp point in a fixed 24dp slot
                        // Keep the E360 static halo and dot whenever ripple is off or motion is reduced.
                        drawCircle(color = color.copy(alpha = 0.18f), radius = dotRadius * 1.9f)
                        if (animateRipple) {
                            val maxRadius = (config.rippleRangeDp.dp.toPx() / 2f).coerceAtMost(size.minDimension / 2f - 1.dp.toPx())
                            val radius = dotRadius + (maxRadius - dotRadius).coerceAtLeast(0f) * progress
                            drawCircle(
                                color = rippleColor.copy(alpha = config.rippleIntensity * (1f - progress)),
                                radius = radius,
                                style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx()),
                            )
                        }
                        drawCircle(color = color, radius = dotRadius)
                    },
            )
        }
    }
}

@Composable
private fun rememberMcpRippleProgress(
    enabled: Boolean,
    cycleMillis: Int,
): androidx.compose.runtime.State<Float> {
    if (!enabled) return androidx.compose.runtime.remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    val transition = rememberInfiniteTransition(label = "mcp_status_ripple")
    return transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = cycleMillis, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "mcp_status_ripple_progress",
    )
}
