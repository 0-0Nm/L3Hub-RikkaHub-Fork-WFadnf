package me.rerere.rikkahub.data.model

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/** Manual immutable snapshots, separate from conversation deletion and automatic restore. */
internal class PlanShelf(root: File) {
    private val dir = File(root, "plan-shelf-v1")
    private val pattern = Regex("[0-9]{13}-[0-9a-f-]{36}-[0-9a-f-]{36}[.]json")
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

    fun save(source: String, items: List<TodoItem>): String {
        val bytes = PortablePlan.encode(items)
        val key = "${System.currentTimeMillis()}-${UUID.fromString(source)}-${UUID.randomUUID()}.json"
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
