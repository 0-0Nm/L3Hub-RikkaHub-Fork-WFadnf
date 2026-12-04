package me.rerere.rikkahub.ui.pages.chat

internal object TaskRippleMath {
    const val defaultCoreDp = 6f
    const val defaultOuterDp = defaultCoreDp * (1f + 0.56f / 0.43f)
    const val defaultCycleMillis = 1500
    const val defaultStartAlpha = 100f / 255f

    fun outerAlpha(phase: Float, startAlpha: Float, halfwayRetention: Float, fadeEnd: Float): Float {
        val t = phase.unitOr(0f)
        val start = startAlpha.unitOr(defaultStartAlpha)
        val half = start * halfwayRetention.unitOr(0.5f)
        val end = fadeEnd.unitOr(1f).coerceAtLeast(0.6f)
        return when {
            t <= 0.5f -> start + (half - start) * (2f * t)
            t < end -> half * ((end - t) / (end - 0.5f))
            else -> 0f
        }
    }

    fun effectiveScale(enabled: Boolean, requestedPercent: Int, outerDp: Float, availableDp: Float): Float {
        val outer = outerDp.takeIf { it.isFinite() && it > 0f } ?: defaultOuterDp
        val available = availableDp.takeIf { it.isFinite() && it >= 0f } ?: 0f
        val requested = if (enabled) requestedPercent.coerceIn(50, 200) / 100f else 1f
        return minOf(requested, available / outer)
    }

    fun diameterAt(phase: Float, coreDp: Float, outerDp: Float, scale: Float): Float {
        val core = coreDp.takeIf { it.isFinite() }?.coerceIn(4f, 8f) ?: defaultCoreDp
        val outer = (outerDp.takeIf { it.isFinite() } ?: defaultOuterDp).coerceAtLeast(core)
        val multiplier = scale.takeIf { it.isFinite() }?.coerceAtLeast(0f) ?: 1f
        return (core + (outer - core) * phase.unitOr(0f)) * multiplier
    }

    private fun Float.unitOr(default: Float): Float = if (isFinite()) coerceIn(0f, 1f) else default
}
