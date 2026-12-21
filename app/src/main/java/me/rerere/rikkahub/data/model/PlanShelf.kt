package me.rerere.rikkahub.data.model

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/** Manual immutable snapshots, separate from conversation deletion and automatic restore. */
internal class PlanShelf(root: File) {
    private val dir = File(root, "plan-shelf-v1")
    private val pattern = Regex("[0-9]{13}-[0-9a-f-]{36}-[0-9a-f-]{36}(-auto)?[.]json")
    private fun target(key: String): File {
        require(pattern.matches(key))
        val file = File(dir, key)
        require(!Files.isSymbolicLink(file.toPath()))
        return file
    }

    fun list(): List<String> {
        if (!dir.exists()) return emptyList()
        return checkNotNull(dir.list()).filter { pattern.matches(it) }.sortedDescending()
    }

    fun read(key: String) = target(key).inputStream().use { PortablePlan.read(it) }
    fun remove(key: String) = check(target(key).delete())

    fun isAuto(key: String) = key.endsWith("-auto.json")
    fun belongsTo(key: String, source: String) = pattern.matches(key) && key.substring(14, 50) == source

    fun checkpoint(source: String, items: List<TodoItem>): String = synchronized(historyLock) {
        val old = list().filter { isAuto(it) && belongsTo(it, source) }
        val first = old.firstOrNull()
        if (first != null && runCatching { read(first) == items }.getOrDefault(false)) return@synchronized first
        val key = write(source, items, true)
        // Keep the new verified checkpoint even if the wall clock moves backwards.
        old.drop(9).forEach { stale -> runCatching { remove(stale) } }
        key
    }

    private companion object { val historyLock = Any() }

    fun save(source: String, items: List<TodoItem>): String = write(source, items, false)
    private fun write(source: String, items: List<TodoItem>, auto: Boolean): String {
        val bytes = PortablePlan.encode(items)
        val key = "${System.currentTimeMillis()}-${UUID.fromString(source)}-${UUID.randomUUID()}${if (auto) "-auto" else ""}.json"
        val file = target(key)
        check(dir.isDirectory || dir.mkdirs())
        val temp = File.createTempFile("pending-", ".tmp", dir)
        try {
            FileOutputStream(temp).use { it.write(bytes); it.fd.sync() }
            check(temp.inputStream().use { PortablePlan.read(it) } == items)
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE)
            check(read(key) == items)
            return key
        } finally {
            temp.delete()
        }
    }
}

internal fun planDifference(before: List<TodoItem>, after: List<TodoItem>): String {
    if (before == after) return "内容和顺序相同。"
    if ((before + after).any { it.id == null }) return "含旧版无编号任务，无法准确逐项比对。当前 ${before.size} 项，副本 ${after.size} 项。"
    val old = before.associateBy { it.id }
    val new = after.associateBy { it.id }
    val added = new.keys - old.keys
    val removed = old.keys - new.keys
    val changed = new.keys.count { it in old && old[it] != new[it] }
    val order = before.map { it.id }.filter { it in new } != after.map { it.id }.filter { it in old }
    return "新增 ${added.size} · 移除 ${removed.size} · 修改或移动 $changed" +
        (if (order) " · 顺序变化" else "") +
        if (removed.isEmpty()) "" else "\n将移除：" + removed.take(3).joinToString { old.getValue(it).content.take(30) } +
            if (removed.size > 3) "…" else ""
}
