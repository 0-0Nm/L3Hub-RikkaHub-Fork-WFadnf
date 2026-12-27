package me.rerere.rikkahub.data.agentlab

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.KeyStore
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AlbpInstallationTest {
    @Test fun reloadAndLossOfEitherHalf() {
        val dir = InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir
        val alias = "albp.test.${UUID.randomUUID()}"
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val record = File(dir, alias)
        fun read() = AlbpInstallation.load(dir, alias)
        try {
            val first = read()
            assertEquals(first, read())
            assertNull(store.getKey(alias, null).encoded)
            store.deleteEntry(alias)
            val second = read()
            assertNotEquals(first, second)
            val publicKey = store.getCertificate(alias).publicKey.encoded
            assertTrue(record.delete())
            val third = read()
            assertNotEquals(second, third)
            assertFalse(publicKey.contentEquals(store.getCertificate(alias).publicKey.encoded))
            assertEquals(third, read())
            val forged = UUID.randomUUID().toString()
            record.writeText(record.readText().replaceFirst(third, forged))
            val afterTamper = read()
            assertNotEquals(forged, afterTamper)
            assertNotEquals(third, afterTamper)
        } finally {
            store.deleteEntry(alias)
            record.delete()
            File(dir, "$alias.lock").delete()
        }
    }
}
