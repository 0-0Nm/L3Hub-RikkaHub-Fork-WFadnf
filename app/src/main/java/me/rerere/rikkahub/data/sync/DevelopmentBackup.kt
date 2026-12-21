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
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.rikkahub.data.model.MessageNode
import org.koin.java.KoinJavaComponent.getKoin

internal fun hasRecoveryText(parts: List<UIMessagePart>): Boolean =
    parts.asReversed().takeWhile { it !is UIMessagePart.Tool }
        .any { it is UIMessagePart.Text && it.text.isNotBlank() }

// Keep the proof in memory only. The repository encodes the complete node with JsonInstant.
internal data class RecoveryProof(val chat: String?, val reply: String?,
    val node: MessageNode? = null) {
    var stage: String = "准备"
    fun validate(context: Context, snapshot: File) {
        stage = "打开快照"
        val config = SQLiteConfiguration.configure(context,
            SQLiteDatabaseConfiguration(snapshot.absolutePath, SQLiteDatabase.OPEN_READONLY))
        SQLiteDatabase.openDatabase(config, null) { error("Snapshot corrupt") }.use { db ->
            stage = "数据库检查"
            BackupTasks.phase(stage)
            db.query("PRAGMA quick_check").use { check(it.moveToFirst() && it.getString(0) == "ok" && !it.moveToNext()) }
            if (chat != null) {
                stage = "核对本轮回复"
                BackupTasks.phase(stage)
                val id = requireNotNull(reply)
                val saved = requireNotNull(node)
                check(saved.currentMessage.id.toString() == id && hasRecoveryText(saved.currentMessage.parts))
                val reader: androidx.sqlite.db.SupportSQLiteDatabase = db
                // Return small scalars only, even for replies larger than CursorWindow.
                val sql = "SELECT select_index, messages = ? FROM message_node WHERE conversation_id=? AND id=?"
                reader.query(sql, arrayOf(JsonInstant.encodeToString(saved.messages), chat, saved.id.toString())).use {
                    stage = "定位回复节点"
                    check(it.moveToFirst())
                    stage = "核对回复分支"
                    check(it.getInt(0) == saved.selectIndex)
                    stage = "核对回复节点内容"
                    check(it.getInt(1) == 1)
                }
            }
        }
        stage = "打包数据库与附件"
    }
    fun manifest(c: Context) = "L3 Studio / ${c.packageName}\nVersion: ${c.packageManager.getPackageInfo(c.packageName, 0).versionName}\nTime: ${System.currentTimeMillis()}\nConversation: ${chat ?: "manual"}\nReply: ${reply ?: "manual"}\nRestore from the original ZIP using a compatible Studio build.\n"
}

internal data class ApprovalLink(val chat: String, val node: String, val reply: String, val calls: Set<String>)

internal class BackupSlot {
    private var paused: ApprovalLink? = null
    @Synchronized fun pause(id: String, link: ApprovalLink): Boolean {
        if (!waiting(id) || link.calls.isEmpty()) return false
        paused = link
        return true
    }
    @Synchronized fun pausedFor(chat: String) = paused?.chat == chat
    @Synchronized fun resume(id: String, link: ApprovalLink): Boolean {
        if (paused != link) return false
        paused = null
        owner = id
        return true
    }
    @Synchronized fun dropPause(expected: ApprovalLink? = null): Boolean {
        if (paused == null || (expected != null && paused !== expected)) return false
        paused = null
        owner = null
        return true
    }
    private var owner: String? = null
    private var writing = false
    private var manual = false
    @Synchronized fun cancelPendingAi(): Boolean {
        if (owner == null || writing || manual) return false
        paused = null
        owner = null
        return true
    }
    @Synchronized fun reserve(id: String, manualRequest: Boolean = false): Boolean {
        if (paused != null || writing || (owner != null && owner != id)) return false
        if (owner != null && manual != manualRequest) return false
        manual = manualRequest
        owner = id
        return true
    }
    @Synchronized fun waiting(id: String) = owner == id && !writing && paused == null
    @Synchronized fun busy() = owner != null
    @Synchronized fun start(id: String): Boolean {
        if (!waiting(id)) return false
        writing = true
        return true
    }
    @Synchronized fun release(id: String, writer: Boolean): Boolean {
        if (paused != null || id != owner || writer != writing) return false
        owner = null
        writing = false
        return true
    }
}

