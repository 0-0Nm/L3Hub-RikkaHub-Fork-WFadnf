package me.rerere.rikkahub.data.model

import java.time.Instant

/** Display-only ordering. Stable timestamps and explicit indices keep anchors deterministic. */
internal fun <T> orderTaskTree(
    root: T,
    newestFirst: Boolean,
    children: (T) -> List<T>,
    rebuild: (T, List<T>) -> T,
    createdAt: (T) -> Instant,
): T {
    val orderedChildren = children(root).map { child ->
        orderTaskTree(child, newestFirst, children, rebuild, createdAt)
    }.withIndex().sortedWith(
        if (newestFirst) {
            compareByDescending<IndexedValue<T>> { createdAt(it.value) }.thenBy { it.index }
        } else {
            compareBy<IndexedValue<T>> { createdAt(it.value) }.thenBy { it.index }
        },
    ).map { it.value }
    // The root is always retained; only each sibling group is ordered.
    return rebuild(root, orderedChildren)
}

/** Original indices, optionally with pending/running before completed/cancelled. */
internal fun todoDisplayIndices(statuses: List<TodoStatus>, openFirst: Boolean): List<Int> {
    if (!openFirst) return statuses.indices.toList()
    val open = statuses.indices.filter {
        statuses[it] == TodoStatus.PENDING || statuses[it] == TodoStatus.IN_PROGRESS
    }
    val closed = statuses.indices.filter {
        statuses[it] == TodoStatus.COMPLETED || statuses[it] == TodoStatus.CANCELLED
    }
    return open + closed
}
