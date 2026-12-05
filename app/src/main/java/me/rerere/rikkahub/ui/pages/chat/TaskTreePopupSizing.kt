package me.rerere.rikkahub.ui.pages.chat

internal const val TASK_TREE_POPUP_MIN_PERCENT = 40
internal const val TASK_TREE_POPUP_MAX_PERCENT = 90
internal const val TASK_TREE_POPUP_DEFAULT_PERCENT = 75
internal const val TASK_TREE_POPUP_MIN_RATIO = 0.40f
internal const val TASK_TREE_POPUP_MAX_RATIO = 0.90f

internal fun normalizeTaskTreePopupHeightPercent(raw: Int): Int =
    raw.coerceIn(TASK_TREE_POPUP_MIN_PERCENT, TASK_TREE_POPUP_MAX_PERCENT)

internal fun taskTreePopupRatioAfterDrag(
    startRatio: Float,
    deltaY: Float,
    availableHeightPx: Float,
): Float {
    if (!startRatio.isFinite() || !deltaY.isFinite() ||
        !availableHeightPx.isFinite() || availableHeightPx <= 0f
    ) return TASK_TREE_POPUP_DEFAULT_PERCENT / 100f
    return (startRatio - deltaY / availableHeightPx).coerceIn(0.2f, 1f)
}

internal enum class TaskTreePopupReleaseAction { Keep, SpringBackToMax, Dismiss }

internal fun taskTreePopupReleaseAction(ratio: Float): TaskTreePopupReleaseAction = when {
    !ratio.isFinite() || ratio > TASK_TREE_POPUP_MAX_RATIO -> TaskTreePopupReleaseAction.SpringBackToMax
    ratio < TASK_TREE_POPUP_MIN_RATIO -> TaskTreePopupReleaseAction.Dismiss
    else -> TaskTreePopupReleaseAction.Keep
}
