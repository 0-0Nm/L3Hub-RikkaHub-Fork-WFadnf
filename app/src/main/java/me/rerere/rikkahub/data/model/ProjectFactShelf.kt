package me.rerere.rikkahub.data.model

import java.io.File
import java.util.UUID
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.serialization.Serializable
import me.rerere.rikkahub.utils.JsonInstant

@Serializable
internal data class ProjectRecord(val id: String, val source: String, val captured: String, val fields: List<String>) {
    fun checked(): ProjectRecord {
        require(UUID.fromString(id).toString() == id && UUID.fromString(source).toString() == source)
        require(fields.size == factLabels.size && fields.first().isNotBlank() && fields.all { it.length <= 500 })
        java.time.OffsetDateTime.parse(captured)
        return this
    }
    fun fill(blanks: List<String>): List<String> {
        checked()
        require(blanks.size == fields.size && blanks.zip(fields).all { (a, b) -> a.isBlank() || b.isBlank() || a == b })
        return blanks.mapIndexed { i, value -> value.ifBlank { fields[i] } }
    }
}

internal class ProjectFactShelf(root: File) {
    private val dir = File(root, "handover-projects-v1")
    private fun file(id: String): File {
        require(UUID.fromString(id).toString() == id)
        return File(dir, "$id.json")
    }
    fun read(id: String): ProjectRecord {
        val src = file(id)
        require(!Files.isSymbolicLink(src.toPath()) && src.length() in 1L..65536L)
        return JsonInstant.decodeFromString<ProjectRecord>(src.readText()).checked().also { require(it.id == id) }
    }
    fun list(): List<ProjectRecord> {
        if (!dir.exists()) return emptyList()
        return checkNotNull(dir.listFiles()).filter { it.extension == "json" }.sortedByDescending { it.lastModified() }
            .mapNotNull { runCatching { read(it.nameWithoutExtension) }.getOrNull() }
    }
    fun save(source: String, values: List<String>): ProjectRecord {
        val record = ProjectRecord(UUID.randomUUID().toString(), source, java.time.OffsetDateTime.now().toString(), values.toList()).checked()
        check(dir.isDirectory || dir.mkdirs())
        val tmp = File.createTempFile("project-", ".tmp", dir)
        try {
            val bytes = JsonInstant.encodeToString(record).encodeToByteArray()
            tmp.outputStream().use { it.write(bytes); it.fd.sync() }
            check(tmp.readBytes().contentEquals(bytes))
            Files.move(tmp.toPath(), file(record.id).toPath(), StandardCopyOption.ATOMIC_MOVE)
            return read(record.id).also { check(it == record) }
        } finally { tmp.delete() }
    }
    fun remove(expected: ProjectRecord) { check(read(expected.id) == expected && file(expected.id).delete()) }
}
