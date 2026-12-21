package me.rerere.rikkahub.data.sync

import java.io.File
import java.nio.file.Files
import java.util.UUID

internal class MissingWorkArchive : java.io.IOException()

/** Separate scratch space from cache eviction, user exports and pending restore files. */
internal object BackupWork {
    private val owner = UUID.randomUUID().toString()
    private val runName = Regex("run-[0-9a-f-]{36}")
    private val prepared = mutableSetOf<String>()

    @Synchronized fun directory(root: File): File {
        val base = File(root, "backup-work-v1")
        check(!Files.isSymbolicLink(base.toPath()) && (base.isDirectory || base.mkdirs()))
        val current = File(base, "run-$owner")
        check(!Files.isSymbolicLink(current.toPath()) && (current.isDirectory || current.mkdirs()))
        if (prepared.add(base.canonicalPath)) {
            // Only reap this feature's abandoned runs; never traverse links or the current run.
            val cutoff = System.currentTimeMillis() - 24L * 60 * 60 * 1000
            for (other in base.listFiles().orEmpty()) {
                if (other == current || !runName.matches(other.name) || other.lastModified() !in 1L..cutoff) continue
                runCatching {
                    Files.walk(other.toPath()).use { stream ->
                        stream.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
                    }
                }
            }
        }
        return current
    }

    fun requireArchive(file: File) {
        if (!file.isFile || file.length() <= 0L) throw MissingWorkArchive()
    }
}
