package me.rerere.rikkahub.data.sync

import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class BackupNamingTest {
    private val at = ZonedDateTime.parse("2021-01-03T15:08:09.007999+08:00")

    private fun name(
        template: String,
        pkg: String = "com.grd.l3hub.studio",
        alias: String = "书房✨",
        now: ZonedDateTime = at,
    ) = BackupNaming.render(template, alias, "应用", pkg, "378", "3.7.8", "本地", now)

    @Test fun defaultAndInstances() {
        assertEquals("Studio_V378_20210103_150809.zip", name(BackupNaming.DEFAULT))
        for ((pkg, expected) in mapOf(
            "com.grd.l3hub" to "E", "com.greed.l3hub" to "A",
            "com.gread.l3hub" to "B", "com.gread.l4hub" to "D",
            "com.grd.l3hub.other" to "应用",
        )) assertEquals("$expected.zip", name("{{instance}}", pkg))
    }

    @Test fun adjacentAndUnbalancedPlaceholders() {
        assertEquals("Studio378.zip", name("{{instance}}{{version}}"))
        listOf("{{version}}}", "{{{app}}", "{{app}", "{{app}}{{}}").forEach { invalid(it) }
    }

    @Test fun fieldsAndExtension() {
        assertEquals("【书房✨】应用+com.grd.l3hub.studio_378_3.7.8_本地.zip",
            name("【{{alias}}】{{app}}+{{package}}_{{version}}_{{versionName}}_{{type}}.ZIP"))
        assertEquals("20210103_150809_20210103_150809_${at.toEpochSecond()}.zip",
            name("{{date}}_{{time}}_{{datetime}}_{{timestamp}}"))
    }

    @Test fun calendarYearAndClockTokens() {
        assertEquals("2021-01-03_21年1月3日星期日_15-08-09_03.007.zip",
            name("{{date:YYYY/MM/DD}}_{{date:YY年M月D日dddd}}_{{time:HH:mm:ss}}_{{time:hh.SSS}}"))
        assertEquals("2021-01-03_15-08-09.zip", name("{{datetime:YYYY-MM-DD_HH-mm-ss}}"))
        for (hour in listOf(0, 12)) assertEquals("12.zip", name("{{time:hh}}", now = at.withHour(hour)))
    }

    private fun invalid(template: String, alias: String = "安全") {
        try {
            name(template, alias = alias)
            fail("应拒绝：$template")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message.orEmpty().any { it in '一'..'龥' })
        }
    }

    @Test fun rejectsBadTemplatesAndPaths() {
        listOf(" ", ".", "..", ".zip", "x.ZIP.zip", "../x", "a\\b", "a:b", "a\u0000b",
            "{{}}", "{{alias}", "{{unknown}}", "{{date:}}", "{{time:HH:xx}}", "{{app:MM}}",
            "{{date:YYYY}}/x").forEach { invalid(it) }
        invalid("{{alias}}", "../目录")
        invalid("{{alias}}", "")
    }

    @Test fun utf8LimitIncludesExtension() {
        val max = "中".repeat(83) + "ab"
        assertEquals("$max.zip", name(max))
        invalid(max + "c")
        invalid("{{alias}}", "x".repeat(252))
        invalid("x".repeat(1025))
    }
}
