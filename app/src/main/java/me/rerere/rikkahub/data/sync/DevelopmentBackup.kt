package me.rerere.rikkahub.data.sync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import io.requery.android.database.sqlite.SQLiteDatabase
import io.requery.android.database.sqlite.SQLiteDatabaseConfiguration
import me.rerere.rikkahub.data.db.SQLiteConfiguration
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File
import java.util.zip.ZipFile
import kotlin.uuid.Uuid
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.buildJsonObject
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import org.koin.java.KoinJavaComponent.getKoin

internal data class RecoveryProof(val chat: String?, val reply: String?) {
    var stage: String = "准备"
    fun validate(context: Context, snapshot: File) {
        stage = "打开快照"
        val config = SQLiteConfiguration.configure(context,
            SQLiteDatabaseConfiguration(snapshot.absolutePath, SQLiteDatabase.OPEN_READONLY))
        SQLiteDatabase.openDatabase(config, null) { error("Snapshot corrupt") }.use { db ->
            stage = "数据库检查"
            db.query("PRAGMA quick_check").use { check(it.moveToFirst() && it.getString(0) == "ok" && !it.moveToNext()) }
            if (chat != null) {
                stage = "核对本轮回复"
                val id = requireNotNull(reply)
                val sql = "SELECT 1 FROM message_node WHERE conversation_id=? AND json_extract(messages, '$[' || select_index || '].id')=? LIMIT 1"
                val reader: androidx.sqlite.db.SupportSQLiteDatabase = db
                reader.query(sql, arrayOf(chat, id)).use { check(it.moveToFirst()) }
            }
        }
        stage = "打包数据库与附件"
    }
    fun manifest(c: Context) = "L3 Studio / ${c.packageName}\nVersion: ${c.packageManager.getPackageInfo(c.packageName, 0).versionName}\nTime: ${System.currentTimeMillis()}\nConversation: ${chat ?: "manual"}\nReply: ${reply ?: "manual"}\nRestore from the original ZIP using a compatible Studio build.\n"
}

internal class BackupSlot {
    private var owner: String? = null
    private var writing = false
    @Synchronized fun reserve(id: String): Boolean {
        if (writing || (owner != null && owner != id)) return false
        owner = id
        return true
    }
    @Synchronized fun waiting(id: String) = owner == id && !writing
    @Synchronized fun busy() = owner != null
    @Synchronized fun start(id: String): Boolean {
        if (!waiting(id)) return false
        writing = true
        return true
    }
    @Synchronized fun release(id: String, writer: Boolean): Boolean {
        if (id != owner || writer != writing) return false
        owner = null
        writing = false
        return true
    }
}

