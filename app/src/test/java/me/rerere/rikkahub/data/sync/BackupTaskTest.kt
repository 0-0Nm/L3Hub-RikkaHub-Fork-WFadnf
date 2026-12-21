package me.rerere.rikkahub.data.sync

import org.junit.Assert.*
import org.junit.Test

class BackupTaskTest {
    @Test fun gateAndStaleDismiss() {
        assertTrue(BackupTasks.begin("export", "initial"))
        val id = BackupTasks.state.value!!.serial
        assertFalse(BackupTasks.begin("other", "initial"))
        assertFalse(BackupTasks.reserveRestore())
        BackupTasks.transfer("write", 84, 84L, 100L)
        assertEquals(84, BackupTasks.state.value!!.percent)
        assertTrue(BackupTasks.state.value!!.summary.contains("84 / 100 B"))
        BackupTasks.phase("verify")
        assertNull(BackupTasks.state.value!!.percent)
        BackupTasks.dismiss(id)
        assertEquals("verify", BackupTasks.state.value!!.label)
        BackupTasks.finish("result", true)
        assertTrue(BackupTasks.reserveRestore())
        assertFalse(BackupTasks.begin("other", "waiting"))
        BackupTasks.releaseRestore()
        assertTrue(BackupTasks.begin("new", "waiting"))
        BackupTasks.dismiss(id)
        assertEquals("new", BackupTasks.state.value!!.kind)
        BackupTasks.finish("done", true)
        BackupTasks.dismiss(BackupTasks.state.value!!.serial)
    }
    @Test fun missingOrEmptyArchiveIsRejected() {
        val archive = java.io.File.createTempFile("archive-test", ".zip")
        try {
            assertTrue(runCatching { BackupWork.requireArchive(archive) }.exceptionOrNull() is MissingWorkArchive)
            archive.writeText("test")
            BackupWork.requireArchive(archive)
        } finally { archive.delete() }
        assertTrue(runCatching { BackupWork.requireArchive(archive) }.exceptionOrNull() is MissingWorkArchive)
    }
    @Test fun rejectsShortAndLongCopies() {
        val data = ByteArray(70000) { it.toByte() }
        val target = java.io.ByteArrayOutputStream()
        val progress = mutableListOf<Int>()
        copyWithProgress(data.inputStream(), target, 70000L) { progress.add(it) }
        assertArrayEquals(data, target.toByteArray())
        assertEquals(100, progress.last())
        for (length in listOf(69999L, 70001L)) {
            assertTrue(runCatching { copyWithProgress(data.inputStream(), null, length) {} }.isFailure)
        }
    }
}
