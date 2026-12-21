package me.rerere.rikkahub.data.files

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class AppearanceProtectionTest {
    @Test fun sharedAndLegacyImagesStayProtected() {
        val upload = File("upload")
        val legacy = File(upload, "shared.png").canonicalFile
        val keep = setOf(legacy)
        assertFalse(mayRemoveImageFile(legacy, keep))
        assertFalse(mayRemoveImageFile(File(upload, "../upload/shared.png"), keep))
        assertFalse(mayRemoveImageFile(legacy, null))
        assertTrue(mayRemoveImageFile(File(upload, "attachment.png"), keep))
        assertEquals(3, setOf(FileFolders.UPLOAD, FileFolders.AVATARS, FileFolders.BACKGROUNDS).size)
    }
}