internal object DevelopmentBackup {
    private val slot = BackupSlot()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val progress = MutableStateFlow("")
    val status: StateFlow<String> = progress
    private fun prefs(c: Context) = c.getSharedPreferences("studio.protection.v1", Context.MODE_PRIVATE)
    fun tree(context: Context): Uri? = prefs(context).getString("tree", null)?.let(Uri::parse)
    fun enabled(context: Context) = prefs(context).getBoolean("ai", false) && tree(context) != null
    fun last(context: Context): String = if (!slot.busy() && prefs(context).getBoolean("unfinished", false))
        "上次任务中断，未确认新档。请手动重试。" else listOfNotNull(prefs(context).getString("manualResult", null), prefs(context).getString("aiResult", null))
            .joinToString("\n").ifBlank { prefs(context).getString("last", "").orEmpty() }
    @Synchronized fun choose(context: Context, uri: Uri): Boolean {
        if (slot.busy() || uri.scheme != "content" || uri.authority != "com.android.externalstorage.documents" ||
            !DocumentsContract.isTreeUri(uri) || DocumentsContract.getTreeDocumentId(uri).substringAfter(':', "").isBlank()) return false
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        context.contentResolver.takePersistableUriPermission(uri, flags)
        return prefs(context).edit().putString("tree", uri.toString()).commit()
    }
    @Synchronized fun enable(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean("ai", enabled && tree(context) != null).apply()
    }
    fun waiting(run: Uuid) = slot.waiting(run.toString())
    @Synchronized private fun schedule(c: Context, id: String): Boolean {
        if (tree(c) == null || !slot.reserve(id)) return false
        if (!prefs(c).edit().putBoolean("unfinished", true).commit()) {
            slot.release(id, false)
            return false
        }
        progress.value = "已预约 · 等待本轮回复保存"
        return true
    }
    fun tools(context: Context, chat: Uuid, run: Uuid) = listOf(
        Tool(name = "request_development_backup", description = "Only on user request or before an authorized Studio update: schedule one full local recovery ZIP after this main chat reply is saved. Scheduled is NOT verified. No installation.",
            parameters = { InputSchema.Obj(properties = buildJsonObject {}) }, execute = {
                val accepted = enabled(context) && schedule(context, run.toString())
                listOf(UIMessagePart.Text(if (accepted) "Scheduled for $chat after final reply; wait for local verification notice before updating." else "Not scheduled: disabled, missing directory or busy."))
            }),
        Tool(name = "get_development_backup_status", description = "Read local protection state and last outcome, not backup content.",
            parameters = { InputSchema.Obj(properties = buildJsonObject {}) }, isReadOnly = true, execute = {
                listOf(UIMessagePart.Text(if (enabled(context)) "host=${context.packageName} build=${me.rerere.rikkahub.BuildConfig.VERSION_CODE}; current=${status.value.ifBlank { "idle" }}; last=${last(context).ifBlank { "no_record" }}" else "Disabled"))
            }),
    )
    fun manual(context: Context): Boolean {
        val id = Uuid.random().toString()
        if (!schedule(context, id)) return false
        start(context.applicationContext, id, RecoveryProof(null, null))
        return true
    }
    fun finish(context: Context, chat: Uuid, run: Uuid, reply: Uuid) {
        if (enabled(context)) start(context.applicationContext, run.toString(), RecoveryProof(chat.toString(), reply.toString()))
    }
    @Synchronized fun abandon(context: Context, run: Uuid) {
        if (slot.release(run.toString(), false)) record(context, "本轮未正常结束或预约已撤销，未更新恢复点", true)
    }
    private fun record(c: Context, result: String, ai: Boolean) {
        val label = "${java.text.DateFormat.getDateTimeInstance().format(java.util.Date())} · $result"
        prefs(c).edit().putString(if (ai) "aiResult" else "manualResult", (if (ai) "预约：" else "手动：") + label).putBoolean("unfinished", false).apply()
        progress.value = result
    }
    private fun start(c: Context, id: String, proof: RecoveryProof) {
        if (!slot.start(id)) return
        progress.value = "正在生成并检查恢复点…"
        scope.launch {
            var ok = false
            val result = try {
                proof.stage = "读取目录授权"
                val target = requireNotNull(tree(c))
                proof.stage = "创建备份"
                val archive = getKoin().get<BackupManager>().buildArchive(true, true, proof)
                try {
                    proof.stage = "检查 ZIP"
                    ZipFile(archive).use { zip ->
                        for (name in listOf("settings.json", DatabaseBackup.ARCHIVE_DATABASE, "recovery/manifest.txt")) {
                            check(requireNotNull(zip.getEntry(name)).size > 0)
                        }
                    }
                    proof.stage = "核对预约授权"
                    check(proof.chat == null || enabled(c))
                    val bytes = RecoveryPublisher.publish(c, target, archive) { proof.stage = it; progress.value = it }
                    ok = true
                    "恢复点已校验 · $bytes 字节 · L3-Studio-Recovery"
                } finally { archive.delete() }
            } catch (e: Exception) {
                if (e.message?.startsWith("新档已校验") == true) "新档已写入，旧档清理未确认，请检查目录"
                else "${proof.stage}失败 · ${recoveryErrorCode(e)}，暂缓更新"
            }
            synchronized(this@DevelopmentBackup) {
                record(c, result, proof.chat != null)
                slot.release(id, true)
            }
            runCatching {
                val manager = c.getSystemService(NotificationManager::class.java) ?: return@runCatching
                val channel = "studio_recovery"
                manager.createNotificationChannel(NotificationChannel(channel, "开发保护", NotificationManager.IMPORTANCE_DEFAULT))
                manager.notify(37701, Notification.Builder(c, channel)
                    .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle(if (ok) "备份已校验，可手动更新 Studio" else "请先检查开发备份")
                    .setContentText(result).setAutoCancel(true).build())
            }
        }
    }
}

internal fun recoveryErrorCode(e: Throwable): String {
    val chain = generateSequence(e) { it.cause }.take(6).toList()
    return when {
        chain.any { it is SecurityException } -> "权限失效，请重新选目录"
        chain.any { it.message?.contains("ENOSPC") == true } -> "存储不足"
        chain.any { it is java.io.FileNotFoundException } -> "文件或目录不可用"
        else -> chain.last().javaClass.simpleName.take(48)
    }
}
