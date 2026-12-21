package me.rerere.rikkahub.data.sync

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

// Android ICU rejects bare closing braces that desktop java.util.regex accepts.
@RunWith(AndroidJUnit4::class)
class BackupNamingAndroidTest {
    @Test fun firstPreviewCompilesAndRendersOnAndroid() {
        val name = BackupNaming.render(BackupNaming.DEFAULT, "", "Studio", "com.grd.l3hub.studio",
            "383", "383", "本地", ZonedDateTime.parse("2026-12-21T14:31:31+08:00"))
        assertEquals("Studio_V383_20261221_143131.zip", name)
    }
}