internal fun recoveryHistory(interrupted: Boolean, phase: String?, history: String): String {
    if (!interrupted) return history
    val where = phase?.takeIf { it.isNotBlank() }?.let { "（最后记录：$it）" }.orEmpty()
    return "上次任务中断$where，未确认新档。请检查目录后手动重试。" +
        if (history.isBlank()) "" else "\n以下为历史结果，不代表本次成功：\n$history"
}

internal object DevelopmentBackup {
    private val slot = BackupSlot()
    internal fun relayBlocked() = slot.busy()
    @Volatile private var permissionEpoch = 0L
    private fun snapshotBytes(c: Context): Long {
        val db = c.getDatabasePath(SQLiteConfiguration.DATABASE_NAME)
        return db.length() + File(db.path + "-wal").length()
    }
    fun spaceHint(c: Context): String {
        val available = c.noBackupFilesDir.usableSpace
        val threshold = snapshotBytes(c) + RECOVERY_RESERVE
        fun size(n: Long) = android.text.format.Formatter.formatFileSize(c, n)
        val advice = if (available < threshold) "请先释放空间。" else "附件和输出 ZIP 还需要额外空间。"
        return "本机可用 ${size(available)} · 快照预检门槛 ${size(threshold)}。$advice"
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val progress = MutableStateFlow("")
    val status: StateFlow<String> = progress
    private fun prefs(c: Context) = c.getSharedPreferences("studio.protection.v1", Context.MODE_PRIVATE)
    fun tree(context: Context): Uri? = prefs(context).getString("tree", null)?.let(Uri::parse)
    fun enabled(context: Context) = prefs(context).getBoolean("ai", false) && tree(context) != null
    @Synchronized fun last(context: Context): String {
        val p = prefs(context)
        val history = listOfNotNull(p.getString("manualResult", null), p.getString("aiResult", null))
            .joinToString("\n").ifBlank { p.getString("last", "").orEmpty() }
        return recoveryHistory(!slot.busy() && p.getBoolean("unfinished", false), p.getString("phase", null), history)
    }
    private fun phase(c: Context, value: String) {
        prefs(c).edit().putString("phase", value).apply()
        progress.value = value
        BackupTasks.phase(value)
    }
    @Synchronized fun choose(context: Context, uri: Uri): Boolean {
        if (slot.busy() || uri.scheme != "content" || uri.authority != "com.android.externalstorage.documents" ||
            !DocumentsContract.isTreeUri(uri) || DocumentsContract.getTreeDocumentId(uri).substringAfter(':', "").isBlank()) return false
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        context.contentResolver.takePersistableUriPermission(uri, flags)
        return prefs(context).edit().putString("tree", uri.toString()).commit()
    }
    @Synchronized fun enable(context: Context, enabled: Boolean) {
        if (!enabled) {
            permissionEpoch++
            if (slot.cancelPendingAi()) record(context, "预约已关闭，未更新恢复点", true)
        }
        prefs(context).edit().putBoolean("ai", enabled && tree(context) != null).apply()
    }
    @Synchronized fun pause(c: Context, run: Uuid, link: ApprovalLink) {
        if (!enabled(c) || !slot.pause(run.toString(), link)) return
        phase(c, "预约等待工具审批 · 最多 15 分钟，尚未备份")
        scope.launch {
            delay(900_000L)
            synchronized(this@DevelopmentBackup) {
                if (slot.dropPause(link)) record(c, "审批等待超时，请重新预约", true)
            }
        }
    }
    @Synchronized fun continueOrDrop(c: Context, chat: Uuid, run: Uuid, link: ApprovalLink?) {
        if (!slot.pausedFor(chat.toString())) return
        if (link != null && enabled(c) && slot.resume(run.toString(), link)) {
            phase(c, "已续接预约 · 等待最终回复保存")
        } else if (slot.dropPause()) record(c, "审批未通过或轮次变化，请重新预约", true)
    }
    fun waiting(run: Uuid) = slot.waiting(run.toString())
    @Synchronized private fun schedule(c: Context, id: String, manual: Boolean = false): Boolean {
        if (!manual && !enabled(c)) return false
        if (slot.waiting(id)) return true
        if (tree(c) == null || !slot.reserve(id, manual)) return false
        val initial = if (manual) "手动 · 准备备份" else "已预约 · 等待本轮回复保存"
        if (!BackupTasks.begin(if (manual) "手动保护" else "预约保护", initial)) {
            slot.release(id, false)
            return false
        }
        if (!prefs(c).edit().putBoolean("unfinished", true).putString("phase", initial).commit()) {
            slot.release(id, false)
            BackupTasks.finish("无法登记备份，未启动", false)
            return false
        }
        progress.value = initial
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
        if (!schedule(context, id, manual = true)) return false
        start(context.applicationContext, id, RecoveryProof(null, null))
        return true
    }
    @Synchronized fun finish(context: Context, chat: Uuid, run: Uuid, node: MessageNode) {
        if (enabled(context)) start(context.applicationContext, run.toString(),
            RecoveryProof(chat.toString(), node.currentMessage.id.toString(), node))
        else abandon(context, run, "预约已关闭")
    }
    @Synchronized fun abandon(context: Context, run: Uuid, reason: String = "生成中断或预约已撤销") {
        if (slot.release(run.toString(), false)) record(context, "$reason，未更新恢复点", true)
    }
    private fun record(c: Context, result: String, ai: Boolean, verified: Boolean = false) {
        val label = "${java.text.DateFormat.getDateTimeInstance().format(java.util.Date())} · $result"
        prefs(c).edit().putString(if (ai) "aiResult" else "manualResult", (if (ai) "预约：" else "手动：") + label).putBoolean("unfinished", false).remove("phase").apply()
        progress.value = result
        BackupTasks.finish(result, verified)
    }
    private fun start(c: Context, id: String, proof: RecoveryProof) {
        val epoch = permissionEpoch
        if (!slot.start(id)) return
        phase(c, "正在生成并检查恢复点…")
        scope.launch {
            val source = if (proof.chat == null) "手动" else "预约"
            var ok = false
            val result = try {
                phase(c, "$source · 检查目录与空间")
                proof.stage = "读取目录授权"
                val target = requireNotNull(tree(c))
                RecoveryPublisher.checkTree(c, target)
                proof.stage = "检查快照空间"
                checkRecoverySpace(c.noBackupFilesDir.usableSpace, snapshotBytes(c))
                phase(c, "$source · 创建快照及打包")
                proof.stage = "创建备份"
                val archive = getKoin().get<BackupManager>().buildArchive(true, true, proof)
                try {
                    phase(c, "$source · 检查 ZIP")
                    proof.stage = "检查 ZIP"
                    BackupWork.requireArchive(archive)
                    ZipFile(archive).use { zip ->
                        for (name in listOf("settings.json", DatabaseBackup.ARCHIVE_DATABASE, "recovery/manifest.txt")) {
                            check(requireNotNull(zip.getEntry(name)).size > 0)
                        }
                    }
                    proof.stage = "核对预约授权"
                    if (proof.chat != null && (epoch != permissionEpoch || !enabled(c))) {
                        throw ReservationRevoked()
                    }
                    proof.stage = "发布前核对临时文件"
                    BackupWork.requireArchive(archive)
                    val bytes = RecoveryPublisher.publish(c, target, archive) { stage ->
                        proof.stage = stage
                        phase(c, "$source · $stage")
                    }
                    ok = true
                    "恢复点已校验 · $bytes 字节 · L3-Studio-Recovery"
                } finally { archive.delete() }
            } catch (e: Exception) {
                if (e is ReservationRevoked) "预约授权已撤销，未发布新档"
                else if (e.message?.startsWith("新档已校验") == true) "新档已写入，旧档清理未确认，请检查目录"
                else "${proof.stage}失败 · ${recoveryErrorCode(e)}，暂缓更新"
            }
            synchronized(this@DevelopmentBackup) {
                record(c, result, proof.chat != null, ok)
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

// Lower bound, not a prediction of ZIP compression. Leave headroom for the live database.
private class ReservationRevoked : Exception()
private const val RECOVERY_RESERVE = 256L * 1024 * 1024
internal fun checkRecoverySpace(available: Long, required: Long) {
    if (required < 0 || available - RECOVERY_RESERVE < required) throw java.io.IOException("ENOSPC")
}

internal fun recoveryErrorCode(e: Throwable): String {
    val chain = generateSequence(e) { it.cause }.take(6).toList()
    return when {
        chain.any { it is MissingWorkArchive } -> "临时压缩包丢失或为空，请检查空间后重试"
        chain.any { it is java.nio.file.NoSuchFileException } -> "找不到工作文件或附件，请检查后重试"
        chain.any { it is SecurityException } -> "权限失效，请重新选目录"
        chain.any { it.message?.contains("ENOSPC") == true || it.javaClass.simpleName == "SQLiteFullException" } -> "存储不足"
        chain.any { it is java.io.FileNotFoundException } -> "文件或目录不可用"
        else -> chain.last().javaClass.simpleName.take(48)
    }
}
