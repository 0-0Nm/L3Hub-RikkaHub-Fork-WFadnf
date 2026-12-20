package me.rerere.rikkahub.data.sync

import android.content.Context
import me.rerere.rikkahub.BuildConfig

internal object LocalBackupName {
    private fun prefs(c: Context) = c.getSharedPreferences("studio.local.naming", Context.MODE_PRIVATE)
    fun template(c: Context) = prefs(c).getString("template", null) ?: BackupNaming.DEFAULT
    fun alias(c: Context) = prefs(c).getString("alias", null).orEmpty()
    fun render(c: Context, template: String, alias: String): String = BackupNaming.render(
        template, alias, c.applicationInfo.loadLabel(c.packageManager).toString(), c.packageName,
        BuildConfig.VERSION_CODE.toString(), BuildConfig.VERSION_NAME.toString(), "手动备份",
    )
    fun save(c: Context, template: String, alias: String): Boolean {
        render(c, template, alias)
        prefs(c).edit().putString("template", template).putString("alias", alias).apply()
        return true
    }
    fun suggested(c: Context): String = try {
        render(c, template(c), alias(c))
    } catch (_: IllegalArgumentException) {
        render(c, BackupNaming.DEFAULT, "")
    }
}
