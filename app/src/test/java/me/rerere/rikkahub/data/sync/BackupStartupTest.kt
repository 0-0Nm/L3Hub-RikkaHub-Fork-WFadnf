package me.rerere.rikkahub.data.sync

import org.junit.Assert.*
import org.junit.Test

class BackupStartupTest {
    @Test fun canonicalChatIdsOnly() {
        val id = java.util.UUID.randomUUID().toString()
        assertEquals(id, validBackupChat(id))
        for (bad in listOf(null, "", "1-2-3-4-5", "x".repeat(36), " $id")) assertNull(validBackupChat(bad))
    }
}
