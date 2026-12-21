package me.rerere.rikkahub.data.sync

import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

internal object BackupNaming {
    const val DEFAULT = "{{instance}}_V{{version}}_{{date:YYYYMMDD}}_{{time:HHmmss}}"

    private val placeholder = Regex("""\{\{([^{}]+)\}\}""")
    private val tokens = Regex("YYYY|YY|MM|M|DD|D|dddd|HH|hh|mm|ss|SSS|[a-zA-Z]")
    private val weekday = DateTimeFormatter.ofPattern("EEEE", Locale.SIMPLIFIED_CHINESE)

    fun render(
        template: String,
        alias: String,
        app: String,
        pkg: String,
        version: String,
        versionName: String,
        type: String,
        now: ZonedDateTime = ZonedDateTime.now(),
    ): String {
        require(template.isNotBlank() && template.length <= 1024) { "文件名模板为空或过长" }
        val instance = when (pkg) {
            "com.grd.l3hub.studio" -> "Studio"
            "com.grd.l3hub" -> "E"
            "com.greed.l3hub" -> "A"
            "com.gread.l3hub" -> "B"
            "com.gread.l4hub" -> "D"
            else -> app
        }
        val name = buildString {
            fun literal(text: String) {
                require('{' !in text && '}' !in text) { "模板占位符括号不匹配" }
                append(text)
            }
            var start = 0
            for (match in placeholder.findAll(template)) {
                literal(template.substring(start, match.range.first))
                val key = match.groupValues[1]
                val value = when (key) {
                    "app" -> app
                    "instance" -> instance
                    "package" -> pkg
                    "version" -> version
                    "versionName" -> versionName
                    "alias" -> alias
                    "type" -> type
                    "date" -> format("YYYYMMDD", now)
                    "time" -> format("HHmmss", now)
                    "datetime" -> format("YYYYMMDD_HHmmss", now)
                    "timestamp" -> now.toEpochSecond().toString()
                    else -> {
                        require(key.substringBefore(':') in setOf("date", "time", "datetime") && ':' in key) {
                            "未知的文件名占位符：$key"
                        }
                        format(key.substringAfter(':'), now)
                    }
                }
                require(length + value.length <= 255) { "备份文件名过长" }
                append(value)
                start = match.range.last + 1
            }
            literal(template.substring(start))
        }.trim()
        val stem = if (name.endsWith(".zip", ignoreCase = true)) name.dropLast(4) else name
        require(stem.isNotBlank() && stem.last() != '.' && !stem.last().isWhitespace()) { "备份文件名为空或结尾非法" }
        require(!stem.endsWith(".zip", ignoreCase = true)) { "不能重复添加 .zip 扩展名" }
        require(stem.none { it.isISOControl() || it in "/\\:*?\"<>|" }) { "备份文件名不能包含路径或非法字符" }
        val result = "$stem.zip"
        require(result.toByteArray(Charsets.UTF_8).size <= 255) { "备份文件名含扩展名不能超过 255 字节" }
        return result
    }

    private fun format(pattern: String, now: ZonedDateTime): String {
        var found = false
        val result = tokens.replace(pattern) { match ->
            found = true
            when (val token = match.value) {
                "YYYY", "YY" -> now.year.toString().padStart(4, '0').takeLast(token.length)
                "MM", "M" -> now.monthValue.toString().padStart(token.length, '0')
                "DD", "D" -> now.dayOfMonth.toString().padStart(token.length, '0')
                "dddd" -> weekday.format(now)
                "HH" -> now.hour.toString().padStart(2, '0')
                "hh" -> ((now.hour + 11) % 12 + 1).toString().padStart(2, '0')
                "mm" -> now.minute.toString().padStart(2, '0')
                "ss" -> now.second.toString().padStart(2, '0')
                "SSS" -> (now.nano / 1_000_000).toString().padStart(3, '0')
                else -> throw IllegalArgumentException("不支持的日期时间标记：$token")
            }
        }
        require(found) { "日期时间格式缺少有效标记" }
        return result.replace(':', '-').replace('/', '-')
    }
}
