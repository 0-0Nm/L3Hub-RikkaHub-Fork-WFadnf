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
