package me.rerere.rikkahub.ui.pages.chat

internal const val DRAWER_ALL = "all"
internal const val DRAWER_UNFILED = "unfiled"

internal fun drawerGridColumns(widthDp: Float, fontScale: Float): Int =
    if (widthDp < 288f || fontScale >= 1.3f) 2 else 3

internal fun drawerFolderPreference(assistant: String) = "drawer_folder_filter_$assistant"

// 未归类始终存在，即使数量归零。只在所属助手的数据已到达时校验持久值。
internal fun drawerFolderSelection(saved: String?, folderIds: Set<String>): String =
    saved?.takeIf { it == DRAWER_UNFILED || it in folderIds } ?: DRAWER_ALL

internal fun drawerFolderBucket(id: String?, folderIds: Set<String>): String =
    id?.takeIf { it in folderIds } ?: DRAWER_UNFILED

internal enum class DrawerTitleMode {
    ELLIPSIS, CURRENT, SMART, ALL;

    fun allows(current: Boolean, active: Boolean): Boolean = when (this) {
        ELLIPSIS -> false
        CURRENT -> current
        SMART -> current || active
        ALL -> true
    }

    companion object {
        fun read(raw: String?) = entries.firstOrNull { it.name == raw } ?: SMART
    }
}

internal fun drawerTitleVisible(top: Int, height: Int, start: Int, end: Int, stripBottom: Int?): Boolean =
    height > 0 && top < end && top + height > maxOf(start, stripBottom ?: start)

// Active time only. The first wait belongs to opening, not to every repetition.
internal class TitleTrip(distancePx: Int, density: Float) {
    private val leg = (distancePx / (22.0 * density) * 1000).toLong().coerceAtLeast(1L)
    private val cycle = leg * 2 + 2000 + 3000

    fun sample(elapsed: Long): TitleFrame {
        if (elapsed < 800) return TitleFrame(0f, 800 - elapsed)
        val t = (elapsed - 800) % cycle
        return when {
            t < leg -> TitleFrame(t.toFloat() / leg)
            t < leg + 2000 -> TitleFrame(1f, leg + 2000 - t)
            t < cycle - 3000 -> {
                val back = (t - leg - 2000).toFloat() / leg
                TitleFrame(1f - back * back * (3f - 2f * back))
            }
            else -> TitleFrame(0f, cycle - t)
        }
    }
}

internal data class TitleFrame(val fraction: Float, val waitMs: Long = 0)

internal class TitleClock {
    private var accumulated = 0L
    private var resumedAt: Long? = null

    fun resume(now: Long) {
        if (resumedAt == null) resumedAt = now
    }

    fun elapsed(now: Long) = accumulated + (resumedAt?.let { now - it } ?: 0L)

    fun pause(now: Long) {
        accumulated = elapsed(now)
        resumedAt = null
    }
}
