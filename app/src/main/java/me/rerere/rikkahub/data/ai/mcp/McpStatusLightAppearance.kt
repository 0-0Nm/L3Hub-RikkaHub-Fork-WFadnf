package me.rerere.rikkahub.data.ai.mcp

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * MCP 状态灯的独立外观设置。
 *
 * The status machine remains the source of truth. This value only controls the
 * connected-state decoration; all non-connected states keep their existing
 * spinner/static rendering.
 */
@Serializable
data class McpStatusLightAppearance(
    /** Default-off keeps the E360 static appearance byte-for-byte in intent. */
    val rippleEnabled: Boolean = false,
    /** RGB override, without alpha. null follows the native connected color. */
    val rippleColorRgb: Int? = null,
    /** Animated ring diameter in dp; the fixed host slot remains 24dp. */
    val rippleRangeDp: Float = 24f,
    /** Peak ring alpha. Renderer clamps malformed imported values. */
    val rippleIntensity: Float = 0.18f,
    /** One pulse period in milliseconds. */
    val rippleCycleMillis: Int = 1500,
) {
    fun normalized(): McpStatusLightAppearance = copy(
        rippleColorRgb = rippleColorRgb?.and(RGB_MASK),
        rippleRangeDp = rippleRangeDp.takeIf { it.isFinite() }?.coerceIn(MIN_RANGE_DP, MAX_RANGE_DP)
            ?: DEFAULT_RANGE_DP,
        rippleIntensity = rippleIntensity.takeIf { it.isFinite() }?.coerceIn(MIN_INTENSITY, MAX_INTENSITY)
            ?: DEFAULT_INTENSITY,
        rippleCycleMillis = rippleCycleMillis.coerceIn(MIN_CYCLE_MILLIS, MAX_CYCLE_MILLIS),
    )

    companion object {
        const val DEFAULT_RANGE_DP = 24f
        const val DEFAULT_INTENSITY = 0.18f
        const val MIN_RANGE_DP = 9f
        const val MAX_RANGE_DP = 24f
        const val MIN_INTENSITY = 0f
        const val MAX_INTENSITY = 1f
        const val MIN_CYCLE_MILLIS = 600
        const val MAX_CYCLE_MILLIS = 3000
        private const val RGB_MASK = 0x00FFFFFF
    }
}

private val McpStatusLightJson = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
}

/** Standalone JSON helpers for a dedicated preference key or settings backup. */
fun encodeMcpStatusLightAppearance(value: McpStatusLightAppearance): String =
    McpStatusLightJson.encodeToString(McpStatusLightAppearance.serializer(), value.normalized())

fun decodeMcpStatusLightAppearance(value: String): McpStatusLightAppearance =
    runCatching {
        McpStatusLightJson.decodeFromString(McpStatusLightAppearance.serializer(), value).normalized()
    }.getOrDefault(McpStatusLightAppearance())
